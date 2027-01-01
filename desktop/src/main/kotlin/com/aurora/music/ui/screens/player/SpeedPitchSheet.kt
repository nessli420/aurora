package com.aurora.music.ui.screens.player

import androidx.compose.foundation.verticalScroll
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.rememberScrollState
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import com.aurora.music.ui.theme.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.desktop.audio.MAX_PITCH
import com.aurora.music.ui.screens.settings.SegmentedChoice
import com.aurora.music.ui.theme.Motion
import kotlin.math.roundToInt

// the tab you used last, for as long as the app runs
private var lastTab = 0

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedPitchSheet(
    speed: Float,
    onSpeed: (Float) -> Unit,
    onReset: () -> Unit,
    keepPitch: Boolean = true,
    onKeepPitch: ((Boolean) -> Unit)? = null,
    pitch: Int = 0,
    onPitch: (Int) -> Unit = {},
    onOpenReverbSettings: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by remember { mutableIntStateOf(lastTab) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(appString(R.string.text_playback_controls_5ee1ab), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            SegmentedChoice(listOf(appString(R.string.text_speed_2d2cb0), appString(R.string.reverb_title)), tab) { tab = it; lastTab = it }
            Spacer(Modifier.height(20.dp))

            AnimatedContent(tab, transitionSpec = { fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) }, label = "controlsTab") { shown ->
                if (shown == 1) com.aurora.music.ui.screens.settings.ReverbQuickControls(onOpenReverbSettings)
                else Column {
                    ControlBlock(
                        icon = { Icon(Icons.Filled.Speed, null, tint = MaterialTheme.colorScheme.primary) },
                        title = appString(R.string.text_speed_2d2cb0),
                        value = "${"%.2f".format(speed)}x",
                    ) {
                        Slider(
                            value = speed,
                            onValueChange = onSpeed,
                            valueRange = 0.5f..2.0f,
                            steps = 29,
                            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary),
                        )
                        QuickPicks(listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f), speed) { onSpeed(it) }
                    }

                    if (onKeepPitch != null) {
                        Spacer(Modifier.height(16.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(appString(R.string.text_match_pitch_to_speed_ccd7ca), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(appString(R.string.text_pitch_follows_speed_like_a_turntable_c2a28f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = !keepPitch,
                                onCheckedChange = { onKeepPitch(!it) },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                colors = SwitchDefaults.colors(checkedThumbColor = MaterialTheme.colorScheme.onPrimary, checkedTrackColor = MaterialTheme.colorScheme.primary),
                            )
                        }
                        AnimatedVisibility(keepPitch, enter = fadeIn(Motion.enter()) + expandVertically(Motion.enter()), exit = fadeOut(Motion.exit()) + shrinkVertically(Motion.exit())) {
                            Column {
                                Spacer(Modifier.height(16.dp))
                                ControlBlock(
                                    icon = { Icon(Icons.Filled.GraphicEq, null, tint = MaterialTheme.colorScheme.tertiary) },
                                    title = appString(R.string.text_pitch_a6c2d0),
                                    // a sign would move to the other end in arabic
                                    value = "\u2066${"%+d".format(pitch)} st\u2069",
                                ) {
                                    Slider(
                                        value = pitch.toFloat(),
                                        onValueChange = { onPitch(it.roundToInt()) },
                                        valueRange = -MAX_PITCH.toFloat()..MAX_PITCH.toFloat(),
                                        steps = MAX_PITCH * 2 - 1,
                                        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.tertiary, activeTrackColor = MaterialTheme.colorScheme.tertiary),
                                    )
                                }
                            }
                        }
                    }

                    TextButton(onClick = onReset, modifier = Modifier.align(Alignment.End).padding(top = 8.dp).pointerHoverIcon(PointerIcon.Hand)) {
                        Text(appString(R.string.text_reset_to_default_39c90e))
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlBlock(
    icon: @Composable () -> Unit,
    title: String,
    value: String,
    content: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    content()
}

@Composable
private fun QuickPicks(options: List<Float>, selected: Float, onPick: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { opt ->
            val active = kotlin.math.abs(opt - selected) < 0.001f
            val fill by animateColorAsState(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, Motion.state(), label = "pickFill")
            val ink by animateColorAsState(if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "pickInk")
            Box(
                Modifier
                    .weight(1f)
                    .paperClip(RoundedCornerShape(50))
                    .background(fill)
                    .clickable { onPick(opt) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    formatMultiplier(opt),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun formatMultiplier(v: Float): String {
    val s = if (v % 1f == 0f) v.toInt().toString() else v.toString().trimEnd('0').trimEnd('.')
    return "${s}x"
}
