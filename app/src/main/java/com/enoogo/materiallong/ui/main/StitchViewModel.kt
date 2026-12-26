package com.enoogo.materiallong.ui.main

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enoogo.materiallong.App
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.engine.ManualPuzzleStitcher
import com.enoogo.materiallong.engine.SelectedImageReader
import com.enoogo.materiallong.engine.TileStore
import com.enoogo.materiallong.ui.common.localized
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

data class StitchUiState(
    val images: List<Uri> = emptyList(),
    val progress: Int? = null,
    val error: String? = null,
    val completedId: String? = null,
    val notice: String? = null
) {
    val busy get() = progress != null
}

/** Keep temporary picker grants and the in-flight job across configuration changes. */
class StitchViewModel : ViewModel() {
    private val mutableState = MutableStateFlow(StitchUiState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    fun select(images: List<Uri>) {
        if (state.value.busy) return
        val valid = images.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.distinct()
        mutableState.value = StitchUiState(images = valid)
    }

    fun pickerFailed() {
        mutableState.update { it.copy(error = localized("无法打开选择器，请换一种方式添加图片。", "Picker unavailable. Try the other source.")) }
    }

    fun consumeResult() {
        mutableState.update { it.copy(completedId = null, notice = null) }
    }

    fun cancel() {
        val current = state.value
        if ((current.progress ?: return) < current.images.size) job?.cancel()
    }

    fun start() {
        val app = App.instance
        val repo = app.appComponent.materialLongRepository
        val previous = repo.draft.value
        val images = state.value.images
        if (images.size < 2 || state.value.busy || app.exportCoordinator.state.value.busy ||
            repo.captureMode.value != CaptureMode.STITCH) return
        mutableState.value = StitchUiState(images, progress = 0)
        job = viewModelScope.launch {
            try {
                val (draft, result) = withContext(Dispatchers.IO) {
                    val store = TileStore(app.appComponent.draftStore.tilesDirectory, compressed = true)
                    var committed = false
                    try {
                        val reader = SelectedImageReader(app.contentResolver)
                        val result = ManualPuzzleStitcher(store).stitch(images.size,
                            read = { index -> reader.read(images[index], index) },
                            onProgress = { n -> mutableState.update { it.copy(progress = n) } })
                        ensureActive()
                        val draft = repo.commitStitch(previous, result.tiles)
                        committed = true
                        draft to result
                    } finally {
                        if (!committed) runCatching { store.clear() }
                    }
                }
                app.exportCoordinator.clearMessage()
                val notice = buildList {
                    if (result.plainJoins > 0) add(localized(
                        "${result.plainJoins} 处未找到可靠重叠，已直接拼接",
                        "No clear overlap at ${result.plainJoins} seam(s). Kept both images in full."))
                    if (result.duplicates > 0) add(localized(
                        "已跳过 ${result.duplicates} 张重复图片", "Skipped ${result.duplicates} duplicate images"))
                }.joinToString(" · ").ifBlank { null }
                mutableState.value = StitchUiState(completedId = draft.id, notice = notice)
            } catch (cancelled: CancellationException) {
                mutableState.value = StitchUiState(images)
                throw cancelled
            } catch (error: Exception) {
                val message = when (error) {
                    is SelectedImageReader.Unreadable -> localized(
                        "第 ${error.index + 1} 张图片无法读取，请移除后重新选择。",
                        "Cannot read image ${error.index + 1}. Remove it and choose it again.")
                    is SelectedImageReader.TooLarge -> localized(
                        "第 ${error.index + 1} 张图片过大，请先裁剪或缩小。", "Resize or crop image ${error.index + 1} first.")
                    is IOException -> localized("无法写入长图，请检查可用空间后重试。", "Check free storage and try again.")
                    else -> localized("拼接未完成，请检查所选图片后重试。", "Check the selected images and try again.")
                }
                mutableState.value = StitchUiState(images, error = message)
            }
        }
    }
}
