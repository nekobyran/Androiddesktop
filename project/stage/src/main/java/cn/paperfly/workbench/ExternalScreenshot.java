package cn.paperfly.workbench;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.provider.MediaStore;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.external.ExternalStagePresentation;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A single user-initiated copy of our own external Presentation, never the phone or a display ID. */
final class ExternalScreenshot extends ScreenshotRequest<Bitmap, Uri> {
    private static final String PROTECTED = "当前画面受保护，无法截图";
    private final ExternalStagePresentation source;
    private final StageExternalPresenter.Host host;
    private final Handler main;
    private final ExternalDisplayPolicy.ScreenshotSize size;
    private final Runnable finished;
    private final Window window;
    private final ContentResolver resolver;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable committed = this::onFrameCommitted;
    private final Runnable timeout = this::frameTimeout;
    private ViewTreeObserver observer;

    ExternalScreenshot(ExternalStagePresentation source, StageExternalPresenter.Host host,
            Handler main, ExternalDisplayPolicy.ScreenshotSize size, Runnable finished) {
        this.source = source;
        this.host = host;
        this.main = main;
        this.size = size;
        this.finished = finished;
        window = source.getWindow();
        resolver = source.getContext().getContentResolver();
    }

    private String blockedReason() {
        if (!host.isForeground() || !source.isShowing() || !source.getDisplay().isValid()
                || window == null || !window.getDecorView().isShown()) return UNAVAILABLE;
        if (source.isPrivacyCurtainEnabled() || host.hasProtectedContent()
                || (window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return PROTECTED;
        return null;
    }

    void start() {
        String reason = blockedReason();
        if (reason != null) {
            finish(reason);
            return;
        }
        View decor = window.getDecorView();
        if (!decor.isHardwareAccelerated() || decor.getWidth() <= 0 || decor.getHeight() <= 0) {
            finish(UNAVAILABLE);
            return;
        }
        prepareFrame();
        observer = decor.getViewTreeObserver();
        observer.registerFrameCommitCallback(committed);
        main.postDelayed(timeout, 1500);
        decor.invalidate();
    }

    private void onFrameCommitted() {
        if (!frameCommitted()) return; // A detached view can still have a posted commit callback.
        observer = null;
        main.removeCallbacks(timeout);
        String reason = blockedReason();
        if (reason != null) {
            finish(reason);
            return;
        }
        // Earlier Android versions can read pixels synchronously inside request().
        try {
            worker.execute(this::copy);
        } catch (RuntimeException | OutOfMemoryError failure) {
            finish(UNAVAILABLE);
        }
    }

    private void copy() {
        if (!copying()) {
            main.post(() -> finish(null));
            return;
        }
        Bitmap bitmap = null;
        try {
            bitmap = Bitmap.createBitmap(size.width(), size.height(), Bitmap.Config.ARGB_8888);
            Bitmap frame = bitmap;
            PixelCopy.request(window, frame, result -> onCopied(frame, result), main);
        } catch (RuntimeException | OutOfMemoryError failure) {
            if (bitmap != null) bitmap.recycle();
            main.post(() -> finish(UNAVAILABLE));
        }
    }

    private void onCopied(Bitmap frame, int result) {
        String error = copying() ? blockedReason() : UNAVAILABLE;
        if (error == null && result != PixelCopy.SUCCESS) error = UNAVAILABLE;
        copied(frame, error, worker, main::post);
    }

    @Override void recycle(Bitmap frame) {
        frame.recycle();
    }

    @Override Uri insertPending() {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, "Paperfly_" + System.currentTimeMillis() + ".png");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Screenshots");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        return resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
    }

    @Override boolean write(Uri image, Bitmap frame) throws IOException {
        try (OutputStream out = resolver.openOutputStream(image)) {
            return out != null && frame.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Override boolean publish(Uri image) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.IS_PENDING, 0);
        return resolver.update(image, values, null, null) == 1;
    }

    @Override void discard(Uri image) {
        resolver.delete(image, null, null);
    }

    @Override void setScreenshotFrame(boolean enabled) {
        host.setScreenshotFrame(enabled);
    }

    @Override void onFinished(String message) {
        if (observer != null && observer.isAlive()) observer.unregisterFrameCommitCallback(committed);
        observer = null;
        main.removeCallbacks(timeout);
        worker.shutdown();
        finished.run();
        if (message != null && host.isForeground()) host.notice(message);
    }
}
