package com.aurora.music.desktop

import com.aurora.music.data.Lyrics
import com.aurora.music.data.PreviewWindow
import com.aurora.music.desktop.audio.ResolvedStream
import com.aurora.music.desktop.audio.decode.FfmpegDecoder
import com.aurora.music.desktop.audio.decode.HttpOptions
import com.aurora.music.explore.SongEar
import com.aurora.music.explore.SoundMeter
import com.aurora.music.explore.SoundTraits
import com.aurora.music.explore.soundTraits
import com.aurora.music.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

// decodes the stretch a preview plays, without the player
class DesktopSongEar(private val resolve: (Song) -> ResolvedStream, private val lyrics: suspend (Song) -> Lyrics? = { null }) : SongEar {
    override fun open(asked: Boolean) = true

    override suspend fun hear(song: Song): SoundTraits? {
        val words = withTimeoutOrNull(LYRICS_MS) { try { lyrics(song) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } }
        return measure(song, words)?.let { (heard, start) -> soundTraits(heard, song, words, start) }
    }

    // with where in the song it listened
    suspend fun measure(song: Song, words: Lyrics?): Pair<SoundMeter.Measured, Long>? = coroutineScope {
        val interrupt = AtomicBoolean()
        // the decoder blocks, so being cancelled has to reach it
        val watch = launch { try { awaitCancellation() } finally { interrupt.set(true) } }
        try {
            withContext(Dispatchers.IO) {
                val stream = resolve(song)
                FfmpegDecoder.open(stream.url, HttpOptions(stream.headers, stream.userAgent, patient = false), interrupt).use { decoder ->
                    val start = PreviewWindow.startMs(decoder.info.durationMs.takeIf { it > 0 } ?: (song.durationSec * 1000L), words)
                    if (start > 0) decoder.seek(start)
                    val meter = SoundMeter(decoder.info.sampleRate, 2)
                    val samples = DoubleArray(BLOCK * 2)
                    val pcm = ShortArray(BLOCK * 2)
                    while (!meter.full && !interrupt.get()) {
                        val frames = decoder.read(samples)
                        if (frames < 0) break
                        for (i in 0 until frames * 2) pcm[i] = (samples[i].coerceIn(-1.0, 1.0) * 32767).toInt().toShort()
                        meter.feed(pcm, frames * 2)
                    }
                    if (interrupt.get()) null else meter.measure()?.let { it to start }
                }
            }
        } finally { watch.cancel() }
    }

    private companion object {
        const val BLOCK = 4096
        const val LYRICS_MS = 4_000L
    }
}
