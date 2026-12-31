package com.aurora.music.ui.screens.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.aurora.music.R
import com.aurora.music.data.RackEqTextCodec
import com.aurora.music.localization.appString
import com.aurora.music.ui.correction.EqFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

private class EqFilePicker { var answer: CompletableDeferred<Uri?>? = null }

/** Lets somebody choose a file and reads it, null when nothing was chosen. */
@Composable
internal fun rememberEqFileReader(): suspend () -> EqFile? {
    val context = LocalContext.current
    val picker = remember { EqFilePicker() }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> picker.answer?.complete(uri) }
    return {
        val answer = CompletableDeferred<Uri?>()
        picker.answer = answer
        runCatching { launcher.launch(arrayOf("text/*", "application/json", "application/octet-stream")) }
            .onFailure { error(appString(R.string.text_no_file_picker_is_available_fb12a4)) }
        answer.await()?.let { uri -> withContext(Dispatchers.IO) { readEqFile(context, uri) } }
    }
}

private fun readEqFile(context: Context, uri: Uri): EqFile {
    val name = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= RackEqTextCodec.MAX_TEXT_BYTES) { appString(R.string.text_eq_text_must_be_256_kib_or_smaller_7631fb) }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: error(appString(R.string.text_could_not_open_the_selected_file_d412e6))
    return EqFile(RackEqTextCodec.text(bytes), name)
}

// asks where to save; [message] tells how it went
@Composable
internal fun rememberEqTextSaver(message: suspend (String) -> Unit): (name: String, text: String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // the picker can outlast this page
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pending
        pending = null
        if (uri != null && text != null) scope.launch {
            message(try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: error(appString(R.string.text_could_not_open_the_selected_location_988ef0))
                    output.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                appString(R.string.text_parametric_eq_text_exported_257cfa)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { failure.message ?: appString(R.string.text_could_not_export_eq_text_27ecd7) })
        }
    }
    return { name, text ->
        pending = text
        val filename = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ' }.trim().take(60).ifBlank { "Aurora EQ" }
        runCatching { launcher.launch("$filename.${if (text.trimStart().startsWith("{")) "json" else "txt"}") }.onFailure {
            pending = null
            scope.launch { message(appString(R.string.text_no_document_picker_is_available_a8fedf)) }
        }
    }
}

internal fun eqNumber(value: Double): String = String.format(Locale.getDefault(), "%.2f", value)
internal fun eqDb(value: Double): String = String.format(Locale.getDefault(), appString(R.string.text_2f_db_3bd998), value)
internal fun eqFrequency(value: Double): String = if (value >= 1_000) appString(R.string.text_khz_dd177d, (eqNumber(value / 1_000))) else appString(R.string.text_hz_648ee5, (eqNumber(value)))
