package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.view.View;
import android.view.ViewTreeObserver;

import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * A normal virtual display can project letterboxed frames while its apps relayout.
 * Prepare a bounded preview off the UI thread and let the host draw it before the
 * display changes. Dispatch remaining panes in order on a new request, but discard
 * unsent changes when the host goes away.
 */
final class HyperResizeGate {
    private static final int MAX_EDGE = 960;
    private static final int MAX_PANES = 3;
    private static final int TIMEOUT_MS = 350;
    private final Handler main;
    private final Executor worker;
    private volatile Batch pending;

    HyperResizeGate(Handler main, Executor worker) {
        this.main = main;
        this.worker = worker;
    }

    // A freshly shown opaque veil needs the same frame-commit ordering as a
    // captured preview, but no pixel copy. Share the existing timeout and rollback.
    void waitForPreviewFrame() {
        if (pending == null) pending = new Batch();
    }

    void capture(SurfaceTexture texture, int width, int height, Consumer<Bitmap> show) {
        waitForPreviewFrame();
        Batch batch = pending;
        if (batch.remaining >= MAX_PANES) return;
        batch.remaining++;
        worker.execute(() -> {
            if (pending != batch) return;
            StageFrameCopy.copy(texture, width, height, MAX_EDGE, main, image -> {
                if (pending != batch) {
                    if (image != null) image.recycle();
                    return;
                }
                if (image != null) show.accept(image);
                if (--batch.remaining == 0) batch.afterDraw();
            });
        });
    }

    // Dispatch on the UI thread so the caller can set buffer sizes immediately
    // before enqueueing the service work, even when a capture delayed this batch.
    void submit(View scene, Runnable dispatch, Runnable rollback) {
        if (pending == null) {
            dispatch.run();
            return;
        }
        pending.scene = scene;
        pending.dispatch = dispatch;
        pending.rollback = rollback;
        main.postDelayed(pending, TIMEOUT_MS);
        if (pending.remaining == 0) pending.afterDraw();
    }

    void flush() {
        if (pending != null) pending.run();
    }

    void cancel() {
        Batch batch = pending;
        if (batch == null) return;
        batch.detach();
        batch.rollback.run();
    }

    private final class Batch implements Runnable {
        int remaining;
        Runnable dispatch, rollback;
        View scene;
        ViewTreeObserver observer;

        void afterDraw() {
            if (!scene.isShown() || !scene.isHardwareAccelerated()) {
                run();
                return;
            }
            observer = scene.getViewTreeObserver();
            observer.registerFrameCommitCallback(this);
            scene.invalidate();
        }

        @Override public void run() {
            if (pending != this) return;
            detach();
            dispatch.run();
        }

        void detach() {
            pending = null;
            if (observer != null && observer.isAlive()) observer.unregisterFrameCommitCallback(this);
            main.removeCallbacks(this);
        }
    }
}
