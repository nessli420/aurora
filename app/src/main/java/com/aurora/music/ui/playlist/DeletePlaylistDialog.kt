package com.aurora.music.ui.playlist

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.theme.TextButton
import com.aurora.music.ui.theme.solidColors

/** Asked by name before a playlist goes, because nothing brings its songs or rules back. */
@Composable
internal fun DeletePlaylistDialog(name: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val colors = solidColors()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceContainerHigh,
        titleContentColor = colors.onSurface,
        textContentColor = colors.onSurface,
        title = { Text(appString(R.string.text_delete_playlist_b55b18)) },
        text = { Text(appString(R.string.text_delete_137cdc, name)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onDelete() }) { Text(appString(R.string.text_delete_f6fdbe), color = colors.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appString(R.string.text_cancel_77dfd2)) } },
    )
}
