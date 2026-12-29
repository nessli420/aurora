package com.aurora.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.home.driftTitleStyle
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TypeTest {
    @After fun reset() = AppStrings.setLocale("")

    private fun titles() = listOf(R.string.text_account_85dfa3, R.string.text_connect_b65463, R.string.musicbrainz_connection, R.string.musicbrainz_ratings, R.string.musicbrainz_get_key,
        R.string.text_library_b8100f, R.string.text_integrations_a7881c, R.string.text_create_playlist_62c988, R.string.musicbrainz_send, R.string.musicbrainz_disconnect).map { appString(it) }

    private fun Typography.headings() = mapOf("displayLarge" to displayLarge, "displayMedium" to displayMedium, "displaySmall" to displaySmall, "headlineLarge" to headlineLarge,
        "headlineMedium" to headlineMedium, "headlineSmall" to headlineSmall, "titleLarge" to titleLarge, "titleMedium" to titleMedium)

    private fun TextMeasurer.lines(text: String, style: TextStyle) = measure(text, style, constraints = Constraints(maxWidth = 4_000)).lineCount

    // [page] is composed once in english, as the language can change while the app is open
    private fun inEveryLook(page: @Composable (name: String, measurer: TextMeasurer) -> Unit) {
        for (theme in listOf(ThemeStyle.AURORA, ThemeStyle.PAPER)) for (look in listOf(PageLayout.CLASSIC, PageLayout.SPOTLIGHT, PageLayout.CONSOLE, PageLayout.DRIFT, PageLayout.COVER)) {
            AppStrings.setLocale("en")
            EdtScene(10, 10) {
                AuroraTheme(UiPrefs(settingsStyle = look, themeStyle = theme)) {
                    key(AppStrings.languageTag.collectAsState().value) { page("theme $theme layout $look", rememberTextMeasurer(cacheSize = 0)) }
                }
            }.use { scene ->
                scene.frame(16)
                for (tag in listOf("ar", "ur", "hi")) { edt { AppStrings.setLocale(tag) }; repeat(2) { scene.frame(16) } }
            }
        }
    }

    // their words can end in something without a width, which tight letters made narrower than nothing
    @Test fun aTitleInArabicUrduOrHindiStaysOnItsLine() {
        val broken = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        inEveryLook { name, measurer ->
            @Composable fun check(where: String, styles: Map<String, TextStyle>) = titles().forEach { title ->
                seen += "$where ${AppStrings.language}"
                for ((style, value) in styles) if (measurer.lines(title, value) > 1) broken += "$name $where $style ${AppStrings.language} $title"
            }
            check("page", MaterialTheme.typography.headings())
            PartLook(AppPart.SETTINGS) { check("settings", MaterialTheme.typography.headings()) }
            for (title in titles()) if (measurer.lines(title, driftTitleStyle(title, 1_000, 1_000.dp)) > 1) broken += "$name drift title ${AppStrings.language} $title"
        }
        assertEquals(emptyList<String>(), broken)
        assertEquals(listOf("en", "ar", "ur", "hi").flatMap { listOf("page $it", "settings $it") }.toSet(), seen)
    }

    @Test fun otherLanguagesKeepTheirTightTitles() {
        AppStrings.setLocale("en")
        EdtScene(10, 10) {
            AuroraTheme(UiPrefs(settingsStyle = PageLayout.DRIFT)) {
                assertTrue(MaterialTheme.typography.displayLarge.letterSpacing.value < 0)
                PartLook(AppPart.SETTINGS) { assertTrue(MaterialTheme.typography.headlineMedium.letterSpacing.value < 0) }
            }
        }.use { it.frame(16) }
    }
}
