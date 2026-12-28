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
        val layer = requireNotNull(context.getDrawable(id))
        layer.setBounds(0, 0, size, size)
        layer.draw(Canvas(bitmap))
        return bitmap
    }

    @Test fun themedAndBlueMarksShareAnUnclippedSilhouette() {
        val color = render(R.drawable.ic_launcher_foreground, 540)
        val mono = render(R.drawable.ic_launcher_monochrome, 540)
        var painted = 0
        for (y in 0 until color.height) for (x in 0 until color.width) {
            val pixel = color.getPixel(x, y)
            val alpha = Color.alpha(pixel)
            // Skia rounds gradient and solid edge coverage independently.
            val monoAlpha = Color.alpha(mono.getPixel(x, y))
            assertEquals(alpha.toDouble(), monoAlpha.toDouble(), 1.0)
            if (alpha > 128) {
                // The Android adaptive icon safe zone has radius 33 dp on a 108 dp canvas.
                assertTrue(hypot(x + .5 - 270, y + .5 - 270) <= 165)
                painted++
            }
        }
        assertTrue(painted > 10000)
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
        for (y in listOf(25.3, 40.7)) {
            assertTrue(ink(62.5, y))
            assertFalse(ink(72.4, y))
        }
        assertTrue(ink(39.7, 33.0))
        assertFalse(ink(39.7, 30.0))
        assertFalse(ink(39.7, 36.0))
        mark.recycle()
    }

    @Test fun smallTileKeepsTheFourFoldsAndLongStem() {
        val tile = render(R.drawable.ic_tile, 48)
        var lines = 0
        var ink = false
        for (y in 0 until tile.height) {
            val filled = Color.alpha(tile.getPixel(24, y)) >= 128
            if (!ink && filled) lines++
            ink = filled
        }
        // Clockwise ML has four cross strokes and one long downward stroke.
        assertEquals(4, lines)
        for (y in 26..45) assertTrue(Color.alpha(tile.getPixel(14, y)) >= 128)
        tile.recycle()
    }
}
