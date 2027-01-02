package com.aurora.music.ui.settings.audio

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.aurora.music.R
import com.aurora.music.data.Preservation
import com.aurora.music.data.SignalPath
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.playback.loudness.LoudnessWatch
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.diagnostics.proofWords
import com.aurora.music.ui.screens.settings.SignalPathScreen
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.ui.testing.runPageTest
import com.aurora.music.ui.testing.saveTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Image
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class ProofCardTest {
    private val path = MutableStateFlow(SignalPath())
    private val watch = LoudnessWatch()

    @After fun reset() = AppStrings.setLocale("")

    private fun shown(proof: ProofReport?) = AudioFixtures.activePath.copy(preservation = Preservation.PRESERVED, bitPerfect = true, note = "Source samples are sent on unchanged").withProof(proof)
    private fun SkikoComposeUiTest.has(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun page(language: String = "en", width: Int = 412, scale: Float = 1f, windows: Boolean = true, test: SkikoComposeUiTest.() -> Unit) {
        AccountEnvironment({ desktopSettings.setLanguageTag(language) }).use { environment ->
            // the container sets it on its own thread
            runBlocking { withTimeout(20_000) { AppStrings.languageTag.first { it == language } } }
            runPageTest(Size(width.toFloat(), 1_000f * scale), Density(1f, scale)) {
                setContent {
                    CompositionLocalProvider(LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        environment.Content { SignalPathScreen(PaddingValues(), path, LoudnessWatch(), watch, onBack = {}, onOpenOutput = {}, onOpenTest = {}, windows) }
                    }
                }
                waitForIdle()
                test()
            }
        }
    }

    // every text has its own place on the page and none is cut
    private fun SkikoComposeUiTest.check(name: String) {
        waitForIdle()
        val image = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(System.getenv("AURORA_SHOTS")?.let { File(it, "proof") }, name)
        assertTrue(name, image.distinctColors() > 10)
        val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().filterNot { it.boundsInRoot.isEmpty }
        val texts = nodes.map { it.config[SemanticsProperties.Text].joinToString() to it.boundsInRoot }
        for (i in texts.indices) for (j in i + 1 until texts.size) {
            val (a, b) = texts[i].second to texts[j].second
            val over = minOf(minOf(a.right, b.right) - maxOf(a.left, b.left), minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
            assertTrue("$name: '${texts[i].first}' $a runs into '${texts[j].first}' $b", over < 1.5f)
        }
        for ((node, text) in nodes.zip(texts)) {
            val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.firstOrNull() ?: continue
            assertTrue("$name: '${text.first}' is cut", (0 until layout.lineCount).none { layout.isLineEllipsized(it) || layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 1.5f })
            assertTrue("$name: '${text.first}' leaves the page at ${text.second}", text.second.left >= 0 && text.second.right <= image.width)
        }
    }

    private fun everyState(language: String, width: Int, scale: Float = 1f) = page(language, width, scale) {
        var open = false
        check("$language-$width-idle")
        for ((name, report) in ProofFixtures.all) {
            path.value = shown(report)
            val words = path.value.proofWords()
            waitUntil("$name in $language", 20_000) { has(words.result) && has(words.line) && words.notes.all { has(it) } }
            if (!open) check("$language-$width-$name")
            if (!open) { onNodeWithText(appString(R.string.text_details_dc3dec)).performClick(); open = true }
            waitUntil("$name opened in $language", 20_000) { has(appString(R.string.proof_scope)) && words.details.all { has(it) } }
            check("$language-$width-$name-open")
            onNodeWithText(appString(R.string.text_hide_34d8b6)).performClick(); open = false
            waitUntil("$name closed in $language", 20_000) { !has(appString(R.string.proof_scope)) }
        }
    }

    @Test fun everyStateFitsANarrowWindow() = everyState("en", 360)
    @Test fun everyStateFitsAWideWindow() = everyState("en", 1_280)
    @Test fun everyStateFitsInArabic() = everyState("ar", 360)
    @Test fun everyStateFitsInArabicInAWideWindow() = everyState("ar", 1_280)
    @Test fun everyStateFitsWithLongWordsAndLargeText() = everyState("de", 360, 1.5f)

    @Test fun waitsBelowTheEmptyPageAndStandsUnderTheVerdict() = page {
        waitUntil("idle", 20_000) { has(appString(R.string.text_nothing_playing_13ae37)) }
        assertTrue(has(appString(R.string.proof_title)) && has(appString(R.string.proof_no_song)))
        path.value = shown(ProofFixtures.different)
        waitUntil("the card", 20_000) { has(appString(R.string.proof_title)) }
        fun top(id: Int) = onNodeWithText(appString(id)).fetchSemanticsNode().boundsInRoot.top
        // what the samples say goes before what the settings say
        assertTrue(top(R.string.audio_path_changed) < top(R.string.proof_title))
        assertTrue(top(R.string.proof_title) < top(R.string.audio_path_stages))
    }

    @Test fun runsWhileThePageIsOpenAndStartsOverByHand() {
        var startsOver = 0
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { watch.startsOver.collect { startsOver++ } }
        path.value = shown(null)
        page {
            // the loudness card further down has one too
            fun restart() = onAllNodesWithText(appString(R.string.live_loudness_restart)).onFirst()
            waitUntil("looks", 20_000) { runBlocking { watch.watched.first() } }
            // nothing was compared, so there is nothing to start over
            restart().assertIsNotEnabled()
            path.value = shown(ProofFixtures.same)
            waitUntil("same", 20_000) { has(appString(R.string.proof_same)) }
            restart().assertIsEnabled().performClick()
            waitUntil("starts over", 20_000) { startsOver == 1 }
        }
        runBlocking { assertTrue(!watch.watched.first { !it }) }
        scope.cancel()
    }

    @Test fun aChangeThatNoSettingExplainsIsNotCalledNormal() {
        path.value = shown(ProofFixtures.different)
        page {
            waitUntil("different", 20_000) { has(appString(R.string.proof_different)) }
            assertTrue(has(appString(R.string.proof_unexplained)) && !has(appString(R.string.proof_normal)))
        }
    }

    @Test fun aVerdictThatSaysChangedDoesNotStandAgainstTheCard() {
        // a mono file goes to both sides
        path.value = AudioFixtures.activePath.copy(channels = 1).withProof(ProofFixtures.same)
        page {
            waitUntil("same", 20_000) { has(appString(R.string.audio_path_changed)) && has(appString(R.string.proof_same)) }
            assertTrue(has(appString(R.string.proof_still_same)))
        }
    }

    @Test fun nothingIsPromisedWhereTheCheckCanNotRun() = page(windows = false) {
        waitUntil("idle", 20_000) { has(appString(R.string.text_nothing_playing_13ae37)) }
        assertTrue(!has(appString(R.string.proof_title)))
    }

    @Test fun musicThatIsHeardIsNotWaitedFor() {
        path.value = shown(ProofFixtures.unseen)
        page {
            waitUntil("comparing", 20_000) { has(appString(R.string.proof_title)) }
            assertTrue(has(appString(R.string.proof_comparing)) && !has(appString(R.string.proof_quiet)))
        }
    }

    @Test fun aPageWithoutACheckHasNoCard() {
        path.value = shown(null)
        AccountEnvironment().use { environment ->
            runPageTest(Size(412f, 1_000f)) {
                setContent { environment.Content { SignalPathScreen(PaddingValues(), path, LoudnessWatch(), null, onBack = {}, onOpenOutput = {}, onOpenTest = {}) } }
                waitUntil("the page", 20_000) { has(appString(R.string.audio_path_unchanged)) }
                assertTrue(!has(appString(R.string.proof_title)))
            }
        }
    }
}
