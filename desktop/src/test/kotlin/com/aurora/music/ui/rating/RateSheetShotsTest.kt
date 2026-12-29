package com.aurora.music.ui.rating

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.WindowLayout
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.theme.paperSquare
import java.io.File
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

private class Shot(val name: String, val ratings: () -> StillRatings, val request: RateRequest = RatingSample.both)

@OptIn(ExperimentalTestApi::class)
class RateSheetShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)
    @After fun english() = AppStrings.setLocale("")

    private val sample = RatingSample
    private val matched = mapOf(sample.song to RatingMatch.Found(sample.songTarget), sample.album to RatingMatch.Found(sample.albumTarget))
    private val rated = mapOf("s1" to RatingState(4, 1, community = sample.community.copy(votes = 17)), "a1" to RatingState(5, community = sample.community))
    private val alone = RateRequest(sample.edit, null)

    private fun of(accounts: RatingAccounts = sample.stars, states: Map<String, RatingState> = rated) = { StillRatings(accounts, matched, states, known = true) }

    private val shots = listOf(
        Shot("1-looking", { StillRatings(sample.everything) }),
        Shot("2-found", of(states = mapOf("s1" to RatingState(community = sample.community)))),
        Shot("3-rated", of(sample.everything)),
        Shot("4-waiting", of(states = mapOf("s1" to RatingState(4, starsWaiting = true)))),
        Shot("5-unclear", { StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions))) }),
        Shot("6-missing", { StillRatings(found = mapOf(sample.edit to RatingMatch.Missing)) }, alone),
        Shot("7-unreachable", { StillRatings(found = mapOf(sample.song to RatingMatch.Unreachable)) }),
        Shot("8-feelings", of(sample.feelings), RateRequest(sample.song, null)),
        Shot("9-refused", of(sample.everything.copy(musicBrainzRefused = true, listenBrainzRefused = true))),
        Shot("10-album", of(), RateRequest(null, sample.album)),
    )

    @Composable
    private fun Phone(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).background(Color.Black.copy(alpha = 0.55f)), Alignment.BottomCenter) {
        Surface(Modifier.fillMaxWidth(), paperSquare(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)), MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.padding(vertical = 16.dp).size(32.dp, 4.dp).alpha(0.6f).background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(2.dp)))
                content()
            }
        }
    }

    private fun shoot(to: String, shot: Shot, prefs: UiPrefs = UiPrefs(themeMode = ThemeMode.DARK), phone: Boolean = true, font: Float = 1f, rtl: Boolean = false, then: SkikoComposeUiTest.() -> Unit = {}) {
        val (width, height) = if (phone) 412 to 915 else 900 to 760
        val scale = 1.5f
        runSkikoComposeUiTest(size = Size(width * scale, height * scale), density = Density(scale)) {
            val ratings = shot.ratings()
            setContent {
                CompositionLocalProvider(LocalWindowLayout provides WindowLayout(width, height), LocalDensity provides Density(scale, font), LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    AuroraTheme(prefs) {
                        if (phone) PartLook(AppPart.OTHER) { Phone { Column(Modifier.heightIn(max = (height * .86f).dp).padding(horizontal = 20.dp)) { RateSheet(ratings, ratings.accounts.value, shot.request) {} } } }
                        else RateHost(ratings, {}) {
                            val rate = LocalRate.current
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
                            LaunchedEffect(Unit) { rate?.invoke(shot.request) }
                        }
                    }
                }
            }
            waitForIdle()
            then()
            waitForIdle()
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
            Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(File(System.getenv("AURORA_SHOTS"), to), shot.name)
        }
    }

    private val dark = UiPrefs(themeMode = ThemeMode.DARK)
    private val light = UiPrefs(themeMode = ThemeMode.LIGHT)
    private val layouts = mapOf("spotlight" to PageLayout.SPOTLIGHT, "console" to PageLayout.CONSOLE, "drift" to PageLayout.DRIFT, "cover" to PageLayout.COVER)

    @Test fun phone() = shots.forEach { shoot("phone-dark", it); shoot("phone-light", it, light) }
    @Test fun desktop() = shots.forEach { shoot("desktop-light", it, light, phone = false); shoot("desktop-dark", it, phone = false) }
    @Test fun paper() = shots.forEach { shoot("paper", it, UiPrefs(themeStyle = ThemeStyle.PAPER)) }
    @Test fun themes() = mapOf("glass" to ThemeStyle.GLASS, "retro" to ThemeStyle.RETRO, "aero" to ThemeStyle.AERO).forEach { (name, theme) ->
        for (shot in shots.filter { it.name in setOf("3-rated", "5-unclear") }) { shoot("$name-dark", shot, dark.copy(themeStyle = theme)); shoot("$name-light", shot, light.copy(themeStyle = theme)) }
    }
    @Test fun layouts() = layouts.forEach { (name, look) -> shots.forEach { shoot(name, it, dark.copy(otherStyle = look)) } }
    @Test fun layoutsLight() = layouts.forEach { (name, look) -> shots.filter { it.name in setOf("3-rated", "5-unclear") }.forEach { shoot("$name-light", it, light.copy(otherStyle = look)); shoot("$name-desktop", it, dark.copy(otherStyle = look), phone = false) } }
    @Test fun large() = shots.forEach { shoot("large", it, font = 2f) }

    @Test fun arabic() {
        AppStrings.setLocale("ar")
        val song = RatingSubject(RatingKind.SONG, "شمس الشتاء", "نور حداد", "ليالي", 193)
        val found = RatingTarget(RatingKind.SONG, "s1", song.title, song.artist, song.album, 2014, 193)
        val both = RateRequest(song, RatingSubject(RatingKind.ALBUM, song.album, song.artist))
        val versions = listOf(found, found.copy(mbid = "s2", album = "حفلة بيروت", year = 2016, lengthSec = 242, note = "live"))
        shoot("arabic", Shot("3-rated", { StillRatings(sample.everything, mapOf(song to RatingMatch.Found(found)), rated) }, both), rtl = true)
        shoot("arabic", Shot("5-unclear", { StillRatings(found = mapOf(song to RatingMatch.Unclear(versions))) }, both), rtl = true)
    }

    @Test fun small() = runSkikoComposeUiTest(size = Size(440f, 160f), density = Density(2f)) {
        setContent {
            AuroraTheme(dark) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(12.dp)) {
                    SmallStars(4)
                    RatingStars(3, {}, cell = DpSize(26.dp, 32.dp), star = 20.dp)
                }
            }
        }
        waitForIdle()
        Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(File(System.getenv("AURORA_SHOTS"), "small"), "stars")
    }

    @Test fun picker() {
        val change = Shot("11-change", { StillRatings(found = matched, results = sample.versions) })
        val search = Shot("12-search", { StillRatings(found = mapOf(sample.edit to RatingMatch.Missing)) }, alone)
        val open = { name: String -> { test: SkikoComposeUiTest -> with(test) { onNodeWithText(name).performClick(); waitForIdle() } } }
        shoot("phone-dark", change) { open("Found on MusicBrainz as")(this) }
        shoot("desktop-light", change, light, phone = false) { open("Found on MusicBrainz as")(this) }
        for ((to, prefs) in mapOf("phone-dark" to dark, "phone-light" to light, "paper" to UiPrefs(themeStyle = ThemeStyle.PAPER)) + layouts.mapValues { dark.copy(otherStyle = it.value) }) shoot(to, search, prefs) { open("Search By Name")(this) }
        shoot("large", search, font = 2f) { open("Search By Name")(this) }
        shoot("desktop-dark", search, phone = false) { open("Search By Name")(this) }
        shoot("phone-dark", Shot("13-nothing", { StillRatings(found = mapOf(sample.edit to RatingMatch.Missing), results = emptyList()) }, alone)) { open("Search By Name")(this) }
    }
}
