package com.aurora.music.playback.network

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.aurora.music.data.CueClip
import com.aurora.music.data.HeadphoneCorrection
import com.aurora.music.data.HlsAudioDownload
import com.aurora.music.data.ProcessingPlaybackPrefs
import com.aurora.music.data.ProcessingSettings
import com.aurora.music.data.ProcessingSnapshot
import com.aurora.music.data.ReverbPrefs
import com.aurora.music.playback.ImpulseResponse
import com.aurora.music.playback.LostConnection
import com.aurora.music.playback.gainTags
import com.aurora.music.playback.loudness.GainPolicy
import com.aurora.music.playback.loudness.VolumeSteps
import com.aurora.music.playback.YoutubeStreamException
import com.aurora.music.playback.network.audio.DirectNetworkPreparer
import com.aurora.music.playback.network.audio.NetworkAudioSizeException
import com.aurora.music.playback.network.audio.NetworkRenderingException
import com.aurora.music.playback.network.audio.NetworkSourceCopy
import com.aurora.music.playback.network.audio.NetworkWaveWriter
import com.aurora.music.playback.network.audio.ProcessedNetworkRenderer
import com.aurora.music.playback.network.audio.RenderedNetworkAudio
import com.aurora.music.playback.network.audio.RenderingProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.util.UUID

@UnstableApi
internal class NetworkMediaPreparer(
    private val context: Context,
    private val dataSource: androidx.media3.datasource.DataSource.Factory,
    // gives a song that is only a link the address it plays from right now
    private val locate: suspend (MediaItem) -> MediaItem,
    private val http: okhttp3.Call.Factory,
    private val processingSettings: Flow<ProcessingSettings>,
    private val reverbPrefs: Flow<ReverbPrefs>,
    private val impulse: () -> ImpulseResponse?,
    private val rackImpulses: () -> Map<String, ImpulseResponse>,
    private val correction: suspend (NetworkReceiver) -> HeadphoneCorrection?,
    private val online: () -> Boolean,
    private val disposed: () -> Boolean,
) : java.io.Closeable {
    // current: it would come out the same if it was made again now
    private class Prepared(val file: File, val mimeType: String, val durationMs: Long, val summary: String,
        val audio: SharedAudio, val changed: Boolean = false, val sourceRate: Int = audio.sampleRate, val current: suspend () -> Boolean = { true })

    private var networkServer: ScopedMediaServer? = null

    /** Waits for a lost connection to come back, as a song that plays on this device does. */
    suspend fun prepare(item: MediaItem, receiver: NetworkReceiver, processed: Boolean): NetworkMedia {
        var failures = 0
        while (true) {
            val wait = try { return share(receiver, make(item, receiver, processed)) }
            catch (e: NetworkRenderingException) {
                currentCoroutineContext().ensureActive()
                val message = e.message ?: "Audio preparation failed."
                when (e.problem) {
                    RenderingProblem.SONG -> throw UnplayableSongException(message, e)
                    RenderingProblem.SETUP -> throw NetworkOutputException(message, e)
                    RenderingProblem.CONNECTION -> LostConnection.retryDelayMs(ConnectException(), ++failures, online())
                        ?: throw NetworkOutputException(message, e)
                }
            }
            delay(wait)
        }
    }

    private suspend fun make(item: MediaItem, receiver: NetworkReceiver, processed: Boolean): Prepared {
        // refuses a radio station before it is looked up for nothing
        NetworkSourceCopy.validate(item)
        val found = try { locate(item) } catch (e: YoutubeStreamException) {
            val message = e.message ?: "The source is unavailable."
            // without a network the next song's link would be no better
            throw if (online()) UnplayableSongException(message, e) else NetworkOutputException(message, e)
        }
        val address = found.localConfiguration?.uri.toString()
        if (found.localConfiguration?.mimeType != null || !HlsAudioDownload.isPlaylist(address)) return convert(found, receiver, processed)
        val joined = File(File(context.cacheDir, "network-audio"), "${UUID.randomUUID()}.source")
        try {
            join(address, joined)
            return convert(found.buildUpon().setUri(Uri.fromFile(joined)).build(), receiver, processed)
        } finally { joined.delete() }
    }

    /** SoundCloud's streams come in pieces. */
    private suspend fun join(address: String, file: File) = withContext(Dispatchers.IO) {
        val pieces = File(file.path.removeSuffix(".source") + ".partial")
        try {
            file.parentFile?.mkdirs()
            runInterruptible { HlsAudioDownload.download(http, address, file, pieces) {} }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw NetworkSourceCopy.failed(e, "The source format could not be shared.") }
        finally { pieces.delete() }
    }

    private suspend fun convert(item: MediaItem, receiver: NetworkReceiver, processed: Boolean): Prepared {
        val durationMs = (item.mediaMetadata.extras?.getInt("aurora.durationSec") ?: 0) * 1000L
        val clip = CueClip.of(item.localConfiguration?.uri.toString())
        val own = receiver.kind == "Aurora"
        val shape = sharedForm(processed = processed && !own, part = clip != null, durationMs)
            ?: throw NetworkRenderingException("Processed audio exceeds the 512 MB limit.")
        if (processed && !own) {
            val formats = receiver.formats() ?: ReceiverFormats(emptyList())
            return if (shape == SharedForm.FILE) whole(item, formats, durationMs) else process(item, receiver, formats, clip, durationMs)
        }
        if (shape == SharedForm.FILE) {
            val direct = try { DirectNetworkPreparer.prepare(context, item, dataSource) }
            catch (e: NetworkRenderingException) { if (e.asWave && NetworkWaveWriter.fits(durationMs)) null else throw e }
            if (direct != null) return Prepared(direct.file, direct.mimeType, direct.durationMs.takeIf { it > 0 } ?: durationMs,
                if (own) "Original audio file$OWN_SETTINGS" else direct.summary, checkNotNull(direct.audio))
        }
        val wave = try { ProcessedNetworkRenderer.render(context, item, dataSource, ProcessedNetworkRenderer.drySnapshot, clip = clip) }
        catch (e: NetworkAudioSizeException) { throw NetworkRenderingException(e.message.orEmpty()) }
        return prepared(wave, (if (clip != null) "Part of an album file as WAV" else "Converted to 48 kHz, 16-bit stereo WAV, receivers rarely play this file type") +
            if (own) OWN_SETTINGS else ". Aurora DSP is bypassed.")
    }

    /** a song that is too long to be converted. */
    private suspend fun whole(item: MediaItem, formats: ReceiverFormats, durationMs: Long): Prepared {
        val direct = DirectNetworkPreparer.prepare(context, item, dataSource, limited = false)
        val audio = direct.audio
        val name = audio?.let(formats::whole)
        if (audio == null || name == null) {
            direct.file.delete()
            throw NetworkRenderingException("The song is too long to be converted, and its own file can't be sent to this receiver.")
        }
        return Prepared(direct.file, name, direct.durationMs.takeIf { it > 0 } ?: durationMs, direct.summary, audio)
    }

    /** the song's own file where nothing would change it and the receiver takes it, otherwise samples in a form that it takes. */
    private suspend fun process(item: MediaItem, receiver: NetworkReceiver, formats: ReceiverFormats, clip: CueClip?, durationMs: Long): Prepared {
        val settings = processingSettings.first()
        val snapshot = snapshotOf(settings)
        val reverb = reverbPrefs.first()
        val ir = impulse()
        val impulses = rackImpulses().toMap()
        val pinned = correction(receiver)
        val policy = GainPolicy.of(settings.audio, settings.playback)
        val gain = policy.level(item.gainTags).linear
        val volume = try { receiver.status().volume?.toDouble() ?: 1.0 }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { 1.0 }
        val current: suspend () -> Boolean = {
            processingSettings.first().let { snapshotOf(it) == snapshot && GainPolicy.of(it.audio, it.playback) == policy } && reverbPrefs.first() == reverb &&
                correction(receiver) == pinned && impulse() === ir && rackImpulses() == impulses
        }
        var source = item
        var copy: File? = null
        try {
            if (clip == null && ProcessedNetworkRenderer.leavesUntouched(snapshot, impulses, ir, VolumeSteps.gain(volume), volume, gain, reverb, pinned)) {
                val direct = DirectNetworkPreparer.prepare(context, item, dataSource, limited = false)
                val audio = direct.audio
                val name = audio?.let(formats::original)
                if (audio != null && name != null) return Prepared(direct.file, name, direct.durationMs.takeIf { it > 0 } ?: durationMs,
                    DirectNetworkPreparer.UNTOUCHED, audio, current = current)
                // it has been fetched, so it is converted from there
                copy = direct.file
                source = item.buildUpon().setUri(Uri.fromFile(direct.file)).build()
            }
            var smallest = false
            while (true) {
                var form = formats.simplest
                try {
                    val rendered = ProcessedNetworkRenderer.render(context, source, dataSource, snapshot,
                        impulses = impulses, legacyImpulse = ir, inputGain = gain, relativeVolume = VolumeSteps.gain(volume), volumeFraction = volume,
                        clip = clip, reverb = reverb, correction = pinned, choose = { rate, bits, lengthMs ->
                            if (!smallest) form = formats.pcm(rate, bits, lengthMs.takeIf { it > 0 } ?: durationMs)
                            form
                        })
                    return prepared(rendered, rendered.processingSummary, current)
                } catch (e: NetworkAudioSizeException) {
                    // feeds often leave out how long an episode is, or say it wrong
                    if (form != formats.simplest) smallest = true
                    else if (clip == null) return whole(source, formats, durationMs)
                    else throw NetworkRenderingException(e.message.orEmpty())
                }
            }
        } finally { copy?.delete() }
    }

    private fun prepared(rendered: RenderedNetworkAudio, summary: String, current: suspend () -> Boolean = { true }) = Prepared(rendered.file,
        rendered.mimeType, rendered.durationMs, summary, rendered.audio, rendered.modified, rendered.sourceSampleRate, current)

    private fun snapshotOf(settings: ProcessingSettings) =
        ProcessingSnapshot(settings.audio, ProcessingPlaybackPrefs.from(settings.playback), rack = settings.rack)

    private suspend fun share(receiver: NetworkReceiver, prepared: Prepared): NetworkMedia {
        var shared = false
        try {
            for (attempt in 1 until SHARE_TRIES) {
                try { return grant(receiver, prepared).also { shared = true } }
                catch (_: IOException) { delay(attempt * 1_000L) }
            }
            return grant(receiver, prepared).also { shared = true }
        } finally { if (!shared) prepared.file.delete() }
    }

    private suspend fun grant(receiver: NetworkReceiver, prepared: Prepared): NetworkMedia {
        val file = prepared.file
        var release: (() -> Unit)? = null
        try {
            return withContext(Dispatchers.IO) {
                val address = java.net.InetAddress.getByName(receiver.host)
                val localAddress = java.net.DatagramSocket().use { socket -> socket.connect(address, 9); socket.localAddress.hostAddress!! }
                synchronized(this@NetworkMediaPreparer) {
                    check(!disposed())
                    val server = networkServer ?: ScopedMediaServer().also { it.start(); networkServer = it }
                    val grant = server.grant(file, prepared.mimeType, 4 * 60 * 60 * 1000L, allowedClient = address, audio = prepared.audio)
                    val sharedAt = SystemClock.elapsedRealtime()
                    val cleanup = { server.revoke(grant.token); file.delete(); Unit }
                    release = cleanup
                    NetworkMedia(grant.url(localAddress, server.port), prepared.mimeType, prepared.durationMs, prepared.summary,
                        file.length(), prepared.audio, prepared.changed, prepared.sourceRate,
                        // the grant has to last for the whole song and its pauses
                        fits = { SystemClock.elapsedRealtime() - sharedAt < REUSE_MS && file.isFile && prepared.current() },
                        release = cleanup)
                }
            }
        } catch (e: Exception) { release?.invoke(); throw e }
    }

    override fun close() { networkServer?.close(); networkServer = null }

    private companion object {
        const val SHARE_TRIES = 3
        const val OWN_SETTINGS = "; the Aurora receiver applies its own settings"
        const val REUSE_MS = 2 * 60 * 60_000L
    }
}
