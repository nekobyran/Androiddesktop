    static StageActivity notificationHost(){
        StageActivity stage=active.get();
        return stage==null||stage.ending||stage.isFinishing()||stage.isDestroyed()?null:stage;
    }
    Target notificationTarget(String packageName,int userId){
        return notificationTargets.find(packageName,userId);
    }
    NotificationRoutes.Window notificationWindow(Target target){
        if(notificationHost()!=this||service==null||switchingDefinition||!notificationTargets.enabled().contains(target))return null;
        AppWindow match=null;
        for(AppWindow w:windows){
            if(w.removed||w.userId!=target.userId()||!w.packageName.equals(target.packageName()))continue;
            if(match!=null||w.closing||!w.available||w.failed||w.retrying||w.display<=0
                    ||w.returningToSystem||w.returnAfterOpen||w.pendingPhysicalReturn)return null;
            match=w;
        }
        return match==null?null:new NotificationRoutes.Window(match.id,match.display,match.name);
    }
    private void receiveNotificationIntent(Intent intent){
        String token=WorkbenchNotificationListener.token(intent);
        if(token==null||ending)return;
        finishNotification(null);
        NotificationRoutes.Route route=WorkbenchNotificationListener.find(token);
        if(route==null){
            WorkbenchNotificationListener.clearOrphans(this);
            notice("入口已失效，请点最新通知");
            return;
        }
        pendingNotification=new NotificationRoutes.Opening(route);
        main.postDelayed(notificationTimeout,8000);
        // onResume and the existing display-reclaim completion resume this request.
        main.post(this::openPendingNotification);
    }
    private void openPendingNotification(){
        NotificationRoutes.Opening opening=pendingNotification;
        if(opening==null||stageSurfacesParked||railPresentationBlocked()||!opening.beginSelection())return;
        if(activeDialog!=null&&activeDialog.isShowing()){
            if(notificationSettings!=null&&activeDialog==notificationSettings.dialog)activeDialog.dismiss();
            else{finishNotification("请先关闭工作台弹窗，再点通知");focusCurrent();syncRailActivity();return;}
        }
        NotificationRoutes.Route route=opening.route;
        AppWindow w=byId(route.window().id());
        WorkspaceCard card=w==null?null:slots.card(w.id);
        if(WorkbenchNotificationListener.find(route.token())!=route||!route.matches(notificationWindow(route.target()))
                ||card==null||!w.ready||stageSurfaceBlocksInput(w)){
            WorkbenchNotificationListener.discard(route);
            finishNotification("窗口或消息已变化，请点应用原通知");focusCurrent();syncRailActivity();return;
        }
        if(pendingAppLockWindowId!=null){finishNotification("请先解锁应用，再点通知");focusCurrent();syncRailActivity();return;}
        if(parallelMode()&&parallelTiles.allPinned()&&!parallelTiles.gridCardIds().contains(card.id)){
            setParallelControlsVisible(true);
            finishNotification("所有格位已固定，请先取消固定再点通知");focusCurrent();syncRailActivity();return;
        }
        WorkbenchNotificationListener.prefetch(route);
        int attempt=opening.selectionAttempt();
        select(w,()->{
            if(pendingNotification!=opening||!opening.matchesSelectionAttempt(attempt))return;
            opening.selected();
            resolveFocusedNotification(w);
        },opening,attempt);
    }
    private void onNotificationSelectionSuperseded(NotificationRoutes.Opening opening,int attempt){
        if(opening!=null&&pendingNotification==opening&&opening.matchesSelectionAttempt(attempt))
            finishNotification(null);
    }
    private void handleNotificationResumeCancelled(NotificationRoutes.Opening opening,int attempt,AppWindow w){
        if(opening==null||pendingNotification!=opening||!opening.matchesSelectionAttempt(attempt)
                ||w==null||opening.route.window().id()!=w.id)return;
        if(!ending&&!paused&&!stopped&&!switchingDefinition&&w.ready&&!w.removed&&!w.closing
                &&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)&&opening.resetSelection()){
            main.post(this::openPendingNotification);
        }else{
            finishNotification("唤醒窗口失败，请重新点通知");
            focusCurrent();
            syncRailActivity();
        }
    }
    // An out-of-band wake bypasses the usual batch that restores drag catchers.
    private void finishRailWake(AppWindow w){
        boolean wasPaused=w.activityPaused;
        w.activityPaused=false;
        w.pauseEscapeGuard.onResumedOrReset();
        if(wasPaused)syncTransferCatchers();
    }
    private void handleExternalWindowActivated(int display,String windowId,boolean resumed,long frameAfterNanos){
        if(ending||isDestroyed()||switchingDefinition||paused||stopped||display<=0||windowId==null)return;
        AppWindow target=null;
        for(AppWindow candidate:windows){
            if(candidate.display==display&&windowId.equals(candidate.windowId)
                    &&!candidate.removed&&!candidate.closing&&candidate.ready){
                target=candidate;
                break;
            }
        }
        if(target==null)return;
        if(resumed){
            long threshold=frameAfterNanos>0L?frameAfterNanos:System.nanoTime();
            railActivity.resumed(target.display);
            target.awaitRailFrame(threshold);
            target.beginWakeTransition(threshold,target.frames,target.railPreview==null);
            finishRailWake(target);
            railActivityFailed=false;
            applyFrame();
        }
        if(stageSurfaceBlocksInput(target)||pendingAppLockWindowId!=null)return;
        if(railDragArmed||trackingRail||dockDragging||movingWindow!=null
                ||(splitDivider!=null&&splitDivider.dragging())||hyperLift.active()||openCanvasDragging())return;
        if(activeDialog!=null&&activeDialog.isShowing()){
            if(notificationSettings!=null&&activeDialog==notificationSettings.dialog)activeDialog.dismiss();
            else return;
        }
        if(pendingNotification!=null&&pendingNotification.route.window().id()==target.id){
            if(resumed&&pendingNotification.resetSelection())main.post(this::openPendingNotification);
            return;
        }
        boolean alreadyActive=floatingControlsMode()
                ?inputTarget()==target
                :(slots.primaryCard(target.id)&&inputTarget()==target);
        if(alreadyActive){
            focusCurrent();
            syncRailActivity();
            return;
        }
        WorkspaceCard card=slots.card(target.id);
        if(parallelMode()&&card!=null&&parallelTiles.allPinned()&&!parallelTiles.gridCardIds().contains(card.id)){
            setParallelControlsVisible(true);
            notice("所有格位已固定，请先取消固定");
            syncRailActivity();
            return;
        }
        lastTouchUpAt=0;
        android.util.Log.i("WorkbenchScene","EXTERNAL_ACTIVATE_SELECT window="+target.windowId
                +" display="+target.display+" resumed="+resumed);
        if(resumed&&railActivityCalls==0&&!floatingControlsMode()&&!railNeedsResume(target)
                &&card!=null&&card.apps.size()==1){
            selectNow(target,null);
        }else{
            select(target);
        }
    }
    private boolean notificationFocused(AppWindow w){
        return !railPresentationBlocked()&&!stageSurfacesParked&&pendingAppLockWindowId==null
                &&(activeDialog==null||!activeDialog.isShowing())&&(!spatialMode()||!board.moving())
                &&w.ready&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)&&inputTarget()==w;
    }
    // Reached from both selection and the existing focus callback after resume or camera settling.
    private void resolveFocusedNotification(AppWindow w){
        NotificationRoutes.Opening opening=pendingNotification;
        if(!notificationFocused(w)||!opening.beginResolve(w.id,w.display))return;
        NotificationRoutes.Route route=opening.route;
        WorkbenchNotificationListener.resolve(route,action->{
            if(pendingNotification!=opening)return;
            boolean sent=false;
            if(route.matches(notificationWindow(route.target()))&&notificationFocused(w)){
                suppressUserLeaveUntilUptimeMs=SystemClock.uptimeMillis()+NOTIFICATION_USER_LEAVE_GUARD_MS;
                sent=WorkbenchNotificationListener.send(this,action,w.display);
                if(!sent)suppressUserLeaveUntilUptimeMs=0L;
            }
            finishNotification(sent?null:"未能打开消息，请在应用内查看");
        });
    }
    private void finishNotification(String error){
        main.removeCallbacks(notificationTimeout);
        NotificationRoutes.Opening previous=pendingNotification;
        pendingNotification=null;
        if(previous!=null)WorkbenchNotificationListener.cancelPrefetch(previous.route);
        if(error!=null&&!paused&&!stopped)notice(error);
    }
    private void clearNotifications(){
        finishNotification(null);
        if(active.get()==this)WorkbenchNotificationListener.clear();
    }
    @Override protected void onStart(){
        super.onStart();
        if(stopped){
            restartingFromStop=true;
            main.removeCallbacks(deferredScreenOffHandoff);
        }
    }
    @Override protected void onResume(){
        main.removeCallbacks(deferredBackgroundHandoff);
        boolean returningFromStop=stopped;
        super.onResume();paused=false;stopped=false;restartingFromStop=false;stageBackgroundPrepared=false;
        clearLauncherPin();
        if(!started&&draft!=null)connect();
        if(notificationSettings!=null)notificationSettings.refresh();
        if(presentation.immersive()||gestureBarHidden)syncSystemBars();
        if(desktopMode()&&desktopController!=null)desktopController.setTrayActive(true);
        syncDesktopTrayMonitors();
        if(externalDisplay!=null)externalDisplay.setActive(true);
        registerDefaultImeObserver();
        unregisterScreenOffUnlockReceiver();
        refreshRatePolicy.onInteraction(SystemClock.uptimeMillis());
        syncHostRefreshRate(returningFromStop);
        if(rotationController!=null){syncScreenOrientation();rotationController.onResume();}
        syncPowerOverlay();
        schedulePower(true);
        if(switchingDefinition){syncTouchLayer();return;}
        if(returningFromStop&&started&&!desktopMode()&&!externalStageActive()&&queuedUriToken!=null
                &&(stageSurfacesParked||stageReclaimPending)&&pendingAppLockWindowId==null){
            WorkbenchUriDispatch.Pending pending=peekPendingUriCommand();
            if(pending!=null&&pending.command.action==WorkbenchUriPolicy.Action.MODE
                    &&pending.command.mode==WorkspaceMode.PC_DESKTOP)entryStatus.awaitingDesktop();
        }
        prepareRetainedGestureLayout();
        if(stageSurfacesParked&&service!=null){
            syncAllTextureOpacity();
            restoreStageSurfaces(0);
        }else if((stageReclaimPending||pendingAppLockWindowId!=null)&&service!=null){
            syncAllTextureOpacity();
            screenOffPaused=false;
            reconcileStageTasks(0);
        }else{
            // Queue the wake before any focus/rail work. Its completion performs both once.
            boolean wakingDisplays=resumeFromScreenOffIfNeeded();
            resumeStageUi(wakingDisplays);
            syncAllTextureOpacity();
        }
        flushPendingPackageChanges();
        refreshDefaultInputMethod(true);
        if(oneStepController!=null)oneStepController.onResume();
        if(externalPresenter!=null)externalPresenter.onResume();
        syncTransferCatchers();
    }
    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] grantResults){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults);
        if(requestCode==NotificationSettingsPanel.REQUEST_POST&&notificationSettings!=null)notificationSettings.refresh();
    }
    private boolean isDeviceInteractive(){
        android.os.PowerManager pm=getSystemService(android.os.PowerManager.class);
        if(pm==null)return true;
        try{return pm.isInteractive();}catch(RuntimeException ignored){return true;}
    }
    private boolean isKeyguardLocked(){
        android.app.KeyguardManager km=getSystemService(android.app.KeyguardManager.class);
        if(km==null)return false;
        try{return km.isKeyguardLocked();}catch(RuntimeException ignored){return false;}
    }
    private void returnScreenOffFocus(){
        IWorkbenchService remote=service;
        if(remote==null||scene==null||windows.isEmpty()||externalStageActive()
                ||!StagePresentation.shouldPrepareBackgroundHandoff(ending||switchingDefinition,started,
                        isChangingConfigurations(),externalPicker,stageBackgroundPrepared,false))return;
        android.view.Display display=scene.getDisplay();
        if(display==null||!ScreenOffPolicy.shouldReturnFocus(android.os.Build.VERSION.SDK_INT,
                display.getDisplayId(),isDeviceInteractive()&&!isKeyguardLocked()))return;
        // Once onStop hides the members, keyguard can be left with a focused display
        // but no input window. Request the verified host while it is still visible.
        // This is the existing one-way focus queue. Never forward lock-screen keys.
        for(AppWindow w:windows){
            if(w.display<=0||w.removed||w.closing||w.activityPaused)continue;
            try{remote.focusLiveWindow(0,session);}
            catch(android.os.RemoteException|RuntimeException ignored){}
            return;
        }
    }
    private void pauseStageForScreenOff(){
        if(!PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT))return;
        if(screenOffPaused||service==null)return;
        screenOffPaused=true;
        registerScreenOffUnlockReceiver();
        screenOffCycle=new ScreenOffPolicy();
        reconcileScreenOffDisplays();
    }
    private int[] activeScreenOffDisplays(){
        int[] ids=new int[windows.size()];
        int count=0;
        for(AppWindow w:windows){
            if(w.display>0&&!w.removed&&!w.closing&&railActivity.needsScreenOffPause(w.display))ids[count++]=w.display;
        }
        return count==ids.length?ids:java.util.Arrays.copyOf(ids,count);
    }
    // A load, resize or resume in flight when onStop ran can publish a display afterwards.
    private void reconcileScreenOffDisplays(int... reactivated){
        if(!stopped||!screenOffPaused||service==null||ending||switchingDefinition)return;
        ScreenOffPolicy cycle=screenOffCycle;
        if(cycle==null)return;
        int[] added=cycle.newlyActive(activeScreenOffDisplays(),reactivated);
        if(added.length==0)return;
        IWorkbenchService remote=service;
        worker.execute(()->{
            if(setScreenActiveReply(remote,added,false).success)return;
            main.post(()->{
                if(!stopped||!screenOffPaused||ending||switchingDefinition||remote!=service)return;
                int[] retry=cycle.retryTargets(screenOffCycle,added,activeScreenOffDisplays());
                if(retry.length>0)worker.execute(()->retryScreenActive(remote,retry,false));
            });
        });
    }
    private ScreenOffPolicy.WakeReply setScreenActiveReply(IWorkbenchService remote,int[] displays,boolean active){
        try{
            Bundle result=remote.setLiveWindowsActive(displays,active,session);
            if(result!=null&&result.getBoolean("success")){
                boolean stateChanged=result.getBoolean("stateChanged",true);
                int[] changed=active?result.getIntArray("changedDisplays"):null;
                return new ScreenOffPolicy.WakeReply(true,stateChanged,changed,null,null);
            }
            boolean stateChanged=result!=null&&result.getBoolean("stateChanged",false);
            int[] changed=active&&result!=null?result.getIntArray("changedDisplays"):null;
            int[] empty=extractEmptyDisplays(result,displays);
            int[] missing=extractMissingDisplays(result,displays,empty);
            android.util.Log.w("WorkbenchScene","Screen visibility rejected, active="+active
                    +" displays="+java.util.Arrays.toString(displays)
                    +" detail="+(result==null?null:result.getString("detail")));
            return new ScreenOffPolicy.WakeReply(false,stateChanged,changed,empty,missing);
        }catch(Exception error){
            android.util.Log.w("WorkbenchScene","Screen visibility failed, active="+active
                    +" displays="+java.util.Arrays.toString(displays),error);
            return new ScreenOffPolicy.WakeReply(false,false,null,null,null);
        }
    }
    // One failed transaction can contain a lost display. Give each surviving member one try.
    private void retryScreenActive(IWorkbenchService remote,int[] displays,boolean active){
        for(int display:displays)setScreenActiveReply(remote,new int[]{display},active);
    }
    private static boolean containsDisplay(int[] displays,int display){
        if(displays==null)return false;
        for(int item:displays)if(item==display)return true;
        return false;
    }
    private boolean resumeFromScreenOffIfNeeded(){
        ScreenOffPolicy cycle=screenOffCycle;
        if(cycle==null)return false;
        int[] displays=cycle.beginWake(activeScreenOffDisplays(),stageSurfaceFailures);
        screenOffPaused=false;
        if(displays==null||displays.length==0){
            if(cycle.wakeInFlight())return true;
            if(!cycle.hasPendingWake()&&!cycle.hasActiveWakeBatches())screenOffCycle=null;
            return false;
        }
        if(service==null){screenOffCycle=null;return false;}
        int generation=stageSurfaceGeneration;
        IWorkbenchService remote=service;
        int[] preWakeFrames=new int[displays.length];
        for(int i=0;i<displays.length;i++){
            for(AppWindow w:windows)if(w.display==displays[i]){preWakeFrames[i]=w.frames;break;}
        }
        worker.execute(()->{
            long requestedAt=System.nanoTime();
            ScreenOffPolicy.WakeOutcome outcome=ScreenOffPolicy.wakeDisplays(displays,
                    batch->setScreenActiveReply(remote,batch,true));
            main.post(()->{
                boolean currentCycle=cycle==screenOffCycle;
                boolean accepted=currentCycle&&cycle.acceptWakeResult(displays);
                boolean latestWake=currentCycle&&cycle.finishWake(displays);
                if(currentCycle&&!cycle.hasPendingWake()&&!cycle.hasActiveWakeBatches())screenOffCycle=null;
                if(!accepted||ending||remote!=service)return;
                for(int display:outcome.restored)railActivity.resumed(display);
                for(int display:outcome.failed)railActivity.markResumeRequired(display);
                boolean foreground=!paused&&!stopped&&!switchingDefinition&&!screenOffPaused&&generation==stageSurfaceGeneration;
                if(foreground){
                    for(int wokenDisplay:outcome.woken){
                        int startFrames=0;
                        for(int i=0;i<displays.length;i++)if(displays[i]==wokenDisplay){startFrames=preWakeFrames[i];break;}
                        AppWindow wokenWindow=windowForDisplay(wokenDisplay);
                        if(wokenWindow!=null&&!wokenWindow.removed&&!wokenWindow.closing){
                            wokenWindow.beginWakeTransition(requestedAt,startFrames,false);
                        }
                    }
                }
                List<AppWindow> reopenTargets=new ArrayList<>();
                for(int display:outcome.missing){
                    if(!containsDisplay(outcome.empty,display)){
                        railActivity.markResumeRequired(display);
                        continue;
                    }
                    AppWindow emptyWindow=windowForDisplay(display);
                    if(prepareEmptyWindowForReopen(emptyWindow,display,false,"应用已结束 · 点按重试")){
                        boolean visibleTarget=railPrimary(emptyWindow)
                                ||(parallelMode()&&parallelTile(emptyWindow)>=0)
                                ||(openCanvasMode()&&openCanvasSlot(emptyWindow)>=0);
                        if(foreground&&visibleTarget)reopenTargets.add(emptyWindow);
                    }
                }
                if(outcome.failed.length>0||outcome.missing.length>0){
                    android.util.Log.w("WorkbenchScene","SCREEN_WAKE_RECOVERY restored="
                            +java.util.Arrays.toString(outcome.restored)+" woken="
                            +java.util.Arrays.toString(outcome.woken)+" empty="
                            +java.util.Arrays.toString(outcome.empty)+" missing="
                            +java.util.Arrays.toString(outcome.missing)+" failed="
                            +java.util.Arrays.toString(outcome.failed));
                }
                if(foreground){
                    for(AppWindow target:reopenTargets)retryWindow(target,railPrimary(target),false);
                }
                if(!latestWake||!foreground)return;
                if(!resumeLoadedSelection(outcome.restored.length>0?outcome.restored:null))focusCurrent();
                if(outcome.failed.length>0)railActivityFailed=false;
                syncRailActivity();
                if(pendingNotification!=null)openPendingNotification();
            });
        });
        return true;
    }
    private void registerScreenOffUnlockReceiver(){
        if(screenOffUnlockReceiver!=null)return;
        android.content.BroadcastReceiver receiver=new android.content.BroadcastReceiver(){
            @Override public void onReceive(android.content.Context context,Intent intent){
                if(!Intent.ACTION_USER_PRESENT.equals(intent==null?null:intent.getAction()))return;
                unregisterScreenOffUnlockReceiver();
                if(stopped&&!restartingFromStop&&screenOffPaused&&!ending){
                    // Wait briefly so unlocking directly back into StageActivity cancels the handoff.
                    main.removeCallbacks(deferredScreenOffHandoff);
                    main.postDelayed(deferredScreenOffHandoff,350L);
                }
            }
        };
        screenOffUnlockReceiver=receiver;
        android.content.IntentFilter filter=new android.content.IntentFilter(Intent.ACTION_USER_PRESENT);
        try{
            if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,android.content.Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(receiver,filter);
        }catch(RuntimeException ignored){
            screenOffUnlockReceiver=null;
        }
    }
    private void unregisterScreenOffUnlockReceiver(){
        main.removeCallbacks(deferredScreenOffHandoff);
        android.content.BroadcastReceiver receiver=screenOffUnlockReceiver;
        if(receiver==null)return;
        screenOffUnlockReceiver=null;
        try{unregisterReceiver(receiver);}catch(RuntimeException ignored){}
    }
    private void resumeStageUi(boolean deferFocusAndRail){
        if(paused||ending||switchingDefinition)return;
        if(retryLocalImeOnResume&&!externalStageActive())setExternalImeOnPhone(false,true,false);
        activityProbe.markActive(SystemClock.uptimeMillis());
        main.removeCallbacks(portraitTick);
        main.postDelayed(portraitTick,PORTRAIT_PROBE_INTERVAL_MS);
        updateDockHold();if(!imagePicking)externalPicker=false;
        parallelEdgeGesture.updateExclusion(parallelEdgeAvailable());
        syncKeepScreenOn();
        syncPowerOverlay();
        if(!powerSampling&&!main.hasCallbacks(powerTick))schedulePower(true);
        syncTouchLayer();
        if(started){
            boolean enteredPrimary=applyGestureEntry();
            boolean sceneStale=!externalStageActive()&&scene!=null&&scene.getWidth()>0&&scene.getHeight()>0
                    &&StageReenterPolicy.sceneChanged(lastSceneWidth,lastSceneHeight,lastSceneDensityDpi,
                            scene.getWidth(),scene.getHeight(),stageDensityDpi());
            boolean canRelayout=externalStageActive()||!deferSceneRelayout();
            if(replanAfterClose){
                replanAfterClose=false;
                layoutDirty=true;
                if(workspaceMode()==WorkspaceMode.STAGE)holdPrimaryAspect();
                boolean consumeImeCompat=pendingImeCompatResize&&canRelayout;
                if(consumeImeCompat){
                    pendingImeCompatResize=false;
                    main.removeCallbacks(flushPendingImeCompat);
                }
                applyingImeCompatResize|=consumeImeCompat;
                try{relayout(false,true);}
                finally{if(consumeImeCompat)applyingImeCompatResize=false;}
            }else if((layoutDirty||sceneStale)&&canRelayout){
                boolean consumeImeCompat=pendingImeCompatResize;
                if(consumeImeCompat){
                    pendingImeCompatResize=false;
                    main.removeCallbacks(flushPendingImeCompat);
                }
                applyingImeCompatResize|=consumeImeCompat;
                try{relayout(false);}
                finally{if(consumeImeCompat)applyingImeCompatResize=false;}
            }else if(pendingImeCompatResize&&canRelayout){
                flushPendingImeCompatResize();
                if(enteredPrimary||!animating){liveReflow=false;arrange(false);}
            }else if(enteredPrimary||!animating){liveReflow=false;arrange(false);}
            boolean openingNotification=pendingNotification!=null&&pendingNotification.isWaitingForHost()&&!deferFocusAndRail;
            if(!deferFocusAndRail&&!openingNotification&&!resumeLoadedSelection(null))main.post(this::focusCurrent);
            scheduleLoads();scheduleMemory(MemorySamplingPolicy.Trigger.OPEN,false);
            loadDockRecents();
            if(!deferFocusAndRail&&!openingNotification)syncRailActivity();
            main.post(this::consumePendingUriCommand);
            if(openingNotification)main.post(this::openPendingNotification);
        }
    }
    private void captureUriTokenFromIntent(Intent intent){
        if(intent==null)return;
        String token=intent.getStringExtra(MainActivity.EXTRA_URI_TOKEN);
        if(token==null||token.isEmpty())return;
        if(WorkbenchUriDispatch.shared().peek(token,SystemClock.uptimeMillis())!=null){
            queuedUriToken=token;
        }
    }
    private WorkbenchUriDispatch.Pending peekPendingUriCommand(){
        String token=queuedUriToken;
        if(token==null)return null;
        WorkbenchUriDispatch.Pending pending=WorkbenchUriDispatch.shared().peek(token,SystemClock.uptimeMillis());
        if(pending==null&&token.equals(queuedUriToken))queuedUriToken=null;
        return pending;
    }
    private WorkbenchUriDispatch.Pending takePendingUriCommand(){
        String token=queuedUriToken;
        if(token==null)return null;
        WorkbenchUriDispatch.Pending pending=WorkbenchUriDispatch.shared().consume(token,SystemClock.uptimeMillis());
        if(token.equals(queuedUriToken))queuedUriToken=null;
        return pending;
    }
    private void consumePendingUriCommand(){
        if(ending||paused||stopped||!started||switchingDefinition)return;
        entryStatus.clear();
        WorkbenchUriDispatch.Pending pending=takePendingUriCommand();
        if(pending==null)return;
        executeUriCommand(pending);
    }
    private void executeUriCommand(WorkbenchUriDispatch.Pending pending){
        if(ending||pending==null||pending.command==null)return;
        WorkbenchUriPolicy.Command command=pending.command;
        final int generation=++uriCommandGeneration;
        uriRecents.cancel();
        switch(command.action){
            case OPEN:
                break;
            case OPEN_CURRENT: {
                String verified=resolveLauncherComponentFromRaw(pending.resolvedComponent);
                if(verified!=null){
                    addApp(verified);
                }else if(!pending.allowDeferredCurrentLookup){
                    notice("未能确认当前应用，已返回工作台");
                }else{
                    pendingUriLookup=generation;
                    uriRecents.load(components->{
                        if(pendingUriLookup==generation)pendingUriLookup=-1;
                        if(generation!=uriCommandGeneration||ending||paused||stopped||!started||switchingDefinition||isDestroyed())return;
                        String picked=resolveLauncherComponentFromRaw(
                                WorkbenchUriPolicy.pickCurrentComponent(components,pending.referrerPackage));
                        if(picked==null){
                            notice("未检测到可带入的前台应用");
                        }else{
                            addApp(picked);
                        }
                    },message->{
                        if(pendingUriLookup==generation)pendingUriLookup=-1;
                        if(generation==uriCommandGeneration&&!ending&&!paused&&!stopped&&!isDestroyed()){
                            notice(message==null?"未能读取当前应用":message);
                        }
                    });
                }
                break;
            }
            case FULLSCREEN: {
                boolean target=command.fullscreenState==WorkbenchUriPolicy.FullscreenState.ON
                        ||(command.fullscreenState==WorkbenchUriPolicy.FullscreenState.TOGGLE&&!presentation.workspaceFullscreen());
                setFullscreen(target);
                break;
            }
            case ADD_APP:
                pickApp();
                break;
            case OPEN_APP:
                openAppByPackage(command.packageName);
                break;
            case SHELF:
                if(transferController!=null)transferController.showShelf();
                break;
            case MENU:
                windowMenu();
                break;
            case MODE:
                if(command.mode==null)showModePicker(null);
                else switchWorkspaceMode(command.mode);
                break;
            case WORKSPACE:
                if(persistence!=null){
                    final String targetId=command.workspaceId;
                    pendingUriLookup=generation;
                    persistence.library(loaded->{
                        if(pendingUriLookup==generation)pendingUriLookup=-1;
                        if(generation!=uriCommandGeneration||ending||paused||stopped||!started||switchingDefinition||isDestroyed())return;
                        boolean exists=false;
                        if(loaded!=null&&loaded.saved!=null){
                            for(WorkspaceDefinition item:loaded.saved){
                                if(item!=null&&targetId.equals(item.id)){exists=true;break;}
                            }
                        }
                        if(!exists){
                            notice("这个工作台组合已删除");
                            return;
                        }
                        activateCombination(targetId,definition->{
                            if(ending||switchingDefinition||isDestroyed())return;
                            applyDefinition(definition);
                        },message->{
                            if(!ending&&!isDestroyed()){
                                notice(message==null?"这个工作台组合已删除":message);
                            }
                        });
                    },message->{
                        if(pendingUriLookup==generation)pendingUriLookup=-1;
                        if(generation==uriCommandGeneration&&!ending&&!isDestroyed()){
                            notice(message==null?"无法读取工作台组合":message);
                        }
                    });
                }
                break;
            case HOME:
                returnHome();
                break;
        }
    }
    private String resolveLauncherComponentFromRaw(String rawComponent){
        if(rawComponent==null||rawComponent.isEmpty())return null;
        ComponentName cn=ComponentName.unflattenFromString(rawComponent);
        if(cn==null)return null;
        return resolveLauncherComponent(cn.getPackageName(),cn);
    }
    /** Resolves strictly to a public ACTION_MAIN/CATEGORY_LAUNCHER entry for packageName. */
    private String resolveLauncherComponent(String packageName,ComponentName preferred){
        if(!WorkbenchUriPolicy.isValidPackageName(packageName)
                ||TaskTerminationPolicy.isProtectedWorkbenchPackage(packageName))return null;
        PackageManager pm=getPackageManager();
        try{
            Intent query=AppLaunchEntries.launcherIntent().setPackage(packageName);
            android.content.pm.ActivityInfo fallback=null;
            for(android.content.pm.ResolveInfo ri:pm.queryIntentActivities(query,0)){
                android.content.pm.ActivityInfo info=ri.activityInfo;
                if(!AppLaunchEntries.isPublicEntry(info)||!packageName.equals(info.packageName))continue;
                if(preferred!=null&&preferred.equals(AppLaunchEntries.component(info))){
                    return AppLaunchEntries.component(info).flattenToString();
                }
                if(fallback==null)fallback=info;
            }
            if(fallback!=null)return AppLaunchEntries.component(fallback).flattenToString();
        }catch(RuntimeException ignored){}
        return null;
    }
    private void openAppByPackage(String packageName){
        String component=resolveLauncherComponent(packageName,null);
        if(component==null){
            notice("未找到可打开的应用："+packageName);
            return;
        }
        addApp(component);
    }
    private int[] openStageDisplays(){
        int count=0;
        for(AppWindow window:windows)if(window.display>0)count++;
        int[] displays=new int[count];
        int index=0;
        for(AppWindow window:windows)if(window.display>0)displays[index++]=window.display;
        return displays;
    }
    private boolean stageSurfaceBlocksInput(AppWindow window){
        return stageSurfaceResumePending||stageReclaimPending||stageReclaimRunning||(!stageSurfaceFailures.isEmpty()&&stageSurfaceFailures.contains(window.display));
    }
    private void retryStageWindow(AppWindow target,boolean explicitSelection,Runnable after,int directedTarget){
        if(stageSurfaceResumePending||stageReclaimRunning||ending||switchingDefinition||stopped||service==null)return;
        if(explicitSelection)selection.retrySurface(target.id,after,directedTarget);
        else selection.retryTouch(target.id);
        if(StagePresentation.parkBackgroundSurfaces(android.os.Build.MANUFACTURER,
                android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT))restoreStageSurfaces(0);
        else reconcileStageTasks(0);
    }
    private void finishStageSelection(){
        StageSelection.Request request=selection.takeDeferred();
        if(request==null)return;
        AppWindow retryTarget=byId(request.windowId);
        if(retryTarget==null||retryTarget.removed||retryTarget.closing)return;
        if(!request.retryingSurface()){
            select(retryTarget,request.after,null,0,request.directedTarget);
            return;
        }
        boolean failed=stageSurfaceFailures.remove(retryTarget.display);
        if(failed){
            railActivity.forget(retryTarget.display);
            retryTarget.activityPaused=false;retryTarget.pauseEscapeGuard.onResumedOrReset();
            retryTarget.clearRailFrame();
            retryTarget.failed=true;retryTarget.ready=false;
        }
        // A Dock or keyboard request still selects its target. A touch on a blocked
        // floating window only asks to repair the surface, even when after is null.
        if((request.explicitlySelected()&&!failed)
                ||(!floatingControlsMode()&&(!slots.primaryCard(retryTarget.id)||request.after!=null)))
            select(retryTarget,request.after,null,0,request.directedTarget);
        else if(failed)retryWindow(retryTarget,true,true);
        else focusCurrent();
    }
    private void parkStageSurfaces(){
        stageReclaimPending=false;stageReclaimRunning=false;
        if(!StagePresentation.reclaimTasksAfterStop(ending,started,isChangingConfigurations())||service==null
                ||!StagePresentation.parkBackgroundSurfaces(android.os.Build.MANUFACTURER,
                        android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT))return;
        retainExitFrames();
        stageSurfacesParked=true;
        ++stageSurfaceGeneration;
        syncAllTextureOpacity();
        IWorkbenchService remote=service;
        worker.execute(()->{
            try{
                Bundle result=remote.setLiveStagePresented(false,session);
                if(!result.getBoolean("success"))android.util.Log.w("WorkbenchScene","Unable to park workspace surfaces");
            }catch(Exception error){android.util.Log.w("WorkbenchScene","Workspace surface park failed",error);}
        });
    }
    private void snapshotStageTasks(){
        stageReclaimRunning=false;
        if(!StagePresentation.reclaimTasksAfterStop(ending,started,isChangingConfigurations())||service==null)return;
        retainExitFrames();
        stageReclaimPending=true;
        ++stageSurfaceGeneration;
        syncAllTextureOpacity();
        IWorkbenchService remote=service;
        worker.execute(()->{
            try{remote.reconcileLiveStage(true,session);}
            catch(Exception|LinkageError error){android.util.Log.w("WorkbenchScene","Workspace task snapshot failed",error);}
        });
    }
    private void restoreStageSurfaces(int attempt){
        if(ending||switchingDefinition||stopped||service==null)return;
        stageSurfacesParked=false;stageSurfaceResumePending=true;
        int generation=++stageSurfaceGeneration;
        syncAllTextureOpacity();
        IWorkbenchService remote=service;
        worker.execute(()->{
            Bundle result;
            try{result=remote.setLiveStagePresented(true,session);
                if(result!=null&&result.getBoolean("success"))main.post(()->{if(!ending&&externalStageActive())externalPresenter.syncMouseOutput();});}
            catch(Exception error){android.util.Log.w("WorkbenchScene","Workspace surface resume failed",error);result=new Bundle();}
            Bundle reply=result==null?Bundle.EMPTY:result;
            main.post(()->{
                if(ending||stopped||generation!=stageSurfaceGeneration||remote!=service)return;
                StageReclaimPolicy.Decision decision=StageReclaimPolicy.decide(
                        reply.getBoolean("success"),reply.getBoolean("hostPending"),reply.getBoolean("physicalRootPending"),attempt,
                        reply.getIntArray("failedDisplays"),openStageDisplays());
                if(decision.retry){
                    main.postDelayed(()->{
                        if(!ending&&!stopped&&generation==stageSurfaceGeneration)restoreStageSurfaces(attempt+1);
                    },decision.retryDelayMs);
                    return;
                }
                stageSurfaceResumePending=false;
                stageSurfacesParked=decision.keepPending;
                stageSurfaceFailures.clear();
                for(int display:decision.failureDisplays)stageSurfaceFailures.add(display);
                if(StageReenterPolicy.reconcileMarksAllFailed(
                        reply.getBoolean("success"),stageSurfaceFailures.size(),reply.getBoolean("hostPending"))){
                    for(AppWindow window:windows)if(window.display>0)stageSurfaceFailures.add(window.display);
                }
                java.util.Map<Integer,Long> reclaimedAfter=new java.util.HashMap<>();
                int[] reclaimed=reply.getIntArray("reclaimedDisplays");
                long[] perDisplayAfter=reply.getLongArray("reclaimedFrameAfterNanos");
                long fallbackAfter=reply.getLong("frameAfterNanos",0L);
                if(reclaimed!=null){
                    for(int i=0;i<reclaimed.length;i++){
                        long after=(perDisplayAfter!=null&&i<perDisplayAfter.length&&perDisplayAfter[i]>0L)
                                ?perDisplayAfter[i]:fallbackAfter;
                        reclaimedAfter.put(reclaimed[i],after);
                    }
                }
                for(AppWindow window:windows){
                    if(stageSurfaceFailures.contains(window.display))window.showSurfaceFailure();
                    else{
                        Long after=reclaimedAfter.get(window.display);
                        window.markPostReclaimPending(after!=null?after:fallbackAfter);
                        window.secureWindow.onReclaimed();
                        window.showFrame();
                    }
                }
                resumeStageUi(false);
                if(!reclaimedAfter.isEmpty())scheduleImeProbe(inputTarget(),250);
                finishStageSelection();
                if(!decision.keepPending)handlePendingAppLockResume(reply.getString("appLockUnlockedWindowId"));
                syncAllTextureOpacity();
            });
        });
    }
    private void reconcileStageTasks(int attempt){
        if(ending||switchingDefinition||stopped||service==null)return;
        stageReclaimPending=false;stageReclaimRunning=true;
        int generation=++stageSurfaceGeneration;
        syncAllTextureOpacity();
        IWorkbenchService remote=service;
        worker.execute(()->{
            Bundle result;
            try{result=remote.reconcileLiveStage(false,session);}
            catch(Exception|LinkageError error){android.util.Log.w("WorkbenchScene","Workspace task reconcile failed",error);result=new Bundle();}
            Bundle reply=result==null?Bundle.EMPTY:result;
            main.post(()->{
                if(ending||stopped||generation!=stageSurfaceGeneration||remote!=service)return;
                stageReclaimRunning=false;
                applyReconciledDisplayChanges(reply);
                StageReclaimPolicy.Decision decision=StageReclaimPolicy.decide(
                        reply.getBoolean("success"),reply.getBoolean("hostPending"),reply.getBoolean("physicalRootPending"),attempt,
                        reply.getIntArray("failedDisplays"),openStageDisplays());
                stageReclaimPending=decision.keepPending;
                if(decision.retry){
                    main.postDelayed(()->{
                        if(!ending&&!stopped&&generation==stageSurfaceGeneration)reconcileStageTasks(attempt+1);
                    },decision.retryDelayMs);
                    return;
                }
                stageSurfaceFailures.clear();
                for(int display:decision.failureDisplays)stageSurfaceFailures.add(display);
                if(StageReenterPolicy.reconcileMarksAllFailed(
                        reply.getBoolean("success"),stageSurfaceFailures.size(),reply.getBoolean("hostPending"))){
                    for(AppWindow window:windows)if(window.display>0)stageSurfaceFailures.add(window.display);
                }
                java.util.Map<Integer,Long> reclaimedAfter=new java.util.HashMap<>();
                int[] reclaimed=reply.getIntArray("reclaimedDisplays");
                long[] perDisplayAfter=reply.getLongArray("reclaimedFrameAfterNanos");
                long fallbackAfter=reply.getLong("frameAfterNanos",0L);
                if(reclaimed!=null){
                    for(int i=0;i<reclaimed.length;i++){
                        long after=(perDisplayAfter!=null&&i<perDisplayAfter.length&&perDisplayAfter[i]>0L)
                                ?perDisplayAfter[i]:fallbackAfter;
                        reclaimedAfter.put(reclaimed[i],after);
                    }
                }
                for(AppWindow window:windows){
                    if(window.display<0){
                        if(window.failed)window.showSurfaceFailure();
                    }else if(stageSurfaceFailures.contains(window.display)){
                        window.showSurfaceFailure();
                    }else{
                        Long after=reclaimedAfter.get(window.display);
                        if(after!=null)window.markPostReclaimPending(after);
                        else if(window.pendingPhysicalReturn)main.post(()->settlePhysicalReturn(window));
                        window.secureWindow.onReclaimed();
                        window.showFrame();
                    }
                }
                // A handoff moved the roots off their displays. Wake only after reclaiming them.
                resumeStageUi(!decision.keepPending&&resumeFromScreenOffIfNeeded());
                if(!reclaimedAfter.isEmpty())scheduleImeProbe(inputTarget(),250);
                finishStageSelection();
                if(!decision.keepPending)handlePendingAppLockResume(reply.getString("appLockUnlockedWindowId"));
                syncAllTextureOpacity();
            });
        });
    }
    private void applyReconciledDisplayChanges(Bundle reply){
        boolean anyChanged=false;
        String[] remappedWindows=reply.getStringArray("remappedWindowIds");
        int[] remappedDisplays=reply.getIntArray("remappedDisplayIds");
        if(remappedWindows!=null&&remappedDisplays!=null){
            int count=Math.min(remappedWindows.length,remappedDisplays.length);
            for(int i=0;i<count;i++){
                AppWindow w=byWindowId(remappedWindows[i]);
                int nextDisplay=remappedDisplays[i];
                if(w==null||w.removed||w.closing||nextDisplay<=0||w.display==nextDisplay)continue;
                int oldDisplay=w.display;
                railActivity.remapDisplay(oldDisplay,nextDisplay);
                if(w.supportsPlayerBrightness&&oldDisplay>0)playerBrightness.cancel(oldDisplay);
                w.setLiveDisplay(nextDisplay);
                w.portraitImeKnown=false;w.portraitImeVisible=false;w.portraitProbedAt=0;
                anyChanged=true;
            }
        }
        String[] droppedWindows=reply.getStringArray("droppedWindowIds");
        if(droppedWindows!=null){
            for(String droppedId:droppedWindows){
                AppWindow w=byWindowId(droppedId);
                if(w==null||w.removed||w.closing)continue;
                if(w.display<0&&w.failed&&!w.requested)continue;
                int oldDisplay=w.display;
                if(oldDisplay>0){
                    railActivity.forget(oldDisplay);
                    if(w.supportsPlayerBrightness)playerBrightness.cancel(oldDisplay);
                }
                w.setLiveDisplay(-1);
                w.pendingCloseDisplay=-1;
                w.requested=false;w.ready=false;w.failed=true;
                w.activityPaused=false;w.pauseEscapeGuard.onResumedOrReset();
                canvasBudget.release(w.id);w.qualityChosen=false;w.plannedBufferEdge=0;
                w.showSurfaceFailure();
                anyChanged=true;
            }
        }
        if(anyChanged){
            focusGate.invalidate();
            syncPlayerBrightness();
            syncTransferCatchers();
        }
        if(reply.getBoolean("phoneImeFailed")&&phoneKeyboardRequested())noticePhoneImeFailure();
    }
    @Override public void onTrimMemory(int level){super.onTrimMemory(level);if(stopped&&level>=TRIM_MEMORY_COMPLETE&&!ending)leave();}
    @Override protected void onSaveInstanceState(Bundle outState){
        super.onSaveInstanceState(outState);
        if(reconnectingStage)outState.putBoolean(STATE_RECONNECTING,true);
        if(draft!=null){
            WorkspaceMode localMode=externalPresenter!=null
                    ?externalPresenter.persistedWorkspaceMode(workspaceMode())
                    :workspaceMode();
            outState.putString(STATE_SESSION_PROCESS_ID,PROCESS_SESSION_ID);
            outState.putString(STATE_SESSION_WORKSPACE_MODE,localMode.name());
        }
    }
    @Override protected void onStop(){
        releasePictureExitFrame();
        main.removeCallbacks(deferredBackgroundHandoff);
        clearLauncherPin();
        super.onStop();stopped=true;restartingFromStop=false;suppressUserLeaveUntilUptimeMs=0L;if(pendingNotification!=null)finishNotification(null);releaseAllDisplayMirrors();syncKeepScreenOn();syncTouchLayer();main.removeCallbacks(memoryTick);stopPowerSampling();
        StageReclaimPolicy.InterruptedResume interrupted=StageReclaimPolicy.interruptedOnStop(
                stageReclaimRunning,stageSurfaceResumePending);
        if(interrupted!=StageReclaimPolicy.InterruptedResume.NONE){
            ++stageSurfaceGeneration;
            stageReclaimRunning=false;
            stageSurfaceResumePending=false;
            stageSurfacesParked=interrupted==StageReclaimPolicy.InterruptedResume.SURFACES;
            stageReclaimPending=!stageSurfacesParked;
        }
        boolean parkSurfaces=StagePresentation.parkBackgroundSurfaces(android.os.Build.MANUFACTURER,
                android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT);
        boolean interactive=isDeviceInteractive();
        boolean keyguardLocked=isKeyguardLocked();
        boolean supportsScreenOffPause=PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT);
        boolean screenOffPause=supportsScreenOffPause&&!parkSurfaces&&!switchingDefinition
                &&(StagePresentation.shouldPauseForScreenOff(ending||switchingDefinition,started,
                        isChangingConfigurations(),externalPicker,stageBackgroundPrepared,false,
                        interactive,keyguardLocked)
                    ||(!ending&&started&&!isChangingConfigurations()&&!externalPicker
                        &&screenOffPaused&&(!interactive||keyguardLocked)));
        if(!isChangingConfigurations())miniProgramDisplay=-1;
        if(rotationController!=null)rotationController.onStop(isChangingConfigurations(),screenOffPause);
        if(externalPresenter!=null)externalPresenter.onStop(!ending&&!switchingDefinition&&!externalPicker&&!isChangingConfigurations());
        if(!ending&&!switchingDefinition&&!externalPicker&&!isChangingConfigurations()){
            if(desktopController!=null)desktopController.clearVeilsImmediate();
            clearRailSplitPreview();trackingRail=false;touchedSide=null;railDismissReady=false;railDragArmed=false;railDragDirect=false;railReordering=false;railReorderChanged=false;railReorderSlot=-1;railMenuHolding=false;main.removeCallbacks(armRailDrag);
            cancelOpenCanvasPeek();
            for(AppWindow w:new ArrayList<>(windows)){w.cancelTouch();w.sweep.snap(0);w.sweepY.snap(0);w.railDragging=false;if(w.closing)remove(w);}arrange(false);stopAnimation();liveReflow=false;
            main.removeCallbacks(loadTick);saveState();
        }
        if(persistence!=null)persistence.flushCurrent();
        if(sceneDiagnostics!=null)sceneDiagnostics.flush();
        if(parkSurfaces&&!switchingDefinition)parkStageSurfaces();
        else if(screenOffPause){
            if(screenOffPaused)registerScreenOffUnlockReceiver();
            else pauseStageForScreenOff();
        }else if(StagePresentation.shouldSnapshotOnStop(ending||switchingDefinition,started,isChangingConfigurations(),
                externalPicker,stageBackgroundPrepared,false,interactive,keyguardLocked)){
            if(screenOffPaused){
                unregisterScreenOffUnlockReceiver();
                screenOffPaused=false;
            }
            snapshotStageTasks();
        }
    }
    @Override protected void onDestroy(){
        releasePictureExitFrame();
        if(entryStatus!=null)entryStatus.clear();
        main.removeCallbacks(pinFocusTimeout);
        suppressUserLeaveUntilUptimeMs=0L;
        clearNotifications();
        discardPreparedFrame();
        if(desktopController!=null)desktopController.clearVeilsImmediate();
        main.removeCallbacks(desktopTrayMemoryTick);
        if(desktopTrayMonitor!=null)desktopTrayMonitor.release();
        if(externalPresenter!=null)externalPresenter.close();
        if(externalDisplay!=null)externalDisplay.close();
        releaseAllDisplayMirrors();backgroundPickReturn=null;main.removeCallbacks(relaxRefreshRate);main.removeCallbacks(flushPendingImeCompat);main.removeCallbacks(transferEdgeScrollTick);unregisterDefaultImeObserver();unregisterScreenOffUnlockReceiver();if(rotationController!=null)rotationController.onDestroy();if(transferController!=null)transferController.destroy();if(oneStepController!=null)oneStepController.release();if(touchLayer!=null)touchLayer.close();if(imeLayer!=null)imeLayer.close();if(backGesture!=null)backGesture.close();if(active.get()==this){active.clear();WorkbenchUriDispatch.shared().cancel(queuedUriToken);queuedUriToken=null;}BridgeState.remove(bridgeListener);if(!ending)release();ending=true;uriCommandGeneration++;stopPowerSampling();worker.shutdown();sampler.shutdown();if(powerSampler!=null)powerSampler.shutdown();icons.shutdownNow();background.close();dockRecents.close();uriRecents.close();if(dockCatalog!=null)dockCatalog.close();if(packageEvents!=null)packageEvents.close();super.onDestroy();}
    @Override public void onConfigurationChanged(Configuration config){
        releasePictureExitFrame();
        desktopMouse.exit();
        if(oneStepController!=null)oneStepController.cancelVideoDrag();
        if(externalPresenter!=null)externalPresenter.cancelInput();
        cancelCornerDrag();
        discardPreparedFrame();
        if(externalStageActive()&&imeLayer!=null&&imeLayer.needsRotationRefresh(config.orientation))
            scheduleRotatedImeRefresh(inputTarget());
        if(board!=null)board.cancel();
        if(desktopController!=null)desktopController.cancel();
        if(activeDialog!=null&&(activeDialog instanceof SliceEditor||activeDialog==spatialWindowMenu
                ||activeDialog==desktopWindowMenu))activeDialog.dismiss();
        if(transferController!=null)transferController.cancel();
        if(toolbar!=null)toolbar.cancelDrag();
        if(floatingHub!=null)floatingHub.cancelDrag();
        if(capsuleDropOverlay!=null)capsuleDropOverlay.hide();
        uriCommandGeneration++;uriRecents.cancel();
        deactivateAllDisplayMirrors();
        liveReflow=false;dismissDockInteraction();
        for(AppWindow w:windows){w.cancelTouch();w.pendingPhysicalReturn=false;w.directRotation.clearSpring();}
        fullscreenContentCard=null;
        if(fullscreenMotion.active()){
            scene.getViewTreeObserver().removeOnPreDrawListener(fullscreenLayout);
            fullscreenMotion.cancelLayout();
            renderFullscreenChrome();
            syncFloatingHubAndDockBounds();
            syncSystemGestureExclusion();
        }
        if(splitDivider!=null)splitDivider.cancel();
        cancelParallelResize();
        cancelHyperDrag();
        if(openCanvasOverlay!=null)openCanvasOverlay.cancelInteractions();
        cancelOpenCanvasPeek();
        parallelEdgeGesture.cancel();
        super.onConfigurationChanged(config);
        if(chromeDensityDpi!=stageDensityDpi())syncModeControllerDensities();
        refreshWindowCrops();if(rotationController!=null)rotationController.onConfigurationChanged();if(backGesture!=null)backGesture.cancel();configureFullscreenWindow();layoutDirty=true;scene.requestLayout();
    }
    private boolean stageChromeReady(){
        return StageReenterPolicy.isChromeReady(draft!=null,started,backdropHost!=null&&backdropHost.isSceneReady());
    }
    private void relayout(){relayout(liveReflow);}
    private void relayout(boolean animate){
        relayout(animate,false);
    }
    private void relayout(boolean animate,boolean externalMetrics){
        portraitHint.hide();
        secureWindowBanner.hide();
        imeCompatBanner.hide();
        if(ending||fullscreenMotion.waitingForLayout()||scene.getWidth()==0||scene.getHeight()==0)return;
        if(!stageChromeReady())return;
        if(started&&!externalStageActive()&&deferSceneRelayout()){layoutDirty=true;return;}
        syncPersistentDockInsets();
        if(parallelMode())syncParallelTiles();
        else if(openCanvasMode())syncOpenCanvas();
        else if(hyperMode()){
            syncHyperSession();
            if(hyperSession.restoreInputIfResized(scene.getWidth(),hyperViewportHeight(),
                    getResources().getDisplayMetrics().density,presentation.workspaceFullscreen()))layoutDirty=true;
        }
        updateStageControls();
        int sceneW=scene.getWidth(),sceneH=scene.getHeight();
        boolean workspaceFullscreen=presentation.workspaceFullscreen();
        int sceneDpi=stageDensityDpi();
        boolean sceneChanged=started&&StageReenterPolicy.sceneChanged(
                lastSceneWidth,lastSceneHeight,lastSceneDensityDpi,sceneW,sceneH,sceneDpi);
        boolean axesChanged=sceneChanged&&!applyingFullscreenLayout
                &&WindowCanvasPolicy.axesFlipped(lastSceneWidth,lastSceneHeight,sceneW,sceneH);
        boolean stageRotation=axesChanged&&!externalStageActive()&&workspaceMode()==WorkspaceMode.STAGE;
        boolean rotationResize=stageRotation||WindowCanvasPolicy.holdOneStepLayout(workspaceMode(),externalStageActive(),
                axesChanged,parallelLayoutChanged,oneStepVideo.active());
        if(sceneChanged)layoutDirty=true;
        if(layoutDirty&&openCanvasMode()){
            if(openCanvasDragBase!=null)openCanvasOverlay.cancelInteractions();
            cancelOpenCanvasPeek();
        }
        lastSceneWidth=sceneW;lastSceneHeight=sceneH;lastSceneDensityDpi=sceneDpi;
        if(sceneChanged&&refitSplitEmphasis()){
            layoutDirty=true;
            updateStageControls();
        }
        android.graphics.Rect bounds=stageBounds();
        CanvasSize size=CanvasSize.from(bounds.width(),bounds.height(),sceneDpi);
        if(stylePreviewing){
            cancelCornerDrag();
            if(stageMenuDialog instanceof WorkbenchDialog)StageMenu.cancelActiveSliderPreview((WorkbenchDialog)stageMenuDialog);
            cancelStylePreview();
        }
        if(size.width!=logicalWidth||size.height!=logicalHeight||size.density!=density||layoutDirty){
            layoutDirty=false;presentation.clearPrimaryCanvasRequest();resizeCanvas(size,animate,workspaceFullscreen,false,
                    null,externalMetrics||rotationResize||sceneChanged&&!workspaceFullscreen&&!floatingControlsMode()&&!applyingFullscreenLayout,
                    sceneChanged,stageRotation);
        }
        arrange(animate);
        // Existing textures do not receive another surface-available callback on reflow.
        if(started&&!restoring&&(individualActivityMode()||oneStepMode()))enqueueDeferredWindows(true);
        saveState();
        refreshDock();if(appPanel!=null&&appPanel.isShowing())appPanel.configurationChanged();
        if(activeDialog instanceof WorkbenchDialog){
            if(activeDialog==stageMenuDialog){
                WorkbenchDialog menuDlg=(WorkbenchDialog)activeDialog;
                int[] vp=menuUsableViewportDp();
                AppWindow target=spatialMode()?inputTarget():null;
                boolean sliceChanged=spatialMode()&&StageMenu.showsSliceRestore(menuDlg)!=(target!=null&&target.region!=null);
                boolean twoColumn=StageMenuPresentation.useTwoColumnLayout(vp[0],vp[1]);
                if(sliceChanged||StageMenu.needsLayoutRefresh(menuDlg,twoColumn,hyperMode(),!isPortraitSceneNow())){
                    StageMenu.cancelActiveSliderPreview(menuDlg);
                    menuDlg.dismiss();
                    windowMenu();
                }else{
                    StageMenu.updateDirectStyle(menuDlg,style,isPhonePortraitNow(),isPortraitSceneNow(),presentation.workspaceFullscreen());
                    if(externalStageActive()){
                        StageMenu.updateExternalDpi(menuDlg,externalPresenter.effectiveGlobalDpi(),
                                externalPresenter.defaultGlobalDpi(),externalPresenter.customGlobalDpi()>0,
                                externalPresenter.quickGlobalDpiOptions());
                    }
                    menuDlg.fit();
                }
            }else{
                ((WorkbenchDialog)activeDialog).fit();
            }
        }syncRailActivity();syncSystemGestureExclusion();
    }
    @android.annotation.SuppressLint("RtlHardcoded")
    private static int edgeGravity(boolean right){return right?Gravity.RIGHT:Gravity.LEFT;}
    private void positionTopRailHandle(){
        if(topRailHandle==null||scene==null||scene.getWidth()==0)return;
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)topRailHandle.getLayoutParams();
        topRailHandle.setTranslationX((scene.getWidth()-lp.width)/2f);
        StageLayout cur=layout();
        float stripBottom=cur.topRail()?presentedRailBottom():0f;
        topRailHandle.setTranslationY(cur.menuHandleTop(stripBottom,lp.height,
                presentation.immersive()?menuCutoutTop:0));
    }
    private void syncHubActionStates(){
        WorkspaceMode mode=workspaceMode();
        boolean editable=StageChromePolicy.isRailActiveActionEditable(mode,Build.VERSION.SDK_INT);
        boolean active=editable&&railActivity.keepActive();
        String desc=StageChromePolicy.railActiveActionDescription(active,editable,mode,Build.VERSION.SDK_INT);
        if(toolbar!=null)toolbar.setRailActiveState(active,editable,desc);
        if(floatingHub!=null)floatingHub.setRailActiveState(active,editable,desc);
    }
    private void updateStageControls(){
        syncHubActionStates();
        StageChromePolicy.GlobalControl ctrl=globalControl();
        presentStageBar(ctrl);
        if(ctrl==StageChromePolicy.GlobalControl.NONE){
            if(topRailHandle!=null){
                topRailHandle.setVisibility(View.GONE);
                setChromeButtonInteractive(topRailHandle,false);
            }
            if(floatingHub!=null)floatingHub.setVisibility(View.GONE);
            return;
        }
        boolean showStageBar=ctrl==StageChromePolicy.GlobalControl.STAGE_BAR;
        boolean showTopHandle=ctrl==StageChromePolicy.GlobalControl.TOP_HANDLE_WITH_HUB;
        boolean oneStep=ctrl==StageChromePolicy.GlobalControl.ONE_STEP_HEADER;
        if(topRailHandle!=null){
            topRailHandle.setVisibility(showTopHandle?View.VISIBLE:View.GONE);
            setChromeButtonInteractive(topRailHandle,showTopHandle);
            if(showTopHandle)positionTopRailHandle();
        }
        if(oneStep&&oneStepController!=null){
            oneStepController.applyChromeLayout();
            oneStepController.syncWindows();
        }
        previewParallelEdge(parallelEdgeProgress);
        syncParallelEdgeGesture();
        WindowInsets insets=scene.getRootWindowInsets();
        if(insets!=null)positionRestore(insets);
        else syncFloatingHubAndDockBounds();
        positionPowerOverlay();
        if(!showStageBar)return;
        if(toolbar.isDragging())return;
        FrameLayout.LayoutParams bar=(FrameLayout.LayoutParams)toolbar.getLayoutParams();
        int barWidth=Math.round(railWidth());
        int barHeight=toolbar.desiredHeightPx(barWidth);
        if(bar.width!=barWidth||bar.height!=barHeight){
            bar.width=barWidth;
            bar.height=barHeight;
            toolbar.setLayoutParams(bar);
        }
        toolbar.fit(barWidth);
        toolbar.snapTo(stageBarX(barWidth),stageBarY(barHeight),false);
    }
    private boolean cardHasStaleCanvas(int windowId){
        WorkspaceCard card=slots.card(windowId);
        if(card==null)return false;
        for(AppWindow w:windows){
            WorkspaceCard other=slots.card(w.id);
            if(other!=null&&card.id.equals(other.id)&&w.canvasStale)return true;
        }
        return false;
    }
    private boolean cardHasOrientationMismatch(int windowId){
        WorkspaceCard card=slots.card(windowId);
        if(card==null||logicalWidth<=0||logicalHeight<=0)return false;
        boolean stageLandscape=logicalWidth>logicalHeight;
        for(AppWindow w:windows){
            WorkspaceCard other=slots.card(w.id);
            if(other!=null&&card.id.equals(other.id)&&!w.portraitCanvas
                    &&w.canvasWidth>0&&w.canvasHeight>0
                    &&(w.canvasWidth>w.canvasHeight)!=stageLandscape)return true;
        }
        return false;
    }
    private void adaptFullscreenPrimary(){
        if(floatingControlsMode()||ending||paused||stopped||resizing||animating||layoutDirty||trackingRail||stylePreviewing)return;
        for(AppWindow w:windows)if(w.touching&&slots.primaryCard(w.id))return;
        if(!presentation.takePrimaryCanvasRequest())return;
        resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,presentation.workspaceFullscreen(),true);
    }
    // WM can composite its old task snapshot into the first buffer of the new orientation.
    // Keep a bounded, proportional preview over that transition, including a newly selected
    // side pane. A rail cover transform affects the View only, not the source buffer.
    private void previewWindowRotation(CanvasUpdate update,boolean spatialTurn){
        AppWindow w=update.window;
        if(!update.awaitFrame||w.bufferEdge!=0||!w.isShown()||w.getAlpha()<=0f
                ||!w.canPreviewResize(!spatialTurn))return;
        if(spatialTurn){
            if(!spatial.isVisible(w.windowId)||board.moving()
                    ||w.canvasWidth==update.size.width&&w.canvasHeight==update.size.height)return;
        }else if(!slots.primaryCard(w.id)||!WindowCanvasPolicy.axesFlipped(
                w.canvasWidth,w.canvasHeight,update.size.width,update.size.height))return;
        SurfaceTexture source=w.activeSurface;
        WindowCanvasPolicy.RotationPreview preview=new WindowCanvasPolicy.RotationPreview(w.secureWindow);
        hyperResize.capture(source,w.canvasWidth,w.canvasHeight,image->{
            boolean visible=spatialTurn?spatialMode()&&spatial.isVisible(w.windowId)&&!board.moving()
                    :oneStepMode()&&!externalStageActive()&&!oneStepVideo.active()&&slots.primaryCard(w.id);
            if(!ending&&!paused&&!stopped
                    &&preview.acceptsCopy(visible,!update.obsolete&&w.inputResize==update,w.secureWindow)
                    &&w.display==update.display&&w.canvasRevision==update.revision&&w.activeSurface==source
                    &&w.canPreviewResize(!spatialTurn)){
                update.spatialPreview=spatialTurn;
                update.rotationPreview=preview;
                w.showResizePreview(update,image,spatialTurn);
            }else image.recycle();
        });
    }
    private void resizeCanvas(CanvasSize size,boolean animate,boolean fullscreenCanvas,boolean primaryOnly){
        resizeCanvas(size,animate,fullscreenCanvas,primaryOnly,null,false);
    }
    private void resizeCanvas(CanvasSize size,boolean animate,boolean fullscreenCanvas,boolean primaryOnly,
                              List<AppWindow> selectedWindows){
        resizeCanvas(size,animate,fullscreenCanvas,primaryOnly,selectedWindows,false);
    }
    private void resizeCanvas(CanvasSize size,boolean animate,boolean fullscreenCanvas,boolean primaryOnly,
                              List<AppWindow> selectedWindows,boolean sceneResize){
        resizeCanvas(size,animate,fullscreenCanvas,primaryOnly,selectedWindows,sceneResize,false,false);
    }
    private void resizeCanvas(CanvasSize size,boolean animate,boolean fullscreenCanvas,boolean primaryOnly,
                              List<AppWindow> selectedWindows,boolean sceneResize,boolean sceneChanged,boolean stageRotation){
        boolean nonStageTiled=floatingControlsMode();
        boolean liveSplit=splitPreview!=null,keepLive=sceneResize||liveSplit||liveReflow||animate||nonStageTiled;
        boolean wholeScene=!primaryOnly&&selectedWindows==null;
        boolean fullscreenToggle=applyingFullscreenLayout;
        boolean alignFullscreenCanvas=sceneResize||applyingStyleLayout||primaryOnly||fullscreenToggle||selectedWindows!=null
                ||stageSplitTransition;
        android.graphics.Rect localDisplay=wholeScene&&sceneChanged&&!externalStageActive()&&!windows.isEmpty()
                ?stageMaxBounds():null;
        boolean parallelTransition=parallelLayoutChanged;
        if(wholeScene){
            parallelLayoutChanged=false;
            for(AppWindow w:new ArrayList<>(windows))if(w.closing)remove(w);
        }
        int oldWidth=logicalWidth,oldHeight=logicalHeight,oldDensity=density;
        boolean externalDesktop=wholeScene&&desktopMode()&&externalStageActive();
        boolean previewDesktopResize=wholeScene&&desktopMode()&&(applyingTaskbarHeight
                ||externalDesktop&&(sceneChanged||size.width!=oldWidth||size.height!=oldHeight));
        logicalWidth=size.width;logicalHeight=size.height;density=size.density;
        if(wholeScene&&oneStepMode()&&oneStepController!=null)oneStepController.showVideoDrop(false);
        if(wholeScene){clearRailSplitPreview();trackingRail=false;touchedSide=null;if(!liveReflow&&!animate)stopAnimation();}
        boolean deferSideWindows=!nonStageTiled&&wholeScene;
        boolean fitVideoPanes=oneStepMode()&&(changingVideoLayout||oneStepVideo.active());
        int deferredSideCount=0;
        boolean stageAspectChange=false;
        boolean deferredStageFit=false;
        List<AppWindow> changedWindows=new ArrayList<>();
        for(AppWindow w:windows){
            if(primaryOnly&&(!slots.primaryCard(w.id)||w.closing))continue;
            if(selectedWindows!=null&&!selectedWindows.contains(w))continue;
            if(!animate||!w.railDragging){w.sweep.snap(0);w.sweepY.snap(0);w.railDragging=false;}
            // A pane leaving the main split still owns its narrow split buffer. Reflow it
            // before the normal pause capture, even when the rail is not kept active.
            boolean detached=wholeScene&&separatingSplit!=null&&w.display>0&&!w.closing
                    &&WindowCanvasPolicy.detachedPreview(separatingSplit,slots.card(w.id),slots.primaryCard(w.id));
            // Let the primary card finish rotating first; live rail previews catch up in fitResumedRail().
            if(deferSideWindows&&!detached&&w.display>=0&&!slots.primaryCard(w.id)&&!w.closing&&!w.explicitDensityChange
                    &&(!fitVideoPanes||railActivity.inactive(w.display)||oneStepSlot(w)>oneStepController.sideSlotCount())){
                w.canvasStale=true;
                if(stageRotation)w.railRotationPending=true;
                else if(workspaceMode()!=WorkspaceMode.STAGE||externalStageActive())w.railRotationPending=false;
                deferredSideCount++;
                continue;
            }
            boolean deferredFit=primaryOnly&&selectedWindows==null&&!sceneResize&&!animating&&w.bufferEdge==0
                    &&WindowCanvasPolicy.holdDeferredStageFit(workspaceMode(),externalStageActive(),
                            w.canvasStale,slots.card(w.id).apps.size());
            w.canvasStale=false;
            w.railRotationPending=false;
            ViewportPlanner.Shape previousShape=w.plannedShape;
            boolean userChoice=selectedWindows!=null&&w.explicitDensityChange;
            boolean afterPanelSwitch=w.imeResize.panelChanged()&&workspaceMode()==WorkspaceMode.STAGE
                    &&!externalStageActive()&&slots.primaryCard(w.id)&&slots.card(w.id).apps.size()==1;
            if(resizeSurface(w,liveReflow,fullscreenCanvas,alignFullscreenCanvas||detached,localDisplay)){
                w.detachedCanvas=detached?w.requestedCanvas:null;
                if(detached){
                    discardPreparedFrame(w);
                    if(w.railPreview!=null)w.clearRailFrame();
                }
                if(afterPanelSwitch){holdPrimaryAspect();stageAspectChange=true;}
                // This is the delayed half of an earlier layout change. A normal
                // selection with an unchanged canvas never enters this branch.
                if(deferredFit){stageAspectChange=true;deferredStageFit=true;}
                // A per-app orientation change can commit the new landscape buffer before
                // the stage spring catches up. Keep both directions proportional during the move.
                if(workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(w.id)
                        &&previousShape!=w.plannedShape
                        &&(previousShape==ViewportPlanner.Shape.LANDSCAPE_16_9
                            ||w.plannedShape==ViewportPlanner.Shape.LANDSCAPE_16_9)){
                    holdPrimaryAspect();
                    if(userChoice&&!externalStageActive())stageAspectChange=true;
                }
                if(w.inputResize!=null)w.inputResize.obsolete=true;
                w.cancelTouch();
                changedWindows.add(w);
            }
        }
        if(deferredSideCount>0&&!changedWindows.isEmpty()){
            android.util.Log.i("WorkbenchScene","RESIZE_DEFERRED_SIDE changed="+changedWindows.size()+" deferred="+deferredSideCount);
        }
        IWorkbenchService remote=service;
        if(remote==null||windows.isEmpty()){
            if(wholeScene)returningFromTiles=false;
            splitPreview=null;
            return;
        }
        // Card removal and rail reflow need new positions, but usually leave every app canvas
        // unchanged. Keep their live frames visible and avoid even a no-op resize request.
        List<CanvasUpdate> updates=new ArrayList<>();
        int primaryInsert=0;
        // Superseded panes must be invalidated before dispatching any siblings left
        // in the previous batch, and before changing the new buffer dimensions.
        if(!changedWindows.isEmpty())hyperResize.flush();
        for(AppWindow w:changedWindows)if(w.display>=0){
            boolean waitForStageAspect=stageAspectChange&&slots.primaryCard(w.id);
            boolean detached=w.detachedCanvas!=null&&w.detachedCanvas==w.requestedCanvas;
            CanvasUpdate update=new CanvasUpdate(w,parallelTransition,fullscreenToggle,
                    sceneResize||detached,waitForStageAspect,keepLive,changedWindows.size()>1);
            if(update.rotationWake){
                w.railPreview.beginRotation();
                w.applyRailPreviewCrop();
                w.railPreview.setPaneSize((float)w.width.value,(float)w.height.value);
            }
            if(update.legacyFullscreen)w.retainFullscreenFrame(update,false);
            else w.clearFullscreenPreview();
            if(update.veilResize){
                // Keep a visible desktop window recognizable when the taskbar or output changes its size.
                // Capture only changed panes, retaining the icon fallback on failure.
                if(previewDesktopResize&&!paused&&!stopped&&w.bufferEdge==0&&w.isShown()&&w.getAlpha()>0f&&w.canPreviewResize()){
                    SurfaceTexture source=w.activeSurface;
                    long protection=w.secureWindow.previewTicket();
                    w.clearResizeVeil(null);
                    hyperResize.capture(source,w.canvasWidth,w.canvasHeight,image->{
                        if(!ending&&!paused&&!stopped&&desktopMode()&&externalDesktop==externalStageActive()
                                &&desktop.visible(w.windowId)&&w.canPreviewResize()&&w.secureWindow.permitsPreview(protection)
                                &&w.activeSurface==source&&w.inputResize==update&&!update.obsolete
                                &&w.display==update.display&&w.canvasRevision==update.revision){
                            w.showResizePreview(update,image,false);
                        }else image.recycle();
                    });
                }else w.holdResizeVeil(update);
                // A menu action can resize the producer before the first transition frame.
                // Submit the existing icon veil before changing the buffer size.
                if((update.fromTiles||parallelMode())&&!paused&&!stopped)hyperResize.waitForPreviewFrame();
            }
            else w.clearResizeVeil(null);
            w.inputResize=update;
            WorkspaceCard card=slots.card(w.id);
            w.directRotation.begin(update.size,WindowCanvasPolicy.useDirectRotationTransition(
                    workspaceMode(),externalStageActive(),slots.primaryCard(w.id),
                    card!=null&&card.effectiveFreeform(),update.sceneResize,update.rotationWake,
                    w.canvasWidth,w.canvasHeight,update.size.width,update.size.height));
            if(separatingSplit!=null&&slots.primaryCard(w.id))updates.add(primaryInsert++,update);
            else updates.add(update);
        }
        if(wholeScene)returningFromTiles=false;
        if(updates.isEmpty()){if(!splitCommitting)splitPreview=null;return;}
        resizing=true;int generation=++canvasGeneration;
        boolean stageSplitBatch=stageSplitTransition;
        for(AppWindow w:changedWindows)if(w.ready&&!keepLive&&!fullscreenToggle){w.cover.showStatus("正在调整窗口");}
        Runnable resize=()->{
            boolean success=true;
            for(CanvasUpdate update:updates){
                if(update.obsolete)continue;
                Bundle resized;
                update.startedNanos=System.nanoTime();
                try{resized=resizeLiveCanvas(remote,update);}
                catch(Exception e){resized=Bundle.EMPTY;}
                success&=resized.getBoolean("success");
                Bundle response=resized;
                main.post(()->canvasResized(update,response,alignFullscreenCanvas));
            }
            boolean allSucceeded=success;
            main.post(()->{
                if(ending||generation!=canvasGeneration)return;resizing=false;
                if(!allSucceeded){
                    // Only the failed pane is stale. Siblings may still be waiting for
                    // the first buffer from an already successful resize.
                    if(WindowCanvasPolicy.shouldRollbackBatchOnPartialFailure(fullscreenToggle,sceneResize,
                            updates.get(0).splitExit||stageSplitBatch)){
                        logicalWidth=oldWidth;logicalHeight=oldHeight;density=oldDensity;
                        for(CanvasUpdate update:updates)if(update.window.requestedCanvas==update.size){
                            update.window.requestedCanvas=null;
                            update.window.directRotation.clear();
                        }
                        if(wholeScene)for(AppWindow w:windows)if(w.bufferEdge==0)resizeSurface(w,false,false);
                    }
                    Toast.makeText(this,fullscreenToggle?"部分应用未能调整窗口尺寸":"应用方向调整失败。若画面异常，请重新进入工作台",Toast.LENGTH_LONG).show();
                }

                for(AppWindow w:windows)w.showFrame();
                if(openCanvasDragging())applyOpenCanvasFrame();
                else arrange((liveReflow||animate)&&(!fullscreenToggle||!paused&&!stopped));
                saveState();focusCurrent();finishSplitPreview();scheduleLoads();syncRailActivity();
            });
        };
        if(spatialMode()&&!sceneResize&&selectedWindows!=null&&!paused&&!stopped&&!externalStageActive())
            for(CanvasUpdate update:updates)previewWindowRotation(update,true);
        boolean canvasResize=openCanvasMode();
        // An external mode or quality transition may briefly project the old image into a
        // corner of the new buffer. Reuse the bounded, off-thread preview for visible panes.
        boolean externalResize=externalStageActive()&&(sceneResize||fullscreenToggle&&!nonStageTiled
                ||sceneChanged&&workspaceMode()==WorkspaceMode.STAGE);
        // Ordinary local displays can briefly project letterboxed buffers while the
        // app changes aspect. Keep the last proportional frame until the new one is ready.
        boolean ribbonToggle=fullscreenToggle&&hyperMode()&&!externalStageActive();
        boolean stageToggle=stageAspectChange&&!externalStageActive()
                ||fullscreenToggle&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive();
        boolean stageSplitResize=stageSplitTransition&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive();
        if((stageToggle||stageSplitResize||ribbonToggle||externalResize||!fullscreenToggle&&(hyperMode()||canvasResize))&&!paused&&!stopped){
            for(CanvasUpdate update:updates){
                AppWindow w=update.window;
                // Present the texture or veil over the old mirror before resizing it.
                if((canvasResize||update.stageSplit||update.veilResize)&&(ribbonRebalancing||w.mirror!=null&&w.mirror.isEngaged()))
                    hyperResize.waitForPreviewFrame();
                if(!update.awaitFrame||w.bufferEdge!=0||update.legacyFullscreen)continue;
                if(update.stageSplit&&w.railPreview!=null&&w.region==null
                        &&w.secureWindow.kind()==SecureWindowPolicy.KIND_NONE){
                    w.railPreview.beginStageSplitResize(update.size,update.bottomAligned);
                    if(w.railPreview.hasCanvasPreview()){
                        w.railPreview.setBackgroundColor(Color.TRANSPARENT);
                        w.applyRailPreviewCrop();
                        w.railPreview.setPaneSize((float)w.width.value,(float)w.height.value);
                    }
                    hyperResize.waitForPreviewFrame();
                    continue;
                }
                if(canvasResize&&w.railPreview!=null&&w.region==null&&!w.cropApplied
                        &&w.secureWindow.kind()==SecureWindowPolicy.KIND_NONE){
                    w.railPreview.beginOpenCanvasResize(update.size);
                    w.railPreview.setPaneSize((float)w.width.value,(float)w.height.value);
                    hyperResize.waitForPreviewFrame();
                }
                if(ribbonToggle&&!isFlatNonOverlappingWindow(w))continue;
                if((stageToggle||stageSplitResize)&&!slots.primaryCard(w.id))continue;
                if(!w.canPreviewResize(update.stageSplit)||(externalResize||stageToggle||ribbonToggle||update.stageSplit)&&(!w.isShown()||w.getAlpha()<=0f
                        ||desktopMode()&&!desktop.visible(w.windowId)))continue;
                if(stageToggle&&!update.stageSplit){
                    StageLayout.Bounds pane=new StageLayout.Bounds(
                            (float)w.x.value,(float)w.y.value,(float)(w.x.value+w.width.value),(float)(w.y.value+w.height.value));
                    // The fullscreen pane has already filled the scene during the
                    // swap. Fitting it back to the rail aspect here exposes wallpaper.
                    update.stageFrame=deferredStageFit&&fullscreenCanvas?pane
                            :layout().transitionFrame(pane,w.canvasWidth,w.canvasHeight);
                    if(update.stageFrame==null)continue;
                }
                SurfaceTexture source=w.activeSurface;
                long protection=w.secureWindow.previewTicket();
                hyperResize.capture(source,w.canvasWidth,w.canvasHeight,image->{
                    boolean sameMode=ribbonToggle?hyperMode()&&!externalStageActive()&&isFlatNonOverlappingWindow(w)
                            :update.stageSplit?workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive()
                            :stageToggle?(workspaceMode()==WorkspaceMode.STAGE||workspaceMode()==WorkspaceMode.ONE_STEP)&&!externalStageActive()
                            :externalResize?externalStageActive():canvasResize?openCanvasMode():hyperMode();
                    if(!ending&&!update.obsolete&&sameMode
                            &&w.canPreviewResize(update.stageSplit)&&w.activeSurface==source&&w.secureWindow.permitsPreview(protection)
                            &&w.display==update.display&&w.inputResize==update&&w.canvasRevision==update.revision){
                        w.showResizePreview(update,image,true);
                    }else image.recycle();
                });
            }
        }
        hyperResize.submit(scene,()->{
            // Even changing the default buffer can expose a letterboxed frame. Keep
            // capture on the old surface size until its preview has been submitted.
            for(CanvasUpdate update:updates){
                AppWindow w=update.window;
                if(update.stageFrame!=null&&w.fullscreenPreviewUpdate!=update)update.stageFrame=null;
                if(previewDesktopResize&&update.veilResize&&!update.obsolete&&w.inputResize==update
                        &&w.fullscreenPreviewUpdate!=update&&w.resizeVeilUpdate!=update)w.holdResizeVeil(update);
                if(!update.obsolete&&w.inputResize==update&&update.prepareOutput&&w.activeSurface!=null)
                    w.activeSurface.setDefaultBufferSize(update.size.width,update.size.height);
                update.framesAtDispatch=w.frames;
            }
            worker.execute(resize);
        },()->{
            // The batch never reached the service. Keep the last real canvas, unblock
            // input and let resume or the next mode compute its own target.
            resizing=false;
            layoutDirty=true;
            for(CanvasUpdate update:updates){
                AppWindow w=update.window;
                if(w.removed||w.inputResize!=update)continue;
                w.inputResize=null;
                if(w.requestedCanvas==update.size){
                    w.requestedCanvas=null;
                    w.directRotation.clear();
                }
                if(w.railPreview!=null){w.railPreview.endOpenCanvasResize();w.applyRailPreviewCrop();}
                if(w.fullscreenPreviewUpdate==update)w.clearFullscreenPreview();
                if(w.resizeVeilUpdate==update)w.clearResizeVeil(update);
                if(w.activeSurface!=null&&w.bufferEdge==0)w.sizeRenderTarget();
            }
        });
    }
