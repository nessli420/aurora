package com.aurora.music.ui.rating

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.LocalBackGestureDispatcher
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurora.music.data.ListenBrainzAccount
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingAccounts
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingState
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.SongRatings
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.remote.ListenBrainzClient
import com.aurora.music.data.remote.MusicBrainzRatings
import com.aurora.music.desktop.ui.BackDispatcher
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.WindowLayout
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.ui.theme.PartLook
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class RateSheetTest {
    @get:Rule val temp = TemporaryFolder()
    private val sample = RatingSample
    private val matched = mapOf(sample.song to RatingMatch.Found(sample.songTarget), sample.album to RatingMatch.Found(sample.albumTarget))
    private val connected = mutableListOf<RatingService>()
    private val dispatcher = BackDispatcher()
    private val shown = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED } }

    private fun sheet(ratings: SongRatings, request: RateRequest = sample.both, direction: LayoutDirection = LayoutDirection.Ltr, height: Int = 1000, block: SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(900f, height.toFloat())) {
        setContent {
            CompositionLocalProvider(LocalWindowLayout provides WindowLayout(900, height), LocalLayoutDirection provides direction,
                LocalLifecycleOwner provides shown, LocalBackGestureDispatcher provides dispatcher) {
                AuroraTheme(UiPrefs()) {
                    RateHost(ratings, { connected += it }) {
                        val rate = LocalRate.current
                        Column { if (rate != null) TextButton({ rate(request) }) { Text("Rate") } }
                    }
                }
            }
        }
        onNodeWithText("Rate").performClick()
        settle()
        block()
    }

    // the sheet by itself at the bottom of a phone
    private fun phone(ratings: StillRatings, width: Int = 412, font: Float = 1f, average: Boolean = true, block: SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(width.toFloat(), 915f)) {
        setContent {
            CompositionLocalProvider(LocalWindowLayout provides WindowLayout(width, 915), LocalDensity provides Density(1f, font)) {
                AuroraTheme(UiPrefs()) {
                    Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), Alignment.BottomCenter) { Column { RateSheet(ratings, ratings.accounts.collectAsState().value, sample.both, average) { connected += it } } }
                }
            }
        }
        settle()
        block()
    }

    private fun SkikoComposeUiTest.settle() { waitForIdle(); mainClock.advanceTimeBy(1_000); waitForIdle() }
    private fun SkikoComposeUiTest.change(to: String) { onNodeWithText("Found on MusicBrainz as").performClick(); settle(); onNodeWithText(to).performClick(); settle() }
    private fun SkikoComposeUiTest.stars() = onNodeWithContentDescription("Your rating")
    private fun SkikoComposeUiTest.press(key: Key) { onNode(isDialog()).performKeyInput { pressKey(key) }; waitForIdle() }
    private fun SkikoComposeUiTest.click(spot: Offset) { val dialog = onNode(isDialog()).fetchSemanticsNode().boundsInRoot.topLeft; onNode(isDialog()).performMouseInput { click(spot - dialog) } }
    private fun SkikoComposeUiTest.clickTwice(spot: Offset, first: () -> Unit = { click(spot) }) {
        mainClock.autoAdvance = false
        first()
        mainClock.advanceTimeBy(200)
        click(spot)
        mainClock.autoAdvance = true
        settle()
    }
    private fun StillRatings.sent() = asked.filter { it.startsWith("rate") || it.startsWith("feel") }

    // white on white, and a picked half like the other one
    @Test fun aSeeThroughWindowLeavesTheSheetAsItIs() {
        val accounts = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(4, 1, community = sample.community)), known = true)
        fun shot(prefs: UiPrefs, seeThrough: Boolean): PixelMap {
            lateinit var shot: PixelMap
            runSkikoComposeUiTest(size = Size(900f, 1000f)) {
                setContent {
                    CompositionLocalProvider(LocalWindowLayout provides WindowLayout(900, 1000)) {
                        AuroraTheme(prefs, translucent = seeThrough) { RateHost(accounts, {}) { val rate = LocalRate.current; LaunchedEffect(Unit) { rate?.invoke(sample.both) } } }
                    }
                }
                settle()
                // from the switch to the last line, with a little of the ground beside them
                val top = onNodeWithText("Song").fetchSemanticsNode().boundsInRoot.top.toInt() - 8
                val end = onNodeWithText("3.9 average from 16 ratings").fetchSemanticsNode().boundsInRoot.bottom.toInt() + 8
                shot = captureToImage().toPixelMap(230, top, 440, end - top)
            }
            return shot
        }
        val looks = (PageLayout.CLASSIC..PageLayout.COVER).map { UiPrefs(otherStyle = it) } + listOf(ThemeStyle.GLASS, ThemeStyle.RETRO, ThemeStyle.AERO).map { UiPrefs(themeStyle = it) }
        for (look in looks) for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) {
            val prefs = look.copy(themeMode = mode)
            val (solid, clear) = shot(prefs, false) to shot(prefs, true)
            assertEquals("layout ${prefs.otherStyle}, theme ${prefs.themeStyle}, mode $mode", 0, (0 until solid.width).sumOf { x -> (0 until solid.height).count { y -> solid[x, y] != clear[x, y] } })
        }
    }

    @Test fun whatWasRatedBeforeIsThereFromTheFirstFrame() {
        val ratings = StillRatings(found = matched, states = mapOf("s1" to RatingState(4, community = sample.community), "a1" to RatingState(2)), known = true)
        val seen = mutableListOf<String>()
        runSkikoComposeUiTest(size = Size(900f, 1000f)) {
            var open by mutableStateOf(false)
            setContent { AuroraTheme(UiPrefs()) { if (open) Column { RateSheet(ratings, sample.stars, sample.both) {} } } }
            waitForIdle()
            fun watch() = repeat(20) {
                mainClock.advanceTimeByFrame()
                onAllNodesWithContentDescription("Your rating").fetchSemanticsNodes().forEach { seen += it.config[SemanticsProperties.StateDescription] }
            }
            mainClock.autoAdvance = false
            open = true
            watch()
            assertEquals(setOf("4 of 5"), seen.toSet())
            onNodeWithText("Album").performSemanticsAction(SemanticsActions.OnClick)
            watch()
            assertEquals(listOf("4 of 5", "2 of 5"), seen.distinct())
        }
    }

    @Test fun nothingToRateWithoutALogin() = runSkikoComposeUiTest {
        val ratings = StillRatings(RatingAccounts())
        setContent { RateHost(ratings, {}) { Text(if (LocalRate.current == null) "hidden" else "there") } }
        onNodeWithText("hidden").assertExists()
        ratings.accounts.value = sample.feelings
        waitForIdle()
        onNodeWithText("there").assertExists()
    }

    @Test fun aTapSavesAtOnceAndCanBeTakenBack() {
        val ratings = StillRatings(found = matched, states = mapOf("s1" to RatingState(community = sample.community)))
        sheet(ratings) {
            onNodeWithText("Tap or slide to rate").assertIsDisplayed()
            onNodeWithText("3.9 average from 16 ratings").assertIsDisplayed()
            onNodeWithText("Low Winter Sun · 2014 · 3:13").assertIsDisplayed()
            stars().performTouchInput { click(Offset(width * 0.7f, centerY)) }
            waitForIdle()
            onNodeWithText("Saved to MusicBrainz").assertIsDisplayed()
            onNode(hasStateDescription("4 of 5")).assertExists()
            onNodeWithText("Remove Rating").performClick()
            waitForIdle()
            onNodeWithText("Tap or slide to rate").assertIsDisplayed()
            onAllNodesWithText("Remove Rating").assertCountEquals(0)
            assertEquals(listOf("rate s1 4", "rate s1 0"), ratings.sent())
        }
    }

    @Test fun slidingRatesWhereItEnds() {
        val ratings = StillRatings(found = matched)
        sheet(ratings) {
            stars().performTouchInput { swipe(Offset(width * 0.1f, centerY), Offset(width * 0.95f, centerY), 300) }
            waitForIdle()
            // past the end is still a star
            stars().performTouchInput { swipe(center, Offset(-60f, centerY), 300) }
            waitForIdle()
            // leaving the stars is no rating
            stars().performTouchInput { swipe(Offset(width * 0.5f, 4f), Offset(width * 0.5f, height + 200f), 300) }
            waitForIdle()
            assertEquals(listOf("rate s1 5", "rate s1 1"), ratings.sent())
        }
    }

    @Test fun scrollingOverTheStarsIsNoRating() {
        val ratings = StillRatings(found = matched)
        sheet(ratings, height = 500) {
            stars().performTouchInput { swipe(Offset(centerX, height - 2f), Offset(centerX, 2f), 300) }
            waitForIdle()
            assertEquals(emptyList<String>(), ratings.sent())
        }
    }

    @Test fun rightToLeftCountsFromTheRight() {
        val ratings = StillRatings(found = matched)
        sheet(ratings, direction = LayoutDirection.Rtl) {
            stars().performTouchInput { click(Offset(width * 0.7f, centerY)) }
            waitForIdle()
            assertEquals(listOf("rate s1 2"), ratings.sent())
        }
    }

    @Test fun theKeysRateFromAnywhereInTheDialog() {
        val ratings = StillRatings(found = matched)
        sheet(ratings) {
            press(Key.Three)
            press(Key.Three)
            press(Key.NumPad5)
            press(Key.Six)
            press(Key.Zero)
            assertEquals(listOf("rate s1 3", "rate s1 5", "rate s1 0"), ratings.sent())
            // also after a button that had the focus is gone
            press(Key.Two)
            onNodeWithText("Remove Rating").performClick()
            waitForIdle()
            press(Key.Four)
            assertEquals(listOf("rate s1 2", "rate s1 0", "rate s1 4"), ratings.sent().drop(3))
        }
    }

    @Test fun aScreenReaderGetsOneSlider() {
        val ratings = StillRatings(found = matched, states = mapOf("s1" to RatingState(4)))
        sheet(ratings) {
            onAllNodesWithContentDescription("Your rating").assertCountEquals(1)
            stars().assertRangeInfoEquals(ProgressBarRangeInfo(4f, 0f..5f, 4))
            stars().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(240.dp)
            stars().performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            waitForIdle()
            onNode(hasStateDescription("3 of 5")).assertExists()
            stars().performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
            waitForIdle()
            onNode(hasStateDescription("Not rated")).assertExists()
        }
    }

    @Test fun theAlbumIsOnlyLookedUpWhenItIsPicked() {
        val ratings = StillRatings(found = matched)
        sheet(ratings) {
            assertEquals(listOf("find Tidewater", "refresh s1"), ratings.asked)
            onNodeWithText("Song").assertIsSelected()
            onNodeWithText("Album").assertIsNotSelected().performClick()
            waitForIdle()
            assertEquals(listOf("find Low Winter Sun", "refresh a1"), ratings.asked.drop(2))
            press(Key.Five)
            onNodeWithText("Song").performClick()
            waitForIdle()
            onNode(hasStateDescription("Not rated")).assertExists()
            assertEquals(1, ratings.asked.count { it == "find Tidewater" })
            assertEquals(listOf("rate a1 5"), ratings.sent())
        }
    }

    @Test fun nothingCanBeRatedWhileItIsLookedUp() {
        val ratings = StillRatings(sample.everything)
        sheet(ratings) {
            onNodeWithText("Finding it on MusicBrainz").assertIsDisplayed()
            stars().performTouchInput { click() }
            press(Key.Four)
            onNodeWithText("Love").assertIsNotEnabled()
            assertEquals(emptyList<String>(), ratings.sent())
        }
    }

    // an answer can take many seconds, and these tests stop what never ends
    @Test fun somethingMovesWhileItSearchesAndNothingAfter() {
        fun moves(ratings: StillRatings) = EdtScene(600, 900) { AuroraTheme(UiPrefs()) { Column { RateSheet(ratings, sample.stars, sample.both) {} } } }.use { scene ->
            fun shot(): ByteArray { repeat(10) { scene.frame(50) }; return scene.frame(50).encodeToData(EncodedImageFormat.PNG)!!.bytes }
            repeat(4) { shot() }
            !shot().contentEquals(shot())
        }
        assertTrue(moves(StillRatings()))
        assertFalse(moves(StillRatings(found = matched)))
    }

    @Test fun aRatingThatWaitsSaysSo() {
        val ratings = StillRatings(found = matched, sends = false)
        sheet(ratings) {
            press(Key.Four)
            onNodeWithText("Remove Rating").assertIsDisplayed()
            mainClock.advanceTimeBy(3_000)
            onNodeWithText("Waiting for MusicBrainz").assertIsDisplayed()
            onNodeWithText("Remove Rating").performClick()
            waitForIdle()
            onNodeWithText("Waiting for MusicBrainz").assertIsDisplayed()
            onAllNodesWithText("Remove Rating").assertCountEquals(0)
        }
    }

    // each one takes a second or two
    @Test fun aRatingThatIsSentInTimeIsNeverCalledWaiting() {
        val ratings = StillRatings(sample.everything, matched, sends = false)
        fun sent() = ratings.of("s1").update { it.copy(starsWaiting = false, feelingWaiting = false) }
        sheet(ratings) {
            fun waits() = onAllNodesWithText("Waiting for", substring = true).assertCountEquals(0)
            press(Key.Four)
            onNodeWithText("Love").performClick()
            settle()
            waits()
            onAllNodesWithText("Saved to MusicBrainz").assertCountEquals(0)
            sent()
            waitForIdle()
            onNodeWithText("Saved to MusicBrainz").assertIsDisplayed()
            press(Key.Five)
            settle()
            waits()
            onNodeWithText("Saved to MusicBrainz").assertIsDisplayed()
            sent()
            mainClock.advanceTimeBy(3_000)
            waits()
        }
    }

    @Test fun aRatingThatIsTurnedDownSaysWhoDidIt() {
        val ratings = StillRatings(sample.everything, matched, sends = false)
        sheet(ratings) {
            press(Key.Four)
            ratings.of("s1").value = RatingState(starsTurnedDown = true)
            settle()
            onNodeWithText("MusicBrainz didn't allow it.").assertIsDisplayed()
            onNodeWithText("Love").performClick()
            ratings.of("s1").value = RatingState(starsTurnedDown = true, feelingTurnedDown = true)
            settle()
            onNodeWithText("ListenBrainz didn't allow it.").assertIsDisplayed()
            // the website still has an older one
            ratings.of("s1").value = RatingState(3, 1, starsTurnedDown = true, feelingTurnedDown = true)
            settle()
            onNodeWithText("Saved to MusicBrainz").assertIsDisplayed()
            onAllNodesWithText("didn't allow it", substring = true).assertCountEquals(0)
        }
    }

    // with stars in the sheet love and hate have no line of their own
    @Test fun aLoveThatWaitsLongSaysSoBesideTheStars() {
        val ratings = StillRatings(sample.everything, matched, sends = false)
        sheet(ratings) {
            onNodeWithText("Love").performClick()
            mainClock.advanceTimeBy(3_000)
            onNodeWithText("Waiting for ListenBrainz").assertIsDisplayed()
            ratings.of("s1").update { it.copy(feelingWaiting = false) }
            settle()
            onAllNodesWithText("ListenBrainz", substring = true).assertCountEquals(0)
        }
        // and at once when it waited before
        sheet(StillRatings(sample.everything, matched, mapOf("s1" to RatingState(4, 1, starsWaiting = true, feelingWaiting = true)), known = true)) {
            onNodeWithText("Waiting for ListenBrainz").assertIsDisplayed()
            onNodeWithText("Waiting for MusicBrainz").assertIsDisplayed()
        }
    }

    @Test fun loveAndHateAreForSongsAndTakenBackBySayingItAgain() {
        val ratings = StillRatings(sample.everything, matched)
        sheet(ratings) {
            onNodeWithText("Love").performClick()
            waitForIdle()
            onNodeWithText("Love").assertIsSelected()
            onNodeWithText("Hate").performClick()
            waitForIdle()
            onNodeWithText("Love").assertIsNotSelected()
            onNodeWithText("Hate").performClick()
            waitForIdle()
            assertEquals(listOf("feel s1 1", "feel s1 -1", "feel s1 0"), ratings.sent())
            onNodeWithText("Album").performClick()
            waitForIdle()
            onAllNodesWithText("Love").assertCountEquals(0)
        }
    }

    @Test fun listenBrainzAloneHasNoStarsAndOffersThem() {
        val ratings = StillRatings(sample.feelings, matched)
        sheet(ratings) {
            onAllNodesWithContentDescription("Your rating").assertCountEquals(0)
            onAllNodesWithText("Album").assertCountEquals(0)
            press(Key.Four)
            onNodeWithText("Love").performClick()
            waitForIdle()
            onNodeWithText("Loved on ListenBrainz").assertIsDisplayed()
            assertEquals(listOf("feel s1 1"), ratings.sent())
            onNodeWithText("Connect MusicBrainz").performClick()
            waitForIdle()
            assertEquals(listOf(RatingService.MUSICBRAINZ), connected)
            onAllNodes(isDialog()).assertCountEquals(0)
        }
    }

    @Test fun aRefusedLoginLeadsBackToIt() {
        val ratings = StillRatings(sample.everything.copy(musicBrainzRefused = true, listenBrainzRefused = true), matched)
        sheet(ratings) {
            // the rating still counts, it waits
            press(Key.Four)
            assertEquals(listOf("rate s1 4"), ratings.sent())
            onNodeWithText("Signed out of MusicBrainz").assertIsDisplayed()
            onNodeWithText("Remove Rating").assertIsDisplayed()
            onNodeWithText("Signed out of ListenBrainz").assertIsDisplayed()
            onAllNodesWithText("Saved to MusicBrainz").assertCountEquals(0)
            onAllNodesWithText("Connect MusicBrainz").assertCountEquals(0)
            onAllNodesWithText("Connect Again")[1].performClick()
            waitForIdle()
            onNodeWithText("Rate").performClick()
            settle()
            onAllNodesWithText("Connect Again")[0].performClick()
            waitForIdle()
            assertEquals(listOf(RatingService.LISTENBRAINZ, RatingService.MUSICBRAINZ), connected)
        }
    }

    @Test fun anUnclearSongIsPickedFirstAndRemembered() {
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)))
        sheet(ratings) {
            onNodeWithText("Which Version Is It?").assertIsDisplayed()
            onNodeWithText("MusicBrainz lists more than one “Tidewater”.").assertIsDisplayed()
            onNodeWithText("Same length as yours").assertIsDisplayed()
            onAllNodesWithContentDescription("Your rating").assertCountEquals(0)
            onNodeWithText("Live in Galway · 2016").performClick()
            waitForIdle()
            assertTrue("choose Tidewater s2" in ratings.asked)
            onNodeWithText("Live in Galway · 2016 · 4:02").assertIsDisplayed()
            press(Key.Four)
            assertEquals(listOf("rate s2 4"), ratings.sent())
        }
    }

    @Test fun oneThatMayBeItIsNotCalledSeveral() =
        sheet(StillRatings(found = mapOf(sample.album to RatingMatch.Unclear(listOf(sample.albumTarget.copy(artist = "Various Artists"))))), RateRequest(null, sample.album)) {
            onAllNodesWithText("MusicBrainz lists more than one", substring = true).assertCountEquals(0)
            onNodeWithText("Which Version Is It?").assertIsDisplayed()
            onNodeWithText("Low Winter Sun · Mara Quinn").assertIsDisplayed()
            onNodeWithText("Various Artists", substring = true).assertIsDisplayed()
        }

    @Test fun noneOfTheseMeansItIsNotThere() {
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)))
        sheet(ratings) {
            onNodeWithText("None Of These").performClick()
            settle()
            onNodeWithText("Not On MusicBrainz").assertIsDisplayed()
            onAllNodesWithContentDescription("Your rating").assertCountEquals(0)
            // the album still can
            onNodeWithText("Album").assertIsDisplayed()
        }
    }

    @Test fun noneOfTheseIsRememberedUntilOneIsSearched() {
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)))
        sheet(ratings) { onNodeWithText("None Of These").performClick(); settle() }
        assertTrue("none Tidewater" in ratings.asked)
        ratings.asked.clear()
        sheet(ratings) {
            assertEquals("nothing is looked up", emptyList<String>(), ratings.asked)
            onNodeWithText("Not On MusicBrainz").assertIsDisplayed()
            onNodeWithText("Search By Name").performClick()
            settle()
            onNodeWithText("Tidewater, Pt. 2").performClick()
            settle()
            assertEquals("choose Tidewater s5", ratings.asked.last { "refresh" !in it })
            press(Key.Four)
            assertEquals(listOf("rate s5 4"), ratings.sent())
        }
    }

    @Test fun whatStandsInForAMissingNameIsNotSearchedFor() {
        for ((title, artist, name) in listOf(Triple("Low Winter Sun", "Unknown Artist", "Low Winter Sun"), Triple("Unknown Album", "Mara Quinn", "Mara Quinn"), Triple("Unknown Album", "<unknown>", ""))) {
            val album = RatingSubject(RatingKind.ALBUM, title, artist)
            val ratings = StillRatings(found = mapOf(album to RatingMatch.Missing), results = emptyList())
            sheet(ratings, RateRequest(null, album)) {
                onNodeWithText("Search By Name").performClick()
                settle()
                onNode(hasSetTextAction()).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(name)))
                assertEquals(listOf("search $name").filter { name.isNotEmpty() }, ratings.asked.filter { it.startsWith("search") })
                onAllNodesWithText("Nothing found", substring = true).assertCountEquals(if (name.isEmpty()) 0 else 1)
                onNode(hasSetTextAction()).performTextReplacement("tide")
                onNode(hasSetTextAction()).performImeAction()
                settle()
                assertEquals("search tide", ratings.asked.last())
                onNodeWithText("Nothing found", substring = true).assertIsDisplayed()
            }
        }
    }

    @Test fun aSongThatWasMergedMeanwhileIsRatedOnAsTheNewOne() {
        val now = sample.songTarget.copy(mbid = "s9")
        val still = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(2), "s9" to RatingState(4)), listOf(now) + sample.versions.drop(1))
        val answer = CompletableDeferred<Unit>()
        val ratings = object : SongRatings by still {
            override fun known(subject: RatingSubject) = now.takeIf { answer.isCompleted }
            override suspend fun refresh(target: RatingTarget) { still.refresh(target); answer.await() }
        }
        sheet(ratings) {
            press(Key.Four)
            answer.complete(Unit)
            settle()
            onNode(hasStateDescription("4 of 5")).assertExists()
            press(Key.Five)
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            onNodeWithText("Low Winter Sun · 2014").assertIsSelected()
            onNodeWithText("Early Tapes · 2012").performClick()
            settle()
            assertEquals(listOf("rate s1 4", "rate s9 5", "rate s9 4", "rate s4 5"), still.sent())
        }
    }

    @Test fun whatIsMissingCanBeSearchedByName() {
        val ratings = StillRatings(found = mapOf(sample.edit to RatingMatch.Missing), results = emptyList())
        sheet(ratings, RateRequest(sample.edit, null)) {
            onNodeWithText("Not On MusicBrainz").assertIsDisplayed()
            onNodeWithText("Search By Name").performClick()
            waitForIdle()
            onNodeWithText("Nothing found", substring = true).assertIsDisplayed()
            ratings.results = sample.searched
            onNode(hasSetTextAction()).performTextReplacement("tidewater 4")
            onNode(hasSetTextAction()).performImeAction()
            waitForIdle()
            assertEquals(listOf("search Tidewater (Night Drive Edit) Kestrel & Vane", "search tidewater 4"), ratings.asked.filter { it.startsWith("search") })
            onNodeWithText("Mara Quinn & The Harbour Orchestra · Live in Galway · 2016 · Live").assertIsDisplayed()
            onNodeWithText("Mara Quinn · Low Winter Sun · 2014").assertIsDisplayed()
            onNodeWithText("Tidewater, Pt. 2").performClick()
            waitForIdle()
            assertTrue("choose Tidewater (Night Drive Edit) s5" in ratings.asked)
            press(Key.Four)
            assertEquals(listOf("rate s5 4"), ratings.sent())
        }
    }

    // an album can have the name of a song, so a row with only the album would look like that song
    @Test fun everyRowOfASearchByNameStartsWithTheTitle() {
        val other = RatingTarget(RatingKind.SONG, "s7", "Low Winter Sun", "Mara Quinn", "Low Winter Sun", 2014, 201)
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)), results = listOf(sample.songTarget, other))
        sheet(ratings) {
            onNodeWithText("Search By Name").performClick()
            settle()
            onAllNodesWithText("Low Winter Sun · 2014").assertCountEquals(0)
            onNodeWithText("Mara Quinn · Low Winter Sun · 2014 · same length as yours").assertIsDisplayed()
            onNodeWithText("Tidewater").assertIsDisplayed()
            onNodeWithText("Low Winter Sun").assertIsDisplayed()
        }
    }

    @Test fun aWrongMatchCanBeChanged() {
        val ratings = StillRatings(found = matched, results = sample.versions)
        sheet(ratings) {
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            onNodeWithText("Low Winter Sun · 2014").assertIsSelected()
            press(Key.Four)
            assertEquals(emptyList<String>(), ratings.sent())
            onNodeWithContentDescription("Back").performClick()
            settle()
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            onNodeWithText("Early Tapes · 2012").performClick()
            settle()
            assertTrue("choose Tidewater s4" in ratings.asked)
            onNodeWithText("Early Tapes · 2012 · 3:20").assertIsDisplayed()
        }
    }

    @Test fun aWrongPickIsCorrectedAmongTheSameVersions() {
        val rows = listOf("Low Winter Sun · 2014", "Live in Galway · 2016", "Harbour Lights · 2015", "Early Tapes · 2012")
        // a search by name leaves out what is live
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)), results = sample.versions - sample.versions[1])
        sheet(ratings) {
            onNodeWithText(rows[1]).performClick()
            settle()
            for (next in rows) {
                onNodeWithText("Found on MusicBrainz as").performClick()
                settle()
                rows.forEach { onNodeWithText(it).assertExists() }
                onNodeWithText(next).performClick()
                settle()
            }
            assertEquals(listOf("s2", "s1", "s2", "s3", "s4").map { "choose Tidewater $it" }, ratings.asked.filter { it.startsWith("choose") })
            assertEquals("asked for once while it is open", 1, ratings.asked.count { it.startsWith("versions") || it.startsWith("search") })
        }
    }

    @Test fun theOneItHasNowIsAlwaysInTheList() {
        val live = sample.versions[1]
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Found(live)), results = sample.versions - live)
        sheet(ratings) {
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            onNodeWithText("Live in Galway · 2016").assertIsSelected()
            onNodeWithText("Low Winter Sun · 2014").assertIsNotSelected()
        }
    }

    @Test fun aWrongMatchCanAlsoBeNoneOfThese() {
        val ratings = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(2)), sample.versions)
        sheet(ratings) {
            press(Key.Four)
            onNodeWithText("Love").performClick()
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            onNodeWithText("None Of These").performClick()
            settle()
            onNodeWithText("Not On MusicBrainz").assertIsDisplayed()
            // it was meant for a song that isn't there
            assertEquals(listOf("rate s1 4", "feel s1 1", "rate s1 2", "feel s1 0"), ratings.sent())
        }
    }

    @Test fun anUnreachableLookupIsTriedAgain() {
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unreachable), results = null)
        sheet(ratings) {
            onNodeWithText("Couldn't reach MusicBrainz").assertIsDisplayed()
            onNodeWithText("Try Again").performClick()
            waitForIdle()
            assertEquals(listOf("find Tidewater", "find Tidewater"), ratings.asked)
            onNodeWithText("Try Again").assertIsDisplayed()
        }
    }

    @Test fun theSwitchIsOnlyThereForBoth() = sheet(StillRatings(found = matched), RateRequest(null, sample.album)) {
        onAllNodesWithText("Song").assertCountEquals(0)
        onNodeWithText("Mara Quinn · 2014").assertIsDisplayed()
    }

    @Test fun whatWasMatchedBeforeIsThereAtOnce() {
        val ratings = StillRatings(found = matched, known = true)
        sheet(ratings) {
            assertEquals(listOf("refresh s1"), ratings.asked)
            onNodeWithText("Tap or slide to rate").assertIsDisplayed()
        }
    }

    private class Touch(base: ViewConfiguration) : ViewConfiguration by base { override val touchSlop get() = 8f }

    @Test fun aFlickThatLeansScrolls() {
        for (lean in listOf(40f, 80f, 120f, 200f)) for (time in listOf(80L, 150L, 300L)) runSkikoComposeUiTest(size = Size(400f, 600f)) {
            val rated = mutableListOf<Int>()
            val scroll = ScrollState(0)
            setContent {
                CompositionLocalProvider(LocalViewConfiguration provides Touch(LocalViewConfiguration.current)) {
                    Column(Modifier.verticalScroll(scroll)) { Spacer(Modifier.height(400.dp)); RatingStars(0, { rated += it }); Spacer(Modifier.height(900.dp)) }
                }
            }
            stars().performTouchInput { swipe(center, Offset(centerX + lean, centerY - 300f), time) }
            waitForIdle()
            assertEquals("$lean to the side in $time ms", emptyList<Int>(), rated)
            assertTrue("$lean to the side in $time ms", scroll.value > 0)
        }
    }

    @Test fun aFingerOnTheStarsCountsWhileTheWebsiteAnswers() {
        for (slides in listOf(false, true)) {
            val ratings = StillRatings(found = matched)
            sheet(ratings) {
                stars().performTouchInput { down(Offset(width * if (slides) 0.1f else 0.9f, centerY)); if (slides) { moveTo(center); moveTo(Offset(width * 0.9f, centerY)) } }
                ratings.of("s1").update { it.copy(stars = 2) }
                waitForIdle()
                stars().performTouchInput { up() }
                waitForIdle()
                assertEquals(listOf("rate s1 5"), ratings.sent())
                // and the next answer shows again
                ratings.of("s1").update { it.copy(stars = 3) }
                waitForIdle()
                onNode(hasStateDescription("3 of 5")).assertExists()
            }
        }
    }

    @Test fun aDoubleClickOnAVersionRatesNothing() {
        for (request in listOf(sample.both, RateRequest(sample.song, null))) for (row in listOf("Low Winter Sun · 2014", "Live in Galway · 2016", "Harbour Lights · 2015", "Early Tapes · 2012")) for (aside in listOf(-60f, 0f, 60f)) {
            val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)))
            sheet(ratings, request) {
                clickTwice(onNodeWithText(row).fetchSemanticsNode().boundsInRoot.center + Offset(aside, 0f))
                assertEquals("$row, $aside", listOf("find Tidewater", "choose Tidewater", "refresh"), ratings.asked.map { it.substringBeforeLast(" s") })
                stars().performClick()
                waitForIdle()
                assertEquals(1, ratings.sent().size)
            }
        }
    }

    // the song isn't there, so the album brings the stars to where the switch was
    @Test fun aDoubleClickOnAlbumRatesNothing() {
        for (accounts in listOf(sample.stars, sample.everything)) for (aside in -90..90 step 30) {
            val ratings = StillRatings(accounts, mapOf(sample.song to RatingMatch.Missing, sample.album to RatingMatch.Found(sample.albumTarget)))
            sheet(ratings) {
                clickTwice(onNodeWithText("Album").fetchSemanticsNode().boundsInRoot.center + Offset(aside.toFloat(), 0f))
                onNodeWithText("Album").assertIsSelected()
                assertEquals("$aside aside", emptyList<String>(), ratings.sent())
                stars().performClick()
                waitForIdle()
                assertEquals(listOf("rate a1 3"), ratings.sent())
            }
        }
    }

    // the menu can lie where the sheet has its stars
    @Test fun aDoubleClickOnRateInTheMenuRatesNothing() {
        val ratings = StillRatings(found = matched, known = true)
        runSkikoComposeUiTest(size = Size(900f, 1000f)) {
            setContent {
                CompositionLocalProvider(LocalWindowLayout provides WindowLayout(900, 1000)) {
                    AuroraTheme(UiPrefs()) { RateHost(ratings, {}) { val rate = LocalRate.current; Box(Modifier.fillMaxSize().testTag("menu").clickable { rate?.invoke(sample.both) }) } }
                }
            }
            onNodeWithTag("menu").performClick()
            settle()
            val star = stars().fetchSemanticsNode().boundsInRoot.center
            press(Key.Escape)
            onAllNodes(isDialog()).assertCountEquals(0)
            clickTwice(star) { onNodeWithTag("menu").performMouseInput { click(star) } }
            onNode(isDialog()).assertExists()
            assertEquals(emptyList<String>(), ratings.sent())
            stars().performClick()
            waitForIdle()
            assertEquals(listOf("rate s1 3"), ratings.sent())
            press(Key.Escape)
            // beside the sheet it would close it at once
            val beside = Offset(40f, 40f)
            clickTwice(beside) { onNodeWithTag("menu").performMouseInput { click(beside) } }
            onNode(isDialog()).assertExists()
            click(beside)
            waitForIdle()
            onAllNodes(isDialog()).assertCountEquals(0)
        }
    }

    @Test fun theKeysWorkAfterTryAgain() {
        for (byKey in listOf(false, true)) {
            val found = mutableMapOf<RatingSubject, RatingMatch>(sample.song to RatingMatch.Unreachable)
            val ratings = StillRatings(found = found)
            sheet(ratings) {
                found[sample.song] = RatingMatch.Found(sample.songTarget)
                if (byKey) { onNodeWithText("Try Again").requestFocus(); press(Key.Enter) } else onNodeWithText("Try Again").performClick()
                waitForIdle()
                press(Key.Four)
                assertEquals(listOf("rate s1 4"), ratings.sent())
            }
        }
    }

    // the system's back button is a key on android, and alt and the left arrow lead to the dispatcher on a computer
    @Test fun goingBackDoesTheSameAsTheArrow() {
        for ((name, back) in mapOf<String, SkikoComposeUiTest.() -> Unit>("key" to { press(Key.Back) }, "dispatcher" to { runOnIdle { assertTrue(dispatcher.back()) } })) {
            sheet(StillRatings(found = matched)) {
                onNodeWithText("Found on MusicBrainz as").performClick()
                settle()
                back()
                settle()
                stars().assertExists(name)
                onNodeWithText("Found on MusicBrainz as").performClick()
                settle()
                onNodeWithText("Search By Name").performClick()
                settle()
                onNode(hasSetTextAction()).performClick().assertIsFocused()
                back()
                settle()
                stars().assertExists(name)
                assertFalse("$name, with nothing to go back to", dispatcher.back())
            }
            // asked which one it is, the list is the first step
            sheet(StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions)))) {
                assertFalse(name, dispatcher.back())
                onNodeWithText("Search By Name").performClick()
                settle()
                back()
                settle()
                onNodeWithText("Which Version Is It?").assertExists(name)
            }
        }
    }

    @Test fun theFocusStaysOnWhatIsStillThere() {
        val ratings = StillRatings(sample.everything, matched)
        sheet(ratings) {
            onNodeWithText("Hate").requestFocus()
            ratings.of("s1").update { it.copy(stars = 2) }
            waitForIdle()
            onNodeWithText("Hate").assertIsFocused()
            onNodeWithText("Album").requestFocus()
            press(Key.Enter)
            onNodeWithText("Album").assertIsSelected().assertIsFocused()
        }
    }

    @Test fun theKeyboardIsSeenOnThePickedHalfOfTheSwitch() {
        for (look in PageLayout.CLASSIC..PageLayout.COVER) for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK)) runSkikoComposeUiTest(size = Size(500f, 900f)) {
            val ratings = StillRatings(found = matched)
            setContent { AuroraTheme(UiPrefs(themeMode = mode, otherStyle = look)) { PartLook(AppPart.OTHER) { Surface { Column { RateSheet(ratings, sample.stars, sample.both) {} } } } } }
            settle()
            // the ground beside the word, where nothing else is drawn
            fun ground() = onNodeWithText("Song").fetchSemanticsNode().boundsInRoot.let { captureToImage().toPixelMap()[it.center.x.toInt(), it.top.toInt() + 9] }
            val before = ground()
            onRoot().performKeyInput { pressKey(Key.Tab) }
            settle()
            onNodeWithText("Song").assertIsSelected().assertIsFocused()
            val after = ground()
            val change = maxOf(abs(after.red - before.red), abs(after.green - before.green), abs(after.blue - before.blue))
            assertTrue("layout $look, mode $mode: $change", change > 0.05f)
        }
    }

    @Test fun tabLeadsToTheStars() {
        val ratings = StillRatings(found = matched)
        sheet(ratings) {
            press(Key.Tab)
            press(Key.Tab)
            onNodeWithText("Album").assertIsFocused()
            press(Key.Tab)
            stars().assertIsFocused()
            press(Key.Four)
            assertEquals(listOf("rate s1 4"), ratings.sent())
        }
    }

    @Test fun theArrowsMoveTheStarsLikeASlider() {
        for ((direction, more, less) in listOf(Triple(LayoutDirection.Ltr, Key.DirectionRight, Key.DirectionLeft), Triple(LayoutDirection.Rtl, Key.DirectionLeft, Key.DirectionRight))) {
            val ratings = StillRatings(found = matched)
            sheet(ratings, direction = direction) {
                press(more)
                assertEquals("only while they have the focus", emptyList<String>(), ratings.sent())
                stars().requestFocus()
                for (key in listOf(more, more, less, less, less, Key.MoveEnd, more, Key.MoveHome)) press(key)
                assertEquals(listOf(1, 2, 1, 0, 5, 0).map { "rate s1 $it" }, ratings.sent())
                // that is the song before or after
                onNode(isDialog()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(more) } }
                waitForIdle()
                assertEquals(6, ratings.sent().size)
                stars().assertIsFocused()
            }
        }
    }

    @Test fun whatWasGivenHereMovesToTheRightVersion() {
        val ratings = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(2)), sample.versions)
        sheet(ratings) {
            press(Key.Four)
            onNodeWithText("Love").performClick()
            change("Early Tapes · 2012")
            assertEquals(listOf("rate s1 2", "rate s4 4", "feel s1 0", "feel s4 1"), ratings.sent().drop(2))
            onNode(hasStateDescription("4 of 5")).assertExists()
            onNodeWithText("Love").assertIsSelected()
            // and on to the next one
            change("Live in Galway · 2016")
            assertEquals(listOf("rate s4 0", "rate s2 4", "feel s4 0", "feel s2 1"), ratings.sent().drop(6))
        }
    }

    @Test fun aVersionInBetweenKeepsWhatItHad() {
        // also when it had just as many
        for (had in listOf(5, 4)) {
            val ratings = StillRatings(sample.everything, matched, mapOf("s4" to RatingState(had, 1)), sample.versions)
            sheet(ratings) {
                press(Key.Four)
                change("Early Tapes · 2012")
                onNode(hasStateDescription("4 of 5")).assertExists()
                change("Live in Galway · 2016")
                assertEquals(listOfNotNull("rate s1 4", "rate s1 0", "rate s4 4", "rate s4 5".takeIf { had == 5 }, "rate s2 4"), ratings.sent())
            }
        }
        val ratings = StillRatings(sample.everything, matched, mapOf("s4" to RatingState(5, -1)), sample.versions)
        sheet(ratings) {
            onNodeWithText("Love").performClick()
            change("Early Tapes · 2012")
            onNode(hasStateDescription("5 of 5")).assertExists()
            change("Live in Galway · 2016")
            assertEquals(listOf("feel s1 1", "feel s1 0", "feel s4 1", "feel s4 -1", "feel s2 1"), ratings.sent())
        }
    }

    @Test fun aSongRatedBeforeKeepsItsStarsAndLoveThroughTwoCorrections() {
        for ((end, moved) in listOf("None Of These" to emptyList<String>(), "Live in Galway · 2016" to listOf("rate s2 2"))) {
            val ratings = StillRatings(sample.everything, mapOf(sample.song to RatingMatch.Unclear(sample.versions)), mapOf("s1" to RatingState(5, 1)))
            sheet(ratings) {
                onNodeWithText("Early Tapes · 2012").performClick()
                settle()
                press(Key.Two)
                change("Low Winter Sun · 2014")
                change(end)
                assertEquals(listOf("rate s4 2", "rate s4 0", "rate s1 2", "rate s1 5") + moved, ratings.sent())
                assertEquals(RatingState(5, 1), ratings.of("s1").value)
            }
        }
    }

    @Test fun aRatingTakenBackToWhatItWasDoesNotMove() {
        val ratings = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(3, 1), "s2" to RatingState(5, -1)), sample.versions)
        sheet(ratings) {
            press(Key.Five); press(Key.Three)
            repeat(2) { onNodeWithText("Love").performClick(); waitForIdle() }
            change("Live in Galway · 2016")
        }
        assertEquals(listOf(RatingState(3, 1), RatingState(5, -1)), listOf("s1", "s2").map { ratings.of(it).value })
    }

    // the real center in front of a website that alone knows the older ratings
    private fun website(stars: Map<String, Int>, feelings: Map<String, Int> = emptyMap(), reading: () -> Unit = {}, block: SkikoComposeUiTest.(FakeBrainz) -> Unit) = FakeBrainz().use { brainz ->
        brainz.stars += stars; brainz.feelings += feelings; brainz.reading = reading
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val login = object : MusicBrainzLogin by FakeMusicBrainzLogin("alex") { override suspend fun token() = "a" }
        val center = RatingCenter(temp.newFolder(), scope, login, flowOf(ListenBrainzAccount("token", "alex")), { matched.getValue(it) }, { _, _ -> sample.versions }, { MusicBrainzRatings(brainz.web, it) {} }, ListenBrainzClient(brainz.web), feelingPauseMs = 0)
        try {
            runBlocking { center.accounts.first { it.musicBrainz != null && it.listenBrainz != null } }
            sheet(LiveRatings(center)) { shown("Found on MusicBrainz as"); block(brainz) }
        } finally { scope.cancel() }
    }

    private fun SkikoComposeUiTest.until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!check()) { if (System.currentTimeMillis() > end) error("$what never came"); Thread.sleep(20); settle() }
    }

    private fun SkikoComposeUiTest.shown(text: String) = until(text) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun SkikoComposeUiTest.correct(to: String) { onNodeWithText("Found on MusicBrainz as").performClick(); shown(to); settle(); onNodeWithText(to).performClick(); settle() }

    @Test fun aVersionInBetweenKeepsWhatOnlyTheWebsiteKnew() = website(mapOf("s4" to 5), mapOf("s4" to -1)) { brainz ->
        press(Key.Four)
        onNodeWithText("Love").performClick()
        until("the first") { brainz.stars["s1"] == 4 && brainz.feelings["s1"] == 1 }
        correct("Early Tapes · 2012")
        until("the second") { brainz.stars["s4"] == 4 && brainz.feelings["s4"] == 1 }
        correct("Live in Galway · 2016")
        until("the third") { brainz.stars["s2"] == 4 && brainz.feelings["s2"] == 1 }
        until("what the second had") { brainz.stars["s4"] == 5 && brainz.feelings["s4"] == -1 }
        assertEquals(mapOf("s1" to 0, "s4" to 5, "s2" to 4), brainz.stars.toMap())
    }

    @Test fun aTapBeforeTheWebsiteAnsweredDeletesNothing() {
        val answer = CountDownLatch(1)
        website(mapOf("s1" to 5), reading = { answer.await() }) { brainz ->
            press(Key.Four)
            settle()
            answer.countDown()
            until("the first") { brainz.stars["s1"] == 4 }
            correct("Live in Galway · 2016")
            until("the second") { brainz.stars["s2"] == 4 }
            until("the older one") { brainz.stars["s1"] == 5 }
        }
    }

    @Test fun aSlipThatIsRemovedAfterTheAnswerDeletesNothing() {
        val answer = CountDownLatch(1)
        website(mapOf("s1" to 5), reading = { answer.await() }) { brainz ->
            press(Key.Four)
            settle()
            answer.countDown()
            until("the slip") { brainz.stars["s1"] == 4 }
            onNodeWithText("Remove Rating").performClick()
            until("the removal") { brainz.stars["s1"] == 0 }
            press(Key.Escape)
            until("the older one") { brainz.stars["s1"] == 5 }
        }
    }

    @Test fun loveTappedTwiceOverAnOlderHateLeavesTheHate() = website(emptyMap(), mapOf("s1" to -1)) { brainz ->
        until("the older hate") { onAllNodes(hasText("Hate") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Love").performClick()
        until("love") { brainz.feelings["s1"] == 1 }
        onNodeWithText("Love").performClick()
        until("neither") { brainz.feelings["s1"] == 0 }
        correct("Live in Galway · 2016")
        until("the older one") { brainz.feelings["s1"] == -1 }
    }

    @Test fun aSheetThatClosesBeforeTheAnswerSendsWhatWasGiven() {
        val answer = CountDownLatch(1)
        website(emptyMap(), reading = { answer.await() }) { brainz ->
            press(Key.Four)
            settle()
            assertEquals(emptyMap<String, Int>(), brainz.stars.toMap())
            press(Key.Escape)
            until("the rating") { brainz.stars["s1"] == 4 }
            answer.countDown()
        }
    }

    @Test fun aRatingFromBeforeStaysWithItsVersion() {
        val ratings = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(4, 1)), sample.versions)
        sheet(ratings) {
            change("Low Winter Sun · 2014")
            change("Early Tapes · 2012")
            assertEquals(emptyList<String>(), ratings.sent())
        }
    }

    @Test fun aListThatIsThereIsNotAskedForAgain() {
        val ratings = StillRatings(found = matched, results = sample.versions)
        sheet(ratings) {
            onNodeWithText("Found on MusicBrainz as").performClick()
            settle()
            ratings.results = null
            onNodeWithText("Search By Name").performClick()
            settle()
            onNodeWithText("Early Tapes", substring = true).assertExists()
            assertEquals(listOf("search Tidewater Mara Quinn"), ratings.asked.filter { it.startsWith("search") })
        }
    }

    @Test fun aLoginWhileItIsOpenReadsTheRating() {
        val ratings = StillRatings(sample.feelings, matched)
        sheet(ratings) {
            ratings.accounts.value = sample.everything
            waitForIdle()
            assertEquals(listOf("find Tidewater", "refresh s1", "refresh s1"), ratings.asked)
        }
    }

    @Test fun losingTheLastLoginClosesItForGood() {
        val ratings = StillRatings(found = matched)
        sheet(ratings) {
            ratings.accounts.value = RatingAccounts()
            waitForIdle()
            ratings.accounts.value = sample.stars
            waitForIdle()
            onAllNodes(isDialog()).assertCountEquals(0)
        }
    }

    // of what android takes, as much as is needed here
    private fun fits(value: Any?): Boolean = when (value) {
        null, is Int, is Float, is String, is Boolean -> true
        is MutableState<*> -> fits(value.value)
        is List<*> -> value.all(::fits)
        is HashMap<*, *> -> fits(value.keys.toList()) && fits(value.values.toList())
        is Pair<*, *> -> fits(value.first) && fits(value.second)
        else -> false
    }

    // what android does when a phone is folded or the language changes
    private fun builtAnew(ratings: StillRatings, screen: SkikoComposeUiTest.(first: Boolean) -> Unit) {
        var kept: Map<String, List<Any?>>? = null
        for (first in listOf(true, false)) runSkikoComposeUiTest(size = Size(900f, 1000f)) {
            val registry = SaveableStateRegistry(kept, ::fits)
            setContent {
                CompositionLocalProvider(LocalWindowLayout provides WindowLayout(900, 1000), LocalSaveableStateRegistry provides registry) {
                    AuroraTheme(UiPrefs()) { RateHost(ratings, {}) { val rate = LocalRate.current; TextButton({ rate?.invoke(sample.both.copy(artworkUrl = "cover")) }) { Text("Rate") } } }
                }
            }
            if (first) onNodeWithText("Rate").performClick()
            settle()
            screen(first)
            settle()
            kept = runOnIdle { registry.performSave() }
            assertTrue("$kept", kept!!.values.all(::fits))
        }
    }

    @Test fun theSheetIsStillOpenOnAScreenBuiltAnew() = builtAnew(StillRatings(found = matched)) { first ->
        if (first) onNodeWithText("Album").performClick()
        settle()
        onNodeWithText("Album").assertIsSelected()
        onNodeWithText("Mara Quinn · 2014").assertExists()
        onNodeWithText("Song").performClick()
        settle()
        onNodeWithText("Low Winter Sun · 2014 · 3:13").assertExists()
        onNodeWithText("Album").performClick()
    }

    @Test fun aSearchGoesOnAndTheRatingStillMovesOnAScreenBuiltAnew() {
        val ratings = StillRatings(sample.everything, matched, mapOf("s1" to RatingState(2)))
        builtAnew(ratings) { first ->
            if (first) {
                press(Key.Four)
                onNodeWithText("Found on MusicBrainz as").performClick()
                settle()
                onNodeWithText("Search By Name").performClick()
                settle()
                onNode(hasSetTextAction()).performTextReplacement("tidewater orchestra")
            } else {
                onNode(hasSetTextAction()).assert(hasText("tidewater orchestra"))
                assertTrue("search tidewater orchestra" in ratings.asked)
                onNodeWithText("Tidewater, Pt. 2").performClick()
                settle()
                onNode(hasStateDescription("4 of 5")).assertExists()
                assertEquals(listOf("rate s1 4", "rate s1 2", "rate s5 4"), ratings.sent())
            }
        }
    }

    @Test fun losingMusicBrainzLeadsBackToTheSong() {
        val ratings = StillRatings(sample.everything, matched)
        sheet(ratings) {
            onNodeWithText("Album").performClick()
            waitForIdle()
            ratings.accounts.value = sample.feelings
            waitForIdle()
            onNodeWithText("Love").assertExists()
        }
    }

    // a tap can be on its way while something else appears
    @Test fun theStarsStayInTheirPlace() {
        for (width in listOf(412, 360, 320)) for (font in listOf(1f, 1.3f, 2f)) for (refused in listOf(false, true)) {
            val ratings = StillRatings(sample.stars.copy(musicBrainzRefused = refused), matched, sends = false)
            phone(ratings, width, font) {
                val place = stars().fetchSemanticsNode().boundsInRoot
                fun same(after: String) { settle(); assertEquals("$width wide, text $font, refused $refused, after $after", place, stars().fetchSemanticsNode().boundsInRoot) }
                stars().performClick()
                same("a rating")
                ratings.of("s1").update { it.copy(starsWaiting = false) }
                same("sending it")
                ratings.of("s1").update { it.copy(community = sample.community) }
                same("the average")
                ratings.of("s1").update { RatingState() }
                same("taking all of it back")
            }
        }
    }

    @Test fun anUnclearAlbumLeavesTheWayBackToTheSong() {
        val other = sample.albumTarget.copy(mbid = "a2", title = "Low Winter Sun (Demos)")
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(sample.versions), sample.album to RatingMatch.Unclear(listOf(sample.albumTarget, other))))
        sheet(ratings) {
            onNodeWithText("Album").performClick()
            settle()
            onNode(hasText("Album") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).assertExists()
            onNodeWithText("Low Winter Sun (Demos) · 2014").assertExists()
            onAllNodesWithText("Live in Galway · 2016").assertCountEquals(0)
            onNodeWithText("Song").performClick()
            settle()
            onNodeWithText("Live in Galway · 2016").performClick()
            settle()
            onNodeWithText("Tap or slide to rate").assertExists()
        }
    }

    // the lookup is the same with or without the login
    @Test fun connectingIsNoWayToFindASong() {
        for ((match, said) in mapOf(RatingMatch.Missing to "Only songs listed there can be loved or hated. Edits and uploads are often missing.", RatingMatch.Unreachable to "You're offline, or it's busy right now."))
            sheet(StillRatings(sample.feelings, mapOf(sample.song to match))) {
                onNodeWithText(said, substring = true).assertExists()
                onAllNodesWithText("Connect MusicBrainz").assertCountEquals(0)
            }
    }

    @Test fun theCardNamesAnotherArtist() = sheet(StillRatings(found = mapOf(sample.song to RatingMatch.Found(sample.searched[2])))) {
        onNode(hasText("Found on MusicBrainz as") and hasText("Kestrel & Vane")).assertExists()
    }

    @Test fun aCardWithNothingMoreToSayHasNoEmptyLine() = sheet(StillRatings(found = mapOf(sample.song to RatingMatch.Found(RatingTarget(RatingKind.SONG, "s7", "Tidewater", "Mara Quinn"))))) {
        assertEquals(listOf("Found on MusicBrainz as", "Tidewater"), onNodeWithText("Found on MusicBrainz as").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text })
    }

    @Test fun aVersionSaysWhatIsKnownAboutIt() {
        val notes = listOf("", "ep", "live, compilation", "soundtrack, dj-mix", "live, 2014-06-12: Royal Albert Hall", "video")
        val options = notes.mapIndexed { i, note -> sample.songTarget.copy(mbid = "n$i", year = 2001 + i, lengthSec = if (i == 0) 193 else 300, note = note) }
        sheet(StillRatings(found = mapOf(sample.song to RatingMatch.Unclear(options)))) {
            for ((i, said) in listOf("Same length as yours", "EP", "Live, Compilation", "Soundtrack, DJ Mix", "Live, 2014-06-12: Royal Albert Hall", "Video").withIndex())
                onNode(hasText("Low Winter Sun · ${2001 + i}") and hasText(said)).assertExists()
        }
    }

    @Test fun loveAndHateGetALineEachInLargeText() {
        for ((font, below) in listOf(1f to false, 1.5f to true)) phone(StillRatings(sample.everything, matched), font = font) {
            assertEquals(below, onNodeWithText("Hate").fetchSemanticsNode().boundsInRoot.top >= onNodeWithText("Love").fetchSemanticsNode().boundsInRoot.bottom)
        }
    }

    private val spoken = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)

    @Test fun theEndOfALookupIsReadOut() {
        for ((match, said) in listOf(RatingMatch.Missing to "Not On MusicBrainz", RatingMatch.Unreachable to "Couldn't reach MusicBrainz", RatingMatch.Unclear(sample.versions) to "Which Version Is It?"))
            sheet(StillRatings(found = mapOf(sample.song to match))) { onNode(hasText(said) and spoken).assertExists() }
    }

    @Test fun theEndOfASearchIsReadOut() {
        val ratings = StillRatings(found = mapOf(sample.song to RatingMatch.Missing), results = sample.searched)
        sheet(ratings) {
            fun search(text: String) { onNode(hasSetTextAction()).performTextReplacement(text); onNode(hasSetTextAction()).performImeAction(); settle() }
            onNodeWithText("Search By Name").performClick()
            settle()
            onNode(hasContentDescription("Results") and spoken).assertExists()
            ratings.results = emptyList()
            search("tide")
            onNode(hasText("Nothing found", substring = true) and spoken).assertExists()
            ratings.results = null
            search("tidew")
            onNode(hasText("Couldn't reach MusicBrainz") and spoken).assertExists()
        }
    }

    // the sheet stands at the bottom, so its stars come down by what is left out
    @Test fun withoutTheAverageItsPlaceIsGoneToo() {
        val states = mapOf("s1" to RatingState(4, community = sample.community))
        for (found in listOf(matched, emptyMap())) {
            fun top(average: Boolean) = StillRatings(found = found, states = states).let { ratings ->
                var top = 0f
                phone(ratings, average = average) {
                    onAllNodesWithText("average", substring = true).assertCountEquals(if (average && found.isNotEmpty()) 1 else 0)
                    top = stars().fetchSemanticsNode().boundsInRoot.top
                }
                top
            }
            assertTrue(top(false) - top(true) > 30)
        }
    }

    @Test fun aScreenReaderSkipsWhatIsStillEmpty() {
        val blank = SemanticsMatcher("has an empty text") { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text.isEmpty() } }
        sheet(StillRatings(sample.everything)) {
            onNodeWithText("Finding it on MusicBrainz").assertExists()
            onAllNodes(blank).assertCountEquals(0)
        }
        sheet(StillRatings(found = matched)) { onAllNodesWithText("average", substring = true).assertCountEquals(0) }
    }
}
