package com.aurora.music.playback

import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertEquals
import org.junit.Test

class KnownLengthSourcesTest {
    private class Stream(private val map: SeekMap) : Extractor {
        val seeks = mutableListOf<Pair<Long, Long>>()
        override fun sniff(input: ExtractorInput) = true
        override fun init(output: ExtractorOutput) = output.seekMap(map)
        override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
        override fun seek(position: Long, timeUs: Long) { seeks += position to timeUs }
        override fun release() = Unit
    }

    private object Player : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput = throw UnsupportedOperationException()
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private fun seeks(map: SeekMap, vararg to: Pair<Long, Long>): List<Pair<Long, Long>> {
        val stream = Stream(map)
        val extractor = KnownLengthExtractor(stream, 180_000_000)
        extractor.init(Player)
        to.forEach { (position, timeUs) -> extractor.seek(position, timeUs) }
        return stream.seeks
    }

    // raw aac takes the time it is told for the first frame it reads
    @Test fun aStreamReadFromItsStartCountsFromZeroAndNotFromTheTarget() =
        assertEquals(listOf(0L to 0L), seeks(SeekMap.Unseekable(0), 0L to 120_000_000L))

    @Test fun aStreamThatCanSeekByItselfIsToldTheTarget() {
        val seekable = object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = 180_000_000L
            override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, timeUs / 10))
        }
        assertEquals(listOf(0L to 40_000L, 9_000L to 90_000L), seeks(seekable, 0L to 40_000L, 9_000L to 90_000L))
    }
}
