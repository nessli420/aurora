package com.aurora.music.desktop.audio.mix

/** Where a mix is. It counts frames, as adding up fractions of a second drifts away from what the songs really play. */
internal class MixClock(startSec: Double, rate: Int) {
    private var fromSec = startSec
    private var frames = 0L
    var rate = rate; private set
    val seconds: Double get() = fromSec + frames.toDouble() / rate

    /** The same in a project's own precision, taken in the middle of a frame so that a clip due on it has started. */
    val position: Float get() = (fromSec + (frames + 0.5) / rate).toFloat()

    fun framesUntil(sec: Float): Long = Math.round((sec - seconds) * rate)

    fun advance(count: Int) { frames += count }

    fun set(seconds: Double, rate: Int = this.rate) {
        this.rate = rate
        fromSec = seconds
        frames = 0
    }
}
