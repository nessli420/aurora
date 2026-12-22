package com.aurora.music.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamedSongsTest {
    @Test fun songsThatCostAFullDownloadToAnalyzeWaitForWifi() {
        for (url in listOf("http://nas.local/rest/stream.view?id=1", "https://music.example/a.flac", "aurora-yt://abc?q=song&dur=200", SoundCloudBackend.sentinel("123")))
            assertTrue(url, streamed(url))
        for (url in listOf("content://media/external/audio/media/5", "file:///storage/emulated/0/a.mp3", "aurora-extension://key/7", ""))
            assertFalse(url, streamed(url))
    }
}
