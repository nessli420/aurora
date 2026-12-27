package com.aurora.music.data

import android.content.Context
import com.aurora.music.explore.SongEar
import com.aurora.music.explore.SoundMeter
import com.aurora.music.explore.SoundTraits
import com.aurora.music.explore.soundTraits
import com.aurora.music.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

// decodes the stretch a preview plays, without the player
class AndroidSongEar(private val context: Context, private val allowed: (Boolean) -> Boolean, private val audio: suspend (Song, File) -> String?, private val lyrics: suspend (Song) -> Lyrics?) : SongEar {
    override fun open(asked: Boolean) = allowed(asked)

    override suspend fun hear(song: Song): SoundTraits? = coroutineScope {
        val words = async { withTimeoutOrNull(LYRICS_MS) { runCatching { lyrics(song) }.getOrNull() } }
        val file = File(context.cacheDir, "ear-${UUID.randomUUID()}")
        try {
            val path = audio(song, file) ?: return@coroutineScope null
            val sung = words.await()
            // one of a cue sheet starts somewhere inside its file
            val own = CueClip.of(path)
            val from = PreviewWindow.startMs(song.durationSec * 1000L, sung)
            val start = from + (own?.startMs ?: 0)
            var meter: SoundMeter? = null
            val job = coroutineContext.job
            withContext(Dispatchers.IO) {
                AudioDecoder.decode(CueClip(own?.source ?: path, start, start + LENGTH_MS).url, { rate, channels -> if (meter == null) meter = SoundMeter(rate, channels) },
                    { pcm, length -> meter?.feed(pcm, length) }, { !job.isActive || meter?.full == true }, context)
            }
            meter?.measure()?.let { soundTraits(it, song, sung, from) }
        } finally { file.delete() }
    }

    private companion object {
        const val LYRICS_MS = 4_000L
        const val LENGTH_MS = SoundMeter.SECONDS * 1000L + 1_000
    }
}
