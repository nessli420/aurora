package com.aurora.music.data.remote

import com.aurora.music.util.AppLog
import okhttp3.Cookie

/** A saved login that takes over the cookies YouTube renews, as a browser would. */
class YouTubeMusicLogin(
    private val read: () -> String,
    private val save: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var stored = ""
    private var current: YouTubeMusicWebSession? = null
    private var savedAt = now()

    @Synchronized fun session(): YouTubeMusicWebSession {
        val saved = read()
        current?.takeIf { saved == stored }?.let { return it }
        current = null
        return YouTubeMusicWebSession.decode(saved).also { current = it; stored = saved }
    }

    // a cookie that changes with every answer isn't worth a write each time
    @Synchronized fun renew(cookies: List<Cookie>) {
        // signed out while the answer was on its way
        if (read().isBlank()) return
        try {
            val before = session()
            val after = before.renewed(cookies, now())
            if (after === before) return
            current = after
            if (after.sameLogin(before) && now() - savedAt < SAVE_EVERY_MS) return
            val encoded = after.encode()
            save(encoded)
            stored = encoded
            savedAt = now()
        } catch (e: Exception) {
            AppLog.w("YouTubeMusicLogin", "Renewed cookies could not be saved", e)
        }
    }

    private companion object {
        const val SAVE_EVERY_MS = 10 * 60_000L
    }
}
