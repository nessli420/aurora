package com.aurora.music.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.AnimatedCover
import com.aurora.music.desktop.ui.LocalWindowShown
import com.aurora.music.desktop.video.VideoPlayer
import com.aurora.music.ui.screens.player.drawFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.AnimationDisposalMode
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.Data

data class CoverKey(val album: String, val artist: String, val path: String = "") {
    companion object {
        fun of(song: com.aurora.music.model.Song): CoverKey = CoverKey(song.album, song.artist, localPath(song))

        // a folder's name can pick a cover too, so a path that is not opened here keeps its last two parts
        fun localPath(song: com.aurora.music.model.Song): String = com.aurora.music.data.localFileOf(song)?.path
            ?: song.path.split('/', '\\').takeLast(2).joinToString("/")
    }
}

val LocalAnimatedCovers = androidx.compose.runtime.staticCompositionLocalOf<com.aurora.music.data.AnimatedCovers?> { null }

@Composable
internal fun AnimatedCoverLayer(cover: CoverKey, modifier: Modifier) {
    val covers = LocalAnimatedCovers.current ?: return
    val config by covers.config.collectAsStateWithLifecycle()
    val found by produceState<AnimatedCover?>(null, cover.album, cover.artist, cover.path, config) {
        value = covers.find(cover.album, cover.artist, cover.path)
    }
    val current = found ?: return
    key(current.file) {
        if (current.video) CoverVideo(current, modifier) else CoverAnimation(current, modifier)
    }
}

// muted looping video, center-cropped, shown once its first frame is ready
@Composable
private fun CoverVideo(cover: AnimatedCover, modifier: Modifier) {
    val player = remember(cover.file) { VideoPlayer(cover.file.absolutePath, loop = true, maxWidth = 720) }
    DisposableEffect(player) { onDispose { player.close() } }
    val shown = LocalWindowShown.current
    LaunchedEffect(player, shown) { if (shown) player.playWhileDrawn() }
    val frame by player.frame.collectAsStateWithLifecycle()
    val alpha by animateFloatAsState(if (frame != null) 1f else 0f, tween(400), label = "coverFade")
    Box(modifier.alpha(alpha).drawBehind { if (frame != null) drawFrame(player, crop = true) })
}

// a window in the tray draws nothing and often misses even the change of LocalWindowShown, so the decoder also rests when no frame comes
internal suspend fun VideoPlayer.playWhileDrawn(patienceMs: Long = 2_000) {
    try {
        while (!failed.value) {
            withFrameNanos { }
            play()
            while (!failed.value && withTimeoutOrNull(patienceMs) { withFrameNanos { } } != null) delay(patienceMs / 2)
            pause()
        }
    } finally {
        pause()
    }
}

// gif and animated webp through skia's own codec, each frame for its own duration
@Composable
private fun CoverAnimation(cover: AnimatedCover, modifier: Modifier) {
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    val shown by rememberUpdatedState(LocalWindowShown.current)
    LaunchedEffect(cover.file) {
        val frames = withContext(Dispatchers.IO) { runCatching { CoverFrames(cover.file.readBytes()) }.getOrNull() } ?: return@LaunchedEffect
        try {
            var due = System.nanoTime()
            while (true) {
                val next = withContext(Dispatchers.Default) { runCatching { frames.next() }.getOrNull() } ?: break
                frame = next.image
                if (frames.still) break
                due = maxOf(due + next.millis * 1_000_000L, System.nanoTime())
                withFrameNanos { } // comes once the window draws, so nothing is decoded for one in the tray
                delay((due - System.nanoTime()) / 1_000_000)
                if (!shown) snapshotFlow { shown }.first { it }
            }
        } finally {
            frames.close()
        }
    }
    Faded(frame, modifier)
}

// the frames come out in a few bitmaps that take turns: a fresh native image per frame piled up gigabytes between collections
internal class CoverFrames(bytes: ByteArray) : AutoCloseable {
    class Frame(val image: ImageBitmap, val millis: Int)

    private val codec = Data.makeFromBytes(bytes).use { Codec.makeFromData(it) }
    private val frames = codec.framesInfo
    private val info = codec.imageInfo.withColorAlphaType(ColorAlphaType.PREMUL) // later frames may be see-through when the first is not
    private val decoded = bitmap()
    private val ring = arrayOfNulls<Bitmap>(3)
    private var count = maxOf(frames.size, 1)
    private var index = 0
    private var slot = 0

    val still: Boolean get() = count == 1

    /** The next frame of the loop, null when not even the first is whole. A damaged file loops over what comes before the damage. */
    fun next(): Frame? {
        if (!decode(index)) {
            count = index
            index = 0
            if (count == 0 || !decode(0)) return null
        }
        val out = ring[slot] ?: bitmap().also { ring[slot] = it }
        slot = (slot + 1) % ring.size
        Canvas(out).use { it.writePixels(decoded, 0, 0) }
        val millis = frames.getOrNull(index)?.duration ?: 0
        index = (index + 1) % count
        return Frame(out.asComposeImageBitmap(), millis.coerceAtLeast(20))
    }

    // the bitmap still holds the frame before, without which skia would decode every frame this one builds on again
    private fun decode(index: Int): Boolean = try {
        if (index > 0 && frames[index - 1].disposalMethod != AnimationDisposalMode.RESTORE_PREVIOUS) codec.readPixels(decoded, index, index - 1)
        else codec.readPixels(decoded, index)
        true
    } catch (_: Exception) {
        false
    }

    private fun bitmap() = Bitmap().apply { check(allocPixels(info)) }

    // the bitmaps of the ring may still be on screen
    override fun close() {
        decoded.close()
        codec.close()
    }
}

@Composable
private fun Faded(frame: ImageBitmap?, modifier: Modifier) {
    val alpha by animateFloatAsState(if (frame != null) 1f else 0f, tween(400), label = "coverFade")
    frame?.let { Image(it, null, modifier.alpha(alpha), contentScale = ContentScale.Crop) }
}
