package com.aurora.music.playback.loudness

import org.junit.Assert.*
import org.junit.Test

class GainPolicyTest {
    private fun db(policy: GainPolicy, tags: GainTags?) = policy.level(tags).db
    private val track = GainPolicy(GainPolicy.TRACK)

    @Test fun offLeavesEverySongAlone() = assertEquals(0.0, db(GainPolicy(preampDb = -6f, untaggedDb = -6f), GainTags(-3f)), 0.0)

    @Test fun theWantedGainIsUsedAndTheOtherOneStandsIn() {
        val tags = GainTags(-3f, -5f)
        assertEquals(-3.0, db(track, tags), 0.0)
        assertEquals(-5.0, db(GainPolicy(GainPolicy.ALBUM), tags), 0.0)
        assertEquals(-3.0, db(GainPolicy(GainPolicy.ALBUM), GainTags(track = -3f)), 0.0)
        assertEquals(-5.0, db(track, GainTags(album = -5f)), 0.0)
    }

    @Test fun aSongOnlyGetsLouderAsFarAsItsPeakAllows() {
        assertEquals(4.0, db(track, GainTags(4f, trackPeak = .5f)), 0.0)
        val held = track.level(GainTags(9f, trackPeak = .5f))
        assertEquals(6.02, held.db, .01); assertEquals(2.98, held.held, .01)
        assertEquals("without a peak nobody knows", 0.0, db(track, GainTags(4f)), 0.0)
        assertEquals("a peak above full scale comes down", -1.58, db(track, GainTags(-1f, trackPeak = 1.2f)), .01)
        assertEquals(-8.0, db(track, GainTags(-8f, trackPeak = 1.2f)), 0.0)
    }

    @Test fun preampAndTheLevelOfUntaggedSongsCount() {
        val policy = GainPolicy(GainPolicy.TRACK, preampDb = 5f, untaggedDb = -7f)
        assertEquals(-3.0, db(policy, GainTags(-8f)), 0.0)
        assertEquals(-7.0, db(policy, null), 0.0)
        assertFalse(policy.level(null).tagged)
        assertEquals("a gain that makes no sense stays in reach", -40.0, db(track, GainTags(-60f)), 0.0)
        assertEquals(.5012, policy.copy(untaggedDb = -6f).level(null).linear, 1e-4)
    }
}
