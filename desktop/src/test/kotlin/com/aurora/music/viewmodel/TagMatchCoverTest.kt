package com.aurora.music.viewmodel

import com.aurora.music.data.remote.MetadataMatch
import com.aurora.music.ui.auth.AccountEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test

class TagMatchCoverTest {
    // the editor said a new cover was staged, but a server is only ever sent the text
    @Test fun aMatchForAServerSongStagesNoCover() {
        AccountEnvironment().use { environment ->
            val model = TagEditViewModel(environment.container)
            model.applyMatch(MetadataMatch(title = "Archangel", artist = "Burial", album = "Untrue", year = "2007", trackNumber = "2", coverUrl = "https://covers.invalid/1.jpg", score = 100))
            assertEquals("Archangel", model.state.value.tags.title)
            assertEquals("2007", model.state.value.tags.year)
            assertEquals("", model.state.value.pickedCoverUrl)
        }
    }
}
