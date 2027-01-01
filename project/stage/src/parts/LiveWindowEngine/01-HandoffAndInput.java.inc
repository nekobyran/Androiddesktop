    private Bundle handoffCrossAppLaunch(int sourceDisplayId, Window snapshotWindow,
                                         String sourcePackage, List<LiveTaskCompat.Root> onDisplay,
                                         LiveTaskCompat tasks, ExternalTaskActivationPolicy.Decision expected,
                                         long expectedEpoch) throws Exception {
        synchronized (handoffLock) {
            final List<CrossAppLaunchPolicy.WindowSnapshot> windowSnapshots;
            synchronized (this) {
                Window current = windows.get(sourceDisplayId);
                if (current != snapshotWindow || !stagePresented || !current.active
                        || backgroundHandoffInFlight || handoffEpoch != expectedEpoch
                        || !current.availableForTaskReturn() || windows.size() <= 1
                        || !hasForeignRoot(current, sourcePackage, onDisplay)) {
                    return null;
                }
                windowSnapshots = snapshotWindows();
            }
            if (!hasReturnCandidate(sourceDisplayId, onDisplay, windowSnapshots)) return null;
            boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
            List<LiveTaskCompat.Root> allRoots = tasks.roots();
            CrossAppLaunchPolicy.HandoffPlan plan = CrossAppLaunchPolicy.findCrossAppHandoff(
                    sourceDisplayId, windowSnapshots, snapshotRoots(allRoots, true), requireToken);
            if (plan == null || (expected != null && !expected.matchesHandoff(plan))
                    || allRoots.stream().noneMatch(root -> isVisibleHost(root, host))) return null;
            CrossAppLaunchPolicy.WindowSnapshot destination =
                    CrossAppLaunchPolicy.findWindowByDisplay(windowSnapshots, plan.targetDisplayId);
            final Window target;
            final ComponentName targetComponent;
            final LiveCanvasArea targetArea;
            final int targetUser;
            final boolean needsRestoreFocus;
            synchronized (this) {
                target = windows.get(plan.targetDisplayId);
                if (!canReturnTask(sourceDisplayId, snapshotWindow, target, destination, expected, expectedEpoch))
                    return null;
                targetComponent = windowTaskComponent(target);
                if (targetComponent == null) return null;
                targetArea = target.area;
                targetUser = target.user;
                needsRestoreFocus = !plan.targetWasPaused && !target.inputTokens.isEmpty();
            }
            boolean keepVisible = !plan.targetWasPaused && targetArea == null
                    && requireToken && !LiveCanvasPolicy.lenovoY700Gen4OnApi36(
                            Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT)
                    && !LiveCanvasPolicy.needsTaskRevealTransition(
                            Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT);
            // A static replacement can publish its only frame during the move.
            long moveStarted = System.nanoTime();
            boolean moved;
            if (keepVisible) {
                moved = recentTasks.returnVisibleTask(tasks, targetComponent, plan.taskId, plan.taskToken,
                        plan.sourceDisplayId, plan.targetDisplayId, targetUser, plan.requireSoleEntry);
            } else {
                moved = recentTasks.returnToEmptyDisplay(targetComponent, plan, targetArea, targetUser);
            }
            if (!moved) return null;
            LiveTaskCompat.Root arrivedRoot = null;
            List<LiveTaskCompat.Root> targetRoots = tasks.rootsOnDisplay(plan.targetDisplayId);
            for (LiveTaskCompat.Root root : targetRoots) {
                if (root.id == plan.taskId && root.displayId == plan.targetDisplayId
                        && root.userId == targetUser
                        && root.baseActivity != null
                        && targetComponent.getPackageName().equals(root.baseActivity.getPackageName())
                        && (!requireToken || (plan.taskToken != null && plan.taskToken.equals(root.token)))) {
                    arrivedRoot = root;
                    break;
                }
            }
            if (arrivedRoot == null || handoffEpoch != expectedEpoch) return null;
            if (needsRestoreFocus && PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)
                    && plan.taskToken != null) {
                try { recentTasks.restoreFocusability(plan.taskToken); }
                catch (Exception | LinkageError ignored) {}
            }
            final String targetWindowId;
            final boolean resumedFromPause;
            LiveTaskCompat.Root tracked;
            synchronized (this) {
                if (!canReturnTask(sourceDisplayId, snapshotWindow, target, destination, expected, expectedEpoch))
                    return null;
                tracked = selectHandoffRoot(ownedRoot(target, targetRoots, true), arrivedRoot);
                if (tracked != null) rememberTask(target, tracked);
                // Match changeActive: wake the destination before its reveal transition.
                if (power != null) power.focus(plan.targetDisplayId);
                boolean paused = !target.active;
                if (paused) {
                    LiveWindowActivity.Result resumed = LiveWindowActivity.resumeAfterHandoff(
                            target, arrivedRoot.token,
                            new LiveTaskVisibility(null, targetRoots));
                    if (!resumed.success) Log.w("WorkbenchLive", "Cross-app resume failed: " + resumed.detail);
                }
                // If the relay vanished mid-transaction and compensation failed, leave
                // the rail paused so host selection retries with a fresh root snapshot.
                resumedFromPause = (paused || plan.targetWasPaused) && target.active;
                if (focusedDisplay == sourceDisplayId || focusedDisplay == plan.targetDisplayId) {
                    focusedDisplay = -1;
                    focusGeneration++;
                }
                targetWindowId = target.windowId;
            }
            syncWindowStatusBarInset(target, tracked);
            Bundle result = new Bundle();
            result.putBoolean("handoff", true);
            result.putString("handoffWindowId", targetWindowId);
            result.putInt("handoffDisplayId", plan.targetDisplayId);
            result.putBoolean("handoffResumed", resumedFromPause);
            result.putBoolean("handoffReplaced", plan.requireSoleEntry);
            result.putLong("handoffFrameAfterNanos", plan.requireSoleEntry ? moveStarted : System.nanoTime());
            Log.i("WorkbenchLive", "CROSS_APP_HANDOFF from=" + sourceDisplayId
                    + " to=" + plan.targetDisplayId + " window=" + targetWindowId
                    + " task=" + plan.taskId + " resumed=" + resumedFromPause + " visible=" + keepVisible);
            return result;
        }
    }

    // A same-package relay may finish immediately. Prefer the verified resident root,
    // falling back to the verified arrival when no resident can be identified.
    static LiveTaskCompat.Root selectHandoffRoot(LiveTaskCompat.Root owned, LiveTaskCompat.Root arrived) {
        return owned != null ? owned : arrived;
    }

    private void reclaimDisplacedTasksBeforeResume(int[] displayIds) {
        if (displayIds == null || displayIds.length == 0 || !stagePresented) return;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            List<CrossAppLaunchPolicy.WindowSnapshot> windowSnapshots = null;
            List<CrossAppLaunchPolicy.RootSnapshot> rootSnapshots = null;
            for (int displayId : displayIds) {
                Window window = windows.get(displayId);
                if (window == null || !window.surfaceAttached || window.restorePending) continue;
                if (!tasks.rootsOnDisplay(displayId).isEmpty()) continue;
                if (windowSnapshots == null) {
                    windowSnapshots = snapshotWindows();
                    rootSnapshots = snapshotRoots(tasks.roots(), true);
                }
                CrossAppLaunchPolicy.WindowSnapshot targetSnapshot = snapshotWindow(window);
                if (targetSnapshot == null) continue;
                boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
                CrossAppLaunchPolicy.RootSnapshot displaced = CrossAppLaunchPolicy.findDisplacedTask(
                        targetSnapshot, windowSnapshots, rootSnapshots, requireToken);
                if (displaced == null) continue;
                ComponentName component = windowTaskComponent(window);
                if (component == null) continue;
                boolean moved = displaced.displayId == 0
                        ? recentTasks.moveHiddenTaskToEmptyOwnedDisplay(component, displaced.taskId, displaced.token,
                                0, displayId, window.area, window.user)
                        : recentTasks.returnToEmptyDisplay(component, new CrossAppLaunchPolicy.HandoffPlan(targetSnapshot, displaced), window.area, window.user);
                if (!moved) continue;
                LiveTaskCompat.Root arrivedRoot = null;
                for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(displayId)) {
                    if (root.id == displaced.taskId && root.displayId == displayId
                            && root.userId == window.user
                            && root.baseActivity != null
                            && component.getPackageName().equals(root.baseActivity.getPackageName())
                            && (!requireToken || (displaced.token != null && displaced.token.equals(root.token)))) {
                        rememberTask(window, root);
                        arrivedRoot = root;
                        break;
                    }
                }
                if (arrivedRoot == null) continue;
                syncWindowStatusBarInset(window, arrivedRoot);
                if (PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT) && displaced.token != null) {
                    try { recentTasks.restoreFocusability(displaced.token); }
                    catch (Exception | LinkageError ignored) {}
                }
                Log.i("WorkbenchLive", "RECLAIM_DISPLACED_ON_RESUME from=" + displaced.displayId
                        + " to=" + displayId + " window=" + window.windowId + " task=" + displaced.taskId);
                rootSnapshots = snapshotRoots(tasks.roots(), true);
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to reclaim displaced task before resume", error);
        }
    }

    private List<CrossAppLaunchPolicy.WindowSnapshot> snapshotWindows() {
        List<CrossAppLaunchPolicy.WindowSnapshot> result = new ArrayList<>(windows.size());
        for (Window window : windows.values()) {
            CrossAppLaunchPolicy.WindowSnapshot snapshot = snapshotWindow(window);
            if (snapshot != null) result.add(snapshot);
        }
        return result;
    }

    // Called under the engine lock both before and after moving a displaced task.
    private boolean canReturnTask(int displayId, Window source, Window target,
                                  CrossAppLaunchPolicy.WindowSnapshot destination,
                                  ExternalTaskActivationPolicy.Decision expected, long epoch) {
        return handoffEpoch == epoch && stagePresented && !backgroundHandoffInFlight
                && windows.get(displayId) == source && source.active && source.availableForTaskReturn()
                && destination != null && target != null && windows.get(destination.displayId) == target
                && destination.windowId.equals(target.windowId) && target.availableForTaskReturn()
                && destination.userId == target.user && destination.active == target.active
                && destination.taskId == target.taskId && Objects.equals(destination.taskToken, target.taskToken)
                && (expected == null ? focusedDisplay < 0 || focusedDisplay == displayId
                        : focusedDisplay == displayId && source.user == target.user);
    }

    private static CrossAppLaunchPolicy.WindowSnapshot snapshotWindow(Window window) {
        if (window == null) return null;
        ComponentName component = ComponentName.unflattenFromString(window.component);
        if (component == null) return null;
        String taskPkg = windowTaskPackage(window);
        if (taskPkg == null) return null;
        boolean delegated = !taskPkg.equals(component.getPackageName());
        return new CrossAppLaunchPolicy.WindowSnapshot(
                window.windowId, window.displayId(), taskPkg,
                window.user, window.taskId, window.taskToken, window.active, window.additionalTarget != null,
                delegated ? null : component.getClassName());
    }

    private static List<CrossAppLaunchPolicy.RootSnapshot> snapshotRoots(List<LiveTaskCompat.Root> roots) {
        return snapshotRoots(roots, false);
    }

    private static List<CrossAppLaunchPolicy.RootSnapshot> snapshotRoots(
            List<LiveTaskCompat.Root> roots, boolean checkLauncher) {
        List<CrossAppLaunchPolicy.RootSnapshot> result = new ArrayList<>(roots.size());
        for (LiveTaskCompat.Root root : roots) {
            boolean isolated = false;
            try {
                isolated = CrossAppLaunchPolicy.isIsolatedOnDisplay(root.id, root.displayId, root.displayId,
                        root.userId, root.userId, root.activityType(), root.windowingMode(), root.children());
            } catch (ReflectiveOperationException ignored) {}
            result.add(new CrossAppLaunchPolicy.RootSnapshot(
                    root.id, root.displayId, root.userId, root.visible,
                    root.baseActivity == null ? null : root.baseActivity.getPackageName(),
                    root.topActivity == null ? null : root.topActivity.getPackageName(),
                    root.token, isolated, checkLauncher && isolated && root.displayId > 0 && root.visible
                            && root.baseActivity != null && LiveActivityLayout.isLauncherTask(root.taskInfo())
                            ? root.baseActivity.getClassName() : null,
                    checkLauncher && isolated && root.displayId > 0 && LiveActivityLayout.soleActivity(root)
                            ? root.baseActivity.getClassName() : null));
        }
        return result;
    }

    private long lastUnsupportedSourceLogAt;

    private static boolean hasStylusPointer(MotionEvent event, int pointerCount) {
        int source = event.getSource();
        for (int i = 0; i < pointerCount; i++) {
            if (StylusInputPolicy.isStylusPointer(event.getToolType(i), source)) return true;
        }
        return false;
    }

    synchronized boolean touch(int id, MotionEvent event) {
        return touch(id, event, null);
    }

    synchronized boolean touch(int id, MotionEvent event, LiveFocusPolicy.ImeHandoff handoff) {
        if (event == null) return false;
        Window window = windows.get(id);
        if (window == null) {
            touchTracker.forget(id);
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_OUTSIDE) return false;
        boolean activePresentable = canPresentInput(id) && window.active;
        int pointerCount = event.getPointerCount();
        boolean incomingStylus = false;
        if (activePresentable) {
            if (pointerCount <= 0 || pointerCount > LiveTouchTracker.MAX_POINTERS) return false;
            int source = event.getSource();
            if (source == 0) {
                source = InputDevice.SOURCE_TOUCHSCREEN;
                event.setSource(source);
            }
            if (!InputPolicy.allowedPointerSource(source)) {
                long now = SystemClock.uptimeMillis();
                if (now - lastUnsupportedSourceLogAt >= 2000L) {
                    lastUnsupportedSourceLogAt = now;
                    Log.w("WorkbenchLive", "Dropped unsupported pointer source=0x" + Integer.toHexString(source)
                            + " action=" + action + " display=" + id);
                }
                return false;
            }
            int normalizedSource = InputPolicy.normalizedPointerSource(source);
            if (normalizedSource != source) {
                event.setSource(normalizedSource);
            }
            if (action != MotionEvent.ACTION_HOVER_MOVE && action != MotionEvent.ACTION_HOVER_ENTER
                    && action != MotionEvent.ACTION_HOVER_EXIT) {
                incomingStylus = hasStylusPointer(event, pointerCount);
                if (touchTracker.ignoresTouch(id, incomingStylus, action, event.getEventTime())) return false;
            }
        }
        LiveTouchTracker.Action decision = touchTracker.decide(
                id, action, activePresentable, pointerCount,
                action == MotionEvent.ACTION_CANCEL ? event::getPointerId : null);
        if (decision == LiveTouchTracker.Action.IGNORE) return false;
        try {
            if (decision == LiveTouchTracker.Action.SYNTHESIZE_CANCEL_ONLY) {
                touchTracker.cancelActive(id, spec -> injectSynthesizedCancel(id, spec));
                return false;
            }
            if (decision == LiveTouchTracker.Action.SYNTHESIZE_CANCEL_THEN_INJECT) {
                // Keep tracked state if cancel is rejected; still probing DOWN avoids permanent
                // self-deadlock if InputDispatcher already cleared its state, while a genuinely
                // stuck pointer will also reject DOWN and preserve tracker state for retry.
                touchTracker.cancelActive(id, spec -> injectSynthesizedCancel(id, spec));
            }
            boolean implicitFocus = false;
            if (action == MotionEvent.ACTION_DOWN) {
                window.recordSelfMutation(SystemClock.uptimeMillis());
                if (focusedDisplay != id) {
                    implicitFocus = true;
                    focus(id, handoff);
                }
            }
            if (inject(id, event)) {
                if (implicitFocus && handoff != null && handoff.pending()) {
                    if (LiveFocusPolicy.ImeHandoff.isSupportedPointer(
                            pointerCount, event.getToolType(0), event.getButtonState())) {
                        handoff.rememberMouse(event.getToolType(0), event.getDeviceId());
                        handoff.recordImplicitDown(
                                id, event.getDownTime(), event.getX(), event.getY(), SystemClock.uptimeMillis());
                    } else {
                        handoff.clear();
                    }
                }
                if (LiveTouchTracker.isTrackedTransition(action)) {
                    touchTracker.recordInjected(id, action, motionEventReader(event));
                }
                // Hover, scroll and buttons must not prolong a missing pen UP.
                if (incomingStylus && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_DOWN
                        || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
                    touchTracker.noteStylusActivity(id, event.getEventTime());
                }
                if (action == MotionEvent.ACTION_DOWN) schedulePowerInputRefresh(window, id);
                return true;
            }
        } catch (Exception e) { Log.e("WorkbenchLive", "Touch failed", e); }
        return false;
    }
    boolean canCheckKeyboardVisibility() {
        return LiveActivityLayout.readImeVisibility(windowManagerCached(), 0) != null;
    }

    // Only the opt-in path runs this code. The original app remains the keyboard and Back target.
    synchronized boolean linkedTouch(int id, int peer, int slop, boolean scroll, boolean tapCandidate,
                                  MotionEvent event, LiveFocusPolicy.ImeHandoff handoff) {
        if (scrollMirror == null) scrollMirror = new LiveScrollMirror(new LiveScrollMirror.Output() {
            private final java.util.function.IntFunction<Boolean> keyboardVisible =
                    display -> LiveActivityLayout.readImeVisibility(windowManagerCached(), display);

            public boolean keyboardsHidden(int source, int peer) {
                return SyncScrollPolicy.keyboardsHidden(source, peer, keyboardVisible);
            }
            public boolean send(int display, MotionEvent mirror) throws Exception {
                int action = mirror.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN ? touchTracker.hasActivePointers(display)
                        : !touchTracker.ownsSingleTouch(display, mirror.getDownTime())) return false;
                if (!inject(display, mirror)) return false;
                if (LiveTouchTracker.isTrackedTransition(action)) {
                    touchTracker.recordInjected(display, action, motionEventReader(mirror));
                }
                return true;
            }
            public void cancel(int display, long downTime) {
                if (touchTracker.ownsSingleTouch(display, downTime)) cancelTrackedTouch(display);
            }
            public void finish(int source, int peer) { restoreScrollFocus(source, peer); }
        });
        boolean down = event.getActionMasked() == MotionEvent.ACTION_DOWN;
        if (down || !scrollMirror.matches(id, peer)) scrollMirror.cancel();
        boolean delivered = touch(id, event, handoff);
        Window from = windows.get(id), to = windows.get(peer);
        if (!delivered || id <= 0 || peer <= 0 || peer == id || focusedDisplay != id
                || from == null || to == null || !from.active || !to.active || from.user != to.user
                || !canPresentInput(id) || !canPresentInput(peer)) {
            // A source injection failure can occur after the peer accepted DOWN.
            // End that stream and repair only a still-owned focus handoff.
            scrollMirror.finish(false);
            return false;
        }
        if (down) {
            if (!touchTracker.hasActivePointers(peer)) {
                scrollMirror.begin(id, peer, event, from.width, from.height, to.width, to.height,
                        slop, from.density, to.density, scroll, tapCandidate);
            }
        } else if (scrollMirror.matches(id, peer)) {
            try {
                scrollMirror.accept(event, tapCandidate);
            } catch (Exception error) {
                scrollMirror.finish(false);
                Log.w("WorkbenchLive", "Linked scroll interrupted", error);
            }
        }
        return scrollMirror.pendingTap();
    }

    synchronized boolean commitLinkedTap(int source, int peer) {
        if (scrollMirror == null || !scrollMirror.matches(source, peer) || !scrollMirror.pendingTap()) return false;
        if (focusedDisplay != source || !canPresentInput(source) || !canPresentInput(peer)
                || !windows.get(source).active || !windows.get(peer).active
                || windows.get(source).user != windows.get(peer).user) {
            scrollMirror.cancel();
            return false;
        }
        try {
            return scrollMirror.commitTap(SystemClock.uptimeMillis());
        } catch (Exception error) {
            scrollMirror.finish(false);
            Log.w("WorkbenchLive", "Linked tap interrupted", error);
            return false;
        }
    }

    // Android may implicitly focus the peer on its DOWN even though we never requested it.
    // Only repair that particular handoff, once per gesture. Don't reclaim focus from a dialog,
    // another app or a new selection, or start recovery of a task which has just exited.
    synchronized void restoreScrollFocus(int source, int peer) {
        if (focusedDisplay != source || !canPresentInput(source) || !canPresentInput(peer)) return;
        Window from = windows.get(source), to = windows.get(peer);
        if (!from.active || !to.active || from.user != to.user) return;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            LiveTaskCompat.Root actual = tasks.focusedRoot();
            if (actual != null && actual.displayId == source && actual.userId == from.user) return;
            focusedDisplay = -1;
            focusGeneration++;
            if (actual == null || actual.displayId != peer || actual.userId != to.user
                    || !hasVisibleTaskOnDisplay(tasks, source) || !isHostVisible(tasks)) return;
            tasks.focusDisplay(source, host, from.user);
            LiveTaskCompat.Root restored = tasks.focusedRoot();
            if (restored != null && restored.displayId == source && restored.userId == from.user) {
                focusedDisplay = source;
                focusGeneration++;
                if (restored.token != null) from.inputTokens.add(restored.token);
            }
        } catch (Exception error) {
            focusedDisplay = -1;
            focusGeneration++;
            Log.w("WorkbenchLive", "Unable to restore scroll focus", error);
        }
    }

    private boolean injectSynthesizedCancel(int id, LiveTouchTracker.CancelSpec spec) throws Exception {
        MotionEvent cancel = obtainTrackedCancel(spec);
        try {
            boolean accepted = inject(id, cancel);
            if (!accepted) {
                Log.w("WorkbenchLive", "Synthesized touch cancel rejected display=" + id + " count=" + spec.count);
            }
            return accepted;
        } finally {
            cancel.recycle();
        }
    }
    private void cancelActiveTouches(int id) {
        if (scrollMirror != null && scrollMirror.involves(id)) scrollMirror.cancel();
        cancelTrackedTouch(id);
    }
    private void cancelTrackedTouch(int id) {
        try {
            touchTracker.cancelActive(id, spec -> injectSynthesizedCancel(id, spec));
        } catch (Exception error) {
            Log.w("WorkbenchLive", "Synthesized touch cancel failed display=" + id, error);
        }
    }
    private static LiveTouchTracker.EventReader motionEventReader(MotionEvent event) {
        return new LiveTouchTracker.EventReader() {
            @Override public int pointerCount() { return event.getPointerCount(); }
            @Override public int actionIndex() { return event.getActionIndex(); }
            @Override public long downTime() { return event.getDownTime(); }
            @Override public int source() { return event.getSource(); }
            @Override public int metaState() { return event.getMetaState(); }
            @Override public int buttonState() { return event.getButtonState(); }
            @Override public int pointerId(int index) { return event.getPointerId(index); }
            @Override public float x(int index) { return event.getX(index); }
            @Override public float y(int index) { return event.getY(index); }
            @Override public int toolType(int index) { return event.getToolType(index); }
        };
    }
    private static MotionEvent obtainTrackedCancel(LiveTouchTracker.CancelSpec spec) {
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[spec.count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[spec.count];
        for (int i = 0; i < spec.count; i++) {
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
            p.id = spec.pointerIds[i];
            p.toolType = spec.toolTypes[i];
            props[i] = p;
            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
            c.x = spec.xs[i];
            c.y = spec.ys[i];
            c.pressure = 1f;
            c.size = 1f;
            coords[i] = c;
        }
        long downTime = LiveTouchTracker.rebuiltCancelDownTime(spec.downTime);
        return MotionEvent.obtain(downTime, Math.max(downTime, SystemClock.uptimeMillis()), MotionEvent.ACTION_CANCEL,
                spec.count, props, coords, spec.metaState, spec.buttonState,
                1f, 1f, 0, 0, spec.source, 0);
    }
    synchronized void keyEvent(int id,KeyEvent event){
        if(event==null||!canPresentInput(id))return;
        Window window=windows.get(id);
        if(window==null||!window.active)return;
        if(!InputPolicy.allowedKey(event.getKeyCode())||event.getRepeatCount()>1000)return;
        if(event.getAction()!=KeyEvent.ACTION_DOWN&&event.getAction()!=KeyEvent.ACTION_UP)return;
        try{
            if(inject(id,event)&&event.getAction()==KeyEvent.ACTION_DOWN)schedulePowerInputRefresh(window,id);
        }catch(Exception error){Log.w("WorkbenchLive","Keyboard input failed",error);}
    }
    static boolean supportsKeyPair(int code) {
        return code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_TAB
                || code == KeyEvent.KEYCODE_PASTE;
    }

    boolean key(int id, int code) {
        if (!supportsKeyPair(code)) return false;
        final String[] expectedWindowId = {null};
        final boolean[] imeVisibleBeforeBack = {false};
        try {
            return LiveKeyCoordinator.run(code == KeyEvent.KEYCODE_BACK, new LiveKeyCoordinator.Backend() {
                @Override public boolean prepare(boolean isBackKey) throws Exception {
                    int imeDisplay = -1;
                    boolean needFocus;
                    synchronized (LiveWindowEngine.this) {
                        if (!canPresentInput(id)) return false;
                        Window current = windows.get(id);
                        if (current == null || !current.active) return false;
                        expectedWindowId[0] = current.windowId;
                        needFocus = focusedDisplay != id;
                        if (isBackKey) imeDisplay = current.imePolicy.keyboardDisplay(id);
                    }
                    if (needFocus) focus(id);
                    else if (power != null) power.input(id);
                    if (isBackKey && imeDisplay >= 0) {
                        Boolean imeVisible = LiveActivityLayout.readImeVisibility(
                                windowManagerCached(), imeDisplay);
                        imeVisibleBeforeBack[0] = Boolean.TRUE.equals(imeVisible);
                    }
                    return true;
                }

                @Override public boolean imeWasVisible() {
                    return imeVisibleBeforeBack[0];
                }

                @Override public void injectKey(boolean waitForFinish) throws Exception {
                    int mode = waitForFinish ? 2 : 1;
                    if (!waitForFinish) {
                        synchronized (LiveWindowEngine.this) {
                            if (!canPresentInput(id)) return;
                            Window current = windows.get(id);
                            if (current == null || !current.active || expectedWindowId[0] == null
                                    || !expectedWindowId[0].equals(current.windowId)) return;
                            sendKeyPair(id, code, mode);
                        }
                        return;
                    }
                    // Wait outside the engine monitor so concurrent touch streams never stall.
                    synchronized (LiveWindowEngine.this) {
                        Window current = windows.get(id);
                        if (!canPresentInput(id) || current == null || !current.active
                                || expectedWindowId[0] == null || !expectedWindowId[0].equals(current.windowId)) {
                            return;
                        }
                    }
                    sendKeyPair(id, code, mode);
                }

                @Override public void waitForRootExit() {
                    SystemClock.sleep(180);
                }

                @Override public boolean isDisplayOccupied() throws Exception {
                    LiveTaskCompat tasks = LiveTaskCompat.connect();
                    for (LiveTaskCompat.Root task : tasks.rootsOnDisplay(id)) {
                        if (task.displayId == id && task.visible && task.topActivity != null) return true;
                    }
                    return false;
                }

                @Override public boolean restoreRootIfStillEmpty() throws Exception {
                    // MAIN activities may finish at their root on a presentation display, which has no launcher.
                    // Restore only this owned app into the same display when Back leaves it empty.
                    final Window window;
                    final String windowId, componentFlat;
                    final int user;
                    synchronized (LiveWindowEngine.this) {
                        window = windows.get(id);
                        if (!canPresentInput(id) || window == null || !window.active
                                || expectedWindowId[0] == null || !expectedWindowId[0].equals(window.windowId)) {
                            return false;
                        }
                        windowId = window.windowId;
                        componentFlat = window.component;
                        user = window.user;
                    }
                    LiveTaskCompat tasks = LiveTaskCompat.connect();
                    java.util.Set<Integer> priorTaskIds = new java.util.HashSet<>();
                    for (LiveTaskCompat.Root task : tasks.rootsOnDisplay(id)) {
                        priorTaskIds.add(task.id);
                        if (task.displayId == id && task.visible && task.topActivity != null) return true;
                    }
                    ComponentName component = ComponentName.unflattenFromString(componentFlat);
                    if (component == null) return false;
                    ActivityInfo info = user == ownerUser
                            ? AppLaunchEntries.find(context.getPackageManager(), component)
                            : cloneApps.find(component, user);
                    if (info == null) return false;
                    boolean additional = new cn.paperfly.workbench.model.AppTarget(
                            windowId, componentFlat, user).additionalInstance();
                    synchronized (LiveWindowEngine.this) {
                        if (!canPresentInput(id) || windows.get(id) != window
                                || !window.active || !windowId.equals(window.windowId)) {
                            return false;
                        }
                    }
                    boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
                    Map<Integer, LiveTaskCompat.Root> protectedPrior = snapshotProtectedDelegateTasks(
                            tasks, component.getPackageName(), user, requireToken);
                    LaunchCompletion restored = launchOnDisplay(tasks,
                            AppLaunchEntries.component(info), user, id, additional);
                    Log.i("WorkbenchLive", "BACK_ROOT_RESTORE display=" + id + " start=" + restored);
                    List<LiveTaskCompat.Root> afterRoots = restoredRoots(restored, tasks, id, user,
                            component.getPackageName(), priorTaskIds);
                    LiveTaskCompat.Root recovered = selectAndReturnStolenRecoveryRoot(
                            tasks, window, component.getPackageName(), id, user,
                            afterRoots, priorTaskIds, protectedPrior, requireToken);
                    boolean valid;
                    synchronized (LiveWindowEngine.this) {
                        boolean sameWindow = windows.get(id) == window && windowId.equals(window.windowId);
                        valid = stagePresented && sameWindow;
                        if (sameWindow && recovered != null) {
                            if (valid && window.area != null) window.area.attach(recovered.token);
                            rememberTask(window, recovered);
                        }
                    }
                    if (!valid) {
                        if (recovered != null && PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                            try {
                                LiveTaskHandoff.returnTasksBehind(java.util.Collections.singletonList(
                                        new TaskHandoff.Task(recovered.id, id, user, recovered.token)));
                            } catch (Exception | LinkageError cleanup) {
                                Log.w("WorkbenchLive", "Unable to hand off orphaned back-restore task display=" + id, cleanup);
                            }
                        }
                        return false;
                    }
                    if (recovered != null) {
                        syncWindowStatusBarInset(window, recovered);
                    }
                    return true;
                }
            });
        } catch (Exception e) { Log.e("WorkbenchLive", "Key failed", e); return false; }
    }
    void focus(int id) { focus(id, null, -1L); }

    void focus(int id, LiveFocusPolicy.ImeHandoff handoff) { focus(id, handoff, -1L); }

    private void focus(int id, LiveFocusPolicy.ImeHandoff handoff, long expectedFocusGeneration) {
        int previous = -1;
        int localDensity = 0;
        int confirmedGeneration = 0;
        boolean syncVirtualFocus = false;
        synchronized (this) {
            if (expectedFocusGeneration >= 0L
                    && (!stagePresented
                    || !EmptyDisplayRecovery.shouldRestoreFocus(
                            id, focusedDisplay, expectedFocusGeneration, focusRequestGeneration))) {
                return;
            }
            focusRequestGeneration++;
            if (scrollMirror != null && scrollMirror.leavingSource(id)) scrollMirror.cancel();
            if(id!=0&&(!canPresentInput(id)||!windows.get(id).active))return;
            if(id!=0&&power!=null)power.focus(id);
            try{
                LiveTaskCompat tasks = LiveTaskCompat.connect();
                Window window = windows.get(id);
                if (id == 0) {
                    if (handoff != null) handoff.clear();
                    boolean hostVisible = false;
                    for (LiveTaskCompat.Root task : tasks.roots())
                        if (task.displayId == 0 && isVisibleHost(task, host)) {
                            hostVisible = true;
                        } else if (task.displayId > 0 && isVisibleHost(task, host)) {
                            // Zero is the protocol's host sentinel. Never focus an arbitrary task
                            // on a shared monitor, even if it is now topmost.
                            focusedDisplay = -1;
                            focusGeneration++;
                            if (tasks.focusExternalHost(task)) {
                                focusedDisplay = 0;
                                focusGeneration++;
                            }
                            return;
                        }
                    if (!hostVisible) return;
                }
                previous = focusedDisplay;
                focusedDisplay = -1;
                focusGeneration++;
                int expectedUser=window==null?ownerUser:window.user;
                LiveTaskCompat.Root resumed = null;
                if (handoff != null && id != 0 && previous == id) {
                    LiveTaskCompat.Root before = tasks.focusedRoot();
                    if (before == null || before.displayId != id || before.userId != expectedUser) {
                        previous = before == null ? -1 : before.displayId;
                    } else if (externalStage) {
                        resumed = before;
                    }
                }
                LiveTaskCompat.Root visible = id != 0 && window != null && stagePresented
                        ? visibleTaskOnDisplay(tasks, id) : null;
                if (id != 0 && window != null && stagePresented && visible == null
                        && isHostVisible(tasks)
                        && window.recovery.tryBeginFocusRecovery(SystemClock.uptimeMillis())) {
                    String expectedWindowId = window.windowId;
                    long expectedFocusGen = focusRequestGeneration;
                    recoveryScheduler.execute(() -> recoverEmptyDisplay(
                            id, window, expectedWindowId, id, "FOCUS_EMPTY_RESTORE", null, expectedFocusGen));
                    return;
                }
                if (resumed == null || !tasks.refocusResumedWindow(id, expectedUser, resumed, visible)) {
                    tasks.focusDisplay(id, host, expectedUser);
                }
                LiveTaskCompat.Root focused = tasks.focusedRoot();
                if (focused == null || focused.displayId != id || focused.userId != expectedUser) return;
                focusedDisplay = id;
                confirmedGeneration = ++focusGeneration;
                if (window != null) window.recordSelfMutation(SystemClock.uptimeMillis());
                // Retain confirmed input ownership after a host menu takes focus.
                if (window != null && focused.token != null) window.inputTokens.add(focused.token);
                if (window != null && window.imePolicy.settleFocus(externalStage)) localDensity = window.density;
                syncVirtualFocus = id != 0;
            }
            catch(Exception e){System.err.println("Unable to focus live display "+id);e.printStackTrace();return;}
        }
        if (syncVirtualFocus) {
            Object wm = cachedWindowManager;
            if (wm == null) {
                wm = windowManager();
                if (wm != null) cachedWindowManager = wm;
            }
            inputSync.sync(wm);
            if (handoff != null) {
                boolean stillCurrent;
                synchronized (this) {
                    stillCurrent = focusedDisplay == id && focusGeneration == confirmedGeneration;
                }
                if (stillCurrent) {
                    handoff.start(previous, id, localDensity, SystemClock.uptimeMillis(), externalStage);
                }
            }
        }
    }
    private boolean canPresentInput(int id) {
        Window window = windows.get(id);
        return stagePresented && window != null && window.surfaceAttached && !window.restorePending;
    }
    private void sendKeyPair(int id, int code, int mode) throws Exception {
        long down = SystemClock.uptimeMillis();
        inject(id, new KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0, 0,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                InputDevice.SOURCE_KEYBOARD), mode);
        inject(id, new KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                InputDevice.SOURCE_KEYBOARD), mode);
    }
    private void schedulePowerInputRefresh(Window window, int id) {
        if (power == null || window == null || !power.needsInputRefresh(id)) return;
        long epoch = power.currentEpoch(id);
        try {
            recoveryScheduler.execute(() -> {
                synchronized (LiveWindowEngine.this) {
                    if (windows.get(id) != window || !canPresentInput(id) || !window.active) return;
                }
                power.input(id, epoch);
            });
        } catch (RuntimeException ignored) {
            power.input(id, epoch);
        }
    }

    private volatile boolean inputSecurityRejected;
    private static volatile Method cachedSystemPropertiesGet;
    private boolean inject(int id, InputEvent event) throws Exception { return inject(id,event,0); }
    private boolean inject(int id, InputEvent event,int mode) throws Exception {
        if (inputManager == null) {
            Class<?> type;
            try { type=Class.forName("android.hardware.input.InputManagerGlobal"); }
            catch (ClassNotFoundException ignored) { type=Class.forName("android.hardware.input.InputManager"); }
            inputManager=type.getMethod("getInstance").invoke(null);
            inject=type.getMethod("injectInputEvent",InputEvent.class,int.class);
            setDisplay=InputEvent.class.getMethod("setDisplayId",int.class);
        }
        try {
            setDisplay.invoke(event, id);
            boolean accepted = (Boolean) inject.invoke(inputManager, event, mode);
            if (accepted) {
                inputSecurityRejected=false;
                return true;
            }
            Log.w("WorkbenchLive","Input rejected display="+id);
            return false;
        } catch (Throwable error) {
            if (LiveInputCompatibility.isSecurityRejection(error)) {
                inputSecurityRejected=true;
                Log.e("WorkbenchLive","Input injection denied by system display="+id,error);
            }
            if (error instanceof Exception exception) throw exception;
            if (error instanceof Error err) throw err;
            throw new RuntimeException(error);
        }
    }

    private void resolveMirrorMethods(Object wm) {
        if (mirrorMethodsResolved) return;
        try {
            Method mirror = wm.getClass().getMethod("mirrorDisplay", int.class, SurfaceControl.class);
            Constructor<SurfaceControl> ctor = SurfaceControl.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            Method corner = null;
            try {
                corner = SurfaceControl.Transaction.class.getMethod("setCornerRadius", SurfaceControl.class, float.class);
            } catch (NoSuchMethodException | SecurityException ignored) {}
            cachedMirrorDisplayMethod = mirror;
            cachedSurfaceControlCtor = ctor;
            cachedSetCornerRadiusMethod = corner;
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            Log.d("WorkbenchLive", "Display mirroring unavailable", unavailable);
            cachedMirrorDisplayMethod = null;
            cachedSurfaceControlCtor = null;
            cachedSetCornerRadiusMethod = null;
        } finally {
            mirrorMethodsResolved = true;
        }
    }

    int[] sliceBounds(int id, String windowId) {
        if (id <= 0 || windowId == null) return null;
        Window source;
        synchronized (this) {
            source = windows.get(id);
            if (source == null || !windowId.equals(source.windowId) || !canPresentInput(id)
                    || !source.active || !source.surfaceAttached || source.displaySecure
                    || secureWindowWatcher.protectionKind(id) != SecureWindowPolicy.KIND_NONE) return null;
        }
        int[] bounds = LiveSecureWindowWatcher.sliceBounds(id);
        synchronized (this) {
            return windows.get(id) == source && canPresentInput(id) && source.active && source.surfaceAttached
                    && !source.displaySecure && secureWindowWatcher.protectionKind(id) == SecureWindowPolicy.KIND_NONE
                    ? bounds : null;
        }
    }

    boolean canGrabContent(int id, String windowId) {
        Window source;
        synchronized (this) {
            source = windows.get(id);
            if (id <= 0 || windowId == null || source == null || !windowId.equals(source.windowId)
                    || !canPresentInput(id) || !source.active || !source.surfaceAttached || source.displaySecure
                    || secureWindowWatcher.protectionKind(id) != SecureWindowPolicy.KIND_NONE) return false;
        }
        if (LiveSecureWindowWatcher.checkDisplaySecurity(id)
                != SecureWindowPolicy.DisplaySecurityState.VERIFIED_CLEAR) return false;
        synchronized (this) {
            return windows.get(id) == source && canPresentInput(id) && source.active && source.surfaceAttached
                    && !source.displaySecure && secureWindowWatcher.protectionKind(id) == SecureWindowPolicy.KIND_NONE;
        }
    }

    Bundle inspectContent(int id, String windowId, int x, int y) {
        Bundle blocked = new Bundle();
        blocked.putBoolean(LiveContentInspector.KEY_OK, false);
        if (id <= 0 || windowId == null) {
            blocked.putString(LiveContentInspector.KEY_REASON, "窗口无效");
            return blocked;
        }
        final Window source;
        final String expectedPkg;
        final int width;
        final int height;
        synchronized (this) {
            source = windows.get(id);
            if (source == null || !windowId.equals(source.windowId) || !canPresentInput(id)
                    || !source.active || !source.surfaceAttached) {
                blocked.putString(LiveContentInspector.KEY_REASON, "窗口尚未就绪");
                return blocked;
            }
            if (source.displaySecure || secureWindowWatcher.protectionKind(id) != SecureWindowPolicy.KIND_NONE) {
                blocked.putBoolean(LiveContentInspector.KEY_BLOCKED, true);
                blocked.putString(LiveContentInspector.KEY_REASON, "隐私保护窗口不支持抓取");
                return blocked;
            }
            expectedPkg = windowTaskPackage(source);
            width = source.width;
            height = source.height;
        }
        SecureWindowPolicy.DisplaySecurityState beforeSec = LiveSecureWindowWatcher.checkDisplaySecurity(id);
        if (beforeSec != SecureWindowPolicy.DisplaySecurityState.VERIFIED_CLEAR) {
            blocked.putBoolean(LiveContentInspector.KEY_BLOCKED, true);
            blocked.putString(LiveContentInspector.KEY_REASON,
                    beforeSec == SecureWindowPolicy.DisplaySecurityState.PROTECTED
                            ? "隐私保护窗口不支持抓取" : "无法确认窗口安全状态");
            return blocked;
        }
        Bundle result = LiveContentInspector.inspect(context, id, expectedPkg, x, y, width, height);
        SecureWindowPolicy.DisplaySecurityState afterSec = LiveSecureWindowWatcher.checkDisplaySecurity(id);
        synchronized (this) {
            if (afterSec != SecureWindowPolicy.DisplaySecurityState.VERIFIED_CLEAR
                    || windows.get(id) != source || !canPresentInput(id) || !source.active || !source.surfaceAttached
                    || source.displaySecure || secureWindowWatcher.protectionKind(id) != SecureWindowPolicy.KIND_NONE) {
                blocked.putBoolean(LiveContentInspector.KEY_BLOCKED, true);
                blocked.putString(LiveContentInspector.KEY_REASON, "窗口状态已变化");
                return blocked;
            }
        }
        return result;
    }

    SurfaceControl mirrorDisplay(int id, float cornerRadiusPx) {
        if (Build.VERSION.SDK_INT < LiveMirrorPolicy.MIN_SDK || id <= 0) return null;
        synchronized (this) {
            Window window = windows.get(id);
            if (window == null || !canPresentInput(id) || !window.active) return null;
        }
        Object wm = windowManagerCached();
        if (wm == null) return null;
        resolveMirrorMethods(wm);
        Method mirrorMethod = cachedMirrorDisplayMethod;
        Constructor<SurfaceControl> ctor = cachedSurfaceControlCtor;
        if (mirrorMethod == null || ctor == null) return null;
        float radius = Float.isFinite(cornerRadiusPx) && cornerRadiusPx > 0f ? cornerRadiusPx : 0f;
        Method cornerMethod = cachedSetCornerRadiusMethod;
        if (radius > 0f && cornerMethod == null) return null;
        SurfaceControl out = null;
        try {
            out = ctor.newInstance();
            boolean mirrored = Boolean.TRUE.equals(mirrorMethod.invoke(wm, id, out));
            if (!mirrored || !out.isValid()) {
                out.release();
                return null;
            }
            synchronized (this) {
                Window window = windows.get(id);
                if (window == null || !canPresentInput(id) || !window.active) {
                    out.release();
                    return null;
                }
            }
            if (radius > 0f) {
                try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                    cornerMethod.invoke(tx, out, radius);
                    tx.apply();
                }
            }
            return out;
        } catch (Throwable error) {
            if (out != null) {
                try { out.release(); } catch (RuntimeException ignored) {}
            }
            Log.w("WorkbenchLive", "Unable to mirror display=" + id, error);
            return null;
        }
    }
    Bundle inputStatus() {
        Bundle result=new Bundle();
        int uid=android.os.Process.myUid();
        if(!LiveInputCompatibility.mayNeedSecureInputGuide(Build.MANUFACTURER,uid)){
            result.putBoolean(LiveInputCompatibility.SECURE_INPUT_BLOCKED,false);
            result.putBoolean(LiveInputCompatibility.SECURE_INPUT_NOT_NEEDED,true);
            return result;
        }
        String property="";
        try {
            Method getProp=cachedSystemPropertiesGet;
            if(getProp==null){
                getProp=Class.forName("android.os.SystemProperties")
                        .getMethod("get",String.class,String.class);
                cachedSystemPropertiesGet=getProp;
            }
            property=(String)getProp.invoke(null,LiveInputCompatibility.SECURE_INPUT_PROPERTY,"");
        } catch (Exception | LinkageError unavailable) {
            Log.d("WorkbenchLive","Secure input property unavailable");
        }
        result.putBoolean(LiveInputCompatibility.SECURE_INPUT_BLOCKED,
                LiveInputCompatibility.needsSecureInputGuide(
                        Build.MANUFACTURER,uid,property,inputSecurityRejected));
        return result;
    }

    synchronized Bundle setLiveWindowsActive(int[] displayIds,boolean active){
        if (!stagePresented) {
            Bundle result = new Bundle();
            result.putBoolean("success", false);
            result.putString("detail", "工作台已暂离");
            return result;
        }
        // Registration does not replay the first orientation event from a restored task.
        if (active) ensureWindowWatchers();
        Bundle result = changeActive(displayIds,active,true,!active);
        syncWindowWatchers();
        return result;
    }

