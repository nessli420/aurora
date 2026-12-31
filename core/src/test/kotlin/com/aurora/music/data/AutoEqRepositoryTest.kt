package com.aurora.music.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutoEqRepositoryTest {
    private val server = MockWebServer()
    private val repository by lazy { AutoEqRepository(OkHttpClient(), server.url("/headphones").toString(), server.url("/speakers").toString()) }

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    @Test fun bothListsComeWithTheApp() = runBlocking {
        val index = repository.ensureIndex()
        assertTrue(index.count { it.provider == EqProvider.AUTOEQ } > 5000)
        assertTrue(index.count { it.provider == EqProvider.SPINORAMA } > 1000)
        assertTrue(repository.search("hd 600", EqDeviceKind.HEADPHONES).first().name.contains("HD 600"))
        assertTrue(repository.search("", EqDeviceKind.SPEAKERS, 20).all { it.provider == EqProvider.SPINORAMA })
    }

    @Test fun aPresetIsLoadedFromItsOwnPlaceAndSaysWhatItLeftOut() = runBlocking {
        server.enqueue(MockResponse().setBody("Preamp: -6 dB\nFilter 1: ON PK Fc 100 Hz Gain 3 dB Q 1\nFilter 2: ON XX Fc 100 Hz Gain 3 dB Q 1\n"))
        val preset = repository.fetch(EqProfile("HD 600", "oratory1990", "results/over ear/HD 600 ParametricEQ.txt"))
        assertEquals(ParsedEq(-6f, listOf(ParamBand(100f, 3f, 1f))), preset?.eq)
        assertEquals(listOf(EqSkipReason.FILTER_TYPE), preset?.skipped?.map { it.reason })
        assertEquals("/headphones/results/over%20ear/HD%20600%20ParametricEQ.txt", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(repository.fetch(EqProfile("LS50", "Spinorama", "datas/eq/LS50/iir-autoeq.txt", EqProvider.SPINORAMA)))
        assertEquals("/speakers/datas/eq/LS50/iir-autoeq.txt", server.takeRequest().path)
    }
}
