package com.aurora.music.ui.screens.settings

import androidx.compose.runtime.Composable
import com.aurora.music.R
import com.aurora.music.data.RackEqTextCodec
import com.aurora.music.desktop.ui.FilePickers
import com.aurora.music.localization.appString
import com.aurora.music.ui.correction.EqFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Lets somebody choose a file and reads it, null when nothing was chosen. */
@Composable
internal fun rememberEqFileReader(): suspend () -> EqFile? = {
    FilePickers.openFile(appString(R.string.text_open_eq_text_file_33f801), listOf("txt", "json", "cfg", "csv", "peq"))?.let { file ->
        withContext(Dispatchers.IO) {
            require(file.length() <= RackEqTextCodec.MAX_TEXT_BYTES) { appString(R.string.text_eq_text_must_be_256_kib_or_smaller_7631fb) }
            EqFile(RackEqTextCodec.text(file.readBytes()), file.name)
        }
    }
}

// asks where to save; null when nothing was chosen
internal suspend fun saveEqText(name: String, text: String): String? {
    val filename = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ' }.trim().take(60).ifBlank { "Aurora EQ" }
    val file = FilePickers.saveFile(appString(R.string.text_export_parametric_eq_text_39190f), "$filename.${if (text.trimStart().startsWith("{")) "json" else "txt"}") ?: return null
    return try {
        withContext(Dispatchers.IO) { file.writeText(text, Charsets.UTF_8) }
        appString(R.string.text_parametric_eq_text_exported_257cfa)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: Exception) { failure.message ?: appString(R.string.text_could_not_export_eq_text_27ecd7) }
}

internal fun eqNumber(value: Double): String = String.format(Locale.getDefault(), "%.2f", value)
internal fun eqDb(value: Double): String = String.format(Locale.getDefault(), appString(R.string.text_2f_db_3bd998), value)
internal fun eqFrequency(value: Double): String = if (value >= 1_000) appString(R.string.text_khz_dd177d, (eqNumber(value / 1_000))) else appString(R.string.text_hz_648ee5, (eqNumber(value)))
