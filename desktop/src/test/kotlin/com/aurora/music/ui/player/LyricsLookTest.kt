package com.aurora.music.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.geometry.Size
import com.aurora.music.R
import com.aurora.music.data.LyricLine
import com.aurora.music.data.Lyrics
import com.aurora.music.data.LyricsAlign
import com.aurora.music.data.LyricsFont
import com.aurora.music.data.LyricsSync
import com.aurora.music.data.UiPrefs
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.player.LyricsPane
import com.aurora.music.ui.screens.player.openLyricsFace
import com.aurora.music.ui.screens.settings.LyricsSettingsScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LyricsLookTest {
    private val persian = Lyrics(listOf("شهر زیر پای ما زمزمه می‌کند،", "امشب با هم می‌خوانیم!", "تا روشنی صبح", "oh baby, stay", "دوباره می‌شکفیم")
        .mapIndexed { i, line -> LyricLine(i * 30, line) }, synced = true, source = "LRCLIB")
    private val font = File("../app/src/main/res/font/chivo_mono.ttf")

    private fun DesktopContainer.addFont(name: String) = font.inputStream().use { lyricsFonts.add(name, it) { file -> openLyricsFace(file) != null } }

    private fun lyrics(name: String, prefs: UiPrefs, words: Lyrics = PlayerFixtures.lyrics, ownFont: Boolean = false): Image {
        val content: @Composable () -> Unit = {
            if (ownFont) LocalDesktopContainer.current.addFont("My Font.ttf")
            Box(Modifier.fillMaxSize()) {
                LyricsPane(PlayerFixtures.playing.copy(current = PlayerFixtures.queue[1].copy(artworkUrl = "")), {}, Modifier.fillMaxSize(), compact = false,
                    loadLyrics = { words }, loadMeanings = { null })
            }
        }
        // line by line, so the whole sung line is bright
        return PlayerScene("lyrics-look-$name", 900, 700, prefs.copy(lyricsSync = LyricsSync.LINE), content).use { scene -> scene.frames(20, 40); scene.shot() }
    }

    // the bright ink of the sung line, as the empty room on its left and right
    private fun Image.room(): Pair<Int, Int> {
        val bitmap = Bitmap.makeFromImage(this)
        var from = width
        var to = 0
        for (y in 100 until 330) for (x in 0 until width) {
            val c = bitmap.getColor(x, y)
            if ((c shr 16 and 255) > 215 && (c shr 8 and 255) > 215 && (c and 255) > 215) { from = minOf(from, x); to = maxOf(to, x) }
        }
        assertTrue("no lyrics drawn", to > from)
        return from to width - to
    }

    @Test fun linesGoWhereTheSettingSays() {
        val (left, open) = lyrics("auto", UiPrefs()).room()
        assertTrue("$left $open", left < 60 && open > 150)
        val (openRight, right) = lyrics("right", UiPrefs(lyricsAlign = LyricsAlign.RIGHT)).room()
        assertTrue("$openRight $right", right < 60 && openRight > 150)
        val (a, b) = lyrics("center", UiPrefs(lyricsAlign = LyricsAlign.CENTER)).room()
        assertTrue("$a $b", kotlin.math.abs(a - b) < 40 && a > 60)
    }

    @Test fun aSongThatReadsFromTheRightStartsThere() {
        val (open, right) = lyrics("persian", UiPrefs(), persian).room()
        assertTrue("$open $right", right < 60 && open > 150)
        val (left, _) = lyrics("persian-left", UiPrefs(lyricsAlign = LyricsAlign.LEFT), persian).room()
        assertTrue("$left", left < 60)
    }

    @Test fun anOwnFontIsDrawnAndAMissingOneFallsBack() {
        val usual = lyrics("font-app", UiPrefs()).room()
        assertEquals(usual, lyrics("font-missing", UiPrefs(lyricsFont = LyricsFont.own("Gone.ttf"))).room())
        val own = lyrics("font-own", UiPrefs(lyricsFont = LyricsFont.own("My Font.ttf")), ownFont = true).room()
        assertTrue("$usual $own", own.second != usual.second)
        lyrics("font-serif", UiPrefs(lyricsFont = LyricsFont.SERIF))
        lyrics("font-own-persian", UiPrefs(lyricsFont = LyricsFont.own("My Font.ttf")), persian, ownFont = true)
    }

    @Test fun aFileThatOnlyLooksLikeAFontIsRefused() {
        val fake = File.createTempFile("fake", ".ttf").apply { deleteOnExit(); writeBytes(byteArrayOf(0, 1, 0, 0) + ByteArray(400) { 9 }) }
        assertNull(openLyricsFace(fake))
        assertNotNull(openLyricsFace(font))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun theSettingsPageStoresTheChoice() = AccountEnvironment { addFont("My Font.ttf") }.use { environment ->
        fun prefs() = runBlocking { environment.container.settingsStore.uiPrefs.first() }
        runSkikoComposeUiTest(size = Size(900f, 1500f)) {
            setContent { environment.Content { LyricsSettingsScreen(PaddingValues()) {} } }
            fun press(what: SemanticsMatcher) {
                onNode(hasScrollToNodeAction()).performScrollToNode(what)
                onNode(what).performClick()
            }
            press(hasText(appString(R.string.lyrics_align_center)) and hasClickAction())
            waitUntil(timeoutMillis = 5_000) { prefs().lyricsAlign == LyricsAlign.CENTER }
            press(hasText("My Font") and hasClickAction())
            waitUntil(timeoutMillis = 5_000) { prefs().lyricsFont == LyricsFont.own("My Font.ttf") }
            press(hasContentDescription(appString(R.string.text_remove_e96390) + " My Font"))
            waitUntil(timeoutMillis = 5_000) { prefs().lyricsFont == LyricsFont.APP && environment.container.lyricsFonts.names.value.isEmpty() }
        }
        val shot = PlayerScene("lyrics-look-settings", 760, 1300, UiPrefs(lyricsAlign = LyricsAlign.AUTO)) {
            LocalDesktopContainer.current.addFont("My Font.ttf")
            LyricsSettingsScreen(PaddingValues()) {}
        }.use { it.shot() }
        assertEquals(760, shot.width)
    }
}
