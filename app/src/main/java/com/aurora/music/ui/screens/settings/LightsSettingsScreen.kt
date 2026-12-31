package com.aurora.music.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.SeekStyle
import com.aurora.music.data.ThemeMode
import com.aurora.music.data.ThemeStyle
import com.aurora.music.data.UiPrefs
import com.aurora.music.lights.LightsColorSource
import com.aurora.music.lights.LightsColors
import com.aurora.music.lights.LightsPalette
import com.aurora.music.lights.LightsPrefs
import com.aurora.music.lights.LightsScheme
import com.aurora.music.lights.LightsShape
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.Waveform
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.lights.LightsHeader
import com.aurora.music.ui.lights.LightsSeek
import com.aurora.music.ui.lights.LightsState
import com.aurora.music.ui.lights.LightsTile
import com.aurora.music.ui.lights.LocalLights
import com.aurora.music.ui.lights.LocalLightsStill
import com.aurora.music.ui.lights.lightsTarget
import com.aurora.music.ui.lights.rememberLightsAwake
import com.aurora.music.ui.lights.rememberLightsStill
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.PressScaleIndication
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun LightsSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val store = (LocalContext.current.applicationContext as AuroraApplication).container.settingsStore
    val prefs by store.uiPrefs.collectAsStateWithLifecycle(initialValue = LocalUiPrefs.current)
    val scope = rememberCoroutineScope()
    // one value for the whole page, so a switch never writes back an older slider
    val live = rememberLiveValue(prefs.lights) { store.setLights(it) }
    val lights = live.local ?: prefs.lights
    var before by remember { mutableStateOf<UiPrefs?>(null) }
    fun change(edit: LightsPrefs.() -> LightsPrefs) { before = null; live.set((live.local ?: prefs.lights).edit()) }

    val dark = MaterialTheme.colorScheme.onBackground.luminance() > .5f
    val amoled = prefs.themeMode == ThemeMode.AMOLED
    val state = rememberPreviewLights(lightsTarget(lights, LocalLights.current.cover, dark, amoled))
    CompositionLocalProvider(LocalLights provides state) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // stays in view while the settings scroll, where there is room for both
            val pinned = maxHeight >= 640.dp
            val preview: @Composable () -> Unit = { LightsPreview(prefs, lights, Modifier.padding(horizontal = settingsSide()).padding(top = 4.dp, bottom = 8.dp)) }
            Column(Modifier.fillMaxWidth()) {
                SettingsTopBar(appString(R.string.theme_lights_name), onBack)
                if (pinned) preview()
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
                    if (!pinned) item { preview() }

                    item { SettingsSectionTitle(appString(R.string.theme_lights_colours)) }
                    item {
                        SegmentedRow(appString(R.string.text_source_6da13a), listOf(appString(R.string.theme_lights_palette), appString(R.string.theme_lights_cover), appString(R.string.text_custom_081ae3)), lights.colorSource) { i ->
                            change { copy(colorSource = i) }
                        }
                    }
                    item {
                        SettingsReveal(lights.colorSource == LightsColorSource.PALETTE) {
                            LightsPictures(LightsPalette.ALL.map { paletteName(it) }, LightsPalette.ALL.indexOf(lights.palette), columns = 3, height = 60.dp, onSelect = { i -> change { copy(palette = LightsPalette.ALL[i]) } }) { i, modifier ->
                                val id = LightsPalette.ALL[i]
                                LightsTile(TILE_SEED, modifier.farther(3f), remember(id, dark, amoled) { LightsColors.palette(id, dark, amoled) }, PLAIN)
                            }
                        }
                        SettingsReveal(lights.colorSource == LightsColorSource.COVER) {
                            Text(appString(R.string.theme_lights_cover_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 4.dp))
                        }
                        SettingsReveal(lights.colorSource == LightsColorSource.OWN) {
                            CustomColorPicker(lights.ownMain, appString(R.string.theme_lights_main), onMove = { change { copy(ownMain = it) } })
                            CustomColorPicker(lights.ownSecond, appString(R.string.theme_lights_second), onMove = { change { copy(ownSecond = it) } })
                        }
                    }

                    item { SettingsSectionTitle(appString(R.string.theme_lights_shape)) }
                    item {
                        LightsPictures(listOf(appString(R.string.theme_lights_folds), appString(R.string.theme_lights_veil), appString(R.string.theme_lights_pillars)), lights.shape, columns = 3, height = 84.dp, onSelect = { i -> change { copy(shape = i) } }) { i, modifier ->
                            LightsTile(TILE_SEED, modifier.farther(2f), prefs = SHAPES[i])
                        }
                    }
                    item { PercentRow(appString(R.string.text_brightness_e1a2b6), lights.brightness, LightsPrefs.BRIGHTNESS) { change { copy(brightness = it) } } }
                    item { PercentRow(appString(R.string.theme_lights_height), lights.height, LightsPrefs.HEIGHT) { change { copy(height = it) } } }
                    item { PercentRow(appString(R.string.theme_lights_movement), lights.movement, LightsPrefs.MOVEMENT, none = appString(R.string.theme_lights_still)) { change { copy(movement = it) } } }
                    item {
                        SettingsReveal(lights.movement > 0f) {
                            SettingsSwitchRow(title = appString(R.string.theme_lights_music), subtitle = appString(R.string.theme_lights_music_summary), checked = lights.withMusic) { v -> change { copy(withMusic = v) } }
                        }
                    }

                    item { SettingsSectionTitle(appString(R.string.theme_lights_landscape)) }
                    item {
                        SettingsCell(6.dp) {
                            SegmentedChoice(listOf(appString(R.string.theme_lights_mountains), appString(R.string.theme_lights_sea), appString(R.string.text_none_6eef66)), lights.landscape) { i -> change { copy(landscape = i) } }
                        }
                    }
                    item {
                        SettingsSwitchRow(title = appString(R.string.theme_lights_stars), subtitle = appString(R.string.theme_lights_stars_summary), checked = lights.stars) { v -> change { copy(stars = v) } }
                    }

                    item { SettingsSectionTitle(appString(R.string.theme_lights_where)) }
                    item { SettingsSwitchRow(title = appString(R.string.text_home_70f8bb), checked = lights.onHome) { v -> change { copy(onHome = v) } } }
                    item { SettingsSwitchRow(title = appString(R.string.text_miniplayer_4adff2), checked = lights.inMiniPlayer) { v -> change { copy(inMiniPlayer = v) } } }
                    item { SeekStyleRow(prefs) { style -> before = null; scope.launch { store.setPlayerSeekStyle(style) } } }

                    item {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = lights != PLAIN || prefs.playerSeekStyle != SeekStyle.LIGHTS, onClick = {
                                before = prefs.copy(lights = lights)
                                live.pending.value = null
                                live.local = PLAIN
                                scope.launch { store.resetLights() }
                            }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.theme_lights_reset)) }
                            before?.let { old ->
                                TextButton(onClick = {
                                    before = null
                                    live.set(old.lights)
                                    if (old.playerSeekStyle != SeekStyle.LIGHTS) scope.launch { store.setPlayerSeekStyle(old.playerSeekStyle) }
                                }, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) { Text(appString(R.string.text_undo_39fc72)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

// lights are only offered with the theme they belong to
@Composable
internal fun SeekStyleRow(prefs: UiPrefs, onSelect: (Int) -> Unit) {
    val styles = listOfNotNull(SeekStyle.LIGHTS.takeIf { prefs.themeStyle == ThemeStyle.LIGHTS }, SeekStyle.WAVEFORM, SeekStyle.BAR)
    SegmentedRow(appString(R.string.text_seek_bar_0030d0), styles.map {
        appString(when (it) { SeekStyle.LIGHTS -> R.string.theme_lights_seek; SeekStyle.BAR -> R.string.text_bar_e496fd; else -> R.string.text_waveform_200f14 })
    }, styles.indexOf(prefs.playerSeekStyle)) { i -> onSelect(styles[i]) }
}

@Composable
private fun paletteName(id: Int): String = appString(when (id) {
    LightsPalette.BOREALIS -> R.string.theme_lights_borealis
    LightsPalette.VIOLET -> R.string.text_violet_ddcd2f
    LightsPalette.EMBER -> R.string.theme_lights_ember
    LightsPalette.ICE -> R.string.theme_lights_ice
    LightsPalette.GOLD -> R.string.theme_lights_gold
    else -> R.string.text_aurora_eeee9b
})

// whole percents, so the default can be hit again
@Composable
private fun PercentRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, none: String? = null, onChange: (Float) -> Unit) {
    val percent = (value * 100).roundToInt()
    DirectSliderRow(title, if (percent == 0 && none != null) none else "$percent%", value, range) { onChange((it * 100).roundToInt() / 100f) }
}

// drawn for a larger space and shrunk into its own, since the second lights only show in a wide sky
private fun Modifier.farther(times: Float): Modifier = layout { measurable, limits ->
    val seen = measurable.measure(Constraints.fixed((limits.maxWidth * times).roundToInt(), (limits.maxHeight * times).roundToInt()))
    layout(limits.maxWidth, limits.maxHeight) { seen.placeWithLayer(0, 0) { scaleX = 1 / times; scaleY = 1 / times; transformOrigin = TransformOrigin(0f, 0f) } }
}

// small pictures to pick one from, each with its name below
@Composable
private fun LightsPictures(names: List<String>, selected: Int, columns: Int, height: Dp, onSelect: (Int) -> Unit, picture: @Composable (Int, Modifier) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide() - 4.dp, vertical = 4.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        names.indices.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { i ->
                    val active = i == selected
                    val ring by animateColorAsState(if (active) colors.primary else colors.primary.copy(alpha = 0f), Motion.state(), label = "pictureRing")
                    val ink by animateColorAsState(if (active) colors.onSurface else colors.onSurfaceVariant, Motion.state(), label = "pictureInk")
                    Column(Modifier.weight(1f).clip(shape).pointerHoverIcon(PointerIcon.Hand)
                        .selectable(selected = active, interactionSource = null, indication = PressScaleIndication, role = Role.RadioButton, onClick = { onSelect(i) })
                        .padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth().border(2.dp, ring, shape).padding(4.dp)) {
                            picture(i, Modifier.fillMaxWidth().height(height).clip(MaterialTheme.shapes.extraSmall))
                            androidx.compose.animation.AnimatedVisibility(active, Modifier.align(Alignment.TopEnd).padding(5.dp), enter = fadeIn(Motion.state()) + scaleIn(Motion.state()), exit = fadeOut(Motion.state()) + scaleOut(Motion.state())) {
                                Icon(Icons.Filled.Check, null, tint = colors.onPrimary, modifier = Modifier.size(18.dp).background(colors.primary, CircleShape).padding(3.dp))
                            }
                        }
                        Text(names[i], style = MaterialTheme.typography.labelMedium, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

// lights of its own that always play, so a change shows at once and also while the music rests
@Composable
private fun rememberPreviewLights(scheme: LightsScheme): LightsState {
    val app = LocalLights.current
    val state = remember { LightsState().apply { playing = true } }
    val still = LocalLightsStill.current ?: rememberLightsStill()
    val awake = rememberLightsAwake()
    SideEffect { state.song = app.song; state.cover = app.cover; state.scheme = scheme; state.still = still; state.nudge() }
    LaunchedEffect(state, awake) { if (awake) state.run() }
    return state
}

@Composable
private fun LightsPreview(prefs: UiPrefs, lights: LightsPrefs, modifier: Modifier = Modifier) {
    val name = appString(R.string.text_live_preview_d44c24).trim()
    val colors = MaterialTheme.colorScheme
    val ground = LocalLights.current.scheme?.takeIf { it.dark == colors.onBackground.luminance() > .5f }?.let { Color(it.ground) } ?: colors.background
    CompositionLocalProvider(LocalUiPrefs provides prefs.copy(lights = lights)) {
        MaterialTheme(colorScheme = colors.copy(background = ground)) {
            Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(ground).border(1.dp, colors.outlineVariant, MaterialTheme.shapes.medium).clearAndSetSemantics { contentDescription = name }) {
                LightsHeader(height = 132.dp, curtain = lights.onHome)
                Box(Modifier.fillMaxWidth().padding(bottom = 14.dp).height(84.dp), contentAlignment = Alignment.Center) {
                    when (prefs.playerSeekStyle) {
                        SeekStyle.LIGHTS -> LightsSeek(PREVIEW_PLACE, null, seed = PREVIEW_SONG, height = 84.dp, inset = 20.dp)
                        SeekStyle.BAR -> Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(4.dp).clip(CircleShape).background(colors.onSurface.copy(alpha = .16f))) {
                            Box(Modifier.fillMaxWidth(PREVIEW_PLACE).height(4.dp).background(colors.primary))
                        }
                        else -> Waveform(PREVIEW_PLACE, colors.primary, null, Modifier.padding(horizontal = 20.dp), seed = PREVIEW_SONG, barCount = prefs.playerWaveBars, height = 40.dp, animated = false)
                    }
                }
            }
        }
    }
}

private val PLAIN = LightsPrefs()
private val SHAPES = listOf(LightsShape.FOLDS, LightsShape.VEIL, LightsShape.PILLARS).map { LightsPrefs(shape = it) }
private const val TILE_SEED = 14
private const val PREVIEW_SONG = 5
private const val PREVIEW_PLACE = .38f
