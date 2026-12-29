package com.aurora.music.desktop.platform

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.settingsDataStore
import com.aurora.music.desktop.auth.AccountAuthenticator
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import okio.Buffer
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Sink
import okio.Source
import okio.buffer
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException

class ProtectedPreferencesTest {
    @get:Rule val temp = TemporaryFolder()

    private val token = stringPreferencesKey("token")
    private val file by lazy { File(temp.root, "settings.preferences_pb") }

    private fun <T> withStore(serializer: ProtectedPreferencesSerializer = ProtectedPreferencesSerializer(), block: suspend (DataStore<Preferences>) -> T): T = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            block(protectedPreferencesStore(file, scope, serializer))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun stored(text: String): Boolean = text in file.readBytes().toString(Charsets.ISO_8859_1)

    @Test fun settingsAreSealedWithDpapiAndReadBack() {
        assumeTrue(HostPlatform.isWindows)
        withStore { store -> store.edit { it[token] = "secret-token-42" } }
        assertTrue(file.isFile)
        assertFalse(stored("secret-token-42"))
        assertEquals("secret-token-42", withStore { it.data.first()[token] })
    }

    @Test fun aPlaintextFileIsSealedWhenItIsOpened() {
        assumeTrue(HostPlatform.isWindows)
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            preferencesStore(file, scope).edit { it[token] = "legacy-token-7" }
            scope.coroutineContext.job.cancelAndJoin()
        }
        assertTrue(stored("legacy-token-7"))
        assertEquals("legacy-token-7", withStore { it.data.first()[token] })
        assertFalse(stored("legacy-token-7"))
    }

    @Test fun aFileThisUserCannotDecryptStartsEmpty() {
        val sealed = ProtectedPreferencesSerializer(protect = { it.reversedArray() }, unprotect = { it.reversedArray() }, vault = null)
        withStore(sealed) { store -> store.edit { it[token] = "moved-token" } }
        assertFalse(stored("moved-token"))
        assertEquals("moved-token", withStore(sealed) { it.data.first()[token] })
        assertNull(withStore(ProtectedPreferencesSerializer(protect = { it.reversedArray() }, unprotect = { null }, vault = null)) { it.data.first()[token] })
    }

    @Test fun credentialsStayInMemoryWhenNothingCanSealThem() {
        val theme = stringPreferencesKey("ui_theme")
        listOf<((ByteArray) -> ByteArray?)?>(null, { null }).forEach { protect ->
            val running = ProtectedPreferencesSerializer(protect = protect, vault = null)
            val current = withStore(running) { store ->
                store.edit { it[token] = "secret-token-42"; it[theme] = "dark" }
                store.edit { it[theme] = "light" }
                store.data.first()
            }
            assertEquals("secret-token-42", current[token])
            assertFalse(stored("secret-token-42"))
            val restarted = withStore(ProtectedPreferencesSerializer(protect = protect, vault = null)) { it.data.first() }
            assertNull(restarted[token])
            assertEquals("light", restarted[theme])
        }
    }

    @Test fun savesThatFailKeepTheSignInsOnlyMemoryHolds() = runBlocking {
        val theme = stringPreferencesKey("ui_theme")
        var full = false
        val disk = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (full) throw IOException("There is not enough space on the disk")
                super.atomicMove(source, target)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = settingsDataStore(file, scope, disk, ProtectedPreferencesSerializer(protect = null, vault = null))
        store.edit { it[token] = "secret-token-42"; it[theme] = "dark" }
        full = true
        repeat(2) { attempt -> assertTrue(runCatching { store.edit { it[theme] = "light $attempt" } }.isFailure) }
        full = false
        store.edit { it[theme] = "system" }
        assertEquals(listOf("secret-token-42", "system"), store.data.first().let { listOf(it[token], it[theme]) })
        scope.coroutineContext.job.cancelAndJoin()
    }

    @Test fun aReadOfTheOldFileDuringASaveKeepsTheNewSignIn() = runBlocking {
        val theme = stringPreferencesKey("ui_theme")
        val serializer = ProtectedPreferencesSerializer(protect = null, vault = null)
        val before = Buffer().also { serializer.writeTo(preferencesOf(theme to "dark"), it) }
        val after = Buffer().also { serializer.writeTo(preferencesOf(theme to "light", token to "secret-token-42"), it) }
        assertNull(serializer.readFrom(before)[token])
        assertEquals("secret-token-42", serializer.readFrom(after)[token])
    }

    @Test fun theLocalLibrarySessionIsKeptWithoutASecureStore() {
        val type = stringPreferencesKey("server_type")
        val saved = stringPreferencesKey("saved_sessions")
        val remote = Session("https://music.example.com", "mara", "pepper-salt-9", "remote-token-7")
        withStore(ProtectedPreferencesSerializer(protect = null, vault = null)) { store ->
            store.edit {
                it[type] = ServerType.LOCAL.name
                it[token] = "local"
                it[saved] = Gson().toJson(listOf(remote, AccountAuthenticator.LOCAL_SESSION))
            }
        }
        assertFalse(stored("remote-token-7"))
        val reopened = withStore(ProtectedPreferencesSerializer(protect = null, vault = null)) { it.data.first() }
        assertEquals("local", reopened[token])
        assertEquals(Gson().toJson(listOf(AccountAuthenticator.LOCAL_SESSION)), reopened[saved])
    }

    @Test fun aPlaintextFileLosesItsCredentialsWithoutASecureStore() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            preferencesStore(file, scope).edit { it[token] = "legacy-token-7" }
            scope.coroutineContext.job.cancelAndJoin()
        }
        assertTrue(stored("legacy-token-7"))
        assertNull(withStore(ProtectedPreferencesSerializer(protect = null, vault = null)) { it.data.first()[token] })
        assertFalse(stored("legacy-token-7"))
    }

    private class Keyring : SecretStore {
        @Volatile var secret: ByteArray? = null
        @Volatile var reads = 0

        override fun read(): ByteArray? = secret.also { reads++ }

        override fun write(secret: ByteArray): Boolean {
            this.secret = secret
            return true
        }
    }

    @Test fun credentialsSurviveARestartThroughTheKeyring() {
        val theme = stringPreferencesKey("ui_theme")
        val keyring = Keyring()
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(keyring))) { store ->
            store.edit { it[token] = "secret-token-42"; it[theme] = "dark" }
        }
        assertFalse(stored("secret-token-42"))
        assertTrue(stored("vaulted_credentials_v1"))
        val restarted = withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(keyring))) { it.data.first() }
        assertEquals("secret-token-42", restarted[token])
        assertEquals("dark", restarted[theme])
        assertNull(restarted[stringPreferencesKey("vaulted_credentials_v1")])
    }

    @Test fun losingTheKeyringSignsOutButKeepsSettings() {
        val theme = stringPreferencesKey("ui_theme")
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(Keyring()))) { store ->
            store.edit { it[token] = "secret-token-42"; it[theme] = "dark" }
        }
        val restarted = withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(Keyring()))) { it.data.first() }
        assertNull(restarted[token])
        assertEquals("dark", restarted[theme])
        assertNull(restarted[stringPreferencesKey("vaulted_credentials_v1")])
    }

    private class LockedKeyring : SecretStore {
        override fun read(): ByteArray? = error("The keyring stayed locked")
        override fun write(secret: ByteArray) = false
    }

    @Test fun aKeyringThatWasLockedOnceKeepsTheSignInsAndTheSettingsChangedSince() {
        val theme = stringPreferencesKey("ui_theme")
        val keyring = Keyring()
        fun <T> run(store: SecretStore, block: suspend (DataStore<Preferences>) -> T) =
            withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(store)), block)
        run(keyring) { store -> store.edit { it[token] = "secret-token-42"; it[theme] = "dark" } }
        run(LockedKeyring()) { store ->
            assertNull(store.data.first()[token])
            store.edit { it[theme] = "light" }
            // a sign-in the locked keyring can't seal lasts for this run
            store.edit { it[token] = "temporary-token" }
            assertEquals("temporary-token", store.data.first()[token])
            assertNull(store.data.first()[stringPreferencesKey("vaulted_credentials_v1")])
        }
        assertFalse(stored("temporary-token"))
        val back = run(keyring) { it.data.first() }
        assertEquals("secret-token-42", back[token])
        assertEquals("light", back[theme])
    }

    @Test fun aNewSignInReplacesTheOnesALostKeyringKept() {
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(Keyring()))) { store -> store.edit { it[token] = "old-token" } }
        val fresh = Keyring()
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(fresh))) { store -> store.edit { it[token] = "new-token" } }
        assertEquals("new-token", withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(fresh))) { it.data.first()[token] })
    }

    @Test fun aFileWindowsCouldNotOpenOnceIsKeptAndComesBack() {
        val theme = stringPreferencesKey("ui_theme")
        val font = stringPreferencesKey("ui_font")
        val working = { ProtectedPreferencesSerializer(protect = { it.reversedArray() }, unprotect = { it.reversedArray() }, vault = null) }
        withStore(working()) { store -> store.edit { it[token] = "secret-token-42"; it[theme] = "dark"; it[font] = "serif" } }
        val sealed = file.readBytes()
        val copy = File(file.path + ".unreadable")
        withStore(ProtectedPreferencesSerializer(protect = { null }, unprotect = { null }, vault = null)) { store ->
            assertNull(store.data.first()[theme])
            assertFalse(copy.exists())
            store.edit { it[theme] = "light" }
            store.edit { it[theme] = "system" }
        }
        assertArrayEquals(sealed, copy.readBytes())
        val back = withStore(working()) { it.data.first() }
        assertEquals(listOf("secret-token-42", "system", "serif"), listOf(back[token], back[theme], back[font]))
        assertFalse(copy.exists())
        assertFalse(stored("secret-token-42"))
    }

    @Test fun anotherAccountSignedInSinceIsNotMixedWithTheOldOne() {
        val server = stringPreferencesKey("server")
        val user = stringPreferencesKey("username")
        val working = { ProtectedPreferencesSerializer(protect = { it.reversedArray() }, unprotect = { it.reversedArray() }, vault = null) }
        withStore(working()) { store -> store.edit { it[server] = "https://old.example"; it[user] = "mara"; it[token] = "old-token" } }
        withStore(ProtectedPreferencesSerializer(protect = { it.reversedArray() }, unprotect = { null }, vault = null)) { store ->
            store.edit { it[server] = "https://new.example"; it[token] = "new-token" }
        }
        val back = withStore(working()) { it.data.first() }
        assertEquals(listOf("https://new.example", null, "new-token"), listOf(back[server], back[user], back[token]))
    }

    @Test fun aMusicBrainzLoginThatWasDisconnectedDoesNotComeBackWithTheOldFile() {
        fun opening(old: Boolean) = ProtectedPreferencesSerializer(protect = { it.reversedArray() }, vault = null,
            unprotect = { sealed -> sealed.reversedArray().takeIf { old || "old-access" !in it.toString(Charsets.ISO_8859_1) } })
        fun settings(store: DataStore<Preferences>) = SettingsStore(store, temp.root, temp.root)
        withStore(opening(old = true)) { settings(it).saveMusicBrainz(MusicBrainzAccount("mara", "old-access", "old-refresh", 5), "old-id" to "old-secret") }
        withStore(opening(old = false)) {
            settings(it).saveMusicBrainz(MusicBrainzAccount("mara", "new-access", "new-refresh", 5), "new-id" to "new-secret")
            settings(it).clearMusicBrainz()
        }
        withStore(opening(old = true)) {
            assertEquals(MusicBrainzAccount(), settings(it).musicBrainz.first())
            assertEquals("new-id" to "new-secret", settings(it).musicBrainzKeys.first())
        }
    }

    @Test fun everyByteIsWrittenBeforeTheFileIsSynced() {
        for (protect in listOf<((ByteArray) -> ByteArray?)?>({ it.reversedArray() }, null)) {
            val file = Buffer()
            val sink = (file as Sink).buffer()
            runBlocking { ProtectedPreferencesSerializer(protect = protect, vault = null).writeTo(preferencesOf(stringPreferencesKey("ui_theme") to "dark"), sink) }
            assertEquals(0L, sink.buffer.size)
            assertTrue(file.size > 0)
        }
    }

    @Test fun aDamagedFileStartsOverAndIsKept() {
        val theme = stringPreferencesKey("ui_theme")
        file.writeBytes(ByteArray(400))
        assertTrue(withStore { store ->
            val empty = store.data.first().asMap().isEmpty()
            store.edit { it[theme] = "dark" }
            empty
        })
        assertArrayEquals(ByteArray(400), File(file.path + ".corrupt").readBytes())
        assertEquals("dark", withStore { it.data.first()[theme] })
        val plain = File(temp.root, "desktop.preferences_pb").apply { writeBytes(ByteArray(400)) }
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            assertTrue(preferencesStore(plain, scope).data.first().asMap().isEmpty())
            scope.coroutineContext.job.cancelAndJoin()
        }
        assertTrue(File(plain.path + ".corrupt").isFile)
    }

    @Test fun settingsWithoutCredentialsNeverTouchTheKeyring() {
        val keyring = Keyring()
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(keyring))) { store ->
            store.edit { it[stringPreferencesKey("ui_theme")] = "dark" }
        }
        withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(keyring))) { it.data.first() }
        assertEquals(0, keyring.reads)
        assertNull(keyring.secret)
    }

    @Test fun aPlaintextFileMovesItsCredentialsIntoTheKeyring() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            preferencesStore(file, scope).edit { it[token] = "legacy-token-7" }
            scope.coroutineContext.job.cancelAndJoin()
        }
        val keyring = Keyring()
        assertEquals("legacy-token-7", withStore(ProtectedPreferencesSerializer(protect = null, vault = CredentialVault(keyring))) { it.data.first()[token] })
        assertFalse(stored("legacy-token-7"))
    }

    @Test fun lockedRenamesAreRetriedUntilTheyGoThrough() {
        val source = temp.newFile("a.tmp").apply { writeText("fresh") }.toOkioPath()
        val target = File(temp.root, "a").toOkioPath()
        var locked = 3
        var lock: FileSystemException = AccessDeniedException(source.toString())
        val flaky = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (locked-- > 0) throw lock
                super.atomicMove(source, target)
            }
        }
        RetryingFileSystem(flaky).atomicMove(source, target)
        assertEquals("fresh", target.toFile().readText())
        // windows reports a lock on the new file differently from one on the old file
        locked = 3
        lock = FileSystemException(source.toString(), target.toString(), "The process cannot access the file because it is being used by another process")
        RetryingFileSystem(flaky).atomicMove(target, source)
        assertEquals("fresh", source.toFile().readText())
        locked = Int.MAX_VALUE
        lock = AccessDeniedException(source.toString())
        assertThrows(AccessDeniedException::class.java) { RetryingFileSystem(flaky).atomicMove(source, target) }
    }

    @Test fun settingsHeldByAnotherProgramAreReadOnceTheyAreFree() = runBlocking {
        val file = File(temp.root, "held.preferences_pb")
        val key = stringPreferencesKey("theme")
        val first = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        settingsDataStore(file, first).edit { it[key] = "dark" }
        first.coroutineContext.job.cancelAndJoin()
        var locked = 5
        val held = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun source(file: Path): Source {
                if (locked-- > 0) throw FileNotFoundException("$file (The process cannot access the file because it is being used by another process)")
                return super.source(file)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        assertEquals("dark", settingsDataStore(file, scope, RetryingFileSystem(held)).data.first()[key])
        scope.coroutineContext.job.cancelAndJoin()
        // one that isn't there is no reason to wait
        assertThrows(FileNotFoundException::class.java) { RetryingFileSystem().source(File(temp.root, "none").toOkioPath()) }
        Unit
    }
}
