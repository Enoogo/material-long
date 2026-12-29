package com.enoogo.materiallong.engine

import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.enoogo.materiallong.engine.model.PixelSlice

/** Generated offline ScrollView content captured on Android 10; contains no personal app content. */
class ManualDeviceFrameTest {
    private fun frame(name: String): PixelSlice =
        DataInputStream(GZIPInputStream(javaClass.getResourceAsStream("/$name.argb.gz")).buffered()).use { input ->
            val width = input.readInt()
            val height = input.readInt()
            PixelSlice(IntArray(width * height) { input.readInt() }, width, height)
        }

    @Test fun skippedNativeParagraphsCannotBeJoinedThroughRepeatedText() {
        val first = frame("manual-chrome-candidate")
        val second = frame("manual-chrome-gap")
        val analyzer = ManualFrameAnalyzer(OverlapMatcher(screenDensity = 3f))
        assertEquals(ManualFrameAnalyzer.Motion.Unmatched,
            analyzer.analyze(first, second))
        assertNull(ImportedImageMatcher.find(first, second))
        assertNull(ContinuousMatcher(analyzer).find(first, second))
    }

    @Test fun animatedRepeatedParagraphsWithLargeChromeKeepTheirActualDirection() {
        val first = frame("manual-chrome-anchor")
        val second = frame("manual-chrome-candidate")
        val analyzer = ManualFrameAnalyzer(OverlapMatcher(screenDensity = 3f))
        val result = analyzer.analyze(first, second)
        // Section 3 ends at y=1733 before the swipe and y=906 afterwards.
        assertEquals(analyzer.lastDecisionDetails, ManualFrameAnalyzer.Motion.Forward(827), result)
        val seam = checkNotNull(ImportedImageMatcher.find(first, second))
        assertEquals(827, seam.endFirst - seam.startSecond)
    }

    @Test fun repeatedNativeParagraphsJoinInTheActualForwardDirection() {
        val first = frame("manual-anchor")
        val second = frame("manual-candidate")
        val result = ManualFrameAnalyzer(OverlapMatcher(screenDensity = 3f))
            .analyze(first, second)
        // Section 3's background starts at y=1634 in the anchor and y=442 after the swipe.
        assertEquals(ManualFrameAnalyzer.Motion.Forward(1192), result)
        val seam = checkNotNull(ImportedImageMatcher.find(first, second))
        assertEquals(1192, seam.endFirst - seam.startSecond)
    }
}
