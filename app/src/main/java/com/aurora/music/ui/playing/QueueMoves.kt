package com.aurora.music.ui.playing

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import com.aurora.music.R
import com.aurora.music.localization.appString

/** What dragging a queue row does, for a screen reader: the row at [index] trades places inside [first]..[last]. */
internal fun Modifier.queueMoves(index: Int, first: Int, last: Int, onMove: (Int, Int) -> Unit): Modifier {
    val up = appString(R.string.nav_move_up)
    val down = appString(R.string.nav_move_down)
    return semantics {
        customActions = buildList {
            if (index > first) add(CustomAccessibilityAction(up) { onMove(index, index - 1); true })
            if (index < last) add(CustomAccessibilityAction(down) { onMove(index, index + 1); true })
        }
    }
}
