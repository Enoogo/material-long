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
        val top: Int, val bottom: Int, val timeMs: Long, val cautious: Boolean,
        val footerChange: Int = 0
    )

    private val latest = MutableStateFlow(Observation(0, 1, false, 0, 0, now(), false))
    private var safeFramesNeeded = 0
    private var filteredSpan = 0f
    @Volatile var requested = 0

    fun observed(index: Int, count: Int, gap: Boolean, top: Int, bottom: Int, started: Long, delta: Int,
                 footerChanged: Boolean = false) {
        val prev = latest.value
        val span = bottom - top
        // Slow down before losing overlap when a frame is late, a toolbar is
        // moving, or the target accelerates a swipe. Recover after good frames.
        if (gap || (prev.index > 0 && started - prev.timeMs > 510L) ||
            (span > 0 && delta > span * .5f)) {
            safeFramesNeeded = 4
        } else if (count > prev.accepted && safeFramesNeeded > 0) safeFramesNeeded--
        latest.value = Observation(index, count, gap, top, bottom, started, safeFramesNeeded > 0,
            if (footerChanged) index else prev.footerChange)
    }

    private fun now() = System.nanoTime() / 1_000_000
    private fun drag(obs: Observation, retry: Boolean): ControlledScrollCommand {
        val known = obs.bottom > obs.top
        // The first swipe must leave room for both bars to collapse. Once the
        // list is located, suppress speed changes caused by trailing blank rows.
        if (!known) {
            // One alternative touch-down above a large fixed bottom panel.
            val start = if (retry) screenTop + height * .62f else base.startY
            return base.copy(startY = start, endY = start - height * .46f,
                moveDurationMs = 820L, holdDurationMs = 0L)
        }
        val span = (obs.bottom - obs.top).toFloat()
        filteredSpan = if (filteredSpan == 0f) span else .75f * filteredSpan + .25f * span
        val start = screenTop + obs.top + span * .87f
        val distance = minOf(span * .77f, filteredSpan * if (obs.cautious) .58f else .74f)
        return base.copy(startY = start, endY = start - distance,
            moveDurationMs = if (obs.cautious) 880L else 740L, holdDurationMs = 0L)
    }

    suspend fun run(): CaptureCompletion {
        var still = 0
        var retriedFooter = false
        var cancelled = 0
        while (stop() == null) {
            val before = latest.value
            val completed = controller.executeControlledScroll(drag(before, still > 0 || retriedFooter))
            stop()?.let { return it }
            val lift = requested
            var after = latest.value
            // If the target reports a real end, let overscroll settle without
            // repeatedly dragging against the boundary. A new range means more
            // content loaded. Keep the two-drag fallback for unreported ranges.
            val boundary = after.accepted
            while (signals.measuredEnd() && (retriedFooter || after.footerChange <= before.index) &&
                after.accepted <= boundary + 1 && after.index - lift < 10) {
                after = latest.first { it.index > after.index }
                if (after.index > lift && !after.gap && (retriedFooter || after.footerChange <= before.index) &&
                    signals.measuredEnd() && signals.atBottom())
                    return CaptureCompletion.COMPLETED
            }
            // A healthy stream already saw the page move. Re-engage immediately,
            // including when the next screenshot is still being processed.
            val changingFooter = !retriedFooter && after.footerChange > before.index
            if (after.index <= lift && ((after.accepted == before.accepted && !changingFooter) ||
                after.gap || now() - after.timeMs > 620L)) {
                after = latest.first { it.index > lift }
            }
            while (after.gap) {
                if (after.index - lift >= 5) return CaptureCompletion.ALIGNMENT_FAILED
                after = latest.first { it.index > after.index }
            }
            if (after.accepted > before.accepted) {
                still = 0
                retriedFooter = false
                cancelled = 0
            } else if (!completed) {
                if (++cancelled >= 3) return CaptureCompletion.SCROLL_FAILED
            } else if (!retriedFooter && after.footerChange > before.index) {
                // The first drag dismissed a sheet. Immediately re-engage
                // higher up. Bound the retry for a permanently animated footer.
                retriedFooter = true
                still = 0
            } else {
                if (++still >= 2) return CaptureCompletion.COMPLETED
                delay(450) // Confirm an apparent end, including lazy-loading pages.
            }
            if (!completed) delay(350) // Leave room for an edge double-tap.
        }
        return stop() ?: CaptureCompletion.INTERRUPTED
    }
}
