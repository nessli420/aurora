package com.aurora.music.data

import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

class PlaylistSongsEditorTest {
    @get:Rule val temp = TemporaryFolder()

    private class Source(val host: String, val library: List<Song>) {
        var tracks = emptyList<Song>()
        var writesLeft = Int.MAX_VALUE
        val batches = mutableListOf<Int>()
        val backend = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
            when (method.name) {
                "getSession" -> Session(host, "Listener", "", "token", ServerType.SUBSONIC)
                "allSongs" -> library
                "playbackSourceIdentity" -> null
                "refreshed" -> args!![0]
                "getAcceptsForeignTracks" -> false
                "playlistAccepts" -> true
                "playlistEntries" -> null
                "playlistsForSong", "allPlaylists" -> listOf(Playlist("playlist", host, "", "", tracks.size))
                "collectionTracks" -> tracks
                "createPlaylistWithId" -> "made"
                "addSongsToPlaylist" -> {
                    @Suppress("UNCHECKED_CAST") val songs = args!![1] as List<Song>
                    batches += songs.size
                    (writesLeft-- > 0).also { if (it) tracks = tracks + songs }
                }
                else -> error("Unexpected ${method.name}")
            }
        } as MediaBackend
    }

    private fun songs(prefix: String, count: Int) = List(count) { Song("$prefix$it", "$prefix$it", "Artist", "Album", "", 180) }

    @Test fun addsOnlyWhatIsMissingInBatchesAndTellsOnce() = runBlocking {
        val library = songs("s", 230)
        val source = Source("https://one.invalid", library)
        source.tracks = library.take(5)
        val changes = mutableListOf<String>()
        val editor = PlaylistSongsEditor(source.backend, library, onChanged = changes::add)
        assertFalse("not offered yet", editor.add("playlist").complete)
        editor.playlists()
        assertEquals(PlaylistWrite(225, already = 5), editor.add("playlist"))
        assertEquals(listOf(100, 100, 25), source.batches)
        assertEquals(listOf("playlist"), changes)
        assertEquals(PlaylistWrite(0, already = 230), editor.add("playlist"))
        assertEquals(1, changes.size)
    }

    @Test fun aBatchThatFailsReportsWhatWentIn() = runBlocking {
        val source = Source("https://one.invalid", songs("s", 150))
        source.writesLeft = 1
        val changes = mutableListOf<String>()
        val editor = PlaylistSongsEditor(source.backend, source.library, onChanged = changes::add)
        editor.playlists()
        assertEquals(PlaylistWrite(100, complete = false), editor.add("playlist"))
        assertEquals(listOf("playlist"), changes)
    }

    @Test fun nothingIsWrittenOnceTheLibraryChanged() = runBlocking {
        val source = Source("https://one.invalid", songs("s", 2))
        var active = true
        val editor = PlaylistSongsEditor(source.backend, source.library, isActive = { active })
        editor.playlists()
        active = false
        assertFalse(editor.add("playlist").complete)
        assertFalse(editor.create("New").complete)
        assertTrue(source.batches.isEmpty())
    }

    @Test fun picksFromTwoAccountsFitOnlyAPlaylistThatMixesThem() = runBlocking {
        val first = Source("https://one.invalid", songs("a", 1))
        val second = Source("https://two.invalid", songs("b", 1))
        val catalogue = MergedBackend(listOf(first.backend, second.backend), first.backend.session)
        val both = catalogue.allSongs()
        assertEquals(1, PlaylistSongsEditor(catalogue, both.take(1)).playlists().size)
        assertTrue(PlaylistSongsEditor(catalogue, both).playlists().isEmpty())
        val firstList = catalogue.playlistsForSong(both[0].id).single().id
        assertTrue(catalogue.playlistAccepts(firstList, both[0].id))
        assertFalse(catalogue.playlistAccepts(firstList, both[1].id))

        val catalog = Proxy.newProxyInstance(LocalCatalog::class.java.classLoader, arrayOf(LocalCatalog::class.java)) { _, method, _ ->
            when (method.name) { "getSongs" -> emptyList<Song>(); "song" -> null; "ensureLoaded" -> Unit; "isLoaded" -> true; else -> error("Unexpected ${method.name}") }
        } as LocalCatalog
        val store = LocalStore(temp.root)
        store.createPlaylist("Mix")
        val local = LocalBackend(catalog, store, Session("local", "Me", "", "local", ServerType.LOCAL))
        val merged = MergedBackend(listOf(local, first.backend, second.backend), first.backend.session)
        val picks = merged.allSongs()
        val editor = PlaylistSongsEditor(merged, picks)
        val mix = editor.playlists().single()
        assertEquals("Mix", mix.title)
        assertTrue(picks.all { merged.playlistAccepts(mix.id, it.id) })
        assertEquals(PlaylistWrite(2), editor.add(mix.id))
        assertEquals(picks.map { it.id }, merged.collectionTracks("playlist", mix.id).map { it.id })

        assertEquals(PlaylistWrite(2), editor.create(" Both "))
        assertEquals(listOf("Mix", "Both"), store.playlists().map { it.title })
    }
}
