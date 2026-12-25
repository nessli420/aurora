package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.aurora.music.R
import com.aurora.music.desktop.connect.LocalConnect
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.localization.appString
import com.aurora.music.ui.copying.CopyPage
import com.aurora.music.ui.copying.CopyPeers
import com.aurora.music.ui.screens.player.DeviceRow

@Composable
fun CopySettingsScreen(contentPadding: PaddingValues, onBack: () -> Unit) {
    val connect = LocalConnect.current ?: return
    val copies = LocalDesktopContainer.current.deviceCopies
    val state by connect.state.collectAsState()
    Column(Modifier.fillMaxWidth()) {
        SettingsTopBar(appString(R.string.copy_title), onBack)
        SettingsList(contentPadding) {
            item {
                CopyPage(copies, CopyPeers(state.paired, state.discovered.filter { it.connect }, state.scanning, state.error, connect::scan, connect::identify) { found, key, code ->
                    connect.pairDiscovered(found, key, code, thenControl = false)
                }) { icon, label, detail, selected, onClick -> DeviceRow(icon, label, detail, selected, onClick = onClick) }
            }
        }
    }
}
