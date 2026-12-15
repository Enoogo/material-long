package com.enoogo.materiallong

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.service.capture.AccessibilityFrameCapturer
import java.util.concurrent.Executor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CaptureRenderTest {
    class TestService : AccessibilityService() {
        var calls = 0
        private var late: TakeScreenshotCallback? = null
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
        override fun onInterrupt() = Unit
        override fun takeScreenshot(displayId: Int, executor: Executor, callback: TakeScreenshotCallback) {
            when (++calls) {
                1 -> late = callback
                2 -> {
                    late!!.onFailure(ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)
                    callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)
                }
                5 -> callback.onFailure(ERROR_TAKE_SCREENSHOT_SECURE_WINDOW)
                6 -> callback.onFailure(ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)
                else -> callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
            }
        }
    }

    @Test fun lateCallbacksAndTemporaryFailuresDoNotMasqueradeAsRevocation() = runTest {
        val controller = Robolectric.buildService(TestService::class.java).create()
        val service = controller.get()
        var hides = 0
        var restores = 0
        val reader = AccessibilityFrameCapturer(service, { hides++; 0L }, { restores++ })
        try {
            assertNull(reader.captureFrame())
            assertEquals(4, service.calls)
            assertEquals(CaptureCompletion.FRAME_UNAVAILABLE, reader.failureReason)
            assertNull(reader.captureFrame())
            assertEquals(5, service.calls)
            assertEquals(CaptureCompletion.SECURE_BLOCKED, reader.failureReason)
            assertNull(reader.captureFrame())
            assertEquals(6, service.calls)
            assertEquals(CaptureCompletion.PERMISSION_LOST, reader.failureReason)
            assertEquals(6, hides)
            assertEquals(hides, restores)
        } finally {
            reader.release()
            controller.destroy()
        }
    }
}
