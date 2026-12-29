package com.aurora.music.ui.whatsnew

import com.aurora.music.R
import com.aurora.music.data.WhatsNew
import com.aurora.music.desktop.platform.BuildInfo
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.shell.ShellScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewCatalogTest {
    private fun tour(lastSeen: String?, current: String) = WhatsNew.unseen(WhatsNewCatalog.releases, lastSeen, current) { it.version }
    private fun page(current: String) = WhatsNew.released(WhatsNewCatalog.releases, current) { it.version }
    private fun List<WhatsNewRelease>.rating() = flatMap { it.features }.filter { it.title == R.string.whats_new_rating_title }
    private val installed = page(BuildInfo.VERSION_NAME)
    private val coming = WhatsNewCatalog.releases - installed.toSet()

    @Test fun ratingStaysHiddenUntilItsReleaseIsInstalled() {
        assertEquals(emptyList<String>(), tour("4.2.0", "4.2.0").map { it.version })
        for (lastSeen in listOf(null, "4.0.0", "4.1.0", "4.2.0")) assertEquals(emptyList<WhatsNewFeature>(), tour(lastSeen, "4.2.0").rating())
        assertEquals("4.2.0", page("4.2.0").first().version)
        assertEquals(emptyList<WhatsNewFeature>(), page("4.2.0").rating())
    }

    @Test fun ratingShowsAfterTheUpdate() {
        assertEquals(listOf("4.3.0"), tour("4.2.0", "4.3.0").map { it.version })
        assertEquals(listOf("4.2.0", "4.3.0"), tour("4.1.0", "4.3.0").map { it.version })
        assertEquals(Routes.SETTINGS_INTEGRATIONS, tour("4.2.0", "4.3.0").rating().single().route)
        assertEquals("4.3.0", page("4.3.0").first().version)
    }

    @Test fun theTourAndTheSettingsPageStopAtTheInstalledVersion() {
        // as if the version before this one ran last
        ShellScene("whats-new", seed = { applySession(authenticator.local()); settingsStore.setWhatsNewSeen(installed[1].version) }).use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.settle(3_000)
            assertTrue(scene.shows(WhatsNew.shortVersion(installed.first().version)))
            coming.forEach { assertFalse(scene.shows(WhatsNew.shortVersion(it.version))) }
            scene.click(appString(R.string.whats_new_skip))

            scene.navigate(Routes.SETTINGS_WHATS_NEW)
            val shown = scene.labels().map { it.first }
            fun row(release: WhatsNewRelease) = appString(R.string.text_version_d2f210, WhatsNew.shortVersion(release.version))
            assertTrue(row(installed.first()) in shown)
            coming.forEach { release ->
                assertFalse(row(release) in shown)
                release.features.forEach { feature -> assertFalse(shown.any { appString(feature.title) in it }) }
            }
        }
    }

    @Test fun tryItOpensIntegrations() {
        ShellScene("whats-new-rating", seed = { applySession(authenticator.local()) }).use { scene ->
            scene.awaitRoute(Routes.HOME)
            WhatsNewLauncher.open("4.3.0")
            scene.settle(3_000)
            scene.click(appString(R.string.whats_new_start))
            scene.settle(1_000)
            assertTrue(scene.shows(appString(R.string.whats_new_rating_body)))
            scene.click(appString(R.string.whats_new_try))
            scene.awaitRoute(Routes.SETTINGS_INTEGRATIONS)
            assertTrue(scene.shows(appString(R.string.whats_new_resume)))
        }
    }
}
