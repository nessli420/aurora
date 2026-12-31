package com.aurora.music.ui.screens.player

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.TextUnit
import com.aurora.music.data.AppTypeface
import com.aurora.music.data.LyricsFont
import com.aurora.music.desktop.ui.LocalDesktopContainer
import com.aurora.music.ui.theme.auroraFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// no family means the app's own font
internal class LyricsFace(val family: FontFamily? = null, val own: Boolean = false) {
    // an own font looks the way its file does, without faked bold
    val weight = if (own) FontWeight.Normal else FontWeight.Bold
    // and keeps its own line height, since scripts like nastaliq need far more room
    fun lineHeight(usual: TextUnit) = if (own) TextUnit.Unspecified else usual

    @Composable
    fun style() = LocalTextStyle.current.run { copy(textDirection = TextDirection.Content, lineHeight = lineHeight(lineHeight)) }
}

private val AppFace = LyricsFace()
private val opened = ConcurrentHashMap<String, Pair<Long, LyricsFace>>()

// null when the file is no font this computer can open
internal fun openLyricsFace(file: File): LyricsFace? = runCatching {
    // from memory, so windows can still delete the file
    val face = FontMgr.default.makeFromData(Data.makeFromBytes(file.readBytes()))
    if (face?.variationAxes?.any { it.tag == "wght" } == true) face.makeClone(FontVariation("wght", 700f)) else face
}.getOrNull()?.let { LyricsFace(FontFamily(Typeface(it, "${file.path}/${file.lastModified()}")), own = true) }

private fun ownFace(file: File): LyricsFace? {
    val stamp = file.lastModified()
    opened[file.name]?.let { (seen, face) -> if (seen == stamp) return face }
    return openLyricsFace(file)?.also { opened[file.name] = stamp to it }
}

@Composable
internal fun lyricsFace(font: String): LyricsFace {
    val own = LyricsFont.ownFile(font) ?: return when (font) {
        LyricsFont.DM_SANS -> LyricsFace(auroraFontFamily(AppTypeface.DM_SANS))
        LyricsFont.PLUS_JAKARTA_SANS -> LyricsFace(auroraFontFamily(AppTypeface.PLUS_JAKARTA_SANS))
        LyricsFont.MANROPE -> LyricsFace(auroraFontFamily(AppTypeface.MANROPE))
        LyricsFont.SYSTEM -> LyricsFace(FontFamily.Default)
        LyricsFont.SERIF -> LyricsFace(FontFamily.Serif)
        else -> AppFace
    }
    val fonts = LocalDesktopContainer.current.lyricsFonts
    val names by fonts.names.collectAsState()
    val face by produceState(opened[own]?.second ?: AppFace, own, names) {
        value = withContext(Dispatchers.IO) { fonts.file(own)?.let(::ownFace) } ?: AppFace
    }
    return face
}

internal fun lyricsTextAlign(side: Float) = when (side) { 0f -> TextAlign.Left; 1f -> TextAlign.Right; else -> TextAlign.Center }
