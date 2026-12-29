package com.aurora.music.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextField
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.lookFieldColors
import com.aurora.music.ui.theme.lookFieldShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue

/** The one line a small dialog asks for. It has the keyboard as soon as the dialog opens, and enter does what the dialog's button does. */
@Composable
internal fun NameField(value: String, onChange: (String) -> Unit, label: String, onDone: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, shape: Shape = OutlinedTextFieldDefaults.shape) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(enabled) { if (enabled) runCatching { focus.requestFocus() } }
    // starts behind a name that is there already
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val change = { typed: TextFieldValue -> field = typed; if (typed.text != value) onChange(typed.text) }
    val keys = KeyboardOptions(imeAction = ImeAction.Done)
    val done = KeyboardActions(onDone = { onDone() })
    val look = look()
    if (look == PageLayout.CLASSIC || look == PageLayout.CONSOLE) OutlinedTextField(field.copy(text = value), change, modifier.focusRequester(focus), enabled = enabled, label = { Text(label) },
        singleLine = true, shape = if (look == PageLayout.CLASSIC) shape else lookFieldShape(), keyboardOptions = keys, keyboardActions = done)
    else TextField(field.copy(text = value), change, modifier.focusRequester(focus), enabled = enabled, label = { Text(label) },
        singleLine = true, shape = lookFieldShape(), colors = lookFieldColors(), keyboardOptions = keys, keyboardActions = done)
}
