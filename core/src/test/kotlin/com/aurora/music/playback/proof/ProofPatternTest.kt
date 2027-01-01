package com.aurora.music.playback.proof

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ProofPatternTest {
    @Test fun itUsesEveryLowBitAtMinus36DecibelsAndDiffersBetweenTheSides() {
        for (bits in listOf(16, 24, 32)) {
            val left = IntArray(50_000) { ProofPattern.sample(it.toLong(), 0, bits) }
            val right = IntArray(50_000) { ProofPattern.sample(it.toLong(), 1, bits) }
            val most = 1L shl (bits - 7)
            for (side in listOf(left, right)) {
                assertTrue(side.all { it >= -most && it < most })
                assertTrue(side.maxOf { abs(it.toLong()) } > most * 99 / 100)
                for (bit in 0 until bits - 7) assertTrue(side.count { it shr bit and 1 == 1 } in 22_000..28_000)
                assertTrue(side.count { it < 0 } in 22_000..28_000)
            }
            assertTrue(left.indices.count { left[it] == right[it] } < 100)
        }
    }

    @Test fun aMarkTellsWhereItIs() {
        for (block in listOf(0, 1, 77, 511)) {
            assertEquals(block, ProofPattern.sample(block * 256L, 0, 16))
            assertEquals(-1 - block, ProofPattern.sample(block * 256L, 1, 16))
        }
    }
}
