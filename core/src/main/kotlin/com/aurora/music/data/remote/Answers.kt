package com.aurora.music.data.remote

import com.aurora.music.data.SubmitResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

// a request to read something ends as soon as nobody waits for it, so the time limits around it hold.
// a change blocks its thread until the answer is there: cut off half way, nobody would know whether it was made
internal suspend fun <T> OkHttpClient.answer(request: Request, read: (Response) -> T): T {
    currentCoroutineContext().ensureActive()
    if (request.method != "GET") return newCall(request).execute().use(read)
    return suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching { response.use(read) }
                if (continuation.isActive) continuation.resumeWith(answer)
            }
        })
    }
}

// a code that musicbrainz and listenbrainz never give is from something in between, so the submit is tried again
internal fun notTaken(code: Int): SubmitResult = when (code) {
    401 -> SubmitResult.UNAUTHORIZED
    400, 413, 415 -> SubmitResult.REJECTED
    else -> SubmitResult.RETRY
}

// how long the service asks to be left alone, which it gives in seconds or as a date
internal fun Response.retryAfterMs(): Long? = header("Retry-After")?.toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.times(1000)
    ?: headers.getDate("Retry-After")?.let { (it.time - System.currentTimeMillis()).coerceAtLeast(0) }
