package cn.paperfly.workbench;

import android.view.InputDevice;
import android.view.MotionEvent;

/** Runs under the window engine lock, on the same queue as the real touch. */
final class LiveScrollMirror {
    interface Output {
        boolean keyboardsHidden(int source, int peer);
        boolean send(int display, MotionEvent event) throws Exception;
        void cancel(int display, long downTime);
        void finish(int source, int peer);
    }

    private final Output output;
    private final SyncScrollPolicy policy = new SyncScrollPolicy();
    private final MotionEvent.PointerProperties[] pointers = {new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
    private int source = -1, peer = -1;
    private long peerDown = -1;
    private boolean pendingTap;

    LiveScrollMirror(Output output) {
        this.output = output;
        pointers[0].id = 0;
        pointers[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        coords[0].size = 1;
    }

    boolean involves(int id) { return id == source || id == peer; }
    boolean matches(int source, int peer) { return this.source == source && this.peer == peer; }
    boolean leavingSource(int display) { return source > 0 && display != source; }

    void begin(int source, int peer, MotionEvent event, int width, int height, int peerWidth, int peerHeight,
               int slop, int density, int peerDensity, boolean scroll, boolean tap) {
        if (!singleFinger(event)) return;
        this.source = source;
        this.peer = peer;
        // Account for a narrow pane's lower density. The receiving app must pass its own slop too.
        policy.begin(event.getDownTime(), event.getX(), event.getY(), width, height, peerWidth, peerHeight,
                Math.max(slop, density / 20f), Math.max(1, peerDensity / 16f),
                scroll, tap && output.keyboardsHidden(source, peer));
    }

    void accept(MotionEvent event, boolean tapCandidate) throws Exception {
        long time = event.getEventTime();
        SyncScrollPolicy.Step step = policy.sample(event.getActionMasked(), event.getDownTime(), time,
                event.getX(), event.getY(), singleFinger(event), tapCandidate);
        switch (step) {
            case TAP:
                pendingTap = true;
                break;
            case START:
                // Dispatch both before another queue entry can run. A dropped MOVE must never leave
                // the peer with a standalone DOWN/UP, and a late start must not create a long press.
                peerDown = Math.max(event.getDownTime(), time - 16);
                if (!emit(MotionEvent.ACTION_DOWN, peerDown, policy.startY())) {
                    // Ownership was refused. Never cancel a different, already-active pointer.
                    peerDown = -1;
                    cancel();
                } else if (!emit(MotionEvent.ACTION_MOVE, time, policy.y())) finish(false);
                break;
            case MOVE:
                if (!emit(MotionEvent.ACTION_MOVE, time, policy.y())) finish(false);
                break;
            case UP:
                finish(emit(MotionEvent.ACTION_UP, time, policy.y()));
                break;
            case CANCEL:
                finish(false);
                break;
            case NONE:
                if (event.getActionMasked() != MotionEvent.ACTION_MOVE) cancel();
                break;
        }
    }

    boolean pendingTap() { return pendingTap; }

    boolean commitTap(long time) throws Exception {
        if (!pendingTap || !output.keyboardsHidden(source, peer)) {
            cancel();
            return false;
        }
        // No synthetic finger is held while waiting for the user's UP or the local IME.
        peerDown = time;
        if (!emit(MotionEvent.ACTION_DOWN, time, policy.startY())) {
            peerDown = -1;
            cancel();
            return false;
        }
        boolean sent = emit(MotionEvent.ACTION_UP, time, policy.startY());
        if (sent) peerDown = -1;
        cancel();
        return true;
    }

    void finish(boolean upInjected) {
        int from = source, to = peer;
        boolean sent = peerDown >= 0;
        if (upInjected) peerDown = -1;
        cancel();
        if (sent) output.finish(from, to);
    }

    void cancel() {
        pendingTap = false;
        policy.cancel();
        if (peerDown >= 0) output.cancel(peer, peerDown);
        source = peer = -1;
        peerDown = -1;
    }

    private boolean emit(int action, long time, float y) throws Exception {
        coords[0].x = policy.startX();
        coords[0].y = y;
        coords[0].pressure = action == MotionEvent.ACTION_UP ? 0 : 1;
        MotionEvent event = MotionEvent.obtain(peerDown, time, action, 1, pointers, coords,
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { return output.send(peer, event); }
        finally { event.recycle(); }
    }

    private static boolean singleFinger(MotionEvent event) {
        return event.getPointerCount() == 1 && event.getPointerId(0) == 0
                && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
    }
}
