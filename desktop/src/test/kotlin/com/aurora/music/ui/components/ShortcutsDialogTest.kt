package com.aurora.music.ui.components

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.desktop.platform.VolumeKeys
import com.aurora.music.desktop.ui.EverywhereKeys
import com.aurora.music.desktop.ui.Shortcut
import com.aurora.music.desktop.ui.ShortcutKeys
import com.aurora.music.ui.auth.AccountEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class ShortcutsDialogTest {
    @OptIn(ExperimentalTestApi::class)
    @Test fun theKeysForEveryAppAreListedWhileTheyWork() {
        assumeTrue(VolumeKeys.supported)
        AccountEnvironment().use { environment ->
            val keys = environment.container.volumeKeys
            runSkikoComposeUiTest(size = Size(840f, 1000f)) {
                setContent { environment.Content { ShortcutsDialog(onDismiss = {}) } }
                fun shows(count: Int) = EverywhereKeys.values.forEach { key ->
                    waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(key)).fetchSemanticsNodes().size == count }
                }
                onNode(hasText(ShortcutKeys.getValue(Shortcut.VOLUME_UP).first())).assertExists()
                shows(0)
                val listening = CoroutineScope(Dispatchers.Default).launch { keys.presses.collect {} }
                try {
                    waitUntil(timeoutMillis = 5_000) { keys.state.value != VolumeKeys.State.OFF }
                    assumeTrue("another app has the keys", keys.state.value == VolumeKeys.State.READY)
                    shows(1)
                } finally {
                    runBlocking { listening.cancelAndJoin() }
                }
                shows(0)
            }
        }
    }
}
