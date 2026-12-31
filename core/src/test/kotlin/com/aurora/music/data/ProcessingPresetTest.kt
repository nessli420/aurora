package com.aurora.music.data

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ProcessingPresetTest {
    private fun fixture() = ProcessingPreset(
        id = UUID.randomUUID().toString(), name = "Speakers", createdAtMs = 123456L,
        audio = AudioPrefs(
            eqEnabled = true, eqPreset = 3, eqBands = listOf(-123, 456), bassBoost = 123,
            virtualizer = 321, loudnessGain = 99, replayGain = 2, dspMode = DspMode.CUSTOM,
            dspGraphicBands = listOf(-1.25f, 2.5f),
            dspParametric = listOf(ParamBand(80f, -3.5f, 0.71f, BandType.LOW_SHELF), ParamBand(12000f, 2f, 1.4f, BandType.HIGH_SHELF)),
            dspPreampDb = -4f, dspBalance = -0.2f, dspWidth = 1.4f, dspCrossfeed = 0.3f,
            dspLimiterEnabled = false, dspLimiterCeilingDb = -1.2f, dspCompEnabled = true,
            dspCompThreshDb = -22f, dspCompRatio = 3.2f, dspConvEnabled = true,
            dspConvIrPath = "/private/ir.wav", dspConvIrName = "Room.wav", dspConvMakeupDb = -2f,
            dspGraphicLayout = 2, dspSaturation = 0.1f, dspDelayLeftMs = 3f, dspDelayRightMs = 4f,
            dspTrimLeftDb = -2f, dspTrimRightDb = -1f,
        ),
        playback = ProcessingPlaybackPrefs(true, 9, "POWER", false, false, 1.25f, true, true, true, true),
        activeEqProfile = "My room", irSha256 = "ab".repeat(32),
    )

    private fun changedJson(change: (com.google.gson.JsonObject) -> Unit): String {
        val array = JsonParser.parseString(ProcessingPresetCodec.encode(listOf(fixture()))).asJsonArray
        change(array[0].asJsonObject)
        return array.toString()
    }

    @Test fun roundTripPreservesEveryCurrentProcessingField() {
        val preset = fixture()
        val read = ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(listOf(preset)))
        assertNull(read.error)
        assertEquals(listOf(preset), read.presets)
    }

    @Test fun missingEnvelopeFieldsNeverCreateGsonZeroDefaults() {
        listOf("id", "name", "schemaVersion", "createdAtMs", "audio", "playback", "activeEqProfile", "irSha256", "rack").forEach { field ->
            assertNotNull(field, ProcessingPresetCodec.decode(changedJson { it.remove(field) }).error)
        }
    }

    @Test fun missingOrNullAudioFieldsAreRejectedInsteadOfPartiallyApplied() {
        val json = JsonParser.parseString(ProcessingPresetCodec.encode(listOf(fixture()))).asJsonArray
        val fields = json[0].asJsonObject.getAsJsonObject("audio").keySet().toList()
        fields.forEach { field ->
            assertNotNull(field, ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("audio").remove(field) }).error)
            assertNotNull(field, ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("audio").add(field, null) }).error)
        }
    }

    @Test fun aPresetFromBeforeTheCurveChoiceKeepsTheOlderCurve() {
        val old = changedJson {
            it.addProperty("schemaVersion", 6); it.getAsJsonObject("audio").apply { remove("dspEqCurve"); remove("dspCrossfeedModel") }
            it.getAsJsonObject("playback").getAsJsonObject("outputRatePolicy").apply { remove("dither"); remove("resampler"); addProperty("tpdfDither", false); addProperty("noiseShaping", false) }
        }
        val read = ProcessingPresetCodec.decode(old)
        assertNull(read.error)
        assertEquals(EqCurve.COMPATIBLE, read.presets.single().audio.dspEqCurve)
        assertEquals(CrossfeedModel.CLASSIC, read.presets.single().audio.dspCrossfeedModel)
    }

    @Test fun aPresetInUseBeforeTheChoicesStillEqualsThePreferences() {
        fun json(preset: ProcessingPreset, version: Int) = JsonParser.parseString(ProcessingPresetCodec.encode(listOf(preset))).asJsonArray.also { array ->
            val o = array[0].asJsonObject
            fun older(audio: com.google.gson.JsonObject) { audio.remove("dspEqCurve"); audio.remove("dspCrossfeedModel") }
            o.addProperty("schemaVersion", version); older(o.getAsJsonObject("audio"))
            o.getAsJsonObject("rack").apply { addProperty("schemaVersion", 4); getAsJsonArray("nodes").forEach { older(it.asJsonObject.getAsJsonObject("audio")) } }
            val playback = o.getAsJsonObject("playback")
            playback.getAsJsonObject("outputRatePolicy").apply { remove("dither"); remove("resampler"); addProperty("tpdfDither", false); addProperty("noiseShaping", false) }
            if (version == 1) {
                o.remove("rack"); o.remove("rackImpulseAssets")
                for (field in listOf("outputRatePolicy", "usbOutputMode", "usbFallbackPolicy")) playback.remove(field)
            }
        }.toString()
        fun read(json: String) = ProcessingPresetCodec.decode(json).let { assertNull(it.error); it.presets.single() }
        for (crossfeed in listOf(0f, .3f)) for (graphic in listOf(emptyList(), listOf(0f, 0f), listOf(0f, 2f)))
            for (bands in listOf(emptyList(), listOf(ParamBand(80f, -3f, .7f)))) {
                val audio = fixture().audio.copy(dspCrossfeed = crossfeed, dspGraphicBands = graphic, dspParametric = bands)
                val preset = fixture().copy(audio = audio, rack = ProcessingRack.legacy(audio, true))
                val stored = androidx.datastore.preferences.core.mutablePreferencesOf()
                writeProcessingAudio(stored, audio)
                stored.remove(SettingsKeys.DSP_EQ_CURVE); stored.remove(SettingsKeys.DSP_CROSSFEED_MODEL)
                val old = read(json(preset, 6))
                assertEquals(readAudioPrefs(stored), old.audio)
                assertEquals(old.audio, read(json(preset, 1)).audio)
                assertEquals(old.rack, read(json(preset, 1)).rack)
                // only what has no effect starts with the newer choices
                assertEquals(if (graphic.any { it != 0f } || bands.isNotEmpty()) EqCurve.COMPATIBLE else EqCurve.MATCHED, old.audio.dspEqCurve)
                assertEquals(if (crossfeed > 0) CrossfeedModel.CLASSIC else CrossfeedModel.NATURAL, old.audio.dspCrossfeedModel)
            }
    }

    @Test fun futureVersionsAndFractionalVersionsAreRejected() {
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.addProperty("schemaVersion", ProcessingPresetCodec.SCHEMA_VERSION + 1) }).error)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.addProperty("schemaVersion", 1.5) }).error)
    }

    @Test fun malformedListsAndBandObjectsFailAsAWhole() {
        listOf("{broken", "null", "{}", "[null]", "[{}]").forEach { assertNotNull(ProcessingPresetCodec.decode(it).error) }
        assertNotNull(ProcessingPresetCodec.decode(changedJson {
            it.getAsJsonObject("audio").getAsJsonArray("dspParametric")[0].asJsonObject.remove("q")
        }).error)
    }

    @Test fun invalidNumbersAndWrongJsonTypesAreRejected() {
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("audio").addProperty("dspBalance", "NaN") }).error)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("audio").addProperty("eqEnabled", "false") }).error)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("audio").addProperty("dspWidth", 20) }).error)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("playback").addProperty("defaultSpeed", -1) }).error)
    }

    @Test fun duplicateIdsAndUnsupportedStorageAreNotSilentlyDiscarded() {
        val p = fixture()
        assertTrue(runCatching { ProcessingPresetCodec.encode(listOf(p, p.copy(name = "Another"))) }.isFailure)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.addProperty("id", "broken") }).error)
        assertNotNull(ProcessingPresetCodec.decode(changedJson { it.addProperty("irSha256", "bad") }).error)
    }

    @Test fun namesAreTrimmedAndBounded() {
        assertEquals("My preset", ProcessingPresetCodec.name("  My preset  "))
        listOf("", "   ", "x".repeat(81), "Bad\nname").forEach {
            assertTrue(runCatching { ProcessingPresetCodec.name(it) }.isFailure)
        }
    }

    @Test fun playbackProjectionExcludesAccountLibraryAndNetworkChoices() {
        val a = PlaybackPrefs(streamWifi = 128, streamCellular = 64, downloadBitrate = 320, scrobble = false, autoplayRadio = true)
        assertEquals(ProcessingPlaybackPrefs.from(PlaybackPrefs()), ProcessingPlaybackPrefs.from(a))
        assertNotEquals(ProcessingPlaybackPrefs.from(a), ProcessingPlaybackPrefs.from(a.copy(monoAudio = true)))
    }

    @Test fun noLibraryAndDefaultLibraryRoundTripWithoutChangingDefaults() {
        assertEquals(ProcessingPresetLibrary(), ProcessingPresetCodec.decode(null))
        val p = fixture().copy(audio = AudioPrefs(), playback = ProcessingPlaybackPrefs(), activeEqProfile = "", irSha256 = "")
        assertEquals(listOf(p), ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(listOf(p))).presets)
    }

    @Test fun versionsOneTwoAndThreeMigrateOutputPolicyAndAssetList() {
        for (version in 1..3) {
            val json = changedJson {
                it.addProperty("schemaVersion", version)
                it.remove("rackImpulseAssets")
                it.getAsJsonObject("playback").remove("outputRatePolicy")
                it.getAsJsonObject("playback").remove("usbOutputMode")
                it.getAsJsonObject("playback").remove("usbFallbackPolicy")
                if (version == 1) it.remove("rack")
            }
            val decoded = ProcessingPresetCodec.decode(json)
            assertNull(decoded.error)
            assertEquals(OutputRatePolicyCodec.LEGACY, decoded.presets.single().playback.outputRatePolicy)
            assertTrue(decoded.presets.single().rackImpulseAssets.isEmpty())
        }
    }

    @Test fun outputPolicyIsStrictAndCapturedInPreset() {
        val policy = com.aurora.music.playback.engine.OutputRatePolicy(com.aurora.music.playback.engine.OutputRateMode.FIXED, 96_000,
            dither = com.aurora.music.playback.engine.DitherChoice.TPDF)
        val preset = fixture().copy(playback = fixture().playback.copy(outputRatePolicy = policy))
        assertEquals(policy, ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(listOf(preset))).presets.single().playback.outputRatePolicy)
        assertNotNull(ProcessingPresetCodec.decode(changedJson {
            it.getAsJsonObject("playback").getAsJsonObject("outputRatePolicy").addProperty("mode", "unknown")
        }).error)
    }

    @Test fun presetsFromBeforeKeepTheirDitherAndFilter() {
        for ((version, shaping, choice) in listOf(Triple(5, null, "TPDF"), Triple(6, false, "TPDF"), Triple(6, true, "NOISE_SHAPED"))) {
            val legacy = changedJson {
                it.addProperty("schemaVersion", version)
                it.getAsJsonObject("playback").getAsJsonObject("outputRatePolicy").apply {
                    remove("dither"); remove("resampler")
                    addProperty("tpdfDither", true)
                    if (shaping != null) addProperty("noiseShaping", shaping)
                }
            }
            val migrated = ProcessingPresetCodec.decode(legacy)
            assertNull(migrated.error)
            assertEquals(OutputRatePolicyCodec.LEGACY.copy(dither = enumValueOf(choice)), migrated.presets.single().playback.outputRatePolicy)
            assertEquals(ProcessingPresetCodec.SCHEMA_VERSION, migrated.presets.single().schemaVersion)
            assertNotNull(ProcessingPresetCodec.decode(legacy.replace("\"schemaVersion\":$version", "\"schemaVersion\":7")).error)
        }
        val policy = com.aurora.music.playback.engine.OutputRatePolicy(dither = com.aurora.music.playback.engine.DitherChoice.NOISE_SHAPED,
            resampler = com.aurora.music.playback.engine.ResamplerQuality.MINIMUM_PHASE)
        val preset = fixture().copy(playback = fixture().playback.copy(outputRatePolicy = policy))
        assertEquals(preset, ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(listOf(preset))).presets.single())
        for (field in listOf("dither", "resampler")) assertNotNull(ProcessingPresetCodec.decode(changedJson {
            it.getAsJsonObject("playback").getAsJsonObject("outputRatePolicy").remove(field)
        }).error)
    }

    @Test fun versionFourPresetsMigrateUsbPolicyWithoutChangingSound() {
        val original = fixture()
        val json = JsonParser.parseString(ProcessingPresetCodec.encode(listOf(original))).asJsonArray
        json[0].asJsonObject.apply {
            addProperty("schemaVersion", 4)
            getAsJsonObject("playback").remove("usbOutputMode")
            getAsJsonObject("playback").remove("usbFallbackPolicy")
            getAsJsonObject("playback").getAsJsonObject("outputRatePolicy").apply { remove("dither"); remove("resampler"); addProperty("tpdfDither", false) }
        }
        val decoded = ProcessingPresetCodec.decode(json.toString())
        assertNull(decoded.error)
        assertEquals(original.copy(playback = original.playback.copy(outputRatePolicy = OutputRatePolicyCodec.LEGACY)), decoded.presets.single())
        assertEquals(decoded, ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(decoded.presets)))
    }

    @Test fun usbPresetModesRoundTripAndMalformedModesFailBeforeGson() {
        val preset = fixture().copy(playback = fixture().playback.copy(
            usbOutputMode = UsbOutputMode.PROCESSED, usbFallbackPolicy = UsbFallbackPolicy.ANDROID))
        assertEquals(preset, ProcessingPresetCodec.decode(ProcessingPresetCodec.encode(listOf(preset))).presets.single())
        for (field in listOf("usbOutputMode", "usbFallbackPolicy")) {
            assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("playback").remove(field) }).error)
            assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("playback").add(field, null) }).error)
            assertNotNull(ProcessingPresetCodec.decode(changedJson { it.getAsJsonObject("playback").addProperty(field, "unknown") }).error)
        }
    }
}
