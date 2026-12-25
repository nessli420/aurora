package com.aurora.music.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import com.aurora.music.ui.collection.CollectionItem
import com.aurora.music.ui.collection.LocalCollectionMenus
import com.aurora.music.ui.screens.library.onSecondaryPress

private class PressArea { var placed: LayoutCoordinates? = null }

/** Right-clicking opens [item]'s menu at the pointer, the one behind the three dots of its page. */
@Composable
fun Modifier.collectionMenu(item: CollectionItem?): Modifier {
    val menus = LocalCollectionMenus.current
    if (item == null || menus == null) return this
    val area = remember { PressArea() }
    val show by rememberUpdatedState { at: Offset ->
        area.placed?.takeIf { it.isAttached }?.let { menus.show(item, Rect(it.localToWindow(at), Size.Zero)) } ?: Unit
    }
    return onPlaced { area.placed = it }.onSecondaryPress { show(it) }
}
