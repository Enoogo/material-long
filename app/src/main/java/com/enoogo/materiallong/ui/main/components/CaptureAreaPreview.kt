package com.enoogo.materiallong.ui.main.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.platform.CaptureRegionStore
import com.enoogo.materiallong.ui.common.uiText
import kotlin.math.roundToInt

internal const val MIN_PRECISION = 10
internal const val MAX_PRECISION = 200
internal const val DEFAULT_PRECISION = 100

/** One uniform scale keeps screen pixels square, including on a 1080 × 2424 screen. */
internal class AreaTransform(val screen: IntSize, canvas: IntSize, inset: Float) {
    val scale = minOf((canvas.width - 2 * inset) / screen.width,
        (canvas.height - 2 * inset) / screen.height).coerceAtLeast(0.001f)
    val size = Size(screen.width * scale, screen.height * scale)
    val origin = Offset((canvas.width - size.width) / 2f, (canvas.height - size.height) / 2f)

    fun point(area: IntRect, topLeft: Boolean): Offset {
        val corner = if (topLeft) area.topLeft else area.bottomRight
        return origin + Offset(corner.x * scale, corner.y * scale)
    }

    fun drag(start: IntRect, topLeft: Boolean, distance: Offset, direct: Boolean, precision: Int): IntRect {
        // Always count from DOWN. Truncate the signed distance toward zero so both
        // directions take a full N physical pixels per step, even with subpixel moves.
        fun pixels(d: Float) = if (direct) (d / scale).roundToInt() else (d / precision).toInt()
        val dx = pixels(distance.x)
        val dy = pixels(distance.y)
        val min = CaptureRegionStore.MIN_SIZE_PX
        return if (topLeft) IntRect(
            (start.left + dx).coerceIn(0, start.right - min),
            (start.top + dy).coerceIn(0, start.bottom - min),
            start.right, start.bottom
        ) else IntRect(
            start.left, start.top,
            (start.right + dx).coerceIn(start.left + min, screen.width),
            (start.bottom + dy).coerceIn(start.top + min, screen.height)
        )
    }
}

@Composable
internal fun CaptureAreaPreview(
    screen: IntSize,
    area: IntRect,
    enabled: Boolean,
    modifier: Modifier,
    onEdit: (IntRect) -> Unit
) {
    var topLeft by rememberSaveable { mutableStateOf(false) }
    var precision by rememberSaveable { mutableIntStateOf(DEFAULT_PRECISION) }
    val currentArea by rememberUpdatedState(area)
    val edit by rememberUpdatedState(onEdit)
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val description = uiText("截图范围预览", "Capture area preview")
    val selected = if (topLeft) uiText("左上角", "Top left") else uiText("右下角", "Bottom right")
    val switch = uiText("切换角点", "Switch corner")
    val fine = uiText("拖动空白处微调", "Drag empty space to fine-tune")

    Column(modifier.background(colors.surfaceContainerLow, MaterialTheme.shapes.extraLarge)
        .padding(horizontal = 16.dp, vertical = 6.dp)) {
        Canvas(Modifier.fillMaxWidth().weight(1f)
            .semantics {
                contentDescription = description
                stateDescription = selected
                if (enabled) onClick(switch) { topLeft = !topLeft; true } else disabled()
            }
            .pointerInput(screen, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = currentArea
                    val map = AreaTransform(screen, size, 18.dp.toPx())
                    val tl = (down.position - map.point(start, true)).getDistance()
                    val br = (down.position - map.point(start, false)).getDistance()
                    val direct = minOf(tl, br) <= 22.dp.toPx()
                    if (direct) topLeft = tl < br
                    val corner = topLeft
                    down.consume()
                    focus.clearFocus()
                    var last = start
                    var dragging = !direct
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        val delta = change.position - down.position
                        change.consume()
                        if (delta.getDistance() >= 2.dp.toPx()) dragging = true
                        if (dragging) {
                            val next = map.drag(start, corner, delta, direct, precision)
                            if (next != last) {
                                edit(next)
                                last = next
                            }
                        }
                    } while (change.pressed)
                }
            }) {
            val map = AreaTransform(screen, IntSize(size.width.toInt(), size.height.toInt()), 18.dp.toPx())
            val tl = map.point(area, true)
            val br = map.point(area, false)
            val rect = Size(br.x - tl.x, br.y - tl.y)
            drawRect(colors.surfaceContainerHighest, map.origin, map.size)
            drawRect(colors.outline, map.origin, map.size, style = Stroke(1.dp.toPx()))
            drawRect(colors.primary.copy(alpha = 0.16f), tl, rect)
            for (i in 1..2) {
                val x = tl.x + rect.width * i / 3
                val y = tl.y + rect.height * i / 3
                val guide = colors.primary.copy(alpha = 0.18f)
                drawLine(guide, Offset(x, tl.y), Offset(x, br.y), 1.dp.toPx())
                drawLine(guide, Offset(tl.x, y), Offset(br.x, y), 1.dp.toPx())
            }
            drawRect(colors.primary, tl, rect, style = Stroke(2.dp.toPx()))
            val active = if (topLeft) tl else br
            val other = if (topLeft) br else tl
            drawCircle(colors.primary, 8.dp.toPx(), other)
            drawCircle(colors.surface, 5.dp.toPx(), other)
            drawCircle(colors.primary.copy(alpha = 0.18f), 17.dp.toPx(), active)
            drawCircle(colors.surface, 11.dp.toPx(), active)
            drawCircle(colors.primary, 9.dp.toPx(), active)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(fine, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            Text(selected, style = MaterialTheme.typography.labelMedium, color = colors.primary)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${MIN_PRECISION}×", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            val label = uiText("微调倍数", "Fine adjustment")
            Slider(value = precision.toFloat(), onValueChange = { precision = it.roundToInt() },
                enabled = enabled, valueRange = MIN_PRECISION.toFloat()..MAX_PRECISION.toFloat(),
                steps = MAX_PRECISION - MIN_PRECISION - 1,
                colors = SliderDefaults.colors(
                    inactiveTrackColor = colors.primary.copy(alpha = 0.15f),
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent),
                modifier = Modifier.weight(1f).semantics { contentDescription = label; stateDescription = "${precision}×" })
            Text("${MAX_PRECISION}×", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            Box(Modifier.widthIn(min = 56.dp).background(colors.primaryContainer, MaterialTheme.shapes.medium)
                .padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                Text("${precision}×", style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
            }
        }
    }
}
