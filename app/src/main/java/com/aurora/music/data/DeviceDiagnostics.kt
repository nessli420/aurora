package com.aurora.music.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.aurora.music.BuildConfig
import com.aurora.music.diagnostics.DiagnosticProbe
import com.aurora.music.diagnostics.DiagnosticProbes
import com.aurora.music.util.FileLog
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the app always writes down by itself. Private to the app, and left out of the system's backups. */
internal fun appLogOf(context: Context) = FileLog(File(context.noBackupFilesDir, "logs"), maxBytes = 512L * 1024, keep = 2, echo = false)

/** What a diagnostic says about the phone. Nothing that tells whose it is. */
internal fun deviceFacts(context: Context): List<String> {
    val power = context.getSystemService(PowerManager::class.java)
    val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
    return listOf(
        "aurora: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})",
        "device: ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SUPPORTED_ABIS.firstOrNull()}",
        "system: Android ${Build.VERSION.RELEASE}, api ${Build.VERSION.SDK_INT}, patch ${Build.VERSION.SECURITY_PATCH}",
        "language: ${com.aurora.music.localization.AppStrings.locale.toLanguageTag()}",
        "memory: ${DiagnosticProbes.mb(memory.availMem)} free of ${DiagnosticProbes.mb(memory.totalMem)}${if (memory.lowMemory) ", low" else ""}",
        "storage: ${DiagnosticProbes.mb(context.filesDir.usableSpace)} free",
        "network: ${network(context)}",
        "battery: ${battery(context)}${if (power.isPowerSaveMode) ", battery saver on" else ""}, " +
            if (power.isIgnoringBatteryOptimizations(context.packageName)) "not restricted" else "the system may restrict Aurora in the background",
    ) + lastExits(context)
}

internal fun appProbes(): List<DiagnosticProbe> {
    val main = Handler(Looper.getMainLooper())
    return listOf(
        DiagnosticProbes.memory { "native ${DiagnosticProbes.mb(Debug.getNativeHeapAllocatedSize())}" },
        DiagnosticProbes.freezes({ Looper.getMainLooper().thread }) { main.post(it) },
    )
}

internal fun network(context: Context): String {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val now = manager.getNetworkCapabilities(manager.activeNetwork) ?: return "none"
    val kinds = listOf(NetworkCapabilities.TRANSPORT_WIFI to "wi-fi", NetworkCapabilities.TRANSPORT_CELLULAR to "mobile data", NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet",
        NetworkCapabilities.TRANSPORT_VPN to "vpn").filter { now.hasTransport(it.first) }.joinToString(" + ") { it.second }.ifEmpty { "other" }
    return kinds + (if (now.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "" else ", no internet") +
        (if (now.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) "" else ", metered")
}

private fun battery(context: Context): String {
    val battery = context.getSystemService(BatteryManager::class.java)
    return "${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (battery.isCharging) ", charging" else ""}"
}

/** Why the app went away the last few times, which only the system knows when it was not a crash. */
private fun lastExits(context: Context): List<String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
    val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    return context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 5).map { exit ->
        val why = when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> "not responding"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "the system needed memory"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too much of the device"
            ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "closed by hand"
            ApplicationExitInfo.REASON_SIGNALED -> "killed with signal ${exit.status}"
            ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission changed"
            else -> "reason ${exit.reason}"
        }
        "went away: ${stamp.format(Instant.ofEpochMilli(exit.timestamp))}, $why" +
            if (exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) ", while in use" else ", in the background"
    }
}
