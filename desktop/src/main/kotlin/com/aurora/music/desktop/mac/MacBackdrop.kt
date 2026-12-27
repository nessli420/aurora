package com.aurora.music.desktop.mac

import androidx.compose.ui.awt.ComposeWindow
import com.aurora.music.util.AppLog
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.jetbrains.skiko.SkiaLayer
import java.awt.Color
import java.awt.Component
import java.awt.Container
import javax.swing.JComponent

/**
 * The translucent window on macOS: the window server blurs whatever is behind the window and compose draws over it with
 * a transparent surface. The public NSVisualEffectView only comes with one heavy blur and its own grey, so clear and
 * frosted looked the same and hid most of what was behind; this is the call terminals use for the same reason.
 */
object MacBackdrop {
    private const val TAG = "MacBackdrop"
    // clear keeps shapes readable, frosted leaves only their colour
    private const val CLEAR_RADIUS = 6
    private const val FROSTED_RADIUS = 60

    @Suppress("FunctionName")
    private interface WindowServer : Library {
        fun CGSMainConnectionID(): Int
        fun CGSSetWindowBackgroundBlurRadius(connection: Int, window: Int, radius: Int): Int
    }

    private val server: WindowServer by lazy { Native.load("CoreGraphics", WindowServer::class.java) }
    private val originals = java.util.WeakHashMap<Component, Pair<Boolean?, Color?>>()
    private val clear = Color(0, 0, 0, 0)

    fun prepare(window: ComposeWindow) {
        runCatching { window.find(SkiaLayer::class.java)?.transparency = true }
    }

    /** Must run on the AWT event thread; returns whether the window is now translucent. */
    fun apply(window: ComposeWindow, enabled: Boolean, frosted: Boolean): Boolean {
        val handle = window.windowHandle
        if (handle == 0L) return false
        return runCatching {
            val layer = window.find(SkiaLayer::class.java) ?: return false
            layer.transparency = enabled
            window.clearSwing(enabled)
            // frames with a title bar refuse a translucent background through the public api, so the peer is told directly
            val accessor = Class.forName("sun.awt.AWTAccessor").getMethod("getComponentAccessor").invoke(null)
            val peer = Class.forName("sun.awt.AWTAccessor\$ComponentAccessor").getMethod("getPeer", Component::class.java).invoke(accessor, window)
            // the peer also paints the frame's own background, which a decorated frame won't let go clear the public way
            peer?.javaClass?.getMethod("setBackground", Color::class.java)?.invoke(peer, if (enabled) clear else window.background)
            peer?.javaClass?.getMethod("setOpaque", Boolean::class.javaPrimitiveType)?.invoke(peer, !enabled)
            val radius = if (!enabled) 0 else if (frosted) FROSTED_RADIUS else CLEAR_RADIUS
            val connection = server.CGSMainConnectionID()
            ObjC.onMain {
                val nsWindow = Pointer(handle)
                val result = server.CGSSetWindowBackgroundBlurRadius(connection, ObjC.msgLong(nsWindow, "windowNumber").toInt(), radius)
                AppLog.d(TAG, "backdrop ${if (!enabled) "off" else if (frosted) "frosted" else "clear"}, " +
                    "blur $radius (result $result), window opaque=${ObjC.msgLong(nsWindow, "isOpaque") and 0xff}")
            }
            layer.needRedraw()
            window.repaint()
            enabled
        }.onFailure { AppLog.w(TAG, "The translucent window could not be set up", it) }.getOrDefault(false)
    }

    // awt paints every part's background, compose's canvas included, behind compose's surface
    private fun Container.clearSwing(on: Boolean) {
        descendants().filter { it !== this }.forEach { part ->
            if (on) {
                originals.getOrPut(part) { (part as? JComponent)?.isOpaque to part.background }
                (part as? JComponent)?.isOpaque = false
                part.background = clear
            } else originals.remove(part)?.let { (opaque, background) ->
                if (opaque != null) (part as JComponent).isOpaque = opaque
                part.background = background
            }
        }
    }

    private fun Component.descendants(): List<Component> =
        listOf(this) + ((this as? Container)?.components?.flatMap { it.descendants() } ?: emptyList())

    private fun <T> Container.find(type: Class<T>): T? {
        components.forEach { child ->
            if (type.isInstance(child)) return type.cast(child)
            if (child is Container) child.find(type)?.let { return it }
        }
        return null
    }
}
