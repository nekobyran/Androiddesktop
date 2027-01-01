package cn.paperfly.workbench;

import java.util.ArrayDeque;

/** Waits for a consumed frame at or after the timestamp reported by the resize path. */
final class CanvasCommitQueue {
    private static final class Commit {
        final CanvasSize size;
        final long after;
        Commit(CanvasSize size,long after){this.size=size;this.after=after;}
    }
    private final ArrayDeque<Commit> pending=new ArrayDeque<>();
    private boolean interactionDeferred;
    private CanvasSize fittedNative;
    void add(CanvasSize size,long frameAfterNanos){
        fittedNative=null;
        pending.addLast(new Commit(size,frameAfterNanos));
    }
    boolean isEmpty(){return pending.isEmpty();}
    // An ordinary VD has already been resized by the service. A stable buffer, on the
    // other hand, may still contain a different viewport until the matching frame.
    // A static producer can submit its only resized buffer during the resize call,
    // before the stricter completion fence. Never stretch a pre-request buffer.
    boolean fitNative(CanvasSize requested,int bufferEdge,long startedNanos,long frameNanos){
        if(bufferEdge!=0||requested==null||requested==fittedNative
                ||!StageReenterPolicy.isVerifiedPostThresholdFrame(frameNanos,startedNanos)
                ||pending.size()!=1||pending.getFirst().size!=requested)return false;
        fittedNative=requested;
        return true;
    }
    boolean fitted(CanvasSize size){return size!=null&&size==fittedNative;}
    // Presentation may use the exact fitted native request. Its real frame is still pending.
    boolean blocksPresentation(CanvasSize requested){return requested!=null&&!fitted(requested);}
    CanvasSize ready(long frameNanos){
        CanvasSize size=null;
        while(!pending.isEmpty()&&frameNanos>=pending.peekFirst().after)size=pending.removeFirst().size;
        if(pending.isEmpty()){interactionDeferred=false;fittedNative=null;}
        return size;
    }

    // A static window can keep its last frame indefinitely. Release the UI wait without
    // treating that frame as a commit or dropping the eventual matching frame.
    boolean deferInteraction(){
        if(pending.isEmpty()||interactionDeferred)return false;
        interactionDeferred=true;
        return true;
    }

    // A failed close may interrupt a resize before its reply, after its fence was
    // queued, or while only the visual/input gate remains. Discard all three cases.
    boolean cancelForRecovery(boolean requested, boolean blocked){
        if(!requested&&!blocked&&pending.isEmpty())return false;
        clear();
        return true;
    }
    boolean interactionDeferred(){return interactionDeferred;}
    void clear(){pending.clear();interactionDeferred=false;fittedNative=null;}
}
