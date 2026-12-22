package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.TrackSortOrder
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.viewmodel.DetailUiState
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DetailMenuTest {
    private var deletes = 0
    private val queued = mutableListOf<TrackSortOrder>()
    private var visible = emptyList<String>()

    private fun playlist(test: ComposeUiTest.() -> Unit) = AccountEnvironment().use { environment ->
        val sample = Samples.playlistDetail
        val songs = List(30) { i -> Samples.songs[i % Samples.songs.size].copy(id = "track-$i", title = "Track $i") }
        val state = DetailUiState(loading = false, data = sample.copy(info = sample.info.copy(title = "Late Night Drive", typeLabel = "Playlist", songCount = songs.size), tracks = songs))
        runSkikoComposeUiTest(size = Size(1180f, 900f)) {
            setContent {
                environment.Content {
                    DetailScreen(
                        contentPadding = PaddingValues(), state = state, likedIds = emptySet(), currentSongId = "", isPlaying = false, itemKind = "playlist",
                        onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = { error("one song at a time") }, onAddAllToQueue = { queued += it },
                        onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> }, isItemLiked = false, onToggleItemLike = {},
                        downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {}, onRemoveDownloads = {},
                        onEditPlaylist = { _, _ -> true }, onDeletePlaylist = { deletes++ }, collectionKey = "playlist:p2",
                        onVisibleSongs = { songs -> visible = songs.map { it.id } },
                    )
                }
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
        assertEquals(0, deletes)
        onNodeWithText(appString(R.string.text_cancel_77dfd2)).performClick()
        waitForIdle()
        onAllNodesWithText(question).assertCountEquals(0)
        assertEquals(0, deletes)
        choose(appString(R.string.text_delete_playlist_b55b18))
        onNodeWithText(appString(R.string.text_delete_f6fdbe)).performClick()
        waitForIdle()
        assertEquals(1, deletes)
    }

    @Test fun thePagesSongsAreAskedAboutForLikesFromOtherAccounts() = playlist {
        waitForIdle()
        assertEquals(List(30) { "track-$it" }, visible)
    }

    @Test fun addingAllToTheQueueIsOneRequestForTheWholeList() = playlist {
        choose(appString(R.string.text_add_all_to_queue_6cb104))
        assertEquals(listOf(TrackSortOrder()), queued)
    }
}
