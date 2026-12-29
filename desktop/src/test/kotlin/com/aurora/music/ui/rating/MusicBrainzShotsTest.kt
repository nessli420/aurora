package com.aurora.music.ui.rating

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.PageLayout
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingTarget
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.layout.LocalPageGutter
import com.aurora.music.ui.screens.settings.IntegrationsSettingsScreen
import com.aurora.music.ui.screens.settings.ListenBrainzIntegrationScreen
import com.aurora.music.ui.screens.settings.MusicBrainzIntegrationScreen
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.edt
import com.aurora.music.ui.testing.saveTo
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.uxaudit.AuditScene
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

// the musicbrainz page in every state, theme, layout and size
class MusicBrainzShotsTest {
    private val dir = System.getenv("AURORA_SHOTS")?.let { File(it, "musicbrainz") }

    @Before fun gate() = assumeTrue(dir != null)

    private class State(val login: FakeMusicBrainzLogin, val typed: Boolean = true, val secret: String = "0123456789abcdef", val outcome: MusicBrainzSignIn? = null, val tap: String? = null, val send: Boolean = true, val average: Boolean = true, val rated: RatingCenter.() -> Unit = {})

    private val states = linkedMapOf(
        "new" to { State(FakeMusicBrainzLogin(), typed = false) },
        "copied" to { State(FakeMusicBrainzLogin(), typed = false, tap = appString(R.string.musicbrainz_redirect, "Redirect URIs")) },
        "typed" to { State(FakeMusicBrainzLogin()) },
        "missing" to { State(FakeMusicBrainzLogin(), typed = false, tap = appString(R.string.musicbrainz_connect)) },
        "waiting" to { State(FakeMusicBrainzLogin(), tap = appString(R.string.musicbrainz_connect)) },
    ) + (MusicBrainzSignIn.entries - MusicBrainzSignIn.DONE).associate { "no-${it.name.lowercase().replace('_', '-')}" to { State(FakeMusicBrainzLogin(), outcome = it, tap = appString(R.string.musicbrainz_connect)) } } + mapOf(
        "asterisks" to { State(FakeMusicBrainzLogin(), secret = "****************", tap = appString(R.string.musicbrainz_connect)) },
        "connected" to { State(FakeMusicBrainzLogin("alex")) { have(31, 7); wait(2) } },
        "off" to { State(FakeMusicBrainzLogin("alex"), send = false, average = false) { have(12, 0); wait(12) } },
        "unrated" to { State(FakeMusicBrainzLogin("alex")) },
        "nameless" to { State(FakeMusicBrainzLogin("")) },
        "refused" to { State(FakeMusicBrainzLogin("alex", refused = true)) { have(31, 7); wait(2) } },
    )

    private fun RatingCenter.wait(count: Int) = runBlocking { accounts.first { it.musicBrainz != null } }.let { repeat(count) { rate(RatingTarget(RatingKind.SONG, "SONG-$it", "$it", "Mara Quinn"), 4) } }

    private fun EdtScene.settle(millis: Long) { val until = System.currentTimeMillis() + millis; while (System.currentTimeMillis() < until) { Thread.sleep(8); frame(48) } }

    private fun shoot(name: String, prefs: UiPrefs, text: Float = 1f, rtl: Boolean = false, sizes: List<Pair<Int, Int>> = listOf(390 to (1000 * text).toInt(), 900 to (860 * text).toInt()),
                      only: Set<String> = states.keys) = AccountEnvironment({ if (rtl) desktopSettings.setLanguageTag("ar") }).use { environment ->
        for ((width, height) in sizes) {
            var state by mutableStateOf(states.values.first()())
            EdtScene(width, height) {
                environment.Content(prefs) {
                    CompositionLocalProvider(
                        LocalDensity provides Density(1f, text), LocalPageGutter provides if (width < 600) 12.dp else 32.dp,
                        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                        LocalClipboardManager provides FakeClipboard(), LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) = Unit },
                    ) {
                        PartLook(AppPart.SETTINGS) {
                            key(state) {
                                val connect = remember { MusicBrainzConnect(state.login, environment.container.scope, environment.container.settingsStore) }
                                val ratings = remember { environment.ratings(state.login).also(state.rated) }
                                MusicBrainzIntegrationScreen(PaddingValues(), onBack = {}, connect, if (state.typed) "b7Qx2mLw9Tn4" to state.secret else "" to "", ratings)
                            }
                        }
                    }
                }
            }.use { scene ->
                for (label in only) {
                    val next = states.getValue(label)()
                    next.outcome?.let(next.login.answer::complete)
                    runBlocking { environment.container.settingsStore.run { setMusicBrainzSend(next.send); setMusicBrainzAverage(next.average) } }
                    edt { state = next }
                    scene.settle(350)
                    if (next.tap != null) {
                        val (x, y) = scene.labels().first { it.first == next.tap }.second
                        scene.click(x, y)
                        scene.settle(350)
                    }
                    scene.frame(16).saveTo(dir, "$name-${if (width < 600) "phone" else "desktop"}-$label")
                }
            }
        }
    }

    private fun layout(layout: Int) = UiPrefs(settingsStyle = layout, pageLayout = layout)

    @Test fun dark() = shoot("dark", UiPrefs())
    @Test fun light() = shoot("light", UiPrefs(themeMode = ThemeMode.LIGHT))
    @Test fun paper() = shoot("paper", UiPrefs(themeStyle = ThemeStyle.PAPER, themeMode = ThemeMode.LIGHT))
    @Test fun glass() = shoot("glass", UiPrefs(themeStyle = ThemeStyle.GLASS))
    @Test fun spotlight() = shoot("spotlight", layout(PageLayout.SPOTLIGHT))
    @Test fun console() = shoot("console", layout(PageLayout.CONSOLE))
    @Test fun drift() = shoot("drift", layout(PageLayout.DRIFT))
    @Test fun cover() = shoot("cover", layout(PageLayout.COVER))
    @Test fun large() = shoot("large", UiPrefs(), text = 2f)

    @Test fun arabic() = try {
        AppStrings.setLocale("ar")
        shoot("arabic", UiPrefs(), rtl = true)
        shoot("arabic-spotlight", layout(PageLayout.SPOTLIGHT), rtl = true)
        shoot("arabic-drift", layout(PageLayout.DRIFT), rtl = true)
    } finally {
        AppStrings.setLocale("")
    }

    // the list and the listenbrainz page, then the page inside the whole app
    @Test fun around() {
        AccountEnvironment().use { environment ->
            for ((name, page) in listOf<Pair<String, @androidx.compose.runtime.Composable () -> Unit>>(
                "list" to { IntegrationsSettingsScreen(PaddingValues(), {}, {}, {}, {}, {}, musicBrainz = MusicBrainzConnect(FakeMusicBrainzLogin("alex"), environment.container.scope, environment.container.settingsStore)) },
                "list-connecting" to { IntegrationsSettingsScreen(PaddingValues(), {}, {}, {}, {}, {}, musicBrainz = remember { MusicBrainzConnect(FakeMusicBrainzLogin(), environment.container.scope, environment.container.settingsStore).apply { start("id", "secret") {} } }) },
                "listenbrainz" to { ListenBrainzIntegrationScreen(PaddingValues()) {} },
            )) EdtScene(390, 700) { environment.Content { CompositionLocalProvider(LocalPageGutter provides 12.dp) { page() } } }.use { it.settle(500); it.frame(16).saveTo(dir, "around-$name") }
        }
        for ((name, layout) in listOf("classic" to PageLayout.CLASSIC, "spotlight" to PageLayout.SPOTLIGHT, "console" to PageLayout.CONSOLE, "drift" to PageLayout.DRIFT, "cover" to PageLayout.COVER))
            AuditScene("musicbrainz-$name", 1440, 900, setup = { settingsStore.setPageLayout(layout) }).use { scene ->
                scene.awaitRoute(Routes.HOME)
                scene.navigate(Routes.SETTINGS_INTEGRATION_MUSICBRAINZ)
                scene.settle(1_800).saveTo(dir, "app-$name")
            }
    }
}
