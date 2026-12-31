package com.aurora.music.lights

// every colour of the theme as argb; the two rays run from the hem to the top with their fading in the alpha
class LightsScheme internal constructor(val dark: Boolean, val main: IntArray, val second: IntArray, private val roles: IntArray) {
    // the sky from top to horizon, at SKY_STOPS
    val sky: IntArray get() = roles.copyOfRange(0, 4)
    val skyTop: Int get() = roles[0]
    val skyMiddle: Int get() = roles[1]
    val skyBottom: Int get() = roles[2]
    val horizon: Int get() = roles[3]
    // laid over the top of a sky so what stands there can be read, at .72, .5 and 0 of its strength
    val veil: Int get() = roles[4]
    val mountainTop: Int get() = roles[5]
    val mountainFoot: Int get() = roles[6]
    // the edge of the snow, which fades into the ground
    val snow: Int get() = roles[7]
    val ground: Int get() = roles[8]
    val containerLow: Int get() = roles[9]
    val container: Int get() = roles[10]
    val containerHigh: Int get() = roles[11]
    // only while a finger or the pointer is on something; accent text belongs on the containers
    val pressed: Int get() = roles[12]
    // a hairline, and an edge that has to be seen
    val line: Int get() = roles[13]
    val outline: Int get() = roles[14]
    val ink: Int get() = roles[15]
    val inkSoft: Int get() = roles[16]
    val accent: Int get() = roles[17]
    val onAccent: Int get() = roles[18]
    // the accent as text on the ground, the snow, the containers and at the horizon
    val accentText: Int get() = roles[19]
    // the accent as text anywhere on the sky
    val accentOnSky: Int get() = roles[20]
    val accentContainer: Int get() = roles[21]
    val onAccentContainer: Int get() = roles[22]
    // the seek bar: the line where it has played and where not, its knob, the ring around that and the light in the air
    val hemPlayed: Int get() = roles[23]
    val hemRest: Int get() = roles[24]
    val knob: Int get() = roles[25]
    val knobRing: Int get() = roles[26]
    val glow: Int get() = roles[27]
    val star: Int get() = roles[28]

    // on the way from this scheme to another, for a fade between two songs
    fun toward(other: LightsScheme, k: Float): LightsScheme = when {
        !(k > 0f) -> this
        k >= 1f -> other
        else -> LightsScheme(other.dark, main.toward(other.main, k), second.toward(other.second, k), roles.toward(other.roles, k))
    }

    private fun IntArray.toward(other: IntArray, k: Float) = IntArray(size) { blend(this[it], other[it], k.toDouble()) }

    override fun equals(other: Any?) = other is LightsScheme && dark == other.dark && roles.contentEquals(other.roles) && main.contentEquals(other.main) && second.contentEquals(other.second)
    override fun hashCode() = roles.contentHashCode() * 31 + main.contentHashCode()

    companion object {
        const val RAY_STEPS = 256
        // where the colours of the sky sit between its top and the horizon; not to be written to
        val SKY_STOPS_DARK = floatArrayOf(0f, .5f, .82f, 1f)
        val SKY_STOPS_LIGHT = floatArrayOf(0f, .45f, .82f, 1f)
    }
}

val LightsScheme.skyStops: FloatArray get() = if (dark) LightsScheme.SKY_STOPS_DARK else LightsScheme.SKY_STOPS_LIGHT
