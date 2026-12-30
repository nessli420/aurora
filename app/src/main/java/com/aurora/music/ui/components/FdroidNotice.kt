package com.aurora.music.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.aurora.music.R
import com.aurora.music.data.updates.GitHubRelease
import com.aurora.music.data.updates.signedByAurora
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.Button
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.paperFrame

private val Missing = listOf(
    Icons.Filled.Cast to R.string.fdroid_notice_cast,
    Icons.Filled.Translate to R.string.fdroid_notice_translate,
    Icons.Filled.RecordVoiceOver to R.string.fdroid_notice_voice,
)

// says once what the f-droid version leaves out; a tap beside it is no answer
@Composable
fun FdroidNotice(onSeen: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val replaceable = remember { signedByAurora(context) }
    AlertDialog(
        onDismissRequest = onSeen, properties = DialogProperties(dismissOnClickOutside = false),
        text = {
            // the title scrolls along, or large type in landscape would leave no room for the rest
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(appString(R.string.fdroid_notice_title), Modifier.semantics { heading() },
                    color = colors.onSurface, style = MaterialTheme.typography.headlineSmall)
                Text(appString(R.string.fdroid_notice_body))
                Column(
                    Modifier.fillMaxWidth()
                        .paperFrame(MaterialTheme.shapes.medium, { background(colors.onSurface.copy(alpha = 0.06f)) })
                        .padding(16.dp)
                        .semantics { collectionInfo = CollectionInfo(Missing.size, 1) },
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Missing.forEachIndexed { index, (icon, label) ->
                        Row(
                            Modifier.fillMaxWidth().semantics(mergeDescendants = true) { collectionItemInfo = CollectionItemInfo(index, 1, 0, 1) },
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                            Text(appString(label), color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(appString(R.string.fdroid_notice_full))
                    if (!replaceable) Text(appString(R.string.fdroid_notice_uninstall))
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubRelease.RELEASES_URL)))
                    onSeen()
                } catch (_: Exception) {
                    Toast.makeText(context, appString(R.string.text_no_browser_available_to_open_github_7ec2eb), Toast.LENGTH_SHORT).show()
                }
            }) { Text(appString(R.string.fdroid_notice_get)) }
        },
        dismissButton = { TextButton(onClick = onSeen) { Text(appString(R.string.fdroid_notice_keep)) } },
    )
}
