package com.aurora.music.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
    OutlinedTextField(field.copy(text = value), { field = it; if (it.text != value) onChange(it.text) }, modifier.focusRequester(focus),
        enabled = enabled, label = { Text(label) }, singleLine = true, shape = shape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }))
}
