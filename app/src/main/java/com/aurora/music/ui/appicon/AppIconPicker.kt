package com.aurora.music.ui.appicon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.PressScaleIndication
import com.aurora.music.ui.theme.ThemeIdentities

@Composable
fun AppIconPicker() {
    val context = LocalContext.current
    var current by remember { mutableStateOf(AppIcons.current(context)) }
    var selected by remember { mutableStateOf(AppIcons.selected(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                current = AppIcons.current(context)
                selected = AppIcons.selected(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val iconPx = with(LocalDensity.current) { 56.dp.roundToPx() }

    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppIcon.entries.forEach { icon ->
                val isSelected = icon == selected
                val bitmap = remember(icon, iconPx) {
                    ContextCompat.getDrawable(context, icon.icon)?.toBitmap(iconPx, iconPx)?.asImageBitmap()
                }
                // the first icon is the app's own, not only that of the classic theme
                val name = if (icon == AppIcon.AURORA) appString(R.string.text_aurora_eeee9b) else ThemeIdentities.firstOrNull { it.id == icon.themeStyle }?.name.orEmpty()
                val edge by animateColorAsState(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, Motion.state(), label = "iconEdge")
                val edgeWidth by animateDpAsState(if (isSelected) 2.dp else 1.dp, Motion.state(), label = "iconEdgeWidth")
                val ink by animateColorAsState(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "iconLabel")
                Column(
                    Modifier.weight(1f)
                        .clip(MaterialTheme.shapes.medium)
                        .border(edgeWidth, edge, MaterialTheme.shapes.medium)
                        .selectable(selected = isSelected, interactionSource = null, indication = PressScaleIndication, role = Role.RadioButton) {
                            AppIcons.select(context, icon)
                            selected = icon
                        }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // five icons don't fit at a fixed 56dp on a narrow phone, so they shrink to their tile
                    if (bitmap != null) Image(bitmap, contentDescription = null, modifier = Modifier.sizeIn(maxWidth = 56.dp).fillMaxWidth().aspectRatio(1f))
                    Text(
                        name,
                        style = MaterialTheme.typography.labelMedium,
                        color = ink,
                        maxLines = 2,
                        minLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        // one child for both lines so the hidden notice adds no gap of its own
        Column {
            AnimatedVisibility(selected != current, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()),
                exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
                Text(appString(R.string.app_icon_pending), Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(appString(R.string.app_icon_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
