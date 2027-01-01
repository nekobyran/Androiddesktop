package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/** Shell adapter for returning only tasks currently on this session's owned displays. */
@SuppressLint({"PrivateApi","BlockedPrivateApi"})
final class LiveTaskHandoff implements TaskHandoff.Backend {
    interface ForegroundMover {
        boolean moveTaskToFront(int taskId) throws Exception;
    }
    interface ForegroundVerifier {
        LiveTaskCompat.Root verifyOnMainDisplay(TaskHandoff.Task task) throws Exception;
    }
    interface PackageResolver {
        String packageName(LiveTaskCompat.Root root);
    }

    private static final PackageResolver ANDROID_PACKAGE_RESOLVER =
            root -> root != null && root.baseActivity != null ? root.baseActivity.getPackageName() : null;

    private final LiveTaskCompat tasks;
    private final LiveTaskTransaction transactions;
    private final ForegroundMover foregroundMover;
    private final PackageResolver packageResolver;
    private final LiveTaskTransaction.Logger logger;
    private final java.util.Set<Object> focusedTokens=new java.util.HashSet<>();
    private final java.util.Set<Object> pausedInput=new java.util.HashSet<>();
    private final java.util.Set<Object> topInsetTokens=new java.util.HashSet<>();
    private List<LiveTaskCompat.Root> observedRoots=Collections.emptyList();

    /** Releasing a display with a live pinned task can put that task above Home. */
    static final class PinnedTaskBlocked extends IllegalStateException {
        PinnedTaskBlocked(Throwable cause){
            super(LiveStageCleanup.PINNED_TASK_BLOCKED,cause);
        }
    }
    private LiveTaskHandoff()throws Exception{
        this(LiveTaskCompat.connect(),new LiveTaskTransaction(),
                LiveTaskHandoff::moveTaskToFrontViaActivityManager,
                ANDROID_PACKAGE_RESOLVER,LiveTaskTransaction.ANDROID_LOGGER);
    }
    LiveTaskHandoff(LiveTaskCompat tasks,LiveTaskTransaction transactions,
            ForegroundMover foregroundMover,PackageResolver packageResolver,
            LiveTaskTransaction.Logger logger){
        this.tasks=tasks;
        this.transactions=transactions;
        this.foregroundMover=foregroundMover;
        this.packageResolver=packageResolver!=null?packageResolver:ANDROID_PACKAGE_RESOLVER;
        this.logger=logger!=null?logger:LiveTaskTransaction.ANDROID_LOGGER;
    }
    static void returnBehind(Map<Integer,Integer> ownedDisplays)throws Exception{
        returnBehind(ownedDisplays,Collections.emptySet());
    }
    static void returnBehind(Map<Integer,Integer> ownedDisplays,java.util.Set<Object> inputTokens)throws Exception{
        LiveTaskHandoff backend=new LiveTaskHandoff();backend.focusedTokens.addAll(inputTokens);
        TaskHandoff.returnBehind(ownedDisplays,backend);
    }
    static void returnTasksBehind(List<TaskHandoff.Task> verifiedTasks)throws Exception{
        if(verifiedTasks==null||verifiedTasks.isEmpty())return;
        LiveTaskHandoff backend=new LiveTaskHandoff();
        TaskHandoff.returnVerifiedTasksBehind(verifiedTasks,backend);
    }
    static TaskHandoff.ForegroundResult openOnPhysicalDisplay(int displayId,int expectedUserId,String expectedPackage,
            int expectedTaskId,Object expectedToken,java.util.Set<Object> inputTokens,
            Predicate<LiveTaskCompat.Root> visibleStage)throws Exception{
        return openOnPhysicalDisplay(displayId,expectedUserId,expectedPackage,expectedTaskId,expectedToken,
                inputTokens,new LiveTaskHandoff(),visibleStage);
    }
    static TaskHandoff.ForegroundResult openOnPhysicalDisplay(int displayId,int expectedUserId,String expectedPackage,
            int expectedTaskId,Object expectedToken,java.util.Set<Object> inputTokens,
            LiveTaskHandoff backend)throws Exception{
        return openOnPhysicalDisplay(displayId,expectedUserId,expectedPackage,expectedTaskId,expectedToken,
                inputTokens,backend,null);
    }
    static TaskHandoff.ForegroundResult openOnPhysicalDisplay(int displayId,int expectedUserId,String expectedPackage,
            int expectedTaskId,Object expectedToken,java.util.Set<Object> inputTokens,
            LiveTaskHandoff backend,Predicate<LiveTaskCompat.Root> visibleStage)throws Exception{
        if(inputTokens!=null)backend.focusedTokens.addAll(inputTokens);
        return TaskHandoff.handoffToMainForeground(displayId,expectedUserId,expectedTaskId,expectedToken,
                new TaskHandoff.ForegroundBackend(){
                    private LiveTaskCompat.Root stage;
                    @Override public List<TaskHandoff.Task> snapshot()throws Exception{
                        List<TaskHandoff.Task> result=new ArrayList<>();
                        for(LiveTaskCompat.Root root:backend.tasks.roots(true)){
                            if(root.displayId!=displayId)continue;
                            String pkg=backend.packageNameOf(root);
                            if(expectedPackage!=null&&!expectedPackage.equals(pkg))continue;
                            if(root.focused&&root.token!=null)backend.focusedTokens.add(root.token);
                            if(root.token!=null&&(LiveTaskTransaction.hasTrackedTopInset(root.token)
                                    ||(pkg!=null&&LiveCanvasPolicy.needsSyntheticStatusBarInset(
                                            android.os.Build.MANUFACTURER,
                                            android.os.Build.VERSION.SDK_INT,
                                            pkg)))){
                                backend.topInsetTokens.add(root.token);
                            }
                            result.add(new TaskHandoff.Task(root.id,root.displayId,root.userId,root.token));
                        }
                        return result;
                    }
                    @Override public void prepareForForeground(TaskHandoff.Task task)throws Exception{
                        backend.clearSyntheticTopInsets(Collections.singletonList(task));
                    }
                    @Override public void moveToMain(TaskHandoff.Task task)throws Exception{
                        stage=backend.moveToMainForForeground(task,expectedPackage,visibleStage);
                    }
                    @Override public void bringToFront(TaskHandoff.Task task)throws Exception{
                        backend.bringTaskToFront(task,expectedPackage,stage);
                    }
                });
    }

    interface StageVerifier {
        /** Returns null if the expected Stage task disappeared or changed identity; otherwise its latest Root. */
        LiveTaskCompat.Root verifyStageOnMainDisplay() throws Exception;
    }

    interface Sleeper {
        void sleep(long millis);
    }

    static boolean bringHostStageToFront(int stageTaskId,Object stageToken,
            StageVerifier verifier)throws Exception{
        return bringHostStageToFront(stageTaskId,stageToken,new LiveTaskTransaction(),
                LiveTaskHandoff::moveTaskToFrontViaActivityManager,verifier,
                LiveTaskTransaction.ANDROID_LOGGER,android.os.SystemClock::sleep);
    }

    static boolean bringHostStageToFront(int stageTaskId,Object stageToken,
            LiveTaskTransaction transactions,ForegroundMover mover,StageVerifier verifier,
            LiveTaskTransaction.Logger logger,Sleeper sleeper){
        if(stageTaskId<0||verifier==null)return false;
        LiveTaskCompat.Root stage;
        try{
            stage=verifier.verifyStageOnMainDisplay();
        }catch(Exception|LinkageError error){
            if(logger!=null)logger.warn("Stage hot-return verify failed task="+stageTaskId,error);
            return false;
        }
        if(stage==null)return false;
        if(stage.visible&&stage.focused)return true;
        if(stageToken!=null&&transactions!=null&&transactions.canReorder()){
            try{
                Object transaction=transactions.create();
                transactions.setHidden(transaction,stageToken,false);
                transactions.setFocusableIfSupported(transaction,stageToken,true);
                transactions.putFront(transaction,stageToken);
                transactions.apply(transaction);
            }catch(Exception|LinkageError error){
                if(logger!=null)logger.warn("Stage hot-return reorder failed task="+stageTaskId,error);
            }
            LiveTaskCompat.Root afterWct=awaitStageFront(verifier,sleeper);
            if(afterWct==null)return false;
            if(afterWct.visible&&afterWct.focused)return true;
        }
        if(mover!=null){
            try{
                LiveTaskCompat.Root preAm=verifier.verifyStageOnMainDisplay();
                if(preAm==null)return false;
                if(preAm.visible&&preAm.focused)return true;
                if(!mover.moveTaskToFront(stageTaskId))return false;
            }catch(Exception|LinkageError error){
                if(logger!=null)logger.warn("Stage hot-return AM.moveTaskToFront failed task="+stageTaskId,error);
                return false;
            }
            LiveTaskCompat.Root afterAm=awaitStageFront(verifier,sleeper);
            return afterAm!=null&&afterAm.visible&&afterAm.focused;
        }
        return false;
    }

    private static LiveTaskCompat.Root awaitStageFront(StageVerifier verifier,Sleeper sleeper){
        LiveTaskCompat.Root last=null;
        for(int attempt=0;attempt<3;attempt++){
            try{
                last=verifier.verifyStageOnMainDisplay();
            }catch(Exception|LinkageError ignored){
                return null;
            }
            if(last==null||(last.visible&&last.focused))return last;
            if(attempt+1<3&&sleeper!=null)sleeper.sleep(15L);
        }
        return last;
    }
    @Override public List<TaskHandoff.Task> snapshot()throws Exception{
        List<TaskHandoff.Task> result=new ArrayList<>();
        observedRoots=tasks.roots(true);
        for (LiveTaskCompat.Root root : observedRoots) {
            // A focused task is known to be focusable; don't overwrite an unknown task setting.
            if (root.focused && root.token != null) focusedTokens.add(root.token);
            String pkg = packageNameOf(root);
            if (root.token != null && (LiveTaskTransaction.hasTrackedTopInset(root.token)
                    || (pkg != null && LiveCanvasPolicy.needsSyntheticStatusBarInset(
                            android.os.Build.MANUFACTURER,
                            android.os.Build.VERSION.SDK_INT,
                            pkg)))) {
                topInsetTokens.add(root.token);
            }
            result.add(new TaskHandoff.Task(root.id, root.displayId, root.userId, root.token));
        }
        return result;
    }
    private boolean wasPinned(TaskHandoff.Task task){
        LiveTaskCompat.Root previous=find(observedRoots,task);
        return previous!=null&&task.display>0&&previous.displayId==task.display
                &&previous.userId==task.user&&isPinned(previous);
    }
    @Override public void hide(List<TaskHandoff.Task> tasks)throws Exception{
        // Check capabilities after selecting owned tasks. Even a failure before the
        // PiP exit transaction must keep a known pinned task on its original display.
        try{
            if(!transactions.canReorder())throw new NoSuchMethodException("WindowContainerTransaction.reorder");
            apply(tasks,true,false);
            clearSyntheticTopInsets(tasks);
        }catch(Exception|LinkageError failure){
            for(TaskHandoff.Task task:tasks)if(wasPinned(task))throw new PinnedTaskBlocked(failure);
            throw failure;
        }
        // In a batch, resolve known PiP blockers before moving any peers. A snapshot is
        // only a hint. Recheck the token, user and display on the live root before exit.
        if(tasks.size()>1)for(TaskHandoff.Task task:tasks){
            if(!wasPinned(task))continue;
            try{
                LiveTaskCompat.Root current=find(task);
                if(current==null)continue;
                if(current.displayId!=task.display||current.userId!=task.user)throw new PinnedTaskBlocked(null);
                if(isPinned(current))leavePinned(task);
            }catch(PinnedTaskBlocked blocked){throw blocked;}
            catch(Exception|LinkageError failure){throw new PinnedTaskBlocked(failure);}
        }
    }
    private void clearSyntheticTopInsets(List<TaskHandoff.Task> tasks) throws IllegalStateException {
        if(topInsetTokens.isEmpty())return;
        int insetType=LiveTaskTransaction.defaultStatusBarsInsetType();
        Object owner=LiveTaskTransaction.sharedInsetsOwner();
        for(TaskHandoff.Task task:tasks){
            if(task.token!=null&&topInsetTokens.contains(task.token)){
                boolean tracked=LiveTaskTransaction.hasTrackedTopInset(task.token);
                boolean cleared=transactions.clearTaskTopInset(
                        task.token,
                        owner,
                        LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                        insetType,
                        task.display,
                        task.id);
                if(!cleared){
                    cleared=transactions.clearTaskTopInset(
                            task.token,
                            owner,
                            LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                            insetType,
                            task.display,
                            task.id);
                }
                if(cleared){
                    topInsetTokens.remove(task.token);
                }else if(tracked){
                    throw new IllegalStateException("交还物理屏前未能清除任务顶部状态栏占位 task=" + task.id);
                }
            }
        }
    }
    private void clearTrackedTopInsetIfNeeded(LiveTaskCompat.Root current){
        if(current.token!=null&&LiveTaskTransaction.hasTrackedTopInset(current.token)){
            boolean cleared=transactions.clearTaskTopInset(
                    current.token,
                    LiveTaskTransaction.sharedInsetsOwner(),
                    LiveCanvasPolicy.SYNTHETIC_STATUS_BAR_INSET_INDEX,
                    LiveTaskTransaction.defaultStatusBarsInsetType(),
                    current.displayId,
                    current.id);
            if(!cleared){
                throw new IllegalStateException("交还物理屏前未能清除任务顶部状态栏占位 task=" + current.id);
            }
            topInsetTokens.remove(current.token);
        }
    }
    private static boolean isPinned(LiveTaskCompat.Root task){
        try{return task.windowingMode()==LiveLaunchPolicy.WINDOWING_MODE_PINNED;}
        catch(ReflectiveOperationException|RuntimeException|LinkageError unavailable){return false;}
    }
    private LiveTaskCompat.Root leavePinned(TaskHandoff.Task task){
        Throwable rejected=null;
        try{
            if(!transactions.exitPictureInPicture(task.token,false))
                rejected=new UnsupportedOperationException("PiP exit unavailable");
        }catch(ReflectiveOperationException|RuntimeException|LinkageError failure){
            rejected=failure;
        }
        // Some systems dissolve the root even when the call reports failure. Only
        // the original token may be moved. An unverifiable result cannot authorize release.
        LiveTaskCompat.Root current;
        boolean pinned;
        try{
            current=find(task);
            if(current==null)return null;
            pinned=current.windowingMode()==LiveLaunchPolicy.WINDOWING_MODE_PINNED;
        }catch(Exception|LinkageError failure){throw new PinnedTaskBlocked(failure);}
        if(current.userId!=task.user||pinned)throw new PinnedTaskBlocked(rejected);
        if(current.displayId==0)return null;
        if(current.displayId!=task.display||rejected!=null)throw new PinnedTaskBlocked(rejected);
        return current;
    }
    @Override public void moveToMain(TaskHandoff.Task task)throws Exception{
        // Resolve immediately before moving; a stale task ID alone is not authority.
        LiveTaskCompat.Root current=null;
        try{
            current=find(task);
            if(current==null)return;
            if(current.displayId!=task.display||current.userId!=task.user)throw new IllegalStateException("交还前任务归属已变化");
            clearTrackedTopInsetIfNeeded(current);
        }catch(Exception|LinkageError failure){
            if(wasPinned(task)||(current!=null&&current.displayId==task.display
                    &&current.userId==task.user&&isPinned(current)))throw new PinnedTaskBlocked(failure);
            throw failure;
        }
        // A pinned task remains above Home even after reorder(false). Exit PiP while still
        // hidden on the owned display. This may dissolve the root into its former parent.
        if(task.display>0&&isPinned(current)){
            current=leavePinned(task);
            if(current==null)return;
        }
        tasks.moveRootToDisplay(current,0);
        current=find(task);
        if(current!=null&&current.displayId!=0)throw new IllegalStateException("系统未交还应用任务");
    }
    private LiveTaskCompat.Root moveToMainForForeground(TaskHandoff.Task task,String expectedPackage,
            Predicate<LiveTaskCompat.Root> visibleStage)throws Exception{
        List<LiveTaskCompat.Root> roots=tasks.roots();
        LiveTaskCompat.Root stage=null;
        if(visibleStage!=null){
            for(LiveTaskCompat.Root root:roots){
                if(root.displayId==0&&root.visible&&root.token!=null&&visibleStage.test(root)){
                    stage=root;
                    break;
                }
            }
        }
        // Resolve once right before moving and fail closed on disappearance, identity drift, or wrong display.
        LiveTaskCompat.Root current=verifyForegroundTask(roots,
                task,
                task.display,
                expectedPackage,
                "移出前未找到应用任务",
                "移出前任务归属已变化",
                "移出前任务归属已变化");
        clearTrackedTopInsetIfNeeded(current);
        tasks.moveRootToDisplay(current,0);
        return stage;
    }
    private LiveTaskCompat.Root verifyForegroundTask(List<LiveTaskCompat.Root> roots,TaskHandoff.Task expected,int expectedDisplayId,
            String expectedPackage,String missingMessage,String mismatchMessage,
            String wrongDisplayMessage)throws Exception{
        LiveTaskCompat.Root current=find(roots,expected);
        if(current==null)throw new IllegalStateException(missingMessage);
        if(current.id!=expected.id
                ||!Objects.equals(current.token,expected.token)
                ||current.userId!=expected.user
                ||!matchesExpectedPackage(current,expectedPackage)){
            throw new IllegalStateException(mismatchMessage);
        }
        if(current.displayId!=expectedDisplayId){
            throw new IllegalStateException(wrongDisplayMessage);
        }
        return current;
    }
    private String packageNameOf(LiveTaskCompat.Root root){
        return packageResolver.packageName(root);
    }
    private boolean matchesExpectedPackage(LiveTaskCompat.Root root,String expectedPackage){
        if(expectedPackage==null)return true;
        return expectedPackage.equals(packageNameOf(root));
    }
    private LiveTaskCompat.Root find(TaskHandoff.Task expected)throws Exception{
        return find(tasks.roots(),expected);
    }
    private static LiveTaskCompat.Root find(List<LiveTaskCompat.Root> roots,TaskHandoff.Task expected){
        if(expected==null||expected.id<0||expected.token==null)return null;
        for(LiveTaskCompat.Root task:roots)if(task.id==expected.id&&Objects.equals(task.token,expected.token))return task;
        return null;
    }
    @Override public void restoreBehind(List<TaskHandoff.Task> tasks)throws Exception{
        if(!transactions.canReorder())return; // hide() rejected the batch before touching visibility.
        try{restoreBatch(tasks);}
        catch(Exception batchFailure){
            // A disappearing task/vendor transaction failure must not leave its peers hidden.
            for(TaskHandoff.Task task:tasks)try{restoreBatch(Collections.singletonList(task));}
            catch(Exception retryFailure){
                try{apply(Collections.singletonList(task),false,false);}
                catch(Exception visibilityFailure){batchFailure.addSuppressed(visibilityFailure);}
                batchFailure.addSuppressed(retryFailure);
            }
            throw batchFailure;
        }
    }
    private void restoreBatch(List<TaskHandoff.Task> tasks)throws Exception{
        // Order behind the host while still hidden first, then restore visibility so
        // wallpaper-backed hosts never flash the returning task on display 0.
        apply(tasks,true,true);
        apply(tasks,false,true);
    }
    private void apply(List<TaskHandoff.Task> tasks,boolean hidden,boolean behind)throws Exception{
        Object transaction=transactions.create();
        for(TaskHandoff.Task task:tasks){
            if(behind)transactions.putBehind(transaction,task.token);
            transactions.setHidden(transaction,task.token,hidden);
            // Keep the departing task unable to reclaim input during reparenting. An area-only
            // restriction is lost as soon as the task moves out, which can resurrect fallback IME.
            // Restore focusability together with background order and visibility, even on failure.
            if(hidden&&focusedTokens.contains(task.token))pausedInput.add(task.token);
            if(pausedInput.contains(task.token))transactions.setFocusableIfSupported(transaction,task.token,!hidden);
        }
        transactions.apply(transaction);
        logger.info("HANDOFF "+(hidden?"hide":behind?"behind-and-show":"show")+" tasks="+tasks.size());
    }
    // Only the Stage verified immediately before this handoff may be ordered beneath the app.
    // Both snapshots already belong to the normal move/verify sequence.
    private static Object returnTarget(List<LiveTaskCompat.Root> roots,LiveTaskCompat.Root stage,
            TaskHandoff.Task app){
        if(stage==null)return null;
        Object token=null;
        for(LiveTaskCompat.Root root:roots){
            if(root.displayId!=0)continue;
            if(root.id==stage.id&&root.userId==stage.userId&&stage.token.equals(root.token)
                    &&Objects.equals(stage.topActivity,root.topActivity)){
                token=root.token;
            }else if(root.visible&&root.focused&&root.id!=app.id){
                return null;
            }
        }
        return token;
    }
    private void bringTaskToFront(TaskHandoff.Task task,String expectedPackage,LiveTaskCompat.Root stage)throws Exception{
        // Confirm the exact verified task landed on display 0 after moveToMain submitted the move,
        // before applying any foreground transaction or AM call. Running inside bringToFront keeps
        // committed-but-unconfirmed failures inside TaskHandoff's recovery boundary.
        List<LiveTaskCompat.Root> roots=tasks.roots();
        verifyForegroundTask(roots,
                task,
                0,
                expectedPackage,
                "移出后应用任务已消失或身份变化",
                "移出后任务归属已变化",
                "系统未将应用任务移至原屏幕");
        bringTaskToFront(task,transactions,returnTarget(roots,stage,task),
                verified->verifyForegroundTask(tasks.roots(),
                        verified,
                        0,
                        expectedPackage,
                        "置顶前应用任务已消失或身份变化",
                        "置顶前任务归属已变化",
                        "置顶前应用任务已不在原屏幕"),
                foregroundMover,
                logger);
    }
    static void bringTaskToFront(TaskHandoff.Task task,LiveTaskTransaction transactions,
            ForegroundMover mover,LiveTaskTransaction.Logger logger)throws Exception{
        bringTaskToFront(task,transactions,null,mover,logger);
    }
    static void bringTaskToFront(TaskHandoff.Task task,LiveTaskTransaction transactions,
            ForegroundVerifier preAmVerifier,ForegroundMover mover,LiveTaskTransaction.Logger logger)throws Exception{
        bringTaskToFront(task,transactions,null,preAmVerifier,mover,logger);
    }
    private static void bringTaskToFront(TaskHandoff.Task task,LiveTaskTransaction transactions,Object stageToken,
            ForegroundVerifier preAmVerifier,ForegroundMover mover,LiveTaskTransaction.Logger logger)throws Exception{
        boolean reordered=false;
        Exception txFailure=null;
        try{
            Object transaction=transactions.create();
            transactions.setHidden(transaction,task.token,false);
            transactions.setFocusableIfSupported(transaction,task.token,true);
            boolean requestedReorder=false;
            if(transactions.canReorder()){
                // One atomic order change. Never raise Stage alone, including on the AM fallback.
                if(stageToken!=null)transactions.putFront(transaction,stageToken);
                transactions.putFront(transaction,task.token);
                requestedReorder=true;
            }
            transactions.apply(transaction);
            reordered=requestedReorder;
        }catch(Exception|LinkageError error){
            txFailure=error instanceof Exception?(Exception)error:new RuntimeException(error);
            logger.warn("Foreground transaction failed task="+task.id,error);
        }
        boolean movedToFront=false;
        Exception amFailure=null;
        if(mover!=null){
            boolean alreadyFront=false;
            if(preAmVerifier!=null){
                try{
                    LiveTaskCompat.Root current=preAmVerifier.verifyOnMainDisplay(task);
                    // A second moveToFront after the system has already started our
                    // reveal can enqueue a separate TO_FRONT over the just-shown app.
                    alreadyFront=reordered&&stageToken!=null&&current.visible&&current.focused;
                }catch(Exception|LinkageError error){
                    Exception identityFailure=error instanceof Exception?(Exception)error:new RuntimeException(error);
                    if(txFailure!=null)identityFailure.addSuppressed(txFailure);
                    logger.warn("Foreground task identity stale before AM.moveTaskToFront task="+task.id,identityFailure);
                    throw identityFailure;
                }
            }
            try{
                if(!alreadyFront)movedToFront=mover.moveTaskToFront(task.id);
            }catch(Exception|LinkageError error){
                amFailure=error instanceof Exception?(Exception)error:new RuntimeException(error);
                if(!reordered)logger.warn("AM.moveTaskToFront failed task="+task.id,error);
            }
        }
        if(!movedToFront&&!reordered){
            if(amFailure!=null){
                if(txFailure!=null)amFailure.addSuppressed(txFailure);
                throw amFailure;
            }
            if(txFailure!=null)throw txFailure;
            throw new IllegalStateException("未能将应用置顶到原屏幕");
        }
        logger.info("HANDOFF foreground task="+task.id
                +" reordered="+reordered+" returnToStage="+(reordered&&stageToken!=null)+" moveTaskToFront="+movedToFront);
    }
    private static boolean moveTaskToFrontViaActivityManager(int taskId)throws Exception{
        Object am=Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        if(am==null)return false;
        try{
            Class<?> threadType=Class.forName("android.app.IApplicationThread");
            am.getClass().getMethod("moveTaskToFront",threadType,String.class,int.class,int.class,android.os.Bundle.class)
                    .invoke(am,null,"com.android.shell",taskId,0,null);
            return true;
        }catch(NoSuchMethodException|ClassNotFoundException ignored){
            am.getClass().getMethod("moveTaskToFront",int.class,int.class,android.os.Bundle.class)
                    .invoke(am,taskId,0,null);
            return true;
        }
    }
}
