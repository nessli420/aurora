package com.aurora.music.ui.testing

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ExperimentalTestApi
import com.aurora.music.ui.auth.AccountEnvironment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalTestApi::class)
class PageTestTest {
    // like a settings write, which asks the page's own queue for the new value
    @Test(timeout = 60_000) fun whatAPageLeftBehindStillEnds() {
        val over = CompletableDeferred<Unit>()
        var left: Job? = null
        AccountEnvironment().use { environment ->
            runPageTest {
                setContent {
                    environment.Content {
                        LaunchedEffect(Unit) {
                            val queue = coroutineContext[ContinuationInterceptor]!!
                            left = environment.container.scope.launch(Dispatchers.IO) {
                                withContext(NonCancellable) { over.await(); withContext(queue) {} }
                            }
                        }
                    }
                }
                waitUntil(timeoutMillis = 10_000) { left != null }
            }
            assertFalse(left!!.isCompleted)
            over.complete(Unit)
        }
        assertTrue(left!!.isCompleted)
    }

    @Test(timeout = 60_000) fun whatNeverEndsIsAFailure() {
        val stuck = Job()
        assertTrue(runCatching { stuck.joinAfterPages(50) }.exceptionOrNull() is IllegalStateException)
        stuck.complete()
        stuck.joinAfterPages(50)
    }
}
