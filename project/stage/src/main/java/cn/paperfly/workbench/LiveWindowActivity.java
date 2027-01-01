package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Session-only live window activity coordination. No Android, UI or persistence dependencies. */
final class LiveWindowActivity {
    interface Window {
        int displayId();
        int userId();
        default boolean matchesRememberedTask(Task task) { return false; }
        default PausedOverlay pausedOverlay(){return null;}
        default void rememberOverlay(PausedOverlay overlay){}
        boolean isActive();
        void setActive(boolean active);
        Set<Object> inputTokens();
    }

    static final class Task {
        final int id,display,user;
        final Object token;
        final Object topComponent;
        final boolean focused;
        final boolean hasTopActivity, visible;
        Task(int id,int display,int user,Object token,boolean focused){
            this(id,display,user,token,focused,true);
        }
        Task(int id,int display,int user,Object token,boolean focused,boolean hasTopActivity){
            this(id,display,user,token,focused,hasTopActivity,true);
        }
        Task(int id,int display,int user,Object token,boolean focused,boolean hasTopActivity,boolean visible){
            this(id,display,user,token,focused,hasTopActivity,visible,null);
        }
        Task(int id,int display,int user,Object token,boolean focused,boolean hasTopActivity,boolean visible,Object topComponent){
            this.topComponent=topComponent;
            this.visible=visible;
            this.id=id;this.display=display;this.user=user;this.token=token;this.focused=focused;
            this.hasTopActivity=hasTopActivity;
        }
    }

    // HyperOS can move the visible receiver behind its caller when both roots
    // are hidden. Only restore a verified pair on this same owned display.
    static final class PausedOverlay {
        private final Task receiver;
        private PausedOverlay(Task receiver){this.receiver=receiver;}

        // A batch may span several displays. Visit each unambiguous pair once,
        // keeping the common single-display case allocation-free.
        static List<Task> pairAt(List<Task> roots,int index){
            Task first=roots.get(index);
            if(roots.size()==2)return index==0&&first.display==roots.get(1).display?roots:null;
            Task second=null;
            for(int i=0;i<roots.size();i++){
                Task candidate=roots.get(i);
                if(i==index||candidate.display!=first.display)continue;
                if(i<index||second!=null)return null;
                second=candidate;
            }
            return second==null?null:java.util.Arrays.asList(first,second);
        }

        static PausedOverlay capture(Window window,List<Task> roots){
            if(window==null||!window.isActive()||roots.size()!=2)return null;
            Task top=roots.get(0).visible?roots.get(0):roots.get(1);
            Task caller=top==roots.get(0)?roots.get(1):roots.get(0);
            if(!top.visible||caller.visible||top.topComponent==null||!pair(window,top,caller))return null;
            return new PausedOverlay(top);
        }

        Object restore(Window window,List<Task> roots){
            if(window==null||window.isActive()||roots.size()!=2)return null;
            Task first=roots.get(0),second=roots.get(1);
            if(first.visible||second.visible)return null;
            Task top=first.id==receiver.id?first:second;
            return top.id==receiver.id&&receiver.display==top.display&&receiver.user==top.user
                    &&receiver.token.equals(top.token)&&receiver.topComponent.equals(top.topComponent)
                    &&pair(window,top,top==first?second:first)?top.token:null;
        }

        private static boolean pair(Window window,Task top,Task caller){
            return top.display>0&&top.display==caller.display&&top.display==window.displayId()
                    &&top.user==caller.user&&top.user==window.userId()&&top.id!=caller.id
                    &&top.token!=null&&caller.token!=null&&!top.token.equals(caller.token)
                    &&top.hasTopActivity&&caller.hasTopActivity&&window.matchesRememberedTask(caller);
        }
    }

    interface Backend {
        List<Task> snapshot() throws Exception;
        void apply(List<Task> tasks,boolean active,Set<Object> inputTokens) throws Exception;
    }

    interface BackendFactory {
        Backend create() throws Exception;
    }

    interface CheckedOperation {
        void run() throws Exception;
    }

    static boolean hasActiveWindow(Iterable<? extends Window> windows) {
        for (Window window : windows) if (window.isActive()) return true;
        return false;
    }

    static boolean runInputIfActive(Map<Integer,? extends Window> windows,int displayId,
            CheckedOperation input) throws Exception{
        if(windows==null||input==null)return false;
        Window window=windows.get(displayId);
        if(window==null||!window.isActive())return false;
        input.run();
        return true;
    }

    static final class Result {
        final boolean success;
        final String detail;
        final boolean stateChanged;
        final int emptyDisplay;
        private final int[] resumed;
        private final int[] empty;
        private final int[] missing;
        private final int[] changed;
        Result(boolean success,String detail){this(success,detail,new int[0],new int[0],new int[0],new int[0],success,-1);}
        Result(boolean success,String detail,int[] resumed){this(success,detail,resumed,new int[0],new int[0],new int[0],success,-1);}
        Result(boolean success,String detail,int[] resumed,int[] empty,int[] missing,int[] changed,boolean stateChanged){
            this(success,detail,resumed,empty,missing,changed,stateChanged,-1);
        }
        Result(boolean success,String detail,int[] resumed,int[] empty,int[] missing,int[] changed,boolean stateChanged,int emptyDisplay){
            this.success=success;this.detail=detail;this.stateChanged=stateChanged;this.emptyDisplay=emptyDisplay;
            this.resumed=resumed==null?new int[0]:resumed.clone();
            this.empty=empty==null?new int[0]:empty.clone();
            this.missing=missing==null?new int[0]:missing.clone();
            this.changed=changed==null?new int[0]:changed.clone();
        }
        int[] resumedDisplays(){return resumed.clone();}
        int[] emptyDisplays(){return empty.clone();}
        int[] missingDisplays(){return missing.clone();}
        int[] changedDisplays(){return changed.clone();}
    }

    static Result runResumed(List<? extends Window> windows,int[] displayIds,BackendFactory backendFactory,
            CheckedOperation operation){
        if(windows==null||displayIds==null)return new Result(false,"窗口或显示器列表不可用");
        if(operation==null)return new Result(false,"画布调整操作不可用");
        Map<Integer,Window> owned=new HashMap<>();
        for(Window window:windows){
            if(window==null||owned.put(window.displayId(),window)!=null)return new Result(false,"自有显示器状态无效");
        }
        Set<Integer> requested=new LinkedHashSet<>();
        List<Integer> paused=new ArrayList<>();
        for(int display:displayIds){
            Window window=owned.get(display);
            if(display<=0||window==null)return new Result(false,"显示器不属于当前工作台："+display);
            if(!requested.add(display))return new Result(false,"显示器列表存在重复项："+display);
            if(!window.isActive())paused.add(display);
        }
        int[] resumed=new int[paused.size()];for(int i=0;i<resumed.length;i++)resumed[i]=paused.get(i);
        if(resumed.length>0){
            Result changed;
            try{changed=setActive(windows,resumed,true,backendFactory.create());}
            catch(Exception|LinkageError error){return new Result(false,"窗口状态事务不可用："+describe(error));}
            if(!changed.success)return new Result(false,changed.detail,new int[0],changed.emptyDisplays(),changed.missingDisplays(),new int[0],false,changed.emptyDisplay);
        }
        try{operation.run();}
        catch(Exception error){return new Result(false,describe(error),resumed);}
        return new Result(true,resumed.length==0?"窗口无需恢复":"已恢复 "+resumed.length+" 个显示器",resumed);
    }

    static final String EMPTY_DISPLAY_PREFIX = "显示器当前没有可操作的根任务：";

    /**
     * Resolves truly empty displays (zero root tasks). When the service returns any structured
     * emptyDisplays or missingDisplays array, never fall back to legacy detail-prefix parsing,
     * otherwise a display with a non-empty task missing topActivity would be misclassified as empty.
     */
    static int[] resolveEmptyDisplays(int[] explicitEmpty, int[] explicitMissing,
            String detail, int[] requestedDisplays) {
        if (requestedDisplays == null || requestedDisplays.length == 0) return new int[0];
        if (explicitEmpty != null || explicitMissing != null) {
            if (explicitEmpty == null || explicitEmpty.length == 0) return new int[0];
            int[] matched = new int[explicitEmpty.length];
            int count = 0;
            for (int id : explicitEmpty) {
                if (id <= 0) continue;
                for (int req : requestedDisplays) {
                    if (req == id) {
                        boolean seen = false;
                        for (int i = 0; i < count; i++) if (matched[i] == id) { seen = true; break; }
                        if (!seen) matched[count++] = id;
                        break;
                    }
                }
            }
            return count == matched.length ? matched : java.util.Arrays.copyOf(matched, count);
        }
        return parseLegacyEmptyDisplays(detail, requestedDisplays);
    }

    /**
     * Strict legacy fallback for older helpers that do not populate the structured emptyDisplays
     * array. Accepts only the exact missing-root prefix for a display present in requestedDisplays.
     */
    static int[] parseLegacyEmptyDisplays(String detail, int[] requestedDisplays) {
        if (detail == null || requestedDisplays == null || requestedDisplays.length == 0
                || !detail.startsWith(EMPTY_DISPLAY_PREFIX)) {
            return new int[0];
        }
        String tail = detail.substring(EMPTY_DISPLAY_PREFIX.length()).trim();
        if (tail.isEmpty()) return new int[0];
        int parsed;
        try {
            parsed = Integer.parseInt(tail);
        } catch (NumberFormatException ignored) {
            return new int[0];
        }
        if (parsed <= 0) return new int[0];
        for (int display : requestedDisplays) {
            if (display == parsed) return new int[]{parsed};
        }
        return new int[0];
    }

    static Result restoreForBackground(List<? extends Window> windows,Backend backend){
        if(windows==null||backend==null)return new Result(false,"窗口事务不可用");
        List<Window> paused=new ArrayList<>();
        for(Window window:windows){
            if(window==null)return new Result(false,"自有显示器状态无效");
            if(!window.isActive())paused.add(window);
        }
        if(paused.isEmpty())return new Result(true,"没有暂停窗口需要后台恢复");
        int[] displays=new int[paused.size()];
        for(int i=0;i<displays.length;i++)displays[i]=paused.get(i).displayId();
        return setActive(paused,displays,true,backend,false,false,null,true);
    }

    static Result resumeAfterHandoff(Window target, Object incomingToken, Backend backend) {
        // Only grant the incoming task input for this transaction. It may be a short-lived
        // relay. Tokens already managed by the window still belong to its pause lifecycle.
        boolean temporary = incomingToken != null && target.inputTokens().add(incomingToken);
        try {
            return setActive(java.util.Collections.singletonList(target),
                    new int[]{target.displayId()}, true, backend);
        } finally {
            if (temporary) target.inputTokens().remove(incomingToken);
        }
    }

    static Result reapplyActive(List<? extends Window> windows,int[] displayIds,boolean active,Backend backend){
        return setActive(windows,displayIds,active,backend,true,true,null,false);
    }

    static Result setActive(List<? extends Window> windows,int[] displayIds,boolean active,Backend backend){
        return setActive(windows,displayIds,active,backend,true,false,null,false);
    }

    static Result resume(List<? extends Window> windows, int[] displayIds, Backend backend,
                         Runnable reclaimDisplacedTasks) {
        return setActive(windows, displayIds, true, backend, true, false, reclaimDisplacedTasks, false);
    }

    // Only bypass displacement checks for a complete, unambiguous snapshot. No IPC or
    // mutation may intervene between this check and the ordinary ownership validation.
    private static boolean hasRememberedRoots(List<Window> windows, List<Task> snapshot) {
        if (snapshot == null) return false;
        for (Window window : windows) {
            int display = window.displayId();
            boolean found = false;
            for (Task task : snapshot) {
                if (task == null || task.display != display) continue;
                if (found || task.id < 0 || task.token == null || !task.hasTopActivity
                        || task.user != window.userId()
                        || !window.matchesRememberedTask(task)) return false;
                found = true;
            }
            if (!found) return false;
        }
        return true;
    }

    private static List<Task> snapshotForResume(List<Window> windows, Backend backend,
                                                 Runnable reclaimDisplacedTasks) throws Exception {
        try {
            List<Task> current = backend.snapshot();
            if (hasRememberedRoots(windows, current)) return current;
        } catch (Exception | LinkageError unavailable) {
            // Fall back to the existing per-display checks, then require a new snapshot.
        }
        reclaimDisplacedTasks.run();
        return backend.snapshot();
    }

    private static Result setActive(List<? extends Window> windows,int[] displayIds,boolean active,Backend backend,
            boolean updatePreference,boolean force,Runnable reclaimDisplacedTasks,boolean skipEmpty){
        if(windows==null||backend==null)return new Result(false,"窗口事务不可用");
        if(displayIds==null||displayIds.length==0)return new Result(false,"显示器列表不能为空");
        Map<Integer,Window> owned=new HashMap<>();
        for(Window window:windows){
            if(window==null||owned.put(window.displayId(),window)!=null)return new Result(false,"自有显示器状态无效");
        }
        Set<Integer> requested=new LinkedHashSet<>();
        List<Window> selectedWindows=new ArrayList<>();
        for(int display:displayIds){
            Window window=owned.get(display);
            if(display<=0||window==null)return new Result(false,"显示器不属于当前工作台："+display);
            if(!requested.add(display))return new Result(false,"显示器列表存在重复项："+display);
            selectedWindows.add(window);
        }
        List<Task> snapshot;
        try{snapshot=reclaimDisplacedTasks==null?backend.snapshot()
                :snapshotForResume(selectedWindows,backend,reclaimDisplacedTasks);}
        catch(Exception|LinkageError error){return new Result(false,"无法核实当前根任务："+describe(error));}
        List<Task> selectedTasks=new ArrayList<>();
        Set<Integer> populated=new LinkedHashSet<>();
        Set<Integer> livePopulated=new LinkedHashSet<>();
        if(snapshot!=null)for(Task task:snapshot){
            if(task==null||!requested.contains(task.display))continue;
            Window owner=owned.get(task.display);
            if(task.id<0||task.token==null)return new Result(false,"显示器根任务身份无效："+task.display);
            if(task.user!=owner.userId())return new Result(false,"显示器根任务用户不匹配："+task.display);
            selectedTasks.add(task);populated.add(task.display);
            if(task.hasTopActivity)livePopulated.add(task.display);
        }
        List<Integer> missingList=null;
        List<Integer> emptyList=null;
        for(int display:requested){
            boolean hasRoot=populated.contains(display);
            boolean ok=active?livePopulated.contains(display):hasRoot;
            if(!hasRoot){
                if(emptyList==null)emptyList=new ArrayList<>();
                emptyList.add(display);
            }
            if(!ok){
                if(missingList==null)missingList=new ArrayList<>();
                missingList.add(display);
            }
        }
        if(missingList!=null){
            if(!skipEmpty){
                int[] empty=emptyList==null?new int[0]:new int[emptyList.size()];
                if(emptyList!=null)for(int i=0;i<empty.length;i++)empty[i]=emptyList.get(i);
                int[] missing=new int[missingList.size()];
                for(int i=0;i<missing.length;i++)missing[i]=missingList.get(i);
                int singleEmpty=active&&requested.size()==1&&empty.length==1&&snapshot!=null&&!snapshot.isEmpty()
                        ?empty[0]:-1;
                return new Result(false,EMPTY_DISPLAY_PREFIX+missing[0],new int[0],empty,missing,new int[0],false,singleEmpty);
            }
            List<Window> surviving=new ArrayList<>();
            for(Window window:selectedWindows)if(populated.contains(window.displayId()))surviving.add(window);
            if(surviving.isEmpty())return new Result(true,"暂停窗口当前没有需要恢复的根任务",
                    new int[0],new int[0],new int[0],new int[0],false);
            selectedWindows=surviving;
        }
        for(Task task:selectedTasks)if(task.focused)
            owned.get(task.display).inputTokens().add(task.token);
        List<Integer> changedList=new ArrayList<>(selectedWindows.size());
        Set<Object> inputTokens=new LinkedHashSet<>();
        for(Window window:selectedWindows){
            if(window.isActive()!=active)changedList.add(window.displayId());
            inputTokens.addAll(window.inputTokens());
        }
        boolean unchanged=changedList.isEmpty();
        // A relay can finish between handoff and the host's resume. Visibility also
        // reflects occlusion, so reassert the reveal without reordering any roots.
        if(unchanged && active && !force){
            for(Task task:selectedTasks)if(!task.visible){force=true;break;}
        }
        if(unchanged&&!force)return new Result(true,active?"窗口已经处于恢复状态":"窗口已经处于暂停状态",
                new int[0],new int[0],new int[0],new int[0],false);
        try{backend.apply(selectedTasks,active,inputTokens);}
        catch(Exception|LinkageError error){
            String detail=(active?"恢复窗口失败：":"暂停窗口失败：")+describe(error);
            try{
                backend.apply(selectedTasks,true,inputTokens);
                List<Integer> compensated=new ArrayList<>(selectedWindows.size());
                for(Window window:selectedWindows){
                    if(!window.isActive())compensated.add(window.displayId());
                    if(updatePreference)window.setActive(true);
                }
                int[] compensatedArray=new int[compensated.size()];
                for(int i=0;i<compensatedArray.length;i++)compensatedArray[i]=compensated.get(i);
                return new Result(false,detail+"；已恢复可见和输入",
                        new int[0],new int[0],new int[0],compensatedArray,compensatedArray.length>0);
            }catch(Exception|LinkageError cleanup){
                if(updatePreference)for(Window window:selectedWindows)window.setActive(false);
                return new Result(false,detail+"；恢复可见和输入失败："+describe(cleanup));
            }
        }
        if(updatePreference)for(Window window:selectedWindows)window.setActive(active);
        int[] changedArray=new int[changedList.size()];
        for(int i=0;i<changedArray.length;i++)changedArray[i]=changedList.get(i);
        return new Result(true,(active?"已恢复 ":"已暂停 ")+selectedWindows.size()+" 个显示器，共 "
                +selectedTasks.size()+" 个根任务",new int[0],new int[0],new int[0],changedArray,!unchanged);
    }

    private static String describe(Throwable error){
        Throwable cause=error;
        while(cause.getCause()!=null)cause=cause.getCause();
        return cause.toString();
    }
}
