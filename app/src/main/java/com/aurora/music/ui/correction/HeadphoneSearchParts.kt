package com.aurora.music.ui.correction

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.EqDeviceKind
import com.aurora.music.data.EqImport
import com.aurora.music.data.EqProfile
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.settings.AudioBusy
import com.aurora.music.ui.screens.settings.AudioChips
import com.aurora.music.ui.screens.settings.AudioLine
import com.aurora.music.ui.screens.settings.RackDivider
import com.aurora.music.ui.screens.settings.RackNote
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsReveal
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.SoundLine
import com.aurora.music.ui.screens.settings.SoundRow
import com.aurora.music.ui.screens.settings.buttonSide
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.TextField
import com.aurora.music.ui.theme.isClassicLook
import com.aurora.music.ui.theme.paperSquare

private val hand = Modifier.pointerHoverIcon(PointerIcon.Hand)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchField(finder: HeadphoneFinder, first: Boolean) {
    val focus = remember { FocusRequester() }
    var asked by rememberSaveable { mutableStateOf(false) }
    // once, and only while there is nothing to look at, or a keyboard would cover it
    LaunchedEffect(Unit) { if (first && !asked) focus.requestFocus(); asked = true }
    SettingsSectionTitle(appString(R.string.headphones_find))
    TextField(finder.query, finder::type, Modifier.fillMaxWidth().padding(horizontal = if (isClassicLook()) 12.dp else settingsSide(), vertical = 4.dp).focusRequester(focus),
        placeholder = { Text(appString(R.string.headphones_search)) }, leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
        trailingIcon = if (finder.query.isEmpty()) null else { {
            IconButton({ finder.type("") }, hand) { Icon(Icons.Filled.Close, appString(R.string.text_clear_719ea3)) }
        } },
        singleLine = true, shape = paperSquare(RoundedCornerShape(14.dp)),
        colors = MaterialTheme.colorScheme.let { TextFieldDefaults.colors(focusedContainerColor = it.surfaceContainerHigh,
            unfocusedContainerColor = it.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = it.primary) })
    if (finder.asks) AudioChips(EqDeviceKind.entries.map { it.label }, finder.kind.ordinal,
        Modifier.padding(horizontal = settingsSide()).padding(top = 4.dp, bottom = 8.dp)) { finder.kind = EqDeviceKind.entries[it] }
    // whoever has found theirs knows how
    else if (first) {
        RackNote(appString(R.string.headphones_hint))
        FlowRow(Modifier.padding(horizontal = buttonSide())) {
            EqDeviceKind.ALL.examples.forEach { name -> TextButton({ finder.type(name) }, hand) { Text(name) } }
        }
    }
}

@Composable
internal fun SearchResults(finder: HeadphoneFinder, now: Phones, equalizer: Boolean, site: String, target: String, working: Boolean, onRetry: () -> Unit,
    onImport: () -> Unit,
    onUse: (EqProfile, EqImport, ProcessingRoute, Boolean) -> Unit, load: suspend (EqProfile) -> Unit) {
    if (!finder.asks) return
    val keyboard = LocalFocusManager.current
    val found = finder.rows
    val rows = found.filter { finder.kind == EqDeviceKind.ALL || it.kind == finder.kind }
    if (rows.isNotEmpty()) SettingsGroup {
        rows.take(finder.visible).forEachIndexed { index, profile ->
            key(profile.id) {
                if (index > 0) RackDivider(settingsSide())
                val open = finder.opened?.id == profile.id
                val used = now.pinned?.correction?.let { it.name == profile.name && it.source == profile.origin(target) } == true
                val about = listOfNotNull(profile.source, profile.kind.label, appString(R.string.audio_in_use).takeIf { used }).joinToString(" · ")
                SoundRow(null, profile.name, about, open = open) { keyboard.clearFocus(); finder.open(profile) }
                SettingsReveal(open) { Opened(finder, open, now, equalizer, site + target, working, { onUse(profile, it, now.route, equalizer) }) { load(profile) } }
            }
        }
        if (rows.size > finder.visible) {
            RackDivider(settingsSide())
            TextButton(finder::more, Modifier.padding(horizontal = buttonSide(), vertical = 4.dp).then(hand)) { Text(appString(R.string.text_show_20_more_3b05ec)) }
        }
    }
    val waiting = finder.webCounts && finder.web == WebSearch.RUNNING
    SettingsReveal(waiting) {
        RackNote(appString(R.string.headphones_searching))
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = settingsSide()))
    }
    if (finder.webCounts && finder.web == WebSearch.FAILED) SoundLine(appString(R.string.headphones_web_failed), appString(R.string.headphones_retry),
        onClick = onRetry)
    if (rows.isNotEmpty() || !finder.answered || waiting) return
    if (found.isNotEmpty()) SoundLine(appString(R.string.headphones_none_kind), appString(R.string.headphones_show_all)) { finder.kind = EqDeviceKind.ALL }
    else {
        RackNote(appString(R.string.headphones_none, finder.typed))
        if (now.known) TextButton(onImport, Modifier.padding(horizontal = buttonSide()).then(hand)) { Text(appString(R.string.correction_import)) }
    }
}

// what a result would do, before it does anything
@Composable
private fun Opened(finder: HeadphoneFinder, open: Boolean, now: Phones, equalizer: Boolean, choices: String, working: Boolean, onUse: (EqImport) -> Unit,
    load: suspend () -> Unit) {
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(open, tries, choices) { if (open) load() }
    // a row that closes keeps what it showed
    var last by remember { mutableStateOf<Preview>(Preview.Loading) }
    if (open) last = finder.preview
    val key = now.route.correctionKey
    val before = remember { key }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        when (val preview = last) {
            Preview.Loading -> AudioBusy(true, appString(R.string.headphones_loading))
            Preview.Failed -> SoundLine(appString(R.string.headphones_load_failed), appString(R.string.headphones_retry), error = true) { tries++ }
            Preview.Nothing -> RackNote(appString(R.string.headphones_flat))
            is Preview.Ready -> {
                val eq = preview.preset.eq
                val sides = equalizer && (eq.left.isNotEmpty() || eq.right.isNotEmpty())
                val moved = !equalizer && now.known && before != key
                Column(Modifier.padding(horizontal = settingsSide())) {
                    CorrectionPicture(preview.shape)
                    AudioLine(preview.shape.words())
                    if (preview.preset.skipped.isNotEmpty()) AudioLine(appString(R.string.eq_import_skipped, preview.preset.skipped.size.toString()))
                    if (moved) AudioLine(appString(R.string.headphones_output_changed, now.route.label), error = true)
                }
                Button({ onUse(preview.preset) }, Modifier.padding(horizontal = settingsSide(), vertical = 8.dp).then(hand),
                    enabled = !working && !sides && (equalizer || now.known)) {
                    Text(appString(if (equalizer) R.string.headphones_use_equalizer else R.string.headphones_use))
                }
                if (!moved) Column(Modifier.padding(horizontal = settingsSide())) {
                    AudioLine(if (sides) appString(R.string.eq_import_sides) else if (equalizer) appString(R.string.correction_into_equalizer_note)
                        else if (!now.known) appString(now.unknown) else appString(R.string.correction_output, now.route.label))
                }
            }
        }
    }
}
