    private String focusedParallelCardId(){
        WorkspaceCard card=slots.card(parallelFocus==null?slots.primary():parallelFocus.id);
        return parallelTiles.replacementTarget(card==null?null:card.id);
    }
    private int focusedParallelTile(){return parallelTiles.indexOf(focusedParallelCardId());}
    private void selectParallelWindow(AppWindow w,Runnable after,
                                      NotificationRoutes.Opening notificationOpening,int notificationAttempt){
        WorkspaceCard card=slots.card(w.id);
        if(card==null)return;
        if(parallelTiles.indexOf(card.id)<0)restoreParallelGrid();
        CardPlacement placement=parallelTiles.select(card.id,focusedParallelCardId());
        if(placement==null&&parallelTiles.hasPins()){
            TransferPreparation pending=transferPreparation;
            if(pending!=null&&pending.selected==after){
                pending.onFailed.accept("请先将接收应用放入未固定的格位");return;
            }
            chooseParallelSlot(cardName(w),target->requestParallelSelection(w,parallelTiles.replace(card.id,target),false,after,notificationOpening,notificationAttempt));
            return;
        }
        requestParallelSelection(w,placement,false,after,notificationOpening,notificationAttempt);
    }
    private void cancelParallelSelection(){
        if(parallelSelection==null)return;
        parallelSelection=null;
        if(parallelInsertPreviewSlot>=0){parallelInsertPreviewSlot=-1;applyParallelResizePreview();}
    }
    private void requestParallelSelection(AppWindow w,CardPlacement placement,boolean drop,Runnable after){
        requestParallelSelection(w,placement,drop,after,null,0);
    }
    private void requestParallelSelection(AppWindow w,CardPlacement placement,boolean drop,Runnable after,
                                          NotificationRoutes.Opening notificationOpening,int notificationAttempt){
        if(ending||switchingDefinition||w.removed||w.closing||placement==null)return;
        cancelParallelSelection();
        ParallelSelection selected=new ParallelSelection(w,placement,drop,after);
        parallelSelection=selected;
        resumeRailCard(w,()->{
            if(parallelSelection!=selected){
                onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
                return;
            }
            if(w.ready){commitParallelSelection(selected);return;}
            if(!drop&&parallelTile(w)>=0){focusParallelWindow(w);applyParallelFrame();focusCurrent();}
            boolean wasFailed=w.failed;
            ensureCardLoading(w,true,true);
            if(!wasFailed&&w.available)notice("正在打开 "+w.name);
        },()->{
            if(parallelSelection==selected){
                cancelParallelSelection();
                handleNotificationResumeCancelled(notificationOpening,notificationAttempt,w);
            }else{
                onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
            }
        },w,false);
    }
    private void failWindowSelection(AppWindow w,boolean waitingForUnlock){
        WorkbenchNotificationListener.prune(this);
        // Cancel the transfer before openFailed drops its continuation for unlock.
        TransferPreparation pending=transferPreparation;
        if(pending!=null&&pending.delivery.target.instance==w.id&&pending.delivery.waiting())
            pending.onFailed.accept("目标窗口已关闭或打开失败");
        // A lock prompt revokes permission to close the old card. The selection
        // itself can survive until unlock, unless another request supersedes it.
        if(oneStepReplacement!=null&&oneStepReplacement.incoming==w.id)oneStepReplacement=null;
        if(waitingForUnlock){w.cancelColdHandoff();discardProtectedFrames(w);}
        else discardExitFrame(w);
        selection.openFailed(w.id,waitingForUnlock);
        if(parallelSelection==null||!sameCardWindow(parallelSelection.window(),w))return;
        cancelParallelSelection();
        notice("暂时无法打开 "+w.name);
    }
    private void commitParallelSelection(ParallelSelection selected){
        if(parallelSelection!=selected||!parallelMode()||railPresentationBlocked())return;
        AppWindow w=selected.window();
        syncParallelTiles();
        WorkspaceCard card=slots.card(w.id);
        CardPlacement placement=selected.placement();
        if(w.removed||w.closing||!w.ready||card==null||!card.id.equals(placement.source())
                ||!parallelTiles.commit(placement)){
            cancelParallelSelection();
            return;
        }
        parallelSelection=null;
        parallelInsertPreviewSlot=-1;
        boolean revealed=placement.action()!=CardPlacement.Action.FOCUS;
        focusParallelWindow(w);
        if(revealed){syncParallelVisibleToDraft();setParallelControlsVisible(false);}
        if(revealed||layoutDirty){liveReflow=true;layoutDirty=true;relayout(true);}
        else applyParallelFrame();
        focusCurrent();refreshDock();saveState();
        if(appPanel!=null)appPanel.refresh();
        if(selected.after()!=null&&!paused&&!stopped)selected.after().run();
        syncRailActivity();
    }
    private void focusParallelWindow(AppWindow w){focusParallelWindow(w,true);}
    private void focusParallelWindow(AppWindow w,boolean updateDock){
        WorkspaceCard card=slots.card(w.id);
        if(card!=null)parallelTiles.focused(card.id);
        if(parallelFocus==w)return;
        AppWindow previous=parallelFocus==null?inputTarget():parallelFocus;
        keyboard.release(service,session);
        if(previous!=null&&previous!=w)previous.cancelTouch();
        parallelFocus=w;
        syncFocusedScreenOn();
        if(updateDock)refreshDock();
    }
    private void notice(String message){if(!ending)Toast.makeText(this,message,Toast.LENGTH_SHORT).show();}
    private void updateTitle(){
        for(AppWindow w:windows)if(w.id==slots.primary()){
            String name=cardName(w);
            toolbar.appName(name);
            if(topRailHandle!=null)topRailHandle.appName(name);
            if(externalPresenter!=null)externalPresenter.updateActiveApp(name,w.packageName,w.userId);
        }
    }
    private WorkspaceMode workspaceMode(){return presentation.workspaceMode();}
    private WorkspaceModeSpec modeSpec(){return presentation.modeSpec();}
    private boolean parallelMode(){return presentation.parallelMode();}
    private boolean desktopMode(){return workspaceMode()==WorkspaceMode.PC_DESKTOP;}
    private DesktopSession.Window desktopWindow(AppWindow w){
        DesktopSession.Window existing=desktop.get(w.windowId);
        if(existing!=null)return existing;
        return desktop.add(w.windowId,w.preferenceKey==null?null:windowPreferences.desktopRatios.get(w.preferenceKey));
    }
    private void rememberDesktopRatio(AppWindow w,DesktopSession.Window window){
        if(w.preferenceKey!=null)updateWindowPreferences(windowPreferences.withRatio(w.preferenceKey,window.ratio()));
    }
    private void updateWindowPreferences(WindowPreferences next){
        if(windowPreferences.equals(next))return;
        windowPreferences=next;
        saveMenuPreferences();
    }
    private void updateDesktopViewport(){
        desktop.viewport(scene.getWidth(),scene.getHeight()-desktopBottomInset,stageDensity(),
                externalDesktopFullscreen&&externalStageActive(),windowPreferences.enabled(Option.COMPACT_DESKTOP_TITLE),
                windowPreferences.taskbarHeight);
    }
    private void syncDesktopWindows(){
        updateDesktopViewport();
        for(AppWindow w:windows)if(!w.removed)desktopWindow(w);
    }
    private void focusDesktop(AppWindow w){
        desktop.raise(desktopWindow(w));
        focusIndependentWindow(w);
    }
    private void commitDesktopChange(String id,boolean sizeChanged){
        if(!desktopMode()||ending||switchingDefinition||paused)return;
        AppWindow changed=byWindowId(id);
        if(changed==null)return;
        changed.cancelTouch();
        DesktopSession.Window front=desktop.front();
        if(front!=null)focusIndependentWindow(byWindowId(front.id));
        else keyboard.release(service,session);
        if(sizeChanged){
            liveReflow=true;
            resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                    presentation.workspaceFullscreen(),false,Collections.singletonList(changed));
        }
        arrange(false);
        focusCurrent();
        railActivityFailed=false;
        syncRailActivity();
        saveState();
        refreshDock();
    }
    private String desktopPinLabel(String component){
        DockEntry location=draft.snapshot().options.dockLocation(component);
        return location==null?"固定到任务栏":location.isFolder()?"从文件夹移到任务栏":"从任务栏取消固定";
    }
    private boolean desktopMenuReady(){
        return desktopMode()&&!ending&&!paused&&!switchingDefinition&&activeDialog==null&&draft!=null;
    }
    private void showTaskbarPins(){
        if(!desktopMenuReady())return;
        new DockPreferencesPanel(this,()->draft.snapshot().options,this::updateOptions,
                this::showWorkbenchDialog,this::dockAppLabel,dockFolders,true).pickPins(null);
    }
    private void showDesktopStart(){
        if(!desktopMenuReady())return;
        List<DesktopPanels.Entry> recent=new ArrayList<>();
        for(int index=0;index<desktop.size()&&recent.size()<4;index++){
            AppWindow w=byWindowId(desktop.recentId(index));
            if(w==null||w.removed||w.closing)continue;
            recent.add(new DesktopPanels.Entry(w.name,w.badge.icon.getDrawable(),()->{
                if(desktopMenuReady()&&byWindowId(w.windowId)==w&&!w.removed&&!w.closing)select(w);
            }));
        }
        showWorkbenchDialog(DesktopPanels.start(this,desktopController.menuAnchor(),recent,this::pickApp,
                desktopController::addShortcuts,this::showTaskbarPins,this::showDesktopAppearance,this::windowMenu,
                externalStageActive()));
    }
    private void withDesktopTaskWindow(int id,java.util.function.BiConsumer<AppWindow,DesktopSession.Window> action){
        if(!desktopMode()||ending||paused||switchingDefinition)return;
        AppWindow w=byId(id);
        if(dockCard(w)==null)return;
        DesktopSession.Window target=desktop.get(w.windowId);
        if(target!=null)action.accept(w,target);
    }
    private void applyDesktopAppearance(WindowPreferences next){
        if(!desktopMenuReady())return;
        boolean heightChanged=next.taskbarHeight!=windowPreferences.taskbarHeight;
        updateWindowPreferences(next);
        desktopController.configureAppearance(next);
        syncDesktopTrayMonitors();
        if(heightChanged||next.enabled(Option.COMPACT_DESKTOP_TITLE)!=desktop.compactTitle()){
            liveReflow=true;
            layoutDirty=true;
            applyingTaskbarHeight=heightChanged;
            try{relayout(true);}finally{applyingTaskbarHeight=false;}
        }
    }
    private void showDesktopTaskbarMenu(View anchor){
        if(!desktopMenuReady())return;
        List<DesktopTaskbarRightClick.BarAction> spec=DesktopTaskbarRightClick.barActions(
                desktop.size()>0,desktop.front()!=null);
        List<DockPopover.Action> actions=new ArrayList<>(spec.size());
        for(DesktopTaskbarRightClick.BarAction item:spec){
            switch(item){
                case TILE->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.LAYOUT_GRID,item.label,false,
                        ()->arrangeDesktop(true)));
                case CASCADE->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PC_DESKTOP,item.label,false,
                        ()->arrangeDesktop(false)));
                case RELOAD->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.REFRESH,item.label,false,
                        this::reloadDesktop));
                case SHOW_DESKTOP->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.COLLAPSE,item.label,false,
                        this::toggleDesktopShowDesktop));
                case RESTORE_WINDOWS->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.RESET,item.label,false,
                        this::toggleDesktopShowDesktop));
                case TASKBAR_HEIGHT->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.SLIDERS,
                        DesktopTaskbarRightClick.heightEntryLabel(windowPreferences.taskbarHeight),false,false,
                        ()->showDesktopTaskbarHeightMenu(anchor)));
                case PIN_APPS->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PIN,item.label,false,
                        this::showTaskbarPins));
                case DESKTOP_SETTINGS->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.APPEARANCE,item.label,false,
                        this::showDesktopAppearance));
                case WORKSPACE_MENU->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.MENU,item.label,false,
                        ()->{if(desktopMenuReady())windowMenu();}));
            }
        }
        presentDockMenu(anchor,"任务栏",new WorkbenchIcon(WorkbenchIcon.Kind.PC_DESKTOP,WorkbenchUi.MUTED),actions);
    }
    private void showDesktopTaskbarHeightMenu(View anchor){
        if(!desktopMenuReady())return;
        WindowPreferences.TaskbarHeight current=windowPreferences.taskbarHeight;
        List<DockPopover.Action> actions=new ArrayList<>(WindowPreferences.TaskbarHeight.values().length);
        for(WindowPreferences.TaskbarHeight height:WindowPreferences.TaskbarHeight.values()){
            actions.add(new DockPopover.Action(
                    height==current?WorkbenchIcon.Kind.CHECK:WorkbenchIcon.Kind.SLIDERS,
                    DesktopTaskbarRightClick.heightLabel(height),false,
                    ()->applyDesktopAppearance(windowPreferences.withTaskbarHeight(height))));
        }
        presentDockMenu(anchor,"任务栏高度",new WorkbenchIcon(WorkbenchIcon.Kind.SLIDERS,WorkbenchUi.MUTED),actions);
    }
    private void showDesktopAppearance(){
        if(!desktopMenuReady())return;
        showWorkbenchDialog(DesktopPanels.settings(this,()->windowPreferences,desktopController::addShortcuts,
                this::showTaskbarPins,()->editStyle(null,this::showDesktopAppearance,"桌面设置"),
                this::applyDesktopAppearance));
    }
    private DesktopTrayMonitor ensureDesktopTrayMonitor(){
        if(desktopTrayMonitor==null){
            desktopTrayMonitor=new DesktopTrayMonitor(this,new DesktopTrayMonitor.Listener(){
                @Override public void onVolumeChanged(int percent,boolean muted){
                    if(ending)return;
                    if(desktopController!=null)desktopController.updateTrayVolume(percent,muted);
                    if(desktopTrayPopup!=null)desktopTrayPopup.updateVolume(percent,muted);
                }
                @Override public void onBluetoothChanged(DesktopTrayPolicy.BluetoothState state){
                    if(ending)return;
                    if(desktopController!=null)desktopController.updateTrayBluetooth(state);
                    if(desktopTrayPopup!=null)desktopTrayPopup.updateBluetooth(state);
                }
            });
        }
        return desktopTrayMonitor;
    }
    private boolean desktopTrayVisible(){
        return desktopMode()&&desktop.showsTaskbar()&&!paused&&!stopped&&!ending&&desktopController!=null;
    }
    private boolean desktopTrayPowerActive(){
        return desktopTrayVisible()
                &&DesktopTrayPolicy.needsPowerSampling(windowPreferences.desktopTray,
                desktopTrayPopup!=null,desktopController.isTrayBarCollapsed());
    }
    private boolean desktopTrayMemoryActive(){
        return desktopTrayVisible()
                &&DesktopTrayPolicy.needsMemorySampling(windowPreferences.desktopTray,
                desktopTrayPopup!=null,desktopController.isTrayBarCollapsed());
    }
    private void scheduleDesktopTrayMemory(){
        main.removeCallbacks(desktopTrayMemoryTick);
        if(desktopTrayMemoryActive()&&!powerMonitoringActive()){
            main.postDelayed(desktopTrayMemoryTick,DESKTOP_TRAY_MEMORY_INTERVAL_MS);
        }
    }
    private void refreshDesktopTrayMemory(){
        if(!desktopTrayVisible())return;
        long[] kb=systemMemoryKb();
        DesktopTrayPolicy.MemoryBrief brief=DesktopTrayPolicy.formatMemory(kb[0],kb[1]);
        desktopController.updateTrayMemory(brief);
        if(desktopTrayPopup!=null)desktopTrayPopup.updateMemory(brief);
    }
    private void syncDesktopTrayMonitors(){
        if(ending)return;
        boolean active=desktopTrayVisible();
        boolean popupOpen=desktopTrayPopup!=null;
        boolean collapsed=desktopController==null||desktopController.isTrayBarCollapsed();
        if(desktopController!=null){
            desktopController.setTrayExternalActive(externalStageActive());
        }
        boolean listenBt=active&&DesktopTrayPolicy.needsBluetoothMonitor(windowPreferences.desktopTray,popupOpen,collapsed);
        boolean listenVol=active&&DesktopTrayPolicy.needsVolumeMonitor(windowPreferences.desktopTray,popupOpen,collapsed);
        if(listenBt||listenVol||desktopTrayMonitor!=null){
            DesktopTrayMonitor monitor=ensureDesktopTrayMonitor();
            monitor.setListening(listenBt,listenVol);
            if(active&&desktopController!=null){
                if(listenBt)desktopController.updateTrayBluetooth(monitor.bluetoothState());
                if(listenVol)desktopController.updateTrayVolume(monitor.volumePercent(),monitor.muted());
            }
        }
        if(desktopTrayMemoryActive())refreshDesktopTrayMemory();
        if(powerMonitoringActive())schedulePower(true);
        else stopPowerSampling();
        scheduleDesktopTrayMemory();
    }
    private void toggleDesktopTrayPopup(View anchor){
        if(desktopTrayPopup!=null){
            desktopTrayPopup.dialog.dismiss();
            return;
        }
        if(!desktopMenuReady()||!desktop.showsTaskbar()
                ||!DesktopTrayPolicy.showChevron(windowPreferences.desktopTray))return;
        cn.paperfly.workbench.model.DesktopTrayPreferences trayPrefs=windowPreferences.desktopTray;
        boolean needBt=trayPrefs.placement(cn.paperfly.workbench.model.DesktopTrayPreferences.Item.BLUETOOTH)
                !=cn.paperfly.workbench.model.DesktopTrayPreferences.Placement.HIDDEN;
        boolean needVol=trayPrefs.placement(cn.paperfly.workbench.model.DesktopTrayPreferences.Item.VOLUME)
                !=cn.paperfly.workbench.model.DesktopTrayPreferences.Placement.HIDDEN;
        boolean needPower=trayPrefs.placement(cn.paperfly.workbench.model.DesktopTrayPreferences.Item.POWER)
                !=cn.paperfly.workbench.model.DesktopTrayPreferences.Placement.HIDDEN;
        boolean needMem=trayPrefs.placement(cn.paperfly.workbench.model.DesktopTrayPreferences.Item.MEMORY)
                !=cn.paperfly.workbench.model.DesktopTrayPreferences.Placement.HIDDEN;
        DesktopTrayMonitor monitor=(needBt||needVol)?ensureDesktopTrayMonitor():null;
        if(monitor!=null)monitor.setListening(needBt,needVol);
        DesktopTrayPolicy.BluetoothState bt=needBt?monitor.bluetoothState():DesktopTrayPolicy.BluetoothState.NONE;
        int volPct=needVol?monitor.volumePercent():0;
        boolean volMuted=!needVol||monitor.muted();
        DesktopTrayPolicy.PowerBrief powerBrief=needPower
                ?DesktopTrayPolicy.formatPower(powerMonitor.latest())
                :DesktopTrayPolicy.PowerBrief.UNAVAILABLE;
        DesktopTrayPolicy.MemoryBrief memoryBrief;
        if(needMem){
            long[] kb=systemMemoryKb();
            memoryBrief=DesktopTrayPolicy.formatMemory(kb[0],kb[1]);
            desktopController.updateTrayMemory(memoryBrief);
        }else{
            memoryBrief=DesktopTrayPolicy.MemoryBrief.UNAVAILABLE;
        }
        View effectiveAnchor=anchor!=null?anchor:desktopController.trayAnchor();
        DesktopTrayPopup popup=new DesktopTrayPopup(this,effectiveAnchor,trayPrefs,
                externalStageActive(),volPct,volMuted,bt,powerBrief,memoryBrief,new DesktopTrayPopup.Actions(){
            @Override public void onVolumeSeek(int percent){if(monitor!=null)monitor.setMediaVolumePercent(percent);}
            @Override public void onVolumeSeekDone(){if(monitor!=null)monitor.syncVolumeNow();}
            @Override public void onToggleMute(){if(monitor!=null)monitor.toggleMute();}
            @Override public void onOpenBluetooth(){openBluetoothSettings();}
            @Override public void onOpenPower(){showMemory(desktopController.trayAnchor(),null);}
            @Override public void onOpenMemory(){showMemory(desktopController.trayAnchor(),null);}
            @Override public void onScreenshot(){triggerDesktopTrayScreenshot();}
            @Override public void onOpenSettings(){showDesktopAppearance();}
        });
        desktopTrayPopup=popup;
        desktopController.setTrayPopupOpen(true);
        showWorkbenchDialog(popup.dialog);
        if(powerMonitoringActive())schedulePower(true);
        else stopPowerSampling();
        scheduleDesktopTrayMemory();
    }
    private void openBluetoothSettings(){
        if(ending||paused||stopped||switchingDefinition)return;
        try{
            startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
        }catch(Exception unavailable){
            notice("无法打开系统蓝牙设置");
        }
    }
    private void triggerDesktopTrayScreenshot(){
        if(ending||paused||stopped||switchingDefinition)return;
        if(externalStageActive()&&externalPresenter!=null){
            externalPresenter.takeScreenshot();
        }else{
            notice("连接外接显示器后可使用外屏截图");
        }
    }
    private void showDesktopSettings(){
        if(!desktopMode()||ending||paused||switchingDefinition||activeDialog!=null)return;
        setFloatingControlsVisible(false);
        WorkbenchDialog menu=new WorkbenchDialog(this,"排列窗口","仅作用于未最小化的窗口",300);
        menu.row(WorkbenchIcon.Kind.LAYOUT_GRID,"平铺窗口","并排显示，互不遮挡",false,false,()->arrangeDesktop(true));
        menu.row(WorkbenchIcon.Kind.PC_DESKTOP,"层叠窗口","恢复默认尺寸，依次错开",false,false,()->arrangeDesktop(false));
        menu.row(WorkbenchIcon.Kind.REFRESH,"重载画面","按当前窗口大小重新适配，保留布局",false,false,this::reloadDesktop);
        menu.row(WorkbenchIcon.Kind.APPEARANCE,"桌面设置","任务栏、图标与标题栏",true,false,this::showDesktopAppearance);
        showWorkbenchDialog(menu);
    }
    private void probeDesktopRefresh(IWorkbenchService remote){
        if(refreshProbeRunning)return;
        refreshProbeRunning=true;
        DesktopSession.Window front=desktop.front();
        worker.execute(()->{
            Bundle result=null;
            try{result=remote.liveInputStatus(session);}
            catch(Exception error){android.util.Log.w("WorkbenchScene","Desktop refresh status failed",error);}
            Bundle status=result;
            main.post(()->{
                refreshProbeRunning=false;
                if(ending||service!=remote)return;
                if(status!=null)liveSurfaceRefresh=status.getBoolean(WorkbenchService.LIVE_SURFACE_REFRESH);
                if(!desktopMode()||paused||stopped||switchingDefinition||desktop.front()!=front||activeDialog!=null)return;
                if(liveSurfaceRefresh==null)notice("未能确认服务状态，请重试");
                else reloadDesktop();
            });
        });
    }
    private void reloadDesktop(){
        if(!desktopMode()||ending||paused||stopped||switchingDefinition)return;
        if(desktop.front()==null){notice("请先从任务栏打开窗口");return;}
        IWorkbenchService remote=service;
        if(remote==null||desktop.moving()||resizing||!stageChromeReady()){
            notice("窗口尚未就绪，请稍后重试");return;
        }
        if(liveSurfaceRefresh==null){probeDesktopRefresh(remote);return;}
        List<AppWindow> targets=new ArrayList<>();
        for(AppWindow w:windows){
            if(!desktop.visible(w.windowId)||w.removed||w.closing||w.returningToSystem||w.returnAfterOpen
                    ||!w.ready||w.display<=0||w.activeSurface==null||w.activityPaused||stageSurfaceBlocksInput(w)
                    ||w.load!=null||w.inputResize!=null||w.desktopRebinding)continue;
            w.cancelTouch();
            targets.add(w);
        }
        if(targets.isEmpty()){notice("窗口尚未就绪，请稍后重试");return;}
        // Preserve the density chosen when the user last resized each window.
        liveReflow=true;
        resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,
                presentation.workspaceFullscreen(),false,targets);
        // Changed canvases already have a producer update and a matching-frame fence.
        // Even when dimensions match, reconnect the existing queue to refresh stale output.
        for(AppWindow w:targets)if(w.inputResize==null)refreshDesktopSurface(w,remote);
        arrange(false);
        notice("正在重载画面");
    }
    private void refreshDesktopSurface(AppWindow w,IWorkbenchService remote){
        SurfaceTexture texture=w.activeSurface;
        int display=w.display,revision=w.canvasRevision;
        String id=w.windowId;
        // A static app may still be waiting for the frame of a previous resize.
        CanvasSize pending=w.requestedCanvas;
        if(pending==null||w.bufferEdge>0)w.sizeRenderTarget();
        else texture.setDefaultBufferSize(pending.width,pending.height);
        // Older helpers cancel active pointers on rebind. Keep new drags out of
        // that path until it returns. Direct replacements leave input connected.
        boolean direct=liveSurfaceRefresh;
        w.desktopRebinding=!direct;
        worker.execute(()->{
            boolean success=false;
            try{
                Surface surface=new Surface(texture);
                try{
                    if(direct)success=remote.refreshLiveSurface(display,id,surface,session);
                    else{
                        Bundle result=remote.rebindInstanceSurface(id,surface,session);
                        success=result!=null&&result.getBoolean("success")&&result.getInt("displayId")==display;
                    }
                }finally{surface.release();}
            }catch(Exception error){android.util.Log.w("WorkbenchScene","Desktop surface refresh failed",error);}
            boolean rebound=success;
            main.post(()->{
                w.desktopRebinding=false;
                if(!rebound&&!ending&&!paused&&!stopped&&!switchingDefinition&&desktopMode()&&service==remote
                        &&byWindowId(id)==w&&desktop.visible(id)&&w.display==display
                        &&w.activeSurface==texture&&w.canvasRevision==revision)notice("画面未能重载，请重试");
            });
        });
    }
    private void arrangeDesktop(boolean tile){
        if(!desktopMode()||ending||paused||switchingDefinition)return;
        if(desktop.front()==null){notice("请先从任务栏打开窗口");return;}
        if(!desktop.arrange(tile)){notice("空间不足，请先最小化部分窗口");return;}
        liveReflow=true;
        layoutDirty=true;
        relayout(true);
    }
    private void toggleDesktopShowDesktop(){
        if(!desktopMode()||ending||switchingDefinition||paused)return;
        if(!desktop.toggleShowDesktop())return;
        for(AppWindow w:windows)w.cancelTouch();
        DesktopSession.Window front=desktop.front();
        if(front!=null)focusIndependentWindow(byWindowId(front.id));
        else keyboard.release(service,session);
        arrange(false);
        focusCurrent();
        railActivityFailed=false;
        syncRailActivity();
        refreshDock();
    }
    private void drawDesktopWindows(){
        float step=dp(15)/(2f*Math.max(1,desktop.size()));
        DesktopSession.Window front=desktop.front();
        int total=0,visibleCount=0;
        for(int i=0;i<windows.size();i++){
            AppWindow w=windows.get(i);
            DesktopSession.Window window=desktop.get(w.windowId);
            if(window==null)continue;
            total++;
            if(!window.minimized)visibleCount++;
            w.badge.setVisibility(View.INVISIBLE);
            w.chrome.setVisibility(View.GONE);
            w.parallelHidden=window.minimized;
            w.setImportantForAccessibility(window.minimized?View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            float z=dp(4)+2*step*window.z;
            w.setTranslationZ(z);
            w.setAlpha(window.minimized?0:1);
            positionDesktopWindow(w,window);
            desktopController.update(window,w.name,w.badge.icon.getDrawable(),window==front,z+step,w.effectiveCornerRadiusPx());
        }
        desktopController.updateStatus(total,visibleCount,desktopPowerSummary);
    }
    private void positionDesktopWindow(AppWindow w,DesktopSession.Window window){
        if(window==null)return;
        // Keep the live TextureView attached. Alpha alone would leave a hidden touch target.
        window.fitCanvas(w.canvasWidth,w.canvasHeight);
        float left=window.minimized?-window.width-dp(32):window.left+window.insetX;
        float top=window.top+window.insetY,width=window.width-2*window.insetX,height=window.height-2*window.insetY;
        w.x.snap(left);w.y.snap(top);w.width.snap(width);w.height.snap(height);w.tilt.snap(0);
        w.pose.applyBounds(w,left,top,width,height,w.canvasWidth,w.canvasHeight);
        w.syncClipBounds(false,0,0,0,0);
        w.syncContentCrop(false,width,height);
        w.syncOutline();
    }
    private boolean spatialMode(){return workspaceMode()==WorkspaceMode.SPATIAL_CANVAS;}
    private void showSpatialSettings(){
        showSpatialSettings(null,null);
    }
    private void showSpatialSettings(View anchor,Runnable onBack){
        if(!spatialMode()||ending||paused||switchingDefinition||activeDialog!=null)return;
        showWorkbenchDialog(SpatialDisplayPanel.create(this,anchor,board,spatial,externalDisplay,
                ()->showExternalDisplaySettings(false),onBack,()->{
                    if(!spatialMode()||ending||paused||stopped||switchingDefinition||activeDialog!=null)return;
                    AppWindow focused=byWindowId(spatial.focusedId());
                    if(focused!=null&&!focused.removed&&!focused.closing)slots.select(focused.id);
                    switchWorkspaceMode(WorkspaceMode.STAGE);
                }));
    }
    private void showSpatialWindowMenu(String id){
        if(!spatialMode()||ending||paused||switchingDefinition||activeDialog!=null)return;
        AppWindow window=byWindowId(id);
        if(window==null)return;
        boolean canSlice=window.ready&&!window.activityPaused;
        boolean canPhysical=PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)&&window.display>0&&window.ready&&!window.removed&&!window.closing;
        WindowActionSpec spec=WindowActionSpec.build(WorkspaceMode.SPATIAL_CANVAS,id.equals(spatial.focusedId()),false,
                spatial.canRestore(),true,window.region!=null,canSlice,canPhysical,false,false,false,false,false,false,PairSync.OFF);
        WorkbenchDialog menu=WindowActionMenu.create(this,null,window.name,window.badge.icon.getDrawable(),spec,null,
                new WindowActionMenu.Callbacks(){
            @Override public void toggleEnlarge(){
                if(spatial.canRestore()){restoreTemporaryLayout();return;}
                if(!spatialMode()||ending||paused||switchingDefinition||byWindowId(id)!=window)return;
                spatial.rememberView(board.navigating());
                setFloatingControlsVisible(false);
                previewParallelEdge(0);
                select(window);
            }
            @Override public boolean requiresNativeCanvas(){
                return WindowCanvasPolicy.requiresNativeCanvas(Build.MANUFACTURER,window.component);
            }
            @Override public AppDisplayProfile.Mode displayMode(){return window.displayProfile.mode;}
            @Override public void setDisplayMode(AppDisplayProfile.Mode mode){
                if(activeDialog==null&&canAdaptSpatialWindow(window))
                    saveDisplayProfile(window.packageName,window.displayProfile.withMode(mode),window);
            }
            @Override public void adjustSlice(){editSlice(window);}
            @Override public void toggleSlice(){
                if(window.region==null)editSlice(window); else restoreSlice(window);
            }
            @Override public void openOnPhysical(){StageActivity.this.openOnPhysicalDisplay(window);}
            @Override public void closeWindow(){if(byWindowId(id)==window)remove(window);}
        });
        spatialWindowMenu=menu;
        showWorkbenchDialog(menu);
    }
    private boolean canAdaptSpatialWindow(AppWindow w){
        return spatialMode()&&!ending&&!paused&&!stopped&&!switchingDefinition&&!w.closing&&byWindowId(w.windowId)==w;
    }
    private void focusSpatial(AppWindow w){
        spatial.focus(w.windowId);
        focusIndependentWindow(w);
    }
    private void focusIndependentWindow(AppWindow w){
        selection.clear();
        if(slots.primary()==w.id)return;
        keyboard.release(service,session);
        slots.select(w.id);
        if(draft!=null)draft.options(draft.snapshot().options.remember(w.component));
        updateTitle();
        syncFocusedScreenOn();
    }
    private void syncSpatialWindows(){
        if(scene==null||scene.getWidth()<=0||scene.getHeight()<=0)return;
        spatial.viewport(scene.getWidth(),Math.max(1,scene.getHeight()-persistentDockInsetPx()));
        for(AppWindow w:windows)if(!w.removed){
            // The old proportional image, hit area and minimap must agree until reveal.
            if(w.fullscreenPreviewUpdate!=null&&w.fullscreenPreviewUpdate.spatialPreview)continue;
            spatial.put(w.windowId,w.name,w.canvasWidth,w.canvasHeight,w.region);
        }
        spatial.project(board!=null&&board.moving());
    }
    private void applyOverlappingFrame(){
        backdropHost.scene.setRailOverMirror(false);
        for(AppWindow w:windows){
            w.refreshSample.setVisibility(desktopMode()?desktop.visible(w.windowId):spatial.isVisible(w.windowId),false);
        }
        if(hyperDividers!=null)hyperDividers.update(null);
        if(openCanvasOverlay!=null)openCanvasOverlay.hide();
        addCard.setVisibility(View.INVISIBLE);
        parallelDividers.showDropTarget(null,null);
        parallelDividers.showAddTarget(null);
        parallelDividers.update(null,.5f,.5f,.5f);
        parallelWindowControls.update(null,Collections.emptyList(),Collections.emptyList(),StagePresentation.WindowMenus.HIDDEN,-1);
        if(desktopMode())drawDesktopWindows();
        else drawSpatialWindows();
        updateSplitDivider();
        syncResizeVeil();
        syncDisplayMirrors();
    }
    // The camera updates the existing app views in place. No metrics, IPC or canvas resizes here.
    private void drawSpatialWindows(){
        if(board.moving()){
            secureWindowBanner.hide();
            imeCompatBanner.hide();
        }
        float zStep=dp(14)/(float)Math.max(1,spatial.size());
        for(int i=0;i<windows.size();i++){
            AppWindow w=windows.get(i);
            SpatialCanvasSession.Tile tile=spatial.get(w.windowId);
            if(tile==null)continue;
            float width=tile.right-tile.left,height=tile.bottom-tile.top;
            w.x.snap(tile.left);w.y.snap(tile.top);w.width.snap(width);w.height.snap(height);w.tilt.snap(0);
            if(!tile.visible&&w.parallelHidden&&board.moving()&&w.getAlpha()==0f)continue;
            w.badge.setVisibility(View.INVISIBLE);
            w.chrome.setVisibility(View.GONE);
            w.parallelHidden=!tile.visible;
            w.setImportantForAccessibility(tile.visible&&!spatial.preview()?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            w.setTranslationZ(dp(4)+zStep*tile.z);
            w.setAlpha(tile.visible?1:0);
            // Alpha zero views remain attached and can still receive touches. Keep their actual
            // geometry outside the hit region as well as culling the draw.
            w.pose.applyBounds(w,tile.left,tile.top,width,height,w.canvasWidth,w.canvasHeight);
            if(!tile.visible)continue;
            w.syncClipBounds(false,0,0,0,0);
            w.syncContentCrop(false,width,height);
            w.syncOutline();
        }
        board.invalidate();
    }
    private boolean hyperMode(){return workspaceMode()==WorkspaceMode.WORKBENCH_WINDOWS;}
    private void prepareSplitEntry(AppWindow current){
        if(current==null||current.width.value<=0||hyperSession.size()!=2)return;
        HyperRibbonSession.LayoutSnapshot split=ribbon.layout(false);
        boolean first=current.windowId.equals(split.order.get(0));
        AppWindow neighbor=byWindowId(split.order.get(first?1:0));
        if(neighbor==null||slots.primaryCard(neighbor.id))return;
        // Don't fly a sidebar thumbnail or its loading cover across the live pane.
        // Start from the adjacent edge and let both springs reveal the new split.
        if(split.vertical){
            float height=split.boundsOf(neighbor.windowId).height();
            neighbor.x.snap(current.x.value);
            neighbor.y.snap(first?current.y.value+current.height.value+split.gapPx
                    :current.y.value-height-split.gapPx);
            neighbor.width.snap(current.width.value);
            neighbor.height.snap(height);
        }else{
            float width=split.boundsOf(neighbor.windowId).width();
            neighbor.x.snap(first?current.x.value+current.width.value+split.gapPx
                    :current.x.value-width-split.gapPx);
            neighbor.y.snap(current.y.value);
            neighbor.width.snap(width);
            neighbor.height.snap(current.height.value);
        }
    }
    private boolean isHorizontalRailFast(){
        if(oneStepMode()||railHidden())return false;
        return style.edgeFor(isPhonePortraitNow())!=WorkspaceStyle.RailEdge.SIDE;
    }
    private StageChromePolicy.GlobalControl globalControl(){
        return globalControlFor(isHorizontalRailFast());
    }
    private StageChromePolicy.GlobalControl globalControlFor(boolean isHorizontalRail){
        FloatingHubConfig.Placement placement=floatingHubConfig!=null
                ?floatingHubConfig.placement:FloatingHubConfig.DEFAULT_PLACEMENT;
        return StageChromePolicy.globalControl(workspaceMode(),presentation.workspaceFullscreen(),
                isHorizontalRail,railHidden(),style.railRight,placement,stageChromeReady());
    }
    private boolean topHandleMenu(){return false;}
    private boolean cancelHyperHandles(){
        boolean consumed=false;
        for(AppWindow item:windows)if(item.hyperDots!=null)consumed|=item.hyperDots.cancelGesture();
        return consumed;
    }
    private boolean cancelHyperDrag(){
        if(touchGestures!=null)touchGestures.interruptRibbonPan();
        boolean displaced=hyperLift.active()||(ribbon!=null&&ribbon.resizingWindow()!=null);
        hyperLift.clear();
        cancelHyperHandles();
        settlingRibbonPane=null;
        ribbonRebalancing=false;
        typingResizeWindow=null;
        if(ribbon!=null)ribbon.cancel();
        if(hyperDividers!=null)hyperDividers.cancel();
        if(floatingHub!=null)floatingHub.finishScrubFromHost();
        if(hyperQuickNav!=null)hyperQuickNav.hide();
        return displaced;
    }
    private boolean isHyperWindowOnScreen(String windowId){
        if(scene==null||scene.getWidth()==0)return true;
        return ribbon.layout(false).isOnScreen(windowId);
    }
    private void syncHyperSession(){
        List<String> ids=new ArrayList<>(windows.size());
        for(AppWindow w:windows)if(!w.removed&&!w.closing)ids.add(w.windowId);
        if(restoring&&initial!=null){
            for(AppTarget target:initial)if(target!=null&&target.id!=null&&!ids.contains(target.id))ids.add(target.id);
        }
        boolean landscape=scene==null||scene.getWidth()>=scene.getHeight();
        boolean compactPortrait=isPhonePortraitNow();
        boolean vertical=landscape&&!compactPortrait&&hyperLandscapeVertical;
        boolean orientationModeChanged=hyperSession.compactPortrait()!=compactPortrait
                ||hyperSession.vertical()!=vertical;
        hyperSession.sync(ids,landscape,compactPortrait,vertical);
        if(orientationModeChanged&&scene!=null&&scene.getWidth()>0){
            String focus=hyperSession.focusedWindowId();
            if(focus!=null)hyperSession.scrollToReveal(focus,scene.getWidth(),hyperViewportHeight(),
                    stageDensity(),presentation.workspaceFullscreen());
        }
    }
    private AppWindow byWindowId(String windowId){
        if(windowId==null)return null;
        for(int i=0;i<windows.size();i++){
            AppWindow w=windows.get(i);
            if(!w.removed&&windowId.equals(w.windowId))return w;
        }
        return null;
    }
    private HyperFloatingDots ensureHyperDots(AppWindow w){
        if(w.hyperDots!=null)return w.hyperDots;
        HyperFloatingDots dots=new HyperFloatingDots(this,w.name,new HyperFloatingDots.Actions(){
            @Override public void onTap(View anchor){
                if(!hyperMode()||w.removed)return;
                AppWindow before=inputTarget();
                HyperRibbonSession.Position origin=hyperSession.position(ribbon.layout(false),
                        before==null?null:before.windowId);
                focusHyperWindow(w,false);
                applyHyperFrame();
                showHyperWindowMenu(w,anchor,origin);
            }
            @Override public boolean onLiftStart(){
                if(!hyperMode()||ending||paused||switchingDefinition||restoring||w.removed||w.closing
                        ||hyperSession.enlarged()||ribbon.dragging()||dockDragging||resizing||canvasSettling()
                        ||(animating&&!hyperLift.showing()))return false;
                ribbon.cancel(); // stop an existing fling
                if(!hyperLift.begin(ribbon.layout(false),w.windowId,w.x,w.y))return false;
                settlingRibbonPane=null;
                for(AppWindow item:windows)item.cancelTouch();
                return true;
            }
            @Override public void onLiftMove(float dx,float dy){
                if(!hyperLift.active()||!hyperLift.raised(w.windowId))return;
                if(hyperLift.move(dx,dy)){
                    for(AppWindow item:windows)hyperLift.shiftSibling(item.windowId,item.x,item.y);
                    startAnimation();
                }
                if(!animating)applyHyperFrame();
            }
            @Override public void onLiftEnd(boolean commit){
                if(!hyperLift.active()||!hyperLift.raised(w.windowId))return;
                boolean moved=hyperLift.finish(hyperSession,ribbon.layout(false),commit&&!ending&&!paused
                        &&!switchingDefinition&&hyperMode()&&!w.removed&&!w.closing);
                if(ending||switchingDefinition||!hyperMode())return;
                if(moved)focusHyperWindow(w,true);
                arrange(true);
                if(moved){
                    if(!animating)saveState();
                    enqueueDeferredWindows();focusCurrent();syncRailActivity();
                }
            }
        });
        dots.setVisibility(View.GONE);
        w.hyperDots=dots;
        scene.addView(dots,new FrameLayout.LayoutParams(dp(HyperFloatingDots.TOUCH_WIDTH_DP),dp(HyperFloatingDots.TOUCH_HEIGHT_DP)));
        return dots;
    }
    private boolean focusHyperWindow(AppWindow w,boolean reveal){
        if(w==null||w.removed||w.closing)return false;
        syncHyperSession();
        // Stable canvases aren't re-probed in the background. Discard stale keyboard
        // geometry on return, including reports still in flight from the last focus.
        if(w.bufferEdge!=0&&w.id!=slots.primary()){
            w.imeInsetTop=1f;
            w.portraitInputGeneration++;
        }
        boolean changed=hyperSession.focus(w.windowId);
        if(reveal&&scene!=null&&scene.getWidth()>0){
            ribbon.stopHyperFling();
            changed|=hyperSession.scrollToReveal(w.windowId,scene.getWidth(),hyperViewportHeight(),
                    getResources().getDisplayMetrics().density,presentation.workspaceFullscreen());
        }
        slots.select(w.id);
        if(draft!=null)draft.options(draft.snapshot().options.remember(w.component));
        updateTitle();
        return changed;
    }
    private void showHyperWindowMenu(AppWindow w,View anchor,HyperRibbonSession.Position origin){
        if(ending||w==null||w.removed||!hyperMode())return;
        syncHyperSession();
        List<String> order=hyperSession.order();
        int idx=order.indexOf(w.windowId);
        boolean landscape=scene==null||scene.getWidth()>=scene.getHeight();
        boolean enlarged=hyperSession.enlarged();
        boolean canMoveLeft=idx>0,canMoveRight=idx>=0&&idx<order.size()-1;
        boolean canPhysical=PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)&&w.display>0&&w.ready&&!w.removed&&!w.closing;
        boolean canReplace=!w.closing&&!w.removed;
        WindowActionSpec spec=WindowActionSpec.build(WorkspaceMode.WORKBENCH_WINDOWS,
                w.windowId.equals(hyperSession.focusedWindowId()),false,enlarged,canMoveLeft||canMoveRight,
                false,false,canPhysical,canReplace,false,false,false,order.size()>=2,false,PairSync.OFF);
        WindowActionMenu.HyperOptions hyperOpts=new WindowActionMenu.HyperOptions(
                hyperSession.widthFraction(w.windowId),landscape,order.size(),
                hyperSession.compactPortrait(),hyperSession.vertical(),canMoveLeft,canMoveRight);
        WorkbenchDialog menu=WindowActionMenu.create(this,anchor,w.name,w.badge.icon.getDrawable(),spec,hyperOpts,
                new WindowActionMenu.Callbacks(){
            @Override public void toggleEnlarge(){
                if(!hyperMode()||ending||paused||switchingDefinition)return;
                if(enlarged){
                    if(!w.removed&&w.windowId.equals(hyperSession.focusedWindowId()))restoreTemporaryLayout();
                    return;
                }
                if(!hyperInputReady(w))return;
                cancelHyperDrag();
                if(hyperSession.enlarge(w.windowId,origin))applyTemporaryLayout(true);
            }
            @Override public void openOnPhysical(){StageActivity.this.openOnPhysicalDisplay(w);}
            @Override public void setHyperWidth(float widthFraction){
                if(hyperSession.setWindowWidth(w.windowId,widthFraction)){
                    hyperSession.scrollToReveal(w.windowId,scene.getWidth(),hyperViewportHeight(),
                            stageDensity(),presentation.workspaceFullscreen());
                    settlingRibbonPane=w.windowId;
                    syncResizeVeil();
                    liveReflow=true;resizeHyperPanes(w,null);arrange(true);
                    enqueueDeferredWindows();focusCurrent();syncRailActivity();
                }
            }
            @Override public void moveHyper(int delta){
                if(hyperSession.moveWindow(w.windowId,delta)){
                    hyperSession.scrollToReveal(w.windowId,scene.getWidth(),hyperViewportHeight(),
                            stageDensity(),presentation.workspaceFullscreen());
                    arrange(true);enqueueDeferredWindows();focusCurrent();syncRailActivity();
                }
            }
            @Override public void addAppRight(){
                if(hyperMode()&&!w.removed&&!w.closing)pickApp(null,null,w.windowId);
            }
            @Override public void replaceTile(){
                if(hyperMode()&&!w.removed&&!w.closing)pickApp(null,w);
            }
            @Override public void closeWindow(){StageActivity.this.remove(w);}
        });
        showWorkbenchDialog(menu);
    }
    private void replaceHyperWindow(AppWindow previous,AppTarget target){
        if(!hyperMode()||ending||paused||stopped||switchingDefinition||restoring
                ||previous.removed||previous.closing||previous.returningToSystem||previous.returnAfterOpen
                ||byWindowId(previous.windowId)!=previous||!hyperSession.order().contains(previous.windowId))return;
        ComponentName name=ComponentName.unflattenFromString(target.component);
        if(name==null||target.packageName.equals(getPackageName())
                ||TaskTerminationPolicy.isProtectedWorkbenchPackage(target.packageName))return;
        PackageManager packages=getPackageManager();
        ActivityInfo info=AppLaunchEntries.find(packages,name);
        if(info==null&&target.userId==0){notice("应用暂不可用，已保留原窗口");return;}
        if(!slots.canReplaceWindow(previous.id,target)){
            notice("应用已在工作台中，请选择其他应用");return;
        }
        int display=previous.display>0?previous.display:previous.pendingCloseDisplay;
        if(previous.retrying||display<=0&&previous.requested){
            notice("原应用正在启动，请稍后再替换");return;
        }
        String label=info==null?target.packageName:AppLaunchEntries.label(packages,info);
        AppWindow incoming=new AppWindow(nextId++,target,label,info);
        Runnable commit=()->commitHyperReplacement(previous,incoming,target,info);
        if(display>0)returnWindowToSystem(previous,display,incoming.cover,commit);
        else commit.run();
    }
    private void commitHyperReplacement(AppWindow previous,AppWindow incoming,AppTarget target,ActivityInfo info){
        // Commit both identities before sizing the first surface. A remove/add layout would
        // reset the split ratio and briefly resize every other pane.
        if(ending||switchingDefinition||previous.removed||byWindowId(previous.windowId)!=previous)return;
        if(!hyperMode()||!hyperSession.order().contains(previous.windowId)
                ||hyperSession.order().contains(target.id)||!slots.replaceWindow(previous.id,incoming.id,target)){
            // A mode switch or another selection overtook the handoff. The old display
            // is gone, so let the original member reconnect to its background task.
            reconnectReleasedWindow(previous);
            return;
        }
        hyperSession.replaceWindow(previous.windowId,incoming.windowId);
        windows.set(windows.indexOf(previous),incoming);
        releaseWindow(previous,true);
        attachWindow(incoming,info);
        focusHyperWindow(incoming,false);
        arrange(false);
        changed();
        focusCurrent();
    }
    private void showHyperArrangeMenu(View anchor){
        if(ending||!hyperMode())return;
        if(hyperSession.enlarged())restoreTemporaryLayout();
        syncHyperSession();
        HyperRibbonSession.LayoutSnapshot snap=ribbon.layout(false);
        int onScreen=0;
        for(String id:snap.order)if(snap.isOnScreen(id))onScreen++;
        boolean landscape=scene.getWidth()>=scene.getHeight();
        showWorkbenchDialog(HyperArrangePanel.arrangeMenu(this,anchor,snap.order.size(),onScreen,
                landscape,hyperLandscapeVertical,new HyperArrangePanel.RibbonActions(){
            @Override public void resetUniformColumns(){
                if(hyperSession.resetToUniformColumns(landscape)){
                    String focus=hyperSession.focusedWindowId();
                    if(hyperSession.snapsToMainWindow()&&focus!=null&&scene!=null&&scene.getWidth()>0){
                        hyperSession.scrollToReveal(focus,scene.getWidth(),hyperViewportHeight(),
                                stageDensity(),presentation.workspaceFullscreen());
                    }
                    liveReflow=true;layoutDirty=true;relayout(true);
                }
            }
            @Override public void fitEvenly(){
                float extent=hyperSession.vertical()?hyperViewportHeight():scene.getWidth();
                if(hyperSession.fitEvenly(extent,stageDensity(),landscape)){
                    liveReflow=true;layoutDirty=true;relayout(true);
                }
            }
            @Override public void addApp(){pickApp();}
            @Override public void setLandscapeVertical(boolean vertical){
                if(hyperLandscapeVertical==vertical)return;
                hyperLandscapeVertical=vertical;
                saveMenuPreferences();
                if(hyperMode()){
                    cancelHyperDrag();
                    syncHyperSession();
                    String focus=hyperSession.focusedWindowId();
                    if(focus!=null&&scene!=null&&scene.getWidth()>0){
                        hyperSession.scrollToReveal(focus,scene.getWidth(),hyperViewportHeight(),
                                stageDensity(),presentation.workspaceFullscreen());
                    }
                    beginRibbonRebalance();
                    liveReflow=true;layoutDirty=true;relayout(true);
                    focusCurrent();
                    notice(vertical?"已切为上下连排 · 点上下边缘快速切换":"已切为左右连排");
                }
            }
        }));
    }
    private void arrangeAfterMembershipChange(boolean crossesPairBoundary){
        arrange(true);
        if(crossesPairBoundary&&hyperMode()&&animating)beginRibbonRebalance();
    }

    private void beginRibbonRebalance(){
        // Both switching between two and three panes and temporary enlargement
        // change native canvas sizes. Cover the old pixels before relayout.
        ribbonRebalancing=true;
        syncResizeVeil();
    }

    private void resizeHyperPanes(AppWindow w,AppWindow fill){
        if(ending||w==null||w.removed||w.closing||!hyperMode())return;
        // Both changed surfaces share a generation and stay covered until
        // the last matching frame arrives. Translating siblings keep their canvas.
        List<AppWindow> panes=hyperSession.usesPairSplit()?windows:
                fill==null?Collections.singletonList(w):java.util.Arrays.asList(w,fill);
        resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,false,false,panes);
    }
    private void resizeHyperRebalancedWindows(){
        if(ending||!hyperMode()||scene==null||scene.getWidth()<=0||scene.getHeight()<=0)return;
        HyperRibbonSession.LayoutSnapshot snap=ribbon.layout(false);
        List<AppWindow> changed=new ArrayList<>();
        for(AppWindow other:windows){
            if(other.removed||other.closing)continue;
            if(!snap.isOnScreen(other.windowId))continue;
            StageLayout.Bounds b=snap.boundsOf(other.windowId);
            if(b==null)continue;
            int tw=Math.max(1,Math.round(b.width())),th=Math.max(1,Math.round(b.height()));
            if(Math.abs(tw-other.canvasWidth)>4||Math.abs(th-other.canvasHeight)>4){
                if(other.display>0)changed.add(other);
                else resizeSurface(other,false,false);
            }
        }
        if(!changed.isEmpty()){
            liveReflow=true;
            resizeCanvas(CanvasSize.nativeDisplay(logicalWidth,logicalHeight,density),true,false,false,changed);
        }
    }
    private void applyHyperFrame(){
        applyHyperFrame(ribbon.layout(ribbon.resizingWindow()!=null));
    }
    private void applyHyperFrame(HyperRibbonSession.LayoutSnapshot snap){
        backdropHost.scene.setRailOverMirror(false);
        if(!frameMoving&&!animating){
            settlingRibbonPane=null;
            ribbonRebalancing=false;
            hyperLift.settled();
        }
        boolean hideDividers=hyperLift.showing()||hyperDrop.previewing();
        if(hyperDividers!=null)hyperDividers.update(hideDividers?null:snap);
        if(hyperQuickNav!=null)hyperQuickNav.syncSnapshot(snap);
        String focusedId=hyperSession.focusedWindowId();
        for(AppWindow w:windows){
            w.syncContentCrop(false,0f,0f);
            w.badge.setVisibility(View.INVISIBLE);
            w.chrome.setVisibility(View.GONE);
            w.parallelHidden=false;
            boolean onScreen=snap.isOnScreen(w.windowId);
            w.refreshSample.setVisibility(onScreen,false);
            HyperFloatingDots dots=ensureHyperDots(w);
            w.setImportantForAccessibility(onScreen?View.IMPORTANT_FOR_ACCESSIBILITY_AUTO:View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            boolean raised=hyperLift.raised(w.windowId);
            w.setTranslationZ(raised?dp(26):dp(4));
            w.syncClipBounds(false,0,0,0,0);
            float wx=(float)w.x.value,wy=(float)w.y.value,ww=(float)w.width.value,wh=(float)w.height.value;
            if(!hideDividers&&hyperDividers!=null){
                float axisStart=snap.vertical?wy:wx;
                float axisEnd=snap.vertical?wy+wh:wx+ww;
                if(snap.pairSplit)hyperDividers.trackPair(w.windowId,wx,wx+ww);
                else if(!snap.order.isEmpty())hyperDividers.trackPane(w.windowId,axisStart,axisEnd);
            }
            boolean visualOnScreen=ww>0&&wh>0&&wx+ww>1f&&wx<snap.viewportWidth-1f
                    &&wy+wh>1f&&wy<snap.viewportHeight-1f;
            w.setAlpha(visualOnScreen?1f:0f);
            if(ww>0&&wh>0){
                w.pose.applyBounds(w,wx,wy,ww,wh,w.canvasWidth,w.canvasHeight);
                if(w.fullscreenPreview!=null&&w.fullscreenPreview.getDrawable() instanceof OpenCanvasResizePreview preview)
                    preview.setPaneSize(ww,wh);
                w.syncOutline();
            }
            float dotCx=wx+ww*0.5f;
            boolean verticalDotsClear=!snap.vertical||(!snap.isPartiallyOffScreen(w.windowId)
                    &&wy>=-dp(4)&&wy+dp(HyperFloatingDots.TOUCH_HEIGHT_DP)<snap.viewportHeight);
            if((!hyperSession.expandedForInput()||w.windowId.equals(focusedId))
                    &&!hyperDrop.previewing()&&ribbon.resizingWindow()==null&&visualOnScreen&&verticalDotsClear
                    &&ww>dp(64)&&wh>dp(64)&&dotCx>dp(20)&&dotCx<snap.viewportWidth-dp(20)){
                dots.setVerticalDrag(snap.vertical);
                dots.setFocusedStyle(w.windowId.equals(focusedId));
                dots.setVisibility(View.VISIBLE);
                dots.position(wx,wy,ww,raised?dp(27):dp(22));
            }else{
                dots.setVisibility(View.GONE);
            }
        }
        addCard.setVisibility(View.INVISIBLE);
        parallelDividers.showDropTarget(null,null);
        parallelDividers.showAddTarget(null);
        parallelDividers.update(null,.5f,.5f,.5f);
        parallelWindowControls.update(null,Collections.emptyList(),Collections.emptyList(),StagePresentation.WindowMenus.HIDDEN,-1);
        syncResizeVeil();
        updateSplitDivider();
        syncDisplayMirrors();
    }
    private void syncResizeVeil(){
        if(resizeVeil==null)return;
        if(desktopMode()){
            resizeVeil.clearImmediate();
            if(desktopController==null)return;
            desktopController.beginVeilSync();
            for(int i=0,n=windows.size();i<n;i++){
                AppWindow w=windows.get(i);
                if(w.removed||w.closing||w.getAlpha()<=0.05f||!desktop.visible(w.windowId))continue;
                float ww=(float)w.width.value,wh=(float)w.height.value;
                if(ww<=2f||wh<=2f)continue;
                boolean activelyResizing=desktop.resizing(w.windowId);
                boolean awaitingCommit=w.resizeVeilUpdate!=null;
                boolean show=ResizeVeilPolicy.shouldShowVeil(
                        activelyResizing,awaitingCommit,false,ww,wh,w.canvasWidth,w.canvasHeight);
                boolean instant=awaitingCommit||desktop.unsnapping(w.windowId);
                desktopController.setVeil(w.windowId,show,instant);
            }
            desktopController.endVeilSync();
            return;
        }
        if(desktopController!=null&&desktopController.hasActiveVeil())desktopController.clearVeilsImmediate();
        boolean hyper=hyperMode();
        boolean parallel=parallelMode();
        boolean inserting=hyper&&hyperDrop.covering(frameMoving||animating);
        boolean stripPreview=hyper&&(ribbon.resizingWindow()!=null||settlingRibbonPane!=null||inserting||ribbonRebalancing);
        if(hyper&&!stripPreview){
            for(AppWindow pane:windows){
                if(!pane.removed&&!pane.closing&&pane.resizeVeilUpdate!=null){
                    stripPreview=true;
                    break;
                }
            }
        }
        boolean pair=stripPreview&&hyperSession.usesPairSplit()&&!hyperSession.enlarged()&&!inserting;
        if(!stripPreview||inserting||ribbon.resizingWindow()!=null)typingResizeWindow=null;
        String leftPane=pair?ribbon.layout(false).order.get(0):null;
        boolean coverStagePrimary=false;
        resizeVeil.beginSync();
        for(AppWindow w:windows){
            if(w.removed||w.closing||w.getAlpha()<=0.05f)continue;
            float wx=(float)w.x.value,wy=(float)w.y.value,ww=(float)w.width.value,wh=(float)w.height.value;
            if(ww<=2f||wh<=2f)continue;
            float radius=w.effectiveCornerRadiusPx();
            boolean activelyResizing;
            String badge=null;
            if(hyper){
                // A translated neighbour can be downsampled even without any resize.
                activelyResizing=stripPreview&&(typingResizeWindow==null||typingResizeWindow.equals(w.windowId));
                if(pair)badge=w.windowId.equals(leftPane)?"左分屏":"右分屏";
            }else if(parallel){
                activelyResizing=parallelResizeAxis!=null&&parallelTile(w)>=0&&w!=parallelDragWindow;
            }else{
                boolean splitDragging=splitDivider!=null&&splitDivider.dragging()&&previewingMember(w);
                boolean freeResizing=movingWindow==w&&movingWindowResizing;
                activelyResizing=splitDragging||freeResizing;
            }
            boolean awaitingCommit=w.resizeVeilUpdate!=null;
            // Protected buffers, failed copies and windows paused before entering this mode
            // can have no usable image. Never pan a transparent texture over the wallpaper.
            boolean pausedWithoutFrame=hyper&&w.railPreview==null&&w.ready
                    &&(w.activityPaused||w.railPreviewGate.waiting());
            boolean show=(hyper&&activelyResizing)||pausedWithoutFrame||ResizeVeilPolicy.shouldShowVeil(
                    activelyResizing,awaitingCommit,false,ww,wh,w.canvasWidth,w.canvasHeight);
            if(show){
                boolean fromTiles=awaitingCommit&&w.resizeVeilUpdate.fromTiles;
                coverStagePrimary|=fromTiles;
                resizeVeil.show(w.id,wx,wy,wx+ww,wy+wh,radius,w.badge.icon.getDrawable(),badge,hyper||parallel||fromTiles,parallel);
            }else{
                resizeVeil.trackBoundsIfActive(w.id,wx,wy,wx+ww,wy+wh,radius);
            }
        }
        resizeVeil.endSync();
        // The focused Stage window is at 40dp, above the usual 23dp resize layer.
        if(resizeVeil.getVisibility()==View.VISIBLE)resizeVeil.setTranslationZ(dp(coverStagePrimary?42:23));
    }
    private boolean openCanvasMode(){return presentation.openCanvasMode();}
    private boolean floatingControlsMode(){return presentation.usesFloatingControls();}
    private void syncOpenCanvas(){
        openCanvas.sync(slots.activeCardIds());
    }
    private int openCanvasSlot(AppWindow w){
        WorkspaceCard card=w==null?null:slots.card(w.id);
        return card==null?-1:openCanvas.indexOf(card.id);
    }
    private void relayoutOpenCanvasSwap(){
        // A pair trades places at its existing sizes. Crossing two panes in
        // flight exposes the wallpaper on both sides of the seam.
        liveReflow=true;layoutDirty=true;relayout(!openCanvas.isPairMode());
    }
    private void resetOpenCanvasEmptyMotion(){
        for(int i=0;i<OpenCanvasSession.MAX_VISIBLE;i++){
            openCanvasEmptyW[i].snap(0);
            openCanvasEmptyH[i].snap(0);
            openCanvasEmptyPeek[i]=null;
        }
    }
    private boolean isOpenCanvasCompactPhone(){
        if(canvasController!=null&&scene!=null&&scene.getWidth()>0&&scene.getHeight()>0){
            return canvasController.isCompactPhone();
        }
        int w=scene!=null&&scene.getWidth()>0?scene.getWidth():stageBounds().width();
        int h=Math.max(1,(scene!=null&&scene.getHeight()>0?scene.getHeight():stageBounds().height())-persistentDockInsetPx());
        return OpenCanvasLayout.isCompactPhone(w,h,stageDensity());
    }
    private void enlargeOpenCanvasWindow(String cardId){
        AppWindow before=inputTarget();
        String member=before==null?null:before.windowId;
        if(openCanvas.isPhoneGrid(isOpenCanvasCompactPhone())
                ?openCanvas.zoomPhoneGrid(cardId,member):openCanvas.expandTemporarily(cardId,member)){
            activateOpenCanvasFocus();
            applyTemporaryLayout(true);
        }
    }
    private void setOpenCanvasSlotExpanded(int slot,boolean expanded){
        if(expanded&&openCanvasMode()&&openCanvas.isPhoneGrid(isOpenCanvasCompactPhone())){
            enlargeOpenCanvasWindow(openCanvas.cardAtSlot(slot));
            return;
        }
        if(!openCanvasMode())return;
        if(openCanvas.setExpanded(slot,expanded)){
            if(expanded)scrollLink.clear();
            if(expanded){activateOpenCanvasFocus();focusCurrent();}
            setFloatingControlsVisible(false);
            liveReflow=true;
            layoutDirty=true;
            relayout(true);
        }else{
            arrange(true);
        }
    }
    private void focusOpenCanvasWindow(AppWindow w){
        if(openCanvasFocus==w)return;
        AppWindow previous=openCanvasFocus==null?inputTarget():openCanvasFocus;
        keyboard.release(service,session);
        if(previous!=null&&previous!=w)previous.cancelTouch();
        openCanvasFocus=w;
    }
    private void activateOpenCanvasFocus(){
        AppWindow target=openCanvasFocusedMember();
        if(target==null)return;
        focusOpenCanvasWindow(target);
        ensureCardLoading(target,true);
    }
    private AppWindow openCanvasFocusedMember(){
        if(openCanvas.isOverview())return null;
        WorkspaceCard cached=openCanvasFocus==null?null:slots.card(openCanvasFocus.id);
        if(cached!=null&&openCanvas.acceptsInput(cached.id))return openCanvasFocus;
        String cardId=openCanvas.focusedCardId();
        if(cardId==null)return null;
        AppWindow first=parallelWindowForCard(cardId);
        if(first==null)return null;
        AppWindow preferred=byWindowId(slots.card(first.id).focusedWindowId);
        return preferred==null?first:preferred;
    }
    private void focusOpenCanvasSlot(int slot,boolean animate){
        if(!openCanvasMode()||slot<0||slot>=openCanvas.displaySlotCount()||openCanvas.isSlotEmpty(slot))return;
        openCanvas.setOverview(false);
        openCanvas.focusSlot(slot);
        activateOpenCanvasFocus();
        arrange(animate);
        focusCurrent();
        refreshDock();
        saveState();
        syncRailActivity();
    }
    private void selectOpenCanvasOverviewSlot(int slot){
        if(!openCanvasMode())return;
        if(openCanvas.selectFromOverview(slot)){
            focusOpenCanvasSlot(openCanvas.focusedSlot(),true);
        }
    }
    private void setOpenCanvasOverview(boolean enabled){
        if(!openCanvasMode())return;
        cancelOpenCanvasPeek();
        setFloatingControlsVisible(false);
        if(openCanvas.setOverview(enabled)){
            keyboard.release(service,session);
            for(AppWindow w:windows)w.cancelTouch();
            arrange(true);
            focusCurrent();
            refreshDock();
            saveState();
        }
    }
    private void toggleOpenCanvasOverview(){
        if(!openCanvasMode())return;
        if(!openCanvas.canOverview()){
            notice("请先添加应用再使用全景总览");
            return;
        }
        setOpenCanvasOverview(!openCanvas.isOverview());
    }
    private void pickAppForOpenCanvasSlot(int slot){
        if(ending||paused||!openCanvasMode())return;
        if(slot<0||slot>=openCanvas.displaySlotCount())return;
        if(!openCanvas.isSlotEmpty(slot)){
            focusOpenCanvasSlot(slot,true);
            return;
        }
        pickApp(null,null,null,slot);
    }
    private void selectOpenCanvasWindowToSlot(AppWindow w,int targetSlot){
        if(ending||w==null||w.removed||w.closing||!openCanvasMode())return;
        syncOpenCanvas();
        WorkspaceCard card=slots.card(w.id);
        if(card==null)return;
        if(targetSlot<0||targetSlot>=openCanvas.displaySlotCount()){
            selectOpenCanvasWindow(w,null);return;
        }
        boolean membershipChanged=openCanvas.placeInSlot(card.id,targetSlot);
        setFloatingControlsVisible(false);
        focusOpenCanvasWindow(w);
        ensureCardLoading(w,true);
        if(membershipChanged||layoutDirty){
            liveReflow=true;
            layoutDirty=true;
            relayout(true);
        }else{
            arrange(true);
        }
        focusCurrent();
        refreshDock();
        saveState();
        if(appPanel!=null)appPanel.refresh();
        syncRailActivity();
    }
    private void selectOpenCanvasWindow(AppWindow w,String targetCardId){
        selectOpenCanvasWindow(w,targetCardId,null,null,0);
    }
    private void selectOpenCanvasWindow(AppWindow w,String targetCardId,Runnable after,
                                        NotificationRoutes.Opening notificationOpening,int notificationAttempt){
        if(ending||w==null||w.removed||w.closing||!openCanvasMode())return;
        syncOpenCanvas();
        WorkspaceCard card=slots.card(w.id);
        if(card==null)return;
        boolean swappingPair=targetCardId!=null&&openCanvas.isPairMode()&&openCanvas.indexOf(card.id)>=0;
        boolean membershipChanged;
        if(targetCardId!=null){
            if(openCanvas.indexOf(targetCardId)<0)return;
            membershipChanged=openCanvas.replaceSlot(card.id,targetCardId);
            if(!membershipChanged&&openCanvas.indexOf(card.id)<0)return;
        }else{
            membershipChanged=openCanvas.reveal(card.id,openCanvas.focusedCardId());
        }
        setFloatingControlsVisible(false);
        focusOpenCanvasWindow(w);
        ensureCardLoading(w,true);
        Runnable finish=()->{
            if(ending||w.removed||w.closing||!openCanvasMode()
                    ||(openCanvasFocus!=null&&openCanvasFocus!=w)){
                onNotificationSelectionSuperseded(notificationOpening,notificationAttempt);
                return;
            }
            if(membershipChanged&&swappingPair){
                relayoutOpenCanvasSwap();
            }else if(membershipChanged||layoutDirty){
                liveReflow=true;
                layoutDirty=true;
                relayout(true);
            }else{
                arrange(true);
            }
            focusCurrent();
            refreshDock();
            saveState();
            if(appPanel!=null)appPanel.refresh();
            if(after!=null)after.run();
            syncRailActivity();
        };
        if(railNeedsResume(w))resumeRailCard(w,finish,()->handleNotificationResumeCancelled(notificationOpening,notificationAttempt,w));
        else finish.run();
    }
