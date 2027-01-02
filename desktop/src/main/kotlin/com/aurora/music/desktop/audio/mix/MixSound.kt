package com.aurora.music.desktop.audio.mix

import com.aurora.music.data.ReverbPrefs
import com.aurora.music.desktop.audio.SoundTarget
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.chain.DspChain
import com.aurora.music.playback.chain.DspChainSettings
import com.aurora.music.playback.chain.applySettings
import com.aurora.music.playback.loudness.GainPolicy
import java.util.EnumSet

/** The listener's sound settings on the sum of a mix. With [awaited] settings the mix holds its start back for them. */
internal class MixSound(awaited: Boolean = false) : SoundTarget {
    private enum class Part { SETTINGS, IMPULSE, RACK_IMPULSES, REVERB }

    private val missing = if (awaited) EnumSet.allOf(Part::class.java) else EnumSet.noneOf(Part::class.java)
    @Volatile var ready = !awaited; private set
    @Volatile var level = GainPolicy(); private set
    val chain = DspChain()

    override fun applyDsp(settings: DspChainSettings) {
        chain.engine.applySettings(settings)
        level = settings.level
        arrived(Part.SETTINGS)
    }

    override fun setLegacyImpulse(impulse: ImpulseResponse?, makeupDb: Float) {
        chain.engine.setImpulse(impulse, makeupDb)
        arrived(Part.IMPULSE)
    }

    override fun setRackImpulses(impulses: Map<String, ImpulseResponse>) {
        chain.engine.setRackImpulses(impulses)
        arrived(Part.RACK_IMPULSES)
    }

    override fun setReverb(prefs: ReverbPrefs) {
        chain.engine.reverbSettings = prefs
        arrived(Part.REVERB)
    }

    @Synchronized
    private fun arrived(part: Part) {
        missing -= part
        ready = missing.isEmpty()
    }
}
