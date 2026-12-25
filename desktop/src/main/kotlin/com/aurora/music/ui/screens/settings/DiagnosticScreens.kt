package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.aurora.music.R
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.diagnostics.DiagnosticLog
import com.aurora.music.localization.appString
import com.aurora.music.ui.diagnostics.DiagnosticLogsPage
import com.aurora.music.ui.diagnostics.DiagnosticRunPage
import com.aurora.music.ui.diagnostics.logLines
import com.aurora.music.ui.diagnostics.openLog
import com.aurora.music.ui.diagnostics.title
import com.aurora.music.util.AppLog
import com.aurora.music.util.writeAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

@Composable
fun DiagnosticRunScreen(contentPadding: PaddingValues, onBack: () -> Unit, confirm: (String) -> Unit) = Page(appString(R.string.diag_run_title), contentPadding, onBack) {
    item { DiagnosticRunPage(LocalDesktopContainer.current.diagnostics.recorder) { confirm(appString(R.string.diag_saved)) } }
}

@Composable
fun DiagnosticLogsScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpen: (String) -> Unit, confirm: (String) -> Unit) {
    val save = logSaver(confirm)
    Page(appString(R.string.diag_logs_title), contentPadding, onBack) {
        item { DiagnosticLogsPage(LocalDesktopContainer.current.diagnostics, { onOpen(it.name) }, save) }
    }
}

@Composable
fun DiagnosticLogScreen(contentPadding: PaddingValues, name: String, onBack: () -> Unit, confirm: (String) -> Unit) {
    val desk = LocalDesktopContainer.current.diagnostics
    val save = logSaver(confirm)
    val open = openLog(desk, name, onBack)
    Page(open?.log?.title().orEmpty(), contentPadding, onBack) { if (open != null) logLines(open, desk, save, null, onBack) }
}

@Composable
private fun Page(title: String, contentPadding: PaddingValues, onBack: () -> Unit, content: LazyListScope.() -> Unit) = Column(Modifier.fillMaxWidth()) {
    SettingsTopBar(title, onBack)
    SettingsList(contentPadding, content = content)
}

@Composable
private fun logSaver(confirm: (String) -> Unit): (DiagnosticLog) -> Unit {
    val desk = LocalDesktopContainer.current.diagnostics
    val scope = rememberCoroutineScope()
    return save@{ log ->
        val file = FilePickers.saveFile(appString(R.string.diag_save_file), log.name) ?: return@save
        scope.launch {
            val saved = try {
                withContext(Dispatchers.IO) { file.writeAtomically { out -> runBlocking { desk.logs.export(log, out) } } }
                true
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                AppLog.w("Diagnostics", "A log could not be saved", e)
                false
            }
            confirm(appString(if (saved) R.string.diag_exported else R.string.diag_not_saved))
        }
    }
}
