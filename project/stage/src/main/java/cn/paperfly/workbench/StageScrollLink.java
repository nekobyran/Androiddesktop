package cn.paperfly.workbench;

import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One opt-in pair of live window instances. Never persists a display or pairs a replacement. */
final class StageScrollLink<T extends StageScrollLink.Endpoint> {
    static final int HIGHLIGHT = 0xff62ebcd;
    enum Support { AVAILABLE, REACTIVATE, IME_UNKNOWN }
    interface Sender {
        void send(IWorkbenchService remote, int display, MotionEvent event, IBinder session) throws RemoteException;
    }
    static final Sender DIRECT = IWorkbenchService::liveTouch;

    interface Endpoint {
        int scrollDisplay();
        int scrollSlop();
        void routeTouch(Sender sender);
        void cancelTouch();
    }

    private final Executor worker, main;
    private final Runnable changed;
    private final Consumer<String> notice;
    private T first, second;
    private int generation;
    private PairSync mode = PairSync.OFF;

    StageScrollLink(Executor worker, Executor main, Runnable changed, Consumer<String> notice) {
        this.worker = worker;
        this.main = main;
        this.changed = changed;
        this.notice = notice;
    }

    T first() { return first; }
    T second() { return second; }
    boolean contains(T window) { return window != null && (window == first || window == second); }
    boolean matches(T a, T b) { return a != b && contains(a) && contains(b); }

    PairSync mode(T a, T b) { return matches(a, b) ? mode : PairSync.OFF; }

    void clear() {
        generation++;
        if (first == null) return;
        first.cancelTouch();
        second.cancelTouch();
        first.routeTouch(DIRECT);
        second.routeTouch(DIRECT);
        first = second = null;
        mode = PairSync.OFF;
        changed.run();
    }

    void toggle(T a, T b, PairSync action, Supplier<Support> capability, BooleanSupplier eligible) {
        PairSync current = mode(a, b);
        PairSync next = current.toggle(action);
        String label = action == PairSync.TAP ? "同步点击" : "同步滑动";
        if (current == action || current == PairSync.BOTH) {
            // Disabling never waits for another capability check or a ready window.
            clear();
            if (next != PairSync.OFF) connect(a, b, next, eligible);
            notice.accept("已关闭" + label);
            return;
        }
        if (a == null || b == null || a == b || a.scrollDisplay() <= 0 || b.scrollDisplay() <= 0
                || a.scrollDisplay() == b.scrollDisplay() || !eligible.getAsBoolean()) {
            notice.accept("请等待两个窗口都可操作后重试");
            return;
        }
        int left = a.scrollDisplay(), right = b.scrollDisplay();
        int request = ++generation;
        // An older USB helper silently ignores unknown oneway calls. Keep the default input
        // route until the current session explicitly confirms support, off the UI thread.
        worker.execute(() -> {
            Support support = capability.get();
            main.execute(() -> {
                if (request != generation || a.scrollDisplay() != left || b.scrollDisplay() != right
                        || !eligible.getAsBoolean()) return;
                if (support != Support.AVAILABLE) {
                    notice.accept(support == Support.IME_UNKNOWN ? "无法识别软键盘状态，暂不支持同步点击"
                            : "请重新激活工作台后再开启" + label);
                    return;
                }
                clear();
                connect(a, b, next, eligible);
                notice.accept(action == PairSync.TAP ? "已开启同步点击，键盘显示时暂停点击同步"
                        : "已开启上下同步滑动，双指可单独调整");
            });
        });
    }

    private void connect(T a, T b, PairSync selection, BooleanSupplier eligible) {
        a.cancelTouch();
        b.cancelTouch();
        first = a;
        second = b;
        mode = selection;
        a.routeTouch(new Route(a, b, selection, eligible));
        b.routeTouch(new Route(b, a, selection, eligible));
        changed.run();
    }

    static Support supportsLink(IWorkbenchService remote, IBinder session, PairSync action) {
        try {
            Bundle windows = remote.liveStageWindows(session);
            if (windows == null || !windows.getBoolean("sessionActive") || !windows.getBoolean("linkedScroll")) {
                return Support.REACTIVATE;
            }
            if (action == PairSync.TAP) {
                if (!windows.containsKey("linkedTap")) return Support.REACTIVATE;
                if (!windows.getBoolean("linkedTap")) return Support.IME_UNKNOWN;
            }
            return Support.AVAILABLE;
        } catch (RemoteException | RuntimeException failure) {
            return Support.REACTIVATE;
        }
    }

    private static final class Route implements Sender {
        final Endpoint source, peer;
        final int from, to;
        final BooleanSupplier eligible;
        final PairSync mode;
        private boolean linked, tapCandidate;
        private float startX, startY;
        private int slop;

        Route(Endpoint source, Endpoint peer, PairSync mode, BooleanSupplier eligible) {
            this.source = source;
            this.peer = peer;
            this.from = source.scrollDisplay();
            this.to = peer.scrollDisplay();
            this.mode = mode;
            this.eligible = eligible;
        }

        @Override public void send(IWorkbenchService remote, int display, MotionEvent event, IBinder session)
                throws RemoteException {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                linked = display == from && peer.scrollDisplay() == to && eligible.getAsBoolean()
                        && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                        && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
                if (linked) {
                    slop = source.scrollSlop();
                    tapCandidate = mode.tap;
                    startX = event.getX();
                    startY = event.getY();
                }
            }
            boolean mirror = linked;
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) linked = false;
            if (!mirror) {
                remote.liveTouch(display, event, session);
            } else if (!mode.tap) {
                remote.liveLinkedTouch(display, to, slop, event, session);
            } else {
                // A coalesced MOVE may have left the tap radius and returned before UP.
                if (tapCandidate) {
                    tapCandidate = event.getPointerCount() == 1 && (action == MotionEvent.ACTION_DOWN
                            || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)
                            && withinSlop(event.getX(), event.getY());
                    for (int i = 0; tapCandidate && i < event.getHistorySize(); i++) {
                        tapCandidate = withinSlop(event.getHistoricalX(i), event.getHistoricalY(i));
                    }
                    if (action == MotionEvent.ACTION_UP && tapCandidate) tapCandidate = eligible.getAsBoolean();
                }
                remote.livePairedTouch(display, to, slop, mode.scroll, tapCandidate, event, session);
            }
        }

        private boolean withinSlop(float x, float y) {
            return SyncScrollPolicy.withinSlop(x - startX, y - startY, slop);
        }
    }
}
