package com.aurora.music.data

import com.aurora.music.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.ID3v24Frame
import org.jaudiotagger.tag.id3.ID3v23Tag
import org.jaudiotagger.tag.id3.ID3v24Tag
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.jaudiotagger.tag.id3.framebody.FrameBodyUFID
import org.jaudiotagger.tag.images.StandardArtwork
import org.jaudiotagger.tag.mp4.Mp4Tag
import org.jaudiotagger.tag.mp4.field.Mp4TagReverseDnsField
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO

@OptIn(ExperimentalCoroutinesApi::class)
class TagFilesTest {
    @get:Rule val temp = TemporaryFolder()

    // ten silent mpeg-1 layer iii frames, 128 kbps 44.1 khz
    private val frames = ByteArray(417 * 10).also { for (f in 0 until 10) byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0).copyInto(it, f * 417) }

    private fun mp3(tag: Tag? = null): File = temp.newFile("${System.nanoTime()}.mp3").apply {
        writeBytes(frames)
        if (tag != null) AudioFileIO.read(this).apply { setTag(tag); commit() }
    }

    // two seconds at 44.1 khz, stereo, 16 bit, by its header
    private fun flac(edit: Tag.() -> Unit): File = temp.newFile("${System.nanoTime()}.flac").apply {
        val info = ByteBuffer.allocate(34).putShort(4096).putShort(4096).put(ByteArray(6)).putLong((44100L shl 44) or (1L shl 41) or (15L shl 36) or 88200L)
        writeBytes("fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + info.array() + byteArrayOf(0xFF.toByte(), 0xF8.toByte()) + ByteArray(500) { it.toByte() })
        AudioFileIO.read(this).apply { tagOrCreateAndSetDefault.edit(); commit() }
    }

    private fun Tag.severalValues() {
        setField(FieldKey.TITLE, "Signal")
        setField(FieldKey.ARTIST, "One"); addField(FieldKey.ARTIST, "Two")
        setField(FieldKey.GENRE, "Ambient"); addField(FieldKey.GENRE, "Techno"); addField(FieldKey.GENRE, "Dub")
        setField(FieldKey.YEAR, "2001")
    }

    private fun tagOf(file: File): Tag = AudioFileIO.read(file).tag

    private fun picture(color: Int): ByteArray = ByteArrayOutputStream().also { out ->
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 8) for (y in 0 until 8) setRGB(x, y, color) }, "png", out)
    }.toByteArray()

    private fun artwork(bytes: ByteArray) = StandardArtwork().apply { binaryData = bytes; mimeType = "image/png"; pictureType = 3 }

    @Test fun otherArtistsAndGenresSurviveAnEditOfAnotherField() {
        for (file in listOf(mp3(ID3v24Tag().apply { severalValues() }), mp3(ID3v23Tag().apply { severalValues() }), flac { severalValues() })) {
            val before = TagFiles.read(file)
            assertEquals("One", before.artist)
            // the library reads one genre too many from the older mp3 tag
            val genres = tagOf(file).getAll(FieldKey.GENRE)
            assertTrue(genres.containsAll(listOf("Ambient", "Techno", "Dub")))
            TagFiles.edit(file, before, before.copy(year = "1999", album = "Night"))
            val tag = tagOf(file)
            assertEquals(file.extension, listOf("One", "Two"), tag.getAll(FieldKey.ARTIST))
            assertEquals(file.extension, genres, tag.getAll(FieldKey.GENRE))
            assertEquals(before.copy(year = "1999", album = "Night"), TagFiles.read(file))
        }
    }

    @Test fun theAudioStaysByteForByteTheSame() {
        val file = mp3(ID3v24Tag().apply { severalValues() })
        TagFiles.edit(file, TagFiles.read(file), TagFiles.read(file).copy(title = "Long ".repeat(2000)), artwork(picture(0xFF0000)))
        assertArrayEquals(frames, file.readBytes().takeLast(frames.size).toByteArray())
    }

    @Test fun aClearedFieldIsRemoved() {
        val file = mp3(ID3v24Tag().apply { severalValues() })
        TagFiles.edit(file, TagFiles.read(file), TagFiles.read(file).copy(genre = "", year = " "))
        assertTrue(tagOf(file).getAll(FieldKey.GENRE).isEmpty())
        assertEquals("", TagFiles.read(file).year)
        assertEquals("One", TagFiles.read(file).artist)
    }

    @Test fun anOldTagsValuesMoveIntoTheNewOne() {
        fun text(value: String, length: Int) = value.toByteArray().copyOf(length)
        val file = mp3().apply { appendBytes(text("TAG", 3) + text("Old title", 30) + text("Old artist", 30) + text("Old album", 30) + text("1987", 4) + ByteArray(29) + 7 + 18) }
        val before = TagFiles.read(file)
        assertEquals("Old artist", before.artist)
        TagFiles.edit(file, before, before.copy(year = "1988"))
        val tag = tagOf(file)
        assertTrue(tag is org.jaudiotagger.tag.id3.AbstractID3v2Tag)
        assertEquals(before.copy(year = "1988"), TagFiles.read(file))
        assertEquals("7", tag.getFirst(FieldKey.TRACK))
    }

    @Test fun aPictureThatCannotBeEmbeddedKeepsTheOldCover() {
        val file = flac { severalValues(); setField(artwork(picture(0x00FF00))) }
        val before = TagFiles.read(file)
        val cover = tagOf(file).firstArtwork.binaryData
        TagFiles.edit(file, before, before.copy(title = "New"), artwork(byteArrayOf(1, 2, 3)))
        assertEquals("New", TagFiles.read(file).title)
        assertArrayEquals(cover, tagOf(file).firstArtwork.binaryData)

        val better = picture(0x0000FF)
        TagFiles.edit(file, before, before, artwork(better))
        assertEquals(1, tagOf(file).artworkList.size)
        assertArrayEquals(better, tagOf(file).firstArtwork.binaryData)
    }

    @Test fun noServerCanEditASongThatOnlyTheDeviceHas() {
        val song = Song("7", "Title", "Artist", "Album", "", 180)
        assertTrue(song.inNamespace(Session.local()).onlyOnDevice())
        assertFalse(song.inNamespace(Session("https://music.example", "me", "", "token", ServerType.JELLYFIN, userId = "u1")).onlyOnDevice())
        assertFalse(song.onlyOnDevice())
    }

    private val recording = "5d9e8ed0-9b1a-4b0f-9b6b-0c7a0a1c2f11"

    // the fields as picard and beets name them, with the track of the release next to the recording
    @Test fun theRecordingIsReadFromTheFileAndNotTheTrack() = runBlocking {
        val track = "1f3c2f0e-6d0b-3c55-8a56-2a6b1f0f7a22"
        fun txxx(value: String) = ID3v24Frame("TXXX").apply { body = FrameBodyTXXX(0, "MusicBrainz Release Track Id", value) }
        val mp3 = mp3(ID3v24Tag().apply {
            setFrame(ID3v24Frame("UFID").apply { body = FrameBodyUFID("http://musicbrainz.org", recording.toByteArray()) })
            setFrame(txxx(track))
        })
        val flac = flac { (this as FlacTag).vorbisCommentTag.run { setField("MUSICBRAINZ_TRACKID", recording); setField("MUSICBRAINZ_RELEASETRACKID", track) } }
        fun song(file: File) = Song("7", "Title", "Artist", "Album", "", 180, streamUrl = file.toURI().toString(), path = file.path)
        for (file in listOf(mp3, flac)) assertEquals(file.extension, recording, song(file).withFileId().ratingSubject().mbid)
        val mp4 = Mp4Tag().apply { setField(Mp4TagReverseDnsField("----:com.apple.iTunes:MusicBrainz Track Id", "com.apple.iTunes", "MusicBrainz Track Id", recording)) }
        assertEquals(recording, mp4.getFirst(FieldKey.MUSICBRAINZ_TRACK_ID))

        assertEquals("only the track is known", "", song(mp3(ID3v24Tag().apply { setFrame(txxx(track)) })).withFileId().mbid)
        assertEquals("", song(mp3()).withFileId().mbid)
        val part = song(flac).let { it.copy(streamUrl = CueClip(it.streamUrl, 1_000, 2_000).url) }
        assertEquals("one track of an album file", part, part.withFileId())
        val served = song(File("Portishead/Dummy/01.flac"))
        assertEquals("a path on the server", served, served.withFileId())
        assertEquals("server", song(flac).copy(mbid = "server").withFileId().mbid)
    }

    private fun recorded() = flac { (this as FlacTag).vorbisCommentTag.setField("MUSICBRAINZ_TRACKID", recording) }

    @Test fun aShareAServerNamesIsNotOpenedForTheRecording() = runBlocking {
        assumeTrue(File.separatorChar == '\\')
        val file = recorded()
        fun served(path: String) = Song("7", "Title", "Artist", "Album", "", 180, streamUrl = "https://server/stream?id=7", path = path)
        assertEquals(recording, served(file.path).withFileId().mbid)
        val shares = listOf("\\\\.\\${file.path}", "\\\\localhost\\${file.path.replaceFirst(':', '$')}")
        assertEquals(listOf("", ""), shares.map { served(it).withFileId().mbid })
    }

    @Test fun aDownloadHasItsRecordingFromTheServerOrFromItsOwnFile() = runBlocking {
        val downloads = DownloadManager(temp.newFolder(), { File(it).toURI().toString() }, { recorded().inputStream() })
        suspend fun saved(id: String, mbid: String): Song {
            downloads.downloadSong(Song(id, "Title", "Artist", "Album", "", 2, streamUrl = "content://media/$id", suffix = "flac", mbid = mbid))
            withTimeout(10_000) { downloads.states.first { it[id] == DownloadState.Done } }
            return downloads.get(id)!!.toSong(downloads.fileUri)
        }
        val untold = saved("b", "")
        // the last one names a path of the server, which is not here
        assertEquals(listOf("server", recording, recording), listOf(saved("a", "server"), untold, untold.copy(path = "/music/7.flac")).map { it.withFileId().ratingSubject().mbid })
    }

    @Test fun aLookupReadsTheIdOfAnOfferedSongOnce() = runBlocking {
        val file = recorded()
        val song = Song("7", "Offered ${file.name}", "Artist", "Album", "", 180, streamUrl = file.toURI().toString(), path = file.path)
        val subject = song.ratingSubject()
        assertEquals("nobody opened its menu", subject, FileIds.told(subject))
        FileIds.offer(song)
        assertEquals(subject.copy(mbid = recording), FileIds.told(subject))
        file.delete()
        FileIds.offer(song.copy())
        assertEquals("read before", recording, FileIds.told(subject).mbid)
        assertEquals("the server's own id stays", "server", FileIds.told(subject.copy(mbid = "server")).mbid)

        val streamed = song.copy(title = "Streamed ${file.name}", path = "", streamUrl = "https://server/stream?id=7")
        FileIds.offer(streamed)
        assertEquals("", FileIds.told(streamed.ratingSubject()).mbid)
        FileIds.offer(streamed.copy(streamUrl = recorded().toURI().toString()))
        assertEquals("downloaded meanwhile", recording, FileIds.told(streamed.ratingSubject()).mbid)
    }

    @Test fun aSaveAndItsRefreshOutliveThePage() = runTest {
        val page = CoroutineScope(coroutineContext + Job())
        val writing = CompletableDeferred<Unit>()
        var saved: Boolean? = null
        var refreshed = false
        page.launch { saved = saveTags(this@runTest, write = { writing.await(); true }, refresh = { refreshed = true }) }
        runCurrent()
        page.cancel()
        writing.complete(Unit)
        advanceUntilIdle()
        assertEquals(true, saved)
        assertTrue(refreshed)
    }

    @Test fun aSlowRefreshDoesNotHoldTheMessageBack() = runTest {
        var saved: Boolean? = null
        var refreshing = false
        val app = CoroutineScope(coroutineContext + Job())
        launch { saved = saveTags(app, write = { true }, refresh = { refreshing = true; awaitCancellation() }) }
        advanceUntilIdle()
        assertEquals(true, saved)
        assertTrue(refreshing)
        app.cancel()
    }

    @Test fun aFailedSaveRefreshesNothing() = runTest {
        var refreshed = false
        assertFalse(saveTags(this, write = { false }, refresh = { refreshed = true }))
        advanceUntilIdle()
        assertFalse(refreshed)
    }
}
