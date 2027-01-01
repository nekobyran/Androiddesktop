package cn.paperfly.workbench;

/**
 * Coordinates injected system keys without holding the engine's input monitor across
 * blocking key completion or post-Back settle waits, and skips root-exit polling altogether
 * when Back only dismisses a visible soft keyboard.
 */
final class LiveKeyCoordinator {
    interface Backend {
        boolean prepare(boolean isBackKey) throws Exception;
        boolean imeWasVisible();
        void injectKey(boolean waitForFinish) throws Exception;
        void waitForRootExit() throws Exception;
        boolean isDisplayOccupied() throws Exception;
        boolean restoreRootIfStillEmpty() throws Exception;
    }

    private LiveKeyCoordinator() {}

    static boolean run(boolean isBackKey, Backend backend) throws Exception {
        if (backend == null || !backend.prepare(isBackKey)) return false;
        boolean dismissingIme = isBackKey && backend.imeWasVisible();
        backend.injectKey(isBackKey && !dismissingIme);
        if (!isBackKey || dismissingIme) return true;
        backend.waitForRootExit();
        if (backend.isDisplayOccupied()) return true;
        return backend.restoreRootIfStillEmpty();
    }
}
