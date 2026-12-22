package com.aurora.music.data.container

import com.aurora.music.data.MERGE_NONE
import com.aurora.music.data.MediaBackend
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.accountKey
import com.aurora.music.data.settings.AccountSettings
import com.aurora.music.data.settings.LibrarySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class SessionCoordinator(
    private val accounts: AccountSettings,
    private val library: LibrarySettings,
    private val scope: CoroutineScope,
    private val buildActive: (session: Session, unified: Boolean, mergeKeys: Set<String>, saved: List<Session>, withLocal: Boolean) -> MediaBackend?,
    private val backend: () -> MediaBackend?,
    private val setBackend: (MediaBackend?) -> Unit,
    private val rememberRestored: suspend (Session) -> Unit,
    private val rememberApplied: suspend (Session) -> Unit,
    private val onAccountChanged: suspend (Session?) -> Unit,
    private val forgetLibrary: () -> Unit,
    private val beforeRebuild: suspend (Session?) -> Unit = {},
    // null means every account builds a backend, so ready follows the session alone
    private val supports: ((Session) -> Boolean)? = null,
    private val offlineMode: Flow<Boolean> = flowOf(false),
    private val connected: () -> Boolean = { true },
) {
    @Volatile private var unifiedLibrary: Boolean = false
    @Volatile private var mergeSourceKeys: Set<String> = emptySet()
    @Volatile private var mergeLocal: Boolean = true
    @Volatile private var offline: Boolean = false
    @Volatile var lastSession: Session? = null
        private set
    @Volatile private var lastAccountKey: String? = null

    private val _sessionReady = MutableStateFlow<Boolean?>(null)
    val sessionReady: StateFlow<Boolean?> = _sessionReady.asStateFlow()

    private val _unsupportedAccount = MutableStateFlow<Session?>(null)
    val unsupportedAccount: StateFlow<Session?> = _unsupportedAccount.asStateFlow()

    // bumped only on a real account change not initial load or token refresh
    private val _accountEpoch = MutableStateFlow(0)
    val accountEpoch: StateFlow<Int> = _accountEpoch.asStateFlow()

    // reloads home/library without the playback-stopping semantics of an account change
    private val _libraryReload = MutableStateFlow(0)
    val libraryReload: StateFlow<Int> = _libraryReload.asStateFlow()

    // the device's own account with no server merged into it, so there is nothing to stream or download
    private val _onlyDevice = MutableStateFlow(false)
    val onlyDevice: StateFlow<Boolean> = _onlyDevice.asStateFlow()

    // offline mode keeps the device's own files when its account leads, so it leaves out the servers merged into it instead.
    // without a connection none of them answers, so their downloads stand in for them too
    val serversLeftOut: Boolean get() = (leavesServersOut(lastSession) || lastSession?.type == ServerType.LOCAL && !connected()) && !_onlyDevice.value
    private fun leavesServersOut(session: Session?) = offline && unifiedLibrary && session?.type == ServerType.LOCAL

    fun reloadLibrary() { _libraryReload.value++ }

    fun isActive(session: Session): Boolean = lastSession?.accountKey() == session.accountKey() ||
        (unifiedLibrary && lastSession?.type?.supportsMergedLibrary == true &&
            (if (session.type == ServerType.LOCAL) mergeLocal else mergeSourceKeys.isEmpty() || session.accountKey() in mergeSourceKeys))

    fun start() {
        scope.launch {
            var previous: MergeState? = null
            // one collector, so launch builds once with the merge settings already known
            combine(accounts.session.distinctUntilChanged(), library.unifiedLibrary.distinctUntilChanged(),
                library.mergeSources.distinctUntilChanged(), library.mergeLocal.distinctUntilChanged(),
                offlineMode.distinctUntilChanged().onEach { offline = it }) { session, unified, merge, withLocal, offline ->
                // every other account keeps its sources and lists its downloads instead
                MergeState(session, unified, merge, withLocal, offline && unified && session?.type == ServerType.LOCAL)
            }.distinctUntilChanged().collect { current ->
                    val (session, unified, merge, withLocal) = current
                    val last = previous
                    previous = current
                    val sessionChanged = last == null || last.session != session
                    unifiedLibrary = unified
                    mergeSourceKeys = merge
                    mergeLocal = withLocal
                    if (sessionChanged) {
                        lastSession = session
                        // keep a disk-restored session in the saved list so it shows up for switching
                        session?.let { rememberRestored(it) }
                    }
                    beforeRebuild(lastSession)
                    rebuildBackend()
                    if (sessionChanged) {
                        publish(session)
                        // ignore the first load so startup doesn't count as an account change
                        val key = session?.accountKey().orEmpty()
                        if (lastAccountKey != null && lastAccountKey != key) _accountEpoch.value++
                        lastAccountKey = key
                        onAccountChanged(session)
                    }
                    if (last != null && last.copy(session = session) != current) { reloadLibrary(); forgetLibrary() }
                }
        }
        scope.launch {
            accounts.savedSessions.distinctUntilChanged().drop(1).collect {
                if (unifiedLibrary && lastSession?.type?.supportsMergedLibrary == true) {
                    rebuildBackend()
                    reloadLibrary()
                    forgetLibrary()
                }
            }
        }
    }

    suspend fun rebuildBackend() {
        val session = lastSession
        val saved = if (session == null) emptyList() else runCatching { accounts.savedSessions.first() }.getOrDefault(emptyList())
        _onlyDevice.value = session?.type == ServerType.LOCAL && saved.none {
            it.type != ServerType.LOCAL && it.type.supportsMergedLibrary && isActive(it) && supports?.invoke(it) != false
        }
        setBackend(session?.let { buildActive(it, unifiedLibrary, if (leavesServersOut(it)) setOf(MERGE_NONE) else mergeSourceKeys, saved, mergeLocal) })
    }

    suspend fun applySession(session: Session) {
        lastSession = session
        accounts.saveSession(session)
        rememberApplied(session)
        rebuildBackend()
        publish(session)
    }

    suspend fun signOut() {
        lastSession = null
        setBackend(null)
        publish(null)
        accounts.clearSession()
    }

    private fun publish(session: Session?) {
        supports?.let { check -> _unsupportedAccount.value = session?.takeIf { !check(it) } }
        _sessionReady.value = session != null && (supports == null || backend() != null)
    }
}

private data class MergeState(val session: Session?, val unified: Boolean, val merge: Set<String>, val withLocal: Boolean, val withoutServers: Boolean)
