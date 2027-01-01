package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.graphics.Rect;
import android.os.Build;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Shell-side view of Android 11 stacks and Android 12+ root tasks. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveTaskCompat {
    private static volatile Method cachedGetService;
    private static final ConcurrentHashMap<Class<?>, ManagerMethods> MANAGER_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, TaskFields> TASK_FIELDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, ConfigFields> CONFIG_FIELDS = new ConcurrentHashMap<>();

    private final Object manager;
    private final boolean legacy;
    private final boolean requireToken;
    private final ManagerMethods methods;

    static LiveTaskCompat connect() throws ReflectiveOperationException {
        Method getService = cachedGetService;
        if (getService == null) {
            getService = Class.forName("android.app.ActivityTaskManager").getMethod("getService");
            cachedGetService = getService;
        }
        Object manager = getService.invoke(null);
        return new LiveTaskCompat(manager, Build.VERSION.SDK_INT);
    }

    LiveTaskCompat(Object manager, int sdk) {
        this.manager = manager;
        legacy = PlatformCapabilities.usesLegacyStackApi(sdk);
        requireToken = PlatformCapabilities.requiresStackToken(sdk);
        methods = manager == null ? null : MANAGER_METHODS.computeIfAbsent(
                manager.getClass(), type -> new ManagerMethods(type, legacy));
    }

    Object manager() { return manager; }

    List<Root> roots() throws ReflectiveOperationException { return roots(false); }

    static LiveStageCleanup.HostTaskCheck evaluateHostTaskPresence(List<Root> roots, int taskId, boolean legacy) {
        if (taskId < 0) return LiveStageCleanup.HostTaskCheck.REMOVED;
        if (roots == null || roots.isEmpty()) return LiveStageCleanup.HostTaskCheck.UNVERIFIABLE;
        List<LiveStageCleanup.TaskRootSnapshot> snapshots = new ArrayList<>(roots.size());
        for (Root root : roots) {
            snapshots.add(root == null ? null : new LiveStageCleanup.TaskRootSnapshot(root.id, root.children()));
        }
        return LiveStageCleanup.evaluateHostTaskPresence(legacy, taskId, snapshots);
    }

    List<Root> roots(boolean includeFocus) throws ReflectiveOperationException {
        List<?> infos = (List<?>) methods.getAll().invoke(manager);
        Root focused = legacy && includeFocus ? focusedRoot() : null;
        List<Root> result = new ArrayList<>(infos.size());
        for (Object info : infos) result.add(read(info, focused, false));
        return result;
    }

    /**
     * Enumerate alive leaf/root tasks across Android 11 (multi-task StackInfo) and Android 12+
     * (RootTaskInfo). Throws if Android 11 leaf task arrays are incomplete so callers fall back
     * conservatively instead of treating alive tasks as killed.
     */
    List<RunningTask> runningTasks() throws ReflectiveOperationException {
        List<?> infos = (List<?>) methods.getAll().invoke(manager);
        List<RunningTask> result = new ArrayList<>(infos.size());
        for (Object info : infos) {
            Class<?> type = info.getClass();
            TaskFields fields = TASK_FIELDS.get(type);
            if (fields == null) {
                fields = new TaskFields(type, legacy);
                TASK_FIELDS.putIfAbsent(type, fields);
            }
            int activityType = activityTypeOf(fields.configuration.get(info));
            if (legacy) {
                int[] children = (int[]) fields.children.get(info);
                if (children == null || children.length == 0) continue;
                if (activityType != 1) continue;
                String[] names = (String[]) fields.taskNames.get(info);
                int[] users = (int[]) fields.taskUserIds.get(info);
                if (names == null || users == null || names.length != children.length || users.length != children.length) {
                    throw new IllegalStateException("Android 11 stack task metadata is incomplete");
                }
                for (int i = 0; i < names.length; i++) {
                    String pkg = packageNameFromComponent(names[i]);
                    if (pkg == null || users[i] < 0) {
                        throw new IllegalStateException("Android 11 stack contains unresolvable leaf task");
                    }
                    result.add(new RunningTask(users[i], pkg, activityType));
                }
            } else {
                ComponentName base = (ComponentName) fields.baseActivity.get(info);
                ComponentName top = (ComponentName) fields.topActivity.get(info);
                if (base == null || top == null) continue;
                int userId = fields.userId.getInt(info);
                if (userId < 0) continue;
                String pkg = base.getPackageName();
                if (pkg != null && !pkg.isEmpty()) {
                    result.add(new RunningTask(userId, pkg, activityType));
                }
            }
        }
        return result;
    }

    private static int activityTypeOf(Object configuration) throws ReflectiveOperationException {
        Class<?> type = configuration.getClass();
        ConfigFields fields = CONFIG_FIELDS.get(type);
        if (fields == null) {
            fields = new ConfigFields(type);
            CONFIG_FIELDS.putIfAbsent(type, fields);
        }
        Object window = fields.windowConfiguration.get(configuration);
        Method method = fields.activityType;
        if (method == null) fields.activityType = method = window.getClass().getMethod("getActivityType");
        return (int) method.invoke(window);
    }

    static String packageNameFromComponent(String flattened) {
        if (flattened == null) return null;
        String trimmed = flattened.trim();
        int slash = trimmed.indexOf('/');
        if (slash <= 0 || slash >= trimmed.length() - 1 || trimmed.indexOf('/', slash + 1) >= 0) {
            return null;
        }
        String pkg = trimmed.substring(0, slash);
        return pkg.chars().anyMatch(Character::isWhitespace) ? null : pkg;
    }

    static final class RunningTask {
        final int userId;
        final String packageName;
        final int activityType;

        RunningTask(int userId, String packageName, int activityType) {
            this.userId = userId;
            this.packageName = packageName;
            this.activityType = activityType;
        }
    }

    List<Root> rootsOnDisplay(int displayId) throws ReflectiveOperationException {
        if (legacy) {
            List<Root> result = new ArrayList<>();
            for (Root root : roots()) if (root.displayId == displayId) result.add(root);
            return result;
        }
        List<?> infos = (List<?>) methods.getOnDisplay().invoke(manager, displayId);
        List<Root> result = new ArrayList<>(infos.size());
        for (Object info : infos) result.add(read(info, null, false));
        return result;
    }

    Root focusedRoot() throws ReflectiveOperationException {
        Object info = methods.getFocused().invoke(manager);
        return info == null ? null : read(info, null, true);
    }

    void moveRootToDisplay(Root root, int displayId) throws ReflectiveOperationException {
        methods.moveToDisplay().invoke(manager, legacy ? root.stackId : root.id, displayId);
    }

    void focusDisplay(int displayId, int hostTask, int ownerUser) throws ReflectiveOperationException {
        Method focusTop = methods.focusTopTask();
        if (focusTop == null) {
            // Android 10–13 can focus a specific stack/root. Use only the verified host
            // on display 0, or a visible task belonging to the owner of our display.
            for (Root root : roots()) {
                if (root.displayId != displayId || root.userId != ownerUser || !root.visible || root.topActivity == null)
                    continue;
                if (displayId == 0 && root.id != hostTask) continue;
                methods.setFocused().invoke(manager, legacy ? root.stackId : root.id);
                return;
            }
            return;
        }
        // A Presentation can hold window focus while its host is already the top resumed
        // activity. focusTopTask then short-circuits. The engine verified this visible
        // host immediately before the call. Never use a generic display-0 top task here.
        if (displayId == 0) {
            if (hostTask >= 0) methods.setFocused().invoke(manager, hostTask);
            return;
        }
        focusTop.invoke(manager, displayId);
    }

    // A native tap can focus the Presentation without changing the resumed task.
    // Reuse the two existing snapshots. focusTopTask alone may skip this transition.
    boolean refocusResumedWindow(int displayId, int user, Root resumed, Root visible)
            throws ReflectiveOperationException {
        if (legacy || displayId <= 0 || resumed == null || visible == null || !visible.visible
                || resumed.displayId != displayId || visible.displayId != displayId
                || resumed.userId != user || visible.userId != user || resumed.id < 0
                || visible.id != resumed.id || resumed.token == null || !resumed.token.equals(visible.token)) {
            return false;
        }
        try {
            methods.setFocused().invoke(manager, visible.id);
            return true;
        } catch (NoSuchMethodException unavailable) {
            return false;
        }
    }

    boolean focusExternalHost(Root expected) throws ReflectiveOperationException {
        if (legacy || expected.displayId <= 0 || expected.token == null || expected.topActivity == null) return false;
        for (Root root : rootsOnDisplay(expected.displayId)) {
            if (root.id != expected.id || root.userId != expected.userId || !root.visible
                    || root.displayId != expected.displayId || !expected.token.equals(root.token)
                    || !expected.topActivity.equals(root.topActivity)) continue;
            methods.setFocused().invoke(manager, root.id);
            Root focused = focusedRoot();
            return focused != null && focused.displayId == root.displayId && focused.id == root.id
                    && focused.userId == root.userId && root.token.equals(focused.token);
        }
        return false;
    }

    boolean focusRootOnDisplay0(Root expected) throws ReflectiveOperationException {
        if (expected == null || expected.id < 0 || expected.topActivity == null) return false;
        String expectedPackage = expected.topActivity.getPackageName();
        for (Root root : roots()) {
            if (root.displayId != 0 || root.id != expected.id || root.userId != expected.userId) continue;
            String currentPackage = root.topActivity == null ? null : root.topActivity.getPackageName();
            if (!PlatformCapabilities.sameLegacyTaskPackage(expectedPackage, currentPackage)) continue;
            methods.setFocused().invoke(manager, legacy ? root.stackId : root.id);
            return true;
        }
        return false;
    }

    private Root read(Object info, Root focused, boolean readingFocused) throws ReflectiveOperationException {
        Class<?> type = info.getClass();
        TaskFields fields = TASK_FIELDS.get(type);
        if (fields == null) {
            fields = new TaskFields(type, legacy);
            TASK_FIELDS.putIfAbsent(type, fields);
        }
        int rawStackId = fields.id.getInt(info);
        int displayId = fields.displayId.getInt(info);
        int userId = fields.userId.getInt(info);
        int[] children = (int[]) fields.children.get(info);
        int id = rawStackId;
        if (!requireToken && children != null && children.length == 1) {
            // Android 10 (API 29) uses distinct stackId and taskId counters; expose the leaf
            // taskId as Root.id while keeping rawStackId for moveStackToDisplay / setFocusedStack.
            id = children[0];
        }
        ComponentName base;
        if (legacy) {
            String[] names = (String[]) fields.taskNames.get(info);
            base = children != null && children.length == 1 && names != null && names.length == 1
                    && names[0] != null ? ComponentName.unflattenFromString(names[0]) : null;
            int[] users = (int[]) fields.taskUserIds.get(info);
            userId = legacyOwner(children, users);
        } else {
            base = (ComponentName) fields.baseActivity.get(info);
        }
        Object token = fields.token == null ? null : fields.token.get(info);
        boolean isFocused = legacy ? readingFocused || focused != null && focused.stackId == rawStackId
                && focused.displayId == displayId
                && (!requireToken || (token != null && token.equals(focused.token)))
                : fields.isFocused.getBoolean(info);
        return new Root(id, rawStackId, displayId, userId, fields.visible.getBoolean(info), isFocused,
                (ComponentName) fields.topActivity.get(info), base, token, children,
                fields.configuration.get(info), info);
    }

    private static final class ManagerMethods {
        private final Class<?> type;
        private final boolean legacy;
        private volatile Method getAll, getOnDisplay, getFocused, moveToDisplay, focusTopTask, setFocused;
        private volatile boolean focusTopChecked;

        ManagerMethods(Class<?> type, boolean legacy) {
            this.type = type;
            this.legacy = legacy;
        }

        Method getAll() throws NoSuchMethodException {
            Method m = getAll;
            if (m == null) getAll = m = type.getMethod(legacy ? "getAllStackInfos" : "getAllRootTaskInfos");
            return m;
        }

        Method getOnDisplay() throws NoSuchMethodException {
            Method m = getOnDisplay;
            if (m == null) getOnDisplay = m = type.getMethod("getAllRootTaskInfosOnDisplay", int.class);
            return m;
        }

        Method getFocused() throws NoSuchMethodException {
            Method m = getFocused;
            if (m == null) getFocused = m = type.getMethod(legacy ? "getFocusedStackInfo" : "getFocusedRootTaskInfo");
            return m;
        }

        Method moveToDisplay() throws NoSuchMethodException {
            Method m = moveToDisplay;
            if (m == null) moveToDisplay = m = type.getMethod(
                    legacy ? "moveStackToDisplay" : "moveRootTaskToDisplay", int.class, int.class);
            return m;
        }

        Method focusTopTask() {
            if (!focusTopChecked) {
                try { focusTopTask = type.getMethod("focusTopTask", int.class); }
                catch (NoSuchMethodException unavailable) { focusTopTask = null; }
                focusTopChecked = true;
            }
            return focusTopTask;
        }

        Method setFocused() throws NoSuchMethodException {
            Method m = setFocused;
            if (m == null) setFocused = m = type.getMethod(
                    legacy ? "setFocusedStack" : "setFocusedRootTask", int.class);
            return m;
        }
    }

    private static final class TaskFields {
        final Field id, displayId, userId, children, baseActivity, taskNames, taskUserIds, token,
                isFocused, visible, topActivity, configuration;

        TaskFields(Class<?> type, boolean legacy) throws NoSuchFieldException {
            id = type.getField(legacy ? "stackId" : "taskId");
            displayId = type.getField("displayId");
            userId = type.getField("userId");
            children = type.getField(legacy ? "taskIds" : "childTaskIds");
            if (legacy) {
                taskNames = type.getField("taskNames");
                taskUserIds = type.getField("taskUserIds");
                baseActivity = null;
                isFocused = null;
            } else {
                taskNames = null;
                taskUserIds = null;
                baseActivity = type.getField("baseActivity");
                isFocused = type.getField("isFocused");
            }
            if (legacy) {
                Field foundToken;
                try {
                    foundToken = type.getField("stackToken");
                } catch (NoSuchFieldException absentOnApi29) {
                    foundToken = null;
                }
                token = foundToken;
            } else {
                token = type.getField("token");
            }
            visible = type.getField("visible");
            topActivity = type.getField("topActivity");
            configuration = type.getField("configuration");
        }
    }

    private static final class ConfigFields {
        final Field windowConfiguration;
        volatile Method activityType, windowingMode, bounds;

        ConfigFields(Class<?> type) throws NoSuchFieldException {
            windowConfiguration = type.getField("windowConfiguration");
        }
    }

    private static int legacyOwner(int[] children, int[] users) {
        // StackInfo.userId is the foreground profile, not the owner of each leaf task.
        if (children == null || users == null || users.length == 0 || children.length != users.length) return -1;
        int owner = users[0];
        for (int user : users) if (user != owner) return -1;
        return owner;
    }

    static final class Root {
        final int id, stackId, displayId, userId;
        final boolean visible, focused;
        final ComponentName topActivity, baseActivity;
        final Object token;
        private final int[] children;
        private final Object configuration;
        private final Object taskInfo;

        private Root(int id, int stackId, int displayId, int userId, boolean visible, boolean focused,
                     ComponentName topActivity, ComponentName baseActivity, Object token,
                     int[] children, Object configuration, Object taskInfo) {
            this.id = id;
            this.stackId = stackId;
            this.displayId = displayId;
            this.userId = userId;
            this.visible = visible;
            this.focused = focused;
            this.topActivity = topActivity;
            this.baseActivity = baseActivity;
            this.token = token;
            this.children = children == null ? null : children.clone();
            this.configuration = configuration;
            this.taskInfo = taskInfo;
        }

        Object taskInfo() { return taskInfo; }

        int[] children() { return children == null ? null : children.clone(); }

        private ConfigFields configFields() throws ReflectiveOperationException {
            Class<?> type = configuration.getClass();
            ConfigFields fields = CONFIG_FIELDS.get(type);
            if (fields == null) {
                fields = new ConfigFields(type);
                CONFIG_FIELDS.putIfAbsent(type, fields);
            }
            return fields;
        }

        private Object windowConfiguration() throws ReflectiveOperationException {
            return configFields().windowConfiguration.get(configuration);
        }

        int activityType() throws ReflectiveOperationException {
            ConfigFields fields = configFields();
            Object window = fields.windowConfiguration.get(configuration);
            Method method = fields.activityType;
            if (method == null) fields.activityType = method = window.getClass().getMethod("getActivityType");
            return (int) method.invoke(window);
        }

        int windowingMode() throws ReflectiveOperationException {
            ConfigFields fields = configFields();
            Object window = fields.windowConfiguration.get(configuration);
            Method method = fields.windowingMode;
            if (method == null) fields.windowingMode = method = window.getClass().getMethod("getWindowingMode");
            return (int) method.invoke(window);
        }

        String windowingModeName() {
            try {
                Object window = windowConfiguration();
                int mode = (int) window.getClass().getMethod("getWindowingMode").invoke(window);
                Object name = window.getClass()
                        .getMethod("windowingModeToString", int.class)
                        .invoke(null, mode);
                return name instanceof String ? (String) name : null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }

        Rect bounds() throws ReflectiveOperationException {
            ConfigFields fields = configFields();
            Object window = fields.windowConfiguration.get(configuration);
            Method method = fields.bounds;
            if (method == null) fields.bounds = method = window.getClass().getMethod("getBounds");
            return new Rect((Rect) method.invoke(window));
        }
    }
}
