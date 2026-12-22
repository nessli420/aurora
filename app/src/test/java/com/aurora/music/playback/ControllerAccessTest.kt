package com.aurora.music.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerAccessTest {
    private val own = 10_321
    private val stranger = 10_400
    private val androidAuto = "com.google.android.projection.gearhead"

    private fun allowed(uid: Int, vararg packages: String, sdk: Int = 35, permissions: Set<String> = emptySet(),
        listeners: Set<String> = emptySet(), certificates: Map<String, String> = emptyMap()) =
        ControllerAccess.allowed(uid, own, sdk, packages.toList(), permitted = { it in permissions }, readsNotifications = { it in listeners },
            signedBy = { name, certificate -> certificates[name] == certificate })

    @Test fun anAppWithoutAccessIsTurnedAway() {
        assertFalse(allowed(stranger, "com.example.stranger"))
        assertFalse(allowed(stranger, "com.example.stranger", listeners = setOf("com.example.watch")))
        assertFalse(allowed(stranger, "com.example.stranger", permissions = setOf("android.permission.INTERNET")))
        assertFalse(allowed(stranger))
        // the same app in a second profile of the phone
        assertFalse(allowed(1_000_000 + stranger, "com.example.stranger"))
    }

    @Test fun auroraAndThePhoneItselfConnect() {
        assertTrue(allowed(own, "com.aurora.music"))
        for (system in listOf(0, 1000, 1002, 1_001_002)) assertTrue("$system", allowed(system))
        // the lock screen and notification shade have an ordinary uid
        assertTrue(allowed(10_050, "com.android.systemui", permissions = setOf("android.permission.STATUS_BAR_SERVICE")))
        assertTrue(allowed(10_051, "com.google.android.gms", permissions = setOf("android.permission.MEDIA_CONTENT_CONTROL")))
    }

    @Test fun android8DoesNotSayWhoControlsTheSession() {
        assertTrue(allowed(-1, sdk = 26))
        assertTrue(allowed(-1, sdk = 27))
        assertFalse(allowed(-1, sdk = 28))
        // an app that browses the library is known there as well
        assertFalse(allowed(stranger, "com.example.stranger", sdk = 26))
    }

    @Test fun appsThatReadNotificationsConnect() {
        assertTrue(allowed(stranger, "com.example.watch", listeners = setOf("com.example.watch")))
        assertTrue(allowed(stranger, "com.example.other", "com.example.watch", listeners = setOf("com.example.watch")))
    }

    @Test fun androidAutoIsKnownByItsCertificateNotItsName() {
        val google = "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf"
        assertTrue(allowed(stranger, androidAuto, certificates = mapOf(androidAuto to google)))
        assertTrue(allowed(stranger, androidAuto, certificates = mapOf(androidAuto to "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295")))
        assertFalse(allowed(stranger, androidAuto, certificates = mapOf(androidAuto to "00".repeat(32))))
        assertFalse(allowed(stranger, "com.example.stranger", certificates = mapOf("com.example.stranger" to google)))
    }

    @Test fun onlyAuroraNamesWhatIsOpened() {
        assertTrue(ControllerAccess.keepsAddress(own, own, hasAddress = true))
        assertFalse(ControllerAccess.keepsAddress(stranger, own, hasAddress = true))
        assertFalse(ControllerAccess.keepsAddress(1000, own, hasAddress = true))
        assertFalse(ControllerAccess.keepsAddress(-1, own, hasAddress = true))
        assertFalse(ControllerAccess.keepsAddress(own, own, hasAddress = false))
    }
}
