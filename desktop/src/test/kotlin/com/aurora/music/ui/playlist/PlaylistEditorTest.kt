package com.aurora.music.ui.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.aurora.music.R
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.data.CoverHome
import com.aurora.music.data.CoverImage
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ServerType
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.ui.collection.testMenus
import com.aurora.music.ui.components.readCover
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.WindowLayout
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.uxaudit.AuditScene
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class PlaylistEditorTest {
    private val dir = Files.createTempDirectory("aurora-cover-").toFile()
    @After fun reset() { AppStrings.setLocale(""); dir.deleteRecursively() }

    private fun picture(width: Int, height: Int, name: String = "a.png", paint: java.awt.Graphics2D.() -> Unit): File = File(dir, name).also { file ->
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply { paint(); dispose() }
        ImageIO.write(image, "png", file)
    }

    private fun sunset(name: String = "sunset.png", from: Color = Color(0xE8, 0x6A, 0x4B), to: Color = Color(0x2B, 0x1E, 0x4F)) = picture(900, 900, name) {
        paint = GradientPaint(0f, 0f, from, 500f, 900f, to); fillRect(0, 0, 900, 900)
        color = Color(255, 228, 190); fillOval(300, 250, 300, 300)
    }

    private val details = PlaylistDetails("p", "Late drives", "For the way home")
    private val saves = mutableListOf<Triple<String, String, CoverChange?>>()
    private var closed = 0

    private fun editor(width: Float = 900f, height: Float = 760f, home: CoverHome? = CoverHome(), playlist: PlaylistDetails = details, prefs: UiPrefs = UiPrefs(),
                       density: Float = 1f, fontScale: Float = 1f, read: suspend () -> CoverImage = { readCover(sunset()) }, answer: EditProblem? = null,
                       body: SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(width, height)) {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale), LocalWindowLayout provides WindowLayout((width / density).toInt(), (height / density).toInt())) {
                AuroraTheme(prefs) { CompositionLocalProvider(LocalUiPrefs provides prefs) { PartLook(AppPart.OTHER) {
                    Surface(Modifier.fillMaxSize()) {
                        Box {
                            if (closed == 0) PlaylistEditor(playlist, { home }, { name, text, cover -> saves += Triple(name, text, cover); answer }, { closed++ },
                                picker = { onPicked -> { onPicked(read) } })
                        }
                    }
                } } }
            }
        }
        waitForIdle()
        body()
    }

    private fun SkikoComposeUiTest.tap(text: Int, vararg args: Any) { onNodeWithText(appString(text, *args)).performScrollTo().performClick(); waitForIdle() }
    private fun SkikoComposeUiTest.shows(text: String) = onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun SkikoComposeUiTest.pick(button: Int = R.string.playlist_cover_add) {
        tap(button)
        waitUntil(timeoutMillis = 10_000) { shows(appString(R.string.text_undo_39fc72)) }
    }

    @Test fun aPickedCoverIsSavedWithTheWordsAndClosesTheEditor() = editor {
        assertTrue(shows(appString(R.string.playlist_cover_here)))
        assertFalse(shows(appString(R.string.text_remove_e96390)))
        pick()
        onNodeWithText("Late drives").performTextReplacement("  Night drives ")
        tap(R.string.text_save_efc007)
        val (name, text, cover) = saves.single()
        assertEquals("Night drives" to "For the way home", name to text)
        assertNotNull(cover!!.image)
        assertEquals(1, closed)
    }

    @Test fun theNameHasTheKeyboardAndEnterSaves() = editor {
        onNodeWithText("Late drives").assertIsFocused().performImeAction()
        waitForIdle()
        assertEquals("Late drives", saves.single().first)
        assertEquals(1, closed)
    }

    @Test fun undoAndRemoveLeaveTheRightChange() {
        val worn = PlaylistDetails("p", "Late drives", "", sunset().toURI().toString())
        editor(playlist = worn, home = CoverHome(removable = true)) {
            pick(R.string.playlist_cover_change)
            tap(R.string.text_undo_39fc72)
            tap(R.string.text_save_efc007)
            assertNull("nothing about the cover changed", saves.single().third)
        }
        closed = 0
        editor(playlist = worn, home = CoverHome(removable = true)) {
            onNodeWithContentDescription(appString(R.string.playlist_cover_remove)).performScrollTo().performClick()
            waitForIdle()
            tap(R.string.text_save_efc007)
            assertNull(saves.last().third!!.image)
        }
    }

    @Test fun aRefusedCoverSaysWhyAndKeepsTheEditorOpen() {
        for ((home, words) in listOf(CoverHome() to appString(R.string.playlist_cover_failed_here), CoverHome(ServerType.YOUTUBE_MUSIC) to appString(R.string.playlist_cover_failed_youtube),
            CoverHome(ServerType.APPLE_MUSIC, stays = true) to appString(R.string.playlist_cover_failed_here),
            CoverHome(ServerType.SPOTIFY) to appString(R.string.playlist_cover_failed, "Spotify"))) editor(home = home, answer = EditProblem.COVER) {
            pick()
            tap(R.string.text_save_efc007)
            assertTrue(words, shows(words))
            assertEquals(0, closed)
            onNodeWithText(appString(R.string.text_save_efc007)).assertIsEnabled()
        }
        editor(read = { readCover(File(dir, "broken.png").apply { writeText("no picture") }) }) {
            tap(R.string.playlist_cover_add)
            waitUntil(timeoutMillis = 10_000) { shows(appString(R.string.text_cannot_read_this_image_9a45ce)) }
        }
    }

    @Test fun eachPlaceForACoverSaysSoAndNoPlaceOffersNone() {
        for ((home, words) in listOf(CoverHome(ServerType.SPOTIFY) to appString(R.string.playlist_cover_service, "Spotify"),
            CoverHome(ServerType.APPLE_MUSIC, stays = true) to appString(R.string.playlist_cover_kept, "Apple Music"))) editor(home = home) { assertTrue(words, shows(words)) }
        editor(home = null) {
            assertFalse(shows(appString(R.string.playlist_cover_add)))
            onNodeWithText("Late drives").performTextReplacement(" ")
            waitForIdle()
            onNodeWithText(appString(R.string.text_save_efc007)).assertIsNotEnabled()
        }
    }

    @Test fun everyLanguageFitsOnASmallPhoneAndInAWindow() {
        for (tag in listOf("en", "de", "fr", "pl", "ru", "tr", "ja", "ar")) for ((width, scale) in listOf(320f to 1.3f, 360f to 1f, 900f to 1f)) {
            AppStrings.setLocale(tag)
            editor(width, 740f, CoverHome(ServerType.YOUTUBE_MUSIC, removable = true), fontScale = scale, answer = EditProblem.COVER) {
                tap(R.string.text_save_efc007)
                val cut = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
                    val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.singleOrNull()
                    layout?.takeIf { l -> (0 until l.lineCount).any(l::isLineEllipsized) || l.size.width > width }?.layoutInput?.text?.text
                }
                assertEquals("$tag at $width", emptyList<String>(), cut)
                onNodeWithContentDescription(appString(R.string.playlist_cover_remove)).performScrollTo()
                onNodeWithText(appString(R.string.text_save_efc007)).performScrollTo().assertIsEnabled()
            }
        }
    }

    @Test fun aPictureBecomesASquareJpegFromItsMiddle() = runBlocking {
        val wide = readCover(picture(1600, 800) { color = Color.RED; fillRect(0, 0, 1600, 800); color = Color.BLUE; fillRect(400, 0, 800, 800) })
        val read = ImageIO.read(wide.jpeg.inputStream())
        assertEquals(800 to 800, read.width to read.height)
        for (x in listOf(5, 400, 794)) assertTrue("blue at $x", Color(read.getRGB(x, 400)).let { it.blue > 200 && it.red < 60 })
        val small = ImageIO.read(readCover(picture(90, 90) {}).jpeg.inputStream())
        assertEquals(CoverImage.MIN_EDGE, small.width)
        assertTrue("see-through parts turn white", Color(small.getRGB(100, 100)).let { it.red > 250 && it.green > 250 && it.blue > 250 })
        val noise = readCover(picture(2400, 1800) { val r = java.util.Random(1); for (x in 0 until 2400 step 2) for (y in 0 until 1800 step 2) { color = Color(r.nextInt(0xFFFFFF)); fillRect(x, y, 2, 2) } })
        assertTrue(noise.jpeg.size <= CoverImage.MAX_BYTES)
    }

    @Test fun savingFromTheMenuKeepsTheCoverWithThePlaylist() {
        AuditScene("playlist-cover", 1200, 800) {}.use { scene ->
            val repository = scene.container.repository
            val menus = testMenus(scene.container)
            runBlocking {
                val playlist = repository.allPlaylists().first { it.id.startsWith("local-pl-") }
                val was = PlaylistDetails(playlist.id, playlist.title, "")
                assertNull(menus.edit(was, playlist.title, "", CoverChange(readCover(sunset()))))
                val worn = repository.allPlaylists().first { it.id == playlist.id }
                assertTrue(worn.coverUrl, worn.coverUrl.startsWith("file:") && "playlist_covers" in worn.coverUrl)
                assertEquals(playlist.title, worn.title)
                assertEquals(worn.coverUrl, repository.detail("playlist", playlist.id)!!.info.artUrl)
                assertNull(menus.edit(was, "Renamed", "", CoverChange(null)))
                val bare = repository.allPlaylists().first { it.id == playlist.id }
                assertEquals("Renamed" to playlist.coverUrl, bare.title to bare.coverUrl)
                assertNull("a name put back after a save counts as a change", menus.edit(was, playlist.title, "", null))
                assertEquals(playlist.title, repository.allPlaylists().first { it.id == playlist.id }.title)
            }
        }
    }

    // the whole app with a cover of its own on a playlist
    @Test fun appShots() {
        if (System.getenv("AURORA_SHOTS") == null) return
        AuditScene("cover", 1208, 900).use { scene ->
            val repository = scene.container.repository
            val playlist = runBlocking { repository.allPlaylists().first { it.id.startsWith("local-pl-") }.also { repository.setPlaylistCover(it.id, readCover(sunset())) } }
            scene.settle(1_500)
            scene.shot("home")
            scene.navigate(com.aurora.music.navigation.Routes.detail("playlist", playlist.id), com.aurora.music.navigation.Routes.DETAIL)
            scene.shot("page")
            scene.click(1164f, 40f)
            scene.shot("menu")
            scene.click(1100f, 624f)
            scene.shot("editor")
        }
    }

    // pictures for a look by eye, only when asked for
    @Test fun shots() {
        val out = System.getenv("AURORA_SHOTS")?.let(::File)?.apply { mkdirs() } ?: return
        val art = sunset().toURI().toString()
        val worn = PlaylistDetails("p", "Late drives", "For the way home, windows down.", art)
        fun shot(name: String, width: Float, height: Float, prefs: UiPrefs, home: CoverHome, playlist: PlaylistDetails = worn, scale: Float = 1f, answer: EditProblem? = null, act: SkikoComposeUiTest.() -> Unit = {}) =
            editor(width, height, home, playlist, prefs, density = scale, answer = answer, read = { readCover(sunset("other.png", Color(0x7F, 0xD1, 0xC2), Color(0x12, 0x35, 0x4A))) }) {
                act()
                mainClock.advanceTimeBy(1_500)
                waitForIdle()
                Thread.sleep(400)
                waitForIdle()
                ImageIO.write(captureToImage().toAwtImage(), "png", File(out, "$name.png"))
                closed = 0
            }
        val service = CoverHome(ServerType.SPOTIFY, removable = true)
        val themes = listOf("aurora" to ThemeStyle.AURORA, "glass" to ThemeStyle.GLASS, "retro" to ThemeStyle.RETRO, "aero" to ThemeStyle.AERO, "paper" to ThemeStyle.PAPER)
        for ((name, theme) in themes) shot("desktop-$name", 1100f, 760f, UiPrefs(themeStyle = theme), service)
        for ((name, layout) in listOf("spotlight" to PageLayout.SPOTLIGHT, "console" to PageLayout.CONSOLE, "drift" to PageLayout.DRIFT, "cover" to PageLayout.COVER))
            shot("desktop-look-$name", 1100f, 760f, UiPrefs(otherStyle = layout), service)
        shot("desktop-bare", 1100f, 760f, UiPrefs(), CoverHome(), details)
        shot("desktop-apple", 1100f, 760f, UiPrefs(themeMode = ThemeMode.LIGHT), CoverHome(ServerType.APPLE_MUSIC, stays = true), details)
        shot("phone-light", 824f, 1600f, UiPrefs(themeMode = ThemeMode.LIGHT), service, scale = 2f)
        shot("desktop-failed", 1100f, 760f, UiPrefs(), CoverHome(ServerType.YOUTUBE_MUSIC), worn, answer = EditProblem.COVER) { pick(R.string.playlist_cover_change); tap(R.string.text_save_efc007) }
        shot("phone", 824f, 1600f, UiPrefs(), service, scale = 2f)
        shot("phone-picked", 824f, 1600f, UiPrefs(), CoverHome(), details, scale = 2f) { pick() }
    }
}
