package com.aurora.music.desktop.web

import com.aurora.music.data.remote.SoundCloudWebSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class SoundCloudWebWriterTest {
    private class Page(private val loads: Boolean, private val answers: Boolean, private val receive: (String) -> Unit) : SoundCloudPage {
        var closed = false
        override suspend fun load(timeoutMs: Long) = loads
        override fun run(script: String) {
            val id = Regex("""id: (\d+), status: r""").find(script)!!.groupValues[1]
            if (answers) receive("""{"id":$id,"status":201,"body":"liked"}""")
        }
        override fun close() { closed = true }
    }

    private val opened = mutableListOf<Page>()

    // the first page is broken, every later one works
    private fun writer(loads: Boolean, answers: Boolean) = SoundCloudWebWriter(answerWithinMs = 50) { _, receive ->
        (if (opened.isEmpty()) Page(loads, answers, receive) else Page(loads = true, answers = true, receive)).also { opened += it }
    }

    private suspend fun SoundCloudWebWriter.like() =
        fetch(SoundCloudWebSession.ORIGINS.first(), "PUT", "https://api-v2.soundcloud.com/users/1/track_likes/2", "token", null, "application/json", prompt = false)

    @Test fun aPageThatCouldNotOpenIsNotAskedAgain() = brokenPage(loads = false, answers = false)

    @Test fun aPageThatGivesNoAnswerIsNotAskedAgain() = brokenPage(loads = true, answers = false)

    private fun brokenPage(loads: Boolean, answers: Boolean) {
        val writer = writer(loads, answers)
        assertThrows(IOException::class.java) { runBlocking { writer.like() } }
        assertEquals(201 to "liked", runBlocking { writer.like() })
        assertEquals(listOf(true, false), opened.map { it.closed })
    }

    @Test fun aWorkingPageStaysForTheNextChange() {
        val writer = writer(loads = true, answers = true)
        repeat(3) { assertEquals(201 to "liked", runBlocking { writer.like() }) }
        assertEquals(listOf(false), opened.map { it.closed })
    }
}
