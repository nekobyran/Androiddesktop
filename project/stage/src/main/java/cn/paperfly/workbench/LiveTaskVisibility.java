package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Shell-only task visibility transactions for displays already validated by the engine. */
@SuppressLint({"PrivateApi","BlockedPrivateApi"})
final class LiveTaskVisibility implements LiveWindowActivity.Backend {
    private final LiveTaskCompat tasks;
    private final List<LiveTaskCompat.Root> handoffRoots;
    private final LiveTaskTransaction transactions;
    private final Object reclaimedToken;
    private final java.util.Map<Integer,? extends LiveWindowActivity.Window> windows;

    LiveTaskVisibility()throws Exception{
        this(null);
    }

    LiveTaskVisibility(Object reclaimedToken)throws Exception{
        this(reclaimedToken, null);
    }

    LiveTaskVisibility(Object reclaimedToken, List<LiveTaskCompat.Root> handoffRoots)throws Exception{
        this(reclaimedToken,handoffRoots,null);
    }

    LiveTaskVisibility(Object reclaimedToken, List<LiveTaskCompat.Root> handoffRoots,
            java.util.Map<Integer,? extends LiveWindowActivity.Window> windows)throws Exception{
        this.windows=windows;
        this.handoffRoots = handoffRoots;
        this.reclaimedToken = reclaimedToken;
        tasks = handoffRoots == null ? LiveTaskCompat.connect() : null;
        transactions = new LiveTaskTransaction();
    }

    @Override public List<LiveWindowActivity.Task> snapshot()throws Exception{
        List<LiveWindowActivity.Task> result=new ArrayList<>();
        for (LiveTaskCompat.Root root : handoffRoots != null ? handoffRoots : tasks.roots(true)) {
            result.add(new LiveWindowActivity.Task(
                    root.id, root.displayId, root.userId, root.token, root.focused, root.topActivity != null, root.visible, root.topActivity));
        }
        return result;
    }

    @Override public void apply(List<LiveWindowActivity.Task> tasks,boolean active,Set<Object> inputTokens)throws Exception{
        boolean transition=LiveCanvasPolicy.needsTaskRevealTransition(android.os.Build.MANUFACTURER,
                android.os.Build.DEVICE,android.os.Build.VERSION.SDK_INT);
        if(active&&transition){
            Object transaction=transactions.create();
            for(LiveWindowActivity.Task task:tasks)if(inputTokens.contains(task.token))
                transactions.setFocusableIfSupported(transaction,task.token,true);
            Set<Object> restored=null;
            if(windows!=null&&tasks.size()>1&&transactions.canReorder()){
                for(int i=0;i<tasks.size();i++){
                    List<LiveWindowActivity.Task> pair=LiveWindowActivity.PausedOverlay.pairAt(tasks,i);
                    if(pair==null)continue;
                    LiveWindowActivity.Window owner=windows.get(pair.get(0).display);
                    LiveWindowActivity.PausedOverlay saved=owner==null?null:owner.pausedOverlay();
                    Object front=saved==null?null:saved.restore(owner,pair);
                    if(front==null)continue;
                    // Reveal together so the caller cannot resume and dismiss its pending share.
                    if(restored==null)restored=new java.util.HashSet<>();
                    for(LiveWindowActivity.Task task:pair){
                        transactions.setHidden(transaction,task.token,false);
                        restored.add(task.token);
                    }
                    transactions.putFront(transaction,front);
                }
            }
            if(restored==null)transactions.apply(transaction);
            else transactions.applyTransition(transaction);
            for(LiveWindowActivity.Task task:tasks)
                if(restored==null||!restored.contains(task.token))transactions.show(task.token,true);
            Log.i("WorkbenchLive","VISIBILITY transition tasks="+tasks.size()+" inputTokens="+inputTokens.size());
            return;
        }
        Object transaction=transactions.create();
        for(LiveWindowActivity.Task task:tasks){
            transactions.setHidden(transaction,task.token,!active);
            if(inputTokens.contains(task.token))transactions.setFocusableIfSupported(transaction,task.token,active);
        }
        if (!active && matchesReclaimedTask(reclaimedToken, tasks)) {
            transactions.applyReclaimedPause(transaction, reclaimedToken);
        } else {
            transactions.apply(transaction);
        }
        if(!active&&transition&&windows!=null&&tasks.size()>1){
            for(int i=0;i<tasks.size();i++){
                List<LiveWindowActivity.Task> pair=LiveWindowActivity.PausedOverlay.pairAt(tasks,i);
                if(pair==null)continue;
                LiveWindowActivity.Window owner=windows.get(pair.get(0).display);
                if(owner!=null&&owner.isActive())
                    owner.rememberOverlay(LiveWindowActivity.PausedOverlay.capture(owner,pair));
            }
        }
        Log.i("WorkbenchLive","VISIBILITY active="+active+" tasks="+tasks.size()+" inputTokens="+inputTokens.size());
    }

    // inputTokens tracks focus changes. A verified task may have never received focus.
    static boolean matchesReclaimedTask(Object token, List<LiveWindowActivity.Task> tasks) {
        return token != null && tasks.size() == 1 && token.equals(tasks.get(0).token);
    }
}
