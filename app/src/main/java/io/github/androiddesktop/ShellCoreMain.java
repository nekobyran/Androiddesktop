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
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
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

import java.net.BindException;
import java.net.InetAddress;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Standalone shell-UID entry point for app_process.
 *
 * Keep this class independent from Androiddesktop application/Kotlin classes. It owns privileged
 * display creation because an app-owned VirtualDisplay is untrusted and cannot host arbitrary
 * third-party activities on current Android releases.
 */
public final class ShellCoreMain {
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 38388;
    private static final int MAX_DISPLAY_SESSIONS = 6;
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

    private ShellCoreMain() {}

    public static void main(String[] args) throws Exception {
        if (Looper.myLooper() == null) {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper();
            } else {
                Looper.prepare();
            }
        }
        final String expectedToken = resolveExpectedToken(args);
        normalizePrivilegedUid();
        if (!TOKEN_PATTERN.matcher(expectedToken).matches()) {
            throw new IllegalArgumentException("missing or invalid core auth token");
        }
        ShellContext.INSTANCE.getPackageName();
        Runtime.getRuntime().addShutdownHook(new Thread(ShellCoreMain::releaseAllDisplays, "Androiddesktop-core-shutdown"));
        try (ServerSocket server = bindControlServer()) {
            System.out.println("ANDROIDDESKTOP_CORE_READY host=" + HOST + " port=" + PORT + " uid=" + Process.myUid());
            while (true) {
                final Socket accepted = server.accept();
                accepted.setTcpNoDelay(true);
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
    }    private static ServerSocket bindControlServer() throws IOException {
        IOException lastError = null;
        for (int attempt = 0; attempt < 12; attempt++) {
            final ServerSocket server = new ServerSocket();
            server.setReuseAddress(true);
            try {
                server.bind(new InetSocketAddress(InetAddress.getByName(HOST), PORT));
                return server;
            } catch (BindException error) {
                lastError = error;
                runQuietly(server::close);
                if (attempt == 11) break;
                try {
                    Thread.sleep(55L + attempt * 15L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while waiting for stale core port release", interrupted);
                }
            } catch (IOException error) {
                runQuietly(server::close);
                throw error;
            }
        }
        throw lastError != null ? lastError : new BindException("core control port unavailable");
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
    private static void handleClient(String expectedToken, Socket accepted) {
        try (Socket client = accepted;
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
                        || command.startsWith("key|") || command.startsWith("key-event|"))) {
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
    private static String handle(String command) {
        final String[] parts = command.split("\\|", -1);
        final String operation = parts.length == 0 ? "" : parts[0];
        switch (operation) {
            case "ping":
                                return "OK shellUid=" + Process.myUid() + " pid=" + Process.myPid() + " protocol=4";

            case "display-create": {
                if (parts.length != 5) return "ERR usage display-create|width|height|density|fps";
                final Integer width = parseInt(parts[1]);
                final Integer height = parseInt(parts[2]);
                final Integer density = parseInt(parts[3]);
                final Integer fps = parseInt(parts[4]);
                if (width == null || width < 320 || width > 4096) return "ERR invalid width";
                if (height == null || height < 320 || height > 4096) return "ERR invalid height";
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
                            + " streamPort=" + session.streamPort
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
                if (width == null || width < 320 || width > 4096) return "ERR invalid width";
                if (height == null || height < 320 || height > 4096) return "ERR invalid height";
                if (density == null || density < 80 || density > 1000) return "ERR invalid density";
                if (fps == null || fps < 15 || fps > 120) return "ERR invalid fps";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) {
                    session = DISPLAY_SESSIONS.get(oldDisplayId);
                }
                if (session == null) return "ERR display session not found id=" + oldDisplayId;
                try {
                    session.resize(width, height, density);
                    return "OK trustedDisplay displayId=" + session.displayId
                            + " streamPort=" + session.streamPort
                            + " width=" + session.width
                            + " height=" + session.height
                            + " density=" + session.density
                            + " fps=" + session.fps
                            + " codec=avc trusted=" + session.trusted;
                } catch (Throwable error) {
                    return "ERR trusted-display-resize " + errorChain(error);
                }
            }
            case "display-release": {

                if (parts.length != 2) return "ERR usage display-release|displayId";
                final Integer displayId = parseInt(parts[1]);
                if (displayId == null) return "ERR invalid displayId";
                final TrustedDisplaySession session;
                synchronized (DISPLAY_SESSIONS) {
                    session = DISPLAY_SESSIONS.remove(displayId);
                }
                if (session == null) return "ERR display session not found id=" + displayId;
                final int removedTasks = ActivityTaskRouter.removeTasksOnDisplay(displayId);
                final boolean cleared = ActivityTaskRouter.awaitDisplayCleared(displayId, DISPLAY_TEARDOWN_WAIT_MS);
                session.close();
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
            ActivityTaskRouter.removeTasksOnDisplay(session.displayId);
            ActivityTaskRouter.awaitDisplayCleared(session.displayId, DISPLAY_TEARDOWN_WAIT_MS);
            session.close();
        }
                return "OK display released-all count=" + sessions.size();
            }
            case "launch": {
                if (parts.length != 3) return "ERR usage launch|displayId|package";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                synchronized (DISPLAY_SESSIONS) {
                    if (!DISPLAY_SESSIONS.containsKey(displayId)) return "ERR trusted display not owned id=" + displayId;
                }

                                try {
                    return ActivityTaskRouter.launchOnDisplay(displayId, pkg);
                } catch (Throwable error) {
                    return "ERR task-router " + errorChain(error);
                }

            }

            case "task-move": {
                if (parts.length != 4) return "ERR usage task-move|source|target|package";
                final Integer source = parseInt(parts[1]);
                final Integer target = parseInt(parts[2]);
                final String pkg = validPackage(parts[3]);
                if (source == null || target == null || pkg == null) return "ERR invalid task-move arguments";
                synchronized (DISPLAY_SESSIONS) {
                    if (!DISPLAY_SESSIONS.containsKey(source)) return "ERR trusted display not owned id=" + source;
                    if (target != 0 && !DISPLAY_SESSIONS.containsKey(target)) return "ERR trusted display not owned id=" + target;
                }
                return ActivityTaskRouter.moveTaskToDisplay(source, target, pkg);
            }

                        case "task-status": {
                if (parts.length != 3) return "ERR usage task-status|displayId|package";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                synchronized (DISPLAY_SESSIONS) {
                    if (!DISPLAY_SESSIONS.containsKey(displayId)) return "ERR trusted display not owned id=" + displayId;
                }
                try {
                    return ActivityTaskRouter.taskStatus(displayId, pkg);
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
                final long now = android.os.SystemClock.uptimeMillis();
                final String down = InputInjector.touch(displayId, MotionEvent.ACTION_DOWN, x, y, now, now);
                if (!down.startsWith("OK")) return down;
                return InputInjector.touch(displayId, MotionEvent.ACTION_UP, x, y, now, android.os.SystemClock.uptimeMillis());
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
                return InputInjector.touch(displayId, action, x, y, downTime, eventTime);
            }
            case "key": {
                if (parts.length != 3) return "ERR usage key|displayId|keyCode";
                final Integer displayId = parseInt(parts[1]);
                final Integer keyCode = parseInt(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (keyCode == null) return "ERR invalid keyCode";
                final long now = android.os.SystemClock.uptimeMillis();
                final String down = InputInjector.key(displayId, KeyEvent.ACTION_DOWN, keyCode, now, now, 0, 0);
                if (!down.startsWith("OK")) return down;
                return InputInjector.key(displayId, KeyEvent.ACTION_UP, keyCode, now, android.os.SystemClock.uptimeMillis(), 0, 0);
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
                if (downTime == null || eventTime == null || downTime < 0L || eventTime < downTime) return "ERR invalid key event time";
                if (metaState == null || repeatCount == null || repeatCount < 0) return "ERR invalid key state";
                return InputInjector.key(displayId, action, keyCode, downTime, eventTime, metaState, repeatCount);
            }
            default:
                return "ERR unknown command";
        }
    }

    private static final class TrustedDisplaySession implements AutoCloseable {
        volatile int width;
        volatile int height;
        volatile int density;
        final int fps;
        final int displayId;
                final int streamPort;
        final boolean trusted;
        final MediaCodec encoder;
        final Surface encoderSurface;
        final VirtualDisplay virtualDisplay;
        final ServerSocket streamServer;
        final Thread acceptThread;
        final Thread encodeThread;
        final Object clientLock = new Object();
        final List<EncodedPacket> codecConfig = new ArrayList<>();
        volatile Socket streamClient;
        volatile DataOutputStream streamOutput;
        volatile boolean closed;

        private TrustedDisplaySession(
                int width,
                int height,
                int density,
                                int fps,
                boolean trusted,
                MediaCodec encoder,
                Surface encoderSurface,
                VirtualDisplay virtualDisplay,
                ServerSocket streamServer
        ) {
            this.width = width;
            this.height = height;
            this.density = density;
            this.fps = fps;
            this.trusted = trusted;
            this.encoder = encoder;
            this.encoderSurface = encoderSurface;
            this.virtualDisplay = virtualDisplay;
            this.displayId = virtualDisplay.getDisplay().getDisplayId();
            this.streamServer = streamServer;
            this.streamPort = streamServer.getLocalPort();
            this.acceptThread = new Thread(this::acceptLoop, "Androiddesktop-display-accept-" + displayId);
            this.acceptThread.setDaemon(true);
            this.encodeThread = new Thread(this::encodeLoop, "Androiddesktop-display-encode-" + displayId);
            this.encodeThread.setDaemon(true);
        }

        static TrustedDisplaySession create(int width, int height, int density, int fps) throws Exception {
            final int ownerUid = Process.myUid();
            if (ownerUid != Process.SHELL_UID && ownerUid != Process.SYSTEM_UID && ownerUid != 0) {
                throw new SecurityException("embedded display owner uid=" + ownerUid + " expectedShellSystemOrRoot");
            }
            final MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            Surface inputSurface = null;
            VirtualDisplay display = null;
            ServerSocket streamServer = null;
            try {
                final MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
                final long pixelsPerSecond = (long) width * height * fps;
                final int bitrate = (int) Math.max(1_500_000L, Math.min(16_000_000L, pixelsPerSecond / 5L));
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
                format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                inputSurface = encoder.createInputSurface();
                encoder.start();

                streamServer = new ServerSocket();
                streamServer.setReuseAddress(true);
                streamServer.bind(new InetSocketAddress(InetAddress.getByName(HOST), 0));

                final Constructor<DisplayManager> constructor = DisplayManager.class.getDeclaredConstructor(Context.class);
                constructor.setAccessible(true);
                final DisplayManager displayManager = constructor.newInstance(ShellContext.INSTANCE);
                final boolean trusted = ShellContext.INSTANCE.checkPermission(
                        ADD_TRUSTED_DISPLAY_PERMISSION, Process.myPid(), ownerUid)
                        == PackageManager.PERMISSION_GRANTED;
                final int flags = buildDisplayFlags(trusted);
                display = displayManager.createVirtualDisplay(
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

                final TrustedDisplaySession session = new TrustedDisplaySession(
                        width, height, density, fps, trusted, encoder, inputSurface, display, streamServer);
                session.acceptThread.start();
                session.encodeThread.start();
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
            if (Build.VERSION.SDK_INT >= 33) {
                flags |= requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP")
                        | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED");
                flags |= optionalDisplayFlag("VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED");
            }
            if (Build.VERSION.SDK_INT >= 34) {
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
        synchronized void resize(int width, int height, int density) {
            if (closed) throw new IllegalStateException("display session already closed id=" + displayId);
            virtualDisplay.resize(width, height, density);
            this.width = width;
            this.height = height;
            this.density = density;
            requestSyncFrame();
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    final Socket client = streamServer.accept();
                    client.setTcpNoDelay(true);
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

        private void encodeLoop() {
            final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            try {
                while (!closed) {
                    final int index = encoder.dequeueOutputBuffer(info, 10_000L);
                    if (index >= 0) {
                        try {
                            if (info.size > 0) {
                                final ByteBuffer buffer = encoder.getOutputBuffer(index);
                                if (buffer == null) throw new IllegalStateException("encoder output buffer null index=" + index);
                                buffer.position(info.offset);
                                buffer.limit(info.offset + info.size);
                                final byte[] data = new byte[info.size];
                                buffer.get(data);
                                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                    cacheCodecConfig(new EncodedPacket(info.flags, info.presentationTimeUs, data));
                                }
                                sendPacket(info.flags, info.presentationTimeUs, data);
                            }
                        } finally {
                            encoder.releaseOutputBuffer(index, false);
                        }
                    } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        cacheCodecConfigFromFormat(encoder.getOutputFormat());
                    }
                }
            } catch (Throwable error) {
                if (!closed) System.err.println("trusted-display-encoder display=" + displayId + " " + errorChain(error));
            }
        }

        private void cacheCodecConfigFromFormat(MediaFormat format) {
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

        private void cacheCodecConfig(EncodedPacket packet) {
            if (packet.data.length == 0) return;
            synchronized (clientLock) {
                codecConfig.clear();
                codecConfig.add(packet);
            }
        }

        private void requestSyncFrame() {
            final Bundle parameters = new Bundle();
            parameters.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(parameters);
        }

        private void sendPacket(int flags, long ptsUs, byte[] data) {
            if (data.length <= 0 || data.length > MAX_STREAM_PACKET_BYTES) return;
            synchronized (clientLock) {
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
        public void close() {
            if (closed) return;
            closed = true;
            closeQuietly(streamServer);
            synchronized (clientLock) {
                closeClientLocked();
            }
            acceptThread.interrupt();
            encodeThread.interrupt();
            runQuietly(virtualDisplay::release);
            runQuietly(encoder::stop);
            runQuietly(encoder::release);
            runQuietly(encoderSurface::release);
        }

        private void closeClientLocked() {
            final DataOutputStream output = streamOutput;
            streamOutput = null;
            if (output != null) runQuietly(output::close);
            final Socket client = streamClient;
            streamClient = null;
            if (client != null) closeQuietly(client);
        }
    }

        @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    private static final class ActivityTaskRouter {
        private static final String KEY_LAUNCH_DISPLAY_ID = "android.activity.launchDisplayId";
        private static final int USER_CURRENT = -2;
        private static final Object ACTIVITY_TASK_MANAGER;
                private static final Method START_ACTIVITY_AS_USER;
                private static final Method GET_TASKS;
                private static final Field TASK_DISPLAY_ID;
        private static final Method MOVE_ROOT_TASK_TO_DISPLAY;
        private static final Method REMOVE_TASK;
        private static final Method SET_TASK_WINDOWING_MODE;
        private static final Method RESIZE_TASK;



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

                                MOVE_ROOT_TASK_TO_DISPLAY = ACTIVITY_TASK_MANAGER.getClass().getMethod(
                        "moveRootTaskToDisplay", int.class, int.class
                );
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

            } catch (Throwable error) {
                throw new ExceptionInInitializerError(error);
            }
        }

        static String launchOnDisplay(int displayId, String packageName) {
            final Intent launchIntent = resolveLaunchIntent(packageName);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            final Bundle options = new Bundle();
            options.putInt(KEY_LAUNCH_DISPLAY_ID, displayId);
            final int startResult;
            try {
                startResult = (Integer) START_ACTIVITY_AS_USER.invoke(
                        ACTIVITY_TASK_MANAGER,
                        null,
                        SHELL_PACKAGE,
                        null,
                        launchIntent,
                        null,
                        null,
                        null,
                        0,
                        0,
                        null,
                        options,
                        USER_CURRENT
                );
            } catch (Throwable error) {
                return "ERR task-launch " + errorChain(error);
            }
            if (startResult < 0) return "ERR task-launch result=" + startResult;
            final ActivityManager.RunningTaskInfo task = awaitTaskOnDisplay(displayId, packageName, 5_000L);
            if (task == null) {
                return "ERR task-launch accepted result=" + startResult
                        + " but package=" + packageName + " not present on display=" + displayId;
            }
            final ComponentName top = task.topActivity;
            return "OK taskLaunch displayId=" + displayId
                    + " taskId=" + taskId(task)
                    + " startResult=" + startResult
                    + " top=" + (top != null ? safe(top.flattenToShortString()) : packageName);
        }

                                static String taskStatus(int displayId, String packageName) {
            final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName);
            if (task == null) {
                return "ERR task-status package=" + packageName + " not present on display=" + displayId;
            }
            final ComponentName top = task.topActivity;
            if (top == null || !packageName.equals(top.getPackageName())) {
                return "ERR task-status package=" + packageName + " not top on display=" + displayId
                        + " top=" + (top != null ? safe(top.flattenToShortString()) : "null");
            }
            return "OK taskStatus displayId=" + displayId
                    + " taskId=" + taskId(task)
                    + " top=" + safe(top.flattenToShortString());
        }

        static String moveTaskToDisplay(int sourceDisplayId, int targetDisplayId, String packageName) {
            final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(sourceDisplayId, packageName);
            if (task == null) {
                return "ERR task-move source task not found package=" + packageName + " display=" + sourceDisplayId;
            }
            try {
                MOVE_ROOT_TASK_TO_DISPLAY.invoke(ACTIVITY_TASK_MANAGER, taskId(task), targetDisplayId);
            } catch (Throwable error) {
                return "ERR task-move " + errorChain(error);
            }
            final ActivityManager.RunningTaskInfo moved = awaitTaskOnDisplay(targetDisplayId, packageName, 5_000L);
            if (moved == null) {
                return "ERR task-move package=" + packageName + " not present on target display=" + targetDisplayId;
            }
            return "OK taskMove taskId=" + taskId(moved) + " from=" + sourceDisplayId + " to=" + targetDisplayId;
        }

                static String launchFreeform(String packageName, Rect requestedBounds) {
            final Intent launchIntent = resolveLaunchIntent(packageName);
            if (launchIntent == null) return "ERR launcher activity not found for " + packageName;
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            final int startResult;
            try {
                startResult = (Integer) START_ACTIVITY_AS_USER.invoke(
                        ACTIVITY_TASK_MANAGER,
                        null,
                        SHELL_PACKAGE,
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
            final ActivityManager.RunningTaskInfo task = awaitTaskOnDisplay(0, packageName, 4_000L);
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
                final ActivityManager.RunningTaskInfo current = findTaskOnDisplay(0, packageName);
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
                if (android.os.SystemClock.uptimeMillis() >= deadline) return false;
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
        private static Intent resolveLaunchIntent(String packageName) {

            final android.content.pm.PackageManager packageManager = ShellContext.INSTANCE.getPackageManager();
            Intent intent = packageManager.getLaunchIntentForPackage(packageName);
            if (intent == null) intent = packageManager.getLeanbackLaunchIntentForPackage(packageName);
            return intent;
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

        private static ActivityManager.RunningTaskInfo findTaskOnDisplay(int displayId, String packageName) {
            try {
                final Object raw = getTasks(displayId);

                if (!(raw instanceof List<?>)) return null;
                for (Object item : (List<?>) raw) {
                    if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                                        final ActivityManager.RunningTaskInfo task = (ActivityManager.RunningTaskInfo) item;
                                        if (TASK_DISPLAY_ID.getInt(task) != displayId) continue;
                    if (belongsToPackage(task, packageName)) return task;

                }
            } catch (Throwable error) {
                System.err.println("task-query-error " + errorChain(error));
            }
            return null;
        }

        private static ActivityManager.RunningTaskInfo awaitTaskOnDisplay(int displayId, String packageName, long timeoutMs) {
            final long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
            do {
                final ActivityManager.RunningTaskInfo task = findTaskOnDisplay(displayId, packageName);
                if (task != null) return task;
                android.os.SystemClock.sleep(25L);
            } while (android.os.SystemClock.uptimeMillis() < deadline);
            return findTaskOnDisplay(displayId, packageName);
        }

        private static boolean belongsToPackage(ActivityManager.RunningTaskInfo task, String packageName) {
            if (task.topActivity != null && packageName.equals(task.topActivity.getPackageName())) return true;
            if (task.baseActivity != null && packageName.equals(task.baseActivity.getPackageName())) return true;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
            final Intent baseIntent = task.baseIntent;

            final ComponentName component = baseIntent != null ? baseIntent.getComponent() : null;
            return component != null && packageName.equals(component.getPackageName());
        }
    }

    @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    private static final class InputInjector {
        private static final int INJECT_ASYNC = 0;
        private static final Object INPUT_MANAGER;
        private static final Method SET_DISPLAY_ID;
        private static final Method INJECT_INPUT_EVENT;

        static {
            try {
                final Class<?> inputManagerClass = Class.forName("android.hardware.input.InputManager");
                final Method getInstance = inputManagerClass.getDeclaredMethod("getInstance");
                getInstance.setAccessible(true);
                INPUT_MANAGER = getInstance.invoke(null);
                final Class<?> inputEventClass = Class.forName("android.view.InputEvent");
                SET_DISPLAY_ID = inputEventClass.getDeclaredMethod("setDisplayId", int.class);
                SET_DISPLAY_ID.setAccessible(true);
                INJECT_INPUT_EVENT = inputManagerClass.getDeclaredMethod("injectInputEvent", inputEventClass, int.class);
                INJECT_INPUT_EVENT.setAccessible(true);
            } catch (Throwable error) {
                throw new ExceptionInInitializerError(error);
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

        static String key(int displayId, int action, int keyCode, long downTime, long eventTime, int metaState, int repeatCount) {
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
                return Boolean.TRUE.equals(injected) ? "OK key" : "ERR key injection rejected";
            } catch (Throwable error) {
                return "ERR key injection " + errorChain(error);
            }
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
            ActivityTaskRouter.removeTasksOnDisplay(session.displayId);
            session.close();
        }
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
    private static String errorChain(Throwable error) {
        final StringBuilder text = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 4) {
            if (depth > 0) text.append(" <- ");
            text.append(current.getClass().getSimpleName());
            final String message = safe(current.getMessage()).trim();
            if (!message.isEmpty()) text.append(": ").append(message);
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

    private static void closeQuietly(ServerSocket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
            // Resource release only.
        }
    }

    private static void closeQuietly(Socket socket) {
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
