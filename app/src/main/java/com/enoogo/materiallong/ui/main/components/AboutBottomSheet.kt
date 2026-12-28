package com.enoogo.materiallong.ui.main.components

import android.content.Context
import android.os.Build

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.model.ScrollMode
import com.enoogo.materiallong.platform.AccessibilityHelpState
import com.enoogo.materiallong.platform.RestrictionStatus
import com.enoogo.materiallong.platform.DeviceVendor
import com.enoogo.materiallong.platform.DeviceVendorDetector
import com.enoogo.materiallong.ui.common.uiText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutBottomSheet(
    onDismissRequest: () -> Unit,
    onOpenAppDetailsSettings: () -> Unit,
    onOpenBatteryOptimization: () -> Unit,
    onCopyAdbCommand: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    isServiceConnected: Boolean = false,
    isOverlayVisible: Boolean = false,
    onHideOverlay: () -> Unit = {},
    onStopService: () -> Unit = {},
    captureMode: CaptureMode = CaptureMode.AUTO,
    isBusy: Boolean = false,
    isModeBusy: Boolean = isBusy,
    onOpenAccessibilitySettings: () -> Unit = {},
    accessibilityHelpState: AccessibilityHelpState = AccessibilityHelpState.resolve(
        isServiceConnected, false, RestrictionStatus.UNKNOWN, Build.VERSION.SDK_INT),
    onUseManualCapture: (() -> Unit)? = null,
    scrollMode: ScrollMode = ScrollMode.CONTINUOUS,
    onSelectScrollMode: ((ScrollMode) -> Unit)? = null,
    onAddTile: () -> Unit = {}
) {
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        AboutSheetContent(
            onOpenAppDetailsSettings, onOpenBatteryOptimization, onCopyAdbCommand,
            Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            isServiceConnected, isOverlayVisible, onHideOverlay, onStopService,
            captureMode, isBusy, isModeBusy, onOpenAccessibilitySettings, accessibilityHelpState, onUseManualCapture,
            scrollMode = scrollMode, onSelectScrollMode = onSelectScrollMode, onAddTile = onAddTile
        )
    }
}

@Composable
fun AboutSheetContent(
    onOpenAppDetailsSettings: () -> Unit,
    onOpenBatteryOptimization: () -> Unit,
    onCopyAdbCommand: () -> Unit,
    modifier: Modifier = Modifier,
    isServiceConnected: Boolean = false,
    isOverlayVisible: Boolean = false,
    onHideOverlay: () -> Unit = {},
    onStopService: () -> Unit = {},
    captureMode: CaptureMode = CaptureMode.AUTO,
    isBusy: Boolean = false,
    isModeBusy: Boolean = isBusy,
    onOpenAccessibilitySettings: () -> Unit = {},
    accessibilityHelpState: AccessibilityHelpState = AccessibilityHelpState.resolve(
        isServiceConnected, false, RestrictionStatus.UNKNOWN, Build.VERSION.SDK_INT),
    onUseManualCapture: (() -> Unit)? = null,
    vendor: DeviceVendor = DeviceVendorDetector.currentVendor,
    androidRelease: String = Build.VERSION.RELEASE,
    scrollMode: ScrollMode = ScrollMode.CONTINUOUS,
    onSelectScrollMode: ((ScrollMode) -> Unit)? = null,
    onAddTile: () -> Unit = {}
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(stringResource(R.string.about_title), style = MaterialTheme.typography.headlineSmall)
        CaptureSettings(scrollMode, onSelectScrollMode, onAddTile, isBusy)
        HorizontalDivider()
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when (captureMode) {
                CaptureMode.MANUAL -> uiText("手动长截图", "Manual capture")
                CaptureMode.STITCH -> uiText("手动拼图", "Image stitching")
                else -> uiText("自动长截图", "Automatic capture")
            }, style = MaterialTheme.typography.titleSmall)
            Text(if (captureMode == CaptureMode.STITCH)
                uiText("从相册或文件中选择多张图片，应用会在本机自动寻找接缝。", "Choose several images from Photos or Files. Seams are found locally on this device.")
                else if (scrollMode == ScrollMode.CONTINUOUS)
                    uiText("双击目标页面右侧的紫色短线开始。短线隐藏后，再次双击原处即可结束。", "Double-tap the purple line on the right to start. The line disappears. Double-tap the same spot to stop.")
                else uiText("打开目标页面，点悬浮球上的「开始截图」。", "Open the page and tap Capture on the floating control."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (captureMode == CaptureMode.STITCH)
                uiText("按从上到下的顺序排列图片。没有可靠重叠的两张图会直接上下拼接。", "Arrange the images from top to bottom. If a reliable overlap is missing, both images are kept in full.")
                else if (scrollMode == ScrollMode.CONTINUOUS && captureMode == CaptureMode.MANUAL)
                    uiText("向上匀速滑动，无需逐屏停顿。检测到底部时自动结束。", "Swipe up steadily without pausing between screens. Capture stops when the bottom is detected.")
                else if (scrollMode == ScrollMode.CONTINUOUS)
                    uiText("应用会自动向下滚动，检测到底部时结束。也可用磁贴直接启动。", "The page scrolls automatically until the bottom is detected. You can also start directly from the tile.")
                else if (captureMode == CaptureMode.MANUAL)
                uiText("按指引向上滑，松手稍停。截够后点「结束」。", "Swipe up along the guide, release and pause. Tap Finish when you have enough.")
                else uiText("Material Long会自动滚动。截够后点「结束」。", "Material Long scrolls automatically. Tap Finish when you have enough."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (captureMode == CaptureMode.AUTO) {
            DeviceAccessibilityHelp(accessibilityHelpState, onOpenAccessibilitySettings,
                onOpenAppDetailsSettings, !isBusy,
                vendor = vendor, androidRelease = androidRelease,
                onUseManualCapture = onUseManualCapture.takeIf { !isModeBusy })
        } else if (captureMode == CaptureMode.MANUAL) {
            Text(uiText("自己滑动无需开启无障碍。", "Manual capture does not need accessibility."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(uiText("手动拼图无需开启无障碍或屏幕捕获权限。", "Image stitching does not need accessibility or screen-capture permission."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (captureMode != CaptureMode.STITCH && (isServiceConnected || isModeBusy)) ExpandableSection(uiText("截图控制", "Capture controls")) {
            if (captureMode == CaptureMode.MANUAL) {
                OutlinedButton(onClick = onStopService, enabled = !isBusy, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(uiText("停用本次截图", "Stop this capture session"))
                }
            } else {
                if (isOverlayVisible && scrollMode == ScrollMode.CONTINUOUS) {
                    OutlinedButton(onClick = onHideOverlay, enabled = !isBusy, modifier = Modifier.fillMaxWidth()) {
                        Text(uiText("隐藏双击区", "Hide double-tap area"))
                    }
                } else if (isOverlayVisible) SheetAction(R.string.home_hide_overlay, onHideOverlay, !isBusy)
                SheetAction(R.string.home_disable_service, onStopService, !isBusy)
                Text(uiText("隐藏控件后，截图服务仍开启。", "Hiding the control keeps the service enabled."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (scrollMode == ScrollMode.INTERMITTENT) HapticToggle()
        }
        DiagnosticsSection()
        AppAboutSection()
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun HapticToggle() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("overlay", Context.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("haptics_enabled", true)) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(uiText("长按隐藏时振动", "Vibrate when long-press hides the button"),
            style = MaterialTheme.typography.bodyMedium)
        Switch(checked = enabled, onCheckedChange = {
            enabled = it
            prefs.edit().putBoolean("haptics_enabled", it).apply()
        })
    }
}

@Composable
internal fun ExpandableSection(title: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val expandedLabel = uiText("已展开", "Expanded")
    val collapsedLabel = uiText("已收起", "Collapsed")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(vertical = 8.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { stateDescription = if (expanded) expandedLabel else collapsedLabel }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (expanded) content()
    }
}

@Composable
private fun SheetAction(label: Int, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) {
        Text(stringResource(label))
    }
}
