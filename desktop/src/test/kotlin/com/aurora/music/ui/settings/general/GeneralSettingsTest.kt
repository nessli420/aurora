package com.aurora.music.ui.settings.general

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AccentMode
import com.aurora.music.data.BackupManager
import com.aurora.music.data.LocalStore
import com.aurora.music.data.PlayHistoryStore
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SignalPath
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.accountKey
import com.aurora.music.desktop.auth.AccountAuthenticator
import com.aurora.music.desktop.platform.VolumeKeys
import com.aurora.music.desktop.player.PlayerController
import com.aurora.music.navigation.Routes
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.desktop.ui.LocalPlayer
import com.aurora.music.desktop.ui.LocalTrayAvailable
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.playback.engine.ResamplerQuality
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.AboutSettingsScreen
import com.aurora.music.ui.screens.settings.AcoustIdIntegrationScreen
import com.aurora.music.ui.screens.settings.DiscordIntegrationScreen
import com.aurora.music.ui.screens.settings.AccountsScreen
import com.aurora.music.ui.screens.settings.AppearanceScreen
import com.aurora.music.ui.screens.settings.AudioOutputSettingsScreen
import com.aurora.music.ui.screens.settings.BackupScreen
import com.aurora.music.ui.screens.settings.FolderRow
import com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen
import com.aurora.music.ui.screens.settings.LanguageSettingsScreen
import com.aurora.music.ui.screens.settings.LastfmIntegrationScreen
import com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.NavigationMenuScreen
import com.aurora.music.ui.screens.settings.PlaybackSettingsScreen
import com.aurora.music.ui.screens.settings.SettingsScreen
import com.aurora.music.ui.screens.settings.SourcesSettingsScreen
import com.aurora.music.ui.screens.settings.StorageSettingsScreen
import com.aurora.music.ui.screens.settings.storageDetail
import com.aurora.music.ui.screens.settings.storageSize
import com.aurora.music.ui.testing.differsFrom
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.ui.testing.inkRows
import com.aurora.music.ui.testing.saveTo
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.Win32VK
import com.sun.jna.platform.win32.WinUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Image
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import kotlin.io.path.createTempDirectory

class GeneralSettingsTest {
    private val padding = PaddingValues(bottom = 24.dp)
    private val navidrome = Session("https://music.example.com", "mara", "salt", "token")
    private val jellyfin = Session("http://192.168.1.20:8096", "mara", "", "jf", ServerType.JELLYFIN, userId = "u1")
    private val local = AccountAuthenticator.LOCAL_SESSION

    private fun root(name: String, simpleMode: Boolean = false, backup: Boolean = true, tray: Boolean = true, height: Int = 1800, opened: MutableList<String>) =
        GeneralSettingsScene(name, width = 380, height = height, seed = {
            settingsStore.saveSession(navidrome)
            settingsStore.setSimpleMode(simpleMode)
        }) {
            CompositionLocalProvider(LocalTrayAvailable provides tray) { RootPage(opened, backup) }
        }

    @Composable
    private fun RootPage(opened: MutableList<String>, backup: Boolean = true) = SettingsScreen(
        contentPadding = padding, username = "Mara", server = navidrome.server, onBack = {},
        onOpenPlayback = { opened += "playback" }, onOpenOutput = { opened += "output" }, onOpenLoudness = { opened += "loudness" },
        onOpenSignalPath = { opened += "signal" }, onOpenEq = { opened += "eq" },
        onOpenVisualizer = { opened += "visualizer" }, onOpenSonic = { opened += "sonic" }, onOpenSources = { opened += "sources" },
        onOpenDownloads = { opened += "storage" }, onOpenAppearance = { opened += "appearance" }, onOpenLyricsSettings = { opened += "lyrics" }, onOpenMerge = { opened += "merge" }, onOpenLanguage = { opened += "language" },
        onOpenIntegrations = { opened += "integrations" }, onOpenConnect = { opened += "connect" }, onOpenRoute = { opened += it }, onOpenAbout = { opened += "about" }, onOpenProfile = { opened += "profile" },
        onOpenAccounts = { opened += "accounts" }, onOpenBackup = if (backup) ({ opened += "backup" }) else null, onLogout = { opened += "logout" },
    )

    @Test fun settingsRootOpensDesktopDestinations() {
        val opened = mutableListOf<String>()
        val full = root("root", opened = opened).use { scene ->
            val image = scene.shot()
            scene.click(190f, 280f)
            scene.click(190f, 428f)
            scene.click(190f, 757f)
            scene.click(190f, 903f)
            scene.click(190f, 1208f)
            scene.click(190f, 1403f)
            scene.click(190f, 1480f)
            scene.click(190f, 1603f)
            assertEquals(listOf("accounts", "merge", "output", "loudness", "lyrics", "connect", Routes.SETTINGS_COPY, "integrations"), opened)
            image
        }
        assertTrue(full.distinctColors() > 20)

        opened.clear()
        root("root-simple", simpleMode = true, opened = opened).use { scene ->
            assertTrue(scene.shot().differsFrom(full))
            scene.click(190f, 903f)
            assertFalse("loudness" in opened)
        }
        // the backup row sits below the default height since the search bar
        val tall = root("root-tall", height = 2600, opened = mutableListOf()).use { it.shot() }
        val withoutBackup = root("root-no-backup", backup = false, height = 2600, opened = mutableListOf()).use { it.shot() }
        assertTrue(withoutBackup.differsFrom(tall))
    }

    @Test fun closeToTrayIsOnlyOfferedWhenThereIsATray() {
        val withTray = root("root-tray", height = 2600, opened = mutableListOf()).use { it.shot() }
        val withoutTray = root("root-no-tray", tray = false, height = 2600, opened = mutableListOf()).use { it.shot() }
        assertTrue(withoutTray.inkRows() < withTray.inkRows())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun volumeShortcutsInAnyAppAreTurnedOnHereAndSayWhenTheirKeysAreTaken() {
        assumeTrue(VolumeKeys.supported)
        AccountEnvironment { settingsStore.saveSession(navidrome) }.use { environment ->
            val everywhere = environment.container.desktopSettings.volumeKeysEverywhere
            val keys = environment.container.volumeKeys
            runSkikoComposeUiTest(size = Size(380f, 3000f)) {
                setContent {
                    environment.Content { CompositionLocalProvider(LocalPlayer provides FakePlayer(), LocalTrayAvailable provides true) { RootPage(mutableListOf()) } }
                }
                fun shows(text: Int) = waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(appString(text))).fetchSemanticsNodes().size == 1 }
                shows(R.string.volume_shortcuts_everywhere_summary)
                clickControlBeside(appString(R.string.volume_shortcuts_everywhere), isToggleable())
                waitUntil(timeoutMillis = 5_000) { runBlocking { everywhere.first() } }

                // the other app: this thread has one of the keys, unless a real one already does
                val taken = User32.INSTANCE.RegisterHotKey(null, 1, WinUser.MOD_CONTROL or WinUser.MOD_ALT, Win32VK.VK_DOWN.code)
                val listening = CoroutineScope(Dispatchers.Default).launch { keys.presses.collect {} }
                try {
                    shows(R.string.volume_shortcuts_taken)
                } finally {
                    runBlocking { listening.cancelAndJoin() }
                    if (taken) User32.INSTANCE.UnregisterHotKey(null, 1)
                }
                shows(R.string.volume_shortcuts_everywhere_summary)
                clickControlBeside(appString(R.string.volume_shortcuts_everywhere), isToggleable())
                waitUntil(timeoutMillis = 5_000) { !runBlocking { everywhere.first() } }
            }
        }
    }

    @Test fun signalPathRowSummarisesTheLivePath() {
        root("root-signal", opened = mutableListOf()).use { scene ->
            val idle = scene.shot()
            assertFalse(scene.shot().differsFrom(idle))
            scene.player.signalPath.value = SignalPath(active = true, codec = "FLAC", sampleRateHz = 44_100, output = "WASAPI exclusive")
            assertTrue(scene.shot("-playing").differsFrom(idle))
        }
    }

    @Test fun playbackHidesStreamingForLocalAndRevealsFadeControls() {
        val plain = GeneralSettingsScene("playback-plain", height = 1700) {
            PlaybackSettingsScreen(padding, onBack = {}, onOpenOutput = {}, onOpenLoudness = {}, onOpenEq = {})
        }.use { it.shot() }
        val crossfade = GeneralSettingsScene("playback", height = 1700, seed = { settingsStore.setCrossfade(6) }) {
            PlaybackSettingsScreen(padding, onBack = {}, onOpenOutput = {}, onOpenLoudness = {}, onOpenEq = {})
        }.use { it.shot() }
        val localOnly = GeneralSettingsScene("playback-local", height = 1700, seed = {
            // whoever starts to read while datastore saves can miss the change, so the container reads first
            sessionReady.first { it != null }
            settingsStore.saveSession(local)
            withTimeout(10_000) { while (!isLocal) delay(10) }
        }) {
            PlaybackSettingsScreen(padding, onBack = {}, onOpenOutput = {}, onOpenLoudness = {}, onOpenEq = {})
        }.use { it.shot() }
        assertTrue(crossfade.inkRows() > plain.inkRows())
        assertTrue(localOnly.inkRows() < plain.inkRows())
    }

    @Test fun appearancePicksAccentAndThemeStyle() {
        GeneralSettingsScene("appearance", height = 1600) { AppearanceScreen(padding, onBack = {}, page = Routes.SETTINGS_APPEARANCE_THEMES) }.use { scene ->
            val aurora = scene.shot()
            assertTrue(aurora.distinctColors() > 20)
            scene.click(419f, 1005f)
            assertEquals(AccentMode.CUSTOM, scene.await(read = { settingsStore.uiPrefs.first().accentMode }) { it == AccentMode.CUSTOM })
            scene.shot("-custom")
            scene.click(617f, 220f)
            assertEquals(ThemeStyle.RETRO, scene.await(read = { settingsStore.uiPrefs.first().themeStyle }) { it == ThemeStyle.RETRO })
            assertTrue(scene.shot("-retro").differsFrom(aurora))
        }
    }

    @Test fun accountsSwitchAndForgetSavedLogins() {
        val switched = mutableListOf<Session>()
        val forgotten = mutableListOf<Session>()
        GeneralSettingsScene("accounts", seed = {
            settingsStore.addSavedSession(jellyfin)
            settingsStore.saveSession(navidrome)
        }) { AccountsScreen(padding, onBack = {}, onSwitch = { switched += it }, onForget = { forgotten += it }, onAddAccount = {}) }.use { scene ->
            assertTrue(scene.shot().distinctColors() > 20)
            scene.click(400f, 160f)
            scene.click(400f, 225f)
            scene.click(783f, 160f)
            scene.click(400f, 290f)
        }
        assertEquals(listOf(jellyfin.accountKey(), local.accountKey()), switched.map { it.accountKey() })
        assertEquals(listOf(jellyfin), forgotten)
    }

    @Test fun aboutShowsNoticesInADialog() {
        GeneralSettingsScene("about") { AboutSettingsScreen(padding, onBack = {}) }.use { scene ->
            val page = scene.shot()
            assertTrue(page.distinctColors() > 20)
            // the update card above changes height while it checks, so the ffmpeg link is found by its accent ink
            val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(page)
            fun accent(x: Int, y: Int) = bitmap.getColor(x, y).let { c -> (c shr 16 and 0xFF) > 180 && (c shr 8 and 0xFF) < 120 }
            val link = (380 until page.height).first { y -> (36..150).any { x -> accent(x, y) } }
            scene.click(93f, link + 6f)
            assertTrue(scene.shot("-ffmpeg").differsFrom(page))
        }
    }

    @Test fun languageChoiceAppliesAndPersists() {
        try {
            GeneralSettingsScene("language") { LanguageSettingsScreen(padding, onBack = {}) }.use { scene ->
                val english = scene.shot()
                scene.click(112f, 263f)
                assertEquals("ru", AppStrings.languageTag.value)
                assertEquals("ru", scene.await(read = { desktopSettings.languageTag.first() }) { it == "ru" })
                assertTrue(scene.shot("-ru").differsFrom(english))
            }
        } finally { AppStrings.setLocale("") }
    }

    @Test fun navigationMenuReordersAndPins() {
        GeneralSettingsScene("nav-menu", height = 1300) { NavigationMenuScreen(padding, onBack = {}) }.use { scene ->
            assertTrue(scene.shot().distinctColors() > 20)
            scene.click(691f, 788f)
            scene.await(read = { settingsStore.uiPrefs.first().navLayout }) { it.contains("more=ai_playlist,radio,podcasts,stats,history,duplicates") }
            scene.click(697f, 970f)
            scene.await(read = { settingsStore.uiPrefs.first().navLayout }) { it.startsWith("main=home,search,library,explore,playback;") }
        }
    }

    @Test fun storageListsDesktopFolders() {
        GeneralSettingsScene("storage") { StorageSettingsScreen(padding, onBack = {}) }.use { assertTrue(it.shot().distinctColors() > 20) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun aCancelledModelDownloadCanBeDeleted() {
        AccountEnvironment().use { environment ->
            val models = File(environment.container.paths.local, "ai-dj-model").apply { mkdirs() }
            File(models, "model.gguf.part").writeBytes(ByteArray(3_000_000))
            runSkikoComposeUiTest(size = Size(840f, 900f)) {
                setContent { environment.Content { StorageSettingsScreen(padding, onBack = {}) } }
                val delete = hasText(appString(R.string.storage_delete)) and hasClickAction() and isEnabled()
                waitUntil(timeoutMillis = 10_000) { onAllNodes(delete).fetchSemanticsNodes().size == 1 }
                onNodeWithText(storageDetail(3_000_000, appString(R.string.ai_dj_model_missing, storageSize(com.aurora.music.ai.DjModelStore.BYTES)))).assertExists()
                onNode(delete).performScrollTo().performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodes(delete).fetchSemanticsNodes().isEmpty() }
                assertEquals(0, models.listFiles().orEmpty().size)
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun integrationsOpenDetailPagesAndToggleArtwork() {
        val opened = mutableListOf<String>()
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(840f, 900f)) {
                setContent {
                    environment.Content {
                        IntegrationsSettingsScreen(padding, onBack = {}, onOpenLyrics = { opened += "lyrics" },
                            onOpenLastfm = { opened += "lastfm" }, onOpenListenBrainz = { opened += "listenbrainz" },
                            onOpenArtistInfo = { opened += "artist" }, onOpenDiscord = { opened += "discord" },
                            onOpenAcoustId = { opened += "acoustid" })
                    }
                }
                val page = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "integrations")
                assertTrue(page.distinctColors() > 20)
                listOf("Last.fm", "Discord", "LRCLIB", "AcoustID").forEach { onNodeWithText(it).performClick() }
                onNodeWithText(appString(R.string.artwork_lookup)).performClick()
                waitUntil(timeoutMillis = 5_000) { !runBlocking { environment.container.settingsStore.artworkLookupEnabled.first() } }
            }
        }
        assertEquals(listOf("lastfm", "discord", "lyrics", "acoustid"), opened)
        GeneralSettingsScene("integrations-lastfm") { LastfmIntegrationScreen(padding, onBack = {}) }.use { assertTrue(it.shot().distinctColors() > 10) }
        GeneralSettingsScene("integrations-listenbrainz") { ListenBrainzIntegrationScreen(padding, onBack = {}) }.use { assertTrue(it.shot().distinctColors() > 10) }
        GeneralSettingsScene("integrations-discord") { DiscordIntegrationScreen(padding, onBack = {}, onOpenDiscordLogin = {}) }.use { assertTrue(it.shot().distinctColors() > 20) }
        GeneralSettingsScene("integrations-acoustid") { AcoustIdIntegrationScreen(padding, onBack = {}) }.use { assertTrue(it.shot().distinctColors() > 10) }
    }

    // These rows render the label and control as siblings. Match the visible row after layout.
    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.clickControlBeside(label: String, control: SemanticsMatcher) {
        val labelY = onNodeWithText(label).fetchSemanticsNode().boundsInRoot.center.y
        onNode(control and SemanticsMatcher("on the same row as $label") {
            labelY in it.boundsInRoot.top..it.boundsInRoot.bottom
        }).performClick()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun sourcesManageFoldersAndMergedServers() {
        val music = createTempDirectory("aurora-music").toFile()
        val missing = File(music, "missing")
        try {
            AccountEnvironment {
                desktopSettings.setMusicFolders(listOf(music.path, missing.path))
                settingsStore.addSavedSession(jellyfin)
                settingsStore.saveSession(navidrome)
                settingsStore.setUnifiedLibrary(true)
            }.use { environment ->
                val store = environment.container
                runSkikoComposeUiTest(size = Size(840f, 1800f)) {
                    setContent {
                        environment.Content {
                            SourcesSettingsScreen(padding, onBack = {}, onArtistSeparators = {}, onHiddenSongs = {})
                        }
                    }
                    val page = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "sources")
                    assertTrue(page.distinctColors() > 20)
                    clickControlBeside(jellyfin.server.substringAfter("://"), isToggleable())
                    waitUntil(timeoutMillis = 5_000) { runBlocking { store.settingsStore.mergeSources.first() }.isNotEmpty() }
                    assertEquals(setOf(navidrome.accountKey()), runBlocking { store.settingsStore.mergeSources.first() })
                    clickControlBeside(missing.name, hasContentDescription(appString(R.string.text_remove_e96390)))
                    waitUntil(timeoutMillis = 5_000) { runBlocking { store.desktopSettings.musicFolders.first() } == listOf(music.absolutePath) }
                    Image.makeFromBitmap(captureToImage().asSkiaBitmap()).saveTo(shotsDir, "sources-edited")
                }
            }
        } finally { music.deleteRecursively() }
    }

    @Test fun aFolderOnADriveThatDoesNotAnswerHoldsNothingUp() {
        val onTheUiThread = CompletableFuture<Boolean>()
        val answer = CountDownLatch(1)
        GeneralSettingsScene("folder-row", height = 120) {
            FolderRow("Z:/Music", isFolder = {
                onTheUiThread.complete(SwingUtilities.isEventDispatchThread())
                answer.await(10, TimeUnit.SECONDS)
                false
            }) {}
        }.use { scene ->
            assertFalse(onTheUiThread.get(10, TimeUnit.SECONDS))
            val waiting = scene.settle(200)
            answer.countDown()
            assertTrue("the missing folder never turned red", scene.settle(600).differsFrom(waiting))
        }
    }

    @Test fun audioOutputDrivesDeviceAndExclusive() {
        val player = FakePlayer()
        GeneralSettingsScene("output", height = 1500, player = player) { AudioOutputSettingsScreen(padding, onBack = {}, onOpenSignalPath = {}) }.use { scene ->
            val shared = scene.shot()
            scene.click(400f, 285f)
            assertEquals("dac", player.preferredOutput.value)
            scene.click(400f, 159f)
            assertNull(player.preferredOutput.value)
            scene.click(400f, 497f)
            assertTrue(player.exclusiveOutput.value)
            assertTrue(scene.shot("-exclusive").inkRows() > shared.inkRows())
            player.preferredOutput.value = "unplugged"
            scene.shot("-disconnected")
            assertTrue(scene.settle().inkRows() > shared.inkRows())
        }
        GeneralSettingsScene("output-light", prefs = UiPrefs(themeMode = ThemeMode.LIGHT)) {
            AudioOutputSettingsScreen(padding, onBack = {}, onOpenSignalPath = {})
        }.use { assertTrue(it.shot().distinctColors() > 20) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun theConverterCanBeChosenWithoutExclusiveMode() {
        val player = object : PlayerController by FakePlayer() { override val exclusiveAvailable = false }
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(840f, 1800f)) {
                setContent {
                    environment.Content {
                        CompositionLocalProvider(LocalPlayer provides player) { AudioOutputSettingsScreen(padding, onBack = {}, onOpenSignalPath = {}) }
                    }
                }
                listOf(R.string.text_mode_a7b93d, R.string.text_integer_dither_bca696).forEach { onNodeWithText(appString(it)).assertDoesNotExist() }
                onNodeWithText(appString(R.string.resampler_title)).performClick()
                onNodeWithText(appString(R.string.resampler_minimum)).performClick()
                waitUntil(timeoutMillis = 5_000) {
                    runBlocking { environment.container.settingsStore.outputRatePolicy.first() }.resampler == ResamplerQuality.MINIMUM_PHASE
                }
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun dsdGoesToTheDacOnlyInExclusiveMode() {
        val player = FakePlayer()
        AccountEnvironment().use { environment ->
            val settings = environment.container.desktopSettings
            runSkikoComposeUiTest(size = Size(840f, 1800f)) {
                setContent {
                    environment.Content {
                        CompositionLocalProvider(LocalPlayer provides player) { AudioOutputSettingsScreen(padding, onBack = {}, onOpenSignalPath = {}) }
                    }
                }
                onNodeWithText(appString(R.string.dop_title)).assertDoesNotExist()
                onNodeWithText(appString(R.string.text_exclusive_mode_01d9b2)).performClick()
                onNodeWithText(appString(R.string.dop_note)).assertDoesNotExist()
                onNodeWithText(appString(R.string.dop_title)).performClick()
                waitUntil(timeoutMillis = 5_000) { runBlocking { settings.dsdOverPcm.first() } }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(appString(R.string.dop_note)).fetchSemanticsNodes().size == 1 }
            }
        }
    }

    @Test fun backupRenders() {
        val dir = createTempDirectory("aurora-backup").toFile()
        try {
            GeneralSettingsScene("backup") {
                val store = LocalDesktopContainer.current.settingsStore
                val manager = remember { BackupManager(store, LocalStore(dir), PlayHistoryStore(dir), dir, dir) }
                BackupScreen(padding, manager, onBack = {}, confirm = {})
            }.use { assertTrue(it.shot().distinctColors() > 10) }
        } finally { dir.deleteRecursively() }
    }
}
