package com.enoogo.materiallong.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import com.enoogo.materiallong.App
import com.enoogo.materiallong.domain.model.CaptureCompletion
import com.enoogo.materiallong.domain.model.CaptureProgress
import com.enoogo.materiallong.service.capture.MaterialLongMediaProjectionService
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.model.ManualPhase
import com.enoogo.materiallong.domain.model.ScrollMode
import com.enoogo.materiallong.engine.*
import com.enoogo.materiallong.engine.model.MaterialLongState
import com.enoogo.materiallong.service.capture.FrameCapturerFactory
import com.enoogo.materiallong.platform.CaptureRegionStore
import com.enoogo.materiallong.service.gesture.AccessibilityGestureDispatcher
import com.enoogo.materiallong.service.gesture.AutoScrollCommandFactory
import com.enoogo.materiallong.service.gesture.AntiFlingController
import com.enoogo.materiallong.ui.floating.FloatingOverlayManager
import com.enoogo.materiallong.ui.floating.ContinuousOverlay
import com.enoogo.materiallong.ui.floating.RegionSelectionOverlay
import com.enoogo.materiallong.ui.main.MainActivity
import java.lang.ref.WeakReference

class MaterialLongAccessibilityService : AccessibilityService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlayManager: FloatingOverlayManager? = null
    private var edge: ContinuousOverlay? = null
    private var scrollSignals: ScrollSignals? = null
    private var controlsRequested = false
    @Volatile private var finishBeforeFirstFrame = false
    private val continuous get() = repository.scrollMode.value == ScrollMode.CONTINUOUS
    private var materialLongEngine: MaterialLongEngine? = null
    private var frameCapturer: FrameCapturer? = null
    private var captureJob: Job? = null
    private var serviceBound = false
    private var regionOverlay: RegionSelectionOverlay? = null
    private val repository get() = App.instance.appComponent.materialLongRepository
    /** Set in onServiceConnected; reused by both the bubble and the Quick Settings tile. */
    private var beginAutoCapture: (() -> Unit)? = null

    private var tileStart: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceBound = true
        instance = WeakReference(this)
        repository.updateServiceConnected(true)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        var overlay: FloatingOverlayManager? = null
        val capturer = FrameCapturerFactory.create(this,
            { overlay?.hideBeforeCapture() ?: if (overlay == null) 0L else null },
            { withContext(Dispatchers.Main.immediate) { overlay?.showAfterCapture() } })
        frameCapturer = capturer
        val store = TileStore(App.instance.appComponent.draftStore.tilesDirectory, compressed = true, onCheckpoint = {
            repository.checkpointDraft(it)
            if (repository.lastPersistenceError.value != null) throw java.io.IOException("Draft checkpoint failed")
        })
        val engine = MaterialLongEngine(OverlapMatcher(screenDensity = resources.displayMetrics.density), AntiFlingController(AccessibilityGestureDispatcher(this)), store, capturer)
        materialLongEngine = engine
        edge = ContinuousOverlay(this, wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            onStart = { if (tileStart?.isActive != true) beginAutoCapture?.invoke() },
            onFinish = { finishBeforeFirstFrame = true; engine.stop() }, onCancel = { hideControls() })
        beginAutoCapture = capture@{
            if (repository.captureMode.value != CaptureMode.AUTO || repository.manualSession.value.phase != ManualPhase.IDLE) return@capture
            if (repository.draft.value?.isSaved == false) openPreview()
            else if (captureJob?.isActive != true) {
                val live = continuous
                if (live) {
                    if (edge?.attached != true || previewVisible) return@capture
                    finishBeforeFirstFrame = false
                    edge?.begin()
                }
                captureJob = serviceScope.launch(Dispatchers.IO) {
                    try {
                        if (live && !withContext(Dispatchers.Main) { edge?.awaitClear() == true }) return@launch
                        if (repository.draft.value != null && !repository.discardDraft()) return@launch
                        if (!repository.startWeaving()) return@launch
                        App.instance.exportCoordinator.clearMessage()
                        val region = CaptureRegionStore.load(this@MaterialLongAccessibilityService)
                        val command = AutoScrollCommandFactory.build(
                            region,
                            if (live) edge?.bounds else overlay?.controlBounds,
                            resources.displayMetrics.density
                        )
                        val progress: (CaptureProgress) -> Unit = {
                            if (live && it.frameCount == 1) {
                                if (finishBeforeFirstFrame) engine.stop()
                                else serviceScope.launch { edge?.confirm() }
                            }
                            repository.updateProgress(it.frameCount, it.stitchedHeightPx, it.viewportHeightPx)
                        }
                        val tiles = if (live) {
                            val signals = ScrollSignals()
                            withContext(Dispatchers.Main) { observeScroll(signals) }
                            try {
                                engine.startContinuousWeaving(signals, command, progress)
                            } finally {
                                withContext(NonCancellable + Dispatchers.Main) {
                                    if (scrollSignals === signals) observeScroll(null)
                                }
                            }
                        } else engine.startWeaving(scrollCommand = command, onProgress = progress)
                        if (engine.state.value == MaterialLongState.COMPLETED) repository.finishWeaving(tiles, engine.completionReason)
                        else repository.failWeaving(engine.failureMessage ?: "capture_interrupted", tiles, engine.completionReason)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        // A failed extension or tile write must end the session, not the app.
                        android.util.Log.e("MaterialLongCapture", "Capture session failed", error)
                        runCatching {
                            repository.failWeaving("capture_interrupted", emptyList(), CaptureCompletion.INTERRUPTED)
                        }
                    } finally {
                        // Same exit as the proven bubble flow: retire the floating control and
                        // hand the result to the preview.
                        withContext(Dispatchers.Main) {
                            controlsRequested = false
                            if (live) {
                                edge?.hide()
                                if (Build.VERSION.SDK_INT == 29) MaterialLongMediaProjectionService.stop(this@MaterialLongAccessibilityService)
                                repository.setOverlayVisible(false)
                                getSharedPreferences("overlay", MODE_PRIVATE).edit().putBoolean("enabled", false).apply()
                            } else overlay?.dismissOverlay()
                            openPreview()
                        }
                    }
                }
            }
        }
        overlay = FloatingOverlayManager(this, wm, repository, serviceScope,
            onStartCapture = { if (tileStart?.isActive != true) beginAutoCapture?.invoke() },
            onStopCapture = {
                engine.stop()
                // Stop is an explicit "I am done": hide the floating control right away while
                // the already-captured rows are finalized in the background.
                overlay?.dismissOverlay()
            },
            onOpenPreview = { openPreview() }
        )
        overlayManager = overlay
        overlay.setPreviewVisible(previewVisible)
        serviceScope.launch {
            combine(repository.isProjectionGranted, repository.captureMode, repository.manualSession, repository.scrollMode) { granted, mode, manual, _ ->
                granted && mode == CaptureMode.AUTO && manual.phase == ManualPhase.IDLE
            }.collect { granted ->
                if (!granted && captureJob?.isActive == true) {
                    val reason = if (!repository.isProjectionGranted.value) CaptureCompletion.PERMISSION_LOST
                        else CaptureCompletion.INTERRUPTED
                    com.enoogo.materiallong.platform.MaterialLongLogStore.captureEvent("automatic mode unavailable", "reason=$reason")
                    engine.stop(reason)
                }
                controlsRequested = granted && getSharedPreferences("overlay", MODE_PRIVATE).getBoolean("enabled", !continuous)
                renderControls()
            }
        }
    }

    private fun renderControls() {
        val visible = controlsRequested && regionOverlay?.isVisible != true
        if (!continuous && visible) {
            edge?.hide()
            overlayManager?.show()
        } else {
            overlayManager?.hide()
            if (visible && !previewVisible) edge?.show() else edge?.hide()
            repository.setOverlayVisible(edge?.attached == true)
        }
    }

    fun openRegionEditor() {
        if (regionOverlay?.isVisible == true) return
        val editor = RegionSelectionOverlay(
            this,
            getSystemService(WINDOW_SERVICE) as WindowManager,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        ) {
            // Confirmed or cancelled: hand the floating icon back so the next tap starts
            // a capture instead of reopening this editor.
            regionOverlay = null
            if (serviceBound) renderControls()
        }
        regionOverlay = editor
        editor.show()
    }

    private fun openPreview() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_draft", true)
        }
        try { startActivity(intent) } catch (_: RuntimeException) { /* Result remains available in the floating controls. */ }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            scrollSignals?.scroll(event.scrollY, event.maxScrollY, event.toIndex, event.itemCount)
        }
    }

    override fun onInterrupt() {
        tileStart?.cancel()
        // Feedback interruption does not unbind the service or revoke permissions.
        materialLongEngine?.stop(CaptureCompletion.INTERRUPTED)
        overlayManager?.hide()
        edge?.hide()
    }

    private fun releaseResources() {
        if (captureJob?.isActive == true) com.enoogo.materiallong.platform.MaterialLongLogStore.captureEvent("accessibility service disconnected")
        serviceBound = false
        materialLongEngine?.stop(CaptureCompletion.PERMISSION_LOST)
        captureJob?.cancel()
        repository.updateServiceConnected(false)
        edge?.hide()
        scrollSignals = null
        overlayManager?.hide()
        regionOverlay?.hide()
        regionOverlay = null
        frameCapturer?.release()
        frameCapturer = null
        serviceScope.cancel()
        instance = null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        releaseResources()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        releaseResources()
        super.onDestroy()
    }

    companion object {
        private var instance: WeakReference<MaterialLongAccessibilityService>? = null
        private var previewVisible = false
        fun isConnected() = instance?.get()?.serviceBound == true
        internal fun observeScroll(signals: ScrollSignals?) {
            val service = instance?.get() ?: return
            service.scrollSignals = signals
            // Subscribe only during an explicit session. No node or event text is accessed.
            runCatching {
                val info = service.serviceInfo ?: return
                info.eventTypes = if (signals == null) 0 else AccessibilityEvent.TYPE_VIEW_SCROLLED
                service.serviceInfo = info
            }
        }
        fun showControls(): Boolean {
            val service = instance?.get() ?: return false
            if (service.repository.captureMode.value != CaptureMode.AUTO || service.repository.manualSession.value.phase != ManualPhase.IDLE) return false
            if (!service.repository.isProjectionGranted.value) return false
            service.getSharedPreferences("overlay", MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
            service.controlsRequested = true
            service.renderControls()
            return true
        }
        /** Opens the capture-region editor directly, without the intermediate bubble. */
        fun openRegionEditor(): Boolean {
            val service = instance?.get() ?: return false
            if (!service.serviceBound) return false
            service.overlayManager?.hide()
            service.edge?.hide()
            service.controlsRequested = service.repository.captureMode.value == CaptureMode.AUTO &&
                service.repository.isProjectionGranted.value
            service.openRegionEditor()
            return true
        }

        fun isOverlayVisible(): Boolean =
            instance?.get()?.repository?.isOverlayVisible?.value == true

        fun hideControls() {
            instance?.get()?.let { service ->
                service.getSharedPreferences("overlay", MODE_PRIVATE).edit().putBoolean("enabled", false).apply()
                service.controlsRequested = false
                service.renderControls()
            }
        }
        fun setPreviewVisible(visible: Boolean) {
            previewVisible = visible
            instance?.get()?.overlayManager?.setPreviewVisible(visible)
            instance?.get()?.let {
                if (visible && it.continuous && it.captureJob?.isActive == true) {
                    it.finishBeforeFirstFrame = true
                    it.materialLongEngine?.stop()
                }
                if (it.continuous) it.renderControls()
            }
        }
        fun tileReady(): Boolean {
            val service = instance?.get() ?: return false
            return service.serviceBound && service.captureJob?.isActive != true &&
                service.tileStart?.isActive != true && service.regionOverlay?.isVisible != true &&
                service.repository.captureMode.value == CaptureMode.AUTO &&
                service.repository.manualSession.value.phase == ManualPhase.IDLE &&
                service.repository.isProjectionGranted.value
        }

        fun startCaptureFromTile() {
            val service = instance?.get() ?: return
            if (!tileReady()) return
            service.tileStart = service.serviceScope.launch {
                // SystemUI owns the shade animation. Never inject a gesture to close it.
                if (!showControls()) return@launch
                // Wait for the shade and rounded-corner transition to leave the first frame.
                delay(1000)
                service.tileStart = null
                if (!tileReady() || service !== instance?.get() ||
                    service.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked ||
                    !service.getSystemService(android.os.PowerManager::class.java).isInteractive) return@launch
                if (isOverlayVisible() && !previewVisible) service.beginAutoCapture?.invoke()
            }
        }

        fun disableCurrentService(): Boolean {
            val service = instance?.get() ?: return false
            service.materialLongEngine?.stop()
            return try { service.disableSelf(); true } catch (_: RuntimeException) { false }
        }
    }
}
