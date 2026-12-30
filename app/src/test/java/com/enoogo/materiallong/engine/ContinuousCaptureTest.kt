package com.enoogo.materiallong.engine

import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.engine.model.TileMetadata
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.service.gesture.GestureDispatcher
import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class ContinuousCaptureTest {
    @get:Rule val folder = TemporaryFolder()
    private val width = 112
    private val height = 420
    private val header = 86
    private val footer = 52
    private val page = Random(771).let { rng -> IntArray(width * 4000) { rng.nextInt() or -0x1000000 } }

    private fun frame(offset: Int): PixelSlice = PixelSlice(IntArray(width * height) { index ->
        when (index / width) {
            in 0 until header -> -123456
            in height - footer until height -> -654321
            else -> page[offset * width + index]
        }
    }, width, height)

    private fun verify(tiles: List<TileMetadata>, shift: Int) {
        val png = decodeTestPng(ByteArrayOutputStream().also { StreamingPngAssembler().assemble(tiles, it) }.toByteArray())
        assertEquals(height + shift, png.height)
        for (y in 0 until png.height) for (x in 0 until width) {
            val expected = when {
                y < header -> -123456
                y >= png.height - footer -> -654321
                else -> page[y * width + x]
            }
            assertEquals("row $y x $x", expected, png.getRGB(x, y))
        }
    }

    @Test fun movingFramesWithNoStationaryPairsKeepTheExactFirstAndLastRow() = runTest {
        // Includes one-pixel motions, a reverse swipe, a stale buffer and a
        // very long pause. The last frame does not have a stable duplicate.
        val positions = listOf(0, 1, 18, 63, 172, 163, 172, 231, 325, 404, 540, 605, 606)
        var sample = 0
        val source = object : FrameCapturer {
            override val fullHeightMode = true
            override val contentTopInScreen = 62
            override fun setCaptureSpan(span: CaptureSpan) {
                assertEquals(if (sample == 0) CaptureSpan.FIRST else CaptureSpan.LAST, span)
            }
            override fun takeSingleScreenTail() = frame(0).crop(388, height - 388)
            override suspend fun captureFrame(): PixelSlice {
                if (sample == 7) delay(15000)
                val image = frame(positions[sample++])
                return if (sample == 1) image.crop(0, 388) else image.crop(62, height - 62)
            }
        }
        val engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.root, 128, true), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals()) {
            if (sample == positions.size) engine.stop()
        }
        assertEquals(CaptureCompletion.USER_STOPPED, engine.completionReason)
        verify(tiles, 606)
    }

    @Test fun repeatedSectionsWithSmallUniqueLabelsDoNotHideAShortFinalMovement() {
        val matcher = ContinuousMatcher(ManualFrameAnalyzer(OverlapMatcher()))
        fun list(offset: Int): PixelSlice {
            val pixels = frame(offset)
            for (y in header until height - footer) {
                val row = (offset + y) % 89
                for (x in 0 until width) {
                    val uniqueLabel = row < 15 && x in 20..42
                    pixels.pixels[y * width + x] = if (uniqueLabel) page[(offset + y) * width + x] else page[row * width + x]
                }
            }
            return pixels
        }
        for (step in listOf(1, 19, 20, 113, 148, 172)) {
            assertEquals(step, matcher.find(list(0), list(step))?.delta)
            assertNull(matcher.find(list(step), list(0)))
        }
        assertNull(matcher.find(list(0), list(997)))
    }

    @Test fun fastFlingAndMultiFrameBottomBounceExportTheSettledPixels() = runTest {
        // The last 12 px arrive as three small reverse offsets at the bottom.
        val offsets = listOf(0, 249, 496, 720, 810, 822, 819, 815, 810)
        var time = 0L
        var index = 0
        val signals = ScrollSignals { time }
        val source = object : FrameCapturer {
            override val supportsReadAhead = true
            override val sampleIntervalMs = 16L
            override suspend fun captureFrame() = error("use stream")
            override suspend fun sampleFrame(): FrameSample {
                time += 100
                if (index >= offsets.size) {
                    check(time < 4_000) { "Bottom not recognized" }
                    return FrameSample.NoNewFrame
                }
                val offset = offsets[index++]
                signals.scroll(offset, 810, -1, -1)
                return FrameSample.Available(frame(offset))
            }
        }
        val engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.root, 128, true), source)
        val tiles = engine.startContinuousWeaving(signals)
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        verify(tiles, 810)
    }

    @Test fun aStretchedLastScreenIsReplacedWithTheSettledRowsWithoutRewritingTheSeam() = runTest {
        val stretched = frame(181)
        val end = height - footer
        for (y in end - 1 downTo 190) {
            val original = y - (y - 188) / 14
            stretched.pixels.copyInto(stretched.pixels, y * width, original * width, (original + 1) * width)
        }
        val samples = listOf(frame(0), stretched, frame(169))
        var index = 0
        lateinit var engine: MaterialLongEngine
        val source = object : FrameCapturer {
            override suspend fun captureFrame(): PixelSlice {
                if (index == samples.lastIndex) engine.stop()
                return samples[index++]
            }
        }
        engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.root, 128, true), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals())
        assertEquals(CaptureCompletion.USER_STOPPED, engine.completionReason)
        verify(tiles, 169)
    }

    @Test fun movingEdgeDoesNotEraseTheVoteForAShortOverlap() {
        val matcher = ContinuousMatcher(ManualFrameAnalyzer(OverlapMatcher()))
        fun edge(offset: Int): PixelSlice = frame(offset).also {
            for (y in header until height - footer) {
                // x=6 is part of the old row key, but outside the document.
                it.pixels[y * width + 6] = -0x1000000 or (offset * 1077 + y)
            }
        }
        assertEquals(250, matcher.find(edge(0), edge(250))?.delta)
        assertNull(matcher.find(edge(250), edge(0)))
        assertNull(matcher.find(edge(0), edge(400)))
    }

    @Test fun framesAreStitchedDuringAutomaticGesturesAndTwoEmptyStrokesConfirmTheEnd() = runTest {
        var offset = 0
        var dragging = false
        var strokes = 0
        var duringMotion = 0
        val driver = object : GestureDispatcher {
            override fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean {
                strokes++
                launch {
                    dragging = true
                    repeat(7) { delay(75); offset = minOf(681, offset + 41) }
                    dragging = false
                    callback(true)
                }
                return true
            }
            override fun sendCancelGesture() = true
        }
        val source = object : FrameCapturer {
            override suspend fun captureFrame() = frame(offset)
        }
        val engine = MaterialLongEngine(OverlapMatcher(), AntiFlingController(driver), TileStore(folder.root), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals(), ControlledScrollCommand(50f, 300f, 50f, 100f)) {
            if (dragging) duringMotion++
        }
        assertTrue(duringMotion > 10)
        assertEquals(5, strokes)
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        verify(tiles, 681)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun nextDragDoesNotWaitForTheNextScreenReadOrHold() = runTest {
        var offset = 0
        val starts = mutableListOf<Long>()
        val dispatcher = object : GestureDispatcher {
            override fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean {
                assertEquals(0L, command.holdDurationMs)
                assertTrue(command.moveDurationMs < 1380L)
                starts.add(testScheduler.currentTime)
                launch {
                    repeat(9) {
                        delay(100)
                        offset = minOf(450, offset + 25)
                    }
                    callback(true)
                }
                return true
            }
            override fun sendCancelGesture() = true
        }
        val source = object : FrameCapturer {
            override val sampleIntervalMs = 370L
            override suspend fun captureFrame(): PixelSlice {
                val captured = frame(offset)
                delay(58)
                return captured
            }
        }
        val engine = MaterialLongEngine(OverlapMatcher(), AntiFlingController(dispatcher), TileStore(folder.root), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals(), ControlledScrollCommand(56f, 330f, 56f, 150f))
        // The simulated driver takes 9 × 100 ms, independent of its command.
        assertEquals(900L, starts[1] - starts[0])
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        verify(tiles, 450)
    }

    @Test fun manualBottomNeedsEvidenceAndSettlingAndResetsOnMovement() {
        var now = 0L
        val events = ScrollSignals { now }
        events.moved()
        now += 30000
        assertFalse(events.atBottom())
        events.contact()
        now += 1200
        assertFalse(events.atBottom())
        events.contact()
        now += 1200
        assertTrue(events.atBottom())
        events.moved()
        assertFalse(events.atBottom())
        events.scroll(300, 300, -1, -1)
        now += 200
        events.scroll(300, 600, -1, -1)
        now += 2000
        assertFalse(events.atBottom())
        events.scroll(600, 600, -1, -1)
        now += 1100
        assertTrue(events.atBottom())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun automaticCaptureWaitsForTheLastFrameWithoutDraggingAgainstAReportedEnd() = runTest {
        val signals = ScrollSignals { testScheduler.currentTime }
        var offset = 0
        var gestures = 0
        val dispatcher = object : GestureDispatcher {
            override fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean {
                gestures++
                launch {
                    for (position in listOf(41, 81, 120)) {
                        delay(190)
                        offset = position
                        signals.scroll(position, 120, -1, -1)
                    }
                    callback(true)
                }
                return true
            }
            override fun sendCancelGesture() = true
        }
        val source = object : FrameCapturer {
            override val sampleIntervalMs = 370L
            override suspend fun captureFrame() = frame(offset)
        }
        val engine = MaterialLongEngine(OverlapMatcher(), AntiFlingController(dispatcher), TileStore(folder.root), source)
        val tiles = engine.startContinuousWeaving(signals, ControlledScrollCommand(56f, 330f, 56f, 150f))
        assertEquals(1, gestures)
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        verify(tiles, 120)
    }

    @Test fun partiallyVisibleLastItemIsNotEnoughToEndAReadingPause() {
        var now = 0L
        val events = ScrollSignals { now }
        events.moved()
        events.scroll(-1, -1, 19, 20)
        now += 5000
        assertFalse(events.atBottom())
        events.contact()
        events.moved()
        now += 5000
        assertFalse(events.atBottom())
        events.contact()
        now += 1500
        assertTrue(events.atBottom())
    }

    @Test fun manualEndSignalFinalizesEvenWhenTheDisplayStopsSendingFrames() = runTest {
        var time = 0L
        val signals = ScrollSignals { time }
        val source = object : FrameCapturer {
            override suspend fun captureFrame() = error("use stream")
            override suspend fun sampleFrame(): FrameSample {
                time += 200
                return when (time) {
                    200L -> FrameSample.Available(frame(0))
                    400L -> { signals.scroll(123, 123, -1, -1); FrameSample.Available(frame(123)) }
                    else -> FrameSample.NoNewFrame
                }
            }
        }
        val engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.root), source)
        val tiles = engine.startContinuousWeaving(signals)
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        verify(tiles, 123)
    }

    @Test fun gapAndRevocationKeepTheLastConfirmedTail() = runTest {
        for (end in listOf(CaptureCompletion.PERMISSION_LOST, CaptureCompletion.USER_STOPPED)) {
            var index = 0
            lateinit var engine: MaterialLongEngine
            val source = object : FrameCapturer {
                override suspend fun captureFrame() = error("use stream")
                override suspend fun sampleFrame(): FrameSample = when (index++) {
                    0 -> FrameSample.Available(frame(0))
                    1 -> FrameSample.Available(frame(75))
                    2 -> FrameSample.Available(frame(1730))
                    else -> { engine.stop(end); FrameSample.NoNewFrame }
                }
            }
            engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.newFolder()), source)
            val tiles = engine.startContinuousWeaving(ScrollSignals())
            assertEquals(if (end == CaptureCompletion.USER_STOPPED) CaptureCompletion.ALIGNMENT_FAILED else end,
                engine.completionReason)
            verify(tiles, 75)
        }
    }
}
