package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceMode;

/** Per-app display compatibility, independent of card geometry, storage and shell privileges. */
final class WindowCanvasPolicy {
    private WindowCanvasPolicy(){}

    // A detached output can otherwise be reconnected with its old projection even
    // after WM has acknowledged the new size. Fixed square buffers never change.
    static boolean prepareOutputSize(boolean awaitFrame,boolean veil,boolean pending,
                                     int bufferEdge,String manufacturer,int sdk){
        return bufferEdge==0&&(awaitFrame||veil
                ||pending&&(LiveCanvasPolicy.needsSurfaceDetachForResize(manufacturer,sdk)
                        ||PlatformCapabilities.usesLegacySurfaceReattachOnResize(sdk)));
    }

    // Insets and the first layout must not trigger a rotation capture.
    static boolean axesFlipped(int oldWidth,int oldHeight,int width,int height){
        return oldWidth>0&&oldHeight>0&&width>0&&height>0
                &&(oldWidth<oldHeight&&width>height||oldWidth>oldHeight&&width<height);
    }

    // The same handoff is needed when a side app first becomes primary after rotation.
    static boolean holdOneStepRotation(WorkspaceMode mode,boolean external,boolean orientationChanged){
        return mode==WorkspaceMode.ONE_STEP&&!external&&orientationChanged;
    }

    // Switching fullscreen or modes defers the rail's size change until that pane is first
    // selected. WM can combine its old and new buffers even without an axis flip.
    static boolean holdDeferredStageFit(WorkspaceMode mode,boolean external,boolean stale,int members){
        return (mode==WorkspaceMode.STAGE||mode==WorkspaceMode.ONE_STEP)&&!external&&stale&&members==1;
    }

    // Match stable window IDs, including additional instances of the same app.
    static boolean detachedPreview(WorkspaceCard before,WorkspaceCard after,boolean primary){
        return !primary&&before.apps.size()>1&&after!=null&&after.apps.size()==1
                &&before.paneWeights.containsKey(after.apps.get(0).id);
    }

    // Local Stage tiled split entry and exit animate panes directly to their new geometry
    // while keeping proportional previews over the asynchronous VirtualDisplay resize.
    static boolean useStageSplitTransition(WorkspaceMode mode,boolean external,boolean splitTransition,
                                           boolean splitCommitting,boolean primaryCard,boolean freeform){
        return mode==WorkspaceMode.STAGE&&!external&&splitTransition&&!splitCommitting&&primaryCard&&!freeform;
    }

    // Only the live fallback without an image preview needs cover-cropping on entry.
    static boolean stageSplitCover(boolean separatingSplit){
        return !separatingSplit;
    }

    // Stage and One Step single-app side cards fill their rotated slot without letterboxing
    // so paused previews never expose dark margins after an orientation change.
    static boolean useStageFullCoverSide(WorkspaceMode mode,boolean portraitCanvas,boolean freeform,int members){
        return (mode==WorkspaceMode.STAGE||mode==WorkspaceMode.ONE_STEP)&&!portraitCanvas&&!freeform&&members==1;
    }

    // One Step primary panes fill edge-to-edge only when the live canvas aspect matches the pane
    // (within 2%) and is not IME-height-clamped; otherwise fit proportionally so normal mode
    // never cover-crops left/right edges and fullscreen never stretches vertically.
    static boolean fillOneStepPrimary(boolean freeform,boolean awaitingRotation,boolean nativeCanvas,
                                      boolean imeHeightClamped,float paneWidth,float paneHeight,
                                      int canvasWidth,int canvasHeight){
        return !freeform&&!awaitingRotation&&!nativeCanvas&&!imeHeightClamped
                &&!StageLayout.needsCoverCrop(paneWidth,paneHeight,canvasWidth,canvasHeight);
    }

    // Keep the live previous-orientation aspect in place during local Stage and One Step
    // rotations so the first new-orientation frame can spring directly to the target pane.
    // Paused side-card wake rotations stay on their dedicated railPreview rotationWake path.
    static boolean useDirectRotationTransition(WorkspaceMode mode,boolean external,boolean primaryCard,
                                               boolean freeform,boolean sceneResize,boolean rotationWake,
                                               int canvasWidth,int canvasHeight,
                                               int requestedWidth,int requestedHeight){
        return (mode==WorkspaceMode.STAGE||mode==WorkspaceMode.ONE_STEP)&&!external&&primaryCard
                &&!freeform&&sceneResize&&!rotationWake
                &&axesFlipped(canvasWidth,canvasHeight,requestedWidth,requestedHeight);
    }

    // Preserve cover-crop while a primary pane springs into its rotated target, including
    // workspace fullscreen and a collapsed One Step rail, without changing static layouts.
    static boolean allowPrimaryCoverCrop(boolean coverCropEligible,boolean nativeCanvas,
                                         boolean holdingFullscreenContent,boolean workspaceFullscreen,
                                         boolean oneStepCollapsed,boolean staleCanvas,
                                         boolean singleMemberOrCropped,boolean rotationSpringActive,
                                         boolean awaitingRotation){
        if(!workspaceFullscreen&&!oneStepCollapsed)return staleCanvas||(coverCropEligible&&singleMemberOrCropped);
        return coverCropEligible&&!nativeCanvas&&!holdingFullscreenContent&&(rotationSpringActive||awaitingRotation);
    }

    /** Tracks a local Stage/One Step direct rotation across frame wait (even past touch timeout) and spring settle. */
    static final class DirectRotation {
        private CanvasSize pending;
        private boolean springing;

        void begin(CanvasSize target,boolean active){
            pending=active?target:null;
            springing=false;
        }
        boolean awaiting(CanvasSize requested,boolean fitted){
            return pending!=null&&pending==requested&&!fitted;
        }
        // Only the active primary card during its bounded pre-timeout wait defers live rail refits;
        // once a static app times out (or moves to the rail), side cards resume adapting while the
        // primary card still tracks any late post-rotation frame.
        boolean blocksSideRailFit(CanvasSize requested,boolean fitted,boolean interactionDeferred,boolean primaryCard){
            return primaryCard&&!interactionDeferred&&awaiting(requested,fitted);
        }
        boolean matches(CanvasSize target){
            return pending!=null&&pending==target;
        }
        boolean complete(CanvasSize target,boolean startSpring){
            if(pending==null||pending!=target)return false;
            pending=null;
            springing=startSpring;
            return true;
        }
        boolean springing(){return springing;}
        void updateSpring(boolean moving){if(!moving)springing=false;}
        void clearSpring(){springing=false;}
        void clear(){pending=null;springing=false;}
    }

    // MagicOS can composite its old layout over correctly sized VD frames. Keep the
    // complete old image (including the edges of Settings) until that burst ends.
    static boolean needsSplitFrameCheck(String manufacturer,int sdk){
        return sdk==37&&"HONOR".equalsIgnoreCase(manufacturer);
    }

    // The keypad stays against the bottom edge when this calculator reflows.
    static boolean alignSplitPreviewBottom(boolean honorSplit,String packageName){
        return honorSplit&&"com.hihonor.calculator".equals(packageName);
    }

    static final class SplitFrames {
        private int previous=-1,unchanged;
        boolean settled(int frames){
            if(previous!=frames){
                previous=frames;
                unchanged=0;
            }else unchanged++;
            return unchanged>=3;
        }
    }

    /** One local Stage split preview. Keeps the no-frame fallback distinct from post-first-frame settle. */
    static final class SplitSettle {
        private boolean committed;
        private long fallbackDeadlineNanos;

        void start(long fallbackDeadlineNanos){
            this.fallbackDeadlineNanos=fallbackDeadlineNanos;
        }
        boolean waitingForFrame(){return !committed;}
        long onFirstFrame(long scheduledRevealNanos,long firstFrameNanos,long lateGraceMs){
            committed=true;
            long reveal=OpenCanvasResizePreview.pairRevealTime(scheduledRevealNanos,firstFrameNanos);
            fallbackDeadlineNanos=Math.max(fallbackDeadlineNanos,reveal+lateGraceMs*1_000_000L);
            return reveal;
        }
        long fallbackDelayMs(long nowNanos){
            return Math.max(0L,(fallbackDeadlineNanos-nowNanos)/1_000_000L);
        }
    }

    // A rotated preview can catch up once the user keeps it live. Leave paused
    // buffers, split layouts and the separate fullscreen canvas alone.
    static boolean fitRotatedRail(WorkspaceMode mode,boolean external,boolean fullscreen,int members,
                                  boolean keptActive,boolean inactive){
        return mode==WorkspaceMode.STAGE&&!external&&!fullscreen&&members==1&&keptActive&&!inactive;
    }

    // The device can stay portrait while switching from a wide Stage pane to a tall
    // One Step pane. Set the buffer size before resizing the display in both cases.
    static boolean holdOneStepLayout(WorkspaceMode mode,boolean external,boolean axesChanged,
                                     boolean modeChanged,boolean videoPinned){
        return holdOneStepRotation(mode,external,axesChanged||modeChanged&&!videoPinned);
    }

    /** One local rotation. The no-frame timeout owns the preview only until the first commit. */
    static final class RotationPreview {
        private final long ticket;
        private boolean committed;

        RotationPreview(SecureWindowPolicy.Tracker protection){
            ticket=protection.previewTicket();
        }
        boolean acceptsCopy(boolean primary,boolean currentRequest,SecureWindowPolicy.Tracker protection){
            return primary&&currentRequest&&protection.permitsPreview(ticket);
        }
        long onFirstFrame(long scheduledNanos,long firstFrameNanos,long settleMs){
            committed=true;
            return Math.max(scheduledNanos,firstFrameNanos+settleMs*1_000_000L);
        }
        boolean waitingForFrame(){return !committed;}
    }

    // An app opening in fullscreen can start at its eventual primary size. An existing rail
    // display keeps its canvas until the selection settles, even across fullscreen toggles.
    static boolean useFullscreenCanvas(boolean fullscreen,boolean primary,boolean parallel,
                                       int displayId,boolean requested,boolean willLoad){
        return fullscreen&&(primary||(!parallel&&displayId<0&&!requested&&willLoad));
    }

    /** A deferred resize belongs to one live window. Replan from current bounds after IME dismissal. */
    static final class ImeResize {
        private boolean pending,panelChanged;
        // A fold can change display width without flipping axes. Keep the editor
        // alive until dismissal. IME insets alone never change the display width.
        void defer(int priorWidth,int currentWidth){
            pending=true;
            if(priorWidth>0&&currentWidth>0)panelChanged=priorWidth!=currentWidth;
        }
        boolean panelChanged(){return panelChanged;}
        void clear(){pending=false;panelChanged=false;}
        boolean needsProbe(){return pending;}
        boolean ready(boolean known,boolean visible){return pending&&known&&!visible;}
    }

    static boolean awaitFrame(boolean fullscreenToggle,boolean sceneResize,boolean ready,
                              boolean requested,boolean attached){
        return awaitFrame(fullscreenToggle,sceneResize,false,ready,requested,attached);
    }
    static boolean awaitFrame(boolean fullscreenToggle,boolean sceneResize,boolean interactiveResize,
                              boolean ready,boolean requested,boolean attached){
        return (fullscreenToggle||sceneResize||interactiveResize)&&ready&&requested&&attached;
    }
    /**
     * Full-scene orientation resizes roll back logical dimensions when any window fails;
     * fullscreen toggles, scene resizes, and interactive split/parallel resizes handle failures
     * per window so succeeding windows keep their frame fence and deferred-interaction cleanup.
     */
    static boolean shouldRollbackBatchOnPartialFailure(
            boolean fullscreenToggle,boolean sceneResize,boolean interactiveResize){
        return !fullscreenToggle&&!sceneResize&&!interactiveResize;
    }

    /**
     * Allows a confirmed ordinary VirtualDisplay resize to align the host View when a static app
     * misses the post-resize frame timestamp fence. Scene resizes on Stage/One Step require proof
     * that at least one frame arrived after resize dispatch so stalled/recreating displays never
     * expose half-drawn transparent voids early.
     */
    static boolean shouldFitStaticCanvas(WorkspaceMode mode,boolean stageAspectChange,
                                         boolean sceneResize,boolean primaryCard,
                                         boolean receivedFrameSinceResize){
        if(mode==WorkspaceMode.STAGE||mode==WorkspaceMode.ONE_STEP){
            if(!primaryCard)return false;
            if(stageAspectChange)return true;
            return sceneResize&&receivedFrameSinceResize;
        }
        return true;
    }
    static CanvasSize resolve(String manufacturer,String component,CanvasSize pane,int width,int height,int density){
        if(requiresNativeCanvas(manufacturer,component)&&width>=320&&height>=320&&width<=3200&&height<=3200&&density>=100&&density<=640)
            return CanvasSize.nativeDisplay(width,height,density);
        return pane;
    }
    static boolean requiresNativeCanvas(String manufacturer,String component){
        // Honor's WeChat embedding must keep native coordinates across every presentation change.
        return "HONOR".equalsIgnoreCase(manufacturer)&&component!=null&&component.startsWith("com.tencent.mm/");
    }
}
