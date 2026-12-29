package com.aurora.music.ui.uxaudit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.connect.DesktopConnect
import com.aurora.music.desktop.connect.LocalConnect
import com.aurora.music.desktop.connect.connectIdentity
import com.aurora.music.desktop.platform.DesktopPaths
import com.aurora.music.desktop.platform.WebCredentials
import com.aurora.music.desktop.player.DesktopPlayer
import com.aurora.music.desktop.player.FakeEngine
import com.aurora.music.desktop.player.testDependencies
import com.aurora.music.navigation.Routes
import com.aurora.music.playback.network.endpoint.EndpointAdvertiser
import com.aurora.music.playback.network.endpoint.EndpointServer
import com.aurora.music.playback.network.endpoint.RendererClient
import com.aurora.music.ui.AuroraApp
import com.aurora.music.ui.testing.edt
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

// the whole desktop app with a second one behind it that has no window
class SyncShotsTest {
    @Before fun gate() = assumeTrue(System.getenv("AURORA_SHOTS") != null)

    private val silent = object : EndpointAdvertiser {
        override fun start(name: String, id: String, port: Int, connect: Boolean) = Unit
        override fun stop() = Unit
    }

    private fun server(name: String, root: File, container: DesktopContainer) = EndpointServer(name, { connectIdentity(WebCredentials(root, "aurora-connect")) },
        emptyList(), container.connectTrust::saveControllers, silent, { "127.0.0.1" }, "test", reachable = { emptyList() }, copy = container.deviceCopies.desk)

    private fun AuditScene.until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!done()) { if (System.currentTimeMillis() > end) fail("never: $what"); settle(100) }
    }

    @Test fun aPlaylistIsSyncedFromTheAppItself() {
        val root = Files.createTempDirectory("aurora-sync-other").toFile()
        val other = DesktopContainer(DesktopPaths(File(root, "Roaming"), File(root, "Local")))
        val there = server("Phone", File(root, "Local"), other)
        lateinit var here: EndpointServer
        lateinit var connect: DesktopConnect
        lateinit var nav: NavHostController
        lateinit var playlist: String
        try {
            runBlocking { other.applySession(other.authenticator.local()) }
            fun lists() = runBlocking { other.backend!!.allPlaylists() }
            val address = there.start(port = 0)
            AuditScene("sync", 1208, 900, setup = {
                here = server("Desk", paths.local, this).also { it.start(port = 0) }
                connectTrust.saveRenderer(RendererClient(address).use { it.pair("Desk", there.beginPairing().code) })
                val local = this
                connect = edt { DesktopConnect(local, DesktopPlayer(FakeEngine(), testDependencies())) }
                playlist = backend!!.allPlaylists().first().id
            }) {
                nav = rememberNavController()
                CompositionLocalProvider(LocalConnect provides connect) {
                    AuroraApp(navController = nav, shortcuts = MutableSharedFlow(), fullscreen = false, onFullscreenChange = {})
                }
            }.use { scene ->
                scene.settle(2_000)
                edt { nav.navigate(Routes.detail("playlist", playlist)) }
                scene.settle(2_000)
                scene.shot("page")
                scene.click(868f, 240f)
                scene.until("asked") { other.deviceCopies.desk.shown.value?.only != null }
                scene.shot("asking")
                other.deviceCopies.desk.answer(other.deviceCopies.desk.shown.value!!.id, true)
                scene.until("copied") { lists().isNotEmpty() && scene.container.deviceCopies.runner.run.value == null }
                scene.shot("done", 600)
                assertEquals(1, lists().size)

                // the question of the other one shows in here
                val back = RendererClient(here.endpointAddress!!).use { it.pair("Phone", here.beginPairing().code) }
                other.connectTrust.saveRenderer(back)
                other.deviceCopies.trust.ask(back)
                scene.until("question") { scene.container.deviceCopies.trust.asked.value != null }
                scene.shot("question")
                scene.container.deviceCopies.trust.answer(scene.container.deviceCopies.trust.asked.value!!.id, true)
                scene.until("trusted") { scene.container.connectTrust.renderers().single().trusted && connect.state.value.paired.single().trusted }
                edt { nav.navigate(Routes.SETTINGS_COPY) }
                scene.settle(1_500)
                scene.shot("settings")
                connect.close()
            }
        } finally {
            runCatching { here.stop() }
            there.stop()
            other.close()
            runBlocking { other.scope.coroutineContext.job.join() }
            root.deleteRecursively()
        }
    }
}
