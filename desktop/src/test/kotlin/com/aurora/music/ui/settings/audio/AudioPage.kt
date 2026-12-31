package com.aurora.music.ui.settings.audio

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.SettingsStore
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import kotlinx.coroutines.runBlocking

@OptIn(ExperimentalTestApi::class)
internal fun audioPage(seed: suspend SettingsStore.() -> Unit = {}, page: @Composable () -> Unit, test: AudioPage.(SettingsStore) -> Unit) {
    AccountEnvironment({ settingsStore.seed() }).use { environment ->
        runSkikoComposeUiTest(size = Size(412f, 900f)) {
            setContent { environment.Content { page() } }
            AudioPage(this).test(environment.container.settingsStore)
        }
    }
}

@OptIn(ExperimentalTestApi::class)
internal class AudioPage(val ui: ComposeUiTest) {
    fun shows(text: String) = ui.waitUntil(text, 20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    fun shows(id: Int, vararg args: Any) = shows(appString(id, *args))
    fun press(text: String) { shows(text); ui.onNodeWithText(text).performClick() }
    fun press(id: Int) = press(appString(id))
    // rows of chips scroll sideways, the page itself up and down
    val list get() = ui.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    fun reach(id: Int) { list.performScrollToNode(hasText(appString(id))); press(id) }
    fun menu(name: String) = icon(appString(R.string.text_actions_for_cf6f1b, name))
    fun icon(name: String) = ui.onNodeWithContentDescription(name).performClick()
    fun until(what: String, done: suspend () -> Boolean) = ui.waitUntil(what, 20_000) { runBlocking { done() } }
}
