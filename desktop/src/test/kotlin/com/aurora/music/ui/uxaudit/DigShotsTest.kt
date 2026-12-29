package com.aurora.music.ui.uxaudit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.platform.desktopFileUri
import com.aurora.music.explore.DigEnd
import com.aurora.music.explore.DigList
import com.aurora.music.explore.DigState
import com.aurora.music.explore.DigTraits
import com.aurora.music.explore.ExploreState
import com.aurora.music.ui.components.FeedSection
import com.aurora.music.ui.explore.DigSample
import com.aurora.music.ui.explore.ExploreButton
import com.aurora.music.ui.explore.ExploreSample
import com.aurora.music.ui.explore.LocalDig
import com.aurora.music.ui.explore.LocalDigList
import com.aurora.music.ui.explore.LocalRelatedList
import com.aurora.music.ui.explore.RelatedPane
import com.aurora.music.ui.explore.RelatedSheet
import com.aurora.music.ui.explore.StillDig
import com.aurora.music.ui.explore.StillExplore
import com.aurora.music.ui.explore.StillRelated
import com.aurora.music.ui.explore.stillHost
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.screens.explore.DigScreen
import com.aurora.music.ui.screens.explore.ExploreScreen
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class DigShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    private val covers = AuditLibrary.albums.mapIndexed { i, album ->
        File.createTempFile("cover", ".jpg").apply { deleteOnExit(); writeBytes(AuditLibrary.cover(album.style, album.hue, i)) }.let { desktopFileUri(it.path) }
    }
    private val sample = DigSample(covers)

    private fun page(label: String, width: Int, height: Int, state: DigState, fontScale: Float = 1f, rtl: Boolean = false, online: Boolean = true,
                     setup: suspend DesktopContainer.() -> Unit = {}, block: (AuditScene) -> Unit = { it.shot("top", 2_500) }) {
        val model = StillDig(state, sample)
        AuditScene("dig-$label", width, height, signedIn = false, setup = setup) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale), LocalPageGutter provides if (width < 600) 16.dp else 32.dp,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val scope = rememberCoroutineScope()
                    DigScreen(model, remember { stillHost(scope) }, online, PaddingValues(), onBack = {})
                }
            }
        }.use(block)
    }

    private val light: suspend DesktopContainer.() -> Unit = { settingsStore.setThemeMode(ThemeMode.LIGHT) }

    @Test fun stages() = listOf("pick" to sample.pick, "dials" to sample.dials, "deck" to sample.deck, "later" to sample.later).forEach { (name, state) ->
        page("$name-wide", 1208, 900, state)
        page("$name-phone", 390, 800, state)
        page("$name-phone-light", 390, 800, state, setup = light)
    }

    @Test fun small() {
        page("deck-short", 1208, 620, sample.later)
        page("deck-narrowest", 320, 600, sample.later)
        page("dials-narrowest", 320, 1100, sample.dials)
    }

    @Test fun largeText() {
        page("dials-large", 390, 1700, sample.dials, 2f)
        page("deck-large", 390, 1300, sample.later, 2f)
        page("deck-large-wide", 1208, 900, sample.later, 1.5f)
    }

    @Test fun states() {
        val empty = sample.later.copy(card = null, ifLiked = null, ifDisliked = null)
        page("looking", 390, 800, empty.copy(answers = emptyList()))
        page("ended", 390, 800, empty.copy(end = DigEnd.NOTHING_LEFT))
        page("silent", 1208, 900, empty.copy(end = DigEnd.NO_ANSWER))
        page("offline", 390, 800, sample.pick, online = false)
        page("measuring", 390, 1000, sample.dials.copy(measuring = true, seedTraits = com.aurora.music.explore.DigTraits(100)))
        page("deaf", 1208, 900, sample.deck.copy(deaf = true))
        page("rtl", 390, 800, sample.later, rtl = true)
        page("pick-loading", 390, 800, DigState())
    }

    @Test fun themes() = listOf(ThemeStyle.RETRO, ThemeStyle.AERO, ThemeStyle.GLASS, ThemeStyle.PAPER).forEach { style ->
        listOf(ThemeMode.LIGHT, ThemeMode.DARK).forEach { mode ->
            page("theme-$style-$mode", 1208, 900, sample.later, setup = { settingsStore.setThemeStyle(style); settingsStore.setThemeMode(mode) })
        }
    }

    @Test fun swiping() = listOf("right" to 110f, "left" to -110f).forEach { (name, dx) ->
        page("swipe", 390, 800, sample.deck) { scene ->
            scene.settle(2_500)
            scene.drag(195f, 300f, dx, release = false)
            scene.shot(name)
        }
    }

    @Test fun fromAPlaylist() = listOf("reading" to false, "ready" to true).forEach { (name, ready) ->
        val state = sample.dials.copy(seed = null, seedTraits = if (ready) sample.traits else DigTraits(), list = DigList("playlist", "p1", "Late Night Drive", covers[3]), listSize = if (ready) 84 else 0, fromElsewhere = true, ready = ready)
        page("list-$name-phone", 390, 900, state)
        page("list-$name-wide", 1208, 900, state)
    }

    @Test fun related() = listOf(390 to 1f, 1208 to 1f, 390 to 2f).forEach { (width, font) ->
        AuditScene("related-$width-$font", width, 1100, signedIn = false) {
            CompositionLocalProvider(LocalDig provides {}, LocalDensity provides Density(LocalDensity.current.density, font)) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val scope = rememberCoroutineScope()
                    val host = remember { stillHost(scope).over({ it() }) { section, open -> Box(Modifier.padding(horizontal = 8.dp)) { FeedSection(section, 8.dp, open) { _, _ -> } } } }
                    RelatedPane(StillRelated(sample, covers), host, sample.seed)
                }
            }
        }.use { it.shot("top", 2_500) }
    }

    @Test fun relatedToAList() = listOf(390 to 1f, 1208 to 1f, 390 to 2f).forEach { (width, font) ->
        val list = DigList("playlist", "p1", "Late Night Drive", covers[3])
        AuditScene("related-list-$width-$font", width, 900, signedIn = false) {
            CompositionLocalProvider(LocalDigList provides {}, LocalRelatedList provides {}, LocalDensity provides Density(LocalDensity.current.density, font)) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val scope = rememberCoroutineScope()
                    val host = remember { stillHost(scope).over({ it() }) { section, open -> Box(Modifier.padding(horizontal = 24.dp)) { FeedSection(section, 24.dp, open) { _, _ -> } } } }
                    RelatedSheet(StillRelated(sample, covers), host, list, 16.dp) {}
                }
            }
        }.use { it.shot("sheet", 2_500) }
    }

    @Test fun choice() = listOf(1f, 2f).forEach { font ->
        AuditScene("explore-choice-$font", 390, 500, signedIn = false) {
            CompositionLocalProvider(LocalDigList provides {}, LocalRelatedList provides {}, LocalDensity provides Density(LocalDensity.current.density, font)) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    ExploreButton(DigList("mix", "m1", "Daily Mix 1"), Modifier.padding(24.dp)) { label, open -> Icon(Icons.Filled.Explore, label, Modifier.size(48.dp).clickable(onClick = open).padding(12.dp)) }
                }
            }
        }.use { it.settle(); it.click(48f, 48f); it.shot("open") }
    }

    @Test fun entry() = listOf(1208, 390).forEach { width ->
        val explore = ExploreSample(covers)
        AuditScene("dig-entry", width, 1100, signedIn = false) {
            CompositionLocalProvider(LocalPageGutter provides if (width < 600) 16.dp else 32.dp) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val scope = rememberCoroutineScope()
                    ExploreScreen(StillExplore(ExploreState(page = explore.page), explore), remember { stillHost(scope, dig = StillDig(sample.pick, sample)) }, true, PaddingValues())
                }
            }
        }.use { it.shot("page", 3_000) }
    }
}
