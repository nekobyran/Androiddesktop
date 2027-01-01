package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceMode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class RailActivityPolicy {
    enum CardOverride { DEFAULT, KEEP_ACTIVE, PAUSE }
    static final class Card {
        final String id;
        final boolean primary,ready,pauseReady;
        private final int[] displays;
        private final int[] readyDisplays;
        Card(String id,boolean primary,boolean ready,int... displays){
            this(id,primary,ready,ready,displays,ready?displays:new int[0]);
        }
        Card(String id,boolean primary,boolean ready,boolean pauseReady,int... displays){
            this(id,primary,ready,pauseReady,displays,ready?displays:new int[0]);
        }
        Card(String id,boolean primary,boolean ready,boolean pauseReady,int[] displays,int[] readyDisplays){
            this.id=id;this.primary=primary;this.ready=ready;this.pauseReady=pauseReady;
            this.displays=displays==null?new int[0]:displays.clone();
            this.readyDisplays=readyDisplays==null?new int[0]:readyDisplays.clone();
        }
        int[] displays(){return displays.clone();}
        int[] readyDisplays(){return readyDisplays.clone();}
    }
    /** Main-thread callbacks and the deadline race to dispatch one whole-card pause. */
    static final class CopyGate {
        static final long TIMEOUT_MS=250L;
        private int remaining;
        private volatile boolean finished;
        void add(){remaining++;}
        boolean received(){return !finished&&--remaining==0;}
        boolean finished(){return finished;}
        boolean finish(){
            if(finished)return false;
            finished=true;
            return true;
        }
    }
    /** One wake per preview. A timeout releases only the overlay, never a canvas commit. */
    static final class PreviewGate {
        static final long GRACE_MS=600L;
        private int generation;
        private long after;
        private boolean waiting,expired,held,rotating;
        int await(long threshold){return await(threshold,false);}
        int await(long threshold,boolean rotation){
            rotating=rotation;
            after=threshold;
            waiting=true;
            held=expired=false;
            return ++generation;
        }
        void holdForResize(long threshold){
            reset();
            held=true;
            after=threshold;
        }
        void reset(){
            generation++;
            waiting=expired=held=rotating=false;
            after=0L;
        }
        boolean expired(){return expired;}
        // Pausing another display during a WAKE + orientation transition can make
        // WindowManager wait for that hidden display until its five-second timeout.
        boolean deferSidePause(){return rotating&&waiting&&!expired;}
        boolean held(){return held;}
        long threshold(){return after;}
        boolean waiting(){return waiting;}
        int generation(){return generation;}
        boolean expire(int ticket){
            if(!waiting||generation!=ticket)return false;
            expired=true;
            return true;
        }
        boolean canReveal(int ticket,long timestamp,boolean presentable){
            return waiting&&generation==ticket&&presentable
                    &&(expired||StageReenterPolicy.isVerifiedPostThresholdFrame(timestamp,after));
        }
    }
    /**
     * Tracks a window's post-wake frame readiness regardless of whether a static rail preview
     * exists (covering icon-only mode, hidden rail, failed preview capture, screen-off wake,
     * and slow/stalled OEM resume transitions). Prevents opaque TextureView or translucent
     * LiveDisplayMirror from exposing the workspace wallpaper before a real frame arrives.
     */
    static final class WakeGate {
        static final long SOFT_GRACE_MS=600L;
        static final long RECOVERY_MS=900L;
        static final long STALL_COVER_MS=1600L;
        static final long RETRY_READY_MS=4000L;
        private int generation;
        private long afterNanos;
        private int startFrames;
        private boolean pending,softExpired,recoveryTriggered,stallCovered,retryOffered;

        int begin(long thresholdNanos,int currentFrames){
            pending=true;
            softExpired=false;
            recoveryTriggered=false;
            stallCovered=false;
            retryOffered=false;
            afterNanos=thresholdNanos;
            startFrames=currentFrames;
            return ++generation;
        }
        void reset(){
            generation++;
            pending=false;
            softExpired=false;
            recoveryTriggered=false;
            stallCovered=false;
            retryOffered=false;
            afterNanos=0L;
            startFrames=0;
        }
        boolean pending(){return pending;}
        boolean softExpired(){return pending&&softExpired;}
        int generation(){return generation;}
        boolean stallCovered(){return pending&&stallCovered;}
        boolean retryOffered(){return pending&&retryOffered;}
        // Wake completion can precede the end of the cover fade.
        boolean blocksInput(boolean wakeCoverShown,boolean coverVisible){
            return coverVisible&&(pending||wakeCoverShown);
        }
        boolean tryComplete(long frameTimestampNanos,int currentFrames,boolean presentable){
            if(!pending||!presentable)return false;
            boolean verified=StageReenterPolicy.isVerifiedPostThresholdFrame(frameTimestampNanos,afterNanos);
            boolean unverifiedNewFrame=softExpired&&currentFrames>startFrames;
            if(!verified&&!unverifiedNewFrame)return false;
            reset();
            return true;
        }
        boolean onSoftGrace(int ticket){
            if(!pending||generation!=ticket)return false;
            softExpired=true;
            return true;
        }
        /**
         * Completes a pending wake after soft grace when a static window is confirmed to already
         * hold readable non-blank pixels (or cannot be sampled due to FLAG_SECURE) despite not
         * submitting a fresh buffer on unhide.
         */
        boolean completeStaticFallback(int ticket,boolean presentable){
            if(!pending||generation!=ticket||!presentable)return false;
            reset();
            return true;
        }
        boolean shouldRecover(int ticket,int currentFrames){
            if(!pending||generation!=ticket||recoveryTriggered||currentFrames>startFrames)return false;
            recoveryTriggered=true;
            return true;
        }
        boolean shouldShowStallCover(int ticket,int currentFrames){
            if(!pending||generation!=ticket||stallCovered||currentFrames>startFrames)return false;
            stallCovered=true;
            return true;
        }
        boolean shouldOfferRetry(int ticket,int currentFrames){
            if(!pending||generation!=ticket||retryOffered||currentFrames>startFrames)return false;
            retryOffered=true;
            return true;
        }
    }
    static final class FrameGate {
        private int waitingAfter=-1,snapshotGeneration;
        private long snapshotAfter;
        void reset(){waitingAfter=-1;snapshotAfter=0;}
        int holdSnapshot(long after){snapshotAfter=after;return ++snapshotGeneration;}
        boolean releaseSnapshot(int ticket){
            if(snapshotAfter==0||ticket!=snapshotGeneration)return false;
            snapshotAfter=0;
            return true;
        }
        void resizeResumed(int requestFrames,int currentFrames){
            if(currentFrames<=requestFrames)waitingAfter=Math.max(waitingAfter,requestFrames);
        }
        boolean pauseReady(int frames){return snapshotAfter==0&&frames>0&&(waitingAfter<0||frames>waitingAfter);}
        boolean onFrame(int frames){return onFrame(frames,0);}
        boolean onFrame(int frames,long timestamp){
            boolean settled=snapshotAfter>0&&timestamp>=snapshotAfter;
            if(settled)snapshotAfter=0;
            if(waitingAfter<0||frames<=waitingAfter)return settled;
            waitingAfter=-1;return true;
        }
    }
    /**
     * Bounded detector for late-spawned root tasks (e.g., delayed login dialogs or post-splash
     * activities) that render on an already-paused side-rail VirtualDisplay.
     */
    static final class EscapeGuard {
        static final long SETTLE_MS=800L;
        static final long COOLDOWN_MS=4000L;
        static final int MAX_ATTEMPTS=3;
        private boolean armed;
        private long armedAtMs;
        private long lastTriggerMs=Long.MIN_VALUE;
        private int attempts;
        void onPaused(long nowMs){
            if(!armed){
                armed=true;
                armedAtMs=nowMs;
                lastTriggerMs=Long.MIN_VALUE;
                attempts=0;
            }
        }
        void onResumedOrReset(){
            armed=false;
            armedAtMs=0L;
            lastTriggerMs=Long.MIN_VALUE;
            attempts=0;
        }
        boolean onFrame(long nowMs){
            if(!armed||attempts>=MAX_ATTEMPTS)return false;
            if(nowMs-armedAtMs<SETTLE_MS)return false;
            if(lastTriggerMs!=Long.MIN_VALUE&&nowMs-lastTriggerMs<COOLDOWN_MS)return false;
            lastTriggerMs=nowMs;
            attempts++;
            return true;
        }
    }
    static final class Request {
        final long generation;
        final String cardId;
        final boolean active;
        private final int[] displays;
        Request(long generation,String cardId,boolean active,int... displays){
            this.generation=generation;this.cardId=cardId;this.active=active;this.displays=displays.clone();
        }
        boolean active(){return active;}
        int[] displays(){return displays.clone();}
        int singleDisplay(){return displays.length==1?displays[0]:-1;}
    }
    private final Set<Integer> paused=new HashSet<>(),pausing=new HashSet<>(),resumeRequired=new HashSet<>();
    // A rejected pause has an unknown outcome until the display is explicitly resumed.
    // Keep its card out of automatic retries without starving unrelated side cards.
    private final Set<Integer> rejectedPauses=new HashSet<>();
    private final Set<String> reportedPauses=new HashSet<>();
    private final Map<String,CardOverride> cardOverrides=new HashMap<>();
    private boolean keepActive=false,interactive,supported=true,viewportOnly;
    private long generation;
    private String signature="";
    boolean keepActive(){return keepActive;}
    boolean effectiveKeepActive(){return !supported||(!viewportOnly&&(keepActive||interactive));}
    void setWorkspaceMode(WorkspaceMode mode){
        setViewportOnly(mode==WorkspaceMode.SPATIAL_CANVAS);
        setInteractive(WorkspaceModeSpec.of(mode).requiresAllDisplaysActive());
    }
    // Spatial activity follows the current viewport. Leave the user's regular rail settings intact.
    void setViewportOnly(boolean value){if(viewportOnly!=value){viewportOnly=value;generation++;}}
    void setKeepActive(boolean value){if(keepActive!=value){keepActive=value;reportedPauses.clear();generation++;}}
    void setInteractive(boolean value){if(interactive!=value){interactive=value;generation++;}}
    void setSupported(boolean value){if(supported!=value){supported=value;generation++;}}
    CardOverride cardOverride(String cardId){
        if(cardId==null)return CardOverride.DEFAULT;
        CardOverride value=cardOverrides.get(cardId);
        return value==null?CardOverride.DEFAULT:value;
    }
    boolean setCardOverride(String cardId,CardOverride value){
        if(cardId==null||cardId.isEmpty())return false;
        CardOverride next=value==null?CardOverride.DEFAULT:value;
        CardOverride previous=cardOverride(cardId);
        if(previous==next)return false;
        reportedPauses.remove(cardId);
        if(next==CardOverride.DEFAULT)cardOverrides.remove(cardId);
        else cardOverrides.put(cardId,next);
        generation++;
        return true;
    }
    boolean isCardKeptActive(String cardId){
        if(viewportOnly)return !supported;
        if(interactive||!supported)return true;
        CardOverride override=cardOverride(cardId);
        if(override==CardOverride.KEEP_ACTIVE)return true;
        if(override==CardOverride.PAUSE)return false;
        return keepActive;
    }
    /** True when the global rail policy pauses side cards, yet this specific card is pinned active. */
    boolean hasCardPinnedActive(String cardId){
        return !interactive&&supported&&!keepActive&&cardOverride(cardId)==CardOverride.KEEP_ACTIVE;
    }
    /** Toggles this card's effective side-rail activity relative to the global setting. Returns new active state. */
    boolean toggleCardActive(String cardId){
        if(cardId==null||cardId.isEmpty()||interactive||!supported)return true;
        boolean currentlyActive=isCardKeptActive(cardId);
        if(currentlyActive){
            setCardOverride(cardId,keepActive?CardOverride.PAUSE:CardOverride.DEFAULT);
            return false;
        }
        setCardOverride(cardId,keepActive?CardOverride.DEFAULT:CardOverride.KEEP_ACTIVE);
        return true;
    }
    void forgetCard(String cardId){
        reportedPauses.remove(cardId);
        if(cardId!=null&&cardOverrides.remove(cardId)!=null)generation++;
    }
    // A failed handoff restores the old windows, sometimes on new displays.
    void finishDefinitionSwitch(boolean completed){
        if(completed)reportedPauses.clear();
        if(!completed||cardOverrides.isEmpty())return;
        cardOverrides.clear();
        generation++;
    }
    Request sync(List<Card> cards,boolean settled){
        Set<Integer> known=new HashSet<>();StringBuilder next=new StringBuilder();
        for(Card card:cards){
            next.append(card.id).append(':').append(card.primary).append(':').append(card.ready).append(':').append(card.pauseReady).append(':').append(cardOverride(card.id).ordinal()).append(':');
            for(int display:card.displays){known.add(display);next.append(display).append(',');}
            next.append('/');
            for(int display:card.readyDisplays){known.add(display);next.append(display).append(',');}
            next.append(';');
        }
        paused.retainAll(known);pausing.retainAll(known);resumeRequired.retainAll(known);
        if(!rejectedPauses.isEmpty())rejectedPauses.retainAll(known);
        String value=next.toString();if(!signature.equals(value)){signature=value;generation++;}
        for(Card card:cards)if(card.primary&&resumable(card)&&needsResume(card))return resumeRequest(card);
        if(!settled&&!interactive)return null;
        for(Card card:cards)if(isCardKeptActive(card.id)&&resumable(card)&&needsResume(card))return resumeRequest(card);
        for(Card card:cards)if(!card.primary&&!isCardKeptActive(card.id)&&eligible(card)&&card.pauseReady&&needsPause(card))return request(card,false);
        return null;
    }
    Request resume(Card card){
        long token=++generation;
        if(!resumable(card))return null;
        int[] targets=resumableDisplays(card);
        if(!isCardKeptActive(card.id)&&!card.primary||anyInactive(targets))return new Request(token,card.id,true,targets);
        return null;
    }
    static final class Completion {
        private final boolean current,refreshVisuals;
        Completion(boolean current,boolean refreshVisuals){this.current=current;this.refreshVisuals=refreshVisuals;}
        boolean current(){return current;}
        boolean refreshVisuals(){return refreshVisuals;}
    }
    Completion finish(Request request,boolean success){
        if(request==null)return new Completion(false,false);
        if(success&&!request.active)reportedPauses.remove(request.cardId);
        for(int display:request.displays){
            pausing.remove(display);
            if(success){
                rejectedPauses.remove(display);
                resumeRequired.remove(display);
                if(request.active)paused.remove(display);else paused.add(display);
            }else{
                resumeRequired.add(display);
                if(!request.active){
                    rejectedPauses.add(display);
                    paused.remove(display);
                }
            }
        }
        return new Completion(request.generation==generation,success);
    }
    boolean reportFailure(Request request){
        return request.active||reportedPauses.add(request.cardId);
    }
    boolean complete(Request request,boolean success){return finish(request,success).current();}
    boolean pendingPause(Request request,int display){
        return !request.active&&request.generation==generation&&pausing.contains(display);
    }
    void cancelUndispatchedPause(Request request){
        for(int display:request.displays)pausing.remove(display);
    }
    boolean isPaused(int display){return paused.contains(display);}
    boolean hasInactive(){return !paused.isEmpty()||!pausing.isEmpty()||!resumeRequired.isEmpty();}
    // A rejected pause may have rolled back to live. A confirmed rail pause must survive wake.
    boolean needsScreenOffPause(int display){return !paused.contains(display)&&!pausing.contains(display);}
    boolean inactive(int display){return paused.contains(display)||pausing.contains(display)||resumeRequired.contains(display);}
    void invalidate(){generation++;}
    void markResumeRequired(int display){
        if(display>0){
            pausing.remove(display);
            if(resumeRequired.add(display))generation++;
        }
    }
    void resumed(int display){if(paused.remove(display)|pausing.remove(display)|resumeRequired.remove(display)|rejectedPauses.remove(display))generation++;}
    void forget(int display){if(paused.remove(display)|pausing.remove(display)|resumeRequired.remove(display)|rejectedPauses.remove(display))generation++;}
    /** Clears stale/missing display state without invalidating a newer in-flight card selection. */
    void forgetQuietly(int display){paused.remove(display);pausing.remove(display);resumeRequired.remove(display);rejectedPauses.remove(display);}
    void remapDisplay(int oldDisplay,int newDisplay){
        if(oldDisplay<=0||newDisplay<=0||oldDisplay==newDisplay)return;
        boolean changed=false;
        if(paused.remove(oldDisplay)){paused.add(newDisplay);changed=true;}
        // Never leave an orphaned newDisplay in pausing: the in-flight Request still targets
        // oldDisplay, so clearing pausing lets the next sync() converge cleanly on newDisplay.
        if(pausing.remove(oldDisplay)){changed=true;}
        if(resumeRequired.remove(oldDisplay)){resumeRequired.add(newDisplay);changed=true;}
        if(rejectedPauses.remove(oldDisplay)){rejectedPauses.add(newDisplay);changed=true;}
        if(changed){signature="";generation++;}
    }
    private boolean eligible(Card card){return card!=null&&card.ready&&card.displays.length>0;}
    private boolean resumable(Card card){return card!=null&&resumableDisplays(card).length>0;}
    private int[] resumableDisplays(Card card){return card.ready?card.displays:card.readyDisplays;}
    private boolean anyInactive(int[] displays){for(int display:displays)if(inactive(display))return true;return false;}
    boolean needsResume(Card card){return card!=null&&anyInactive(resumableDisplays(card));}
    private boolean needsPause(Card card){
        boolean needed=false;
        for(int display:card.displays){
            if(!rejectedPauses.isEmpty()&&rejectedPauses.contains(display))return false;
            if(!inactive(display))needed=true;
        }
        return needed;
    }
    private Request resumeRequest(Card card){
        return new Request(++generation,card.id,true,resumableDisplays(card));
    }
    private Request request(Card card,boolean active){
        Request request=new Request(++generation,card.id,active,card.displays);
        if(!active)for(int display:request.displays)pausing.add(display);
        return request;
    }
}
