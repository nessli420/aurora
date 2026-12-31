package com.aurora.music.desktop.platform

import com.aurora.music.desktop.linux.PortalCalm
import com.aurora.music.desktop.linux.PortalColorScheme
import com.aurora.music.desktop.linux.PortalSettings
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.errors.NoReply
import org.freedesktop.dbus.errors.UnknownMethod
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemThemeTest {
    @Test fun aSwitchIsNoticedAndNoAnswerChangesNothing() = runBlocking {
        val answers = ArrayDeque(listOf(false, false, null, true, null, true, false))
        val seen = withTimeout(10_000) { SystemTheme.changes({ answers.removeFirstOrNull() }, everyMs = 1).take(3).toList() }
        assertEquals(listOf(false, true, false), seen)
    }

    private class Portal(private val value: Any?, private val refusal: DBusExecutionException? = null) : PortalSettings {
        val asked = mutableListOf<String>()
        override fun getObjectPath() = "/org/freedesktop/portal/desktop"
        override fun ReadOne(namespace: String, key: String): Variant<*> {
            asked += "$namespace $key"
            throw refusal ?: return Variant(value)
        }
        override fun Read(namespace: String, key: String): Variant<*> {
            asked += "old $namespace $key"
            return Variant(Variant(value ?: throw refusal!!))
        }
    }

    // a portal that only knows these settings
    private class Settings(vararg val known: Pair<String, Any>) : PortalSettings {
        override fun getObjectPath() = "/org/freedesktop/portal/desktop"
        override fun ReadOne(namespace: String, key: String): Variant<*> = Variant(known.toMap()["$namespace $key"] ?: throw DBusExecutionException("Requested setting not found"))
        override fun Read(namespace: String, key: String): Variant<*> = Variant(ReadOne(namespace, key))
    }

    @Test fun aLinuxDesktopSaysWhetherItHoldsStill() {
        assertEquals(false, PortalCalm.still(Settings()))
        assertEquals(true, PortalCalm.still(Settings("org.freedesktop.appearance reduced-motion" to UInt32(1))))
        assertEquals(false, PortalCalm.still(Settings("org.freedesktop.appearance reduced-motion" to UInt32(0), "org.gnome.desktop.interface enable-animations" to true)))
        assertEquals(true, PortalCalm.still(Settings("org.gnome.desktop.interface enable-animations" to false)))
        assertEquals(true, PortalCalm.still(Settings("org.kde.kdeglobals.KDE AnimationDurationFactor" to "0")))
        assertEquals(false, PortalCalm.still(Settings("org.kde.kdeglobals.KDE AnimationDurationFactor" to "1.0")))
    }

    @Test fun aLinuxDesktopSaysWhetherItIsDark() {
        val portal = Portal(UInt32(1))
        assertEquals(true, PortalColorScheme.ask(portal))
        assertEquals(listOf("org.freedesktop.appearance color-scheme"), portal.asked)
        assertEquals(false, PortalColorScheme.ask(Portal(UInt32(0))))
        assertEquals(false, PortalColorScheme.ask(Portal(UInt32(2))))
        assertEquals(true, PortalColorScheme.ask(Portal(UInt32(1), UnknownMethod("ReadOne"))))
        val hanging = Portal(null, NoReply("No reply within specified time"))
        assertNull(PortalColorScheme.ask(hanging))
        assertEquals(1, hanging.asked.size)
    }
}
