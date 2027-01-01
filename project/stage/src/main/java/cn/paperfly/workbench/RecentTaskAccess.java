package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import cn.paperfly.workbench.model.DraftReloadFilter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Shell-side adapter. No arbitrary intents, task IDs or commands are accepted from the client. */
@SuppressLint({"PrivateApi","BlockedPrivateApi"})
final class RecentTaskAccess {
    static final class ActiveMultiWindowException extends IllegalStateException {
        ActiveMultiWindowException(String message) { super(message); }
    }
    private final Context context;
    private final int ownerUser;
    final ReturnedInstanceTasks returnedInstances = new ReturnedInstanceTasks();
    RecentTaskAccess(Context context,int ownerUid){this.context=context;ownerUser=ownerUid/100000;}

    private void checkUser()throws Exception{
        int current=(Integer)ActivityManager.class.getMethod("getCurrentUser").invoke(null);
        if(current!=ownerUser)throw new SecurityException("当前用户已改变，请重新打开工作台");
    }
    @SuppressWarnings("unchecked")
    private List<ActivityManager.RecentTaskInfo> tasks(int userId)throws Exception{
        checkUser();Object manager=LiveTaskCompat.connect().manager();
        Object slice=manager.getClass().getMethod("getRecentTasks",int.class,int.class,int.class).invoke(manager,48,0,userId);
        return (List<ActivityManager.RecentTaskInfo>)slice.getClass().getMethod("getList").invoke(slice);
    }
    private static int number(Object object,String field)throws Exception{return object.getClass().getField(field).getInt(object);}
    private boolean eligible(ActivityManager.RecentTaskInfo task,int userId)throws Exception{
        return number(task,"userId")==userId&&number(task,"displayId")==0&&task.numActivities>0&&task.baseActivity!=null
                &&task.baseIntent!=null&&!task.baseIntent.hasCategory(Intent.CATEGORY_HOME)
                &&!TaskTerminationPolicy.isProtectedWorkbenchPackage(task.baseActivity.getPackageName())
                &&!task.baseActivity.getPackageName().equals("com.android.systemui");
    }
    private static boolean inSystemWindow(LiveTaskCompat.Root root, int user, String pkg)
            throws ReflectiveOperationException {
        if (root.displayId != 0 || root.userId != user || !root.visible) return false;
        String base = root.baseActivity == null ? null : root.baseActivity.getPackageName();
        String top = root.topActivity == null ? null : root.topActivity.getPackageName();
        if (!pkg.equals(base) && !pkg.equals(top)) return false;
        int mode = root.windowingMode();
        return LiveLaunchPolicy.conflictsWithVisibleWindow(root.displayId, root.userId, user,
                root.visible, pkg, base, top, mode,
                mode > LiveLaunchPolicy.MAX_AOSP_WINDOWING_MODE ? root.windowingModeName() : null);
    }
    Bundle applications(){
        Bundle result=new Bundle();ArrayList<String> components=new ArrayList<>();
        try{
            HashSet<String> packages=new HashSet<>();
            PackageManager packageManager=context.getPackageManager();
            List<ActivityManager.RecentTaskInfo> recent=tasks(ownerUser);
            List<LiveTaskCompat.Root> roots=LiveTaskCompat.connect().roots();
            for(ActivityManager.RecentTaskInfo task:recent){
                if(!eligible(task,ownerUser))continue;
                String pkg=task.baseActivity.getPackageName();if(!packages.add(pkg))continue;
                if(inSystemWindow(roots,ownerUser,pkg))continue;
                Intent launch=packageManager.getLaunchIntentForPackage(pkg);
                if(launch==null||launch.getComponent()==null)continue;
                ActivityInfo entry=AppLaunchEntries.find(packageManager,launch.getComponent());
                if(entry!=null&&pkg.equals(entry.packageName))components.add(AppLaunchEntries.component(entry).flattenToString());
            }
            result.putBoolean("success",true);result.putStringArrayList("components",components);
        }catch(Exception|LinkageError error){result.putString("detail","无法读取最近应用，请重试或继续上次工作台");}
        return result;
    }

    static boolean inSystemWindow(List<LiveTaskCompat.Root> roots, int user, String pkg)
            throws ReflectiveOperationException {
        for (LiveTaskCompat.Root root : roots) if (inSystemWindow(root, user, pkg)) return true;
        return false;
    }

    /**
     * Query genuinely alive standard root tasks (main user + verified clone profiles).
     * Tasks removed via Recents swipe / clear-all / force-stop disappear from live roots.
     */
    Bundle runningBackgroundApps(CloneApplications cloneApps) {
        Bundle result = new Bundle();
        try {
            checkUser();
            LiveTaskCompat tasks = LiveTaskCompat.connect();
            Set<String> keys = new LinkedHashSet<>();
            for (LiveTaskCompat.RunningTask task : tasks.runningTasks()) {
                if (task.activityType != 1) continue; // ACTIVITY_TYPE_STANDARD only
                if (task.userId != ownerUser && (cloneApps == null || !cloneApps.isCloneUser(task.userId))) {
                    continue;
                }
                String pkg = task.packageName;
                if (TaskTerminationPolicy.isProtectedWorkbenchPackage(pkg) || "com.android.systemui".equals(pkg)) continue;
                keys.add(DraftReloadFilter.appKey(task.userId, pkg));
            }
            result.putBoolean("success", true);
            result.putStringArrayList("keys", new ArrayList<>(keys));
        } catch (Exception | LinkageError error) {
            result.putString("detail", "无法读取运行中的后台应用");
            android.util.Log.w("WorkbenchLive", "Unable to query running background apps", error);
        }
        return result;
    }
    /** Resolve again immediately before use: client-supplied/stale task IDs never cross the boundary. */
    int resumeOnDisplay(ComponentName component,int display)throws Exception{
        return resumeOnDisplay(component,display,null);
    }
    int resumeOnDisplay(ComponentName component,int display,LiveCanvasArea area)throws Exception{
        return resumeOnDisplay(component,ownerUser,display,area);
    }
    int resumeOnDisplay(ComponentName component,int targetUser,int display,LiveCanvasArea area)throws Exception{
        return resumeOnDisplay(component,targetUser,display,area,null);
    }
    int resumeOnDisplay(ComponentName component,int targetUser,int display,LiveCanvasArea area,long[] revealAtNanos)throws Exception{
        LiveTaskCompat tasks = LiveTaskCompat.connect();
        List<LiveTaskCompat.Root> liveRoots = null;
        for (ActivityManager.RecentTaskInfo task : tasks(targetUser)) {
            if (!eligible(task, targetUser) || !component.getPackageName().equals(task.baseActivity.getPackageName())) {
                continue;
            }
            if (liveRoots == null) liveRoots = tasks.roots();
            final int id = task.taskId;
            LiveLaunchPolicy.RecentDecision decision = classifyCandidate(liveRoots, component, id, targetUser);
            if (decision == LiveLaunchPolicy.RecentDecision.FALLBACK_COLD_LAUNCH) {
                android.util.Log.i("WorkbenchLive", "SKIP_STALE_RECENT task=" + id + " pkg=" + component.getPackageName());
                continue;
            }
            if (decision == LiveLaunchPolicy.RecentDecision.REJECT_SYSTEM_MULTI_WINDOW) {
                throw new ActiveMultiWindowException("请先退出该应用的系统分屏或小窗，再加入工作台");
            }
            LiveTaskCompat.Root standalone = findStandalone(liveRoots, component, id, targetUser);
            if (standalone == null || returnedInstances.reserved(id, targetUser, standalone.token)) continue;
            return restoreOnDisplay(tasks, component, standalone, display, area, false, false, targetUser, revealAtNanos);
        }
        return -1;
    }

    /** An additional instance may resume only its own verified, inactive task on display 0. */
    int resumeInstance(LiveTaskCompat tasks, ComponentName component, ReturnedInstanceTasks.Entry entry,
                       int display, LiveCanvasArea area, long[] revealAtNanos) throws Exception {
        if (entry == null) return -1;
        checkUser();
        if (!tasks.rootsOnDisplay(display).isEmpty()) throw new IllegalStateException("目标显示器已包含任务");
        List<LiveTaskCompat.Root> roots = tasks.roots();
        int user = entry.target.userId;
        for (LiveTaskCompat.Root root : roots) {
            if (!entry.matches(root.id, root.userId, root.token)) continue;
            if (root.visible || root.focused || findStandalone(roots, component, entry.task, user) == null) {
                throw new ActiveMultiWindowException("原窗口正在其他位置使用，请先退出该窗口的分屏或小窗");
            }
            return restoreOnDisplay(tasks, component, root, display, area, true, false, user, revealAtNanos,
                    false, false, entry);
        }
        return -1;
    }

    private static LiveLaunchPolicy.RecentDecision classifyCandidate(
            List<LiveTaskCompat.Root> liveRoots, ComponentName component, int id, int targetUser)
            throws ReflectiveOperationException {
        List<LiveLaunchPolicy.RootSnapshot> snapshots = new ArrayList<>(liveRoots.size());
        for (LiveTaskCompat.Root root : liveRoots) {
            boolean isolated = LiveLaunchPolicy.isIsolatedResumeTarget(root.id, id, root.displayId,
                    root.userId, targetUser, root.activityType(), root.windowingMode(),
                    root.windowingModeName(), root.children())
                    && root.baseActivity != null && component.getPackageName().equals(root.baseActivity.getPackageName());
            snapshots.add(new LiveLaunchPolicy.RootSnapshot(
                    root.id,
                    root.displayId,
                    root.userId,
                    root.baseActivity == null ? null : root.baseActivity.getPackageName(),
                    root.topActivity == null ? null : root.topActivity.getPackageName(),
                    root.visible,
                    isolated));
        }
        return LiveLaunchPolicy.classifyRecentCandidate(id, targetUser, component.getPackageName(), snapshots);
    }

    private static LiveTaskCompat.Root findStandalone(
            List<LiveTaskCompat.Root> liveRoots, ComponentName component, int id, int targetUser)
            throws ReflectiveOperationException {
        LiveTaskCompat.Root standalone = null;
        for (LiveTaskCompat.Root root : liveRoots) {
            if (root.id != id) continue;
            if (standalone != null || !LiveLaunchPolicy.isIsolatedResumeTarget(root.id, id, root.displayId,
                    root.userId, targetUser, root.activityType(), root.windowingMode(),
                    root.windowingModeName(), root.children())
                    || root.baseActivity == null || !component.getPackageName().equals(root.baseActivity.getPackageName())) {
                return null;
            }
            standalone = root;
        }
        return standalone;
    }

    /** Reclaim only the same isolated root that the engine last verified on this display. */
    boolean restoreMovedTask(ComponentName component, int taskId, Object token, int display,
                             LiveCanvasArea area, boolean remainHidden) throws Exception {
        return restoreMovedTask(component,taskId,token,display,area,remainHidden,ownerUser);
    }
    boolean restoreMovedTask(ComponentName component, int taskId, Object token, int display,
                             LiveCanvasArea area, boolean remainHidden, int targetUser) throws Exception {
        return restoreMovedTask(component, taskId, token, display, area, remainHidden, targetUser, null);
    }
    boolean restoreMovedTask(ComponentName component, int taskId, Object token, int display,
                             LiveCanvasArea area, boolean remainHidden, int targetUser,
                             long[] revealAtNanos) throws Exception {
        return restoreMovedTask(component, taskId, token, display, area, remainHidden, targetUser, revealAtNanos, false);
    }
    boolean restoreMovedTask(ComponentName component, int taskId, Object token, int display,
                             LiveCanvasArea area, boolean remainHidden, int targetUser,
                             long[] revealAtNanos, boolean hotPhysicalReturn) throws Exception {
        return restoreMovedTask(component, taskId, token, display, area, remainHidden, targetUser,
                revealAtNanos, hotPhysicalReturn, false);
    }
    boolean restoreMovedTask(ComponentName component, int taskId, Object token, int display,
                             LiveCanvasArea area, boolean remainHidden, int targetUser,
                             long[] revealAtNanos, boolean hotPhysicalReturn,
                             boolean requireFocusedForeground) throws Exception {
        boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
        if (taskId < 0 || (requireToken && token == null)) return false;
        LiveTaskCompat tasks = LiveTaskCompat.connect();
        LiveTaskCompat.Root source = standalone(tasks, component, taskId, targetUser);
        if (source == null || (requireToken && !token.equals(source.token)) || !tasks.rootsOnDisplay(display).isEmpty())
            return false;
        if (requireFocusedForeground && (source.displayId != 0 || !source.visible || !source.focused)) {
            return false;
        }
        return restoreOnDisplay(tasks, component, source, display, area, true, remainHidden, targetUser,
                revealAtNanos, hotPhysicalReturn, requireFocusedForeground, null) >= 0;
    }

    /**
     * Move a verified isolated root task from a specific source display (either another owned
     * virtual display or display 0) back into the target owned display.
     */
    boolean moveTaskToOwnedDisplay(ComponentName component, int taskId, Object token,
                                   int sourceDisplay, int targetDisplay, LiveCanvasArea area,
                                   boolean remainHidden, int targetUser) throws Exception {
        return moveTaskToOwnedDisplay(component, taskId, token, sourceDisplay, targetDisplay,
                area, remainHidden, targetUser, false, false, false);
    }

    boolean returnToEmptyDisplay(ComponentName component, CrossAppLaunchPolicy.HandoffPlan plan,
                                 LiveCanvasArea area, int targetUser) throws Exception {
        return moveTaskToOwnedDisplay(component, plan.taskId, plan.taskToken, plan.sourceDisplayId,
                plan.targetDisplayId, area, false, targetUser, false, true, plan.requireSoleEntry);
    }

    // Keep an already visible single-task launch visible. Hiding and showing it again
    // can stop its activity and animate a second launch across both windows.
    boolean returnVisibleTask(LiveTaskCompat tasks, ComponentName component, int taskId, Object token,
                              int sourceDisplay, int targetDisplay, int targetUser, boolean requireSoleEntry) throws Exception {
        if (component == null || taskId < 0 || token == null || sourceDisplay <= 0
                || targetDisplay <= 0 || sourceDisplay == targetDisplay) return false;
        checkUser();
        if (!tasks.rootsOnDisplay(targetDisplay).isEmpty()) return false;
        LiveTaskCompat.Root fresh = standaloneOnDisplay(tasks, component, taskId, sourceDisplay, targetUser);
        if (fresh == null || !fresh.visible || !token.equals(fresh.token)
                || (requireSoleEntry && !isSoleEntry(component, fresh))) return false;
        tasks.moveRootToDisplay(fresh, targetDisplay);
        return awaitTaskArrival(tasks, targetDisplay, taskId, targetUser, token, component);
    }

    /**
     * Reclaims a hidden displaced task from physical display 0 back to an empty owned virtual
     * display. Rechecks source invisibility and destination emptiness immediately before hiding.
     */
    boolean moveHiddenTaskToEmptyOwnedDisplay(ComponentName component, int taskId, Object token,
                                              int sourceDisplay, int targetDisplay,
                                              LiveCanvasArea area, int targetUser) throws Exception {
        return moveTaskToOwnedDisplay(component, taskId, token, sourceDisplay, targetDisplay,
                area, false, targetUser, true, true, false);
    }

    private static boolean isSoleEntry(ComponentName component, LiveTaskCompat.Root root) {
        return component.equals(root.baseActivity) && LiveActivityLayout.soleActivity(root);
    }

    private boolean moveTaskToOwnedDisplay(ComponentName component, int taskId, Object token,
                                           int sourceDisplay, int targetDisplay, LiveCanvasArea area,
                                           boolean remainHidden, int targetUser,
                                           boolean requireSourceHidden, boolean requireTargetEmpty,
                                           boolean requireSoleEntry) throws Exception {
        boolean requireToken = PlatformCapabilities.requiresStackToken(Build.VERSION.SDK_INT);
        if (component == null || taskId < 0 || (requireToken && token == null)
                || sourceDisplay == targetDisplay || targetDisplay <= 0) {
            return false;
        }
        checkUser();
        LiveTaskCompat tasks = LiveTaskCompat.connect();
        LiveTaskCompat.Root source = standaloneOnDisplay(tasks, component, taskId, sourceDisplay, targetUser);
        if (source == null || (requireToken && !token.equals(source.token))) return false;
        if (requireSourceHidden && source.visible) return false;
        if (requireSoleEntry && !isSoleEntry(component, source)) return false;
        if (requireTargetEmpty && !tasks.rootsOnDisplay(targetDisplay).isEmpty()) return false;
        if (!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
            tasks.moveRootToDisplay(source, targetDisplay);
            if (!awaitTaskArrival(tasks, targetDisplay, taskId, targetUser, null, component, false)) {
                throw new IllegalStateException("归位后无法核实应用任务");
            }
            android.util.Log.i("WorkbenchLive", "HANDOFF_MOVE_LEGACY task=" + taskId
                    + " from=" + sourceDisplay + " to=" + targetDisplay);
            return true;
        }
        LiveTaskTransaction transactions = new LiveTaskTransaction();
        boolean moveThroughDisplay = area == null || sourceDisplay > 0
                || LiveCanvasPolicy.lenovoY700Gen4OnApi36(Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT);
        boolean transitionReveal = area == null && LiveCanvasPolicy.needsTaskRevealTransition(
                Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT);
        TaskRestore.run(new TaskRestore.Backend() {
            private boolean moved;

            @Override public void hide() throws Exception {
                Object transaction = transactions.create();
                transactions.setHidden(transaction, token, true);
                transactions.apply(transaction);
            }

            @Override public void move() throws Exception {
                checkUser();
                LiveTaskCompat.Root fresh = standaloneOnDisplay(tasks, component, taskId, sourceDisplay, targetUser);
                if (fresh == null || !token.equals(fresh.token)
                        || (requireSoleEntry && !isSoleEntry(component, fresh))) {
                    throw new IllegalStateException("归位前应用任务已变化");
                }
                if (requireTargetEmpty && !tasks.rootsOnDisplay(targetDisplay).isEmpty()) {
                    throw new IllegalStateException("归位前目标显示器非空");
                }
                if (moveThroughDisplay) {
                    tasks.moveRootToDisplay(fresh, targetDisplay);
                    if (area != null || transitionReveal) {
                        if (!awaitTaskArrival(tasks, targetDisplay, taskId, targetUser, token, component)) {
                            throw new IllegalStateException("归位后无法核实应用任务");
                        }
                        if (area != null) area.attach(token);
                    }
                } else {
                    area.attach(token);
                }
                moved = true;
            }

            @Override public void show() throws Exception {
                if (!moved || !remainHidden) {
                    transactions.show(token, moved && transitionReveal);
                }
            }
        });
        android.util.Log.i("WorkbenchLive", "HANDOFF_MOVE task=" + taskId
                + " from=" + sourceDisplay + " to=" + targetDisplay + " hidden=" + remainHidden);
        return true;
    }

    private int restoreOnDisplay(LiveTaskCompat tasks, ComponentName component, LiveTaskCompat.Root source,
                                 int display, LiveCanvasArea area, boolean requireEmpty, boolean remainHidden,
                                 int targetUser, long[] revealAtNanos)
            throws Exception {
        return restoreOnDisplay(tasks, component, source, display, area, requireEmpty, remainHidden, targetUser,
                revealAtNanos, false, false, null);
    }

    private static void verifyReturnedInstance(ReturnedInstanceTasks.Entry entry, LiveTaskCompat.Root root) {
        if (entry != null && (root == null || !entry.canResume(root.id, root.userId, root.token,
                root.displayId, root.visible, root.focused))) {
            throw new ActiveMultiWindowException("原窗口已变化或正在使用，请先确认原窗口状态");
        }
    }

    private int restoreOnDisplay(LiveTaskCompat tasks, ComponentName component, LiveTaskCompat.Root source,
                                 int display, LiveCanvasArea area, boolean requireEmpty, boolean remainHidden,
                                 int targetUser, long[] revealAtNanos, boolean hotPhysicalReturn,
                                 boolean requireFocusedForeground, ReturnedInstanceTasks.Entry returnedInstance)
            throws Exception {
        // Keep the stopped task invisible through intermediate display configurations.
        // Only the final target configuration should be delivered when it becomes visible.
        checkUser();
        int id = source.id;
        if (!PlatformCapabilities.supportsWindowTransactions(Build.VERSION.SDK_INT)) {
            LiveTaskCompat.Root fresh = standalone(tasks, component, id, targetUser);
            verifyReturnedInstance(returnedInstance, fresh);
            if (fresh == null || (source.token != null && !source.token.equals(fresh.token))) {
                throw new IllegalStateException("接续前后台任务已变化");
            }
            if (requireFocusedForeground && (fresh.displayId != 0 || !fresh.visible || !fresh.focused)) {
                return -1;
            }
            if (requireEmpty && !tasks.rootsOnDisplay(display).isEmpty()) {
                throw new IllegalStateException("接续前目标显示器已包含任务");
            }
            if (revealAtNanos != null && revealAtNanos.length > 0) {
                revealAtNanos[0] = System.nanoTime();
            }
            tasks.moveRootToDisplay(fresh, display);
            android.util.Log.i("WorkbenchLive", "RESTORE_LEGACY task=" + id + " display=" + display);
            return id;
        }
        Object token=source.token;
        if(token==null)throw new IllegalStateException("后台任务令牌不可用");
        String sourceModeName = source.windowingModeName();
        boolean resetMagicWindowMode = LiveLaunchPolicy.isVendorMagicWindowMode(
                source.windowingMode(), sourceModeName);
        LiveTaskTransaction transactions = new LiveTaskTransaction();
        boolean lenovoY700 = LiveCanvasPolicy.lenovoY700Gen4OnApi36(
                Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT);
        boolean moveThroughDisplay=area==null||requireEmpty||lenovoY700;
        boolean transitionReveal = area == null && LiveCanvasPolicy.needsTaskRevealTransition(
                Build.MANUFACTURER, Build.DEVICE, Build.VERSION.SDK_INT);
        // When returning an already-visible physical handoff task directly to an active ordinary
        // VirtualDisplay, avoid forcing setHidden(true) which pushes the app through onStop->onStart
        // and triggers hot-start splash ads or feed reloads.
        if (hotPhysicalReturn && source.visible && !remainHidden && area == null && !lenovoY700) {
            checkUser();
            LiveTaskCompat.Root fresh = standalone(tasks, component, id, targetUser);
            if (fresh == null || !token.equals(fresh.token))
                throw new IllegalStateException("接续前后台任务已变化");
            if (requireFocusedForeground && (fresh.displayId != 0 || !fresh.visible || !fresh.focused)) {
                return -1;
            }
            if (fresh.visible) {
                if (requireEmpty && !tasks.rootsOnDisplay(display).isEmpty())
                    throw new IllegalStateException("接续前目标显示器已包含任务");
                if (!transitionReveal && revealAtNanos != null && revealAtNanos.length > 0) {
                    revealAtNanos[0] = System.nanoTime();
                }
                tasks.moveRootToDisplay(fresh, display);
                if (transitionReveal) {
                    if (!awaitTaskArrival(tasks, display, id, targetUser, token, component)) {
                        throw new IllegalStateException("移动后无法核实后台任务");
                    }
                }
                if (resetMagicWindowMode) {
                    try {
                        Object resetTx = transactions.create();
                        transactions.setWindowingModeIfSupported(
                                resetTx, token, LiveLaunchPolicy.WINDOWING_MODE_UNDEFINED);
                        transactions.apply(resetTx);
                        android.util.Log.i("WorkbenchLive", "RESET_MAGIC_WINDOW task=" + id
                                + " from=" + sourceModeName + " display=" + display);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        android.util.Log.w("WorkbenchLive", "Unable to reset magic-window mode for task=" + id,
                                unavailable);
                    }
                }
                if (transitionReveal) {
                    if (revealAtNanos != null && revealAtNanos.length > 0) {
                        revealAtNanos[0] = System.nanoTime();
                    }
                    transactions.show(token, true);
                }
                android.util.Log.i("WorkbenchLive", "RESTORE_HOT task=" + id + " display=" + display);
                return id;
            }
        }
        if (requireFocusedForeground) return -1;
        // Check before entering TaskRestore. Its finally block would otherwise reveal a task
        // that was already in use elsewhere. Never rely on visibility after our own hide.
        if (returnedInstance != null) {
            verifyReturnedInstance(returnedInstance, standalone(tasks, component, id, targetUser));
        }
        TaskRestore.run(new TaskRestore.Backend(){
            private boolean moved;

            @Override public void hide()throws Exception{visibility(true);}
            @Override public void move()throws Exception{
                checkUser();LiveTaskCompat.Root fresh=standalone(tasks,component,id,targetUser);
                if(fresh==null||!token.equals(fresh.token))
                    throw new IllegalStateException("接续前后台任务已变化");
                if (requireEmpty && !tasks.rootsOnDisplay(display).isEmpty())
                    throw new IllegalStateException("接续前目标显示器已包含任务");
                if(moveThroughDisplay){
                    // Let WindowManager perform the cross-display move before attaching the
                    // root to our area, so ZUXOS can update its per-display window decorations.
                    tasks.moveRootToDisplay(fresh,display);
                    if (area != null || transitionReveal) {
                        if (!awaitTaskArrival(tasks, display, id, targetUser, token, component)) {
                            throw new IllegalStateException("移动后无法核实后台任务");
                        }
                        if (area != null) area.attach(token);
                    }
                }else area.attach(token);
                if (resetMagicWindowMode) {
                    try {
                        Object resetTx = transactions.create();
                        transactions.setWindowingModeIfSupported(
                                resetTx, token, LiveLaunchPolicy.WINDOWING_MODE_UNDEFINED);
                        transactions.apply(resetTx);
                        android.util.Log.i("WorkbenchLive", "RESET_MAGIC_WINDOW task=" + id
                                + " from=" + sourceModeName + " display=" + display);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                        android.util.Log.w("WorkbenchLive", "Unable to reset magic-window mode for task=" + id,
                                unavailable);
                    }
                }
                moved = true;
            }
            @Override public void show() throws Exception {
                if (!moved || !remainHidden) {
                    if (moved && revealAtNanos != null && revealAtNanos.length > 0) {
                        revealAtNanos[0] = System.nanoTime();
                    }
                    if (moved && !transitionReveal && !hotPhysicalReturn
                            && LiveCanvasPolicy.refreshInsetsOnResume(Build.VERSION.SDK_INT,
                                    source.displayId == 0 && !source.visible && !source.focused, area != null,
                                    LiveCanvasPolicy.needsSyntheticStatusBarInset(Build.MANUFACTURER,
                                            Build.VERSION.SDK_INT, component.getPackageName()))) {
                        transactions.showWithFreshInsets(token, LiveTaskTransaction.sharedInsetsOwner());
                    } else {
                        // Only reveal through a transition after this task has reached our display.
                        transactions.show(token, moved && transitionReveal);
                    }
                }
            }
            private void visibility(boolean hidden)throws Exception{
                Object transaction = transactions.create();
                transactions.setHidden(transaction, token, hidden);
                transactions.apply(transaction);
            }
        });
        android.util.Log.i("WorkbenchLive","RESTORE task="+id+" display="+display+" direct="+!moveThroughDisplay+" hidden=true");
        return id;
    }
    /** The engine passes the resumed task's token after checking its destination and owner. */
    void restoreFocusability(Object token) throws Exception {
        checkUser();
        if (token == null) throw new IllegalStateException("接续任务令牌不可用");
        LiveTaskTransaction transactions = new LiveTaskTransaction();
        Object transaction = transactions.create();
        transactions.setFocusableIfSupported(transaction, token, true);
        transactions.apply(transaction);
    }

    private LiveTaskCompat.Root standalone(LiveTaskCompat tasks, ComponentName component, int id, int targetUser)
            throws ReflectiveOperationException {
        LiveTaskCompat.Root standalone = null;
        for (LiveTaskCompat.Root root : tasks.roots()) {
            if (root.id != id) continue;
            if (standalone != null || !LiveLaunchPolicy.isIsolatedResumeTarget(root.id, id, root.displayId,
                    root.userId, targetUser, root.activityType(), root.windowingMode(),
                    root.windowingModeName(), root.children())
                    || root.baseActivity == null || !component.getPackageName().equals(root.baseActivity.getPackageName()))
                return null;
            standalone = root;
        }
        return standalone;
    }

    private LiveTaskCompat.Root standaloneOnDisplay(LiveTaskCompat tasks, ComponentName component, int id,
                                                    int sourceDisplay, int targetUser)
            throws ReflectiveOperationException {
        LiveTaskCompat.Root standalone = null;
        for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(sourceDisplay)) {
            if (root.id != id) continue;
            if (standalone != null
                    || !CrossAppLaunchPolicy.isIsolatedOnDisplay(root.id, root.displayId, sourceDisplay,
                            root.userId, targetUser, root.activityType(), root.windowingMode(), root.children())
                    || root.baseActivity == null
                    || !component.getPackageName().equals(root.baseActivity.getPackageName())) {
                return null;
            }
            standalone = root;
        }
        return standalone;
    }

    private static boolean awaitTaskArrival(LiveTaskCompat tasks, int targetDisplay, int taskId,
                                            int targetUser, Object token, ComponentName component)
            throws Exception {
        return awaitTaskArrival(tasks, targetDisplay, taskId, targetUser, token, component, true);
    }

    private static boolean awaitTaskArrival(LiveTaskCompat tasks, int targetDisplay, int taskId,
                                            int targetUser, Object token, ComponentName component,
                                            boolean requireToken)
            throws Exception {
        LiveTaskCompat.Root arrived = LiveLaunchPolicy.awaitRoot(
                new LiveLaunchPolicy.SettleBackend<LiveTaskCompat.Root>() {
                    @Override public LiveTaskCompat.Root pollOnce() throws Exception {
                        for (LiveTaskCompat.Root root : tasks.rootsOnDisplay(targetDisplay)) {
                            if (root.id == taskId && root.userId == targetUser
                                    && (!requireToken || (token != null && token.equals(root.token)))
                                    && root.baseActivity != null
                                    && component.getPackageName().equals(root.baseActivity.getPackageName())) {
                                return root;
                            }
                        }
                        return null;
                    }

                    @Override public void sleep(long millis) {
                        android.os.SystemClock.sleep(millis);
                    }
                },
                LiveLaunchPolicy.MOVE_SETTLE_MAX_ATTEMPTS,
                LiveLaunchPolicy.MOVE_SETTLE_INTERVAL_MS);
        return arrived != null;
    }
}
