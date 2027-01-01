package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.app.SearchManager;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Sends a specific share to an app already selected by the current live window session. */
@SuppressLint({"PrivateApi", "BlockedPrivateApi"})
final class LiveIntentDispatcher {
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final int SHELL_UID = 2000;
    private static final int PER_USER_RANGE = 100000;
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int MAX_TEXT_LENGTH = 128 * 1024;
    private static final int MAX_URI_COUNT = OneStepTrayState.MAX_IMAGES;
    // ActivityManager start result values, exposed only through the hidden ATM interface.
    private static final int START_SUCCESS = 0;
    private static final int START_TASK_TO_FRONT = 2;
    private static final int START_DELIVERED_TO_TOP = 3;
    private static final Pattern PACKAGE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*");

    private LiveIntentDispatcher() {}

    static boolean validRequest(int displayId, String packageName, int userId, String action,
            String text, String[] uris) {
        if (!validTarget(displayId, packageName, userId)
                || !OneStepSharePolicy.isAllowedTransferAction(action, text, uris)
                || (text != null && text.length() > MAX_TEXT_LENGTH) || !validUris(uris)) return false;
        int count = uris == null ? 0 : uris.length;
        if (Intent.ACTION_VIEW.equals(action)) return count == 0 && OneStepSharePolicy.isSafeViewUri(text);
        if (Intent.ACTION_WEB_SEARCH.equals(action) || Intent.ACTION_SEARCH.equals(action)
                || Intent.ACTION_PROCESS_TEXT.equals(action)) {
            return count == 0 && hasText(text);
        }
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) return count >= 2;
        return count == 1 || (count == 0 && hasText(text));
    }

    private static boolean validTarget(int displayId, String packageName, int userId) {
        return displayId > 0 && userId >= 0 && packageName != null && packageName.length() <= 255
                && PACKAGE_NAME.matcher(packageName).matches() && !TaskTerminationPolicy.isProtectedWorkbenchPackage(packageName);
    }

    private static boolean validUris(String[] uris) {
        if (uris == null) return true;
        if (uris.length > MAX_URI_COUNT) return false;
        for (String uri : uris) if (!OneStepSharePolicy.isSafeShareUri(uri)) return false;
        return true;
    }

    private static boolean hasText(String text) {
        return text != null && !text.trim().isEmpty();
    }

    /**
     * Called by the host on its worker immediately before the Binder call. For a shell
     * launch, revoke this temporary source grant when the call returns. For a same-user
     * Root launch the app retains the grant while the recipient needs to read it.
     */
    static String grantFromHost(Context host, int displayId, String packageName, int userId,
            String[] uris, boolean shellHelper) {
        if (!validTarget(displayId, packageName, userId) || !validUris(uris)) {
            throw new IllegalArgumentException("分享授权目标或素材无效");
        }
        if (uris == null || uris.length == 0) return null;
        int hostUser = Process.myUid() / PER_USER_RANGE;
        boolean viaShell = shellHelper && hostUser == 0;
        if (!viaShell && userId != hostUser) {
            throw new SecurityException("当前连接无法为分身应用授予素材读取权限");
        }
        String recipient = viaShell ? SHELL_PACKAGE : packageName;
        int granted = 0;
        try {
            for (String uri : uris) {
                host.grantUriPermission(recipient, Uri.parse(uri), READ);
                granted++;
            }
            return recipient;
        } catch (RuntimeException error) {
            for (int i = 0; i < granted; i++) revokeReadGrant(host, recipient, uris[i]);
            throw error;
        }
    }

    static void revokeFromHost(Context host, String grantRecipient, String[] uris) {
        if (grantRecipient == null || uris == null) return;
        for (String uri : uris) revokeReadGrant(host, grantRecipient, uri);
    }

    private static void revokeReadGrant(Context host, String recipient, String uri) {
        try {
            host.revokeUriPermission(recipient, Uri.parse(uri), READ);
        } catch (RuntimeException ignored) {
            // A provider can disappear before its temporary grants are revoked.
        }
    }

    static Bundle dispatch(Context context, int displayId, String packageName, int userId,
            String action, String mimeType, String text, String[] uris) {
        return dispatch(context, displayId, packageName, userId, action, mimeType, text, uris,
                Process.myUid(), -1, null);
    }

    /** The task and area are supplied only by the engine after checking window ownership. */
    static Bundle dispatch(Context context, int displayId, String packageName, int userId,
            String action, String mimeType, String text, String[] uris, int sourceUid,
            int taskId, LiveCanvasArea area) {
        return dispatch(context, displayId, packageName, null, userId, action, mimeType, text,
                uris, sourceUid, taskId, area);
    }

    /** Dispatches a verified share intent, optionally pinned to an explicit exported share activity. */
    static Bundle dispatch(Context context, int displayId, String packageName, String activityClass,
            int userId, String action, String mimeType, String text, String[] uris, int sourceUid,
            int taskId, LiveCanvasArea area) {
        if (!validRequest(displayId, packageName, userId, action, text, uris)) {
            return result(false, "分享请求无效", false);
        }
        String requestedClass = activityClass == null || activityClass.isEmpty() ? null : activityClass;
        if (requestedClass != null && !TransferPolicy.isValidActivityClass(requestedClass)) {
            return result(false, "分享入口无效", false);
        }
        int helperUid = Process.myUid();
        boolean privileged = helperUid == 0 || helperUid == SHELL_UID;
        int sourceUser = sourceUid / PER_USER_RANGE;
        if ((privileged && taskId < 0) || (!privileged && userId != sourceUser)) {
            return result(false, "缺少已核实的分享目标窗口", false);
        }
        try {
            boolean hasStreams = uris != null && uris.length != 0;
            String type = OneStepSharePolicy.sanitizeMimeType(mimeType);
            if (!hasStreams && "*/*".equals(type)) type = "text/plain";
            Intent intent = new Intent(action).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Intent.ACTION_VIEW.equals(action)) {
                intent.setData(Uri.parse(text.trim()));
            } else if (Intent.ACTION_WEB_SEARCH.equals(action) || Intent.ACTION_SEARCH.equals(action)) {
                intent.putExtra(SearchManager.QUERY, text);
            } else if (Intent.ACTION_PROCESS_TEXT.equals(action)) {
                intent.setType("text/plain");
                intent.putExtra(Intent.EXTRA_PROCESS_TEXT, text);
                intent.putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true);
            } else {
                intent.setType(type);
                if (hasText(text)) intent.putExtra(Intent.EXTRA_TEXT, text);
            }
            ActivityInfo receiver = resolveReceiver(context, intent, userId, sourceUid, requestedClass);
            if (receiver == null && requestedClass != null && !"*/*".equals(type)
                    && (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action))) {
                Intent wildcard = new Intent(intent).setType("*/*");
                receiver = resolveReceiver(context, wildcard, userId, sourceUid, requestedClass);
            }
            if (receiver == null) return result(false, "目标应用没有可用的分享入口", true);
            intent.setClassName(receiver.packageName, receiver.name);
            if (hasStreams && !attachStreams(context, intent, uris, sourceUid, receiver.applicationInfo.uid, privileged)) {
                return result(false, "无法核实分享素材的读取授权", true);
            }
            ActivityOptions options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
            if (area != null) area.applyLaunchArea(options);
            if (taskId >= 0) ActivityOptions.class.getMethod("setLaunchTaskId", int.class).invoke(options, taskId);
            if (!privileged) {
                context.startActivity(intent, options.toBundle());
            } else {
                int status = startInHelper(context, intent, options, userId);
                if (status == START_TASK_TO_FRONT && taskId >= 0) {
                    // Some share proxy activities (e.g. WeChat/Weibo composers) use separate task
                    // affinities and return START_TASK_TO_FRONT when forced into the main taskId.
                    // Retry pinned strictly to our owned displayId (and LiveCanvasArea if present).
                    ActivityOptions displayOnly = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
                    if (area != null) area.applyLaunchArea(displayOnly);
                    status = startInHelper(context, intent, displayOnly, userId);
                }
                if (status == START_TASK_TO_FRONT) {
                    return result(false, "系统只确认切换了目标任务，可改用备用方式", true);
                }
                if (status != START_SUCCESS && status != START_DELIVERED_TO_TOP) {
                    return result(false, "系统拒绝投递分享请求（" + status + "）", true);
                }
            }
            return result(true, "分享请求已提交", false);
        } catch (Exception | LinkageError error) {
            Throwable cause = error instanceof InvocationTargetException && error.getCause() != null
                    ? error.getCause() : error;
            // Intent payloads, URI strings and platform exception messages can contain private data.
            Log.w("WorkbenchLive", "Share request failed: " + cause.getClass().getSimpleName());
            return result(false, "系统暂时无法向此窗口投递分享", true);
        }
    }

    private static ActivityInfo resolveReceiver(Context context, Intent intent, int targetUser,
            int sourceUid, String requestedClass)
            throws ReflectiveOperationException {
        PackageManager packages = context.getPackageManager();
        String act = intent.getAction();
        int queryFlags = (Intent.ACTION_WEB_SEARCH.equals(act) || Intent.ACTION_SEARCH.equals(act))
                ? 0 : PackageManager.MATCH_DEFAULT_ONLY;
        List<ResolveInfo> handlers;
        if (targetUser == Process.myUid() / PER_USER_RANGE) {
            handlers = packages.queryIntentActivities(intent, queryFlags);
        } else {
            @SuppressWarnings("unchecked")
            List<ResolveInfo> acrossUsers = (List<ResolveInfo>) PackageManager.class
                    .getMethod("queryIntentActivitiesAsUser", Intent.class, int.class, int.class)
                    .invoke(packages, intent, queryFlags, targetUser);
            handlers = acrossUsers;
        }
        if (handlers == null) return null;
        for (ResolveInfo entry : handlers) {
            ActivityInfo info = entry.activityInfo;
            if (!AppLaunchEntries.isPublicEntry(info) || !intent.getPackage().equals(info.packageName)
                    || info.applicationInfo.uid / PER_USER_RANGE != targetUser) continue;
            if (requestedClass != null && !requestedClass.equals(info.name)) continue;
            if (info.permission == null || context.checkPermission(info.permission, -1, sourceUid)
                    == PackageManager.PERMISSION_GRANTED) return info;
        }
        return null;
    }

    private static boolean attachStreams(Context context, Intent intent, String[] rawUris,
            int sourceUid, int targetUid, boolean privileged) throws ReflectiveOperationException {
        int sourceUser = sourceUid / PER_USER_RANGE;
        boolean forwardShellGrant = privileged && Process.myUid() == SHELL_UID && sourceUser == 0;
        Context sourceContext = forUser(context, sourceUser);
        ArrayList<Uri> streams = new ArrayList<>(rawUris.length);
        boolean canGrantAll = forwardShellGrant;
        boolean targetCanReadAll = true;
        for (String rawUri : rawUris) {
            Uri uri = Uri.parse(rawUri);
            if (privileged) {
                if (!callerCanRead(sourceContext, uri, sourceUid)) return false;
                if (canGrantAll) canGrantAll = callerCanRead(sourceContext, uri, SHELL_UID);
                if (targetCanReadAll) {
                    targetCanReadAll = targetUid / PER_USER_RANGE == sourceUser
                            ? callerCanRead(sourceContext, uri, targetUid)
                            : hasExplicitReadGrant(sourceContext, uri, targetUid);
                }
            }
            streams.add(qualifySourceUser(uri, sourceUser, targetUid / PER_USER_RANGE));
        }
        if (privileged && !canGrantAll && !targetCanReadAll) return false;
        if (!privileged || canGrantAll) intent.addFlags(READ);
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams);
        } else {
            intent.putExtra(Intent.EXTRA_STREAM, streams.get(0));
        }
        ClipData clip = new ClipData(WorkspaceModeSpec.ONE_STEP_LABEL, new String[]{intent.getType()}, new ClipData.Item(streams.get(0)));
        for (int i = 1; i < streams.size(); i++) clip.addItem(new ClipData.Item(streams.get(i)));
        intent.setClipData(clip);
        return true;
    }

    private static boolean callerCanRead(Context sourceContext, Uri uri, int uid) throws ReflectiveOperationException {
        if (hasExplicitReadGrant(sourceContext, uri, uid)) return true;
        ProviderInfo provider = sourceContext.getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
        if (provider == null || provider.applicationInfo == null) return false;
        if (provider.applicationInfo.uid == uid) return true;
        // This performs permission checks only. The helper never opens or reads shared files.
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                int permission = (Integer) Context.class.getMethod("checkContentUriPermissionFull",
                        Uri.class, int.class, int.class, int.class).invoke(sourceContext, uri, -1, uid, READ);
                if (permission == PackageManager.PERMISSION_GRANTED) return true;
            } catch (NoSuchMethodException unavailable) {
                // A vendor API preview may still provide the older MediaStore check.
            }
        }
        if (!"media".equals(uri.getAuthority())) return false;
        return (Integer) ContentResolver.class.getMethod("checkUriPermission", Uri.class, int.class, int.class)
                .invoke(sourceContext.getContentResolver(), uri, uid, READ) == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean hasExplicitReadGrant(Context sourceContext, Uri uri, int uid) {
        return sourceContext.checkUriPermission(uri, -1, uid, READ) == PackageManager.PERMISSION_GRANTED;
    }

    private static Context forUser(Context context, int userId) throws ReflectiveOperationException {
        if (userId == Process.myUid() / PER_USER_RANGE) return context;
        return (Context) Context.class.getMethod("createContextAsUser", UserHandle.class, int.class)
                .invoke(context, UserHandle.getUserHandleForUid(userId * PER_USER_RANGE), 0);
    }

    private static Uri qualifySourceUser(Uri uri, int sourceUser, int targetUser) {
        if (sourceUser == targetUser && sourceUser == Process.myUid() / PER_USER_RANGE) return uri;
        // User-qualified authorities are generated here from the authenticated owner's UID.
        return uri.buildUpon().encodedAuthority(sourceUser + "@" + uri.getEncodedAuthority()).build();
    }

    private static int startInHelper(Context context, Intent intent, ActivityOptions options, int userId)
            throws ReflectiveOperationException {
        // The standalone helper lacks a registered app ActivityThread. Use the same narrow
        // typed ATM call for shell and Root, with no caller-supplied options or commands.
        Object manager = LiveTaskCompat.connect().manager();
        Class<?> atm = Class.forName("android.app.IActivityTaskManager");
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            // Android 10 has no callingFeatureId between the package and the intent.
            return (Integer) atm.getMethod("startActivityAsUser",
                    Class.forName("android.app.IApplicationThread"), String.class, Intent.class,
                    String.class, IBinder.class, String.class, int.class, int.class, Class.forName("android.app.ProfilerInfo"),
                    Bundle.class, int.class).invoke(manager, null, context.getPackageName(), intent,
                            intent.getType(), null, null, 0, 0, null, options.toBundle(), userId);
        }
        return (Integer) atm.getMethod("startActivityAsUser",
                Class.forName("android.app.IApplicationThread"), String.class, String.class, Intent.class,
                String.class, IBinder.class, String.class, int.class, int.class, Class.forName("android.app.ProfilerInfo"),
                Bundle.class, int.class).invoke(manager, null, context.getPackageName(), null, intent,
                        intent.getType(), null, null, 0, 0, null, options.toBundle(), userId);
    }

    static Bundle result(boolean success, String detail, boolean fallbackSuggested) {
        Bundle result = new Bundle();
        result.putBoolean("success", success);
        result.putString("detail", detail);
        result.putBoolean("fallbackSuggested", fallbackSuggested);
        return result;
    }
}
