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
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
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
import android.view.Surface;


import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import java.io.DataInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;

/**
 * Standalone shell-UID entry point for app_process.
 *
 * Keep this class independent from Androiddesktop application/Kotlin classes. It owns privileged
 * display creation because an app-owned VirtualDisplay is untrusted and cannot host arbitrary
 * third-party activities on current Android releases.
 */
public final class ShellCoreMain {
    private static String coreAuthToken;
    private static final int MAX_DISPLAY_SESSIONS = 6;
    private static final int MIRROR_SOURCE_DISPLAY_ID = 0;
    /**
     * A released virtual display keeps its framework display id reserved by the input and window
     * services until every window hosted on it is gone. Releasing the display while its tasks are
     * still being torn down leaves a stale InputMethodManager client bound to that id, and the
     * next display that reuses the id makes system_server throw a fatal
     * "uid=... displayId=... is already registered" SecurityException. Teardown therefore waits
     * for the display's tasks to disappear before the VirtualDisplay is released.
     */
    private static final long DISPLAY_TEARDOWN_WAIT_MS = 2_000L;
    private static final int STREAM_MAGIC = 0x41445631; // "ADV1"
    private static final int MAX_STREAM_PACKET_BYTES = 8 * 1024 * 1024;
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final String SYSTEM_PACKAGE = "android";

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{40,64}");
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");
    private static final String ADD_TRUSTED_DISPLAY_PERMISSION = "android.permission.ADD_TRUSTED_DISPLAY";

    private static final Map<Integer, TrustedDisplaySession> DISPLAY_SESSIONS = new HashMap<>();
    private static final ScheduledExecutorService IDLE_ENCODER_REAPER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Androiddesktop-idle-encoder-reaper");
        thread.setDaemon(true);
        return thread;
    });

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
                    final java.util.Iterator<String> packages = catalog.keys();
                    while (packages.hasNext()) {
                        final String pkg = packages.next();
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
                return "OK shellUid=" + Process.myUid() + " pid=" + Process.myPid() + " protocol=14"
                        + " trustedDisplayAllowed=" + canCreateTrustedDisplay();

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
                if (parts.length != 5) return "ERR usage display-create|width|height|density|fps";
                final Integer width = parseInt(parts[1]);
                final Integer height = parseInt(parts[2]);
                final Integer density = parseInt(parts[3]);
                final Integer fps = parseInt(parts[4]);
                if (width == null || width < 160 || width > 4096) return "ERR invalid width";
                if (height == null || height < 160 || height > 4096) return "ERR invalid height";
                if (density == null || density < 80 || density > 1000) return "ERR invalid density";
                if (fps == null || fps < 15 || fps > 120) return "ERR invalid fps";
                synchronized (DISPLAY_SESSIONS) {
                    if (DISPLAY_SESSIONS.size() >= MAX_DISPLAY_SESSIONS) {
                        return "ERR trusted display session limit=" + MAX_DISPLAY_SESSIONS;
                    }
                }
                TrustedDisplaySession session = null;
                try {
                    session = TrustedDisplaySession.create(width, height, density, fps);
                    synchronized (DISPLAY_SESSIONS) {
                        DISPLAY_SESSIONS.put(session.displayId, session);
                    }
                    return "OK trustedDisplay displayId=" + session.displayId
                            + " streamName=" + session.streamName
                            + " width=" + session.width
                            + " height=" + session.height
                            + " density=" + session.density
                            + " fps=" + session.fps
                            + " codec=avc trusted=" + session.trusted;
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
                synchronized (DISPLAY_SESSIONS) {
                    if (DISPLAY_SESSIONS.size() >= MAX_DISPLAY_SESSIONS) {
                        return "ERR display session limit=" + MAX_DISPLAY_SESSIONS;
                    }
                }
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
            case "display-resize": {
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
                    session.resize(width, height, density);
                    return "OK trustedDisplay displayId=" + session.displayId
                            + " streamName=" + session.streamName
                            + " width=" + session.width
                            + " height=" + session.height
                            + " density=" + session.density
                            + " fps=" + session.fps
                            + " codec=avc trusted=" + session.trusted;
                } catch (Throwable error) {
                    return "ERR trusted-display-resize " + errorChain(error);
                }
            }
            case "display-visibility": {
                if (parts.length != 3) return "ERR usage display-visibility|displayId|visible";
                final Integer id = parseInt(parts[1]);
                if (id == null || !("true".equals(parts[2]) || "false".equals(parts[2]))) return "ERR invalid display visibility";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = DISPLAY_SESSIONS.get(id); }
                if (session == null) return "ERR display session not found";
                try {
                    session.setVisible(Boolean.parseBoolean(parts[2]));
                    return session.stats();
                } catch (Exception error) { return "ERR display-visibility " + errorChain(error); }
            }
            case "display-stats": {
                if (parts.length != 2) return "ERR usage display-stats|displayId";
                final Integer id = parseInt(parts[1]);
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) { session = id == null ? null : DISPLAY_SESSIONS.get(id); }
                return session == null ? "ERR display session not found" : session.stats();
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
            case "display-release-all": {
                if (parts.length != 1) return "ERR usage display-release-all";
                final List<TrustedDisplaySession> sessions;
                synchronized (DISPLAY_SESSIONS) {
                    sessions = new ArrayList<>(DISPLAY_SESSIONS.values());
                    DISPLAY_SESSIONS.clear();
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
            case "file-launch": {
                if (parts.length != 2) return "ERR invalid file-launch request";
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
                    final String mime = data.getString("mime");
                    final android.net.Uri uri = android.net.Uri.parse(data.getString("uri"));
                    final TrustedDisplaySession session = displaySession(displayId);
                    if (userId < 0 || userId != sourceUserId || pkg == null || component == null
                            || !pkg.equals(component.getPackageName()) || session == null || session.mirror
                            || !(Intent.ACTION_SEND.equals(action) || Intent.ACTION_VIEW.equals(action))
                            || !"content".equals(uri.getScheme()) || uri.getAuthority() == null
                            || !uri.getAuthority().endsWith(".desktopdrop") || mime.isEmpty()) {
                        return "ERR invalid file-launch request";
                    }
                    return ActivityTaskRouter.launchFileOnDisplay(displayId, pkg, userId, component, action, mime, uri);
                } catch (Throwable error) {
                    return "ERR file-launch " + error.getClass().getSimpleName();
                }
            }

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
                    final String result = ActivityTaskRouter.launchOnDisplay(displayId, pkg, userId);
                    if (result.startsWith("OK")) {
                        ActivityTaskRouter.applyDisplayConfiguration(displayId, session.density, session.fontScale);
                    }
                    return result;
                } catch (Throwable error) {
                    return "ERR task-router " + errorChain(error);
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
                    return ActivityTaskRouter.taskStatus(displayId, pkg, userId);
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
                final InputPoint point = session == null ? new InputPoint(x, y) : session.mapInput(x, y, false);
                if (point == null) return "ERR tap outside mirrored content";
                final int inputDisplayId = session == null ? displayId : session.inputSourceDisplayId;
                final long now = android.os.SystemClock.uptimeMillis();
                final String down = InputInjector.touch(inputDisplayId, MotionEvent.ACTION_DOWN, point.x, point.y, now, now);
                if (!down.startsWith("OK")) return down;
                return InputInjector.touch(inputDisplayId, MotionEvent.ACTION_UP, point.x, point.y, now, android.os.SystemClock.uptimeMillis());
            }
            case "touch": {
                if (parts.length != 7) return "ERR usage touch|displayId|action|x|y|downTime|eventTime";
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
                final InputPoint point = session == null ? new InputPoint(x, y) : session.mapInput(x, y, false);
                if (point == null) return "ERR touch outside mirrored content";
                return InputInjector.touch(
                        session == null ? displayId : session.inputSourceDisplayId,
                        action, point.x, point.y, downTime, eventTime);
            }
            case "key": {
                if (parts.length != 3) return "ERR usage key|displayId|keyCode";
                final Integer displayId = parseInt(parts[1]);
                final Integer keyCode = parseInt(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (keyCode == null) return "ERR invalid keyCode";
                final TrustedDisplaySession session = displaySession(displayId);
                final int inputDisplayId = session == null ? displayId : session.inputSourceDisplayId;
                final long now = android.os.SystemClock.uptimeMillis();
                final String down = InputInjector.key(inputDisplayId, KeyEvent.ACTION_DOWN, keyCode, now, now, 0, 0);
                if (!down.startsWith("OK")) return down;
                return InputInjector.key(inputDisplayId, KeyEvent.ACTION_UP, keyCode, now, android.os.SystemClock.uptimeMillis(), 0, 0);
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
                return InputInjector.key(
                        session == null ? displayId : session.inputSourceDisplayId,
                        action, keyCode, downTime, eventTime, metaState, repeatCount);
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
                return InputInjector.pointer(displayId, session.inputSourceDisplayId,
                        action, point.x, point.y, buttons, actionButton, metaState);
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
                return InputInjector.scroll(displayId, session.inputSourceDisplayId,
                        point.x, point.y, hScroll, vScroll, buttons, metaState);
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
                return InputInjector.keyboard(displayId, session.inputSourceDisplayId,
                        action, keyCode, metaState, repeatCount);
            }
            case "release-input": {
                if (parts.length != 2) return "ERR usage release-input|displayId";
                final Integer displayId = parseInt(parts[1]);
                if (displayId == null) return "ERR invalid displayId";
                final TrustedDisplaySession session = displaySession(displayId);
                if (session == null) return "ERR trusted display not owned id=" + displayId;
                return InputInjector.release(displayId, session.inputSourceDisplayId);
            }
            default:
                return "ERR unknown command";
        }
    }

    private static final class TrustedDisplaySession implements AutoCloseable {
        volatile int width;
        volatile int height;
        volatile int density;
        volatile int codedWidth;
        volatile int codedHeight;
        final int fps;
        final int displayId;
        final boolean mirror;
        final int inputSourceDisplayId;
        final String streamName;
        final boolean trusted;
        volatile int sourceWidth;
        volatile int sourceHeight;
        volatile int sourceRotation;
        volatile DisplayManager sourceDisplayManager;
        volatile DisplayManager.DisplayListener sourceDisplayListener;
        volatile HandlerThread sourceDisplayThread;
        volatile boolean mirrorCaptureStale;
        volatile MediaCodec encoder;
        volatile Surface encoderSurface;
        volatile VirtualDisplay virtualDisplay;
        final LocalServerSocket streamServer;
        final Thread acceptThread;
        volatile Thread encodeThread;
        volatile int encodeGeneration;
        volatile boolean visible = true;
        volatile long encodedFrames;
        final Object renderLock = new Object();
        ScheduledFuture<?> idleRelease;
        final Object clientLock = new Object();
        final List<EncodedPacket> codecConfig = new ArrayList<>();
        volatile LocalSocket streamClient;
        volatile DataOutputStream streamOutput;
        volatile boolean closed;

        private TrustedDisplaySession(
                int width,
                int height,
                int density,
                int fps,
                boolean mirror,
                boolean trusted,
                MediaCodec encoder,
                Surface encoderSurface,
                VirtualDisplay virtualDisplay,
                LocalServerSocket streamServer
        ) {
            this.width = width;
            this.height = height;
            this.codedWidth = width;
            this.codedHeight = height;
            this.density = density;
            this.fps = fps;
            this.mirror = mirror;
            this.trusted = trusted;
            this.encoder = encoder;
            this.encoderSurface = encoderSurface;
            this.virtualDisplay = virtualDisplay;
            this.displayId = virtualDisplay.getDisplay().getDisplayId();
            this.inputSourceDisplayId = mirror ? MIRROR_SOURCE_DISPLAY_ID : displayId;
            this.streamServer = streamServer;
            this.streamName = streamServer.getLocalSocketAddress().getName();
            this.acceptThread = new Thread(this::acceptLoop, "Androiddesktop-display-accept-" + displayId);
            this.acceptThread.setDaemon(true);
        }

        static TrustedDisplaySession create(int width, int height, int density, int fps) throws Exception {
            final int ownerUid = Process.myUid();
            if (ownerUid != Process.SHELL_UID && ownerUid != Process.SYSTEM_UID && ownerUid != 0) {
                throw new SecurityException("embedded display owner uid=" + ownerUid + " expectedShellSystemOrRoot");
            }
            final MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            Surface inputSurface = null;
            VirtualDisplay display = null;
            LocalServerSocket streamServer = null;
            try {
                final MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
                final long pixelsPerSecond = (long) width * height * fps;
                final int bitrate = (int) Math.max(1_500_000L, Math.min(16_000_000L, pixelsPerSecond / 5L));
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                inputSurface = encoder.createInputSurface();
                encoder.start();

                final boolean trusted = ShellContext.INSTANCE.checkPermission(
                        ADD_TRUSTED_DISPLAY_PERMISSION, Process.myPid(), ownerUid)
                        == PackageManager.PERMISSION_GRANTED;
                final int flags = buildDisplayFlags(trusted);
                display = displayManager().createVirtualDisplay(
                        (trusted ? "Androiddesktop-trusted-" : "Androiddesktop-shell-")
                                + Process.myPid() + "-" + System.nanoTime(),
                        width,
                        height,
                        density,
                        inputSurface,
                        flags
                );
                                if (display == null) {
                    throw new IllegalStateException("DisplayManager.createVirtualDisplay returned null flags=0x" + Integer.toHexString(flags));
                }

                streamServer = new LocalServerSocket("adesktop_stream_" + Process.myPid() + "_" + display.getDisplay().getDisplayId());
                final TrustedDisplaySession session = new TrustedDisplaySession(
                        width, height, density, fps, false, trusted, encoder, inputSurface, display, streamServer);
                session.acceptThread.start();
                session.startEncoding();
                return session;
            } catch (Throwable error) {
                if (display != null) runQuietly(display::release);
                if (inputSurface != null) runQuietly(inputSurface::release);
                runQuietly(encoder::stop);
                runQuietly(encoder::release);
                if (streamServer != null) closeQuietly(streamServer);
                throw error;
            }
        }

        static TrustedDisplaySession createMirror(int width, int height, int fps) throws Exception {
            final int ownerUid = Process.myUid();
            if (ownerUid != Process.SHELL_UID && ownerUid != Process.SYSTEM_UID && ownerUid != 0) {
                throw new SecurityException("mirror owner uid=" + ownerUid + " expectedShellSystemOrRoot");
            }
            final SourceDisplayInfo source = readSourceDisplayInfo(MIRROR_SOURCE_DISPLAY_ID);
            final MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            Surface inputSurface = null;
            VirtualDisplay display = null;
            LocalServerSocket streamServer = null;
            TrustedDisplaySession session = null;
            try {
                final MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
                final long pixelsPerSecond = (long) width * height * fps;
                final int bitrate = (int) Math.max(1_500_000L, Math.min(16_000_000L, pixelsPerSecond / 5L));
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                inputSurface = encoder.createInputSurface();
                encoder.start();

                display = createMirrorVirtualDisplay(width, height, inputSurface);

                streamServer = new LocalServerSocket(
                        "adesktop_stream_" + Process.myPid() + "_" + display.getDisplay().getDisplayId());
                session = new TrustedDisplaySession(
                        width, height, 1, fps, true, false, encoder, inputSurface, display, streamServer);
                session.updateSourceInfo(source);
                session.startSourceDisplayListener();
                session.acceptThread.start();
                session.startEncoding();
                return session;
            } catch (Throwable error) {
                if (session != null) {
                    session.close();
                } else {
                    if (display != null) runQuietly(display::release);
                    if (inputSurface != null) runQuietly(inputSurface::release);
                    runQuietly(encoder::stop);
                    runQuietly(encoder::release);
                    if (streamServer != null) closeQuietly(streamServer);
                }
                throw error;
            }
        }

        private static DisplayManager displayManager() throws Exception {
            final Constructor<DisplayManager> constructor = DisplayManager.class.getDeclaredConstructor(Context.class);
            constructor.setAccessible(true);
            return constructor.newInstance(ShellContext.INSTANCE);
        }

        private static boolean displayExists(int displayId) throws Exception {
            return displayManager().getDisplay(displayId) != null;
        }

        private static final class SourceDisplayInfo {
            final int width;
            final int height;
            final int rotation;

            SourceDisplayInfo(int width, int height, int rotation) {
                this.width = width;
                this.height = height;
                this.rotation = rotation;
            }
        }

        private static SourceDisplayInfo readSourceDisplayInfo(int displayId) throws Exception {
            final Class<?> globalClass = Class.forName("android.hardware.display.DisplayManagerGlobal");
            final Method getInstance = globalClass.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            final Object manager = getInstance.invoke(null);
            final Method getInfo = globalClass.getMethod("getDisplayInfo", int.class);
            getInfo.setAccessible(true);
            final Object info = getInfo.invoke(manager, displayId);
            if (info == null) {
                throw new IllegalStateException("mirror source display unavailable id=" + displayId);
            }
            final Class<?> infoClass = info.getClass();
            final int width = infoClass.getDeclaredField("logicalWidth").getInt(info);
            final int height = infoClass.getDeclaredField("logicalHeight").getInt(info);
            final int rotation = infoClass.getDeclaredField("rotation").getInt(info);
            if (width <= 0 || height <= 0) {
                throw new IllegalStateException("mirror source size=" + width + "x" + height);
            }
            return new SourceDisplayInfo(width, height, rotation);
        }

        private boolean updateSourceInfo(SourceDisplayInfo info) {
            final boolean changed = sourceWidth != info.width
                    || sourceHeight != info.height
                    || sourceRotation != info.rotation;
            if (!changed) return false;
            sourceWidth = info.width;
            sourceHeight = info.height;
            sourceRotation = info.rotation;
            return true;
        }

        private static VirtualDisplay createMirrorVirtualDisplay(
                int width,
                int height,
                Surface surface
        ) throws Exception {
            final Method method;
            try {
                method = DisplayManager.class.getMethod(
                        "createVirtualDisplay", String.class, int.class, int.class, int.class, Surface.class);
            } catch (NoSuchMethodException error) {
                throw new UnsupportedOperationException(
                        "missing DisplayManager.createVirtualDisplay mirror API", error);
            }
            method.setAccessible(true);
            final VirtualDisplay display = (VirtualDisplay) method.invoke(
                    null,
                    "Androiddesktop-mirror-" + Process.myPid() + "-" + System.nanoTime(),
                    width,
                    height,
                    MIRROR_SOURCE_DISPLAY_ID,
                    surface
            );
            if (display == null) {
                throw new IllegalStateException("mirror createVirtualDisplay returned null");
            }
            return display;
        }

        private void startSourceDisplayListener() throws Exception {
            final HandlerThread thread = new HandlerThread("Androiddesktop-mirror-display-" + displayId);
            thread.start();
            sourceDisplayThread = thread;
            final Handler handler = new Handler(thread.getLooper());
            final DisplayManager manager = displayManager();
            final DisplayManager.DisplayListener listener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int changedDisplayId) {}
                @Override public void onDisplayRemoved(int changedDisplayId) {}
                @Override public void onDisplayChanged(int changedDisplayId) {
                    if (changedDisplayId != MIRROR_SOURCE_DISPLAY_ID) return;
                    try {
                        final SourceDisplayInfo info = readSourceDisplayInfo(MIRROR_SOURCE_DISPLAY_ID);
                        if (updateSourceInfo(info)) restartMirrorCapture();
                    } catch (Throwable error) {
                        System.err.println("mirror-source-listener display=0 " + errorChain(error));
                    }
                }
            };
            sourceDisplayManager = manager;
            sourceDisplayListener = listener;
            manager.registerDisplayListener(listener, handler);
        }

        private void stopSourceDisplayListener() {
            final DisplayManager manager = sourceDisplayManager;
            final DisplayManager.DisplayListener listener = sourceDisplayListener;
            final HandlerThread thread = sourceDisplayThread;
            sourceDisplayManager = null;
            sourceDisplayListener = null;
            sourceDisplayThread = null;
            if (manager != null && listener != null) runQuietly(() -> manager.unregisterDisplayListener(listener));
            if (thread != null) thread.quitSafely();
        }

        /**
         * DisplayListener receives a geometry change after the mirroring compositor has already
         * stopped presenting into the existing virtual display. Scrcpy handles the same transition
         * by resetting the capture and reattaching its encoder surface. Keep the established
         * 1280x720 video contract and the open stream socket: only recreate the mirror display
         * that projects display 0 into that surface, then request a fresh keyframe.
         * A geometry change while the session is hidden is deferred to setVisible(true), which
         * restarts the capture instead of reattaching the stopped mirror.
         */
        private synchronized void restartMirrorCapture() throws Exception {
            if (!mirror || closed) return;
            final Surface surface = encoderSurface;
            if (!visible || surface == null) {
                mirrorCaptureStale = true;
                return;
            }
            mirrorCaptureStale = true;
            final VirtualDisplay previous = virtualDisplay;
            if (previous != null) runQuietly(() -> previous.setSurface(null));
            final VirtualDisplay next;
            try {
                next = createMirrorVirtualDisplay(width, height, surface);
            } catch (Exception error) {
                if (previous != null) runQuietly(() -> previous.setSurface(surface));
                throw error;
            }
            virtualDisplay = next;
            if (previous != null) runQuietly(previous::release);
            mirrorCaptureStale = false;
            requestSyncFrame();
            System.out.println("mirror-capture-restarted display=" + displayId
                    + " source=" + sourceWidth + "x" + sourceHeight
                    + " rotation=" + sourceRotation
                    + " video=" + width + "x" + height);
        }

        private static int buildDisplayFlags(boolean trusted) {
            if (Build.VERSION.SDK_INT < 30) {
                throw new UnsupportedOperationException("Shell-owned trusted VirtualDisplay requires Android 11+");
            }
            int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL");

            if (trusted) {
                flags |= requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED");
            }
            if (trusted && Build.VERSION.SDK_INT >= 33) {
                flags |= requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP")
                        | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED");
                flags |= optionalDisplayFlag("VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED");
            }
            if (trusted && Build.VERSION.SDK_INT >= 34) {
                flags |= requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS")
                        | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_DEVICE_DISPLAY_GROUP");
            }
            return flags;
        }

        private static int requiredDisplayFlag(String fieldName) {
            try {
                final Field field = DisplayManager.class.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.getInt(null);
            } catch (Throwable error) {
                throw new UnsupportedOperationException("missing DisplayManager flag " + fieldName + ": " + errorChain(error), error);
            }
        }

        private static int optionalDisplayFlag(String fieldName) {
            try {
                final Field field = DisplayManager.class.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.getInt(null);
            } catch (Throwable ignored) {
                return 0;
            }
        }

        InputPoint mapInput(int videoX, int videoY, boolean clampToSourceEdge) {
            if (!mirror) return new InputPoint(videoX, videoY);
            final int sourceW = sourceWidth;
            final int sourceH = sourceHeight;
            if (sourceW <= 0 || sourceH <= 0) return null;
            final float scale = Math.min((float) width / sourceW, (float) height / sourceH);
            final float contentWidth = sourceW * scale;
            final float contentHeight = sourceH * scale;
            final float left = (width - contentWidth) / 2f;
            final float top = (height - contentHeight) / 2f;
            if (videoX < left || videoY < top
                    || videoX > left + contentWidth || videoY > top + contentHeight) {
                if (!clampToSourceEdge) return null;
            }
            final int sourceX = Math.round((videoX - left) / scale);
            final int sourceY = Math.round((videoY - top) / scale);
            return new InputPoint(
                    Math.max(0, Math.min(sourceW - 1, sourceX)),
                    Math.max(0, Math.min(sourceH - 1, sourceY)));
        }

        String mirrorResponse() {
            return "OK displayMirror displayId=" + displayId
                    + " streamName=" + streamName
                    + " width=" + width
                    + " height=" + height
                    + " fps=" + fps
                    + " codec=avc trusted=false"
                    + " inputSourceDisplayId=" + inputSourceDisplayId
                    + " sourceWidth=" + sourceWidth
                    + " sourceHeight=" + sourceHeight
                    + " sourceRotation=" + sourceRotation;
        }

        synchronized void resize(int width, int height, int density) throws Exception {
            if (closed) throw new IllegalStateException("display session already closed id=" + displayId);
            final boolean geometryChanged = width != this.width || height != this.height;
            final boolean recreateEncoder = !mirror && geometryChanged && visible;
            if (recreateEncoder && encoder != null) {
                visible = false;
                virtualDisplay.setSurface(null);
                releaseIdleEncoder();
            }
            virtualDisplay.resize(width, height, density);
            this.width = width;
            this.height = height;
            this.density = density;
            if (!mirror) ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
            if (recreateEncoder) {
                setVisible(true);
            } else {
                requestSyncFrame();
            }
        }

        private float fontScale = 1f;
        synchronized void setProfile(int density, float fontScale) throws Exception {
            if (mirror) throw new UnsupportedOperationException("display profile unsupported for mirror id=" + displayId);
            ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
            virtualDisplay.resize(width, height, density);
            this.density = density;
            this.fontScale = fontScale;
            requestSyncFrame();
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    final LocalSocket client = streamServer.accept();
                    client.setSoTimeout(1_500);
                    try {
                        String supplied = new DataInputStream(client.getInputStream()).readUTF();
                        if (!constantTimeEquals(coreAuthToken, supplied)) { client.close(); continue; }
                    } catch (IOException error) { client.close(); continue; }
                    client.setSoTimeout(0);
                    final DataOutputStream output = new DataOutputStream(client.getOutputStream());
                    synchronized (clientLock) {
                        closeClientLocked();
                        streamClient = client;
                        streamOutput = output;
                        for (EncodedPacket packet : codecConfig) {
                            writePacketLocked(output, packet.flags, packet.ptsUs, packet.data);
                        }
                        requestSyncFrame();
                    }
                } catch (IOException error) {
                    if (!closed) System.err.println("trusted-display-accept display=" + displayId + " " + errorChain(error));
                } catch (Throwable error) {
                    if (!closed) System.err.println("trusted-display-accept display=" + displayId + " " + errorChain(error));
                }
            }
        }

        private void startEncoding() {
            final MediaCodec codec = encoder;
            final int generation;
            synchronized (clientLock) {
                generation = ++encodeGeneration;
            }
            encodeThread = new Thread(() -> encodeLoop(codec, generation), "Androiddesktop-display-encode-" + displayId);
            encodeThread.setDaemon(true);
            encodeThread.start();
        }

        synchronized void setVisible(boolean requested) throws Exception {
            if (closed) throw new IllegalStateException("display session closed");
            if (idleRelease != null) { idleRelease.cancel(false); idleRelease = null; }
            if (!requested) {
                visible = false;
                virtualDisplay.setSurface(null);
                synchronized (clientLock) { closeClientLocked(); }
                idleRelease = IDLE_ENCODER_REAPER.schedule(this::releaseIdleEncoder, 8, TimeUnit.SECONDS);
                return;
            }
            if (!mirror) ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
            if (!visible && encoder != null && (codedWidth != width || codedHeight != height)) releaseIdleEncoder();
            if (encoder == null) {
                MediaCodec next = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                Surface nextSurface = null;
                try {
                    MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
                    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                    format.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.max(1_500_000L, Math.min(16_000_000L, (long) width * height * fps / 5)));
                    format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                    format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                    format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
                    next.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    nextSurface = next.createInputSurface();
                    next.start();
                    encoder = next;
                    encoderSurface = nextSurface;
                    codedWidth = width;
                    codedHeight = height;
                    startEncoding();
                } catch (Exception error) {
                    if (nextSurface != null) nextSurface.release();
                    runQuietly(next::release);
                    throw error;
                }
            }
            visible = true;
            if (mirror && mirrorCaptureStale) {
                restartMirrorCapture();
            } else {
                virtualDisplay.setSurface(encoderSurface);
            }
            synchronized (renderLock) { renderLock.notifyAll(); }
            requestSyncFrame();
        }

        private synchronized void releaseIdleEncoder() {
            if (visible || closed || encoder == null) return;
            synchronized (clientLock) {
                encodeGeneration++;
                codecConfig.clear();
            }
            synchronized (renderLock) { renderLock.notifyAll(); }
            encodeThread.interrupt();
            MediaCodec previous = encoder;
            Surface previousSurface = encoderSurface;
            encoder = null;
            encoderSurface = null;
            runQuietly(previous::stop);
            runQuietly(previous::release);
            runQuietly(previousSurface::release);
            System.out.println("display-idle-reclaimed displayId=" + displayId + " taskRetained=true");
        }

        String stats() {
            return "OK displayStats displayId=" + displayId
                    + " logicalWidth=" + width + " logicalHeight=" + height
                    + " codedWidth=" + codedWidth + " codedHeight=" + codedHeight
                    + " visible=" + visible + " encoderLive=" + (encoder != null)
                    + " encodedFrames=" + encodedFrames + " streamName=" + streamName
                    + " mirror=" + mirror + " inputSourceDisplayId=" + inputSourceDisplayId
                    + (mirror ? " sourceWidth=" + sourceWidth + " sourceHeight=" + sourceHeight
                    + " sourceRotation=" + sourceRotation : "");
        }

        private void encodeLoop(MediaCodec codec, int generation) {
            final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try {
                while (!closed && generation == encodeGeneration) {
                    synchronized (renderLock) {
                        while (!closed && generation == encodeGeneration && !visible) renderLock.wait();
                    }
                    if (closed || generation != encodeGeneration) break;
                    final int index = codec.dequeueOutputBuffer(info, 10_000L);
                    if (generation != encodeGeneration) {
                        if (index >= 0) codec.releaseOutputBuffer(index, false);
                        break;
                    }
                    if (index >= 0) {
                        try {
                            if (info.size > 0) {
                                final ByteBuffer buffer = codec.getOutputBuffer(index);
                                if (buffer == null) throw new IllegalStateException("encoder output buffer null index=" + index);
                                buffer.position(info.offset);
                                buffer.limit(info.offset + info.size);
                                final byte[] data = new byte[info.size];
                                buffer.get(data);
                                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                    cacheCodecConfig(
                                            new EncodedPacket(info.flags, info.presentationTimeUs, data), generation);
                                }
                                sendPacket(info.flags, info.presentationTimeUs, data, generation);
                                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                        generation == encodeGeneration) {
                                    encodedFrames++;
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(index, false);
                        }
                    } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        cacheCodecConfigFromFormat(codec.getOutputFormat(), generation);
                    }
                }
            } catch (Throwable error) {
                if (!closed && generation == encodeGeneration) System.err.println("trusted-display-encoder display=" + displayId + " " + errorChain(error));
            }
        }

        private void cacheCodecConfigFromFormat(MediaFormat format, int generation) {
            final List<EncodedPacket> packets = new ArrayList<>(2);
            for (String key : new String[] {"csd-0", "csd-1"}) {
                final ByteBuffer source = format.getByteBuffer(key);
                if (source == null) continue;
                final ByteBuffer copy = source.duplicate();
                final byte[] data = new byte[copy.remaining()];
                copy.get(data);
                if (data.length > 0) packets.add(new EncodedPacket(MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 0L, data));
            }
            if (packets.isEmpty()) return;
            synchronized (clientLock) {
                if (generation != encodeGeneration) return;
                codecConfig.clear();
                codecConfig.addAll(packets);
                final DataOutputStream output = streamOutput;
                if (output != null) {
                    try {
                        for (EncodedPacket packet : packets) writePacketLocked(output, packet.flags, packet.ptsUs, packet.data);
                    } catch (IOException error) {
                        closeClientLocked();
                    }
                }
            }
        }

        private void cacheCodecConfig(EncodedPacket packet, int generation) {
            if (packet.data.length == 0) return;
            synchronized (clientLock) {
                if (generation != encodeGeneration) return;
                codecConfig.clear();
                codecConfig.add(packet);
            }
        }

        private void requestSyncFrame() {
            final MediaCodec codec = encoder;
            if (codec == null || !visible) return;
            final Bundle parameters = new Bundle();
            parameters.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(parameters);
        }

        private void sendPacket(int flags, long ptsUs, byte[] data, int generation) {
            if (data.length <= 0 || data.length > MAX_STREAM_PACKET_BYTES) return;
            synchronized (clientLock) {
                if (generation != encodeGeneration) return;
                final DataOutputStream output = streamOutput;
                if (output == null) return;
                try {
                    writePacketLocked(output, flags, ptsUs, data);
                } catch (IOException error) {
                    closeClientLocked();
                }
            }
        }

        private static void writePacketLocked(DataOutputStream output, int flags, long ptsUs, byte[] data) throws IOException {
            output.writeInt(STREAM_MAGIC);
            output.writeInt(flags);
            output.writeLong(ptsUs);
            output.writeInt(data.length);
            output.write(data);
            output.flush();
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            if (!mirror) ActivityTaskRouter.TASK_OWNERSHIP.forgetDisplay(displayId);
            InputInjector.release(displayId, inputSourceDisplayId);
            if (idleRelease != null) idleRelease.cancel(false);
            synchronized (clientLock) { encodeGeneration++; }
            synchronized (renderLock) { renderLock.notifyAll(); }
            closeQuietly(streamServer);
            synchronized (clientLock) {
                closeClientLocked();
            }
            if (acceptThread != null) acceptThread.interrupt();
            if (encodeThread != null) encodeThread.interrupt();
            runQuietly(virtualDisplay::release);
            if (encoder != null) { runQuietly(encoder::stop); runQuietly(encoder::release); }
            if (encoderSurface != null) runQuietly(encoderSurface::release);
            stopSourceDisplayListener();
        }

        private void closeClientLocked() {
            final DataOutputStream output = streamOutput;
            streamOutput = null;
            if (output != null) runQuietly(output::close);
            final LocalSocket client = streamClient;
            streamClient = null;
            if (client != null) closeQuietly(client);
        }
    }

        @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    private static final class ActivityTaskRouter {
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
        private static final TaskDisplayOwnership TASK_OWNERSHIP;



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
                });

            } catch (Throwable error) {
                throw new ExceptionInInitializerError(error);
            }
        }

        static String launchFileOnDisplay(int displayId, String packageName, int userId,
                ComponentName component, String action, String mime, android.net.Uri uri) {
            if (findTaskOnDisplay(displayId, packageName, userId) == null) return "ERR file-launch target task missing";
            final Intent intent = new Intent(action).setComponent(component);
            if (Intent.ACTION_SEND.equals(action)) {
                intent.setType(mime);
                intent.putExtra(Intent.EXTRA_STREAM, uri);
            } else {
                intent.setDataAndType(uri, mime);
            }
            intent.setClipData(android.content.ClipData.newRawUri("file", uri));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            try {
                final int result = (Integer) START_ACTIVITY_AS_USER.invoke(ACTIVITY_TASK_MANAGER, null,
                        processPackageName(), null, intent, null, null, null, 0, 0, null, options, userId);
                if (result < 0) return "ERR file-launch result=" + result;
                final long deadline = android.os.SystemClock.uptimeMillis() + 5_000;
                do {
                    final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName, userId);
                    if (task != null && component.equals(task.topActivity)) return "OK file-launch displayId=" + displayId;
                    android.os.SystemClock.sleep(50);
                } while (android.os.SystemClock.uptimeMillis() < deadline);
                return "ERR file-launch target activity not visible on display";
            } catch (Throwable error) {
                return "ERR file-launch " + error.getClass().getSimpleName();
            }
        }

        static String launchOnDisplay(int displayId, String packageName, int userId) {
            try { CloneProvisioner.ensureStartedForLaunch(userId, packageName); }
            catch (Exception error) { return "ERR clone-profile-start " + errorChain(error); }
            final Intent launchIntent = resolveLaunchIntent(packageName, userId);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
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
                final Object raw = getTasks(displayId);

                if (!(raw instanceof List<?>)) return null;
                for (Object item : (List<?>) raw) {
                    if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                                        final ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                                        if (TASK_DISPLAY_ID.getInt(task) != displayId) continue;
                    if (TASK_USER_ID.getInt(task) != userId) continue;
                    if (belongsToPackage(task, packageName)) return task;

                }
            } catch (Throwable error) {
                System.err.println("task-query-error " + errorChain(error));
            }
            return null;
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

    private static final class InputPoint {
        final int x;
        final int y;

        InputPoint(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    private static final class InputInjector {
        private static final int INJECT_ASYNC = 0;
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
                final Class<?> inputManagerClass = Class.forName("android.hardware.input.InputManager");
                final Method getInstance = inputManagerClass.getDeclaredMethod("getInstance");
                getInstance.setAccessible(true);
                INPUT_MANAGER = getInstance.invoke(null);
                final Class<?> inputEventClass = Class.forName("android.view.InputEvent");
                SET_DISPLAY_ID = inputEventClass.getDeclaredMethod("setDisplayId", int.class);
                SET_DISPLAY_ID.setAccessible(true);
                SET_ACTION_BUTTON = MotionEvent.class.getDeclaredMethod("setActionButton", int.class);
                SET_ACTION_BUTTON.setAccessible(true);
                INJECT_INPUT_EVENT = inputManagerClass.getDeclaredMethod("injectInputEvent", inputEventClass, int.class);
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
            final MotionEvent event = MotionEvent.obtain(
                    downTime,
                    eventTime,
                    action,
                    Math.max(0, x),
                    Math.max(0, y),
                    0
            );
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                SET_DISPLAY_ID.invoke(event, displayId);
                final Object injected = INJECT_INPUT_EVENT.invoke(INPUT_MANAGER, event, INJECT_ASYNC);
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
    private static final class EncodedPacket {
        final int flags;
        final long ptsUs;
        final byte[] data;

        EncodedPacket(int flags, long ptsUs, byte[] data) {
            this.flags = flags;
            this.ptsUs = ptsUs;
            this.data = data;
        }
    }



    private static final class ShellContext extends ContextWrapper {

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
    private static String errorChain(Throwable error) {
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

    private static void closeQuietly(LocalServerSocket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    private static void closeQuietly(LocalSocket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    private static void runQuietly(ThrowingRunnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
