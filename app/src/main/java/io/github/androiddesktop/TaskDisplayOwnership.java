package io.github.androiddesktop;

import android.os.Binder;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.HashMap;

/**
 * Event-driven guard for tasks launched onto an owned VirtualDisplay. Only task ids registered via
 * {@link #own} are considered; other tasks are never touched. Events arrive through
 * {@code ITaskStackListener.onTaskDisplayChanged}/{@code onTaskRemoved}; no polling.
 */
final class TaskDisplayOwnership {
    interface Restorer {
        boolean isDisplayValid(int displayId);
        boolean restore(int taskId, int displayId);
        void onTaskRemoved(int displayId);
    }

    private static final String DESCRIPTOR = "android.app.ITaskStackListener";

    private final Restorer restorer;
    private final Map<Integer, Integer> owned = new HashMap<>();
    private final HandlerThread worker;
    private final Handler handler;
    private final Listener listener;
    private Object service;
    private Method unregister;

    private TaskDisplayOwnership(Restorer restorer, int txDisplayChanged, int txTaskRemoved) {
        this.restorer = restorer;
        this.worker = new HandlerThread("Androiddesktop-task-ownership");
        this.worker.start();
        this.handler = new Handler(worker.getLooper());
        this.listener = new Listener(txDisplayChanged, txTaskRemoved);
    }

    static TaskDisplayOwnership install(Object service, Restorer restorer) throws Exception {
        final Class<?> stub = Class.forName("android.app.ITaskStackListener$Stub");
        final TaskDisplayOwnership ownership = new TaskDisplayOwnership(restorer,
                transaction(stub, "TRANSACTION_onTaskDisplayChanged"),
                transaction(stub, "TRANSACTION_onTaskRemoved"));
        final Class<?> listenerType = Class.forName("android.app.ITaskStackListener");
        final Object proxy = Proxy.newProxyInstance(
                listenerType.getClassLoader(), new Class<?>[]{listenerType}, ownership.listener);
        ownership.listener.attachInterface((android.os.IInterface) proxy, DESCRIPTOR);
        ownership.service = service;
        ownership.listener.proxy = proxy;
        try {
        try {
            service.getClass().getMethod("registerTaskStackListener", listenerType).invoke(service, proxy);
        } catch (ReflectiveOperationException error) {
            ownership.worker.quitSafely();
            throw error;
        }
        } catch (Exception error) {
            ownership.close();
            throw error;
        } catch (Error error) {
            ownership.close();
            throw error;
        }
        ownership.unregister = service.getClass().getMethod("unregisterTaskStackListener", listenerType);
        return ownership;
    }

    private static int transaction(Class<?> stub, String name) throws Exception {
        final Field field = stub.getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(null);
    }

    void own(int taskId, int displayId) {
        synchronized (owned) { owned.put(taskId, displayId); }
    }

    void forget(int taskId) {
        synchronized (owned) { owned.remove(taskId); }
    }

    private void removed(int taskId) {
        final Integer display;
        synchronized (owned) { display = owned.remove(taskId); }
        if (display != null) handler.post(() -> restorer.onTaskRemoved(display));
    }

    void forgetDisplay(int displayId) {
        synchronized (owned) { owned.values().removeIf(id -> id == displayId); }
    }

    void close() {
        final Object proxy = listener.proxy;
        final Object target = service;
        final Method method = unregister;
        service = null;
        if (proxy != null && target != null && method != null) {
            try { method.invoke(target, proxy); }
            catch (ReflectiveOperationException error) { System.err.println("task-listener-close " + error); }
        }
        listener.proxy = null;
        synchronized (owned) { owned.clear(); }
        worker.quitSafely();
    }

    private void displayChanged(int taskId, int newDisplayId) {
        final Integer expected;
        synchronized (owned) { expected = owned.get(taskId); }
        if (expected == null || newDisplayId < 0 || expected == newDisplayId) return;
        handler.post(() -> restore(taskId, expected));
    }

    private void restore(int taskId, int expected) {
        synchronized (owned) {
            if (!Integer.valueOf(expected).equals(owned.get(taskId))) return;
            if (!restorer.isDisplayValid(expected) || !restorer.restore(taskId, expected)) {
                owned.remove(taskId);
            }
        }
    }

    private final class Listener extends Binder implements InvocationHandler {
        private final int txDisplayChanged;
        private final int txTaskRemoved;
        volatile Object proxy;

        Listener(int txDisplayChanged, int txTaskRemoved) {
            this.txDisplayChanged = txDisplayChanged;
            this.txTaskRemoved = txTaskRemoved;
        }

        @Override
        public Object invoke(Object target, Method method, Object[] args) {
            switch (method.getName()) {
                case "asBinder": return this;
                case "onTaskDisplayChanged":
                    displayChanged((Integer) args[0], (Integer) args[1]);
                    return null;
                case "onTaskRemoved":
                    removed((Integer) args[0]);
                    return null;
                case "hashCode": return System.identityHashCode(target);
                case "equals": return target == args[0];
                case "toString": return "TaskDisplayOwnership.listener";
                default: return null;
            }
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == txDisplayChanged) {
                data.enforceInterface(DESCRIPTOR);
                displayChanged(data.readInt(), data.readInt());
                return true;
            }
            if (code == txTaskRemoved) {
                data.enforceInterface(DESCRIPTOR);
                removed(data.readInt());
                return true;
            }
            if (code == INTERFACE_TRANSACTION || code == DUMP_TRANSACTION) {
                return super.onTransact(code, data, reply, flags);
            }
            // This listener intentionally subscribes only to display changes and task removal.
            if (code >= IBinder.FIRST_CALL_TRANSACTION) return true;
            return super.onTransact(code, data, reply, flags);
        }
    }
}
