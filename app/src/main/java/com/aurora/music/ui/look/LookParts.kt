package com.aurora.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.layout.VerticalAlignmentLine
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.theme.Motion
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.paperSquare

// what every layout but classic builds its settings from, in both apps

// goes under the text when that would keep less than [least] or break a word
@Composable
internal fun SideOrUnder(modifier: Modifier = Modifier, least: Dp = 160.dp, gap: Dp = 12.dp, hang: Dp = 0.dp, text: @Composable () -> Unit, side: @Composable () -> Unit) {
    Layout(contents = listOf(text, side), modifier = modifier.fillMaxWidth()) { (texts, sides), constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val end = sides.firstOrNull()?.measure(loose)?.takeIf { it.width > 0 }
        val measurable = texts.first()
        val room = if (end == null) width else width - end.width - gap.roundToPx()
        val under = end != null && end.width > 48.dp.roundToPx() && room < maxOf(minOf(measurable.maxIntrinsicWidth(constraints.maxHeight), least.roundToPx()), measurable.minIntrinsicWidth(constraints.maxHeight))
        val words = measurable.measure(loose.copy(maxWidth = if (under) width else room))
        val height = constraints.constrainHeight(if (under) words.height + end!!.height else maxOf(words.height, end?.height ?: 0))
        layout(width, height) {
            words.placeRelative(0, if (under) 0 else (height - words.height) / 2)
            end?.placeRelative(if (under) -hang.roundToPx() else width - end.width, if (under) words.height else (height - end.height) / 2)
        }
    }
}

// the least a row's words keep beside its switch or value; large words need more
@Composable
@ReadOnlyComposable
internal fun rowLeast(): Dp = maxOf(160.dp, 120.dp * LocalDensity.current.fontScale)

// a title that gets a little smaller before a word of it breaks in two
@Composable
internal fun WholeWords(text: String, style: TextStyle, modifier: Modifier = Modifier, fontWeight: FontWeight? = null, maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip) {
    var size by remember(text, style) { mutableFloatStateOf(1f) }
    var width by remember(text, style) { mutableIntStateOf(0) }
    Text(text, modifier, style = if (size == 1f) style else style.copy(fontSize = style.fontSize * size, lineHeight = if (style.lineHeight.isSp) style.lineHeight * size else style.lineHeight), fontWeight = fontWeight, maxLines = maxLines, overflow = overflow, onTextLayout = { laid ->
        val room = laid.layoutInput.constraints.maxWidth
        if (room > width) { width = room; size = 1f }
        val broken = (0 until laid.lineCount - 1).any { line ->
            val end = laid.getLineEnd(line)
            // chinese, japanese and korean break anywhere
            end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end - 1].code < 0x2E80 && (text[end].isLetterOrDigit() || text[end] == '-')
        }
        if (broken && size > 0.65f && style.fontSize.value * (size - 0.05f) >= 11f) size -= 0.05f
    })
}

// choices side by side in equal parts, or one under the other when a name wouldn't fit
@Composable
internal fun EvenOrStacked(modifier: Modifier = Modifier, gap: Dp = 0.dp, content: @Composable () -> Unit) = Layout(content, modifier.fillMaxWidth()) { parts, limits ->
    val space = gap.roundToPx()
    val each = (limits.maxWidth - space * (parts.size - 1).coerceAtLeast(0)) / parts.size.coerceAtLeast(1)
    val stacked = parts.any { it.maxIntrinsicWidth(Constraints.Infinity) > each }
    val width = if (stacked) limits.maxWidth else each
    val tall = if (stacked) 0 else parts.maxOfOrNull { it.minIntrinsicHeight(width) } ?: 0
    val placed = parts.map { it.measure(Constraints(width, width, tall)) }
    layout(limits.maxWidth, if (stacked) placed.sumOf { it.height } + space * (placed.size - 1) else placed.maxOfOrNull { it.height } ?: 0) {
        var at = 0
        placed.forEach { part -> if (stacked) { part.placeRelative(0, at); at += part.height + space } else { part.placeRelative(at, 0); at += width + space } }
    }
}

// the space beside a page's rows, where the page doesn't take it from the layout
val LocalLookSide = compositionLocalOf<Dp?> { null }

@Composable
@ReadOnlyComposable
internal fun lookSide(): Dp = LocalLookSide.current ?: pageSide(16.dp)

private val LocalInLookGroup = compositionLocalOf { false }

// the margin of what a settings page writes beside its rows
@Composable
@ReadOnlyComposable
internal fun settingsSide(): Dp = if (look() == PageLayout.CLASSIC) 20.dp else if (LocalInLookGroup.current) 16.dp else lookSide()

// set on the first page of the settings, which console lays out as a grid of cells and drift as an index of large words
val LocalSettingsIndex = compositionLocalOf { false }

// the narrowest cell of the console settings grid
val LocalCellWidth = compositionLocalOf { 165.dp }

@Composable
internal fun LookSectionTitle(title: String, modifier: Modifier = Modifier) {
    val side = lookSide()
    val type = MaterialTheme.typography
    if (look() == PageLayout.CONSOLE) return Eyebrow(title, MaterialTheme.colorScheme.onSurfaceVariant,
        modifier.padding(start = side + 2.dp, end = side, top = 20.dp, bottom = 6.dp).semantics { heading() })
    val drift = look() == PageLayout.DRIFT
    // the index has the large words itself
    if (drift && LocalSettingsIndex.current) return Text(title, style = type.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = side, end = side, top = 32.dp, bottom = 4.dp).semantics { heading() })
    Text(title, style = if (drift) type.headlineMedium else type.titleLarge,
        modifier = modifier.padding(start = side, end = side, top = if (drift) 34.dp else 28.dp, bottom = if (look() == PageLayout.SPOTLIGHT) 8.dp else 4.dp).semantics { heading() })
}

// a panel in spotlight and console; the others only list their rows
@Composable
internal fun LookGroup(content: @Composable ColumnScope.() -> Unit) {
    if (LocalSettingsIndex.current && look() == PageLayout.CONSOLE) return CellGrid(Modifier.fillMaxWidth().padding(horizontal = lookSide(), vertical = 2.dp)) { CellScope.content() }
    val boxed = look().let { it == PageLayout.SPOTLIGHT || it == PageLayout.CONSOLE }
    CompositionLocalProvider(LocalInLookGroup provides boxed) {
        Column(if (boxed) Modifier.fillMaxWidth().padding(horizontal = lookSide(), vertical = 2.dp).lookPanel().padding(vertical = if (look() == PageLayout.SPOTLIGHT) 6.dp else 0.dp) else Modifier.fillMaxWidth()) { content() }
    }
}

// spotlight has no lines between its rows
@Composable
internal fun LookDivider() {
    if (look() == PageLayout.SPOTLIGHT || LocalSettingsIndex.current && look() != PageLayout.COVER) return
    Box(Modifier.fillMaxWidth().padding(horizontal = if (LocalInLookGroup.current) 0.dp else lookSide()).height(1.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)))
}

// console frames what stands outside a group as well; the rest keeps it on the page
@Composable
internal fun LookCell(modifier: Modifier = Modifier, vertical: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) {
    val grouped = LocalInLookGroup.current
    if (look() == PageLayout.CONSOLE && !grouped) Column(modifier.fillMaxWidth().padding(horizontal = lookSide(), vertical = 4.dp).lookPanel().padding(horizontal = 14.dp, vertical = vertical + 2.dp), content = content)
    else Column(modifier.fillMaxWidth().padding(horizontal = if (grouped) 16.dp else lookSide(), vertical = vertical), content = content)
}

@Composable
internal fun LookSettingRow(
    icon: ImageVector?, title: String, subtitle: String?, onClick: (() -> Unit)?, selected: Boolean = false, subtitleColor: Color = Color.Unspecified,
    leading: (@Composable () -> Unit)? = null, trailing: @Composable () -> Unit,
) {
    val look = look()
    if (LocalSettingsIndex.current && look == PageLayout.CONSOLE) return SettingCell(icon, title, subtitle, onClick, selected, leading, trailing)
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val console = look == PageLayout.CONSOLE
    val words = LocalSettingsIndex.current && look == PageLayout.DRIFT
    val grouped = LocalInLookGroup.current
    val inverse = selected && look == PageLayout.SPOTLIGHT
    val framed = console && !grouped
    val side = lookSide()
    // a press reaches a little past the text, up to the page's edge
    val reach = if (grouped) 0.dp else if (framed) side else (side - 12.dp).coerceAtLeast(0.dp)
    val inner = when { framed -> 14.dp; grouped && console -> 14.dp; grouped -> 16.dp; else -> side - reach }
    val mark = colors.primary
    CompositionLocalProvider(LocalContentColor provides if (inverse) colors.inverseOnSurface else LocalContentColor.current) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = reach, vertical = if (framed) 4.dp else 0.dp)
                .then(if (framed) Modifier.lookPanel() else if (grouped) Modifier else Modifier.paperClip(if (look == PageLayout.SPOTLIGHT) CircleShape else MaterialTheme.shapes.small))
                .background(when { !selected || look == PageLayout.DRIFT -> Color.Transparent; inverse -> colors.inverseSurface; else -> colors.onSurface.copy(alpha = 0.1f) })
                .then(if (selected && (console || look == PageLayout.DRIFT)) Modifier.drawBehind {
                    drawRect(mark, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - 3.dp.toPx() else 0f, if (console) 0f else size.height * 0.25f), Size(3.dp.toPx(), if (console) size.height else size.height * 0.5f))
                } else Modifier)
                .then(if (onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onClick) else Modifier)
                .heightIn(min = when (look) { PageLayout.DRIFT -> 64.dp; PageLayout.SPOTLIGHT -> 60.dp; else -> 56.dp }).padding(horizontal = inner, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(14.dp))
            } else if (icon != null && !words) {
                Icon(icon, null, Modifier.size(when (look) { PageLayout.CONSOLE -> 20.dp; PageLayout.COVER -> 24.dp; else -> 22.dp }), tint = when {
                    inverse -> colors.inverseOnSurface
                    look == PageLayout.COVER -> colors.onSurface
                    look == PageLayout.DRIFT -> colors.onSurfaceVariant
                    else -> colors.primary
                })
                Spacer(Modifier.width(if (console) 14.dp else 16.dp))
            }
            SideOrUnder(Modifier.weight(1f), rowLeast(), 0.dp, 12.dp, text = { Column {
                WholeWords(title, style = if (words) type.headlineMedium else when (look) { PageLayout.COVER -> type.bodyLarge; PageLayout.DRIFT -> type.titleMedium; else -> type.titleSmall })
                if (subtitle != null) Text(subtitle, style = type.bodySmall, color = if (inverse) colors.inverseOnSurface.copy(alpha = 0.8f) else if (subtitleColor == Color.Unspecified) colors.onSurfaceVariant else subtitleColor)
            } }, side = { Row(verticalAlignment = Alignment.CenterVertically) { trailing() } })
        }
    }
}

// a group's rows are written for a column, whose weights and alignments mean nothing in the grid
private object CellScope : ColumnScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Horizontal): Modifier = this
    override fun Modifier.alignBy(alignmentLine: VerticalAlignmentLine): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (Measured) -> Int): Modifier = this
}

// up to three equal columns, a short last row fills the width
@Composable
private fun CellGrid(modifier: Modifier, least: Dp = LocalCellWidth.current, content: @Composable () -> Unit) = Layout(content, modifier) { cells, limits ->
    val gap = 8.dp.roundToPx()
    // large text gets fewer, wider cells
    val columns = (limits.maxWidth / (least * fontScale).toPx()).toInt().coerceIn(1, 3)
    val width = (limits.maxWidth - gap * (columns - 1)) / columns
    val rows = cells.chunked(columns).map { row ->
        val each = if (row.size == columns) width else (limits.maxWidth - gap * (row.size - 1)) / row.size
        val height = row.maxOf { it.maxIntrinsicHeight(each) }
        row.map { it.measure(Constraints.fixed(each, height)) }
    }
    layout(limits.maxWidth, rows.sumOf { it.first().height } + gap * (rows.size - 1).coerceAtLeast(0)) {
        var y = 0
        rows.forEach { row ->
            row.forEachIndexed { i, cell -> cell.placeRelative(i * (cell.width + gap), y) }
            y += row.first().height + gap
        }
    }
}

@Composable
private fun SettingCell(icon: ImageVector?, title: String, subtitle: String?, onClick: (() -> Unit)?, selected: Boolean, leading: (@Composable () -> Unit)?, trailing: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(Modifier.lookPanel().then(if (selected) Modifier.background(colors.onSurface.copy(alpha = 0.1f)) else Modifier)
        .then(if (onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(onClick = onClick) else Modifier).padding(12.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) leading() else if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
            Spacer(Modifier.weight(1f))
            trailing()
        }
        Spacer(Modifier.height(10.dp))
        Text(title, style = type.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) Text(subtitle, style = type.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// the name of a slider or a choice, which reads like the title of a row
@Composable
internal fun lookLabelStyle() = MaterialTheme.typography.run { when (look()) { PageLayout.COVER -> bodyLarge; PageLayout.DRIFT -> titleMedium; else -> titleSmall } }

@Composable
internal fun LookSegments(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val look = look()
    if (look == PageLayout.DRIFT) return DriftSegments(options, selected, modifier, onSelect)
    val colors = MaterialTheme.colorScheme
    val spotlight = look == PageLayout.SPOTLIGHT
    val console = look == PageLayout.CONSOLE
    val picked = when (look) {
        PageLayout.SPOTLIGHT -> colors.inverseSurface
        PageLayout.CONSOLE -> colors.onSurface.copy(alpha = 0.12f)
        else -> if (colors.surface.luminance() > 0.5f) Color.White else lerp(colors.surface, colors.onSurface, 0.26f)
    }
    val mark = colors.primary
    val shape = paperSquare(if (spotlight) RoundedCornerShape(25.dp) else MaterialTheme.shapes.small)
    EvenOrStacked(modifier.paperClip(shape).background(colors.onSurface.copy(alpha = if (console) 0.05f else 0.08f)).padding(if (spotlight) 4.dp else 3.dp)) {
        options.forEachIndexed { i, option ->
            val active = i == selected
            val on by animateFloatAsState(if (active) 1f else 0f, Motion.state(), label = "lookSegment")
            val ink by animateColorAsState(if (!active) colors.onSurfaceVariant else if (spotlight) colors.inverseOnSurface else colors.onSurface, Motion.state(), label = "lookSegmentInk")
            // a press and the focus are drawn in it too
            CompositionLocalProvider(LocalContentColor provides ink) { Box(
                Modifier.paperClip(if (spotlight) CircleShape else RoundedCornerShape(if (console) 6.dp else 9.dp)).background(picked.copy(alpha = picked.alpha * on))
                    .then(if (console) Modifier.drawBehind { drawRect(mark, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()), alpha = on) } else Modifier)
                    .pointerHoverIcon(PointerIcon.Hand).selectable(active, role = Role.Tab) { onSelect(i) }.heightIn(min = 42.dp).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                // five names side by side need the smaller label on a phone
                Text(option, style = if (options.size > 4) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } }
        }
    }
}

// words with a line under the chosen one
@Composable
private fun DriftSegments(options: List<String>, selected: Int, modifier: Modifier, onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        options.forEachIndexed { i, option ->
            val on by animateFloatAsState(if (i == selected) 1f else 0f, Motion.state(), label = "driftSegment")
            Box(
                Modifier.drawBehind { drawRect(colors.primary, Offset(0f, size.height - 6.dp.toPx()), Size(size.width, 3.dp.toPx()), alpha = on) }
                    .pointerHoverIcon(PointerIcon.Hand).selectable(i == selected, role = Role.Tab) { onSelect(i) }.heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) { Text(option, style = MaterialTheme.typography.titleSmall, color = lerp(colors.onSurfaceVariant, colors.onSurface, on), maxLines = 1) }
        }
    }
}
