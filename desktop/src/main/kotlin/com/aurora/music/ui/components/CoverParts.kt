package com.aurora.music.ui.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.isPaperTheme
import com.aurora.music.ui.theme.paperClip

private val LineMinWidth = 320.dp
private val LineGap = 24.dp

// the shared pieces of the cover layout: bare artwork, plain text beside it, hairlines instead of boxes
@Composable
internal fun Modifier.coverHairline(start: Dp): Modifier {
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
    return drawBehind {
        val from = start.toPx()
        val tall = 1.dp.toPx()
        drawRect(line, Offset(if (layoutDirection == LayoutDirection.Rtl) 0f else from, size.height - tall), Size(size.width - from, tall))
    }
}

// the colour of a cover behind the top of a page, gone before the lists begin
@Composable
internal fun Modifier.coverWash(tint: Color): Modifier = if (isPaperTheme()) this else drawBehind {
    drawRect(Brush.verticalGradient(0f to tint.copy(alpha = tint.alpha * 0.55f), 0.5f to tint.copy(alpha = tint.alpha * 0.3f), 1f to tint.copy(alpha = 0f)))
}

@Composable
internal fun CoverTabs(modifier: Modifier = Modifier, tabs: @Composable RowScope.() -> Unit) =
    Row(modifier.chipScroll(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically, content = tabs)

@Composable
internal fun CoverTab(label: String, selected: Boolean, onHold: (() -> Unit)? = null, onClick: () -> Unit) = HoldTip(onHold) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill by animateColorAsState(colors.onSurface.copy(alpha = if (selected) 0.12f else if (hovered) 0.06f else 0f), Motion.state(), label = "coverTab")
    val ink by animateColorAsState(if (selected || hovered) colors.onSurface else colors.onSurfaceVariant, Motion.state(), label = "coverTabInk")
    Box(
        Modifier.height(36.dp).paperClip(CircleShape).background(fill).semantics { this.selected = selected }
            .combinedClickable(interaction, LocalIndication.current, role = Role.Tab, onLongClick = onHold, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 1) }
}

// an icon on the page itself, with a round shade under the pointer
@Composable
internal fun CoverIcon(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) = Icon(icon, label, tint = tint,
    modifier = modifier.size(40.dp).paperClip(CircleShape).clickable(role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).padding(8.dp))

// how many lines the columns of a page this wide show at once
internal fun coverLines(width: Dp, rows: Int, count: Int): Int = minOf(count, lineColumns(width) * (if (lineColumns(width) == 1) rows + 2 else rows))

private fun lineColumns(width: Dp): Int = ((width + LineGap) / (LineMinWidth + LineGap)).toInt().coerceIn(1, 4)

// rows in as many columns as fit, read downwards like a chart
@Composable
internal fun CoverLines(count: Int, modifier: Modifier = Modifier, line: @Composable (index: Int, last: Boolean) -> Unit) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val columns = lineColumns(maxWidth).coerceAtMost(count.coerceAtLeast(1))
    val rows = (count + columns - 1) / columns
    Row(horizontalArrangement = Arrangement.spacedBy(LineGap)) {
        repeat(columns) { column ->
            Column(Modifier.weight(1f)) {
                for (i in column * rows until minOf(count, (column + 1) * rows)) line(i, i == minOf(count, (column + 1) * rows) - 1)
            }
        }
    }
}

@Composable
internal fun CoverLine(
    title: String, subtitle: String, modifier: Modifier = Modifier, last: Boolean = false, art: String = "", accent: Color = Color.Unspecified, menuFor: CollectionItem? = null,
    lead: (@Composable (Modifier) -> Unit)? = null, trailing: (@Composable (hovered: Boolean) -> Unit)? = null, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val inset = 8.dp
    Row(
        modifier.fillMaxWidth().then(if (last) Modifier else Modifier.coverHairline(inset + 60.dp)).padding(vertical = 2.dp).paperClip(RoundedCornerShape(10.dp))
            .background(colors.onSurface.copy(alpha = if (hovered) 0.06f else 0f)).collectionMenu(menuFor)
            .clickable(interaction, LocalIndication.current, role = Role.Button, onClick = onClick).pointerHoverIcon(PointerIcon.Hand).coverHover(art)
            .height(PageMetrics.SongRowHeight).padding(horizontal = inset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val square = Modifier.size(48.dp)
        if (lead != null) lead(square) else Artwork(art, accent, square, corner = 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke(hovered)
    }
}
