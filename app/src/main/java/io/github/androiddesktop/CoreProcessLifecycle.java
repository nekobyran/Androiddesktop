package io.github.androiddesktop;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Bounded child-process observation using the application's Android 24 API contract. */
final class CoreProcessLifecycle {
    private CoreProcessLifecycle() {}

    static boolean waitForExit(java.lang.Process process, long timeout, TimeUnit unit) throws InterruptedException {
        CountDownLatch ended = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                process.waitFor();
                ended.countDown();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, "Androiddesktop-child-exit");
        waiter.setDaemon(true);
        waiter.start();
        try {
            return ended.await(timeout, unit);
        } finally {
            waiter.interrupt();
        }
    }

    static boolean isRunning(java.lang.Process process) {
        try {
            process.exitValue();
            return false;
        } catch (IllegalThreadStateException running) {
            return true;
        }
    }
}
