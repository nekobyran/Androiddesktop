package cn.paperfly.workbench;

import java.util.concurrent.atomic.AtomicReference;

/**
 * One delivery, owned by the UI thread. The worker may claim it exactly once, immediately
 * before dispatch. Cancelling a claimed request silences its result, but cannot recall IPC.
 */
final class TransferDelivery {
    private enum Phase { WAITING, READY, DISPATCHED, CLOSED }
    private final AtomicReference<Phase> phase = new AtomicReference<>(Phase.WAITING);
    final TransferPolicy.DropTarget target;
    private int displayId = -1;

    TransferDelivery(TransferPolicy.DropTarget target) {
        this.target = target;
    }

    boolean matches(int instance, String windowId, String packageName, int userId, int display) {
        if (instance != target.instance || target.windowId == null || !target.windowId.equals(windowId)
                || !target.packageName.equals(packageName) || target.userId != userId) return false;
        int expected = displayId > 0 ? displayId : target.displayId;
        return expected <= 0 || display == expected;
    }

    boolean waiting() { return phase.get() == Phase.WAITING; }
    boolean active() { return phase.get() != Phase.CLOSED; }
    int displayId() { return displayId; }

    boolean ready(int display) {
        if (!waiting() || display <= 0 || (target.displayId > 0 && target.displayId != display)) return false;
        displayId = display;
        return phase.compareAndSet(Phase.WAITING, Phase.READY);
    }

    boolean claim() {
        return phase.compareAndSet(Phase.READY, Phase.DISPATCHED);
    }

    boolean close() {
        return phase.getAndSet(Phase.CLOSED) != Phase.CLOSED;
    }
}
