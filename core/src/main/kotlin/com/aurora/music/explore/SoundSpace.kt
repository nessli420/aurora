package com.aurora.music.explore

import com.aurora.music.data.Lyrics
import com.aurora.music.model.Song
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// where 96 songs of all kinds lie, measured the way SoundMeter does: 13 mfcc means, 13 of their spreads, 5 of the spectrum, 7 of its movement, 12 of the key, the tempo
private val MIDDLE = floatArrayOf(
    124f, 60.8f, 3.45f, 9.79f, 1.45f, 1.54f, -0.597f, 1.26f, -0.803f, 1.12f, 0.251f, 0.261f, -0.118f,
    43.7f, 17.6f, 13f, 9.14f, 7.82f, 6.59f, 6.29f, 5.62f, 5.23f, 5.08f, 4.82f, 4.6f, 4.5f,
    1880f, 3950f, 0.0149f, 585f, 0.0658f, 644f, 1480f, 0.0202f, 475f, 0.0352f, 0.197f, 0.0635f, 0.0683f,
    0.115f, 0.06f, 0.0757f, 0.0916f, 0.0765f, 0.104f, 0.0763f, 0.0889f, 0.073f, 0.103f, 0.0673f, 0.392f)
private val SPREAD = floatArrayOf(
    72.2f, 24.1f, 15.1f, 8.95f, 6.71f, 6.03f, 5.36f, 4.52f, 4.12f, 3.85f, 3.23f, 2.71f, 2.61f,
    18.9f, 6.72f, 5.46f, 3.31f, 2.87f, 2.43f, 2.14f, 1.65f, 1.4f, 1.33f, 1.26f, 1.09f, 1.01f,
    719f, 1720f, 0.0173f, 376f, 0.0306f, 291f, 657f, 0.0183f, 293f, 0.0206f, 0.0855f, 0.0299f, 0.0186f,
    0.0263f, 0.0177f, 0.0207f, 0.0262f, 0.0195f, 0.0249f, 0.0243f, 0.0209f, 0.019f, 0.0239f, 0.019f, 0.236f)
private val KEY = 38 until 50

// how alike two prints are, from -1 to 1; two songs picked blindly are about 0
fun sonicLikeness(a: FloatArray, b: FloatArray): Double {
    if (a.size != MIDDLE.size || b.size != MIDDLE.size) return 0.0
    var dot = 0.0
    var one = 0.0
    var two = 0.0
    for (i in a.indices) {
        // the same music is played in any key
        val weight = if (i in KEY) 0.16 else 1.0
        val x = ((a[i] - MIDDLE[i]) / SPREAD[i]).toDouble()
        val y = ((b[i] - MIDDLE[i]) / SPREAD[i]).toDouble()
        dot += weight * x * y
        one += weight * x * x
        two += weight * y * y
    }
    return if (one <= 0 || two <= 0) 0.0 else dot / sqrt(one * two)
}

private const val LONGEST_LINE_MS = 5_000L
private const val STRETCH_MS = SoundMeter.SECONDS * 1000L
private val WITHOUT_VOICE = Regex("""\b(instrumental|karaoke|backing track)\b""", RegexOption.IGNORE_CASE)

// [startMs] is where in the song it was heard
fun soundTraits(heard: SoundMeter.Measured, song: Song, words: Lyrics?, startMs: Long) = SoundTraits(energy(heard), vocals(song, words, startMs), heard.bpm, heard.print)

private fun energy(heard: SoundMeter.Measured): Int {
    fun along(value: Double, low: Double, high: Double) = ((value - low) / (high - low)).coerceIn(0.0, 1.0)
    val print = heard.print
    val loud = along(20 * log10(heard.level), -22.0, -8.0)
    // how much the spectrum moves for how loud it is
    val busy = along(ln((print[29] / print[36].coerceAtLeast(1e-6f)).toDouble().coerceAtLeast(1.0)), ln(1_400.0), ln(4_700.0))
    val bright = along(print[26].toDouble(), 700.0, 3_100.0)
    val fast = heard.bpm?.let { along(it.toDouble(), 65.0, 155.0) } ?: 0.4
    return percent(along(0.5 * loud + 0.2 * busy + 0.2 * bright + 0.1 * fast, 0.1, 0.88))
}

// the lyrics say this better than the sound does; a song without any may be sung all the same
private fun vocals(song: Song, words: Lyrics?, startMs: Long): Int? {
    if (WITHOUT_VOICE.containsMatchIn(song.title)) return 1
    val lines = words?.lines.orEmpty().filter { it.displayText.any(Char::isLetter) }
    if (words == null || lines.isEmpty()) return null
    if (!words.synced) return if (lines.size < 6) 40 else 75
    val all = words.lines.sortedBy { it.startMs }
    val sung = all.mapIndexedNotNull { i, line ->
        if (line.displayText.none(Char::isLetter)) null else line.startMs to min(all.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE, line.startMs + LONGEST_LINE_MS)
    }
    fun share(from: Long, to: Long) = if (to <= from) 0.0 else sung.sumOf { (a, b) -> (min(b, to) - maxOf(a, from)).coerceAtLeast(0) }.toDouble() / (to - from)
    val whole = song.durationSec * 1000L
    val here = share(startMs, startMs + STRETCH_MS)
    return percent(if (whole <= 0) here else 0.65 * here + 0.35 * share(0, whole))
}

private fun percent(share: Double) = (1 + 99 * share).roundToInt().coerceIn(1, 100)
