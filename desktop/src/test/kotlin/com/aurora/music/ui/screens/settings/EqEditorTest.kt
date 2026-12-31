package com.aurora.music.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import com.aurora.music.R
import com.aurora.music.data.EqShape
import com.aurora.music.data.EqShapes
import com.aurora.music.data.EqCurve
import com.aurora.music.data.ParamBand
import com.aurora.music.localization.AppStrings
import com.aurora.music.localization.appString
import com.aurora.music.playback.DspCoeffBuilder
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.theme.AuroraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqEditorTest {
    private val byHand = listOf(3f, 2f, 1f, 0f, -1f, -2f, 0f, 1f, 2f, 3f)
    private val three = listOf(ParamBand(60f, 4f, .8f), ParamBand(3_200f, -3f, 2f), ParamBand(9_000f, 2.5f, 1.2f))

    private inner class Host(gains: List<Float>, bands: List<ParamBand> = emptyList()) : AutoCloseable {
        var graphic by mutableStateOf(0 to gains)
        var points by mutableStateOf(bands)
        var sent = 0
        var shown by mutableStateOf(true)
        private val before = AppStrings.languageTag.value
        init { AppStrings.setLocale("en") }
        val scene = EdtScene(412, 1_100) {
            AuroraTheme { Surface { Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                val holder = rememberSaveableStateHolder()
                if (shown) holder.SaveableStateProvider("eq") {
                    EqEditor(graphic.first, graphic.second, points, DspCoeffBuilder.MAX_PARAMETRIC, 48_000, EqCurve.MATCHED, {}, { layout, to -> sent++; graphic = layout to to }, { points = it }, {})
                }
            } } }
        }
        init { settle() }
        // a busy pc draws few frames in that time, and a closing menu needs its own
        fun settle(ms: Long = 400) { val until = System.currentTimeMillis() + ms; var frames = 0; while (System.currentTimeMillis() < until || frames < 30) { scene.frame(32); Thread.sleep(10); frames++ } }
        fun find(label: String) = scene.labels().firstOrNull { it.first == label }?.second
        fun tap(label: String) {
            val until = System.currentTimeMillis() + 5_000
            while (find(label) == null && System.currentTimeMillis() < until) settle(50)
            val at = requireNotNull(find(label)) { "$label in ${scene.labels().map { it.first }}" }
            scene.click(at.x, at.y); settle()
        }
        // what a scroll or a rotation does
        fun leaveAndReturn() { shown = false; settle(); shown = true; settle() }
        fun mouse(type: PointerEventType, at: Offset) = scene.input {
            sendPointerEvent(type, at, timeMillis = scene.millis, buttons = PointerButtons(isPrimaryPressed = type != PointerEventType.Release),
                button = if (type == PointerEventType.Move) null else PointerButton.Primary)
        }
        override fun close() { scene.close(); AppStrings.setLocale(before) }
    }

    @Test fun aCurveReplacesTheSlidersAndUndoBringsThemBack() = Host(byHand).use {
        assertEquals(null, it.find(appString(R.string.text_undo_39fc72)))
        it.tap(appString(R.string.eq_curve_more_bass))
        assertEquals(EqShapes.gains(EqShape.MORE_BASS, DspCoeffBuilder.GRAPHIC_FREQS), it.graphic.second)
        it.tap(appString(R.string.eq_curve_less_bass))
        it.leaveAndReturn()
        it.tap(appString(R.string.text_undo_39fc72))
        assertEquals("a second curve doesn't lose what was set by hand", byHand, it.graphic.second)
        assertEquals(null, it.find(appString(R.string.text_undo_39fc72)))
        it.tap(appString(R.string.eq_reset))
        assertEquals(List(10) { 0f }, it.graphic.second)
        it.tap(appString(R.string.text_undo_39fc72))
        assertEquals(byHand, it.graphic.second)
    }

    @Test fun aSliderIsTappedDraggedAndDoubleTappedBackToZero() = Host(List(10) { 0f }).use {
        val zero = it.find("1 kHz")!!
        val perDb = (208f - 24f) / 24f
        it.scene.click(zero.x, zero.y - 6 * perDb); it.settle()
        assertEquals(6f, it.graphic.second[5], .2f)

        val knob = zero.copy(y = zero.y - it.graphic.second[5] * perDb)
        it.sent = 0
        it.mouse(PointerEventType.Move, knob); it.mouse(PointerEventType.Press, knob)
        for (step in 1..30) { it.mouse(PointerEventType.Move, knob.copy(y = knob.y + step * 3f)); it.scene.frame(16) }
        val sentWhileDragging = it.sent
        it.mouse(PointerEventType.Release, knob.copy(y = knob.y + 90f)); it.settle()
        assertTrue("$sentWhileDragging of 30 moves reached the page", sentWhileDragging < 20)
        assertEquals(6f - 87f / perDb, it.graphic.second[5], .7f)
        assertTrue("only that slider moved", it.graphic.second.filterIndexed { i, _ -> i != 5 }.all { db -> db == 0f })

        val low = zero.copy(y = zero.y - it.graphic.second[5] * perDb)
        it.scene.click(low.x, low.y); it.scene.frame(60); it.scene.click(low.x, low.y); it.settle()
        assertEquals(0f, it.graphic.second[5])
    }

    @Test fun anotherNumberOfSlidersKeepsTheReadyCurve() = Host(EqShapes.gains(EqShape.WARM, DspCoeffBuilder.GRAPHIC_FREQS)).use {
        it.tap("10 sliders"); it.tap("15 sliders")
        assertEquals(1 to EqShapes.gains(EqShape.WARM, DspCoeffBuilder.GRAPHIC_LAYOUTS[1].freqs), it.graphic)
        it.tap("15 sliders"); it.tap(appString(R.string.eq_custom))
        it.tap(appString(R.string.eq_fewer_sliders))
        assertEquals(DspCoeffBuilder.CUSTOM_LAYOUT to 14, it.graphic.first to it.graphic.second.size)
        assertEquals(EqShape.WARM, EqShapes.matching(DspCoeffBuilder.customLayout(14).freqs, it.graphic.second))
    }

    @Test fun pointsAreAddedPickedTypedAndRemoved() = Host(byHand, three).use {
        it.tap(appString(R.string.eq_show_points))
        assertNotNull(it.find(appString(R.string.eq_remove_point, 1)))
        it.tap(appString(R.string.eq_point, 2))
        it.tap("−3.0 dB")
        it.scene.type("4"); it.settle()
        assertEquals("a number replaces the picked text and applies", 4f, it.points[1].gainDb)
        it.tap(appString(R.string.text_switch_gain_between_boost_and_cut_ec1830))
        assertEquals("the sign key keeps the field open", -4f, it.points[1].gainDb)
        it.tap(appString(R.string.eq_add_point))
        assertEquals(4, it.points.size)
        it.tap(appString(R.string.eq_remove_point, 4))
        assertEquals(3, it.points.size)
        it.leaveAndReturn()
        it.tap(appString(R.string.text_undo_39fc72))
        assertEquals(4, it.points.size)
    }

    @Test fun doubleTappingAnEmptySpotAddsAPoint() = Host(List(10) { 0f }).use {
        it.tap(appString(R.string.eq_points))
        val graph = it.find(appString(R.string.eq_graph))!!
        it.scene.click(graph.x, graph.y - 60f); it.scene.frame(60); it.scene.click(graph.x, graph.y - 60f); it.settle()
        assertEquals(1, it.points.size)
        assertTrue(it.points.single().gainDb > 3f)
    }

    @Test fun numbersNeverShareASpotOrLeaveTheGraph() {
        val area = Rect(30f, 0f, 300f, 200f)
        val dots = List(24) { Offset(30f + it % 3 * 135f, if (it % 2 == 0) 0f else 199f) } + List(8) { Offset(150f + it, 100f) }
        val sizes = List(dots.size) { Size(14f, 14f) }
        val spots = placeNumbers(dots, sizes, 31, 11f, area).map { it?.let { at -> Rect(at, Size(14f, 14f)) } }
        assertNotNull("the picked point always has its number", spots[31])
        val shown = spots.filterNotNull()
        assertTrue(shown.size > 10)
        assertTrue(shown.all { it.left >= area.left && it.top >= area.top && it.right <= area.right && it.bottom <= area.bottom })
        for (i in shown.indices) for (j in i + 1 until shown.size) assertFalse(shown[i].overlaps(shown[j]))
    }

    @Test fun theCurveBehindTheSlidersMeetsEachOneAtItsFrequency() = DspCoeffBuilder.GRAPHIC_LAYOUTS.forEach { layout ->
        val hz = sliderHz(layout.freqs)
        layout.freqs.forEachIndexed { i, at -> assertEquals(at.toDouble(), hz[i * 8 + 4], at * .001) }
        assertTrue(hz.toList().zipWithNext().all { (a, b) -> b > a })
    }
}
