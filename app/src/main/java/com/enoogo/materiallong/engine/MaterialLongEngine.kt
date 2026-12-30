package com.enoogo.materiallong.engine

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.domain.model.CaptureProgress
import com.enoogo.materiallong.engine.model.MaterialLongState
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.engine.model.TileMetadata
import com.enoogo.materiallong.platform.MaterialLongLogStore
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.service.gesture.model.ControlledScrollCommand
import java.io.IOException

class MaterialLongEngine(
    private val overlapMatcher: OverlapMatcher,
    private val antiFlingController: AntiFlingController?,
    private val tileStore: TileStore,
    private val frameCapturer: FrameCapturer,
    private val varianceMaskEngine: TemporalVarianceMask = TemporalVarianceMask(),
    val screenDensity: Float = overlapMatcher.screenDensity,
    private val minimumFreeStorageBytes: Long = 64L * 1024 * 1024
) {
    private val _state = MutableStateFlow(MaterialLongState.IDLE)
    val state: StateFlow<MaterialLongState> = _state.asStateFlow()

    private val weaveMutex = Mutex()
    private val frameWindow = mutableListOf<PixelSlice>()

    @Volatile
    private var isStopRequested = false
    @Volatile
    private var requestedStopReason = CaptureCompletion.USER_STOPPED

    var completionReason: CaptureCompletion = CaptureCompletion.COMPLETED
        private set
    var failureMessage: String? = null
        private set

    internal suspend fun startContinuousWeaving(
        signals: ScrollSignals,
        scrollCommand: ControlledScrollCommand? = null,
        onProgress: (CaptureProgress) -> Unit = {}
    ): List<TileMetadata> {
        if (!weaveMutex.tryLock()) return emptyList()
        try {
            isStopRequested = false
            requestedStopReason = CaptureCompletion.USER_STOPPED
            failureMessage = null
            _state.value = MaterialLongState.CAPTURING
            val session = ContinuousCapture(frameCapturer, tileStore, overlapMatcher, minimumFreeStorageBytes,
                antiFlingController, signals, { if (isStopRequested) requestedStopReason else null }, onProgress)
            val tiles = session.run(scrollCommand)
            completionReason = session.reason
            _state.value = when (completionReason) {
                CaptureCompletion.COMPLETED, CaptureCompletion.USER_STOPPED -> MaterialLongState.COMPLETED
                else -> {
                    failureMessage = completionReason.name.lowercase()
                    MaterialLongState.ERROR
                }
            }
            MaterialLongLogStore.captureEvent("Completion", "continuous=$completionReason height=${tiles.sumOf { it.height }}")
            return tiles
        } finally {
            runCatching { frameCapturer.releaseSession() }
            weaveMutex.unlock()
        }
    }

    suspend fun startWeaving(
        maxFrames: Int = Int.MAX_VALUE,
        scrollCommand: ControlledScrollCommand? = null,
        onProgress: (CaptureProgress) -> Unit = {}
    ): List<TileMetadata> {
        require(maxFrames > 0) { "maxFrames must be positive" }
        if (!weaveMutex.tryLock()) {
            return emptyList()
        }

        var initialFrame: PixelSlice? = null
        var prevSlice: PixelSlice? = null
        var acceptedTail: PixelSlice? = null
        var viewportHeight = 0
        var viewportWidth = 0
        var isInitialFrameWritten = false
        var bottomBarHeight = 0
        var frameCount = 0
        fun reportProgress() {
            val height = if (isInitialFrameWritten) tileStore.currentHeightPx + bottomBarHeight else viewportHeight
            onProgress(CaptureProgress(frameCount, height, viewportHeight))
        }
        fun finalizeContent(): List<TileMetadata> {
            if (!isInitialFrameWritten) {
                isInitialFrameWritten = initialFrame != null
                initialFrame?.let { tileStore.appendStrip(it) }
            } else if (bottomBarHeight > 0) {
                val last = prevSlice ?: initialFrame
                val footerHeight = bottomBarHeight
                bottomBarHeight = 0
                if (last != null) tileStore.appendStrip(last.crop(last.height - footerHeight, footerHeight))
            }
            acceptedTail?.let {
                acceptedTail = null
                tileStore.finalizeTiles()
                tileStore.appendStrip(it)
            }
            return tileStore.finalizeTiles()
        }

        try {
            isStopRequested = false
            requestedStopReason = CaptureCompletion.USER_STOPPED
            completionReason = CaptureCompletion.COMPLETED
            failureMessage = null
            com.enoogo.materiallong.platform.MaterialLongLogStore.captureEvent("startWeaving", "maxFrames=$maxFrames scrollCommand=$scrollCommand")
            frameCapturer.setCaptureSpan(CaptureSpan.BAND)
            frameCapturer.prepareSession()
            tileStore.clear()
            frameWindow.clear()
            _state.value = MaterialLongState.CAPTURING

            // Full-height mode: the very first frame already contains everything above the
            // band, so no second screenshot is needed (and no screenshot-rate limiting).
            val fullHeight = frameCapturer.fullHeightMode
            if (fullHeight) frameCapturer.setCaptureSpan(CaptureSpan.FIRST)

            var hasStitchedAny = false
            var consecutiveStationaryCount = 0
            var consecutiveDynamicCount = 0
            var failedScrollAttempts = 0
            var lastMatchSad = 0.0f

            val captured0 = frameCapturer.captureFrame() ?: run {
                Log.e(TAG, "captureFrame failed for initial frame")
                completionReason = frameCapturer.failureReason
                failureMessage = completionReason.name.lowercase()
                _state.value = MaterialLongState.ERROR
                return emptyList()
            }
            Log.i(TAG, "Initial frame captured: ${captured0.width}x${captured0.height}")
            val topExtra = if (fullHeight) {
                frameCapturer.contentTopInScreen.coerceIn(0, (captured0.height - 1).coerceAtLeast(0))
            } else 0
            val matchFrame = if (topExtra > 0) captured0.crop(topExtra, captured0.height - topExtra) else captured0
            viewportHeight = captured0.height
            viewportWidth = captured0.width
            initialFrame = captured0
            if (fullHeight) acceptedTail = frameCapturer.takeSingleScreenTail()
            val extraRows = acceptedTail?.height ?: 0
            frameWindow.add(matchFrame)
            prevSlice = matchFrame
            frameCount = 1
            reportProgress()
            if (fullHeight) frameCapturer.setCaptureSpan(CaptureSpan.LAST)

            // Condition 1: Adaptive gesture coordinate mapping with double-clamped stroke
            var effectiveCommand = scrollCommand ?: run {
                val w = matchFrame.width.toFloat()
                val h = matchFrame.height.toFloat()
                val strokeDist = minOf(h * 0.35f, 280.0f * screenDensity)
                val centerX = w * 0.50f
                // Frames are cropped to the user's region, but injected gestures use screen
                // coordinates: shift the stroke into the selected band.
                val centerY = frameCapturer.contentTopInScreen + h * 0.50f
                ControlledScrollCommand(
                    startX = centerX,
                    startY = centerY + strokeDist / 2.0f,
                    endX = centerX,
                    endY = centerY - strokeDist / 2.0f,
                    moveDurationMs = 550L,
                    holdDurationMs = 150L
                )
            }

            for (frameIndex in 1 until maxFrames) {
                if (isStopRequested) {
                    Log.i(TAG, "Stop requested at frame $frameIndex")
                    completionReason = requestedStopReason
                    if (requestedStopReason == CaptureCompletion.USER_STOPPED) {
                        _state.value = MaterialLongState.STOPPING
                    } else {
                        failureMessage = requestedStopReason.name.lowercase()
                        _state.value = MaterialLongState.ERROR
                    }
                    break
                }
                if (!tileStore.hasSpace(minimumFreeStorageBytes, viewportHeight.toLong() * viewportWidth * 4)) {
                    completionReason = CaptureCompletion.STORAGE_FULL
                    failureMessage = "storage_full"
                    _state.value = MaterialLongState.ERROR
                    break
                }
                val currentPrev = prevSlice ?: break
                var candidateTail: PixelSlice? = null
                Log.d(TAG, "Processing frame $frameIndex...")
                when (val step = processFrameStep(
                    prevSlice = currentPrev,
                    readBand = {
                        val screen = frameCapturer.captureFrame()
                        if (screen != null && extraRows > 0 && screen.height == currentPrev.height + extraRows) {
                            candidateTail = screen.crop(currentPrev.height, extraRows)
                            screen.crop(0, currentPrev.height)
                        } else {
                            candidateTail = null
                            screen
                        }
                    },
                    command = effectiveCommand,
                    onMotion = { top, bottom ->
                        if (scrollCommand != null) {
                            val span = bottom - top
                            val distance = minOf(span * 0.36f, 700f, 280f * screenDensity)
                            if (distance >= 48f) {
                                // Keep the original x and touch-down point to avoid the overlay.
                                val end = maxOf(scrollCommand.startY - distance,
                                    frameCapturer.contentTopInScreen + top + 12f)
                                if (end < scrollCommand.startY - 32f)
                                    effectiveCommand = scrollCommand.copy(endY = end)
                            }
                        }
                    },
                    frameIndex = frameIndex,
                    hasStitchedAny = hasStitchedAny,
                    initialFrame = initialFrame,
                    isInitialFrameWritten = isInitialFrameWritten,
                    bottomBarHeight = bottomBarHeight,
                    consecutiveStationaryCount = consecutiveStationaryCount,
                    consecutiveDynamicCount = consecutiveDynamicCount,
                    onSeamUpdated = { detectedHeight ->
                        isInitialFrameWritten = true
                        initialFrame = null
                        bottomBarHeight = detectedHeight
                    },
                    onCountersUpdated = { statCount, dynCount, lastSad ->
                        consecutiveStationaryCount = statCount
                        consecutiveDynamicCount = dynCount
                        lastMatchSad = lastSad
                    }
                )) {
                    FrameStepResult.RetryScroll -> {
                        // No motion was observed. Keep the last accepted frame and do
                        // not let a cancelled gesture vote for end-of-page.
                        if (++failedScrollAttempts >= 3) {
                            completionReason = CaptureCompletion.SCROLL_FAILED
                            failureMessage = completionReason.name.lowercase()
                            _state.value = MaterialLongState.ERROR
                            break
                        }
                        delay(400L * failedScrollAttempts)
                        continue
                    }
                    is FrameStepResult.Continue -> {
                        failedScrollAttempts = 0
                        prevSlice = step.nextSlice
                        if (isInitialFrameWritten) acceptedTail = candidateTail
                        hasStitchedAny = true
                        frameCount++
                    }
                    is FrameStepResult.Completed -> {
                        if (step.finalSlice != null) {
                            prevSlice = step.finalSlice
                            if (isInitialFrameWritten) acceptedTail = candidateTail
                        }
                        hasStitchedAny = true
                        if (step.finalSlice != null) frameCount++
                        completionReason = if (isStopRequested) requestedStopReason else CaptureCompletion.COMPLETED
                        _state.value = if (isStopRequested && requestedStopReason != CaptureCompletion.USER_STOPPED) MaterialLongState.ERROR else MaterialLongState.COMPLETED
                        if (_state.value == MaterialLongState.ERROR) failureMessage = completionReason.name.lowercase()
                        break
                    }
                    is FrameStepResult.Error -> {
                        completionReason = step.reason
                        failureMessage = step.reason.name.lowercase()
                        _state.value = MaterialLongState.ERROR
                        break
                    }
                    is FrameStepResult.Stop -> {
                        if (isStopRequested && requestedStopReason == CaptureCompletion.USER_STOPPED) {
                            completionReason = requestedStopReason
                            _state.value = MaterialLongState.COMPLETED
                            break
                        }
                        completionReason = if (isStopRequested) requestedStopReason else step.reason
                        failureMessage = completionReason.name.lowercase()
                        _state.value = MaterialLongState.ERROR
                        break
                    }
                }
                reportProgress()
            }

            if (_state.value != MaterialLongState.ERROR && _state.value != MaterialLongState.COMPLETED) {
                // Explicit caller caps are safety interruptions, not a claim that the bottom was reached.
                completionReason = if (isStopRequested) requestedStopReason else CaptureCompletion.INTERRUPTED
                _state.value = if (isStopRequested && requestedStopReason != CaptureCompletion.USER_STOPPED) MaterialLongState.ERROR else MaterialLongState.COMPLETED
                if (_state.value == MaterialLongState.ERROR) failureMessage = completionReason.name.lowercase()
            }

            val tiles = finalizeContent()
            Log.i(TAG, "Full-height=$fullHeight tiles=${tiles.size}")
            onProgress(CaptureProgress(frameCount, tiles.sumOf { it.height }, viewportHeight))
            Log.i(TAG, "Weaving finalized: state=${_state.value}, hasStitchedAny=$hasStitchedAny, tileCount=${tiles.size}")
            com.enoogo.materiallong.platform.MaterialLongLogStore.completionWithSad(completionReason, frameCount, tiles.sumOf { it.height }, lastMatchSad)
            return tiles
        } catch (e: Exception) {
            Log.e(TAG, "Exception during weaving", e)
            _state.value = MaterialLongState.ERROR
            runCatching { antiFlingController?.cancelCurrentGesture() }
            completionReason = when (e) {
                is IOException -> CaptureCompletion.STORAGE_FULL
                is CancellationException -> if (isStopRequested) requestedStopReason else CaptureCompletion.INTERRUPTED
                else -> CaptureCompletion.INTERRUPTED
            }
            failureMessage = completionReason.name.lowercase()
            if (completionReason == CaptureCompletion.USER_STOPPED) _state.value = MaterialLongState.COMPLETED
            // A cancelled service must still close and commit valid image rows before releasing capture.
            return withContext(NonCancellable) {
                if (e is IOException) tileStore.salvageTiles()
                else runCatching { finalizeContent() }.getOrElse { tileStore.salvageTiles() }
            }
        } finally {
            runCatching { frameCapturer.releaseSession() }
            frameWindow.clear()
            weaveMutex.unlock()
        }
    }

    /**
     * Manual capture waits for stable user-scrolled content. Only clean, accepted frames
     * enter the tile store; polling and an unchanged display never count as another screen.
     */
    suspend fun startManualWeaving(
        maxFrames: Int = Int.MAX_VALUE,
        onProgress: (CaptureProgress) -> Unit = {},
        onUnmatched: (Boolean) -> Unit = {},
        onReverse: () -> Unit = {}
    ): List<TileMetadata> {
        require(maxFrames > 0) { "maxFrames must be positive" }
        if (!weaveMutex.tryLock()) return emptyList()

        val analyzer = ManualFrameAnalyzer(overlapMatcher)
        var initialFrame: PixelSlice? = null
        var anchor: PixelSlice? = null
        var anchorRaw: PixelSlice? = null
        var acceptedTail: PixelSlice? = null
        var anchorChanges: BooleanArray? = null
        var initialWritten = false
        var bottomBarHeight = 0
        var frameCount = 0
        var viewportHeight = 0
        var viewportWidth = 0
        var unmatchedActive = false
        fun mergeChanges(existing: BooleanArray?, observed: BooleanArray): BooleanArray {
            if (existing != null) for (index in observed.indices)
                observed[index] = observed[index] || existing.getOrElse(index) { false }
            return observed
        }
        fun reportProgress() {
            val height = if (initialWritten) tileStore.currentHeightPx + bottomBarHeight else viewportHeight
            onProgress(CaptureProgress(frameCount, height, viewportHeight))
        }
        fun finalizeContent(): List<TileMetadata> {
            if (!initialWritten) {
                initialFrame?.let {
                    initialWritten = true
                    tileStore.appendStrip(it)
                }
            } else if (bottomBarHeight > 0) {
                val footer = bottomBarHeight
                bottomBarHeight = 0
                anchor?.let { tileStore.appendStrip(it.crop(it.height - footer, footer)) }
            }
            acceptedTail?.let {
                acceptedTail = null
                tileStore.appendStrip(it)
            }
            return tileStore.finalizeTiles()
        }
        fun fail(reason: CaptureCompletion) {
            completionReason = reason
            failureMessage = reason.name.lowercase()
            _state.value = MaterialLongState.ERROR
        }

        try {
            isStopRequested = false
            requestedStopReason = CaptureCompletion.USER_STOPPED
            completionReason = CaptureCompletion.COMPLETED
            failureMessage = null
            frameCapturer.setCaptureSpan(CaptureSpan.BAND)
            frameCapturer.prepareSession()
            tileStore.clear()
            _state.value = MaterialLongState.CAPTURING

            val fullHeight = frameCapturer.fullHeightMode
            if (fullHeight) frameCapturer.setCaptureSpan(CaptureSpan.FIRST)

            var handledRaw: PixelSlice? = null
            var firstAttempts = 0
            var initialRaw: PixelSlice? = null
            var initialScreen: PixelSlice? = null
            var initialStableSamples = 0
            while (anchor == null && !isStopRequested) {
                if (firstAttempts++ >= FIRST_FRAME_ATTEMPTS) {
                    fail(CaptureCompletion.INTERRUPTED)
                    return emptyList()
                }
                val screen = when (val sample = frameCapturer.sampleFrame()) {
                    FrameSample.NoNewFrame -> initialScreen
                    is FrameSample.Failed -> {
                        fail(sample.reason)
                        return emptyList()
                    }
                    is FrameSample.Available -> sample.frame
                }
                if (isStopRequested) break
                if (screen != null) {
                    initialScreen = screen
                    val above = if (fullHeight) frameCapturer.contentTopInScreen else 0
                    if (above !in 0 until screen.height) {
                        fail(CaptureCompletion.ALIGNMENT_FAILED)
                        return emptyList()
                    }
                    val raw = screen.crop(above, screen.height - above)
                    val priorInitialRaw = initialRaw
                    initialStableSamples = if (priorInitialRaw?.let { analyzer.samePosition(it, raw) } == true) {
                        initialStableSamples + 1
                    } else 1
                    initialRaw = raw
                    if (initialStableSamples >= STABLE_SAMPLE_COUNT) {
                        when (val clean = frameCapturer.captureCleanFrame(screen)) {
                            FrameSample.NoNewFrame -> Unit
                            is FrameSample.Failed -> {
                                fail(clean.reason)
                                return emptyList()
                            }
                            is FrameSample.Available -> {
                                if (isStopRequested) break
                                if (clean.frame.height != screen.height) {
                                    fail(CaptureCompletion.ALIGNMENT_FAILED)
                                    return emptyList()
                                }
                                val band = clean.frame.crop(above, raw.height)
                                if (analyzer.isSecureBlocked(band)) {
                                    fail(CaptureCompletion.SECURE_BLOCKED)
                                    return emptyList()
                                }
                                if (analyzer.samePosition(raw, band)) {
                                    if (above > 0) tileStore.appendStrip(clean.frame.crop(0, above))
                                    if (fullHeight) {
                                        acceptedTail = frameCapturer.takeSingleScreenTail()
                                        frameCapturer.setCaptureSpan(CaptureSpan.LAST)
                                    }
                                    initialFrame = band
                                    anchor = band
                                    anchorRaw = raw
                                    anchorChanges = mergeChanges(priorInitialRaw?.let { analyzer.changedRegions(it, raw) },
                                        analyzer.changedRegions(raw, band))
                                    handledRaw = raw
                                    viewportWidth = band.width
                                    viewportHeight = band.height
                                    initialRaw = null
                                    initialScreen = null
                                    frameCount = 1
                                    reportProgress()
                                } else initialStableSamples = 0
                            }
                        }
                    }
                }
                if (anchor == null && !isStopRequested) delay(MANUAL_SAMPLE_INTERVAL_MS)
            }

            var previousRaw: PixelSlice? = handledRaw
            var previousScreen: PixelSlice? = null
            var stableSamples = 1
            while (anchor != null && frameCount < maxFrames && !isStopRequested) {
                delay(MANUAL_SAMPLE_INTERVAL_MS)
                if (isStopRequested) break
                if (!tileStore.hasSpace(minimumFreeStorageBytes, viewportHeight.toLong() * viewportWidth * 4)) {
                    fail(CaptureCompletion.STORAGE_FULL)
                    break
                }
                val screen = when (val sample = frameCapturer.sampleFrame()) {
                    // ImageReader need not publish duplicate buffers on an idle display.
                    // A previously changed sample can settle during a quiet interval;
                    // the clean confirmation below still verifies its position.
                    FrameSample.NoNewFrame -> previousScreen ?: continue
                    is FrameSample.Failed -> {
                        fail(sample.reason)
                        break
                    }
                    is FrameSample.Available -> sample.frame
                }
                if (isStopRequested) break
                if (screen.height != viewportHeight + (acceptedTail?.height ?: 0)) {
                    fail(CaptureCompletion.ALIGNMENT_FAILED)
                    break
                }
                previousScreen = screen
                val raw = screen.crop(0, viewportHeight)
                val priorRaw = previousRaw
                stableSamples = if (priorRaw?.let { analyzer.samePosition(it, raw) } == true) {
                    stableSamples + 1
                } else 1
                previousRaw = raw
                val repeatsHandledFrame = handledRaw?.let { analyzer.samePosition(it, raw) } == true
                if (repeatsHandledFrame && !unmatchedActive) {
                    anchorRaw?.takeIf { analyzer.samePosition(it, raw) }?.let { original ->
                        val changes = analyzer.changedRegions(original, raw)
                        val existing = anchorChanges
                        if (existing != null) for (index in changes.indices) changes[index] = changes[index] || existing[index]
                        anchorChanges = changes
                    }
                    continue
                }
                if (stableSamples < STABLE_SAMPLE_COUNT || (unmatchedActive && handledRaw == raw)) continue
                val sampledChanges = priorRaw?.let { analyzer.changedRegions(it, raw) }

                val cleanScreen = when (val sample = frameCapturer.captureCleanFrame(screen)) {
                    FrameSample.NoNewFrame -> continue
                    is FrameSample.Failed -> {
                        fail(sample.reason)
                        break
                    }
                    is FrameSample.Available -> sample.frame
                }
                // End never initiates a new screenshot. An in-flight read after End is also
                // discarded, since a notification panel or return transition may now be visible.
                if (isStopRequested) break
                if (cleanScreen.height != screen.height) {
                    fail(CaptureCompletion.ALIGNMENT_FAILED)
                    break
                }
                val clean = cleanScreen.crop(0, viewportHeight)
                if (!analyzer.samePosition(raw, clean)) {
                    stableSamples = 0
                    continue
                }
                // Playing tiles can change during the transparent-window fence/read.
                // These two frames have a confirmed identical layout, so include that
                // observed temporal change rather than treating it as a wrong seam.
                val candidateChanges = mergeChanges(sampledChanges, analyzer.changedRegions(raw, clean))
                val currentAnchor = anchor ?: break
                _state.value = MaterialLongState.WEAVING
                val matchStarted = System.nanoTime()
                val motion = analyzer.analyze(currentAnchor, clean, anchorChanges, candidateChanges)
                Log.d(TAG, "Manual match: $motion, ${analyzer.lastDecisionDetails}, ${(System.nanoTime() - matchStarted) / 1_000_000} ms")
                when (motion) {
                    ManualFrameAnalyzer.Motion.Stationary -> {
                        handledRaw = raw
                        if (unmatchedActive) {
                            unmatchedActive = false
                            onUnmatched(false)
                        }
                    }
                    ManualFrameAnalyzer.Motion.Reverse -> {
                        handledRaw = raw
                        if (unmatchedActive) {
                            unmatchedActive = false
                            onUnmatched(false)
                        }
                        // The accepted anchor stays unchanged. Re-show forward instructions
                        // even for users whose ordinary guide has become a compact route.
                        onReverse()
                    }
                    is ManualFrameAnalyzer.Motion.Forward -> {
                        if (!initialWritten) {
                            val first = initialFrame ?: currentAnchor
                            // A translucent pinned bar has changing background pixels, so
                            // same-position color alone cannot identify its whole extent.
                            val unmatchedEdge = (first.height - analyzer.scrollingBottom)
                                .coerceIn(0, first.height - motion.deltaY)
                            bottomBarHeight = maxOf(detectBottomBarHeight(first, clean, motion.deltaY), unmatchedEdge)
                            initialWritten = true
                            tileStore.appendStrip(first.crop(0, first.height - bottomBarHeight))
                            initialFrame = null
                        } else if (bottomBarHeight > 0) {
                            val end = minOf(analyzer.scrollingBottom,
                                currentAnchor.height - detectBottomBarHeight(currentAnchor, clean, motion.deltaY))
                            bottomBarHeight = extendBody(currentAnchor, bottomBarHeight, end)
                        }
                        appendIncrementStrip(clean, motion.deltaY, bottomBarHeight)
                        if (cleanScreen.height > viewportHeight)
                            acceptedTail = cleanScreen.crop(viewportHeight, cleanScreen.height - viewportHeight)
                        anchor = clean
                        anchorRaw = raw
                        anchorChanges = candidateChanges
                        handledRaw = raw
                        if (unmatchedActive) {
                            unmatchedActive = false
                            onUnmatched(false)
                        }
                        frameCount++
                        reportProgress()
                    }
                    ManualFrameAnalyzer.Motion.SecureBlocked -> {
                        fail(CaptureCompletion.SECURE_BLOCKED)
                        break
                    }
                    ManualFrameAnalyzer.Motion.Unmatched -> {
                        // This candidate already settled across samples and was confirmed
                        // at the same position by a clean read. Waiting for another identical
                        // failure silences feedback whenever the user or a video keeps moving.
                        if (!unmatchedActive) {
                            unmatchedActive = true
                            onUnmatched(true)
                        }
                        handledRaw = raw
                    }
                }
                _state.value = MaterialLongState.CAPTURING
            }

            if (_state.value != MaterialLongState.ERROR) {
                completionReason = when {
                    isStopRequested && requestedStopReason != CaptureCompletion.USER_STOPPED -> requestedStopReason
                    unmatchedActive -> CaptureCompletion.ALIGNMENT_FAILED
                    isStopRequested -> requestedStopReason
                    else -> CaptureCompletion.INTERRUPTED
                }
                _state.value = if (completionReason == CaptureCompletion.USER_STOPPED || completionReason == CaptureCompletion.INTERRUPTED) {
                    MaterialLongState.COMPLETED
                } else MaterialLongState.ERROR
                if (_state.value == MaterialLongState.ERROR) failureMessage = completionReason.name.lowercase()
            }
            val tiles = finalizeContent()
            if (frameCount > 0) onProgress(CaptureProgress(frameCount, tiles.sumOf { it.height }, viewportHeight))
            return tiles
        } catch (exception: Exception) {
            Log.e(TAG, "Exception during manual capture", exception)
            completionReason = when (exception) {
                is IOException -> CaptureCompletion.STORAGE_FULL
                is CancellationException -> if (isStopRequested) requestedStopReason else CaptureCompletion.INTERRUPTED
                else -> CaptureCompletion.INTERRUPTED
            }
            failureMessage = completionReason.name.lowercase()
            _state.value = if (completionReason == CaptureCompletion.USER_STOPPED) MaterialLongState.COMPLETED else MaterialLongState.ERROR
            return withContext(NonCancellable) {
                if (exception is IOException) tileStore.salvageTiles()
                else runCatching { finalizeContent() }.getOrElse { tileStore.salvageTiles() }
            }
        } finally {
            runCatching { frameCapturer.releaseSession() }
            weaveMutex.unlock()
        }
    }

    fun stop(reason: CaptureCompletion = CaptureCompletion.USER_STOPPED) {
        requestedStopReason = reason
        isStopRequested = true
        frameCapturer.stopRetries()
    }

    fun detectBottomBarHeight(
        frame0: PixelSlice,
        frame1: PixelSlice,
        deltaY: Int
    ): Int {
        if (deltaY <= 0) return 0
        val w = minOf(frame0.width, frame1.width)
        val h = minOf(frame0.height, frame1.height)
        val maxFooterH = minOf(h / 4, 600)
        val startX = (w * 0.1f).toInt()
        val endX = (w * 0.9f).toInt()

        var detectedFooterH = 0
        var consecutiveMotionRows = 0

        for (offset in 0 until maxFooterH) {
            val y = h - 1 - offset
            val yShifted = y - deltaY
            if (yShifted < 0) break

            var staticDiffSum = 0L
            var motionDiffSum = 0L
            var samples = 0

            for (x in startX until endX step 4) {
                val p0 = frame0.getPixel(x, y)
                val p1 = frame1.getPixel(x, y)
                val p1Shifted = frame1.getPixel(x, yShifted)

                val l0 = ((77 * ((p0 ushr 16) and 0xFF) + 150 * ((p0 ushr 8) and 0xFF) + 29 * (p0 and 0xFF)) ushr 8)
                val l1 = ((77 * ((p1 ushr 16) and 0xFF) + 150 * ((p1 ushr 8) and 0xFF) + 29 * (p1 and 0xFF)) ushr 8)
                val l1s = ((77 * ((p1Shifted ushr 16) and 0xFF) + 150 * ((p1Shifted ushr 8) and 0xFF) + 29 * (p1Shifted and 0xFF)) ushr 8)

                staticDiffSum += kotlin.math.abs(l0 - l1)
                motionDiffSum += kotlin.math.abs(l0 - l1s)
                samples++
            }

            val rStatic = staticDiffSum.toFloat() / maxOf(1, samples)
            val rMotion = motionDiffSum.toFloat() / maxOf(1, samples)

            val isStaticRow = (rStatic <= 8.0f && rMotion > 12.0f)
            if (isStaticRow) {
                detectedFooterH = offset + 1
                consecutiveMotionRows = 0
            } else if (rMotion < rStatic && rMotion <= 10.0f) {
                consecutiveMotionRows++
                if (consecutiveMotionRows >= 12) {
                    break
                }
            }
        }

        val minBottomBarPx = maxOf(20, (24.0f * screenDensity).toInt())
        return if (detectedFooterH >= minBottomBarPx) detectedFooterH else 0
    }

    private suspend fun processFrameStep(
        prevSlice: PixelSlice,
        readBand: suspend () -> PixelSlice?,
        command: ControlledScrollCommand,
        onMotion: (Int, Int) -> Unit,
        frameIndex: Int,
        hasStitchedAny: Boolean,
        initialFrame: PixelSlice?,
        isInitialFrameWritten: Boolean,
        bottomBarHeight: Int,
        consecutiveStationaryCount: Int,
        consecutiveDynamicCount: Int,
        onSeamUpdated: (Int) -> Unit,
        onCountersUpdated: (Int, Int, Float) -> Unit
    ): FrameStepResult {
        // Drop the oldest sample before requesting a new hardware buffer. Never
        // recycle the original until its header and body are safely on disk.
        if (frameWindow.size == 3) {
            val retired = frameWindow.removeAt(0)
            if (retired.pixels !== initialFrame?.pixels) frameCapturer.recycleFrame(retired)
        }
        val gestureCompleted = antiFlingController?.executeControlledScroll(command) == true
        if (!gestureCompleted) {
            MaterialLongLogStore.captureEvent("scroll unconfirmed", "frame=$frameIndex checking movement")
        }

        // Settling delay: allow target app VSYNC layout, redraw and overscroll spring bounce to settle
        delay(350L)
        if (isStopRequested) return if (requestedStopReason == CaptureCompletion.USER_STOPPED) {
            FrameStepResult.Completed()
        } else {
            FrameStepResult.Stop(requestedStopReason)
        }

        _state.value = MaterialLongState.CAPTURING
        var nextSlice = readBand() ?: run {
            MaterialLongLogStore.captureEvent("frame unavailable", "frame=$frameIndex reason=${frameCapturer.failureReason}")
            return FrameStepResult.Stop(frameCapturer.failureReason)
        }

        if (prevSlice.width != nextSlice.width || prevSlice.height != nextSlice.height)
            return FrameStepResult.Error(CaptureCompletion.ALIGNMENT_FAILED)
        _state.value = MaterialLongState.WEAVING
        frameWindow.add(nextSlice)

        fun fallbackMask() = if (frameWindow.size == 3) {
            varianceMaskEngine.computeRowMask(frameWindow[0], frameWindow[1], frameWindow[2])
        } else {
            null
        }

        // The injected stroke travels a known distance; a controlled drag moves the page by
        // roughly that much. Hand it to the matcher so periodic-list alias peaks cannot win
        // on noise (field: 653px strokes answered 116px/44px → content silently dropped).
        val expectedDeltaY = kotlin.math.round(command.startY - command.endY).toInt().coerceAtLeast(0)
        var matchResult = overlapMatcher.match(
            prevSlice = prevSlice,
            nextSlice = nextSlice,
            fallbackMask = ::fallbackMask,
            expectedDeltaY = expectedDeltaY
        )

        // A stale screenshot or a loading page can look exactly like the bottom.
        // Re-sample against the accepted anchor before attempting another drag.
        if ((matchResult.isDynamicScene || matchResult.isDeformedMatch ||
                (matchResult.isStationary && (!gestureCompleted || hasStitchedAny))) && !isStopRequested) {
            // Re-sample after bounce without injecting another gesture. Keep
            // the previous accepted anchor until the replacement is verified.
            delay(380)
            if (isStopRequested) return if (requestedStopReason == CaptureCompletion.USER_STOPPED)
                FrameStepResult.Completed() else FrameStepResult.Stop(requestedStopReason)
            frameCapturer.recycleFrame(nextSlice)
            val replacement = readBand() ?: return FrameStepResult.Stop(frameCapturer.failureReason)
            if (replacement.width != prevSlice.width || replacement.height != prevSlice.height)
                return FrameStepResult.Error(CaptureCompletion.ALIGNMENT_FAILED)
            nextSlice = replacement
            frameWindow[frameWindow.lastIndex] = replacement
            matchResult = overlapMatcher.match(prevSlice, replacement, expectedDeltaY = expectedDeltaY)
        }

        Log.d(TAG, "Frame $frameIndex matchResult: deltaY=${matchResult.deltaY}, isBottomReached=${matchResult.isBottomReached}, isStationary=${matchResult.isStationary}, isDynamicScene=${matchResult.isDynamicScene}, isSecureBlocked=${matchResult.isSecureBlocked}, sadScore=${matchResult.sadScore}, ambiguityRatio=${matchResult.ambiguityRatio}")


        if (matchResult.isSecureBlocked) return FrameStepResult.Error(CaptureCompletion.SECURE_BLOCKED)

        if (!gestureCompleted && matchResult.isStationary && !matchResult.isDeformedMatch) {
            frameCapturer.recycleFrame(frameWindow.removeAt(frameWindow.lastIndex))
            return FrameStepResult.RetryScroll
        }

        val newStatCount = if (matchResult.isStationary && !matchResult.isDeformedMatch) consecutiveStationaryCount + 1 else 0
        val newDynCount = if (matchResult.isDynamicScene) consecutiveDynamicCount + 1 else 0
        onCountersUpdated(newStatCount, newDynCount, matchResult.sadScore)

        if (matchResult.isDynamicScene || matchResult.isDeformedMatch) return FrameStepResult.Error(CaptureCompletion.ALIGNMENT_FAILED)

        var currentBottomBarH = bottomBarHeight
        if (matchResult.deltaY > 0 && !isInitialFrameWritten && initialFrame != null) {
            val bottom = matchResult.movingBottom
            if (bottom != null) onMotion(matchResult.movingTop, bottom)
            // A cut slightly inside the overlap is valid too. The held-back tail
            // is restored exactly once from the last accepted frame.
            currentBottomBarH = if (bottom != null) prevSlice.height - bottom
                else detectBottomBarHeight(prevSlice, nextSlice, matchResult.deltaY)
            val bodyHeight = initialFrame.height - currentBottomBarH
            onSeamUpdated(currentBottomBarH)
            if (bodyHeight > 0) {
                tileStore.appendStrip(initialFrame.crop(0, bodyHeight))
            }
            Log.i(TAG, "Initial frame written with bodyHeight=$bodyHeight, bottomBarHeight=$currentBottomBarH")
        } else if (matchResult.deltaY > 0 && bottomBarHeight > 0 && isInitialFrameWritten) {
            val end = matchResult.movingBottom ?: (prevSlice.height - bottomBarHeight)
            currentBottomBarH = extendBody(prevSlice, bottomBarHeight, end)
            if (currentBottomBarH != bottomBarHeight) onSeamUpdated(currentBottomBarH)
        }

        // Confirm with another controlled drag after a pause (e.g. lazy loading).
        val isBottom = newStatCount >= 2
        if (newStatCount == 1 && !isStopRequested) delay(500)
        com.enoogo.materiallong.platform.MaterialLongLogStore.log(
            "D", TAG,
            "frame=$frameIndex decision isBottom=$isBottom (bottom=${matchResult.isBottomReached}, stat=$newStatCount/${consecutiveStationaryCount}+1" +
                ") " +
                "deltaY=${matchResult.deltaY} expected=$expectedDeltaY sad=${matchResult.sadScore} initialWritten=$isInitialFrameWritten hasStitched=$hasStitchedAny"
        )

        if (isBottom) {
            if (matchResult.deltaY > 0) {
                appendIncrementStrip(nextSlice, matchResult.deltaY, currentBottomBarH)
                return FrameStepResult.Completed(nextSlice)
            } else if (hasStitchedAny) {
                return FrameStepResult.Completed(nextSlice)
            } else {
                // First frame already stationary: only accept a clean-stop residual. A
                // high residual here is a capture-timing artifact and must not commit a
                // 1-frame "long screenshot".
                return if (matchResult.sadScore <= 8.0f) {
                    FrameStepResult.Completed(nextSlice)
                } else {
                    Log.e(TAG, "Frame $frameIndex failed match with sadScore=${matchResult.sadScore} on initial step")
                    FrameStepResult.Error(CaptureCompletion.ALIGNMENT_FAILED)
                }
            }
        }

        appendIncrementStrip(nextSlice, matchResult.deltaY, currentBottomBarH)
        return FrameStepResult.Continue(nextSlice)
    }

    /**
     * When the next overlap proves that the viewport has grown, release the
     * previously deferred rows from the accepted anchor before advancing.
     * Keeping the first, smaller viewport forever would copy the pinned header
     * on a later long swipe. The committed height plus the held tail is unchanged.
     */
    private fun extendBody(anchor: PixelSlice, held: Int, confirmedEnd: Int): Int {
        val start = anchor.height - held
        if (confirmedEnd <= start) return held
        tileStore.appendStrip(anchor.crop(start, confirmedEnd - start))
        return anchor.height - confirmedEnd
    }

    private fun appendIncrementStrip(nextSlice: PixelSlice, deltaY: Int, bottomBarHeight: Int) {
        if (deltaY > 0) {
            val safeCropStartY = maxOf(0, (nextSlice.height - bottomBarHeight) - deltaY)
            val safeCropHeight = minOf(deltaY, nextSlice.height - safeCropStartY)
            if (safeCropHeight > 0) {
                val strip = nextSlice.crop(
                    startY = safeCropStartY,
                    cropHeight = safeCropHeight
                )
                tileStore.appendStrip(strip)
            }
        }
    }

    private sealed interface FrameStepResult {
        data object RetryScroll : FrameStepResult
        data class Continue(val nextSlice: PixelSlice) : FrameStepResult
        data class Completed(val finalSlice: PixelSlice? = null) : FrameStepResult
        data class Error(val reason: CaptureCompletion) : FrameStepResult
        data class Stop(val reason: CaptureCompletion) : FrameStepResult
    }

    companion object {
        private const val TAG = "MaterialLongWeaving"
        private const val MANUAL_SAMPLE_INTERVAL_MS = 250L
        private const val STABLE_SAMPLE_COUNT = 2
        private const val FIRST_FRAME_ATTEMPTS = 8
    }
}
