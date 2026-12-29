package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.ratingSubject
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.components.AmbientBackground
import com.aurora.music.ui.components.LocalStartRadio
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.viewmodel.DetailUiState
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

// the menus and the album page with their stars, in every layout
class RateShotsTest {
    private val layouts = listOf("classic" to PageLayout.CLASSIC, "spotlight" to PageLayout.SPOTLIGHT, "console" to PageLayout.CONSOLE, "drift" to PageLayout.DRIFT, "cover" to PageLayout.COVER)
    private val album = Samples.albums[0].ratingSubject()

    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    @After fun restore() = AppStrings.setLocale("")

    @Test fun pages() = layouts.forEach { (name, layout) ->
        shot("page-$name", UiPrefs(detailStyle = layout, songListStyle = layout))
        shot("page-$name-light", UiPrefs(ThemeMode.LIGHT, detailStyle = layout, songListStyle = layout))
        shot("page-$name-paper", UiPrefs(themeStyle = ThemeStyle.PAPER, detailStyle = layout, songListStyle = layout))
        shot("page-$name-narrow", UiPrefs(detailStyle = layout, songListStyle = layout), width = 430)
        shot("page-$name-large", UiPrefs(detailStyle = layout, songListStyle = layout), text = 2f)
        shot("page-$name-arabic", UiPrefs(detailStyle = layout, songListStyle = layout), arabic = true)
    }

    @Test fun menus() {
        shot("menu", menu = 0.7f)
        shot("menu-light", UiPrefs(ThemeMode.LIGHT), menu = 0.7f)
        shot("menu-paper", UiPrefs(themeStyle = ThemeStyle.PAPER), menu = 0.7f)
        shot("menu-glass", UiPrefs(themeStyle = ThemeStyle.GLASS), menu = 0.7f)
        shot("menu-large", text = 2f, menu = 0.7f)
        shot("menu-arabic", arabic = true, menu = 0.7f)
        shot("menu-hover", menu = 0.7f, star = 5)
        shot("menu-looking", menu = 0.7f, ratings = MenuRatings { awaitCancellation() })
        shot("menu-missing", menu = 0.7f, ratings = MenuRatings())
        layouts.drop(1).forEach { (name, layout) -> shot("menu-$name", UiPrefs(detailStyle = layout, songListStyle = layout), menu = 0.7f) }
        shot("album-menu", menu = 0f)
    }

    // [menu] is how far down the page the menu opens, 0 for the album's own
    private fun shot(name: String, prefs: UiPrefs = UiPrefs(), width: Int = 1180, text: Float = 1f, arabic: Boolean = false, menu: Float? = null, star: Int = 0,
                     ratings: MenuRatings = MenuRatings(album to 4, *Samples.albumDetail.tracks.map { it.ratingSubject() to 3 }.toTypedArray())) = AccountEnvironment { desktopSettings.setLanguageTag(if (arabic) "ar" else "en") }.use { environment ->
        AppStrings.setLocale(if (arabic) "ar" else "en")
        EdtScene(width, 900) {
            environment.Content(prefs) {
                CompositionLocalProvider(LocalDensity provides Density(1f, text), LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalSongRatings provides ratings, LocalRate provides {}, LocalStartRadio provides {}) {
                    WithMenus {
                        AmbientBackground()
                        PartLook(AppPart.DETAIL) { DetailScreen(
                            contentPadding = PaddingValues(), state = DetailUiState(loading = false, data = Samples.albumDetail), likedIds = setOf("s1"), currentSongId = "s2", isPlaying = true,
                            onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, itemKind = "album",
                            isItemLiked = false, onToggleItemLike = {}, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                            collectionKey = "album:a0",
                        ) }
                    }
                }
            }
        }.use { scene ->
            fun settle(millis: Long = 900) { val end = System.currentTimeMillis() + millis; while (System.currentTimeMillis() < end) { scene.frame(32).close(); Thread.sleep(15) } }
            fun at(label: Int) = scene.labels().filter { it.first == appString(label) }.map { it.second }
            settle()
            if (menu != null) {
                val more = at(R.string.text_more_4bab2d).sortedBy { it.y }
                val open = more[(menu * (more.size - 1)).toInt()]
                scene.click(open.x, open.y)
                settle()
            }
            if (star > 0) at(R.string.rate_menu_rate).last().let { row ->
                // the stars light up once the pointer moves over the row
                scene.input { for (x in listOf(0, 13 + star * 26)) sendPointerEvent(PointerEventType.Move, Offset(row.x + x, row.y)) }
            }
            settle(300)
            scene.frame(32).saveTo(File(System.getenv("AURORA_SHOTS"), "rating"), name)
        }
    }
}
