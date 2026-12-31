package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.ui.correction.HeadphonesPage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun HeadphonesScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val container = (LocalContext.current.applicationContext as AuroraApplication).container
    val status by container.autoEqController.status.collectAsStateWithLifecycle()
    val untouched by remember(container) { container.signalPath.map { it.active && it.untouched }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    HeadphonesPage(container.settingsStore, container.autoEq, container.squigEq, status.waitingEq, contentPadding, onBack, Modifier.imePadding(),
        systemEffects = true, untouched = untouched)
}
