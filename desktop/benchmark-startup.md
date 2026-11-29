# Windows startup benchmark

A Windows 11 user reported waiting up to ten seconds for Aurora's first window. These historical measurements compare the baseline with commit `4fd12a92`, which added a launcher splash and deferred startup work. The current Windows launcher opens the main window directly. [Issue #50](https://github.com/nessli420/aurora/issues/50)

## Results

Median elapsed time from starting the packaged launcher, in milliseconds. Brackets give the minimum and maximum across runs. [All 26 launches](benchmark-startup.csv)

| Profile | Milestone | Before | After |
| --- | --- | ---: | ---: |
| Empty, 8 launches per build | First visible window | 2,458 [2,298–2,671] | 38 [29–49] |
| | Main window visible | 2,458 [2,298–2,671] | 2,030.5 [1,955–2,409] |
| | First Compose frame callback | 2,418.5 [2,252–2,624] | 1,937.5 [1,875–2,336] |
| Returning, 5 launches per build | First visible window | 2,163 [2,031–2,445] | 37 [29–45] |
| | Main window visible | 2,163 [2,031–2,445] | 1,931 [1,878–1,974] |
| | First Compose frame callback | 2,117 [1,981–2,388] | 1,848 [1,797–1,897] |

The baseline was commit `f8b28dc1176b`. Both builds used the same JDK 21.0.13 and ran on Windows 11 Pro build 26200, a Ryzen 5 7600X, 32 GB RAM and NVMe storage. Each observation started a new process. The script alternated which build ran first in each pair. Empty-profile runs used a new directory each time. Returning-profile runs reused a synthetic signed-out profile after both builds had loaded the native FFmpeg libraries.

The script polls Windows every 10 ms. It records the first visible application window and the first visible AWT frame titled Aurora. The Compose callback comes from the application log and can precede Windows reporting the frame as visible. None of these timestamps measures input latency.

Windows kept its filesystem cache between runs. A separate exploratory launch from a newly copied build took about 10 seconds to show the splash while other tests were running. The repeated-launch medians do not establish first-install or post-reboot performance.

## Reproduce

Use an interactive Windows desktop and PowerShell 7.2 or newer. Run the packaging command in each revision and keep both complete app-image directories. Point the benchmark at their executables.

```powershell
.\gradlew.bat :desktop:createDistributable

$before = 'C:\bench\before\Aurora\Aurora.exe'
$after = 'C:\bench\after\Aurora\Aurora.exe'
.\desktop\benchmark-startup.ps1 -Executable $before,$after -Runs 8 |
    Export-Csv fresh.csv -NoTypeInformation
.\desktop\benchmark-startup.ps1 -Executable $before,$after -ReturningProfile -Runs 5 |
    Export-Csv returning.csv -NoTypeInformation
```

The CSV labels the first executable A and the second B. Running the script without arguments measures the current checkout's packaged app.
