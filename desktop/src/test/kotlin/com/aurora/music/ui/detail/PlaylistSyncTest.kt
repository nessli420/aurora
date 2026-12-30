package com.aurora.music.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.MERGE_NAMESPACE_SEP
import com.aurora.music.data.ORIGIN_MIX
import com.aurora.music.data.ServerType
import com.aurora.music.data.toSavedTrack
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.connect.ConnectTrustStore
import com.aurora.music.desktop.connect.TRUST
import com.aurora.music.desktop.connect.connectIdentity
import com.aurora.music.desktop.platform.WebCredentials
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.playback.network.endpoint.ControllerTrust
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.EndpointAdvertiser
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.PairedController
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.collection.WithMenus
import com.aurora.music.ui.copying.CopyAskDialog
import com.aurora.music.ui.copying.CopyNews
import com.aurora.music.ui.copying.CopyPage
import com.aurora.music.ui.copying.CopyPeers
import com.aurora.music.ui.copying.LocalPlaylistSync
import com.aurora.music.ui.copying.PlaylistSync
import com.aurora.music.ui.copying.PlaylistSyncHost
import com.aurora.music.ui.copying.TrustAskDialog
import com.aurora.music.ui.library.Samples
import com.aurora.music.ui.library.save
import com.aurora.music.ui.screens.detail.DetailScreen
import com.aurora.music.ui.screens.player.DeviceRow
import com.aurora.music.viewmodel.DetailUiState
import org.jetbrains.skia.Image
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import com.aurora.music.ui.components.readCover
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

// two whole apps with throwaway profiles, the second one with only its questions on screen
@OptIn(ExperimentalTestApi::class)
class PlaylistSyncTest {
    private val silent = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }
    private val songs = (1..3).map { Song("yt${MERGE_NAMESPACE_SEP}s$it", "Glass Harbor $it", "Nova Pilot", "", "", 200) }
    private val said = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val sync = appString(R.string.copy_sync)
    private val allow = appString(R.string.copy_allow)

    private fun AccountEnvironment.server(name: String) = EndpointServer(name, { connectIdentity(WebCredentials(File(root, "Local"), "aurora-connect")) },
        emptyList(), container.connectTrust::saveControllers, silent, { "127.0.0.1" }, "test", reachable = { emptyList() }, copy = container.deviceCopies.desk)

    private fun DesktopContainer.songs(id: String) = localStore.playlist(id)?.trackIds
    private fun DesktopContainer.takeOut(id: String, song: String) = localStore.removeTracks(id, listOf("yt$MERGE_NAMESPACE_SEP$song"))
    private fun SkikoComposeUiTest.shot(name: String) { waitForIdle(); Image.makeFromBitmap(captureToImage().asSkiaBitmap()).save("sync", name) }
    private fun SkikoComposeUiTest.sees(text: String) = waitUntil(timeoutMillis = 20_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aPlaylistGoesToTheOtherDeviceFromItsPageAndAsksOnlyUntilBothTrustEachOther() = AccountEnvironment().use { desk -> AccountEnvironment().use { phone ->
        val here = desk.container
        val there = phone.container
        val road = here.localStore.createPlaylist("Road").also { id -> here.localStore.addTracks(id, songs.map { it.id }, songs.map { it.toSavedTrack() }) }
        val mix = here.localStore.createPlaylist("Mix").also { here.localStore.setOrigin(it, ORIGIN_MIX) }
        val clouds = here.guestLikes.createPlaylist(ServerType.SOUNDCLOUD, "Clouds", songs)
        val servers = listOf(desk.server("Desk"), phone.server("Phone"))
        try {
            servers.first().start(port = 0)
            RendererClient(servers.last().start(port = 0)).use { it.pair("Desk", servers.last().beginPairing().code) }.let(here.connectTrust::saveRenderer)
            var settings by mutableStateOf(false)
            var shown by mutableStateOf(road)
            runSkikoComposeUiTest(size = Size(1180f, 1500f)) {
                setContent {
                    desk.Content {
                        val playlists = remember { PlaylistSync(here.deviceCopies) }
                        val changes by here.deviceCopies.trust.changes.collectAsState()
                        val peers = remember(changes) { CopyPeers(here.connectTrust.renderers(), emptyList(), false, null, {}, { null }, { _, _, _ -> }) }
                        val sample = Samples.playlistDetail
                        CompositionLocalProvider(LocalPlaylistSync provides playlists) {
                            if (settings) Column(Modifier.verticalScroll(rememberScrollState())) {
                                CopyPage(here.deviceCopies, peers) { icon, label, detail, selected, onClick -> DeviceRow(icon, label, detail, selected, onClick = onClick) }
                            } else WithMenus {
                                DetailScreen(
                                    contentPadding = PaddingValues(), likedIds = emptySet(), currentSongId = "", isPlaying = false, itemKind = "playlist",
                                    state = DetailUiState(loading = false, data = sample.copy(info = sample.info.copy(title = "Road", typeLabel = "Playlist"), tracks = songs)),
                                    onBack = {}, onPlayAll = { _, _ -> }, onShufflePlay = {}, onAddToQueue = {}, onPlayNext = {}, onToggleLike = {}, onOpenDetail = { _, _ -> },
                                    isItemLiked = false, onToggleItemLike = {}, downloadedIds = emptySet(), onDownload = {}, onRemoveDownload = {}, onDownloadAll = {},
                                    onRemoveDownloads = {}, collectionKey = "playlist:$shown",
                                )
                            }
                            PlaylistSyncHost(playlists, { peers }, { said += it }) { icon, label, detail, selected, onClick -> DeviceRow(icon, label, detail, selected, onClick = onClick) }
                        }
                        CopyAskDialog(there.deviceCopies.desk)
                        TrustAskDialog(there.deviceCopies.trust)
                        CopyNews(there.deviceCopies.desk) { said += "there: $it" }
                    }
                }
                waitUntil(timeoutMillis = 20_000) { onAllNodesWithContentDescription(sync).fetchSemanticsNodes().isNotEmpty() }
                shot("page")
                for (other in listOf(mix, clouds, "37i9dQZF1DX")) {
                    shown = other
                    waitForIdle()
                    Thread.sleep(500)
                    waitForIdle()
                    onAllNodesWithContentDescription(sync).assertCountEquals(0)
                }
                shot("page-mix")
                shown = road
                waitUntil(timeoutMillis = 20_000) { onAllNodesWithContentDescription(sync).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithContentDescription(sync).performClick()
                sees(allow)
                shot("asks")
                onNodeWithText(allow).performClick()
                waitUntil(timeoutMillis = 20_000) { said.isNotEmpty() }
                assertEquals(listOf(appString(R.string.copy_synced, "Road", "Phone")), said.toList())
                assertEquals(songs.map { it.id }, there.songs(road))
                sees(appString(R.string.text_done_e9b450))
                onNodeWithText(appString(R.string.text_done_e9b450)).performClick()
                onAllNodesWithText(sync).assertCountEquals(0)

                settings = true
                sees("Phone")
                onNodeWithText("Phone").performClick()
                sees(appString(R.string.copy_trust))
                onNodeWithText(appString(R.string.copy_trust)).performClick()
                sees(allow)
                shot("trust")
                onNodeWithText(allow).performClick()
                waitUntil(timeoutMillis = 20_000) { here.connectTrust.renderers().single().trusted && there.connectTrust.renderers().singleOrNull()?.trusted == true }
                shot("trusted")
                assertNull(here.deviceCopies.trust.run.value?.error)

                // a song that went there and another that went here, from the menu this time
                said.clear()
                there.takeOut(road, "s1")
                here.takeOut(road, "s2")
                runBlocking { here.playlistCovers.set(road, readCover(File(desk.root, "cover.png").apply { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1600, 1200, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", this) })) }
                settings = false
                waitUntil(timeoutMillis = 20_000) { onAllNodesWithContentDescription(sync).fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithContentDescription(appString(R.string.text_more_4bab2d)).onFirst().performClick()
                sees(sync)
                shot("menu")
                onNodeWithText(sync).performClick()
                waitUntil(timeoutMillis = 20_000) { said.size == 2 }
                assertEquals(setOf(appString(R.string.copy_synced, "Road", "Phone"), "there: " + appString(R.string.copy_synced, "Road", "Desk")), said.toSet())
                assertEquals(listOf(songs.last().id), here.songs(road))
                assertEquals(listOf(songs.last().id), there.songs(road))
                assertTrue(runBlocking { here.playlistCovers.image(road)!!.jpeg.contentEquals(there.playlistCovers.image(road)!!.jpeg) })
                onAllNodesWithText(allow).assertCountEquals(0)
            }
        } finally { servers.forEach { it.stop() } }
    } }

    @Test fun whoIsTrustedIsStillKnownAfterARestartAndOldPairingsAreNot() {
        val folder = Files.createTempDirectory("aurora-trust").toFile()
        try {
            val vault = WebCredentials(folder, "aurora-connect")
            val controllers = listOf(ControllerTrust(PairedController("a", "Phone", 5, trusted = true, device = "b".repeat(32)), "0".repeat(64)),
                ControllerTrust(PairedController("c", "Tablet", 6), "1".repeat(64)))
            val renderer = PairedRenderer("b".repeat(32), "Phone", "https://192.168.1.4:47822", "c".repeat(64), "me", "t".repeat(43), trusted = true)
            ConnectTrustStore(vault).apply { saveControllers(controllers); saveRenderer(renderer) }
            assertEquals(controllers, ConnectTrustStore(WebCredentials(folder, "aurora-connect")).controllers())
            assertEquals(renderer, ConnectTrustStore(WebCredentials(folder, "aurora-connect")).renderers().single())
            // what an earlier version kept has no word on trust
            val key = Regex("\"(trusted|device)\":(true|false|\"[^\"]*\"),?")
            vault.update(TRUST, vault.read(TRUST)!!.replace(key, "").replace(",}", "}"))
            assertEquals(listOf(false, false), ConnectTrustStore(vault).controllers().map { it.controller.trusted })
            assertEquals(false, ConnectTrustStore(vault).renderers().single().trusted)
        } finally { folder.deleteRecursively() }
    }
}
