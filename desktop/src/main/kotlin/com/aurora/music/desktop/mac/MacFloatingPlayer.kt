package com.aurora.music.desktop.mac

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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
        if (!hovered) { delay(MOVE_MS.toLong()); large = false }
    }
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
        update = { window -> top.bounds(large).let { if (window.bounds != it) window.bounds = it } },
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
            // until then macos keeps a window below the menu bar
            window.bounds = top.bounds(large)
        }
        theme { Island(player, top, open, onHover = { hovered = it }, onShow) }
    }
}

@Composable
internal fun Island(player: PlayerController, top: TopEdge, open: Boolean, onHover: (Boolean) -> Unit, onShow: () -> Unit) {
    val state by remember(player) { player.settledState }.collectAsState(player.state.value.settled())
    val song = state.shown
    val target = top.bounds(open)
    val width by animateDpAsState(target.width.dp, tween(MOVE_MS), label = "islandWidth")
    val height by animateDpAsState(target.height.dp, tween(MOVE_MS), label = "islandHeight")
    val corner by animateDpAsState(if (open) 24.dp else 10.dp, tween(MOVE_MS), label = "islandCorner")
    val colors = MaterialTheme.colorScheme
    // always black like the notch, whatever the theme, so its text and a dark accent have to be light
    val accent = if (colors.primary.luminance() < 0.2f) Color.White else colors.primary
    MaterialTheme(colors.copy(primary = accent, onPrimary = if (accent.luminance() > 0.4f) Color.Black else Color.White,
        onSurface = Color.White, onSurfaceVariant = Color.White.copy(alpha = 0.7f)), MaterialTheme.shapes, MaterialTheme.typography) {
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            Column(
                Modifier.size(width, height).clip(RoundedCornerShape(bottomStart = corner, bottomEnd = corner)).background(Color.Black)
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val at = event.changes.first().position
                                val inside = at.x >= 0 && at.y >= 0 && at.x < size.width && at.y < size.height
                                // a drag of the seek bar may leave the player before it ends
                                onHover(event.buttons.isPrimaryPressed || inside && event.type != PointerEventType.Exit)
                            }
                        }
                    },
            ) {
                AnimatedVisibility(!open, enter = fadeIn(tween(MOVE_MS)), exit = ExitTransition.None) { Row(Modifier.fillMaxWidth().height(top.height.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(song.artworkUrl, song.accent, Modifier.size((top.height - 8).coerceAtMost(24).dp), corner = 5.dp)
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp), Alignment.Center) {
                        if (top.notch == 0) MarqueeText(song.title, MaterialTheme.typography.labelMedium, Color.White, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(if (state.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause, null, Modifier.size(16.dp), tint = accent)
                } }
                AnimatedVisibility(open, enter = fadeIn(tween(MOVE_MS)), exit = fadeOut(tween(MOVE_MS / 2))) { Controls(player, top.openTop, onShow) }
            }
        }
    }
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

private const val MOVE_MS = 220
private const val OPEN_AFTER_MS = 80L
private const val CLOSE_AFTER_MS = 250L
private const val SCREEN_CHECK_MS = 3_000L
// NSStatusWindowLevel; the menu bar itself is 24
private const val ABOVE_MENU_BAR = 25L
// can join all spaces, stationary, ignores cycle. without full screen auxiliary it stays off full screen apps
private const val ON_EVERY_SPACE = 1L or 16L or 64L
