package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class WorkspaceShortcuts {
    static final String EXTRA_ID = "workspace_id";
    // Serialize launcher updates in save order, releasing the worker when idle.
    private static final Executor IO = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private static final PendingPins PINS = new PendingPins();

    // Main thread only. Invalidate only the affected combination, never an unrelated request.
    static final class PendingPins {
        private final Map<String, Object> tokens = new HashMap<>();

        Object begin(String id) {
            Object token = new Object();
            tokens.put(id, token);
            return token;
        }

        void cancel(String id) { tokens.remove(id); }
        boolean finish(String id, Object token) { return tokens.remove(id, token); }
    }

    static void pin(Activity activity, WorkspaceDefinition definition) {
        publish(activity.getApplicationContext(), definition, activity);
    }

    /** Always resolve the current draft. Do not embed a list of apps or a display identifier. */
    static void pinDesktop(Activity host) {
        Context context = host.getApplicationContext();
        IO.execute(() -> {
            try {
                ShortcutManager manager = context.getSystemService(ShortcutManager.class);
                if (manager == null || !manager.isRequestPinShortcutSupported()) {
                    toast(context, "当前桌面不支持添加快捷方式");
                    return;
                }
                WorkspaceMode mode = WorkspaceMode.PC_DESKTOP;
                String uri = WorkbenchUriPolicy.Command.mode(mode).toCanonicalUri();
                Intent launch = new Intent(Intent.ACTION_VIEW, Uri.parse(uri), context, WorkbenchUriActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ShortcutInfo shortcut = new ShortcutInfo.Builder(context, "mode-desktop")
                        .setShortLabel(WorkspaceModeSpec.of(mode).label)
                        .setIcon(Icon.createWithResource(context, R.drawable.ic_workbench))
                        .setIntent(launch).build();
                host.runOnUiThread(() -> requestPin(host, manager, shortcut));
            } catch (RuntimeException unavailable) {
                toast(context, "暂时无法创建 PC 入口");
            }
        });
    }

    static void refresh(Context context, WorkspaceDefinition definition) {
        publish(context.getApplicationContext(), definition, null);
    }

    private static void publish(Context context, WorkspaceDefinition definition, Activity pinHost) {
        if (pinHost == null) PINS.cancel(definition.id);
        Object token = pinHost == null ? null : PINS.begin(definition.id);
        IO.execute(() -> {
            Runnable confirmation = null;
            try {
                ShortcutManager manager = context.getSystemService(ShortcutManager.class);
                if (manager == null || (pinHost != null && !manager.isRequestPinShortcutSupported())) {
                    if (pinHost != null) toast(context, "当前桌面不支持添加快捷方式");
                    return;
                }
                String id = "workspace-" + definition.id;
                boolean pinned = manager.getPinnedShortcuts().stream().anyMatch(s -> id.equals(s.getId()));
                if (!pinned && pinHost == null) return;

                Icon icon;
                try {
                    icon = WorkspaceShortcutIcon.create(context, definition,
                            Math.min(manager.getIconMaxWidth(), manager.getIconMaxHeight()));
                } catch (RuntimeException badDrawable) {
                    icon = Icon.createWithResource(context, R.drawable.ic_workbench);
                }
                ShortcutInfo shortcut = new ShortcutInfo.Builder(context, id)
                        .setShortLabel(definition.name).setIcon(icon)
                        .setIntent(new Intent(Intent.ACTION_VIEW,
                                Uri.parse(WorkbenchUriPolicy.Command.workspace(definition.id).toCanonicalUri()),
                                context, WorkbenchUriActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).build();
                // Re-pinning an existing ID alone does not replace its old metadata.
                if (pinned && !manager.updateShortcuts(Collections.singletonList(shortcut))) {
                    toast(context, "桌面快捷方式暂未更新，请稍后重试");
                    return;
                }
                if (pinHost != null) confirmation = () -> requestPin(pinHost, manager, shortcut);
            } catch (RuntimeException unavailable) {
                toast(context, "暂时无法更新桌面快捷方式");
            } finally {
                if (pinHost != null) {
                    Runnable ready = confirmation;
                    pinHost.runOnUiThread(() -> {
                        if (PINS.finish(definition.id, token) && ready != null) ready.run();
                    });
                }
            }
        });
    }

    private static void requestPin(Activity activity, ShortcutManager manager, ShortcutInfo shortcut) {
        if (activity.isFinishing() || activity.isDestroyed()
                || activity.getWindow().getDecorView().getWindowVisibility() != View.VISIBLE) return;
        try {
            if (activity instanceof StageActivity stage) stage.holdForPin();
            boolean accepted = manager.requestPinShortcut(shortcut, null);
            toast(activity, accepted ? "如有提示请确认，未添加请检查「桌面快捷方式」权限" : "桌面未接受添加请求");
        } catch (RuntimeException unavailable) {
            toast(activity, "暂时无法添加桌面快捷方式");
        }
    }

    static void disable(Activity activity, String id) {
        PINS.cancel(id);
        Context context = activity.getApplicationContext();
        IO.execute(() -> {
            try {
                ShortcutManager manager = context.getSystemService(ShortcutManager.class);
                if (manager != null) manager.disableShortcuts(Collections.singletonList("workspace-" + id), "工作台组合已删除");
            } catch (RuntimeException unavailable) {
                toast(context, "组合已删除，桌面快捷方式未能停用");
            }
        });
    }

    private static void toast(Context context, String text) {
        context.getMainExecutor().execute(() -> Toast.makeText(context, text, Toast.LENGTH_LONG).show());
    }
}
