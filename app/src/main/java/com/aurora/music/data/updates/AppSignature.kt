package com.aurora.music.data.updates

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

// the public certificate that signs aurora's own releases, as sha-256
private const val AURORA_CERTIFICATE = "6da424ca7b3b22aa8a7be5c9619820643d5ed1db32d4e7623a7bd0f27be86f55"

// android refuses an apk from github over a copy that f-droid signed with its own key
@Suppress("DEPRECATION")
fun signedByAurora(context: Context): Boolean {
    val signer = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.singleOrNull()
        ?: return false
    return MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) } == AURORA_CERTIFICATE
}
