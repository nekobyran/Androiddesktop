package cn.paperfly.workbench;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.model.NotificationTargets;
import cn.paperfly.workbench.model.NotificationTargets.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Remains open across the two independent system grants. Settings never grant access themselves. */
final class NotificationSettingsPanel {
    static final int REQUEST_POST = 712;
    final WorkbenchDialog dialog;
    private final Activity host;
    private final ComponentName listener;
    private final Map<Target, String> windows;
    private final Consumer<NotificationTargets> save;
    private NotificationTargets choices;
    private boolean requested;

    NotificationSettingsPanel(Activity host, Map<Target, String> windows, NotificationTargets choices,
                              Consumer<NotificationTargets> save) {
        this(host, null, windows, choices, save, null);
    }

    NotificationSettingsPanel(Activity host, View anchor, Map<Target, String> windows, NotificationTargets choices,
                              Consumer<NotificationTargets> save, Runnable onBack) {
        this.host = host;
        this.windows = windows;
        this.choices = choices;
        this.save = save;
        listener = new ComponentName(host, WorkbenchNotificationListener.class);
        dialog = new WorkbenchDialog(host, "通知跳转",
                "点「在工作台打开」直接回到已有窗口，原通知仍按系统方式打开", 440).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) {
            dialog.backAction("全部设置", onBack);
            dialog.action("返回全部设置", false, () -> dialog.runAfterDismiss(onBack));
        }
        refresh();
    }

    void refresh() {
        dialog.body.removeAllViews();
        NotificationManager manager = host.getSystemService(NotificationManager.class);
        boolean access = manager.isNotificationListenerAccessGranted(listener);
        boolean enabled = manager.areNotificationsEnabled();
        NotificationChannel channel = manager.getNotificationChannel(WorkbenchNotificationListener.CHANNEL);
        boolean blocked = channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;

        LinearLayout permGroup = dialog.settingsGroup("系统权限", "两项均需开启");
        dialog.settingsRow(permGroup,
                access ? WorkbenchIcon.Kind.CHECK : WorkbenchIcon.Kind.SLIDERS,
                "通知使用权",
                access ? "已允许 · 仅响应下方勾选应用" : "允许工作台接收系统通知",
                access ? "已允许" : "未开启",
                access, true, true, false, this::accessSettings);
        boolean postOk = enabled && !blocked;
        dialog.settingsRow(permGroup,
                postOk ? WorkbenchIcon.Kind.CHECK : WorkbenchIcon.Kind.SLIDERS,
                "发送通知",
                enabled && blocked ? "开启「在工作台打开」通知类别" : (postOk ? "已允许显示跳转入口" : "允许显示跳转入口"),
                postOk ? "已允许" : "未开启",
                postOk, true, false, false, () -> postSettings(enabled && blocked));
        note("系统会授予全部通知访问权限，但工作台仅对已勾选应用提供静音入口，不解析或保存消息正文。");

        LinearLayout appGroup = dialog.settingsGroup("启用通知跳转的应用", "按应用勾选");
        List<AppOption> items = new ArrayList<>();
        for (Map.Entry<Target, String> entry : windows.entrySet()) {
            Target target = entry.getKey();
            items.add(new AppOption(target, entry.getValue(),
                    target.userId() == 0 ? "主应用" : "分身 · 用户 " + target.userId()));
        }
        for (Target target : choices.enabled()) {
            if (!windows.containsKey(target)) {
                items.add(new AppOption(target, target.packageName(),
                        (target.userId() == 0 ? "主应用" : "分身 · 用户 " + target.userId()) + " · 未在工作台打开"));
            }
        }
        if (items.isEmpty()) {
            TextView empty = WorkbenchUi.text(dialog.getContext(), "先把需要的应用加入工作台，即可在此勾选。", 13, WorkbenchUi.MUTED_READABLE);
            empty.setPadding(WorkbenchUi.dp(host, 14), WorkbenchUi.dp(host, 14), WorkbenchUi.dp(host, 14), WorkbenchUi.dp(host, 14));
            appGroup.addView(empty);
        } else {
            for (int i = 0; i < items.size(); i++) {
                AppOption item = items.get(i);
                boolean dividerBelow = i + 1 < items.size();
                dialog.switchRowLive(appGroup, WorkbenchIcon.Kind.APPS, item.title, item.detail,
                        choices.enabled().contains(item.target), true, dividerBelow,
                        on -> on ? "已启用" : null,
                        null,
                        checked -> {
                            choices = choices.with(item.target, checked);
                            save.accept(choices);
                        });
            }
            note("每个应用只保留最新入口；同一应用多开多个窗口时暂不跳转。");
        }
    }

    private static final class AppOption {
        final Target target;
        final String title;
        final String detail;
        AppOption(Target target, String title, String detail) {
            this.target = target;
            this.title = title;
            this.detail = detail;
        }
    }

    private void note(String text) {
        TextView label = WorkbenchUi.text(dialog.getContext(), text, 12, WorkbenchUi.MUTED_READABLE);
        label.setLineSpacing(0f, 1.2f);
        int h = WorkbenchUi.dp(host, 6), v = WorkbenchUi.dp(host, 7);
        label.setPadding(h, v, h, 0);
        dialog.body.addView(label);
    }

    private void accessSettings() {
        if (Build.VERSION.SDK_INT >= 30 && open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener.flattenToString()))) return;
        if (!open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) settingsUnavailable();
    }

    private void postSettings(boolean channelBlocked) {
        if (Build.VERSION.SDK_INT >= 33 && !requested
                && host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requested = true;
            host.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_POST);
            return;
        }
        if (channelBlocked && open(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, WorkbenchNotificationListener.CHANNEL))) return;
        if (!open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, host.getPackageName()))) settingsUnavailable();
    }

    private boolean open(Intent intent) {
        try { host.startActivity(intent); return true; }
        catch (RuntimeException unavailable) { return false; }
    }

    private void settingsUnavailable() {
        Toast.makeText(host, "请在系统设置中管理工作台的通知权限", Toast.LENGTH_LONG).show();
    }
}
