package com.enoogo.materiallong.service.capture

import android.accessibilityservice.AccessibilityService
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.engine.FrameSample
import com.enoogo.materiallong.engine.model.PixelSlice
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ScreenshotRetryTest {
    @Test fun deniedAndProtectedScreensNeverRetry() = runTest {
        for ((code, reason) in listOf(
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS to CaptureCompletion.PERMISSION_LOST,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW to CaptureCompletion.SECURE_BLOCKED,
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY to CaptureCompletion.INTERRUPTED
        )) {
            var calls = 0
            val result = captureWithRetry { calls++; screenshotError(code) }
            assertEquals(FrameSample.Failed(reason), result)
            assertEquals(1, calls)
        }
        assertEquals(FrameSample.Failed(CaptureCompletion.PERMISSION_LOST),
            captureWithRetry { throw SecurityException() })
    }

    @Test fun missingCallbackTimesOutAndRecoversAtSamePosition() = runTest {
        var calls = 0
        val frame = PixelSlice(IntArray(32), 32, 1)
        val result = captureWithRetry {
            if (++calls == 1) awaitCancellation()
            ScreenshotAttempt.Image(frame)
        }
        assertEquals(FrameSample.Available(frame), result)
        assertEquals(2, calls)
    }

    @Test fun exhaustedRetriesDoNotReportPermissionLoss() = runTest {
        var calls = 0
        val result = captureWithRetry { calls++; screenshotError(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR) }
        assertEquals(FrameSample.Failed(CaptureCompletion.FRAME_UNAVAILABLE), result)
        assertEquals(4, calls)
    }

    @Test fun userStopAndCancellationPreventAdditionalRequests() = runTest {
        var calls = 0
        captureWithRetry({ calls > 0 }) { calls++; ScreenshotAttempt.Failure("read") }
        assertEquals(1, calls)
        val job = launch { captureWithRetry { calls++; awaitCancellation() } }
        yield()
        job.cancelAndJoin()
        assertEquals(2, calls)
    }
}
