package com.aurora.music.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionKeyTest {
    // likes, queues and downloads name their songs by these
    @Test fun keysStayTheSame() {
        assertEquals("ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb", ExtensionManager.key("a"))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ExtensionManager.key(""))
    }
}
