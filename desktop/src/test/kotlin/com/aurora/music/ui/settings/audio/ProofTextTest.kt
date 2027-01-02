package com.aurora.music.ui.settings.audio

import com.aurora.music.R
import com.aurora.music.data.Preservation
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.playback.proof.ProofDifference
import com.aurora.music.playback.proof.ProofPoint
import com.aurora.music.playback.proof.ProofReason
import com.aurora.music.playback.proof.ProofReport
import com.aurora.music.playback.proof.ProofState
import com.aurora.music.ui.diagnostics.ProofMood
import com.aurora.music.ui.diagnostics.ProofWords
import com.aurora.music.ui.diagnostics.proofWords
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal object ProofFixtures {
    private const val SECOND = 44_100L
    val same = ProofReport(ProofState.SAME, point = ProofPoint.WASAPI, rate = 44_100, bits = 24, bitsUsed = 16, fileBits = 16,
        comparedFrames = 83 * SECOND, comparedSamples = 166 * SECOND, leftOutFrames = 882)
    val comparing = same.copy(state = ProofState.WAITING, comparedFrames = SECOND / 2, comparedSamples = SECOND, leftOutFrames = 0)
    val quiet = same.copy(state = ProofState.WAITING, bitsUsed = 0, comparedFrames = 5 * SECOND, comparedSamples = 10 * SECOND, leftOutFrames = 0)
    // right after the page was opened, or on a pc that can't keep up
    val unseen = quiet.copy(bits = 0, comparedFrames = 0, comparedSamples = 0, unseenFrames = 2 * SECOND)
    val interrupted = same.copy(state = ProofState.INTERRUPTED, interruptions = 3, unseenFrames = 2 * SECOND)
    val different = same.copy(state = ProofState.DIFFERENT, differentSamples = 1_234_567, largest = 1 shl 20, first = ProofDifference(9_000_000, 1, 256, 0, 12 * SECOND))
    val missingBits = same.copy(bits = 32, bitsUsed = 24, fileBits = 32, allBits = false)
    fun unavailable(reason: ProofReason) = ProofReport(ProofState.UNAVAILABLE, reason)
    val all: Map<String, ProofReport?> = linkedMapOf("waiting" to null, "waiting-for-sound" to quiet, "comparing" to comparing, "unseen" to unseen, "same" to same, "interrupted" to interrupted,
        "different" to different, "missing-bits" to missingBits) + ProofReason.entries.associate { "no-${it.name.lowercase().replace('_', '-')}" to unavailable(it) }
}

class ProofTextTest {
    // on a path that changes nothing, where [changing] is not set
    private fun ProofReport?.words(changing: Boolean = false, playing: Boolean = true): ProofWords = AudioFixtures.activePath.copy(
        preservation = if (changing) Preservation.MODIFIED else Preservation.PRESERVED, bitPerfect = !changing,
        measurements = AudioFixtures.activePath.measurements!!.copy(playing = playing),
    ).withProof(this).proofWords()

    private val again = "The result stays for the whole song. Press “Start over” to check again."

    @Before fun english() = AppStrings.setLocale("en")
    @After fun reset() = AppStrings.setLocale("")

    @Test fun waitsUntilThereIsEnoughSound() {
        assertEquals(appString(R.string.proof_quiet), null.words(playing = false).result)
        assertEquals("0:00 of music compared, sample by sample", null.words().line)
        assertEquals(appString(R.string.proof_quiet), ProofFixtures.quiet.words().result)
        assertEquals(appString(R.string.proof_comparing), ProofFixtures.comparing.words().result)
        // more than a second of near silence is no result either
        assertEquals(appString(R.string.proof_quiet), ProofFixtures.comparing.copy(comparedFrames = 200_000).words().result)
    }

    @Test fun musicThatWasNotComparedYetIsNotMissing() {
        val comparing = appString(R.string.proof_comparing)
        assertEquals(comparing, null.words().result)
        assertEquals(comparing, ProofFixtures.unseen.words().result)
        assertTrue("Not compared in time: 2 s" in ProofFixtures.unseen.words().details)
        for (report in listOf(ProofFixtures.unseen, ProofFixtures.comparing)) assertEquals(appString(R.string.proof_quiet), report.words(playing = false).result)
    }

    @Test fun aSongThatIsNotPlayingIsNothingWrong() {
        val words = ProofFixtures.unavailable(ProofReason.NOTHING_PLAYING).words()
        assertEquals(ProofMood.WAITING, words.mood)
        assertEquals(appString(R.string.proof_quiet), words.result)
        assertEquals(appString(R.string.proof_no_song), words.line)
    }

    @Test fun sameNamesWhatWasComparedAndWhatWasNot() {
        val words = ProofFixtures.same.words()
        assertEquals(ProofMood.SAME, words.mood)
        assertEquals("1:23 of music compared, sample by sample", words.line)
        assertEquals(emptyList<String>(), words.notes)
        assertEquals(listOf("Compared at 24 bits; this music uses 16", "Left out because of fades: 0.02 s"), words.details)
        // a 32-bit file says it without opening anything
        assertEquals(listOf("The decoder can't give all 32 bits of this file, so the lowest ones are not checked."), ProofFixtures.missingBits.words().notes)
        assertEquals(ProofFixtures.missingBits.words().notes, ProofFixtures.missingBits.copy(state = ProofState.INTERRUPTED).words().notes)
    }

    @Test fun sameUnderAVerdictThatSaysChangedIsExplained() {
        for (report in listOf(ProofFixtures.same, ProofFixtures.interrupted)) assertEquals(listOf(appString(R.string.proof_still_same)), report.words(changing = true).notes)
        assertEquals(2, ProofFixtures.missingBits.words(changing = true).notes.size)
    }

    @Test fun interruptedCountsThem() {
        val words = ProofFixtures.interrupted.words()
        assertEquals(ProofMood.INTERRUPTED, words.mood)
        assertTrue(words.details.toString(), "Dropouts: 3" in words.details)
        assertTrue(words.details.toString(), "Not compared in time: 2 s" in words.details)
        assertTrue("Not compared in time: 2:00" in ProofFixtures.interrupted.copy(unseenFrames = 120L * 44_100).words().details)
    }

    @Test fun differentNamesShareAndFirstPlace() {
        val words = ProofFixtures.different.words()
        assertEquals(ProofMood.CHANGED, words.mood)
        assertEquals(listOf(appString(R.string.proof_unexplained), again), words.notes)
        assertEquals(listOf(appString(R.string.proof_normal), again), ProofFixtures.different.words(changing = true).notes)
        assertTrue(words.details.toString(), "Changed samples: 1,234,567 (\u206817%\u2069)" in words.details)
        assertTrue(words.details.toString(), "First change at 0:12 of the compared music" in words.details)
    }

    @Test fun aShareIsNeverRoundedToNoneOrAll() {
        fun share(some: Long) = ProofFixtures.different.copy(differentSamples = some).words().details.single { it.startsWith("Changed") }.substringAfter('\u2068').substringBefore('\u2069')
        val all = ProofFixtures.different.comparedSamples
        assertEquals("<0.1%", share(1))
        assertEquals("99%", share(all - 1))
        assertEquals("100%", share(all))
    }

    @Test fun anOutputWithFewerBitsIsTheReason() {
        val rounded = ProofFixtures.different.copy(bits = 16, bitsUsed = 24, fileBits = 24, largest = 1L shl 15)
        val words = rounded.words(changing = true)
        assertEquals(listOf(appString(R.string.proof_rounded), again), words.notes)
        assertTrue(words.details.toString(), "Compared at 16 bits; this music uses 24" in words.details)
        // more than one step of 16 bits is not only rounding
        assertEquals(listOf(appString(R.string.proof_rounded), appString(R.string.proof_normal), again), rounded.copy(largest = 1L shl 16).words(changing = true).notes)
    }

    @Test fun everyReasonIsSaid() {
        for (reason in ProofReason.entries) {
            val words = ProofFixtures.unavailable(reason).words()
            assertTrue("$reason", words.line.isNotBlank() && words.details.isEmpty() && words.notes.isEmpty())
        }
        assertEquals(appString(R.string.proof_no_shared), ProofFixtures.unavailable(ProofReason.SHARED).words().line)
        assertEquals(appString(R.string.proof_no_buffer), ProofFixtures.unavailable(ProofReason.BUFFER_TOO_LONG).words().line)
    }

    // the system or the device may have refused it
    @Test fun sharedModeDoesNotAskForASwitchThatMayBeOn() {
        assertFalse(appString(R.string.proof_no_shared), "Turn on" in appString(R.string.proof_no_shared))
    }

    // 24 and 32 would need another word than 16
    @Test fun russianNumbersStandWithoutTheirNoun() {
        AppStrings.setLocale("ru")
        for (text in listOf(appString(R.string.proof_file_bits, "32"), appString(R.string.proof_bits, "24", "24")))
            assertFalse(text, Regex("\\d бит").containsMatchIn(text))
    }

    // only the text on what is left out may name what comes after aurora
    @Test fun noResultSpeaksForTheDeviceOrTheSound() {
        val after = listOf("DAC", "ЦАП", "driver", "cable", "Treiber", "Kabel", "device", "better", "perfect")
        for (tag in listOf("en", "de", "ru", "fr", "ja", "ar")) {
            AppStrings.setLocale(tag)
            for ((name, report) in ProofFixtures.all) for (changing in listOf(false, true)) report.words(changing).let { words ->
                for (text in listOf(words.result, words.line) + words.notes + words.details)
                    assertTrue("$tag $name: $text", after.none { it.lowercase() in text.lowercase() })
            }
            assertTrue(tag, listOf("DAC", "ЦАП").any { it in appString(R.string.proof_scope) })
        }
    }
}
