    private boolean openCanvasDragging(){
        return openCanvasMode()&&(openCanvasDragBase!=null||canvasController!=null&&canvasController.peekDragging());
    }
    private void cancelOpenCanvasPeek(){
        if(canvasController!=null)canvasController.cancelPeek();
        openCanvasDragBase=null;
        openCanvasGrabberSlot=-1;
    }
    private boolean oneStepMode(){return presentation.oneStepMode();}
    private void registerModeController(StageModeController controller){
        if(controller!=null)modeControllers.put(controller.mode(),controller);
    }
    private void showModePicker(View anchor){
        showModePicker(anchor,null);
    }
    private void showModePicker(View anchor,Runnable onBack){
        if(ending)return;
        showWorkbenchDialog(StageModePanel.create(this,anchor,workspaceMode(),defaultWorkspaceMode,
                this::switchWorkspaceMode,this::setDefaultWorkspaceMode,onBack));
    }
    private void setDefaultWorkspaceMode(WorkspaceMode target){
        if(ending)return;
        WorkspaceMode resolved=WorkspaceModeSpec.resolveAvailableOrNull(target);
        if(defaultWorkspaceMode==resolved&&lastQueuedMenuPreferences!=null)return;
        defaultWorkspaceMode=resolved;
        saveMenuPreferences();
    }
    private void switchWorkspaceMode(WorkspaceMode target){
        if(ending||target==null)return;
        applyAppearance(style,target);
    }
    private void quickSwitchWorkspaceMode(){
        if(ending)return;
        FloatingHubConfig cfg=floatingHubConfig!=null?floatingHubConfig:FloatingHubConfig.DEFAULT;
        WorkspaceMode current=WorkspaceModeSpec.resolveAvailable(workspaceMode());
        WorkspaceMode target=WorkspaceModeSpec.nextQuickSwitchMode(cfg,current);
        if(target==null||target==current)return;
        switchWorkspaceMode(target);
        notice("已切换至 "+WorkspaceModeSpec.of(target).label);
    }
    private boolean iconRail(){return style.cardMode==WorkspaceStyle.CARDS_ICONS;}
    private boolean railHidden(){return style.railHidden||presentation.stageEnlarged();}
    private boolean topRail(){return !oneStepMode()&&layout().topRail();}
    private boolean horizontalRail(){return !oneStepMode()&&layout().horizontalRail();}
    private boolean bottomRail(){return !oneStepMode()&&layout().bottomRail();}
    private float sideTilt(){return oneStepMode()?0f:layout().sideTilt();}
    private void syncParallelTiles(){
        parallelTiles.sync(slots.activeCardIds());
        syncParallelVisibleToDraft();
    }
    private void syncParallelVisibleToDraft(){
        if(draft==null||!started||restoring||!parallelMode()||switchingDefinition)return;
        WorkspaceDefinition current=draft.snapshot();
        List<String> grid=parallelTiles.gridCardIds();
        if(grid.isEmpty())return;
        if(!cardsStartWith(current.cards,grid))slots.orderCardsFront(grid);
        if(!parallelTiles.matchesVisible(current.options.parallelVisibleCards))
            draft.options(draft.snapshot().options.parallelVisibleCards(grid));
    }
    private static boolean cardsStartWith(List<WorkspaceCard> cards,List<String> prefix){
        if(cards.size()<prefix.size())return false;
        for(int i=0;i<prefix.size();i++)if(!cards.get(i).id.equals(prefix.get(i)))return false;
        return true;
    }
    private int parallelTile(AppWindow w){
        WorkspaceCard card=slots.card(w.id);int actual=card==null?-1:parallelTiles.indexOf(card.id);
        int count=Math.min(ParallelSession.MAX_VISIBLE,parallelTiles.size()+(parallelInsertPreviewSlot>=0?1:0));
        return ParallelSession.displayedSlot(actual,parallelInsertPreviewSlot,count);
    }
    private StageLayout layout(){
        float uiDensity=stageDensity();
        boolean dockVisible=draft==null||draft.snapshot().options.dockVisible;
        boolean dockAutoHide=draft!=null&&draft.snapshot().options.dockAutoHide;
        boolean dockAlways=dockDisplayMode()==WorkspaceOptions.DockDisplayMode.ALWAYS;
        boolean stageEnlarged=presentation.stageEnlarged();
        if(geometry==null||!geometry.matches(scene.getWidth(),scene.getHeight(),uiDensity,presentation.workspaceFullscreen(),slots.size(),style,sideSecondaryActionVisible,stageEnlarged)
                ||geometryDockVisible!=dockVisible||geometryDockAutoHide!=dockAutoHide){
            geometry=new StageLayout(scene.getWidth(),scene.getHeight(),uiDensity,presentation.workspaceFullscreen(),slots.size(),style,sideSecondaryActionVisible,stageEnlarged);
            geometry.configureRailAdd(windowPreferences.enabled(Option.HIDE_RAIL_ADD),dockAlways);
            StageLayout normalCanvas=canvasLayout();
            StageLayout.Bounds normalPrimary=normalCanvas.canvasTarget(0,0);
            geometry.railAspectRatio=normalPrimary.width()/normalPrimary.height();
            geometry.railReferenceHeight=normalCanvas.railHeight();
            geometryDockVisible=dockVisible;
            geometryDockAutoHide=dockAutoHide;
        }
        geometry.dockInset=persistentDockActive()?dp(geometry.dockInsetDp()):0;
        geometry.dockRevealWidth=0;
        int topReserve=0,bottomReserve=0;
        int controlSlot=StageLayout.RAIL_CONTROL_NONE;
        if(workspaceMode()==WorkspaceMode.STAGE&&!geometry.horizontalRail()&&!railHidden()&&toolbar!=null){
            StageChromePolicy.GlobalControl ctrl=globalControlFor(false);
            if(ctrl==StageChromePolicy.GlobalControl.STAGE_BAR){
                int barHeight=toolbar.desiredHeightPx(Math.round(geometry.railWidth()));
                if(isStageBarBottom()){
                    controlSlot=StageLayout.RAIL_CONTROL_BOTTOM;
                    int bottomOffset=stageBarBottomOffsetPx(geometry.viewportWidth(),geometry.phonePortrait(),
                            geometry.railWidth(),Math.round(geometry.dockInset));
                    bottomReserve=bottomOffset+barHeight+dp(6);
                }else{
                    controlSlot=StageLayout.RAIL_CONTROL_TOP;
                    int toolbarTop=presentation.immersive()?Math.max(dp(4),menuCutoutTop):0;
                    topReserve=toolbarTop+barHeight+dp(6);
                }
            }
        }else if(workspaceMode()!=WorkspaceMode.STAGE||geometry.horizontalRail()||railHidden()){
            controlSlot=StageLayout.RAIL_CONTROL_TOP;
        }
        geometry.railControlSlot=controlSlot;
        geometry.topControlReservePx=topReserve;
        geometry.bottomControlReservePx=bottomReserve;
        return geometry;
    }
    private StageLayout canvasLayout(){return canvasLayout(false,false);}
    private StageLayout canvasLayout(boolean fullscreen){return canvasLayout(fullscreen,false);}
    private StageLayout canvasLayout(boolean fullscreen,boolean enlarged){
        // The laid-out scene is authoritative: WindowMetrics can report different bar insets.
        // A fullscreen cold start or rotation has no measured normal rail reference yet.
        float uiDensity=stageDensity();
        int width,height;
        if(fullscreen||externalStageActive()){
            width=Math.max(1,externalStageActive()&&scene.getWidth()<=1?externalPresenter.stageWidth():scene.getWidth());
            height=Math.max(1,externalStageActive()&&scene.getHeight()<=1?externalPresenter.stageHeight():scene.getHeight());
        }
        else if(normalScene.resolve(backdropHost.getWidth(),backdropHost.getHeight(),uiDensity,
                presentation.immersive(),scene.getWidth(),scene.getHeight())){
            width=normalScene.width();height=normalScene.height();
        }else{
            android.graphics.Rect bounds=WindowCompat.currentWindowBounds(this);
            WindowInsets metricsInsets=backdropHost.getRootWindowInsets();
            if(metricsInsets==null)metricsInsets=WindowCompat.currentWindowInsets(this,backdropHost);
            android.graphics.Insets safe=metricsInsets!=null
                    ?backdropHost.safeInsets(metricsInsets,bounds.width(),bounds.height(),uiDensity)
                    :android.graphics.Insets.NONE;
            width=Math.max(1,bounds.width()-safe.left-safe.right);height=Math.max(1,bounds.height()-safe.top-safe.bottom);
        }
        StageLayout cached=enlarged
                ?(fullscreen?enlargedFullscreenCanvasGeometry:enlargedCanvasGeometry)
                :(fullscreen?fullscreenCanvasGeometry:normalCanvasGeometry);
        if(cached==null||!cached.matches(width,height,uiDensity,fullscreen,slots.size(),style,sideSecondaryActionVisible,enlarged)){
            cached=new StageLayout(width,height,uiDensity,fullscreen,slots.size(),style,sideSecondaryActionVisible,enlarged);
            if(enlarged){
                if(fullscreen)enlargedFullscreenCanvasGeometry=cached;else enlargedCanvasGeometry=cached;
            }else{
                if(fullscreen)fullscreenCanvasGeometry=cached;else normalCanvasGeometry=cached;
            }
        }
        cached.dockInset=reservesDockCanvas(cached)?dp(cached.dockInsetDp()):0;
        return cached;
    }
    private boolean reservesDockCanvas(StageLayout targetLayout){
        if(oneStepMode()||targetLayout.enlarged)return false;
        if(draft==null)return targetLayout.reservesDockCanvas(true,false);
        WorkspaceOptions options=draft.snapshot().options;
        return targetLayout.reservesDockCanvas(options.dockVisible,options.dockAutoHide);
    }
    private float railLeft(){return layout().railLeft();}
    private float railRight(){return layout().railRight();}
    private float railTop(){return layout().railTop();}
    private int sceneGap(){return layout().gap();}
    private float railBottom(){return layout().railBottom();}
    private float railWidth(){return layout().railWidth();}
    private int railEntries(){return layout().railEntries();}
    private void clampRail(){railOffset=layout().clampOffset(railOffset);}
    private void scrollRailTo(float offset){
        float next=layout().clampOffset(offset);
        // A gesture can take over a still-moving card even at the edge.
        if(next==railOffset&&!animating&&lastFrameNanos==0&&!layoutDirty&&!resizing)return;
        railOffset=next;
        arrange(false);
    }
    private StageLayout.Bounds target(int slot){return layout().target(slot,railOffset);}
    private StageLayout.Bounds visualTarget(int slot){return layout().target(slot,railOffset,true);}
    private StageLayout.Bounds cardTarget(AppWindow w){
        WorkspaceCard card=slots.card(w.id);
        return layout().target(slots.slotOf(w.id),railOffset,card!=null&&card.effectiveFreeform());
    }
    private boolean canResizeParallel(){
        return parallelMode()&&scene.getWidth()>0&&!ending&&!paused&&!stopped&&!externalPicker
                &&parallelResizeAxis==null&&!animating&&!trackingRail&&!dockDragging
                &&(activeDialog==null||!activeDialog.isShowing())&&(splitDivider==null||!splitDivider.dragging());
    }
    private boolean beginParallelResize(Axis axis){
        if(!canResizeParallel())return false;
        for(AppWindow w:windows)w.cancelTouch();
        parallelResizePreset=parallelLayout(false).preset();
        if(parallelResizePreset==null)return false;
        parallelResizeAxis=axis;
        parallelResizePending=parallelResizePreview=parallelFraction(parallelResizePreset,axis);
        return true;
    }
    private boolean usesSceneFractions(ParallelLayout.Preset preset){
        return adaptiveScene&&scenes.active!=null&&preset!=null&&preset.tileCount==scenes.active.slots;
    }
    private Axis sceneAxis(Axis axis){
        return StagePresentation.sceneAxis(axis,scene.getHeight()>scene.getWidth(),scenes.active.slots);
    }
    private float parallelFraction(ParallelLayout.Preset preset,Axis axis){
        return usesSceneFractions(preset)?presentation.sceneFraction(sceneAxis(axis)):presentation.parallelFraction(preset,axis);
    }
    private float[] displayedFractions(ParallelLayout.Preset preset,boolean preview){
        for(Axis axis:PARALLEL_AXES){
            parallelFractionScratch[axis.ordinal()]=preview&&parallelResizePreset==preset&&parallelResizeAxis==axis
                    ?parallelResizePreview:parallelFraction(preset,axis);
        }
        return parallelFractionScratch;
    }
    private ParallelLayout parallelLayout(boolean preview){
        return parallelLayout(preview,parallelInsertPreviewSlot);
    }
    private ParallelLayout parallelLayout(boolean preview,int insertion){
        int count=Math.min(ParallelSession.MAX_VISIBLE,parallelTiles.size()+(insertion>=0?1:0));
        boolean portrait=scene.getHeight()>scene.getWidth();
        int availableHeight=Math.max(1,scene.getHeight()-persistentDockInsetPx());
        boolean adaptive=adaptiveScene&&scenes.active!=null&&count==scenes.active.slots;
        boolean grid=presentation.useDefaultGrid(count,portrait,
                parallelTiles.enlarged(),adaptive);
        if(grid)return new ParallelLayout(scene.getWidth(),availableHeight,stageDensity(),ParallelSession.MAX_VISIBLE,
                displayedFractions(ParallelLayout.Preset.FOUR_GRID,preview),ParallelLayout.PAIR_AUTO,ParallelLayout.Preset.FOUR_GRID)
                .withGridSlots(insertion<0?parallelTiles.occupiedSlots():(1<<count)-1);
        int pairAxis=adaptive?ParallelLayout.PAIR_AUTO:presentation.parallelPairAxis();
        ParallelLayout.Preset preset=ParallelLayout.resolvePreset(count,portrait,
                pairAxis,adaptive?null:presentation.parallelPreset(count));
        return new ParallelLayout(scene.getWidth(),availableHeight,stageDensity(),count,
                displayedFractions(preset,preview),pairAxis,preset);
    }
    private void previewParallelResize(Axis axis,float coordinate){
        ParallelLayout committed=parallelLayout(false);
        float next=committed.constrainedFraction(axis,committed.fractionFor(axis,coordinate));
        if(next==parallelResizePending)return;
        parallelResizePending=next;
        if(parallelResizeFramePending)return;
        parallelResizeFramePending=true;
        Choreographer.getInstance().postFrameCallback(parallelResizeFrame);
    }
    private void applyParallelResizePreview(){
        ParallelLayout geometry=parallelLayout(true);
        for(AppWindow w:windows){
            if(w==parallelDragWindow||parallelTile(w)<0)continue;
            StageLayout.Bounds pane=windowTarget(w,geometry);
            if(w.x.value==pane.left&&w.y.value==pane.top&&w.width.value==pane.width()
                    &&w.height.value==pane.height())continue;
            w.x.snap(pane.left);w.y.snap(pane.top);w.width.snap(pane.width());w.height.snap(pane.height());
            applyParallelWindowPose(w);
        }
        if(parallelMode())parallelEmptySlots.update(scene,geometry);
        updateParallelDividers(geometry);
        syncResizeVeil();
    }
    private void stopParallelResizeFrame(){
        if(!parallelResizeFramePending)return;
        Choreographer.getInstance().removeFrameCallback(parallelResizeFrame);
        parallelResizeFramePending=false;
    }
    private void finishParallelResize(boolean commit){
        stopParallelResizeFrame();
        Axis axis=parallelResizeAxis;
        if(axis==null)return;
        ParallelLayout.Preset preset=parallelResizePreset;
        float saved=parallelFraction(preset,axis);
        if(commit){
            parallelResizeAxis=null;parallelResizePreset=null;
            if(!applyParallelFraction(preset,axis,parallelResizePending,false)&&parallelResizePreview!=saved)
                applyParallelResizePreview();
        }else if(parallelResizePreview==saved){
            parallelResizeAxis=null;parallelResizePreset=null;
        }else{
            parallelResizeReturn=ValueAnimator.ofFloat(parallelResizePreview,saved);
            parallelResizeReturn.setDuration(160);
            parallelResizeReturn.setInterpolator(new android.view.animation.DecelerateInterpolator());
            parallelResizeReturn.addUpdateListener(animation->{
                parallelResizePreview=(float)animation.getAnimatedValue();
                applyParallelResizePreview();
            });
            parallelResizeReturn.addListener(new AnimatorListenerAdapter(){
                @Override public void onAnimationEnd(Animator animation){
                    parallelResizeReturn=null;parallelResizeAxis=null;parallelResizePreset=null;
                }
            });
            parallelResizeReturn.start();
        }
    }
    private void cancelParallelResize(){
        parallelDividers.cancel();
        if(parallelResizeReturn==null)return;
        parallelResizeReturn.cancel();
        applyParallelResizePreview();
    }
    private boolean applyParallelFraction(ParallelLayout.Preset preset,Axis axis,float fraction,boolean animate){
        if(usesSceneFractions(preset)){
            if(!presentation.setSceneFraction(sceneAxis(axis),fraction))return false;
        }else{
            if(!presentation.setParallelFraction(preset,axis,fraction))return false;
            saveParallelLayouts();
        }
        liveReflow=true;
        layoutDirty=true;
        relayout(animate);
        return true;
    }
    private void arrange(boolean animate){
        if(scene==null||scene.getWidth()==0)return;
        boolean parallel=parallelMode();
        boolean hyper=hyperMode();
        boolean openCanvasActive=openCanvasMode();
        if(desktopMode()){
            desktopController.syncWindows();
            animate=false;
        }else if(spatialMode()){
            syncSpatialWindows();
            animate=false;
        }
        if(parallel){
            syncParallelTiles();
            if(parallelResizeAxis!=null)animate=false;
        }else if(hyper){
            if(hyperLift.active()){
                hyperLift.clear();
                cancelHyperHandles();
            }
            syncHyperSession();
            validateScrollPair();
            if(ribbon.dragging())animate=false;
        }else if(openCanvasActive){
            syncOpenCanvas();
        }
        clampRail();if(!animate)stopAnimation();
        ParallelLayout tiles=parallel?parallelLayout(true):null;
        parallelEmptySlots.update(scene,tiles);
        OpenCanvasLayout ocLayout=openCanvasActive?canvasController.layout():null;
        boolean moving=false;
        for(AppWindow w:windows){
            StageLayout.Bounds to=hyper?hyperDrop.presentation(w.windowId):null;
            if(to==null)to=windowTarget(w,tiles,ocLayout);
            WorkspaceCard card=slots.card(w.id);
            if(w.width.value==0){w.x.snap(to.left);w.y.snap(to.top+dp(12));w.width.snap(to.width()*.96f);w.height.snap(to.height()*.96f);}
            boolean flatGroup=card.effectiveFreeform();
            float tilt=floatingControlsMode()||oneStepMode()||slots.primaryCard(w.id)||flatGroup?0:sideTilt();
            boolean hiddenFree=(parallel||openCanvasActive)&&w.parallelHidden;
            if(animate&&!hiddenFree){w.x.target(to.left);w.y.target(to.top);w.width.target(to.width());w.height.target(to.height());w.tilt.target(tilt);}
            else{w.x.snap(to.left);w.y.snap(to.top);w.width.snap(to.width());w.height.snap(to.height());w.tilt.snap(tilt);}
            if(animate)moving|=w.x.moving()||w.y.moving()||w.width.moving()||w.height.moving()
                    ||w.tilt.moving()||w.sweep.moving()||w.sweepY.moving();
            if(!hyper)w.setTranslationZ(slots.primaryCard(w.id)?dp(12):dp(4));
            w.badge.setTranslationZ(dp(20));
            if(!floatingControlsMode())w.badge.describe(cardName(w),card.apps.size());
        }
        if(openCanvasActive&&ocLayout!=null){
            int ocCount=Math.min(OpenCanvasSession.MAX_VISIBLE,ocLayout.slotCount());
            for(int i=0;i<OpenCanvasSession.MAX_VISIBLE;i++){
                if(i<ocCount&&openCanvas.isSlotEmpty(i)){
                    StageLayout.Bounds to=ocLayout.screenBounds(i);
                    if(!animate||openCanvasEmptyW[i].value<=0){
                        openCanvasEmptyX[i].snap(to.left);openCanvasEmptyY[i].snap(to.top);
                        openCanvasEmptyW[i].snap(to.width());openCanvasEmptyH[i].snap(to.height());
                    }else{
                        openCanvasEmptyX[i].target(to.left);openCanvasEmptyY[i].target(to.top);
                        openCanvasEmptyW[i].target(to.width());openCanvasEmptyH[i].target(to.height());
                        moving|=openCanvasEmptyX[i].moving()||openCanvasEmptyY[i].moving()
                                ||openCanvasEmptyW[i].moving()||openCanvasEmptyH[i].moving();
                    }
                }else{
                    openCanvasEmptyW[i].snap(0);
                    openCanvasEmptyH[i].snap(0);
                }
            }
        }
        updateTitle();
        syncAppRequestedOrientation();
        syncSystemGestureExclusion();
        if(!animate||(!moving&&!animating&&!fullscreenMotion.active())){
            if(!resizing&&!canvasSettling()){liveReflow=false;styleResizeFillPending=false;}
            for(AppWindow w:windows){
                if(!railDragArmed)w.railDragging=false;
                w.directRotation.clearSpring();
            }
            finishFullscreenContent();
            applyFrame();adaptFullscreenPrimary();return;
        }
        startAnimation();
    }
    private void startAnimation(){
        if(animating||ending)return;
        // Subsequent frames have already checked the mirrors in applyFrame().
        if(lastFrameNanos==0)retainStationaryPrimaryMirrors();
        portraitHint.hide();
        secureWindowBanner.hide();
        imeCompatBanner.hide();
        if(lastFrameNanos==0)animationFrames=0;
        animating=true;
        if(lastFrameNanos==0||appliedRefreshRate!=refreshRatePolicy.maxRefreshRate())syncHostRefreshRate(false);
        Choreographer.getInstance().postFrameCallback(animation);
    }
    private void animateFrame(long time){
        if(!animating||ending)return;animating=false;
        // A commit that stalls the first frame must not advance the spring by the whole stall:
        // the first frame after startAnimation only presents the current pose.
        double dt=lastFrameNanos==0?0:(time-lastFrameNanos)/1e9;lastFrameNanos=time;boolean moving=false;animationFrames++;
        motionFrame.prepare(dt);
        List<AppWindow> finished=null;
        for(AppWindow w:windows){
            boolean windowMoving=w.x.step(motionFrame);windowMoving|=w.y.step(motionFrame);boolean resizingBounds=w.width.step(motionFrame);resizingBounds|=w.height.step(motionFrame);windowMoving|=resizingBounds;windowMoving|=w.tilt.step(motionFrame);
            w.directRotation.updateSpring(resizingBounds);
            boolean swiping=w.sweep.step(motionFrame)|w.sweepY.step(motionFrame);windowMoving|=swiping;moving|=windowMoving;
            if(w.railDragging&&!windowMoving&&!railDragArmed)w.railDragging=false;
            if(w.closing&&(!swiping||closingCardExited(w))){if(finished==null)finished=new ArrayList<>();finished.add(w);}
        }
        if(openCanvasMode()){
            int ocCount=Math.min(OpenCanvasSession.MAX_VISIBLE,openCanvas.displaySlotCount());
            for(int i=0;i<ocCount;i++){
                if(openCanvas.isSlotEmpty(i)&&openCanvasEmptyW[i].value>0){
                    moving|=openCanvasEmptyX[i].step(motionFrame)|openCanvasEmptyY[i].step(motionFrame)
                            |openCanvasEmptyW[i].step(motionFrame)|openCanvasEmptyH[i].step(motionFrame);
                }
            }
        }
        moving|=stepFullscreenChrome(dt);
        if(!moving)finishFullscreenContent();
        frameMoving=moving;
        try{applyFrame();}finally{frameMoving=false;}
        if(finished!=null)for(AppWindow w:finished)remove(w);
        if(moving)startAnimation();
        else if(!animating){
            lastFrameNanos=0;
            if(!resizing&&!canvasSettling()){liveReflow=false;styleResizeFillPending=false;}
            adaptFullscreenPrimary();
            if(parallelMode())applyParallelFrame();
            else if(hyperMode())applyHyperFrame();
            else if(openCanvasMode())applyOpenCanvasFrame();
            else updateSplitDivider();
            // Neighbours can finish making room before the pointer is released.
            // This pose is not the session order or a stable diagnostic scene.
            if(!hyperLift.active()&&!hyperDrop.previewing())saveState();
            syncRailActivity();discardPreparedFrame();
            syncHostRefreshRate(false);updateSecureWindowBanner();syncDisplayMirrors();
        }
    }
    private void stopAnimation(){
        discardPreparedFrame();
        for(AppWindow w:windows)w.directRotation.clearSpring();
        animating=false;lastFrameNanos=0;finishFullscreenChrome();Choreographer.getInstance().removeFrameCallback(animation);syncHostRefreshRate(false);syncDisplayMirrors();
        // A cancelled spring has no final animateFrame() to request the settled snapshot.
        if(sceneDiagnostics!=null)sceneDiagnostics.scheduleIfIdle();
    }
    private void applyFrame(){
        backdropHost.scene.invalidateFolderBackdrop();
        if(splitPreview!=null||trackingRail||movingWindow!=null||floatingControlsMode())portraitHint.hide();
        if(splitPreview!=null||trackingRail||movingWindow!=null){secureWindowBanner.hide();imeCompatBanner.hide();}
        if(cornerGrips!=null&&floatingControlsMode())cornerGrips.hide();
        if(spatialMode()||desktopMode()){applyOverlappingFrame();return;}
        if(parallelMode()){if(openCanvasOverlay!=null)openCanvasOverlay.hide();if(hyperDividers!=null)hyperDividers.update(null);applyParallelFrame();return;}
        if(hyperMode()){if(openCanvasOverlay!=null)openCanvasOverlay.hide();applyHyperFrame();return;}
        if(openCanvasMode()){if(hyperDividers!=null)hyperDividers.update(null);applyOpenCanvasFrame();return;}
        if(hyperDividers!=null)hyperDividers.update(null);
        if(openCanvasOverlay!=null)openCanvasOverlay.hide();
        boolean oneStep=oneStepMode()&&oneStepController!=null;
        boolean railHiddenMode=railHidden();
        int oneStepMaxSide=oneStep?oneStepController.sideSlotCount():0;
        int videoSlot=oneStepVideo.active()?slots.slotOf(oneStepVideo.window()):-1;
        float oneStepProgress=oneStep?oneStepController.openProgress():1f;
        if(oneStep)oneStepController.sideBadgesView().beginFrame();
        StageLayout frameLayout=layout();
        boolean horizontalRailMode=!oneStep&&frameLayout.horizontalRail();
        // The toolbar reserve, clipping edges and perspective plane are identical for
        // every member during this frame. Resolve them again on the next animation tick.
        float frameTop=fullscreenMotion.railTop(frameLayout.railTop());
        float frameBottom=fullscreenMotion.railBottom(frameLayout.railBottom());
        float frameHorizon=(frameTop+frameBottom)*.5f;
        float frameLeft=horizontalRailMode?frameLayout.railLeft():0;
        float frameRight=horizontalRailMode?frameLayout.railRight():0;
        boolean iconRailMode=!oneStep&&iconRail();
        boolean hidePreviewBadges=!oneStep&&windowPreferences.enabled(Option.HIDE_RAIL_BADGES);
        float dismissDirection=(horizontalRailMode?frameLayout.bottomRail():style.railRight)?1f:-1f;
        boolean railOverMirror=false;
        WorkspaceCard measuredCard=null;
        StageLayout.Bounds measuredBounds=null;
        WorkspaceCard touchedCard=trackingRail&&touchedSide!=null?slots.card(touchedSide.id):null;
        for(AppWindow w:windows){
            w.parallelHidden=false;
            if(w.hyperDots!=null)w.hyperDots.setVisibility(View.GONE);
            WorkspaceCard card=slots.card(w.id);
            int windowSlot=slots.slotOf(w.id);
            boolean side=windowSlot!=0&&!oneStepVideo.owns(w.id),iconCard=side&&iconRailMode;
            int slotIndex=OneStepVideo.visibleSlot(windowSlot,videoSlot);
            boolean oneStepHiddenSide=oneStep&&side&&!ScreenOnPolicy.isOneStepSideVisible(slotIndex,oneStepMaxSide,oneStepProgress);
            boolean railHiddenSide=side&&(railHiddenMode||oneStepHiddenSide);
            boolean sharedSplit=side&&!railHiddenMode&&!oneStep&&card.apps.size()>1&&!card.effectiveFreeform()&&!iconCard;
            if(side&&!railHiddenMode&&!oneStep&&!iconCard&&card.apps.size()>1&&measuredCard!=card){
                measuredBounds=currentCardBounds(card);
                measuredCard=card;
            }
            StageLayout.Bounds groupBounds=measuredCard==card?measuredBounds:null;
            boolean visible=!railHiddenSide;
            // Icon-only and hidden rail cards still need frame callbacks for loading and wake.
            boolean radialHighlighted=side&&railRadialMenu!=null&&railRadialMenu.isHighlighting(card.id);
            float baseZ=!side?dp(12)+dp(24)*card.placements.get(w.windowId).order/Math.max(1,card.apps.size()):dp(4);
            if(slots.primary()==w.id)baseZ=dp(40);
            if(oneStepVideo.owns(w.id))baseZ=dp(45);
            if(radialHighlighted)baseZ=dp(RailRadialMenu.FOCUSED_CARD_Z_DP);
            else if(w.railDragging)baseZ=dp(44);
            else if(side&&(w.closing||(touchedCard==card&&(Math.abs(w.sweep.value)>.5||Math.abs(w.sweepY.value)>.5))))baseZ=dp(22);
            if(w.getTranslationZ()!=baseZ)w.setTranslationZ(baseZ);
            float badgeZ=radialHighlighted?dp(RailRadialMenu.FOCUSED_BADGE_Z_DP):dp(20);
            if(w.badge.getTranslationZ()!=badgeZ)w.badge.setTranslationZ(badgeZ);
            boolean chromeVisible=!side&&card.effectiveFreeform();
            w.chrome.setVisibility(chromeVisible?View.VISIBLE:View.GONE);
            if(chromeVisible)w.chrome.position((float)(w.x.value+w.sweep.value),(float)(w.y.value+w.sweepY.value),(float)w.width.value,(float)w.height.value,baseZ+dp(1));
            boolean identityCard=side&&!oneStep&&!iconCard&&(hidePreviewBadges
                    ||w.railPreview!=null&&!w.railPreview.hasImage()&&card.apps.size()==1);
            w.setImportantForAccessibility(!railHiddenSide&&!iconCard&&(!(side&&w.activityPaused)||identityCard)
                    ?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            float width=(float)w.width.value,height=(float)w.height.value;
            if(width<=0||height<=0)continue;
            float x=(float)(w.x.value+w.sweep.value),y=(float)(w.y.value+w.sweepY.value);
            CanvasUpdate held=w.fullscreenPreviewUpdate;
            if(held==null)held=w.inputResize;
            boolean holdingStageFrame=held!=null&&held.stageFrame!=null&&!side&&!previewing(w);
            if(holdingStageFrame){
                // Keep the old visible rectangle until the same draw that uncovers the new
                // buffer. In particular, never paint its lower-edge pixel over the new area.
                StageLayout.Bounds content=held.stageFrame;
                x=content.left;y=content.top;width=content.width();height=content.height();
            }else if(card.id.equals(fullscreenContentCard)&&!previewing(w)){
                // The pane follows the layout spring. Its live image still has the aspect ratio
                // of the last committed buffer until the new one is presented.
                float fit=StageLayout.fitScale(width,height,w.canvasWidth,w.canvasHeight);
                float fittedWidth=w.canvasWidth*fit,fittedHeight=w.canvasHeight*fit;
                x+=(width-fittedWidth)*.5f;y+=(height-fittedHeight)*.5f;
                width=fittedWidth;height=fittedHeight;
            }
            if(w.fullscreenPreview!=null&&w.fullscreenPreview.getDrawable() instanceof OpenCanvasResizePreview preview)
                preview.setPaneSize(width,height);
            if(w.railPreview!=null)w.railPreview.setPaneSize(width,height);
            if(previewing(w))w.pose.applyBounds(w,x,y,width,height,w.canvasWidth,w.canvasHeight);
            else if(horizontalRailMode){
                if(sharedSplit)w.pose.applyHorizontalWindow(w,x,y,width,height,w.canvasWidth,w.canvasHeight,(float)w.tilt.value,frameLayout.perspectiveCenterX(),groupBounds.height(),frameLayout.bottomRail()?groupBounds.bottom:groupBounds.top);
                else w.pose.applyHorizontalWindow(w,x,y,width,height,w.canvasWidth,w.canvasHeight,(float)w.tilt.value,frameLayout.perspectiveCenterX());
            }else if(sharedSplit)w.pose.applyWindow(w,x,y,width,height,w.canvasWidth,w.canvasHeight,(float)w.tilt.value,frameHorizon,groupBounds.width(),style.railRight?groupBounds.right:groupBounds.left);
            else w.pose.applyWindow(w,x,y,width,height,w.canvasWidth,w.canvasHeight,(float)w.tilt.value,frameHorizon);
            boolean coverCropEligible=!w.portraitCanvas&&!card.effectiveFreeform();
            boolean stageFullCoverSide=side&&WindowCanvasPolicy.useStageFullCoverSide(
                    workspaceMode(),w.portraitCanvas,card.effectiveFreeform(),card.apps.size());
            boolean fitRailFrame=side&&oneStep&&!horizontalRailMode&&!stageFullCoverSide;
            boolean holdingSplitPreview=w.fullscreenPreviewUpdate!=null&&w.fullscreenPreviewUpdate.stageSplit
                    ||w.railPreview!=null&&w.railPreview.hasCanvasPreview();
            boolean liveSplitCover=!side&&!holdingSplitPreview&&coverCropEligible
                    &&w.inputResize!=null&&w.inputResize.stageSplit&&w.inputResize.splitCover;
            // The overlay owns the old aspect. Cropping the new static buffer
            // to that rectangle can leave it zoomed after the overlay clears.
            boolean allowPrimaryCover=!side&&WindowCanvasPolicy.allowPrimaryCoverCrop(
                    coverCropEligible,
                    WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component),
                    card.id.equals(fullscreenContentCard),
                    presentation.workspaceFullscreen(),
                    oneStep&&oneStepProgress<1f,
                    w.canvasStale,
                    card.apps.size()==1||w.cropApplied,
                    w.directRotation.springing()&&(animating||frameMoving),
                    isAwaitingRotationFrame(w));
            boolean allowCoverCrop=!holdingStageFrame&&!holdingSplitPreview&&!previewing(w)&&!iconCard&&!railHiddenSide
                    &&((side&&(fitRailFrame||stageFullCoverSide||horizontalRailMode)&&(w.canvasStale||coverCropEligible))
                       ||liveSplitCover
                       ||allowPrimaryCover);
            if(w.railPreview!=null)w.railPreview.fillOneStepPane(oneStep&&!side&&oneStepVideo.active()
                    &&!oneStepVideo.owns(w.id));
            boolean cropOnView=fitRailFrame||stageFullCoverSide;
            w.syncContentCrop(allowCoverCrop,width,height,fitRailFrame,stageFullCoverSide,cropOnView);
            w.syncOutline();
            boolean settledSide=side&&!railHiddenMode&&!oneStep&&!w.railDragging&&!radialHighlighted&&Math.abs(w.width.value-windowTarget(w).width())<1;
            if(settledSide){
                if(horizontalRailMode){
                    float scaleX=width/w.canvasWidth;
                    int clipLeft=Math.max(0,Math.min(w.canvasWidth,(int)Math.ceil((frameLeft-x)/scaleX)));
                    int clipRight=Math.max(clipLeft,Math.min(w.canvasWidth,(int)Math.floor((frameRight-x)/scaleX)));
                    w.syncClipBounds(true,clipLeft,0,clipRight,w.canvasHeight);
                }else{
                    float scaleY=height/w.canvasHeight;
                    int top=Math.max(0,Math.min(w.canvasHeight,(int)Math.ceil((frameTop-y)/scaleY)));
                    int bottom=Math.max(top,Math.min(w.canvasHeight,(int)Math.floor((frameBottom-y)/scaleY)));
                    w.syncClipBounds(true,0,top,w.canvasWidth,bottom);
                }
            }
            else w.syncClipBounds(false,0,0,0,0);
            w.refreshSample.setVisibility(!side,side&&!railHiddenSide&&!iconCard
                    &&(!w.clipApplied||!w.cachedClip.isEmpty()));
            float outward=dismissDirection*(float)(horizontalRailMode?w.sweepY.value:w.sweep.value);
            // The card may still be lifted while an async resume is pending, or move inward
            // after an outward swipe locked the gesture. Follow the rendered pose until rest.
            if(w.railDragging||(side&&outward<0f))railOverMirror=true;
            float dismissOffset=horizontalRailMode?Math.max(0f,outward):Math.abs(outward);
            float dismissExtent=horizontalRailMode?Math.max(dp(40),(float)w.height.value*.85f+dp(12)):Math.max(dp(40),(float)w.width.value*.85f+dp(12));
            float alpha=(w.railDragging||radialHighlighted?1:1-Math.min(.96f,dismissOffset/dismissExtent))*(oneStep&&side?oneStepProgress:1f);
            // Share the cue with the badge and keep it through fly-out, including split cards.
            if(w.closing||(railDismissReady&&touchedCard==card))alpha*=.64f;
            w.setAlpha(StagePresentation.previewAlpha(alpha,visible,iconCard,side&&w.activityPaused));
            boolean describePause=StagePresentation.describesRailPause(visible,side,iconCard,w.activityPaused);
            w.badge.setPausedDescription(describePause);
            w.badge.setDeferredDescription(RailLazyLoadPolicy.describesDeferred(
                    visible,side,w.ready||w.requested||w.display>=0||w.load!=null||w.failed,w.available));
            w.badge.setPinnedActive(visible&&side&&railActivity.hasCardPinnedActive(card.id));
            if(identityCard||w.describingPausedIdentity)w.describePausedIdentity(identityCard&&describePause);
            boolean representative=slots.representative(w.id)==w.id;
            if(oneStep){
                if(w.badge.getVisibility()!=View.INVISIBLE)w.badge.setVisibility(View.INVISIBLE);
                if(representative&&side&&!railHiddenSide&&slotIndex>=1&&slotIndex<=oneStepMaxSide){
                    boolean deferred=!(w.ready||w.requested||w.display>=0||w.load!=null||w.failed);
                    boolean live=!deferred&&!w.activityPaused&&w.ready&&w.display>0;
                    float bx=x,by=y,bw=width,bh=height;
                    if(card.apps.size()>1&&fillCardBounds(card,oneStepCardBounds)){
                        bx=oneStepCardBounds[0];by=oneStepCardBounds[1];
                        bw=oneStepCardBounds[2]-bx;bh=oneStepCardBounds[3]-by;
                    }
                    oneStepController.sideBadgesView().place(
                            slotIndex-1,bx,by,bw,bh,alpha,
                            w.badge.icon.getDrawable(),cardName(w),card.apps.size(),
                            live,deferred,oneStepMaxSide>=5);
                }
                continue;
            }
            if(!representative||!side||railHiddenMode||identityCard){
                if(w.badge.getVisibility()!=View.INVISIBLE)w.badge.setVisibility(View.INVISIBLE);
                continue;
            }
            float maxTilt=horizontalRailMode?StageLayout.HORIZONTAL_PITCH:StageLayout.SIDE_YAW;
            w.badge.setAlpha(iconCard||style.flatRail||card.effectiveFreeform()?alpha:alpha*Math.min(1,Math.abs((float)w.tilt.value)/maxTilt));
            boolean split=card.apps.size()>1;
            int badgeSize=iconCard?Math.round(frameLayout.railBadgeSize())
                    :StageLayout.railPreviewBadgeSize(frameLayout.railBadgeSize(),stageDensity(),horizontalRailMode);
            FrameLayout.LayoutParams badgeLayout=(FrameLayout.LayoutParams)w.badge.getLayoutParams();
            if(badgeLayout.width!=badgeSize||badgeLayout.height!=badgeSize){badgeLayout.width=badgeSize;badgeLayout.height=badgeSize;w.badge.setLayoutParams(badgeLayout);}
            float badgeX,badgeY;
            if(iconCard&&split){
                StageLayout.Bounds badgeBounds=frameLayout.target(windowSlot,railOffset);
                badgeX=badgeBounds.left+(badgeBounds.width()-badgeSize)/2;
                badgeY=badgeBounds.top+(badgeBounds.height()-badgeSize)/2;
            }
            else if(horizontalRailMode&&!iconCard){
                if(Math.abs((float)w.tilt.value)<.01f){
                    float cardLeft=split?groupBounds.left:x;
                    float cardTop=split?groupBounds.top:y;
                    badgeX=cardLeft+dp(4);
                    badgeY=cardTop+dp(4);
                }else{
                    if(split){
                        float scale=width/w.canvasWidth,scaleY=height/w.canvasHeight;
                        w.badgeAnchor[0]=(groupBounds.left-x)/scale;
                        w.badgeAnchor[1]=(groupBounds.top-y)/scaleY;
                        w.badge.setAlpha(alpha);
                    }else{
                        w.badgeAnchor[0]=0;
                        w.badgeAnchor[1]=0;
                    }
                    w.getMatrix().mapPoints(w.badgeAnchor);
                    badgeX=w.getLeft()+w.badgeAnchor[0]+dp(4);
                    badgeY=w.getTop()+w.badgeAnchor[1]+dp(4);
                }
            }
            else{
                if(split){
                    float scale=width/w.canvasWidth,scaleY=height/w.canvasHeight;
                    w.badgeAnchor[0]=(groupBounds.left-x)/scale;w.badgeAnchor[1]=(groupBounds.bottom-y)/scaleY;w.badge.setAlpha(alpha);
                }else{
                    w.badgeAnchor[0]=iconCard?w.canvasWidth/2f:0;w.badgeAnchor[1]=iconCard?w.canvasHeight/2f:w.canvasHeight;
                }
                w.getMatrix().mapPoints(w.badgeAnchor);badgeX=w.getLeft()+w.badgeAnchor[0]+dp(2);badgeY=w.getTop()+w.badgeAnchor[1]-badgeSize;
                if(iconCard){badgeX=w.getLeft()+w.badgeAnchor[0]-badgeSize/2f;badgeY=w.getTop()+w.badgeAnchor[1]-badgeSize/2f;}
            }
            boolean badgeInBounds=horizontalRailMode
                    ?badgeX>=frameLeft-1&&badgeX+badgeSize<=frameRight+1
                    :badgeY>=frameTop&&badgeY+badgeSize<=frameBottom;
            w.badge.setVisibility(badgeInBounds?View.VISIBLE:View.INVISIBLE);
            w.badge.setTranslationX(badgeX);w.badge.setTranslationY(badgeY);
        }
        if(oneStep)oneStepController.sideBadgesView().endFrame();
        if(!stageChromeReady()){
            if(addCard.getVisibility()!=View.INVISIBLE)addCard.setVisibility(View.INVISIBLE);
        }else if(railHiddenMode||oneStep||!frameLayout.showsRailAdd()){
            if(addCard.getVisibility()!=View.GONE)addCard.setVisibility(View.GONE);
        }else{
            StageLayout.Bounds card=frameLayout.target(Math.max(1,slots.size()),railOffset);
            FrameLayout.LayoutParams layout=(FrameLayout.LayoutParams)addCard.getLayoutParams();int width=Math.max(1,Math.round(card.width())),height=Math.max(1,Math.round(card.height()));
            if(layout.width!=width||layout.height!=height){
                layout.width=width;layout.height=height;addCard.setLayoutParams(layout);
                syncAddCardChrome(width,height);
            }
            if(horizontalRailMode){
                addCardPose.applyHorizontal(addCard,card.left,card.top,1,height,sideTilt(),frameLayout.perspectiveCenterX());
            }else{
                addCardPose.apply(addCard,card.left,card.top,1,width,sideTilt(),frameHorizon);
            }
            if(horizontalRailMode){
                int clipLeft=Math.max(0,Math.min(width,(int)Math.ceil(frameLeft-card.left))),clipRight=Math.max(clipLeft,Math.min(width,(int)Math.floor(frameRight-card.left)));
                if(!addCardClipApplied||addCardClip.left!=clipLeft||addCardClip.top!=0||addCardClip.right!=clipRight||addCardClip.bottom!=height){
                    addCardClip.set(clipLeft,0,clipRight,height);
                    addCardClipApplied=true;
                    addCard.setClipBounds(addCardClip);
                }
                addCard.setVisibility(clipRight>clipLeft?View.VISIBLE:View.INVISIBLE);
            }else{
                int top=Math.max(0,Math.min(height,(int)Math.ceil(frameTop-card.top))),bottom=Math.max(top,Math.min(height,(int)Math.floor(frameBottom-card.top)));
                if(!addCardClipApplied||addCardClip.left!=0||addCardClip.top!=top||addCardClip.right!=width||addCardClip.bottom!=bottom){
                    addCardClip.set(0,top,width,bottom);
                    addCardClipApplied=true;
                    addCard.setClipBounds(addCardClip);
                }
                addCard.setVisibility(bottom>top?View.VISIBLE:View.INVISIBLE);
            }
        }
        parallelDividers.showDropTarget(null,null);
        parallelDividers.showAddTarget(null);
        parallelDividers.update(null,.5f,.5f,.5f);
        parallelWindowControls.update(null,java.util.Collections.emptyList(),java.util.Collections.emptyList(),StagePresentation.WindowMenus.HIDDEN,-1);
        syncResizeVeil();
        updateSplitDivider();
        syncDisplayMirrors();
        backdropHost.scene.setRailOverMirror(railOverMirror&&anyDisplayMirrorActive);
    }
    private void syncAddCardChrome(int width,int height){
        float uiDensity=stageDensity();
        if(addCardBackground!=null){
            addCardBackground.setCornerRadius(StageLayout.addCardCornerRadiusPx(width,height,uiDensity));
        }
        int badgeSize=StageLayout.addCardBadgeSizePx(width,height,uiDensity);
        if(addBadge!=null){
            FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)addBadge.getLayoutParams();
            if(lp.width!=badgeSize||lp.height!=badgeSize){lp.width=badgeSize;lp.height=badgeSize;addBadge.setLayoutParams(lp);}
        }
        if(addBadgeBackground!=null)addBadgeBackground.setCornerRadius(badgeSize*.5f);
        if(addBadgeIcon!=null){
            int iconSize=Math.max(1,Math.round(badgeSize*(20f/38f)));
            FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)addBadgeIcon.getLayoutParams();
            if(lp.width!=iconSize||lp.height!=iconSize){lp.width=iconSize;lp.height=iconSize;addBadgeIcon.setLayoutParams(lp);}
        }
    }
    private void applyParallelFrame(){
        backdropHost.scene.setRailOverMirror(false);
        for(AppWindow w:windows){
            w.syncContentCrop(false,0f,0f);
            w.badge.setVisibility(View.INVISIBLE);
            w.chrome.setVisibility(View.GONE);
            if(w.hyperDots!=null)w.hyperDots.setVisibility(View.GONE);
            w.parallelHidden=parallelTile(w)<0;
            w.refreshSample.setVisibility(!w.parallelHidden,false);
            w.setImportantForAccessibility(w.parallelHidden?View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if(w==parallelDragWindow){
                applyParallelWindowPose(w);
                continue;
            }
            boolean hoverDim=dockDragging&&parallelDropTarget!=null
                    &&!ParallelSession.isInsertionTarget(parallelDropTarget)
                    &&!ParallelSession.ADD_NEW.equals(parallelDropTarget)
                    &&slots.card(w.id)!=null&&parallelDropTarget.equals(slots.card(w.id).id);
            w.setAlpha(w.parallelHidden?0:hoverDim?.82f:1f);
            if(w.parallelHidden){
                // TextureView keeps its attached buffer while another card occupies the tile.
                w.setTranslationX(-scene.getWidth()-w.canvasWidth);
                continue;
            }
            w.setTranslationZ(dp(4));
            w.syncClipBounds(false,0,0,0,0);
            applyParallelWindowPose(w);
        }
        addCard.setVisibility(View.INVISIBLE);
        if(hyperDividers!=null)hyperDividers.update(null);
        updateParallelDividers(lastFrameNanos==0?parallelLayout(true):null);
        syncResizeVeil();
        updateSplitDivider();
        syncDisplayMirrors();
    }
    private void applyOpenCanvasFrame(){
        backdropHost.scene.setRailOverMirror(false);
        OpenCanvasLayout ocLayout=canvasController.layout();
        int count=Math.min(OpenCanvasSession.MAX_VISIBLE,ocLayout.slotCount());
        syncCardNames();
        for(int i=0;i<OpenCanvasSession.MAX_VISIBLE;i++){
            openCanvasLefts[i]=Float.POSITIVE_INFINITY;
            openCanvasTops[i]=Float.POSITIVE_INFINITY;
            openCanvasRights[i]=Float.NEGATIVE_INFINITY;
            openCanvasBottoms[i]=Float.NEGATIVE_INFINITY;
            if(i<count){
                openCanvasPeeks[i]=ocLayout.peekEdge(i);
                String cid=openCanvas.cardAtSlot(i);
                openCanvasSlotIds[i]=cid;
                openCanvasSlotNames[i]=cid==null?null:cardNames.getOrDefault(cid,cid);
            }else{
                openCanvasPeeks[i]=OpenCanvasLayout.PeekEdge.NONE;
                openCanvasSlotIds[i]=null;
                openCanvasSlotNames[i]=null;
            }
        }
        int focusedSlot=openCanvas.focusedSlot();
        boolean pairMode=openCanvas.isPairMode();
        boolean phoneGrid=ocLayout.isCompactPhone()&&count==OpenCanvasSession.MAX_VISIBLE&&!ocLayout.isTrioPanoramic();
        boolean previewDrag=(pairMode||phoneGrid)&&openCanvasOverlay.isDividerDragging();
        for(AppWindow w:windows){
            w.syncContentCrop(false,0f,0f);
            w.badge.setVisibility(View.INVISIBLE);
            w.chrome.setVisibility(View.GONE);
            int slot=openCanvasSlot(w);
            w.parallelHidden=slot<0;
            w.refreshSample.setVisibility(!w.parallelHidden,false);
            w.syncPairPreview(slot>=0&&(pairMode||phoneGrid)&&(previewDrag||w.requestedCanvas!=null||w.pairPreview&&frameMoving));
            w.setImportantForAccessibility(w.parallelHidden?View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            if(w.parallelHidden){
                w.setAlpha(0f);
                w.setTranslationX(-scene.getWidth()-w.canvasWidth);
                continue;
            }
            w.setAlpha(1f);
            w.setTranslationZ(slot==openCanvasGrabberSlot?dp(18):slot==focusedSlot?dp(8):dp(4));
            w.syncClipBounds(false,0,0,0,0);
            applyParallelWindowPose(w);
            if(w.fullscreenPreview!=null&&w.fullscreenPreview.getDrawable() instanceof OpenCanvasResizePreview preview)
                preview.setPaneSize((float)w.width.value,(float)w.height.value);
            if(w.railPreview!=null)w.railPreview.setPaneSize((float)w.width.value,(float)w.height.value);
            if(slot<count){
                float l=(float)w.x.value,t=(float)w.y.value;
                float r=l+(float)w.width.value,b=t+(float)w.height.value;
                if(l<openCanvasLefts[slot])openCanvasLefts[slot]=l;
                if(t<openCanvasTops[slot])openCanvasTops[slot]=t;
                if(r>openCanvasRights[slot])openCanvasRights[slot]=r;
                if(b>openCanvasBottoms[slot])openCanvasBottoms[slot]=b;
            }
        }
        for(int i=0;i<count;i++){
            if(openCanvasSlotIds[i]==null&&openCanvasEmptyW[i].value>0&&openCanvasEmptyH[i].value>0){
                float l=(float)openCanvasEmptyX[i].value,t=(float)openCanvasEmptyY[i].value;
                openCanvasLefts[i]=l;openCanvasTops[i]=t;
                openCanvasRights[i]=l+(float)openCanvasEmptyW[i].value;
                openCanvasBottoms[i]=t+(float)openCanvasEmptyH[i].value;
            }else if(!Float.isFinite(openCanvasLefts[i])){
                StageLayout.Bounds fallback=ocLayout.screenBounds(i);
                openCanvasLefts[i]=fallback.left;openCanvasTops[i]=fallback.top;
                openCanvasRights[i]=fallback.right;openCanvasBottoms[i]=fallback.bottom;
            }
        }
        addCard.setVisibility(View.INVISIBLE);
        parallelDividers.showDropTarget(null,null);
        parallelDividers.showAddTarget(null);
        parallelDividers.update(null,.5f,.5f,.5f);
        parallelWindowControls.update(null,java.util.Collections.emptyList(),java.util.Collections.emptyList(),StagePresentation.WindowMenus.HIDDEN,-1);
        if(openCanvasOverlay!=null){
            openCanvasOverlay.render(ocLayout,count,openCanvasLefts,openCanvasTops,openCanvasRights,openCanvasBottoms,
                    openCanvasPeeks,openCanvasSlotIds,openCanvasSlotNames,
                    focusedSlot,openCanvas.isOverview(),openCanvas.layoutSummary(),
                    lastFrameNanos==0&&!canvasController.peekDragging()&&!openCanvasOverlay.isDividerDragging()&&!openCanvasOverlay.isGrabberDragging());
        }
        updateSplitDivider();
        presentedOpenCanvas=ocLayout;
        syncDisplayMirrors();
    }
    private void applyParallelWindowPose(AppWindow w){
        if(w.width.value>0&&w.height.value>0)w.pose.applyBounds(w,(float)w.x.value,(float)w.y.value,
                (float)w.width.value,(float)w.height.value,w.canvasWidth,w.canvasHeight);
        w.syncOutline();
    }
    private void updateParallelDividers(ParallelLayout geometry){
        updateParallelDropHighlight(geometry);
        parallelDividers.update(geometry,displayedFractions(geometry==null?null:geometry.preset(),true));
    }
    private void updateParallelDropHighlight(ParallelLayout geometry){
        int insertion=ParallelSession.insertionSlot(parallelDropTarget);
        int drop=parallelDropIndex(geometry,parallelDropTarget,insertion);
        StageLayout.Bounds dropBounds=ParallelSession.ADD_NEW.equals(parallelDropTarget)?parallelDropAddBounds()
                :(geometry==null||drop<0?null:geometry.tile(drop));
        StageLayout.Bounds addBounds=parallelDropSourceId==null||insertion>=0?null:parallelDropAddBounds();
        if(dockDragOverlay!=null&&dockDragOverlay.isActive()){
            parallelDividers.showDropTarget(null,null);
            parallelDividers.showAddTarget(null);
            dockDragOverlay.setDropTarget(dropBounds,parallelDropLabel);
            dockDragOverlay.setAddTarget(ParallelSession.ADD_NEW.equals(parallelDropTarget)?null:addBounds);
        }else{
            parallelDividers.showDropTarget(geometry==null||drop<0?null:geometry.tile(drop),parallelDropLabel);
            parallelDividers.showAddTarget(addBounds);
        }
        List<String> ids=parallelTiles.visibleCardIds();
        boolean showParallelHandles=parallelMode()&&!dockDragging&&!parallelDividers.dragging()
                &&lastFrameNanos==0&&insertion<0;
        parallelWindowControls.update(insertion>=0?null:geometry,ids,visibleCardNames(ids),
                showParallelHandles?StagePresentation.WindowMenus.PINNED:StagePresentation.WindowMenus.HIDDEN,
                focusedParallelTile());
    }
    private final class CornerHost implements StageCornerGrips.Host {
        private float initialRailOffset;
        private String cardId;
        private int windowId;
        private boolean single;

        @Override public StageCornerGesture begin(boolean right,float width,float height){
            AppWindow w=primary();
            if(!cornerInteractive(w)||stylePreviewing)return null;
            WorkspaceCard card=slots.card(w.id);
            cardId=card.id;
            windowId=w.id;
            single=card.apps.size()==1;
            StageLayout l=layout();
            boolean rail=right==(!l.horizontalRail()&&style.railRight);
            float density=stageDensity();
            boolean canPull=single&&StageCornerGesture.enoughTravel(l.viewportHeight(),
                    (primaryGripBounds[1]+primaryGripBounds[3])*.5f,height*density,style.primaryScale,density);
            initialRailOffset=railOffset;
            return new StageCornerGesture(style,rail,canPull,width,height,l,density);
        }

        @Override public boolean valid(){
            AppWindow w=primary();
            return cornerInteractive(w)&&cardId.equals(slots.card(w.id).id)&&(!single||w.id==windowId);
        }

        @Override public void preview(WorkspaceStyle value){
            // Clamp against the starting position, even after a narrower preview fit all cards.
            railOffset=initialRailOffset;
            previewStyle(value);
        }
        @Override public void finish(WorkspaceStyle result,boolean toScreen){
            railOffset=initialRailOffset;
            if(result!=null)commitStylePreview(result);
            else cancelStylePreview();
            if(toScreen&&valid()&&single&&slots.card(primary().id).apps.size()==1)openOnPhysicalDisplay(primary());
        }
        @Override public void holdDock(){updateDockHold();}
        @Override public void exclusionsChanged(){syncSystemGestureExclusion();}
    }

    private boolean cornerInteractive(AppWindow w){
        return w!=null&&w.ready&&!w.removed&&!w.closing&&!stageSurfaceBlocksInput(w)&&!physicalHandoffPending
                &&!ending&&!paused&&!stopped&&!switchingDefinition&&!externalPicker&&!externalStageActive()
                &&workspaceMode()==WorkspaceMode.STAGE&&!presentation.workspaceFullscreen()&&!presentation.stageEnlarged()
                &&!railHidden()&&!slots.card(w.id).effectiveFreeform()&&!resizing&&!animating&&!trackingRail
                &&!dockDragging&&!hubTouchSequence&&activeDialog==null&&!dockPopover.isShowing()
                &&!splitDivider.dragging()&&!fullscreenMotion.active()&&!w.portraitImeVisible;
    }

    private void cancelCornerDrag(){if(cornerGrips!=null)cornerGrips.cancel();}

    private void refreshPrimaryGrips(AppWindow w){
        if(workspaceMode()==WorkspaceMode.STAGE&&w==primary())updateCornerGrips(w,slots.card(w.id));
    }

    private void updateCornerGrips(AppWindow w,WorkspaceCard card){
        if(cornerGrips==null)return;
        if(workspaceMode()!=WorkspaceMode.STAGE||card==null||card.effectiveFreeform()||w.closing||w.removed
                ||presentation.workspaceFullscreen()||presentation.stageEnlarged()||railHidden()||externalStageActive()
                ||w.portraitImeVisible||lastFrameNanos!=0||resizing||fullscreenMotion.active()
                ||!w.ready||!fillCardBounds(card,primaryGripBounds)){
            cornerGrips.hide();
            return;
        }
        cornerGrips.place(primaryGripBounds,layout(),stageDensity(),dock);
    }

    private void updateSplitDivider(){
        if(splitDivider==null)return;AppWindow w=primary();WorkspaceCard card=w==null?null:presentedSplit(slots.card(w.id));
        updateCornerGrips(w,card);
        boolean splitCard=card!=null&&card.apps.size()>1&&!card.effectiveFreeform();
        if(topRailHandle!=null)topRailHandle.splitCard(splitCard);
        boolean visible=!floatingControlsMode()&&splitCard&&!resizing&&!canvasSettling()&&lastFrameNanos==0;
        if(!visible){splitDivider.setVisibility(View.GONE);splitDivider.cancel();return;}
        if(oneStepMode()&&oneStepController!=null){
            StageLayout.Bounds area=oneStepController.presentedPrimaryBounds();
            splitDivider.configure(card,area,PaneLayout.horizontal(area,card.axis),oneStepPaneGap(),workspaceMode());
            splitDivider.setVisibility(View.VISIBLE);
            return;
        }
        StageLayout.SplitArea split=primarySplitArea(card);
        splitDivider.configure(card,split.bounds(),split.horizontal(),split.gap(),workspaceMode());
        if(workspaceMode()==WorkspaceMode.STAGE){
            int target=slots.directedTarget(w.id);
            AppWindow directed=target<0?null:byId(target);
            splitDivider.showPaneMenus(split,directed==null?null:directed.windowId,
                    presentation.immersive()?menuCutoutTop:0,topRailHandle);
        }
        splitDivider.setVisibility(View.VISIBLE);
    }
    private StageLayout.SplitArea primarySplitArea(WorkspaceCard card){
        return canvasLayout(presentation.workspaceFullscreen(),presentation.stageEnlarged()).splitArea(target(0),card.axis);
    }
    private SplitDrop planSplitDrop(WorkspaceCard railSource){
        if(workspaceMode()!=WorkspaceMode.STAGE)return null;
        WorkspaceCard card=slots.card(slots.primary());
        // A single member can still carry a saved freeform layout for its next merge.
        if(card==null||card.freeform)return null;
        return new SplitDrop(card,presentedSplit(card).weights,railSource,primarySplitArea(card));
    }
    private RailSplitPreview railSplitPreview;
    private void clearRailSplitPreview(){
        railSplitDrop=null;
        if(railSplitPreview!=null){
            railSplitPreview.clear();
            scene.removeView(railSplitPreview);
            railSplitPreview=null;
        }
    }
    private boolean insideRailDrop(StageLayout geometry,float x,float y){
        if(geometry==null)return false;
        return geometry.horizontalRail()?geometry.insideMainFromRail(y)
                :style.railRight?x<geometry.railLeft():x>geometry.railRight();
    }
    private void beginRailDrag(boolean direct){
        beginRailDrag(direct,true);
    }
    private void beginRailDrag(boolean direct,boolean longPressHaptic){
        if(!trackingRail||touchedSide==null||railDragArmed)return;
        clearRailSplitPreview();
        railDragArmed=true;railDragDirect=direct;main.removeCallbacks(armRailDrag);
        railReorderSlot=!direct&&railReorderEnabled()?slots.slotOf(touchedSide.id):-1;
        WorkspaceCard source=slots.card(touchedSide.id);
        railSplitDrop=source==null?null:planSplitDrop(source);
        if(railSplitDrop!=null){
            int cornerDp=StagePresentation.cardCornerRadiusDp(workspaceMode(),presentation.workspaceFullscreen(),true,false,presentation.stageEnlarged());
            railSplitPreview=new RailSplitPreview(this,railSplitDrop,splitDivider,stageDensity(),cornerDp);
            // Above the main card (40 dp), below the moving rail card (44 dp).
            railSplitPreview.setTranslationZ(dp(42));
            scene.addView(railSplitPreview,new FrameLayout.LayoutParams(-1,-1));
            scene.getLocationOnScreen(railOrigin);
        }
        for(AppWindow member:cardMembers(touchedSide))member.railDragging=true;
        touchedSide.performHapticFeedback(longPressHaptic
                ?android.view.HapticFeedbackConstants.LONG_PRESS
                :android.view.HapticFeedbackConstants.CLOCK_TICK);
    }
    private void openRailRadialMenuFromHold(){
        if(!trackingRail||touchedSide==null||railDragArmed)return;
        AppWindow target=touchedSide;
        if(!showRailRadialMenu(target)){
            beginRailDrag(false);
            notice(railReorderEnabled()
                    ?(horizontalRail()?"左右拖动调整顺序 · 纵向拖入主区域合并":"上下拖动调整顺序 · 横向拖入主区域合并")
                    :"拖到主区域加入当前组");
            return;
        }
        railMenuHolding=true;
        railMenuHoldX=railGesture.dx+railMenuDownX;
        railMenuHoldY=railGesture.dy+railMenuDownY;
        target.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
    }
    private float railMenuDownX,railMenuDownY;
    private AppWindow physicalTargetForCard(AppWindow w){
        if(w==null)return null;
        if(w.display>0&&w.ready&&!w.removed&&!w.closing)return w;
        for(AppWindow member:cardMembers(w)){
            if(member.display>0&&member.ready&&!member.removed&&!member.closing)return member;
        }
        return null;
    }
    private StageLayout.Bounds cardBoundsForRadialMenu(AppWindow w,WorkspaceCard card){
        if(iconRail()&&w.badge.getVisibility()==View.VISIBLE&&w.badge.getWidth()>0&&w.badge.getHeight()>0){
            float l=w.badge.getTranslationX(),t=w.badge.getTranslationY();
            return new StageLayout.Bounds(l,t,l+w.badge.getWidth(),t+w.badge.getHeight());
        }
        StageLayout.Bounds b=card.apps.size()>1
                ?currentCardBounds(card)
                :new StageLayout.Bounds(
                        (float)(w.x.value+w.sweep.value),
                        (float)(w.y.value+w.sweepY.value),
                        (float)(w.x.value+w.sweep.value+w.width.value),
                        (float)(w.y.value+w.sweepY.value+w.height.value));
        if(horizontalRail()){
            float l=Math.max(railLeft(),b.left),r=Math.min(railRight(),b.right);
            if(r>l)return new StageLayout.Bounds(l,b.top,r,b.bottom);
        }else{
            float t=Math.max(presentedRailTop(),b.top),bt=Math.min(presentedRailBottom(),b.bottom);
            if(bt>t)return new StageLayout.Bounds(b.left,t,b.right,bt);
        }
        return b;
    }
    private boolean showRailRadialMenu(AppWindow w){
        if(ending||paused||floatingControlsMode()||oneStepMode()||railHidden()||railRadialMenu==null||w==null||w.removed||w.closing)return false;
        if(activeDialog!=null&&activeDialog.isShowing())return false;
        WorkspaceCard card=slots==null?null:slots.card(w.id);
        if(card==null||slots.primaryCard(w.id))return false;
        AppWindow rep=byId(slots.representative(w.id));
        if(rep==null||rep.removed||rep.closing)rep=w;
        AppWindow target=rep;
        String cardId=card.id;
        String title=cardName(target);
        List<RailRadialMenu.Action> actions=new ArrayList<>();
        if(PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT)){
            boolean active=railActivity.isCardKeptActive(cardId);
            boolean globalKeep=railActivity.keepActive();
            WorkbenchIcon.Kind icon=WorkbenchIcon.Kind.LIVE;
            String desc=active
                    ?(globalKeep?"点击单独暂停 "+title:"已保持 "+title+" 活跃，点击恢复自动暂停")
                    :(globalKeep?"已单独暂停 "+title+"，点击恢复活跃":"保持 "+title+" 在侧栏活跃");
            actions.add(new RailRadialMenu.Action(icon,desc,active,false,()->toggleRailCardActive(target)));
        }
        AppWindow physicalTarget=PlatformCapabilities.supportsWindowTransactions(android.os.Build.VERSION.SDK_INT)
                ?physicalTargetForCard(target):null;
        if(physicalTarget!=null){
            actions.add(new RailRadialMenu.Action(
                    WorkbenchIcon.Kind.PHYSICAL_SCREEN,
                    "在系统原屏幕打开 "+physicalTarget.name,
                    false,false,
                    ()->openOnPhysicalDisplay(physicalTarget)));
        }
        actions.add(new RailRadialMenu.Action(
                WorkbenchIcon.Kind.CLOSE,
                "关闭 "+title,
                false,true,
                ()->closeRailCard(target)));
        if(actions.isEmpty())return false;
        if(dockPopover!=null)dockPopover.dismiss();
        portraitHint.hide();
        secureWindowBanner.hide();
        keyboard.release(service,session);
        StageLayout.Bounds bounds=cardBoundsForRadialMenu(target,card);
        float safeBottom=scene.getHeight();
        if(dock!=null&&dock.getVisibility()==View.VISIBLE&&dockShown&&presentation.showsDock()&&dock.getTop()>0){
            safeBottom=Math.min(safeBottom,dock.getTop());
        }
        RailRadialMenuLayout.Placement placement=horizontalRail()
                ?(bottomRail()?RailRadialMenuLayout.Placement.BOTTOM_RAIL:RailRadialMenuLayout.Placement.TOP_RAIL)
                :(style.railRight?RailRadialMenuLayout.Placement.RIGHT_RAIL:RailRadialMenuLayout.Placement.LEFT_RAIL);
        railRadialMenu.show(cardId,bounds.left,bounds.top,bounds.right,bounds.bottom,
                0f,0f,scene.getWidth(),safeBottom,placement,actions);
        return railRadialMenu.isShowing();
    }
    private void toggleRailCardActive(AppWindow w){
        if(ending||w==null||w.removed||w.closing||floatingControlsMode()||oneStepMode())return;
        if(!PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT))return;
        WorkspaceCard card=slots==null?null:slots.card(w.id);
        if(card==null||slots.primaryCard(w.id))return;
        boolean activeNow=railActivity.toggleCardActive(card.id);
        railActivityFailed=false;
        if(activeNow){
            ensureCardLoading(w,false);
        }
        applyFrame();
        refreshDock();
        syncRailActivity();
        String title=cardName(w);
        if(activeNow){
            notice(railActivity.keepActive()?"已恢复「"+title+"」保持活跃":"已保持「"+title+"」活跃");
        }else{
            notice(railActivity.keepActive()?"已单独暂停「"+title+"」":"已允许「"+title+"」自动暂停");
        }
    }
    private void closeRailCard(AppWindow w){
        if(ending||w==null||w.removed)return;
        List<AppWindow> members=new ArrayList<>(cardMembers(w));
        for(AppWindow member:members){
            if(!member.removed)remove(member);
        }
    }
    private AppWindow sideWindowAt(float localX,float localY){
        if(slots==null||windows.isEmpty())return null;
        boolean horizontalRailMode=horizontalRail();
        float pad=Math.min(dp(4),layout().railGap()*.35f);
        if(horizontalRailMode){
            if(localY<railTop()-pad||localY>railBottom()+dp(8))return null;
        }else{
            if(style.railRight?localX<scene.getWidth()-railWidth()-dp(8):localX>railWidth()+dp(8))return null;
        }
        for(AppWindow w:windows){
            if(w.removed||w.closing||slots.primaryCard(w.id)||slots.representative(w.id)!=w.id)continue;
            StageLayout.Bounds b=visualTarget(slots.slotOf(w.id));
            if(horizontalRailMode){
                if(localX>=b.left-pad&&localX<=b.right+pad)return w;
            }else{
                if(localY>=b.top-pad&&localY<=b.bottom+pad)return w;
            }
        }
        return null;
    }
    private boolean closingCardExited(AppWindow w){
        WorkspaceCard card=slots.card(w.id);
        for(AppWindow other:windows){
            if(other.removed||!other.closing)continue;
            if(card!=null?slots.card(other.id)!=card:other!=w)continue;
            if(!closingWindowExited(other))return false;
        }
        return true;
    }
    private boolean closingWindowExited(AppWindow w){
        if(!w.sweep.moving()&&!w.sweepY.moving())return true;
        if(horizontalRail())return bottomRail()?w.y.value+w.sweepY.value>=scene.getHeight()+dp(4)
                :w.y.value+w.sweepY.value+w.height.value<=-dp(4);
        if(w.sweep.target<0)return w.x.value+w.sweep.value+w.width.value<=-dp(4);
        if(w.sweep.target>0&&scene!=null)return w.x.value+w.sweep.value>=scene.getWidth()+dp(4);
        return false;
    }
    private void launchRailDismiss(List<AppWindow> members,boolean horizontalRailMode,boolean clearDrag,boolean alreadyConfirmed){
        if(!alreadyConfirmed)confirmRailDismiss(members.get(0));
        boolean dismissRight=oneStepMode()?!oneStepSideLeft:style.railRight;
        float exitDir=horizontalRailMode?(bottomRail()?1f:-1f):(railGesture.dx!=0f?Math.signum(railGesture.dx):(dismissRight?1f:-1f));
        double rawVel=horizontalRailMode?railGesture.velocityY():railGesture.velocityX();
        double speed=rawVel*exitDir>0?Math.max(dp(900),Math.min(dp(3200),Math.abs(rawVel))):dp(900);
        double exitVel=exitDir*speed;
        for(AppWindow member:members){
            if(clearDrag)member.railDragging=false;
            if(transferController!=null)transferController.onWindowRemoved(member.id,member.windowId);
            member.closing=true;
            if(horizontalRailMode){
                member.sweep.target(0);
                member.sweepY.velocity=exitVel;
                member.sweepY.target(exitDir*(gestureHeight+dp(48)+(bottomRail()?layout().dockInset:0)));
            }else{
                member.sweep.velocity=exitVel;
                member.sweep.target(exitDir*(gestureWidth+dp(48)));
                member.sweepY.target(0);
            }
        }
        startAnimation();
    }
    private static void confirmRailDismiss(View card){
        card.performHapticFeedback(android.os.Build.VERSION.SDK_INT>=30
                ?android.view.HapticFeedbackConstants.CONFIRM:android.view.HapticFeedbackConstants.VIRTUAL_KEY);
    }
    private void updateRailDismissFeedback(boolean horizontalRailMode){
        boolean railRightSide=oneStepMode()?!oneStepSideLeft:style.railRight;
        boolean pastThreshold=horizontalRailMode
                ?railGesture.pastDismissVertical(gestureHeight,dp(32),gestureWindowEdgeY)
                :railGesture.outward(railRightSide)&&railGesture.pastDismiss(gestureWidth,dp(32),gestureWindowLeft,gestureWindowRight);
        if(pastThreshold&&!railDismissReady&&touchedSide!=null){
            railDismissReady=true;
            confirmRailDismiss(touchedSide);
        }else if(!pastThreshold&&railDismissReady){
            railDismissReady=false;
        }
    }
    private static double clampVelocity(float velocity,float limit){
        return Math.max(-limit,Math.min(limit,velocity));
    }
    /** All rail edges in every card style: a long press followed by a drag along the rail reorders the stack. */
    private boolean railReorderEnabled(){
        return !railHidden()&&!floatingControlsMode()&&!oneStepMode()&&slots!=null&&slots.size()>2;
    }
    private void reorderRailCard(AppWindow window,float delta,boolean horizontalRailMode){
        float unit=layout().railItem();
        if(unit<=0f||railReorderSlot<=0){applyFrame();return;}
        clearRailSplitPreview();
        railReordering=true;
        int last=Math.max(1,slots.size()-1);
        int target=Math.max(1,Math.min(last,Math.round(railReorderSlot+delta/unit)));
        int current=slots.slotOf(window.id);
        boolean moved=false;
        while(current>0&&current!=target){
            int next=current+(target>current?1:-1);
            if(!slots.moveToSlot(window.id,next))break;
            current=next;moved=true;
        }
        float follow=delta-(current-railReorderSlot)*unit;
        if(moved){
            railReorderChanged=true;
            window.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            arrange(true);
            for(AppWindow member:cardMembers(window)){
                StageLayout.Bounds to=windowTarget(member);
                member.x.snap(to.left);member.y.snap(to.top);
                member.width.snap(to.width());member.height.snap(to.height());
                member.sweep.snap(horizontalRailMode?follow:0);
                member.sweepY.snap(horizontalRailMode?0:follow);
            }
            applyFrame();
        }else{
            // Keep the dragged card under the finger while the rest of the stack holds its slots.
            for(AppWindow member:cardMembers(window)){
                member.sweep.snap(horizontalRailMode?follow:0);
                member.sweepY.snap(horizontalRailMode?0:follow);
            }
            applyFrame();
        }
    }
    private int sceneScreenX,sceneScreenY;
    private boolean handleRailTouch(AppWindow window,MotionEvent event){
        return handleRailTouch(window,event,false);
    }
    private boolean handleRailTouch(AppWindow window,MotionEvent event,boolean adding){
        boolean oneStep=oneStepMode()&&oneStepController!=null;
        if(ending||resizing||railHidden()||(oneStep&&(!oneStepController.isOpen()||adding)))return false;
        boolean horizontalRailMode=horizontalRail();
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            if(window!=null&&(window.closing||slots.primaryCard(window.id)))return false;
            if(oneStep&&window!=null){
                int slot=oneStepSlot(window);
                if(slot<1||slot>oneStepController.sideSlotCount())return false;
            }
            if(!oneStep&&window!=null&&(event.getButtonState()&MotionEvent.BUTTON_SECONDARY)!=0){
                return showRailRadialMenu(window);
            }
            scene.getLocationOnScreen(railOrigin);
            float localX=event.getRawX()-railOrigin[0],localY=event.getRawY()-railOrigin[1];
            if(oneStep){
                sceneScreenX=railOrigin[0];sceneScreenY=railOrigin[1];
                StageLayout.Bounds col=oneStepController.layout().sideColumnBounds();
                if(localX<col.left||localX>col.right||localY<col.top||localY>col.bottom)return false;
            }else{
                if(localY<railTop()||localY>railBottom())return false;
                if(horizontalRailMode&&(localX<railLeft()||localX>railRight()))return false;
            }
            touchedSide=window;touchedAddCard=adding;trackingRail=true;gestureOffset=railOffset;railDismissReady=false;railReordering=false;railReorderChanged=false;railReorderSlot=-1;railMenuHolding=false;
            railMenuDownX=event.getRawX();railMenuDownY=event.getRawY();
            StageLayout.Bounds cardBounds=window==null?null
                    :(oneStep?oneStepController.presentedSideBounds(Math.max(0,oneStepSlot(window)-1)):visualTarget(slots.slotOf(window.id)));
            gestureWidth=cardBounds==null?0:cardBounds.width();
            gestureHeight=cardBounds==null?0:cardBounds.height();
            View decor=getWindow().getDecorView();
            decor.getLocationOnScreen(controlLocation);
            gestureWindowLeft=controlLocation[0];
            gestureWindowRight=gestureWindowLeft+decor.getWidth();
            gestureWindowEdgeY=railOrigin[1]+(bottomRail()?decor.getHeight():0);
            railGesture.begin(event.getRawX(),event.getRawY(),event.getEventTime(),bottomRail());
            railDragArmed=false;railDragDirect=false;main.removeCallbacks(armRailDrag);
            if(window!=null&&!oneStep){
                // The trackpad already crossed drag slop. No long press or radial menu is needed.
                if(externalStageActive()&&event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                        &&event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)&&event.getDeviceId()==0){
                    beginRailDrag(false,false);
                }else main.postDelayed(armRailDrag,450);
            }
            return true;
        }
        if(!trackingRail)return true;
        if(action==MotionEvent.ACTION_POINTER_DOWN)action=MotionEvent.ACTION_CANCEL;
        StageLayout railLayout=oneStep?null:layout();
        boolean canScroll=railLayout!=null&&railLayout.railScrollable();
        if(action==MotionEvent.ACTION_MOVE){
            if(railMenuHolding){
                float moved=(float)Math.hypot(event.getRawX()-railMenuHoldX,event.getRawY()-railMenuHoldY);
                float dragThreshold=Math.max(dp(10),android.view.ViewConfiguration.get(this).getScaledTouchSlop());
                if(moved<dragThreshold)return true;
                railMenuHolding=false;
                if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
                railGesture.begin(railMenuHoldX,railMenuHoldY,event.getEventTime(),bottomRail());
                railGesture.move(event.getRawX(),event.getRawY(),event.getEventTime(),canScroll,horizontalRailMode);
                beginRailDrag(false,false);
            }
            int history=event.getHistorySize();
            if(history>0){
                float rawOffsetX=event.getRawX()-event.getX(),rawOffsetY=event.getRawY()-event.getY();
                for(int i=0;i<history;i++){
                    railGesture.sample(event.getHistoricalX(i)+rawOffsetX,event.getHistoricalY(i)+rawOffsetY,event.getHistoricalEventTime(i));
                }
            }
        }
        railGesture.move(event.getRawX(),event.getRawY(),event.getEventTime(),canScroll,horizontalRailMode);
        if(oneStep&&touchedSide!=null&&!oneStepVideo.active()&&railGesture.axis==RailGesture.VERTICAL
                &&slots.card(touchedSide.id)!=null&&slots.card(touchedSide.id).apps.size()==1
                &&(railGesture.dy<0||touchedSide.railDragging)){
            AppWindow dragged=touchedSide;
            float x=event.getRawX()-sceneScreenX,y=event.getRawY()-sceneScreenY;
            boolean overHeader=x>=0&&x<scene.getWidth()&&y>=0&&y<oneStepController.layout().headerBounds().bottom;
            if(action==MotionEvent.ACTION_MOVE){
                dragged.railDragging=true;
                dragged.sweep.snap(railGesture.dx);
                dragged.sweepY.snap(railGesture.dy);
                oneStepController.showVideoDrop(overHeader);
                applyFrame();
            }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                trackingRail=false;touchedSide=null;
                dragged.railDragging=false;
                dragged.sweep.target(0);dragged.sweepY.target(0);
                oneStepController.showVideoDrop(false);
                arrange(true);
                if(action==MotionEvent.ACTION_UP&&overHeader)pinOneStepVideo(dragged);
            }
            return true;
        }
        boolean railRightSide=oneStep?!oneStepSideLeft:style.railRight;
        boolean towardMain=horizontalRailMode?railGesture.towardMainVertical():railGesture.towardMain(railRightSide);
        if(!oneStep&&action==MotionEvent.ACTION_MOVE&&!railDragArmed&&!railMenuHolding&&touchedSide!=null&&towardMain)beginRailDrag(true);
        if(action==MotionEvent.ACTION_MOVE){
            boolean alongRail=horizontalRailMode?railGesture.axis==RailGesture.HORIZONTAL:railGesture.axis==RailGesture.VERTICAL;
            if(railDragArmed&&touchedSide!=null&&railReorderSlot>0&&alongRail){
                clearRailSplitPreview();
                reorderRailCard(touchedSide,horizontalRailMode?railGesture.dx:railGesture.dy,horizontalRailMode);return true;
            }
            if(railDragArmed&&touchedSide!=null){
                float progress=horizontalRailMode?railGesture.mergeProgressVertical(layout().railHeight()):railGesture.mergeProgress(railWidth(),railRightSide);
                for(AppWindow member:cardMembers(touchedSide)){
                    member.sweep.snap(railGesture.dx);member.sweepY.snap(railGesture.dy);
                    WorkspaceCard card=slots.card(member.id);boolean flatGroup=card.effectiveFreeform();
                    float tilt=flatGroup?0:sideTilt();
                    member.tilt.snap(tilt*(1-progress));
                }
                if(railSplitPreview!=null){
                    float x=event.getRawX()-railOrigin[0],y=event.getRawY()-railOrigin[1];
                    railSplitPreview.show(insideRailDrop(railLayout,x,y)?railSplitDrop.railAt(x,y):null);
                }
                updateRailDismissFeedback(horizontalRailMode);
                applyFrame();return true;
            }
            if(!railGesture.tap())main.removeCallbacks(armRailDrag);
            if(horizontalRailMode){
                if(railGesture.axis==RailGesture.HORIZONTAL){scrollRailTo(gestureOffset-railGesture.dragDx());}
                else if(railGesture.axis==RailGesture.VERTICAL&&railGesture.lockedOutwardVertical()&&touchedSide!=null){
                    float drag=railGesture.dragDy();
                    float display=(bottomRail()?drag<0f:drag>0f)?drag*.2f:drag;
                    for(AppWindow member:cardMembers(touchedSide))member.sweepY.snap(display);
                    updateRailDismissFeedback(true);
                    applyFrame();
                }
            }else{
                if(!oneStep&&railGesture.axis==RailGesture.VERTICAL){scrollRailTo(gestureOffset-railGesture.dragDy());}
                else if(railGesture.axis==RailGesture.HORIZONTAL&&touchedSide!=null){
                    float drag=railGesture.dragDx();
                    boolean inward=(railRightSide&&drag<0f)||(!railRightSide&&drag>0f);
                    float display=(oneStep||railGesture.lockedOutward(railRightSide))&&inward?drag*.2f:drag;
                    for(AppWindow member:cardMembers(touchedSide))member.sweep.snap(display);
                    updateRailDismissFeedback(false);
                    applyFrame();
                }
            }
        }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            main.removeCallbacks(armRailDrag);
            boolean alreadyConfirmed=railDismissReady;
            railDismissReady=false;
            if(railMenuHolding){
                railMenuHolding=false;trackingRail=false;touchedSide=null;touchedAddCard=false;
                if(action==MotionEvent.ACTION_CANCEL&&railRadialMenu!=null)railRadialMenu.dismissImmediate();
                return true;
            }
            float flingVelocity=dp(260);
            if(railDragArmed){
                SplitDrop plan=railSplitDrop;
                clearRailSplitPreview();
                AppWindow dragged=touchedSide;boolean direct=railDragDirect;boolean reordered=railReordering;boolean reorderChanged=railReorderChanged;
                railDragArmed=false;railDragDirect=false;railReordering=false;railReorderChanged=false;railReorderSlot=-1;trackingRail=false;touchedSide=null;touchedAddCard=false;
                if(reordered){
                    if(dragged!=null)for(AppWindow member:cardMembers(dragged)){member.sweep.target(0);member.sweepY.target(0);}
                    arrange(true);
                    if(reorderChanged)changed();
                    return true;
                }
                if(dragged!=null){
                    List<AppWindow> members=cardMembers(dragged);scene.getLocationOnScreen(railOrigin);
                    float x=event.getRawX()-railOrigin[0],y=event.getRawY()-railOrigin[1];
                    boolean drop=action==MotionEvent.ACTION_UP&&insideRailDrop(railLayout,x,y);
                    boolean outward=horizontalRailMode?railGesture.outwardVertical():railGesture.outward(railRightSide);
                    boolean dismiss=action==MotionEvent.ACTION_UP&&(direct||outward)&&(horizontalRailMode
                            ?railGesture.dismissVertical(gestureHeight,dp(32),gestureWindowEdgeY,flingVelocity)
                            :direct&&!outward?railGesture.dismissMissedMerge(gestureWidth,dp(44),gestureWindowLeft,gestureWindowRight,flingVelocity)
                            :railGesture.dismiss(gestureWidth,dp(32),gestureWindowLeft,gestureWindowRight,flingVelocity));
                    WorkspaceCard source=drop?slots.card(dragged.id):null;
                    if(drop&&source!=null&&(plan==null||plan.matchesRailCards(source,slots.card(slots.primary())))){
                        SplitDrop.Slot choice=plan==null?null:plan.railAt(x,y);
                        resumeRailCard(dragged,()->{
                            for(AppWindow member:members){member.sweep.target(0);member.sweepY.target(0);}
                            if(ending||paused)return;
                            if(dragged.removed||dragged.closing||slots.card(dragged.id)!=source
                                    ||plan!=null&&slots.card(slots.primary())!=plan.target){arrange(true);return;}
                            liveReflow=true;
                            if(choice==null)slots.mergeIntoPrimary(dragged.id);
                            else if(choice.side()==null)slots.mergeIntoPrimary(dragged.id,choice.index());
                            else slots.mergeIntoPrimary(dragged.id,choice.side());
                            groupChanged();
                        },()->{for(AppWindow member:members){member.sweep.target(0);member.sweepY.target(0);}arrange(true);});
                    }else if(!drop&&dismiss){
                        launchRailDismiss(members,horizontalRailMode,true,alreadyConfirmed);
                    }else{
                        for(AppWindow member:members){member.sweep.target(0);member.sweepY.target(0);}arrange(true);
                    }
                }
                return true;
            }
            AppWindow chosen=touchedSide;boolean addChosen=touchedAddCard;trackingRail=false;touchedSide=null;touchedAddCard=false;
            if(chosen!=null){
                boolean outward=horizontalRailMode?railGesture.outwardVertical():railGesture.outward(railRightSide);
                boolean dismiss=action==MotionEvent.ACTION_UP&&outward&&(horizontalRailMode
                        ?railGesture.dismissVertical(gestureHeight,dp(32),gestureWindowEdgeY,flingVelocity)
                        :railGesture.dismiss(gestureWidth,dp(32),gestureWindowLeft,gestureWindowRight,flingVelocity));
                if(dismiss){
                    launchRailDismiss(cardMembers(chosen),horizontalRailMode,false,alreadyConfirmed);
                }else if(action==MotionEvent.ACTION_UP&&railGesture.tap()){
                    chosen.performClick();
                }else{
                    double vx=clampVelocity(railGesture.velocityX(),dp(1200));
                    double vy=clampVelocity(railGesture.velocityY(),dp(1200));
                    for(AppWindow member:cardMembers(chosen)){
                        if(horizontalRailMode){if(Math.abs(member.sweepY.value)>.5)member.sweepY.velocity=vy;}
                        else{if(Math.abs(member.sweep.value)>.5)member.sweep.velocity=vx;}
                        member.sweep.target(0);member.sweepY.target(0);
                    }
                    startAnimation();
                }
            }
            else if(addChosen&&action==MotionEvent.ACTION_UP&&railGesture.tap())addCard.performClick();
            if(railGesture.axis==(horizontalRailMode?RailGesture.HORIZONTAL:RailGesture.VERTICAL))saveState();
            adaptFullscreenPrimary();
        }
        return true;
    }
