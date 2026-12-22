package com.aurora.music.ui.screens.youtube

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.TextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.text.input.ImeAction
import com.aurora.music.ui.testing.EdtScene
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(InternalComposeUiApi::class)
class YouTubeDownloadSearchTest {
    @Test fun enterSearchesOnce() {
        var searches = 0
        EdtScene(320, 90) {
            val focus = remember { FocusRequester() }
            var text by remember { mutableStateOf("a song") }
            TextField(text, { text = it }, Modifier.focusRequester(focus).onEnter { searches++ }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { searches++ }))
            LaunchedEffect(Unit) { focus.requestFocus() }
        }.use { scene ->
            repeat(3) { scene.frame(100).close() }
            for (key in listOf(Key.Enter, Key.NumPadEnter)) {
                searches = 0
                scene.input {
                    sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
                    sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
                }
                scene.frame(100).close()
                assertEquals(1, searches)
            }
            scene.input {
                sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown))
                sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp))
            }
            assertEquals(1, searches)
        }
    }
}
