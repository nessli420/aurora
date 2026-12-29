package com.aurora.music.desktop.platform

import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import java.util.concurrent.atomic.AtomicBoolean

// says once per run that a login won't be there after closing aurora, which only happens on linux
class KeyringNotice(private val missing: () -> Boolean = { HostPlatform.isLinux && CredentialVault.system?.unavailable == true }) {
    private val told = AtomicBoolean()

    fun isDue(session: Session): Boolean =
        session.type != ServerType.LOCAL && !session.isGuest && missing() && told.compareAndSet(false, true)

    // without a keyring none comes back from the last start, so the first one was just made; the flow ends with the app
    suspend fun isDueAfter(logins: Flow<MusicBrainzAccount>): Boolean = logins.firstOrNull { it.refreshToken.isNotEmpty() } != null && missing()
}
