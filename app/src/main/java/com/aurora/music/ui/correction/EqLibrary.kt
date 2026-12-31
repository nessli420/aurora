package com.aurora.music.ui.correction

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.AutoEqRepository
import com.aurora.music.data.DEFAULT_SQUIG_BASE
import com.aurora.music.data.DEFAULT_SQUIG_TARGET
import com.aurora.music.data.EqDeviceKind
import com.aurora.music.data.EqImport
import com.aurora.music.data.EqProfile
import com.aurora.music.data.EqProvider
import com.aurora.music.data.SQUIG_INSTANCES
import com.aurora.music.data.SQUIG_TARGETS
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SquigEqRepository
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.LottieLoader
import com.aurora.music.ui.screens.settings.SegmentedChoice
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.TextField
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Measured presets from AutoEQ and Spinorama, or made on the device from squig.link. [onPick] says whether the preset was used. */
@Composable
internal fun EqLibrary(store: SettingsStore, library: AutoEqRepository, squig: SquigEqRepository, onPick: suspend (EqProfile, EqImport) -> Boolean) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var live by rememberSaveable { mutableStateOf(false) }
    var kindName by rememberSaveable { mutableStateOf(EqDeviceKind.ALL.name) }
    val kind = EqDeviceKind.entries.firstOrNull { it.name == kindName } ?: EqDeviceKind.ALL
    var results by remember { mutableStateOf<List<EqProfile>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(PAGE) }
    val site by store.squigBaseUrl.collectAsState(DEFAULT_SQUIG_BASE)
    val target by store.squigTarget.collectAsState(DEFAULT_SQUIG_TARGET)

    LaunchedEffect(query, live, kind, site, target) {
        results = emptyList()
        visible = PAGE
        failed = false
        loadFailed = false
        searching = true
        try {
            if (query.isNotBlank()) delay(220)
            results = if (!live) library.search(query, kind) else if (query.trim().length >= 2) squig.search(query) else emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ensureActive() // the search for a longer word has taken over
            failed = true
        }
        searching = false
    }
    fun pick(profile: EqProfile) {
        if (working) return
        working = true
        loadFailed = false
        scope.launch {
            try {
                val preset = if (profile.provider == EqProvider.SQUIG) squig.generate(profile)?.let { EqImport(it) } else library.fetch(profile)
                if (preset == null || preset.eq.filterCount == 0) loadFailed = true
                else if (onPick(profile, preset)) query = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadFailed = true
            } finally {
                working = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SegmentedChoice(listOf(appString(R.string.text_device_library_887a24), appString(R.string.text_live_squig_link_308ef5)), if (live) 1 else 0) { live = it == 1 }
        if (live) {
            SegmentedChoice(SQUIG_INSTANCES.map { it.first }, SQUIG_INSTANCES.indexOfFirst { it.second == site }.coerceAtLeast(0)) { index ->
                scope.launch { store.setSquigBaseUrl(SQUIG_INSTANCES[index].second) }
            }
            val chosen = SQUIG_TARGETS.indexOfFirst { it.second == target }.coerceAtLeast(0)
            SegmentedChoice(SQUIG_TARGETS.map { it.first }, chosen) { index -> scope.launch { store.setSquigTarget(SQUIG_TARGETS[index].second) } }
            Hint(appString(R.string.text_corrections_are_generated_on_device_from_live_squig_link_measurem_eb5940, SQUIG_TARGETS[chosen].first))
        } else {
            Chips(EqDeviceKind.entries.map { it.label }, kind.label) { kindName = EqDeviceKind.entries[it].name }
            Hint(kind.description)
            Chips(kind.examples, query) { query = kind.examples[it] }
        }
        TextField(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(appString(if (live) R.string.text_search_live_iem_measurements_24a92f else R.string.text_search_brand_or_model_673f49)) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.primary) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, appString(R.string.text_clear_719ea3)) } },
            singleLine = true, shape = paperSquare(RoundedCornerShape(14.dp)),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = MaterialTheme.colorScheme.primary,
            ),
        )
        if (working || searching) LottieLoader(Modifier.size(36.dp).align(Alignment.CenterHorizontally))
        if (loadFailed) Text(appString(R.string.text_couldn_t_load_a_supported_correction_check_your_connection_or_try_ee72f6),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (!searching) Hint(when {
            failed -> appString(R.string.text_could_not_load_presets_try_another_search_8452dd)
            live && query.trim().length < 2 -> appString(R.string.text_enter_at_least_two_characters_to_search_squig_link_ca1a71)
            results.isEmpty() -> appString(R.string.text_no_measured_presets_found_try_another_model_name_or_device_catego_06b64c)
            else -> appString(R.string.text_presets_showing_72ab09, results.size, minOf(visible, results.size))
        })
        results.take(visible).forEach { profile ->
            Row(Modifier.fillMaxWidth().paperClip(RoundedCornerShape(10.dp)).pointerHoverIcon(PointerIcon.Hand).clickable(enabled = !working) { pick(profile) }
                .padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(profile.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Hint("${profile.source} · ${profile.kind.label}")
                }
                Icon(Icons.Filled.Add, appString(R.string.text_apply_cfea41), tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (results.size > visible) TextButton(onClick = { visible += PAGE }) { Text(appString(R.string.text_show_20_more_3b05ec)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(labels: List<String>, selected: String, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { index, label ->
            val on = label == selected
            Text(label, Modifier.paperClip(RoundedCornerShape(50)).background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh)
                .pointerHoverIcon(PointerIcon.Hand).clickable { onSelect(index) }.padding(horizontal = 14.dp, vertical = 8.dp),
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private const val PAGE = 20
