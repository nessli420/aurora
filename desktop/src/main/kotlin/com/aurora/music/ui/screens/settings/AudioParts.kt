package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.theme.FilterChip
import com.aurora.music.ui.components.WholeWords
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import com.aurora.music.ui.components.SideOrUnder
import com.aurora.music.ui.components.rowLeast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.lookLabelStyle
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.Slider
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.util.parseDecimal
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind

// one thing of a list: a tap opens or uses it, the menu holds the rest
@Composable
internal fun AudioItemRow(title: String, summary: String? = null, selected: Boolean = false, mark: String? = null, enabled: Boolean = true, choice: Boolean = false,
    onClick: (() -> Unit)? = null, side: (@Composable () -> Unit)? = null) {
    val inset = settingsSide()
    val tap = when {
        onClick == null -> Modifier
        choice -> Modifier.selectable(selected, enabled, Role.RadioButton, onClick = onClick)
        else -> Modifier.clickable(enabled, onClick = onClick)
    }
    val row = Modifier.background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent).padding(end = if (side == null) 0.dp else 4.dp)
    SideOrUnder(row, least = rowLeast() + inset, gap = 0.dp, text = {
        Row(Modifier.fillMaxWidth().then(if (onClick != null && enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier).then(tap)
            .heightIn(min = 56.dp).padding(start = inset, top = 10.dp, bottom = 10.dp, end = if (side == null) inset else 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WholeWords(title, style = audioLabel())
                if (!summary.isNullOrBlank()) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (mark != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selected) Icon(Icons.Filled.Check, null, Modifier.padding(end = 4.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(mark, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }, side = { if (side != null) Row(verticalAlignment = Alignment.CenterVertically) { side() } })
}

@Composable
internal fun audioLabel() = if (isClassicLook()) MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium) else lookLabelStyle()

// how a number of a slider is written and typed
internal class AudioTyping(val text: (Float) -> String, val range: ClosedFloatingPointRange<Float>, val value: (Double) -> Float = { it.toFloat() })

// the name on the left, the value on the right and the slider under both; a tap on the value types it
@Composable
internal fun AudioSliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, label: (Float) -> String, typing: AudioTyping? = null,
    toPlace: (Float) -> Float = { it }, fromPlace: (Float) -> Float = { it }, onChange: (Float) -> Unit) = SettingsCell(8.dp) {
    AudioSlider(title, value, range, label, typing, toPlace, fromPlace, onChange = onChange)
}

@Composable
internal fun AudioSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, label: (Float) -> String, typing: AudioTyping? = null,
    toPlace: (Float) -> Float = { it }, fromPlace: (Float) -> Float = { it }, tint: Color = MaterialTheme.colorScheme.primary, onChange: (Float) -> Unit) {
    // drafts the thumb locally so datastore round-trips never make it jump
    var draft by remember { mutableStateOf<Float?>(null) }
    var open by remember { mutableStateOf(false) }
    val shown = (draft ?: value).coerceIn(range)
    SideOrUnder(text = { Text(title, style = audioLabel()) }, side = {
        val number = @Composable { Text(label(shown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (typing == null) number()
        else Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = appString(R.string.audio_type_value, title), role = Role.Button) { open = true }
            .pointerHoverIcon(PointerIcon.Hand).sizeIn(minWidth = 48.dp, minHeight = 48.dp), Alignment.CenterEnd) { number() }
    })
    Slider(value = toPlace(shown), onValueChange = { at -> fromPlace(at).coerceIn(range).also { draft = it; onChange(it) } }, onValueChangeFinished = { draft = null },
        valueRange = toPlace(range.start)..toPlace(range.endInclusive), modifier = Modifier.semantics { contentDescription = title }.pointerHoverIcon(PointerIcon.Hand),
        colors = SliderDefaults.colors(thumbColor = tint, activeTrackColor = tint))
    if (open && typing != null) AudioNumberDialog(title, typing, shown, { open = false }) { open = false; onChange(it) }
}

@Composable
private fun AudioNumberDialog(title: String, typing: AudioTyping, start: Float, onDismiss: () -> Unit, onSave: (Float) -> Unit) {
    var text by remember { mutableStateOf(typing.text(start)) }
    val typed = parseDecimal(text)?.let(typing.value)?.takeIf { it in typing.range }
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(title) }, text = {
        OutlinedTextField(text, { text = it.take(12) }, singleLine = true, isError = typed == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            supportingText = { Text(appString(R.string.audio_type_range, typing.text(typing.range.start), typing.text(typing.range.endInclusive)).replace('-', '−')) },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title })
    }, confirmButton = { TextButton(onClick = { typed?.let(onSave) }, enabled = typed != null) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

internal fun audioPercent(range: ClosedFloatingPointRange<Float> = 0f..1f) = AudioTyping({ "%.0f".format(it * 100) }, range) { (it / 100).toFloat() }
internal fun audioWhole(range: ClosedFloatingPointRange<Float>) = AudioTyping({ "%.0f".format(it) }, range)
internal fun audioTenth(range: ClosedFloatingPointRange<Float>) = AudioTyping({ "%.1f".format(it) }, range)

// chips that wrap, for a handful of short names
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioChips(labels: List<String>, selected: Int, modifier: Modifier = Modifier, onPick: (Int) -> Unit) =
    FlowRow(modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(labelRoom() / 4)) {
        labels.forEachIndexed { index, label ->
            FilterChip(index == selected, { onPick(index) }, { Text(label) }, Modifier.pointerHoverIcon(PointerIcon.Hand))
        }
    }

// a choice inside a dialog
@Composable
internal fun AudioChoiceField(title: String, options: List<String>, selected: Int, none: String = "", enabled: Boolean = true, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
            .clickable(enabled, role = Role.DropdownList) { open = true }.then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                WholeWords(options.getOrElse(selected) { none }, style = MaterialTheme.typography.bodyLarge)
            }
            Icon(Icons.Filled.ArrowDropDown, null, Modifier.padding(start = 8.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            options.forEachIndexed { index, name ->
                DropdownMenuItem(text = { Text(name, fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Normal) }, onClick = { open = false; onSelect(index) },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    trailingIcon = if (index == selected) { { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) } } else null)
            }
        }
    }
}

// a heading with a few lines, in the margins of the rows around it
@Composable
internal fun AudioCard(title: String?, error: Boolean = false, content: @Composable ColumnScope.() -> Unit = {}) = SettingsCell(12.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (title != null) WholeWords(title, style = MaterialTheme.typography.titleMedium.copy(color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface))
        content()
    }
}

@Composable
internal fun AudioLine(text: String, error: Boolean = false) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)

// a name with its reading
@Composable
internal fun AudioReading(name: String, value: String) = SideOrUnder(Modifier.padding(vertical = 2.dp), text = { AudioLine(name) },
    side = { Text(value, style = MaterialTheme.typography.bodyMedium) })

// what is going on right now
@Composable
internal fun AudioBusy(visible: Boolean, text: String) = SettingsReveal(visible) {
    Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

// gap between groups without a heading; field names hang over their top edge
@Composable
internal fun labelRoom(): Dp = (28.dp * (LocalDensity.current.fontScale - 1)).coerceAtLeast(0.dp)

@Composable
internal fun AudioGap() = Spacer(Modifier.height(12.dp))

@Composable
internal fun audioOutputName(route: ProcessingRoute) = if (route.kind == ProcessingRouteKind.IDLE) appString(R.string.text_nothing_playing_13ae37) else route.label
