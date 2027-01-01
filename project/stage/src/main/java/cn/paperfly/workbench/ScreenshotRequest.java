package cn.paperfly.workbench;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

/** One external screenshot. The UI owns each transition except SAVING → SAVED. */
abstract class ScreenshotRequest<Frame, Image> {
    static final String UNAVAILABLE = "外屏画面暂不可用，请稍后重试";
    static final String SAVED = "外屏截图已保存到本机相册 · Screenshots";
    static final String SAVE_FAILED = "截图保存失败，请检查本机存储空间";
    private enum Phase { WAITING, COPYING, SAVING, SAVED, CANCELLED, DONE }
    private final AtomicReference<Phase> phase = new AtomicReference<>(Phase.WAITING);
    private boolean drawingTextures;

    abstract void setScreenshotFrame(boolean enabled);
    abstract void onFinished(String message);

    final void prepareFrame() {
        drawingTextures = true;
        setScreenshotFrame(true);
    }

    final void frameTimeout() {
        if (phase.get() == Phase.WAITING) finish(UNAVAILABLE);
    }

    final boolean frameCommitted() {
        return phase.compareAndSet(Phase.WAITING, Phase.COPYING);
    }

    final boolean copying() {
        return phase.get() == Phase.COPYING;
    }

    abstract void recycle(Frame frame);

    final void copied(Frame frame, String error, Executor worker, Executor main) {
        restoreMirrors();
        if (error != null || !phase.compareAndSet(Phase.COPYING, Phase.SAVING)) {
            recycle(frame);
            finish(error);
            return;
        }
        try {
            worker.execute(() -> {
                boolean saved = false;
                try {
                    saved = save(frame);
                } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                    // save() discards the incomplete row before reporting failure.
                } finally {
                    recycle(frame);
                }
                String message = saved ? SAVED : SAVE_FAILED;
                main.execute(() -> finish(message));
            });
        } catch (RuntimeException | OutOfMemoryError failure) {
            recycle(frame);
            finish(SAVE_FAILED);
        }
    }

    abstract Image insertPending();
    abstract boolean write(Image image, Frame frame) throws IOException;
    abstract boolean publish(Image image);
    abstract void discard(Image image);

    /** Worker only. Never hold a lock across storage calls or make the UI wait for the provider. */
    private boolean save(Frame frame) throws IOException {
        if (phase.get() != Phase.SAVING) return false;
        Image image = insertPending();
        if (image == null) return false;
        boolean saved = false;
        try {
            if (phase.get() != Phase.SAVING || !write(image, frame)) return false;
            if (phase.get() != Phase.SAVING) return false;
            // If cancellation won while publish was in progress, remove even a newly visible row.
            saved = publish(image) && phase.compareAndSet(Phase.SAVING, Phase.SAVED);
            return saved;
        } finally {
            if (!saved) discard(image);
        }
    }

    final void cancel() {
        Phase current = phase.get();
        if (current != Phase.WAITING && current != Phase.COPYING && current != Phase.SAVING) return;
        if (!phase.compareAndSet(current, Phase.CANCELLED)) return; // Already saved.
        restoreMirrors();
        // A submitted copy or save still owns its bitmap until its completion callback.
        if (current == Phase.WAITING) finish(null);
    }

    private void restoreMirrors() {
        if (!drawingTextures) return;
        drawingTextures = false;
        setScreenshotFrame(false);
    }

    final void finish(String message) {
        Phase previous = phase.getAndSet(Phase.DONE);
        if (previous == Phase.DONE) return;
        restoreMirrors();
        onFinished(previous == Phase.CANCELLED ? null : message);
    }
}
