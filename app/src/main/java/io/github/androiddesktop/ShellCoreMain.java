package io.github.androiddesktop;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.ActivityManager;
import android.content.AttributionSource;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.system.Os;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.BufferedOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;

/**
 * Standalone shell-UID entry point for app_process.
 *
 * Keep this class independent from Androiddesktop application/Kotlin classes. It owns privileged
 * display creation because an app-owned VirtualDisplay is untrusted and cannot host arbitrary
 * third-party activities on current Android releases.
 */
public final class ShellCoreMain {
    private static volatile String coreAuthToken;
    /**
     * A released virtual display keeps its framework display id reserved by the input and window
     * services until every window hosted on it is gone. Releasing the display while its tasks are
     * still being torn down leaves a stale InputMethodManager client bound to that id, and the
     * next display that reuses the id makes system_server throw a fatal
     * "uid=... displayId=... is already registered" SecurityException. Teardown therefore waits
     * for the display's tasks to disappear before the VirtualDisplay is released.
     */
    private static final long DISPLAY_TEARDOWN_WAIT_MS = 2_000L;
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final String SYSTEM_PACKAGE = "android";

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{40,64}");
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");
    private static final Pattern RELAY_STREAM_PATTERN = Pattern.compile("adesktop_stream_[0-9]+_[0-9]+");
    private static final byte[] RELAY_READY = {'A', 'D', 'R', 'L'};
    static final String ADD_TRUSTED_DISPLAY_PERMISSION = "android.permission.ADD_TRUSTED_DISPLAY";

    private static final Map<Integer, TrustedDisplaySession> DISPLAY_SESSIONS = new HashMap<>();
    // Legacy SurfaceControl mirrors have no framework display id. Reserve positive session ids
    // separately so input can still be owned by a session while targeting physical display 0.
    private static int nextLegacyMirrorSessionId = Integer.MAX_VALUE;
    /** Android users share the APK while Android owns their separate UID, files, and databases. */
    private static final class CloneProvisioner {
        private static final Object LOCK = new Object();
        private static final Pattern CREATED_USER = Pattern.compile("created user id (\\d+)");
        private static final String OWNER_KEY = "androiddesktop_clone_owner_v1";
        private static final String CATALOG_KEY = "androiddesktop_clone_catalog_v1";
        private static final String OWNER = "io.github.androiddesktop";

        static String create(String packageName, String encodedLabel, int parentUserId) {
            synchronized (LOCK) {
                int userId = -1;
                boolean createdHere = false;
                try {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        return "ERR isolated display clones require Android 10 or newer";
                    }
                    final String label = new String(android.util.Base64.decode(
                            encodedLabel, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP
                    ), StandardCharsets.UTF_8);
                    for (int candidate : ownedProfiles(parentUserId)) {
                        if (!catalog(candidate).has(packageName)) { userId = candidate; break; }
                    }
                    if (userId < 0) {
                        final String[] types = {
                                "android.os.usertype.profile.CLONE",
                                "android.os.usertype.profile.MANAGED",
                                "android.os.usertype.profile.PRIVATE"
                        };
                        String lastFailure = "no remaining profile capacity";
                        for (String type : types) {
                            final CommandResult created = run("/system/bin/pm", "create-user", "--profileOf", String.valueOf(parentUserId),
                                    "--user-type", type, "Androiddesktop " + type.substring(type.lastIndexOf('.') + 1));
                            final java.util.regex.Matcher match = CREATED_USER.matcher(created.output);
                            if (created.exitCode == 0 && match.find()) {
                                userId = Integer.parseInt(match.group(1)); createdHere = true; break;
                            }
                            lastFailure = safe(created.output);
                        }
                        if (userId < 0) return "ERR clone profile capacity or permission: " + lastFailure;
                        writeSetting(userId, OWNER_KEY, OWNER);
                        writeSetting(userId, "user_setup_complete", "1");
                    }
                    final CommandResult installed = run("/system/bin/pm", "install-existing", "--user", String.valueOf(userId), packageName);
                    if (installed.exitCode != 0) throw new IOException("package installation failed: " + safe(installed.output));
                    final CommandResult started = run("/system/bin/am", "start-user", "-w", String.valueOf(userId));
                    if (started.exitCode != 0) throw new IOException("user start failed: " + safe(started.output));
                    final org.json.JSONObject catalog = catalog(userId);
                    catalog.put(packageName, label);
                    writeSetting(userId, CATALOG_KEY, catalog.toString());
                    return "OK clone userId=" + userId + " package=" + packageName;
                } catch (Exception error) {
                    // Only this transaction's newly created, unpublished user can be rolled back.
                    if (createdHere && userId > 0) {
                        try { run("/system/bin/pm", "remove-user", String.valueOf(userId)); }
                        catch (Exception cleanupError) { error.addSuppressed(cleanupError); }
                    }
                    return "ERR clone-provision " + errorChain(error);
                }
            }
        }

        static String list(int parentUserId) {
            try {
                final org.json.JSONArray records = new org.json.JSONArray();
                for (int userId : ownedProfiles(parentUserId)) {
                    final org.json.JSONObject catalog = catalog(userId);
                    final CommandResult packagesForUser = run("/system/bin/pm", "list", "packages", "--user", String.valueOf(userId));
                    if (packagesForUser.exitCode != 0) {
                        throw new IOException("cannot read installed packages for clone user " + userId + ": " + safe(packagesForUser.output));
                    }
                    final HashSet<String> installed = new HashSet<>();
                    for (String line : packagesForUser.output.split("\\R")) {
                        if (line.startsWith("package:")) installed.add(line.substring("package:".length()).trim());
                    }
                    final java.util.Iterator<String> packages = catalog.keys();
                    while (packages.hasNext()) {
                        final String pkg = packages.next();
                        if (!installed.contains(pkg)) continue;
                        records.put(new org.json.JSONObject().put("packageName", pkg).put("userId", userId).put("label", catalog.getString(pkg)));
                    }
                }
                return "OK clones " + records;
            } catch (Exception error) { return "ERR clone-list " + errorChain(error); }
        }

        static String rename(int parentUserId, int userId, String packageName, String encodedLabel) {
            synchronized (LOCK) {
                try {
                    if (!ownedProfiles(parentUserId).contains(userId)) return "ERR clone profile is not owned by this desktop";
                    final org.json.JSONObject catalog = catalog(userId);
                    if (!catalog.has(packageName)) return "ERR clone package not registered";
                    final String label = new String(android.util.Base64.decode(encodedLabel, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP), StandardCharsets.UTF_8);
                    catalog.put(packageName, label);
                    writeSetting(userId, CATALOG_KEY, catalog.toString());
                    return "OK clone renamed userId=" + userId;
                } catch (Exception error) { return "ERR clone-rename " + errorChain(error); }
            }
        }

        static void ensureStartedForLaunch(int userId, String packageName) throws Exception {
            if (userId == 0) return;
            if (!OWNER.equals(readSetting(userId, OWNER_KEY))) return;
            if (!catalog(userId).has(packageName)) throw new SecurityException("clone package is not registered");
            final CommandResult started = run("/system/bin/am", "start-user", "-w", String.valueOf(userId));
            if (started.exitCode != 0 || !started.output.contains("Success: user started")) {
                throw new IOException("clone profile start failed: " + safe(started.output));
            }
        }

        private static List<Integer> ownedProfiles(int parentUserId) throws Exception {
            final Object manager = ShellContext.INSTANCE.getSystemService(Context.USER_SERVICE);
            final List<?> users = (List<?>) manager.getClass().getMethod("getUsers").invoke(manager);
            final List<Integer> owned = new ArrayList<>();
            for (Object user : users) {
                final int id = user.getClass().getField("id").getInt(user);
                final int parent = user.getClass().getField("profileGroupId").getInt(user);
                if (id != parentUserId && parent == parentUserId && OWNER.equals(readSetting(id, OWNER_KEY))) owned.add(id);
            }
            java.util.Collections.sort(owned);
            return owned;
        }

        private static org.json.JSONObject catalog(int userId) throws Exception {
            final String value = readSetting(userId, CATALOG_KEY);
            return new org.json.JSONObject(value == null ? "{}" : value);
        }

        private static String readSetting(int userId, String key) throws Exception {
            return CoreSettings.read(userId, "secure", key);
        }

        private static void writeSetting(int userId, String key, String value) throws Exception {
            CoreSettings.write(userId, "secure", key, value);
        }

        private static CommandResult run(String... command) throws Exception {
            final java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final StringBuilder output = new StringBuilder();
            final Thread reader = new Thread(() -> {
                try (BufferedReader stream = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = stream.readLine()) != null) {
                        if (output.length() < 16_384) output.append(line).append('\n');
                    }
                } catch (IOException ignored) {
                    // The process exit/timeout is the authoritative provisioning result.
                }
            }, "Androiddesktop-clone-command");
            reader.setDaemon(true);
            reader.start();
            if (!CoreProcessLifecycle.waitForExit(process, 45, TimeUnit.SECONDS)) {
                process.destroy();
                throw new IOException("Android user command timed out");
            }
            reader.join(1_000L);
            return new CommandResult(process.exitValue(), output.toString());
        }

        private static final class CommandResult {
            final int exitCode;
            final String output;
            CommandResult(int exitCode, String output) { this.exitCode = exitCode; this.output = output; }
        }
    }

    private ShellCoreMain() {}

    private static Context contextForUser(int userId) throws ReflectiveOperationException {
        final UserHandle user = (UserHandle) UserHandle.class.getConstructor(int.class).newInstance(userId);
        return (Context) Context.class.getMethod("createPackageContextAsUser", String.class, int.class, UserHandle.class)
                .invoke(ShellContext.INSTANCE, processPackageName(), Context.CONTEXT_IGNORE_SECURITY, user);
    }

    /** app_process has no AMS ProcessRecord: external acquisition supplies a real attribution. */
    private static final class CoreSettings {
        static String read(int userId, String table, String key) throws Exception {
            return call(userId, "GET_" + table, key, null).getString("value");
        }
        static void write(int userId, String table, String key, String value) throws Exception {
            call(userId, "PUT_" + table, key, value);
        }
        static void delete(int userId, String table, String key) throws Exception {
            call(userId, "DELETE_" + table, key, null);
        }
        private static Bundle call(int userId, String method, String key, String value) throws Exception {
            final Object manager = ActivityManager.class.getMethod("getService").invoke(null);
            final IBinder token = new android.os.Binder();
            final Object holder = manager.getClass().getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                    .invoke(manager, "settings", userId, token, processPackageName());
            if (holder == null) throw new IOException("settings provider unavailable for user " + userId);
            try {
                final Object provider = holder.getClass().getField("provider").get(holder);
                final Bundle extras = new Bundle();
                extras.putInt("_user", userId);
                if (value != null) extras.putString("value", value);
                if (Build.VERSION.SDK_INT >= 31) {
                    return (Bundle) provider.getClass().getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class)
                            .invoke(provider, ShellContext.INSTANCE.getAttributionSource(), "settings", method, key, extras);
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    return (Bundle) provider.getClass().getMethod("call", String.class, String.class, String.class, String.class, String.class, Bundle.class)
                            .invoke(provider, processPackageName(), null, "settings", method, key, extras);
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    return (Bundle) provider.getClass().getMethod("call", String.class, String.class, String.class, String.class, Bundle.class)
                            .invoke(provider, processPackageName(), "settings", method, key, extras);
                }
                return (Bundle) provider.getClass().getMethod("call", String.class, String.class, String.class, Bundle.class)
                        .invoke(provider, processPackageName(), method, key, extras);
            } finally {
                manager.getClass().getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class)
                        .invoke(manager, "settings", token, userId);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args != null && args.length > 0 && "--relay".equals(args[0])) {
            runRelay(args);
            return;
        }
        if (Looper.myLooper() == null) {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper();
            } else {
                Looper.prepare();
            }
        }
        final String expectedToken = resolveExpectedToken(args);
        coreAuthToken = expectedToken;
        normalizePrivilegedUid();
        if (!TOKEN_PATTERN.matcher(expectedToken).matches()) {
            throw new IllegalArgumentException("missing or invalid core auth token");
        }
        ShellContext.INSTANCE.getPackageName();
        Runtime.getRuntime().addShutdownHook(new Thread(ShellCoreMain::releaseAllDisplays, "Androiddesktop-core-shutdown"));
        try (LocalServerSocket server = bindControlServer()) {
            System.out.println("ANDROIDDESKTOP_CORE_READY socket=" + CoreLocalTransport.CONTROL_SOCKET + " uid=" + Process.myUid());
            while (true) {
                final LocalSocket accepted = server.accept();
                final Thread handler = new Thread(
                        () -> handleClient(expectedToken, accepted),
                        "Androiddesktop-core-client"
                );
                handler.setDaemon(true);
                handler.start();
            }
        } finally {
            releaseAllDisplays();
        }
    }

    /**
     * Connects a trusted shell-side socket and exposes it as a raw ADB exec duplex. The kernel
     * SO_PEERCRED check in connectTrusted runs before the ready marker, so an app that bound the
     * abstract name first can never receive the core token.
     */
    private static void runRelay(String[] args) throws Exception {
        final String name = args != null && args.length == 2 ? args[1] : null;
        if (name == null || !(CoreLocalTransport.CONTROL_SOCKET.equals(name)
                || RELAY_STREAM_PATTERN.matcher(name).matches())) {
            throw new IllegalArgumentException("--relay requires the control or display socket name");
        }
        final CoreLocalTransport.Connection core = CoreLocalTransport.connectTrusted(name, 0);
        final OutputStream stdout = new BufferedOutputStream(new FileOutputStream(FileDescriptor.out), 64 * 1024);
        try {
            stdout.write(RELAY_READY);
            stdout.flush();
            final java.util.concurrent.atomic.AtomicReference<Throwable> failure =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final Thread downstream = new Thread(
                    () -> relayCopy(core.getInputStream(), stdout, true, false, core, failure),
                    "Androiddesktop-core-relay-down");
            final Thread upstream = new Thread(
                    () -> relayCopy(System.in, core.getOutputStream(), false, true, core, failure),
                    "Androiddesktop-core-relay-up");
            downstream.setDaemon(true);
            upstream.setDaemon(true);
            downstream.start();
            upstream.start();
            downstream.join();
            runQuietly(core::close);
            upstream.join(1_500L);
            final Throwable error = failure.get();
            if (error != null && !"Broken pipe".equals(error.getMessage())) {
                throw new IOException("core relay failed: " + errorChain(error), error);
            }
        } finally {
            try { stdout.flush(); } catch (IOException ignored) { }
            runQuietly(core::close);
        }
    }

    private static void relayCopy(
            InputStream input, OutputStream output, boolean flushEachWrite,
            boolean closeCoreOnEof,
            CoreLocalTransport.Connection core,
            java.util.concurrent.atomic.AtomicReference<Throwable> failure
    ) {
        final byte[] buffer = new byte[64 * 1024];
        try {
            while (true) {
                final int count = input.read(buffer);
                if (count < 0) break;
                if (count == 0) continue;
                output.write(buffer, 0, count);
                if (flushEachWrite) output.flush();
            }
            output.flush();
            if (closeCoreOnEof) runQuietly(core::close);
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
            runQuietly(core::close);
        }
    }


    private static void normalizePrivilegedUid() {
        if (Process.myUid() != 0) return;
        try {
            Os.setgid(Process.SYSTEM_UID);
            Os.setuid(Process.SYSTEM_UID);
        } catch (Throwable error) {
            throw new IllegalStateException("root core could not drop to system uid: " + errorChain(error), error);
        }
        if (Process.myUid() != Process.SYSTEM_UID) {
            throw new IllegalStateException("root core uid drop failed uid=" + Process.myUid());
        }
    }

    private static String processPackageName() {
        return Process.myUid() == Process.SYSTEM_UID ? SYSTEM_PACKAGE : SHELL_PACKAGE;
    }

    private static boolean canCreateTrustedDisplay() {
        return Build.VERSION.SDK_INT >= 30 && ShellContext.INSTANCE.checkPermission(
                ADD_TRUSTED_DISPLAY_PERMISSION, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED;
    }

    private static LocalServerSocket bindControlServer() throws IOException {
        return new LocalServerSocket(CoreLocalTransport.CONTROL_SOCKET);
    }

        public static String controlFreeformTask(String packageName, int left, int top, int right, int bottom) {
        final String pkg = validPackage(packageName);
        if (pkg == null) return "ERR invalid package";
        if (left < 0 || top < 0 || right <= left || bottom <= top) return "ERR invalid bounds";
        try {
            return ActivityTaskRouter.launchFreeform(pkg, new Rect(left, top, right, bottom));
        } catch (Throwable error) {
            return "ERR system-window-control " + errorChain(error);
        }
    }
    private static void handleClient(String expectedToken, LocalSocket accepted) {
        try (LocalSocket client = accepted;
             BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             OutputStreamWriter writer = new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8)) {
            boolean inputPriorityApplied = false;
            String request;
            while ((request = reader.readLine()) != null) {
                final int delimiter = request.indexOf('|');
                final String suppliedToken = delimiter > 0 ? request.substring(0, delimiter) : "";
                final String command = delimiter > 0 ? request.substring(delimiter + 1) : "";
                final boolean authenticated = constantTimeEquals(expectedToken, suppliedToken);
                if (!inputPriorityApplied && authenticated
                        && (command.startsWith("tap|") || command.startsWith("touch|")
                        || command.startsWith("keymap-touch|")
                        || command.startsWith("key|") || command.startsWith("key-event|")
                        || command.startsWith("pointer|") || command.startsWith("scroll|")
                        || command.startsWith("keyboard|") || command.startsWith("release-input|"))) {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                    inputPriorityApplied = true;
                }
                final String response = authenticated ? handle(command) : "ERR auth";
                writer.write(response.replace('\n', ' '));
                writer.write("\n");
                writer.flush();
            }
        } catch (Throwable error) {
            System.err.println("core-client-error " + error.getClass().getSimpleName() + ": " + safe(error.getMessage()));
        }
    }
    private static String resolveExpectedToken(String[] args) throws IOException {
        if (args == null || args.length == 0) return "";
        if ("--token-file".equals(args[0]) && args.length >= 2) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(args[1]), StandardCharsets.UTF_8))) {
                return safe(reader.readLine()).trim();
            }
        }
        return safe(args[0]).trim();
    }
    private static boolean ownsDisplay(int displayId) {
        return displaySession(displayId) != null;
    }
    private static TrustedDisplaySession displaySession(int displayId) {
        synchronized (DISPLAY_SESSIONS) { return DISPLAY_SESSIONS.get(displayId); }
    }
    private static boolean ownsTaskDisplay(int displayId) {
        final TrustedDisplaySession session = displaySession(displayId);
        return session != null && !session.mirror;
    }
    private static String handle(String command) {
        final String[] parts = command.split("\\|", -1);
        final String operation = parts.length == 0 ? "" : parts[0];
        switch (operation) {
            case "ping":
                return "OK shellUid=" + Process.myUid() + " pid=" + Process.myPid() + " protocol=" + PrivilegedCoreClient.CORE_PROTOCOL_VERSION
                        + " trustedDisplayAllowed=" + canCreateTrustedDisplay();

            case "stage-start": {
                if (parts.length != 1 || Process.myUid() != 2000) return "ERR stage requires shell";
                try {
                    // No client-supplied package, path, command or arguments. Use only the
                    // installed companion in this build and its existing Binder handshake.
                    ApplicationInfo app = ShellContext.INSTANCE.getPackageManager()
                            .getApplicationInfo(cn.paperfly.workbench.BuildConfig.APPLICATION_ID, 0);
                    ProcessBuilder child = new ProcessBuilder("/system/bin/app_process", "/system/bin",
                            "cn.paperfly.workbench.StandaloneServer");
                    child.environment().put("CLASSPATH", app.sourceDir);
                    java.io.File sink = new java.io.File("/dev/null");
                    child.redirectInput(sink).redirectOutput(sink).redirectError(sink).start();
                    return "OK stage starting";
                } catch (Exception failure) {
                    return "ERR stage " + errorChain(failure);
                }
            }

            case "bluetooth-connect":
                if (parts.length != 2) return "ERR bluetooth-connect 请选择一个已配对蓝牙设备";
                return CoreBluetoothConnection.connect(ShellContext.INSTANCE, parts[1]);

            case "bluetooth-disconnect":
                if (parts.length != 2) return "ERR bluetooth-disconnect 请选择一个已配对蓝牙设备";
                return CoreBluetoothConnection.disconnect(ShellContext.INSTANCE, parts[1]);

            case "bluetooth-forget":
                if (parts.length != 2) return "ERR bluetooth-forget 请选择一个已配对蓝牙设备";
                return CoreBluetoothConnection.forget(ShellContext.INSTANCE, parts[1]);

            case "bluetooth-connected":
                if (parts.length != 1) return "ERR bluetooth-connected 该查询不接受参数";
                return CoreBluetoothConnection.connected(ShellContext.INSTANCE);

            case "workspace-visibility": {
                if (parts.length != 3 || !("true".equals(parts[1]) || "false".equals(parts[1]))) {
                    return "ERR usage workspace-visibility|visible|fontScale";
                }
                final float fontScale;
                try { fontScale = Float.parseFloat(parts[2]); }
                catch (NumberFormatException error) { return "ERR invalid workspace fontScale"; }
                if (!Float.isFinite(fontScale) || fontScale < 0.5f || fontScale > 6f) return "ERR invalid workspace fontScale";
                try {
                    ActivityTaskRouter.setWorkspaceVisible(Boolean.parseBoolean(parts[1]), fontScale);
                    return "OK workspaceVisibility visible=" + parts[1] + " fontScale=" + fontScale;
                } catch (Exception error) { return "ERR workspace-visibility " + errorChain(error); }
            }

            case "display-create": {
                if (parts.length != 5 && (parts.length != 6 || !"remote".equals(parts[5])))
                    return "ERR usage display-create|width|height|density|fps[|remote]";
                final Integer width = parseInt(parts[1]);
                final Integer height = parseInt(parts[2]);
                final Integer density = parseInt(parts[3]);
                final Integer fps = parseInt(parts[4]);
                if (width == null || width < 160 || width > 4096) return "ERR invalid width";
                if (height == null || height < 160 || height > 4096) return "ERR invalid height";
                if (density == null || density < 80 || density > 1000) return "ERR invalid density";
                if (fps == null || fps < 15 || fps > 120) return "ERR invalid fps";
                TrustedDisplaySession session = null;
                try {
                    session = TrustedDisplaySession.create(width, height, density, fps, parts.length == 6);
                    synchronized (DISPLAY_SESSIONS) {
                        DISPLAY_SESSIONS.put(session.displayId, session);
                    }
                    return "OK trustedDisplay displayId=" + session.displayId
                            + " streamName=" + session.streamName
                            + " width=" + session.width
                            + " height=" + session.height
                            + " density=" + session.density
                            + " fps=" + session.fps
                            + " codec=" + (session.direct ? "surface" : "avc") + " trusted=" + session.trusted;
                } catch (Throwable error) {
                    if (session != null) session.close();
                    return "ERR trusted-display-create " + errorChain(error);
                }
            }
            case "display-mirror": {
                if (parts.length != 4) return "ERR usage display-mirror|width|height|fps";
                final Integer width = parseInt(parts[1]);
                final Integer height = parseInt(parts[2]);
                final Integer fps = parseInt(parts[3]);
                if (width == null || width < 320 || width > 4096) return "ERR invalid width";
                if (height == null || height < 320 || height > 4096) return "ERR invalid height";
                if (fps == null || fps < 15 || fps > 120) return "ERR invalid fps";
                TrustedDisplaySession mirror = null;
                try {
                    mirror = TrustedDisplaySession.createMirror(width, height, fps);
                    synchronized (DISPLAY_SESSIONS) {
                        DISPLAY_SESSIONS.put(mirror.displayId, mirror);
                    }
                    return mirror.mirrorResponse();
                } catch (Throwable error) {
                    if (mirror != null) mirror.close();
                    return "ERR display-mirror " + errorChain(error);
                }
            }
            case "task-configuration": {
                if (parts.length != 4) return "ERR usage task-configuration|displayId|package|userId";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer userId = parseInt(parts[3]);
                if (displayId == null || pkg == null || userId == null) return "ERR invalid task configuration request";
                try { return ActivityTaskRouter.taskConfiguration(displayId, pkg, userId); }
                catch (Throwable error) { return "ERR task-configuration " + errorChain(error); }
            }
            case "display-profile": {
                if (parts.length != 4) return "ERR usage display-profile|displayId|density|fontScale";
                final Integer displayId = parseInt(parts[1]);
                final Integer density = parseInt(parts[2]);
                final float fontScale;
                try { fontScale = Float.parseFloat(parts[3]); } catch (NumberFormatException error) { return "ERR invalid fontScale"; }
                if (displayId == null || density == null || density < 80 || density > 1000 || !Float.isFinite(fontScale) || fontScale < 0.5f || fontScale > 6f) return "ERR invalid display profile";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = DISPLAY_SESSIONS.get(displayId); }
                if (session == null) return "ERR display session not found";
                if (session.mirror) return "ERR display profile unsupported for mirror id=" + displayId;
                try {
                    session.setProfile(density, fontScale);
                    return "OK displayProfile displayId=" + displayId + " density=" + density + " fontScale=" + fontScale;
                } catch (Throwable error) { return "ERR display-profile " + errorChain(error); }
            }
            case "display-resize":
            case "display-resize-live": {
                if (parts.length != 7) return "ERR usage display-resize|displayId|package|width|height|density|fps";
                final Integer oldDisplayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer width = parseInt(parts[3]);
                final Integer height = parseInt(parts[4]);
                final Integer density = parseInt(parts[5]);
                final Integer fps = parseInt(parts[6]);
                if (oldDisplayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                if (width == null || width < 160 || width > 4096) return "ERR invalid width";
                if (height == null || height < 160 || height > 4096) return "ERR invalid height";
                if (density == null || density < 80 || density > 1000) return "ERR invalid density";
                if (fps == null || fps < 15 || fps > 120) return "ERR invalid fps";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) {
                    session = DISPLAY_SESSIONS.get(oldDisplayId);
                }
                if (session == null) return "ERR display session not found id=" + oldDisplayId;
                if (session.mirror) return "ERR display resize unsupported for mirror id=" + oldDisplayId;
                try {
                    if ("display-resize-live".equals(parts[0])) session.resizeLive(width, height, density);
                    else session.resize(width, height, density);
                    if (session.direct) return session.surfaceDescription();
                    return "OK trustedDisplay displayId=" + session.displayId
                            + " streamName=" + session.streamName
                            + " width=" + session.width
                            + " height=" + session.height
                            + " density=" + session.density
                            + " fps=" + session.fps
                            + " codec=" + (session.direct ? "surface" : "avc") + " trusted=" + session.trusted;
                } catch (Throwable error) {
                    return "ERR trusted-display-resize " + errorChain(error);
                }
            }
            case "display-frame-limit": {
                if (parts.length != 3 && parts.length != 4) return "ERR usage display-frame-limit|displayId|fps[|workerCpuPercent]";
                final Integer id = parseInt(parts[1]);
                final Integer limit = parseInt(parts[2]);
                final Integer cpuPercent = parts.length == 4 ? parseInt(parts[3]) : Integer.valueOf(100);
                if (id == null || limit == null || limit < 1 || limit > 120) return "ERR invalid frame limit";
                if (cpuPercent == null || cpuPercent < 1 || cpuPercent > 100) return "ERR invalid worker CPU percent";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = DISPLAY_SESSIONS.get(id); }
                if (session == null) return "ERR display session not found";
                try { session.setFrameLimit(limit, cpuPercent); return session.stats(); }
                catch (Exception error) { return "ERR display-frame-limit " + errorChain(error); }
            }
            case "display-idle-output": {
                if (parts.length != 3 || !("true".equals(parts[2]) || "false".equals(parts[2]))) {
                    return "ERR usage display-idle-output|displayId|idle";
                }
                final Integer id = parseInt(parts[1]);
                final TrustedDisplaySession session = id == null ? null : displaySession(id);
                if (session == null) return "ERR display session not found";
                try {
                    return session.setIdleComposition(Boolean.parseBoolean(parts[2]))
                            ? "OK displayIdleOutput" : "ERR display not active";
                } catch (ReflectiveOperationException | SecurityException error) {
                    return "ERR display-idle-output " + error.getClass().getSimpleName();
                }
            }
            case "display-visibility": {
                if (parts.length != 3 && parts.length != 4) return "ERR usage display-visibility|displayId|visible[|releaseDelayMs]";
                final Integer id = parseInt(parts[1]);
                if (id == null || !("true".equals(parts[2]) || "false".equals(parts[2]))) return "ERR invalid display visibility";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = DISPLAY_SESSIONS.get(id); }
                if (session == null) return "ERR display session not found";
                try {
                    final long delay = parts.length == 4 ? Long.parseLong(parts[3]) : 8_000L;
                    if (delay < 0) return "ERR invalid release delay";
                    session.setVisible(Boolean.parseBoolean(parts[2]), delay);
                    return session.stats();
                } catch (Exception error) { return "ERR display-visibility " + errorChain(error); }
            }
            case "display-retained": {
                final List<TrustedDisplaySession> sessions;
                synchronized (DISPLAY_SESSIONS) { sessions = new ArrayList<>(DISPLAY_SESSIONS.values()); }
                StringBuilder reply = new StringBuilder("OK retained");
                for (TrustedDisplaySession session : sessions) {
                    String record = session.retainedSurface();
                    if (record != null) reply.append('|').append(record);
                }
                return reply.toString();
            }
            case "display-stats": {
                if (parts.length != 2) return "ERR usage display-stats|displayId";
                final Integer id = parseInt(parts[1]);
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = id == null ? null : DISPLAY_SESSIONS.get(id); }
                return session == null ? "ERR display session not found" : session.stats();
            }
            case "display-capture": {
                if (parts.length != 2) return "ERR usage display-capture|displayId";
                final Integer id = parseInt(parts[1]);
                final TrustedDisplaySession session = id == null ? null : displaySession(id);
                if (session == null || session.mirror) return "ERR owned application display not found";
                try { return "OK displayCapture displayId=" + id + " png=" + session.capturePng(); }
                catch (Throwable error) { return "ERR display-capture " + errorChain(error); }
            }
            case "display-accessibility": {
                if (parts.length != 2) return "ERR usage display-accessibility|displayId";
                final Integer id = parseInt(parts[1]);
                final TrustedDisplaySession session = id == null ? null : displaySession(id);
                if (session == null || session.mirror) return "ERR owned application display not found";
                try { return "OK " + session.accessibility(); }
                catch (Throwable error) { return "ERR display-accessibility " + errorChain(error); }
            }
            case "display-release": {

                if (parts.length != 2) return "ERR usage display-release|displayId";
                final Integer displayId = parseInt(parts[1]);
                if (displayId == null) return "ERR invalid displayId";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) {
                    session = DISPLAY_SESSIONS.get(displayId);
                }
                if (session == null) {
                    try {
                        if (TrustedDisplaySession.displayExists(displayId)) {
                            return "ERR display session not found id=" + displayId;
                        }
                    } catch (Throwable error) {
                        return "ERR display-release " + errorChain(error);
                    }
                    return "OK display released id=" + displayId
                            + " tasksRemoved=0"
                            + " cleared=true"
                            + " already=true";
                }
                if (session.mirror) {
                    try {
                        session.close();
                    } catch (Throwable error) {
                        return "ERR display-release id=" + displayId + " " + errorChain(error);
                    }
                    synchronized (DISPLAY_SESSIONS) { DISPLAY_SESSIONS.remove(displayId, session); }
                    return "OK display released id=" + displayId
                            + " tasksRemoved=0"
                            + " cleared=true"
                            + " mirror=true";
                }
                final int removedTasks;
                final boolean cleared;
                try {
                    removedTasks = ActivityTaskRouter.removeTasksOnDisplay(displayId);
                    cleared = ActivityTaskRouter.awaitDisplayCleared(displayId, DISPLAY_TEARDOWN_WAIT_MS);
                    session.close();
                } catch (Throwable error) {
                    return "ERR display-release id=" + displayId + " " + errorChain(error);
                }
                synchronized (DISPLAY_SESSIONS) {
                    DISPLAY_SESSIONS.remove(displayId, session);
                }
                return "OK display released id=" + displayId
                        + " tasksRemoved=" + removedTasks
                        + " cleared=" + cleared;
            }
            case "display-release-unclaimed":
            case "display-release-all": {
                boolean selective = "display-release-unclaimed".equals(operation);
                if (parts.length != (selective ? 2 : 1)) return "ERR invalid reclaim arguments";
                final HashSet<String> keep = new HashSet<>();
                if (selective) {
                    for (String key : parts[1].split(",", -1)) {
                        if (!key.matches("[0-9]+:[0-9]+")) return "ERR invalid retained display";
                        keep.add(key);
                    }
                }
                final List<TrustedDisplaySession> sessions = new ArrayList<>();
                synchronized (DISPLAY_SESSIONS) {
                    Iterator<TrustedDisplaySession> it = DISPLAY_SESSIONS.values().iterator();
                    while (it.hasNext()) {
                        TrustedDisplaySession candidate = it.next();
                        if (candidate.direct && keep.contains(candidate.displayId + ":" + candidate.instanceNanos)) continue;
                        sessions.add(candidate);
                        it.remove();
                    }
                }
                for (TrustedDisplaySession session : sessions) {
                    if (!session.mirror) {
                        ActivityTaskRouter.removeTasksOnDisplay(session.displayId);
                        ActivityTaskRouter.awaitDisplayCleared(session.displayId, DISPLAY_TEARDOWN_WAIT_MS);
                    }
                    session.close();
                }
                return "OK display released-all count=" + sessions.size();
            }
            case "clone-create": {
                if (parts.length != 4) return "ERR usage clone-create|package|label|parentUserId";
                final String pkg = validPackage(parts[1]);
                final Integer parent = parseInt(parts[3]);
                if (pkg == null) return "ERR invalid package";
                if (parent == null || parent < 0) return "ERR invalid parentUserId";
                return CloneProvisioner.create(pkg, parts[2], parent);
            }
            case "clone-list": {
                if (parts.length != 2) return "ERR usage clone-list|parentUserId";
                final Integer parent = parseInt(parts[1]);
                if (parent == null || parent < 0) return "ERR invalid parentUserId";
                return CloneProvisioner.list(parent);
            }
            case "clone-rename": {
                if (parts.length != 5) return "ERR usage clone-rename|parentUserId|userId|package|label";
                final Integer parent = parseInt(parts[1]);
                final Integer user = parseInt(parts[2]);
                final String pkg = validPackage(parts[3]);
                if (parent == null || parent < 0 || user == null || user <= 0 || pkg == null) return "ERR invalid clone rename";
                return CloneProvisioner.rename(parent, user, pkg, parts[4]);
            }
            case "file-launch":
            case "browser-launch": {
                final String contentCommand = parts[0];
                final boolean browser = "browser-launch".equals(contentCommand);
                if (parts.length != 2) return "ERR invalid " + contentCommand + " request";
                try {
                    final org.json.JSONObject data = new org.json.JSONObject(new String(
                            android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP),
                            StandardCharsets.UTF_8));
                    final int displayId = data.getInt("displayId");
                    final int userId = data.getInt("userId");
                    final int sourceUserId = data.getInt("sourceUserId");
                    final String pkg = validPackage(data.getString("package"));
                    final ComponentName component = ComponentName.unflattenFromString(data.getString("component"));
                    final String action = data.getString("action");
                    final String mime = data.optString("mime");
                    final android.net.Uri uri = android.net.Uri.parse(data.getString("uri"));
                    final TrustedDisplaySession session = displaySession(displayId);
                    if (userId < 0 || userId != sourceUserId || pkg == null || component == null
                            || !pkg.equals(component.getPackageName()) || session == null || session.mirror || session.closed) {
                        return "ERR invalid " + contentCommand + " target";
                    }
                    final boolean allowed = browser
                            ? Intent.ACTION_VIEW.equals(action) && uri.getHost() != null
                                    && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                            : (Intent.ACTION_SEND.equals(action) || Intent.ACTION_VIEW.equals(action))
                                    && "content".equals(uri.getScheme()) && uri.getAuthority() != null
                                    && uri.getAuthority().endsWith(".desktopdrop") && !mime.isEmpty();
                    if (!allowed) return "ERR invalid " + contentCommand + " content";
                    final Intent intent = new Intent(action).setComponent(component);
                    if (Intent.ACTION_SEND.equals(action)) {
                        intent.setType(mime);
                        intent.putExtra(Intent.EXTRA_STREAM, uri);
                    } else {
                        intent.setDataAndType(uri, mime.isEmpty() ? null : mime);
                    }
                    if (!browser) intent.setClipData(android.content.ClipData.newRawUri("file", uri));
                    return ActivityTaskRouter.launchContentOnDisplay(contentCommand, displayId, pkg, userId, intent);
                } catch (Throwable error) {
                    return "ERR " + contentCommand + " " + error.getClass().getSimpleName();
                }
            }

            case "remote-desktop-launch": {
                if (parts.length != 4) return "ERR usage remote-desktop-launch|displayId|hostPackage|userId";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer userId = parseInt(parts[3]);
                if (displayId == null || pkg == null || userId == null || userId < 0
                        || !(pkg.equals("io.github.androiddesktop") || pkg.startsWith("io.github.androiddesktop."))) {
                    return "ERR invalid remote desktop launch";
                }
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null || session.mirror || session.closed) return "ERR trusted display not owned id=" + displayId;
                try {
                    return ActivityTaskRouter.launchRemoteDesktop(displayId, pkg, userId);
                } catch (Throwable error) {
                    return "ERR remote-desktop-launch " + errorChain(error);
                }
            }

            case "restore-task":
            case "launch": {
                if (parts.length != 4) return "ERR usage launch|displayId|package|userId";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer userId = parseInt(parts[3]);
                if (displayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                if (userId == null || userId < 0) return "ERR invalid userId";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null || session.mirror) return "ERR trusted display not owned id=" + displayId;

                try {
                    if ("restore-task".equals(parts[0])) {
                        if (!session.canRestoreTask(pkg, userId)) return "ERR inactive or different display owner";
                        if (!ActivityTaskRouter.canRelaunch(displayId, pkg, userId)) return "ERR task already exists";
                    }
                    final String result = ActivityTaskRouter.launchOnDisplay(displayId, pkg, userId);
                    if (result.startsWith("OK")) {
                        ActivityTaskRouter.applyDisplayConfiguration(displayId, session.density, session.fontScale);
                    }
                    return result;
                } catch (Throwable error) {
                    return "ERR task-router " + errorChain(error);
                }

            }

            case "launch-background": {
                if (parts.length != 4) return "ERR usage launch-background|displayId|package|userId";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer userId = parseInt(parts[3]);
                if (displayId == null || displayId <= 0) return "ERR invalid background displayId";
                if (pkg == null) return "ERR invalid package";
                if (userId == null || userId < 0) return "ERR invalid userId";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null || session.mirror || session.closed) {
                    return "ERR background-launch trusted display not owned id=" + displayId;
                }
                if (!session.canLaunchBackground()) {
                    return "ERR background-launch focus isolation unsupported display=" + displayId
                            + " api=" + Build.VERSION.SDK_INT;
                }
                try {
                    return ActivityTaskRouter.launchBackground(displayId, pkg, userId);
                } catch (Throwable error) {
                    return "ERR background-launch " + errorChain(error);
                }
            }

            case "task-move": {
                if (parts.length != 5) return "ERR usage task-move|source|target|package|userId";
                final Integer source = parseInt(parts[1]);
                final Integer target = parseInt(parts[2]);
                final String pkg = validPackage(parts[3]);
                final Integer userId = parseInt(parts[4]);
                if (source == null || target == null || pkg == null) return "ERR invalid task-move arguments";
                if (userId == null || userId < 0) return "ERR invalid userId";
                final boolean sourceOwned;
                synchronized (DISPLAY_SESSIONS) {
                    if (target != 0 && !ownsTaskDisplay(target)) return "ERR trusted display not owned id=" + target;
                    sourceOwned = ownsTaskDisplay(source);
                }
                if (!sourceOwned) {
                    if (ActivityTaskRouter.isTaskOnDisplay(target, pkg, userId)) {
                        return "OK taskMove from=" + source + " to=" + target + " userId=" + userId + " already=true";
                    }
                    return "ERR trusted display not owned id=" + source;
                }
                return ActivityTaskRouter.moveTaskToDisplay(source, target, pkg, userId);
            }

            case "task-cpu":
            case "task-status": {
                if (parts.length != 4) return "ERR usage task-status|displayId|package|userId";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                final Integer userId = parseInt(parts[3]);
                if (displayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                if (userId == null || userId < 0) return "ERR invalid userId";
                if (!ownsTaskDisplay(displayId)) return "ERR trusted display not owned id=" + displayId;
                try {
                    if ("task-cpu".equals(parts[0])) {
                        final TrustedDisplaySession session = displaySession(displayId);
                        if (session == null || !session.direct ||
                                !ActivityTaskRouter.isTaskOnDisplay(displayId, pkg, userId)) {
                            return "ERR not a local display task";
                        }
                        TaskCpuSample usage = TaskCpuSample.read(pkg, userId);
                        return usage == null ? "ERR no matching task process"
                                : "OK " + usage.started + " " + usage.cpuMs + " " + usage.elapsedMs;
                    }
                    String result = ActivityTaskRouter.taskStatus(displayId, pkg, userId);
                    if (result.startsWith("OK")) {
                        TrustedDisplaySession session = displaySession(displayId);
                        if (session != null && session.direct) session.setTaskOwner(pkg, userId);
                    }
                    return result;
                } catch (Throwable error) {
                    return "ERR task-router " + errorChain(error);
                }
            }

            case "system-window-launch": {
                if (parts.length != 6) return "ERR usage system-window-launch|package|left|top|right|bottom";
                final String pkg = validPackage(parts[1]);
                final Integer left = parseInt(parts[2]);
                final Integer top = parseInt(parts[3]);
                final Integer right = parseInt(parts[4]);
                final Integer bottom = parseInt(parts[5]);
                if (pkg == null) return "ERR invalid package";
                if (left == null || top == null || right == null || bottom == null) return "ERR invalid bounds";
                return controlFreeformTask(pkg, left, top, right, bottom);
            }
            case "tap": {
                if (parts.length != 4) return "ERR usage tap|displayId|x|y";
                final Integer displayId = parseInt(parts[1]);
                final Integer x = parseInt(parts[2]);
                final Integer y = parseInt(parts[3]);
                if (displayId == null) return "ERR invalid displayId";
                if (x == null) return "ERR invalid x";
                if (y == null) return "ERR invalid y";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) {
                    if (displayId != 0) return "ERR trusted display not owned id=" + displayId;
                    final long now = android.os.SystemClock.uptimeMillis();
                    final String down = InputInjector.touch(displayId, MotionEvent.ACTION_DOWN, x, y, now, now);
                    if (!down.startsWith("OK")) return down;
                    return InputInjector.touch(displayId, MotionEvent.ACTION_UP, x, y, now,
                            android.os.SystemClock.uptimeMillis());
                }
                final InputPoint point = session.mapInput(x, y, false);
                if (point == null) return "ERR tap outside mirrored content";
                try { return session.tap(point.x, point.y); }
                catch (Exception error) { return "ERR tap " + errorChain(error); }
            }
            case "keymap-touch":
                return keymapTouch(parts);
            case "touch": {
                final boolean keepFocus = parts.length == 8 && "keep-focus".equals(parts[7]);
                if (parts.length != 7 && !keepFocus) return "ERR usage touch|displayId|action|x|y|downTime|eventTime[|keep-focus]";
                final Integer displayId = parseInt(parts[1]);
                final Integer action = parseInt(parts[2]);
                final Integer x = parseInt(parts[3]);
                final Integer y = parseInt(parts[4]);
                final Long downTime = parseLong(parts[5]);
                final Long eventTime = parseLong(parts[6]);
                if (displayId == null) return "ERR invalid displayId";
                if (action == null || (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL)) return "ERR invalid action";
                if (x == null || y == null) return "ERR invalid coordinates";
                if (downTime == null || eventTime == null || downTime < 0L || eventTime < downTime) return "ERR invalid event time";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) {
                    if (displayId != 0) return "ERR trusted display not owned id=" + displayId;
                    return InputInjector.touch(displayId, action, x, y, downTime, eventTime);
                }
                return deliverTouch(session, action, x, y, downTime, eventTime, keepFocus);
            }
            case "key": {
                if (parts.length != 3) return "ERR usage key|displayId|keyCode";
                final Integer displayId = parseInt(parts[1]);
                final Integer keyCode = parseInt(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (keyCode == null) return "ERR invalid keyCode";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null && displayId != 0) return "ERR trusted display not owned id=" + displayId;
                final long now = android.os.SystemClock.uptimeMillis();
                try {
                    final String down = session == null
                            ? InputInjector.key(displayId, KeyEvent.ACTION_DOWN, keyCode, now, now, 0, 0)
                            : session.key(KeyEvent.ACTION_DOWN, keyCode, now, now, 0, 0);
                    if (!down.startsWith("OK")) return down;
                    return session == null
                            ? InputInjector.key(displayId, KeyEvent.ACTION_UP, keyCode, now,
                                    android.os.SystemClock.uptimeMillis(), 0, 0)
                            : session.key(KeyEvent.ACTION_UP, keyCode, now,
                                    android.os.SystemClock.uptimeMillis(), 0, 0);
                } catch (Exception error) {
                    return "ERR key " + errorChain(error);
                }
            }
            case "key-event": {
                if (parts.length != 8) return "ERR usage key-event|displayId|action|keyCode|downTime|eventTime|metaState|repeatCount";
                final Integer displayId = parseInt(parts[1]);
                final Integer action = parseInt(parts[2]);
                final Integer keyCode = parseInt(parts[3]);
                final Long downTime = parseLong(parts[4]);
                final Long eventTime = parseLong(parts[5]);
                final Integer metaState = parseInt(parts[6]);
                final Integer repeatCount = parseInt(parts[7]);
                if (displayId == null) return "ERR invalid displayId";
                if (action == null || (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP)) return "ERR invalid key action";
                if (keyCode == null || keyCode < 0) return "ERR invalid keyCode";
                if (downTime == null || eventTime == null || downTime < 0L || eventTime < downTime) {
                    return "ERR invalid key event time";
                }
                if (metaState == null || repeatCount == null || repeatCount < 0) {
                    return "ERR invalid key state";
                }
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) {
                    if (displayId != 0) return "ERR trusted display not owned id=" + displayId;
                    return InputInjector.key(
                            displayId, action, keyCode, downTime, eventTime, metaState, repeatCount);
                }
                try {
                    return session.key(action, keyCode, downTime, eventTime, metaState, repeatCount);
                } catch (Exception error) {
                    return "ERR key-event " + errorChain(error);
                }
            }
            case "pointer": {
                if (parts.length != 8) return "ERR usage pointer|displayId|action|x|y|buttons|actionButton|metaState";
                final Integer displayId = parseInt(parts[1]);
                final Integer x = parseInt(parts[3]);
                final Integer y = parseInt(parts[4]);
                final Integer buttons = parseInt(parts[5]);
                final Integer actionButton = parseInt(parts[6]);
                final Integer metaState = parseInt(parts[7]);
                final int action = InputInjector.pointerAction(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (action < 0) return "ERR invalid pointer action";
                if (x == null || y == null || x < 0 || y < 0) return "ERR invalid pointer coordinates";
                if (buttons == null || actionButton == null || metaState == null || metaState < 0) {
                    return "ERR invalid pointer state";
                }
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) return "ERR trusted display not owned id=" + displayId;
                final boolean clampToSourceEdge = action == MotionEvent.ACTION_MOVE
                        || action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL
                        || action == MotionEvent.ACTION_HOVER_EXIT;
                final InputPoint point = session.mapInput(x, y, clampToSourceEdge);
                if (point == null) return "ERR pointer outside mirrored content";
                try {
                    return session.pointer(
                            action, point.x, point.y, buttons, actionButton, metaState);
                } catch (Exception error) {
                    return "ERR pointer " + errorChain(error);
                }
            }
            case "scroll": {
                if (parts.length != 8) return "ERR usage scroll|displayId|x|y|hScroll|vScroll|buttons|metaState";
                final Integer displayId = parseInt(parts[1]);
                final Integer x = parseInt(parts[2]);
                final Integer y = parseInt(parts[3]);
                final Float hScroll = parseFloat(parts[4]);
                final Float vScroll = parseFloat(parts[5]);
                final Integer buttons = parseInt(parts[6]);
                final Integer metaState = parseInt(parts[7]);
                if (displayId == null) return "ERR invalid displayId";
                if (x == null || y == null || x < 0 || y < 0) return "ERR invalid scroll coordinates";
                if (hScroll == null || vScroll == null || !Float.isFinite(hScroll) || !Float.isFinite(vScroll)) {
                    return "ERR invalid scroll axes";
                }
                if (buttons == null || metaState == null || metaState < 0) return "ERR invalid scroll state";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) return "ERR trusted display not owned id=" + displayId;
                final InputPoint point = session.mapInput(x, y, false);
                if (point == null) return "ERR scroll outside mirrored content";
                try {
                    return session.scroll(
                            point.x, point.y, hScroll, vScroll, buttons, metaState);
                } catch (Exception error) {
                    return "ERR scroll " + errorChain(error);
                }
            }
            case "keyboard": {
                if (parts.length != 6) return "ERR usage keyboard|displayId|action|keyCode|metaState|repeatCount";
                final Integer displayId = parseInt(parts[1]);
                final Integer action = parseInt(parts[2]);
                final Integer keyCode = parseInt(parts[3]);
                final Integer metaState = parseInt(parts[4]);
                final Integer repeatCount = parseInt(parts[5]);
                if (displayId == null) return "ERR invalid displayId";
                if (action == null || (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP)) {
                    return "ERR invalid keyboard action";
                }
                if (keyCode == null || keyCode < 0) return "ERR invalid keyCode";
                if (metaState == null || metaState < 0 || repeatCount == null || repeatCount < 0) {
                    return "ERR invalid keyboard state";
                }
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) return "ERR trusted display not owned id=" + displayId;
                try {
                    return session.keyboard(action, keyCode, metaState, repeatCount);
                } catch (Exception error) {
                    return "ERR keyboard " + errorChain(error);
                }
            }
            case "release-input": {
                if (parts.length != 2) return "ERR usage release-input|displayId";
                final Integer displayId = parseInt(parts[1]);
                if (displayId == null) return "ERR invalid displayId";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) return "ERR trusted display not owned id=" + displayId;
                try {
                    return session.releaseInput();
                } catch (Exception error) {
                    return "ERR release-input " + errorChain(error);
                }
            }
            default:
                return "ERR unknown command";
        }
    }

    /** UiAutomation reports windows by real display id; a missing tree is reported explicitly. */
    static final class DisplayAccessibility {
        private static final Object LOCK = new Object();
        private static final int MAX_NODES = 300;

        // PrivateApiDetector checks targetSdk without evaluating the SDK guard below. This legacy
        // shell-only path is restricted to Android 11–15; Android 16+ uses the public service API.
        @SuppressLint("SoonBlockedPrivateApi")
        static String observe(int displayId) throws Exception {
            if (Build.VERSION.SDK_INT < 30) throw new UnsupportedOperationException("all-display accessibility requires Android 11+");
            if (Build.VERSION.SDK_INT > 35) throw new UnsupportedOperationException("Android 16+ requires the user-enabled accessibility service");
            synchronized (LOCK) {
                HandlerThread thread = new HandlerThread("Androiddesktop-accessibility-observe");
                thread.start();
                android.app.UiAutomation automation = null;
                boolean connected = false;
                try {
                    Class<?> connectionClass = Class.forName("android.app.IUiAutomationConnection");
                    Object connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
                    Constructor<?> constructor = android.app.UiAutomation.class.getDeclaredConstructor(Looper.class, connectionClass);
                    constructor.setAccessible(true);
                    automation = (android.app.UiAutomation) constructor.newInstance(thread.getLooper(), connection);
                    Method connect = android.app.UiAutomation.class.getDeclaredMethod("connect", int.class);
                    connect.setAccessible(true);
                    connect.invoke(automation, android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
                    connected = true;
                    android.accessibilityservice.AccessibilityServiceInfo info = automation.getServiceInfo();
                    info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                            | android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                    automation.setServiceInfo(info);
                    List<android.view.accessibility.AccessibilityWindowInfo> windows = automation.getWindowsOnAllDisplays().get(displayId);
                    org.json.JSONArray nodes = new org.json.JSONArray();
                    org.json.JSONArray windowInfo = new org.json.JSONArray();
                    if (windows != null) for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                        android.view.accessibility.AccessibilityNodeInfo root = window.getRoot();
                        org.json.JSONObject item = new org.json.JSONObject();
                        item.put("id", window.getId());
                        item.put("type", window.getType());
                        item.put("focused", window.isFocused());
                        item.put("has_root", root != null);
                        windowInfo.put(item);
                        if (root != null) {
                            try { appendNode(root, -1, window.getId(), nodes); }
                            finally { root.recycle(); }
                        }
                    }
                    return new org.json.JSONObject().put("display_id", displayId)
                            .put("available", nodes.length() > 0)
                            .put("reason", nodes.length() > 0 ? org.json.JSONObject.NULL : "no accessible interactive window on this display")
                            .put("windows", windowInfo).put("nodes", nodes)
                            .put("truncated", nodes.length() >= MAX_NODES).toString();
                } finally {
                    if (automation != null && connected) {
                        try {
                            Method disconnect = android.app.UiAutomation.class.getDeclaredMethod("disconnect");
                            disconnect.setAccessible(true);
                            disconnect.invoke(automation);
                        } catch (Exception ignored) { }
                    }
                    thread.quitSafely();
                }
            }
        }

        private static void appendNode(android.view.accessibility.AccessibilityNodeInfo node, int parent,
                                       int windowId, org.json.JSONArray nodes) throws Exception {
            if (nodes.length() >= MAX_NODES) return;
            final int index = nodes.length();
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            org.json.JSONObject item = new org.json.JSONObject()
                    .put("index", index).put("parent", parent).put("window_id", windowId)
                    .put("class", String.valueOf(node.getClassName()))
                    .put("package", String.valueOf(node.getPackageName()))
                    .put("resource_id", node.getViewIdResourceName())
                    .put("bounds", new org.json.JSONObject().put("left", bounds.left).put("top", bounds.top)
                            .put("right", bounds.right).put("bottom", bounds.bottom))
                    .put("clickable", node.isClickable()).put("enabled", node.isEnabled())
                    .put("focused", node.isFocused()).put("scrollable", node.isScrollable())
                    .put("password", node.isPassword());
            if (!node.isPassword()) {
                if (node.getText() != null) item.put("text", node.getText().toString());
                if (node.getContentDescription() != null) item.put("description", node.getContentDescription().toString());
            }
            nodes.put(item);
            for (int i = 0; i < node.getChildCount() && nodes.length() < MAX_NODES; i++) {
                android.view.accessibility.AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) continue;
                try { appendNode(child, index, windowId, nodes); }
                finally { child.recycle(); }
            }
        }
    }

        @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    static final class ActivityTaskRouter {
        static String taskConfiguration(int displayId, String pkg, int userId) throws Exception {
            final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, pkg, userId);
            if (task == null) return "ERR task missing";
            final android.content.res.Configuration config = (android.content.res.Configuration) task.getClass().getField("configuration").get(task);
            return "OK taskConfiguration displayId=" + displayId + " taskId=" + taskId(task) + " userId=" + userId
                    + " density=" + config.densityDpi + " fontScale=" + config.fontScale + " widthDp=" + config.screenWidthDp + " heightDp=" + config.screenHeightDp;
        }
        static void applyDisplayConfiguration(int displayId, int density, float fontScale) throws Exception {
            applyWorkspaceFontScale(fontScale);
            // Android 11-13 tasks inherit the VirtualDisplay density. Per-task density overrides
            // were added to WindowContainerTransaction in Android 14.
            if (Build.VERSION.SDK_INT < 34) return;
            final Class<?> transactionType = Class.forName("android.window.WindowContainerTransaction");
            final Class<?> tokenType = Class.forName("android.window.WindowContainerToken");
            final Object transaction = transactionType.getConstructor().newInstance();
            final Object raw = getTasks(displayId);
            if (!(raw instanceof List<?>)) throw new IllegalStateException("task list unavailable");
            int count = 0;
            for (Object item : (List<?>) raw) {
                if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                if (TASK_DISPLAY_ID.getInt(item) != displayId) continue;
                final Object token = item.getClass().getField("token").get(item);
                transactionType.getMethod("setDensityDpi", tokenType, int.class).invoke(transaction, token, density);
                count++;
            }
            if (count > 0) {
                final Object organizer = ACTIVITY_TASK_MANAGER.getClass().getMethod("getWindowOrganizerController").invoke(ACTIVITY_TASK_MANAGER);
                organizer.getClass().getMethod("applyTransaction", transactionType).invoke(organizer, transaction);
            }
        }

        private static Float savedSystemFontScale;
        private static Float workspaceFontScale;
        private static boolean workspaceVisible;
        static synchronized void setWorkspaceVisible(boolean visible, float fontScale) throws Exception {
            workspaceVisible = visible;
            if (visible) applyWorkspaceFontScale(fontScale);
            else restoreSystemFontScale();
        }
        private static float persistentPhoneFontScale() throws Exception {
            final String value = CoreSettings.read(0, "system", "font_scale");
            return value == null ? 1f : Float.parseFloat(value);
        }
        static synchronized void applyWorkspaceFontScale(float fontScale) throws Exception {
            if (!workspaceVisible) return;
            final float current = persistentPhoneFontScale();
            if (savedSystemFontScale != null && workspaceFontScale != null && Float.compare(current, workspaceFontScale) != 0) {
                savedSystemFontScale = current;
            }
            // Resizing every frame must not rewrite unchanged Settings or reconfigure every task.
            if (workspaceFontScale != null && Float.compare(workspaceFontScale, fontScale) == 0
                    && Float.compare(current, workspaceFontScale) == 0) return;
            if (savedSystemFontScale == null) {
                final String lease = CloneProvisioner.readSetting(0, "androiddesktop_font_lease_v1");
                if (lease != null) {
                    final String[] values = lease.split("\\|");
                    workspaceFontScale = Float.parseFloat(values[1]);
                    savedSystemFontScale = Float.compare(current, workspaceFontScale) == 0
                            ? Float.parseFloat(values[0]) : current;
                } else savedSystemFontScale = current;
            }
            CloneProvisioner.writeSetting(0, "androiddesktop_font_lease_v1", savedSystemFontScale + "|" + fontScale);
            CoreSettings.write(0, "system", "font_scale", Float.toString(fontScale));
            workspaceFontScale = fontScale;
            applyRuntimeFontScale(fontScale);
        }
        static void applyRuntimeFontScale(float fontScale) throws Exception {
            final android.content.res.Configuration config = new android.content.res.Configuration();
            config.fontScale = fontScale;
            ACTIVITY_TASK_MANAGER.getClass().getMethod("updateConfiguration", android.content.res.Configuration.class).invoke(ACTIVITY_TASK_MANAGER, config);
        }
        static synchronized void restoreSystemFontScale() throws Exception {
            if (savedSystemFontScale == null) {
                final String lease = CloneProvisioner.readSetting(0, "androiddesktop_font_lease_v1");
                if (lease == null) return;
                final String[] values = lease.split("\\|");
                savedSystemFontScale = Float.parseFloat(values[0]);
                workspaceFontScale = Float.parseFloat(values[1]);
            }
            final float current = persistentPhoneFontScale();
            if (workspaceFontScale != null && Float.compare(current, workspaceFontScale) == 0) {
                CoreSettings.write(0, "system", "font_scale", Float.toString(savedSystemFontScale));
            }
            final android.content.res.Configuration config = new android.content.res.Configuration();
            config.fontScale = persistentPhoneFontScale();
            ACTIVITY_TASK_MANAGER.getClass().getMethod("updateConfiguration", android.content.res.Configuration.class).invoke(ACTIVITY_TASK_MANAGER, config);
            savedSystemFontScale = null;
            workspaceFontScale = null;
            CoreSettings.delete(0, "secure", "androiddesktop_font_lease_v1");
        }
        private static final String KEY_LAUNCH_DISPLAY_ID = "android.activity.launchDisplayId";
        private static final int USER_CURRENT = -2;
        private static final Object ACTIVITY_TASK_MANAGER;
                private static final Method START_ACTIVITY_AS_USER;
                private static final Method GET_TASKS;
                private static final Field TASK_DISPLAY_ID;
        private static final Field TASK_USER_ID;
        private static final Method REMOVE_TASK;
        private static final Method SET_TASK_WINDOWING_MODE;
        private static final Method RESIZE_TASK;
        static final TaskDisplayOwnership TASK_OWNERSHIP;



        static {
            try {
                final Class<?> activityTaskManagerClass = Class.forName("android.app.ActivityTaskManager");
                final Method getService = activityTaskManagerClass.getDeclaredMethod("getService");
                getService.setAccessible(true);
                ACTIVITY_TASK_MANAGER = getService.invoke(null);
                if (ACTIVITY_TASK_MANAGER == null) {
                    throw new IllegalStateException("ActivityTaskManager service unavailable");
                }
                final Class<?> applicationThreadClass = Class.forName("android.app.IApplicationThread");
                final Class<?> iActivityTaskManagerClass = Class.forName("android.app.IActivityTaskManager");
                final Class<?> profilerInfoClass = Class.forName("android.app.ProfilerInfo");
                START_ACTIVITY_AS_USER = ACTIVITY_TASK_MANAGER.getClass().getMethod(
                        "startActivityAsUser",
                        applicationThreadClass,
                        String.class,
                        String.class,
                        Intent.class,
                        String.class,
                        IBinder.class,
                        String.class,
                        int.class,
                        int.class,
                        profilerInfoClass,
                        Bundle.class,
                        int.class
                );
                                                                GET_TASKS = resolveGetTasksMethod(ACTIVITY_TASK_MANAGER.getClass());
                TASK_DISPLAY_ID = Class.forName("android.app.TaskInfo").getDeclaredField("displayId");
                TASK_DISPLAY_ID.setAccessible(true);
                // This router runs only in the authenticated system/shell core, where hidden task
                // metadata is available. Android 15 profile 12/13 task and frame tests cover it.
                @SuppressLint("SoonBlockedPrivateApi")
                final Field taskUserId = Class.forName("android.app.TaskInfo").getDeclaredField("userId");
                TASK_USER_ID = taskUserId;
                TASK_USER_ID.setAccessible(true);

                REMOVE_TASK = ACTIVITY_TASK_MANAGER.getClass().getMethod("removeTask", int.class);
                Method setTaskWindowingMode = null;
                Method resizeTask = null;
                try {
                    setTaskWindowingMode = resolveSetTaskWindowingModeMethod(iActivityTaskManagerClass);
                } catch (NoSuchMethodException ignored) {
                    // Optional: OEMs may omit freeform task-control APIs.
                }
                try {
                    resizeTask = resolveResizeTaskMethod(iActivityTaskManagerClass);
                } catch (NoSuchMethodException ignored) {
                    // Optional: VirtualDisplay routing must remain usable without resizeTask.
                }
                SET_TASK_WINDOWING_MODE = setTaskWindowingMode;
                RESIZE_TASK = resizeTask;
                TASK_OWNERSHIP = TaskDisplayOwnership.install(ACTIVITY_TASK_MANAGER, new TaskDisplayOwnership.Restorer() {
                    @Override public boolean isDisplayValid(int displayId) {
                        final TrustedDisplaySession session = displaySession(displayId);
                        return session != null && !session.closed && !session.mirror;
                    }
                    @Override public boolean restore(int taskId, int displayId) {
                        return restoreTaskDisplay(taskId, displayId);
                    }
                    @Override public void onTaskRemoved(int displayId) {
                        TrustedDisplaySession session = displaySession(displayId);
                        if (session != null && session.direct) session.invalidateTouchOwner();
                    }
                });

            } catch (Throwable error) {
                throw new ExceptionInInitializerError(error);
            }
        }

        static String launchContentOnDisplay(String command, int displayId, String packageName, int userId, Intent intent) {
            if (findTaskOnDisplay(displayId, packageName, userId) == null) return "ERR " + command + " target task missing";
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            try {
                final int result = (Integer) START_ACTIVITY_AS_USER.invoke(ACTIVITY_TASK_MANAGER, null,
                        processPackageName(), null, intent, null, null, null, 0, 0, null, options, userId);
                if (result < 0) return "ERR " + command + " result=" + result;
                final long deadline = android.os.SystemClock.uptimeMillis() + 5_000;
                do {
                    final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName, userId);
                    // A browser's exported dispatcher may hand the intent off to its tab activity.
                    if (task != null && task.topActivity != null && packageName.equals(task.topActivity.getPackageName())) {
                        return "OK " + command + " displayId=" + displayId;
                    }
                    android.os.SystemClock.sleep(50);
                } while (android.os.SystemClock.uptimeMillis() < deadline);
                return "ERR " + command + " target activity not visible on display";
            } catch (Throwable error) {
                return "ERR " + command + " " + error.getClass().getSimpleName();
            }
        }

        static String launchRemoteDesktop(int displayId, String packageName, int userId) throws Exception {
            final Intent intent = new Intent().setComponent(new ComponentName(
                    packageName, "io.github.androiddesktop.RemoteExtendedDesktopActivity"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            intent.putExtra("remote_display_id", displayId);
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            final int result = (Integer) START_ACTIVITY_AS_USER.invoke(ACTIVITY_TASK_MANAGER, null,
                    processPackageName(), null, intent, null, null, null, 0, 0, null, options, userId);
            return result < 0 ? "ERR remote-desktop-launch result=" + result
                    : "OK remoteDesktopLaunch displayId=" + displayId + " result=" + result;
        }

        static String launchOnDisplay(int displayId, String packageName, int userId) {
            try { CloneProvisioner.ensureStartedForLaunch(userId, packageName); }
            catch (Exception error) { return "ERR clone-profile-start " + errorChain(error); }
            final Intent launchIntent = displayLaunchIntent(packageName, userId);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            // Both local output paths already animate the tile in the desktop.
            TrustedDisplaySession target = displaySession(displayId);
            if (target != null && !target.mirror && !target.replayRemoteGop) launchIntent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            final int startResult;
            try {
                startResult = (Integer) START_ACTIVITY_AS_USER.invoke(
                        ACTIVITY_TASK_MANAGER,
                        null,
                        processPackageName(),
                        null,
                        launchIntent,
                        null,
                        null,
                        null,
                        0,
                        0,
                        null,
                        options,
                        userId
                );
            } catch (Throwable error) {
                return "ERR task-launch " + errorChain(error);
            }
            if (startResult < 0) return "ERR task-launch result=" + startResult;
            final ActivityManager.RunningTaskInfo task = awaitTaskOnDisplay(displayId, packageName, userId, 5_000L);
            if (task == null) {
                return "ERR task-launch accepted result=" + startResult
                        + " but package=" + packageName + " not present on display=" + displayId;
            }
            final ComponentName top = task.topActivity;
            TASK_OWNERSHIP.own(taskId(task), displayId);
            return "OK taskLaunch displayId=" + displayId
                    + " taskId=" + taskId(task)
                    + " userId=" + userId
                    + " startResult=" + startResult
                    + " top=" + (top != null ? safe(top.flattenToShortString()) : packageName);
        }

        static String launchBackground(int displayId, String packageName, int userId) {
            final TrustedDisplaySession session = displaySession(displayId);
            if (displayId <= 0 || session == null || session.mirror || session.closed) {
                return "ERR background-launch trusted display not owned id=" + displayId;
            }
            if (!session.canLaunchBackground()) {
                return "ERR background-launch focus isolation unsupported display=" + displayId
                        + " api=" + Build.VERSION.SDK_INT;
            }
            final ActivityManager.RunningTaskInfo physicalTask;
            try {
                physicalTask = findTaskOnDisplayStrict(0, packageName, userId);
            } catch (Throwable error) {
                return "ERR background-launch task query " + errorChain(error);
            }
            if (physicalTask != null) {
                return "ERR background-launch target already on main display taskId=" + taskId(physicalTask);
            }

            try { CloneProvisioner.ensureStartedForLaunch(userId, packageName); }
            catch (Exception error) { return "ERR clone-profile-start " + errorChain(error); }

            try {
                final ActivityManager.RunningTaskInfo resumedPhysicalTask =
                        findTaskOnDisplayStrict(0, packageName, userId);
                if (resumedPhysicalTask != null) {
                    return "ERR background-launch target already on main display taskId="
                            + taskId(resumedPhysicalTask);
                }
            } catch (Throwable error) {
                return "ERR background-launch task query " + errorChain(error);
            }

            final ActivityManager.RunningTaskInfo existingTask;
            try {
                existingTask = findTaskOnDisplayStrict(displayId, packageName, userId);
            } catch (Throwable error) {
                return "ERR background-launch task query " + errorChain(error);
            }
            if (existingTask != null) {
                final TrustedDisplaySession currentSession = displaySession(displayId);
                if (currentSession != session || currentSession.closed || !currentSession.canLaunchBackground()) {
                    return "ERR background-launch display session changed id=" + displayId;
                }
                return "OK backgroundLaunch displayId=" + displayId
                        + " taskId=" + taskId(existingTask)
                        + " userId=" + userId
                        + " already=true";
            }

            final TrustedDisplaySession currentSession = displaySession(displayId);
            if (currentSession != session || currentSession.closed || !currentSession.canLaunchBackground()) {
                return "ERR background-launch display session changed id=" + displayId;
            }
            final Intent launchIntent = resolveLaunchIntent(packageName, userId);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            // Never reset or clear an existing task stack. MULTIPLE_TASK creates an independent
            // task and the display's focus flags keep it from taking the physical display's focus.
            launchIntent.setFlags(
                    (launchIntent.getFlags() & ~(
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_CLEAR_TASK
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP))
                            | Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            );
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            final int startResult;
            try {
                startResult = (Integer) START_ACTIVITY_AS_USER.invoke(
                        ACTIVITY_TASK_MANAGER,
                        null,
                        processPackageName(),
                        null,
                        launchIntent,
                        null,
                        null,
                        null,
                        0,
                        0,
                        null,
                        options,
                        userId
                );
            } catch (Throwable error) {
                return "ERR background-launch " + errorChain(error);
            }
            if (startResult < 0) return "ERR background-launch result=" + startResult;
            final ActivityManager.RunningTaskInfo task =
                    awaitTaskOnDisplay(displayId, packageName, userId, 5_000L);
            if (task == null) {
                return "ERR background-launch accepted result=" + startResult
                        + " but package=" + packageName + " not present on display=" + displayId;
            }
            final ComponentName top = task.topActivity;
            TASK_OWNERSHIP.own(taskId(task), displayId);
            return "OK backgroundLaunch displayId=" + displayId
                    + " taskId=" + taskId(task)
                    + " userId=" + userId
                    + " startResult=" + startResult
                    + " top=" + (top != null ? safe(top.flattenToShortString()) : packageName);
        }

        static String taskStatus(int displayId, String packageName, int userId) {
            final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName, userId);
            if (task == null) {
                return "ERR task-status package=" + packageName + " not present on display=" + displayId;
            }
            final ComponentName top = task.topActivity;
            final ComponentName base = task.baseActivity;
            final Intent baseIntent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? task.baseIntent : null;
            final ComponentName baseComponent = baseIntent != null ? baseIntent.getComponent() : null;
            if (top == null) {
                return "ERR task-status target=" + packageName + " top=null on display=" + displayId;
            }
            final boolean topMatches = packageName.equals(top.getPackageName());
            if (!topMatches && !taskRootBelongsToPackage(task, packageName)) {
                return "ERR task-status target=" + packageName + " root=" + safe(nodeName(base, baseComponent))
                        + " top=" + safe(top.flattenToShortString()) + " on display=" + displayId;
            }
            // A launcher trampoline can finish and leave a new task on the same
            // owned display. Follow the actual task confirmed at first draw.
            TASK_OWNERSHIP.own(taskId(task), displayId);
            final boolean redirected = !topMatches;
            return "OK taskStatus displayId=" + displayId
                    + " taskId=" + taskId(task)
                    + " target=" + packageName
                    + " root=" + safe(nodeName(base, baseComponent))
                    + " top=" + safe(top.flattenToShortString())
                    + " redirected=" + redirected;
        }

        static String moveTaskToDisplay(int sourceDisplayId, int targetDisplayId, String packageName, int userId) {
            final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(sourceDisplayId, packageName, userId);
            if (task == null) {
                final ActivityManager.RunningTaskInfo already = findTaskOnDisplay(targetDisplayId, packageName, userId);
                if (already != null) {
                    if (targetDisplayId > 0) TASK_OWNERSHIP.own(taskId(already), targetDisplayId);
                    else TASK_OWNERSHIP.forget(taskId(already));
                    return "OK taskMove taskId=" + taskId(already)
                            + " from=" + sourceDisplayId
                            + " to=" + targetDisplayId
                            + " already=true";
                }
                return "ERR task-move source task not found package=" + packageName + " display=" + sourceDisplayId;
            }
            TASK_OWNERSHIP.forget(taskId(task));
            try {
                ACTIVITY_TASK_MANAGER.getClass().getMethod("moveRootTaskToDisplay", int.class, int.class)
                        .invoke(ACTIVITY_TASK_MANAGER, taskId(task), targetDisplayId);
            } catch (Throwable error) {
                TASK_OWNERSHIP.own(taskId(task), sourceDisplayId);
                return "ERR task-move " + errorChain(error);
            }
            final ActivityManager.RunningTaskInfo moved = awaitTaskOnDisplay(targetDisplayId, packageName, userId, 5_000L);
            if (moved == null) {
                return "ERR task-move package=" + packageName + " not present on target display=" + targetDisplayId;
            }
            if (targetDisplayId > 0) TASK_OWNERSHIP.own(taskId(moved), targetDisplayId);
            return "OK taskMove taskId=" + taskId(moved) + " from=" + sourceDisplayId + " to=" + targetDisplayId;
        }

        private static boolean restoreTaskDisplay(int ownedTaskId, int displayId) {
            final TrustedDisplaySession session = displaySession(displayId);
            if (session == null || session.closed || session.mirror) return false;
            try {
                final List<?> tasks = (List<?>) getTasks(-1);
                for (Object item : tasks) {
                    if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                    final ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                    if (taskId(task) != ownedTaskId) continue;
                    final int source = TASK_DISPLAY_ID.getInt(task);
                    if (source == displayId) return true;
                    ACTIVITY_TASK_MANAGER.getClass().getMethod("moveRootTaskToDisplay", int.class, int.class)
                            .invoke(ACTIVITY_TASK_MANAGER, ownedTaskId, displayId);
                    applyDisplayConfiguration(displayId, session.density, session.fontScale);
                    session.requestSyncFrame();
                    System.out.println("task-display-restored taskId=" + ownedTaskId + " from=" + source + " to=" + displayId);
                    return true;
                }
            } catch (Exception error) {
                System.err.println("task-display-restore-error taskId=" + ownedTaskId + " " + errorChain(error));
            }
            return false;
        }

                static String launchFreeform(String packageName, Rect requestedBounds) {
            final Intent launchIntent = resolveLaunchIntent(packageName, 0);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            final int startResult;
            try {
                startResult = (Integer) START_ACTIVITY_AS_USER.invoke(
                        ACTIVITY_TASK_MANAGER,
                        null,
                        processPackageName(),
                        null,
                        launchIntent,
                        null,
                        null,
                        null,
                        0,
                        0,
                        null,
                        null,
                        USER_CURRENT
                );
            } catch (Throwable error) {
                return "ERR system-start " + errorChain(error);
            }
            if (startResult < 0) return "ERR system-start result=" + startResult;
            final ActivityManager.RunningTaskInfo task = awaitTaskOnDisplay(0, packageName, 0, 4_000L);
            if (task == null) return "ERR system-start task unavailable package=" + packageName;
            final int taskId = taskId(task);
            if (SET_TASK_WINDOWING_MODE == null || RESIZE_TASK == null) {
                return "ERR system-freeform-control unavailable setWindowing=" + (SET_TASK_WINDOWING_MODE != null)
                        + " resizeTask=" + (RESIZE_TASK != null);
            }
            try {
                invokeSetTaskWindowingMode(taskId, 5);
                RESIZE_TASK.invoke(ACTIVITY_TASK_MANAGER, taskId, new Rect(requestedBounds), 1);
            } catch (Throwable error) {
                return "ERR system-freeform-control taskId=" + taskId + " " + errorChain(error);
            }
            final long deadline = android.os.SystemClock.uptimeMillis() + 2_500L;
            ActivityManager.RunningTaskInfo observed = task;
            int mode = taskWindowingMode(observed);
            Rect bounds = taskBounds(observed);
            while (android.os.SystemClock.uptimeMillis() < deadline && mode != 5) {
                android.os.SystemClock.sleep(40L);
                final ActivityManager.RunningTaskInfo current = findTaskOnDisplay(0, packageName, 0);
                if (current != null) observed = current;
                mode = taskWindowingMode(observed);
                bounds = taskBounds(observed);
            }
            if (mode != 5) {
                return "ERR system-freeform-not-honored taskId=" + taskId + " mode=" + mode
                        + " bounds=" + (bounds != null ? bounds.flattenToString() : "unknown")
                        + " requested=" + requestedBounds.flattenToString();
            }
            return "OK systemFreeform taskId=" + taskId + " mode=" + mode
                    + " bounds=" + (bounds != null ? bounds.flattenToString() : "unknown")
                    + " requested=" + requestedBounds.flattenToString()
                    + " startResult=" + startResult;
        }

        private static void invokeSetTaskWindowingMode(int taskId, int windowingMode) throws Exception {
            if (SET_TASK_WINDOWING_MODE.getParameterCount() == 3) {
                SET_TASK_WINDOWING_MODE.invoke(ACTIVITY_TASK_MANAGER, taskId, windowingMode, true);
            } else {
                SET_TASK_WINDOWING_MODE.invoke(ACTIVITY_TASK_MANAGER, taskId, windowingMode);
            }
        }

        private static int taskWindowingMode(ActivityManager.RunningTaskInfo task) {
            try {
                                final Field configurationField = task.getClass().getField("configuration");
                configurationField.setAccessible(true);
                final Object configuration = configurationField.get(task);
                final Field field = configuration.getClass().getField("windowConfiguration");
                field.setAccessible(true);
                final Object windowConfiguration = field.get(configuration);
                final Method getter = windowConfiguration.getClass().getMethod("getWindowingMode");
                return (Integer) getter.invoke(windowConfiguration);
            } catch (Throwable error) {
                return -1;
            }
        }

        private static Rect taskBounds(ActivityManager.RunningTaskInfo task) {
            try {
                                final Field configurationField = task.getClass().getField("configuration");
                configurationField.setAccessible(true);
                final Object configuration = configurationField.get(task);
                final Field field = configuration.getClass().getField("windowConfiguration");
                field.setAccessible(true);
                final Object windowConfiguration = field.get(configuration);
                final Method getter = windowConfiguration.getClass().getMethod("getBounds");
                final Object value = getter.invoke(windowConfiguration);
                return value instanceof Rect ? new Rect((Rect) value) : null;
            } catch (Throwable error) {
                return null;
            }
        }
        static int removeTasksOnDisplay(int displayId) {
            TASK_OWNERSHIP.forgetDisplay(displayId);
            try {
                final Object raw = getTasks(displayId);
                if (!(raw instanceof List<?>)) return 0;
                int removed = 0;
                for (Object item : (List<?>) raw) {
                    if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                    final ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                    if (TASK_DISPLAY_ID.getInt(task) != displayId) continue;
                    final Object result = REMOVE_TASK.invoke(ACTIVITY_TASK_MANAGER, taskId(task));
                    if (!(result instanceof Boolean) || (Boolean) result) removed++;
                }
                return removed;
            } catch (Throwable error) {
                System.err.println("task-cleanup-error display=" + displayId + " " + errorChain(error));
                return 0;
            }
        }

        /**
         * Waits until no task is hosted on {@code displayId}. The window manager and input method
         * service drop a virtual display's windows asynchronously, so the caller must observe the
         * display draining before releasing the VirtualDisplay that owns the id.
         */
        static boolean awaitDisplayCleared(int displayId, long timeoutMs) {
            final long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
            while (true) {
                if (countTasksOnDisplay(displayId) == 0) return true;
                if (android.os.SystemClock.uptimeMillis() >= deadline) {
                    return false;
                }
                android.os.SystemClock.sleep(40L);
            }
        }

        private static int countTasksOnDisplay(int displayId) {
            try {
                final Object raw = getTasks(displayId);
                if (!(raw instanceof List<?>)) return 0;
                int count = 0;
                for (Object item : (List<?>) raw) {
                    if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                    if (TASK_DISPLAY_ID.getInt((ActivityManager.RunningTaskInfo) item) != displayId) continue;
                    count++;
                }
                return count;
            } catch (Throwable error) {
                return 0;
            }
        }

        private static int taskId(ActivityManager.RunningTaskInfo task) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return task.taskId;
            }
            return task.id;
        }
        private static Intent displayLaunchIntent(String packageName, int userId) {
            // AOSP DocumentsUI's launcher restores a recent Files task, even on
            // another display. Its exported MAIN activity accepts a separate task.
            if (packageName.equals("com.android.documentsui") || packageName.equals("com.google.android.documentsui")) {
                Intent files = new Intent(Intent.ACTION_MAIN).setClassName(
                        packageName, "com.android.documentsui.files.FilesActivity");
                try {
                    PackageManager pm = contextForUser(userId).getPackageManager();
                    android.content.pm.ResolveInfo target = pm.resolveActivity(files, 0);
                    if (target != null && target.activityInfo != null && target.activityInfo.exported) {
                        return files.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
                    }
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException("cannot resolve Files activity", error);
                }
            }
            Intent launch = resolveLaunchIntent(packageName, userId);
            return launch == null ? null : launch.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        }

        private static Intent resolveLaunchIntent(String packageName, int userId) {
            try {
                final Context userContext = contextForUser(userId);
                final PackageManager packageManager = userContext.getPackageManager();
                Intent intent = packageManager.getLaunchIntentForPackage(packageName);
                if (intent == null) intent = packageManager.getLeanbackLaunchIntentForPackage(packageName);
                return intent;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("cannot resolve launcher for user=" + userId, error);
            }
        }

        private static Method resolveSetTaskWindowingModeMethod(Class<?> serviceClass) throws NoSuchMethodException {
            for (Method method : serviceClass.getMethods()) {
                if (!"setTaskWindowingMode".equals(method.getName())) continue;
                final Class<?>[] types = method.getParameterTypes();
                if (types.length == 2 && types[0] == int.class && types[1] == int.class) { method.setAccessible(true); return method; }
                if (types.length == 3 && types[0] == int.class && types[1] == int.class && types[2] == boolean.class) { method.setAccessible(true); return method; }
            }
            throw new NoSuchMethodException("setTaskWindowingMode(int,int[,boolean])");
        }

        private static Method resolveResizeTaskMethod(Class<?> serviceClass) throws NoSuchMethodException {
            for (Method method : serviceClass.getMethods()) {
                if (!"resizeTask".equals(method.getName())) continue;
                final Class<?>[] types = method.getParameterTypes();
                if (types.length == 3 && types[0] == int.class && Rect.class.isAssignableFrom(types[1]) && types[2] == int.class) { method.setAccessible(true); return method; }
            }
            throw new NoSuchMethodException("resizeTask(int,Rect,int)");
        }
        private static Method resolveGetTasksMethod(Class<?> serviceClass) throws NoSuchMethodException {
            try {
                return serviceClass.getMethod("getTasks", int.class, boolean.class, boolean.class, int.class);
            } catch (NoSuchMethodException fourArgumentSignatureMissing) {
                return serviceClass.getMethod("getTasks", int.class, boolean.class, boolean.class);
            }
        }

        private static Object getTasks(int displayId) throws Exception {
            if (GET_TASKS.getParameterCount() == 4) {
                return GET_TASKS.invoke(ACTIVITY_TASK_MANAGER, 64, false, true, displayId);
            }
            return GET_TASKS.invoke(ACTIVITY_TASK_MANAGER, 64, false, true);
        }

        private static ActivityManager.RunningTaskInfo findTaskOnDisplay(int displayId, String packageName, int userId) {
            try {
                return findTaskOnDisplayStrict(displayId, packageName, userId);
            } catch (Throwable error) {
                System.err.println("task-query-error " + errorChain(error));
            }
            return null;
        }

        private static ActivityManager.RunningTaskInfo findTaskOnDisplayStrict(
                int displayId, String packageName, int userId
        ) throws Exception {
            final Object raw = getTasks(displayId);
            if (!(raw instanceof List<?>)) {
                throw new IllegalStateException("task list unavailable for display=" + displayId);
            }
            for (Object item : (List<?>) raw) {
                if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                final ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                if (TASK_DISPLAY_ID.getInt(task) != displayId) continue;
                if (TASK_USER_ID.getInt(task) != userId) continue;
                if (belongsToPackage(task, packageName)) return task;
            }
            return null;
        }

        // Never move a surviving app from the phone or replace another task.
        static boolean canRelaunch(int displayId, String packageName, int userId) throws Exception {
            final List<?> tasks = (List<?>) getTasks(-1);
            for (Object item : tasks) {
                if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                if (TASK_DISPLAY_ID.getInt(task) == displayId ||
                        (TASK_USER_ID.getInt(task) == userId && belongsToPackage(task, packageName))) return false;
            }
            return true;
        }

        static boolean isTaskOnDisplay(int displayId, String packageName, int userId) {
            return findTaskOnDisplay(displayId, packageName, userId) != null;
        }

        private static ActivityManager.RunningTaskInfo awaitTaskOnDisplay(int displayId, String packageName, int userId, long timeoutMs) {
            final long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
            do {
                final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName, userId);
                if (task != null) return task;
                android.os.SystemClock.sleep(25L);
            } while (android.os.SystemClock.uptimeMillis() < deadline);
            return findTaskOnDisplay(displayId, packageName, userId);
        }

        private static boolean belongsToPackage(ActivityManager.RunningTaskInfo task, String packageName) {
            if (task.topActivity != null && packageName.equals(task.topActivity.getPackageName())) return true;
            return taskRootBelongsToPackage(task, packageName);
        }

        private static boolean taskRootBelongsToPackage(ActivityManager.RunningTaskInfo task, String packageName) {
            if (task.baseActivity != null && packageName.equals(task.baseActivity.getPackageName())) return true;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
            final Intent baseIntent = task.baseIntent;
            final ComponentName component = baseIntent != null ? baseIntent.getComponent() : null;
            return component != null && packageName.equals(component.getPackageName());
        }

        private static String nodeName(ComponentName activity, ComponentName intentComponent) {
            final ComponentName node = activity != null ? activity : intentComponent;
            return node != null ? node.flattenToShortString() : "null";
        }
    }

    private static String keymapTouch(String[] parts) {
        final int count = (parts.length - 5) / 3;
        if (count < 1 || count > 16 || parts.length != 5 + count * 3) return "ERR invalid pointer count";
        final Integer display = parseInt(parts[1]);
        final Integer action = parseInt(parts[2]);
        final Long down = parseLong(parts[3]);
        final Long time = parseLong(parts[4]);
        if (display == null || action == null || down == null || time == null || down < 0 || time < down)
            return "ERR invalid keymap event";
        final int masked = action & MotionEvent.ACTION_MASK;
        final int index = action >>> MotionEvent.ACTION_POINTER_INDEX_SHIFT;
        final boolean pointer = masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP;
        if (pointer ? count < 2 || index >= count
                : index != 0 || masked > MotionEvent.ACTION_CANCEL ||
                (count > 1 && (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_UP)))
            return "ERR invalid keymap action";
        final TrustedDisplaySession session = displaySession(display);
        if (session == null || session.mirror) return "ERR keymap requires an owned virtual display";
        if (masked == MotionEvent.ACTION_DOWN && !session.hasTouchOwner()) return "ERR task-ended";
        final MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        final MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        int used = 0;
        for (int i = 0; i < count; i++) {
            final int base = 5 + 3 * i;
            final Integer id = parseInt(parts[base]);
            final Integer x = parseInt(parts[base + 1]);
            final Integer y = parseInt(parts[base + 2]);
            if (id == null || id < 0 || id >= 16 || (used & (1 << id)) != 0 || x == null || y == null)
                return "ERR invalid keymap pointer";
            used |= 1 << id;
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = id;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = x;
            coords[i].y = y;
            coords[i].size = 1f;
            coords[i].pressure = masked == MotionEvent.ACTION_CANCEL || masked == MotionEvent.ACTION_UP ||
                    (masked == MotionEvent.ACTION_POINTER_UP && i == index) ? 0f : 1f;
        }
        synchronized (session) {
            if (session.closed) return "ERR display session closed";
            final MotionEvent event = MotionEvent.obtain(down, time, action, count, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            return InputInjector.inject(event, session.inputSourceDisplayId)
                    ? "OK keymap-touch" : "ERR keymap injection rejected";
        }
    }

    static final class InputPoint {
        final int x;
        final int y;

        InputPoint(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    static final class InputInjector {
        private static final int INJECT_ASYNC = 0;
        private static final int INJECT_WAIT_FOR_FINISH = 2;
        private static final int MOUSE_BUTTON_MASK = MotionEvent.BUTTON_PRIMARY
                | MotionEvent.BUTTON_SECONDARY
                | MotionEvent.BUTTON_TERTIARY
                | MotionEvent.BUTTON_BACK
                | MotionEvent.BUTTON_FORWARD;
        private static final Object INPUT_MANAGER;
        private static final Method SET_DISPLAY_ID;
        private static final Method SET_ACTION_BUTTON;
        private static final Method INJECT_INPUT_EVENT;
        private static final Map<Integer, HeldState> HELD_STATES = new HashMap<>();

        static {
            try {
                // The shell process has a system context but no application singleton.
                final Class<?> inputManagerClass = android.hardware.input.InputManager.class;
                INPUT_MANAGER = ShellContext.INSTANCE.getSystemService(Context.INPUT_SERVICE);
                final Class<?> inputEventClass = Class.forName("android.view.InputEvent");
                SET_DISPLAY_ID = inputEventClass.getDeclaredMethod("setDisplayId", int.class);
                SET_DISPLAY_ID.setAccessible(true);
                SET_ACTION_BUTTON = MotionEvent.class.getDeclaredMethod("setActionButton", int.class);
                SET_ACTION_BUTTON.setAccessible(true);
                INJECT_INPUT_EVENT = inputManagerClass.getMethod("injectInputEvent", inputEventClass, int.class);
                INJECT_INPUT_EVENT.setAccessible(true);
            } catch (Throwable error) {
                throw new ExceptionInInitializerError(error);
            }
        }

        private static final class HeldKey {
            final long downTime;

            HeldKey(long downTime) {
                this.downTime = downTime;
            }
        }

        private static final class HeldState {
            long downTime;
            int buttons;
            boolean upPending;
            boolean hoverExitPending;
            boolean hovering;
            int x;
            int y;
            final Map<Integer, HeldKey> keys = new LinkedHashMap<>();
        }

        static int pointerAction(String value) {
            switch (value) {
                case "DOWN": return MotionEvent.ACTION_DOWN;
                case "UP": return MotionEvent.ACTION_UP;
                case "MOVE": return MotionEvent.ACTION_MOVE;
                case "CANCEL": return MotionEvent.ACTION_CANCEL;
                case "HOVER_ENTER": return MotionEvent.ACTION_HOVER_ENTER;
                case "HOVER_MOVE": return MotionEvent.ACTION_HOVER_MOVE;
                case "HOVER_EXIT": return MotionEvent.ACTION_HOVER_EXIT;
                default: return -1;
            }
        }

        static String touch(int displayId, int action, int x, int y, long downTime, long eventTime) {
            return touch(displayId, action, x, y, downTime, eventTime, false);
        }

        static String touch(int displayId, int action, int x, int y, long downTime, long eventTime, boolean waitForFinish) {
            return touch(displayId, action, x, y, downTime, eventTime, waitForFinish, false);
        }

        // AOSP MotionEvent.FLAG_NO_FOCUS_CHANGE (API 31). Without it a second
        // display can clear the first app's pressed state before ACTION_UP.
        private static final int NO_FOCUS_CHANGE = 0x40;

        static String touch(int displayId, int action, int x, int y, long downTime, long eventTime,
                            boolean waitForFinish, boolean keepFocus) {
            final MotionEvent event;
            if (keepFocus && action == MotionEvent.ACTION_DOWN && Build.VERSION.SDK_INT >= 31) {
                MotionEvent.PointerProperties finger = new MotionEvent.PointerProperties();
                finger.id = 0;
                finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
                MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
                point.x = x;
                point.y = y;
                point.size = point.pressure = 1f;
                event = MotionEvent.obtain(downTime, eventTime, action, 1,
                        new MotionEvent.PointerProperties[]{finger}, new MotionEvent.PointerCoords[]{point},
                        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, NO_FOCUS_CHANGE);
            } else {
                event = MotionEvent.obtain(downTime, eventTime, action, Math.max(0, x), Math.max(0, y), 0);
            }
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                SET_DISPLAY_ID.invoke(event, displayId);
                final Object injected = INJECT_INPUT_EVENT.invoke(INPUT_MANAGER, event,
                        waitForFinish ? INJECT_WAIT_FOR_FINISH : INJECT_ASYNC);
                return Boolean.TRUE.equals(injected) ? "OK touch" : "ERR touch injection rejected";
            } catch (Throwable error) {
                return "ERR touch injection " + errorChain(error);
            } finally {
                event.recycle();
            }
        }

        static synchronized String pointer(
                int displayId, int targetDisplayId, int action, int x, int y,
                int buttons, int actionButton, int metaState
        ) {
            if (!validButtons(buttons) || (actionButton != 0 && !validButton(actionButton))) {
                return "ERR invalid pointer buttons";
            }
            HeldState state = HELD_STATES.computeIfAbsent(displayId, ignored -> new HeldState());
            final long now = android.os.SystemClock.uptimeMillis();
            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    if (actionButton == 0) return "ERR pointer down requires actionButton";
                    if (state.upPending) return "ERR pointer up pending";
                    final int expected = state.buttons | actionButton;
                    if (buttons != expected) return "ERR pointer button state mismatch";
                    final boolean first = state.buttons == 0;
                    if (first && !injectMouse(targetDisplayId, now, now, MotionEvent.ACTION_DOWN, x, y, metaState, buttons, 0)) {
                        return "ERR pointer down injection rejected";
                    }
                    if (first) {
                        state.downTime = now;
                        state.hovering = false;
                        state.hoverExitPending = false;
                    }
                    state.buttons = buttons;
                    state.x = x;
                    state.y = y;
                    if (!injectMouse(targetDisplayId, state.downTime, now, MotionEvent.ACTION_BUTTON_PRESS, x, y, metaState, buttons, actionButton)) {
                        return "ERR pointer button press injection rejected";
                    }
                    return "OK pointer action=DOWN buttons=" + state.buttons;
                }
                case MotionEvent.ACTION_UP: {
                    if (actionButton == 0) return "ERR pointer up requires actionButton";
                    if ((state.buttons & actionButton) == 0) return "ERR pointer button is not held";
                    final int remaining = state.buttons & ~actionButton;
                    if (buttons != remaining) return "ERR pointer button state mismatch";
                    final long downTime = state.downTime != 0L ? state.downTime : now;
                    if (!injectMouse(targetDisplayId, downTime, now, MotionEvent.ACTION_BUTTON_RELEASE, x, y, metaState, remaining, actionButton)) {
                        return "ERR pointer button release injection rejected";
                    }
                    state.buttons = remaining;
                    state.x = x;
                    state.y = y;
                    if (remaining == 0) {
                        state.upPending = true;
                        if (!injectMouse(targetDisplayId, downTime, now, MotionEvent.ACTION_UP, x, y, metaState, 0, 0)) {
                            return "ERR pointer up pending";
                        }
                        state.upPending = false;
                        state.downTime = 0L;
                    }
                    return "OK pointer action=UP buttons=" + state.buttons;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (actionButton != 0) return "ERR pointer move rejects actionButton";
                    if (state.buttons == 0 || buttons != state.buttons) return "ERR pointer button state mismatch";
                    state.x = x;
                    state.y = y;
                    if (!injectMouse(targetDisplayId, state.downTime, now, MotionEvent.ACTION_MOVE, x, y, metaState, buttons, 0)) {
                        return "ERR pointer move injection rejected";
                    }
                    return "OK pointer action=MOVE buttons=" + state.buttons;
                }
                case MotionEvent.ACTION_CANCEL: {
                    if (actionButton != 0 || buttons != 0) return "ERR pointer cancel requires no buttons";
                    final boolean injected = injectMouse(targetDisplayId, state.downTime != 0L ? state.downTime : now,
                            now, MotionEvent.ACTION_CANCEL, x, y, metaState, 0, 0);
                    if (!injected) return "ERR pointer cancel injection rejected";
                    state.x = x;
                    state.y = y;
                    state.buttons = 0;
                    state.upPending = false;
                    state.downTime = 0L;
                    state.hovering = false;
                    return "OK pointer action=CANCEL";
                }
                case MotionEvent.ACTION_HOVER_ENTER:
                case MotionEvent.ACTION_HOVER_MOVE:
                case MotionEvent.ACTION_HOVER_EXIT: {
                    if (actionButton != 0 || buttons != 0) return "ERR hover requires no buttons";
                    state.x = x;
                    state.y = y;
                    // HOVER_MOVE establishes hover when absent and updates it when present.
                    // The display may already have a hovering injected pointer from another capture.
                    final int hoverAction = action == MotionEvent.ACTION_HOVER_ENTER
                            ? MotionEvent.ACTION_HOVER_MOVE : action;
                    if (!injectMouse(targetDisplayId, 0L, now, hoverAction, x, y, metaState, 0, 0)) {
                        if (action == MotionEvent.ACTION_HOVER_EXIT) state.hoverExitPending = true;
                        return "ERR pointer hover injection rejected";
                    }
                    state.hoverExitPending = false;
                    state.hovering = action != MotionEvent.ACTION_HOVER_EXIT;
                    return "OK pointer action=" + actionName(action);
                }
                default:
                    return "ERR invalid pointer action";
            }
        }

        static synchronized String scroll(
                int displayId, int targetDisplayId, int x, int y,
                float hScroll, float vScroll, int buttons, int metaState
        ) {
            if (!validButtons(buttons)) return "ERR invalid scroll buttons";
            final HeldState state = HELD_STATES.computeIfAbsent(displayId, ignored -> new HeldState());
            if (buttons != state.buttons) return "ERR scroll button state mismatch";
            state.x = x;
            state.y = y;
            final long now = android.os.SystemClock.uptimeMillis();
            final MotionEvent.PointerProperties properties = pointerProperties();
            final MotionEvent.PointerCoords coordinates = pointerCoordinates(x, y);
            coordinates.setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll);
            coordinates.setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
            final MotionEvent event = MotionEvent.obtain(
                    state.downTime,
                    now,
                    MotionEvent.ACTION_SCROLL,
                    1,
                    new MotionEvent.PointerProperties[]{properties},
                    new MotionEvent.PointerCoords[]{coordinates},
                    metaState,
                    buttons,
                    1f,
                    1f,
                    0,
                    0,
                    InputDevice.SOURCE_MOUSE,
                    0
            );
            if (!inject(event, targetDisplayId)) return "ERR scroll injection rejected";
            return "OK scroll h=" + hScroll + " v=" + vScroll + " buttons=" + buttons;
        }

        static synchronized String keyboard(
                int displayId, int targetDisplayId, int action, int keyCode, int metaState, int repeatCount
        ) {
            final HeldState state = HELD_STATES.computeIfAbsent(displayId, ignored -> new HeldState());
            final long now = android.os.SystemClock.uptimeMillis();
            final HeldKey held = state.keys.get(keyCode);
            final long downTime = held != null ? held.downTime : now;
            if (!injectKey(targetDisplayId, action, keyCode, downTime, now, metaState, repeatCount)) {
                return "ERR keyboard injection rejected";
            }
            if (action == KeyEvent.ACTION_DOWN) {
                state.keys.put(keyCode, new HeldKey(downTime));
            } else {
                state.keys.remove(keyCode);
            }
            return "OK keyboard action=" + (action == KeyEvent.ACTION_DOWN ? "DOWN" : "UP")
                    + " keyCode=" + keyCode
                    + " repeat=" + repeatCount;
        }

        static synchronized String release(int displayId, int targetDisplayId) {
            final HeldState state = HELD_STATES.get(displayId);
            if (state == null) return "OK releaseInput keys=0 buttons=0";
            final long now = android.os.SystemClock.uptimeMillis();
            boolean injected = true;
            final int keyCount = state.keys.size();
            final Iterator<Map.Entry<Integer, HeldKey>> keys = state.keys.entrySet().iterator();
            while (keys.hasNext()) {
                final Map.Entry<Integer, HeldKey> entry = keys.next();
                final HeldKey held = entry.getValue();
                if (injectKey(targetDisplayId, KeyEvent.ACTION_UP, entry.getKey(), held.downTime, now, 0, 0)) {
                    keys.remove();
                } else {
                    injected = false;
                }
            }

            final int buttonCount = Integer.bitCount(state.buttons);
            while (state.buttons != 0) {
                final int button = Integer.lowestOneBit(state.buttons);
                final int remaining = state.buttons & ~button;
                if (!injectMouse(targetDisplayId, state.downTime != 0L ? state.downTime : now, now,
                        MotionEvent.ACTION_BUTTON_RELEASE, state.x, state.y, 0, remaining, button)) {
                    injected = false;
                    break;
                }
                state.buttons = remaining;
            }
            if (state.buttons == 0 && state.downTime != 0L) state.upPending = true;
            if (state.upPending) {
                if (injectMouse(targetDisplayId, state.downTime, now,
                        MotionEvent.ACTION_UP, state.x, state.y, 0, 0, 0)) {
                    state.upPending = false;
                    state.downTime = 0L;
                } else {
                    injected = false;
                }
            }
            if (state.hovering || state.hoverExitPending) {
                if (!injectMouse(targetDisplayId, 0L, now, MotionEvent.ACTION_HOVER_EXIT, state.x, state.y, 0, 0, 0)) {
                    state.hoverExitPending = true;
                    injected = false;
                } else {
                    state.hoverExitPending = false;
                    state.hovering = false;
                }
            }
            final boolean clean = state.keys.isEmpty()
                    && state.buttons == 0
                    && !state.upPending
                    && !state.hoverExitPending;
            if (clean) {
                HELD_STATES.remove(displayId);
            }
            return injected && clean
                    ? "OK releaseInput keys=" + keyCount + " buttons=" + buttonCount
                    : "ERR release-input injection rejected keys=" + keyCount + " buttons=" + buttonCount;
        }

        static String key(int displayId, int action, int keyCode, long downTime, long eventTime, int metaState, int repeatCount) {
            if (!injectKey(displayId, action, keyCode, downTime, eventTime, metaState, repeatCount)) {
                return "ERR key injection rejected";
            }
            return "OK key";
        }

        private static boolean injectKey(
                int displayId, int action, int keyCode, long downTime, long eventTime, int metaState, int repeatCount
        ) {
            final KeyEvent event = new KeyEvent(
                    downTime,
                    eventTime,
                    action,
                    keyCode,
                    repeatCount,
                    metaState,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0,
                    KeyEvent.FLAG_FROM_SYSTEM,
                    InputDevice.SOURCE_KEYBOARD
            );
            try {
                SET_DISPLAY_ID.invoke(event, displayId);
                final Object injected = INJECT_INPUT_EVENT.invoke(INPUT_MANAGER, event, INJECT_ASYNC);
                return Boolean.TRUE.equals(injected);
            } catch (Throwable error) {
                System.err.println("key-injection-error display=" + displayId + " " + errorChain(error));
                return false;
            }
        }

        private static boolean injectMouse(
                int displayId, long downTime, long eventTime, int action, int x, int y,
                int metaState, int buttons, int actionButton
        ) {
            final MotionEvent event = MotionEvent.obtain(
                    downTime,
                    eventTime,
                    action,
                    1,
                    new MotionEvent.PointerProperties[]{pointerProperties()},
                    new MotionEvent.PointerCoords[]{pointerCoordinates(x, y)},
                    metaState,
                    buttons,
                    1f,
                    1f,
                    0,
                    0,
                    InputDevice.SOURCE_MOUSE,
                    0
            );
            if (actionButton != 0) {
                try {
                    SET_ACTION_BUTTON.invoke(event, actionButton);
                } catch (Throwable error) {
                    event.recycle();
                    System.err.println("mouse-action-button-error " + errorChain(error));
                    return false;
                }
            }
            return inject(event, displayId);
        }

        private static boolean inject(MotionEvent event, int displayId) {
            try {
                if (displayId >= 0) SET_DISPLAY_ID.invoke(event, displayId);
                final Object injected = INJECT_INPUT_EVENT.invoke(INPUT_MANAGER, event, INJECT_ASYNC);
                return Boolean.TRUE.equals(injected);
            } catch (Throwable error) {
                System.err.println("input-injection-error display=" + displayId + " " + errorChain(error));
                return false;
            } finally {
                event.recycle();
            }
        }

        private static MotionEvent.PointerProperties pointerProperties() {
            final MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
            properties.id = 0;
            properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            return properties;
        }

        private static MotionEvent.PointerCoords pointerCoordinates(int x, int y) {
            final MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
            coordinates.x = x;
            coordinates.y = y;
            coordinates.pressure = 1f;
            coordinates.size = 1f;
            return coordinates;
        }

        private static boolean validButtons(int buttons) {
            return buttons >= 0 && (buttons & ~MOUSE_BUTTON_MASK) == 0;
        }

        private static boolean validButton(int button) {
            return button != 0 && (button & (button - 1)) == 0 && validButtons(button);
        }

        private static String actionName(int action) {
            if (action == MotionEvent.ACTION_HOVER_ENTER) return "HOVER_ENTER";
            if (action == MotionEvent.ACTION_HOVER_MOVE) return "HOVER_MOVE";
            return "HOVER_EXIT";
        }
    }
    static final class ShellContext extends ContextWrapper {

        static final ShellContext INSTANCE = new ShellContext(resolveBaseContext());

        private ShellContext(Context base) {
            super(base);
        }

        private static Context resolveBaseContext() {
            final List<String> failures = new ArrayList<>(2);
            try {
                final Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
                final Method currentMethod = activityThreadClass.getDeclaredMethod("currentActivityThread");
                currentMethod.setAccessible(true);
                final Object currentThread = currentMethod.invoke(null);
                final Context currentContext = getSystemContext(activityThreadClass, currentThread);
                if (currentContext != null) return currentContext;
                failures.add("currentActivityThread=null-or-no-system-context");
            } catch (Throwable error) {
                failures.add("currentActivityThread=" + errorChain(error));
            }

            try {
                final Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
                final Method systemMainMethod = activityThreadClass.getDeclaredMethod("systemMain");
                systemMainMethod.setAccessible(true);
                final Object systemThread = systemMainMethod.invoke(null);
                final Context systemContext = getSystemContext(activityThreadClass, systemThread);
                if (systemContext != null) return systemContext;
                failures.add("systemMain=null-or-no-system-context");
            } catch (Throwable error) {
                failures.add("systemMain=" + errorChain(error));
            }

            throw new IllegalStateException(
                    "shell-context-init uid=" + Process.myUid() + " attempts=" + String.join(" | ", failures));
        }

        private static Context getSystemContext(Class<?> activityThreadClass, Object activityThread) throws Exception {
            if (activityThread == null) return null;
            final Method getSystemContextMethod = activityThreadClass.getDeclaredMethod("getSystemContext");
            getSystemContextMethod.setAccessible(true);
            final Object context = getSystemContextMethod.invoke(activityThread);
            return context instanceof Context ? (Context) context : null;
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public String getPackageName() {
            return processPackageName();
        }

        @Override
        public String getOpPackageName() {
            return processPackageName();
        }

        @Override
        public ApplicationInfo getApplicationInfo() {
            final ApplicationInfo info = new ApplicationInfo();
            info.packageName = processPackageName();
            info.uid = Process.myUid();
            return info;
        }

        @TargetApi(31)
        @Override
        public AttributionSource getAttributionSource() {
            if (Build.VERSION.SDK_INT < 31) return null;
            final AttributionSource.Builder builder = new AttributionSource.Builder(Process.myUid())
                    .setPackageName(processPackageName());
            if (Build.VERSION.SDK_INT >= 34) builder.setPid(Process.myPid());
            return builder.build();
        }
    }
    private static void releaseAllDisplays() {
        final List<TrustedDisplaySession> sessions;
        synchronized (DISPLAY_SESSIONS) {
            sessions = new ArrayList<>(DISPLAY_SESSIONS.values());
            DISPLAY_SESSIONS.clear();
        }
        for (TrustedDisplaySession session : sessions) {
            if (!session.mirror) ActivityTaskRouter.removeTasksOnDisplay(session.displayId);
            session.close();
        }
        try { ActivityTaskRouter.restoreSystemFontScale(); }
        catch (Exception error) { System.err.println("phone-font-restore " + errorChain(error)); }
    }

    static int allocateLegacyMirrorSessionId(DisplayManager manager) {
        synchronized (DISPLAY_SESSIONS) {
            while (nextLegacyMirrorSessionId > 0) {
                final int candidate = nextLegacyMirrorSessionId--;
                if (!DISPLAY_SESSIONS.containsKey(candidate) && manager.getDisplay(candidate) == null) {
                    return candidate;
                }
            }
        }
        throw new IllegalStateException("legacy mirror session ids exhausted");
    }

    static String createSurfaceDisplay(String token, int width, int height, int density, int fps) {
        if (coreAuthToken == null || !validStreamToken(token)) return "unavailable";
        try {
            TrustedDisplaySession session = TrustedDisplaySession.createSurfaceDisplay(width, height, density, fps);
            synchronized (DISPLAY_SESSIONS) {
                DISPLAY_SESSIONS.put(session.displayId, session);
            }
            return session.surfaceDescription();
        } catch (Exception error) {
            return "ERR direct display " + errorChain(error);
        }
    }

    static boolean bindDisplaySurface(String token, int id, android.view.Surface surface) {
        if (coreAuthToken == null || !validStreamToken(token)) return false;
        TrustedDisplaySession session = displaySession(id);
        return session != null && session.bindSurface(surface);
    }

    static String touchSurface(String token, int id, int action, int x, int y, long downTime,
                               long eventTime, boolean keepFocus) {
        if (coreAuthToken == null || !validStreamToken(token)) return "ERR auth";
        final TrustedDisplaySession session = displaySession(id);
        if (session == null || !session.direct) return "ERR inactive local display";
        if (action < MotionEvent.ACTION_DOWN || action > MotionEvent.ACTION_CANCEL ||
                x < 0 || y < 0 || downTime < 0 || eventTime < downTime) return "ERR invalid touch";
        if (action == MotionEvent.ACTION_DOWN && !session.hasTouchOwner()) return "ERR task-ended";
        synchronized (session) {
            if (!session.visible) return "ERR inactive local display";
            return deliverTouch(session, action, x, y, downTime, eventTime, keepFocus);
        }
    }

    private static String deliverTouch(TrustedDisplaySession session, int action, int x, int y,
                                       long downTime, long eventTime, boolean keepFocus) {
        try {
            InputPoint point = session.mapInput(x, y, session.direct && action != MotionEvent.ACTION_DOWN);
            if (point == null) return "ERR touch outside display content";
            return session.touch(action, point.x, point.y, downTime, eventTime, keepFocus);
        } catch (Exception error) {
            return "ERR touch " + errorChain(error);
        }
    }

    static boolean validStreamToken(String supplied) {
        return constantTimeEquals(coreAuthToken, supplied);
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        final byte[] left = expected.getBytes(StandardCharsets.UTF_8);
        final byte[] right = actual.getBytes(StandardCharsets.UTF_8);
        int diff = left.length ^ right.length;
        final int count = Math.max(left.length, right.length);
        for (int i = 0; i < count; i++) {
            final int a = i < left.length ? left[i] & 0xff : 0;
            final int b = i < right.length ? right[i] & 0xff : 0;
            diff |= a ^ b;
        }
        return diff == 0;
    }


    private static String validPackage(String value) {
        final String normalized = safe(value).trim();
        return PACKAGE_PATTERN.matcher(normalized).matches() ? normalized : null;
    }
    private static Integer parseInt(String value) {
        try {
            return Integer.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Long parseLong(String value) {
        try {
            return Long.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }
    private static Float parseFloat(String value) {
        try {
            return Float.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }
    static String errorChain(Throwable error) {
        final StringBuilder text = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 4) {
            if (depth > 0) text.append(" <- ");
            text.append(current.getClass().getSimpleName());
            final String message = safe(current.getMessage()).trim();
            if (!message.isEmpty()) {
                text.append(": ").append(message);
            }
            current = current.getCause();
            depth++;
        }
        return limit(text.toString(), 1200);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    static void closeQuietly(LocalServerSocket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    static void closeQuietly(LocalSocket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    static void runQuietly(ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
