package com.aurora.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.data.PageLayout
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.screens.home.DriftCover
import com.aurora.music.ui.screens.home.FanStack
import com.aurora.music.ui.screens.home.driftType
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.lookPanel
import com.aurora.music.ui.theme.paperClip

// a playlist, an album or an artist in every layout but classic; [width] holds the 8 dp on both sides
@Composable
internal fun LookCard(
    title: String, subtitle: String, art: String, accent: Color, width: Dp, modifier: Modifier = Modifier, circle: Boolean = false, stack: Boolean = false, titleLines: Int = 1,
    item: CollectionItem? = null, onClick: () -> Unit,
) {
    val look = look()
    val type = MaterialTheme.typography
    if (look == PageLayout.COVER) return CoverCard(title, subtitle, art, accent, modifier.width(width).padding(horizontal = 8.dp), circle = circle, titleLines = titleLines, item = item, onClick = onClick)
    @Composable
    fun Words(center: Boolean) {
        Text(title, style = type.titleSmall, fontWeight = FontWeight.Bold, maxLines = titleLines, overflow = TextOverflow.Ellipsis,
            textAlign = if (center) TextAlign.Center else null, modifier = Modifier.fillMaxWidth())
        if (subtitle.isNotBlank()) Text(subtitle, style = type.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (center) TextAlign.Center else null, modifier = Modifier.fillMaxWidth())
    }
    if (look == PageLayout.CONSOLE) return Column(modifier.width(width).padding(horizontal = 4.dp).lookPanel().collectionClickable(item, onClick = onClick).padding(8.dp)) {
        Artwork(art, accent, Modifier.fillMaxWidth().aspectRatio(1f), corner = if (circle) 500.dp else 12.dp)
        Spacer(Modifier.height(8.dp))
        Words(circle)
    }
    Column(modifier.width(width).paperClip(RoundedCornerShape(20.dp)).collectionClickable(item, onClick = onClick).padding(8.dp)) {
        val side = width - 16.dp
        when {
            look == PageLayout.SPOTLIGHT || circle -> Artwork(art, accent, Modifier.size(side), corner = if (circle) side else 20.dp)
            // the fan stands open here; only the start page swings it out
            stack -> FanStack(art, accent, side / 1.2f, remember { Animatable(1f) })
            else -> DriftCover(art, accent, MaterialTheme.shapes.large, Modifier.size(side))
        }
        Spacer(Modifier.height(10.dp))
        Words(circle)
    }
}

// a small label in console, a large line in drift and cover; spotlight keeps the classic one
@Composable
internal fun LookSectionHeader(title: String, modifier: Modifier, action: String?, onAction: (() -> Unit)?) {
    val look = look()
    val type = MaterialTheme.typography
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val drift = look == PageLayout.DRIFT
    Row(
        modifier.fillMaxWidth().then(if (onAction != null) Modifier.paperClip(MaterialTheme.shapes.small).clickable(onClickLabel = action, role = Role.Button, onClick = onAction) else Modifier)
            .heightIn(min = if (onAction != null) 48.dp else if (look == PageLayout.CONSOLE) 28.dp else 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (look == PageLayout.CONSOLE) Eyebrow(title, quiet, Modifier.weight(1f).semantics { heading() }, maxLines = 1)
        else Text(title, style = if (drift) driftType(type.headlineMedium, 1.1f) else type.headlineMedium, modifier = Modifier.weight(1f, fill = drift).semantics { heading() })
        if (onAction != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = quiet, modifier = Modifier.size(if (look == PageLayout.CONSOLE) 20.dp else 24.dp))
    }
}

@Composable
internal fun LookEmptyIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    if (look() == PageLayout.CONSOLE) Box(Modifier.size(64.dp).lookPanel(), Alignment.Center) { Icon(icon, null, tint = quiet, modifier = Modifier.size(28.dp)) }
    else Icon(icon, null, tint = quiet, modifier = Modifier.size(if (look() == PageLayout.DRIFT) 56.dp else 40.dp))
}
