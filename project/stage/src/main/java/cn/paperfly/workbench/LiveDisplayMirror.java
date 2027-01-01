package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

/**
 * Manages an optional low-latency SurfaceControl mirror layer hosted in a zero-buffer SurfaceView
 * child of an AppWindow. The AppWindow's TextureView stays attached underneath as the
 * VirtualDisplay consumer and seamless fallback during window motion, drags, and 3D rail pose.
 */
final class LiveDisplayMirror implements StageFullscreenMotion.Mirror {
    private static final long HANDOFF_TIMEOUT_MS = 350;
    interface Fetcher {
        void fetch(int displayId, float localCornerRadiusPx, int generation);
    }

    private final FrameLayout host;
    private final SurfaceView surfaceView;
    private final Rect cropRect = new Rect();
    private SurfaceControl mirrorControl;
    private int mirroredDisplayId = -1;
    private float mirroredCornerRadiusPx = -1f;
    private int cropWidth;
    private int cropHeight;
    private boolean active;
    private boolean screenshotFrame;
    private boolean waitingForMirror;
    private Runnable handoff;
    private Runnable afterHandoff;
    private Runnable handoffSubmitted;
    private ViewTreeObserver handoffObserver;
    private boolean hostSurfaceReady;
    private boolean attachedToHost;
    private int appliedCropWidth;
    private int appliedCropHeight;
    private int requestGeneration;
    private int inFlightGeneration = -1;
    private int inFlightDisplayId = -1;
    private float inFlightCornerRadiusPx = -1f;
    interface Backing {
        void setCovered(boolean covered);
    }
    private final Backing backing;

    void syncBacking() {
        backing.setCovered(LiveMirrorPolicy.coversTexture(isActive(), waitingForMirror, screenshotFrame));
    }

    LiveDisplayMirror(Context context, FrameLayout host, Backing backing) {
        this.backing = backing;
        this.host = host;
        this.surfaceView = new SurfaceView(context) {
            @Override public void draw(Canvas canvas) {
                // This bufferless child only punches a hole for the mirror below the host.
                // Stop clearing that region before removing the layer behind it.
                if (handoff == null && !screenshotFrame && !waitingForMirror) super.draw(canvas);
            }

            @Override protected void dispatchDraw(Canvas canvas) {
                if (handoff == null && !screenshotFrame && !waitingForMirror) super.dispatchDraw(canvas);
            }
        };
        // Keep the transparent region in the host draw instead of announcing a fully
        // transparent rectangle to the compositor before the mirror is attached.
        this.surfaceView.setWillNotDraw(false);
        this.surfaceView.setClickable(false);
        this.surfaceView.setFocusable(false);
        this.surfaceView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // Disable SurfaceView's opaque black backing ColorLayer so rounded MirrorLayer corners
        // blend cleanly against translucent system wallpaper backdrops.
        this.surfaceView.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        this.surfaceView.setVisibility(View.GONE);
        this.surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                hostSurfaceReady = true;
                attachedToHost = false;
                if (active) {
                    applyMirrorTransaction(true);
                }
            }

            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                hostSurfaceReady = true;
                if (active) {
                    applyMirrorTransaction(true);
                }
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                hostSurfaceReady = false;
                attachedToHost = false;
                syncBacking();
                if (handoff != null) deactivate();
                // Let the parent SurfaceView retire its mirror with the host draw.
                // Hiding it separately exposes the hole before TextureView has drawn.
                appliedCropWidth = 0;
                appliedCropHeight = 0;
            }
        });
        int insertIndex = Math.min(1, host.getChildCount());
        host.addView(this.surfaceView, insertIndex,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isActive() {
        return active && attachedToHost;
    }

    // PixelCopy reads only the Presentation's buffer. Leave the underlying mirror attached
    // and let the live TextureView fill its hole until that buffer has been copied.
    void setScreenshotFrame(boolean enabled) {
        if (screenshotFrame == enabled) return;
        screenshotFrame = enabled;
        syncBacking();
        surfaceView.invalidate();
    }

    // Keep the texture through a new attachment. If the same SurfaceView was
    // hidden and restored within one traversal, no new attachment will fire.
    void keepTextureUntilAttached() {
        if (attachedToHost) return;
        waitingForMirror = true;
        syncBacking();
    }

    boolean isAttachedTo(int displayId, int width, int height) {
        return isActive() && displayId == mirroredDisplayId
                && width == appliedCropWidth && height == appliedCropHeight;
    }

    boolean isPendingAttachment() {
        return active && !attachedToHost;
    }

    @Override public boolean isEngaged() {
        return active || surfaceView.getVisibility() == View.VISIBLE;
    }

    boolean isCurrentRequest(int generation) {
        return generation == requestGeneration;
    }

    void sync(boolean eligible, int displayId, int width, int height, float localCornerRadiusPx, Fetcher fetcher) {
        if (!eligible || displayId <= 0 || width <= 0 || height <= 0) {
            if (displayId <= 0 || (mirroredDisplayId > 0 && mirroredDisplayId != displayId)) {
                releaseControl();
            } else {
                deactivate();
            }
            return;
        }
        if (mirroredDisplayId > 0 && mirroredDisplayId != displayId) {
            releaseControl();
        }
        cropWidth = width;
        cropHeight = height;
        boolean hasValidControl = mirrorControl != null && mirrorControl.isValid();
        boolean needsFetch = LiveMirrorPolicy.needsMirrorFetch(
                mirroredDisplayId, displayId, mirroredCornerRadiusPx, localCornerRadiusPx, hasValidControl);
        if (needsFetch) {
            // While waiting for an initial mirror or a corner-radius update, keep TextureView visible
            // so corners and framing never flash before the updated MirrorLayer is ready.
            deactivate();
            boolean sameInFlight = inFlightGeneration == requestGeneration
                    && inFlightDisplayId == displayId
                    && !LiveMirrorPolicy.cornerRadiusChanged(inFlightCornerRadiusPx, localCornerRadiusPx);
            if (!sameInFlight && fetcher != null) {
                int gen = ++requestGeneration;
                inFlightGeneration = gen;
                inFlightDisplayId = displayId;
                inFlightCornerRadiusPx = localCornerRadiusPx;
                fetcher.fetch(displayId, localCornerRadiusPx, gen);
            }
            return;
        }
        activate();
    }

    void onMirrorFetched(int generation, int displayId, float localCornerRadiusPx,
            SurfaceControl control, boolean stillEligible, int width, int height, float currentLocalRadiusPx) {
        if (generation == inFlightGeneration) {
            inFlightGeneration = -1;
            inFlightDisplayId = -1;
            inFlightCornerRadiusPx = -1f;
        }
        if (control == null || !control.isValid()) {
            if (control != null) control.release();
            return;
        }
        if (generation != requestGeneration
                || !stillEligible
                || displayId <= 0
                || LiveMirrorPolicy.cornerRadiusChanged(localCornerRadiusPx, currentLocalRadiusPx)) {
            control.release();
            return;
        }
        SurfaceControl previous = mirrorControl;
        boolean wasAttached = attachedToHost;
        mirrorControl = control;
        mirroredDisplayId = displayId;
        mirroredCornerRadiusPx = localCornerRadiusPx;
        cropWidth = width;
        cropHeight = height;
        attachedToHost = false;
        activate();
        if (previous != null) {
            if (wasAttached) {
                detachSpecificControl(previous);
            }
            previous.release();
        }
    }

    void deactivate() {
        cancelHandoff();
        if (!active && surfaceView.getVisibility() == View.GONE) return;
        active = false;
        syncBacking();
        if (surfaceView.getVisibility() != View.GONE) {
            surfaceView.setVisibility(View.GONE);
        }
    }

    // Wait for the host to fill the SurfaceView hole at its old location
    // before moving the pane or changing the scene origin.
    @Override public void beforeMove(Runnable move) {
        handOffToTexture();
        if (handoff == null) move.run();
        else afterHandoff = move;
    }

    @Override public boolean awaitingMove() {
        return afterHandoff != null;
    }

    void handOffToTexture() {
        if (handoff != null) return;
        if (!isActive() || !surfaceView.isShown() || !surfaceView.isHardwareAccelerated()) {
            deactivate();
            return;
        }
        active = false;
        syncBacking();
        handoff = new Runnable() {
            @Override public void run() {
                if (handoff == this) deactivate();
            }
        };
        // Frame commit means submitted, not yet presented. Keep the mirror behind
        // the TextureView until the next pulse, including on a GPU-bound first drag.
        Runnable finish = handoff;
        handoffSubmitted = () -> {
            if (handoff == finish) surfaceView.postOnAnimation(finish);
        };
        handoffObserver = surfaceView.getViewTreeObserver();
        handoffObserver.registerFrameCommitCallback(handoffSubmitted);
        // Drawing may stop before the host commits another frame.
        surfaceView.postDelayed(handoff, HANDOFF_TIMEOUT_MS);
        surfaceView.invalidate();
    }

    private void cancelHandoff() {
        if (handoff == null) return;
        surfaceView.removeCallbacks(handoff);
        if (handoffObserver.isAlive()) handoffObserver.unregisterFrameCommitCallback(handoffSubmitted);
        handoffSubmitted = null;
        handoffObserver = null;
        handoff = null;
        if (afterHandoff != null) {
            host.post(afterHandoff);
            afterHandoff = null;
        }
    }

    void releaseControl() {
        cancelHandoff();
        waitingForMirror = false;
        requestGeneration++;
        inFlightGeneration = -1;
        inFlightDisplayId = -1;
        inFlightCornerRadiusPx = -1f;
        active = false;
        syncBacking();
        attachedToHost = false;
        appliedCropWidth = 0;
        appliedCropHeight = 0;
        if (surfaceView.getVisibility() != View.GONE) {
            surfaceView.setVisibility(View.GONE);
        }
        if (mirrorControl != null) {
            detachSpecificControl(mirrorControl);
            mirrorControl.release();
            mirrorControl = null;
        }
        mirroredDisplayId = -1;
        mirroredCornerRadiusPx = -1f;
    }

    void destroy() {
        releaseControl();
        if (surfaceView.getParent() == host) {
            host.removeView(surfaceView);
        }
    }

    private void activate() {
        if (mirrorControl == null || !mirrorControl.isValid()) {
            deactivate();
            return;
        }
        if (handoff != null) {
            cancelHandoff();
            surfaceView.invalidate();
        }
        active = true;
        if (surfaceView.getVisibility() != View.VISIBLE) {
            surfaceView.setVisibility(View.VISIBLE);
        }
        if (hostSurfaceReady) {
            applyMirrorTransaction(false);
        }
    }

    private void applyMirrorTransaction(boolean force) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (!active || !hostSurfaceReady || mirrorControl == null || !mirrorControl.isValid()) return;
        SurfaceControl hostSc = surfaceView.getSurfaceControl();
        if (hostSc == null || !hostSc.isValid()) {
            deactivate();
            return;
        }
        if (!force && attachedToHost && appliedCropWidth == cropWidth && appliedCropHeight == cropHeight) {
            syncBacking();
            return;
        }
        cropRect.set(0, 0, cropWidth, cropHeight);
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            tx.reparent(mirrorControl, hostSc);
            tx.setPosition(mirrorControl, 0f, 0f);
            tx.setCrop(mirrorControl, cropRect);
            tx.setLayer(mirrorControl, 1);
            tx.setVisibility(mirrorControl, true);
            // This SurfaceView has no buffer producer of its own; apply directly rather than
            // binding to a SurfaceView frame that will never be queued.
            tx.apply();
            boolean newlyAttached = !attachedToHost;
            attachedToHost = true;
            appliedCropWidth = cropWidth;
            appliedCropHeight = cropHeight;
            if (newlyAttached && waitingForMirror) {
                surfaceView.postOnAnimation(() -> {
                    if (attachedToHost && waitingForMirror) {
                        waitingForMirror = false;
                        syncBacking();
                        surfaceView.invalidate();
                    }
                });
            }
            syncBacking();
        } catch (RuntimeException ignored) {
            attachedToHost = false;
            deactivate();
        }
    }

    private static void detachSpecificControl(SurfaceControl control) {
        if (control == null || !control.isValid()) return;
        try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
            tx.setVisibility(control, false);
            tx.reparent(control, null);
            tx.apply();
        } catch (RuntimeException ignored) {}
    }
}
