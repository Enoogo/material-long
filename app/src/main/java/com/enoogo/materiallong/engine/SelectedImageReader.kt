package com.enoogo.materiallong.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.enoogo.materiallong.engine.model.PixelSlice
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** ImageDecoder applies EXIF orientation and scales before allocating the output bitmap. */
internal class SelectedImageReader(private val resolver: ContentResolver) {
    class Unreadable(val index: Int, cause: Throwable) : IOException(cause)
    class TooLarge(val index: Int) : IOException()

    // Leave room for the previous and current ARGB arrays, the decoder and the UI.
    private val pixelBudget = minOf(12_000_000L, Runtime.getRuntime().maxMemory() / 32)
    private var width = 0

    fun read(uri: Uri, index: Int): PixelSlice {
        try {
            val source = ImageDecoder.createSource(resolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val size = info.size
                val aspect = size.height.toDouble() / size.width
                if (width == 0) {
                    width = minOf(size.width, 4096, sqrt(pixelBudget / aspect).toInt()).coerceAtLeast(32)
                }
                val height = (width * aspect).roundToInt().coerceAtLeast(1)
                if (height > 32768 || width.toLong() * height > pixelBudget + width) throw TooLarge(index)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(width, height)
            }
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return PixelSlice(pixels, bitmap.width, bitmap.height)
            } finally {
                bitmap.recycle()
            }
        } catch (error: TooLarge) {
            throw error
        } catch (error: Exception) {
            throw Unreadable(index, error)
        } catch (_: OutOfMemoryError) {
            throw TooLarge(index)
        }
    }

    companion object {
        fun thumbnail(resolver: ContentResolver, uri: Uri): Bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val size = info.size
                val scale = minOf(1.0, 224.0 / maxOf(size.width, size.height))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(maxOf(1, (size.width * scale).roundToInt()),
                    maxOf(1, (size.height * scale).roundToInt()))
            }
    }
}
