package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Waves
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.data.ReverbPreset
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.player.ConcertAirRows
import com.aurora.music.ui.screens.player.ConcertPositionPicker
import com.aurora.music.ui.screens.player.ConcertRoomRow
import com.aurora.music.ui.screens.player.ConcertSceneRow
import com.aurora.music.ui.screens.player.ConcertShowRows
import com.aurora.music.ui.screens.player.ConcertVenueRows
import com.aurora.music.ui.screens.player.ReverbModeChips
import com.aurora.music.ui.screens.player.reverbPresetName
import java.text.NumberFormat
import kotlin.math.exp
import kotlin.math.ln

@Composable
fun ReverbSettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val store = (LocalContext.current.applicationContext as AuroraApplication).container.settingsStore
    val stored by store.reverbPrefs.collectAsStateWithLifecycle(initialValue = ReverbPrefs())
    // every control edits one draft so drags reach datastore at most every LIVE_WRITE_MS and build on each other
    val live = rememberLiveValue(stored) { store.setReverb(it) }
    val prefs = live.local ?: stored
    val percent = remember { NumberFormat.getPercentInstance() }
    fun save(next: ReverbPrefs) = live.set(next)
    fun shape(edit: (ReverbPrefs) -> ReverbPrefs) = save(edit(prefs).copy(preset = -1))
    val concert = prefs.concertPrefs
    val impulses by store.impulseLibrary.collectAsStateWithLifecycle(initialValue = emptyList())
    val rooms = impulses.map { it.id to it.name }
    fun seconds(v: Float) = appString(R.string.reverb_value_seconds, "%.1f".format(v))
    fun millis(v: Float) = appString(R.string.reverb_value_ms, "%.0f".format(v))
    fun hertz(v: Float) = if (v < 1000f) appString(R.string.reverb_value_hz, "%.0f".format(v))
        else appString(R.string.reverb_value_khz, "%.1f".format(v / 1000f))

    val listState = rememberLazyListState()
    Column(Modifier.fillMaxWidth()) {
        RackTopBar(SettingsDestinations.reverb.label, inner = false, onBack)
        RackList(contentPadding, listState) {
            item {
                SettingsGroup {
                    SettingsSwitchRow(Icons.Filled.Waves, appString(R.string.reverb_title), appString(R.string.reverb_summary), prefs.enabled) { on ->
                        save(prefs.copy(enabled = on))
                    }
                    SettingsRowDivider()
                    AudioSliderRow(appString(R.string.reverb_amount), if (concert.enabled) concert.amount else prefs.mix, 0f..1f, percent::format, audioPercent()) { v ->
                        save(if (concert.enabled) prefs.copy(concert = concert.copy(amount = v)) else prefs.copy(mix = v))
                    }
                }
            }
            item { SettingsSectionTitle(appString(R.string.reverb_section_style)) }
            item {
                SettingsGroup {
                    Column(Modifier.padding(horizontal = settingsSide(), vertical = 12.dp)) {
                        ReverbModeChips(concert.enabled) { on -> save(prefs.copy(concert = concert.copy(enabled = on))) }
                        SettingsReveal(!concert.enabled) {
                            AudioChips(ReverbPreset.ALL.indices.map(::reverbPresetName), prefs.preset, Modifier.padding(top = 8.dp)) { id -> save(prefs.withPreset(id)) }
                        }
                    }
                    SettingsReveal(concert.enabled) { ConcertSceneRow(concert) { save(prefs.copy(concert = it)) } }
                }
            }
            if (concert.enabled) {
                item { SettingsSectionTitle(appString(R.string.concert_section_venue)) }
                item { SettingsGroup { ConcertVenueRows(concert) { save(prefs.copy(concert = it)) } } }
                item { SettingsSectionTitle(appString(R.string.concert_section_position)) }
                item {
                    SettingsGroup {
                        ConcertPositionPicker(concert, Modifier.padding(horizontal = settingsSide(), vertical = 16.dp), hint = true) { save(prefs.copy(concert = it)) }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.concert_section_show)) }
                item { SettingsGroup { ConcertShowRows(concert) { save(prefs.copy(concert = it)) } } }
                item { SettingsSectionTitle(appString(R.string.concert_section_air)) }
                item { SettingsGroup { ConcertAirRows(concert) { save(prefs.copy(concert = it)) } } }
                item { SettingsSectionTitle(appString(R.string.concert_room)) }
                item { SettingsGroup { ConcertRoomRow(concert, rooms) { save(prefs.copy(concert = it)) } } }
            } else {
                item { SettingsSectionTitle(appString(R.string.reverb_section_space)) }
                item {
                    SettingsGroup {
                        AudioSliderRow(appString(R.string.reverb_decay), prefs.decaySec, 0.2f..12f, ::seconds, audioTenth(0.2f..12f), ::ln, ::exp) { v -> shape { it.copy(decaySec = v) } }
                        AudioSliderRow(appString(R.string.reverb_size), prefs.size, 0f..1f, percent::format, audioPercent()) { v -> shape { it.copy(size = v) } }
                        AudioSliderRow(appString(R.string.reverb_predelay), prefs.predelayMs, 0f..200f, ::millis, audioWhole(0f..200f)) { v -> shape { it.copy(predelayMs = v) } }
                        AudioSliderRow(appString(R.string.reverb_early), prefs.early, 0f..1f, percent::format, audioPercent()) { v -> shape { it.copy(early = v) } }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.reverb_section_tone)) }
                item {
                    SettingsGroup {
                        AudioSliderRow(appString(R.string.reverb_damping), prefs.damping, 0f..1f, percent::format, audioPercent()) { v -> shape { it.copy(damping = v) } }
                        AudioSliderRow(appString(R.string.reverb_low_cut), prefs.lowCutHz, 20f..1000f, ::hertz, audioWhole(20f..1000f), ::ln, ::exp) { v -> shape { it.copy(lowCutHz = v) } }
                        AudioSliderRow(appString(R.string.reverb_high_cut), prefs.highCutHz, 1500f..20000f, ::hertz, audioWhole(1500f..20000f), ::ln, ::exp) { v -> shape { it.copy(highCutHz = v) } }
                    }
                }
                item { SettingsSectionTitle(appString(R.string.reverb_section_character)) }
                item {
                    SettingsGroup {
                        AudioSliderRow(appString(R.string.reverb_width), prefs.width, 0f..1.5f, percent::format, audioPercent(0f..1.5f)) { v -> shape { it.copy(width = v) } }
                        AudioSliderRow(appString(R.string.reverb_modulation), prefs.modulation, 0f..1f, percent::format, audioPercent()) { v -> shape { it.copy(modulation = v) } }
                    }
                }
            }
            item { RackNote(appString(R.string.reverb_note)) }
        }
    }
}
