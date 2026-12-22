package com.aurora.music.playback

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import java.util.UUID

/**
 * What the widget, the tile, notifications and the alarm ask of the playback service. Any app can start that service, so
 * Aurora's own intents carry a key no other app has. It is kept, because widgets and notifications outlive the process.
 */
internal object PlaybackActions {
    private const val OWN = "com.aurora.music.action."
    private const val KEY = "aurora.key"
    @Volatile private var known: String? = null

    @OptIn(UnstableApi::class)
    fun intent(context: Context, action: String): Intent =
        Intent(context, PlaybackService::class.java).setAction(action).putExtra(KEY, key(context))

    /** Whether to act on [intent]: a media button from anywhere, or one of Aurora's own actions with the key. */
    fun accepts(context: Context, intent: Intent?): Boolean {
        val action = intent?.action ?: return true
        return try {
            // what another app sends along may be unreadable, which would end the service further on
            val extras = intent.extras
            extras?.size()
            if (action == Intent.ACTION_MEDIA_BUTTON) @Suppress("DEPRECATION") (extras?.get(Intent.EXTRA_KEY_EVENT) as KeyEvent?)
            allowed(action, extras?.getString(KEY), key(context))
        } catch (_: RuntimeException) { false }
    }

    fun allowed(action: String, sent: String?, key: String): Boolean = !action.startsWith(OWN) || sent == key

    @Synchronized private fun key(context: Context): String = known ?: run {
        val saved = context.applicationContext.getSharedPreferences("playback-actions", Context.MODE_PRIVATE)
        saved.getString("key", null) ?: UUID.randomUUID().toString().also { saved.edit().putString("key", it).commit() }
    }.also { known = it }
}
