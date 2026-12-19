package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import org.junit.Assert.*
import org.junit.Test

class MovingBandMatcherTest {
    private val matcher = OverlapMatcher(screenDensity = 2.5f)
    private fun frame(offset: Int, top: Int, noise: Boolean = false): PixelSlice {
        val stride = 348
        val pixels = IntArray(stride * 1200) { i ->
            val x = i % stride
            val y = i / stride
            val row = if (y in top until 1140) y + offset else y
            val base = (row * 17881 + x * 421) xor (row * 1031)
            val color = when {
                noise && y in 31..235 -> x * 7019
                noise && x in 82..102 && y in 900..980 -> y * x
                else -> base
            }
            -0x1000000 or (color and 0xFFFFFF)
        }
        return PixelSlice(pixels, 320, 1200, stride, 14)
    }

    @Test fun lowerListWithAnimatedBadgeClockAndPaddedStride() {
        for (top in listOf(600, 750, 855)) {
            val first = frame(0, top)
            for (d in listOf(5, 42, 193)) {
                val result = matcher.match(first, frame(d, top, true), expectedDeltaY = 210)
                assertEquals("top=$top delta=$d", d, result.deltaY)
                assertEquals(1140, result.movingBottom)
            }
        }
    }

    @Test fun manualScrollInSmallLowerListIsNotMistakenForAnimation() {
        val first = frame(0, 870)
        val second = frame(108, 870)
        val analyzer = ManualFrameAnalyzer(matcher)
        assertFalse(analyzer.samePosition(first, second))
        assertEquals(ManualFrameAnalyzer.Motion.Forward(108),
            analyzer.analyze(first, second, analyzer.changedRegions(first, first), analyzer.changedRegions(second, second)))
        assertEquals(1140, analyzer.scrollingBottom)
    }

    @Test fun sparseTextAndRecurringDividersInLowerHalf() {
        val w = 360
        fun list(offset: Int) = PixelSlice(IntArray(w * 1200) { i ->
            val y = i / w
            val x = i % w
            val row = y + offset
            val item = row / 84
            when {
                y !in 610 until 1120 -> 0xFF242730.toInt()
                row % 84 == 0 -> 0xFF333444.toInt()
                row % 84 in 17..40 && x in 62..(171 + (item * 37 % 140)) &&
                    (x + item * 3) % 13 < 7 -> 0xFFACA6BA.toInt()
                else -> 0xFF10121A.toInt()
            }
        }, w, 1200)
        for (d in listOf(98, 205, 77)) {
            val match = matcher.match(list(0), list(d), expectedDeltaY = 224)
            assertEquals(d, match.deltaY)
            assertTrue(match.movingTop >= 610)
        }
    }

    @Test fun paleFooterOverSparseListWithSystemBar() {
        val width = 320
        fun screen(offset: Int) = PixelSlice(IntArray(width * 1200) { i ->
            val y = i / width
            val x = i % width
            val row = y + offset
            val item = row / 84
            when {
                y < 180 || y >= 1160 -> 0xff343442.toInt()
                offset == 0 && y >= 1000 -> if (y in 1050..1090 && x % 80 in 30..50)
                    0xff656588.toInt() else -1
                row % 84 in 20..44 && x in 12..(130 + item * 31 % 150) &&
                    (x + item * 11) % 15 < 7 -> 0xff172635.toInt()
                else -> -1
            }
        }, width, 1200)
        for (d in listOf(190, 337, 448)) {
            val result = matcher.match(screen(0), screen(d), expectedDeltaY = d)
            assertEquals(d, result.deltaY)
            assertTrue("d=$d cut=${result.movingBottom}", result.movingBottom in (180 + d)..1000)
            val manual = ManualFrameAnalyzer(matcher)
            assertEquals(ManualFrameAnalyzer.Motion.Forward(d), manual.analyze(screen(0), screen(d)))
            assertTrue(manual.scrollingBottom in (180 + d)..1000)
        }
    }

    @Test fun noMotionCannotAdvanceEvenWithPreviousStroke() {
        val first = frame(35, 705)
        val result = matcher.match(first, frame(35, 705), priorDeltaY = 310, expectedDeltaY = 330)
        assertTrue(result.isBottomReached)
        assertEquals(0, result.deltaY)
    }
}
