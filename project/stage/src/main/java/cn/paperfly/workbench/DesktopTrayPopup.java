package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import cn.paperfly.workbench.DesktopTrayPolicy.BluetoothState;
import cn.paperfly.workbench.DesktopTrayPolicy.MemoryBrief;
import cn.paperfly.workbench.DesktopTrayPolicy.PowerBrief;
import cn.paperfly.workbench.model.DesktopTrayPreferences;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Item;
import cn.paperfly.workbench.model.DesktopTrayPreferences.Placement;

import static cn.paperfly.workbench.WorkbenchUi.dp;

/** Compact bottom-right popover for the PC extended tray. */
final class DesktopTrayPopup {
    private static final int BT_BLUE = 0xff60cdff;
    private static final int BT_SURFACE = 0x2660cdff;

    interface Actions {
        void onVolumeSeek(int percent);
        void onVolumeSeekDone();
        void onToggleMute();
        void onOpenBluetooth();
        void onOpenPower();
        void onOpenMemory();
        void onScreenshot();
        void onOpenSettings();
    }

    final WorkbenchDialog dialog;
    private final ImageButton muteBtn;
    private final SeekBar volumeBar;
    private final TextView volumeText;
    private final ImageView btIcon;
    private final TextView btTitle;
    private final TextView btSummary;
    private final TextView powerPrimary, powerSecondary;
    private final TextView memoryPrimary, memorySecondary;
    private final View powerTile, memoryTile;
    private boolean updatingSeek;
    private boolean draggingVolume;

    DesktopTrayPopup(Activity activity, View anchor, DesktopTrayPreferences prefs,
                     boolean externalActive, int volumePercent, boolean muted,
                     BluetoothState bluetooth, PowerBrief power, MemoryBrief memory,
                     Actions actions) {
        dialog = new WorkbenchDialog(activity, "拓展托盘", null, 276).menuSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        Context c = dialog.getContext();

        // 1. Volume slider row (only when volume item is enabled).
        if (prefs.placement(Item.VOLUME) != Placement.HIDDEN) {
            LinearLayout volRow = new LinearLayout(c);
            volRow.setGravity(Gravity.CENTER_VERTICAL);
            volRow.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));

            muteBtn = new ImageButton(c);
            muteBtn.setScaleType(ImageView.ScaleType.FIT_CENTER);
            muteBtn.setPadding(dp(c, 6), dp(c, 6), dp(c, 6), dp(c, 6));
            muteBtn.setBackground(WorkbenchUi.touch(c, 0, 8));
            muteBtn.setContentDescription("切换静音");
            muteBtn.setOnClickListener(v -> actions.onToggleMute());
            volRow.addView(muteBtn, new LinearLayout.LayoutParams(dp(c, 32), dp(c, 32)));

            volumeBar = new SeekBar(c);
            volumeBar.setMax(100);
            volumeBar.setProgressTintList(ColorStateList.valueOf(WorkbenchUi.ACCENT));
            volumeBar.setThumbTintList(ColorStateList.valueOf(WorkbenchUi.INK));
            volumeBar.setProgressBackgroundTintList(ColorStateList.valueOf(0x38ffffff));
            volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (fromUser && !updatingSeek) {
                        if (volumeText != null) volumeText.setText(progress <= 0 ? "静音" : progress + "%");
                        actions.onVolumeSeek(progress);
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {
                    draggingVolume = true;
                }
                @Override public void onStopTrackingTouch(SeekBar seekBar) {
                    draggingVolume = false;
                    actions.onVolumeSeekDone();
                }
            });
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, -2, 1f);
            barLp.leftMargin = dp(c, 2);
            barLp.rightMargin = dp(c, 2);
            volRow.addView(volumeBar, barLp);

            volumeText = WorkbenchUi.text(c, "", 12, WorkbenchUi.MUTED_READABLE);
            volumeText.setFontFeatureSettings("tnum");
            volumeText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            volumeText.setMinimumWidth(dp(c, 36));
            volRow.addView(volumeText, new LinearLayout.LayoutParams(-2, -2));

            dialog.body.addView(volRow, new LinearLayout.LayoutParams(-1, -2));
        } else {
            muteBtn = null;
            volumeBar = null;
            volumeText = null;
        }

        // 2. Connected Bluetooth devices row -> opens Android Bluetooth settings.
        if (prefs.placement(Item.BLUETOOTH) != Placement.HIDDEN) {
            if (dialog.body.getChildCount() > 0) addDivider(c, dialog.body);
            LinearLayout btRow = new LinearLayout(c);
            btRow.setGravity(Gravity.CENTER_VERTICAL);
            btRow.setPadding(dp(c, 6), dp(c, 8), dp(c, 6), dp(c, 8));
            btRow.setBackground(WorkbenchUi.touch(c, 0, 10));
            btRow.setFocusable(true);
            btRow.setContentDescription("蓝牙设备，点击跳转系统蓝牙");
            btRow.setOnClickListener(v -> dialog.runAfterDismiss(actions::onOpenBluetooth));

            btIcon = new ImageView(c);
            btIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            btIcon.setPadding(dp(c, 6), dp(c, 6), dp(c, 6), dp(c, 6));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30));
            iconLp.rightMargin = dp(c, 9);
            btRow.addView(btIcon, iconLp);

            LinearLayout btTextCol = WorkbenchUi.column(c);
            LinearLayout btHead = new LinearLayout(c);
            btHead.setGravity(Gravity.CENTER_VERTICAL);
            btTitle = WorkbenchUi.text(c, "", 13, WorkbenchUi.INK);
            btTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            btTitle.setSingleLine();
            btTitle.setEllipsize(TextUtils.TruncateAt.END);
            btHead.addView(btTitle, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView btAction = WorkbenchUi.text(c, "系统蓝牙", 11, BT_BLUE);
            btAction.setPadding(dp(c, 6), 0, 0, 0);
            btHead.addView(btAction, new LinearLayout.LayoutParams(-2, -2));
            btTextCol.addView(btHead, new LinearLayout.LayoutParams(-1, -2));

            btSummary = WorkbenchUi.text(c, "", 11.5f, WorkbenchUi.MUTED);
            btSummary.setSingleLine();
            btSummary.setEllipsize(TextUtils.TruncateAt.END);
            btSummary.setPadding(0, dp(c, 2), 0, 0);
            btTextCol.addView(btSummary, new LinearLayout.LayoutParams(-1, -2));

            btRow.addView(btTextCol, new LinearLayout.LayoutParams(0, -2, 1f));

            ImageView arrow = WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.MUTED);
            LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(c, 14), dp(c, 14));
            arrowLp.leftMargin = dp(c, 4);
            btRow.addView(arrow, arrowLp);

            dialog.body.addView(btRow, new LinearLayout.LayoutParams(-1, -2));
        } else {
            btIcon = null;
            btTitle = null;
            btSummary = null;
        }

        // 3. Compact bottom tiles row (Power / Memory / External Screenshot + Settings).
        if (dialog.body.getChildCount() > 0) addDivider(c, dialog.body);
        LinearLayout tiles = new LinearLayout(c);
        tiles.setOrientation(LinearLayout.HORIZONTAL);
        tiles.setGravity(Gravity.CENTER_VERTICAL);
        tiles.setPadding(0, dp(c, 4), 0, 0);

        if (prefs.placement(Item.POWER) != Placement.HIDDEN) {
            TextView[] pair = addTile(c, tiles, "--", "功耗", WorkbenchUi.INK, 0,
                    () -> dialog.runAfterDismiss(actions::onOpenPower));
            powerPrimary = pair[0];
            powerSecondary = pair[1];
            powerTile = (View) powerPrimary.getParent();
        } else {
            powerPrimary = null;
            powerSecondary = null;
            powerTile = null;
        }

        if (prefs.placement(Item.MEMORY) != Placement.HIDDEN) {
            TextView[] pair = addTile(c, tiles, "--", "内存", WorkbenchUi.INK, 0,
                    () -> dialog.runAfterDismiss(actions::onOpenMemory));
            memoryPrimary = pair[0];
            memorySecondary = pair[1];
            memoryTile = (View) memoryPrimary.getParent();
        } else {
            memoryPrimary = null;
            memorySecondary = null;
            memoryTile = null;
        }

        if (prefs.placement(Item.SCREENSHOT) != Placement.HIDDEN) {
            addTile(c, tiles, "截图", externalActive ? "外屏" : "需外屏",
                    externalActive ? WorkbenchUi.SUCCESS : WorkbenchUi.MUTED,
                    externalActive ? WorkbenchUi.STATUS_ON_BG : 0,
                    () -> dialog.runAfterDismiss(actions::onScreenshot));
        }

        addTile(c, tiles, "设置", "托盘", WorkbenchUi.INK, 0,
                () -> dialog.replaceWith(actions::onOpenSettings));

        dialog.body.addView(tiles, new LinearLayout.LayoutParams(-1, -2));

        updateVolume(volumePercent, muted);
        updateBluetooth(bluetooth);
        updatePower(power);
        updateMemory(memory);
    }

    private static void addDivider(Context c, LinearLayout parent) {
        View line = new View(c);
        line.setBackgroundColor(0x1affffff);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(c, 0.75f)));
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 4);
        parent.addView(line, lp);
    }

    private static TextView[] addTile(Context c, LinearLayout row, String primaryText, String secondaryText,
                                      int primaryColor, int bgColor, Runnable click) {
        LinearLayout tile = WorkbenchUi.column(c);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(c, 4), dp(c, 7), dp(c, 4), dp(c, 7));
        tile.setBackground(WorkbenchUi.touch(c, bgColor, 10));
        tile.setFocusable(true);
        tile.setContentDescription(primaryText + " " + secondaryText);
        tile.setOnClickListener(v -> click.run());

        TextView primary = WorkbenchUi.text(c, primaryText, 12.5f, primaryColor);
        primary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        primary.setFontFeatureSettings("tnum");
        primary.setSingleLine();
        primary.setEllipsize(TextUtils.TruncateAt.END);
        primary.setGravity(Gravity.CENTER);
        tile.addView(primary, new LinearLayout.LayoutParams(-1, -2));

        TextView secondary = WorkbenchUi.text(c, secondaryText, 10.5f, WorkbenchUi.MUTED);
        secondary.setFontFeatureSettings("tnum");
        secondary.setSingleLine();
        secondary.setEllipsize(TextUtils.TruncateAt.END);
        secondary.setGravity(Gravity.CENTER);
        secondary.setPadding(0, dp(c, 2), 0, 0);
        tile.addView(secondary, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        if (row.getChildCount() > 0) lp.leftMargin = dp(c, 4);
        row.addView(tile, lp);
        return new TextView[]{primary, secondary};
    }

    void updateVolume(int percent, boolean muted) {
        if (muteBtn == null || volumeBar == null || volumeText == null) return;
        boolean silent = muted || percent <= 0;
        muteBtn.setImageDrawable(new WorkbenchIcon(
                silent ? WorkbenchIcon.Kind.VOLUME_MUTE : WorkbenchIcon.Kind.VOLUME,
                silent ? WorkbenchUi.DANGER : WorkbenchUi.INK));
        if (draggingVolume) return;
        updatingSeek = true;
        try {
            volumeBar.setProgress(silent ? 0 : percent);
        } finally {
            updatingSeek = false;
        }
        volumeText.setText(silent ? "静音" : percent + "%");
    }

    void updateBluetooth(BluetoothState state) {
        if (btIcon == null || btTitle == null || btSummary == null) return;
        BluetoothState safe = state == null ? BluetoothState.NONE : state;
        boolean btConnected = safe.bluetoothConnected();
        btIcon.setBackground(WorkbenchUi.shape(dialog.getContext(),
                btConnected ? BT_SURFACE : WorkbenchUi.GROUP, 8));
        btIcon.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.BLUETOOTH,
                btConnected ? BT_BLUE : WorkbenchUi.MUTED));
        if (btConnected) {
            btTitle.setText("蓝牙 · 已连 " + safe.bluetoothCount() + " 台");
            btSummary.setText(safe.summary());
        } else if (safe.peripheralCount() > 0) {
            btTitle.setText("蓝牙 · 未连音频");
            btSummary.setText(safe.summary());
        } else {
            btTitle.setText("蓝牙 · 未连接");
            btSummary.setText("点击前往系统蓝牙连接设备");
        }
    }

    void updatePower(PowerBrief brief) {
        if (powerPrimary == null || powerSecondary == null) return;
        PowerBrief safe = brief == null ? PowerBrief.UNAVAILABLE : brief;
        powerPrimary.setText(safe.primary());
        powerSecondary.setText(safe.secondary());
        if (powerTile != null) powerTile.setContentDescription("功耗 " + safe.primary() + " " + safe.secondary());
    }

    void updateMemory(MemoryBrief brief) {
        if (memoryPrimary == null || memorySecondary == null) return;
        MemoryBrief safe = brief == null ? MemoryBrief.UNAVAILABLE : brief;
        memoryPrimary.setText(safe.primary());
        memorySecondary.setText(safe.secondary());
        if (memoryTile != null) memoryTile.setContentDescription("内存 " + safe.primary() + " " + safe.secondary());
    }
}
