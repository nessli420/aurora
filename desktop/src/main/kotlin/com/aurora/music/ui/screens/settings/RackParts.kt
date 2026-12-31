package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.Modifier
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
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.FullPageButton
import com.aurora.music.ui.components.PageHeader
import com.aurora.music.ui.components.LookDivider
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.layout.LocalPageGutter
import kotlin.math.abs

// the settings top bar with a menu at its end; a page inside the rack always has its way back
@Composable
internal fun RackTopBar(title: String, inner: Boolean, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    val gutter = LocalPageGutter.current
    val expand = LocalSettingsPaneExpand.current
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val root = LocalSettingsPaneRoots.current?.let { entry == null || entry.id in it } ?: false
    val route = entry?.destination?.route
    Box(Modifier.fillMaxWidth().padding(start = gutter, end = gutter, bottom = 4.dp)) {
        PageHeader(title, onBack = if (inner || !root) onBack else null) {
            Row(Modifier.offset(x = 12.dp)) {
                actions()
                if (expand != null && route != null) FullPageButton({ expand(route) })
            }
        }
    }
}

@Composable
internal fun ColumnScope.RackPage(padding: PaddingValues, content: @Composable ColumnScope.() -> Unit) = SettingsScroll(padding, content = content)

@Composable
internal fun ColumnScope.RackList(padding: PaddingValues, state: LazyListState, content: LazyListScope.() -> Unit) = SettingsList(padding, state, content = content)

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
