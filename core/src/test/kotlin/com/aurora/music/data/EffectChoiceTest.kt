package com.aurora.music.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class EffectChoiceTest {
    private fun node(kind: RackNodeKind) = ProcessingRackNode(UUID.randomUUID().toString(), kind.name, kind)
    private fun changed(node: ProcessingRackNode, version: Int? = null, change: (JsonObject) -> Unit): Result<ProcessingRackNode> {
        val json = JsonParser.parseString(ProcessingRackCodec.encode(ProcessingRack(nodes = listOf(node)))).asJsonObject
        if (version != null) json.addProperty("schemaVersion", version)
        change(json.getAsJsonArray("nodes")[0].asJsonObject)
        return ProcessingRackCodec.decode(json.toString()).map { it.nodes[0] }
    }

    @Test fun stagesFromBeforeTheChoiceKeepTheirSound() {
        val old = changed(node(RackNodeKind.CROSSFEED).copy(audio = AudioPrefs(dspCrossfeed = .5f, dspCrossfeedModel = CrossfeedModel.NATURAL)), 4) {
            it.getAsJsonObject("audio").apply { remove("dspCrossfeedModel"); remove("dspEqCurve") }
        }.getOrThrow()
        assertEquals(CrossfeedModel.CLASSIC, old.audio.dspCrossfeedModel)
        val loudness = changed(node(RackNodeKind.LOUDNESS).copy(loudness = RackLoudness())) { it.getAsJsonObject("loudness").remove("curve") }.getOrThrow()
        assertEquals(RackLoudnessCurve.SHELVES, loudness.loudness!!.curve)
        val tone = changed(node(RackNodeKind.TONE).copy(tone = RackTone())) { it.getAsJsonObject("tone").remove("oversampling") }.getOrThrow()
        assertEquals(2, tone.tone!!.oversampling)
    }

    @Test fun everyChoiceIsStoredAndUnknownOnesAreRefused() {
        for (model in CrossfeedModel.entries) for (curve in RackLoudnessCurve.entries) for (factor in listOf(2, 4, 8)) {
            val rack = ProcessingRack(nodes = listOf(node(RackNodeKind.CROSSFEED).copy(audio = AudioPrefs(dspCrossfeed = .5f, dspCrossfeedModel = model)),
                node(RackNodeKind.LOUDNESS).copy(loudness = RackLoudness(curve = curve)), node(RackNodeKind.TONE).copy(tone = RackTone(oversampling = factor))))
            assertEquals(rack, ProcessingRackCodec.decode(ProcessingRackCodec.encode(rack)).getOrThrow())
        }
        assertTrue(changed(node(RackNodeKind.CROSSFEED)) { it.getAsJsonObject("audio").addProperty("dspCrossfeedModel", "NONE") }.isFailure)
        assertTrue(changed(node(RackNodeKind.LOUDNESS).copy(loudness = RackLoudness())) { it.getAsJsonObject("loudness").addProperty("curve", "NONE") }.isFailure)
        for (bad in listOf(0, 1, 3, 16, 2.5))
            assertTrue("$bad", changed(node(RackNodeKind.TONE).copy(tone = RackTone())) { it.getAsJsonObject("tone").addProperty("oversampling", bad) }.isFailure)
    }

    @Test fun onlyACrossfeedThatWasOffStartsWithTheFlatOne() {
        assertEquals(CrossfeedModel.NATURAL, readAudioPrefs(mutablePreferencesOf()).dspCrossfeedModel)
        assertEquals(CrossfeedModel.CLASSIC, readAudioPrefs(mutablePreferencesOf(SettingsKeys.DSP_CROSSFEED to .4f)).dspCrossfeedModel)
        val stored = mutablePreferencesOf()
        writeProcessingAudio(stored, AudioPrefs(dspCrossfeed = .4f, dspCrossfeedModel = CrossfeedModel.MEIER))
        assertEquals(CrossfeedModel.MEIER, readAudioPrefs(stored).dspCrossfeedModel)
    }
}
