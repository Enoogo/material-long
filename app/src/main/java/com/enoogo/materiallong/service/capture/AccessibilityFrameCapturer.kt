package com.enoogo.materiallong.service.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.enoogo.materiallong.engine.CaptureSpan
import com.enoogo.materiallong.engine.FrameCapturer
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.platform.CaptureRegionStore
import java.util.concurrent.Executors
import kotlin.coroutines.resume

@RequiresApi(Build.VERSION_CODES.R)
class AccessibilityFrameCapturer(
    private val service: AccessibilityService,
    var onPreCapture: (suspend () -> Long?)? = null,
    var onPostCapture: (suspend () -> Unit)? = null
) : FrameCapturer {

    override var failureReason = CaptureCompletion.PERMISSION_LOST
        private set

    private val executor = Executors.newSingleThreadExecutor()

    override val contentTopInScreen: Int
        get() = CaptureRegionStore.load(service).top

    override val fullHeightMode: Boolean
        get() = CaptureRegionStore.isFullHeightMode(service)

    @Volatile
    private var captureSpan = CaptureSpan.BAND

    override fun setCaptureSpan(span: CaptureSpan) { captureSpan = span }

    override suspend fun captureFrame(): PixelSlice? {
        try {
            // A busy compositor can miss a frame fence. Retry the hide operation
            // without scrolling again, and never accept a frame with the control visible.
            if (onPreCapture?.let { it() == null && it() == null } == true) {
                failureReason = CaptureCompletion.INTERRUPTED
                return null
            }
            val result = requestScreenshot()
            if (result != null || !rateLimited) return result
            // Android rate limits back-to-back screenshots, including a final bottom strip.
            kotlinx.coroutines.delay(380)
            return requestScreenshot()
        } finally {
            withContext(NonCancellable) { onPostCapture?.invoke() }
        }
    }

    private var rateLimited = false

    private suspend fun requestScreenshot(): PixelSlice? {
        rateLimited = false
        return suspendCancellableCoroutine { continuation ->
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val slice = extractPixelSlice(result)
                        if (continuation.isActive) {
                            continuation.resume(slice)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        rateLimited = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                        failureReason = if (Build.VERSION.SDK_INT >= 34 && errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) {
                            CaptureCompletion.SECURE_BLOCKED
                        } else CaptureCompletion.PERMISSION_LOST
                        if (continuation.isActive) {
                            continuation.resume(null)
                        }
                    }
                }
            )
        }
    }

    private fun extractPixelSlice(result: AccessibilityService.ScreenshotResult): PixelSlice? {
        val buffer = result.hardwareBuffer
        val colorSpace = result.colorSpace
        var hwBitmap: Bitmap? = null
        var softBitmap: Bitmap? = null
        return try {
            hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace) ?: return null
            val w = hwBitmap.width
            val fullHeight = hwBitmap.height
            // takeScreenshot always returns the whole display, navigation bar included.
            // Crop it here so its translucent strip is never woven into the long image,
            // then apply the user's capture rectangle (default: everything above the bar).
            val fullDisplay = SystemBarCrop.isFullDisplayFrame(service, w, fullHeight)
            val region = if (fullDisplay) CaptureRegionStore.load(service) else null
            val left = (region?.left ?: 0).coerceIn(0, w - 1)
            val right = (region?.right ?: w).coerceIn(left + 1, w)
            val bandTop = (region?.top ?: 0).coerceIn(0, fullHeight - 1)
            val bandBottom = (region?.bottom ?: fullHeight).coerceIn(bandTop + 1, fullHeight)
            // Full-height stitching extends each end once, so the band itself stays clean.
            val top = when (captureSpan) {
                CaptureSpan.TOP_ONLY, CaptureSpan.FIRST -> 0
                CaptureSpan.BAND -> bandTop
                CaptureSpan.BOTTOM_ONLY -> bandBottom
            }
            val bottom = when (captureSpan) {
                CaptureSpan.TOP_ONLY -> bandTop
                CaptureSpan.BOTTOM_ONLY -> fullHeight
                CaptureSpan.BAND, CaptureSpan.FIRST -> bandBottom
            }
            val h = bottom - top
            val width = right - left
            val pixels = IntArray(width * h)
            softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            softBitmap.getPixels(pixels, 0, width, left, top, width, h)
            PixelSlice(pixels, width, h)
        } catch (t: Throwable) {
            null
        } finally {
            softBitmap?.recycle()
            hwBitmap?.recycle()
            buffer.close()
        }
    }

    override fun releaseSession() {
        captureSpan = CaptureSpan.BAND
    }

    override fun release() {
        captureSpan = CaptureSpan.BAND
        executor.shutdown()
    }
}
