package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import com.aurora.music.R
import com.aurora.music.data.ThemeStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.LookDivider
import com.aurora.music.ui.components.LookTopBar
import com.aurora.music.ui.components.glass.GlassButton
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.LocalGlassAmbient
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.auroraPanel
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.isGlassTheme
import kotlin.math.abs

// the settings top bar with a menu at its end; a page inside the rack always has its way back
@Composable
internal fun RackTopBar(title: String, inner: Boolean, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val root = LocalSettingsPaneRoots.current?.let { entry == null || entry.id in it } ?: false
    val back = onBack.takeIf { inner || !root }
    if (!isClassicLook()) return LookTopBar(title, back, actions = actions)
    val glass = isGlassTheme()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Row(
        Modifier.fillMaxWidth()
            .then(if (!glass && LocalUiPrefs.current.themeStyle != ThemeStyle.AURORA) Modifier.auroraPanel(RectangleShape) else Modifier)
            .padding(top = topInset + 6.dp, start = if (glass) 16.dp else 8.dp, end = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back == null) Spacer(Modifier.width(if (glass) 4.dp else 12.dp))
        else if (glass) GlassButton(onClick = back, backdrop = LocalGlassAmbient.current, modifier = Modifier.size(44.dp), contentDescription = appString(R.string.text_back_b52b36)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBackIos, null, Modifier.size(20.dp).padding(start = 5.dp), tint = MaterialTheme.colorScheme.onSurface)
        } else IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36)) }
        if (back != null) Spacer(Modifier.width(if (glass) 12.dp else 4.dp))
        Text(title, Modifier.weight(1f), style = if (glass) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall)
        actions()
    }
}

@Composable
internal fun ColumnScope.RackPage(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp).fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
        .padding(bottom = padding.calculateBottomPadding() + 24.dp), content = content)

@Composable
internal fun ColumnScope.RackList(padding: PaddingValues, state: LazyListState, content: LazyListScope.() -> Unit) =
    LazyColumn(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp).fillMaxWidth().weight(1f), state,
        PaddingValues(bottom = padding.calculateBottomPadding() + 24.dp), content = content)

internal class RackAction(val label: String, val enabled: Boolean = true, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
internal fun RackMenu(label: String, modifier: Modifier = Modifier, actions: () -> List<RackAction>) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
            Icon(Icons.Filled.MoreVert, label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            if (open) actions().forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label, color = if (action.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = if (action.enabled) 1f else 0.38f)) },
                    onClick = { open = false; action.onClick() }, enabled = action.enabled, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand))
            }
        }
    }
}

// a row that folds the rest of its group away
@Composable
internal fun RackFold(title: String, summary: String?, open: Boolean, onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) = SettingsGroup {
    RowScaffold(null, title, summary, onToggle) {
        Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, appString(if (open) R.string.text_hide_34d8b6 else R.string.text_show_d97d1e),
            Modifier.padding(start = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsReveal(open, content)
}

// the choice stands under its title, so a long one never squeezes it
@Composable
internal fun RackChoiceRow(title: String, options: List<String>, selected: Int, icon: ImageVector? = null, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        RowScaffold(icon, title, options.getOrElse(selected) { "" }, { open = true }) {
            Icon(Icons.Filled.ArrowDropDown, null, Modifier.padding(start = 12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }, offset = DpOffset(settingsSide(), 0.dp)) {
            options.forEachIndexed { index, label ->
                DropdownMenuItem(text = { Text(label, fontWeight = if (index == selected) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; onSelect(index) }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    trailingIcon = if (index == selected) { { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) } } else null)
            }
        }
    }
}

// a line that starts where the texts of its rows do
@Composable
internal fun RackDivider(start: Dp, visible: Boolean = true) {
    if (!isClassicLook()) return LookDivider()
    Box(Modifier.fillMaxWidth().padding(start = start).height(0.7.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (visible) 0.08f else 0f)))
}

@Composable
internal fun RackNote(text: String) = Text(text, Modifier.padding(horizontal = settingsSide(), vertical = 10.dp),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

// numbers of sound settings: a real minus, and no decimals nobody can hear
internal fun rackNumber(value: Double, unit: String): String {
    if (unit == "ms") return appString(R.string.text_1f_ms_57bb04).format(value).minus()
    val decimals = when (unit) { "%", "°" -> 0; "" -> 2; else -> if (unit == appString(R.string.text_hz_97aaf5) && value >= 20) 0 else 1 }
    if (unit == appString(R.string.text_hz_97aaf5) && value >= 1_000) return appString(R.string.text_2f_khz_720dba).format(value / 1_000)
    val number = "%.${decimals}f".format(value).minus()
    return when (unit) { "%", "°", ":1", "×" -> number + unit; "" -> number; else -> "$number $unit" }
}
internal fun rackDb(value: Float) = if (abs(value) < 0.05f) rackNumber(0.0, appString(R.string.text_db_e44622)) else appString(R.string.text_1f_db_731a6b).format(value).minus()
private fun String.minus() = replace('-', '\u2212')
