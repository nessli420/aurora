package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.aurora.music.data.CollectionShuffle
import com.aurora.music.data.DetailData
import com.aurora.music.data.SongFocus
import com.aurora.music.data.remote.ArtistInfo
import com.aurora.music.model.accent
import com.aurora.music.ui.library.Harness
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.library.pixels
import com.aurora.music.ui.library.save
import com.aurora.music.ui.playing.LocalFindPlayingSong
import com.aurora.music.ui.playing.LocalQueuePlayback
import com.aurora.music.ui.playing.QueuePlayback
import com.aurora.music.ui.playing.rememberFindPlayingSong
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.ui.testing.region
import com.aurora.music.ui.theme.readableAccent
import com.aurora.music.viewmodel.DetailUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image

class DetailScreenTest {
    private val label = "browse-b"

    @Composable
    private fun Detail(state: DetailUiState, kind: String, artistInfo: ArtistInfo? = null, isPlaying: Boolean = true,
                       onShufflePlay: () -> Unit = {},
                       origin: String? = null, onPlayPlaylist: (CollectionShuffle) -> Unit = {},
                       onOpenOffline: (() -> Unit)? = null, onOpen: (String, String) -> Unit = { _, _ -> }) = DetailScreen(
        contentPadding = PaddingValues(bottom = 96.dp), state = state, likedIds = setOf("s1", "s3"), currentSongId = "s2", isPlaying = isPlaying,
        onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = { onShufflePlay() }, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = onOpen,
        itemKind = kind, isItemLiked = kind == "album", onToggleItemLike = {}, downloadedIds = setOf("s0"), onDownload = {}, onRemoveDownload = {},
        onDownloadAll = {}, onRemoveDownloads = {}, onEditPlaylist = { _, _ -> true }, onDeletePlaylist = {}, isPinned = true, artistInfo = artistInfo,
        onOpenOffline = onOpenOffline,
        collectionKey = origin, onPlayPlaylist = { _, _, _, mode -> onPlayPlaylist(mode) },
    )

    private fun shot(name: String, width: Int = 1180, height: Int = 860, content: @Composable () -> Unit) =
        Harness(width, height) { content() }.use { it.settle(1200).save(label, name) }

    @Test fun albumPaintsItsArtwork() {
        val image = shot("detail-album") { Detail(DetailUiState(loading = false, data = Samples.albumDetail), "album") }
        assertTrue(image.distinctColors(6) > 200)
    }

    @Test fun likedHeaderKeepsItsOwnArtworkWhenTheCollectionCoverChanges() {
        for (width in listOf(420, 1000)) {
            var cover by mutableStateOf(Samples.art(1))
            Harness(width, 860) {
                val data = Samples.playlistDetail.copy(info = Samples.playlistDetail.info.copy(artUrl = cover))
                Detail(DetailUiState(loading = false, data = data), "liked")
            }.use { scene ->
                fun headerPixels() = scene.settle(500).use { frame ->
                    Bitmap.makeFromImage(frame).use { bitmap ->
                        (80..190 step 5).flatMap { x -> (80..190 step 5).map { y -> bitmap.getColor(x, y) } }
                    }
                }
                val initial = headerPixels()
                cover = Samples.art(7)
                assertEquals("Liked Songs artwork at ${width}dp", initial, headerPixels())
            }
        }
    }

    @Test fun coverResizesWithThePaneOnBothSidesOfTheOldBreakpoint() {
        var width by mutableIntStateOf(700)
        Harness(920, 860) {
            Box(Modifier.width(width.dp)) { Detail(DetailUiState(loading = false, data = Samples.albumDetail), "album") }
        }.use { scene ->
            scene.settle(900).close()
            fun rightEdge(at: Int): Int {
                width = at
                repeat(4) { scene.frame().close() }
                return scene.frame(600).save(label, "detail-cover-$at").use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        (80..300).first { x ->
                            val c = Color(bitmap.getColor(x, 140))
                            c.red - c.green < 0.25f || c.red < 0.5f
                        }
                    }
                }
            }
            val early = rightEdge(700)
            val middle = rightEdge(750)
            val before = rightEdge(799)
            val after = rightEdge(801)
            assertTrue("cover still jumps when the pane crosses 800 dp: $before -> $after", after - before in 0..2)
            assertTrue("cover size should follow each step of the drag: $early, $middle, $before", middle > early + 2 && before > middle + 2)
            assertEquals("reversing the drag returns the cover to its earlier width", middle, rightEdge(750))
        }
    }

    @Test fun blankArtworkFallsBackToInfoAccent() {
        val data = DetailData(Samples.albumDetail.info.copy(artUrl = ""), Samples.albumDetail.tracks)
        val image = shot("detail-album-noart") { Detail(DetailUiState(loading = false, data = data), "album") }
        val expected = readableAccent(data.info.accent, darkBackground = true)
        fun near(c: Color) = kotlin.math.abs(c.red - expected.red) + kotlin.math.abs(c.green - expected.green) + kotlin.math.abs(c.blue - expected.blue) < 0.03f
        assertTrue(image.pixels().count { near(Color(it)) } > 400)
    }

    private fun playlistWithGreenTrack() = DetailData(
        Samples.playlistDetail.info.copy(title = "Midnight Bloom and Velvet Skyline", subtitle = "First line\nSecond line"),
        listOf(Samples.songs.first().copy(artworkUrl = Samples.art(7))),
    )

    private fun firstSong(frame: Image): Int = frame.use { image ->
        Bitmap.makeFromImage(image).use { bitmap ->
            (250..680).first { y ->
                val pixel = Color(bitmap.getColor(96, y))
                pixel.green - pixel.red > 0.30f && pixel.green > pixel.blue
            }
        }
    }

    @Test fun songRowsEaseUpWhenAPlaylistTitleFitsOnOneLine() {
        val data = playlistWithGreenTrack()
        var width by mutableIntStateOf(630)
        Harness(960, 820) {
            Box(Modifier.width(width.dp)) { Detail(DetailUiState(loading = false, data = data), "liked") }
        }.use { scene ->
            val before = firstSong(scene.settle(900))
            width = 800
            val moving = List(28) { firstSong(scene.frame()) }
            val after = firstSong(scene.settle(600))
            assertTrue("the title did not unwrap: $before -> $after", before > after + 4)
            assertTrue("first song jumped up immediately: $moving", moving.distinct().count { it in after + 1 until before } >= 2)
        }
    }

    @Test fun songsFollowTheFullBleedHeaderTransitionInBothDirections() {
        val data = playlistWithGreenTrack()
        var width by mutableIntStateOf(479)
        Harness(960, 820) {
            Box(Modifier.width(width.dp)) { Detail(DetailUiState(loading = false, data = data), "liked") }
        }.use { scene ->
            val narrow = firstSong(scene.settle(1000))
            width = 481
            val growing = List(30) { firstSong(scene.frame()) }
            val wide = firstSong(scene.settle(400))
            assertTrue("expected the wide header to use less height: $narrow -> $wide", wide < narrow - 32)
            assertTrue("leaving the full-bleed header jumped the songs: $growing", growing.distinct().count { it in wide + 2 until narrow - 2 } >= 3)
            width = 479
            val shrinking = List(30) { firstSong(scene.frame()) }
            assertTrue("returning to the full-bleed header jumped the songs: $shrinking", shrinking.distinct().count { it in wide + 2 until narrow - 2 } >= 3)
            assertEquals(narrow, firstSong(scene.settle(400)))
        }
    }

    @Test fun artistShowsAboutAndReleaseShelves() {
        val plain = shot("detail-artist-plain") { Detail(DetailUiState(loading = false, data = Samples.artistDetail), "artist") }
        val enriched = shot("detail-artist") { Detail(DetailUiState(loading = false, data = Samples.artistDetail, artistInfo = Samples.artistInfo), "artist", Samples.artistInfo) }
        assertFalse(plain.pixels().contentEquals(enriched.pixels()))
    }

    @Test fun playlistOffersGenreChips() {
        val image = shot("detail-playlist") { Detail(DetailUiState(loading = false, data = Samples.playlistDetail), "playlist") }
        assertTrue(image.distinctColors(6) > 200)
    }

    @Test fun playlistHeaderMenuOpensThePausedTracksSource() {
        val opened = mutableListOf<Pair<String, String>?>()
        Harness(460, 860) {
            val find = rememberFindPlayingSong("playlist:2:source", available = true, hasQueue = true) { opened.add(it) }
            CompositionLocalProvider(LocalFindPlayingSong provides find) {
                Detail(DetailUiState(loading = false, data = Samples.playlistDetail), "playlist", isPlaying = false)
            }
        }.use { scene ->
            scene.settle().close()
            scene.click(424f, 28f) // The three dots on the artwork header.
            scene.settle(350).close()
            scene.click(344f, 84f) // Show in playlist at the top of the menu.
            scene.settle(350).close()
            assertEquals(listOf("playlist" to "2:source"), opened)
            scene.click(344f, 84f)
            assertEquals("Selecting the action dismisses the menu", 1, opened.size)
        }
    }

    @Test fun readyOfflineOpensFromThePlaylistAndLikedSongsOverflow() {
        for (kind in listOf("playlist", "liked")) {
            var opens = 0
            Harness(460, 860) {
                Detail(DetailUiState(loading = false, data = Samples.playlistDetail), kind, onOpenOffline = { opens++ })
            }.use { scene ->
                scene.settle().close()
                scene.click(424f, 28f)
                scene.settle(350).close()
                assertEquals(0, opens)
                scene.click(344f, 84f)
                scene.settle(350).close()
                assertEquals(kind, 1, opens)
            }
        }
    }

    @Test fun playlistShuffleEditsThePlayingQueueAndStagesOtherChoices() {
        val key = "playlist:2:mine"
        val starts = mutableListOf<CollectionShuffle>()
        var toggles = 0
        var queue by mutableStateOf(QueuePlayback(origin = "playlist:other", playing = true))
        Harness(460, 860) {
            CompositionLocalProvider(LocalQueuePlayback provides queue.copy(cyclePlayingShuffle = { requested ->
                val matches = requested == queue.origin && queue.playing
                if (matches) queue = queue.copy(mode = queue.mode.next())
                matches
            })) {
                Detail(DetailUiState(loading = false, data = Samples.playlistDetail), "playlist", origin = key,
                    onShufflePlay = { error("Selecting a playlist shuffle mode started playback") },
                    onPlayPlaylist = { mode ->
                        starts += mode
                        queue = QueuePlayback(key, playing = true, mode = mode) {
                            toggles++
                            queue = queue.copy(playing = !queue.playing)
                        }
                    })
            }
        }.use { scene ->
            scene.settle().close()
            fun menu(y: Float) {
                scene.click(424f, 28f)
                scene.settle(250).close()
                scene.click(344f, y)
                scene.settle(250).close()
            }
            menu(132f) // Shuffle on.
            menu(132f) // Shuffle with autoplay.
            assertTrue(starts.isEmpty())
            assertEquals("playlist:other", queue.origin)
            menu(84f)
            assertEquals(listOf(CollectionShuffle.SMART), starts)
            menu(84f)
            menu(84f)
            assertEquals(2, toggles)
            assertTrue(queue.playing)
            menu(132f) // Live shuffle changes the current queue in place.
            assertEquals(CollectionShuffle.OFF, queue.mode)
            menu(132f)
            assertEquals(CollectionShuffle.SHUFFLE, queue.mode)
            assertEquals(listOf(CollectionShuffle.SMART), starts)
            assertEquals(2, toggles)
            menu(84f) // A paused playlist waits for Play.
            menu(132f)
            assertFalse(queue.playing)
            assertEquals(CollectionShuffle.SHUFFLE, queue.mode)
            menu(84f)
            assertEquals(listOf(CollectionShuffle.SMART, CollectionShuffle.SMART), starts)
            assertTrue(queue.playing)
        }
    }

    @Test fun findPausedSongLoadsLaterPagesAndShowsItsRow() {
        val template = Samples.playlistDetail
        val songs = List(500) { i -> Samples.songs[i % Samples.songs.size].copy(id = "2:track-$i", title = "Track $i") }
        var loaded by mutableIntStateOf(100)
        var clicked: String? = null
        var missing = false
        Harness(920, 460) {
            val data = template.copy(info = template.info.copy(songCount = songs.size), tracks = songs.take(loaded))
            DetailScreen(
                contentPadding = PaddingValues(), state = DetailUiState(loading = false, data = data, canLoadMore = loaded < songs.size),
                likedIds = emptySet(), currentSongId = songs[450].id, isPlaying = false, itemKind = "playlist",
                onBack = {}, onPlayAll = { tracks, i -> clicked = tracks[i].id }, onShufflePlay = {}, onAddToQueue = {},
                onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, isItemLiked = false, onToggleItemLike = {},
                downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                onEditPlaylist = { _, _ -> true }, onDeletePlaylist = {},
                onLoadMore = { loaded = (loaded + 100).coerceAtMost(songs.size) },
                focus = SongFocus(songs[450].id, 0), onFocusMissing = { missing = true },
            )
        }.use { scene ->
            scene.settle(1200).close()
            assertEquals(500, loaded)
            assertFalse(missing)
            assertEquals(null, clicked)
            // With the requested row at the top, clicking the first title selects track 450.
            scene.click(220f, 24f)
            scene.settle(250).close()
            assertEquals(songs[450].id, clicked)
        }
    }

    @Test fun narrowPaneUsesFullBleedHeader() {
        val narrow = shot("detail-narrow", width = 460) { Detail(DetailUiState(loading = false, data = Samples.albumDetail), "album") }
        val wide = shot("detail-album-wide") { Detail(DetailUiState(loading = false, data = Samples.albumDetail), "album") }
        fun artAt(px: IntArray, w: Int, x: Int, y: Int) = Color(px[y * w + x]).let { it.red - it.green > 0.25f }
        assertTrue(artAt(narrow.pixels(), 460, 400, 200))
        assertFalse(artAt(wide.pixels(), 1180, 400, 200))
    }

    @Test fun albumArtistLinkOpensArtist() {
        val opened = mutableListOf<Pair<String, String>>()
        Harness(1180, 860) { Detail(DetailUiState(loading = false, data = Samples.albumDetail), "album", onOpen = { k, i -> opened += k to i }) }.use { h ->
            h.settle(1200).save(label, "detail-album-meta")
            h.click(290f, 191f)
            h.settle(200)
        }
        assertEquals(listOf("artist" to "ar0"), opened)
    }

    @Test fun artistSeeAllRevealsEveryPopularTrack() {
        Harness(1180, 860) { Detail(DetailUiState(loading = false, data = Samples.artistDetail), "artist") }.use { h ->
            val preview = h.settle(1200).save(label, "detail-artist-popular")
            h.click(1110f, 332f)
            val expanded = h.settle(600).save(label, "detail-artist-popular-all")
            assertFalse(preview.region(24, 650, 600, 720).contentEquals(expanded.region(24, 650, 600, 720)))
        }
    }

    @Test fun loadingAndFailedStates() {
        val loading = shot("detail-loading") { Detail(DetailUiState(loading = true), "album") }
        val failed = shot("detail-failed") { Detail(DetailUiState(loading = false), "album") }
        assertFalse(loading.pixels().contentEquals(failed.pixels()))
    }
}
