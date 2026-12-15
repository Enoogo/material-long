package com.enoogo.materiallong

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import com.enoogo.materiallong.ui.main.components.AppAboutSection
import java.io.File
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.enoogo.materiallong.domain.model.Draft
import com.enoogo.materiallong.engine.TileStore
import com.enoogo.materiallong.engine.model.PixelSlice
import com.enoogo.materiallong.ui.common.theme.MaterialLongTheme
import com.enoogo.materiallong.ui.preview.PreviewTileCache
import com.enoogo.materiallong.ui.preview.ScrollPreviewScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    @Test fun aboutShowsRepositoryAndCopyright() {
        compose.setContent { MaterialLongTheme { AppAboutSection() } }
        compose.onNodeWithText("About").performClick()
        compose.onNodeWithText("GitHub · Enoogo/material-long").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("Copyright © 2026 Enoogo").assertIsDisplayed()
    }

    @Test fun compressedPreviewAndDiscard() {
        val store = TileStore(folder.root, compressed = true)
        val pixels = IntArray(1080 * 600)
        repeat(40) {
            pixels.fill(if (it % 2 == 0) 0xffd8e9fa.toInt() else 0xff507fba.toInt())
            store.appendStrip(PixelSlice(pixels, 1080, 600))
        }
        val draft = Draft("preview", store.finalizeTiles())
        val chunks = PreviewTileCache().visible(draft, 19200f, 21000f, 1f)
        assertEquals(0xffd8e9fa.toInt(), chunks.first().bitmap.getPixel(0, 300))
        var discarded = 0
        compose.setContent {
            MaterialLongTheme {
                ScrollPreviewScreen(draft, {}, {}, {}, {}, { discarded++ }, onViewportChange = { _, _ -> })
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Image loaded"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            val root = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val directory = File(System.getProperty("screenshots.dir"))
            assertTrue(directory.isDirectory || directory.mkdirs())
            File(directory, "api35-preview.png").outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            assertEquals(0xff507fba.toInt(), bitmap.getPixel(root.width / 2, root.height / 2))
        }
        val save = compose.onNodeWithText("Save").fetchSemanticsNode().boundsInRoot
        val discard = compose.onNodeWithText("Discard").fetchSemanticsNode().boundsInRoot
        assertEquals(save.size, discard.size)
        assertTrue(discard.left > save.right)
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, discarded) }
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithText("Discard draft").performClick()
        compose.runOnIdle { assertEquals(1, discarded) }
    }
}
