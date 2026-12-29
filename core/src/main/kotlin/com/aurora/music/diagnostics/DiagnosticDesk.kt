package com.aurora.music.diagnostics

import com.aurora.music.data.DownloadState
import com.aurora.music.data.MusicBrainzAccount
import com.aurora.music.data.ServerType
import com.aurora.music.data.Session
import com.aurora.music.data.SettingsStore
import com.aurora.music.data.SignalPath
import com.aurora.music.util.AppLog
import com.aurora.music.util.FileLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/** Everything the diagnostics pages work with, put together the same way in both apps. */
class DiagnosticDesk(
    dir: File,
    appLog: FileLog,
    scope: CoroutineScope,
    private val settings: SettingsStore,
    private val facts: suspend () -> List<String>,
) {
    /** Watchers for as long as a recording runs; the player adds its own once it is there. */
    val probes = CopyOnWriteArrayList(listOf(DiagnosticProbes.settings(settings.diagnosticValues)))
    val recorder = DiagnosticRecorder(dir, scope, facts = { facts() + sources() }, hidden = ::accounts, probes = { probes })
    val logs = DiagnosticLogs(dir, appLog, ::accounts)

    private suspend fun sources() = listOf(
        "accounts: " + settings.savedSessions.first().groupingBy { it.typeLabel }.eachCount().entries.joinToString { (type, count) -> if (count > 1) "$count × $type" else type }.ifEmpty { "none" },
        "in use: " + (settings.session.first()?.let { it.typeLabel + if (it.isGuest) " without an account" else "" } ?: "none"))

    private suspend fun accounts(): List<String> = ((settings.savedSessions.first() + listOfNotNull(settings.session.first())).flatMap(::privateIn) +
        privateIn(settings.musicBrainz.first(), settings.musicBrainzKeys.first())).distinct()

    companion object {
        internal fun privateIn(session: Session): List<String> {
            if (session.type == ServerType.LOCAL) return emptyList()
            val host = runCatching { URI(session.server.let { if ("://" in it) it else "http://$it" }).host }.getOrNull()
            return listOfNotNull(host?.takeIf { '.' in it && PrivateText.knownHost(it) == null }, session.username.takeUnless { session.isGuest || it.equals(session.typeLabel, ignoreCase = true) },
                session.userId, session.token.takeIf { it.length >= 6 }, session.salt.takeIf { it.length >= 6 }, session.clientToken.takeIf { it.length >= 6 })
        }

        internal fun privateIn(account: MusicBrainzAccount, keys: Pair<String, String>): List<String> =
            listOf(account.username.orEmpty(), account.token, account.refreshToken, keys.first, keys.second).filter { it.isNotEmpty() }

        /** What both apps watch besides their player. */
        fun shared(offline: Flow<Boolean>, messages: Flow<String>, downloads: Flow<Map<String, DownloadState>>, signalPath: (() -> SignalPath)? = null) = listOfNotNull(
            DiagnosticProbes.changes(DiagnosticArea.NETWORK, offline) { if (it) "Aurora is offline" else "Aurora is online" },
            DiagnosticProbe(DiagnosticArea.APP) { messages.collect { message -> Diagnostics.note(DiagnosticArea.APP) { "told: ${AppLog.name(message)}" } } },
            DiagnosticProbes.changes(DiagnosticArea.LIBRARY, downloads) { states ->
                fun count(which: (DownloadState) -> Boolean) = states.values.count(which)
                "downloads: ${count { it == DownloadState.Queued }} waiting, ${count { it is DownloadState.Downloading }} running, ${count { it == DownloadState.Failed }} failed, ${count { it == DownloadState.Done }} done"
            },
            signalPath?.let(DiagnosticProbes::signalPath),
        )
    }
}
