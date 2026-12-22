package com.aurora.music.viewmodel

import androidx.lifecycle.viewModelScope
import com.aurora.music.data.Session
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccountSwitchTest {
    @get:Rule val temp = TemporaryFolder()

    // small numbers as ids, so both accounts have a playlist 7
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                if (url.encodedPath != "/rest/getPlaylist.view") return MockResponse().setResponseCode(500)
                val user = url.queryParameter("u")
                return MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"subsonic-response":{"status":"ok","playlist":{"id":"7","name":"$user","songCount":1,"entry":[{"id":"1","title":"$user"}]}}}""")
            }
        }
    }

    @Test fun anOpenPlaylistIsReadAgainFromTheAccountThatIsSignedInNow() = server.use {
        fun account(user: String) = Session(server.url("/").toString().trimEnd('/'), user, "salt", "token")
        val container = DesktopContainer(DesktopPaths(temp.newFolder("roaming"), temp.newFolder("local")))
        try {
            runBlocking {
                withTimeout(10_000) { container.sessionReady.first { it != null } }
                container.applySession(account("mara"))
                val epoch = withTimeout(10_000) { container.accountEpoch.first { it > 0 } }
                withContext(Dispatchers.Main) {
                    val model = DetailViewModel(container)
                    suspend fun shown() = withTimeout(10_000) { model.state.first { !it.loading && it.data != null } }.data?.info?.title
                    try {
                        model.load("playlist", "7")
                        assertEquals("mara", shown())
                        val suggestions = model.suggestions("7", 5)
                        assertSame(suggestions, model.suggestions("7", 5))
                        container.switchSession(account("alex"))
                        withTimeout(10_000) { container.accountEpoch.first { it > epoch } }
                        model.load("playlist", "7")
                        assertEquals("alex", withTimeout(10_000) { model.state.first { it.data?.info?.title == "alex" } }.data?.info?.title)
                        assertNotSame(suggestions, model.suggestions("7", 5))
                    } finally { model.viewModelScope.cancel() }
                }
            }
        } finally { container.closeAndJoin() }
    }
}
