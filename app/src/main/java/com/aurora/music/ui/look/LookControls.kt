package com.aurora.music.ui.theme

import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.graphics.luminance
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout

// Same-name stand-ins for the material controls: every layout but classic draws its own, classic passes straight through.

@Composable
internal fun LookSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val look = look()
    val colors = MaterialTheme.colorScheme
    val on by animateFloatAsState(if (checked) 1f else 0f, Motion.state(), label = "lookSwitch")
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // a click takes the focus too, but only the keyboard needs to see where it is
    var clicked by remember { mutableStateOf(false) }
    LaunchedEffect(focused) { if (!focused) clicked = false }
    val watch = Modifier.onPreviewKeyEvent { clicked = false; false }.pointerInput(Unit) {
        awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) clicked = true }
    }
    val toggle = if (onCheckedChange != null) Modifier.toggleable(checked, interactionSource = interaction, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange) else Modifier
    val rest = colors.onSurface.copy(alpha = 0.2f)
    val box = modifier.then(if (onCheckedChange != null) watch else Modifier).then(toggle).pointerHoverIcon(PointerIcon.Hand).padding(vertical = 9.dp).alpha(if (enabled) 1f else 0.4f)
        .then(if (focused && !clicked) Modifier.border(2.dp, colors.onSurface, if (look == PageLayout.CONSOLE) RoundedCornerShape(8.dp) else CircleShape) else Modifier)
    @Composable
    fun Knob(size: Dp, travel: Dp, look: Modifier) = Box(Modifier.offset(x = travel * on).size(size).then(look))
    when (look) {
        // the same inverse fill as its buttons
        PageLayout.SPOTLIGHT -> Box(box.size(52.dp, 30.dp).background(lerp(rest, colors.inverseSurface, on), CircleShape).padding(4.dp), Alignment.CenterStart) {
            Knob(22.dp, 22.dp, Modifier.background(lerp(colors.onSurface, colors.inverseOnSurface, on), CircleShape))
        }
        PageLayout.CONSOLE -> Box(box.size(48.dp, 28.dp).border(1.dp, lerp(colors.outline, colors.primary, on), RoundedCornerShape(8.dp))
            .background(colors.primary.copy(alpha = on), RoundedCornerShape(8.dp)).padding(5.dp), Alignment.CenterStart) {
            Knob(18.dp, 20.dp, Modifier.background(lerp(colors.onSurfaceVariant, colors.onPrimary, on), RoundedCornerShape(4.dp)))
        }
        // a dot that slides along a line
        PageLayout.DRIFT -> Box(box.size(46.dp, 30.dp).drawBehind {
            drawLine(lerp(colors.outline, colors.primary, on), Offset(2.dp.toPx(), size.height / 2), Offset(size.width - 2.dp.toPx(), size.height / 2), 3.dp.toPx(), StrokeCap.Round)
        }, Alignment.CenterStart) {
            Knob(22.dp, 24.dp, Modifier.background(lerp(solidColors().background.copy(alpha = 1f), colors.primary, on), CircleShape).border(2.dp, lerp(colors.onSurfaceVariant, colors.primary, on), CircleShape))
        }
        else -> Box(box.size(50.dp, 30.dp).background(lerp(rest, colors.primary, on), CircleShape).padding(2.dp), Alignment.CenterStart) {
            // a pale accent needs a dark knob
            Knob(26.dp, 20.dp, Modifier.shadow(2.dp, CircleShape).background(if (checked && colors.primary.luminance() > 0.5f) colors.onPrimary else Color.White, CircleShape))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null, colors: SliderColors = SliderDefaults.colors(), interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    if (isClassicLook()) return androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished, colors = colors, interactionSource = interactionSource)
    val look = look()
    val scheme = MaterialTheme.colorScheme
    val dragged by interactionSource.collectIsDraggedAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val held by animateFloatAsState(if (dragged || pressed) 1f else 0f, Motion.state(), label = "lookThumb")
    val spotlight = look == PageLayout.SPOTLIGHT
    val console = look == PageLayout.CONSOLE
    val rest = scheme.onSurface.copy(alpha = 0.18f)
    val fill = if (spotlight) scheme.onSurface else scheme.primary
    val height = when (look) { PageLayout.SPOTLIGHT -> 10.dp; PageLayout.DRIFT -> 3.dp; else -> 4.dp }
    androidx.compose.material3.Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps,
        onValueChangeFinished = onValueChangeFinished, colors = colors, interactionSource = interactionSource,
        thumb = { Box(Modifier.size(26.dp), Alignment.Center) {
            when (look) {
                PageLayout.SPOTLIGHT -> Box(Modifier.size(22.dp + 4.dp * held).background(solidColors().background.copy(alpha = 1f), CircleShape).padding(3.dp).background(fill, CircleShape))
                PageLayout.CONSOLE -> Box(Modifier.size(5.dp, 20.dp + 6.dp * held).background(scheme.onSurface, RoundedCornerShape(2.dp)))
                PageLayout.DRIFT -> Box(Modifier.size(14.dp + 8.dp * held).background(fill, CircleShape))
                else -> Box(Modifier.size(20.dp + 6.dp * held).shadow(3.dp, CircleShape).background(if (enabled) Color.White else Color.LightGray, CircleShape))
            }
        } },
        track = {
            val span = valueRange.endInclusive - valueRange.start
            val part = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
            Box(Modifier.fillMaxWidth().height(height).alpha(if (enabled) 1f else 0.4f).drawBehind {
                val round = CornerRadius(if (console) 1.dp.toPx() else this.size.height / 2)
                val done = this.size.width * part
                drawRoundRect(rest, cornerRadius = round)
                drawRoundRect(fill, Offset(if (layoutDirection == LayoutDirection.Rtl) this.size.width - done else 0f, 0f), Size(done, this.size.height), round)
            })
        })
}

// a soft fill in spotlight and cover, only a line in drift
@Composable
internal fun lookFieldColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    val line = look() == PageLayout.DRIFT
    val fill = if (line) Color.Transparent else colors.onSurface.copy(alpha = 0.08f)
    return TextFieldDefaults.colors(
        focusedContainerColor = fill, unfocusedContainerColor = fill, disabledContainerColor = fill, errorContainerColor = if (line) fill else colors.error.copy(alpha = 0.14f),
        focusedIndicatorColor = if (line) colors.primary else Color.Transparent, unfocusedIndicatorColor = if (line) colors.outline else Color.Transparent,
        disabledIndicatorColor = if (line) colors.outlineVariant else Color.Transparent, errorIndicatorColor = if (line) colors.error else Color.Transparent,
    )
}

@Composable
internal fun lookFieldShape(): Shape = when (look()) {
    PageLayout.SPOTLIGHT -> MaterialTheme.shapes.large
    PageLayout.DRIFT -> RectangleShape
    else -> MaterialTheme.shapes.small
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
    val look = look()
    // console frames everything it holds, fields too
    if (look == PageLayout.CLASSIC || look == PageLayout.CONSOLE) androidx.compose.material3.OutlinedTextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
        prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, interactionSource,
        if (look == PageLayout.CLASSIC) shape else lookFieldShape(), colors)
    else androidx.compose.material3.TextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText,
        isError, visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, interactionSource, lookFieldShape(), lookFieldColors())
}

@Composable
fun TextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: @Composable (() -> Unit)? = null, leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null, singleLine: Boolean = false, keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = TextFieldDefaults.shape, colors: TextFieldColors = TextFieldDefaults.colors(),
) {
    if (look() == PageLayout.CONSOLE) return OutlinedTextField(value, onValueChange, modifier, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon, singleLine = singleLine,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions)
    val classic = isClassicLook()
    androidx.compose.material3.TextField(value, onValueChange, modifier, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon, singleLine = singleLine,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, shape = if (classic) shape else lookFieldShape(), colors = if (classic) colors else lookFieldColors())
}

// [action] is a chip that does something, which needs a ground in the styles whose choices are bare words
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null, trailingIcon: @Composable (() -> Unit)? = null, colors: SelectableChipColors? = null, action: Boolean = false,
) {
    val look = look()
    if (look == PageLayout.CLASSIC) return androidx.compose.material3.FilterChip(selected, onClick, label, modifier, enabled, leadingIcon, trailingIcon, colors = colors ?: FilterChipDefaults.filterChipColors())
    val scheme = MaterialTheme.colorScheme
    val console = look == PageLayout.CONSOLE
    val picked = when (look) {
        PageLayout.SPOTLIGHT -> scheme.inverseSurface
        PageLayout.CONSOLE -> scheme.onSurface.copy(alpha = 0.1f)
        PageLayout.DRIFT -> if (action) scheme.onSurface.copy(alpha = 0.08f) else Color.Transparent
        else -> scheme.onSurface.copy(alpha = if (action) 0.2f else 0.12f)
    }
    val ink = if (look == PageLayout.SPOTLIGHT) scheme.inverseOnSurface else scheme.onSurface
    val rule = scheme.primary
    androidx.compose.material3.FilterChip(selected, onClick, label,
        if (selected && look == PageLayout.DRIFT) modifier.drawBehind { drawRect(rule, Offset(8.dp.toPx(), size.height - 5.dp.toPx()), Size(size.width - 16.dp.toPx(), 3.dp.toPx())) } else modifier,
        enabled, leadingIcon, trailingIcon, shape = if (console) MaterialTheme.shapes.extraSmall else paperSquare(CircleShape),
        border = if (console) BorderStroke(1.dp, if (selected) scheme.onSurface else scheme.outlineVariant) else null,
        colors = FilterChipDefaults.filterChipColors(containerColor = if (look == PageLayout.SPOTLIGHT || action && !console) scheme.onSurface.copy(alpha = 0.08f) else Color.Transparent,
            labelColor = scheme.onSurfaceVariant, iconColor = scheme.onSurfaceVariant,
            selectedContainerColor = picked, selectedLabelColor = ink, selectedLeadingIconColor = ink, selectedTrailingIconColor = ink))
}
