package com.aurora.music.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor

/**
 * An mp3 without a xing or vbri header gets its length guessed from its first frame, which can be minutes off,
 * and the player then holds the finished song in silence or starts the next one part way in.
 * Local files are cheap to index while they are read, so their length comes out exact.
 * Streams keep the default, so a long podcast still seeks without reading up to the target.
 */
@UnstableApi
class LocalMp3ExtractorsFactory : ExtractorsFactory {
    private val streamed = DefaultExtractorsFactory()
    private val local = DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)

    override fun createExtractors(): Array<Extractor> = streamed.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        (if (isLocal(uri)) local else streamed).createExtractors(uri, responseHeaders)

    companion object {
        fun isLocal(uri: Uri): Boolean = uri.scheme == "file" || uri.scheme == "content"
    }
}
