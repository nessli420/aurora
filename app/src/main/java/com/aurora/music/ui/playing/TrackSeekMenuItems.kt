package com.aurora.music.ui.playing

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.aurora.music.R
import com.aurora.music.data.LongForm
import com.aurora.music.localization.appString

@Composable
internal fun TrackSeekMenuItems(skipBy: (Int) -> Unit, dismiss: () -> Unit) {
    DropdownMenuItem(
        text = { Text(appString(R.string.skip_back_seconds, LongForm.SKIP_SEC)) },
        leadingIcon = { Icon(Icons.Filled.Replay10, null) },
        onClick = { dismiss(); skipBy(-LongForm.SKIP_SEC) },
    )
    DropdownMenuItem(
        text = { Text(appString(R.string.skip_forward_seconds, LongForm.SKIP_SEC)) },
        leadingIcon = { Icon(Icons.Filled.Forward10, null) },
        onClick = { dismiss(); skipBy(LongForm.SKIP_SEC) },
    )
}
