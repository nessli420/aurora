package com.aurora.music.ui.collection

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.MusicRepository
import com.aurora.music.data.PageLayout
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.foryou.MixKind
import com.aurora.music.model.LibraryFilter
import com.aurora.music.model.LibraryLayout
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.home.BrowseScene
import com.aurora.music.ui.home.Sample
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.screens.home.HomeScreen
import com.aurora.music.ui.screens.library.LibraryScreen
import com.aurora.music.ui.uxaudit.AuditPlayer
import com.aurora.music.ui.uxaudit.AuditScene
import com.aurora.music.viewmodel.HomeUiState
import com.aurora.music.viewmodel.SongTaps
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The menu as the app builds it, telling [done] what it was asked to do. */
internal fun testMenus(container: DesktopContainer, done: MutableList<String> = mutableListOf(), repository: MusicRepository = container.repository) = CollectionMenus(
    repository, container.settingsStore, container.follows, container.scope, SongTaps(container.scope) { done += "failed" },
    connection = { CollectionConnection(container.backend?.session?.server.orEmpty(), container.backend?.session?.accountKey(), offline = false, keepsDownloads = true) },
    likedIds = { emptySet() },
    play = { kind, id, songs, total, shuffle -> done += "play $kind $id ${songs.size}/$total $shuffle" },
    addToQueue = { songs -> done += "queue ${songs.size}" },
    toggleLike = { id, kind -> done += "like $kind $id" },
    open = { kind, id -> done += "open $kind $id" },
    editSmart = { done += "rules $it" },
    save = { title, text -> done += "save $title ${text.lines().count { it.isNotBlank() && !it.startsWith("#") }}" },
    message = { done += it },
)

/** [content] with the menus of the app around it. */
@Composable
internal fun WithMenus(done: MutableList<String> = mutableListOf(), repository: MusicRepository? = null, content: @Composable () -> Unit) {
    val container = LocalDesktopContainer.current
    val menus = remember { testMenus(container, done, repository ?: container.repository) }
    CompositionLocalProvider(LocalCollectionMenus provides menus) {
        content()
        CollectionMenuHost(menus)
    }
}

class CollectionMenuTest {
    private val layouts = listOf(PageLayout.CLASSIC, PageLayout.CONSOLE, PageLayout.DRIFT, PageLayout.SPOTLIGHT, PageLayout.COVER)

    // right-clicks all over the page and gathers whose menus came up
    private fun found(name: String, layout: Int, height: Int = 3000, content: @Composable () -> Unit): Set<Pair<String, String>> {
        lateinit var menus: CollectionMenus
        val found = mutableSetOf<Pair<String, String>>()
        BrowseScene(name, 1208, height, UiPrefs(pageLayout = layout, searchStyle = layout, detailStyle = layout, songListStyle = layout, otherStyle = layout)) {
            val container = LocalDesktopContainer.current
            menus = remember { testMenus(container) }
            CompositionLocalProvider(LocalPlayer provides AuditPlayer(), LocalCollectionMenus provides menus, content = content)
        }.use { scene ->
            scene.shot()
            for (y in 20 until height step 36) for (x in 24 until 1208 step 60) {
                scene.press(x.toFloat(), y.toFloat())
                menus.shown?.let { found += it.item.kind to it.item.id }
                menus.shown = null
            }
        }
        return found
    }

    @Test fun everyHomeLayoutOpensTheMenuOfItsAlbumsPlaylistsAndMixes() {
        val data = HomeData(newReleases = Sample.albums.take(1), recentlyPlayed = Sample.albums.subList(2, 4), mostPlayed = Sample.albums.subList(4, 6),
            random = Sample.albums.takeLast(2) + Sample.albums[1], playlists = Sample.playlists.take(2),
            sections = listOf(HomeFeedSection("feed", "For you", items = listOf(HomeFeedItem.Record(Sample.albums[0].copy(id = "fed")),
                HomeFeedItem.Collection(Sample.playlists[0].copy(id = "fed")), HomeFeedItem.Performer(Sample.artists[0])))))
        val mix = GeneratedMix("daily-1", MixKind.DAILY, 1, artists = listOf("Slowdive"), songs = Sample.songs)
        val expected = (Sample.albums.map { "album" to it.id } + Sample.playlists.take(2).map { "playlist" to it.id } +
            listOf("album" to "fed", "playlist" to "fed", MIX_KIND to mix.id)).toSet()
        for (layout in layouts) {
            val seen = found("menu-home-$layout", layout) {
                HomeScreen(contentPadding = PaddingValues(), state = HomeUiState(loading = false, data = data), username = "Mara", onOpenDrawer = {}, onOpenSettings = {},
                    onOpenDetail = { _, _ -> }, onPlayAlbum = {}, onPlayAll = { _, _ -> }, mixes = listOf(mix))
            }
            assertEquals("$layout misses some", emptySet<Pair<String, String>>(), expected - seen)
            assertEquals("$layout has menus for nothing else", emptySet<Pair<String, String>>(), seen - expected)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun theMenuOfAHeldCardOpensUnderItAlsoFromRightToLeft() = AccountEnvironment().use { environment ->
        val card = Rect(400f, 100f, 550f, 250f)
        for (direction in LayoutDirection.entries) runSkikoComposeUiTest(size = Size(1000f, 800f)) {
            setContent { environment.Content { CompositionLocalProvider(LocalLayoutDirection provides direction) { WithMenus {
                val menus = LocalCollectionMenus.current
                LaunchedEffect(Unit) { menus?.show(Sample.albums[0].asCollection(), card) }
            } } } }
            waitForIdle()
            val menu = onAllNodes(hasClickAction() and hasAnyAncestor(isPopup())).onFirst().fetchSemanticsNode().boundsInWindow
            if (direction == LayoutDirection.Ltr) assertEquals("$menu", card.left, menu.left, 1f) else assertEquals("$menu", card.right, menu.right, 1f)
        }
    }

    @Test fun optionsActOnTheWholeAlbumWithoutItsPageOpen() {
        AuditScene("collection-menu", 1200, 800) {}.use { scene ->
            val container = scene.container
            val done = mutableListOf<String>()
            val menus = testMenus(container, done)
            val album = container.folderLibrary.albums.first { it.title == "Nocturne" }
            val songs = container.folderLibrary.songsByAlbumId(album.id)
            val item = album.asCollection()
            fun next(ask: () -> Unit): String {
                done.clear()
                ask()
                val until = System.currentTimeMillis() + 10_000
                while (done.isEmpty() && System.currentTimeMillis() < until) scene.settle(30, 1)
                return done.first()
            }
            assertEquals("play album ${album.id} ${songs.size}/${songs.size} true", next { menus.play(item, shuffle = true) })
            assertEquals("queue ${songs.size}", next { menus.queue(item, null) })
            assertEquals("open artist ${songs.first().artistId}", next { menus.openArtist(item, null, menus.open) })
            assertEquals("a missing one says so", "failed", next { menus.queue(item.copy(id = "gone"), null) })

            val playlist = runBlocking { container.repository.allPlaylists() }.first()
            assertEquals("save ${playlist.title} ${playlist.songCount}", next { menus.export(playlist.asCollection()) })
            menus.delete(playlist.asCollection(), null)
            val until = System.currentTimeMillis() + 10_000
            while (runBlocking { container.repository.allPlaylists() }.any { it.id == playlist.id } && System.currentTimeMillis() < until) scene.settle(30, 1)
            assertTrue(runBlocking { container.repository.allPlaylists() }.none { it.id == playlist.id })
        }
    }

    @Test fun anAlbumSharedByArtistsHasNoneToGoTo() {
        val info = Samples.albumDetail
        assertNotNull(info.copy(tracks = info.tracks.map { it.copy(artistId = "ar0") }).artistId())
        assertNull(info.copy(info = info.info.copy(subtitle = "Various Artists • 2024"), tracks = info.tracks.mapIndexed { i, song ->
            song.copy(artist = "Artist $i", artistId = "ar$i") }).artistId())
    }
}
