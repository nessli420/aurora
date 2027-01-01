package com.aurora.music.data

import com.aurora.music.playback.proof.ProofDifference
import com.aurora.music.playback.proof.ProofPoint
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofState
import org.junit.Assert.*
import org.junit.Test

/** Evidence boundary regressions. These make no claim to test a physical DAC or Android's mixer. */
class SignalPathTest {
    private val pcm24 = SignalFormat(96000, 24, 2, "integer PCM")
    private val float32 = SignalFormat(96000, 32, 2, "float PCM")
    private val local = SignalPathFacts(
        kind = PlaybackPathKind.ANDROID, sourceCopy = "Local playable copy", codec = "FLAC",
        sourceFormat = pcm24, sourceBitrate = 1_200_000, decodedFormat = pcm24,
        decoderName = "Native libFLAC", androidTrackFormat = float32,
    )

    @Test fun integerSamplesAFloatDecoderCarriedAreNotCalledReduced() {
        val exact = local.copy(decodedFormat = float32, androidTrackFormat = pcm24, carriedBits = 24,
            mixerGrant = true, mixerGrantMatchesFormat = true)
        val path = buildSignalPath(exact)
        assertEquals("android's part stays unobserved", Preservation.UNKNOWN, path.preservation)
        assertFalse(path.reasons.any { it.contains("sample precision") })
        for (reduced in listOf(exact.copy(carriedBits = null), exact.copy(androidTrackFormat = pcm24.copy(bitDepth = 16))))
            assertTrue(buildSignalPath(reduced).reasons.any { it.contains("sample precision") })
    }

    @Test fun aMixNamesNo16BitStageBetweenItsProcessors() {
        val evidence = buildSignalPath(local.copy(kind = PlaybackPathKind.MIX)).processing.evidence
        assertTrue(evidence, evidence.contains("float32 between them"))
        assertFalse(evidence, evidence.contains("PCM16"))
    }

    @Test fun configuredButBypassedDspDoesNotClaimToModifyAudio() {
        val path = buildSignalPath(local.copy(processorPath = "Float path; app processors bypassed",
            bypassedNodes = listOf("Custom DSP", "Convolution", "Mono downmix")))
        assertEquals(Preservation.UNKNOWN, path.preservation)
        assertTrue(path.processing.detail.contains("Bypassed / unapplied: Custom DSP"))
        assertFalse(path.bitPerfect)
    }

    @Test fun customDspOwnsMonoEvenWhenTheSeparateMonoProcessorIsDisabled() {
        assertEquals(MonoProcessingLocation.CUSTOM_DSP, monoProcessingLocation(true, true, false))
        assertEquals(MonoProcessingLocation.PROCESSOR, monoProcessingLocation(true, false, true))
        assertEquals(MonoProcessingLocation.BYPASSED, monoProcessingLocation(true, false, false))
        assertEquals(MonoProcessingLocation.OFF, monoProcessingLocation(false, true, false))
    }

    @Test fun appliedSampleChangesInvalidateAnyOutputGrant() {
        listOf("Custom DSP", "ReplayGain attenuation", "Player volume", "Sleep fade", "Alarm fade",
            "Crossfade", "Speed adjustment", "Native varispeed").forEach { modification ->
            val path = buildSignalPath(local.copy(modifications = listOf(modification),
                mixerGrant = true, mixerGrantMatchesFormat = true))
            assertEquals(modification, Preservation.MODIFIED, path.preservation)
            assertFalse(modification, path.bitPerfect)
            assertTrue(path.reasons.contains(modification))
        }
    }

    @Test fun nativeTransportDoesNotDependOnAndroidMixerGrant() {
        val facts = local.copy(kind = PlaybackPathKind.NATIVE_USB, androidTrackFormat = null,
            nativeTransportFormat = pcm24, nativeClockAccepted = true)
        val absent = buildSignalPath(facts)
        val granted = buildSignalPath(facts.copy(mixerGrant = true, mixerGrantMatchesFormat = true))
        assertEquals(absent, granted)
        assertEquals(pcm24, absent.outputStage.format)
        assertFalse(absent.outputStage.detail.contains("AudioTrack"))
        assertEquals(Preservation.PRESERVED, absent.preservation)
    }

    @Test fun directUsbPreservesOnlySamplesThatArriveUntouched() {
        val direct = local.copy(kind = PlaybackPathKind.NATIVE_USB, androidTrackFormat = null,
            nativeTransportFormat = pcm24, nativeClockAccepted = true)
        for (exact in listOf(direct, direct.copy(kind = PlaybackPathKind.DECODED_USB, codec = "ALAC"),
            direct.copy(nativeTransportFormat = pcm24.copy(bitDepth = 32)))) {
            val path = buildSignalPath(exact)
            assertEquals(Preservation.PRESERVED, path.preservation)
            assertTrue(path.bitPerfect)
            assertTrue(path.note.contains("what the DAC does with them is not verified"))
        }
        for (unsure in listOf(direct.copy(nativeClockAccepted = false), direct.copy(nativeTailSubmitted = true),
            direct.copy(nativePacketErrors = 1), direct.copy(unknowns = listOf("Something")), direct.copy(sourceFormat = null),
            direct.copy(sourceFormat = pcm24.copy(bitDepth = null)), direct.copy(nativeTransportFormat = null),
            direct.copy(codec = "MPEG", kind = PlaybackPathKind.DECODED_USB), direct.copy(kind = PlaybackPathKind.PROCESSED_USB),
            direct.copy(decodedFormat = pcm24.copy(bitDepth = 16)))) {
            val path = buildSignalPath(unsure)
            assertEquals(unsure.toString(), Preservation.UNKNOWN, path.preservation)
            assertFalse(path.bitPerfect)
        }
        assertTrue(buildSignalPath(direct.copy(nativePacketErrors = 3)).reasons.any { it.startsWith("3 USB packets failed") })
        for (changed in listOf(direct.copy(modifications = listOf("Native varispeed")),
            direct.copy(nativeTransportFormat = pcm24.copy(channels = 1)), direct.copy(nativeTransportFormat = pcm24.copy(bitDepth = 16)))) {
            assertEquals(Preservation.MODIFIED, buildSignalPath(changed).preservation)
        }
    }

    @Test fun processedUsbReportsValidBitsSeparatelyFromContainerAndClock() {
        val path = buildSignalPath(local.copy(kind = PlaybackPathKind.PROCESSED_USB,
            decodedFormat = pcm24, nativeTransportFormat = pcm24, nativeContainerBits = 32,
            nativeClockRate = 96000, nativeClockAccepted = true, modifications = listOf("Software volume")))
            .copy(usbDiagnostics = UsbDiagnostics(96000, 512, 2, 1))
        assertEquals("Processed USB transport", path.output)
        assertEquals(24, path.outputStage.format?.bitDepth)
        assertTrue(path.outputStage.detail.contains("32-bit USB container"))
        assertTrue(path.outputStage.detail.contains("96000 Hz clock readback"))
        assertEquals(Preservation.MODIFIED, path.preservation)
        assertFalse(path.bitPerfect)
        assertTrue(path.toDiagnosticReport().contains("USB packet errors/timeouts: 2 / 1"))
        assertFalse(path.reasons.any { it.contains("Android mixer") })
    }

    @Test fun dsdConversionCannotClaimPreservedSamplesOnVerifiedUsbClock() {
        val path = buildSignalPath(local.copy(kind = PlaybackPathKind.DECODED_USB,
            sourceFormat = SignalFormat(2822400, 1, 2, "DSD"), decodedFormat = pcm24,
            nativeTransportFormat = pcm24, nativeClockAccepted = true,
            modifications = listOf("DSD converted to PCM")))
        assertEquals(Preservation.MODIFIED, path.preservation)
        assertEquals(2822400, path.source.format?.rateHz)
        assertEquals(96000, path.decoder.format?.rateHz)
        assertFalse(path.bitPerfect)
    }

    @Test fun decodedUsbAndNativeTailRemainQualified() {
        val path = buildSignalPath(local.copy(kind = PlaybackPathKind.DECODED_USB,
            nativeTransportFormat = pcm24, nativeClockAccepted = false, nativeTailSubmitted = true))
        assertEquals(Preservation.UNKNOWN, path.preservation)
        assertTrue(path.reasons.any { it.contains("completion is not reported") })
        assertTrue(path.reasons.any { it.contains("not confirmed") })
    }

    @Test fun staleLocalFieldsCannotSurviveCastMixOrIdle() {
        val dirty = local.copy(activeNodes = listOf("Custom DSP"), modifications = listOf("ReplayGain"),
            nativeTransportFormat = pcm24, mixerGrant = true, nativeClockAccepted = true,
            requestedDevice = "USB audio device")
        listOf(PlaybackPathKind.CAST, PlaybackPathKind.MIX, PlaybackPathKind.IDLE).forEach { kind ->
            val path = buildSignalPath(dirty.copy(kind = kind))
            assertEquals(kind.name, 0, path.sampleRateHz)
            assertEquals(kind.name, "", path.codec)
            assertNull(kind.name, path.source.format)
            assertNull(kind.name, path.outputStage.format)
            assertFalse(kind.name, path.toDiagnosticReport().contains("1200000"))
            assertFalse(kind.name, path.toDiagnosticReport().contains("ReplayGain"))
            assertFalse(path.bitPerfect)
        }
        assertEquals(Preservation.MODIFIED, buildSignalPath(dirty.copy(kind = PlaybackPathKind.MIX)).preservation)
        assertEquals(Preservation.UNKNOWN, buildSignalPath(dirty.copy(kind = PlaybackPathKind.CAST)).preservation)
        assertFalse(buildSignalPath(dirty.copy(kind = PlaybackPathKind.IDLE)).active)
    }

    @Test fun missingOutputMeasurementsAreNotCopiedFromDecoder() {
        val path = buildSignalPath(local.copy(androidTrackFormat = null, sourceBitrate = null))
        assertNull(path.outputStage.format)
        assertEquals(96000, path.sampleRateHz)
        assertFalse(path.source.detail.contains("bit/s"))
        assertTrue(path.outputStage.detail.contains("hardware format unknown"))
        assertEquals(Preservation.UNKNOWN, path.preservation)
    }

    @Test fun outputRateDepthAndChannelChangesAreReported() {
        listOf(pcm24.copy(rateHz = 48000), pcm24.copy(bitDepth = 16), pcm24.copy(channels = 1)).forEach { converted ->
            val path = buildSignalPath(local.copy(androidTrackFormat = converted))
            assertEquals(converted.describe(), Preservation.MODIFIED, path.preservation)
            assertFalse(path.bitPerfect)
        }
    }

    @Test fun grantWithWrongFormatCannotClaimPreservation() {
        val path = buildSignalPath(local.copy(mixerGrant = true, mixerGrantMatchesFormat = false))
        assertEquals(Preservation.UNKNOWN, path.preservation)
        assertTrue(path.reasons.any { it.contains("does not match") })
        assertFalse(path.bitPerfect)
    }

    @Test fun aReportNamesTheCorrectionButNotTheHeadphones() {
        val text = "Headphone correction: Anna's HD 600 (-6.0 dB)"
        val path = buildSignalPath(local.copy(processorPath = "Processing: $text")).copy(correction = text)
        assertTrue(path.processing.toString().contains("HD 600"))
        val report = path.toDiagnosticReport()
        assertFalse(report, report.contains("HD 600"))
        assertTrue(report, report.contains("Headphone correction"))
    }

    @Test fun diagnosticsNameEvidenceBoundariesAndKeepUnknowns() {
        val path = buildSignalPath(local.copy(androidTrackFormat = null, restartRequired = true))
        val report = path.toDiagnosticReport()
        assertTrue(report.contains("1200000 bit/s"))
        assertTrue(report.contains("service or restart the app"))
        assertTrue(report.contains("not measured"))
        assertTrue(report.contains("not verified"))
        assertFalse(report.contains("http://"))
        assertFalse(report.contains("https://"))
    }

    @Test fun confirmedRouteShowsOnlyCategoryWithoutClaimingHardwareFormat() {
        val category = com.aurora.music.data.routes.OutputDeviceCategory.BLUETOOTH
        val path = buildSignalPath(local.copy(confirmedDevice = category, requestedDevice = "speaker",
            mixerGrant = true, mixerGrantMatchesFormat = true))
        assertTrue(path.device.detail.startsWith("Bluetooth output"))
        assertTrue(path.device.evidence.contains("routed-device"))
        assertFalse(path.device.detail.contains("speaker"))
        assertFalse(path.reasons.any { it.contains("actual route") })
        assertEquals(Preservation.UNKNOWN, path.preservation)
        assertFalse(path.bitPerfect)
        assertTrue(buildSignalPath(local).device.detail.contains("unknown"))
        assertTrue(buildSignalPath(local.copy(kind = PlaybackPathKind.MIX, confirmedDevice = category))
            .device.detail.startsWith("Bluetooth output"))
    }

    @Test fun aComparisonTakesTheClaimBackButNeverMakesIt() {
        val preserved = buildSignalPath(local.copy(kind = PlaybackPathKind.NATIVE_USB, androidTrackFormat = null,
            nativeTransportFormat = pcm24, nativeClockAccepted = true))
        val unknown = buildSignalPath(local)
        val modified = buildSignalPath(local.copy(modifications = listOf("Custom DSP")))
        assertEquals(listOf(Preservation.PRESERVED, Preservation.UNKNOWN, Preservation.MODIFIED), listOf(preserved, unknown, modified).map { it.preservation })
        for (state in ProofState.entries) for (path in listOf(preserved, unknown, modified)) {
            val report = ProofReport(state)
            val seen = path.withProof(report)
            assertEquals(report, seen.proof)
            assertEquals("history keeps what the settings say", path.bitPerfect, seen.bitPerfect)
            val lowered = state == ProofState.DIFFERENT && path === preserved
            assertEquals("$state", if (lowered) Preservation.MODIFIED else path.preservation, seen.preservation)
            assertEquals(if (lowered) listOf("The comparison found changed samples") else path.reasons, seen.reasons)
            assertEquals(seen.reasons.first(), seen.note)
        }
        assertEquals(preserved, preserved.withProof(null))
    }

    @Test fun aReportHoldsWhatTheComparisonCounted() {
        val report = SignalPath().withProof(ProofReport(ProofState.DIFFERENT, point = ProofPoint.WASAPI, rate = 96_000, bits = 24, bitsUsed = 16,
            comparedFrames = 1_000, comparedSamples = 2_000, differentSamples = 3, largest = 256, first = ProofDifference(70, 1, 512, 256, 60),
            lostFrames = 4, interruptions = 5, leftOutFrames = 6, unseenFrames = 7)).toDiagnosticReport()
        for (line in listOf("Bit-perfect check: different, wasapi", "Compared frames/samples: 1000 / 2000 at 96000 Hz and 24 bits, 16 of them used",
            "Different samples: 3, largest difference 256 of 2147483648", "First difference: frame 70, channel 1, after 60 compared frames, 512 became 256",
            "Frames lost/left out/not recorded: 4 / 6 / 7", "Interruptions seen: 5")) assertTrue(line, report.lines().contains(line))
        assertTrue(SignalPath().withProof(ProofReport(ProofState.UNAVAILABLE, ProofReason.SHARED)).toDiagnosticReport().contains("Bit-perfect check: unavailable, shared"))
        assertFalse(SignalPath().toDiagnosticReport().contains("Bit-perfect"))
    }
}
