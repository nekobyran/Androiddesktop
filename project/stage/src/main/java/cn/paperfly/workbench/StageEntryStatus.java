package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Local-only entry feedback. Never starts a task or changes display ownership. */
final class StageEntryStatus {
    private final FrameLayout root;
    private final Handler main;
    private final Runnable hide = this::clear;
    private FrameLayout panel;
    private final Runnable preparing = () -> show("正在准备工作台…");

    StageEntryStatus(FrameLayout root, Handler main) {
        this.root = root;
        this.main = main;
    }

    void awaitingScene() {
        main.postDelayed(preparing, 650);
    }

    void reconnecting() {
        clear();
        show("Shizuku 连接中断，正在重新连接…");
    }

    void awaitingDesktop() {
        clear();
        show("正在恢复 PC 多窗口…");
        // An invalidated shortcut, failed reclaim or a lock prompt must not hide
        // the existing retry controls indefinitely.
        main.postDelayed(hide, 1800);
    }

    private void show(String text) {
        if (panel != null) return;
        Context context = root.getContext();
        panel = new FrameLayout(context);
        panel.setClickable(true);
        panel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        panel.setBackgroundColor(HomeScreen.paperColor(context));
        TextView label = WorkbenchUi.text(context, text, 15, HomeScreen.inkColor(context));
        label.setGravity(Gravity.CENTER);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Drawable icon = context.getDrawable(R.drawable.ic_workbench);
        int edge = WorkbenchUi.dp(context, 48);
        icon.setBounds(0, 0, edge, edge);
        label.setCompoundDrawables(null, icon, null, null);
        label.setCompoundDrawablePadding(WorkbenchUi.dp(context, 14));
        panel.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(panel, new FrameLayout.LayoutParams(-1, -1));
    }

    void cancelTimers() {
        main.removeCallbacks(preparing);
        main.removeCallbacks(hide);
    }

    void clear() {
        cancelTimers();
        if (panel != null) {
            root.removeView(panel);
            panel = null;
        }
    }
}
