package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputEvent;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceControl;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Helper-owned displays feed app-owned Surfaces directly. No screenshots or video encoding. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveWindowEngine {
    private final Context context;
    private final int ownerUid;
    private final int ownerUser;
    private final StageReclaimPolicy.HibernationState<Window> windowState = new StageReclaimPolicy.HibernationState<>();
    private final Map<Integer, Window> windows = windowState.liveMap();
    private Object inputManager;
    private Method inject, setDisplay;
    private volatile Method cachedMirrorDisplayMethod;
    private volatile Method cachedSetCornerRadiusMethod;
    private volatile Constructor<SurfaceControl> cachedSurfaceControlCtor;
    private volatile boolean mirrorMethodsResolved;
    private int host = -1;
    private volatile int focusedDisplay = -1;
    private int focusGeneration;
    private long focusRequestGeneration;
    private volatile boolean stagePresented = true;
    private volatile boolean imeOnPhone, externalStage;
    private final RecentTaskAccess recentTasks;
    private final CloneApplications cloneApps;
    private final LivePower power;
    private final LiveInputSync inputSync = new LiveInputSync();
    private final LiveTouchTracker touchTracker = new LiveTouchTracker();
    private LiveScrollMirror scrollMirror;
    private final LiveTaskOrientationWatcher orientationWatcher = new LiveTaskOrientationWatcher();
    private final LiveSecureWindowWatcher secureWindowWatcher = new LiveSecureWindowWatcher();
    private volatile Object cachedWindowManager;
    private final java.util.concurrent.ScheduledExecutorService recoveryScheduler =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "WorkbenchEmptyRecovery");
                t.setDaemon(true);
                return t;
            });
    private final Object appLockWatchLock = new Object();
    private final Object handoffLock = new Object();
    private final java.util.concurrent.ConcurrentHashMap<Integer, PendingExternalActivation> pendingExternalActivations =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean backgroundHandoffInFlight;
    private volatile long lastBackgroundHandoffEndUptimeMs;
    private volatile long handoffEpoch;
    private long hibernateEpoch;
    private java.util.concurrent.ScheduledFuture<?> appLockWatchFuture;
    private final AppLockPolicy.UnlockResult appLockResult = new AppLockPolicy.UnlockResult();
    private static final class PendingExternalActivation {
        // A recovery queued ahead of this callback may take longer than self-mutation suppression.
        final long receivedAtMs = SystemClock.uptimeMillis();
        volatile ExternalTaskActivationPolicy.EventKind kind;
        PendingExternalActivation(ExternalTaskActivationPolicy.EventKind kind) { this.kind = kind; }
        void merge(ExternalTaskActivationPolicy.EventKind next) {
            if (next == ExternalTaskActivationPolicy.EventKind.ACTIVITY_RESTART
                    || (next == ExternalTaskActivationPolicy.EventKind.MOVED_TO_FRONT
                            && kind == ExternalTaskActivationPolicy.EventKind.DISPLAY_CHANGED)) {
                kind = next;
            }
        }
    }
    private static final class Window implements LiveWindowActivity.Window {
        volatile VirtualDisplay display;
        LiveCanvasArea area;
        Surface surface;
        final String component;
        final int user;
        final java.util.Set<Object> inputTokens=java.util.concurrent.ConcurrentHashMap.newKeySet();
        final EmptyDisplayRecovery.State recovery = new EmptyDisplayRecovery.State();
        java.util.concurrent.ScheduledFuture<?>[] recoveryChecks;
        String windowId;
        cn.paperfly.workbench.model.AppTarget additionalTarget;
        int width,height,density;
        float outputHz;
        int hibernatedFromDisplayId = -1;
        volatile String taskPackage;
        int taskId = -1;
        Object taskToken;
        TaskHandoff.Task physicalHandoff;
        volatile boolean physicalHandoffInProgress;
        boolean restoringPhysicalRoot;
        volatile long lastSelfMutationUptimeMs;
        volatile long lastActivationNotifyUptimeMs;
        volatile Object appliedInsetToken;
        volatile int appliedInsetWidth;
        volatile int appliedInsetTop;
        final AppOrientationPolicy.TaskTracker orientationTracker = new AppOrientationPolicy.TaskTracker();
        volatile boolean surfaceAttached = true;
        volatile boolean restorePending;
        volatile boolean displaySecure;
        boolean reusedTask, frameRecoveryRequested, ignoreSizeRestrictions;
        volatile LiveImePolicy imePolicy = LiveImePolicy.SYSTEM;
        PhoneImeRecovery.TrackerState phoneImeTracker;
        volatile boolean active=true;
        private volatile LiveWindowActivity.PausedOverlay overlay;
        @Override public LiveWindowActivity.PausedOverlay pausedOverlay(){return overlay;}
        @Override public void rememberOverlay(LiveWindowActivity.PausedOverlay value){overlay=value;}
        Window(VirtualDisplay d, Surface s, String c,int w,int h,int dpi,int user) {
            display=d; surface=s; component=c; width=w; height=h; density=dpi; this.user=user;
            ComponentName parsed = c == null ? null : ComponentName.unflattenFromString(c);
            taskPackage = parsed == null ? null : parsed.getPackageName();
            displaySecure=LiveDisplay.isSecure(d);
            lastSelfMutationUptimeMs=SystemClock.uptimeMillis();
        }
        void recordSelfMutation(long nowMs) {
            if (nowMs > lastSelfMutationUptimeMs) lastSelfMutationUptimeMs = nowMs;
        }
        @Override public int displayId(){return display.getDisplay().getDisplayId();}
        @Override public int userId(){return user;}
        @Override public boolean matchesRememberedTask(LiveWindowActivity.Task task) {
            return surfaceAttached && !restorePending && taskId == task.id
                    && taskToken != null && taskToken.equals(task.token);
        }
        @Override public boolean isActive(){return active;}
        boolean hasUsableSurface() {
            return surfaceAttached && surface != null && surface.isValid();
        }
        boolean availableForTaskReturn() {
            return !restorePending && !restoringPhysicalRoot && !physicalHandoffInProgress
                    && physicalHandoff == null && hasUsableSurface();
        }
        @Override public void setActive(boolean value){active=value;if(value)overlay=null;}
        @Override public java.util.Set<Object> inputTokens(){return inputTokens;}
        synchronized boolean matchesAppliedTopInset(Object token, int w, int top) {
            return appliedInsetToken != null
                    && appliedInsetToken.equals(token)
                    && appliedInsetWidth == w
                    && appliedInsetTop == top
                    && LiveTaskTransaction.hasTrackedTopInset(token);
        }
        synchronized void recordAppliedTopInset(Object token, int w, int top) {
            appliedInsetToken = token;
            appliedInsetWidth = w;
            appliedInsetTop = top;
        }
        synchronized Object consumeAppliedTopInsetToken() {
            Object token = appliedInsetToken;
            appliedInsetToken = null;
            appliedInsetWidth = 0;
            appliedInsetTop = 0;
            return token;
        }
    }
    LiveWindowEngine(Context context,RecentTaskAccess recentTasks,int ownerUid) {
        this.context=context;this.recentTasks=recentTasks;this.ownerUid=ownerUid;
        ownerUser=ownerUid / 100000;power=LivePower.create(context);
        cloneApps = new CloneApplications(context, ownerUser);
        orientationWatcher.setActivationListener(this::onTrackedTaskEvent);
    }

    private volatile IStageSession playerSession;
    private volatile java.util.function.IntConsumer hostTaskBoundListener;

    void setPlayerSession(IStageSession session) {
        playerSession = session;
    }

    void setHostTaskBoundListener(java.util.function.IntConsumer listener) {
        hostTaskBoundListener = listener;
    }

    void setScreenOnListener(java.util.function.Consumer<int[]> listener) {
        secureWindowWatcher.setScreenOnListener(listener);
    }

    synchronized int hostTaskId() {
        return host;
    }

    synchronized long hibernateEpoch() {
        return hibernateEpoch;
    }

    synchronized boolean hasLiveDisplays() {
        return !windows.isEmpty();
    }

    boolean isExternalStage() {
        return externalStage;
    }

    boolean isStagePresented() {
        return stagePresented;
    }

    synchronized void hibernateBackgroundDisplays(long expectedEpoch) {
        if (hibernateEpoch != expectedEpoch || !stagePresented || externalStage || windows.isEmpty()
                || !PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
            return;
        }
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            List<LiveTaskCompat.Root> roots = tasks.roots();
            boolean legacy = PlatformCapabilities.usesLegacyStackApi(Build.VERSION.SDK_INT);
            boolean rootsValid = roots != null && !roots.isEmpty()
                    && LiveTaskCompat.evaluateHostTaskPresence(roots, host, legacy)
                            != LiveStageCleanup.HostTaskCheck.UNVERIFIABLE;
            boolean hostVisible = false;
            if (roots != null) {
                for (LiveTaskCompat.Root candidate : roots) {
                    if (candidate != null && isVisibleHost(candidate, host)) {
                        hostVisible = true;
                        break;
                    }
                }
            }
            if (!StageReclaimPolicy.shouldRunScheduledHibernate(
                    true, hibernateEpoch == expectedEpoch, stagePresented, externalStage, hostVisible, rootsValid)) {
                return;
            }
            List<Integer> hibernatedIds = new ArrayList<>();
            for (Window w : new ArrayList<>(windows.values())) {
                if (w == null || w.display == null) continue;
                int id = w.displayId();
                boolean displayEmpty = true;
                for (LiveTaskCompat.Root r : roots) {
                    if (r != null && r.displayId == id) {
                        displayEmpty = false;
                        break;
                    }
                }
                if (displayEmpty && !legacy) {
                    displayEmpty = tasks.rootsOnDisplay(id).isEmpty();
                }
                boolean hasTrackedInset = w.appliedInsetToken != null
                        || (w.taskToken != null && LiveTaskTransaction.hasTrackedTopInset(w.taskToken));
                if (!StageReclaimPolicy.canHibernateWindow(
                        w.display != null,
                        w.area != null,
                        w.restorePending,
                        w.restoringPhysicalRoot,
                        w.physicalHandoffInProgress,
                        hasTrackedInset,
                        w.taskId >= 0 && w.taskToken != null,
                        displayEmpty,
                        w.surface != null && w.surface.isValid())) {
                    continue;
                }
                cancelActiveTouches(id);
                touchTracker.forget(id);
                cancelPostResizeRecovery(w);
                if (focusedDisplay == id) focusedDisplay = -1;
                if (power != null) power.forget(id);
                secureWindowWatcher.untrackDisplay(id);
                if (w.surfaceAttached) {
                    try { w.display.setSurface(null); } catch (Exception ignored) {}
                    w.surfaceAttached = false;
                }
                try {
                    w.display.release();
                } catch (RuntimeException | LinkageError error) {
                    Log.w("WorkbenchLive", "Hibernate display release failed display=" + id, error);
                }
                w.display = null;
                w.hibernatedFromDisplayId = id;
                windowState.hibernate(id, w.windowId);
                hibernatedIds.add(id);
            }
            if (!hibernatedIds.isEmpty()) {
                Log.i("WorkbenchLive", "BACKGROUND_HIBERNATE displays=" + hibernatedIds
                        + " remaining=" + windows.size());
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to hibernate background displays", error);
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    private int materializeHibernatedWindow(Window w) {
        ComponentName component = ComponentName.unflattenFromString(w.component);
        if (component == null) throw new IllegalStateException("应用无效");
        if (w.surface == null || !w.surface.isValid()) throw new IllegalStateException("画面 Surface 不可用");
        DisplayManager dm = context.getSystemService(DisplayManager.class);
        if (dm == null) throw new IllegalStateException("系统显示服务不可用");
        LiveDisplay.Created created = LiveDisplay.createResult(
                dm,
                component.getPackageName(),
                w.width,
                w.height,
                w.density,
                w.surface,
                virtualDisplayFlagsForDevice(),
                w.ignoreSizeRestrictions,
                playerSession,
                w.outputHz);
        VirtualDisplay newDisplay = created == null ? null : created.display;
        if (newDisplay == null) throw new IllegalStateException("系统未创建应用显示器");
        int newId = newDisplay.getDisplay().getDisplayId();
        try {
            boolean trusted = LiveDisplay.isTrusted(newDisplay);
            Object wm = windowManagerCached();
            LiveImePolicy newIme = LiveImePolicy.configure(trusted, imeOnPhone,
                    policy -> setDisplayImePolicy(wm, newId, policy.value));
            secureWindowWatcher.trackDisplay(newId);
            int previousId = w.hibernatedFromDisplayId;
            w.display = newDisplay;
            w.surfaceAttached = true;
            w.displaySecure = LiveDisplay.isSecure(newDisplay);
            w.ignoreSizeRestrictions = created.ignoreSizeRestrictionsApplied && trusted && w.area == null;
            w.imePolicy = newIme;
            w.hibernatedFromDisplayId = -1;
            if (w.physicalHandoff != null) {
                w.physicalHandoff = new TaskHandoff.Task(
                        w.physicalHandoff.id, newId, w.physicalHandoff.user, w.physicalHandoff.token);
            }
            windowState.materialize(w.windowId, newId);
            Log.i("WorkbenchLive", "HIBERNATE_RESTORE old=" + previousId + " new=" + newId
                    + " window=" + w.windowId);
            return newId;
        } catch (RuntimeException | LinkageError error) {
            secureWindowWatcher.untrackDisplay(newId);
            try { newDisplay.setSurface(null); } catch (Exception ignored) {}
            try { newDisplay.release(); } catch (Exception ignored) {}
            throw error;
        }
    }

    private void rollbackMaterializedWindow(Window w, int newId, int previousDisplayId,
                                            TaskHandoff.Task previousPhysicalHandoff) {
        if (w == null || w.display == null || newId <= 0 || windowState.getLive(newId) != w) return;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            if (!tasks.rootsOnDisplay(newId).isEmpty()) {
                if (!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) return;
                LiveTaskHandoff.returnBehind(java.util.Collections.singletonMap(newId, w.user), w.inputTokens);
                if (!tasks.rootsOnDisplay(newId).isEmpty()) return;
            }
        } catch (Exception | LinkageError error) {
            // Keep the display tracked if we cannot verify/return tasks cleanly; next reconcile resyncs IDs.
            Log.w("WorkbenchLive", "Rollback of materialized display deferred display=" + newId, error);
            return;
        }
        cancelActiveTouches(newId);
        touchTracker.forget(newId);
        cancelPostResizeRecovery(w);
        if (focusedDisplay == newId) focusedDisplay = -1;
        if (power != null) power.forget(newId);
        secureWindowWatcher.untrackDisplay(newId);
        if (w.surfaceAttached) {
            try { w.display.setSurface(null); } catch (Exception ignored) {}
            w.surfaceAttached = false;
        }
        try { w.display.release(); } catch (RuntimeException | LinkageError error) {
            Log.w("WorkbenchLive", "Rollback display release failed display=" + newId, error);
        }
        w.display = null;
        w.restorePending = true;
        w.hibernatedFromDisplayId = previousDisplayId;
        w.physicalHandoff = previousPhysicalHandoff;
        windowState.rollbackMaterialize(w.windowId, newId, previousDisplayId);
        syncWindowWatchers();
        Log.i("WorkbenchLive", "HIBERNATE_ROLLBACK new=" + newId + " old=" + previousDisplayId
                + " window=" + w.windowId);
    }

    private void dropHibernatedWindow(Window w, boolean recordForClientSync) {
        if (w == null) return;
        if (recordForClientSync) windowState.recordDropped(w.windowId);
        else windowState.removeHibernated(w.windowId);
        orientationWatcher.forget(w.taskId);
        if (w.surface != null) {
            try { w.surface.release(); } catch (Exception ignored) {}
        }
        if (w.additionalTarget != null) {
            recentTasks.returnedInstances.remember(w.additionalTarget, w.taskId, w.taskToken);
        }
    }

    private void releaseAllHibernatedWindows() {
        for (StageReclaimPolicy.HibernationState.Entry<Window> entry : windowState.drainHibernated()) {
            Window w = entry.window;
            orientationWatcher.forget(w.taskId);
            if (w.surface != null) {
                try { w.surface.release(); } catch (Exception ignored) {}
            }
            if (w.additionalTarget != null) {
                recentTasks.returnedInstances.remember(w.additionalTarget, w.taskId, w.taskToken);
            }
        }
    }

    LiveStageCleanup.HostTaskCheck checkHostTaskPresence(int expectedHostTaskId) {
        if (expectedHostTaskId < 0) return LiveStageCleanup.HostTaskCheck.REMOVED;
        long identity = android.os.Binder.clearCallingIdentity();
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            return LiveTaskCompat.evaluateHostTaskPresence(
                    tasks.roots(),
                    expectedHostTaskId,
                    PlatformCapabilities.usesLegacyStackApi(Build.VERSION.SDK_INT));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to verify removed host task=" + expectedHostTaskId, error);
            return LiveStageCleanup.HostTaskCheck.UNVERIFIABLE;
        } finally {
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }

    Bundle open(String value, Surface surface, int width, int height, int density, int hostTask) {
        return openInstance(new cn.paperfly.workbench.model.AppTarget(value).id,value,surface,width,height,density,hostTask);
    }
    Bundle openInstance(String windowId,String value,Surface surface,int width,int height,int density,int hostTask){
        return openInstance(windowId,value,surface,width,height,density,hostTask,LiveCanvasArea.BUFFER_EDGE);
    }
    Bundle openInstance(String windowId,String value,Surface surface,int width,int height,int density,int hostTask,int bufferEdge){
        return openInstance(windowId,value,surface,width,height,density,hostTask,bufferEdge,ownerUser);
    }
    Bundle openInstance(String windowId,String value,Surface surface,int width,int height,int density,int hostTask,int bufferEdge,int targetUser){
        ComponentName parsed = value == null ? null : ComponentName.unflattenFromString(value);
        boolean defaultIgnore = parsed != null && LiveCanvasPolicy.ignoreActivitySizeRestrictions(
                Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT, parsed.getPackageName());
        return openInstance(windowId,value,surface,width,height,density,hostTask,bufferEdge,targetUser,defaultIgnore,0f);
    }
    Bundle openInstance(String windowId,String value,Surface surface,int width,int height,int density,int hostTask,
            int bufferEdge,int targetUser,boolean ignoreSizeRestrictions,float outputHz){
        Bundle result = new Bundle();
        VirtualDisplay display = null;
        LiveCanvasArea area = null;
        boolean watchingLaunch = false;
        try {
            if (!stagePresented) throw new IllegalStateException("工作台已暂离");
            if (surface == null || !surface.isValid() || !CanvasSize.validLiveBounds(width, height)
                    || density < 100 || density > 640)
                throw new IllegalArgumentException("窗口画面参数无效");
            if(targetUser!=ownerUser&&!cloneApps.isCloneUser(targetUser))throw new SecurityException("目标用户不是本机分身");
            cn.paperfly.workbench.model.AppTarget target=new cn.paperfly.workbench.model.AppTarget(windowId,value,targetUser);
            boolean additional=target.additionalInstance();
            ComponentName component = ComponentName.unflattenFromString(value);
            if (component == null || TaskTerminationPolicy.isProtectedWorkbenchPackage(component.getPackageName()))
                throw new IllegalArgumentException("应用无效");
            ActivityInfo info = targetUser==ownerUser?AppLaunchEntries.find(context.getPackageManager(),component):cloneApps.find(component,targetUser);
            if (info == null) throw new SecurityException("此应用入口不可用");
            if(additional&&!InstancePolicy.supports(info.launchMode))throw new IllegalArgumentException("此应用不支持独立多窗口");
            hibernateEpoch++;
            if(windowState.containsWindowId(windowId))throw new IllegalArgumentException("窗口已在工作台中");
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            List<LiveTaskCompat.Root> beforeLaunch = tasks.roots();
            boolean hostFound = false;
            for (LiveTaskCompat.Root task : beforeLaunch) {
                if (isVisibleHost(task, hostTask)) hostFound = true;
            }
            if (!hostFound || (host >= 0 && host != hostTask)) throw new SecurityException("工作台任务已变化");
            // Guard the cold-launch path too, before creating a display or touching a system window.
            if (!additional && RecentTaskAccess.inSystemWindow(beforeLaunch, targetUser, component.getPackageName())) {
                throw new RecentTaskAccess.ActiveMultiWindowException(
                        "请先退出该应用的系统分屏或小窗，再加入工作台");
            }
            host = hostTask;
            java.util.function.IntConsumer boundListener = hostTaskBoundListener;
            if (boundListener != null) boundListener.accept(hostTask);
            synchronized (appLockWatchLock) {
                appLockResult.opening(windowId);
            }
            watchingLaunch = true;
            ensureWindowWatchers();
            Map<Integer, LiveTaskCompat.Root> priorTasks = new java.util.HashMap<>();
            java.util.Set<Integer> otherOwnedTaskIds = new java.util.HashSet<>();
            java.util.Set<Object> otherOwnedTokens = new java.util.HashSet<>();
            boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
            boolean hasSharedTaskPeer = false;
            synchronized (this) {
                for (Window existing : windowState.allWindows()) {
                    if (existing == null) continue;
                    if (existing.taskId >= 0) otherOwnedTaskIds.add(existing.taskId);
                    if (requireToken && existing.taskToken != null) otherOwnedTokens.add(existing.taskToken);
                    if (existing.user == targetUser
                            && LiveLaunchPolicy.matchesRuntimePackage(
                                    component.getPackageName(), windowTaskPackage(existing))) {
                        hasSharedTaskPeer = true;
                    }
                }
            }
            final boolean hasLaunchDelegate = LiveLaunchPolicy.hasLaunchDelegate(component.getPackageName());
            final boolean trackPriorTasks = additional || hasLaunchDelegate || hasSharedTaskPeer;
            if (trackPriorTasks) {
                synchronized (this) {
                    for (LiveTaskCompat.Root task : beforeLaunch) {
                        if (requireToken && task.token == null) continue;
                        Window previous = windows.get(task.displayId);
                        if (previous != null && previous.user == task.userId) {
                            priorTasks.put(task.id, task);
                            continue;
                        }
                        if (hasLaunchDelegate && task.userId == targetUser && task.baseActivity != null
                                && LiveLaunchPolicy.isAllowedLaunchDelegate(
                                        component.getPackageName(), task.baseActivity.getPackageName())) {
                            int mode = LiveLaunchPolicy.WINDOWING_MODE_UNDEFINED;
                            String modeName = null;
                            try {
                                mode = task.windowingMode();
                                if (mode > LiveLaunchPolicy.MAX_AOSP_WINDOWING_MODE) {
                                    modeName = task.windowingModeName();
                                }
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
                            if (LiveLaunchPolicy.isProtectedPreExistingDelegateRoot(
                                    task.displayId, task.visible, mode, modeName)) {
                                priorTasks.put(task.id, task);
                            }
                        }
                    }
                }
            }
            int flags = virtualDisplayFlagsForDevice();
            // No DESTROY_CONTENT_ON_REMOVAL: Android returns tasks to the physical display on release/death.
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            boolean effectiveIgnore = Build.VERSION.SDK_INT >= 36 && ignoreSizeRestrictions;
            LiveDisplay.Created createdDisplay = LiveDisplay.createResult(
                    dm, component.getPackageName(), width, height, density, surface, flags, effectiveIgnore, playerSession, outputHz);
            display = createdDisplay == null ? null : createdDisplay.display;
            boolean ignoreSizeApplied = createdDisplay != null && createdDisplay.ignoreSizeRestrictionsApplied;
            if (display == null) throw new IllegalStateException("系统未创建应用显示器");
            int id = display.getDisplay().getDisplayId();
            // Observe before launch: an app may set KEEP_SCREEN_ON in its very first window.
            secureWindowWatcher.trackDisplay(id);
            Object wm = windowManagerCached();
            // WindowManager lazily creates DisplayContent; establish it before creating our area.
            boolean trusted = LiveDisplay.isTrusted(display);
            LiveImePolicy imePolicy = LiveImePolicy.configure(trusted, imeOnPhone,
                    policy -> setDisplayImePolicy(wm, id, policy.value));
            if (bufferEdge != 0 && (bufferEdge < LiveCanvasArea.BUFFER_EDGE || bufferEdge > LiveCanvasArea.MAX_BUFFER_EDGE))
                throw new IllegalArgumentException("窗口缓冲参数无效");
            boolean stable = trusted && LiveCanvasPolicy.stableCanvasAllowed(Build.MANUFACTURER, Build.DEVICE,
                    Build.VERSION.SDK_INT, component.getPackageName());
            if (stable) {
                LiveCanvasArea.Creation creation = LiveCanvasArea.createResult(id, width, height, density, bufferEdge);
                area = creation.area;
                if (creation.highResolutionRejected)
                    throw new IllegalStateException("高分辨率稳定画布不可用");
            }
            if (area != null) display.resize(area.bufferEdge(), area.bufferEdge(), 160);
            // The stable buffer extends beyond the app viewport. Never put keys in its clipped area.
            if (area != null && imePolicy != LiveImePolicy.PHONE) {
                imePolicy = LiveImePolicy.PHONE;
                setDisplayImePolicy(wm, id, imePolicy.value);
            }
            long[] revealAtNanos = { 0L };
            int resumedTask = -1;
            ReturnedInstanceTasks.Entry returned = null;
            if (additional) {
                // Do not cold-launch over an uncertain restore or reuse another instance by package.
                returned = recentTasks.returnedInstances.lookup(target);
                resumedTask = recentTasks.resumeInstance(tasks, component,
                        returned, id, area, revealAtNanos);
            } else {
                try {
                    resumedTask = recentTasks.resumeOnDisplay(component, targetUser, id, area, revealAtNanos);
                } catch (RecentTaskAccess.ActiveMultiWindowException | SecurityException hardReject) {
                    throw hardReject;
                } catch (Exception resumeError) {
                    if (LiveLaunchPolicy.isSecurityFailure(resumeError)) {
                        throw resumeError;
                    }
                    Log.w("WorkbenchLive", "RESUME_FALLBACK_COLD_LAUNCH pkg=" + component.getPackageName()
                            + " display=" + id + " reason=" + resumeError.getMessage(), resumeError);
                    revealAtNanos[0] = 0L;
                    if (!tasks.rootsOnDisplay(id).isEmpty()) {
                        throw resumeError;
                    }
                    resumedTask = -1;
                }
            }
            boolean retriedLauncher = false;
            boolean retryEligible = false;
            WorkbenchService.CommandResult initialLaunch = null;
            if (resumedTask < 0) {
                revealAtNanos[0] = System.nanoTime();
                initialLaunch = submitOnDisplay(tasks, AppLaunchEntries.component(info), targetUser, id, additional);
                retryEligible = initialLaunch != null && LiveLaunchPolicy.allowLauncherRetry(Build.MANUFACTURER,
                        component.getPackageName(), targetUser, additional)
                        && LiveLaunchPolicy.retryableStart(initialLaunch.exit, initialLaunch.output, initialLaunch.error);
                if (initialLaunch != null && !initialLaunch.ok() && !retryEligible) throw new IllegalStateException(initialLaunch.describe());
            }
            final int maxSettleAttempts = resumedTask >= 0
                    ? LiveLaunchPolicy.RESUMED_SETTLE_MAX_ATTEMPTS
                    : LiveLaunchPolicy.SETTLE_MAX_ATTEMPTS;
            final List<LiveTaskCompat.Root>[] lastRoots = new List[] { java.util.Collections.emptyList() };
            final int[] pollAttempts = { 0 };
            final int[] directOnlyPolls = { 0 };
            LiveLaunchPolicy.SettleBackend<Object> settle = new LiveLaunchPolicy.SettleBackend<Object>() {
                @Override public Object pollOnce() throws Exception {
                    int attempt = pollAttempts[0]++;
                    List<LiveTaskCompat.Root> afterLaunch = tasks.roots();
                    lastRoots[0] = afterLaunch;
                    if (trackPriorTasks) {
                        // A launcher redirect must not steal a task from another owned window.
                        boolean stolen = false;
                        for (LiveTaskCompat.Root task : afterLaunch) {
                            LiveTaskCompat.Root previous = priorTasks.get(task.id);
                            if (previous == null || previous.displayId == task.displayId || previous.userId != task.userId
                                    || (requireToken && !previous.token.equals(task.token))) continue;
                            stolen = true;
                            if (task.displayId == id) tasks.moveRootToDisplay(task, previous.displayId);
                        }
                        if (stolen) {
                            result.putString("userMessage", "此应用无法保持两个独立窗口");
                            throw new IllegalStateException("Application redirected an existing owned task");
                        }
                    }
                    LiveTaskCompat.Root directMatch = null;
                    LiveTaskCompat.Root delegateMatch = null;
                    for (LiveTaskCompat.Root task : afterLaunch) {
                        String basePkg = task.baseActivity == null ? null : task.baseActivity.getPackageName();
                        boolean ownedByOther = otherOwnedTaskIds.contains(task.id)
                                || (requireToken && task.token != null && otherOwnedTokens.contains(task.token));
                        LiveLaunchPolicy.LaunchMatchKind kind = LiveLaunchPolicy.classifyLaunchCandidate(
                                component.getPackageName(), basePkg, targetUser, task.userId,
                                id, task.displayId, requireToken, task.token, ownedByOther);
                        if (kind == LiveLaunchPolicy.LaunchMatchKind.DIRECT) {
                            directMatch = task;
                        } else if (kind == LiveLaunchPolicy.LaunchMatchKind.DELEGATE) {
                            delegateMatch = task;
                        }
                    }
                    LiveTaskCompat.Root matched = delegateMatch != null ? delegateMatch : directMatch;
                    if (matched != null) {
                        if (matched.topActivity != null && AppLockPolicy.isAppLockActivity(
                                matched.topActivity.getPackageName(), matched.topActivity.getClassName())) {
                            return new AppLockPolicy.Intercept(matched.id, id, true,
                                    matched.topActivity.flattenToString());
                        }
                        if (delegateMatch == null) {
                            directOnlyPolls[0]++;
                            if (LiveLaunchPolicy.shouldWaitForLaunchDelegate(
                                    component.getPackageName(), directOnlyPolls[0], attempt, maxSettleAttempts)) {
                                return null;
                            }
                        }
                        return matched;
                    }
                    AppLockPolicy.Intercept intercept = AppLockPolicy.findIntercept(
                            id, component.getPackageName(), targetUser, hostTask, appLockSnapshots(afterLaunch));
                    if (intercept != null) return intercept;
                    return null;
                }

                @Override public void sleep(long millis) {
                    SystemClock.sleep(millis);
                }
            };
            Object settled = LiveLaunchPolicy.awaitRoot(settle, maxSettleAttempts, LiveLaunchPolicy.SETTLE_INTERVAL_MS);
            // Retry a missing cold start without forcing fullscreen mode. Require an
            // empty target, no redirected/sibling task and the original host still visible.
            if (retryEligible && settled == null && stagePresented
                    && LiveLaunchPolicy.canRetryLauncher(component.getPackageName(), targetUser, id,
                            lastRoots[0].stream().anyMatch(root -> isVisibleHost(root, hostTask)),
                            launchRootSnapshots(lastRoots[0]))) {
                retriedLauncher = true;
                Log.i("WorkbenchLive", "LAUNCHER_RETRY pkg=" + component.getPackageName() + " display=" + id);
                pollAttempts[0] = 0;
                directOnlyPolls[0] = 0;
                revealAtNanos[0] = System.nanoTime();
                WorkbenchService.CommandResult retry = launchWithLauncherFlags(
                        AppLaunchEntries.component(info), targetUser, id);
                if (!retry.ok()) throw new IllegalStateException("桌面入口重试失败：" + retry.describe());
                settled = LiveLaunchPolicy.awaitRoot(settle, maxSettleAttempts, LiveLaunchPolicy.SETTLE_INTERVAL_MS);
            } else if (settled == null && initialLaunch != null && !initialLaunch.ok()) {
                throw new IllegalStateException(initialLaunch.describe());
            }
            if (settled instanceof AppLockPolicy.Intercept) {
                AppLockPolicy.Intercept intercept = (AppLockPolicy.Intercept) settled;
                Log.i("WorkbenchLive", "APP_LOCK_INTERCEPT pkg=" + component.getPackageName()
                        + " user=" + targetUser + " display=" + id + " lockDisplay=" + intercept.displayId
                        + " lockTask=" + intercept.taskId + " cmp=" + intercept.component);
                if (intercept.onTargetDisplay) {
                    LiveTaskTermination.removeTask(intercept.taskId);
                }
                secureWindowWatcher.untrackDisplay(id);
                display.release();
                display = null;
                if (area != null) {
                    area.close();
                    area = null;
                }
                surface.release();
                surface = null;
                if (intercept.onTargetDisplay) {
                    launchOnPhysicalDisplay(AppLaunchEntries.component(info), targetUser);
                }
                startAppLockWatch(windowId, component.getPackageName(), targetUser, hostTask);
                result.putBoolean("success", false);
                result.putBoolean("appLockPending", true);
                result.putString("userMessage", "请在主屏解锁应用 · 解锁后将自动返回");
                result.putString("detail", "系统应用锁已转至主屏验证: " + intercept.component);
                return result;
            }
            LiveTaskCompat.Root found = (LiveTaskCompat.Root) settled;
            if (found == null) {
                String missing = describeMissingLaunch(
                        component.getPackageName(), targetUser, id, beforeLaunch, lastRoots[0]);
                Log.w("WorkbenchLive", "LAUNCH_MISSING pkg=" + component.getPackageName()
                        + " user=" + targetUser + " display=" + id + " reason=" + missing);
                throw new IllegalStateException((retriedLauncher ? "桌面入口重试后，" : "") + missing);
            }
            if (area != null && resumedTask < 0) area.attach(found.token);
            if (resumedTask >= 0 && (found.id != resumedTask || (returned != null
                    && !returned.matches(found.id, found.userId, found.token)))) {
                throw new IllegalStateException("后台任务已变化，已撤销窗口");
            }
            // HyperOS can keep a resumed task temporarily non-focusable and block IME binding.
            if (resumedTask >= 0 && LiveFocusPolicy.restoreTaskFocusability(
                    Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT)) {
                recentTasks.restoreFocusability(found.token);
            }
            Window window = new Window(display, surface, value, width, height, density, targetUser);
            window.windowId = windowId;
            window.outputHz = outputHz;
            if (additional) window.additionalTarget = target;
            window.area = area;
            window.imePolicy = imePolicy;
            window.ignoreSizeRestrictions = ignoreSizeApplied && trusted && area == null;
            rememberTask(window, found);
            windowState.putLive(id, windowId, window);
            recentTasks.returnedInstances.attached(target, found.id, found.token);
            syncWindowStatusBarInset(window, found);
            focusedDisplay = -1;
            result.putBoolean("success", true);
            result.putInt("bufferEdge",area==null?0:area.bufferEdge());
            if (imePolicy.phoneImeFailed(imeOnPhone)) result.putBoolean("phoneImeFailed", true);
            window.reusedTask = resumedTask >= 0;
            result.putBoolean("reusedTask",window.reusedTask);
            if (revealAtNanos[0] > 0L) result.putLong("frameAfterNanos", revealAtNanos[0]);
            result.putInt("displayId", id); result.putInt("taskId", found.id);
            result.putString("detail", "实时窗口 " + id + " · 任务 " + found.id
                    + (retriedLauncher ? " · 桌面入口重试成功" : ""));
            System.out.println("OPEN display="+id+" task="+found.id+" "+value);
        } catch (Exception | LinkageError e) {
            if (display != null){
                secureWindowWatcher.untrackDisplay(display.getDisplay().getDisplayId());
                // A failed launch may still have created a task. Hand it back behind the host
                // before releasing this newly-created display, using only its owned identity.
                if (PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                    try {
                        int id = display.getDisplay().getDisplayId();
                        LiveTaskHandoff.returnBehind(java.util.Collections.singletonMap(id, targetUser));
                    } catch (Exception | LinkageError cleanup) {
                        Log.w("WorkbenchLive", "Unable to hand off failed launch", cleanup);
                    }
                }
                display.release();
            }
            if(area!=null)area.close();
            if (surface != null) surface.release();
            Throwable cause=e; while(cause.getCause()!=null) cause=cause.getCause();
            String detail = cause.toString();
            result.putString("detail", detail);
            if (!result.containsKey("userMessage")) {
                result.putString("userMessage", LiveLaunchPolicy.userMessageForFailure(detail));
            }
            Log.e("WorkbenchLive", "Open failed", e);
            e.printStackTrace();
        } finally {
            // WorkbenchService serializes open/close/activation RPCs. Keep observing until the
            // launch has either published its window or finished cleanup (including app lock).
            if (watchingLaunch && !result.getBoolean("success")) unregisterIdleWindowWatchers();
        }
        return result;
    }

    private static int virtualDisplayFlagsForDevice() {
        // Do not set VIRTUAL_DISPLAY_FLAG_PRESENTATION: these displays host embedded
        // app windows rather than external presentations, and advertising presentation
        // causes SystemUI KeyguardDisplayManager to spawn secondary lockscreen clocks.
        int baseFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY;
        int flags = LiveDisplay.virtualDisplayFlags(DisplayManager.class, baseFlags);
        // On this ZUXOS build a public display leaves system window decorations
        // associated with a released display after the launcher reuses the task.
        if (LiveCanvasPolicy.lenovoY700Gen4OnApi36(Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT))
            flags &= ~DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC;
        return flags;
    }

    private boolean isHostRoot(LiveTaskCompat.Root root, int taskId) {
        return root.displayId == 0 && root.topActivity != null
                && SpatialDisplayPolicy.matchesStage(
                        taskId, ownerUser, BuildConfig.APPLICATION_ID, root.id, root.userId, true,
                        root.topActivity.getPackageName(), root.topActivity.getClassName());
    }

    private boolean isVisibleHost(LiveTaskCompat.Root root, int taskId) {
        return root.topActivity != null && SpatialDisplayPolicy.matchesStage(
                taskId, ownerUser, BuildConfig.APPLICATION_ID, root.id, root.userId, root.visible,
                root.topActivity.getPackageName(), root.topActivity.getClassName())
                && (root.displayId == 0 || (!windows.containsKey(root.displayId)
                && StageExternalDisplay.authorized(context, root.displayId)));
    }

    private static WorkbenchService.CommandResult launchWithLauncherFlags(ComponentName launcher, int user,
            int display) {
        // MAIN + LAUNCHER, NEW_TASK | RESET_TASK_IF_NEEDED, with windowing left to the
        // owned display. Never start on the desktop or bring the host back to front.
        // The caller already waits for and verifies the root. Do not block the service
        // for another full -W timeout after the first launch attempt.
        return WorkbenchService.runWithTimeout(3,
                "/system/bin/am", "start", "--user", Integer.toString(user),
                "--display", Integer.toString(display), "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n", launcher.flattenToString(),
                "-f", "0x10200000");
    }

    private enum LaunchCompletion { SUBMITTED, WAITED }

    private LaunchCompletion launchOnDisplay(LiveTaskCompat tasks, ComponentName launcher,
            int user, int display, boolean additional) throws ReflectiveOperationException {
        WorkbenchService.CommandResult result = submitOnDisplay(tasks, launcher, user, display, additional);
        if (result == null) return LaunchCompletion.SUBMITTED;
        if (!result.ok()) throw new IllegalStateException(result.describe());
        return LaunchCompletion.WAITED;
    }

    // A direct OEM Binder submission has no am result and must not be dispatched a second time.
    private WorkbenchService.CommandResult submitOnDisplay(LiveTaskCompat tasks, ComponentName launcher,
            int user, int display, boolean additional) throws ReflectiveOperationException {
        CloneDirectLaunch.Target directRoute = CloneDirectLaunch.routeFor(
                Build.MANUFACTURER, Build.BRAND, ownerUser, user,
                () -> cloneApps.hasCloneOf(launcher.getPackageName()));
        if (directRoute != CloneDirectLaunch.Target.NONE) {
            if (CloneDirectLaunch.tryStart(() -> CloneDirectLaunch.submit(directRoute, tasks.manager(),
                    context.getPackageName(), launcher, user, display, additional))) {
                return null;
            }
            Log.w("WorkbenchLive", "OEM clone routing unavailable (" + directRoute + "), using am start");
        }
        return WorkbenchService.runWithTimeout(LiveLaunchPolicy.LAUNCH_TIMEOUT_SECONDS,
                "/system/bin/am", "start", "-W", "--user", Integer.toString(user),
                "--display", Integer.toString(display), "--windowingMode", "1", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n", launcher.flattenToString(),
                "-f", additional ? "0x18000000" : "0x10000000");
    }

    // Unlike am start -W, ZUI submission can return before the root is observable. Keep the
    // entire snapshot for handoff validation and do not hold the engine monitor while waiting.
    private static List<LiveTaskCompat.Root> restoredRoots(LaunchCompletion completion, LiveTaskCompat tasks,
            int display, int user, String packageName, java.util.Set<Integer> priorIds) throws Exception {
        boolean hasDelegate = LiveLaunchPolicy.hasLaunchDelegate(packageName);
        if (completion == LaunchCompletion.WAITED && !hasDelegate) return tasks.rootsOnDisplay(display);
        boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
        int maxAttempts = hasDelegate ? LiveLaunchPolicy.DELEGATE_TRAMPOLINE_SETTLE_POLLS : 4;
        List<LiveTaskCompat.Root> found = LiveLaunchPolicy.awaitRoot(
                new LiveLaunchPolicy.SettleBackend<List<LiveTaskCompat.Root>>() {
                    @Override public List<LiveTaskCompat.Root> pollOnce() throws Exception {
                        List<LiveTaskCompat.Root> roots = tasks.rootsOnDisplay(display);
                        for (LiveTaskCompat.Root task : roots) {
                            if (task.displayId == display && task.userId == user && task.baseActivity != null
                                    && (hasDelegate
                                            ? LiveLaunchPolicy.isAllowedLaunchDelegate(packageName, task.baseActivity.getPackageName())
                                            : packageName.equals(task.baseActivity.getPackageName()))
                                    && (!requireToken || task.token != null)
                                    && (priorIds == null || !priorIds.contains(task.id))) return roots;
                        }
                        return null;
                    }

                    @Override public void sleep(long millis) { SystemClock.sleep(millis); }
                }, maxAttempts, LiveLaunchPolicy.SETTLE_INTERVAL_MS);
        if (found != null) return found;
        return hasDelegate ? tasks.rootsOnDisplay(display) : java.util.Collections.emptyList();
    }

    private static WorkbenchService.CommandResult launchOnPhysicalDisplay(ComponentName launcher, int user) {
        return WorkbenchService.runWithTimeout(5,
                "/system/bin/am", "start", "--user", Integer.toString(user),
                "--display", "0", "--windowingMode", "1", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER", "-n", launcher.flattenToString(),
                "-f", "0x10000000");
    }

    private void bringHostToFront(int hostTask) {
        if (hostTask >= 0) {
            try {
                Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
                if (am != null) {
                    am.getClass().getMethod("moveTaskToFront", int.class, int.class, Bundle.class)
                            .invoke(am, hostTask, 0, null);
                    return;
                }
            } catch (Exception | LinkageError error) {
                Log.w("WorkbenchLive", "AM.moveTaskToFront failed hostTask=" + hostTask, error);
            }
        }
        WorkbenchService.runWithTimeout(5,
                "/system/bin/am", "start", "--user", Integer.toString(ownerUser),
                "--display", "0", "-n", BuildConfig.APPLICATION_ID + "/cn.paperfly.workbench.MainActivity");
    }

    private void reportAppLockResult(Bundle result) {
        synchronized (appLockWatchLock) {
            String unlockedId = appLockResult.forResume();
            if (unlockedId != null) result.putString("appLockUnlockedWindowId", unlockedId);
        }
    }

    private static List<AppLockPolicy.RootSnapshot> appLockSnapshots(List<LiveTaskCompat.Root> roots) {
        List<AppLockPolicy.RootSnapshot> snapshots = new ArrayList<>(roots.size());
        for (LiveTaskCompat.Root root : roots) {
            snapshots.add(new AppLockPolicy.RootSnapshot(
                    root.id,
                    root.displayId,
                    root.userId,
                    root.visible,
                    root.baseActivity == null ? null : root.baseActivity.getPackageName(),
                    root.baseActivity == null ? null : root.baseActivity.getClassName(),
                    root.topActivity == null ? null : root.topActivity.getPackageName(),
                    root.topActivity == null ? null : root.topActivity.getClassName()));
        }
        return snapshots;
    }

    private void cancelAppLockWatch() {
        synchronized (appLockWatchLock) {
            if (appLockWatchFuture != null) {
                appLockWatchFuture.cancel(false);
                appLockWatchFuture = null;
            }
            appLockResult.clear();
        }
    }

    private void startAppLockWatch(String windowId, String packageName, int targetUser, int hostTask) {
        cancelAppLockWatch();
        final long startMs = SystemClock.uptimeMillis();
        final boolean[] sawLock = { false };
        final int[] consecutiveHost = { 0 };
        final int[] consecutiveAway = { 0 };
        final java.util.concurrent.ScheduledFuture<?>[] holder = new java.util.concurrent.ScheduledFuture<?>[1];
        Runnable tick = () -> {
            long elapsed = SystemClock.uptimeMillis() - startMs;
            try {
                LiveTaskCompat tasks = LiveTaskCompat.connect();
                List<AppLockPolicy.RootSnapshot> snapshots = appLockSnapshots(tasks.rootsOnDisplay(0));
                boolean lockNow = AppLockPolicy.isAppLockVisibleOnPrimary(hostTask, snapshots);
                if (lockNow) {
                    sawLock[0] = true;
                    consecutiveHost[0] = 0;
                    consecutiveAway[0] = 0;
                } else {
                    boolean hostNow = false;
                    boolean targetNow = false;
                    for (AppLockPolicy.RootSnapshot s : snapshots) {
                        if (s.displayId != 0 || !s.visible) continue;
                        if (s.taskId == hostTask) hostNow = true;
                        if (s.userId == targetUser
                                && LiveLaunchPolicy.matchesRuntimePackage(packageName, s.basePackage)) targetNow = true;
                    }
                    if (!targetNow) {
                        if (hostNow) {
                            consecutiveHost[0]++;
                            consecutiveAway[0] = 0;
                        } else {
                            consecutiveAway[0]++;
                            consecutiveHost[0] = 0;
                        }
                    }
                }
                AppLockPolicy.WaitState state = AppLockPolicy.evaluateUnlockWait(
                        packageName, targetUser, hostTask, snapshots,
                        sawLock[0], consecutiveHost[0], consecutiveAway[0], elapsed);
                if (state == AppLockPolicy.WaitState.STILL_WAITING) return;
                synchronized (appLockWatchLock) {
                    if (appLockWatchFuture != holder[0]) return;
                    appLockWatchFuture.cancel(false);
                    appLockWatchFuture = null;
                    if (state == AppLockPolicy.WaitState.UNLOCKED) appLockResult.record(windowId);
                }
                if (state == AppLockPolicy.WaitState.UNLOCKED) {
                    Log.i("WorkbenchLive", "APP_LOCK_UNLOCKED pkg=" + packageName
                            + " user=" + targetUser + " window=" + windowId + " elapsedMs=" + elapsed);
                    bringHostToFront(hostTask);
                } else {
                    Log.i("WorkbenchLive", "APP_LOCK_WAIT_END state=" + state + " pkg=" + packageName
                            + " user=" + targetUser + " elapsedMs=" + elapsed);
                }
            } catch (Exception | LinkageError error) {
                Log.w("WorkbenchLive", "App-lock unlock watch error", error);
                if (elapsed >= AppLockPolicy.UNLOCK_TIMEOUT_MS) {
                    synchronized (appLockWatchLock) {
                        if (appLockWatchFuture == holder[0]) {
                            appLockWatchFuture.cancel(false);
                            appLockWatchFuture = null;
                        }
                    }
                }
            }
        };
        synchronized (appLockWatchLock) {
            holder[0] = recoveryScheduler.scheduleWithFixedDelay(
                    tick, AppLockPolicy.UNLOCK_POLL_INTERVAL_MS,
                    AppLockPolicy.UNLOCK_POLL_INTERVAL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            appLockWatchFuture = holder[0];
        }
    }

    private static String describeMissingLaunch(String packageName, int targetUser, int targetDisplay,
                                                List<LiveTaskCompat.Root> beforeRoots,
                                                List<LiveTaskCompat.Root> afterRoots) {
        return LiveLaunchPolicy.describeMissingTask(
                packageName, targetUser, targetDisplay,
                launchRootSnapshots(beforeRoots), launchRootSnapshots(afterRoots));
    }

    private static List<LiveLaunchPolicy.RootSnapshot> launchRootSnapshots(List<LiveTaskCompat.Root> roots) {
        if (roots == null) return null;
        List<LiveLaunchPolicy.RootSnapshot> snapshots = new java.util.ArrayList<>(roots.size());
        for (LiveTaskCompat.Root root : roots) {
            snapshots.add(new LiveLaunchPolicy.RootSnapshot(
                    root.id,
                    root.displayId,
                    root.userId,
                    root.baseActivity == null ? null : root.baseActivity.getPackageName(),
                    root.topActivity == null ? null : root.topActivity.getPackageName(),
                    root.visible,
                    false));
        }
        return snapshots;
    }

    private Object windowManagerCached() {
        Object wm = cachedWindowManager;
        if (wm == null) {
            wm = windowManager();
            if (wm != null) cachedWindowManager = wm;
        }
        return wm;
    }

    static Object windowManager() {
        try {
            android.os.IBinder windowBinder = (android.os.IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "window");
            if (windowBinder == null) return null;
            return Class.forName("android.view.IWindowManager$Stub")
                    .getMethod("asInterface", android.os.IBinder.class).invoke(null, windowBinder);
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            Log.w("WorkbenchLive", "WindowManager service unavailable", unavailable);
            return null;
        }
    }

    // WorkbenchService serializes these transitions with opens, resizes and display release.
    void resetImePreference() {
        imeOnPhone = externalStage = false;
    }

    boolean canRequestExternalMode() { return stagePresented && externalStage; }

    boolean staleWindowIme(int id) {
        synchronized (this) {
            Window window = windows.get(id);
            if (!externalStage || !imeOnPhone || window == null || !canPresentInput(id) || !window.active
                    || window.imePolicy != LiveImePolicy.PHONE) return false;
        }
        return Boolean.TRUE.equals(LiveActivityLayout.readImeVisibility(windowManagerCached(), id));
    }

    int setImeRoute(boolean extended, boolean enabled) {
        if (extended) hibernateEpoch++;
        externalStage = extended;
        imeOnPhone = enabled;
        int result = 0;
        for (Window window : windows.values()) {
            Object wm = windowManagerCached();
            int id = window.displayId();
            LiveImePolicy route = window.imePolicy;
            // A ROM can accept the setter and silently retain its own policy, or reset it
            // after a display reconfiguration. Re-read only on a route request, never per tap.
            int actual = route == LiveImePolicy.SYSTEM || window.area != null ? -1 : readDisplayImePolicy(wm, id);
            route = route.observed(actual);
            if (route != window.imePolicy) {
                window.imePolicy = route;
                result |= LiveImePolicy.CHANGED;
            }
            result |= route.change(window.area != null, enabled, actual, next -> {
                if (!setDisplayImePolicy(wm, id, next.value)) return false;
                window.imePolicy = next;
                if (window.phoneImeTracker != null) window.phoneImeTracker.reset();
                return true;
            });
            if (window.imePolicy.systemManaged(enabled)) result |= LiveImePolicy.SYSTEM_MANAGED;
        }
        return result;
    }

    private static int readDisplayImePolicy(Object wm, int displayId) {
        if (wm == null || PlatformCapabilities.usesLegacyImeBooleanPolicy(Build.VERSION.SDK_INT)) return -1;
        try {
            return (int) wm.getClass().getMethod("getDisplayImePolicy", int.class).invoke(wm, displayId);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return -1;
        }
    }

    private static boolean setDisplayImePolicy(Object wm, int displayId, int policy) {
        if (wm == null) return false;
        try {
            if (PlatformCapabilities.usesLegacyImeBooleanPolicy(Build.VERSION.SDK_INT)) {
                wm.getClass().getMethod("setShouldShowIme", int.class, boolean.class)
                        .invoke(wm, displayId, policy == LiveImePolicy.LOCAL.value);
            } else {
                wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class).invoke(wm, displayId, policy);
                int applied = readDisplayImePolicy(wm, displayId);
                if (applied >= 0 && applied != policy) return false;
            }
            return true;
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            Log.w("WorkbenchLive", "Display IME policy unavailable display=" + displayId + " policy=" + policy, unavailable);
            return false;
        }
    }

    Bundle activityLayout(int id, boolean afterTap, long tapElapsedMs, long tapWallMs) {
        final String packageName;
        final int user, width, height, density, imeDisplayId, windowCount, probeFocusGeneration;
        final boolean displaySecure, focusedAtProbeStart, checkPhoneIme;
        final long probeEpoch;
        final Window snapshotWindow;
        synchronized (this) {
            Window window = windows.get(id);
            if (window == null || !stagePresented || !window.active || !window.surfaceAttached || window.restorePending)
                return new Bundle();
            snapshotWindow = window;
            packageName = windowTaskPackage(window);
            user = window.user;
            width = window.width;
            height = window.height;
            density = window.density;
            imeDisplayId = window.imePolicy.layoutDisplay(id, externalStage);
            windowCount = windows.size();
            displaySecure = window.displaySecure;
            focusedAtProbeStart = focusedDisplay == id;
            checkPhoneIme = afterTap && PhoneImeRecovery.supported(Build.VERSION.SDK_INT)
                    && externalStage && imeOnPhone && window.imePolicy == LiveImePolicy.PHONE;
            probeFocusGeneration = focusGeneration;
            probeEpoch = handoffEpoch;
        }
        if (packageName == null) return new Bundle();
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            List<LiveTaskCompat.Root> onDisplay = tasks.rootsOnDisplay(id);
            if (windowCount > 1 && hasForeignRoot(snapshotWindow, packageName, onDisplay)) {
                Bundle handoff = handoffCrossAppLaunch(id, snapshotWindow, packageName, onDisplay, tasks, null, probeEpoch);
                if (handoff != null) return handoff;
            }
            LiveTaskCompat.Root visible = null;
            for (LiveTaskCompat.Root task : onDisplay) {
                if (task.displayId != id || !task.visible) continue;
                // Another task can render in the margins, so only trust a single owned root.
                if (visible != null || task.userId != user) return new Bundle();
                visible = task;
            }
            if (visible == null || visible.baseActivity == null || visible.topActivity == null)
                return new Bundle();
            // A receiver can legitimately stay above the caller. Keep display-local input
            // and protection reporting, without attributing its component or layout to the caller.
            boolean ownedBase = packageName.equals(visible.baseActivity.getPackageName());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !visible.focused) {
                synchronized (this) {
                    if (LiveFocusPolicy.shouldInvalidateStaleFocus(
                            focusedAtProbeStart, probeFocusGeneration, focusGeneration,
                            focusedDisplay, id, windows.get(id) == snapshotWindow)) {
                        focusedDisplay = -1;
                        focusGeneration++;
                    }
                }
            }
            boolean sameTopPackage = ownedBase && packageName.equals(visible.topActivity.getPackageName());
            Bundle result = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && sameTopPackage)
                    ? LiveActivityLayout.read(visible.taskInfo(), visible.topActivity,
                            width, height, density)
                    : new Bundle();
            if (sameTopPackage && visible.focused && focusedAtProbeStart) {
                synchronized (this) {
                    if (externalStage && windows.get(id) == snapshotWindow && focusedDisplay == id
                            && focusGeneration == probeFocusGeneration) result.putBoolean("inputFocusConfirmed", true);
                }
            }
            if (ownedBase) reportRequestedOrientation(result, snapshotWindow, visible, sameTopPackage);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Object wm = cachedWindowManager;
                if (wm == null) {
                    wm = windowManager();
                    if (wm != null) cachedWindowManager = wm;
                }
                LiveActivityLayout.reportImeVisibility(result, wm, imeDisplayId);
            }
            reportSecureWindow(result, id, displaySecure, ownedBase ? visible.topActivity : null);
            boolean imeKnown = result.containsKey("imeVisible");
            boolean imeVisible = result.getBoolean("imeVisible", false);
            if (checkPhoneIme && sameTopPackage && visible.focused && focusedAtProbeStart && externalStage
                    && imeOnPhone && snapshotWindow.imePolicy == LiveImePolicy.PHONE
                    && !displaySecure && imeKnown
                    && result.getInt("secureWindowKind", -1) == SecureWindowPolicy.KIND_NONE) {
                PhoneImeRecovery.Snapshot snapshot = LivePhoneImeRecovery.read(id, user, packageName);
                long nowElapsed = SystemClock.elapsedRealtime();
                long nowWall = System.currentTimeMillis();
                synchronized (this) {
                    if (windows.get(id) == snapshotWindow && canPresentInput(id) && snapshotWindow.active
                            && focusGeneration == probeFocusGeneration && focusedDisplay == id
                            && externalStage && imeOnPhone && snapshotWindow.imePolicy == LiveImePolicy.PHONE) {
                        if (snapshotWindow.phoneImeTracker == null)
                            snapshotWindow.phoneImeTracker = new PhoneImeRecovery.TrackerState();
                        if (!imeVisible) {
                            if (snapshotWindow.phoneImeTracker.observe(
                                    snapshot, tapElapsedMs, tapWallMs, nowElapsed, nowWall))
                                result.putBoolean("showPhoneIme", true);
                            else if (PhoneImeRecovery.mayRecheck(snapshot, tapElapsedMs, tapWallMs, nowElapsed, nowWall))
                                result.putBoolean("recheckPhoneIme", true);
                        } else if (snapshotWindow.phoneImeTracker.observeHide(
                                snapshot, tapElapsedMs, tapWallMs, nowElapsed, nowWall)) {
                            result.putBoolean("hidePhoneIme", true);
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && sameTopPackage
                    && isRestorablePictureInPicture(snapshotWindow, visible, onDisplay.size()))
                result.putBoolean("restorePictureInPicture", true);
            return result;
        } catch (Exception | LinkageError unavailable) {
            return new Bundle();
        }
    }

    // PiP on a private display may have no SystemUI controls. Never expand a phone-side PiP
    // or a separate task created over another application, even if its package happens to match.
    private boolean isRestorablePictureInPicture(Window window, LiveTaskCompat.Root root, int rootCount) {
        try {
            int mode = root.windowingMode();
            if (mode != LiveLaunchPolicy.WINDOWING_MODE_PINNED) return false;
            synchronized (this) {
                if (windows.get(root.displayId) != window || !window.active || !canPresentInput(root.displayId)) return false;
                String taskPkg = windowTaskPackage(window);
                return taskPkg != null && root.baseActivity != null && root.topActivity != null
                        && taskPkg.equals(root.baseActivity.getPackageName())
                        && taskPkg.equals(root.topActivity.getPackageName())
                        && LiveLaunchPolicy.canRestorePictureInPicture(mode, root.activityType(), rootCount,
                                root.visible, window.displayId(), window.user, window.taskId, window.taskToken,
                                root.displayId, root.userId, root.id, root.token);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    synchronized boolean restorePictureInPicture(int id, String windowId) {
        Window window = windows.get(id);
        if (id <= 0 || window == null || windowId == null || !windowId.equals(window.windowId)
                || !canPresentInput(id) || !window.active || window.physicalHandoffInProgress) return false;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            LiveTaskTransaction transactions = new LiveTaskTransaction();
            List<LiveTaskCompat.Root> roots = tasks.rootsOnDisplay(id);
            if (roots.size() != 1 || !isRestorablePictureInPicture(window, roots.get(0), roots.size())) return false;
            if (!transactions.exitPictureInPicture(window.taskToken, true)) return false;
            List<LiveTaskCompat.Root> after = tasks.rootsOnDisplay(id);
            LiveTaskCompat.Root restored = after.size() == 1 ? ownedRoot(window, after, true) : null;
            return restored != null && restored.visible && restored.windowingMode() == LiveLaunchPolicy.WINDOWING_MODE_FULLSCREEN;
        } catch (Exception | LinkageError unavailable) {
            Log.w("WorkbenchLive", "Unable to restore PiP on display=" + id, unavailable);
            return false;
        }
    }

    private void reportSecureWindow(Bundle result, int id, boolean displaySecure, ComponentName topActivity) {
        if (displaySecure) {
            result.putInt("secureWindowKind", SecureWindowPolicy.KIND_NONE);
            return;
        }
        int kind = secureWindowWatcher.protectionKind(id);
        if (kind != SecureWindowPolicy.KIND_NONE || secureWindowWatcher.isActive()) {
            result.putInt("secureWindowKind", kind);
            if (kind != SecureWindowPolicy.KIND_NONE && topActivity != null && !result.containsKey("component")) {
                result.putString("component", topActivity.flattenToShortString());
            }
        }
    }

    private void reportRequestedOrientation(Bundle result, Window snapshotWindow,
                                            LiveTaskCompat.Root visible, boolean sameTopPackage) {
        String topComponent = visible.topActivity.flattenToShortString();
        int manifestOrientation = result.containsKey("manifestOrientation")
                ? result.getInt("manifestOrientation", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                : LiveActivityLayout.readManifestOrientation(visible.taskInfo());
        LiveTaskOrientationWatcher.Record dynamic = orientationWatcher.latest(visible.id);
        int effectiveOrientation;
        synchronized (snapshotWindow.orientationTracker) {
            effectiveOrientation = snapshotWindow.orientationTracker.observe(
                    topComponent,
                    sameTopPackage,
                    manifestOrientation,
                    dynamic != null,
                    dynamic != null ? dynamic.orientation : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                    dynamic != null ? dynamic.sequence : 0L,
                    dynamic != null && dynamic.fromTaskLevel);
        }
        // The full layout report can be unavailable (notably before API 31).
        if (sameTopPackage && !result.containsKey("component")) result.putString("component", topComponent);
        result.putInt("requestedOrientation", effectiveOrientation);
    }

    private static boolean hasForeignRoot(Window source, String sourcePackage,
                                          List<LiveTaskCompat.Root> onDisplay) {
        for (LiveTaskCompat.Root task : onDisplay) {
            if (task.displayId != source.displayId() || task.baseActivity == null) continue;
            if (task.id == source.taskId) continue;
            if (task.userId == source.user && sourcePackage.equals(task.baseActivity.getPackageName())) continue;
            return true;
        }
        return false;
    }

    // Don't scan all displays again on every keyboard probe while a receiver stays
    // with the caller. Only a tracked task or a possible launcher replacement can move.
    private static boolean hasReturnCandidate(int sourceDisplayId, List<LiveTaskCompat.Root> roots,
                                              List<CrossAppLaunchPolicy.WindowSnapshot> windows) {
        for (LiveTaskCompat.Root root : roots) {
            if (root.displayId != sourceDisplayId || root.baseActivity == null) continue;
            for (CrossAppLaunchPolicy.WindowSnapshot window : windows) {
                if (window.displayId == sourceDisplayId || window.userId != root.userId
                        || !window.packageName.equals(root.baseActivity.getPackageName())) continue;
                if (window.taskId == root.id || (root.baseActivity.getClassName().equals(window.entryClass)
                        && (LiveActivityLayout.isLauncherTask(root.taskInfo()) || LiveActivityLayout.soleActivity(root)))) return true;
            }
        }
        return false;
    }

