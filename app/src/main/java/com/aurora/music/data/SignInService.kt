package com.aurora.music.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aurora.music.AuroraApplication
import com.aurora.music.MainActivity
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// the musicbrainz sign-in comes back to a server in here, and android freezes an app behind the browser after a minute
class SignInService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, appString(R.string.musicbrainz_connect), NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(appString(R.string.musicbrainz_waiting)).setContentText(appString(R.string.text_allow_access_in_the_browser_then_return_here_4c48b2))
            .setContentIntent(PendingIntent.getActivity(this, 94, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        ServiceCompat.startForeground(this, NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        scope.launch {
            (application as AuroraApplication).container.musicBrainzConnect.last?.job?.join()
            // does nothing when a newer sign-in started it again
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() = scope.cancel()

    companion object {
        private const val CHANNEL = "aurora_sign_in"
        private const val NOTIFICATION = 0xA1E

        // from the front only; without it the sign-in still works for a minute
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, SignInService::class.java)) }
                .onFailure { AppLog.w("MetaBrainz", "The sign-in runs outside the foreground", it) }
        }
    }
}
