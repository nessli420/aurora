package com.aurora.music.ui.screens.settings

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurora.music.AuroraApplication
import com.aurora.music.R
import com.aurora.music.data.LyricsAlign
import com.aurora.music.data.LyricsFont
import com.aurora.music.data.UiPrefs
import com.aurora.music.data.joinsLetters
import com.aurora.music.data.lyricsSide
import com.aurora.music.data.readsRightToLeft
import com.aurora.music.localization.appString
import com.aurora.music.ui.components.launchOrTell
import com.aurora.music.ui.components.settingsSide
import com.aurora.music.ui.screens.player.lyricsFace
import com.aurora.music.ui.screens.player.lyricsTextAlign
import com.aurora.music.ui.screens.player.openLyricsFace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LyricsLookSettings(prefs: UiPrefs) {
    val context = LocalContext.current
    val container = (context.applicationContext as AuroraApplication).container
    val store = container.settingsStore
    val fonts = container.lyricsFonts
    val own by fonts.names.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            // leaving the page doesn't stop it halfway
            val added = withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
                    context.contentResolver.openInputStream(uri)?.use { fonts.add(name, it) { file -> openLyricsFace(file) != null } }
                }.getOrNull()?.also { store.setLyricsFont(LyricsFont.own(it)) }
            }
            failed = added == null
        }
    }
    // a font whose file is gone falls back to the app's
    val gone = LyricsFont.ownFile(prefs.lyricsFont)?.let { it !in own } == true
    val chosen = if (gone) LyricsFont.APP else prefs.lyricsFont
    fun choose(font: String) { failed = false; scope.launch { store.setLyricsFont(font) } }
    Column {
        LyricsPreview(prefs.lyricsAlign, chosen)
        SegmentedRow(appString(R.string.lyrics_align), listOf(appString(R.string.text_automatic_ac9041), appString(R.string.lyrics_align_left),
            appString(R.string.lyrics_align_center), appString(R.string.lyrics_align_right)), prefs.lyricsAlign) { scope.launch { store.setLyricsAlign(it) } }
        if (prefs.lyricsAlign == LyricsAlign.AUTO) Text(appString(R.string.lyrics_align_auto_desc), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = settingsSide(), end = settingsSide(), top = 4.dp, bottom = 8.dp))
        Text(appString(R.string.typeface_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = settingsSide(), vertical = 10.dp))
        SettingsGroup {
            Column(Modifier.selectableGroup()) {
                FontRow(appString(R.string.lyrics_font_app), LyricsFont.APP, chosen, ::choose)
                FontRow("DM Sans", LyricsFont.DM_SANS, chosen, ::choose)
                FontRow("Plus Jakarta Sans", LyricsFont.PLUS_JAKARTA_SANS, chosen, ::choose)
                FontRow("Manrope", LyricsFont.MANROPE, chosen, ::choose)
                FontRow(appString(R.string.text_system_bc0792), LyricsFont.SYSTEM, chosen, ::choose)
                FontRow("Serif", LyricsFont.SERIF, chosen, ::choose)
                own.forEach { file ->
                    FontRow(file.substringBeforeLast('.'), LyricsFont.own(file), chosen, ::choose) {
                        if (chosen == LyricsFont.own(file)) choose(LyricsFont.APP)
                        scope.launch(Dispatchers.IO) { fonts.remove(file) }
                    }
                }
            }
            SettingsNavRow(Icons.Filled.Add, appString(R.string.lyrics_font_add),
                appString(if (failed) R.string.lyrics_font_failed else R.string.lyrics_font_add_desc)) { pick.launchOrTell(context, arrayOf("*/*")) }
        }
    }
}

@Composable
private fun FontRow(label: String, font: String, chosen: String, onChoose: (String) -> Unit, onRemove: (() -> Unit)? = null) {
    val face = lyricsFace(font)
    val style = MaterialTheme.typography.titleMedium
    Row(
        Modifier.fillMaxWidth().selectable(selected = font == chosen, role = Role.RadioButton, onClick = { onChoose(font) })
            .padding(horizontal = settingsSide(), vertical = if (onRemove == null) 14.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), style = style, fontFamily = face.family ?: style.fontFamily, fontWeight = face.weight,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onRemove != null) IconButton(onRemove) {
            Icon(Icons.Filled.Close, appString(R.string.text_remove_e96390) + " " + label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = font == chosen, onClick = null)
    }
}

// three made-up lines on the dark ground the lyrics page has in every theme
@Composable
private fun LyricsPreview(align: Int, font: String) {
    val lines = appString(R.string.lyrics_look_sample).filterNot { it == '\u2067' || it == '\u2069' }.lines()
    val side = lyricsSide(align, readsRightToLeft(lines))
    val face = lyricsFace(font)
    val tone = MaterialTheme.colorScheme.primary
    Column(
        Modifier.padding(horizontal = settingsSide(), vertical = 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.large)
            .background(Brush.linearGradient(listOf(lerp(tone, Color.Black, .62f), Color(0xFF17191D))))
            .clearAndSetSemantics {}.padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        lines.forEachIndexed { index, line ->
            Text(line, Modifier.fillMaxWidth(), color = Color.White.copy(alpha = if (index == 1) 1f else .45f), fontSize = 22.sp, lineHeight = face.lineHeight(29.sp),
                fontFamily = face.family, fontWeight = face.weight, letterSpacing = if (joinsLetters(line)) 0.sp else (-.5).sp,
                textAlign = lyricsTextAlign(side), style = face.style())
        }
    }
}
