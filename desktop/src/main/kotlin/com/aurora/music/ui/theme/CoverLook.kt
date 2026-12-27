package com.aurora.music.ui.theme

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape

// cover is an android style; the pages both apps share draw their classic look here
fun isCoverLook(): Boolean = false

@Composable
fun Modifier.panel(shape: Shape): Modifier = auroraPanel(shape)

@Composable
fun FilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier,
    trailingIcon: @Composable (() -> Unit)? = null,
) = androidx.compose.material3.FilterChip(selected, onClick, label, modifier, trailingIcon = trailingIcon)

@Composable
fun OutlinedTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    label: @Composable (() -> Unit)? = null, placeholder: @Composable (() -> Unit)? = null, singleLine: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = OutlinedTextFieldDefaults.shape,
) = androidx.compose.material3.OutlinedTextField(value, onValueChange, modifier, enabled, label = label, placeholder = placeholder, singleLine = singleLine,
    keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, shape = shape)
