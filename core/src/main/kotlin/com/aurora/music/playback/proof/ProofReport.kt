package com.aurora.music.playback.proof

enum class ProofState {
    /** too little was compared, or only silence. */
    WAITING,
    /** every compared sample is the same. */
    SAME,
    /** every compared sample is the same, but samples were lost or silence came between them. */
    INTERRUPTED,
    /** at least one sample differs. Stays for the song. */
    DIFFERENT,
    UNAVAILABLE,
}

enum class ProofReason {
    NOTHING_PLAYING, SHARED, ANDROID, NO_OUTPUT, PROCESSED_USB, RATE, SPEED, SURROUND, DSD, CAST, MIX,
    /** the decoder gives values between the steps of the output. */
    FRACTIONS,
    /** what waits for the output is too much to keep. */
    BUFFER_TOO_LONG,
}

/** where the samples were seen last. */
enum class ProofPoint { USB, WASAPI, ALSA }

/** [frame] is the index in the stream, [after] how many frames were compared before it. The values are int32, left-justified. */
data class ProofDifference(val frame: Long, val channel: Int, val expected: Int, val actual: Int, val after: Long)

/** counts only what was compared, and nothing about the time before or after it. */
data class ProofReport(
    val state: ProofState,
    val reason: ProofReason? = null,
    val point: ProofPoint? = null,
    val rate: Int = 0,
    /** of the output, the fewest while this song played. */
    val bits: Int = 0,
    /** how many of them the compared music needs. */
    val bitsUsed: Int = 0,
    /** of a lossless file with integers. */
    val fileBits: Int? = null,
    /** false where the decoder can't give all bits of the file. */
    val allBits: Boolean = true,
    val comparedFrames: Long = 0,
    val comparedSamples: Long = 0,
    val differentSamples: Long = 0,
    /** the largest difference, where full scale is 2^31. */
    val largest: Long = 0,
    val first: ProofDifference? = null,
    val lostFrames: Long = 0,
    val interruptions: Int = 0,
    /** short fades and crossfades. */
    val leftOutFrames: Long = 0,
    /** not recorded in time. */
    val unseenFrames: Long = 0,
)
