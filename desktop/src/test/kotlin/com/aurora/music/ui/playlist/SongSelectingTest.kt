package com.aurora.music.ui.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PlaylistSuggestions
import com.aurora.music.data.PlaylistWrite
import com.aurora.music.data.PreviewOutput
import com.aurora.music.data.PreviewedPlayer
import com.aurora.music.data.SongPreviews
import com.aurora.music.data.SuggestionShelf
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.localization.AppStrings
import com.aurora.music.model.Song
import com.aurora.music.ui.components.SongRow
import com.aurora.music.ui.library.Harness
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.library.save
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.viewmodel.DetailUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

@OptIn(ExperimentalComposeUiApi::class)
class SongSelectingTest {
    private val label = "selection"
    private val songs = Samples.songs.take(8)
    private val played = mutableListOf<String>()
    private val removed = mutableListOf<List<String>>()
    // how the removal asked for last went
    private var answer: (PlaylistWrite) -> Unit = {}
    private val queued = mutableListOf<List<String>>()
    private var shown by mutableStateOf(songs)
    private var open by mutableStateOf(true)
    private var rest: (suspend () -> List<Song>)? by mutableStateOf(null)
    private val offered = mutableListOf<Pair<List<String>, Int>>()
    // one that every second song has in its own menu, and one that is asked about
    private val offer = SelectionOffer(Icons.Filled.Download, R.string.text_download_a479c9, { it.id in setOf("s0", "s2", "s4") }) { songs, picked -> offered += songs.ids() to picked }
    private val askedOffer = SelectionOffer(Icons.Filled.DownloadDone, R.string.text_remove_downloads_cbe8be, { it.id == "s1" }, asks = true) { songs, picked -> offered += songs.ids() to picked }
    private val controller = SelectionController(SongSelecting(), SelectionActions(playNext = {}, addToQueue = { queued += it.ids() }, editor = { repository.playlistEditor(it) }, message = { said += it },
        offers = listOf(offer, askedOffer)))
    private val said = mutableListOf<String>()
    private val written = mutableListOf<Pair<Any?, Any?>>()
    private val account = Proxy.newProxyInstance(MediaBackend::class.java.classLoader, arrayOf(MediaBackend::class.java)) { _, method, args ->
        when (method.name) {
            "signedIn" -> true
            "playbackSourceIdentity" -> null
            "getLibraryViews" -> emptyList<Any>()
            "playlistsForSong" -> Samples.playlists
            "collectionTracks" -> songs.take(1)
            "addSongsToPlaylist" -> { written += args[0] to args[1]; true }
            else -> throw UnsupportedOperationException(method.name)
        }
    } as MediaBackend
    private val root = Files.createTempDirectory("aurora-selecting").toFile()
    private val container = lazy { DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local"))) }
    private val repository by lazy { MusicRepository({ account }, container.value.downloadManager) }
    private val ctrl = PointerKeyboardModifiers(isCtrlPressed = true)
    private val shift = PointerKeyboardModifiers(isShiftPressed = true)

    private fun List<Song>.ids() = map { it.id }
    private fun picked() = controller.selecting.songs.ids()
    private fun Harness.row(i: Int, keys: PointerKeyboardModifiers? = null) { click(150f, i * 56f + 28f, keys); settle(120).close() }

    @After fun close() {
        AppStrings.setLocale("")
        if (container.isInitialized()) container.value.closeAndJoin()
        root.deleteRecursively()
    }

    // rows are 56 dp tall from the top, the bar sits at the bottom
    private fun page(width: Int = 1100, body: (Harness) -> Unit) = Harness(width, 640) {
        CompositionLocalProvider(LocalSongSelecting provides controller.selecting, LocalSelectionController provides controller) {
            Box(Modifier.fillMaxSize()) {
                if (open) SongPicking(shown, "list", { songs, done -> removed += songs.ids(); answer = done }, fetchAll = rest) {
                    Column { shown.forEach { song -> SongRow(song, false, false, onClick = { played += song.id }, onToggleLike = {}) } }
                }
                SelectionBar(controller, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                SelectionDialogs(controller)
            }
        }
    }.use { it.settle(300).close(); body(it) }

    @Test fun ctrlAndShiftPickLikeAnyFileList() = page { scene ->
        scene.row(1)
        assertEquals("a plain click still plays", listOf("s1"), played)
        scene.row(1, ctrl)
        scene.row(4, shift)
        assertEquals(listOf("s1", "s2", "s3", "s4"), picked())
        scene.settle(300).save(label, "picked").close()
        // once picking, a plain click picks too
        scene.row(6)
        scene.row(2)
        assertEquals(listOf("s1", "s3", "s4", "s6"), picked())
        assertEquals(listOf("s1"), played)
        scene.row(1); scene.row(3); scene.row(4); scene.row(6)
        assertFalse(controller.selecting.active)
        scene.row(3)
        assertEquals("nothing picked, so it plays again", listOf("s1", "s3"), played)
    }

    @Test fun aSelectionEndsWithItsListAndKeepsWhatAFilterHides() = page { scene ->
        scene.row(5, ctrl)
        scene.row(0, ctrl)
        shown = songs.take(3)
        scene.settle(150).close()
        assertEquals(listOf("s0", "s5"), picked())
        open = false
        scene.settle(150).close()
        assertFalse(controller.selecting.active)
    }

    @Test fun ctrlAPicksTheListThatIsOpen() = page { scene ->
        controller.selecting.selectAll()
        scene.settle(150).close()
        assertTrue(controller.selecting.coversAll)
        controller.addToQueue()
        assertEquals(listOf(songs.ids()), queued)
        assertFalse(controller.selecting.active)
    }

    @Test fun removingAsksFirst() = page { scene ->
        scene.row(2, ctrl)
        scene.row(3, ctrl)
        assertTrue(controller.removable)
        controller.remove()
        scene.settle(500).save(label, "confirm").close()
        assertTrue(removed.isEmpty())
        assertTrue("still picked while asking", controller.selecting.active)
        controller.confirmRemove()
        scene.settle(150).close()
        assertEquals(listOf(listOf("s2", "s3")), removed)
        assertFalse(controller.selecting.active)
        answer(PlaylistWrite(2))
        assertEquals(listOf("Removed 2 tracks"), said)
        assertFalse(controller.selecting.active)
    }

    @Test fun whatCouldntBeRemovedIsPickedAgain() = page { scene ->
        for (i in 1..4) scene.row(i, ctrl)
        fun remove(done: PlaylistWrite, meanwhile: () -> Unit = {}) {
            controller.remove()
            controller.confirmRemove()
            meanwhile()
            answer(done)
            scene.settle(150).close()
        }
        remove(PlaylistWrite(3, complete = false))
        assertEquals("Removed 3 of 4 tracks. Try the rest again.", said.last())
        assertEquals(listOf("s4"), picked())
        remove(PlaylistWrite(0, complete = false))
        assertEquals(listOf(listOf("s1", "s2", "s3", "s4"), listOf("s4")), removed)
        assertEquals("nothing went, so all of them are tried again", listOf("s4"), picked())
        // somebody who went on to other songs keeps those
        remove(PlaylistWrite(0, complete = false)) { scene.row(0, ctrl) }
        assertEquals(listOf("s0"), picked())
        // and there is nothing to pick in on a page that was left
        remove(PlaylistWrite(0, complete = false)) { open = false; scene.settle(150).close() }
        assertFalse(controller.selecting.active)
        assertEquals("it still says so", 4, said.size)
    }

    @Test fun aRangeEndsAtTheRowThatWasClicked() {
        // the second song is in the playlist twice
        shown = songs.take(4) + songs[1].copy() + songs[5]
        page { scene ->
            scene.row(2, ctrl)
            scene.row(4, shift)
            assertEquals(listOf("s1", "s2", "s3"), picked())
            controller.selecting.clear()
            // the same after the playlist was read again
            shown = shown.map { it.copy() } + songs[6]
            scene.settle(150).close()
            scene.row(2, ctrl)
            scene.row(4, shift)
            assertEquals(listOf("s1", "s2", "s3"), picked())
        }
    }

    @Test fun aSongThatIsInThePlaylistTwiceIsAskedAboutTwice() {
        shown = listOf(songs[0], songs[1], songs[0])
        page { scene ->
            scene.row(0, ctrl)
            assertEquals("one song", listOf("s0"), picked())
            controller.remove()
            assertEquals(2, controller.removing?.entries)
            scene.settle(500).save(label, "confirm-copies").close()
            controller.confirmRemove()
            assertEquals(listOf(listOf("s0")), removed)
            answer(PlaylistWrite(1))
            assertEquals(listOf("Removed 2 tracks"), said)
            controller.selecting.toggle(SelectableSongs().apply { songs = shown; all = shown; remove = { _, _ -> } }, songs[1])
            controller.remove()
            assertEquals(1, controller.removing?.entries)
        }
    }

    @Test fun whatASongHasInItsOwnMenuWorksForSeveral() = page { scene ->
        scene.row(3, ctrl)
        assertTrue("not a song that can be downloaded", controller.offers().isEmpty())
        scene.row(2); scene.row(0)
        assertEquals(listOf(offer), controller.offers())
        controller.take(offer)
        assertEquals("in the order of the list, without the one that can't be", listOf(listOf("s0", "s2") to 3), offered)
        assertFalse(controller.selecting.active)
        scene.row(1, ctrl); scene.row(0)
        assertEquals(listOf(offer, askedOffer), controller.offers())
        controller.take(askedOffer)
        scene.settle(500).save(label, "confirm-downloads").close()
        assertEquals(1, offered.size)
        assertTrue("still picked while asking", controller.selecting.active)
        controller.confirmRemove()
        assertEquals(listOf("s1") to 2, offered.last())
        assertFalse(controller.selecting.active)
    }

    @Test fun selectingAllOfALongListPicksWhatIsNotLoadedYetToo() {
        val read = CompletableDeferred<List<Song>>()
        val all = Samples.songs.take(20)
        rest = { read.await() }
        page { scene ->
            controller.selecting.selectAll()
            scene.settle(150).save(label, "loading").close()
            assertEquals(songs.ids(), picked())
            assertFalse("there is more to come", controller.selecting.coversAll)
            assertTrue(controller.selecting.fetching != null)
            // one that was dropped in the meantime stays dropped
            scene.row(2)
            read.complete(all)
            scene.settle(200).close()
            assertEquals(all.ids() - "s2", picked())
            assertNull(controller.selecting.fetching)
            assertFalse(controller.selecting.coversAll)
            scene.row(2)
            assertTrue(controller.selecting.coversAll)
            controller.selecting.toggleAll()
            assertFalse(controller.selecting.active)
        }
    }

    @Test fun aLongListThatCantBeReadKeepsWhatIsThere() {
        val read = CompletableDeferred<List<Song>>()
        rest = { read.await() }
        page { scene ->
            controller.selecting.toggleAll()
            scene.settle(150).close()
            // the same button stops it
            controller.selecting.toggleAll()
            scene.settle(150).close()
            assertNull(controller.selecting.fetching)
            assertEquals(songs.ids(), picked())
            assertTrue(said.isEmpty())
            controller.selecting.toggleAll()
            scene.settle(150).close()
            read.completeExceptionally(java.io.IOException("down"))
            scene.settle(200).close()
            assertNull(controller.selecting.fetching)
            assertEquals(songs.ids(), picked())
            assertEquals(listOf("Couldn’t load the whole list. Only the songs loaded so far are selected."), said)
        }
    }

    @Test fun aNarrowWindowKeepsTheMainActionsAsIcons() = page(400) { scene ->
        scene.row(2, ctrl)
        scene.row(3)
        scene.settle(300).save(label, "narrow").close()
        assertEquals(listOf("s2", "s3"), picked())
    }

    @Test fun theBarOnlyShowsLabelsThatFit() {
        val english = listOf(99.dp, 60.dp, 89.dp, 146.dp)
        val german = listOf(156.dp, 146.dp, 183.dp, 139.dp)
        assertEquals(true to true, barFit(888.dp, 87.dp, english, icons = 5, iconsBesideLabels = 3))
        assertEquals(false to true, barFit(888.dp, 105.dp, german, icons = 5, iconsBesideLabels = 2))
        assertEquals("nothing to take out", true to true, barFit(888.dp, 105.dp, german.dropLast(1), icons = 4, iconsBesideLabels = 2))
        // on a phone the icons go first, and the number stands alone where its word would be cut
        assertEquals(false to true, barFit(400.dp, 105.dp, german, icons = 5, iconsBesideLabels = 3))
        assertEquals(false to false, barFit(320.dp, 105.dp, german, icons = 5, iconsBesideLabels = 3))
    }

    @Test fun everythingPickedGoesInOnePlaylist() = page { scene ->
        scene.row(0, ctrl)
        scene.row(2, shift)
        controller.addToPlaylist()
        scene.settle(700).save(label, "picker").close()
        assertTrue("still picked while choosing", controller.selecting.active)
        // under the title and the row for a new playlist
        scene.click(550f, 270f)
        scene.settle(500).close()
        assertEquals("the one already there isn't added twice", 1, written.size)
        assertEquals(listOf("s1", "s2"), (written.single().second as List<*>).map { (it as Song).id })
        assertEquals(1, said.size)
        assertFalse(controller.selecting.active)
    }

    @Test fun suggestionsSitUnderAPlaylistAndPreview() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val heard = mutableListOf<String>()
        val output = object : PreviewOutput {
            override suspend fun play(song: Song, startMs: suspend (Long) -> Long, onPlaying: (Long) -> Unit) {
                heard += song.id
                onPlaying(30_000)
                awaitCancellation()
            }
        }
        val player = object : PreviewedPlayer {
            override val playing = MutableStateFlow(false)
            override fun hold() = Unit
            override fun release(resume: Boolean) = Unit
        }
        val previews = SongPreviews(scope, output, player, lyrics = { null }, onFailed = {})
        val data = Samples.playlistDetail.copy(info = Samples.playlistDetail.info.copy(songCount = 3), tracks = songs.take(3))
        val shelf = SuggestionShelf(scope, PlaylistSuggestions({ _, avoid -> Samples.songs.drop(10) - avoid.toSet() }), 5, { data.tracks }) { true }
        val added = mutableListOf<Pair<String, Boolean>>()
        val ui = SuggestionsUi(shelf, 5, previews) { song, ok -> added += song.id to ok }
        try {
            Harness(1100, 960) {
                DetailScreen(contentPadding = PaddingValues(bottom = 24.dp), state = DetailUiState(loading = false, data = data), likedIds = emptySet(), currentSongId = "",
                    isPlaying = false, onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {},
                    onOpenDetail = { _, _ -> }, itemKind = "playlist", isItemLiked = false, onToggleItemLike = {}, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {},
                    onDownloadAll = {}, onRemoveDownloads = {}, onEditPlaylist = { _, _ -> true }, onDeletePlaylist = {}, isPinned = false,
                    collectionKey = "playlist:p", suggestions = ui)
            }.use { scene ->
                scene.settle(1200).close()
                val offered = shelf.state.value.songs
                assertEquals(5, offered.size)
                previews.toggle(offered[1])
                scene.settle(600).save(label, "suggestions").close()
                assertEquals(listOf(offered[1].id), heard)
                assertEquals(offered[1].id, previews.state.value.song?.id)
                shelf.refresh()
                scene.settle(300).close()
                assertTrue("a refresh brings other songs", shelf.state.value.songs.none { it in offered })
            }
        } finally { scope.cancel() }
    }

    @Test fun removalSaysHowFarItGot() {
        assertEquals("Removed 3 tracks", removedMessage(PlaylistWrite(3), 3))
        assertEquals("Removed 100 of 130 tracks. Try the rest again.", removedMessage(PlaylistWrite(100, complete = false), 130))
        assertTrue(removedMessage(PlaylistWrite(0, complete = false), 2).startsWith("Couldn’t remove"))
        assertEquals("every copy of it", "Removed 2 tracks", removedMessage(PlaylistWrite(1), 1, entries = 2))
    }

    @Test fun oneSongReadsRightInEveryLanguage() {
        val partly = PlaylistWrite(1, complete = false)
        for ((tag, texts) in mapOf(
            "es" to listOf("Quitado: 1 pista", "Canciones quitadas: 1 de 3. Vuelve a intentarlo con el resto."),
            "fr" to listOf("Retiré : 1 piste", "Titres retirés : 1 sur 3. Réessayez avec les autres."),
            "it" to listOf("Rimossi: 1 brano", "Brani rimossi: 1 su 3. Riprova con gli altri."),
            "hi" to listOf("हटाया गया: 1 ट्रैक", "हटाए गए ट्रैक: 3 में से 1। बाकी के लिए फिर कोशिश करें।"),
            "ur" to listOf("ہٹایا گیا: 1 ٹریک", "ہٹائے گئے ٹریکس: 3 میں سے 1۔ باقی کے لیے دوبارہ کوشش کریں۔"),
        )) {
            AppStrings.setLocale(tag)
            assertEquals(tag, texts, listOf(removedMessage(PlaylistWrite(1), 1), removedMessage(partly, 3)).map { it.filterNot { mark -> mark in '\u2066'..'\u2069' } })
        }
    }
}
