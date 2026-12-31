package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.R
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.ui.correction.HeadphonesPage
import kotlinx.coroutines.flow.StateFlow

@Composable
fun HeadphonesScreen(contentPadding: PaddingValues, onBack: () -> Unit, exclusiveOutput: StateFlow<Boolean>? = null) {
    val container = LocalDesktopContainer.current
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val exclusive = exclusiveOutput?.collectAsStateWithLifecycle()?.value ?: false
    // nothing here plays past the correction, it only ends bit-perfect output
    HeadphonesPage(container.settingsStore, container.autoEq, container.squigEq, status.waitingEq, contentPadding, onBack,
        note = if (exclusive) appString(R.string.correction_exclusive) else null)
}
