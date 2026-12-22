package com.aurora.music.playback

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.AlarmPrefs
import com.aurora.music.localization.appString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

// setAlarmClock fires exactly in doze and grants the fgs exemption to start playback from background
object AlarmScheduler {
    private const val REQUEST_CODE = 0x4A1A
    private val controller = AlarmScheduleController()
    val state = controller.state

    fun apply(context: Context, prefs: AlarmPrefs) {
        controller.apply(prefs, backend(context), System.currentTimeMillis(), ZoneId.systemDefault())
    }

    /** Safe to call when entering a settings screen or returning from Android permissions. */
    fun refreshStatus(context: Context) {
        controller.refreshStatus(backend(context))
    }

    private fun backend(context: Context) = object : AlarmScheduleBackend {
        private fun manager(): AlarmManager =
            requireNotNull(context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)

        override fun canScheduleExact() = AlarmScheduler.canScheduleExact(manager())
        override fun cancel() = manager().cancel(firePendingIntent(context))
        override fun scheduleExact(triggerAtMs: Long) {
            manager().setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, null), firePendingIntent(context))
        }
        override fun scheduleInexact(triggerAtMs: Long) {
            manager().setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, firePendingIntent(context))
        }
    }

    private fun firePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_FIRE)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }

    fun canScheduleExact(am: AlarmManager): Boolean =
        Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESCHEDULE_ACTIONS) return
        val appContext = context.applicationContext
        // start playback within the alarm-triggered fgs exemption window
        val fired = intent.action == ACTION_FIRE
        if (fired) runCatching { startAlarm(appContext) }.onFailure { ring(appContext) }
        // widgets placed before the update still hold buttons without the key
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) WidgetBridge.refresh(appContext)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = (appContext as AuroraApplication).container.settingsStore
                AlarmScheduler.apply(appContext, store.alarmPrefs.first())
                // once this is finished the phone may fall asleep again, with the alarm still starting
                if (fired) withTimeoutOrNull(START_MS) { AlarmState.on.first { it } }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "com.aurora.music.action.ALARM_FIRE"
        const val RINGING_CHANNEL = "aurora_alarm_sound"
        private const val RINGING_NOTIF_ID = 0xA1D
        // less than Android gives a receiver
        private const val START_MS = 8_000L
        private val RESCHEDULE_ACTIONS = setOf(
            ACTION_FIRE,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )

        /** Throws when Android doesn't let playback start from where Aurora is. */
        @OptIn(UnstableApi::class)
        fun startAlarm(context: Context) {
            ContextCompat.startForegroundService(context, PlaybackActions.intent(context, PlaybackService.ACTION_ALARM))
        }

        /** Android 12 starts no playback for an approximate alarm, but a notification may ring, and its screen may start the alarm. */
        fun ring(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(NotificationChannel(RINGING_CHANNEL, appString(R.string.text_alarm_25f8c5), NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AlarmSound.ATTRIBUTES) })
            val screen = PendingIntent.getActivity(context, 3, AlarmActivity.starting(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, RINGING_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(appString(R.string.text_alarm_25f8c5))
                .setContentText(appString(R.string.text_time_to_wake_up_0b1ade))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setContentIntent(screen)
                .setFullScreenIntent(screen, true)
                .setTimeoutAfter(AlarmWatch.RING_MS)
                .build()
            // over and over until it is opened or swiped away
            notification.flags = notification.flags or Notification.FLAG_INSISTENT
            nm.notify(RINGING_NOTIF_ID, notification)
        }

        fun stopRinging(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(RINGING_NOTIF_ID)
        }
    }
}
