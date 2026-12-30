package com.aurora.music.ui.whatsnew

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class WhatsNewShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)
    @After fun reset() = AppStrings.setLocale("")

    private val out get() = File(System.getenv("AURORA_SHOTS"), "whats-new")

    private fun card(width: Int, height: Int, prefs: UiPrefs = UiPrefs(), fontScale: Float = 1f, rtl: Boolean = false, block: EdtScene.() -> Unit) =
        EdtScene(width * 2, height * 2) {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale), LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                AuroraTheme(prefs) { Tour() }
            }
        }.use(block)

    @Composable
    private fun Tour() = WhatsNewTour(WhatsNewCatalog.releases.take(1), 1, {}, true, {}, {}, {})

    private fun everyLook(size: String, width: Int, height: Int) {
        fun shot(name: String, prefs: UiPrefs = UiPrefs(), fontScale: Float = 1f, rtl: Boolean = false) = card(width, height, prefs, fontScale, rtl) {
            repeat(23) { frame(100) }
            frame(100).saveTo(out, "$size-$name")
        }
        shot("dark")
        shot("light", UiPrefs(themeMode = ThemeMode.LIGHT))
        shot("paper", UiPrefs(themeStyle = ThemeStyle.PAPER))
        shot("large-text", fontScale = 2f)
        AppStrings.setLocale("ar")
        shot("arabic", rtl = true)
    }

    @Test fun desktop() = everyLook("desktop", 1280, 800)

    @Test fun phone() = everyLook("phone", 390, 844)

    @Test fun filling() = card(390, 844) { repeat(26) { frame(80).saveTo(out, "filling-%02d".format(it)) } }
}
