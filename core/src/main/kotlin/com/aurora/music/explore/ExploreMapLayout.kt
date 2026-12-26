package com.aurora.music.explore

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Where an artist's picture and name go: the middle of their cell. */
data class MapSpot(val x: Float, val y: Float)

/** Lays the taste map out for a surface of any size. The same artists always come out the same way. */
object ExploreMapLayout {
    /** How many artists a surface holds with air between them. */
    fun capacity(width: Float, height: Float, cellWidth: Float, cellHeight: Float, most: Int = 26): Int =
        if (width < cellWidth || height < cellHeight) 0 else (width * height * ROOM / (cellWidth * cellHeight)).toInt().coerceIn(1, most)

    /** How far out each ring reaches, of the way from the middle to the edge. */
    fun bands(reach: Reach): Map<Int, ClosedFloatingPointRange<Float>> = when (reach) {
        Reach.NEAR -> mapOf(0 to 0.10f..0.48f, 1 to 0.70f..1f)
        Reach.FURTHER -> mapOf(0 to 0.08f..0.36f, 1 to 0.52f..0.68f, 2 to 0.84f..1f)
        Reach.FAR -> mapOf(0 to 0.05f..0.22f, 1 to 0.36f..0.46f, 2 to 0.54f..0.68f, 3 to 0.86f..1f)
    }

    /**
     * The artists that found a place; one without room for it is left out instead of covering another. The direction of each comes
     * from [all], so it stays the same when the reach changes or somebody leaves.
     */
    fun place(artists: List<MapArtist>, reach: Reach, width: Float, height: Float, cellWidth: Float, cellHeight: Float, all: List<MapArtist> = artists): Map<String, MapSpot> {
        if (artists.isEmpty() || width < cellWidth || height < cellHeight) return emptyMap()
        val angles = angles(all.ifEmpty { artists })
        val bands = bands(reach)
        val rx = (width - cellWidth) / 2
        val ry = (height - cellHeight) / 2
        val out = LinkedHashMap<String, MapSpot>()
        for (artist in artists.sortedWith(compareBy<MapArtist> { it.ring }.thenByDescending { it.strength })) {
            val band = bands[artist.ring] ?: bands.getValue(bands.keys.max())
            val r = band.endInclusive - (band.endInclusive - band.start) * artist.strength.coerceIn(0f, 1f)
            val angle = angles[artist.key] ?: START
            val x = width / 2 + (rx * r * cos(angle)).toFloat()
            val y = height / 2 + (ry * r * sin(angle)).toFloat()
            free(x, y, out.values, width, height, cellWidth, cellHeight)?.let { out[artist.key] = it }
        }
        return out
    }

    // artists that lead to the same people sit side by side, and everyone else in the direction of whoever leads to them
    private fun angles(artists: List<MapArtist>): Map<String, Double> {
        val home = artists.filter { it.ring == 0 }.sortedWith(compareByDescending<MapArtist> { it.strength }.thenBy { it.key })
        val shared = HashMap<Pair<String, String>, Int>()
        for (artist in artists) for (a in artist.near) for (b in artist.near) if (a != b) shared.merge(a to b, 1, Int::plus)
        val order = ArrayList<MapArtist>()
        val left = home.toMutableList()
        while (left.isNotEmpty()) {
            val last = order.lastOrNull()
            val next = if (last == null) left.first() else left.maxBy { shared[last.key to it.key] ?: 0 }
            left -= next
            order += next
        }
        val angles = HashMap<String, Double>()
        // from the upper left, so the strongest artist is where the eye starts
        order.forEachIndexed { i, artist -> angles[artist.key] = START + 2 * PI * i / order.size }
        val spread = HashMap<String, Int>()
        for (artist in artists.filter { it.ring > 0 }.sortedWith(compareBy<MapArtist> { it.ring }.thenByDescending { it.strength })) {
            val from = artist.near.filter { it in angles }
            val x = from.withIndex().sumOf { (i, key) -> cos(angles.getValue(key)) / (i + 1) }
            val y = from.withIndex().sumOf { (i, key) -> sin(angles.getValue(key)) / (i + 1) }
            val towards = if (from.isEmpty() || abs(x) + abs(y) < 0.05) 2 * PI * (artist.key.hashCode() and 0xffff) / 0xffff else atan2(y, x)
            // several that one artist leads to fan out around that direction
            val turn = spread.merge("${artist.ring}:${from.firstOrNull()}", 1, Int::plus)!! - 1
            val side = if (turn % 2 == 0) turn / 2 else -(turn + 1) / 2
            angles[artist.key] = towards + side * FAN
        }
        return angles
    }

    // the closest place that covers nobody
    private fun free(x: Float, y: Float, taken: Collection<MapSpot>, width: Float, height: Float, cellWidth: Float, cellHeight: Float): MapSpot? {
        fun open(px: Float, py: Float) = taken.none { abs(it.x - px) < cellWidth && abs(it.y - py) < cellHeight }
        val halfW = cellWidth / 2
        val halfH = cellHeight / 2
        val startX = x.coerceIn(halfW, width - halfW)
        val startY = y.coerceIn(halfH, height - halfH)
        if (open(startX, startY)) return MapSpot(startX, startY)
        var best: MapSpot? = null
        var bestAway = Float.MAX_VALUE
        val stepX = cellWidth / STEPS
        val stepY = cellHeight / STEPS
        var py = halfH
        while (py <= height - halfH + 0.01f) {
            var px = halfW
            while (px <= width - halfW + 0.01f) {
                val dx = (px - startX) / cellWidth
                val dy = (py - startY) / cellHeight
                val away = dx * dx + dy * dy
                if (away < bestAway && open(px, py)) { best = MapSpot(px, py); bestAway = away }
                px += stepX
            }
            py += stepY
        }
        return best
    }

    private const val ROOM = 0.44f
    private const val STEPS = 8f
    private const val START = -PI * 0.75
    private const val FAN = 0.42
}
