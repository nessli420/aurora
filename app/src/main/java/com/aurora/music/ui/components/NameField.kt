package com.aurora.music.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.ImeAction

/** The one line a small dialog asks for. The keyboard's done key does what the dialog's button does. */
@Composable
internal fun NameField(value: String, onChange: (String) -> Unit, label: String, onDone: () -> Unit, enabled: Boolean = true) =
    OutlinedTextField(value, onChange, enabled = enabled, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onDone() }))
