package com.aurora.music.data

import com.aurora.music.playback.engine.*
import org.junit.Assert.*
import org.junit.Test

class OutputRatePolicyTest {
    @Test fun policyRoundTripIsStrictAndMissingPreferenceUsesTheDefaults() {
        for (dither in DitherChoice.entries) for (resampler in ResamplerQuality.entries) {
            val policy = OutputRatePolicy(OutputRateMode.FIXED, 96_000, false, 192_000, dither, resampler)
            assertEquals(policy, OutputRatePolicyCodec.decode(OutputRatePolicyCodec.encode(policy)).getOrThrow())
        }
        assertEquals(OutputRatePolicy(dither = DitherChoice.AUTOMATIC, resampler = ResamplerQuality.HIGH), OutputRatePolicyCodec.decode(null).getOrThrow())
        val json = OutputRatePolicyCodec.encode(OutputRatePolicy(OutputRateMode.FIXED, 96_000))
        for (bad in listOf(json + "{}", json.replace("96000", "96000.5"), json.replace("\"schemaVersion\":3", "\"schemaVersion\":3,\"schemaVersion\":3"),
            json.replace("\"mode\":\"FIXED\"", "\"mode\":null"), json.replace("\"AUTOMATIC\"", "null"), json.replace("\"AUTOMATIC\"", "\"LOUD\""),
            json.replace("\"HIGH\"", "true"), json.replace(",\"resampler\":\"HIGH\"", ""), json.replace("\"schemaVersion\":3", "\"schemaVersion\":2"))) {
            assertTrue(bad, OutputRatePolicyCodec.decode(bad).isFailure)
        }
    }

    @Test fun storedPoliciesKeepTheirDitherAndFilter() {
        fun old(version: Int, fields: String) = """{"schemaVersion":$version,"mode":"FOLLOW_SOURCE","fixedRate":48000,"preserveFamily":true,"maximumRate":192000,$fields}"""
        fun read(json: String) = OutputRatePolicyCodec.decode(json)
        for ((json, choice) in listOf(old(1, "\"tpdfDither\":false") to DitherChoice.OFF, old(1, "\"tpdfDither\":true") to DitherChoice.TPDF,
            old(2, "\"tpdfDither\":false,\"noiseShaping\":true") to DitherChoice.OFF, old(2, "\"tpdfDither\":true,\"noiseShaping\":false") to DitherChoice.TPDF,
            old(2, "\"tpdfDither\":true,\"noiseShaping\":true") to DitherChoice.NOISE_SHAPED)) {
            assertEquals(OutputRatePolicy(dither = choice, resampler = ResamplerQuality.STANDARD), read(json).getOrThrow())
        }
        for (bad in listOf(old(2, "\"tpdfDither\":true"), old(1, "\"tpdfDither\":true,\"noiseShaping\":true"), old(2, "\"tpdfDither\":true,\"noiseShaping\":\"true\""),
            old(1, "\"tpdfDither\":true,\"resampler\":\"HIGH\""), old(4, "\"dither\":\"OFF\",\"resampler\":\"HIGH\""))) assertTrue(bad, read(bad).isFailure)
    }

    @Test fun automaticDitherOnlyCoversSixteenBits() {
        val policy = OutputRatePolicy()
        assertEquals(OutputDitherMode.TPDF, policy.ditherMode(PcmEncoding.SIGNED_16_LE))
        for (encoding in listOf(PcmEncoding.SIGNED_24_LE, PcmEncoding.SIGNED_32_LE, PcmEncoding.FLOAT_32_LE)) {
            assertEquals(OutputDitherMode.OFF, policy.ditherMode(encoding))
            assertNull(policy.ditherLabel(encoding, 48_000))
        }
        assertEquals("TPDF dither", policy.ditherLabel(PcmEncoding.SIGNED_16_LE, 48_000))
        assertNull(policy.copy(dither = DitherChoice.OFF).ditherLabel(PcmEncoding.SIGNED_16_LE, 48_000))
        val shaped = policy.copy(dither = DitherChoice.NOISE_SHAPED)
        assertEquals("TPDF dither", shaped.ditherLabel(PcmEncoding.SIGNED_16_LE, 32_000))
        assertEquals("9th-order noise-shaped dither (hearing-weighted)", shaped.ditherLabel(PcmEncoding.SIGNED_24_LE, 44_100))
        assertEquals("9th-order noise-shaped dither (noise moved above 20 kHz)", shaped.ditherLabel(PcmEncoding.SIGNED_16_LE, 96_000))
    }

    @Test fun compatibleMaximumPreservesSourceFamilyAndReportsFallback() {
        val supported = intArrayOf(44_100, 48_000, 96_000, 176_400, 192_000)
        val policy = OutputRatePolicy(mode = OutputRateMode.COMPATIBLE_MAXIMUM)
        assertEquals(176_400, OutputRateNegotiator.choose(44_100, policy, supported).sampleRate)
        assertEquals(176_400, OutputRateNegotiator.choose(11_025, policy, supported).sampleRate)
        assertEquals(192_000, OutputRateNegotiator.choose(48_000, policy, supported).sampleRate)
        assertNotNull(OutputRateNegotiator.choose(44_100, policy, intArrayOf(48_000, 96_000)).fallbackReason)
        assertNotNull(OutputRateNegotiator.choose(48_000, policy, intArrayOf()).fallbackReason)
        assertEquals(48_000, OutputRateNegotiator.choose(48_000, policy.copy(mode = OutputRateMode.FIXED, fixedRate = 384_000), supported).sampleRate)
    }
}
