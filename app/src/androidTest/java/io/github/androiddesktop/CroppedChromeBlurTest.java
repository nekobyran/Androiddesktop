package io.github.androiddesktop;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import eightbitlab.com.blurview.BlurTarget;
import eightbitlab.com.blurview.BlurView;
import eightbitlab.com.blurview.CroppedBlurView;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** GPU fixture uses Java so signed tests do not require R8-eliminated Kotlin helpers. */
@RunWith(AndroidJUnit4.class)
public class CroppedChromeBlurTest {
    @Test public void croppedGpuBlurMatchesUpstreamAfterMovingAndResizing() throws Exception {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S);
        ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class);
        BlurView[] views = new BlurView[2];
        try {
            scenario.onActivity(activity -> {
                FrameLayout root = new FrameLayout(activity);
                BlurTarget target = new BlurTarget(activity);
                root.addView(target, new FrameLayout.LayoutParams(-1, -1));
                Bitmap image = Bitmap.createBitmap(960, 640, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(image);
                Paint paint = new Paint();
                for (int row = 0; row < 16; row++) for (int column = 0; column < 24; column++) {
                    paint.setColor(Color.rgb((column * 31) % 256, (row * 43) % 256, ((row + column) * 19) % 256));
                    canvas.drawRect(column * 40f, row * 40f, (column + 1) * 40f, (row + 1) * 40f, paint);
                }
                ImageView backdrop = new ImageView(activity);
                backdrop.setImageBitmap(image);
                backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
                target.addView(backdrop, new FrameLayout.LayoutParams(-1, -1));
                views[0] = new BlurView(activity);
                views[1] = new CroppedBlurView(activity);
                for (BlurView view : views) {
                    view.setupWith(target, 2f, false).setBlurRadius(8f).setOverlayColor(0x20303030);
                    FrameLayout.LayoutParams bounds = new FrameLayout.LayoutParams(320, 120);
                    bounds.leftMargin = 160;
                    bounds.topMargin = 200;
                    root.addView(view, bounds);
                    view.setVisibility(View.INVISIBLE);
                }
                activity.setContentView(root);
            });
            int[][] positions = {{160, 200, 320}, {310, 280, 260}, {80, 120, 360}, {0, 0, 300}};
            for (int[] bounds : positions) {
                int left = bounds[0], top = bounds[1], width = bounds[2];
                scenario.onActivity(activity -> {
                    for (BlurView view : views) {
                        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) view.getLayoutParams();
                        params.leftMargin = left;
                        params.topMargin = top;
                        params.width = width;
                        view.setLayoutParams(params);
                    }
                    views[1].setVisibility(View.INVISIBLE);
                    views[0].setVisibility(View.VISIBLE);
                });
                Thread.sleep(250);
                Bitmap expected = capture(scenario);
                scenario.onActivity(activity -> {
                    views[0].setVisibility(View.INVISIBLE);
                    views[1].setVisibility(View.VISIBLE);
                });
                Thread.sleep(250);
                Bitmap actual = capture(scenario);
                try {
                    int[] position = new int[2];
                    scenario.onActivity(activity -> views[1].getLocationInWindow(position));
                    int first = expected.getPixel(position[0] + 20, position[1] + 30);
                    int last = expected.getPixel(position[0] + width - 20, position[1] + 90);
                    assertTrue("Fixture must contain actual backdrop colors", difference(first, last) > 20);
                    long error = 0;
                    int samples = 0;
                    for (int y = 6; y < 114; y += 2) for (int x = 6; x < width - 6; x += 2) {
                        error += difference(expected.getPixel(position[0] + x, position[1] + y), actual.getPixel(position[0] + x, position[1] + y));
                        samples += 3;
                    }
                    double average = (double) error / samples;
                    assertTrue("GPU crop changed sampled backdrop at " + left + "," + top + " (" + width + " px): average channel error " + average, average < 3.0);
                    if (left == 0 && top == 0) {
                        File output = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getFilesDir(), "verification/cropped-chrome");
                        assertTrue(output.isDirectory() || output.mkdirs());
                        try (FileOutputStream stream = new FileOutputStream(new File(output, "expected.png"))) {
                            assertTrue(expected.compress(Bitmap.CompressFormat.PNG, 100, stream));
                        }
                        try (FileOutputStream stream = new FileOutputStream(new File(output, "actual.png"))) {
                            assertTrue(actual.compress(Bitmap.CompressFormat.PNG, 100, stream));
                        }
                    }
                } finally {
                    expected.recycle();
                    actual.recycle();
                }
            }
            scenario.onActivity(activity -> {
                views[1].setBlurEnabled(false);
                views[1].setBlurEnabled(true);
                views[1].setBlurAutoUpdate(false);
                views[1].setBlurAutoUpdate(true);
            });
            Bitmap finalFrame = capture(scenario);
            assertTrue(finalFrame.getWidth() > 0 && finalFrame.getHeight() > 0);
            finalFrame.recycle();
        } finally { scenario.close(); }
    }

    private static int difference(int first, int second) {
        return Math.abs(Color.red(first) - Color.red(second)) + Math.abs(Color.green(first) - Color.green(second)) + Math.abs(Color.blue(first) - Color.blue(second));
    }

    private static Bitmap capture(ActivityScenario<MainActivity> scenario) throws Exception {
        CountDownLatch completed = new CountDownLatch(1);
        AtomicInteger result = new AtomicInteger(-1);
        Bitmap[] frame = new Bitmap[1];
        scenario.onActivity(activity -> {
            frame[0] = Bitmap.createBitmap(activity.getWindow().getDecorView().getWidth(), activity.getWindow().getDecorView().getHeight(), Bitmap.Config.ARGB_8888);
            PixelCopy.request(activity.getWindow(), frame[0], status -> {
                result.set(status);
                completed.countDown();
            }, new Handler(Looper.getMainLooper()));
        });
        assertTrue("PixelCopy did not complete", completed.await(5, TimeUnit.SECONDS));
        assertEquals(PixelCopy.SUCCESS, result.get());
        return frame[0];
    }
}
