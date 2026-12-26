package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.engine.model.TileMetadata
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Feed ordered, equally wide images into the same compressed tiles used by screen capture. */
internal class ManualPuzzleStitcher(private val store: TileStore) {
    data class Result(val tiles: List<TileMetadata>, val plainJoins: Int, val duplicates: Int)

    suspend fun stitch(
        count: Int,
        read: (index: Int) -> PixelSlice,
        onProgress: (Int) -> Unit = {}
    ): Result {
        require(count >= 2)
        val context = currentCoroutineContext()
        var anchor: PixelSlice? = null
        var start = 0
        var plainJoins = 0
        var duplicates = 0

        fun write(frame: PixelSlice, end: Int) {
            // Bound the time until a cancellation is observed, even on a very tall input.
            for (y in start until end step 256) {
                context.ensureActive()
                store.appendStrip(frame.crop(y, minOf(256, end - y)))
            }
        }

        for (index in 0 until count) {
            context.ensureActive()
            val next = read(index)
            require(next.height > 0)
            context.ensureActive()
            if (!store.hasSpace(32L * 1024 * 1024, next.width.toLong() * next.height * 4)) {
                throw IOException("Insufficient storage for the long image")
            }
            val previous = anchor
            if (previous != null) {
                require(next.width == previous.width)
                // Flat colors, including black, are valid images. Only skip exact duplicates.
                if (previous == next) {
                    duplicates++
                    if (index < count - 1) onProgress(index + 1)
                    continue
                }
                val seam = ImportedImageMatcher.find(previous, next, start)
                if (seam == null) {
                    write(previous, previous.height)
                    start = 0
                    plainJoins++
                } else {
                    // Defer the remaining rows until the next pair. This keeps the first
                    // header and the final footer, even if a toolbar disappears in between.
                    write(previous, seam.endFirst)
                    start = seam.startSecond
                }
            }
            anchor = next
            if (index < count - 1) onProgress(index + 1)
        }
        val last = checkNotNull(anchor)
        write(last, last.height)
        val tiles = store.finalizeTiles()
        onProgress(count)
        return Result(tiles, plainJoins, duplicates)
    }
}
