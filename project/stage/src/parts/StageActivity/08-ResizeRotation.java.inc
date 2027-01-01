    private Bundle resizeLiveCanvas(IWorkbenchService remote,CanvasUpdate update)throws android.os.RemoteException{
        CanvasSize size=update.size;
        try{
            Bundle reconfigured=remote.reconfigureLiveWindow(
                    update.display,size.width,size.height,size.density,update.legacyFullscreen,update.ignoreRestrictions,session);
            if(reconfigured!=null)return reconfigured;
        }catch(android.os.RemoteException ignored){
            // A helper retained from a previous build can still handle an ordinary resize.
        }
        if(update.legacyFullscreen)try{
            return remote.resizeLiveWindowForFullscreen(update.display,size.width,size.height,size.density,session);
        }catch(android.os.RemoteException ignored){
        }
        return remote.resizeLiveWindow(update.display,size.width,size.height,size.density,session);
    }
    private void canvasResized(CanvasUpdate update,Bundle resized,boolean alignFullscreenCanvas){
        AppWindow w=update.window;
        if(!ending&&!w.removed&&w.display==update.display){
            boolean success=resized.getBoolean("success");
            if(success){
                w.openedIgnoreRestrictions=update.ignoreRestrictions;
                int updatedDisplay=resized.getInt("displayId",update.display);
                if(updatedDisplay>0&&updatedDisplay!=w.display){
                    focusGate.invalidate();
                    railActivity.forget(w.display);railActivity.forget(updatedDisplay);
                    w.setLiveDisplay(updatedDisplay);
                    update.effectiveDisplay=updatedDisplay;
                    if(resized.getBoolean("phoneImeFailed")&&phoneKeyboardRequested())noticePhoneImeFailure();
                    w.activityPaused=false;w.pauseEscapeGuard.onResumedOrReset();railActivityFailed=false;
                    w.portraitLayout.reset();w.portraitSourceValid=false;w.portraitImeKnown=false;
                    w.portraitImeVisible=false;w.portraitProbedAt=0;
                    // A replacement display needs its own native file drag receiver.
                    syncTransferCatchers();
                }
            }
            boolean resumed=resized.getBoolean("resumed");
            if(resumed){
                w.pauseFrameGate.resizeResumed(update.frames,w.frames);
                railActivity.resumed(w.display);finishRailWake(w);
                w.resumeRailFrameForResize(resized.getLong("frameAfterNanos",System.nanoTime()));
                railActivityFailed=false;applyFrame();main.post(this::syncRailActivity);
            }
            if(screenOffPaused&&(resumed||w.display!=update.display))reconcileScreenOffDisplays(resumed?w.display:-1);
            // A replacement display must never inherit the previous player's override.
            if(resumed||w.display!=update.display)syncPlayerBrightness();
            if(update.revision==w.canvasRevision){
                if(update.rotationWake&&w.inputResize==update&&!update.obsolete){
                    update.rotationAcknowledged=true;
                    // Early buffers can be transparent while WM still collects the rotated app.
                    // Keep its proportional snapshot through the same settling interval as splits.
                    if(success&&w.railPreview!=null&&slots.primaryCard(w.id))
                        w.awaitRailFrame(System.nanoTime()+TILED_SLOW_RESIZE_SETTLE_MS*1_000_000L,true);
                }
                if(!success&&update.splitExit){
                    w.canvasStale=true;
                    w.detachedCanvas=null;
                }
                if(success&&!resumed&&w.railPreview!=null&&w.railPreviewGate.waiting()&&w.bufferEdge==0
                        &&w.requestedCanvas==update.size&&workspaceMode()==WorkspaceMode.STAGE
                        &&slots.primaryCard(w.id)&&slots.card(w.id).apps.size()>1&&!slots.card(w.id).effectiveFreeform()){
                    // The wake frame may predate a resize. A task relaunch can then briefly
                    // clear the display, or show through the old preview's letterbox.
                    if(!w.railPreview.hasCanvasPreview())w.railPreview.setBackgroundColor(Color.rgb(39,48,61));
                    w.awaitRailFrame(System.nanoTime()+TILED_SLOW_RESIZE_SETTLE_MS*1_000_000L);
                }
                if(success&&(w.bufferEdge>0||update.awaitFrame||update.veilResize)){
                    long frameAfter=resized.getLong("frameAfterNanos");
                    long now=System.nanoTime();
                    long grace=update.settleTrioResize?2*LEGACY_FULLSCREEN_PREVIEW_GRACE_MS:LEGACY_FULLSCREEN_PREVIEW_GRACE_MS;
                    long settleMs=update.previewSettleMs;
                    if(w.fullscreenPreviewUpdate==update){
                        w.fullscreenPreviewAfter=(frameAfter>0?frameAfter:now)+settleMs*1_000_000L;
                        if(update.splitSettle!=null)
                            update.splitSettle.start(now+(settleMs+grace)*1_000_000L);
                    }
                    w.canvasCommits.add(update.size,frameAfter);
                    w.commitCanvasFrame();
                    if(w.fullscreenPreviewUpdate==update){
                        w.revealFullscreenFrame();
                        if(!update.legacyFullscreen&&update.rotationPreview==null&&!update.pairResize&&!update.settleTrioResize&&!update.stageSplit&&update.stageFrame==null){
                            main.postDelayed(()->{
                                if(w.fullscreenPreviewUpdate==update&&w.requestedCanvas!=update.size)w.clearFullscreenPreview();
                            },settleMs+25L);
                        }
                        // Three display changes can be serialized by WM. Prefer a later real frame
                        // over a timer exposing its letterboxed snapshot. Bound the wait for static apps.
                        if(update.splitSettle==null||update.splitSettle.waitingForFrame()){
                            main.postDelayed(()->{
                                if(w.fullscreenPreviewUpdate!=update)return;
                                // A late orientation or split frame starts its own settle timer in commitCanvasFrame.
                                if(update.rotationPreview!=null&&!update.rotationPreview.waitingForFrame())return;
                                if(update.splitSettle!=null&&!update.splitSettle.waitingForFrame())return;
                                fitStaticCanvas(update);
                                w.clearFullscreenPreview();
                            },settleMs+grace);
                        }
                    }
                    if(w.resizeVeilUpdate==update){
                        w.resizeVeilAfter=(frameAfter>0?frameAfter:System.nanoTime())+update.previewSettleMs*1_000_000L;
                        w.revealResizeVeil();
                        // Clear promptly once a post-resize frame has already committed for static apps.
                        main.postDelayed(()->{if(w.resizeVeilUpdate==update&&w.requestedCanvas!=update.size)w.clearResizeVeil(update);},update.previewSettleMs+25L);
                        main.postDelayed(()->{
                            if(w.resizeVeilUpdate!=update)return;
                            fitStaticCanvas(update);
                            w.clearResizeVeil(update);
                        },update.previewSettleMs+RIBBON_RESIZE_PREVIEW_GRACE_MS);
                    }
                    if(w.fullscreenPreviewUpdate==null&&w.resizeVeilUpdate==null&&w.directRotation.matches(update.size)
                            &&w.requestedCanvas==update.size&&slots.primaryCard(w.id)
                            &&(workspaceMode()==WorkspaceMode.STAGE||workspaceMode()==WorkspaceMode.ONE_STEP)){
                        // A static app may commit its only post-resize frame during the resize IPC.
                        // Fit it promptly once verified without waking a loading cover for slow apps.
                        main.postDelayed(()->{
                            if(ending||update.obsolete||w.removed||w.closing
                                    ||w.inputResize!=update||w.requestedCanvas!=update.size
                                    ||!w.directRotation.matches(update.size))return;
                            if(w.frames>update.framesAtDispatch
                                    &&StageReenterPolicy.isVerifiedPostThresholdFrame(w.lastFrameTimestampNanos,update.startedNanos)){
                                fitStaticCanvas(update);
                            }
                        },TILED_RESIZE_SETTLE_MS);
                    }
                    if(update.deferInteraction&&w.requestedCanvas==update.size){
                        main.postDelayed(()->deferCanvasInteraction(update),INTERACTION_FRAME_GRACE_MS);
                    }
                }else if(w.requestedCanvas==update.size){
                    if(success&&w.bufferEdge==0&&!update.awaitFrame&&!update.veilResize){
                        if(alignFullscreenCanvas){
                            w.layoutCanvas(update.size);
                            applyFrame();
                        }else if((parallelMode()&&parallelTile(w)>=0)||(openCanvasMode()&&openCanvasSlot(w)>=0)){
                            w.layoutCanvas(update.size);
                            applyParallelWindowPose(w);
                        }else if(hyperMode()&&isHyperWindowOnScreen(w.windowId)){
                            w.layoutCanvas(update.size);
                            applyHyperFrame();
                        }else w.applyCanvasSize(update.size);
                    }
                    if(update.awaitFrame||update.veilResize||(!success&&update.prepareOutput)){
                        if(!success){
                            if(update.awaitFrame&&(!update.sceneResize||presentation.workspaceFullscreen()&&slots.primaryCard(w.id)))
                                w.fullscreenCanvasFailed=true;
                            if(update.stageAspectChange||update.sceneResize)w.canvasStale=true;
                        }
                        w.sizeRenderTarget();
                    }
                    w.requestedCanvas=null;
                    w.directRotation.clear();
                    if(!success&&w.railPreview!=null){w.railPreview.endOpenCanvasResize();w.applyRailPreviewCrop();}
                    if(w.fullscreenPreviewUpdate==update)w.clearFullscreenPreview();
                    if(w.resizeVeilUpdate==update)w.clearResizeVeil(update);
                }
            }
        }
        if(w.inputResize==update&&(!(update.awaitFrame||update.veilResize)||w.requestedCanvas!=update.size))w.inputResize=null;
    }
    private final class CanvasUpdate{
        // Set on the UI thread. The worker must not read mutable View state.
        volatile boolean obsolete;
        long startedNanos; // Published by the worker via the canvasResized post.
        final AppWindow window;final int display,frames;int effectiveDisplay,framesAtDispatch;final CanvasSize size;final int revision;
        final boolean fromTiles=returningFromTiles;
        final boolean prepareOutput,rotationWake;
        boolean rotationAcknowledged;
        final boolean splitExit=separatingSplit!=null;
        final boolean splitResize,awaitFrame,sceneResize,stageAspectChange,stageSplit,splitCover,bottomAligned,legacyFullscreen,veilResize,deferInteraction,ignoreRestrictions,pairResize,settleTrioResize;
        final long previewSettleMs;
        final WindowCanvasPolicy.SplitSettle splitSettle;
        boolean spatialPreview;
        WindowCanvasPolicy.RotationPreview rotationPreview; // Set only when the old buffer was successfully copied.
        StageLayout.Bounds stageFrame; // UI thread only, never persisted.
        CanvasUpdate(AppWindow w,boolean parallelTransition,boolean fullscreenToggle,boolean sceneResize,
                     boolean stageAspectChange,boolean keepLive,boolean multiple){
            this.stageAspectChange=stageAspectChange;
            WorkspaceCard card=slots.card(w.id);
            stageSplit=WindowCanvasPolicy.useStageSplitTransition(
                    workspaceMode(),externalStageActive(),stageSplitTransition,splitCommitting,
                    slots.primaryCard(w.id),card!=null&&card.effectiveFreeform());
            splitCover=stageSplit&&WindowCanvasPolicy.stageSplitCover(separatingSplit!=null);
            bottomAligned=stageSplit&&WindowCanvasPolicy.alignSplitPreviewBottom(checkSplitFrames,w.packageName);
            splitSettle=stageSplit?new WindowCanvasPolicy.SplitSettle():null;
            window=w;display=w.display;effectiveDisplay=w.display;frames=w.frames;framesAtDispatch=w.frames;
            size=w.requestedCanvas!=null?w.requestedCanvas:CanvasSize.nativeDisplay(w.canvasWidth,w.canvasHeight,w.canvasDensity);
            revision=w.canvasRevision;splitResize=w.bufferEdge>0&&splitCommitting&&previewing(w);
            ignoreRestrictions=w.plannedIgnoreRestrictions;
            // Wait for matching pixels when changing layout, including Open Canvas expansion.
            // Focus changes and overview only transform existing panes and skip this batch.
            boolean canvasReflow=openCanvasMode()&&!fullscreenToggle&&openCanvasSlot(w)>=0;
            pairResize=canvasReflow&&multiple&&openCanvas.isPairMode();
            settleTrioResize=canvasReflow&&multiple&&openCanvas.size()==OpenCanvasSession.MAX_VISIBLE
                    &&(isOpenCanvasCompactPhone()
                        ||WindowCanvasPolicy.axesFlipped(w.canvasWidth,w.canvasHeight,size.width,size.height));
            // A manual shape change must commit the spatial tile, its hit area and
            // the new app pixels together. Camera pans never enqueue canvas updates.
            this.sceneResize=sceneResize||stageAspectChange||stageSplit||canvasReflow||spatialMode()
                    ||hyperMode()&&!fullscreenToggle&&!resizeVeil.covering(w.id);
            awaitFrame=WindowCanvasPolicy.awaitFrame(fullscreenToggle,this.sceneResize,w.ready,w.requestedCanvas!=null,w.activeSurface!=null);
            legacyFullscreen=fullscreenToggle&&awaitFrame&&w.bufferEdge==0&&PlatformCapabilities.usesLegacyFullscreenSurfaceReattach(android.os.Build.VERSION.SDK_INT);
            boolean desktopVisible=desktopMode()&&desktop.visible(w.windowId);
            boolean modeResizeVeil=hyperMode()||parallelMode()||returningFromTiles||desktopVisible||splitCommitting||freeformResizeCommitting;
            veilResize=!awaitFrame&&keepLive&&modeResizeVeil&&(w.bufferEdge==0||desktopVisible)&&w.ready&&w.requestedCanvas!=null&&w.activeSurface!=null;
            prepareOutput=WindowCanvasPolicy.prepareOutputSize(awaitFrame,veilResize,w.requestedCanvas!=null,
                    w.bufferEdge,Build.MANUFACTURER,Build.VERSION.SDK_INT);
            rotationWake=w.railPreview!=null&&w.bufferEdge==0&&card!=null&&card.apps.size()==1
                    &&slots.primaryCard(w.id)&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive()
                    &&LiveCanvasPolicy.needsSurfaceDetachForResize(Build.MANUFACTURER,Build.VERSION.SDK_INT)
                    &&WindowCanvasPolicy.axesFlipped(w.canvasWidth,w.canvasHeight,size.width,size.height);
            // A second legacy reattach can still be drawing the interrupted system transition.
            boolean multiplePanes=multiple&&(canvasReflow||stageSplit||veilResize&&parallelMode());
            if(multiplePanes||(canvasReflow||stageSplit||veilResize&&(hyperMode()||desktopVisible))&&LiveCanvasPolicy.needsSurfaceDetachForResize(
                    android.os.Build.MANUFACTURER,android.os.Build.VERSION.SDK_INT)){
                previewSettleMs=TILED_SLOW_RESIZE_SETTLE_MS;
            }else if(canvasReflow||stageSplit||veilResize||hyperMode()&&!fullscreenToggle){
                previewSettleMs=TILED_RESIZE_SETTLE_MS;
            }else{
                previewSettleMs=w.fullscreenPreview!=null?LEGACY_FULLSCREEN_REVERSE_SETTLE_MS:LEGACY_FULLSCREEN_SETTLE_MS;
            }
            deferInteraction=awaitFrame||veilResize||splitResize||w.bufferEdge>0&&(parallelMode()||openCanvasMode()||desktopMode()||parallelTransition);
        }
    }
    // The service accepted this size, but a static app can stop submitting frames
    // before the timestamp fence. Match the pane without forging a frame or
    // dropping the pending commit. The normal input gate still applies.
    private void fitStaticCanvas(CanvasUpdate update){
        boolean returning=update.fromTiles&&workspaceMode()==WorkspaceMode.STAGE;
        boolean profile=update.stageAspectChange&&workspaceMode()==WorkspaceMode.STAGE;
        if(ending||update.obsolete||fullscreenMotion.waitingForLayout())return;
        AppWindow w=update.window;
        WorkspaceMode mode=workspaceMode();
        boolean stagePrimary=mode==WorkspaceMode.STAGE&&slots.primaryCard(w.id);
        boolean receivedFrameSinceResize=w.frames>update.framesAtDispatch;
        if(!returning&&!WindowCanvasPolicy.shouldFitStaticCanvas(mode,update.stageAspectChange,update.sceneResize,
                slots.primaryCard(w.id),receivedFrameSinceResize))return;
        if(w.removed||w.closing||!w.ready||w.activeSurface==null
                ||w.display!=update.effectiveDisplay||w.canvasRevision!=update.revision
                ||w.requestedCanvas!=update.size||w.inputResize!=update
                ||profile&&!slots.primaryCard(w.id)
                ||w.bufferEdge!=0||w.canvasCommits.fitted(update.size))return;
        if(!w.canvasCommits.fitNative(update.size,w.bufferEdge,update.startedNanos,w.lastFrameTimestampNanos)){
            // Cover pre-request pixels before the resize preview is removed.
            if(!w.wakeGate.pending()
                    &&!StageReenterPolicy.isVerifiedPostThresholdFrame(w.lastFrameTimestampNanos,update.startedNanos))
                w.beginWakeTransition(update.startedNanos,w.frames,true);
            return;
        }
        w.layoutCanvas(update.size);
        boolean directRotationFit=w.fullscreenPreviewUpdate==null&&w.resizeVeilUpdate==null&&!returning
                &&w.directRotation.matches(update.size)
                &&(stagePrimary||mode==WorkspaceMode.ONE_STEP&&slots.primaryCard(w.id));
        if(directRotationFit){
            boolean spring=!paused&&!stopped&&movingWindow==null&&!splitDivider.dragging();
            w.directRotation.complete(update.size,spring);
            w.canvasCommits.deferInteraction();
            if(w.inputResize==update)w.inputResize=null;
            if(movingWindow==null&&!splitDivider.dragging())arrange(!paused&&!stopped);
            main.post(StageActivity.this::syncRailActivity);
        }else if((stagePrimary||returning)&&movingWindow==null&&!splitDivider.dragging())w.fitReturningPane();
        applyFrame();
        // A previously paused side pane can still carry its old portrait preview.
        // Use the normal wake and preview gates, including their timestamp checks.
        if(w.wakeGate.pending())w.completeWakeIfReady();
        else if(w.wakeCoverShown)w.showFrame();
        w.revealRailFrame();
    }
    private void deferCanvasInteraction(CanvasUpdate update){
        AppWindow w=update.window;
        if(ending||w.removed||w.display!=update.effectiveDisplay||w.canvasRevision!=update.revision||w.requestedCanvas!=update.size)return;
        if(w.canvasCommits.deferInteraction()){
            // A static task may draw just once during the resize IPC. Only fit verified
            // post-request pixels. Keep the real commit queued for a late frame or wake.
            if(w.detachedCanvas==update.size&&w.inputResize==update&&!update.obsolete
                    &&workspaceMode()==WorkspaceMode.STAGE&&!slots.primaryCard(w.id)
                    &&!w.closing&&w.ready&&w.activeSurface!=null&&!fullscreenMotion.waitingForLayout()
                    &&w.canvasCommits.fitNative(update.size,w.bufferEdge,update.startedNanos,w.lastFrameTimestampNanos)){
                w.layoutCanvas(update.size);
                w.checkDetachedFrame=w.canvasRevision;
                applyFrame();
            }else fitStaticCanvas(update);
            if(w.inputResize==update)w.inputResize=null;
            String transition=update.sceneResize?"SCENE":update.awaitFrame?"FULLSCREEN":update.splitResize?"SPLIT":"PARALLEL";
            android.util.Log.i("WorkbenchScene",transition+"_FRAME_DEFERRED display="+update.effectiveDisplay+" revision="+update.revision);
            updateSplitDivider();syncRailActivity();
        }
    }
    private boolean resizeSurface(AppWindow w,boolean preserveDensity,boolean fullscreenCanvas){
        return resizeSurface(w,preserveDensity,fullscreenCanvas,false,null);
    }
    private boolean resizeSurface(AppWindow w,boolean preserveDensity,boolean fullscreenCanvas,boolean deferFallback,
                                  android.graphics.Rect localDisplay){
        // A pin is a viewport into the original player. Reconfiguring its display may stop playback.
        if(oneStepVideo.owns(w.id)&&w.ready&&w.display>0)return false;
        // Only the primary card fills the scene in workspace fullscreen and adapts its canvas;
        // side cards keep their existing canvas and only letterbox inside the rail slot.
        WorkspaceCard card=slots.card(w.id);
        boolean hyper=hyperMode();
        int tile=parallelMode()&&card!=null?parallelTiles.indexOf(card.id):-1;
        int ocSlot=openCanvasMode()&&card!=null?openCanvas.indexOf(card.id):-1;
        // A new open may need a canvas before a hidden parallel/open-canvas card can be shown.
        if(w.returningToSystem||w.returnAfterOpen)return false;
        if(parallelMode()&&tile<0&&w.getLayoutParams()!=null&&(w.qualityChosen||w.failed))return false;
        if(spatialMode()&&ViewportPlanner.keepSpatialCanvas(w.display>0,
                w.portraitChoiceChanged||w.explicitDensityChange,applyingImeCompatResize,
                w.displayProfile.mode,w.plannedShape,w.appTier))return false;
        if(hyper&&!isHyperWindowOnScreen(w.windowId)&&w.getLayoutParams()!=null&&(w.qualityChosen||w.failed))return false;
        if(openCanvasMode()&&ocSlot<0&&w.getLayoutParams()!=null&&(w.qualityChosen||w.failed))return false;
        boolean floatingControls=floatingControlsMode();
        boolean railWillLoad=!floatingControls&&(!w.failed||w.display>=0)&&shouldAutoLoad(w);
        // A cold rail app can open at the destination size. Its task and
        // capability policy remain its own. Commit the exchange only on success.
        AppWindow geometryOwner=w;
        if(w.display<0&&workspaceMode()==WorkspaceMode.STAGE){
            int target=selection.openingDirectedTarget(w.id);
            if(target>=0&&slots.directedTarget(slots.primary())==target&&slots.slotOf(w.id)>0&&card.apps.size()==1){
                AppWindow outgoing=byId(target);
                if(outgoing!=null&&!outgoing.closing&&!outgoing.removed){
                    geometryOwner=outgoing;
                    card=slots.card(target);
                    w.canvasStale=true;
                }
            }
        }
        boolean fullscreenTarget=WindowCanvasPolicy.useFullscreenCanvas(fullscreenCanvas,slots.primaryCard(geometryOwner.id),
                floatingControls,w.display,w.requested,railWillLoad);
        boolean enlargedTarget=!floatingControls&&presentation.stageEnlarged()&&slots.primaryCard(w.id);
        StageLayout canvas=(tile>=0||hyper||ocSlot>=0||desktopMode())?layout():canvasLayout(fullscreenTarget,enlargedTarget);
        StageLayout.Bounds cardCanvas;
        if(desktopMode()){
            updateDesktopViewport();
            cardCanvas=desktopWindow(w).canvasBounds();
        }else if(hyper){
            syncHyperSession();
            StageLayout.Bounds b=ribbon.layout(false).boundsOf(w.windowId);
            cardCanvas=b!=null?b:canvas.canvasTarget(0,0);
        }else if(tile>=0){
            cardCanvas=parallelLayout(false).tile(tile);
        }else if(ocSlot>=0){
            cardCanvas=canvasController.layout().canvasPane(ocSlot);
        }else if(oneStepMode()&&oneStepController!=null){
            float uiDensity=stageDensity();
            cardCanvas=oneStepController.canvasLayout(canvas.viewportWidth(),canvas.viewportHeight(),
                    uiDensity,fullscreenTarget).primaryCanvasBounds();
        }else{
            cardCanvas=canvas.canvasTarget(0,0);
        }
        boolean standaloneCard=!floatingControls&&card!=null&&card.apps.size()==1;
        if((!w.failed||w.display>=0)&&shouldAutoLoad(w))ensureCanvasQuality(w,cardCanvas,standaloneCard);
        StageLayout.Bounds pane=hyper||spatialMode()||desktopMode()?cardCanvas:((tile>=0||ocSlot>=0)?ParallelLayout.member(cardCanvas,memberIndex(w,card),card,dp(ParallelLayout.MEMBER_GUTTER_DP)):memberInCard(geometryOwner,card,canvas,cardCanvas));
        boolean nativePixels=nativePixelCanvas(w);
        int paneWidth=Math.max(1,nativePixels?(int)Math.floor(pane.width()):Math.round(pane.width()));
        int paneHeight=Math.max(1,nativePixels?(int)Math.floor(pane.height()):Math.round(pane.height()));
        if(w.ready&&w.display>=0&&w.portraitImeVisible&&!w.portraitChoiceChanged
                &&(separatingSplit==null||slots.primaryCard(w.id))
                &&!applyingFullscreenLayout&&!applyingImeCompatResize&&!applyingStyleLayout&&splitPreview==null&&!liveReflow&&w.getLayoutParams()!=null){
            boolean wasLandscapePane=w.portraitCanvas||w.canvasWidth>w.canvasHeight;
            if(wasLandscapePane==(paneWidth>paneHeight)){
                if(!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component))
                    w.imeResize.defer(w.imeDisplayWidth,localDisplay==null?0:localDisplay.width());
                return false;
            }
        }
        w.imeResize.clear();
        int cardWidth=Math.max(1,nativePixels?(int)Math.floor(cardCanvas.width()):Math.round(cardCanvas.width()));
        int cardHeight=Math.max(1,nativePixels?(int)Math.floor(cardCanvas.height()):Math.round(cardCanvas.height()));
        int displayDensity=stageDensityDpi();
        android.graphics.Rect nativeBounds=localDisplay!=null?localDisplay:stageMaxBounds();
        boolean displayDensityChanged=w.imeDisplayDensity>0&&w.imeDisplayDensity!=displayDensity;
        // Reuse the same physical bounds for reminders without querying WindowManager on each probe.
        w.imeDisplayWidth=nativeBounds.width();
        w.imeDisplayHeight=nativeBounds.height();
        w.imeDisplayDensity=displayDensity;
        boolean explicitAspect=spatialMode()||parallelMode();
        boolean disallowPortraitWindow=(floatingControlsMode()&&!parallelMode())||(card!=null&&card.effectiveFreeform())
                ||(!parallelMode()&&w.displayProfile.mode==AppDisplayProfile.Mode.LANDSCAPE&&(fullscreenTarget||enlargedTarget));
        boolean external=externalStageActive();
        int fixedEdge=w.bufferEdge>0?w.bufferEdge:w.plannedBufferEdge;
        int nativeEdge=CanvasSize.renderEdgeLimit(external?externalPresenter.canvasLimit():0,fixedEdge);
        ViewportPlanner.Plan plan=ViewportPlanner.plan(
                paneWidth,paneHeight,cardWidth,cardHeight,
                nativeBounds.width(),nativeBounds.height(),displayDensity,
                nativePixels,disallowPortraitWindow,
                android.os.Build.MANUFACTURER,android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT,
                w.capabilitySignals,w.displayProfile,w.portraitLayout,nativeEdge,explicitAspect);
        CanvasSize baseline=plan.canvas();
        boolean budgetExternal=external&&nativePixels&&fixedEdge==0
                &&plan.tier()!=AppCapabilityProfiler.Tier.SPECIAL_NATIVE;
        if(budgetExternal)baseline=canvasBudget.fitExternal(w.id,baseline);
        boolean hasExternalDpiOverride=external&&externalPresenter!=null
                &&externalPresenter.hasAppDpiOverride(w.packageName,w.userId);
        if(external&&externalPresenter!=null){
            w.externalEffectiveDpi=hasExternalDpiOverride
                    ?externalPresenter.resolveEffectiveAppDpi(baseline.density,w.packageName,w.userId):0;
            boolean allowPixelScale=plan.tier()!=AppCapabilityProfiler.Tier.SPECIAL_NATIVE
                    &&(!baseline.portraitCompatibility||desktopMode());
            int scaleEdge=nativePixels?nativeEdge:Math.min(nativeEdge,1920);
            long maxPixels=fixedEdge==0&&plan.tier()!=AppCapabilityProfiler.Tier.SPECIAL_NATIVE
                    ?canvasBudget.availablePixels(w.id):0L;
            baseline=externalPresenter.applyCanvasOverrides(
                    baseline,w.packageName,w.userId,allowPixelScale,scaleEdge,maxPixels);
        }else{
            w.externalEffectiveDpi=0;
        }
        boolean localIme=!external&&w.bufferEdge==0&&w.plannedBufferEdge==0
                &&!LiveCanvasPolicy.stableCanvasAllowed(android.os.Build.MANUFACTURER,android.os.Build.DEVICE,
                        android.os.Build.VERSION.SDK_INT,w.packageName);
        ImeCanvasCompat.Resolution imeCompat=currentImeCompat();
        CanvasSize size=ImeCanvasCompat.alignWidthIfNeeded(baseline,nativeBounds.width(),nativeBounds.height(),
                displayDensity,nativePixels,localIme,card!=null&&card.effectiveFreeform(),standaloneCard,imeCompat);
        if(budgetExternal&&size!=baseline&&(Math.max(size.width,size.height)>nativeEdge
                ||!canvasBudget.canFitNative(w.id,(long)size.width*size.height)))size=baseline;
        boolean imeAligned=size!=baseline;
        boolean imeHeightClamped=imeCompat.clampHeightToDisplay&&ImeCanvasCompat.isHeightClamped(baseline,size);
        boolean isGame=w.capabilitySignals!=null&&w.capabilitySignals.isGame();
        // Never multiply the phone and keyboard scale factors, or supersample an explicit 1:1 canvas.
        CanvasSize phoneBase=null;
        boolean multiPane=(tile>=0&&!parallelTiles.enlarged())||(card!=null&&card.apps.size()>1);
        if(!imeAligned&&imeCompat.source!=ImeCanvasCompat.Source.USER_DISABLED&&!externalStageActive()){
            CanvasSize candidate=ViewportPlanner.compactPhonePane(plan,w.displayProfile,multiPane,nativePixels&&localIme,
                    paneWidth,paneHeight,nativeBounds.width(),nativeBounds.height(),displayDensity,
                    android.util.DisplayMetrics.DENSITY_DEVICE_STABLE,isGame);
            if(candidate!=size&&canvasBudget.canFitNative(w.id,(long)candidate.width*candidate.height)){
                phoneBase=size;
                size=candidate;
            }
        }
        if(w.qualityChosen&&w.bufferEdge==0&&w.plannedBufferEdge==0
                &&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)){
            canvasBudget.updatePixels(w.id,(long)size.width*size.height);
        }
        w.plannedShape=plan.shape();
        w.appTier=plan.tier();
        w.plannedIgnoreRestrictions=plan.ignoreSizeRestrictions();
        CanvasSize prior=w.requestedCanvas;
        int previousWidth=prior==null?w.canvasWidth:prior.width,previousHeight=prior==null?w.canvasHeight:prior.height,
                previousDensity=prior==null?w.canvasDensity:prior.density;
        boolean previousPortrait=prior==null?w.portraitCanvas:prior.portraitCompatibility;
        boolean typingCanvas=hyper&&nativePixels&&localIme&&!imeAligned
                &&w.displayProfile.scale==AppDisplayProfile.Scale.STANDARD
                &&!isGame
                &&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component);
        if(w.display>=0){
            // Entering or leaving a scaled canvas must apply its matching dpi immediately.
            boolean previousImeAligned=prior==null?w.canvasImeAligned:w.requestedImeAligned;
            boolean leavingImeCompat=previousImeAligned&&!imeAligned;
            boolean wasScaled=prior==null?w.canvasImeAligned||w.phonePaneBase!=null
                    :w.requestedImeAligned||w.requestedPhonePaneBase!=null;
            // IME width alignment can introduce a small DPI change on every phone turn.
            // Preserve the prior reading scale if both axes still satisfy the normal limits.
            boolean stableTurn=standaloneCard&&workspaceMode()==WorkspaceMode.STAGE&&localIme
                    &&previousImeAligned&&imeAligned&&!isGame
                    &&(WindowCanvasPolicy.axesFlipped(previousWidth,previousHeight,size.width,size.height)
                        ||previousWidth==size.width&&previousHeight==size.height)
                    &&ViewportPlanner.canRetainAlignedDensity(size,previousDensity,nativeBounds.width(),
                            nativeBounds.height(),displayDensity);
            size=ViewportPlanner.stabilizeDensity(size,previousDensity,
                    displayDensityChanged||w.explicitDensityChange||applyingImeCompatResize||hasExternalDpiOverride
                            ||(!stableTurn&&(imeAligned||phoneBase!=null||wasScaled)),
                    preserveDensity,nativeBounds.width(),nativeBounds.height(),displayDensity,isGame);
            if(typingCanvas&&hyperSession.expandedForInput()&&!leavingImeCompat&&!w.explicitDensityChange){
                size=HyperImeLayout.keepDensity(hyperSession.inputExpansion(w.windowId,scene.getWidth(),hyperViewportHeight()),size);
            }
        }
        // A wide window's previous density can survive stabilization. Check the final
        // split size so returning to a narrow pane also prepares it for typing.
        if(typingCanvas&&!w.explicitDensityChange&&paneWidth<scene.getWidth()*HyperImeLayout.MAX_INPUT_FRACTION)
            size=HyperImeLayout.prepareLandscape(size,nativeBounds.width(),nativeBounds.height(),displayDensity);
        w.explicitDensityChange=false;
        boolean ignoreChanged=w.display>=0&&w.ready&&w.bufferEdge==0
                &&android.os.Build.VERSION.SDK_INT>=36&&w.openedIgnoreRestrictions!=w.plannedIgnoreRestrictions;
        boolean changed=!size.matches(previousWidth,previousHeight,previousDensity,previousPortrait)||ignoreChanged;
        if(!changed&&w.getLayoutParams()!=null){
            if(prior==null){w.phonePaneBase=phoneBase;w.canvasImeAligned=imeAligned;w.canvasImeHeightClamped=imeHeightClamped;}
            else{w.requestedPhonePaneBase=phoneBase;w.requestedImeAligned=imeAligned;w.requestedImeHeightClamped=imeHeightClamped;}
            return false;
        }
        if(w.display<0){
            if(w.requested){
                w.reflowAfterOpen=true;
                return false;
            }
            w.requestedCanvas=null;
            w.phonePaneBase=phoneBase;
            w.canvasImeAligned=imeAligned;
            w.requestedPhonePaneBase=phoneBase;
            w.requestedImeAligned=imeAligned;
            w.canvasImeHeightClamped=imeHeightClamped;
            w.requestedImeHeightClamped=imeHeightClamped;
            w.applyCanvasSize(size);
        }
        else if(w.ready&&(w.bufferEdge>0||deferFallback||prior!=null||hyper||ocSlot>=0||desktopMode()||(tile>=0||splitCommitting||freeformResizeCommitting)&&preserveDensity
                ||size.portraitCompatibility!=previousPortrait||ignoreChanged)){
            w.canvasRevision++;w.canvasCommits.clear();w.requestedCanvas=size;
            w.requestedPhonePaneBase=phoneBase;
            w.requestedImeAligned=imeAligned;
            w.requestedImeHeightClamped=imeHeightClamped;
        }
        else if(preserveDensity){
            w.requestedCanvas=size;
            w.requestedPhonePaneBase=phoneBase;
            w.requestedImeAligned=imeAligned;
            w.requestedImeHeightClamped=imeHeightClamped;
        }
        else{
            w.phonePaneBase=phoneBase;
            w.canvasImeAligned=imeAligned;
            w.requestedPhonePaneBase=phoneBase;
            w.requestedImeAligned=imeAligned;
            w.canvasImeHeightClamped=imeHeightClamped;
            w.requestedImeHeightClamped=imeHeightClamped;
            w.applyCanvasSize(size);
        }
        return changed;
    }
    private WorkspaceCard presentedSplit(WorkspaceCard card){
        return emphasis!=null&&emphasis.applies(card)?emphasis.enlarged:card;
    }
    private int oneStepPaneGap(){return Math.max(1,dp(OneStepLayout.SLOT_GAP_DP));}
    private StageLayout.Bounds oneStepMember(AppWindow w,WorkspaceCard card,StageLayout.Bounds area){
        return PaneLayout.member(area,memberIndex(w,card),card.weights,card.axis,oneStepPaneGap());
    }
    private StageLayout.Bounds memberInCard(AppWindow w,WorkspaceCard card,StageLayout geometry,StageLayout.Bounds bounds){
        card=presentedSplit(card);
        if(oneStepMode()&&card.apps.size()>1&&!card.effectiveFreeform())return oneStepMember(w,card,bounds);
        return card.effectiveFreeform()?geometry.freeMember(bounds,card.placements.get(w.windowId)):
                geometry.member(bounds,memberIndex(w,card),card.weights,card.axis);
    }
    private StageLayout.Bounds memberBounds(AppWindow w,StageLayout.Bounds cardBounds){
        WorkspaceCard card=slots.card(w.id);if(card==null)return cardBounds;
        card=previewing(w)?splitPreview:presentedSplit(card);
        if(card.effectiveFreeform())return layout().freeMember(cardBounds,card.placements.get(w.windowId));
        if(card.apps.size()>1){
            boolean fullscreenPrimary=presentation.workspaceFullscreen()&&slots.primaryCard(w.id);
            boolean enlargedPrimary=presentation.stageEnlarged()&&slots.primaryCard(w.id);
            StageLayout canvas=canvasLayout(fullscreenPrimary,enlargedPrimary);StageLayout.Bounds reference=canvas.canvasTarget(0,0);
            StageLayout.Bounds member=canvas.member(reference,memberIndex(w,card),card.weights,card.axis);
            return (fullscreenPrimary||enlargedPrimary)?StageLayout.mapMemberFill(cardBounds,reference,member):StageLayout.mapMember(cardBounds,reference,member);}
        return layout().member(cardBounds,memberIndex(w,card),card.weights,card.axis);
    }
    private boolean previewing(AppWindow w){return slots.primaryCard(w.id)&&sameSplitPreview(slots.card(w.id));}
    private boolean previewingMember(AppWindow w){
        if(!previewing(w))return false;
        if(w.requestedCanvas!=null)return true;
        WorkspaceCard card=slots.card(w.id);
        int index=memberIndex(w,card);
        if(index<0||index>=card.weights.size()||index>=splitPreview.weights.size())return false;
        return Math.abs(splitPreview.weights.get(index)-card.weights.get(index))>1e-5f;
    }
    private boolean sameSplitPreview(WorkspaceCard card){
        return splitPreview!=null&&card!=null&&!card.effectiveFreeform()&&splitPreview.id.equals(card.id)
                &&splitPreview.axis==card.axis&&splitPreview.apps.equals(card.apps);
    }
    private int memberIndex(AppWindow w,WorkspaceCard card){for(int i=0;i<card.apps.size();i++)if(card.apps.get(i).id.equals(w.windowId))return i;return 0;}
    private StageLayout.Bounds windowTarget(AppWindow w){
        return windowTarget(w,null,null);
    }
    private StageLayout.Bounds windowTarget(AppWindow w,ParallelLayout tiles){
        return windowTarget(w,tiles,null);
    }
    private void ensureCanvasQuality(AppWindow w,StageLayout.Bounds cardCanvas,boolean standaloneCard){
        if(w.qualityChosen)return;
        int displayDensity=stageDensityDpi();
        int cardWidth=Math.max(1,(int)Math.floor(cardCanvas.width())),cardHeight=Math.max(1,(int)Math.floor(cardCanvas.height()));
        int nativeEdge=externalStageActive()?externalPresenter.canvasLimit():CanvasSize.DEFAULT_MAX_EDGE;
        CanvasSize nativeFull=CanvasSize.nativePaneWithin(cardWidth,cardHeight,displayDensity,cardWidth,cardHeight,nativeEdge);
        CanvasSize legacyFull=CanvasSize.paneWithin(cardWidth,cardHeight,displayDensity,cardWidth,cardHeight);
        android.graphics.Rect bounds=stageMaxBounds();
        boolean stable=LiveCanvasPolicy.stableCanvasAllowed(android.os.Build.MANUFACTURER,android.os.Build.DEVICE,
                android.os.Build.VERSION.SDK_INT,w.packageName);
        int edge=CanvasSize.stableBufferEdge(bounds.width(),bounds.height(),stageDensity(),slots.size(),style);
        CanvasSize budgetNative=stable?nativeFull:ImeCanvasCompat.alignWidthIfNeeded(
                nativeFull,bounds.width(),bounds.height(),displayDensity,true,true,false,standaloneCard,currentImeCompat());
        if(externalStageActive()&&Math.max(budgetNative.width,budgetNative.height)>nativeEdge)budgetNative=nativeFull;
        long nativeCost=stable?(long)edge*edge:(long)budgetNative.width*budgetNative.height;
        long legacyCost=stable?(long)LiveCanvasArea.BUFFER_EDGE*LiveCanvasArea.BUFFER_EDGE:(long)legacyFull.width*legacyFull.height;
        if(WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component))
            nativeCost=legacyCost=(long)bounds.width()*bounds.height();
        w.nativePixels=canvasBudget.reserve(w.id,nativeCost,legacyCost);
        w.plannedBufferEdge=stable?(w.nativePixels?edge:LiveCanvasArea.BUFFER_EDGE):0;
        w.qualityChosen=true;
    }
    private String readDefaultInputMethod(){
        try{
            String ime=android.provider.Settings.Secure.getString(
                    getContentResolver(),android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            return ime==null?"":ime;
        }catch(Throwable ignored){
            return "";
        }
    }
    private void registerDefaultImeObserver(){
        if(defaultImeObserver!=null)return;
        try{
            android.net.Uri uri=android.provider.Settings.Secure.getUriFor(
                    android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if(uri==null)return;
            defaultImeObserver=new android.database.ContentObserver(main){
                @Override public void onChange(boolean selfChange){
                    refreshDefaultInputMethod(true);
                }
            };
            getContentResolver().registerContentObserver(uri,false,defaultImeObserver);
        }catch(Throwable ignored){
            defaultImeObserver=null;
        }
    }
    private void unregisterDefaultImeObserver(){
        if(defaultImeObserver==null)return;
        try{getContentResolver().unregisterContentObserver(defaultImeObserver);}catch(Throwable ignored){}
        defaultImeObserver=null;
    }
    private ImeCanvasCompat.Resolution currentImeCompat(){
        return ImeCanvasCompat.resolve(activeDefaultIme,imeWidthCompatOverrides,runtimeOverflowImes);
    }
    private ImeCanvasCompat.Resolution autoImeCompat(){
        return ImeCanvasCompat.recommendation(activeDefaultIme,runtimeOverflowImes);
    }
    private void refreshDefaultInputMethod(boolean resizeIfChanged){
        String nextIme=readDefaultInputMethod();
        boolean imeChanged=!nextIme.equals(activeDefaultIme);
        if(imeChanged){
            activeImeGeneration++;
            if(imeCompatBanner!=null)imeCompatBanner.hide();
        }
        ImeCanvasCompat.Resolution previous=currentImeCompat();
        activeDefaultIme=nextIme;
        ImeCanvasCompat.Resolution next=currentImeCompat();
        if(!previous.sameGeometryPolicy(next))pendingImeCompatResize=true;
        if(!resizeIfChanged||!pendingImeCompatResize)return;
        flushPendingImeCompatResize();
    }
    private void recordRuntimeImeWidthOverflow(AppWindow w,String pkg){
        ImeCanvasCompat.Resolution current=currentImeCompat();
        if(current.source==ImeCanvasCompat.Source.USER_DISABLED
                ||current.source==ImeCanvasCompat.Source.USER_ENABLED)return;
        if(runtimeOverflowImes.add(pkg)){
            android.util.Log.i("WorkbenchScene","IME_COMPAT_OVERFLOW_DETECTED pkg="+pkg
                    +" canvas="+w.canvasWidth+"x"+w.canvasHeight
                    +" clampHeight="+ImeCanvasCompat.clampsHeightOnEnable(pkg));
        }
    }
    private void saveImeWidthCompat(
            String imePackage,
            cn.paperfly.workbench.model.ImeWidthCompatChoice choice,
            Runnable applyStyleAfterSave){
        saveImeWidthCompat(imePackage,choice,applyStyleAfterSave,null);
    }
    private void saveImeWidthCompat(
            String imePackage,
            cn.paperfly.workbench.model.ImeWidthCompatChoice choice,
            Runnable applyStyleAfterSave,
            Runnable onComplete){
        int navGen=dialogNavGeneration;
        Runnable safeComplete=()->{
            if(onComplete!=null&&!ending&&!paused&&!stopped&&activeDialog==null&&navGen==dialogNavGeneration){
                onComplete.run();
            }
        };
        if(imePackage==null||imePackage.isEmpty()||ending){
            if(!ending&&applyStyleAfterSave!=null)applyStyleAfterSave.run();
            safeComplete.run();
            return;
        }
        savingImeCompatPackages.add(imePackage);
        persistence.setImeWidthCompat(imePackage,choice,library->{
            savingImeCompatPackages.remove(imePackage);
            if(ending)return;
            ImeCanvasCompat.Resolution previous=currentImeCompat();
            imeWidthCompatOverrides=library.imeWidthCompat;
            ImeCanvasCompat.Resolution next=currentImeCompat();
            android.util.Log.i("WorkbenchScene","IME_COMPAT_PREF_SAVED pkg="+imePackage
                    +" choice="+choice+" scope="+next.scope+" source="+next.source
                    +" clampHeight="+next.clampHeightToDisplay);
            boolean policyChanged=!previous.sameGeometryPolicy(next);
            if(applyStyleAfterSave!=null){
                boolean canResizeNow=started&&!paused&&!stopped&&service!=null&&!windows.isEmpty();
                if(canResizeNow){
                    pendingImeCompatResize=false;
                    main.removeCallbacks(flushPendingImeCompat);
                }else if(policyChanged){
                    pendingImeCompatResize=true;
                }
                applyingImeCompatResize=policyChanged;
                try{
                    applyStyleAfterSave.run();
                }finally{
                    applyingImeCompatResize=false;
                }
                safeComplete.run();
                return;
            }
            if(policyChanged){
                pendingImeCompatResize=true;
                flushPendingImeCompatResize();
            }
            safeComplete.run();
        },error->{
            savingImeCompatPackages.remove(imePackage);
            saveFailed(error);
            if(!ending&&applyStyleAfterSave!=null)applyStyleAfterSave.run();
            safeComplete.run();
        });
    }
    private String imeDisplayLabel(String imePackage){
        if(imePackage==null||imePackage.isEmpty())return "";
        try{
            android.content.pm.PackageManager pm=getPackageManager();
            CharSequence label=pm.getApplicationLabel(pm.getApplicationInfo(imePackage,0));
            if(label!=null&&label.length()>0)return label.toString();
        }catch(Throwable ignored){}
        return imePackage;
    }
    private void flushPendingImeCompatResize(){
        if(!pendingImeCompatResize||ending)return;
        if(!started||paused||stopped||(!externalStageActive()&&deferSceneRelayout())||service==null||windows.isEmpty())return;
        if(trackingRail||dockDragging||movingWindow!=null||splitPreview!=null){
            main.removeCallbacks(flushPendingImeCompat);
            main.postDelayed(flushPendingImeCompat,180);
            return;
        }
        pendingImeCompatResize=false;
        main.removeCallbacks(flushPendingImeCompat);
        ImeCanvasCompat.Resolution resolution=currentImeCompat();
        android.util.Log.i("WorkbenchScene","IME_COMPAT_CHANGED scope="+resolution.scope
                +" source="+resolution.source+" ime="+activeDefaultIme);
        applyingImeCompatResize=true;
        try{
            resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),
                    true,presentation.workspaceFullscreen(),false);
        }finally{
            applyingImeCompatResize=false;
        }
    }
    private boolean nativePixelCanvas(AppWindow w){return w.qualityChosen&&w.nativePixels;}
    private StageLayout.Bounds presentCanvas(StageLayout.Bounds pane,AppWindow w,boolean fill){
        if(w.plannedShape==ViewportPlanner.Shape.LANDSCAPE_16_9)
            return StageLayout.fitCanvas(pane,w.canvasWidth,w.canvasHeight);
        if(w.portraitCanvas)return StageLayout.fitPortraitCanvas(pane,w.canvasWidth,w.canvasHeight,nativePixelCanvas(w));
        if(nativePixelCanvas(w)&&StageLayout.fitsAtNativeScale(pane,w.canvasWidth,w.canvasHeight))
            return StageLayout.fitCanvasAtNativeScale(pane,w.canvasWidth,w.canvasHeight);
        return fill?pane:StageLayout.fitCanvas(pane,w.canvasWidth,w.canvasHeight);
    }
    private StageLayout.Bounds windowTarget(AppWindow w,ParallelLayout tiles,OpenCanvasLayout ocLayout){
        if(desktopMode()&&desktop.get(w.windowId)!=null)
            return desktop.get(w.windowId).fittedContent(w.canvasWidth,w.canvasHeight);
        if(spatialMode()){
            SpatialCanvasSession.Tile tile=spatial.get(w.windowId);
            if(tile!=null)return new StageLayout.Bounds(tile.left,tile.top,tile.right,tile.bottom);
        }
        if(hyperMode()){
            StageLayout.Bounds pane=ribbon.layout(ribbon.resizingWindow()!=null).boundsOf(w.windowId);
            if(pane!=null){
                StageLayout.Bounds target=WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)
                        ? StageLayout.fitCanvas(pane,w.canvasWidth,w.canvasHeight):presentCanvas(pane,w,true);
                // Even-pixel native canvases may leave one spare pixel. Keep it at the seam.
                if(hyperSession.usesPairSplitOrSingle()&&pane.left==0&&target.left==1&&pane.width()-target.width()<2f)
                    return new StageLayout.Bounds(0f,target.top,target.width(),target.bottom);
                return target;
            }
        }
        if(tiles!=null){
            int index=parallelTile(w);
            if(index>=0){
                WorkspaceCard card=slots.card(w.id);
                StageLayout.Bounds pane=ParallelLayout.member(tiles.tile(index),memberIndex(w,card),card,dp(ParallelLayout.MEMBER_GUTTER_DP));
                return WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)
                        ? StageLayout.fitCanvas(pane,w.canvasWidth,w.canvasHeight):presentCanvas(pane,w,true);
            }
        }
        if(ocLayout!=null){
            int slot=openCanvasSlot(w);
            if(slot>=0){
                return openCanvasMemberBounds(w,ocLayout.screenBounds(slot));
            }
        }
        boolean oneStep=oneStepMode()&&oneStepController!=null;
        StageLayout.Bounds slotTarget;
        if(oneStep){
            if(oneStepVideo.owns(w.id))return oneStepController.layout().videoBounds(oneStepController.openProgress());
            slotTarget=slots.primaryCard(w.id)
                    ?oneStepController.presentedPrimaryBounds()
                    :oneStepController.presentedSideBounds(Math.max(0,oneStepSlot(w)-1));
        }else{
            slotTarget=cardTarget(w);
        }
        WorkspaceCard card=slots.card(w.id);
        StageLayout.Bounds pane=oneStep&&card!=null&&card.apps.size()>1&&!card.effectiveFreeform()
                ?oneStepMember(w,previewing(w)?splitPreview:presentedSplit(card),slotTarget)
                :memberBounds(w,slotTarget);
        if(previewingMember(w))return w.portraitCanvas
                ?StageLayout.fitPortraitCanvas(pane,w.canvasWidth,w.canvasHeight,nativePixelCanvas(w)):pane;
        // Collapsing the rail does not resize the live app. Preserve the entire buffer,
        // including bottom actions, when the available rectangle changes aspect ratio.
        if(oneStep&&oneStepController.openProgress()<1f&&slots.primaryCard(w.id)&&!card.effectiveFreeform())
            return presentCanvas(pane,w,false);
        // cardTarget has already resolved geometry for the current stage.
        boolean sideCoverCrop=!slots.primaryCard(w.id)&&!w.portraitCanvas
                &&!card.effectiveFreeform()&&card.apps.size()==1
                &&(oneStep||geometry.horizontalRail()||workspaceMode()==WorkspaceMode.STAGE)
                &&(w.canvasStale||StageLayout.needsCoverCrop(pane.width(),pane.height(),w.canvasWidth,w.canvasHeight));
        boolean awaitingRotation=isAwaitingRotationFrame(w);
        boolean oneStepFill=oneStep&&(!slots.primaryCard(w.id)
                ?(!card.effectiveFreeform()&&!awaitingRotation
                        &&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component))
                :WindowCanvasPolicy.fillOneStepPrimary(card.effectiveFreeform(),awaitingRotation,
                        WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component),
                        w.canvasImeHeightClamped,pane.width(),pane.height(),w.canvasWidth,w.canvasHeight));
        if(slots.primaryCard(w.id)&&!card.effectiveFreeform()
                &&w.requestedCanvas!=null&&w.inputResize!=null&&w.inputResize.stageSplit
                &&!w.requestedCanvas.portraitCompatibility&&!w.requestedImeHeightClamped
                &&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)
                &&w.plannedShape!=ViewportPlanner.Shape.LANDSCAPE_16_9){
            return pane;
        }
        boolean fill=sideCoverCrop||oneStepFill
                ||slots.primaryCard(w.id)&&!card.effectiveFreeform()&&!awaitingRotation
                &&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)
                &&!w.canvasImeHeightClamped
                &&((stylePreviewing||(styleResizeFillPending&&w.requestedCanvas!=null))&&!w.portraitCanvas
                   ||(!oneStep||oneStepFill)&&(presentation.workspaceFullscreen()||presentation.stageEnlarged())&&!w.fullscreenCanvasFailed
                   ||w.requestedCanvas!=null&&card.id.equals(fullscreenContentCard));
        return presentCanvas(pane,w,fill);
    }
    private boolean isAwaitingRotationFrame(AppWindow w){
        return w.directRotation.awaiting(w.requestedCanvas,w.canvasCommits.fitted(w.requestedCanvas));
    }
    private boolean canvasSettling(){
        for(AppWindow w:windows)if((!parallelMode()||parallelTile(w)>=0)&&(!hyperMode()||isHyperWindowOnScreen(w.windowId))&&(!openCanvasMode()||openCanvasSlot(w)>=0)&&(!desktopMode()||desktop.visible(w.windowId))&&(w.fullscreenPreview!=null||w.resizeVeilUpdate!=null||w.requestedCanvas!=null&&!w.canvasCommits.interactionDeferred()))return true;
        return false;
    }

    private boolean imeSceneSettled(){
        WindowInsets insets=scene.getRootWindowInsets();
        return started&&!ending&&!paused&&!stopped&&!externalPicker&&!restoring&&!animating&&lastFrameNanos==0
                &&!resizing&&!layoutDirty&&!canvasSettling()&&!trackingRail&&!dockDragging&&!hyperLift.active()&&!ribbon.moving()&&!canvasController.peekDragging()
                &&movingWindow==null&&splitPreview==null
                &&!WindowCompat.isImeVisible(insets)
                &&(activeDialog==null||!activeDialog.isShowing())&&!dockPopover.isShowing()
                &&(railRadialMenu==null||!railRadialMenu.isShowing());
    }

    private boolean portraitSceneSettled(){
        return imeSceneSettled()&&!floatingControlsMode();
    }

    private void scheduleImeProbe(AppWindow w,long delayMs){
        if(w==null||ending||paused||stopped)return;
        w.portraitProbedAt=0;
        main.removeCallbacks(portraitTick);
        main.postDelayed(portraitTick,delayMs);
    }

    private boolean canProbeActivity(AppWindow w){
        return w!=null&&w.ready&&w.frames>0&&w.display>0&&!w.removed&&!w.closing&&!w.touching&&!w.activityPaused;
    }

    private boolean canInspectPortrait(AppWindow w){
        return canProbeActivity(w)&&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component);
    }

    // Probe and apply against the same visible panes, including a former IME owner.
    private boolean imeResizeTarget(AppWindow w){
        if(parallelMode())return parallelTile(w)>=0;
        if(hyperMode())return isHyperWindowOnScreen(w.windowId);
        if(openCanvasMode())return openCanvasSlot(w)>=0;
        if(desktopMode())return desktop.visible(w.windowId);
        if(spatialMode())return spatial.isVisible(w.windowId);
        return slots.primaryCard(w.id);
    }

    private void checkPortraitCompatibility(){
        if(ending||paused||stopped||windows.isEmpty())return;
        AppWindow focused=inputTarget();
        long probeDelay=activityProbe.nextDelayMs(SystemClock.uptimeMillis(),focused!=null&&focused.portraitImeVisible);
        main.postDelayed(portraitTick,probeDelay);
        if(!imeSceneSettled()){portraitHint.hide();secureWindowBanner.hide();imeCompatBanner.hide();return;}
        if(service==null||focused==null||focused.display!=imeBannerDisplay)imeCompatBanner.hide();
        if(service==null||portraitProbePending)return;
        AppWindow next=null;
        boolean allowPortrait=!floatingControlsMode();
        List<AppWindow> updates=null;
        for(AppWindow w:windows){
            if(!canInspectPortrait(w))continue;
            // A local keyboard can disappear as focus moves to a neighbouring display.
            // Recheck its cached visible bit on the existing schedule, before a later resize.
            boolean previousIme=w!=focused&&w.bufferEdge==0&&w.portraitImeVisible;
            boolean checkIme=(w.imeResize.needsProbe()||previousIme)&&imeResizeTarget(w);
            if(w.portraitChoiceChanged&&!w.portraitImeVisible){
                w.portraitChoiceChanged=false;
                if(updates==null)updates=new ArrayList<>();
                updates.add(w);
            }
            if(checkIme||w==focused||allowPortrait&&(w.portraitCanvas||w.displayProfile.mode!=AppDisplayProfile.Mode.AUTO)){
                if(next==null||w.portraitProbedAt<next.portraitProbedAt)next=w;
            }
        }
        if(updates!=null){
            portraitHint.hide();
            secureWindowBanner.hide();
            imeCompatBanner.hide();
            resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                    presentation.workspaceFullscreen(),false,updates,false);
            if(resizing)return;
        }
        updateSecureWindowBanner();
        if(allowPortrait)updatePortraitHint(primary());
        else portraitHint.hide();
        if(phoneImeTap!=null&&focused!=null&&phoneImeTap.display==focused.display
                &&phoneImeTapCurrent(phoneImeTap,focused)&&canProbeActivity(focused)){
            next=focused;
        }
        if(next==null&&canProbeActivity(focused))next=focused;
        if(next!=null)probePortraitLayout(next);
    }

    private void handleCrossAppHandoff(Bundle report){
        String targetWindowId=report.getString("handoffWindowId");
        AppWindow target=null;
        if(targetWindowId!=null){
            for(AppWindow candidate:windows)if(targetWindowId.equals(candidate.windowId)){target=candidate;break;}
        }
        if(target==null||target.removed||target.closing||!target.ready
                ||target.display!=report.getInt("handoffDisplayId",target.display))return;
        if(report.getBoolean("handoffResumed")){
            long frameAfter=report.getLong("handoffFrameAfterNanos",System.nanoTime());
            railActivity.resumed(target.display);
            if(report.getBoolean("handoffReplaced")){
                // The paused preview belongs to a finished task. Do not enlarge it over
                // the replacement, even when the latter has only submitted one frame.
                target.clearRailFrame();
                target.beginWakeTransition(frameAfter,target.frames,true);
            }else target.awaitRailFrame(frameAfter);
            finishRailWake(target);
            railActivityFailed=false;
            applyFrame();
        }
        lastTouchUpAt=0;
        android.util.Log.i("WorkbenchScene","CROSS_APP_SELECT window="+target.windowId+" display="+target.display);
        select(target);
    }

    private void probePortraitLayout(AppWindow w){
        IWorkbenchService remote=service;
        int display=w.display,revision=w.canvasRevision,width=w.canvasWidth,height=w.canvasHeight;
        int inputGeneration=w.portraitInputGeneration;
        String polledImePackage=ImeCanvasCompat.packageOf(activeDefaultIme);
        int polledImeGeneration=activeImeGeneration;
        w.portraitProbedAt=SystemClock.uptimeMillis();
        portraitProbePending=true;
        PhoneImeTap tap=phoneImeTap;
        long focusTicket=focusGate.revision();
        boolean checkPhoneIme=tap!=null&&phoneImeTapCurrent(tap,w)
                &&(tap.hide?phoneImeVisible():!phoneImeVisible())
                &&SystemClock.uptimeMillis()-tap.uptimeMs>=tap.delay();
        worker.execute(()->{
            Bundle response=null;
            if(checkPhoneIme){
                try{response=remote.liveActivityLayoutForPhoneIme(display,tap.elapsedMs,tap.wallMs,session);}
                catch(RemoteException|RuntimeException|LinkageError unsupported){/* Older helper. */}
            }
            if(response!=null&&response.getBoolean("showPhoneIme")&&!HostImeLayer.allowSoftKeyboard(this))
                response.remove("showPhoneIme");
            try{if(response==null||response.isEmpty())response=remote.liveActivityLayout(display,session);}
            catch(Exception error){response=Bundle.EMPTY;}
            Bundle report=response;
            main.post(()->{
                portraitProbePending=false;
                // A Back action or another tap can supersede this request while the worker runs.
                boolean currentImeTap=checkPhoneIme&&phoneImeTap==tap;
                if(ending||paused||stopped||service!=remote)return;
                if(w==inputTarget()&&w.display==display&&inputGeneration==w.portraitInputGeneration)
                    focusGate.confirm(focusTicket,display,report!=null&&report.getBoolean("inputFocusConfirmed"));
                if(tap!=null&&phoneImeTap==tap){
                    if(!phoneImeTapCurrent(tap,tap.target)||(tap.hide?!phoneImeVisible():phoneImeVisible()))
                        phoneImeTap=null;
                    else if(currentImeTap){
                        phoneImeTap=!tap.hide&&!tap.last&&report!=null&&report.getBoolean("recheckPhoneIme")
                                ?tap.finalCheck():null;
                    }
                }
                if(phoneImeTap!=null){
                    long wait=PhoneImeRecovery.probeRemainingDelayMs(
                            phoneImeTap.uptimeMs,SystemClock.uptimeMillis(),phoneImeTap.delay());
                    main.removeCallbacks(portraitTick);
                    main.postDelayed(portraitTick,wait);
                }
                if(report!=null&&report.getBoolean("handoff")){
                    handleCrossAppHandoff(report);
                    return;
                }
                if(!w.removed&&!w.closing&&w.display==display&&report!=null
                        &&report.containsKey("requestedOrientation")){
                    w.requestedOrientation=report.getInt("requestedOrientation",
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    if(!paused&&!stopped&&w.portraitInputGeneration==inputGeneration&&w.id==slots.primary()){
                        miniProgramDisplay=AppOrientationPolicy.isMiniProgram(w.packageName,
                                report.getString("component"))?display:-1;
                    }
                    syncAppRequestedOrientation();
                }
                if(!w.removed&&!w.closing&&w.display==display){
                    boolean available=report!=null&&report.getBoolean("restorePictureInPicture");
                    if(w.pictureRestoreAvailable!=available){
                        w.pictureRestoreAvailable=available;
                        updateSecureWindowBanner();
                    }
                }
                if(!w.removed&&!w.closing&&w.display==display&&report!=null
                        &&report.containsKey("secureWindowKind")){
                    int secureKind=report.getInt("secureWindowKind",SecureWindowPolicy.KIND_NONE);
                    String secureComponent=report.getString("component");
                    int previousKind=w.secureWindow.kind();
                    w.secureWindow.observe(secureKind,secureComponent);
                    if(previousKind!=w.secureWindow.kind()){
                        if(w.mirror!=null)w.mirror.syncBacking();
                        if(w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE){
                            w.clearFullscreenPreview();
                            discardProtectedFrames(w);
                            w.revokeColdProbe(w.coldHandoff);
                        }
                        if(w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE&&(hyperMode()||openCanvasMode())){
                            if(hyperMode()&&w.railPreview!=null){
                                w.clearRailFrame();
                                syncResizeVeil();
                            }
                            if(hyperQuickNav!=null)hyperQuickNav.protect(w.windowId);
                        }
                        android.util.Log.i("WorkbenchScene","SECURE_WINDOW window="+w.windowId
                                +" display="+display+" kind="+secureKind+" cmp="+secureComponent);
                    }
                    updateSecureWindowBanner();
                }
                if(windows.size()>1&&w==inputTarget()&&lastTouchUpAt>0){
                    long sinceTouch=SystemClock.uptimeMillis()-lastTouchUpAt;
                    // A lazy placeholder cannot own a displaced task. Still recheck a missing or
                    // stale report, IME transitions and protected content on a single real display.
                    if(sinceTouch>=150&&sinceTouch<700&&(hasOtherLiveDisplay(w)||report==null
                            ||!report.getBoolean("success")||w.portraitInputGeneration!=inputGeneration
                            ||w.imeResize.needsProbe()||w.portraitImeVisible||report.getBoolean("imeVisible")
                            ||!report.containsKey("imeVisible")||!report.containsKey("secureWindowKind")
                            ||SecureWindowPolicy.isProtected(w.secureWindow.kind()))){
                        lastTouchUpAt=0;
                        long recheckDelay=phoneImeTap!=null
                                ?PhoneImeRecovery.effectiveProbeDelayMs(
                                        phoneImeTap.uptimeMs,SystemClock.uptimeMillis(),
                                        phoneImeTap.delay(),350L)
                                :350L;
                        main.removeCallbacks(portraitTick);
                        main.postDelayed(portraitTick,recheckDelay);
                    }
                }
                if(currentImeTap&&report!=null&&imeSceneSettled()&&canProbeActivity(w)&&w.display==display
                        &&inputGeneration==w.portraitInputGeneration&&phoneImeTapCurrent(tap,w)){
                    if(!tap.hide&&report.getBoolean("showPhoneIme")&&!phoneImeVisible())recoverTapKeyboard(tap);
                    else if(tap.hide&&report.getBoolean("hidePhoneIme")&&phoneImeVisible())dismissExternalPhoneIme();
                }
                if(!imeSceneSettled()||!canInspectPortrait(w)
                        ||w.display!=display||revision!=w.canvasRevision||width!=w.canvasWidth||height!=w.canvasHeight
                        ||inputGeneration!=w.portraitInputGeneration||polledImeGeneration!=activeImeGeneration)return;
                String component=report==null?null:report.getString("component");
                w.portraitSourceValid=component!=null&&report.getBoolean("success")
                        &&report.getInt("canvasWidth")==width&&report.getInt("canvasHeight")==height
                        &&report.getInt("densityDpi")==w.canvasDensity;
                boolean previousIme=w.portraitImeVisible;
                w.portraitImeKnown=report!=null&&report.containsKey("imeVisible");
                w.imeInsetTop=w.portraitImeKnown?report.getFloat("imeInsetTop",1f):1f;
                if(w.portraitImeKnown||!w.imeResize.needsProbe())
                    w.portraitImeVisible=report!=null&&report.getBoolean("imeVisible");
                boolean imeWidthOverflow=report!=null&&report.getBoolean("imeWidthOverflow");
                if(previousIme!=w.portraitImeVisible){w.syncOutline();refreshPrimaryGrips(w);if(desktopMode())drawDesktopWindows();}
                if(hyperMode()&&w.windowId.equals(hyperSession.focusedWindowId()))updateHandleActions();
                // Only a fresh report can show the banner, never cached visibility after a switch.
                if(ImeCanvasCompat.isCurrentImeProbe(
                        polledImePackage,polledImeGeneration,activeDefaultIme,activeImeGeneration)){
                    if(w.portraitImeVisible&&imeWidthOverflow&&w.bufferEdge==0){
                        recordRuntimeImeWidthOverflow(w,polledImePackage);
                    }
                    if(w==inputTarget())updateImeCompatBanner(w,polledImePackage);
                }
                if(!floatingControlsMode()&&w.portraitSourceValid&&!w.portraitImeVisible){
                    PortraitCompatibility.ActivityLayout layout=new PortraitCompatibility.ActivityLayout(component,
                            report.getBoolean("fixedPortrait"),report.getBoolean("letterboxed"),
                            report.getInt("left"),report.getInt("top"),report.getInt("right"),report.getInt("bottom"));
                    if(w.portraitLayout.observe(layout,width,height))
                        w.portraitChoiceChanged=true;
                }
                // The probe already checked display, generation and gestures. Do not wait another idle interval.
                if(w.imeResize.ready(w.portraitImeKnown,w.portraitImeVisible)&&imeResizeTarget(w)){
                    w.portraitChoiceChanged=false;
                    resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                            presentation.workspaceFullscreen(),false,java.util.Collections.singletonList(w),true);
                }
                if(!floatingControlsMode()&&w==primary())updatePortraitHint(w);
            });
        });
    }

    private void syncAppRequestedOrientation(){
        if(rotationController==null)return;
        AppWindow mainWindow=floatingControlsMode()?null:primary();
        WorkspaceCard card=mainWindow==null?null:slots.card(mainWindow.id);
        boolean singlePrimary=mainWindow!=null&&card!=null&&card.apps.size()==1;
        // Never restore a mini-program lock from a side card. Its top task can change while paused.
        if(miniProgramDisplay>=0&&(!singlePrimary||mainWindow.display!=miniProgramDisplay
                ||mainWindow.failed||mainWindow.closing||externalStageActive()))miniProgramDisplay=-1;
        AppOrientationPolicy.Request request=miniProgramDisplay>=0?AppOrientationPolicy.Request.MINI_PROGRAM_PORTRAIT
                :singlePrimary?AppOrientationPolicy.classify(mainWindow.requestedOrientation):AppOrientationPolicy.Request.NONE;
        rotationController.setAppRequestedOrientation(singlePrimary?mainWindow.id:-1,request);
    }

    private boolean canShowSecureBanner(AppWindow w){
        return w!=null&&w.ready&&w.display>0&&!w.removed&&!w.closing&&!w.activityPaused
                &&!stageSurfaceBlocksInput(w)&&w.secureWindow.shouldShow();
    }

    private int bannerTopInset(StageLayout.Bounds pane){
        return dp(12);
    }

    private boolean canRestorePicture(AppWindow w){
        return w!=null&&w.pictureRestoreAvailable&&!w.pictureRestorePending&&canProbeActivity(w)
                &&imeResizeTarget(w)&&!stageSurfaceBlocksInput(w)&&!SecureWindowPolicy.isProtected(w.secureWindow.kind());
    }

    private void restoreWindowPicture(AppWindow w){
        IWorkbenchService remote=service;
        if(remote==null||ending||paused||stopped||inputTarget()!=w||!canRestorePicture(w))return;
        int display=w.display;
        w.pictureRestorePending=true;
        secureWindowBanner.hide();
        worker.execute(()->{
            boolean restored=false;
            try{restored=remote.restoreLivePictureInPicture(display,w.windowId,session);}
            catch(Exception unavailable){android.util.Log.w("WorkbenchScene","PiP restore unavailable",unavailable);}
            boolean success=restored;
            main.post(()->{
                w.pictureRestorePending=false;
                if(ending||paused||stopped||service!=remote||w.removed||w.closing||w.display!=display)return;
                w.pictureRestoreAvailable=false;
                if(!success)notice("未能还原画中画，可回桌面再进入工作台");
                main.removeCallbacks(portraitTick);
                main.post(portraitTick);
            });
        });
    }

    private void updateSecureWindowBanner(){
        if(secureWindowBanner==null)return;
        if(!imeSceneSettled()||desktop.moving()||spatialMode()&&(board.moving()||spatial.preview())){secureWindowBanner.hide();return;}
        AppWindow candidate=null;
        AppWindow focused=inputTarget();
        if(canShowSecureBanner(focused)){
            candidate=focused;
        }else if(canRestorePicture(focused)){
            StageLayout.Bounds pane=windowTarget(focused,parallelMode()?parallelLayout(true):null,
                    openCanvasMode()?canvasController.layout():null);
            portraitHint.hide();
            if(imeCompatBanner!=null)imeCompatBanner.hide();
            secureWindowBanner.showPictureRestore(pane,bannerTopInset(pane),()->restoreWindowPicture(focused));
            return;
        }else if(parallelMode()){
            for(AppWindow w:windows){
                if(parallelTile(w)>=0&&canShowSecureBanner(w)){candidate=w;break;}
            }
        }else if(desktopMode()){
            // A lower window may be covered. Never overlay its prompt on another app.
            secureWindowBanner.hide();
            return;
        }else if(spatialMode()){
            for(AppWindow w:windows){
                if(spatial.isVisible(w.windowId)&&canShowSecureBanner(w)){candidate=w;break;}
            }
        }else if(hyperMode()){
            for(AppWindow w:windows){
                if(isHyperWindowOnScreen(w.windowId)&&canShowSecureBanner(w)){candidate=w;break;}
            }
        }else if(openCanvasMode()){
            for(AppWindow w:windows){
                if(openCanvasSlot(w)>=0&&!w.parallelHidden&&canShowSecureBanner(w)){candidate=w;break;}
            }
        }else{
            for(AppWindow w:windows){
                if(slots.primaryCard(w.id)&&canShowSecureBanner(w)){candidate=w;break;}
            }
        }
        if(candidate==null){secureWindowBanner.hide();return;}
        StageLayout.Bounds pane=windowTarget(candidate,parallelMode()?parallelLayout(true):null,openCanvasMode()?canvasController.layout():null);
        int topInset=bannerTopInset(pane);
        AppWindow target=candidate;
        portraitHint.hide();
        if(imeCompatBanner!=null)imeCompatBanner.hide();
        secureWindowBanner.show(pane,topInset,target.secureWindow.kind(),
                ()->openOnPhysicalDisplay(target),
                ()->{
                    target.secureWindow.dismiss();
                    secureWindowBanner.hide();
                    if(physicalSupported)notice(getString(R.string.secure_window_dismiss_hint));
                });
    }

    private void updateImeCompatBanner(AppWindow w,String pkg){
        if(imeCompatBanner==null)return;
        if(!imeSceneSettled()||(secureWindowBanner!=null&&secureWindowBanner.getVisibility()==View.VISIBLE)){
            imeCompatBanner.hide();return;
        }
        if(w==null||!canInspectPortrait(w)||!w.portraitImeKnown||w.requestedCanvas!=null){
            imeCompatBanner.hide();return;
        }
        if(!w.portraitImeVisible){
            imeCompatBanner.hide();
            // Reuse the settled, generation-checked IME report. No extra probe on layout or input.
            if(!w.canvasImeHeightClamped||imeHeightNotice.shown()||workspaceMode()!=WorkspaceMode.STAGE
                    ||w!=primary()||externalStageActive()||w.canvasStale||w.imeResize.needsProbe()
                    ||pendingImeCompatResize||savingImeCompatPackages.contains(pkg)||stageSurfaceBlocksInput(w))return;
            WorkspaceCard primaryCard=slots.card(w.id);
            if(primaryCard!=null&&primaryCard.apps.size()==1&&!primaryCard.effectiveFreeform()
                    &&imeHeightNotice.take(currentImeCompat(),target(0),windowTarget(w))){
                Toast.makeText(this,R.string.ime_compat_height_notice,Toast.LENGTH_LONG).show();
            }
            return;
        }
        WorkspaceCard card=slots.card(w.id);
        boolean freeform=card!=null&&card.effectiveFreeform();
        boolean standalone=!floatingControlsMode()&&card!=null&&card.apps.size()==1;
        boolean localIme=!externalStageActive()&&w.bufferEdge==0&&w.plannedBufferEdge==0
                &&!LiveCanvasPolicy.stableCanvasAllowed(android.os.Build.MANUFACTURER,android.os.Build.DEVICE,
                        android.os.Build.VERSION.SDK_INT,w.packageName);
        CanvasSize current=CanvasSize.nativeDisplay(w.canvasWidth,w.canvasHeight,w.canvasDensity);
        if(w.portraitCanvas)current=current.asPortraitCompatibility();
        ImeCanvasCompat.PromptReason reason=ImeCanvasCompat.promptReason(
                activeDefaultIme,imeWidthCompatOverrides,runtimeOverflowImes,
                w.phonePaneBase!=null?w.phonePaneBase:current,w.imeDisplayWidth,w.imeDisplayHeight,w.imeDisplayDensity,
                nativePixelCanvas(w),localIme,freeform,standalone,true);
        if(reason==ImeCanvasCompat.PromptReason.NONE){
            imeCompatBanner.hide();return;
        }
        if(pkg.isEmpty()||savingImeCompatPackages.contains(pkg)){imeCompatBanner.hide();return;}
        StageLayout.Bounds pane=windowTarget(w,parallelMode()?parallelLayout(true):null,openCanvasMode()?canvasController.layout():null);
        int topInset=bannerTopInset(pane);
        boolean clampHeight=ImeCanvasCompat.clampsHeightOnEnable(pkg);
        portraitHint.hide();
        imeBannerDisplay=w.display;
        imeCompatBanner.show(pane,topInset,reason,clampHeight,
                ()->{
                    imeCompatBanner.hide();
                    saveImeWidthCompat(pkg,cn.paperfly.workbench.model.ImeWidthCompatChoice.ALIGN_WIDTH,null);
                },
                ()->{
                    imeCompatBanner.hide();
                    saveImeWidthCompat(pkg,cn.paperfly.workbench.model.ImeWidthCompatChoice.NATIVE_1_1,null);
                });
    }

    private void updatePortraitHint(AppWindow w){
        if(imeCompatBanner.getVisibility()==View.VISIBLE||secureWindowBanner!=null&&secureWindowBanner.getVisibility()==View.VISIBLE){
            portraitHint.hide();return;
        }
        WorkspaceCard card=w==null?null:slots.card(w.id);
        if(!canInspectPortrait(w)||card==null||card.effectiveFreeform()
                ||!w.portraitImeKnown||w.portraitChoiceChanged
                ||savingPortraitChoices.contains(w.packageName)){
            portraitHint.hide();return;
        }
        if(w.portraitImeVisible){
            if(w.imeResize.panelChanged()&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive()
                    &&card.apps.size()==1&&w==inputTarget()){
                portraitHint.show(memberBounds(w,target(0)),windowTarget(w),
                        PortraitLayoutHint.Mode.WAIT_FOR_IME,null,null);
            }else portraitHint.hide();
            return;
        }
        AppDisplayProfile savedProfile=displayProfiles.getOrDefault(w.packageName,AppDisplayProfile.DEFAULT);
        if(w.portraitCanvas){
            StageLayout.Bounds outer=memberBounds(w,target(0)),content=windowTarget(w);
            if(!presentation.workspaceFullscreen()&&!w.portraitFullscreenHintDismissed
                    &&PortraitCompatibility.needsMoreHeight(w.canvasWidth,stageDensityDpi())){
                portraitHint.show(outer,content,PortraitLayoutHint.Mode.SUGGEST_FULLSCREEN,
                        ()->{if(primary()==w&&portraitSceneSettled())setFullscreen(true);},
                        ()->{w.portraitFullscreenHintDismissed=true;portraitHint.hide();});
                return;
            }
            if(!w.expandHintDismissed&&ViewportPlanner.shouldPromptExpandToFill(
                    w.appTier,w.plannedShape,!savedProfile.isDefault(),outer,content)){
                AppDisplayProfile.Mode keepMode=w.plannedShape==ViewportPlanner.Shape.MODERATE_3_4
                        ?AppDisplayProfile.Mode.MODERATE:AppDisplayProfile.Mode.PORTRAIT;
                portraitHint.show(outer,content,PortraitLayoutHint.Mode.SUGGEST_FILL,
                        ()->chooseDisplayModeFromHint(w,AppDisplayProfile.Mode.FILL),
                        ()->{w.expandHintDismissed=true;chooseDisplayModeFromHint(w,keepMode);});
                return;
            }
        }else if(w.portraitSourceValid&&savedProfile.mode==AppDisplayProfile.Mode.AUTO
                &&w.portraitLayout.isNarrowLetterbox(w.canvasWidth,w.canvasHeight,w.canvasDensity)
                &&w.portraitLayout.canAdapt(w.canvasWidth,w.canvasHeight,w.canvasDensity)){
            StageLayout.Bounds pane=windowTarget(w);
            portraitHint.show(pane,w.portraitLayout.content(pane,w.canvasWidth,w.canvasHeight),
                    PortraitLayoutHint.Mode.SUGGEST_PORTRAIT,
                    ()->chooseDisplayModeFromHint(w,AppDisplayProfile.Mode.PORTRAIT),
                    ()->chooseDisplayModeFromHint(w,AppDisplayProfile.Mode.FILL));
            return;
        }
        portraitHint.hide();
    }

    private void chooseDisplayModeFromHint(AppWindow w,AppDisplayProfile.Mode mode){
        if(primary()==w&&portraitSceneSettled()&&canInspectPortrait(w)){
            AppDisplayProfile currentProfile=displayProfiles.getOrDefault(w.packageName,AppDisplayProfile.DEFAULT);
            saveDisplayProfile(w.packageName,currentProfile.withMode(mode));
        }
    }

    private void saveDisplayProfile(String packageName,AppDisplayProfile profile){
        saveDisplayProfile(packageName,profile,null);
    }
    // Preferences remain per package. The spatial menu only resizes the selected live instance.
    private void saveDisplayProfile(String packageName,AppDisplayProfile profile,AppWindow targetWindow){
        if(!savingPortraitChoices.add(packageName))return;
        portraitHint.hide();
        persistence.setDisplayProfile(packageName,profile,library->{
            savingPortraitChoices.remove(packageName);
            if(ending)return;
            portraitChoices=library.portraitChoices;
            displayProfiles=library.displayProfiles;
            AppDisplayProfile committed=displayProfiles.getOrDefault(packageName,AppDisplayProfile.DEFAULT);
            for(AppWindow candidate:windows){
                if(!candidate.removed&&candidate.packageName.equals(packageName)
                        &&(targetWindow==null||candidate==targetWindow&&!candidate.closing)){
                    candidate.displayProfile=committed;
                    candidate.portraitChoice=committed.toPortraitChoice();
                    candidate.portraitChoiceChanged=true;
                    candidate.explicitDensityChange=true;
                    candidate.portraitFullscreenHintDismissed=false;
                    candidate.expandHintDismissed=false;
                    candidate.portraitProbedAt=0;
                }
            }
            if(!paused&&!stopped){main.removeCallbacks(portraitTick);main.post(portraitTick);}
        },message->{
            savingPortraitChoices.remove(packageName);
            if(!ending)Toast.makeText(this,message,Toast.LENGTH_LONG).show();
        });
    }
    private void finishSplitPreview(){
        if(!splitCommitting||resizing||splitDivider.dragging())return;
        for(AppWindow w:windows)if(w.requestedCanvas!=null&&previewing(w))return;
        splitCommitting=false;if(splitPreview!=null){splitPreview=null;arrange(true);}
    }
    private final float[] oneStepCardBounds=new float[4];
    private boolean fillCardBounds(WorkspaceCard card,float[] out){
        float left=Float.POSITIVE_INFINITY,top=Float.POSITIVE_INFINITY,right=Float.NEGATIVE_INFINITY,bottom=Float.NEGATIVE_INFINITY;
        for(AppWindow member:windows){
            if(slots.card(member.id)!=card)continue;
            float x=(float)(member.x.value+member.sweep.value),y=(float)(member.y.value+member.sweepY.value);
            left=Math.min(left,x);top=Math.min(top,y);right=Math.max(right,x+(float)member.width.value);bottom=Math.max(bottom,y+(float)member.height.value);
        }
        if(left>right||top>bottom)return false;
        out[0]=left;out[1]=top;out[2]=right;out[3]=bottom;
        return true;
    }
    private StageLayout.Bounds currentCardBounds(WorkspaceCard card){
        float left=Float.POSITIVE_INFINITY,top=Float.POSITIVE_INFINITY,right=Float.NEGATIVE_INFINITY,bottom=Float.NEGATIVE_INFINITY;
        for(AppWindow member:windows){
            if(slots.card(member.id)!=card)continue;
            float x=(float)(member.x.value+member.sweep.value),y=(float)(member.y.value+member.sweepY.value);
            left=Math.min(left,x);top=Math.min(top,y);right=Math.max(right,x+(float)member.width.value);bottom=Math.max(bottom,y+(float)member.height.value);
        }
        return new StageLayout.Bounds(left,top,right,bottom);
    }
    private List<AppWindow> cardMembers(AppWindow w){
        List<AppWindow> result=new ArrayList<>();WorkspaceCard card=slots.card(w.id);for(AppWindow member:windows)if(slots.card(member.id)==card)result.add(member);return result;
    }
    private List<String> namedSlotIds,slotNames;
    private void syncCardNames(){
        if(namingDefinition!=draft.snapshot()||namingCount!=windows.size()){
            namedSlotIds=null;
            namingDefinition=draft.snapshot();namingCount=windows.size();cardNames.clear();
            for(WorkspaceCard item:namingDefinition.cards){List<String> names=new ArrayList<>();
                for(cn.paperfly.workbench.model.AppTarget app:item.apps)for(AppWindow member:windows)if(member.windowId.equals(app.id))names.add(member.name);
                cardNames.put(item.id,android.text.TextUtils.join(" + ",names));}
        }
    }
    private String cardName(AppWindow w){
        WorkspaceCard card=slots.card(w.id);if(card==null)return w.name;
        syncCardNames();
        return cardNames.getOrDefault(card.id,w.name);
    }
    private boolean hasOtherLiveDisplay(AppWindow focused){
        for(AppWindow other:windows){
            if(other!=focused&&!other.removed&&!other.closing
                    &&(other.display>0||other.requested||other.load!=null))return true;
        }
        return false;
    }
    private void saveState(){
        if(draft!=null&&started){
            List<String> components=new ArrayList<>(windows.size());
            for(int i=0;i<slots.size();i++)for(AppWindow w:windows)if(slots.slotOf(w.id)==i)components.add(w.windowId);
            draft.orderVisible(components);
            if(openCanvasMode()&&!restoring&&!switchingDefinition){
                WorkspaceOptions options=draft.snapshot().options;
                draft.options(options.withOpenCanvas(openCanvas.snapshot(options.openCanvas)));
            }
            queueWorkspaceSave();
        }
        if(sceneDiagnostics!=null)sceneDiagnostics.request();
    }
    private void writeSceneDiagnostics(){
        // Resolve membership at capture time. Windows can disappear while an animation settles.
        int[] windowSlots=new int[windows.size()];
        for(int j=0;j<windowSlots.length;j++)windowSlots[j]=slots.slotOf(windows.get(j).id);
        float[] corners=new float[8];
        ParallelLayout.Preset activePreset=parallelMode()&&scene!=null&&scene.getWidth()>0?parallelLayout(false).preset():null;
        org.json.JSONArray components=new org.json.JSONArray(),stats=new org.json.JSONArray();
        AppWindow inputFocus=inputTarget();
        for(int i=0;i<slots.size();i++)for(int j=0;j<windowSlots.length;j++)if(windowSlots[j]==i){
            AppWindow w=windows.get(j);
            components.put(w.windowId);
            try{stats.put(new org.json.JSONObject().put("name",w.name).put("slot",i).put("display",w.display).put("frames",w.frames)
                    .put("component",w.component).put("windowId",w.windowId).put("logicalWidth",w.canvasWidth).put("logicalHeight",w.canvasHeight).put("bufferEdge",w.bufferEdge).put("cardId",slots.card(w.id).id).put("focused",slots.primary()==w.id).put("x",w.x.value).put("y",w.y.value).put("width",w.width.value)
                    .put("parallelTile",parallelMode()?parallelTile(w):openCanvasMode()?openCanvasSlot(w):-1).put("inputFocused",w==inputFocus)
                    .put("mirrored",w.mirror!=null&&w.mirror.isActive())
                    .put("corners",projectedCorners(w,w.canvasWidth,w.canvasHeight,corners)));}catch(Exception ignored){}
        }
        org.json.JSONObject card=new org.json.JSONObject();try{StageLayout.Bounds b=target(Math.max(1,slots.size()));card.put("x",b.left).put("y",b.top).put("width",addCard.getLayoutParams().width).put("height",addCard.getLayoutParams().height).put("visible",addCard.getVisibility()==View.VISIBLE)
                    .put("corners",projectedCorners(addCard,addCard.getLayoutParams().width,addCard.getLayoutParams().height,corners));}catch(Exception ignored){}
        getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("visible_components",components.toString())
                .putString("live_scene",stats.toString()).putBoolean("canvas_resizing",resizing).putInt("animation_frames",animationFrames)
                .putBoolean("live_fullscreen",presentation.workspaceFullscreen()).putBoolean("live_parallel",parallelMode())
                .putString("live_mode",workspaceMode().name())
                .putBoolean("live_parallel_controls_collapsed",(parallelMode()||hyperMode())&&!presentation.parallelControlsVisible())
                .putBoolean("live_parallel_edge_hidden",parallelMode()&&presentation.parallelEdgeHidden())
                .putInt("parallel_pair_axis",presentation.parallelPairAxis())
                .putFloat("parallel_columns",parallelFraction(activePreset,Axis.COLUMNS)).putFloat("parallel_rows",parallelFraction(activePreset,Axis.ROWS))
                .putFloat("parallel_trailing_rows",parallelFraction(activePreset,Axis.TRAILING_ROWS))
                .putInt("scene_width",scene.getWidth()).putInt("scene_height",scene.getHeight())
                .putString("rail_add",card.toString()).apply();
    }
    private void queueWorkspaceSave(){
        if(draft==null||!started)return;
        WorkspaceDefinition snapshot=draft.snapshot();
        if(snapshot!=lastQueuedDraft){
            SceneLibrary updated=scenes.forDraft(snapshot);
            if(updated!=scenes){scenes=updated;refreshWindowCrops();}
            if(pendingJointParallelCommit){saveCurrentAndParallelLayouts();return;}
            lastQueuedDraft=snapshot;persistence.saveCurrent(snapshot,this::saveFailed);}
    }
    private org.json.JSONArray projectedCorners(View view,int width,int height,float[] points)throws org.json.JSONException{
        points[0]=points[1]=points[3]=points[6]=0;
        points[2]=points[4]=width;
        points[5]=points[7]=height;
        view.getMatrix().mapPoints(points);
        int left=view.getLeft(),top=view.getTop();
        org.json.JSONArray result=new org.json.JSONArray();for(int i=0;i<points.length;i++)result.put(points[i]+(i%2==0?left:top));return result;
    }
    private AppWindow editingSlice;
    private SceneLibrary scenes=SceneLibrary.EMPTY;

    private String cropKey(AppWindow w){
        String identity=w.additionalInstance?w.component+"#"+w.windowId:w.component;
        return scenes.cropKey(identity,w.userId,getResources().getConfiguration().orientation);
    }

    private CropRegion savedCrop(AppWindow w){
        if(oneStepVideo.owns(w.id))return oneStepVideo.region();
        // Keep saved selections intact while other modes show and hit-test the full window.
        return spatialMode()?scenes.crops.get(cropKey(w)):null;
    }

    private void saveCrop(AppWindow w,CropRegion region){
        String key=cropKey(w);
        SceneLibrary before=scenes;
        SceneLibrary next=scenes.crop(key,region);
        scenes=next;
        persistence.updateScenes(value->value.crop(key,region),ignored->{},error->{
            if(scenes==next){
                scenes=before;
                refreshWindowCrops();
                applyFrame();
            }
            saveFailed(error);
        });
    }

    private void showScenePanel(){
        showScenePanel(null,null);
    }
    private void showScenePanel(View anchor,Runnable onBack){
        if(draft==null||ending||switchingDefinition)return;
        new ScenePanel(this,externalStageActive()?null:anchor,this::showWorkbenchDialog,this::recentAppsForPicker,draft.snapshot(),scenes,
                new ScenePanel.Host(){
            public void apply(ScenePreset preset){applyScenePreset(preset);}
            public void save(ScenePreset preset){
                persistence.updateScenes(value->value.add(preset),library->{
                    scenes=library.scenes;
                    if(!ending&&!isDestroyed())notice("已保存「"+preset.name+"」");
                },StageActivity.this::notice);
            }
            public void remove(String id){
                persistence.updateScenes(value->value.remove(id),library->{
                    scenes=library.scenes;
                    if(ending||isDestroyed())return;
                    refreshWindowCrops();
                    applyFrame();
                    notice("已删除场景");
                },StageActivity.this::notice);
            }
        },onBack).display();
    }

    private void applyScenePreset(ScenePreset preset){
        if(ending||paused||switchingDefinition||draft==null)return;
        for(WorkspaceCard card:preset.cards)for(AppTarget app:card.apps)
            if(TaskTerminationPolicy.isProtectedWorkbenchPackage(app.packageName)){
                notice("工作台不能作为场景应用");return;
            }
        WorkspaceDefinition before=draft.snapshot();
        persistence.applyScene(before,preset,library->{
            if(ending||isDestroyed()||switchingDefinition)return;
            if(draft.snapshot()!=before){
                persistence.saveCurrent(draft.snapshot(),this::saveFailed);
                persistence.updateScenes(value->value.withActive(null),ignored->{},this::saveFailed);
                lastQueuedMenuPreferences=null;
                saveMenuPreferences();
                notice("窗口已变化，请重新应用场景");
                return;
            }
            cancelPresentationTouches();
            scrollLink.clear();
            cancelParallelSelection();
            selection.clear();
            scenes=library.scenes;
            draft.replace(library.current);
            lastQueuedDraft=library.current;
            lastQueuedMenuPreferences=library.menuPreferences;
            restoring=true;
            try{
                for(WorkspaceCard card:scenes.active.cards)for(AppTarget app:card.apps)
                    if(byWindowId(app.id)==null)addTarget(app,false,true);
            }finally{restoring=false;}
            switchWorkspaceMode(WorkspaceMode.PARALLEL);
            restoreSceneLayout();
            refreshWindowCrops();
            parallelLayoutChanged=true;
            layoutDirty=true;
            relayout(true);
            arrange(true);
            enqueueDeferredWindows();
            changed();
            focusCurrent();
        },this::notice);
    }

    private void restoreSceneLayout(){
        if(!parallelMode()||scenes.active==null)return;
        ScenePreset plan=scenes.active;
        List<String> chosen=new ArrayList<>();
        for(WorkspaceCard card:plan.cards)chosen.add(card.id);
        if(!parallelTiles.configureScene(slots.activeCardIds(),chosen,plan.kind==ScenePreset.Kind.VIDEO))return;
        adaptiveScene=true;
        presentation.setSceneFraction(Axis.COLUMNS,plan.percent/100f);
        presentation.setSceneFraction(Axis.ROWS,plan.percent/100f);
        presentation.setSceneFraction(Axis.TRAILING_ROWS,.5f);
        parallelFocus=parallelWindowForCard(chosen.get(0));
    }

    private void refreshWindowCrops(){
        for(AppWindow w:windows)if(w!=editingSlice&&!w.removed&&!w.closing)w.setRegion(savedCrop(w));
        if(spatialMode())syncSpatialWindows();
    }
    private void addSliceActions(WorkbenchDialog menu,AppWindow w){
        if(!spatialMode()||w==null||w.removed||w.closing)return;
        menu.row(WorkbenchIcon.Kind.CROP_CAPTURE,w.region==null?"自由拼装":"调整裁切范围",
                "框选 "+w.name+" 的局部画面",false,false,()->editSlice(w));
        if(w.region!=null)menu.row(WorkbenchIcon.Kind.COLLAPSE,"还原完整窗口",null,false,false,()->restoreSlice(w));
    }
    private void restoreSlice(AppWindow w){
        if(!spatialMode()||ending||switchingDefinition||w.removed||w.closing)return;
        saveCrop(w,null);
        refreshWindowCrops();
        applyFrame();
    }
    private boolean sliceReady(AppWindow w){
        return !ending&&!switchingDefinition&&!paused&&!stopped&&service!=null&&w.display>0
                &&w.ready&&w.frames>0&&!w.removed&&!w.closing&&!w.activityPaused&&!railNeedsResume(w)
                &&w.activeSurface!=null&&!stageSurfaceBlocksInput(w)&&w.requestedCanvas==null
                &&w.inputResize==null&&!w.desktopRebinding&&w.fullscreenPreview==null&&w.resizeVeilUpdate==null
                &&w.secureWindow.kind()==SecureWindowPolicy.KIND_NONE;
    }
    private void editSlice(AppWindow w){
        boolean video=oneStepVideo.owns(w.id);
        if((!spatialMode()&&!video)||activeDialog!=null||editingSlice!=null||ending||switchingDefinition)return;
        if(!sliceReady(w)){
            notice(w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE
                    ?"受保护画面不支持裁切":"请先让该窗口在前台显示，再调整裁切范围");
            return;
        }
        int display=w.display,width=w.canvasWidth,height=w.canvasHeight;
        SurfaceTexture source=w.activeSurface;
        IWorkbenchService remote=service;
        CropRegion original=w.region;
        editingSlice=w;
        if(scrollLink.contains(w))scrollLink.clear();
        w.cancelTouch();
        w.setRegion(null);
        w.deactivateMirror();
        SliceEditor editor=new SliceEditor(this,scene,new SliceEditor.Host(){
            public boolean valid(){
                return (video?oneStepVideo.owns(w.id):spatialMode())&&editingSlice==w&&sliceReady(w)&&w.display==display&&w.activeSurface==source
                        &&w.canvasWidth==width&&w.canvasHeight==height&&service==remote;
            }
            public void present(float x,float y,float shownWidth,float shownHeight){
                w.syncContentCrop(false,0f,0f);
                w.syncClipBounds(false,0,0,0,0);
                w.pose.applyBounds(w,x,y,shownWidth,shownHeight,width,height);
                w.setAlpha(1f);
                w.setTranslationZ(dp(500));
                w.setClipToOutline(false);
            }
            public void finish(boolean confirmed,CropRegion selection){
                if(editingSlice!=w)return;
                editingSlice=null;
                w.setClipToOutline(true);
                if(ending||switchingDefinition)return;
                if(confirmed&&video&&oneStepVideo.owns(w.id)){
                    oneStepVideo.frame(selection,width,height);
                    refreshWindowCrops();
                    reflowOneStepVideo();
                    return;
                }
                if(confirmed&&!video&&spatialMode())saveCrop(w,selection);
                refreshWindowCrops();
                applyFrame();
            }
        },width,height,original,source,icons,video);
        showWorkbenchDialog(editor);
        worker.execute(()->{
            try{
                int[] layers=remote.liveSliceBounds(display,w.windowId,session);
                main.post(()->editor.setLayerBounds(layers));
            }catch(RemoteException|RuntimeException unsupported){
                // Older helpers permit manual framing without enabling readback.
                main.post(()->editor.setLayerBounds(null));
            }
        });
    }
    boolean forwardDialogMouse(MotionEvent event,boolean generic){
        return externalStageActive()&&externalPresenter.forwardDialogMouse(event,generic);
    }
    android.view.PointerIcon dialogMouseIcon(MotionEvent event){
        return externalStageActive()?externalPresenter.companionPointerIcon(event):null;
    }
    private void showWorkbenchDialog(android.app.Dialog dialog){
        showWorkbenchDialog(dialog,false);
    }
    private void showWorkbenchDialog(android.app.Dialog dialog,boolean preferLocalPhone){
        cancelTapRecovery();
        desktopMouse.exit();
        if(externalAppPicker()!=null)appPanel.dismiss();
        if(splitDivider!=null)splitDivider.cancel();
        portraitHint.hide();
        secureWindowBanner.hide();
        imeCompatBanner.hide();
        dismissDockInteraction();
        if(dialog instanceof WorkbenchDialog){
            if(externalStageActive()&&!preferLocalPhone)((WorkbenchDialog)dialog).preferHostSurface(backdropHost);
            else ((WorkbenchDialog)dialog).preferHostSurface();
        }
        dialogNavGeneration++;
        if(floatingHub!=null&&floatingHub.isExpanded())floatingHub.collapse();
        if(dialog!=stageMenuDialog&&presentation.floatingControlsVisible())setFloatingControlsVisible(false);
        activeDialog=dialog;syncParallelEdgeGesture();
        if(externalPresenter!=null)externalPresenter.syncDragPriority();
        dialog.setOnDismissListener(d->{
            if(activeDialog==dialog)activeDialog=null;
            if(spatialWindowMenu==dialog)spatialWindowMenu=null;
            if(desktopWindowMenu==dialog)desktopWindowMenu=null;
            if(desktopTrayPopup!=null&&desktopTrayPopup.dialog==dialog){
                desktopTrayPopup=null;
                if(desktopController!=null)desktopController.setTrayPopupOpen(false);
                syncDesktopTrayMonitors();
            }
            if(notificationSettings!=null&&notificationSettings.dialog==dialog)notificationSettings=null;
            if(stageMenuDialog==dialog){
                stageMenuDialog=null;
                setParallelControlsVisible(false);
                if(dialog instanceof WorkbenchDialog)StageMenu.cancelActiveSliderPreview((WorkbenchDialog)dialog);
                cancelStylePreview();
            }
            if(memoryDialog==dialog){memoryDialog=null;memoryRows=null;powerRows=null;}
            if(!memoryPolicy().active())main.removeCallbacks(memoryTick);
            if(!powerMonitoringActive())stopPowerSampling();
            scheduleDesktopTrayMemory();
            recoverAfterDialog();
        });dialog.show();backGesture.watchDialog(dialog);focusPicker();updateDockHold();
    }
