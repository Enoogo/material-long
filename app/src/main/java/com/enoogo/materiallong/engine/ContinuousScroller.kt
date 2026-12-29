package com.enoogo.materiallong.engine

import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Gesture callbacks drive the next drag independently of image decoding and tile
 * compression. A stationary, stale or unaligned sample cannot authorize another
 * drag until a new frame has been requested after the finger was lifted.
 */
internal class ContinuousScroller(
    private val controller: AntiFlingController,
    private val base: ControlledScrollCommand,
    private val screenTop: Int,
    private val height: Int,
    private val signals: ScrollSignals,
    private val stop: () -> CaptureCompletion?
) {
    private data class Observation(
        val index: Int, val accepted: Int, val gap: Boolean,
        val top: Int, val bottom: Int, val timeMs: Long
    )

    private val latest = MutableStateFlow(Observation(0, 1, false, 0, 0, now()))
    @Volatile var requested = 0

    fun observed(index: Int, count: Int, gap: Boolean, top: Int, bottom: Int, started: Long) {
        latest.value = Observation(index, count, gap, top, bottom, started)
    }

    private fun now() = System.nanoTime() / 1_000_000
    private fun drag(obs: Observation): ControlledScrollCommand {
        val known = obs.bottom > obs.top
        val span = if (known) obs.bottom - obs.top else height
        val distance = if (known) span * .71f else height * .57f
        val start = if (known) screenTop + obs.top + span * .86f else base.startY
        return base.copy(startY = start, endY = start - distance, moveDurationMs = 900L, holdDurationMs = 0L)
    }

    suspend fun run(): CaptureCompletion {
        var still = 0
        var cancelled = 0
        while (stop() == null) {
            val before = latest.value
            val completed = controller.executeControlledScroll(drag(before))
            stop()?.let { return it }
            val lift = requested
            var after = latest.value
            // If the target reports a real end, let overscroll settle without
            // repeatedly dragging against the boundary. A new range means more
            // content loaded. Keep the two-drag fallback for unreported ranges.
            val boundary = after.accepted
            while (signals.measuredEnd() && after.accepted <= boundary + 1 && after.index - lift < 10) {
                after = latest.first { it.index > after.index }
                if (after.index > lift && !after.gap && signals.measuredEnd() && signals.atBottom())
                    return CaptureCompletion.COMPLETED
            }
            // A healthy stream already saw the page move. Re-engage immediately,
            // including when the next screenshot is still being processed.
            if (after.index <= lift && (after.accepted == before.accepted || after.gap || now() - after.timeMs > 620L)) {
                after = latest.first { it.index > lift }
            }
            while (after.gap) {
                if (after.index - lift >= 5) return CaptureCompletion.ALIGNMENT_FAILED
                after = latest.first { it.index > after.index }
            }
            if (after.accepted > before.accepted) {
                still = 0
                cancelled = 0
            } else if (!completed) {
                if (++cancelled >= 3) return CaptureCompletion.SCROLL_FAILED
            } else {
                if (++still >= 2) return CaptureCompletion.COMPLETED
                delay(450) // Confirm an apparent end, including lazy-loading pages.
            }
            if (!completed) delay(350) // Leave room for an edge double-tap.
        }
        return stop() ?: CaptureCompletion.INTERRUPTED
    }
}
