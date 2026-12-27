package com.aurora.music.desktop.mac

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Window
import com.aurora.music.R
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.desktop.player.settledState
import com.aurora.music.desktop.player.shown
import com.aurora.music.localization.appString
import com.aurora.music.model.accent
import com.aurora.music.ui.components.Artwork
import com.aurora.music.ui.components.DockSeek
import com.aurora.music.ui.components.DockTransport
import com.aurora.music.ui.components.MarqueeText
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Toolkit
import kotlin.math.roundToInt

/** The middle of the main screen's top edge, in points. [notch] is the width of the camera housing, 0 without one. */
internal data class TopEdge(val screen: Rectangle, val height: Int, val notch: Int) {
    // on both sides of a notch there is room for the cover and the play state; without one the title goes between them
    val closedWidth: Int get() = if (notch > 0) notch + 2 * EAR else CLOSED_WIDTH

    // the open controls start below a notch, and near the top edge without one
    val openTop: Int get() = if (notch > 0) height else 10

    fun bounds(open: Boolean): Rectangle {
        val width = if (open) maxOf(OPEN_WIDTH, closedWidth) else closedWidth
        return Rectangle(screen.x + (screen.width - width) / 2, screen.y, width, if (open) openTop + OPEN_HEIGHT else height)
    }

    companion object {
        const val EAR = 40
        const val CLOSED_WIDTH = 230
        const val OPEN_WIDTH = 380
        const val OPEN_HEIGHT = 152
        // a menu bar that hides itself leaves no inset
        const val MIN_HEIGHT = 24

        suspend fun read(): TopEdge {
            val config = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
            val (housing, notch) = notch()
            val bar = Toolkit.getDefaultToolkit().getScreenInsets(config).top
            return TopEdge(config.bounds, maxOf(bar, housing, MIN_HEIGHT), notch)
        }

        // the first screen is the one with the menu bar, which is also java's default one
        private suspend fun notch(): Pair<Int, Int> {
            val found = CompletableDeferred<Pair<Int, Int>>()
            ObjC.onMain {
                found.complete(runCatching {
                    val screen = ObjC.msg(ObjC.msg(ObjC.cls("NSScreen"), "screens"), "firstObject")!!
                    // top, left, bottom, right; then x, y, width, height
                    val height = doubles(screen, "safeAreaInsets")[0]
                    if (height <= 0) 0 to 0
                    else height.roundToInt() to (doubles(screen, "frame")[2] - doubles(screen, "auxiliaryTopLeftArea")[2] -
                        doubles(screen, "auxiliaryTopRightArea")[2]).roundToInt()
                }.getOrDefault(0 to 0))
            }
            return found.await()
        }

        // key-value coding boxes a struct, which spares the two ways arm and intel return one
        private fun doubles(of: Pointer, key: String): DoubleArray = Memory(4L * Double.SIZE_BYTES).let { out ->
            ObjC.msgVoid(ObjC.msg(of, "valueForKey:", ObjC.string(key))!!, "getValue:size:", out, out.size())
            out.getDoubleArray(0, 4)
        }
    }
}

/** The playing song in the middle of the menu bar, around the notch where there is one; pointing at it opens the controls. */
@Composable
fun MacFloatingPlayer(player: PlayerController, onShow: () -> Unit, theme: @Composable (@Composable () -> Unit) -> Unit) {
    // screens come, go and change their scale while aurora runs
    val edge by produceState<TopEdge?>(null) { while (true) { value = TopEdge.read(); delay(SCREEN_CHECK_MS) } }
    val top = edge ?: return
    var hovered by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    // the window is large only while the player is open, so it never lies over anything unseen
    var large by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        delay(if (hovered) OPEN_AFTER_MS else CLOSE_AFTER_MS)
        if (hovered) large = true
        open = hovered
        // a window that changes its size drops a frame, so that waits until nothing moves
        if (!hovered) { delay(MOVE_MS + SETTLE_MS); large = false }
    }
    val target by rememberUpdatedState(top.bounds(large))
    Window(
        visible = true,
        create = {
            ComposeWindow().apply {
                title = "Aurora"
                // a popup never brings aurora to the front or takes the keyboard from the app in use
                type = java.awt.Window.Type.POPUP
                focusableWindowState = false
                isUndecorated = true
                isTransparent = true
                isResizable = false
                bounds = top.bounds(false)
            }
        },
        dispose = ComposeWindow::dispose,
        update = { window -> if (window.bounds != target) window.bounds = target },
    ) {
        LaunchedEffect(window) {
            while (!window.isDisplayable || window.windowHandle == 0L) delay(16)
            val handle = Pointer(window.windowHandle)
            val raised = CompletableDeferred<Unit>()
            ObjC.onMain {
                ObjC.msgVoid(handle, "setLevel:", ABOVE_MENU_BAR)
                ObjC.msgVoid(handle, "setCollectionBehavior:", ON_EVERY_SPACE)
                raised.complete(Unit)
            }
            raised.await()
            // until then macos keeps a window below the menu bar, and may push it back there when screens or spaces change.
            // java skips a move to where it believes the window is, so the first one takes a detour
            window.setLocation(target.x, target.y + 1)
            while (true) {
                if (window.bounds != target) window.bounds = target
                delay(PLACE_CHECK_MS)
            }
        }
        // being on every space, the window would also lie over the apps in full screen
        val covered by ActiveSpace.fullScreen.collectAsState()
        LaunchedEffect(window, covered) {
            while (!window.isDisplayable || window.windowHandle == 0L) delay(16)
            val handle = Pointer(window.windowHandle)
            ObjC.onMain {
                ObjC.msgVoid(handle, "setAlphaValue:", if (covered) 0.0 else 1.0)
                ObjC.msgVoid(handle, "setIgnoresMouseEvents:", covered)
            }
        }
        theme { Island(player, top, open, onHover = { hovered = it }, onShow) }
    }
}

@Composable
internal fun Island(player: PlayerController, top: TopEdge, open: Boolean, onHover: (Boolean) -> Unit, onShow: () -> Unit) {
    val state by remember(player) { player.settledState }.collectAsState(player.state.value.settled())
    val song = state.shown
    val closed = top.bounds(false)
    val opened = top.bounds(true)
    // the player is laid out once, at both sizes, and only its outline and fades move: a new layout for every frame stutters
    val moved = animateFloatAsState(if (open) 1f else 0f, tween(MOVE_MS), label = "island")
    val outline = remember(closed.size, opened.size) { IslandShape(closed.size, opened.size) { moved.value } }
    val showClosed by remember { derivedStateOf { moved.value < 1f } }
    val showOpen by remember { derivedStateOf { moved.value > 0f } }
    val colors = MaterialTheme.colorScheme
    // always black like the notch, whatever the theme, so its text and a dark accent have to be light
    val accent = if (colors.primary.luminance() < 0.2f) Color.White else colors.primary
    MaterialTheme(colors.copy(primary = accent, onPrimary = if (accent.luminance() > 0.4f) Color.Black else Color.White,
        onSurface = Color.White, onSurfaceVariant = Color.White.copy(alpha = 0.7f)), MaterialTheme.shapes, MaterialTheme.typography) {
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            // wider than the window while that is still small
            Box(
                Modifier.wrapContentSize(Alignment.TopCenter, unbounded = true).size(opened.width.dp, opened.height.dp)
                    .graphicsLayer { shape = outline; clip = true }.background(Color.Black)
                    .pointerInput(outline) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val inside = outline.bounds(size.toSize(), this).contains(event.changes.first().position)
                                // a drag of the seek bar may leave the player before it ends
                                onHover(event.buttons.isPrimaryPressed || inside && event.type != PointerEventType.Exit)
                            }
                        }
                    },
                Alignment.TopCenter,
            ) {
                if (showOpen) Box(Modifier.graphicsLayer { alpha = ((moved.value - 0.35f) / 0.65f).coerceIn(0f, 1f) }) { Controls(player, top.openTop, onShow) }
                if (showClosed) Row(Modifier.width(closed.width.dp).height(top.height.dp).graphicsLayer { alpha = (1f - moved.value / 0.35f).coerceIn(0f, 1f) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Artwork(song.artworkUrl, song.accent, Modifier.size((top.height - 8).coerceAtMost(24).dp), corner = 5.dp)
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp), Alignment.Center) {
                        if (top.notch == 0) MarqueeText(song.title, MaterialTheme.typography.labelMedium, Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(if (state.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause, null, Modifier.size(16.dp), tint = accent)
                }
            }
        }
    }
}

/** The part of the open player that shows, from [closed] at 0 to [opened] at 1, held at the middle of the top edge. */
private class IslandShape(private val closed: Dimension, private val opened: Dimension, private val at: () -> Float) : Shape {
    fun bounds(size: Size, density: Density): Rect = with(density) {
        val width = lerp(closed.width.toFloat(), opened.width.toFloat(), at()).dp.toPx()
        Rect((size.width - width) / 2, 0f, (size.width + width) / 2, lerp(closed.height.toFloat(), opened.height.toFloat(), at()).dp.toPx())
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = CornerRadius(with(density) { lerp(10f, 24f, at()).dp.toPx() })
        return Outline.Rounded(RoundRect(bounds(size, density), bottomLeft = corner, bottomRight = corner))
    }
}

/** Whether the space in front belongs to an app in full screen. The window server knows, but only its private calls say so. */
private object ActiveSpace {
    @Suppress("FunctionName")
    private interface WindowServer : Library {
        fun CGSMainConnectionID(): Int
        fun CGSGetActiveSpace(connection: Int): Long
        fun CGSSpaceGetType(connection: Int, space: Long): Int
    }

    private fun interface Changed : Callback {
        fun invoke(self: Pointer, cmd: Pointer, notification: Pointer)
    }

    private val server: WindowServer by lazy { Native.load("CoreGraphics", WindowServer::class.java) }
    private val state = MutableStateFlow(false)
    // referenced for good, as macos calls it for as long as aurora runs
    private val changed = Changed { _, _, _ -> read() }

    val fullScreen: StateFlow<Boolean> by lazy {
        ObjC.onMain {
            val observer = ObjC.msg(ObjC.msg(ObjC.subclass("AuroraSpaceObserver", mapOf("changed:" to (changed to "v@:@"))), "alloc"), "init")
            val center = ObjC.msg(ObjC.msg(ObjC.cls("NSWorkspace"), "sharedWorkspace"), "notificationCenter")!!
            ObjC.msgVoid(center, "addObserver:selector:name:object:", observer, ObjC.sel("changed:"),
                ObjC.string("NSWorkspaceActiveSpaceDidChangeNotification"), null)
            read()
        }
        state
    }

    // shortcut: with several screens this is the space of the one in use, ask for the menu bar's own if that ever bothers anyone
    private fun read() {
        val connection = server.CGSMainConnectionID()
        state.value = server.CGSSpaceGetType(connection, server.CGSGetActiveSpace(connection)) == FULL_SCREEN_SPACE
    }

    private const val FULL_SCREEN_SPACE = 4
}

@Composable
private fun Controls(player: PlayerController, top: Int, onShow: () -> Unit) {
    val state by player.state.collectAsState()
    val song = state.shown
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, top = top.dp, end = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = appString(R.string.text_show_d97d1e), onClick = onShow),
                verticalAlignment = Alignment.CenterVertically) {
                Artwork(song.artworkUrl, song.accent, Modifier.size(56.dp), corner = 10.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    MarqueeText(song.title, MaterialTheme.typography.titleSmall, Color.White, fontWeight = FontWeight.Bold)
                    MarqueeText(song.artist, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!state.isLive) IconButton(onClick = player::toggleLikeCurrent) {
                Icon(if (state.isCurrentLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, appString(R.string.text_like_c7e02c),
                    Modifier.size(20.dp), tint = if (state.isCurrentLiked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DockSeek(state, player::seekTo, showTimes = true)
        DockTransport(state.isMix, state, player::togglePlay, player::previous, player::next, player::seekTo, player::toggleShuffle, player::cycleRepeat)
    }
}

private const val MOVE_MS = 260
private const val SETTLE_MS = 120L
private const val OPEN_AFTER_MS = 80L
private const val CLOSE_AFTER_MS = 250L
private const val PLACE_CHECK_MS = 500L
private const val SCREEN_CHECK_MS = 3_000L
// NSStatusWindowLevel; the menu bar itself is 24
private const val ABOVE_MENU_BAR = 25L
// can join all spaces, stationary, ignores cycle
private const val ON_EVERY_SPACE = 1L or 16L or 64L
