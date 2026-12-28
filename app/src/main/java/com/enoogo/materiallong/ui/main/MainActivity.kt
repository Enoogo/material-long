package com.enoogo.materiallong.ui.main

import com.enoogo.materiallong.R
import android.content.*
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.enoogo.materiallong.App
import com.enoogo.materiallong.domain.model.*
import com.enoogo.materiallong.engine.export.MediaExportManager
import com.enoogo.materiallong.platform.CaptureRegionStore
import com.enoogo.materiallong.platform.DeviceVendorDetector
import com.enoogo.materiallong.platform.RestrictedSettingsHelper
import com.enoogo.materiallong.platform.RestrictionStatus
import com.enoogo.materiallong.platform.AccessibilityHelpState
import com.enoogo.materiallong.platform.AccessibilitySettingsNavigator
import com.enoogo.materiallong.service.MaterialLongAccessibilityService
import com.enoogo.materiallong.service.capture.MaterialLongMediaProjectionService
import com.enoogo.materiallong.service.capture.MediaProjectionHolder
import com.enoogo.materiallong.ui.common.localized
import com.enoogo.materiallong.ui.common.uiText
import com.enoogo.materiallong.ui.common.theme.MaterialLongTheme
import com.enoogo.materiallong.ui.main.components.AutomaticCapturePreparationSheet
import com.enoogo.materiallong.ui.main.components.ReplaceDraftDialog
import com.enoogo.materiallong.ui.main.components.ManualCaptureControlSheet
import com.enoogo.materiallong.ui.preview.ScrollPreviewScreen

/** Routes capability setup; capture and export remain owned by their application services. */
@OptIn(ExperimentalMaterial3Api::class)
class MainActivity : ComponentActivity() {
    private val repository get() = App.instance.appComponent.materialLongRepository
    private val stitch by viewModels<StitchViewModel>()
    private var viewingDraft by mutableStateOf(false)
    private var showSetupGuide by mutableStateOf(false)
    private var showManualControls by mutableStateOf(false)
    private var confirmNewCapture by mutableStateOf(false)
    private var isRestrictedBlocked by mutableStateOf(false)
    private var restrictionStatus by mutableStateOf(RestrictionStatus.NOT_APPLICABLE)
    private var accessibilityEnabled by mutableStateOf(false)
    private var hasAttemptedEnable by mutableStateOf(false)
    private var hasEncounteredRestriction by mutableStateOf(false)
    private var pendingManualLaunch by mutableStateOf(false)
    private var resumed by mutableStateOf(false)
    private var captureRegion by mutableStateOf(Rect())
    private var waitingForAutomaticSettings = false
    private var waitingForManualOverlaySettings = false
    private var pendingProjectionMode = CaptureMode.AUTO

    private fun addImages(images: List<Uri>) {
        if (images.isNotEmpty()) stitch.select(stitch.state.value.images + images)
    }

    private val photos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), ::addImages)
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::addImages)

    private fun pickImages(fromPhotos: Boolean) {
        try {
            if (fromPhotos) photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            else files.launch(arrayOf("image/*"))
        } catch (_: RuntimeException) {
            stitch.pickerFailed()
        }
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            if (pendingProjectionMode == CaptureMode.MANUAL) {
                pendingManualLaunch = true
                MaterialLongMediaProjectionService.startManual(this, result.resultCode, result.data!!)
            } else {
                continueAutomaticAfterProjection = true
                MaterialLongMediaProjectionService.start(this, result.resultCode, result.data!!)
                if (!repository.isServiceConnected.value) openAccessibilitySettings(continueCapture = true)
            }
        } else {
            pendingManualLaunch = false
            continueAutomaticAfterProjection = false
            toast(localized("未授予屏幕捕获权限", "Screen capture permission was declined"))
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getPreferences(MODE_PRIVATE)
        hasAttemptedEnable = prefs.getBoolean("attempted", false)
        hasEncounteredRestriction = prefs.getBoolean("restricted", false)
        pendingProjectionMode = runCatching { CaptureMode.valueOf(savedInstanceState?.getString("projection_mode") ?: "AUTO") }.getOrDefault(CaptureMode.AUTO)
        pendingManualLaunch = savedInstanceState?.getBoolean("manual_launch") ?: false
        waitingForAutomaticSettings = savedInstanceState?.getBoolean("automatic_settings") ?: false
        waitingForManualOverlaySettings = savedInstanceState?.getBoolean("manual_overlay_settings") ?: false
        showManualControls = savedInstanceState?.getBoolean("manual_controls") ?: false
        confirmNewCapture = savedInstanceState?.getBoolean("confirm_new") ?: false
        viewingDraft = savedInstanceState?.getBoolean("view_draft") ?: intent.getBooleanExtra("open_draft", false)
        setContent {
            MaterialLongTheme {
                val colors = MaterialTheme.colorScheme
                SideEffect {
                    @Suppress("DEPRECATION")
                    window.statusBarColor = colors.background.toArgb()
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = colors.background.toArgb()
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        val light = colors.background.luminance() > 0.5f
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                }
                Box(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
                    val state by repository.weavingState.collectAsState()
                    val connected by repository.isServiceConnected.collectAsState()
                    LaunchedEffect(connected, resumed) {
                        if (resumed) accessibilityEnabled = AccessibilitySettingsNavigator.isServiceEnabled(this@MainActivity)
                    }
                    val projection by repository.isProjectionGranted.collectAsState()
                    val overlay by repository.isOverlayVisible.collectAsState()
                    val draft by repository.draft.collectAsState()
                    val mode by repository.captureMode.collectAsState()
                    val scrollMode by repository.scrollMode.collectAsState()
                    val manual by repository.manualSession.collectAsState()
                    val persistenceError by repository.lastPersistenceError.collectAsState()
                    val exporter = App.instance.exportCoordinator
                    val exportState by exporter.state.collectAsState()
                    val activeDraft = draft
                    val capturing = state is WeavingState.Weaving
                    val stitching by stitch.state.collectAsState()
                    val busy = capturing || exportState.busy || stitching.busy
                    LaunchedEffect(stitching.completedId, activeDraft?.id) {
                        if (stitching.completedId != null && stitching.completedId == activeDraft?.id) {
                            viewingDraft = true
                            stitching.notice?.let { toast(it) }
                            stitch.consumeResult()
                        }
                    }

                    BackHandler(enabled = viewingDraft) { viewingDraft = false }
                    LaunchedEffect(activeDraft?.id) { if (activeDraft == null) viewingDraft = false }
                    LaunchedEffect(manual.phase, manual.control, resumed, pendingManualLaunch) {
                        when (manual.phase) {
                            ManualPhase.READY, ManualPhase.FIRST_FAILED -> if (pendingManualLaunch && resumed) {
                                if (manual.control == ManualControl.UNAVAILABLE) showManualControls = true
                                else {
                                    pendingManualLaunch = false
                                    showManualControls = false
                                    leaveForTarget()
                                }
                            }
                            ManualPhase.TAKING_FIRST, ManualPhase.RECORDING, ManualPhase.GAP, ManualPhase.FINISHING -> pendingManualLaunch = false
                            else -> Unit
                        }
                    }
                    // API29 starts its projection service asynchronously after the consent result.
                    LaunchedEffect(projection, connected, mode, resumed, continueAutomaticAfterProjection) {
                        if (mode == CaptureMode.AUTO && projection && connected && pendingProjectionMode == CaptureMode.AUTO && resumed && !showSetupGuide && !viewingDraft && activeDraft == null) {
                            if (continueAutomaticAfterProjection) {
                                continueAutomaticAfterProjection = false
                                showAutomaticControlsAndLeave()
                            }
                        }
                    }
                    LaunchedEffect(exportState.shareUris) {
                        if (exportState.shareUris.isNotEmpty()) {
                            val uris = exporter.consumeShare()
                            try {
                                startActivity(Intent.createChooser(MediaExportManager(contentResolver).createShareIntent(uris), localized("分享长图", "Share image")))
                            } catch (_: RuntimeException) { exporter.shareFailed() }
                        }
                    }
                    LaunchedEffect(exportState.startNewAfterSave) {
                        if (exportState.startNewAfterSave) {
                            exporter.consumeNewCapture()
                            if (mode == CaptureMode.STITCH) {
                                viewingDraft = false
                                stitch.start()
                            } else clearDraftAndContinue()
                        }
                    }

                    if (viewingDraft && activeDraft != null && !capturing) {
                        ScrollPreviewScreen(
                            draft = activeDraft,
                            onDraftChange = { changed ->
                                if (!exportState.busy && repository.adoptDraft(changed)) {
                                    exporter.clearMessage()
                                    App.instance.persistCurrentDraft()
                                }
                            },
                            onSaveClick = { split -> repository.draft.value?.let { exporter.export(it, split, share = false) } },
                            onShareClick = { split -> repository.draft.value?.let { exporter.export(it, split, share = true) } },
                            onBackClick = { viewingDraft = false },
                            onDiscardClick = { exporter.discard(activeDraft.id) },
                            isExporting = exportState.busy,
                            exportProgress = exportState.progress,
                            onOpenGalleryClick = exportState.savedUris.firstOrNull()?.let { uri -> {
                                try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                                catch (_: RuntimeException) { toast(localized("图片已保存，可在系统相册中查看。", "Image saved. Open your gallery to view it.")) }
                            } },
                            exportMessage = if (persistenceError != null) uiText("草稿暂时无法写入存储，请先保存或分享。", "Draft storage is unavailable. Save or share first.") else exportState.message,
                            onViewportChange = { offset, scale ->
                                repository.adoptViewport(activeDraft.id, offset, scale)
                                App.instance.persistCurrentDraft()
                            }
                        )
                    } else {
                        val uiState = MainUiState.create(state, projection, hasAttemptedEnable, hasEncounteredRestriction, isRestrictedBlocked, DeviceVendorDetector.getPreFlightHintRes()).copy(
                            isServiceConnected = connected,
                            isCapturing = capturing,
                            errorMessage = if (persistenceError != null) uiText("草稿存储失败，请检查可用空间。", "Unable to store the draft. Check free space.")
                                else when (manual.message) {
                                    "projection_failed" -> uiText("屏幕捕获未能开启，请重试。", "Screen capture could not start. Try again.")
                                    "first_frame_failed", "no_frame_captured" -> uiText("未截到画面，可以重新开始。", "No image captured. Start again.")
                                    "capture_interrupted" -> uiText("截图已中断，已有内容已保留。", "Capture interrupted. Captured content is kept.")
                                    else -> if (state is WeavingState.Error) uiText("截图已中断，已有内容已保留。", "Capture interrupted. Captured content is kept.") else null
                                }
                        )
                        MainScreen(
                            uiState = uiState, hasDraft = activeDraft != null && !capturing,
                            isDraftSaved = activeDraft?.isSaved == true, isOverlayVisible = overlay,
                            draft = activeDraft, captureMode = mode, manualSession = manual,
                            scrollMode = scrollMode,
                            onSelectScrollMode = { selection ->
                                if (!busy && selection != scrollMode && repository.setScrollMode(selection)) {
                                    getPreferences(MODE_PRIVATE).edit().putString("scroll_mode", selection.name).apply()
                                }
                            },
                            isBusy = busy,
                            stitch = stitching,
                            onPickImages = ::pickImages,
                            onImagesChange = stitch::select,
                            onCancelStitch = stitch::cancel,
                            accessibilityHelpState = AccessibilityHelpState.resolve(
                                connected, accessibilityEnabled, restrictionStatus, Build.VERSION.SDK_INT),
                            onPrimaryAction = {
                                if (!busy) requestNewCapture()
                            },
                            onResumeDraft = { if (!capturing) viewingDraft = true },
                            onNewCapture = { requestNewCapture() },
                            onSelectCaptureMode = { if (!busy) selectMode(it) },
                            onOpenAccessibilitySettings = { openAccessibilitySettings() },
                            onCancelPreparation = { cancelManualPreparation() },
                            onHideOverlay = { MaterialLongAccessibilityService.hideControls() },
                            onStopService = {
                                if (!busy) {
                                    pendingManualLaunch = false
                                    MaterialLongMediaProjectionService.stop(this@MainActivity)
                                    MaterialLongAccessibilityService.hideControls()
                                    if (connected) MaterialLongAccessibilityService.disableCurrentService()
                                }
                            },
                            onOpenAppDetailsSettings = { openAppDetailsSettings() },
                            onOpenBatteryOptimization = { openBatterySettings() },
                            onCopyAdbCommand = { copyAdbCommand() },
                            captureRegionLeft = captureRegion.left,
                            captureRegionTop = captureRegion.top,
                            captureRegionRight = captureRegion.right,
                            captureRegionBottom = captureRegion.bottom,
                            onCaptureRegionEdited = { left, top, right, bottom ->
                                val clamped = CaptureRegionStore.clamp(
                                    Rect(left, top, right, bottom),
                                    CaptureRegionStore.fullFrame(this@MainActivity)
                                )
                                if (captureRegion != clamped) {
                                    captureRegion = clamped
                                    CaptureRegionStore.save(this@MainActivity, clamped)
                                }
                            },
                            onAddTile = { if (android.os.Build.VERSION.SDK_INT >= 33) requestTile() },
                            onEditCaptureRegion = {
                                // Open the editor directly; the bubble returns after Done/Cancel.
                                if (!busy && MaterialLongAccessibilityService.openRegionEditor()) leaveForTarget()
                                else showSetupGuide = true
                            }
                        )
                    }

                    if (showSetupGuide) {
                        AutomaticCapturePreparationSheet(
                            needsProjection = Build.VERSION.SDK_INT == 29 && !projection,
                            accessibilityHelpState = AccessibilityHelpState.resolve(
                                connected, accessibilityEnabled, restrictionStatus, Build.VERSION.SDK_INT),
                            onDismissRequest = { showSetupGuide = false },
                            onConfirm = {
                                showSetupGuide = false
                                if (Build.VERSION.SDK_INT == 29 && !repository.isProjectionGranted.value) requestProjection(CaptureMode.AUTO)
                                else if (isRestrictedBlocked && !repository.isServiceConnected.value && !accessibilityEnabled) openAppDetailsSettings()
                                else openAccessibilitySettings(continueCapture = true)
                            }
                        )
                    }
                    if (showManualControls && mode == CaptureMode.MANUAL && manual.phase in listOf(ManualPhase.IDLE, ManualPhase.READY, ManualPhase.FIRST_FAILED)) {
                        ManualCaptureControlSheet(
                            continuous = scrollMode == ScrollMode.CONTINUOUS,
                            onDismissRequest = { cancelManualPreparation() },
                            onEnableOverlay = { openOverlaySettings() }
                        )
                    }
                    if (confirmNewCapture && activeDraft != null) {
                        ReplaceDraftDialog(
                            onDismiss = { confirmNewCapture = false },
                            onSave = {
                                confirmNewCapture = false
                                viewingDraft = true
                                repository.draft.value?.let { exporter.export(it, split = false, share = false, startNewAfterSave = true) }
                            },
                            stitching = mode == CaptureMode.STITCH,
                            onDiscard = {
                                confirmNewCapture = false
                                if (mode == CaptureMode.STITCH) stitch.start() else clearDraftAndContinue()
                            }
                        )
                    }
                }
            }
        }
    }

    private var continueAutomaticAfterProjection by mutableStateOf(false)

    @androidx.annotation.RequiresApi(33)
    private fun requestTile() {
        val manager = getSystemService(android.app.StatusBarManager::class.java)
        val component = android.content.ComponentName(this,
            com.enoogo.materiallong.service.MaterialLongTileService::class.java)
        val fallback = localized("请在快捷设置的编辑界面中添加 Material Long。",
            "Add Material Long from the Quick Settings editor.")
        try {
            manager.requestAddTileService(component, getString(R.string.qs_tile_label),
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_tile),
                mainExecutor) { result ->
                when (result) {
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                        toast(localized("已添加 Material Long 磁贴", "Material Long is already in Quick Settings"))
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                    android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
                    else -> toast(fallback)
                }
            }
        } catch (_: RuntimeException) {
            toast(fallback)
        }
    }

    private fun selectMode(mode: CaptureMode): Boolean {
        if (stitch.state.value.busy) return false
        if (mode == repository.captureMode.value) return true
        if (mode != repository.captureMode.value) {
            if (repository.weavingState.value is WeavingState.Weaving || App.instance.exportCoordinator.state.value.busy) return false
            if (repository.manualSession.value.phase != ManualPhase.IDLE && !MaterialLongMediaProjectionService.cancelPreparationForModeChange()) return false
            pendingManualLaunch = false
            showManualControls = false
            showSetupGuide = false
            waitingForManualOverlaySettings = false
            waitingForAutomaticSettings = false
            continueAutomaticAfterProjection = false
        }
        if (!repository.setCaptureMode(mode)) return false
        getPreferences(MODE_PRIVATE).edit().putString("capture_mode", mode.name).apply()
        return true
    }

    private fun requestNewCapture() {
        if (App.instance.exportCoordinator.state.value.busy || repository.weavingState.value is WeavingState.Weaving) return
        if (repository.manualSession.value.phase != ManualPhase.IDLE) {
            if (repository.captureMode.value == CaptureMode.MANUAL && repository.manualSession.value.phase in listOf(ManualPhase.READY, ManualPhase.FIRST_FAILED)) prepareCapture()
            return
        }
        if (repository.draft.value?.isSaved == false) confirmNewCapture = true
        else if (repository.captureMode.value == CaptureMode.STITCH) stitch.start()
        else if (repository.draft.value != null) clearDraftAndContinue()
        else prepareCapture()
    }

    private fun prepareCapture() {
        viewingDraft = false
        if (repository.captureMode.value == CaptureMode.STITCH) return
        if (repository.captureMode.value == CaptureMode.MANUAL) {
            when (repository.manualSession.value.phase) {
                ManualPhase.READY, ManualPhase.FIRST_FAILED -> {
                    if (repository.manualSession.value.control == ManualControl.UNAVAILABLE) {
                        pendingManualLaunch = true; showManualControls = true
                    } else leaveForTarget()
                }
                ManualPhase.IDLE -> {
                    if (Settings.canDrawOverlays(this)) requestProjection(CaptureMode.MANUAL)
                    else showManualControls = true
                }
                else -> Unit
            }
        } else if (!repository.isServiceConnected.value || !repository.isProjectionGranted.value) showSetupGuide = true
        else showAutomaticControlsAndLeave()
    }

    private fun showAutomaticControlsAndLeave() {
        if (MaterialLongAccessibilityService.showControls()) leaveForTarget() else showSetupGuide = true
    }
    private fun leaveForTarget() = startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))

    private fun cancelManualPreparation() {
        showManualControls = false
        pendingManualLaunch = false
        waitingForManualOverlaySettings = false
        MaterialLongMediaProjectionService.cancelManual(this)
    }

    private fun clearDraftAndContinue() {
        if (App.instance.exportCoordinator.state.value.busy || repository.weavingState.value is WeavingState.Weaving) return
        App.instance.queueDraftTask {
            if (repository.discardDraft()) withContext(Dispatchers.Main) {
                App.instance.exportCoordinator.clearMessage()
                viewingDraft = false
                if (!isDestroyed && !isFinishing) prepareCapture()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("open_draft", false)) { pendingManualLaunch = false; viewingDraft = true }
        else if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) && repository.draft.value?.isSaved == true) {
            viewingDraft = false
        }
    }
    override fun onStart() {
        super.onStart()
        MaterialLongMediaProjectionService.setProductVisible(true)
        MaterialLongAccessibilityService.setPreviewVisible(true)
    }
    override fun onStop() {
        MaterialLongMediaProjectionService.setProductVisible(false)
        MaterialLongAccessibilityService.setPreviewVisible(false)
        super.onStop()
    }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onResume() {
        super.onResume()
        resumed = true
        captureRegion = CaptureRegionStore.load(this)
        repository.updateServiceConnected(MaterialLongAccessibilityService.isConnected())
        if (Build.VERSION.SDK_INT == 29 && repository.captureMode.value == CaptureMode.AUTO) repository.updateProjectionGranted(MediaProjectionHolder.get() != null)
        restrictionStatus = RestrictedSettingsHelper.readStatus(this)
        isRestrictedBlocked = restrictionStatus == RestrictionStatus.BLOCKED
        accessibilityEnabled = AccessibilitySettingsNavigator.isServiceEnabled(this)
        if (isRestrictedBlocked && hasAttemptedEnable) hasEncounteredRestriction = true
        getPreferences(MODE_PRIVATE).edit().putBoolean("attempted", hasAttemptedEnable).putBoolean("restricted", hasEncounteredRestriction).apply()
        if (repository.manualSession.value.phase != ManualPhase.IDLE) MaterialLongMediaProjectionService.refreshManualControls(this)
        if (waitingForManualOverlaySettings) {
            waitingForManualOverlaySettings = false
            if (repository.captureMode.value == CaptureMode.MANUAL && Settings.canDrawOverlays(this)) {
                showManualControls = false
                when (repository.manualSession.value.phase) {
                    ManualPhase.IDLE -> requestProjection(CaptureMode.MANUAL)
                    ManualPhase.READY, ManualPhase.FIRST_FAILED -> {
                        pendingManualLaunch = true
                        MaterialLongMediaProjectionService.refreshManualControls(this)
                    }
                    else -> Unit
                }
            }
        }
        if (waitingForAutomaticSettings) {
            waitingForAutomaticSettings = false
            if (repository.captureMode.value == CaptureMode.AUTO && repository.isServiceConnected.value) {
                if (repository.isProjectionGranted.value) showAutomaticControlsAndLeave()
                else requestProjection(CaptureMode.AUTO)
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("view_draft", viewingDraft)
        outState.putBoolean("confirm_new", confirmNewCapture)
        outState.putBoolean("manual_launch", pendingManualLaunch)
        outState.putBoolean("automatic_settings", waitingForAutomaticSettings)
        outState.putBoolean("manual_overlay_settings", waitingForManualOverlaySettings)
        outState.putBoolean("manual_controls", showManualControls)
        outState.putString("projection_mode", pendingProjectionMode.name)
        super.onSaveInstanceState(outState)
    }
    private fun requestProjection(mode: CaptureMode) {
        pendingProjectionMode = mode
        continueAutomaticAfterProjection = mode == CaptureMode.AUTO
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }
    private fun openAccessibilitySettings(continueCapture: Boolean = false) {
        if (!selectMode(CaptureMode.AUTO)) return
        hasAttemptedEnable = true
        getPreferences(MODE_PRIVATE).edit().putBoolean("attempted", true).apply()
        waitingForAutomaticSettings = continueCapture
        when (AccessibilitySettingsNavigator.open(this)) {
            AccessibilitySettingsNavigator.Destination.UNAVAILABLE -> {
                waitingForAutomaticSettings = false
                toast(localized("无法打开系统设置，请在设置中搜索「无障碍」。", "Could not open Settings. Search for Accessibility in system settings."))
            }
            AccessibilitySettingsNavigator.Destination.SETTINGS ->
                toast(localized("在系统设置中搜索「无障碍」，找到Material Long。", "Search Settings for Accessibility and find Material Long."))
            else -> Unit
        }
    }
    private fun openOverlaySettings() {
        waitingForManualOverlaySettings = true
        try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: RuntimeException) { openAppDetailsSettings() }
    }
    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }.recoverCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }.onFailure {
            toast(localized("无法打开应用信息，请在系统设置中找到Material Long。", "Could not open app information. Find Material Long in system settings."))
        }
    }
    private fun openBatterySettings() {
        try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        catch (_: RuntimeException) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
    private fun copyAdbCommand() {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Material Long", "adb shell appops set $packageName ACCESS_RESTRICTED_SETTINGS allow"))
        toast(localized("命令已复制", "Command copied"))
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
