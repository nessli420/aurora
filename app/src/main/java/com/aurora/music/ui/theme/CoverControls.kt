package com.aurora.music.ui.theme

import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// Cover's own controls, and same-name stand-ins for the material ones that hand over to them.
// Outside cover the stand-ins pass straight through.

@Composable
internal fun CoverSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    // a pale accent needs a dark knob
    val dot = if (checked && colors.primary.luminance() > 0.5f) colors.onPrimary else Color.White
    val knob by animateDpAsState(if (checked) 20.dp else 0.dp, Motion.state(), label = "coverKnob")
    val track by animateColorAsState(if (checked) colors.primary else colors.onSurface.copy(alpha = 0.2f), Motion.state(), label = "coverTrack")
    val toggle = if (onCheckedChange != null) Modifier.toggleable(checked, interactionSource = null, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange) else Modifier
    Box(modifier.then(toggle).padding(vertical = 9.dp).size(50.dp, 30.dp).alpha(if (enabled) 1f else 0.4f).background(track, CircleShape).padding(2.dp), Alignment.CenterStart) {
        Box(Modifier.offset(x = knob).size(26.dp).shadow(2.dp, CircleShape).background(dot, CircleShape))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null, colors: SliderColors = SliderDefaults.colors(), interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    if (!isCoverLook()) return androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished, colors = colors, interactionSource = interactionSource)
    val dragged by interactionSource.collectIsDraggedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val size by animateDpAsState(if (dragged || pressed) 26.dp else 20.dp, Motion.state(), label = "coverThumb")
    val rest = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
    val fill = MaterialTheme.colorScheme.primary
    androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished, colors = colors, interactionSource = interactionSource,
        thumb = { Box(Modifier.size(26.dp), Alignment.Center) { Box(Modifier.size(size).shadow(3.dp, CircleShape).background(if (enabled) Color.White else Color.LightGray, CircleShape)) } },
        track = {
            val span = valueRange.endInclusive - valueRange.start
            val part = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth().height(4.dp).alpha(if (enabled) 1f else 0.4f).drawBehind {
                val round = CornerRadius(this.size.height / 2)
                val done = this.size.width * part
                drawRoundRect(rest, cornerRadius = round)
                drawRoundRect(fill, Offset(if (layoutDirection == LayoutDirection.Rtl) this.size.width - done else 0f, 0f), Size(done, this.size.height), round)
            })
        })
}

@Composable
private fun coverFieldColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    val fill = colors.onSurface.copy(alpha = 0.08f)
    return TextFieldDefaults.colors(
        focusedContainerColor = fill, unfocusedContainerColor = fill, disabledContainerColor = fill, errorContainerColor = colors.error.copy(alpha = 0.14f),
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
    )
}

@Composable
fun OutlinedTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, readOnly: Boolean = false, textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null, placeholder: @Composable (() -> Unit)? = null, leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null, suffix: @Composable (() -> Unit)? = null, supportingText: @Composable (() -> Unit)? = null, isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1, interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape, colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    if (isCoverLook()) androidx.compose.material3.TextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText,
        isError, visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, interactionSource, MaterialTheme.shapes.small, coverFieldColors())
    else androidx.compose.material3.OutlinedTextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText,
        isError, visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, interactionSource, shape, colors)
}

@Composable
fun TextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: @Composable (() -> Unit)? = null, leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null, singleLine: Boolean = false, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = TextFieldDefaults.shape, colors: TextFieldColors = TextFieldDefaults.colors(),
) {
    val cover = isCoverLook()
    androidx.compose.material3.TextField(value, onValueChange, modifier, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon, singleLine = singleLine,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, shape = if (cover) MaterialTheme.shapes.small else shape, colors = if (cover) coverFieldColors() else colors)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null, colors: SelectableChipColors? = null,
) {
    if (!isCoverLook()) return androidx.compose.material3.FilterChip(selected, onClick, label, modifier, enabled, leadingIcon, trailingIcon, colors = colors ?: FilterChipDefaults.filterChipColors())
    val scheme = MaterialTheme.colorScheme
    androidx.compose.material3.FilterChip(selected, onClick, label, modifier, enabled, leadingIcon, trailingIcon, shape = paperSquare(CircleShape), border = null,
        colors = FilterChipDefaults.filterChipColors(containerColor = Color.Transparent, labelColor = scheme.onSurfaceVariant, iconColor = scheme.onSurfaceVariant,
            selectedContainerColor = scheme.onSurface.copy(alpha = 0.12f), selectedLabelColor = scheme.onSurface, selectedLeadingIconColor = scheme.onSurface, selectedTrailingIconColor = scheme.onSurface))
}
