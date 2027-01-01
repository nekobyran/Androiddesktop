package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.os.Binder;

import java.lang.reflect.InvocationTargetException;

/** Uses system-checked task transactions from the USB-activated shell process. */
final class TaskTransactionBridge {
    private TaskTransactionBridge() {}

    // This code runs in app_process with shell UID; system Binder permission checks still apply.
    @SuppressLint({"PrivateApi", "BlockedPrivateApi"})
    static String requestFreeform(WorkbenchService.TaskRecord target, int user) {
        int uid = android.os.Process.myUid();
        if (uid != 2000 && uid != 0) return "未转换：请先完成无线或 USB 激活。";
        long identity = Binder.clearCallingIdentity();
        try {
            LiveTaskCompat.Root matched = null;
            for (LiveTaskCompat.Root root : LiveTaskCompat.connect().roots()) {
                if (root.id != target.id) continue;
                if (!isIsolatedTarget(root.id, target.id, root.displayId, root.userId, user,
                        root.activityType(), root.windowingMode(), root.children()) || root.baseActivity == null
                        || !root.baseActivity.flattenToString().equals(target.component)) {
                    return "未转换：任务身份、用户或任务组已变化。";
                }
                if (matched != null) return "未转换：任务身份不唯一。";
                matched = root;
            }
            if (matched == null) return "未转换：没有找到可独立调整的目标任务。";
            Object token = matched.token;
            if (token == null) return "未转换：系统没有提供任务令牌。";
            Class<?> tokenClass = Class.forName("android.window.WindowContainerToken");
            Class<?> transactionClass = Class.forName("android.window.WindowContainerTransaction");
            Object transaction = transactionClass.getConstructor().newInstance();
            transactionClass.getMethod("setWindowingMode", tokenClass, int.class)
                    .invoke(transaction, token, 5);
            transactionClass.getMethod("reorder", tokenClass, boolean.class)
                    .invoke(transaction, token, true);
            Class<?> organizerClass = Class.forName("android.window.WindowOrganizer");
            organizerClass.getMethod("applyTransaction", transactionClass)
                    .invoke(organizerClass.getConstructor().newInstance(), transaction);
            return "已提交系统任务切换请求，等待回读确认；没有修改系统设置。";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Throwable cause = exception instanceof InvocationTargetException
                    && exception.getCause() != null ? exception.getCause() : exception;
            return "系统任务切换不可用：" + cause.getClass().getSimpleName()
                    + (cause.getMessage() == null ? "" : " · " + cause.getMessage());
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /** Never convert a shared root, another display/user, Home, PiP, or a task container. */
    static boolean isIsolatedTarget(int actualId, int expectedId, int display, int owner,
                                    int expectedUser, int activityType, int windowMode, int[] children) {
        return expectedId >= 0 && actualId == expectedId && display == 0
                && owner == expectedUser && expectedUser >= 0 && activityType == 1 && windowMode == 1
                && children != null && children.length == 1 && children[0] == expectedId;
    }
}
