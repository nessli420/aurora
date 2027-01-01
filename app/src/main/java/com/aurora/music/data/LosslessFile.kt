package com.aurora.music.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.Id3Decoder
import com.aurora.music.playback.lossless.ChannelSource
import com.aurora.music.playback.lossless.LosslessReader
import com.aurora.music.playback.lossless.LosslessTags
import com.aurora.music.playback.lossless.UnsupportedLosslessException
import java.io.Closeable
import java.io.File
import java.io.FileInputStream

/** A file on the phone that Aurora decodes itself because Android has no reader for it. */
internal class LosslessFile private constructor(private val open: Closeable, private val source: ChannelSource, val reader: LosslessReader) : Closeable {
    override fun close() = open.close()

    @OptIn(UnstableApi::class)
    fun tags(): DsdTags {
        val info = reader.info
        val tags = LosslessTags.read(source)
        val builder = MediaMetadata.Builder()
        for (bytes in tags.id3) Id3Decoder().decode(bytes, bytes.size)?.let { found -> repeat(found.length()) { found[it].populateMediaMetadata(builder) } }
        val id3 = builder.build()
        fun text(vararg names: String) = names.firstNotNullOfOrNull { tags.texts[it] }
        fun number(vararg names: String) = text(*names)?.trim()?.takeWhile(Char::isDigit)?.toIntOrNull()
        return DsdTags(id3.title?.toString() ?: text("TITLE"), id3.artist?.toString() ?: text("ARTIST"), id3.albumTitle?.toString() ?: text("ALBUM"),
            id3.albumArtist?.toString() ?: text("ALBUM ARTIST", "ALBUMARTIST"), id3.genre?.toString() ?: text("GENRE"),
            id3.trackNumber ?: number("TRACK", "TRACKNUMBER"), id3.discNumber ?: number("DISC", "DISCNUMBER"),
            id3.releaseYear ?: id3.recordingYear ?: text("YEAR", "DATE")?.take(4)?.toIntOrNull(), info.durationUs, info.sampleRate, info.channels,
            info.bits, (source.length * 8 * info.sampleRate / info.frames / 1000).toInt())
    }

    companion object {
        /** null when it is none of these files. Throws [UnsupportedLosslessException] for a kind that does not play. */
        fun open(context: Context?, address: String): LosslessFile? {
            val uri = Uri.parse(address)
            val stream = when {
                address.startsWith("content://") -> (context ?: return null).contentResolver.openFileDescriptor(uri, "r")?.let(::DescriptorStream) ?: return null
                address.startsWith("file:") -> FileInputStream(uri.path ?: return null)
                address.startsWith("/") -> FileInputStream(File(address))
                else -> return null
            }
            var kept = false
            try {
                val source = ChannelSource(stream.channel)
                val reader = LosslessReader.open(source) ?: return null
                kept = true
                return LosslessFile(stream, source, reader)
            } finally { if (!kept) stream.close() }
        }
    }

    // closes the descriptor with the stream
    private class DescriptorStream(private val descriptor: android.os.ParcelFileDescriptor) : FileInputStream(descriptor.fileDescriptor) {
        override fun close() { super.close(); descriptor.close() }
    }
}
