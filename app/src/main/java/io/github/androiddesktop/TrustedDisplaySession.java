package io.github.androiddesktop;

import static io.github.androiddesktop.ShellCoreMain.ADD_TRUSTED_DISPLAY_PERMISSION;
import static io.github.androiddesktop.ShellCoreMain.ActivityTaskRouter;
import static io.github.androiddesktop.ShellCoreMain.DisplayAccessibility;
import static io.github.androiddesktop.ShellCoreMain.InputInjector;
import static io.github.androiddesktop.ShellCoreMain.InputPoint;
import static io.github.androiddesktop.ShellCoreMain.ShellContext;
import static io.github.androiddesktop.ShellCoreMain.allocateLegacyMirrorSessionId;
import static io.github.androiddesktop.ShellCoreMain.closeQuietly;
import static io.github.androiddesktop.ShellCoreMain.errorChain;
import static io.github.androiddesktop.ShellCoreMain.runQuietly;
import static io.github.androiddesktop.ShellCoreMain.validStreamToken;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.MotionEvent;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Privileged capture, encoding and lifecycle of one retained Android display. */
final class TrustedDisplaySession implements AutoCloseable {
    private static final DisplayEncoderSlots ENCODERS = new DisplayEncoderSlots(9);
    private static final int MIRROR_SOURCE_DISPLAY_ID = 0;
    private static final int STREAM_MAGIC = 0x41445631; // "ADV1"
    private static final int MAX_STREAM_PACKET_BYTES = 8 * 1024 * 1024;
    private static final long HIDDEN_INPUT_IDLE_MS = 8_000L;
    private static final long HIDDEN_INPUT_FRAME_WAIT_MS = 600L;
    private static final long HIDDEN_INPUT_SETTLE_MS = 250L;
    private static final ScheduledExecutorService IDLE_ENCODER_REAPER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Androiddesktop-idle-encoder-reaper");
        thread.setDaemon(true);
        return thread;
    });

    volatile int width;
    volatile int height;
    volatile int density;
    volatile int codedWidth;
    volatile int codedHeight;
    final int fps;
    int frameLimit;
    int codedFrameLimit;
    private int workerCpuPercent = 100;
    private volatile FrameCpuBudget encoderBudget = new FrameCpuBudget();
    private volatile int encoderTid;
    private DisplayEncoderSlots.Lease encoderSlot;
    final int displayId;
    final boolean mirror;
    final boolean replayRemoteGop;
    final int inputSourceDisplayId;
    final String streamName;
    final boolean trusted;
    final boolean backgroundLaunchEligible;
    volatile int sourceWidth;
    volatile int sourceHeight;
    volatile int sourceRotation;
    volatile int sourceLayerStack;
    volatile DisplayManager sourceDisplayManager;
    volatile DisplayManager.DisplayListener sourceDisplayListener;
    volatile HandlerThread sourceDisplayThread;
    volatile boolean mirrorCaptureStale;
    volatile MediaCodec encoder;
    volatile Surface encoderSurface;
    volatile VirtualDisplay virtualDisplay;
    volatile LegacyMirrorOutput legacyMirrorOutput;
    final boolean direct;
    private final DirectDisplayOutput localOutput;
    final LocalServerSocket streamServer;
    final Thread acceptThread;
    volatile Thread encodeThread;
    volatile int encodeGeneration;
    volatile boolean visible = true;
    volatile long encodedFrames;
    volatile boolean encoderReleasePending;
    volatile boolean encoderReleaseConfirmed;
    final Object renderLock = new Object();
    ScheduledFuture<?> idleRelease;
    final long instanceNanos = android.os.SystemClock.elapsedRealtimeNanos();
    private String taskPackage;
    private int taskUser;
    private volatile boolean taskRemoved;
    long hiddenSinceMs;
    long idleReleaseGeneration;
    volatile ImageReader hiddenInputReader;
    ScheduledFuture<?> hiddenInputRelease;
    long hiddenInputReleaseGeneration;
    boolean hiddenInputSurfaceAttached;
    final Object clientLock = new Object();
    final List<EncodedPacket> codecConfig = new ArrayList<>();
    final List<EncodedPacket> remoteGop = new ArrayList<>();
    int remoteGopBytes;
    long lastMirrorPtsUs = -1;
    long mirrorPtsOffsetUs;
    boolean mirrorEncoderChanged;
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
            boolean replayRemoteGop,
            MediaCodec encoder,
            Surface encoderSurface,
            VirtualDisplay virtualDisplay,
            LegacyMirrorOutput legacyMirrorOutput,
            int displayId,
            int displayFlags,
            LocalServerSocket streamServer
    ) {
        this.width = width;
        this.height = height;
        this.codedWidth = width;
        this.codedHeight = height;
        this.density = density;
        this.fps = fps;
        this.frameLimit = fps;
        this.codedFrameLimit = fps;
        this.mirror = mirror;
        this.trusted = trusted;
        this.backgroundLaunchEligible = supportsBackgroundLaunch(trusted, displayFlags);
        this.replayRemoteGop = replayRemoteGop;
        this.encoder = encoder;
        this.encoderSurface = encoderSurface;
        this.virtualDisplay = virtualDisplay;
        this.legacyMirrorOutput = legacyMirrorOutput;
        this.displayId = displayId;
        this.inputSourceDisplayId = mirror ? MIRROR_SOURCE_DISPLAY_ID : displayId;
        if (!mirror && inputSourceDisplayId == MIRROR_SOURCE_DISPLAY_ID) {
            throw new IllegalArgumentException("task display must not target the physical display");
        }
        this.streamServer = streamServer;
        this.direct = streamServer == null;
        localOutput = direct ? new DirectDisplayOutput(virtualDisplay) : null;
        if (direct) {
            streamName = "surface_" + displayId;
            acceptThread = null;
            visible = false;
            codedWidth = codedHeight = codedFrameLimit = 0;
            return;
        }
        this.streamName = streamServer.getLocalSocketAddress().getName();
        this.acceptThread = new Thread(this::acceptLoop, "Androiddesktop-display-accept-" + displayId);
        this.acceptThread.setDaemon(true);
    }

    private static VirtualDisplay createAppDisplay(String name, int width, int height,
            int density, Surface surface, int flags, int fps) throws Exception {
        DisplayManager manager = displayManager();
        if (Build.VERSION.SDK_INT >= 34) {
            // The shared encoder budget can rise after another window closes.
            // Do not pin the display to the smaller creation-time allocation.
            android.view.Display host = manager.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            float refresh = host == null ? fps : Math.max(fps, host.getRefreshRate());
            VirtualDisplayConfig.Builder config = new VirtualDisplayConfig.Builder(name, width, height, density)
                    .setFlags(flags).setRequestedRefreshRate(refresh);
            if (surface != null) config.setSurface(surface);
            return manager.createVirtualDisplay(config.build());
        }
        return manager.createVirtualDisplay(name, width, height, density, surface, flags);
    }

    // Local Binder clients can give the display compositor the real window
    // Surface. There is no stream, encoder lease or decoder in this mode.
    static TrustedDisplaySession createSurfaceDisplay(int width, int height, int density, int fps) throws Exception {
        int uid = Process.myUid();
        if (uid != Process.SHELL_UID && uid != Process.SYSTEM_UID && uid != 0) {
            throw new SecurityException("invalid display owner");
        }
        boolean trusted = ShellContext.INSTANCE.checkPermission(
                ADD_TRUSTED_DISPLAY_PERMISSION, Process.myPid(), uid) == PackageManager.PERMISSION_GRANTED;
        int flags = buildDisplayFlags(trusted);
        VirtualDisplay display = createAppDisplay(
                "Androiddesktop-local-" + Process.myPid() + "-" + System.nanoTime(),
                width, height, density, null, flags, fps);
        if (display == null) throw new IllegalStateException("direct display creation rejected");
        return new TrustedDisplaySession(width, height, density, fps, false, trusted, false,
                null, null, display, null, display.getDisplay().getDisplayId(), flags, null);
    }

    synchronized boolean bindSurface(Surface target) {
        if (!direct || closed || !target.isValid()) return false;
        cancelStandby();
        releaseHiddenInputLocked();
        localOutput.bind(target);
        visible = true;
        return true;
    }

    // Stable across a UI process restart. Only the authenticated desktop can
    // request this list. No file intents or captured pixels are serialized.
    synchronized String retainedSurface() {
        if (closed || !direct || taskPackage == null) return null;
        return taskPackage + " " + taskUser + " " + surfaceDescription();
    }

    synchronized String surfaceDescription() {
        return "OK trustedDisplay displayId=" + displayId + " streamName=" + streamName
                + " width=" + width + " height=" + height + " density=" + density + " fps=" + fps
                + " codec=surface trusted=" + trusted + " instance=" + instanceNanos;
    }

    synchronized void setTaskOwner(String pkg, int userId) {
        taskPackage = pkg;
        taskUser = userId;
        taskRemoved = false;
    }

    void invalidateTouchOwner() {
        taskRemoved = true;
    }

    // A launcher trampoline can disappear while the actual task stays on the
    // same display. Check only after a removal event, never on ordinary taps.
    boolean hasTouchOwner() {
        if (!taskRemoved) return true;
        final String pkg;
        final int user;
        synchronized (this) {
            pkg = taskPackage;
            user = taskUser;
        }
        if (pkg == null) return false;
        if (!ActivityTaskRouter.taskStatus(displayId, pkg, user).startsWith("OK ")) return false;
        taskRemoved = false;
        return true;
    }

    synchronized boolean canRestoreTask(String pkg, int userId) {
        return direct && visible && !closed && pkg.equals(taskPackage) && userId == taskUser;
    }

    synchronized boolean setIdleComposition(boolean idle) throws ReflectiveOperationException {
        if (!direct || !visible || closed) return false;
        localOutput.setParked(idle);
        return true;
    }

    private void wakeComposition() throws ReflectiveOperationException {
        if (direct && visible && localOutput.isParked()) localOutput.setParked(false);
    }

    static TrustedDisplaySession create(int width, int height, int density, int fps, boolean replayRemoteGop) throws Exception {
        return reserveForCreate(() -> createDisplay(width, height, density, fps, replayRemoteGop));
    }

    private static TrustedDisplaySession reserveForCreate(Callable<TrustedDisplaySession> create) throws Exception {
        DisplayEncoderSlots.Lease slot = ENCODERS.acquire();
        try {
            TrustedDisplaySession session = allocateWithIdleReclaim(create);
            session.encoderSlot = slot;
            return session;
        } catch (Exception | Error failure) {
            slot.close();
            throw failure;
        }
    }

    private static <T> T allocateWithIdleReclaim(Callable<T> allocate) throws Exception {
        while (true) {
            try {
                return allocate.call();
            } catch (MediaCodec.CodecException error) {
                // Some OEM codecs exhaust their own capacity before the desktop fills the 3x3 grid.
                if (error.getErrorCode() != MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE
                        || !ENCODERS.reclaimOneIdle()) throw error;
            }
        }
    }

    private static TrustedDisplaySession createDisplay(int width, int height, int density, int fps, boolean replayRemoteGop) throws Exception {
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
            final int bitrate = (int) Math.max(1_500_000L, Math.min(40_000_000L, pixelsPerSecond / 5L));
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (Build.VERSION.SDK_INT >= 29) format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            if (replayRemoteGop) format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = encoder.createInputSurface();
            encoder.start();

            final boolean trusted = ShellContext.INSTANCE.checkPermission(
                    ADD_TRUSTED_DISPLAY_PERMISSION, Process.myPid(), ownerUid)
                    == PackageManager.PERMISSION_GRANTED;
            final int flags = buildDisplayFlags(trusted);
            display = createAppDisplay(
                    (trusted ? "Androiddesktop-trusted-" : "Androiddesktop-shell-")
                            + Process.myPid() + "-" + System.nanoTime(),
                    width,
                    height,
                    density,
                    inputSurface,
                    flags, fps
            );
                            if (display == null) {
                throw new IllegalStateException("DisplayManager.createVirtualDisplay returned null flags=0x" + Integer.toHexString(flags));
            }

            streamServer = new LocalServerSocket("adesktop_stream_" + Process.myPid() + "_" + display.getDisplay().getDisplayId());
            final TrustedDisplaySession session = new TrustedDisplaySession(
                    width, height, density, fps, false, trusted, replayRemoteGop, encoder, inputSurface,
                    display, null, display.getDisplay().getDisplayId(), flags, streamServer);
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
        return reserveForCreate(() -> createMirrorDisplay(width, height, fps));
    }

    private static TrustedDisplaySession createMirrorDisplay(int width, int height, int fps) throws Exception {
        final int ownerUid = Process.myUid();
        if (ownerUid != Process.SHELL_UID && ownerUid != Process.SYSTEM_UID && ownerUid != 0) {
            throw new SecurityException("mirror owner uid=" + ownerUid + " expectedShellSystemOrRoot");
        }
        SourceDisplayInfo source = readSourceDisplayInfo(MIRROR_SOURCE_DISPLAY_ID, false);
        final MediaCodec encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        Surface inputSurface = null;
        VirtualDisplay display = null;
        LegacyMirrorOutput legacyOutput = null;
        LocalServerSocket streamServer = null;
        TrustedDisplaySession session = null;
        try {
            final MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            final long pixelsPerSecond = (long) width * height * fps;
            final int bitrate = (int) Math.max(1_500_000L, Math.min(40_000_000L, pixelsPerSecond / 5L));
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            inputSurface = encoder.createInputSurface();
            encoder.start();

            int sessionId;
            try {
                display = createMirrorVirtualDisplay(width, height, inputSurface);
                sessionId = display.getDisplay().getDisplayId();
            } catch (UnsupportedOperationException error) {
                // Only a missing API selects the Android 12/13 backend. Permission and
                // invocation failures on the modern API are returned unchanged.
                if (!(error.getCause() instanceof NoSuchMethodException)) throw error;
                source = readSourceDisplayInfo(MIRROR_SOURCE_DISPLAY_ID, true);
                sessionId = allocateLegacyMirrorSessionId(displayManager());
                legacyOutput = LegacyMirrorOutput.create(
                        width, height, source.width, source.height, source.layerStack, inputSurface);
            }
            streamServer = new LocalServerSocket(
                    "adesktop_stream_" + Process.myPid() + "_" + sessionId);
            session = new TrustedDisplaySession(
                    width, height, 1, fps, true, false, false, encoder, inputSurface,
                    display, legacyOutput, sessionId, 0, streamServer);
            session.updateSourceInfo(source);
            session.startSourceDisplayListener();
            session.acceptThread.start();
            session.startEncoding();
            System.out.println("mirror-capture-created display=" + sessionId
                    + " backend=" + (legacyOutput == null ? "virtual-display" : "surface-control")
                    + " source=" + source.width + "x" + source.height
                    + " video=" + width + "x" + height);
            return session;
        } catch (Throwable error) {
            if (session != null) {
                session.close();
            } else {
                if (display != null) runQuietly(display::release);
                if (legacyOutput != null) runQuietly(legacyOutput::close);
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

    static boolean displayExists(int displayId) throws Exception {
        return displayManager().getDisplay(displayId) != null;
    }

    private static final class SourceDisplayInfo {
        final int width;
        final int height;
        final int rotation;
        final int layerStack;
        final boolean hasLayerStack;

        SourceDisplayInfo(int width, int height, int rotation, int layerStack, boolean hasLayerStack) {
            this.width = width;
            this.height = height;
            this.rotation = rotation;
            this.layerStack = layerStack;
            this.hasLayerStack = hasLayerStack;
        }
    }

    private static SourceDisplayInfo readSourceDisplayInfo(int displayId, boolean includeLayerStack) throws Exception {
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
        final int layerStack = includeLayerStack ? infoClass.getDeclaredField("layerStack").getInt(info) : 0;
        if (width <= 0 || height <= 0) {
            throw new IllegalStateException("mirror source size=" + width + "x" + height);
        }
        return new SourceDisplayInfo(width, height, rotation, layerStack, includeLayerStack);
    }

    private boolean updateSourceInfo(SourceDisplayInfo info) {
        final boolean changed = sourceWidth != info.width
                || sourceHeight != info.height
                || sourceRotation != info.rotation
                || (info.hasLayerStack && sourceLayerStack != info.layerStack);
        if (!changed) return false;
        sourceWidth = info.width;
        sourceHeight = info.height;
        sourceRotation = info.rotation;
        if (info.hasLayerStack) sourceLayerStack = info.layerStack;
        return true;
    }

    private static VirtualDisplay createMirrorVirtualDisplay(
            int width,
            int height,
            Surface surface
    ) throws Exception {
        return createMirrorVirtualDisplay(width, height, MIRROR_SOURCE_DISPLAY_ID, surface);
    }

    private static VirtualDisplay createMirrorVirtualDisplay(
            int width, int height, int sourceId, Surface surface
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
                sourceId,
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
                    final SourceDisplayInfo info = readSourceDisplayInfo(
                            MIRROR_SOURCE_DISPLAY_ID, legacyMirrorOutput != null);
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

    private synchronized void restartMirrorCapture() throws Exception {
        if (!mirror || closed) return;
        mirrorCaptureStale = true;
        if (!visible) return;
        rebuildMirrorCapture();
        requestSyncFrame();
    }

    private void rebuildMirrorCapture() throws Exception {
        final LegacyMirrorOutput legacy = legacyMirrorOutput;
        if (legacy != null) {
            final Surface surface = encoderSurface;
            legacy.setSurface(null);
            final LegacyMirrorOutput next;
            try {
                next = LegacyMirrorOutput.create(
                        width, height, sourceWidth, sourceHeight, sourceLayerStack, surface);
            } catch (Exception error) {
                try { legacy.setSurface(surface); } catch (Exception restore) { error.addSuppressed(restore); }
                throw error;
            }
            legacyMirrorOutput = next;
            releaseLegacyOutput(legacy);
        } else {
            replaceVirtualMirrorCapture();
        }
        mirrorCaptureStale = false;
        System.out.println("mirror-capture-restarted display=" + displayId
                + " source=" + sourceWidth + "x" + sourceHeight
                + " rotation=" + sourceRotation
                + " video=" + width + "x" + height);
    }

    private void replaceVirtualMirrorCapture() throws Exception {
        // Like scrcpy's SurfaceEncoder reset, use a fresh input surface for the new projection.
        swapEncoder(width, height, frameLimit, density, true);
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
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_DEVICE_DISPLAY_GROUP")
                    | optionalDisplayFlag("VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED");
        }
        return flags;
    }

    /**
     * AOSP requires a trusted virtual display with its own focus, its own display group, and
     * STEAL_TOP_FOCUS_DISABLED before an activity launch is guaranteed not to take main focus.
     */
    private static boolean supportsBackgroundLaunch(boolean trusted, int displayFlags) {
        if (!trusted || Build.VERSION.SDK_INT < 34 || displayFlags == 0) return false;
        try {
            final int required = requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_PUBLIC")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_DEVICE_DISPLAY_GROUP")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_OWN_FOCUS")
                    | requiredDisplayFlag("VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED");
            return (displayFlags & required) == required;
        } catch (Throwable error) {
            return false;
        }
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

    private final android.graphics.Point inputViewport = new android.graphics.Point();

    // The app can rotate its logical display without changing the output buffer.
    // Sample once on contact and use the same transform for the whole gesture.
    synchronized InputPoint mapInput(int videoX, int videoY, boolean clampToSourceEdge) {
        if (direct && !clampToSourceEdge) virtualDisplay.getDisplay().getRealSize(inputViewport);
        final int sourceW = direct ? inputViewport.x : sourceWidth;
        final int sourceH = direct ? inputViewport.y : sourceHeight;
        if (!mirror && (!direct || (sourceW == width && sourceH == height))) return new InputPoint(videoX, videoY);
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
        wakeComposition();
        final boolean geometryChanged = width != this.width || height != this.height;
        final boolean recreateEncoder = !direct && !mirror && geometryChanged && visible;
        if (recreateEncoder && encoder != null) {
            visible = false;
            virtualDisplay.setSurface(null);
            releaseEncoder(false);
        }
        try {
            virtualDisplay.resize(width, height, density);
            this.width = width;
            this.height = height;
            this.density = density;
            if (!mirror) ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
            if (recreateEncoder) setVisible(true);
            else requestSyncFrame();
        } finally {
            if (encoder == null) returnEncoderSlot();
        }
    }

    synchronized void resizeLive(int width, int height, int density) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        final long startedNanos = System.nanoTime();
        final boolean geometryChanged = width != this.width || height != this.height;
        final boolean densityChanged = density != this.density;
        boolean encoderSwapped = false;
        try {
            // The config change is only meaningful when density actually changes: unrelated
            // geometry drags must not re-apply display configuration on every step.
            if (densityChanged) ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
            if (geometryChanged && visible && !direct) {
                // Live resize: swapEncoder moves the display and the new input surface itself,
                // and the retired codec must not be drained (no join) on the interaction path.
                swapEncoder(width, height, frameLimit, density, false, false);
                this.width = width;
                this.height = height;
                this.density = density;
                encoderSwapped = true;
            } else if (geometryChanged || densityChanged) {
                virtualDisplay.resize(width, height, density);
                this.width = width;
                this.height = height;
                this.density = density;
            }
        } finally {
            final long elapsedNanos = System.nanoTime() - startedNanos;
            System.out.println("resize-live timing ms=" + (elapsedNanos / 1_000_000.0)
                    + " size=" + width + "x" + height
                    + " geometryChanged=" + geometryChanged
                    + " densityChanged=" + densityChanged
                    + " swapped=" + encoderSwapped);
        }
        // swapEncoder already requested one sync frame for the new encoder slot.
        if (!encoderSwapped) requestSyncFrame();
    }

    synchronized void setFrameLimit(int limit, int cpuPercent) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        workerCpuPercent = cpuPercent;
        encoderBudget.setPercent(cpuPercent);
        if (limit == frameLimit) return;
        if (visible && !direct) swapEncoder(width, height, limit, density, false, false);
        frameLimit = limit;
    }

    private static final class EncoderTarget {
        final MediaCodec codec;
        final Surface surface;

        EncoderTarget(MediaCodec codec, Surface surface) {
            this.codec = codec;
            this.surface = surface;
        }

        void release() {
            runQuietly(codec::stop);
            runQuietly(codec::release);
            runQuietly(surface::release);
        }
    }

    private EncoderTarget createEncoderTarget(int nextWidth, int nextHeight, int limit) throws Exception {
        return allocateWithIdleReclaim(() -> allocateEncoderTarget(nextWidth, nextHeight, limit));
    }

    private EncoderTarget allocateEncoderTarget(int nextWidth, int nextHeight, int limit) throws Exception {
        MediaCodec next = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        Surface nextSurface = null;
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, nextWidth, nextHeight);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.max(1_500_000L, Math.min(40_000_000L, (long) nextWidth * nextHeight * limit / 5)));
            format.setInteger(MediaFormat.KEY_FRAME_RATE, limit);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (Build.VERSION.SDK_INT >= 29) format.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, limit);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            if (mirror || replayRemoteGop) format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
            next.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            nextSurface = next.createInputSurface();
            next.start();
            return new EncoderTarget(next, nextSurface);
        } catch (Exception error) {
            if (nextSurface != null) nextSurface.release();
            runQuietly(next::release);
            throw error;
        }
    }

    private void assignEncoder(EncoderTarget target, int nextWidth, int nextHeight, int limit) {
        encoderSurface = target.surface;
        codedWidth = nextWidth;
        codedHeight = nextHeight;
        codedFrameLimit = limit;
        encoderReleaseConfirmed = false;
        encoder = target.codec;
    }

    private void swapEncoder(int nextWidth, int nextHeight, int limit, int nextDensity, boolean newProjection) throws Exception {
        swapEncoder(nextWidth, nextHeight, limit, nextDensity, newProjection, !newProjection);
    }

    /**
     * @param drainRetired when false the old codec is retired without waiting for the encode
     *                     thread to drain; used by in-place resizes where latency matters and
     *                     the new encoder already owns the display surface.
     */
    private void swapEncoder(int nextWidth, int nextHeight, int limit, int nextDensity, boolean newProjection,
            boolean drainRetired) throws Exception {
        final boolean hadEncoder = encoder != null;
        final int oldWidth = codedWidth, oldHeight = codedHeight, oldRate = codedFrameLimit;
        final DisplayEncoderSlots.Lease spare = hadEncoder ? ENCODERS.tryAcquire() : null;
        EncoderTarget next = null;
        VirtualDisplay preparedDisplay = null;
        try {
            if (!hadEncoder || spare != null) {
                try { next = createEncoderTarget(nextWidth, nextHeight, limit); }
                catch (MediaCodec.CodecException failure) {
                    if (!hadEncoder || failure.getErrorCode() != MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE) throw failure;
                }
            }
            if (next == null) {
                retireForSwap(drainRetired);
                next = createEncoderTarget(nextWidth, nextHeight, limit);
            }
            if (newProjection) preparedDisplay = createMirrorVirtualDisplay(nextWidth, nextHeight, next.surface);
            retireForSwap(drainRetired);
            if (preparedDisplay != null) {
                VirtualDisplay oldDisplay = virtualDisplay;
                virtualDisplay = preparedDisplay;
                preparedDisplay = null;
                if (oldDisplay != null) runQuietly(oldDisplay::release);
            } else {
                if (width != nextWidth || height != nextHeight || density != nextDensity) {
                    if (legacyMirrorOutput != null) {
                        legacyMirrorOutput.configure(nextWidth, nextHeight, sourceWidth, sourceHeight, sourceLayerStack, null);
                    } else virtualDisplay.resize(nextWidth, nextHeight, nextDensity);
                }
                setOutputSurface(next.surface);
            }
            assignEncoder(next, nextWidth, nextHeight, limit);
            if (mirror) mirrorEncoderChanged = true;
            startEncoding();
            if (!newProjection) requestSyncFrame();
        } catch (Exception | Error failure) {
            if (preparedDisplay != null) runQuietly(preparedDisplay::release);
            if (next != null) {
                if (encoder == next.codec) {
                    try { retireForSwap(false); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                } else next.release();
            }
            if (hadEncoder && encoder == null) {
                try {
                    EncoderTarget restored = createEncoderTarget(oldWidth, oldHeight, oldRate);
                    assignEncoder(restored, oldWidth, oldHeight, oldRate);
                    if (!mirror) virtualDisplay.resize(width, height, density);
                    setOutputSurface(restored.surface);
                    if (mirror) mirrorEncoderChanged = true;
                    startEncoding();
                    requestSyncFrame();
                } catch (Exception restore) {
                    failure.addSuppressed(restore);
                    visible = false;
                    runQuietly(() -> setOutputSurface(null));
                    releaseIdleEncoder();
                    returnEncoderSlot();
                }
            }
            throw failure;
        } finally {
            if (spare != null) spare.close();
        }
    }

    private void retireForSwap(boolean drain) throws Exception {
        final MediaCodec old = encoder;
        if (old == null) return;
        setOutputSurface(null);
        try {
            if (drain && visible) {
                encoderBudget.setPercent(100);
                old.signalEndOfInputStream();
                encodeThread.join();
            }
        } finally {
            synchronized (clientLock) {
                encodeGeneration++;
                codecConfig.clear();
                remoteGop.clear();
                remoteGopBytes = 0;
            }
            if (encodeThread != null) encodeThread.interrupt();
            runQuietly(old::stop);
            runQuietly(old::release);
            runQuietly(encoderSurface::release);
            encoder = null;
            encoderSurface = null;
        }
    }

    float fontScale = 1f;
    synchronized void setProfile(int density, float fontScale) throws Exception {
        if (mirror) throw new UnsupportedOperationException("display profile unsupported for mirror id=" + displayId);
        wakeComposition();
        ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
        if (density != this.density) virtualDisplay.resize(width, height, density);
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
                    if (!validStreamToken(supplied)) { client.close(); continue; }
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
                    for (EncodedPacket packet : remoteGop) {
                        writePacketLocked(output, packet.flags, packet.ptsUs, packet.data);
                    }
                    if (!replayRemoteGop) {
                        remoteGop.clear();
                        remoteGopBytes = 0;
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
        final FrameCpuBudget budget = new FrameCpuBudget();
        budget.setPercent(workerCpuPercent);
        encoderBudget = budget;
        final int generation;
        synchronized (clientLock) {
            generation = ++encodeGeneration;
        }
        encodeThread = new Thread(() -> {
            synchronized (clientLock) {
                if (generation != encodeGeneration) return;
                encoderTid = Process.myTid();
            }
            encodeLoop(codec, generation, budget);
        }, "Androiddesktop-display-encode-" + displayId);
        encodeThread.setDaemon(true);
        encodeThread.start();
    }

    /**
     * A detached task display can lose its interactive windows. Keep a private sink attached only
     * while hidden input is active, then let it drain. The sink is never exposed to the UI or a
     * physical display; it exists solely to keep the display's window hierarchy input-capable.
     */
    private void prepareHiddenInputLocked() throws Exception {
        if (mirror || visible) return;
        if (direct && localOutput.isParked()) cancelStandby();
        cancelHiddenInputReleaseLocked();
        try {
            if (hiddenInputReader == null) {
                hiddenInputReader = ImageReader.newInstance(1, 1, PixelFormat.RGBA_8888, 3);
            }
            if (!hiddenInputSurfaceAttached) {
                attachHiddenInputSurfaceLocked();
            }
        } catch (Exception | Error failure) {
            releaseHiddenInputLocked();
            throw failure;
        }
    }

    private static final class HiddenFrames {
        static final Handler handler;
        static {
            HandlerThread thread = new HandlerThread("Androiddesktop-hidden-frames");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
    }

    private void attachHiddenInputSurfaceLocked() throws Exception {
        try {
            virtualDisplay.setSurface(hiddenInputReader.getSurface());
            hiddenInputSurfaceAttached = true;
            final Image frame = awaitLatestImage(hiddenInputReader, HIDDEN_INPUT_FRAME_WAIT_MS);
            if (frame != null) frame.close();
            // 持续释放隐藏显示产生的缓冲，避免输入等待期间图像队列填满。
            hiddenInputReader.setOnImageAvailableListener(reader -> {
                synchronized (TrustedDisplaySession.this) {
                    if (!hiddenInputSurfaceAttached || reader != hiddenInputReader) return;
                    Image next = reader.acquireLatestImage();
                    if (next != null) next.close();
                }
            }, HiddenFrames.handler);
            Thread.sleep(HIDDEN_INPUT_SETTLE_MS);
        } catch (Exception | Error failure) {
            detachHiddenInputSurfaceLocked();
            throw failure;
        }
    }

    private static Image awaitLatestImage(ImageReader reader, long timeoutMs) throws InterruptedException {
        final long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
        do {
            final Image image = reader.acquireLatestImage();
            if (image != null) return image;
            Thread.sleep(20L);
        } while (android.os.SystemClock.uptimeMillis() < deadline);
        return null;
    }

    private void detachHiddenInputSurfaceLocked() {
        if (!hiddenInputSurfaceAttached) return;
        hiddenInputSurfaceAttached = false;
        hiddenInputReader.setOnImageAvailableListener(null, null);
        virtualDisplay.setSurface(null);
    }

    private void cancelHiddenInputReleaseLocked() {
        hiddenInputReleaseGeneration++;
        if (hiddenInputRelease != null) {
            hiddenInputRelease.cancel(false);
            hiddenInputRelease = null;
        }
    }

    private void armHiddenInputReleaseLocked() {
        if (mirror || visible || hiddenInputReader == null || closed) return;
        cancelHiddenInputReleaseLocked();
        final long generation = hiddenInputReleaseGeneration;
        hiddenInputRelease = IDLE_ENCODER_REAPER.schedule(() -> {
            synchronized (TrustedDisplaySession.this) {
                if (generation != hiddenInputReleaseGeneration || visible || closed) return;
                hiddenInputRelease = null;
                releaseHiddenInputLocked();
            }
        }, HIDDEN_INPUT_IDLE_MS, TimeUnit.MILLISECONDS);
    }

    private void releaseHiddenInputLocked() {
        cancelHiddenInputReleaseLocked();
        detachHiddenInputSurfaceLocked();
        final ImageReader reader = hiddenInputReader;
        hiddenInputReader = null;
        if (reader != null) reader.close();
    }

    // Stop compositing immediately, but avoid turning a static application's display off.
    // SurfaceView can now destroy its producer without taking down the task's input window.
    private boolean standby(long releaseDelayMs) {
        try {
            localOutput.setParked(true);
            localOutput.release();
            long generation = ++idleReleaseGeneration;
            long firstCheck = Math.min(releaseDelayMs, 2_000L);
            idleRelease = IDLE_ENCODER_REAPER.schedule(
                    () -> checkStandby(generation, null), firstCheck, TimeUnit.MILLISECONDS);
            return true;
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            System.err.println("display-standby unsupported display=" + displayId + " " + unavailable);
            return false;
        }
    }

    private synchronized void checkStandby(long generation, TaskCpuSample previous) {
        if (generation != idleReleaseGeneration || closed || visible || !localOutput.isParked()) return;
        TaskCpuSample usage;
        try {
            usage = TaskCpuSample.read(taskPackage, taskUser);
        } catch (Exception error) {
            System.err.println("display-standby sample display=" + displayId + " " + error);
            usage = null;
        }
        if (usage == null || (previous != null && usage.warrantsSleepSince(previous))) {
            idleRelease = null;
            localOutput.bind(null);
            return;
        }
        TaskCpuSample sample = usage;
        idleRelease = IDLE_ENCODER_REAPER.schedule(
                () -> checkStandby(generation, sample), previous == null ? 1_250L : 120_000L, TimeUnit.MILLISECONDS);
    }

    private void cancelStandby() {
        ++idleReleaseGeneration;
        if (idleRelease != null) {
            idleRelease.cancel(false);
            idleRelease = null;
        }
    }

    synchronized void setVisible(boolean requested) throws Exception {
        setVisible(requested, 8_000L);
    }

    synchronized void setVisible(boolean requested, long releaseDelayMs) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        if (direct) {
            // Showing requires the current Surface from the Binder owner.
            if (!requested && (visible || localOutput.isParked())) {
                cancelStandby();
                if (releaseDelayMs == 0 || taskPackage == null || !standby(releaseDelayMs)) {
                    localOutput.bind(null);
                }
                visible = false;
            }
            return;
        }
        long releaseGeneration = ++idleReleaseGeneration;
        if (idleRelease != null) { idleRelease.cancel(false); idleRelease = null; }
        if (!requested) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (visible) {
                hiddenSinceMs = now;
                setOutputSurface(null);
            }
            visible = false;
            synchronized (clientLock) { closeClientLocked(); }
            if (encoderSlot != null) encoderSlot.markIdle(this::releaseIdleEncoder);
            long remainingMs = Math.max(0L, releaseDelayMs - (now - hiddenSinceMs));
            idleRelease = IDLE_ENCODER_REAPER.schedule(() -> {
                synchronized (TrustedDisplaySession.this) {
                    if (releaseGeneration == idleReleaseGeneration) releaseIdleEncoder();
                }
            }, remainingMs, TimeUnit.MILLISECONDS);
            return;
        }
        releaseHiddenInputLocked();
        if (!mirror) ActivityTaskRouter.applyDisplayConfiguration(displayId, density, fontScale);
        if (encoderSlot == null) encoderSlot = ENCODERS.acquire();
        else encoderSlot.markActive();
        boolean wasVisible = visible;
        try {
            if (!visible && encoder != null &&
                    (codedWidth != width || codedHeight != height || codedFrameLimit != frameLimit)) releaseEncoder(false);
            if (mirror && mirrorCaptureStale && legacyMirrorOutput == null) {
                rebuildMirrorCapture();
                visible = true;
            } else {
                if (encoder == null) {
                    assignEncoder(createEncoderTarget(width, height, frameLimit), width, height, frameLimit);
                    startEncoding();
                }
                visible = true;
                if (mirror && mirrorCaptureStale) rebuildMirrorCapture();
                else setOutputSurface(encoderSurface);
            }
            synchronized (renderLock) { renderLock.notifyAll(); }
            requestSyncFrame();
        } catch (Exception | Error failure) {
            if (!wasVisible) {
                visible = false;
                runQuietly(() -> setOutputSurface(null));
                releaseIdleEncoder();
                returnEncoderSlot();
            }
            throw failure;
        }
    }

    private void setOutputSurface(Surface surface) throws Exception {
        final LegacyMirrorOutput legacy = legacyMirrorOutput;
        if (legacy != null) legacy.setSurface(surface);
        else virtualDisplay.setSurface(surface);
    }

    private void releaseLegacyOutput(LegacyMirrorOutput legacy) {
        try {
            legacy.close();
        } catch (Exception error) {
            System.err.println("mirror-output-release display=" + displayId + " " + errorChain(error));
        }
    }

    private synchronized void releaseIdleEncoder() {
        releaseEncoder(true);
    }

    private void releaseEncoder(boolean returnSlot) {
        if (visible || closed || encoder == null) return;
        synchronized (clientLock) {
            encodeGeneration++;
            codecConfig.clear();
            remoteGop.clear();
            remoteGopBytes = 0;
        }
        synchronized (renderLock) { renderLock.notifyAll(); }
        encodeThread.interrupt();
        MediaCodec previous = encoder;
        Surface previousSurface = encoderSurface;
        encoderReleasePending = true;
        try {
            runQuietly(previous::stop);
            previous.release();
            encoderReleaseConfirmed = true;
        } catch (Throwable error) {
            encoderReleaseConfirmed = false;
            System.err.println("display-encoder-release display=" + displayId + " " + errorChain(error));
        } finally {
            encoder = null;
            encoderSurface = null;
            encoderReleasePending = false;
            runQuietly(previousSurface::release);
            if (returnSlot) returnEncoderSlot();
        }
        System.out.println("display-idle-reclaimed displayId=" + displayId + " taskRetained=true");
    }

    private void returnEncoderSlot() {
        if (encoderSlot != null) {
            encoderSlot.close();
            encoderSlot = null;
        }
    }

    String stats() {
        return "OK displayStats displayId=" + displayId
                + " logicalWidth=" + width + " logicalHeight=" + height
                + " codedWidth=" + codedWidth + " codedHeight=" + codedHeight
                + " direct=" + direct + " visible=" + visible + " encoderLive=" + (encoder != null)
                + " parked=" + (direct && localOutput.isParked())
                + " encoderReleasePending=" + encoderReleasePending
                + " encoderReleaseConfirmed=" + encoderReleaseConfirmed
                + " frameLimitFps=" + frameLimit + " codedFrameLimitFps=" + codedFrameLimit
                + " workerCpuPercent=" + encoderBudget.percent()
                + " workerChargedCpuUs=" + encoderBudget.chargedCpuMicros()
                + " workerTid=" + encoderTid
                + " encodeGeneration=" + encodeGeneration
                + " encodedFrames=" + encodedFrames
                + " sampleElapsedMs=" + android.os.SystemClock.elapsedRealtime()
                + " streamName=" + streamName
                + " mirror=" + mirror + " inputSourceDisplayId=" + inputSourceDisplayId
                + (mirror ? " sourceWidth=" + sourceWidth + " sourceHeight=" + sourceHeight
                + " sourceRotation=" + sourceRotation : "")
                + (legacyMirrorOutput != null ? " mirrorBackend=surface-control" : "");
    }

    boolean canLaunchBackground() {
        return backgroundLaunchEligible && !closed;
    }

    synchronized String accessibility() throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        if (visible) return DisplayAccessibility.observe(displayId);
        if (hiddenInputReader != null) {
            prepareHiddenInputLocked();
            try {
                return DisplayAccessibility.observe(displayId);
            } finally {
                armHiddenInputReleaseLocked();
            }
        }
        // Query through the same transient sink used by hidden input. This keeps the task's
        // interactive windows published without starting the video encoder.
        ImageReader sink = ImageReader.newInstance(1, 1, PixelFormat.RGBA_8888, 2);
        try {
            virtualDisplay.setSurface(sink.getSurface());
            final Image frame = awaitLatestImage(sink, HIDDEN_INPUT_FRAME_WAIT_MS);
            if (frame != null) frame.close();
            Thread.sleep(HIDDEN_INPUT_SETTLE_MS);
            return DisplayAccessibility.observe(displayId);
        } finally {
            virtualDisplay.setSurface(null);
            sink.close();
        }
    }

    /** Keep a hidden task display active until its complete atomic tap is dispatched. */
    synchronized String tap(int x, int y) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (mirror || visible) {
            final long now = android.os.SystemClock.uptimeMillis();
            final String down = InputInjector.touch(inputSourceDisplayId, MotionEvent.ACTION_DOWN, x, y, now, now);
            if (!down.startsWith("OK")) return down;
            return InputInjector.touch(inputSourceDisplayId, MotionEvent.ACTION_UP, x, y, now, android.os.SystemClock.uptimeMillis());
        }
        prepareHiddenInputLocked();
        try {
            final long now = android.os.SystemClock.uptimeMillis();
            final String down = InputInjector.touch(inputSourceDisplayId, MotionEvent.ACTION_DOWN, x, y, now, now, true);
            if (!down.startsWith("OK")) return down;
            android.os.SystemClock.sleep(50L);
            return InputInjector.touch(inputSourceDisplayId, MotionEvent.ACTION_UP, x, y, now,
                    android.os.SystemClock.uptimeMillis(), true);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String touch(int action, int x, int y, long downTime, long eventTime, boolean keepFocus) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (mirror || visible) {
            return InputInjector.touch(inputSourceDisplayId, action, x, y, downTime, eventTime, false,
                    !mirror && keepFocus);
        }
        prepareHiddenInputLocked();
        try {
            return InputInjector.touch(inputSourceDisplayId, action, x, y, downTime, eventTime, false, keepFocus);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String key(
            int action, int keyCode, long downTime, long eventTime, int metaState, int repeatCount
    ) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (!mirror && !visible) prepareHiddenInputLocked();
        try {
            return InputInjector.key(
                    inputSourceDisplayId, action, keyCode, downTime, eventTime, metaState, repeatCount);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String pointer(
            int action, int x, int y, int buttons, int actionButton, int metaState
    ) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (!mirror && !visible) prepareHiddenInputLocked();
        try {
            return InputInjector.pointer(
                    displayId, inputSourceDisplayId, action, x, y, buttons, actionButton, metaState);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String scroll(
            int x, int y, float hScroll, float vScroll, int buttons, int metaState
    ) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (!mirror && !visible) prepareHiddenInputLocked();
        try {
            return InputInjector.scroll(
                    displayId, inputSourceDisplayId, x, y, hScroll, vScroll, buttons, metaState);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String keyboard(
            int action, int keyCode, int metaState, int repeatCount
    ) throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        if (!mirror && !visible) prepareHiddenInputLocked();
        try {
            return InputInjector.keyboard(
                    displayId, inputSourceDisplayId, action, keyCode, metaState, repeatCount);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    synchronized String releaseInput() throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        if (!mirror && !visible) prepareHiddenInputLocked();
        try {
            return InputInjector.release(displayId, inputSourceDisplayId);
        } finally {
            armHiddenInputReleaseLocked();
        }
    }

    /** Capture this display, temporarily attaching an image surface only while it is hidden. */
    synchronized String capturePng() throws Exception {
        if (closed) throw new IllegalStateException("display session closed");
        wakeComposition();
        final boolean hidden = !visible;
        final boolean restoreHiddenInput = hidden && hiddenInputReader != null;
        final float scale = Math.min(1f, 1280f / Math.max(width, height));
        final int captureWidth = hidden ? width : Math.max(1, Math.round(width * scale));
        final int captureHeight = hidden ? height : Math.max(1, Math.round(height * scale));
        final ImageReader reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2);
        VirtualDisplay captureDisplay = null;
        try {
            if (hidden) {
                cancelHiddenInputReleaseLocked();
                detachHiddenInputSurfaceLocked();
                virtualDisplay.setSurface(reader.getSurface());
                Thread.sleep(HIDDEN_INPUT_SETTLE_MS);
            } else {
                captureDisplay = createMirrorVirtualDisplay(
                        captureWidth, captureHeight, displayId, reader.getSurface());
            }
            final long deadline = android.os.SystemClock.uptimeMillis() + 3_000L;
            final Image image = awaitLatestImage(reader,
                    Math.max(0L, deadline - android.os.SystemClock.uptimeMillis()));
            if (image == null) throw new IOException("display produced no capture frame");
            try {
                Image.Plane plane = image.getPlanes()[0];
                int stride = plane.getRowStride();
                int pixelStride = plane.getPixelStride();
                if (pixelStride != 4 || stride < captureWidth * pixelStride)
                    throw new IOException("unsupported image stride");
                Bitmap padded = Bitmap.createBitmap(stride / pixelStride, captureHeight, Bitmap.Config.ARGB_8888);
                Bitmap cropped = null;
                Bitmap output = null;
                try {
                    padded.copyPixelsFromBuffer(plane.getBuffer());
                    cropped = Bitmap.createBitmap(padded, 0, 0, captureWidth, captureHeight);
                    output = hidden && scale < 1f
                            ? Bitmap.createScaledBitmap(cropped, Math.max(1, Math.round(width * scale)),
                                    Math.max(1, Math.round(height * scale)), true)
                            : cropped;
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    if (!output.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw new IOException("PNG encoding failed");
                    return android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP);
                } finally {
                    if (output != null && output != cropped && output != padded) output.recycle();
                    if (cropped != null && cropped != padded) cropped.recycle();
                    padded.recycle();
                }
            } finally { image.close(); }
        } finally {
            if (captureDisplay != null) captureDisplay.release();
            if (hidden) {
                if (restoreHiddenInput && !closed) {
                    try {
                        prepareHiddenInputLocked();
                        armHiddenInputReleaseLocked();
                    } catch (Exception | Error error) {
                        System.err.println("hidden-input-restore display=" + displayId + " " + errorChain(error));
                        releaseHiddenInputLocked();
                    }
                } else {
                    virtualDisplay.setSurface(null);
                }
            }
            reader.close();
        }
    }

    private void encodeLoop(MediaCodec codec, int generation, FrameCpuBudget budget) {
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (!closed && generation == encodeGeneration) {
                budget.awaitNextWork();
                synchronized (renderLock) {
                    while (!closed && generation == encodeGeneration && !visible) renderLock.wait();
                }
                if (closed || generation != encodeGeneration) break;
                budget.beginWork();
                final int index = codec.dequeueOutputBuffer(info, 250_000L);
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
                            sendPacket(info.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM, info.presentationTimeUs, data, generation);
                            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                    generation == encodeGeneration) {
                                encodedFrames++;
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    cacheCodecConfigFromFormat(codec.getOutputFormat(), generation);
                }
                budget.finishWork();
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
            remoteGop.clear();
            remoteGopBytes = 0;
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
            remoteGop.clear();
            remoteGopBytes = 0;
        }
    }

    void requestSyncFrame() {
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
            if (mirror && (flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                if (mirrorEncoderChanged) {
                    mirrorPtsOffsetUs = Math.max(0, lastMirrorPtsUs + 1_000_000L / fps - ptsUs);
                    mirrorEncoderChanged = false;
                }
                ptsUs += mirrorPtsOffsetUs;
                lastMirrorPtsUs = Math.max(lastMirrorPtsUs, ptsUs);
            }
            // A newly attached decoder must not wait for another UI change to
            // receive the first keyframe of a static app.
            if ((replayRemoteGop || (!mirror && streamOutput == null)) &&
                    (flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                if ((flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) {
                    remoteGop.clear();
                    remoteGopBytes = 0;
                }
                if ((flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 || !remoteGop.isEmpty()) {
                    if (data.length <= MAX_STREAM_PACKET_BYTES - remoteGopBytes) {
                        remoteGop.add(new EncodedPacket(flags, ptsUs, data));
                        remoteGopBytes += data.length;
                    } else {
                        remoteGop.clear();
                        remoteGopBytes = 0;
                    }
                }
            }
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
        try {
            if (!mirror) ActivityTaskRouter.TASK_OWNERSHIP.forgetDisplay(displayId);
            InputInjector.release(displayId, inputSourceDisplayId);
        } finally {
            closeCapture();
        }
    }

    private void closeCapture() {
        if (idleRelease != null) idleRelease.cancel(false);
        releaseHiddenInputLocked();
        synchronized (clientLock) {
            encodeGeneration++;
            remoteGop.clear();
            remoteGopBytes = 0;
        }
        synchronized (renderLock) { renderLock.notifyAll(); }
        if (streamServer != null) closeQuietly(streamServer);
        synchronized (clientLock) {
            closeClientLocked();
        }
        if (acceptThread != null) acceptThread.interrupt();
        if (encodeThread != null) encodeThread.interrupt();
        final VirtualDisplay display = virtualDisplay;
        final LegacyMirrorOutput legacy = legacyMirrorOutput;
        if (direct) localOutput.release();
        if (display != null) runQuietly(display::release);
        if (legacy != null) releaseLegacyOutput(legacy);
        if (encoder != null) { runQuietly(encoder::stop); runQuietly(encoder::release); }
        if (encoderSurface != null) runQuietly(encoderSurface::release);
        returnEncoderSlot();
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
}
