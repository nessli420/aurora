package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.aurora.music.data.VisualizerPrefs
import com.aurora.music.data.VisualizerStyle
import com.aurora.music.data.VizColor
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.model.Song
import com.aurora.music.model.accent
import com.aurora.music.playback.SilenceWatch
import com.aurora.music.playback.VisualizerController
import com.aurora.music.ui.components.wheelScrollsHorizontally
import com.aurora.music.ui.screens.visualizer.VisualizerCanvas
import com.aurora.music.ui.screens.visualizer.visualizerColors
import com.aurora.music.ui.screens.visualizer.label
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.animation.animateColorAsState
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.ui.theme.themedCorner
import com.aurora.music.util.rememberDominantColor

private val SWATCHES = listOf(
    0xFF7C4DFF, 0xFF00E5FF, 0xFF28D572, 0xFFFF5252, 0xFFFFC107,
    0xFFFF4081, 0xFF40C4FF, 0xFFB388FF, 0xFF18FFFF, 0xFFFFFFFF,
).map { it.toInt() }

@Composable
fun VisualizerSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit, song: Song? = null) {
    val container = LocalDesktopContainer.current
    val store = container.settingsStore
    val controller = container.visualizer
    val prefs by store.visualizerPrefs.collectAsStateWithLifecycle(initialValue = VisualizerPrefs())
    val scope = rememberCoroutineScope()
    fun save(p: VisualizerPrefs) { scope.launch { store.setVisualizer(p) } }

    // drive the analyser so the preview follows playback
    LifecycleStartEffect(Unit) { controller.start(); onStopOrDispose { controller.stop() } }
    LaunchedEffect(prefs.barCount, prefs.fftSize, prefs.smoothing, prefs.sensitivity, prefs.minHz, prefs.maxHz, prefs.peakHold, prefs.fpsCap) {
        controller.applyPrefs(prefs)
    }

    val listState = rememberLazyListState()
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.text_visualizer_7177c7), onBack)
        SettingsList(contentPadding, state = listState) {
            item { VisualizerPreview(prefs, controller, song) }

            item { SettingsSectionTitle(appString(R.string.text_style_99a0ef)) }
            item {
                val styleListState = rememberLazyListState()
                LazyRow(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp).wheelScrollsHorizontally(styleListState),
                    state = styleListState,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    items((0 until VisualizerStyle.count).toList()) { s ->
                        val selected = s == prefs.style
                        val fill by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh, Motion.state(), label = "styleFill")
                        val ink by animateColorAsState(if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, Motion.state(), label = "styleInk")
                        Box(
                            Modifier.paperClip(RoundedCornerShape(50))
                                .background(fill)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { save(prefs.copy(style = s)) }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        ) {
                            Text(
                                VisualizerStyle.label(s),
                                color = ink,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_colour_f28563)) }
            item {
                SettingsGroup {
                    SegmentedRow(appString(R.string.text_colour_source_92c52f), listOf(appString(R.string.text_accent_233064), appString(R.string.text_custom_081ae3), appString(R.string.text_gradient_36463c), appString(R.string.text_album_dfb4c9)), prefs.colorSource) { save(prefs.copy(colorSource = it)) }
                }
            }
            item {
                SettingsReveal(prefs.colorSource == VizColor.CUSTOM || prefs.colorSource == VizColor.GRADIENT) {
                    Swatches(appString(R.string.text_primary_a9a96e), prefs.primaryColor) { save(prefs.copy(primaryColor = it)) }
                }
            }
            item {
                SettingsReveal(prefs.colorSource == VizColor.GRADIENT) {
                    Swatches(appString(R.string.text_secondary_025de5), prefs.secondaryColor) { save(prefs.copy(secondaryColor = it)) }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_background_64dd60)) }
            item {
                SettingsGroup {
                    SegmentedRow(appString(R.string.text_backdrop_d4f5e9), listOf(appString(R.string.text_black_b406fb), appString(R.string.text_gradient_36463c), appString(R.string.text_album_blur_1a1f3b)), prefs.background) { save(prefs.copy(background = it)) }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_spectrum_9620cf)) }
            item {
                SettingsGroup {
                    SettingsSliderRow(appString(R.string.text_bar_count_faa792), "${prefs.barCount}", prefs.barCount.toFloat(), 16f..160f, steps = 0) { save(prefs.copy(barCount = it.toInt())) }
                    SettingsRowDivider()
                    SettingsSliderRow(appString(R.string.text_smoothing_dcc490), "${(prefs.smoothing * 100).toInt()}%", prefs.smoothing, 0f..0.95f) { save(prefs.copy(smoothing = it)) }
                    SettingsRowDivider()
                    SettingsSliderRow(appString(R.string.text_sensitivity_031cfc), String.format("%.2fx", prefs.sensitivity), prefs.sensitivity, 0.25f..4f) { save(prefs.copy(sensitivity = it)) }
                    SettingsRowDivider()
                    SettingsSwitchRow(null, appString(R.string.text_peak_hold_f1bbb5), appString(R.string.text_falling_caps_on_the_bars_f64a49), prefs.peakHold) { save(prefs.copy(peakHold = it)) }
                    SettingsRowDivider()
                    SettingsSwitchRow(null, appString(R.string.text_mirror_74adc5), appString(R.string.text_reflect_the_spectrum_612298), prefs.mirror) { save(prefs.copy(mirror = it)) }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_frequency_range_6f7ced)) }
            item {
                SettingsGroup {
                    SettingsSliderRow(appString(R.string.text_low_cut_67dd29), appString(R.string.text_hz_648ee5, (prefs.minHz)), prefs.minHz.toFloat(), 10f..500f) { save(prefs.copy(minHz = it.toInt())) }
                    SettingsRowDivider()
                    SettingsSliderRow(appString(R.string.text_high_cut_609ed9), appString(R.string.text_khz_dd177d, (prefs.maxHz / 1000)), prefs.maxHz.toFloat(), 2000f..22000f) { save(prefs.copy(maxHz = it.toInt())) }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_motion_quality_364852)) }
            item {
                SettingsGroup {
                    val fftIdx = when (prefs.fftSize) { 1024 -> 0; 4096 -> 2; else -> 1 }
                    SegmentedRow(appString(R.string.text_fft_resolution_839073), listOf("1024", "2048", "4096"), fftIdx) {
                        save(prefs.copy(fftSize = when (it) { 0 -> 1024; 2 -> 4096; else -> 2048 }))
                    }
                    SettingsRowDivider()
                    val fpsIdx = when (prefs.fpsCap) { 30 -> 0; 90 -> 2; 120 -> 3; else -> 1 }
                    SegmentedRow(appString(R.string.text_frame_rate_a245d8), listOf("30", "60", "90", "120"), fpsIdx) {
                        save(prefs.copy(fpsCap = when (it) { 0 -> 30; 2 -> 90; 3 -> 120; else -> 60 }))
                    }
                    SettingsRowDivider()
                    SettingsSwitchRow(null, appString(R.string.text_rotate_radial_styles_72016a), appString(R.string.text_slow_spin_for_radial_combo_be2e95), prefs.rotate) { save(prefs.copy(rotate = it)) }
                    SettingsRowDivider()
                    SettingsSliderRow(appString(R.string.text_particles_07cdbc), "${prefs.particleCount}", prefs.particleCount.toFloat(), 20f..400f) { save(prefs.copy(particleCount = it.toInt())) }
                }
            }

            item { SettingsSectionTitle(appString(R.string.text_overlay_249450)) }
            item {
                SettingsGroup {
                    SettingsSwitchRow(null, appString(R.string.text_album_art_centre_757501), appString(R.string.text_show_artwork_in_radial_styles_100355), prefs.showAlbumArt) { save(prefs.copy(showAlbumArt = it)) }
                    SettingsRowDivider()
                    SettingsSwitchRow(null, appString(R.string.text_track_info_2bad97), appString(R.string.text_title_artist_over_the_visual_ff75a3), prefs.showTrackInfo) { save(prefs.copy(showTrackInfo = it)) }
                }
            }
        }
    }
}

@Composable
private fun VisualizerPreview(prefs: VisualizerPrefs, controller: VisualizerController, song: Song?) {
    val primary = MaterialTheme.colorScheme.primary
    val cover by rememberDominantColor(song?.artworkUrl.orEmpty(), song?.accent ?: primary)
    val colors = visualizerColors(prefs, cover, primary, MaterialTheme.colorScheme.tertiary)
    // the picture moves without composing this again, so the hint has to look for itself
    var silent by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(controller, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val watch = SilenceWatch()
            while (true) {
                delay(250)
                silent = watch.silent(controller.frame.level, System.nanoTime() / 1_000_000)
            }
        }
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(160.dp)
            .paperClip(RoundedCornerShape(themedCorner(18.dp))).background(Color.Black),
    ) {
        VisualizerCanvas(controller, prefs, colors, Modifier.fillMaxWidth().height(160.dp).padding(8.dp))
        if (silent) {
            Text(
                appString(R.string.text_play_something_to_see_it_react_a6b517),
                color = Color.White.copy(alpha = 0.5f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
private fun Swatches(label: String, selected: Int, onPick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        LazyRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(SWATCHES) { c ->
                val isSel = c == selected
                val ring by animateColorAsState(MaterialTheme.colorScheme.onSurface.copy(alpha = if (isSel) 1f else 0f), Motion.state(), label = "swatchRing")
                Box(
                    Modifier.size(34.dp).paperClip(CircleShape).background(Color(c))
                        .border(3.dp, ring, com.aurora.music.ui.theme.paperSquare(CircleShape))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .pressClickable { onPick(c) },
                )
            }
        }
    }
}
