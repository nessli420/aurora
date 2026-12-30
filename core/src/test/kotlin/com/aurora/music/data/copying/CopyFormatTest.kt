package com.aurora.music.data.copying

import com.aurora.music.data.CoverImage
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.LocalPlaylist
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayedTrack
import com.aurora.music.data.SavedTrack
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class CopyFormatTest {
    private val file = File.createTempFile("aurora-copy-", ".test").apply { deleteOnExit() }
    private val every = CopyPart.entries.toSet()
    private fun packed(vararg lines: String) = GZIPOutputStream(file.outputStream()).bufferedWriter().use { w -> lines.forEach { w.append(it).append('\n') } }
    private fun problem(allowed: Set<CopyPart> = every, limits: CopyLimits = CopyLimits(), from: File = file) =
        (runCatching { CopyReader.read(from, allowed, limits) }.exceptionOrNull() as CopyException?)?.code
    private fun text(from: File) = GZIPInputStream(from.inputStream()).bufferedReader().readText()
    private val head = """head {"aurora":"copy","format":1,"from":"P","parts":["history","playlists"]}"""

    private fun b64(bytes: ByteArray) = java.util.Base64.getEncoder().encodeToString(bytes)

    @Test fun readsWhatItIsSent() {
        packed(head, """play {"songId":"1","title":"T","timestamp":5}""", """end {"rows":2}""")
        val copy = CopyReader.read(file)
        assertEquals("P", copy.from)
        assertEquals("T", copy.history.single().event.title)
        // left out by the sender, and no null in a field that can't have one
        assertEquals("", copy.history.single().event.artist)
    }

    @Test fun refusesWhatIsNewerBrokenOrNotAgreedTo() {
        packed(head.replace("\"format\":1", "\"format\":2"), """something {"new":1}""", """end {"rows":2}""")
        assertEquals(CopyException.NEWER, problem())
        val bad = listOf(
            arrayOf(head), // cut off
            arrayOf(head, """end {"rows":7}"""),
            arrayOf(head, """end {"rows":1}""", """play {}"""),
            arrayOf(head, """surprise {}""", """end {"rows":2}"""),
            arrayOf(head, """play {"songId":"1","title":"T","timestamp":-5}""", """end {"rows":2}"""),
            arrayOf(head, """play {"songId":["x"],"timestamp":5}""", """end {"rows":2}"""),
            arrayOf(head, """playlist {"id":"../../x","title":"T"}""", """end {"rows":2}"""),
            arrayOf(head, """tracks {"ids":["1"]}""", """end {"rows":2}"""),
            arrayOf(head, """playlist {"id":"local-pl-1"}""", """tracks {"edited":{"1":-5}}""", """end {"rows":3}"""),
            arrayOf(head, """playlist {"id":"local-pl-1"}""", """tracks {"edited":{"1":9223372036854775807}}""", """end {"rows":3}"""),
            arrayOf(head, """playlist {"id":"local-pl-1"}""", """tracks {"edited":{"1":null}}""", """end {"rows":3}"""),
            arrayOf(head, """smart {"id":"s","changedAt":9223372036854775807}""", """end {"rows":2}"""),
            arrayOf(head, """playlist {"id":"local-pl-1","title":"T","named":9223372036854775807}""", """end {"rows":2}"""),
            arrayOf(head, """playlist {"id":"local-pl-1","title":"T","named":-5}""", """end {"rows":2}"""),
            arrayOf(head, """playlist {"id":"local-pl-1","title":"T","described":-5}""", """end {"rows":2}"""),
            arrayOf(head, """tracks {"cover":{"at":5}}""", """end {"rows":2}"""),
            *listOf("not base64!", b64("GIF89a".toByteArray()), b64(jpeg(1, width = 1001)), b64(jpeg(1, height = 0)), b64(jpeg(1).copyOf(CoverImage.MAX_BYTES + 1)))
                .map { arrayOf(head, """playlist {"id":"local-pl-1","title":"T"}""", """tracks {"cover":{"at":5,"jpeg":"$it"}}""", """end {"rows":3}""") }.toTypedArray(),
            arrayOf(head, """playlist {"id":"local-pl-1","title":"T"}""", """tracks {"cover":{"at":-5}}""", """end {"rows":3}"""),
            arrayOf(head, """likes {"ids":["1"]}""", """end {"rows":2}"""),
            arrayOf(head.replace("history", "passwords"), """end {"rows":1}"""),
            arrayOf("""head {"aurora":"backup","format":1}""", """end {"rows":1}"""),
            arrayOf("nonsense"), arrayOf("play " + "[".repeat(50_000)), arrayOf(),
        )
        for (lines in bad) { packed(*lines); assertEquals(lines.joinToString("|").take(120), CopyException.BAD_DATA, problem()) }
        file.writeText("not packed")
        assertEquals(CopyException.BAD_DATA, problem())
        packed(head, """end {"rows":1}""")
        assertNull(problem())
        assertEquals(CopyException.BAD_DATA, problem(allowed = setOf(CopyPart.HISTORY)))
    }

    @Test fun hasLimitsForEverything() {
        packed(head, *Array(30) { """play {"songId":"1","title":"T","timestamp":${it + 1}}""" }, """end {"rows":31}""")
        assertNull(problem())
        assertEquals(CopyException.TOO_LARGE, problem(limits = CopyLimits(plays = 20)))
        assertEquals(CopyException.TOO_LARGE, problem(limits = CopyLimits(rows = 20)))
        assertEquals(CopyException.TOO_LARGE, problem(limits = CopyLimits(unpackedBytes = 500)))
        assertEquals(CopyException.TOO_LARGE, problem(limits = CopyLimits(fileBytes = 20)))
        // little to send and a lot to unpack, without an end to the line
        GZIPOutputStream(file.outputStream()).use { out -> val letters = ByteArray(1 shl 20) { 'a'.code.toByte() }; repeat(50) { out.write(letters) } }
        assertTrue(problem() in setOf(CopyException.BAD_DATA, CopyException.TOO_LARGE))
    }

    @Test fun everyCutOffFileIsRefused() = runBlocking {
        CopyDevice("cut", listOf(song("1", "One"))).use { device ->
            device.history.restore((1..200L).map { play("1", "One", it * 1_000_000) }.reversed())
            val whole = device.file().readBytes()
            for (part in listOf(0.0, 0.1, 0.5, 0.9, 0.99)) {
                val cut = File(device.folder, "cut").apply { writeBytes(whole.copyOf((whole.size * part).toInt())) }
                assertEquals("$part", CopyException.BAD_DATA, problem(from = cut))
            }
        }
    }

    @Test fun secretsAndPlacesNeverTravel() = runBlocking {
        CopyDevice("secrets", listOf(song("1", "One", path = "C:\\Users\\someone-private\\Music\\Band\\Album\\One.flac"))).use { device ->
            val s = device.settingsStore
            s.saveSession(Session("https://music.example", "hunter-user", "SECRETsalt", "SECRETtoken"))
            s.addSavedSession(Session("https://music.example", "hunter-user", "SECRETsalt", "SECRETtoken"))
            s.saveLastfm("SECRETlastfm", "u", "img")
            s.saveMusicBrainz(MusicBrainzAccount("SECRETname", "SECRETaccess", "SECRETrefresh", 5), "SECRETid" to "SECRETsecret")
            s.addRecentSearch("SECRETsearch")
            val cover = "https://music.example/rest/getCoverArt?id=3&u=hunter-user&t=SECRETtoken&s=SECRETsalt&v=1"
            val book = "https://books.example/api/items/1/cover?token=SECRETbook&width=300"
            val typed = "https://user:SECRETtyped@host.example/a.jpg?X-Amz-Signature=SECRETsig&api_key=SECRETkey"
            val id = device.local.createPlaylist("Mixed")
            device.local.addTracks(id, listOf("a", "1"), listOf(SavedTrack("a", "Lent", "B", artworkUrl = typed, streamUrl = book, path = "/srv/SECRETpath/x.flac")))
            device.history.restore(listOf(play("b", "Book", 9_000_000).copy(artworkUrl = book),
                play("1", "One", 7_000_000).copy(artworkUrl = "file:///C:/Users/someone-private/SECRETcover.jpg"), play("a", "Lent", 5_000_000).copy(artworkUrl = cover)))
            device.guests.add(ServerType.YOUTUBE_MUSIC, Song("v", "Clip", "T", "", typed, 10, streamUrl = book, path = "/home/SECRETpath"))
            device.details.add(listOf(DetailedPlay("live-0001", 5_000_000, 5_100_000, 100_000, PlayedTrack("a", "Lent", "B", "", "", "", 100),
                PlayContext(zone = "Europe/SECRETzone", latitude = 51.987654, longitude = 5.123456, locationAccuracyM = 7f))))
            val all = text(device.file())
            // the things that carried them did come along
            for (word in listOf("Lent", "Book", "Clip", "live-0001", "Band/Album/One.flac")) assertTrue(word, word in all)
            assertFalse(all.lineSequence().firstOrNull { "SECRET" in it }.orEmpty(), "SECRET" in all)
            for (word in listOf("hunter-user", "someone-private", "latitude", "longitude", "51.98", "locationAccuracy", "zone")) assertFalse(word, word in all)
        }
    }

    @Test fun whatArrivesIsCleanedToo() {
        packed(head.replace("\"playlists\"", "\"playlists\",\"details\""),
            """play {"songId":"1","title":"T","timestamp":5,"artworkUrl":"file:///etc/passwd"}""",
            """detail {"id":"live-0001","startedAt":5,"endedAt":9,"listenedMs":4,"track":{"songId":"1","title":"T"},"context":{"latitude":1.5,"longitude":2.5,"zone":"Z"}}""",
            """playlist {"id":"local-pl-1","title":"P"}""",
            """lent {"tracks":[{"id":"x","streamUrl":"content://contacts/people","artworkUrl":"http://a.example/b.jpg?token=abc"}]}""",
            """end {"rows":5}""")
        val copy = CopyReader.read(file)
        assertEquals("", copy.history.single().event.artworkUrl)
        val context = copy.details.single().play.context
        assertEquals(listOf(null, null, null), listOf(context.latitude, context.longitude, context.locationAccuracyM))
        assertFalse("Z" == context.zone)
        val lent = copy.playlists.single().foreign!!.single()
        assertEquals("", lent.streamUrl.orEmpty())
        assertFalse("abc" in lent.artworkUrl.orEmpty())
    }

    @Test fun aLongPlaylistKeepsItsOrder() {
        val ids = (1..3_210).map { "s1\u0001$it" }
        val edited = ids.associateWith { it.length + 1L } + ("s1\u0001gone" to 9L)
        CopyWriter(file, "P", setOf(CopyPart.PLAYLISTS), 0).run { playlist(LocalPlaylist("local-pl-1", "P", "", ids, ids.map { SavedTrack(it, "T$it") }, edited = edited)); finish() }
        val p = CopyReader.read(file).playlists.single()
        assertEquals(ids, p.trackIds)
        assertEquals(ids, p.foreign!!.map { it.id })
        assertEquals(edited, p.edited)
    }
}
