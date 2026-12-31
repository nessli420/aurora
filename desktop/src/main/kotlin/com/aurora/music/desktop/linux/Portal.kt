package com.aurora.music.desktop.linux

import com.aurora.music.R
import com.aurora.music.localization.appString
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.errors.NoReply
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import kotlin.math.roundToInt

private const val PORTAL_BUS = "org.freedesktop.portal.Desktop"
private const val PORTAL_PATH = "/org/freedesktop/portal/desktop"

private fun PortalSettings.value(namespace: String, key: String): Any? = runCatching { ReadOne(namespace, key).value }
    .recoverCatching {
        // an older portal refuses at once; one that hangs would only take its 20 seconds again
        if (it is NoReply) throw it
        Read(namespace, key).value.let { (it as? Variant<*>)?.value ?: it }
    }
    .getOrNull()

object PortalAccent {
    private const val NAMESPACE = "org.freedesktop.appearance"
    private const val KEY = "accent-color"

    fun read(bus: DBusConnection? = SessionBus.connection()): Int? =
        bus?.getRemoteObject(PORTAL_BUS, PORTAL_PATH, PortalSettings::class.java)?.let { ask(it) }

    internal fun ask(settings: PortalSettings): Int? = argb(settings.value(NAMESPACE, KEY))

    fun listen(onChange: (Int) -> Unit, bus: DBusConnection? = SessionBus.connection()): AutoCloseable? = runCatching {
        bus?.addSigHandler(PortalSettings.SettingChanged::class.java) { signal ->
            if (signal.namespace == NAMESPACE && signal.key == KEY) argb(signal.value.value)?.let(onChange)
        }
    }.getOrNull()

    internal fun argb(value: Any?): Int? {
        val parts = when (value) {
            is Struct -> value.parameters.toList()
            is Array<*> -> value.toList()
            is List<*> -> value
            else -> return null
        }.map { (it as? Number)?.toDouble() ?: return null }
        if (parts.size != 3 || parts.any { it !in 0.0..1.0 }) return null
        val (r, g, b) = parts.map { (it * 255).roundToInt() }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

object PortalColorScheme {
    private const val NAMESPACE = "org.freedesktop.appearance"
    private const val KEY = "color-scheme"

    fun dark(bus: DBusConnection? = SessionBus.connection()): Boolean? =
        bus?.getRemoteObject(PORTAL_BUS, PORTAL_PATH, PortalSettings::class.java)?.let { ask(it) }

    // 1 prefers dark, 2 prefers light and 0 has no preference, which desktops show as light
    internal fun ask(settings: PortalSettings): Boolean? = settings.value(NAMESPACE, KEY)?.let { (it as? Number)?.toInt() == 1 }
}

// whether the desktop wants things to stand still: animations turned off, or the power saver on
object PortalCalm {
    fun wanted(bus: DBusConnection? = SessionBus.connection()): Boolean {
        if (bus == null) return false
        return still(bus.getRemoteObject(PORTAL_BUS, PORTAL_PATH, PortalSettings::class.java)) || saving(bus)
    }

    // newer portals say it for every desktop, before that gnome and kde have their own switches
    internal fun still(settings: PortalSettings): Boolean = (settings.value("org.freedesktop.appearance", "reduced-motion") as? Number)?.toInt() == 1 ||
        settings.value("org.gnome.desktop.interface", "enable-animations") == false ||
        settings.value("org.kde.kdeglobals.KDE", "AnimationDurationFactor")?.toString()?.toDoubleOrNull() == 0.0

    private fun saving(bus: DBusConnection): Boolean = runCatching {
        bus.getRemoteObject(PORTAL_BUS, PORTAL_PATH, Properties::class.java).Get<Any>("org.freedesktop.portal.PowerProfileMonitor", "power-saver-enabled")
            .let { (it as? Variant<*>)?.value ?: it } == true
    }.getOrDefault(false)
}

class SleepInhibitor(private val connection: () -> DBusConnection? = SessionBus::connection) {
    private var release: (() -> Unit)? = null

    @Synchronized
    fun set(enabled: Boolean) {
        if (enabled == (release != null)) return
        if (!enabled) {
            release?.invoke()
            release = null
            return
        }
        val bus = connection() ?: return
        release = runCatching {
            val handle = bus.getRemoteObject(PORTAL_BUS, PORTAL_PATH, PortalInhibit::class.java)
                .Inhibit("", UInt32(SUSPEND), mapOf("reason" to Variant(appString(R.string.text_playing_music_af9695))))
            val close: () -> Unit = { runCatching { bus.getRemoteObject(PORTAL_BUS, handle.path, PortalRequest::class.java).Close() } }
            close
        }.getOrNull()
    }

    private companion object {
        const val SUSPEND = 4L
    }
}
