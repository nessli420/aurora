package com.aurora.music.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionRequestTest {
    @Test fun anInstantNoMeansAndroidNoLongerAsks() {
        assertTrue(promptSuppressed(mapOf("audio" to false), waitedMs = 30))
        assertTrue(promptSuppressed(mapOf("fine" to false, "coarse" to false), waitedMs = 30))
    }

    @Test fun aPersonNeedsLongerToSayNo() {
        assertFalse(promptSuppressed(mapOf("audio" to false), waitedMs = 1_200))
    }

    @Test fun aGrantOrACancelledRequestOpensNoSettings() {
        assertFalse(promptSuppressed(mapOf("audio" to true), waitedMs = 30))
        assertFalse(promptSuppressed(mapOf("fine" to false, "coarse" to true), waitedMs = 30))
        assertFalse(promptSuppressed(emptyMap(), waitedMs = 30))
    }
}
