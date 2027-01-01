package cn.paperfly.workbench;

import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.model.OpenCanvasPair;
import cn.paperfly.workbench.model.WindowPreferences.ScreenOrientation;

import android.app.Activity;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.AppDisplayProfile;
import cn.paperfly.workbench.model.AppPickerPreferences;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.CropRegion;
import cn.paperfly.workbench.model.DeepPressDragConfig;
import cn.paperfly.workbench.model.SceneLibrary;
import cn.paperfly.workbench.model.ScenePreset;
import cn.paperfly.workbench.model.DockEntry;
import cn.paperfly.workbench.model.FloatingHubConfig;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceOptions;
import cn.paperfly.workbench.model.WindowPlacement;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.Choreographer;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.ParallelLayout.Axis;
import cn.paperfly.workbench.external.ExternalPointerTarget;
import cn.paperfly.workbench.data.WorkspacePersistence;
import cn.paperfly.workbench.model.MenuPreferences;
import cn.paperfly.workbench.model.WindowPreferences;
import cn.paperfly.workbench.model.WindowPreferences.Option;
import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;
import cn.paperfly.workbench.model.MenuSlotAction;
import cn.paperfly.workbench.model.MenuSlots;
import cn.paperfly.workbench.model.NotificationTargets;
import cn.paperfly.workbench.model.NotificationTargets.Target;
import cn.paperfly.workbench.model.WorkspaceDraft;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import cn.paperfly.workbench.model.WorkspaceLibrary;
import cn.paperfly.workbench.model.WorkspaceLibrary.PortraitChoice;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Persistent live surfaces share one scene. A swap never restores an OEM freeform task. */
public final class StageActivity extends Activity {
    static final String EXTRA_GESTURE_APP="workbench_gesture_app";
    private static final long INTERACTION_FRAME_GRACE_MS=1200;
    private static final long PORTRAIT_PROBE_INTERVAL_MS=1000;
    private static final long LEGACY_FULLSCREEN_SETTLE_MS=240;
    private static final long LEGACY_FULLSCREEN_REVERSE_SETTLE_MS=720;
    private static final long LEGACY_FULLSCREEN_PREVIEW_GRACE_MS=360;
    // Even after the first matching buffer, the display may briefly letterbox the app.
    private static final long TILED_RESIZE_SETTLE_MS=180;
    // On HyperOS a valid resized buffer can still contain the task's slide-in for ~270 ms.
    // Resizing several tiled or Open Canvas panes together can also delay the final app layout.
    private static final long TILED_SLOW_RESIZE_SETTLE_MS=280;
    private static final long RIBBON_RESIZE_PREVIEW_GRACE_MS=280;
    private static java.lang.ref.WeakReference<StageActivity> active=new java.lang.ref.WeakReference<>(null);
    // A translucent launcher sheet may pause us indefinitely. Only a real stop
    // should hand off the tasks. Some launchers show no sheet at all.
    private boolean launcherPinPending;
    private final Runnable pinFocusTimeout=()->{
        clearLauncherPin();
        if(!this.paused&&!this.stopped&&!this.ending&&!this.switchingDefinition&&!isDestroyed()){
            syncRailActivity();focusCurrent();
        }
    };
    void holdForPin(){
        main.removeCallbacks(pinFocusTimeout);
        launcherPinPending=true;externalPicker=true;
        main.postDelayed(pinFocusTimeout,1500);
    }
    private void clearLauncherPin(){
        if(!launcherPinPending)return;
        main.removeCallbacks(pinFocusTimeout);
        launcherPinPending=false;
        if(!imagePicking)externalPicker=false;
    }
    private static volatile String queuedUriToken;
    static boolean hasRetained(){
        StageActivity current=active.get();
        return current!=null&&!current.ending&&!current.isFinishing();
    }
    static boolean isForegroundRetained(){
        StageActivity current=active.get();
        return current!=null&&!current.ending&&!current.isFinishing()&&!current.stopped;
    }
    static void queueUriToken(String token){
        if(token==null||token.isEmpty())return;
        queuedUriToken=token;
        StageActivity current=active.get();
        if(current!=null&&!current.ending&&!current.isFinishing()&&!current.paused&&!current.stopped&&current.started){
            current.main.post(current::consumePendingUriCommand);
        }
    }
    static void cancelDeferredBackgroundHandoff(){
        StageActivity current=active.get();
        if(current!=null)current.main.removeCallbacks(current.deferredBackgroundHandoff);
    }
    static boolean resumeRetained(android.content.Context from){
        if(!hasRetained())return false;
        cancelDeferredBackgroundHandoff();
        from.startActivity(new Intent(from,StageActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP));return true;
    }
    static void closeForLaunch(){StageActivity current=active.get();if(current!=null&&!current.ending)current.leave();}
    private final PlayerBrightness playerBrightness=new PlayerBrightness();
    private int touchSlop;
    private int[] screenOnDisplays=ScreenOnPolicy.NONE;
    private final IBinder session=new IStageSession.Stub(){
        @Override public void onGestureReturn(int display){
            main.post(()->{
                if(ending||isDestroyed()||switchingDefinition||display<=0)return;
                for(AppWindow w:windows)if(w.display==display&&!w.removed&&!w.closing){
                    gestureApp=null;
                    gestureWindow=w;
                    if(applyGestureEntry())arrange(false);
                    return;
                }
            });
        }
        @Override public void onPlayerBrightness(int display,float value){
            long receivedAt=SystemClock.uptimeMillis();
            main.post(()->{
                if(!ending&&!isDestroyed()&&playerBrightness.update(display,value,receivedAt))
                    syncPlayerBrightness();
            });
        }
        @Override public void onScreenOnRequests(int[] ids){
            main.post(()->{
                if(ending||isDestroyed())return;
                screenOnDisplays=ids==null?ScreenOnPolicy.NONE:ids;
                syncKeepScreenOn();
            });
        }
        @Override public void onExternalWindowActivated(int display,String windowId,boolean resumed,long frameAfterNanos){
            main.post(()->handleExternalWindowActivated(display,windowId,resumed,frameAfterNanos));
        }
    };
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService sampler=Executors.newSingleThreadExecutor();
    private final ExecutorService icons=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final StageScrollLink<AppWindow> scrollLink=new StageScrollLink<>(worker,main::post,this::updateScrollIndicators,this::notice);
    private final Set<Integer> stageSurfaceFailures=new HashSet<>();
    private int stageSurfaceGeneration;
    private boolean stageSurfacesParked,stageSurfaceResumePending,stageReclaimPending,stageReclaimRunning,stageBackgroundPrepared;
    private final StageSelection selection=new StageSelection();
    private final CardSession slots=new CardSession();
    private final List<AppWindow> windows=new ArrayList<>();
    private final WindowLoadQueue<LoadRequest> loads=new WindowLoadQueue<>();
    private final Runnable loadTick=this::advanceLoads;
    private boolean restoring;
    private final Runnable bridgeListener=this::connect;
    private IWorkbenchService service;
    private boolean reconnectingStage;
    private FrameLayout localRoot;
    private StageEntryStatus entryStatus;
    private FrameLayout scene;
    private InsetBackdropHost backdropHost;
    private boolean gestureBarHidden;
    private StageExternalPresenter externalPresenter;
    private boolean externalScreenshotFrame;
    private FrameLayout addCard,addBadge;
    private GradientDrawable addCardBackground,addBadgeBackground;
    private View addBadgeIcon;
    private SplitDivider splitDivider;
    private StageCornerGrips cornerGrips;
    private final float[] primaryGripBounds=new float[4];
    private final ParallelSession parallelTiles=new ParallelSession();
    private final ParallelEmptySlots parallelEmptySlots=new ParallelEmptySlots(this::pickParallelSlot);
    private ParallelDividers parallelDividers;
    private float parallelResizePreview,parallelResizePending;
    private Axis parallelResizeAxis;
    private ParallelLayout.Preset parallelResizePreset;
    private static final Axis[] PARALLEL_AXES=Axis.values();
    private final float[] parallelFractionScratch=new float[PARALLEL_AXES.length];
    private boolean adaptiveScene;
    private boolean parallelResizeFramePending;
    private final Choreographer.FrameCallback parallelResizeFrame=time->{
        parallelResizeFramePending=false;
        if(parallelResizeAxis!=null){
            parallelResizePreview=parallelResizePending;
            applyParallelResizePreview();
        }
    };
    private ValueAnimator parallelResizeReturn;
    private WorkspaceCard splitPreview;
    private SplitEmphasis emphasis;
    private SplitDrop railSplitDrop,dockSplitDrop;
    private boolean splitCommitting;
    private boolean stageSplitTransition;
    private WorkspaceCard separatingSplit;
    // Retain the displayed rectangle across a close and its asynchronous canvas commit.
    private boolean liveReflow;
    private final StageCardPose addCardPose=new StageCardPose();
    private final android.graphics.Rect addCardClip=new android.graphics.Rect();
    private boolean addCardClipApplied;
    private MenuPreferences.DockPosition parallelDockPosition=MenuPreferences.DockPosition.DEFAULT;
    private MenuSlots menuSlots=MenuSlots.DEFAULT;
    private NotificationTargets notificationTargets=NotificationTargets.NONE;
    private NotificationSettingsPanel notificationSettings;
    private NotificationRoutes.Opening pendingNotification;
    private static final long NOTIFICATION_USER_LEAVE_GUARD_MS=600L;
    private long suppressUserLeaveUntilUptimeMs;
    private final Runnable notificationTimeout=()->finishNotification("窗口未就绪，请重新点通知");
    private boolean sideSecondaryActionVisible=StageMenuCustomization.isSideSecondaryVisible(MenuSlots.DEFAULT.phoneSideAction,Build.VERSION.SDK_INT);
    private boolean stylePreviewing,styleResizeFillPending;
    private WorkspaceStyle styleBeforePreview;
    private boolean physicalHandoffPending;
    private final boolean checkSplitFrames=WindowCanvasPolicy.needsSplitFrameCheck(Build.MANUFACTURER,Build.VERSION.SDK_INT);
    private final boolean physicalSupported=PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT);
    private WorkbenchFloatingHub floatingHub;
    private FloatingHubConfig floatingHubConfig=FloatingHubConfig.DEFAULT;
    private AppPickerPreferences appPickerPreferences=AppPickerPreferences.DEFAULT;
    private WorkspaceMode defaultWorkspaceMode=null;
    private DeepPressDragConfig deepPressDragConfig=DeepPressDragConfig.DEFAULT;
    private WorkspaceMode restoredSessionWorkspaceMode=null;
    private static final String PROCESS_SESSION_ID=java.util.UUID.randomUUID().toString();
    private static final String STATE_SESSION_WORKSPACE_MODE="session_workspace_mode";
    private static final String STATE_SESSION_PROCESS_ID="session_process_id";
    private static final String STATE_RECONNECTING="session_reconnecting";
    private List<WorkspaceDefinition> savedWorkspaces=Collections.emptyList();
    private boolean hubTouchSequence, dockTouchSequence;
    private final android.graphics.Rect hubExclusionRect=new android.graphics.Rect();
    private ParallelWindowControls parallelWindowControls;
    private final DesktopSession desktop=new DesktopSession();
    private DesktopModeController desktopController;
    private final DesktopMouse<AppWindow> desktopMouse=new DesktopMouse<>(this::sendDesktopMouse);
    private int desktopBottomInset;
    private boolean applyingTaskbarHeight;
    private boolean externalDesktopFullscreen;
    private String desktopPowerSummary="";
    private DesktopTrayMonitor desktopTrayMonitor;
    private DesktopTrayPopup desktopTrayPopup;
    private static final long DESKTOP_TRAY_MEMORY_INTERVAL_MS=5000L;
    private final Runnable desktopTrayMemoryTick=new Runnable(){
        @Override public void run(){
            if(!desktopTrayMemoryActive())return;
            refreshDesktopTrayMemory();
            if(!powerMonitoringActive())main.postDelayed(this,DESKTOP_TRAY_MEMORY_INTERVAL_MS);
        }
    };
    private final SpatialCanvasSession spatial=new SpatialCanvasSession();
    private SpatialCanvasController board;
    private StageExternalDisplay externalDisplay;
    private final OpenCanvasSession openCanvas=new OpenCanvasSession();
    private OpenCanvasOverlay openCanvasOverlay;
    private OpenCanvasModeController canvasController;
    private boolean openCanvasOverviewBeforePick;
    private OpenCanvasLayout openCanvasDragBase;
    private OpenCanvasLayout presentedOpenCanvas;
    private int openCanvasGrabberSlot=-1;
    private AppWindow openCanvasFocus;
    private final float[] openCanvasLefts=new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] openCanvasTops=new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] openCanvasRights=new float[OpenCanvasSession.MAX_VISIBLE];
    private final float[] openCanvasBottoms=new float[OpenCanvasSession.MAX_VISIBLE];
    private final OpenCanvasLayout.PeekEdge[] openCanvasPeeks=new OpenCanvasLayout.PeekEdge[OpenCanvasSession.MAX_VISIBLE];
    private final String[] openCanvasSlotIds=new String[OpenCanvasSession.MAX_VISIBLE];
    private final String[] openCanvasSlotNames=new String[OpenCanvasSession.MAX_VISIBLE];
    private final StageMotion[] openCanvasEmptyX=new StageMotion[]{new StageMotion(0),new StageMotion(0),new StageMotion(0)};
    private final StageMotion[] openCanvasEmptyY=new StageMotion[]{new StageMotion(0),new StageMotion(0),new StageMotion(0)};
    private final StageMotion[] openCanvasEmptyW=new StageMotion[]{new StageMotion(0),new StageMotion(0),new StageMotion(0)};
    private final StageMotion[] openCanvasEmptyH=new StageMotion[]{new StageMotion(0),new StageMotion(0),new StageMotion(0)};
    private final OpenCanvasPeekGesture.Path[] openCanvasEmptyPeek=new OpenCanvasPeekGesture.Path[OpenCanvasSession.MAX_VISIBLE];
    private final OpenCanvasLayout.DividerDragResult openCanvasDragOutcome=new OpenCanvasLayout.DividerDragResult();
    private final int[] controlLocation=new int[2];
    private final StageControlHit controlHit=this::hitsControl;
    private AppPanel appPanel;
    private android.app.Dialog activeDialog,memoryDialog,stageMenuDialog,spatialWindowMenu,desktopWindowMenu;
    private int dialogNavGeneration;
    private Runnable backgroundPickReturn;
    private LinearLayout memoryRows,powerRows;
    private StageControls toolbar;
    private CapsuleDropOverlay capsuleDropOverlay;
    private final StageChromePolicy.BottomDockAvoidance dockAvoidanceScratch=new StageChromePolicy.BottomDockAvoidance();
    private final StageChromePolicy.DragSnapTarget dragSnapScratch=new StageChromePolicy.DragSnapTarget();
    private FloatingHubConfig.Placement lastCapsuleSnapPlacement;
    private boolean lastCapsuleSnapRight;
    private StageDock dock;
    private int dockExternalDensityDpi;
    private int chromeDensityDpi;
    private DockDragOverlay dockDragOverlay;
    private StageDock.Item activeDockDragItem;
    private final HyperDockInsert hyperDrop=new HyperDockInsert();
    private DockPopover dockPopover;
    private RailRadialMenu railRadialMenu;
    private AppMetadataReader metadataReader;
    private PortraitLayoutHint portraitHint;
    private SecureWindowBanner secureWindowBanner;
    private ImeCompatBanner imeCompatBanner;
    private Map<String,PortraitChoice> portraitChoices=Collections.emptyMap();
    private Map<String,AppDisplayProfile> displayProfiles=Collections.emptyMap();
    private final Set<String> savingPortraitChoices=new HashSet<>();
    private final Set<String> savingImeCompatPackages=new HashSet<>();
    private boolean portraitProbePending;
    private long lastTouchUpAt;
    private final ActivityProbePolicy activityProbe=new ActivityProbePolicy();
    private final Runnable portraitTick=this::checkPortraitCompatibility;
    private final Runnable checkInputStatusTask=this::checkInputStatus;
    private final java.util.function.Predicate<MotionEvent> dispatchAfterTransferFingersRef=this::dispatchAfterTransferFingers;
    private final java.util.function.Predicate<MotionEvent> dispatchStageTouchRef=this::dispatchStageTouch;
    private final java.util.function.Predicate<MotionEvent> dispatchBackTouchRef=this::dispatchBackTouch;
    private final java.util.function.Predicate<MotionEvent> superDispatchTouchRef=super::dispatchTouchEvent;
    private DockFolderEditor dockFolders;
    private DockCatalog dockCatalog;
    private PackageEvents packageEvents;
    private final CanvasMotionMapper canvasMotion = new CanvasMotionMapper();
    private final StylusInputPolicy.DispatchGuard stylusGuard = new StylusInputPolicy.DispatchGuard();
    private StageTouchGestures touchGestures;private boolean touchGesturesEnabled=true;
    private final RecentEntry dockRecents=new RecentEntry();
    private final RecentEntry uriRecents=new RecentEntry();
    private int uriCommandGeneration;
    private int pendingUriLookup=-1;
    private int pendingCombinationActivations;
    private final List<String> recentDockApps=new ArrayList<>();
    private int appliedFloatingDockInset;

    private boolean dockShown=true,railDragArmed,railDragDirect,dockDragging,railReordering,railReorderChanged,railMenuHolding;
    private float railMenuHoldX,railMenuHoldY;
    private int railReorderSlot=-1;
    private final Runnable armRailDrag=()->{if(this.trackingRail&&this.touchedSide!=null&&this.railGesture.tap()){openRailRadialMenuFromHold();}};
    private AppWindow movingWindow;
    private boolean movingWindowResizing,freeformResizeCommitting;
    private WindowPlacement dragOriginal;
    private float dragX,dragY;

    private boolean resizing,replanAfterClose;
    private final RailActivityPolicy railActivity=new RailActivityPolicy();
    private int railActivityCalls;
    private final StagePresentation presentation=new StagePresentation();
    private int hostImeBottom;
    private final HyperRibbonSession hyperSession=new HyperRibbonSession();
    private boolean hyperLandscapeVertical;
    private HyperRibbonModeController ribbon;
    private HyperRibbonDividers hyperDividers;
    private HyperQuickNavOverlay hyperQuickNav;
    private final HyperRibbonLift hyperLift=new HyperRibbonLift();
    private String settlingRibbonPane;
    private boolean ribbonRebalancing;
    private String typingResizeWindow;
    private final HyperResizeGate hyperResize=new HyperResizeGate(main,worker);
    private ResizeVeilOverlay resizeVeil;
    private final java.util.Map<WorkspaceMode,StageModeController> modeControllers=new java.util.EnumMap<>(WorkspaceMode.class);
    private StageModeController activeModeController;
    private OneStepModeController oneStepController;
    private final OneStepVideo oneStepVideo=new OneStepVideo();
    private boolean changingVideoLayout;
    private TransferDragController transferController;
    private final int[] transferSceneLoc=new int[2];
    private int transferEdgeScrollDir;
    private final Runnable transferEdgeScrollTick=new Runnable(){
        @Override public void run(){
            if(ending||paused||transferEdgeScrollDir==0||!hyperMode()||transferController==null||!transferController.isActiveOverlay()){
                transferEdgeScrollDir=0;
                return;
            }
            ribbon.onScrollBy(transferEdgeScrollDir*dp(12));
            main.postDelayed(this,16L);
        }
    };
    private final StageFullscreenMotion fullscreenMotion=new StageFullscreenMotion();
    private final android.view.ViewTreeObserver.OnPreDrawListener fullscreenLayout=this::layoutFullscreenFrame;
    private android.graphics.Insets fullscreenInsets=android.graphics.Insets.NONE;
    private boolean applyingFullscreenLayout;
    private String fullscreenContentCard;
    private final StageKeyboard keyboard=new StageKeyboard();
    private final InputFocusGate focusGate=new InputFocusGate();
    private boolean touchForwardedDown;
    private AppWindow parallelFocus;
    private ParallelSelection parallelSelection;
    private record ParallelSelection(AppWindow window,CardPlacement placement,boolean drop,Runnable after) {}
    private String parallelDropTarget,parallelDropSourceId,parallelDropLabel,parallelDropDebug="";
    private AppWindow parallelDragWindow;
    private String parallelDragCardId;
    private float parallelDragStartX,parallelDragStartY;
    private StageLayout.Bounds parallelDragOrigin;
    private int parallelInsertPreviewSlot=-1;
    private boolean parallelLayoutChanged;
    private boolean returningFromTiles;
    private int canvasGeneration;
    private Bundle memoryReport;
    private boolean sampling;
    private int memoryGeneration;
    private final MemorySamplingPolicy memorySampling=new MemorySamplingPolicy();
    private final Runnable memoryTick=this::sampleMemory;
    private final PowerMonitorPolicy powerMonitor=new PowerMonitorPolicy();
    private final Runnable powerTick=this::samplePower;
    private ExecutorService powerSampler;
    private int powerSampleGeneration;
    private boolean powerSampling,powerOverlayEnabled;
    private PowerOverlayView powerOverlay;
    private RailGesture railGesture;
    private TopRailHandle topRailHandle;
    private StageChromePolicy.GlobalControl presentedControl=StageChromePolicy.GlobalControl.NONE;
    private int menuCutoutLeft,menuCutoutTop,menuCutoutRight,menuCutoutBottom;
    private int lastDockSafeBottom,lastFloatingSideInset;
    private AppWindow touchedSide;
    private boolean trackingRail,touchedAddCard,railDismissReady;
    private final int[] railOrigin=new int[2];
    private float railOffset,gestureOffset,gestureWidth,gestureHeight,gestureWindowLeft,gestureWindowRight,gestureWindowEdgeY;
    private boolean animating,frameMoving;
    private long lastFrameNanos;
    private int animationFrames;
    private final StageMotion.Frame motionFrame=new StageMotion.Frame();
    private final Choreographer.FrameCallback animation=this::animateFrame;
    private final SceneDiagnosticsQueue sceneDiagnostics=BuildConfig.DEBUG
            ?new SceneDiagnosticsQueue(main::post,main::removeCallbacks,()->animating,this::writeSceneDiagnostics):null;
    private int logicalWidth,logicalHeight,density,nextId,lastSceneWidth,lastSceneHeight,lastSceneDensityDpi;
    private ScreenOnMode screenOnMode=ScreenOnMode.PRIMARY;
    private boolean ending,started,stopped,keepScreenOnApplied,switchingDefinition;
    private AppTarget[] initial;
    private AppTarget gestureApp;
    private AppWindow gestureWindow;
    private WorkspacePersistence persistence;
    private final CanvasBudget canvasBudget=new CanvasBudget();
    private WorkspaceDraft draft;
    private WorkspaceDefinition lastQueuedDraft;
    private cn.paperfly.workbench.model.ParallelLayoutPreferences lastQueuedParallelLayouts;
    private boolean pendingJointParallelCommit;
    private MenuPreferences lastQueuedMenuPreferences;
    private WindowPreferences windowPreferences=WindowPreferences.DEFAULT;
    private WorkspaceStyle style=WorkspaceStyle.DEFAULT;
    private StageLayout geometry;
    private boolean geometryDockVisible,geometryDockAutoHide;
    private final StageLayout.NormalScene normalScene=new StageLayout.NormalScene();
    private StageLayout normalCanvasGeometry,fullscreenCanvasGeometry,enlargedCanvasGeometry,enlargedFullscreenCanvasGeometry;
    private WorkspaceDefinition namingDefinition;
    private int namingCount=-1;
    private final java.util.Map<String,String> cardNames=new java.util.HashMap<>();
    private boolean saveErrorShown,externalPicker,layoutDirty,imagePicking,paused;
    private String pendingAppLockWindowId;
    private final WorkspaceBackground background=new WorkspaceBackground();
    private StageBackGesture backGesture;
    private StageRotationController rotationController;
    private int miniProgramDisplay=-1;
    private ParallelEdgeGesture parallelEdgeGesture;
    private float parallelEdgeProgress;
    private HostImeLayer imeLayer;
    private int imeRouteGeneration;
    private final boolean recoverPhoneIme=PhoneImeRecovery.supported(android.os.Build.VERSION.SDK_INT);
    private record PhoneImeTap(AppWindow target,int display,int input,int dialogs,int route,
                               long uptimeMs,long elapsedMs,long wallMs,boolean last,boolean hide) {
        long delay(){return hide?PhoneImeRecovery.HIDE_PROBE_DELAY_MS
                :(last?PhoneImeRecovery.FINAL_PROBE_MS:PhoneImeRecovery.PROBE_DELAY_MS);}
        PhoneImeTap finalCheck(){
            return new PhoneImeTap(target,display,input,dialogs,route,uptimeMs,elapsedMs,wallMs,true,false);
        }
    }
    private PhoneImeTap phoneImeTap,showingImeTap;
    private boolean dismissingExternalIme;
    private boolean retryLocalImeOnResume;
    private HostTouchLayer touchLayer;
    private List<android.graphics.Rect> appliedSceneExclusionRects=Collections.emptyList();
    private final int[] gestureExclusionOrigin=new int[2];
    private final StageRefreshRatePolicy refreshRatePolicy=new StageRefreshRatePolicy();
    private float appliedRefreshRate=-1f;
    private final Runnable relaxRefreshRate=()->syncHostRefreshRate(false);
    private boolean screenOffPaused,restartingFromStop;
    private ScreenOffPolicy screenOffCycle;
    private android.content.BroadcastReceiver screenOffUnlockReceiver;
    private final Runnable deferredScreenOffHandoff=()->{
        StagePresentation.DeferredUnlockAction action=StagePresentation.deferredUnlockAction(
                stopped,restartingFromStop,screenOffPaused,ending,isDeviceInteractive(),isKeyguardLocked());
        if(action==StagePresentation.DeferredUnlockAction.REARM_UNLOCK_LISTENER){
            registerScreenOffUnlockReceiver();
        }else if(action==StagePresentation.DeferredUnlockAction.HANDOFF_TO_BACKGROUND){
            screenOffPaused=false;
            if(rotationController!=null)rotationController.onStop(false,false);
            // A background handoff must not erase the service's temporary screen-off pauses.
            snapshotStageTasks();
        }
    };
    private final java.util.LinkedHashSet<String> pendingPackageChanges=new java.util.LinkedHashSet<>();
    private boolean pendingFullPackageRefresh;
    private int backRequests;
    private String activeDefaultIme="";
    private int activeImeGeneration;
    private int imeBannerDisplay = -1;
    private final ImeCanvasCompat.HeightNotice imeHeightNotice = new ImeCanvasCompat.HeightNotice();
    private java.util.Map<String,cn.paperfly.workbench.model.ImeWidthCompatChoice> imeWidthCompatOverrides=Collections.emptyMap();
    private final java.util.Set<String> runtimeOverflowImes=new java.util.HashSet<>();
    private android.database.ContentObserver defaultImeObserver;
    private boolean applyingImeCompatResize,applyingStyleLayout,pendingImeCompatResize;
    private final Runnable flushPendingImeCompat=this::flushPendingImeCompatResize;
    private boolean mirrorDisplaySupported=android.os.Build.VERSION.SDK_INT>=LiveMirrorPolicy.MIN_SDK;
    private int mirrorFailureCount;
    private boolean anyDisplayMirrorActive;

    // Only MainActivity can forward the helper's validated launcher to this private activity.
    private void receiveGestureEntry(Intent intent){
        String component=intent.getStringExtra(EXTRA_GESTURE_APP);
        intent.removeExtra(EXTRA_GESTURE_APP);
        gestureApp=component==null?null:new AppTarget(component);
        gestureWindow=null;
        if(gestureApp!=null&&appPanel!=null)appPanel.dismiss();
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        receiveGestureEntry(intent);
        receiveNotificationIntent(intent);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        WorkbenchNotificationListener.clear();
        // A shortcut only belongs to a retained instance. Never attach a bridge or load a draft for it.
        if(WorkbenchNotificationListener.token(getIntent())!=null){
            WorkbenchNotificationListener.clearOrphans(this);
            notice("原工作台已结束，请点应用原通知");
            ending=true;
            finish();
            return;
        }
        active=new java.lang.ref.WeakReference<>(this);
        if(state==null){
            if((getIntent().getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0)
                receiveGestureEntry(getIntent());
            captureUriTokenFromIntent(getIntent());
        }else{
            String savedProcess=state.getString(STATE_SESSION_PROCESS_ID);
            // The system can move a member to the phone when the old display owner
            // dies. Keep the restored host in its own task until the user returns.
            paused=state.getBoolean(STATE_RECONNECTING);
            String savedMode=PROCESS_SESSION_ID.equals(savedProcess)?state.getString(STATE_SESSION_WORKSPACE_MODE):null;
            if(savedMode!=null){
                try{restoredSessionWorkspaceMode=WorkspaceMode.valueOf(savedMode);}
                catch(IllegalArgumentException ignored){restoredSessionWorkspaceMode=null;}
            }
        }
        // Keep a focused host for physical-display navigation; live apps retain input ownership.
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        persistence=WorkspacePersistence.get(this);
        railActivity.setSupported(PlatformCapabilities.supportsRailPause(android.os.Build.VERSION.SDK_INT));
        metadataReader=new AppMetadataReader(this);
        rotationController=new StageRotationController(this);
        activeDefaultIme=readDefaultInputMethod();
        android.graphics.Rect bounds=WindowCompat.maximumWindowBounds(this);
        CanvasSize initialSize=CanvasSize.from(bounds.width(),bounds.height(),getResources().getDisplayMetrics().densityDpi);
        logicalWidth=initialSize.width;logicalHeight=initialSize.height;density=initialSize.density;
        touchSlop=android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        railGesture=new RailGesture(touchSlop);
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().setStatusBarContrastEnforced(false);getWindow().setNavigationBarContrastEnforced(false);
        getWindow().setNavigationBarDividerColor(Color.TRANSPARENT);
        WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        backdropHost=new InsetBackdropHost(this);
        backdropHost.setOnSceneLayoutSettled(this::onSceneBoundsSettled);
        backdropHost.setOnNormalInsetsChanged(localCutoutTopChanged->{
            normalScene.invalidate();
            if(presentation.immersive()){
                // In fullscreen a changed camera inset can move the header without resizing the scene.
                if(oneStepMode()&&localCutoutTopChanged)layoutDirty=true;
                geometry=null;
                scene.post(()->{
                    if(started&&!ending&&presentation.immersive()&&!fullscreenMotion.waitingForLayout()){
                        if(oneStepMode()&&layoutDirty)relayout();
                        else arrange(true);
                    }
                });
            }
        });
        scene=backdropHost.scene;scene.setClipChildren(false);
        backdropHost.scene.setMirrorActiveCheck(()->anyDisplayMirrorActive);
        portraitHint=new PortraitLayoutHint(this);
        scene.addView(portraitHint,new FrameLayout.LayoutParams(0,0));
        secureWindowBanner=new SecureWindowBanner(this);
        scene.addView(secureWindowBanner,new FrameLayout.LayoutParams(0,0));
        imeCompatBanner=new ImeCompatBanner(this);
        scene.addView(imeCompatBanner,new FrameLayout.LayoutParams(0,0));
        backdropHost.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                style.backgroundColors()));
        localRoot=new FrameLayout(this){
            @Override public android.view.PointerIcon onResolvePointerIcon(MotionEvent event,int index){
                android.view.PointerIcon icon=externalStageActive()?externalPresenter.companionPointerIcon(event):null;
                return icon!=null?icon:super.onResolvePointerIcon(event,index);
            }
        };
        entryStatus=new StageEntryStatus(localRoot,main);
        localRoot.addView(backdropHost,new FrameLayout.LayoutParams(-1,-1));
        setContentView(localRoot);
        externalPresenter=createExternalPresenter();
        externalPresenter.start();
        imeLayer=new HostImeLayer(this,()->phoneImeTap=null);
        touchLayer=new HostTouchLayer(this,new HostTouchLayer.Target(){
            @Override public boolean dispatchTouch(MotionEvent event){return StageActivity.this.dispatchTouchEvent(event);}
            @Override public boolean dispatchGenericMotion(MotionEvent event){return StageActivity.this.dispatchGenericMotionEvent(event);}
            @Override public android.view.PointerIcon companionPointerIcon(MotionEvent event){
                return externalStageActive()?externalPresenter.companionPointerIcon(event):null;
            }
        });
        configureFullscreenWindow();
        WindowCompat.setSystemBarsAppearance(getWindow(),false,false);
        toolbar=new StageControls(this,this::handleFloatingHubAction,this::showFloatingHubEditor);
        toolbar.applyConfig(floatingHubConfig);
        toolbar.setDragListener(new StageControls.DragListener(){
            @Override public void onDragStart(float rawX,float rawY){beginCapsuleCornerDrag(rawX,rawY);}
            @Override public void onDragMove(float rawX,float rawY){updateCapsuleCornerDrag(rawX,rawY);}
            @Override public void onDragEnd(float rawX,float rawY,boolean commit){finishCapsuleCornerDrag(rawX,rawY,commit,false);}
        });
        toolbar.setVisibility(View.INVISIBLE);
        scene.addView(toolbar,new FrameLayout.LayoutParams(dp(190),dp(48),Gravity.TOP|Gravity.LEFT));
        capsuleDropOverlay=new CapsuleDropOverlay(this);
        scene.addView(capsuleDropOverlay,new FrameLayout.LayoutParams(-1,-1));
        topRailHandle=new TopRailHandle(this,this::windowMenu);
        topRailHandle.setVisibility(View.GONE);
        scene.addView(topRailHandle,new FrameLayout.LayoutParams(dp(TopRailHandle.TOUCH_WIDTH_DP),dp(TopRailHandle.TOUCH_HEIGHT_DP),Gravity.TOP|Gravity.LEFT));
        powerOverlay=new PowerOverlayView(this,this::showMemory);
        powerOverlay.setVisibility(View.GONE);
        scene.addView(powerOverlay,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        addCard=new FrameLayout(this);
        addCardBackground=new GradientDrawable();addCardBackground.setColor(0x9616181d);addCardBackground.setCornerRadius(dp(18));
        addCardBackground.setStroke(Math.max(1,dp(1)),0x44ffffff,dp(6),dp(4));addCard.setBackground(addCardBackground);
        addBadge=new FrameLayout(this);addBadgeBackground=WorkbenchUi.shape(this,0x24ffffff,20);addBadge.setBackground(addBadgeBackground);
        addBadgeIcon=WorkbenchUi.icon(this,WorkbenchIcon.Kind.PLUS,WorkbenchUi.ACCENT);
        addBadge.addView(addBadgeIcon,new FrameLayout.LayoutParams(dp(20),dp(20),Gravity.CENTER));
        addCard.addView(addBadge,new FrameLayout.LayoutParams(dp(38),dp(38),Gravity.CENTER));
        addCard.setContentDescription("添加应用卡片");addCard.setOnClickListener(v->pickApp());
        addCard.setOnTouchListener((v,e)->{handleRailTouch(null,e,true);return true;});
        addCard.setVisibility(View.INVISIBLE);
        scene.addView(addCard,atOrigin(dp(140),dp(100)));
        parallelDividers=new ParallelDividers(this,new ParallelDividers.Listener(){
            @Override public boolean insideKeyboard(float x,float y){
                AppWindow w=parallelFocus;
                if(w==null||!w.ready||w.removed||w.closing||w.bufferEdge!=0||!w.portraitImeKnown
                        ||!w.portraitImeVisible||!(w.imeInsetTop>0f&&w.imeInsetTop<1f))return false;
                float localX=x-w.getX(),localY=y-w.getY(),height=w.getHeight()*w.getScaleY();
                return localX>=0f&&localX<w.getWidth()*w.getScaleX()&&localY>=height*w.imeInsetTop&&localY<height;
            }
            public void tap(Axis axis,float sceneX,float sceneY,View anchor){
                if(!resizing&&canResizeParallel())showParallelDividerMenu(axis,sceneX,sceneY,anchor);
            }
            public boolean begin(Axis axis){return beginParallelResize(axis);}
            public void move(Axis axis,float coordinate){previewParallelResize(axis,coordinate);}
            public void end(boolean commit){finishParallelResize(commit);}
            public void step(Axis axis,int direction){
                if(!resizing&&canResizeParallel()){
                    ParallelLayout current=parallelLayout(false);
                    float next=current.constrainedFraction(axis,parallelFraction(current.preset(),axis)+direction*.02f);
                    applyParallelFraction(current.preset(),axis,next,true);
                }
            }
            public void reset(Axis axis){
                if(!resizing&&canResizeParallel())resetParallelAxis(parallelLayout(false).preset(),axis);
            }
        });
        scene.addView(parallelDividers,new FrameLayout.LayoutParams(-1,-1));
        floatingHub=new WorkbenchFloatingHub(this,new WorkbenchFloatingHub.Listener(){
            @Override public void onAction(FloatingHubConfig.Action action,View anchor){
                if(hyperQuickNav!=null&&hyperQuickNav.isOverviewOpen())hyperQuickNav.hide();
                handleFloatingHubAction(action,anchor);
            }
            @Override public void onRestoreLayout(){
                restoreTemporaryLayout();
            }
            @Override public boolean onDismissStageRestore(){
                if(!globalControl().hasFloatingHub()
                        ||!presentation.dismissStageRestorePill())return false;
                updateHandleActions();
                notice("已收起，可从主菜单还原布局");
                return true;
            }
            @Override public void onExpandInput(){
                expandHyperInput();
            }
            @Override public void onOpenEditor(View anchor){
                showFloatingHubEditor(anchor);
            }
            @Override public void onPositionChanged(boolean dockedRight,float verticalFraction){
                boolean wasBottomAvoid=isBottomCornerCapsuleActive(globalControl());
                floatingHubConfig=floatingHubConfig.withPosition(dockedRight,verticalFraction);
                if(wasBottomAvoid!=isBottomCornerCapsuleActive(globalControl())){
                    syncFloatingHubAndDockBounds();
                }
                positionPowerOverlay();
                saveMenuPreferences();
                syncSystemGestureExclusion();
            }
            @Override public void onExpandedChanged(boolean expanded){
                if(!dockDragging&&linksCapsuleToFloatingDock()){
                    setFloatingControlsVisible(expanded);
                }
                syncFloatingHubAndDockBounds();
                syncSystemGestureExclusion();
            }
            @Override public void onBoundsChanged(){
                if(!fullscreenMotion.active())syncSystemGestureExclusion();
            }
            @Override public void onPillWidthChanged(){
                syncFloatingHubAndDockBounds();
                positionPowerOverlay();
            }
            @Override public void onCornerDragStart(float rawX,float rawY){
                beginCapsuleCornerDrag(rawX,rawY);
            }
            @Override public void onCornerDragMove(float rawX,float rawY){
                updateCapsuleCornerDrag(rawX,rawY);
            }
            @Override public boolean onCornerDragEnd(float rawX,float rawY,boolean commit){
                return finishCapsuleCornerDrag(rawX,rawY,commit,true);
            }
        });
        floatingHub.applyConfig(floatingHubConfig);
        floatingHub.setVisibility(View.GONE);
        scene.addView(floatingHub,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT));
        ribbon=new HyperRibbonModeController(scene,presentation,hyperSession,new HyperRibbonModeController.Host(){
            public void beginInteraction(){
                settlingRibbonPane=null;
                stopAnimation();
                for(AppWindow w:windows)w.cancelTouch();
            }
            public void syncWindows(){syncHyperSession();}
            public void tick(){hyperDividers.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);}
            public void preview(HyperRibbonSession.LayoutSnapshot snapshot){
                for(AppWindow w:windows){
                    StageLayout.Bounds b=snapshot.boundsOf(w.windowId);
                    if(b==null)continue;
                    w.x.snap(b.left);w.y.snap(b.top);w.width.snap(b.width());w.height.snap(b.height());
                }
                applyHyperFrame(snapshot);
            }
            public void setResizeOcclusion(boolean covered){
                // Only skip drawing under the opaque drag cards. Keep surfaces
                // attached and restore drawing before resize, cancellation or exit.
                for(AppWindow w:windows){
                    if(!covered||resizeVeil.covering(w.id))w.texture.setAlpha(covered?0f:1f);
                }
            }
            public void finishResize(String targetId,String fillId,boolean changed){
                settlingRibbonPane=targetId;
                if(changed){
                    // An exact snap draws synchronously in arrange(). Hand the active veil
                    // to the canvas request first, even when no spring needs to run.
                    liveReflow=true;
                    resizeHyperPanes(byWindowId(targetId),byWindowId(fillId));
                }
                arrange(true);
                if(changed){
                    enqueueDeferredWindows();
                    syncRailActivity();
                }
                focusCurrent();
            }
            public void settle(){
                if(hyperSession.snapsToMainWindow()&&!hyperSession.enlarged()&&scene!=null&&scene.getWidth()>0){
                    String snapped=hyperSession.snapToNearestMainWindow(scene.getWidth(),hyperViewportHeight(),
                            stageDensity(),presentation.workspaceFullscreen());
                    AppWindow focused=byWindowId(snapped);
                    if(focused!=null)focusHyperWindow(focused,false);
                }
                validateScrollPair();
                enqueueDeferredWindows();
                // A pane the user stopped on need not wait for the touch idle timeout.
                // Never advance a launch for a window that just passed through the viewport.
                for(AppWindow w:windows){
                    if(w.load!=null&&!w.removed&&!w.closing&&isHyperWindowOnScreen(w.windowId)
                            &&loads.expediteVisible(w.load)){
                        scheduleLoads();
                        break;
                    }
                }
                resizeHyperRebalancedWindows();
                arrange(true);
                focusCurrent();
                syncRailActivity();
            }
        });
        registerModeController(ribbon);
        hyperDividers=new HyperRibbonDividers(this,ribbon,this::tapHyperDivider,this::revealHyperPeek,
                this::pickApp,this::hyperImeTouch);
        hyperDividers.setVisibility(View.GONE);
        scene.addView(hyperDividers,new FrameLayout.LayoutParams(-1,-1));
        hyperQuickNav=new HyperQuickNavOverlay(this,main,worker,this::hyperQuickNavSource,this::revealHyperPeek,()->endHyperScrub(true),this::syncDisplayMirrors);
        scene.addView(hyperQuickNav,new FrameLayout.LayoutParams(-1,-1));
        floatingHub.setQuickNavHost(new WorkbenchFloatingHub.QuickNavHost(){
            public boolean canScrub(){
                return hyperMode()&&!ending&&!paused&&!switchingDefinition&&activeDialog==null
                        &&!hyperSession.enlarged()&&ribbon!=null&&HyperQuickNavMath.canScrub(ribbon.layout(false));
            }
            public boolean canFoldOverview(){
                return hyperMode()&&!ending&&!paused&&!switchingDefinition&&activeDialog==null
                        &&!hyperSession.enlarged()&&ribbon!=null&&HyperQuickNavMath.canFoldOverview(ribbon.layout(false));
            }
            public boolean onScrubStart(float anchorCenterX,float anchorTopY,float anchorBottomY,float startFingerX){
                if(!canScrub())return false;
                setFloatingControlsVisible(false);
                HyperRibbonSession.LayoutSnapshot snap=ribbon.layout(false);
                if(!ribbon.onScrubStart())return false;
                if(!hyperQuickNav.showScrub(snap,anchorCenterX,anchorTopY,anchorBottomY,startFingerX)){
                    ribbon.onScrubEnd(false);
                    return false;
                }
                return true;
            }
            public void onScrubMove(float localX,float rawY){
                HyperQuickNavMath.ScrubTrack track=hyperQuickNav.scrubTrack();
                if(track==null)return;
                float applied=ribbon.onScrubTo(track.scrollForFingerX(localX));
                hyperQuickNav.updateScrubScroll(applied);
            }
            public void onScrubEnd(boolean commit){
                endHyperScrub(commit);
            }
            public void onDoubleTap(){
                if(!canFoldOverview())return;
                setFloatingControlsVisible(false);
                if(hyperQuickNav.isOverviewOpen()){
                    hyperQuickNav.hide();
                    return;
                }
                for(AppWindow w:windows)w.cancelTouch();
                hyperQuickNav.showOverview(ribbon.layout(false),hyperSession.focusedWindowId());
            }
        });
        resizeVeil=new ResizeVeilOverlay(this);
        resizeVeil.setTranslationZ(dp(23));
        scene.addView(resizeVeil,new FrameLayout.LayoutParams(-1,-1));
        parallelWindowControls=new ParallelWindowControls(this,parallelTiles,new ParallelWindowControls.Actions(){
            public void menu(String cardId,View anchor){showParallelTileMenu(cardId,anchor);}
            public void dragStart(String cardId,float rawX,float rawY){beginParallelTileDrag(cardId,rawX,rawY);}
            public void dragMove(float rawX,float rawY){moveParallelTileDrag(rawX,rawY);}
            public void dragEnd(float rawX,float rawY,boolean commit){endParallelTileDrag(rawX,rawY,commit);}
        });
        scene.addView(parallelWindowControls,new FrameLayout.LayoutParams(-1,-1));
        canvasController=new OpenCanvasModeController(scene,openCanvas,new OpenCanvasModeController.Host(){
            public void syncWindows(){syncOpenCanvas();}
            public void syncRefreshRate(){syncHostRefreshRate(false);}
            public StageLayout.Bounds beginPeek(int slot,OpenCanvasLayout target){
                stopAnimation();
                for(AppWindow item:windows){
                    if(openCanvasSlot(item)<0)continue;
                    float x=(float)item.x.value,y=(float)item.y.value;
                    StageLayout.Bounds from=new StageLayout.Bounds(x,y,x+(float)item.width.value,y+(float)item.height.value);
                    item.peekPath=new OpenCanvasPeekGesture.Path(from,windowTarget(item,null,target));
                }
                int slotCount=Math.min(OpenCanvasSession.MAX_VISIBLE,target.slotCount());
                for(int i=0;i<OpenCanvasSession.MAX_VISIBLE;i++){
                    if(i<slotCount&&openCanvas.isSlotEmpty(i)){
                        StageLayout.Bounds from=Float.isFinite(openCanvasLefts[i])
                                ?new StageLayout.Bounds(openCanvasLefts[i],openCanvasTops[i],openCanvasRights[i],openCanvasBottoms[i])
                                :target.screenBounds(i);
                        openCanvasEmptyPeek[i]=new OpenCanvasPeekGesture.Path(from,target.screenBounds(i));
                    }else{
                        openCanvasEmptyPeek[i]=null;
                    }
                }
                return new StageLayout.Bounds(openCanvasLefts[slot],openCanvasTops[slot],
                        openCanvasRights[slot],openCanvasBottoms[slot]);
            }
            public void preview(float progress,float rate){
                for(AppWindow item:windows){
                    if(item.peekPath!=null&&openCanvasSlot(item)>=0)
                        item.peekPath.apply(item.x,item.y,item.width,item.height,progress,rate);
                }
                for(int i=0;i<OpenCanvasSession.MAX_VISIBLE;i++){
                    if(openCanvasEmptyPeek[i]!=null){
                        openCanvasEmptyPeek[i].apply(openCanvasEmptyX[i],openCanvasEmptyY[i],
                                openCanvasEmptyW[i],openCanvasEmptyH[i],progress,rate);
                    }
                }
                applyOpenCanvasFrame();
            }
            public void endPeek(){
                for(AppWindow item:windows)item.peekPath=null;
                java.util.Arrays.fill(openCanvasEmptyPeek,null);
            }
            public void focusSlot(int slot){focusOpenCanvasSlot(slot,true);}
            public void arrange(){StageActivity.this.arrange(true);}
            public void claimPinch(){
                cancelOpenCanvasPeek();
                if(openCanvasOverlay!=null)openCanvasOverlay.cancelInteractions();
                for(AppWindow w:windows)w.cancelTouch();
            }
            public void setOverview(boolean overview){setOpenCanvasOverview(overview);}
        });
        registerModeController(canvasController);
        openCanvasOverlay=new OpenCanvasOverlay(this,new OpenCanvasOverlay.Actions(){
            public void openWindowMenu(String cardId,View anchor){showOpenCanvasWindowMenu(cardId,anchor);}
            public void onEmptySlotTap(int slot){pickAppForOpenCanvasSlot(slot);}
            public void selectOverviewSlot(int slot){selectOpenCanvasOverviewSlot(slot);}
            public void closeSlot(String cardId){closeParallelCard(cardId);}
            public void exitOverview(){setOpenCanvasOverview(false);}
            public void openLayoutPicker(View anchor){showOpenCanvasLayoutPicker(anchor);}
            public void onDividerTap(int dividerIndex,View anchor){
                showOpenCanvasDividerMenu(dividerIndex,anchor);
            }
            public void onDividerDragStart(int dividerIndex){
                stopAnimation();
                for(AppWindow w:windows)w.cancelTouch();
                openCanvasDragBase=canvasController.layout();
                syncHostRefreshRate(false);
            }
            public void onDividerDragMove(int dividerIndex,float localCoord){
                if(openCanvasDragBase==null)return;
                openCanvasDragBase.resolveDividerDragInto(dividerIndex,localCoord,openCanvasDragOutcome);
                for(AppWindow item:windows){
                    int slot=openCanvasSlot(item);
                    if(slot<0||slot>=openCanvasDragOutcome.count)continue;
                    StageLayout.Bounds b=openCanvasMemberBounds(item,
                            openCanvasDragOutcome.left[slot],openCanvasDragOutcome.top[slot],
                            openCanvasDragOutcome.right[slot],openCanvasDragOutcome.bottom[slot]);
                    item.x.snap(b.left);item.y.snap(b.top);item.width.snap(b.width());item.height.snap(b.height());
                }
                for(int i=0;i<openCanvasDragOutcome.count&&i<OpenCanvasSession.MAX_VISIBLE;i++){
                    if(openCanvas.isSlotEmpty(i)){
                        float l=openCanvasDragOutcome.left[i],t=openCanvasDragOutcome.top[i];
                        openCanvasEmptyX[i].snap(l);openCanvasEmptyY[i].snap(t);
                        openCanvasEmptyW[i].snap(openCanvasDragOutcome.right[i]-l);
                        openCanvasEmptyH[i].snap(openCanvasDragOutcome.bottom[i]-t);
                    }
                }
                openCanvasOverlay.setDragFeedback(dividerIndex,openCanvasDragOutcome.dividerCoord,
                        openCanvasDragOutcome.hintText,openCanvasDragOutcome.highlighted());
                applyOpenCanvasFrame();
            }
            public void onDividerDragEnd(int dividerIndex,float localCoord,boolean commit){
                OpenCanvasLayout base=openCanvasDragBase;
                openCanvasDragBase=null;
                syncHostRefreshRate(false);
                if(!commit||base==null||base!=canvasController.layout()){arrange(true);return;}
                base.resolveDividerDragInto(dividerIndex,localCoord,openCanvasDragOutcome);
                switch(openCanvasDragOutcome.action){
                    case EXPAND_SLOT:
                        setOpenCanvasSlotExpanded(openCanvasDragOutcome.targetSlot,true);
                        break;
                    case SHRINK_SLOT:
                        setOpenCanvasSlotExpanded(openCanvasDragOutcome.targetSlot,false);
                        break;
                    case FOCUS_SLOT:
                        focusOpenCanvasSlot(openCanvasDragOutcome.targetSlot,true);
                        break;
                    case SET_PAIR_POSITION:
                        if(openCanvas.setDividerPosition(openCanvasDragOutcome.pairPosition)){
                            if(openCanvas.expandedCount()>0){
                                scrollLink.clear();
                                activateOpenCanvasFocus();
                                focusCurrent();
                            }
                            liveReflow=true;layoutDirty=true;relayout(true);
                        }else{
                            arrange(true);
                        }
                        break;
                    case NONE:
                    default:
                        arrange(true);
                        break;
                }
            }
            public void onGrabberDragStart(int slot){
                stopAnimation();
                for(AppWindow w:windows)w.cancelTouch();
                openCanvasDragBase=canvasController.layout();
                openCanvasGrabberSlot=slot;
                syncHostRefreshRate(false);
            }
            public void onGrabberDragMove(int slot,float rawX,float rawY){
                if(openCanvasDragBase==null||openCanvasGrabberSlot!=slot)return;
                scene.getLocationOnScreen(controlLocation);
                float lx=rawX-controlLocation[0],ly=rawY-controlLocation[1];
                StageLayout.Bounds orig=openCanvasDragBase.screenBounds(slot);
                float dragW=orig.width()*0.66f,dragH=orig.height()*0.66f;
                float fl=lx-dragW/2f,ft=ly-dp(14);
                StageLayout.Bounds floating=new StageLayout.Bounds(fl,ft,fl+dragW,ft+dragH);
                for(AppWindow item:windows){
                    if(openCanvasSlot(item)!=slot)continue;
                    StageLayout.Bounds b=openCanvasMemberBounds(item,floating);
                    item.x.snap(b.left);item.y.snap(b.top);item.width.snap(b.width());item.height.snap(b.height());
                }
                int target=openCanvasDragBase.slotAt(lx,ly);
                if(target==slot)target=-1;
                String hint=null;
                if(target>=0){
                    String targetCardId=openCanvas.cardAtSlot(target);
                    if(targetCardId==null){
                        hint="松手移至空位";
                    }else{
                        syncCardNames();
                        String targetName=cardNames.getOrDefault(targetCardId,targetCardId);
                        hint="松手与「"+targetName+"」交换位置";
                    }
                }
                openCanvasOverlay.setGrabberDropTarget(target,hint);
                applyOpenCanvasFrame();
            }
            public void onGrabberDragEnd(int slot,float rawX,float rawY,boolean commit){
                OpenCanvasLayout base=openCanvasDragBase;
                openCanvasDragBase=null;
                openCanvasGrabberSlot=-1;
                syncHostRefreshRate(false);
                if(commit&&base!=null){
                    scene.getLocationOnScreen(controlLocation);
                    int target=base.slotAt(rawX-controlLocation[0],rawY-controlLocation[1]);
                    if(target>=0&&target!=slot&&openCanvas.swapSlots(slot,target)){
                        relayoutOpenCanvasSwap();
                        return;
                    }
                }
                arrange(true);
            }
        });
        scene.addView(openCanvasOverlay,new FrameLayout.LayoutParams(-1,-1));
        externalDisplay=new StageExternalDisplay(this);
        board=new SpatialCanvasController(this,spatial,new SpatialCanvasController.Host(){
            @Override public void sync(){syncSpatialWindows();}
            @Override public void drawWindows(){if(spatialMode()&&!ending)drawSpatialWindows();}
            @Override public void updateActivity(boolean settled){
                if(!spatialMode()||ending||paused||switchingDefinition)return;
                if(settled){
                    AppWindow focus=byWindowId(spatial.focusedId());
                    if(focus!=null&&spatial.isVisible(focus.windowId)&&!spatial.preview())focusSpatial(focus);
                    enqueueDeferredWindows(true);
                    if(board.navigating())keyboard.release(service,session);
                    focusCurrent();
                    refreshDock();
                    saveState();
                }
                syncRailActivity();
            }
            @Override public void select(String id){
                AppWindow w=byWindowId(id);
                if(w!=null)StageActivity.this.select(w);
            }
            @Override public void showSettings(){showSpatialSettings();}
            @Override public boolean tiltBlocked(){
                if(resizing||dockDragging||screenOffPaused||externalStageActive()
                        ||(dockPopover!=null&&dockPopover.isShowing())
                        ||(transferController!=null&&transferController.isArmedOrActive())
                        ||WindowCompat.isImeVisible(localRoot.getRootWindowInsets()))return true;
                if(board.navigating()||spatial.preview())return false;
                // A tap may open a virtual display's keyboard. Give the existing 220 ms
                // IME probe time to arrive, then use only its cached result while typing.
                if(lastTouchUpAt!=0&&SystemClock.uptimeMillis()-lastTouchUpAt<350)return true;
                AppWindow focus=byWindowId(spatial.focusedId());
                return focus!=null&&focus.portraitImeVisible;
            }
            @Override public void windowMenu(String id){showSpatialWindowMenu(id);}
            @Override public void onMapBoundsChanged(){syncSystemGestureExclusion();positionPowerOverlay();}
        });
        scene.addView(board,new FrameLayout.LayoutParams(-1,-1));
        registerModeController(board);
        desktopController=new DesktopModeController(scene,desktop,new DesktopModeController.Host(){
            public void sync(){syncDesktopWindows();}
            public void select(String id){
                AppWindow w=byWindowId(id);
                if(desktopMode()&&w!=null&&!paused)StageActivity.this.select(w);
            }
            public void openShortcut(StageDock.Item item){
                if(!desktopMode()||ending||paused||switchingDefinition||!pinnedInDock(item.component))return;
                if(item.available)addApp(item.component);
                else notice("应用暂不可用");
            }
            public void taskMenu(String id,StageDock.Item shortcut,View anchor){
                if(!desktopMenuReady())return;
                AppWindow w=shortcut==null?byWindowId(id):null;
                DesktopSession.Window target=w==null?null:desktop.get(w.windowId);
                if(shortcut==null&&(dockCard(w)==null||target==null))return;
                String component=w==null?shortcut.component:w.component;
                boolean canOpenOnPhysical=w!=null&&PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)
                        &&w.display>0&&w.ready&&!w.removed&&!w.closing;
                boolean canPinToTaskbar=w==null||w.userId==0;
                List<DesktopTaskbarRightClick.TaskAction> spec=DesktopTaskbarRightClick.taskActions(
                        w!=null,shortcut!=null&&shortcut.available,
                        target!=null&&target.minimized,
                        target!=null&&target==desktop.front(),
                        target!=null&&target.maximized(),
                        target!=null&&desktop.pinned(target),
                        canOpenOnPhysical,canPinToTaskbar);
                List<DockPopover.Action> actions=new ArrayList<>(spec.size());
                for(DesktopTaskbarRightClick.TaskAction item:spec){
                    switch(item){
                        case OPEN_APP->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.APPS,item.label,false,
                                ()->openShortcut(shortcut)));
                        case RESTORE_WINDOW,BRING_TO_FRONT->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PC_DESKTOP,item.label,false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->StageActivity.this.select(win))));
                        case MINIMIZE->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.COLLAPSE,item.label,false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->{
                                    if(!deskWin.minimized){
                                        desktop.minimize(deskWin);
                                        commitDesktopChange(win.windowId,false);
                                    }
                                })));
                        case MAXIMIZE,RESTORE_SIZE->actions.add(new DockPopover.Action(
                                item==DesktopTaskbarRightClick.TaskAction.RESTORE_SIZE?WorkbenchIcon.Kind.RESET:WorkbenchIcon.Kind.FULLSCREEN,
                                item.label,false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->{
                                    if(!deskWin.minimized){
                                        desktop.toggleMax(deskWin);
                                        rememberDesktopRatio(win,deskWin);
                                        commitDesktopChange(win.windowId,true);
                                    }
                                })));
                        case PIN_TOP,UNPIN_TOP->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PIN,item.label,false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->{
                                    if(!deskWin.minimized){
                                        desktop.togglePin(deskWin);
                                        drawDesktopWindows();
                                        refreshDock();
                                    }
                                })));
                        case NEW_WINDOW->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PLUS,item.label,false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->newInstance(win))));
                        case OPEN_ON_PHYSICAL->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.PHYSICAL_SCREEN,
                                getString(R.string.dock_open_on_physical),false,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->openOnPhysicalDisplay(win))));
                        case TOGGLE_TASKBAR_PIN->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.CHECK,
                                desktopPinLabel(component),false,()->{
                                    if(desktopMenuReady())editDockPin(component);
                                }));
                        case CLOSE->actions.add(new DockPopover.Action(WorkbenchIcon.Kind.CLOSE,item.label,true,
                                ()->withDesktopTaskWindow(w.id,(win,deskWin)->remove(win))));
                    }
                }
                presentDockMenu(anchor,w==null?shortcut.name:w.name,w==null?shortcut.icon:w.badge.icon.getDrawable(),actions);
            }
            public void taskbarMenu(View anchor){showDesktopTaskbarMenu(anchor);}
            public void rememberRatio(DesktopSession.Window target){
                AppWindow w=byWindowId(target.id);
                if(w!=null&&desktop.get(target.id)==target)rememberDesktopRatio(w,target);
            }
            public void desktopMenu(DesktopSession.Window target,View anchor){
                AppWindow w=byWindowId(target.id);
                if(!desktopMode()||ending||paused||switchingDefinition||activeDialog!=null
                        ||w==null||w.removed||w.closing||target.minimized||desktop.get(target.id)!=target)return;
                if(desktop.front()!=target)StageActivity.this.select(w);
                DesktopWindowMenu.DpiControl dpiControl=null;
                if(externalStageActive()&&externalPresenter!=null&&w.preferenceKey!=null){
                    int liveDpi=w.externalEffectiveDpi>0?w.externalEffectiveDpi
                            :(w.requestedCanvas!=null?w.requestedCanvas.density
                                    :(w.canvasDensity>0?w.canvasDensity:stageDensityDpi()));
                    int customDpi=externalPresenter.appCustomDpi(w.packageName,w.userId);
                    ExternalDisplayPolicy.AppScalePreset preset=customDpi==0
                            ?externalPresenter.appScalePreset(w.packageName,w.userId)
                            :ExternalDisplayPolicy.AppScalePreset.AUTO;
                    dpiControl=new DesktopWindowMenu.DpiControl(liveDpi,customDpi,preset,
                            selectedPreset->{
                                if(externalStageActive()&&externalPresenter!=null){
                                    externalPresenter.applyAppScalePreset(w.name,w.packageName,w.userId,selectedPreset);
                                }
                            },
                            dpi->{
                                if(externalStageActive()&&externalPresenter!=null){
                                    externalPresenter.applyAppCustomDpi(w.name,w.packageName,w.userId,dpi);
                                }
                            });
                }
                desktopWindowMenu=DesktopWindowMenu.create(StageActivity.this,anchor,w.name,desktop,target,
                        ()->desktopMode()&&!ending&&!paused&&!switchingDefinition&&!w.removed&&!w.closing
                                &&!target.minimized&&desktop.get(target.id)==target&&byWindowId(target.id)==w,
                        w.preferenceKey!=null&&windowPreferences.desktopRatios.containsKey(w.preferenceKey),()->rememberDesktopRatio(w,target),
                        changed->{if(changed)commitDesktopChange(target.id,true);else drawDesktopWindows();},dpiControl);
                showWorkbenchDialog(desktopWindowMenu);
            }
            public void taskbarSelect(String id){
                if(!desktopMode()||ending||paused||switchingDefinition)return;
                AppWindow w=byWindowId(id);
                DesktopSession.Window target=desktop.get(id);
                if(w==null||target==null)return;
                if(!target.minimized&&target==desktop.front()){
                    desktop.minimize(target);
                    commitDesktopChange(id,false);
                }else{
                    StageActivity.this.select(w);
                }
            }
            public void preview(String id){
                if(!desktopMode()||ending)return;
                secureWindowBanner.hide();
                imeCompatBanner.hide();
                AppWindow w=byWindowId(id);
                if(w!=null){
                    positionDesktopWindow(w,desktop.get(id));
                    if(desktop.resizing(id)||desktopController.hasActiveVeil())syncResizeVeil();
                }
            }
            public void changed(String id,boolean sizeChanged){commitDesktopChange(id,sizeChanged);}
            public void close(String id){
                AppWindow w=byWindowId(id);
                if(desktopMode()&&w!=null&&!ending&&!paused&&!switchingDefinition)remove(w);
            }
            public void arrange(){showDesktopSettings();}
            public void add(){pickApp();}
            public void startMenu(){showDesktopStart();}
            public void workspaceMenu(){
                if(desktopMode()&&!ending&&!paused&&!switchingDefinition)windowMenu();
            }
            public void showDesktop(){toggleDesktopShowDesktop();}
            public void openSystemPanel(DesktopModeController.PanelRequest request){
                if(!desktopMode()||ending||paused||stopped||switchingDefinition){
                    desktopController.releasePanelFocus();
                    return;
                }
                IWorkbenchService remote=service;
                if(remote==null){desktopController.releasePanelFocus();notice("请先激活工作台");return;}
                keyboard.release(remote,session);
                focusGate.invalidate();
                worker.execute(()->{
                    if(!request.claim())return;
                    try{
                        if(remote.expandSystemPanel(request.panel==DesktopModeController.SystemPanel.QUICK_SETTINGS,session))return;
                    }catch(android.os.RemoteException|RuntimeException unavailable){
                        android.util.Log.w("WorkbenchScene","System panel request failed",unavailable);
                    }
                    main.post(()->{
                        if(!desktopController.onPanelFailure(request))return;
                        if(!desktopMode()||ending||paused||stopped||switchingDefinition)return;
                        focusCurrent();
                        notice("无法打开"+request.panel.label+"，请从屏幕顶部下拉或重新激活工作台");
                    });
                });
            }
            public void onTrayToggle(View anchor){toggleDesktopTrayPopup(anchor);}
            public void onTrayBluetooth(){openBluetoothSettings();}
            public void onTrayScreenshot(){triggerDesktopTrayScreenshot();}
            public void onTrayCustomize(){showDesktopAppearance();}
            public void onTrayCollapseChanged(boolean collapsed){syncDesktopTrayMonitors();}
            public void onTrayVisibilityChanged(boolean visible){syncDesktopTrayMonitors();}
        });
        registerModeController(desktopController);
        parallelEdgeGesture=new ParallelEdgeGesture(scene,()->setFloatingControlsVisible(true),this::previewParallelEdge);
        scene.setOnApplyWindowInsetsListener((v,insets)->{
            hostImeBottom=WindowCompat.isImeVisible(insets)?WindowCompat.imeInsets(insets).bottom:0;
            if(gestureBarHidden!=backdropHost.underGestureBar())syncSystemBars();
            positionRestore(insets);
            FrameLayout.LayoutParams margins=(FrameLayout.LayoutParams)v.getLayoutParams();
            parallelWindowControls.setTopCutout(insets.getDisplayCutout(),margins.leftMargin,margins.topMargin);
            if(oneStepMode())oneStepController.setHeaderCutout(externalStageActive()?null:insets.getDisplayCutout(),margins);
            return insets;
        });
        scene.setOnTouchListener((v,e)->{
            if(floatingControlsMode()||railHidden()||oneStepMode())return false;
            AppWindow fallback=null;
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
                float x=e.getX(),y=e.getY();
                if(horizontalRail()){
                    if(x<railLeft()||x>railRight()||!layout().inHorizontalRail(y,dp(12)))return false;
                }else if((style.railRight?x<scene.getWidth()-railWidth()-dp(20):x>railWidth()+dp(20))||y<railTop()||y>railBottom())return false;
                fallback=sideWindowAt(x,y);
            }
            return handleRailTouch(fallback,e);
        });
        scene.setOnDragListener((v,event)->handleDockDrag(event));
        // Display size settings can change dp chrome and usable content without
        // changing a single pixel of the scene's outer bounds.
        scene.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(StageReenterPolicy.sceneChanged(or-ol,ob-ot,lastSceneDensityDpi,r-l,b-t,chromeDensityDpi)
                    ||(started&&layoutDirty&&!fullscreenMotion.waitingForLayout())){
                if(!started&&draft!=null&&service!=null&&backdropHost.isSceneReady()){relayout();connect();}
                else if(started&&externalStageActive())externalPresenter.onSceneResized();
                else if(started&&deferSceneRelayout())layoutDirty=true;
                else relayout();
            }
        });
        backGesture=new StageBackGesture(this,scene,this::backFromGesture,()->{cancelCornerDrag();for(AppWindow w:windows)w.cancelTouch();},
                ()->ending||resizing||externalPicker||hubTouchSequence||(toolbar!=null&&toolbar.isHoldingOrDragging())||desktopController.gripPressed()||(spatialMode()&&board!=null&&board.holdingMap()),()->stylusGuard.active(SystemClock.uptimeMillis()),
                this::desktopMode,this::oneStepMode,event->{if(BuildConfig.DEBUG)getSharedPreferences("workspace",MODE_PRIVATE).edit().putString("last_back_event",event).apply();});
        BridgeState.add(bridgeListener);
        persistence.library(library->{
            if(ending||isFinishing()||isDestroyed())return;
            WorkspaceDefinition definition=library.current;
            savedWorkspaces=library.saved;
            scenes=library.scenes;
            portraitChoices=library.portraitChoices;
            displayProfiles=library.displayProfiles;
            imeWidthCompatOverrides=library.imeWidthCompat;
            try{draft=new WorkspaceDraft(definition);}catch(IllegalArgumentException error){configurationFailed(error.getMessage());return;}
            slots.bind(draft);lastQueuedDraft=definition;style=definition.style;initial=draft.targets();
            desktopController.setShortcutLayer(new DesktopShortcutLayer(this, library.desktopShortcuts,
                    this::showShortcutPicker, this::openDesktopShortcut, this::showWorkbenchDialog, this::notice,
                    this::showDesktopAppearance,this::desktopPinLabel,this::editDockPin));
            applyLoadedParallelLayouts(library.parallelLayouts);
            applyLoadedMenuPreferences(library.menuPreferences);
            applyWorkspaceBackground();
            relayout();connect();
        },this::configurationFailed);
        dockCatalog=new DockCatalog(this);
        dockPopover=new DockPopover(backdropHost.scene,()->{updateDockHold();updateSecureWindowBanner();syncDisplayMirrors();});
        railRadialMenu=new RailRadialMenu(backdropHost.scene,()->{applyFrame();updateDockHold();updateSecureWindowBanner();if(!railRadialMenu.isShowing())syncRailActivity();});
        dockFolders=new DockFolderEditor(this,()->draft.snapshot().options,this::updateOptions,
                this::showWorkbenchDialog,this::dockAppLabel,this::recentAppsForPicker);
        installDock(0);
        dockDragOverlay=new DockDragOverlay(this);
        scene.addView(dockDragOverlay,new FrameLayout.LayoutParams(-1,-1));
        oneStepController=new OneStepModeController(createOneStepHost());
        registerModeController(oneStepController);
        transferController=new TransferDragController(this,backdropHost.scene,createTransferSceneAdapter());
        transferController.setDeepPressConfig(deepPressDragConfig);
        transferController.setShelfListener(()->{if(oneStepController!=null)oneStepController.syncShelfCount();});
        refreshDock();
        cornerGrips=new StageCornerGrips(this,new CornerHost());
        scene.addView(cornerGrips,new FrameLayout.LayoutParams(-1,-1));
        splitDivider=new SplitDivider(this,new SplitDivider.Actions(){
            public void begin(WorkspaceCard card){
                liveReflow=false;
                splitCommitting=splitCommitting&&sameSplitPreview(card);
                splitPreview=card;
                for(AppWindow w:windows)w.cancelTouch();
                focusPicker();refreshDock();
            }
            public void preview(WorkspaceCard card,List<Float> weights){splitPreview=card.withSplit(weights,card.axis);arrange(false);}
            public void end(WorkspaceCard card,List<Float> weights,boolean commit){
                AppWindow w=primary();WorkspaceCard current=w==null?null:slots.card(w.id);
                if(commit&&current!=null&&current.id.equals(card.id)&&presentedSplit(current).weights.equals(card.weights)&&!weights.equals(card.weights)){
                    if(emphasis!=null&&emphasis.applies(current))emphasis=null;
                    slots.splitOptions(weights,card.axis);
                    splitCommitting=true;splitPreview=slots.card(w.id);
                    groupChanged();
                }else{
                    // A later canceled drag returns to the most recent saved split. It can
                    // still be using the last matched pixels while a static window catches up.
                    if(splitCommitting&&sameSplitPreview(current)){
                        splitPreview=current;
                        finishSplitPreview();
                    }else{
                        splitCommitting=false;splitPreview=null;
                    }
                    arrange(true);focusCurrent();
                }
                refreshDock();
            }
            public void releaseTap(){finishSplitPreview();}
            public void edit(WorkspaceCard card,int boundary,boolean horizontal,View anchor){splitWindowActions(card,boundary,horizontal,anchor);}
            public void swap(WorkspaceCard card,int boundary){swapSplitPair(card,boundary);}
            public void paneMenu(WorkspaceCard card,String windowId,View anchor){showSplitPaneMenu(card,windowId,anchor);}
            public String paneName(String windowId){
                AppWindow w=byWindowId(windowId);
                return w==null?"应用":w.name;
            }
        });
        scene.addView(splitDivider,new FrameLayout.LayoutParams(-1,-1));splitDivider.setVisibility(View.GONE);
        syncChromeDensity();
        touchGestures=new StageTouchGestures(getResources().getDisplayMetrics().density,touchSlop,ribbon,
                ()->hyperMode()&&!externalStageActive()&&!dockTouchSequence&&!dockDragging&&!hyperLift.active()
                        &&!hyperQuickNav.isActive()&&!resizing&&!fullscreenMotion.active()
                        &&(appPanel==null||!appPanel.isShowing())&&!transferController.isActiveOverlay(),
                ()->ending||paused||externalPicker||hubTouchSequence||dockPopover.isShowing()||railRadialMenu!=null&&railRadialMenu.isShowing()||activeDialog!=null&&activeDialog.isShowing()||stylusGuard.active(SystemClock.uptimeMillis()),
                ()->touchGesturesEnabled,
                ()->desktopMode()&&!desktop.moving()&&windowPreferences.enabled(Option.PC_FOUR_FINGER_BACK),
                ()->{for(AppWindow w:windows)w.cancelTouch();},
                command->{
            if(command==MultitouchGesture.NEXT)cycleWindow(false);
            else if(command==MultitouchGesture.PREVIOUS)cycleWindow(true);
            else if(command==MultitouchGesture.HOME)moveTaskToBack(true);
            else if(command==MultitouchGesture.BACK&&desktopMode()&&windowPreferences.enabled(Option.PC_FOUR_FINGER_BACK)){
                boolean externalIme=externalStageActive()&&localRoot!=null
                        &&WindowCompat.isImeVisible(localRoot.getRootWindowInsets(),localRoot);
                AppWindow target=inputTarget();
                boolean canBackWindow=target!=null&&!target.removed&&!target.closing&&target.ready&&!stageSurfaceBlocksInput(target)&&!railNeedsResume(target)&&service!=null;
                if(externalIme||canBackWindow){
                    if(scene!=null)scene.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                    sendBack();
                }
            }
        });
        packageEvents=new PackageEvents(this,this::packageChanged);StageValidation.attach(this);ParityValidation.attach(this);TabletValidation.attach(this);SplitValidation.attach(this);DockValidation.attach(this);WindowCloseValidation.attach(this);RailMergeValidation.attach(this);
    }
