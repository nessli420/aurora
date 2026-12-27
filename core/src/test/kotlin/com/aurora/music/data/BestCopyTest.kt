package com.aurora.music.data

import com.aurora.music.data.remote.SoundCloudTransport
import com.aurora.music.model.Song
import com.google.gson.JsonParser
import io.github.nessli420.tonearm.AudioStream
import io.github.nessli420.tonearm.Codec
import io.github.nessli420.tonearm.Source
import io.github.nessli420.tonearm.SourceId
import io.github.nessli420.tonearm.Streams
import io.github.nessli420.tonearm.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class BestCopyTest {
    private val song = Song("sp", "Navajo", "Masego", "", "", 200)
    private val upload = Track(SourceId.AUDIUS, "a1", "Navajo", "Masego", durationSec = 200, verified = true)

    private class Audius(var tracks: List<Track>) : Source {
        override val id = SourceId.AUDIUS
        val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var down = false
        var slowMs = 0L
        override fun search(query: String, limit: Int): List<Track> {
            asked += query
            if (slowMs > 0) Thread.sleep(slowMs)
            if (down) throw java.io.IOException("down")
            return tracks
        }
        override fun owns(link: HttpUrl) = false
        override fun track(link: HttpUrl) = tracks.first()
        override fun streams(id: String) = Streams(listOf("one", "two").map { AudioStream("https://$it/tracks/cidstream/$id?s=1", Codec.MP3, 320) })
        override fun refused(id: String) { asked += "refused $id" }
    }

    private fun soundcloud(session: Session, quality: String) = SoundCloudBackend(session, object : SoundCloudTransport {
        override suspend fun get(path: String) = JsonParser.parseString(if ("/media" in path) """{"url":"https://playback/hq.m3u8"}""" else """{"id":5,"title":"Navajo","full_duration":200000,
            "user":{"id":1,"username":"Masego"},"media":{"transcodings":[{"url":"https://sc/media","preset":"aac_1_0","quality":"$quality","format":{"protocol":"hls"}}]}}"""
            .let { if (path.startsWith("/search")) """{"collection":[$it]}""" else it })
    })
    private val guest = Session.guest(ServerType.SOUNDCLOUD, "Guest")
    private val account = Session("https://soundcloud.com", "me", "", "token", ServerType.SOUNDCLOUD)

    private var on = true
    private var limit = 0
    private var clock = 0L
    private var refused = emptySet<String>()
    private fun best(audius: Audius, soundcloud: SoundCloudBackend? = null, waitMs: Long = 5_000) =
        BestCopy(audius, { stream ->
            // the second server is always the slower one
            if ("two" in stream.url) Thread.sleep(150)
            refused.none { it in stream.url }
        }, { soundcloud }, { on }, { limit }, waitMs) { clock }
    private fun BestCopy.played(song: Song = this@BestCopyTest.song, youtube: (suspend () -> String?)? = null) =
        runBlocking { play(song, { "own" }, youtube) { "${it.urls.first()} ${it.kbps}" } }

    @Test fun theArtistsUploadPlaysInsteadOfTheLibrarysCopyAndIsRemembered() {
        val audius = Audius(listOf(upload))
        val best = best(audius)
        repeat(2) { assertEquals("https://one/tracks/cidstream/a1?s=1 320", best.played()) }
        assertEquals("the second time needs no search", listOf("Navajo Masego"), audius.asked)
        on = false
        assertEquals("own", best.played())
    }

    @Test fun aNameThatAnyoneCanTakeAStrangerAndAnotherVersionDoNotCount() {
        for (other in listOf(upload.copy(verified = false), upload.copy(title = "Masego - Navajo", artist = "Fan"), upload.copy(artist = "Panda Studio"),
            upload.copy(title = "Navajo (Live)"), upload.copy(durationSec = 204), upload.copy(durationSec = null))) {
            assertEquals("$other", "own", best(Audius(listOf(other))).played())
        }
        assertEquals("https://one/tracks/cidstream/a1?s=1 320", best(Audius(listOf(upload.copy(title = "Masego - Navajo", durationSec = 201)))).played())
    }

    @Test fun aSongFromSoundCloudTakesYoutubesCopyWhenThereIsNoneBetter() {
        assertEquals("youtube", best(Audius(emptyList())).played { "youtube" })
        assertEquals("https://one/tracks/cidstream/a1?s=1 320", best(Audius(listOf(upload))).played { "youtube" })
        assertEquals("own", best(Audius(emptyList())).played { null })
        assertEquals("own", best(Audius(emptyList())).played { throw java.io.IOException("offline") })
    }

    @Test fun soundCloudCountsOnlyWithGoPlus() {
        assertEquals("https://playback/hq.m3u8 256", best(Audius(emptyList()), soundcloud(account, "hq")).played { "youtube" })
        assertEquals("youtube", best(Audius(emptyList()), soundcloud(account, "sq")).played { "youtube" })
        assertEquals("youtube", best(Audius(emptyList()), soundcloud(guest, "hq")).played { "youtube" })
    }

    @Test fun aLowerStreamingQualityKeepsTheBigFilesOut() {
        val audius = Audius(listOf(upload))
        limit = 192
        assertEquals("own", best(audius).played())
        assertTrue(audius.asked.isEmpty())
        limit = 320
        assertEquals("https://one/tracks/cidstream/a1?s=1 320", best(audius).played())
    }

    @Test fun aServerThatIsDownLeavesTheOthersAndNoneLeavesTheSong() = runBlocking {
        val audius = Audius(listOf(upload))
        refused = setOf("https://one")
        val copy = checkNotNull(best(audius).find(song))
        assertEquals(listOf("https://two/tracks/cidstream/a1?s=1", "https://one/tracks/cidstream/a1?s=1"), copy.urls)
        assertEquals(2, copy.renew?.invoke()?.size)
        assertEquals("refused a1", audius.asked.last())
        refused = setOf("https://one", "https://two")
        assertNull(best(audius).find(song))
    }

    @Test fun aSlowSearchDoesNotHoldTheSongUpButCountsTheNextTime() = runBlocking {
        val audius = Audius(listOf(upload)).apply { slowMs = 1_500 }
        val best = best(audius, waitMs = 200)
        val started = System.nanoTime()
        assertEquals("own", best.play(song, { "own" }) { it.urls.first() })
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_200)
        delay(2_000)
        assertEquals("https://one/tracks/cidstream/a1?s=1", best.play(song, { "own" }) { it.urls.first() })
        assertEquals(1, audius.asked.size)
    }

    @Test fun aSearchWithoutAnAnswerPausesAudiusAndIsTriedAgainLater() {
        val audius = Audius(listOf(upload)).apply { down = true }
        val best = best(audius)
        repeat(2) { assertEquals("own", best.played()) }
        assertEquals(1, audius.asked.size)
        audius.down = false
        clock += BestCopy.DOWN_MS + 1
        assertEquals("https://one/tracks/cidstream/a1?s=1 320", best.played())
    }

    @Test fun aSongWithoutAStreamOfItsOwnWaitsForTheBetterOne() = runBlocking {
        val audius = Audius(listOf(upload)).apply { slowMs = 600 }
        assertEquals("https://one/tracks/cidstream/a1?s=1", best(audius, waitMs = 100).play(song, { null }) { it.urls.first() })
    }

    @Test fun audiusServersNameTheSameFile() {
        assertEquals("Qm1", BestCopy.audiusFile("https://a.example/tracks/cidstream/Qm1?signature=x"))
        assertNull(BestCopy.audiusFile("https://g/videoplayback?itag=251"))
        assertFalse(BestCopy.isRecording(song.copy(durationSec = 0), song))
    }
}
