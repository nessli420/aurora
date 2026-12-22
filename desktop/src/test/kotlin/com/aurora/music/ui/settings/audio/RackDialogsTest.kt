package com.aurora.music.ui.settings.audio

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import com.aurora.music.R
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackChannel
import com.aurora.music.data.RackInput
import com.aurora.music.data.RackNodeKind
import com.aurora.music.localization.appString
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.screens.settings.RackRoutingDialog
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class RackDialogsTest {
    private val stages = listOf(ProcessingRackNode("one", "One", RackNodeKind.GAIN), ProcessingRackNode("two", "Two", RackNodeKind.EQ))

    private fun dialog(content: @Composable () -> Unit, test: ComposeUiTest.() -> Unit) {
        AccountEnvironment().use { environment ->
            runSkikoComposeUiTest(size = Size(840f, 1400f)) {
                setContent { environment.Content { content() } }
                test()
            }
        }
    }

    private fun ComposeUiTest.press(text: String) { onNodeWithText(text).performClick() }

    @Test fun savingUntouchedSerialRoutingKeepsItSerial() {
        val saved = mutableListOf<List<RackInput>?>()
        dialog({ RackRoutingDialog("Inputs", stages, null, onDismiss = {}, onSave = { saved += it }) }) { press(appString(R.string.text_save_efc007)) }
        assertEquals(listOf<List<RackInput>?>(null), saved)
    }

    @Test fun routingThatWasChosenIsSavedEvenWhenItLooksSerial() {
        val chosen = listOf(RackInput("two"))
        val saved = mutableListOf<List<RackInput>?>()
        dialog({ RackRoutingDialog("Inputs", stages, chosen, onDismiss = {}, onSave = { saved += it }) }) { press(appString(R.string.text_save_efc007)) }
        assertEquals(listOf<List<RackInput>?>(chosen), saved)
        dialog({ RackRoutingDialog("Inputs", stages, null, onDismiss = {}, onSave = { saved += it }) }) {
            press(appString(R.string.text_stereo_f4f390))
            press(appString(R.string.text_mid_9a6af7))
            press(appString(R.string.text_save_efc007))
        }
        assertEquals(listOf(RackInput("two", RackChannel.MID)), saved.last())
    }
}
