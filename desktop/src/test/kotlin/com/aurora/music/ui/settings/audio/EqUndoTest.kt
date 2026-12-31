package com.aurora.music.ui.settings.audio

import com.aurora.music.data.DspMode
import com.aurora.music.data.EqBinding
import com.aurora.music.data.EqCurve
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.ParamBand
import com.aurora.music.data.ParsedEq
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.routes.ProcessingRoute
import com.aurora.music.data.routes.ProcessingRouteKind
import com.aurora.music.desktop.player.RulePublisher
import com.aurora.music.ui.auth.AccountEnvironment
import com.aurora.music.ui.correction.bringBack
import com.aurora.music.ui.correction.eqState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class EqUndoTest {
    private val dac = ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("dac"), "DAC")
    private val speaker = ProcessingRoute(ProcessingRouteKind.ANDROID, RulePublisher.routeKey("speaker"), "Speaker")
    private val own = listOf(ParamBand(200f, 1f, 1f))
    private val found = ParsedEq(-4f, listOf(ParamBand(1000f, 4f, 1f)))
    private val correction = HeadphoneCorrection("HD 600", ParsedEq(-3f, listOf(ParamBand(3000f, 3f, 1f))))

    private fun undo(seed: suspend SettingsStore.() -> Unit, change: suspend SettingsStore.() -> Unit, since: suspend SettingsStore.() -> Unit = {}, check: suspend SettingsStore.() -> Unit) =
        AccountEnvironment { settingsStore.processingRoutes.publish(dac); settingsStore.seed() }.use { environment ->
            runBlocking {
                environment.container.settingsStore.run {
                    val before = eqState()
                    change()
                    val after = eqState()
                    since()
                    bringBack(before, after)
                    check()
                }
            }
        }

    @Test fun aLoadedProfileGoesAndEverythingItReplacedComesBack() = undo({
        setDspMode(DspMode.OFF); setDspEqCurve(EqCurve.MATCHED); setDspParametric(own); setDspPreamp(-1f)
        setHeadphoneCorrection(correction).getOrThrow()
    }, { applyLegacyEqProfile("HD 600", correction.eq).getOrThrow() }) {
        audioPrefs.first().run {
            assertEquals(own to -1f, dspParametric to dspPreampDb)
            assertEquals(EqCurve.MATCHED to DspMode.OFF, dspEqCurve to dspMode)
        }
        assertEquals("", activeEqProfile.first())
        assertEquals("HD 600", pinnedCorrection.first().playing?.name)
    }

    @Test fun whatChangedSinceStays() = undo({ setHeadphoneCorrection(correction).getOrThrow() }, { removeHeadphoneCorrection(dac.key!!).getOrThrow() }, {
        setDspParametric(own)
        processingRoutes.publish(speaker)
        setHeadphoneCorrection(correction.copy(name = "Speaker")).getOrThrow()
        setHeadphoneCorrectionsEnabled(false).getOrThrow()
    }) {
        val all = headphoneCorrections.first()
        assertEquals(mapOf(dac.key to "HD 600", speaker.key to "Speaker"), all.devices.associate { it.deviceKey to it.correction.name })
        assertEquals("the switch was turned off later", false, all.enabled)
        assertEquals(own, audioPrefs.first().dspParametric)
    }

    @Test fun theEqualizerOfAnotherOutputStays() = undo({ setDspParametric(own) }, { applyLegacyEqProfile("HD 600", found).getOrThrow() },
        { applyLegacyEqProfile("Speaker", correction.eq).getOrThrow() }) {
        assertEquals(correction.eq.bands, audioPrefs.first().dspParametric)
        assertEquals("Speaker", activeEqProfile.first())
    }

    @Test fun bandsMadeAfterTheProfileMovedStay() = undo({ applyLegacyEqProfile("HD 600", found).getOrThrow() }, { useActiveEqAsCorrection().getOrThrow() },
        { setDspParametric(own) }) {
        assertEquals(own to "", audioPrefs.first().dspParametric to activeEqProfile.first())
        assertEquals("the correction is taken back all the same", 0, headphoneCorrections.first().devices.size)
    }

    @Test fun aDeviceEqComesBackWithTheProfileThatMoved() {
        val bound = EqBinding(dac.key!!, "DAC", "HD 600", -4f, found.bands)
        undo({ upsertEqBinding(bound); applyLegacyEqProfile("HD 600", found).getOrThrow() }, { useActiveEqAsCorrection().getOrThrow() }) {
            assertEquals(listOf(bound), eqBindings.first())
            assertEquals(found.bands, audioPrefs.first().dspParametric)
            assertEquals(0, headphoneCorrections.first().devices.size)
        }
    }
}
