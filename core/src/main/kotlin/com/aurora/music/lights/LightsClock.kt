package com.aurora.music.lights

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

// what moves the lights: a phase that only ever runs on, eased loudness and an eased place in the song
class LightsClock(song: Int = 0) {
    var phase = 40.0; private set
    // 1 while music plays, eases to 0 when it stops
    var energy = 0f; private set
    // the place in the song as shown, which follows a seek softly, and the flash that goes with one
    var progress = 0f; private set
    var flare = 0f; private set
    // loudness along the curtain, 0..1
    val levels = FloatArray(BANDS)
    // nothing moves any more, so no further frame is needed
    var still = false; private set

    private var from = song
    private var to = song
    private var next = song
    private var fromEdge = edge(song)
    private var toEdge = fromEdge
    private var turned = 1f

    // where the second rays show changes with each song
    fun song(seed: Int) {
        next = seed
        // a change that is under way ends first, so no fold jumps
        if (turned == 1f) turn()
    }

    private fun turn() {
        if (next == to) return
        from = to; fromEdge = toEdge
        to = next; toEdge = edge(to); turned = 0f; still = false
    }

    // seconds since the last frame; bands: loudness from bass to treble if it is known, else level spreads over them
    fun step(seconds: Float, playing: Boolean, place: Float, prefs: LightsPrefs, level: Float = 0f, bands: FloatArray? = null) {
        val dt = if (seconds.isFinite()) seconds.coerceIn(0f, .1f) else 0f
        val movement = prefs.safeMovement
        val moves = playing && movement > 0f
        energy = near(energy, if (moves) 1f else 0f, dt * 1.6f)
        phase += dt * energy * 1.5 * movement
        var restless = moves || energy > 0f
        for (b in 0 until BANDS) {
            val target = when {
                movement == 0f -> REST
                !playing -> 0f
                !prefs.withMusic -> REST
                else -> heard(b, level, bands) * min(1f, movement)
            }
            levels[b] = near(levels[b], target, dt * 5)
            if (levels[b] != target) restless = true
        }
        val aim = if (place.isFinite()) place.coerceIn(0f, 1f) else 0f
        val jump = aim - progress
        flare = max(flare * exp(-dt * 2), min(1f, abs(jump) * 7)).let { if (it < .01f) 0f else it }
        progress = near(progress, aim, dt * 9)
        turned = min(1f, turned + dt * 1.6f)
        if (turned == 1f) turn()
        still = !restless && flare == 0f && progress == aim && turned == 1f
    }

    // a still picture of this place, for reduced motion and previews
    fun rest(place: Float = 0f) {
        turn()
        energy = 0f; flare = 0f; turned = 1f; still = true
        progress = if (place.isFinite()) place.coerceIn(0f, 1f) else 0f
        levels.fill(REST)
    }

    // how much of the second ray shows at a place, in dp
    internal fun second(x: Double): Float {
        val now = patch(x, to, toEdge)
        return if (turned >= 1f) now else patch(x, from, fromEdge).let { it + (now - it) * turned }
    }

    private fun patch(x: Double, song: Int, edge: Float) = ease(edge, edge + .18f, LightsNoise.noise(x / 74 + song * 4.37 + 3.3, 77))

    // a song that would be mostly second rays gets fewer of them, so the main colour always leads
    private fun edge(song: Int): Float {
        var sum = 0f
        for (i in 0 until 6) sum += LightsNoise.noise(i + .5 + song * 4.37 + 3.3, 77)
        return .5f + max(0f, sum / 6 - .48f)
    }

    private fun heard(b: Int, level: Float, bands: FloatArray?): Float {
        val v = if (bands != null && bands.isNotEmpty()) bands[b * bands.size / BANDS] else level * (.7f + .45f * LightsNoise.noise(phase * 1.1 + b * 9, 5))
        return if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
    }

    private fun near(now: Float, target: Float, k: Float): Float = (now + (target - now) * (1 - exp(-k))).let { if (abs(target - it) < .002f && k > 0f) target else it }

    companion object {
        const val BANDS = 6
        private const val REST = .35f
    }
}
