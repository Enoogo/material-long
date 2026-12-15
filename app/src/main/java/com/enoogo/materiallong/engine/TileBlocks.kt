package com.enoogo.materiallong.engine

import com.enoogo.materiallong.engine.model.TileMetadata
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** MLZ1: independent zlib streams prefixed by big-endian lengths. Seek past unused
 * blocks when zoomed out. Only a block and its compressed form live in memory. */
internal class TileBlocks(width: Int) {
    private val rowBytes = width * 4
    private val block = ByteArray(rowBytes * ROWS)
    private val packed = ByteArray(block.size + block.size / 8 + 128)
    private var used = 0

    fun append(row: ByteArray, output: DataOutputStream) {
        row.copyInto(block, used, 0, rowBytes)
        used += rowBytes
        if (used == block.size) flush(output)
    }

    fun flush(output: DataOutputStream) {
        if (used == 0) return
        val encoder = Deflater(Deflater.BEST_SPEED)
        try {
            encoder.setInput(block, 0, used)
            encoder.finish()
            var size = 0
            while (!encoder.finished()) {
                val count = encoder.deflate(packed, size, packed.size - size)
                if (count == 0) throw IOException("Cannot compress tile")
                size += count
            }
            output.writeInt(size)
            output.write(packed, 0, size)
            used = 0
        } finally {
            encoder.end()
        }
    }

    fun read(file: RandomAccessFile, tile: TileMetadata, from: Int, endExclusive: Int, step: Int,
             consume: (Int, ByteArray, Int) -> Unit) {
        val decoder = Inflater()
        try {
            var row = from
            var top = tile.startY
            while (row < endExclusive) {
                val size = file.readInt()
                if (size !in 1..packed.size) throw IOException("Invalid tile block size")
                val end = minOf(tile.startY + tile.height, top + ROWS)
                if (row >= end) {
                    file.seek(file.filePointer + size)
                } else {
                    file.readFully(packed, 0, size)
                    decoder.reset()
                    decoder.setInput(packed, 0, size)
                    val expected = (end - top) * rowBytes
                    var n = 0
                    while (!decoder.finished() && n < expected) {
                        val count = decoder.inflate(block, n, expected - n)
                        if (count == 0) break
                        n += count
                    }
                    if (n != expected || !decoder.finished() || decoder.remaining != 0)
                        throw EOFException("Incomplete tile block")
                    while (row < minOf(end, endExclusive)) {
                        consume(row, block, (row - top) * rowBytes)
                        row += step
                    }
                }
                top = end
            }
        } catch (error: DataFormatException) {
            throw IOException("Damaged tile block", error)
        } finally {
            decoder.end()
        }
    }

    private companion object { const val ROWS = 64 }
}

/** The committed length is part of the atomic rename, so truncation is detectable
 * without inflating the whole draft on startup. Older drafts use raw ARGB. */
internal fun TileMetadata.isComplete(): Boolean {
    val expected = if (file.extension == "mlz1")
        file.nameWithoutExtension.substringAfterLast('_').toLongOrNull() ?: return false
    else width.toLong() * height * 4
    return expected > 0 && file.isFile && file.length() == expected
}

internal fun TileMetadata.readRows(from: Int, endExclusive: Int, step: Int = 1, blocks: TileBlocks? = null,
                                   consume: (Int, ByteArray, Int) -> Unit) {
    require(from >= startY && endExclusive <= startY + height && step > 0)
    RandomAccessFile(file, "r").use { input ->
        if (file.extension == "mlz1") {
            (blocks ?: TileBlocks(width)).read(input, this, from, endExclusive, step, consume)
        } else {
            val row = ByteArray(width * 4)
            for (y in from until endExclusive step step) {
                if (y == from || step != 1) input.seek((y - startY).toLong() * row.size)
                input.readFully(row)
                consume(y, row, 0)
            }
        }
    }
}
