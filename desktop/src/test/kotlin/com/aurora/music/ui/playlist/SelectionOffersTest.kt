package com.aurora.music.ui.playlist

import com.aurora.music.R
import com.aurora.music.data.DownloadManager
import com.aurora.music.data.DownloadedSong
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaybackSourceIdentity
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SubsonicBackend
import com.aurora.music.data.remote.SubsonicClient
import com.aurora.music.model.Song
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SelectionOffersTest {
    @get:Rule val folder = TemporaryFolder()

    private val download = R.string.text_download_a479c9
    private val removeDownloads = R.string.text_remove_downloads_cbe8be
    private val copyLink = R.string.song_menu_copy_link
    private val said = mutableListOf<String>()
    private val copied = mutableListOf<String>()
    private val list = SelectableSongs().apply { songs = listOf("a", "b", "c", "d").map { Song(it, it, "Artist", "Album", "", 180, streamUrl = "file://fixture/$it") } }
    private var links: suspend (Song) -> String? = { "https://music.example/${it.id}" }
    private lateinit var downloads: DownloadManager

    private inner class Source(own: MediaBackend, override val linksSongs: Boolean) : MediaBackend by own {
        override suspend fun songLink(song: Song) = links(song)
    }

    // [picked] of the list in an account of [type], which has [saved] on the device
    private fun CoroutineScope.picking(picked: String, type: ServerType = ServerType.YOUTUBE_MUSIC, linked: Boolean = true, offline: Boolean = false, saved: String = ""): SelectionController {
        val session = Session("https://source.example", "listener", "salt", "token", type)
        val dir = folder.newFolder()
        File(dir, "index.json").writeText(Gson().toJson(saved.map { id ->
            DownloadedSong("$id", "$id", "Artist", "Album", "", "", 180, File(dir, "$id.audio").apply { writeText("audio") }.path, "", serverId = session.server,
                playbackSource = PlaybackSourceIdentity.fromSession(session, ""))
        }))
        downloads = DownloadManager(dir, { it }, { "audio".byteInputStream() }, currentServerIdProvider = { session.server })
        val source = Source(SubsonicBackend(SubsonicClient(session), { 0 }, { it }), linked)
        val repository = MusicRepository({ source }, downloads, offlineProvider = { offline })
        return SelectionController(SongSelecting(), SelectionActions({}, {}, { null }, { said += it }, selectionOffers(repository, downloads, this, { copied += it }, { said += it })))
            .also { controller -> picked.forEach { id -> controller.selecting.toggle(list, list.songs.first { it.id == "$id" }) } }
    }

    private suspend fun CoroutineScope.take(controller: SelectionController, label: Int) {
        controller.take(controller.offers().single { it.label == label })
        if (controller.removing != null) controller.confirmRemove()
        coroutineContext.job.children.toList().joinAll()
    }

    @Test fun severalSongsHaveWhatOneOfThemHas() = runBlocking {
        fun SelectionController.labels() = offers().map { it.label }
        assertEquals(listOf(download, copyLink), picking("a", saved = "b").labels())
        assertEquals(listOf(removeDownloads, copyLink), picking("b", saved = "b").labels())
        assertEquals(listOf(download, removeDownloads, copyLink), picking("ab", saved = "b").labels())
        assertEquals("offline", listOf(removeDownloads), picking("ab", offline = true, saved = "b").labels())
        assertEquals("your own server beside a catalogue", listOf(download), picking("a", ServerType.SUBSONIC).labels())
        assertEquals("a source without links", listOf(download), picking("a", linked = false).labels())
        assertTrue("files on this device", picking("a", ServerType.LOCAL, linked = false).labels().isEmpty())
    }

    @Test fun onlyWhatIsMissingGetsDownloaded() = runBlocking {
        val controller = picking("cba", saved = "b")
        take(controller, download)
        assertFalse(controller.selecting.active)
        withTimeout(20_000) { downloads.downloads.first { it.keys == setOf("a", "b", "c") } }
        assertEquals(listOf("Downloading: 2 tracks"), said)
    }

    @Test fun downloadsAreRemovedTogetherAndOnlyAfterAsking() = runBlocking {
        val controller = picking("abc", saved = "abd")
        controller.take(controller.offers().single { it.label == removeDownloads })
        assertEquals(listOf("a", "b"), controller.removing?.songs?.map { it.id })
        controller.removing = null
        assertEquals(setOf("a", "b", "d"), downloads.downloads.value.keys)
        assertTrue(controller.selecting.active)
        take(controller, removeDownloads)
        assertEquals(setOf("d"), downloads.downloads.value.keys)
        assertEquals(listOf("Downloads removed: 2"), said)
        assertFalse(controller.selecting.active)
    }

    @Test fun linksAreCopiedInTheOrderOfTheList() = runBlocking {
        // the first answer comes last, one song has no page and one can't be asked about
        links = { song ->
            delay(if (song.id == "a") 100 else 0)
            when (song.id) { "b" -> null; "c" -> error("down"); else -> "https://music.example/${song.id}" }
        }
        take(picking("dcba"), copyLink)
        assertEquals(listOf("https://music.example/a\nhttps://music.example/d"), copied)
        links = { "https://music.example/${it.id}" }
        take(picking("ab"), copyLink)
        links = { null }
        take(picking("ab"), copyLink)
        assertEquals("nothing replaces what was copied last", 2, copied.size)
        assertEquals(listOf("Links copied: 2/4", "Links copied: 2", "No Match Found"), said)
    }
}
