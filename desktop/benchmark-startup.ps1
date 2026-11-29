#Requires -Version 7.2
<#
.SYNOPSIS
Measures a packaged Aurora launch on an interactive Windows desktop.
.DESCRIPTION
Each run starts a new process. Profiles are empty by default. With -ReturningProfile,
the builds share a synthetic profile primed until FFmpeg has loaded. Windows manages
its filesystem cache normally. Two images run in alternating AB/BA order. Build A
is the first supplied executable and build B is the second.
FirstVisibleMs is the first observed visible app window, including a splash.
MainVisibleMs is the first visible Aurora AWT frame. FrameCallbackMs comes from
Aurora's "First frame" Compose callback. All three are relative to starting the launcher.
Window detection polls every 10 ms. The results are also suitable for Export-Csv.
.EXAMPLE
.\gradlew.bat :desktop:createDistributable
.\desktop\benchmark-startup.ps1 -Runs 5
.EXAMPLE
.\desktop\benchmark-startup.ps1 -Executable $before,$after -ReturningProfile -Runs 5
#>
param(
    [ValidateCount(1, 2)][string[]]$Executable = (Join-Path $PSScriptRoot 'build/compose/binaries/main/app/Aurora/Aurora.exe'),
    [switch]$ReturningProfile,
    [ValidateRange(1, 100)][int]$Runs = 5,
    [ValidateRange(1, 300)][int]$TimeoutSeconds = 90
)

$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'The startup benchmark requires Windows.' }
$images = @(foreach ($path in $Executable) {
    $image = (Get-Item -LiteralPath $path).FullName
    if ([IO.Path]::GetFileName($image) -ne 'Aurora.exe' -or
        !(Test-Path -LiteralPath (Join-Path (Split-Path $image) 'app/Aurora.cfg'))) {
        throw 'Pass the packaged Aurora.exe inside an app image.'
    }
    $image
})

function Read-SharedText($path) {
    try {
        $stream = [IO.File]::Open($path, 'Open', 'Read', [IO.FileShare]'ReadWrite, Delete')
        try {
            $reader = [IO.StreamReader]::new($stream)
            try { $reader.ReadToEnd() } finally { $reader.Dispose() }
        } finally { $stream.Dispose() }
    } catch [IO.IOException] { return '' }
}

if (!('AuroraStartupProbe' -as [type])) {
    Add-Type @'
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

public class AuroraStartupProbe {
    private delegate bool WindowVisitor(IntPtr window, IntPtr data);
    [DllImport("user32")] private static extern bool EnumWindows(WindowVisitor visitor, IntPtr data);
    [DllImport("user32")] private static extern uint GetWindowThreadProcessId(IntPtr window, out int pid);
    [DllImport("user32")] private static extern bool IsWindowVisible(IntPtr window);
    [DllImport("user32")] private static extern bool IsIconic(IntPtr window);
    [DllImport("user32")] private static extern IntPtr MonitorFromWindow(IntPtr window, uint flags);
    [DllImport("user32")] private static extern bool GetWindowRect(IntPtr window, out Rect rect);
    [DllImport("user32", CharSet=CharSet.Unicode)] private static extern int GetClassName(IntPtr window, StringBuilder text, int size);
    [DllImport("user32", CharSet=CharSet.Unicode)] private static extern int GetWindowText(IntPtr window, StringBuilder text, int size);
    [DllImport("dwmapi")] private static extern int DwmGetWindowAttribute(IntPtr window, int attr, out int value, int size);
    private struct Rect { public int Left, Top, Right, Bottom; }

    // jpackage can spawn another Aurora.exe. Its JVM publishes its PID after acquiring
    // the instance lock, so remember when windows appeared even before the PID is known.
    public readonly Dictionary<int, long> FirstVisible = new Dictionary<int, long>();
    public readonly Dictionary<int, string> FirstClass = new Dictionary<int, string>();
    public long MainVisible = -1;

    public void Sample(Stopwatch clock, int appPid) {
        EnumWindows((window, ignored) => {
            int pid;
            GetWindowThreadProcessId(window, out pid);
            if ((FirstVisible.ContainsKey(pid) && pid != appPid) || !IsWindowVisible(window) ||
                IsIconic(window) || MonitorFromWindow(window, 0) == IntPtr.Zero) return true;
            Rect rect;
            int cloaked;
            if (!GetWindowRect(window, out rect) || rect.Right - rect.Left < 100 || rect.Bottom - rect.Top < 50 ||
                (DwmGetWindowAttribute(window, 14, out cloaked, 4) == 0 && cloaked != 0)) return true;
            var name = new StringBuilder(128);
            GetClassName(window, name, name.Capacity);
            if (!FirstVisible.ContainsKey(pid)) {
                FirstVisible[pid] = clock.ElapsedMilliseconds;
                FirstClass[pid] = name.ToString();
            }
            if (pid == appPid && MainVisible < 0 && name.ToString() == "SunAwtFrame") {
                GetWindowText(window, name, name.Capacity);
                if (name.ToString() == "Aurora") MainVisible = clock.ElapsedMilliseconds;
            }
            return true;
        }, IntPtr.Zero);
    }
}
'@
}

function Measure-Launch($image, $trialRoot, [int]$round, [int]$buildIndex, [switch]$Seed) {
    $startInfo = [Diagnostics.ProcessStartInfo]::new($image)
    $startInfo.UseShellExecute = $false
    $startInfo.RedirectStandardError = $true
    $startInfo.WorkingDirectory = Split-Path $image
    foreach ($name in 'APPDATA', 'LOCALAPPDATA', 'USERPROFILE', 'TEMP') {
        $dir = [IO.Directory]::CreateDirectory((Join-Path $trialRoot $name))
        $startInfo.Environment[$name] = $dir.FullName
    }
    $startInfo.Environment['TMP'] = $startInfo.Environment['TEMP']
    $startInfo.Environment['JAVA_TOOL_OPTIONS'] += ' "-Duser.home=' + $startInfo.Environment['USERPROFILE'] + '"'
    $appData = Join-Path $startInfo.Environment['LOCALAPPDATA'] 'Aurora'
    $portFile = Join-Path $appData 'instance.port'
    $logFile = Join-Path $appData 'logs/aurora.log'
    # Only a synthetic returning profile can have files from an earlier run.
    if ([IO.Directory]::Exists($appData)) {
        if ([IO.File]::Exists($portFile)) { [IO.File]::Delete($portFile) }
        if ([IO.File]::Exists($logFile)) { [IO.File]::Delete($logFile) }
    }
    $probe = [AuroraStartupProbe]::new()
    $appPid = 0
    $process = $null
    $runtime = $null
    $complete = $false
    try {
        $launchedAt = [datetime]::Now
        $clock = [Diagnostics.Stopwatch]::StartNew()
        $process = [Diagnostics.Process]::Start($startInfo)
        $process.BeginErrorReadLine()
        while ($clock.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
            if (!$appPid -and [IO.File]::Exists($portFile)) {
                $instance = Read-SharedText $portFile
                if ($instance -match '^\d+ \S+ (\d+)$') {
                    $child = [Diagnostics.Process]::GetProcessById([int]$Matches[1])
                    if ($child.Path -ne $image -or $child.StartTime -lt $process.StartTime) {
                        $child.Dispose()
                        throw 'Unexpected runtime process in the synthetic profile.'
                    }
                    $runtime = $child
                    $appPid = $child.Id
                }
            }
            if ($process.HasExited) { throw "Launcher exited early with code $($process.ExitCode)." }
            $probe.Sample($clock, $appPid)
            if ($probe.MainVisible -ge 0 -and [IO.File]::Exists($logFile)) {
                $log = Read-SharedText $logFile
                if ($log -match '(?m)^([\d-]+ [\d:.]+) D/AuroraMain: First frame \+\d+ ms') {
                    if ($Seed) {
                        $runtime.Refresh()
                        $modules = $runtime.Modules.ModuleName
                        if ($modules -contains 'jniavformat.dll' -and $modules -contains 'jniswresample.dll') {
                            $complete = $true
                            break
                        }
                        [Threading.Thread]::Sleep(100)
                        continue
                    }
                    $frameAt = [datetime]::ParseExact($Matches[1], 'yyyy-MM-dd HH:mm:ss.fff', [cultureinfo]::InvariantCulture)
                    $firstPid = $appPid
                    if ($probe.FirstVisible.ContainsKey($process.Id) -and
                        $probe.FirstVisible[$process.Id] -lt $probe.FirstVisible[$appPid]) { $firstPid = $process.Id }
                    [pscustomobject]@{
                        Build = [string][char](65 + $buildIndex)
                        Profile = if ($ReturningProfile) { 'Returning' } else { 'Fresh' }
                        Run = $round
                        FirstVisibleMs = $probe.FirstVisible[$firstPid]
                        FirstWindowClass = $probe.FirstClass[$firstPid]
                        MainVisibleMs = $probe.MainVisible
                        FrameCallbackMs = [long]($frameAt - $launchedAt).TotalMilliseconds
                    }
                    $complete = $true
                    break
                }
            }
            [Threading.Thread]::Sleep(10)
        }
        if (!$complete) {
            if ($Seed) { throw 'Timed out waiting for the FFmpeg cache to warm up.' }
            throw "Timed out waiting for the main frame in run $round."
        }
    } finally {
        if ($process) {
            # The jpackage launcher normally owns the JVM until it exits. Recover
            # its verified child if the launcher failed before the PID was published.
            if (!$runtime -and $process.HasExited) {
                $orphan = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($process.Id)" |
                    Where-Object { $_.ExecutablePath -eq $image -and $_.CreationDate -ge $launchedAt } |
                    Select-Object -First 1
                if ($orphan) { $runtime = Get-Process -Id $orphan.ProcessId -ErrorAction SilentlyContinue }
            }
            if (!$process.HasExited) { $process.Kill($true) }
            if (!$process.WaitForExit(5000)) { throw 'The benchmark launcher did not exit.' }
            $process.Dispose()
        }
        if ($runtime) {
            if (!$runtime.HasExited -and $runtime.Path -eq $image) { $runtime.Kill($true) }
            if (!$runtime.WaitForExit(5000)) { throw 'The benchmark JVM did not exit.' }
            $runtime.Dispose()
        }
    }
}

function Remove-TestDirectory($path, $parent) {
    if (!(Test-Path -LiteralPath $path)) { return }
    $resolved = (Get-Item -LiteralPath $path).FullName
    if ($resolved -ne $path -or [IO.Path]::GetDirectoryName($resolved) -ne $parent) { throw "Unexpected profile path $resolved." }
    for ($attempt = 1; ; $attempt++) {
        try {
            Remove-Item -LiteralPath $resolved -Recurse -Force
            return
        } catch {
            if ($attempt -ge 10) { throw }
            [Threading.Thread]::Sleep(200)
        }
    }
}

$tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$session = Join-Path $tempRoot ('aurora-startup-' + [guid]::NewGuid().ToString('N'))
$seeded = Join-Path $session 'returning'
try {
    if ($ReturningProfile) {
        foreach ($image in $images) { Measure-Launch $image $seeded -Seed }
    }
    for ($run = 1; $run -le $Runs; $run++) {
        $order = if ($images.Length -eq 1) { 0 } elseif ($run % 2) { 0, 1 } else { 1, 0 }
        foreach ($index in $order) {
            $trialRoot = if ($ReturningProfile) { $seeded } else { Join-Path $session "fresh-$run-$index" }
            Measure-Launch $images[$index] $trialRoot -Round $run -BuildIndex $index
            if (!$ReturningProfile) { Remove-TestDirectory $trialRoot $session }
        }
    }
} finally {
    Remove-TestDirectory $session $tempRoot
}
