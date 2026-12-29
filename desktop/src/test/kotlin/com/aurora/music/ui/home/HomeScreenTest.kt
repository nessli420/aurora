package com.aurora.music.ui.home

import androidx.compose.foundation.layout.PaddingValues
import com.aurora.music.R
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedChoice
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.data.LOCAL_HOME_FEED
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.ui.screens.home.HomeScreen
import com.aurora.music.ui.screens.home.greetingRes
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.viewmodel.HomeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeScreenTest {
    private val library = HomeData(
        newReleases = Sample.albums.take(5),
        recentlyPlayed = Sample.albums.drop(2),
        mostPlayed = Sample.albums.reversed(),
        random = Sample.albums.shuffled(java.util.Random(4)),
        playlists = Sample.playlists,
        artists = Sample.artists,
        starred = Sample.songs.filter { it.liked },
    )

    // every layout puts the search bar under its greeting, and a click on it opens the search page
    @Test fun everyLayoutHasASearchBarThatOpensSearch() {
        for ((layout, at) in SEARCH_BARS) {
            val events = mutableListOf<String>()
            home("home-search-$layout", HomeUiState(loading = false, data = library), UiPrefs(pageLayout = layout), events, search = true).use { scene ->
                scene.shot()
                scene.click(at.first, at.second)
                assertEquals("layout $layout", listOf("search"), events)
            }
        }
    }

    @Test fun theGreetingFollowsTheTimeOfDay() {
        val expected = mapOf(8 to R.string.greeting_morning, 13 to R.string.greeting_afternoon, 20 to R.string.text_good_evening_47f6d5, 2 to R.string.text_good_evening_47f6d5)
        assertEquals(expected, expected.mapValues { greetingRes(it.key) })
    }

    private fun home(name: String, state: HomeUiState, prefs: UiPrefs = UiPrefs(), events: MutableList<String> = mutableListOf(), search: Boolean = false) =
        BrowseScene(name, 1208, 820, prefs) {
            androidx.compose.runtime.CompositionLocalProvider(com.aurora.music.desktop.ui.LocalPlayer provides com.aurora.music.ui.uxaudit.AuditPlayer()) {
            HomeScreen(
                contentPadding = PaddingValues(),
                state = state,
                username = "Maren",
                onOpenDrawer = { events += "drawer" },
                onOpenSettings = { events += "settings" },
                onOpenDetail = { kind, id -> events += "$kind:$id" },
                onPlayAlbum = { events += "play:$it" },
                onPlayAll = { songs, index -> events += "all:${songs.size}:$index" },
                onSelectFeed = { events += "feed:$it" },
                onAddSource = { events += "add" },
                onOpenNotifications = { events += "inbox" },
                onOpenSearch = if (search) ({ events += "search" }) else null,
            )
            }
        }

    @Test fun libraryHomeRendersAndRoutesClicks() {
        val events = mutableListOf<String>()
        home("home-dark", HomeUiState(loading = false, data = library), events = events).use { scene ->
            val image = scene.shot()
            assertTrue(image.distinctColors(6) > 40)
            scene.click(1164f, 52f)
            scene.click(30f, 40f)
            scene.click(120f, 150f)
            scene.click(356f, 263f)
            assertEquals(listOf("inbox", "album:a1", "play:a1"), events)
        }
    }

    @Test fun rendersFeedSectionsAndLightStyles() {
        val sections = listOf(
            HomeFeedSection("quick", "Quick picks", "Based on your listening", Sample.songs.map { HomeFeedItem.Track(it) }),
            HomeFeedSection("mixed", "Mixed for you", items = Sample.albums.take(3).map { HomeFeedItem.Record(it) } +
                Sample.playlists.take(2).map { HomeFeedItem.Collection(it) } + Sample.artists.take(2).map { HomeFeedItem.Performer(it) }),
        )
        val feeds = listOf(HomeFeedChoice("library", "Library"), HomeFeedChoice("discovery", "Discover"))
        val events = mutableListOf<String>()
        home("home-feed-light", HomeUiState(loading = false, data = HomeData(sections = sections, continuation = null), feeds = feeds),
            UiPrefs(themeMode = ThemeMode.LIGHT), events).use { scene ->
            assertTrue(scene.shot().distinctColors(6) > 40)
            scene.click(150f, 265f)
            assertEquals("all:8:0", events.last())
            scene.click(470f, 329f)
            assertEquals("all:8:5", events.last())
            scene.click(194f, 130f)
            assertEquals("feed:discovery", events.last())
        }
        home("home-glass", HomeUiState(loading = false, data = library), UiPrefs(themeStyle = ThemeStyle.GLASS)).use { it.shot() }
    }

    @Test fun holdingTheLibraryFeedFlipsTheLocalHomeAndATapStillSwitches() {
        val feeds = listOf(HomeFeedChoice("library", "All sources"), HomeFeedChoice("discovery", "Discover"))
        for (layout in listOf(PageLayout.CLASSIC, PageLayout.DRIFT)) {
            val events = mutableListOf<String>()
            home("home-hold-$layout", HomeUiState(loading = false, data = library, feeds = feeds, localHome = false), UiPrefs(pageLayout = layout), events).use { scene ->
                scene.shot()
                val (library, discover) = if (layout == PageLayout.CLASSIC) (90f to 130f) to (194f to 130f) else HOLD_DRIFT
                scene.hold(library.first, library.second)
                assertEquals("$layout", "feed:$LOCAL_HOME_FEED", events.lastOrNull())
                scene.click(discover.first, discover.second)
                assertEquals("$layout", "feed:discovery", events.lastOrNull())
            }
        }
        // without a local home to flip to, holding does nothing beyond a tap's own selection
        val events = mutableListOf<String>()
        home("home-hold-none", HomeUiState(loading = false, data = library, feeds = feeds), events = events).use { scene ->
            scene.hold(90f, 130f)
            assertTrue(events.none { it == "feed:$LOCAL_HOME_FEED" })
        }
    }

    @Test fun rendersLoadingAndEmptyStates() {
        home("home-loading", HomeUiState(loading = true)).use { assertTrue(it.shot().distinctColors(6) > 5) }
        home("home-empty", HomeUiState(loading = false)).use { assertTrue(it.shot().distinctColors(6) > 5) }
    }
}

private val HOLD_DRIFT = (72f to 165f) to (182f to 165f)

private val SEARCH_BARS = listOf(PageLayout.CLASSIC to (300f to 140f), PageLayout.SPOTLIGHT to (300f to 140f), PageLayout.CONSOLE to (300f to 122f), PageLayout.DRIFT to (300f to 213f), PageLayout.COVER to (300f to 115f))
