package com.aurora.music.desktop.platform

import com.aurora.music.ai.DjAudio
import com.aurora.music.ai.DjMic
import com.aurora.music.ai.DjMoment
import com.aurora.music.ai.DjScript
import com.aurora.music.ai.DjSpeaker
import com.aurora.music.ai.DjVoice
import com.aurora.music.ai.wavSeconds
import com.aurora.music.desktop.natives.SpeechNative
import com.aurora.music.localization.AppStrings
import com.aurora.music.ui.screens.aidj.aiDjScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread

// one line of "say -v ?" is "Anna                de_DE    # Hallo! Ich heiße Anna."
private val SAY_VOICE = Regex("(.+?)\\s+([a-z]{2,3})[_-]\\w+\\s+#.*")

// the list starts with joke voices, all american, and the names in brackets are robots that speak every language
internal fun sayVoice(list: String, language: String): String? =
    list.lines().mapNotNull { SAY_VOICE.matchEntire(it)?.destructured }.filter { (_, code) -> code == language }.map { (name) -> name }
        .minByOrNull { if (it == "Samantha") 0 else if ('(' !in it) 1 else 2 }

// null without a voice for the language. the one picked in macos speaks the system's language, so none is named for that.
// written as 16-bit wave so the player reads it like the other platforms' files
internal fun sayCommand(text: String, file: File, voices: String, language: String, system: String?): List<String>? {
    val voice = sayVoice(voices, language) ?: return null
    return listOf("/usr/bin/say") + (if (language == system) emptyList() else listOf("-v", voice)) +
        listOf("-o", file.path, "--file-format=WAVE", "--data-format=LEI16@22050", "--", text)
}

// the text can start with an artist like -M-
internal fun espeakCommand(text: String, file: File, language: String): List<String> = listOf("espeak-ng", "-v", language, "-w", file.path, "--", text)

/** What the program prints, null when it is missing, fails or takes too long. */
internal fun programOutput(command: List<String>, seconds: Long): String? = runCatching {
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS).execute { process.destroyForcibly() }
    val output = process.inputStream.readBytes().decodeToString()
    output.takeIf { process.waitFor() == 0 }
}.getOrNull()

// the downloaded voice, otherwise one the system has for the language: sapi on windows, say on macos, espeak-ng on linux. nothing leaves the
// machine, and without a fitting voice the music starts without a line
class DesktopDjVoice(cache: File, private val speaker: DjSpeaker, private val spoken: suspend () -> Boolean) : DjVoice {
    private val dir = File(cache, "dj-speech")

    override fun script(moment: DjMoment): DjScript = aiDjScript(moment)

    private fun fileFor(id: String) = File(dir, "${id.hashCode().toUInt()}.wav")

    override fun clear(keep: String?) { dir.listFiles()?.forEach { if (keep == null || it != fileFor(keep)) it.delete() } }

    override suspend fun synthesize(text: String, id: String): DjAudio? = withContext(Dispatchers.IO) {
        if (!spoken()) return@withContext null
        dir.mkdirs()
        val file = fileFor(id)
        val language = AppStrings.language
        val ok = speaker.speak(text, language, file) ||
            when {
                HostPlatform.isWindows -> SpeechNative.toWave(text, file.path, language)
                HostPlatform.isMac -> say(text, file, language)
                else -> programOutput(espeakCommand(text, file, language), 10) != null
            }
        if (ok && file.length() > 44) DjAudio(desktopFileUri(file.path), wavSeconds(file)) else null
    }

    private fun say(text: String, file: File, language: String): Boolean {
        val voices = programOutput(listOf("/usr/bin/say", "-v", "?"), 10).orEmpty()
        val command = sayCommand(text, file, voices, language, System.getProperty("user.language")) ?: return false
        return programOutput(command, 20) != null
    }
}

class DesktopDjMic : DjMic {
    private var line: TargetDataLine? = null
    private var reader: Thread? = null
    @Volatile private var captured = FloatArray(0)

    override fun start(): Boolean {
        val format = AudioFormat(RATE.toFloat(), 16, 1, true, false)
        val mic = runCatching { AudioSystem.getTargetDataLine(format).apply { open(format); start() } }.getOrNull() ?: return false
        line = mic
        captured = FloatArray(0)
        reader = thread(name = "dj-mic", isDaemon = true) {
            val all = FloatArray(RATE * MAX_SECONDS)
            val chunk = ByteArray(RATE / 5)
            var filled = 0
            while (line === mic && filled < all.size) {
                val read = mic.read(chunk, 0, minOf(chunk.size, (all.size - filled) * 2))
                if (read <= 0) break
                for (i in 0 until read / 2) {
                    all[filled + i] = ((chunk[i * 2 + 1].toInt() shl 8) or (chunk[i * 2].toInt() and 0xFF)) / 32768f
                }
                filled += read / 2
            }
            captured = all.copyOf(filled)
        }
        return true
    }

    override fun stop(): FloatArray {
        val mic = line ?: return FloatArray(0)
        line = null
        runCatching { mic.stop(); mic.close() }
        reader?.join(1000)
        return captured
    }

    private companion object {
        const val RATE = 16_000
        const val MAX_SECONDS = 30
    }
}
