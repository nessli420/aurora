package com.aurora.music.ui.podcasts

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.aurora.music.ui.home.BrowseScene
import com.aurora.music.ui.screens.podcasts.PodcastDetailScreen
import com.aurora.music.ui.testing.edt
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastDetailScreenTest {
    private val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }

    @Test fun aFeedThatFailedCanBeAskedForAgain() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""<rss><channel><title>Night Signals</title><item><title>Pilot</title>
            <enclosure url="https://example.com/1.mp3" type="audio/mpeg"/><guid>ep-1</guid></item></channel></rss>"""))
        val played = mutableListOf<String>()
        BrowseScene("podcast", 1208, 700) {
            CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                PodcastDetailScreen(PaddingValues(), server.url("/feed").toString(), "Night Signals", "", "", onBack = {}, onPlay = { played += it.title })
            }
        }.use { scene ->
            fun clickUntil(x: Float, y: Float, done: () -> Boolean): Boolean {
                val end = System.nanoTime() + 10_000_000_000
                while (!done() && System.nanoTime() < end) { scene.click(x, y); Thread.sleep(20) }
                return done()
            }
            assertTrue("try again", clickUntil(604f, 382f) { server.requestCount == 2 })
            assertTrue("the episode", clickUntil(300f, 245f) { played.isNotEmpty() })
            assertEquals("Pilot", played.first())
            edt { owner.viewModelStore.clear() }
        }
    }
}
