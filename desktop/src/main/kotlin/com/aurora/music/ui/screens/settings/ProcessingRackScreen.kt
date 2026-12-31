package com.aurora.music.ui.screens.settings

import com.aurora.music.ui.components.WholeWords
import com.aurora.music.ui.correction.RackEqExportDialog
import com.aurora.music.ui.correction.RackEqImportDialog
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.localization.appString
import com.aurora.music.R

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import com.aurora.music.ui.theme.OutlinedTextField
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.components.LoadingState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.data.*
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.util.parseDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.log10

private data class RackSave(val version: Int, val rack: ProcessingRack, val completion: CompletableDeferred<Result<Unit>>? = null)
private data class RackNameTarget(val nodeId: String?, val name: String)
private enum class RackTemplate { LEGACY, RECOMMENDED }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ProcessingRackScreen(contentPadding: PaddingValues, signalPath: StateFlow<SignalPath>, onBack: () -> Unit,
    onOpenPresets: () -> Unit, onOpenSignalPath: () -> Unit, onOpenTuning: (() -> Unit)?, onOpenImpulses: () -> Unit) {
    val store = LocalDesktopContainer.current.settingsStore
    val path by signalPath.collectAsStateWithLifecycle()
    val persisted by store.processingRack.collectAsStateWithLifecycle<ProcessingRack?>(initialValue = null)
    val audio by store.audioPrefs.collectAsStateWithLifecycle(initialValue = AudioPrefs())
    val playback by store.playbackPrefs.collectAsStateWithLifecycle(initialValue = PlaybackPrefs())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val saves = remember { Channel<RackSave>(Channel.UNLIMITED) }
    var rack by remember { mutableStateOf<ProcessingRack?>(null) }
    var requestedVersion by remember { mutableIntStateOf(0) }
    var savedVersion by remember { mutableIntStateOf(0) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var nameTarget by remember { mutableStateOf<RackNameTarget?>(null) }
    var template by remember { mutableStateOf<RackTemplate?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var importEq by remember { mutableStateOf(false) }
    var exportEq by remember { mutableStateOf<ProcessingRackNode?>(null) }
    var routingTarget by remember { mutableStateOf<String?>(null) }
    var subchainsOpen by remember { mutableStateOf(false) }
    val subchains by store.rackSubchains.collectAsStateWithLifecycle(initialValue = emptyList())
    val impulseLibrary by store.impulseLibrary.collectAsStateWithLifecycle(initialValue = emptyList())
    val rackAssets by store.processingRackAssets.collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(persisted) {
        if (requestedVersion == savedVersion) rack = persisted
    }
    LaunchedEffect(saves) {
        for (first in saves) {
            var latest = first
            val completions = mutableListOf<CompletableDeferred<Result<Unit>>>()
            first.completion?.let(completions::add)
            while (true) {
                val next = saves.tryReceive().getOrNull() ?: break
                latest = next
                next.completion?.let(completions::add)
            }
            val result = store.setProcessingRack(latest.rack)
            if (latest.version == requestedVersion) {
                savedVersion = latest.version
                if (result.isFailure) {
                    rack = store.processingRack.first()
                    scope.launch { snackbar.showSnackbar(result.exceptionOrNull()?.message ?: appString(R.string.text_could_not_save_the_rack_5f8b53)) }
                }
            }
            completions.forEach { it.complete(result) }
        }
    }
    fun change(transform: (ProcessingRack) -> ProcessingRack) {
        val current = rack ?: return
        val next = runCatching { ProcessingRackCodec.validate(transform(current)) }
        next.onSuccess {
            rack = it
            requestedVersion++
            saves.trySend(RackSave(requestedVersion, it))
        }.onFailure { error -> scope.launch { snackbar.showSnackbar(error.message ?: appString(R.string.text_could_not_update_the_rack_55efb1)) } }
    }
    fun changeNode(id: String, transform: (ProcessingRackNode) -> ProcessingRackNode) {
        change { current -> current.copy(nodes = current.nodes.map { if (it.id == id) transform(it) else it }) }
    }
    suspend fun appendEq(profile: ParsedEq, name: String): Result<Unit> {
        snapshotFlow { requestedVersion == savedVersion }.first { it }
        val current = rack ?: return Result.failure(IllegalStateException(appString(R.string.text_the_rack_is_still_loading_0720e5)))
        val next = RackEqTextCodec.appendToRack(current, profile, name).getOrElse { return Result.failure(it) }
        val completion = CompletableDeferred<Result<Unit>>()
        requestedVersion++
        rack = next
        saves.send(RackSave(requestedVersion, next, completion))
        return completion.await()
    }
    fun say(text: String, action: String? = null, onAction: () -> Unit = {}) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(text, action, duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) onAction()
        }
    }
    fun delete(node: ProcessingRackNode) {
        val before = rack ?: return
        val index = before.nodes.indexOfFirst { it.id == node.id }
        change { RackOrder.remove(it, node.id) }
        val after = rack
        if (editingId == node.id) editingId = null
        say(appString(R.string.rack_deleted, node.shownName()), appString(R.string.text_undo_39fc72)) {
            change { if (it == after) before else RackOrder.restore(it, node, index) }
        }
    }
    fun duplicate(node: ProcessingRackNode, id: String = UUID.randomUUID().toString()): (ProcessingRack) -> ProcessingRack =
        { RackStages.duplicate(it, node.id, id, appString(R.string.text_copy_37e469, node.shownName().take(70))) }
    fun begin(choice: RackTemplate) = change { old ->
        (if (choice == RackTemplate.LEGACY) ProcessingRack.legacy(audio, playback.monoAudio) else ProcessingRack.recommended(audio, playback.monoAudio)).copy(enabled = old.enabled)
    }
    fun add(kind: RackNodeKind) {
        val node = newRackStage(kind, rack ?: return)
        change { it.with(node) }
        picking = false
        editingId = node.id
    }
    fun leave(action: () -> Unit) {
        if (leaving) return
        leaving = true
        scope.launch {
            snapshotFlow { requestedVersion == savedVersion }.first { it }
            action()
        }
    }
    fun exportEqText(target: ProcessingRackNode, text: String) {
        scope.launch { saveEqText(target.shownName(), text)?.let { snackbar.showSnackbar(it) } }
    }

    val current = rack
    val edited = current?.nodes?.firstOrNull { it.id == editingId }
    val listState = rememberLazyListState()
    BackHandler { if (edited != null) editingId = null else if (picking) picking = false else leave(onBack) }
    Box(Modifier.fillMaxSize()) {
        if (edited != null) {
            key(edited.id) {
                RackStageEditor(current, edited, audio, contentPadding, onBack = { editingId = null },
                    onEdit = { transform -> changeNode(edited.id, transform) }, onPickImpulse = { leave(onOpenImpulses) }, onRouting = { routingTarget = edited.id },
                    menu = {
                        buildList {
                            add(RackAction(appString(R.string.text_rename_d3f4cb)) { nameTarget = RackNameTarget(edited.id, edited.shownName()) })
                            add(RackAction(appString(R.string.text_duplicate_972d57), current.accepts(duplicate(edited))) {
                                val id = UUID.randomUUID().toString()
                                change(duplicate(edited, id))
                                editingId = id
                            })
                            if (edited.kind == RackNodeKind.EQ) {
                                add(RackAction(appString(R.string.text_import_eq_text_337ca7), current.nodes.size < ProcessingRackCodec.MAX_NODES) { importEq = true })
                                add(RackAction(appString(R.string.text_export_parametric_eq_text_39190f)) { exportEq = edited })
                            }
                            add(RackAction(appString(R.string.text_delete_f6fdbe), danger = true) { delete(edited) })
                        }
                    },
                    decoderRate = path.decoder.format?.rateHz?.takeIf { path.active && it in 8_000..768_000 },
                    impulseLibrary = (impulseLibrary + rackAssets).distinctBy { it.id },
                    nodeMeter = path.liveMeter(edited.id).takeIf { current.enabled },
                    onSplitEq = if (edited.kind != RackNodeKind.LEGACY_DSP) null else ({
                        val stage = splitEqStage(edited, RackNodeKind.EQ.label())
                        change { rack -> rack.copy(nodes = rack.nodes.flatMap { node ->
                            if (node.id != edited.id) listOf(node) else listOf(stage, node.copy(inputs = null,
                                audio = node.audio.copy(dspGraphicBands = List(node.audio.dspGraphicBands.size) { 0f }, dspParametric = emptyList())))
                        }) }
                        editingId = stage.id
                    }))
            }
        } else if (picking && current != null) RackStagePicker(current, contentPadding, onBack = { picking = false }, onPick = ::add)
        else {
            Column(Modifier.fillMaxSize()) {
                RackTopBar(appString(R.string.text_processing_rack_f7dff1), inner = false, { leave(onBack) }) {
                    if (current != null) RackMenu(appString(R.string.text_actions_for_cf6f1b, current.shownName())) {
                        listOfNotNull(
                            RackAction(appString(R.string.text_rename_rack_519beb)) { nameTarget = RackNameTarget(null, current.shownName()) },
                            RackAction(appString(R.string.text_import_eq_text_337ca7), current.nodes.size < ProcessingRackCodec.MAX_NODES) { importEq = true },
                            onOpenTuning?.let { open -> RackAction(appString(R.string.rack_from_measurement)) { leave(open) } },
                            RackAction(appString(R.string.text_saved_subchains_46c948)) { subchainsOpen = true },
                            RackAction(appString(R.string.rack_copy_simple)) { template = RackTemplate.LEGACY },
                            RackAction(appString(R.string.rack_use_recommended)) { template = RackTemplate.RECOMMENDED },
                            RackAction(SettingsDestinations.processingPresets.label) { leave(onOpenPresets) },
                            RackAction(SettingsDestinations.signalPath.label) { leave(onOpenSignalPath) },
                        )
                    }
                }
                RackList(contentPadding, listState) {
                    if (current == null) item { LoadingState() }
                    else {
                        item {
                            val state = appString(if (current.enabled) R.string.rack_on_note else R.string.rack_off_note)
                            SettingsGroup { SettingsSwitchRow(title = appString(R.string.rack_use), subtitle = state, checked = current.enabled) { on -> change { it.copy(enabled = on) } } }
                        }
                        if (current.nodes.isEmpty()) item {
                            SettingsSectionTitle(appString(R.string.rack_start_from))
                            SettingsGroup {
                                SettingsNavRow(Icons.Filled.AutoAwesome, appString(R.string.text_recommended_order_642c4b), appString(R.string.rack_recommended_note)) { begin(RackTemplate.RECOMMENDED) }
                                SettingsRowDivider()
                                SettingsNavRow(Icons.Filled.ContentCopy, appString(R.string.rack_simple_settings), appString(R.string.rack_simple_note)) { begin(RackTemplate.LEGACY) }
                                SettingsRowDivider()
                                if (onOpenTuning != null) {
                                    SettingsNavRow(Icons.AutoMirrored.Filled.ShowChart, appString(R.string.rack_measurement), appString(R.string.rack_measurement_note)) { leave(onOpenTuning) }
                                    SettingsRowDivider()
                                }
                                SettingsNavRow(Icons.Filled.FileDownload, appString(R.string.text_eq_text_7e59d7), appString(R.string.text_load_filters_and_preamp_ae1cab)) { importEq = true }
                                SettingsRowDivider()
                                SettingsNavRow(Icons.Filled.GraphicEq, appString(R.string.rack_empty_eq), appString(R.string.rack_empty_eq_note)) { add(RackNodeKind.EQ) }
                                if (subchains.isNotEmpty()) {
                                    SettingsRowDivider()
                                    SettingsNavRow(Icons.Filled.Layers, appString(R.string.text_saved_subchains_46c948), appString(R.string.rack_chains_note)) { subchainsOpen = true }
                                }
                                SettingsRowDivider()
                                SettingsNavRow(Icons.Filled.Add, appString(R.string.text_add_stage_931c98), appString(R.string.rack_add_note)) { picking = true }
                            }
                        } else {
                            item { SettingsSectionTitle(if (current.isNamed()) current.name else appString(R.string.rack_stages)) }
                            item(key = RACK_STAGES_KEY) {
                                RackStageList(current, listState, onEdit = { editingId = it.id }, onToggle = { node, on -> changeNode(node.id) { it.copy(bypass = !on) } },
                                    onMove = { id, to -> change { RackOrder.move(it, id, to) } }, onBlocked = { say(appString(R.string.rack_move_blocked)) },
                                    menu = { node, index ->
                                        val places = RackOrder.places(current, node.id)
                                        listOf(
                                            RackAction(appString(R.string.nav_move_up), index > places.first) { change { RackOrder.move(it, node.id, index - 1) } },
                                            RackAction(appString(R.string.nav_move_down), index < places.last) { change { RackOrder.move(it, node.id, index + 1) } },
                                            RackAction(appString(R.string.text_duplicate_972d57), current.accepts(duplicate(node))) { change(duplicate(node)) },
                                            RackAction(appString(R.string.text_delete_f6fdbe), danger = true) { delete(node) },
                                        )
                                    }, onAdd = { picking = true })
                            }
                        }
                        item {
                            Spacer(Modifier.height(12.dp))
                            val mix = current.output?.let(current::sourceNames) ?: appString(R.string.text_last_stage_58b1e2)
                            RackFold(appString(R.string.rack_settings), appString(R.string.rack_settings_note), settingsOpen, { settingsOpen = !settingsOpen }) {
                                SettingsSwitchRow(title = appString(R.string.text_automatic_headroom_830667), subtitle = appString(R.string.text_reduce_input_gain_when_the_rack_boosts_the_signal_2a95ae),
                                    checked = current.autoHeadroom, onCheckedChange = { enabled -> change { it.copy(autoHeadroom = enabled) } })
                                SettingsNavRow(Icons.Filled.AccountTree, appString(R.string.text_output_mix_a04a0e), mix) { routingTarget = "output" }
                                RackLevels(current, path)
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + 8.dp))
    }
    if (importEq && current != null) RackEqImportDialog(current, onDismiss = { importEq = false }, onAppend = ::appendEq)
    exportEq?.let { target ->
        RackEqExportDialog(target, onDismiss = { exportEq = null }, onSaveText = { text ->
            exportEq = null
            exportEqText(target, text)
        }, onOpenPresets = { exportEq = null; leave(onOpenPresets) })
    }
    routingTarget?.let { target -> current?.let { value ->
        val index = value.nodes.indexOfFirst { it.id == target }
        val output = target == "output"
        if (output || index >= 0) RackRoutingDialog(appString(if (output) R.string.text_output_mix_a04a0e else R.string.rack_sound_from),
            if (output) value.nodes else value.nodes.take(index),
            if (output) value.output else value.nodes[index].inputs,
            appString(if (output) R.string.rack_output_note else R.string.rack_routing_note),
            appString(if (output) R.string.text_last_stage_58b1e2 else if (index == 0) R.string.rack_original else R.string.rack_above),
            onDismiss = { routingTarget = null }, onSave = { inputs ->
                change { rack -> if (output) rack.copy(output = inputs) else rack.copy(nodes = rack.nodes.map { if (it.id == target) it.copy(inputs = inputs) else it }) }
                routingTarget = null
            })
    } }
    if (subchainsOpen && current != null) RackSubchainsDialog(current, subchains,
        onDismiss = { subchainsOpen = false },
        onSave = { chain -> scope.launch { store.saveRackSubchain(chain).onFailure { snackbar.showSnackbar(it.message ?: appString(R.string.text_could_not_save_subchain_03c16f)) } } },
        onDelete = { id -> scope.launch { store.deleteRackSubchain(id) } },
        onAppend = { chain -> scope.launch {
            snapshotFlow { requestedVersion == savedVersion }.first { it }
            store.appendRackSubchain(chain).onSuccess { subchainsOpen = false }
                .onFailure { snackbar.showSnackbar(it.message ?: appString(R.string.text_could_not_append_subchain_b7d429)) }
        } })
    nameTarget?.let { target ->
        RackNameDialog(target.name, if (target.nodeId == null) appString(R.string.text_rename_rack_519beb) else appString(R.string.text_rename_stage_1df1d4), onDismiss = { nameTarget = null }) { name ->
            if (target.nodeId == null) change { it.copy(name = name) }
            else changeNode(target.nodeId) { it.copy(name = name) }
            nameTarget = null
        }
    }
    template?.let { selected ->
        AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = { template = null }, title = { AudioDialogTitle(appString(R.string.text_replace_this_rack_957859)) },
            text = { Text(appString(if (selected == RackTemplate.LEGACY) R.string.rack_replace_simple else R.string.rack_replace_recommended)) },
            confirmButton = { TextButton(onClick = {
                begin(selected)
                template = null
            }) { Text(appString(R.string.text_replace_rack_d12c1a)) } }, dismissButton = { TextButton(onClick = { template = null }) { Text(appString(R.string.text_cancel_77dfd2)) } })
    }
}

// how loud the sound is after each stage, as text since it changes several times a second
@Composable
private fun RackLevels(rack: ProcessingRack, path: SignalPath) {
    val meters = if (rack.enabled) rack.nodes.mapNotNull { node -> path.liveMeter(node.id)?.let { node to it } } else emptyList()
    Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(appString(R.string.rack_levels), style = MaterialTheme.typography.titleSmall)
        if (meters.isEmpty()) Text(appString(R.string.rack_levels_idle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        meters.forEach { (node, meter) ->
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(node.shownName(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(rackDb((20 * log10(meter.peak.toDouble().coerceAtLeast(1e-5))).toFloat()), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
            }
        }
    }
}

@Composable
internal fun RackBandDialog(band: ParamBand, title: String, onDismiss: () -> Unit, onSave: (ParamBand) -> Unit) {
    var frequency by remember { mutableStateOf(band.freqHz.toString()) }
    var gain by remember { mutableStateOf(band.gainDb.toString()) }
    var q by remember { mutableStateOf(band.q.toString()) }
    var type by remember { mutableIntStateOf(band.type) }
    var typeMenu by remember { mutableStateOf(false) }
    var order by remember { mutableIntStateOf(band.filterOrder) }
    var enabled by remember { mutableStateOf(band.isEnabled) }
    val filterType = FilterType.fromLegacy(type)
    val custom = filterType == FilterType.CUSTOM_BIQUAD
    var coefficientText by remember { mutableStateOf((band.coefficients ?: listOf(1.0, 0.0, 0.0, 0.0, 0.0)).map(Double::toString)) }
    val coefficients = coefficientText.map(::parseDecimal)
    val coefficientError = if (custom) runCatching {
        ParamBandCodec.validateCoefficients(coefficients.map { requireNotNull(it) { appString(R.string.text_enter_five_valid_numbers_17625b) } })
    }.exceptionOrNull()?.message else null
    fun parsed(value: String) = parseDecimal(value)?.toFloat()?.takeIf { it.isFinite() }
    fun valid(value: Float?, original: Float, range: ClosedFloatingPointRange<Float>) = value != null && (value == original || value in range)
    val typed = parsed(frequency); val g = parsed(gain); val quality = parsed(q)
    // the custom filter hides this field, so a wrong text in it must not block saving
    val f = if (custom && !valid(typed, band.freqHz, 10f..24_000f)) band.freqHz else typed
    val frequencyValid = valid(f, band.freqHz, 10f..24_000f)
    val gainValid = !filterType.hasGain || valid(g, band.gainDb, -30f..30f)
    val qValid = !filterType.hasQ || valid(quality, band.q, 0.1f..100f)
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box {
                OutlinedButton(onClick = { typeMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(appString(R.string.text_filter_4a5de1, (rackFilterLabel(type))), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Filled.ArrowDropDown, appString(R.string.text_choose_filter_type_6698bc))
                }
                DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                    FilterType.entries.forEach { value ->
                        DropdownMenuItem(text = { Text(value.label) }, onClick = { type = value.code; order = value.orders.first(); typeMenu = false })
                    }
                }
            }
            if (!custom) OutlinedTextField(frequency, { frequency = it }, label = { Text(appString(R.string.text_frequency_hz_c2281f)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), isError = !frequencyValid, supportingText = { Text(appString(R.string.text_10_24_000_hz_70fbdf)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            if (filterType.hasGain) OutlinedTextField(gain, { gain = it }, label = { Text(if (filterType == FilterType.TILT) appString(R.string.text_high_to_low_tilt_db_1ba5c8) else appString(R.string.text_gain_db_455951)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), isError = !gainValid, supportingText = { Text(appString(R.string.text_30_to_30_db_54c909)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                trailingIcon = { IconButton(onClick = { gain = if (gain.startsWith("-")) gain.drop(1) else "-$gain" }) {
                    Icon(Icons.Filled.Exposure, appString(R.string.text_switch_gain_between_boost_and_cut_ec1830))
                } })
            if (filterType.hasQ) OutlinedTextField(q, { q = it }, label = { Text("Q") }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), isError = !qValid, supportingText = { Text("0.1-100") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            if (filterType.orders.size > 1) {
                SegmentedRow(appString(R.string.text_slope_638d02), filterType.orders.map { appString(R.string.text_db_oct_29dc5a, (it * 6)) }, filterType.orders.indexOf(order)) { index -> order = filterType.orders[index] }
            }
            if (custom) {
                Text(appString(R.string.text_normalized_coefficients_a0_1_values_stay_fixed_when_the_sample_ra_d8bac7), style = MaterialTheme.typography.bodySmall)
                listOf("b0", "b1", "b2", "a1", "a2").forEachIndexed { index, label ->
                    OutlinedTextField(coefficientText[index], { value -> coefficientText = coefficientText.mapIndexed { i, old -> if (i == index) value else old } },
                        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        trailingIcon = { IconButton(onClick = { coefficientText = coefficientText.mapIndexed { i, value ->
                            if (i != index) value else if (value.startsWith("-")) value.drop(1) else "-$value"
                        } }) { Icon(Icons.Filled.Exposure, appString(R.string.text_change_coefficient_sign_8ad3f7)) } })
                }
                coefficientError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            SettingsSwitchRow(title = appString(R.string.text_enabled_df174a), checked = enabled, onCheckedChange = { enabled = it })
        }
    }, confirmButton = { TextButton(onClick = { onSave(ParamBand(requireNotNull(f), if (filterType.hasGain) requireNotNull(g) else 0f,
        if (filterType.hasQ) requireNotNull(quality) else .70710677f, type, filterType.id, enabled, order,
        if (custom) coefficients.map { requireNotNull(it) } else null)) },
        enabled = frequencyValid && gainValid && qValid && coefficientError == null) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

@Composable
private fun RackNameDialog(initial: String, title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember(initial) { mutableStateOf(initial) }
    AlertDialog(containerColor = com.aurora.music.ui.theme.solidColors().surfaceContainerHigh, onDismissRequest = onDismiss, title = { AudioDialogTitle(title) }, text = {
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(appString(R.string.text_name_709a23)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }, confirmButton = { TextButton(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(appString(R.string.text_save_efc007)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } })
}

// a long name in a title can't push the buttons out of the dialog
@Composable
internal fun AudioDialogTitle(text: String) = WholeWords(text, LocalTextStyle.current, maxLines = 4, overflow = TextOverflow.Ellipsis)

// the legacy chain runs its eq first, so a stage placed just before it with the same filters sounds identical
private fun splitEqStage(legacy: ProcessingRackNode, name: String) = ProcessingRackNode(UUID.randomUUID().toString(), name, RackNodeKind.EQ,
    bypass = legacy.bypass, inputs = legacy.inputs,
    audio = AudioPrefs(dspLimiterEnabled = false, dspLimiterCeilingDb = -1f, dspGraphicLayout = legacy.audio.dspGraphicLayout,
        dspGraphicBands = legacy.audio.dspGraphicBands, dspParametric = legacy.audio.dspParametric, dspEqCurve = legacy.audio.dspEqCurve))

private fun rackFilterLabel(type: Int) = FilterType.fromLegacy(type).label
