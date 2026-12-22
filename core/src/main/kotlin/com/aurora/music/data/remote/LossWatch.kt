package com.aurora.music.data.remote

import com.aurora.music.playback.LostConnection
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

// tells a lost connection from a song without a stream, for code that answers null to both and calls on its own thread
class LossWatch : Interceptor {
    private val loss = ThreadLocal<IOException?>()

    override fun intercept(chain: Interceptor.Chain): Response = try {
        chain.proceed(chain.request())
    } catch (e: IOException) {
        if (LostConnection.isConnectionLoss(e)) loss.set(e)
        throw e
    }

    fun <T : Any> orThrow(block: () -> T?): T? {
        loss.remove()
        return block() ?: loss.get()?.let { throw it }
    }
}
