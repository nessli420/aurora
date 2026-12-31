package com.aurora.music.mix

import android.content.*
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.audio.*
import androidx.media3.exoplayer.source.MediaSource
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.model.Song
import com.aurora.music.playback.*
import com.aurora.music.data.DspMode
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.chain.activeFor
import com.aurora.music.playback.chain.applyDsp
import com.aurora.music.playback.engine.OutputRatePolicy
import com.aurora.music.playback.engine.ProductionSerialRack
import com.aurora.music.playback.engine.RackNodeMeter
import com.google.common.util.concurrent.Futures
import com.aurora.music.playback.loudness.gainTags
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*

data class MixAudioConfig(val params: DspParams = DspParams(), val mode: Int = DspMode.OFF,
    val mono: Boolean = false, val impulse: ImpulseResponse? = null, val convolution: Boolean = false,
    val convolutionGain: Float = 0f, val audioSessionId: Int = 0, val replayGain: com.aurora.music.playback.loudness.GainPolicy = com.aurora.music.playback.loudness.GainPolicy(),
    val rack: com.aurora.music.data.ProcessingRack? = null,
    val rackImpulses: Map<String, ImpulseResponse> = emptyMap(), val dither: com.aurora.music.playback.engine.DitherChoice = com.aurora.music.playback.engine.DitherChoice.OFF,
    val relativeVolume: Double = 1.0, val volumeFraction: Double = Double.NaN, val fullScaleDb: Double = Double.NaN, val reverb: ReverbPrefs = ReverbPrefs(),
    val floatOutput: Boolean = true, val correction: com.aurora.music.data.HeadphoneCorrection? = null)

/** Whether playback comes back after another app has had its say. A second interruption takes nothing away from that. */
internal fun resumesAfterLoss(playing: Boolean, waiting: Boolean, change: Int) = (playing || waiting) && change != AudioManager.AUDIOFOCUS_LOSS

/** One session transport controls every deck, including lock-screen pause, seek and audio-focus loss. */
@UnstableApi
class MixPlayer(
    private val context: Context,
    initial: MixProject,
    private val sources: MediaSource.Factory,
    private val bus: MixController,
    private val device: () -> android.media.AudioDeviceInfo?,
    startSec: Float = 0f,
    audioConfig: MixAudioConfig = MixAudioConfig(),
    private val tracklist: Boolean = false,
    private val skipped: (Song) -> Unit = {},
    private val sleepAtEndOfTrack: MutableStateFlow<Boolean> = MutableStateFlow(false),
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private inner class Deck(val player: ExoPlayer, val dsp: MixEffectsSink, override var clip: MixClip, val precision: PrecisionAudioSink,
        val precisionEngine: PrecisionBlockProcessor, val globalProcessor: PrecisionRackAudioProcessor, val routedOutput: ConfirmedAudioRoute, val sink: DeckSink,
        override var started: Boolean = false, var bassCut: Float = 0f) : ClockedDeck {
        private val period = Timeline.Period()
        // the track of a cue sheet begins somewhere in its file, and its samples keep the time they have there
        private val beginSec get() = player.currentTimeline.run {
            if (isEmpty) 0.0 else -getPeriod(player.currentPeriodIndex, period).positionInWindowUs / 1e6
        }
        override val from: Double
            get() = clip.startSec + ((sink.firstSec?.minus(beginSec) ?: (player.currentPosition / 1000.0)) - clip.cueInSec) / clip.speed
        // the track counts the frames of the song, and stretches them itself
        override val playingSec: Double? get() = sink.firstSec?.let { from + sink.playedSec / clip.speed }
        val engine: PrecisionBlockProcessor get() = if (precision.precisionActive) precisionEngine else globalProcessor.engine
    }
    @Volatile private var conversion = OutputRatePolicy(dither = audioConfig.dither)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var timeline = MixTimeline(initial.normalized())
    private val project: MixProject get() = timeline.project
    private val decks = mutableListOf<Deck>()
    private val clock = DeckClock<Deck>()
    private val recovery = MixRecovery()
    private var failure: PlaybackException? = null
    private var wanted = false
    private var loading = true
    private var ended = false
    private var error: PlaybackException? = null
    private var position = startSec.coerceIn(0f, timeline.durationSec)
    private var lastTick = SystemClock.elapsedRealtime()
    private var bufferedAt = lastTick
    private var resumeAfterFocus = false
    private var sleepEndMs = 0L
    private var sleepLengthMs = 0
    private var focusError: String? = null
    private var globalConfig = audioConfig
    private var publishedTrack = -1
    private var repeat = Player.REPEAT_MODE_OFF
    private var transportParams = PlaybackParameters.DEFAULT
    // no deck plays while the mix waits for a song or has a silent part, and the phone could fall asleep
    private val stayAwake = com.aurora.music.playback.network.NetworkAwake(context)
    // paused decks only need a slow tick until a control wakes the loop
    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_GAIN) {
                if (resumeAfterFocus) { wanted = true; resumeAfterFocus = false; lastTick = SystemClock.elapsedRealtime(); invalidateState(); wake.trySend(Unit) }
            } else {
                resumeAfterFocus = resumesAfterLoss(wanted, resumeAfterFocus, change)
                wanted = false
                decks.forEach { it.player.pause() }
                invalidateState()
            }
        }.build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { pause() }
    }

    init {
        require(project.clips.isNotEmpty()) { "Add tracks to the mix first" }
        bus.activeProject = project
        ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        require(AutoMixPlanner.maxLayers(project) <= MixProject.MAX_LAYERS) { "At most eight tracks can overlap at once." }
        seekInternal(position)
        scope.launch(Dispatchers.Main) {
            while (isActive) {
                tick()
                withTimeoutOrNull(if (!wanted) 250 else if (needsFrames()) 16 else 100) { wake.receive() }
            }
        }
    }

    private fun createDeck(clip: MixClip) {
            val globalProcessor = PrecisionRackAudioProcessor()
            val routedOutput = ConfirmedAudioRoute(context)
            val floats = globalConfig.floatOutput
            val sink = DeckSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(floats)
                .setAudioTrackProvider(routedOutput.provider)
                // float leaves the speed to the track
                .setEnableAudioTrackPlaybackParams(true)
                .setAudioTrackBufferSizeProvider(ConfirmedAudioRoute.trackBuffer)
                .setAudioProcessors(arrayOf(MixStereoProcessor(), globalProcessor)).build()) { routedOutput.track }
            val precisionEngine = PrecisionBlockProcessor()
            val precision = PrecisionAudioSink(sink, precisionEngine, PcmLevelMeter(), { conversion }, floatOutput = floats, compatibility = globalProcessor.engine)
            val dsp = MixEffectsSink(precision)
            val entry = GaplessAudioSink(dsp, { 0 })
            val factory = object : DefaultRenderersFactory(context) {
                override fun buildAudioRenderers(context: Context, extensionRendererMode: Int,
                    mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
                    audioSink: AudioSink, eventHandler: android.os.Handler, eventListener: AudioRendererEventListener,
                    out: java.util.ArrayList<Renderer>) {
                    super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                        audioSink, eventHandler, eventListener, out)
                    GaplessAudioRenderer.install(out, context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink)
                }
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = entry
            }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            val p = ExoPlayer.Builder(context, factory).setMediaSourceFactory(sources)
                .setAudioAttributes(AudioAttributes.DEFAULT, false)
                .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5000, 20000, 500, 1000).build())
                .build()
            p.volume = 0f
            if (globalConfig.audioSessionId != 0) p.setAudioSessionId(globalConfig.audioSessionId)
            p.setPreferredAudioDevice(device())
            p.setMediaItem(MediaItem.Builder().setMediaId(clip.id).setUri(if (clip.stem == StemMode.FULL) clip.song.streamUrl else clip.stemUri)
                .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(clip.song.title).setArtist(clip.song.artist)
                    .setAlbumTitle(clip.song.album).setExtras(com.aurora.music.playback.PresetContextPublisher.extras(clip.song))
                    .cover(clip.song.artworkUrl).build()).build())
            p.seekTo((clip.cueInSec * 1000).toLong())
            val deck = Deck(p, dsp, clip, precision, precisionEngine, globalProcessor, routedOutput, sink)
            decks.add(deck)
            configure(deck)
            configureGlobal(deck, globalConfig, true)
            p.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    com.aurora.music.util.AppLog.w("AuroraMix", "A track of the mix failed: ${e.errorCodeName}")
                    recovery.fail(clip.id)
                    failure = e
                    // without a working audio output the other tracks would fare no better
                    if (e.errorCode !in PlaybackService.SONG_ERRORS) stopAt(clip)
                    wake.trySend(Unit)
                }
            })
            p.prepare()
    }

    private fun stopAt(clip: MixClip) {
        error = PlaybackException(appString(R.string.playback_song_failed, clip.song.title), failure,
            failure?.errorCode ?: PlaybackException.ERROR_CODE_UNSPECIFIED)
        wanted = false
        decks.forEach { it.player.pause() }
        invalidateState()
    }

    // where nothing but a track that can't play is due, the mix goes on with the next one
    private fun passFailedTracks() {
        when (val step = recovery.step(timeline, position, project.loop || repeat == Player.REPEAT_MODE_ALL)) {
            is MixRecovery.Step.Skip -> if (tracklist && repeat == Player.REPEAT_MODE_ONE) stopAt(step.skipped) else {
                skipped(step.skipped.song)
                seekInternal(step.next.startSec + if (tracklist) step.next.fadeInSec / 2 else 0f)
            }
            is MixRecovery.Step.Stop -> stopAt(step.failed)
            null -> Unit
        }
        syncDecks()
    }

    // asked for again, everything is worth another try
    private fun retry() {
        recovery.reset()
        error = null
    }

    /** Keep a bounded set of active/upcoming decoders, regardless of collection length. */
    private fun syncDecks() {
        val around = timeline.between(position, position + 15f)
        recovery.forgetOutside(around)
        val near = around.filter { it.id !in recovery.failed }.take(MixProject.MAX_LAYERS)
        val ids = near.map { it.id }.toSet()
        val obsolete = decks.filter { it.clip.id !in ids }
        obsolete.forEach { it.player.volume = 0f; it.player.release(); it.routedOutput.close() }
        decks.removeAll(obsolete.toSet())
        for (clip in near) if (decks.none { it.clip.id == clip.id }) {
            createDeck(clip)
            val p = decks.last().player
            val offset = (position - clip.startSec).coerceIn(0f, clip.durationSec)
            p.seekTo(((clip.cueInSec + offset * clip.speed) * 1000).toLong())
        }
    }

    private fun configure(deck: Deck) {
        val c = deck.clip
        val boost = max(0f, max(c.bassDb, max(c.midDb, c.trebleDb)))
        deck.dsp.update(DspParams(
            parametric = listOf(DspBand(150f, c.bassDb + deck.bassCut, 0.7f, 1), DspBand(1200f, c.midDb, 0.7f, 0), DspBand(6000f, c.trebleDb, 0.7f, 2)),
            preampDb = -boost, balance = c.pan, limiterEnabled = true, limiterCeilingDb = -0.5f))
        deck.player.playbackParameters = PlaybackParameters(c.speed * transportParams.speed,
            2.0.pow(c.pitchSemitones / 12.0).toFloat() * transportParams.pitch)
    }

    fun applyAudioConfig(config: MixAudioConfig) {
        val changedImpulse = config.impulse !== globalConfig.impulse
        globalConfig = config
        conversion = OutputRatePolicy(dither = config.dither)
        decks.forEach { configureGlobal(it, config, changedImpulse) }
    }

    private fun configureGlobal(deck: Deck, config: MixAudioConfig, changedImpulse: Boolean) {
        deck.globalProcessor.ditherMode = conversion.ditherMode(com.aurora.music.playback.engine.PcmEncoding.SIGNED_16_LE)
        for (engine in arrayOf(deck.precisionEngine, deck.globalProcessor.engine)) {
            engine.applyDsp(config.params, config.mode, config.mono, config.convolution, config.convolutionGain)
            engine.setRackImpulses(config.rackImpulses)
            engine.reverbSettings = config.reverb
            engine.relativeVolume = config.relativeVolume
            engine.volumeFraction = config.volumeFraction
            engine.fullScaleDb = config.fullScaleDb
            engine.correction = config.correction
            if (changedImpulse) engine.setImpulse(config.impulse, config.convolutionGain)
            engine.updateRack(config.rack.activeFor(config.mode))
        }
    }

    /** the headphone correction that plays now, null without one. */
    val correctionDescription: String? get() = decks.filter { it.player.isPlaying }.firstNotNullOfOrNull { it.engine.correctionDescription }

    val processingDescription: String get() {
        val active = decks.filter { it.player.isPlaying }
        val racks = active.map { it.engine }.filter { it.rackActive }
        val narrow = !globalConfig.floatOutput || active.any { it.precision.fallbackReason != null }
        val between = if (narrow) "PCM16 boundary (${active.firstNotNullOfOrNull { it.precision.fallbackReason } ?: "16-bit output is selected"})" else "float32"
        val out = if (narrow) "PCM16 output" else "float32 output"
        val correction = correctionDescription?.let { " $it is part of that." }.orEmpty()
        return if (racks.isNotEmpty()) "Per-clip binary64 DSP → $between → binary64 serial rack (${racks.first().rackDescription}) → $out → timeline gains. ${racks.size} playing deck(s) report rack processing.$correction"
        else "Per-clip binary64 DSP → $between → binary64 global effects/convolution → $out → timeline gains. Per-deck output levels and the summed output are not measured.$correction"
    }

    /** the deck whose limiter works hardest. */
    fun rackMeters(): List<RackNodeMeter> = decks.filter { it.player.isPlaying }.map { it.engine.rackMeters() }
        .minByOrNull { meters -> meters.firstOrNull { it.id == ProductionSerialRack.STANDARD_LIMITER }?.changeDb ?: 0.0 }.orEmpty()

    val confirmedOutput: com.aurora.music.data.routes.ProcessingRoute get() {
        val routes = decks.filter { it.player.isPlaying }.map { it.routedOutput.snapshot() }
        if (routes.isNotEmpty() && routes.all { it.key != null } && routes.map { it.key }.distinct().size == 1) {
            return routes.first().copy(detail = "Confirmed by active deck AudioTracks.")
        }
        return com.aurora.music.data.routes.ProcessingRoute(com.aurora.music.data.routes.ProcessingRouteKind.MIX,
            label = "Mix Output Unconfirmed", detail = "Output rules wait for all active deck routes to agree.",
            category = routes.mapNotNull { it.category }.distinct().singleOrNull()
                ?.takeIf { routes.isNotEmpty() && routes.all { route -> route.category != null } })
    }

    fun updateProject(updated: MixProject) {
        if (updated.clips.map { it.id } != project.clips.map { it.id }) return
        val next = updated.normalized()
        var reposition = false
        if (AutoMixPlanner.maxLayers(next) > MixProject.MAX_LAYERS) return
        recovery.failed.filter { id -> !project.clips.first { it.id == id }.readsLike(next.clips.first { it.id == id }) }.forEach(recovery::retry)
        decks.forEach { deck ->
            val c = next.clips.first { it.id == deck.clip.id }
            if (deck.clip != c) {
                reposition = reposition || !deck.clip.readsLike(c)
                if (c.stem != deck.clip.stem || c.stemUri != deck.clip.stemUri) {
                    deck.player.pause()
                    deck.player.setMediaItem(MediaItem.fromUri(if (c.stem == StemMode.FULL) c.song.streamUrl else c.stemUri))
                    deck.player.prepare()
                }
                deck.clip = c; configure(deck)
            }
        }
        timeline = MixTimeline(next)
        bus.activeProject = project
        if (reposition) seekInternal(position)
        invalidateState()
        wake.trySend(Unit)
    }

    fun sleepFade(milliseconds: Int) {
        sleepLengthMs = milliseconds.coerceAtLeast(0)
        sleepEndMs = SystemClock.elapsedRealtime() + sleepLengthMs
        wake.trySend(Unit)
    }

    fun refreshOutputDevice() { decks.forEach { it.player.setPreferredAudioDevice(device()) } }

    // while nothing fades, starts or waits and no screen shows the mix, it is enough to look now and then
    private fun needsFrames() = loading || sleepLengthMs > 0 || bus.state.subscriptionCount.value > 0 ||
        timeline.changing(position, .5f) || timeline.between(position, position).isEmpty() ||
        decks.any { !it.started && it.clip.startSec <= position }

    // a player's volume can only go down
    private fun replayGain(song: Song): Float = globalConfig.replayGain.level(song.gainTags).linear.toFloat().coerceAtMost(1f)

    private fun tick() {
        val beforeTrack = if (tracklist) currentTrack() else 0
        val now = SystemClock.elapsedRealtime()
        val elapsed = (now - lastTick).coerceIn(0, 100) / 1000f
        lastTick = now
        stayAwake(wanted && error == null)
        syncDecks()
        if (wanted && recovery.failed.isNotEmpty()) passFailedTracks()
        val active = decks.filter { position >= it.clip.startSec && position < it.clip.endSec }
        val empty = active.any { it.player.playbackState != Player.STATE_READY && it.player.playbackState != Player.STATE_ENDED }
        if (empty || !wanted) bufferedAt = now
        // the songs of a transition can only begin together once the first sample of each is known
        val buffering = empty || wanted && active.size > 1 && active.none { it.started } && now - bufferedAt < 300 && active.any { it.sink.firstSec == null }
        // and for that a player has to decode, which it does only once a second while it is paused
        if (wanted) decks.filter { !it.started && it.sink.firstSec == null }.forEach { it.player.createMessage { _, _ -> }.send() }
        if (loading != buffering) { loading = buffering; invalidateState() }
        val clockDeck = clock.leader(active)
        if (wanted && !loading && error == null && !ended) {
            // AudioTrack can take time to resume after a seek (especially over Bluetooth).
            // Follow the actual source clock while a deck is active; a wall clock would run ahead.
            if (clockDeck != null) {
                val audible = clockDeck.clip.startSec +
                    (clockDeck.player.currentPosition / 1000f - clockDeck.clip.cueInSec) / clockDeck.clip.speed
                position = max(position, audible)
                if (clockDeck.player.playbackState == Player.STATE_ENDED) position = max(position, clockDeck.clip.endSec)
            } else if (active.isEmpty()) position += elapsed
            active.lastOrNull()?.let { recovery.heard(it.clip.id, (elapsed * 1000).toLong()) }
        }
        if (tracklist && repeat == Player.REPEAT_MODE_ONE && wanted) {
            val clip = project.clips[beforeTrack]
            val boundary = project.clips.getOrNull(beforeTrack + 1)?.startSec ?: clip.endSec
            if (position >= boundary && !fallsAsleep()) seekInternal(clip.startSec + clip.fadeInSec / 2)
        } else if (tracklist && wanted && currentTrack() != beforeTrack) fallsAsleep()
        if (position >= timeline.durationSec) {
            if ((project.loop || repeat == Player.REPEAT_MODE_ALL) && wanted && !fallsAsleep()) seekInternal(0f)
            else { position = timeline.durationSec; ended = true; wanted = false; invalidateState() }
        }
        var master = if (sleepLengthMs > 0) ((sleepEndMs - now).toFloat() / sleepLengthMs).coerceIn(0f, 1f) else 1f
        if (sleepLengthMs > 0 && now >= sleepEndMs) { wanted = false; sleepLengthMs = 0; master = 0f; invalidateState() }
        clock.look(decks, active, position)
        val levels = timeline.levels(clock.ahead.toFloat(), recovery.failed)
        // songs of different tempos have no beats to bring together, there a change of pace would only be heard
        val together = !tracklist || active.minByOrNull { it.clip.startSec }?.clip?.bassSwap == true
        decks.forEach { deck ->
            if (deck.clip.bassSwap) {
                val c = deck.clip
                val entrance = if (c.fadeInSec > 0) 1 - MixMath.rise(2 * (position - c.startSec) / c.fadeInSec, "SMOOTH") else 0f
                val exit = if (c.fadeOutSec > 0) MixMath.rise(1 - 2 * (c.endSec - position) / c.fadeOutSec, "SMOOTH") else 0f
                val cut = -18f * max(entrance, exit)
                if (abs(cut - deck.bassCut) > .25f) { deck.bassCut = cut; configure(deck) }
            } else if (deck.bassCut != 0f) { deck.bassCut = 0f; configure(deck) }
            // a song on repeat goes back to its start before the next one is due
            val due = clock.due(deck) && (!tracklist || repeat != Player.REPEAT_MODE_ONE || position >= deck.clip.startSec)
            val play = wanted && !loading && (deck.started || due) && position < deck.clip.endSec && !ended && error == null
            if (play && !deck.started) {
                if (abs(clock.ahead - deck.from) > .15) deck.player.seekTo(
                    ((deck.clip.cueInSec + (clock.ahead - deck.clip.startSec).coerceAtLeast(0.0) * deck.clip.speed) * 1000).toLong())
                deck.started = true
            }
            // a track still begins some 20 ms sooner or later than asked, and two beats that far apart are heard as two
            deck.sink.catchUp(if (together) clock.late(deck) else 0.0)
            deck.player.volume = (levels[deck.clip.id] ?: 0f) * master * replayGain(deck.clip.song)
            if (deck.player.playWhenReady != play) deck.player.playWhenReady = play
        }
        bus.state.value = MixPlaybackState(project.id, wanted, loading, position, error?.message ?: focusError)
        if (tracklist && publishedTrack != currentTrack()) {
            publishedTrack = currentTrack()
            invalidateState()
        }
    }

    // a song is over: stops here when the sleep timer waited for that
    private fun fallsAsleep(): Boolean = sleepAtEndOfTrack.compareAndSet(expect = true, update = false).also {
        if (it) { wanted = false; invalidateState() }
    }

    // Studio uses the continuous timeline; MediaSession controls use source-song time.
    fun seekTimeline(seconds: Float) { retry(); seekInternal(seconds) }

    private fun currentTrack(): Int = project.clips.indexOfLast {
        position >= it.startSec + it.fadeInSec / 2
    }.coerceAtLeast(0)

    private fun sourcePositionMs(): Long {
        val clip = project.clips[currentTrack()]
        return ((clip.cueInSec + (position - clip.startSec).coerceIn(0f, clip.durationSec) * clip.speed) * 1000).toLong()
    }

    private fun seekInternal(seconds: Float) {
        position = seconds.coerceIn(0f, timeline.durationSec)
        ended = false
        loading = true
        syncDecks()
        lastTick = SystemClock.elapsedRealtime()
        decks.forEach { deck ->
            deck.player.pause()
            val offset = (position - deck.clip.startSec).coerceIn(0f, deck.clip.durationSec)
            deck.player.seekTo(((deck.clip.cueInSec + offset * deck.clip.speed) * 1000).toLong())
            deck.started = false
        }
        invalidateState()
        wake.trySend(Unit)
    }

    override fun getState(): State {
        val item = MediaItem.Builder().setMediaId("aurora-mix:${project.id}").setMediaMetadata(MediaMetadata.Builder()
            .setTitle(project.name).setArtist("Aurora Mix · ${project.clips.size} tracks")
            .cover(project.clips.firstOrNull()?.song?.artworkUrl.orEmpty())
            .setIsPlayable(true).build()).build()
        val playlist = if (tracklist) project.clips.map { clip ->
            val song = clip.song
            val media = MediaItem.Builder().setMediaId(song.id).setMediaMetadata(MediaMetadata.Builder()
                .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                .cover(song.artworkUrl)
                .setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()
            MediaItemData.Builder(clip.id).setMediaItem(media)
                .setDurationUs(song.durationSec * 1_000_000L).setIsSeekable(true).build()
        } else listOf(MediaItemData.Builder(project.id).setMediaItem(item)
            .setDurationUs((timeline.durationSec * 1_000_000).toLong()).setIsSeekable(true).build())
        val commands = Player.Commands.Builder().addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE,
                Player.COMMAND_STOP, Player.COMMAND_RELEASE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA)
        if (tracklist) commands.addAll(Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SPEED_AND_PITCH)
        return State.Builder()
            .setAvailableCommands(commands.build())
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(if (tracklist) currentTrack() else 0)
            .setRepeatMode(repeat)
            .setPlaybackParameters(PlaybackParameters(
                (if (tracklist) project.clips[currentTrack()].speed else 1f) * transportParams.speed, transportParams.pitch))
            .setPlayWhenReady(wanted, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (error != null) Player.STATE_IDLE else if (ended) Player.STATE_ENDED else if (loading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setPlayerError(error)
            .setContentPositionMs { if (tracklist) sourcePositionMs() else (position * 1000).toLong() }
            .setContentBufferedPositionMs { if (tracklist) sourcePositionMs() else (position * 1000).toLong() }
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        resumeAfterFocus = false
        wanted = playWhenReady && manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        focusError = if (playWhenReady && !wanted) "Audio focus is unavailable. Try again when the other audio finishes." else null
        if (playWhenReady) { sleepLengthMs = 0; retry() }
        if (wanted && ended) seekInternal(0f)
        if (!wanted) decks.forEach { it.player.pause() }
        lastTick = SystemClock.elapsedRealtime()
        wake.trySend(Unit)
        return Futures.immediateVoidFuture()
    }
    override fun handlePrepare(): ListenableFuture<*> {
        retry()
        wake.trySend(Unit)
        return Futures.immediateVoidFuture()
    }
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val seconds = if (positionMs == C.TIME_UNSET) 0f else positionMs / 1000f
        retry()
        if (tracklist) {
            val clip = project.clips[mediaItemIndex.coerceIn(project.clips.indices)]
            // Skip enters after the overlap midpoint so the requested track owns the session.
            val offset = max(clip.fadeInSec / 2, (seconds - clip.cueInSec) / clip.speed)
            seekInternal(clip.startSec + offset.coerceIn(0f, clip.durationSec))
        } else seekInternal(seconds)
        return Futures.immediateVoidFuture()
    }
    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        return Futures.immediateVoidFuture()
    }
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        transportParams = playbackParameters
        decks.forEach { configure(it) }
        return Futures.immediateVoidFuture()
    }
    override fun handleStop(): ListenableFuture<*> {
        wanted = false; decks.forEach { it.player.pause() }; manager.abandonAudioFocusRequest(focus)
        return Futures.immediateVoidFuture()
    }
    override fun handleRelease(): ListenableFuture<*> {
        scope.cancel(); decks.forEach { it.player.release(); it.routedOutput.close() }; decks.clear()
        stayAwake(false)
        manager.abandonAudioFocusRequest(focus)
        runCatching { context.unregisterReceiver(noisy) }
        bus.state.value = MixPlaybackState()
        bus.activeProject = null
        return Futures.immediateVoidFuture()
    }
}
