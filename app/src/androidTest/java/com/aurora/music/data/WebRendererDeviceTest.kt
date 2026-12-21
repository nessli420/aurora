package com.aurora.music.data

import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.aurora.music.util.SafeWebViewClient
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** chrome://crash ends a page's renderer the way low memory does; unhandled it would take this process along. */
class WebRendererDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun aCrashedPageIsClearedAwayAndTheAppGoesOn() {
        val gone = CountDownLatch(1)
        lateinit var page: WebView
        instrumentation.runOnMainSync {
            page = WebView(instrumentation.targetContext)
            FrameLayout(instrumentation.targetContext).addView(page)
            page.webViewClient = SafeWebViewClient { if (it === page) gone.countDown() }
            page.loadUrl("chrome://crash")
        }
        assertTrue("the page was reported gone", gone.await(30, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { assertNull(page.parent) }

        // the next page starts with a renderer of its own
        val answered = CountDownLatch(1)
        lateinit var next: WebView
        instrumentation.runOnMainSync {
            next = WebView(instrumentation.targetContext)
            next.settings.javaScriptEnabled = true
            next.evaluateJavascript("1 + 1") { if (it == "2") answered.countDown() }
        }
        assertTrue("a new page answers", answered.await(30, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { next.destroy() }
    }
}
