package com.aurora.music.util

import com.aurora.music.diagnostics.Diagnostics

object AppLog {
    enum class Level { DEBUG, WARN, ERROR }

    @Volatile var sink: (Level, String, String, Throwable?) -> Unit = { level, tag, message, error ->
        System.err.println("${level.name.first()}/$tag: $message")
        error?.printStackTrace()
    }

    fun d(tag: String, message: String) = say(Level.DEBUG, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = say(Level.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = say(Level.ERROR, tag, message, error)

    private fun say(level: Level, tag: String, message: String, error: Throwable?) {
        sink(level, tag, message, error)
        Diagnostics.logged(level, tag, message, error)
    }

    /** A title, a search or another thing that says what somebody listens to. It is left out of what gets shared. */
    fun name(text: Any?): String = "‹" + text.toString().replace('‹', '<').replace('›', '>').replace('\n', ' ') + "›"
}
