package com.aurora.music.ui.correction

import com.aurora.music.data.EqBinding
import com.aurora.music.data.EqCurve
import com.aurora.music.data.HeadphoneCorrections
import com.aurora.music.data.ParamBand
import com.aurora.music.data.SettingsStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal data class LoadedEq(val profile: String, val points: List<ParamBand>, val preampDb: Float, val curve: EqCurve, val mode: Int)

// what a change to a correction or loaded profile can take away
internal class EqState(val corrections: HeadphoneCorrections, val eq: LoadedEq, val bindings: List<EqBinding>)

internal suspend fun SettingsStore.eqState(): EqState {
    val audio = audioPrefs.first()
    return EqState(headphoneCorrections.first(), LoadedEq(activeEqProfile.first(), audio.dspParametric, audio.dspPreampDb, audio.dspEqCurve, audio.dspMode), eqBindings.first())
}

// undoes [before] to [after] and keeps what changed since
internal suspend fun SettingsStore.bringBack(before: EqState, after: EqState) = withContext(NonCancellable) {
    val now = eqState()
    if (before.corrections != after.corrections) setHeadphoneCorrections(now.corrections.without(before.corrections, after.corrections)).getOrThrow()
    before.bindings.filter { old -> old !in after.bindings && now.bindings.none { it.deviceKey == old.deviceKey } }.forEach { upsertEqBinding(it) }
    // another profile came with another output, and bands of your own have no name to tell them apart
    if (before.eq == after.eq || now.eq != after.eq && (now.eq.profile != after.eq.profile || now.eq.profile.isBlank())) return@withContext
    val old = before.eq
    setDspParametric(old.points); setDspPreamp(old.preampDb); setDspEqCurve(old.curve); setActiveEqProfile(old.profile)
    if (old.mode != after.eq.mode) setDspMode(old.mode)
}

private fun HeadphoneCorrections.without(before: HeadphoneCorrections, after: HeadphoneCorrections): HeadphoneCorrections {
    if (this == after) return before
    val touched = (before.devices + after.devices).filter { it !in before.devices || it !in after.devices }.map { it.deviceKey }.toSet()
    return HeadphoneCorrections(if (before.enabled != after.enabled) before.enabled else enabled,
        devices.filter { it.deviceKey !in touched } + before.devices.filter { it.deviceKey in touched })
}
