package com.enoogo.materiallong.ui.main

import android.os.Build
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalButton
import com.enoogo.materiallong.platform.AccessibilityHelpState
import com.enoogo.materiallong.platform.RestrictionStatus

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.model.Draft
import com.enoogo.materiallong.domain.model.ManualCaptureState
import com.enoogo.materiallong.domain.model.ManualPhase
import com.enoogo.materiallong.ui.common.theme.MaterialLongTheme
import com.enoogo.materiallong.ui.common.uiText
import com.enoogo.materiallong.ui.common.MaterialLongPrimaryButton
import com.enoogo.materiallong.ui.main.components.AboutBottomSheet
import com.enoogo.materiallong.ui.main.components.CaptureModeSelector
import com.enoogo.materiallong.ui.main.components.MainTopBar
import com.enoogo.materiallong.ui.main.components.HomeEmptyHero
import com.enoogo.materiallong.ui.preview.PreviewChunk
import com.enoogo.materiallong.ui.preview.PreviewTileCache
import kotlin.math.roundToInt

/** One task at a time: prepare capture, or resume the single retained draft. */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun MainScreen(
    uiState: MainUiState,
    modifier: Modifier = Modifier,
    hasDraft: Boolean = false,
    isDraftSaved: Boolean = false,
    isOverlayVisible: Boolean = false,
    onPrimaryAction: () -> Unit,
    onResumeDraft: () -> Unit,
    onNewCapture: () -> Unit,
    onHideOverlay: () -> Unit,
    onStopService: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onOpenBatteryOptimization: () -> Unit,
    onCopyAdbCommand: () -> Unit,
    draft: Draft? = null,
    captureMode: CaptureMode = CaptureMode.AUTO,
    isBusy: Boolean = false,
    onSelectCaptureMode: (CaptureMode) -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    manualSession: ManualCaptureState = ManualCaptureState(),
    onCancelPreparation: () -> Unit = {},
    captureRegionLeft: Int = 0,
    captureRegionTop: Int = 0,
    captureRegionRight: Int = 0,
    captureRegionBottom: Int = 0,
    onCaptureRegionEdited: (Int, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    onEditCaptureRegion: () -> Unit = {},
    onAddTile: () -> Unit = {},
    accessibilityHelpState: AccessibilityHelpState = AccessibilityHelpState.resolve(
        uiState.isServiceConnected, false, RestrictionStatus.UNKNOWN, Build.VERSION.SDK_INT)
) {
    var showAbout by rememberSaveable { mutableStateOf(false) }
    val currentDraft = (draft != null || hasDraft) && !(draft?.isSaved ?: isDraftSaved)
    val busy = isBusy || uiState.isCapturing
    val preparing = captureMode == CaptureMode.MANUAL && manualSession.phase in listOf(ManualPhase.PREPARING, ManualPhase.READY, ManualPhase.FIRST_FAILED)
    val modeBusy = busy || manualSession.phase !in listOf(ManualPhase.IDLE, ManualPhase.READY, ManualPhase.FIRST_FAILED)
    val ready = uiState.isServiceConnected && !uiState.showMediaProjectionCard
    val label = when {
        currentDraft -> stringResource(R.string.home_continue_draft)
        uiState.isCapturing -> uiText("截图进行中", "Capturing")
        preparing && manualSession.phase == ManualPhase.PREPARING -> uiText("正在准备", "Preparing")
        preparing && manualSession.phase == ManualPhase.FIRST_FAILED -> uiText("去重试", "Retry on the page")
        preparing -> uiText("去截图", "Go capture")
        captureMode == CaptureMode.MANUAL -> stringResource(R.string.home_enable)
        ready -> uiText("去截图", "Go capture")
        else -> stringResource(R.string.home_enable)
    }
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { MainTopBar(onShowAbout = { showAbout = true }) },
        bottomBar = {
            Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CaptureModeSelector(captureMode, !modeBusy, onSelectCaptureMode)
                    MaterialLongPrimaryButton(
                        onClick = { if (!busy) { if (currentDraft) onResumeDraft() else onPrimaryAction() } },
                        enabled = !busy && manualSession.phase != ManualPhase.PREPARING, modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(painterResource(if (currentDraft) R.drawable.ic_edit else R.drawable.ic_tile), null)
                        Spacer(Modifier.width(10.dp))
                        Text(label)
                    }
                    if (currentDraft) {
                        TextButton(onClick = onNewCapture, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.home_new_capture))
                        }
                    } else if (preparing) {
                        TextButton(onClick = onCancelPreparation, enabled = !isBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(uiText("取消准备", "Cancel preparation"))
                        }
                    }
                }
            }
        }
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            val thumbnailHeight = (maxHeight - 150.dp).coerceIn(164.dp, 320.dp)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = if (currentDraft) 0.dp else maxHeight)
                    .padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 16.dp),
                verticalArrangement = if (currentDraft) Arrangement.spacedBy(16.dp)
                    else Arrangement.spacedBy(16.dp, Alignment.Top),
                horizontalAlignment = if (currentDraft) Alignment.Start else Alignment.CenterHorizontally
            ) {
                if (currentDraft) {
                    Text(uiText("继续上次截图", "Continue your capture"), style = MaterialTheme.typography.headlineSmall)
                    Card(
                        onClick = { if (!busy) onResumeDraft() }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        if (draft != null) DraftThumbnail(draft, Modifier.fillMaxWidth().height(thumbnailHeight))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    if (draft?.isSaved ?: isDraftSaved) uiText("已保存", "Saved") else uiText("未保存", "Unsaved"),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (draft != null) Text("${draft.crop.width} × ${draft.crop.height}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val colors = MaterialTheme.colorScheme
                    val auto = captureMode == CaptureMode.AUTO
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer) {
                        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1.55f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(if (auto) uiText("自动长截图", "Automatic capture") else uiText("手动长截图", "Manual capture"),
                                    style = MaterialTheme.typography.headlineSmall)
                                Text(when {
                                    !auto -> uiText("向上滑动后稍停，等待画面稳定，再继续滑动。", "Swipe up and pause after each scroll to join the next section.")
                                    !ready -> uiText("开启无障碍服务后，MaterialLong 可自动滚动页面并拼接长图。", "Enable accessibility to scroll and capture the page automatically.")
                                    else -> uiText("打开目标页面，点悬浮球或快捷设置中的 MaterialLong 磁贴。", "Open a page and tap the floating button or the MaterialLong tile.")
                                }, style = MaterialTheme.typography.bodyMedium)
                            }
                            HomeEmptyHero(Modifier.weight(1f), if (busy) null else onEditCaptureRegion)
                        }
                    }
                    Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(painterResource(R.drawable.ic_area), null, tint = colors.primary)
                                Column {
                                    Text(uiText("截图范围", "Capture area"), style = MaterialTheme.typography.titleMedium)
                                    Text("${captureRegionRight - captureRegionLeft} × ${captureRegionBottom - captureRegionTop} px",
                                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CoordinateField(uiText("左", "Left"), captureRegionLeft, Modifier.weight(1f)) {
                                    onCaptureRegionEdited(it, captureRegionTop, captureRegionRight, captureRegionBottom)
                                }
                                CoordinateField(uiText("上", "Top"), captureRegionTop, Modifier.weight(1f)) {
                                    onCaptureRegionEdited(captureRegionLeft, it, captureRegionRight, captureRegionBottom)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CoordinateField(uiText("右", "Right"), captureRegionRight, Modifier.weight(1f)) {
                                    onCaptureRegionEdited(captureRegionLeft, captureRegionTop, it, captureRegionBottom)
                                }
                                CoordinateField(uiText("下", "Bottom"), captureRegionBottom, Modifier.weight(1f)) {
                                    onCaptureRegionEdited(captureRegionLeft, captureRegionTop, captureRegionRight, it)
                                }
                            }
                            FilledTonalButton(onClick = onEditCaptureRegion, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(uiText("框选截图范围", "Set capture area"))
                            }
                        }
                    }
                    if (auto && Build.VERSION.SDK_INT >= 33) {
                        Surface(onClick = onAddTile, enabled = !busy, shape = MaterialTheme.shapes.large,
                            color = colors.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(painterResource(R.drawable.ic_quick_settings), null)
                                Text(uiText("添加快捷设置磁贴", "Add Quick Settings tile"),
                                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                Icon(painterResource(R.drawable.ic_add), null)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(16.dp), tint = colors.tertiary)
                        Text(stringResource(R.string.home_privacy), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                }
                if (uiState.isCapturing) Text(
                    uiText("返回要截的页面，点悬浮球上的「结束」。", "Return to the page and tap Finish on the floating control."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                uiState.errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (preparing) Text(
                    when (manualSession.phase) {
                        ManualPhase.PREPARING -> uiText("正在准备本次屏幕捕获。", "Preparing this screen capture session.")
                        ManualPhase.FIRST_FAILED -> uiText("未截到画面。返回目标页面，点「重试」，或取消本次截图。", "No image was captured. Return to the page and tap Retry, or cancel this session.")
                        else -> uiText("准备好了。打开要截的页面，点悬浮球上的「开始截图」。", "Ready. Open the page and tap Capture on the floating control.")
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    if (showAbout) AboutBottomSheet(
        onDismissRequest = { showAbout = false },
        onOpenAppDetailsSettings = onOpenAppDetailsSettings,
        onOpenBatteryOptimization = onOpenBatteryOptimization,
        onCopyAdbCommand = onCopyAdbCommand,
        isServiceConnected = uiState.isServiceConnected,
        isOverlayVisible = isOverlayVisible,
        onHideOverlay = { showAbout = false; onHideOverlay() },
        onStopService = { showAbout = false; if (captureMode == CaptureMode.MANUAL) onCancelPreparation() else onStopService() },
        captureMode = captureMode,
        isBusy = busy,
        isModeBusy = modeBusy,
        onOpenAccessibilitySettings = onOpenAccessibilitySettings,
        accessibilityHelpState = accessibilityHelpState,
        onUseManualCapture = { showAbout = false; onSelectCaptureMode(CaptureMode.MANUAL) }
    )
}

@Composable
private fun DraftThumbnail(draft: Draft, modifier: Modifier) {
    val cache = remember(draft.id) { PreviewTileCache(12 * 1024 * 1024) }
    val crop = draft.crop
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    // Capture one immutable layout snapshot: the mutable size can change before the producer starts.
    val measuredSize = viewport
    val scale = measuredSize.width.toFloat() / crop.width.coerceAtLeast(1)
    val visibleBottom = minOf(crop.bottom.toFloat(), crop.top + measuredSize.height / scale.coerceAtLeast(.0001f))
    val chunks by produceState<List<PreviewChunk>>(emptyList(), draft.id, crop, measuredSize) {
        if (measuredSize.width == 0 || measuredSize.height == 0) return@produceState
        value = withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            runCatching { cache.visible(draft, crop.top.toFloat(), visibleBottom, scale) { context.ensureActive() } }
                .onFailure { android.util.Log.w("MaterialLongThumbnail", "Decode failed", it) }.getOrDefault(emptyList())
        }
    }
    val description = uiText("当前长图缩略图", "Thumbnail of the current capture")
    val loaded = uiText("缩略图已加载", "Thumbnail loaded")
    val surface = MaterialTheme.colorScheme.surface
    Canvas(modifier.clipToBounds().onSizeChanged { viewport = it }.semantics {
        contentDescription = description
        if (chunks.isNotEmpty()) stateDescription = loaded
    }) {
        val pixelScale = size.width / crop.width.coerceAtLeast(1)
        chunks.forEach { chunk ->
            drawImage(chunk.bitmap.asImageBitmap(),
                dstOffset = IntOffset(0, ((chunk.rect.top - crop.top) * pixelScale).roundToInt()),
                dstSize = IntSize((chunk.rect.width * pixelScale).roundToInt().coerceAtLeast(1), (chunk.rect.height * pixelScale).roundToInt().coerceAtLeast(1)))
        }
        draft.edits.masks.forEach { mask -> mask.intersect(crop)?.let {
            drawRect(Color.Black, Offset((it.left - crop.left) * pixelScale, (it.top - crop.top) * pixelScale),
                Size(it.width * pixelScale, it.height * pixelScale))
        } }
        if (crop.height * pixelScale > size.height) {
            val fade = 28.dp.toPx()
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, surface), startY = size.height - fade, endY = size.height),
                Offset(0f, size.height - fade), Size(size.width, fade))
        }
    }
}

@Preview(name = "MaterialLong", showBackground = true)
@Preview(name = "MaterialLong深色", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewHome() {
    MaterialLongTheme {
        MainScreen(
            uiState = MainUiState(false, true, false, RestrictedCardPhase.HIDDEN, R.string.vendor_hint_aosp),
            onPrimaryAction = {}, onResumeDraft = {}, onNewCapture = {},
            onHideOverlay = {}, onStopService = {}, onOpenAppDetailsSettings = {},
            onOpenBatteryOptimization = {}, onCopyAdbCommand = {}
        )
    }
}


@Composable
private fun CoordinateField(label: String, value: Int, modifier: Modifier, onCommit: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if (text.toIntOrNull() != value) text = value.toString()
    }
    androidx.compose.material3.OutlinedTextField(
        value = text,
        onValueChange = { input ->
            if (input.length <= 7 && input.all { it.isDigit() }) {
                text = input
                input.toIntOrNull()?.let(onCommit)
            }
        },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        shape = MaterialTheme.shapes.medium,
        label = { Text(label) },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
        modifier = modifier
    )
}
