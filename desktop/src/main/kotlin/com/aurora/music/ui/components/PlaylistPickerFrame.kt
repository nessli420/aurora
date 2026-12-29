package com.aurora.music.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.theme.OnSolid
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.solidColors
import com.aurora.music.ui.theme.themedCorner

// goes up when a shortcut opens a page, which would stay out of sight behind a dialog
internal val LocalPagesOpened = compositionLocalOf { 0 }

/** The dialog a playlist is picked in; it stays while a write is on its way. */
@Composable
internal fun PlaylistPickerFrame(busy: Boolean, onDismiss: () -> Unit, sides: Dp = 24.dp, content: @Composable ColumnScope.() -> Unit) {
    val maxHeight = (LocalWindowLayout.current.heightDp * .86f).dp
    val pages = LocalPagesOpened.current
    val before = remember { pages }
    LaunchedEffect(pages, busy) { if (pages != before && !busy) onDismiss() }
    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = paperSquare(RoundedCornerShape(themedCorner(28.dp))), color = solidColors().surface, tonalElevation = 0.dp,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(24.dp)) {
            OnSolid { Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).padding(start = sides, end = sides, top = 24.dp), content = content) }
        }
    }
}

// goes one step back instead of closing the frame
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PickerBack(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)
