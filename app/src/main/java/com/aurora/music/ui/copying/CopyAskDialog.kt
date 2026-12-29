package com.aurora.music.ui.copying

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.copying.CopyDesk
import com.aurora.music.data.copying.CopyPart
import com.aurora.music.data.copying.CopyResult
import com.aurora.music.data.copying.DeviceTrust
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.endpoint.CopyDirection
import com.aurora.music.playback.network.endpoint.CopyState
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors

/** Asks before a paired device gets or adds anything, wherever in the app somebody is, and says how it went. */
@Composable
internal fun CopyAskDialog(desk: CopyDesk) {
    val copy = desk.shown.collectAsState().value?.takeIf { it.asked } ?: return
    val colors = solidColors()
    val sends = copy.direction != CopyDirection.FETCH
    val only = copy.only
    val asking = copy.state == CopyState.WAITING
    AlertDialog(
        // a tap beside it is no answer
        onDismissRequest = { if (copy.state.over) desk.dismiss() },
        containerColor = colors.surfaceContainerHigh,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
        title = { Text(appString(R.string.copy_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (copy.state) {
                    CopyState.WAITING -> {
                        Text(appString(if (only != null) R.string.copy_ask_sync else if (sends) R.string.copy_ask_send else R.string.copy_ask_fetch, copy.device),
                            style = MaterialTheme.typography.bodyMedium)
                        if (only != null) Text(only.title, style = MaterialTheme.typography.titleSmall)
                        else copy.parts.forEach { (part, count) ->
                            Text(if (sends) "${part.label} · ${number(count)}" else part.label, style = MaterialTheme.typography.titleSmall)
                        }
                        if (only == null && sends && CopyPart.PLAYLISTS in copy.parts) Note(appString(R.string.copy_ask_removes, copy.device))
                        Note(appString(R.string.copy_ask_note))
                    }
                    CopyState.DONE -> if (sends) {
                        Text(appString(R.string.copy_from, copy.device), style = MaterialTheme.typography.bodyMedium)
                        CopyOutcome(copy.result ?: CopyResult(), done = true)
                    } else Text(appString(R.string.copy_sent, copy.device), style = MaterialTheme.typography.bodyMedium)
                    CopyState.CANCELLED -> Text(appString(R.string.copy_cancelled), style = MaterialTheme.typography.bodyMedium)
                    CopyState.FAILED -> Text(copyProblemText(copy.error, copy.device), style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    else -> {
                        Text(appString(if (sends) R.string.copy_from else R.string.copy_to, copy.device), style = MaterialTheme.typography.titleSmall)
                        Text(appString(when (copy.state) {
                            CopyState.PREPARING -> R.string.copy_preparing
                            CopyState.MERGING -> R.string.copy_merging
                            else -> R.string.copy_moving
                        }), style = MaterialTheme.typography.bodyMedium)
                        CopyBar(copy.progress)
                    }
                }
            }
        },
        confirmButton = {
            when {
                asking -> TextButton(onClick = { desk.answer(copy.id, true) }) { Text(appString(R.string.copy_allow)) }
                copy.state.over -> TextButton(onClick = desk::dismiss) { Text(appString(R.string.text_done_e9b450)) }
                copy.state != CopyState.MERGING -> TextButton(onClick = { desk.cancel(copy.id) }) { Text(appString(R.string.text_cancel_77dfd2)) }
            }
        },
        dismissButton = if (asking) ({ TextButton(onClick = { desk.answer(copy.id, false) }) { Text(appString(R.string.copy_refuse)) } }) else null,
    )
}

// a trusted device changes things here without a dialog, so this is all there is to see of it
@Composable
internal fun CopyNews(desk: CopyDesk, message: (String) -> Unit) {
    val copy = desk.shown.collectAsState().value?.takeIf { !it.asked && it.state.over }
    LaunchedEffect(copy) {
        if (copy == null) return@LaunchedEffect
        if (copy.state == CopyState.DONE && copy.result?.changesNothing == false)
            message(copy.only?.let { appString(R.string.copy_synced, it.title, copy.device) } ?: appString(R.string.copy_updated, copy.device))
        desk.dismiss()
    }
}

// asks once whether a paired device may copy without asking from now on
@Composable
internal fun TrustAskDialog(trust: DeviceTrust) {
    val question = trust.asked.collectAsState().value ?: return
    val colors = solidColors()
    AlertDialog(
        // a tap beside it is no answer
        onDismissRequest = {},
        containerColor = colors.surfaceContainerHigh,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
        title = { Text(appString(R.string.copy_trust)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(appString(R.string.copy_trust_ask, question.device), style = MaterialTheme.typography.bodyMedium)
                Note(appString(R.string.copy_trust_ask_note))
                Note(appString(R.string.copy_ask_note))
            }
        },
        confirmButton = { TextButton(onClick = { trust.answer(question.id, true) }) { Text(appString(R.string.copy_allow)) } },
        dismissButton = { TextButton(onClick = { trust.answer(question.id, false) }) { Text(appString(R.string.copy_refuse)) } },
    )
}
