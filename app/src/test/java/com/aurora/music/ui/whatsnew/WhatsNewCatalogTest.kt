package com.aurora.music.ui.whatsnew

import com.aurora.music.R
import com.aurora.music.data.WhatsNew
import com.aurora.music.navigation.Routes
import org.junit.Assert.assertEquals
import org.junit.Test

class WhatsNewCatalogTest {
    private fun tour(lastSeen: String?, current: String) = WhatsNew.unseen(WhatsNewCatalog.releases, lastSeen, current) { it.version }
    private fun page(current: String) = WhatsNew.released(WhatsNewCatalog.releases, current) { it.version }
    private fun List<WhatsNewRelease>.rating() = flatMap { it.features }.filter { it.title == R.string.whats_new_rating_title }

    @Test fun ratingStaysHiddenUntilItsReleaseIsInstalled() {
        assertEquals(emptyList<String>(), tour("4.2.0", "4.2.0").map { it.version })
        for (lastSeen in listOf(null, "4.0.0", "4.1.0", "4.2.0")) assertEquals(emptyList<WhatsNewFeature>(), tour(lastSeen, "4.2.0").rating())
        assertEquals("4.2.0", page("4.2.0").first().version)
        assertEquals(emptyList<WhatsNewFeature>(), page("4.2.0").rating())
    }

    @Test fun ratingShowsAfterTheUpdate() {
        for (lastSeen in listOf(null, "4.1.0", "4.2.0")) assertEquals(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ, tour(lastSeen, "4.3.0").rating().single().route)
        assertEquals("4.3.0", page("4.3.0").first().version)
    }
}
