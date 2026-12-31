package com.aurora.music.data

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.SettingsKeys as Keys

// what shapes the sound: the simple settings, the effects android brings along, or the rack
enum class SoundEngine { OWN, SYSTEM, RACK }

// [engine] runs now, or would come back; [correctionWaits] is the same for the correction
data class SoundState(val on: Boolean = false, val engine: SoundEngine = SoundEngine.OWN, val running: Boolean = false, val correctionWaits: Boolean = false)

// one switch over everything that changes the sound; [system] says whether this platform has effects of its own
internal class SoundSwitch(private val system: Boolean, private val rack: (Preferences) -> ProcessingRack?) {
    fun read(p: Preferences): SoundState {
        val running = running(p)
        val on = running != null || parts(p).isNotEmpty()
        return SoundState(on, running ?: wanted(p), running != null, !on && CORRECTION in saved(p) && corrections(p) != null)
    }

    // off only turns switches off, no value is lost, and what was on is saved in the same write
    fun off(p: MutablePreferences) {
        val running = running(p)
        val on = parts(p) + (running?.let { setOf(it.name) } ?: saved(p))
        if (on.isEmpty()) return
        p[Keys.SOUND_BEFORE_OFF] = on.joinToString(",")
        p[Keys.DSP_MODE] = DspMode.OFF
        stopRack(p)
        PARTS.values.forEach { key -> if (p[key] == true) p[key] = false }
        useCorrections(p, false)
    }

    fun on(p: MutablePreferences) {
        if (read(p).on) return
        val before = saved(p)
        if (before.isEmpty() || SoundEngine.entries.any { it.name in before }) start(p, wanted(p)) else restoreParts(p)
    }

    fun start(p: MutablePreferences, engine: SoundEngine) {
        if (running(p) == null) restoreParts(p)
        if (engine != SoundEngine.RACK) stopRack(p)
        when (engine) {
            SoundEngine.OWN -> p[Keys.DSP_MODE] = DspMode.CUSTOM
            SoundEngine.SYSTEM -> { p[Keys.DSP_MODE] = DspMode.SYSTEM; if (!systemWanted(p)) p[Keys.EQ_ENABLED] = true }
            SoundEngine.RACK -> {
                p[Keys.DSP_MODE] = DspMode.CUSTOM
                rack(p)?.let { p[Keys.PROCESSING_RACK] = ProcessingRackCodec.encode(it.copy(enabled = true)) }
            }
        }
    }

    private fun restoreParts(p: MutablePreferences) {
        saved(p).forEach { part -> PARTS[part]?.let { p[it] = true } }
        if (CORRECTION in saved(p)) useCorrections(p, true)
        p.remove(Keys.SOUND_BEFORE_OFF)
    }

    private fun running(p: Preferences): SoundEngine? = when (p[Keys.DSP_MODE] ?: DspMode.SYSTEM) {
        DspMode.CUSTOM -> if (rack(p)?.enabled == true) SoundEngine.RACK else SoundEngine.OWN
        DspMode.SYSTEM -> SoundEngine.SYSTEM.takeIf { system && systemWanted(p) }
        else -> null
    }

    private fun wanted(p: Preferences): SoundEngine {
        val before = saved(p)
        val engine = SoundEngine.entries.firstOrNull { it.name in before } ?: SoundEngine.SYSTEM.takeIf { p[Keys.DSP_MODE] == DspMode.SYSTEM }
        return when (engine) {
            SoundEngine.SYSTEM -> if (system) SoundEngine.SYSTEM else SoundEngine.OWN
            SoundEngine.RACK -> if (rack(p) != null) SoundEngine.RACK else SoundEngine.OWN
            else -> SoundEngine.OWN
        }
    }

    // these run beside every engine
    private fun parts(p: Preferences) = PARTS.filter { (part, key) -> p[key] == true && (part != CONV || !p[Keys.DSP_CONV_PATH].isNullOrBlank()) }.keys +
        listOfNotNull(CORRECTION.takeIf { corrections(p)?.enabled == true })

    private fun corrections(p: Preferences) =
        p[Keys.HEADPHONE_CORRECTIONS]?.let { HeadphoneCorrectionCodec.decode(it).getOrNull() }?.takeIf { it.devices.isNotEmpty() }

    private fun useCorrections(p: MutablePreferences, on: Boolean) {
        corrections(p)?.takeIf { it.enabled != on }?.let { p[Keys.HEADPHONE_CORRECTIONS] = HeadphoneCorrectionCodec.encode(it.copy(enabled = on)) }
    }

    private fun saved(p: Preferences): Set<String> = p[Keys.SOUND_BEFORE_OFF]?.split(",").orEmpty().filterTo(mutableSetOf()) { it.isNotBlank() }

    private fun systemWanted(p: Preferences) = p[Keys.EQ_ENABLED] == true || listOf(Keys.BASS_BOOST, Keys.VIRTUALIZER, Keys.LOUDNESS).any { (p[it] ?: 0) > 0 }

    private fun stopRack(p: MutablePreferences) {
        rack(p)?.takeIf { it.enabled }?.let { p[Keys.PROCESSING_RACK] = ProcessingRackCodec.encode(it.copy(enabled = false)) }
    }

    private companion object {
        const val CONV = "CONVOLUTION"
        const val CORRECTION = "CORRECTION"
        val PARTS = mapOf("REVERB" to Keys.REVERB_ENABLED, CONV to Keys.DSP_CONV, "MONO" to Keys.MONO)
    }
}
