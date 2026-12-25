package com.aurora.music.desktop.platform

import com.aurora.music.diagnostics.DiagnosticProbe
import com.aurora.music.diagnostics.DiagnosticProbes
import java.awt.GraphicsEnvironment
import java.lang.management.ManagementFactory
import javax.swing.SwingUtilities

/** What a diagnostic says about the computer. Nothing that tells whose it is. */
internal fun deviceFacts(paths: DesktopPaths): List<String> {
    val runtime = Runtime.getRuntime()
    val physical = (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
    return listOfNotNull(
        "aurora: ${BuildInfo.VERSION_NAME}${if (System.getProperty("jpackage.app-version") == null) " (not packaged)" else ""}",
        "system: ${System.getProperty("os.name")} ${System.getProperty("os.version")}, ${System.getProperty("os.arch")}",
        "java: ${System.getProperty("java.vm.name")} ${Runtime.version().run { "${feature()}.${interim()}.${update()}" }}, renderer ${System.getProperty("skiko.renderApi") ?: "automatic"}",
        "language: ${com.aurora.music.localization.AppStrings.locale.toLanguageTag()}",
        "processors: ${runtime.availableProcessors()}",
        physical?.let { "memory: ${DiagnosticProbes.mb(it.freeMemorySize)} free of ${DiagnosticProbes.mb(it.totalMemorySize)}" },
        "storage: ${DiagnosticProbes.mb(paths.local.usableSpace)} free",
        if (GraphicsEnvironment.isHeadless()) null else "screens: " + GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.joinToString {
            val scale = it.defaultConfiguration.defaultTransform.scaleX
            "${it.displayMode.width}x${it.displayMode.height} at ${it.displayMode.refreshRate} Hz, scale $scale"
        },
        "running for: ${ManagementFactory.getRuntimeMXBean().uptime / 1000} s",
    )
}

internal fun appProbes(): List<DiagnosticProbe> {
    var drawing: Thread? = null
    return listOf(
        DiagnosticProbes.memory(),
        DiagnosticProbes.freezes({ drawing }) { answer -> SwingUtilities.invokeLater { drawing = Thread.currentThread(); answer() } },
    )
}
