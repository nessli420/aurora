package com.aurora.music.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.CommentDraft
import com.aurora.music.data.CommentFeed
import com.aurora.music.data.CommentTarget
import com.aurora.music.data.ServerType
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.playing.CommentWriter
import com.aurora.music.ui.screens.player.CommentsSheet
import com.aurora.music.ui.screens.player.TrackComments
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CommentWritingTest {
    private val first = PlayerFixtures.queue[1]
    private val next = PlayerFixtures.queue[2]
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val writer = CommentWriter(scope)
    private val sent = mutableListOf<Pair<CommentTarget, String>>()
    private val at = CommentTarget(first, ServerType.SOUNDCLOUD, 64_000)
    private var song by mutableStateOf(first)
    private var positionSec by mutableStateOf(64f)

    @Test fun whatCouldNotBePostedStaysForAnotherTry() {
        writer.write("lovely", at)
        val answer = CompletableDeferred<Boolean>()
        writer.post { _, _ -> answer.await() }
        assertTrue(writer.draft.sending)
        // closing the sheet neither stops nor drops it
        writer.closed()
        answer.complete(false)
        assertEquals(CommentDraft("lovely", at, failed = true), writer.draft)
        writer.closed()
        assertEquals("lovely", writer.draft.text)
        writer.post { target, text -> sent.add(target to text) }
        assertEquals(listOf(at to "lovely"), sent)
        assertEquals(CommentDraft(), writer.draft)
    }

    @Test fun oneThatWasNeverSentGoesWithTheSheet() {
        writer.write("lovely", at)
        writer.closed()
        assertEquals(CommentDraft(), writer.draft)
    }

    @Test fun anErrorOnTheWayCountsAsNotPosted() {
        writer.write("lovely", at)
        writer.post { _, _ -> CompletableDeferred<Boolean>().await() }
        scope.cancel()
        assertEquals(CommentDraft("lovely", at, failed = true), writer.draft)
    }

    private fun sheet(sources: (Song) -> List<ServerType> = { listOf(ServerType.SOUNDCLOUD) }, test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest(size = Size(1180f, 900f)) {
            setContent {
                environment.Content {
                    val comments = remember(song.id) {
                        TrackComments().apply {
                            this.sources = sources(song)
                            postable = this.sources.toSet()
                            feeds = this.sources.associateWith { CommentFeed(loaded = true) }
                            checked = true
                            post = { target, text -> sent.add(target to text) }
                        }
                    }
                    CommentsSheet(song, comments, writer, Color.Red, positionSec, 214, null, onSeek = {}, onDismiss = {})
                }
            }
            test()
        }
    }

    private val post = appString(R.string.comment_post)

    @Test fun aHalfWrittenCommentOutlivesTheSongAndIsPostedToIt() = sheet {
        onNode(hasSetTextAction()).performTextInput("love")
        runOnIdle { positionSec = 70f }
        onNode(hasSetTextAction()).performTextInput("ly")
        runOnIdle { song = next; positionSec = 0f }
        onNodeWithText("lovely").assertExists()
        onNodeWithText("Midnight Bloom · SoundCloud").assertExists()
        onNodeWithText(post).performClick()
        waitForIdle()
        assertEquals(listOf(at to "lovely"), sent)
        // the next one is for the song that plays
        onNodeWithText("Midnight Bloom · SoundCloud").assertDoesNotExist()
        onNodeWithText(post).assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextInput("me too")
        onNodeWithText(post).performClick()
        waitForIdle()
        assertEquals(CommentTarget(next, ServerType.SOUNDCLOUD, 0) to "me too", sent.last())
    }

    @Test fun aSongWithoutCommentsStillLetsYouFinishTheLastOne() = sheet({ if (it == first) listOf(ServerType.SOUNDCLOUD) else emptyList() }) {
        onNode(hasSetTextAction()).performTextInput("lovely")
        runOnIdle { song = next }
        onNodeWithText(appString(R.string.comments_none)).assertExists()
        onNodeWithText(post).performClick()
        waitForIdle()
        assertEquals(listOf(at to "lovely"), sent)
        onNode(hasSetTextAction()).assertDoesNotExist()
    }
}
