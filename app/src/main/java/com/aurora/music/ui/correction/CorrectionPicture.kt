package com.aurora.music.ui.correction

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.CorrectionShape
import com.aurora.music.localization.appString
import com.aurora.music.ui.screens.settings.rackDb
import kotlin.math.abs

// curve of a correction, bass left; the words beside it tell a screen reader the same
@Composable
internal fun CorrectionPicture(shape: CorrectionShape?, on: Boolean = true,
    modifier: Modifier = Modifier) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val colors = MaterialTheme.colorScheme
    val line = if (on) colors.primary else colors.onSurfaceVariant
    Column(modifier.fillMaxWidth().clearAndSetSemantics {}) {
        Canvas(Modifier.fillMaxWidth().height(72.dp)) {
            // small corrections stay small, so that two of them can be compared
            val range = maxOf(12.0, shape?.boostDb ?: 0.0, -(shape?.cutDb ?: 0.0)).toFloat()
            fun y(db: Double) = size.height / 2 * (1 - (db.toFloat() / range).coerceIn(-1f, 1f))
            drawLine(colors.onSurface.copy(alpha = .2f), Offset(0f, y(0.0)), Offset(size.width, y(0.0)), 1.dp.toPx())
            fun path(curve: DoubleArray) = Path().apply {
                curve.forEachIndexed { i, db -> (i / (curve.size - 1f) * size.width).let { x -> if (i == 0) moveTo(x, y(db)) else lineTo(x, y(db)) } }
            }
            if (shape == null) return@Canvas
            drawPath(path(shape.left).apply { lineTo(size.width, y(0.0)); lineTo(0f, y(0.0)); close() }, line.copy(alpha = .12f))
            shape.right?.let { drawPath(path(it), line.copy(alpha = .5f), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            drawPath(path(shape.left), line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            for (end in listOf(R.string.text_bass_99cb7d, R.string.text_treble_f66bec))
                Text(appString(end), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

// how much a correction changes, without its overall level drop
internal fun CorrectionShape.words(): String = listOf(R.string.headphones_boosts to boostDb, R.string.headphones_cuts to abs(cutDb)).filter { it.second >= .05 }
    .joinToString(" · ") { (text, db) -> appString(text, rackDb(db.toFloat()).removePrefix("+")) }
