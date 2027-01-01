package cn.paperfly.workbench;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import cn.paperfly.workbench.data.WorkspacePersistence;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Copyable URL scheme catalog for third-party gesture tools and automation apps. */
final class UrlSchemePanel {
    private UrlSchemePanel() {}

    static void show(Activity activity, List<WorkspaceDefinition> savedWorkspaces,
                     Consumer<android.app.Dialog> showDialog) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "外部手势 / URL 调用",
                "轻点任意指令复制链接，粘贴到微手势、Edge Gestures、Tasker 等手势软件即可调用。", 500).panelSurface();
        Context c = dialog.getContext();
        LinearLayout box = dialog.body;

        WorkbenchUi.section(box, "常用快捷指令");
        LinearLayout presetsBox = groupBox(c);
        List<WorkbenchUriPolicy.Preset> presets = WorkbenchUriPolicy.presets();
        for (int i = 0; i < presets.size(); i++) {
            WorkbenchUriPolicy.Preset preset = presets.get(i);
            addCopyRow(activity, c, presetsBox, preset.title, preset.description, preset.uri,
                    i + 1 < presets.size());
        }
        box.addView(presetsBox);

        WorkbenchUi.section(box, "带参数示例");
        LinearLayout examplesBox = groupBox(c);
        addCopyRow(activity, c, examplesBox, "开启工作台全屏", "明确开启全屏（关闭可用 state=off）",
                WorkbenchUriPolicy.SCHEME + "://fullscreen?state=on", true);
        addCopyRow(activity, c, examplesBox, "直接打开指定应用", "将 pkg 替换为目标应用的包名",
                WorkbenchUriPolicy.SCHEME + "://open-app?pkg=com.android.settings", true);
        addCopyRow(activity, c, examplesBox, "切换到指定多任务模式", "支持 stage / parallel / ribbon / opencanvas / onestep / spatial / desktop",
                WorkbenchUriPolicy.SCHEME + "://mode?name=parallel", false);
        box.addView(examplesBox);

        LinearLayout savedContainer = WorkbenchUi.column(c);
        box.addView(savedContainer);
        if (savedWorkspaces != null) {
            renderSavedWorkspaces(activity, c, savedContainer, savedWorkspaces);
        } else {
            WorkspacePersistence.get(activity).library(lib -> {
                if (!activity.isFinishing() && !activity.isDestroyed() && dialog.isShowing()) {
                    renderSavedWorkspaces(activity, c, savedContainer, lib.saved);
                }
            }, ignored -> {});
        }

        dialog.action("完成", false, dialog::dismiss);
        showDialog.accept(dialog);
    }

    private static void renderSavedWorkspaces(Activity activity, Context c, LinearLayout container,
                                              List<WorkspaceDefinition> saved) {
        container.removeAllViews();
        if (saved == null || saved.isEmpty()) return;
        WorkbenchUi.section(container, "已保存的应用组合");
        LinearLayout group = groupBox(c);
        int count = 0;
        for (WorkspaceDefinition def : saved) {
            if (def == null) continue;
            String uri = WorkbenchUriPolicy.workspaceUri(def.id);
            if (uri == null) continue;
            if (count > 0) addHairline(c, group);
            String label = def.name == null || def.name.trim().isEmpty() ? "未命名组合" : def.name.trim();
            addCopyRow(activity, c, group, "打开组合：" + label, "一键切换到该应用组合", uri, false);
            count++;
        }
        if (count > 0) container.addView(group);
    }

    private static LinearLayout groupBox(Context c) {
        LinearLayout group = WorkbenchUi.column(c);
        group.setBackground(WorkbenchUi.groupCard(c, 16));
        group.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 4));
        return group;
    }

    private static void addCopyRow(Activity activity, Context c, LinearLayout parent,
                                   String title, String description, String uri, boolean divider) {
        LinearLayout row = WorkbenchUi.column(c);
        row.setBackground(WorkbenchUi.touch(c, 0, 12));
        row.setFocusable(true);
        row.setPadding(WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 10));

        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = WorkbenchUi.text(c, title, 14, WorkbenchUi.INK);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        top.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        TextView badge = WorkbenchUi.text(c, "复制", 11, WorkbenchUi.ACCENT);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 2));
        android.graphics.drawable.GradientDrawable bg = WorkbenchUi.shape(c, WorkbenchUi.TILE, 8);
        bg.setStroke(Math.max(1, WorkbenchUi.dp(c, 1)), WorkbenchUi.RIM);
        badge.setBackground(bg);
        top.addView(badge);
        row.addView(top);

        if (description != null && !description.isEmpty()) {
            TextView descView = WorkbenchUi.text(c, description, 12, WorkbenchUi.MUTED);
            descView.setPadding(0, WorkbenchUi.dp(c, 2), 0, WorkbenchUi.dp(c, 4));
            row.addView(descView);
        }

        TextView uriView = WorkbenchUi.text(c, uri, 12, WorkbenchUi.ACCENT);
        uriView.setTypeface(Typeface.MONOSPACE);
        uriView.setSingleLine(true);
        uriView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(uriView);

        row.setContentDescription(title + "，" + uri + "，轻点复制");
        row.setOnClickListener(v -> copyUri(activity, title, uri));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (divider) addHairline(c, parent);
    }

    private static void copyUri(Activity activity, String label, String uri) {
        try {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, uri));
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(activity, "已复制：" + uri, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, "已复制指令链接", Toast.LENGTH_SHORT).show();
                }
                return;
            }
        } catch (SecurityException ignored) {
            // Device policy may restrict clipboard writes.
        }
        Toast.makeText(activity, "复制失败，请手动输入：" + uri, Toast.LENGTH_LONG).show();
    }

    private static void addHairline(Context c, LinearLayout parent) {
        View line = new View(c);
        line.setBackgroundColor(WorkbenchUi.LINE);
        parent.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, WorkbenchUi.dp(c, .6f))));
    }
}
