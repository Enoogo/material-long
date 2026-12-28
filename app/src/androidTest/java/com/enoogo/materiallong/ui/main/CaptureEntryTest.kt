package com.enoogo.materiallong.ui.main

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import com.enoogo.materiallong.domain.model.ScrollMode
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.domain.model.ManualCaptureState
import com.enoogo.materiallong.domain.model.ManualControl
import com.enoogo.materiallong.domain.model.ManualPhase
import com.enoogo.materiallong.ui.common.localized
import com.enoogo.materiallong.ui.common.theme.MaterialLongTheme
import com.enoogo.materiallong.ui.main.components.AutomaticCapturePreparationSheet
import com.enoogo.materiallong.ui.main.components.ManualCaptureControlSheet
import com.enoogo.materiallong.ui.main.components.AboutBottomSheet

/** Verify the product entry points rather than implementation details of a mode selector. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
class CaptureEntryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsOwnsTileHelpAndScrollStyle() {
        val selection = mutableStateOf(ScrollMode.CONTINUOUS)
        var tileRequests = 0
        compose.setContent {
            MaterialLongTheme {
                MainScreen(
                    MainUiState(false, true, false, RestrictedCardPhase.HIDDEN, R.string.vendor_hint_huawei),
                    scrollMode = selection.value, onSelectScrollMode = { selection.value = it },
                    onAddTile = { tileRequests++ },
                    onPrimaryAction = {}, onResumeDraft = {}, onNewCapture = {}, onHideOverlay = {},
                    onStopService = {}, onOpenAppDetailsSettings = {}, onOpenBatteryOptimization = {}, onCopyAdbCommand = {}
                )
            }
        }
        val tile = localized("添加快捷设置磁贴", "Add Quick Settings tile")
        compose.onNodeWithContentDescription(tile).assertDoesNotExist()
        compose.onNodeWithContentDescription(localized("帮助", "Help")).assertDoesNotExist()
        compose.onNodeWithContentDescription(localized("设置", "Settings")).performClick()
        compose.onNodeWithText(localized("连续滚动", "Continuous scrolling")).performClick()
        compose.onNodeWithText(localized("间断滚动", "Intermittent scrolling")).performClick()
        compose.runOnIdle { assertEquals(ScrollMode.INTERMITTENT, selection.value) }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            compose.onNodeWithText(tile).performClick()
            compose.runOnIdle { assertEquals(1, tileRequests) }
        }
    }

    @Test fun captureModesAreDirectlyReachableFromHome() {
        val mode = mutableStateOf(CaptureMode.AUTO)
        var started: CaptureMode? = null
        compose.setContent {
            MaterialLongTheme {
                MainScreen(
                    MainUiState(false, false, true, RestrictedCardPhase.HIDDEN, R.string.vendor_hint_huawei),
                    captureMode = mode.value,
                    onSelectCaptureMode = { mode.value = it },
                    onPrimaryAction = { started = mode.value }, onResumeDraft = {}, onNewCapture = {},
                    onHideOverlay = {}, onStopService = {}, onOpenAppDetailsSettings = {},
                    onOpenBatteryOptimization = {}, onCopyAdbCommand = {}
                )
            }
        }
        compose.onNodeWithText(localized("自动滚动", "Auto")).assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText(localized("自己滑动", "Manual")).assertIsDisplayed().performClick()
        compose.onNodeWithText(localized("自己滑动", "Manual")).assertIsSelected()
        compose.onNodeWithText(localized("自动滚动", "Auto")).assertIsNotSelected()
        compose.onNodeWithText(localized("开始长截图", "Start capture")).performClick()
        assertEquals(CaptureMode.MANUAL, started)
        compose.onNodeWithText(localized("自动滚动", "Auto")).performClick()
        assertEquals(CaptureMode.AUTO, mode.value)
    }

    @Test fun manualPermissionDoesNotAskUsersToChooseAControl() {
        compose.setContent {
            MaterialLongTheme {
                ManualCaptureControlSheet(onDismissRequest = {}, onEnableOverlay = {})
            }
        }
        compose.onNodeWithText(localized("使用通知栏", "Use notifications")).assertDoesNotExist()
    }

    @Test fun automaticPermissionDoesNotOfferAnotherCaptureMode() {
        compose.setContent {
            MaterialLongTheme {
                AutomaticCapturePreparationSheet(onDismissRequest = {}, onConfirm = {})
            }
        }
        compose.onNodeWithText(localized("手动截图", "Capture manually")).assertDoesNotExist()
    }

    @Test fun helpDoesNotDuplicateModeOrCaptureEntrances() {
        compose.setContent {
            MaterialLongTheme {
                AboutBottomSheet(onDismissRequest = {}, onOpenAppDetailsSettings = {},
                    onOpenBatteryOptimization = {}, onCopyAdbCommand = {}, captureMode = CaptureMode.MANUAL)
            }
        }
        compose.onNodeWithText(localized("自动滚动", "Auto")).assertDoesNotExist()
        compose.onNodeWithText(localized("自己滑动", "Manual")).assertDoesNotExist()
        compose.onNodeWithText(localized("开始手动截图", "Start manual capture")).assertDoesNotExist()
        compose.onNodeWithText(localized("自动截图设置", "Automatic capture setup")).assertDoesNotExist()
    }

    @Test fun activeCaptureLocksModeSelection() {
        compose.setContent {
            MaterialLongTheme {
                MainScreen(
                    MainUiState(true, false, false, RestrictedCardPhase.HIDDEN, R.string.vendor_hint_huawei).copy(isCapturing = true),
                    captureMode = CaptureMode.MANUAL,
                    manualSession = ManualCaptureState(phase = ManualPhase.RECORDING, control = ManualControl.OVERLAY),
                    onPrimaryAction = {}, onResumeDraft = {}, onNewCapture = {},
                    onHideOverlay = {}, onStopService = {}, onOpenAppDetailsSettings = {},
                    onOpenBatteryOptimization = {}, onCopyAdbCommand = {}
                )
            }
        }
        compose.onNodeWithText(localized("自动滚动", "Auto")).assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText(localized("自己滑动", "Manual")).assertIsDisplayed().assertIsNotEnabled()
    }
}
