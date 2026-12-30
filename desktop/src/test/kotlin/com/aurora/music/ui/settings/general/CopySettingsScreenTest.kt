package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.Column
import com.aurora.music.data.PlayEvent
import com.aurora.music.data.ServerType
import com.aurora.music.data.copying.CopyPart
import com.aurora.music.data.copying.CopyStep
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.connect.connectIdentity
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.WebCredentials
import com.aurora.music.model.Song
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.playback.network.endpoint.EndpointAdvertiser
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.PairedRenderer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.ui.copying.CopyAskDialog
import com.aurora.music.ui.copying.CopyPage
import com.aurora.music.ui.copying.CopyPeers
import com.aurora.music.ui.copying.copyProblemText
import com.aurora.music.ui.screens.player.DeviceRow
import com.aurora.music.ui.testing.distinctColors
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.aurora.music.ui.components.readCover
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Two whole desktop apps with throwaway profiles, copying from one to the other with the page and the question on screen. */
class CopySettingsScreenTest {
    private val silent = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }

    private fun peers(vararg paired: PairedRenderer) = CopyPeers(paired.toList(), emptyList(), false, null, {}, { null }, { _, _, _ -> })
    private fun play(i: Int) = PlayEvent("s$i", "Glass Harbor $i", "Nova Pilot", "Harbor Lights", "al", "ar", "", 200, 1_760_000_000_000 - i * 600_000L, 180_000)

    @Test fun aCopyBetweenTwoAppsWithThePageAndTheQuestionOnScreen() {
        val root = Files.createTempDirectory("aurora-copy-other").toFile()
        val other = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
        val server = EndpointServer("Phone", { connectIdentity(WebCredentials(File(root, "Local"), "aurora-connect")) }, emptyList(), {}, silent, { "127.0.0.1" },
            "test", copy = other.deviceCopies.desk)
        try {
            val address = server.start(port = 0)
            val peer = RendererClient(address).use { it.pair("Desk", server.beginPairing().code) }
            runBlocking {
                other.playHistory.restore((1..40).map(::play))
                other.settingsStore.setArtistBlocked("Loud", true)
            }
            GeneralSettingsScene("copy", width = 760, height = 1500, seed = {
                playHistory.restore((30..90).map(::play))
                settingsStore.setArtistBlocked("Quiet", true)
            }) {
                val container = com.aurora.music.desktop.ui.LocalDesktopContainer.current
                Column {
                    CopyPage(container.deviceCopies, peers(peer)) { icon, label, detail, selected, onClick -> DeviceRow(icon, label, detail, selected, onClick = onClick) }
                }
                CopyAskDialog(other.deviceCopies.desk)
            }.use { scene ->
                val here = scene.container.deviceCopies
                val there = other.deviceCopies.desk
                assertTrue(scene.shot("-form").distinctColors() > 20)

                here.runner.fetch(peer, setOf(CopyPart.HISTORY, CopyPart.HIDDEN))
                val question = scene.await(read = { there.shown.value }) { it?.state == CopyState.WAITING }!!
                assertTrue(scene.shot("-ask").distinctColors() > 20)
                there.answer(question.id, true)
                val review = scene.await(read = { here.runner.run.value }) { it?.step == CopyStep.REVIEW || it?.step?.over == true }!!
                assertEquals(review.error, CopyStep.REVIEW, review.step)
                assertEquals(29, review.preview!!.added[CopyPart.HISTORY])
                assertEquals(11, review.preview!!.same[CopyPart.HISTORY])
                scene.shot("-review")
                assertEquals(61, scene.container.playHistory.snapshot().size)
                here.runner.confirm()
                scene.await(read = { here.runner.run.value }) { it?.step == CopyStep.DONE }
                there.dismiss()
                scene.shot("-done")
                assertEquals(90, scene.container.playHistory.snapshot().size)

                val type = ServerType.SOUNDCLOUD
                val road = other.guestLikes.createPlaylist(type, "Road", (1..3).map { Song("s$it", "Glass Harbor $it", "Nova Pilot", "", "", 200) })
                fun DesktopContainer.songs() = guestLikes.playlist(type, road)!!.songIds
                fun DesktopContainer.takeOut(id: String) = guestLikes.changePlaylist(type, road) { p -> p.copy(songs = p.songs!!.filterNot { it.id == id }) }
                fun copy(sent: Boolean) {
                    here.runner.dismiss()
                    if (sent) here.runner.send(peer, setOf(CopyPart.PLAYLISTS)) else here.runner.fetch(peer, setOf(CopyPart.PLAYLISTS))
                    val asked = scene.await(read = { there.shown.value }) { it?.state == CopyState.WAITING }!!
                    if (sent) scene.shot("-ask-playlists")
                    there.answer(asked.id, true)
                    if (!sent) {
                        scene.await(read = { here.runner.run.value }) { it?.step == CopyStep.REVIEW }
                        scene.shot("-review-playlists")
                        here.runner.confirm()
                    }
                    scene.await(read = { here.runner.run.value }) { it?.step == CopyStep.DONE }
                    if (!sent) there.dismiss()
                }
                copy(sent = false)
                scene.container.takeOut("s1")
                copy(sent = true)
                scene.shot("-removed")
                there.dismiss()
                assertEquals(listOf("s2", "s3"), other.songs())
                other.takeOut("s2")
                other.guestLikes.changePlaylist(type, road) { it.copy(name = "Night road", description = "After dark") }
                runBlocking { other.playlistCovers.set(road, readCover(File(kotlin.io.path.createTempDirectory("aurora-cover").toFile().apply { deleteOnExit() }, "cover.png").apply { javax.imageio.ImageIO.write(java.awt.image.BufferedImage(1600, 1200, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", this) })) }
                copy(sent = false)
                scene.shot("-renamed")
                assertEquals(listOf("s3"), scene.container.songs())
                assertEquals("Night road" to "After dark", scene.container.guestLikes.playlists(type).single().let { it.name to it.description })
                assertEquals(true, scene.container.playlistCovers.has(road))
                scene.container.guestLikes.changePlaylist(type, road) { it.copy(name = "Day road") }
                copy(sent = true)
                there.dismiss()
                assertEquals("Day road", other.guestLikes.playlists(type).single().name)

                here.runner.dismiss()
                here.runner.send(peer, setOf(CopyPart.HISTORY))
                there.answer(scene.await(read = { there.shown.value }) { it?.state == CopyState.WAITING }!!.id, false)
                scene.await(read = { here.runner.run.value }) { it?.step == CopyStep.FAILED }
                scene.shot("-declined")
                assertEquals(40, other.playHistory.snapshot().size)
            }
        } finally {
            server.stop()
            other.close()
            runBlocking { other.scope.coroutineContext.job.join() }
            root.deleteRecursively()
        }
    }

    @Test fun everyProblemHasWordsOfItsOwn() {
        val codes = listOf("copy_unreachable", "copy_not_paired", "copy_connection_lost", "copy_too_old", "copy_newer", "copy_declined", "copy_expired", "copy_stopped_there",
            "copy_busy", "copy_busy_here", "copy_storage_full", "copy_storage_full_there", "copy_bad_data", "copy_too_large", "copy_failed_there", "copy_failed")
        assertEquals(codes.size, codes.map { copyProblemText(it, "Phone") }.distinct().size)
    }
}
