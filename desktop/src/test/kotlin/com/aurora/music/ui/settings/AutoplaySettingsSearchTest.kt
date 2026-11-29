package com.aurora.music.ui.settings

import com.aurora.music.R
import com.aurora.music.data.SettingsSearch
import com.aurora.music.localization.StringTable
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.screens.settings.SettingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AutoplaySettingsSearchTest {
    @Test fun autoplaySimilarTracksFindsThePlaybackSwitch() {
        val english = StringTable(Locale.ENGLISH)
        val rows = SettingsSearchIndex.rows.map { row ->
            SettingsSearch.Candidate(row, english.string(row.title), row.subtitle?.let(english::string).orEmpty())
        }
        val hit = SettingsSearch.rank("Autoplay similar tracks", rows).firstOrNull()
        assertEquals(R.string.autoplay_title, hit?.title)
        assertEquals(Routes.SETTINGS_PLAYBACK, hit?.route)
    }
}
