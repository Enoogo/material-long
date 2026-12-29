package com.enoogo.materiallong.engine

import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.engine.model.PixelSlice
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

class CollapsingChromeTest {
    @get:Rule val folder = TemporaryFolder()
    private val width = 132
    private val height = 620
    private val page = Random(6001).let { random -> IntArray(width * 4500) { random.nextInt() or -0x1000000 } }
    private val matcher = ContinuousMatcher(ManualFrameAnalyzer(OverlapMatcher()))
    private data class Viewport(val scroll: Int, val head: Int, val foot: Int)

    private fun frame(v: Viewport): PixelSlice {
        val stride = width + 20
        val pixels = IntArray(stride * height)
        for (y in 0 until height) for (x in 0 until width) {
            pixels[y * stride + x + 8] = when {
                y < v.head -> 0xff217100.toInt() + v.head
                y >= height - v.foot -> 0xffc35800.toInt() + v.foot
                else -> page[(y - v.head + v.scroll) * width + x]
            }
        }
        return PixelSlice(pixels, width, height, stride, 8)
    }

    private fun verify(image: TestPng, first: Viewport, last: Viewport, top: Int = 0, bottom: Int = height) {
        val expectedHeight = bottom - top + last.scroll + first.head - last.head
        assertEquals(width, image.width)
        assertEquals(expectedHeight, image.height)
        for (y in 0 until expectedHeight) for (x in 0 until width) {
            val documentY = y + top - first.head
            val expected = when {
                documentY < 0 -> 0xff217100.toInt() + first.head
                documentY >= last.scroll + height - last.head - last.foot -> 0xffc35800.toInt() + last.foot
                else -> page[documentY * width + x]
            }
            assertEquals("pixel $x, $y", expected, image.getRGB(x,y))
        }
    }

    private suspend fun record(
        frames: List<Viewport>, top: Int = 0, bottom: Int = height, extend: Boolean = false
    ): TestPng {
        var index = 0
        lateinit var engine: MaterialLongEngine
        val source = object : FrameCapturer {
            override val fullHeightMode = extend
            override val contentTopInScreen = top
            override val contentBottomInScreen = bottom
            override fun setCaptureSpan(span: CaptureSpan) {
                assertEquals(if (extend) CaptureSpan.FULL else CaptureSpan.BAND, span)
            }
            override suspend fun captureFrame(): PixelSlice {
                val screen = frame(frames[index++])
                if (index == frames.size) engine.stop()
                return if (extend) screen else screen.crop(top, bottom - top)
            }
        }
        engine = MaterialLongEngine(OverlapMatcher(), null, TileStore(folder.newFolder(), 128, true), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals())
        assertEquals(CaptureCompletion.USER_STOPPED, engine.completionReason)
        return decodeTestPng(ByteArrayOutputStream().also { StreamingPngAssembler().assemble(tiles, it) }.toByteArray())
    }

    @Test fun bothBarsCollapseInStagesAndFinalFooterRemainsOnce() = runTest {
        val frames = listOf(Viewport(0, 163, 138), Viewport(68, 110, 90), Viewport(180, 54, 21),
            Viewport(430, 54, 21), Viewport(547, 54, 21))
        verify(record(frames), frames.first(), frames.last())
    }

    @Test fun footerFinishingItsAnimationAfterTheLastScrollUsesLatestPixels() = runTest {
        val frames = listOf(Viewport(0, 95, 124), Viewport(172, 95, 124), Viewport(172, 95, 0))
        verify(record(frames), frames.first(), frames.last())
        verify(record(frames, 120, 480, true), frames.first(), frames.last())
    }

    @Test fun automaticSlideSurvivesFirstFrameLayoutChange() = runTest {
        val frames = listOf(Viewport(0, 172, 152), Viewport(78, 102, 94), Viewport(210, 45, 0),
            Viewport(383, 45, 0), Viewport(587, 45, 0), Viewport(701, 45, 0))
        var index = 0
        val dispatcher = object : GestureDispatcher {
            override fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean {
                launch {
                    repeat(2) { delay(160); index = minOf(index + 1, frames.lastIndex) }
                    callback(true)
                }
                return true
            }
            override fun sendCancelGesture() = true
        }
        val source = object : FrameCapturer {
            override suspend fun captureFrame() = frame(frames[index])
        }
        val engine = MaterialLongEngine(OverlapMatcher(), AntiFlingController(dispatcher), TileStore(folder.root), source)
        val tiles = engine.startContinuousWeaving(ScrollSignals(), ControlledScrollCommand(66f, 490f, 66f, 210f))
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        assertEquals(frames.lastIndex, index)
        verify(decodeTestPng(ByteArrayOutputStream().also { StreamingPngAssembler().assemble(tiles, it) }.toByteArray()),
            frames.first(), frames.last())
    }

    @Test fun narrowSelectionExtendsOnlyVerticallyAndCanBeDisabled() = runTest {
        val frames = listOf(Viewport(0, 90, 94), Viewport(142, 90, 0), Viewport(340, 90, 0))
        verify(record(frames, 122, 468, true), frames.first(), frames.last())
        verify(record(frames, 122, 468, false), frames.first(), frames.last(), 122, 468)
    }

    @Test fun firstGestureCanCloseATallFooterBeforeTheListMoves() = runTest {
        val frames = listOf(Viewport(0, 93, 180), Viewport(0, 93, 0),
            Viewport(127, 93, 0), Viewport(251, 93, 0))
        verify(record(frames), frames.first(), frames.last())
    }

    @Test fun changedEdgesCannotHideAnInteriorContradictionOrReverse() {
        val start = frame(Viewport(0, 140, 120))
        val after = frame(Viewport(92, 60, 12))
        assertEquals(172, matcher.find(start, after)?.delta)
        assertNull(matcher.find(after, start))
        assertNull(matcher.find(start, frame(Viewport(1500, 60, 12))))
        for (y in 148 until 184) for (x in 24 until 86) after.pixels[after.offset + y * after.stride + x] = -1
        assertNull(matcher.find(start, after))
    }
}
