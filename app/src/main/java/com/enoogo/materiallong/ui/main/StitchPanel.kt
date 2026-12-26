package com.enoogo.materiallong.ui.main

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enoogo.materiallong.R
import com.enoogo.materiallong.engine.SelectedImageReader
import com.enoogo.materiallong.ui.common.uiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StitchPanel(
    state: StitchUiState,
    enabled: Boolean,
    onPick: (fromPhotos: Boolean) -> Unit,
    onChange: (List<Uri>) -> Unit
) {
    val images = state.images
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    LaunchedEffect(state.error, state.busy) {
        if (state.error != null || state.busy) list.scrollToItem(0)
    }
    LazyColumn(
        Modifier.widthIn(max = 560.dp).fillMaxSize().padding(horizontal = 20.dp),
        state = list,
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, if (images.isEmpty()) Alignment.CenterVertically else Alignment.Top)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(uiText("手动拼图", "Image stitching"), style = MaterialTheme.typography.headlineSmall)
                if (images.isEmpty()) StitchExample()
                Text(
                    if (images.isEmpty()) uiText(
                        "选择至少两张图片，按从上到下的顺序排列。自动去除重叠内容，找不到重叠时保留整张图片。",
                        "Choose at least two images in top-to-bottom order. Overlaps are removed automatically. Unmatched images are kept in full.")
                    else uiText("按从上到下的顺序排列，可继续添加图片。", "Arrange top to bottom or add more images."),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (photos in listOf(true, false)) {
                        FilledTonalButton(onClick = { onPick(photos) }, enabled = enabled,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(8.dp)) {
                            Icon(painterResource(if (photos) R.drawable.ic_photo else R.drawable.ic_folder),
                                null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (photos) uiText("从相册选择", "Photos") else uiText("从文件选择", "Files"))
                        }
                    }
                }
                if (images.isEmpty()) {
                    Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(16.dp), tint = colors.tertiary)
                        Text(stringResource(R.string.home_privacy), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                }
                state.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.error) }
                state.progress?.let { progress ->
                    LinearProgressIndicator(progress = { progress.toFloat() / images.size.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth())
                }
                if (images.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(uiText("已选 ${images.size} 张", "Selected (${images.size})"), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { onChange(images.reversed()) }, enabled = enabled && images.size > 1) {
                            Text(uiText("倒序", "Reverse"))
                        }
                        TextButton(onClick = { onChange(emptyList()) }, enabled = enabled) {
                            Text(uiText("清空", "Clear"))
                        }
                    }
                }
            }
        }
        itemsIndexed(images, key = { _, uri -> uri.toString() }) { index, uri ->
            Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(uri, index + 1, Modifier.weight(1f))
                    for (delta in listOf(-1, 1)) {
                        IconButton(onClick = {
                            onChange(images.toMutableList().apply { add(index + delta, removeAt(index)) })
                        }, enabled = enabled && index + delta in images.indices) {
                            Icon(painterResource(R.drawable.ic_chevron_down),
                                if (delta < 0) uiText("上移第 ${index + 1} 张", "Move image ${index + 1} up")
                                else uiText("下移第 ${index + 1} 张", "Move image ${index + 1} down"),
                                Modifier.rotate(if (delta < 0) 180f else 0f))
                        }
                    }
                    IconButton(onClick = { onChange(images - uri) }, enabled = enabled) {
                        Icon(painterResource(R.drawable.ic_delete),
                            uiText("移除第 ${index + 1} 张", "Remove image ${index + 1}"))
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(uri: Uri, number: Int, modifier: Modifier) {
    val resolver = LocalContext.current.contentResolver
    val preview by produceState<Pair<Bitmap?, String?>?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull()
            runCatching { SelectedImageReader.thumbnail(resolver, uri) }.getOrNull() to name
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(52.dp, 72.dp).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            preview?.first?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } ?: Icon(painterResource(R.drawable.ic_photo), null)
        }
        Column(Modifier.weight(1f)) {
            Text(uiText("第 $number 张", "Image $number"), style = MaterialTheme.typography.titleSmall)
            val unreadable = preview != null && preview?.first == null
            Text(if (unreadable) uiText("无法读取", "Unreadable") else preview?.second.orEmpty(),
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (unreadable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The highlighted row in the two source images appears only once in the result. */
@Composable
private fun StitchExample() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth().heightIn(max = 260.dp).aspectRatio(1.55f)
        .background(colors.surfaceContainerLow, RoundedCornerShape(24.dp))) {
        val scale = minOf(size.width / 300, size.height / 200)
        withTransform({
            translate((size.width - 300 * scale) / 2, (size.height - 200 * scale) / 2)
            scale(scale, scale, Offset.Zero)
        }) {
            fun page(x: Float, y: Float, rows: IntRange) {
                drawRoundRect(colors.surfaceContainerHighest, Offset(x, y + 2),
                    Size(86f, rows.count() * 23f + 14), CornerRadius(10f))
                drawRoundRect(colors.surface, Offset(x, y), Size(86f, rows.count() * 23f + 14), CornerRadius(10f))
                rows.forEachIndexed { index, row ->
                    val top = y + 7 + 23 * index
                    val shared = row == 2
                    val ink = if (shared) colors.tertiary else colors.primary
                    if (shared) drawRoundRect(colors.tertiaryContainer, Offset(x + 4, top), Size(78f, 23f), CornerRadius(6f))
                    drawCircle(ink.copy(alpha = if (shared) 1f else .25f + row * .13f), 6f, Offset(x + 15, top + 11))
                    drawRoundRect(ink, Offset(x + 27, top + 6), Size(44f - (row % 3) * 6, 4f), CornerRadius(2f))
                    drawRoundRect(ink.copy(alpha = .38f), Offset(x + 27, top + 14), Size(25f + row * 4, 3f), CornerRadius(2f))
                }
            }
            page(34f, 11f, 0..2)
            page(34f, 105f, 2..4)
            page(180f, 35f, 0..4)
            drawLine(colors.primary, Offset(136f, 100f), Offset(162f, 100f), 3.5f, StrokeCap.Round)
            for (dy in listOf(-10f, 10f)) drawLine(colors.primary, Offset(152f, 100 + dy),
                Offset(162f, 100f), 3.5f, StrokeCap.Round)
        }
    }
}
