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
import com.enoogo.materiallong.engine.FrameSample
import java.util.concurrent.atomic.AtomicReference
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

    override var failureReason = CaptureCompletion.FRAME_UNAVAILABLE
        private set

    private val executor = Executors.newSingleThreadExecutor()

    override val contentTopInScreen: Int
        get() = CaptureRegionStore.load(service).top
    // Leave headroom for the platform screenshot rate limit while dragging.
    override val sampleIntervalMs: Long get() = 370L

    override val fullHeightMode: Boolean
        get() = CaptureRegionStore.needsExtension(service)

    @Volatile
    private var captureSpan = CaptureSpan.BAND

    override fun setCaptureSpan(span: CaptureSpan) { captureSpan = span }

    private val spare = AtomicReference<IntArray?>()
    private val firstTail = AtomicReference<PixelSlice?>()
    override fun takeSingleScreenTail(): PixelSlice? = firstTail.getAndSet(null)
    @Volatile private var stopped = false
    private var previousRequestMs = 0L

    override fun prepareSession() { stopped = false }
    override fun stopRetries() { stopped = true }
    override fun recycleFrame(frame: PixelSlice) { spare.set(frame.pixels) }

    override suspend fun captureFrame(): PixelSlice? {
        val sample = captureWithRetry({ stopped }) {
            if (service.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked ||
                !service.getSystemService(android.os.PowerManager::class.java).isInteractive) {
                return@captureWithRetry ScreenshotAttempt.Failure("displayLockedOrOff", CaptureCompletion.INTERRUPTED)
            }
            try {
                if (onPreCapture?.let { it() == null } == true) ScreenshotAttempt.Failure("overlayFence")
                else requestScreenshot()
            } finally {
                withContext(NonCancellable) { onPostCapture?.invoke() }
            }
        }
        if (sample is FrameSample.Available) return sample.frame
        failureReason = (sample as FrameSample.Failed).reason
        return null
    }

    private suspend fun requestScreenshot(): ScreenshotAttempt {
        // Rate-limit from the actual API request, even if preparing the display
        // or waiting for a compositor frame took longer than a sampling interval.
        val remaining = previousRequestMs + sampleIntervalMs - android.os.SystemClock.elapsedRealtime()
        if (remaining > 0L) kotlinx.coroutines.delay(remaining)
        previousRequestMs = android.os.SystemClock.elapsedRealtime()
        return suspendCancellableCoroutine { continuation ->
            val span = captureSpan
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        if (!continuation.isActive) {
                            result.hardwareBuffer.close()
                            return
                        }
                        val attempt = extractPixelSlice(result, span)
                        if (continuation.isActive) continuation.resume(attempt)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (continuation.isActive) continuation.resume(screenshotError(errorCode))
                    }
                }
            )
        }

    }

    private fun extractPixelSlice(result: AccessibilityService.ScreenshotResult, span: CaptureSpan): ScreenshotAttempt {
        val buffer = result.hardwareBuffer
        val colorSpace = result.colorSpace
        var hwBitmap: Bitmap? = null
        var softBitmap: Bitmap? = null
        return try {
            hwBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace) ?: return ScreenshotAttempt.Failure("wrapHardwareBuffer")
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
            val top = when (span) {
                CaptureSpan.FIRST -> 0
                CaptureSpan.BAND, CaptureSpan.LAST -> bandTop
            }
            val bottom = when (span) {
                CaptureSpan.LAST -> CaptureRegionStore.extendedBottom(service, region, fullHeight)
                CaptureSpan.BAND, CaptureSpan.FIRST -> bandBottom
            }
            val h = bottom - top
            val width = right - left
            if (h == 0) return ScreenshotAttempt.Failure("emptySpan=$span", CaptureCompletion.INTERRUPTED)
            softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: return ScreenshotAttempt.Failure("copyHardwareBitmap")
            val pixels = spare.getAndSet(null)?.takeIf { it.size == width * h } ?: IntArray(width * h)
            softBitmap.getPixels(pixels, 0, width, left, top, width, h)
            if (span == CaptureSpan.FIRST) {
                val rows = CaptureRegionStore.extendedBottom(service, region, fullHeight) - bandBottom
                firstTail.set(if (rows <= 0) null else {
                    val tail = IntArray(width * rows)
                    softBitmap.getPixels(tail, 0, width, left, bandBottom, width, rows)
                    PixelSlice(tail, width, rows)
                })
            }
            ScreenshotAttempt.Image(PixelSlice(pixels, width, h))
        } catch (_: OutOfMemoryError) {
            spare.set(null)
            ScreenshotAttempt.Failure("pixelMemory")
        } catch (_: SecurityException) {
            ScreenshotAttempt.Failure("pixelAccessDenied", CaptureCompletion.PERMISSION_LOST)
        } catch (error: RuntimeException) {
            ScreenshotAttempt.Failure("pixelRead=${error.javaClass.simpleName}")
        } finally {
            softBitmap?.recycle()
            hwBitmap?.recycle()
            buffer.close()
        }
    }

    override fun releaseSession() {
        spare.set(null)
        firstTail.set(null)
        captureSpan = CaptureSpan.BAND
    }

    override fun release() {
        stopped = true
        releaseSession()
        executor.shutdown()
    }
}
