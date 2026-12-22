package com.aurora.music.ui.components

import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.DialogProperties
import com.aurora.music.R
import com.aurora.music.data.TagEditor
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.TextButton
import kotlinx.coroutines.launch

// android 11 and newer forget the leave to write a song once the app is closed; not now asks again next launch
@Composable
fun TagRepairPrompt(editor: TagEditor, finish: suspend () -> Unit, notify: (String) -> Unit) {
    val songs by editor.cutOff.collectAsState()
    var later by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) scope.launch {
            finish()
            notify(appString(if (editor.cutOff.value.isEmpty()) R.string.text_tags_saved_521155 else R.string.text_save_failed_0a4444))
        }
    }
    if (Build.VERSION.SDK_INT < 30 || songs.isEmpty() || later) return
    AlertDialog(
        onDismissRequest = {}, properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(appString(R.string.tag_repair_title)) },
        text = { Text(appString(R.string.tag_repair_body, songs.joinToString { it.path.substringAfterLast('/') })) },
        confirmButton = {
            TextButton(onClick = {
                later = true
                runCatching { consent.launch(IntentSenderRequest.Builder(editor.writeConsent(songs.map { it.uri })).build()) }
                    .onFailure { notify(appString(R.string.text_can_t_write_this_file_b1889c)) }
            }) { Text(appString(R.string.tag_repair_confirm)) }
        },
        dismissButton = { TextButton(onClick = { later = true }) { Text(appString(R.string.guest_likes_later)) } })
}
