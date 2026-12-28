package com.aurora.music

import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.os.Build
import android.app.SearchManager
import android.os.Bundle
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.aurora.music.ui.layout.LocalWindowLayout
import com.aurora.music.ui.layout.WindowLayout
import com.aurora.music.ui.layout.isLargeDisplay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aurora.music.ui.AuroraApp
import com.aurora.music.ui.theme.AuroraTheme
import com.aurora.music.playback.AlarmActivity
import com.aurora.music.playback.AlarmState
import com.aurora.music.playback.MediaSearchRequest
import com.aurora.music.viewmodel.PlayerViewModel
import kotlinx.coroutines.launch

typealias MainActivity = AuroraActivity

class AuroraActivity : AppCompatActivity() {
    private val playerViewModel by lazy { androidx.lifecycle.ViewModelProvider(application as AuroraApplication)[PlayerViewModel::class.java] }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) com.aurora.music.ui.appicon.AppIcons.applyPending(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        val largeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            isLargeDisplay(bounds.width(), bounds.height(), resources.displayMetrics.density)
        } else resources.configuration.smallestScreenWidthDp >= 600
        requestedOrientation = if (largeDisplay) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        com.aurora.music.localization.AppStrings.useConfiguration(resources.configuration)
        handleAuthRedirect(intent)
        if (savedInstanceState == null) { handleMediaSearch(intent); handleOpenPlayer(intent) }
        // the phone's alarm sound has no song to pause here, and its notification may not be allowed
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                AlarmState.rings.collect { if (it) startActivity(Intent(this@AuroraActivity, AlarmActivity::class.java)) }
            }
        }
        setContent {
            // first read is here, at first composition, so the container builds while the window comes up
            val uiPrefs by (application as AuroraApplication).container.uiPrefs.collectAsStateWithLifecycle()
            AuroraTheme(uiPrefs = uiPrefs) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalWindowLayout provides WindowLayout(maxWidth.value.toInt(), maxHeight.value.toInt()),
                        com.aurora.music.ui.components.LocalPlaybackPosition provides playerViewModel.position.collectAsStateWithLifecycle(),
                    ) {
                        com.aurora.music.ui.theme.GlassHost {
                            com.aurora.music.ui.theme.PartLook(com.aurora.music.ui.theme.AppPart.OTHER) { AuroraApp() }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthRedirect(intent)
        handleMediaSearch(intent)
        handleOpenPlayer(intent)
    }

    private fun handleOpenPlayer(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_PLAYER) playerViewModel.setExpanded(true)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        com.aurora.music.localization.AppStrings.useConfiguration(newConfig)
    }

    private fun handleMediaSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        val request = runCatching {
            MediaSearchRequest.parse(
                query = intent.getStringExtra(SearchManager.QUERY),
                focus = intent.getStringExtra(MediaStore.EXTRA_MEDIA_FOCUS),
                title = intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE),
                artist = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST),
                album = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM),
                genre = intent.getStringExtra("android.intent.extra.genre"),
                playlist = intent.getStringExtra("android.intent.extra.playlist"),
            )
        }.getOrNull() ?: return
        playerViewModel.playFromSearch(request)
    }

    /** Deliver the Spotify OAuth code from `aurora://spotify?code=...` to the auth flow. */
    private fun handleAuthRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "aurora" && data.host == "spotify") {
            data.getQueryParameter("code")?.takeIf { it.isNotBlank() }?.let {
                (application as AuroraApplication).container.emitSpotifyRedirect(it)
            }
        }
    }

    companion object {
        const val ACTION_OPEN_PLAYER = "com.aurora.music.action.OPEN_PLAYER"

        fun openPlayer(context: android.content.Context): Intent = Intent(context, AuroraActivity::class.java).setAction(ACTION_OPEN_PLAYER)
    }
}
