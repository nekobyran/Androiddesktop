package cn.paperfly.workbench;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Flushes pending WindowManager focus transactions to InputDispatcher before injected touch
 * events are dispatched on a virtual display.
 */
final class LiveInputSync {
    private boolean resolved;
    private boolean unavailable;
    private Method syncWithFlag;
    private Method syncNoArg;

    synchronized boolean sync(Object windowManager) {
        if (windowManager == null || unavailable) return false;
        if (!resolved) resolve(windowManager.getClass());
        if (unavailable) return false;
        try {
            if (syncWithFlag != null) {
                syncWithFlag.invoke(windowManager, true);
                return true;
            }
            if (syncNoArg != null) {
                syncNoArg.invoke(windowManager);
                return true;
            }
            unavailable = true;
            return false;
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof SecurityException) {
                unavailable = true;
            }
            return false;
        } catch (ReflectiveOperationException | SecurityException | LinkageError error) {
            unavailable = true;
            return false;
        }
    }

    private void resolve(Class<?> type) {
        resolved = true;
        try {
            syncWithFlag = type.getMethod("syncInputTransactions", boolean.class);
            return;
        } catch (NoSuchMethodException ignored) {
            syncWithFlag = null;
        }
        try {
            syncNoArg = type.getMethod("syncInputTransactions");
        } catch (NoSuchMethodException ignored) {
            syncNoArg = null;
            unavailable = true;
        }
    }
}
