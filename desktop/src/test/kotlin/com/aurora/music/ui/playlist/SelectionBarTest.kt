package com.aurora.music.ui.playlist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import com.aurora.music.R
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.theme.AuroraTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SelectionBarTest {
    private val done = mutableListOf<String>()
    private val songs = Samples.songs.take(3)
    private val list = SelectableSongs().apply {
        songs = this@SelectionBarTest.songs
        all = songs + songs[0]
        remove = { songs, _ -> done += "remove ${songs.ids()}" }
    }
    private val controller = SelectionController(SongSelecting(), SelectionActions({ done += "next ${it.ids()}" }, { done += "queue ${it.ids()}" }, { null }, {}, listOf(
        SelectionOffer(Icons.Filled.Download, R.string.text_download_a479c9, { it.id == "s1" || it.id == "s2" }) { songs, _ -> done += "download ${songs.ids()}" },
        SelectionOffer(Icons.Filled.DownloadDone, R.string.text_remove_downloads_cbe8be, { it.id == "s0" }, asks = true) { songs, _ -> done += "undownload ${songs.ids()}" },
    )))

    @After fun reset() = AppStrings.setLocale("")

    private fun List<Song>.ids() = joinToString("") { it.id }

    private fun bar(width: Float, body: SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest(size = Size(width, 480f)) {
        setContent {
            AuroraTheme(UiPrefs()) {
                Box(Modifier.fillMaxSize()) {
                    SelectionBar(controller, Modifier.align(Alignment.BottomCenter))
                    SelectionDialogs(controller)
                }
            }
        }
        songs.forEach { controller.selecting.toggle(list, it) }
        waitForIdle()
        body()
        controller.selecting.clear()
    }

    private val actions = listOf(R.string.track_playlists_add, R.string.text_play_next_40d33c, R.string.text_add_to_queue_69b498, R.string.selection_remove)

    @Test fun everyWordInTheBarIsReadInFull() {
        for (tag in listOf("en", "de", "fr", "pl", "ru", "tr", "ja", "ar")) for (width in listOf(360f, 760f, 850f, 924f)) {
            AppStrings.setLocale(tag)
            bar(width) {
                val texts = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().map { node ->
                    mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
                }
                assertTrue(texts.isNotEmpty())
                // for a plain text hasVisualOverflow goes by the room there was, not by the room it took
                texts.forEach { assertTrue("$tag at $width: ${it.layoutInput.text}", it.multiParagraph.maxIntrinsicWidth <= it.size.width + 0.5f) }
                // every action has its name on it, or all of them are icons and behind the three dots
                val named = actions.count { onAllNodes(hasClickAction() and hasText(appString(it))).fetchSemanticsNodes().isNotEmpty() }
                assertTrue("$tag at $width: $named", named == actions.size || named == 0)
                if (named == 0) {
                    listOf(R.string.track_playlists_add, R.string.selection_remove).forEach { onNodeWithContentDescription(appString(it)).assertIsDisplayed() }
                    onNodeWithContentDescription(appString(R.string.text_more_4bab2d)).performClick()
                    listOf(R.string.text_play_next_40d33c, R.string.text_add_to_queue_69b498).forEach { onNodeWithText(appString(it)).assertIsDisplayed() }
                } else if (tag == "en") assertTrue("$width", width > 800)
            }
        }
    }

    @Test fun downloadsAreBehindTheThreeDots() = bar(924f) {
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Download").performClick()
        assertEquals(listOf("download s1s2"), done)
        assertFalse(controller.selecting.active)
        songs.forEach { controller.selecting.toggle(list, it) }
        waitForIdle()
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Remove Downloads").performClick()
        assertEquals("asked about first", 1, done.size)
        onNodeWithText("1 track").assertIsDisplayed()
        onNodeWithText("Remove").performClick()
        assertEquals("undownload s0", done.last())
        // nothing more to offer for a song that has neither
        controller.selecting.toggle(list, songs[0].copy(id = "other"))
        waitForIdle()
        onNodeWithContentDescription("More").assertDoesNotExist()
    }

    @Test fun removingNamesTheCopiesToo() = bar(924f) {
        onNodeWithText("Remove From Playlist").performClick()
        onNodeWithText("Remove 4 tracks?").assertIsDisplayed()
        onNodeWithText("This includes every copy of a song that is in the playlist more than once.").assertIsDisplayed()
        onNodeWithText("Cancel").performClick()
        assertTrue(done.isEmpty())
        controller.selecting.toggle(list, songs[0])
        waitForIdle()
        onNodeWithText("Remove From Playlist").performClick()
        onNodeWithText("Remove 2 tracks?").assertIsDisplayed()
        onNodeWithText("This includes every copy of a song that is in the playlist more than once.").assertDoesNotExist()
        onNode(hasClickAction() and hasText("Remove")).performClick()
        assertEquals(listOf("remove s1s2"), done)
    }

    @Test fun halfAListIsNotPlayed() = bar(924f) {
        list.fetchAll = { awaitCancellation() }
        controller.selecting.selectAll()
        waitForIdle()
        for (name in listOf("Play Next", "Add To Queue")) onNodeWithText(name).performClick()
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Download").assertDoesNotExist()
        assertTrue(done.isEmpty())
        // the button that started it also stops it
        onNodeWithContentDescription("Select All").performClick()
        onNodeWithText("Play Next").performClick()
        assertEquals(listOf("next s0s1s2"), done)
    }
}
