package cn.paperfly.workbench;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import cn.paperfly.workbench.model.DeepPressDragConfig;
import cn.paperfly.workbench.model.TransferPayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Coordinates cross-window drag-and-drop across all workspace modes:
 * 1. Deep long-press universal grab (on-demand UiAutomation node extraction + live frame image crop)
 *    with hybrid hold-drag / release-for-selection-box flow.
 * 2. Native Android global drag-and-drop interception (VirtualDisplayDragCatcher).
 * 3. System Share Relay ("分享 → 传到工作台窗口") and Cross-Window Transfer Shelf.
 * Keeps the idle touch hot-path allocation-free and resolves target receivers asynchronously.
 */
final class TransferDragController implements VirtualDisplayDragCatcher.Listener, TransferRelayHub.Listener {
    private static final long SYNTHETIC_DROP_DELAY_MS = 45L;
    private static final long CAPTURE_TIMEOUT_MS = 6_000L;
    private static final long PRE_POPUP_PROBE_DELAY_MS = 280L;

    // Reuse already decoded previews. No extra disk reads on open, scroll or drag.
    private final android.util.LruCache<String, Bitmap> shelfPreviews =
            new android.util.LruCache<String, Bitmap>(1024 * 1024) {
                @Override protected int sizeOf(String uri, Bitmap image) { return image.getAllocationByteCount(); }
            };
    private final TransferShelf shelf = new TransferShelf();
    private final TransferImport cache;
    private final StageScene scene;
    private final TransferSceneAdapter adapter;
    private final VirtualDisplayDragCatcher catcher;
    private final TransferDragOverlay overlay;
    private final TransferActionMenu actionMenu;
    private final TransferTargetResolver resolver;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float density;
    private final float holdSlopPxSq;
    private final float grabDragSlopPxSq;

    private final TransferFingers fingers = new TransferFingers();
    private final int[] sceneOrigin = new int[2];
    private final TransferTouchSource<MotionEvent> touchSource = new TransferTouchSource<>(MotionEvent::recycle);
    private long sourceDownTime;
    private int sourcePointer, sourceDevice;
    private DeepPressDragConfig deepPressConfig = DeepPressDragConfig.DEFAULT;

    // Allocation-free deep-press probe state (lives on UI thread).
    private boolean holdTracking;
    private int holdGeneration;
    private int holdDisplayId = -1;
    private String holdWindowId;
    private String holdPackageName;
    private float holdStartSceneX;
    private float holdStartSceneY;
    private int holdCanvasX;
    private int holdCanvasY;
    private int holdCanvasRevision = -1;
    private long holdTargetUptimeMs;
    private Bitmap preGrabBitmap;
    private int preGrabToken;
    private boolean preGrabInFlight;
    private int adoptedPreGrabToken = -1;
    private int adoptedPreGrabGen = -1;
    private Runnable pendingGrabReadyTask;
    private Runnable retryProbeTask;

    private final Runnable deepPressProbe = () -> triggerDeepPressProbe(false);

    private TransferPolicy.State state = TransferPolicy.State.IDLE;
    private int armedDisplayId = -1;
    private String armedWindowId;
    private String armedMime;
    private boolean pendingShelf;
    private boolean pendingSystemShare;
    private boolean fromShelf;
    private boolean retained;
    private boolean approachedFromBelow;

    private ContentGrabPolicy.GrabResult activeGrab;
    private String grabSourcePackage;
    private String grabSourceWindowId;
    private TransferPayload grabbedImagePayload;
    private final TransferImagePreview<Bitmap> imagePreview = new TransferImagePreview<>();
    private boolean grabbedImageRetained;

    private TransferPayload activePayload;
    private Bitmap activePreview;
    private TransferPolicy.DropTarget pendingDropTarget;
    private float pendingDropX;
    private float pendingDropY;
    private int generation;
    private TransferDelivery delivery;
    private boolean deliveringToLauncher;
    private Runnable shelfListener;
    private boolean destroyed;

    TransferDragController(Activity hostActivity, StageScene scene, TransferSceneAdapter adapter) {
        this.cache = new TransferImport(hostActivity);
        this.scene = scene;
        this.adapter = adapter;
        this.density = hostActivity.getResources().getDisplayMetrics().density;
        float holdSlop = ContentGrabPolicy.HOLD_MOVE_SLOP_DP * density;
        this.holdSlopPxSq = holdSlop * holdSlop;
        float grabDragSlop = ContentGrabPolicy.DRAG_RELEASE_SLOP_DP * density;
        this.grabDragSlopPxSq = grabDragSlop * grabDragSlop;
        this.catcher = new VirtualDisplayDragCatcher(hostActivity, this, cache);
        this.overlay = new TransferDragOverlay(hostActivity, adapter, this::showShelf);
        this.overlay.setTranslationZ(110f * density);
        this.scene.addView(this.overlay, new android.widget.FrameLayout.LayoutParams(-1, -1));
        this.actionMenu = new TransferActionMenu(scene);
        this.resolver = new TransferTargetResolver(hostActivity);
        TransferRelayHub.attach(this);
    }

    /** Ultra-fast hot-path guard for StageActivity.dispatchTouchEvent. */
    boolean isArmedOrActive() {
        return state != TransferPolicy.State.IDLE;
    }

    boolean showsMenu() { return actionMenu.isShowing(); }

    /** Returns true while dragging or showing transfer UI (pauses side-card auto-sleep). */
    boolean isActiveOverlay() {
        return state == TransferPolicy.State.GRAB_READY
                || state == TransferPolicy.State.SELECTION_BOX
                || state == TransferPolicy.State.CAPTURING
                || state == TransferPolicy.State.DRAGGING
                || state == TransferPolicy.State.ACTION_MENU
                || state == TransferPolicy.State.DELIVERING;
    }

    void setDeepPressConfig(DeepPressDragConfig config) {
        DeepPressDragConfig next = config == null ? DeepPressDragConfig.DEFAULT : config;
        if (next.equals(deepPressConfig)) return;
        // Toggling text/image grab in the shelf must keep the current batch and
        // scroll position. A gesture change still invalidates the drag handles.
        if (!actionMenu.showingShelf() || next.twoFingerDrag != deepPressConfig.twoFingerDrag) cancel();
        deepPressConfig = next;
        actionMenu.setTwoFingerDrag(next.twoFingerDrag);
    }

    void setOneStepTheme(boolean enabled) {
        overlay.setOneStepTheme(enabled);
    }

    void setShelfListener(Runnable listener) {
        this.shelfListener = listener;
    }

    private void notifyShelfChanged() {
        if (shelfListener != null) shelfListener.run();
    }

    void syncCatchers(Map<Integer, String> displayToWindowId, Map<Integer, String> displayToPackage) {
        if (!destroyed) catcher.syncDisplays(displayToWindowId, displayToPackage);
    }

    // ---- Deep Long-Press Universal Grab Tracking (Zero-allocation hot path) ----

    void onWindowTouchDown(int displayId, String windowId, String packageName,
                           float sceneX, float sceneY, int canvasX, int canvasY, MotionEvent event,
                           boolean local, boolean scrollLinked, boolean preserveSingle) {
        touchSource.begin(deepPressConfig, local && deepPressConfig.twoFingerDrag
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER, scrollLinked, preserveSingle);
        if (destroyed || (!touchSource.probeEnabled() && !touchSource.pairRequired()) || state != TransferPolicy.State.IDLE
                || displayId <= 0 || windowId == null) {
            return;
        }
        cancelHoldTracking();
        holdTracking = true;
        holdGeneration++;
        holdDisplayId = displayId;
        holdWindowId = windowId;
        holdPackageName = packageName;
        holdStartSceneX = sceneX;
        holdStartSceneY = sceneY;
        holdCanvasX = canvasX;
        holdCanvasY = canvasY;
        holdCanvasRevision = adapter.windowCanvasRevision(windowId);
        if (touchSource.pairRequired()) {
            sourceDownTime = event.getDownTime();
            sourcePointer = event.getPointerId(0);
            sourceDevice = event.getDeviceId();
            return; // No inspection or timer for an ordinary one-finger long press.
        }
        scheduleProbe();
    }

    private void scheduleProbe() {
        holdTargetUptimeMs = SystemClock.uptimeMillis() + deepPressConfig.holdDurationMs;
        // Probe silently at ~280ms — after normal taps/scroll starts, yet strictly BEFORE apps' 400-500ms
        // long-press popup menus/bottom-sheets (e.g. Weibo "分享", Bilibili "关闭工作表") cover the finger!
        // Haptic feedback and touch takeover still strictly wait until holdTargetUptimeMs.
        long probeDelayMs = Math.min(PRE_POPUP_PROBE_DELAY_MS, Math.max(220L, deepPressConfig.holdDurationMs - 260L));
        main.postDelayed(deepPressProbe, probeDelayMs);
    }

    void onWindowTouchMove(float sceneX, float sceneY) {
        if (!holdTracking) return;
        float dx = sceneX - holdStartSceneX;
        float dy = sceneY - holdStartSceneY;
        if (dx * dx + dy * dy > holdSlopPxSq) {
            cancelHoldTracking();
        }
    }

    void onWindowTouchEnd() {
        if (holdTracking) cancelHoldTracking();
    }

    /**
     * The app keeps its real first DOWN so it can start an Android file drag. Defer just the
     * second DOWN until the pair commits, or replay it before the first ordinary pinch/scroll.
     */
    boolean dispatchFingers(MotionEvent ev, Predicate<MotionEvent> downstream) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (fingers.waiting() || fingers.dragging()) cancel();
            fingers.reset();
            touchSource.reset();
            onWindowTouchEnd();
            return false;
        }
        if (!fingers.active()) return action == MotionEvent.ACTION_POINTER_DOWN && joinFingers(ev);
        int first = ev.findPointerIndex(fingers.primaryId()), helper = ev.findPointerIndex(fingers.helperId());
        boolean pair = ev.getPointerCount() == 2 && first >= 0 && helper >= 0;
        boolean end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        boolean lifting = action == MotionEvent.ACTION_POINTER_UP;
        boolean canceled = action == MotionEvent.ACTION_CANCEL || (lifting && android.os.Build.VERSION.SDK_INT >= 33
                && (ev.getFlags() & MotionEvent.FLAG_CANCELED) != 0);
        float x = pair ? ev.getRawX(first) : 0f, y = pair ? ev.getRawY(first) : 0f;
        TransferFingers.Route route = fingers.route(end, canceled, pair, lifting, x, y,
                pair ? ev.getRawX(helper) : 0f, pair ? ev.getRawY(helper) : 0f, holdSlopPxSq);
        switch (route) {
            case REPLAY:
                onWindowTouchEnd();
                if (touchSource.replay(adapter.activeTouchDisplayId(), downstream)) return false;
                fingers.finish();
                cancel();
                break;
            case CANCEL:
                cancel();
                break;
            case MOVE:
            case DROP:
                dispatchDrag(route == TransferFingers.Route.DROP ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE,
                        x - sceneOrigin[0], y - sceneOrigin[1]);
                break;
            default:
                break;
        }
        return true;
    }

    private boolean joinFingers(MotionEvent ev) {
        if (ev.getPointerCount() != 2
                || ev.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
                || ev.getToolType(1) != MotionEvent.TOOL_TYPE_FINGER) return false;
        int helper = ev.getActionIndex(), first = 1 - helper;
        boolean menu = actionMenu.canDrag(ev, first);
        boolean nativeDrag = state == TransferPolicy.State.ARMED;
        if (!menu) {
            if (!touchSource.pairRequired() || sourceDevice != ev.getDeviceId() || sourceDownTime != ev.getDownTime()
                    || ev.getPointerId(first) != sourcePointer
                    || !(nativeDrag || (state == TransferPolicy.State.IDLE && holdTracking))) return false;
            int display = nativeDrag ? armedDisplayId : holdDisplayId;
            if (adapter.activeTouchDisplayId() != display) return false;
            RectF bounds = adapter.sourceWindowBounds(nativeDrag ? armedWindowId : holdWindowId);
            scene.getLocationOnScreen(sceneOrigin);
            if (bounds == null || !bounds.contains(ev.getRawX(helper) - sceneOrigin[0],
                    ev.getRawY(helper) - sceneOrigin[1])) return false;
        } else {
            scene.getLocationOnScreen(sceneOrigin);
        }
        fingers.join(ev.getPointerId(first), ev.getPointerId(helper), ev.getRawX(first), ev.getRawY(first),
                ev.getRawX(helper), ev.getRawY(helper));
        if (menu || nativeDrag) {
            fingers.claim();
            float x = ev.getRawX(first) - sceneOrigin[0], y = ev.getRawY(first) - sceneOrigin[1];
            if (menu) {
                actionMenu.startDrag(x, y);
                if (state != TransferPolicy.State.DRAGGING && state != TransferPolicy.State.CAPTURING) fingers.finish();
                else if (fromShelf) overlay.update(x, y, null);
            } else engageCrossWindowCapture(x, y);
        } else {
            touchSource.defer(holdWindowId, holdDisplayId, MotionEvent.obtainNoHistory(ev));
            if (touchSource.probeEnabled()) scheduleProbe();
        }
        return true;
    }

    private void cancelHoldTracking() {
        holdTracking = false;
        holdGeneration++;
        holdDisplayId = -1;
        holdWindowId = null;
        holdPackageName = null;
        holdCanvasRevision = -1;
        holdTargetUptimeMs = 0L;
        preGrabToken++;
        preGrabInFlight = false;
        main.removeCallbacks(deepPressProbe);
        if (pendingGrabReadyTask != null) {
            main.removeCallbacks(pendingGrabReadyTask);
            pendingGrabReadyTask = null;
        }
        if (retryProbeTask != null) {
            main.removeCallbacks(retryProbeTask);
            retryProbeTask = null;
        }
        if (preGrabBitmap != null) {
            if (!preGrabBitmap.isRecycled()) preGrabBitmap.recycle();
            preGrabBitmap = null;
        }
    }

    private void triggerDeepPressProbe(boolean isRetry) {
        if (destroyed || !holdTracking || !touchSource.probeEnabled() || state != TransferPolicy.State.IDLE) {
            cancelHoldTracking();
            return;
        }
        final int displayId = holdDisplayId;
        final String windowId = holdWindowId;
        final String pkg = holdPackageName;
        final float startX = holdStartSceneX;
        final float startY = holdStartSceneY;
        final int cx = holdCanvasX;
        final int cy = holdCanvasY;
        final int myHoldGen = holdGeneration;
        final int expectedCanvasRev = holdCanvasRevision;
        final long targetUptime = holdTargetUptimeMs;
        if (displayId <= 0 || windowId == null || adapter.activeTouchDisplayId() != displayId) {
            cancelHoldTracking();
            return;
        }
        int[] canvasSize = adapter.sourceCanvasSize(displayId);
        if (canvasSize == null || canvasSize.length < 2) {
            cancelHoldTracking();
            return;
        }
        final int cw = canvasSize[0];
        final int ch = canvasSize[1];

        // Probe asynchronously WITHOUT interrupting the source app touch yet.
        if (BuildConfig.DEBUG) {
            android.util.Log.i("WorkbenchTransfer", "DEEP_PRESS_PROBE" + (isRetry ? "_RETRY" : "")
                    + " display=" + displayId + " win=" + windowId
                    + " canvas=(" + cx + "," + cy + ") size=" + cw + "x" + ch);
        }
        adapter.inspectWindowContent(displayId, windowId, cx, cy, bundle -> {
            if (destroyed || !holdTracking || holdGeneration != myHoldGen
                    || state != TransferPolicy.State.IDLE || adapter.activeTouchDisplayId() != displayId) {
                return;
            }
            if (bundle == null || !bundle.getBoolean(LiveContentInspector.KEY_OK)) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.i("WorkbenchTransfer", "DEEP_PRESS_NO_RESULT bundle=" + (bundle != null)
                            + " blocked=" + (bundle != null && bundle.getBoolean(LiveContentInspector.KEY_BLOCKED))
                            + " reason=" + (bundle == null ? "null" : bundle.getString(LiveContentInspector.KEY_REASON, "")));
                }
                if (bundle != null && bundle.getBoolean(LiveContentInspector.KEY_BLOCKED)) {
                    cancelHoldTracking();
                }
                return;
            }
            ArrayList<Bundle> rawHits = getBundleList(bundle, LiveContentInspector.KEY_HIT_NODES);
            ArrayList<Bundle> rawContainer = getBundleList(bundle, LiveContentInspector.KEY_CONTAINER_NODES);
            ContentGrabPolicy.GrabResult grab = ContentGrabPolicy.extract(
                    LiveContentInspector.unpackNodes(rawHits),
                    LiveContentInspector.unpackNodes(rawContainer),
                    cw, ch, density);
            if (BuildConfig.DEBUG) {
                android.util.Log.i("WorkbenchTransfer", "DEEP_PRESS_EXTRACTED" + (isRetry ? "_RETRY" : "")
                        + " avoided=" + grab.avoided + " kind=" + grab.primaryKind
                        + " textLen=" + grab.primaryText.length() + " hasImage=" + grab.hasImage());
            }
            if (grab.avoided) {
                // Smart avoidance (voice button / video player / game): leave app untouched!
                cancelHoldTracking();
                return;
            }
            if (!grab.hasContent()) {
                // If the pre-popup probe saw nothing (e.g. WebView selection only appears after 450ms),
                // allow one retry probe closer to the hold threshold before giving up.
                if (!isRetry) {
                    long retryDelay = Math.max(120L, (targetUptime - 220L) - SystemClock.uptimeMillis());
                    if (SystemClock.uptimeMillis() + retryDelay < targetUptime + 120L) {
                        retryProbeTask = () -> {
                            retryProbeTask = null;
                            if (holdTracking && holdGeneration == myHoldGen) triggerDeepPressProbe(true);
                        };
                        main.postDelayed(retryProbeTask, retryDelay);
                        return;
                    }
                }
                cancelHoldTracking();
                return;
            }
            // If this pre-popup frame has an image region, snapshot it cleanly in RAM NOW before any
            // 400-500ms app popup/dim sheet covers it; recycled automatically if user releases early,
            // or seamlessly handed off if still in flight when holdTargetUptimeMs arrives.
            if (grab.hasImage()) {
                ContentGrabPolicy.RectInt r = grab.imageBounds;
                final int captureToken = ++preGrabToken;
                preGrabInFlight = true;
                adapter.captureWindowImageRect(windowId, r.left, r.top, r.right, r.bottom, bmp -> {
                    if (destroyed) {
                        if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                        return;
                    }
                    if (state == TransferPolicy.State.IDLE && holdTracking && holdGeneration == myHoldGen
                            && preGrabToken == captureToken) {
                        preGrabInFlight = false;
                        if (preGrabBitmap != null && !preGrabBitmap.isRecycled()) preGrabBitmap.recycle();
                        preGrabBitmap = bmp;
                        return;
                    }
                    if (state != TransferPolicy.State.IDLE && adoptedPreGrabToken == captureToken
                            && generation == adoptedPreGrabGen) {
                        adoptedPreGrabToken = -1;
                        adoptedPreGrabGen = -1;
                        preGrabInFlight = false;
                        if (bmp == null || bmp.isRecycled()) {
                            failImageCapture(generation, "未能截取该图片区域");
                            return;
                        }
                        encodeCapturedBitmapLocked(bmp, generation, grabSourceWindowId, grabSourcePackage);
                        return;
                    }
                    if (bmp != null && !bmp.isRecycled()) bmp.recycle();
                });
            }
            Runnable commitGrab = () -> {
                if (destroyed || !holdTracking || holdGeneration != myHoldGen
                        || state != TransferPolicy.State.IDLE
                        || adapter.activeTouchDisplayId() != displayId) {
                    return;
                }
                // Re-verify window liveness, canvas revision, and non-secure status right before takeover
                // so a pre-captured frame can never be surfaced after navigating into a FLAG_SECURE screen.
                adapter.verifyWindowClearForGrab(windowId, displayId, expectedCanvasRev, clear -> {
                    if (destroyed || !holdTracking || holdGeneration != myHoldGen
                            || state != TransferPolicy.State.IDLE
                            || adapter.activeTouchDisplayId() != displayId) {
                        return;
                    }
                    if (!clear) {
                        cancelHoldTracking();
                        return;
                    }
                    enterGrabReady(displayId, windowId, pkg, startX, startY, grab);
                });
            };
            long remainingMs = targetUptime - SystemClock.uptimeMillis();
            if (remainingMs <= 0L) {
                commitGrab.run();
            } else {
                // Enforce the full user-configured hold duration before vibrating and taking over touch.
                pendingGrabReadyTask = () -> {
                    pendingGrabReadyTask = null;
                    commitGrab.run();
                };
                main.postDelayed(pendingGrabReadyTask, remainingMs);
            }
        });
    }

    @SuppressWarnings("deprecation")
    private static ArrayList<Bundle> getBundleList(Bundle bundle, String key) {
        return bundle.getParcelableArrayList(key);
    }

    private void enterGrabReady(int displayId, String windowId, String pkg,
                                float startX, float startY, ContentGrabPolicy.GrabResult grab) {
        fingers.claim();
        touchSource.clearDeferred();
        Bitmap preCaptured = preGrabBitmap;
        preGrabBitmap = null; // Ownership transfers into this grab session.
        boolean adoptInFlight = preCaptured == null && preGrabInFlight && grab.hasImage();
        int adoptToken = adoptInFlight ? preGrabToken : -1;
        if (!adoptInFlight) {
            preGrabToken++;
            preGrabInFlight = false;
        }
        holdTracking = false;
        holdGeneration++;
        holdCanvasRevision = -1;
        main.removeCallbacks(deepPressProbe);
        if (pendingGrabReadyTask != null) {
            main.removeCallbacks(pendingGrabReadyTask);
            pendingGrabReadyTask = null;
        }
        if (retryProbeTask != null) {
            main.removeCallbacks(retryProbeTask);
            retryProbeTask = null;
        }
        generation++;
        adoptedPreGrabToken = adoptToken;
        adoptedPreGrabGen = adoptInFlight ? generation : -1;
        state = TransferPolicy.State.GRAB_READY;
        armedDisplayId = displayId;
        armedWindowId = windowId;
        activeGrab = grab;
        grabSourcePackage = pkg;
        grabSourceWindowId = windowId;
        holdStartSceneX = startX;
        holdStartSceneY = startY;
        pendingDropTarget = null;
        pendingShelf = false;
        pendingSystemShare = false;
        if (grab.hasImage()) imagePreview.begin(generation);
        grabbedImageRetained = false;

        scene.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        adapter.cancelSourceTouch(windowId, displayId);

        RectF highlight = grab.primaryBounds == null ? null : adapter.mapCanvasRectToScene(
                windowId, grab.primaryBounds.left, grab.primaryBounds.top,
                grab.primaryBounds.right, grab.primaryBounds.bottom);

        if (grab.primaryKind == ContentGrabPolicy.PrimaryKind.TEXT) {
            activePayload = makeTextPayload(grab.primaryText, pkg, windowId);
            activePreview = null;
            overlay.showGrabHighlight(highlight, startX, startY, activePayload.summary);
        } else {
            activePayload = null;
            activePreview = null;
            overlay.showGrabHighlight(highlight, startX, startY, "正在准备图片…");
        }

        // The preview and all subsequent actions must refer to this one frame.
        if (!grab.hasImage()) {
            if (preCaptured != null && !preCaptured.isRecycled()) preCaptured.recycle();
        } else if (preCaptured != null && !preCaptured.isRecycled()) {
            encodeCapturedBitmapLocked(preCaptured, generation, grabSourceWindowId, grabSourcePackage);
        } else if (!adoptInFlight) {
            captureGrabbedImage();
        }
    }

    private void scheduleImageCaptureTimeout(int expectedGen) {
        main.postDelayed(() -> {
            if (destroyed || generation != expectedGen || state != TransferPolicy.State.CAPTURING) return;
            resetToIdle();
            adapter.showNotice("截取图片超时，请重试");
        }, CAPTURE_TIMEOUT_MS);
    }

    private void enterImageCapturing(String title, float x, float y, boolean showShelfTarget) {
        if (grabbedImagePayload != null) return;
        if (!imagePreview.pending()) {
            resetToIdle();
            adapter.showNotice("图片未保存，请重新长按");
            return;
        }
        activePayload = null;
        activePreview = imagePreview.thumbnail();
        state = TransferPolicy.State.CAPTURING;
        if (showShelfTarget) overlay.showShelfTarget(shelf.size());
        overlay.show(x, y, title, 0, activePreview);
        scheduleImageCaptureTimeout(generation);
    }

    private void captureGrabbedImage() {
        ContentGrabPolicy.GrabResult grab = activeGrab;
        if (grabSourceWindowId == null) {
            failImageCapture(generation, "未能截取该图片区域");
            return;
        }
        final int myGen = generation;
        final String winId = grabSourceWindowId;
        final String pkg = grabSourcePackage;
        ContentGrabPolicy.RectInt r = grab.imageBounds;
        adapter.captureWindowImageRect(winId, r.left, r.top, r.right, r.bottom, bitmap -> {
            if (destroyed || generation != myGen) {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                return;
            }
            if (bitmap == null || bitmap.isRecycled()) {
                failImageCapture(myGen, "未能截取该图片区域");
                return;
            }
            encodeCapturedBitmapLocked(bitmap, myGen, winId, pkg);
        });
    }

    private void failImageCapture(int myGen, String message) {
        if (destroyed || generation != myGen || !imagePreview.finish(myGen, false)) return;
        activePreview = null;
        if (state == TransferPolicy.State.CAPTURING) {
            resetToIdle();
            adapter.showNotice(message + "，请重新长按");
        } else if (state == TransferPolicy.State.GRAB_READY
                && activeGrab.primaryKind == ContentGrabPolicy.PrimaryKind.IMAGE) {
            overlay.updateContent("图片未保存，请重新长按", 0, null);
        }
    }

    private void encodeCapturedBitmapLocked(Bitmap bitmap, int myGen, String winId, String pkg) {
        String name = adapter.windowLabel(winId);
        String fileName = (name == null || name.isEmpty() ? "抓取图片" : name + "_图片") + ".png";
        cache.captureBitmap(bitmap, fileName, pkg, winId, preview -> {
            if (destroyed || generation != myGen || activeGrab == null) return;
            if (!imagePreview.publish(myGen, preview)) return;
            if ((state == TransferPolicy.State.GRAB_READY
                    && activeGrab.primaryKind == ContentGrabPolicy.PrimaryKind.IMAGE)
                    || (state == TransferPolicy.State.CAPTURING && !pendingShelf
                    && pendingDropTarget == null && !pendingSystemShare)) {
                activePreview = preview;
                overlay.updateContent("", 1, preview);
            }
        }, (payload, thumb) -> {
            if (destroyed || generation != myGen || !imagePreview.finish(myGen, true)) {
                cache.discard(payload.uris);
                // An outgoing animation can still reference the preview.
                return;
            }
            grabbedImagePayload = payload;

            // If primary grab was image (or user already dragged/dropped waiting for capture), deliver!
            if (activeGrab != null && activeGrab.primaryKind == ContentGrabPolicy.PrimaryKind.IMAGE
                    && activePayload == null) {
                activePayload = payload;
                activePreview = thumb;
            }
            if (state == TransferPolicy.State.CAPTURING) {
                activePayload = payload;
                activePreview = thumb;
                if (pendingShelf) {
                    deposit();
                    return;
                }
                if (pendingSystemShare) {
                    pendingSystemShare = false;
                    grabbedImageRetained = true;
                    retained = true;
                    resetToIdle();
                    adapter.openSystemChooser(payload);
                    return;
                }
                if (pendingDropTarget != null) {
                    TransferPolicy.DropTarget target = pendingDropTarget;
                    float dx = pendingDropX;
                    float dy = pendingDropY;
                    pendingDropTarget = null;
                    openActionMenuForDrop(dx, dy, target, payload, thumb);
                    return;
                }
                state = TransferPolicy.State.DRAGGING;
            }
            if (activePayload == payload && imagePreview.needsSummary(state)) {
                overlay.updateContent(payload.summary, 1, null);
            }
        }, error -> failImageCapture(myGen, error));
    }

    /**
     * Intercepts physical screen touches when a native drag is ARMED, deep-press is GRAB_READY,
     * or actively CAPTURING/DRAGGING across windows.
     */
    boolean onDispatchTouchEvent(MotionEvent ev, float sceneX, float sceneY) {
        if (delivery != null && ev.getActionMasked() == MotionEvent.ACTION_DOWN) cancel();
        if (state == TransferPolicy.State.IDLE || state == TransferPolicy.State.SELECTION_BOX
                || state == TransferPolicy.State.DELIVERING) {
            return false;
        }
        if (state == TransferPolicy.State.ACTION_MENU) {
            // While TargetResolver runs asynchronously (~15ms before menu is visible), absorb stray taps.
            return !actionMenu.isShowing();
        }
        return dispatchDrag(ev.getActionMasked(), sceneX, sceneY);
    }

    private boolean dispatchDrag(int action, float x, float y) {
        if (state == TransferPolicy.State.ARMED && touchSource.pairRequired()) {
            // With no second finger, the app retains its own native drag, including the UP.
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) resetToIdle();
            return false;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            cancel();
            return action != MotionEvent.ACTION_DOWN;
        }
        boolean toShelf = !fromShelf && overlay.hitsShelf(x, y, scene.getWidth());

        // Hybrid Deep-Press GRAB_READY: drag away -> immediate cross-window drag; lift in place -> Selection Box!
        if (state == TransferPolicy.State.GRAB_READY) {
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = x - holdStartSceneX;
                float dy = y - holdStartSceneY;
                if (dx * dx + dy * dy >= grabDragSlopPxSq) {
                    overlay.clearGrabHighlight();
                    overlay.showShelfTarget(shelf.size());
                    if (activePayload != null) {
                        state = TransferPolicy.State.DRAGGING;
                    } else if (grabbedImagePayload != null) {
                        activePayload = grabbedImagePayload;
                        activePreview = imagePreview.thumbnail();
                        state = TransferPolicy.State.DRAGGING;
                        overlay.updateContent(activePayload.summary, 1, activePreview);
                    } else {
                        enterImageCapturing("正在准备图片…", x, y, true);
                        if (state != TransferPolicy.State.CAPTURING) return true;
                    }
                    TransferPolicy.DropTarget hit = toShelf ? null : adapter.hitTest(x, y, armedWindowId);
                    overlay.update(x, y, hit);
                    adapter.onHover(hit, x, y);
                }
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                openSelectionBox(holdStartSceneX, holdStartSceneY);
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                cancel();
                return true;
            }
            return true;
        }

        if (state == TransferPolicy.State.ARMED) {
            if (action == MotionEvent.ACTION_MOVE) {
                RectF srcBounds = adapter.sourceWindowBounds(armedWindowId);
                float slopPx = TransferPolicy.EXIT_SLOP_DP * density;
                // Keep native reordering intact. When a full-height source reaches the edge,
                // require a deliberate approach from below before taking over inside it.
                if (y > 60f * density) approachedFromBelow = true;
                boolean exited = srcBounds != null && TransferPolicy.hasExitedSourceBounds(
                        x, y, srcBounds.left, srcBounds.top, srcBounds.right, srcBounds.bottom, slopPx);
                if (exited || (toShelf && approachedFromBelow)
                        || (y >= 0 && y < overlay.headerBottom() && adapter.hitTest(x, y, armedWindowId) != null)) {
                    engageCrossWindowCapture(x, y);
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                // User dropped inside the source app itself; let app internal drag finish normally.
                resetToIdle();
            }
            return false;
        }

        // CAPTURING or DRAGGING: host owns the physical drag gesture now.
        if (action == MotionEvent.ACTION_MOVE) {
            TransferPolicy.DropTarget hit = toShelf ? null : adapter.hitTest(x, y, armedWindowId);
            overlay.update(x, y, hit);
            adapter.onHover(hit, x, y);
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            adapter.onDragEnded();
            if (toShelf) {
                overlay.update(x, y, null);
                if (activePayload != null) deposit();
                else {
                    pendingShelf = true;
                    overlay.updateContent("正在准备暂存…", 0, activePreview);
                }
                return true;
            }
            TransferPolicy.DropTarget hit = adapter.hitTest(x, y, armedWindowId);
            if (hit == null) {
                resetToIdle(TransferDragOverlay.End.CANCEL);
                return true;
            }
            overlay.update(x, y, hit);
            if (state == TransferPolicy.State.DRAGGING && activePayload != null) {
                openActionMenuForDrop(x, y, hit, activePayload, activePreview);
            } else {
                // Capture still copying/encoding on background I/O thread; wait for completion.
                pendingDropTarget = hit;
                pendingDropX = x;
                pendingDropY = y;
                overlay.updateContent("正在准备发送…", 0, activePreview);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            cancel();
            return true;
        }
        return true;
    }

    private void openSelectionBox(float anchorX, float anchorY) {
        ContentGrabPolicy.GrabResult grab = activeGrab;
        if (grab == null || !grab.hasContent()) {
            resetToIdle();
            return;
        }
        overlay.hide();
        state = TransferPolicy.State.SELECTION_BOX;
        List<TransferPolicy.DropTarget> targets = adapter.collectTargets(grabSourceWindowId);
        // Also collect off-screen/paused/lazy targets via picker collection, filtering out source window.
        List<TransferPolicy.DropTarget> allTargets = adapter.collectTargets(null);
        List<TransferPolicy.DropTarget> filtered = new ArrayList<>(allTargets.size());
        for (TransferPolicy.DropTarget t : allTargets) {
            if (t != null && (grabSourceWindowId == null || !grabSourceWindowId.equals(t.windowId))) {
                filtered.add(t);
            }
        }
        if (filtered.isEmpty()) filtered = targets;

        String srcLabel = adapter.windowLabel(grabSourceWindowId);
        Drawable srcIcon = grabSourcePackage == null ? null : adapter.iconForTarget(
                new TransferPolicy.DropTarget(-1, TransferPolicy.DropTarget.Kind.LIVE_WINDOW,
                        grabSourceWindowId, grabSourcePackage, 0, armedDisplayId, srcLabel, 0, 0, 0, 0));

        actionMenu.showSelectionBox(anchorX, anchorY, srcLabel, srcIcon, grab, imagePreview,
                filtered, adapter::iconForTarget, resolver::loadAppIconAsync, new TransferActionMenu.SelectionActions() {
                    @Override public void onStartDrag(boolean imageSelected, String selectedText, float sx, float sy) {
                        actionMenu.dismiss(false);
                        if (imageSelected) {
                            if (grabbedImagePayload != null) {
                                activePayload = grabbedImagePayload;
                                activePreview = imagePreview.thumbnail();
                                state = TransferPolicy.State.DRAGGING;
                                overlay.showShelfTarget(shelf.size());
                                overlay.show(sx, sy, activePayload.summary, 1, activePreview);
                            } else {
                                enterImageCapturing("正在截取图片…", sx, sy, true);
                            }
                        } else {
                            TransferPayload payload = makeTextPayload(selectedText, grabSourcePackage, grabSourceWindowId);
                            if (payload == null) { resetToIdle(); return; }
                            activePayload = payload;
                            activePreview = null;
                            state = TransferPolicy.State.DRAGGING;
                            overlay.showShelfTarget(shelf.size());
                            overlay.show(sx, sy, payload.summary, 1, null);
                        }
                    }

                    @Override public void onPickTarget(boolean imageSelected, String selectedText, TransferPolicy.DropTarget target) {
                        actionMenu.dismiss(false);
                        if (imageSelected) {
                            if (grabbedImagePayload != null) {
                                activePayload = grabbedImagePayload;
                                activePreview = imagePreview.thumbnail();
                                openActionMenuForDrop(target.centerX(), target.centerY(), target, activePayload, activePreview);
                            } else {
                                pendingDropTarget = target;
                                pendingDropX = target.centerX();
                                pendingDropY = target.centerY();
                                enterImageCapturing("正在准备图片…", target.centerX(), target.centerY(), false);
                            }
                        } else {
                            TransferPayload payload = makeTextPayload(selectedText, grabSourcePackage, grabSourceWindowId);
                            if (payload == null) { resetToIdle(); return; }
                            activePayload = payload;
                            activePreview = null;
                            openActionMenuForDrop(target.centerX(), target.centerY(), target, payload, null);
                        }
                    }

                    @Override public void onCopyText(String selectedText) {
                        resetToIdle();
                        if (selectedText != null && !selectedText.isEmpty()) {
                            adapter.copyTextToClipboard(selectedText, adapter::showNotice);
                        }
                    }

                    @Override public void onStash(boolean imageSelected, String selectedText) {
                        if (imageSelected) {
                            if (grabbedImagePayload != null) {
                                activePayload = grabbedImagePayload;
                                deposit();
                            } else {
                                pendingShelf = true;
                                enterImageCapturing("正在准备暂存…", anchorX, anchorY, false);
                            }
                        } else {
                            TransferPayload payload = makeTextPayload(selectedText, grabSourcePackage, grabSourceWindowId);
                            if (payload == null) { resetToIdle(); return; }
                            activePayload = payload;
                            deposit();
                        }
                    }

                    @Override public void onSystemShare(boolean imageSelected, String selectedText) {
                        if (imageSelected) {
                            if (grabbedImagePayload != null) {
                                TransferPayload payload = grabbedImagePayload;
                                activePayload = payload;
                                grabbedImageRetained = true;
                                retained = true;
                                resetToIdle();
                                adapter.openSystemChooser(payload);
                            } else {
                                pendingSystemShare = true;
                                enterImageCapturing("正在准备分享…", anchorX, anchorY, false);
                            }
                        } else {
                            TransferPayload payload = makeTextPayload(selectedText, grabSourcePackage, grabSourceWindowId);
                            resetToIdle();
                            if (payload != null) adapter.openSystemChooser(payload);
                        }
                    }

                    @Override public void onDismiss() {
                        resetToIdle();
                    }
                });
    }

    private static TransferPayload makeTextPayload(String text, String sourcePkg, String sourceWinId) {
        if (text == null || text.trim().isEmpty()) return null;
        String clean = text.trim();
        if (clean.length() > TransferPayload.MAX_TEXT_LENGTH) {
            clean = clean.substring(0, TransferPayload.MAX_TEXT_LENGTH);
        }
        return new TransferPayload(
                UUID.randomUUID().toString(),
                TransferPayload.Kind.TEXT,
                "text/plain",
                clean,
                null,
                TransferPolicy.summarize(TransferPayload.Kind.TEXT, clean, 0, null),
                sourcePkg,
                sourceWinId);
    }

    private void engageCrossWindowCapture(float x, float y) {
        int displayId = armedDisplayId;
        int[] canvas = adapter.sourceCanvasSize(displayId);
        if (displayId <= 0 || canvas == null || canvas.length < 2) {
            resetToIdle();
            return;
        }
        // A pair confirms the transfer inside the source. It only needs the small target.
        if (!catcher.prepareForCapture(displayId, armedWindowId, fingers.dragging())) {
            resetToIdle();
            return;
        }
        int myGen = ++generation;
        state = TransferPolicy.State.CAPTURING;
        pendingDropTarget = null;
        String initialSummary = friendlyArmedSummary(armedMime);
        overlay.show(x, y, initialSummary, 0, null);
        overlay.showShelfTarget(shelf.size());
        overlay.update(x, y, adapter.hitTest(x, y, armedWindowId));

        // Relayout can take more than one frame. Recheck geometry only, never repeat a drop.
        int width = canvas[0], height = canvas[1];
        long started = SystemClock.uptimeMillis();
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (destroyed || generation != myGen || state != TransferPolicy.State.CAPTURING) return;
                switch (catcher.capturePoint(displayId, armedWindowId, width, height, canvas,
                        SystemClock.uptimeMillis() - started)) {
                    case WAIT_FOR_LAYOUT:
                        main.postDelayed(this, SYNTHETIC_DROP_DELAY_MS);
                        break;
                    case READY:
                        adapter.completeSyntheticDropOnSource(armedWindowId, displayId, canvas[0], canvas[1]);
                        break;
                    case CANCEL:
                        resetToIdle();
                        break;
                }
            }
        }, SYNTHETIC_DROP_DELAY_MS);

        main.postDelayed(() -> {
            if (destroyed || generation != myGen || state != TransferPolicy.State.CAPTURING) return;
            catcher.shrink(displayId);
            resetToIdle();
            adapter.showNotice("未能捕获拖出内容，可改用「分享 → 传到工作台窗口」");
        }, CAPTURE_TIMEOUT_MS);
    }

    @Override public boolean onNativeDragStarted(int displayId, String windowId, String packageName,
                                                 String primaryMime, String label) {
        if (destroyed || state != TransferPolicy.State.IDLE) return false;
        // Android WMS broadcasts ACTION_DRAG_STARTED to catchers on ALL displays.
        // Only arm on the exact display currently holding the user's active finger touch!
        int activeTouchDisplay = adapter.activeTouchDisplayId();
        if (displayId != activeTouchDisplay || displayId <= 0) return false;
        // Native drag takes precedence over deep-press probe for this touch sequence.
        TransferTouchSource.NativeDrag route = touchSource.nativeDrag(windowId, displayId);
        if (route == TransferTouchSource.NativeDrag.IGNORE) return false;
        float x = holdStartSceneX, y = holdStartSceneY;
        cancelHoldTracking();
        state = TransferPolicy.State.ARMED;
        armedDisplayId = displayId;
        armedWindowId = windowId;
        armedMime = primaryMime;
        if (route == TransferTouchSource.NativeDrag.CAPTURE) {
            fingers.claim();
            touchSource.clearDeferred();
            engageCrossWindowCapture(x, y);
        } else if (route == TransferTouchSource.NativeDrag.SINGLE) overlay.showShelfTarget(shelf.size());
        return true;
    }

    @Override public void onPayloadCaptured(int displayId, TransferPayload payload, Bitmap preview) {
        if (destroyed || displayId != armedDisplayId || state != TransferPolicy.State.CAPTURING) {
            cache.discard(payload.uris);
            return;
        }
        activePayload = payload;
        activePreview = preview;
        if (pendingShelf) {
            deposit();
            return;
        }
        if (pendingDropTarget != null) {
            TransferPolicy.DropTarget target = pendingDropTarget;
            float dx = pendingDropX;
            float dy = pendingDropY;
            pendingDropTarget = null;
            openActionMenuForDrop(dx, dy, target, payload, preview);
            return;
        }
        state = TransferPolicy.State.DRAGGING;
        overlay.updateContent(payload.summary, payload.itemCount(), preview);
    }

    @Override public void onCaptureFailed(int displayId, String reason) {
        if (destroyed || displayId != armedDisplayId) return;
        if (state == TransferPolicy.State.CAPTURING || state == TransferPolicy.State.DRAGGING) {
            resetToIdle();
            if (reason != null && !reason.isEmpty()) adapter.showNotice(reason);
        }
    }

    @Override public void onNativeDragEnded(int displayId, boolean hadDrop) {
        if (destroyed || displayId != armedDisplayId) return;
        if (state == TransferPolicy.State.ARMED) {
            resetToIdle();
        } else if (state == TransferPolicy.State.CAPTURING && !hadDrop && activePayload == null) {
            resetToIdle();
            adapter.showNotice("源应用未提供跨窗数据，可改用「分享 → 传到工作台窗口」");
        }
    }

    @Override public TransferImport cache() { return cache; }

    @Override public void onRelayedPayload(TransferPayload payload, Bitmap preview) {
        if (destroyed || payload == null || payload.isEmpty()) return;
        cancel();
        pickTarget(payload, preview);
    }

    private void pickTarget(TransferPayload payload, Bitmap preview) {
        List<TransferPolicy.DropTarget> targets = adapter.collectTargets(null);
        if (fromShelf && targets.isEmpty()) {
            adapter.showNotice("当前没有可用窗口，请在暂存架选择系统分享");
            showShelf();
            return;
        }
        state = TransferPolicy.State.ACTION_MENU;
        activePayload = payload;
        activePreview = preview;
        actionMenu.showTargetPicker(targets, adapter::iconForTarget, payload, preview, target -> {
            openActionMenuForDrop(target.centerX(), target.centerY(), target, payload, preview);
        }, fromShelf ? null : this::deposit, this::resetToIdle);
    }

    private void deposit() {
        retained = shelf.deposit(activePayload, TransferFileProvider::storedType,
                TransferFileProvider::storedName, SystemClock.elapsedRealtime());
        if (retained && activePayload == grabbedImagePayload) {
            grabbedImageRetained = true;
        }
        Bitmap preview = activePayload == grabbedImagePayload ? imagePreview.thumbnail() : activePreview;
        if (retained && preview != null && !preview.isRecycled() && activePayload.uris.size() == 1) {
            shelfPreviews.put(activePayload.uris.get(0), preview);
        }
        notifyShelfChanged();
        if (!retained) {
            adapter.showNotice("暂存架最多存放 " + OneStepTrayState.MAX_STASH + " 项，请先移除部分素材");
        }
        resetToIdle(retained ? TransferDragOverlay.End.SHELF : TransferDragOverlay.End.CANCEL);
    }

    int shelfCount() { return shelf.size(); }

    void showShelf() {
        if (destroyed) return;
        cancel();
        state = TransferPolicy.State.ACTION_MENU;
        actionMenu.showShelf(shelf, new TransferShelfPanel.Actions() {
            @Override public boolean contentGrabEnabled() { return deepPressConfig.enabled; }
            @Override public void setContentGrabEnabled(boolean enabled) { adapter.setContentGrabEnabled(enabled); }
            @Override public Bitmap preview(String uri) { return shelfPreviews.get(uri); }
            @Override public void send(String id, View dragOrigin, boolean system) {
                TransferPayload payload;
                try {
                    payload = shelf.export(id);
                } catch (IllegalArgumentException tooLarge) {
                    adapter.showNotice(tooLarge.getMessage());
                    return;
                }
                if (payload == null) return;
                if (system) {
                    cancel();
                    adapter.openSystemChooser(payload);
                    return;
                }
                fromShelf = true;
                if (dragOrigin == null) {
                    pickTarget(payload, null);
                    return;
                }
                int[] pos = new int[2];
                dragOrigin.getLocationOnScreen(pos);
                float x = pos[0] + dragOrigin.getWidth() * 0.5f;
                float y = pos[1] + dragOrigin.getHeight() * 0.5f;
                scene.getLocationOnScreen(pos);
                actionMenu.dismiss(false);
                state = TransferPolicy.State.DRAGGING;
                activePayload = payload;
                overlay.show(x - pos[0], y - pos[1], payload.summary, payload.itemCount(), null);
                if (payload.kind == TransferPayload.Kind.IMAGE && !payload.uris.isEmpty()) {
                    cache.shelfPreview(payload.uris.get(0), bitmap -> {
                        if (destroyed || activePayload != payload || state != TransferPolicy.State.DRAGGING) return;
                        activePreview = bitmap;
                        overlay.updateContent(payload.summary, payload.itemCount(), bitmap);
                    });
                }
            }

            @Override public void remove(String id) {
                String uri = shelf.remove(id);
                if (uri != null) {
                    shelfPreviews.remove(uri);
                    cache.discard(java.util.Collections.singletonList(uri));
                }
                notifyShelfChanged();
            }

            @Override public void clear() {
                shelfPreviews.evictAll();
                cache.discard(shelf.clear());
                notifyShelfChanged();
            }
            @Override public void dismiss() { cancel(); }
        });
    }

    void endSession() {
        cancel();
        shelfPreviews.evictAll();
        shelf.clear();
        notifyShelfChanged();
        cache.clear();
    }

    private void openActionMenuForDrop(float x, float y, TransferPolicy.DropTarget target,
                                       TransferPayload payload, Bitmap preview) {
        overlay.finish(TransferDragOverlay.End.TARGET, 0);
        state = TransferPolicy.State.ACTION_MENU;
        activePayload = payload;
        activePreview = preview;
        final int myGen = ++generation;
        final Drawable cachedIcon = adapter.iconForTarget(target);
        // Resolve exported receivers & icons off the UI thread so ACTION_UP never stalls touch/frame rendering.
        resolver.resolveAsync(target.packageName, payload, resolved -> {
            if (destroyed || generation != myGen || state != TransferPolicy.State.ACTION_MENU) return;
            Drawable finalTargetIcon = cachedIcon != null ? cachedIcon : resolved.targetIcon;
            List<TransferPolicy.ActionOption> options = TransferPolicy.buildMenuOptions(payload, target, resolved.receivers);
            actionMenu.showActionMenu(x, y, target, finalTargetIcon, payload, preview, options, resolved.icons,
                    option -> executeOption(target, option, payload),
                    this::resetToIdle);
        });
    }

    private void executeOption(TransferPolicy.DropTarget target,
                               TransferPolicy.ActionOption option,
                               TransferPayload payload) {
        // Once handed to Android, the recipient can open the stream asynchronously.
        // Keep the copy until explicit removal or session teardown.
        if (option.kind == TransferPolicy.ActionOption.Kind.SYSTEM_CHOOSER) {
            retained = true;
            if (payload == grabbedImagePayload) grabbedImageRetained = true;
            resetToIdle();
            adapter.openSystemChooser(payload);
            return;
        }
        if (target.kind == TransferPolicy.DropTarget.Kind.DOCK_APP) {
            TransferPolicy.DropTarget window = adapter.openLauncherTarget(target);
            if (!target.acceptsWindow(window)) {
                resetToIdle();
                adapter.showNotice("无法打开 " + target.label);
                return;
            }
            target = window;
            deliveringToLauncher = true;
        }
        TransferDelivery request = new TransferDelivery(target);
        delivery = request;
        state = TransferPolicy.State.DELIVERING;
        adapter.prepareTarget(request, () -> {
            if (delivery != request || !request.active()) return;
            if (option.kind == TransferPolicy.ActionOption.Kind.PASTE_TEXT) {
                String textToPaste = option.overrideText != null ? option.overrideText : payload.text;
                adapter.pasteTextToTarget(request, textToPaste, msg -> finish(request, msg));
            } else {
                retained = true;
                if (payload == grabbedImagePayload) grabbedImageRetained = true;
                adapter.dispatchShareToTarget(request, option, payload, msg -> finish(request, msg));
            }
        }, error -> finish(request, error));
    }

    private void finish(TransferDelivery request, String message) {
        if (delivery != request || !request.close()) return;
        delivery = null;
        adapter.cancelPreparation(request);
        resetToIdle();
        if (!destroyed && message != null && !message.isEmpty()) adapter.showNotice(message);
    }

    void onWindowRemoved(int instance, String windowId) {
        if (touchSource.owns(windowId)) {
            cancel();
            return;
        }
        if (windowId != null && windowId.equals(holdWindowId)) cancelHoldTracking();
        if (state == TransferPolicy.State.ACTION_MENU || state == TransferPolicy.State.SELECTION_BOX
                // A full One Step rail may release the old primary after the receiver opens.
                // Once delivery owns the captured payload only the receiver must remain live.
                || (!deliveringToLauncher && windowId != null
                    && (windowId.equals(armedWindowId) || windowId.equals(grabSourceWindowId)))
                || (delivery != null && delivery.target.instance == instance)
                || (pendingDropTarget != null && pendingDropTarget.instance == instance)) cancel();
    }

    void onSelection(int instance) {
        if (delivery != null && delivery.target.instance != instance) cancel();
    }

    boolean handleBack() {
        if (state == TransferPolicy.State.IDLE && !fingers.waiting()) return false;
        cancel();
        return true;
    }

    void cancel() {
        touchSource.cancel(adapter);
        if (state == TransferPolicy.State.ARMED && touchSource.pairRequired()) adapter.cancelSourceTouch(armedWindowId, armedDisplayId);
        cancelHoldTracking();
        if (delivery != null) {
            delivery.close();
            adapter.cancelPreparation(delivery);
            delivery = null;
        }
        actionMenu.dismiss(false);
        catcher.shrinkAll();
        resetToIdle();
    }

    private static String friendlyArmedSummary(String mime) {
        if (mime == null) return "跨窗拖放";
        String lower = mime.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("image/")) return "图片内容";
        if (lower.startsWith("video/")) return "视频内容";
        if (lower.startsWith("text/")) return "文字内容";
        return "跨窗文件";
    }

    private void resetToIdle() {
        resetToIdle(null);
    }

    private void resetToIdle(TransferDragOverlay.End visual) {
        if (fingers.active()) fingers.finish();
        touchSource.clearDeferred();
        cancelHoldTracking();
        // Always bump generation so any in-flight image crop, resolveAsync, or timeout callback expires cleanly.
        generation++;
        adoptedPreGrabToken = -1;
        adoptedPreGrabGen = -1;
        if (state == TransferPolicy.State.ARMED && fingers.active()) {
            adapter.cancelSourceTouch(armedWindowId, armedDisplayId);
        }
        if (state == TransferPolicy.State.CAPTURING && activeGrab == null) {
            catcher.shrink(armedDisplayId);
            adapter.cancelSourceTouch(armedWindowId, armedDisplayId);
        }
        adapter.onDragEnded();
        state = TransferPolicy.State.IDLE;
        armedDisplayId = -1;
        armedWindowId = null;
        armedMime = null;
        if (activePayload != null && activePayload != grabbedImagePayload && !fromShelf && !retained) {
            cache.discard(activePayload.uris);
        }
        if (grabbedImagePayload != null && !grabbedImageRetained) {
            cache.discard(grabbedImagePayload.uris);
        }
        deliveringToLauncher = false;
        fromShelf = retained = pendingShelf = pendingSystemShare = approachedFromBelow = false;
        grabbedImageRetained = false;
        shelf.deselect();
        activeGrab = null;
        grabSourcePackage = null;
        grabSourceWindowId = null;
        grabbedImagePayload = null;
        imagePreview.clear();
        activePayload = null;
        activePreview = null;
        pendingDropTarget = null;
        if (visual == null) overlay.hide();
        else overlay.finish(visual, shelf.size());
    }

    void destroy() {
        destroyed = true;
        TransferRelayHub.detach(this);
        endSession();
        catcher.destroy();
    }
}
