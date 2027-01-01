package cn.paperfly.workbench;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Single use. The UI can cancel queued work, but only the copy completion may free in-flight data. */
abstract class PreviewCopy<S, B> implements Runnable {
    private final AtomicReference<S> queued = new AtomicReference<>();
    private volatile boolean cancelled;

    abstract B allocate();
    abstract void request(S source, B image, Consumer<Boolean> onComplete);
    abstract void release(S source);
    abstract void recycle(B image);
    abstract void deliver(B image);

    final void submit(Executor worker, S source) {
        queued.set(source);
        try {
            worker.execute(this);
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            cancel();
        }
    }

    final void cancel() {
        cancelled = true;
        S source = queued.getAndSet(null);
        if (source != null) release(source);
    }

    @Override public final void run() {
        S source = queued.getAndSet(null);
        if (source == null) return;
        B allocated = null;
        try {
            if (!cancelled) {
                B image = allocated = allocate();
                if (!cancelled) {
                    // Completion and cancellation run on the UI thread. A rejected request
                    // throws before it takes ownership and will never signal completion.
                    request(source, image, success -> {
                        release(source);
                        if (success && !cancelled) deliver(image);
                        else recycle(image);
                    });
                    return;
                }
            }
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            // The regular last-frame capture remains available at the pause boundary.
        }
        release(source);
        if (allocated != null) recycle(allocated);
    }
}
