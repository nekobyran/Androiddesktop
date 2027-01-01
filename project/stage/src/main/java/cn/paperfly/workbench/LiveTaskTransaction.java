package cn.paperfly.workbench;

import android.annotation.SuppressLint;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** WindowOrganizer operations used to pause, adjust insets on, and hand off service-owned tasks. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveTaskTransaction {
    interface RectFactory {
        Object create(int left, int top, int right, int bottom);
    }

    interface Logger {
        void info(String message);
        void warn(String message, Throwable error);
    }

    static final Logger ANDROID_LOGGER = new Logger() {
        @Override public void info(String message) {
            android.util.Log.i("WorkbenchLive", message);
        }

        @Override public void warn(String message, Throwable error) {
            if (error == null) android.util.Log.w("WorkbenchLive", message);
            else android.util.Log.w("WorkbenchLive", message, error);
        }
    };

    private static final Set<Object> TRACKED_TOP_INSET_TOKENS = ConcurrentHashMap.newKeySet();
    private static final int REFRESH_INSET_INDEX = 1;
    private static volatile Object sharedInsetsOwner;

    private final Class<?> transactionType, windowManagerType;
    private final Object organizer;
    private final Method hidden, focusable, reorder, windowingMode, apply;
    private final Method addInsetsSource, removeInsetsSource;
    private final int addInsetsArity;
    private final RectFactory rectFactory;
    private final Logger logger;

    LiveTaskTransaction() throws ReflectiveOperationException {
        this(
                Class.forName("android.window.WindowContainerToken"),
                Class.forName("android.window.WindowContainerTransaction"),
                Class.forName("android.window.WindowOrganizer"),
                android.os.IBinder.class,
                android.graphics.Rect.class,
                android.graphics.Rect::new,
                ANDROID_LOGGER);
    }

    LiveTaskTransaction(
            Class<?> tokenType,
            Class<?> transactionType,
            Class<?> organizerType,
            Class<?> binderType,
            Class<?> rectType,
            RectFactory rectFactory,
            Logger logger) throws ReflectiveOperationException {
        this(tokenType, transactionType, organizerType, binderType, rectType, rectFactory, logger,
                android.view.WindowManager.class);
    }

    LiveTaskTransaction(
            Class<?> tokenType,
            Class<?> transactionType,
            Class<?> organizerType,
            Class<?> binderType,
            Class<?> rectType,
            RectFactory rectFactory,
            Logger logger,
            Class<?> windowManagerType) throws ReflectiveOperationException {
        this.windowManagerType = windowManagerType;
        this.transactionType = transactionType;
        this.organizer = organizerType.getConstructor().newInstance();
        this.rectFactory = rectFactory;
        this.logger = logger;
        hidden = transactionType.getMethod("setHidden", tokenType, boolean.class);
        focusable = optionalMethod("setFocusable", tokenType, boolean.class);
        reorder = optionalMethod("reorder", tokenType, boolean.class);
        windowingMode = optionalMethod("setWindowingMode", tokenType, int.class);
        apply = organizerType.getMethod("applyTransaction", transactionType);

        Class<?> rectArrayType = Array.newInstance(rectType, 0).getClass();
        Method resolvedAdd = optionalMethod(
                "addInsetsSource", tokenType, binderType, int.class, int.class, rectType, rectArrayType);
        int resolvedArity = 0;
        if (resolvedAdd != null) {
            resolvedArity = 6;
        } else {
            resolvedAdd = optionalMethod(
                    "addInsetsSource", tokenType, binderType, int.class, int.class, rectType, rectArrayType, int.class);
            if (resolvedAdd != null) {
                resolvedArity = 7;
            } else {
                resolvedAdd = optionalMethod(
                        "addInsetsSource", tokenType, binderType, int.class, int.class, rectType);
                if (resolvedAdd != null) {
                    resolvedArity = 5;
                }
            }
        }
        addInsetsSource = resolvedAdd;
        addInsetsArity = resolvedArity;
        removeInsetsSource = optionalMethod(
                "removeInsetsSource", tokenType, binderType, int.class, int.class);
    }

    private Method optionalMethod(String name, Class<?>... parameterTypes) {
        try {
            return transactionType.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }

    static Object sharedInsetsOwner() {
        Object owner = sharedInsetsOwner;
        if (owner == null) {
            synchronized (LiveTaskTransaction.class) {
                owner = sharedInsetsOwner;
                if (owner == null) {
                    owner = new android.os.Binder();
                    sharedInsetsOwner = owner;
                }
            }
        }
        return owner;
    }

    static int defaultStatusBarsInsetType() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            return android.view.WindowInsets.Type.statusBars();
        }
        return LiveCanvasPolicy.INSET_TYPE_STATUS_BARS;
    }

    static boolean hasTrackedTopInset(Object token) {
        return token != null && TRACKED_TOP_INSET_TOKENS.contains(token);
    }

    static void trackTopInset(Object token) {
        if (token != null) TRACKED_TOP_INSET_TOKENS.add(token);
    }

    static void untrackTopInset(Object token) {
        if (token != null) TRACKED_TOP_INSET_TOKENS.remove(token);
    }

    static void clearTrackedTopInsetsForTest() {
        TRACKED_TOP_INSET_TOKENS.clear();
    }

    Object create() throws ReflectiveOperationException { return transactionType.getConstructor().newInstance(); }
    boolean canReorder() { return reorder != null; }
    boolean canManageInsetsSource() { return addInsetsSource != null && removeInsetsSource != null; }
    int addInsetsSourceArity() { return addInsetsArity; }

    void setHidden(Object transaction, Object token, boolean value) throws ReflectiveOperationException {
        hidden.invoke(transaction, token, value);
    }

    void setFocusableIfSupported(Object transaction, Object token, boolean value) throws ReflectiveOperationException {
        if (focusable != null) focusable.invoke(transaction, token, value);
    }

    void setWindowingModeIfSupported(Object transaction, Object token, int mode) throws ReflectiveOperationException {
        if (windowingMode != null) windowingMode.invoke(transaction, token, mode);
    }

    boolean exitPictureInPicture(Object token, boolean showing) throws ReflectiveOperationException {
        if (windowingMode == null || token == null) return false;
        if (showing && !supportsTransition()) return false;
        Object tx = create();
        // Mode alone leaves the old PiP bounds. When visible, a plain apply also leaves
        // the compositor's PiP crop in place. Do not fall back to that partial update.
        Object clearBounds = rectFactory.create(0, 0, 0, 0);
        transactionType.getMethod("setBounds", windowingMode.getParameterTypes()[0], clearBounds.getClass())
                .invoke(tx, token, clearBounds);
        windowingMode.invoke(tx, token, LiveLaunchPolicy.WINDOWING_MODE_UNDEFINED);
        if (showing) startChangeTransition(tx);
        else apply(tx);
        return true;
    }

    void putBehind(Object transaction, Object token) throws ReflectiveOperationException {
        reorder.invoke(transaction, token, false);
    }

    void putFront(Object transaction, Object token) throws ReflectiveOperationException {
        reorder.invoke(transaction, token, true);
    }

    void apply(Object transaction) throws ReflectiveOperationException { apply.invoke(organizer, transaction); }

    // The task is back on its verified display. Let WM finish waking it, then immediately
    // apply the prepared pause. Never request focus or reorder.
    void applyReclaimedPause(Object pause, Object token) throws ReflectiveOperationException {
        try {
            show(token, false);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            logger.warn("Unable to reveal reclaimed task before pause", unavailable);
        } finally {
            apply(pause);
        }
    }

    void show(Object token, boolean withTransition) throws ReflectiveOperationException {
        Object transaction = create();
        setHidden(transaction, token, false);
        if (withTransition) applyTransition(transaction);
        else apply(transaction);
    }

    /**
     * Ask WM to recompute the task's above-insets state before its first visible frame.
     * Both operations belong to the same reveal transaction. No area is reserved, no
     * focus or size is changed, and the separate status bar source is never touched.
     */
    void showWithFreshInsets(Object token, Object owner) throws ReflectiveOperationException {
        if (canManageInsetsSource() && owner != null && !hasTrackedTopInset(token)) {
            int type = LiveCanvasPolicy.INSET_TYPE_CAPTION_BAR;
            boolean submitted = false;
            try {
                Object transaction = create();
                setHidden(transaction, token, false);
                appendInset(transaction, token, owner, REFRESH_INSET_INDEX, type, rectFactory.create(0, 0, 0, 0));
                removeInsetsSource.invoke(transaction, token, owner, REFRESH_INSET_INDEX, type);
                submitted = true;
                apply(transaction);
                return;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                // Never submit an incompletely built pair. A remote exception may follow
                // a partial apply, so clean up just our temporary source before fallback.
                if (submitted) {
                    try {
                        Object cleanup = create();
                        removeInsetsSource.invoke(cleanup, token, owner, REFRESH_INSET_INDEX, type);
                        apply(cleanup);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError cleanupFailure) {
                        logger.warn("Could not clear temporary inset", unwrap(cleanupFailure));
                    }
                }
                logger.warn("Inset refresh unavailable on task restore", unwrap(failure));
            }
        }
        show(token, false);
    }

    private void appendInset(Object transaction, Object token, Object owner, int index,
                             int type, Object frame) throws ReflectiveOperationException {
        if (addInsetsArity == 6) {
            addInsetsSource.invoke(transaction, token, owner, index, type, frame, null);
        } else if (addInsetsArity == 7) {
            addInsetsSource.invoke(transaction, token, owner, index, type, frame, null, 0);
        } else {
            addInsetsSource.invoke(transaction, token, owner, index, type, frame);
        }
    }

    boolean supportsTransition() {
        try {
            organizer.getClass().getMethod("startNewTransition", int.class, transactionType);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private void startChangeTransition(Object transaction) throws ReflectiveOperationException {
        int transitionType = windowManagerType.getField(LiveCanvasPolicy.taskRevealTransitionField()).getInt(null);
        organizer.getClass().getMethod("startNewTransition", int.class, transactionType)
                .invoke(organizer, transitionType, transaction);
    }

    void applyTransition(Object transaction) throws ReflectiveOperationException {
        try {
            startChangeTransition(transaction);
            return;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // A vendor rejection must never leave the task forced hidden.
            logger.warn("Task reveal transition unavailable", unavailable);
        }
        apply(transaction);
    }

    boolean applyTaskTopInset(
            Object token,
            Object owner,
            int index,
            int insetType,
            int width,
            int topInset,
            int displayId,
            int taskId) {
        if (token == null || owner == null || width <= 0 || topInset <= 0) {
            logger.warn("TASK_TOP_INSET_SKIPPED display=" + displayId + " task=" + taskId
                    + " width=" + width + " topInset=" + topInset
                    + " tokenPresent=" + (token != null) + " ownerPresent=" + (owner != null), null);
            return false;
        }
        if (!canManageInsetsSource()) {
            logger.warn("TASK_TOP_INSET_UNAVAILABLE display=" + displayId + " task=" + taskId
                    + " reason=WindowContainerTransaction.addInsetsSource/removeInsetsSource missing"
                    + " addPresent=" + (addInsetsSource != null)
                    + " removePresent=" + (removeInsetsSource != null), null);
            return false;
        }
        try {
            Object transaction = create();
            Object frame = rectFactory.create(0, 0, width, topInset);
            appendInset(transaction, token, owner, index, insetType, frame);
            apply(transaction);
            trackTopInset(token);
            logger.info("TASK_TOP_INSET_APPLIED display=" + displayId + " task=" + taskId
                    + " type=" + formatInsetType(insetType) + " index=" + index
                    + " frame=[0,0][" + width + "," + topInset + "] arity=" + addInsetsArity
                    + " verify=dumpsys window mLocalInsetsSources (fallback="
                    + formatInsetType(LiveCanvasPolicy.INSET_TYPE_CAPTION_BAR) + " if statusBars filtered)");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Throwable cause = unwrap(failure);
            logger.warn("TASK_TOP_INSET_FAILED display=" + displayId + " task=" + taskId
                    + " type=" + formatInsetType(insetType)
                    + " frame=[0,0][" + width + "," + topInset + "] cause=" + cause, cause);
            return false;
        }
    }

    boolean clearTaskTopInset(
            Object token,
            Object owner,
            int index,
            int insetType,
            int displayId,
            int taskId) {
        if (token == null || owner == null) {
            return false;
        }
        if (removeInsetsSource == null) {
            logger.warn("TASK_TOP_INSET_REMOVE_UNAVAILABLE display=" + displayId + " task=" + taskId
                    + " reason=WindowContainerTransaction.removeInsetsSource missing", null);
            return false;
        }
        try {
            Object transaction = create();
            removeInsetsSource.invoke(transaction, token, owner, index, insetType);
            apply(transaction);
            untrackTopInset(token);
            logger.info("TASK_TOP_INSET_REMOVED display=" + displayId + " task=" + taskId
                    + " type=" + formatInsetType(insetType) + " index=" + index);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Throwable cause = unwrap(failure);
            logger.warn("TASK_TOP_INSET_REMOVE_FAILED display=" + displayId + " task=" + taskId
                    + " type=" + formatInsetType(insetType) + " cause=" + cause, cause);
            return false;
        }
    }

    private static String formatInsetType(int insetType) {
        return LiveCanvasPolicy.insetTypeName(insetType) + "(0x" + Integer.toHexString(insetType) + ")";
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof InvocationTargetException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
