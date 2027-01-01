package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;

/**
 * Minimal service-side {@code ITaskStackListener} that watches only {@code onTaskRemoved} for the
 * active Stage host task. Registered only while a session owns a bound host task and unregistered
 * as soon as the session detaches, so idle overhead is zero and unrelated task events do no work.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class HostTaskRemovalWatcher extends Binder {
    private static final String TAG = "WorkbenchLive";
    private static final String DESCRIPTOR = "android.app.ITaskStackListener";
    static final int MAX_TRANSIENT_REGISTRATION_ATTEMPTS = 3;

    interface Listener {
        void onHostTaskRemoved(Object sessionToken, int hostTaskId);
    }

    interface RegistrationHandle {
        int removeTransactionCode();
        void unregister() throws Throwable;
    }

    interface Registrar {
        RegistrationHandle register(HostTaskRemovalWatcher watcher) throws Throwable;
    }

    interface Logger {
        void info(String message);
        void warn(String message, Throwable error);
    }

    private static final Logger ANDROID_LOGGER = new Logger() {
        @Override public void info(String message) { Log.i(TAG, message); }
        @Override public void warn(String message, Throwable error) { Log.w(TAG, message, error); }
    };

    private static final Registrar ANDROID_REGISTRAR = watcher -> {
        long identity = Binder.clearCallingIdentity();
        try {
            Class<?> listenerType = Class.forName(DESCRIPTOR);
            Class<?> stubType = Class.forName(DESCRIPTOR + "$Stub");
            int code = readTransactionCode(stubType, "TRANSACTION_onTaskRemoved");
            if (code <= 0) {
                throw new NoSuchFieldException("TRANSACTION_onTaskRemoved unavailable");
            }
            Object endpoint = stubType.getMethod("asInterface", IBinder.class).invoke(null, watcher);
            Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            manager.getClass().getMethod("registerTaskStackListener", listenerType).invoke(manager, endpoint);
            return new RegistrationHandle() {
                @Override public int removeTransactionCode() { return code; }
                @Override public void unregister() throws Throwable {
                    long clearId = Binder.clearCallingIdentity();
                    try {
                        manager.getClass().getMethod("unregisterTaskStackListener", listenerType)
                                .invoke(manager, endpoint);
                    } finally {
                        Binder.restoreCallingIdentity(clearId);
                    }
                }
            };
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    };

    private static final class Target {
        final Object session;
        final int hostTaskId;

        Target(Object session, int hostTaskId) {
            this.session = session;
            this.hostTaskId = hostTaskId;
        }
    }

    private final Listener listener;
    private final Registrar registrar;
    private final Logger logger;
    private volatile Target target;
    private volatile int txTaskRemoved = -1;
    private RegistrationHandle activeHandle;
    private boolean permanentlyUnavailable;
    private int transientRegistrationFailures;

    HostTaskRemovalWatcher(Listener listener) {
        this(listener, ANDROID_REGISTRAR, ANDROID_LOGGER);
    }

    HostTaskRemovalWatcher(Listener listener, Registrar registrar, Logger logger) {
        this.listener = listener;
        this.registrar = registrar;
        this.logger = logger;
    }

    /**
     * Ensures {@code (sessionToken, hostTaskId)} is watched.
     *
     * @return {@code true} when a watch transitions to armed for this target (caller should perform
     *         a single post-registration presence check to close any pre-registration race).
     */
    synchronized boolean watch(Object sessionToken, int hostTaskId) {
        if (sessionToken == null || hostTaskId < 0) {
            clear();
            return false;
        }
        Target previous = target;
        boolean sameTarget = previous != null
                && previous.session == sessionToken
                && previous.hostTaskId == hostTaskId;
        if (!sameTarget) {
            target = new Target(sessionToken, hostTaskId);
            transientRegistrationFailures = 0;
        }
        boolean wasRegistered = activeHandle != null;
        boolean registered = ensureRegistered();
        return registered && (!wasRegistered || !sameTarget);
    }

    synchronized void clear() {
        target = null;
        transientRegistrationFailures = 0;
        RegistrationHandle handle = activeHandle;
        if (handle == null) return;
        try {
            handle.unregister();
            activeHandle = null;
        } catch (Throwable error) {
            // Keep activeHandle tracked so a subsequent watch() reuses it instead of registering a duplicate.
            logger.warn("Unable to unregister HostTaskRemovalWatcher", unwrap(error));
        }
    }

    synchronized boolean isRegistered() {
        return activeHandle != null;
    }

    synchronized boolean isPermanentlyUnavailable() {
        return permanentlyUnavailable;
    }

    private boolean ensureRegistered() {
        if (activeHandle != null) return true;
        if (permanentlyUnavailable || transientRegistrationFailures >= MAX_TRANSIENT_REGISTRATION_ATTEMPTS) {
            return false;
        }
        try {
            RegistrationHandle handle = registrar.register(this);
            int code = handle == null ? -1 : handle.removeTransactionCode();
            if (handle == null || code <= 0) {
                permanentlyUnavailable = true;
                logger.warn("HostTaskRemovalWatcher unavailable: invalid registration handle", null);
                return false;
            }
            txTaskRemoved = code;
            activeHandle = handle;
            transientRegistrationFailures = 0;
            logger.info("Registered HostTaskRemovalWatcher (removeTx=" + code + ")");
            return true;
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
            if (isPermanentFailure(cause)) {
                permanentlyUnavailable = true;
                logger.warn("HostTaskRemovalWatcher permanently unavailable", cause);
            } else {
                transientRegistrationFailures++;
                logger.warn("Transient failure registering HostTaskRemovalWatcher (attempt="
                        + transientRegistrationFailures + "/" + MAX_TRANSIENT_REGISTRATION_ATTEMPTS + ")", cause);
            }
            return false;
        }
    }

    static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof InvocationTargetException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    static boolean isPermanentFailure(Throwable cause) {
        return cause instanceof ClassNotFoundException
                || cause instanceof NoSuchMethodException
                || cause instanceof NoSuchFieldException
                || cause instanceof IllegalAccessException
                || cause instanceof SecurityException
                || cause instanceof LinkageError;
    }

    void dispatchTaskRemoved(int taskId) {
        Target current = target;
        if (current != null && taskId == current.hostTaskId) {
            listener.onHostTaskRemoved(current.session, current.hostTaskId);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) reply.writeString(DESCRIPTOR);
            return true;
        }
        int removeCode = txTaskRemoved;
        if (code == removeCode && removeCode > 0) {
            if (target != null) {
                try {
                    data.enforceInterface(DESCRIPTOR);
                    dispatchTaskRemoved(data.readInt());
                } catch (Throwable ignored) {
                }
            }
            return true;
        }
        if (code >= FIRST_CALL_TRANSACTION && code <= LAST_CALL_TRANSACTION) {
            // Ignore all other oneway ITaskStackListener callbacks with zero allocations.
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    private static int readTransactionCode(Class<?> stubType, String fieldName) {
        try {
            Field field = stubType.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(null);
        } catch (ReflectiveOperationException unavailable) {
            return -1;
        }
    }
}
