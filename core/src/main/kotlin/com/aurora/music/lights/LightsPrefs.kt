package com.aurora.music.lights

// where the lights' colours come from
object LightsColorSource { const val PALETTE = 0; const val COVER = 1; const val OWN = 2 }

object LightsPalette {
    const val AURORA = 0; const val BOREALIS = 1; const val VIOLET = 2; const val EMBER = 3; const val ICE = 4; const val GOLD = 5
    // in the order they are offered
    val ALL = listOf(AURORA, BOREALIS, VIOLET, EMBER, ICE, GOLD)
}

object LightsShape { const val FOLDS = 0; const val VEIL = 1; const val PILLARS = 2 }

object LightsLandscape { const val MOUNTAINS = 0; const val SEA = 1; const val NONE = 2 }

data class LightsPrefs(
    val colorSource: Int = LightsColorSource.PALETTE,
    val palette: Int = LightsPalette.AURORA,
    val ownMain: Int = 0xFFFF2E7E.toInt(),
    val ownSecond: Int = 0xFF3DDCA7.toInt(),
    val shape: Int = LightsShape.FOLDS,
    val brightness: Float = 1f,
    val height: Float = 1f,
    val movement: Float = 1f,               // 0 stands still
    val withMusic: Boolean = true,
    val landscape: Int = LightsLandscape.MOUNTAINS,
    val stars: Boolean = true,              // only at night
    val onHome: Boolean = true,
    val inMiniPlayer: Boolean = true,
) {
    fun clamped(): LightsPrefs = DEFAULT.let { d ->
        copy(
            colorSource = colorSource.known(LightsColorSource.OWN, d.colorSource), palette = palette.known(LightsPalette.GOLD, d.palette),
            ownMain = ownMain or OPAQUE, ownSecond = ownSecond or OPAQUE, shape = shape.known(LightsShape.PILLARS, d.shape),
            brightness = safeBrightness, height = safeHeight, movement = safeMovement,
            landscape = landscape.known(LightsLandscape.NONE, d.landscape),
        )
    }

    // the same limits for every frame, without a copy
    internal val safeBrightness: Float get() = brightness.within(.4f, 1.5f)
    internal val safeHeight: Float get() = height.within(.5f, 1.5f)
    internal val safeMovement: Float get() = movement.within(0f, 2f)

    private fun Int.known(last: Int, fallback: Int) = if (this in 0..last) this else fallback
    private fun Float.within(low: Float, high: Float) = if (isFinite()) coerceIn(low, high) else 1f

    companion object {
        val BRIGHTNESS = 0.4f..1.5f
        val HEIGHT = 0.5f..1.5f
        val MOVEMENT = 0f..2f
        private const val OPAQUE = 0xFF shl 24
        private val DEFAULT = LightsPrefs()
    }
}
