package com.aurora.music.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock

/** The phone's own alarm sound, for an alarm whose music can't be heard. */
internal class AlarmSound(private val context: Context) {
    private var player: MediaPlayer? = null
    private var beeps: ToneGenerator? = null
    private var triedAt = 0L
    private var damaged = emptySet<Uri>()

    val on: Boolean get() = player != null || beeps != null

    var gain = 1f
        set(value) {
            if (field == value) return
            field = value
            runCatching { player?.setVolume(value, value) }
        }

    fun start() {
        val now = SystemClock.elapsedRealtime()
        if (on || now - triedAt < RETRY_MS) return
        triedAt = now
        player = AlarmWatch.firstThatStarts(SOUNDS.map(RingtoneManager::getDefaultUri) - damaged, ::play)
        if (player == null) beeps = runCatching {
            ToneGenerator(AudioManager.STREAM_ALARM, (ToneGenerator.MAX_VOLUME * gain).toInt()).apply { startTone(ToneGenerator.TONE_SUP_ERROR) }
        }.onFailure { com.aurora.music.util.AppLog.w("AuroraAlarm", "The alarm could not even beep", it) }.getOrNull()
    }

    private fun play(sound: Uri): MediaPlayer {
        val started = MediaPlayer()
        try {
            started.setAudioAttributes(ATTRIBUTES)
            started.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            started.setDataSource(context, sound)
            started.isLooping = true
            started.setVolume(gain, gain)
            // the alarm starts it again when Android's media server took it down, and another one when it can't be read on
            started.setOnErrorListener { _, what, _ ->
                if (what != MediaPlayer.MEDIA_ERROR_SERVER_DIED) damaged = damaged + sound
                release()
                true
            }
            started.prepare()
            started.start()
            return started
        } catch (e: Exception) {
            com.aurora.music.util.AppLog.w("AuroraAlarm", "An alarm sound did not play", e)
            started.release()
            throw e
        }
    }

    fun stop() {
        release()
        triedAt = 0L
        damaged = emptySet()
    }

    private fun release() {
        runCatching { player?.release() }
        runCatching { beeps?.release() }
        player = null
        beeps = null
    }

    companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        private const val RETRY_MS = 2_000L
        private val SOUNDS = listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION)
    }
}
