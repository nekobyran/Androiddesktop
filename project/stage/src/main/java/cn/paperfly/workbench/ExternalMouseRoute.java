package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.Display;
import android.view.InputDevice;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/** Helper-only temporary associations. The client can select an output, never a device or port. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class ExternalMouseRoute implements InputManager.InputDeviceListener, DisplayManager.DisplayListener {
    private final Context context;
    private final Executor worker;
    private final Map<Integer, MouseRouteGuard> owned = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private DisplayManager displays;
    private InputManager inputs;
    private Method add, remove, addByDesc, removeByDesc, associated;
    private int output, generation;
    private String uniqueId;

    ExternalMouseRoute(Context context, Executor worker) {
        this.context = context;
        this.worker = worker;
    }

    synchronized void start(int target) {
        if (target == output && target > 0) return;
        release();
        if (context == null || target <= 0 || Build.VERSION.SDK_INT < 35 || !owned.isEmpty()) return;
        try {
            displays = context.getSystemService(DisplayManager.class);
            inputs = context.getSystemService(InputManager.class);
            if (inputs == null || displays == null) return;
            Display display = displays.getDisplay(target);
            if (display == null || !display.isValid() || display.getState() != Display.STATE_ON) return;
            int type = (int) Display.class.getMethod("getType").invoke(display);
            if (type != Display.class.getField("TYPE_EXTERNAL").getInt(null)
                    && !(BuildConfig.DEBUG && type == Display.class.getField("TYPE_OVERLAY").getInt(null))) return;
            Display.Mode mode = display.getMode();
            if (!ExternalDisplayPolicy.isCandidateDisplay(target, display.getName(), display.getFlags(),
                    mode.getPhysicalWidth(), mode.getPhysicalHeight(), true, Collections.emptySet())
                    || (int) android.app.ActivityManager.class.getMethod("getCurrentUser").invoke(null) != 0) return;
            uniqueId = (String) Display.class.getMethod("getUniqueId").invoke(display);
            if (uniqueId == null || uniqueId.isEmpty()) return;
            // ByPort is preferred for single-port wired/dongle mice. On API 37+, ByDescriptor
            // also takes effect and unbinds immediately, which lets Bluetooth and multi-interface
            // gaming mice bind only their pure CURSOR sub-device without affecting shared BT ports.
            add = InputManager.class.getMethod("addUniqueIdAssociationByPort", String.class, String.class);
            remove = InputManager.class.getMethod("removeUniqueIdAssociationByPort", String.class);
            if (Build.VERSION.SDK_INT >= 37) {
                try {
                    addByDesc = InputManager.class.getMethod(
                            "addUniqueIdAssociationByDescriptor", String.class, String.class);
                    removeByDesc = InputManager.class.getMethod(
                            "removeUniqueIdAssociationByDescriptor", String.class);
                } catch (NoSuchMethodException unsupported) {
                    addByDesc = removeByDesc = null;
                }
            } else {
                addByDesc = removeByDesc = null;
            }
            associated = InputDevice.class.getMethod("getAssociatedDisplayId");
            output = target;
            displays.registerDisplayListener(this, main);
            inputs.registerInputDeviceListener(this, main);
            scheduleScan();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            release();
        }
    }

    private boolean eligibleForPort(InputDevice device) throws ReflectiveOperationException {
        return device != null && device.isExternal() && !device.isVirtual() && device.isEnabled()
                && device.supportsSource(InputDevice.SOURCE_MOUSE)
                && InputPolicy.independentMouse(device.getSources(), PhysicalKeyboard.hasLetters(device),
                        (int) associated.invoke(device));
    }

    private boolean eligibleForDescriptor(InputDevice device) throws ReflectiveOperationException {
        return addByDesc != null && removeByDesc != null && device != null
                && device.isExternal() && !device.isVirtual() && device.isEnabled()
                && device.supportsSource(InputDevice.SOURCE_MOUSE)
                && (int) associated.invoke(device) == -1;
    }

    private void scheduleScan() {
        int ticket = generation;
        worker.execute(() -> scan(ticket));
    }

    // Never dump under the session/engine lock or on a motion callback.
    private void scan(int ticket) {
        try {
            Map<Integer, String> candidates = new HashMap<>();
            Map<Integer, Boolean> portCapable = new HashMap<>();
            boolean descriptorCapable;
            String destination;
            synchronized (this) {
                if (ticket != generation || output == 0) return;
                destination = uniqueId;
                descriptorCapable = addByDesc != null && removeByDesc != null;
                for (int id : inputs.getInputDeviceIds()) {
                    InputDevice device = inputs.getInputDevice(id);
                    if (owned.containsKey(id)) continue;
                    boolean portOk = eligibleForPort(device);
                    if (portOk || eligibleForDescriptor(device)) {
                        candidates.put(id, device.getDescriptor());
                        portCapable.put(id, portOk);
                    }
                }
            }
            if (candidates.isEmpty()) return;
            MousePorts ports = readPorts();
            if (ports == null) return;
            for (Map.Entry<Integer, String> entry : candidates.entrySet()) {
                int id = entry.getKey();
                String descriptor = entry.getValue();
                String port = Boolean.TRUE.equals(portCapable.get(id)) ? ports.forDevice(descriptor) : null;
                boolean byDescriptor = port == null;
                if (byDescriptor && !descriptorCapable) continue;
                String key = byDescriptor ? (ports.hasCursorDescriptor(descriptor) ? descriptor : null) : port;
                if (key == null) continue;
                MouseRouteGuard guard;
                try {
                    guard = MouseRouteGuard.arm(context, main, key, destination, byDescriptor);
                } catch (Exception | LinkageError unavailable) {
                    android.util.Log.w("WorkbenchExternal", "Mouse guard unavailable for candidate");
                    continue;
                }
                boolean assigned = false;
                try {
                    synchronized (this) {
                        if (ticket != generation || output == 0 || displays.getDisplay(output) == null) return;
                        if (owned.containsKey(id) || owned.values().stream()
                                .anyMatch(g -> g.byDescriptor == byDescriptor && key.equals(g.key))) continue;
                        InputDevice device = inputs.getInputDevice(id);
                        boolean stillEligible = byDescriptor ? eligibleForDescriptor(device) : eligibleForPort(device);
                        if (!stillEligible || !descriptor.equals(device.getDescriptor())) continue;
                        (byDescriptor ? addByDesc : add).invoke(inputs, key, destination);
                        owned.put(id, guard);
                        assigned = true;
                        main.postDelayed(() -> verify(ticket, id, guard), 500L);
                    }
                } catch (Exception | LinkageError unavailable) {
                    android.util.Log.w("WorkbenchExternal", "Mouse remains on the companion route");
                } finally {
                    if (!assigned) guard.disarm();
                }
            }
        } catch (Exception | LinkageError unsupported) {
            android.util.Log.w("WorkbenchExternal", "Mouse remains on the companion route");
        }
    }

    private synchronized void verify(int ticket, int id, MouseRouteGuard guard) {
        if (ticket != generation || guard != owned.get(id)) return;
        try {
            InputDevice device = inputs.getInputDevice(id);
            if (device != null && device.isEnabled() && (int) associated.invoke(device) == output) return;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        restore(id, 0);
    }

    private void restore(int id, int attempt) {
        MouseRouteGuard guard = owned.get(id);
        if (guard == null) return;
        try {
            (guard.byDescriptor ? removeByDesc : remove).invoke(inputs, guard.key);
            owned.remove(id);
            guard.disarm();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            android.util.Log.w("WorkbenchExternal", "Temporary mouse route restoration pending");
            if (attempt < 3) main.postDelayed(() -> {
                synchronized (this) {
                    if (owned.get(id) == guard) restore(id, attempt + 1);
                }
            }, 500L << attempt);
        }
    }

    synchronized void release() {
        long identity = Binder.clearCallingIdentity();
        try {
            generation++;
            if (output != 0) {
                output = 0;
                try { inputs.unregisterInputDeviceListener(this); } catch (RuntimeException ignored) {}
                try { displays.unregisterDisplayListener(this); } catch (RuntimeException ignored) {}
            }
            for (int id : owned.keySet().toArray(new Integer[0])) restore(id, 0);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized void onDisplayRemoved(int id) { if (id == output) release(); }
    @Override public void onDisplayAdded(int id) {}
    @Override public void onDisplayChanged(int id) {}
    @Override public synchronized void onInputDeviceAdded(int id) { if (output > 0) scheduleScan(); }
    @Override public synchronized void onInputDeviceRemoved(int id) { restore(id, 0); }
    @Override public synchronized void onInputDeviceChanged(int id) {
        if (output <= 0) return;
        if (owned.containsKey(id)) {
            try {
                InputDevice device = inputs.getInputDevice(id);
                if (device == null || !device.isEnabled() || (int) associated.invoke(device) != output) {
                    restore(id, 0);
                } else {
                    return;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                restore(id, 0);
            }
        }
        scheduleScan();
    }

    // The public device descriptor has no physical port. Use only the bounded EventHub
    // inventory, never retain the dump, and reject ambiguous or truncated records.
    private static MousePorts readPorts() throws Exception {
        IBinder service = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "input");
        if (service == null) return null;
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor reader = pipe[0]) {
            try (ParcelFileDescriptor writer = pipe[1]) {
                service.dumpAsync(writer.getFileDescriptor(), new String[0]);
            }
            StructPollfd poll = new StructPollfd();
            poll.fd = reader.getFileDescriptor();
            poll.events = (short) OsConstants.POLLIN;
            StructPollfd[] polls = {poll};
            long deadline = SystemClock.uptimeMillis() + 200L;
            byte[] data = new byte[128 * 1024];
            int size = 0;
            while (size < data.length) {
                long wait = deadline - SystemClock.uptimeMillis();
                if (wait <= 0 || Os.poll(polls, (int) wait) <= 0) return null;
                int n = Os.read(poll.fd, data, size, data.length - size);
                if (n <= 0) break;
                size += n;
                if (new String(data, Math.max(0, size - n - 24), Math.min(size, n + 24),
                        StandardCharsets.UTF_8).contains("\nInput Reader State")) break;
            }
            return MousePorts.parse(new String(data, 0, size, StandardCharsets.UTF_8));
        }
    }
}
