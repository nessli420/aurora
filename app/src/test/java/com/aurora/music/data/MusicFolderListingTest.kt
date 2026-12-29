package com.aurora.music.data

import android.provider.DocumentsContract.Document
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicFolderListingTest {
    private val root = MusicDirectory("root", "/card/Music")
    // what each directory holds, null for one the card won't list
    private val card = mutableMapOf<String, List<FolderEntry>?>(
        "root" to listOf(dir("a"), dir("b"), file("loose.mp3")),
        "a" to listOf(file("a1.flac"), file("a2.flac"), file("cover.jpg")),
        "b" to listOf(file("b1.flac")),
    )
    private val asked = ArrayList<String>()

    private fun dir(name: String) = FolderEntry(name, name, Document.MIME_TYPE_DIR, 0, 0)
    private fun file(name: String, size: Long = 100, modified: Long = 1_000) = FolderEntry(name, name, "", size, modified)
    private fun song(id: String) = Song(id, "Title $id", "Artist", "Album", "", 100)

    private fun list(previous: Map<String, MusicDocument> = emptyMap(), excluded: Set<String> = emptySet(), timeUp: () -> Boolean = { false }) =
        runBlocking { asked.clear(); listFolder(root, excluded, previous, timeUp) { asked += it.id; card[it.id] } }

    // the tags of every file are known
    private fun read() = list().documents.onEach { (id, document) -> document.song = song(id) }

    @Test fun everyAudioFileOfTheFolderIsFound() {
        val listing = list()
        assertEquals(mapOf("loose.mp3" to "/card/Music/loose.mp3", "a1.flac" to "/card/Music/a/a1.flac", "a2.flac" to "/card/Music/a/a2.flac",
            "b1.flac" to "/card/Music/b/b1.flac"), listing.documents.mapValues { it.value.path })
        assertTrue(listing.complete)
        assertFalse(listing.late)
    }

    @Test fun onlyNewAndChangedFilesAreReadAgain() {
        val known = read()
        card["a"] = listOf(file("a1.flac"), file("a2.flac", size = 200), file("a3.flac"))
        val documents = list(known).documents
        assertSame(known["a1.flac"], documents["a1.flac"])
        assertNull(documents.getValue("a2.flac").song)
        assertNull(documents.getValue("a3.flac").song)
    }

    @Test fun aDirectoryThatWontListKeepsItsSongs() {
        val known = read()
        card["a"] = null
        card["b"] = emptyList()
        val listing = list(known)
        assertEquals(setOf("loose.mp3", "a1.flac", "a2.flac"), listing.documents.keys)
        assertFalse(listing.complete)
        assertFalse("Asking again right away would not help", listing.late)
    }

    @Test fun whatTheTimeWasTooShortForKeepsItsSongs() {
        card["a"] = card["a"]!! + dir("live")
        card["live"] = listOf(file("live1.flac"))
        val known = read()
        card["b"] = listOf(file("b2.flac"))
        val listing = list(known) { asked.size == 2 }
        assertEquals(listOf("root", "b"), asked)
        assertEquals(setOf("loose.mp3", "b2.flac", "a1.flac", "a2.flac", "live1.flac"), listing.documents.keys)
        assertTrue(listing.late)
        assertFalse(listing.complete)
    }

    @Test fun filesTurnUpBeforeAllDirectoriesAreListed() {
        val artists = List(300) { "artist$it" }
        card["root"] = artists.map(::dir)
        for (artist in artists) {
            card[artist] = listOf(dir("$artist-album"))
            card["$artist-album"] = listOf(file("$artist.flac"))
        }
        assertEquals(10, list { asked.size == 21 }.documents.size)
    }

    @Test fun excludedDirectoriesStayOutThoughTheyAreKnown() {
        val known = read()
        card["a"] = null
        assertEquals(setOf("loose.mp3", "b1.flac"), list(known, excluded = setOf("/card/Music/a")).documents.keys)
        assertEquals(listOf("root", "b"), asked)
        assertEquals(emptySet<String>(), list(known, excluded = setOf("/card/Music/a", "/card/Music/b")) { true }.documents.keys - "loose.mp3")
    }

    @Test fun anIndexFromAnOlderVersionStillLoads() {
        // as 4.2.0 wrote it
        val saved420 = """{"id":"a1.flac","title":"Title a1.flac","artist":"Artist","album":"Album","artworkUrl":"","durationSec":100,"liked":false,"explicit":false,
            "accentArgb":4280866162,"streamUrl":"","albumId":"","artistId":"","suffix":"","bitrateKbps":0,"sampleRateHz":0,"bitDepth":0,"replayGainTrack":0.0,"replayGainAlbum":0.0,
            "path":"","genre":"","playCount":0,"dateAddedSec":0,"trackNumber":0,"discNumber":0,"year":0}"""
        val old = """{"excluded":["/card/Music/x"],"documents":{"a1.flac":{"path":"/card/Music/a/a1.flac","size":100,"modified":1000,
            "song":$saved420,"retryTags":false},"a2.flac":{"path":"/card/Music/a/a2.flac","size":100,"modified":1000,"retryTags":true}}}"""
        val snapshot = MusicFolderIndex.gson.fromJson(old, MusicFolderSnapshot::class.java)
        assertFalse(snapshot.partial)
        assertEquals(setOf("/card/Music/x"), snapshot.excluded)
        assertEquals(song("a1.flac"), snapshot.documents.getValue("a1.flac").song?.copy())
        assertNull(snapshot.documents.getValue("a1.flac").albumArtist)
        assertTrue(snapshot.documents.getValue("a2.flac").retryTags)

        snapshot.documents.getValue("a1.flac").albumArtist = "Host"
        val saved = MusicFolderIndex.gson.fromJson(MusicFolderIndex.gson.toJson(snapshot.copy(partial = true)), MusicFolderSnapshot::class.java)
        assertTrue(saved.partial)
        assertEquals(snapshot.documents, saved.documents)
    }
}
