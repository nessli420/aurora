package com.aurora.music.diagnostics

import com.aurora.music.util.AppLog

enum class DiagnosticArea(val label: String) {
    PLAYBACK("playback"), AUDIO("audio"), ACTIONS("action"), NETWORK("network"), LIBRARY("library"), APP("app")
}

enum class DiagnosticLevel(val letter: Char) { INFO('I'), WARN('W'), ERROR('E') }

/** Where every part of the app tells what it does. Costs nothing but a check while nobody records. */
object Diagnostics {
    @Volatile internal var recording: DiagnosticRecording? = null

    fun records(area: DiagnosticArea): Boolean = recording?.areas?.contains(area) == true

    inline fun note(area: DiagnosticArea, level: DiagnosticLevel = DiagnosticLevel.INFO, message: () -> String) {
        if (records(area)) write(area, level, message(), null)
    }

    /** Something somebody did in the app. */
    inline fun action(message: () -> String) = note(DiagnosticArea.ACTIONS, message = message)

    fun write(area: DiagnosticArea, level: DiagnosticLevel, message: String, error: Throwable?) {
        recording?.takeIf { area in it.areas }?.write(area, level, message, error)
    }

    /** The same number for the same song throughout a recording, with its title only where that was asked for. */
    fun song(id: String, title: String?, artist: String?): String {
        if (id.isEmpty()) return "no song"
        val current = recording ?: return "a song"
        val number = "song ${current.numberOf(id)}"
        return if (current.names && !title.isNullOrBlank()) "$number ${AppLog.name("$title – ${artist.orEmpty()}")}" else number
    }

    internal fun logged(level: AppLog.Level, tag: String, message: String, error: Throwable?) {
        val current = recording ?: return
        val area = areaOf(tag)
        if (area !in current.areas) return
        current.write(area, when (level) {
            AppLog.Level.DEBUG -> DiagnosticLevel.INFO
            AppLog.Level.WARN -> DiagnosticLevel.WARN
            AppLog.Level.ERROR -> DiagnosticLevel.ERROR
        }, "$tag: $message", error)
    }

    /** Before the app goes down: whatever still waits is written on this thread. */
    fun crashed(thread: String, error: Throwable) {
        val current = recording ?: return
        current.write(DiagnosticArea.APP, DiagnosticLevel.ERROR, "crashed on $thread", error)
        current.flush()
    }

    private fun areaOf(tag: String): DiagnosticArea = when {
        AUDIO.any { tag.contains(it, ignoreCase = true) } -> DiagnosticArea.AUDIO
        PLAYBACK.any { tag.contains(it, ignoreCase = true) } -> DiagnosticArea.PLAYBACK
        NETWORK.any { tag.contains(it, ignoreCase = true) } -> DiagnosticArea.NETWORK
        LIBRARY.any { tag.contains(it, ignoreCase = true) } -> DiagnosticArea.LIBRARY
        else -> DiagnosticArea.APP
    }

    private val PLAYBACK = listOf("Playback", "Player", "Queue", "Resolver", "YoutubeMedia", "Crossfade", "Mix", "Cast", "Alarm", "AudioCache", "CompanionVideo", "MediaControls", "AiDj")
    private val AUDIO = listOf("Engine", "AutoEQ", "Decoder", "Output", "Usb")
    private val NETWORK = listOf("OAuth", "SpotifyRL", "Certificates", "Discord", "Imgur", "Chromium", "WebView", "WebSignIn")
    private val LIBRARY = listOf("Library", "Playlist", "Downloads", "Youtube", "SoundCloud", "Spotify", "Aurora", "Tag", "Song", "Backup", "Store", "History")
}
