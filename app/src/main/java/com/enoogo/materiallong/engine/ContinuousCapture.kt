package com.enoogo.materiallong.engine

import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.domain.model.CaptureProgress
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.engine.model.TileMetadata
import com.enoogo.materiallong.platform.MaterialLongLogStore
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand
import kotlinx.coroutines.*
import java.io.IOException

/** One session only. Never infer the end of a manual scroll from elapsed time alone. */
internal class ScrollSignals(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var endEvent = false
    private var lastItemVisible = false
    private var unchangedAttempts = 0
    private var lastContact = -1000L
    private var lastMotion = 0L
    private var advanced = false

    @Synchronized fun scroll(y: Int, max: Int, lastItem: Int, count: Int) {
        // An adapter can expose its last item well before its last pixel.
        val hasRange = max > 0 && y >= 0
        endEvent = hasRange && y >= max
        lastItemVisible = !hasRange && count > 1 && lastItem == count - 1
        lastMotion = now()
    }

    @Synchronized fun contact() {
        val time = now()
        if (advanced && time - lastContact > 350 && time - lastMotion > 150) unchangedAttempts++
        lastContact = time
    }

    @Synchronized fun moved() {
        advanced = true
        lastMotion = now()
        unchangedAttempts = 0
    }

    @Synchronized fun atBottom(): Boolean {
        val time = now()
        val attemptsRequired = if (lastItemVisible) 1 else 2
        return advanced && (endEvent || unchangedAttempts >= attemptsRequired) &&
            time - lastMotion >= 950 && time - lastContact >= 950
    }
}

/**
 * Samples while the finger is still moving. Only a proven forward translation
 * replaces the anchor. The uncommitted tail always belongs to that same frame,
 * so a stop needs no extra screenshot of a possibly different window.
 */
internal class ContinuousCapture(
    private val source: FrameCapturer,
    private val store: TileStore,
    private val matcher: OverlapMatcher,
    private val reserve: Long,
    private val controller: AntiFlingController?,
    private val signals: ScrollSignals,
    private val stop: () -> CaptureCompletion?,
    private val onProgress: (CaptureProgress) -> Unit
) {
    private var anchor: PixelSlice? = null
    private var pending = 0
    private var top = 0
    private var bottom = 0
    private var accepted = 0
    private var gap = false
    private var movingTop = 0
    private var movingBottom = 0
    private val analyzer = ManualFrameAnalyzer(matcher)
    private val motionMatcher = ContinuousMatcher(analyzer)

    var reason = CaptureCompletion.COMPLETED
        private set

    suspend fun run(command: ControlledScrollCommand?): List<TileMetadata> {
        try {
            source.prepareSession()
            store.clear()
            val extend = source.fullHeightMode
            source.setCaptureSpan(if (extend) CaptureSpan.FULL else CaptureSpan.BAND)
            reason = collect(command, extend)
        } catch (error: Exception) {
            reason = when (error) {
                is IOException -> CaptureCompletion.STORAGE_FULL
                else -> stop() ?: CaptureCompletion.INTERRUPTED
            }
            MaterialLongLogStore.captureEvent("continuous interrupted", error.javaClass.simpleName)
            if (error is IOException) return store.salvageTiles()
        }
        return try {
            anchor?.let { store.appendStrip(it.crop(pending, it.height - pending)) }
            store.finalizeTiles()
        } catch (_: IOException) {
            reason = CaptureCompletion.STORAGE_FULL
            store.salvageTiles()
        }
    }

    private suspend fun collect(command: ControlledScrollCommand?, extend: Boolean): CaptureCompletion = coroutineScope {
        var stroke: Deferred<Boolean>? = null
        var beforeStroke = 0
        var stationaryStrokes = 0
        var cancellations = 0
        var empty = 0
        var misses = 0
        var samples = 0
        fun beginStroke() {
            empty = 0
            beforeStroke = accepted
            val drag = continuousDrag(checkNotNull(command))
            stroke = async { checkNotNull(controller).executeControlledScroll(drag) }
        }
        try {
            while (stop() == null) {
                val started = System.nanoTime()
                // Only a frame requested after lift-off may vote for a motionless stroke.
                val afterStroke = stroke?.isCompleted == true
                when (val sample = source.sampleFrame()) {
                    is FrameSample.Failed -> return@coroutineScope completion(stop() ?: sample.reason)
                    FrameSample.NoNewFrame -> {
                        if (anchor == null && ++empty >= 16) return@coroutineScope CaptureCompletion.FRAME_UNAVAILABLE
                    }
                    is FrameSample.Available -> {
                        samples++
                        val frame = sample.frame
                        val prior = anchor
                        if (frame.height < 1 || (prior != null && (frame.width != prior.width || frame.height != prior.height)))
                            return@coroutineScope CaptureCompletion.ALIGNMENT_FAILED
                        if (prior == null) {
                            top = if (extend) source.contentTopInScreen.coerceIn(0, frame.height - 1) else 0
                            bottom = if (extend) source.contentBottomInScreen.coerceIn(top + 1, frame.height) else frame.height
                        }
                        val band = frame.crop(top, bottom - top)
                        if (matcher.isFrameAllBlack(band)) return@coroutineScope CaptureCompletion.SECURE_BLOCKED
                        if (prior == null) {
                            anchor = frame
                            accepted++
                            report()
                        } else {
                            val previous = prior.crop(top, bottom - top)
                            val motion = motionMatcher.find(previous, band)
                            when {
                                motion != null -> {
                                    if (!store.hasSpace(reserve, prior.width.toLong() * prior.height * 4))
                                        return@coroutineScope CaptureCompletion.STORAGE_FULL
                                    join(prior, frame, motion)
                                    signals.moved()
                                    gap = false
                                    misses = 0
                                    source.recycleFrame(prior)
                                }
                                unchanged(previous, band) -> {
                                    gap = false
                                    misses = 0
                                    source.recycleFrame(frame)
                                }
                                else -> {
                                    // Keep the trusted frame across spring-back, reverse
                                    // swipes and short animations. Never concatenate a gap.
                                    gap = true
                                    misses++
                                    source.recycleFrame(frame)
                                }
                            }
                        }
                    }
                }
                stop()?.let { return@coroutineScope completion(it) }
                if (anchor != null && command != null) {
                    if (afterStroke) {
                        val success = stroke!!.await()
                        stroke = null
                        if (accepted > beforeStroke) {
                            cancellations = 0
                            stationaryStrokes = 0
                        } else if (!success) {
                            if (++cancellations >= 3) return@coroutineScope CaptureCompletion.SCROLL_FAILED
                        } else if (!gap && ++stationaryStrokes >= 2) {
                            return@coroutineScope CaptureCompletion.COMPLETED
                        } else if (!gap) delay(450)
                        // A finger touching the edge cancels the active drag. Even a
                        // partially successful drag must leave time for the second tap.
                        if (!success) delay(350)
                    }
                    if (stroke == null && stop() == null) {
                        if (gap) {
                            if (misses >= 5 || ++empty >= 12) return@coroutineScope CaptureCompletion.ALIGNMENT_FAILED
                        } else beginStroke()
                    }
                } else if (!gap && signals.atBottom()) {
                    return@coroutineScope CaptureCompletion.COMPLETED
                }
                fun remaining() = source.sampleIntervalMs - (System.nanoTime() - started) / 1_000_000
                val active = stroke
                if (active != null && accepted > beforeStroke && !gap) {
                    // Re-engage as soon as the last drag lifts, even between two rate-limited
                    // screenshots. An unconfirmed gesture must wait for a post-lift sample.
                    val moved = withTimeoutOrNull(remaining()) { active.await() }
                    if (moved == true && stop() == null) {
                        stationaryStrokes = 0
                        cancellations = 0
                        beginStroke()
                    }
                }
                delay(remaining().coerceAtLeast(1L))
            }
            completion(stop() ?: CaptureCompletion.INTERRUPTED)
        } finally {
            stroke?.cancel()
            MaterialLongLogStore.captureEvent("continuous", "samples=$samples accepted=$accepted pendingGap=$gap")
        }
    }

    private fun completion(value: CaptureCompletion) =
        if (gap && value == CaptureCompletion.USER_STOPPED) CaptureCompletion.ALIGNMENT_FAILED else value

    private fun continuousDrag(base: ControlledScrollCommand): ControlledScrollCommand {
        val height = bottom - top
        val span = if (movingBottom > movingTop) movingBottom - movingTop else height
        val distance = minOf(height * .52f, span * .6f)
        val start = if (movingBottom > movingTop) {
            source.contentTopInScreen + movingTop + span * .85f
        } else base.startY
        return base.copy(startY = start, endY = start - distance, moveDurationMs = 1380L, holdDurationMs = 90L)
    }

    private fun join(previous: PixelSlice, next: PixelSlice, band: MovingBandMatcher.Band) {
        // Choose a seam inside the overlap, well above scrollbars and floating
        // bottom controls. Emit rows only once, including the very first header.
        val overlap = band.bottom - band.top - band.delta
        val cut = maxOf(pending, top + band.bottom - overlap / 3)
        if (cut > pending) store.appendStrip(previous.crop(pending, cut - pending))
        pending = cut - band.delta
        movingTop = band.top
        movingBottom = band.bottom
        anchor = next
        accepted++
        report()
    }

    private fun report() {
        val height = checkNotNull(anchor).height
        onProgress(CaptureProgress(accepted, store.currentHeightPx + height - pending, height))
    }

    private fun unchanged(first: PixelSlice, second: PixelSlice): Boolean =
        first == second || analyzer.samePosition(first, second)
}
