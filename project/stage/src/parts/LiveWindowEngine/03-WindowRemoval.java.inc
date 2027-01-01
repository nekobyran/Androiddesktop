    private String remove(int id,boolean keepHost) {
        return remove(id,keepHost,false);
    }
    private String remove(int id,boolean keepHost,boolean force) {
        boolean effectiveForce = force && PlatformCapabilities.usesLegacyForcedCleanup(Build.VERSION.SDK_INT);
        if (effectiveForce && !keepHost) return forceRemove(id);
        cancelActiveTouches(id);
        touchTracker.forget(id);
        Window window=windows.get(id);
        if (window == null) {
            StageReclaimPolicy.HibernationState.Entry<Window> hibernatedEntry = windowState.findHibernated(id, null);
            if (hibernatedEntry != null) {
                Window hibernated = hibernatedEntry.window;
                if (keepHost) {
                    String targetPackage = windowTaskPackage(hibernated);
                    boolean sharedTask = false;
                    if (hibernated.taskId >= 0) {
                        for (Window other : windowState.allWindows()) {
                            if (other != hibernated && other.taskId == hibernated.taskId) {
                                sharedTask = true;
                                break;
                            }
                        }
                    }
                    if (!sharedTask && hibernated.taskId >= 0 && targetPackage != null
                            && !TaskTerminationPolicy.isProtectedWorkbenchPackage(targetPackage)) {
                        LiveTaskTermination.removeTask(hibernated.taskId);
                    }
                    windowState.removeHibernated(hibernated.windowId);
                    orientationWatcher.forget(hibernated.taskId);
                    if (hibernated.surface != null) {
                        try { hibernated.surface.release(); } catch (Exception ignored) {}
                    }
                    Log.i("WorkbenchLive", "CLOSE_HIBERNATED oldDisplay=" + id + " window=" + hibernated.windowId);
                    return LiveStageCleanup.WINDOW_CLOSED;
                }
                dropHibernatedWindow(hibernated, false);
                Log.i("WorkbenchLive", "RETURN_HIBERNATED oldDisplay=" + id + " window=" + hibernated.windowId);
                return LiveStageCleanup.WINDOW_RETURNED;
            }
            return LiveStageCleanup.WINDOW_REMOVED;
        }
        boolean insetCleared=clearWindowStatusBarInset(window,id);
        if(!keepHost){
            if(LiveCanvasPolicy.shouldAbortDisplayReleaseOnInsetFailure(insetCleared,true)){
                Log.w("WorkbenchLive","ABORT_CLOSE display="+id+" reason=synthetic top inset removal failed");
                return LiveStageCleanup.INSET_CLEAR_FAILED;
            }
            windowState.removeLive(id);
            cancelPostResizeRecovery(window);
            if(focusedDisplay==id)focusedDisplay=-1;
            if(power!=null)power.forget(id);
            orientationWatcher.forget(window.taskId);
            secureWindowWatcher.untrackDisplay(id);
            unregisterIdleWindowWatchers();
            try { window.display.release(); }
            finally { if(window.area!=null)window.area.close();window.surface.release(); }
            if (window.additionalTarget != null) {
                recentTasks.returnedInstances.remember(window.additionalTarget, window.taskId, window.taskToken);
            }
            Log.i("WorkbenchLive","CLOSE display="+id);
            return LiveStageCleanup.WINDOW_RETURNED;
        }
        String launchPackage=windowPackageName(window);
        String targetPackage=windowTaskPackage(window);
        boolean delegated=targetPackage!=null&&!targetPackage.equals(launchPackage);
        List<TaskTerminationPolicy.PeerWindow> peers=new ArrayList<>();
        java.util.Set<Integer> remainingTaskIds=new java.util.HashSet<>();
        for(Window other:windowState.allWindows()){
            if(other==window)continue;
            String otherLaunchPkg=windowPackageName(other);
            String otherTaskPkg=windowTaskPackage(other);
            if(otherLaunchPkg!=null)peers.add(new TaskTerminationPolicy.PeerWindow(otherLaunchPkg,other.user));
            if(otherTaskPkg!=null&&!otherTaskPkg.equals(otherLaunchPkg)){
                peers.add(new TaskTerminationPolicy.PeerWindow(otherTaskPkg,other.user));
            }
            if(other.taskId>=0)remainingTaskIds.add(other.taskId);
        }
        LiveTaskTermination.Result terminated=LiveTaskTermination.terminate(
                id,targetPackage,window.user,window.taskId,peers,remainingTaskIds,!delegated);
        if(!insetCleared&&terminated.needsFallbackHandoff){
            insetCleared=clearWindowStatusBarInset(window,id);
        }
        if(LiveCanvasPolicy.shouldAbortDisplayReleaseOnInsetFailure(insetCleared,terminated.needsFallbackHandoff)){
            Log.w("WorkbenchLive","ABORT_CLOSE display="+id+" pkg="+targetPackage
                    +" reason=inset removal and task termination both failed; keeping display for retry");
            return LiveStageCleanup.INSET_CLEAR_FAILED;
        }
        if(!insetCleared&&!terminated.needsFallbackHandoff){
            // Task was terminated/removed so no live container can escape to Display 0; drop stale token.
            Object staleToken=window.consumeAppliedTopInsetToken();
            if(staleToken!=null)LiveTaskTransaction.untrackTopInset(staleToken);
            if(window.taskToken!=null)LiveTaskTransaction.untrackTopInset(window.taskToken);
        }
        LegacyHandoff legacyHandoff = null;
        if (terminated.needsFallbackHandoff && !PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
            legacyHandoff = prepareLegacyHandoff(java.util.Collections.singletonMap(id, window.user), false);
            if (!legacyHandoff.success) {
                Log.w("WorkbenchLive", "Legacy single-window handoff failed; releasing display best effort display=" + id);
            }
        } else if (terminated.needsFallbackHandoff) {
            // Keep ownership, watchers and the surface intact if a live PiP prevents release.
            try { LiveTaskHandoff.returnBehind(java.util.Collections.singletonMap(id,window.user),window.inputTokens); }
            catch (LiveTaskHandoff.PinnedTaskBlocked blocked) {
                Log.w("WorkbenchLive", "Keeping pinned window display=" + id, blocked);
                return blocked.getMessage();
            } catch (Exception | LinkageError error) {
                Log.w("WorkbenchLive","Unable to return remaining task behind host",error);
            }
        }
        windowState.removeLive(id);
        cancelPostResizeRecovery(window);
        if(focusedDisplay==id)focusedDisplay=-1;
        if(power!=null)power.forget(id);
        orientationWatcher.forget(window.taskId);
        secureWindowWatcher.untrackDisplay(id);
        unregisterIdleWindowWatchers();
        if (window.surfaceAttached) {
            try { window.display.setSurface(null); } catch (Exception ignored) {}
            window.surfaceAttached = false;
        }
        try { window.display.release(); }
        finally { if(window.area!=null)window.area.close();window.surface.release(); }
        if (legacyHandoff != null) restoreLegacyForeground(legacyHandoff);
        Log.i("WorkbenchLive","CLOSE display="+id+" pkg="+targetPackage+" user="+window.user
                +" removedTasks="+terminated.removedTasks+" forceStopped="+terminated.forceStopped
                +" fallbackHandoff="+terminated.needsFallbackHandoff);
        return "应用已关闭";
    }

    private String forceRemove(int id) {
        if (!PlatformCapabilities.usesLegacyForcedCleanup(Build.VERSION.SDK_INT)) {
            return remove(id, false, false);
        }
        Window window = windows.get(id);
        if (window == null) return LiveStageCleanup.WINDOW_REMOVED;
        try { cancelActiveTouches(id); } catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Force touch cleanup failed", error); }
        touchTracker.forget(id);
        windowState.removeLive(id);
        try { cancelPostResizeRecovery(window); } catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Force resize cleanup failed", error); }
        if (focusedDisplay == id) focusedDisplay = -1;
        if (power != null) power.forget(id);
        orientationWatcher.forget(window.taskId);
        secureWindowWatcher.untrackDisplay(id);
        unregisterIdleWindowWatchers();
        try { window.display.release(); } catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Force display release failed", error); }
        if (window.area != null) {
            try { window.area.close(); } catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Force area release failed", error); }
        }
        try { window.surface.release(); } catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Force surface release failed", error); }
        Log.i("WorkbenchLive", "FORCE_CLOSE display=" + id);
        return LiveStageCleanup.WINDOW_RETURNED;
    }

    Bundle memory() {
        java.util.Set<String> packages = new java.util.LinkedHashSet<>();
        for (Window window : windows.values()) {
            String pkg = windowTaskPackage(window);
            if (pkg != null) packages.add(pkg);
        }
        return MemorySampler.sample(context, packages);
    }

    // A manual refresh supplies a fresh handle for the same queue. Detaching first
    // can power the display off and stop the app even if both calls run back to back.
    synchronized boolean refreshSurface(int id,String windowId,Surface surface){
        Window w=windows.get(id);
        if(w==null||!w.windowId.equals(windowId)||!canPresentInput(id)||!w.active
                ||!w.hasUsableSurface()||surface==null||!surface.isValid())return false;
        w.display.setSurface(surface);
        Surface old=w.surface;
        w.surface=surface;
        old.release();
        return true;
    }

    synchronized Bundle rebind(String component,Surface surface){
        Bundle result=new Bundle();boolean adopted=false;
        hibernateEpoch++;
        try{
            if(surface==null||!surface.isValid())throw new IllegalArgumentException("画面 Surface 不可用");
            for(Window w:windows.values())if(w.windowId.equals(component)){
                cancelActiveTouches(w.displayId());
                if (w.surfaceAttached) {
                    w.display.setSurface(null);
                    w.surfaceAttached = false;
                }
                long[] revealAtNanos = { System.nanoTime() };
                if (stagePresented) {
                    w.display.setSurface(surface);
                    w.surfaceAttached = true;
                }
                Surface old = w.surface;
                w.surface = surface;
                adopted = true;
                old.release();
                if (stagePresented) resumePresentation(w, false, false, revealAtNanos);
                result.putBoolean("success",true);result.putBoolean("reusedTask",true);result.putInt("displayId",w.display.getDisplay().getDisplayId());
                result.putLong("frameAfterNanos", revealAtNanos[0]);
                result.putInt("bufferEdge",w.area==null?0:w.area.bufferEdge());
                result.putString("detail","已恢复应用画面");System.out.println("REBIND display="+w.display.getDisplay().getDisplayId()+" "+component);return result;
            }
            StageReclaimPolicy.HibernationState.Entry<Window> hibernatedEntry =
                    windowState.getHibernatedByWindowId(component);
            if (hibernatedEntry != null) {
                Window hibernated = hibernatedEntry.window;
                Surface old = hibernated.surface;
                hibernated.surface = surface;
                adopted = true;
                if (old != null) old.release();
                long[] revealAtNanos = { System.nanoTime() };
                int previousDisplayId = hibernatedEntry.oldDisplayId;
                TaskHandoff.Task previousPhysicalHandoff = hibernated.physicalHandoff;
                int targetDisplayId = previousDisplayId;
                if (stagePresented) {
                    targetDisplayId = materializeHibernatedWindow(hibernated);
                    syncWindowWatchers();
                    try {
                        resumePresentation(hibernated, false, false, revealAtNanos);
                    } catch (Exception | LinkageError resumeError) {
                        rollbackMaterializedWindow(hibernated, targetDisplayId, previousDisplayId,
                                previousPhysicalHandoff);
                        throw resumeError;
                    }
                    if (hibernated.imePolicy.phoneImeFailed(imeOnPhone)) result.putBoolean("phoneImeFailed", true);
                }
                result.putBoolean("success", true);
                result.putBoolean("reusedTask", true);
                result.putInt("displayId", targetDisplayId);
                result.putLong("frameAfterNanos", revealAtNanos[0]);
                result.putInt("bufferEdge", hibernated.area == null ? 0 : hibernated.area.bufferEdge());
                result.putString("detail", "已恢复应用画面");
                System.out.println("REBIND_HIBERNATED display=" + targetDisplayId + " " + component);
                return result;
            }
            throw new IllegalStateException("应用窗口已移出");
        }catch(Exception | LinkageError e){result.putString("detail",e.toString());Log.e("WorkbenchLive","Surface rebind failed",e);return result;}
        finally{if(!adopted&&surface!=null)surface.release();}
    }

    // Resize may resume a paused window without going through setLiveWindowsActive.
    // Subscribe before it becomes visible, including when the last active peer just closed.
    private final LiveWindowActivity.BackendFactory resizeVisibility = () -> {
        ensureWindowWatchers();
        return new LiveTaskVisibility(null,null,windows);
    };

    private LiveWindowActivity.Result runResize(List<Window> owned, int[] ids,
                                                LiveWindowActivity.CheckedOperation operation) {
        LiveWindowActivity.Result result = LiveWindowActivity.runResumed(owned, ids, resizeVisibility, operation);
        if (!result.success) unregisterIdleWindowWatchers();
        return result;
    }

    Bundle resizeOne(int id,int width,int height,int density,boolean fullscreen){
        Bundle result=new Bundle();result.putBoolean("resumed",false);Window w=windows.get(id);
        try{
            if(w==null||!CanvasSize.validLiveBounds(width,height)||density<100||density>640)throw new IllegalArgumentException("窗口参数无效");
            if (!stagePresented) throw new IllegalStateException("工作台已暂离");
            boolean sizeChanged=w.width!=width||w.height!=height;
            boolean changed=sizeChanged||w.density!=density;long[] frameAfter={0};
            LiveWindowActivity.Result resized=runResize(
                    new ArrayList<>(windows.values()),new int[]{id},()->{
                        if(changed)frameAfter[0]=w.area==null
                                &&PlatformCapabilities.usesLegacySurfaceReattachOnResize(Build.VERSION.SDK_INT)
                                &&(fullscreen||sizeChanged)
                                ?reattachResizedSurface(w,width,height,density):resizeWindow(w,width,height,density);
                        w.width=width;w.height=height;w.density=density;
                        if(changed)syncWindowStatusBarInset(w,null);
                    });
            for(int display:resized.resumedDisplays())if(display==id)result.putBoolean("resumed",true);
            result.putBoolean("success",resized.success);
            result.putInt("displayId",id);
            if(resized.success&&changed){
                result.putLong("frameAfterNanos",frameAfter[0]);
                schedulePostResizeRecovery(w,id);
            }
            if(!resized.success)result.putString("detail",resized.detail);
        }catch(Exception e){result.putString("detail",e.toString());}return result;
    }
    Bundle reconfigureOne(int id,int width,int height,int density,boolean fullscreen,boolean ignoreSizeRestrictions,
                          SurfaceHandoff handoff){
        Window w=windows.get(id);
        if(w==null||!CanvasSize.validLiveBounds(width,height)||density<100||density>640){
            Bundle invalid=new Bundle();invalid.putString("detail","窗口参数无效");return invalid;
        }
        if(!stagePresented){
            Bundle parked=new Bundle();parked.putString("detail","工作台已暂离");return parked;
        }
        boolean targetIgnore=Build.VERSION.SDK_INT>=36&&ignoreSizeRestrictions&&w.area==null;
        if(Build.VERSION.SDK_INT<36||w.area!=null||w.ignoreSizeRestrictions==targetIgnore){
            return resizeOne(id,width,height,density,fullscreen);
        }
        Bundle result=new Bundle();result.putBoolean("resumed",false);
        int[] resultingDisplay={id};
        long[] frameAfter={0};
        try{
            LiveWindowActivity.Result swapped=runResize(
                    new ArrayList<>(windows.values()),new int[]{id},()->{
                        ComponentName component=ComponentName.unflattenFromString(w.component);
                        LiveTaskCompat tasks=LiveTaskCompat.connect();
                        List<LiveTaskCompat.Root> currentRoots=tasks.rootsOnDisplay(id);
                        LiveTaskCompat.Root root=currentRoots.size()==1?ownedRoot(w,currentRoots):null;
                        if(component==null||!isHostVisible(tasks)||root==null||root.token==null||w.surface==null||!w.surface.isValid()){
                            if(w.width!=width||w.height!=height||w.density!=density){
                                frameAfter[0]=resizeWindow(w,width,height,density);
                                w.width=width;w.height=height;w.density=density;
                                syncWindowStatusBarInset(w,root);
                            }
                            return;
                        }
                        VirtualDisplay oldDisplay=w.display;
                        Object wm=windowManagerCached();
                        boolean oldTrusted=LiveDisplay.isTrusted(oldDisplay);
                        if(oldTrusted)setDisplayImePolicy(wm,id,2);
                        boolean wasAttached;
                        synchronized(LiveWindowEngine.this){
                            wasAttached=w.surfaceAttached;
                            if(wasAttached){
                                oldDisplay.setSurface(null);
                                w.surfaceAttached=false;
                            }
                        }
                        long detachedAt=android.os.SystemClock.uptimeMillis();
                        VirtualDisplay newDisplay=null;
                        boolean attaching=false;
                        boolean committed=false;
                        try{
                            DisplayManager dm=context.getSystemService(DisplayManager.class);
                            LiveDisplay.Created createdDisplay=LiveDisplay.createResult(
                                    dm,component.getPackageName(),width,height,density,
                                    null,virtualDisplayFlagsForDevice(),targetIgnore,playerSession,
                                    oldDisplay.getDisplay().getRefreshRate());
                            newDisplay=createdDisplay==null?null:createdDisplay.display;
                            boolean ignoreSizeApplied=createdDisplay!=null&&createdDisplay.ignoreSizeRestrictionsApplied;
                            if(newDisplay==null)throw new IllegalStateException("系统未创建应用显示器");
                            int newId=newDisplay.getDisplay().getDisplayId();
                            secureWindowWatcher.trackDisplay(newId);
                            boolean newTrusted=LiveDisplay.isTrusted(newDisplay);
                            LiveImePolicy newIme = LiveImePolicy.configure(newTrusted, imeOnPhone,
                                    policy -> setDisplayImePolicy(wm, newId, policy.value));
                            // Only a display replacement reuses the queue across two producers.
                            // Attach before moving the task so a rejected surface can roll back.
                            if(wasAttached){
                                handoff.pause(id,SystemClock.uptimeMillis()-detachedAt);
                                if(windows.get(id)!=w||w.display!=oldDisplay||!stagePresented||!w.active
                                        ||w.surface==null||!w.surface.isValid())
                                    throw new IllegalStateException("显示器切换时画面已失效");
                                attaching=true;
                                newDisplay.setSurface(w.surface);
                            }
                            LiveTaskTransaction transactions=new LiveTaskTransaction();
                            boolean transitionReveal=LiveCanvasPolicy.needsTaskRevealTransition(
                                    Build.MANUFACTURER,Build.DEVICE,Build.VERSION.SDK_INT);
                            boolean newSecure=LiveDisplay.isSecure(newDisplay);
                            LiveTaskCompat.Root migratedRoot=new LiveDisplayTransfer(tasks,root,newId,new LiveDisplayTransfer.Visibility(){
                                @Override public void hide()throws Exception{
                                    Object tx=transactions.create();
                                    transactions.setHidden(tx,root.token,true);
                                    transactions.apply(tx);
                                }
                                @Override public void show()throws Exception{
                                    transactions.show(root.token,transitionReveal);
                                }
                            }).run(LiveTaskTransaction.ANDROID_LOGGER);
                            synchronized(LiveWindowEngine.this){
                                windowState.removeLive(id);
                                w.display=newDisplay;
                                w.displaySecure=newSecure;
                                w.surfaceAttached=wasAttached;
                                w.width=width;w.height=height;w.density=density;
                                w.ignoreSizeRestrictions=ignoreSizeApplied&&newTrusted;
                                w.imePolicy=newIme;
                                rememberTask(w,migratedRoot);
                                windowState.putLive(newId,w.windowId,w);
                                secureWindowWatcher.untrackDisplay(id);
                                focusedDisplay=-1;
                                if(power!=null)power.forget(id);
                            }
                            committed=true;
                            resultingDisplay[0]=newId;
                            frameAfter[0]=System.nanoTime();
                            // Once published, a cleanup failure must not send the host back to the old ID.
                            try{oldDisplay.release();}
                            catch(RuntimeException | LinkageError error){Log.w("WorkbenchLive","Old display release failed",error);}
                            syncWindowStatusBarInset(w,migratedRoot);
                            Log.i("WorkbenchLive","RECONFIGURE_DISPLAY old="+id+" new="+newId+" ignoreRestrictions="+w.ignoreSizeRestrictions);
                        }finally{
                            if(!committed){
                                if(newDisplay!=null){
                                    secureWindowWatcher.untrackDisplay(newDisplay.getDisplay().getDisplayId());
                                    if(attaching)try{newDisplay.setSurface(null);}catch(Exception ignored){}
                                    try{newDisplay.release();}catch(Exception ignored){}
                                    if(attaching)handoff.pause(id,0);
                                }
                                synchronized(LiveWindowEngine.this){
                                    if(wasAttached&&!w.surfaceAttached&&w.surface!=null&&w.surface.isValid()){
                                        oldDisplay.setSurface(w.surface);
                                        w.surfaceAttached=true;
                                    }
                                }
                                if(oldTrusted)setDisplayImePolicy(wm,id,w.imePolicy.value);
                            }
                        }
                    });
            for(int display:swapped.resumedDisplays())if(display==id)result.putBoolean("resumed",true);
            result.putBoolean("success",swapped.success);
            result.putInt("displayId",resultingDisplay[0]);
            if(swapped.success&&resultingDisplay[0]!=id&&w.imePolicy.phoneImeFailed(imeOnPhone))
                result.putBoolean("phoneImeFailed",true);
            if(swapped.success&&frameAfter[0]>0){
                result.putLong("frameAfterNanos",frameAfter[0]);
                schedulePostResizeRecovery(w,resultingDisplay[0]);
            }
            if(!swapped.success)result.putString("detail",swapped.detail);
        }catch(Exception e){result.putString("detail",e.toString());}
        return result;
    }
    Bundle resize(int width,int height,int density){
        Bundle result=new Bundle();result.putIntArray("resumedDisplays",new int[0]);List<Window> changed=new ArrayList<>();
        try{
            if(!CanvasSize.validLiveBounds(width,height)||density<100||density>640)throw new IllegalArgumentException("画布尺寸无效");
            if (!stagePresented) throw new IllegalStateException("工作台已暂离");
            List<Window> targets=new ArrayList<>(windows.values());int[] displays=new int[targets.size()];
            for(int i=0;i<displays.length;i++)displays[i]=targets.get(i).displayId();
            LiveWindowActivity.Result resized=runResize(targets,displays,()->{
                        try{
                            for(Window w:targets){resizeWindow(w,width,height,density);changed.add(w);}
                            for(Window w:changed){w.width=width;w.height=height;w.density=density;syncWindowStatusBarInset(w,null);}
                        }catch(Exception error){
                            for(Window w:changed)try{resizeWindow(w,w.width,w.height,w.density);}catch(Exception rollback){Log.e("WorkbenchLive","Resize rollback failed",rollback);}
                            throw error;
                        }
                    });
            result.putBoolean("success",resized.success);result.putIntArray("resumedDisplays",resized.resumedDisplays());
            if(!resized.success){result.putString("detail",resized.detail);Log.e("WorkbenchLive","Resize failed: "+resized.detail);}
            else {
                System.out.println("RESIZE windows="+changed.size()+" "+width+"x"+height+" density="+density);
                for(Window w:changed)schedulePostResizeRecovery(w,w.displayId());
            }
        }catch(Exception e){
            result.putString("detail",e.toString());Log.e("WorkbenchLive","Resize failed",e);
        }
        return result;
    }
    private boolean hasVisibleTaskOnDisplay(LiveTaskCompat tasks, int displayId) throws Exception {
        return visibleTaskOnDisplay(tasks, displayId) != null;
    }
    private LiveTaskCompat.Root visibleTaskOnDisplay(LiveTaskCompat tasks, int displayId) throws Exception {
        for (LiveTaskCompat.Root task : tasks.rootsOnDisplay(displayId)) {
            if (task.displayId == displayId && task.visible && task.topActivity != null) return task;
        }
        return null;
    }
    private void cancelPostResizeRecovery(Window window) {
        if (window == null || window.recoveryChecks == null) return;
        for (java.util.concurrent.ScheduledFuture<?> check : window.recoveryChecks) {
            if (check != null) check.cancel(false);
        }
        window.recoveryChecks = null;
    }
    private void schedulePostResizeRecovery(Window window, int displayId) {
        final int epoch;
        final String expectedWindowId;
        synchronized (this) {
            if (windows.get(displayId) != window) return;
            cancelPostResizeRecovery(window);
            epoch = window.recovery.onResizeCompleted(true);
            expectedWindowId = window.windowId;
            if (epoch <= 0 || expectedWindowId == null) return;
            java.util.concurrent.ScheduledFuture<?>[] scheduled =
                    new java.util.concurrent.ScheduledFuture<?>[EmptyDisplayRecovery.POST_RESIZE_CHECK_DELAYS_MS.length];
            for (int i = 0; i < EmptyDisplayRecovery.POST_RESIZE_CHECK_DELAYS_MS.length; i++) {
                scheduled[i] = recoveryScheduler.schedule(
                        () -> checkAndRecoverAfterResize(displayId, window, expectedWindowId, epoch),
                        EmptyDisplayRecovery.POST_RESIZE_CHECK_DELAYS_MS[i],
                        java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            window.recoveryChecks = scheduled;
        }
    }
    private boolean canRecoverInPlace(int displayId, Window window, String expectedWindowId) {
        return stagePresented && windows.get(displayId) == window && expectedWindowId.equals(window.windowId)
                && EmptyDisplayRecovery.canRecoverInPlace(window.active, window.hasUsableSurface(), window.restorePending);
    }
    private void checkAndRecoverAfterResize(int displayId, Window window, String expectedWindowId, int expectedEpoch) {
        synchronized (this) {
            if (!canRecoverInPlace(displayId, window, expectedWindowId)
                    || !window.recovery.canCheckResize(expectedEpoch)) {
                return;
            }
        }
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            // The common case needs no query of the physical display. Recovery still
            // verifies the host, epoch and destination again before a new launch.
            if (hasVisibleTaskOnDisplay(tasks, displayId) || !isHostVisible(tasks)) return;
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Empty-display check failed display=" + displayId, error);
            return;
        }
        final int restoreFocusDisplay;
        synchronized (this) {
            if (!canRecoverInPlace(displayId, window, expectedWindowId)
                    || !window.recovery.tryBeginResizeRecovery(expectedEpoch, SystemClock.uptimeMillis())) {
                return;
            }
            restoreFocusDisplay = focusedDisplay >= 0 ? focusedDisplay : -1;
        }
        recoverEmptyDisplay(displayId, window, expectedWindowId, restoreFocusDisplay, "RESIZE_EMPTY_RESTORE");
    }
    private void recoverEmptyDisplay(int displayId, Window window, String expectedWindowId,
                                     int restoreFocusDisplay, String tag) {
        recoverEmptyDisplay(displayId, window, expectedWindowId, restoreFocusDisplay, tag, null, -1L);
    }
    private void recoverEmptyDisplay(int displayId, Window window, String expectedWindowId,
                                     int restoreFocusDisplay, String tag, TaskHandoff.Task handoff) {
        recoverEmptyDisplay(displayId, window, expectedWindowId, restoreFocusDisplay, tag, handoff, -1L);
    }
    private void recoverEmptyDisplay(int displayId, Window window, String expectedWindowId,
                                     int restoreFocusDisplay, String tag, TaskHandoff.Task handoff,
                                     long expectedFocusGeneration) {
        long identity = android.os.Binder.clearCallingIdentity();
        boolean deferHandoff = false;
        try {
            ComponentName component;
            int user;
            boolean additional;
            synchronized (this) {
                if (windows.get(displayId) != window || !expectedWindowId.equals(window.windowId)) return;
                if (!stagePresented || !window.active || !window.hasUsableSurface()) {
                    deferHandoff = true;
                    return;
                }
                component = ComponentName.unflattenFromString(window.component);
                user = window.user;
                additional = new cn.paperfly.workbench.model.AppTarget(
                        window.windowId, window.component, window.user).additionalInstance();
            }
            if (component == null) return;
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            if (!isHostVisible(tasks)) {
                deferHandoff = true;
                return;
            }
            if (hasVisibleTaskOnDisplay(tasks, displayId)) return;
            ActivityInfo info = user == ownerUser
                    ? AppLaunchEntries.find(context.getPackageManager(), component)
                    : cloneApps.find(component, user);
            if (info == null) return;
            if (handoff != null) {
                if (!canReopenPhysicalRoot(handoff, windowTaskPackage(window), tasks.roots())) return;
                if (!isHostVisible(tasks)) {
                    deferHandoff = true;
                    return;
                }
                synchronized (this) {
                    if (windows.get(displayId) != window || !window.restorePending || !expectedWindowId.equals(window.windowId)
                            || !matchesPhysicalHandoff(handoff, displayId, window.user, window.taskId, window.taskToken)) return;
                    if (!stagePresented || !window.active || !window.hasUsableSurface()) {
                        deferHandoff = true;
                        return;
                    }
                }
            } else {
                synchronized (this) {
                    if (!canRecoverInPlace(displayId, window, expectedWindowId)) return;
                }
            }
            boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
            Map<Integer, LiveTaskCompat.Root> protectedPrior = snapshotProtectedDelegateTasks(
                    tasks, component.getPackageName(), user, requireToken);
            LaunchCompletion restored = launchOnDisplay(tasks,
                    AppLaunchEntries.component(info), user, displayId, additional);
            Log.i("WorkbenchLive", tag + " display=" + displayId + " pkg=" + component.getPackageName()
                    + " start=" + restored);
            List<LiveTaskCompat.Root> afterRoots = restoredRoots(restored, tasks, displayId, user,
                    component.getPackageName(), null);
            LiveTaskCompat.Root candidate = selectAndReturnStolenRecoveryRoot(
                    tasks, window, component.getPackageName(), displayId, user,
                    afterRoots, null, protectedPrior, requireToken);
            LiveTaskCompat.Root recoveredTask = null;
            synchronized (this) {
                if (windows.get(displayId) != window || !expectedWindowId.equals(window.windowId)) return;
                if (handoff != null && (afterRoots.size() != 1 || afterRoots.get(0).token == null
                        || handoff.id != window.taskId || !handoff.token.equals(window.taskToken))) return;
                if (candidate != null && !isTaskOwnedByOtherWindow(window, candidate, requireToken)) {
                    if (window.area != null) window.area.attach(candidate.token);
                    rememberTask(window, candidate);
                    recoveredTask = candidate;
                    if (window.active && LiveFocusPolicy.restoreTaskFocusability(
                            Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT)) {
                        recentTasks.restoreFocusability(candidate.token);
                    }
                }
            }
            if (recoveredTask != null) {
                syncWindowStatusBarInset(window, recoveredTask);
            }
            if (restoreFocusDisplay >= 0) {
                focus(restoreFocusDisplay, null, expectedFocusGeneration);
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", tag + " failed display=" + displayId, error);
        } finally {
            synchronized (this) {
                if (handoff != null) {
                    if (deferHandoff && windows.get(displayId) == window && window.restorePending
                            && window.physicalHandoff == null && expectedWindowId.equals(window.windowId)
                            && matchesPhysicalHandoff(handoff, displayId, window.user, window.taskId, window.taskToken)) {
                        window.physicalHandoff = handoff;
                    }
                    window.restoringPhysicalRoot = false;
                }
                window.recovery.finishRecovery();
            }
            android.os.Binder.restoreCallingIdentity(identity);
        }
    }
    private long resizeWindow(Window window,int width,int height,int density)throws Exception{
        int id=window.displayId();
        synchronized (this) {
            // A pending tap uses the pre-resize mapping. Never replay it onto a new layout.
            if (scrollMirror != null && scrollMirror.involves(id)) scrollMirror.cancel();
        }
        if(window.area!=null)return window.area.resize(width,height,density);
        boolean refreshHiddenLocalIme=(window.width!=width||window.height!=height)
                &&window.imePolicy==LiveImePolicy.LOCAL;
        Object wm=refreshHiddenLocalIme?windowManagerCached():null;
        if(wm!=null&&Boolean.TRUE.equals(LiveActivityLayout.readImeVisibility(wm,id))){
            wm=null;
        }
        // Hidden OEM SoftInputWindows skip ViewRoot traversal while GONE, retaining stale
        // mWinFrame / mSourceFrame across display resizes and breaking bottom IME insets or
        // clipping keys. Cycling local IME policy while hidden drops the stale IME WindowToken
        // so the next show binds to the updated DisplayFrames.
        if(wm!=null)setDisplayImePolicy(wm,id,2);
        boolean detachSurface=window.surfaceAttached&&window.surface!=null&&window.surface.isValid()
                &&LiveCanvasPolicy.needsSurfaceDetachForResize(Build.MANUFACTURER,Build.VERSION.SDK_INT);
        if(detachSurface){
            window.display.setSurface(null);
            synchronized(this){window.surfaceAttached=false;}
            android.os.SystemClock.sleep(16);
        }
        try{
            // Ordinary displays have no synchronized WM transaction. Frames queued before the
            // resize call completes can still contain the previous display geometry.
            window.display.resize(width,height,density);
            // Keep the original frame fence. A static app's only new frame may
            // already have its timestamp by the time WM reports the new size.
            long frameAfter=System.nanoTime();
            if(detachSurface&&(window.width!=width||window.height!=height)){
                awaitDetachedDisplaySize(windowManagerCached(),id,width,height);
            }
            return frameAfter;
        }finally{
            if(detachSurface&&window.surface!=null&&window.surface.isValid()){
                window.display.setSurface(window.surface);
                synchronized(this){window.surfaceAttached=true;}
            }
            if(wm!=null){
                setDisplayImePolicy(wm,id,window.imePolicy.value);
                synchronized(this){
                    if(focusedDisplay==id)focusedDisplay=-1;
                }
            }
        }
    }
    // On HyperOS a resize and an immediate reattach can reach WM together as an
    // ON display change. Its transition snapshot then flashes at (0,0) on display 0.
    // Only the resize worker waits, and the caller restores the surface in finally.
    private static void awaitDetachedDisplaySize(Object wm,int displayId,int width,int height){
        long started=SystemClock.uptimeMillis();
        if(wm!=null)try{
            android.graphics.Point size=new android.graphics.Point();
            Method readSize=wm.getClass().getMethod("getBaseDisplaySize",int.class,android.graphics.Point.class);
            for(int attempt=0;attempt<3;attempt++){
                readSize.invoke(wm,displayId,size);
                if(size.x==width&&size.y==height){
                    if(Build.VERSION.SDK_INT<37)return;
                    break;
                }
                if(SystemClock.uptimeMillis()-started>=24)break;
                if(attempt<2)android.os.SystemClock.sleep(4);
            }
        }catch(ReflectiveOperationException|RuntimeException|LinkageError unavailable){
            // A vendor without this query still needs a traversal before reattaching.
        }
        long remaining=LiveCanvasPolicy.remainingProjectionWaitMs(SystemClock.uptimeMillis()-started,Build.VERSION.SDK_INT);
        if(remaining>0)android.os.SystemClock.sleep(remaining);
    }
    private long reattachResizedSurface(Window window,int width,int height,int density)throws Exception{
        // Android 10 and 11 can keep the previous compositor projection after resizing in place
        // across rotation, split changes, rail restore and fullscreen. Give its detached state
        // a display traversal before reattaching the same producer.
        if (window.surface==null||!window.surface.isValid()) {
            return resizeWindow(window,width,height,density);
        }
        int id=window.displayId();
        boolean currentlyAttached;
        synchronized (this) {
            if (scrollMirror != null && scrollMirror.involves(id)) scrollMirror.cancel();
            currentlyAttached = window.surfaceAttached;
        }
        boolean refreshHiddenLocalIme=(window.width!=width||window.height!=height)
                &&window.imePolicy==LiveImePolicy.LOCAL;
        Object wm=refreshHiddenLocalIme?windowManagerCached():null;
        if(wm!=null&&Boolean.TRUE.equals(LiveActivityLayout.readImeVisibility(wm,id))){
            wm=null;
        }
        Object imeWm=wm;
        if(imeWm!=null)setDisplayImePolicy(imeWm,id,2);
        long[] frameAfter={0L};
        LiveCanvasPolicy.runLegacyResizeReattach(
                currentlyAttached,
                ()->window.surface!=null&&window.surface.isValid(),
                ()->window.display.setSurface(null),
                ()->android.os.SystemClock.sleep(50),
                ()->{
                    window.display.resize(width,height,density);
                    frameAfter[0]=System.nanoTime();
                },
                ()->window.display.setSurface(window.surface),
                attached->{synchronized(LiveWindowEngine.this){window.surfaceAttached=attached;}},
                imeWm==null?null:()->{
                    setDisplayImePolicy(imeWm,id,window.imePolicy.value);
                    synchronized(LiveWindowEngine.this){
                        if(focusedDisplay==id)focusedDisplay=-1;
                    }
                });
        return frameAfter[0];
    }
    synchronized boolean hasWindows() {
        return windowState.hasAny();
    }

    synchronized int windowCount() {
        return windowState.totalCount();
    }

    synchronized Bundle liveWindowsSnapshot() {
        List<String> ids = new ArrayList<>();
        List<Integer> displays = new ArrayList<>();
        for (Map.Entry<Integer, Window> entry : windows.entrySet()) {
            Integer displayId = entry.getKey();
            Window window = entry.getValue();
            if (displayId == null || displayId <= 0 || window == null) continue;
            ids.add(window.windowId == null ? "" : window.windowId);
            displays.add(displayId);
        }
        Bundle result = new Bundle();
        result.putStringArray("windowIds", ids.toArray(new String[0]));
        result.putIntArray("displayIds", toIntArray(displays));
        return result;
    }

    synchronized String close() {
        handoffEpoch++;
        hibernateEpoch++;
        return closeInternal(false);
    }

    synchronized String forceClose() {
        handoffEpoch++;
        hibernateEpoch++;
        return closeInternal(PlatformCapabilities.usesLegacyForcedCleanup(Build.VERSION.SDK_INT));
    }

    private String closeInternal(boolean force) {
        long identity = android.os.Binder.clearCallingIdentity();
        final LegacyHandoff[] legacyHandoff = { null };
        List<Window> closingSurfaces = new ArrayList<>();
        try {
            return LiveStageCleanup.closeStage(Build.VERSION.SDK_INT, force, new LiveStageCleanup.CloseBackend() {
                @Override public void cancelAppLockWatch() { LiveWindowEngine.this.cancelAppLockWatch(); }
                @Override public void restorePausedBeforeHandoff() {
                    List<Window> current = new ArrayList<>(windows.values());
                    if (stagePresented && !externalStage && PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                        for (Window w : current) {
                            if (w.active && !w.restorePending && w.hasUsableSurface()) closingSurfaces.add(w);
                        }
                    }
                    restoreBeforeHandoff(current);
                }
                @Override public void prepareHandoff(boolean effectiveForce) {
                    Map<Integer, Integer> owned = new java.util.HashMap<>();
                    java.util.Set<Object> inputTokens = new java.util.HashSet<>();
                    for (Map.Entry<Integer, Window> entry : windows.entrySet()) {
                        owned.put(entry.getKey(), entry.getValue().user);
                        inputTokens.addAll(entry.getValue().inputTokens);
                    }
                    if (owned.isEmpty()) return;
                    if (PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
                        // Keep the last app buffer in the outgoing TextureView. The hide
                        // transaction otherwise replaces it with an empty frame before
                        // Home can draw. Retain both display and surface until handoff.
                        for (Window w : closingSurfaces) {
                            try {
                                w.display.setSurface(null);
                                w.surfaceAttached = false;
                            } catch (RuntimeException | LinkageError error) {
                                Log.w("WorkbenchLive", "Could not retain closing frame", error);
                            }
                        }
                        try { LiveTaskHandoff.returnBehind(owned, inputTokens); }
                        catch (LiveTaskHandoff.PinnedTaskBlocked blocked) {
                            // Abort before removeDisplay. The outer finally reattaches retained surfaces.
                            throw blocked;
                        }
                        catch (Exception | LinkageError error) { Log.w("WorkbenchLive", "Background handoff unavailable; returning displays normally", error); }
                    } else {
                        legacyHandoff[0] = prepareLegacyHandoff(owned, !effectiveForce);
                        if (!legacyHandoff[0].success && !effectiveForce) {
                            restoreLegacyForeground(legacyHandoff[0]);
                            throw new IllegalStateException("无法安全交还应用任务，请重试");
                        }
                    }
                }
                @Override public List<Integer> snapshotDisplayIds() { return new ArrayList<>(windows.keySet()); }
                @Override public String removeDisplay(int displayId, boolean effectiveForce) {
                    return remove(displayId, false, effectiveForce);
                }
                @Override public void forceRemoveDisplay(int displayId) { forceRemove(displayId); }
                @Override public boolean containsDisplay(int displayId) { return windows.containsKey(displayId); }
                @Override public boolean hasWindows() { return windowState.hasAny(); }
                @Override public void finishHandoff() {
                    releaseAllHibernatedWindows();
                    if (legacyHandoff[0] != null) restoreLegacyForeground(legacyHandoff[0]);
                }
                @Override public void resetPartialClose(boolean hasRemainingWindows) {
                    focusedDisplay = -1;
                    if (!hasRemainingWindows) {
                        host = -1;
                        stagePresented = true;
                        lastBackgroundHandoffEndUptimeMs = 0L;
                        touchTracker.clearAll();
                    }
                    syncWindowWatchers();
                }
                @Override public void resetAllState() {
                    releaseAllHibernatedWindows();
                    host = -1;
                    focusedDisplay = -1;
                    stagePresented = true;
                    lastBackgroundHandoffEndUptimeMs = 0L;
                    touchTracker.clearAll();
                    pendingExternalActivations.clear();
                    orientationWatcher.clearTrackedTasks();
                    orientationWatcher.unregister();
                    secureWindowWatcher.clearTrackedDisplays();
                    secureWindowWatcher.unregister();
                }
                @Override public void clearAllWindowsAndResetState() {
                    releaseAllHibernatedWindows();
                    windowState.clearLive();
                    resetAllState();
                }
                @Override public void logReleaseFailure(int displayId, Throwable error) {
                    Log.e("WorkbenchLive", "Release failed", error);
                }
                @Override public void logUnexpectedForceFailure(Throwable error) {
                    Log.w("WorkbenchLive", "Unexpected force-close failure", error);
                }
                @Override public void logFinalCleanupFailure(int displayId, Throwable error) {
                    Log.w("WorkbenchLive", "Final display cleanup failed", error);
                }
            });
        } catch (LiveTaskHandoff.PinnedTaskBlocked blocked) {
            // Return the failure as a close result so it survives the Binder boundary.
            Log.w("WorkbenchLive", "Keeping stage for pinned task recovery", blocked);
            return LiveStageCleanup.PINNED_TASK_BLOCKED;
        } finally {
            try { restoreSurvivingSurfaces(closingSurfaces); }
            finally { android.os.Binder.restoreCallingIdentity(identity); }
        }
    }

    private void restoreSurvivingSurfaces(List<Window> closingSurfaces) {
        if (windows.isEmpty()) return;
        for (Window w : closingSurfaces) {
            if (w.surfaceAttached || !windows.containsValue(w)) continue;
            try {
                if (w.surface != null && w.surface.isValid()) {
                    w.display.setSurface(w.surface);
                    w.surfaceAttached = true;
                }
            } catch (RuntimeException | LinkageError error) {
                Log.w("WorkbenchLive", "Could not reattach retained surface", error);
            }
        }
    }

    private static final class LegacyMovedTask {
        final LiveTaskCompat.Root original;
        final int sourceDisplay;
        LegacyMovedTask(LiveTaskCompat.Root original, int sourceDisplay) {
            this.original = original;
            this.sourceDisplay = sourceDisplay;
        }
    }

    private static final class LegacyHandoff {
        LiveTaskCompat.Root foreground;
        final List<LegacyMovedTask> moved = new ArrayList<>();
        boolean success = true;
    }

    private LegacyHandoff prepareLegacyHandoff(Map<Integer, Integer> owned, boolean rollbackOnFailure) {
        LegacyHandoff result = new LegacyHandoff();
        if (owned == null || owned.isEmpty()) {
            result.success = false;
            return result;
        }
        LiveTaskCompat tasks = null;
        try {
            tasks = LiveTaskCompat.connect();
            List<LiveTaskCompat.Root> snapshot = tasks.roots(true);
            List<LiveTaskCompat.Root> pending = new ArrayList<>();
            for (LiveTaskCompat.Root root : snapshot) {
                Integer expectedUser = owned.get(root.displayId);
                if (expectedUser != null && root.userId == expectedUser) pending.add(root);
            }
            if (pending.isEmpty()) return result;
            result.foreground = legacyForeground(snapshot);
            if (result.foreground == null) {
                if (rollbackOnFailure) throw new IllegalStateException("无法核实主屏当前前台任务");
                result.success = false;
            }
            for (LiveTaskCompat.Root root : pending) {
                try {
                    refreshLegacyForeground(tasks, result);
                    moveLegacyRootAndAwait(tasks, root, 0, result);
                    Log.i("WorkbenchLive", "HANDOFF_LEGACY_RETURN task=" + root.id + " from=" + root.displayId);
                } catch (Exception | LinkageError error) {
                    result.success = false;
                    Log.w("WorkbenchLive", "Legacy handoff task failed task=" + root.id, error);
                    if (rollbackOnFailure) break;
                }
            }
        } catch (Exception | LinkageError error) {
            result.success = false;
            Log.w("WorkbenchLive", "Legacy handoff failed", error);
        }
        if (!result.success && rollbackOnFailure && tasks != null) rollbackLegacyHandoff(tasks, result);
        return result;
    }

    private void moveLegacyRootAndAwait(LiveTaskCompat tasks, LiveTaskCompat.Root expected,
                                        int targetDisplay, LegacyHandoff result) throws Exception {
        LiveTaskCompat.Root fresh = requireLegacyRoot(tasks, expected.id, expected.userId,
                expected.displayId, expected.topActivity);
        tasks.moveRootToDisplay(fresh, targetDisplay);
        result.moved.add(new LegacyMovedTask(fresh, fresh.displayId));
        awaitLegacyRoot(tasks, fresh.id, fresh.userId, targetDisplay, fresh.topActivity);
    }

    private void rollbackLegacyHandoff(LiveTaskCompat tasks, LegacyHandoff result) {
        for (int index = result.moved.size() - 1; index >= 0; index--) {
            LegacyMovedTask moved = result.moved.get(index);
            try {
                LiveTaskCompat.Root current = requireLegacyRoot(tasks, moved.original.id,
                        moved.original.userId, 0, moved.original.topActivity);
                tasks.moveRootToDisplay(current, moved.sourceDisplay);
                awaitLegacyRoot(tasks, current.id, current.userId, moved.sourceDisplay, current.topActivity);
            } catch (Exception | LinkageError error) {
                Log.w("WorkbenchLive", "Unable to roll back legacy handoff task=" + moved.original.id, error);
            }
        }
    }

    private LiveTaskCompat.Root requireLegacyRoot(LiveTaskCompat tasks, int taskId, int userId,
                                                   int displayId, android.content.ComponentName top) throws Exception {
        String expectedPackage = top == null ? null : top.getPackageName();
        String currentPackage;
        for (LiveTaskCompat.Root root : tasks.roots()) {
            currentPackage = root.topActivity == null ? null : root.topActivity.getPackageName();
            if (root.id == taskId && root.userId == userId && root.displayId == displayId
                    && PlatformCapabilities.sameLegacyTaskPackage(expectedPackage, currentPackage)) return root;
        }
        throw new IllegalStateException("应用任务归属已变化 task=" + taskId + " display=" + displayId);
    }

    private LiveTaskCompat.Root awaitLegacyRoot(LiveTaskCompat tasks, int taskId, int userId,
                                                 int displayId, android.content.ComponentName top) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 600L;
        while (SystemClock.uptimeMillis() < deadline) {
            try { return requireLegacyRoot(tasks, taskId, userId, displayId, top); }
            catch (IllegalStateException pending) { SystemClock.sleep(25L); }
        }
        return requireLegacyRoot(tasks, taskId, userId, displayId, top);
    }

    private LiveTaskCompat.Root legacyForeground(List<LiveTaskCompat.Root> roots) {
        LiveTaskCompat.Root visible = null;
        for (LiveTaskCompat.Root root : roots) {
            if (root.displayId != 0 || !root.visible || root.id < 0 || root.topActivity == null) continue;
            if (root.focused) return root;
            if (visible == null) visible = root;
        }
        return visible;
    }

    private void refreshLegacyForeground(LiveTaskCompat tasks, LegacyHandoff handoff) throws Exception {
        LiveTaskCompat.Root current = legacyForeground(tasks.roots(true));
        if (current == null || handoff.foreground == null || current.id == handoff.foreground.id) return;
        java.util.Set<Integer> movedTaskIds = new java.util.HashSet<>();
        for (LegacyMovedTask moved : handoff.moved) movedTaskIds.add(moved.original.id);
        if (!movedTaskIds.contains(current.id)) handoff.foreground = current;
    }

    private void restoreLegacyForeground(LegacyHandoff handoff) {
        if (handoff == null || handoff.foreground == null) return;
        try {
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            LiveTaskCompat.Root current = legacyForeground(tasks.roots(true));
            if (current == null) return;
            java.util.Set<Integer> movedTaskIds = new java.util.HashSet<>();
            for (LegacyMovedTask moved : handoff.moved) movedTaskIds.add(moved.original.id);
            if (!PlatformCapabilities.shouldRestoreLegacyForeground(
                    handoff.foreground.id, current.id, movedTaskIds)) return;
            if (!tasks.focusRootOnDisplay0(handoff.foreground)) return;
            long deadline = SystemClock.uptimeMillis() + 300L;
            while (SystemClock.uptimeMillis() < deadline) {
                LiveTaskCompat.Root restored = legacyForeground(tasks.roots(true));
                if (restored != null && restored.id == handoff.foreground.id
                        && sameLegacyTaskPackage(handoff.foreground.topActivity, restored.topActivity)) {
                    Log.i("WorkbenchLive", "HANDOFF_LEGACY_FOREGROUND_RESTORED task=" + restored.id);
                    return;
                }
                SystemClock.sleep(25L);
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to restore foreground after legacy handoff", error);
        }
    }

    private static boolean sameLegacyTaskPackage(android.content.ComponentName expected,
                                                  android.content.ComponentName current) {
        return PlatformCapabilities.sameLegacyTaskPackage(
                expected == null ? null : expected.getPackageName(),
                current == null ? null : current.getPackageName());
    }

    private static String windowPackageName(Window window) {
        if (window == null || window.component == null) return null;
        ComponentName parsed = ComponentName.unflattenFromString(window.component);
        return parsed == null ? null : parsed.getPackageName();
    }

    private static String windowTaskPackage(Window window) {
        if (window == null) return null;
        if (window.taskPackage != null && !window.taskPackage.isEmpty()) return window.taskPackage;
        return windowPackageName(window);
    }

    private static ComponentName windowTaskComponent(Window window) {
        if (window == null || window.component == null) return null;
        ComponentName parsed = ComponentName.unflattenFromString(window.component);
        if (parsed == null) return null;
        String taskPkg = window.taskPackage;
        if (taskPkg != null && !taskPkg.isEmpty() && !taskPkg.equals(parsed.getPackageName())) {
            return new ComponentName(taskPkg, parsed.getClassName());
        }
        return parsed;
    }

    private boolean isTaskOwnedByOtherWindow(Window self, LiveTaskCompat.Root task, boolean requireToken) {
        if (task == null) return false;
        for (Window other : windowState.allWindows()) {
            if (other == null || other == self) continue;
            if (other.taskId >= 0 && other.taskId == task.id) return true;
            if (requireToken && other.taskToken != null && other.taskToken.equals(task.token)) return true;
        }
        return false;
    }

    private static Map<Integer, LiveTaskCompat.Root> snapshotProtectedDelegateTasks(
            LiveTaskCompat tasks, String launchPackage, int targetUser, boolean requireToken) {
        if (!LiveLaunchPolicy.hasLaunchDelegate(launchPackage)) {
            return java.util.Collections.emptyMap();
        }
        Map<Integer, LiveTaskCompat.Root> protectedTasks = new java.util.HashMap<>();
        try {
            for (LiveTaskCompat.Root task : tasks.roots()) {
                if (task == null || task.userId != targetUser || task.baseActivity == null) continue;
                if (requireToken && task.token == null) continue;
                if (!LiveLaunchPolicy.isAllowedLaunchDelegate(
                        launchPackage, task.baseActivity.getPackageName())) continue;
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
                    protectedTasks.put(task.id, task);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to snapshot protected delegate tasks before recovery", error);
        }
        return protectedTasks;
    }

    /**
     * Unified recovery root selector shared by Back-at-root, paused-rail, and empty-display
     * recovery. Returns any task stolen from another live window or protected pre-existing
     * external delegate task back to its original display (only on strict user+id+token match),
     * conservatively excludes ambiguous peer tasks, and prefers a verified delegate host over its stub.
     */
    private LiveTaskCompat.Root selectAndReturnStolenRecoveryRoot(
            LiveTaskCompat tasks, Window self, String launchPackage, int targetDisplay, int targetUser,
            List<LiveTaskCompat.Root> afterRoots, java.util.Set<Integer> priorIds,
            Map<Integer, LiveTaskCompat.Root> protectedPrior, boolean requireToken) {
        if (afterRoots == null || afterRoots.isEmpty()) return null;
        LiveTaskCompat.Root directMatch = null;
        LiveTaskCompat.Root delegateMatch = null;
        for (LiveTaskCompat.Root task : afterRoots) {
            if (task == null || task.displayId != targetDisplay) continue;
            int stolenFromDisplay = -1;
            boolean ownedByOther;
            synchronized (this) {
                ownedByOther = isTaskOwnedByOtherWindow(self, task, requireToken);
                if (ownedByOther) {
                    for (Window other : windows.values()) {
                        if (other == null || other == self || other.display == null) continue;
                        if (LiveLaunchPolicy.matchesStrictTaskIdentity(
                                other.user, other.taskId, other.taskToken,
                                task.userId, task.id, task.token, requireToken)) {
                            int otherDisplay = other.displayId();
                            if (otherDisplay > 0 && otherDisplay != targetDisplay) {
                                stolenFromDisplay = otherDisplay;
                            }
                            break;
                        }
                    }
                }
            }
            if (stolenFromDisplay < 0 && protectedPrior != null && !protectedPrior.isEmpty()) {
                LiveTaskCompat.Root prior = protectedPrior.get(task.id);
                if (prior != null && prior.displayId != targetDisplay
                        && LiveLaunchPolicy.matchesStrictTaskIdentity(
                                prior.userId, prior.id, prior.token,
                                task.userId, task.id, task.token, requireToken)) {
                    stolenFromDisplay = prior.displayId;
                    ownedByOther = true;
                }
            }
            if (stolenFromDisplay >= 0) {
                try {
                    tasks.moveRootToDisplay(task, stolenFromDisplay);
                    Log.w("WorkbenchLive", "RECOVERY_RETURN_STOLEN task=" + task.id
                            + " from=" + targetDisplay + " to=" + stolenFromDisplay);
                } catch (Exception | LinkageError error) {
                    Log.w("WorkbenchLive", "Unable to return stolen task=" + task.id
                            + " to display=" + stolenFromDisplay, error);
                }
                continue;
            }
            if (ownedByOther || (priorIds != null && priorIds.contains(task.id))) continue;
            String basePkg = task.baseActivity == null ? null : task.baseActivity.getPackageName();
            LiveLaunchPolicy.LaunchMatchKind kind = LiveLaunchPolicy.classifyLaunchCandidate(
                    launchPackage, basePkg, targetUser, task.userId,
                    targetDisplay, task.displayId, requireToken, task.token, false);
            if (kind == LiveLaunchPolicy.LaunchMatchKind.DELEGATE) {
                delegateMatch = task;
            } else if (kind == LiveLaunchPolicy.LaunchMatchKind.DIRECT) {
                directMatch = task;
            }
        }
        return delegateMatch != null ? delegateMatch : directMatch;
    }

    private static boolean needsWindowStatusBarInset(Window window) {
        return LiveCanvasPolicy.needsSyntheticStatusBarInset(
                Build.MANUFACTURER, Build.VERSION.SDK_INT, windowPackageName(window));
    }

    private static boolean prefersPortraitStatusBarInset(Window window) {
        return LiveCanvasPolicy.prefersPortraitStatusBarInset(
                Build.MANUFACTURER, Build.VERSION.SDK_INT, windowPackageName(window));
    }

    @SuppressLint({"DiscouragedApi", "InternalInsetResource"})
    private int resolveSystemStatusBarTopInset(int displayWidth, int displayHeight, int displayDensity, boolean preferPortrait) {
        if (displayHeight <= 0) return 0;
        int currentPx = 0;
        int portraitPx = 0;
        try {
            android.content.res.Resources baseRes = context != null ? context.getResources() : null;
            if (baseRes == null) baseRes = android.content.res.Resources.getSystem();
            if (baseRes != null) {
                if (context != null && baseRes.getConfiguration() != null) {
                    android.content.res.Configuration windowConfig =
                            new android.content.res.Configuration(baseRes.getConfiguration());
                    if (displayDensity > 0) {
                        windowConfig.densityDpi = displayDensity;
                    }
                    int effectiveDpi = windowConfig.densityDpi > 0 ? windowConfig.densityDpi : 160;
                    if (displayWidth > 0 && displayHeight > 0) {
                        windowConfig.orientation = displayWidth > displayHeight
                                ? android.content.res.Configuration.ORIENTATION_LANDSCAPE
                                : android.content.res.Configuration.ORIENTATION_PORTRAIT;
                        int wDp = Math.max(1, Math.round(displayWidth * 160f / effectiveDpi));
                        int hDp = Math.max(1, Math.round(displayHeight * 160f / effectiveDpi));
                        windowConfig.screenWidthDp = wDp;
                        windowConfig.screenHeightDp = hDp;
                        windowConfig.smallestScreenWidthDp = Math.min(wDp, hDp);
                    }
                    Context windowContext = context.createConfigurationContext(windowConfig);
                    android.content.res.Resources windowRes =
                            windowContext != null ? windowContext.getResources() : null;
                    if (windowRes != null) {
                        int id = windowRes.getIdentifier("status_bar_height", "dimen", "android");
                        if (id > 0) currentPx = windowRes.getDimensionPixelSize(id);
                    }
                    if (preferPortrait || currentPx <= 0) {
                        android.content.res.Configuration portraitConfig =
                                new android.content.res.Configuration(windowConfig);
                        portraitConfig.orientation = android.content.res.Configuration.ORIENTATION_PORTRAIT;
                        if (portraitConfig.screenWidthDp > 0 && portraitConfig.screenHeightDp > 0
                                && portraitConfig.screenWidthDp > portraitConfig.screenHeightDp) {
                            int minDp = portraitConfig.screenHeightDp;
                            portraitConfig.screenHeightDp = portraitConfig.screenWidthDp;
                            portraitConfig.screenWidthDp = minDp;
                        }
                        Context portraitContext = context.createConfigurationContext(portraitConfig);
                        android.content.res.Resources portraitRes =
                                portraitContext != null ? portraitContext.getResources() : null;
                        if (portraitRes != null) {
                            int portraitId = portraitRes.getIdentifier("status_bar_height", "dimen", "android");
                            if (portraitId > 0) portraitPx = portraitRes.getDimensionPixelSize(portraitId);
                        }
                    }
                }
                if (currentPx <= 0) {
                    int currentId = baseRes.getIdentifier("status_bar_height", "dimen", "android");
                    if (currentId > 0) {
                        currentPx = baseRes.getDimensionPixelSize(currentId);
                    }
                }
                if (portraitPx <= 0) {
                    int directPortraitId = baseRes.getIdentifier("status_bar_height_portrait", "dimen", "android");
                    if (directPortraitId > 0) {
                        portraitPx = baseRes.getDimensionPixelSize(directPortraitId);
                    }
                }
            }
        } catch (RuntimeException | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to query system status_bar_height resources", error);
        }
        int resolved = LiveCanvasPolicy.resolveSyntheticStatusBarTopInset(
                currentPx, portraitPx, displayHeight, preferPortrait);
        if (resolved <= 0) {
            Log.w("WorkbenchLive", "TASK_TOP_INSET_ZERO currentPx=" + currentPx
                    + " portraitPx=" + portraitPx + " displayHeight=" + displayHeight
                    + " displayDensity=" + displayDensity);
        }
        return resolved;
    }

    private void syncWindowStatusBarInset(Window window, LiveTaskCompat.Root verifiedRoot) {
        if (!needsWindowStatusBarInset(window)) return;
        final int displayId;
        final int width;
        final int height;
        final int density;
        try {
            displayId = window.displayId();
            width = window.width;
            height = window.height;
            density = window.density;
        } catch (RuntimeException error) {
            return;
        }
        int topInset = resolveSystemStatusBarTopInset(width, height, density, prefersPortraitStatusBarInset(window));
        if (topInset <= 0 || width <= 0) return;
        try {
            LiveTaskCompat.Root root = verifiedRoot;
            if (root == null || root.token == null || root.displayId != displayId) {
                LiveTaskCompat tasks = LiveTaskCompat.connect();
                root = ownedRoot(window, tasks.rootsOnDisplay(displayId));
                if (root != null) rememberTask(window, root);
            }
            if (root == null || root.token == null) {
                Log.w("WorkbenchLive", "TASK_TOP_INSET_DEFERRED display=" + displayId
                        + " reason=no verified root task on owned display");
                return;
            }
            if (window.matchesAppliedTopInset(root.token, width, topInset)) {
                return;
            }
            Object previousToken = window.appliedInsetToken;
            LiveTaskTransaction transactions = new LiveTaskTransaction();
            int insetType = LiveTaskTransaction.defaultStatusBarsInsetType();
            Object owner = LiveTaskTransaction.sharedInsetsOwner();
            if (previousToken != null && !previousToken.equals(root.token)
                    && LiveTaskTransaction.hasTrackedTopInset(previousToken)) {
                transactions.clearTaskTopInset(
                        previousToken, owner, LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                        insetType, displayId, window.taskId);
            }
            if (transactions.applyTaskTopInset(
                    root.token, owner, LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                    insetType, width, topInset, displayId, root.id)) {
                window.recordAppliedTopInset(root.token, width, topInset);
            }
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to sync synthetic status-bar inset display=" + displayId, error);
        }
    }

    private static boolean clearWindowStatusBarInset(Window window, int displayId) {
        if (window == null) return true;
        Object appliedToken = window.appliedInsetToken;
        Object targetToken = appliedToken != null
                ? appliedToken
                : (needsWindowStatusBarInset(window) ? window.taskToken : null);
        if (targetToken == null || !LiveTaskTransaction.hasTrackedTopInset(targetToken)) {
            window.consumeAppliedTopInsetToken();
            return true;
        }
        try {
            LiveTaskTransaction transactions = new LiveTaskTransaction();
            boolean cleared = transactions.clearTaskTopInset(
                    targetToken,
                    LiveTaskTransaction.sharedInsetsOwner(),
                    LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                    LiveTaskTransaction.defaultStatusBarsInsetType(),
                    displayId,
                    window.taskId);
            if (!cleared) {
                cleared = transactions.clearTaskTopInset(
                        targetToken,
                        LiveTaskTransaction.sharedInsetsOwner(),
                        LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                        LiveTaskTransaction.defaultStatusBarsInsetType(),
                        displayId,
                        window.taskId);
            }
            if (cleared) {
                window.consumeAppliedTopInsetToken();
                return true;
            }
            return false;
        } catch (Exception | LinkageError error) {
            Log.w("WorkbenchLive", "Unable to clear synthetic status-bar inset display=" + displayId, error);
            return false;
        }
    }
}
