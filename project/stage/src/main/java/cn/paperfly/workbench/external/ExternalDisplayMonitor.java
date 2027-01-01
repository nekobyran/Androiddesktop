package cn.paperfly.workbench.external;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Lightweight, zero-polling monitor for connected external presentation displays.
 * Strictly excludes OpenWorkbench's own app VirtualDisplays.
 */
public final class ExternalDisplayMonitor implements AutoCloseable {
    public interface Listener {
        void onExternalDisplaysChanged(List<ExternalDisplayPolicy.DisplayInfo> displays);
    }

    private final DisplayManager displayManager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Supplier<Set<Integer>> ownedDisplaysSupplier;
    private final Listener listener;
    private final Runnable defaultDisplayChanged;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { refresh(); }
        @Override public void onDisplayRemoved(int displayId) {
            if (closed) return;
            // A quick replug can already have the same ID and metrics by the time we query.
            // Deliver the actual disconnection first, even if refresh() would see no change.
            for (ExternalDisplayPolicy.DisplayInfo info : current) {
                if (info.displayId != displayId) continue;
                List<ExternalDisplayPolicy.DisplayInfo> remaining = new ArrayList<>(current);
                remaining.remove(info);
                current = Collections.unmodifiableList(remaining);
                if (listener != null) listener.onExternalDisplaysChanged(current);
                break;
            }
            refresh();
        }
        @Override public void onDisplayChanged(int displayId) {
            if (!closed && displayId == Display.DEFAULT_DISPLAY) defaultDisplayChanged.run();
            refresh();
        }
    };

    private List<ExternalDisplayPolicy.DisplayInfo> current = Collections.emptyList();
    private boolean registered, closed;

    public ExternalDisplayMonitor(Context context, Supplier<Set<Integer>> ownedDisplaysSupplier,
                                  Listener listener, Runnable defaultDisplayChanged) {
        this.displayManager = context.getSystemService(DisplayManager.class);
        this.ownedDisplaysSupplier = ownedDisplaysSupplier;
        this.listener = listener;
        this.defaultDisplayChanged = defaultDisplayChanged;
    }

    public void start() {
        if (closed || registered || displayManager == null) return;
        displayManager.registerDisplayListener(displayListener, main);
        registered = true;
        refresh();
    }

    public List<ExternalDisplayPolicy.DisplayInfo> displays() {
        return current;
    }

    public Display findDisplay(int displayId) {
        if (displayManager == null || displayId <= ExternalDisplayPolicy.DEFAULT_DISPLAY_ID) return null;
        Display display = displayManager.getDisplay(displayId);
        if (display == null) return null;
        return toInfo(display, ownedDisplayIds()) != null ? display : null;
    }

    public void refresh() {
        if (closed || displayManager == null) return;
        Set<Integer> owned = ownedDisplayIds();
        Display[] raw = displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        List<ExternalDisplayPolicy.DisplayInfo> found = new ArrayList<>();
        if (raw != null) {
            for (Display display : raw) {
                ExternalDisplayPolicy.DisplayInfo info = toInfo(display, owned);
                if (info != null) found.add(info);
            }
        }
        List<ExternalDisplayPolicy.DisplayInfo> next = Collections.unmodifiableList(found);
        if (next.equals(current)) return;
        current = next;
        if (listener != null) listener.onExternalDisplaysChanged(current);
    }

    private Set<Integer> ownedDisplayIds() {
        Set<Integer> ids = ownedDisplaysSupplier == null ? null : ownedDisplaysSupplier.get();
        return ids == null ? Collections.emptySet() : ids;
    }

    private static ExternalDisplayPolicy.DisplayInfo toInfo(Display display, Set<Integer> owned) {
        return read(display, owned, false);
    }

    /** Only use independent physical evidence. A pre-existing override is not evidence. */
    public static ExternalCanvasPlan canvasPlan(Display display, int correctedWidth, int correctedHeight) {
        ExternalDisplayPolicy.DisplayInfo signal = read(display, Collections.emptySet(), true);
        if (signal == null) return null;
        DisplayMetrics actual = new DisplayMetrics();
        display.getRealMetrics(actual);
        boolean rotated = display.getRotation() % 2 != 0;
        return ExternalCanvasPlan.from(signal, rotated ? actual.heightPixels : actual.widthPixels,
                rotated ? actual.widthPixels : actual.heightPixels, correctedWidth, correctedHeight);
    }

    @SuppressWarnings("deprecation") // Presentation bounds, including the system pixel correction.
    private static ExternalDisplayPolicy.DisplayInfo read(Display display, Set<Integer> owned, boolean nativeSize) {
        if (display == null || !display.isValid()) return null;
        Display.Mode mode = display.getMode();
        DisplayMetrics metrics = new DisplayMetrics();
        display.getRealMetrics(metrics);
        int modeWidth = mode != null ? mode.getPhysicalWidth() : 0;
        int modeHeight = mode != null ? mode.getPhysicalHeight() : 0;
        int activeModeId = mode != null ? mode.getModeId() : 0;
        // Prefer realMetrics over mode physical dimensions so logical coordinates match Presentation
        // bounds even when an OEM enables anisotropy correction on a non-square HDMI timing.
        int width = !nativeSize && metrics.widthPixels > 0 ? metrics.widthPixels : modeWidth;
        int height = !nativeSize && metrics.heightPixels > 0 ? metrics.heightPixels : modeHeight;
        int dpi = metrics.densityDpi > 0 ? metrics.densityDpi : DisplayMetrics.DENSITY_MEDIUM;
        float refresh = mode != null && mode.getRefreshRate() > 0f ? mode.getRefreshRate() : display.getRefreshRate();
        boolean activeState = display.getState() != Display.STATE_OFF;
        if (!ExternalDisplayPolicy.isCandidateDisplay(
                display.getDisplayId(), display.getName(), display.getFlags(), width, height, activeState, owned)) {
            return null;
        }
        Display.Mode[] rawModes = display.getSupportedModes();
        List<ExternalDisplayPolicy.DisplayModeInfo> modes = new ArrayList<>();
        if (rawModes != null) {
            for (Display.Mode m : rawModes) {
                if (m != null && m.getPhysicalWidth() > 0 && m.getPhysicalHeight() > 0) {
                    modes.add(new ExternalDisplayPolicy.DisplayModeInfo(
                            m.getModeId(), m.getPhysicalWidth(), m.getPhysicalHeight(), m.getRefreshRate()));
                }
            }
        }
        boolean rotated = display.getRotation() % 2 != 0;
        return ExternalDisplayPolicy.DisplayInfo.detected(
                display.getDisplayId(), display.getName(), width, height, modeWidth, modeHeight, dpi, refresh,
                activeModeId, modes, rotated ? metrics.ydpi : metrics.xdpi, rotated ? metrics.xdpi : metrics.ydpi);
    }

    @Override public void close() {
        closed = true;
        if (registered && displayManager != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (RuntimeException ignored) {}
            registered = false;
        }
    }
}
