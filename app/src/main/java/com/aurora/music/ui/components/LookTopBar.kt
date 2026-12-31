package com.aurora.music.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.PageLayout
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.home.spotSurface
import com.aurora.music.ui.theme.look
import com.aurora.music.ui.theme.pageSide
import com.aurora.music.ui.theme.paperClip

// the top of a page in every layout but classic
@Composable
internal fun LookTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, subtitle: String? = null, actions: (@Composable RowScope.() -> Unit)? = null) {
    val look = look()
    val side = pageSide(16.dp)
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val inset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // console keeps the title beside the button; a page of readings needs the height
    if (look == PageLayout.CONSOLE) return Row(
        modifier.fillMaxWidth().padding(top = inset + 6.dp, bottom = 8.dp, start = side, end = 8.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            BackKey(onBack)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            if (subtitle != null) Eyebrow(subtitle, colors.onSurfaceVariant, maxLines = 1)
            WholeWords(title, style = type.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
        }
        actions?.invoke(this)
    }
    Column(modifier.fillMaxWidth().padding(top = inset + 4.dp, bottom = if (look == PageLayout.COVER) 8.dp else 12.dp)) {
        if (onBack != null || actions != null) Row(Modifier.fillMaxWidth().padding(start = if (look == PageLayout.COVER) 8.dp else side, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) if (look == PageLayout.COVER) CoverIcon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), onClick = onBack) else BackKey(onBack)
            Spacer(Modifier.weight(1f))
            actions?.invoke(this)
        }
        if (subtitle != null && look != PageLayout.COVER) Eyebrow(subtitle, colors.onSurfaceVariant, Modifier.padding(start = side, end = side, top = 10.dp))
        WholeWords(title, style = when (look) { PageLayout.DRIFT -> type.displayLarge; PageLayout.SPOTLIGHT -> type.displaySmall; else -> type.displayMedium }, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = side, end = side, top = if (look == PageLayout.COVER || subtitle != null) 4.dp else 10.dp).semantics { heading() })
        if (subtitle != null && look == PageLayout.COVER) Text(subtitle, style = type.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = side))
    }
}

// round, or square in console, inside a 48 dp target
@Composable
internal fun BackKey(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val shape = if (look() == PageLayout.CONSOLE) MaterialTheme.shapes.small else CircleShape
    Box(modifier.size(48.dp).paperClip(shape).clickable(role = Role.Button, onClick = onBack), Alignment.Center) {
        Box(Modifier.size(44.dp).spotSurface(shape, outlined = true), Alignment.Center) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, appString(R.string.text_back_b52b36), Modifier.size(22.dp)) }
    }
}
