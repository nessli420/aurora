package com.aurora.music.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.theme.paperSquare

/** The sheet a playlist is picked in; it stays while a write is on its way. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistPickerFrame(busy: Boolean, onDismiss: () -> Unit, sides: Dp = 20.dp, maxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
                                 content: @Composable ColumnScope.() -> Unit) {
    val writing by rememberUpdatedState(busy)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !writing || it != SheetValue.Hidden })
    val maxHeight = (LocalConfiguration.current.screenHeightDp * .86f).dp
    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() }, sheetState = sheet, sheetMaxWidth = maxWidth,
        containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp,
        shape = paperSquare(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)),
    ) {
        Column(Modifier.fillMaxWidth().imePadding().heightIn(max = maxHeight).padding(horizontal = sides), content = content)
    }
}

// goes one step back instead of closing the frame
@Composable
internal fun PickerBack(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)
