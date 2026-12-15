package com.enoogo.materiallong.engine

import com.enoogo.materiallong.data.draft.DraftStore
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.domain.model.Draft
import com.enoogo.materiallong.domain.model.ImageRect
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.service.capture.ScreenshotAttempt
import com.enoogo.materiallong.service.capture.captureWithRetry
import com.enoogo.materiallong.service.capture.screenshotError
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.service.gesture.GestureDispatcher
import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.InflaterInputStream

class LongCaptureTest {
    @get:Rule val folder = TemporaryFolder()

    private fun color(y: Int) = (y * 0x59b33d) or 0xff000000.toInt()

    @Test fun longPageWithLoadingPauseSurvivesRestartAndExportsOnePng() = runTest {
        val width = 1080
        val height = 120_123
        val screen = 2365
        // Replay the 44 accepted offsets before the reported 31,571 px interruption.
        val deltas = intArrayOf(
            406, 671, 670, 670, 671, 670, 671, 670, 671, 670, 669, 671, 670, 671, 670,
            671, 668, 670, 671, 670, 671, 670, 671, 664, 670, 671, 670, 666, 670, 671,
            666, 671, 670, 671, 670, 671, 670, 671, 664, 671, 670, 671, 664, 671
        )
        var offset = 0
        var gestures = 0
        var attemptsAt45 = 0
        var allocations = 0
        val dispatcher = object : GestureDispatcher {
            override fun sendGesture(command: ControlledScrollCommand, callback: (Boolean) -> Unit): Boolean {
                gestures++
                if (gestures == 45) assertEquals(31_571, offset + screen)
                if (gestures == 46) assertEquals(4, attemptsAt45)
                // At 55 the page stalls. At 63 a cancelled gesture does not move
                // the page. At 78 the cancellation comes after a partial scroll.
                val step = when (gestures) {
                    55, 63 -> 0
                    78 -> 245
                    else -> deltas.getOrNull(gestures - 1) ?: 670
                }
                offset = minOf(height - screen, offset + step)
                callback(gestures != 63 && gestures != 78)
                return true
            }
            override fun sendCancelGesture() = true
        }
        val capturer = object : FrameCapturer {
            private var spare: IntArray? = null
            override fun recycleFrame(frame: PixelSlice) { spare = frame.pixels }

            override suspend fun captureFrame(): PixelSlice {
                val sample = captureWithRetry {
                    if (gestures == 45) {
                        when (++attemptsAt45) {
                            1 -> return@captureWithRetry screenshotError(1)
                            2 -> return@captureWithRetry screenshotError(3)
                            3 -> return@captureWithRetry ScreenshotAttempt.Failure("copyHardwareBitmap")
                        }
                    }
                    val pixels = spare ?: IntArray(width * screen).also { allocations++ }
                    spare = null
                    repeat(screen) { y -> pixels.fill(color(offset + y), y * width, (y + 1) * width) }
                    ScreenshotAttempt.Image(PixelSlice(pixels, width, screen))
                }
                return (sample as FrameSample.Available).frame
            }
        }
        val drafts = DraftStore(folder.root)
        var checkpoints = 0
        val store = TileStore(drafts.tilesDirectory, compressed = true) {
            drafts.save(Draft("long", it, completion = CaptureCompletion.INTERRUPTED))
            checkpoints++
        }
        val engine = MaterialLongEngine(OverlapMatcher(screenDensity = 2.5f),
            AntiFlingController(dispatcher), store, capturer)
        val tiles = engine.startWeaving()
        assertEquals(CaptureCompletion.COMPLETED, engine.completionReason)
        assertEquals(height, store.currentHeightPx)
        assertEquals(4, attemptsAt45)
        assertEquals(3, allocations)
        assertTrue(checkpoints < 10)
        val recovered = DraftStore(folder.root).load()!!
        assertEquals(tiles, recovered.tiles)
        val png = folder.newFile("long.png")
        png.outputStream().buffered().use { StreamingPngAssembler().assembleDraft(recovered, it) }
        val idat = folder.newFile("idat")
        DataInputStream(png.inputStream().buffered()).use { input ->
            assertEquals(8, input.skipBytes(8))
            idat.outputStream().buffered().use { packed ->
                while (true) {
                    val length = input.readInt()
                    val type = String(ByteArray(4).also(input::readFully), Charsets.US_ASCII)
                    when (type) {
                        "IHDR" -> {
                            assertEquals(width, input.readInt())
                            assertEquals(height, input.readInt())
                            assertEquals(5, input.skipBytes(5))
                        }
                        "IDAT" -> packed.write(ByteArray(length).also(input::readFully))
                        "IEND" -> { input.readInt(); break }
                        else -> fail(type)
                    }
                    input.readInt()
                }
                assertEquals(-1, input.read())
            }
        }
        DataInputStream(InflaterInputStream(idat.inputStream().buffered())).use { input ->
            val row = ByteArray(width * 4)
            for (y in 0 until height) {
                assertEquals(0, input.read())
                input.readFully(row)
                for (x in intArrayOf(0, width / 2, width - 1)) {
                    val i = x * 4
                    val actual = ((row[i + 3].toInt() and 255) shl 24) or
                        ((row[i].toInt() and 255) shl 16) or
                        ((row[i + 1].toInt() and 255) shl 8) or (row[i + 2].toInt() and 255)
                    assertEquals(color(y), actual)
                }
            }
            assertEquals(-1, input.read())
        }
        println("height=$height draftBytes=${tiles.sumOf { it.file.length() }} pngBytes=${png.length()} gestures=$gestures")
    }

    @Test fun croppedNoisyRowsAndTruncatedBlock() {
        val store = TileStore(folder.root, chunkTargetHeight = 139, compressed = true)
        val rng = java.util.Random(42)
        val pixels = IntArray(101 * 450) { rng.nextInt() }
        store.appendStrip(PixelSlice(pixels, 100, 450, stride = 101, offset = 1))
        val draft = Draft("noise", store.finalizeTiles())
        val out = ByteArrayOutputStream()
        StreamingPngAssembler().assembleDraft(draft, out, ImageRect(7, 93, 88, 341))
        val image = decodeTestPng(out.toByteArray())
        repeat(image.height) { y -> repeat(image.width) { x ->
            assertEquals(pixels[(y + 93) * 101 + 8 + x], image.getRGB(x, y))
        } }
        val sample = mutableListOf<Int>()
        draft.tiles.first().readRows(3, 139, 70) { y, _, _ -> sample.add(y) }
        assertEquals(listOf(3, 73), sample)
        val file = draft.tiles[1].file
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 1) }
        assertThrows(IOException::class.java) { StreamingPngAssembler().assembleDraft(draft, out) }
    }
}
