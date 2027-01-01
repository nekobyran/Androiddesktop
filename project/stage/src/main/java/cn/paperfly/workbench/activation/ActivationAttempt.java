package cn.paperfly.workbench.activation;

import java.util.concurrent.atomic.AtomicBoolean;

/** Local activation operations share one slot until their work has stopped. */
final class ActivationAttempt {
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    private ActivationAttempt() {}

    static boolean acquire() { return RUNNING.compareAndSet(false, true); }
    static void release() { RUNNING.set(false); }
}
