package com.enoogo.materiallong.ui.main.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.ui.common.uiText

@Composable
fun CaptureModeSelector(mode: CaptureMode, enabled: Boolean, onSelect: (CaptureMode) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showIcons = maxWidth >= 348.dp * LocalDensity.current.fontScale
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            CaptureMode.entries.forEachIndexed { index, choice ->
                SegmentedButton(
                    selected = mode == choice,
                    enabled = enabled,
                    onClick = { if (mode != choice) onSelect(choice) },
                    shape = SegmentedButtonDefaults.itemShape(index, CaptureMode.entries.size),
                    icon = {
                        if (showIcons) Icon(painterResource(when {
                            mode == choice -> R.drawable.ic_check
                            choice == CaptureMode.AUTO -> R.drawable.ic_auto
                            choice == CaptureMode.MANUAL -> R.drawable.ic_manual
                            else -> R.drawable.ic_layers
                        }), null, Modifier.size(18.dp))
                    }
                ) {
                    Text(when (choice) {
                        CaptureMode.AUTO -> uiText("自动滚动", "Auto")
                        CaptureMode.MANUAL -> uiText("自己滑动", "Manual")
                        CaptureMode.STITCH -> uiText("手动拼图", "Stitch")
                    })
                }
            }
        }
    }
}
