package cn.paperfly.workbench;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.activation.RootActivation;
import cn.paperfly.workbench.activation.ShizukuActivation;
import cn.paperfly.workbench.activation.WirelessActivationActivity;
import cn.paperfly.workbench.data.WorkspacePersistence;
import cn.paperfly.workbench.model.ReloadAppPolicy;
import cn.paperfly.workbench.model.WorkspaceLibrary;

/** A short entry screen. App selection and window management happen inside the workbench. */
public final class MainActivity extends Activity {
    public static final String EXTRA_SHOW_HOME="show_workbench_home";
    static final String EXTRA_DESKTOP_GESTURE="workbench_desktop_gesture";
    static final String EXTRA_GESTURE_TICKET="workbench_gesture_ticket";
    static final String EXTRA_URI_TOKEN="workbench_uri_token";
    private String gestureComponent;
    private boolean resolvingGesture;
    private boolean gestureAwaitingFocus;
    private EntryRoute route;
    private WorkbenchController controller;
    private HomeScreen home;
    private FrameLayout entryContainer;
    private View entryLoading;
    private TextView entryTagline;
    private TextView entryStatus;
    private TextView cancelRoot;
    private RootActivation rootActivation;
    private ShizukuActivation shizukuActivation;
    private boolean recentLoading;
    private final RecentEntry recentEntry=new RecentEntry(this::recentTimedOut);
    private WorkspaceLibrary library;
    private WorkspaceLibrary renderedHomeLibrary;
    private Dialog activeDialog;
    private boolean active,resumed,launching,routingStage;
    private boolean waitingForShizukuAtFallback;
    private int loadGeneration;
    private int dialogNavGeneration;
    private int entryGeneration;
    private boolean authorized,workspaceLoaded,shortcutLoaded;
    private String shortcutId;
    private String pendingUriToken;
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private final RootActivation.Listener rootChanged=this::onRootChanged;
    private final Runnable shizukuChanged=this::onShizukuChanged;
    private final Runnable tryAutoShizuku=()->{
        if(active&&route.pending()&&!ActivationHost.ready())shizukuActivation.activateAutomatically();
    };
    private final Runnable autoEntryTimeout=()->{
        tryAutoShizuku.run();
        route.allowHomeFallback();
        waitingForShizukuAtFallback=shizukuActivation.isActivating();
        if(active&&route.pending()&&!waitingForShizukuAtFallback&&rootActivation.activateAutomatically())return;
        if(!authorized&&!waitingForShizukuAtFallback&&!rootActivation.snapshot().busy)cancelPendingUriToken();
        if(home!=null)updateEnter();
    };
    private void armAutoEntryFallback(){
        waitingForShizukuAtFallback=false;cancelAutoEntryFallback();
        main.postDelayed(tryAutoShizuku,1050);
        main.postDelayed(autoEntryTimeout,1500);
    }
    private void cancelAutoEntryFallback(){
        main.removeCallbacks(tryAutoShizuku);main.removeCallbacks(autoEntryTimeout);
    }

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);shortcutId=getIntent().getStringExtra(WorkspaceShortcuts.EXTRA_ID);
        boolean showHome=getIntent().getBooleanExtra(EXTRA_SHOW_HOME,false);
        // Standard entries never expose the standalone activation wizard.
        if (shortcutId == null && !getIntent().hasExtra(EXTRA_URI_TOKEN)
                && !getIntent().getBooleanExtra(EXTRA_DESKTOP_GESTURE, false)) {
            Intent target = !showHome && ActivationHost.ready() ? ActivationHost.stageIntent(this)
                    : getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (target != null) startActivity(target);
            finish();
            return;
        }
        if(saved==null){
            // Match onNewIntent even if loading the requested combination fails.
            if(showHome||shortcutId!=null)StageActivity.closeForLaunch();
            else{
                readUriToken(getIntent());
                if(prepareGestureEntry(getIntent()))routingStage=true;
                else if(resumeRetained())return;
            }
        }
        route=new EntryRoute(saved==null?!showHome:saved.getBoolean("auto_entry"),
                saved!=null&&saved.getBoolean("home_fallback_ready"));
        if(gestureAwaitingFocus)route.stayHome();
        rootActivation=RootActivation.get(this);
        shizukuActivation=ShizukuActivation.get(this);
        try{Activation.writeScript(this);}catch(Exception e){Toast.makeText(this,"激活脚本未生成，请重开 App 重试",Toast.LENGTH_LONG).show();}
        int paper=HomeScreen.paperColor(this);
        getWindow().setStatusBarColor(paper);getWindow().setNavigationBarColor(paper);
        home=new HomeScreen(this,new HomeScreen.Actions(){
            public void resume(){enterWorkspace();}
            public void stayHome(){
                if(!active||!route.showPendingEntry(home.getVisibility()==View.VISIBLE,explicitLaunch()))return;
                route.stayHome();
                updateEnter();
            }
            public void recent(){enterRecent(false);}
            public void open(String id){openSet(id);}
            public void create(){beginHomeManagement();createSet();}
            public void manage(){beginHomeManagement();manageSets();}
            public void activate(){openActivation();}
            public void help(){beginHomeManagement();helpPanel();}
            public void retry(){reloadLibrary();}
        });
        FrameLayout entry=new FrameLayout(this);
        entryContainer=entry;
        entry.setBackgroundColor(paper);
        entry.addView(home,new FrameLayout.LayoutParams(-1,-1));
        entryTagline=WorkbenchUi.text(this,getString(R.string.home_tagline),18,HomeScreen.inkColor(this));
        entryTagline.setGravity(Gravity.CENTER);
        Drawable icon=getDrawable(R.drawable.ic_workbench);
        int iconSize=WorkbenchUi.dp(this,48);
        icon.setBounds(0,0,iconSize,iconSize);
        entryTagline.setCompoundDrawables(null,icon,null,null);
        entryTagline.setCompoundDrawablePadding(WorkbenchUi.dp(this,14));
        entryStatus=WorkbenchUi.text(this,getString(R.string.home_entering_workspace),14,HomeScreen.mutedColor(this));
        entryStatus.setGravity(Gravity.CENTER);
        entryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout loading=new LinearLayout(this);
        loading.setOrientation(LinearLayout.VERTICAL);loading.setGravity(Gravity.CENTER);
        loading.addView(entryTagline,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams statusParams=new LinearLayout.LayoutParams(-2,-2);
        statusParams.topMargin=WorkbenchUi.dp(this,8);
        loading.addView(entryStatus,statusParams);
        cancelRoot=WorkbenchUi.button(this,"取消激活",false);
        cancelRoot.setOnClickListener(v->rootActivation.cancel());
        LinearLayout.LayoutParams cancelParams=new LinearLayout.LayoutParams(-2,-2);
        cancelParams.topMargin=WorkbenchUi.dp(this,14);loading.addView(cancelRoot,cancelParams);
        entryLoading=loading;
        entry.addView(entryLoading,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        renderEntry();
        setContentView(entry);
        syncAppearance();
        controller=new WorkbenchController(this,new WorkbenchController.Listener(){
            @Override public void onStatus(String message,boolean ready){updateEnter();}
            @Override public void onResult(String title,String detail){new AlertDialog.Builder(MainActivity.this).setTitle(title).setMessage(detail).setPositiveButton("完成",null).show();}
        });
    }
    // The fallback can clear the URI token or gesture component before Home is drawn.
    private boolean explicitLaunch(){
        return shortcutId!=null||getIntent().hasExtra(EXTRA_URI_TOKEN)
                ||getIntent().getBooleanExtra(EXTRA_DESKTOP_GESTURE,false);
    }
    private void beginHomeManagement(){
        // Only a deliberate visit takes over a pending cold start. An update notice
        // appearing by itself must not change the user's original launch intent.
        if(!route.pending())return;
        route.managementOpened(shortcutId!=null||pendingUriToken!=null||gestureComponent!=null);
        if(!route.pending())updateEnter();
    }
    private void enterWorkspace(){
        if(!active||!authorized||!workspaceLoaded||launching)return;
        route.stayHome();
        if(pendingUriToken!=null){
            WorkbenchUriDispatch.Pending pending=WorkbenchUriDispatch.shared().peek(
                    pendingUriToken,android.os.SystemClock.uptimeMillis());
            if(pending==null){
                pendingUriToken=null;
            }else if(pending.command.action==WorkbenchUriPolicy.Action.WORKSPACE){
                WorkbenchUriDispatch.Pending consumed=WorkbenchUriDispatch.shared().consume(
                        pendingUriToken,android.os.SystemClock.uptimeMillis());
                pendingUriToken=null;
                if(consumed!=null){
                    openSet(consumed.command.workspaceId);
                    return;
                }
            }
        }
        ReloadAppPolicy policy=library.reloadAppPolicy;
        if(policy==ReloadAppPolicy.RESTORE_LAST||library.current.cards.isEmpty()){
            launching=true;updateEnter();startStage();
            return;
        }
        int request=++entryGeneration;
        launching=true;updateEnter();
        if(policy==ReloadAppPolicy.START_EMPTY){
            applyReloadAndStart(request,null);
            return;
        }
        if(recentReadBlocked())return;
        recentEntry.loadRunningBackground(runningKeys->{
            if(!active||isFinishing()||isDestroyed()||request!=entryGeneration)return;
            applyReloadAndStart(request,runningKeys);
        },()->{
            if(active&&!isFinishing()&&!isDestroyed()&&request==entryGeneration)startStage();
        });
    }
    private void applyReloadAndStart(int request, java.util.Set<String> runningKeys){
        WorkspacePersistence.get(this).prepareReloadDraft(runningKeys,definition->{
            if(active&&!isFinishing()&&!isDestroyed()&&request==entryGeneration)startStage();
        },message->{
            if(request==entryGeneration)recentFailed(message==null?"无法更新工作台状态，请重试":message);
        });
    }
    private void renderEntry(){
        RootActivation.Snapshot root=rootActivation.snapshot();
        boolean waitingRoot=route.pending()&&root.busy;
        boolean waitingShizuku=route.pending()&&shizukuActivation.isActivating();
        // A posted controller status can already be stale. Render and route from the same live snapshot.
        authorized=BridgeState.service()!=null;
        boolean routing=EntryPresentation.hideHome(route.pending(),route.fallbackReady(),routingStage,
                authorized,waitingRoot||waitingShizuku);
        // Once a connection fallback exposes Home, a later manual launch owns its app list.
        if(!routing)gestureComponent=null;
        entryStatus.setText(waitingRoot?R.string.home_root_activating:
                waitingShizuku?R.string.home_shizuku_activating:R.string.home_entering_workspace);
        cancelRoot.setVisibility(waitingRoot?View.VISIBLE:View.GONE);
        fitEntryTagline();
        home.setVisibility(routing?View.INVISIBLE:View.VISIBLE);
        entryLoading.setVisibility(routing?View.VISIBLE:View.GONE);
        if(!routing&&library!=null&&renderedHomeLibrary!=library){
            renderedHomeLibrary=library;
            home.library(library);
        }
    }
    private void onRootChanged(RootActivation.Snapshot state){
        if(!active||isFinishing()||isDestroyed())return;
        if(route.pending()&&state.automatic&&!state.busy){
            route.allowHomeFallback();
            if(!ActivationHost.ready())Toast.makeText(this,state.message,Toast.LENGTH_LONG).show();
        }
        updateEnter();
    }
    private void onShizukuChanged(){
        if(!active||isFinishing()||isDestroyed())return;
        if(waitingForShizukuAtFallback&&!shizukuActivation.isActivating()){
            waitingForShizukuAtFallback=false;
            if(route.pending()&&rootActivation.activateAutomatically())return;
        }
        updateEnter();
    }
    private void tryShortcut(){
        if(!authorized||!workspaceLoaded||!active||shortcutLoaded||shortcutId==null||launching)return;
        shortcutLoaded=true;openSet(shortcutId);
    }
    private void enterRecent(boolean automatic){
        if(!active||launching||!authorized||!workspaceLoaded)return;
        int request=++entryGeneration;launching=true;recentLoading=!automatic;updateEnter();
        if(recentReadBlocked())return;
        recentEntry.load(components->{
            if(!active||isFinishing()||isDestroyed()||request!=entryGeneration)return;
            WorkspacePersistence.get(this).enterRecent(components,automatic,definition->{
                if(active&&!isFinishing()&&!isDestroyed()&&request==entryGeneration)startStage();
            },message->{if(request==entryGeneration)recentFailed(message);});
        },message->{
            if(request!=entryGeneration)return;
            if(automatic)startStage();
            else recentFailed(message);
        });
    }
    private boolean recentReadBlocked(){
        if(!recentEntry.waitingForHelper())return false;
        recentFailed("工作台服务仍未响应，请稍后重试或重新激活。");
        return true;
    }
    private void recentTimedOut(){
        if(active&&launching&&!isFinishing()&&!isDestroyed())
            recentFailed("读取后台应用超时，已保留工作台。请重试或重新激活。");
    }
    private void recentFailed(String message){
        gestureComponent=null;
        cancelPendingUriToken();
        launching=false;recentLoading=false;routingStage=false;route.stayHome();
        if(active){Toast.makeText(this,message,Toast.LENGTH_LONG).show();reloadLibrary();updateEnter();}
    }
    private void openSet(String id){
        if(!active||launching||!workspaceLoaded||!authorized)return;
        launching=true;updateEnter();StageActivity.closeForLaunch();
        WorkspacePersistence.get(this).activate(id,definition->{
            if(!active||isFinishing()||isDestroyed()){launching=false;return;}startStage();
        },message->{launching=false;shortcutId=null;if(active){Toast.makeText(this,message,Toast.LENGTH_LONG).show();reloadLibrary();}});
    }
    private void startStage(){
        if(!active||isFinishing()||isDestroyed()){launching=false;return;}
        // The helper may have exited while the selected draft was loading.
        if(!ActivationHost.ready()){
            authorized=false;
            recentFailed("工作台服务已断开，请重新激活。");
            return;
        }
        route.stayHome();routingStage=true;renderEntry();
        if(activeDialog!=null&&activeDialog.isShowing())activeDialog.dismiss();
        handOffToStage(stageIntent());
    }
    private void handOffToStage(Intent next){
        // Stage owns a separate task for warm recovery. Retire only this entry
        // after launching it, so Recents never keeps the loading screen.
        startActivity(next);
        finish();
    }
    private Intent stageIntent(){
        Intent next=new Intent(this,StageActivity.class);
        if(gestureComponent!=null){
            next.putExtra(StageActivity.EXTRA_GESTURE_APP,gestureComponent);
            next.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
            gestureComponent=null;
        }
        String token=pendingUriToken;
        pendingUriToken=null;
        if(token!=null&&WorkbenchUriDispatch.shared().peek(token,android.os.SystemClock.uptimeMillis())!=null){
            next.putExtra(EXTRA_URI_TOKEN,token);
        }
        return next;
    }
    private boolean resumeRetained(){
        if(!StageActivity.hasRetained())return false;
        StageActivity.cancelDeferredBackgroundHandoff();
        handOffPendingUriToRetainedStage();
        Intent next=stageIntent().addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // The live panes can have changed while Stage was away. A bare relaunch lets
        // Android 16 blend the previous task snapshot (including stale PiP controls)
        // over the newly reclaimed apps. Mark this as an explicit live-session entry.
        if(android.os.Build.VERSION.SDK_INT==36)next.putExtra("workbench_resume_live_session",true);
        handOffToStage(next);
        return true;
    }
    private void readUriToken(Intent intent){
        cancelPendingUriToken();
        if(intent==null)return;
        String token=intent.getStringExtra(EXTRA_URI_TOKEN);
        if(token==null)return;
        if(WorkbenchUriDispatch.shared().peek(token,android.os.SystemClock.uptimeMillis())!=null){
            pendingUriToken=token;
        }
    }
    private void cancelPendingUriToken(){
        if(pendingUriToken!=null){
            WorkbenchUriDispatch.shared().cancel(pendingUriToken);
            pendingUriToken=null;
        }
    }
    private void handOffPendingUriToRetainedStage(){
        String token=pendingUriToken;
        pendingUriToken=null;
        if(token!=null&&WorkbenchUriDispatch.shared().peek(token,android.os.SystemClock.uptimeMillis())!=null){
            StageActivity.queueUriToken(token);
        }
    }
    // A shell launch can deliver the intent before Android considers Main visible.
    // Wait for actual window focus before bringing a retained task to the front.
    private boolean prepareGestureEntry(Intent intent){
        boolean gesture=intent.getBooleanExtra(EXTRA_DESKTOP_GESTURE,false);
        String ticket=gesture?intent.getStringExtra(EXTRA_GESTURE_TICKET):null;
        resolvingGesture=ticket!=null;
        gestureAwaitingFocus=resolvingGesture||gesture&&!hasWindowFocus()&&StageActivity.hasRetained();
        if(resolvingGesture){
            intent.removeExtra(EXTRA_GESTURE_TICKET);
            int request=++entryGeneration;
            DesktopGestureSettings.takeEntry(ticket,component->{
                if(request!=entryGeneration||isFinishing()||isDestroyed())return;
                gestureComponent=component;
                resolvingGesture=false;
                continueGestureEntry();
            });
        }
        return gestureAwaitingFocus;
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)continueGestureEntry();
    }
    private void continueGestureEntry(){
        if(!gestureAwaitingFocus||resolvingGesture||!active||isFinishing()||isDestroyed()||!hasWindowFocus())return;
        gestureAwaitingFocus=false;
        if(!resumeRetained()){
            routingStage=false;
            route.launch(false);
            armAutoEntryFallback();
            if(workspaceLoaded)updateEnter();else reloadLibrary();
        }
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);setIntent(intent);
        entryGeneration++;recentEntry.cancel();
        shortcutId=intent.getStringExtra(WorkspaceShortcuts.EXTRA_ID);
        boolean showHome=intent.getBooleanExtra(EXTRA_SHOW_HOME,false);
        if(!showHome&&shortcutId==null)readUriToken(intent);
        else cancelPendingUriToken();
        gestureAwaitingFocus=false;gestureComponent=null;resolvingGesture=false;
        if(!showHome&&shortcutId==null){
            if(prepareGestureEntry(intent)){
                launching=false;recentLoading=false;
                route.stayHome();
                routingStage=true;
                if(activeDialog!=null&&activeDialog.isShowing())activeDialog.dismiss();
                renderEntry();
                return;
            }
            if(resumeRetained())return;
        }
        route.launch(showHome);armAutoEntryFallback();
        shortcutLoaded=false;launching=false;recentLoading=false;routingStage=false;
        workspaceLoaded=false;StageActivity.closeForLaunch();updateEnter();reloadLibrary();if(controller!=null)controller.refresh();
    }
    @Override protected void onStart(){
        super.onStart();if(isFinishing())return;
        rootActivation.observe(rootChanged);
        shizukuActivation.addListener(shizukuChanged);
        armAutoEntryFallback();active=true;launching=false;recentLoading=false;routingStage=gestureAwaitingFocus;workspaceLoaded=false;updateEnter();if(controller!=null)controller.refresh();reloadLibrary();
    }
    private void reloadLibrary(){
        int generation=++loadGeneration;
        WorkspacePersistence.get(this).library(loaded->showLibrary(generation,loaded),
                message->{if(active&&!isFinishing()&&!isDestroyed()&&generation==loadGeneration){gestureComponent=null;route.stayHome();home.error(message);workspaceLoaded=false;updateEnter();}});
    }
    private void showLibrary(int generation, WorkspaceLibrary loaded) {
        if(!active||isFinishing()||isDestroyed()||generation!=loadGeneration)return;
        library=loaded;workspaceLoaded=true;updateEnter();
        if(home.getVisibility()==View.VISIBLE&&renderedHomeLibrary!=loaded){
            renderedHomeLibrary=loaded;
            home.library(loaded);
        }
    }
    private void setReloadAppPolicy(ReloadAppPolicy policy, Runnable afterSaved) {
        int generation=++loadGeneration;
        int navGen=dialogNavGeneration;
        workspaceLoaded=false;
        updateEnter();
        WorkspacePersistence.get(this).setReloadAppPolicy(policy,loaded->{
            showLibrary(generation,loaded);
            if(afterSaved!=null&&active&&!isFinishing()&&!isDestroyed()
                    &&generation==loadGeneration&&navGen==dialogNavGeneration&&activeDialog==null){
                afterSaved.run();
            }
        },message->{
            if(!active||isFinishing()||isDestroyed()||generation!=loadGeneration)return;
            Toast.makeText(this,message,Toast.LENGTH_LONG).show();
            reloadLibrary();
        });
    }
    private String reloadPolicyLabel(ReloadAppPolicy policy) {
        if (policy == ReloadAppPolicy.START_EMPTY) return getString(R.string.home_reload_start_empty);
        if (policy == ReloadAppPolicy.RESTORE_LAST) return getString(R.string.home_reload_restore_last);
        return getString(R.string.home_reload_keep_running);
    }
    private void reloadPolicyPanel() {
        ReloadAppPolicy current = library == null ? ReloadAppPolicy.DEFAULT : library.reloadAppPolicy;
        WorkbenchDialog dialog = new WorkbenchDialog(this, getString(R.string.home_reload_policy),
                getString(R.string.home_reload_policy_subtitle) + " · 选定后自动返回设置页", 440)
                .panelSurface().backAction("帮助与设置", this::helpPanel);
        LinearLayout group = dialog.settingsGroup("冷启动加载策略", "进入工作台时");
        addReloadPolicyOption(dialog, group, ReloadAppPolicy.KEEP_RUNNING, current,
                R.string.home_reload_keep_running, R.string.home_reload_keep_running_detail, true);
        addReloadPolicyOption(dialog, group, ReloadAppPolicy.START_EMPTY, current,
                R.string.home_reload_start_empty, R.string.home_reload_start_empty_detail, true);
        addReloadPolicyOption(dialog, group, ReloadAppPolicy.RESTORE_LAST, current,
                R.string.home_reload_restore_last, R.string.home_reload_restore_last_detail, false);
        dialog.action("返回帮助与设置", false, () -> dialog.runAfterDismiss(this::helpPanel));
        showDialog(dialog);
    }
    private void addReloadPolicyOption(WorkbenchDialog dialog, LinearLayout group, ReloadAppPolicy option,
                                       ReloadAppPolicy current, int titleRes, int detailRes, boolean dividerBelow) {
        boolean chosen = option == current;
        WorkbenchIcon.Kind icon = chosen ? WorkbenchIcon.Kind.CHECK : WorkbenchIcon.Kind.APPS;
        dialog.settingsRow(group, icon, getString(titleRes), getString(detailRes),
                chosen ? "当前生效" : null, chosen, false, dividerBelow, true,
                () -> setReloadAppPolicy(option, this::helpPanel));
    }
    private void createSet(){if(library!=null)new ApplicationSetEditor(this,library.current.style,this::showDialog,this::reloadLibrary).display();}
    private void manageSets(){if(library!=null)new WorkspaceManager(this,library.current,this::showDialog,definition->{
        if(!active)return;if(authorized){launching=true;updateEnter();startStage();}else{reloadLibrary();Toast.makeText(this,"已选择应用组合，请先完成激活",Toast.LENGTH_LONG).show();}
    }).display();}
    private void showDialog(Dialog dialog){
        dialogNavGeneration++;
        activeDialog=dialog;dialog.setOnDismissListener(d->{if(activeDialog==dialog){activeDialog=null;if(active&&!launching)reloadLibrary();}});dialog.show();
    }
    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        if(active&&route!=null&&route.pending()&&route.fallbackReady()&&!explicitLaunch())updateEnter();
    }
    @Override protected void onPause(){
        resumed=false;
        super.onPause();
    }
    private void updateEnter(){
        renderEntry();
        home.state(authorized,workspaceLoaded,launching,recentLoading,
                route.showPendingEntry(home.getVisibility()==View.VISIBLE,explicitLaunch()));
        boolean entryReady=authorized&&!rootActivation.snapshot().busy;
        if(entryReady&&workspaceLoaded&&!launching)tryShortcut();
        boolean foreground=route.canAutoEnter(active,resumed,explicitLaunch())&&!isFinishing()&&!isDestroyed();
        if(route.take(foreground,entryReady,workspaceLoaded,launching,shortcutId!=null)){routingStage=true;enterWorkspace();}
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if (route == null) return;
        out.putBoolean("auto_entry",route.pending());
        out.putBoolean("home_fallback_ready",route.fallbackReady());
    }
    private void fitEntryTagline(){
        boolean show=EntryPresentation.showTagline(cancelRoot.getVisibility()==View.VISIBLE,
                getResources().getConfiguration().screenHeightDp);
        entryTagline.setVisibility(show?View.VISIBLE:View.GONE);
    }
    private void syncAppearance(){
        int paper=HomeScreen.paperColor(this);
        getWindow().setStatusBarColor(paper);getWindow().setNavigationBarColor(paper);
        if(entryContainer!=null)entryContainer.setBackgroundColor(paper);
        if(entryTagline!=null)entryTagline.setTextColor(HomeScreen.inkColor(this));
        if(entryStatus!=null)entryStatus.setTextColor(HomeScreen.mutedColor(this));
        if(cancelRoot!=null){
            cancelRoot.setTextColor(HomeScreen.inkColor(this));
            cancelRoot.setBackground(WorkbenchUi.touchBorder(this,0,HomeScreen.mutedColor(this),14));
        }
        boolean lightBars=!HomeScreen.isDark(this);
        WindowCompat.setSystemBarsAppearance(getWindow(),lightBars,lightBars);
    }
    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        syncAppearance();
        if(entryTagline!=null)fitEntryTagline();
        if(home!=null)home.configurationChanged();
        if(activeDialog instanceof AppPanel)((AppPanel)activeDialog).configurationChanged();
        if(activeDialog instanceof WorkbenchDialog)((WorkbenchDialog)activeDialog).fit();
    }
    private void openActivation(){startActivity(new Intent(this,WirelessActivationActivity.class));}
    private void helpPanel(){
        WorkbenchDialog dialog=new WorkbenchDialog(this,"帮助与设置",getString(R.string.stage_workbench_label)+" · "+BuildConfig.VERSION_NAME,440).panelSurface();
        LinearLayout startupGroup=dialog.settingsGroup("启动与跨窗体验","首页 · 系统入口");
        if(workspaceLoaded&&library!=null){
            dialog.settingsRow(startupGroup,WorkbenchIcon.Kind.APPS,getString(R.string.home_reload_policy),
                    "控制冷启动或退出后再次进入工作台时保留哪些应用",
                    reloadPolicyLabel(library.reloadAppPolicy),true,true,true,true,this::reloadPolicyPanel);
            dialog.settingsRow(startupGroup,WorkbenchIcon.Kind.SHORTCUT,"桌面快捷手势",
                    DesktopGestureSettings.summary(library.desktopGestures),
                    null,false,true,true,true,()->showDialog(DesktopGestureSettings.panel(this,library.desktopGestures)));
        }
        dialog.settingsRow(startupGroup,WorkbenchIcon.Kind.SHORTCUT,"外部手势 / URL 调用",
                "复制 paperfly:// 链接，供第三方手势软件调用",
                null,false,true,true,true,()->UrlSchemePanel.show(this,library==null?null:library.saved,this::showDialog));
        boolean overlayReady=VirtualDisplayDragCatcher.canUseOverlayCatcher(this);
        dialog.settingsRow(startupGroup,WorkbenchIcon.Kind.SPLIT,"跨窗拖放通信",
                overlayReady?"已支持全应用二段长按抓文字/图片、原生文件直拖与「分享 → 传到工作台窗口」"
                        :"全应用二段长按抓文字/图片与分享中转已可用；授权悬浮窗可额外开启图库/文件原生直拖",
                overlayReady?"已允许悬浮窗":"可增强原生文件直拖",overlayReady,true,true,true,
                ()->ShortcutsPanel.openOverlayPermissionSettings(this));
        dialog.settingsRow(startupGroup,WorkbenchIcon.Kind.PLUS,getString(R.string.home_qs_tile_title),
                QuickSettingsTilePolicy.subtitle(Build.VERSION.SDK_INT),
                null,false,true,false,true,this::requestAddQuickSettingsTile);

        LinearLayout serviceGroup=dialog.settingsGroup("激活","服务连接");
        dialog.settingsRow(serviceGroup,WorkbenchIcon.Kind.CHECK,authorized?"连接状态":"激活工作台",
                authorized?"服务已连接，可查看激活方式与权限状态":
                        "选择无线调试、USB、Shizuku 或 Root 激活",
                authorized?"已连接":"待激活",authorized,true,true,true,this::openActivation);
        dialog.settingsRow(serviceGroup,WorkbenchIcon.Kind.SHORTCUT,"USB 激活说明",
                "使用电脑连接数据线执行激活命令的步骤指南",null,false,true,true,true,
                ()->startActivity(new Intent(this,WirelessActivationActivity.class)
                        .putExtra(WirelessActivationActivity.EXTRA_USB_GUIDE,true)));
        LinearLayout infoGroup=dialog.settingsGroup("诊断","关于应用");
        dialog.settingsRow(infoGroup,WorkbenchIcon.Kind.MEMORY,"诊断记录","查看最近的窗口运行日志与异常记录",
                null,false,true,true,true,this::report);
        showDialog(dialog);
    }
    @Override protected void onStop(){gestureAwaitingFocus=false;gestureComponent=null;resolvingGesture=false;active=false;entryGeneration++;cancelAutoEntryFallback();
        if(rootActivation!=null)rootActivation.unobserve(rootChanged);
        if(shizukuActivation!=null)shizukuActivation.removeListener(shizukuChanged);recentEntry.cancel();super.onStop();}
    private void requestAddQuickSettingsTile(){
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU){
            StatusBarManager manager=getSystemService(StatusBarManager.class);
            if(manager==null){showQuickSettingsManualGuide();return;}
            try{
                manager.requestAddTileService(
                        new ComponentName(this,WorkbenchTileService.class),
                        getString(R.string.stage_workbench_label),
                        Icon.createWithResource(this,R.drawable.ic_tile_workbench),
                        getMainExecutor(),
                        resultCode->{
                            if(isFinishing()||isDestroyed())return;
                            int normalized=resultCode==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED?QuickSettingsTilePolicy.RESULT_TILE_ADDED
                                    :resultCode==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED?QuickSettingsTilePolicy.RESULT_TILE_ALREADY_ADDED
                                    :resultCode==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED?QuickSettingsTilePolicy.RESULT_TILE_NOT_ADDED:-1;
                            QuickSettingsTilePolicy.Outcome outcome=QuickSettingsTilePolicy.classifyResult(normalized);
                            Toast.makeText(this,QuickSettingsTilePolicy.messageFor(outcome),
                                    outcome==QuickSettingsTilePolicy.Outcome.FAILED?Toast.LENGTH_LONG:Toast.LENGTH_SHORT).show();
                        });
            }catch(RuntimeException error){
                Toast.makeText(this,QuickSettingsTilePolicy.messageFor(QuickSettingsTilePolicy.Outcome.FAILED),Toast.LENGTH_LONG).show();
            }
            return;
        }
        showQuickSettingsManualGuide();
    }
    private void showQuickSettingsManualGuide(){
        new AlertDialog.Builder(this).setTitle(R.string.home_qs_tile_title)
                .setMessage(QuickSettingsTilePolicy.manualGuide())
                .setPositiveButton("知道了",null).show();
    }
    private void report(){String details=getSharedPreferences("workspace",MODE_PRIVATE).getString("last_stage_report","尚无窗口记录。");new AlertDialog.Builder(this).setTitle("最近的窗口记录").setMessage(details)
        .setPositiveButton("完成",null).setNeutralButton("设备诊断",(d,w)->controller.diagnose()).show();}
    @Override protected void onDestroy(){cancelPendingUriToken();active=false;loadGeneration++;cancelAutoEntryFallback();recentEntry.close();if(activeDialog!=null)activeDialog.dismiss();if(controller!=null)controller.close();if(home!=null)home.close();super.onDestroy();}
}
