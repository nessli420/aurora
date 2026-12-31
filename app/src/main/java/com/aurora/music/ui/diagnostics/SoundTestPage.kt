package com.aurora.music.ui.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.measure.SoundSelfTest
import com.aurora.music.playback.measure.SoundTestResult
import com.aurora.music.playback.measure.SoundTestSetup
import com.aurora.music.playback.measure.orNull
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.settings.SettingsGroup
import com.aurora.music.ui.screens.settings.SettingsSectionTitle
import com.aurora.music.ui.screens.settings.TuningCurveChart
import com.aurora.music.ui.screens.settings.TuningPlotCurve
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Measures what the sound settings of now do and says it in plain words. It ends with the page, [setup] is read when it starts. */
@Composable
internal fun SoundTestContent(setup: suspend () -> SoundTestSetup, onCopy: (String) -> Unit, modifier: Modifier = Modifier, first: SoundTestResult? = null) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var result by remember { mutableStateOf(first) }
    var failure by remember { mutableStateOf<String?>(null) }
    val start = {
        progress = 0f; result = null; failure = null
        job = scope.launch {
            try { result = SoundSelfTest.run(setup()) { progress = it } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message.orEmpty() }
            finally { job = null }
        }
    }
    Column(modifier.fillMaxWidth()) {
        Note(appString(R.string.sound_test_intro), Modifier.padding(horizontal = settingsSide(), vertical = 8.dp))
        val running = job != null
        if (running) Running(progress) { job?.cancel() }
        failure?.let {
            Text(appString(R.string.sound_test_failed, it).trim(), Modifier.padding(horizontal = settingsSide(), vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        val shown = result
        if (!running && shown == null) Button(onClick = start, modifier = Modifier.padding(horizontal = settingsSide(), vertical = 8.dp)) { Text(appString(R.string.sound_test_start)) }
        if (shown != null) Results(shown, start, onCopy)
    }
}

@Composable
private fun Running(progress: Float, onStop: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(appString(R.string.sound_test_running), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = onStop) { Text(appString(R.string.text_stop_9e2534)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Results(result: SoundTestResult, onAgain: () -> Unit, onCopy: (String) -> Unit) {
    SettingsSectionTitle(appString(R.string.text_results_612e12))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            result.verdicts().forEach { Verdict(it) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Note(result.setup.formats())
                result.setup.remark()?.let { Note(it) }
            }
        }
    }
    result.response.orNull?.let { heard ->
        SettingsSectionTitle(appString(R.string.text_response_6e617e))
        SettingsGroup { TuningCurveChart(heard.frequencies, heard.curves().map { (label, curve) -> TuningPlotCurve(label, curve) }, appString(R.string.sound_test_against)) }
    }
    SettingsSectionTitle(appString(R.string.sound_test_numbers))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = settingsSide(), vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            result.rows().forEach { NumberRow(it) }
        }
    }
    Note(appString(R.string.sound_test_scope), Modifier.padding(horizontal = settingsSide(), vertical = 12.dp))
    FlowRow(Modifier.padding(horizontal = settingsSide(), vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onCopy(result.asText()) }) { Text(appString(R.string.sound_test_copy)) }
        TextButton(onClick = onAgain) { Text(appString(R.string.sound_test_again)) }
    }
}

@Composable
private fun Verdict(verdict: SoundTestVerdict) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Icon(when (verdict.mood) { SoundTestMood.GOOD -> Icons.Filled.CheckCircle; SoundTestMood.PLAIN -> Icons.Filled.Info; SoundTestMood.BAD -> Icons.Filled.Warning },
            null, Modifier.size(22.dp), tint = when (verdict.mood) { SoundTestMood.GOOD -> colors.primary; SoundTestMood.PLAIN -> colors.onSurfaceVariant; SoundTestMood.BAD -> colors.error })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(verdict.text, style = MaterialTheme.typography.bodyLarge)
            verdict.details.forEach { Note(it) }
        }
    }
}

/** The value moves under the label where both don't fit side by side. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NumberRow(row: SoundTestRow) {
    if (row.value == null) return Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        row.labels.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Note(row.reason.orEmpty())
    }
    FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(row.labels.single(), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium)
        // a minus stays in front of its number in arabic too
        Text("\u2068${row.value}\u2069", style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
    }
}
