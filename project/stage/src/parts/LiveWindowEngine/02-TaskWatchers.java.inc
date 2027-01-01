    private void ensureWindowWatchers() {
        orientationWatcher.ensureRegistered();
        secureWindowWatcher.ensureRegistered();
    }

    private void unregisterWindowWatchers() {
        orientationWatcher.unregister();
        secureWindowWatcher.unregister();
    }

    private void unregisterIdleWindowWatchers() {
        if (!LiveWindowActivity.hasActiveWindow(windows.values())) unregisterWindowWatchers();
    }

    private void syncWindowWatchers() {
        if (stagePresented && LiveWindowActivity.hasActiveWindow(windows.values())) ensureWindowWatchers();
        else unregisterWindowWatchers();
    }

    /** One explicit rail selection only. Never close the display or terminate the package. */
    Bundle recoverPausedTask(int id, String expectedWindowId) {
        Window window;
        CrossAppLaunchPolicy.WindowSnapshot snapshot;
        Bundle failed = new Bundle();
        synchronized (this) {
            window = windows.get(id);
            if (id <= 0 || !canPresentInput(id) || window.active || window.user != ownerUser
                    || expectedWindowId == null || !expectedWindowId.equals(window.windowId)
                    || window.surface == null || !window.surface.isValid()) return failed;
            snapshot = snapshotWindow(window);
            if (snapshot == null || !window.recovery.tryBeginFocusRecovery(SystemClock.uptimeMillis())) return failed;
        }
        try {
            ComponentName component = ComponentName.unflattenFromString(window.component);
            if (component == null) return failed;
            ActivityInfo info = AppLaunchEntries.find(context.getPackageManager(), component);
            if (info == null) return failed;
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            if (!isHostVisible(tasks)
                    || !EmptyDisplayRecovery.missingPausedTask(snapshot, snapshotRoots(tasks.roots())))
                return failed;
            boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
            Map<Integer, LiveTaskCompat.Root> protectedPrior = snapshotProtectedDelegateTasks(
                    tasks, component.getPackageName(), window.user, requireToken);
            // WorkbenchService serializes session and display changes. Leave input processing unblocked.
            LaunchCompletion launch = launchOnDisplay(tasks, AppLaunchEntries.component(info), window.user, id, false);
            List<LiveTaskCompat.Root> afterRoots = restoredRoots(launch, tasks, id, window.user,
                    component.getPackageName(), null);
            LiveTaskCompat.Root root = selectAndReturnStolenRecoveryRoot(
                    tasks, window, component.getPackageName(), id, window.user,
                    afterRoots, null, protectedPrior, requireToken);
            synchronized (this) {
                if (!canPresentInput(id) || windows.get(id) != window || window.active
                        || !expectedWindowId.equals(window.windowId)) return failed;
                if (root == null) return failed;
                if (window.area != null) window.area.attach(root.token);
                rememberTask(window, root);
                syncWindowStatusBarInset(window, root);
                Log.i("WorkbenchLive", "RAIL_EMPTY_RESTORE display=" + id + " task=" + root.id);
                return setLiveWindowsActive(new int[]{id}, true);
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Paused task recovery failed display=" + id, error);
            return failed;
        } finally {
            synchronized (this) { window.recovery.finishRecovery(); }
        }
    }

    Bundle dispatchShare(int displayId, String packageName, int userId, String action, String mimeType,
            String text, String[] uris) {
        return dispatchShareTarget(displayId, packageName, null, userId, action, mimeType, text, uris);
    }

    Bundle dispatchShareTarget(int displayId, String packageName, String activityClass, int userId,
            String action, String mimeType, String text, String[] uris) {
        if (!LiveIntentDispatcher.validRequest(displayId, packageName, userId, action, text, uris)) {
            return LiveIntentDispatcher.result(false, "分享请求无效", false);
        }
        if (activityClass != null && !activityClass.isEmpty() && !TransferPolicy.isValidActivityClass(activityClass)) {
            return LiveIntentDispatcher.result(false, "分享入口无效", false);
        }
        if (userId != ownerUser && !new CloneApplications(context, ownerUser).isCloneUser(userId)) {
            return LiveIntentDispatcher.result(false, "目标分身用户已变化", false);
        }
        final Window window;
        final LiveCanvasArea area;
        final boolean resumed;
        synchronized (this) {
            window = windows.get(displayId);
            if (window == null || userId != window.user || !packageName.equals(windowPackageName(window))) {
                return LiveIntentDispatcher.result(false, "分享目标不属于当前工作台窗口", false);
            }
            if (!canPresentInput(displayId) || !window.display.getDisplay().isValid()) {
                return LiveIntentDispatcher.result(false, "目标窗口尚未恢复", true);
            }
            resumed = !window.active;
            if (resumed) {
                Bundle changed = setLiveWindowsActive(new int[]{displayId}, true);
                if (!changed.getBoolean("success")) {
                    return LiveIntentDispatcher.result(false, changed.getString("detail"), true);
                }
            }
            area = window.area;
        }
        Bundle result;
        try {
            LiveTaskCompat.Root root = ownedRoot(window, LiveTaskCompat.connect().rootsOnDisplay(displayId));
            int taskId = root == null ? -1 : root.id;
            if (root != null && Build.VERSION.SDK_INT == Build.VERSION_CODES.R) {
                int[] children = root.children();
                // Android 11's StackInfo.id identifies the stack. ActivityOptions requires its leaf task.
                taskId = children != null && children.length == 1 ? children[0] : -1;
            }
            result = taskId < 0
                    ? LiveIntentDispatcher.result(false, "无法核实目标应用任务", true)
                    : LiveIntentDispatcher.dispatch(context, displayId, packageName, activityClass, userId,
                            action, mimeType, text, uris, ownerUid, taskId, area);
        } catch (Exception | LinkageError error) {
            result = LiveIntentDispatcher.result(false, "无法核实目标应用任务", true);
        }
        if (resumed) result.putBoolean("resumed", true);
        return result;
    }

    private enum ReclaimOutcome { PRESENT, RECLAIMED, HOST_NOT_VISIBLE, MISSING }

    synchronized Bundle setStagePresented(boolean presented) {
        hibernateEpoch++;
        if (!presented) handoffEpoch++;
        stagePresented = presented;
        focusedDisplay = -1;
        long batchFrameAfterNanos = 0L;
        syncWindowWatchers();
        List<LiveTaskCompat.Root> roots = parkedTaskSnapshot(presented);
        List<Integer> reclaimed = new ArrayList<>();
        List<Long> reclaimedFrameAfter = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        boolean hostPending = false;
        boolean handoffSettling = presented && isBackgroundHandoffSettling();
        for (Window window : windows.values()) {
            int id = window.displayId();
            try {
                if (presented) {
                    long[] revealAtNanos = { 0L };
                    ReclaimOutcome outcome = resumePresentation(window, true, handoffSettling, revealAtNanos);
                    if (outcome == ReclaimOutcome.HOST_NOT_VISIBLE) {
                        hostPending = true;
                    } else if (revealAtNanos[0] > 0L) {
                        reclaimed.add(id);
                        reclaimedFrameAfter.add(revealAtNanos[0]);
                        batchFrameAfterNanos = Math.max(batchFrameAfterNanos, revealAtNanos[0]);
                    }
                } else {
                    cancelActiveTouches(id);
                    LiveTaskCompat.Root root = ownedRoot(window, roots);
                    if (root != null) rememberTask(window, root);
                    window.restorePending = true;
                    if (window.surfaceAttached) {
                        // DisplayManager no longer asks SurfaceFlinger to dequeue from the
                        // app-owned queue, which may stop answering while the host is frozen.
                        window.display.setSurface(null);
                        window.surfaceAttached = false;
                    }
                }
            } catch (Exception | LinkageError error) {
                failed.add(id);
                Log.w("WorkbenchLive", "Stage presentation failed display=" + id + " presented=" + presented, error);
            }
        }
        Bundle result = new Bundle();
        result.putBoolean("success", failed.isEmpty() && !hostPending);
        result.putBoolean("hostPending", hostPending);
        if (!failed.isEmpty()) markPhysicalRecovery(result, failed);
        if (presented) {
            if (!hostPending) reportAppLockResult(result);
            result.putIntArray("reclaimedDisplays", toIntArray(reclaimed));
            result.putLongArray("reclaimedFrameAfterNanos", toLongArray(reclaimedFrameAfter));
            if (batchFrameAfterNanos > 0L) result.putLong("frameAfterNanos", batchFrameAfterNanos);
        }
        result.putIntArray("failedDisplays", toIntArray(failed));
        if (!failed.isEmpty()) result.putString("detail", presented ? "部分应用窗口暂时无法接续" : "部分应用窗口暂离失败");
        Log.i("WorkbenchLive", "STAGE_PRESENTED presented=" + presented + " windows=" + windows.size()
                + " failures=" + failed + " hostPending=" + hostPending);
        return result;
    }

    synchronized Bundle reconcileStage(boolean snapshotOnly) {
        Bundle result = new Bundle();
        hibernateEpoch++;
        if (snapshotOnly) {
            handoffEpoch++;
            unregisterWindowWatchers();
            List<LiveTaskCompat.Root> roots = parkedTaskSnapshot(false);
            for (Window window : windows.values()) {
                LiveTaskCompat.Root root = ownedRoot(window, roots);
                if (root != null) rememberTask(window, root);
                window.restorePending = true;
            }
            for (StageReclaimPolicy.HibernationState.Entry<Window> entry : windowState.hibernatedSnapshot()) {
                entry.window.restorePending = true;
            }
            focusedDisplay = -1;
            result.putBoolean("success", true);
            result.putIntArray("reclaimedDisplays", new int[0]);
            result.putIntArray("failedDisplays", new int[0]);
            return result;
        }
        long batchFrameAfterNanos = 0L;
        syncWindowWatchers();
        List<Integer> reclaimed = new ArrayList<>();
        List<Long> reclaimedFrameAfter = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        List<Integer> wakeDisplays = new ArrayList<>();
        List<String> droppedWindowIds = new ArrayList<>();
        boolean anyMaterialized = false;
        boolean phoneImeFailed = false;
        boolean hostPending = false;
        if (stagePresented && windowState.hasAny()) {
            try {
                LiveTaskCompat tasks = LiveTaskCompat.connect();
                boolean hostVisible = isHostVisible(tasks);
                boolean canReclaim = hostVisible && !isBackgroundHandoffSettling();
                if (windowState.hasHibernated()) {
                    if (!canReclaim) {
                        hostPending = true;
                    } else {
                        for (StageReclaimPolicy.HibernationState.Entry<Window> entry : windowState.hibernatedSnapshot()) {
                            Window hibernated = entry.window;
                            if (hibernated.surface == null || !hibernated.surface.isValid()) {
                                continue;
                            }
                            int oldDisplayId = entry.oldDisplayId;
                            try {
                                materializeHibernatedWindow(hibernated);
                                anyMaterialized = true;
                                if (hibernated.imePolicy.phoneImeFailed(imeOnPhone)) phoneImeFailed = true;
                            } catch (RuntimeException | LinkageError error) {
                                Log.w("WorkbenchLive", "Failed to materialize hibernated window="
                                        + hibernated.windowId + " oldDisplay=" + oldDisplayId, error);
                                dropHibernatedWindow(hibernated, true);
                                droppedWindowIds.add(hibernated.windowId);
                                if (oldDisplayId > 0) failed.add(oldDisplayId);
                            }
                        }
                        if (anyMaterialized) syncWindowWatchers();
                    }
                }
                for (Window window : windows.values()) {
                    int id = window.displayId();
                    try {
                        long[] revealAtNanos = { 0L };
                        ReclaimOutcome outcome = reclaimWindowTask(window, tasks, canReclaim, revealAtNanos);
                        if (outcome == ReclaimOutcome.PRESENT) {
                            window.restorePending = false;
                            if (StageReclaimPolicy.shouldWakeReconciledDisplay(
                                    window.active, window.surfaceAttached, window.restorePending)) {
                                wakeDisplays.add(id);
                            }
                        } else if (outcome == ReclaimOutcome.RECLAIMED) {
                            window.restorePending = false;
                            long after = revealAtNanos[0] > 0L ? revealAtNanos[0] : System.nanoTime();
                            reclaimed.add(id);
                            reclaimedFrameAfter.add(after);
                            batchFrameAfterNanos = Math.max(batchFrameAfterNanos, after);
                            if (StageReclaimPolicy.shouldWakeReconciledDisplay(
                                    window.active, window.surfaceAttached, window.restorePending)) {
                                wakeDisplays.add(id);
                            }
                        } else if (outcome == ReclaimOutcome.HOST_NOT_VISIBLE) {
                            hostPending = true;
                        } else {
                            window.restorePending = true;
                            failed.add(id);
                        }
                    } catch (Exception | LinkageError error) {
                        window.restorePending = true;
                        failed.add(id);
                        Log.w("WorkbenchLive", "Stage task reconcile failed display=" + id, error);
                    }
                }
            } catch (Exception | LinkageError error) {
                for (Window window : windows.values()) {
                    window.restorePending = true;
                    failed.add(window.displayId());
                }
                for (StageReclaimPolicy.HibernationState.Entry<Window> entry : windowState.hibernatedSnapshot()) {
                    entry.window.restorePending = true;
                    if (entry.oldDisplayId > 0) failed.add(entry.oldDisplayId);
                }
                Log.w("WorkbenchLive", "Stage task reconcile failed", error);
            }
        }
        if (power != null && !hostPending) {
            for (int displayId : wakeDisplays) {
                power.focus(displayId);
            }
        }
        if (!reclaimed.isEmpty() || !failed.isEmpty() || anyMaterialized || !droppedWindowIds.isEmpty()) {
            focusedDisplay = -1;
        }
        result.putBoolean("success", failed.isEmpty() && !hostPending && droppedWindowIds.isEmpty());
        result.putBoolean("hostPending", hostPending);
        if (!failed.isEmpty()) markPhysicalRecovery(result, failed);
        if (batchFrameAfterNanos > 0L) result.putLong("frameAfterNanos", batchFrameAfterNanos);
        result.putIntArray("reclaimedDisplays", toIntArray(reclaimed));
        result.putLongArray("reclaimedFrameAfterNanos", toLongArray(reclaimedFrameAfter));
        result.putIntArray("failedDisplays", toIntArray(failed));
        // Always include all active windowId -> displayId mappings so clients recover idempotently
        // even if a previous reconcile reply was dropped on a quick stop/resume bounce.
        Map<String, Integer> liveMappings = windowState.liveWindowDisplays();
        if (!liveMappings.isEmpty()) {
            String[] mappedIds = new String[liveMappings.size()];
            int[] mappedDisplays = new int[liveMappings.size()];
            int idx = 0;
            for (Map.Entry<String, Integer> entry : liveMappings.entrySet()) {
                mappedIds[idx] = entry.getKey();
                mappedDisplays[idx] = entry.getValue();
                idx++;
            }
            result.putStringArray("remappedWindowIds", mappedIds);
            result.putIntArray("remappedDisplayIds", mappedDisplays);
        }
        List<String> persistentDropped = windowState.droppedWindowIdsSnapshot();
        if (!persistentDropped.isEmpty()) {
            result.putStringArray("droppedWindowIds", persistentDropped.toArray(new String[0]));
        }
        if (phoneImeFailed) result.putBoolean("phoneImeFailed", true);
        if (!hostPending) reportAppLockResult(result);
        if (!failed.isEmpty()) result.putString("detail", "部分应用窗口暂时无法接续");
        if (!reclaimed.isEmpty() || !failed.isEmpty() || hostPending) {
            Log.i("WorkbenchLive", "STAGE_RECONCILE windows=" + windows.size()
                    + " reclaimed=" + reclaimed + " failures=" + failed + " hostPending=" + hostPending);
        }
        return result;
    }

    private void markPhysicalRecovery(Bundle result, List<Integer> failed) {
        for (int display : failed) {
            Window window = windows.get(display);
            if (window != null && (window.restoringPhysicalRoot || window.physicalHandoff != null)) {
                result.putBoolean("physicalRootPending", true);
                return;
            }
        }
    }

    private static int[] toIntArray(List<Integer> values) {
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }

    private static long[] toLongArray(List<Long> values) {
        long[] result = new long[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = values.get(i);
        return result;
    }

    private boolean isBackgroundHandoffSettling() {
        return StageReclaimPolicy.handoffSettleRemainingMs(
                Build.VERSION.SDK_INT,
                lastBackgroundHandoffEndUptimeMs,
                SystemClock.uptimeMillis()) > 0L;
    }

    private boolean isHostVisible(LiveTaskCompat tasks) throws ReflectiveOperationException {
        for (LiveTaskCompat.Root candidate : tasks.rootsOnDisplay(0)) {
            if (isVisibleHost(candidate, host)) return true;
        }
        if (Build.VERSION.SDK_INT >= 31) for (LiveTaskCompat.Root candidate : tasks.roots()) {
            if (candidate.displayId > 0 && isVisibleHost(candidate, host)) return true;
        }
        return false;
    }

    /** Repair an already attached task without replacing its display or Surface. */
    synchronized boolean recoverFirstFrame(int id) {
        Window window = windows.get(id);
        if (!canPresentInput(id) || !window.active || window.area != null
                || !window.surface.isValid()) return false;
        long nowMs = SystemClock.uptimeMillis();
        if (!window.recovery.tryBeginFrameRecovery(nowMs)) return false;

        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            if (!isHostVisible(tasks)) return false;
            if (power != null) power.focus(id);
            boolean wantsFocus = focusedDisplay == id || focusedDisplay < 0;
            long expectedFocusGen = focusRequestGeneration;
            List<LiveTaskCompat.Root> roots = tasks.rootsOnDisplay(id);
            LiveTaskCompat.Root root = roots.size() == 1 ? ownedRoot(window, roots) : null;
            if (!hasVisibleTaskOnDisplay(tasks, id)) {
                if (root != null && root.topActivity != null && root.token != null
                        && PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                    LiveTaskTransaction transactions = new LiveTaskTransaction();
                    transactions.show(root.token, LiveCanvasPolicy.needsTaskRevealTransition(
                            Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT));
                    if (wantsFocus) tasks.focusDisplay(id, host, window.user);
                    Log.i("WorkbenchLive", "FRAME_RECOVERY_SHOW display=" + id + " task=" + root.id);
                    return true;
                }
                if (window.recovery.tryBeginFocusRecovery(nowMs)) {
                    String expectedWindowId = window.windowId;
                    int restoreFocus = wantsFocus ? id : -1;
                    recoveryScheduler.execute(() -> recoverEmptyDisplay(
                            id, window, expectedWindowId, restoreFocus, "FRAME_EMPTY_RESTORE", null, expectedFocusGen));
                    Log.i("WorkbenchLive", "FRAME_RECOVERY_RELAUNCH display=" + id);
                    return true;
                }
                return false;
            }
            if (root == null || root.id != window.taskId || !Objects.equals(root.token, window.taskToken)) {
                return false;
            }
            if (LiveFocusPolicy.repairMissedFrameFocusability(Build.VERSION.SDK_INT,
                    window.reusedTask, root.focused, root.token != null, root.topActivity != null)) {
                try {
                    recentTasks.restoreFocusability(root.token);
                    Log.i("WorkbenchLive", "FRAME_RECOVERY_FOCUSABLE display=" + id);
                } catch (Exception | LinkageError error) {
                    Log.w("WorkbenchLive", "First frame focusability recovery failed", error);
                }
            }
            if (LiveCanvasPolicy.needsTaskRevealTransition(
                    Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT) && root.token != null) {
                LiveTaskTransaction transactions = new LiveTaskTransaction();
                Object hide = transactions.create();
                transactions.setHidden(hide, root.token, true);
                window.frameRecoveryRequested = true;
                try { transactions.apply(hide); }
                finally { transactions.show(root.token, true); }
                if (wantsFocus) tasks.focusDisplay(id, host, window.user);
                Log.i("WorkbenchLive", "FRAME_RECOVERY display=" + id + " task=" + root.id);
                return true;
            }
            if (wantsFocus) tasks.focusDisplay(id, host, window.user);
            Log.i("WorkbenchLive", "FRAME_RECOVERY_FOCUS display=" + id + " task=" + root.id);
            return true;
        } catch (Exception | LinkageError failure) {
            Log.w("WorkbenchLive", "Frame recovery failed display=" + id, failure);
            return false;
        }
    }

    synchronized DesktopGestureMonitor.HotReturnResult tryHotReturnFromPhysicalDisplay(
            int foregroundTaskId, String foregroundPackage) {
        if (!stagePresented || windows.isEmpty() || host < 0
                || foregroundTaskId < 0 || foregroundPackage == null || foregroundPackage.isEmpty()) {
            return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
        }
        Window target = null;
        ComponentName targetComponent = null;
        for (Window window : windows.values()) {
            if (window == null || !window.active || !window.surfaceAttached || !window.hasUsableSurface()
                    || window.area != null || window.restoringPhysicalRoot || window.user != ownerUser) {
                continue;
            }
            if (!matchesPhysicalHandoff(window.physicalHandoff, window.displayId(), window.user,
                    foregroundTaskId, window.taskToken)) {
                continue;
            }
            ComponentName component = windowTaskComponent(window);
            if (component != null && foregroundPackage.equals(component.getPackageName())) {
                target = window;
                targetComponent = component;
                break;
            }
        }
        if (target == null || targetComponent == null) {
            return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
        }
        int id = target.displayId();
        boolean movedToVirtual = false;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            if (!tasks.rootsOnDisplay(id).isEmpty()) {
                return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
            }
            List<LiveTaskCompat.Root> roots = tasks.roots();
            LiveTaskCompat.Root stageRoot = null;
            LiveTaskCompat.Root appRoot = null;
            for (LiveTaskCompat.Root root : roots) {
                if (root.displayId != 0) continue;
                if (isHostRoot(root, host) && root.token != null) {
                    stageRoot = root;
                } else if (root.id == target.taskId && root.userId == target.user
                        && target.taskToken != null && target.taskToken.equals(root.token)
                        && root.visible && root.focused
                        && root.baseActivity != null
                        && foregroundPackage.equals(root.baseActivity.getPackageName())) {
                    appRoot = root;
                }
            }
            if (stageRoot == null || appRoot == null) {
                return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
            }
            if (!recentTasks.restoreMovedTask(targetComponent, target.taskId, target.taskToken,
                    id, null, false, target.user, null, true, true)) {
                return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
            }
            LiveTaskCompat.Root arrived = ownedRoot(target, tasks.rootsOnDisplay(id), true);
            if (arrived == null) {
                return DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
            }
            movedToVirtual = true;
            rememberTask(target, arrived);
            syncWindowStatusBarInset(target, arrived);
            target.physicalHandoff = null;
            target.restorePending = false;
            if (LiveFocusPolicy.restoreTaskFocusability(
                    Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT)) {
                recentTasks.restoreFocusability(arrived.token);
            }
            if (power != null) power.focus(id);
            focusedDisplay = -1;
            final int expectedHostId = stageRoot.id;
            final Object expectedHostToken = stageRoot.token;
            boolean stageFront = LiveTaskHandoff.bringHostStageToFront(expectedHostId, expectedHostToken,
                    () -> verifyHostStageOnMainDisplay(tasks, expectedHostId, expectedHostToken));
            Log.i("WorkbenchLive", "HOT_RETURN_PHYSICAL display=" + id + " task=" + arrived.id
                    + " stage=" + expectedHostId + " stageFront=" + stageFront);
            IStageSession client = playerSession;
            if (stageFront && client != null) {
                try { client.onGestureReturn(id); }
                catch (android.os.RemoteException | RuntimeException ignored) {
                    // A failed callback must not launch the already visible host a second time.
                }
            }
            return stageFront
                    ? DesktopGestureMonitor.HotReturnResult.HANDLED
                    : DesktopGestureMonitor.HotReturnResult.FALLBACK_MOVED;
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Hot return from physical display failed display=" + id, error);
            if (!movedToVirtual) {
                try {
                    LiveTaskCompat check = LiveTaskCompat.connect();
                    if (ownedRoot(target, check.rootsOnDisplay(id), true) != null) {
                        movedToVirtual = true;
                    }
                } catch (Exception | LinkageError ignored) {}
            }
            return movedToVirtual
                    ? DesktopGestureMonitor.HotReturnResult.FALLBACK_MOVED
                    : DesktopGestureMonitor.HotReturnResult.FALLBACK_UNMOVED;
        }
    }

    private LiveTaskCompat.Root verifyHostStageOnMainDisplay(LiveTaskCompat tasks, int expectedHostId,
            Object expectedHostToken) throws ReflectiveOperationException {
        for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(0)) {
            if (isHostRoot(root, expectedHostId)
                    && expectedHostToken != null && expectedHostToken.equals(root.token)) {
                return root;
            }
        }
        return null;
    }

    /** Move one session-owned task to physical display 0 foreground so the user can view protected screens. */
    synchronized Bundle openOnPhysicalDisplay(int id) {
        handoffEpoch++;
        Bundle result = new Bundle();
        Window window = windows.get(id);
        if (window == null) {
            result.putString("detail", "当前窗口尚未打开");
            return result;
        }
        String targetPkg = windowTaskPackage(window);
        if (targetPkg == null) {
            result.putString("detail", "当前窗口信息无效");
            return result;
        }
        cancelActiveTouches(id);
        window.physicalHandoffInProgress = true;
        window.recordSelfMutation(SystemClock.uptimeMillis());
        try {
            if (!window.active) {
                ensureWindowWatchers();
                Bundle resumed = changeActive(new int[]{id}, true, false);
                syncWindowWatchers();
                if (!resumed.getBoolean("success")) {
                    String detail = resumed.getString("detail");
                    result.putString("detail", detail != null && !detail.isEmpty() ? detail : "恢复窗口状态失败");
                    return result;
                }
            }
            TaskHandoff.ForegroundResult handoff = LiveTaskHandoff.openOnPhysicalDisplay(
                    id, window.user, targetPkg, window.taskId, window.taskToken, window.inputTokens,
                    root -> isVisibleHost(root, host));
            if (!handoff.movedToMain || handoff.task == null) {
                result.putString("detail", "未找到可移出的应用窗口");
                return result;
            }
            TaskHandoff.Task moved = handoff.task;
            // Once moveToMain has submitted the move, preserve the original verified reclaim identity
            // and pending state even if post-move verification or bringing to front failed so Stage
            // can safely verify/reclaim or offer tap-to-retry without losing the moved task.
            window.consumeAppliedTopInsetToken();
            int oldTaskId = window.taskId;
            window.taskId = moved.id;
            window.taskToken = moved.token;
            orientationWatcher.trackTask(oldTaskId, moved.id);
            window.restorePending = true;
            window.recordSelfMutation(SystemClock.uptimeMillis());
            focusedDisplay = -1;
            result.putInt("taskId", moved.id);
            result.putBoolean("movedToMain", true);
            if (!handoff.broughtToFront) {
                String message = unwrapErrorMessage(handoff.failure);
                result.putString("detail", message != null && !message.isEmpty() ? message : "未能将应用置顶到原屏幕");
                Log.w("WorkbenchLive", "Open on physical display moved task but failed to bring to front display="
                        + id + " task=" + moved.id + " pkg=" + targetPkg
                        + " user=" + window.user, handoff.failure);
                return result;
            }
            window.physicalHandoff = moved;
            result.putBoolean("success", true);
            Log.i("WorkbenchLive", "OPEN_ON_PHYSICAL display=" + id + " task=" + moved.id
                    + " pkg=" + targetPkg + " user=" + window.user);
        } catch (Exception | LinkageError error) {
            String message = unwrapErrorMessage(error);
            result.putString("detail", message != null && !message.isEmpty() ? message : "暂时无法在原屏幕打开");
            Log.w("WorkbenchLive", "Open on physical display failed display=" + id, error);
        } finally {
            window.physicalHandoffInProgress = false;
            window.recordSelfMutation(SystemClock.uptimeMillis());
        }
        return result;
    }

    private static String unwrapErrorMessage(Throwable error) {
        if (error == null) return null;
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage();
    }

    private void handoffTasksForBackground() {
        if (!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) return;
        handoffEpoch++;
        backgroundHandoffInFlight = true;
        long now = SystemClock.uptimeMillis();
        for (Window window : windows.values()) window.recordSelfMutation(now);
        boolean handedOff = false;
        try {
            Map<Integer, Integer> owned = new java.util.HashMap<>();
            java.util.Set<Object> inputTokens = new java.util.HashSet<>();
            for (Window window : windows.values()) {
                window.consumeAppliedTopInsetToken();
                owned.put(window.displayId(), window.user);
                inputTokens.addAll(window.inputTokens);
            }
            if (!owned.isEmpty()) {
                handedOff = true;
                // Keep paused side-rail tasks hidden while moving them behind display 0;
                // returnBehind clears hidden and restores inputTokens only after ordering them
                // behind the foreground task, avoiding spurious onRestart/onStart splash ads.
                LiveTaskHandoff.returnBehind(owned, inputTokens);
                Log.i("WorkbenchLive", "BACKGROUND_HANDOFF displays=" + owned.keySet());
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to hand off tasks for background", error);
            try {
                LiveWindowActivity.Result restored = LiveWindowActivity.restoreForBackground(
                        new ArrayList<LiveWindowActivity.Window>(windows.values()), new LiveTaskVisibility());
                if (!restored.success) {
                    Log.w("WorkbenchLive", "Unable to release paused tasks for background: " + restored.detail);
                }
            } catch (Exception | LinkageError restoreError) {
                Log.w("WorkbenchLive", "Fallback paused-task restore failed", restoreError);
            }
        } finally {
            backgroundHandoffInFlight = false;
            long endNow = SystemClock.uptimeMillis();
            if (handedOff) lastBackgroundHandoffEndUptimeMs = endNow;
            for (Window window : windows.values()) window.recordSelfMutation(endNow);
        }
    }

    private List<LiveTaskCompat.Root> parkedTaskSnapshot(boolean presented) {
        if (!presented && !windows.isEmpty()) {
            List<LiveTaskCompat.Root> snapshot = java.util.Collections.emptyList();
            try {
                snapshot = LiveTaskCompat.connect().roots();
                for (Window window : windows.values()) {
                    LiveTaskCompat.Root root = ownedRoot(window, snapshot);
                    if (root != null) rememberTask(window, root);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                Log.w("WorkbenchLive", "Unable to read tasks before parking display surfaces", error);
            }
            handoffTasksForBackground();
            return snapshot;
        }
        return java.util.Collections.emptyList();
    }

    private ReclaimOutcome resumePresentation(Window window, boolean deferWhenHostHidden,
                                              boolean handoffSettling, long[] revealAtNanos) throws Exception {
        if (!window.surfaceAttached) {
            // If the host recreated its TextureView, rebind() will supply the new queue
            // and finish any task recovery while keeping this display.
            if (!window.surface.isValid()) return ReclaimOutcome.PRESENT;
            if (revealAtNanos != null && revealAtNanos.length > 0 && revealAtNanos[0] == 0L) {
                revealAtNanos[0] = System.nanoTime();
            }
            window.display.setSurface(window.surface);
            window.surfaceAttached = true;
        }
        if (!window.restorePending) return ReclaimOutcome.PRESENT;

        LiveTaskCompat tasks = LiveTaskCompat.connect();
        boolean canReclaim = isHostVisible(tasks) && !(deferWhenHostHidden && handoffSettling);
        ReclaimOutcome outcome = reclaimWindowTask(window, tasks, canReclaim, revealAtNanos);
        if (outcome == ReclaimOutcome.HOST_NOT_VISIBLE && deferWhenHostHidden) return outcome;
        if (outcome != ReclaimOutcome.PRESENT && outcome != ReclaimOutcome.RECLAIMED)
            throw new IllegalStateException("无法核实当前应用任务");
        window.restorePending = false;
        return outcome;
    }

    private ReclaimOutcome reclaimWindowTask(Window window, LiveTaskCompat tasks, boolean hostVisible)
            throws Exception {
        return reclaimWindowTask(window, tasks, hostVisible, null);
    }

    private ReclaimOutcome reclaimWindowTask(Window window, LiveTaskCompat tasks, boolean hostVisible,
                                             long[] revealAtNanos)
            throws Exception {
        int id = window.displayId();
        if (window.restoringPhysicalRoot) return ReclaimOutcome.MISSING;
        TaskHandoff.Task handoff = window.physicalHandoff;
        List<LiveTaskCompat.Root> destination = tasks.rootsOnDisplay(id);
        if (hostVisible) window.physicalHandoff = null;
        LiveTaskCompat.Root root = ownedRoot(window, destination);
        if (root != null) {
            rememberTask(window, root);
            syncWindowStatusBarInset(window, root);
            return pauseForPresentation(window, null) ? ReclaimOutcome.PRESENT : ReclaimOutcome.MISSING;
        }
        if (destination.isEmpty()) {
            if (!hostVisible) return ReclaimOutcome.HOST_NOT_VISIBLE;
            ComponentName component = windowTaskComponent(window);
            boolean hotPhysicalReturn = matchesPhysicalHandoff(
                    handoff, id, window.user, window.taskId, window.taskToken);
            if (component != null && recentTasks.restoreMovedTask(
                    component, window.taskId, window.taskToken, id, window.area, !window.active, window.user,
                    revealAtNanos, hotPhysicalReturn)) {
                root = ownedRoot(window, tasks.rootsOnDisplay(id), true);
                if (root != null) {
                    rememberTask(window, root);
                    syncWindowStatusBarInset(window, root);
                    // The Stage requests focus after the restore reply. Waking the
                    // display here can black out the game during Surface reattachment.
                    if (window.active && LiveFocusPolicy.restoreTaskFocusability(
                            Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT)) {
                        recentTasks.restoreFocusability(root.token);
                    }
                    Log.i("WorkbenchLive", "STAGE_RECLAIM display=" + id + " task=" + root.id);
                    return pauseForPresentation(window, root.token) ? ReclaimOutcome.RECLAIMED : ReclaimOutcome.MISSING;
                }
            } else if (component != null && matchesPhysicalHandoff(handoff, id, window.user, window.taskId, window.taskToken)) {
                if (!window.active || !window.hasUsableSurface()) {
                    window.physicalHandoff = handoff;
                    return ReclaimOutcome.MISSING;
                }
                List<LiveTaskCompat.Root> roots = tasks.roots();
                if (physicalRootFinishing(handoff, roots)) {
                    // Stage can resume before the exiting task has left display 0. Keep the
                    // exact identity for the bounded resume retry, never launch over it.
                    window.physicalHandoff = handoff;
                    return ReclaimOutcome.MISSING;
                }
                if (!canReopenPhysicalRoot(handoff, component.getPackageName(), roots))
                    return ReclaimOutcome.MISSING;
                if (!window.recovery.tryBeginFocusRecovery(SystemClock.uptimeMillis())) {
                    window.physicalHandoff = handoff;
                    return ReclaimOutcome.MISSING;
                }
                // A root Back can finish the task outright. Reuse this display, never another
                // same-package task, and keep the potentially slow cold launch off the Binder lock.
                String windowId = window.windowId;
                window.restoringPhysicalRoot = true;
                recoveryScheduler.execute(() -> recoverEmptyDisplay(id, window, windowId, -1,
                        "PHYSICAL_ROOT_RESTORE", handoff));
            }
        }
        return ReclaimOutcome.MISSING;
    }

    static boolean matchesPhysicalHandoff(TaskHandoff.Task handoff, int displayId, int user, int taskId, Object token) {
        return handoff != null && handoff.display == displayId && handoff.user == user
                && handoff.id == taskId && handoff.token != null && handoff.token.equals(token);
    }

    static boolean physicalRootFinishing(TaskHandoff.Task handoff, List<LiveTaskCompat.Root> roots) {
        for (LiveTaskCompat.Root root : roots) {
            if (root.id == handoff.id && root.displayId == 0 && root.userId == handoff.user
                    && handoff.token.equals(root.token) && root.topActivity == null) return true;
        }
        return false;
    }

    static boolean canReopenPhysicalRoot(TaskHandoff.Task handoff, String pkg, List<LiveTaskCompat.Root> roots) {
        if (handoff == null || handoff.token == null || handoff.id < 0 || handoff.display <= 0
                || pkg == null || roots == null) return false;
        for (LiveTaskCompat.Root root : roots) {
            if (root.displayId == handoff.display || root.id == handoff.id || handoff.token.equals(root.token))
                return false;
            if (root.userId == handoff.user && ((root.baseActivity != null && pkg.equals(root.baseActivity.getPackageName()))
                    || (root.topActivity != null && pkg.equals(root.topActivity.getPackageName())))) return false;
        }
        return true;
    }

    private boolean pauseForPresentation(Window window, Object reclaimedToken) {
        if (window.active || !PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) return true;
        try {
            Object reveal = reclaimedToken != null && window.area == null && window.surfaceAttached
                    && StageReclaimPolicy.needsRevealBeforePause(Build.MANUFACTURER, Build.DEVICE,
                            Build.VERSION.SDK_INT, window.restorePending) ? reclaimedToken : null;
            LiveWindowActivity.Result paused = LiveWindowActivity.reapplyActive(
                    new ArrayList<LiveWindowActivity.Window>(windows.values()),
                    new int[]{window.displayId()}, false, new LiveTaskVisibility(reveal));
            if (paused.success) return true;
            // A failed hide may roll back to an active window.
            if (window.active && stagePresented) ensureWindowWatchers();
            window.restorePending = true;
            Log.w("WorkbenchLive", "Unable to restore paused presentation: " + paused.detail);
        } catch (Exception | LinkageError error) {
            window.restorePending = true;
            Log.w("WorkbenchLive", "Unable to restore paused presentation", error);
        }
        return false;
    }

    private static LiveTaskCompat.Root ownedRoot(Window window, List<LiveTaskCompat.Root> roots) {
        return ownedRoot(window, roots, window.restorePending);
    }

    private static LiveTaskCompat.Root ownedRoot(Window window, List<LiveTaskCompat.Root> roots,
                                                 boolean requireExactIfKnown) {
        String taskPkg = windowTaskPackage(window);
        if (taskPkg == null) return null;
        if (!PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT)) {
            LiveTaskCompat.Root candidate = null;
            boolean ambiguous = false;
            for (LiveTaskCompat.Root root : roots) {
                if (root.displayId != window.displayId() || root.userId != window.user
                        || root.baseActivity == null
                        || !taskPkg.equals(root.baseActivity.getPackageName())) continue;
                if (root.id == window.taskId) return root;
                if (candidate != null) ambiguous = true;
                candidate = root;
            }
            return ambiguous ? null : candidate;
        }
        return matchOwnedRoot(
                window.displayId(),
                window.user,
                taskPkg,
                window.taskId,
                window.taskToken,
                requireExactIfKnown,
                roots,
                root -> root.baseActivity == null ? null : root.baseActivity.getPackageName());
    }

    static LiveTaskCompat.Root matchOwnedRoot(int displayId, int userId, String packageName,
                                              int expectedTaskId, Object expectedToken,
                                              boolean requireExactIfKnown,
                                              List<LiveTaskCompat.Root> roots,
                                              LiveTaskHandoff.PackageResolver packageResolver) {
        if (packageName == null || roots == null || packageResolver == null) return null;
        boolean hasExpectedId = expectedTaskId >= 0;
        boolean hasExpectedToken = expectedToken != null;
        if (requireExactIfKnown && hasExpectedId != hasExpectedToken) return null;
        boolean hasExpectedIdentity = hasExpectedId && hasExpectedToken;
        LiveTaskCompat.Root found = null;
        boolean ambiguous = false;
        for (LiveTaskCompat.Root root : roots) {
            if (root == null || root.displayId != displayId || root.userId != userId || root.token == null) continue;
            if (!packageName.equals(packageResolver.packageName(root))) continue;
            if (hasExpectedIdentity) {
                if (root.id == expectedTaskId && Objects.equals(expectedToken, root.token)) {
                    return root;
                }
                if (requireExactIfKnown) continue;
            }
            if (found != null) ambiguous = true;
            found = root;
        }
        if (requireExactIfKnown && hasExpectedIdentity) return null;
        return ambiguous ? null : found;
    }

    private void rememberTask(Window window, LiveTaskCompat.Root task) {
        int previous = window.taskId;
        window.taskId = task.id;
        window.taskToken = task.token;
        if (task.baseActivity != null) {
            String basePkg = task.baseActivity.getPackageName();
            String launchPkg = windowPackageName(window);
            if (LiveLaunchPolicy.matchesRuntimePackage(launchPkg, basePkg)) {
                window.taskPackage = basePkg;
            }
        }
        window.recordSelfMutation(SystemClock.uptimeMillis());
        orientationWatcher.trackTask(previous, task.id);
    }

    private void onTrackedTaskEvent(int taskId, int reportedDisplayId,
                                    ExternalTaskActivationPolicy.EventKind kind) {
        if (taskId < 0 || !stagePresented || backgroundHandoffInFlight) return;
        PendingExternalActivation existing = pendingExternalActivations.get(taskId);
        if (existing != null) {
            existing.merge(kind);
            return;
        }
        PendingExternalActivation created = new PendingExternalActivation(kind);
        PendingExternalActivation raced = pendingExternalActivations.putIfAbsent(taskId, created);
        if (raced != null) {
            raced.merge(kind);
            return;
        }
        try {
            recoveryScheduler.schedule(() -> {
                PendingExternalActivation entry = pendingExternalActivations.remove(taskId);
                if (entry != null) {
                    processExternalTaskActivation(taskId, entry.kind, entry.receivedAtMs);
                }
            }, ExternalTaskActivationPolicy.EVENT_COALESCE_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (RuntimeException rejected) {
            pendingExternalActivations.remove(taskId, created);
        }
    }

    private void processExternalTaskActivation(int taskId, ExternalTaskActivationPolicy.EventKind kind, long receivedAtMs) {
        synchronized (handoffLock) {
            final Window target;
            final ExternalTaskActivationPolicy.WindowState state;
            final boolean presentedSnapshot;
            final boolean handoffInFlightSnapshot;
            final int focusedSnapshot;
            final long startEpoch;
            final ComponentName targetComponent;
            final LiveCanvasArea targetArea;
            final int targetUser;
            final java.util.Set<Object> targetInputTokens;
            synchronized (this) {
                target = findWindowByTaskId(taskId);
                presentedSnapshot = stagePresented;
                handoffInFlightSnapshot = backgroundHandoffInFlight;
                focusedSnapshot = focusedDisplay;
                startEpoch = handoffEpoch;
                if (target == null || !presentedSnapshot || handoffInFlightSnapshot) return;
                targetComponent = windowTaskComponent(target);
                if (targetComponent == null) return;
                targetArea = target.area;
                targetUser = target.user;
                targetInputTokens = new java.util.HashSet<>(target.inputTokens);
                state = new ExternalTaskActivationPolicy.WindowState(
                        target.windowId, target.displayId(), targetComponent.getPackageName(),
                        target.user, target.taskId, target.taskToken, target.active,
                        target.surfaceAttached && target.hasUsableSurface(),
                        target.restorePending, target.restoringPhysicalRoot,
                        target.physicalHandoff != null, target.physicalHandoffInProgress,
                        target.lastSelfMutationUptimeMs, target.lastActivationNotifyUptimeMs);
            }
            boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
            if (!ExternalTaskActivationPolicy.canProceed(
                    presentedSnapshot, handoffInFlightSnapshot, receivedAtMs, requireToken, state)) {
                return;
            }
            try {
                LiveTaskCompat tasks = LiveTaskCompat.connect();
                boolean hostVisible = isHostVisible(tasks);
                List<LiveTaskCompat.Root> allRoots = tasks.roots();
                ExternalTaskActivationPolicy.Decision decision = ExternalTaskActivationPolicy.decide(
                        presentedSnapshot, hostVisible, handoffInFlightSnapshot, focusedSnapshot,
                        kind, receivedAtMs, requireToken, state, snapshotRoots(allRoots));
                if (decision.action == ExternalTaskActivationPolicy.Action.IGNORE) return;

                if (decision.action == ExternalTaskActivationPolicy.Action.RETURN_FROM_FOCUSED) {
                    final Window source;
                    final String callerPkg;
                    synchronized (this) {
                        source = windows.get(focusedSnapshot);
                        if (source == null || source == target || handoffEpoch != startEpoch
                                || windows.get(decision.displayId) != target || !stagePresented
                                || source.user != targetUser || source.restorePending
                                || source.physicalHandoffInProgress || source.physicalHandoff != null
                                || source.restoringPhysicalRoot) return;
                        callerPkg = windowTaskPackage(source);
                    }
                    if (callerPkg == null) return;
                    Bundle result = handoffCrossAppLaunch(focusedSnapshot, source,
                            callerPkg, allRoots, tasks, decision, startEpoch);
                    if (result == null) return;
                    final IStageSession client;
                    synchronized (this) {
                        if (handoffEpoch != startEpoch || windows.get(decision.displayId) != target
                                || !stagePresented || backgroundHandoffInFlight) return;
                        target.lastActivationNotifyUptimeMs = SystemClock.uptimeMillis();
                        client = playerSession;
                    }
                    if (client != null) client.onExternalWindowActivated(decision.displayId,
                            decision.windowId, result.getBoolean("handoffResumed"),
                            result.getLong("handoffFrameAfterNanos"));
                    return;
                }

                if (decision.action == ExternalTaskActivationPolicy.Action.RECLAIM_HIDDEN_AND_SELECT) {
                    final IStageSession client;
                    final long frameAfterNanos;
                    final LiveTaskCompat.Root arrivedRoot;
                    synchronized (this) {
                        if (handoffEpoch != startEpoch || windows.get(decision.displayId) != target
                                || !stagePresented || backgroundHandoffInFlight || target.restorePending
                                || target.restoringPhysicalRoot || target.physicalHandoff != null
                                || target.physicalHandoffInProgress || !target.hasUsableSurface()
                                || target.active || target.taskId != decision.taskId
                                || (requireToken && !Objects.equals(target.taskToken, decision.taskToken))
                                || !isHostVisible(tasks)) {
                            return;
                        }
                        boolean moved = recentTasks.moveHiddenTaskToEmptyOwnedDisplay(
                                targetComponent, decision.taskId, decision.taskToken,
                                0, decision.displayId, targetArea, targetUser);
                        if (!moved) return;
                        LiveTaskCompat.Root found = null;
                        for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(decision.displayId)) {
                            if (root.id == decision.taskId && root.userId == targetUser
                                    && root.baseActivity != null
                                    && targetComponent.getPackageName().equals(root.baseActivity.getPackageName())
                                    && (!requireToken || Objects.equals(decision.taskToken, root.token))) {
                                found = root;
                                break;
                            }
                        }
                        arrivedRoot = found;
                        if (PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                            Object primaryToken = arrivedRoot != null ? arrivedRoot.token : decision.taskToken;
                            if (primaryToken != null) {
                                try { recentTasks.restoreFocusability(primaryToken); }
                                catch (Exception | LinkageError ignored) {}
                            }
                            for (Object token : targetInputTokens) {
                                if (token != null && !token.equals(primaryToken)) {
                                    try { recentTasks.restoreFocusability(token); }
                                    catch (Exception | LinkageError ignored) {}
                                }
                            }
                        }
                        if (arrivedRoot != null) rememberTask(target, arrivedRoot);
                        target.active = true;
                        long now = SystemClock.uptimeMillis();
                        target.recordSelfMutation(now);
                        target.lastActivationNotifyUptimeMs = now;
                        focusedDisplay = -1;
                        focusGeneration++;
                        if (power != null) power.focus(decision.displayId);
                        ensureWindowWatchers();
                        frameAfterNanos = System.nanoTime();
                        client = playerSession;
                    }
                    syncWindowStatusBarInset(target, arrivedRoot);
                    Log.i("WorkbenchLive", "EXTERNAL_TASK_RECLAIM display=" + decision.displayId
                            + " window=" + decision.windowId + " task=" + decision.taskId + " event=" + kind);
                    if (client != null) {
                        try {
                            client.onExternalWindowActivated(
                                    decision.displayId, decision.windowId, true, frameAfterNanos);
                        } catch (Exception ignored) {}
                    }
                    return;
                }

                if (decision.action == ExternalTaskActivationPolicy.Action.SELECT_IN_PLACE) {
                    boolean resumed = false;
                    long frameAfterNanos = System.nanoTime();
                    final IStageSession client;
                    synchronized (this) {
                        if (handoffEpoch != startEpoch || windows.get(decision.displayId) != target
                                || !stagePresented || backgroundHandoffInFlight || target.restorePending
                                || target.restoringPhysicalRoot || target.physicalHandoff != null
                                || target.physicalHandoffInProgress || target.taskId != decision.taskId
                                || (requireToken && !Objects.equals(target.taskToken, decision.taskToken))) {
                            return;
                        }
                        if (target.lastSelfMutationUptimeMs != state.lastSelfMutationUptimeMs
                                || target.active != state.active || focusedDisplay != focusedSnapshot) return;
                        if (decision.needsResume && !target.active) {
                            ensureWindowWatchers();
                            Bundle wake = changeActive(new int[]{decision.displayId}, true, true, false);
                            syncWindowWatchers();
                            if (!wake.getBoolean("success")) return;
                            resumed = true;
                            frameAfterNanos = System.nanoTime();
                        }
                        long now = SystemClock.uptimeMillis();
                        target.recordSelfMutation(now);
                        target.lastActivationNotifyUptimeMs = now;
                        if (power != null) power.focus(decision.displayId);
                        client = playerSession;
                    }
                    Log.i("WorkbenchLive", "EXTERNAL_TASK_SELECT display=" + decision.displayId
                            + " window=" + decision.windowId + " task=" + decision.taskId
                            + " resumed=" + resumed + " event=" + kind);
                    if (client != null) {
                        try {
                            client.onExternalWindowActivated(
                                    decision.displayId, decision.windowId, resumed, frameAfterNanos);
                        } catch (Exception ignored) {}
                    }
                }
            } catch (Exception | LinkageError error) {
                Log.w("WorkbenchLive", "Unable to handle external task activation task=" + taskId, error);
            }
        }
    }

    private Window findWindowByTaskId(int taskId) {
        if (taskId < 0) return null;
        for (Window window : windows.values()) {
            if (window != null && window.taskId == taskId) return window;
        }
        return null;
    }
    private Bundle changeActive(int[] displayIds,boolean active,boolean wake){
        return changeActive(displayIds,active,wake,false);
    }
    private Bundle changeActive(int[] displayIds,boolean active,boolean wake,boolean force){
        if(!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)){
            Bundle unsupported=new Bundle();
            unsupported.putBoolean("success",active);
            unsupported.putString("detail",active?"当前系统版本保持窗口活跃":"当前系统版本不支持暂停侧栏窗口");
            return unsupported;
        }
        if(!active&&displayIds!=null)for(int id:displayIds)cancelActiveTouches(id);
        long mutationStart = SystemClock.uptimeMillis();
        if (displayIds != null) {
            for (int id : displayIds) {
                Window w = windows.get(id);
                if (w != null) w.recordSelfMutation(mutationStart);
            }
        }
        // Wake sleeping owned virtual displays before applying task reveal transitions so
        // WindowManager / SurfaceFlinger does not drop or stall the first post-wake frame.
        if(active&&wake&&power!=null&&displayIds!=null){
            for(int id:displayIds)if(windows.containsKey(id))power.focus(id);
        }
        LiveWindowActivity.Result changed;
        try{
            int[] target=displayIds==null?null:displayIds.clone();
            List<LiveWindowActivity.Window> list=new ArrayList<LiveWindowActivity.Window>(windows.values());
            LiveTaskVisibility visibility = new LiveTaskVisibility(null,null,windows);
            if (active && stagePresented && !force) {
                changed = LiveWindowActivity.resume(list, target, visibility,
                        () -> reclaimDisplacedTasksBeforeResume(target));
            } else {
                changed = force ? LiveWindowActivity.reapplyActive(list, target, active, visibility)
                        : LiveWindowActivity.setActive(list, target, active, visibility);
            }
        }catch(Exception|LinkageError error){
            Throwable cause=error;while(cause.getCause()!=null)cause=cause.getCause();
            changed=new LiveWindowActivity.Result(false,"窗口状态事务不可用："+cause);
        }
        Bundle result=new Bundle();result.putBoolean("success",changed.success);result.putString("detail",changed.detail);
        result.putBoolean("stateChanged",changed.stateChanged);
        int[] changedDisplays=changed.changedDisplays();
        if(changed.success||changedDisplays.length>0)result.putIntArray("changedDisplays",changedDisplays);
        int[] emptyDisplays=changed.emptyDisplays();
        int[] missing=changed.missingDisplays();
        if(!changed.success&&(emptyDisplays.length>0||missing.length>0)){
            result.putIntArray("emptyDisplays",emptyDisplays);
            result.putIntArray("missingDisplays",missing);
        }
        if (changed.emptyDisplay > 0 && wake && canPresentInput(changed.emptyDisplay)) {
            Window window = windows.get(changed.emptyDisplay);
            if (!window.active) result.putString("emptyWindowId", window.windowId);
        }
        if(changed.success&&active&&wake&&power!=null)for(int id:displayIds)if(windows.containsKey(id))power.focus(id);
        long mutationEnd = SystemClock.uptimeMillis();
        if (displayIds != null) {
            for (int id : displayIds) {
                Window w = windows.get(id);
                if (w != null) w.recordSelfMutation(mutationEnd);
            }
        }
        Log.i("WorkbenchLive","SET_ACTIVE active="+active+" success="+changed.success+" "+changed.detail);
        return result;
    }
    private void restoreBeforeHandoff(List<Window> candidates){
        List<Integer> paused=new ArrayList<>();
        for(Window window:candidates)if(!window.active)paused.add(window.displayId());
        if(paused.isEmpty())return;
        int[] displays=new int[paused.size()];for(int i=0;i<displays.length;i++)displays[i]=paused.get(i);
        Bundle restored=changeActive(displays,true,false);
        if(!restored.getBoolean("success")){
            int[] empty=restored.getIntArray("emptyDisplays");
            if(empty!=null&&empty.length>0){
                int[] surviving=new int[displays.length];
                int count=0;
                for(int id:displays){
                    boolean missing=false;
                    for(int emptyId:empty)if(emptyId==id){missing=true;break;}
                    if(!missing)surviving[count++]=id;
                }
                if(count>0)restored=changeActive(java.util.Arrays.copyOf(surviving,count),true,false);
            }
        }
        if(!restored.getBoolean("success"))Log.w("WorkbenchLive","Unable to restore paused tasks before handoff: "+restored.getString("detail"));
    }

    /** Return one owned window to the background without terminating any application tasks. */
    synchronized boolean returnWindow(int id, String expectedWindowId) {
        handoffEpoch++;
        hibernateEpoch++;
        if (id <= 0 || expectedWindowId == null || expectedWindowId.isEmpty()) return false;
        Window window = windows.get(id);
        if (window == null) {
            StageReclaimPolicy.HibernationState.Entry<Window> hibernated =
                    windowState.findHibernated(id, expectedWindowId);
            if (hibernated != null) {
                dropHibernatedWindow(hibernated.window, false);
                Log.i("WorkbenchLive", "RETURN_HIBERNATED oldDisplay=" + id + " window=" + expectedWindowId);
                return true;
            }
            windowState.clearDropped(expectedWindowId);
            return !windowState.containsWindowId(expectedWindowId);
        }
        if (!expectedWindowId.equals(window.windowId)) return false;
        cancelActiveTouches(id);
        if (!clearWindowStatusBarInset(window, id)) return false;
        Map<Integer, Integer> owned = java.util.Collections.singletonMap(id, window.user);
        LegacyHandoff legacy = null;
        try {
            if (PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                if (!window.active && !changeActive(new int[]{id}, true, false).getBoolean("success"))
                    return false;
                LiveTaskHandoff.returnBehind(owned, window.inputTokens);
            } else {
                legacy = prepareLegacyHandoff(owned, true);
                if (!legacy.success) return false;
            }
            return LiveStageCleanup.WINDOW_RETURNED.equals(remove(id, false));
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to return window display=" + id, error);
            return false;
        } finally {
            if (legacy != null) restoreLegacyForeground(legacy);
        }
    }

    synchronized String remove(int id) {
        handoffEpoch++;
        return remove(id,true);
    }

    /** Non-destructive release for a verified-empty display: never removes tasks or force-stops apps. */
    synchronized Bundle releaseEmpty(int id) {
        Bundle result = new Bundle();
        Window window = windows.get(id);
        if (window == null) {
            StageReclaimPolicy.HibernationState.Entry<Window> hibernated = windowState.findHibernated(id, null);
            if (hibernated != null) {
                dropHibernatedWindow(hibernated.window, false);
                Log.i("WorkbenchLive", "RELEASE_EMPTY_HIBERNATED oldDisplay=" + id
                        + " window=" + hibernated.windowId);
                result.putBoolean("success", true);
                result.putBoolean("released", true);
                result.putBoolean("alreadyRemoved", false);
                return result;
            }
        }
        EmptyDisplayRecovery.ReleaseStatus status = EmptyDisplayRecovery.releaseIfEmpty(
                new EmptyDisplayRecovery.ReleaseBackend() {
                    @Override public boolean ownsDisplay() {
                        return window != null;
                    }

                    @Override public boolean isDisplayEmpty() throws Exception {
                        return LiveTaskCompat.connect().rootsOnDisplay(id).isEmpty();
                    }

                    @Override public boolean clearInset() {
                        if (window == null) return true;
                        Object appliedToken = window.appliedInsetToken;
                        if (appliedToken == null) return true;
                        if (clearWindowStatusBarInset(window, id)) return true;
                        // Task may already be gone; drop only local tracking when no task lives on this display.
                        LiveTaskTransaction.untrackTopInset(appliedToken);
                        window.consumeAppliedTopInsetToken();
                        return true;
                    }

                    @Override public void releaseDisplayOnly() {
                        cancelActiveTouches(id);
                        touchTracker.forget(id);
                        windowState.removeLive(id);
                        cancelPostResizeRecovery(window);
                        if (focusedDisplay == id) focusedDisplay = -1;
                        if (power != null) power.forget(id);
                        orientationWatcher.forget(window.taskId);
                        secureWindowWatcher.untrackDisplay(id);
                        unregisterIdleWindowWatchers();
                        if (window.surfaceAttached) {
                            try { window.display.setSurface(null); } catch (Exception ignored) {}
                            window.surfaceAttached = false;
                        }
                        try { window.display.release(); }
                        finally {
                            if (window.area != null) window.area.close();
                            window.surface.release();
                        }
                        Log.i("WorkbenchLive", "RELEASE_EMPTY display=" + id + " window=" + window.windowId);
                    }
                });
        if (status == EmptyDisplayRecovery.ReleaseStatus.RELEASED
                || status == EmptyDisplayRecovery.ReleaseStatus.ALREADY_REMOVED) {
            result.putBoolean("success", true);
            result.putBoolean("released", status == EmptyDisplayRecovery.ReleaseStatus.RELEASED);
            result.putBoolean("alreadyRemoved", status == EmptyDisplayRecovery.ReleaseStatus.ALREADY_REMOVED);
            return result;
        }
        result.putBoolean("success", false);
        if (status == EmptyDisplayRecovery.ReleaseStatus.OCCUPIED) {
            result.putBoolean("occupied", true);
            result.putString("detail", "显示器已重新出现应用任务");
            Log.i("WorkbenchLive", "RELEASE_EMPTY_ABORTED display=" + id + " reason=occupied");
        } else {
            result.putString("detail", "无法核实显示器为空");
            Log.w("WorkbenchLive", "RELEASE_EMPTY_ABORTED display=" + id + " reason=" + status);
        }
        return result;
    }
