package cn.paperfly.workbench;

/**
 * Pure-Java lifecycle and frame-gating rules that keep canvas geometry and visual
 * presentation stable when re-entering {@link StageActivity} from Home or {@link MainActivity}.
 */
final class StageReenterPolicy {
    static final long MAX_CLOCK_DRIFT_NANOS = 60_000_000_000L;
    static final int MAX_RECLAIM_HOST_PENDING_ATTEMPTS = 16;
    static final long POST_RECLAIM_OPAQUE_FALLBACK_MS = 350L;
    static final long ZERO_TIMESTAMP_REVEAL_FALLBACK_MS = 450L;
    static final long EARLY_FRAME_RECOVERY_MS = 2000L;

    private StageReenterPolicy() {}

    static boolean sceneChanged(int oldWidth,int oldHeight,int oldDpi,int width,int height,int dpi) {
        return oldWidth!=width||oldHeight!=height||oldDpi>0&&dpi>0&&oldDpi!=dpi;
    }

    /**
     * Never resize live virtual displays while StageActivity is stopped, screen-off paused, or
     * mid-reclaim/park; defer layout updates until foreground resume so Keyguard or background
     * orientation changes cannot wake paused apps or trigger double resizes.
     */
    static boolean shouldDeferSceneRelayout(
            boolean stopped,
            boolean screenOffPaused,
            boolean reclaimPending,
            boolean reclaimRunning,
            boolean surfacesParked,
            boolean surfaceResumePending) {
        return stopped || screenOffPaused || reclaimPending || reclaimRunning
                || surfacesParked || surfaceResumePending;
    }

    /**
     * Stage must wait for initial non-zero bounds and any pending inset/fullscreen margin
     * layout pass before opening displays or computing initial canvas dimensions.
     */
    static boolean isSceneReadyForConnect(
            int sceneWidth,
            int sceneHeight,
            boolean fullscreen,
            boolean insetsApplied,
            boolean marginLayoutPending) {
        return sceneWidth > 0 && sceneHeight > 0 && !marginLayoutPending && (fullscreen || insetsApplied);
    }

    /**
     * Stage chrome (toolbar, add card, Dock) stays hidden until workspace configuration is loaded
     * and the scene has settled its initial bounds (or the stage has already started).
     */
    static boolean isChromeReady(boolean draftLoaded, boolean started, boolean sceneReady) {
        return draftLoaded && (started || sceneReady);
    }

    /**
     * Identifies zero-timestamp TextureView callbacks delivered after {@code LoadRequest.start()}
     * but before {@code openInstance} returns a display ID. These are deferred so devices with
     * monotonic timestamps wait for a real post-show frame, while zero-timestamp static renderers
     * can still recover via {@link #ZERO_TIMESTAMP_REVEAL_FALLBACK_MS}.
     */
    static boolean isDeferredZeroTimestampFrame(
            boolean requested,
            int displayId,
            long frameTimestampNanos,
            long minValidFrameNanos) {
        return requested && displayId < 0 && minValidFrameNanos > 0L && frameTimestampNanos <= 0L;
    }

    /**
     * Filters out pre-open dummy TextureView callbacks and empty VirtualDisplay frames composited
     * before the task was launched or revealed on the display.
     *
     * <p>Timestamp gating is only enforced when both timestamps share the same monotonic epoch
     * (within {@link #MAX_CLOCK_DRIFT_NANOS}), so devices or emulators whose SurfaceTexture uses
     * a non-monotonic or zero timestamp never stall waiting for frames once opened.
     */
    static boolean acceptsFrame(
            boolean requested,
            int displayId,
            long frameTimestampNanos,
            long minValidFrameNanos) {
        if (!requested && displayId < 0) return false;
        if (isDeferredZeroTimestampFrame(requested, displayId, frameTimestampNanos, minValidFrameNanos)) {
            return false;
        }
        if (minValidFrameNanos > 0L && frameTimestampNanos > 0L
                && Math.abs(frameTimestampNanos - minValidFrameNanos) < MAX_CLOCK_DRIFT_NANOS) {
            return frameTimestampNanos >= minValidFrameNanos;
        }
        return true;
    }

    /**
     * Returns {@code true} only when both timestamps are positive, share the same monotonic clock
     * epoch, and {@code frameTimestampNanos >= thresholdNanos}. Unverifiable frames (zero
     * timestamp, missing threshold from an older helper, or mismatched clock epoch) return
     * {@code false} so callers keep timer-backed transition protection active.
     */
    static boolean isVerifiedPostThresholdFrame(long frameTimestampNanos, long thresholdNanos) {
        return thresholdNanos > 0L && frameTimestampNanos > 0L
                && Math.abs(frameTimestampNanos - thresholdNanos) < MAX_CLOCK_DRIFT_NANOS
                && frameTimestampNanos >= thresholdNanos;
    }

    /**
     * Only a verified post-reclaim frame may cancel the {@link #POST_RECLAIM_OPAQUE_FALLBACK_MS}
     * backing protection early; unverifiable frames keep protection until the fallback expires.
     */
    static boolean shouldClearPostReclaimOnFrame(
            boolean postReclaimPending,
            long frameTimestampNanos,
            long postReclaimThresholdNanos) {
        return postReclaimPending && isVerifiedPostThresholdFrame(frameTimestampNanos, postReclaimThresholdNanos);
    }

    /**
     * Loading cover may fade out only after the current open/rebind request has completed
     * ({@code !loadInFlight}) and at least one accepted frame has arrived.
     */
    static boolean canRevealCover(
            boolean coverVisible,
            boolean ready,
            boolean loadInFlight,
            int frames,
            boolean resizing,
            boolean hasRequestedCanvas,
            boolean surfaceFailed) {
        return canRevealCover(coverVisible, ready, loadInFlight, frames, resizing,
                hasRequestedCanvas, surfaceFailed, false);
    }

    static boolean canRevealCover(
            boolean coverVisible,
            boolean ready,
            boolean loadInFlight,
            int frames,
            boolean resizing,
            boolean hasRequestedCanvas,
            boolean surfaceFailed,
            boolean wakePending) {
        return coverVisible && ready && !loadInFlight && !wakePending && frames > 0
                && !resizing && !hasRequestedCanvas && !surfaceFailed;
    }

    /**
     * Keep {@link android.view.TextureView#setOpaque(boolean)} enabled during steady-state
     * rendering for zero blending overhead, while transiently blending over the card's solid
     * background during open, cover fade-out, Home handoff, task reclaim, and rail/screen-off
     * wake-up so empty {@code rgba(0,0,0,0)} VirtualDisplay buffers never punch holes to the
     * system wallpaper.
     */
    static boolean shouldUseOpaqueTexture(
            boolean cropOpaque,
            boolean ready,
            int frames,
            boolean coverVisible,
            boolean backgroundPrepared,
            boolean reclaimInFlight,
            boolean postReclaimPending) {
        return shouldUseOpaqueTexture(cropOpaque, ready, frames, coverVisible,
                backgroundPrepared, reclaimInFlight, postReclaimPending, false);
    }

    static boolean shouldUseOpaqueTexture(
            boolean cropOpaque,
            boolean ready,
            int frames,
            boolean coverVisible,
            boolean backgroundPrepared,
            boolean reclaimInFlight,
            boolean postReclaimPending,
            boolean wakePending) {
        return cropOpaque && ready && frames > 0 && !coverVisible
                && !backgroundPrepared && !reclaimInFlight && !postReclaimPending && !wakePending;
    }

    /**
     * When {@code reconcileLiveStage(false)} or {@code setLiveStagePresented(true)} fails without
     * explicit failed display IDs, or when {@code hostPending} retries are exhausted (even if some
     * other displays also failed explicitly), every unrecovered open display must be marked failed
     * rather than treated as recovered.
     */
    static boolean reconcileMarksAllFailed(boolean success, int failedDisplaysCount, boolean hostPending) {
        return hostPending || (!success && failedDisplaysCount == 0);
    }

    /**
     * Fast-start retry backoff while waiting for ActivityTaskManager to mark the resumed
     * host visible before reclaiming tasks from display 0. Returns {@code -1} when exhausted.
     */
    static long reclaimRetryDelayMs(int attempt) {
        if (attempt < 0 || attempt >= MAX_RECLAIM_HOST_PENDING_ATTEMPTS) return -1L;
        if (attempt < 4) return 50L;
        if (attempt < 10) return 80L;
        return 120L;
    }
}
