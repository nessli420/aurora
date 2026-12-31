package com.aurora.music.ui.components

import com.aurora.music.ui.layout.LocalPageGutter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.aurora.music.ui.theme.themedCorner
import com.aurora.music.ui.theme.Motion
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.localization.appString
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.layout.PageMetrics
import com.aurora.music.ui.screens.home.FanStack
import com.aurora.music.ui.screens.home.driftLift
import com.aurora.music.ui.screens.home.spotSurface
import com.aurora.music.ui.theme.AppPart
import com.aurora.music.ui.theme.LocalUiPrefs
import com.aurora.music.ui.theme.PartLook
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.paperClip
import com.aurora.music.ui.theme.pressClickable
import com.aurora.music.ui.theme.restyledLook
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity

// what a settings list leaves beside its groups
internal val GroupSide = 12.dp

// the pages home, library and search have of their own set their own type; cover is the shared page restyled
@Composable
internal fun PagePart(part: AppPart, content: @Composable () -> Unit) {
    val own = part == AppPart.MAIN || part == AppPart.SEARCH
    val cover = when (part) { AppPart.MAIN -> LocalUiPrefs.current.pageLayout; else -> LocalUiPrefs.current.searchStyle } == PageLayout.COVER
    CompositionLocalProvider(LocalLookSide provides GroupSide) { PartLook(part, retype = !own || cover, content) }
}

@Composable
internal fun LookPageHeader(title: String, modifier: Modifier, subtitle: String?, onBack: (() -> Unit)?, eyebrow: String?, actions: @Composable RowScope.() -> Unit) {
    val look = restyledLook()
    val type = MaterialTheme.typography
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    BoxWithConstraints(modifier.fillMaxWidth().padding(top = PageMetrics.HeaderTop, bottom = if (look == PageLayout.DRIFT) 12.dp else 4.dp)) {
        // the list beside a settings page is too narrow for the large sizes
        val small = maxWidth < 420.dp
        Row(Modifier.fillMaxWidth().heightIn(min = PageMetrics.HeaderHeight), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                BackKey(onBack)
                Spacer(Modifier.width(if (look == PageLayout.COVER) 4.dp else 16.dp))
            }
            Column(Modifier.weight(1f)) {
                val above = eyebrow?.takeIf { it.isNotBlank() } ?: subtitle?.takeIf { it.isNotBlank() && look != PageLayout.COVER }
                if (above != null) Eyebrow(above, quiet, maxLines = 1)
                WholeWords(title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }, style = when {
                    small -> type.headlineMedium.forLongTitle()
                    look == PageLayout.CONSOLE -> type.headlineMedium
                    look == PageLayout.DRIFT -> type.displayLarge
                    else -> type.displaySmall
                })
                if (look == PageLayout.COVER && !subtitle.isNullOrBlank()) Text(subtitle, style = type.bodyMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
}

// a title is large already: with a big font scale it grows less than the text, so its words still fit
@Composable
internal fun TextStyle.forLongTitle(): TextStyle = (1.3f / LocalDensity.current.fontScale).let { if (it < 1f) copy(fontSize = fontSize * it, lineHeight = lineHeight * it) else this }

// a bare arrow in cover, square in console, round in the others
@Composable
internal fun BackKey(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val look = restyledLook()
    val cover = look == PageLayout.COVER
    val shape = if (look == PageLayout.CONSOLE) MaterialTheme.shapes.small else CircleShape
    Box(
        modifier.offset(x = if (cover) (-8).dp else 0.dp).size(40.dp).then(if (cover) Modifier.paperClip(shape) else Modifier.spotSurface(shape, outlined = true))
            .clickable(role = Role.Button, onClick = onBack).pointerHoverIcon(PointerIcon.Hand),
        Alignment.Center,
    ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), Modifier.size(if (cover) 24.dp else 20.dp)) }
}

// a small label in console, a large line in drift and cover; the whole line opens the full list, any other action stands in words at the end
@Composable
internal fun LookSectionHeader(title: String, modifier: Modifier, action: String?, onAction: (() -> Unit)?, count: Int?) {
    val look = restyledLook()
    val type = MaterialTheme.typography
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val console = look == PageLayout.CONSOLE
    val more = action == appString(R.string.text_see_all_2941c5)
    val open = onAction.takeIf { more }
    Row(modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f, fill = false).paperClip(MaterialTheme.shapes.small)
                .then(if (open != null) Modifier.clickable(onClickLabel = action, role = Role.Button, onClick = open).pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .heightIn(min = if (console) 28.dp else 36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (console) Eyebrow(title, quiet, Modifier.weight(1f, fill = false).semantics { heading() }, maxLines = 1)
            else Text(title, style = if (look == PageLayout.DRIFT) type.headlineLarge else type.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { heading() })
            if (count != null) Text(count.toString(), style = type.labelMedium.copy(fontFeatureSettings = "tnum"), color = quiet, modifier = Modifier.padding(start = 10.dp))
            if (open != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = quiet, modifier = Modifier.padding(start = 2.dp).size(if (console) 18.dp else 24.dp))
        }
        if (action != null && onAction != null && !more) Text(action, style = type.labelLarge, color = quiet, maxLines = 1,
            modifier = Modifier.paperClip(CircleShape).clickable(role = Role.Button, onClick = onAction).pointerHoverIcon(PointerIcon.Hand).padding(horizontal = 10.dp, vertical = 6.dp))
    }
}

// a cover answers the pointer by dimming a little, as its card has no box to light up
@Composable
internal fun Modifier.coverDim(hovered: Boolean): Modifier {
    val dim by animateFloatAsState(if (hovered) 0.14f else 0f, Motion.state(), label = "coverDim")
    val shade = MaterialTheme.colorScheme.scrim
    return drawWithContent { drawContent(); if (dim > 0f) drawRect(shade, alpha = dim) }
}

// a playlist, an album or an artist in every layout but classic
@Composable
internal fun LookCard(
    title: String, subtitle: String, art: String, accent: Color, width: Dp, modifier: Modifier = Modifier, circle: Boolean = false, stack: Boolean = false, menuFor: CollectionItem? = null, onClick: () -> Unit,
) {
    val look = restyledLook()
    val type = MaterialTheme.typography
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val console = look == PageLayout.CONSOLE
    val center = if (circle) TextAlign.Center else TextAlign.Start
    val corner = if (circle) width else when (look) { PageLayout.COVER -> 10.dp; PageLayout.CONSOLE -> 12.dp; PageLayout.DRIFT -> 22.dp; else -> 20.dp }
    Column(
        modifier.width(width).then(if (look == PageLayout.DRIFT) Modifier.driftLift() else Modifier.hoverable(interaction))
            .then(if (console) Modifier.lookPanel() else Modifier.paperClip(RoundedCornerShape(12.dp)))
            .collectionMenu(menuFor).pressClickable(onClick = onClick).pointerHoverIcon(PointerIcon.Hand).coverHover(art)
            .then(if (console) Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (hovered) 0.06f else 0f)).padding(10.dp) else Modifier.padding(bottom = 4.dp)),
    ) {
        if (stack && look == PageLayout.DRIFT) FanStack(art, accent, (width - 14.dp) / 1.12f, { 1f }, Modifier.height(width))
        else Artwork(art, accent, Modifier.fillMaxWidth().aspectRatio(1f).paperClip(if (circle) CircleShape else RoundedCornerShape(themedCorner(corner))).then(if (console || look == PageLayout.DRIFT) Modifier else Modifier.coverDim(hovered)), corner = corner)
        Text(title, style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        if (subtitle.isNotBlank()) Text(subtitle, style = type.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun LookEmptyIcon(icon: ImageVector) {
    val look = restyledLook()
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    if (look == PageLayout.CONSOLE) Box(Modifier.size(64.dp).lookPanel(), Alignment.Center) { Icon(icon, null, tint = quiet, modifier = Modifier.size(28.dp)) }
    else Icon(icon, null, tint = quiet, modifier = Modifier.size(if (look == PageLayout.DRIFT) 56.dp else 40.dp))
}

// how far the rows of an edge to edge page keep from its sides
internal val EdgeInset = 16.dp

// a page whose rows run to the window's edge moves inside the margins in the restyled layouts
@Composable
internal fun Modifier.edgePage(): Modifier =
    if (restyledLook() == PageLayout.CLASSIC) this else padding(horizontal = (LocalPageGutter.current - EdgeInset).coerceAtLeast(0.dp))

@Composable
internal fun EdgeHeader(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    if (restyledLook() != PageLayout.CLASSIC) return PageHeader(title, Modifier.padding(horizontal = EdgeInset), onBack = onBack, actions = actions)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack, appString(R.string.text_back_b52b36),
            modifier = Modifier.size(40.dp).paperClip(CircleShape).clickable(onClick = onBack).pointerHoverIcon(PointerIcon.Hand).padding(8.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}
