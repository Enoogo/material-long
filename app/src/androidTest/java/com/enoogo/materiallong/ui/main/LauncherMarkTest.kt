package com.enoogo.materiallong.ui.main

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.enoogo.materiallong.R
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class LauncherMarkTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun render(id: Int, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        // Render each size with independent VectorDrawable state. A previous
        // 1000px draw must not supply a scaled bitmap to a 540px comparison.
        val layer = requireNotNull(context.getDrawable(id)).mutate()
        layer.setBounds(0, 0, size, size)
        layer.draw(Canvas(bitmap))
        return bitmap
    }

    @Test fun themedAndBlackMarksShareAnUnclippedSilhouette() {
        val color = render(R.drawable.ic_launcher_foreground, 540)
        val mono = render(R.drawable.ic_launcher_monochrome, 540)
        var painted = 0
        for (y in 0 until color.height) for (x in 0 until color.width) {
            val pixel = color.getPixel(x, y)
            val alpha = Color.alpha(pixel)
            val monoAlpha = Color.alpha(mono.getPixel(x, y))
            if (kotlin.math.abs(alpha - monoAlpha) > 1)
                fail("Alpha at ($x, $y): $alpha vs $monoAlpha")
            if (alpha > 128) {
                // The Android adaptive icon safe zone has radius 33 dp on a 108 dp canvas.
                assertTrue(hypot(x + .5 - 270, y + .5 - 270) <= 165)
                assertEquals(0, pixel and 0xFFFFFF)
                painted++
            }
        }
        assertTrue(painted > 3500)
        color.recycle()
        mono.recycle()
    }

    @Test fun mReversesAtThreeAcuteVerticesWithoutVerticalConnectors() {
        val mark = render(R.drawable.ic_launcher_monochrome, 1000)
        // Map the shared 100-unit drawing into the adaptive foreground's inset.
        fun ink(x: Double, y: Double) = Color.alpha(
            mark.getPixel((165 + 6.7 * x).toInt(), (165 + 6.7 * y).toInt())
        ) > 128

        // Each diagonal reaches the tip itself. Short vertical return strokes
        // at the right or left edge would fill the gaps beside these tips.
        for (y in listOf(23.65, 31.35)) {
            assertTrue(ink(62.5, y))
            assertFalse(ink(72.4, y))
        }
        for (y in listOf(22.0, 27.5, 33.0)) assertTrue(ink(33.0, y))
        assertFalse(ink(33.0, 25.9))
        assertFalse(ink(33.0, 29.1))
        assertTrue(ink(55.0, 22.0))
        assertTrue(ink(55.0, 33.0))
        assertFalse(ink(55.0, 35.0))
        mark.recycle()
    }

    @Test fun warmPaperAndGradualFadeOnlyAtTheFoot() {
        val logo = render(R.drawable.ic_logo, 500)
        assertEquals(0xfff8f5ed.toInt(), logo.getPixel(250, 250))
        for (y in listOf(22, 33, 44, 57)) assertEquals(Color.BLACK, logo.getPixel(165, y * 5))
        var prior = 0
        for (y in 60..88 step 4) {
            val toned = Color.red(logo.getPixel(165, y * 5))
            assertTrue(toned > prior)
            prior = toned
        }
        assertTrue(prior > 220)
        logo.recycle()
    }

    @Test fun smallTileKeepsTheFourFoldsAndLongStem() {
        val tile = render(R.drawable.ic_tile, 96)
        var lines = 0
        var ink = false
        for (y in 0 until tile.height) {
            val filled = Color.alpha(tile.getPixel(48, y)) >= 128
            if (!ink && filled) lines++
            ink = filled
        }
        // Clockwise ML has four cross strokes and one long downward stroke.
        assertEquals(4, lines)
        for (y in 31..72) assertTrue(Color.alpha(tile.getPixel(29, y)) >= 128)
        assertTrue(Color.alpha(tile.getPixel(29, 89)) in 1..65)
        tile.recycle()
    }
}
