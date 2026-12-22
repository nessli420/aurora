package com.aurora.music.playback

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.PackageInfoCompat

/**
 * Which apps may browse the library and control playback: the phone's own controls, cars, watches, and apps the listener
 * gave access to notifications, which see every player anyway. The service is open to all apps because a car needs that,
 * and the name a caller gives itself proves nothing, so this goes by uid.
 */
internal class ControllerAccess(private val context: Context) {
    fun own(uid: Int): Boolean = uid == Process.myUid()

    fun allows(uid: Int): Boolean = allowed(uid, Process.myUid(), Build.VERSION.SDK_INT, packages(uid),
        permitted = { context.checkPermission(it, -1, uid) == PackageManager.PERMISSION_GRANTED },
        readsNotifications = { it in NotificationManagerCompat.getEnabledListenerPackages(context) },
        signedBy = ::signedBy)

    fun isAndroidAuto(uid: Int): Boolean = ANDROID_AUTO in packages(uid)

    fun packages(uid: Int): List<String> = context.packageManager.getPackagesForUid(uid).orEmpty().toList()

    private fun signedBy(name: String, certificate: String): Boolean = runCatching {
        val digest = certificate.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        PackageInfoCompat.hasSignatures(context.packageManager, name, mapOf(digest to PackageManager.CERT_INPUT_SHA256), false)
    }.getOrDefault(false)

    companion object {
        private const val ANDROID_AUTO = "com.google.android.projection.gearhead"
        private const val UIDS_PER_USER = 100_000
        private val SYSTEM_PERMISSIONS = listOf(Manifest.permission.MEDIA_CONTENT_CONTROL, "android.permission.STATUS_BAR_SERVICE")

        // sha-256 of the release certificates, from the allowed callers of google's own sample player
        private val KNOWN = mapOf(
            ANDROID_AUTO to listOf("fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
                "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295"),
            "com.google.android.wearable.app" to listOf("85cd5973541be6f477d847a0bcc6aa2527684b819cd5968529664cb07157b6fe"),
            "com.google.android.googlequicksearchbox" to listOf("f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"),
            "com.google.android.carassistant" to listOf("74b6fbf710e8d90d44d340125889b42306a62c4379d0e5a66220e3a68abf90e2"),
        )

        fun allowed(uid: Int, ownUid: Int, sdk: Int, packages: List<String>, permitted: (String) -> Boolean,
            readsNotifications: (String) -> Boolean, signedBy: (String, String) -> Boolean): Boolean = when {
            uid == ownUid -> true
            // android 8 doesn't say who is behind the lock screen or a headset, a browsing app has its uid there too
            uid < 0 -> sdk < Build.VERSION_CODES.P
            // the system's own uids, bluetooth has one
            uid % UIDS_PER_USER < Process.FIRST_APPLICATION_UID -> true
            SYSTEM_PERMISSIONS.any(permitted) -> true
            else -> packages.any { name -> readsNotifications(name) || KNOWN[name].orEmpty().any { signedBy(name, it) } }
        }

        /** Only Aurora itself may name what is opened. From other apps an item asks for something in the library. */
        fun keepsAddress(uid: Int, ownUid: Int, hasAddress: Boolean): Boolean = hasAddress && uid == ownUid
    }
}
