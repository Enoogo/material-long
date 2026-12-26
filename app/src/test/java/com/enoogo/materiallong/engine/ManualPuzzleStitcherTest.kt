package com.enoogo.materiallong.engine

import com.enoogo.materiallong.data.draft.DraftStore
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.repository.MaterialLongRepository
import com.enoogo.materiallong.engine.model.PixelSlice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class ManualPuzzleStitcherTest {
    @get:Rule val folder = TemporaryFolder()
    private val width = 96
    private fun pixel(y: Int, x: Int) = (y * 0x59b33d + x * 7919) or 0xff000000.toInt()
    private fun image(height: Int, row: (Int, Int) -> Int) =
        PixelSlice(IntArray(width * height) { row(it / width, it % width) }, width, height)
    private fun page(offset: Int, height: Int = 480) = image(height) { y, x -> pixel(offset + y, x) }

    private suspend fun checkPng(inputs: List<PixelSlice>, expected: PixelSlice, plain: Int = 0, skipped: Int = 0) {
        val progress = mutableListOf<Int>()
        val store = TileStore(folder.root, chunkTargetHeight = 127, compressed = true)
        val result = ManualPuzzleStitcher(store).stitch(inputs.size, inputs::get, progress::add)
        assertEquals((1..inputs.size).toList(), progress)
        assertEquals(plain, result.plainJoins)
        assertEquals(skipped, result.duplicates)
        val stream = ByteArrayOutputStream()
        StreamingPngAssembler().assemble(result.tiles, stream)
        val png = decodeTestPng(stream.toByteArray())
        assertEquals(expected.height, png.height)
        assertEquals(width, png.width)
        for (y in 0 until png.height) for (x in 0 until width)
            assertEquals(expected.getPixel(x, y), png.getRGB(x, y))
    }

    @Test fun differentHeightsShortOverlapAndDuplicate() = runTest {
        checkPng(listOf(page(0), page(221), page(221), page(398, 540), page(895, 320)),
            page(0, 1215), skipped = 1)
    }

    @Test fun duplicateAtEndKeepsTheLastFooterAndReportsCompletionOnce() = runTest {
        checkPng(listOf(page(0), page(313), page(313)), page(0, 793), skipped = 1)
    }

    @Test fun fixedHeaderAndFooterAppearOnce() = runTest {
        fun frame(offset: Int, h: Int) = image(h) { y, x ->
            when {
                y < 86 -> pixel(y - 100, x)
                y >= h - 58 -> pixel(5000 + y - h, x)
                else -> pixel(offset + y, x)
            }
        }
        checkPng(listOf(frame(0, 480), frame(210, 480), frame(361, 480)), frame(0, 841))
    }

    @Test fun disappearingToolbarDoesNotHideRows() = runTest {
        val first = image(480) { y, x -> if (y >= 408) -1 else pixel(y, x) }
        checkPng(listOf(first, page(152), page(362)), page(0, 842))
    }

    @Test fun changingOverlaysAtBothEndsLeaveOnlyFirstHeaderAndLastFooter() = runTest {
        val height = 860
        val offsets = listOf(0, 515, 792)
        // Variable-length lines separated by wide blank margins. The edge controls
        // obscure the underlying text differently in each screenshot.
        fun body(y: Int, x: Int): Int {
            val line = y / 27
            val ink = y % 27 < 16 && x in 6..(28 + line * 23 % 57) &&
                (pixel(y, x) ushr 11 and 7) < 4
            return if (ink) 0xffdddddd.toInt() else 0xff000000.toInt()
        }
        for (light in listOf(false, true)) {
            fun frame(index: Int, y: Int, x: Int): Int {
                val color = when {
                    y < 117 || y >= height - 94 -> pixel(y + 5000 + index * 91, x)
                    else -> body(y + offsets[index], x)
                }
                return if (light) color xor 0xffffff else color
            }
            val frames = offsets.indices.map { index -> image(height) { y, x -> frame(index, y, x) } }
            val expected = image(height + offsets.last()) { y, x ->
                if (y < height - 94) frame(0, y, x)
                else if (y < offsets[1] + height - 94) frame(1, y - offsets[1], x)
                else frame(2, y - offsets[2], x)
            }
            checkPng(frames, expected)
        }
    }

    @Test fun pinnedBarsWithoutSharedBodyDoNotCreateAJoin() = runTest {
        fun screen(n: Int) = image(720) { y, x ->
            if (y < 120 || y > 630) pixel(y, x) else pixel(y + n * 2000, x)
        }
        val a = screen(0)
        val b = screen(1)
        checkPng(listOf(a, b), PixelSlice(a.pixels + b.pixels, width, 1440), plain = 1)
    }

    @Test fun matchingOffsetWithAChangingBottomButtonCutsInsideTheBody() = runTest {
        val first = image(720) { y, x ->
            if (y in 650..684 && x in 13..45) -1 else pixel(y, x)
        }
        val second = page(237, 720)
        val seam = checkNotNull(ImportedImageMatcher.find(first, second))
        assertEquals(237, seam.endFirst - seam.startSecond)
        assertTrue(seam.endFirst < 650)
        checkPng(listOf(first, second), page(0, 957))
    }

    @Test fun blackAndUnrelatedInputsAreKeptInFull() = runTest {
        checkPng(listOf(page(0), image(480) { _, _ -> 0xff000000.toInt() }, page(800), page(2800)),
            image(1920) { y, x -> when {
                y < 480 -> pixel(y, x)
                y < 960 -> 0xff000000.toInt()
                y < 1440 -> pixel(y - 960 + 800, x)
                else -> pixel(y - 1440 + 2800, x)
            } }, plain = 3)
    }

    @Test fun draftIsReplacedOnlyAfterNewTilesAreValidated() = runTest {
        val storage = DraftStore(folder.root)
        val repo = MaterialLongRepository(storage)
        assertTrue(repo.setCaptureMode(CaptureMode.STITCH))
        fun tiles(offset: Int) = TileStore(storage.tilesDirectory, compressed = true).apply {
            appendStrip(page(offset))
        }.finalizeTiles()
        val first = repo.commitStitch(null, tiles(0))
        val next = tiles(180)
        assertTrue(runCatching { repo.commitStitch(null, next) }.isFailure)
        assertTrue(runCatching { repo.commitStitch(first, emptyList()) }.isFailure)
        assertEquals(first, repo.draft.value)
        assertEquals(first.id, storage.load()?.id)
        val replaced = repo.commitStitch(first, next)
        assertFalse(first.tiles.single().file.exists())
        assertEquals(replaced.id, storage.load()?.id)
    }
}
