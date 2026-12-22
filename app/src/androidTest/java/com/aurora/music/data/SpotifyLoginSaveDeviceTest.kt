package com.aurora.music.data

import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.viewmodel.AuthViewModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpotifyLoginSaveDeviceTest {
    // a full disk or a key store that refuses closed the app at the end of the sign-in
    @Test fun aLoginThatCannotBeSavedShowsAnErrorAndLeavesTheAccountsAlone() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as AuroraApplication
        val store = app.container.settingsStore
        val active = store.session.first()
        val saved = store.savedSessions.first()
        val logins = File(app.noBackupFilesDir, "spotify-web")
        val aside = File(app.noBackupFilesDir, "spotify-web-aside")
        val hadLogins = logins.exists()
        if (hadLogins) assertTrue(logins.renameTo(aside))
        // a file where the folder belongs, so nothing can be written into it
        assertTrue(logins.createNewFile())
        lateinit var model: AuthViewModel
        instrumentation.runOnMainSync { model = AuthViewModel(app) }
        try {
            instrumentation.runOnMainSync { model.connectSpotifyWeb("test-cookie", SpotifyWebProfile("aurora-test", "Test", "")) }
            withTimeout(10_000) { while (model.state.value.error == null) delay(50) }
            assertEquals(appString(R.string.spotify_web_failed), model.state.value.error)
            assertFalse(model.state.value.loading)
            assertEquals(active, store.session.first())
            assertEquals(saved, store.savedSessions.first())
        } finally {
            instrumentation.runOnMainSync { model.viewModelScope.cancel() }
            logins.delete()
            if (hadLogins) aside.renameTo(logins)
        }
    }
}
