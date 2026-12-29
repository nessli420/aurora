package com.aurora.music.ui.components

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout
import com.aurora.music.data.ThemeStyle
import com.aurora.music.model.Song
import com.aurora.music.ui.playing.PlayingBars
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.paperSquare
import com.aurora.music.ui.theme.songLook

// what a song's row is made of in the chosen style
internal class SongLook(val inset: Dp, val art: Dp, val corner: Dp, val height: Dp, val shape: Shape, val title: TextStyle, val artist: TextStyle, val line: Boolean, val time: Boolean)

@Composable
internal fun songRowLook(look: Int = songLook()): SongLook {
    val type = MaterialTheme.typography
    val aurora = LocalUiPrefs.current.themeStyle == ThemeStyle.AURORA
    fun TextStyle.bold(weight: FontWeight) = copy(fontWeight = weight)
    return when (look) {
        PageLayout.SPOTLIGHT -> SongLook(12.dp, 52.dp, 12.dp, 64.dp, if (aurora) RoundedCornerShape(18.dp) else MaterialTheme.shapes.medium, type.titleSmall.bold(FontWeight.Bold), type.bodySmall, line = false, time = true)
        PageLayout.CONSOLE -> SongLook(8.dp, 44.dp, 6.dp, 56.dp, RectangleShape, type.titleSmall.bold(FontWeight.SemiBold), type.bodySmall, line = true, time = true)
        PageLayout.DRIFT -> SongLook(16.dp, 56.dp, 14.dp, 72.dp, if (aurora) RoundedCornerShape(18.dp) else MaterialTheme.shapes.medium, type.titleMedium.bold(FontWeight.Bold), type.bodyMedium, line = false, time = false)
        PageLayout.COVER -> SongLook(12.dp, 48.dp, 8.dp, 60.dp, RectangleShape, type.bodyLarge, type.bodyMedium, line = true, time = false)
        else -> SongLook(8.dp, 52.dp, 10.dp, 0.dp, if (aurora) RoundedCornerShape(14.dp) else MaterialTheme.shapes.small, type.titleSmall.bold(FontWeight.Medium), type.bodySmall, line = false, time = true)
    }
}

@Composable
@ReadOnlyComposable
internal fun songInset(): Dp = when (songLook()) { PageLayout.SPOTLIGHT, PageLayout.COVER -> 12.dp; PageLayout.DRIFT -> 16.dp; else -> 8.dp }

// the space beside a row that puts its content on the page's margin, whichever style the page has
@Composable
@ReadOnlyComposable
internal fun songEdge(side: Dp = pageSide(16.dp)): Dp = (side - songInset()).coerceAtLeast(0.dp)

// the count in front of an album's songs: 01 in console, large in drift
@Composable
internal fun TrackNumber(number: Int, playing: Boolean) {
    val look = songLook()
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    Box(Modifier.widthIn(min = if (look == PageLayout.DRIFT) 48.dp else if (look == PageLayout.CONSOLE) 36.dp else 40.dp).padding(end = 8.dp), contentAlignment = Alignment.CenterStart) {
        if (playing) PlayingBars(colors.primary, Modifier.size(if (look == PageLayout.DRIFT) 24.dp else 18.dp), animated = true)
        else Text(if (look == PageLayout.CONSOLE) number.toString().padStart(2, '0') else number.toString(), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible, color = colors.onSurfaceVariant, style = when (look) {
            PageLayout.DRIFT -> (if (number > 999) type.titleMedium else type.headlineMedium).copy(fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum")
            PageLayout.CONSOLE -> type.labelLarge.copy(fontFeatureSettings = "tnum")
            PageLayout.SPOTLIGHT -> type.titleMedium.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
            else -> type.bodyLarge.copy(fontFeatureSettings = "tnum")
        })
    }
}

// the file format in a small frame, where the source tells it
@Composable
internal fun SongFormat(song: Song) {
    val colors = MaterialTheme.colorScheme
    Text(song.suffix.uppercase().take(5), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1,
        modifier = Modifier.border(1.dp, colors.outlineVariant, paperSquare(RoundedCornerShape(4.dp))).padding(horizontal = 5.dp, vertical = 1.dp))
}

// console marks the song that plays with a bar on its edge
@Composable
internal fun Modifier.playingEdge(on: Boolean): Modifier {
    if (!on) return this
    val color: Color = MaterialTheme.colorScheme.primary
    return drawBehind {
        drawRect(color.copy(alpha = 0.1f))
        drawRect(color, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - 3.dp.toPx() else 0f, 0f), Size(3.dp.toPx(), size.height))
    }
}
