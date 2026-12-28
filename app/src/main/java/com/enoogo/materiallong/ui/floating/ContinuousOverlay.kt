package com.enoogo.materiallong.ui.floating

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.FrameLayout
import com.enoogo.materiallong.platform.ScreenGeometry
import com.enoogo.materiallong.ui.common.localized

/** Only this small edge region consumes touches. The document remains directly scrollable. */
internal class ContinuousOverlay(
    private val context: Context,
    private val manager: WindowManager,
    private val windowType: Int,
    private val onStart: () -> Unit,
    private val onFinish: () -> Unit,
    private val onCancel: () -> Unit,
    private val onContact: (() -> Unit)? = null
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private var view: View? = null
    private var hint: View? = null
    private var recording = false
    val attached get() = view != null
    val bounds: Rect get() {
        val size = ScreenGeometry.displaySize(context)
        return Rect(size.x - dp(48), (size.y - dp(192)) / 2, size.x, (size.y + dp(192)) / 2)
    }

    fun show(): Boolean {
        if (attached) return true
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (recording) onFinish() else onStart()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (!recording) onCancel()
            }
        })
        val root = object : FrameLayout(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    if (recording) onContact?.invoke()
                } else detector.onTouchEvent(event)
                return true
            }
        }
        // A slim, non-clickable marker identifies the gesture area only before capture.
        val guide = View(context).apply {
            contentDescription = localized("双击右侧开始", "Double-tap the right edge to start")
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setStroke(dp(1), Color.WHITE)
                setColor(Color.rgb(78, 67, 157))
            }
        }
        root.addView(guide, FrameLayout.LayoutParams(dp(8), dp(96), Gravity.RIGHT or Gravity.CENTER_VERTICAL)
            .apply { rightMargin = dp(6) })
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (onContact != null) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0)
        val params = WindowManager.LayoutParams(dp(48), dp(192), windowType, flags, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
        return try {
            manager.addView(root, params)
            view = root
            hint = guide
            ready()
            true
        } catch (_: RuntimeException) { false }
    }

    fun ready() {
        recording = false
        view?.keepScreenOn = false
        hint?.visibility = View.VISIBLE
    }

    fun begin() {
        recording = true
        hint?.visibility = View.INVISIBLE
        view?.keepScreenOn = true
    }

    suspend fun awaitClear(): Boolean {
        val root = view ?: return false
        return CaptureWindowFrameFence.awaitHiddenFrames(root) != null && view === root && recording
    }

    fun confirm() {
        if (context.getSharedPreferences("overlay", Context.MODE_PRIVATE).getBoolean("haptics_enabled", true))
            view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun hide() {
        val root = view ?: return
        view = null
        hint = null
        recording = false
        runCatching { manager.removeView(root) }
    }
}
