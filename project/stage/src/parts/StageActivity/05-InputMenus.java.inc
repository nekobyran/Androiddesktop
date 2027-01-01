    private AppWindow primary(){for(AppWindow w:windows)if(w.id==slots.primary())return w;return null;}
    private AppWindow inputTarget(){
        if(oneStepVideo.focused()){
            AppWindow video=byId(oneStepVideo.window());
            if(video!=null&&video.ready&&!video.removed&&!video.closing&&!railNeedsResume(video))return video;
        }
        AppWindow current=primary();
        if(desktopMode()){
            DesktopSession.Window front=desktop.front();
            AppWindow focus=front==null?null:byWindowId(front.id);
            return focus!=null&&focus.ready&&!focus.closing&&focus.display>0&&!railNeedsResume(focus)?focus:null;
        }
        if(spatialMode()){
            if(spatial.preview()||board.navigating())return null;
            AppWindow focus=byWindowId(spatial.focusedId());
            return focus!=null&&focus.ready&&!focus.closing&&focus.display>0&&spatial.isVisible(focus.windowId)
                    &&!railNeedsResume(focus)?focus:null;
        }
        if(hyperMode()){
            AppWindow focused=byWindowId(hyperSession.focusedWindowId());
            if(hyperInputReady(focused))return focused;
            if(hyperInputReady(current))return current;
            for(AppWindow w:windows)if(hyperInputReady(w))return w;
            return null;
        }
        if(openCanvasMode()){
            AppWindow member=openCanvasFocusedMember();
            return openCanvasInputReady(member)?member:null;
        }
        if(!parallelMode())return current;
        if(parallelFocus!=null&&parallelTile(parallelFocus)>=0)return parallelInputReady(parallelFocus)?parallelFocus:null;
        if(parallelInputReady(current))return current;
        for(AppWindow w:windows)if(parallelInputReady(w))return w;
        return null;
    }
    private boolean hyperInputReady(AppWindow w){
        return w!=null&&!w.removed&&!w.closing&&w.ready&&w.display>0&&isHyperWindowOnScreen(w.windowId)&&!railNeedsResume(w);
    }
    private boolean parallelInputReady(AppWindow w){
        return w!=null&&!w.removed&&!w.closing&&w.ready&&w.display>0&&parallelTile(w)>=0&&!railNeedsResume(w);
    }
    private boolean openCanvasInputReady(AppWindow w){
        return w!=null&&!w.removed&&!w.closing&&w.ready&&w.display>0&&openCanvasSlot(w)>=0&&!railNeedsResume(w);
    }
    private void focusInputTarget(){
        if(externalPresenter!=null&&externalPresenter.reconnecting())return;
        syncPlayerBrightness();
        if(desktopMode()&&desktopController.preservePanelFocus())return;
        // Surface reattachment may request focus before the IME layer has received it.
        if(imeLayer!=null&&imeLayer.rebinding())return;
        AppWindow w=inputTarget();
        try{
            if(w!=null&&w.ready&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)&&service!=null){
                service.focusLiveWindow(w.display,session);
                if(hasWindowFocus())focusGate.requestFromHost(w.display,SystemClock.uptimeMillis());
                else focusGate.recordFocusRequested(w.display);
                if(pendingNotification!=null)resolveFocusedNotification(w);
            }else if(service!=null){
                service.focusLiveWindow(0,session);
                focusGate.recordFocusRequested(0);
            }else focusGate.invalidate();
        }catch(Exception e){focusGate.invalidate();notice("输入连接中断");}
    }
    private void focusPicker(){focusGate.recordFocusRequested(0);try{if(service!=null)service.focusLiveWindow(0,session);}catch(Exception ignored){}}
    private void sendBack(){
        cancelTapRecovery();
        // A restored editor may think the automatically shown phone IME is already hidden.
        if(externalStageActive()&&WindowCompat.isImeVisible(localRoot.getRootWindowInsets(),localRoot)
                &&rebindLiveIme(imeRouteGeneration))return;
        sendBack(inputTarget());
    }
    private void sendBack(AppWindow w){
        if(w==null||w.removed||w.closing||!w.ready||stageSurfaceBlocksInput(w)||railNeedsResume(w)||service==null)return;w.cancelTouch();
        activityProbe.markActive(SystemClock.uptimeMillis());
        if(BuildConfig.DEBUG)getSharedPreferences("workspace",MODE_PRIVATE).edit().putInt("back_requests",++backRequests).putInt("back_display",w.display).apply();
        IWorkbenchService remote=service;int display=w.display;
        worker.execute(()->{try{Bundle result=remote.backLiveWindow(display,session);main.post(()->{if(!ending){focusCurrent();scheduleImeProbe(w,160);if(result.getBoolean(LiveInputCompatibility.SECURE_INPUT_BLOCKED))showSecureInputGuide();else if(!result.getBoolean("success"))Toast.makeText(this,"返回未完成，请重试",Toast.LENGTH_SHORT).show();}});}
            catch(Exception error){main.post(()->{if(!ending)notice("返回连接中断");});}});
    }
    private WorkspaceOptions.DockDisplayMode dockDisplayMode(){
        return draft==null?WorkspaceOptions.DockDisplayMode.ALWAYS:draft.snapshot().options.dockDisplayMode();
    }
    private boolean persistentDockActive(){
        return presentation.persistentDockActive(dockDisplayMode());
    }
    private boolean floatingDockActive(){
        return presentation.usesUnifiedDock()&&!persistentDockActive()&&presentation.floatingControlsVisible();
    }
    private boolean isDockVisibleNow(){
        return persistentDockActive()||floatingDockActive();
    }
    private int persistentDockInsetPx(){
        if(!persistentDockActive()||!floatingControlsMode())return 0;
        return dp(StageLayout.DOCK_INSET_DP)+lastDockSafeBottom;
    }
    private int hyperViewportHeight(){
        return Math.max(1,(scene!=null?scene.getHeight():0)-persistentDockInsetPx());
    }
    private boolean linksCapsuleToFloatingDock(){
        return StageChromePolicy.linksCapsuleToFloatingDock(
                workspaceMode(),globalControl(),floatingHubConfig,dockDisplayMode(),persistentDockActive());
    }
    private void syncPersistentDockInsets(){
        int inset=persistentDockInsetPx();
        if(ribbon!=null)ribbon.setBottomInset(inset);
        if(canvasController!=null)canvasController.setBottomInset(inset);
        if(inset!=appliedFloatingDockInset){
            appliedFloatingDockInset=inset;
            if(floatingControlsMode()&&!desktopMode())layoutDirty=true;
        }
    }
    private boolean currentDockVisible(){
        if(persistentDockActive())return true;
        return presentation.floatingControlsVisible();
    }
    private void toggleDockVisible(){
        if(ending||draft==null||!presentation.usesUnifiedDock())return;
        if(persistentDockActive()){
            updateOptions(draft.snapshot().options.dockDisplayMode(WorkspaceOptions.DockDisplayMode.FOLLOW_CAPSULE));
        }else{
            setFloatingControlsVisible(!presentation.floatingControlsVisible());
        }
        syncSideSecondaryAction();
    }
    private void toggleRailActivity(){
        if(!PlatformCapabilities.isRailActivityEditable(parallelMode(),Build.VERSION.SDK_INT))return;
        railActivityFailed=false;
        railActivity.setKeepActive(!railActivity.keepActive());
        saveMenuPreferences();
        if(railActivity.keepActive())enqueueDeferredWindows();
        applyFrame();
        syncRailActivity();
        syncSideSecondaryAction();
        syncHubActionStates();
    }
    private void toggleParallelMenusPinned(boolean pinned){
        if(ending||!parallelMode()||pinned==presentation.parallelMenusPinned())return;
        presentation.setParallelMenusPinned(pinned);
        saveMenuPreferences();
        if(!presentation.parallelControlsVisible())updateParallelDropHighlight(lastFrameNanos==0?parallelLayout(true):null);
    }
    private void applyMenuSlots(MenuSlots updated){
        if(ending||updated==null||updated.equals(menuSlots))return;
        boolean nowSideVisible=StageMenuCustomization.isSideSecondaryVisible(updated.phoneSideAction,Build.VERSION.SDK_INT);
        boolean visibilityChanged=nowSideVisible!=sideSecondaryActionVisible;
        menuSlots=updated;
        sideSecondaryActionVisible=nowSideVisible;
        saveMenuPreferences();
        syncSideSecondaryAction();
        if(visibilityChanged){
            geometry=null;normalCanvasGeometry=null;fullscreenCanvasGeometry=null;enlargedCanvasGeometry=null;enlargedFullscreenCanvasGeometry=null;
            updateStageControls();
            if(scene!=null&&scene.getWidth()>0&&scene.getHeight()>0)arrange(false);
        }
    }
    private boolean sideSecondaryShown(){
        return false;
    }
    private void syncSideSecondaryAction(){
    }
    private void openOnPhysicalDisplay(AppWindow w){
        if(ending||physicalHandoffPending||w==null||w.removed||w.closing)return;
        if(service==null){notice("工作台服务未连接");return;}
        if(w.display<=0||!w.ready||stageSurfaceBlocksInput(w)){notice("当前窗口尚未就绪，请稍候重试");return;}
        physicalHandoffPending=true;
        w.cancelTouch();
        w.pendingPhysicalReturn=false;
        if(w.postReclaimPending){w.finishReclaimFrame(false);w.syncTextureOpacity();}
        submitPhysicalHandoff(w);
    }
    private void submitPhysicalHandoff(AppWindow w){
        w.secureWindow.onHandoffTriggered();
        secureWindowBanner.hide();
        keyboard.release(service,session);
        focusGate.invalidate();
        activityProbe.markActive(SystemClock.uptimeMillis());
        IWorkbenchService remote=service;int display=w.display;int generation=stageSurfaceGeneration;
        worker.execute(()->{
            Bundle result;
            try{result=remote.openLiveWindowOnPhysicalDisplay(display,session);}
            catch(Exception|LinkageError error){
                android.util.Log.w("WorkbenchScene","Open on physical display failed display="+display,error);
                result=null;
            }
            Bundle reply=result;
            main.post(()->{
                physicalHandoffPending=false;
                if(ending||service!=remote){w.pendingPhysicalReturn=false;return;}
                boolean success=reply!=null&&reply.getBoolean("success");
                boolean movedToMain=reply!=null&&reply.getBoolean("movedToMain");
                StageReclaimPolicy.PhysicalHandoffAction action=StageReclaimPolicy.afterPhysicalHandoff(
                        success,movedToMain,generation==stageSurfaceGeneration,stageSurfacesParked,
                        hasWindowFocus(),ending,stopped,paused,service!=null,stageReclaimRunning);
                if(!success){
                    if(!movedToMain)w.pendingPhysicalReturn=false;
                    String detail=reply==null?null:reply.getString("detail");
                    notice(detail!=null&&!detail.isEmpty()?detail:"暂时无法在原屏幕打开，请重试");
                }
                if(success&&movedToMain&&!w.removed&&!w.closing){
                    w.pendingPhysicalReturn=true;
                }
                if(action==StageReclaimPolicy.PhysicalHandoffAction.RECONCILE_NOW){
                    reconcileStageTasks(0);
                }else if(action==StageReclaimPolicy.PhysicalHandoffAction.MARK_PENDING){
                    stageReclaimPending=true;
                    syncAllTextureOpacity();
                }else if(!success&&!movedToMain&&!stopped&&!paused){
                    focusCurrent();
                }
            });
        });
    }
    private void settlePhysicalReturn(AppWindow w){
        if(w==null||!w.pendingPhysicalReturn)return;
        w.pendingPhysicalReturn=false;
        if(ending||paused||stopped||switchingDefinition||animating||liveReflow||resizing
                ||floatingControlsMode()||w.removed||w.closing||w.touching||w.activityPaused
                ||!w.ready||w.frames<=0||w.requestedCanvas!=null||w.inputResize!=null||w.cropApplied
                ||!android.animation.ValueAnimator.areAnimatorsEnabled())return;
        WorkspaceCard card=slots==null?null:slots.card(w.id);
        if(card==null||card.apps.size()!=1||!slots.primaryCard(w.id))return;
        double targetX=w.x.target,targetY=w.y.target,targetW=w.width.target,targetH=w.height.target;
        if(targetW<=0||targetH<=0)return;
        double startW=targetW*1.022,startH=targetH*1.022;
        double startX=targetX-(startW-targetW)*0.5;
        double startY=targetY-(startH-targetH)*0.5;
        w.x.snap(startX);w.y.snap(startY);w.width.snap(startW);w.height.snap(startH);
        w.x.target(targetX);w.y.target(targetY);w.width.target(targetW);w.height.target(targetH);
        applyFrame();
        startAnimation();
    }
    private boolean inputGuideShown,inputStatusRunning,inputStatusVerified;
    // Only a successful status reply without the capability identifies a legacy helper.
    private Boolean liveSurfaceRefresh;
    private boolean refreshProbeRunning;
    private void checkInputStatus(){
        IWorkbenchService remote=service;
        if(remote==null||ending||inputGuideShown||inputStatusRunning||inputStatusVerified)return;
        inputStatusRunning=true;
        try{worker.execute(()->{
            try{
                Bundle status=remote.liveInputStatus(session);
                main.post(()->{
                    inputStatusRunning=false;
                    if(ending||service==null||service.asBinder()!=remote.asBinder())return;
                    if(status!=null)liveSurfaceRefresh=status.getBoolean(WorkbenchService.LIVE_SURFACE_REFRESH);
                    if(status!=null)externalPresenter.setServiceCanvasEdge(status.getInt(CanvasSize.SERVICE_MAX_EDGE));
                    if(status!=null&&status.getBoolean(LiveInputCompatibility.SECURE_INPUT_NOT_NEEDED))inputStatusVerified=true;
                    if(status!=null&&status.getBoolean(LiveInputCompatibility.SECURE_INPUT_BLOCKED))showSecureInputGuide();
                });
            }catch(Exception error){android.util.Log.w("WorkbenchScene","Input status check failed",error);main.post(()->inputStatusRunning=false);}
        });}catch(RuntimeException error){inputStatusRunning=false;android.util.Log.w("WorkbenchScene","Input status scheduling failed",error);}
    }
    private void showSecureInputGuide(){
        if(ending||inputGuideShown)return;
        inputGuideShown=true;
        WorkbenchDialog dialog=new WorkbenchDialog(this,"系统阻止了应用输入","小米需要允许调试安全设置",420);
        TextView detail=WorkbenchUi.text(dialog.getContext(),"应用画面可以正常显示，但系统会拦截点按、滑动和返回。请在开发者选项中开启“USB 调试（安全设置）”（允许通过 USB 调试修改权限或模拟点击），再返回工作台重试。\n\n无线调试、USB 调试和非 Root 的 Shizuku 都需要此开关。这是小米的系统安全要求，应用无法代为开启。",14,WorkbenchUi.INK);
        detail.setPadding(dp(12),0,dp(12),dp(4));dialog.body.addView(detail);
        dialog.action("打开开发者选项",true,()->dialog.runAfterDismiss(this::openDeveloperSettings));
        dialog.action("知道了",false,dialog::dismiss);
        showWorkbenchDialog(dialog);
    }
    private void openDeveloperSettings(){
        externalPicker=true;
        try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));}
        catch(Exception error){externalPicker=false;notice("无法打开开发者选项，请在系统设置中手动进入");}
    }
    private void backFromGesture(){
        if(externalPresenter!=null&&externalPresenter.handleBack())return;
        if(externalAppPicker()!=null){appPanel.onBackPressed();return;}
        if(transferController!=null&&transferController.handleBack())return;
        if(parallelWindowControls!=null&&parallelWindowControls.cancelSlotPick(true))return;
        if(openCanvasOverlay!=null&&openCanvasOverlay.cancelSlotPick(true))return;
        if(hyperQuickNav!=null&&hyperQuickNav.isScrubbing()){endHyperScrub(false);return;}
        if(hyperQuickNav!=null&&hyperQuickNav.hide())return;
        if(openCanvasMode()&&openCanvas.isOverview()){setOpenCanvasOverview(false);return;}
        if(railRadialMenu!=null&&railRadialMenu.dismiss())return;
        if(dockPopover!=null&&dockPopover.dismiss())return;
        if(activeDialog!=null&&activeDialog.isShowing()){
            if(BuildConfig.DEBUG)getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("last_back_event","DIALOG_BACK").apply();
            activeDialog.onBackPressed();
        }else{setFloatingControlsVisible(false);sendBack();}
    }
    @Override public void onBackPressed(){
        if(reconnectingStage){reconnectingStage=false;finish();return;}
        if(ending||switchingDefinition)return;
        if(backGesture!=null)backGesture.systemBack();else sendBack();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        focusGate.hostFocusChanged(hasFocus,SystemClock.uptimeMillis());
        if(desktopController!=null)desktopController.onHostFocusChanged(hasFocus);
        if(!hasFocus){cancelCornerDrag();keyboard.discardPending();}
        if(switchingDefinition)return;
        if(StageReclaimPolicy.shouldResumeOnWindowFocus(
                hasFocus,ending,stopped,paused,service!=null,stageSurfacesParked,stageSurfaceResumePending)){
            restoreStageSurfaces(0);
        }else if(StageReclaimPolicy.shouldResumeOnWindowFocus(
                hasFocus,ending,stopped,paused,service!=null,stageReclaimPending,stageReclaimRunning)){
            reconcileStageTasks(0);
        }
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event){
        noteRefreshInput(false);
        if(externalStageActive())return externalPresenter.forwardPhoneMouse(event,true)
                ||super.dispatchGenericMotionEvent(event);
        return dispatchStageGenericMotion(event,false);
    }
    private boolean dispatchStageGenericMotion(MotionEvent event,boolean external){
        if(external)noteRefreshInput(false);
        if(desktopMode()&&ExternalPointerTarget.isMouse(event)){
            int action=event.getActionMasked();
            if(DesktopMouse.buttonAction(action)&&desktopMouse.button(
                    external?backdropHost:getWindow().getDecorView(),event))return true;
            if(DesktopMouse.hoverAction(action)){
                desktopMouse.beginHover();
                try{return dispatchToStageViews(event,external);}
                finally{desktopMouse.finishHover(event);}
            }
        }
        return dispatchToStageViews(event,external);
    }
    private boolean dispatchToStageViews(MotionEvent event,boolean external){
        float checkX=external?event.getX():event.getRawX();
        float checkY=external?event.getY():event.getRawY();
        if(!desktopMode()&&!ending&&!switchingDefinition&&!paused&&!externalPicker
                &&activeDialog==null&&(dockPopover==null||!dockPopover.isShowing())
                &&!dockDragging&&(transferController==null||!transferController.isArmedOrActive())
                &&!hitsControl(dock,checkX,checkY)){
            if(spatialMode()&&board!=null&&board.scroll(event,external))return true;
            if(hyperMode()&&ribbon!=null&&ribbon.scrollWheel(event))return true;
            if(openCanvasMode()&&canvasController!=null&&canvasController.scrollWheel(event))return true;
        }
        if(external)return backdropHost!=null&&backdropHost.dispatchGenericMotionEvent(event);
        return super.dispatchGenericMotionEvent(event);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(externalStageActive()){
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN)cancelTapRecovery();
            // The phone touchpad drives the monitor. Pace its apps like a local touch.
            int action=event.getActionMasked();
            noteRefreshInput(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL);
            return externalPresenter.forwardPhoneMouse(event,false)||super.dispatchTouchEvent(event);
        }
        return dispatchStageTouchPipeline(event);
    }
    private boolean dispatchStageTouchPipeline(MotionEvent event){
        if(ending||switchingDefinition)return true;
        if(board!=null&&board.tiltEnabled())board.observeTouch(event.getActionMasked());
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN){
            cancelTapRecovery();
            // Presentation can take window focus even when only the title bar
            // or desktop was hit and the phone never got a focus callback.
            if(externalStageActive()&&(touchLayer==null||!touchLayer.isDispatching()))focusGate.invalidate();
            desktopMouse.exit();
        }
        if(transferController!=null&&deepPressDragConfig.twoFingerDrag&&!externalStageActive()
                &&transferController.dispatchFingers(event,dispatchAfterTransferFingersRef))return true;
        return dispatchAfterTransferFingers(event);
    }
    private boolean dispatchAfterTransferFingers(MotionEvent event){
        boolean stageLocal=externalStageActive();
        if(transferController!=null&&transferController.isArmedOrActive()){
            float tx,ty;
            if(stageLocal){
                tx=event.getX()-scene.getLeft();
                ty=event.getY()-scene.getTop();
            }else{
                scene.getLocationOnScreen(transferSceneLoc);
                tx=event.getRawX()-transferSceneLoc[0];
                ty=event.getRawY()-transferSceneLoc[1];
            }
            if(transferController.onDispatchTouchEvent(event,tx,ty)){
                return true;
            }
            if(transferController.showsMenu())return dispatchBackTouch(event);
        }
        int action=event.getActionMasked();
        // Never send a competing palm DOWN (or its CANCEL) into the View hierarchy.
        if(stylusGuard.filtering()&&stylusGuard.consume(action,event.getDeviceId(),event.getDownTime(),
                event.getEventTime(),action==MotionEvent.ACTION_DOWN&&hasRemainingStylusPointer(event,action))){
            return true;
        }
        // A second pointer can target another view and bypass the divider's own event stream.
        if(action==MotionEvent.ACTION_POINTER_DOWN){
            if(transferController!=null)transferController.onWindowTouchEnd();
            if(splitDivider!=null&&splitDivider.dragging())splitDivider.cancel();
            if(hyperDividers!=null)hyperDividers.cancel();
            if(floatingHub!=null){floatingHub.collapse();floatingHub.cancelDrag();}
            if(toolbar!=null)toolbar.cancelActiveTouch();
            if(hyperMode()&&dockDragging&&dock!=null)dock.cancelPress();
            if(hyperMode()&&cancelHyperHandles())return true;
        }
        if(action==MotionEvent.ACTION_DOWN){
            if(desktopController!=null)desktopController.releasePanelFocus();
            touchForwardedDown=false;suppressUserLeaveUntilUptimeMs=0L;
        }
        boolean shouldSyncRefreshRate=false;
        if(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            long now=SystemClock.uptimeMillis();
            if(action==MotionEvent.ACTION_DOWN)activityProbe.markActive(now);
            shouldSyncRefreshRate=refreshRatePolicy.onInput(now,action==MotionEvent.ACTION_MOVE);
            if(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_MOVE){
                loads.interaction(now);
            }
        }
        if(action==MotionEvent.ACTION_DOWN){
            // Native monitor presses are already inverse-mapped. Companion presses start in
            // the same stage space, but their raw coordinates do not share a screen origin.
            float x=stageLocal?event.getX():event.getRawX();
            float y=stageLocal?event.getY():event.getRawY();
            hubTouchSequence=hitsControl(floatingHub,x,y);
            dockTouchSequence=false;
            if(activeDialog==null&&(dockPopover==null||!dockPopover.isShowing())){
                boolean hitDock=isDockVisibleNow()&&hitsControl(dock,x,y);
                dockTouchSequence=hitDock;
                if(floatingHub!=null&&floatingHub.isExpanded()&&!hubTouchSequence&&!hitDock){
                    floatingHub.collapse();
                }
                if(presentation.floatingControlsVisible()
                        &&!hitDock&&!hubTouchSequence&&!hitsControl(powerOverlay,x,y)
                        &&!parallelWindowControls.hitsAction(controlHit,x,y)
                        &&(openCanvasOverlay==null||!openCanvasOverlay.hitsAction(controlHit,x,y)))setFloatingControlsVisible(false);
            }
        }
        if(spatialMode()&&board!=null&&board.handlePinch(event,dispatchStageTouchRef,
                !hubTouchSequence&&!stylusGuard.active(event.getEventTime())&&activeDialog==null&&!dockDragging
                &&(dockPopover==null||!dockPopover.isShowing()))){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)hubTouchSequence=false;
            // A stationary first finger can outlast the boost. Restore it after dispatch.
            // When already boosted the pending relax callback reads the updated interaction time.
            if(shouldSyncRefreshRate&&appliedRefreshRate<=0f&&refreshRatePolicy.maxRefreshRate()>0f)
                syncHostRefreshRate(false);
            return true;
        }
        if(openCanvasMode()&&canvasController!=null&&canvasController.handlePinch(event,
                !hubTouchSequence&&!stylusGuard.active(event.getEventTime())&&activeDialog==null
                &&(dockPopover==null||!dockPopover.isShowing())
                &&(openCanvasOverlay==null||!openCanvasOverlay.isPickingSlot()))){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)hubTouchSequence=false;
            if(shouldSyncRefreshRate)syncHostRefreshRate(false);
            return true;
        }
        boolean handled=oneStepMode()&&oneStepController!=null
                ?oneStepController.dispatchTouchEvent(event,dispatchStageTouchRef,externalStageActive()?null:backGesture)
                :parallelEdgeGesture.dispatch(event,parallelEdgeAvailable()&&!stylusGuard.active(event.getEventTime()),dispatchStageTouchRef);
        if(action==MotionEvent.ACTION_DOWN&&splitDivider!=null)splitDivider.cancelPendingTap();
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            hubTouchSequence=false;
        }
        // Boost host refresh rate after forwarding ACTION_DOWN so synchronous window.setAttributes
        // relayout IPC never sits ahead of the first touch event into the virtual display.
        if(shouldSyncRefreshRate)syncHostRefreshRate(false);
        boolean proxied=touchLayer!=null&&touchLayer.isDispatching();
        if(action==MotionEvent.ACTION_DOWN&&!touchForwardedDown){
            if(!proxied)focusGate.invalidate();
            dismissExternalPhoneIme();
        }
        return handled;
    }
    private boolean dispatchStageTouch(MotionEvent event){
        return touchGestures==null?dispatchBackTouch(event):touchGestures.dispatch(event,dispatchBackTouchRef);
    }
    private boolean hitsControl(View control,float x,float y){
        if(control==null||!control.isShown())return false;
        if(externalStageActive()&&backdropHost!=null){
            float left=0f,top=0f;
            View current=control;
            while(current!=null&&current!=backdropHost){
                left+=current.getLeft()+current.getTranslationX();
                top+=current.getTop()+current.getTranslationY();
                android.view.ViewParent parent=current.getParent();
                current=parent instanceof View?(View)parent:null;
            }
            if(current==backdropHost){
                return x>=left&&x<left+control.getWidth()&&y>=top&&y<top+control.getHeight();
            }
        }
        control.getLocationOnScreen(controlLocation);
        return x>=controlLocation[0]&&x<controlLocation[0]+control.getWidth()
                &&y>=controlLocation[1]&&y<controlLocation[1]+control.getHeight();
    }
    private boolean dispatchBackTouch(MotionEvent event){
        if(externalStageActive())return backdropHost!=null&&backdropHost.dispatchTouchEvent(event);
        if(cornerGrips!=null&&cornerGrips.intercept(event,superDispatchTouchRef))return true;
        boolean handled=backGesture==null?super.dispatchTouchEvent(event):backGesture.dispatch(event,superDispatchTouchRef);
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN&&cornerGrips!=null&&cornerGrips.tracking()){
            if(backGesture!=null)backGesture.cancel();
            return true;
        }
        return handled;
    }
    private boolean isPhonePortraitNow(){
        int sceneW=scene!=null&&scene.getWidth()>0?scene.getWidth():logicalWidth;
        int sceneH=scene!=null&&scene.getHeight()>0?scene.getHeight():logicalHeight;
        return StageLayout.isPhonePortrait(sceneW,sceneH,stageDensity());
    }
    private void handleFloatingHubAction(FloatingHubConfig.Action action,View anchor){
        if(ending||action==null)return;
        switch(action){
            case DOCK:
                if(!presentation.usesUnifiedDock()||draft==null)break;
                if(persistentDockActive()){
                    if(floatingHub!=null&&floatingHub.isExpanded())floatingHub.collapse();
                    notice("Dock 当前为常驻显示");
                }else{
                    boolean nextVisible=!presentation.floatingControlsVisible();
                    setFloatingControlsVisible(nextVisible);
                    if(nextVisible&&!linksCapsuleToFloatingDock()&&floatingHub!=null&&floatingHub.isExpanded()){
                        floatingHub.collapse();
                    }
                }
                break;
            case SWITCH_MODE:
                if(floatingHubConfig!=null
                        &&floatingHubConfig.switchModeBehavior==FloatingHubConfig.SwitchModeBehavior.PICKER_MENU){
                    showModePicker(anchor);
                }else{
                    quickSwitchWorkspaceMode();
                }
                break;
            case OPEN_ON_PHYSICAL: {
                AppWindow target=inputTarget();
                if(!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)){
                    notice("当前系统版本不支持回到物理屏");
                }else if(target!=null){
                    openOnPhysicalDisplay(target);
                }else{
                    notice("打开应用后可回到物理屏");
                }
                break;
            }
            case ENLARGE:
                handleQuickEnlarge();
                break;
            case MENU:
                windowMenu(anchor);
                break;
            case ADD_APP:
                pickApp();
                break;
            case FULLSCREEN:
                setFullscreen(!presentation.workspaceFullscreen());
                break;
            case RAIL_ACTIVE: {
                WorkspaceMode mode=workspaceMode();
                if(!StageChromePolicy.isRailActiveActionEditable(mode,Build.VERSION.SDK_INT)){
                    notice(StageChromePolicy.railActiveUnavailableNotice(mode,Build.VERSION.SDK_INT));
                }else{
                    toggleRailActivity();
                    notice(railActivity.keepActive()?"已开启侧栏活跃":"已关闭侧栏活跃");
                }
                break;
            }
            case BACK_APP: {
                AppWindow target=inputTarget();
                if(target!=null)sendBack(target);
                break;
            }
            case TRANSFER_SHELF:
                if(transferController!=null)transferController.showShelf();
                break;
            case HOME:
                returnHome();
                break;
        }
    }
    private void showFloatingHubEditor(View anchor){
        showFloatingHubEditor(anchor,null);
    }
    private void showFloatingHubEditor(View anchor,Runnable onBack){
        if(ending)return;
        showWorkbenchDialog(FloatingHubEditor.create(this,anchor,()->floatingHubConfig,
                this::liveCapsuleLocationLabel,
                next->applyFloatingHubConfig(next,false),onBack,
                ()->windowPreferences.enabled(Option.HORIZONTAL_HUB),horizontal->{
                    if(ending)return;
                    updateWindowPreferences(windowPreferences.with(Option.HORIZONTAL_HUB,horizontal));
                    floatingHub.setHorizontal(horizontal);
                    updateStageControls();
                    syncSystemGestureExclusion();
                    positionPowerOverlay();
                }));
    }
    private String liveCapsuleLocationLabel(){
        return StageChromePolicy.livePlacementSummary(workspaceMode(),isHorizontalRailFast(),railHidden(),
                style.railRight,floatingHub!=null?floatingHub.config():floatingHubConfig);
    }
    private void applyFloatingHubConfig(FloatingHubConfig next,boolean animateHubSnap){
        if(ending||next==null||next.equals(floatingHubConfig))return;
        StageChromePolicy.GlobalControl prevCtrl=globalControl();
        boolean prevBottom=isStageBarBottom();
        boolean countChanged=next.actions.size()!=floatingHubConfig.actions.size();
        boolean placementChanged=next.placement!=floatingHubConfig.placement;
        floatingHubConfig=next;
        StageChromePolicy.GlobalControl nextCtrl=globalControl();
        boolean nextBottom=isStageBarBottom();
        boolean deferHubSnap=animateHubSnap&&floatingHub!=null&&nextCtrl.hasFloatingHub();
        if(floatingHub!=null){
            if(deferHubSnap)floatingHub.applyConfigDeferred(next);
            else if(!placementChanged&&next.placement==FloatingHubConfig.Placement.AUTO){
                FloatingHubConfig visible=floatingHub.config();
                floatingHub.applyConfig(next.withPosition(visible.dockedRight,visible.verticalFraction));
            }else floatingHub.applyConfig(next);
        }
        if(toolbar!=null)toolbar.applyConfig(next);
        updateStageControls();
        syncHubActionStates();
        if(scene!=null&&scene.getWidth()>0&&(prevCtrl!=nextCtrl||prevBottom!=nextBottom
                ||placementChanged||(countChanged&&nextCtrl==StageChromePolicy.GlobalControl.STAGE_BAR))){
            layoutDirty=true;
            relayout(true);
        }
        if(deferHubSnap&&floatingHub!=null){
            floatingHub.commitDeferredSnap(true);
        }
        saveMenuPreferences();
        syncSystemGestureExclusion();
    }
    private boolean isStageBarBottom(){
        return floatingHubConfig!=null&&StageChromePolicy.stageBarAtBottom(floatingHubConfig.placement);
    }
    private boolean isBottomCornerCapsuleActive(StageChromePolicy.GlobalControl ctrl){
        if(floatingHubConfig==null)return false;
        if(ctrl==StageChromePolicy.GlobalControl.STAGE_BAR)return isStageBarBottom();
        if(ctrl.hasFloatingHub()){
            if(floatingHubConfig.placement.isCorner())return floatingHubConfig.placement.isBottom();
            return floatingHubConfig.placement==FloatingHubConfig.Placement.FREE_EDGE
                    &&floatingHubConfig.effectiveVerticalFraction()>=0.68f;
        }
        return false;
    }
    private StageChromePolicy.BottomDockAvoidance computeBottomDockAvoidance(
            StageChromePolicy.GlobalControl ctrl,int sceneWidth,boolean phonePortrait,
            float sideRailWidthPx,int dockInsetPx){
        boolean bottomActive=isBottomCornerCapsuleActive(ctrl);
        boolean dockVisibleNow=isDockVisibleNow();
        int capsuleWidthPx;
        if(ctrl==StageChromePolicy.GlobalControl.STAGE_BAR){
            capsuleWidthPx=Math.round(sideRailWidthPx);
        }else if(floatingHub!=null){
            capsuleWidthPx=floatingHub.cornerDockReserveWidthPx();
        }else{
            capsuleWidthPx=dp(88);
        }
        int baseMargin=dp(24);
        int liftPx=Math.max(dp(StageLayout.DOCK_INSET_DP),dockInsetPx)+dp(6);
        return StageChromePolicy.resolveBottomDockAvoidance(
                bottomActive,dockVisibleNow,phonePortrait,sceneWidth,baseMargin,
                capsuleWidthPx,dp(8),dp(StageChromePolicy.MIN_SIDE_BY_SIDE_DOCK_WIDTH_DP),liftPx,
                dockAvoidanceScratch);
    }
    private int stageBarBottomOffsetPx(int sceneWidth,boolean phonePortrait,float sideRailWidthPx,int dockInsetPx){
        int baseBottom=presentation.immersive()?Math.max(dp(4),menuCutoutBottom):dp(4);
        StageChromePolicy.BottomDockAvoidance avoidance=computeBottomDockAvoidance(
                StageChromePolicy.GlobalControl.STAGE_BAR,sceneWidth,phonePortrait,sideRailWidthPx,dockInsetPx);
        return Math.max(baseBottom,avoidance.capsuleBottomOffsetPx);
    }
    private float stageBarX(int barWidth){
        return style.railRight?Math.max(0f,scene.getWidth()-barWidth):0f;
    }
    private float stageBarY(int barHeight){
        if(!isStageBarBottom()){
            return presentation.immersive()?Math.max(dp(4),menuCutoutTop):0f;
        }
        StageLayout cur=layout();
        int bottomOffset=stageBarBottomOffsetPx(scene.getWidth(),cur.phonePortrait(),
                cur.railWidth(),Math.round(cur.dockInset));
        return Math.max(0f,scene.getHeight()-barHeight-bottomOffset);
    }
    private void beginCapsuleCornerDrag(float rawX,float rawY){
        if(scene==null||scene.getWidth()<=0||scene.getHeight()<=0||capsuleDropOverlay==null)return;
        StageChromePolicy.DragSnapTarget target=classifyCapsuleDrag(rawX,rawY);
        lastCapsuleSnapPlacement=target.placement;
        lastCapsuleSnapRight=target.dockedRight;
        boolean hasVerticalSideRail=workspaceMode()==WorkspaceMode.STAGE&&!isHorizontalRailFast()&&!railHidden();
        capsuleDropOverlay.begin(hasVerticalSideRail,style.railRight,hasVerticalSideRail?railWidth():0f,
                target.placement,target.dockedRight);
        syncHostRefreshRate(false);
    }
    private void updateCapsuleCornerDrag(float rawX,float rawY){
        if(scene==null||scene.getWidth()<=0||scene.getHeight()<=0||capsuleDropOverlay==null)return;
        StageChromePolicy.DragSnapTarget next=classifyCapsuleDrag(rawX,rawY);
        if(lastCapsuleSnapPlacement!=next.placement||lastCapsuleSnapRight!=next.dockedRight){
            lastCapsuleSnapPlacement=next.placement;
            lastCapsuleSnapRight=next.dockedRight;
            capsuleDropOverlay.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            capsuleDropOverlay.update(next.placement,next.dockedRight);
        }
    }
    private boolean finishCapsuleCornerDrag(float rawX,float rawY,boolean commit,boolean fromFloatingHub){
        if(capsuleDropOverlay!=null)capsuleDropOverlay.hide();
        StageChromePolicy.DragSnapTarget target=commit?classifyCapsuleDrag(rawX,rawY):null;
        lastCapsuleSnapPlacement=null;
        if(!commit||target==null){
            if(!fromFloatingHub&&toolbar!=null&&globalControl()==StageChromePolicy.GlobalControl.STAGE_BAR){
                float releaseTx=toolbar.getTranslationX(),releaseTy=toolbar.getTranslationY();
                updateStageControls();
                int barW=toolbar.getLayoutParams().width;
                int barH=toolbar.getLayoutParams().height>0?toolbar.getLayoutParams().height:toolbar.desiredHeightPx(barW);
                toolbar.setTranslationX(releaseTx);
                toolbar.setTranslationY(releaseTy);
                toolbar.snapTo(stageBarX(barW),stageBarY(barH),true);
            }
            syncHostRefreshRate(false);
            return fromFloatingHub;
        }
        FloatingHubConfig next;
        if(target.placement==FloatingHubConfig.Placement.FREE_EDGE){
            next=floatingHubConfig.withPlacementAndPosition(
                    FloatingHubConfig.Placement.FREE_EDGE,target.dockedRight,target.verticalFraction);
        }else{
            next=floatingHubConfig.withPlacement(target.placement);
        }
        float toolbarReleaseTx=toolbar!=null?toolbar.getTranslationX():0f;
        float toolbarReleaseTy=toolbar!=null?toolbar.getTranslationY():0f;
        if(next.equals(floatingHubConfig)){
            if(fromFloatingHub&&floatingHub!=null){
                floatingHub.snapToCurrent(true);
            }else if(!fromFloatingHub&&toolbar!=null&&globalControl()==StageChromePolicy.GlobalControl.STAGE_BAR){
                int barW=toolbar.getLayoutParams().width;
                int barH=toolbar.getLayoutParams().height>0?toolbar.getLayoutParams().height:toolbar.desiredHeightPx(barW);
                toolbar.snapTo(stageBarX(barW),stageBarY(barH),true);
            }
        }else{
            boolean wasFloating=fromFloatingHub;
            applyFloatingHubConfig(next,wasFloating);
            if(!fromFloatingHub&&toolbar!=null&&globalControl()==StageChromePolicy.GlobalControl.STAGE_BAR){
                int barW=toolbar.getLayoutParams().width;
                int barH=toolbar.getLayoutParams().height>0?toolbar.getLayoutParams().height:toolbar.desiredHeightPx(barW);
                toolbar.setTranslationX(toolbarReleaseTx);
                toolbar.setTranslationY(toolbarReleaseTy);
                toolbar.snapTo(stageBarX(barW),stageBarY(barH),true);
            }
        }
        syncHostRefreshRate(false);
        return true;
    }
    private StageChromePolicy.DragSnapTarget classifyCapsuleDrag(float rawX,float rawY){
        scene.getLocationOnScreen(controlLocation);
        float localX=rawX-controlLocation[0];
        float localY=rawY-controlLocation[1];
        boolean currentRight=globalControl()==StageChromePolicy.GlobalControl.STAGE_BAR
                ?style.railRight:floatingHubConfig.effectiveDockedRight();
        return StageChromePolicy.classifyCornerOrEdgeDrag(localX,localY,scene.getWidth(),scene.getHeight(),
                currentRight,dragSnapScratch);
    }
    private void windowMenu(){
        windowMenu(null);
    }
    private void windowMenu(View explicitAnchor){
        AppWindow activeTarget=inputTarget();
        final AppWindow w=activeTarget!=null?activeTarget
                :(openCanvasMode()&&openCanvas.focusedCardId()!=null?parallelWindowForCard(openCanvas.focusedCardId()):null);
        boolean multiMember=w!=null&&slots.card(w.id).apps.size()>1;
        String currentCardId=w!=null&&slots.card(w.id)!=null?slots.card(w.id).id:null;
        WorkspaceMode mode=workspaceMode();
        WorkspaceModeSpec spec=modeSpec();
        boolean showPairAxis=(parallelMode()&&Math.max(parallelTiles.gridCardIds().size(),slots.activeCardIds().size())>=2)||(openCanvasMode()&&openCanvas.canOverview());
        StageChromePolicy.GlobalControl ctrl=globalControl();
        View anchor=externalStageActive()?null
                :explicitAnchor!=null?explicitAnchor
                :desktopMode()&&desktopController.menuAnchor()!=null?desktopController.menuAnchor()
                :floatingControlsMode()&&presentation.floatingControlsVisible()?dock.parallelMenuAnchor()
                :ctrl==StageChromePolicy.GlobalControl.ONE_STEP_HEADER&&activeModeController!=null&&activeModeController.menuAnchor()!=null?activeModeController.menuAnchor()
                :ctrl==StageChromePolicy.GlobalControl.TOP_HANDLE_WITH_HUB&&topRailHandle!=null?topRailHandle
                :ctrl.hasFloatingHub()&&floatingHub!=null?floatingHub.anchorView()
                :toolbar.menuAnchor();
        long[] systemMemory=systemMemoryKb();
        PowerMonitorPolicy.Snapshot powerSnapshot=powerMonitor.latest();
        int[] menuViewportDp=menuUsableViewportDp();
        WorkbenchDialog dialog=StageMenu.create(this,anchor,w==null?null:w.name,
                StageMenuPresentation.memorySummary(systemMemory[0],systemMemory[1],memoryReport!=null),
                PowerMonitorPolicy.compactSummary(powerSnapshot),PowerOverlayView.textColorFor(powerSnapshot),
                presentation.workspaceFullscreen(),multiMember,
                railActivity.effectiveKeepActive(),spec.supportsCardCommands,mode,showPairAxis,
                screenOnMode,powerOverlayEnabled,style,isPhonePortraitNow(),
                menuViewportDp[0],menuViewportDp[1],new StageMenu.Actions(){
            public boolean parallelMenusPinned(){return presentation.parallelMenusPinned();}
            public void setParallelMenusPinned(boolean pinned){toggleParallelMenusPinned(pinned);}
            public Drawable appIcon(){return w!=null&&w.badge!=null?w.badge.icon.getDrawable():null;}
            public boolean isSliceCropped(){return w!=null&&w.region!=null;}
            public void editSlice(){if(w!=null)StageActivity.this.editSlice(w);}
            public void restoreSlice(){if(w!=null)StageActivity.this.restoreSlice(w);}
            public void scenes(){showScenePanel(anchor,()->windowMenu(anchor));}
            public void switchMode(){showModePicker(anchor,()->windowMenu(anchor));}
            public void freeform(){arrangementPanel();}
            public void railActivity(){toggleRailActivity();}
            public boolean isRailActive(){return railActivity.effectiveKeepActive();}
            public boolean isFullscreen(){return presentation.workspaceFullscreen();}
            public boolean isStageEnlarged(){return presentation.stageEnlarged();}
            public void toggleStageEnlarge(){setStageEnlarged(!presentation.stageEnlarged());}
            public boolean isDockVisible(){return currentDockVisible();}
            public boolean isPersistentDockActive(){return persistentDockActive();}
            public void toggleDockVisible(){StageActivity.this.toggleDockVisible();}
            public boolean isPowerOverlay(){return powerOverlayEnabled;}
            public MenuSlots menuSlots(){return menuSlots;}
            public void editHeroSlot(int slotIndex){
                StageMenuCustomization.SlotTarget target=parallelMode()
                        ?(slotIndex==0?StageMenuCustomization.SlotTarget.PARALLEL_HERO_LEFT:StageMenuCustomization.SlotTarget.PARALLEL_HERO_RIGHT)
                        :(slotIndex==0?StageMenuCustomization.SlotTarget.STAGE_HERO_LEFT:StageMenuCustomization.SlotTarget.STAGE_HERO_RIGHT);
                showWorkbenchDialog(StageMenuCustomizerPanel.slotPicker(StageActivity.this,anchor,target,menuSlots,
                        Build.VERSION.SDK_INT,action->{
                            applyMenuSlots(StageMenuCustomization.apply(menuSlots,target,action));
                            windowMenu(anchor);
                        },()->windowMenu(anchor)));
            }
            public void customizeMenu(){showMenuCustomizer(anchor,()->windowMenu(anchor),"主菜单");}
            public void setFullscreen(boolean fullscreen){StageActivity.this.setFullscreen(fullscreen);}
            public void applyRailPosition(StageMenuPresentation.RailPosition position){
                if(ending||draft==null)return;
                WorkspaceStyle updated=StageMenuPresentation.RailPosition.apply(style,position,isPhonePortraitNow());
                if(presentation.stageEnlarged()){
                    presentation.setStageEnlarged(false);
                    if(updated==style){
                        relayoutAfterStageEnlargeChange();
                        return;
                    }
                    deactivateAllDisplayMirrors();
                    styleResizeFillPending=true;
                }
                applyStyle(updated);
                if(!canvasSettling())styleResizeFillPending=false;
            }
            public void applyCardMode(int cardMode){
                if(ending||draft==null)return;
                WorkspaceStyle updated=style.withCardMode(cardMode);
                if(presentation.stageEnlarged()){
                    presentation.setStageEnlarged(false);
                    if(updated==style){
                        relayoutAfterStageEnlargeChange();
                        return;
                    }
                    deactivateAllDisplayMirrors();
                    styleResizeFillPending=true;
                }
                applyStyle(updated);
                if(!canvasSettling())styleResizeFillPending=false;
            }
            public int railWindowCount(){return slots.size();}
            public boolean showRailAdd(){return !windowPreferences.enabled(Option.HIDE_RAIL_ADD);}
            public boolean showRailBadges(){return !windowPreferences.enabled(Option.HIDE_RAIL_BADGES);}
            public void setRailExtras(boolean add,boolean badges){
                if(ending||draft==null)return;
                updateWindowPreferences(windowPreferences.with(Option.HIDE_RAIL_ADD,!add)
                        .with(Option.HIDE_RAIL_BADGES,!badges));
                geometry=null;
                clampRail();
                arrange(true);
            }
            public void applyFlatRail(boolean flatRail){
                if(ending||draft==null)return;
                WorkspaceStyle updated=style.withFlatRail(flatRail);
                if(presentation.stageEnlarged()){
                    presentation.setStageEnlarged(false);
                    if(updated==style){
                        relayoutAfterStageEnlargeChange();
                        return;
                    }
                    deactivateAllDisplayMirrors();
                    styleResizeFillPending=true;
                }
                applyStyle(updated);
                if(!canvasSettling())styleResizeFillPending=false;
            }
            public void previewCustomRailDimension(boolean horizontal,boolean portrait,int dp){
                if(ending||draft==null)return;
                previewStyle(style.withCustomRailDimension(horizontal,portrait,dp));
            }
            public void commitCustomRailDimension(boolean horizontal,boolean portrait,int dp){
                if(ending||draft==null)return;
                commitStylePreview(style.withCustomRailDimension(horizontal,portrait,dp));
            }
            public void applyAspectRatio(float aspectRatio){
                if(ending||draft==null)return;
                WorkspaceStyle updated=style.withAspectRatio(aspectRatio);
                if(presentation.workspaceFullscreen()){
                    presentation.setStageEnlarged(false);
                    style=updated;draft.style(updated);saveState();
                    StageActivity.this.setFullscreen(false);
                    return;
                }
                if(presentation.stageEnlarged()){
                    presentation.setStageEnlarged(false);
                    if(updated==style){
                        relayoutAfterStageEnlargeChange();
                        return;
                    }
                    deactivateAllDisplayMirrors();
                    styleResizeFillPending=true;
                }
                applyStyle(updated);
                if(!canvasSettling())styleResizeFillPending=false;
            }
            public void previewPrimaryScale(float scale){
                if(ending||draft==null)return;
                previewStyle(style.withPrimaryScale(scale));
            }
            public void commitPrimaryScale(float scale){
                if(ending||draft==null)return;
                commitStylePreview(style.withPrimaryScale(scale));
            }
            public void cancelStylePreview(){
                StageActivity.this.cancelStylePreview();
            }
            public WorkspaceStyle currentStyle(){return style;}
            public boolean isPhonePortrait(){return isPhonePortraitNow();}
            public boolean isPortraitScene(){return isPortraitSceneNow();}
            public int customRailMaxDp(boolean horizontal){
                android.graphics.Rect bounds=stageBounds();
                int w=scene!=null&&scene.getWidth()>0?scene.getWidth():bounds.width();
                int h=scene!=null&&scene.getHeight()>0?scene.getHeight():bounds.height();
                return StageLayout.customRailMaxDp(w,h,stageDensity(),horizontal);
            }
            public void openOnPhysicalDisplay(){if(w!=null)StageActivity.this.openOnPhysicalDisplay(w);}
            public void pairAxis(){showParallelPairLayout();}
            public void hyperArrange(){showHyperArrangeMenu(anchor);}
            public void desktopSettings(){showDesktopSettings();}
            public void setFloatingDockVisible(boolean visible){setFloatingControlsVisible(visible);}
            public StageMenuPresentation.LayoutInfo layoutInfo(){
                int count=hyperMode()?hyperSession.size():openCanvasMode()?openCanvas.size()
                        :desktopMode()&&desktop.front()!=null?desktop.size():0;
                return new StageMenuPresentation.LayoutInfo(count,!isPortraitSceneNow(),hyperLandscapeVertical);
            }
            public void spatialSettings(){showSpatialSettings(anchor,()->windowMenu(anchor));}
            public void openCanvasOverview(){toggleOpenCanvasOverview();}
            public void openCanvasLayout(){showOpenCanvasLayoutPicker(null);}
            public void focusWorkbench(){if(w!=null){slots.select(w.id);switchWorkspaceMode(WorkspaceMode.STAGE);}}
            public void replaceTile(){
                if(parallelMode()&&parallelTiles.pinned(currentCardId)){notice("请先取消固定此格");return;}
                restoreParallelGrid();
                pickApp(currentCardId);
            }
            public ScreenOrientation screenOrientation(){return windowPreferences.screenOrientation;}
            public boolean isExternalStage(){return externalStageActive();}
            public void setScreenOrientation(ScreenOrientation value){
                applyScreenOrientationChoice(value);
            }
            public void moreSettings(){showMoreSettings(anchor);}
            public int transferShelfCount(){return transferController==null?0:transferController.shelfCount();}
            public void transferShelf(){if(!ending&&transferController!=null)transferController.showShelf();}
            public void keepScreenOn(){showScreenOnPicker(anchor,()->windowMenu(anchor),"主菜单");}
            public void powerOverlay(){setPowerOverlayEnabled(!powerOverlayEnabled,true);}
            public void dock(){dockSettings(anchor,()->windowMenu(anchor),"主菜单");}public void shortcuts(){showShortcuts(anchor,()->windowMenu(anchor),"主菜单");}
            public boolean hasExternalDisplay(){return externalPresenter!=null&&externalPresenter.connected();}
            public void externalDisplay(){showExternalDisplaySettings(false,anchor,()->windowMenu(anchor));}
            public int externalDpi(){return externalStageActive()?externalPresenter.effectiveGlobalDpi():0;}
            public int externalDefaultDpi(){return externalStageActive()?externalPresenter.defaultGlobalDpi():0;}
            public boolean externalCustomDpiActive(){return externalStageActive()&&externalPresenter.customGlobalDpi()>0;}
            public int[] externalDpiPresets(){return externalStageActive()?externalPresenter.quickGlobalDpiOptions():new int[0];}
            public void setExternalDpi(int dpi){if(externalPresenter!=null)externalPresenter.setGlobalDpi(dpi);}
            public void resetExternalDpi(){if(externalPresenter!=null)externalPresenter.resetGlobalDpi();}
            public void back(){if(w!=null)sendBack(w);}public void fullscreen(){setFullscreen(!presentation.workspaceFullscreen());}
            public void combinations(){manageWorkspaces(anchor,()->windowMenu(anchor),"主菜单");}public void appearance(){editStyle(anchor,()->windowMenu(anchor),"主菜单");}public void split(){editGroup();}
            public void newWindow(){if(w!=null)newInstance(w);}
            public void memory(){showMemory(anchor,()->windowMenu(anchor));}public void remove(){if(w!=null)StageActivity.this.remove(w);}public void exit(){returnHome();}
        });
        stageMenuDialog=dialog;showWorkbenchDialog(dialog);renderMemory();renderPower();scheduleMemory(MemorySamplingPolicy.Trigger.OPEN,false);schedulePower(true);
    }
    private int[] menuUsableViewportDp(){
        if(externalStageActive()){
            android.graphics.Rect bounds=stageBounds();
            // WorkbenchDialog lays out with the Activity's own display density even when hosted on
            // the external Presentation, so compute its usable dp budget with that same density.
            float raw=getResources().getDisplayMetrics().density;
            float d=raw>0f?raw:1f;
            return new int[]{Math.round(bounds.width()/d),Math.round(bounds.height()/d)};
        }
        android.graphics.Rect bounds=WindowCompat.currentWindowBounds(this);
        WindowInsets insets=WindowCompat.currentWindowInsets(this,getWindow().getDecorView());
        android.graphics.Insets safe=WindowCompat.systemBarsAndCutoutInsets(insets);
        float d=Math.max(1f,getResources().getDisplayMetrics().density);
        return new int[]{
                Math.round(Math.max(0,bounds.width()-safe.left-safe.right)/d),
                Math.round(Math.max(0,bounds.height()-safe.top-safe.bottom)/d)
        };
    }
    private void showScreenOnPicker(View anchor,Runnable onBack){
        showScreenOnPicker(anchor,onBack,"全部设置");
    }
    private void showScreenOnPicker(View anchor,Runnable onBack,String backLabel){
        showWorkbenchDialog(StageMorePanel.screenOnPicker(this,anchor,screenOnMode,mode->{
            if(ending)return;
            screenOnMode=mode;
            syncKeepScreenOn();
            saveMenuPreferences();
            syncSideSecondaryAction();
        },onBack,backLabel));
    }
    private void showMenuCustomizer(View anchor){
        showMenuCustomizer(anchor,this::windowMenu,"主菜单");
    }
    private void showMenuCustomizer(View anchor,Runnable onBack,String backLabel){
        showWorkbenchDialog(StageMenuCustomizerPanel.editor(this,externalStageActive()?null:anchor,parallelMode(),menuSlots,
                Build.VERSION.SDK_INT,this::applyMenuSlots,onBack,backLabel));
    }
    private void showNotificationSettings(){
        showNotificationSettings(null,null);
    }
    private void showNotificationSettings(View anchor,Runnable onBack){
        if(ending||draft==null)return;
        java.util.Map<Target,String> apps=new java.util.LinkedHashMap<>();
        for(AppWindow w:windows)if(!w.closing&&!w.removed)
            apps.putIfAbsent(new Target(w.packageName,w.userId),w.name);
        notificationSettings=new NotificationSettingsPanel(this,externalStageActive()?null:anchor,apps,notificationTargets,choices->{
            notificationTargets=choices;
            WorkbenchNotificationListener.prune(this);
            saveMenuPreferences();
        },onBack);
        showWorkbenchDialog(notificationSettings.dialog);
    }
    private void showMoreSettings(View anchor){
        if(ending)return;
        AppWindow activeTarget=inputTarget();
        final AppWindow w=activeTarget!=null?activeTarget
                :(openCanvasMode()&&openCanvas.focusedCardId()!=null?parallelWindowForCard(openCanvas.focusedCardId()):null);
        boolean multiMember=w!=null&&slots.card(w.id).apps.size()>1;
        WorkspaceModeSpec spec=modeSpec();
        StageMenuPresentation current=new StageMenuPresentation(
                w!=null,multiMember,presentation.workspaceFullscreen(),railActivity.effectiveKeepActive(),
                android.os.Build.VERSION.SDK_INT,spec.supportsCardCommands,workspaceMode(),false,
                screenOnMode,powerOverlayEnabled,presentation.parallelMenusPinned(),style,isPhonePortraitNow(),
                menuSlots,currentDockVisible(),presentation.stageEnlarged(),
                StageMenuPresentation.LayoutInfo.UNKNOWN,persistentDockActive());
        WorkspaceOptions opts=draft==null?WorkspaceOptions.DEFAULT:draft.snapshot().options;
        StageSettingsSpec.Summary summary=new StageSettingsSpec.Summary(
                floatingHubConfig,opts,floatingControlsMode(),
                screenOnMode,android.os.Build.VERSION.SDK_INT,powerOverlayEnabled,touchGesturesEnabled);
        Runnable returnToMore=()->showMoreSettings(anchor);
        showWorkbenchDialog(StageMorePanel.create(this,externalStageActive()?null:anchor,current.moreRows(),summary,new StageMorePanel.Actions(){
            public Runnable feedback(){return null;}
            public AppOrientationPolicy.Direction direction(){
                return externalStageActive()?null:AppOrientationPolicy.Direction.valueOf(windowPreferences.screenOrientation.name());
            }
            public void chooseDirection(){
                AppOrientationPolicy.Direction selected=direction();
                if(selected!=null)showWorkbenchDialog(StageMorePanel.directionPicker(StageActivity.this,
                        anchor,selected,next->{
                            if(!paused)applyScreenOrientationChoice(ScreenOrientation.valueOf(next.name()));
                        },returnToMore));
            }
            public void notificationRouting(){showNotificationSettings(anchor,returnToMore);}
            public void customizeMenu(){showMenuCustomizer(anchor,returnToMore,"全部设置");}
            public void openOnPhysicalDisplay(){if(w!=null)StageActivity.this.openOnPhysicalDisplay(w);}
            public void railActivity(){toggleRailActivity();}
            public void setRailActivity(boolean active){if(railActivity.effectiveKeepActive()!=active)toggleRailActivity();}
            public void fullscreen(){setFullscreen(!StageActivity.this.presentation.workspaceFullscreen());}
            public void setFullscreen(boolean enabled){StageActivity.this.setFullscreen(enabled);}
            public void pinParallelMenus(){toggleParallelMenusPinned(!StageActivity.this.presentation.parallelMenusPinned());}
            public void setParallelMenusPinned(boolean pinned){toggleParallelMenusPinned(pinned);}
            public void split(){editGroup();}
            public void freeform(){arrangementPanel();}
            public void combinations(){manageWorkspaces(anchor,returnToMore,"全部设置");}
            public void appearance(){editStyle(anchor,returnToMore,"全部设置");}
            public void newWindow(){if(w!=null)newInstance(w);}
            public void externalDisplay(){showExternalDisplaySettings(false,anchor,returnToMore);}
            public void dock(){dockSettings(anchor,returnToMore);}
            public void floatingHub(){showFloatingHubEditor(anchor,returnToMore);}
            public void keepScreenOn(){showScreenOnPicker(anchor,returnToMore);}
            public void powerOverlay(){setPowerOverlayEnabled(!powerOverlayEnabled,true);}
            public void setPowerOverlay(boolean enabled){setPowerOverlayEnabled(enabled,true);}
            public void shortcuts(){showShortcuts(anchor,returnToMore);}
        },()->windowMenu(anchor)));
    }
    private void backToStage(){
        if(!parallelMode()||ending||paused||stopped||switchingDefinition||activeDialog!=null)return;
        AppWindow current=inputTarget();
        if(current!=null)slots.select(current.id);
        switchWorkspaceMode(WorkspaceMode.STAGE);
    }
    private void onParallelHandleMoved(){
        WindowInsets insets=scene.getRootWindowInsets();
        if(insets!=null)positionRestore(insets);
        saveMenuPreferences();
    }
    private boolean useTileButtons(){return parallelMode()&&!parallelTiles.enlarged();}
    private void setFloatingControlsVisible(boolean visible){
        if(visible&&persistentDockActive())return;
        if(visible&&hyperQuickNav!=null&&hyperQuickNav.isActive()){
            if(hyperQuickNav.isScrubbing())endHyperScrub(false);
            else hyperQuickNav.hide();
        }
        if(!presentation.setFloatingControlsVisible(visible))return;
        if(!visible&&linksCapsuleToFloatingDock()&&floatingHub!=null&&floatingHub.isExpanded()){
            floatingHub.collapse();
        }
        if(stageMenuDialog instanceof WorkbenchDialog menu)StageMenu.updateFloatingDock(menu,visible);
        refreshDock();
        syncFloatingHubAndDockBounds();
        if(parallelMode()){
            updateParallelDropHighlight(lastFrameNanos==0?parallelLayout(true):null);
            getSharedPreferences("workspace",MODE_PRIVATE).edit().putBoolean("live_parallel_controls_collapsed",!visible).apply();
        }
    }
    private void setParallelControlsVisible(boolean visible){
        setFloatingControlsVisible(visible);
    }
    private void toggleParallelEdge(){
        if(!parallelMode())return;
        presentation.toggleParallelEdge();
        if(presentation.parallelEdgeHidden()){
            setParallelControlsVisible(false);
            notice("已隐藏触动条，从左侧中段向右滑唤出");
        }else notice("已恢复左侧触动条");
        previewParallelEdge(0);
        syncParallelEdgeGesture();
        getSharedPreferences("workspace",MODE_PRIVATE).edit()
                .putBoolean("live_parallel_edge_hidden",presentation.parallelEdgeHidden()).apply();
    }
    private boolean parallelEdgeAvailable(){
        return false;
    }
    private void syncParallelEdgeGesture(){
        parallelEdgeGesture.cancel();
        parallelEdgeGesture.updateExclusion(false);
        syncTouchLayer();
    }
    private void syncTouchLayer(){
        if(touchLayer!=null){
            boolean available=!ending&&!switchingDefinition&&!paused&&!stopped&&!externalPicker&&activeDialog==null;
            boolean external=externalStageActive();
            boolean local=available&&!external;
            touchLayer.setInteractive(InputFocusGate.proxyTouch(available,external,
                    external&&phoneKeyboardRequested(),external&&externalPresenter.touchpadVisible(),
                    external&&externalPresenter.editingCompanionText()));
            if(activeModeController!=null)activeModeController.setChromeInteractive(local&&stageChromeReady());
            syncSystemGestureExclusion(local);
        }
        syncDisplayMirrors();
    }
    private void syncSystemGestureExclusion(){
        boolean interactive=!ending&&!switchingDefinition&&!paused&&!stopped&&!externalPicker&&activeDialog==null&&!externalStageActive();
        syncSystemGestureExclusion(interactive);
    }
    private void syncSystemGestureExclusion(boolean interactive){
        List<android.graphics.Rect> touchRects=new ArrayList<>();
        List<android.graphics.Rect> sceneRects=new ArrayList<>();
        if(oneStepMode()&&oneStepController!=null){
            if(interactive)touchRects.addAll(oneStepController.gestureExclusionRects());
        }else if(parallelEdgeGesture!=null){
            List<android.graphics.Rect> parallelRects=parallelEdgeGesture.exclusionRects();
            touchRects.addAll(parallelRects);
            sceneRects.addAll(parallelRects);
        }
        if(interactive&&(desktopMode()||!floatingControlsMode())&&scene!=null&&scene.getWidth()>0&&scene.getHeight()>0&&slots!=null){
            AppWindow p=primary();
            WorkspaceCard card=p==null?null:slots.card(p.id);
            if(desktopMode()||card!=null&&card.effectiveFreeform()){
                scene.getLocationOnScreen(gestureExclusionOrigin);
                int ox=gestureExclusionOrigin[0],oy=gestureExclusionOrigin[1];
                android.graphics.Rect displayBounds=WindowCompat.currentWindowBounds(this);
                int screenW=Math.max(displayBounds.width(),ox+scene.getWidth());
                int screenH=Math.max(displayBounds.height(),oy+scene.getHeight());
                List<FreeformGestureExclusion.RectInt> windowBounds=new ArrayList<>();
                for(AppWindow w:windows){
                    if(w.removed||w.closing)continue;
                    if(desktopMode()){
                        DesktopSession.Window window=desktop.get(w.windowId);
                        if(!desktop.canResize(window))continue;
                    }else if(!slots.primaryCard(w.id))continue;
                    StageLayout.Bounds b=windowTarget(w);
                    if(b==null||b.width()<=0||b.height()<=0)continue;
                    windowBounds.add(new FreeformGestureExclusion.RectInt(
                            Math.round(ox+b.left),Math.round(oy+b.top),
                            Math.round(ox+b.right),Math.round(oy+b.bottom)));
                }
                List<FreeformGestureExclusion.RectInt> computed=FreeformGestureExclusion.compute(
                        windowBounds,screenW,screenH,
                        dp(FreeformGestureExclusion.EDGE_BAND_DP),
                        dp(FreeformGestureExclusion.GRIP_SIZE_DP),
                        dp(FreeformGestureExclusion.GRIP_PAD_DP),
                        dp(FreeformGestureExclusion.MAX_EDGE_HEIGHT_DP));
                for(FreeformGestureExclusion.RectInt r:computed){
                    touchRects.add(new android.graphics.Rect(r.left,r.top,r.right,r.bottom));
                    int sl=Math.max(0,r.left-ox),st=Math.max(0,r.top-oy);
                    int sr=Math.min(scene.getWidth(),r.right-ox),sb=Math.min(scene.getHeight(),r.bottom-oy);
                    if(sr>sl&&sb>st)sceneRects.add(new android.graphics.Rect(sl,st,sr,sb));
                }
            }
        }
        if(interactive&&spatialMode()&&board!=null&&scene!=null&&scene.getWidth()>0&&scene.getHeight()>0){
            android.graphics.Rect mapRect=new android.graphics.Rect();
            if(board.mapExclusionRect(mapRect)){
                scene.getLocationOnScreen(gestureExclusionOrigin);
                int ox=gestureExclusionOrigin[0],oy=gestureExclusionOrigin[1];
                android.graphics.Rect displayBounds=WindowCompat.currentWindowBounds(this);
                int screenW=Math.max(displayBounds.width(),ox+scene.getWidth());
                int screenH=Math.max(displayBounds.height(),oy+scene.getHeight());
                int rightEdgeStart=Math.max(0,screenW-dp(FreeformGestureExclusion.EDGE_BAND_DP));
                int screenLeft=Math.max(rightEdgeStart,ox+mapRect.left);
                int screenRight=Math.min(screenW,ox+mapRect.right);
                int screenTop=Math.max(0,oy+mapRect.top);
                int screenBottom=Math.min(screenH,oy+mapRect.bottom);
                if(screenRight>screenLeft&&screenBottom>screenTop){
                    touchRects.add(new android.graphics.Rect(screenLeft,screenTop,screenRight,screenBottom));
                    int sl=Math.max(0,screenLeft-ox),st=Math.max(0,screenTop-oy);
                    int sr=Math.min(scene.getWidth(),screenRight-ox),sb=Math.min(scene.getHeight(),screenBottom-oy);
                    if(sr>sl&&sb>st)sceneRects.add(new android.graphics.Rect(sl,st,sr,sb));
                }
            }
        }
        if(interactive&&floatingHub!=null&&scene!=null&&scene.getWidth()>0&&scene.getHeight()>0){
            if(floatingHub.exclusionRect(hubExclusionRect,scene.getWidth(),scene.getHeight())){
                scene.getLocationOnScreen(gestureExclusionOrigin);
                int ox=gestureExclusionOrigin[0],oy=gestureExclusionOrigin[1];
                touchRects.add(new android.graphics.Rect(ox+hubExclusionRect.left,oy+hubExclusionRect.top,
                        ox+hubExclusionRect.right,oy+hubExclusionRect.bottom));
                sceneRects.add(new android.graphics.Rect(hubExclusionRect));
            }
        }
        if(interactive&&cornerGrips!=null&&cornerGrips.getVisibility()==View.VISIBLE){
            scene.getLocationOnScreen(gestureExclusionOrigin);
            cornerGrips.addExclusions(sceneRects,touchRects,gestureExclusionOrigin[0],gestureExclusionOrigin[1]);
        }
        List<android.graphics.Rect> finalTouch=touchRects.isEmpty()?Collections.emptyList():touchRects;
        List<android.graphics.Rect> finalScene=sceneRects.isEmpty()?Collections.emptyList():sceneRects;
        if(touchLayer!=null)touchLayer.setSystemGestureExclusionRects(interactive?finalTouch:Collections.emptyList());
        if(scene!=null&&!appliedSceneExclusionRects.equals(finalScene)){
            appliedSceneExclusionRects=finalScene;
            scene.setSystemGestureExclusionRects(finalScene);
        }
    }
    private boolean isTemporaryLayoutActive(){
        AppWindow main=primary();
        WorkspaceCard mainCard=main==null?null:slots.card(main.id);
        boolean stageEnlarged=presentation.stageEnlarged()
                ||(workspaceMode()==WorkspaceMode.STAGE&&emphasis!=null&&mainCard!=null&&emphasis.applies(mainCard));
        return StageChromePolicy.showsRestorePill(workspaceMode(),stageEnlarged,
                parallelMode()&&parallelTiles.enlarged(),
                hyperMode()&&hyperSession.enlarged(),
                openCanvasMode()&&openCanvas.canRestoreExpansion(),
                spatialMode()&&spatial.canRestore());
    }
    private void previewParallelEdge(float progress){
        parallelEdgeProgress=0;
        if(floatingHub==null)return;
        StageChromePolicy.GlobalControl ctrl=globalControl();
        boolean busy=parallelDragWindow!=null
                ||(parallelWindowControls!=null&&parallelWindowControls.isPickingSlot())
                ||(openCanvasOverlay!=null&&openCanvasOverlay.isPickingSlot())
                ||(hyperMode()&&ribbon.dragging());
        boolean restoreActive=isTemporaryLayoutActive();
        boolean shown=StageChromePolicy.showsFloatingHub(ctrl,floatingControlsMode(),
                presentation.floatingControlsVisible(),busy,restoreActive);
        boolean restoreOnly=ctrl==StageChromePolicy.GlobalControl.STAGE_BAR&&restoreActive;
        boolean dismissible=ctrl.hasFloatingHub()&&presentation.stageEnlarged();
        boolean showRestore=restoreActive&&!(dismissible&&presentation.restorePillDismissed());
        floatingHub.setRestoreState(showRestore,restoreOnly,dismissible&&showRestore);
        if(!shown)floatingHub.collapse();
        floatingHub.setVisibility(shown?View.VISIBLE:View.GONE);
    }
    private HyperImeLayout.LocalIme localHyperIme(AppWindow w){
        return HyperImeLayout.localIme(w.bufferEdge,w.portraitImeKnown,w.portraitImeVisible);
    }
    private boolean hyperKeyboardVisible(AppWindow w){
        return hyperInputReady(w)&&localHyperIme(w)==HyperImeLayout.LocalIme.EXPANDABLE
                &&w.windowId.equals(hyperSession.focusedWindowId());
    }
    private HyperImeLayout.Touch hyperImeTouch(HyperRibbonSession.LayoutSnapshot view,float x,float y){
        if(!hyperMode()||animating||resizing||externalStageActive())return HyperImeLayout.Touch.NORMAL;
        AppWindow focused=byWindowId(hyperSession.focusedWindowId());
        if(!hyperInputReady(focused))return HyperImeLayout.Touch.NORMAL;
        float localTop=localHyperIme(focused).touchTop(focused.imeInsetTop);
        // The ribbon viewport may exclude the Dock. Anchor host insets to the whole scene.
        float hostTop=hostImeBottom>0?HyperImeLayout.hostTop(scene.getHeight(),
                ((FrameLayout.LayoutParams)scene.getLayoutParams()).bottomMargin,hostImeBottom):Float.POSITIVE_INFINITY;
        return HyperImeLayout.touch(view,focused.windowId,localTop,hostTop,x,y);
    }
    private void updateHandleActions(){
        if(floatingHub!=null){
            boolean hyper=hyperMode();
            boolean restore=isTemporaryLayoutActive();
            AppWindow target=hyper?byWindowId(hyperSession.focusedWindowId()):null;
            StageLayout.Bounds pane=hyper&&hyperKeyboardVisible(target)?ribbon.layout(false).boundsOf(target.windowId):null;
            boolean offer=pane!=null&&!restore&&HyperImeLayout.offer(pane,scene.getWidth(),
                    getResources().getDisplayMetrics().density,target.imeInsetTop);
            floatingHub.setImeExpandVisible(offer);
        }
        previewParallelEdge(parallelEdgeProgress);
    }
    private void expandHyperInput(){
        if(!hyperMode()||switchingDefinition||!imeSceneSettled()||hyperSession.enlarged())return;
        AppWindow w=inputTarget();
        if(!hyperKeyboardVisible(w)||w.touching)return;
        HyperRibbonSession.LayoutSnapshot view=ribbon.layout(false);
        if(!HyperImeLayout.offer(view.boundsOf(w.windowId),view.viewportWidth,
                getResources().getDisplayMetrics().density,w.imeInsetTop))return;
        cancelHyperDrag();
        if(hyperSession.expandForInput(view,w.windowId,w.canvasDensity))applyTemporaryLayout(true,true);
    }
    private void setStageEnlarged(boolean value){
        if(ending||workspaceMode()!=WorkspaceMode.STAGE)return;
        if(value&&primary()==null){
            notice("打开应用后可放大主窗");
            return;
        }
        if(value&&!StageMenuPresentation.canEnlargeStage(style,presentation.workspaceFullscreen(),false)){
            notice("当前已是最大显示范围");
            return;
        }
        if(!presentation.setStageEnlarged(value))return;
        cancelPresentationTouches();
        if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
        keyboard.release(service,session);
        AppWindow current=primary();
        if(presentation.workspaceFullscreen()&&current!=null){
            WorkspaceCard card=slots.card(current.id);
            if(card!=null)fullscreenContentCard=card.id;
        }
        relayoutAfterStageEnlargeChange();
    }
    private void relayoutAfterStageEnlargeChange(){
        deactivateAllDisplayMirrors();
        styleResizeFillPending=true;
        liveReflow=true;
        layoutDirty=true;
        applyingStyleLayout=true;
        try{relayout(true);}finally{applyingStyleLayout=false;}
        if(!canvasSettling())styleResizeFillPending=false;
        focusCurrent();
    }
    private void restoreStageTemporaryLayout(){
        if(ending||paused||switchingDefinition||dockDragging||workspaceMode()!=WorkspaceMode.STAGE)return;
        AppWindow p=primary();
        WorkspaceCard card=p==null?null:slots.card(p.id);
        boolean hadSplitEmphasis=emphasis!=null&&card!=null&&emphasis.applies(card);
        boolean hadStageEnlarged=presentation.stageEnlarged();
        if(!hadSplitEmphasis&&!hadStageEnlarged)return;
        if(!hadStageEnlarged){
            changeSplitEmphasis(emphasis.returnFocus,card,true);
            return;
        }
        if(hadSplitEmphasis){
            String returnFocusId=emphasis.returnFocus;
            emphasis=null;
            AppWindow focusMember=byWindowId(returnFocusId);
            if(focusMember!=null&&!focusMember.removed&&!focusMember.closing&&slots.primaryCard(focusMember.id)){
                slots.select(focusMember.id);
            }
        }
        setStageEnlarged(false);
        if(hadSplitEmphasis)changed();
    }
    private void handleQuickEnlarge(){
        if(ending||paused||switchingDefinition||dockDragging||resizing)return;
        WorkspaceMode mode=workspaceMode();
        if(mode==WorkspaceMode.STAGE){
            setStageEnlarged(!presentation.stageEnlarged());
            return;
        }
        if(mode==WorkspaceMode.PARALLEL){
            if(parallelTiles.enlarged()){
                restoreParallelGrid();
                return;
            }
            String cardId=focusedParallelCardId();
            if(cardId!=null)enlargeParallelCard(cardId);
            return;
        }
        if(mode==WorkspaceMode.WORKBENCH_WINDOWS){
            if(hyperSession.enlarged()){
                restoreTemporaryLayout();
                return;
            }
            syncHyperSession();
            AppWindow w=inputTarget();
            if(w==null||!hyperInputReady(w)||hyperSession.order().size()<2){
                notice("连排分屏下多窗口时可放大");
                return;
            }
            HyperRibbonSession.Position origin=hyperSession.position(ribbon.layout(false),w.windowId);
            cancelHyperDrag();
            if(hyperSession.enlarge(w.windowId,origin))applyTemporaryLayout(true);
            return;
        }
        if(mode==WorkspaceMode.OPEN_CANVAS){
            if(openCanvas.canRestoreExpansion()){
                restoreTemporaryLayout();
                return;
            }
            if(openCanvas.size()<2){
                notice("全景屏下多窗口时可放大");
                return;
            }
            if(openCanvas.isOverview())setOpenCanvasOverview(false);
            String cardId=openCanvas.focusedCardId();
            if(cardId==null){
                AppWindow w=inputTarget();
                WorkspaceCard card=w==null?null:slots.card(w.id);
                if(card!=null)cardId=card.id;
            }
            if(cardId!=null)enlargeOpenCanvasWindow(cardId);
            return;
        }
        if(mode==WorkspaceMode.SPATIAL_CANVAS){
            if(spatial.canRestore()){
                restoreTemporaryLayout();
                return;
            }
            AppWindow w=inputTarget();
            if(w==null&&spatial.focusedId()!=null)w=byWindowId(spatial.focusedId());
            if(w==null||w.removed||w.closing){
                notice("打开应用后可放大主窗");
                return;
            }
            spatial.rememberView(board.navigating());
            setFloatingControlsVisible(false);
            previewParallelEdge(0);
            select(w);
            return;
        }
        notice("当前模式暂不支持快捷放大");
    }
    private void setFullscreen(boolean value){
        if(ending)return;
        if(desktopMode()){notice("PC 模式默认已隐藏顶部状态栏");return;}
        if(presentation.workspaceFullscreen()==value)return;
        if(value&&primary()==null){pickApp();return;}
        splitDivider.cancel();
        splitPreview=null;splitCommitting=false;
        boolean scheduleLayout=!fullscreenMotion.waitingForLayout();
        fullscreenMotion.begin(value,scene.getLeft(),scene.getTop(),railTop(),railBottom());
        cancelPresentationTouches();
        presentation.setWorkspaceFullscreen(value);
        saveMenuPreferences();
        // All panes share one host frame. Close their mirror holes at the old
        // coordinates before changing the scene origin and display sizes.
        if(fullscreenMotion.waitingForMirrors())return;
        if(scheduleLayout&&hyperMode()&&!externalStageActive()){
            // The active flag clears as soon as a handoff starts. Its visible
            // SurfaceView still needs the same commit, even on a later request.
            deactivateAllDisplayMirrors();
            Runnable resume=()->{if(!ending)updatePresentation(true);};
            for(AppWindow w:windows)if(fullscreenMotion.awaitMirror(w.mirror,resume))return;
        }
        updatePresentation(scheduleLayout);
    }
    private void cancelPresentationTouches(){
        desktopMouse.exit();
        if(oneStepController!=null)oneStepController.cancelVideoDrag();
        cancelCornerDrag();
        if(splitDivider!=null)splitDivider.cancel();
        focusGate.invalidate();
        dismissDockInteraction();
        cancelHyperDrag();
        if(parallelDragWindow!=null)endParallelTileDrag(0,0,false);
        if(parallelWindowControls!=null)parallelWindowControls.cancelSlotPick(false);
        if(openCanvasOverlay!=null){openCanvasOverlay.cancelSlotPick(false);openCanvasOverlay.cancelInteractions();}
        if(canvasController!=null)canvasController.resetPinch();
        openCanvasDragBase=null;openCanvasGrabberSlot=-1;
        cancelOpenCanvasPeek();
        cancelParallelResize();
        parallelEdgeGesture.cancel();
        if(backGesture!=null)backGesture.cancel();clearRailSplitPreview();trackingRail=false;touchedSide=null;touchedAddCard=false;railDismissReady=false;railDragArmed=false;railDragDirect=false;railReordering=false;railReorderChanged=false;railReorderSlot=-1;railMenuHolding=false;main.removeCallbacks(armRailDrag);
        for(AppWindow w:new ArrayList<>(windows)){
            w.cancelTouch();w.railDragging=false;
            if(w.closing){remove(w);continue;}
            w.x.value+=w.sweep.value;w.x.velocity+=w.sweep.velocity;w.sweep.snap(0);
            w.y.value+=w.sweepY.value;w.y.velocity+=w.sweepY.velocity;w.sweepY.snap(0);
        }
    }
    private void updatePresentation(boolean scheduleLayout){
        railActivity.invalidate();
        WindowInsets insets=scene.getRootWindowInsets();
        if(externalStageActive()){
            fullscreenInsets=android.graphics.Insets.NONE;
        }else if(insets!=null){
            android.graphics.Rect bounds=WindowCompat.currentWindowBounds(this);
            fullscreenInsets=backdropHost.safeInsets(insets,bounds.width(),bounds.height(),getResources().getDisplayMetrics().density);
        }
        updateStageControls();
        configureFullscreenWindow();layoutDirty=true;
        // Both directions can change the scene origin. Retarget after its new bounds are known.
        if(scheduleLayout)scene.getViewTreeObserver().addOnPreDrawListener(fullscreenLayout);
        scene.requestLayout();refreshDock();focusCurrent();
    }
    private boolean layoutFullscreenFrame(){
        scene.getViewTreeObserver().removeOnPreDrawListener(fullscreenLayout);
        if(ending){fullscreenMotion.cancelLayout();return true;}
        holdPrimaryAspect();
        int dx=fullscreenMotion.shiftX(scene.getLeft()),dy=fullscreenMotion.shiftY(scene.getTop());
        boolean animate=fullscreenMotion.layoutApplied(dy,railTop(),railBottom())&&!paused&&!stopped;
        for(AppWindow w:windows){
            w.x.value+=dx;w.x.target+=dx;
            w.y.value+=dy;w.y.target+=dy;
        }
        applyingFullscreenLayout=true;
        try{
            relayout(animate);
            for(AppWindow w:windows)w.commitCanvasFrame();
            applyFrame();
        }finally{applyingFullscreenLayout=false;}
        return true;
    }
    // This fence survives bitmap timeout and deferred interaction with a static app.
    private void holdPrimaryAspect(){
        AppWindow current=primary();
        fullscreenContentCard=current==null?null:slots.card(current.id).id;
    }
    private void finishFullscreenContent(){
        if(fullscreenContentCard==null||fullscreenMotion.waitingForLayout())return;
        for(AppWindow w:windows){
            WorkspaceCard card=slots.card(w.id);
            if(w.requestedCanvas!=null&&card!=null&&fullscreenContentCard.equals(card.id))return;
        }
        fullscreenContentCard=null;
    }
    private float presentedRailTop(){return fullscreenMotion.railTop(railTop());}
    private float presentedRailBottom(){return fullscreenMotion.railBottom(railBottom());}
    private boolean stepFullscreenChrome(double dt){
        if(!fullscreenMotion.active())return false;
        boolean moving=fullscreenMotion.step(dt);
        renderFullscreenChrome();
        return moving;
    }
    private void finishFullscreenChrome(){
        if(!fullscreenMotion.active())return;
        fullscreenMotion.finish();
        renderFullscreenChrome();
        syncFloatingHubAndDockBounds();
        syncSystemGestureExclusion();
    }
    private void renderFullscreenChrome(){
        if(floatingControlsMode())return;
        boolean fullscreen=presentation.immersive(),transitioning=fullscreenMotion.active();
        StageChromePolicy.GlobalControl ctrl=globalControl();
        boolean showStageBar=ctrl==StageChromePolicy.GlobalControl.STAGE_BAR;
        boolean showTopHandle=ctrl==StageChromePolicy.GlobalControl.TOP_HANDLE_WITH_HUB;
        float full=fullscreenMotion.progress(),normal=1-full;
        boolean interactive=!fullscreen;
        float dockInset=transitioning&&fullscreen?fullscreenInsets.bottom:0;
        float distance=dp(10);
        presentStageBar(ctrl);
        if(showStageBar){
            if(!toolbar.isDragging()){
                int barHeight=toolbar.getLayoutParams().height>0
                        ?toolbar.getLayoutParams().height:toolbar.desiredHeightPx(Math.round(railWidth()));
                toolbar.animate().cancel();
                toolbar.setTranslationY(stageBarY(barHeight));
                if(scene.getWidth()>0){
                    toolbar.setTranslationX(stageBarX(toolbar.getLayoutParams().width));
                }
            }
        }
        if(topRailHandle!=null){
            topRailHandle.setAlpha(1f);
            topRailHandle.setVisibility(showTopHandle?View.VISIBLE:View.GONE);
            setChromeButtonInteractive(topRailHandle,showTopHandle);
            if(showTopHandle)positionTopRailHandle();
        }
        if(ctrl.hasFloatingHub()&&isHorizontalRailFast()&&!railHidden()){
            syncFloatingHubAndDockBounds();
        }
        boolean persistent=persistentDockActive();
        boolean floatingOverlay=floatingDockActive();
        boolean persistentTransition=transitioning&&presentation.usesUnifiedDock()&&!presentation.stageEnlarged()
                &&dockDisplayMode()==WorkspaceOptions.DockDisplayMode.ALWAYS;
        float dockX=transitioning&&fullscreen?(fullscreenInsets.left-fullscreenInsets.right)/2f:0;
        if(floatingOverlay){
            dock.setTranslationX(0f);
            dock.setRevealed(true);
            dock.setChromeInteractive(true);
        }else if(persistent||persistentTransition){
            dock.applyTransition(true,normal,full*distance-dockInset);
            dock.setChromeInteractive(persistent&&interactive);
            dock.setTranslationX(dockX);
        }else{
            dock.setRevealed(false);
            dock.setChromeInteractive(false);
        }
        previewParallelEdge(0);
    }
    private void presentStageBar(StageChromePolicy.GlobalControl ctrl){
        if(presentedControl==ctrl)return;
        StageChromePolicy.GlobalControl previous=presentedControl;
        presentedControl=ctrl;
        boolean embedded=ctrl==StageChromePolicy.GlobalControl.STAGE_BAR;
        boolean slide=StageChromePolicy.animateRailChange(previous,ctrl,floatingHubConfig);
        if(slide&&!embedded&&floatingHub!=null){
            // Follow the last side rail without overwriting the user's free-edge coordinates.
            floatingHub.applyConfig(floatingHubConfig.withPosition(style.railRight,floatingHubConfig.verticalFraction));
        }
        // Either chrome pass can run before the new toolbar has been measured.
        float travel=slide?(embedded?railWidth():toolbar.getLayoutParams().width):0f;
        toolbar.present(embedded,style.railRight?travel:-travel);
    }
    private static void setChromeButtonInteractive(View button,boolean interactive){
        if(button==null||button.isClickable()==interactive)return;
        button.setClickable(interactive);
        button.setFocusable(interactive);
        button.setImportantForAccessibility(interactive?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    private void configureFullscreenWindow(){
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        WindowManager.LayoutParams attributes=getWindow().getAttributes();
        // Keep cutout policy constant so fullscreen does not change the host configuration.
        attributes.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        float localMaxRate=LiveDisplay.preferredRefreshRate(WindowCompat.activityDisplay(this));
        refreshRatePolicy.setMaxRefreshRate(externalPresenter!=null?externalPresenter.effectiveRefreshRate(localMaxRate):localMaxRate);
        long now=SystemClock.uptimeMillis();
        boolean activeMotion=isHostMotionActive();
        float targetRate=paused||stopped||ending?0f:refreshRatePolicy.targetRefreshRate(now,activeMotion);
        attributes.preferredRefreshRate=targetRate;
        appliedRefreshRate=targetRate;
        getWindow().setAttributes(attributes);
        scheduleRefreshRateRelax(now,activeMotion);
        backdropHost.setPresentation(presentation.immersive(),oneStepMode());
        syncSystemBars();
    }
    private void syncSystemBars(){
        gestureBarHidden=backdropHost.underGestureBar();
        WindowCompat.setSystemBarsVisible(getWindow(),!presentation.immersive(),gestureBarHidden);
    }
    private boolean isHostMotionActive(){
        return animating||frameMoving||fullscreenMotion.active()||trackingRail||dockDragging||(canvasController!=null&&canvasController.peekDragging())
                ||(openCanvasOverlay!=null&&(openCanvasOverlay.isDividerDragging()||openCanvasOverlay.isGrabberDragging()))
                ||movingWindow!=null||desktop.moving()||(splitDivider!=null&&splitDivider.dragging())
                ||(toolbar!=null&&toolbar.isDragging())||(floatingHub!=null&&floatingHub.isDragging());
    }
    private void syncHostRefreshRate(boolean returningFromStop){
        android.view.Window window=getWindow();
        if(window==null)return;
        // Sleep can change the available physical modes without a configuration change.
        if(returningFromStop){
            float local=LiveDisplay.preferredRefreshRate(WindowCompat.activityDisplay(this));
            refreshRatePolicy.setMaxRefreshRate(externalStageActive()?externalPresenter.effectiveRefreshRate(local):local);
        }
        long now=SystemClock.uptimeMillis();
        boolean activeMotion=isHostMotionActive();
        float targetRate=paused||stopped||ending?0f:refreshRatePolicy.targetRefreshRate(now,activeMotion);
        if(returningFromStop||Math.abs(appliedRefreshRate-targetRate)>=0.01f){
            appliedRefreshRate=targetRate;
            WindowManager.LayoutParams attributes=window.getAttributes();
            if(returningFromStop||Math.abs(attributes.preferredRefreshRate-targetRate)>=0.01f){
                attributes.preferredRefreshRate=targetRate;
                window.setAttributes(attributes);
            }
        }
        scheduleRefreshRateRelax(now,activeMotion);
    }
    // Input outside the stage touch pipeline: the phone touchpad while the stage is on a
    // monitor, mouse hover and wheel, keyboards. The phone panel can pace the apps' frames
    // even on the monitor, so boost it exactly like a local touch, throttled like local MOVE.
    private void noteRefreshInput(boolean discrete){
        if(refreshRatePolicy.maxRefreshRate()<=0f||paused||stopped||ending)return;
        if(refreshRatePolicy.onInput(SystemClock.uptimeMillis(),!discrete))syncHostRefreshRate(false);
    }
    private final LiveMirrorPolicy.RibbonBacking ribbonBacking=new LiveMirrorPolicy.RibbonBacking(){
        @Override float currentRateHz(){
            Display display=WindowCompat.activityDisplay(StageActivity.this);
            return display!=null&&display.getDisplayId()==Display.DEFAULT_DISPLAY?display.getRefreshRate():0f;
        }
    };
    private void syncRibbonBacking(){
        for(int i=0;i<windows.size();i++){
            AppWindow w=windows.get(i);
            if(!ribbonBacking.touchBoost())w.ribbonScroll=false;
            if(w.mirror!=null)w.mirror.syncBacking();
        }
    }
