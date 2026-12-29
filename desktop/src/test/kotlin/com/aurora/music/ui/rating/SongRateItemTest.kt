package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.SongRatings
import com.aurora.music.desktop.audio.decode.TestAssets
import com.aurora.music.desktop.audio.decode.taggedFlac
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.ui.auth.AccountEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalTestApi::class)
class SongRateItemTest {
    @get:Rule val temp = TemporaryFolder()

    private val one = "11111111-1111-4111-8111-111111111111"
    private val two = "22222222-2222-4222-8222-222222222222"
    private val rate = appString(R.string.rate_menu_rate)
    // the ids the songs were looked up by
    private val asked = CopyOnWriteArrayList<String>()
    private val opened = mutableListOf<RateRequest>()
    private var songs by mutableStateOf(emptyList<Song>())
    private var connected by mutableStateOf(true)
    private val ratings = object : SongRatings by MenuRatings() {
        override fun known(subject: RatingSubject) = null
        override suspend fun find(subject: RatingSubject): RatingMatch { asked += subject.mbid; return RatingMatch.Missing }
    }

    private fun flac(vararg more: String, into: File = temp.newFile("${System.nanoTime()}.flac")) =
        into.apply { writeBytes(taggedFlac(TestAssets.file("lowbits-24.flac").readBytes(), listOf("TITLE=Interlude", *more), ByteArray(0))) }

    private fun song(file: File, seconds: Int = 60) = Song("7", "Interlude", "Mara Quinn", "Low Winter Sun", "", seconds, streamUrl = file.toURI().toString(), path = file.path)

    private fun menu(test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        runSkikoComposeUiTest {
            setContent {
                environment.Content {
                    CompositionLocalProvider(LocalSongRatings provides ratings, LocalRate provides { request: RateRequest -> opened += request; Unit }.takeIf { connected }) {
                        // as wide as its widest row, like a menu
                        Column(Modifier.width(IntrinsicSize.Max)) { songs.forEach { SongRateItem(it) {} } }
                    }
                }
            }
            test()
        }
    }

    @Test fun songsOfTheSameNameAreEachLookedUpByTheIdInTheirOwnFile() = menu {
        // both even have the same length, so only their files tell them apart
        songs = listOf(song(flac("MUSICBRAINZ_TRACKID=$one")))
        waitUntil(timeoutMillis = 10_000) { asked.size == 1 }
        songs = listOf(song(flac("MUSICBRAINZ_TRACKID=$two")))
        waitUntil(timeoutMillis = 10_000) { asked.size == 2 }
        assertEquals(listOf(one, two), asked)
        onNodeWithText(rate).performClick()
        assertEquals("the sheet asks for the same one", two, opened.single().song!!.mbid)
    }

    @Test fun aSongWithoutAFileOrWithTheIdOfItsServerIsAskedForAsItIs() = menu {
        songs = listOf(song(File("Mara Quinn/01.flac")).copy(streamUrl = "https://server/stream?id=7"), song(flac("MUSICBRAINZ_TRACKID=$one")).copy(mbid = two))
        waitUntil(timeoutMillis = 10_000) { asked.size == 2 }
        assertEquals(setOf("", two), asked.toSet())
    }

    @Test fun aFileThatGetsItsIdLaterIsReadAgain() = menu {
        val file = flac()
        songs = listOf(song(file))
        waitUntil(timeoutMillis = 10_000) { asked.size == 1 }
        songs = emptyList()
        waitForIdle()
        flac("MUSICBRAINZ_TRACKID=$one", into = file)
        songs = listOf(song(file))
        waitUntil(timeoutMillis = 10_000) { asked.size == 2 }
        assertEquals(listOf("", one), asked)
    }

    // or the click would open the sheet of whatever else has that name
    @Test fun nothingIsAskedOrOpenedBeforeTheFileWasRead() = menu {
        val done = CountDownLatch(1)
        val busy = CoroutineScope(Job() + Dispatchers.IO)
        val held = CountDownLatch(IO_THREADS)
        repeat(IO_THREADS) { busy.launch { held.countDown(); done.await(20, TimeUnit.SECONDS) } }
        held.await(20, TimeUnit.SECONDS)
        val wide: Float
        try {
            songs = listOf(song(flac("MUSICBRAINZ_TRACKID=$one")))
            waitForIdle()
            onNodeWithText(rate).assertIsNotEnabled().performClick()
            assertEquals(emptyList<Any>(), asked + opened)
            wide = onNodeWithText(rate).fetchSemanticsNode().boundsInRoot.width
        } finally {
            done.countDown()
            busy.cancel()
        }
        waitUntil(timeoutMillis = 10_000) { asked.size == 1 }
        assertEquals(one, asked.single())
        assertEquals("the menu keeps its width", wide, onNodeWithText(rate).assertIsEnabled().fetchSemanticsNode().boundsInRoot.width)
    }

    @Test fun signedOutThereIsNoRow() = menu {
        connected = false
        songs = listOf(song(flac("MUSICBRAINZ_TRACKID=$one")))
        waitForIdle()
        assertEquals(0, onAllNodesWithText(rate).fetchSemanticsNodes().size)
    }

    private companion object { val IO_THREADS = maxOf(64, Runtime.getRuntime().availableProcessors()) }
}
