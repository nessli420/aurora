package com.aurora.music.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.playback.PlaybackService.Companion.ACTION_ALARM_DISMISS
import com.aurora.music.playback.PlaybackService.Companion.ACTION_PLAY_PAUSE
import com.aurora.music.playback.PlaybackService.Companion.ACTION_RECEIVER_STOP
import com.google.common.collect.ImmutableList

@UnstableApi
internal class PlaybackForeground(
    private val service: MediaSessionService,
    private val session: () -> MediaSession?,
    private val live: () -> Player,
    private val mediaNotification: (MediaSession, Boolean) -> Unit,
) {
    private val player get() = live()
    var receiverForeground = false
        private set
    // the alarm is on, so the service stays in the foreground whether music plays or not
    private var alarmForeground = false
    // the alarm's own notification is what keeps it there
    private var alarmShown = false
    private var buttonForeground = false

    private fun wantsToPlay() = (session()?.player ?: player).let {
        it.playWhenReady && (it.playbackState == Player.STATE_READY || it.playbackState == Player.STATE_BUFFERING)
    }

    // media3's flag alone stays set after the foreground was left here
    private fun heldByMusic() = service.isPlaybackOngoing && wantsToPlay()

    fun setReceiverForeground(enabled: Boolean) {
        receiverForeground = enabled
        val notificationManager = service.getSystemService(NotificationManager::class.java)
        if (!enabled) {
            notificationManager.cancel(NETWORK_NOTIFICATION_ID)
            val plays = wantsToPlay()
            if (alarmForeground && !plays) return holdAlarmForeground()
            if (!plays) service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            session()?.let { mediaNotification(it, plays) }
            return
        }
        notificationManager.createNotificationChannel(NotificationChannel("aurora_receiver", "Aurora Receiver", NotificationManager.IMPORTANCE_LOW))
        val open = android.app.PendingIntent.getActivity(service, 91, android.content.Intent(service, com.aurora.music.MainActivity::class.java),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val stop = android.app.PendingIntent.getService(service, 92, PlaybackActions.intent(service, ACTION_RECEIVER_STOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val transport = android.app.PendingIntent.getService(service, 93, PlaybackActions.intent(service, ACTION_PLAY_PAUSE),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val builder = androidx.core.app.NotificationCompat.Builder(service, "aurora_receiver")
            .setSmallIcon(com.aurora.music.R.drawable.ic_aurora_logo).setContentTitle("Aurora Receiver")
            .setContentText(if (player.isPlaying) player.currentMediaItem?.mediaMetadata?.title?.toString() ?: "Playing" else "Ready for a paired device")
            .setContentIntent(open).setOngoing(true)
            .addAction(0, "Turn Off", stop)
        if (player.currentMediaItem != null) {
            builder.setContentTitle(player.currentMediaItem?.mediaMetadata?.title?.toString() ?: "Aurora Receiver")
                .setContentText(player.currentMediaItem?.mediaMetadata?.artist?.toString().orEmpty())
                .addAction(if (player.playWhenReady) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (player.playWhenReady) "Pause" else "Play", transport)
            session()?.let { builder.setStyle(androidx.media3.session.MediaStyleNotificationHelper.MediaStyle(it).setShowActionsInCompactView(1)) }
        }
        val notification = builder.build()
        if (android.os.Build.VERSION.SDK_INT >= 29) service.startForeground(NETWORK_NOTIFICATION_ID, notification,
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                if (player.isPlaying) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        else service.startForeground(NETWORK_NOTIFICATION_ID, notification)
    }

    // startForegroundService needs a notification before the likes arrive; media3 replaces it once playing
    fun holdAlarmForeground() {
        session()?.let { service.addSession(it) }
        alarmForeground = true
        if (receiverForeground || heldByMusic()) return
        alarmShown = hold(ALARM_START_NOTIF_ID, "aurora_alarm_start", "Alarm Loading", appString(R.string.text_alarm_25f8c5))
    }

    private fun hold(id: Int, channel: String, channelName: String, title: String): Boolean {
        val nm = service.getSystemService(NotificationManager::class.java) ?: return false
        nm.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_LOW))
        val notification = androidx.core.app.NotificationCompat.Builder(service, channel)
            .setSmallIcon(com.aurora.music.R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .build()
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 29) service.startForeground(id, notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else service.startForeground(id, notification)
        }.onFailure { com.aurora.music.util.AppLog.w("AuroraPlayback", "$channel runs outside the foreground", it) }.isSuccess
    }

    fun releaseAlarmForeground() {
        if (!alarmForeground) return
        alarmForeground = false
        // music that goes on keeps it, and media3 replaces the notification
        if (receiverForeground || wantsToPlay()) return
        alarmShown = false
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
    }

    /**
     * Asked before media3 updates its notification. While the alarm is on and no music plays, media3 would leave the
     * foreground, from which Android lets nobody back while the phone is locked, so its update is skipped then.
     */
    fun keepsAlarm(playing: Boolean): Boolean {
        if (!playing && alarmForeground) { if (!alarmShown) holdAlarmForeground(); return true }
        if (!playing && alarmShown) service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        alarmShown = false
        return false
    }

    /** media3's own, but a cover that loads late can't take the alarm out of the foreground either. */
    fun notifications(): MediaNotification.Provider = object : MediaNotification.Provider {
        private val own = DefaultMediaNotificationProvider.Builder(service.applicationContext).build()

        override fun createNotification(mediaSession: MediaSession, customLayout: ImmutableList<CommandButton>,
            actionFactory: MediaNotification.ActionFactory, onNotificationChangedCallback: MediaNotification.Provider.Callback): MediaNotification =
            own.createNotification(mediaSession, customLayout, actionFactory) {
                if (!alarmForeground || wantsToPlay()) onNotificationChangedCallback.onNotificationChanged(it)
            }

        override fun handleCustomCommand(session: MediaSession, action: String, extras: android.os.Bundle): Boolean =
            own.handleCustomCommand(session, action, extras)
    }

    /** A start that is ignored may have promised android a notification, and breaking that promise ends the app. */
    fun answerIgnoredStart() {
        if (alarmForeground || buttonForeground || heldByMusic()) return
        holdAlarmForeground()
        releaseAlarmForeground()
    }

    /** Until media3 has something to show, for a start in the foreground by a [WidgetButtons] button. */
    fun holdForButton() {
        session()?.let { service.addSession(it) }
        // a hold taken earlier may have been ended by media3 since, so only its own is known to be there
        if (receiverForeground || heldByMusic()) return
        buttonForeground = hold(BUTTON_NOTIF_ID, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            service.getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID), service.getString(com.aurora.music.R.string.app_name))
    }

    fun releaseForButton() {
        if (!buttonForeground) return
        buttonForeground = false
        if (alarmForeground) holdAlarmForeground()
        else if (!receiverForeground && !heldByMusic()) service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        service.getSystemService(NotificationManager::class.java)?.cancel(BUTTON_NOTIF_ID)
    }

    /** With nothing to play, unless receiver mode or an alarm still needs the service. */
    fun endService() { if (!receiverForeground && !alarmForeground) service.stopSelf() }

    fun postAlarmNotification() {
        val nm = service.getSystemService(NotificationManager::class.java) ?: return
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("aurora_alarm", appString(R.string.text_alarm_25f8c5), NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val piFlags = android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        val fsIntent = android.content.Intent(service, AlarmActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val fsPending = android.app.PendingIntent.getActivity(service, 1, fsIntent, piFlags)
        val dismissPending = android.app.PendingIntent.getService(
            service, 2, PlaybackActions.intent(service, ACTION_ALARM_DISMISS), piFlags,
        )
        val notif = androidx.core.app.NotificationCompat.Builder(service, "aurora_alarm")
            .setSmallIcon(com.aurora.music.R.drawable.ic_launcher_monochrome)
            .setContentTitle(appString(R.string.text_alarm_25f8c5))
            .setContentText(appString(R.string.text_time_to_wake_up_0b1ade))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_MAX)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setDeleteIntent(dismissPending)
            .setContentIntent(fsPending)
            .setFullScreenIntent(fsPending, true)
            .addAction(0, appString(R.string.text_dismiss_70afe9), dismissPending)
            .build()
        nm.notify(ALARM_NOTIF_ID, notif)
    }

    fun cancelAlarmNotification() {
        runCatching { service.getSystemService(NotificationManager::class.java)?.cancel(ALARM_NOTIF_ID) }
    }

    companion object {
        private const val NETWORK_NOTIFICATION_ID = 0xA15
        private const val ALARM_NOTIF_ID = 0xA1A
        private const val ALARM_START_NOTIF_ID = 0xA1B
        private const val BUTTON_NOTIF_ID = 0xA1C
    }
}
