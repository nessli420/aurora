package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.foryou.MIX_KIND
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.explore.LocalDigList
import com.aurora.music.ui.explore.LocalRelatedList
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.viewmodel.DetailUiState
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DetailMenuTest {
    // without a server a deletion fails, which says that it was asked for
    private val done = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val failed = appString(R.string.playlist_delete_failed)
    private var visible = emptyList<String>()

    private fun playlist(kind: String = "playlist", test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        val sample = Samples.playlistDetail
        val songs = List(30) { i -> Samples.songs[i % Samples.songs.size].copy(id = "track-$i", title = "Track $i") }
        val state = DetailUiState(loading = false, data = sample.copy(info = sample.info.copy(title = "Late Night Drive", typeLabel = "Playlist", songCount = songs.size), tracks = songs))
        runSkikoComposeUiTest(size = Size(1180f, 900f)) {
            setContent {
                environment.Content { WithMenus(done) { CompositionLocalProvider(LocalDigList provides { done += "dig ${it.kind} ${it.id} ${it.title}" }, LocalRelatedList provides { done += "explore ${it.kind} ${it.id} ${it.title}" }) {
                    DetailScreen(
                        contentPadding = PaddingValues(), state = state, likedIds = emptySet(), currentSongId = "", isPlaying = false, itemKind = kind,
                        onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = { error("one song at a time") },
                        onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, isItemLiked = false, onToggleItemLike = {},
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                        collectionKey = "$kind:p2",
                        onVisibleSongs = { songs -> visible = songs.map { it.id } },
                    )
                } } }
            }
            test()
        }
    }

    private fun ComposeUiTest.choose(item: String) {
        onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
        onNodeWithText(item).performClick()
        waitForIdle()
    }

    @Test fun deletingFromThePageAsksForThePlaylistByNameFirst() = playlist {
        val question = appString(R.string.text_delete_137cdc, "Late Night Drive")
        choose(appString(R.string.text_delete_playlist_b55b18))
        onNodeWithText(question).assertExists()
        assertEquals(emptyList<String>(), done.toList())
        onNodeWithText(appString(R.string.text_cancel_77dfd2)).performClick()
        waitForIdle()
        onAllNodesWithText(question).assertCountEquals(0)
        assertEquals(emptyList<String>(), done.toList())
        choose(appString(R.string.text_delete_playlist_b55b18))
        onNodeWithText(appString(R.string.text_delete_f6fdbe)).performClick()
        waitUntil(timeoutMillis = 10_000) { done.isNotEmpty() }
        assertEquals(listOf(failed), done.toList())
    }

    @Test fun thePagesSongsAreAskedAboutForLikesFromOtherAccounts() = playlist {
        waitForIdle()
        assertEquals(List(30) { "track-$it" }, visible)
    }

    @Test fun aPageCanBeExploredAndDugFromItsButtonAndMenu() {
        for (kind in listOf("playlist", MIX_KIND, "album", "artist")) {
            done.clear()
            playlist(kind) {
                for ((label, asked) in listOf(R.string.discovery_explore to "explore", R.string.dig_title to "dig")) {
                    onNodeWithContentDescription(appString(R.string.discovery_explore)).performClick()
                    onNodeWithText(appString(label)).performClick()
                    waitForIdle()
                    choose(appString(label))
                    assertEquals(List(2) { "$asked $kind p2 Late Night Drive" }, done.toList())
                    done.clear()
                }
            }
        }
    }

    @Test fun addingAllToTheQueueIsOneRequestForTheWholeList() = playlist {
        choose(appString(R.string.text_add_all_to_queue_6cb104))
        waitUntil(timeoutMillis = 10_000) { done.isNotEmpty() }
        assertEquals("queue 30", done.first())
    }
}
