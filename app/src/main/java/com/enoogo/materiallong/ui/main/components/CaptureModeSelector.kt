package com.enoogo.materiallong.ui.main.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.ui.common.uiText
import com.enoogo.materiallong.domain.model.CaptureMode

@Composable
fun CaptureModeSelector(mode: CaptureMode, enabled: Boolean, onSelect: (CaptureMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        CaptureMode.entries.forEachIndexed { index, choice ->
            val auto = choice == CaptureMode.AUTO
            SegmentedButton(
                selected = mode == choice,
                enabled = enabled,
                onClick = { if (mode != choice) onSelect(choice) },
                shape = SegmentedButtonDefaults.itemShape(index, CaptureMode.entries.size),
                icon = {
                    Icon(painterResource(when {
                        mode == choice -> R.drawable.ic_check
                        auto -> R.drawable.ic_auto
                        else -> R.drawable.ic_manual
                    }), null, Modifier.size(18.dp))
                }
            ) { Text(if (auto) uiText("自动滚动", "Auto") else uiText("自己滑动", "Manual")) }
        }
    }
}
