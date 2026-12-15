package com.enoogo.materiallong.service.capture

import android.accessibilityservice.AccessibilityService
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.engine.FrameSample
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.platform.MaterialLongLogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** One request owns its result. A late callback cannot change the next request's error. */
internal sealed interface ScreenshotAttempt {
    data class Image(val frame: PixelSlice) : ScreenshotAttempt
    data class Failure(
        val detail: String,
        val reason: CaptureCompletion = CaptureCompletion.FRAME_UNAVAILABLE
    ) : ScreenshotAttempt
}

internal fun screenshotError(code: Int): ScreenshotAttempt.Failure {
    val reason = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> CaptureCompletion.PERMISSION_LOST
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> CaptureCompletion.SECURE_BLOCKED
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY,
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> CaptureCompletion.INTERRUPTED
        else -> CaptureCompletion.FRAME_UNAVAILABLE
    }
    return ScreenshotAttempt.Failure("androidCode=$code", reason)
}

/** Stay at the same scroll offset. Only an accepted frame lets the engine advance. */
internal suspend fun captureWithRetry(
    stopped: () -> Boolean = { false },
    request: suspend () -> ScreenshotAttempt
): FrameSample {
    val backoff = longArrayOf(400, 800, 1400)
    for (attempt in 0..backoff.size) {
        if (attempt > 0) {
            if (stopped()) return FrameSample.Failed(CaptureCompletion.INTERRUPTED)
            delay(backoff[attempt - 1])
            if (stopped()) return FrameSample.Failed(CaptureCompletion.INTERRUPTED)
        }
        val result = try {
            withTimeoutOrNull(2000) { request() } ?: ScreenshotAttempt.Failure("timeout")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            ScreenshotAttempt.Failure("accessDenied", CaptureCompletion.PERMISSION_LOST)
        } catch (error: RuntimeException) {
            ScreenshotAttempt.Failure("request=${error.javaClass.simpleName}")
        }
        when (result) {
            is ScreenshotAttempt.Image -> {
                if (attempt > 0) MaterialLongLogStore.captureEvent("screenshot recovered", "attempt=${attempt + 1}")
                return FrameSample.Available(result.frame)
            }
            is ScreenshotAttempt.Failure -> {
                MaterialLongLogStore.captureEvent("screenshot failed",
                    "attempt=${attempt + 1} ${result.detail} reason=${result.reason}")
                if (result.reason != CaptureCompletion.FRAME_UNAVAILABLE || attempt == backoff.size)
                    return FrameSample.Failed(result.reason)
            }
        }
    }
    error("Unreachable screenshot retry state")
}
