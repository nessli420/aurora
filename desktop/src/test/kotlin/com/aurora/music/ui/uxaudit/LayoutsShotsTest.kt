package com.aurora.music.ui.uxaudit

import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.model.LibraryFilter
import com.aurora.music.navigation.Routes
import com.aurora.music.viewmodel.LibraryViewModel
import com.aurora.music.viewmodel.SearchViewModel
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

// every page of the app in every layout, with one layout chosen for all of it
class LayoutsShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    @Test fun classic() = tour("classic", PageLayout.CLASSIC)

    @Test fun spotlight() = tour("spotlight", PageLayout.SPOTLIGHT)

    @Test fun console() = tour("console", PageLayout.CONSOLE)

    @Test fun drift() = tour("drift", PageLayout.DRIFT)

    @Test fun cover() = tour("cover", PageLayout.COVER)

    @Test fun light() = LOOKS.forEach { (name, layout) -> short("$name-light", layout) { settingsStore.setThemeMode(ThemeMode.LIGHT) } }

    @Test fun paper() = LOOKS.forEach { (name, layout) -> short("$name-paper", layout) { settingsStore.setThemeStyle(ThemeStyle.PAPER) } }

    @Test fun glass() = LOOKS.forEach { (name, layout) -> short("$name-glass", layout) { settingsStore.setThemeStyle(ThemeStyle.GLASS) } }

    // the narrowest window and a wide one
    @Test fun sizes() = LOOKS.forEach { (name, layout) ->
        short(name, layout, 960, 640)
        short(name, layout, 1920, 1080)
    }

    private fun scene(name: String, layout: Int, w: Int, h: Int, theme: suspend DesktopContainer.() -> Unit) =
        AuditScene("layout-$name", w, h, setup = { settingsStore.setPageLayout(layout); theme() }).also { it.awaitRoute(Routes.HOME) }

    private fun AuditScene.page(name: String, route: String, pattern: String = route) {
        navigate(route, pattern)
        shot(name, 1_800)
    }

    private fun AuditScene.details() {
        val library = container.folderLibrary
        page("album", Routes.detail("album", library.albums.first { it.title == "Nocturne" }.id), Routes.DETAIL)
        page("artist", Routes.detail("artist", library.artists.first().id), Routes.DETAIL)
    }

    private fun short(name: String, layout: Int, w: Int = 1440, h: Int = 900, theme: suspend DesktopContainer.() -> Unit = {}) = scene(name, layout, w, h, theme).use { scene ->
        scene.shot("home", 3_500)
        scene.page("library", Routes.LIBRARY)
        scene.details()
        scene.page("settings", Routes.SETTINGS)
        scene.page("settings-playback", Routes.SETTINGS_PLAYBACK)
        scene.nowPlaying()
    }

    private fun tour(name: String, layout: Int) = scene(name, layout, 1440, 900) {}.use { scene ->
        scene.shot("home", 4_500)
        scene.scroll(860f, 450f, 12f)
        scene.shot("home-lower")
        scene.page("library", Routes.LIBRARY)
        val library = scene.rootViewModel(LibraryViewModel::class)
        for (tab in listOf(LibraryFilter.ALBUMS, LibraryFilter.SONGS)) {
            library.setFilter(tab)
            scene.shot("library-${tab.name.lowercase()}")
        }
        library.setFilter(LibraryFilter.PLAYLISTS)
        scene.shot("library-playlists")
        scene.page("search", Routes.SEARCH)
        scene.rootViewModel(SearchViewModel::class).onQuery("night")
        scene.shot("search-results", 3_000)
        scene.details()
        scene.scroll(860f, 600f, 10f)
        scene.shot("artist-lower")
        val playlist = library.state.value.playlists.first()
        scene.page("playlist", Routes.detail("playlist", playlist.id), Routes.DETAIL)
        scene.hover(900f, 640f)
        scene.shot("playlist-hover")
        scene.page("liked", Routes.detail("liked", "liked"), Routes.DETAIL)
        PAGES.forEach { (label, route, pattern) -> scene.page(label, route, pattern) }
        scene.nowPlaying()
    }

    private fun AuditScene.nowPlaying() {
        player.setExpanded(true)
        shot("player", 3_000)
        press(Shortcut.QUEUE)
        shot("player-queue", 1_800)
    }

    private companion object {
        val LOOKS = listOf("spotlight" to PageLayout.SPOTLIGHT, "console" to PageLayout.CONSOLE, "drift" to PageLayout.DRIFT, "cover" to PageLayout.COVER)
        val PAGES = listOf(
            Triple("settings", Routes.SETTINGS, Routes.SETTINGS), Triple("settings-playback", Routes.SETTINGS_PLAYBACK, Routes.SETTINGS_PLAYBACK),
            Triple("settings-layouts", Routes.SETTINGS_APPEARANCE_LAYOUTS, Routes.SETTINGS_APPEARANCE_LAYOUTS), Triple("settings-themes", Routes.SETTINGS_APPEARANCE_THEMES, Routes.SETTINGS_APPEARANCE_THEMES),
            Triple("settings-eq", Routes.SETTINGS_EQ, Routes.SETTINGS_EQ), Triple("settings-storage", Routes.SETTINGS_STORAGE, Routes.SETTINGS_STORAGE),
            Triple("settings-accounts", Routes.SETTINGS_ACCOUNTS, Routes.SETTINGS_ACCOUNTS), Triple("settings-about", Routes.SETTINGS_ABOUT, Routes.SETTINGS_ABOUT),
            Triple("explore", Routes.EXPLORE, Routes.EXPLORE), Triple("dig", Routes.DIG, Routes.DIG), Triple("history", Routes.HISTORY, Routes.HISTORY), Triple("stats", Routes.STATS, Routes.STATS),
            Triple("radio", Routes.RADIO, Routes.RADIO), Triple("podcasts", Routes.PODCASTS, Routes.PODCASTS), Triple("folders", Routes.folders(), Routes.FOLDERS),
            Triple("duplicates", Routes.DUPLICATES, Routes.DUPLICATES), Triple("profile", Routes.PROFILE, Routes.PROFILE), Triple("notifications", Routes.NOTIFICATIONS, Routes.NOTIFICATIONS),
            Triple("signal-path", Routes.SIGNAL_PATH, Routes.SIGNAL_PATH), Triple("smart-edit", Routes.smartEdit(), Routes.SMART_EDIT),
        )
    }
}
