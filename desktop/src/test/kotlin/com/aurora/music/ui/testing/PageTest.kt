package com.aurora.music.ui.testing

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.runInternalSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import java.lang.ref.WeakReference

private val queues = ArrayList<WeakReference<TestCoroutineScheduler>>()

// the library's own runner lets other threads change the page while it is drawn and then loses updates, the app never does
@OptIn(ExperimentalTestApi::class, InternalTestApi::class, InternalComposeUiApi::class)
internal fun runPageTest(size: Size = Size(1024f, 768f), density: Density = Density(1f), block: SkikoComposeUiTest.() -> Unit) {
    val queue = StandardTestDispatcher()
    queues.removeAll { it.get() == null }
    queues += WeakReference(queue.scheduler)
    runInternalSkikoComposeUiTest(width = size.width.toInt(), height = size.height.toInt(), density = density, coroutineDispatcher = queue, block = block)
}

// a write that a page began still needs the queue of that page, which nothing runs once the test is over
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Job.joinAfterPages(timeoutMillis: Long = 20_000) {
    val until = System.nanoTime() + timeoutMillis * 1_000_000
    while (!isCompleted) {
        queues.forEach { it.get()?.runCurrent() }
        check(System.nanoTime() < until) { "still running after the page was closed: ${children.toList()}" }
        Thread.sleep(2)
    }
}
