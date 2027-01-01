    private Bundle openConfiguredLiveWindow(IWorkbenchService remote,AppWindow w,Surface surface,
            int width,int height,int dpi,int bufferEdge,boolean ignoreRestrictions,float outputHz)throws RemoteException{
        if(outputHz>0f){
            try{
                Bundle result=remote.openLiveInstanceForOutput(w.windowId,w.component,w.userId,surface,
                        width,height,dpi,getTaskId(),bufferEdge,ignoreRestrictions,outputHz,session);
                if(result!=null)return result;
            }catch(RemoteException ignored){
                // A helper from before external mode selection still supports the configured call.
            }
        }
        try{
            Bundle configured=remote.openLiveInstanceConfigured(
                    w.windowId,w.component,w.userId,surface,width,height,dpi,getTaskId(),bufferEdge,ignoreRestrictions,session);
            if(configured!=null)return configured;
        }catch(RemoteException ignored){
            // Fall back cleanly if connected to a pre-update helper before re-activation.
        }
        return w.userId==0
                ?remote.openLiveInstanceWithBuffer(w.windowId,w.component,surface,width,height,dpi,getTaskId(),bufferEdge,session)
                :remote.openLiveInstanceForUser(w.windowId,w.component,w.userId,surface,width,height,dpi,getTaskId(),bufferEdge,session);
    }
    private boolean isWindowKeptActive(AppWindow w){
        WorkspaceCard card=w==null||slots==null?null:slots.card(w.id);
        return card!=null?railActivity.isCardKeptActive(card.id):railActivity.effectiveKeepActive();
    }
    private boolean shouldAutoLoad(AppWindow w){
        if(w==null||w.removed||w.closing)return false;
        boolean primaryCard=slots.primaryCard(w.id);
        boolean alreadyOpened=w.requested||w.display>=0;
        boolean pendingSelected=selection.awaitingOpen(w.id)||(parallelSelection!=null&&parallelSelection.window()==w);
        if(desktopMode())return RailLazyLoadPolicy.shouldAutoLoad(false,alreadyOpened,false,
                pendingSelected,true,desktop.visible(w.windowId)||isWindowKeptActive(w),false);
        if(spatialMode())return RailLazyLoadPolicy.shouldAutoLoad(false,alreadyOpened,false,
                pendingSelected,true,spatial.active(w.windowId),false);
        boolean parallel=parallelMode();
        boolean hyper=hyperMode();
        boolean openCanvasActive=openCanvasMode();
        boolean oneStep=oneStepMode()&&oneStepController!=null;
        boolean nonStageTiled=parallel||hyper||openCanvasActive||oneStep;
        int slot=oneStep?oneStepSlot(w):slots.slotOf(w.id);
        boolean visibleTile=(parallel&&parallelTile(w)>=0)
                ||(hyper&&isHyperWindowOnScreen(w.windowId))
                ||(openCanvasActive&&openCanvasSlot(w)>=0)
                ||(oneStep&&(oneStepVideo.owns(w.id)||slot>=1&&slot<=oneStepController.sideSlotCount()));
        WorkspaceCard card=slots.card(w.id);
        boolean keepCardActive=card!=null?railActivity.isCardKeptActive(card.id):railActivity.keepActive();
        return RailLazyLoadPolicy.shouldAutoLoad(
                primaryCard,alreadyOpened,w.launchAuthorized,pendingSelected,nonStageTiled,visibleTile,keepCardActive);
    }
    private void ensureWindowLoading(AppWindow w,boolean prioritize){
        ensureWindowLoading(w,prioritize,false);
    }
    private void ensureWindowLoading(AppWindow w,boolean prioritize,boolean explicitUserRetry){
        if(ending||w==null||w.removed||w.closing)return;
        if(!w.available){
            w.failed=true;w.ready=false;w.launchAuthorized=false;
            w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(false,false));
            failWindowSelection(w,false);syncRailActivity();
            return;
        }
        w.launchAuthorized=true;
        if(w.ready||service==null)return;
        if(w.failed){
            retryWindow(w,prioritize,explicitUserRetry);
            return;
        }
        if(w.load==null&&w.activeSurface!=null){
            w.load=new LoadRequest(w,w.activeSurface);
            loads.add(w.load);
            w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(true,true));
        }
        if(w.load!=null&&prioritize)loads.prioritize(w.load);
        scheduleLoads();
    }
    private void ensureCardLoading(AppWindow target,boolean prioritize){
        ensureCardLoading(target,prioritize,false);
    }
    private void ensureCardLoading(AppWindow target,boolean prioritize,boolean explicitUserRetry){
        if(target==null)return;
        // Prioritization prepends. Queue siblings in reverse order and promote the target last.
        List<AppWindow> members=cardMembers(target);
        if(!prioritize)ensureWindowLoading(target,false,explicitUserRetry);
        for(int i=0;i<members.size();i++){
            AppWindow member=members.get(prioritize?members.size()-1-i:i);
            if(member!=target)ensureWindowLoading(member,prioritize,explicitUserRetry);
        }
        if(prioritize)ensureWindowLoading(target,true,explicitUserRetry);
    }
    private void ensurePrimaryCardLoading(){
        AppWindow p=primary();
        if(p!=null)ensureCardLoading(p,true);
    }
    private void enqueueDeferredWindows(){enqueueDeferredWindows(false);}
    private void enqueueDeferredWindows(boolean unopenedOnly){
        if(ending||switchingDefinition||service==null)return;
        for(AppWindow w:windows){
            if(unopenedOnly&&(w.failed||w.requested))continue;
            if(!w.ready&&!w.removed&&!w.closing&&w.load==null&&shouldAutoLoad(w)){
                ensureWindowLoading(w,slots.primaryCard(w.id));
            }
        }
    }
    private void scheduleLoads(){
        main.removeCallbacks(loadTick);
        if(ending||switchingDefinition||stopped||stageSurfaceResumePending||stageReclaimPending||stageReclaimRunning||!loads.busy())return;
        long delay=loads.nextDelayMs(android.os.SystemClock.uptimeMillis());
        if(delay<0)return;
        if(delay==0&&(paused||resizing||externalPicker||(activeDialog!=null&&activeDialog.isShowing())))return;
        main.postDelayed(loadTick,delay);
    }
    private void advanceLoads(){
        if(ending||switchingDefinition||stopped||stageSurfaceResumePending||stageReclaimPending||stageReclaimRunning)return;long now=android.os.SystemClock.uptimeMillis();LoadRequest expired=loads.expire(now);
        if(expired!=null){
            if(expired.window.load==expired)expired.window.load=null;
            if(!expired.window.removed&&expired.window.frames==0){
                if(oneStepReplacement!=null&&oneStepReplacement.incoming==expired.window.id)cancelOneStepReplacement();
                if(selection.needsFirstFrame(expired.window.id)){
                    selection.cancel(expired.window.id);
                    notice("应用暂未显示，已保留原窗口");
                    focusCurrent();syncRailActivity();
                }
                discardExitFrame(expired.window);
                expired.window.frameTimedOut=true;
                expired.window.cover.showStatus("画面未响应 · 点按重试");
                android.util.Log.w("WorkbenchLoad","FRAME_TIMEOUT "+expired.window.component);
                recoverFirstFrame(expired);
            }
        }
        if(!paused&&!resizing&&!externalPicker&&(activeDialog==null||!activeDialog.isShowing())){
            LoadRequest next=loads.next(now);if(next!=null)next.start();
        }
        scheduleLoads();
    }
    private void retryUnresponsiveWindow(AppWindow w){
        w.frameTimedOut=false;
        w.resetWakeState();
        w.wakeCoverShown=false;
        w.failed=true;
        w.ready=false;
        retryWindow(w,true,true);
    }
    private void recoverFirstFrame(LoadRequest request) {
        if (request == null || request.window.activeSurface != request.texture) return;
        recoverWindowFrame(request.window, true);
    }
    private void recoverWindowFrame(AppWindow window, boolean requireZeroFrames) {
        if (ending || window == null || window.removed || window.closing || !window.ready
                || window.display <= 0 || window.bufferEdge != 0 || paused || stopped || externalPicker
                || (activeDialog != null && activeDialog.isShowing()) || service == null) return;
        if (requireZeroFrames && window.frames > 0) return;
        IWorkbenchService remote = service;
        int display = window.display;
        worker.execute(() -> {
            try {
                if (remote.recoverLiveWindowFrame(display, session)) main.post(this::focusCurrent);
            } catch (RemoteException | RuntimeException failure) {
                android.util.Log.w("WorkbenchLoad", "Unable to recover the window frame", failure);
            }
        });
    }

    private static boolean hasRemainingStylusPointer(MotionEvent event,int action){
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)return false;
        int skipIndex=action==MotionEvent.ACTION_POINTER_UP?event.getActionIndex():-1;
        int count=event.getPointerCount();
        int source=event.getSource();
        for(int i=0;i<count;i++){
            if(i==skipIndex)continue;
            if(StylusInputPolicy.isStylusPointer(event.getToolType(i),source))return true;
        }
        return false;
    }
    private boolean handleTouch(AppWindow w,MotionEvent event){
        int action=event.getActionMasked();
        boolean down=action==MotionEvent.ACTION_DOWN;
        long eventTime=event.getEventTime();
        boolean penRemains=hasRemainingStylusPointer(event,action);
        // A split POINTER_DOWN may become a local DOWN in a different pane.
        if(down&&!penRemains&&stylusGuard.ownedByOther(w.id,eventTime))return true;
        if(down){portraitHint.hide();w.portraitInputGeneration++;w.portraitSourceValid=false;}
        if(ending||w.closing||w.removed){if(w.touching)w.cancelTouch();return false;}
        boolean parallel=parallelMode();
        boolean hyper=hyperMode();
        boolean openCanvasActive=openCanvasMode();
        if(w.returningToSystem||w.returnAfterOpen)return true;
        if(desktopMode()&&!desktop.visible(w.windowId)){if(w.touching)w.cancelTouch();return false;}
        // Side-card gestures belong to the workspace, even when the app surface needs recovery.
        if(!floatingControlsMode()&&!slots.primaryCard(w.id)&&!oneStepVideo.owns(w.id)){if(w.touching)w.cancelTouch();return !railHidden()&&handleRailTouch(w,event);}
        if(openCanvasActive){
            if(openCanvas.isOverview()||(openCanvasOverlay!=null&&openCanvasOverlay.isPickingSlot())){
                if(w.touching)w.cancelTouch();
                return false;
            }
            int slot=openCanvasSlot(w);
            if(slot<0){if(w.touching)w.cancelTouch();return false;}
            if(canvasController.handlesPeek(slot,down)){
                if(w.touching)w.cancelTouch();
                if(down&&resizing)return true;
                return canvasController.handlePeek(slot,event);
            }
        }
        if(stageSurfaceBlocksInput(w)){
            if(w.touching)w.cancelTouch();
            if(down)retryStageWindow(w,false,null,-1);
            return true;
        }
        if(parallel&&(parallelTile(w)<0||parallelResizeAxis!=null)){if(w.touching)w.cancelTouch();return false;}
        if(spatialMode()&&(!spatial.isVisible(w.windowId)||spatial.preview())){
            if(w.touching)w.cancelTouch();
            return false;
        }
        if(hyper&&(dockDragging||hyperLift.active()||ribbon.dragging()||!isHyperWindowOnScreen(w.windowId))){if(w.touching)w.cancelTouch();return false;}
        if(hyper&&hyperSession.expandedForInput()&&!w.windowId.equals(hyperSession.focusedWindowId())){
            // A tap on the exposed neighbour restores the split, never click through the peek.
            if(down&&!resizing&&!animating&&!canvasSettling())restoreTemporaryLayout();
            return true;
        }
        // Keep the rest of the stage interactive while another window changes its canvas.
        if(w.inputResize!=null||w.desktopRebinding||w.fullscreenPreview!=null||w.resizeVeilUpdate!=null
                ||hyper&&resizeVeil.covering(w.id)){
            if(w.touching)w.cancelTouch();
            return true;
        }
        if(w.frameTimedOut||w.wakeGate.retryOffered()){
            if(w.touching)w.cancelTouch();
            if(down)retryUnresponsiveWindow(w);
            return true;
        }
        if(w.wakeBlocksInput()){
            if(w.touching)w.cancelTouch();
            return true;
        }
        if(w.ready&&railNeedsResume(w)){
            if(w.touching)w.cancelTouch();
            if(down){
                if(floatingControlsMode()){railActivityFailed=false;syncRailActivity();}
                else resumeRailCard(w,this::focusCurrent,null,w,false);
            }
            return true;
        }
        boolean switched=false;
        boolean stageSwitch=false;
        if(down){
            if(desktopMode()){
                if(!w.ready){select(w);return true;}
                if(desktop.front()!=desktop.get(w.windowId)||slots.primary()!=w.id){
                    switched=true;
                    focusDesktop(w);
                    // Content taps switch windows without rebuilding the Dock.
                    desktopController.syncTaskbar();
                    drawDesktopWindows();
                    main.post(this::saveState);
                }
            }else if(spatialMode()){
                if(!w.ready){select(w);return true;}
                if(board.enterApp()||!w.windowId.equals(spatial.focusedId())||slots.primary()!=w.id){
                    switched=true;
                    focusSpatial(w);
                    drawSpatialWindows();
                    main.post(this::saveState);
                }
            }else if(parallel){
                cancelParallelSelection();
                if(!w.ready){if(w.touching)w.cancelTouch();select(w);return true;}
                selection.clear();
                if(parallelFocus!=w){
                    switched=true;
                    focusParallelWindow(w,false);
                    applyParallelFrame();
                }
            }else if(hyper){
                if(!w.ready){if(w.touching)w.cancelTouch();ensureWindowLoading(w,true);focusHyperWindow(w,true);return true;}
                selection.clear();
                HyperRibbonSession.LayoutSnapshot snap=ribbon.layout(false);
                boolean peeking=snap.isPartiallyOffScreen(w.windowId);
                if(peeking){
                    focusHyperWindow(w,true);
                    arrange(true);
                    enqueueDeferredWindows();
                    resizeHyperRebalancedWindows();
                    focusCurrent();refreshDock();syncRailActivity();
                    return true;
                }
                if(!w.windowId.equals(hyperSession.focusedWindowId())){
                    switched=true;
                    AppWindow previous=byWindowId(hyperSession.focusedWindowId());
                    boolean switchingEditor=hyperKeyboardVisible(previous);
                    focusHyperWindow(w,false);
                    updateHandleActions();
                    applyHyperFrame();
                    main.post(this::saveState);
                }
            }else if(openCanvasActive){
                if(!w.ready){if(w.touching)w.cancelTouch();select(w);return true;}
                selection.clear();
                int slot=openCanvasSlot(w);
                boolean slotChanged=slot>=0&&openCanvas.focusSlot(slot);
                if(openCanvasFocus!=w||slotChanged){
                    switched=true;
                    focusOpenCanvasWindow(w);
                    if(slotChanged)arrange(true);
                    else applyOpenCanvasFrame();
                    refreshDock();
                    main.post(this::saveState);
                }
            }else if(oneStepVideo.owns(w.id)){
                if(!oneStepVideo.focused()){
                    keyboard.release(service,session);
                    oneStepVideo.focus(true);
                    syncFocusedScreenOn();
                    switched=true;
                }
            }else if(slots.primary()!=w.id){
                oneStepVideo.focus(false);
                selection.clear();
                cancelOneStepReplacement();
                switched=true;
                stageSwitch=true;
                keyboard.release(service,session);slots.select(w.id);
                syncFocusedScreenOn();
                draft.options(draft.snapshot().options.remember(w.component));
                // arrange already updates the title. Keep geometry and input mapping synchronous.
                arrange(false);
            }else if(oneStepVideo.focused()){
                keyboard.release(service,session);
                oneStepVideo.focus(false);
                syncFocusedScreenOn();
                switched=true;
            }
            // Touches delivered via the non-focusable HostTouchLayer do not steal focus to display 0,
            // avoiding the per-touch focusTopTask + syncInputTransactions stall. Direct host
            // touches and target switches still require a focus request ahead of DOWN.
            // Only reuse an acknowledged, still-current phone-proxy focus. A native
            // monitor press can focus Presentation even without changing the root task.
            boolean proxied=touchLayer!=null&&touchLayer.isDispatching();
            boolean keep=proxied&&(!externalStageActive()
                    ||focusGate.canKeepFocus(w.display,true,hasWindowFocus()));
            if(!keep||switched||focusGate.shouldRequestFocusOnTouch(w.display)){
                focusCurrent();
            }
        }
        if(!w.ready){
            if(stageSwitch){saveState();refreshDock();}
            if(w.touching)w.cancelTouch();
            if(down&&(w.failed||(w.load==null&&!w.retrying)))select(w);
            return true;
        }
        if(w.slice!=null&&action!=MotionEvent.ACTION_CANCEL){
            for(int i=0;i<event.getPointerCount();i++)if(!w.slice.contains(event.getX(i),event.getY(i))){
                w.cancelTouch();
                return true;
            }
        }
        if(down){
            requestUnbufferedTouch(w,event);
            w.cancelTouch();w.touching=true;
            if(desktopMode()&&ExternalPointerTarget.isMouse(event))desktopMouse.down(w,w.display,event);
            touchForwardedDown=true;
        }
        if(!w.touching)return true;
        if(penRemains)stylusGuard.pen(w.id,event.getDeviceId(),event.getDownTime(),eventTime);
        else if(action==MotionEvent.ACTION_POINTER_UP)stylusGuard.finish(w.id);
        if(action==MotionEvent.ACTION_CANCEL&&w.lastTouch!=null){
            // ViewGroup may deliver ACTION_CANCEL without re-applying child inverse matrix;
            // cancel using the last verified app-local snapshot to avoid physical-screen jumps.
            w.cancelTouch();
            adaptFullscreenPrimary();
            return true;
        }
        MotionEvent mapped=w.cropApplied?obtainUncroppedMotionEvent(w,event):normalizedMouseCopy(event);
        MotionEvent toForward=mapped!=null?mapped:event;
        try{
            if(w.supportsPlayerBrightness){
                if(down)playerBrightness.down(w.display,toForward.getX(),toForward.getY(),w.canvasWidth);
                else if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_CANCEL)
                    playerBrightness.cancel(w.display);
                else if(action==MotionEvent.ACTION_MOVE)
                    playerBrightness.move(w.display,toForward.getX(),toForward.getY(),touchSlop,eventTime);
            }
            if(down){
                if(recoverPhoneIme&&externalStageActive()&&externalPresenter!=null
                        &&externalPresenter.canRecoverPhoneIme()){
                    w.touchDownX=toForward.getX();
                    w.touchDownY=toForward.getY();
                    w.touchDownElapsedMs=SystemClock.elapsedRealtime();
                    w.touchDownWallMs=System.currentTimeMillis();
                    w.touchMovedBeyondSlop=!LiveFocusPolicy.ImeHandoff.isSupportedPointer(
                            event.getPointerCount(),event.getToolType(0),event.getButtonState());
                }else{
                    w.touchDownElapsedMs=0;
                    w.touchDownWallMs=0;
                    w.touchMovedBeyondSlop=true;
                }
            }else if(w.touchDownElapsedMs>0){
                if(action==MotionEvent.ACTION_POINTER_DOWN||event.getPointerCount()>1){
                    w.touchMovedBeyondSlop=true;
                }else if((action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP)&&!w.touchMovedBeyondSlop){
                    float dx=toForward.getX()-w.touchDownX,dy=toForward.getY()-w.touchDownY;
                    if(dx*dx+dy*dy>(float)touchSlop*touchSlop)w.touchMovedBeyondSlop=true;
                }
            }
            forwardVerified(w,toForward);
            if(hyperMode()&&(down&&w.ribbonScroll||action==MotionEvent.ACTION_MOVE&&!w.ribbonScroll)){
                w.ribbonScroll=!down;
                if(w.mirror!=null)w.mirror.syncBacking();
            }
            if(transferController!=null){
                if(down&&event.getPointerCount()==1&&!(desktopMode()&&ExternalPointerTarget.isMouse(event))){
                    boolean local=!externalStageActive();
                    if(local&&scene!=null)scene.getLocationOnScreen(transferSceneLoc);
                    float sx=windowTouchSceneX(w,event),sy=windowTouchSceneY(w,event);
                    transferController.onWindowTouchDown(w.display,w.windowId,w.packageName,sx,sy,
                            Math.round(toForward.getX()),Math.round(toForward.getY()),event,local,scrollLink.contains(w),w.preserveSingleHold);
                }else if(action==MotionEvent.ACTION_MOVE){
                    if(event.getPointerCount()>1)transferController.onWindowTouchEnd();
                    else transferController.onWindowTouchMove(windowTouchSceneX(w,event),windowTouchSceneY(w,event));
                }else if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                    transferController.onWindowTouchEnd();
                }
            }
            // Keep the focus RPC and DOWN adjacent. The Dock and draft do not affect hit testing.
            if(stageSwitch||(switched&&parallel)){
                if(parallel)main.post(this::saveState);else saveState();
                refreshDock();
            }
            if(down&&!inputGuideShown&&!inputStatusVerified){
                main.removeCallbacks(checkInputStatusTask);
                main.postDelayed(checkInputStatusTask,120);
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                boolean imeTap=recoverPhoneIme&&action==MotionEvent.ACTION_UP&&!w.touchMovedBeyondSlop
                        &&w.touchDownElapsedMs>0&&(event.getFlags()&MotionEvent.FLAG_CANCELED)==0
                        &&eventTime-event.getDownTime()<=ViewConfiguration.getLongPressTimeout()
                        &&canRecoverPhoneIme(w);
                boolean wantHideProbe=imeTap&&phoneImeVisible()&&(imeLayer==null||!imeLayer.hidePending());
                long tapElapsed=w.touchDownElapsedMs,tapWall=w.touchDownWallMs;
                w.finishTouch();
                adaptFullscreenPrimary();
                if(action==MotionEvent.ACTION_UP){
                    long now=SystemClock.uptimeMillis();
                    lastTouchUpAt=now;
                    activityProbe.markActive(now);
                    if(imeTap)phoneImeTap=new PhoneImeTap(w,w.display,w.portraitInputGeneration,
                            dialogNavGeneration,imeRouteGeneration,now,tapElapsed,tapWall,false,wantHideProbe);
                    scheduleImeProbe(w,imeTap?phoneImeTap.delay():220);
                }
            }else{
                if(action!=MotionEvent.ACTION_MOVE||w.lastTouch==null||eventTime-w.lastTouchSnapshotAt>=32L){
                    if(w.lastTouch!=null)w.lastTouch.recycle();
                    w.lastTouch=MotionEvent.obtainNoHistory(toForward);
                    w.lastTouchSnapshotAt=eventTime;
                }
            }
        }finally{
            if(mapped!=null)mapped.recycle();
        }
        return true;
    }
    private void requestUnbufferedTouch(AppWindow w,MotionEvent event){
        if(touchLayer!=null&&touchLayer.isDispatching())touchLayer.requestUnbufferedDispatch(event);
        else w.requestUnbufferedDispatch(event);
    }
    private MotionEvent obtainUncroppedMotionEvent(AppWindow w,MotionEvent event){
        return canvasMotion.obtain(event,w.inverseCropMatrix,w.canvasWidth,w.canvasHeight);
    }
    private static MotionEvent obtainCancelEvent(MotionEvent snapshot){
        if(snapshot==null)return null;
        int action=snapshot.getActionMasked();
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)return null;
        // Preserve the native down time, including sub-millisecond precision, when the
        // snapshot already contains exactly the pointers that are still touching.
        if(action!=MotionEvent.ACTION_POINTER_UP){
            MotionEvent cancel=MotionEvent.obtainNoHistory(snapshot);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            return cancel;
        }
        int[] indices=LiveTouchTracker.cancelIndicesForSnapshot(
                action,snapshot.getPointerCount(),snapshot.getActionIndex());
        if(indices.length==0)return null;
        MotionEvent.PointerProperties[] props=new MotionEvent.PointerProperties[indices.length];
        MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[indices.length];
        for(int i=0;i<indices.length;i++){
            MotionEvent.PointerProperties p=new MotionEvent.PointerProperties();
            MotionEvent.PointerCoords c=new MotionEvent.PointerCoords();
            snapshot.getPointerProperties(indices[i],p);
            snapshot.getPointerCoords(indices[i],c);
            props[i]=p;
            coords[i]=c;
        }
        long downTime=LiveTouchTracker.rebuiltCancelDownTime(snapshot.getDownTime());
        return MotionEvent.obtain(downTime,Math.max(downTime,snapshot.getEventTime()),MotionEvent.ACTION_CANCEL,
                indices.length,props,coords,snapshot.getMetaState(),snapshot.getButtonState(),
                snapshot.getXPrecision(),snapshot.getYPrecision(),snapshot.getDeviceId(),
                snapshot.getEdgeFlags(),snapshot.getSource(),snapshot.getFlags());
    }
    private void forwardVerified(AppWindow w,MotionEvent event){
        try{if(service!=null&&w.display>=0)w.touchSender.send(service,w.display,event,session);}
        catch(Exception e){focusGate.invalidate();notice("输入连接中断");}
    }
    private boolean railActivityFailed;
    private boolean individualActivityMode(){return hyperMode()||spatialMode()||desktopMode();}
    private boolean railPrimary(AppWindow w){
        if(oneStepVideo.owns(w.id))return true;
        if(desktopMode())return desktop.visible(w.windowId);
        if(spatialMode())return spatial.active(w.windowId);
        return hyperMode()?isHyperWindowOnScreen(w.windowId):slots.primaryCard(w.id);
    }
    private RailActivityPolicy.Card railCard(AppWindow w){
        WorkspaceCard card=w==null?null:slots.card(w.id);if(card==null)return null;
        if(individualActivityMode()){
            boolean ready=w.ready&&!w.removed&&!w.closing&&w.display>0;
            boolean pauseReady=ready&&w.requestedCanvas==null&&!w.wakeGate.pending()&&w.pauseFrameGate.pauseReady(w.frames);
            int[] displays=w.display>0?new int[]{w.display}:new int[0];
            int[] readyDisplays=ready?displays:new int[0];
            return new RailActivityPolicy.Card(w.windowId,railPrimary(w),ready,pauseReady,displays,readyDisplays);
        }
        List<AppWindow> members=cardMembers(w);
        int[] displays=new int[members.size()];
        int[] readyDisplays=new int[members.size()];
        int count=0,readyCount=0;
        boolean ready=true,pauseReady=true;
        for(AppWindow member:members){
            boolean memberReady=member.ready&&!member.removed&&!member.closing&&member.display>0;
            ready&=memberReady;
            pauseReady&=member.railCanvasReady()&&!member.wakeGate.pending()&&member.pauseFrameGate.pauseReady(member.frames);
            if(member.display>0)displays[count++]=member.display;
            if(memberReady)readyDisplays[readyCount++]=member.display;
        }
        boolean cardReady=ready&&count==members.size();
        return new RailActivityPolicy.Card(card.id,slots.primaryCard(w.id)||oneStepVideo.owns(w.id),cardReady,cardReady&&pauseReady,
                java.util.Arrays.copyOf(displays,count),java.util.Arrays.copyOf(readyDisplays,readyCount));
    }
    private boolean railNeedsResume(AppWindow w){
        if(!railActivity.hasInactive())return false;
        if(individualActivityMode())return w!=null&&w.ready&&railActivity.inactive(w.display);
        WorkspaceCard card=w==null?null:slots.card(w.id);if(card==null)return false;
        if(card.apps.size()<=1)return w.ready&&railActivity.inactive(w.display);
        for(AppWindow member:windows)if(slots.card(member.id)==card&&member.ready&&railActivity.inactive(member.display))return true;
        return false;
    }
    private List<RailActivityPolicy.Card> railCards(){
        List<RailActivityPolicy.Card> result=new ArrayList<>();
        if(individualActivityMode()){
            for(AppWindow w:windows){
                RailActivityPolicy.Card card=railCard(w);
                if(card!=null)result.add(card);
            }
            return result;
        }
        for(int i=0;i<slots.size();i++)for(AppWindow w:windows)if(slots.slotOf(w.id)==i&&slots.representative(w.id)==w.id){RailActivityPolicy.Card card=railCard(w);if(card!=null)result.add(card);}
        return result;
    }
    private boolean railActivitySettled(){
        return started&&!ending&&!paused&&!stopped&&!externalPicker&&!restoring&&!animating&&lastFrameNanos==0&&!resizing&&!canvasSettling()
                &&!layoutDirty&&!railDragArmed&&!trackingRail&&!dockDragging&&!hyperLift.active()&&!ribbon.moving()&&!canvasController.peekDragging()&&(!spatialMode()||!board.moving())&&!desktop.moving()&&!selection.awaitingOpen()&&!selection.awaitingHandoff()
                &&(transferController==null||!transferController.isActiveOverlay())
                &&(splitPreview==null||splitCommitting&&!splitDivider.dragging())
                &&(railRadialMenu==null||!railRadialMenu.isShowing())
                &&(activeDialog==null||!activeDialog.isShowing());
    }
    private boolean railPresentationBlocked(){
        return paused||stopped||screenOffPaused||ending||switchingDefinition
                ||stageSurfaceResumePending||stageReclaimPending||stageReclaimRunning
                ||screenOffCycle!=null&&screenOffCycle.wakeInFlight();
    }
    private void syncRailActivity(){
        if(screenOnDisplays.length>0)syncKeepScreenOn();
        else if(appliedBrightness!=PlayerBrightness.SYSTEM)syncPlayerBrightness();
        if(railActivityFailed||railActivityCalls!=0||railPresentationBlocked()||service==null||draft==null)return;
        if(floatingControlsMode()&&(!started||externalPicker))return;
        boolean showRailPreview=presentation.showsRailPreview(iconRail(),railHidden());
        boolean pendingRotation=false,deferSidePause=false;
        for(AppWindow w:windows){
            if(w.mirror!=null&&w.mirror.awaitingMove()&&!slots.primaryCard(w.id))return;
            if(w.wakeGate.pending())w.completeWakeIfReady();
            // A card paused in the hidden or icon-only rail has no readable live buffer.
            if(w.activityPaused&&w.railPreview==null&&w.ready&&!w.removed&&!w.closing
                    &&showRailPreview&&!railPrimary(w)&&railActivity.isPaused(w.display))w.retainRailFrame(null);
            if(w.railPreview!=null||w.railPreviewGate.waiting()){
                if(w.railPreviewGate.held()&&!railActivity.inactive(w.display)
                        &&(isWindowKeptActive(w)||railPrimary(w)))
                    w.awaitRailFrame(w.railPreviewGate.threshold());
                else w.revealRailFrame();
            }
            if(w.railRotationPending&&!w.activityPaused)pendingRotation=true;
            if(w.railPreviewGate.deferSidePause()&&railPrimary(w))deferSidePause=true;
        }
        boolean settled=!deferSidePause&&railActivitySettled();
        RailActivityPolicy.Request request=railActivity.sync(railCards(),settled);
        if(request==null){
            if(pendingRotation&&settled&&showRailPreview&&!presentation.workspaceFullscreen()
                    &&!fullscreenMotion.active()&&!applyingFullscreenLayout)fitResumedRail();
            return;
        }
        if((spatialMode()||hyperMode())&&!request.active()){
            AppWindow w=byWindowId(request.cardId);
            if(w!=null&&w.activeSurface!=null&&w.railPreview==null&&w.secureWindow.kind()==SecureWindowPolicy.KIND_NONE){
                captureOffscreenPreview(w,request);
                return;
            }
        }
        if(!request.active()&&showRailPreview&&prepareRailPause(request))return;
        Runnable afterFocus=(request.active()||desktopMode())?()->{if(!resumeLoadedSelection(null))focusCurrent();}:null;
        enqueueRailActivity(request,afterFocus,desktopMode()?this::focusCurrent:null,null,null,false);
    }
    // A rotation during pause or fullscreen is applied only on a live,
    // normal rail, with current geometry rather than captured dimensions.
    private void fitResumedRail(){
        for(AppWindow w:windows)if(w.directRotation.blocksSideRailFit(
                w.requestedCanvas,w.canvasCommits.fitted(w.requestedCanvas),
                w.canvasCommits.interactionDeferred(),slots.primaryCard(w.id)))return;
        List<AppWindow> rotated=null;
        for(AppWindow w:windows)if(w.railRotationPending&&w.canvasStale&&canFitRotatedRail(w)){
            if(rotated==null)rotated=new ArrayList<>();
            rotated.add(w);
        }
        if(rotated!=null)resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),
                true,false,false,rotated,true);
    }
    private boolean canFitRotatedRail(AppWindow w){
        if(!w.ready||w.removed||w.closing||w.display<=0||w.activeSurface==null
                ||w.requestedCanvas!=null||w.bufferEdge!=0||w.returningToSystem||w.returnAfterOpen
                ||stylePreviewing||presentation.stageEnlarged()||slots.primaryCard(w.id))return false;
        WorkspaceCard card=slots.card(w.id);
        return card!=null&&WindowCanvasPolicy.fitRotatedRail(workspaceMode(),externalStageActive(),
                presentation.workspaceFullscreen(),card.apps.size(),
                (railActivity.keepActive()||railActivity.hasCardPinnedActive(card.id))&&railActivity.isCardKeptActive(card.id),
                w.activityPaused||railActivity.inactive(w.display));
    }
    // Keep the usual single-window pause synchronous when the last frame is available.
    // On a failed read, keep the whole card live until the copies finish or time out.
    private boolean prepareRailPause(RailActivityPolicy.Request pause){
        if(pause.singleDisplay()>0){
            AppWindow w=windowForDisplay(pause.singleDisplay());
            if(w==null||w.activityPaused)return false;
            boolean retry=w.retryDetachedFrame==w.canvasRevision;
            w.retryDetachedFrame=-1;
            RailFramePreview frame=retry?null:w.captureRailFrame();
            if(w.checkDetachedFrame==w.canvasRevision){
                w.checkDetachedFrame=-1;
                // A slow task can still be letterboxed by WM. Retry once via the existing
                // asynchronous copy, never loop on a genuinely dark video or static app.
                if(frame!=null&&frame.hasTransitionBars()&&!SecureWindowPolicy.isProtected(w.secureWindow.kind())){
                    w.retryDetachedFrame=w.canvasRevision;
                    w.waitForDetachedFrame();
                    railActivity.cancelUndispatchedPause(pause);
                    return true;
                }
            }
            if(frame!=null||w.activeSurface==null||SecureWindowPolicy.isProtected(w.secureWindow.kind())){
                w.retainRailFrame(frame);
                return false;
            }
            new RailPauseRetry(pause,pause.displays(),new RailFramePreview[1]).copy(w,0);
            return true;
        }
        int[] displays=pause.displays();
        RailFramePreview[] frames=new RailFramePreview[displays.length];
        RailPauseRetry retry=null;
        for(int i=0;i<displays.length;i++){
            AppWindow w=windowForDisplay(displays[i]);
            if(w==null||w.activityPaused)continue;
            frames[i]=w.captureRailFrame();
            if(frames[i]==null&&w.activeSurface!=null&&!SecureWindowPolicy.isProtected(w.secureWindow.kind())){
                if(retry==null)retry=new RailPauseRetry(pause,displays,frames);
                retry.copy(w,i);
            }
        }
        if(retry!=null)return true;
        retainRailFrames(displays,frames);
        return false;
    }
    private void retainRailFrames(int[] displays,RailFramePreview[] frames){
        for(int i=0;i<displays.length;i++){
            AppWindow w=windowForDisplay(displays[i]);
            if(w!=null&&!w.activityPaused)w.retainRailFrame(frames[i]);
        }
    }
    private final class RailPauseRetry implements Runnable {
        final RailActivityPolicy.Request pause;
        final int[] displays;
        final RailFramePreview[] frames;
        final RailActivityPolicy.CopyGate copies=new RailActivityPolicy.CopyGate();
        final WorkspaceMode mode=workspaceMode();
        final AppWindow[] members;
        final SurfaceTexture[] surfaces;
        final int[] revisions;
        final long[] previewTickets;
        RailPauseRetry(RailActivityPolicy.Request pause,int[] displays,RailFramePreview[] frames){
            this.pause=pause;this.displays=displays;this.frames=frames;
            members=new AppWindow[displays.length];
            surfaces=new SurfaceTexture[displays.length];
            revisions=new int[displays.length];
            previewTickets=new long[displays.length];
            for(int i=0;i<displays.length;i++){
                AppWindow w=members[i]=windowForDisplay(displays[i]);
                if(w!=null){
                    surfaces[i]=w.activeSurface;
                    revisions[i]=w.canvasRevision;
                    previewTickets[i]=w.secureWindow.previewTicket();
                }
            }
            railActivityCalls++;
            main.postDelayed(this,RailActivityPolicy.CopyGate.TIMEOUT_MS);
        }
        void copy(AppWindow w,int i){
            int width=w.canvasWidth,height=w.canvasHeight;
            SecureWindowPolicy.Tracker protection=w.secureWindow;
            copies.add();
            worker.execute(()->{
                if(copies.finished())return;
                if(!protection.permitsPreview(previewTickets[i])){
                    main.post(this::copyFinished);
                    return;
                }
                StageFrameCopy.copy(surfaces[i],width,height,RailFramePreview.MAX_BUFFER_EDGE,main,image->{
                    if(image!=null){
                        if(!copies.finished()&&current(w,i)&&protection.permitsPreview(previewTickets[i])
                                &&RailFramePreview.hasRibbonContent(image.getWidth(),image.getHeight(),image::getPixel)){
                            frames[i]=RailFramePreview.bufferFrame(w.texture,image,width,height);
                        }else image.recycle();
                    }
                    copyFinished();
                });
            });
        }
        private void copyFinished(){
            if(copies.received())run();
        }
        boolean current(AppWindow w,int i){
            return w!=null&&w.ready&&!w.removed&&!w.closing&&w.display==displays[i]
                    &&w.activeSurface==surfaces[i]&&w.canvasRevision==revisions[i]&&w.railCanvasReady()
                    &&!railPrimary(w)&&railActivity.pendingPause(pause,displays[i]);
        }
        @Override public void run(){
            if(!copies.finish())return;
            main.removeCallbacks(this);
            railActivityCalls--;
            boolean valid=service!=null&&mode==workspaceMode()&&!railPresentationBlocked()&&railActivitySettled();
            for(int i=0;valid&&i<members.length;i++)valid=current(members[i],i);
            if(!valid){
                railActivity.cancelUndispatchedPause(pause);
                if(screenOffPaused)reconcileScreenOffDisplays();
                syncRailActivity();
                return;
            }
            // A sibling can still be waiting after this member delivered its frame.
            for(int i=0;i<members.length;i++){
                if(!members[i].secureWindow.permitsPreview(previewTickets[i]))frames[i]=null;
            }
            retainRailFrames(displays,frames);
            enqueueRailActivity(pause,null,null);
        }
    }
    private void captureOffscreenPreview(AppWindow w,RailActivityPolicy.Request request){
        WorkspaceMode mode=workspaceMode();
        boolean hyper=mode==WorkspaceMode.WORKBENCH_WINDOWS;
        int maxEdge=hyper?RailFramePreview.MAX_BUFFER_EDGE:960;
        int width=w.canvasWidth,height=w.canvasHeight,display=w.display;
        SurfaceTexture texture=w.activeSurface;
        railActivityCalls++;
        worker.execute(()->StageFrameCopy.copy(texture,width,height,maxEdge,main,image->{
            railActivityCalls--;
            // A reversal, mode change or replacement can overtake the worker. Do not hide
            // the incoming pane or attach a frame from its previous surface in that case.
            if(mode!=workspaceMode()||ending||switchingDefinition||w.removed||w.closing||!w.ready
                    ||w.display!=display||w.activeSurface!=texture||w.canvasWidth!=width||w.canvasHeight!=height
                    ||w.requestedCanvas!=null||railPrimary(w)||!railActivitySettled()
                    ||!railActivity.pendingPause(request,display)){
                if(image!=null)image.recycle();
                railActivity.cancelUndispatchedPause(request);
                syncRailActivity();
                return;
            }
            if(image!=null){
                if(w.railPreview==null&&w.secureWindow.kind()==SecureWindowPolicy.KIND_NONE
                        &&(!hyper||RailFramePreview.hasRibbonContent(image.getWidth(),image.getHeight(),image::getPixel))){
                    w.setRailFrame(RailFramePreview.bufferFrame(w.texture,image,width,height));
                }else image.recycle();
            }
            enqueueRailActivity(request,null,null);
        }));
    }
    private void onWorkspaceModeChanged(WorkspaceMode previous,WorkspaceMode current){
        if(previous==WorkspaceMode.ONE_STEP&&oneStepVideo.active()){
            if(activeDialog instanceof SliceEditor)activeDialog.dismiss();
            clearOneStepVideo();
        }
        // Stage sets visibility directly. Match the new mode's initially closed floating Dock
        // even when the previous reveal target was already false.
        dock.resetReveal();
        dock.setRevealDirection(false,false,false);
        if(previous==WorkspaceMode.WORKBENCH_WINDOWS||current==WorkspaceMode.WORKBENCH_WINDOWS){
            for(AppWindow w:windows)w.cover.setSplitStyle(current==WorkspaceMode.WORKBENCH_WINDOWS);
        }
        if(previous==WorkspaceMode.SPATIAL_CANVAS||current==WorkspaceMode.SPATIAL_CANVAS){
            dismissDockInteraction();
            if(activeDialog!=null&&(activeDialog instanceof SliceEditor||activeDialog==spatialWindowMenu
                    ||activeDialog==stageMenuDialog))activeDialog.dismiss();
            refreshWindowCrops();
        }
        hyperResize.cancel();
        emphasis=null;
        scrollLink.clear();
        TransferRelayHub.invalidate(transferController);
        cancelOneStepReplacement();
        selection.clear();
        parallelSelection=null;
        parallelDropTarget=null;parallelDropSourceId=null;parallelInsertPreviewSlot=-1;
        parallelFocus=null;
        adaptiveScene=false;
        parallelTiles.clear();
        cancelHyperDrag();
        if(previous==WorkspaceMode.WORKBENCH_WINDOWS){
            dismissDockInteraction();
            for(AppWindow w:windows)if(w.hyperDots!=null)w.hyperDots.setVisibility(View.GONE);
            if(hyperDividers!=null)hyperDividers.update(null);
        }
        if(previous==WorkspaceMode.PC_DESKTOP){
            if(desktopWindowMenu!=null)desktopWindowMenu.dismiss();
            externalDesktopFullscreen=false;
        }
        if(previous==WorkspaceMode.OPEN_CANVAS)
            for(AppWindow w:windows){
                w.syncPairPreview(false);
                if(w.railPreview!=null)w.railPreview.endOpenCanvasResize();
            }
        openCanvasFocus=null;
        cancelOpenCanvasPeek();
        resetOpenCanvasEmptyMotion();
        if(openCanvasOverlay!=null)openCanvasOverlay.hide();
        if(current==WorkspaceMode.OPEN_CANVAS&&draft!=null){
            openCanvas.restore(slots.activeCardIds(),draft.snapshot().options.openCanvas);
        }else{
            openCanvas.clear();
            if(activeModeController!=null)activeModeController.syncWindows();
        }
        if(current==WorkspaceMode.PARALLEL){
            if(started&&draft!=null){
                parallelTiles.beginRestore(draft.snapshot().options.parallelVisibleCards,
                        restoredParallelVisibleLimit(draft.snapshot().options.parallelVisibleCards));
                parallelTiles.sync(slots.activeCardIds());
                parallelTiles.finishRestore();
            }
            restoreSceneLayout();
            notice("左开 Dock，右回台前 · 可拖动");
        }else if(current==WorkspaceMode.WORKBENCH_WINDOWS){
            syncHyperSession();
            hyperSession.resetOpeningSplit();
            AppWindow currentWindow=primary();
            if(currentWindow!=null&&(hyperSession.size()<=2||hyperSession.snapsToMainWindow())){
                hyperSession.focus(currentWindow.windowId);
                if(hyperSession.snapsToMainWindow()&&scene!=null&&scene.getWidth()>0){
                    hyperSession.scrollToReveal(currentWindow.windowId,scene.getWidth(),hyperViewportHeight(),
                            stageDensity(),presentation.workspaceFullscreen());
                }
            }
            if(previous==WorkspaceMode.STAGE)prepareSplitEntry(currentWindow);
        }else if(current==WorkspaceMode.OPEN_CANVAS){
            AppWindow cur=primary();
            if(cur!=null&&slots.card(cur.id)!=null&&openCanvas.acceptsInput(slots.card(cur.id).id))
                openCanvasFocus=cur;
            notice("全景屏：轻点或拉动露边切换，点 + 添入应用");
        }else if(current==WorkspaceMode.PC_DESKTOP){
            AppWindow chosen=primary();
            if(chosen!=null)desktop.raise(desktopWindow(chosen));
            notice("点开始键打开应用 · 长按打开工作台菜单");
        }else if(current==WorkspaceMode.SPATIAL_CANVAS){
            AppWindow chosen=primary();
            if(chosen!=null)spatial.enter(chosen.windowId);
            notice("轻点窗口顶边三点可拼装，拖动可移动。右上角打开无限屏设置");
        }else if(current==WorkspaceMode.ONE_STEP){
            // Top machined rail & recessed empty slots self-explain without obscuring app bottom bars.
        }
        if(transferController!=null)transferController.setOneStepTheme(current==WorkspaceMode.ONE_STEP);
        keyboard.release(service,session);
        if(transferController!=null)transferController.cancel();
        if(toolbar!=null)toolbar.cancelDrag();
        if(floatingHub!=null)floatingHub.cancelDrag();
        if(capsuleDropOverlay!=null)capsuleDropOverlay.hide();
        uriCommandGeneration++;uriRecents.cancel();
        cancelPresentationTouches();
        railActivityFailed=false;
        railActivity.setWorkspaceMode(current);
        enqueueDeferredWindows();
        focusCurrent();
        syncRailActivity();
        syncHubActionStates();
    }
    private void updateRailPausedVisuals(){
        long nowMs=android.os.SystemClock.uptimeMillis();
        for(AppWindow w:windows){
            boolean pausedNow=railActivity.isPaused(w.display);
            w.activityPaused=pausedNow;
            if(pausedNow)w.pauseEscapeGuard.onPaused(nowMs);
            else w.pauseEscapeGuard.onResumedOrReset();
        }
        syncPlayerBrightness();
        applyFrame();
        if(oneStepMode()&&oneStepController!=null)oneStepController.syncWindows();
        syncTransferCatchers();
    }
    private void reapplyPausedRailWindow(AppWindow w){
        IWorkbenchService remote=service;
        if(remote==null||w==null||w.removed||w.closing||w.display<=0||ending||paused||stopped
                ||railActivityCalls!=0||isWindowKeptActive(w)
                ||railPrimary(w)||!railActivity.isPaused(w.display))return;
        int display=w.display;
        worker.execute(()->{
            try{remote.setLiveWindowsActive(new int[]{display},false,session);}
            catch(Exception ignored){}
        });
    }
    private AppWindow windowForDisplay(int display){
        if(display<=0)return null;
        for(AppWindow w:windows)if(w.display==display)return w;
        return null;
    }
    private static int[] extractEmptyDisplays(Bundle response,int[] requestedDisplays){
        if(response==null||requestedDisplays==null||requestedDisplays.length==0)return new int[0];
        return LiveWindowActivity.resolveEmptyDisplays(
                response.getIntArray("emptyDisplays"),
                response.getIntArray("missingDisplays"),
                response.getString("detail"),
                requestedDisplays);
    }
    private static int[] extractMissingDisplays(Bundle response,int[] requestedDisplays,int[] emptyDisplays){
        if(response==null||requestedDisplays==null||requestedDisplays.length==0)return emptyDisplays==null?new int[0]:emptyDisplays;
        int[] explicit=response.getIntArray("missingDisplays");
        if(explicit==null||explicit.length==0)return emptyDisplays==null?new int[0]:emptyDisplays;
        int[] merged=new int[requestedDisplays.length];
        int count=0;
        if(emptyDisplays!=null)for(int id:emptyDisplays){
            if(id>0&&containsDisplay(requestedDisplays,id)&&!containsDisplayCount(merged,count,id))merged[count++]=id;
        }
        for(int id:explicit){
            if(id>0&&containsDisplay(requestedDisplays,id)&&!containsDisplayCount(merged,count,id))merged[count++]=id;
        }
        return count==merged.length?merged:java.util.Arrays.copyOf(merged,count);
    }
    private static boolean containsDisplayCount(int[] displays,int count,int display){
        for(int i=0;i<count;i++)if(displays[i]==display)return true;
        return false;
    }
    private boolean sameCardWindow(AppWindow a,AppWindow b){
        if(a==null||b==null)return false;
        if(a==b)return true;
        WorkspaceCard card=slots.card(a.id);
        return card!=null&&card==slots.card(b.id);
    }
    private boolean isWindowActivelyWanted(AppWindow w){
        if(w==null||w.removed||w.closing)return false;
        if(railPrimary(w)||desktopMode())return true;
        if(parallelMode()){
            if(parallelTile(w)>=0)return true;
            return parallelSelection!=null&&sameCardWindow(parallelSelection.window(),w);
        }
        if(openCanvasMode())return openCanvasSlot(w)>=0;
        int pendingId=selection.awaitingOpenWindowId();
        if(pendingId==w.id)return true;
        if(pendingId!=-1){
            AppWindow target=byId(pendingId);
            if(sameCardWindow(target,w))return true;
        }
        return false;
    }
    private ParallelSelection preserveParallelSelectionForReopen(List<AppWindow> emptyWindows){
        if(!parallelMode()||parallelSelection==null)return null;
        ParallelSelection selected=parallelSelection;
        AppWindow target=selected.window();
        if(target==null||target.removed||target.closing)return null;
        boolean matches=false;
        for(AppWindow ew:emptyWindows)if(sameCardWindow(target,ew)){matches=true;break;}
        if(!matches)return null;
        Runnable staleAfter=selected.after();
        if(staleAfter!=null){
            parallelSelection=new ParallelSelection(target,selected.placement(),selected.drop(),null);
            TransferPreparation pending=transferPreparation;
            if(pending!=null&&pending.selected==staleAfter){
                pending.onFailed.accept("目标窗口已关闭，正在重新打开");
            }
        }
        return parallelSelection;
    }
    private boolean prepareEmptyWindowForReopen(AppWindow w,int display,boolean quietForget,String status){
        if(w==null||w.removed||w.closing||w.display!=display)return false;
        if(quietForget)railActivity.forgetQuietly(display);
        else railActivity.forget(display);
        w.activityPaused=false;
        w.pauseEscapeGuard.onResumedOrReset();
        w.resetWakeState();
        w.wakeCoverShown=false;
        w.frameTimedOut=false;
        w.clearRailFrame();
        w.deactivateMirror();
        w.emptyReleaseOnly=true;
        w.failed=true;
        w.ready=false;
        WorkbenchNotificationListener.prune(this);
        if(status!=null)w.cover.showStatus(status);
        w.syncTextureOpacity();
        syncDisplayMirror(w);
        return true;
    }
    private void onActivityFailure(RailActivityPolicy.Request request,List<AppWindow> members){
        // Failed wakes still need a deliberate retry. Failed pauses are blocked per display.
        railActivityFailed=request.active();
        if(!railActivity.reportFailure(request))return;
        boolean primaryCard=!members.isEmpty()&&railPrimary(members.get(0));
        showActivityFailure(request.active(),primaryCard);
    }
    private void showActivityFailure(boolean resume,boolean primaryCard){
        if(resume)notice(primaryCard||desktopMode()?"恢复窗口失败，请重试":"恢复侧栏失败，请重试");
        else notice(desktopMode()?"暂停窗口失败，已保留当前画面":"暂停侧栏失败，已保留当前画面");
    }
    private void enqueueRailActivity(RailActivityPolicy.Request request,Runnable resumed,Runnable cancelled){
        enqueueRailActivity(request,resumed,cancelled,null,null,false);
    }
    private void enqueueRailActivity(RailActivityPolicy.Request request,Runnable resumed,Runnable cancelled,
            String recoverWindow,AppWindow requestedTarget,boolean selectOnMissing){
        IWorkbenchService remote=service;
        if(remote==null){boolean current=railActivity.complete(request,false);if(current){railActivityFailed=true;notice(desktopMode()?"恢复窗口失败，请重试":"恢复侧栏失败，请重试");if(cancelled!=null)cancelled.run();}return;}
        int[] displays=request.displays();
        List<AppWindow> members=new ArrayList<>();
        int[] preWakeFrames=new int[displays.length];
        for(int display:displays){
            AppWindow w=windowForDisplay(display);
            if(w!=null){preWakeFrames[members.size()]=w.frames;members.add(w);}
        }
        if(!request.active()&&(spatialMode()||hyperMode())){
            // Both modes use asynchronous copies regardless of the Stage rail style.
            // A rapid re-pause may overtake the previous resume's posted preview removal.
            for(AppWindow w:members){
                w.railPreviewGate.reset();
                w.railPreviewClearPosted=false;
            }
        }
        railActivityCalls++;worker.execute(()->{
            long requestedAt=System.nanoTime();
            Bundle result;
            try{
                result=recoverWindow==null?remote.setLiveWindowsActive(displays,request.active(),session)
                        :remote.recoverPausedLiveWindow(displays[0],recoverWindow,session);
                if(result==null)result=new Bundle();
            }
            catch(Exception error){result=new Bundle();result.putString("detail",error.toString());}
            Bundle response=result;main.post(()->{
                boolean success=response.getBoolean("success");
                int[] emptyDisplays=success?new int[0]:extractEmptyDisplays(response,displays);
                int[] missingDisplays=success?new int[0]:extractMissingDisplays(response,displays,emptyDisplays);
                boolean hasMissing=!success&&missingDisplays.length>0;
                RailActivityPolicy.Completion completion=railActivity.finish(request,success);
                boolean current=completion.current();railActivityCalls--;
                if(ending)return;
                // A successful resume or a rolled-back pause can start producing real frames again.
                boolean mayBeLive=request.active()?success:(!success&&!hasMissing);
                boolean stateChanged=response.getBoolean("stateChanged",true);
                int[] changedDisplays=request.active()&&success?response.getIntArray("changedDisplays"):null;
                if(mayBeLive){
                    for(int i=0;i<members.size();i++){
                        AppWindow w=members.get(i);
                        if(w.removed)continue;
                        boolean displayChanged=changedDisplays!=null?containsDisplay(changedDisplays,w.display):stateChanged;
                        if(request.active()&&!displayChanged){
                            if(w.railPreview!=null&&!w.railPreviewGate.waiting()&&!w.wakeGate.pending())w.clearRailFrame();
                            continue;
                        }
                        int startFrames=i<preWakeFrames.length?preWakeFrames[i]:w.frames;
                        w.beginWakeTransition(requestedAt,startFrames,request.active()&&w.railPreview==null);
                    }
                }else if(!request.active()&&success){
                    for(AppWindow w:members)if(!w.removed)w.resetWakeState();
                }
                if(completion.refreshVisuals())updateRailPausedVisuals();
                if(screenOffPaused){
                    if(mayBeLive)reconcileScreenOffDisplays(displays);
                    else reconcileScreenOffDisplays();
                }
                if(current&&success){
                    if(resumed!=null)resumed.run();
                }else if(current&&!success){
                    String empty=response.getString("emptyWindowId");
                    if(recoverWindow==null&&empty!=null&&request.active()&&members.size()==1&&service==remote
                            &&canRecoverPausedTask(members.get(0),displays[0],request.cardId,empty)){
                        enqueueRailActivity(request,resumed,cancelled,empty,requestedTarget,selectOnMissing);
                        return;
                    }
                    if(hasMissing){
                        android.util.Log.w("WorkbenchScene","RAIL_ACTIVITY_EMPTY active="+request.active()
                                +" empty="+java.util.Arrays.toString(emptyDisplays)
                                +" missing="+java.util.Arrays.toString(missingDisplays)
                                +" detail="+response.getString("detail"));
                        handleEmptyRailDisplays(request,members,emptyDisplays,missingDisplays,true,resumed,cancelled,requestedTarget,selectOnMissing);
                    }else{
                        android.util.Log.w("WorkbenchScene","RAIL_ACTIVITY_FAILED active="+request.active()
                                +" displays="+java.util.Arrays.toString(displays)
                                +" detail="+response.getString("detail"));
                        onActivityFailure(request,members);
                        if(cancelled!=null)cancelled.run();
                    }
                }else if(hasMissing){
                    handleEmptyRailDisplays(request,members,emptyDisplays,missingDisplays,false,resumed,cancelled,requestedTarget,selectOnMissing);
                }else{
                    if(cancelled!=null)cancelled.run();
                    if(recoverWindow!=null&&!paused&&!stopped&&!switchingDefinition)focusCurrent();
                }
                if(desktopMode()&&completion.refreshVisuals()){focusCurrent();saveState();}
                if(railActivityCalls==0)syncRailActivity();
            });
        });
    }
    private void handleEmptyRailDisplays(RailActivityPolicy.Request request,List<AppWindow> members,
            int[] emptyDisplays,int[] missingDisplays,boolean current,Runnable resumed,Runnable cancelled,
            AppWindow requestedTarget,boolean selectOnMissing){
        boolean foreground=!paused&&!stopped&&!ending&&!switchingDefinition&&!screenOffPaused;
        List<AppWindow> emptyWindows=new ArrayList<>();
        String status=current&&request.active()&&foreground?"正在重新打开":"应用已结束 · 点按重新打开";
        // Only displays verified to have zero root tasks may be auto-released non-destructively.
        // Non-empty displays whose topActivity is temporarily absent remain pending for revalidation.
        for(int display:emptyDisplays){
            AppWindow w=windowForDisplay(display);
            if(prepareEmptyWindowForReopen(w,display,!current,status))emptyWindows.add(w);
        }
        if(emptyWindows.isEmpty()){
            if(current){
                onActivityFailure(request,members);
                if(cancelled!=null)cancelled.run();
            }else if(cancelled!=null)cancelled.run();
            return;
        }
        railActivityFailed=false;
        updateRailPausedVisuals();
        if(!request.active()){
            // The pause transaction rejected atomically before hiding any surviving member.
            for(AppWindow member:members){
                if(!member.removed&&!member.closing&&!emptyWindows.contains(member)&&!member.activityPaused){
                    railActivity.resumed(member.display);
                }
            }
            if(cancelled!=null)cancelled.run();
            return;
        }
        boolean hasSurvivingPaused=false;
        for(AppWindow member:members){
            if(!member.removed&&!member.closing&&!emptyWindows.contains(member)&&member.ready&&railActivity.inactive(member.display)){
                hasSurvivingPaused=true;
                break;
            }
        }
        ParallelSelection preservedParallel=preserveParallelSelectionForReopen(emptyWindows);
        if(!current||!foreground){
            // Never discard a still-valid parallelSelection on a stale or backgrounded callback.
            if(preservedParallel==null&&!parallelMode()&&cancelled!=null)cancelled.run();
            if(foreground){
                for(AppWindow ew:emptyWindows){
                    if(ew.failed&&!ew.retrying&&ew.load==null&&isWindowActivelyWanted(ew)){
                        retryWindow(ew,railPrimary(ew)||preservedParallel!=null,false);
                    }
                }
            }
            return;
        }
        boolean explicitUserAction=requestedTarget!=null;
        if(!hasSurvivingPaused){
            if(preservedParallel!=null){
                notice("正在重新打开 "+preservedParallel.window().name);
            }else if(selectOnMissing&&!floatingControlsMode()){
                AppWindow selectionTarget=requestedTarget!=null&&emptyWindows.contains(requestedTarget)
                        ?requestedTarget:emptyWindows.get(0);
                if(selection.reopen(selectionTarget.id))notice("正在重新打开 "+selectionTarget.name);
            }else if(cancelled!=null){
                cancelled.run();
            }
            for(AppWindow ew:emptyWindows){
                if(ew.failed&&!ew.retrying&&ew.load==null&&(selectOnMissing||isWindowActivelyWanted(ew))){
                    retryWindow(ew,railPrimary(ew)||selection.awaitingOpen(ew.id)||selectOnMissing||preservedParallel!=null,explicitUserAction);
                }
            }
            return;
        }
        // Mixed multi-member card: at least one sibling is still alive and paused while another is empty.
        if(preservedParallel!=null){
            notice("正在重新打开 "+preservedParallel.window().name);
        }else if(selectOnMissing&&requestedTarget!=null&&!requestedTarget.removed&&!requestedTarget.closing
                &&!floatingControlsMode()&&!slots.primaryCard(requestedTarget.id)){
            if(selection.reopen(requestedTarget.id))notice("正在重新打开 "+requestedTarget.name);
        }
        if(preservedParallel==null&&(!selectOnMissing||!parallelMode())&&cancelled!=null)cancelled.run();
        for(AppWindow ew:emptyWindows){
            if(ew.failed&&!ew.retrying&&ew.load==null&&(selectOnMissing||isWindowActivelyWanted(ew))){
                retryWindow(ew,true,explicitUserAction);
            }
        }
    }
    // One speculative bitmap per stage. Never wait for a copy or delay the pause transaction.
    private PreparedFrame preparedFrame;
    private final class PreparedFrame implements Runnable {
        final AppWindow window;
        final SurfaceTexture surface;
        final int display,revision,generation,width,height;
        int frames;
        long timestamp;
        PreviewCopy<Surface,Bitmap> job;
        Bitmap bitmap;

        PreparedFrame(AppWindow w){
            window=w;surface=w.activeSurface;display=w.display;
            revision=w.canvasRevision;generation=w.backingProtectionGeneration;
            width=w.canvasWidth;height=w.canvasHeight;
        }
        boolean current(){
            AppWindow w=window;
            return preparedFrame==this&&!paused&&!stopped&&!ending&&!switchingDefinition
                    &&!floatingControlsMode()&&!iconRail()&&!railHidden()&&!slots.primaryCard(w.id)
                    &&w.ready&&!w.removed&&!w.closing&&!w.activityPaused&&!isWindowKeptActive(w)
                    &&w.railPreview==null&&w.requestedCanvas==null&&w.bufferEdge==0&&w.region==null
                    &&w.activeSurface==surface&&w.display==display&&w.canvasRevision==revision
                    &&w.backingProtectionGeneration==generation&&w.lastFrameTimestampNanos==timestamp
                    &&w.frames==frames&&w.canvasWidth==width&&w.canvasHeight==height
                    &&w.texture.getWidth()==width&&w.texture.getHeight()==height
                    &&!SecureWindowPolicy.isProtected(w.secureWindow.kind());
        }
        @Override public void run(){
            frames=window.frames;
            timestamp=window.lastFrameTimestampNanos;
            if(!current()||!animating||!RailFramePreview.stationary(timestamp,System.nanoTime()))return;
            job=RailFramePreview.prepare(surface,width,height,main,icons,image->{
                if(current())bitmap=image;
                else image.recycle();
            });
        }
    }
    private void discardPreparedFrame(AppWindow w){
        if(preparedFrame!=null&&preparedFrame.window==w)discardPreparedFrame();
    }
    private void discardPreparedFrame(){
        PreparedFrame old=preparedFrame;
        if(old==null)return;
        preparedFrame=null;
        if(old.job!=null)old.job.cancel();
        main.removeCallbacks(old);
        if(old.bitmap!=null)old.bitmap.recycle();
    }
    private void prepareOutgoingFrame(AppWindow previous){
        discardPreparedFrame();
        if(paused||stopped||ending||floatingControlsMode()||previous==null||previous.activeSurface==null||previous.frames<=0
                ||!animating||previous.refreshSample.videoClient||previous.bufferEdge!=0||previous.region!=null
                ||iconRail()||railHidden()||slots.primaryCard(previous.id)||isWindowKeptActive(previous))return;
        preparedFrame=new PreparedFrame(previous);
        // Let focus changes settle. Any new frame between the copy and pause invalidates it.
        main.postDelayed(preparedFrame,300);
    }
    private RailFramePreview takePreparedFrame(AppWindow w){
        PreparedFrame copy=preparedFrame;
        if(copy==null||copy.window!=w||copy.bitmap==null||!copy.current())return null;
        Bitmap image=copy.bitmap;
        copy.bitmap=null;
        return RailFramePreview.fromBitmap(w.texture,image,w.canvasWidth,w.canvasHeight);
    }
    private boolean canRecoverPausedTask(AppWindow w,int display,String cardId,String emptyWindow){
        if(!emptyWindow.equals(w.windowId)||w.display!=display||!selection.canRecoverPaused(w.id)
                ||paused||stopped||switchingDefinition||floatingControlsMode()||stageSurfaceBlocksInput(w)
                ||w.removed||w.closing||w.retrying||!w.ready||!w.available||w.activeSurface==null)return false;
        WorkspaceCard card=slots.card(w.id);
        return card!=null&&card.id.equals(cardId)&&cardMembers(w).size()==1;
    }
    private void resumeRailCard(AppWindow w,Runnable resumed,Runnable cancelled){
        resumeRailCard(w,resumed,cancelled,null,false);
    }
    private void resumeRailCard(AppWindow w,Runnable resumed,Runnable cancelled,AppWindow requestedTarget,boolean selectOnMissing){
        railActivityFailed=false;RailActivityPolicy.Request request=railActivity.resume(railCard(w));
        if(request==null)resumed.run();else enqueueRailActivity(request,resumed,cancelled,null,requestedTarget,selectOnMissing);
    }
    // Opening may finish after onPause. Keep the original selection token until foreground
    // presentation is possible, so a cancellation or a newer tap can still supersede it.
    private boolean finishLoadedSelection(AppWindow w,int[] awakened){
        if(w==null||!w.ready||w.removed||w.closing||railPresentationBlocked())return false;
        ParallelSelection selected=parallelSelection;
        if(selected!=null&&parallelMode()){
            AppWindow target=selected.window();
            boolean sameCard=sameCardWindow(target,w);
            if(sameCard&&target!=null&&target.ready&&!target.removed&&!target.closing&&!stageSurfaceBlocksInput(target)){
                if(railNeedsResume(target)){
                    resumeRailCard(target,()->{
                        if(parallelSelection==selected&&parallelMode())commitParallelSelection(selected);
                    },()->{if(parallelSelection==selected)cancelParallelSelection();},target,false);
                }else{
                    commitParallelSelection(selected);
                }
                return true;
            }
            return false;
        }
        int awaitingId=selection.awaitingOpenWindowId();
        if(awaitingId==-1)return false;
        AppWindow target=byId(awaitingId);
        if(target==null||target.removed||target.closing)return false;
        boolean sameCard=target==w||(slots.card(target.id)!=null&&slots.card(target.id)==slots.card(w.id));
        if(!sameCard||!target.ready)return false;
        if(target.frames==0&&target.load!=null&&!target.frameTimedOut&&workspaceMode()==WorkspaceMode.STAGE
                &&slots.slotOf(target.id)>0&&slots.card(target.id)!=null&&slots.card(target.id).apps.size()==1
                &&target.cover.getVisibility()==View.VISIBLE&&target.isShown()&&target.getAlpha()>0f
                &&!iconRail()&&!railHidden()&&primary()!=null&&primary().ready&&primary().frames>0
                &&selection.awaitRailFrame(target.id))return true;
        StageSelection.Request openedSelection=selection.takeOpenedIf(id->id==target.id);
        if(openedSelection==null)return false;
        // A confirmed single-window wake already performed the visibility transaction.
        if(target==w&&awakened!=null&&railActivityCalls==0&&!floatingControlsMode()&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)
                &&slots.card(w.id)!=null&&slots.card(w.id).apps.size()==1){
            for(int id:awakened)if(id==w.display){
                railActivityFailed=false;
                selectNow(w,openedSelection.after,openedSelection.directedTarget);
                return true;
            }
        }
        select(target,openedSelection.after,null,0,openedSelection.directedTarget);
        return true;
    }
    private boolean resumeLoadedSelection(int[] awakened){
        if(parallelSelection!=null&&parallelMode())return finishLoadedSelection(parallelSelection.window(),awakened);
        int awaitingId=selection.awaitingOpenWindowId();
        return awaitingId!=-1&&finishLoadedSelection(byId(awaitingId),awakened);
    }
    private void selectRailWindow(AppWindow w){
        int target=-1;
        if(workspaceMode()==WorkspaceMode.STAGE&&slots.slotOf(w.id)>0&&slots.card(w.id).apps.size()==1)
            target=slots.directedTarget(slots.primary());
        // Commit the slot on the tap. A late launch must never promote this card a second time.
        if(target<0&&workspaceMode()==WorkspaceMode.STAGE&&slots.slotOf(w.id)>0&&!w.ready&&w.available
                &&!w.failed&&!railPresentationBlocked()&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)){
            if(!prepareSelection(w,null))return;
            selectNow(w,null,target,false,true);
            if(w.load!=null){loads.confirmTap(w.load);scheduleLoads();}
            return;
        }
        selectTappedWindow(w,null,target);
    }
    private void selectTappedWindow(AppWindow w,Runnable after,int directedTarget){
        select(w,after,null,0,directedTarget);
        // Unopened cards have no active displays to resume. Defer to the normal path if the
        // selection was blocked, a surface is missing or a previous launch is still in flight.
        if(!ending&&!w.removed&&!w.closing&&!w.ready&&w.load!=null&&selection.awaitingOpen(w.id)
                &&!floatingControlsMode()&&!stageSurfaceBlocksInput(w)){
            loads.confirmTap(w.load);
            scheduleLoads();
        }
    }
    private void select(AppWindow w){select(w,null,null,0);}
    private void select(AppWindow w,Runnable after){select(w,after,null,0);}
    private boolean prepareSelection(AppWindow w,NotificationRoutes.Opening notificationOpening){
        if(ending||switchingDefinition||w.removed||w.closing||w.returningToSystem||w.returnAfterOpen)return false;
        if(notificationOpening==null&&pendingNotification!=null&&pendingNotification.route.window().id()!=w.id)
            finishNotification(null);
        if(transferController!=null)transferController.onSelection(w.id);
        if(oneStepReplacement!=null&&oneStepReplacement.incoming!=w.id)cancelOneStepReplacement();
        return true;
    }
    private void select(AppWindow w,Runnable after,NotificationRoutes.Opening notificationOpening,int notificationAttempt){
        select(w,after,notificationOpening,notificationAttempt,-1);
    }
    private void select(AppWindow w,Runnable after,NotificationRoutes.Opening notificationOpening,int notificationAttempt,int directedTarget){
        if(directedTarget>=0&&workspaceMode()!=WorkspaceMode.STAGE)return;
        if(!prepareSelection(w,notificationOpening))return;
        if(oneStepVideo.owns(w.id)&&w.ready&&!railNeedsResume(w)&&!stageSurfaceBlocksInput(w)){
            selectNow(w,after);
            return;
        }
        if(stageSurfaceBlocksInput(w)){
            if(stageSurfaceResumePending||stageReclaimPending||stageReclaimRunning)selection.defer(w.id,after,directedTarget);
            else retryStageWindow(w,true,after,directedTarget);
            return;
        }
        if(desktopMode()){
            focusDesktop(w);
            railActivityFailed=false;
            ensureWindowLoading(w,true);
            drawDesktopWindows();
            syncRailActivity();
            focusCurrent();
            refreshDock();
            saveState();
            if(after!=null)after.run();
            return;
        }
        if(spatialMode()){
            syncSpatialWindows();
            focusSpatial(w);
            railActivityFailed=false;
            board.align(w.windowId);
            ensureWindowLoading(w,true);
            if(after!=null)after.run();
            return;
        }
        if(parallelMode()){selectParallelWindow(w,after,notificationOpening,notificationAttempt);return;}
        if(hyperMode()){
            boolean focusChanged=focusHyperWindow(w,true);
            ensureWindowLoading(w,true);
            Runnable show=()->{
                if(!hyperMode()||w.removed||w.closing||!w.windowId.equals(hyperSession.focusedWindowId())){
                    onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
                    return;
                }
                arrange(true);
                resizeHyperRebalancedWindows();
                enqueueDeferredWindows(true);
                focusCurrent();
                refreshDock();
                if(after!=null)after.run();
                // A Dock selection can move focus without starting a layout animation.
                if(focusChanged&&!animating&&!resizing)main.post(this::saveState);
            };
            if(railNeedsResume(w))resumeRailCard(w,show,()->handleNotificationResumeCancelled(notificationOpening,notificationAttempt,w));
            else show.run();
            syncRailActivity();
            return;
        }
        if(openCanvasMode()){selectOpenCanvasWindow(w,null,after,notificationOpening,notificationAttempt);return;}
        if(w.ready&&railPresentationBlocked()){selection.awaitOpen(w.id,after,directedTarget);return;}
        if(w.ready&&w.frames==0&&w.load!=null&&!w.frameTimedOut&&notificationOpening==null
                &&workspaceMode()==WorkspaceMode.STAGE&&selection.keepRailWait(w.id,after,directedTarget))return;
        StageSelection.Request request=selection.beginResume(w.id,after,directedTarget);
        resumeRailCard(w,()->{
            if(selection.finishResume(request)){
                if(!floatingControlsMode())selectNow(w,request.after,request.directedTarget);
                else onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
            }else{
                onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
            }
        },()->{
            if(selection.finishResume(request)){
                if(oneStepReplacement!=null&&oneStepReplacement.incoming==w.id)cancelOneStepReplacement();
                handleNotificationResumeCancelled(notificationOpening,notificationAttempt,w);
            }else{
                onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
            }
        },w,true);
    }
    private void selectNow(AppWindow w,Runnable after){selectNow(w,after,-1);}
    private void selectNow(AppWindow w,Runnable after,int directedTarget){
        selectNow(w,after,directedTarget,false);
    }
    private void selectNow(AppWindow w,Runnable after,int directedTarget,boolean handedOff){
        selectNow(w,after,directedTarget,handedOff,false);
    }
    private void selectNow(AppWindow w,Runnable after,int directedTarget,boolean handedOff,boolean coldTap){
        if(ending||w.removed||w.closing)return;
        if(w.ready&&railPresentationBlocked()){selection.awaitOpen(w.id,after,directedTarget);return;}
        if(directedTarget>=0&&w.ready){
            if(workspaceMode()!=WorkspaceMode.STAGE||slots.directedTarget(slots.primary())!=directedTarget){
                focusCurrent();syncRailActivity();return;
            }
            StageSelection.FirstFrame frame=selection.checkFirstFrame(w.id,after,directedTarget,w.frames,w.frameTimedOut);
            if(frame!=StageSelection.FirstFrame.PROCEED){
                if(frame==StageSelection.FirstFrame.RETRY)retryUnresponsiveWindow(w);
                return;
            }
            AppWindow outgoing=byId(directedTarget);
            if(!handedOff&&outgoing!=null&&outgoing.mirror!=null&&outgoing.mirror.isActive()){
                StageSelection.Request move=selection.beginHandoff(w.id,after,directedTarget);
                outgoing.mirror.beforeMove(()->{
                    if(selection.finishHandoff(move))selectNow(w,move.after,move.directedTarget,true);
                });
                return;
            }
        }
        keyboard.release(service,session);
        if(w.ready&&oneStepVideo.focusIfPinned(w.id)){
            selection.clear();
            syncFocusedScreenOn();
            focusCurrent();
            if(after!=null)after.run();
            return;
        }
        if(draft!=null&&!oneStepVideo.owns(w.id))draft.options(draft.snapshot().options.remember(w.component));
        if(!w.ready&&!coldTap){
            selection.awaitOpen(w.id,after,directedTarget);
            saveState();arrange(true);refreshDock();
            boolean wasFailed=w.failed;
            ensureCardLoading(w,true,true);
            if(!wasFailed&&w.available){notice("正在打开 "+w.name);syncRailActivity();}
            return;
        }
        selection.clear();
        for(AppWindow other:windows)other.cancelTouch();
        AppWindow previous=directedTarget<0?primary():byId(directedTarget);
        oneStepVideo.focus(false);
        boolean wasPrimary=slots.primaryCard(w.id);
        boolean selected;
        if(directedTarget>=0){
            if(!exchangeDirected(w,previous)){focusCurrent();syncRailActivity();return;}
            selected=true;
        }else selected=slots.select(w.id);
        if(selected&&oneStepVideo.active())oneStepController.syncWindows();
        if(selected){
            if(coldTap){
                // An open result can post a fullscreen relayout mid-flight. Retarget
                // the current springs instead of snapping both cards to rest.
                liveReflow=true;
                for(AppWindow member:cardMembers(w)){
                    if(!member.ready&&member.display<0&&member.available&&!member.failed)
                        member.coldHandoff=new ColdCardHandoff();
                }
            }
            if(!wasPrimary&&previous!=null){
                for(AppWindow outgoing:cardMembers(previous)){
                    outgoing.asyncRailCapture=coldTap;
                    // Keep the old SurfaceView hole backed through the first draw
                    // of the moving texture. Selection and launch do not wait for it.
                    if(outgoing.mirror!=null&&outgoing.mirror.isActive()){
                        outgoing.mirror.beforeMove(()->{
                            if(ending||outgoing.removed)return;
                            syncDisplayMirror(outgoing);
                            syncRailActivity();
                        });
                    }
                    if(outgoing.wakeGate.pending()){
                        outgoing.resetWakeState();
                        if(outgoing.wakeCoverShown)outgoing.showFrame();
                    }
                }
            }
            boolean orientationChanged=false;
            if(directedTarget>=0&&!resizing&&!layoutDirty){
                // The pane stays in place, so there is no card flight to wait for.
                // Start fitting before drawing the resumed rail buffer at its new bounds.
                resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                        presentation.workspaceFullscreen(),true,Collections.singletonList(w));
                if(w.requestedCanvas!=null)holdPrimaryAspect();
            }else{
                boolean stale=cardHasStaleCanvas(w.id);
                orientationChanged=directedTarget<0&&!wasPrimary&&stale&&cardHasOrientationMismatch(w.id);
                if(orientationChanged&&workspaceMode()==WorkspaceMode.STAGE)presentation.clearPrimaryCanvasRequest();
                else presentation.deferPrimaryCanvas(wasPrimary,stale&&!orientationChanged);
            }
            int turn=orientationChanged?rotationController.appAxisChangeVersion():0;
            // Move the cover with the same springs as a live card, starting on
            // the tap. Only a recovered first lower pane has no app to move away.
            arrange(previous==null||!oneStepVideo.owns(previous.id));
            if(!wasPrimary)finishSplitPreview();
            if(orientationChanged&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive()
                    &&turn!=rotationController.appAxisChangeVersion()){
                // The incoming card already fits the returning axis. Fitting to the outgoing
                // player's orientation here would restart the app twice. The next scene layout
                // consumes this request. Only retry if Android ignored the orientation change.
                holdPrimaryAspect();
                int version=presentation.awaitPrimaryRotation();
                main.postDelayed(()->{
                    if(!ending&&!paused&&!stopped&&w==primary()&&!w.closing&&!w.removed&&w.canvasStale
                            &&presentation.resumeIfRotationIgnored(version))adaptFullscreenPrimary();
                },2*RotationHysteresisPolicy.SyncGuard.IN_FLIGHT_SWITCH_TIMEOUT_MS);
            }else if(orientationChanged){
                // A deferred side canvas may still have the previous orientation. Keep the
                // existing swap animation and wait for pixels instead of just the resize reply.
                boolean oneStepRotation=WindowCanvasPolicy.holdOneStepRotation(workspaceMode(),externalStageActive(),orientationChanged);
                resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                        presentation.workspaceFullscreen(),true,null,oneStepRotation);
            }
            ensureCardLoading(w,true);
            if(!wasPrimary)prepareOutgoingFrame(previous);
            android.util.Log.i("WorkbenchScene","SELECT id="+w.id+" display="+w.display+" at="+SystemClock.uptimeMillis());
        }
        focusCurrent();updateTitle();refreshDock();saveState();if(appPanel!=null)appPanel.refresh();
        activityProbe.markActive(SystemClock.uptimeMillis());
        if(after!=null)after.run();syncRailActivity();
    }
    private boolean exchangeDirected(AppWindow incoming,AppWindow outgoing){
        if(workspaceMode()!=WorkspaceMode.STAGE||outgoing==null||outgoing.removed||outgoing.closing
                ||outgoing.returningToSystem||outgoing.returnAfterOpen||incoming.returningToSystem
                ||incoming.returnAfterOpen||splitDivider.dragging())return false;
        WorkspaceCard before=slots.card(outgoing.id);
        if(!slots.exchangeDirected(incoming.id,outgoing.id))return false;
        if(emphasis!=null&&emphasis.applies(before))emphasis=emphasis.afterExchange(slots.card(incoming.id));
        splitCommitting=false;splitPreview=null;
        // Inherit each slot's current pose. Sending two windows across the
        // intervening panes would cover live content and expose the wallpaper.
        incoming.x.swapWith(outgoing.x);
        incoming.y.swapWith(outgoing.y);
        incoming.width.swapWith(outgoing.width);
        incoming.height.swapWith(outgoing.height);
        incoming.tilt.swapWith(outgoing.tilt);
        // Fit only when needed. A task returning to the rail keeps its buffer.
        incoming.canvasStale=true;
        outgoing.canvasStale=true;
        if(!outgoing.width.moving()&&!outgoing.height.moving()){
            StageLayout.Bounds rail=windowTarget(outgoing);
            outgoing.x.snap(rail.left);outgoing.y.snap(rail.top);
            outgoing.width.snap(rail.width());outgoing.height.snap(rail.height());
        }
        return true;
    }
