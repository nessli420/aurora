package com.aurora.music.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.MalformedURLException

class AudiobookshelfAuthTest {
    // both apps have a text for this kind of failure
    @Test fun anAddressThatIsMoreThanAnAddressIsNamedAsTheProblem() {
        for (address in listOf("https://reader:secret@books.example", "https://books.example/?library=1", "https://books.example/#audiobooks", "https://")) {
            assertThrows(address, MalformedURLException::class.java) { runBlocking { AudiobookshelfAuth.connect(address, "key") } }
        }
    }
}
