    private void scheduleRefreshRateRelax(long now,boolean activeMotion){
        main.removeCallbacks(relaxRefreshRate);
        boolean foreground=!paused&&!stopped&&!ending;
        boolean voting=foreground&&appliedRefreshRate>0f;
        boolean ribbon=foreground&&refreshRatePolicy.maxRefreshRate()>0f&&hyperMode();
        long remaining=voting&&ribbon?refreshRatePolicy.mirrorQuietRemainingMs(now):0L;
        if(ribbonBacking.onHostChanged(ribbon,externalStageActive(),appliedRefreshRate,remaining>0))syncRibbonBacking();
        if(!voting)return;
        long delay=refreshRatePolicy.nextRelaxDelayMs(now,activeMotion);
        if(remaining>0&&(delay<0||remaining<delay))delay=remaining;
        if(delay>=0L)main.postDelayed(relaxRefreshRate,delay+16L);
    }
    private void positionRestore(WindowInsets insets){
        android.graphics.Insets cutout=WindowCompat.displayCutoutInsetsIgnoringVisibility(insets);
        menuCutoutLeft=cutout.left;
        menuCutoutTop=cutout.top;
        menuCutoutRight=cutout.right;
        menuCutoutBottom=cutout.bottom;
        int left=cutout.left+dp(8),right=cutout.right+dp(8);
        int dockSafeBottom=0;
        if(dock==null)return;
        if(floatingControlsMode()){
            android.graphics.Insets systemSpace=WindowCompat.navigationBarsAndCutoutInsetsIgnoringVisibility(insets);
            FrameLayout.LayoutParams sceneInsets=(FrameLayout.LayoutParams)scene.getLayoutParams();
            int touchBottom=insets.getMandatorySystemGestureInsets().bottom-dp(22);
            dockSafeBottom=Math.max(0,Math.max(systemSpace.bottom,touchBottom)-sceneInsets.bottomMargin);
            left=dp(8)+Math.max(0,systemSpace.left-sceneInsets.leftMargin);
            right=dp(8)+Math.max(0,systemSpace.right-sceneInsets.rightMargin);
            int desktopSafe=Math.max(0,cutout.bottom-sceneInsets.bottomMargin);
            if(desktopMode()&&desktopBottomInset!=desktopSafe){
                desktopBottomInset=desktopSafe;
                desktopController.setBottomInset(desktopSafe);
                layoutDirty=true;
                scene.post(this::relayout);
            }
            dock.setRevealDirection(false,false,false);
        }
        lastDockSafeBottom=dockSafeBottom;
        lastFloatingSideInset=Math.max(left,right);
        int prevInset=appliedFloatingDockInset;
        syncPersistentDockInsets();
        syncFloatingHubAndDockBounds();
        if(prevInset!=appliedFloatingDockInset&&floatingControlsMode()&&!desktopMode()){
            scene.post(this::relayout);
        }
    }
    private void syncFloatingHubAndDockBounds(){
        if(dock==null)return;
        StageChromePolicy.GlobalControl ctrl=globalControl();
        int sceneW=scene!=null?scene.getWidth():0;
        int sceneH=scene!=null?scene.getHeight():0;
        StageLayout cur=sceneW>0&&sceneH>0?layout():null;
        int dockInsetPx=cur!=null?Math.round(cur.dockInset):dp(StageLayout.DOCK_INSET_DP);
        boolean phonePort=cur!=null?cur.phonePortrait():isPhonePortraitNow();
        float sideRailW=cur!=null?cur.railWidth():0f;
        if(floatingHub!=null)floatingHub.setAvailableWidth(sceneW-(presentation.immersive()?menuCutoutLeft+menuCutoutRight:0));
        StageChromePolicy.BottomDockAvoidance dockAvoid=sceneW>0
                ?computeBottomDockAvoidance(ctrl,sceneW,phonePort,sideRailW,dockInsetPx)
                :dockAvoidanceScratch.set(dp(24),0,false);
        int dockSideMarginPx=dockAvoid.dockSideMarginPx;
        int capsuleLiftOffsetPx=dockAvoid.capsuleBottomOffsetPx;
        if(floatingHub!=null){
            int hubTop=presentation.immersive()?Math.max(dp(8),menuCutoutTop):0;
            int hubBottom=Math.max(lastDockSafeBottom,presentation.immersive()?menuCutoutBottom:0);
            if(ctrl==StageChromePolicy.GlobalControl.STAGE_BAR&&toolbar!=null
                    &&floatingHubConfig.effectiveDockedRight()==style.railRight){
                int barH=toolbar.desiredHeightPx(Math.round(sideRailW));
                if(isStageBarBottom()){
                    int barOff=stageBarBottomOffsetPx(sceneW,phonePort,sideRailW,dockInsetPx);
                    hubBottom=Math.max(hubBottom,barOff+barH+dp(10));
                }else{
                    int barTop=presentation.immersive()?Math.max(dp(4),menuCutoutTop):0;
                    hubTop=Math.max(hubTop,barTop+barH+dp(10));
                }
            }else if(ctrl.hasFloatingHub()){
                if(workspaceMode()==WorkspaceMode.STAGE&&!railHidden()&&cur!=null){
                    if(cur.topRail()){
                        hubTop=Math.max(hubTop,Math.round(presentedRailBottom())+dp(6));
                    }else if(cur.bottomRail()&&sceneH>0){
                        hubBottom=Math.max(hubBottom,Math.max(0,sceneH-Math.round(presentedRailTop()))+dp(6));
                    }
                }
                if(isDockVisibleNow()){
                    if(capsuleLiftOffsetPx>0){
                        hubBottom=Math.max(hubBottom,capsuleLiftOffsetPx);
                    }else if(phonePort&&!isBottomCornerCapsuleActive(ctrl)){
                        hubBottom=Math.max(hubBottom,dockInsetPx+dp(6));
                    }
                }
            }
            int hubLeft=presentation.immersive()?menuCutoutLeft:0;
            int hubRight=presentation.immersive()?menuCutoutRight:0;
            floatingHub.setSafeInsets(hubLeft,hubTop,hubRight,hubBottom);
        }
        if(ctrl==StageChromePolicy.GlobalControl.TOP_HANDLE_WITH_HUB)positionTopRailHandle();
        FrameLayout.LayoutParams dockParams=(FrameLayout.LayoutParams)dock.getLayoutParams();
        int resolvedDockBottom=dp(StageLayout.DOCK_INSET_DP)-dockParams.height+lastDockSafeBottom;
        int dockSide=floatingControlsMode()?Math.max(lastFloatingSideInset+dp(16),dockSideMarginPx):dockSideMarginPx;
        if(dockParams.gravity!=(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL)||dockParams.topMargin!=0
                ||dockParams.bottomMargin!=resolvedDockBottom||dockParams.leftMargin!=dockSide||dockParams.rightMargin!=dockSide){
            dockParams.gravity=Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL;dockParams.topMargin=0;
            dockParams.bottomMargin=resolvedDockBottom;dockParams.leftMargin=dockParams.rightMargin=dockSide;dock.setLayoutParams(dockParams);
        }
    }
    private void remove(AppWindow w){
        if(w.removed||w.returningToSystem||w.returnAfterOpen)return;
        if(desktopMode()){
            int display=w.display>=0?w.display:w.pendingCloseDisplay;
            if(display>0){returnWindowToSystem(w,display,null,()->detachWindow(w,true));return;}
            if(w.requested){w.returnAfterOpen=true;return;}
        }
        detachWindow(w,false);
    }
    private void returnWindowToSystem(AppWindow w,int display,StageLoadingView preview,Runnable onReturned){
        IWorkbenchService remote=service;
        if(remote==null){notice("连接中断，请重新激活后重试");return;}
        w.returningToSystem=true;
        WorkbenchNotificationListener.prune(this);
        w.cancelTouch();
        Runnable finish=()->{
            if(preview!=null)w.removeView(preview);
            w.returningToSystem=false;
        };
        if(preview==null){
            dispatchWindowReturn(w,display,remote,finish,onReturned);
            return;
        }
        // Both the mirror and the final texture buffer can turn transparent at handoff.
        // Present the incoming pane's own loading view first, then move it in attachWindow.
        w.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        w.deactivateMirror();
        HyperResizeGate handoff=new HyperResizeGate(main,worker);
        handoff.waitForPreviewFrame();
        handoff.submit(scene,()->{
            if(ending||switchingDefinition||w.removed||service!=remote
                    ||w.display!=display&&w.pendingCloseDisplay!=display){
                finish.run();
                return;
            }
            if(paused||stopped||!hyperMode()){
                finish.run();
                if(!w.ready&&!w.failed&&shouldAutoLoad(w))ensureWindowLoading(w,slots.primaryCard(w.id));
                return;
            }
            dispatchWindowReturn(w,display,remote,finish,onReturned);
        },finish);
    }
    private void dispatchWindowReturn(AppWindow w,int display,IWorkbenchService remote,Runnable finish,Runnable onReturned){
        // Drop a queued surface rebind only once the handoff is going ahead.
        if(w.load!=null){
            loads.cancel(w.load,SystemClock.uptimeMillis());
            w.load=null;
            scheduleLoads();
        }
        worker.execute(()->{
            boolean returned;
            try{returned=remote.returnLiveWindow(display,w.windowId,session);}
            catch(RemoteException|RuntimeException error){returned=false;}
            boolean completed=returned;
            main.post(()->{
                finish.run();
                if(ending||w.removed||service!=remote||byWindowId(w.windowId)!=w)return;
                if(completed&&(w.display==display||w.pendingCloseDisplay==display)){
                    onReturned.run();
                }else{
                    notice("未能交还窗口，请确认已用当前版本重新激活后重试");
                    if(!w.ready&&w.load==null)w.cover.showStatus("未能交还窗口 · 点按重试");
                    focusCurrent();
                }
            });
        });
    }
    private void releaseWindow(AppWindow w,boolean returned){
        if(oneStepVideo.owns(w.id))clearOneStepVideo();
        discardPreparedFrame(w);
        if(w.inputResize!=null)w.inputResize.obsolete=true;
        if(w.windowId.equals(pendingAppLockWindowId))pendingAppLockWindowId=null;
        if(scrollLink.contains(w))scrollLink.clear();
        if(transferController!=null)transferController.onWindowRemoved(w.id,w.windowId);
        if(oneStepReplacement!=null&&oneStepReplacement.involves(w.id))cancelOneStepReplacement();
        if(parallelSelection!=null&&parallelSelection.window()==w)cancelParallelSelection();
        if(parallelFocus==w){keyboard.release(service,session);parallelFocus=null;}
        cancelHyperDrag();
        if(openCanvasFocus==w){keyboard.release(service,session);openCanvasFocus=null;}
        spatial.remove(w.windowId);
        desktopMouse.forget(w);
        desktopController.remove(w.windowId);
        stageSurfaceFailures.remove(w.display);
        railActivity.invalidate();railActivity.forget(w.display);railActivityFailed=false;
        w.resetWakeState();
        w.wakeCoverShown=false;
        w.frameTimedOut=false;
        w.clearRailFrame();
        w.pendingPhysicalReturn=false;
        w.destroyMirror();
        w.removed=true;
        if(w.load!=null){loads.cancel(w.load,android.os.SystemClock.uptimeMillis());w.load=null;}
        w.cancelTouch();canvasBudget.release(w.id);
        scene.removeView(w);scene.removeView(w.badge);scene.removeView(w.chrome);
        if(w.hyperDots!=null)scene.removeView(w.hyperDots);
        selection.cancel(w.id);
        if(touchedSide==w){clearRailSplitPreview();touchedSide=null;trackingRail=false;railMenuHolding=false;}
        int displayToClose=w.display>=0?w.display:w.pendingCloseDisplay;
        w.pendingCloseDisplay=-1;
        IWorkbenchService remote=service;if(!returned&&remote!=null&&displayToClose>=0)worker.execute(()->{try{remote.closeLiveWindow(displayToClose,session);}catch(Exception ignored){}finally{main.post(this::focusCurrent);}});
    }
    private void detachWindow(AppWindow w,boolean returned){
        if(w.removed)return;
        int previousPrimary=slots.primary();
        WorkspaceCard removedFromCard=slots.card(w.id);
        boolean wasPrimaryCard=removedFromCard!=null&&slots.primaryCard(w.id);
        if(emphasis!=null&&emphasis.applies(removedFromCard))emphasis=null;
        String removedCardId=removedFromCard==null?null:removedFromCard.id;
        windows.remove(w);slots.remove(w.id);
        WorkbenchNotificationListener.prune(this);
        liveReflow=true;layoutDirty=true;
        releaseWindow(w,returned);
        boolean cardStillExists=false;
        if(removedCardId!=null){
            for(AppWindow other:windows){WorkspaceCard c=slots.card(other.id);if(c!=null&&removedCardId.equals(c.id)){cardStillExists=true;break;}}
            if(!cardStillExists)railActivity.forgetCard(removedCardId);
            if(railRadialMenu!=null&&railRadialMenu.isHighlighting(removedCardId))railRadialMenu.dismissImmediate();
        }
        if(presentation.stageEnlarged()&&(windows.isEmpty()||(wasPrimaryCard&&!cardStillExists))){
            presentation.setStageEnlarged(false);
        }
        if(desktopMode()){
            DesktopSession.Window front=desktop.front();
            if(front!=null)focusIndependentWindow(byWindowId(front.id));
            else keyboard.release(service,session);
            arrange(false);
            focusCurrent();
            changed();
            return;
        }
        if(oneStepVideo.owns(slots.primary())){
            AppWindow below=belowVideo(primary());
            if(below!=null)select(below);
        }
        AppWindow promoted=primary();arrangeAfterMembershipChange(!hyperSession.snapsToMainWindow()&&windows.size()==2);
        if(promoted!=null&&!spatialMode())ensureCardLoading(promoted,true);
        if(!spatialMode()&&promoted!=null&&promoted.id!=previousPrimary&&railNeedsResume(promoted))resumeRailCard(promoted,this::focusCurrent,null);
        else focusCurrent();
        changed();
        // Post once outside the closing animation / batch. Never retry on layout or resume.
        if(windows.isEmpty()&&canPickAfterClose()){
            StagePresentation.ClosePicker request=new StagePresentation.ClosePicker(uriCommandGeneration,nextId);
            main.post(()->{
                if(request.consume(uriCommandGeneration,nextId)&&canPickAfterClose())pickApp();
            });
        }
    }
    private boolean canPickAfterClose(){
        return started&&!restoring&&!railPresentationBlocked()&&!stageBackgroundPrepared&&!stageSurfacesParked
                &&!isFinishing()&&!isDestroyed()&&!externalPicker&&service!=null
                &&gestureApp==null&&peekPendingUriCommand()==null
                &&pendingUriLookup!=uriCommandGeneration&&pendingCombinationActivations==0
                &&(activeDialog==null||!activeDialog.isShowing())
                &&StagePresentation.needsPickerAfterClose(workspaceMode(),windows.size(),
                        oneStepMode()&&oneStepController!=null&&oneStepController.canPickEmptySlot());
    }
    private AppWindow byId(int id){for(AppWindow w:windows)if(w.id==id)return w;return null;}
    private AppPanel externalAppPicker(){
        return appPanel!=null&&appPanel.inHost()&&appPanel.isShowing()?appPanel:null;
    }
    private void openDesktopShortcut(AppTarget app){
        if(desktopMode()&&!ending&&!paused&&!switchingDefinition)addApp(app.component,app.userId,null);
    }
    private void showShortcutPicker(AppPanel panel){
        if(!desktopMode()||ending||paused||switchingDefinition||activeDialog!=null)return;
        dismissDockInteraction();
        setFloatingControlsVisible(false);
        appPanel=panel;
        showAppPanel(panel,false);
    }
    private void pickApp(){pickApp(null);}
    private void pickApp(String targetCardId){pickApp(targetCardId,null,null,-1);}
    private void pickApp(String targetCardId,AppWindow hyperTarget){pickApp(targetCardId,hyperTarget,null,-1);}
    private void pickApp(String targetCardId,AppWindow hyperTarget,String hyperInsertAfterId){
        pickApp(targetCardId,hyperTarget,hyperInsertAfterId,-1);
    }
    private void pickApp(String targetCardId,AppWindow hyperTarget,String hyperInsertAfterId,int targetSlot){
        if(ending)return;if(appPanel!=null&&appPanel.isShowing())return;
        if(externalStageActive()&&activeDialog!=null&&activeDialog.isShowing())activeDialog.dismiss();
        if(splitDivider!=null)splitDivider.cancel();
        dismissDockInteraction();
        setParallelControlsVisible(false);
        cancelParallelSelection();
        appPanel=new AppPanel(this,new AppPanel.Host(){
            public List<AppPanel.Item> selected(){
                List<AppPanel.Item> result=new ArrayList<>();
                for(int i=0;i<slots.size();i++)for(AppWindow w:windows)if(slots.slotOf(w.id)==i)
                    result.add(new AppPanel.Item(w.id,w.component,w.name+(slots.card(w.id).apps.size()>1?" · 组合":""),floatingControlsMode()?w==inputTarget():i==0,w.ready,w.failed,i,slots.size(),w.userId));
                return result;
            }
            public void add(String component){add(component,0);}
            public void add(String component,int userId){
                if(hyperTarget!=null)replaceHyperWindow(hyperTarget,new AppTarget(component,userId));
                else if(hyperInsertAfterId!=null&&hyperMode())addAppAfterHyperWindow(component,userId,hyperInsertAfterId);
                else if(targetSlot>=0&&parallelMode())addAppForParallelSlot(component,userId,targetSlot);
                else if(targetSlot>=0&&openCanvasMode())addAppForOpenCanvasSlot(component,userId,targetSlot);
                else addApp(component,userId,targetCardId);
            }
            public boolean supportsClones(){return true;}
            public void remove(int id){AppWindow w=byId(id);if(w!=null)StageActivity.this.remove(w);}
            public void move(int id,int delta){if(slots.moveSide(id,delta)){arrange(true);changed();}}
            public void select(int id){
                AppWindow w=byId(id);
                if(w==null)return;
                if(hyperInsertAfterId!=null&&hyperMode())selectAfterHyperWindow(w,hyperInsertAfterId);
                else if(targetSlot>=0&&parallelMode())selectForParallelSlot(w,targetSlot);
                else if(targetSlot>=0&&openCanvasMode())selectOpenCanvasWindowToSlot(w,targetSlot);
                else selectFromPicker(w,targetCardId);
            }
        }).forWorkbench(this::recentAppsForPicker)
                .withPreferences(appPickerPreferences,next->{
                    if(ending||next==null||next.equals(appPickerPreferences))return;
                    appPickerPreferences=next;
                    saveMenuPreferences();
                })
                .withSavedCombinations(savedWorkspaces,this::openCombinationFromPicker)
                .withBatchAdd(targets->addAppsBatch(targets,hyperInsertAfterId,targetSlot));
        if(hyperTarget!=null)appPanel.replacingWindow(hyperTarget.name,draft.targets());
        else if(targetCardId!=null){
            for(AppWindow w:windows)if(slots.card(w.id).id.equals(targetCardId)){appPanel.replacing(cardName(w));break;}
        }
        else if(parallelMode()&&targetSlot<0&&parallelTiles.rotationTarget()!=null){
            AppWindow target=parallelWindowForCard(parallelTiles.rotationTarget());
            if(target!=null)appPanel.replacing(cardName(target));
        }
        else if((parallelMode()&&targetSlot<0&&!parallelTiles.allPinned()&&parallelTiles.needsReplacementTarget(null))
                ||(openCanvasMode()&&openCanvas.size()==OpenCanvasSession.MAX_VISIBLE))appPanel.replacingAny();
        showAppPanel(appPanel,true);
    }
    private void showAppPanel(AppPanel panel,boolean loadCombinations){
        cancelTapRecovery();
        if(externalStageActive())externalPresenter.preparePicker(panel);
        activeDialog=panel;
        if(externalPresenter!=null)externalPresenter.syncDragPriority();
        if(loadCombinations)persistence.library(library->{
            if(ending||isFinishing()||isDestroyed())return;
            savedWorkspaces=library.saved;
            if(appPanel==panel&&panel.isShowing())panel.updateSavedCombinations(savedWorkspaces);
        },error->{});
        syncParallelEdgeGesture();
        panel.setOnDismissListener(d->{if(activeDialog==panel)activeDialog=null;if(appPanel==panel)appPanel=null;recoverAfterDialog();});
        panel.show();backGesture.watchDialog(panel);
        // A panel in the Presentation has no IME window of its own. Drop the covered app's
        // input connection even if Android is still animating its keyboard onto the phone.
        if(panel.inHost()&&imeLayer!=null&&!externalPresenter.editingCompanionText()){
            imeLayer.rebind(()->{if(!ending&&!paused&&!stopped&&activeDialog==null)focusCurrent();});
        }
        focusPicker();updateDockHold();
    }
    private void closeParallelCard(String cardId){
        for(AppWindow w:new ArrayList<>(windows)){
            WorkspaceCard card=slots.card(w.id);
            if(card!=null&&card.id.equals(cardId))remove(w);
        }
    }
    private void focusCurrent(){if(externalPicker||railPresentationBlocked())return;if(activeDialog!=null&&activeDialog.isShowing())focusPicker();else focusInputTarget();}
    private void recoverAfterDialog(){
        if(externalPresenter!=null)externalPresenter.syncDragPriority();
        if(presentation.immersive()||gestureBarHidden)syncSystemBars();
        updateDockHold();
        syncParallelEdgeGesture();
        if(externalPresenter!=null&&externalPresenter.hasPendingDraft())focusPicker();
        else focusCurrent();
        scheduleLoads();syncRailActivity();updateSecureWindowBanner();
    }
    private void changed(){
        refreshDock();memoryGeneration++;saveState();if(appPanel!=null)appPanel.refresh();renderMemory();
        if(desktopTrayMemoryActive())refreshDesktopTrayMemory();
        if(oneStepMode()&&oneStepController!=null)oneStepController.syncWindows();
        if(presentation.immersive()||presentation.stageEnlarged()||layoutDirty)main.post(this::relayout);
        scheduleMemory(MemorySamplingPolicy.Trigger.CHANGED,false);syncRailActivity();syncTransferCatchers();
    }
    private MemorySamplingPolicy memoryPolicy(){
        boolean detail=memoryDialog!=null&&memoryDialog.isShowing();
        // StageMenu displays local ActivityManager.getMemoryInfo() directly; only invoke
        // shell-side dumpsys meminfo subprocesses when Memory Details is open (or local info fails).
        boolean summary=stageMenuDialog!=null&&stageMenuDialog.isShowing()&&systemMemoryKb()[1]<=0;
        memorySampling.update(summary,detail,stopped,ending);return memorySampling;
    }
    private void scheduleMemory(MemorySamplingPolicy.Trigger trigger,boolean changed){
        main.removeCallbacks(memoryTick);long delay=memoryPolicy().delay(trigger,changed);if(delay>=0)main.postDelayed(memoryTick,delay);
    }
    private void sampleMemory(){
        if(!memoryPolicy().active()||sampling||service==null)return;
        if(loads.busy()){scheduleMemory(MemorySamplingPolicy.Trigger.LOAD_BUSY,false);return;}sampling=true;int generation=memoryGeneration;IWorkbenchService remote=service;
        sampler.execute(()->{Bundle result;try{result=remote.liveMemory(session);}catch(Exception error){result=new Bundle();}
            Bundle received=result;main.post(()->{sampling=false;memoryReport=received;renderMemory();
                scheduleMemory(MemorySamplingPolicy.Trigger.COMPLETE,generation!=memoryGeneration);});});
    }
    private static String memorySize(long kb){
        if(kb<0)return "暂不可用";
        return kb>=1024*1024?String.format(java.util.Locale.ROOT,"%.2f GB",kb/1048576d):Math.round(kb/1024d)+" MB";
    }
    private Bundle memoryUsage(){return memoryReport==null?null:memoryReport.getBundle("usage");}
    private long memoryTotal(){Bundle values=memoryUsage();if(values==null)return -1;long sum=0;boolean any=false;
        List<String> keys=new ArrayList<>();keys.add(MemorySampler.HOST);keys.add(MemorySampler.HELPER);
        for(AppWindow w:windows)keys.add(ComponentName.unflattenFromString(w.component).getPackageName());
        for(String key:keys){long value=values.getLong(key,-1);if(value>=0){sum+=value;any=true;}}
        return any?sum:-1;
    }
    private boolean memoryComplete(){Bundle values=memoryUsage();if(values==null)return false;
        if(values.getLong(MemorySampler.HOST,-1)<0||values.getLong(MemorySampler.HELPER,-1)<0)return false;
        for(AppWindow w:windows)if(values.getLong(ComponentName.unflattenFromString(w.component).getPackageName(),-1)<0)return false;
        return memoryReport.getBoolean("complete");
    }
    private long[] systemMemoryKb(){
        android.app.ActivityManager am=getSystemService(android.app.ActivityManager.class);
        if(am!=null){
            android.app.ActivityManager.MemoryInfo info=new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            if(info.totalMem>0)return new long[]{Math.max(0,info.availMem/1024),info.totalMem/1024};
        }
        if(memoryReport!=null)return new long[]{memoryReport.getLong("availableKb",-1),memoryReport.getLong("deviceKb",-1)};
        return new long[]{-1,-1};
    }
    private void renderMemory(){
        boolean menuVisible=stageMenuDialog instanceof WorkbenchDialog&&stageMenuDialog.isShowing();
        boolean detailActive=memoryPolicy().active();
        if(!menuVisible&&!detailActive)return;
        long[] systemMemory=systemMemoryKb();
        if(menuVisible)
            StageMenu.updateMemorySummary((WorkbenchDialog)stageMenuDialog,StageMenuPresentation.memorySummary(systemMemory[0],systemMemory[1],memoryReport!=null));
        if(!detailActive)return;
        long total=memoryTotal();
        if(memoryRows!=null){
            memoryRows.removeAllViews();
            addMemoryRow("系统可用 / 总内存",systemMemory[0]>=0&&systemMemory[1]>0?memorySize(systemMemory[0])+" / "+memorySize(systemMemory[1]):"暂不可用");
            addMemoryRow("工作台与已加入应用",total<0?"暂不可用":"约 "+memorySize(total));
            Bundle usage=memoryUsage();addMemoryRow("纸飞工作台",usage==null?"暂不可用":memorySize(usage.getLong(MemorySampler.HOST,-1)));
            addMemoryRow("内置服务",usage==null?"暂不可用":memorySize(usage.getLong(MemorySampler.HELPER,-1)));
            for(int i=0;i<slots.size();i++)for(AppWindow w:windows)if(slots.slotOf(w.id)==i)addMemoryRow(w.name+(i==0?" · 主窗":""),usage==null?"暂不可用":memorySize(usage.getLong(ComponentName.unflattenFromString(w.component).getPackageName(),-1)));
        }
        if(BuildConfig.DEBUG&&memoryReport!=null){
            org.json.JSONObject report=new org.json.JSONObject();try{report.put("totalKb",total).put("availableKb",systemMemory[0]).put("deviceKb",systemMemory[1]).put("complete",memoryComplete()).put("durationMs",memoryReport.getLong("durationMs")).put("cached",memoryReport.getBoolean("cached"));Bundle usage=memoryUsage();if(usage!=null)for(String key:usage.keySet())report.put(key,usage.getLong(key));}catch(Exception ignored){}
            getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("memory_report",report.toString()).apply();
        }
    }
    private void addMemoryRow(String name,String value){addMetricRow(memoryRows,name,value,WorkbenchUi.ACCENT);}
    private void addMetricRow(LinearLayout container,String name,String value,int valueColor){
        if(container==null)return;
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(14),dp(12),dp(14));
        TextView label=WorkbenchUi.text(this,name,14,WorkbenchUi.INK);label.setSingleLine();label.setEllipsize(android.text.TextUtils.TruncateAt.END);row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        TextView amount=WorkbenchUi.text(this,value,14,valueColor);amount.setFontFeatureSettings("tnum");amount.setPadding(dp(12),0,0,0);row.addView(amount);container.addView(row);
    }
    private ExecutorService powerSamplerExecutor(){
        if(ending||isDestroyed())return null;
        if(powerSampler==null)powerSampler=Executors.newSingleThreadExecutor();
        return powerSampler;
    }
    private boolean powerMonitoringActive(){
        boolean menuShowing=stageMenuDialog!=null&&stageMenuDialog.isShowing();
        boolean detailShowing=memoryDialog!=null&&memoryDialog.isShowing();
        return PowerMonitorPolicy.active(menuShowing,detailShowing,
                powerOverlayEnabled||desktopTrayPowerActive(),paused,stopped,ending);
    }
    private void stopPowerSampling(){
        powerSampleGeneration++;
        main.removeCallbacks(powerTick);
    }
    private void schedulePower(boolean immediate){
        main.removeCallbacks(powerTick);
        long delay=PowerMonitorPolicy.nextDelayMs(powerMonitoringActive(),immediate);
        if(delay>=0&&!powerSampling)main.postDelayed(powerTick,delay);
    }
    private void samplePower(){
        if(!powerMonitoringActive()||powerSampling)return;
        ExecutorService executor=powerSamplerExecutor();
        if(executor==null||executor.isShutdown())return;
        powerSampling=true;
        int generation=powerSampleGeneration;
        try{
            executor.execute(()->{
                PowerMonitorPolicy.RawSample raw=null;
                try{
                    raw=PowerSampler.sample(StageActivity.this);
                }catch(RuntimeException ignored){
                }finally{
                    PowerMonitorPolicy.RawSample sample=raw;
                    main.post(()->{
                        powerSampling=false;
                        if(ending)return;
                        boolean stale=generation!=powerSampleGeneration;
                        if(!stale){
                            powerMonitor.record(sample!=null?sample:PowerMonitorPolicy.RawSample.UNAVAILABLE);
                            renderPower();
                        }
                        schedulePower(PowerMonitorPolicy.shouldResampleImmediately(stale,powerMonitoringActive()));
                    });
                }
            });
        }catch(RuntimeException error){
            powerSampling=false;
            if(powerMonitoringActive()&&!executor.isShutdown())schedulePower(false);
        }
    }
    private void renderPower(){
        PowerMonitorPolicy.Snapshot snap=powerMonitor.latest();
        desktopPowerSummary=PowerMonitorPolicy.compactSummary(snap);
        if(powerOverlay!=null&&powerOverlayEnabled)powerOverlay.render(snap);
        if(desktopMode()&&desktopController!=null){
            int visibleCount=0;
            for(AppWindow w:windows)if(!w.removed&&desktop.visible(w.windowId))visibleCount++;
            desktopController.updateStatus(desktop.size(),visibleCount,desktopPowerSummary);
            if(desktopTrayVisible()){
                DesktopTrayPolicy.PowerBrief powerBrief=DesktopTrayPolicy.formatPower(snap);
                desktopController.updateTrayPower(powerBrief);
                if(desktopTrayPopup!=null)desktopTrayPopup.updatePower(powerBrief);
                if(desktopTrayMemoryActive())refreshDesktopTrayMemory();
            }
        }
        if(stageMenuDialog instanceof WorkbenchDialog&&stageMenuDialog.isShowing()){
            StageMenu.updatePowerSummary((WorkbenchDialog)stageMenuDialog,
                    PowerMonitorPolicy.compactSummary(snap),PowerOverlayView.textColorFor(snap));
        }
        if(powerRows!=null){
            powerRows.removeAllViews();
            addMetricRow(powerRows,"实时整机功耗",PowerMonitorPolicy.detailPowerValue(snap),
                    snap.powerState==PowerMonitorPolicy.PowerState.CHARGING?PowerOverlayView.COLOR_CHARGING:WorkbenchUi.ACCENT);
            addMetricRow(powerRows,"电池温度",PowerMonitorPolicy.detailTemperatureValue(snap),
                    PowerOverlayView.textColorFor(snap));
            if(snap.hasCurrentAndVoltage()){
                addMetricRow(powerRows,"电流 / 电压",PowerMonitorPolicy.detailElectricalValue(snap),WorkbenchUi.MUTED);
            }
        }
    }
    private void setPowerOverlayEnabled(boolean enabled,boolean announce){
        if(powerOverlayEnabled==enabled)return;
        powerOverlayEnabled=enabled;
        syncPowerOverlay();
        saveMenuPreferences();
        syncSideSecondaryAction();
        if(!powerMonitoringActive())stopPowerSampling();
        else schedulePower(true);
        scheduleDesktopTrayMemory();
        if(announce)notice(enabled?"已开启功耗浮标（可拖动）":"已关闭功耗浮标");
    }
    private void syncPowerOverlay(){
        if(powerOverlay==null)return;
        boolean visible=powerOverlayEnabled&&!ending;
        powerOverlay.setVisibility(visible?View.VISIBLE:View.GONE);
        if(visible){
            positionPowerOverlay();
            powerOverlay.render(powerMonitor.latest());
        }
    }
    private void positionPowerOverlay(){
        if(powerOverlay==null||scene==null||scene.getWidth()==0||scene.getHeight()==0)return;
        float uiDensity=getResources().getDisplayMetrics().density;
        float spatialMapW=spatialMode()&&board!=null?board.mapVisibleWidthDp():0f;
        StageChromePolicy.GlobalControl ctrl=globalControl();
        boolean rightStageBarTop=ctrl==StageChromePolicy.GlobalControl.STAGE_BAR&&style.railRight&&!isStageBarBottom();
        boolean rightTopHub=StageChromePolicy.floatingHubAtTopRight(ctrl,
                floatingHub!=null?floatingHub.config():floatingHubConfig);
        float rightOccupiedDp=rightStageBarTop?railWidth()/Math.max(1f,uiDensity)
                :rightTopHub&&(floatingHub!=null)?floatingHub.cornerDockReserveWidthPx()/Math.max(1f,uiDensity):0f;
        float rightInset=dp(StageChromePolicy.powerOverlayRightInsetDp(
                workspaceMode(),spatialMapW>0f,spatialMapW,rightStageBarTop||rightTopHub,rightOccupiedDp));
        float topRailDp=workspaceMode()==WorkspaceMode.STAGE&&topRail()&&!railHidden()
                ?presentedRailBottom()/Math.max(1f,uiDensity):0f;
        float oneStepHeaderDp=oneStepMode()&&oneStepController!=null&&oneStepController.isOpen()
                ?oneStepController.layout().headerBounds().height()/Math.max(1f,uiDensity):0f;
        float top=dp(StageChromePolicy.powerOverlayTopInsetDp(workspaceMode(),topRailDp,oneStepHeaderDp,presentation.immersive()));
        if(presentation.immersive()){
            WindowInsets insets=scene.getRootWindowInsets();
            if(insets!=null){
                int cutoutTop=WindowCompat.displayCutoutInsetsIgnoringVisibility(insets).top;
                if(cutoutTop>0)top=Math.max(top,cutoutTop+dp(4));
            }
        }
        float safeRight=Math.max(dp(16),scene.getWidth()-rightInset);
        powerOverlay.setSafeBounds(dp(8),top,safeRight,scene.getHeight()-dp(8));
    }
    private void showMemory(){
        showMemory(null,null);
    }
    private void showMemory(View anchor,Runnable onBack){
        if(ending)return;WorkbenchDialog dialog=new WorkbenchDialog(this,"内存与功耗","功耗每 2 秒 · 内存每 15 秒更新",480).panelSurface();
        if(anchor!=null)dialog.anchoredTo(anchor);
        if(onBack!=null)dialog.backAction("主菜单",onBack);
        powerRows=WorkbenchUi.column(dialog.getContext());dialog.body.addView(powerRows);
        LinearLayout overlayGroup=dialog.settingsGroup("右上角功耗浮标","屏幕右上角");
        dialog.switchRowLive(overlayGroup,WorkbenchIcon.Kind.LIVE,"常驻功耗浮标",
                "在工作台角落悬浮显示功耗与温度，支持拖动（拨动即时生效）",powerOverlayEnabled,false,
                isChecked->setPowerOverlayEnabled(isChecked,false));
        dialog.divider();
        memoryRows=WorkbenchUi.column(dialog.getContext());dialog.body.addView(memoryRows);dialog.divider();
        TextView note=WorkbenchUi.text(dialog.getContext(),"功耗为整机电池端估算（含屏幕与系统），受机型电流精度及充放电状态影响；按需低频采样，关闭后不占后台。内存按进程 PSS 估计，包含应用原有内存。",12,WorkbenchUi.MUTED_READABLE);note.setPadding(dp(12),0,dp(12),dp(8));note.setLineSpacing(0f,1.2f);dialog.body.addView(note);
        dialog.action(onBack!=null?"返回主菜单":"完成",false,()->{if(onBack!=null)dialog.runAfterDismiss(onBack);else dialog.dismiss();});
        memoryDialog=dialog;showWorkbenchDialog(dialog);renderMemory();renderPower();scheduleMemory(MemorySamplingPolicy.Trigger.OPEN,false);schedulePower(true);
    }
    private ColdCardFrames.Key frameKey(AppWindow w){
        return new ColdCardFrames.Key(draft.snapshot().id,slots.card(w.id).id,
                new AppTarget(w.windowId,w.component,w.userId));
    }
    private void discardProtectedFrames(AppWindow w){
        ColdCardFrames.cache.forgetPackage(w.userId,w.packageName);
        for(AppWindow member:windows){
            if(member.userId==w.userId&&member.packageName.equals(w.packageName))member.cover.preview(null);
        }
    }
    private void discardExitFrame(AppWindow w){
        w.cancelColdHandoff();
        w.cover.preview(null);
        if(slots.card(w.id)!=null)ColdCardFrames.cache.forget(frameKey(w));
    }
    private void retainExitFrames(){
        if(draft==null||workspaceMode()!=WorkspaceMode.STAGE||worker.isShutdown())return;
        int remaining=ColdCardFrames.LIMIT;
        for(AppWindow w:windows){
            if(!w.ready||w.removed||w.closing||slots.card(w.id)==null)continue;
            ColdCardFrames.Key key=frameKey(w);
            ColdCardFrames.cache.forget(key);
            if(w.failed||w.frames==0||w.returningToSystem||remaining==0||w.secureWindow.previewTicket()<0)continue;
            ColdCardFrames.Frame retained=w.railPreview==null?null:w.railPreview.retainedFrame();
            if(retained==null&&(w.activeSurface==null||w.activityPaused))continue;
            remaining--;
            ColdCardFrames.capture(key,retained,w.activeSurface,w.canvasWidth,w.canvasHeight,w.secureWindow,worker,main);
        }
    }
    private void leave(){leave(null);}
    private void leave(Runnable afterClose){
        if(ending)return;
        if(!stageReclaimPending&&!stageSurfacesParked)retainExitFrames();
        ending=true;syncTouchLayer();release(afterClose);
        if(afterClose==null)finish();
    }
    private volatile boolean legacyCloseDisconnected;
    private boolean localHandoffPending;
    private android.view.ViewTreeObserver.OnPreDrawListener pictureExitFrame;
    private void retainPictureExitFrame(){
        if(scene==null||paused||stopped||externalStageActive()||!scene.isAttachedToWindow())return;
        for(AppWindow w:windows){
            if(!w.pictureRestoreAvailable||!w.ready||w.activityPaused||w.removed||!w.isShown()
                    ||SecureWindowPolicy.isProtected(w.secureWindow.kind()))continue;
            // A PiP video surface can clear one frame before the virtual display detaches.
            // Keep the already composed host buffer for the exit transition. No readback.
            long start=SystemClock.uptimeMillis();
            pictureExitFrame=()->{
                if(StagePresentation.retainExitFrame(ending,stopped,isChangingConfigurations(),
                        SystemClock.uptimeMillis()-start))return false;
                releasePictureExitFrame();
                return true;
            };
            scene.getViewTreeObserver().addOnPreDrawListener(pictureExitFrame);
            return;
        }
    }
    private void releasePictureExitFrame(){
        if(pictureExitFrame==null)return;
        scene.getViewTreeObserver().removeOnPreDrawListener(pictureExitFrame);
        pictureExitFrame=null;
    }
    private void returnHome(){
        beforeLocalSceneDetach(this::returnHomeAfterHandoff);
    }
    private void beforeLocalSceneDetach(Runnable done){
        if(ending||localHandoffPending)return;
        if(started&&!paused&&!stopped&&!externalStageActive()&&anyDisplayMirrorActive){
            // Fill the SurfaceView holes before stopping the outgoing displays or
            // reparenting the scene onto a different screen.
            LiveDisplayMirror first=null;
            for(AppWindow w:windows){
                if(w.mirror==null||!w.mirror.isActive())continue;
                if(first==null)first=w.mirror;
                else w.mirror.handOffToTexture();
            }
            if(first!=null){
                localHandoffPending=true;
                first.beforeMove(()->{
                    localHandoffPending=false;
                    if(!ending&&!isDestroyed()&&!isFinishing()&&!paused&&!stopped)done.run();
                });
                return;
            }
        }
        done.run();
    }
    private void returnHomeAfterHandoff(){
        legacyCloseDisconnected=false;
        Intent home=getPackageManager().getLaunchIntentForPackage(getPackageName());
        if(home==null){leave();return;}
        home.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // Before first launch there is no member task to hand back. A stalled
        // helper must not delay navigation. release() still closes our token.
        if(!started&&windows.isEmpty()){
            startActivity(home);
            leave();
            return;
        }
        // Keep the client alive in every layout until the service confirms handoff.
        // A failed close needs its original views and session to recover safely.
        if(!PlatformCapabilities.supportsWindowTransactions(android.os.Build.VERSION.SDK_INT)){
            leave(()->completeLegacyReturnHome(home,0));
            return;
        }
        retainPictureExitFrame();
        leave(()->main.post(()->{
            if(isDestroyed()||isFinishing())return;
            if(!paused&&!stopped)startActivity(home);
            finish();
        }));
    }
    private void completeLegacyReturnHome(Intent home,int attempts){
        main.post(()->{
            if(isDestroyed())return;
            if(legacyCloseDisconnected
                    || PlatformCapabilities.shouldLaunchHomeAfterLegacyClose(true,!paused&&!stopped)){
                try{startActivity(home);}catch(RuntimeException ignored){}
                finish();
                return;
            }
            if(attempts<80){
                main.postDelayed(()->completeLegacyReturnHome(home,attempts+1),25);
            }else{
                finish();
            }
        });
    }
    private void returnHomeFailed(IWorkbenchService remote,LiveStageCleanup.SessionOwnership ownership,String result){
        main.post(()->{
            if(isDestroyed())return;
            ending=false;
            releasePictureExitFrame();
            LiveStageCleanup.SessionOwnership effective=remote!=service
                    ?LiveStageCleanup.SessionOwnership.sessionEnded()
                    :ownership;
            recoverAfterFailedClose(effective);
            if(!paused&&!stopped)resumeStageUi(false);else syncTouchLayer();
            if(!paused&&!stopped)Toast.makeText(this,LiveStageCleanup.PINNED_TASK_BLOCKED.equals(result)
                    ?LiveStageCleanup.PINNED_TASK_BLOCKED:"无法安全交还应用任务，请重试",Toast.LENGTH_LONG).show();
        });
    }
    private LiveStageCleanup.SessionOwnership verifySessionOwnership(IWorkbenchService remote){
        if(remote==null)return LiveStageCleanup.SessionOwnership.sessionEnded();
        try{
            Bundle state=remote.liveStageWindows(session);
            if(state==null)return LiveStageCleanup.SessionOwnership.unverified();
            return LiveStageCleanup.SessionOwnership.fromServiceReply(
                    state.containsKey("sessionActive"),
                    state.getBoolean("sessionActive",false),
                    state.getStringArray("windowIds"),
                    state.getIntArray("displayIds"));
        }catch(Exception|LinkageError error){
            android.util.Log.w("WorkbenchScene","Unable to verify live window ownership after failed close",error);
            return LiveStageCleanup.SessionOwnership.unverified();
        }
    }
    private void resetWindowLiveStateAfterCloseFailure(AppWindow w,int pendingCloseDisplay,boolean failed){
        if(failed)discardExitFrame(w);
        int oldDisplay=w.display;
        w.finishTouch();
        if(oldDisplay>=0){
            railActivity.forget(oldDisplay);
            stageSurfaceFailures.remove(oldDisplay);
        }
        w.setLiveDisplay(-1);
        if(miniProgramDisplay==oldDisplay&&oldDisplay>=0)syncAppRequestedOrientation();
        syncPlayerBrightness();
        w.pendingCloseDisplay=pendingCloseDisplay;
        w.ready=false;
        w.requested=false;
        w.failed=failed;
        w.retrying=false;
        w.launchAuthorized=false;
        w.load=null;
        w.resetFrameCount();
        w.lastFrameTimestampNanos=0L;
        w.minValidFrameNanos=0L;
        w.postReclaimPending=false;
        w.postReclaimFrameAfterNanos=0L;
        w.sawDeferredZeroTimestampFrame=false;
        w.backingProtectionGeneration++;
        w.activityPaused=false;
        w.pauseFrameGate.reset();
        w.pauseEscapeGuard.onResumedOrReset();
        w.resetWakeState();
        w.wakeCoverShown=false;
        w.frameTimedOut=false;
        w.emptyReleaseOnly=false;
        w.clearRailFrame();
        w.pendingPhysicalReturn=false;
        w.clearFullscreenPreview();
        if(w.inputResize!=null)w.inputResize.obsolete=true;
        w.canvasRevision++;
        w.canvasCommits.clear();
        w.directRotation.clear();
        w.requestedCanvas=null;
        w.inputResize=null;
        w.bufferEdge=0;
        w.canvasStale=false;
        w.railRotationPending=false;
        w.imeResize.clear();
        w.fullscreenCanvasFailed=false;
        w.reflowAfterOpen=false;
        w.portraitLayout.reset();
        w.portraitSourceValid=false;
        w.portraitImeKnown=false;
        w.portraitImeVisible=false;
        w.portraitProbedAt=0;
        canvasBudget.release(w.id);
        w.qualityChosen=false;
        w.plannedBufferEdge=0;
        if(parallelFocus==w)parallelFocus=null;
        selection.cancel(w.id);
        w.sizeRenderTarget();
        w.syncTextureOpacity();
    }
    private void reconnectReleasedWindow(AppWindow w){
        resetWindowLiveStateAfterCloseFailure(w,-1,false);
        boolean autoLoad=w.available&&shouldAutoLoad(w);
        w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(w.available,autoLoad));
        if(!w.available)w.failed=true;
        else if(autoLoad)ensureWindowLoading(w,slots.primaryCard(w.id));
        w.syncTextureOpacity();
    }
    private void recoverAfterFailedClose(LiveStageCleanup.SessionOwnership ownership){
        focusGate.invalidate();
        railActivity.invalidate();
        railActivityFailed=false;
        // The service can keep a window whose resize reply arrived while ending.
        // Invalidate the old batch before clearing any view that can re-enable input.
        ++canvasGeneration;
        resizing=false;
        // A preview cancelled before dispatch leaves only the layout request behind.
        boolean pendingStageLayout=layoutDirty&&workspaceMode()==WorkspaceMode.STAGE&&!externalStageActive();
        boolean resetAny=false;
        for(AppWindow w:windows){
            LiveStageCleanup.ClientWindowState state=new LiveStageCleanup.ClientWindowState(
                    w.windowId,w.display,w.pendingCloseDisplay,w.ready,w.requested,w.failed,
                    w.load!=null,w.activeSurface!=null,w.available,w.removed||w.closing);
            LiveStageCleanup.WindowRecovery recovery=LiveStageCleanup.planWindowRecovery(state,ownership);
            boolean interrupted=w.canvasCommits.cancelForRecovery(w.requestedCanvas!=null,
                    w.inputResize!=null||w.fullscreenPreview!=null||w.resizeVeilUpdate!=null);
            if(interrupted){
                if(w.inputResize!=null)w.inputResize.obsolete=true;
                w.canvasRevision++;
                w.directRotation.clear();
                w.inputResize=null;
                w.requestedCanvas=null;
                w.clearFullscreenPreview();
                w.clearResizeVeil(null);
            }
            if(recovery.needsCanvasReplan(interrupted,pendingStageLayout)){
                if(interrupted)w.sizeRenderTarget();
                replanAfterClose=true;
            }
            switch(recovery.action){
                case IGNORE:
                    break;
                case KEEP_READY:
                    w.load=null;
                    w.pendingCloseDisplay=-1;
                    w.activityPaused=false;
                    w.pauseEscapeGuard.onResumedOrReset();
                    w.clearRailFrame();
                    stageSurfaceFailures.remove(w.display);
                    break;
                case KEEP_EXISTING_UNREADY:
                    if(w.display>=0&&w.display!=recovery.serverDisplayId){
                        railActivity.forget(w.display);
                        stageSurfaceFailures.remove(w.display);
                    }
                    w.setLiveDisplay(recovery.serverDisplayId);
                    w.pendingCloseDisplay=-1;
                    w.requested=true;
                    w.ready=false;
                    w.load=null;
                    w.activityPaused=false;
                    w.pauseEscapeGuard.onResumedOrReset();
                    w.clearRailFrame();
                    stageSurfaceFailures.remove(recovery.serverDisplayId);
                    if(!w.failed&&shouldAutoLoad(w)){
                        w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(w.available,true));
                        ensureWindowLoading(w,slots.primaryCard(w.id));
                    }else if(!w.failed){
                        w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(w.available,false));
                    }else if(w.cover.getVisibility()!=View.VISIBLE){
                        w.cover.showStatus("连接中断 · 点按重试");
                    }
                    w.syncTextureOpacity();
                    break;
                case RESET_RELEASED:
                    resetAny=true;
                    reconnectReleasedWindow(w);
                    break;
                case RESET_SESSION_ENDED:
                    resetAny=true;
                    resetWindowLiveStateAfterCloseFailure(w,-1,true);
                    w.cover.showStatus(w.available?"连接状态已变化 · 点按重试":RailLazyLoadPolicy.waitingStatus(false,false));
                    w.syncTextureOpacity();
                    break;
                case MARK_UNVERIFIED_RETRY:
                    resetAny=true;
                    resetWindowLiveStateAfterCloseFailure(w,recovery.pendingCloseDisplayId,true);
                    w.cover.showStatus(w.available?"窗口状态未确认 · 点按重试":RailLazyLoadPolicy.waitingStatus(false,false));
                    w.syncTextureOpacity();
                    break;
                case KEEP_UNOPENED:
                    w.load=null;
                    if(!w.failed&&LiveStageCleanup.shouldAutoLoadUnopened(ownership)&&shouldAutoLoad(w)){
                        ensureWindowLoading(w,slots.primaryCard(w.id));
                    }
                    break;
            }
        }
        if(resetAny)finishSplitPreview();
        updateTitle();
        refreshDock();
        // A failed handoff can leave the original session attached with no new open callback.
        if(externalPresenter!=null&&ownership!=null&&ownership.status==LiveStageCleanup.OwnershipStatus.VERIFIED_ACTIVE){
            externalPresenter.onSessionReady();
        }
    }
    // Switching focus does not necessarily change the set of windows requesting screen-on.
    private void syncFocusedScreenOn(){
        if(screenOnMode==ScreenOnMode.PRIMARY&&screenOnDisplays.length>0)syncKeepScreenOn();
    }
    private boolean hasVisibleScreenOnRequest(){
        if(switchingDefinition||screenOnDisplays.length==0)return false;
        if(screenOnMode==ScreenOnMode.PRIMARY){
            AppWindow w=inputTarget();
            return w!=null&&w.ready&&!w.removed&&!w.closing&&!w.activityPaused&&w.activeSurface!=null
                    &&ScreenOnPolicy.requested(screenOnDisplays,w.display);
        }
        for(AppWindow w:windows){
            if(!w.ready||w.removed||w.closing||w.activityPaused||w.activeSurface==null)continue;
            if(parallelMode()){
                if(parallelTile(w)<0)continue;
            }else if(hyperMode()){
                if(!isHyperWindowOnScreen(w.windowId))continue;
            }else if(desktopMode()){
                if(!desktop.visible(w.windowId))continue;
            }else if(spatialMode()){
                if(!spatial.isVisible(w.windowId)||spatial.preview())continue;
            }else if(openCanvasMode()){
                if(openCanvasSlot(w)<0||w.parallelHidden)continue;
            }else if(!slots.primaryCard(w.id)&&!oneStepVideo.owns(w.id)){
                boolean oneStep=oneStepMode()&&oneStepController!=null;
                int slotIndex=oneStep?oneStepSlot(w):-1;
                int maxSide=oneStep?oneStepController.sideSlotCount():0;
                float progress=oneStep?oneStepController.openProgress():1f;
                if(!ScreenOnPolicy.isSideWindowVisibleForScreenOn(oneStep,isWindowKeptActive(w),railHidden(),
                        iconRail(),w.clipApplied&&w.cachedClip.isEmpty(),slotIndex,maxSide,progress))continue;
            }
            if(ScreenOnPolicy.requested(screenOnDisplays,w.display))return true;
        }
        return false;
    }
    private float appliedBrightness=PlayerBrightness.SYSTEM;
    private void syncPlayerBrightness(){
        AppWindow w=paused||stopped||ending||switchingDefinition||externalStageActive()?null:inputTarget();
        boolean valid=w!=null&&w.ready&&!w.removed&&!w.closing&&!w.activityPaused&&w.activeSurface!=null;
        float value=playerBrightness.retainOnly(valid?w.display:-1);
        if(value==appliedBrightness)return;
        android.view.Window window=getWindow();
        if(window==null)return;
        WindowManager.LayoutParams attributes=window.getAttributes();
        attributes.screenBrightness=value;
        window.setAttributes(attributes);
        appliedBrightness=value;
    }
    private void syncKeepScreenOn(){
        syncPlayerBrightness();
        boolean foreground=!paused&&!stopped&&!ending;
        boolean keepOn=ScreenOnPolicy.shouldKeepOn(foreground,screenOnMode,
                foreground&&screenOnMode!=ScreenOnMode.ALWAYS&&hasVisibleScreenOnRequest());
        if(keepScreenOnApplied==keepOn)return;
        android.view.Window window=getWindow();
        if(window==null)return;
        keepScreenOnApplied=keepOn;
        if(keepOn)window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private void release(){release(null);}
    private void release(Runnable afterClose){
        main.removeCallbacks(startupTimeout);
        if(entryStatus!=null)entryStatus.cancelTimers();
        if(externalPresenter!=null)externalPresenter.onSessionReset();
        clearNotifications();
        hyperResize.cancel();
        scrollLink.clear();
        TransferRelayHub.invalidate(transferController);
        if(transferController!=null)transferController.endSession();
        selection.clear();
        syncKeepScreenOn();
        dismissDockInteraction();
        unregisterScreenOffUnlockReceiver();
        screenOffPaused=false;screenOffCycle=null;
        main.removeCallbacks(relaxRefreshRate);
        main.removeCallbacks(portraitTick);main.removeCallbacks(checkInputStatusTask);portraitHint.hide();secureWindowBanner.hide();imeCompatBanner.hide();
        railActivity.invalidate();keyboard.release(service,session);stopAnimation();main.removeCallbacks(armRailDrag);loads.clear(android.os.SystemClock.uptimeMillis());main.removeCallbacks(loadTick);main.removeCallbacks(memoryTick);stopPowerSampling();saveState();if(persistence!=null)persistence.flushCurrent();
        if(sceneDiagnostics!=null)sceneDiagnostics.flush();
        if(activeDialog!=null&&activeDialog.isShowing())activeDialog.dismiss();
        for(AppWindow w:windows){
            if(w.inputResize!=null)w.inputResize.obsolete=true;
            w.cancelTouch();w.resetWakeState();w.pendingPhysicalReturn=false;w.releaseMirror();
        }
        IWorkbenchService remote=service;
        if(remote!=null&&!worker.isShutdown()){
            worker.execute(()->{
                boolean closeSucceeded=false;
                String result=null;
                try{
                    result=remote.closeLiveStage(session);
                    closeSucceeded=PlatformCapabilities.isLegacyCloseComplete(result,false);
                }
                catch(android.os.RemoteException disconnected){legacyCloseDisconnected=true;closeSucceeded=true;}
                catch(Exception ignored){}
                if(afterClose!=null){
                    if(closeSucceeded)afterClose.run();
                    else returnHomeFailed(remote,verifySessionOwnership(remote),result);
                }
            });
        }else if(afterClose!=null){
            afterClose.run();
        }
    }
    private void syncAllTextureOpacity(){
        for(AppWindow w:windows)w.syncTextureOpacity();
        syncDisplayMirrors();
    }
    private boolean isDisplayMirrorHostAvailable(){
        // The mode menu updates touch controls before the new pane geometry exists.
        // Never fetch a new corner radius for the previous layout during that pass.
        if(layoutDirty&&(hyperMode()||openCanvasMode()||presentedOpenCanvas!=null||parallelLayoutChanged))return false;
        return started&&!paused&&!stopped&&!ending&&!switchingDefinition&&!restoring&&!externalPicker
                &&!fullscreenMotion.active()&&!dockDragging&&movingWindow==null
                &&(ribbon==null||!hyperLift.active()&&!ribbon.moving())&&(canvasController==null||!canvasController.peekDragging())
                &&(hyperQuickNav==null||!hyperQuickNav.isActive())
                &&(canvasController==null||!canvasController.pinching())
                &&(openCanvasOverlay==null||!openCanvasOverlay.isPickingSlot()
                        &&!openCanvasOverlay.isDividerDragging()&&!openCanvasOverlay.isGrabberDragging())
                // A Dock refresh can arrive between a change of focus and the new layout.
                &&(!openCanvasMode()||canvasController!=null&&presentedOpenCanvas==canvasController.layout())
                &&(transferController==null||!transferController.isActiveOverlay())
                &&(oneStepController==null||!oneStepMode()||oneStepController.openProgress()==0f||oneStepController.openProgress()==1f)
                &&parallelDragWindow==null
                &&!stageBackgroundPrepared&&!stageSurfacesParked;
    }
    private boolean hasCardMotion(){
        return animating||frameMoving||lastFrameNanos!=0
                ||LiveMirrorPolicy.railInMotion(trackingRail,railDragArmed,railGesture.axis);
    }
    private boolean isDisplayMirrorResizing(){
        return resizing||canvasSettling()||(splitDivider!=null&&splitDivider.resizing())||parallelResizeAxis!=null;
    }
    private boolean isDisplayMirrorHostSettled(){
        return isDisplayMirrorHostAvailable()&&!hasCardMotion()&&!isDisplayMirrorResizing();
    }
    // Dialogs and scrims draw above the SurfaceView. Only a backdrop already recording
    // the TextureView needs to defer a new mirror until that backdrop closes.
    private boolean usesTextureBackdrop(){
        return backdropHost!=null&&backdropHost.scene.isFolderBackdropActive();
    }
    private boolean isFlatNonOverlappingWindow(AppWindow w){
        if(w==null||spatialMode()||desktopMode())return false;
        if(parallelMode())return !w.parallelHidden&&w!=parallelDragWindow;
        if(hyperMode())return isHyperWindowOnScreen(w.windowId)&&!ribbon.layout(false).isPartiallyOffScreen(w.windowId);
        if(openCanvasMode()){
            if(openCanvas.isOverview()||w.parallelHidden)return false;
            int slot=openCanvasSlot(w);
            if(slot<0)return false;
            OpenCanvasLayout oc=canvasController.layout();
            return !oc.isPeeking(slot)&&!oc.isThumbnail(slot);
        }
        WorkspaceCard card=slots==null?null:slots.card(w.id);
        return card!=null&&slots.primaryCard(w.id)&&!card.effectiveFreeform();
    }
    private boolean isDisplayMirrorEligible(AppWindow w){
        if(w==null||!mirrorDisplaySupported||android.os.Build.VERSION.SDK_INT<LiveMirrorPolicy.MIN_SDK)return false;
        if(w==editingSlice||w.region!=null||w.returningToSystem)return false;
        boolean flatNonOverlapping=isFlatNonOverlappingWindow(w);
        boolean coverVisible=w.cover!=null&&w.cover.getVisibility()==View.VISIBLE;
        boolean hasOverlayPreview=w.railPreview!=null||w.fullscreenPreview!=null||w.resizeVeilUpdate!=null;
        boolean pendingResize=w.requestedCanvas!=null||w.inputResize!=null;
        boolean windowInteractive=!w.removed&&!w.closing&&!w.failed&&!w.activityPaused&&!railNeedsResume(w);
        LiveMirrorPolicy.Inputs inputs=new LiveMirrorPolicy.Inputs(
                android.os.Build.VERSION.SDK_INT,
                mirrorDisplaySupported,
                w.display,
                w.ready&&w.frames>0,
                windowInteractive,
                coverVisible,
                hasOverlayPreview,
                pendingResize,
                stageSurfaceBlocksInput(w)||w.postReclaimPending||w.wakeGate.pending()||w.coldHandoff!=null,
                isDisplayMirrorHostSettled(),
                usesTextureBackdrop(),
                flatNonOverlapping,
                w.cropApplied,
                w.clipApplied,
                (float)w.tilt.value,
                w.getAlpha(),
                w.canvasWidth,
                w.canvasHeight,
                w.getScaleX(),
                w.getScaleY(),
                w.effectiveCornerRadiusPx());
        return LiveMirrorPolicy.shouldMirror(inputs);
    }
    private void deactivateAllDisplayMirrors(){
        if(!anyDisplayMirrorActive)return;
        if(backdropHost!=null)backdropHost.scene.setRailOverMirror(false);
        anyDisplayMirrorActive=false;
        for(AppWindow w:windows)w.deactivateMirror();
    }
    private void releaseAllDisplayMirrors(){
        anyDisplayMirrorActive=false;
        for(AppWindow w:windows)w.releaseMirror();
    }
    // Removing a SurfaceView can expose wallpaper for a frame before TextureView takes
    // over. During motion only retain existing attachments, never fetch or insert one.
    private boolean canRetainPrimaryMirrors(){
        return isDisplayMirrorHostAvailable()&&!floatingControlsMode()&&!usesTextureBackdrop()
                &&!resizing&&splitPreview==null
                &&(splitDivider==null||!splitDivider.resizing());
    }
    private boolean stationaryPrimaryMirror(AppWindow w){
        return w.mirror!=null&&w.mirror.isAttachedTo(w.display,w.canvasWidth,w.canvasHeight)
                &&!w.removed&&!w.closing&&!w.failed&&w.ready&&!w.activityPaused&&!w.railDragging
                &&w.requestedCanvas==null&&w.inputResize==null&&w.fullscreenPreview==null&&w.railPreview==null&&w.resizeVeilUpdate==null
                &&w!=editingSlice&&w.region==null&&!w.returningToSystem
                &&!w.cropApplied&&!w.clipApplied&&w.getAlpha()==1f&&w.cover.getVisibility()!=View.VISIBLE
                &&!stageSurfaceBlocksInput(w)&&!w.postReclaimPending&&!w.wakeGate.pending()
                &&isFlatNonOverlappingWindow(w)&&!railNeedsResume(w)
                &&LiveMirrorPolicy.stationaryPose(w.x,w.y,w.width,w.height,w.tilt,w.sweep,w.sweepY);
    }
    private void retainStationaryPrimaryMirrors(){
        if(!anyDisplayMirrorActive)return;
        if(!canRetainPrimaryMirrors()){deactivateAllDisplayMirrors();return;}
        anyDisplayMirrorActive=false;
        for(int i=0;i<windows.size();i++){
            AppWindow w=windows.get(i);
            if(w.mirror==null||!w.mirror.isEngaged())continue;
            if(w.mirror.awaitingMove()){anyDisplayMirrorActive=true;continue;}
            if(stationaryPrimaryMirror(w))anyDisplayMirrorActive=true;
            // Swapping split panes moves both mirrors. Cover their SurfaceView holes
            // with the next texture frame before retiring either mirror.
            else if(workspaceMode()==WorkspaceMode.STAGE&&slots.primaryCard(w.id)
                    &&slots.card(w.id).apps.size()>1&&(w.x.moving()||w.y.moving())
                    &&!w.closing&&!w.removed)
                w.mirror.handOffToTexture();
            else w.deactivateMirror();
        }
    }
    // canvasSettling() blocks the entire ribbon. When the last preview
    // clears, earlier panes also need a chance to reattach their mirrors.
    private boolean restoreRibbonMirrorsAfterResize(){
        if(!hyperMode()||resizing||canvasSettling())return false;
        syncDisplayMirrors();
        return true;
    }
    private void syncDisplayMirrors(){
        if(!mirrorDisplaySupported||android.os.Build.VERSION.SDK_INT<LiveMirrorPolicy.MIN_SDK){
            deactivateAllDisplayMirrors();
            return;
        }
        if(hasCardMotion()){
            retainStationaryPrimaryMirrors();
            return;
        }
        if(!isDisplayMirrorHostAvailable()||usesTextureBackdrop()){
            deactivateAllDisplayMirrors();
            return;
        }
        boolean anyActive=false;
        for(AppWindow w:windows){
            syncDisplayMirror(w);
            if(w.mirror!=null&&w.mirror.isEngaged())anyActive=true;
        }
        anyDisplayMirrorActive=anyActive;
    }
    private void syncDisplayMirror(AppWindow w){
        if(w==null||localHandoffPending)return;
        if(w.mirror!=null&&w.mirror.awaitingMove())return;
        if(hasCardMotion()&&canRetainPrimaryMirrors()&&stationaryPrimaryMirror(w))return;
        boolean eligible=isDisplayMirrorEligible(w);
        if(!eligible){
            if(w.mirror!=null){
                if(w.display<=0||w.activityPaused)w.mirror.releaseControl();
                else if((oneStepMode()||openCanvasMode()||parallelMode()||returningFromTiles)&&w.mirror.isEngaged())w.deactivateMirror();
                else if(!isFlatNonOverlappingWindow(w))w.mirror.releaseControl();
                else if(hyperMode())w.deactivateMirror();
                else w.mirror.sync(false,w.display,w.canvasWidth,w.canvasHeight,0f,null);
            }
            return;
        }
        if(w.mirror==null){
            w.mirror=new LiveDisplayMirror(this,w,w::setTextureCovered);
            w.mirror.setScreenshotFrame(externalScreenshotFrame);
        }
        if(!w.mirror.isEngaged()&&(hyperMode()&&!externalStageActive()
                ||workspaceMode()==WorkspaceMode.STAGE))
            w.mirror.keepTextureUntilAttached();
        float localRadius=mirrorCornerRadius(w);
        w.mirror.sync(true,w.display,w.canvasWidth,w.canvasHeight,localRadius,
                (displayId,radiusPx,generation)->requestDisplayMirror(w,displayId,radiusPx,generation));
        if(w.mirror.isEngaged())anyDisplayMirrorActive=true;
    }
    private float mirrorCornerRadius(AppWindow w){
        if(LiveMirrorPolicy.hostClipsCorners(hyperMode()&&!externalStageActive(),w.getClipToOutline(),style))
            return 0f;
        return LiveMirrorPolicy.localCornerRadiusPx(w.effectiveCornerRadiusPx(),w.getScaleX(),w.getScaleY());
    }
    private void requestDisplayMirror(AppWindow w,int displayId,float localCornerRadiusPx,int generation){
        IWorkbenchService remote=service;
        if(remote==null||ending||!mirrorDisplaySupported||worker.isShutdown())return;
        worker.execute(()->{
            android.view.SurfaceControl control=null;
            boolean hardFailure=false;
            try{
                control=remote.mirrorLiveDisplay(displayId,localCornerRadiusPx,session);
            }catch(android.os.RemoteException|SecurityException|LinkageError error){
                hardFailure=true;
            }catch(RuntimeException ignored){}
            final android.view.SurfaceControl fetched=control;
            final boolean permanentFailure=hardFailure;
            main.post(()->{
                if(ending||w.removed||w.closing||w.mirror==null||service!=remote){
                    if(fetched!=null)fetched.release();
                    return;
                }
                boolean currentRequest=w.mirror.isCurrentRequest(generation);
                if(fetched==null){
                    if(currentRequest){
                        if(permanentFailure){
                            mirrorDisplaySupported=false;
                            deactivateAllDisplayMirrors();
                        }else if(w.display==displayId&&isDisplayMirrorEligible(w)){
                            if(++mirrorFailureCount>=2){
                                mirrorDisplaySupported=false;
                                deactivateAllDisplayMirrors();
                            }
                        }
                    }
                    w.mirror.onMirrorFetched(generation,displayId,localCornerRadiusPx,null,
                            false,w.canvasWidth,w.canvasHeight,localCornerRadiusPx);
                    return;
                }
                if(!currentRequest){
                    fetched.release();
                    return;
                }
                mirrorFailureCount=0;
                boolean stillEligible=w.display==displayId&&isDisplayMirrorEligible(w);
                float currentLocalRadius=mirrorCornerRadius(w);
                w.mirror.onMirrorFetched(generation,displayId,localCornerRadiusPx,fetched,
                        stillEligible,w.canvasWidth,w.canvasHeight,currentLocalRadius);
                if(w.mirror.isEngaged())anyDisplayMirrorActive=true;
            });
        });
    }
    // Translucent shortcut routing also fires a leave hint. Avoid moving minimized live
    // tasks into that system transition. A real stop still hands off immediately in onStop.
    private static final long LEAVE_GRACE_MS=100L;
    private final Runnable deferredBackgroundHandoff=()->{
        if(paused&&!stopped&&!switchingDefinition&&!isDestroyed()&&queuedUriToken==null)
            prepareBackgroundHandoff();
    };
    @Override protected void onUserLeaveHint(){
        super.onUserLeaveHint();
        if(switchingDefinition)return;
        if(suppressUserLeaveUntilUptimeMs>0L){
            long deadline=suppressUserLeaveUntilUptimeMs;
            suppressUserLeaveUntilUptimeMs=0L;
            if(SystemClock.uptimeMillis()<=deadline)return;
        }
        if(StagePresentation.deferUserLeaveHandoff(android.os.Build.VERSION.SDK_INT,
                desktopMode()&&desktop.hasMinimizedWindows())){
            main.removeCallbacks(deferredBackgroundHandoff);
            main.postDelayed(deferredBackgroundHandoff,LEAVE_GRACE_MS);
            return;
        }
        prepareBackgroundHandoff();
    }
    private void prepareBackgroundHandoff(){
        boolean parkSurfaces=StagePresentation.parkBackgroundSurfaces(android.os.Build.MANUFACTURER,
                android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT);
        if(StagePresentation.shouldPrepareBackgroundHandoff(ending,started,isChangingConfigurations(),
                externalPicker,stageBackgroundPrepared,parkSurfaces)&&service!=null){
            stageBackgroundPrepared=true;
            deactivateAllDisplayMirrors();
            syncAllTextureOpacity();
            snapshotStageTasks();
        }
    }
    @Override protected void onPause(){
        returnScreenOffFocus();
        main.removeCallbacks(startupTimeout);
        if(entryStatus!=null&&!ending)entryStatus.clear();
        desktopMouse.exit();
        if(externalPresenter!=null)externalPresenter.onPause();
        cancelCornerDrag();
        gestureApp=null;
        gestureWindow=null;
        cancelImeRebind();
        if(pendingNotification!=null&&!pendingNotification.onHostPaused())finishNotification(null);
        if(stageMenuDialog instanceof WorkbenchDialog)StageMenu.cancelActiveSliderPreview((WorkbenchDialog)stageMenuDialog);
        cancelStylePreview();
        discardPreparedFrame();
        for(AppWindow w:windows){w.cancelWakeProbe();w.pictureRestoreAvailable=false;}
        hyperResize.cancel();
        if(externalDisplay!=null)externalDisplay.setActive(false);
        if(board!=null)board.cancel();
        if(desktopController!=null){desktopController.cancel();desktopController.setTrayActive(false);}
        main.removeCallbacks(desktopTrayMemoryTick);
        if(desktopTrayMonitor!=null)desktopTrayMonitor.setListening(false,false);
        if(activeDialog instanceof SliceEditor)activeDialog.dismiss();
        scrollLink.clear();
        if(transferController!=null)transferController.cancel();
        if(toolbar!=null)toolbar.cancelDrag();
        if(floatingHub!=null)floatingHub.cancelDrag();
        if(capsuleDropOverlay!=null)capsuleDropOverlay.hide();
        uriCommandGeneration++;uriRecents.cancel();
        clearRailSplitPreview();
        // The system lock UI can pause us before its open result arrives.
        oneStepReplacement=null;
        cancelParallelSelection();
        selection.onBackground();
        activeImeGeneration++;unregisterDefaultImeObserver();if(rotationController!=null)rotationController.onPause();if(oneStepController!=null)oneStepController.onPause();focusGate.invalidate();if(splitDivider!=null)splitDivider.cancel();cancelParallelResize();
        boolean displaced=cancelHyperDrag();
        boolean canvasDisplaced=openCanvasDragging();
        if(canvasDisplaced)openCanvasOverlay.cancelInteractions();
        cancelOpenCanvasPeek();keyboard.release(service,session);paused=true;
        // A translucent activity may pause us without stopping us. Discard
        // both the lifted pose and neighbour spring targets before it draws.
        if(!ending&&!switchingDefinition&&(canvasDisplaced||displaced&&hyperMode()))arrange(false);
        refreshRatePolicy.reset();syncHostRefreshRate(false);syncKeepScreenOn();syncTouchLayer();main.removeCallbacks(portraitTick);stopPowerSampling();portraitHint.hide();secureWindowBanner.hide();imeCompatBanner.hide();dismissDockInteraction();parallelEdgeGesture.cancel();parallelEdgeGesture.updateExclusion(false);setParallelControlsVisible(false);updateDockHold();super.onPause();}
    private void handlePendingAppLockResume(String unlockedId){
        if(ending||paused||stopped||switchingDefinition||pendingAppLockWindowId==null)return;
        String pendingId=pendingAppLockWindowId;
        if(unlockedId!=null&&!pendingId.equals(unlockedId))return;
        pendingAppLockWindowId=null;
        for(AppWindow w:windows){
            if(!pendingId.equals(w.windowId)||w.removed||w.closing)continue;
            if(unlockedId!=null){
                if(w.failed||w.display<0)retryWindow(w);
                return;
            }
            if(w.failed&&w.display<0){
                w.launchAuthorized=false;selection.cancel(w.id);
                w.cover.showStatus("需要解锁后才能打开 · 点按重试");
            }
            break;
        }
        syncRailActivity();
    }
