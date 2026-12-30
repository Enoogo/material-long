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
    private var lastScrollY = -1
    private var sawForwardScroll = false
    private var lastItemVisible = false
    private var unchangedAttempts = 0
    private var lastContact = -1000L
    private var lastMotion = 0L
    private var advanced = false

    @Synchronized fun scroll(y: Int, max: Int, lastItem: Int, count: Int) {
        // An adapter can expose its last item well before its last pixel.
        val hasRange = max > 0 && y >= 0
        if (hasRange && lastScrollY >= 0 && y > lastScrollY) sawForwardScroll = true
        lastScrollY = if (hasRange) y else -1
        endEvent = hasRange && y >= max
        lastItemVisible = !hasRange && count > 1 && lastItem == count - 1
        lastMotion = now()
    }

    // Automatic capture may use a measured end after moving within a scroll
    // range. A visible last item or an isolated event is not enough.
    @Synchronized fun measuredEnd() = advanced && sawForwardScroll && endEvent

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
 * Samples while the finger is still moving. Only verified motion can change
 * the anchor. The uncommitted tail always belongs to that same frame,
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
    private var previousAnchor: PixelSlice? = null
    private var pending = 0
    private var header: PixelSlice? = null
    private var footer: PixelSlice? = null
    private var viewportHeight = 0
    private var bandHeight = 0
    private var accepted = 0
    private var gap = false
    private var movingTop = 0
    private var movingBottom = 0
    private var lastDelta = 0
    private var highWater = 0
    private val analyzer = ManualFrameAnalyzer(matcher)
    private val motionMatcher = ContinuousMatcher(analyzer)

    var reason = CaptureCompletion.COMPLETED
        private set

    suspend fun run(command: ControlledScrollCommand?): List<TileMetadata> {
        try {
            source.prepareSession()
            store.clear()
            val extend = source.fullHeightMode
            source.setCaptureSpan(if (extend) CaptureSpan.FIRST else CaptureSpan.BAND)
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
            header?.let(store::appendStrip)
            anchor?.let { store.appendStrip(it.crop(pending, it.height - pending)) }
            footer?.let(store::appendStrip)
            store.finalizeTiles()
        } catch (_: IOException) {
            reason = CaptureCompletion.STORAGE_FULL
            store.salvageTiles()
        }
    }

    private suspend fun collect(command: ControlledScrollCommand?, extend: Boolean): CaptureCompletion = coroutineScope {
        var scroller: ContinuousScroller? = null
        var driver: Deferred<CaptureCompletion>? = null
        var readAhead: Deferred<FrameSample>? = null
        var index = 0
        var samples = 0
        var misses = 0
        var worstInterval = 0L
        var lastFrameMs = 0L
        var readStartedMs = 0L
        fun now() = System.nanoTime() / 1_000_000
        suspend fun read(number: Int): FrameSample {
            delay((readStartedMs + source.sampleIntervalMs - now()).coerceAtLeast(0L))
            if (stop() != null) return FrameSample.NoNewFrame
            // The rate-limit wait belongs to the previous sample. Timestamp
            // the actual request so a fresh frame cannot look one interval old.
            scroller?.requested = number
            readStartedMs = now()
            return source.sampleFrame()
        }

        try {
            while (stop() == null) {
                index++
                val sample = readAhead?.await() ?: read(index)
                val started = readStartedMs
                var edgeChange = false
                readAhead = null
                if (driver?.isCompleted == true) return@coroutineScope driver.await()
                when (sample) {
                    is FrameSample.Failed -> return@coroutineScope completion(stop() ?: sample.reason)
                    FrameSample.NoNewFrame -> {
                        if (anchor == null && index >= 16) return@coroutineScope CaptureCompletion.FRAME_UNAVAILABLE
                    }
                    is FrameSample.Available -> {
                        val timestamp = now()
                        if (samples++ > 0) worstInterval = maxOf(worstInterval, timestamp - lastFrameMs)
                        lastFrameMs = timestamp
                        val frame = sample.frame
                        val prior = anchor
                        if (frame.height < 1 || (prior != null && frame.width != prior.width))
                            return@coroutineScope CaptureCompletion.ALIGNMENT_FAILED
                        // First: top through lower selection edge. Later candidates:
                        // upper selection edge through bottom. Only the selected rows
                        // participate in matching, and only the last accepted tail survives.
                        val above = if (prior == null && extend) source.contentTopInScreen else 0
                        if (above !in 0 until frame.height) return@coroutineScope CaptureCompletion.ALIGNMENT_FAILED
                        if (prior == null) {
                            bandHeight = frame.height - above
                        } else if (frame.height != bandHeight + (footer?.height ?: 0)) {
                            return@coroutineScope CaptureCompletion.ALIGNMENT_FAILED
                        }
                        val band = frame.crop(above, bandHeight)
                        if (matcher.isFrameAllBlack(band)) return@coroutineScope CaptureCompletion.SECURE_BLOCKED
                        val below = when {
                            !extend -> null
                            prior == null -> source.takeSingleScreenTail()
                            frame.height > bandHeight -> frame.crop(bandHeight, frame.height - bandHeight)
                            else -> null
                        }
                        if (prior == null) {
                            header = if (above == 0) null else frame.crop(0, above)
                            footer = below
                            viewportHeight = frame.height + (below?.height ?: 0)
                            if (extend) source.setCaptureSpan(CaptureSpan.LAST)
                        }
                        // One in-flight projection read overlaps disk flushes and CPU matching.
                        // The trusted anchor, candidate and in-flight pixels are never shared.
                        if (command == null && source.supportsReadAhead &&
                            frame.pixels.size * 4L * 6 < Runtime.getRuntime().maxMemory()) {
                            val nextIndex = index + 1
                            readAhead = async { read(nextIndex) }
                        }
                        if (prior == null) {
                            anchor = band
                            accepted++
                            report()
                            if (command != null && stop() == null) {
                                val auto = ContinuousScroller(checkNotNull(controller), command,
                                    source.contentTopInScreen, band.height, signals, stop)
                                scroller = auto
                                driver = async { auto.run() }
                            }
                        } else {
                            val motion = motionMatcher.find(prior, band)
                            if (motion != null) {
                                // Don't let a smaller recovered overlap reach behind
                                // rows already committed from the preceding frame.
                                if (pending > motion.bottom) {
                                    gap = true
                                    source.recycleFrame(frame)
                                    scroller?.observed(index, accepted, true, movingTop, movingBottom, started, lastDelta)
                                    continue
                                }
                                if (!store.hasSpace(reserve, prior.width.toLong() * prior.height * 4))
                                    return@coroutineScope CaptureCompletion.STORAGE_FULL
                                join(prior, band, motion)
                                footer = below
                                signals.moved()
                                gap = false
                                previousAnchor?.let(source::recycleFrame)
                                // Keep at most one extra frame to recover from a
                                // non-uniform overscroll stretch. Reuse its buffer
                                // on the next join, and skip it on small heaps.
                                previousAnchor = if (prior.pixels.size * 4L * 8 < Runtime.getRuntime().maxMemory()) {
                                    prior
                                } else {
                                    source.recycleFrame(prior)
                                    null
                                }
                            } else if (rewindBounce(prior, band)) {
                                footer = below
                                gap = false
                                source.recycleFrame(prior)
                            } else if ((motionMatcher.lastShift == 0 ||
                                (accepted == 1 && motionMatcher.lastShift < 0 && bottomChanged(prior, band))) &&
                                sameDocumentAtSeam(prior, band)) {
                                edgeChange = bottomChanged(prior, band)
                                // A first gesture can be consumed by collapsing chrome.
                                // Keep the original header until the document actually moves.
                                // At the end, refresh only the tail of the settled document.
                                gap = false
                                if (accepted == 1) {
                                    source.recycleFrame(frame)
                                } else {
                                    anchor = band
                                    footer = below
                                    source.recycleFrame(prior)
                                }
                            } else {
                                val hint = motionMatcher.lastShift
                                gap = !analyzer.samePosition(prior, band)
                                if (gap && recoverStretchedTail(band)) {
                                    gap = false
                                    footer = below
                                    source.recycleFrame(prior)
                                } else {
                                    if (gap && ++misses <= 3) {
                                        MaterialLongLogStore.captureEvent("continuous unmatched",
                                            "sample=$samples frame=${band.width}x${band.height} hint=$hint")
                                    }
                                    source.recycleFrame(frame)
                                }
                            }
                        }
                    }
                }
                stop()?.let { return@coroutineScope completion(it) }
                scroller?.observed(index, accepted, gap, movingTop, movingBottom, started, lastDelta, edgeChange)
                if (command == null && !gap && signals.atBottom()) return@coroutineScope CaptureCompletion.COMPLETED
            }
            completion(stop() ?: CaptureCompletion.INTERRUPTED)
        } finally {
            driver?.cancel()
            readAhead?.cancel()
            MaterialLongLogStore.captureEvent("continuous",
                "samples=$samples accepted=$accepted misses=$misses maxIntervalMs=$worstInterval pendingGap=$gap")
        }
    }

    private fun completion(value: CaptureCompletion) =
        if (gap && value == CaptureCompletion.USER_STOPPED) CaptureCompletion.ALIGNMENT_FAILED else value

    private fun join(previous: PixelSlice, next: PixelSlice, band: MovingBandMatcher.Band) {
        // Choose a seam inside the overlap, well above scrollbars and floating
        // bottom controls. Emit rows only once, including the very first header.
        val overlap = band.bottom - band.top - band.delta
        val cut = maxOf(pending, band.seam ?: (band.bottom - overlap / 3))
        header?.let(store::appendStrip)
        header = null
        if (cut > pending) store.appendStrip(previous.crop(pending, cut - pending))
        pending = cut - band.delta
        movingTop = band.top
        movingBottom = band.bottom
        lastDelta = band.delta
        anchor = next
        accepted++
        report()
    }

    private fun report() {
        val current = store.currentHeightPx + (header?.height ?: 0) + bandHeight - pending + (footer?.height ?: 0)
        highWater = maxOf(highWater, current)
        onProgress(CaptureProgress(accepted, current, viewportHeight))
    }

    // Only called after a stationary document was proved at the seam. A
    // changing footer can consume a swipe without moving any document pixels.
    private fun bottomChanged(previous: PixelSlice, next: PixelSlice): Boolean {
        var rows = 0
        for (y in next.height * 2 / 3 until next.height step 3) {
            var changed = 0
            for (i in 1..12) {
                val x = i * next.width / 13
                if (previous.getPixel(x, y) != next.getPixel(x, y)) changed++
            }
            if (changed >= 4 && ++rows >= 3) return true
        }
        return false
    }

    private fun sameDocumentAtSeam(previous: PixelSlice, next: PixelSlice): Boolean {
        val limit = if (accepted == 1) previous.height else movingBottom
        val seam = if (accepted == 1) limit / 2 else pending
        if (seam !in movingTop until limit) return false
        val span = limit - movingTop
        val start = maxOf(movingTop, minOf(seam - 8, movingTop + span / 3))
        // Before the first join there is no committed seam. A dismissible
        // panel can cover almost the lower two fifths of the viewport.
        val end = if (accepted == 1) limit * 3 / 5
            else minOf(limit, maxOf(seam + 8, movingTop + span * 2 / 3))
        val margin = next.width / 16
        val step = maxOf(1, next.width / 48)
        var distinct = 0
        for (y in start until end) {
            var changed = false
            for (x in margin until next.width - margin step step) {
                val p = next.getPixel(x, y)
                if (previous.getPixel(x, y) != p) return false
                if (y > start && next.getPixel(x, y - 1) != p) changed = true
            }
            if (changed) distinct++
        }
        return distinct >= 8
    }

    // Android may overshoot the last pixel, then spring back a few rows in
    // multiple steps. Move the seam inside the unwritten tail. Committed rows
    // are never changed and the pinned footer comes from the settled frame.
    private fun rewindBounce(previous: PixelSlice, band: PixelSlice): Boolean {
        val back = -motionMatcher.lastShift
        if (accepted < 2 || back < 1) return false
        val settled = store.currentHeightPx + band.height + (footer?.height ?: 0) - pending - back
        if (settled < viewportHeight || highWater - settled > minOf(96, band.height / 16)) return false
        val reverse = motionMatcher.verifyBounce(band, previous, back) ?: return false
        if (pending < reverse.top || pending + back > reverse.bottom) return false
        return correctTail(band, back)
    }

    // Android's stretch effect can leave the first half of the overlap
    // aligned while expanding the last rows. No single reverse translation
    // can undo that. Match the settled page directly to the frame that
    // supplied the last written seam. Never move or rewrite committed rows.
    private fun recoverStretchedTail(band: PixelSlice): Boolean {
        val base = previousAnchor ?: return false
        val recovered = motionMatcher.find(base, band) ?: return false
        val back = lastDelta - recovered.delta
        val cut = pending + lastDelta
        val settled = store.currentHeightPx + band.height + (footer?.height ?: 0) - pending - back
        if (back <= 0 || settled < viewportHeight || highWater - settled > minOf(96, band.height / 16)) return false
        if (cut !in (recovered.top + recovered.delta)..recovered.bottom) return false
        return correctTail(band, back)
    }

    private fun correctTail(band: PixelSlice, back: Int): Boolean {
        pending += back
        lastDelta -= back
        anchor = band
        accepted++
        report()
        return true
    }
}
