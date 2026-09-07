package io.github.androiddesktop;

import android.annotation.TargetApi;
import android.app.ActivityManager;
import android.graphics.Rect;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Standalone shell-UID entry point for app_process/dalvikvm.
 *
 * Keep this class independent from Androiddesktop application/Kotlin classes. It owns privileged
 * display creation because an app-owned VirtualDisplay is untrusted and cannot host arbitrary
 * third-party activities on current Android releases.
 */
public final class ShellCoreMain {
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 38388;
    private static final int MAX_DISPLAY_SESSIONS = 6;
    private static final int STREAM_MAGIC = 0x41445631; // "ADV1"
    private static final int MAX_STREAM_PACKET_BYTES = 8 * 1024 * 1024;
    private static final String SHELL_PACKAGE = "com.android.shell";

    // Hidden DisplayManager flags copied from current AOSP, matching scrcpy's new-display path.
    private static final int VD_FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int VD_FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int VD_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int VD_FLAG_TRUSTED = 1 << 10;
        private static final int VD_FLAG_OWN_DISPLAY_GROUP = 1 << 11;

    private static final int VD_FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;

    private static final int VD_FLAG_OWN_FOCUS = 1 << 14;
    private static final int VD_FLAG_DEVICE_DISPLAY_GROUP = 1 << 15;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{40,64}");
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");
    private static final Pattern COMPONENT_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+");
    private static final Map<Integer, TrustedDisplaySession> DISPLAY_SESSIONS = new HashMap<>();

    private ShellCoreMain() {}

    public static void main(String[] args) throws Exception {
        final String expectedToken = args != null && args.length > 0 ? args[0].trim() : "";
        if (!TOKEN_PATTERN.matcher(expectedToken).matches()) {
            throw new IllegalArgumentException("missing or invalid core auth token");
        }

        Runtime.getRuntime().addShutdownHook(new Thread(ShellCoreMain::releaseAllDisplays, "Androiddesktop-core-shutdown"));
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName(HOST), PORT));
            System.out.println("ANDROIDDESKTOP_CORE_READY host=" + HOST + " port=" + PORT + " uid=" + Process.myUid());
            while (true) {
                final Socket accepted = server.accept();
                try (Socket client = accepted;
                     BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                     OutputStreamWriter writer = new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8)) {
                    final String request = safe(reader.readLine());
                    final int delimiter = request.indexOf('|');
                    final String suppliedToken = delimiter > 0 ? request.substring(0, delimiter) : "";
                    final String command = delimiter > 0 ? request.substring(delimiter + 1) : "";
                    final String response = constantTimeEquals(expectedToken, suppliedToken)
                            ? handle(command)
                            : "ERR auth";
                    writer.write(response.replace('\n', ' '));
                    writer.write("\n");
                    writer.flush();
                } catch (Throwable error) {
                    System.err.println("core-client-error " + error.getClass().getSimpleName() + ": " + safe(error.getMessage()));
                }
            }
        } finally {
            releaseAllDisplays();
        }
    }

    private static String handle(String command) {
        final String[] parts = command.split("\\|", -1);
        final String operation = parts.length == 0 ? "" : parts[0];
        switch (operation) {
            case "ping":
                return "OK shellUid=" + Process.myUid() + " pid=" + Process.myPid();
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
                            + " codec=avc trusted=true";
                } catch (Throwable error) {
                    if (session != null) session.close();
                    return "ERR trusted-display-create " + errorChain(error);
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
                session.close();
                return "OK display released id=" + displayId;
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
                final String component = resolveLauncherComponent(pkg);
                if (component == null) return "ERR launcher activity not found for " + pkg;
                return exec(
                        "/system/bin/am", "start", "-W",
                        "--user", "current",
                        "--display", String.valueOf(displayId),
                        "-a", "android.intent.action.MAIN",
                        "-c", "android.intent.category.LAUNCHER",
                                                "-f", "0x10200000",
                        "-n", component
                );
            }
                        case "task-find": {
                if (parts.length != 2) return "ERR usage task-find|package";
                final String pkg = validPackage(parts[1]);
                if (pkg == null) return "ERR invalid package";
                try {
                    final int taskId = SystemTaskController.findTaskId(pkg);
                    return taskId > 0 ? "OK taskId=" + taskId : "ERR task not found package=" + pkg;
                } catch (Throwable error) {
                    return "ERR task-find " + errorChain(error);
                }
            }
            case "task-freeform": {
                if (parts.length != 6) return "ERR usage task-freeform|taskId|left|top|right|bottom";
                final Integer taskId = parseInt(parts[1]);
                final Integer left = parseInt(parts[2]);
                final Integer top = parseInt(parts[3]);
                final Integer right = parseInt(parts[4]);
                final Integer bottom = parseInt(parts[5]);
                if (taskId == null || taskId <= 0) return "ERR invalid taskId";
                if (!validBounds(left, top, right, bottom)) return "ERR invalid bounds";
                try {
                    final Rect bounds = new Rect(left, top, right, bottom);
                    SystemTaskController.setFreeform(taskId, bounds);
                    return "OK taskFreeform taskId=" + taskId + " bounds=" + bounds.flattenToString();
                } catch (Throwable error) {
                    return "ERR task-freeform " + errorChain(error);
                }
            }
            case "task-resize": {
                if (parts.length != 6) return "ERR usage task-resize|taskId|left|top|right|bottom";
                final Integer taskId = parseInt(parts[1]);
                final Integer left = parseInt(parts[2]);
                final Integer top = parseInt(parts[3]);
                final Integer right = parseInt(parts[4]);
                final Integer bottom = parseInt(parts[5]);
                if (taskId == null || taskId <= 0) return "ERR invalid taskId";
                if (!validBounds(left, top, right, bottom)) return "ERR invalid bounds";
                try {
                    final Rect bounds = new Rect(left, top, right, bottom);
                    SystemTaskController.resize(taskId, bounds);
                    return "OK taskResize taskId=" + taskId + " bounds=" + bounds.flattenToString();
                } catch (Throwable error) {
                    return "ERR task-resize " + errorChain(error);
                }
            }
            case "task-remove": {
                if (parts.length != 2) return "ERR usage task-remove|taskId";
                final Integer taskId = parseInt(parts[1]);
                if (taskId == null || taskId <= 0) return "ERR invalid taskId";
                try {
                    final boolean removed = SystemTaskController.remove(taskId);
                    return removed ? "OK taskRemoved taskId=" + taskId : "ERR task remove rejected taskId=" + taskId;
                } catch (Throwable error) {
                    return "ERR task-remove " + errorChain(error);
                }
            }
            case "tap": {

                if (parts.length != 4) return "ERR usage tap|displayId|x|y";
                final Integer displayId = parseInt(parts[1]);
                final Integer x = parseInt(parts[2]);
                final Integer y = parseInt(parts[3]);
                if (displayId == null) return "ERR invalid displayId";
                if (x == null) return "ERR invalid x";
                if (y == null) return "ERR invalid y";
                return exec("/system/bin/input", "-d", String.valueOf(displayId), "tap", String.valueOf(x), String.valueOf(y));
            }
            case "key": {
                if (parts.length != 3) return "ERR usage key|displayId|keyCode";
                final Integer displayId = parseInt(parts[1]);
                final Integer keyCode = parseInt(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (keyCode == null) return "ERR invalid keyCode";
                return exec("/system/bin/input", "-d", String.valueOf(displayId), "keyevent", String.valueOf(keyCode));
            }
            default:
                return "ERR unknown command";
        }
    }

    private static final class TrustedDisplaySession implements AutoCloseable {
        final int width;
        final int height;
        final int density;
        final int fps;
        final int displayId;
        final int streamPort;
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
                MediaCodec encoder,
                Surface encoderSurface,
                VirtualDisplay virtualDisplay,
                ServerSocket streamServer
        ) {
            this.width = width;
            this.height = height;
            this.density = density;
            this.fps = fps;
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
            if (ownerUid != Process.SHELL_UID && ownerUid != 0) {
                throw new SecurityException("trusted display owner uid=" + ownerUid + " expectedShellOrRoot");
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

                final int flags = buildTrustedDisplayFlags();
                final Constructor<DisplayManager> constructor = DisplayManager.class.getDeclaredConstructor(Context.class);
                constructor.setAccessible(true);
                final DisplayManager displayManager = constructor.newInstance(ShellContext.INSTANCE);
                display = displayManager.createVirtualDisplay(
                        "Androiddesktop-trusted-" + Process.myPid() + "-" + System.nanoTime(),
                        width,
                        height,
                        density,
                        inputSurface,
                        flags
                );
                if (display == null) throw new IllegalStateException("DisplayManager.createVirtualDisplay returned null flags=0x" + Integer.toHexString(flags));

                final TrustedDisplaySession session = new TrustedDisplaySession(
                        width, height, density, fps, encoder, inputSurface, display, streamServer);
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

        private static int buildTrustedDisplayFlags() {
            int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                    | VD_FLAG_SUPPORTS_TOUCH
                    | VD_FLAG_ROTATES_WITH_CONTENT
                    | VD_FLAG_DESTROY_CONTENT_ON_REMOVAL;
            if (Build.VERSION.SDK_INT >= 33) {
                                flags |= VD_FLAG_TRUSTED
                        | VD_FLAG_OWN_DISPLAY_GROUP
                        | VD_FLAG_TOUCH_FEEDBACK_DISABLED;

            }
            if (Build.VERSION.SDK_INT >= 34) {
                flags |= VD_FLAG_OWN_FOCUS | VD_FLAG_DEVICE_DISPLAY_GROUP;
            }
            return flags;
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

        /** Direct privileged ActivityTaskManager interface; no `am`/shell command is used here. */
    private static final class SystemTaskController {
        private static final String I_ACTIVITY_TASK_MANAGER = "android.app.IActivityTaskManager";
        private static final int WINDOWING_MODE_FREEFORM = 5;
        private static final int RESIZE_MODE_USER_FORCED = 3;
        private static final int INVALID_DISPLAY = -1;
        private static final int MAX_TASKS = 96;

        private static Object service() throws Exception {
            final Class<?> activityTaskManager = Class.forName("android.app.ActivityTaskManager");
            final Method getService = activityTaskManager.getDeclaredMethod("getService");
            getService.setAccessible(true);
            final Object service = getService.invoke(null);
            if (service == null) throw new IllegalStateException("ActivityTaskManager.getService returned null");
            return service;
        }

        private static Object invoke(String name, Class<?>[] parameterTypes, Object... args) throws Exception {
            final Class<?> api = Class.forName(I_ACTIVITY_TASK_MANAGER);
            final Method method = api.getMethod(name, parameterTypes);
            method.setAccessible(true);
            return method.invoke(service(), args);
        }

        static int findTaskId(String packageName) throws Exception {
            final Object raw = invoke(
                    "getTasks",
                    new Class<?>[] {int.class, boolean.class, boolean.class, int.class},
                    MAX_TASKS, false, false, INVALID_DISPLAY
            );
            if (!(raw instanceof List)) return -1;
            final List<?> tasks = (List<?>) raw;
            for (Object item : tasks) {
                if (!(item instanceof ActivityManager.RunningTaskInfo)) continue;
                final ActivityManager.RunningTaskInfo info = (ActivityManager.RunningTaskInfo) item;
                if ((info.baseIntent != null && info.baseIntent.getComponent() != null
                        && packageName.equals(info.baseIntent.getComponent().getPackageName()))
                        || (info.topActivity != null && packageName.equals(info.topActivity.getPackageName()))
                        || (info.baseActivity != null && packageName.equals(info.baseActivity.getPackageName()))) {
                    return info.taskId;
                }
            }
            return -1;
        }

        static void setFreeform(int taskId, Rect bounds) throws Exception {
            final Object modeResult = invoke(
                    "setTaskWindowingMode",
                    new Class<?>[] {int.class, int.class, boolean.class},
                    taskId, WINDOWING_MODE_FREEFORM, true
            );
            if (modeResult instanceof Boolean && !((Boolean) modeResult)) {
                throw new IllegalStateException("setTaskWindowingMode rejected taskId=" + taskId);
            }
            resize(taskId, bounds);
        }

        static void resize(int taskId, Rect bounds) throws Exception {
            final Object resizeResult = invoke(
                    "resizeTask",
                    new Class<?>[] {int.class, Rect.class, int.class},
                    taskId, bounds, RESIZE_MODE_USER_FORCED
            );
            if (resizeResult instanceof Boolean && !((Boolean) resizeResult)) {
                throw new IllegalStateException("resizeTask rejected taskId=" + taskId + " bounds=" + bounds);
            }
        }

        static boolean remove(int taskId) throws Exception {
            final Object result = invoke("removeTask", new Class<?>[] {int.class}, taskId);
            return !(result instanceof Boolean) || ((Boolean) result);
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
            return SHELL_PACKAGE;
        }

        @Override
        public String getOpPackageName() {
            return SHELL_PACKAGE;
        }

        @Override
        public ApplicationInfo getApplicationInfo() {
            final ApplicationInfo info = new ApplicationInfo();
            info.packageName = SHELL_PACKAGE;
            info.uid = Process.myUid();
            return info;
        }

        @TargetApi(31)
        @Override
        public AttributionSource getAttributionSource() {
            if (Build.VERSION.SDK_INT < 31) return null;
            final AttributionSource.Builder builder = new AttributionSource.Builder(Process.myUid())
                    .setPackageName(SHELL_PACKAGE);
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
        for (TrustedDisplaySession session : sessions) session.close();
    }

    private static String resolveLauncherComponent(String pkg) {
        final String[][] candidates = new String[][] {
                {"/system/bin/cmd", "package", "resolve-activity", "--brief", "--user", "current", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", pkg},
                {"/system/bin/pm", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", pkg},
        };
        for (String[] candidate : candidates) {
            final String output = execCapture(candidate);
            if (output == null) continue;
            for (String line : output.split("\\R")) {
                final String trimmed = line.trim();
                if (COMPONENT_PATTERN.matcher(trimmed).matches()) return trimmed;
            }
        }
        return null;
    }

    private static String execCapture(String... argv) {
        try {
            final List<String> command = new ArrayList<>(argv.length);
            for (String value : argv) command.add(value);
            final java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!waitForExit(process, 4_000L)) {
                process.destroy();
                return null;
            }
            if (process.exitValue() != 0) return null;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                final StringBuilder text = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null && text.length() < 512) {
                    if (text.length() > 0) text.append('\n');
                    text.append(line);
                }
                return text.toString().trim();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String exec(String... argv) {
        try {
            final List<String> command = new ArrayList<>(argv.length);
            for (String value : argv) command.add(value);
            final java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!waitForExit(process, 8_000L)) {
                process.destroy();
                return "ERR timeout " + (argv.length > 0 ? argv[0] : "");
            }
            final String output;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                final StringBuilder text = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null && text.length() < 800) {
                    if (text.length() > 0) text.append(' ');
                    text.append(line);
                }
                output = text.toString().trim();
            }
            if (process.exitValue() == 0) return "OK " + limit(output, 700);
            return "ERR exit=" + process.exitValue() + " " + limit(output, 700);
        } catch (Throwable error) {
            return "ERR " + errorChain(error);
        }
    }

    private static boolean waitForExit(java.lang.Process process, long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException ignored) {
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException ignored) {
            return false;
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String validPackage(String value) {
        final String trimmed = safe(value).trim();
        return PACKAGE_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

        private static boolean validBounds(Integer left, Integer top, Integer right, Integer bottom) {
        return left != null && top != null && right != null && bottom != null
                && left >= 0 && top >= 0 && right > left && bottom > top
                && right - left >= 120 && bottom - top >= 120;
    }

    private static Integer parseInt(String value) {
        try {
            return Integer.valueOf(value);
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
