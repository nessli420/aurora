package com.aurora.music.ui.shell

import androidx.compose.ui.input.pointer.PointerButton
import com.aurora.music.R
import com.aurora.music.data.Session
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.mix.MixCommand
import com.aurora.music.mix.MixPlaybackState
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.testing.edt
import com.aurora.music.ui.testing.region
import com.aurora.music.ui.whatsnew.WhatsNewCatalog
import com.aurora.music.ui.whatsnew.WhatsNewLauncher
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class AuroraShellTest {
    private fun localScene(name: String, width: Int = 1440, height: Int = 900) =
        ShellScene(name, ShellPlayer(ShellFixtures.playing), width, height, seed = { applySession(authenticator.local()) })

    @Test fun signedOutStartsOnSignInAndMovesHomeOnceASessionIsReady() {
        ShellScene("signed-out").use { scene ->
            scene.awaitRoute(Routes.SIGN_IN)
            val signIn = scene.shot("sign-in")
            assertEquals(false, scene.container.sessionReady.value)
            assertTrue(signIn.region(0, 0, 232, 900).distinct().size < 40)
            runBlocking { scene.container.applySession(scene.container.authenticator.local()) }
            scene.awaitRoute(Routes.HOME)
            scene.shot("after-sign-in")
        }
    }

    // the page the app started on is gone by then, and the tabs must not pile up without it
    @Test fun afterSigningInBackGoesFromEveryTabStraightHome() {
        ShellScene("signed-out-tabs").use { scene ->
            scene.awaitRoute(Routes.SIGN_IN)
            runBlocking { scene.container.applySession(scene.container.authenticator.local()) }
            scene.awaitRoute(Routes.HOME)
            scene.click(107f, 211f)
            scene.awaitRoute(Routes.LIBRARY)
            scene.press(Shortcut.SEARCH)
            scene.awaitRoute(Routes.SEARCH)
            scene.press(Shortcut.BACK)
            assertEquals(Routes.HOME, scene.route)
        }
    }

    // a slow server can answer when the listener is somewhere else already
    @Test fun aPlaylistThatIsDeletedLateLeavesTheNextPageOpen() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = when (request.requestUrl?.encodedPath) {
                        "/rest/getPlaylist.view" -> """"playlist":{"id":"p","name":"Old","owner":"mara","songCount":1,"entry":[{"id":"1","title":"One"}]}"""
                        "/rest/deletePlaylist.view" -> { asked.countDown(); answer.await(20, TimeUnit.SECONDS); """"version":"1.16.1"""" }
                        else -> """"version":"1.16.1""""
                    }
                    return MockResponse().setHeader("Content-Type", "application/json").setBody("""{"subsonic-response":{"status":"ok",$body}}""")
                }
            }
            server.start()
            val account = Session(server.url("/").toString().trimEnd('/'), "mara", "salt", "token")
            ShellScene("late-delete", seed = { applySession(account) }).use { scene ->
                scene.awaitRoute(Routes.HOME)
                scene.navigate(Routes.LIBRARY)
                edt { scene.nav.navigate(Routes.detail("playlist", "p")) }
                scene.awaitRoute(Routes.DETAIL)
                scene.click(1388f, 40f)
                scene.clickDelete("menu")
                if (!asked.await(2, TimeUnit.SECONDS)) scene.clickDelete("question")
                assertTrue(asked.await(10, TimeUnit.SECONDS))
                scene.press(Shortcut.BACK)
                scene.awaitRoute(Routes.LIBRARY)
                answer.countDown()
                scene.settle(1_500)
                assertEquals(Routes.LIBRARY, scene.route)
            }
        }
    }

    // what deletes is the only thing on these pages in the theme's red
    private fun ShellScene.clickDelete(suffix: String) {
        val red = shot(suffix).region(0, 0, 1440, 900).withIndex().filter { (_, c) ->
            abs((c shr 16 and 255) - 0xFF) < 12 && abs((c shr 8 and 255) - 0x54) < 12 && abs((c and 255) - 0x70) < 12
        }.map { it.index }
        assertTrue("nothing deletes on the $suffix", red.isNotEmpty())
        click((red.minOf { it % 1440 } + red.maxOf { it % 1440 }) / 2f, (red.first() / 1440 + red.last() / 1440) / 2f)
    }

    @Test fun sidebarDockAndSettingsPanesNavigate() {
        localScene("local").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.shot("home")
            scene.click(721f, 837f)
            assertEquals(listOf("togglePlay"), scene.player.calls.filter { it == "togglePlay" })

            scene.click(107f, 211f)
            scene.awaitRoute(Routes.LIBRARY)
            scene.shot("library")

            scene.click(116f, 272f)
            scene.shot("more")

            scene.click(89f, 767f)
            scene.awaitRoute(Routes.SETTINGS)
            val playback = scene.shot("settings")
            scene.click(450f, 736f)
            val output = scene.shot("settings-output")
            assertEquals(Routes.SETTINGS, scene.route)
            assertFalse(playback.region(660, 0, 1400, 700).contentEquals(output.region(660, 0, 1400, 700)))

            scene.click(1396f, 848f)
            assertTrue(scene.player.state.value.expanded)
            scene.shot("player")
            scene.press(Shortcut.BACK)
            assertFalse(scene.player.state.value.expanded)
            assertEquals(Routes.SETTINGS, scene.route)
        }
    }

    @Test fun shortcutsDriveThePlayerAndTheShell() {
        localScene("shortcuts").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.press(Shortcut.PLAY_PAUSE)
            scene.press(Shortcut.NEXT)
            scene.press(Shortcut.PREVIOUS)
            scene.press(Shortcut.LIKE)
            assertEquals(listOf("togglePlay", "next", "previous", "like"), scene.player.calls.filter { it != "refreshLikes" })

            scene.press(Shortcut.SEARCH)
            scene.awaitRoute(Routes.SEARCH)
            scene.shot("search")
            scene.press(Shortcut.BACK)
            scene.awaitRoute(Routes.HOME)

            val closed = scene.shot("home")
            scene.press(Shortcut.QUEUE)
            val queue = scene.shot("queue-panel")
            assertFalse(closed.region(1040, 60, 1420, 780).contentEquals(queue.region(1040, 60, 1420, 780)))
            scene.press(Shortcut.QUEUE)
            assertTrue(scene.shot("queue-closed").region(1040, 60, 1420, 780).contentEquals(closed.region(1040, 60, 1420, 780)))

            scene.press(Shortcut.FULLSCREEN)
            assertTrue(scene.fullscreen)
            assertTrue(scene.player.state.value.expanded)
            scene.press(Shortcut.BACK)
            assertFalse(scene.player.state.value.expanded)
            assertFalse(scene.fullscreen)

            // the window's own button, with the library open: aurora leaves that one alone
            scene.fullscreen = true
            scene.shot("window-fullscreen")
            assertTrue(scene.fullscreen)
            scene.press(Shortcut.FULLSCREEN)
            assertFalse(scene.fullscreen)

            scene.navigate(Routes.LIBRARY)
            scene.click(700f, 500f, PointerButton.Back)
            scene.awaitRoute(Routes.HOME)
        }
    }

    @Test fun aPageOpenedByItsShortcutIsNotHiddenBehindTheMixStudioOrTheTour() {
        localScene("covered").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.LIBRARY)
            val studio = appString(R.string.text_make_room_for_your_own_mix_7600ed)
            scene.click(appString(R.string.text_mix_studio_668363))
            assertTrue(scene.shows(studio))
            scene.press(Shortcut.SETTINGS)
            assertEquals(Routes.SETTINGS, scene.route)
            assertFalse(scene.shows(studio))

            val tour = appString(R.string.whats_new_start)
            WhatsNewLauncher.open(WhatsNewCatalog.releases.first().version)
            scene.settle()
            assertTrue(scene.shows(tour))
            scene.press(Shortcut.SEARCH)
            assertEquals(Routes.SEARCH, scene.route)
            assertFalse(scene.shows(tour))

            val keys = appString(R.string.shortcuts_title)
            scene.press(Shortcut.SHORTCUTS)
            assertTrue(scene.shows(keys))
            scene.press(Shortcut.SETTINGS)
            assertEquals(Routes.SETTINGS, scene.route)
            assertFalse(scene.shows(keys))
        }
    }

    // the shell's own state carries no position, so a key seek must start from the live one
    @Test fun seekShortcutStepsFromTheLivePosition() {
        localScene("seek").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.press(Shortcut.SEEK_FORWARD)
            assertEquals((64f + 5f) / 214f, scene.player.seekedTo!!, 0.001f)
        }
    }

    @Test fun theSpaceBarBelongsToAMixThatPlays() {
        localScene("mix-space").use { scene ->
            scene.awaitRoute(Routes.HOME)
            val mix = scene.container.mixController
            val sent = scene.container.scope.async(start = CoroutineStart.UNDISPATCHED) { mix.commands.first() }
            mix.state.value = MixPlaybackState("mix", playing = true)
            scene.settle(200)
            scene.press(Shortcut.PLAY_PAUSE)
            assertEquals(MixCommand.Toggle, runBlocking { withTimeout(10_000) { sent.await() } })
            assertFalse("togglePlay" in scene.player.calls)
        }
    }

    @Test fun refocusingTheWindowDoesNotRefetchLikesEveryTime() {
        localScene("likes-refresh").use { scene ->
            scene.awaitRoute(Routes.HOME)
            val refreshes = scene.player.calls.count { it == "refreshLikes" }
            assertTrue(refreshes > 0)
            repeat(3) { scene.refocus() }
            assertEquals(refreshes, scene.player.calls.count { it == "refreshLikes" })
        }
    }

    @Test fun languageChangeRerendersAndKeepsTheRoute() {
        localScene("language").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.SETTINGS)
            scene.click(appString(R.string.settings_search_hint))
            scene.type("language")
            scene.click(appString(R.string.language_title))
            val english = scene.shot("settings-en")
            assertTrue(scene.shows(appString(R.string.language_description)))
            try {
                AppStrings.setLocale("ru")
                val russian = scene.shot("settings-ru")
                assertEquals(Routes.SETTINGS, scene.route)
                assertFalse(english.region(280, 0, 640, 500).contentEquals(russian.region(280, 0, 640, 500)))
                assertTrue("the language page closed beside the list", scene.shows(appString(R.string.language_description)))
            } finally {
                AppStrings.setLocale("")
            }
        }
    }

    @Test fun languageChangeAfterSigningInKeepsThePagesOpen() {
        ShellScene("language-after-sign-in").use { scene ->
            scene.awaitRoute(Routes.SIGN_IN)
            runBlocking { scene.container.applySession(scene.container.authenticator.local()) }
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.LIBRARY)
            scene.navigate(Routes.SETTINGS)
            try {
                AppStrings.setLocale("ru")
                scene.settle()
                assertEquals(Routes.SETTINGS, scene.route)
                scene.press(Shortcut.BACK)
                assertEquals(Routes.LIBRARY, scene.route)
            } finally {
                AppStrings.setLocale("")
            }
        }
    }

    @Test fun switchingAccountsBesideTheSettingsListMovesTheActiveMark() {
        ShellScene("accounts", ShellPlayer(ShellFixtures.playing), seed = {
            applySession(Session("http://127.0.0.1:9", "alice", "salt", "token"))
            applySession(authenticator.local())
        }).use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.SETTINGS)
            scene.click(appString(R.string.text_servers_accounts_59e105))
            // the accounts stand to the right of the list
            fun row(text: String) = scene.labels().filter { it.first == text && it.second.x > 660f }.map { it.second.y }
            fun active(name: String) = row(appString(R.string.text_active_a733b8)).single().let { mark -> row(name).any { abs(it - mark) < 30f } }
            assertTrue(active(appString(R.string.text_local_library_a4b3e0)))
            scene.click("alice")
            scene.shot("switched")
            assertEquals(Routes.SETTINGS, scene.route)
            assertTrue("the old account still looks active", active("alice"))
            scene.click(appString(R.string.text_local_library_a4b3e0))
            scene.settle()
            assertTrue("the first account can't be picked again", active(appString(R.string.text_local_library_a4b3e0)))
        }
    }

    // preset rules handles going back itself, and the search opens it alone beside the list
    @Test fun goingBackFromAPageBesideTheSettingsListLeavesTheSettings() {
        localScene("settings-back").use { scene ->
            scene.awaitRoute(Routes.HOME)
            scene.navigate(Routes.SETTINGS)
            scene.click(appString(R.string.settings_search_hint))
            scene.type("preset rules")
            scene.click(appString(R.string.text_preset_rules_c9d4d1))
            scene.shot("preset-rules")
            assertTrue(scene.shows(appString(R.string.text_no_matching_rule_6426f8)))
            scene.press(Shortcut.BACK)
            assertEquals(Routes.HOME, scene.route)
        }
    }

    @Test fun narrowWindowUsesTheRailAndDrawer() {
        localScene("narrow", 960, 600).use { scene ->
            scene.awaitRoute(Routes.HOME)
            val rail = scene.shot("rail")
            scene.click(44f, 32f)
            val drawer = scene.shot("drawer")
            assertFalse(rail.region(0, 0, 300, 500).contentEquals(drawer.region(0, 0, 300, 500)))
            // the closing drawer relays out, which hovers the menu button under a resting pointer
            scene.move(700f, 300f)
            scene.press(Shortcut.BACK)
            assertTrue(scene.shot("drawer-closed").region(0, 0, 300, 500).contentEquals(rail.region(0, 0, 300, 500)))
        }
    }
}
