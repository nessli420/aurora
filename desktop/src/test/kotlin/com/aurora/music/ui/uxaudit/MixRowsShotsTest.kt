package com.aurora.music.ui.uxaudit

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.aurora.music.data.HomeData
import com.aurora.music.data.PageLayout
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.foryou.DayPart
import com.aurora.music.foryou.GeneratedMix
import com.aurora.music.foryou.MixKind
import com.aurora.music.ui.components.AmbientBackground
import com.aurora.music.ui.home.Sample
import com.aurora.music.ui.screens.home.HomeScreen
import com.aurora.music.viewmodel.HomeUiState
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class MixRowsShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    private fun mix(slot: String, kind: MixKind, name: String = "", artists: List<String> = listOf("Slowdive", "Ride", "Lush")) =
        GeneratedMix(slot, kind, 1, slot.substringAfterLast('-').toIntOrNull() ?: 0, artists = artists, songs = Sample.songs, name = name)

    private val mixes = listOf(
        mix("time-evening", MixKind.TIME).copy(part = DayPart.EVENING), mix("repeat", MixKind.REPEAT), mix("daily-1", MixKind.DAILY), mix("daily-2", MixKind.DAILY),
        mix("recommended", MixKind.RECOMMENDED), mix("rewind", MixKind.REWIND), mix("discover", MixKind.DISCOVER),
        mix("genre-shoegaze", MixKind.GENRE, "Shoegaze"), mix("genre-cloud-rap", MixKind.GENRE, "Cloud Rap"), mix("genre-pop", MixKind.GENRE, "Pop"),
        mix("artist-1", MixKind.STATION), mix("artist-2", MixKind.STATION, artists = listOf("EKKSTACY", "Current Joys")),
        mix("song-1", MixKind.SONG, "Alison"), mix("song-2", MixKind.SONG, "Vapour Trail"),
    )

    // made for you, genre mixes, artist stations and song stations each in a row of their own, in every page layout
    @Test fun everyLayoutShowsTheFourRows() {
        listOf(PageLayout.CLASSIC to "classic", PageLayout.SPOTLIGHT to "spotlight", PageLayout.CONSOLE to "console", PageLayout.DRIFT to "drift", PageLayout.COVER to "cover").forEach { (layout, label) ->
            AuditScene("$label-mix-rows", 1440, 1700, setup = { settingsStore.setPageLayout(layout) }) {
                CompositionLocalProvider(LocalPlayer provides AuditPlayer()) {
                    Box(Modifier.fillMaxSize()) {
                        AmbientBackground()
                        HomeScreen(
                            contentPadding = PaddingValues(),
                            state = HomeUiState(loading = false, data = HomeData(recentlyPlayed = Sample.albums.take(4), mostPlayed = Sample.albums.take(4))),
                            username = "Maren", onOpenDrawer = {}, onOpenSettings = {}, onOpenDetail = { _, _ -> }, onPlayAlbum = {}, onPlayAll = { _, _ -> },
                            mixes = mixes,
                        )
                    }
                }
            }.use { it.shot("home", 2_500) }
        }
    }
}
