package com.enoogo.materiallong.ui.main

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.enoogo.materiallong.App
import com.enoogo.materiallong.R
import com.enoogo.materiallong.domain.model.CaptureMode
import com.enoogo.materiallong.engine.TileStore
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.ui.common.localized
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class StitchImagesTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val repo = App.instance.appComponent.materialLongRepository

    private fun color(y: Int) = (y * 0x59b33d) or 0xff000000.toInt()

    private fun writeImage(file: File, offset: Int, width: Int = 240, height: Int = 480): Uri {
        file.parentFile!!.mkdirs()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height) { color(offset + it / width) }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    @Test fun bothPickersOrderRecreationAndGalleryPng() {
        val prefs = compose.activity.getPreferences(0)
        val mode = repo.captureMode.value
        val files = (0..2).map { File(context.cacheDir, "share/stitch-test-$it.png") }
        val images = files.mapIndexed { i, file -> writeImage(file, i * 250) }
        val actions = mutableListOf<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val action = intent.action ?: return null
                if (action != Intent.ACTION_OPEN_DOCUMENT && !action.contains("PICK_IMAGES")) return null
                actions.add(action)
                val data = Intent()
                if (actions.size == 1) {
                    data.clipData = ClipData.newRawUri("bottom", images[2]).apply {
                        addItem(ClipData.Item(images[1]))
                    }
                } else data.data = images[0]
                return Instrumentation.ActivityResult(Activity.RESULT_OK, data)
            }
        }
        var saved: Uri? = null
        assertNull("Use an empty debug profile", repo.draft.value)
        instrumentation.addMonitor(monitor)
        try {
            compose.onNode(hasText(localized("手动拼图", "Stitch")) and hasClickAction()).performClick()
            val start = compose.onNode(hasText(context.getString(R.string.home_stitch)) and hasClickAction())
            start.assertIsNotEnabled()
            compose.onNodeWithText(localized("从相册选择", "Photos")).performScrollTo().performClick()
            compose.onNodeWithText(localized("已选 2 张", "Selected (2)")).assertExists()
            compose.onNodeWithText(localized("从文件选择", "Files")).performScrollTo().performClick()
            compose.onNodeWithText(localized("已选 3 张", "Selected (3)")).assertExists()
            assertEquals(2, actions.size)
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, actions.last())
            compose.onNodeWithText(localized("倒序", "Reverse")).performClick()
            compose.activityRule.scenario.recreate()
            start.assertIsEnabled().performClick()
            compose.waitUntil(15_000) { repo.draft.value != null }
            assertEquals(980, repo.draft.value!!.height)
            compose.onNodeWithText(localized("保存", "Save")).performClick()
            compose.waitUntil(15_000) { App.instance.exportCoordinator.state.value.savedUris.isNotEmpty() }
            saved = App.instance.exportCoordinator.state.value.savedUris.single()
            val png = context.contentResolver.openInputStream(saved)!!.use { BitmapFactory.decodeStream(it)!! }
            assertEquals(240, png.width)
            assertEquals(980, png.height)
            for (y in 0 until png.height) assertEquals(color(y), png.getPixel(120, y))
            png.recycle()
        } finally {
            instrumentation.removeMonitor(monitor)
            saved?.let { context.contentResolver.delete(it, null, null) }
            files.forEach { it.delete() }
            App.instance.exportCoordinator.clearMessage()
            repo.discardDraft()
            repo.setCaptureMode(mode)
            prefs.edit().putString("capture_mode", mode.name).commit()
        }
    }

    @Test fun unreadableImageKeepsOldDraftAndRetryScalesMixedWidths() {
        assertNull("Use an empty debug profile", repo.draft.value)
        val mode = repo.captureMode.value
        val directory = App.instance.appComponent.draftStore.tilesDirectory
        val sources = (0..2).map { File(context.cacheDir, "share/stitch-size-$it.png") }
        val first = writeImage(sources[0], 0)
        val smaller = writeImage(sources[1], 2000, width = 120, height = 180)
        sources[2].writeText("corrupted")
        val broken = FileProvider.getUriForFile(context, "${context.packageName}.files", sources[2])
        try {
            val original = TileStore(directory, compressed = true).apply {
                appendStrip(PixelSlice(IntArray(64 * 80), 64, 80))
            }.finalizeTiles()
            repo.finishWeaving(original)
            val oldId = repo.draft.value!!.id
            val initialFiles = directory.listFiles()!!.toSet()
            compose.runOnUiThread {
                assertTrue(repo.setCaptureMode(CaptureMode.STITCH))
                ViewModelProvider(compose.activity)[StitchViewModel::class.java].select(listOf(first, smaller, broken))
            }
            val start = compose.onNode(hasText(context.getString(R.string.home_stitch)) and hasClickAction())
            fun replace() {
                start.performClick()
                compose.onNodeWithText(localized("放弃并新建", "Discard and start")).performClick()
            }
            replace()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(localized("第 3 张图片无法读取", "Cannot read image 3"), substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(oldId, repo.draft.value?.id)
            assertEquals(oldId, App.instance.appComponent.draftStore.load()?.id)
            assertEquals(initialFiles, directory.listFiles()!!.toSet())
            compose.onNodeWithContentDescription(localized("移除第 3 张", "Remove image 3")).performScrollTo().performClick()
            replace()
            compose.waitUntil(10_000) { repo.draft.value?.id != oldId }
            assertEquals(240, repo.draft.value!!.width)
            assertEquals(840, repo.draft.value!!.height)
        } finally {
            sources.forEach { it.delete() }
            repo.discardDraft()
            repo.setCaptureMode(mode)
        }
    }
}
