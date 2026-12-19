package com.enoogo.materiallong.ui.main

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.enoogo.materiallong.ui.main.components.AreaTransform
import org.junit.Assert.assertEquals
import org.junit.Test

class AreaTransformTest {
    private val map = AreaTransform(IntSize(1080, 2424), IntSize(800, 1252), 20f)
    private val area = IntRect(40, 80, 930, 2100)

    @Test fun uniformScaleAndDirectDrag() {
        assertEquals(0.5f, map.scale, 0f)
        assertEquals(Offset(150f, 60f), map.point(area, true))
        assertEquals(Offset(595f, 1070f), map.point(area, false))
        assertEquals(IntRect(90, 20, 930, 2100), map.drag(area, true, Offset(25f, -30f), true, 50))
    }

    @Test fun fineDragUsesPhysicalDistanceInBothDirections() {
        for (precision in 5..50) {
            val step = precision.toFloat()
            assertEquals(area, map.drag(area, true, Offset(step - 0.1f, -step + 0.1f), false, precision))
            assertEquals(IntRect(40, 80, 931, 2098),
                map.drag(area, false, Offset(step, -2 * step), false, precision))
        }
    }

    @Test fun selectedCornerStopsAtScreenAndOppositeCorner() {
        assertEquals(IntRect(882, 0, 930, 2100),
            map.drag(area, true, Offset(5000f, -5000f), true, 10))
        assertEquals(IntRect(40, 80, 1080, 128),
            map.drag(area, false, Offset(5000f, -5000f), true, 10))
    }
}
