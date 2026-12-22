package com.aurora.music.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurora.music.data.Session
import com.aurora.music.desktop.DesktopContainer
import com.aurora.music.desktop.closeAndJoin
import com.aurora.music.desktop.platform.DesktopPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import java.io.File

/** A view model of a signed-in app whose music server answers as the test says; null is a 500. */
class ServerLibrary(private val session: (String) -> Session, private val answer: (HttpUrl) -> String?) : ExternalResource() {
    private val temp = TemporaryFolder()
    val server = MockWebServer()

    override fun before() {
        temp.create()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                answer(requireNotNull(request.requestUrl))?.let { MockResponse().setHeader("Content-Type", "application/json").setBody(it) }
                    ?: MockResponse().setResponseCode(500)
        }
        server.start()
    }

    override fun after() {
        server.shutdown()
        temp.delete()
    }

    fun <M : ViewModel> with(create: (DesktopContainer) -> M, block: suspend CoroutineScope.(M) -> Unit) = runBlocking {
        val container = DesktopContainer(DesktopPaths(File(temp.root, "Roaming"), File(temp.root, "Local")))
        try {
            withTimeout(10_000) { container.sessionReady.first { it != null } }
            container.applySession(session(server.url("/").toString().trimEnd('/')))
            withContext(Dispatchers.Main) {
                val model = create(container)
                try { block(model) } finally { model.viewModelScope.cancel() }
            }
        } finally {
            container.closeAndJoin()
        }
    }
}
