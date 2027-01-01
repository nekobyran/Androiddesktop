package cn.paperfly.workbench;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** A port association outlives its Binder client. Hold a pipe, not a persistent device journal. */
public final class MouseRouteGuard {
    // No commands or arguments come from the host. The shell blocks on stdin. Only an
    // unexpected EOF needs a fresh VM, using the same installed APK as the live service.
    private static final String WATCH = "echo 1; read -r done || exec /system/bin/app_process "
            + "/system/bin cn.paperfly.workbench.MouseRouteGuard";
    private final Process guard;
    final String key;
    final boolean byDescriptor;

    private MouseRouteGuard(Process guard, String key, boolean byDescriptor) {
        this.guard = guard;
        this.key = key;
        this.byDescriptor = byDescriptor;
    }

    private static java.lang.reflect.Method emergencyRemoval(boolean byDescriptor) throws ReflectiveOperationException {
        Class<?> global = Class.forName("android.hardware.input.InputManagerGlobal");
        global.getMethod("getInstance");
        return global.getMethod(byDescriptor
                ? "removeUniqueIdAssociationByDescriptor"
                : "removeUniqueIdAssociationByPort", String.class);
    }

    static MouseRouteGuard arm(Context context, Handler main, String key, String display,
                               boolean byDescriptor) throws Exception {
        // Some vendor builds expose the association API but lack the standalone cleanup API.
        emergencyRemoval(byDescriptor);
        String apk = context.getPackageManager().getApplicationInfo(BuildConfig.APPLICATION_ID, 0).sourceDir;
        ProcessBuilder builder = new ProcessBuilder("/system/bin/sh", "-c", WATCH);
        builder.environment().put("CLASSPATH", apk);
        builder.environment().put("PF_MOUSE_PORT", key);
        builder.environment().put("PF_MOUSE_MODE", byDescriptor ? "descriptor" : "port");
        builder.environment().put("PF_MOUSE_OUTPUT", display);
        Process child = builder.start();
        AtomicBoolean waiting = new AtomicBoolean(true);
        Runnable timeout = () -> { if (waiting.getAndSet(false)) child.destroy(); };
        main.postDelayed(timeout, 600);
        try {
            if (child.getInputStream().read() != '1' || !waiting.getAndSet(false) || !child.isAlive())
                throw new IOException("Mouse guard unavailable");
            return new MouseRouteGuard(child, key, byDescriptor);
        } catch (IOException | RuntimeException e) {
            child.destroy();
            try { child.getOutputStream().close(); } catch (IOException ignored) {}
            closeReaders(child);
            throw e;
        } finally {
            main.removeCallbacks(timeout);
        }
    }

    void disarm() {
        // Normal release already removed the mapping. Do not start a recovery VM.
        try (java.io.OutputStream pipe = guard.getOutputStream()) {
            pipe.write('\n');
        } catch (IOException ignored) { guard.destroy(); }
        finally { closeReaders(guard); }
    }

    private static void closeReaders(Process child) {
        try { child.getInputStream().close(); } catch (IOException ignored) {}
        try { child.getErrorStream().close(); } catch (IOException ignored) {}
    }

    // Emergency path only. Never clear a route that another owner has since replaced.
    public static void main(String[] args) {
        String key = System.getenv("PF_MOUSE_PORT"), display = System.getenv("PF_MOUSE_OUTPUT");
        boolean byDescriptor = "descriptor".equals(System.getenv("PF_MOUSE_MODE"));
        if (key == null || display == null || args.length != 0) return;
        try {
            Looper.prepareMainLooper();
            if (!stillAssociated(key, display, byDescriptor)) return;
            java.lang.reflect.Method remove = emergencyRemoval(byDescriptor);
            remove.invoke(remove.getDeclaringClass().getMethod("getInstance").invoke(null), key);
        } catch (Exception | LinkageError ignored) {
            android.util.Log.w("WorkbenchExternal", "Mouse route recovery unavailable");
        }
    }

    private static boolean stillAssociated(String key, String display, boolean byDescriptor) throws IOException {
        Process dump = new ProcessBuilder("/system/bin/dumpsys", "-t", "2", "input").start();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(dump.getInputStream(), StandardCharsets.UTF_8))) {
            return matchesAssociationDump(reader, key, display, byDescriptor);
        } finally {
            dump.destroy();
        }
    }

    static boolean matchesAssociationDump(BufferedReader reader, String key, String display,
                                          boolean byDescriptor) throws IOException {
        if (key == null || display == null) return false;
        String expected = (byDescriptor ? "    descriptor: " : "    port: ") + key + "  uniqueId: " + display;
        boolean associations = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (!associations) associations = line.equals("  Unique Id Associations:");
            else if (!line.startsWith("    ")) associations = false;
            else if (line.equals(expected)) return true;
        }
        return false;
    }
}
