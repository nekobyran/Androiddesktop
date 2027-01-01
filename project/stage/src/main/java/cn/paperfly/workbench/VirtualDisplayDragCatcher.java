package cn.paperfly.workbench;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import cn.paperfly.workbench.model.TransferPayload;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Listens for global drag starts on active VirtualDisplays. Only the source of a
 * confirmed cross-window drag temporarily accepts drops.
 */
final class VirtualDisplayDragCatcher {
    private static final String TAG = "WorkbenchTransfer";
    private static final long LAYOUT_WAIT_MS = 180L;

    interface Listener {
        boolean onNativeDragStarted(int displayId, String windowId, String packageName,
                                    String primaryMime, String label);
        void onPayloadCaptured(int displayId, TransferPayload payload, Bitmap preview);
        void onCaptureFailed(int displayId, String reason);
        void onNativeDragEnded(int displayId, boolean hadDrop);
    }

    enum Placement { READY, WAIT_FOR_LAYOUT, CANCEL }

    // Even a 2x2 touchable overlay can mark taps anywhere in the app as partially obscured.
    // A transparent View alone is insufficient. Make the idle window itself transparent
    // and non-touchable while keeping its input channel for ACTION_DRAG_STARTED.
    // Android 11 still counts its frame, so keep that wholly above the display.
    enum Mode {
        IDLE(2, false), POINT(2, true), FULL(WindowManager.LayoutParams.MATCH_PARENT, true);

        final int size;
        final float alpha;
        final int y;
        private static final int IDLE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

        Mode(int size, boolean capturing) {
            this.size = size;
            alpha = capturing ? 1f : 0f;
            y = capturing ? 0 : -size;
        }

        int flagsFor(int current) {
            return this == IDLE ? current | IDLE_FLAGS : current & ~IDLE_FLAGS;
        }

        void apply(WindowManager.LayoutParams lp) {
            lp.width = lp.height = size;
            lp.alpha = alpha;
            lp.y = y;
            lp.flags = flagsFor(lp.flags);
        }

        Placement placement(int[] location, int w, int h, int canvasWidth, int canvasHeight,
                            long elapsedMs) {
            if (this == IDLE) return Placement.CANCEL;
            if (resolveCenter(location, w, h, canvasWidth, canvasHeight)) return Placement.READY;
            return elapsedMs < LAYOUT_WAIT_MS ? Placement.WAIT_FOR_LAYOUT : Placement.CANCEL;
        }

        // A layout request may still be pending when the drop callback runs.
        // Never release the drag at the old off-screen position or on the source app.
        boolean resolveCenter(int[] location, int w, int h, int canvasWidth, int canvasHeight) {
            if (this == IDLE) return false;
            if (this == POINT && (w != size || h != size)) return false;
            if (this == FULL && (w <= POINT.size || h <= POINT.size)) return false;
            int x = location[0] + w / 2, y = location[1] + h / 2;
            if (x < 0 || x >= canvasWidth || y < 0 || y >= canvasHeight) return false;
            location[0] = x;
            location[1] = y;
            return true;
        }
    }

    private static final class Entry {
        final int displayId;
        final String windowId;
        final String packageName;
        final WindowManager wm;
        final View view;
        final WindowManager.LayoutParams lp;
        Mode mode = Mode.IDLE;
        boolean droppedInSession;
        int captureGeneration;

        Entry(int displayId, String windowId, String packageName,
              WindowManager wm, View view, WindowManager.LayoutParams lp) {
            this.displayId = displayId;
            this.windowId = windowId;
            this.packageName = packageName;
            this.wm = wm;
            this.view = view;
            this.lp = lp;
        }
    }

    private final Activity hostActivity;
    private final Listener listener;
    private final TransferImport cache;
    private final Map<Integer, Entry> entries = new HashMap<>();
    private boolean destroyed;

    VirtualDisplayDragCatcher(Activity hostActivity, Listener listener, TransferImport cache) {
        this.cache = cache;
        this.hostActivity = hostActivity;
        this.listener = listener;
    }

    static boolean canUseOverlayCatcher(Context context) {
        return context != null && Settings.canDrawOverlays(context);
    }

    /** Synchronizes catchers to match currently active, non-paused live displays. */
    void syncDisplays(Map<Integer, String> displayToWindowId, Map<Integer, String> displayToPackage) {
        if (destroyed) return;
        if (!canUseOverlayCatcher(hostActivity)) {
            detachAll();
            return;
        }
        Set<Integer> stale = new HashSet<>(entries.keySet());
        stale.removeAll(displayToWindowId.keySet());
        for (int displayId : stale) detach(displayId);

        DisplayManager dm = hostActivity.getSystemService(DisplayManager.class);
        if (dm == null) return;
        for (Map.Entry<Integer, String> pair : displayToWindowId.entrySet()) {
            int displayId = pair.getKey();
            String windowId = pair.getValue();
            String pkg = displayToPackage.get(displayId);
            Entry existing = entries.get(displayId);
            if (existing != null) {
                if (existing.windowId.equals(windowId) && java.util.Objects.equals(existing.packageName, pkg)) continue;
                detach(displayId);
            }
            Display display = dm.getDisplay(displayId);
            if (display == null) continue;
            attach(display, windowId, pkg);
        }
    }

    boolean isAttached(int displayId) {
        return entries.containsKey(displayId);
    }

    /** Use the actual location, including RTL gravity and display insets. */
    Placement capturePoint(int displayId, String windowId, int width, int height, int[] out,
                           long elapsedMs) {
        Entry entry = entries.get(displayId);
        if (destroyed || entry == null || !entry.windowId.equals(windowId)
                || !entry.view.isShown()) return Placement.CANCEL;
        entry.view.getLocationOnScreen(out);
        return entry.mode.placement(out, entry.view.getWidth(), entry.view.getHeight(), width, height, elapsedMs);
    }

    boolean prepareForCapture(int displayId, String windowId, boolean paired) {
        Entry entry = entries.get(displayId);
        return !destroyed && entry != null && entry.windowId.equals(windowId)
                && setMode(entry, paired ? Mode.POINT : Mode.FULL);
    }

    private boolean setMode(Entry entry, Mode mode) {
        if (entry.mode == mode) return true;
        try {
            mode.apply(entry.lp);
            entry.wm.updateViewLayout(entry.view, entry.lp);
            entry.mode = mode;
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "Catcher update failed display=" + entry.displayId + ": " + error.getClass().getSimpleName());
            detach(entry.displayId);
            return false;
        }
    }

    void shrink(int displayId) {
        Entry entry = entries.get(displayId);
        if (entry != null) setMode(entry, Mode.IDLE);
    }

    void shrinkAll() {
        for (Entry entry : new ArrayList<>(entries.values())) {
            entry.captureGeneration++;
            shrink(entry.displayId);
        }
    }

    void detach(int displayId) {
        Entry entry = entries.remove(displayId);
        if (entry == null) return;
        try {
            entry.wm.removeViewImmediate(entry.view);
        } catch (Throwable ignored) {}
    }

    void detachAll() {
        for (int displayId : new ArrayList<>(entries.keySet())) detach(displayId);
    }

    void destroy() {
        destroyed = true;
        detachAll();
    }

    private void attach(Display display, String windowId, String packageName) {
        int displayId = display.getDisplayId();
        try {
            Context displayCtx = hostActivity.createDisplayContext(display);
            int type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            Context winCtx = Build.VERSION.SDK_INT >= 30
                    ? displayCtx.createWindowContext(type, null)
                    : displayCtx;
            WindowManager wm = winCtx.getSystemService(WindowManager.class);
            if (wm == null) return;
            View catcher = new View(winCtx);
            // WMS WindowState.isPotentialDragTarget() skips windows that never drew a frame.
            catcher.setBackgroundColor(0x01000000);
            catcher.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            Mode.IDLE.apply(lp);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setTitle("WorkbenchDragCatcher:" + displayId);
            Entry entry = new Entry(displayId, windowId, packageName, wm, catcher, lp);
            catcher.setOnDragListener((v, event) -> onDrag(entry, event));
            wm.addView(catcher, lp);
            entries.put(displayId, entry);
        } catch (Throwable error) {
            Log.w(TAG, "attach catcher skipped display=" + displayId + ": " + error.getClass().getSimpleName());
        }
    }

    private boolean onDrag(Entry entry, DragEvent event) {
        if (destroyed) return false;
        int action = event.getAction();
        if (action != DragEvent.ACTION_DRAG_STARTED && action != DragEvent.ACTION_DROP
                && action != DragEvent.ACTION_DRAG_ENDED) return true;
        if (entries.get(entry.displayId) != entry) return false;
        if (action == DragEvent.ACTION_DRAG_STARTED) {
            entry.captureGeneration++;
            entry.droppedInSession = false;
            ClipDescription desc = event.getClipDescription();
            String primaryMime = firstMime(desc);
            String label = desc != null && desc.getLabel() != null ? desc.getLabel().toString() : "";
            if (BuildConfig.DEBUG) Log.i(TAG, "DRAG_STARTED display=" + entry.displayId + " win=" + entry.windowId + " mime=" + primaryMime);
            return listener.onNativeDragStarted(entry.displayId, entry.windowId, entry.packageName, primaryMime, label);
        }
        if (action == DragEvent.ACTION_DROP) {
            if (entry.mode == Mode.IDLE) return false;
            entry.droppedInSession = true;
            if (BuildConfig.DEBUG) Log.i(TAG, "ACTION_DROP display=" + entry.displayId + " x=" + event.getX() + " y=" + event.getY());
            DragAndDropPermissions perms = null;
            try {
                perms = hostActivity.requestDragAndDropPermissions(event);
            } catch (Throwable error) {
                Log.w(TAG, "requestDragAndDropPermissions failed: " + error.getClass().getSimpleName());
            }
            ClipData clip = event.getClipData();
            String primaryMime = firstMime(event.getClipDescription());
            shrink(entry.displayId);
            captureClipAsync(entry, clip, primaryMime, perms);
            return true;
        }
        if (action == DragEvent.ACTION_DRAG_ENDED) {
            shrink(entry.displayId);
            boolean hadDrop = entry.droppedInSession;
            entry.droppedInSession = false;
            if (BuildConfig.DEBUG) Log.i(TAG, "DRAG_ENDED display=" + entry.displayId + " hadDrop=" + hadDrop + " result=" + event.getResult());
            listener.onNativeDragEnded(entry.displayId, hadDrop);
            return true;
        }
        return true;
    }

    private void captureClipAsync(Entry entry, ClipData clip, String primaryMime, DragAndDropPermissions perms) {
        if (clip == null || clip.getItemCount() == 0) {
            if (perms != null) {
                try { perms.release(); } catch (Throwable ignored) {}
            }
            listener.onCaptureFailed(entry.displayId, "拖拽内容为空");
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        StringBuilder textBuilder = new StringBuilder();
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            if (item == null) continue;
            if (item.getUri() != null && uris.size() <= TransferPayload.MAX_URIS) {
                uris.add(item.getUri());
            }
            CharSequence seq = item.getText();
            if (seq != null && seq.length() > 0 && textBuilder.length() <= TransferPayload.MAX_TEXT_LENGTH) {
                if (textBuilder.length() > 0) textBuilder.append('\n');
                int room = TransferPayload.MAX_TEXT_LENGTH + 1 - textBuilder.length();
                textBuilder.append(seq, 0, Math.min(room, seq.length()));
            }
        }
        String text = textBuilder.length() == 0 ? null : textBuilder.toString();
        int generation = entry.captureGeneration;
        String srcPkg = entry.packageName;
        String srcWinId = entry.windowId;
        int displayId = entry.displayId;
        cache.capture(uris, primaryMime, text, srcPkg, srcWinId, () -> {
            if (perms != null) {
                try { perms.release(); } catch (RuntimeException ignored) {}
            }
        }, (payload, preview) -> {
            if (!current(entry, generation, srcWinId, srcPkg)) {
                cache.discard(payload.uris);
                return;
            }
            listener.onPayloadCaptured(displayId, payload, preview);
        }, error -> {
            if (current(entry, generation, srcWinId, srcPkg)) listener.onCaptureFailed(displayId, error);
        });
    }

    private boolean current(Entry entry, int generation, String windowId, String pkg) {
        return !destroyed && entries.get(entry.displayId) == entry && generation == entry.captureGeneration
                && windowId.equals(entry.windowId) && pkg.equals(entry.packageName);
    }

    private static String firstMime(ClipDescription desc) {
        if (desc == null || desc.getMimeTypeCount() == 0) return "*/*";
        String first = desc.getMimeType(0);
        return first == null || first.isEmpty() ? "*/*" : first;
    }
}
