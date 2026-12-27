package com.aurora.music.desktop.platform

import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import java.util.concurrent.atomic.AtomicBoolean

// says once per run that a login won't be there after closing aurora, which only happens on linux
class KeyringNotice(private val missing: () -> Boolean = { HostPlatform.isLinux && CredentialVault.system?.unavailable == true }) {
    private val told = AtomicBoolean()

    fun isDue(session: Session): Boolean =
        session.type != ServerType.LOCAL && !session.isGuest && missing() && told.compareAndSet(false, true)
}
