package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.network.NetworkOutputManager
import com.aurora.music.ui.copying.CopyPage
import com.aurora.music.ui.copying.CopyPeers
import com.aurora.music.ui.screens.player.ConnectRow

@Composable
internal fun copyPeers(manager: NetworkOutputManager): CopyPeers {
    val state by manager.state.collectAsStateWithLifecycle()
    val own = state.receiverAddress?.fingerprint?.take(32)
    return CopyPeers(state.paired, state.discovered.filter { it.connect && it.id != own }, state.scanning, state.error, manager::scan, manager::identify,
        { found, key, code -> manager.pairDiscovered(found, key, code, thenControl = false) }, state.controllers)
}

@Composable
fun CopySettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val container = (LocalContext.current.applicationContext as AuroraApplication).container
    val peers = copyPeers(container.networkOutput)
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.copy_title), onBack)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item {
                CopyPage(container.deviceCopies, peers) { icon, label, detail, selected, onClick -> ConnectRow(icon, label, detail, selected, onClick) }
            }
        }
    }
}
