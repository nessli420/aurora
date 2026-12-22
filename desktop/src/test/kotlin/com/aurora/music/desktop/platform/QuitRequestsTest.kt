package com.aurora.music.desktop.platform

import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.desktop.QuitResponse

class QuitRequestsTest {
    private class Request : QuitResponse {
        val answers = mutableListOf<String>()
        override fun performQuit() { answers += "quit" }
        override fun cancelQuit() { answers += "cancel" }
    }

    @Test fun everyRequestIsGrantedButOnlyOnceAuroraHasClosed() {
        val requests = QuitRequests()
        val logOut = Request()
        val again = Request()
        requests.add(logOut)
        requests.add(again)
        assertEquals("nothing is answered while aurora still closes", emptyList<String>(), logOut.answers + again.answers)
        requests.answer()
        assertEquals(listOf("quit"), logOut.answers)
        assertEquals(listOf("quit"), again.answers)
        requests.answer()
        assertEquals(listOf("quit"), logOut.answers)
    }
}
