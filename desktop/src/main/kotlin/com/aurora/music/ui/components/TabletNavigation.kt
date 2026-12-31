package com.aurora.music.ui.components

import com.aurora.music.ui.theme.isLightsTheme
import com.aurora.music.ui.lights.WaveMark
import com.aurora.music.ui.artwork.LikedSongsArtwork

import androidx.compose.animation.AnimatedVisibility
import com.aurora.music.ui.theme.paperClip
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.Pin
import com.aurora.music.localization.appString
import com.aurora.music.model.Playlist
import com.aurora.music.model.accent
import com.aurora.music.navigation.NavLayout
import com.aurora.music.navigation.NavMenuItem
import com.aurora.music.navigation.Routes
import com.aurora.music.ui.layout.TabletMetrics
import com.aurora.music.ui.theme.Motion
import com.aurora.music.util.MotionTokens
import com.aurora.music.util.accentFor

@Composable
fun TabletNavigationRail(
    currentRoute: String?,
    items: List<NavMenuItem>,
    onOpen: (NavMenuItem) -> Unit,
    onMenu: () -> Unit,
    inverse: Boolean = false,
    edgeMark: Boolean = false,
    soft: Boolean = false,
    onSettings: () -> Unit,
) {
    val wave = isLightsTheme() && !inverse && !edgeMark
    val colors = if (wave) NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.onSurface,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = Color.Transparent,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) else if (inverse) NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.inverseOnSurface,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.inverseSurface,
    ) else if (soft) NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.onSurface,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .1f),
    ) else NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.primary,
        selectedTextColor = MaterialTheme.colorScheme.primary,
        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = .18f),
    )
    NavigationRail(
        modifier = Modifier.width(TabletMetrics.RailWidth).fillMaxHeight(),
        containerColor = Color.Transparent,
        header = {
            IconButton(onClick = onMenu, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                Icon(Icons.Filled.Menu, appString(R.string.open_navigation))
            }
        },
    ) {
        Spacer(Modifier.height(20.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            items.forEach { item ->
                NavigationRailItem(
                    selected = currentRoute == item.route,
                    colors = colors,
                    onClick = { onOpen(item) },
                    icon = { Icon(item.icon, null) },
                    label = { RailLabel(railLabel(item), wave, currentRoute == item.route) },
                    modifier = Modifier.padding(vertical = 4.dp).pointerHoverIcon(PointerIcon.Hand)
                        .then(if (edgeMark) Modifier.railMark(currentRoute == item.route) else Modifier),
                )
            }
        }
        NavigationRailItem(
            selected = currentRoute == Routes.SETTINGS,
            colors = colors,
            onClick = onSettings,
            icon = { Icon(Icons.Filled.Settings, null) },
            label = { RailLabel(appString(R.string.text_settings_c7f73b), wave, currentRoute == Routes.SETTINGS) },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                .then(if (edgeMark) Modifier.railMark(currentRoute == Routes.SETTINGS) else Modifier),
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun RailLabel(text: String, wave: Boolean, selected: Boolean) {
    if (!wave) return Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        WaveMark(Modifier.padding(top = 2.dp), 20.dp, shown = selected)
    }
}

private fun railLabel(item: NavMenuItem): String =
    if (item.route == Routes.LIBRARY) appString(R.string.text_library_b8100f) else item.label

@Composable
fun TabletSidebar(
    currentRoute: String?,
    username: String,
    server: String,
    avatarUrl: String,
    layout: NavLayout,
    onOpen: (NavMenuItem) -> Unit,
    onProfile: () -> Unit,
    onSettings: () -> Unit,
    playlists: List<Playlist> = emptyList(),
    pins: List<Pin> = emptyList(),
    selectedId: String? = null,
    onOpenCollection: (kind: String, id: String) -> Unit = { _, _ -> },
    inverse: Boolean = false,
    soft: Boolean = false,
) {
    val wave = isLightsTheme() && !inverse
    Column(
        Modifier.width(TabletMetrics.SidebarWidth).fillMaxHeight()
            .padding(start = 12.dp, end = 12.dp, top = if (wave) 16.dp else 8.dp, bottom = if (wave) 8.dp else 16.dp),
    ) {
        // the northern lights keep the person at the foot
        if (!wave) {
            ProfileHeader(username, server, avatarUrl, onProfile)
            Spacer(Modifier.height(20.dp))
        }
        val others = remember(playlists, pins) {
            val pinnedIds = pins.map { it.id }.toSet()
            playlists.filter { it.id !in pinnedIds }
        }
        // lazy, so only the visible rows compose and fetch covers; no keys, ids can repeat across kinds
        LazyColumn(Modifier.weight(1f)) {
            items(layout.main) { item ->
                SidebarItem(item.label, item.icon, currentRoute == item.route, prominent = true, inverse = inverse, soft = soft) { onOpen(item) }
            }
            if (layout.more.isNotEmpty()) item {
                Spacer(Modifier.height(12.dp))
                FoldableMore(layout.more, currentRoute, onOpen, inverse = inverse, soft = soft)
            }
            if (pins.isNotEmpty()) {
                item { SidebarHeading(appString(R.string.text_pinned_f93121)) }
                items(pins) { pin ->
                    CollectionItem(pin.title, pin.subtitle, pin.coverUrl, accentFor(pin.id), kind = pin.kind,
                        selected = pin.id == selectedId, soft = soft) { onOpenCollection(pin.kind, pin.id) }
                }
            }
            if (others.isNotEmpty()) {
                item { SidebarHeading(appString(R.string.text_playlists_77b69f)) }
                items(others) { playlist ->
                    CollectionItem(playlist.title, playlist.subtitle, playlist.coverUrl, playlist.accent, kind = "playlist",
                        selected = playlist.id == selectedId, soft = soft) { onOpenCollection("playlist", playlist.id) }
                }
            }
        }
        SidebarItem(appString(R.string.text_settings_c7f73b), Icons.Filled.Settings, currentRoute == Routes.SETTINGS, prominent = false, inverse = inverse, soft = soft, onClick = onSettings)
        if (wave) ProfileHeader(username, server, avatarUrl, onProfile, small = true)
    }
}

@Composable
private fun SidebarHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = if (isLightsTheme()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(start = if (isLightsTheme()) 8.dp else 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun CollectionItem(title: String, subtitle: String, coverUrl: String, accent: Color, kind: String, selected: Boolean, soft: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val wave = isLightsTheme()
    val container by animateColorAsState(if (wave) Color.Transparent else if (soft) colors.onSurface.copy(alpha = if (selected) 0.1f else 0f) else colors.primary.copy(alpha = if (selected) 0.16f else 0f), Motion.state(), label = "sidebarCollection")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(MaterialTheme.shapes.medium).background(container)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp).padding(start = if (wave) 8.dp else 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (kind == "liked") LikedSongsArtwork(Modifier.size(40.dp), corner = 8.dp)
        else Artwork(coverUrl, accent, Modifier.size(40.dp), corner = if (kind == "artist") 40.dp else 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = if (soft && selected) FontWeight.SemiBold else if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected && !soft && !wave) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (wave && selected) WaveMark(Modifier.padding(start = 8.dp), 20.dp)
    }
}

@Composable
private fun ProfileHeader(username: String, server: String, avatarUrl: String, onProfile: () -> Unit, small: Boolean = false) {
    val face = if (small) 32.dp else 44.dp
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClickLabel = appString(R.string.text_profile_ff4fc0), onClick = onProfile)
            .heightIn(min = 48.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(face).paperClip(CircleShape)
                .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))),
            contentAlignment = Alignment.Center,
        ) {
            if (avatarUrl.isNotBlank()) Artwork(avatarUrl, MaterialTheme.colorScheme.primary, Modifier.size(face), corner = 22.dp)
            else Text(username.take(2).uppercase().ifBlank { appString(R.string.text_me_b4d362) },
                style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.onPrimary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(username.ifBlank { appString(R.string.text_listener_37ea46) }, style = if (small) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val host = server.removePrefix("http://").removePrefix("https://")
            if (host.isNotBlank()) Text(host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun FoldableMore(items: List<NavMenuItem>, currentRoute: String?, onOpen: (NavMenuItem) -> Unit, startPadding: Dp = 16.dp, inverse: Boolean = false, soft: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(items.any { it.route == currentRoute }) }
    val rotation by animateFloatAsState(if (open) 180f else 0f, Motion.state(MotionTokens.STANDARD), label = "moreChevron")
    Row(
        Modifier.fillMaxWidth().paperClip(CircleShape).pointerHoverIcon(PointerIcon.Hand).clickable(role = Role.Button) { open = !open }
            .heightIn(min = 44.dp).padding(start = if (isLightsTheme()) 8.dp else startPadding, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(appString(R.string.text_more_4bab2d), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Filled.KeyboardArrowDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp).rotate(rotation))
    }
    AnimatedVisibility(open, enter = expandVertically(Motion.enter()) + fadeIn(Motion.enter()), exit = shrinkVertically(Motion.exit()) + fadeOut(Motion.exit())) {
        Column {
            items.forEach { item -> SidebarItem(item.label, item.icon, currentRoute == item.route, prominent = false, compact = true, inverse = inverse, soft = soft) { onOpen(item) } }
        }
    }
}

@Composable
private fun SidebarItem(label: String, icon: ImageVector, selected: Boolean, prominent: Boolean, compact: Boolean = false, inverse: Boolean = false, soft: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val wave = isLightsTheme() && !inverse
    val container by animateColorAsState(
        if (wave) Color.Transparent else if (soft) colors.onSurface.copy(alpha = if (selected) 0.1f else 0f) else if (inverse) colors.inverseSurface.copy(alpha = if (selected) 1f else 0f) else colors.primary.copy(alpha = if (selected) 0.16f else 0f), Motion.state(), label = "sidebarItem")
    val content by animateColorAsState(
        if (wave) (if (selected) colors.onSurface else colors.onSurfaceVariant) else if (soft) colors.onSurface else if (selected) (if (inverse) colors.inverseOnSurface else colors.primary) else if (prominent) colors.onSurface else colors.onSurfaceVariant, Motion.state(), label = "sidebarItemTint")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).paperClip(if (soft || wave) MaterialTheme.shapes.small else CircleShape).background(container)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = when { compact || wave -> 40.dp; soft -> 44.dp; prominent -> 52.dp; else -> 48.dp }).padding(horizontal = if (wave) 8.dp else if (soft) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = content, modifier = Modifier.size(if (prominent) (if (soft || wave) 22.dp else 24.dp) else 20.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, style = if (prominent) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
            fontWeight = if (wave) (if (selected) FontWeight.SemiBold else FontWeight.Medium) else if (soft) (if (selected) FontWeight.SemiBold else FontWeight.Normal) else if (selected || prominent) FontWeight.Bold else FontWeight.Medium, color = content,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = if (wave) Modifier.weight(1f) else Modifier)
        if (wave) WaveMark(Modifier.padding(start = 8.dp), 20.dp, shown = selected)
    }
}
