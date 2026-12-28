package com.enoogo.materiallong.service.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import com.enoogo.materiallong.App
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.*
import com.enoogo.materiallong.engine.FrameCapturer
import com.enoogo.materiallong.engine.FrameSample
import com.enoogo.materiallong.engine.MaterialLongEngine
import com.enoogo.materiallong.engine.OverlapMatcher
import com.enoogo.materiallong.engine.ScrollSignals
import com.enoogo.materiallong.service.MaterialLongAccessibilityService
import com.enoogo.materiallong.ui.floating.ContinuousOverlay
import com.enoogo.materiallong.engine.TileStore
import com.enoogo.materiallong.engine.model.MaterialLongState
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.ui.common.localized
import com.enoogo.materiallong.ui.floating.ManualFloatingOverlayManager
import com.enoogo.materiallong.ui.main.MainActivity
import java.lang.ref.WeakReference

/** Owns one authorization and one virtual display. Manual sessions do not bind accessibility. */
class MaterialLongMediaProjectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val repository get() = App.instance.appComponent.materialLongRepository
    private var currentProjection: MediaProjection? = null
    private var capturer: MediaProjectionFrameCapturer? = null
    private var manualEngine: MaterialLongEngine? = null
    private var captureJob: Job? = null
    private var overlay: ManualFloatingOverlayManager? = null
    private var edge: ContinuousOverlay? = null
    private var signals: ScrollSignals? = null
    private val continuous get() = edge != null
    private var feedback: ManualSessionFeedback? = null
    private var manual = false
    private var overlayFailed = false
    private var sessionId = 0
    @Volatile private var stopReason: CaptureCompletion? = null
    @Volatile private var destroyed = false
    private var sessionFinished = false
    private val learning get() = getSharedPreferences("manual_capture", MODE_PRIVATE)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = WeakReference(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (manual) stopManual(CaptureCompletion.INTERRUPTED) else { releaseProjection(); stopSelf() }
                return START_NOT_STICKY
            }
            ACTION_CAPTURE -> { beginManualCapture(); return START_NOT_STICKY }
            ACTION_FINISH -> { stopManual(CaptureCompletion.USER_STOPPED); return START_NOT_STICKY }
            ACTION_CANCEL -> { cancelPrepared(); return START_NOT_STICKY }
            ACTION_REFRESH -> { overlayFailed = false; refreshControls(); return START_NOT_STICKY }
            ACTION_START, ACTION_PREPARE_MANUAL -> Unit
            else -> { if (currentProjection == null) stopSelf(); return START_NOT_STICKY }
        }
        if (captureJob?.isActive == true) return START_NOT_STICKY
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val resultData = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            else intent.getParcelableExtra(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            if (currentProjection == null) stopSelf()
            return START_NOT_STICKY
        }
        releaseProjection()
        manual = intent.action == ACTION_PREPARE_MANUAL
        overlayFailed = false
        stopReason = null
        sessionFinished = false
        sessionId++
        if (manual) {
            // Mode/session observation hides automatic controls without changing their enabled preference.
            // The old key also learned from notification captures, where no swipe guide was shown.
            feedback = ManualSessionFeedback(learning.getBoolean("floating_guide_learned", false))
            repository.updateManualSession(ManualCaptureState(phase = ManualPhase.PREPARING))
        }
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, resultData)
            currentProjection = projection
            // The callback must be registered BEFORE createVirtualDisplay on Android 14.
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (currentProjection !== projection) return
                    Log.i(TAG, "Projection stopped by system")
                    MediaProjectionHolder.clear()
                    if (manual) stopManual(CaptureCompletion.PERMISSION_LOST)
                    else { releaseProjection(); stopSelf() }
                }
                override fun onCapturedContentResize(width: Int, height: Int) { capturer?.resizeContent(width, height) }
                override fun onCapturedContentVisibilityChanged(isVisible: Boolean) { capturer?.setContentVisible(isVisible) }
            }, Handler(Looper.getMainLooper()))
            MediaProjectionHolder.set(projection)
            repository.updateProjectionGranted(true)
            if (manual) prepareManualSession() else updateNotification()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Screen capture authorization unavailable", error)
            if (manual) {
                sessionFinished = true
                repository.updateManualSession(ManualCaptureState(message = "projection_failed"))
            }
            releaseProjection()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun prepareManualSession() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (repository.scrollMode.value == ScrollMode.CONTINUOUS) {
            edge = ContinuousOverlay(this, wm, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                onStart = { beginManualCapture() },
                onFinish = { stopManual(CaptureCompletion.USER_STOPPED) },
                onCancel = { cancelPrepared() }, onContact = { signals?.contact() })
        } else overlay = ManualFloatingOverlayManager(this, wm, repository, scope,
            onStart = { beginManualCapture() }, onFinish = { stopManual(CaptureCompletion.USER_STOPPED) },
            onUnavailable = { Handler(Looper.getMainLooper()).post { overlayFailed = true; refreshControls() } })
        overlay?.setProductVisible(productVisible)
        val capture = MediaProjectionFrameCapturer(this,
            onPreCapture = { overlay?.hideBeforeCapture() ?: if (overlay == null) 0L else null },
            onPostCapture = { withContext(Dispatchers.Main.immediate) { overlay?.showAfterCapture() } })
        capturer = capture
        // Retry remains within this projection. Only the service finally releases its display.
        val retainedCapture = object : FrameCapturer by capture {
            override fun releaseSession() = Unit
            override suspend fun sampleFrame(): FrameSample = if (productVisible)
                FrameSample.Failed(CaptureCompletion.INTERRUPTED) else capture.sampleFrame()
            override suspend fun captureCleanFrame(candidate: PixelSlice): FrameSample {
                if (productVisible) return FrameSample.Failed(CaptureCompletion.INTERRUPTED)
                if (!MediaProjectionHolder.isReady()) return FrameSample.Failed(CaptureCompletion.PERMISSION_LOST)
                if (ManualCleanFramePolicy.canReuseCandidate(feedback?.state?.control ?: ManualControl.UNAVAILABLE,
                        overlay?.let { it.hasAttachedWindows || it.hasEverAttachedWindows } == true,
                        projectionReady = true, productVisible = productVisible)) {
                    // No own windows existed in the sampled frame. A quiet VD may never send a second buffer.
                    return FrameSample.Available(candidate)
                }
                val clean = capture.captureCleanFrame(candidate)
                return when {
                    productVisible -> FrameSample.Failed(CaptureCompletion.INTERRUPTED)
                    !MediaProjectionHolder.isReady() -> FrameSample.Failed(CaptureCompletion.PERMISSION_LOST)
                    else -> clean
                }
            }
        }
        val store = TileStore(App.instance.appComponent.draftStore.tilesDirectory, compressed = true, onCheckpoint = {
            repository.checkpointDraft(it)
            if (repository.lastPersistenceError.value != null) throw java.io.IOException("Draft checkpoint failed")
        })
        manualEngine = MaterialLongEngine(OverlapMatcher(screenDensity = resources.displayMetrics.density), null, store, retainedCapture)
        feedback?.ready(resolveControl())
        publish()
    }

    private fun resolveControl(): ManualControl = ManualControlPolicy.resolve(
        !overlayFailed && Settings.canDrawOverlays(this)
    )

    private fun refreshControls() {
        if (!manual || currentProjection == null) return
        val control = resolveControl()
        feedback?.control(control)
        publish()
        if (control == ManualControl.UNAVAILABLE && captureJob?.isActive == true) stopManual(CaptureCompletion.INTERRUPTED)
    }

    private fun publish() {
        if (!manual) return
        val state = feedback?.state ?: return
        repository.updateManualSession(state)
        renderEdge(state)
        overlay?.render(state)
        updateNotification()
    }

    private fun renderEdge(state: ManualCaptureState) {
        val control = edge ?: return
        when {
            productVisible || state.control != ManualControl.OVERLAY -> control.hide()
            state.phase == ManualPhase.READY || state.phase == ManualPhase.FIRST_FAILED -> {
                if (control.show()) control.ready()
                else { overlayFailed = true; refreshControls() }
            }
            state.phase == ManualPhase.TAKING_FIRST -> control.begin()
        }
    }

    private fun productVisibilityChanged(visible: Boolean) {
        overlay?.setProductVisible(visible)
        feedback?.state?.let { renderEdge(it) }
        if (visible && feedback?.state?.phase in setOf(ManualPhase.TAKING_FIRST, ManualPhase.RECORDING, ManualPhase.GAP)) {
            stopManual(CaptureCompletion.INTERRUPTED)
        }
    }

    private fun beginManualCapture() {
        val current = feedback ?: return
        if (!manual || currentProjection == null || captureJob?.isActive == true || productVisible) return
        if (current.state.phase != ManualPhase.READY && current.state.phase != ManualPhase.FIRST_FAILED) return
        refreshControls()
        if (current.state.control == ManualControl.UNAVAILABLE) return
        val engine = manualEngine ?: return
        stopReason = null
        current.begin()
        publish()
        val live = edge
        val motion = if (live == null) null else ScrollSignals()
        signals = motion
        if (motion != null) MaterialLongAccessibilityService.observeManualScroll(motion)
        val owner = sessionId
        captureJob = scope.launch(Dispatchers.IO) {
            if (live != null && !withContext(Dispatchers.Main) { live.awaitClear() }) {
                withContext(Dispatchers.Main) { finishSession(false, CaptureCompletion.FRAME_UNAVAILABLE) }
                return@launch
            }
            if (stopReason != null && stopReason != CaptureCompletion.USER_STOPPED) {
                withContext(Dispatchers.Main) { finishSession(false, stopReason ?: CaptureCompletion.INTERRUPTED) }
                return@launch
            }
            if (!repository.startWeaving()) {
                withContext(Dispatchers.Main) { finishSession(false, CaptureCompletion.INTERRUPTED, cancelled = true) }
                return@launch
            }
            val tiles = if (motion != null) engine.startContinuousWeaving(motion) { progress ->
                repository.updateProgress(progress.frameCount, progress.stitchedHeightPx, progress.viewportHeightPx)
                if (progress.frameCount == 1) scope.launch {
                    if (owner == sessionId && feedback === current) {
                        current.accepted(1)
                        live?.confirm()
                        stopReason?.let(engine::stop)
                        publish()
                    }
                }
            } else engine.startManualWeaving(onProgress = { progress ->
                repository.updateProgress(progress.frameCount, progress.stitchedHeightPx, progress.viewportHeightPx)
                scope.launch {
                    if (owner != sessionId || feedback !== current) return@launch
                    current.accepted(progress.frameCount)
                    if (current.learnedThisSession && current.state.control == ManualControl.OVERLAY)
                        learning.edit().putBoolean("floating_guide_learned", true).apply()
                    if (current.finishRequested && progress.frameCount > 0) engine.stop(stopReason ?: CaptureCompletion.USER_STOPPED)
                    publish()
                }
            }, onUnmatched = { unmatched ->
                scope.launch {
                    if (owner != sessionId || feedback !== current) return@launch
                    current.temporaryUnmatched(unmatched)
                    publish()
                }
            }, onReverse = {
                scope.launch {
                    if (owner != sessionId || feedback !== current) return@launch
                    current.reversed()
                    publish()
                }
            })
            if (motion != null) withContext(NonCancellable + Dispatchers.Main) { stopObservingScroll() }
            if (tiles.isEmpty() && stopReason == null && MediaProjectionHolder.isReady() && !destroyed &&
                engine.completionReason != CaptureCompletion.PERMISSION_LOST && engine.completionReason != CaptureCompletion.STORAGE_FULL) {
                repository.failWeaving("first_frame_failed", tiles, engine.completionReason)
                withContext(Dispatchers.Main) { if (owner == sessionId) { current.failedFirst(); publish() } }
            } else {
                if (engine.state.value == MaterialLongState.COMPLETED) repository.finishWeaving(tiles, engine.completionReason)
                else repository.failWeaving(engine.failureMessage ?: "capture_interrupted", tiles, engine.completionReason)
                withContext(NonCancellable + Dispatchers.Main) { if (owner == sessionId) finishSession(tiles.isNotEmpty(), engine.completionReason) }
            }
        }
    }

    private fun stopManual(reason: CaptureCompletion) {
        if (!manual) return
        if (stopReason == null || reason != CaptureCompletion.USER_STOPPED) stopReason = reason
        val current = feedback ?: return
        if (captureJob?.isActive == true) {
            val readyToStop = current.finish()
            publish()
            // Waiting for the SAME first-frame callback prevents engine initialization from erasing Stop.
            if (readyToStop || reason != CaptureCompletion.USER_STOPPED) manualEngine?.stop(reason)
        } else finishSession(repository.draft.value != null, reason)
    }

    private fun cancelPrepared() {
        if (!manual) return
        if (captureJob?.isActive == true) { stopManual(CaptureCompletion.USER_STOPPED); return }
        finishSession(false, CaptureCompletion.USER_STOPPED, cancelled = true)
    }

    private fun finishSession(hasContent: Boolean, reason: CaptureCompletion, cancelled: Boolean = false) {
        sessionFinished = true
        val wasOverlay = feedback?.state?.control == ManualControl.OVERLAY
        val message = when {
            cancelled -> null
            !hasContent -> "no_frame_captured"
            reason == CaptureCompletion.PERMISSION_LOST || reason == CaptureCompletion.INTERRUPTED -> "capture_interrupted"
            else -> null
        }
        overlay?.hide()
        releaseProjection()
        repository.updateManualSession(ManualCaptureState(message = message))
        if (hasContent && wasOverlay && (stopReason == CaptureCompletion.USER_STOPPED || reason == CaptureCompletion.COMPLETED) && !destroyed) {
            try { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_draft", true)) }
            catch (_: RuntimeException) { /* The retained draft remains available from the app. */ }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopObservingScroll() {
        if (signals == null) return
        signals = null
        MaterialLongAccessibilityService.observeManualScroll(null)
    }

    private fun releaseProjection() {
        stopObservingScroll()
        edge?.hide()
        edge = null
        val projection = currentProjection
        currentProjection = null
        overlay?.hide(); overlay = null
        capturer?.release(); capturer = null
        manualEngine = null
        MediaProjectionHolder.clear()
        runCatching { projection?.stop() }
        // Automatic API30+ takeScreenshot has no dependency on this projection authorization.
        repository.updateProjectionGranted(Build.VERSION.SDK_INT >= 30)
        feedback = null
    }

    override fun onDestroy() {
        destroyed = true
        edge?.hide()
        overlay?.hide()
        if (manual && !sessionFinished && captureJob?.isActive == true) {
            stopReason = CaptureCompletion.INTERRUPTED
            feedback?.finish()
            manualEngine?.stop(CaptureCompletion.INTERRUPTED)
            // The IO owner must close and checkpoint valid image rows before resources are released.
            captureJob?.invokeOnCompletion { Handler(Looper.getMainLooper()).post {
                releaseProjection(); repository.updateManualSession(ManualCaptureState(message = "capture_interrupted")); scope.cancel()
            } }
        } else {
            releaseProjection()
            if (manual && !sessionFinished) repository.updateManualSession(ManualCaptureState(message = "capture_interrupted"))
            scope.cancel()
        }
        if (active?.get() === this) active = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, localized("MaterialLong屏幕捕获", "MaterialLong screen capture"), NotificationManager.IMPORTANCE_LOW
        ).apply { description = localized("本次长截图状态", "Current long screenshot status"); setShowBadge(false) })
    }

    private fun buildNotification(): Notification {
        val state = feedback?.state ?: ManualCaptureState(phase = ManualPhase.PREPARING)
        val title = if (!manual) localized("MaterialLong屏幕捕获已开启", "MaterialLong screen capture is ready") else when (state.phase) {
            ManualPhase.RECORDING, ManualPhase.GAP -> localized("MaterialLong · 正在截图", "MaterialLong · Capturing")
            ManualPhase.TAKING_FIRST -> localized("正在截取首屏", "Capturing first screen")
            ManualPhase.FIRST_FAILED -> localized("未截到画面", "No image captured")
            ManualPhase.FINISHING -> localized("正在收尾", "Finishing")
            ManualPhase.READY -> if (state.control == ManualControl.OVERLAY) localized("MaterialLong · 准备好了", "MaterialLong · Ready")
                else localized("等待悬浮球权限", "Waiting for floating control permission")
            else -> localized("MaterialLong · 正在准备", "MaterialLong · Preparing")
        }
        val copy = if (!manual) localized("点按返回MaterialLong", "Tap to return to MaterialLong")
        else if (continuous) when (state.phase) {
            ManualPhase.READY, ManualPhase.FIRST_FAILED -> localized("在目标页面双击屏幕右侧中部开始。", "Double-tap the middle of the right edge on the page to start.")
            ManualPhase.RECORDING -> localized("向上滑动，双击屏幕右侧中部结束。", "Swipe up. Double-tap the middle of the right edge to stop.")
            else -> localized("正在处理本次截图。", "Processing your capture.")
        } else when (state.phase) {
            ManualPhase.READY -> if (state.control == ManualControl.OVERLAY)
                localized("打开要截的页面，点悬浮球上的「开始截图」。", "Open the page and tap Capture on the floating control.")
                else localized("返回MaterialLong，允许悬浮球后继续。", "Return to MaterialLong and allow the floating control to continue.")
            ManualPhase.FIRST_FAILED -> localized("点悬浮球上的「重新截图」。", "Tap Try again on the floating control.")
            ManualPhase.GAP -> localized("未能接上，已保留前段。", "Unable to join. Previous content is kept.")
            ManualPhase.RECORDING -> if (state.message == "temporarily_unmatched")
                localized("暂未接上，向下滑回一点，停稳后继续。", "Not joined yet. Swipe down a little, then pause.")
                else localized("截完点悬浮球上的「结束」。", "Tap Finish on the floating control when done.")
            else -> localized("保留已截内容，请稍候。", "Keeping captured content. Please wait.")
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title).setContentText(copy).setStyle(NotificationCompat.BigTextStyle().bigText(copy))
            .setSmallIcon(R.drawable.ic_tile)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setPriority(NotificationCompat.PRIORITY_LOW).setOnlyAlertOnce(true).setOngoing(true)
        return builder.build()
    }

    private fun updateNotification() {
        if (destroyed || currentProjection == null) return
        try { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification()) }
        catch (_: SecurityException) { /* Notification permission may change during the session. */ }
    }

    companion object {
        private const val TAG = "MaterialLongProjection"
        const val CHANNEL_ID = "materiallong_projection_channel"
        private const val NOTIFICATION_ID = 2001
        private var active: WeakReference<MaterialLongMediaProjectionService>? = null
        @Volatile private var productVisible = true
        const val ACTION_START = "com.enoogo.materiallong.action.START_PROJECTION"
        const val ACTION_STOP = "com.enoogo.materiallong.action.STOP_PROJECTION"
        const val ACTION_PREPARE_MANUAL = "com.enoogo.materiallong.action.PREPARE_MANUAL"
        const val ACTION_CAPTURE = "com.enoogo.materiallong.action.CAPTURE_MANUAL"
        const val ACTION_FINISH = "com.enoogo.materiallong.action.FINISH_MANUAL"
        const val ACTION_CANCEL = "com.enoogo.materiallong.action.CANCEL_MANUAL"
        private const val ACTION_REFRESH = "com.enoogo.materiallong.action.REFRESH_MANUAL_CONTROLS"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        fun start(context: Context, resultCode: Int, data: Intent) = startProjection(context, resultCode, data, manual = false)
        fun startManual(context: Context, resultCode: Int, data: Intent) = startProjection(context, resultCode, data, manual = true)
        private fun startProjection(context: Context, resultCode: Int, data: Intent, manual: Boolean) {
            ContextCompat.startForegroundService(context, Intent(context, MaterialLongMediaProjectionService::class.java).apply {
                action = if (manual) ACTION_PREPARE_MANUAL else ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode); putExtra(EXTRA_RESULT_DATA, data)
            })
        }
        fun refreshManualControls(context: Context) = command(context, ACTION_REFRESH)
        /** Cancels only an unstarted session, synchronously before a mode change. */
        @androidx.annotation.MainThread
        fun cancelPreparationForModeChange(): Boolean {
            val service = active?.get() ?: return false
            if (!service.manual || service.captureJob?.isActive == true ||
                service.feedback?.state?.phase !in listOf(ManualPhase.READY, ManualPhase.FIRST_FAILED)) return false
            service.cancelPrepared()
            return true
        }
        fun finishManual(context: Context) = command(context, ACTION_FINISH)
        fun cancelManual(context: Context) = command(context, ACTION_CANCEL)
        fun stop(context: Context) = command(context, ACTION_STOP)
        private fun command(context: Context, action: String) {
            if (active?.get() == null) return
            try { context.startService(Intent(context, MaterialLongMediaProjectionService::class.java).setAction(action)) }
            catch (error: RuntimeException) { Log.w(TAG, "Capture command unavailable", error) }
        }
        fun setProductVisible(visible: Boolean) {
            productVisible = visible
            Handler(Looper.getMainLooper()).post { active?.get()?.productVisibilityChanged(visible) }
        }
    }
}
