package com.aurora.music.ui.screens.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.diagnostics.DiagnosticDesk
import com.aurora.music.diagnostics.DiagnosticLog
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.launchOrTell
import com.aurora.music.ui.diagnostics.DiagnosticLogsPage
import com.aurora.music.ui.diagnostics.DiagnosticRunPage
import com.aurora.music.ui.diagnostics.logLines
import com.aurora.music.ui.diagnostics.openLog
import com.aurora.music.ui.diagnostics.title
import com.aurora.music.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DiagnosticRunScreen(contentPadding: PaddingValues, onBack: () -> Unit, confirm: (String) -> Unit) = Page(appString(R.string.diag_run_title), contentPadding, onBack) {
    item { DiagnosticRunPage(diagnostics().recorder) { confirm(appString(R.string.diag_saved)) } }
}

@Composable
fun DiagnosticLogsScreen(contentPadding: PaddingValues, onBack: () -> Unit, onOpen: (String) -> Unit, confirm: (String) -> Unit) {
    val save = logSaver(confirm)
    Page(appString(R.string.diag_logs_title), contentPadding, onBack) {
        item { DiagnosticLogsPage(diagnostics(), { onOpen(it.name) }, save) }
    }
}

@Composable
fun DiagnosticLogScreen(contentPadding: PaddingValues, name: String, onBack: () -> Unit, confirm: (String) -> Unit) {
    val desk = diagnostics()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = logSaver(confirm)
    val open = openLog(desk, name, onBack)
    Page(open?.log?.title().orEmpty(), contentPadding, onBack) {
        if (open != null) logLines(open, desk, save, { log -> scope.launch { if (!context.shareLog(desk, log)) confirm(appString(R.string.diag_not_saved)) } }, onBack)
    }
}

@Composable
private fun diagnostics(): DiagnosticDesk = (LocalContext.current.applicationContext as AuroraApplication).container.diagnostics

@Composable
private fun Page(title: String, contentPadding: PaddingValues, onBack: () -> Unit, content: LazyListScope.() -> Unit) = Column(Modifier.fillMaxWidth()) {
    SettingsTopBar(title, onBack)
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp), content = content)
}

@Composable
private fun logSaver(confirm: (String) -> Unit): (DiagnosticLog) -> Unit {
    val desk = diagnostics()
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // the picker can outlive the app, so what it was opened for is kept by name
    var wanted by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch { confirm(appString(if (app.writeLog(desk, wanted, uri)) R.string.diag_exported else R.string.diag_not_saved)) }
    }
    return { log -> wanted = log.name; launcher.launchOrTell(app, log.name) }
}

private suspend fun Context.writeLog(desk: DiagnosticDesk, name: String?, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    try {
        val log = desk.logs.list().first { it.name == name }
        // "w" alone can leave the end of a longer file behind the new one
        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { desk.logs.export(log, it) }
        true
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        AppLog.w("Diagnostics", "A log could not be saved", e)
        // the picker has already made an empty document
        runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
        false
    }
}

private suspend fun Context.shareLog(desk: DiagnosticDesk, log: DiagnosticLog): Boolean = try {
    val file = File(cacheDir, "diagnostics/${log.name}")
    withContext(Dispatchers.IO) {
        // what was shared before has been read by now
        file.parentFile?.deleteRecursively()
        file.parentFile?.mkdirs()
        file.outputStream().use { desk.logs.export(log, it) }
    }
    val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, log.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(log.name, uri) }
    startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: CancellationException) { throw e } catch (e: Exception) {
    AppLog.w("Diagnostics", "A log could not be shared", e)
    false
}
