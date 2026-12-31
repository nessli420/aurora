package com.aurora.music.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class EqChoiceTest {
    private fun eq(phase: RackEqPhase? = null, curve: EqCurve = EqCurve.MATCHED) = ProcessingRackNode(UUID.randomUUID().toString(), "EQ", RackNodeKind.EQ,
        audio = AudioPrefs(dspParametric = listOf(ParamBand(9_000f, 4f, 1f)), dspEqCurve = curve), eqPhase = phase)
    private fun changed(rack: ProcessingRack, version: Int? = null, change: (JsonObject) -> Unit): Result<ProcessingRack> {
        val json = JsonParser.parseString(ProcessingRackCodec.encode(rack)).asJsonObject
        if (version != null) json.addProperty("schemaVersion", version)
        change(json.getAsJsonArray("nodes")[0].asJsonObject)
        return ProcessingRackCodec.decode(json.toString())
    }

    @Test fun aRackFromBeforeTheChoiceKeepsItsSound() {
        val old = changed(ProcessingRack(nodes = listOf(eq())), version = 4) { it.getAsJsonObject("audio").remove("dspEqCurve"); it.remove("eqPhase") }.getOrThrow()
        assertEquals(EqCurve.COMPATIBLE, old.nodes[0].audio.dspEqCurve)
        assertNull(old.nodes[0].eqPhase)
        // one that is new enough has to say which it is
        assertTrue(changed(ProcessingRack(nodes = listOf(eq()))) { it.getAsJsonObject("audio").remove("dspEqCurve") }.isFailure)
        for (curve in EqCurve.entries) for (phase in RackEqPhase.entries) {
            val rack = ProcessingRack(nodes = listOf(eq(phase, curve)))
            assertEquals(rack, ProcessingRackCodec.decode(ProcessingRackCodec.encode(rack)).getOrThrow())
        }
    }

    @Test fun unknownChoicesAndTooManyLongEqualizersAreRefused() {
        val rack = ProcessingRack(nodes = listOf(eq(RackEqPhase.LINEAR)))
        assertTrue(changed(rack) { it.addProperty("eqPhase", "NONE") }.isFailure)
        assertTrue(changed(rack) { it.getAsJsonObject("audio").addProperty("dspEqCurve", "NONE") }.isFailure)
        assertTrue(runCatching { ProcessingRackCodec.validate(ProcessingRack(nodes = List(4) { eq(RackEqPhase.MIXED) })) }.isSuccess)
        assertTrue(runCatching { ProcessingRackCodec.validate(ProcessingRack(nodes = List(5) { eq(RackEqPhase.MIXED) })) }.isFailure)
        assertTrue(runCatching { ProcessingRackCodec.validate(ProcessingRack(nodes = listOf(eq(RackEqPhase.LINEAR).copy(kind = RackNodeKind.GAIN)))) }.isFailure)
    }

    @Test fun onlyAnEqualizerThatWasStillFlatStartsWithTheMatchedCurve() {
        assertEquals(EqCurve.MATCHED, readAudioPrefs(mutablePreferencesOf()).dspEqCurve)
        assertEquals(EqCurve.MATCHED, readAudioPrefs(mutablePreferencesOf(SettingsKeys.DSP_GRAPHIC to "0.0,0.0,0.0")).dspEqCurve)
        assertEquals(EqCurve.COMPATIBLE, readAudioPrefs(mutablePreferencesOf(SettingsKeys.DSP_GRAPHIC to "0.0,3.0,0.0")).dspEqCurve)
        assertEquals(EqCurve.COMPATIBLE, readAudioPrefs(mutablePreferencesOf(SettingsKeys.DSP_PARAMETRIC to
            ParamBandCodec.encodePreference(listOf(ParamBand(100f, 3f, 1f))))).dspEqCurve)
        val stored = mutablePreferencesOf()
        writeProcessingAudio(stored, AudioPrefs(dspGraphicBands = listOf(3f), dspEqCurve = EqCurve.MATCHED))
        assertEquals(EqCurve.MATCHED, readAudioPrefs(stored).dspEqCurve)
    }
}
