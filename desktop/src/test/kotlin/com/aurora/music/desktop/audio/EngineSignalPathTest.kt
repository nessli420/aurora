package com.aurora.music.desktop.audio

import com.aurora.music.data.LoudnessState
import com.aurora.music.data.Preservation
import com.aurora.music.data.ProcessingRack
import com.aurora.music.data.ProcessingRackNode
import com.aurora.music.data.RackMultiband
import com.aurora.music.data.RackNodeKind
import com.aurora.music.data.SignalPath
import com.aurora.music.data.loudnessState
import com.aurora.music.desktop.audio.decode.SampleKind
import com.aurora.music.desktop.audio.decode.SourceSampleFormat
import com.aurora.music.desktop.audio.decode.StreamInfo
import com.aurora.music.desktop.natives.OutputEncoding
import com.aurora.music.model.Song
import com.aurora.music.playback.ConvolutionPreparationState
import com.aurora.music.playback.PrecisionBlockProcessor
import com.aurora.music.playback.chain.ChainFormat
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.chain.DspChainReport
import com.aurora.music.playback.engine.ResamplerQuality
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class EngineSignalPathTest {
    private val entry = QueueEntry(1, Song("a", "A", "Artist", "Album", "", 180))
    private val flac = StreamInfo("flac", "flac", 44_100, 2, SourceSampleFormat(SampleKind.INTEGER, 24), 2_100_000, 180_000, true)

    private fun state(output: OutputInfo, processing: ProcessingFacts = ProcessingFacts(), info: StreamInfo = flac) =
        EngineState(entries = listOf(entry), index = 0, playWhenReady = true, phase = EnginePhase.READY, source = info,
            decoderName = "flac", output = output, processing = processing)

    @Test fun exclusiveUntouchedPlaybackIsPreserved() {
        val output = OutputInfo("dac", "DAC", true, 44_100, OutputEncoding.S24_IN_32, false)
        val path = state(output, ProcessingFacts(bitPerfect = true)).signalPath(null, null, null, emptyList())
        assertEquals(Preservation.PRESERVED, path.preservation)
        assertTrue(path.bitPerfect)
        assertEquals("${outputApi(true)} exclusive", path.output)
        assertEquals(24, path.outputStage.format?.bitDepth)
        assertEquals("a", path.songId)
        assertEquals(listOf("Driver and DAC behavior beyond the exclusive ${outputApi(true)} stream are not verified"), path.reasons)
    }

    @Test fun sharedResampledPlaybackIsModifiedWithReasons() {
        val output = OutputInfo(null, "Speakers", false, 48_000, OutputEncoding.F32, true)
        val path = state(output, ProcessingFacts(resampling = true, gainApplied = true)).signalPath(null, null, null, emptyList())
        assertEquals(Preservation.MODIFIED, path.preservation)
        assertFalse(path.bitPerfect)
        assertEquals("Resampled from 44100 Hz to 48000 Hz", path.note)
        assertTrue("Volume or crossfade gain is applied" in path.reasons)
        assertEquals("System default output", path.device.detail)
    }

    @Test fun lossySourcesIntoIntegerOutputsReportQuantization() {
        val output = OutputInfo("dac", "DAC", true, 48_000, OutputEncoding.S16, false)
        val mp3 = flac.copy(codec = "mp3", container = "mp3", sampleRate = 48_000, sampleFormat = SourceSampleFormat(SampleKind.LOSSY, 0))
        val path = state(output, ProcessingFacts(ditherLabel = "TPDF dither"), mp3).signalPath(null, null, null, emptyList())
        assertEquals("Samples are quantized to 16-bit integers with TPDF dither", path.note)
        assertNull(path.source.format?.bitDepth)
    }

    @Test fun roundingWithoutDitherIsNamed() {
        val output = OutputInfo("dac", "DAC", true, 44_100, OutputEncoding.S24, false)
        val cd = flac.copy(sampleFormat = SourceSampleFormat(SampleKind.INTEGER, 16))
        fun reasons(quantized: Boolean) = state(output, ProcessingFacts(dspActive = true, quantized = quantized), cd)
            .signalPath(null, null, null, emptyList()).reasons
        assertTrue("Samples are quantized to 24-bit integers" in reasons(true))
        assertTrue(reasons(false).none { "quantized" in it })
    }

    @Test fun aSurroundMixIsExplained() {
        val output = OutputInfo("dac", "DAC", true, 48_000, OutputEncoding.S24, false)
        val path = state(output, info = flac.copy(channels = 6)).signalPath(null, null, null, emptyList())
        assertEquals("6 channels folded into stereo by ITU-R BS.775, -3.0 dB, bass channel (LFE) left out, a limiter holds peaks above full scale", path.note)
        fun note(channels: Int, speakers: Long) = state(output, info = flac.copy(channels = channels, speakers = speakers)).signalPath(null, null, null, emptyList()).note
        assertEquals("4 channels folded into stereo by ITU-R BS.775, -1.8 dB, a limiter holds peaks above full scale", note(4, 0))
        assertEquals("16 channels folded into stereo by FFmpeg's own levels", note(16, -1))
        assertEquals(Preservation.MODIFIED, path.preservation)
    }

    @Test fun aChangedSpeedSaysWhatHappensToThePitch() {
        val output = OutputInfo(null, "Speakers", false, 44_100, OutputEncoding.F32, true)
        fun note(keep: Boolean) = state(output).copy(speed = 1.5f, keepPitch = keep).signalPath(null, null, null, emptyList()).note
        assertEquals("Playback speed 1.5x keeps the pitch, short pieces of sound are repeated or left out", note(true))
        assertEquals("Playback speed 1.5x changes tempo and pitch", note(false))
    }

    @Test fun aPitchIsNamedWithWhatItTakes() {
        val output = OutputInfo(null, "Speakers", false, 44_100, OutputEncoding.F32, true)
        fun reasons(speed: Float, pitch: Int, keep: Boolean = true) = state(output).copy(speed = speed, pitch = pitch, keepPitch = keep).signalPath(null, null, null, emptyList()).reasons
        assertEquals("Pitch +2 semitones at the same speed, short pieces of sound are repeated or left out, then resampled", reasons(1f, 2).first())
        assertEquals("Pitch -1 semitone at the same speed, short pieces of sound are repeated or left out, then resampled", reasons(1f, -1).first())
        assertEquals("Playback speed 0.75x and pitch -3 semitones, short pieces of sound are repeated or left out, then resampled", reasons(0.75f, -3).first())
        assertTrue(reasons(1f, 2, keep = false).none { "itch" in it })
        assertEquals("Playback speed 1.25x changes tempo and pitch", reasons(1.25f, 2, keep = false).first())
    }

    @Test fun theStageOwnsUpToItsResampling() {
        val wide = flac.copy(sampleRate = 48_000)
        val output = OutputInfo(null, "Speakers", false, 48_000, OutputEncoding.F32, true)
        fun path(stage: StageFacts?, info: StreamInfo = wide, resampling: Boolean = false, speed: Float = 1.5f) =
            state(output, ProcessingFacts(resampling = resampling, stage = stage), info).copy(speed = speed).signalPath(null, null, null, emptyList())
        val turntable = path(StageFacts(48_000, ResamplerQuality.HIGH, 120))
        assertEquals("At 48000 Hz for speed and pitch · Bandlimited SRC, high-quality linear-phase filter", turntable.resampling.detail)
        assertTrue(turntable.reasons.none { "Resampled from" in it })
        assertEquals("Following source rate", path(StageFacts(48_000, null, 0)).resampling.detail)
        val speech = path(StageFacts(44_100, ResamplerQuality.HIGH, 120), flac.copy(sampleRate = 22_050), resampling = true)
        assertEquals("22050 → 44100 Hz for speed and pitch · Bandlimited SRC, high-quality linear-phase filter. 44100 → 48000 Hz · Bandlimited SRC", speech.resampling.detail)
        assertTrue("Resampled from 44100 Hz to 48000 Hz" in speech.reasons)
        assertEquals("24000 Hz samples play at 48000 Hz for the speed", path(StageFacts(48_000, null, 0), flac.copy(sampleRate = 24_000), speed = 2f).resampling.detail)
    }

    @Test fun anOutputThreadWithoutPriorityIsNamed() {
        fun evidence(refused: Boolean) = state(OutputInfo("dac", "DAC", true, 44_100, OutputEncoding.S24, false, realtimeRefused = refused))
            .signalPath(null, null, null, emptyList()).outputStage.toString()
        assertTrue("refused the output thread" in evidence(true))
        assertFalse("refused" in evidence(false))
    }

    @Test fun dsdShowsWhatItIsAndWhatItBecomes() {
        val dsd256 = flac.copy(container = "dsf", codec = "dsd_lsbf_planar", sampleRate = 352_800, sampleFormat = SourceSampleFormat(SampleKind.LOSSY, 0), decimatedFrom = 1_411_200)
        val output = OutputInfo("dac", "DAC", true, 352_800, OutputEncoding.S24_IN_32, false)
        val path = state(output, info = dsd256).signalPath(null, null, null, emptyList())
        assertEquals(Preservation.MODIFIED, path.preservation)
        assertEquals(listOf("DSD converted to PCM at 1411200 Hz", "Decimated from 1411200 Hz to 352800 Hz in the decoder"), path.reasons.take(2))
        assertEquals(11_289_600, path.source.format?.rateHz)
        assertEquals(1, path.source.format?.bitDepth)
        assertEquals(352_800, path.decoder.format?.rateHz)
        assertEquals("1411200 → 352800 Hz · Decimated in the decoder", path.resampling.detail)
        assertEquals(1_411_200, path.sampleRateHz)
        val dsd64 = state(output, info = dsd256.copy(decimatedFrom = 0)).signalPath(null, null, null, emptyList())
        assertEquals("DSD converted to PCM at 352800 Hz", dsd64.note)
        assertTrue(dsd64.reasons.none { "Decimated" in it })
        assertEquals("Following source rate", dsd64.resampling.detail)
    }

    @Test fun ownDecimatorAndDopSayWhatIsSent() {
        val dsd = flac.copy(container = "dff", codec = "dsd_msbf", sampleRate = 176_400, sampleFormat = SourceSampleFormat(SampleKind.INTEGER, 1), dsdRate = 5_644_800)
        val pcm = state(OutputInfo("dac", "DAC", true, 176_400, OutputEncoding.S24_IN_32, false), info = dsd).signalPath(null, null, null, emptyList())
        assertEquals("DSD converted to 176400 Hz float PCM with a low-pass decimator", pcm.note)
        assertEquals(Preservation.MODIFIED, pcm.preservation)
        assertEquals(5_644_800, pcm.source.format?.rateHz)
        assertEquals("DSD128 → 176400 Hz · Decimated in the decoder", pcm.resampling.detail)
        assertFalse("FFmpeg" in pcm.decoder.toString())

        val output = OutputInfo("dac", "DAC", true, 352_800, OutputEncoding.S32, false, dop = true)
        val dop = state(output, ProcessingFacts(bitPerfect = true), dsd.copy(sampleRate = 352_800, dop = true)).signalPath(null, null, null, emptyList())
        assertTrue(dop.bitPerfect && dop.preservation == Preservation.PRESERVED)
        assertEquals("DoP · ${outputApi(true)} exclusive", dop.output)
        assertTrue(dop.reasons.any { "DSD bits go out as they are (DoP)" in it && "equalizer" in it })
        assertEquals("Bypassed", dop.processing.detail)
        assertEquals("No PCM conversion", dop.decoder.evidence)
        assertEquals("DoP carrier", dop.outputStage.format?.encoding)
        assertEquals(352_800, dop.outputStage.format?.rateHz)
        assertEquals(5_644_800, dop.sampleRateHz)
        assertNull(dop.measurements?.before)
        assertEquals("the bits are no samples to measure", LoudnessState.UNAVAILABLE, dop.loudnessState)
    }

    @Test fun dropoutsReachThePathAndItsReport() {
        val output = OutputInfo(null, "Speakers", false, 44_100, OutputEncoding.F32, true)
        val path = state(output).copy(dropouts = 3).signalPath(null, null, null, emptyList())
        assertEquals(3L, path.dropouts)
        assertTrue("Output dropouts since the app started: 3" in path.toDiagnosticReport())
        assertNull(state(output).signalPath(null, null, null, emptyList()).dropouts)
    }

    @Test fun aMeasuredRoomThatCouldNotBePreparedIsNamed() {
        val report = DspChainReport(processingChangesSamples = true, processingActive = true, rackActive = false, description = "Concert",
            preparation = ConvolutionPreparationState.IDLE, preparationFailure = null, convolutionUnavailableReason = null, latencyFrames = 0,
            tailFrames = 0, resampling = false, resamplerLookaheadFrames = 0, ditherLabel = null, bitExact = false)
        val output = OutputInfo(null, "Speakers", false, 44_100, OutputEncoding.F32, true)
        fun reasons(failure: String?) = state(output).signalPath(report.copy(measuredRoomFailure = failure), null, null, emptyList()).reasons
        assertTrue(reasons(null).none { "measured room" in it })
        assertTrue("The measured room could not be prepared, the modelled one plays instead. Not enough memory" in reasons("Not enough memory"))
    }

    @Test fun aStageThatCannotRunIsNamedEvenWhenNothingElseChangesTheSamples() {
        fun path(node: ProcessingRackNode): SignalPath {
            val engine = PrecisionBlockProcessor()
            val chain = DspChain(engine)
            engine.updateRack(ProcessingRack(enabled = true, nodes = listOf(node)))
            chain.configure(ChainFormat(22_050, 22_050))
            repeat(500) { if (engine.preparationState == ConvolutionPreparationState.PREPARING) Thread.sleep(10) }
            chain.queueInput(DoubleArray(1024), 0, 512)
            val report = chain.report()
            assertFalse(report.processingChangesSamples)
            return state(OutputInfo(null, "Speakers", false, 22_050, OutputEncoding.F32, true), ProcessingFacts(dspDescription = report.description))
                .signalPath(report, null, null, emptyList())
        }
        fun node(kind: RackNodeKind) = ProcessingRackNode(UUID.randomUUID().toString(), "Stage", kind)
        val tooHigh = path(node(RackNodeKind.MULTIBAND).copy(multiband = RackMultiband(highHz = 12_000.0)))
        assertEquals("MULTIBAND (unavailable: above half the sample rate)", tooHigh.processing.detail)
        val missing = path(node(RackNodeKind.CONVOLUTION).copy(impulseId = UUID.randomUUID().toString()))
        assertEquals("CONVOLUTION (unavailable: no impulse response)", missing.processing.detail)
        assertEquals("An impulse response is unavailable; its stage is bypassed", missing.note)
        assertEquals("No active Aurora sample-processing node", path(node(RackNodeKind.GAIN).copy(bypass = true)).processing.detail)
    }

    @Test fun idleEngineHasNoActivePath() {
        assertFalse(EngineState().signalPath(null, null, null, emptyList()).active)
        assertTrue(EngineState(entries = listOf(entry), index = 0).signalPath(null, null, null, emptyList()).active)
    }
}
