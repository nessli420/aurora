package com.aurora.music.data

enum class EqDeviceKind(val examples: List<String>) {
    ALL(listOf("Sony WH-1000XM5", "AirPods", "HD 600", "SoundLink")),
    HEADPHONES(listOf("HD 600", "ATH-M50x", "DT 770", "WH-1000XM5")),
    IN_EAR(listOf("AirPods Pro", "Galaxy Buds", "Moondrop", "WF-1000XM5")),
    EARBUDS(listOf("OpenFit", "OpenRun", "AirPods 4", "VE Monk")),
    SPEAKERS(listOf("SoundLink", "Sonos Roam", "JBL 305", "Genelec")),
}

enum class EqProvider { AUTOEQ, SQUIG, SPINORAMA }

data class EqProfile(
    val name: String,
    val source: String,
    val path: String,
    val provider: EqProvider = EqProvider.AUTOEQ,
) {
    val id: String get() = "$provider|$path|$name"

    // AutoEQ records the actual measurement form factor in the directory, including the rig name.
    val kind: EqDeviceKind get() = when {
        provider == EqProvider.SPINORAMA -> EqDeviceKind.SPEAKERS
        provider == EqProvider.SQUIG -> EqDeviceKind.IN_EAR
        path.split('/').getOrNull(2)?.contains("in-ear") == true -> EqDeviceKind.IN_EAR
        path.split('/').getOrNull(2)?.contains("earbud") == true -> EqDeviceKind.EARBUDS
        else -> EqDeviceKind.HEADPHONES
    }
}

/** Filters for both sides, and the ones a file has for the left or the right side only. */
data class ParsedEq(val preampDb: Float, val bands: List<ParamBand>, val left: List<ParamBand> = emptyList(), val right: List<ParamBand> = emptyList()) {
    val filterCount: Int get() = bands.size + left.size + right.size
    val isFlat: Boolean get() = preampDb == 0f && filterCount == 0
}

enum class EqSkipReason { COMMAND, FILTER_TYPE, VALUES, RANGE, CHANNEL, LIMIT, SAMPLE_RATE, PRESET, SCOPE }

/** [line] counts lines, or filters in a JSON file, and is 0 when neither applies. */
data class SkippedEqLine(val line: Int, val text: String, val reason: EqSkipReason)

/**
 * What a file gave and what it did not. [graphicErrorDb] is how far the filters stray from a graphic curve in the file,
 * [approximated] counts filters that only have a close relative here.
 */
data class EqImport(val eq: ParsedEq, val skipped: List<SkippedEqLine> = emptyList(), val graphicErrorDb: Float? = null, val approximated: Int = 0)
