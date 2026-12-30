package com.enoogo.materiallong.ui.main.components

import android.os.Build
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.ScrollMode
import com.enoogo.materiallong.platform.CaptureRegionStore
import com.enoogo.materiallong.ui.common.uiText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CaptureSettings(
    selection: ScrollMode,
    onSelect: ((ScrollMode) -> Unit)?,
    onAddTile: () -> Unit,
    busy: Boolean
) {
    var expanded by remember { mutableStateOf(false) }
    val labels = mapOf(
        ScrollMode.CONTINUOUS to uiText("连续滚动", "Continuous scrolling"),
        ScrollMode.INTERMITTENT to uiText("间断滚动", "Intermittent scrolling")
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it && onSelect != null }
        ) {
            OutlinedTextField(
                value = labels.getValue(selection),
                onValueChange = {},
                label = { Text(uiText("截图模式", "Capture style")) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                readOnly = true, enabled = onSelect != null, singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = onSelect != null)
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                labels.forEach { (mode, label) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        trailingIcon = { if (mode == selection) Icon(painterResource(R.drawable.ic_check), null) },
                        onClick = { expanded = false; onSelect?.invoke(mode) }
                    )
                }
            }
        }
        Text(
            when {
                onSelect == null -> uiText("结束或取消本次截图后可更改模式。", "Finish or cancel this session to change the style.")
                selection == ScrollMode.CONTINUOUS -> uiText("边滚动边拼接。双击右侧中部或滚动到底时结束。", "Stitch while scrolling. Double-tap the middle of the right edge to stop, or scroll to the end.")
                else -> uiText("每次滚动后停稳再拼接，使用悬浮球控制。", "Pause after each scroll to stitch a screen. Use the floating control to start and finish.")
            },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val context = LocalContext.current
        var extend by remember(context) { mutableStateOf(CaptureRegionStore.isFullHeightMode(context)) }
        val editable = onSelect != null && !busy
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(value = extend, enabled = editable, role = Role.Switch) {
                extend = it
                CaptureRegionStore.setFullHeightMode(context, it)
            }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(uiText("首末屏补全", "Include top and bottom"), style = MaterialTheme.typography.titleMedium)
                Text(uiText("首屏截选区及上方，末屏截选区及下方。左右不变，仅一屏时上下都保留。",
                    "Include the area above the selection on the first screen and below it on the last. Keep both for a single screen. Side crops stay in place."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = extend, onCheckedChange = null, enabled = editable)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            FilledTonalButton(onClick = onAddTile, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.ic_quick_settings), null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(uiText("添加快捷设置磁贴", "Add Quick Settings tile"))
            }
        } else {
            Text(uiText("下拉编辑快捷设置，拖入 Material Long 磁贴即可启动自动滚动。", "Edit Quick Settings and drag in the Material Long tile for automatic scrolling."))
        }
    }
}
