package com.aurora.music.ui.components

import androidx.compose.foundation.border
import com.aurora.music.ui.theme.restyledLook
import com.aurora.music.data.PageLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import com.aurora.music.ui.theme.Motion
import com.aurora.music.util.MotionTokens
import androidx.compose.foundation.background
import com.aurora.music.ui.theme.paperClip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.LocalPlatformContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.aurora.music.R
import com.aurora.music.data.ThemeStyle
import com.aurora.music.localization.appString
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.cornerDp
import com.aurora.music.ui.theme.auroraBackdrop

val LocalCoverHover = staticCompositionLocalOf { mutableStateOf<String?>(null) }

// the hovered cover lends its colour to the app accent (see AuroraRoot)
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.coverHover(url: String): Modifier {
    if (url.isBlank()) return this
    val hover = LocalCoverHover.current
    DisposableEffect(hover, url) { onDispose { if (hover.value == url) hover.value = null } }
    return onPointerEvent(PointerEventType.Enter) { hover.value = url }
        .onPointerEvent(PointerEventType.Exit) { if (hover.value == url) hover.value = null }
}

// how round a cover is in each theme
@Composable
internal fun coverCorner(corner: Dp): Dp = LocalUiPrefs.current.let { ui ->
    when {
        corner == 0.dp -> corner
        ui.themeStyle == ThemeStyle.AURORA -> cornerDp(ui.cornerStyle, corner)
        ui.themeStyle == ThemeStyle.PAPER -> 0.dp
        corner >= 22.dp -> corner
        ui.themeStyle == ThemeStyle.LIGHTS -> cornerDp(ui.cornerStyle, (corner / 2).coerceIn(4.dp, 10.dp))
        ui.themeStyle == ThemeStyle.RETRO -> 2.dp
        ui.themeStyle == ThemeStyle.AERO -> 5.dp
        else -> 18.dp
    }
}

@Composable
fun Artwork(
    url: String,
    accent: Color,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    contentScale: ContentScale = ContentScale.Crop,
    animated: CoverKey? = null,
) {
    val ui = LocalUiPrefs.current
    val lights = ui.themeStyle == ThemeStyle.LIGHTS
    val artCorner = coverCorner(corner)
    val placeholder = Brush.linearGradient(
        listOf(accent.copy(alpha = 0.55f), accent.copy(alpha = 0.12f))
    )
    Box(
        // a hairline keeps a dark cover apart from the night around it
        modifier = modifier.paperClip(RoundedCornerShape(artCorner)).background(placeholder)
            .then(if (lights && corner > 0.dp) Modifier.border(1.dp, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.1f), RoundedCornerShape(artCorner)) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        // the box already paints the placeholder, and a subcomposition per cover is what makes grids scroll heavily
        val context = LocalPlatformContext.current
        val mix = url.startsWith(com.aurora.music.foryou.MIX_COVER_PREFIX)
        val picture = if (mix) url.substringAfter('|', "") else url
        if (!mix || picture.isNotBlank()) AsyncImage(
            model = remember(picture, context) { ImageRequest.Builder(context).data(picture).crossfade(MotionTokens.STANDARD).build() },
            contentDescription = null,
            contentScale = contentScale,
            modifier = Modifier.fillMaxSize(),
        )
        if (mix) MixCover(url.removePrefix(com.aurora.music.foryou.MIX_COVER_PREFIX).substringBefore('|'), accent, Modifier.fillMaxSize(), picture.isNotBlank())
        if (animated != null) AnimatedCoverLayer(animated, Modifier.fillMaxSize())
    }
}

@Composable
fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    eyebrow: String? = null,
    titleStyle: TextStyle = MaterialTheme.typography.headlineMedium,
    actions: @Composable RowScope.() -> Unit = {},
) {
    if (restyledLook() != PageLayout.CLASSIC) return LookPageHeader(title, modifier, subtitle, onBack, eyebrow, actions)
    Row(
        modifier.fillMaxWidth().padding(top = PageMetrics.HeaderTop).heightIn(min = PageMetrics.HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            val hang = 12.dp
            IconButton(
                onClick = onBack,
                modifier = Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width - hang.roundToPx(), placeable.height) { placeable.place(-hang.roundToPx(), 0) }
                }.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36))
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            if (!eyebrow.isNullOrBlank()) Eyebrow(eyebrow, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(
                title,
                style = titleStyle,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) Text(
                subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    count: Int? = null,
) {
    if (restyledLook().let { it != PageLayout.CLASSIC && it != PageLayout.SPOTLIGHT }) return LookSectionHeader(title, modifier, action, onAction, count)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // paper keys a section with a flat rose block instead of the gradient bar
        if (com.aurora.music.ui.theme.isLightsTheme()) com.aurora.music.ui.lights.WaveMark(Modifier.padding(end = 2.dp))
        else if (com.aurora.music.ui.theme.isPaperTheme()) Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary))
        else Box(
            Modifier
                .width(4.dp)
                .height(22.dp)
                .paperClip(RoundedCornerShape(50))
                .background(
                    Brush.verticalGradient(
                        listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                    )
                ),
        )
        Spacer(Modifier.width(10.dp))
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (count != null) {
                Spacer(Modifier.width(10.dp))
                Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (action != null && onAction != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .paperClip(RoundedCornerShape(50))
                    .clickable(onClick = onAction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Text(
                    text = action,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(3.dp))
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForwardIos,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
fun PageSection(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    count: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        SectionHeader(title, action = action, onAction = onAction, count = count)
        Spacer(Modifier.height(PageMetrics.HeaderToContent))
        content()
    }
}

@Composable
fun Eyebrow(text: String, color: Color, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    // paper's eyebrows are the site's mono labels: regular weight, no extra tracking
    val paper = com.aurora.music.ui.theme.isPaperTheme()
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = if (paper) FontWeight.Normal else FontWeight.Black,
        color = color,
        letterSpacing = if (paper) MaterialTheme.typography.labelSmall.letterSpacing else 1.5.sp,
        maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun AmbientBackground(modifier: Modifier = Modifier) {
    if (LocalUiPrefs.current.themeStyle != ThemeStyle.AURORA) {
        Box(modifier.fillMaxSize().auroraBackdrop())
        return
    }
    val base = MaterialTheme.colorScheme.background
    val top = MaterialTheme.colorScheme.primary
    val bottom = MaterialTheme.colorScheme.tertiary
    Box(modifier.fillMaxSize().background(base)) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(
                    colors = listOf(top.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(120f, -80f),
                    radius = 1100f,
                )
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.55f to Color.Transparent,
                        1f to bottom.copy(alpha = 0.12f),
                    )
                )
            )
        )
    }
}

fun formatTime(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val h = safe / 3600
    val m = safe % 3600 / 60
    val s = safe % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatTime(totalSec: Float): String = formatTime(totalSec.toInt())

// play and pause swap with a short scale and fade instead of a hard cut
@Composable
fun PlayPauseIcon(playing: Boolean, tint: Color, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = playing,
        modifier = modifier,
        transitionSpec = {
            (scaleIn(Motion.enter(MotionTokens.FAST), initialScale = 0.6f) + fadeIn(Motion.enter(MotionTokens.FAST))) togetherWith
                (scaleOut(Motion.exit(MotionTokens.INSTANT), targetScale = 0.6f) + fadeOut(Motion.exit(MotionTokens.INSTANT)))
        },
        contentAlignment = Alignment.Center,
        label = "playPause",
    ) { on ->
        Icon(if (on) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, tint = tint, modifier = Modifier.fillMaxSize())
    }
}
