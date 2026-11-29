package com.aurora.music.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.aurora.music.ui.screens.detail.detailArtworkFade
import com.aurora.music.ui.screens.detail.detailHeaderGlow
import com.aurora.music.ui.testing.EdtScene
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DetailHeaderBackdropTest {
    @Test fun artworkTintFadesIntoLightAndDarkPagesAndFollowsTheNewCover() {
        val accent = mutableStateOf(Color.Red)
        for (page in listOf(Color(0xffeee8df), Color(0xff171923))) {
            EdtScene(640, 250) {
                Box(Modifier.fillMaxSize().background(page).detailHeaderGlow(accent.value))
            }.use { scene ->
                for (cover in listOf(Color.Red, Color.Blue)) {
                    accent.value = cover
                    val bitmap = Bitmap.makeFromImage(scene.frame(16))
                    assertEdgesMatchPage(bitmap, page)
                    val core = bitmap.getColor(320, 125)
                    val outer = bitmap.getColor(320, 24)
                    assertTrue(distance(core, cover.toArgb()) < distance(outer, cover.toArgb()))
                    assertTrue(distance(outer, page.toArgb()) in 2 until distance(core, page.toArgb()))
                }
            }
        }
    }

    @Test fun narrowArtworkRevealsThePageAroundItsEdgesAndKeepsItsColorsInside() {
        val page = Color(0xffeae4dc)
        val art = Color(0xff195793)
        EdtScene(370, 400) {
            Box(Modifier.fillMaxSize().background(page)) {
                Box(Modifier.fillMaxSize().detailArtworkFade().background(art))
            }
        }.use { scene ->
            val bitmap = Bitmap.makeFromImage(scene.frame(16))
            assertEdgesMatchPage(bitmap, page)
            assertTrue(distance(bitmap.getColor(185, 100), art.toArgb()) <= 3)
            val lower = distance(bitmap.getColor(185, 300), page.toArgb())
            assertTrue(lower in 2 until distance(art.toArgb(), page.toArgb()))
        }
    }

    private fun assertEdgesMatchPage(bitmap: Bitmap, page: Color) {
        val edges = listOf(0 to bitmap.height / 2, bitmap.width - 1 to bitmap.height / 2,
            bitmap.width / 2 to 0, bitmap.width / 2 to bitmap.height - 1)
        for ((x, y) in edges) {
            assertTrue("Visible edge at ($x, $y)", distance(bitmap.getColor(x, y), page.toArgb()) <= 4)
        }
    }

    private fun distance(a: Int, b: Int): Int =
        listOf(16, 8, 0).sumOf { shift -> abs(((a shr shift) and 255) - ((b shr shift) and 255)) }
}
