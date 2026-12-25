package com.aurora.music.ui.components

import androidx.compose.foundation.Indication
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.Role
import com.aurora.music.R
import com.aurora.music.localization.appString
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.LocalCollectionMenus
import com.aurora.music.ui.theme.PressScaleIndication

private class HoldArea { var placed: LayoutCoordinates? = null }

/** Clickable like the rest of the page's cards; holding opens [item]'s menu, the one behind the three dots of its page. */
@Composable
fun Modifier.collectionClickable(
    item: CollectionItem?,
    onClickLabel: String? = null,
    role: Role? = null,
    indication: Indication? = PressScaleIndication,
    onOpen: ((String, String) -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val menus = LocalCollectionMenus.current.takeIf { item != null }
    val area = remember { HoldArea() }
    return onPlaced { area.placed = it }.combinedClickable(
        interactionSource = null, indication = indication, onClickLabel = onClickLabel, role = role, onClick = onClick,
        onLongClickLabel = if (menus != null) appString(R.string.text_more_4bab2d) else null,
        // the press already vibrates by itself
        onLongClick = if (menus != null && item != null) ({ menus.show(item, area.placed?.takeIf { it.isAttached }?.boundsInWindow() ?: Rect.Zero, onOpen) }) else null,
    )
}
