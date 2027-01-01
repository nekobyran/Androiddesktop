package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Service-side lightweight {@code ITaskStackListener} that records runtime orientation changes
 * per task without polling, and forwards external activation signals for tracked workbench tasks.
 */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveTaskOrientationWatcher extends Binder {
    private static final String TAG = "WorkbenchLive";
    private static final String DESCRIPTOR = "android.app.ITaskStackListener";

    interface TaskActivationListener {
        void onTaskActivation(int taskId, int reportedDisplayId,
                              ExternalTaskActivationPolicy.EventKind kind);
    }

    static final class Record {
        final int orientation;
        final long sequence;
        final boolean fromTaskLevel;

        Record(int orientation, long sequence, boolean fromTaskLevel) {
            this.orientation = orientation;
            this.sequence = sequence;
            this.fromTaskLevel = fromTaskLevel;
        }
    }

    private final Map<Integer, Record> taskOrientations = new ConcurrentHashMap<>();
    private final Set<Integer> trackedTaskIds = ConcurrentHashMap.newKeySet();
    private final AtomicLong sequence = new AtomicLong();
    private volatile TaskActivationListener activationListener;
    private volatile Field runningTaskDisplayIdField;
    private volatile boolean runningTaskDisplayIdResolved;
    private int txActivityOrientationChanged = -1;
    private int txTaskOrientationChanged = -1;
    private int txTaskRemoved = -1;
    private int txTaskDisplayChanged = -1;
    private int txTaskMovedToFront = -1;
    private int txActivityRestartAttempt = -1;
    private Object registeredManager;
    private Object registeredEndpoint;
    private boolean registrationAttempted;

    void setActivationListener(TaskActivationListener listener) {
        activationListener = listener;
    }

    void trackTask(int previousTaskId, int newTaskId) {
        if (previousTaskId >= 0 && previousTaskId != newTaskId) {
            trackedTaskIds.remove(previousTaskId);
        }
        if (newTaskId >= 0) {
            trackedTaskIds.add(newTaskId);
        }
    }

    void clearTrackedTasks() {
        trackedTaskIds.clear();
    }

    synchronized void ensureRegistered() {
        if (registeredEndpoint != null || registrationAttempted) return;
        registrationAttempted = true;
        try {
            Class<?> listenerType = Class.forName(DESCRIPTOR);
            Class<?> stubType = Class.forName(DESCRIPTOR + "$Stub");
            txActivityOrientationChanged = readTransactionCode(
                    stubType, "TRANSACTION_onActivityRequestedOrientationChanged");
            txTaskOrientationChanged = readTransactionCode(
                    stubType, "TRANSACTION_onTaskRequestedOrientationChanged");
            txTaskDisplayChanged = readTransactionCode(
                    stubType, "TRANSACTION_onTaskDisplayChanged");
            txTaskMovedToFront = readTransactionCode(
                    stubType, "TRANSACTION_onTaskMovedToFront");
            txActivityRestartAttempt = readTransactionCode(
                    stubType, "TRANSACTION_onActivityRestartAttempt");
            if (txActivityOrientationChanged <= 0 && txTaskOrientationChanged <= 0
                    && txTaskDisplayChanged <= 0 && txTaskMovedToFront <= 0
                    && txActivityRestartAttempt <= 0) {
                Log.w(TAG, "TaskStackListener transactions unavailable");
                return;
            }
            txTaskRemoved = readTransactionCode(stubType, "TRANSACTION_onTaskRemoved");
            Object endpoint = stubType.getMethod("asInterface", IBinder.class).invoke(null, this);
            Object manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
            manager.getClass().getMethod("registerTaskStackListener", listenerType).invoke(manager, endpoint);
            registeredManager = manager;
            registeredEndpoint = endpoint;
            Log.i(TAG, "Registered TaskStackListener for runtime orientation and activation"
                    + " (activityTx=" + txActivityOrientationChanged
                    + " taskTx=" + txTaskOrientationChanged
                    + " displayTx=" + txTaskDisplayChanged
                    + " frontTx=" + txTaskMovedToFront
                    + " restartTx=" + txActivityRestartAttempt + ")");
        } catch (Throwable error) {
            Log.w(TAG, "Unable to register TaskStackListener; falling back to manifest orientation", error);
        }
    }

    synchronized void unregister() {
        Object manager = registeredManager;
        Object endpoint = registeredEndpoint;
        registeredManager = null;
        registeredEndpoint = null;
        registrationAttempted = false;
        taskOrientations.clear();
        if (manager == null || endpoint == null) return;
        try {
            Class<?> listenerType = Class.forName(DESCRIPTOR);
            manager.getClass().getMethod("unregisterTaskStackListener", listenerType).invoke(manager, endpoint);
        } catch (Throwable ignored) {
        }
    }

    Record latest(int taskId) {
        return taskId >= 0 ? taskOrientations.get(taskId) : null;
    }

    void forget(int taskId) {
        if (taskId >= 0) {
            taskOrientations.remove(taskId);
            trackedTaskIds.remove(taskId);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            if (reply != null) reply.writeString(DESCRIPTOR);
            return true;
        }
        if (code == txActivityOrientationChanged && txActivityOrientationChanged > 0) {
            data.enforceInterface(DESCRIPTOR);
            int taskId = data.readInt();
            int requestedOrientation = data.readInt();
            taskOrientations.put(taskId, new Record(requestedOrientation, sequence.incrementAndGet(), false));
            return true;
        }
        if (code == txTaskOrientationChanged && txTaskOrientationChanged > 0) {
            data.enforceInterface(DESCRIPTOR);
            int taskId = data.readInt();
            int requestedOrientation = data.readInt();
            taskOrientations.put(taskId, new Record(requestedOrientation, sequence.incrementAndGet(), true));
            return true;
        }
        if (code == txTaskRemoved && txTaskRemoved > 0) {
            data.enforceInterface(DESCRIPTOR);
            int taskId = data.readInt();
            taskOrientations.remove(taskId);
            return true;
        }
        if (code == txTaskDisplayChanged && txTaskDisplayChanged > 0) {
            dispatchDisplayChanged(data);
            return true;
        }
        if (code == txTaskMovedToFront && txTaskMovedToFront > 0) {
            dispatchRunningTaskEvent(data, ExternalTaskActivationPolicy.EventKind.MOVED_TO_FRONT);
            return true;
        }
        if (code == txActivityRestartAttempt && txActivityRestartAttempt > 0) {
            dispatchRunningTaskEvent(data, ExternalTaskActivationPolicy.EventKind.ACTIVITY_RESTART);
            return true;
        }
        if (code >= FIRST_CALL_TRANSACTION && code <= LAST_CALL_TRANSACTION) {
            // Ignore all other oneway ITaskStackListener callbacks cleanly.
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    private void dispatchDisplayChanged(Parcel data) {
        TaskActivationListener listener = activationListener;
        if (listener == null || trackedTaskIds.isEmpty()) return;
        try {
            data.enforceInterface(DESCRIPTOR);
            int taskId = data.readInt();
            if (!trackedTaskIds.contains(taskId)) return;
            int newDisplayId = data.readInt();
            listener.onTaskActivation(taskId, newDisplayId,
                    ExternalTaskActivationPolicy.EventKind.DISPLAY_CHANGED);
        } catch (Throwable ignored) {
        }
    }

    private void dispatchRunningTaskEvent(Parcel data, ExternalTaskActivationPolicy.EventKind kind) {
        TaskActivationListener listener = activationListener;
        if (listener == null || trackedTaskIds.isEmpty()) return;
        try {
            data.enforceInterface(DESCRIPTOR);
            ActivityManager.RunningTaskInfo info = data.readTypedObject(ActivityManager.RunningTaskInfo.CREATOR);
            if (info == null || !trackedTaskIds.contains(info.taskId)) return;
            listener.onTaskActivation(info.taskId, readDisplayId(info), kind);
        } catch (Throwable ignored) {
        }
    }

    private int readDisplayId(ActivityManager.RunningTaskInfo info) {
        if (!runningTaskDisplayIdResolved) {
            Field found = null;
            for (Class<?> type = info.getClass(); type != null && found == null; type = type.getSuperclass()) {
                try {
                    found = type.getDeclaredField("displayId");
                    found.setAccessible(true);
                } catch (NoSuchFieldException ignored) {
                }
            }
            runningTaskDisplayIdField = found;
            runningTaskDisplayIdResolved = true;
        }
        Field field = runningTaskDisplayIdField;
        if (field == null) return -1;
        try {
            return field.getInt(info);
        } catch (IllegalAccessException ignored) {
            return -1;
        }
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
