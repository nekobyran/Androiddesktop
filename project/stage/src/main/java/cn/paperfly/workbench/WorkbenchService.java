package cn.paperfly.workbench;

import android.content.ComponentName;
import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import cn.paperfly.workbench.model.DesktopGestures;
import cn.paperfly.workbench.model.DesktopGestures.Scope;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Hosts real windows in the privileged helper process. */
public class WorkbenchService extends IWorkbenchService.Stub {
    static final String LIVE_SURFACE_REFRESH = "liveSurfaceRefresh";
    private static final int OUTPUT_LIMIT = 65536;
    private static final int COMMAND_TIMEOUT_SECONDS = 8;
    private static final String LIVE_ONLY = "当前连接仅支持实时窗口工作台。";
    private static final Pattern COMPONENT = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*/"
                    + "\\.?[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*");
    private static final Pattern ROOT = Pattern.compile("^\\s*(?:RootTask|Stack) id=(\\d+).*?displayId=(\\d+).*$");
    private static final Pattern TASK = Pattern.compile(
            "^\\s*taskId=(\\d+):\\s+(\\S+)(.*)$");
    private static final Pattern USER = Pattern.compile("\\buserId=(\\d+)\\b");
    private static final Pattern RECT = Pattern.compile(
            "\\bbounds=\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");
    private final TrackpadGestureGuard trackpadGuard;
    private final ExternalModeOverride monitorMode;
    private final ExternalMouseRoute mouseRoute;
    private final Context gestureContext;
    private final Object gestureLock = new Object();
    private DesktopGestureMonitor gestures;
    private final int ownerUid;
    private final StageEngine stageEngine;
    private final LiveWindowEngine liveEngine;
    private final SurfaceHandoff surfaceHandoff = new SurfaceHandoff(this);
    private final RecentTaskAccess recentTasks;
    private final CloneApplications cloneApps;
    private final LiveTouchQueue inputQueue = new LiveTouchQueue();
    private final LiveFocusPolicy.ImeHandoff imeHandoff = new LiveFocusPolicy.ImeHandoff();
    private final HostTaskRemovalWatcher hostTaskWatcher;
    private final java.util.concurrent.ScheduledExecutorService hostTaskCleanupExecutor =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "workbench-host-task-cleanup");
                t.setDaemon(true);
                return t;
            });
    private final Thread inputWorker;

    private volatile IBinder session;
    private IBinder.DeathRecipient sessionDeath;
    private java.util.concurrent.ScheduledFuture<?> pendingHibernateFuture;

    WorkbenchService(int ownerUid, Context serviceContext, boolean legacyWindows) {
        this.ownerUid = ownerUid;
        monitorMode = new ExternalModeOverride(serviceContext);
        mouseRoute = new ExternalMouseRoute(serviceContext, hostTaskCleanupExecutor);
        gestureContext = legacyWindows ? serviceContext : null;
        trackpadGuard = gestureContext != null && ownerUid < 100000 && android.os.Process.myUid() == 2000
                ? new TrackpadGestureGuard(gestureContext, this) : null;
        // Physical-window commands and recovery journals belong to the standalone ADB helper.
        stageEngine = legacyWindows ? new StageEngine() : null;
        recentTasks = new RecentTaskAccess(serviceContext,ownerUid);
        liveEngine = new LiveWindowEngine(serviceContext,recentTasks,ownerUid);
        cloneApps = new CloneApplications(serviceContext,ownerUid / 100000);
        hostTaskWatcher = new HostTaskRemovalWatcher(this::scheduleHostTaskRemovedCleanup);
        liveEngine.setHostTaskBoundListener(this::onHostTaskBound);
        inputWorker = new Thread(this::runInputLoop, "workbench-live-input");
        inputWorker.setDaemon(true);
        inputWorker.start();
    }

    private void runInputLoop() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        } catch (Throwable ignored) {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
            } catch (Throwable alsoIgnored) {}
        }
        while (true) {
            try {
                LiveTouchQueue.Item item = inputQueue.take();
                dispatchQueuedInput(item);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable error) {
                android.util.Log.e("WorkbenchLive", "Input worker error", error);
            }
        }
    }

    private void dispatchQueuedInput(LiveTouchQueue.Item item) {
        if (imeHandoff.pending()) {
            boolean touchItem = item.kind == LiveTouchQueue.KIND_TOUCH
                    || item.kind == LiveTouchQueue.KIND_LINKED_TOUCH;
            if (touchItem
                    && item.token == session
                    && item.payload instanceof android.view.MotionEvent motion
                    && LiveFocusPolicy.ImeHandoff.isSupportedPointer(
                            motion.getPointerCount(), motion.getToolType(0), motion.getButtonState())) {
                long delay = imeHandoff.pointerDelayMs(item.displayId, motion.getActionMasked(),
                        motion.getDownTime(), motion.getX(), motion.getY(), SystemClock.uptimeMillis(),
                        motion.getToolType(0), motion.getDeviceId(), motion.getActionButton());
                if (delay > 0) {
                    if (motion.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_MOUSE)
                        inputQueue.yieldForMouseUp(delay, item.displayId, motion.getDeviceId(), motion.getDownTime(), item.token);
                    else inputQueue.yieldIfIdle(delay);
                }
            } else {
                imeHandoff.clear();
            }
        }
        if (item.kind == LiveTouchQueue.KIND_TOUCH) {
            android.view.MotionEvent event = (android.view.MotionEvent) item.payload;
            long identity = Binder.clearCallingIdentity();
            try {
                // Recheck after waiting on pause, resize or handoff. Never hold the queue
                // monitor across the engine lock or an injection.
                synchronized (liveEngine) {
                    if (!item.superseded() && item.token != null && item.token.equals(session)) {
                        liveEngine.touch(item.displayId, event, imeHandoff);
                    }
                }
            } finally {
                event.recycle();
                Binder.restoreCallingIdentity(identity);
            }
            return;
        }
        if (item instanceof LiveTouchQueue.LinkedTouch linked) {
            android.view.MotionEvent event = (android.view.MotionEvent) linked.payload;
            long identity = Binder.clearCallingIdentity();
            try {
                if (linked.token != null && linked.token.equals(session)) {
                    boolean tap = liveEngine.linkedTouch(linked.displayId, linked.peerDisplayId, linked.touchSlop,
                            linked.scroll, linked.tapCandidate, event, imeHandoff);
                    if (tap) {
                        // A tapped editor requests its keyboard asynchronously after UP. No engine
                        // lock is held here and queued input wakes the worker immediately.
                        inputQueue.yieldIfIdle(80);
                        if (linked.token.equals(session)
                                && liveEngine.commitLinkedTap(linked.displayId, linked.peerDisplayId)) {
                            // InputDispatcher reports an implicit focus change after injection.
                            inputQueue.yieldIfIdle(32);
                            if (linked.token.equals(session)) {
                                liveEngine.restoreScrollFocus(linked.displayId, linked.peerDisplayId);
                            }
                        }
                    }
                }
            } finally {
                event.recycle();
                Binder.restoreCallingIdentity(identity);
            }
            return;
        }
        if (item.kind == LiveTouchQueue.KIND_KEY) {
            android.view.KeyEvent event = (android.view.KeyEvent) item.payload;
            long identity = Binder.clearCallingIdentity();
            try {
                if (item.token != null && item.token.equals(session)) liveEngine.keyEvent(item.displayId, event);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
            return;
        }
        if (item.kind == LiveTouchQueue.KIND_FOCUS) {
            long identity = Binder.clearCallingIdentity();
            try {
                if (item.token != null && item.token.equals(session)) liveEngine.focus(item.displayId, imeHandoff);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
            return;
        }
        if (item.run != null) item.run.run();
    }

    private final LiveStageCleanup.SessionBackend cleanupBackend = new LiveStageCleanup.SessionBackend() {
        @Override public boolean hasActiveSession() { return session != null; }
        @Override public boolean hasWindows() { return liveEngine.hasWindows(); }
        @Override public String closeLiveEngine(boolean force) {
            return force ? liveEngine.forceClose() : liveEngine.close();
        }
        @Override public void cleanupStageEngine() { if (stageEngine != null) stageEngine.cleanup(); }
        @Override public void detachSession() { WorkbenchService.this.detachSession(); }
        @Override public void logCleanupWarning(String detail, Throwable error) {
            if (error != null) {
                android.util.Log.w("WorkbenchLive", detail, error);
            } else {
                android.util.Log.w("WorkbenchLive",
                        "Unable to complete safe live-stage handoff: " + detail
                                + " remaining=" + liveEngine.windowCount());
            }
        }
    };

    @Override public int trackpadGestures(int displayId, IBinder token) {
        checkCaller();
        return trackpadGuard == null ? ThreeFingerLease.UNAVAILABLE : trackpadGuard.request(displayId, token);
    }

    @Override public synchronized boolean expandSystemPanel(boolean quickSettings, IBinder token) {
        if (!ownsSession(token)) return false;
        long identity = Binder.clearCallingIdentity();
        try {
            // A taskbar tap can arrive through the touch layer without moving keyboard focus
            // off a virtual display. Give SystemUI the host focus before expanding the shade.
            liveEngine.focus(0, imeHandoff);
            return SystemBarPanels.expand(quickSettings);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    synchronized void recoverLocal() {
        if (trackpadGuard != null) trackpadGuard.recover();
        if (stageEngine != null) stageEngine.recover();
    }
    synchronized void cleanupLocal() {
        cancelPendingBackgroundHibernate();
        surfaceHandoff.awaitIdle();
        mouseRoute.release();
        monitorMode.release();
        if (trackpadGuard != null) trackpadGuard.release();
        LiveStageCleanup.cleanupTerminal(Build.VERSION.SDK_INT, cleanupBackend);
    }
    private void detachSession() {
        cancelPendingBackgroundHibernate();
        hostTaskWatcher.clear();
        mouseRoute.release();
        monitorMode.release();
        if (session != null && sessionDeath != null) session.unlinkToDeath(sessionDeath, 0);
        liveEngine.resetImePreference();
        liveEngine.setPlayerSession(null);
        liveEngine.setScreenOnListener(null);
        session = null;
        sessionDeath = null;
        if (trackpadGuard != null) trackpadGuard.release();
    }
    private void cancelPendingBackgroundHibernate() {
        java.util.concurrent.ScheduledFuture<?> pending = pendingHibernateFuture;
        pendingHibernateFuture = null;
        if (pending != null) pending.cancel(false);
    }
    private void scheduleBackgroundHibernateIfEligible(IBinder expectedSession) {
        cancelPendingBackgroundHibernate();
        if (expectedSession == null
                || !StageReclaimPolicy.shouldScheduleBackgroundHibernate(
                        Build.VERSION.SDK_INT,
                        liveEngine.isExternalStage(),
                        liveEngine.isStagePresented(),
                        liveEngine.hasLiveDisplays())) {
            return;
        }
        long expectedEpoch = liveEngine.hibernateEpoch();
        pendingHibernateFuture = hostTaskCleanupExecutor.schedule(
                () -> runDelayedBackgroundHibernate(expectedSession, expectedEpoch),
                StageReclaimPolicy.BACKGROUND_HIBERNATE_DELAY_MS,
                TimeUnit.MILLISECONDS);
    }
    private void runDelayedBackgroundHibernate(IBinder expectedSession, long expectedEpoch) {
        try {
            synchronized (this) {
                surfaceHandoff.awaitIdle();
                if (session != expectedSession || session == null) return;
                liveEngine.hibernateBackgroundDisplays(expectedEpoch);
            }
        } catch (Throwable error) {
            android.util.Log.w("WorkbenchLive", "Delayed background display hibernation failed", error);
        }
    }
    private void onHostTaskBound(int hostTask) {
        IBinder active = session;
        if (active != null && hostTask >= 0 && hostTaskWatcher.watch(active, hostTask)) {
            schedulePostRegisterHostCheck(active, hostTask);
        }
    }
    private void syncHostTaskWatcher() {
        IBinder active = session;
        int hostTask = liveEngine.hostTaskId();
        if (active != null && hostTask >= 0) {
            if (hostTaskWatcher.watch(active, hostTask)) {
                schedulePostRegisterHostCheck(active, hostTask);
            }
        } else {
            hostTaskWatcher.clear();
        }
    }
    private void schedulePostRegisterHostCheck(IBinder expectedSession, int expectedHostTaskId) {
        hostTaskCleanupExecutor.execute(() -> handleRemovedHostTask(expectedSession, expectedHostTaskId, 0, false));
    }
    private void scheduleHostTaskRemovedCleanup(Object expectedSession, int expectedHostTaskId) {
        if (!(expectedSession instanceof IBinder token)) return;
        hostTaskCleanupExecutor.execute(() -> handleRemovedHostTask(token, expectedHostTaskId, 0, true));
    }
    private void handleRemovedHostTask(IBinder expectedSession, int expectedHostTaskId, int attempt,
                                       boolean fromRemovalEvent) {
        try {
            int maxRetries = LiveStageCleanup.HOST_REMOVAL_RETRY_DELAYS_MS.length;
            LiveStageCleanup.HostTaskCleanupOutcome outcome;
            synchronized (this) {
                surfaceHandoff.awaitIdle();
                outcome = LiveStageCleanup.handleHostTaskRemoved(
                        expectedSession,
                        expectedHostTaskId,
                        attempt,
                        maxRetries,
                        fromRemovalEvent,
                        new LiveStageCleanup.HostTaskCleanupBackend() {
                            @Override public boolean matchesSessionAndHost(Object token, int hostTaskId) {
                                return session == token && liveEngine.hostTaskId() == hostTaskId;
                            }
                            @Override public LiveStageCleanup.HostTaskCheck checkHostTaskPresence(int hostTaskId) {
                                return liveEngine.checkHostTaskPresence(hostTaskId);
                            }
                            @Override public void cleanupTerminalForRemovedHost() {
                                android.util.Log.i("WorkbenchLive",
                                        (fromRemovalEvent ? "HOST_TASK_REMOVED_CLEANUP" : "HOST_TASK_POST_REGISTER_CLEANUP")
                                                + " task=" + expectedHostTaskId
                                                + " windows=" + liveEngine.windowCount());
                                cleanupLocal();
                            }
                        });
            }
            if (outcome == LiveStageCleanup.HostTaskCleanupOutcome.RETRY_LATER
                    && attempt < LiveStageCleanup.HOST_REMOVAL_RETRY_DELAYS_MS.length) {
                long delayMs = LiveStageCleanup.HOST_REMOVAL_RETRY_DELAYS_MS[attempt];
                hostTaskCleanupExecutor.schedule(
                        () -> handleRemovedHostTask(expectedSession, expectedHostTaskId, attempt + 1, fromRemovalEvent),
                        delayMs, TimeUnit.MILLISECONDS);
            } else if (outcome == LiveStageCleanup.HostTaskCleanupOutcome.ABORTED_UNVERIFIABLE
                    || (fromRemovalEvent && outcome == LiveStageCleanup.HostTaskCleanupOutcome.ABORTED_PRESENT)) {
                android.util.Log.w("WorkbenchLive",
                        (fromRemovalEvent ? "HOST_TASK_REMOVED_ABORTED" : "HOST_TASK_POST_REGISTER_ABORTED")
                                + " task=" + expectedHostTaskId + " outcome=" + outcome);
            }
        } catch (Throwable error) {
            android.util.Log.w("WorkbenchLive",
                    "Host task removal cleanup failed task=" + expectedHostTaskId, error);
        }
    }
    private void attachSession(IBinder token) throws RemoteException {
        surfaceHandoff.awaitIdle();
        if (token == null) throw new SecurityException("Missing stage session");
        if (token == session || token.equals(session)) return;
        LiveStageCleanup.prepareSessionSwitch(cleanupBackend);
        IBinder.DeathRecipient death = () -> {
            synchronized (WorkbenchService.this) {
                surfaceHandoff.awaitIdle();
                if (session == token) cleanupLocal();
            }
        };
        token.linkToDeath(death, 0);
        sessionDeath = death;
        session = token;
        IStageSession client = IStageSession.Stub.asInterface(token);
        liveEngine.setPlayerSession(client);
        liveEngine.setScreenOnListener(displays -> {
            try {
                client.onScreenOnRequests(displays);
            } catch (RemoteException | RuntimeException ignored) {
                // A dead client is already handled by the session death recipient.
            }
        });
    }

    boolean ownsSession(IBinder token) {
        checkCaller();
        return token != null && token.equals(session) && token.isBinderAlive();
    }

    private void checkCaller() {
        if (Binder.getCallingUid() != ownerUid) {
            throw new SecurityException("Only the Workbench application may call this service.");
        }
    }

    // For synchronized window/session mutations. A caller may have lost its session
    // while another display producer was detaching, so verify the token after this.
    private void checkWindowCaller() {
        checkCaller();
        surfaceHandoff.awaitIdle();
    }

    private void gestureOwnerDied(DesktopGestureMonitor dead) {
        synchronized (gestureLock) {
            // The previous process can die after a replacement has already registered.
            if (gestures == dead) gestures = null;
        }
    }

    @Override public String takeGestureEntry(String ticket, IBinder owner) {
        checkCaller();
        synchronized (gestureLock) {
            return gestures == null ? null : gestures.takeEntry(ticket, owner);
        }
    }

    // Reject legacy edge-hold requests without leaving the previous listener active.
    @Override public boolean configureDesktopGestures(boolean three, boolean edge, IBinder owner) {
        if (edge) {
            setDesktopEntryGestures(false, false, false, owner);
            return false;
        }
        return setDesktopEntryGestures(three, false, false, owner);
    }

    @Override public boolean setDesktopEntryGestures(boolean three, boolean corner, boolean pinch, IBinder owner) {
        checkCaller();
        return setEntryGestures(DesktopGestures.of(three, corner, pinch), owner);
    }

    @Override public boolean setGlobalCornerGesture(boolean three, boolean pinch, IBinder owner) {
        checkCaller();
        return setEntryGestures(DesktopGestures.of(three, Scope.GLOBAL, Scope.from(pinch, false)), owner);
    }

    @Override public boolean setGlobalPinchGesture(boolean three, boolean corner, boolean globalCorner, IBinder owner) {
        checkCaller();
        if (globalCorner && !corner) return false;
        return setEntryGestures(DesktopGestures.of(three, Scope.from(corner, globalCorner), Scope.GLOBAL), owner);
    }

    private boolean setEntryGestures(DesktopGestures mode, IBinder owner) {
        if (gestureContext == null || ownerUid >= 100000 || Build.VERSION.SDK_INT < 33
                || android.os.Process.myUid() != 2000 || !android.os.Process.is64Bit()) return false;
        long identity = Binder.clearCallingIdentity();
        try {
            synchronized (gestureLock) {
                if (gestures != null) gestures.close();
                gestures = null;
                if (mode == DesktopGestures.OFF) return true;
                if (owner == null) return false;
                try {
                    gestures = new DesktopGestureMonitor(gestureContext, owner, mode,
                            this::gestureOwnerDied, this::tryHotReturnFromPhysicalDisplay);
                    gestures.start();
                    return true;
                } catch (Exception | LinkageError error) {
                    if (gestures != null) gestures.close();
                    gestures = null;
                    android.util.Log.w("WorkbenchLive", "Desktop gestures unavailable", error);
                    return false;
                }
            }
        } finally { Binder.restoreCallingIdentity(identity); }
    }

    private synchronized DesktopGestureMonitor.HotReturnResult tryHotReturnFromPhysicalDisplay(
            CornerEntryPolicy.Target target) {
        surfaceHandoff.awaitIdle();
        if (target == null || target.desktop() || session == null) {
            return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
        }
        return liveEngine.tryHotReturnFromPhysicalDisplay(target.taskId(), target.packageName());
    }

    @Override public synchronized Bundle recentApplications(){
        checkCaller();long identity=Binder.clearCallingIdentity();
        try{return recentTasks.applications();}finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle runningBackgroundApps(){
        checkCaller();long identity=Binder.clearCallingIdentity();
        try{return recentTasks.runningBackgroundApps(cloneApps);}finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle cloneApplications(){
        checkCaller();long identity=Binder.clearCallingIdentity();
        try{return cloneApps.applications();}finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle openLiveWindow(String component, android.view.Surface surface,
            int width, int height, int density, int hostTask, IBinder token) throws RemoteException {
        checkCaller();
        cancelPendingBackgroundHibernate();
        attachSession(token);
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.open(component, surface, width, height, density, hostTask); }
        finally { syncHostTaskWatcher(); Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle openLiveInstance(String windowId,String component,android.view.Surface surface,int width,int height,int density,int hostTask,IBinder token)throws RemoteException{
        checkCaller();cancelPendingBackgroundHibernate();attachSession(token);long identity=Binder.clearCallingIdentity();
        try{return liveEngine.openInstance(windowId,component,surface,width,height,density,hostTask);}finally{syncHostTaskWatcher();Binder.restoreCallingIdentity(identity);}
    }
    @Override public synchronized Bundle openLiveInstanceWithBuffer(String windowId,String component,android.view.Surface surface,int width,int height,int density,int hostTask,int bufferEdge,IBinder token)throws RemoteException{
        checkCaller();cancelPendingBackgroundHibernate();attachSession(token);long identity=Binder.clearCallingIdentity();
        try{return liveEngine.openInstance(windowId,component,surface,width,height,density,hostTask,bufferEdge);}finally{syncHostTaskWatcher();Binder.restoreCallingIdentity(identity);}
    }
    @Override public synchronized Bundle openLiveInstanceForUser(String windowId,String component,int userId,android.view.Surface surface,int width,int height,int density,int hostTask,int bufferEdge,IBinder token)throws RemoteException{
        checkCaller();cancelPendingBackgroundHibernate();attachSession(token);long identity=Binder.clearCallingIdentity();
        try{return liveEngine.openInstance(windowId,component,surface,width,height,density,hostTask,bufferEdge,userId);}finally{syncHostTaskWatcher();Binder.restoreCallingIdentity(identity);}
    }
    @Override public synchronized Bundle openLiveInstanceConfigured(String windowId,String component,int userId,android.view.Surface surface,int width,int height,int density,int hostTask,int bufferEdge,boolean ignoreSizeRestrictions,IBinder token)throws RemoteException{
        return openLiveInstanceForOutput(windowId,component,userId,surface,width,height,density,hostTask,bufferEdge,ignoreSizeRestrictions,0f,token);
    }
    @Override public synchronized Bundle openLiveInstanceForOutput(String windowId,String component,int userId,android.view.Surface surface,
            int width,int height,int density,int hostTask,int bufferEdge,boolean ignoreSizeRestrictions,float outputHz,IBinder token)throws RemoteException{
        checkCaller();cancelPendingBackgroundHibernate();attachSession(token);long identity=Binder.clearCallingIdentity();
        try{return liveEngine.openInstance(windowId,component,surface,width,height,density,hostTask,bufferEdge,userId,ignoreSizeRestrictions,outputHz);}
        finally{syncHostTaskWatcher();Binder.restoreCallingIdentity(identity);}
    }
    @Override public synchronized boolean refreshLiveSurface(int displayId,String windowId,android.view.Surface surface,IBinder token){
        boolean adopted=false;
        try{
            checkWindowCaller();
            if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
            long identity=Binder.clearCallingIdentity();
            try{adopted=liveEngine.refreshSurface(displayId,windowId,surface);return adopted;}
            finally{Binder.restoreCallingIdentity(identity);}
        }finally{if(!adopted&&surface!=null)surface.release();}
    }
    @Override public synchronized Bundle rebindInstanceSurface(String windowId,android.view.Surface surface,IBinder token){
        checkWindowCaller();if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        cancelPendingBackgroundHibernate();
        long identity=Binder.clearCallingIdentity();try{return liveEngine.rebind(windowId,surface);}finally{Binder.restoreCallingIdentity(identity);}
    }
    @Override public void liveTouch(int displayId, android.view.MotionEvent event, IBinder token) {
        checkCaller();
        if (event == null) return;
        if (token == null || !token.equals(session)) { event.recycle(); return; }
        int action = event.getActionMasked();
        int pointerCount = event.getPointerCount();
        int coalesceGroup = LiveTouchQueue.COALESCE_NONE;
        int maxQueued = 0;
        if (action == android.view.MotionEvent.ACTION_MOVE) {
            boolean stylus = isStylusMotionEvent(event, pointerCount);
            coalesceGroup = stylus ? LiveTouchQueue.COALESCE_STYLUS_MOVE : LiveTouchQueue.COALESCE_MOVE;
            maxQueued = stylus ? LiveTouchQueue.STYLUS_MAX_QUEUED_MOVES : LiveTouchQueue.DEFAULT_MAX_QUEUED_MOVES;
        } else if (action == android.view.MotionEvent.ACTION_HOVER_MOVE) {
            coalesceGroup = LiveTouchQueue.COALESCE_HOVER_MOVE;
            maxQueued = LiveTouchQueue.HOVER_MAX_QUEUED_MOVES;
        }
        LiveTouchQueue.Item dropped = inputQueue.enqueue(
                action == android.view.MotionEvent.ACTION_HOVER_ENTER && pointerCount == 1
                        && event.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_MOUSE
                ? new LiveTouchQueue.HoverEnter(displayId, event.getDeviceId(), event.getDownTime(), event, token)
                : LiveTouchQueue.Item.touch(displayId, coalesceGroup, maxQueued, pointerCount, event, token));
        if (dropped != null && dropped.payload instanceof android.view.MotionEvent droppedEvent) {
            droppedEvent.recycle();
        }
    }

    @Override public void liveLinkedTouch(int displayId, int peer, int slop, android.view.MotionEvent event, IBinder token) {
        livePairedTouch(displayId, peer, slop, true, false, event, token);
    }

    @Override public void livePairedTouch(int displayId, int peer, int slop, boolean scroll,
            boolean tapCandidate, android.view.MotionEvent event, IBinder token) {
        checkCaller();
        if (event == null) return;
        if (token == null || !token.equals(session)) { event.recycle(); return; }
        LiveTouchQueue.Item dropped = inputQueue.enqueue(new LiveTouchQueue.LinkedTouch(displayId, peer, slop,
                scroll, tapCandidate,
                event.getActionMasked() == android.view.MotionEvent.ACTION_MOVE, event.getPointerCount(), event, token));
        if (dropped != null && dropped.payload instanceof android.view.MotionEvent old) old.recycle();
    }

    private static boolean isStylusMotionEvent(android.view.MotionEvent event, int pointerCount) {
        int source = event.getSource();
        for (int i = 0; i < pointerCount; i++) {
            if (StylusInputPolicy.isStylusPointer(event.getToolType(i), source)) return true;
        }
        return false;
    }
    @Override public Bundle liveInputStatus(IBinder token) throws RemoteException {
        checkCaller();
        if (token == null || !token.equals(session)) {
            synchronized (this) { attachSession(token); }
        }
        long identity=Binder.clearCallingIdentity();
        try{
            Bundle status=liveEngine.inputStatus();
            status.putInt(CanvasSize.SERVICE_MAX_EDGE,CanvasSize.UHD_EDGE);
            status.putBoolean(LIVE_SURFACE_REFRESH,true);
            return status;
        }finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public void liveKeyEvent(int displayId,android.view.KeyEvent event,IBinder token){
        checkCaller();
        if (event == null || token == null || !token.equals(session)) return;
        inputQueue.enqueue(LiveTouchQueue.Item.key(displayId, event, token));
    }
    @Override public void liveKey(int displayId, int keyCode, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return;
        long identity = Binder.clearCallingIdentity();
        try { liveEngine.key(displayId, keyCode); }
        finally { Binder.restoreCallingIdentity(identity); }
    }
    @Override public Bundle backLiveWindow(int displayId,IBinder token){
        checkCaller();if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();try{Bundle result=new Bundle();result.putBoolean("success",liveEngine.key(displayId,android.view.KeyEvent.KEYCODE_BACK));result.putAll(liveEngine.inputStatus());return result;}
        finally{Binder.restoreCallingIdentity(identity);}
    }
    @Override public void focusLiveWindow(int displayId, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return;
        inputQueue.enqueue(LiveTouchQueue.Item.focus(displayId, token));
    }

    @Override public synchronized boolean recoverLiveWindowFrame(int displayId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) return false;
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.recoverFirstFrame(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized String closeLiveStage(IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) return "会话已结束";
        cancelPendingBackgroundHibernate();
        long identity = Binder.clearCallingIdentity();
        try {
            if (trackpadGuard != null) trackpadGuard.release();
            return LiveStageCleanup.closeSession(cleanupBackend);
        }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle liveStageWindows(IBinder token) {
        checkWindowCaller();
        Bundle result = new Bundle();
        boolean owned = token != null && token.equals(session);
        result.putBoolean("sessionActive", owned);
        result.putBoolean("linkedScroll", owned);
        if (!owned) {
            result.putStringArray("windowIds", new String[0]);
            result.putIntArray("displayIds", new int[0]);
            return result;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            result.putBoolean("linkedTap", liveEngine.canCheckKeyboardVisibility());
            result.putAll(liveEngine.liveWindowsSnapshot());
            return result;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public int[] liveSliceBounds(int displayId, String windowId, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            int[] bounds = liveEngine.sliceBounds(displayId, windowId);
            return token.equals(session) ? bounds : null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public boolean canGrabLiveContent(int displayId, String windowId, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return false;
        long identity = Binder.clearCallingIdentity();
        try {
            return liveEngine.canGrabContent(displayId, windowId) && token.equals(session);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public Bundle inspectLiveContent(int displayId, String windowId, int x, int y, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return new Bundle();
        long identity = Binder.clearCallingIdentity();
        try {
            Bundle inspected = liveEngine.inspectContent(displayId, windowId, x, y);
            inspected.putBoolean(LiveContentInspector.KEY_GRAB_CHECK, true);
            return token.equals(session) ? inspected : new Bundle();
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public android.view.SurfaceControl mirrorLiveDisplay(int displayId, float cornerRadiusPx, IBinder token) {
        checkCaller();
        if (token == null || !token.equals(session)) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            return liveEngine.mirrorDisplay(displayId, cornerRadiusPx);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public Bundle liveMemory(IBinder token) {
        checkCaller();
        if (token == null || (session != null && !token.equals(session))) return new Bundle();
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.memory(); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle resizeLiveStage(int width,int height,int density,IBinder token) {
        checkWindowCaller();
        if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();
        try{return liveEngine.resize(width,height,density);}
        finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle rebindLiveSurface(String component,android.view.Surface surface,IBinder token){
        checkWindowCaller();
        if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();
        try{return liveEngine.rebind(component,surface);}
        finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle resizeLiveWindow(int displayId,int width,int height,int density,IBinder token){
        return resizeLiveWindow(displayId,width,height,density,token,false);
    }
    @Override public synchronized Bundle resizeLiveWindowForFullscreen(int displayId,int width,int height,int density,IBinder token){
        return resizeLiveWindow(displayId,width,height,density,token,true);
    }
    private Bundle resizeLiveWindow(int displayId,int width,int height,int density,IBinder token,boolean fullscreen){
        checkWindowCaller();if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();try{return liveEngine.resizeOne(displayId,width,height,density,fullscreen);}finally{Binder.restoreCallingIdentity(identity);}
    }
    @Override public synchronized Bundle reconfigureLiveWindow(int displayId,int width,int height,int density,boolean fullscreen,boolean ignoreSizeRestrictions,IBinder token){
        checkWindowCaller();if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();try{return liveEngine.reconfigureOne(displayId,width,height,density,fullscreen,ignoreSizeRestrictions,surfaceHandoff);}finally{Binder.restoreCallingIdentity(identity);}
    }
    @Override public Bundle liveActivityLayout(int displayId, IBinder token) {
        return liveActivityLayout(displayId, token, false, 0L, 0L);
    }
    @Override public Bundle liveActivityLayoutForPhoneIme(int displayId, long tapElapsedMs, long tapWallMs, IBinder token) {
        return liveActivityLayout(displayId, token, true, tapElapsedMs, tapWallMs);
    }
    private Bundle liveActivityLayout(int displayId, IBinder token, boolean afterTap, long tapElapsedMs, long tapWallMs) {
        checkCaller();
        if (token == null || !token.equals(session)) return new Bundle();
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.activityLayout(displayId, afterTap, tapElapsedMs, tapWallMs); }
        finally { Binder.restoreCallingIdentity(identity); }
    }
    @Override public synchronized boolean restoreLivePictureInPicture(int displayId, String windowId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) return false;
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.restorePictureInPicture(displayId, windowId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }
    @Override public synchronized boolean returnLiveWindow(int displayId, String windowId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) return false;
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.returnWindow(displayId, windowId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized String closeLiveWindow(int displayId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) return "会话已结束";
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.remove(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle releaseEmptyLiveWindow(int displayId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) throw new SecurityException("工作台会话已结束");
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.releaseEmpty(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle openLiveWindowOnPhysicalDisplay(int displayId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) throw new SecurityException("工作台会话已结束");
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.openOnPhysicalDisplay(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle setLiveWindowsActive(int[] displayIds,boolean active,IBinder token){
        checkCaller();
        int[] targets=displayIds==null?null:displayIds.clone();
        surfaceHandoff.awaitIdle(targets);
        if(token==null||!token.equals(session))throw new SecurityException("工作台会话已结束");
        long identity=Binder.clearCallingIdentity();
        try{return liveEngine.setLiveWindowsActive(targets,active);}
        finally{Binder.restoreCallingIdentity(identity);}
    }

    @Override public synchronized Bundle recoverPausedLiveWindow(int displayId, String windowId, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) throw new SecurityException("工作台会话已结束");
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.recoverPausedTask(displayId, windowId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle dispatchLiveShare(int displayId, String packageName, int userId,
            String action, String mimeType, String text, String[] uris, IBinder token) {
        return dispatchLiveShareTarget(displayId, packageName, null, userId, action, mimeType, text, uris, token);
    }

    @Override public synchronized Bundle dispatchLiveShareTarget(int displayId, String packageName,
            String activityClass, int userId, String action, String mimeType, String text,
            String[] uris, IBinder token) {
        checkWindowCaller();
        if (token == null || !token.equals(session)) throw new SecurityException("工作台会话已结束");
        // Session and display release use this monitor. The launch itself never holds
        // the engine monitor used by live touch/key input.
        long identity = Binder.clearCallingIdentity();
        try {
            return liveEngine.dispatchShareTarget(displayId, packageName, activityClass, userId,
                    action, mimeType, text, uris == null ? null : uris.clone());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized void routeExternalMouse(int displayId, IBinder token) {
        if (!ownsSession(token) || ownerUid >= 100000) return;
        if (displayId == 0) { mouseRoute.release(); return; }
        if (!liveEngine.canRequestExternalMode()) return;
        long identity = Binder.clearCallingIdentity();
        try { mouseRoute.start(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized boolean temporaryExternalMode(int displayId, int modeId,
            int width, int height, float hz, IBinder token) {
        if (!ownsSession(token) || (modeId != 0 && !liveEngine.canRequestExternalMode())) return false;
        long identity = Binder.clearCallingIdentity();
        try { return monitorMode.request(displayId, modeId, width, height, hz); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized boolean staleWindowIme(int displayId, IBinder token) {
        if (!ownsSession(token) || displayId <= 0) return false;
        long identity = Binder.clearCallingIdentity();
        try { return liveEngine.staleWindowIme(displayId); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public int setLiveImeOnPhone(boolean enabled, IBinder token) throws RemoteException {
        return setLiveImeRoute(enabled, enabled, token) & ~LiveImePolicy.ROUTE_SUPPORTED;
    }

    @Override public synchronized int setLiveImeRoute(boolean extended, boolean enabled, IBinder token)
            throws RemoteException {
        checkWindowCaller();
        if (token == null || (session != null && !token.equals(session)))
            throw new SecurityException("工作台会话已结束");
        // A saved combination may start a fresh session on an already extended stage.
        if (extended) cancelPendingBackgroundHibernate();
        else mouseRoute.release();
        if (session == null) {
            if (!extended) return LiveImePolicy.ROUTE_SUPPORTED;
            if (liveEngine.hasWindows()) throw new SecurityException("工作台会话已结束");
            attachSession(token);
        }
        long identity = Binder.clearCallingIdentity();
        try { return LiveImePolicy.ROUTE_SUPPORTED | liveEngine.setImeRoute(extended, extended && enabled); }
        finally { Binder.restoreCallingIdentity(identity); }
    }

    @Override public synchronized Bundle setLiveStagePresented(boolean presented, IBinder token) {
        checkWindowCaller();
        if (token == null || (session != null && !token.equals(session)))
            throw new SecurityException("工作台会话已结束");
        cancelPendingBackgroundHibernate();
        if (!presented && trackpadGuard != null) trackpadGuard.release();
        if (!presented) { mouseRoute.release(); monitorMode.release(); }
        if (session == null) {
            Bundle result = new Bundle();
            result.putBoolean("success", true);
            result.putIntArray("failedDisplays", new int[0]);
            return result;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            return liveEngine.setStagePresented(presented);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized Bundle reconcileLiveStage(boolean snapshotOnly, IBinder token) {
        checkWindowCaller();
        if (token == null || (session != null && !token.equals(session)))
            throw new SecurityException("工作台会话已结束");
        cancelPendingBackgroundHibernate();
        if (session == null) {
            Bundle result = new Bundle();
            result.putBoolean("success", true);
            result.putIntArray("reclaimedDisplays", new int[0]);
            result.putIntArray("failedDisplays", new int[0]);
            return result;
        }
        long identity = Binder.clearCallingIdentity();
        try {
            Bundle result = liveEngine.reconcileStage(snapshotOnly);
            if (snapshotOnly) scheduleBackgroundHibernateIfEligible(session);
            return result;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override public synchronized Bundle switchStage(String[] components, int index, int[] bounds,
                                                      int hostTask, IBinder token, boolean stableSwitching) throws RemoteException {
        checkCaller();
        if (stageEngine == null) {
            Bundle result = new Bundle();
            result.putBoolean("success", false);
            result.putString("detail", LIVE_ONLY);
            return result;
        }
        attachSession(token);
        return stageEngine.switchTo(components, index, bounds, hostTask, stableSwitching);
    }

    @Override public synchronized String endStage(int hostTask, boolean returnToHost) {
        checkWindowCaller();
        if (stageEngine == null) return LIVE_ONLY;
        String result = stageEngine.end(hostTask, returnToHost);
        detachSession();
        return result;
    }

    @Override
    public synchronized String diagnostics() {
        checkCaller();
        StringBuilder out = new StringBuilder();
        out.append("设备：").append(Build.MANUFACTURER).append(" / ").append(Build.MODEL)
                .append("\nAndroid ").append(Build.VERSION.RELEASE)
                .append(" · API ").append(Build.VERSION.SDK_INT)
                .append("\n服务 UID：").append(android.os.Process.myUid())
                .append("\n\n本次仅查询，没有修改系统设置。\n");
        out.append("当前窗口后端：独立虚拟显示器 → 本地 Surface。\n")
                .append("主次切换只移动画面，不改变应用分辨率，不修改系统动画倍率。\n");
        append(out, "系统声明的副屏 Activity 能力", run("/system/bin/pm", "has-feature",
                "android.software.activities_on_secondary_displays"));
        append(out, "屏幕尺寸", run("/system/bin/wm", "size"));
        append(out, "屏幕密度", run("/system/bin/wm", "density"));
        out.append("\n兼容性以应用实际进入窗口、触控和输入法正常为准。")
                .append("不需要开启自由窗口或强制调整大小；不支持的应用会提示移除。\n");
        return out.toString();
    }

    @Override
    public synchronized String launch(String[] components, int[] bounds) {
        checkWindowCaller();
        if (stageEngine == null) return LIVE_ONLY;
        String invalid = validate(components, bounds);
        if (invalid != null) return "未执行：" + invalid;
        // Copy caller-owned data even for in-process tests.
        String[] targets = components.clone();
        int[] rectangles = bounds.clone();
        StringBuilder out = new StringBuilder("已请求系统以自由窗口打开应用。以下为系统回报，画面仍需实机确认。\n");
        CommandResult currentUser = run("/system/bin/am", "get-current-user");
        int user = parseNonnegativeInt(currentUser.output.trim());
        if (!currentUser.ok() || user < 0) {
            return "未执行：无法确定当前 Android 用户，避免操作到其他用户的任务。\n"
                    + currentUser.describe();
        }
        List<Placement> placements = new ArrayList<>();
        long deadline = SystemClock.elapsedRealtime() + 65000;
        for (int i = 0; i < targets.length; i++) {
            if (SystemClock.elapsedRealtime() > deadline) {
                out.append("\n已停止：本次操作超过时间预算，剩余应用未启动。\n");
                break;
            }
            String target = targets[i];
            int[] requested = Arrays.copyOfRange(rectangles, i * 4, i * 4 + 4);
            out.append("\n").append(i + 1).append(". ").append(target).append("\n");
            CommandResult started = run("/system/bin/am", "start", "-W", "--user",
                    Integer.toString(user), "--display", "0", "--windowingMode", "5",
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                    "-n", target, "-f", "0x10000000");
            out.append("启动：").append(started.describe()).append("\n");
            if (!started.ok()) continue;

            TaskRecord task = awaitSettledTask(target, user);
            if (task == null) {
                out.append("启动后未能稳定、唯一地识别当前用户的目标任务；没有调整其他任务。窗口模式未验证。\n");
                continue;
            }
            if (!normalize(target).equals(task.component)) {
                out.append("启动页已跳转，匹配到当前用户唯一的同包任务：")
                        .append(task.component).append("\n");
            }
            if (!task.freeform && isHonor()) {
                out.append("荣耀窗口适配：")
                        .append(TaskTransactionBridge.requestFreeform(task, user)).append("\n");
                TaskRecord converted = awaitSettledTask(target, user);
                if (converted == null || converted.id != task.id) {
                    out.append("转换后任务已变化或无法核验；跳过布局。\n");
                    continue;
                }
                task = converted;
            }
            if (!task.freeform) {
                out.append("系统未报告该任务处于 freeform；跳过调整。可能被厂商策略改为全屏或其他模式。\n");
                continue;
            }
            CommandResult resized = run("/system/bin/am", "task", "resize",
                    Integer.toString(task.id), Integer.toString(requested[0]),
                    Integer.toString(requested[1]), Integer.toString(requested[2]),
                    Integer.toString(requested[3]));
            out.append("布局请求：").append(resized.describe()).append("\n");
            placements.add(new Placement(target, task.component, task.id, requested));
        }
        // Verify after launching every app: a later launch may have hidden an earlier window.
        if (!placements.isEmpty()) {
            SystemClock.sleep(450); // Let OEM window transitions finish before reporting bounds.
            out.append("\n最终系统状态：\n");
            CommandResult finalList = run("/system/bin/am", "stack", "list");
            for (Placement placement : placements) {
                TaskRecord actual = finalList.ok()
                        ? findTask(finalList.output, placement.resolvedComponent, user) : null;
                out.append(placement.component).append("：");
                if (actual == null || actual.id != placement.taskId) {
                    out.append("任务状态无法验证。\n");
                } else if (!actual.freeform) {
                    out.append("已不在 freeform 模式。\n");
                } else {
                    out.append("系统报告 freeform，")
                            .append(actual.visible ? "所在任务组可见" : "所在任务组不可见或可见性未知")
                            .append("；");
                    if (actual.bounds != null && Arrays.equals(actual.bounds, placement.bounds)) {
                        out.append("坐标与请求一致");
                    } else if (actual.bounds != null) {
                        out.append("系统采用坐标 ").append(Arrays.toString(actual.bounds))
                                .append("，与请求不同");
                    } else {
                        out.append("坐标无法验证");
                    }
                    out.append("。\n");
                }
            }
        }
        out.append("\n该结果不保证窗口未被遮挡，也不代表 vivo 级工作台已实现。")
                .append("如仍全屏，请保留诊断结果；本应用不会自动更改开发者设置。\n");
        return out.toString();
    }

    private static boolean isHonor() {
        return "HONOR".equalsIgnoreCase(Build.MANUFACTURER);
    }

    static String validate(String[] components, int[] bounds) {
        if (components == null || components.length < 1 || components.length > 3) {
            return "一次只能启动 1–3 个应用。";
        }
        if (bounds == null || bounds.length != components.length * 4) return "窗口坐标数量不正确。";
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < components.length; i++) {
            String component = components[i];
            if (component == null || component.length() > 512 || !COMPONENT.matcher(component).matches()) {
                return "应用组件名称无效。";
            }
            String normalized = normalize(component);
            if (normalized == null || !seen.add(normalized)) return "应用组件无效或重复。";
            int l = bounds[i * 4], t = bounds[i * 4 + 1];
            int r = bounds[i * 4 + 2], b = bounds[i * 4 + 3];
            if (l < 0 || t < 0 || r > 20000 || b > 20000 || r <= l || b <= t
                    || r - l < 80 || b - t < 80) {
                return "窗口坐标超出允许范围，或窗口太小。";
            }
        }
        return null;
    }

    private static String normalize(String text) {
        ComponentName name = ComponentName.unflattenFromString(text);
        return name == null ? null : name.flattenToString();
    }

    /** am start -W can return before a launcher trampoline has opened its real task. */
    private static TaskRecord awaitSettledTask(String component, int user) {
        TaskRecord previous = null;
        int[] delays = {250, 400, 400};
        for (int delay : delays) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return null;
            }
            CommandResult listed = run("/system/bin/am", "stack", "list");
            TaskRecord current = listed.ok()
                    ? findTaskWithPackageFallback(listed.output, component, user) : null;
            if (current != null && previous != null && current.id == previous.id
                    && current.component.equals(previous.component)
                    && current.freeform == previous.freeform) {
                return current;
            }
            previous = current;
        }
        return null; // Do not resize a still-changing or ambiguous launch result.
    }

    /** Conservative parser of AOSP `am stack list`; unknown OEM formats fail closed. */
    static TaskRecord findTask(String dump, String component, int user) {
        String expected = normalize(component);
        TaskRecord found = null;
        for (TaskRecord task : parseTasks(dump, user)) {
            if (!task.component.equals(expected)) continue;
            if (found != null) return null;
            found = task;
        }
        return found;
    }

    static TaskRecord findTaskWithPackageFallback(String dump, String component, int user) {
        String expected = normalize(component);
        if (expected == null) return null;
        String packagePrefix = expected.substring(0, expected.indexOf('/') + 1);
        TaskRecord exact = null;
        TaskRecord samePackage = null;
        int exactCount = 0;
        int packageCount = 0;
        for (TaskRecord task : parseTasks(dump, user)) {
            if (task.component.equals(expected)) {
                exact = task;
                exactCount++;
            }
            if (task.component.startsWith(packagePrefix)) {
                samePackage = task;
                packageCount++;
            }
        }
        if (exactCount == 1) return exact;
        if (exactCount > 1) return null;
        // Launcher redirects may change the component. Only a unique same-package task is safe.
        return packageCount == 1 ? samePackage : null;
    }

    private static List<TaskRecord> parseTasks(String dump, int user) {
        List<TaskRecord> records = new ArrayList<>();
        if (dump.contains("[输出超过")) return records;
        int display = -1;
        boolean freeform = false;
        for (String line : dump.split("\\r?\\n")) {
            Matcher root = ROOT.matcher(line);
            if (root.matches()) {
                display = parseNonnegativeInt(root.group(2));
                freeform = false;
                continue;
            }
            if (line.trim().startsWith("configuration=")) {
                freeform = Pattern.compile("\\bmWindowingMode=freeform\\b").matcher(line).find();
                continue;
            }
            Matcher task = TASK.matcher(line);
            if (!task.matches() || display != 0) continue;
            String taskComponent = normalize(task.group(2));
            if (taskComponent == null) continue;
            Matcher taskUser = USER.matcher(task.group(3));
            if (!taskUser.find() || parseNonnegativeInt(taskUser.group(1)) != user) continue;
            int id = parseNonnegativeInt(task.group(1));
            if (id < 0) continue;
            int[] rect = null;
            Matcher coordinates = RECT.matcher(task.group(3));
            if (coordinates.find()) {
                try {
                    rect = new int[] {Integer.parseInt(coordinates.group(1)),
                            Integer.parseInt(coordinates.group(2)), Integer.parseInt(coordinates.group(3)),
                            Integer.parseInt(coordinates.group(4))};
                } catch (NumberFormatException ignored) { }
            }
            records.add(new TaskRecord(id, taskComponent, freeform,
                    Pattern.compile("\\bvisible=true\\b").matcher(task.group(3)).find(), rect));
        }
        return records;
    }

    private static int parseNonnegativeInt(String value) {
        try {
            int parsed = Integer.parseInt(value);
            return parsed >= 0 ? parsed : -1;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private static void append(StringBuilder out, String label, CommandResult result) {
        out.append("\n").append(label).append("：\n").append(result.describe()).append("\n");
    }

    /** Commands are defined internally; this method is not exposed through Binder. */
    static CommandResult run(String... args) {
        return runWithTimeout(COMMAND_TIMEOUT_SECONDS, args);
    }

    static CommandResult runWithTimeout(int timeoutSeconds, String... args) {
        return runWithTimeout(timeoutSeconds, OUTPUT_LIMIT, args);
    }

    static CommandResult runWithTimeout(int timeoutSeconds, int maxOutputBytes, String... args) {
        int effectiveTimeout = Math.max(1, timeoutSeconds);
        int effectiveLimit = Math.max(4096, maxOutputBytes);
        Process process = null;
        OutputCollector collector = null;
        Thread reader = null;
        try {
            process = new ProcessBuilder(args).redirectErrorStream(true).start();
            collector = new OutputCollector(process.getInputStream(), effectiveLimit);
            reader = new Thread(collector, "workbench-command-output");
            reader.setDaemon(true);
            reader.start();
            boolean completed = process.waitFor(effectiveTimeout, TimeUnit.SECONDS);
            if (!completed) process.destroyForcibly();
            reader.join(750);
            String output = collector.text();
            boolean truncated = collector.isTruncated();
            if (!completed) return new CommandResult(-1, output, "命令超时（" + effectiveTimeout + "秒），未确认执行结果", truncated);
            return new CommandResult(process.exitValue(), output, null, truncated);
        } catch (IOException exception) {
            return new CommandResult(-1, "", "命令无法执行：" + exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new CommandResult(-1, "", "操作已中断，未确认执行结果");
        } finally {
            if (process != null) {
                process.destroy();
                try { process.getInputStream().close(); } catch (IOException ignored) { }
                try { process.getOutputStream().close(); } catch (IOException ignored) { }
                try { process.getErrorStream().close(); } catch (IOException ignored) { }
            }
        }
    }

    @Override
    public void destroy() {
        checkCaller();
        stopLocal();
    }

    final void stopLocal() {
        long identity = Binder.clearCallingIdentity();
        try {
            synchronized (gestureLock) {
                if (gestures != null) gestures.close();
                gestures = null;
            }
            cleanupLocal();
        } finally {
            Binder.restoreCallingIdentity(identity);
            System.exit(0);
        }
    }

    static final class TaskRecord {
        final int id;
        final String component;
        final boolean freeform;
        final boolean visible;
        final int[] bounds;
        TaskRecord(int id, String component, boolean freeform, boolean visible, int[] bounds) {
            this.id = id;
            this.component = component;
            this.freeform = freeform;
            this.visible = visible;
            this.bounds = bounds;
        }
    }

    private static final class Placement {
        final String component;
        final String resolvedComponent;
        final int taskId;
        final int[] bounds;
        Placement(String component, String resolvedComponent, int taskId, int[] bounds) {
            this.component = component;
            this.resolvedComponent = resolvedComponent;
            this.taskId = taskId;
            this.bounds = bounds;
        }
    }

    static final class CommandResult {
        final int exit;
        final String output;
        final String error;
        final boolean truncated;
        CommandResult(int exit, String output, String error) {
            this(exit, output, error, false);
        }
        CommandResult(int exit, String output, String error, boolean truncated) {
            this.exit = exit;
            this.output = output;
            this.error = error;
            this.truncated = truncated;
        }
        boolean ok() {
            return exit == 0 && error == null && !output.contains("Error:")
                    && !output.contains("Exception") && !output.contains("Permission Denial");
        }
        String describe() {
            String message = output.trim();
            if (message.length() > 3000) message = message.substring(0, 3000) + "\n[已截断]";
            return (error == null ? "退出码 " + exit : error)
                    + (message.isEmpty() ? "（无文本输出）" : "\n" + message);
        }
    }

    private static final class OutputCollector implements Runnable {
        private final InputStream stream;
        private final int limitBytes;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private boolean truncated;
        OutputCollector(InputStream stream, int limitBytes) {
            this.stream = stream;
            this.limitBytes = limitBytes;
        }
        @Override public void run() {
            byte[] buffer = new byte[4096];
            try {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    synchronized (this) {
                        int keep = Math.min(read, limitBytes - bytes.size());
                        if (keep > 0) bytes.write(buffer, 0, keep);
                        if (keep < read) truncated = true;
                    }
                }
            } catch (IOException ignored) { }
        }
        synchronized boolean isTruncated() {
            return truncated;
        }
        synchronized String text() {
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8)
                    + (truncated ? "\n[输出超过上限，已截断]" : "");
        }
    }
}
