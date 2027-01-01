    private void manageWorkspaces(){manageWorkspaces(null,null,null);}
    private void manageWorkspaces(View anchor,Runnable onBack,String backLabel){
        if(draft==null)return;saveState();
        new WorkspaceManager(this,externalStageActive()?null:anchor,draft.snapshot(),this::showWorkbenchDialog,this::applyDefinition,onBack,backLabel).display();
    }
    private void applyWorkspaceBackground(){
        background.apply(this,backdropHost,style,windowPreferences.enabled(Option.LIGHTEN_WALLPAPER));
    }
    private void editStyle(){
        editStyle(null,null,"主菜单");
    }
    private void editStyle(View anchor,Runnable onBack){
        editStyle(anchor,onBack,"主菜单");
    }
    private void editStyle(View anchor,Runnable onBack,String backLabel){
        if(draft==null)return;
        String imePackage=ImeCanvasCompat.packageOf(activeDefaultIme);
        WorkspaceStylePanel.ImeCompatUi imeCompat=imePackage.isEmpty()?null:new WorkspaceStylePanel.ImeCompatUi(
                imePackage,
                imeDisplayLabel(imePackage),
                imeWidthCompatOverrides.getOrDefault(imePackage,cn.paperfly.workbench.model.ImeWidthCompatChoice.AUTO),
                autoImeCompat(),
                (choice,applyStyleAfterSave,onComplete)->saveImeWidthCompat(imePackage,choice,applyStyleAfterSave,onComplete));
        WorkspaceStylePanel.show(this,anchor,style,workspaceMode(),imeCompat,this::showWorkbenchDialog,
                this::applyAppearance,()->chooseBackground(()->editStyle(anchor,onBack,backLabel)),onBack,backLabel,
                windowPreferences.enabled(Option.LIGHTEN_WALLPAPER),lighter->{
                    updateWindowPreferences(windowPreferences.with(Option.LIGHTEN_WALLPAPER,lighter));
                    applyWorkspaceBackground();
                });
    }
    private void applyAppearance(WorkspaceStyle value,boolean parallel){
        applyAppearance(value,WorkspaceMode.fromParallelFlag(parallel));
    }
    private void applyAppearance(WorkspaceStyle value,WorkspaceMode mode){
        applyAppearance(value,mode,false);
    }
    private void applyAppearance(WorkspaceStyle value,WorkspaceMode mode,boolean awaitOutputLayout){
        cancelCornerDrag();
        WorkspaceMode previous=workspaceMode();
        boolean wasImmersive=presentation.immersive();
        // The outgoing mode still owns the visible mirror until its texture is drawn.
        if((previous==WorkspaceMode.OPEN_CANVAS||previous==WorkspaceMode.PARALLEL)&&mode!=previous)
            deactivateAllDisplayMirrors();
        if(previous!=mode)returningFromTiles=previous==WorkspaceMode.PARALLEL&&mode==WorkspaceMode.STAGE;
        StageChromePolicy.GlobalControl previousControl=globalControl();
        float hubCenter=previousControl.hasFloatingHub()&&floatingHub!=null&&floatingHub.isShown()
                ?floatingHub.getY()+floatingHub.getHeight()*0.5f:Float.NaN;
        if(previous!=mode)desktopMouse.exit();
        boolean modeChanged=presentation.setWorkspaceMode(mode);
        boolean oneStepChanged=modeChanged&&(previous==WorkspaceMode.ONE_STEP||oneStepMode());
        if(modeChanged){
            layoutDirty=true;
            if(activeModeController!=null)activeModeController.onExit();
            activeModeController=modeControllers.get(workspaceMode());
            if(activeModeController!=null)activeModeController.onEnter();
            syncDesktopTrayMonitors();
            if(oneStepChanged)normalScene.invalidate();
            if(wasImmersive!=presentation.immersive())configureFullscreenWindow();
            else if(oneStepChanged){
                backdropHost.setPresentation(presentation.immersive(),oneStepMode());
                syncSystemBars();
            }
            saveMenuPreferences();
            parallelLayoutChanged=true;
            if(splitDivider!=null)splitDivider.cancel();
            splitCommitting=false;splitPreview=null;
            onWorkspaceModeChanged(previous,workspaceMode());
            if(externalPresenter!=null)externalPresenter.updateWorkspaceMode(workspaceMode());
            // A remounted scene still has its previous screen's dimensions. Its layout
            // and metrics callbacks will apply the new mode at the destination size.
            liveReflow=!awaitOutputLayout;
        }
        if(value!=style)applyStyle(value);
        // A changed scene will relayout with its new dimensions. Do not resize live apps twice.
        else if(modeChanged&&!awaitOutputLayout&&(!oneStepChanged||!backdropHost.isMarginLayoutPending()))relayout(true);
        if(modeChanged&&floatingHub!=null
                &&StageChromePolicy.handOffAutoCapsule(previousControl,globalControl(),floatingHubConfig)){
            // The embedded bar was open. Carry its pose only in the view, preserving saved free-edge coordinates.
            floatingHub.applyConfig(floatingHubConfig.withPosition(style.railRight,
                    FloatingHubConfig.TOP_CORNER_VERTICAL_FRACTION));
            floatingHub.showExpandedFromStageBar();
            positionPowerOverlay();
        }else if(modeChanged&&!Float.isNaN(hubCenter)
                &&StageChromePolicy.keepHubCenter(previousControl,globalControl())){
            if(floatingHub.isExpanded()&&linksCapsuleToFloatingDock())setFloatingControlsVisible(true);
            floatingHub.restoreCenterAfterModeSwitch(hubCenter);
            positionPowerOverlay();
        }
        if(!openCanvasMode())presentedOpenCanvas=null;
    }
    private void setRailHidden(boolean hidden){
        if(ending||style.railHidden==hidden)return;
        applyStyle(style.withRailHidden(hidden));
    }
    private boolean isPortraitSceneNow(){
        if(scene!=null&&scene.getWidth()>0&&scene.getHeight()>0){
            return scene.getHeight()>scene.getWidth();
        }
        android.graphics.Rect bounds=stageBounds();
        return bounds.height()>bounds.width();
    }
    private void previewStyle(WorkspaceStyle value){
        if(ending||draft==null||value==null)return;
        styleResizeFillPending=false;
        if(!stylePreviewing){
            styleBeforePreview=style;
            stylePreviewing=true;
            deactivateAllDisplayMirrors();
        }
        style=value;
        if(cornerGrips!=null&&cornerGrips.tracking()){
            // Only the bounds change during this drag. Avoid the full arrange pass
            // (orientation, gesture exclusions, system chrome) on every MOVE.
            clampRail();
            for(AppWindow w:windows){
                StageLayout.Bounds to=windowTarget(w);
                w.x.snap(to.left);w.y.snap(to.top);w.width.snap(to.width());w.height.snap(to.height());
                w.tilt.snap(slots.primaryCard(w.id)||slots.card(w.id).effectiveFreeform()?0:sideTilt());
            }
            applyFrame();
            updateStageControls();
            return;
        }
        arrange(false);
        updateSplitDivider();
        updateStageControls();
    }
    private void commitStylePreview(WorkspaceStyle value){
        if(ending||draft==null||value==null)return;
        WorkspaceStyle previous=stylePreviewing&&styleBeforePreview!=null?styleBeforePreview:style;
        stylePreviewing=false;
        styleBeforePreview=null;
        style=previous;
        styleResizeFillPending=true;
        applyStyle(value);
        if(!canvasSettling())styleResizeFillPending=false;
    }
    private void cancelStylePreview(){
        styleResizeFillPending=false;
        if(!stylePreviewing)return;
        WorkspaceStyle restore=styleBeforePreview;
        stylePreviewing=false;
        styleBeforePreview=null;
        if(ending||draft==null||restore==null)return;
        style=restore;
        arrange(false);
        updateSplitDivider();
        updateStageControls();
        syncDisplayMirrors();
    }
    private void applyStyle(WorkspaceStyle value){
        if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
        stylePreviewing=false;
        styleBeforePreview=null;
        boolean railVisibilityChanged=style.railHidden!=value.railHidden;
        boolean newlyHidden=!style.railHidden&&value.railHidden;
        if(value.railHidden&&presentation.stageEnlarged())presentation.setStageEnlarged(false);
        if(railVisibilityChanged)cancelPresentationTouches();
        style=value;draft.style(value);applyWorkspaceBackground();layoutDirty=true;
        applyingStyleLayout=true;
        try{relayout(true);}finally{applyingStyleLayout=false;}
        saveState();
        if(newlyHidden&&!floatingControlsMode())notice("已隐藏侧栏，轻点侧边细长条打开菜单");
    }
    private void chooseBackground(Runnable onReturn){
        backgroundPickReturn=onReturn;
        externalPicker=true;imagePicking=true;Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{startActivityForResult(intent,501);}catch(Exception e){backgroundPickReturn=null;externalPicker=false;imagePicking=false;Toast.makeText(this,"无法打开图片选择器",Toast.LENGTH_LONG).show();}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=501)return;externalPicker=false;imagePicking=false;
        Runnable returnAction=backgroundPickReturn;
        backgroundPickReturn=null;
        if(result==RESULT_OK&&data!=null&&data.getData()!=null){
            try{getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                applyStyle(style.withBackground(style.backgroundStart,style.backgroundMiddle,style.backgroundEnd,data.getData().toString(),false));}
            catch(Exception e){Toast.makeText(this,"未能保存图片访问权限，请重新选择",Toast.LENGTH_LONG).show();}
        }
        focusCurrent();
        if(returnAction!=null&&!ending&&!switchingDefinition){
            int navGen=dialogNavGeneration;
            main.post(()->{
                if(!ending&&!switchingDefinition&&!paused&&!stopped&&activeDialog==null&&navGen==dialogNavGeneration){
                    returnAction.run();
                }
            });
        }
    }
    private void applyDefinition(WorkspaceDefinition definition){
        cancelCornerDrag();
        if(ending||switchingDefinition)return;
        uriCommandGeneration++;uriRecents.cancel();
        backgroundPickReturn=null;
        if(sceneDiagnostics!=null)sceneDiagnostics.flush();
        hyperResize.cancel();
        scrollLink.clear();
        TransferRelayHub.invalidate(transferController);
        cancelOneStepReplacement();
        if(transferController!=null)transferController.endSession();
        selection.clear();
        emphasis=null;
        presentation.setStageEnlarged(false);
        cancelImeRebind();
        retryLocalImeOnResume=false;
        switchingDefinition=true;
        if(externalPresenter!=null)externalPresenter.onSessionReset();
        clearNotifications();
        board.cancel();
        desktopController.cancel();
        syncKeepScreenOn();
        for(AppWindow w:windows)w.cancelTouch();
        syncTouchLayer();
        railActivity.invalidate();railActivityFailed=false;stopAnimation();loads.clear(android.os.SystemClock.uptimeMillis());main.removeCallbacks(loadTick);clearRailSplitPreview();trackingRail=false;railMenuHolding=false;railOffset=0;
        dismissDockInteraction();
        parallelSelection=null;parallelInsertPreviewSlot=-1;
        keyboard.release(service,session);
        parallelFocus=null;
        cancelHyperDrag();
        hyperSession.clear();
        if(resizeVeil!=null)resizeVeil.clearImmediate();
        if(desktopController!=null)desktopController.clearVeilsImmediate();
        if(openCanvasFocus!=null){keyboard.release(service,session);openCanvasFocus=null;}
        cancelOpenCanvasPeek();
        if(openCanvasOverlay!=null)openCanvasOverlay.hide();
        if(activeDialog!=null)activeDialog.dismiss();
        IWorkbenchService remote=service;
        worker.execute(()->{
            boolean closeSucceeded=remote==null;
            String result=null;
            if(remote!=null){
                try{
                    result=remote.closeLiveStage(session);
                    closeSucceeded=PlatformCapabilities.isLegacyCloseComplete(result,false);
                }
                catch(android.os.RemoteException disconnected){closeSucceeded=true;}
                catch(Exception ignored){}
            }
            boolean completed=closeSucceeded;
            boolean pinned=LiveStageCleanup.PINNED_TASK_BLOCKED.equals(result);
            LiveStageCleanup.SessionOwnership ownership=completed?null:verifySessionOwnership(remote);
            main.post(()->{
                if(ending||isDestroyed()){switchingDefinition=false;return;}
                railActivity.finishDefinitionSwitch(completed);
                if(!completed){
                    switchingDefinition=false;
                    LiveStageCleanup.SessionOwnership effective=remote!=service
                            ?LiveStageCleanup.SessionOwnership.sessionEnded()
                            :ownership;
                    recoverAfterFailedClose(effective);
                    if(!paused&&!stopped)resumeStageUi(false);else syncTouchLayer();
                    if(!paused&&!stopped)Toast.makeText(this,pinned?LiveStageCleanup.PINNED_TASK_BLOCKED:
                            "无法安全交还当前工作台，请重试",Toast.LENGTH_LONG).show();
                    return;
                }
                stageReclaimPending=false;stageReclaimRunning=false;stageSurfaceResumePending=false;stageSurfacesParked=false;
                pendingAppLockWindowId=null;
                stageSurfaceFailures.clear();stageSurfaceGeneration++;
                if(oneStepVideo.active())clearOneStepVideo();
                presentation.clearPrimaryCanvasRequest();
                spatial.reset();
                desktopController.reset();
                parallelTiles.clear();
                // A failed handback resumes the existing session with its committed layout.
                openCanvas.clear();
                cancelHyperDrag();
                hyperSession.clear();
                if(resizeVeil!=null)resizeVeil.clearImmediate();
                for(AppWindow w:windows){railActivity.forget(w.display);w.activityPaused=false;w.clearRailFrame();w.cancelTouch();w.removed=true;scene.removeView(w);scene.removeView(w.badge);scene.removeView(w.chrome);if(w.hyperDots!=null)scene.removeView(w.hyperDots);}windows.clear();canvasBudget.clear();
                scenes=scenes.withActive(null);
                draft=new WorkspaceDraft(definition);slots.bind(draft);pendingJointParallelCommit=false;adaptiveScene=false;lastQueuedDraft=definition;persistence.saveCurrent(definition,this::saveFailed);style=definition.style;applyWorkspaceBackground();
                initial=draft.targets();started=false;layoutDirty=true;relayout();connect();
                switchingDefinition=false;
                if(!paused&&!stopped)resumeStageUi(false);else syncTouchLayer();
            });
        });
    }
    private void editGroup(){
        AppWindow current=primary();if(current==null){pickApp();return;}
        if(oneStepVideo.owns(current.id)){notice("请先取消视频置顶再分屏");return;}
        WorkspaceCard card=slots.card(current.id);List<SplitCardPanel.Item> choices=new ArrayList<>();
        for(AppWindow w:windows)if(!slots.primaryCard(w.id)&&!oneStepVideo.owns(w.id)&&slots.representative(w.id)==w.id)
            choices.add(new SplitCardPanel.Item(w.id,cardName(w)));
        showWorkbenchDialog(SplitCardPanel.create(this,card,cardName(current),choices,
                ()->{slots.splitPrimary();splitGroupChanged(card);},id->{AppWindow w=byId(id);if(w!=null)resumeRailCard(w,()->{slots.mergeIntoPrimary(id);groupChanged();},null);},
                (ratio,axis)->{slots.splitOptions(ratio,axis);groupChanged();}));
    }
    private void groupChanged(){
        if(oneStepVideo.active()){
            WorkspaceCard pinned=slots.card(oneStepVideo.window());
            if(pinned==null||pinned.apps.size()!=1)clearOneStepVideo();
        }
        emphasis=null;
        AppWindow w=primary();WorkspaceCard card=w==null?null:slots.card(w.id);
        if(splitCommitting&&(!sameSplitPreview(card)||!splitPreview.weights.equals(card.weights))){
            splitCommitting=false;splitPreview=null;
        }
        boolean tiledSplit=workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive()&&!splitCommitting
                &&(separatingSplit!=null||card!=null&&card.apps.size()>1&&!card.effectiveFreeform());
        stageSplitTransition=tiledSplit;
        try{
            railActivity.invalidate();railActivityFailed=false;layoutDirty=true;relayout(true);arrange(true);ensurePrimaryCardLoading();focusCurrent();changed();finishSplitPreview();
        }finally{stageSplitTransition=false;}
    }

    private void splitGroupChanged(WorkspaceCard original){
        // Keep detached side panes reflowing to standalone dimensions (B098) while the
        // remaining primary pane expands smoothly behind a proportional preview.
        separatingSplit=workspaceMode()==WorkspaceMode.STAGE&&!original.effectiveFreeform()?original:null;
        try{
            groupChanged();
        }finally{separatingSplit=null;}
    }
    private void detachFromGroup(AppWindow w){
        WorkspaceCard card=slots.card(w.id);
        if(card==null||card.apps.size()<2)return;
        if(workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(w.id)&&!card.effectiveFreeform())
            detachSplitMember(card,w);
        else if(slots.detach(w.id))groupChanged();
    }
    private void detachSplitMember(WorkspaceCard original,AppWindow w){
        if(!currentSplitPane(original,w)||slots.card(w.id)!=original)return;
        // Retire the mirrors at their old positions before moving this pane to
        // the rail and resizing its siblings. A later rail tap supersedes this move.
        if(w.mirror!=null&&w.mirror.isActive()){
            StageSelection.Request move=selection.beginHandoff(w.id,null,-1);
            for(AppWindow peer:windows){
                if(peer!=w&&slots.card(peer.id)==original&&peer.mirror!=null&&peer.mirror.isActive())
                    peer.mirror.handOffToTexture();
            }
            w.mirror.beforeMove(()->{
                if(selection.finishHandoff(move))finishSplitDetach(original,w);
            });
        }else finishSplitDetach(original,w);
    }
    private void finishSplitDetach(WorkspaceCard original,AppWindow w){
        if(!currentSplitPane(original,w)||slots.card(w.id)!=original||!slots.detach(w.id))return;
        splitPreview=null;splitCommitting=false;emphasis=null;
        railOffset=0;
        splitGroupChanged(original);
    }
    private void changeSplitEmphasis(String id,WorkspaceCard shown,boolean restore){
        if(ending||switchingDefinition||floatingControlsMode()||resizing||paused)return;
        AppWindow member=byWindowId(id);
        if(member==null||member.removed||member.closing||!slots.primaryCard(member.id))return;
        WorkspaceCard current=slots.card(member.id);
        if(!shown.id.equals(current.id)||!shown.apps.equals(current.apps)||current.effectiveFreeform())return;
        if(restore){
            if(emphasis==null||!emphasis.applies(current))return;
            emphasis=null;
        }else{
            int index=memberIndex(member,current);
            StageLayout.SplitArea split=primarySplitArea(current);
            float availSpan=Math.max(1f,(split.horizontal()?split.bounds().width():split.bounds().height())
                    -split.gap()*(current.apps.size()-1));
            float crossSpan=Math.max(1f,split.horizontal()?split.bounds().height():split.bounds().width());
            int effectiveMaxEdge=splitCardPeerMaxEdge(current,member.windowId);
            float minPeerPx=SplitEmphasis.preferredMinPeerPx(
                    availSpan,crossSpan,current.apps.size(),stageDensity(),effectiveMaxEdge);
            if(!member.ready||!SplitEmphasis.canEnlarge(current,index,availSpan,minPeerPx)){
                notice("当前窗口暂时无法放大");return;
            }
            emphasis=new SplitEmphasis(current,index,availSpan,minPeerPx);
            notice("轻点分隔条可回到原布局");
        }
        keyboard.release(service,session);
        slots.select(member.id);
        applyTemporaryLayout(!restore);
        changed();
    }

    private boolean refitSplitEmphasis(){
        if(emphasis==null||workspaceMode()!=WorkspaceMode.STAGE)return false;
        AppWindow main=primary();
        WorkspaceCard current=main==null?null:slots.card(main.id);
        if(current==null||!emphasis.applies(current))return false;
        StageLayout.SplitArea split=primarySplitArea(current);
        float availSpan=Math.max(1f,(split.horizontal()?split.bounds().width():split.bounds().height())
                -split.gap()*(current.apps.size()-1));
        float crossSpan=Math.max(1f,split.horizontal()?split.bounds().height():split.bounds().width());
        String targetWindowId=emphasis.targetIndex>=0&&emphasis.targetIndex<current.apps.size()
                ?current.apps.get(emphasis.targetIndex).id:main.windowId;
        int effectiveMaxEdge=splitCardPeerMaxEdge(current,targetWindowId);
        float minPeerPx=SplitEmphasis.preferredMinPeerPx(
                availSpan,crossSpan,current.apps.size(),stageDensity(),effectiveMaxEdge);
        SplitEmphasis next=emphasis.refit(availSpan,minPeerPx);
        if(next==emphasis)return false;
        emphasis=next;
        return true;
    }

    private int splitCardPeerMaxEdge(WorkspaceCard card,String enlargedWindowId){
        int externalLimit=externalStageActive()?externalPresenter.canvasLimit():0;
        int limit=CanvasSize.renderEdgeLimit(externalLimit,0);
        for(AppTarget target:card.apps){
            if(target.id.equals(enlargedWindowId))continue;
            AppWindow peer=byWindowId(target.id);
            if(peer==null)continue;
            int peerLimit=nativePixelCanvas(peer)
                    ?CanvasSize.renderEdgeLimit(externalLimit,peer.bufferEdge>0?peer.bufferEdge:peer.plannedBufferEdge)
                    :1920;
            limit=Math.min(limit,peerLimit);
        }
        return limit;
    }

    private void swapSplitPair(WorkspaceCard shown,int boundary){
        if(ending||paused||stopped||switchingDefinition||resizing||floatingControlsMode()
                ||boundary<0||boundary+1>=shown.apps.size())return;
        WorkspaceCard current=slots.card(slots.primary());
        if(current==null||presentedSplit(current)!=shown||current.effectiveFreeform())return;
        AppWindow first=byWindowId(shown.apps.get(boundary).id),second=byWindowId(shown.apps.get(boundary+1).id);
        if(first==null||second==null||first.removed||second.removed||first.closing||second.closing)return;
        if(!slots.swapPrimarySplitMembers(boundary,boundary+1))return;
        if(emphasis!=null||splitCommitting){groupChanged();return;}
        // Keep the spring alive across the fullscreen relayout posted by changed().
        liveReflow=true;
        arrange(true);focusCurrent();changed();
    }
    private boolean currentSplitPane(WorkspaceCard shown,AppWindow member){
        if(ending||paused||stopped||switchingDefinition||resizing||workspaceMode()!=WorkspaceMode.STAGE
                ||member==null||member.removed||member.closing||!slots.primaryCard(member.id))return false;
        WorkspaceCard current=presentedSplit(slots.card(member.id));
        return current!=null&&!current.effectiveFreeform()&&current.apps.size()>1
                &&current.id.equals(shown.id)&&current.apps.equals(shown.apps);
    }
    private void showSplitPaneMenu(WorkspaceCard shown,String windowId,View anchor){
        AppWindow member=byWindowId(windowId);
        if(activeDialog!=null||!currentSplitPane(shown,member))return;
        WorkspaceCard card=slots.card(member.id);
        boolean directed=slots.directedTarget(member.id)==member.id;
        // A different split card can still be enlarged in the rail.
        SplitEmphasis atOpen=emphasis;
        boolean restore=atOpen!=null&&atOpen.applies(card);
        WindowActionSpec spec=WindowActionSpec.stageSplit(directed,restore);
        showWorkbenchDialog(WindowActionMenu.create(this,anchor,member.name,member.badge.icon.getDrawable(),spec,null,
                new WindowActionMenu.Callbacks(){
            public void toggleDirectedSwitch(){
                if(!currentSplitPane(card,member)||slots.card(member.id)!=card||!slots.toggleDirectedSwitch(member.id))return;
                updateSplitDivider();
                notice(slots.directedTarget(member.id)<0?"已恢复整组切换":"定向切换已开启，点侧栏单应用只替换此窗");
            }
            public void toggleEnlarge(){
                if(currentSplitPane(card,member)&&emphasis==atOpen)
                    changeSplitEmphasis(restore?atOpen.returnFocus:windowId,card,restore);
            }
            public void detachPane(){
                detachSplitMember(card,member);
            }
            public void closeWindow(){
                if(currentSplitPane(card,member))remove(member);
            }
        }));
    }
    private void splitWindowActions(WorkspaceCard card,int boundary,boolean horizontal,View anchor){
        AppWindow current=primary();
        if(ending||paused||resizing||activeDialog!=null||current==null||presentedSplit(slots.card(current.id))!=card
                ||boundary<0||boundary+1>=card.apps.size())return;
        AppWindow first=byWindowId(card.apps.get(boundary).id);
        AppWindow second=byWindowId(card.apps.get(boundary+1).id);
        if(first==null||second==null||first.removed||second.removed||first.closing||second.closing)return;
        boolean isEnlarged=emphasis!=null&&emphasis.applies(slots.card(current.id));
        boolean canScroll=scrollNeighbors(first,second);
        DividerActionSpec spec=DividerActionSpec.build(workspaceMode(),horizontal,true,
                canScroll,scrollLink.mode(first,second),false,true,
                dockShown&&presentation.showsDock()&&!railHidden()&&!oneStepMode()&&!isEnlarged,isEnlarged);
        DividerActionMenu.Pane p1=new DividerActionMenu.Pane(first.name,first.badge.icon.getDrawable(),
                ()->changeSplitEmphasis(first.windowId,card,false),
                ()->{if(!ending&&!first.removed)remove(first);});
        DividerActionMenu.Pane p2=new DividerActionMenu.Pane(second.name,second.badge.icon.getDrawable(),
                ()->changeSplitEmphasis(second.windowId,card,false),
                ()->{if(!ending&&!second.removed)remove(second);});
        showWorkbenchDialog(DividerActionMenu.create(this,anchor,p1,p2,spec,new DividerActionMenu.Callbacks(){
            @Override public void swap(){
                swapSplitPair(card,boundary);
            }
            @Override public void toggleSync(PairSync action){toggleScrollPair(first,second,action);}
            @Override public void secondaryAction(){editGroup();}
            @Override public void restoreLayout(){
                if(emphasis!=null&&emphasis.applies(slots.card(current.id))){
                    changeSplitEmphasis(emphasis.returnFocus,card,true);
                }
            }
        }));
    }

    private void showParallelDividerMenu(Axis axis,float sceneX,float sceneY,View anchor){
        if(ending||paused||resizing||!parallelMode()||parallelTiles.enlarged()||activeDialog!=null)return;
        ParallelLayout current=parallelLayout(false);
        if(current==null)return;
        int[] pair=current.adjacentTilesAt(axis,sceneX,sceneY);
        List<String> ids=parallelTiles.visibleCardIds();
        if(pair==null||pair[0]>=ids.size()||pair[1]>=ids.size())return;
        String idA=ids.get(pair[0]),idB=ids.get(pair[1]);
        AppWindow wA=parallelWindowForCard(idA),wB=parallelWindowForCard(idB);
        if(wA==null||wB==null)return;
        boolean canSwap=!parallelTiles.pinned(idA)&&!parallelTiles.pinned(idB);
        boolean canScroll=scrollNeighbors(wA,wB);
        boolean isEqualSplit=Math.abs(ParallelLayout.defaultFraction(current.preset(),axis)-0.5f)<0.01f;
        DividerActionSpec spec=DividerActionSpec.build(WorkspaceMode.PARALLEL,axis.isColumn(),canSwap,
                canScroll,scrollLink.mode(wA,wB),true,isEqualSplit,false,false,false);
        DividerActionMenu.Pane pA=new DividerActionMenu.Pane(cardName(wA),wA.badge.icon.getDrawable(),
                null,()->closeParallelCard(idA));
        DividerActionMenu.Pane pB=new DividerActionMenu.Pane(cardName(wB),wB.badge.icon.getDrawable(),
                null,()->closeParallelCard(idB));
        showWorkbenchDialog(DividerActionMenu.create(this,anchor,pA,pB,spec,new DividerActionMenu.Callbacks(){
            @Override public void swap(){
                if(parallelMode()&&parallelTiles.place(idA,idB)){liveReflow=true;layoutDirty=true;relayout(true);}
            }
            @Override public void toggleSync(PairSync action){toggleScrollPair(wA,wB,action);}
            @Override public void secondaryAction(){
                if(!resizing&&canResizeParallel()){
                    ParallelLayout cur=parallelLayout(false);
                    resetParallelAxis(cur.preset(),axis);
                }
            }
        }));
    }

    private void showHyperDividerMenu(AppWindow a,AppWindow b,View anchor){
        if(ending||paused||activeDialog!=null||!hyperMode()||a==null||b==null)return;
        boolean canScroll=scrollNeighbors(a,b);
        DividerActionSpec spec=DividerActionSpec.build(WorkspaceMode.WORKBENCH_WINDOWS,!hyperSession.vertical(),true,
                canScroll,scrollLink.mode(a,b),true,true,false,false,false);
        DividerActionMenu.Pane pA=new DividerActionMenu.Pane(a.name,a.badge.icon.getDrawable(),
                null,()->{if(!ending&&!a.removed)remove(a);});
        DividerActionMenu.Pane pB=new DividerActionMenu.Pane(b.name,b.badge.icon.getDrawable(),
                null,()->{if(!ending&&!b.removed)remove(b);});
        showWorkbenchDialog(DividerActionMenu.create(this,anchor,pA,pB,spec,new DividerActionMenu.Callbacks(){
            @Override public void swap(){
                if(hyperSession.moveWindow(a.windowId,1)){
                    arrange(true);enqueueDeferredWindows();focusCurrent();syncRailActivity();
                }
            }
            @Override public void toggleSync(PairSync action){toggleScrollPair(a,b,action);}
            @Override public void secondaryAction(){
                if(hyperSession.equalizePair(a.windowId,b.windowId)){
                    liveReflow=true;
                    arrange(true);
                    resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),
                            true,false,false,Arrays.asList(a,b));
                    enqueueDeferredWindows();focusCurrent();syncRailActivity();
                }
            }
        }));
    }

    private void showOpenCanvasDividerMenu(int dividerIndex,View anchor){
        if(ending||paused||activeDialog!=null||!openCanvasMode())return;
        OpenCanvasLayout cur=canvasController.layout();
        if(dividerIndex<0||dividerIndex>=cur.dividerCount())return;
        OpenCanvasLayout.DividerSpec dSpec=cur.divider(dividerIndex);
        String idA=openCanvas.cardAtSlot(dSpec.firstSlot),idB=openCanvas.cardAtSlot(dSpec.secondSlot);
        if(idA==null||idB==null)return;
        AppWindow wA=parallelWindowForCard(idA),wB=parallelWindowForCard(idB);
        if(wA==null||wB==null)return;
        boolean canScroll=scrollNeighbors(wA,wB);
        boolean canReset=openCanvas.isPairMode()&&openCanvas.expandedCount()==0;
        DividerActionSpec spec=DividerActionSpec.build(WorkspaceMode.OPEN_CANVAS,dSpec.verticalBar,true,
                canScroll,scrollLink.mode(wA,wB),canReset,false,false,false);
        DividerActionMenu.Pane pA=new DividerActionMenu.Pane(cardName(wA),wA.badge.icon.getDrawable(),
                null,()->closeParallelCard(idA));
        DividerActionMenu.Pane pB=new DividerActionMenu.Pane(cardName(wB),wB.badge.icon.getDrawable(),
                null,()->closeParallelCard(idB));
        showWorkbenchDialog(DividerActionMenu.create(this,anchor,pA,pB,spec,new DividerActionMenu.Callbacks(){
            @Override public void swap(){
                if(openCanvas.swapSlots(dSpec.firstSlot,dSpec.secondSlot)){
                    liveReflow=true;layoutDirty=true;relayout(true);
                }
            }
            @Override public void toggleSync(PairSync action){toggleScrollPair(wA,wB,action);}
            @Override public void secondaryAction(){
                if(openCanvas.setSplitRatio(OpenCanvasSession.SplitRatio.EQUAL)){
                    liveReflow=true;layoutDirty=true;relayout(true);
                }
            }
        }));
    }

    private void tapHyperDivider(String first,String second,float x){
        if(!hyperMode()||ending||paused||switchingDefinition||activeDialog!=null||hyperSession.enlarged())return;
        HyperRibbonSession.LayoutSnapshot strip=ribbon.layout(false);
        if(!strip.isOnScreen(first)||!strip.isOnScreen(second))return;
        String peek=strip.dividerPeekTarget(first,second,x);
        if(peek!=null)revealHyperPeek(peek);
        else showHyperDividerMenu(byWindowId(first),byWindowId(second),hyperDividers);
    }
    private void revealHyperPeek(String id){
        if(!hyperMode()||ending||paused||switchingDefinition||activeDialog!=null||hyperSession.enlarged())return;
        AppWindow target=byWindowId(id);
        if(target==null||target.closing)return;
        selection.clear();
        select(target);
    }
    private void endHyperScrub(boolean commit){
        if(floatingHub!=null)floatingHub.finishScrubFromHost();
        if(hyperQuickNav!=null)hyperQuickNav.hide();
        if(ribbon!=null)ribbon.onScrubEnd(commit);
    }
    private HyperQuickNavOverlay.WindowSource hyperQuickNavSource(String id){
        AppWindow w=byWindowId(id);
        if(w==null||w.removed||w.closing)return null;
        boolean protectedContent=SecureWindowPolicy.isProtected(w.secureWindow.kind());
        int capturedW=w.canvasWidth,capturedH=w.canvasHeight;
        SurfaceTexture st=!protectedContent&&w.ready&&w.activeSurface!=null&&capturedW>0&&capturedH>0
                ?w.activeSurface:null;
        return new HyperQuickNavOverlay.WindowSource(
                w.name,
                w.badge.icon.getDrawable(),
                protectedContent||w.railPreview==null||!w.railPreview.hasImage()?null:w.railPreview,
                st,
                capturedW,
                capturedH,
                protectedContent,
                ()->!ending&&!w.removed&&!w.closing&&!SecureWindowPolicy.isProtected(w.secureWindow.kind())
                        &&(st==null||(w.activeSurface==st&&w.canvasWidth==capturedW&&w.canvasHeight==capturedH)));
    }
    private void toggleScrollPair(AppWindow a,AppWindow b,PairSync action){
        if(action==PairSync.TAP&&Build.VERSION.SDK_INT<Build.VERSION_CODES.R){
            notice("同步点击需要 Android 11 或更高版本以识别软键盘");
            return;
        }
        if(a==null||b==null)return;
        if(!scrollNeighbors(a,b)){
            notice(a.userId!=b.userId?"不同用户的窗口不能同步":"请先让两个独立窗口完整显示");
            return;
        }
        IWorkbenchService remote=service;
        scrollLink.toggle(a,b,action,()->StageScrollLink.supportsLink(remote,session,action),
                ()->remote!=null&&service==remote&&!ending&&!paused&&!stopped&&!switchingDefinition
                &&!dockDragging&&!resizing&&!animating&&scrollNeighbors(a,b)
                &&scrollReady(a)&&scrollReady(b));
    }

    private AppWindow otherTile(String cardId,List<String> pair){
        return parallelWindowForCard(pair.get(0).equals(cardId)?pair.get(1):pair.get(0));
    }

    private boolean scrollReady(AppWindow w){
        return w.display>0&&w.ready&&w.available&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)
                &&w.inputResize==null&&!w.desktopRebinding&&w.fullscreenPreview==null&&w.resizeVeilUpdate==null;
    }

    private boolean scrollNeighbors(AppWindow a,AppWindow b){
        if(a==null||b==null||a==b||a.userId!=b.userId||a.removed||b.removed||a.closing||b.closing)return false;
        if(a.region!=null||b.region!=null)return false;
        WorkspaceCard first=slots.card(a.id),second=slots.card(b.id);
        if(first==null||second==null)return false;
        if(hyperMode()){
            HyperRibbonSession.LayoutSnapshot strip=ribbon.layout(false);
            return strip.isOnScreen(a.windowId)&&strip.isOnScreen(b.windowId)
                    &&!strip.isPartiallyOffScreen(a.windowId)&&!strip.isPartiallyOffScreen(b.windowId)
                    &&Math.abs(strip.order.indexOf(a.windowId)-strip.order.indexOf(b.windowId))==1;
        }
        if(!floatingControlsMode())return first==second&&slots.primaryCard(a.id)&&!first.effectiveFreeform()
                &&Math.abs(memberIndex(a,first)-memberIndex(b,first))==1;
        if(first==second||first.apps.size()!=1||second.apps.size()!=1)return false;
        if(parallelMode())return parallelTiles.size()==2&&parallelTiles.indexOf(first.id)>=0&&parallelTiles.indexOf(second.id)>=0;
        return openCanvasMode()&&openCanvas.isPairMode()&&!openCanvas.isOverview()&&openCanvas.expandedCount()==0
                &&openCanvasSlot(a)>=0&&openCanvasSlot(b)>=0;
    }

    private void validateScrollPair(){
        AppWindow a=scrollLink.first(),b=scrollLink.second();
        if(a==null)return;
        if(!scrollNeighbors(a,b))scrollLink.clear();
        else updateScrollIndicators();
    }

    private void updateScrollIndicators(){
        AppWindow a=scrollLink.first(),b=scrollLink.second();
        int split=-1,strip=-1;
        if(a!=null&&!floatingControlsMode()){
            WorkspaceCard card=slots.card(a.id);
            split=Math.min(memberIndex(a,card),memberIndex(b,card));
        }
        if(a!=null&&hyperMode()){
            List<String> order=ribbon.layout(false).order;
            strip=Math.min(order.indexOf(a.windowId),order.indexOf(b.windowId));
        }
        splitDivider.setLinkedBoundary(split);
        parallelDividers.setLinked(a!=null&&parallelMode());
        hyperDividers.setLinkedIndex(strip);
        openCanvasOverlay.setScrollLinked(a!=null&&openCanvasMode());
    }

    // The scene moves between displays, but views built with the Activity keep the phone
    // density. Measure dock tiles with the same density as the reserved stage inset.
    private void installDock(int externalDpi){
        if(dock!=null&&dockExternalDensityDpi==externalDpi&&chromeDensityDpi==stageDensityDpi())return;
        int index=-1;
        if(dock!=null){
            dismissDockInteraction();
            dock.animate().cancel();
            index=scene.indexOfChild(dock);
            scene.removeView(dock);
        }
        dockExternalDensityDpi=externalDpi;
        android.content.Context context=this;
        if(externalDpi>0){
            Configuration override=new Configuration();
            override.densityDpi=externalDpi;
            context=createConfigurationContext(override);
        }
        dock=new StageDock(context,
                ()->showModePicker(dock.parallelModeAnchor()),this::windowMenu,
                ()->{
                    if(hyperMode())showHyperArrangeMenu(dock.parallelLayoutAnchor());
                    else if(desktopMode())showDesktopSettings();
                    else if(spatialMode())showSpatialSettings();
                    else if(openCanvasMode())showOpenCanvasLayoutPicker(dock.parallelLayoutAnchor());
                    else showParallelLayoutPicker(dock.parallelLayoutAnchor());
                });
        dock.setPressChanged(this::updateDockHold);
        dock.setBeforeDrag(dockPopover::dismiss);
        dock.setDragListener(new StageDock.DragListener(){
            @Override public boolean allowDiagonalDrag(){return hyperMode();}
            @Override public boolean onStart(StageDock.Item item,View anchor,float rawX,float rawY){return beginDockDrag(item,anchor,rawX,rawY);}
            @Override public void onMove(float rawX,float rawY){moveDockDrag(rawX,rawY);}
            @Override public void onEnd(float rawX,float rawY,boolean commit){endDockDrag(rawX,rawY,commit);}
        });
        FrameLayout.LayoutParams dockParams=new FrameLayout.LayoutParams(-2,dock.heightPx(),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        dockParams.bottomMargin=dp(StageLayout.DOCK_INSET_DP)-dockParams.height;
        dockParams.leftMargin=dockParams.rightMargin=dp(24);
        dock.setVisibility(View.INVISIBLE);
        scene.addView(dock,index,dockParams);dock.setTranslationZ(dp(65));
        if(index>=0&&floatingHub!=null){
            int hubIndex=scene.indexOfChild(floatingHub);
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)floatingHub.getLayoutParams();
            scene.removeView(floatingHub);
            floatingHub=floatingHub.forDisplay(context);
            floatingHub.setTranslationZ(dp(60));
            scene.addView(floatingHub,hubIndex,params);
        }
    }
    private void refreshDock(){
        if(dock==null||draft==null)return;
        validateScrollPair();
        syncPersistentDockInsets();
        WorkspaceOptions options=draft.snapshot().options;
        boolean floating=floatingControlsMode();
        boolean persistent=persistentDockActive();
        boolean floatingOverlay=floatingDockActive();
        boolean showDock=persistent||floatingOverlay;
        dockShown=showDock;
        if(!stageChromeReady()){
            dock.setVisibility(View.INVISIBLE);
            dock.setChromeInteractive(false);
            updateStageControls();
            return;
        }
        boolean taskbarVisible=desktopMode()&&desktopController.syncTaskbar();
        boolean taskMenu=DesktopTaskbar.isTaskAnchor(dockPopover.anchor());
        if(taskMenu?!taskbarVisible:!showDock)dismissDockInteraction(dockDragging);
        updateDockHold();
        dock.showParallelActions(false,false,false);
        if(showDock||desktopMode()){
            List<StageDock.Item> items=new ArrayList<>();
            List<DockModel.Window> running=new ArrayList<>();for(AppWindow w:windows)running.add(new DockModel.Window(w.id,w.component,w.userId));
            List<String> recent=recentAppsForPicker();
            recent.removeIf(component->dockCatalog.get(component,this::refreshDock).unavailable);
            for(DockModel.Entry entry:DockModel.entries(options,running,recent)){
                if(entry.fixed!=null&&entry.fixed.isFolder()){
                    List<StageDock.Item> children=new ArrayList<>();
                    for(DockModel.Entry member:entry.children)children.add(dockAppItem(member));
                    items.add(new StageDock.Item(entry.fixed.id,entry.fixed.name,children));
                }else items.add(dockAppItem(entry));
            }
            if(floating)items.sort((a,b)->{
                if(a.slot>0!=b.slot>0)return a.slot>0?-1:1;
                return a.slot>0&&b.slot>0?Integer.compare(a.slot,b.slot):0;
            });
            if(desktopMode())desktopController.shortcuts(items,id->{
                AppWindow w=byId(id);
                return w==null?null:w.windowId;
            });
            if(showDock){
                dock.render(items,(item,anchor)->{
                    if(!item.isFolder()&&presentation.floatingControlsVisible())setFloatingControlsVisible(false);
                    selectDockItem(item,anchor);
                },this::showDockActions,this::pickApp);
                if(dockPopover.isShowing()){
                    for(StageDock.Item item:items)if(item.isFolder())dockPopover.refreshFolder(item);
                }
            }
        }
        if(floating){
            dock.setTranslationX(0f);
            dock.setRevealed(showDock);
            dock.setChromeInteractive(showDock);
        }else renderFullscreenChrome();
        updateStageControls();
    }

    private StageDock.Item dockAppItem(DockModel.Entry entry){
        AppWindow w=byId(entry.id);
        DockCatalog.Asset asset=w==null?dockCatalog.get(entry.component,this::refreshDock):null;
        AppWindow focus=floatingControlsMode()?inputTarget():null;
        int tile=w==null?-1:parallelMode()?parallelTile(w):openCanvasMode()?openCanvasSlot(w):-1;
        int members=tile<0?0:slots.card(w.id).apps.size();
        boolean selected=floatingControlsMode()?(w!=null&&w==focus):(w!=null&&slots.primary()==w.id);
        return new StageDock.Item(entry.key,entry.id,entry.component,w==null?asset.name:w.name,
                w==null?asset.icon:w.badge.icon.getDrawable(),selected,entry.section,
                w==null?!asset.unavailable:w.available,tile+1,members);
    }
    private String dockAppLabel(String component){return dockCatalog.get(component,this::refreshDock).name;}
    private List<String> recentAppsForPicker(){
        List<String> recent=new ArrayList<>();
        if(draft!=null)recent.addAll(draft.snapshot().options.recentApps);
        recent.addAll(recentDockApps);
        return recent;
    }
    private void updateDockHold(){
    }
    private void dismissDockInteraction(){
        dismissDockInteraction(true);
    }
    private void dismissDockInteraction(boolean clearDragOverlay){
        if(dock!=null)dock.cancelPress();
        if(dockPopover!=null)dockPopover.dismiss();
        if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
        railMenuHolding=false;
        dockDragging=false;
        activeDockDragItem=null;
        dockSplitDrop=null;
        cancelHyperDrop();
        if(dock!=null)dock.setDragHidden(false);
        if(clearDragOverlay&&dockDragOverlay!=null)dockDragOverlay.clearImmediate();
        updateDockHold();
    }
    private void pinApp(String component,boolean pinned){try{updateOptions(draft.snapshot().options.pin(component,pinned));}catch(IllegalArgumentException error){notice("最多固定 "+WorkspaceOptions.MAX_DOCK_APPS+" 个应用");}}
    private boolean pinnedInDock(String component){
        DockEntry entry=draft.snapshot().options.dockLocation(component);
        return entry!=null&&!entry.isFolder();
    }
    private void launcherActions(String component){WorkbenchDialog dialog=new WorkbenchDialog(this,dockCatalog.get(component,()->{}).name,"Dock 应用",320);
        dialog.row(WorkbenchIcon.Kind.APPS,"打开应用",null,false,false,()->addApp(component));boolean pinned=pinnedInDock(component);
        dialog.row(WorkbenchIcon.Kind.COLLECTION,pinned?"取消固定":"固定到 Dock",null,false,false,()->pinApp(component,!pinned));showWorkbenchDialog(dialog);
    }
    private void loadDockRecents(){
        if(ending||service==null)return;
        dockRecents.load(apps->{
            if(ending)return;
            recentDockApps.clear();
            for(String app:apps)if(!new AppTarget(app).packageName.equals(getPackageName()))recentDockApps.add(app);
            refreshDock();
            if(activeDialog instanceof AppPanel)((AppPanel)activeDialog).refreshRecents();
        },message->{});
    }
    private void updateOptions(WorkspaceOptions options){
        if(ending||draft==null||options==draft.snapshot().options)return;
        StageLayout currentLayout=layout();
        boolean prevDockCanvas=reservesDockCanvas(currentLayout);
        boolean prevPersistent=persistentDockActive();
        draft.options(options);
        boolean nextPersistent=persistentDockActive();
        if(nextPersistent)presentation.setFloatingControlsVisible(false);
        syncPersistentDockInsets();
        refreshDock();
        syncFloatingHubAndDockBounds();
        syncSideSecondaryAction();
        if(prevPersistent!=nextPersistent||(!floatingControlsMode()&&prevDockCanvas!=reservesDockCanvas(currentLayout))){
            layoutDirty=true;
            relayout(true);
        }
        queueWorkspaceSave();
    }
    private void dockSettings(){
        dockSettings(null,null);
    }
    private void dockSettings(View anchor,Runnable onBack){
        dockSettings(anchor,onBack,"全部设置");
    }
    private void dockSettings(View anchor,Runnable onBack,String backLabel){
        StageChromePolicy.GlobalControl ctrl=globalControl();
        boolean hasEdgeBar=ctrl.hasFloatingHub()
                &&floatingHubConfig!=null&&floatingHubConfig.idleStyle==FloatingHubConfig.IdleStyle.EDGE_BAR;
        boolean translucent=ctrl.hasFloatingHub()
                &&floatingHubConfig!=null&&floatingHubConfig.idleStyle==FloatingHubConfig.IdleStyle.TRANSLUCENT_CAPSULE;
        new DockPreferencesPanel(this,()->draft.snapshot().options,this::updateOptions,
                this::showWorkbenchDialog,this::dockAppLabel,dockFolders,hasEdgeBar,translucent,
                anchor,onBack,backLabel).display();
    }
    private boolean canShowDockPopover(View anchor){
        return !ending&&!paused&&draft!=null&&isDockVisibleNow()
                &&anchor!=null&&anchor.isAttachedToWindow()&&(activeDialog==null||!activeDialog.isShowing());
    }
    private void selectDockItem(StageDock.Item item,View anchor){
        if(!item.isFolder()){
            activateDockApp(item);
            return;
        }
        if(!canShowDockPopover(anchor))return;
        if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
        if(!dockPopover.isShowing())keyboard.release(service,session);
        dockPopover.showFolder(anchor,item,member->{
            dockPopover.dismiss();
            if(presentation.floatingControlsVisible())setFloatingControlsVisible(false);
            activateDockApp(member);
        },(member,child)->showDockActions(member,anchor));
        updateDockHold();
    }
    private void activateDockApp(StageDock.Item item){
        if(ending||!item.available)return;
        if(item.id>=0){
            AppWindow w=byId(item.id);
            WorkspaceCard card=dockCard(w);
            if(card!=null&&w.available){
                if(parallelMode()&&parallelTiles.indexOf(card.id)<0)restoreParallelGrid();
                if(parallelMode()&&!parallelTiles.hasPins()&&parallelTiles.needsReplacementTarget(card.id))
                    chooseParallelSlot(cardName(w),target->selectFromPicker(w,target));
                else if(openCanvasMode()&&openCanvas.needsReplacementTarget(card.id))showOpenCanvasSlotPicker(w,null);
                else selectTappedWindow(w,()->arrange(true),-1);
            }
        }else addApp(item.component);
    }
    private void showDockMenu(View anchor,String name,Drawable icon,List<DockPopover.Action> actions){
        if(!canShowDockPopover(anchor))return;
        presentDockMenu(anchor,name,icon,actions);
    }
    private void presentDockMenu(View anchor,String name,Drawable icon,List<DockPopover.Action> actions){
        if(railRadialMenu!=null)railRadialMenu.dismissImmediate();
        portraitHint.hide();
        secureWindowBanner.hide();
        imeCompatBanner.hide();
        if(!dockPopover.isShowing())keyboard.release(service,session);
        dockPopover.showMenu(anchor,name,icon,actions);
        updateDockHold();
    }
    private void showDockActions(StageDock.Item item,View anchor){
        if(!canShowDockPopover(anchor))return;
        List<DockPopover.Action> actions=new ArrayList<>();
        if(item.isFolder()){
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.APPS,"编辑文件夹应用",false,()->dockFolders.edit(item.folderId,()->{})));
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.RENAME,"重命名",false,()->dockFolders.rename(item.folderId,()->{})));
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.REMOVE,"解散文件夹",false,
                    ()->updateOptions(draft.snapshot().options.dissolveDockFolder(item.folderId))));
        }else{
            WorkspaceCard card=dockCard(byId(item.id));
            if(item.running&&card==null)return;
            DockEntry location=draft.snapshot().options.dockLocation(item.component);
            boolean inFolder=location!=null&&location.isFolder();
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.FOLDER,inFolder?"移入其他文件夹":"移入文件夹",false,false,
                    ()->chooseDockFolder(item,anchor)));
            String fixed=location==null?"固定到 Dock":inFolder?"移回 Dock 固定区":"取消固定";
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.CHECK,fixed,false,()->editDockPin(item.component)));
            if(item.component!=null&&!WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,item.component))
                actions.add(new DockPopover.Action(WorkbenchIcon.Kind.APPEARANCE,getString(R.string.window_adapt_title),false,false,
                        ()->showDockDisplayProfileMenu(item,anchor)));
            if(card!=null){
                AppWindow dockWindow=byId(item.id);
                if(spatialMode()&&dockWindow!=null&&dockWindow.ready&&!dockWindow.activityPaused){
                    actions.add(new DockPopover.Action(WorkbenchIcon.Kind.CROP_CAPTURE,
                            dockWindow.region==null?"自由拼装":"调整裁切范围",false,()->withDockWindow(item.id,this::editSlice)));
                    if(dockWindow.region!=null)actions.add(new DockPopover.Action(WorkbenchIcon.Kind.COLLAPSE,
                            "还原完整窗口",false,()->withDockWindow(item.id,this::restoreSlice)));
                }
                if(!parallelMode()&&!spatialMode()&&!desktopMode()&&PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT)&&dockWindow!=null&&!slots.primaryCard(dockWindow.id)){
                    boolean active=railActivity.isCardKeptActive(card.id);
                    boolean globalKeep=railActivity.keepActive();
                    WorkbenchIcon.Kind activeIcon=WorkbenchIcon.Kind.LIVE;
                    String activeLabel=active?(globalKeep?"单独暂停此卡":"取消保持活跃"):(globalKeep?"恢复此卡活跃":"保持此卡活跃");
                    actions.add(new DockPopover.Action(activeIcon,activeLabel,false,
                            ()->withDockWindow(item.id,this::toggleRailCardActive)));
                }
                if(PlatformCapabilities.supportsWindowTransactions(android.os.Build.VERSION.SDK_INT)&&dockWindow!=null&&dockWindow.display>0&&dockWindow.ready&&!dockWindow.removed&&!dockWindow.closing)
                    actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PHYSICAL_SCREEN,getString(R.string.dock_open_on_physical),false,
                            ()->withDockWindow(item.id,this::openOnPhysicalDisplay)));
                actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PLUS,"新建此应用窗口",false,
                        ()->withDockWindow(item.id,this::newInstance)));
                if(card.apps.size()>1)actions.add(new DockPopover.Action(WorkbenchIcon.Kind.SPLIT,"移出分屏组",false,
                        ()->withDockWindow(item.id,this::detachFromGroup)));
                actions.add(new DockPopover.Action(WorkbenchIcon.Kind.CLOSE,"关闭此窗口",true,
                        ()->withDockWindow(item.id,this::remove)));
            }
        }
        Drawable icon=item.isFolder()?new WorkbenchIcon(WorkbenchIcon.Kind.FOLDER,WorkbenchUi.MUTED):item.icon;
        showDockMenu(anchor,item.name,icon,actions);
    }
    private void showDockDisplayProfileMenu(StageDock.Item item,View anchor){
        ComponentName parsed=ComponentName.unflattenFromString(item.component);
        if(parsed==null)return;
        String packageName=parsed.getPackageName();
        AppWindow window=byId(item.id);
        AppDisplayProfile profile=window!=null?window.displayProfile
                :displayProfiles.getOrDefault(packageName,AppDisplayProfile.DEFAULT);
        List<DockPopover.Action> actions=new ArrayList<>();
        for(WindowActionMenu.AspectOption option:WindowActionMenu.AspectOption.values()){
            WorkbenchIcon.Kind icon=option.selected(profile.mode)?WorkbenchIcon.Kind.CHECK:WorkbenchIcon.Kind.APPEARANCE;
            actions.add(new DockPopover.Action(icon,getString(option.titleRes),
                    ()->saveDisplayProfile(packageName,profile.withMode(option.mode))));
        }
        actions.add(new DockPopover.Action(WorkbenchIcon.Kind.APPEARANCE,
                getString(R.string.window_scale_entry,scaleLabel(profile.scale)),false,false,
                ()->showDockScaleChoices(item,anchor,packageName)));
        showDockMenu(anchor,getString(R.string.window_adapt_title),item.icon,actions);
    }
    private void showDockScaleChoices(StageDock.Item item,View anchor,String packageName){
        AppWindow window=byId(item.id);
        AppDisplayProfile profile=window!=null?window.displayProfile
                :displayProfiles.getOrDefault(packageName,AppDisplayProfile.DEFAULT);
        showDockMenu(anchor,getString(R.string.window_scale_title),item.icon,List.of(
                scaleAction(packageName,profile,AppDisplayProfile.Scale.COMPACT,R.string.window_scale_compact),
                scaleAction(packageName,profile,AppDisplayProfile.Scale.STANDARD,R.string.window_scale_standard),
                scaleAction(packageName,profile,AppDisplayProfile.Scale.LARGE,R.string.window_scale_large)));
    }
    private DockPopover.Action scaleAction(String packageName,AppDisplayProfile current,
            AppDisplayProfile.Scale scale,int labelRes){
        boolean selected=current.scale==scale;
        return new DockPopover.Action(selected?WorkbenchIcon.Kind.CHECK:WorkbenchIcon.Kind.APPEARANCE,
                getString(labelRes),()->saveDisplayProfile(packageName,current.withScale(scale)));
    }
    private String scaleLabel(AppDisplayProfile.Scale scale){
        if(scale==AppDisplayProfile.Scale.COMPACT)return getString(R.string.window_scale_compact);
        if(scale==AppDisplayProfile.Scale.LARGE)return getString(R.string.window_scale_large);
        return getString(R.string.window_scale_standard);
    }
    private WorkspaceCard dockCard(AppWindow window){
        return window==null||window.closing||window.removed?null:slots.card(window.id);
    }
    private void withDockWindow(int id,java.util.function.Consumer<AppWindow> action){
        AppWindow w=byId(id);
        if(!ending&&dockCard(w)!=null)action.accept(w);
    }
    private void chooseDockFolder(StageDock.Item item,View anchor){
        WorkspaceOptions options=draft.snapshot().options;
        DockEntry location=options.dockLocation(item.component);
        List<DockPopover.Action> actions=new ArrayList<>();
        for(DockEntry entry:options.dockEntries)if(entry.isFolder()&&entry!=location){
            actions.add(new DockPopover.Action(WorkbenchIcon.Kind.FOLDER,entry.name,false,()->{
                try{updateOptions(draft.snapshot().options.moveToDockFolder(entry.id,item.component));}
                catch(IllegalArgumentException error){dockPinLimit();}
            }));
        }
        actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PLUS,"新建文件夹",false,
                ()->dockFolders.create(item.component,()->{})));
        showDockMenu(anchor,"移入文件夹",new WorkbenchIcon(WorkbenchIcon.Kind.FOLDER,WorkbenchUi.MUTED),actions);
    }
    private void editDockPin(String component){
        WorkspaceOptions options=draft.snapshot().options;
        DockEntry location=options.dockLocation(component);
        try{
            updateOptions(location!=null&&location.isFolder()?options.removeFromDockFolder(location.id,component)
                    :options.pin(component,location==null));
        }catch(IllegalArgumentException error){dockPinLimit();}
    }
    private void dockPinLimit(){notice("最多固定 "+WorkspaceOptions.MAX_DOCK_APPS+" 个应用");}

    private void beginHyperDrop(boolean adding){
        cancelHyperDrag();
        hyperDrop.begin(hyperSession,ribbon.layout(false),stageDensity(),
                presentation.workspaceFullscreen(),adding);
        if(hyperDrop.arming())syncResizeVeil();
    }
    private void previewHyperDrop(float x,float y){
        if(hyperDrop.move(ribbon.layout(false),x,y)){
            syncResizeVeil();
            arrange(true);
        }
        dockDragOverlay.setDropTarget(hyperDrop.target(),hyperDrop.label());
    }
    private void cancelHyperDrop(){
        boolean restoringPreview=hyperDrop.clear();
        if(!hyperMode()||ending)return;
        if(restoringPreview)arrange(!paused);
        else syncResizeVeil();
    }
    private boolean commitHyperDrop(int id,String component,float x,float y){
        if(ending||paused||switchingDefinition)return false;
        AppWindow existing=byId(id);
        if(id>=0?(dockCard(existing)==null||!existing.available)
                :dockCatalog.get(component,this::refreshDock).unavailable)return false;
        boolean preview=hyperDrop.previewing()||hyperDrop.arming();
        int index=hyperDrop.finish(ribbon.layout(false),x,y);
        if(index<0){
            if(preview)arrange(true);
            return false;
        }
        setFloatingControlsVisible(false);
        if(dockDragOverlay.getVisibility()!=View.GONE)dockDragOverlay.clearImmediate();
        if(id<0){
            int previousSize=hyperSession.size();
            addApp(component,0,null,index);
            if(preview&&hyperSession.size()==previousSize)arrange(true);
        }else select(existing,()->arrange(true));
        return true;
    }
    private boolean beginDockDrag(StageDock.Item item,View anchor,float rawX,float rawY){
        if(ending||paused||item==null||item.isFolder()||!item.available||scene.getWidth()==0)return false;
        if(parallelMode()&&parallelTiles.enlarged()){notice("请先回到原布局");return false;}
        if(!isDockVisibleNow())return false;
        for(AppWindow w:windows)w.cancelTouch();
        dockDragging=true;
        activeDockDragItem=item;
        dockSplitDrop=planSplitDrop(null);
        if(hyperMode())beginHyperDrop(item.id<0);
        updateDockHold();
        scene.getLocationOnScreen(controlLocation);
        float sceneX=rawX-controlLocation[0],sceneY=rawY-controlLocation[1];
        int[] anchorLoc=new int[2];anchor.getLocationOnScreen(anchorLoc);
        float anchorX=anchorLoc[0]-controlLocation[0]+anchor.getWidth()/2f;
        float anchorY=anchorLoc[1]-controlLocation[1]+anchor.getHeight()/2f;
        if(parallelMode()){
            AppWindow source=byId(item.id);
            parallelDropSourceId=source==null?item.component:slots.card(source.id).id;
        }
        dockDragOverlay.begin(item.icon,anchorX,anchorY,sceneX,sceneY,floatingControlsMode()?12f:16f);
        moveDockDrag(rawX,rawY);
        return true;
    }
    private boolean inRailArea(float sx,float sy){
        if(railHidden())return false;
        if(horizontalRail())return layout().inHorizontalRail(sy,dp(12));
        return style.railRight?sx>scene.getWidth()-railWidth():sx<railWidth();
    }
    private boolean railCardHit(StageLayout.Bounds b,float sx,float sy){
        return horizontalRail()?sx>=b.left&&sx<=b.right:sy>=b.top&&sy<=b.bottom;
    }
    private void moveDockDrag(float rawX,float rawY){
        if(!dockDragging||activeDockDragItem==null)return;
        scene.getLocationOnScreen(controlLocation);
        float sx=rawX-controlLocation[0],sy=rawY-controlLocation[1];
        dockDragOverlay.move(sx,sy);
        if(hyperMode()){
            if(!hitsControl(dock,rawX,rawY))dock.setDragHidden(true);
            previewHyperDrop(sx,sy);
            return;
        }
        if(spatialMode()||desktopMode()){
            if(!hitsControl(dock,rawX,rawY))dock.setDragHidden(true);
            float edge=dp(46);
            boolean inside=sy<=scene.getHeight()-dp(72);
            dockDragOverlay.setDropTarget(inside?new StageLayout.Bounds(sx-edge,sy-edge,sx+edge,sy+edge):null,
                    inside?"放到这里":null);
            return;
        }
        if(parallelMode()){
            if(!hitsControl(dock,rawX,rawY))dock.setDragHidden(true);
            String target=parallelDropCardAt(sx,sy);
            setParallelDropTarget(target);
            return;
        }
        if(openCanvasMode()){
            if(!hitsControl(dock,rawX,rawY))dock.setDragHidden(true);
            OpenCanvasLayout ocLayout=canvasController.layout();
            boolean dockStillCovering=!dock.isDragHidden()&&hitsControl(dock,rawX,rawY);
            boolean insideScene=sx>=0f&&sx<scene.getWidth()&&sy>=0f&&sy<scene.getHeight();
            if(dockStillCovering||!insideScene){dockDragOverlay.setDropTarget(null,null);return;}
            int slot=ocLayout.dockDropSlot(sx,sy,false);
            AppWindow dragged=byId(activeDockDragItem.id);
            int draggedSlot=dragged==null?-1:openCanvasSlot(dragged);
            if(openCanvas.size()<OpenCanvasSession.MAX_VISIBLE){
                if(draggedSlot>=0&&slot>=0&&slot!=draggedSlot){
                    dockDragOverlay.setDropTarget(ocLayout.visibleSlice(slot),
                            openCanvas.isSlotEmpty(slot)?"移至空位":"交换位置");
                }else if(draggedSlot<0){
                    if(slot>=0&&openCanvas.isSlotEmpty(slot)){
                        dockDragOverlay.setDropTarget(ocLayout.visibleSlice(slot),"放入此空位");
                    }else{
                        dockDragOverlay.setDropTarget(new StageLayout.Bounds(dp(12),dp(12),scene.getWidth()-dp(12),scene.getHeight()-dp(12)),"加入全景屏");
                    }
                }else{
                    dockDragOverlay.setDropTarget(null,null);
                }
            }else if(slot>=0){
                String targetCardId=openCanvas.cardAtSlot(slot);
                syncCardNames();
                String targetName=targetCardId!=null?cardNames.getOrDefault(targetCardId,targetCardId):"此窗口";
                if(draggedSlot==slot)dockDragOverlay.setDropTarget(null,null);
                else dockDragOverlay.setDropTarget(ocLayout.visibleSlice(slot),(draggedSlot>=0?"与 ":"替换 ")+targetName+(draggedSlot>=0?" 交换":""));
            }else{
                dockDragOverlay.setDropTarget(null,null);
            }
            return;
        }
        if(sy>scene.getHeight()-dp(72)){
            dockDragOverlay.setDropTarget(null,null);
            return;
        }
        previewDockMember(byId(activeDockDragItem.id),sx,sy);
    }
    private void previewDockMember(AppWindow dragged,float sx,float sy){
        boolean inRail=inRailArea(sx,sy);
        if(inRail){
            AppWindow candidateHit=null;StageLayout.Bounds hitBounds=null;
            for(AppWindow candidate:windows)if(candidate!=dragged&&!candidate.closing&&!slots.primaryCard(candidate.id)){
                StageLayout.Bounds b=visualTarget(slots.slotOf(candidate.id));
                if(railCardHit(b,sx,sy)){candidateHit=candidate;hitBounds=b;break;}
            }
            if(candidateHit!=null){
                dockDragOverlay.setDropTarget(hitBounds,"加入 "+cardName(candidateHit)+" 分组");
            }else if(dragged!=null&&slots.primaryCard(dragged.id)&&slots.card(dragged.id).apps.size()>1){
                if(horizontalRail()){
                    dockDragOverlay.setDropTarget(new StageLayout.Bounds(railLeft(),railTop(),railRight(),railBottom()),bottomRail()?"移至底部栏":"移至顶部栏");
                }else{
                    float rl=style.railRight?scene.getWidth()-railWidth()+dp(8):dp(8);
                    dockDragOverlay.setDropTarget(new StageLayout.Bounds(rl,railTop(),rl+railWidth()-dp(16),railBottom()),"移至侧栏");
                }
            }else{
                dockDragOverlay.setDropTarget(null,null);
            }
            return;
        }
        AppWindow main=primary();
        if(main!=null&&(dragged==null||!slots.primaryCard(dragged.id))){
            if(dockSplitDrop!=null){
                dockDragOverlay.setSplitTarget(dockSplitDrop.target==slots.card(main.id)?dockSplitDrop.at(sx,sy):null);
            }else{
                String label=slots.card(main.id).apps.size()==1?"与 "+cardName(main)+" 分屏":"加入主分屏";
                dockDragOverlay.setDropTarget(target(0),label);
            }
        }else{
            dockDragOverlay.setDropTarget(null,null);
        }
    }
    private void endDockDrag(float rawX,float rawY,boolean commit){
        if(!dockDragging)return;
        StageDock.Item item=activeDockDragItem;
        activeDockDragItem=null;
        scene.getLocationOnScreen(controlLocation);
        float sx=rawX-controlLocation[0],sy=rawY-controlLocation[1];
        if(hyperMode()){
            dock.setDragHidden(false);
            dockDragging=false;
            updateDockHold();
            if(!commit||item==null||!item.available||!commitHyperDrop(item.id,item.component,sx,sy)){
                cancelHyperDrop();
                dockDragOverlay.cancelBack();
            }
            return;
        }
        if(spatialMode()||desktopMode()){
            dock.setDragHidden(false);
            dockDragging=false;
            updateDockHold();
            if(!commit||item==null||sy>scene.getHeight()-dp(72)){dockDragOverlay.cancelBack();return;}
            AppWindow source=byId(item.id);
            if(source==null&&item.id<0){
                AppTarget target=new AppTarget(item.component);
                for(AppWindow w:windows)if(w.userId==target.userId&&w.packageName.equals(target.packageName)){source=w;break;}
                if(source==null)source=addTarget(target);
            }
            if(source==null||source.closing||source.removed){dockDragOverlay.cancelBack();return;}
            if(desktopMode()){
                desktop.place(desktopWindow(source),sx,sy);
                dockDragOverlay.commitTo(windowTarget(source));
                setFloatingControlsVisible(false);
                select(source);
                commitDesktopChange(source.windowId,true);
                return;
            }
            spatial.place(source.windowId,sx,sy);
            board.enterApp();
            focusSpatial(source);
            drawSpatialWindows();
            dockDragOverlay.commitTo(windowTarget(source));
            setFloatingControlsVisible(false);
            if(!spatial.preview())ensureWindowLoading(source,true);
            syncRailActivity();
            focusCurrent();
            saveState();
            return;
        }
        if(parallelMode()){
            String destination=commit&&item!=null?parallelDropCardAt(sx,sy):null;
            dock.setDragHidden(false);
            int insertion=ParallelSession.insertionSlot(destination);
            ParallelLayout geometry=parallelLayout(true,insertion);
            int drop=parallelDropIndex(geometry,destination,insertion);
            StageLayout.Bounds commitBounds=ParallelSession.ADD_NEW.equals(destination)?parallelDropAddBounds()
                    :(geometry==null||drop<0?null:geometry.tile(drop));
            dockDragging=false;
            parallelDropSourceId=null;
            setParallelDropTarget(null);
            syncParallelEdgeGesture();
            updateDockHold();
            if(destination==null||item==null){dockDragOverlay.cancelBack();return;}
            if(!dropParallelCard(item.id,item.component,destination)){dockDragOverlay.cancelBack();return;}
            dockDragOverlay.commitTo(commitBounds);
            return;
        }
        if(openCanvasMode()){
            boolean dockStillCovering=!dock.isDragHidden()&&hitsControl(dock,rawX,rawY);
            boolean insideScene=sx>=0f&&sx<scene.getWidth()&&sy>=0f&&sy<scene.getHeight();
            dock.setDragHidden(false);
            dockDragging=false;
            updateDockHold();
            if(!commit||item==null||dockStillCovering||!insideScene){dockDragOverlay.cancelBack();return;}
            OpenCanvasLayout ocLayout=canvasController.layout();
            int slot=ocLayout.dockDropSlot(sx,sy,false);
            AppWindow source=byId(item.id);
            WorkspaceCard sourceCard=source==null?null:slots.card(source.id);
            if(slot>=0&&openCanvas.isSlotEmpty(slot)){
                if(item.id>=0&&(sourceCard==null||source.closing||source.removed)){
                    dockDragOverlay.cancelBack();return;
                }
                if(source==null){
                    if(dockCatalog.get(item.component,this::refreshDock).unavailable){dockDragOverlay.cancelBack();return;}
                    source=addTarget(new AppTarget(item.component),false,true,-1);
                }
                if(source==null){dockDragOverlay.cancelBack();return;}
                dockDragOverlay.commitTo(ocLayout.visibleSlice(slot));
                selectOpenCanvasWindowToSlot(source,slot);
                return;
            }
            String targetCardId=slot>=0?openCanvas.cardAtSlot(slot):null;
            targetCardId=openCanvas.dropTarget(sourceCard==null?null:sourceCard.id,targetCardId);
            if((item.id>=0&&(sourceCard==null||source.closing||source.removed))||!openCanvas.acceptsDrop(sourceCard==null?null:sourceCard.id,targetCardId)){
                dockDragOverlay.cancelBack();return;
            }
            if(source==null){
                if(dockCatalog.get(item.component,this::refreshDock).unavailable){dockDragOverlay.cancelBack();return;}
                source=addTarget(new AppTarget(item.component));
            }
            if(source==null){dockDragOverlay.cancelBack();return;}
            StageLayout.Bounds commitBounds=slot>=0?ocLayout.visibleSlice(slot):new StageLayout.Bounds(dp(12),dp(12),scene.getWidth()-dp(12),scene.getHeight()-dp(12));
            dockDragOverlay.commitTo(commitBounds);
            selectOpenCanvasWindow(source,targetCardId);
            return;
        }
        dock.setDragHidden(false);
        dockDragging=false;
        updateDockHold();
        if(!commit||item==null||!dropDockMember(item.id,item.component,sx,sy,true))dockDragOverlay.cancelBack();
        dockSplitDrop=null;
        if(presentation.floatingControlsVisible())setFloatingControlsVisible(false);
    }
    private boolean dropDockMember(int id,String component,float sx,float sy,boolean animateIcon){
        if(sy>scene.getHeight()-dp(72))return false;
        AppWindow window=byId(id);
        if(id>=0&&(dockCard(window)==null||!window.available))return false;
        boolean inRail=inRailArea(sx,sy);
        AppWindow destination=inRail?null:primary();
        SplitDrop plan=inRail?null:dockSplitDrop;
        if(plan!=null&&slots.card(slots.primary())!=plan.target)return false;
        SplitDrop.Slot slot=plan==null?null:plan.at(sx,sy);
        StageLayout.Bounds commitBounds=inRail?null:slot==null?target(0):slot.bounds();
        if(inRail)for(AppWindow candidate:windows)if(candidate!=window&&!candidate.closing&&!slots.primaryCard(candidate.id)){
            StageLayout.Bounds bounds=visualTarget(slots.slotOf(candidate.id));
            if(railCardHit(bounds,sx,sy)){destination=candidate;commitBounds=bounds;break;}
        }
        boolean valid=inRail?(destination!=null||(window!=null&&slots.primaryCard(window.id)&&slots.card(window.id).apps.size()>1))
                :(destination!=null&&(window==null||!slots.primaryCard(window.id)));
        if(!valid)return false;
        boolean added=window==null;
        if(added){
            if(dockCatalog.get(component,this::refreshDock).unavailable)return false;
            window=addTarget(new AppTarget(component));
            if(window==null)return false;
        }
        if(animateIcon)dockDragOverlay.commitTo(commitBounds);
        final AppWindow dragged=window;final AppWindow target=destination;
        Runnable apply=()->{
            if(ending||paused||dragged.removed||dragged.closing||target!=null&&(target.removed||target.closing))return;
            WorkspaceCard detachedFrom=null;
            if(inRail){
                if(target==null){
                    WorkspaceCard currentCard=slots.card(dragged.id);
                    if(workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(dragged.id)
                            &&currentCard!=null&&currentCard.apps.size()>1&&!currentCard.effectiveFreeform()){
                        detachedFrom=currentCard;
                    }
                    slots.detach(dragged.id);
                }else slots.moveMember(dragged.id,target.id);
            }else{
                if(!slots.primaryCard(target.id)||slots.primaryCard(dragged.id)
                        ||plan!=null&&slots.card(target.id)!=plan.target)return;
                if(plan!=null)liveReflow=true;
                slots.moveMember(dragged.id,target.id,slot==null?-1:slot.index());
            }
            if(added)selection.awaitOpen(dragged.id,null);
            if(detachedFrom!=null)splitGroupChanged(detachedFrom);
            else groupChanged();
        };
        resumeRailCard(dragged,()->{if(target!=null&&slots.card(target.id)!=slots.card(dragged.id))resumeRailCard(target,apply,null);else apply.run();},null);
        return true;
    }
    private boolean handleDockDrag(android.view.DragEvent event){
        if(!(event.getLocalState() instanceof StageDock.Drag)||ending)return false;
        StageDock.Drag drag=(StageDock.Drag)event.getLocalState();
        AppWindow window=byId(drag.id);
        if(parallelMode())return handleParallelDockDrag(event,drag,window);
        int action=event.getAction();
        if(action==android.view.DragEvent.ACTION_DRAG_ENDED){
            if(hyperMode()){cancelHyperDrop();dockDragOverlay.clearImmediate();}
            if(dockSplitDrop!=null){dockSplitDrop=null;dockDragOverlay.clearImmediate();}
            dockDragging=false;updateDockHold();return true;
        }
        if(paused||!isDockVisibleNow())return false;
        if(action==android.view.DragEvent.ACTION_DRAG_STARTED){
            if(hyperMode()){
                beginHyperDrop(drag.id<0);
                dockDragOverlay.beginTargetOnly(12f);
            }else{
                dockSplitDrop=planSplitDrop(null);
                if(dockSplitDrop!=null)dockDragOverlay.beginTargetOnly(16f);
            }
            dockDragging=true;updateDockHold();return true;
        }
        if(!dockDragging)return false;
        if(hyperMode()){
            if(action==android.view.DragEvent.ACTION_DRAG_LOCATION)previewHyperDrop(event.getX(),event.getY());
            if(action==android.view.DragEvent.ACTION_DRAG_EXITED)previewHyperDrop(-1,-1);
            if(action==android.view.DragEvent.ACTION_DROP)return commitHyperDrop(drag.id,drag.component,event.getX(),event.getY());
            return true;
        }
        if(action==android.view.DragEvent.ACTION_DROP)
            return dropDockMember(drag.id,drag.component,event.getX(),event.getY(),false);
        if(dockSplitDrop!=null){
            if(action==android.view.DragEvent.ACTION_DRAG_EXITED||event.getY()>scene.getHeight()-dp(72))
                dockDragOverlay.setDropTarget(null,null);
            else if(action==android.view.DragEvent.ACTION_DRAG_LOCATION)
                previewDockMember(window,event.getX(),event.getY());
        }
        return true;
    }
    private boolean dropParallelCard(int id,String component,String destination){
        AppWindow source=byId(id);
        WorkspaceCard card=source==null?null:slots.card(source.id);
        if(ending||paused||switchingDefinition)return false;
        if(source==null?id>=0:card==null||source.closing||source.removed)return false;
        if(!parallelTiles.acceptsDrop(card==null?null:card.id,destination))return false;
        if(source==null){
            if(dockCatalog.get(component,this::refreshDock).unavailable)return false;
            source=addTarget(new AppTarget(component),false,true);
            if(source==null)return false;
            card=slots.card(source.id);
        }
        CardPlacement placement=parallelTiles.planDrop(card.id,destination);
        if(placement==null)return false;
        setParallelControlsVisible(false);
        requestParallelSelection(source,placement,true,null);
        return true;
    }
    private boolean handleParallelDockDrag(android.view.DragEvent event,StageDock.Drag drag,AppWindow source){
        switch(event.getAction()){
            case android.view.DragEvent.ACTION_DRAG_STARTED:
                if(drag.id>=0&&(source==null||source.closing||slots.card(source.id)==null))return false;
                dockDragging=true;
                parallelDropSourceId=source==null?drag.component:slots.card(source.id).id;
                parallelDropDebug="START source="+parallelDropSourceId+" size="+parallelTiles.size();
                if(BuildConfig.DEBUG)getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("parallel_drop_debug",parallelDropDebug).apply();
                return true;
            case android.view.DragEvent.ACTION_DRAG_LOCATION:
                markParallelDragTravel(event,drag);
                String locationTarget=parallelDropCardAt(event.getX(),event.getY());
                parallelDropDebug="LOC x="+event.getX()+" y="+event.getY()+" source="+parallelDropSourceId
                        +" size="+parallelTiles.size()+" target="+locationTarget;
                setParallelDropTarget(locationTarget);
                return true;
            case android.view.DragEvent.ACTION_DRAG_EXITED:
                drag.moved=true;
                parallelDropDebug="EXIT source="+parallelDropSourceId;
                setParallelDropTarget(null);
                return true;
            case android.view.DragEvent.ACTION_DROP:
                markParallelDragTravel(event,drag);
                String destination=parallelDropCardAt(event.getX(),event.getY());
                parallelDropDebug="DROP x="+event.getX()+" y="+event.getY()+" source="+parallelDropSourceId
                        +" size="+parallelTiles.size()+" target="+destination;
                return dropParallelCard(drag.id,drag.component,destination);
            case android.view.DragEvent.ACTION_DRAG_ENDED:
                dockDragging=false;
        activeDockDragItem=null;
        if(dock!=null)dock.setDragHidden(false);
        if(dockDragOverlay!=null)dockDragOverlay.clearImmediate();
                if(BuildConfig.DEBUG)getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("parallel_drop_debug",parallelDropDebug+" END result="+event.getResult()).apply();
                syncParallelEdgeGesture();
                parallelDropSourceId=null;setParallelDropTarget(null);
                if(!drag.moved&&!event.getResult()){
                    setParallelControlsVisible(false);
                    if(source!=null)windowActions(source);else launcherActions(drag.component);
                }
                return true;
            default:
                return true;
        }
    }
    private void markParallelDragTravel(android.view.DragEvent event,StageDock.Drag drag){
        if(drag.moved)return;
        scene.getLocationOnScreen(controlLocation);
        float screenX=controlLocation[0]+event.getX(),screenY=controlLocation[1]+event.getY();
        if(!hitsControl(dock,screenX,screenY))drag.moved=true;
    }
    private int parallelDropIndex(ParallelLayout geometry,String destination,int insertion){
        if(insertion>=0)return insertion;
        int slot=ParallelSession.emptySlot(destination);
        return slot>=0&&geometry!=null?geometry.emptyIndex(slot):parallelTiles.indexOf(destination);
    }
    private String parallelDropCardAt(float x,float y){
        if(lastFrameNanos!=0||resizing||parallelTiles.enlarged()||parallelTiles.pinned(parallelDropSourceId))return null;
        scene.getLocationOnScreen(controlLocation);
        float screenX=controlLocation[0]+x,screenY=controlLocation[1]+y;
        if((!dock.isDragHidden()&&hitsControl(dock,screenX,screenY))||hitsControl(floatingHub,screenX,screenY))return null;
        // Hit-test the original slots so the insertion preview cannot change its own target.
        ParallelLayout geometry=parallelLayout(false,-1);
        for(int slot=0;slot<ParallelSession.MAX_VISIBLE;slot++){
            int empty=geometry.emptyIndex(slot);
            if(empty<0)continue;
            StageLayout.Bounds bounds=geometry.tile(empty);
            if(x>=bounds.left&&x<bounds.right&&y>=bounds.top&&y<bounds.bottom)
                return ParallelSession.emptyTarget(slot);
        }
        if(parallelDropSourceId!=null&&parallelTiles.indexOf(parallelDropSourceId)<0&&parallelTiles.size()<ParallelSession.MAX_VISIBLE){
            ParallelEdgeDrop.Edge edge=ParallelEdgeDrop.at(x,y,scene.getWidth(),scene.getHeight(),stageDensity());
            if(edge!=null){
                String slot=ParallelSession.insertionTarget(ParallelEdgeDrop.slot(edge,x,y,scene.getWidth(),scene.getHeight(),
                        parallelTiles.size()+1,presentation.parallelPairAxis()));
                return parallelTiles.acceptsDrop(parallelDropSourceId,slot)?slot:null;
            }
        }
        StageLayout.Bounds add=parallelDropAddBounds();
        if(add!=null&&x>=add.left&&x<add.right&&y>=add.top&&y<add.bottom)return ParallelSession.ADD_NEW;
        for(AppWindow w:windows){
            WorkspaceCard card=slots.card(w.id);int index=card==null?-1:parallelTiles.indexOf(card.id);
            if(index<0||w.closing)continue;
            StageLayout.Bounds tile=geometry.tile(index);
            if(x>=tile.left&&x<tile.right&&y>=tile.top&&y<tile.bottom)
                return parallelTiles.acceptsDrop(parallelDropSourceId,card.id)?card.id:null;
        }
        return null;
    }
    private StageLayout.Bounds parallelDropAddBounds(){
        if(parallelDropSourceId==null||scene.getWidth()==0
                ||!parallelTiles.acceptsDrop(parallelDropSourceId,ParallelSession.ADD_NEW))return null;
        float width=dp(150),height=dp(44),bottom=Math.max(height,scene.getHeight()-(dock==null?0:dock.getHeight())-dp(12));
        float center=scene.getWidth()/2f;
        return new StageLayout.Bounds(center-width/2,bottom-height,center+width/2,bottom);
    }
    private String parallelDropLabelFor(String cardId){
        if(cardId==null||cardId.equals(parallelDropSourceId))return null;
        if(ParallelSession.emptySlot(cardId)>=0)return "放入此格";
        if(ParallelSession.isInsertionTarget(cardId))return "边缘分屏";
        if(ParallelSession.ADD_NEW.equals(cardId))return "添加新格";
        if(parallelTiles.indexOf(parallelDropSourceId)>=0)return "交换位置";
        for(AppWindow w:windows)if(slots.card(w.id).id.equals(cardId))return "替换 "+cardName(w);
        return "替换";
    }
    private void setParallelDropTarget(String cardId){
        parallelDropTarget=cardId;
        parallelDropLabel=parallelDropLabelFor(cardId);
        parallelInsertPreviewSlot=ParallelSession.isInsertionTarget(cardId)?ParallelSession.insertionSlot(cardId):
                parallelSelection!=null&&parallelSelection.drop()?parallelInsertPreviewSlot:-1;
        applyParallelResizePreview();
    }
    private void windowActions(AppWindow w){
        WorkbenchDialog d=new WorkbenchDialog(this,w.name,"窗口操作",320);
        if(spatialMode()){
            spatialWindowMenu=d;
            addSliceActions(d,w);
        }
        d.row(WorkbenchIcon.Kind.APPS,"切换到窗口",null,false,false,()->select(w));
        d.row(WorkbenchIcon.Kind.PLUS,"新建此应用窗口",null,false,false,()->newInstance(w));
        boolean pinned=pinnedInDock(w.component);d.row(WorkbenchIcon.Kind.COLLECTION,pinned?"取消 Dock 固定":"固定到 Dock",null,false,false,()->pinApp(w.component,!pinned));
        if(slots.card(w.id).apps.size()>1)d.row(WorkbenchIcon.Kind.SPLIT,"移出分组，保留窗口",null,false,false,()->detachFromGroup(w));
        if(parallelMode()&&parallelTiles.size()==2&&parallelTile(w)>=0)
            d.row(WorkbenchIcon.Kind.SPLIT,"双窗排列",null,true,false,this::showParallelPairLayout);
        d.row(WorkbenchIcon.Kind.CLOSE,"关闭此窗口","仅移出这个应用，其他窗口保留",false,true,()->remove(w));showWorkbenchDialog(d);
    }
    private StageLayout.Bounds openCanvasMemberBounds(AppWindow w,float left,float top,float right,float bottom){
        return openCanvasMemberBounds(w,new StageLayout.Bounds(left,top,right,bottom));
    }
    private StageLayout.Bounds openCanvasMemberBounds(AppWindow w,StageLayout.Bounds slotBounds){
        WorkspaceCard card=slots.card(w.id);
        StageLayout.Bounds pane=ParallelLayout.member(slotBounds,memberIndex(w,card),card,dp(ParallelLayout.MEMBER_GUTTER_DP));
        return WindowCanvasPolicy.requiresNativeCanvas(android.os.Build.MANUFACTURER,w.component)
                ? StageLayout.fitCanvas(pane,w.canvasWidth,w.canvasHeight):presentCanvas(pane,w,true);
    }
    private void applyOpenCanvasArrangement(boolean animate,boolean fromOverview){
        setFloatingControlsVisible(false);
        liveReflow=true;layoutDirty=true;relayout(animate);
        // Dismissal restored host focus while overview was still active. An
        // unchanged canvas (e.g. Auto to Left/Right) has no resize callback.
        if(fromOverview&&!resizing)focusCurrent();
    }
    private void showOpenCanvasLayoutPicker(View anchor){
        int count=openCanvas.size();
        if(!openCanvasMode()||count<1)return;
        OpenCanvasPair pair=openCanvas.pair();
        boolean overview=openCanvas.isOverview();
        boolean compactPhone=isOpenCanvasCompactPhone();
        int ocW=canvasController!=null&&scene.getWidth()>0?canvasController.viewportWidth():scene.getWidth();
        int ocH=canvasController!=null&&scene.getHeight()>0?canvasController.viewportHeight():scene.getHeight();
        boolean stacked=compactPhone?ocH>ocW:pair.stacked(ocW,ocH);
        OpenCanvasLayoutPicker.show(this,anchor,count,openCanvas.isPanoramicTrio(),compactPhone,
                openCanvas.expandedCount(),pair,stacked,overview,this::showWorkbenchDialog,
                this::toggleOpenCanvasOverview,
                ()->{
                    if(openCanvasMode()&&openCanvas.enterPanoramicTrio())applyOpenCanvasArrangement(true,overview);
                },
                axis->{
                    // Snapping both panes together avoids uncovering opposite corners.
                    if(openCanvasMode()&&openCanvas.setPairAxis(axis))applyOpenCanvasArrangement(false,overview);
                },
                ratio->{
                    if(openCanvasMode()&&openCanvas.setSplitRatio(ratio))applyOpenCanvasArrangement(true,overview);
                },
                target->{
                    if(openCanvasMode()&&openCanvas.applyExpandedCount(target))applyOpenCanvasArrangement(true,overview);
                });
    }
    private void resetParallelAxis(ParallelLayout.Preset preset,Axis axis){
        if(preset==null||parallelLayout(false).preset()!=preset)return;
        if(usesSceneFractions(preset)){
            applyParallelFraction(preset,axis,ParallelLayout.defaultFraction(preset,axis),true);
            return;
        }
        if(!presentation.resetParallelAxis(preset,axis))return;
        saveParallelLayouts();
        liveReflow=true;
        layoutDirty=true;
        relayout(true);
    }
    private void applyParallelSwap(ParallelDividerPlan.SwapPlan swap){
        if(!parallelMode()||ending||resizing||swap==null||parallelTiles.size()!=swap.targetPreset.tileCount)return;
        ParallelLayout.Preset currentPreset=parallelLayout(false).preset();
        if(!parallelTiles.reorderVisible(swap.reorderedCardIds))return;
        syncParallelVisibleToDraft();
        boolean layoutChanged=false;
        if(swap.targetPreset!=currentPreset){
            adaptiveScene=false;
            layoutChanged=presentation.setParallelPreset(swap.targetPreset.tileCount,swap.targetPreset);
        }
        if(!usesSceneFractions(swap.targetPreset))
            layoutChanged|=presentation.setParallelFractions(swap.targetPreset,swap.targetFractions);
        if(layoutChanged)saveCurrentAndParallelLayouts();
        applyParallelMenuLayout();
    }
    private int restoredParallelVisibleLimit(List<String> savedVisible){
        if(savedVisible!=null&&savedVisible.size()>=2&&savedVisible.size()<ParallelSession.MAX_VISIBLE
                &&presentation.parallelPreset(savedVisible.size())!=null)return savedVisible.size();
        return ParallelSession.MAX_VISIBLE;
    }
    private boolean clearActiveSceneIfPresent(){
        boolean hadActive=adaptiveScene||scenes.active!=null;
        adaptiveScene=false;
        if(scenes.active!=null){
            scenes=scenes.withActive(null);
            persistence.updateScenes(value->value.withActive(null),library->{
                if(!ending)scenes=library.scenes;
            },this::saveFailed);
        }
        return hadActive;
    }
    private void applyParallelPreset(ParallelLayout.Preset preset){
        if(!parallelMode()||ending||preset==null)return;
        parallelTiles.sync(slots.activeCardIds());
        int totalCards=slots.activeCardIds().size();
        int maxSelectable=Math.min(ParallelSession.MAX_VISIBLE,Math.max(parallelTiles.gridCardIds().size(),totalCards));
        if(maxSelectable<2)return;
        boolean defaultFourGrid=preset==ParallelLayout.Preset.FOUR_GRID&&totalCards<ParallelSession.MAX_VISIBLE;
        if(!defaultFourGrid&&preset.tileCount>totalCards)return;
        boolean wasEnlarged=parallelTiles.enlarged();
        ParallelLayout.Preset beforePreset=wasEnlarged?null:parallelLayout(false).preset();
        List<String> beforeVisible=new ArrayList<>(parallelTiles.gridCardIds());
        int beforeLimit=parallelTiles.visibleLimit();
        int targetCount=defaultFourGrid?ParallelSession.MAX_VISIBLE:preset.tileCount;
        if(!parallelTiles.applyTileCount(targetCount,focusedParallelCardId(),defaultFourGrid)){
            notice("已固定超过 "+targetCount+" 个窗口，请先取消固定");
            return;
        }
        int nextCount=parallelTiles.size();
        boolean tilesChanged=wasEnlarged||!beforeVisible.equals(parallelTiles.gridCardIds());
        boolean limitChanged=parallelTiles.visibleLimit()!=beforeLimit;
        if(tilesChanged){
            cancelParallelSelection();
            if(parallelFocus!=null&&parallelTile(parallelFocus)<0)parallelFocus=null;
        }
        if(defaultFourGrid){
            boolean wasActiveScene=adaptiveScene||scenes.active!=null;
            boolean cleared=presentation.setParallelPreset(nextCount,null);
            presentation.resetFractionsFor(ParallelLayout.defaultPreset(
                    nextCount,scene.getHeight()>scene.getWidth(),ParallelLayout.PAIR_AUTO));
            if(!tilesChanged&&!limitChanged&&!cleared&&!wasActiveScene&&beforePreset==ParallelLayout.Preset.FOUR_GRID)return;
            clearActiveSceneIfPresent();
            if(tilesChanged){syncParallelVisibleToDraft();saveCurrentAndParallelLayouts();}
            else saveParallelLayouts();
            applyParallelMenuLayout();
            if(tilesChanged){focusCurrent();refreshDock();scheduleLoads();syncRailActivity();}
            return;
        }
        boolean wasActiveScene=adaptiveScene||scenes.active!=null;
        boolean presetChanged=presentation.setParallelPreset(nextCount,preset);
        if(!tilesChanged&&!limitChanged&&!presetChanged&&!wasActiveScene)return;
        clearActiveSceneIfPresent();
        if(tilesChanged){syncParallelVisibleToDraft();saveCurrentAndParallelLayouts();}
        else saveParallelLayouts();
        applyParallelMenuLayout();
        if(tilesChanged){focusCurrent();refreshDock();scheduleLoads();syncRailActivity();}
    }
    private void applyParallelMenuLayout(){
        // Apply all tiles together so crossing panes or a hidden tile cannot expose the wallpaper.
        setParallelControlsVisible(false);
        deactivateAllDisplayMirrors();
        liveReflow=true;
        layoutDirty=true;
        relayout(false);
    }
    private void showParallelPairLayout(){
        showParallelLayoutPicker(null);
    }
    private void showParallelLayoutPicker(View anchor){
        int visibleCount=parallelTiles.gridCardIds().size();
        int totalCount=slots.activeCardIds().size();
        if(!parallelMode()||Math.max(visibleCount,totalCount)<2)return;
        ParallelLayout.Preset current=parallelTiles.enlarged()?null:parallelLayout(false).preset();
        ParallelLayoutPicker.show(this,anchor,visibleCount,totalCount,current,this::showWorkbenchDialog,
                this::applyParallelPreset);
    }
    private void newInstance(AppWindow w){
        if(w.removed||w.closing)return;
        try{ActivityInfo info=AppLaunchEntries.find(getPackageManager(),ComponentName.unflattenFromString(w.component));
            if(info==null){notice("暂时无法新建窗口");return;}
            if(!InstancePolicy.supports(info.launchMode)){notice("此应用限制单一任务，无法新建独立窗口");return;}
            AppTarget target=new AppTarget(java.util.UUID.randomUUID().toString(),w.component,w.userId);
            if(parallelMode()){
                restoreParallelGrid();
                if(parallelTiles.needsReplacementTarget(null)){
                    chooseParallelSlot(w.name,slot->placeNewInstance(w,target,slot));
                    return;
                }
            }else if(openCanvasMode()&&openCanvas.size()>=OpenCanvasSession.MAX_VISIBLE){
                chooseOpenCanvasSlot(w.name,slot->placeNewInstance(w,target,slot));
                return;
            }
            placeNewInstance(w,target,null);
        }catch(Exception error){notice("暂时无法新建窗口");}
    }
    private void placeNewInstance(AppWindow source,AppTarget target,String slot){
        if(ending||switchingDefinition||source.removed||source.closing)return;
        // As with a picker launch, show the requested window instead of pausing its
        // splash screen in the rail. Keep its independent ID through slot selection.
        AppWindow created=addTarget(target,workspaceMode()==WorkspaceMode.STAGE,slot!=null);
        if(created!=null)selectFromPicker(created,slot);
    }
    private void toggleFreeform(){AppWindow w=primary();if(w==null)return;WorkspaceCard card=slots.card(w.id);if(card.apps.size()<2)return;slots.freeform(w.id,!card.effectiveFreeform());groupChanged();}
    private void arrangementPanel(){AppWindow current=primary();if(current==null)return;WorkspaceCard card=slots.card(current.id);if(card.apps.size()<2)return;
        showWorkbenchDialog(WindowArrangementPanel.create(this,card.effectiveFreeform(),new WindowArrangementPanel.Actions(){
            public void split(){editGroup();}
            public void freeform(){toggleFreeform();}
            public void tile(){arrangeGroup(false);}public void cascade(){arrangeGroup(true);}
        }));
    }
    private void arrangeGroup(boolean cascade){AppWindow current=primary();if(current==null)return;List<AppWindow> members=cardMembers(current);
        if(members.size()<2)return;
        if(members.size()>36&&!cascade){notice("请先将此组拆分后平铺");return;}
        slots.freeform(current.id,true);for(int i=0;i<members.size();i++)slots.place(members.get(i).id,cascade?WindowPlacement.initial(i,members.size()):cn.paperfly.workbench.model.WindowArrangements.tile(i,members.size(),scene.getWidth()>scene.getHeight()));groupChanged();
    }
    private Drawable loadAppIcon(ActivityInfo info){
        try{return info.loadIcon(getPackageManager());}
        catch(RuntimeException unavailable){return null;}
    }
    private void flushPendingPackageChanges(){
        if(ending||paused||stopped)return;
        if(!pendingFullPackageRefresh&&pendingPackageChanges.isEmpty())return;
        boolean full=pendingFullPackageRefresh;
        List<String> batch=new ArrayList<>(pendingPackageChanges);
        pendingFullPackageRefresh=false;
        pendingPackageChanges.clear();
        if(full){
            dockCatalog.invalidate();
            loadDockRecents();
            refreshDock();
        }
        for(String pkg:batch)applyPackageChanged(pkg,!full);
        if(oneStepController!=null)oneStepController.invalidateCatalog();
    }
    private void packageChanged(String packageName){
        if(ending)return;
        if(paused||stopped){
            metadataReader.invalidate(packageName);
            if(packageName==null||packageName.isEmpty()||pendingPackageChanges.size()>=32){
                pendingFullPackageRefresh=true;
            }else{
                pendingPackageChanges.add(packageName);
            }
            return;
        }
        applyPackageChanged(packageName,true);
        if(oneStepController!=null)oneStepController.invalidateCatalog();
    }
