    private void applyPackageChanged(String packageName,boolean refreshDockCatalog){
        if(ending)return;metadataReader.invalidate(packageName);
        if(refreshDockCatalog){dockCatalog.invalidatePackage(packageName);loadDockRecents();refreshDock();}
        PackageManager packages=getPackageManager();
        for(AppWindow w:new ArrayList<>(windows))if(w.packageName.equals(packageName)){int generation=++w.metadataGeneration;icons.execute(()->{
            ActivityInfo info=AppLaunchEntries.find(packages,ComponentName.unflattenFromString(w.component));
            AppCapabilitySignals refreshedSignals=metadataReader.read(w.component,w.userId);
            boolean readyToRetry=info!=null||w.userId!=0;
            String label=info==null?packageName+" · 暂不可用":AppLaunchEntries.label(packages,info);
            String title=label+(w.userId!=0?" · 分身":"")+(w.additionalInstance?" · 新窗口":"");
            Drawable loadedIcon=info==null?null:loadAppIcon(info);
            main.post(()->{if(ending||w.removed||generation!=w.metadataGeneration)return;w.available=readyToRetry;w.capabilitySignals=refreshedSignals;w.name=title;w.chrome.name(title);if(w.hyperDots!=null)w.hyperDots.name(title);w.cover.name(title);if(!w.describingPausedIdentity)w.setContentDescription("应用窗口："+title);namingDefinition=null;
                if(loadedIcon!=null){w.applyAppIcon(loadedIcon);if(desktopMode())drawDesktopWindows();}
                if(!readyToRetry){
                    if(scrollLink.contains(w))scrollLink.clear();
                    w.cancelTouch();
                    if(w.load!=null)loads.cancel(w.load,SystemClock.uptimeMillis());
                    w.failed=true;w.ready=false;
                    selection.cancel(w.id);
                    failWindowSelection(w,false);
                    w.cover.showStatus("应用暂不可用 · 配置已保留");
                }
                else if(w.failed){
                    if(shouldAutoLoad(w))retryWindow(w,slots.primaryCard(w.id));
                    else{w.failed=false;w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(true,false));}
                }
                updateTitle();refreshDock();arrange(false);
            });
        });}
    }
    private void retryWindow(AppWindow w){retryWindow(w,true,false);}
    private void retryWindow(AppWindow w,boolean prioritize){retryWindow(w,prioritize,false);}
    private void retryWindow(AppWindow w,boolean prioritize,boolean allowDestructiveFallback){
        if(ending||w.removed||w.activeSurface==null||w.retrying||!w.available||w.returningToSystem||w.returnAfterOpen)return;
        int displayToClose=w.display>=0?w.display:w.pendingCloseDisplay;
        if(w.failed&&displayToClose>=0&&service!=null){
            w.retrying=true;
            WorkbenchNotificationListener.prune(this);
            boolean nonDestructive=w.emptyReleaseOnly;
            IWorkbenchService remote=service;
            int display=displayToClose;
            worker.execute(()->{
                boolean closed=false;
                boolean occupied=false;
                if(nonDestructive){
                    Bundle released=null;
                    boolean unsupported=false;
                    try{
                        released=remote.releaseEmptyLiveWindow(display,session);
                        // An older live helper ignores unknown AIDL transaction codes and returns null.
                        if(released==null&&remote.asBinder().isBinderAlive())unsupported=true;
                    }catch(android.os.DeadObjectException disconnected){
                        closed=true;
                    }catch(android.os.RemoteException|RuntimeException ignored){}
                    if(released!=null){
                        closed=released.getBoolean("success");
                        occupied=released.getBoolean("occupied");
                    }else if(unsupported&&allowDestructiveFallback){
                        try{
                            String result=remote.closeLiveWindow(display,session);
                            closed=LiveStageCleanup.isSingleWindowClosedForRetry(result);
                        }catch(android.os.RemoteException disconnected){closed=true;}catch(Exception ignored){}
                    }
                }else{
                    try{
                        String result=remote.closeLiveWindow(display,session);
                        closed=LiveStageCleanup.isSingleWindowClosedForRetry(result);
                    }catch(android.os.RemoteException disconnected){closed=true;}catch(Exception ignored){}
                }
                boolean completed=closed;
                boolean reappeared=occupied;
                main.post(()->{
                    w.retrying=false;
                    if(ending||w.removed)return;
                    if(reappeared){
                        w.emptyReleaseOnly=false;
                        w.failed=false;
                        w.ready=true;
                        w.showFrame();
                        if(w.display==display)railActivity.markResumeRequired(display);
                        if(!paused&&!stopped&&!switchingDefinition){
                            if(!finishLoadedSelection(w,null))focusCurrent();
                            refreshPrimaryGrips(w);
                            railActivityFailed=false;
                            syncRailActivity();
                        }
                        return;
                    }
                    if(!completed){
                        w.cover.showStatus(nonDestructive?"画面已失效 · 点按重试":"连接中断 · 点按重试");
                        failWindowSelection(w,false);
                        return;
                    }
                    w.emptyReleaseOnly=false;
                    if(w.display==display){
                        w.setLiveDisplay(-1);
                        if(miniProgramDisplay==display)syncAppRequestedOrientation();
                    }
                    if(w.pendingCloseDisplay==display)w.pendingCloseDisplay=-1;
                    w.requested=false;w.resetFrameCount();
                    canvasBudget.release(w.id);w.qualityChosen=false;w.plannedBufferEdge=0;w.bufferEdge=0;
                    if(w.canvasCommits.interactionDeferred()){
                        // This is a fresh producer. Open it at the current layout instead of
                        // applying a frame condition that belonged to the released display.
                        w.canvasRevision++;w.canvasCommits.clear();w.directRotation.clear();w.requestedCanvas=null;
                        w.cover.showStatus("正在接续");
                        resizeSurface(w,false,presentation.workspaceFullscreen());
                        // The old producer never committed its scale. Recompute it for the new canvas.
                        applyFrame();
                        finishSplitPreview();
                    }
                    enqueueRetry(w,prioritize);
                });
            });
        }else enqueueRetry(w,prioritize);
    }
    private void enqueueRetry(AppWindow w,boolean prioritize){if(w.activeSurface==null||ending||w.removed||!w.available)return;
        if(w.load!=null)loads.cancel(w.load,SystemClock.uptimeMillis());w.failed=false;w.launchAuthorized=true;
        w.cover.showStatus(RailLazyLoadPolicy.waitingStatus(true,true));
        w.load=new LoadRequest(w,w.activeSurface);loads.add(w.load);if(prioritize)loads.prioritize(w.load);scheduleLoads();
    }
    private void dragWindow(AppWindow w,MotionEvent e,boolean resize){
        int action=e.getActionMasked();if(ending||resizing||!slots.primaryCard(w.id))return;
        if(action==MotionEvent.ACTION_DOWN){if(!slots.card(w.id).effectiveFreeform())return;select(w);w.cancelTouch();movingWindow=w;movingWindowResizing=resize;dragOriginal=slots.card(w.id).placements.get(w.windowId);dragX=e.getRawX();dragY=e.getRawY();return;}
        if(movingWindow!=w||dragOriginal==null)return;
        if(action==MotionEvent.ACTION_MOVE){StageLayout.Bounds area=target(0);float dx=(e.getRawX()-dragX)/area.width(),dy=(e.getRawY()-dragY)/area.height();
            slots.place(w.id,resize?WindowPlacement.bounded(dragOriginal.x,dragOriginal.y,dragOriginal.width+dx,dragOriginal.height+dy):WindowPlacement.bounded(dragOriginal.x+dx,dragOriginal.y+dy,dragOriginal.width,dragOriginal.height));
            StageLayout.Bounds to=windowTarget(w);w.x.snap(to.left);w.y.snap(to.top);w.width.snap(to.width());w.height.snap(to.height());applyFrame();}
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            if(action==MotionEvent.ACTION_CANCEL)slots.place(w.id,dragOriginal);
            else if(!resize){int[] origin=new int[2];scene.getLocationOnScreen(origin);float x=e.getRawX()-origin[0],y=e.getRawY()-origin[1];
                if(inRailArea(x,y)){
                    AppWindow destination=null;for(AppWindow candidate:windows)if(!slots.primaryCard(candidate.id)){StageLayout.Bounds b=visualTarget(slots.slotOf(candidate.id));if(railCardHit(b,x,y)){destination=candidate;break;}}
                    if(destination!=null)slots.moveMember(w.id,destination.id);else slots.detach(w.id);layoutDirty=true;
                }}
            movingWindow=null;movingWindowResizing=false;dragOriginal=null;
            if(resize||layoutDirty){
                if(resize&&action==MotionEvent.ACTION_UP){liveReflow=true;freeformResizeCommitting=true;}
                layoutDirty=true;
                try{relayout(true);}finally{freeformResizeCommitting=false;}
            }
            arrange(true);syncSystemGestureExclusion();changed();focusCurrent();
        }
    }
    private void cycleWindow(boolean reverse){
        if(openCanvasMode()&&openCanvas.size()>=2){
            if(openCanvas.cycleFocus(reverse))focusOpenCanvasSlot(openCanvas.focusedSlot(),true);
            return;
        }
        if(windows.isEmpty())return;int index=Math.max(0,windows.indexOf(inputTarget()));int next=(index+(reverse?-1:1)+windows.size())%windows.size();select(windows.get(next),()->arrange(true));
    }
    private void showShortcuts(){
        showShortcuts(null,null);
    }
    private void showShortcuts(View anchor,Runnable onBack){
        showShortcuts(anchor,onBack,"全部设置");
    }
    private void updateDeepPressConfig(DeepPressDragConfig next){
        if(ending||next==null||next.equals(deepPressDragConfig))return;
        deepPressDragConfig=next;
        if(transferController!=null)transferController.setDeepPressConfig(next);
        saveMenuPreferences();
    }
    private void showShortcuts(View anchor,Runnable onBack,String backLabel){
        AppWindow current=inputTarget();
        ShortcutsPanel.show(this,anchor,touchGesturesEnabled,
                enabled->{touchGesturesEnabled=enabled;saveMenuPreferences();},
                windowPreferences.enabled(Option.PC_FOUR_FINGER_BACK),
                enabled->{if(!ending)updateWindowPreferences(windowPreferences.with(Option.PC_FOUR_FINGER_BACK,enabled));},
                deepPressDragConfig,this::updateDeepPressConfig,
                this::showWorkbenchDialog,onBack,backLabel,
                current==null||current.preferenceKey==null?null:current.name,current!=null&&current.preserveSingleHold,enabled->{
                    if(current==null||current.preferenceKey==null||ending)return;
                    updateWindowPreferences(windowPreferences.withPreservedLongPress(current.preferenceKey,enabled));
                    for(AppWindow w:windows)if(current.preferenceKey.equals(w.preferenceKey))w.preserveSingleHold=enabled;
                });
    }
    private boolean dispatchHostKey(KeyEvent event){
        // In-window menus can receive a modifier UP without a focus change.
        keyboard.discardPending();
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(ending||switchingDefinition){keyboard.discardPending();return true;}
        if(e.getAction()==KeyEvent.ACTION_DOWN){
            cancelTapRecovery();
            noteRefreshInput(false);
        }
        if(keyboard.commandRelease(e))return true;
        if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0&&desktopController!=null)desktopController.releasePanelFocus();
        if(externalPresenter!=null&&externalPresenter.localEditorOwnsKey(e))return dispatchHostKey(e);
        if(externalAppPicker()!=null){
            if(e.isSystem()&&e.getKeyCode()!=KeyEvent.KEYCODE_BACK)return dispatchHostKey(e);
            keyboard.discardPending();
            return appPanel.dispatchKeyEvent(e);
        }
        if(activeDialog!=null&&activeDialog.isShowing()||externalPicker)return dispatchHostKey(e);
        int key=e.getKeyCode();
        if(transferController!=null&&transferController.showsMenu()){
            if(key==KeyEvent.KEYCODE_ESCAPE&&e.getAction()==KeyEvent.ACTION_DOWN){
                keyboard.commandDown(e);transferController.cancel();return true;
            }
            dispatchHostKey(e);return true;
        }
        if(railRadialMenu!=null&&railRadialMenu.isShowing()){
            if(key==KeyEvent.KEYCODE_ESCAPE&&e.getAction()==KeyEvent.ACTION_DOWN){
                keyboard.commandDown(e);railRadialMenu.dismiss();return true;
            }
            dispatchHostKey(e);return true;
        }
        if(dockPopover!=null&&dockPopover.isShowing()){
            if(key==KeyEvent.KEYCODE_ESCAPE&&e.getAction()==KeyEvent.ACTION_DOWN){
                keyboard.commandDown(e);dockPopover.dismiss();return true;
            }
            dispatchHostKey(e);return true;
        }
        if(dock!=null&&dock.hasFocus()&&StageDock.menuKey(key,e)){
            return dispatchHostKey(e);
        }
        if(desktopMode()&&desktopController.handleTaskbarMenuKey(e)){
            keyboard.discardPending();
            return true;
        }
        if(spatialMode()&&board.shortcut(e)){
            if(e.getAction()==KeyEvent.ACTION_DOWN){keyboard.commandDown(e);keyboard.release(service,session);}
            return true;
        }
        if(key==KeyEvent.KEYCODE_S&&externalStageActive()&&e.hasModifiers(KeyEvent.META_CTRL_ON|KeyEvent.META_ALT_ON)){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                keyboard.commandDown(e);
                externalPresenter.takeScreenshot();
            }
            return true;
        }
        if(desktopMode()&&handleDesktopShortcut(e))return true;
        boolean command=e.isAltPressed()&&(e.getKeyCode()==KeyEvent.KEYCODE_TAB||e.isCtrlPressed()&&(e.getKeyCode()==KeyEvent.KEYCODE_D||e.getKeyCode()==KeyEvent.KEYCODE_R||e.getKeyCode()==KeyEvent.KEYCODE_N));
        if(command){if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){keyboard.commandDown(e);keyboard.release(service,session);switch(e.getKeyCode()){
            case KeyEvent.KEYCODE_TAB:cycleWindow(e.isShiftPressed());break;
            case KeyEvent.KEYCODE_D:
                if(!presentation.usesUnifiedDock()||draft==null)break;
                switch(presentation.dockShortcutOutcome(dockDisplayMode())){
                    case TOGGLE_FLOATING_CONTROLS:
                        setFloatingControlsVisible(!presentation.floatingControlsVisible());
                        break;
                    case EXIT_STAGE_ENLARGE:
                        setStageEnlarged(false);
                        break;
                    case TOGGLE_PERSISTED_DOCK:
                        updateOptions(draft.snapshot().options.dockDisplayMode(WorkspaceOptions.DockDisplayMode.FOLLOW_CAPSULE));
                        break;
                }
                break;
            case KeyEvent.KEYCODE_R:
                if(!floatingControlsMode()){
                    if(presentation.stageEnlarged())setStageEnlarged(false);
                    else setRailHidden(!railHidden());
                }
                break;
            case KeyEvent.KEYCODE_N:pickApp();break;}}return true;}
        View focusedView=getCurrentFocus();
        if(parallelDividers!=null&&parallelDividers.handlesKey(focusedView,e.getKeyCode()))return dispatchHostKey(e);
        if(((floatingHub!=null&&floatingHub.hasFocus())
                ||(topRailHandle!=null&&topRailHandle.hasFocus())
                ||(splitDivider!=null&&splitDivider.hasFocus())
                ||(floatingControlsMode()&&(dock.hasFocus()||(desktopMode()&&desktopController.taskbarFocused()))))
                &&(e.getKeyCode()==KeyEvent.KEYCODE_DPAD_CENTER||e.getKeyCode()==KeyEvent.KEYCODE_ENTER||e.getKeyCode()==KeyEvent.KEYCODE_SPACE))return dispatchHostKey(e);
        AppWindow w=inputTarget();if(w!=null&&w.ready&&!w.wakeBlocksInput()&&!stageSurfaceBlocksInput(w)&&!railNeedsResume(w)&&InputPolicy.allowedKey(e.getKeyCode())&&service!=null){
            if(keyboard.forward(service,session,w.display,e))return true;
        }
        return dispatchHostKey(e);
    }
    private boolean acceptsGenericMotion(AppWindow w){
        if(ending||switchingDefinition||!w.ready||w.removed||w.closing||w.inputResize!=null||w.desktopRebinding||w.fullscreenPreview!=null||w.resizeVeilUpdate!=null||w.wakeBlocksInput()||stageSurfaceBlocksInput(w)||railNeedsResume(w)||service==null)return false;
        if(desktopMode()){
            if(!desktop.visible(w.windowId))return false;
        }else if(spatialMode()){
            if(!spatial.isVisible(w.windowId)||spatial.preview())return false;
        }else if(hyperMode()){
            if(!isHyperWindowOnScreen(w.windowId))return false;
        }else if(openCanvasMode()){
            int slot=openCanvasSlot(w);
            if(slot<0||openCanvas.isOverview()||canvasController.layout().isPeeking(slot))return false;
        }else if(parallelMode()?parallelTile(w)<0:!slots.primaryCard(w.id)&&!oneStepVideo.owns(w.id))return false;
        return true;
    }
    private boolean desktopMouseReady(AppWindow w){
        return !paused&&!stopped&&!externalPicker&&activeDialog==null
                &&(dockPopover==null||!dockPopover.isShowing())&&!dockDragging
                &&(transferController==null||!transferController.isArmedOrActive())
                &&!w.returningToSystem&&!w.returnAfterOpen&&!w.frameTimedOut&&!w.wakeGate.pending()
                &&w.isShown()&&w.getAlpha()>0f&&acceptsGenericMotion(w);
    }
    private boolean sendDesktopMouse(AppWindow w,int display,MotionEvent event){
        if(w.display!=display||display<=0||!desktopMode()||service==null||ending||w.removed)return false;
        // A newly opened panel can block new input while the old app still needs its EXIT.
        if(event.getActionMasked()!=MotionEvent.ACTION_HOVER_EXIT&&!desktopMouseReady(w))return false;
        if(DesktopMouse.buttonAction(event.getActionMasked())){
            if(!w.touching)return false;
            if(event.getActionButton()!=MotionEvent.BUTTON_PRIMARY)w.touchMovedBeyondSlop=true;
        }
        return sendLocalMotion(w,event);
    }
    private boolean genericMotion(AppWindow w,MotionEvent e){
        if(desktopMode()&&ExternalPointerTarget.isMouse(e)){
            // A covered, loading or resizing PC window must not pass the wheel to the one behind it.
            int action=e.getActionMasked();
            if(DesktopMouse.buttonAction(action))return true;
            if(DesktopMouse.hoverAction(action)){
                desktopMouse.offer(w,w.display,e);
                return true;
            }
            if(!desktopMouseReady(w))return true;
        }else if(!acceptsGenericMotion(w))return false;
        if(w.slice!=null&&!w.slice.contains(e.getX(),e.getY()))return true;
        if(e.getActionMasked()==MotionEvent.ACTION_SCROLL){
            // A host panel may leave the pointer outside its scrollable bounds. The wheel
            // still belongs to the panel, never to an app underneath the dimming layer.
            if(activeDialog!=null||(dockPopover!=null&&dockPopover.isShowing()))return true;
            if(desktopMode()&&refreshRatePolicy.maxRefreshRate()>0f
                    &&refreshRatePolicy.onInput(SystemClock.uptimeMillis(),true))syncHostRefreshRate(false);
            if(externalPresenter!=null&&externalPresenter.acquireTouchScroll(w,w.packageName,w.canvasDensity,e))return true;
        }
        return sendLocalMotion(w,e);
    }
    // Normalize only single mouse samples with known auxiliary source bits. Keep
    // the service allowlist and the original event used by the host unchanged.
    private MotionEvent normalizedMouseCopy(MotionEvent event){
        int source=event.getSource();
        if(source==InputPolicy.SOURCE_MOUSE||(source&InputPolicy.SOURCE_MOUSE)!=InputPolicy.SOURCE_MOUSE
                ||!desktopMode()||!ExternalPointerTarget.isMouse(event))return null;
        MotionEvent copy=MotionEvent.obtain(event);
        copy.setSource(InputPolicy.SOURCE_MOUSE);
        return copy;
    }
    private boolean sendLocalMotion(AppWindow w,MotionEvent e){
        MotionEvent mapped=w.cropApplied?obtainUncroppedMotionEvent(w,e):normalizedMouseCopy(e);
        try{service.liveTouch(w.display,mapped!=null?mapped:e,session);return true;}
        catch(Exception error){return false;}
        finally{if(mapped!=null)mapped.recycle();}
    }

    private void configurationFailed(String message){
        if(ending||isFinishing()||isDestroyed())return;
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();leave();
    }
    private void applyScreenOrientationChoice(ScreenOrientation value){
        if(ending||externalStageActive())return;
        updateWindowPreferences(windowPreferences.withScreenOrientation(value));
        rotationController.setScreenOrientation(value,true);
        if(value!=ScreenOrientation.AUTO&&isInMultiWindowMode())notice("退出系统分屏后应用方向锁定");
    }
    private void syncScreenOrientation(){
        boolean extended=externalPresenter!=null&&externalPresenter.hasExtendedSession();
        rotationController.setScreenOrientation(extended?ScreenOrientation.AUTO:windowPreferences.screenOrientation,false);
    }
    private void applyLoadedMenuPreferences(MenuPreferences preferences){
        lastQueuedMenuPreferences=preferences;
        windowPreferences=preferences.windows;
        syncScreenOrientation();
        desktopController.configureAppearance(windowPreferences);
        oneStepSideLeft=windowPreferences.enabled(Option.ONE_STEP_LEFT);
        parallelDockPosition=preferences.dockPosition;
        presentation.setParallelMenusPinned(preferences.parallelMenusPinned);
        railActivity.setKeepActive(preferences.railKeepActive);
        defaultWorkspaceMode=WorkspaceModeSpec.resolveAvailableOrNull(preferences.defaultWorkspaceMode);
        deepPressDragConfig=preferences.deepPressDrag;
        hyperLandscapeVertical=preferences.hyperLandscapeVertical;
        oneStepController.restorePreferences(preferences.oneStepSideSlots,preferences.oneStepTheme);
        if(transferController!=null)transferController.setDeepPressConfig(deepPressDragConfig);
        WorkspaceMode initialRequested=restoredSessionWorkspaceMode!=null
                ?restoredSessionWorkspaceMode
                :preferences.effectiveInitialWorkspaceMode();
        restoredSessionWorkspaceMode=null;
        WorkspaceMode resolved=WorkspaceModeSpec.resolveAvailable(initialRequested);
        railActivity.setWorkspaceMode(resolved);
        presentation.setWorkspaceMode(resolved);
        if(transferController!=null)transferController.setOneStepTheme(resolved==WorkspaceMode.ONE_STEP);
        if(resolved==WorkspaceMode.OPEN_CANVAS)syncOpenCanvas();
        activeModeController=modeControllers.get(resolved);
        if(activeModeController!=null)activeModeController.onEnter();
        syncDesktopTrayMonitors();
        if(!paused&&oneStepController!=null&&resolved==WorkspaceMode.ONE_STEP)oneStepController.onResume();
        presentation.setWorkspaceFullscreen(preferences.workspaceFullscreen);
        fullscreenMotion.snap(preferences.workspaceFullscreen);
        touchGesturesEnabled=preferences.touchGesturesEnabled;
        screenOnMode=preferences.screenOnMode;
        powerOverlayEnabled=preferences.powerOverlay;
        menuSlots=preferences.slots;
        notificationTargets=preferences.notificationTargets;
        boolean nowSideVisible=StageMenuCustomization.isSideSecondaryVisible(menuSlots.phoneSideAction,Build.VERSION.SDK_INT);
        if(nowSideVisible!=sideSecondaryActionVisible){
            sideSecondaryActionVisible=nowSideVisible;
            geometry=null;normalCanvasGeometry=null;fullscreenCanvasGeometry=null;enlargedCanvasGeometry=null;enlargedFullscreenCanvasGeometry=null;
        }
        StageChromePolicy.GlobalControl prevCtrl=globalControl();
        boolean prevBottom=isStageBarBottom();
        boolean countChanged=floatingHubConfig.actions.size()!=preferences.floatingHub.actions.size();
        boolean placementChanged=floatingHubConfig.placement!=preferences.floatingHub.placement;
        floatingHubConfig=preferences.floatingHub;
        appPickerPreferences=preferences.appPicker;
        if(floatingHub!=null){
            floatingHub.setHorizontal(windowPreferences.enabled(Option.HORIZONTAL_HUB));
            floatingHub.applyConfig(floatingHubConfig);
        }
        if(toolbar!=null){toolbar.applyConfig(floatingHubConfig);updateStageControls();}
        if((prevCtrl!=globalControl()||prevBottom!=isStageBarBottom()||placementChanged
                ||(countChanged&&globalControl()==StageChromePolicy.GlobalControl.STAGE_BAR))
                &&scene!=null&&scene.getWidth()>0){
            layoutDirty=true;
            relayout(false);
        }
        syncKeepScreenOn();
        syncPowerOverlay();
        syncSideSecondaryAction();
        schedulePower(true);
        configureFullscreenWindow();
        if(!windows.isEmpty())enqueueDeferredWindows();
        updateStageControls();
        refreshDock();
    }
    private void saveMenuPreferences(){
        if(draft==null)return;
        MenuPreferences snapshot=new MenuPreferences(
                railActivity.keepActive(),
                presentation.workspaceFullscreen(),
                externalPresenter!=null?externalPresenter.persistedWorkspaceMode(workspaceMode()):workspaceMode(),
                touchGesturesEnabled,
                screenOnMode,
                powerOverlayEnabled,parallelDockPosition,presentation.parallelMenusPinned(),menuSlots,notificationTargets,floatingHubConfig,appPickerPreferences,defaultWorkspaceMode,deepPressDragConfig,hyperLandscapeVertical,
                oneStepController.preferredSideSlots(),oneStepController.preferredTheme(),windowPreferences);
        if(snapshot.equals(lastQueuedMenuPreferences))return;
        lastQueuedMenuPreferences=snapshot;
        persistence.setMenuPreferences(snapshot,library->{},this::saveMenuPreferencesFailed);
    }
    private void saveMenuPreferencesFailed(String message){
        lastQueuedMenuPreferences=null;
        saveFailed(message);
    }
    private void applyLoadedParallelLayouts(cn.paperfly.workbench.model.ParallelLayoutPreferences layouts){
        pendingJointParallelCommit=false;
        lastQueuedParallelLayouts=layouts;
        presentation.restoreParallelLayouts(layouts);
    }
    private void saveParallelLayouts(){
        if(draft==null)return;
        if(pendingJointParallelCommit&&started){saveCurrentAndParallelLayouts();return;}
        cn.paperfly.workbench.model.ParallelLayoutPreferences snapshot=presentation.parallelLayoutPreferences();
        if(snapshot.equals(lastQueuedParallelLayouts))return;
        lastQueuedParallelLayouts=snapshot;
        persistence.setParallelLayouts(snapshot,library->{},this::saveParallelLayoutsFailed);
    }
    private void saveCurrentAndParallelLayouts(){
        if(draft==null||!started){
            saveParallelLayouts();
            return;
        }
        WorkspaceDefinition currentSnapshot=draft.snapshot();
        cn.paperfly.workbench.model.ParallelLayoutPreferences layoutsSnapshot=presentation.parallelLayoutPreferences();
        if(currentSnapshot==lastQueuedDraft&&layoutsSnapshot.equals(lastQueuedParallelLayouts))return;
        lastQueuedDraft=currentSnapshot;
        lastQueuedParallelLayouts=layoutsSnapshot;
        pendingJointParallelCommit=true;
        persistence.saveCurrentAndParallelLayouts(currentSnapshot,layoutsSnapshot,library->{
            if(currentSnapshot==lastQueuedDraft&&layoutsSnapshot.equals(lastQueuedParallelLayouts)){
                pendingJointParallelCommit=false;
            }
        },this::saveJointParallelLayoutsFailed);
    }
    private void saveJointParallelLayoutsFailed(String message){
        pendingJointParallelCommit=true;
        lastQueuedParallelLayouts=null;
        saveFailed(message);
    }
    private void saveParallelLayoutsFailed(String message){
        lastQueuedParallelLayouts=null;
        saveFailed(message);
    }
    private void saveFailed(String message){
        lastQueuedDraft=null;
        if(ending||isFinishing()||isDestroyed()||saveErrorShown)return;
        saveErrorShown=true;Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }
    private int oneStepSlot(AppWindow w){
        int slot=slots.slotOf(w.id);
        return oneStepVideo.active()?OneStepVideo.visibleSlot(slot,slots.slotOf(oneStepVideo.window())):slot;
    }

    private void pinOneStepVideo(AppWindow w){
        if(!oneStepMode()||oneStepVideo.active()||railPresentationBlocked()||activeDialog!=null)return;
        if(w==null){notice("请先打开视频应用");return;}
        WorkspaceCard card=slots.card(w.id);
        if(card==null||card.apps.size()!=1){notice("请先将视频单独放在一张卡片中");return;}
        if(!w.ready||w.frames==0){notice("请先打开视频并开始播放");return;}
        if(railNeedsResume(w)){
            StageSelection.Request request=selection.beginResume(w.id,null);
            resumeRailCard(w,()->{
                if(selection.finishResume(request)&&!railNeedsResume(w))pinOneStepVideo(w);
            },()->selection.finishResume(request),w,false);
            return;
        }
        if(!sliceReady(w)){
            notice(w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE?"受保护画面不支持视频置顶":"请等画面就绪后再置顶");
            return;
        }
        cancelOneStepReplacement();
        selection.clear();
        AppWindow below=slots.primaryCard(w.id)?belowVideo(w):null;
        // A lower task may have been reclaimed. Pin the player before starting a plain,
        // supersedable selection so recovery never needs to replay a gesture callback.
        oneStepVideo.pin(w.id,w.canvasWidth,w.canvasHeight);
        w.setRegion(oneStepVideo.region());
        if(below!=null)select(below);
        reflowOneStepVideo();
    }

    private AppWindow belowVideo(AppWindow video){
        AppWindow next=null;
        for(AppWindow other:windows){
            if(other==video||other.removed||other.closing||!other.available||other.failed)continue;
            if(next==null||slots.slotOf(other.id)<slots.slotOf(next.id))next=other;
        }
        return next;
    }

    private void clearOneStepVideo(){
        AppWindow video=byId(oneStepVideo.window());
        oneStepVideo.clear();
        if(video!=null)video.setRegion(savedCrop(video));
        oneStepController.videoChanged();
    }

    private void restoreOneStepVideo(){
        if(!oneStepMode()||!oneStepVideo.active()||railPresentationBlocked())return;
        AppWindow video=byId(oneStepVideo.window());
        clearOneStepVideo();
        // A live pin already owns an active display. Promote it in the same frame as
        // removing the crop, before any rail policy can present it as a thumbnail.
        if(video!=null){
            if(video.ready&&!video.activityPaused&&!railNeedsResume(video)&&!stageSurfaceBlocksInput(video)){
                if(prepareSelection(video,null)){
                    railActivityFailed=false;
                    selectNow(video,null);
                }
            }else select(video);
        }
        reflowOneStepVideo();
    }

    private void reflowOneStepVideo(){
        oneStepController.videoChanged();
        oneStepController.syncWindows();
        // Commit the crop, bar and lower panes in the same frame. Moving a cropped portrait
        // window through a landscape strip would expose the unused portion of its source.
        changingVideoLayout=true;
        liveReflow=true;
        layoutDirty=true;
        try{relayout(false);}
        finally{changingVideoLayout=false;}
        syncRailActivity();
    }

    private void previewOneStepVideo(){
        if(!oneStepMode()||!oneStepVideo.active()||ending)return;
        for(AppWindow w:windows){
            StageLayout.Bounds bounds=windowTarget(w);
            if(!oneStepVideo.owns(w.id)&&w.canvasWidth>0&&w.canvasHeight>0)
                bounds=StageLayout.fitCanvas(bounds,w.canvasWidth,w.canvasHeight);
            w.x.snap(bounds.left);w.y.snap(bounds.top);
            w.width.snap(bounds.width());w.height.snap(bounds.height());
        }
        applyFrame();
    }

    private boolean oneStepSideLeft;
    private OneStepReplacement oneStepReplacement;

    private OneStepModeController.Host createOneStepHost(){
        return new OneStepModeController.Host(){
            @Override public android.app.Activity activity(){return StageActivity.this;}
            @Override public FrameLayout scene(){return scene;}
            @Override public boolean sideLeft(){return oneStepSideLeft;}
            @Override public boolean fullscreen(){return presentation.workspaceFullscreen();}
            @Override public int headerCutoutTop(){return backdropHost.localCutoutTop();}
            @Override public boolean isRailActive(){return railActivity.effectiveKeepActive();}
            @Override public int openCardCount(){return slots.size();}
            @Override public OneStepVideo video(){return oneStepVideo;}
            @Override public boolean videoIsPrimary(){return oneStepVideo.owns(slots.primary());}
            @Override public void onPinVideo(){pinOneStepVideo(primary());}
            @Override public void onEditVideo(){
                AppWindow video=byId(oneStepVideo.window());
                if(video!=null)editSlice(video);
            }
            @Override public void onRestoreVideo(){restoreOneStepVideo();}
            @Override public void onVideoLayout(boolean commit){
                if(commit)reflowOneStepVideo();else previewOneStepVideo();
            }
            @Override public void onVideoPreviewCancelled(){
                if(!ending&&oneStepMode()&&oneStepVideo.active())arrange(false);
            }
            @Override public int transferShelfCount(){return transferController==null?0:transferController.shelfCount();}
            @Override public List<OneStepModeController.RunningApp> runningApps(){
                List<AppWindow> ordered=new ArrayList<>();
                for(AppWindow w:windows){
                    if(w.removed||w.closing||w.component==null)continue;
                    if(slots.representative(w.id)!=w.id)continue;
                    ordered.add(w);
                }
                ordered.sort((a,b)->Integer.compare(slots.slotOf(a.id),slots.slotOf(b.id)));
                List<OneStepModeController.RunningApp> result=new ArrayList<>(ordered.size());
                for(AppWindow w:ordered){
                    boolean primaryCard=slots.primaryCard(w.id);
                    boolean live=primaryCard||(!w.activityPaused&&w.ready&&w.display>0);
                    result.add(new OneStepModeController.RunningApp(
                            w.id,w.component,w.packageName,cardName(w),w.userId,
                            primaryCard,live,w.badge.icon.getDrawable()));
                }
                return result;
            }
            @Override public List<String> priorityComponents(){
                List<String> list=new ArrayList<>();
                if(draft!=null){
                    WorkspaceOptions opts=draft.snapshot().options;
                    for(cn.paperfly.workbench.model.DockEntry entry:opts.dockEntries){
                        if(entry.isFolder())list.addAll(entry.members);
                        else if(entry.component!=null)list.add(entry.component);
                    }
                }
                list.addAll(recentAppsForPicker());
                return list;
            }
            @Override public void onLaunchApp(String component,int userId,int maxSideSlots){
                launchOneStepApp(component,userId,maxSideSlots);
            }
            @Override public void onAddApp(){pickApp();}
            @Override public void onToggleSide(){setOneStepSideLeft(!oneStepSideLeft);}
            @Override public void onToggleRailActive(){
                railActivityFailed=false;
                railActivity.setKeepActive(!railActivity.keepActive());
                saveMenuPreferences();
                if(railActivity.keepActive())enqueueDeferredWindows();
                applyFrame();
                syncRailActivity();
                if(oneStepController!=null)oneStepController.syncWindows();
                syncHubActionStates();
            }
            @Override public void onOpenShelf(){
                if(!ending&&transferController!=null)transferController.showShelf();
            }
            @Override public void onSwitchMode(View anchor){showModePicker(anchor);}
            @Override public void onOpenMenu(View anchor){windowMenu();}
            @Override public void onBackHome(){returnHome();}
            @Override public void onThemeChanged(){saveMenuPreferences();}
            @Override public void onSideSlotCountChanged(){
                saveMenuPreferences();
                layoutDirty=true;
                relayout(true);
            }
            @Override public void onOpenProgressChanged(boolean animate){
                arrange(animate);
                if(screenOnDisplays.length>0)syncKeepScreenOn();
            }
            @Override public void onChromeInteraction(){
                refreshRatePolicy.onInteraction(SystemClock.uptimeMillis());
                syncHostRefreshRate(false);
            }
            @Override public void onNotice(String message){notice(message);}
            @Override public void onShowDialog(WorkbenchDialog dialog){showWorkbenchDialog(dialog);}
            @Override public void syncGestureExclusions(){syncTouchLayer();}
        };
    }

    private void launchOneStepApp(String component,int userId,int maxSideSlots){
        AppWindow target=oneStepLaunchTarget(component,userId,maxSideSlots);
        if(target!=null)select(target);
    }

    private AppWindow oneStepLaunchTarget(String component,int userId,int maxSideSlots){
        if(ending||switchingDefinition||!oneStepMode()||component==null||component.isEmpty())return null;
        cancelOneStepReplacement();
        AppTarget requested=new AppTarget(component,userId);
        for(AppWindow w:windows){
            if(w.userId==userId&&w.packageName.equals(requested.packageName)){
                return !w.removed&&!w.closing?w:null;
            }
        }
        AppWindow previous=primary();
        boolean replace=previous!=null&&!oneStepVideo.owns(previous.id)
                &&slots.size()>maxSideSlots+(oneStepVideo.active()?1:0);
        AppWindow incoming=addTarget(requested);
        // Keep the original card in place until the new display actually opens.
        if(incoming!=null&&replace){
            oneStepReplacement=new OneStepReplacement(previous.id,slots.card(previous.id),incoming.id);
        }
        return incoming;
    }

    private void cancelOneStepReplacement(){
        if(oneStepReplacement==null)return;
        selection.cancel(oneStepReplacement.incoming);
        oneStepReplacement=null;
    }

    private void finishOneStepReplacement(OneStepReplacement request,AppWindow incoming){
        // The cover callback belongs to this request only. Later selections supersede it.
        if(oneStepReplacement!=request)return;
        oneStepReplacement=null;
        if(ending||paused||stopped||switchingDefinition||!oneStepMode()
                ||incoming.removed||incoming.closing||!incoming.ready||incoming.frames==0)return;
        AppWindow previous=byId(request.previous);
        if(previous!=null&&previous.ready&&!previous.closing&&previous.available
                &&!oneStepVideo.owns(previous.id)
                &&request.canRelease(slots,oneStepController.sideSlotCount()+(oneStepVideo.active()?1:0)))remove(previous);
    }

    private void setOneStepSideLeft(boolean left){
        if(oneStepSideLeft==left)return;
        oneStepSideLeft=left;
        updateWindowPreferences(windowPreferences.with(Option.ONE_STEP_LEFT,left));
        if(oneStepController!=null){
            oneStepController.applyChromeLayout();
        }
        arrange(true);
        notice(left?"侧边小窗已切换至左侧":"侧边小窗已切换至右侧");
    }

    private String transferPackageOf(AppWindow w){
        if(w==null||w.component==null)return null;
        ComponentName cn=ComponentName.unflattenFromString(w.component);
        return cn!=null?cn.getPackageName():null;
    }

    private void syncTransferCatchers(){
        if(transferController==null||ending||paused||stopped)return;
        java.util.Map<Integer,String> displayToWindow=new java.util.HashMap<>();
        java.util.Map<Integer,String> displayToPkg=new java.util.HashMap<>();
        for(AppWindow w:windows){
            if(w.removed||w.closing||!w.ready||w.display<=0||w.activityPaused)continue;
            String pkg=transferPackageOf(w);
            if(pkg==null||pkg.isEmpty())continue;
            displayToWindow.put(w.display,w.windowId);
            displayToPkg.put(w.display,pkg);
        }
        transferController.syncCatchers(displayToWindow,displayToPkg);
    }

    private TransferPolicy.DropTarget buildDropTarget(AppWindow w,float left,float top,float right,float bottom){
        String pkg=transferPackageOf(w);
        if(pkg==null||pkg.isEmpty())return null;
        TransferPolicy.DropTarget.Kind kind=w.display<=0
                ?TransferPolicy.DropTarget.Kind.LAZY_RAIL
                :(w.activityPaused?TransferPolicy.DropTarget.Kind.PAUSED_RAIL:TransferPolicy.DropTarget.Kind.LIVE_WINDOW);
        return new TransferPolicy.DropTarget(w.id,kind,w.windowId,pkg,w.userId,w.display,w.name,left,top,right,bottom);
    }

    private TransferPolicy.DropTarget buildDropTarget(AppWindow w){
        return buildDropTarget(w,(float)w.x.value,(float)w.y.value,(float)(w.x.value+w.width.value),(float)(w.y.value+w.height.value));
    }

    private TransferSceneAdapter createTransferSceneAdapter(){
        return new TransferSceneAdapter(){
            @Override public int activeTouchDisplayId(){
                for(AppWindow w:windows){
                    if(!w.removed&&!w.closing&&w.touching&&w.display>0)return w.display;
                }
                return -1;
            }

            @Override public android.graphics.RectF sourceWindowBounds(String windowId){
                AppWindow w=byWindowId(windowId);
                if(w==null||w.removed||w.closing)return null;
                return new android.graphics.RectF((float)w.x.value,(float)w.y.value,(float)(w.x.value+w.width.value),(float)(w.y.value+w.height.value));
            }

            @Override public int[] sourceCanvasSize(int displayId){
                for(AppWindow w:windows){
                    if(!w.removed&&!w.closing&&w.display==displayId){
                        return new int[]{Math.max(1,w.canvasWidth),Math.max(1,w.canvasHeight)};
                    }
                }
                return null;
            }

            @Override public List<TransferPolicy.DropTarget> collectTargets(String excludeSourceWindowId){
                List<TransferPolicy.DropTarget> out=new ArrayList<>();
                boolean pickerMode=(excludeSourceWindowId==null);
                if(spatialMode()||desktopMode()){
                    List<AppWindow> visible=new ArrayList<>();
                    for(AppWindow w:windows){
                        if(w.removed||w.closing||w.windowId.equals(excludeSourceWindowId))continue;
                        if(pickerMode||(desktopMode()?desktop.visible(w.windowId):spatial.isVisible(w.windowId)))visible.add(w);
                    }
                    visible.sort((a,b)->Float.compare(a.getTranslationZ(),b.getTranslationZ()));
                    for(AppWindow w:visible){
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t!=null)out.add(t);
                    }
                }else if(parallelMode()){
                    for(AppWindow w:windows){
                        if(w.removed||w.closing)continue;
                        if(excludeSourceWindowId!=null&&excludeSourceWindowId.equals(w.windowId))continue;
                        if(!pickerMode&&parallelTile(w)<0)continue;
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t!=null)out.add(t);
                    }
                }else if(hyperMode()){
                    for(AppWindow w:windows){
                        if(w.removed||w.closing)continue;
                        if(excludeSourceWindowId!=null&&excludeSourceWindowId.equals(w.windowId))continue;
                        if(!pickerMode&&!isHyperWindowOnScreen(w.windowId))continue;
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t!=null)out.add(t);
                    }
                }else if(openCanvasMode()){
                    List<TransferPolicy.DropTarget> focused=new ArrayList<>();
                    for(AppWindow w:windows){
                        if(w.removed||w.closing)continue;
                        if(excludeSourceWindowId!=null&&excludeSourceWindowId.equals(w.windowId))continue;
                        int slot=openCanvasSlot(w);
                        if(!pickerMode&&slot<0)continue;
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t==null)continue;
                        if(slot>=0&&slot==openCanvas.focusedSlot())focused.add(t);
                        else out.add(t);
                    }
                    out.addAll(focused);
                }else if(oneStepMode()){
                    int maxSide=oneStepController!=null?oneStepController.sideSlotCount():0;
                    List<TransferPolicy.DropTarget> primaryList=new ArrayList<>();
                    for(AppWindow w:windows){
                        if(w.removed||w.closing)continue;
                        if(excludeSourceWindowId!=null&&excludeSourceWindowId.equals(w.windowId))continue;
                        boolean isPrimary=slots.primaryCard(w.id)||oneStepVideo.owns(w.id);
                        int slot=oneStepSlot(w);
                        if(!pickerMode&&!isPrimary&&(slot<1||slot>maxSide||!oneStepController.isOpen()))continue;
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t==null)continue;
                        if(isPrimary)primaryList.add(t);else out.add(t);
                    }
                    out.addAll(primaryList);
                }else{
                    // STAGE mode: side rail cards first, then primary card members sorted by z-order.
                    List<AppWindow> primaryMembers=new ArrayList<>();
                    boolean iconMode=iconRail();
                    boolean hideRail=railHidden();
                    for(AppWindow w:windows){
                        if(w.removed||w.closing)continue;
                        if(excludeSourceWindowId!=null&&excludeSourceWindowId.equals(w.windowId))continue;
                        if(slots.primaryCard(w.id)){
                            primaryMembers.add(w);
                        }else if(pickerMode||!hideRail){
                            float l,tp,r,b;
                            if(iconMode&&w.badge!=null&&w.badge.getWidth()>0){
                                l=w.badge.getX();tp=w.badge.getY();
                                r=l+w.badge.getWidth();b=tp+w.badge.getHeight();
                            }else{
                                l=(float)w.x.value;tp=(float)w.y.value;r=(float)(w.x.value+w.width.value);b=(float)(w.y.value+w.height.value);
                            }
                            TransferPolicy.DropTarget t=buildDropTarget(w,l,tp,r,b);
                            if(t!=null)out.add(t);
                        }
                    }
                    primaryMembers.sort((a,b)->Float.compare(a.getTranslationZ(),b.getTranslationZ()));
                    for(AppWindow w:primaryMembers){
                        TransferPolicy.DropTarget t=buildDropTarget(w);
                        if(t!=null)out.add(t);
                    }
                }
                return out;
            }

            private final RectF headerBounds=new RectF();

            @Override public float transferHeaderBottom(RectF shelf){
                return oneStepMode()&&oneStepController!=null?oneStepController.transferHeaderBottom(shelf):0f;
            }

            @Override public TransferPolicy.DropTarget openLauncherTarget(TransferPolicy.DropTarget icon){
                if(!oneStepMode()||oneStepController==null||ending||paused||stopped||switchingDefinition||service==null
                        ||icon.launcherComponent==null||!icon.launcherComponent.startsWith(icon.packageName+"/"))return null;
                AppWindow w=oneStepLaunchTarget(icon.launcherComponent,icon.userId,oneStepController.sideSlotCount());
                return w==null?null:buildDropTarget(w);
            }

            @Override public TransferPolicy.DropTarget hitTest(float x,float y,String excludeSourceWindowId){
                if(y>=0&&y<transferHeaderBottom(headerBounds)){
                    OneStepHeaderView.LaunchApp app=oneStepController.transferAppAt(x,y,headerBounds);
                    if(app==null)return null; // Controls, gaps and the add button never target a window beneath.
                    RectF b=headerBounds;
                    AppWindow w=app.instance>=0?byId(app.instance):null;
                    if(app.runState==OneStepHeaderView.RunState.IDLE){
                        // A non-representative member of a split card can also appear in the catalog.
                        for(AppWindow candidate:windows){
                            if(candidate.userId==app.userId&&app.packageName.equals(candidate.packageName)){
                                w=candidate;
                                break;
                            }
                        }
                        if(w==null)return TransferPolicy.DropTarget.launcher(app.component,app.packageName,
                                app.userId,app.label,b.left,b.top,b.right,b.bottom);
                    }
                    if(w==null||w.removed||w.closing||w.userId!=app.userId||!app.packageName.equals(w.packageName)
                            ||w.windowId.equals(excludeSourceWindowId))return null;
                    return buildDropTarget(w,b.left,b.top,b.right,b.bottom);
                }
                // A shelf drag has no source. Null denotes a picker (including hidden windows),
                // while a physical drop must only hit windows actually present in the scene.
                String exclude=excludeSourceWindowId==null?"":excludeSourceWindowId;
                return TransferPolicy.hitTest(collectTargets(exclude),x,y,exclude);
            }

            @Override public void onHover(TransferPolicy.DropTarget target,float x,float y){
                if(hyperMode()&&scene!=null&&scene.getWidth()>0){
                    float pos=hyperSession.vertical()?y:x;
                    float extent=hyperSession.vertical()?hyperViewportHeight():scene.getWidth();
                    int dir=TransferPolicy.edgeScrollDirection(pos,extent,dp(TransferPolicy.EDGE_SCROLL_ZONE_DP));
                    if(dir!=transferEdgeScrollDir){
                        transferEdgeScrollDir=dir;
                        main.removeCallbacks(transferEdgeScrollTick);
                        if(dir!=0)main.postDelayed(transferEdgeScrollTick,120L);
                    }
                }else if(transferEdgeScrollDir!=0){
                    transferEdgeScrollDir=0;
                    main.removeCallbacks(transferEdgeScrollTick);
                }
            }

            @Override public void onDragEnded(){
                if(transferEdgeScrollDir!=0){
                    transferEdgeScrollDir=0;
                    main.removeCallbacks(transferEdgeScrollTick);
                }
            }

            @Override public void prepareTarget(TransferDelivery delivery,Runnable onReady,
                    java.util.function.Consumer<String> onFailed){
                AppWindow w=transferWindow(delivery);
                if(w==null){onFailed.accept("目标窗口已关闭或已变化");return;}
                TransferPreparation pending=new TransferPreparation(delivery,onReady,onFailed);
                transferPreparation=pending;
                select(w,pending.selected);
                pending.run();
            }

            @Override public void cancelPreparation(TransferDelivery delivery){
                TransferPreparation pending=transferPreparation;
                if(pending==null||pending.delivery!=delivery)return;
                transferPreparation=null;
                main.removeCallbacks(pending);
                selection.cancelContinuation(pending.selected);
                if(parallelSelection!=null&&parallelSelection.after()==pending.selected)cancelParallelSelection();
            }

            @Override public void cancelSourceTouch(String windowId,int displayId){
                AppWindow source=byWindowId(windowId);
                if(source!=null&&source.display==displayId&&source.touching)source.cancelTouch();
            }

            @Override public void completeSyntheticDropOnSource(String windowId,int displayId,float cx,float cy){
                IWorkbenchService remote=service;
                AppWindow source=byWindowId(windowId);
                if(remote==null||displayId<=0||source==null||source.display!=displayId
                        ||source.removed||source.closing||!source.touching||source.lastTouch==null)return;
                MotionEvent saved=source.lastTouch;
                if(saved.getPointerCount()!=1){source.cancelTouch();return;}
                long downTime=saved.getDownTime();
                // Keep the original device, pointer id and nanosecond down time. A synthetic
                // reposition is only for the native drag catcher, never for the linked peer.
                MotionEvent move=MotionEvent.obtainNoHistory(saved);
                try{
                    move.setAction(MotionEvent.ACTION_MOVE);
                    move.setLocation(cx,cy);
                    move.addBatch(SystemClock.uptimeMillis(),cx,cy,1f,1f,0);
                    remote.liveTouch(displayId,move,session);
                }catch(Exception ignored){source.cancelTouch();return;}
                finally{move.recycle();}
                main.postDelayed(()->{
                    if(!source.touching||source.display!=displayId||source.lastTouch!=saved
                            ||saved.getDownTime()!=downTime)return;
                    if(service!=remote||ending||paused||source.removed||source.closing){source.cancelTouch();return;}
                    MotionEvent position=MotionEvent.obtainNoHistory(saved);
                    position.setAction(MotionEvent.ACTION_MOVE);
                    position.addBatch(SystemClock.uptimeMillis(),cx,cy,1f,1f,0);
                    MotionEvent up=MotionEvent.obtainNoHistory(position);
                    position.recycle();
                    try{
                        up.setAction(MotionEvent.ACTION_UP);
                        forwardVerified(source,up);
                    }finally{up.recycle();source.finishTouch();}
                },20L);
            }

            @Override public void pasteTextToTarget(TransferDelivery delivery,String text,java.util.function.Consumer<String> onDone){
                if(text==null||text.isEmpty()){onDone.accept("没有可粘贴的文字");return;}
                IWorkbenchService remote=service;
                int display=delivery.displayId();
                if(remote==null||!transferFocused(delivery)){onDone.accept("目标窗口已变化");return;}
                try{remote.focusLiveWindow(display,session);}
                catch(Exception error){onDone.accept("目标窗口无法聚焦");return;}
                main.postDelayed(()->{
                    if(!delivery.active())return;
                    if(service!=remote||!transferFocused(delivery)){onDone.accept("目标窗口已变化");return;}
                    if(!delivery.claim())return;
                    android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
                    if(cm==null){onDone.accept("剪贴板不可用");return;}
                    try{cm.setPrimaryClip(android.content.ClipData.newPlainText("工作台跨窗传输",text));}
                    catch(RuntimeException error){onDone.accept("无法复制文字");return;}
                    try{
                        remote.liveKey(display,KeyEvent.KEYCODE_PASTE,session);
                        onDone.accept("已发送粘贴。若未显示，请在输入框中长按粘贴");
                    }catch(Exception error){
                        onDone.accept("已复制到剪贴板，请在 "+delivery.target.label+" 中长按粘贴");
                    }
                },90L);
            }

            @Override public void dispatchShareToTarget(TransferDelivery delivery,TransferPolicy.ActionOption option,
                    cn.paperfly.workbench.model.TransferPayload payload,java.util.function.Consumer<String> onDone){
                IWorkbenchService remote=service;
                if(remote==null||!transferFocused(delivery)){onDone.accept("目标窗口已变化");return;}
                TransferPolicy.DropTarget target=delivery.target;
                int display=delivery.displayId();
                final String action=option.action!=null?option.action:payload.shareAction();
                final boolean textOnlyAction=Intent.ACTION_VIEW.equals(action)
                        ||Intent.ACTION_WEB_SEARCH.equals(action)
                        ||Intent.ACTION_SEARCH.equals(action)
                        ||Intent.ACTION_PROCESS_TEXT.equals(action);
                final String[] uris=textOnlyAction?new String[0]:payload.uriArray();
                final String mime=textOnlyAction?"text/plain":payload.mimeType;
                final String text=option.overrideText!=null?option.overrideText:payload.text;
                final String activityClass=option.activityClass;
                final boolean useShellHelper=!BridgeState.readyFrom(BridgeSource.ROOT);
                final int hostUser=android.os.Process.myUid()/100_000;
                worker.execute(()->{
                    if(!delivery.active())return;
                    String shellGrantRecipient=null,appGrantRecipient=null;
                    boolean accepted=false;
                    try{
                        if(uris.length>0){
                            if(target.userId==hostUser){
                                appGrantRecipient=LiveIntentDispatcher.grantFromHost(StageActivity.this,display,
                                        target.packageName,target.userId,uris,false);
                            }
                            if(useShellHelper&&hostUser==0){
                                shellGrantRecipient=LiveIntentDispatcher.grantFromHost(StageActivity.this,
                                        display,target.packageName,target.userId,uris,true);
                            }
                        }
                        if(!delivery.claim())return;
                        Bundle res=remote.dispatchLiveShareTarget(display,target.packageName,
                                activityClass,target.userId,action,mime,text,uris,session);
                        boolean ok=res!=null&&res.getBoolean("success");
                        accepted=ok;
                        String detail=res!=null?res.getString("detail",""):"";
                        main.post(()->{
                            if(!delivery.active())return;
                            if(ok){
                                if(service==remote&&transferFocused(delivery))focusCurrent();
                                onDone.accept("已传到 "+target.label+" · "+option.label);
                            }else{
                                onDone.accept(detail.isEmpty()?"无法投递到 "+target.label:detail);
                            }
                        });
                    }catch(Throwable error){
                        main.post(()->onDone.accept("投递失败，请改用系统分享"));
                    }finally{
                        if(!accepted&&appGrantRecipient!=null){
                            LiveIntentDispatcher.revokeFromHost(StageActivity.this,appGrantRecipient,uris);
                        }
                        if(shellGrantRecipient!=null){
                            LiveIntentDispatcher.revokeFromHost(StageActivity.this,shellGrantRecipient,uris);
                        }
                    }
                });
            }

            @Override public void openSystemChooser(cn.paperfly.workbench.model.TransferPayload payload){
                if(payload==null||payload.isEmpty())return;
                Intent share=new Intent(payload.shareAction()).setType(payload.mimeType);
                if(payload.hasText())share.putExtra(Intent.EXTRA_TEXT,payload.text);
                if(payload.hasStreams()){
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    android.content.ClipData grants=new android.content.ClipData("工作台分享",new String[]{payload.mimeType},
                            new android.content.ClipData.Item(android.net.Uri.parse(payload.uris.get(0))));
                    for(int i=1;i<payload.uris.size();i++)grants.addItem(new android.content.ClipData.Item(android.net.Uri.parse(payload.uris.get(i))));
                    share.setClipData(grants);
                    if(payload.isMultiple()){
                        ArrayList<android.net.Uri> list=new ArrayList<>(payload.uris.size());
                        for(String u:payload.uris)list.add(android.net.Uri.parse(u));
                        share.putParcelableArrayListExtra(Intent.EXTRA_STREAM,list);
                    }else{
                        share.putExtra(Intent.EXTRA_STREAM,android.net.Uri.parse(payload.uris.get(0)));
                    }
                }
                externalPicker=true;
                Intent chooser=Intent.createChooser(share,"发送到其他应用");
                chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                        new ComponentName[]{new ComponentName(StageActivity.this,ShareRelayActivity.class)});
                try{startActivity(chooser);}
                catch(Exception error){externalPicker=false;notice("无法打开系统分享面板");}
            }

            @Override public android.graphics.drawable.Drawable iconForTarget(TransferPolicy.DropTarget target){
                if(target==null)return null;
                AppWindow w=target.windowId!=null?byWindowId(target.windowId):null;
                if(w!=null&&w.badge!=null&&w.badge.icon!=null){
                    Drawable cached=w.badge.icon.getDrawable();
                    if(cached!=null)return cached;
                }
                if(w!=null&&w.component!=null){
                    String key=w.userId+":"+w.component;
                    AppCatalog.IconLookup lookup=AppCatalog.get(StageActivity.this)
                            .lookupIcon(key,w.component,getResources(),false);
                    if(lookup.state==AppCatalog.IconState.READY&&lookup.drawable!=null)return lookup.drawable;
                }
                // Never run synchronous PackageManager IPC on the UI thread; resolver loads fallback off-thread.
                return null;
            }

            @Override public void showNotice(String message){notice(message);}
            @Override public void setContentGrabEnabled(boolean enabled){
                updateDeepPressConfig(deepPressDragConfig.withEnabled(enabled));
            }

            // Older helpers only expose liveSliceBounds. A failed strict check never falls back.
            private IWorkbenchService legacyGrabService;
            private boolean mayGrab(IWorkbenchService remote,int displayId,String windowId) throws android.os.RemoteException {
                return remote==legacyGrabService ? remote.liveSliceBounds(displayId,windowId,session)!=null
                        : remote.canGrabLiveContent(displayId,windowId,session);
            }

            @Override public void inspectWindowContent(int displayId,String windowId,int canvasX,int canvasY,
                    java.util.function.Consumer<Bundle> onResult){
                IWorkbenchService remote=service;
                if(remote==null||displayId<=0||windowId==null||ending||paused||stopped){
                    main.post(()->onResult.accept(null));
                    return;
                }
                worker.execute(()->{
                    Bundle res=null;
                    try{res=remote.inspectLiveContent(displayId,windowId,canvasX,canvasY,session);}
                    catch(Throwable ignored){}
                    if(res!=null&&res.getBoolean(LiveContentInspector.KEY_OK)){
                        legacyGrabService=res.getBoolean(LiveContentInspector.KEY_GRAB_CHECK)?null:remote;
                    }
                    final Bundle delivered=res;
                    main.post(()->onResult.accept(delivered));
                });
            }

            @Override public android.graphics.RectF mapCanvasRectToScene(String windowId,int left,int top,int right,int bottom){
                AppWindow w=byWindowId(windowId);
                if(w==null||w.removed||w.closing||w.canvasWidth<=0||w.canvasHeight<=0)return null;
                android.graphics.RectF rect=new android.graphics.RectF(left,top,right,bottom);
                if(w.cropApplied)w.contentCropMatrix.mapRect(rect);
                float sx=(float)(w.width.value/Math.max(1,w.canvasWidth));
                float sy=(float)(w.height.value/Math.max(1,w.canvasHeight));
                float wx=(float)w.x.value;
                float wy=(float)w.y.value;
                float wr=wx+(float)w.width.value;
                float wb=wy+(float)w.height.value;
                rect.set(
                        Math.max(wx,Math.min(wr,wx+rect.left*sx)),
                        Math.max(wy,Math.min(wb,wy+rect.top*sy)),
                        Math.max(wx,Math.min(wr,wx+rect.right*sx)),
                        Math.max(wy,Math.min(wb,wy+rect.bottom*sy)));
                return rect.width()>4f&&rect.height()>4f?rect:null;
            }

            @Override public void captureWindowImageRect(String windowId,int left,int top,int right,int bottom,
                    java.util.function.Consumer<Bitmap> onBitmap){
                AppWindow w=byWindowId(windowId);
                if(w==null||w.removed||w.closing||!w.ready||w.activityPaused||w.activeSurface==null
                        ||w.canvasWidth<=0||w.canvasHeight<=0
                        ||w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE){
                    main.post(()->onBitmap.accept(null));
                    return;
                }
                int l=Math.max(0,Math.min(w.canvasWidth,left));
                int t=Math.max(0,Math.min(w.canvasHeight,top));
                int r=Math.max(l,Math.min(w.canvasWidth,right));
                int b=Math.max(t,Math.min(w.canvasHeight,bottom));
                if(r-l<ContentGrabPolicy.MIN_IMAGE_EDGE_PX||b-t<ContentGrabPolicy.MIN_IMAGE_EDGE_PX){
                    main.post(()->onBitmap.accept(null));
                    return;
                }
                final int expectedDisplay=w.display;
                final int expectedCanvasRevision=w.canvasRevision;
                final SurfaceTexture surface=w.activeSurface;
                final android.graphics.Rect srcRect=new android.graphics.Rect(l,t,r,b);
                final IWorkbenchService remote=service;
                worker.execute(()->{
                    if(remote==null||expectedDisplay<=0){main.post(()->onBitmap.accept(null));return;}
                    try{
                        // Re-verify live display ownership and non-secure state in the privileged service before copy.
                        if(!mayGrab(remote,expectedDisplay,windowId)){
                            main.post(()->onBitmap.accept(null));
                            return;
                        }
                    }catch(Throwable ignored){
                        main.post(()->onBitmap.accept(null));
                        return;
                    }
                    StageFrameCopy.copyRect(surface,srcRect,1600,main,bmp->{
                        AppWindow after=byWindowId(windowId);
                        if(bmp!=null&&(after!=w||after.removed||after.closing||after.activityPaused
                                ||after.display!=expectedDisplay
                                ||after.canvasRevision!=expectedCanvasRevision
                                ||after.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE)){
                            if(!bmp.isRecycled())bmp.recycle();
                            onBitmap.accept(null);
                            return;
                        }
                        onBitmap.accept(bmp);
                    });
                });
            }

            @Override public void copyTextToClipboard(String text,java.util.function.Consumer<String> onDone){
                if(text==null||text.isEmpty()){onDone.accept("没有可复制的内容");return;}
                android.content.ClipboardManager cm=getSystemService(android.content.ClipboardManager.class);
                if(cm==null){onDone.accept("剪贴板不可用");return;}
                try{
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("工作台内容抓取",text));
                    onDone.accept("已复制到剪贴板");
                }catch(RuntimeException error){
                    onDone.accept("无法写入剪贴板");
                }
            }

            @Override public String windowLabel(String windowId){
                AppWindow w=byWindowId(windowId);
                return w!=null&&w.name!=null?w.name:"";
            }

            @Override public int windowCanvasRevision(String windowId){
                AppWindow w=byWindowId(windowId);
                return w!=null&&!w.removed&&!w.closing?w.canvasRevision:-1;
            }

            @Override public void verifyWindowClearForGrab(String windowId,int displayId,int expectedCanvasRevision,
                    java.util.function.Consumer<Boolean> onResult){
                AppWindow w=byWindowId(windowId);
                if(w==null||w.removed||w.closing||!w.ready||w.activityPaused
                        ||w.display!=displayId||displayId<=0
                        ||(expectedCanvasRevision>=0&&w.canvasRevision!=expectedCanvasRevision)
                        ||w.secureWindow.kind()!=SecureWindowPolicy.KIND_NONE){
                    main.post(()->onResult.accept(false));
                    return;
                }
                final IWorkbenchService remote=service;
                if(remote==null){
                    main.post(()->onResult.accept(false));
                    return;
                }
                worker.execute(()->{
                    boolean ok=false;
                    try{
                        ok=mayGrab(remote,displayId,windowId);
                    }catch(Throwable ignored){
                        ok=false;
                    }
                    final boolean serviceClear=ok;
                    main.post(()->{
                        AppWindow after=byWindowId(windowId);
                        boolean stillClear=serviceClear&&after==w&&!after.removed&&!after.closing
                                &&after.ready&&!after.activityPaused&&after.display==displayId
                                &&(expectedCanvasRevision<0||after.canvasRevision==expectedCanvasRevision)
                                &&after.secureWindow.kind()==SecureWindowPolicy.KIND_NONE;
                        onResult.accept(stillClear);
                    });
                });
            }
        };
    }

    private float windowTouchSceneX(AppWindow w,MotionEvent event){
        if(externalStageActive()){
            return (float)(w.x.value+(event.getX()/Math.max(1,w.canvasWidth))*w.width.value);
        }
        return event.getRawX()-transferSceneLoc[0];
    }

    private float windowTouchSceneY(AppWindow w,MotionEvent event){
        if(externalStageActive()){
            return (float)(w.y.value+(event.getY()/Math.max(1,w.canvasHeight))*w.height.value);
        }
        return event.getRawY()-transferSceneLoc[1];
    }

    private TransferPreparation transferPreparation;

    private AppWindow transferWindow(TransferDelivery delivery){
        if(!delivery.active()||ending||paused||stopped||switchingDefinition||service==null)return null;
        AppWindow w=byId(delivery.target.instance);
        return w!=null&&!w.removed&&!w.closing&&w.available
                &&delivery.matches(w.id,w.windowId,w.packageName,w.userId,w.display)?w:null;
    }

    private boolean transferFocused(TransferDelivery delivery){
        AppWindow w=transferWindow(delivery);
        return w!=null&&w.ready&&w.display>0&&!w.failed&&!stageSurfaceBlocksInput(w)
                &&!railNeedsResume(w)&&inputTarget()==w;
    }

    /** Selection handles reveal/resume for each mode. Waiting never selects the window again. */
    private final class TransferPreparation implements Runnable {
        final TransferDelivery delivery;
        final Runnable onReady;
        final java.util.function.Consumer<String> onFailed;
        final long deadline=SystemClock.uptimeMillis()+8000L;
        boolean selectionComplete;
        final Runnable selected=()->selectionComplete=true;

        TransferPreparation(TransferDelivery delivery,Runnable onReady,java.util.function.Consumer<String> onFailed){
            this.delivery=delivery;
            this.onReady=onReady;
            this.onFailed=onFailed;
        }

        @Override public void run(){
            if(transferPreparation!=this||!delivery.waiting())return;
            AppWindow w=transferWindow(delivery);
            if(w==null||w.failed&&!w.retrying){
                onFailed.accept("目标窗口已关闭或打开失败");
            }else if(SystemClock.uptimeMillis()>=deadline){
                onFailed.accept("等待 "+w.name+" 启动超时");
            }else if(selectionComplete&&transferFocused(delivery)){
                if(delivery.ready(w.display))onReady.run();
            }else{
                main.postDelayed(this,120L);
            }
        }
    }
    private void scheduleRotatedImeRefresh(AppWindow target){
        int generation=imeRouteGeneration;
        if(target==null||!canRebindIme(generation))return;
        int inputGeneration=target.portraitInputGeneration;
        // Wait for WindowManager to replace the rotated IME surface. A new tap owns its own focus.
        localRoot.postDelayed(()->{
            if(canRebindIme(generation)&&target==inputTarget()&&inputGeneration==target.portraitInputGeneration
                    &&WindowCompat.isImeVisible(localRoot.getRootWindowInsets()))rebindLiveIme(generation);
        },350L);
    }
    private boolean canRecoverPhoneIme(AppWindow w){
        return externalStageActive()&&externalPresenter!=null&&externalPresenter.canRecoverPhoneIme()
                &&w==inputTarget()&&canRebindIme(imeRouteGeneration)&&imeLayer!=null&&!imeLayer.rebinding();
    }
    private boolean phoneImeVisible(){
        return WindowCompat.isImeVisible(localRoot.getRootWindowInsets(),localRoot);
    }
    private boolean phoneImeTapCurrent(PhoneImeTap tap,AppWindow w){
        return tap.target==w&&tap.display==w.display&&tap.input==w.portraitInputGeneration
                &&tap.dialogs==dialogNavGeneration&&tap.route==imeRouteGeneration
                &&SystemClock.uptimeMillis()-tap.uptimeMs<PhoneImeRecovery.EXPIRES_MS
                &&externalStageActive()&&externalPresenter.canRecoverPhoneIme()
                &&w==inputTarget()&&canRebindIme(tap.route)&&canProbeActivity(w)&&imeSceneSettled();
    }
    private void cancelTapRecovery(){
        phoneImeTap=null;
        if(showingImeTap==null&&!dismissingExternalIme)return;
        showingImeTap=null;
        dismissingExternalIme=false;
        if(imeLayer!=null)imeLayer.cancelRebind();
        // The incoming press, editor or modal selects its own focus target.
        focusGate.invalidate();
    }
    private void dismissExternalPhoneIme(){
        if(imeLayer==null||imeLayer.rebinding()||!externalStageActive()||!phoneImeVisible()
                ||externalPresenter==null||externalPresenter.editingCompanionText())return;
        phoneImeTap=null;
        focusGate.invalidate();
        if(imeLayer.dismissPhoneIme(()->dismissingExternalIme&&externalStageActive()&&phoneImeVisible()
                &&externalPresenter!=null&&!externalPresenter.editingCompanionText(),
                ()->dismissingExternalIme=false)){
            dismissingExternalIme=true;
            focusPicker();
        }
    }
    private void recoverTapKeyboard(PhoneImeTap tap){
        if(imeLayer==null||imeLayer.rebinding())return;
        // The host anchor receives focus asynchronously. Recheck the original target
        // on that frame too, before actually showing the phone keyboard.
        if(imeLayer.rebind(()->showingImeTap==tap&&phoneImeTapCurrent(tap,tap.target)&&!phoneImeVisible(),()->{
            showingImeTap=null;
            if(canRebindIme(tap.route))focusCurrent();
        })){
            showingImeTap=tap;
            focusPicker();
        }
    }
    private void cancelImeRebind(){
        phoneImeTap=null;
        showingImeTap=null;
        dismissingExternalIme=false;
        imeRouteGeneration++;
        if(imeLayer!=null)imeLayer.cancelRebind();
    }
    private boolean phoneKeyboardRequested(){
        return externalPresenter!=null&&externalPresenter.usesPhoneKeyboard();
    }
    private void setExternalImeOnPhone(boolean enabled,boolean retry,boolean user){
        retryLocalImeOnResume=false;
        cancelImeRebind();
        int generation=imeRouteGeneration;
        IWorkbenchService remote=service;
        if(remote==null||ending)return;
        for(AppWindow w:windows){
            w.portraitInputGeneration++;
            w.portraitImeKnown=false;
            w.portraitImeVisible=false;
            w.portraitProbedAt=0;
            w.imeResize.clear();
            w.imeInsetTop=1f;
        }
        boolean refresh=!paused&&!stopped;
        boolean extended=externalStageActive();
        Runnable check=user&&extended&&refresh?keyboardMoveCheck(remote,generation,enabled):null;
        worker.execute(()->{
            int result=LiveImePolicy.FAILED;
            try{
                if(extended&&!enabled){
                    try{result=remote.setLiveImeRoute(true,false,session);}
                    catch(RemoteException|UnsupportedOperationException|LinkageError unsupported){
                        // Legacy helpers expose only phone vs. in-app routing.
                    }
                }
                if((result&LiveImePolicy.ROUTE_SUPPORTED)==0)result=remote.setLiveImeOnPhone(enabled,session);
            }catch(RemoteException|RuntimeException|LinkageError error){
                android.util.Log.w("WorkbenchScene","Unable to switch keyboard display",error);
            }
            boolean failed=(result&LiveImePolicy.FAILED)!=0;
            boolean limited=(result&LiveImePolicy.SYSTEM_MANAGED)!=0;
            // Explicitly reselecting a location also clears a stale binding on the same display.
            if(refresh&&(user||LiveImePolicy.needsRebind(result,enabled)))main.post(()->rebindLiveIme(generation));
            if(check!=null&&!failed&&!limited)main.postDelayed(check,500L);
            if(!failed&&!user)return;
            main.post(()->{
                if(ending||service!=remote||imeRouteGeneration!=generation||phoneKeyboardRequested()!=enabled)return;
                boolean external=externalStageActive();
                retryLocalImeOnResume=failed&&!external&&!retry;
                if(paused||stopped)return;
                if(!external){
                    if(failed)notice(retry?"未能恢复窗口内键盘，请重新打开工作台"
                            :"未能恢复窗口内键盘，返回工作台时会重试");
                }else if(failed||limited){
                    if(enabled)noticePhoneImeFailure();
                    else notice("部分窗口无法在外屏显示键盘，可使用本机输入法");
                }else if(user)notice(enabled?"请点外屏输入框，在本机输入":"请点外屏输入框，在应用窗口内输入");
            });
        });
        if(extended)externalPresenter.syncMouseOutput();
    }
    // A policy readback alone does not tell us whether Android detached the old IME window.
    // Only an explicit settings change gets this check. A new touch owns its own focus.
    private Runnable keyboardMoveCheck(IWorkbenchService remote,int generation,boolean phone){
        AppWindow target=inputTarget();
        if(target==null||target.display<=0)return null;
        int display=target.display,input=target.portraitInputGeneration,dialogs=dialogNavGeneration;
        java.util.function.BooleanSupplier current=()->canRebindIme(generation)&&service==remote
                &&externalStageActive()&&phoneKeyboardRequested()==phone&&dialogNavGeneration==dialogs
                &&target==inputTarget()&&!target.removed&&!target.closing&&target.display==display
                &&target.portraitInputGeneration==input;
        return ()->{
            if(!current.getAsBoolean())return;
            if(!phone){
                if(WindowCompat.isImeVisible(localRoot.getRootWindowInsets(),localRoot))rebindLiveIme(generation);
                return;
            }
            worker.execute(()->{
                try{
                    if(remote.staleWindowIme(display,session))main.post(()->{
                        if(current.getAsBoolean())rebindLiveIme(generation);
                    });
                }catch(RemoteException|RuntimeException|LinkageError unsupported){
                    // Older services retain the initial focus handoff.
                }
            });
        };
    }

    private void noticePhoneImeFailure(){
        notice("未能启用本机输入法，请重新激活工作台或用「键盘输入」手动发送");
    }
    private boolean rebindLiveIme(int generation){
        if(!canRebindIme(generation)||imeLayer==null)return false;
        if(imeLayer.rebinding())return true;
        if(!imeLayer.rebind(()->{if(canRebindIme(generation))focusCurrent();}))return false;
        focusPicker();
        return true;
    }
    private boolean canRebindIme(int generation){
        return generation==imeRouteGeneration&&!ending&&!isFinishing()&&!isDestroyed()
                &&!paused&&!stopped&&!switchingDefinition&&!externalPicker&&activeDialog==null
                &&(externalPresenter==null||!externalPresenter.editingCompanionText());
    }
    private boolean externalStageActive(){return externalPresenter!=null&&externalPresenter.isActive();}
    private float stageDensity(){return externalPresenter!=null?externalPresenter.stageDensity():getResources().getDisplayMetrics().density;}
    private int stageDensityDpi(){return externalPresenter!=null?externalPresenter.stageDensityDpi():getResources().getDisplayMetrics().densityDpi;}
    private android.graphics.Rect stageBounds(){return externalPresenter!=null?externalPresenter.stageBounds():WindowCompat.currentWindowBounds(this);}
    private android.graphics.Rect stageMaxBounds(){return externalPresenter!=null?externalPresenter.stageMaxBounds():WindowCompat.maximumWindowBounds(this);}
    private void showExternalDisplaySettings(boolean preferLocalPhone){
        showExternalDisplaySettings(preferLocalPhone,null,null);
    }
    private void showExternalDisplaySettings(boolean preferLocalPhone,View anchor,Runnable onBack){
        if(ending||externalPresenter==null)return;
        externalPresenter.showPanel(preferLocalPhone,externalStageActive()?null:anchor,onBack);
    }
    // A fold or density change can lift the primary (40dp) above handles kept at the old density.
    // Match their original order without touching any app surfaces or changing their focus.
    private void syncChromeDensity(){
        if(splitDivider==null||chromeDensityDpi==stageDensityDpi())return;
        chromeDensityDpi=stageDensityDpi();
        portraitHint.setTranslationZ(dp(47));
        secureWindowBanner.setTranslationZ(dp(47.5f));
        imeCompatBanner.setTranslationZ(dp(47.25f));
        toolbar.setTranslationZ(dp(30));
        capsuleDropOverlay.setTranslationZ(dp(68));
        topRailHandle.setTranslationZ(dp(48));
        FrameLayout.LayoutParams handle=(FrameLayout.LayoutParams)topRailHandle.getLayoutParams();
        int width=dp(TopRailHandle.TOUCH_WIDTH_DP),height=dp(TopRailHandle.TOUCH_HEIGHT_DP);
        if(handle.width!=width||handle.height!=height){
            handle.width=width;handle.height=height;
            topRailHandle.setLayoutParams(handle);
        }
        powerOverlay.setTranslationZ(dp(49));
        addCard.setTranslationZ(dp(4));
        parallelDividers.setTranslationZ(dp(48));
        floatingHub.setTranslationZ(dp(60));
        hyperDividers.setTranslationZ(dp(48));
        hyperQuickNav.setTranslationZ(dp(58));
        parallelWindowControls.setTranslationZ(dp(49));
        openCanvasOverlay.setTranslationZ(dp(49));
        board.setTranslationZ(dp(24));
        dockDragOverlay.setTranslationZ(dp(75));
        splitDivider.setTranslationZ(dp(50));
    }
    private void syncModeControllerDensities(){
        installDock(externalStageActive()?stageDensityDpi():0);
        syncChromeDensity();
        float d=externalStageActive()?stageDensity():0f;
        if(desktopController!=null)desktopController.setDisplayDensity(d);
        if(board!=null)board.setDisplayDensity(stageDensity());
        if(ribbon!=null)ribbon.setDisplayDensity(d);
        if(canvasController!=null)canvasController.setDisplayDensity(d);
    }
    private boolean handleDesktopShortcut(KeyEvent e){
        if(!e.isAltPressed())return false;
        int key=e.getKeyCode();
        boolean closeKey=key==KeyEvent.KEYCODE_F4||(e.isCtrlPressed()&&key==KeyEvent.KEYCODE_W);
        boolean snapKey=!e.isCtrlPressed()&&(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT
                ||key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN);
        if(!closeKey&&!snapKey)return false;
        if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
            keyboard.commandDown(e);keyboard.release(service,session);
            AppWindow focused=inputTarget();
            if(focused==null)return true;
            DesktopSession.Window win=desktop.get(focused.windowId);
            if(win==null)return true;
            if(closeKey){
                remove(focused);
            }else if(key==KeyEvent.KEYCODE_DPAD_LEFT){
                if(desktop.snap(win,DesktopSession.Snap.LEFT)){rememberDesktopRatio(focused,win);commitDesktopChange(win.id,true);}
            }else if(key==KeyEvent.KEYCODE_DPAD_RIGHT){
                if(desktop.snap(win,DesktopSession.Snap.RIGHT)){rememberDesktopRatio(focused,win);commitDesktopChange(win.id,true);}
            }else if(key==KeyEvent.KEYCODE_DPAD_UP){
                desktop.toggleMax(win);rememberDesktopRatio(focused,win);commitDesktopChange(win.id,true);
            }else if(key==KeyEvent.KEYCODE_DPAD_DOWN){
                if(win.maximized()){desktop.toggleMax(win);rememberDesktopRatio(focused,win);commitDesktopChange(win.id,true);}
                else{desktop.minimize(win);commitDesktopChange(win.id,false);}
            }
        }
        return true;
    }
    private StageExternalPresenter createExternalPresenter(){
        return new StageExternalPresenter(this,localRoot,backdropHost,worker,new StageExternalPresenter.Host(){
            @Override public boolean isAlive(){return !ending&&!isDestroyed();}
            @Override public boolean isForeground(){return !ending&&!isDestroyed()&&!paused&&!stopped;}
            @Override public IBinder stageSession(){return session;}
            @Override public boolean hasProtectedContent(){
                for(AppWindow w:windows){
                    if(SecureWindowPolicy.isProtected(w.secureWindow.kind())&&w.getAlpha()>0f
                            &&w.isShown()&&w.getGlobalVisibleRect(new android.graphics.Rect()))return true;
                }
                return false;
            }
            @Override public void setScreenshotFrame(boolean enabled){
                externalScreenshotFrame=enabled;
                for(AppWindow w:windows)if(w.mirror!=null)w.mirror.setScreenshotFrame(enabled);
            }
            @Override public Set<Integer> ownedLiveDisplayIds(){
                Set<Integer> ids=new HashSet<>();
                for(AppWindow w:windows)if(w.display>0)ids.add(w.display);
                return ids;
            }
            @Override public WorkspaceMode currentWorkspaceMode(){return workspaceMode();}
            @Override public String activeAppName(){
                AppWindow w=inputTarget();
                return w==null?null:cardName(w);
            }
            @Override public String activeAppPackage(){
                AppWindow w=inputTarget();
                return w==null?null:w.packageName;
            }
            @Override public int activeAppUserId(){
                AppWindow w=inputTarget();
                return w==null?0:w.userId;
            }
            @Override public void switchWorkspaceMode(WorkspaceMode targetMode,boolean awaitOutputLayout){
                if(!ending&&targetMode!=null)applyAppearance(style,targetMode,awaitOutputLayout);
            }
            @Override public void setImeOnPhone(boolean enabled,boolean user){setExternalImeOnPhone(enabled,false,user);}
            @Override public void onStageMetricsChanged(boolean externalActive){
                syncScreenOrientation();
                if(!externalActive&&!externalStageActive())externalDesktopFullscreen=false;
                if(desktopController!=null)desktopController.setTrayExternalActive(externalStageActive());
                syncPlayerBrightness();
                syncModeControllerDensities();
                for(AppWindow w:windows){
                    if(w.requested)w.reflowAfterOpen=true;
                    w.explicitDensityChange=true;
                }
                geometry=null;normalCanvasGeometry=null;fullscreenCanvasGeometry=null;enlargedCanvasGeometry=null;enlargedFullscreenCanvasGeometry=null;layoutDirty=true;
                // A mode notification can precede the new Presentation layout. The scene's
                // layout listener will resize the canvases once the new bounds are real.
                if(externalActive&&externalStageActive()&&(desktopMode()||workspaceMode()==WorkspaceMode.STAGE)
                        &&(scene.getWidth()!=externalPresenter.stageWidth()||scene.getHeight()!=externalPresenter.stageHeight()))return;
                relayout(false,externalActive);
            }
            @Override public void onExternalDpiStateChanged(){
                if(desktopWindowMenu!=null&&desktopWindowMenu.isShowing())desktopWindowMenu.dismiss();
                if(stageMenuDialog instanceof WorkbenchDialog && stageMenuDialog.isShowing() && externalStageActive()){
                    StageMenu.updateExternalDpi((WorkbenchDialog)stageMenuDialog,
                            externalPresenter.effectiveGlobalDpi(),
                            externalPresenter.defaultGlobalDpi(),
                            externalPresenter.customGlobalDpi()>0,
                            externalPresenter.quickGlobalDpiOptions());
                }
            }
            @Override public void onAppScaleChanged(String packageName){
                onAppScaleChanged(packageName,-1);
            }
            @Override public void onAppScaleChanged(String packageName,int userId){
                if(desktopWindowMenu!=null&&desktopWindowMenu.isShowing())desktopWindowMenu.dismiss();
                for(AppWindow w:windows){
                    if(packageName.equals(w.packageName)&&(userId<0||w.userId==userId)){
                        w.explicitDensityChange=true;
                        if(w.requested)w.reflowAfterOpen=true;
                    }
                }
                layoutDirty=true;
                relayout(false);
            }
            @Override public boolean dispatchExternalTouch(MotionEvent event){
                return dispatchStageTouchPipeline(event);
            }
            @Override public boolean dispatchExternalGenericMotion(MotionEvent event){
                return dispatchStageGenericMotion(event,true);
            }
            @Override public boolean dispatchExternalKey(KeyEvent event){
                return StageActivity.this.dispatchKeyEvent(event);
            }
            @Override public void focusCurrent(){StageActivity.this.focusCurrent();}
            @Override public int activeTargetDisplayId(){
                AppWindow w=inputTarget();
                if(w==null||!w.ready||stageSurfaceBlocksInput(w)||railNeedsResume(w))return -1;
                return w.display;
            }
            @Override public boolean forwardKeyEventToDisplay(int displayId,KeyEvent event){
                if(displayId<=0||service==null||externalPresenter.reconnecting())return false;
                for(AppWindow w:windows){
                    if(w.display==displayId){
                        if(!w.ready||stageSurfaceBlocksInput(w)||railNeedsResume(w))return false;
                        return keyboard.forward(service,session,displayId,event);
                    }
                }
                return false;
            }
            @Override public void cancelStageTouches(){cancelPresentationTouches();}
            @Override public void suspendExternalInput(){
                cancelImeRebind();
                keyboard.release(service,session);
                if(!isForeground())return;
                // Keep the phone's wait screen in charge even if a remote editor was
                // mid-show. Dropping the old connection prevents typing into a hidden app.
                int generation=imeRouteGeneration;
                if(imeLayer!=null)imeLayer.rebind(()->{
                    if(!externalPresenter.reconnecting()&&canRebindIme(generation))focusCurrent();
                });
                focusPicker();
            }
            @Override public void onLocalImeFocused(){cancelTapRecovery();}
            @Override public void beforeLocalSceneDetach(Runnable move){StageActivity.this.beforeLocalSceneDetach(move);}
            @Override public void endMouseHover(){desktopMouse.exit();}
            @Override public void onBackApp(){backFromGesture();}
            @Override public void onCycleWindow(boolean reverse){cycleWindow(reverse);}
            @Override public void onToggleFullscreen(){
                if(!desktopMode()){setFullscreen(!presentation.workspaceFullscreen());return;}
                if(!externalStageActive()||activeDialog!=null||ending||paused||switchingDefinition)return;
                desktopController.cancel();
                externalDesktopFullscreen=!externalDesktopFullscreen;
                setFloatingControlsVisible(false);
                syncDesktopWindows();
                layoutDirty=true;
                relayout(false);
            }
            @Override public void onOpenMenu(){windowMenu();}
            @Override public void onShelf(){if(transferController!=null)transferController.showShelf();}
            @Override public boolean modalOpen(){return activeDialog!=null||externalPicker||switchingDefinition;}
            @Override public void onPickApp(){pickApp();}
            @Override public AppPanel externalAppPicker(){return StageActivity.this.externalAppPicker();}
            @Override public void onOpenCombinations(){manageWorkspaces();}
            @Override public void onOpenAppearance(){editStyle();}
            @Override public void showDialog(WorkbenchDialog dialog,boolean preferLocalPhone){
                showWorkbenchDialog(dialog,preferLocalPhone);
            }
            @Override public void syncTouchLayer(){StageActivity.this.syncTouchLayer();}
            @Override public void syncRefreshRate(){configureFullscreenWindow();}
            @Override public void onDefaultDisplayChanged(){if(ribbonBacking.onDefaultDisplayChanged())syncRibbonBacking();}
            @Override public void notice(String message){StageActivity.this.notice(message);}
        });
    }
    private int dp(float n){return Math.round(n*stageDensity());}
    private TextView text(String value,int sp){TextView t=new TextView(this);t.setText(value);t.setTextSize(sp);t.setTextColor(Color.rgb(232,241,242));t.setGravity(Gravity.CENTER_VERTICAL);return t;}
}
