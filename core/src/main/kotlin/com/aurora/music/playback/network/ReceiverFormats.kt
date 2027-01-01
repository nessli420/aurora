package com.aurora.music.playback.network

import com.aurora.music.playback.engine.PcmEncoding
import com.aurora.music.playback.network.audio.NetworkWaveWriter
import java.util.concurrent.ConcurrentHashMap

/** what is in the file a receiver gets, 0 where that isn't known. [original]: the song's own file, not one made here. */
data class SharedAudio(
    val mimeType: String, val sampleRate: Int = 0, val bits: Int = 0, val channels: Int = 0, val original: Boolean = false,
) {
    /** the last part of its protocolInfo, which the http answer has to repeat word for word. */
    val dlnaFeatures: String get() = listOfNotNull(
        when {
            mimeType == "audio/mpeg" && sampleRate in 32_000..48_000 -> "DLNA.ORG_PN=MP3"
            mimeType == "audio/L16" && sampleRate <= 48_000 -> "DLNA.ORG_PN=LPCM"
            else -> null
        },
        // bytes can be asked for, times can't
        "DLNA.ORG_OP=01", "DLNA.ORG_CI=${if (original) 0 else 1}", "DLNA.ORG_FLAGS=01700000000000000000000000000000",
    ).joinToString(";")
}

/** samples made here, always stereo. [raw]: without a header and with the high byte first, as audio/L16 wants them. */
data class PcmForm(val sampleRate: Int, val bits: Int, val mimeType: String, val raw: Boolean = false) {
    val encoding: PcmEncoding get() = if (bits > 16) PcmEncoding.SIGNED_24_LE else PcmEncoding.SIGNED_16_LE
    val audio: SharedAudio get() = SharedAudio(if (raw) "audio/L$bits" else NetworkWaveWriter.MIME_TYPE, sampleRate, bits, 2)

    companion object {
        /** what every receiver has always been sent. */
        val SAFE = PcmForm(NetworkWaveWriter.SAMPLE_RATE, 16, NetworkWaveWriter.MIME_TYPE)
    }
}

/** what a receiver turned out not to do, so the next song doesn't run into it again. Kept until the app ends. */
class ReceiverMemory {
    private val refused = LinkedHashSet<SharedAudio>()
    private val suspected = LinkedHashSet<SharedAudio>()
    private val played = HashSet<SharedAudio>()
    /** whether it can be told the next song ahead of time. Null until it was asked. */
    @Volatile var takesNext: Boolean? = null

    /** what fails at one rate and depth is not tried at the same or higher ones. */
    @Synchronized operator fun contains(audio: SharedAudio) = (refused + suspected).any {
        it.mimeType == audio.mimeType && it.original == audio.original &&
            audio.sampleRate >= it.sampleRate && audio.bits >= it.bits && audio.channels >= it.channels
    }
    /** [certain]: it named the format as the reason. Otherwise that takes a simpler form of the same song that plays. */
    @Synchronized fun refuse(audio: SharedAudio, certain: Boolean) { (if (certain) refused else suspected) += audio }
    /** the song plays now as [audio], so it was the format, unless that one has played before. */
    @Synchronized fun confirm(audio: SharedAudio) { played += audio; refused += suspected - played; suspected.clear() }
    /** another song's turn, and nothing ever told whether it was the format. */
    @Synchronized fun forgive() = suspected.clear()

    companion object {
        private val devices = ConcurrentHashMap<String, ReceiverMemory>()
        fun of(device: String): ReceiverMemory = devices.getOrPut(device) { ReceiverMemory() }
    }
}

/** picks what to send from a receiver's own list, where only 24 bit lpcm or flac is a sign that it plays more than 16 bits. */
class ReceiverFormats(
    private val protocols: List<DlnaProtocol>,
    private val memory: ReceiverMemory = ReceiverMemory(),
    // whether it may get a song's own file
    private val originals: Boolean = true,
) {
    private val lists24 = lists("audio/L24")
    private val listsFlac = lists("audio/flac")
    private val takesWave = lists("audio/wav")

    /** the name under which it takes the song's own file, or null. */
    fun original(audio: SharedAudio): String? = when {
        !originals || audio in memory -> null
        // float and 32 bit wavs are known by the same name, and hardly any speaker plays them
        audio.mimeType == NetworkWaveWriter.MIME_TYPE && audio.bits !in setOf(16, 24) -> null
        else -> name(audio.mimeType, audio.sampleRate, audio.channels)
    }

    /** the name to send a file under that is too long to be made into another: better one it may not know than none. */
    fun whole(audio: SharedAudio): String? = when {
        audio in memory -> null
        !originals || protocols.isEmpty() -> audio.mimeType
        else -> original(audio)
    }

    /** the best form for samples of [sourceRate] with [bits] worth keeping that stays small enough at this length. */
    fun pcm(sourceRate: Int, bits: Int, durationMs: Long): PcmForm {
        val own = sourceRate.takeIf { it in RATES } ?: if (sourceRate % 11_025 == 0) 44_100 else 48_000
        val rates = generateSequence(own) { rate -> (rate / 2).takeIf { it >= 44_100 } }.toList()
        val deep = if (bits > 16) rates.map { it to 24 } else emptyList()
        // when it has 24 bits, a high rate without them has nothing left to offer
        val plain = (if (bits > 16 && (lists24 || listsFlac)) rates.takeLast(1) else rates).map { it to 16 }
        return (deep + plain).firstNotNullOfOrNull { (rate, depth) ->
            form(rate, depth)?.takeIf { it.audio !in memory && NetworkWaveWriter.fits(durationMs, rate, depth) }
        } ?: simplest
    }

    /** what is left when everything else was refused. */
    val simplest: PcmForm get() = name("audio/wav", 48_000, 2)?.let { PcmForm(48_000, 16, it) }
        ?: listOf(48_000, 44_100).firstOrNull { name("audio/L16", it, 2) != null }?.let(::raw16) ?: PcmForm.SAFE

    /** takes note that [audio] can't be played there. False when there is nothing simpler to send. */
    fun refuse(audio: SharedAudio, certain: Boolean): Boolean {
        if (audio == simplest.audio) return false
        memory.refuse(audio, certain)
        return true
    }

    private fun raw16(rate: Int) = PcmForm(rate, 16, "audio/L16;rate=$rate;channels=2", raw = true)

    private fun form(rate: Int, bits: Int): PcmForm? {
        if (!takesWave) return name("audio/L$bits", rate, 2)?.let { PcmForm(rate, bits, "$it;rate=$rate;channels=2", raw = true) }
        val name = name("audio/wav", rate, 2) ?: return null
        val works = when {
            // its own words about 24 bits count more than a guess
            bits > 16 && lists24 -> lpcm(24, rate)
            listsFlac -> true
            else -> bits == 16 && (rate <= 48_000 || lpcm(16, rate) || lpcm(24, rate))
        }
        return if (works) PcmForm(rate, bits, name) else null
    }

    private fun lpcm(bits: Int, rate: Int) = name("audio/L$bits", rate, 2) != null
    private fun lists(type: String) = names(type).any { name -> protocols.any { it.names(name) } }
    private fun names(type: String) = listOf(type) + SAME_FORMAT.firstOrNull { type in it }.orEmpty()
    private fun name(type: String, rate: Int, channels: Int): String? {
        val details = (if (rate > 0) ";rate=$rate" else "") + if (channels > 0) ";channels=$channels" else ""
        return names(type).firstOrNull { name -> protocols.any { it.accepts(name + details) } }
    }

    private companion object {
        val RATES = setOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        val SAME_FORMAT = listOf(
            listOf("audio/wav", "audio/x-wav", "audio/wave", "audio/x-pn-wav", "audio/vnd.wave"),
            listOf("audio/mpeg", "audio/mp3", "audio/x-mp3", "audio/mpeg3", "audio/x-mpeg"),
            listOf("audio/flac", "audio/x-flac"),
            listOf("audio/mp4", "audio/m4a", "audio/x-m4a"),
            listOf("audio/aac", "audio/x-aac", "audio/aacp", "audio/vnd.dlna.adts"),
            listOf("audio/ogg", "audio/x-ogg"),
        )
    }
}
