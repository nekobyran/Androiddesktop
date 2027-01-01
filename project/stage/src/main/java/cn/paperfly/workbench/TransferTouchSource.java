package cn.paperfly.workbench;

import cn.paperfly.workbench.model.DeepPressDragConfig;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** Per-touch drag policy and ownership of the one withheld second DOWN. */
final class TransferTouchSource<E> {
    enum NativeDrag { IGNORE, SINGLE, WAIT_FOR_SECOND, CAPTURE }

    private final Consumer<E> recycle;
    private E deferred;
    private String window;
    private int display = -1;
    private boolean pairRequired, probeEnabled;

    TransferTouchSource(Consumer<E> recycle) {
        this.recycle = recycle;
    }

    void reset() {
        pairRequired = probeEnabled = false;
        clearDeferred();
    }

    void begin(DeepPressDragConfig config, boolean localFinger, boolean scrollLinked) {
        begin(config, localFinger, scrollLinked, false);
    }

    void begin(DeepPressDragConfig config, boolean localFinger, boolean scrollLinked, boolean preserveSingle) {
        // Linked windows allow native file drags but reserve ordinary two-finger motion
        // for independent scrolling. Never run the content probe in those windows.
        pairRequired = localFinger && config.twoFingerDrag;
        probeEnabled = !scrollLinked && config.enabled && (!preserveSingle || pairRequired);
    }

    boolean pairRequired() { return pairRequired; }
    boolean probeEnabled() { return probeEnabled; }

    void defer(String windowId, int displayId, E secondDown) {
        window = windowId;
        display = displayId;
        deferred = secondDown;
    }

    NativeDrag nativeDrag(String windowId, int displayId) {
        if (deferred != null) {
            return display == displayId && owns(windowId) ? NativeDrag.CAPTURE : NativeDrag.IGNORE;
        }
        return pairRequired ? NativeDrag.WAIT_FOR_SECOND : NativeDrag.SINGLE;
    }

    boolean owns(String windowId) { return window != null && window.equals(windowId); }

    boolean replay(int activeDisplay, Predicate<E> downstream) {
        if (deferred == null || display != activeDisplay) return false;
        E second = take();
        try { downstream.test(second); } finally { recycle.accept(second); }
        return true;
    }

    void cancel(TransferSceneAdapter adapter) {
        if (deferred != null) {
            adapter.cancelSourceTouch(window, display);
            clearDeferred();
        }
    }

    void clearDeferred() {
        if (deferred != null) recycle.accept(take());
    }

    private E take() {
        E event = deferred;
        deferred = null;
        window = null;
        display = -1;
        return event;
    }
}
