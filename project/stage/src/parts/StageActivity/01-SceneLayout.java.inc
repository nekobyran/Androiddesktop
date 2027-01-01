    private boolean deferSceneRelayout(){
        return StageReenterPolicy.shouldDeferSceneRelayout(
                stopped,screenOffPaused,stageReclaimPending,stageReclaimRunning,
                stageSurfacesParked,stageSurfaceResumePending);
    }
    private void onSceneBoundsSettled(){
        if(ending)return;
        if(!started&&draft!=null&&service!=null&&backdropHost.isSceneReady()){relayout();connect();}
        else if(started&&layoutDirty&&(!deferSceneRelayout()||externalStageActive()))relayout();
    }
    private final Runnable startupTimeout=this::checkStartup;
    private void checkStartup(){
        if(started||ending||paused||stopped||isFinishing()||isDestroyed()||draft==null)return;
        if(BridgeState.service()!=null&&backdropHost.isSceneReady()){connect();return;}
        String message=BridgeState.service()==null?"工作台服务未连接，请在首页重新连接"
                :"工作台画面尚未就绪，请返回首页重试";
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
        returnHome();
    }
    private boolean recoverInterruptedStage(){
        if(service==null||paused||stopped||switchingDefinition||externalPicker||screenOffPaused
                ||externalStageActive()||isChangingConfigurations()||!isDeviceInteractive()
                ||externalPresenter!=null&&externalPresenter.mayNeedGestureRecovery())return false;
        java.lang.ref.WeakReference<StageActivity> owner=new java.lang.ref.WeakReference<>(this);
        if(!cn.paperfly.workbench.activation.ShizukuActivation.recoverInterrupted(service.asBinder(),ok->{
            StageActivity stage=owner.get();
            if(stage!=null)stage.finishStageRecovery(ok);
        }))return false;
        // The dead process owned the displays. Save the session, retire its input and
        // surfaces, and never pass these display ids or its session token to a new helper.
        reconnectingStage=true;
        ending=true;
        syncTouchLayer();
        release();
        entryStatus.reconnecting();
        return true;
    }
    private void finishStageRecovery(boolean connected){
        if(!reconnectingStage||isFinishing()||isDestroyed())return;
        if(connected){
            // Rebuild in place. Never bring a background task to the foreground.
            recreate();
            return;
        }
        reconnectingStage=false;
        if(!paused&&!stopped&&isDeviceInteractive()){
            notice("Shizuku 连接中断，请返回首页重新激活");
        }
        finish();
    }
    private void connect(){
        if(ending||isFinishing()||isDestroyed())return;
        IWorkbenchService connected=BridgeState.service();
        if(started&&(connected==null||service==null||service.asBinder()!=connected.asBinder())){
            if(connected==null&&recoverInterruptedStage())return;
            String message=externalPresenter!=null&&externalPresenter.mayNeedGestureRecovery()
                    ?"连接中断，系统三指手势可能仍暂停，请用 USB 或无线调试重新激活以恢复"
                    :"连接已断开，请返回首页重新激活";
            Toast.makeText(this,message,Toast.LENGTH_LONG).show();
            leave();
            return;
        }
        // Before any window has launched, a helper handoff can briefly publish no Binder.
        // Bridge and scene listeners drive recovery. Never spin on the UI queue while waiting.
        if(!started){
            if(paused||stopped)return;
            if(draft!=null&&(connected==null||!backdropHost.isSceneReady())&&!main.hasCallbacks(startupTimeout)){
                if(!externalStageActive())entryStatus.awaitingScene();
                main.postDelayed(startupTimeout,5000);
            }
            if(connected==null){service=null;return;}
        }
        if(service!=connected){
            if(service==null||service.asBinder()!=connected.asBinder())externalPresenter.setServiceCanvasEdge(0);
            focusGate.invalidate();inputStatusVerified=false;liveSurfaceRefresh=null;
            mirrorDisplaySupported=android.os.Build.VERSION.SDK_INT>=LiveMirrorPolicy.MIN_SDK;
            mirrorFailureCount=0;
            releaseAllDisplayMirrors();
        }
        service=connected;
        if(draft==null)return;
        if(!started&&!backdropHost.isSceneReady())return;
        checkInputStatus();
        if(!started){
            main.removeCallbacks(startupTimeout);
            entryStatus.clear();
            started=true;restoring=true;
            if(externalStageActive())setExternalImeOnPhone(phoneKeyboardRequested(),false,false);
            lastSceneWidth=scene.getWidth();lastSceneHeight=scene.getHeight();lastSceneDensityDpi=stageDensityDpi();
            if(gestureApp!=null&&workspaceMode()==WorkspaceMode.STAGE){
                slots.preparePrimary(gestureApp);
                initial=draft.targets();
                gestureApp=null;
            }
            if(parallelMode())parallelTiles.beginRestore(draft.snapshot().options.parallelVisibleCards,
                    restoredParallelVisibleLimit(draft.snapshot().options.parallelVisibleCards));
            if(openCanvasMode()){
                List<String> ids=new ArrayList<>();
                for(WorkspaceCard card:draft.snapshot().cards)ids.add(card.id);
                openCanvas.restore(ids,draft.snapshot().options.openCanvas);
            }
            try{if(initial!=null)for(AppTarget c:initial)addTarget(c);}
            finally{restoring=false;initial=null;parallelTiles.finishRestore();}
            restoreSceneLayout();
            if(desktopMode()&&primary()!=null)desktop.raise(desktopWindow(primary()));
            applyGestureEntry();
            loadDockRecents();arrange(false);changed();
            WorkbenchUriDispatch.Pending pendingUri=peekPendingUriCommand();
            boolean suppressEmptyPicker=gestureApp!=null||(pendingUri!=null&&pendingUri.command.suppressesEmptyColdPicker());
            if(windows.isEmpty()&&!suppressEmptyPicker&&!desktopMode()&&!parallelMode())pickApp();
            main.post(this::consumePendingUriCommand);}
        flushPendingImeCompatResize();
    }
    // Reclaim can span several frames. Position the card before the first draw, but leave
    // display wake, retries and input focus to select() after the existing reclaim gate.
    private void prepareRetainedGestureLayout(){
        if(gestureApp==null||!started||ending||workspaceMode()!=WorkspaceMode.STAGE
                ||presentation.workspaceFullscreen()||stageSurfacesParked||resizing||splitPreview!=null)return;
        AppTarget member=slots.entryMember(gestureApp);
        AppWindow target=byWindowId(member.id);
        if(target==null)target=addTarget(member,true,false);
        else if(!target.ready||target.removed||target.closing||target.returningToSystem
                ||target.returnAfterOpen||cardHasStaleCanvas(target.id)||!slots.select(target.id))return;
        gestureApp=null;
        gestureWindow=target;
        if(target!=null)arrange(false);
    }
    // Use the normal wake/selection gates. Snap only if the new primary is already selected,
    // so the first scene doesn't animate in from the previous visit's card positions.
    private boolean applyGestureEntry(){
        if((gestureApp==null&&gestureWindow==null)||!started||paused||stopped||ending||switchingDefinition)return false;
        AppWindow target=gestureWindow;
        gestureWindow=null;
        if(gestureApp!=null){
            AppTarget member=slots.entryMember(gestureApp);
            gestureApp=null;
            target=byWindowId(member.id);
            if(target==null){
                if(parallelMode()&&parallelTiles.allPinned()){
                    notice("所有格位已固定，请点窗口顶部取消固定");
                    return false;
                }
                target=addTarget(member,workspaceMode()==WorkspaceMode.STAGE,false);
            }
        }
        if(target==null||target.removed||target.closing)return false;
        select(target);
        if(workspaceMode()!=WorkspaceMode.STAGE||!slots.primaryCard(target.id))return false;
        if(target.ready&&slots.card(target.id).apps.size()>1)ensureCardLoading(target,true);
        // Fullscreen adapts only the settled primary canvas after the usual swap motion.
        return !presentation.workspaceFullscreen();
    }
    private void addApp(String component){
        addApp(component,0,null);
    }
    private void addApp(String component,String targetCardId){
        addApp(component,0,targetCardId);
    }
    private void addApp(String component,int userId,String targetCardId){
        addApp(component,userId,targetCardId,-1);
    }
    private void addApp(String component,int userId,String targetCardId,int insertAt){
        AppTarget requested=new AppTarget(component,userId);
        for(AppWindow w:windows)if(w.userId==userId&&w.packageName.equals(requested.packageName)){selectFromPicker(w,targetCardId);return;}
        if(parallelMode()){
            restoreParallelGrid();
            if(targetCardId==null&&parallelTiles.needsReplacementTarget(null)){
                chooseParallelSlot(dockAppLabel(component),target->addApp(component,userId,target));return;
            }
            if(parallelTiles.pinned(targetCardId)){notice("请先取消固定此格");return;}
        }
        if(openCanvasMode()&&targetCardId==null&&openCanvas.size()>=OpenCanvasSession.MAX_VISIBLE){
            showOpenCanvasSlotPicker(null,component,userId);return;
        }
        if(targetCardId!=null&&(parallelMode()&&parallelTiles.indexOf(targetCardId)<0
                ||openCanvasMode()&&openCanvas.indexOf(targetCardId)<0))return;
        // Only Stage promotes the loading card immediately. One Step commits via select() after open.
        AppWindow added=addTarget(requested,workspaceMode()==WorkspaceMode.STAGE,targetCardId!=null,insertAt);
        if(added!=null)selectFromPicker(added,targetCardId);
    }
    private int hyperInsertIndexAfter(String anchorWindowId){
        if(!hyperMode()||anchorWindowId==null)return -1;
        syncHyperSession();
        int idx=hyperSession.order().indexOf(anchorWindowId);
        return idx>=0?idx+1:-1;
    }
    private void selectAfterHyperWindow(AppWindow w,String anchorWindowId){
        if(w==null)return;
        if(hyperMode()&&anchorWindowId!=null&&!w.windowId.equals(anchorWindowId)){
            syncHyperSession();
            if(hyperSession.moveAfter(w.windowId,anchorWindowId))changed();
        }
        selectFromPicker(w,null);
    }
    private void addAppAfterHyperWindow(String component,int userId,String anchorWindowId){
        if(!hyperMode()||anchorWindowId==null){addApp(component,userId,null);return;}
        AppTarget requested=new AppTarget(component,userId);
        for(AppWindow existing:windows){
            if(existing.userId==userId&&existing.packageName.equals(requested.packageName)){
                selectAfterHyperWindow(existing,anchorWindowId);
                return;
            }
        }
        addApp(component,userId,null,hyperInsertIndexAfter(anchorWindowId));
    }
    private void pickParallelSlot(int slot){
        if(!parallelMode()||ending||resizing||dockDragging||!parallelTiles.vacant(slot))return;
        if(parallelLayout(false).emptyIndex(slot)>=0)pickApp(null,null,null,slot);
    }
    private void addAppForParallelSlot(String component,int userId,int slot){
        if(!parallelTiles.vacant(slot))return;
        AppTarget requested=new AppTarget(component,userId);
        for(AppWindow w:windows)if(w.userId==userId&&w.packageName.equals(requested.packageName)){
            selectForParallelSlot(w,slot);
            return;
        }
        AppWindow added=addTarget(requested,false,false,slot);
        if(added!=null)selectFromPicker(added,null);
    }
    private void selectForParallelSlot(AppWindow w,int slot){
        WorkspaceCard card=slots.card(w.id);
        if(card==null||!parallelTiles.vacant(slot))return;
        if(parallelTiles.pinned(card.id)){notice("请先取消固定此格");return;}
        requestParallelSelection(w,parallelTiles.planDrop(card.id,ParallelSession.emptyTarget(slot)),false,null);
    }
    private void addAppForOpenCanvasSlot(String component,int userId,int targetSlot){
        if(!openCanvasMode()||targetSlot<0||targetSlot>=openCanvas.displaySlotCount()){
            addApp(component,userId,null);return;
        }
        AppTarget requested=new AppTarget(component,userId);
        for(AppWindow w:windows){
            if(w.userId==userId&&w.packageName.equals(requested.packageName)){
                selectOpenCanvasWindowToSlot(w,targetSlot);return;
            }
        }
        AppWindow added=addTarget(requested,false,true,-1);
        if(added!=null)selectOpenCanvasWindowToSlot(added,targetSlot);
    }
    private void addAppsBatch(List<AppTarget> targets){
        addAppsBatch(targets,null,-1);
    }
    private void addAppsBatch(List<AppTarget> targets,String hyperInsertAfterId){
        addAppsBatch(targets,hyperInsertAfterId,-1);
    }
    private void addAppsBatch(List<AppTarget> targets,String hyperInsertAfterId,int targetSlot){
        if(ending||targets==null||targets.isEmpty())return;
        if(targets.size()==1){
            AppTarget single=targets.get(0);
            if(hyperInsertAfterId!=null&&hyperMode())addAppAfterHyperWindow(single.component,single.userId,hyperInsertAfterId);
            else if(targetSlot>=0&&parallelMode())addAppForParallelSlot(single.component,single.userId,targetSlot);
            else if(targetSlot>=0&&openCanvasMode())addAppForOpenCanvasSlot(single.component,single.userId,targetSlot);
            else addApp(single.component,single.userId,null);
            return;
        }
        AppWindow firstAdded=null;
        List<AppWindow> createdWindows=new ArrayList<>();
        List<String> createdIds=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(AppWindow w:windows)seen.add(w.userId+":"+w.packageName);
        restoring=true;
        try{
            for(AppTarget target:targets){
                if(target==null)continue;
                String pkgKey=target.userId+":"+target.packageName;
                if(!seen.add(pkgKey))continue;
                boolean deferForOpenCanvas=openCanvasMode()&&targetSlot>=0;
                AppWindow created=addTarget(new AppTarget(target.component,target.userId),false,deferForOpenCanvas,parallelMode()&&firstAdded==null?targetSlot:-1);
                if(created!=null){
                    createdWindows.add(created);
                    createdIds.add(created.windowId);
                    if(firstAdded==null)firstAdded=created;
                }
            }
            if(firstAdded!=null&&workspaceMode()==WorkspaceMode.STAGE){
                slots.select(firstAdded.id);
            }
        }finally{
            restoring=false;
        }
        if(hyperMode()&&hyperInsertAfterId!=null&&!createdIds.isEmpty()){
            syncHyperSession();
            String anchor=hyperInsertAfterId;
            for(String id:createdIds){
                hyperSession.moveAfter(id,anchor);
                anchor=id;
            }
            if(scene!=null&&scene.getWidth()>0){
                hyperSession.scrollToReveal(firstAdded.windowId,scene.getWidth(),hyperViewportHeight(),
                        stageDensity(),presentation.workspaceFullscreen());
            }
        }
        if(openCanvasMode()&&targetSlot>=0&&!createdWindows.isEmpty()){
            syncOpenCanvas();
            for(int i=0;i<createdWindows.size();i++){
                WorkspaceCard card=slots.card(createdWindows.get(i).id);
                if(card==null)continue;
                int existing=openCanvas.indexOf(card.id);
                if(i==0&&targetSlot<openCanvas.displaySlotCount()
                        &&(openCanvas.isSlotEmpty(targetSlot)||existing==targetSlot)){
                    openCanvas.placeInSlot(card.id,targetSlot);
                }else if(existing<0){
                    int empty=openCanvas.firstEmptySlot();
                    if(empty>=0)openCanvas.placeInSlot(card.id,empty);
                }
            }
            WorkspaceCard firstCard=slots.card(firstAdded.id);
            if(firstCard!=null)openCanvas.focusCard(firstCard.id);
            layoutDirty=true;
        }
        arrange(true);
        changed();
        if(firstAdded==null)return;
        if(parallelMode()){
            WorkspaceCard card=slots.card(firstAdded.id);
            if(card!=null&&!parallelTiles.needsReplacementTarget(card.id)){
                selectFromPicker(firstAdded,null);
            }else{
                scheduleLoads();
                syncRailActivity();
            }
        }else if(openCanvasMode()){
            WorkspaceCard card=slots.card(firstAdded.id);
            if(card!=null&&openCanvas.indexOf(card.id)>=0){
                selectOpenCanvasWindow(firstAdded,null);
            }else if(card!=null&&!openCanvas.needsReplacementTarget(card.id)){
                selectFromPicker(firstAdded,null);
            }else{
                scheduleLoads();
                syncRailActivity();
            }
        }else{
            selectFromPicker(firstAdded,null);
        }
    }
    private void openCombinationFromPicker(WorkspaceDefinition definition){
        if(ending||switchingDefinition||definition==null)return;
        activateCombination(definition.id,this::applyDefinition,this::saveFailed);
    }
    private void activateCombination(String id,java.util.function.Consumer<WorkspaceDefinition> done,
                                     java.util.function.Consumer<String> failed){
        pendingCombinationActivations++;
        persistence.activate(id,definition->{
            pendingCombinationActivations--;
            done.accept(definition);
        },message->{
            pendingCombinationActivations--;
            failed.accept(message);
        });
    }
    private void selectFromPicker(AppWindow w,String targetCardId){
        if(parallelMode()){
            WorkspaceCard card=slots.card(w.id);
            if(card==null)return;
            if(parallelTiles.indexOf(card.id)<0)restoreParallelGrid();
            if(targetCardId==null&&parallelTiles.needsReplacementTarget(card.id)){
                chooseParallelSlot(cardName(w),target->selectFromPicker(w,target));return;
            }
            if(parallelTiles.pinned(card.id))targetCardId=null;
            CardPlacement placement=targetCardId==null?parallelTiles.select(card.id,null):parallelTiles.replace(card.id,targetCardId);
            requestParallelSelection(w,placement,false,null);
        }else if(openCanvasMode()){
            WorkspaceCard card=slots.card(w.id);
            if(targetCardId==null&&card!=null&&openCanvas.needsReplacementTarget(card.id)){
                showOpenCanvasSlotPicker(w,null);return;
            }
            selectOpenCanvasWindow(w,targetCardId);
        }
        else select(w);
    }
    private void chooseParallelSlot(String incoming,java.util.function.Consumer<String> onChosen){
        if(parallelTiles.allPinned()){
            setParallelControlsVisible(true);
            notice("所有格位已固定，请点窗口顶部取消固定");
            return;
        }
        String automatic=parallelTiles.rotationTarget();
        if(automatic!=null){onChosen.accept(automatic);return;}
        setParallelControlsVisible(false);
        parallelWindowControls.startSlotPick(incoming,target->{
            previewParallelEdge(0);
            if(parallelMode()&&parallelTiles.indexOf(target)>=0&&!parallelTiles.pinned(target))onChosen.accept(target);
        },()->previewParallelEdge(0));
        previewParallelEdge(0);
    }
    private AppWindow parallelWindowForCard(String cardId){
        for(AppWindow w:windows){WorkspaceCard c=slots.card(w.id);if(c!=null&&c.id.equals(cardId))return w;}
        return null;
    }
    private void showParallelTileMenu(String cardId,View anchor){
        AppWindow focused=inputTarget();
        WorkspaceCard focusedCard=focused==null?null:slots.card(focused.id);
        AppWindow w=focusedCard!=null&&focusedCard.id.equals(cardId)?focused:parallelWindowForCard(cardId);
        if(w==null)return;
        boolean pinned=parallelTiles.pinned(cardId);
        boolean enlarged=parallelTiles.enlarged();
        boolean multi=parallelTiles.size()>=2;
        AppWindow peer=multi&&parallelTiles.size()==2?otherTile(cardId,parallelTiles.visibleCardIds()):null;
        boolean canScroll=peer!=null&&scrollNeighbors(w,peer);
        boolean canPhysical=PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)&&w.display>0&&w.ready&&!w.removed&&!w.closing;
        WindowActionSpec spec=WindowActionSpec.build(WorkspaceMode.PARALLEL,w==inputTarget(),pinned,enlarged,true,
                false,false,canPhysical,true,multi,false,false,false,canScroll,scrollLink.mode(w,peer));
        WorkbenchDialog d=WindowActionMenu.create(this,anchor,cardName(w),w.badge.icon.getDrawable(),spec,null,
                new WindowActionMenu.Callbacks(){
            @Override public void toggleEnlarge(){
                if(enlarged)restoreParallelGrid(); else enlargeParallelCard(cardId);
            }
            @Override public boolean requiresNativeCanvas(){
                return WindowCanvasPolicy.requiresNativeCanvas(Build.MANUFACTURER,w.component);
            }
            @Override public AppDisplayProfile.Mode displayMode(){return w.displayProfile.mode;}
            @Override public void setDisplayMode(AppDisplayProfile.Mode mode){
                if(activeDialog==null&&canAdaptParallelWindow(w))
                    saveDisplayProfile(w.packageName,w.displayProfile.withMode(mode),w);
            }
            @Override public void togglePin(){
                if(!parallelMode()||!parallelTiles.setPinned(cardId,!pinned))return;
                cancelParallelSelection();
                applyParallelFrame();
                notice(pinned?"已取消固定":"已固定此格");
            }
            @Override public void openOnPhysical(){StageActivity.this.openOnPhysicalDisplay(w);}
            @Override public void replaceTile(){pickApp(cardId);}
            @Override public void switchLayout(){showParallelLayoutPicker(anchor);}
            @Override public void toggleSync(PairSync action){if(peer!=null)toggleScrollPair(w,peer,action);}
            @Override public void returnToStage(){
                if(!w.removed&&!w.closing){slots.select(w.id);switchWorkspaceMode(WorkspaceMode.STAGE);}
            }
            @Override public void closeWindow(){closeParallelCard(cardId);}
        });
        showWorkbenchDialog(d);
    }
    private boolean canAdaptParallelWindow(AppWindow w){
        return parallelMode()&&!ending&&!paused&&!stopped&&!switchingDefinition&&!w.closing&&byWindowId(w.windowId)==w;
    }
    private void enlargeParallelCard(String cardId){
        if(!parallelMode()||ending||paused||switchingDefinition||dockDragging||parallelResizeAxis!=null)return;
        AppWindow before=inputTarget();
        WorkspaceCard current=before==null?null:slots.card(before.id);
        AppWindow target=current!=null&&current.id.equals(cardId)?before:parallelWindowForCard(cardId);
        if(!parallelInputReady(target)||!parallelTiles.enlarge(cardId,before==null?-1:before.id))return;
        cancelParallelSelection();
        focusParallelWindow(target);
        applyTemporaryLayout(true);
    }
    private void restoreParallelGrid(){
        if(!parallelMode()||!parallelTiles.enlarged())return;
        AppWindow before=byId(parallelTiles.restore());
        if(parallelInputReady(before))focusParallelWindow(before);
        applyTemporaryLayout(false);
    }
    private void restoreTemporaryLayout(){
        if(ending||paused||switchingDefinition||dockDragging)return;
        if(workspaceMode()==WorkspaceMode.STAGE&&(presentation.stageEnlarged()||emphasis!=null)){
            restoreStageTemporaryLayout();
            return;
        }
        if(parallelMode())restoreParallelGrid();
        else if(spatialMode()){
            board.restoreView();
            previewParallelEdge(0);
        }
        else if(hyperMode()){
            boolean typing=hyperSession.expandedForInput();
            if(!ribbon.restoreLayout())return;
            cancelHyperDrag();
            focusHyperWindow(byWindowId(hyperSession.focusedWindowId()),false);
            applyTemporaryLayout(false,typing);
        }else if(openCanvasMode()){
            AppWindow before=byWindowId(openCanvas.returnMember());
            if(!openCanvas.restoreExpansion())return;
            cancelOpenCanvasPeek();
            if(openCanvasInputReady(before)&&openCanvasSlot(before)==openCanvas.focusedSlot())
                focusOpenCanvasWindow(before);
            else activateOpenCanvasFocus();
            applyTemporaryLayout(false);
        }
    }
    private void applyTemporaryLayout(boolean enlarging){
        applyTemporaryLayout(enlarging,false);
    }
    private void applyTemporaryLayout(boolean enlarging,boolean typing){
        scrollLink.clear();
        for(AppWindow window:windows)window.cancelTouch();
        if(parallelMode()){
            applyParallelMenuLayout();
            focusCurrent();
            return;
        }
        if(enlarging)setFloatingControlsVisible(false);
        if(hyperMode()){
            typingResizeWindow=typing?hyperSession.focusedWindowId():null;
            beginRibbonRebalance();
        }
        liveReflow=true;layoutDirty=true;relayout(true);focusCurrent();
    }
    private void beginParallelTileDrag(String cardId,float rawX,float rawY){
        AppWindow w=parallelWindowForCard(cardId);
        if(w==null||!parallelMode()||parallelTiles.pinned(cardId)||parallelTiles.enlarged()||resizing||scene.getWidth()==0)return;
        for(AppWindow item:windows)item.cancelTouch();
        ParallelLayout geometry=parallelLayout(false);
        StageLayout.Bounds origin=windowTarget(w,geometry);
        if(origin==null)return;
        // A pinned handle also starts drags with the Dock collapsed and mirrors active.
        deactivateAllDisplayMirrors();
        parallelDragWindow=w;
        parallelDragCardId=cardId;
        parallelDragStartX=rawX;
        parallelDragStartY=rawY;
        parallelDragOrigin=origin;
        parallelDropSourceId=cardId;
        dockDragging=true;
        if(presentation.parallelControlsVisible())setParallelControlsVisible(false);
        else previewParallelEdge(0);
        w.setTranslationZ(dp(52));
        w.setAlpha(.94f);
        moveParallelTileDrag(rawX,rawY);
    }
    private void moveParallelTileDrag(float rawX,float rawY){
        AppWindow w=parallelDragWindow;
        if(w==null||parallelDragOrigin==null)return;
        float scale=.92f;
        float scaledW=parallelDragOrigin.width()*scale,scaledH=parallelDragOrigin.height()*scale;
        float insetX=(parallelDragOrigin.width()-scaledW)/2f,insetY=(parallelDragOrigin.height()-scaledH)/2f;
        float dx=rawX-parallelDragStartX,dy=rawY-parallelDragStartY;
        w.x.snap(parallelDragOrigin.left+insetX+dx);
        w.y.snap(parallelDragOrigin.top+insetY+dy);
        w.width.snap(scaledW);
        w.height.snap(scaledH);
        applyParallelWindowPose(w);
        scene.getLocationOnScreen(controlLocation);
        float sx=rawX-controlLocation[0],sy=rawY-controlLocation[1];
        String target=parallelDropCardAt(sx,sy);
        if(target!=null&&target.equals(parallelDragCardId))target=null;
        setParallelDropTarget(target);
    }
    private void endParallelTileDrag(float rawX,float rawY,boolean commit){
        AppWindow w=parallelDragWindow;
        String sourceCardId=parallelDragCardId;
        String destination=parallelDropTarget;
        parallelDragCardId=null;
        parallelDragOrigin=null;
        parallelDropSourceId=null;
        dockDragging=false;
        activeDockDragItem=null;
        if(dock!=null)dock.setDragHidden(false);
        if(dockDragOverlay!=null)dockDragOverlay.clearImmediate();
        // Reset the drop preview while the dragged tile is still excluded from layout.
        setParallelDropTarget(null);
        parallelDragWindow=null;
        if(w!=null)w.setAlpha(1f);
        previewParallelEdge(0);
        if(commit&&sourceCardId!=null&&destination!=null&&!destination.equals(sourceCardId)
                &&parallelTiles.place(sourceCardId,destination)){
            syncParallelVisibleToDraft();
            queueWorkspaceSave();
            liveReflow=true;
            layoutDirty=true;
            relayout(true);
            return;
        }
        arrange(true);
    }
    private List<String> visibleCardNames(List<String> ids){
        if(ids.isEmpty())return Collections.emptyList();
        syncCardNames();
        if(ids!=namedSlotIds){
            List<String> names=new ArrayList<>(ids.size());
            for(int i=0;i<ids.size();i++)names.add(cardNames.getOrDefault(ids.get(i),ids.get(i)));
            namedSlotIds=ids;
            slotNames=names;
        }
        return slotNames;
    }
    private void showOpenCanvasSlotPicker(AppWindow existing,String component){
        showOpenCanvasSlotPicker(existing,component,0);
    }
    private void showOpenCanvasSlotPicker(AppWindow existing,String component,int userId){
        String incoming=existing!=null?cardName(existing):dockAppLabel(component);
        chooseOpenCanvasSlot(incoming,target->{
            if(existing!=null)selectOpenCanvasWindow(existing,target);
            else addApp(component,userId,target);
        });
    }
    private void chooseOpenCanvasSlot(String incoming,java.util.function.Consumer<String> onChosen){
        setFloatingControlsVisible(false);
        openCanvasOverviewBeforePick=openCanvas.isOverview();
        if(!openCanvas.isOverview()&&openCanvas.size()>=2){
            openCanvas.setOverview(true);
            arrange(true);
        }
        openCanvasOverlay.startSlotPick(incoming,target->{
            openCanvas.setOverview(false);
            previewParallelEdge(0);
            if(openCanvasMode()&&openCanvas.indexOf(target)>=0)onChosen.accept(target);
        },()->{
            if(!openCanvasOverviewBeforePick&&openCanvas.isOverview()){
                openCanvas.setOverview(false);
                arrange(true);
            }
            previewParallelEdge(0);
        });
        previewParallelEdge(0);
    }
    private void showOpenCanvasWindowMenu(String cardId,View anchor){
        AppWindow w=parallelWindowForCard(cardId);if(w==null)return;
        int slot=openCanvas.indexOf(cardId);
        boolean multi=openCanvas.size()>=2&&slot>=0;
        boolean inTrio=openCanvas.isPanoramicTrio();
        boolean restores=openCanvas.restoresExpansion(cardId);
        boolean phoneGrid=openCanvas.isPhoneGrid(isOpenCanvasCompactPhone());
        boolean canShrinkNonTrio=!inTrio&&multi&&!phoneGrid&&openCanvas.isExpanded(slot);
        boolean canEnlarge=!inTrio&&multi&&!canShrinkNonTrio;
        boolean enlarged=restores||canShrinkNonTrio;
        boolean canOverview=openCanvas.canOverview();
        AppWindow peer=openCanvas.isPairMode()?otherTile(cardId,openCanvas.visibleCardIds()):null;
        boolean canScroll=peer!=null&&scrollNeighbors(w,peer);
        boolean canPhysical=PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)&&w.display>0&&w.ready&&!w.removed&&!w.closing;
        WindowActionSpec spec=WindowActionSpec.build(WorkspaceMode.OPEN_CANVAS,slot==openCanvas.focusedSlot(),false,
                enlarged,canEnlarge,false,false,canPhysical,true,openCanvas.size()==OpenCanvasSession.MAX_VISIBLE,canOverview,multi,false,
                canScroll,scrollLink.mode(w,peer));
        WorkbenchDialog d=WindowActionMenu.create(this,anchor,cardName(w),w.badge.icon.getDrawable(),spec,null,
                new WindowActionMenu.Callbacks(){
            @Override public void toggleEnlarge(){
                if(ending||paused||switchingDefinition||!openCanvasMode())return;
                if(restores){restoreTemporaryLayout();return;}
                if(canShrinkNonTrio){setOpenCanvasSlotExpanded(openCanvas.indexOf(cardId),false);return;}
                if(!canEnlarge)return;
                enlargeOpenCanvasWindow(cardId);
            }
            @Override public void openOnPhysical(){StageActivity.this.openOnPhysicalDisplay(w);}
            @Override public void switchLayout(){showOpenCanvasLayoutPicker(anchor);}
            @Override public void openCanvasOverview(){setOpenCanvasOverview(true);}
            @Override public void swapWithNeighbor(){
                if(openCanvas.swapWithNeighbor(slot))relayoutOpenCanvasSwap();
            }
            @Override public void replaceTile(){pickApp(cardId);}
            @Override public void toggleSync(PairSync action){if(peer!=null)toggleScrollPair(w,peer,action);}
            @Override public void returnToStage(){
                slots.select(w.id);switchWorkspaceMode(WorkspaceMode.STAGE);
            }
            @Override public void closeWindow(){closeParallelCard(cardId);}
        });
        showWorkbenchDialog(d);
    }
    private AppWindow addTarget(AppTarget target){return addTarget(target,false,false);}
    private AppWindow addTarget(AppTarget target,boolean selectAsPrimary,boolean deferPlacement){
        return addTarget(target,selectAsPrimary,deferPlacement,-1);
    }
    private AppWindow addTarget(AppTarget target,boolean selectAsPrimary,boolean deferPlacement,int insertAt){
        String component=target.component;
        ComponentName name=ComponentName.unflattenFromString(component);if(name==null||name.getPackageName().equals(getPackageName())||TaskTerminationPolicy.isProtectedWorkbenchPackage(name.getPackageName()))return null;
        for(AppWindow w:windows)if(w.windowId.equals(target.id)){select(w);return null;}
        PackageManager packages=getPackageManager();
        ActivityInfo info=AppLaunchEntries.find(packages,name);
        String label=info==null?name.getPackageName()+" · 暂不可用":AppLaunchEntries.label(packages,info);
        AppWindow w=new AppWindow(nextId++,target,label,info);windows.add(w);draft.addInstance(target);slots.add(w.id,target);
        WorkbenchNotificationListener.prune(this);
        if(selectAsPrimary&&!parallelMode())slots.select(w.id);
        if(hyperMode()&&insertAt>=0){
            // Place the new ID before its first canvas and initial motion are computed.
            syncHyperSession();
            hyperSession.moveToIndex(w.windowId,insertAt);
            hyperSession.scrollToReveal(w.windowId,scene.getWidth(),hyperViewportHeight(),
                    stageDensity(),presentation.workspaceFullscreen());
        }
        if(parallelMode()){
            parallelTiles.sync(slots.activeCardIds(),deferPlacement?slots.card(w.id).id:null,insertAt);
            layoutDirty=true;
        }
        else if(openCanvasMode()){
            // Cold restoration has already sized every slot from the complete draft.
            if(!restoring||initial==null)openCanvas.sync(slots.activeCardIds(),deferPlacement?slots.card(w.id).id:null);
            layoutDirty=true;
        }
        if(restoring&&workspaceMode()==WorkspaceMode.STAGE&&(info!=null||w.userId!=0))
            w.cover.preview(ColdCardFrames.cache.read(frameKey(w)));
        attachWindow(w,info);
        if(!restoring){
            arrangeAfterMembershipChange(!hyperSession.snapsToMainWindow()&&windows.size()==3);
            changed();
        }
        return w;
    }
    // StageLayout translations and buffer crops are measured from the physical
    // top left. Keep the views' own text and controls in the user's direction.
    @android.annotation.SuppressLint("RtlHardcoded")
    private static FrameLayout.LayoutParams atOrigin(int width,int height){
        return new FrameLayout.LayoutParams(width,height,Gravity.TOP|Gravity.LEFT);
    }
    private void attachWindow(AppWindow w,ActivityInfo info){
        w.addView(w.cover,new FrameLayout.LayoutParams(-1,-1));
        w.available=info!=null||w.userId!=0;
        w.region=savedCrop(w);
        resizeSurface(w,false,presentation.workspaceFullscreen());
        scene.addView(w,atOrigin(w.canvasWidth,w.canvasHeight));
        scene.addView(w.badge,atOrigin(dp(30),dp(30)));
        scene.addView(w.chrome,atOrigin(1,1));
        if(info!=null){
            if(desktopMode()&&w.userId==0&&dockCatalog!=null){
                Drawable cached=dockCatalog.cachedIcon(w.component);
                if(cached!=null){
                    w.applyAppIcon(cached);
                    return;
                }
            }
            int generation=w.metadataGeneration;
            icons.execute(()->{
                Drawable icon=loadAppIcon(info);
                main.post(()->{if(!ending&&!w.removed&&generation==w.metadataGeneration&&icon!=null){
                    w.applyAppIcon(icon);if(desktopMode())drawDesktopWindows();refreshDock();
                }});
            });
        }
    }
    private final class AppWindow extends FrameLayout implements TextureView.SurfaceTextureListener,StageTouchScroll.Target,StageScrollLink.Endpoint,ExternalPointerTarget.App {
        private StageScrollLink.Sender touchSender=StageScrollLink.DIRECT;
        @Override public long scrollGeneration(android.graphics.Rect area){
            return touching?-1:zoomGeneration(area);
        }
        @Override public boolean sendScrollTouch(int expectedDisplay,MotionEvent event){
            return display==expectedDisplay&&service!=null&&sendLocalMotion(this,event);
        }
        @Override public int scrollDisplay(){return display;}
        @Override public void routeTouch(StageScrollLink.Sender sender){touchSender=sender;}
        @Override public int scrollSlop(){
            float scale=Math.min(Math.abs(getScaleX()),Math.abs(getScaleY()));
            return (int)Math.ceil(ViewConfiguration.get(getContext()).getScaledTouchSlop()/Math.max(.01f,scale));
        }
        final WindowPreferences.AppKey preferenceKey;
        boolean preserveSingleHold;
        final int id,userId;final String component,windowId,packageName;String name;final boolean additionalInstance;TextureView texture;LiveDisplayMirror mirror;final StageLoadingView cover;final RailAppBadge badge;final WindowChrome chrome;HyperFloatingDots hyperDots;
        OpenCanvasPeekGesture.Path peekPath;
        SurfaceTexture activeSurface;
        boolean desktopRebinding;
        int canvasWidth=logicalWidth,canvasHeight=logicalHeight,canvasDensity=density;
        int externalEffectiveDpi;
        int bufferEdge,plannedBufferEdge,canvasRevision;
        boolean qualityChosen,nativePixels;
        final PortraitCompatibility.Window portraitLayout=new PortraitCompatibility.Window();
        final SecureWindowPolicy.Tracker secureWindow=new SecureWindowPolicy.Tracker();
        boolean pictureRestoreAvailable,pictureRestorePending;
        AppCapabilitySignals capabilitySignals;
        AppDisplayProfile displayProfile=AppDisplayProfile.DEFAULT;
        ViewportPlanner.Shape plannedShape=ViewportPlanner.Shape.FULL_PANE;
        AppCapabilityProfiler.Tier appTier=AppCapabilityProfiler.Tier.UNIVERSAL_ADAPTIVE;
        PortraitChoice portraitChoice;
        long portraitProbedAt;
        int portraitInputGeneration;
        boolean portraitSourceValid,portraitChoiceChanged,explicitDensityChange,portraitCanvas,portraitFullscreenHintDismissed;
        boolean plannedIgnoreRestrictions,openedIgnoreRestrictions,expandHintDismissed;
        boolean portraitImeKnown,portraitImeVisible;
        float imeInsetTop=1f;
        final WindowCanvasPolicy.ImeResize imeResize=new WindowCanvasPolicy.ImeResize();
        int imeDisplayWidth,imeDisplayHeight,imeDisplayDensity;
        int requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        CanvasSize requestedCanvas,detachedCanvas;
        int checkDetachedFrame=-1,retryDetachedFrame=-1;
        CanvasUpdate inputResize;
        // The IME's scale guard and its reminder both use the original, unscaled pane.
        CanvasSize phonePaneBase,requestedPhonePaneBase;
        boolean fullscreenCanvasFailed,canvasStale,railRotationPending,canvasImeAligned,requestedImeAligned,canvasImeHeightClamped,requestedImeHeightClamped,pendingPhysicalReturn;
        ImageView fullscreenPreview;
        CanvasUpdate fullscreenPreviewUpdate;
        long fullscreenPreviewAfter;
        CanvasUpdate resizeVeilUpdate;
        long resizeVeilAfter;
        RailFramePreview railPreview;
        boolean describingPausedIdentity;
        final RailActivityPolicy.PreviewGate railPreviewGate=new RailActivityPolicy.PreviewGate();
        final RailActivityPolicy.WakeGate wakeGate=new RailActivityPolicy.WakeGate();
        ColdCardHandoff coldHandoff;
        PreviewCopy<Surface,Bitmap> wakePixelProbe;
        boolean railPreviewClearPosted,wakeCoverShown,frameTimedOut,asyncRailCapture;
        int earlyFrameRecoveryGeneration;
        final CanvasCommitQueue canvasCommits=new CanvasCommitQueue();
        final WindowCanvasPolicy.DirectRotation directRotation=new WindowCanvasPolicy.DirectRotation();
        final RailActivityPolicy.FrameGate pauseFrameGate=new RailActivityPolicy.FrameGate();
        final RailActivityPolicy.EscapeGuard pauseEscapeGuard=new RailActivityPolicy.EscapeGuard();
        final StageMotion x=new StageMotion(0),y=new StageMotion(0),width=new StageMotion(0),height=new StageMotion(0),sweep=new StageMotion(0),sweepY=new StageMotion(0),tilt=new StageMotion(0);
        final float[] badgeAnchor=new float[2];
        final StageCardPose pose=new StageCardPose();
        final StageRefreshRatePolicy.FrameSample refreshSample;
        void cancelColdHandoff(){
            if(coldHandoff!=null)coldHandoff.cancel();
            coldHandoff=null;
        }
        void showSurfaceFailure(){
            pendingPhysicalReturn=false;
            if(cover.hasPreview()||coldHandoff!=null)discardExitFrame(this);
            cover.showStatus("画面未接续 · 点按重试");
            syncTextureOpacity();
        }
        void resetFrameCount(){
            frames=0;
            // An armed tap survives the launch's counter reset. A sampled buffer
            // belongs exclusively to the old Surface and must never do so.
            if(coldHandoff!=null&&coldHandoff.started())cancelColdHandoff();
            refreshSample.reset();
        }
        final android.graphics.Rect cachedClip=new android.graphics.Rect();
        final android.graphics.Path outlinePath=new android.graphics.Path();
        final android.graphics.Matrix contentCropMatrix=new android.graphics.Matrix();
        final android.graphics.Matrix inverseCropMatrix=new android.graphics.Matrix();
        float cropScaleX=1f,cropScaleY=1f,cropTranslateX=0f,cropTranslateY=0f;
        boolean cropApplied,cropOnView,cropOpaque=true,textureOpaque=true,postReclaimPending,sawDeferredZeroTimestampFrame;
        long minValidFrameNanos,lastFrameTimestampNanos,postReclaimFrameAfterNanos;
        int backingProtectionGeneration;
        final boolean supportsPlayerBrightness;
        boolean returningToSystem,returnAfterOpen;
        int display=-1,pendingCloseDisplay=-1,frames,metadataGeneration,outlineWidth,outlineHeight;float outlineRadiusX=-1f,outlineRadiusY=-1f,touchDownX,touchDownY;boolean outlineUsedPath,outlineBottomOnly,clipApplied,available=true,requested,launchAuthorized,ready,touching,touchMovedBeyondSlop,removed,failed,emptyReleaseOnly,closing,retrying,railDragging,activityPaused,parallelHidden,reflowAfterOpen;MotionEvent lastTouch;long lastTouchSnapshotAt,touchDownElapsedMs,touchDownWallMs;
        void syncTextureOpacity(){
            if(texture==null)return;
            boolean coverVisible=cover!=null&&cover.getVisibility()==View.VISIBLE;
            if(coldHandoff!=null&&coldHandoff.replacedFallback(frames)){
                coldHandoff=null;
                if(!coverVisible)main.post(()->syncDisplayMirror(this));
            }
            boolean desired=StageReenterPolicy.shouldUseOpaqueTexture(
                    cropOpaque,ready,frames,coverVisible,
                    stageBackgroundPrepared||stageSurfacesParked,
                    stageReclaimPending||stageReclaimRunning||stageSurfaceResumePending,
                    postReclaimPending,wakeGate.pending()||coldHandoff!=null);
            if(textureOpaque!=desired){
                textureOpaque=desired;
                texture.setOpaque(desired);
            }
        }
        void finishReclaimFrame(boolean verified){
            postReclaimPending=false;postReclaimFrameAfterNanos=0L;backingProtectionGeneration++;
            if(pendingPhysicalReturn){
                if(verified)main.post(()->settlePhysicalReturn(this));
                else pendingPhysicalReturn=false;
            }
            main.post(()->syncDisplayMirror(this));
        }
        void markPostReclaimPending(long frameAfterNanos){
            if(activityPaused||removed||closing){pendingPhysicalReturn=false;return;}
            if(StageReenterPolicy.shouldClearPostReclaimOnFrame(true,lastFrameTimestampNanos,frameAfterNanos)){
                finishReclaimFrame(true);
                syncTextureOpacity();
                return;
            }
            postReclaimPending=true;
            postReclaimFrameAfterNanos=frameAfterNanos;
            int generation=++backingProtectionGeneration;
            syncTextureOpacity();
            main.postDelayed(()->{
                if(ending||removed||generation!=backingProtectionGeneration)return;
                finishReclaimFrame(false);
                syncTextureOpacity();
            },StageReenterPolicy.POST_RECLAIM_OPAQUE_FALLBACK_MS);
        }
        CropRegion region;
        SliceGeometry.Transform slice;
        void setRegion(CropRegion next){
            if(java.util.Objects.equals(next,region))return;
            if(scrollLink.contains(this))scrollLink.clear();
            cancelTouch();
            clearSliceTransform();
            region=next;
            if(next!=null)deactivateMirror();
            // A scene can end as a side-effect of removing another card, after the layout pass.
            // Reset both drawing and inverse input coordinates before the next touch can arrive.
            syncContentCrop(false,0f,0f);
            invalidateOutline();
        }
        private void clearSliceTransform(){
            if(slice==null)return;
            slice=null;
            invalidateOutline();
        }
        private void clearTextureCrop(){
            if(cropOnView)texture.setAnimationMatrix(null);
            else texture.setTransform(null);
            cropApplied=false;
        }
        final StageLayout.CoverCrop cropScratch=new StageLayout.CoverCrop();
        void syncContentCrop(boolean allowCrop,float targetWidth,float targetHeight){
            syncContentCrop(allowCrop,targetWidth,targetHeight,false,false,false);
        }
        void syncContentCrop(boolean allowCrop,float targetWidth,float targetHeight,
                             boolean fitSide,boolean fullCover,boolean onView){
            if(region!=null&&ready&&frames>0){
                if(slice==null){
                    slice=new SliceGeometry.Transform(region);
                }
                if(slice.update(canvasWidth,canvasHeight,
                        targetWidth>0?targetWidth:(float)width.value,
                        targetHeight>0?targetHeight:(float)height.value))invalidateOutline();
                applyCrop(slice.scaleX,slice.scaleY,slice.translateX,slice.translateY,true,true);
                return;
            }
            if(slice!=null)clearSliceTransform();
            if(allowCrop&&fitSide){
                StageLayout.fitSidePreview(targetWidth,targetHeight,canvasWidth,canvasHeight,cropScratch);
            }else if(allowCrop&&fullCover){
                StageLayout.computeFullCoverCrop(targetWidth,targetHeight,canvasWidth,canvasHeight,cropScratch);
            }else if(allowCrop){
                StageLayout.computeCoverCrop(targetWidth,targetHeight,canvasWidth,canvasHeight,cropScratch);
            }else{
                cropScratch.setIdentity();
            }
            if(cropScratch.isIdentity()){
                if(cropApplied){
                    clearTextureCrop();
                    cropScaleX=1f;cropScaleY=1f;cropTranslateX=0f;cropTranslateY=0f;
                    inverseCropMatrix.reset();
                    if(!cropOpaque){cropOpaque=true;syncTextureOpacity();}
                    applyRailPreviewCrop();
                }
                return;
            }
            applyCrop(cropScratch.scaleX,cropScratch.scaleY,cropScratch.translateX,cropScratch.translateY,cropScratch.opaque,onView);
        }
        private void applyCrop(float sx,float sy,float tx,float ty,boolean opaque,boolean onView){
            if(cropApplied&&cropOnView!=onView)clearTextureCrop();
            float scaleTolerance=slice!=null?.0001f:.002f;
            float offsetTolerance=slice!=null?.1f:.5f;
            if(cropApplied&&cropOpaque==opaque
                    &&Math.abs(cropScaleX-sx)<=scaleTolerance
                    &&Math.abs(cropScaleY-sy)<=scaleTolerance
                    &&Math.abs(cropTranslateX-tx)<=offsetTolerance
                    &&Math.abs(cropTranslateY-ty)<=offsetTolerance){
                applyRailPreviewCrop();
                return;
            }
            cropApplied=true;cropOnView=onView;cropScaleX=sx;cropScaleY=sy;
            cropTranslateX=tx;cropTranslateY=ty;
            if(cropOpaque!=opaque){cropOpaque=opaque;syncTextureOpacity();}
            contentCropMatrix.setScale(cropScaleX,cropScaleY);
            contentCropMatrix.postTranslate(cropTranslateX,cropTranslateY);
            if(!contentCropMatrix.invert(inverseCropMatrix))inverseCropMatrix.reset();
            applyTextureCrop();
            applyRailPreviewCrop();
        }
        private void applyTextureCrop(){
            // A paused pane or a static slice may not publish another buffer. Move its
            // existing frame immediately, with the same matrix used for inverse input.
            if(cropOnView)texture.setAnimationMatrix(contentCropMatrix);
            else texture.setTransform(contentCropMatrix);
        }
        boolean pairPreview;
        void syncPairPreview(boolean active){
            // Scale the View itself so static app frames follow the drag as well.
            if(active&&region==null&&ready&&bufferEdge==0&&canvasWidth>0&&canvasHeight>0&&width.value>0&&height.value>0){
                float sx=(float)width.value/canvasWidth,sy=(float)height.value/canvasHeight;
                float scale=Math.max(sx,sy);
                texture.setScaleX(scale/sx);
                texture.setScaleY(scale/sy);
                texture.setTranslationY(canvasHeight*(scale/sy-1f)*.5f);
                pairPreview=true;
            }else if(pairPreview){
                texture.setScaleX(1f);
                texture.setScaleY(1f);
                texture.setTranslationY(0f);
                pairPreview=false;
            }
        }
        void applyRailPreviewCrop(){
            // Both snapshot paths read the texture before its view-level slice.
            if(railPreview==null)return;
            railPreview.setPivotX(0f);railPreview.setPivotY(0f);
            if(railPreview.hasCanvasPreview()){
                railPreview.setScaleX(1f);railPreview.setScaleY(1f);
                railPreview.setTranslationX(0f);railPreview.setTranslationY(0f);
                return;
            }
            railPreview.setScaleX(cropScaleX);railPreview.setScaleY(cropScaleY);
            railPreview.setTranslationX(cropTranslateX);railPreview.setTranslationY(cropTranslateY);
        }
        void syncClipBounds(boolean active,int left,int top,int right,int bottom){
            if(!active){
                if(clipApplied){clipApplied=false;setClipBounds(null);}
                return;
            }
            if(clipApplied&&cachedClip.left==left&&cachedClip.top==top&&cachedClip.right==right&&cachedClip.bottom==bottom)return;
            cachedClip.set(left,top,right,bottom);
            clipApplied=true;
            setClipBounds(cachedClip);
        }
        float effectiveCornerRadiusPx(){
            if(slice!=null)return oneStepVideo.owns(id)?0f:dp(14);
            if(desktopMode()&&desktop.fillsWorkArea(desktop.get(windowId)))return 0f;
            boolean primaryCard=slots.primaryCard(id);
            if(hyperMode()&&hyperSession.usesPairSplitOrSingle())return dp(HyperRibbonSession.PAIR_CORNER_RADIUS_DP);
            float radius=dp(StagePresentation.cardCornerRadiusDp(
                    workspaceMode(),presentation.immersive(),primaryCard,
                    portraitImeVisible&&bufferEdge==0,presentation.stageEnlarged()));
            if(!primaryCard&&workspaceMode()==WorkspaceMode.STAGE){
                float shownMin=Math.min(canvasWidth*Math.max(.05f,getScaleX()),canvasHeight*Math.max(.05f,getScaleY()));
                radius=Math.min(radius,shownMin*.28f);
            }
            return radius;
        }
        float effectiveOutlineRadiusX(){
            return Math.min(canvasWidth*.5f,effectiveCornerRadiusPx()/Math.max(.05f,getScaleX()));
        }
        float effectiveOutlineRadiusY(){
            return Math.min(canvasHeight*.5f,effectiveCornerRadiusPx()/Math.max(.05f,getScaleY()));
        }
        boolean shouldUseAnisotropicOutlinePath(float rx,float ry){
            if(slice!=null||frameMoving||animating||railDragging||trackingRail||spatialMode()||desktopMode()
                    ||parallelResizeAxis!=null||(splitDivider!=null&&splitDivider.resizing())
                    ||ribbon!=null&&ribbon.resizingWindow()!=null)return false;
            float max=Math.max(rx,ry);
            return max>0f&&Math.abs(rx-ry)>max*.05f;
        }
        boolean bottomOnlyOutline(){
            return slice==null&&desktopMode();
        }
        void syncOutline(){
            if(cover.getVisibility()==VISIBLE)cover.syncHostScale(getScaleX(),getScaleY());
            float rx=effectiveOutlineRadiusX(),ry=effectiveOutlineRadiusY();
            boolean bottomOnly=bottomOnlyOutline();
            boolean usePath=shouldUseAnisotropicOutlinePath(rx,ry);
            float storedX=usePath?rx:(float)Math.sqrt(rx*ry);
            float storedY=usePath?ry:storedX;
            float tolerance=usePath?.5f:1f;
            if(outlineWidth==canvasWidth&&outlineHeight==canvasHeight&&outlineUsedPath==usePath
                    &&outlineBottomOnly==bottomOnly
                    &&Math.abs(outlineRadiusX-storedX)<=tolerance&&Math.abs(outlineRadiusY-storedY)<=tolerance)return;
            outlineWidth=canvasWidth;outlineHeight=canvasHeight;outlineUsedPath=usePath;
            outlineBottomOnly=bottomOnly;
            outlineRadiusX=storedX;outlineRadiusY=storedY;
            invalidateOutline();
        }
        void setLiveDisplay(int next){
            if(display!=next)desktopMouse.forget(this);
            if(display!=next&&externalPresenter!=null)externalPresenter.interruptTouchScroll(this);
            int previous=display;
            display=next;
            if(previous>0&&previous!=next)WorkbenchNotificationListener.prune(StageActivity.this);
        }
        AppWindow(int id,AppTarget target,String name,ActivityInfo resolvedInfo){
            super(StageActivity.this);this.id=id;this.userId=target.userId;this.component=target.component;this.windowId=target.id;this.additionalInstance=target.additionalInstance();this.name=name+(userId!=0?" · 分身":"")+(additionalInstance?" · 新窗口":"");
            packageName=target.packageName;
            preferenceKey=WindowPreferences.AppKey.forTarget(target);
            preserveSingleHold=preferenceKey!=null&&windowPreferences.preserveLongPress.contains(preferenceKey);
            supportsPlayerBrightness=PlayerBrightness.supported(android.os.Build.VERSION.SDK_INT,packageName);
            refreshSample=new StageRefreshRatePolicy.FrameSample(packageName);
            capabilitySignals=metadataReader.read(component,userId,resolvedInfo);
            displayProfile=displayProfiles.getOrDefault(packageName,AppDisplayProfile.DEFAULT);
            portraitChoice=displayProfile.toPortraitChoice();
            setPivotX(0);setPivotY(0);setClipToOutline(true);setBackgroundColor(Color.rgb(39,48,61));
            setOutlineProvider(new ViewOutlineProvider(){@Override public void getOutline(View v,Outline o){
                float rx=effectiveOutlineRadiusX(),ry=effectiveOutlineRadiusY();
                if(slice!=null){
                    o.setRoundRect(slice.left,slice.top,slice.right,slice.bottom,(float)Math.sqrt(rx*ry));
                }else if(bottomOnlyOutline()){
                    float r=Math.min(Math.min(canvasWidth*.5f,canvasHeight),(float)Math.sqrt(rx*ry));
                    o.setRoundRect(0,DesktopSession.bottomOnlyOutlineTop(r),canvasWidth,canvasHeight,r);
                }else if(!shouldUseAnisotropicOutlinePath(rx,ry)){
                    o.setRoundRect(0,0,canvasWidth,canvasHeight,(float)Math.sqrt(rx*ry));
                }else{
                    outlinePath.rewind();
                    outlinePath.addRoundRect(0f,0f,canvasWidth,canvasHeight,rx,ry,android.graphics.Path.Direction.CW);
                    WindowCompat.setOutlinePath(o,outlinePath,canvasWidth,canvasHeight,rx,ry);
                }
                o.setAlpha(0f);}});
            texture=new TextureView(StageActivity.this);texture.setOpaque(false);textureOpaque=false;texture.setSurfaceTextureListener(this);
            addView(texture,new FrameLayout.LayoutParams(-1,-1));
            cover=new StageLoadingView(StageActivity.this,name,hyperMode());
            badge=new RailAppBadge(StageActivity.this);badge.describe(name,1);badge.setOnClickListener(v->selectRailWindow(this));badge.setOnTouchListener((v,e)->handleRailTouch(this,e));
            badge.setOnContextClickListener(v->showRailRadialMenu(this));
            chrome=new WindowChrome(StageActivity.this,name,new WindowChrome.Actions(){
                public void focus(){select(AppWindow.this);}public void close(){remove(AppWindow.this);}
                public void drag(MotionEvent event,boolean resize){dragWindow(AppWindow.this,event,resize);}
            });chrome.setVisibility(View.GONE);
            setOnGenericMotionListener((v,e)->genericMotion(AppWindow.this,e));
            setOnHoverListener((v,e)->genericMotion(AppWindow.this,e));
            setContentDescription("应用窗口："+name);setOnClickListener(v->selectRailWindow(this));setOnTouchListener((v,event)->handleTouch(this,event));
            setOnContextClickListener(v->!parallelMode()&&!slots.primaryCard(id)&&!railHidden()&&showRailRadialMenu(this));
        }
        @Override public ExternalPointerTarget.Shape pointerShape(float localX,float localY){
            return ExternalPointerTarget.Shape.ARROW;
        }

        @Override public long zoomGeneration(android.graphics.Rect area){
            if(ending||paused||stopped||externalPicker||!externalStageActive()||activeDialog!=null
                    ||dockDragging||resizing||removed||closing||returningToSystem||returnAfterOpen
                    ||(dockPopover!=null&&dockPopover.isShowing())||!isShown()||!scrollReady(this)
                    ||(transferController!=null&&transferController.isArmedOrActive())
                    ||!acceptsGenericMotion(this)||frameTimedOut||wakeGate.pending()
                    ||(hyperMode()&&ribbon.layout(false).isPartiallyOffScreen(windowId))
                    ||(openCanvasMode()&&openCanvasOverlay!=null&&openCanvasOverlay.isPickingSlot()))return -1;
            if(area!=null){
                area.set(0,0,getWidth(),getHeight());
                if(clipApplied&&!area.intersect(cachedClip))return -1;
                if(slice!=null&&!area.intersect(slice.left,slice.top,slice.right,slice.bottom))return -1;
            }
            return ((long)display<<32)|(canvasRevision&0xffffffffL);
        }

        @Override public boolean dispatchZoom(long generation,MotionEvent event){
            boolean down=event.getActionMasked()==MotionEvent.ACTION_DOWN;
            if(down?touching:(!touching||lastTouch==null||lastTouch.getDownTime()!=event.getDownTime()))return false;
            if(generation!=zoomGeneration(null)||event.getActionMasked()==MotionEvent.ACTION_CANCEL){
                if(!down)cancelTouch();
                return false;
            }
            // Use this window's regular input, crop, focus and service checks. Two points must
            // never be split by the scene into distinct windows or invoke workspace shortcuts.
            return dispatchTouchEvent(event)&&(touching||event.getActionMasked()==MotionEvent.ACTION_UP);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent e){
            return super.dispatchTouchEvent(e);
        }
        LoadRequest load;
        @Override public void onSurfaceTextureAvailable(SurfaceTexture st,int width,int height){
            activeSurface=st;resetFrameCount();lastFrameTimestampNanos=0L;minValidFrameNanos=0L;postReclaimPending=false;postReclaimFrameAfterNanos=0L;sawDeferredZeroTimestampFrame=false;backingProtectionGeneration++;pauseFrameGate.reset();resetWakeState();wakeCoverShown=false;frameTimedOut=false;earlyFrameRecoveryGeneration++;
            syncTextureOpacity();
            st.setDefaultBufferSize(bufferEdge>0?bufferEdge:canvasWidth,bufferEdge>0?bufferEdge:canvasHeight);if(service==null||ending)return;
            if(load!=null){loads.cancel(load,android.os.SystemClock.uptimeMillis());load=null;}
            boolean autoLoad=shouldAutoLoad(this);
            if(!autoLoad){
                cover.showStatus(RailLazyLoadPolicy.waitingStatus(available,false));
                return;
            }
            launchAuthorized=true;
            load=new LoadRequest(this,st);loads.add(load);
            if(slots.primary()==id||selection.awaitingOpen(id)||parallelSelection!=null&&parallelSelection.window()==this)loads.prioritize(load);
            cover.showStatus(RailLazyLoadPolicy.waitingStatus(available,true));scheduleLoads();
        }
        void cancelWakeProbe(){
            if(wakePixelProbe!=null){wakePixelProbe.cancel();wakePixelProbe=null;}
        }
        void resetWakeState(){
            cancelWakeProbe();
            wakeGate.reset();
        }
        boolean waitingForResizePixels(){
            return bufferEdge==0&&canvasCommits.interactionDeferred()&&canvasCommits.blocksPresentation(requestedCanvas);
        }
        int wakeProgressFrames(){
            // Unusable callbacks must not suppress recovery or the retry affordance.
            return waitingForResizePixels()?0:frames;
        }
        boolean wakeBlocksInput(){
            return ready&&(cover.hasPreview()||coldHandoff!=null&&coldHandoff.waiting())
                    ||wakeGate.blocksInput(wakeCoverShown,cover.getVisibility()==View.VISIBLE)
                    ||wakeGate.pending()&&waitingForResizePixels();
        }
        boolean canPresentWakeFrame(){
            return ready&&frames>0&&activeSurface!=null&&!canvasCommits.blocksPresentation(requestedCanvas)
                    &&!removed&&!closing&&!ending&&!switchingDefinition&&!paused&&!stopped
                    &&!stageSurfaceBlocksInput(this)&&!railActivity.isPaused(display);
        }
        void beginWakeTransition(long frameAfterNanos,int preWakeFrames,boolean showCoverIfNoPreview){
            if(removed||closing||ending||!ready||activeSurface==null)return;
            if(StageReenterPolicy.isVerifiedPostThresholdFrame(lastFrameTimestampNanos,frameAfterNanos)){
                resetWakeState();
                if(wakeCoverShown)showFrame();
                if(railPreview!=null)awaitRailFrame(frameAfterNanos);
                syncTextureOpacity();
                syncDisplayMirror(this);
                return;
            }
            cancelWakeProbe();
            int ticket=wakeGate.begin(frameAfterNanos,preWakeFrames);
            if(railPreview!=null){
                awaitRailFrame(frameAfterNanos);
            }else if(showCoverIfNoPreview&&cover.getVisibility()!=View.VISIBLE){
                wakeCoverShown=true;
                cover.showStatus("正在恢复画面");
            }
            syncTextureOpacity();
            syncDisplayMirror(this);
            main.postDelayed(()->{
                if(ending||removed||closing||!wakeGate.onSoftGrace(ticket))return;
                completeWakeIfReady();
            },RailActivityPolicy.WakeGate.SOFT_GRACE_MS);
            main.postDelayed(()->{
                if(ending||removed||closing||!wakeGate.shouldRecover(ticket,wakeProgressFrames()))return;
                recoverWindowFrame(AppWindow.this,false);
            },RailActivityPolicy.WakeGate.RECOVERY_MS);
            main.postDelayed(()->{
                if(ending||removed||closing||!wakeGate.shouldShowStallCover(ticket,wakeProgressFrames()))return;
                // Protected/DRM surfaces cannot be sampled by PixelCopy; release gracefully after
                // recovery had a chance so a static protected window is never trapped behind cover.
                if(SecureWindowPolicy.isProtected(secureWindow.kind())
                        &&wakeGate.completeStaticFallback(ticket,canPresentWakeFrame())){
                    finishWakeVisuals();
                    return;
                }
                if(railPreview!=null)clearRailFrame();
                if(cover.getVisibility()!=View.VISIBLE){
                    wakeCoverShown=true;
                    cover.showStatus("正在恢复画面");
                }
                syncTextureOpacity();
                syncDisplayMirror(AppWindow.this);
            },RailActivityPolicy.WakeGate.STALL_COVER_MS);
            main.postDelayed(()->{
                if(ending||removed||closing||!wakeGate.shouldOfferRetry(ticket,wakeProgressFrames()))return;
                if(railPreview!=null)clearRailFrame();
                wakeCoverShown=true;
                cover.showStatus("画面未响应 · 点按重试");
                syncTextureOpacity();
                syncDisplayMirror(AppWindow.this);
            },RailActivityPolicy.WakeGate.RETRY_READY_MS);
        }
        void maybeProbeStaticWake(){
            if(!wakeGate.softExpired()||wakePixelProbe!=null
                    ||SecureWindowPolicy.isProtected(secureWindow.kind())
                    ||activeSurface==null||!canPresentWakeFrame())return;
            int ticket=wakeGate.generation();
            // Zero post-wake frame callbacks arrived. Probe the TextureView asynchronously
            // (16x16 GPU PixelCopy off main thread) to distinguish a healthy static app
            // whose buffer stayed intact from a cleared/blank VirtualDisplay.
            wakePixelProbe=RailFramePreview.probeReadable(activeSurface,main,icons,readable->{
                wakePixelProbe=null;
                if(ending||removed||closing||wakeGate.generation()!=ticket)return;
                if(readable&&wakeGate.completeStaticFallback(ticket,canPresentWakeFrame())){
                    finishWakeVisuals();
                }
            });
        }
        void completeWakeIfReady(){
            if(!wakeGate.pending())return;
            if(!wakeGate.tryComplete(lastFrameTimestampNanos,frames,canPresentWakeFrame())){
                maybeProbeStaticWake();
                return;
            }
            finishWakeVisuals();
        }
        void finishWakeVisuals(){
            cancelWakeProbe();
            if(railPreview!=null){
                if(railPreviewGate.waiting())revealRailFrame();
                else clearRailFrame();
            }
            showFrame();
            syncDisplayMirror(this);
            main.post(StageActivity.this::syncRailActivity);
        }
        // The last frame may be static. Revocation must not depend on another
        // buffer or on a queued copy getting to run before the fallback deadline.
        void revokeColdProbe(ColdCardHandoff gate){
            if(gate==null||coldHandoff!=gate||!gate.waiting())return;
            cancelColdHandoff();
            if(!ending&&!removed&&!closing)showFrame();
        }
        boolean waitForColdPixels(){
            ColdCardHandoff gate=coldHandoff;
            if(gate==null||!gate.waiting())return false;
            long ticket=secureWindow.previewTicket();
            if(ticket<0||activeSurface==null||workspaceMode()!=WorkspaceMode.STAGE
                    ||!slots.primaryCard(id)||railPresentationBlocked()||icons.isShutdown()){
                cancelColdHandoff();
                return false;
            }
            boolean first=!gate.started();
            if(!gate.beginProbe(frames))return true;
            if(first)main.postDelayed(()->{
                if(coldHandoff!=gate||ending||removed||closing||!gate.expire(frames))return;
                showFrame();
            },ColdCardHandoff.TIMEOUT_MS);
            SurfaceTexture surface=activeSurface;
            int source=display,revision=canvasRevision,width=canvasWidth,height=canvasHeight;
            int generation=stageSurfaceGeneration;
            icons.execute(()->{
                if(!gate.waiting())return;
                if(!secureWindow.permitsPreview(ticket)){
                    main.post(()->revokeColdProbe(gate));
                    return;
                }
                StageFrameCopy.copy(surface,width,height,ColdCardHandoff.PROBE_EDGE,main,image->{
                    boolean valid=coldHandoff==gate&&gate.waiting()&&generation==stageSurfaceGeneration&&activeSurface==surface
                            &&display==source&&canvasRevision==revision&&secureWindow.permitsPreview(ticket);
                    boolean content=valid&&image!=null&&RailFramePreview.hasRibbonContent(
                            image.getWidth(),image.getHeight(),image::getPixel);
                    if(image!=null)image.recycle();
                    if(coldHandoff!=gate||!gate.waiting()||ending||removed||closing)return;
                    if(gate.finishProbe(content))coldHandoff=null;
                    showFrame();
                });
            });
            return true;
        }
        void showFrame(){
            if(region!=null&&slice==null&&ready&&frames>0){
                syncContentCrop(false,0f,0f);
                syncOutline();
            }
            // Also recheck an icon-only wake when a canvas or surface block clears.
            revealRailFrame();
            boolean loadInFlight=load!=null&&!load.opened;
            boolean surfaceFailed=!stageSurfaceFailures.isEmpty()&&stageSurfaceFailures.contains(display);
            if(StageReenterPolicy.canRevealCover(cover.getVisibility()==View.VISIBLE,ready,loadInFlight,
                    frames,resizing,canvasCommits.blocksPresentation(requestedCanvas),surfaceFailed,wakeGate.pending())){
                if(waitForColdPixels())return;
                OneStepReplacement replacement=oneStepReplacement;
                if(selection.needsFirstFrame(id)){
                    // The old occupant is still visible. Finish the exchange after
                    // TextureView dispatches the first usable frame, off the draw stack.
                    cover.revealImmediately();
                    wakeCoverShown=false;
                    main.post(()->{
                        if(selection.needsFirstFrame(id))finishLoadedSelection(this,null);
                    });
                }else if(replacement!=null&&replacement.incoming==id){
                    cover.reveal(()->{
                        wakeCoverShown=false;
                        syncTextureOpacity();
                        finishOneStepReplacement(replacement,this);syncDisplayMirror(this);
                    });
                }else cover.reveal(()->{wakeCoverShown=false;syncTextureOpacity();syncDisplayMirror(this);});
            }
            syncTextureOpacity();
        }
        @Override public void onSurfaceTextureUpdated(SurfaceTexture st){
            if(st!=activeSurface)return;
            long timestamp=st.getTimestamp();
            if(StageReenterPolicy.isDeferredZeroTimestampFrame(requested,display,timestamp,minValidFrameNanos)){
                sawDeferredZeroTimestampFrame=true;
                return;
            }
            if(!StageReenterPolicy.acceptsFrame(requested,display,timestamp,minValidFrameNanos))return;
            sawDeferredZeroTimestampFrame=false;
            lastFrameTimestampNanos=timestamp;
            if(StageReenterPolicy.shouldClearPostReclaimOnFrame(postReclaimPending,timestamp,postReclaimFrameAfterNanos)){
                finishReclaimFrame(true);
                syncTextureOpacity();
            }
            if(load!=null&&!load.opened){
                frames=Math.max(frames,1);
                return;
            }
            if(ready&&minValidFrameNanos!=0L)minValidFrameNanos=0L;
            frames++;
            frameTimedOut=false;
            if(wakeGate.pending())completeWakeIfReady();
            backdropHost.scene.invalidateFolderBackdrop();
            if(refreshRatePolicy.maxRefreshRate()>0f&&(frames&7)==0&&!paused&&!stopped&&!ending){
                boolean eligible=ready&&!activityPaused&&!removed&&!closing&&refreshSample.visible();
                if(refreshRatePolicy.observeFrames(refreshSample,SystemClock.uptimeMillis(),frames,eligible))
                    syncHostRefreshRate(false);
            }
            boolean pauseFrameArrived=pauseFrameGate.onFrame(frames,timestamp);
            // TextureView is drawing inside this window. Changing the parent scale here
            // would expose one frame with the old child bounds and the new canvas scale.
            if(!canvasCommits.isEmpty()){
                boolean localRotation=(oneStepMode()||workspaceMode()==WorkspaceMode.STAGE)&&!externalStageActive()
                        &&requestedCanvas!=null
                        &&WindowCanvasPolicy.axesFlipped(canvasWidth,canvasHeight,requestedCanvas.width,requestedCanvas.height);
                if(localRotation||openCanvasMode()||spatialMode()
                        ||fullscreenPreviewUpdate!=null&&(fullscreenPreviewUpdate.stageFrame!=null||fullscreenPreviewUpdate.stageSplit)
                        ||inputResize!=null&&inputResize.stageSplit)
                    main.post(this::commitCanvasFrame);
                else commitCanvasFrame(timestamp);
            }
            revealFullscreenFrame(timestamp);
            revealResizeVeil(timestamp);
            if(frames==1){
                android.util.Log.i("WorkbenchLoad","FRAME id="+id+" "+component);
                syncDisplayMirror(this);
                if(!paused&&!stopped&&!ending){
                    main.removeCallbacks(portraitTick);
                    main.postDelayed(portraitTick,PORTRAIT_PROBE_INTERVAL_MS);
                }
            }
            if(load!=null){
                loads.frame(load,android.os.SystemClock.uptimeMillis());
                if(ready)load=null;
                scheduleLoads();
            }
            showFrame();
            if(frames==1||pauseFrameArrived){
                // TextureView delivers this callback while drawing. Capture afterwards.
                main.post(StageActivity.this::syncRailActivity);
            }else if(activityPaused&&!isWindowKeptActive(AppWindow.this)&&(individualActivityMode()||!slots.primaryCard(id))
                    &&!railPreviewGate.held()&&railActivityCalls==0&&!paused&&!stopped&&!ending
                    &&display>0&&pauseEscapeGuard.onFrame(android.os.SystemClock.uptimeMillis())){
                main.post(()->reapplyPausedRailWindow(AppWindow.this));
            }
        }
        void describePausedIdentity(boolean pausedIcon){
            if(pausedIcon){
                if(getContentDescription()!=badge.getContentDescription())setContentDescription(badge.getContentDescription());
            }else if(describingPausedIdentity)setContentDescription("应用窗口："+name);
            describingPausedIdentity=pausedIcon;
        }
        void applyAppIcon(Drawable icon){
            badge.icon.setImageDrawable(icon);
            cover.icon(icon);
            if(railPreview!=null)railPreview.updateFallbackIcon(icon);
        }
        void setRailFrame(RailFramePreview frame){
            if(frame.hasImage())describePausedIdentity(false);
            if(railPreview!=null)removeView(railPreview);
            railPreview=frame;
            addView(frame,indexOfChild(cover),new FrameLayout.LayoutParams(-1,-1));
            applyRailPreviewCrop();
        }
        RailFramePreview captureRailFrame(){
            boolean copyOffThread=asyncRailCapture;
            asyncRailCapture=false;
            deactivateMirror();
            if(SecureWindowPolicy.isProtected(secureWindow.kind()))return null;
            if(railPreview!=null&&railPreview.hasImage()&&!railPreviewClearPosted)return railPreview;
            RailFramePreview frame=takePreparedFrame(this);
            // A cold swap can still miss the prefetch (e.g. a playing video).
            // Like the icon rail, use RailPauseRetry instead of getBitmap.
            if(frame==null&&(iconRail()||copyOffThread))return null;
            if(frame==null)frame=RailFramePreview.capture(texture,canvasWidth,canvasHeight);
            if(frame!=null)return frame;
            android.util.Log.w("WorkbenchScene","RAIL_PREVIEW_UNAVAILABLE id="+id+" display="+display+" pkg="+packageName);
            return railPreview!=null&&railPreview.hasImage()?railPreview:null;
        }
        void retainRailFrame(RailFramePreview frame){
            resetWakeState();
            // Invalidate a posted reveal even if both copies failed.
            railPreviewGate.reset();
            railPreviewClearPosted=false;
            if(frame==null||SecureWindowPolicy.isProtected(secureWindow.kind()))
                frame=RailFramePreview.identity(texture,badge.icon.getDrawable());
            if(railPreview!=frame)setRailFrame(frame);
        }
        void awaitRailFrame(long frameAfter){awaitRailFrame(frameAfter,false);}
        void awaitRailFrame(long frameAfter,boolean rotation){
            // A failed/blocked copy uses the shared icon veil. Keep it through the same
            // first-frame gate as an image, even when the resume RPC has already returned.
            if(railPreview==null&&!(hyperMode()&&activityPaused&&ready))return;
            railPreviewClearPosted=false;
            int ticket=railPreviewGate.await(frameAfter,rotation);
            revealRailFrame();
            // Even an immediately posted clear can be overtaken by a resize or pause.
            main.postDelayed(()->{
                if(railPreviewGate.expire(ticket)){
                    revealRailFrame();
                    if(rotation)syncRailActivity();
                }
            },RailActivityPolicy.PreviewGate.GRACE_MS);
        }
        void resumeRailFrameForResize(long frameAfter){
            if(railPreview==null)return;
            // A temporary wake can submit a cleared buffer while the app changes orientation.
            // Keep the frame the user last saw if the card will return to its paused state.
            if(!isWindowKeptActive(AppWindow.this)&&!railPrimary(this)){
                railPreviewClearPosted=false;
                railPreviewGate.holdForResize(frameAfter);
            }else awaitRailFrame(frameAfter);
        }
        boolean canRevealRailFrame(int ticket){
            return (inputResize==null||!inputResize.rotationWake||inputResize.obsolete||inputResize.rotationAcknowledged)
                    &&!wakeGate.pending()&&railPreviewGate.canReveal(ticket,lastFrameTimestampNanos,
                    ready&&frames>0&&activeSurface!=null&&!canvasCommits.blocksPresentation(requestedCanvas)
                    &&!removed&&!closing&&!ending&&!switchingDefinition&&!paused&&!stopped)
                    &&!stageSurfaceBlocksInput(this)&&!railActivity.isPaused(display);
        }
        // Check only while a split preview is eligible to clear. Its original timeout
        // still wins for video/continuous producers. Never remove children in dispatchDraw.
        void afterSplitBurst(java.util.function.BooleanSupplier checking,Runnable reveal){
            main.post(new Runnable(){
                final WindowCanvasPolicy.SplitFrames burst=new WindowCanvasPolicy.SplitFrames();
                @Override public void run(){
                    // Both reveal callbacks revalidate ownership, even on expiry or cancellation.
                    if(!checking.getAsBoolean()||burst.settled(frames))reveal.run();
                    else scene.postOnAnimation(this);
                }
            });
        }
        void revealRailFrame(){
            if(!railPreviewGate.waiting()||railPreviewClearPosted)return;
            int ticket=railPreviewGate.generation();
            if(!canRevealRailFrame(ticket))return;
            railPreviewClearPosted=true;
            // Texture callbacks run inside dispatchDraw. Recheck after layout/lifecycle changes.
            Runnable reveal=()->{
                if(railPreviewGate.generation()!=ticket)return;
                railPreviewClearPosted=false;
                if(canRevealRailFrame(ticket)){
                    boolean resumePauses=railPreviewGate.deferSidePause();
                    boolean iconVeil=hyperMode()&&railPreview==null;
                    clearRailFrame();
                    if(iconVeil)syncResizeVeil();
                    if(resumePauses)syncRailActivity();
                }
            };
            if(checkSplitFrames&&railPreview!=null&&railPreview.hasCanvasPreview()
                    &&workspaceMode()==WorkspaceMode.STAGE&&!railPreviewGate.expired())
                afterSplitBurst(()->railPreviewGate.generation()==ticket&&!railPreviewGate.expired(),reveal);
            else main.post(reveal);
        }
        void clearRailFrame(){
            railPreviewGate.reset();
            railPreviewClearPosted=false;
            boolean hadPreview=railPreview!=null;
            if(hadPreview)removeView(railPreview);
            describePausedIdentity(false);
            railPreview=null;
            if(hadPreview&&!removed&&!ending)syncDisplayMirror(this);
        }
        void retainFullscreenFrame(CanvasUpdate update){retainFullscreenFrame(update,false);}
        void retainFullscreenFrame(CanvasUpdate update,boolean fillBounds){
            deactivateMirror();
            if(fullscreenPreview==null&&frames>0&&texture.isAvailable()){
                float scale=Math.min(1f,960f/Math.max(canvasWidth,canvasHeight));
                Bitmap image=texture.getBitmap(Math.max(1,Math.round(canvasWidth*scale)),Math.max(1,Math.round(canvasHeight*scale)));
                if(image!=null){
                    showResizePreview(update,image,fillBounds);
                }
            }else if(fullscreenPreview!=null&&fillBounds){
                fullscreenPreview.setScaleType(ImageView.ScaleType.FIT_XY);
                fullscreenPreview.setBackgroundColor(Color.TRANSPARENT);
            }
            if(fullscreenPreview!=null){fullscreenPreviewUpdate=update;fullscreenPreviewAfter=0;}
        }
        void showResizePreview(CanvasUpdate update,Bitmap image,boolean fillBounds){
            if(update.stageSplit)deactivateMirror();
            fullscreenPreview=new ImageView(StageActivity.this);
            fullscreenPreview.setScaleType(fillBounds?ImageView.ScaleType.FIT_XY:ImageView.ScaleType.FIT_CENTER);
            fullscreenPreview.setBackgroundColor(fillBounds?Color.TRANSPARENT:Color.rgb(39,48,61));
            if(fillBounds&&update.stageSplit){
                OpenCanvasResizePreview preview=OpenCanvasResizePreview.forStageSplit(
                        image,canvasWidth,canvasHeight,update.size,update.bottomAligned);
                preview.setPaneSize((float)width.value,(float)height.value);
                fullscreenPreview.setImageDrawable(preview);
            }else if(fillBounds&&(openCanvasMode()||hyperMode()&&!externalStageActive()||workspaceMode()==WorkspaceMode.STAGE&&externalStageActive())){
                OpenCanvasResizePreview preview=new OpenCanvasResizePreview(image,canvasWidth,canvasHeight,update.size,pairPreview);
                preview.setPaneSize((float)width.value,(float)height.value);
                fullscreenPreview.setImageDrawable(preview);
            }else fullscreenPreview.setImageBitmap(image);
            addView(fullscreenPreview,indexOfChild(cover),new FrameLayout.LayoutParams(-1,-1));
            fullscreenPreviewUpdate=update;
            fullscreenPreviewAfter=0;
        }
        boolean canPreviewResize(){return canPreviewResize(false);}
        boolean canPreviewResize(boolean allowRailCrop){
            return ready&&frames>0&&!removed&&!closing&&!activityPaused&&activeSurface!=null
                    &&railPreview==null&&fullscreenPreview==null&&region==null&&(!cropApplied||allowRailCrop)
                    &&secureWindow.kind()==SecureWindowPolicy.KIND_NONE&&cover.getVisibility()!=VISIBLE;
        }
        void revealFullscreenFrame(){
            if(fullscreenPreviewUpdate!=null&&fullscreenPreviewAfter>0&&activeSurface!=null)
                revealFullscreenFrame(activeSurface.getTimestamp());
        }
        void revealFullscreenFrame(long timestamp){
            if(fullscreenPreviewUpdate!=null&&requestedCanvas!=fullscreenPreviewUpdate.size&&activeSurface!=null
                    &&fullscreenPreviewAfter>0&&timestamp>=fullscreenPreviewAfter)postClearFullscreenPreview();
        }
        void postClearFullscreenPreview(){
            CanvasUpdate update=fullscreenPreviewUpdate;
            if(update==null)return;
            fullscreenPreviewAfter=0;
            if(checkSplitFrames&&update.stageSplit&&activeSurface!=null){
                afterSplitBurst(()->fullscreenPreviewUpdate==update,()->{
                    if(fullscreenPreviewUpdate==update)clearFullscreenPreview();
                });
                return;
            }
            // TextureView delivers its frame callback while its parent is drawing its children.
            // A queued display change can first deliver a WM transition snapshot.
            // Keep its preview through one more transition, without blocking focus-only changes.
            main.postDelayed(()->{if(fullscreenPreviewUpdate==update)clearFullscreenPreview();},
                    update.settleTrioResize?TILED_RESIZE_SETTLE_MS:0L);
        }
        void clearFullscreenPreview(){
            if(fullscreenPreview==null)return;
            boolean restoreSpatial=fullscreenPreviewUpdate!=null&&fullscreenPreviewUpdate.spatialPreview
                    &&spatialMode()&&!removed&&!closing&&!ending;
            boolean restorePose=fullscreenPreviewUpdate!=null&&fullscreenPreviewUpdate.stageFrame!=null
                    &&fullscreenPreviewUpdate.revision==canvasRevision&&!removed&&!ending&&!closing;
            if(fullscreenPreviewUpdate!=null)fullscreenPreviewUpdate.stageFrame=null;
            removeView(fullscreenPreview);
            fullscreenPreview.setImageDrawable(null);
            fullscreenPreview=null;fullscreenPreviewUpdate=null;
            // A stationary scene will not get another animation callback after the reveal.
            if(restorePose)applyFrame();
            if(restoreSpatial){syncSpatialWindows();drawSpatialWindows();}
            if(!ending&&!removed){
                updateSplitDivider();syncRailActivity();
                if(!restoreRibbonMirrorsAfterResize())syncDisplayMirror(this);
            }
        }
        void holdResizeVeil(CanvasUpdate update){
            resizeVeilUpdate=update;
            resizeVeilAfter=0;
            syncResizeVeil();
        }
        void revealResizeVeil(){
            if(resizeVeilUpdate!=null&&resizeVeilAfter>0&&activeSurface!=null)
                revealResizeVeil(activeSurface.getTimestamp());
        }
        void revealResizeVeil(long timestamp){
            if(resizeVeilUpdate!=null&&requestedCanvas!=resizeVeilUpdate.size&&activeSurface!=null
                    &&resizeVeilAfter>0&&timestamp>=resizeVeilAfter)postClearResizeVeil();
        }
        void postClearResizeVeil(){
            CanvasUpdate update=resizeVeilUpdate;
            if(update==null)return;
            resizeVeilAfter=0;
            main.post(()->{if(resizeVeilUpdate==update)clearResizeVeil(update);});
        }
        void clearResizeVeil(CanvasUpdate expected){
            if(resizeVeilUpdate==null||(expected!=null&&resizeVeilUpdate!=expected))return;
            resizeVeilUpdate=null;resizeVeilAfter=0;
            if(!ending&&!removed){
                syncResizeVeil();updateSplitDivider();syncRailActivity();
                if(expected!=null)restoreRibbonMirrorsAfterResize();
            }
        }
        boolean railCanvasReady(){
            return requestedCanvas==null||requestedCanvas==detachedCanvas&&canvasCommits.fitted(requestedCanvas);
        }
        void waitForDetachedFrame(){
            int ticket=pauseFrameGate.holdSnapshot(System.nanoTime()+TILED_SLOW_RESIZE_SETTLE_MS*1_000_000L);
            main.postDelayed(()->{
                if(pauseFrameGate.releaseSnapshot(ticket)&&!removed&&!ending)syncRailActivity();
            },INTERACTION_FRAME_GRACE_MS);
        }
        void commitCanvasFrame(){
            if(!canvasCommits.isEmpty()&&activeSurface!=null)commitCanvasFrame(activeSurface.getTimestamp());
        }
        void commitCanvasFrame(long timestamp){
            if(canvasCommits.isEmpty()||activeSurface==null||frames==0||removed||ending||fullscreenMotion.waitingForLayout())return;
            boolean fitted=canvasCommits.fitted(requestedCanvas);
            CanvasSize size=canvasCommits.ready(timestamp);if(size==null)return;
            // An editor may produce its first late frame in response to the very first tap.
            // If the pane was already fitted at timeout its input coordinates have not changed.
            boolean alreadyFitted=fitted&&bufferEdge==0&&requestedCanvas==size
                    &&size.matches(canvasWidth,canvasHeight,canvasDensity,portraitCanvas);
            if(!alreadyFitted)cancelTouch();
            boolean returning=inputResize!=null&&inputResize.fromTiles&&inputResize.size==size;
            if(detachedCanvas==size){
                detachedCanvas=null;
                // WM can composite the old split snapshot into the first correctly sized
                // buffer. Keep only this pane live through that transition before capture.
                if(!alreadyFitted&&!slots.primaryCard(id)&&!isWindowKeptActive(this)){
                    checkDetachedFrame=canvasRevision;
                    waitForDetachedFrame();
                }
            }
            if(!alreadyFitted)layoutCanvas(size);
            if(requestedCanvas==size)requestedCanvas=null;
            if(inputResize!=null&&(inputResize.awaitFrame||inputResize.veilResize)&&inputResize.size==size)inputResize=null;
            // Retarget from the current pane as matching pixels and canvas dimensions arrive.
            boolean dragging=splitDivider.dragging()||parallelDividers.dragging()||(hyperDividers!=null&&hyperDividers.dragging());
            directRotation.complete(size,!alreadyFitted&&!dragging&&!paused&&!stopped);
            if(returning&&!dragging)fitReturningPane();
            // A delayed frame from a previous resize must not retarget a live drag.
            if(openCanvasDragging())applyOpenCanvasFrame();
            else{
                arrange(!dragging&&!paused&&!stopped);
                if(!dragging)applyFrame();
            }
            // A static app may submit only this one frame. After a deferred commit,
            // recheck its resize preview here. showFrame also rechecks the rail preview.
            if(fullscreenPreviewUpdate!=null&&fullscreenPreviewUpdate.size==size){
                CanvasUpdate update=fullscreenPreviewUpdate;
                if(update.stageFrame!=null&&(update.stageAspectChange||!update.sceneResize&&presentation.workspaceFullscreen())){
                    // During expansion or an app orientation change WM can still composite its old snapshot after
                    // the first buffer. Let a later frame reveal the app, or use the existing
                    // bounded fallback in canvasResized if a static app draws no more frames.
                    fullscreenPreviewAfter=Math.max(fullscreenPreviewAfter,
                            System.nanoTime()+TILED_SLOW_RESIZE_SETTLE_MS*1_000_000L);
                }else if(update.rotationPreview!=null||update.pairResize||update.stageSplit||update.stageFrame!=null){
                    // The first frame after a late resize can still be a transition snapshot.
                    long now=System.nanoTime();
                    if(update.rotationPreview!=null){
                        fullscreenPreviewAfter=update.rotationPreview.onFirstFrame(fullscreenPreviewAfter,now,TILED_SLOW_RESIZE_SETTLE_MS);
                        main.postDelayed(()->{
                            if(fullscreenPreviewUpdate==update)clearFullscreenPreview();
                        },(fullscreenPreviewAfter-now)/1_000_000L+25L);
                    }else if(update.splitSettle!=null){
                        fullscreenPreviewAfter=update.splitSettle.onFirstFrame(fullscreenPreviewAfter,now,25L);
                        main.postDelayed(()->{
                            if(fullscreenPreviewUpdate==update)clearFullscreenPreview();
                        },update.splitSettle.fallbackDelayMs(now));
                    }else{
                        fullscreenPreviewAfter=OpenCanvasResizePreview.pairRevealTime(fullscreenPreviewAfter,now);
                        main.postDelayed(()->{
                            if(fullscreenPreviewUpdate==update)clearFullscreenPreview();
                        },(fullscreenPreviewAfter-now)/1_000_000L+25L);
                    }
                }
                revealFullscreenFrame();
            }
            if(wakeGate.pending())completeWakeIfReady();
            showFrame();finishSplitPreview();
            main.post(StageActivity.this::syncRailActivity);
        }
        void fitReturningPane(){
            // Only this pane changed aspect. Keep the other windows' motion intact.
            if(workspaceMode()!=WorkspaceMode.STAGE||!slots.primaryCard(id)||removed||closing||movingWindow!=null)return;
            StageLayout.Bounds pane=windowTarget(this);
            x.snap(pane.left);y.snap(pane.top);
            width.snap(pane.width());height.snap(pane.height());
        }
        void layoutCanvas(CanvasSize size){
            applyCanvasSize(size);
            if(bufferEdge==0)measure(View.MeasureSpec.makeMeasureSpec(canvasWidth,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(canvasHeight,View.MeasureSpec.EXACTLY));
            layout(getLeft(),getTop(),getLeft()+canvasWidth,getTop()+canvasHeight);
        }
        void applyCanvasSize(CanvasSize size){
            if(requestedCanvas==size){
                phonePaneBase=requestedPhonePaneBase;
                canvasImeAligned=requestedImeAligned;
                canvasImeHeightClamped=requestedImeHeightClamped;
            }
            fullscreenCanvasFailed=false;
            canvasWidth=size.width;canvasHeight=size.height;canvasDensity=size.density;
            portraitCanvas=size.portraitCompatibility;
            setLayoutParams(atOrigin(canvasWidth,canvasHeight));sizeRenderTarget();
        }
        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st,int w,int h){}
        void sizeRenderTarget(){
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)texture.getLayoutParams();
            int edge=bufferEdge>0?bufferEdge:FrameLayout.LayoutParams.MATCH_PARENT;
            if(params.width!=edge||params.height!=edge)texture.setLayoutParams(atOrigin(edge,edge));
            SurfaceTexture surface=texture.getSurfaceTexture();
            if(surface!=null)surface.setDefaultBufferSize(bufferEdge>0?bufferEdge:canvasWidth,bufferEdge>0?bufferEdge:canvasHeight);
        }
        // Keep consuming through the fling. On high-refresh panels, starving
        // the scrolling producer's queue increased its presentation latency.
        boolean ribbonScroll;
        void setTextureCovered(boolean covered){
            boolean requiresPixels=refreshSample.videoClient||capabilitySignals==null||capabilitySignals.isGame();
            boolean canSkipDraw=LiveMirrorPolicy.canSkipTextureDraw(covered,hyperMode(),requiresPixels,
                    secureWindow.kind()!=SecureWindowPolicy.KIND_NONE,activeSurface!=null&&ready,
                    postReclaimPending,wakeGate.pending(),requestedCanvas!=null,inputResize!=null,!canvasCommits.isEmpty());
            LiveMirrorPolicy.TextureMode mode=LiveMirrorPolicy.textureMode(canSkipDraw,
                    refreshRatePolicy.maxRefreshRate()>0f,ribbonBacking.touchBoost(),ribbonScroll,ribbonBacking.sampling());
            // Keep TextureView visible for buffer consumption and cadence. HWUI can
            // skip empty damage under the mirror. Resize veils own the normal alpha.
            float alpha=mode==LiveMirrorPolicy.TextureMode.SAMPLE_ONLY?0f:1f;
            if(texture.getTransitionAlpha()!=alpha)texture.setTransitionAlpha(alpha);
            int visibility=mode==LiveMirrorPolicy.TextureMode.HIDDEN?View.INVISIBLE:View.VISIBLE;
            if(texture.getVisibility()==visibility)return;
            // Leave the surface attached. TextureView latches the latest buffer on
            // return. Never let the gap count as a slow content sample.
            refreshSample.reset();
            texture.setVisibility(visibility);
        }
        void deactivateMirror(){
            if(mirror==null)return;
            if((oneStepMode()||hyperMode()||openCanvasMode()||parallelMode()||returningFromTiles)&&!paused&&!stopped&&!ending)mirror.handOffToTexture();
            else mirror.deactivate();
        }
        void releaseMirror(){if(mirror!=null)mirror.releaseControl();}
        void destroyMirror(){if(mirror!=null){mirror.destroy();mirror=null;}}
        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st){if(st==activeSurface){discardPreparedFrame(this);if(scrollLink.contains(this))scrollLink.clear();pendingPhysicalReturn=false;releaseMirror();if(load!=null){loads.cancel(load,android.os.SystemClock.uptimeMillis());load=null;}activeSurface=null;syncKeepScreenOn();postClearFullscreenPreview();postClearResizeVeil();android.util.Log.i("WorkbenchScene","SURFACE_DESTROY "+name);cancelTouch();ready=false;resetFrameCount();lastFrameTimestampNanos=0L;minValidFrameNanos=0L;postReclaimPending=false;postReclaimFrameAfterNanos=0L;sawDeferredZeroTimestampFrame=false;backingProtectionGeneration++;pauseFrameGate.reset();resetWakeState();wakeCoverShown=false;frameTimedOut=false;earlyFrameRecoveryGeneration++;cover.showStatus("正在接续");syncTextureOpacity();}return true;}
        void renewRenderTarget(){
            discardPreparedFrame(this);
            if(scrollLink.contains(this))scrollLink.clear();
            // Some OEMs leave an off-screen consumer with a stale queue after canvas resize.
            // Replace only its render target, keeping the app task and display alive.
            pendingPhysicalReturn=false;releaseMirror();
            cancelTouch();ready=false;resetFrameCount();lastFrameTimestampNanos=0L;minValidFrameNanos=0L;postReclaimPending=false;postReclaimFrameAfterNanos=0L;sawDeferredZeroTimestampFrame=false;backingProtectionGeneration++;pauseFrameGate.reset();resetWakeState();wakeCoverShown=false;frameTimedOut=false;earlyFrameRecoveryGeneration++;activeSurface=null;cover.showStatus("正在接续");
            removeView(texture);texture=new TextureView(StageActivity.this);texture.setOpaque(false);textureOpaque=false;texture.setSurfaceTextureListener(this);
            if(cropApplied)applyTextureCrop();
            addView(texture,0,atOrigin(bufferEdge>0?bufferEdge:-1,bufferEdge>0?bufferEdge:-1));
        }
        @Override public void cancelTouch(){
            if(externalPresenter!=null)externalPresenter.interruptTouchScroll(this);
            if(supportsPlayerBrightness)playerBrightness.cancel(display);
            if(touching&&lastTouch!=null){
                MotionEvent cancel=obtainCancelEvent(lastTouch);
                if(cancel!=null){forwardVerified(this,cancel);cancel.recycle();}
            }
            finishTouch();
        }
        void finishTouch(){
            desktopMouse.release(this);
            touching=false;
            touchMovedBeyondSlop=false;
            stylusGuard.finish(id);
            lastTouchSnapshotAt=0;
            touchDownElapsedMs=0;
            touchDownWallMs=0;
            if(lastTouch!=null){lastTouch.recycle();lastTouch=null;}
        }
    }
    private final class LoadRequest {
        final AppWindow window;final SurfaceTexture texture;int metadataGeneration;
        boolean reusedTask,opened;
        LoadRequest(AppWindow window,SurfaceTexture texture){this.window=window;this.texture=texture;}
        void start(){
            AppWindow w=window;
            if(ending||w.removed||w.activeSurface!=texture||w.load!=this||w.returningToSystem){
                if(w.load==this)w.load=null;
                loads.failed(this,SystemClock.uptimeMillis());
                return;
            }
            metadataGeneration=w.metadataGeneration;
            if(!w.available){
                w.failed=true;w.ready=false;w.launchAuthorized=false;
                if(w.load==this)w.load=null;
                w.cover.showStatus("应用暂不可用 · 配置已保留");failWindowSelection(w,false);loads.failed(this,SystemClock.uptimeMillis());syncRailActivity();return;
            }
            boolean rebind=w.requested;
            opened=false;
            w.failed=false;w.ready=false;
            if(!rebind&&w.display<0&&resizeSurface(w,false,presentation.workspaceFullscreen())
                    &&workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(w.id)&&(w.cover.hasPreview()||w.coldHandoff!=null)
                    &&!animating&&!resizing&&w.width.value>0&&w.height.value>0){
                // A cold launch can replace the provisional rail canvas after the slot
                // has settled. Keep the cover in its pane through that layout pass.
                w.pose.applyBounds(w,(float)w.x.value,(float)w.y.value,(float)w.width.value,
                        (float)w.height.value,w.canvasWidth,w.canvasHeight);
            }
            w.requested=true;
            w.resetFrameCount();w.lastFrameTimestampNanos=0L;w.minValidFrameNanos=System.nanoTime();w.postReclaimPending=false;w.postReclaimFrameAfterNanos=0L;w.sawDeferredZeroTimestampFrame=false;w.backingProtectionGeneration++;w.pauseFrameGate.reset();
            w.cover.showStatus("正在接续");w.syncTextureOpacity();
            Surface surface=new Surface(texture);IWorkbenchService remote=service;
            int width=w.canvasWidth,height=w.canvasHeight,dpi=w.canvasDensity,bufferEdge=w.plannedBufferEdge;
            boolean ignoreRestrictions=w.plannedIgnoreRestrictions;
            float outputHz=!rebind&&Build.VERSION.SDK_INT>=34&&externalStageActive()?externalPresenter.outputRefreshRate():0f;
            android.util.Log.i("WorkbenchLoad","START id="+w.id+" rebind="+rebind+" "+w.component);
            worker.execute(()->{
                Bundle response;
                try{
                    if(rebind)response=remote.rebindInstanceSurface(w.windowId,surface,session);
                    else response=openConfiguredLiveWindow(remote,w,surface,width,height,dpi,bufferEdge,ignoreRestrictions,outputHz);
                }
                catch(Exception error){response=new Bundle();response.putString("detail",error.toString());}
                finally{surface.release();}
                Bundle result=response==null?Bundle.EMPTY:response;main.post(()->{
                    long now=android.os.SystemClock.uptimeMillis();
                    reusedTask = result.getBoolean("reusedTask");
                    long frameAfterNanos = result.getLong("frameAfterNanos", 0L);
                    if(result.getBoolean("success")){
                        opened=true;
                        int openedDisplayId=result.getInt("displayId");
                        if(w.activeSurface==texture){
                            if(frameAfterNanos>0L){
                                w.minValidFrameNanos=frameAfterNanos;
                                if(w.frames>0&&!StageReenterPolicy.acceptsFrame(true,openedDisplayId,w.lastFrameTimestampNanos,frameAfterNanos)){
                                    w.resetFrameCount();
                                }
                                if(w.frames>0){w.minValidFrameNanos=0L;w.sawDeferredZeroTimestampFrame=false;}
                            }else{
                                w.minValidFrameNanos=0L;
                            }
                        }
                        loads.opened(this,now,reusedTask);
                        activityProbe.markActive(now);
                        if(w.activeSurface==texture&&w.frames>0){
                            w.pauseFrameGate.onFrame(w.frames);
                            loads.frame(this,now);
                            if(w.load==this)w.load=null;
                            main.post(StageActivity.this::syncRailActivity);
                        }else if(w.activeSurface==texture&&w.sawDeferredZeroTimestampFrame){
                            main.postDelayed(()->{
                                if(ending||w.removed||w.activeSurface!=texture||w.load!=this||!w.ready||w.frames>0||!w.sawDeferredZeroTimestampFrame)return;
                                w.sawDeferredZeroTimestampFrame=false;
                                w.minValidFrameNanos=0L;
                                w.frames=1;
                                w.pauseFrameGate.onFrame(1);
                                loads.frame(this,android.os.SystemClock.uptimeMillis());
                                w.load=null;
                                scheduleLoads();
                                w.showFrame();
                                main.post(StageActivity.this::syncRailActivity);
                            },StageReenterPolicy.ZERO_TIMESTAMP_REVEAL_FALLBACK_MS);
                        }
                    }else{
                        loads.failed(this,now);
                        if(w.load==this)w.load=null;
                    }
                    android.util.Log.i("WorkbenchLoad","OPENED id="+w.id+" ok="+result.getBoolean("success")+" reused="+result.getBoolean("reusedTask")+" frames="+w.frames);
                    if(ending||switchingDefinition)return;
                    if(w.removed){if(result.getBoolean("success"))worker.execute(()->{try{remote.closeLiveWindow(result.getInt("displayId"),session);}catch(Exception ignored){}});scheduleLoads();return;}
                    if(result.getBoolean("success")){
                        if(externalPresenter!=null)externalPresenter.onSessionReady();
                        if(!rebind)w.openedIgnoreRestrictions=ignoreRestrictions;
                        int openedDisplay=result.getInt("displayId");
                        boolean displayChanged=w.display!=openedDisplay;
                        int previousDisplay=w.display;
                        if(displayChanged){
                            focusGate.invalidate();
                            if(rebind&&previousDisplay>0){
                                railActivity.remapDisplay(previousDisplay,openedDisplay);
                                w.activityPaused=railActivity.isPaused(openedDisplay);
                                if(w.supportsPlayerBrightness)playerBrightness.cancel(previousDisplay);
                            }else{
                                railActivity.forget(previousDisplay);railActivity.forget(openedDisplay);w.activityPaused=false;w.pauseEscapeGuard.onResumedOrReset();railActivityFailed=false;
                            }
                            w.clearRailFrame();
                            w.portraitLayout.reset();w.portraitSourceValid=false;w.portraitImeKnown=false;
                            w.portraitImeVisible=false;w.portraitProbedAt=0;
                            w.secureWindow.reset();
                        }
                        w.setLiveDisplay(openedDisplay);
                        if(displayChanged&&rebind){
                            syncPlayerBrightness();
                            syncTransferCatchers();
                        }
                        w.pendingCloseDisplay=-1;
                        w.emptyReleaseOnly=false;
                        if(screenOffPaused)reconcileScreenOffDisplays();
                        w.bufferEdge=result.getInt("bufferEdge");w.sizeRenderTarget();
                        if(result.getBoolean("phoneImeFailed")&&phoneKeyboardRequested())noticePhoneImeFailure();
                        if(rebind&&w.frames==0&&railActivity.inactive(openedDisplay)&&!w.returnAfterOpen){
                            w.pauseFrameGate.resizeResumed(0,0);
                            resumeRailCard(w,StageActivity.this::syncRailActivity,null);
                        }
                        if(w.returnAfterOpen){
                            w.returnAfterOpen=false;
                            // A pre-update helper can reject handoff. Keep the newly opened surface usable.
                            if(w.activeSurface==texture&&w.available&&metadataGeneration==w.metadataGeneration){
                                w.ready=true;
                                w.showFrame();
                                syncKeepScreenOn();
                            }
                            returnWindowToSystem(w,openedDisplay,null,()->detachWindow(w,true));
                            scheduleLoads();
                            return;
                        }
                        if(w.reflowAfterOpen){w.reflowAfterOpen=false;layoutDirty=true;}
                        if(!w.available||metadataGeneration!=w.metadataGeneration){
                            w.failed=true;w.ready=false;
                            if(w.available)retryWindow(w);
                            else{
                                w.launchAuthorized=false;
                                failWindowSelection(w,false);syncRailActivity();
                            }
                            scheduleLoads();return;
                        }
                        if(w.windowId.equals(pendingAppLockWindowId))pendingAppLockWindowId=null;
                        if(w.activeSurface==texture){
                            w.ready=true;
                            if(!rebind&&w.coldHandoff==null&&w.cover.hasPreview()&&workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(w.id))
                                w.coldHandoff=new ColdCardHandoff();
                            w.showFrame();syncKeepScreenOn();
                            if(w.frames==0){
                                int recoveryGen=++w.earlyFrameRecoveryGeneration;
                                main.postDelayed(()->{
                                    if(!ending&&!w.removed&&!w.closing&&w.earlyFrameRecoveryGeneration==recoveryGen&&w.ready&&w.frames==0){
                                        recoverWindowFrame(w,true);
                                    }
                                },StageReenterPolicy.EARLY_FRAME_RECOVERY_MS);
                            }
                            boolean choosing=finishLoadedSelection(w,null);
                            refreshPrimaryGrips(w);
                            updateTitle();
                            if(!choosing)focusCurrent();
                            if(oneStepMode()&&oneStepController!=null)oneStepController.syncWindows();
                        }
                    }else{
                        if(w.returnAfterOpen){
                            w.returnAfterOpen=false;
                            w.requested=false;
                            detachWindow(w,true);
                            scheduleLoads();
                            return;
                        }
                        w.requested=false;w.failed=true;w.reflowAfterOpen=false;w.minValidFrameNanos=0L;w.postReclaimPending=false;w.postReclaimFrameAfterNanos=0L;w.sawDeferredZeroTimestampFrame=false;w.syncTextureOpacity();
                        if(!rebind&&w.display<0){canvasBudget.release(w.id);w.qualityChosen=false;w.plannedBufferEdge=0;}
                        boolean waitingForUnlock=result.getBoolean("appLockPending");
                        failWindowSelection(w,waitingForUnlock);
                        if(waitingForUnlock)pendingAppLockWindowId=w.windowId;
                        else{
                            w.launchAuthorized=false;
                            if(w.windowId.equals(pendingAppLockWindowId))pendingAppLockWindowId=null;
                        }
                        if(w.activeSurface==texture){
                            w.ready=false;
                            String status=result.getString("userMessage");
                            if(status==null||status.isEmpty()){
                                status=LiveLaunchPolicy.userMessageForFailure(result.getString("detail"));
                            }
                            w.cover.showStatus(status);
                            // After the picker closes, a rejected launch has no editor to take
                            // over its pending IME request. Only the selected failure owns this handoff.
                            if(!waitingForUnlock&&!rebind&&!externalStageActive()&&w.display<0
                                    &&hasWindowFocus()&&w==inputTarget()&&!selection.awaitingOpen()){
                                rebindLiveIme(imeRouteGeneration);
                            }
                        }
                        // A rejected launch may have moved system focus back to the host.
                        // Resolve the current selection, including a later side-card tap.
                        if(oneStepMode()&&pendingAppLockWindowId==null&&!selection.awaitingOpen())focusCurrent();
                    }
                    getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("last_stage_report",result.getString("detail")).apply();
                    changed();scheduleLoads();
                });
            });
        }
    }
