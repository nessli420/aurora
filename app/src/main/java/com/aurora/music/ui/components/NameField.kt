package com.aurora.music.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.theme.OutlinedTextField

/** The one line a small dialog asks for, or a few with [lines]. The keyboard's done key does what the dialog's button does. */
@Composable
internal fun NameField(value: String, onChange: (String) -> Unit, label: String, onDone: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, shape: Shape = OutlinedTextFieldDefaults.shape, lines: IntRange = 1..1) {
    val single = lines.last == 1
    OutlinedTextField(value, onChange, modifier, enabled = enabled, label = { Text(label) }, singleLine = single, minLines = lines.first, maxLines = lines.last, shape = shape,
        keyboardOptions = if (single) KeyboardOptions(imeAction = ImeAction.Done) else KeyboardOptions.Default, keyboardActions = KeyboardActions(onDone = { onDone() }))
}

/** How far the label of a [NameField] sticks out above its outline. */
@Composable
internal fun nameFieldOverhang(): Dp = 8.dp
