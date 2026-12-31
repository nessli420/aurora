package com.aurora.music.data

/** From when the loudness counts: all that was heard of this song, or only since somebody looks or started over. */
enum class LoudnessSince { SONG, WATCH, HAND }

/** Loudness by itu-r bs.1770 in LUFS. Null is not measured yet, negative infinity is silence. */
data class LiveLoudness(
    /** the last 0.4 s. */
    val momentary: Double?,
    /** the last 3 s. */
    val shortTerm: Double?,
    /** gated, over all that counts. */
    val integrated: Double?,
    /** in LU, by ebu tech 3342. */
    val range: Double?,
    /** in dBTP, the highest of what counts. */
    val truePeakDb: Double?,
    /** of left and right in the last 0.4 s, from -1 to 1; null where one of them is silent. */
    val correlation: Double?,
    val since: LoudnessSince,
    /** how much sound counts. */
    val countedMs: Long,
) {
    val peakToLoudness: Double? get() = if (truePeakDb == null || integrated == null || truePeakDb.isInfinite()) null else truePeakDb - integrated
}

enum class LoudnessState {
    /** Nothing plays on this device. */
    IDLE,
    /** The first sound is still to come. */
    WAITING,
    /** The samples that go out can't be seen: direct usb, dsd, casting, a mix, or more than two channels. */
    UNAVAILABLE,
    LIVE,
}

val SignalPath.loudnessState: LoudnessState get() = when {
    !active -> LoudnessState.IDLE
    measurements?.loudness != null -> LoudnessState.LIVE
    opening || measurements?.afterAvailable == true -> LoudnessState.WAITING
    else -> LoudnessState.UNAVAILABLE
}
