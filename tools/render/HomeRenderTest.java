package com.enoogo.materiallong;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import com.enoogo.materiallong.domain.model.CaptureMode;
import com.enoogo.materiallong.service.TileEntryActivity;
import com.enoogo.materiallong.ui.main.MainActivity;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "en-rUS-w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class HomeRenderTest {
    @Test @Config(qualifiers = "zh-rCN-w412dp-h915dp-xhdpi")
    public void chinese() throws Exception { render("zh"); }

    @Test @Config(qualifiers = "zh-rCN-w412dp-h915dp-xhdpi")
    public void stitch() throws Exception { render("stitch"); }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h800dp-xhdpi")
    public void compact() throws Exception { render("compact"); }

    @Test public void light() throws Exception { render("light"); }

    @Test @Config(qualifiers = "en-rUS-w412dp-h915dp-night-xhdpi")
    public void dark() throws Exception { render("dark"); }

    @Test public void tileEntryFinishesTwice() {
        for (int i = 0; i < 2; ++i) {
            try (var entry = Robolectric.buildActivity(TileEntryActivity.class).create()) {
                assertTrue(entry.get().isFinishing());
            }
        }
    }

    private void render(String name) throws Exception {
        try (var controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            if (name.equals("stitch")) {
                App.Companion.getInstance().getAppComponent().getMaterialLongRepository().setCaptureMode(CaptureMode.STITCH);
            }
            View root = controller.get().getWindow().getDecorView();
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1500, TimeUnit.MILLISECONDS);
            Bitmap bitmap = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(bitmap));
            File directory = new File(System.getProperty("screenshots.dir"));
            assertTrue(directory.isDirectory() || directory.mkdirs());
            try (FileOutputStream file = new FileOutputStream(new File(directory, "api35-" + name + ".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, file));
            }
        }
    }
}
