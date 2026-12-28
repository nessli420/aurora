package com.aurora.music.desktop.platform

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aurora.music.data.keepCopy
import com.aurora.music.data.settingsCopies
import com.aurora.music.data.settingsDataStore
import com.aurora.music.data.withAccountsFrom
import com.aurora.music.data.withoutCredentials
import com.aurora.music.desktop.natives.SystemNative
import com.aurora.music.util.AppLog
import com.aurora.music.util.writeAtomically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

class ProtectedPreferencesSerializer(
    private val protect: ((ByteArray) -> ByteArray?)? = if (HostPlatform.isWindows) { { SystemNative.protect(it, null) } } else null,
    private val unprotect: (ByteArray) -> ByteArray? = if (HostPlatform.isWindows) { { SystemNative.unprotect(it, null) } } else { { null } },
    private val scrub: (Preferences) -> Preferences = Preferences::withoutCredentials,
    private val vault: CredentialVault? = if (HostPlatform.isWindows) null else CredentialVault.system,
) : OkioSerializer<Preferences> {
    // what a save left in the file, and what it stands for while nothing can seal the sign-ins
    private class Unsealed(val written: Preferences, val meant: Preferences, val unopened: String?)

    // the save last read from the file comes first; the one before the last stays too, because the last may have failed before it reached the file
    private val unsealed = AtomicReference(emptyList<Unsealed>())

    // sign-ins a locked keyring kept shut, written back until new ones are sealed
    @Volatile
    private var unopened: String? = null

    // a file windows would not decrypt, handed to keep before it is replaced
    @Volatile
    private var unreadable: ByteArray? = null
    internal var keep: (ByteArray) -> Unit = {}

    override val defaultValue: Preferences get() = emptyPreferences()

    override suspend fun readFrom(source: BufferedSource): Preferences {
        val bytes = source.readByteArray()
        if (!isProtected(bytes)) {
            unreadable = null
            val stored = parse(bytes)
            unsealed.get().lastOrNull { it.written == stored }?.let { saved ->
                // a newer save may still be on its way to the file
                unsealed.updateAndGet { saves -> saves.dropWhile { it !== saved }.ifEmpty { saves } }
                unopened = saved.unopened
                return saved.meant
            }
            val blob = stored[VAULTED]
            val opened = blob?.let { runCatching { vault?.open(Base64.getDecoder().decode(it)) }.getOrNull() }
            unopened = blob.takeIf { opened == null }
            if (blob == null) return stored
            val settings = stored.toMutablePreferences().apply { remove(VAULTED) }.toPreferences()
            // everything but the accounts may have changed while the keyring was locked
            return if (opened == null) settings else scrub(settings).withAccountsFrom(parse(opened))
        }
        // another user or machine cannot decrypt the file so it starts over signed out
        val plain = unprotected(bytes)
        unreadable = bytes.takeIf { plain == null }
        return if (plain == null) emptyPreferences() else parse(plain)
    }

    override suspend fun writeTo(t: Preferences, sink: BufferedSink) {
        unreadable?.let(keep)
        unreadable = null
        val sealed = seal(serialize(t))
        if (sealed != null) {
            sink.write(sealed)
        } else {
            val written = vaulted(t)
            val save = Unsealed(written, t, unopened)
            unsealed.updateAndGet { (it.take(1) + it.takeLast(1)).distinct() + save }
            sink.write(serialize(written))
        }
        // datastore syncs the file before it empties this buffer
        sink.emit()
    }

    fun protectFile(file: File) {
        val bytes = file.takeIf(File::isFile)?.readBytes() ?: return
        if (bytes.isEmpty() || isProtected(bytes)) return
        // a damaged file throws here and is left to the store, which keeps a copy
        val stored = runBlocking { parse(bytes) }
        val replacement = seal(bytes) ?: runBlocking { vaulted(stored).takeIf { it != stored }?.let { serialize(it) } } ?: return
        file.writeAtomically { it.write(replacement) }
    }

    // a file windows would not decrypt before may open again; whatever was changed since stays
    internal fun restore(copy: File, file: File) = runBlocking {
        val old = parse(unprotected(copy.readBytes()) ?: return@runBlocking)
        val now = if (file.isFile) readFrom(Buffer().write(file.readBytes())) else emptyPreferences()
        if (unreadable != null) return@runBlocking
        val current = now.withAccountsFrom(old)
        val merged = scrub(old).withAccountsFrom(current).toMutablePreferences().apply { this += current }
        val sealed = seal(serialize(merged)) ?: return@runBlocking
        file.writeAtomically { it.write(sealed) }
        copy.delete()
    }

    private suspend fun vaulted(preferences: Preferences): Preferences {
        val scrubbed = scrub(preferences)
        val sealed = if (scrubbed == preferences) null else vault?.let { runCatching { it.seal(serialize(preferences)) }.getOrNull() }
        if (sealed != null) unopened = null
        val blob = sealed?.let(Base64.getEncoder()::encodeToString) ?: unopened ?: return scrubbed
        return scrubbed.toMutablePreferences().apply { this[VAULTED] = blob }.toPreferences()
    }

    private suspend fun parse(bytes: ByteArray): Preferences = PreferencesSerializer.readFrom(Buffer().write(bytes))

    private fun unprotected(bytes: ByteArray): ByteArray? = runCatching { unprotect(bytes.copyOfRange(MAGIC.size, bytes.size)) }.getOrNull()

    private suspend fun serialize(preferences: Preferences): ByteArray =
        Buffer().also { PreferencesSerializer.writeTo(preferences, it) }.readByteArray()

    private fun seal(plain: ByteArray): ByteArray? = protect?.let { runCatching { it(plain) }.getOrNull() }?.let { MAGIC + it }

    private fun isProtected(bytes: ByteArray): Boolean = bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    private companion object {
        val MAGIC = "aurora-dpapi\n".toByteArray()
        val VAULTED = stringPreferencesKey("vaulted_credentials_v1")
    }
}

fun protectedPreferencesStore(
    file: File,
    scope: CoroutineScope,
    serializer: ProtectedPreferencesSerializer = ProtectedPreferencesSerializer(),
): DataStore<Preferences> {
    runCatching { serializer.protectFile(file) }
    // the newest copy first, so an older one only fills in what is still missing
    settingsCopies(file, UNREADABLE).filter(File::isFile).asReversed().forEach { copy ->
        runCatching { serializer.restore(copy, file) }.onFailure { AppLog.w("ProtectedPreferences", "Could not restore ${copy.name}", it) }
    }
    serializer.keep = { keepCopy(file, UNREADABLE, it) }
    return settingsDataStore(file, scope, RetryingFileSystem(), serializer)
}

private const val UNREADABLE = "unreadable"

fun preferencesStore(file: File, scope: CoroutineScope): DataStore<Preferences> = settingsDataStore(file, scope, RetryingFileSystem())

// defender and the search indexer briefly lock freshly written files, which fails the datastore rename,
// and a file that is being replaced can't be read for a moment
internal class RetryingFileSystem(delegate: FileSystem = SYSTEM) : ForwardingFileSystem(delegate) {
    override fun atomicMove(source: Path, target: Path) =
        patiently({ it is FileSystemException && it !is NoSuchFileException }) { super.atomicMove(source, target) }

    override fun source(file: Path): Source = patiently({ it is FileNotFoundException && exists(file) }) { super.source(file) }

    private inline fun <T> patiently(locked: (IOException) -> Boolean, action: () -> T): T {
        for (attempt in 1 until ATTEMPTS) {
            try {
                return action()
            } catch (e: IOException) {
                if (!locked(e)) throw e
            }
            Thread.sleep(attempt * 25L)
        }
        return action()
    }

    private companion object {
        const val ATTEMPTS = 8
    }
}
