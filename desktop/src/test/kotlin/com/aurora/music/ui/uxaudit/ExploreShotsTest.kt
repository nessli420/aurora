package com.aurora.music.ui.uxaudit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.explore.Explore
import com.aurora.music.explore.ExploreBasis
import com.aurora.music.explore.ExploreModel
import com.aurora.music.explore.ExplorePage
import com.aurora.music.explore.ExplorePart
import com.aurora.music.explore.ExploreState
import com.aurora.music.explore.Reach
import com.aurora.music.explore.SourceShelves
import com.aurora.music.ui.components.LocalStartRadio
import com.aurora.music.ui.explore.ExploreSample
import com.aurora.music.ui.explore.StillExplore
import com.aurora.music.ui.explore.stillHost
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.screens.explore.ExploreScreen
import com.aurora.music.ui.screens.explore.ExploreShelvesScreen
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ExploreShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    private val covers = AuditLibrary.albums.mapIndexed { i, album ->
        File.createTempFile("cover", ".jpg").apply { deleteOnExit(); writeBytes(AuditLibrary.cover(album.style, album.hue, i)) }.let { desktopFileUri(it.path) }
    }
    private val faces = AuditLibrary.portraits.listFiles().orEmpty().map { desktopFileUri(it.path) }.sorted()
    private val sample = ExploreSample(covers, faces)
    private val full = ExploreState(page = sample.page)

    private fun page(label: String, width: Int, height: Int, state: ExploreState = full, online: Boolean = true, fontScale: Float = 1f, shelves: Boolean = true,
                     setup: suspend DesktopContainer.() -> Unit = {}, block: (AuditScene) -> Unit = { it.shot("top", 2_500) }) {
        val model = StillExplore(state, sample, shelves)
        AuditScene("explore-$label", width, height, signedIn = false, setup = setup) { Framed(width, fontScale) { Page(model, online) } }.use(block)
    }

    @Composable
    private fun Framed(width: Int, fontScale: Float, content: @Composable () -> Unit) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalPageGutter provides if (width < 600) 16.dp else 32.dp, LocalStartRadio provides {}) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
        }
    }

    @Composable
    private fun Page(model: ExploreModel, online: Boolean) {
        val scope = rememberCoroutineScope()
        ExploreScreen(model, remember { stillHost(scope) }, online, PaddingValues())
    }

    @Test fun wide() = page("wide", 1208, 900) { scene ->
        scene.shot("top", 3_000)
        listOf("listens", "trails", "started", "shelves", "genres", "browse", "end").forEach { scene.scroll(300f, 500f, 9f); scene.shot(it) }
    }

    @Test fun wideWhole() = page("whole", 1208, 3600) { it.shot("page", 4_000) }

    @Test fun narrow() = page("narrow", 390, 3600) { it.shot("page", 4_000) }

    @Test fun narrowest() = page("narrowest", 320, 1700)

    @Test fun themes() = listOf(ThemeStyle.AURORA, ThemeStyle.RETRO, ThemeStyle.AERO, ThemeStyle.GLASS, ThemeStyle.PAPER).forEach { style ->
        listOf(ThemeMode.LIGHT, ThemeMode.DARK).forEach { mode ->
            page("theme-$style-$mode", 1208, 1500, setup = { settingsStore.setThemeStyle(style); settingsStore.setThemeMode(mode) })
        }
    }

    @Test fun narrowLight() = page("narrow-light", 390, 1700, setup = { settingsStore.setThemeMode(ThemeMode.LIGHT) })

    @Test fun reaches() {
        page("near", 1208, 900, full.copy(reach = Reach.NEAR))
        page("far", 1208, 900, full.copy(reach = Reach.FAR))
        page("far-narrow", 390, 1200, full.copy(reach = Reach.FAR))
    }

    @Test fun largeText() {
        page("large", 390, 3200, fontScale = 2f)
        page("large", 1208, 1800, fontScale = 1.5f)
    }

    @Test fun states() {
        val none = ExplorePage(account = "me", day = 1, sources = sample.sources)
        page("building", 1208, 900, ExploreState(building = true))
        page("building-map", 1208, 1100, ExploreState(page = none.copy(plays = 2_318, map = sample.map.filter { it.ring == 0 }, pending = ExplorePart.entries.toSet()), building = true))
        page("failed", 1208, 700, ExploreState(failed = true))
        page("offline", 1208, 700, ExploreState(), online = false)
        page("new", 1208, 1300, ExploreState(page = none.copy(basis = ExploreBasis.NOTHING)))
        page("silent", 1208, 900, ExploreState(page = sample.page.copy(sources = sample.sources.map { if (it.key == "spotify") it.copy(answered = false) else if (it.key == "device") it.copy(on = false) else it })))
        page("gone", 1208, 1500, full.copy(dismissed = setOf(Explore.artistMark(sample.map[6]))))
        page("browse-failed", 1208, 900, ExploreState(page = none.copy(basis = ExploreBasis.NOTHING)), shelves = false)
        page("browse-loading", 1208, 900, ExploreState(page = none.copy(basis = ExploreBasis.NOTHING), shelves = mapOf("youtube" to SourceShelves(loading = true))))
    }

    @Test fun genre() {
        val model = StillExplore(full, sample)
        for (width in listOf(1208, 390)) AuditScene("explore-genre", width, 1300, signedIn = false) {
            Framed(width, 1f) { val scope = rememberCoroutineScope(); ExploreShelvesScreen(model, remember { stillHost(scope) }, "Dream pop", "", PaddingValues(), onBack = {}) }
        }.use { it.shot("page", 3_000) }
    }
}
