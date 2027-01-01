package cn.paperfly.workbench;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.external.ExternalDisplayPolicy.PointerSensitivity;
import cn.paperfly.workbench.external.ExternalDisplayPreferences;
import cn.paperfly.workbench.model.MouseSpeed;
import cn.paperfly.workbench.model.WorkspaceMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Unified settings & mode switcher panel for external monitor projection.
 * Uses grouped cards, frameless segmented tracks, in-place live toggles (no unexpected dismissal),
 * and full breadcrumb back navigation.
 */
final class ExternalDisplayPanel {
    interface Actions {
        void onOutputMode();
        void onRecoverPicture();
        void onTrackpad();
        void onKeyboard(boolean onPhone);
        void onSelectMode(ExternalDisplayPolicy.Mode mode);
        void onSelectDefaultWorkspaceMode(WorkspaceMode mode);
        void onSelectScale(ExternalDisplayPolicy.DisplayScale scale);
        default void onSelectCustomDpi(int dpi) {}
        default void onResetGlobalDpi() {}
        void onSelectActiveAppScale(ExternalDisplayPolicy.AppScalePreset preset);
        void onSelectAspectMode(ExternalDisplayPolicy.AspectMode aspectMode);
        boolean nativeMouse();
        void onMouseSpeed(int percent);
        void onSelectSensitivity(float sensitivity);
        void onTogglePrivacyCurtain();
        default void onSetPrivacyCurtain(boolean enabled) { onTogglePrivacyCurtain(); }
        void onToggleNaturalScroll(boolean enabled);
        boolean activeAppTouchScroll();
        void onToggleAppTouchScroll(boolean enabled);
        void onTogglePromptOnConnect(boolean enabled);
    }

    private static final Object PRIVACY_SWITCH_TAG = new Object();
    private static final Object PRIVACY_SYNCING_TAG = new Object();
    private static final Object SCALE_TITLE_TAG = new Object();
    private static final Object APP_SCALE_TITLE_TAG = new Object();
    private static final Object DPI_BINDING_TAG = new Object();

    private static final class DpiPanelBinding extends LinearLayout {
        final TextView valueView;
        final TextView resetView;
        final List<TextView> presetButtons = new ArrayList<>();
        final int[] presetValues = new int[5];
        final TextView minusView;
        final TextView plusView;
        final SeekBar slider;
        final StageMenu.SliderDragController drag = new StageMenu.SliderDragController();
        boolean syncing;
        int lastWidth = 1920;
        int lastHeight = 1080;
        int currentDpi = 181;
        int defaultDpi = 181;
        boolean customActive;

        DpiPanelBinding(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setTag(DPI_BINDING_TAG);
            LinearLayout header = new LinearLayout(c);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 6));
            TextView title = WorkbenchUi.text(c, "全局 DPI 调节", 12, WorkbenchUi.MUTED_READABLE);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            valueView = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
            valueView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            valueView.setFontFeatureSettings("tnum");
            header.addView(valueView);
            resetView = WorkbenchUi.text(c, "默认", 12, WorkbenchUi.INK);
            resetView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            resetView.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 2));
            resetView.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 99));
            resetView.setFocusable(true);
            resetView.setContentDescription("恢复默认全局 DPI");
            LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
            resetLp.leftMargin = WorkbenchUi.dp(c, 8);
            header.addView(resetView, resetLp);
            addView(header, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout presetTrack = buildTrack(c);
            for (int i = 0; i < presetValues.length; i++) {
                TextView btn = buildSegOption(c, "", false, true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 34), 1f);
                if (i > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
                presetTrack.addView(btn, lp);
                presetButtons.add(btn);
            }
            addView(presetTrack, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout sliderBox = WorkbenchUi.column(c);
            sliderBox.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 5));
            sliderBox.setBackground(WorkbenchUi.field(c, 11));
            LinearLayout controls = new LinearLayout(c);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            minusView = stepButton(c, "−", "调小全局 DPI");
            plusView = stepButton(c, "+", "调大全局 DPI");
            slider = new SeekBar(c);
            slider.setMax(ExternalDisplayPolicy.customDpiSliderMax());
            slider.setProgressTintList(ColorStateList.valueOf(WorkbenchUi.ACCENT));
            slider.setThumbTintList(ColorStateList.valueOf(0xffffffff));
            slider.setProgressBackgroundTintList(ColorStateList.valueOf(0x30ffffff));
            slider.setContentDescription("全局 DPI 滑块");
            controls.addView(minusView, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 32), WorkbenchUi.dp(c, 32)));
            LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 34), 1f);
            seekLp.leftMargin = WorkbenchUi.dp(c, 6);
            seekLp.rightMargin = WorkbenchUi.dp(c, 6);
            controls.addView(slider, seekLp);
            controls.addView(plusView, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 32), WorkbenchUi.dp(c, 32)));
            sliderBox.addView(controls, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout ends = new LinearLayout(c);
            ends.setPadding(WorkbenchUi.dp(c, 2), 0, WorkbenchUi.dp(c, 2), 0);
            ends.addView(WorkbenchUi.text(c, "字更小 · 容纳更多", 11, WorkbenchUi.MUTED),
                    new LinearLayout.LayoutParams(0, -2, 1));
            ends.addView(WorkbenchUi.text(c, "字更大 · 更清晰", 11, WorkbenchUi.MUTED));
            sliderBox.addView(ends, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, -2);
            boxLp.topMargin = WorkbenchUi.dp(c, 6);
            addView(sliderBox, boxLp);
        }

        private static TextView stepButton(Context c, String label, String desc) {
            TextView tv = WorkbenchUi.text(c, label, 15, WorkbenchUi.INK);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setGravity(Gravity.CENTER);
            tv.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 9));
            tv.setFocusable(true);
            tv.setContentDescription(desc);
            return tv;
        }

        void sync(int width, int height, int effectiveDpi, int customDpi) {
            Context c = getContext();
            lastWidth = width;
            lastHeight = height;
            defaultDpi = ExternalDisplayPolicy.defaultDensityDpi(width, height);
            currentDpi = effectiveDpi > 0 ? effectiveDpi : defaultDpi;
            customActive = customDpi > 0;
            int[] presets = ExternalDisplayPolicy.quickDpiOptions(width, height);
            for (int i = 0; i < presetButtons.size(); i++) {
                int dpi = i < presets.length ? presets[i] : defaultDpi;
                presetValues[i] = dpi;
                TextView btn = presetButtons.get(i);
                btn.setText(Integer.toString(dpi));
                btn.setContentDescription("全局 DPI " + dpi);
                applySegState(c, btn, dpi == currentDpi, true);
            }
            if (!drag.isDragging()) {
                valueView.setText(currentDpi + " DPI");
                resetView.setVisibility(customActive || currentDpi != defaultDpi ? View.VISIBLE : View.GONE);
                minusView.setEnabled(currentDpi > ExternalDisplayPolicy.MIN_CUSTOM_DPI);
                minusView.setAlpha(minusView.isEnabled() ? 1f : 0.4f);
                plusView.setEnabled(currentDpi < ExternalDisplayPolicy.MAX_CUSTOM_DPI);
                plusView.setAlpha(plusView.isEnabled() ? 1f : 0.4f);
                syncing = true;
                try {
                    slider.setProgress(ExternalDisplayPolicy.customDpiToProgress(currentDpi));
                } finally {
                    syncing = false;
                }
            }
        }
    }

    private ExternalDisplayPanel() {}

    static void syncScaleLabels(WorkbenchDialog dialog, int width, int height) {
        syncScaleAndDpi(dialog, width, height, null, ExternalDisplayPolicy.defaultDensityDpi(width, height), 0);
    }

    static void syncScaleAndDpi(WorkbenchDialog dialog, int width, int height,
            ExternalDisplayPolicy.DisplayScale activeScale, int effectiveDpi, int customDpi) {
        if (dialog == null) return;
        boolean fullHd = ExternalDisplayPolicy.isFullHdViewport(width, height);
        TextView title = dialog.findPanelViewWithTag(SCALE_TITLE_TAG);
        if (title != null) {
            if (effectiveDpi > 0) {
                title.setText(customDpi > 0
                        ? "外屏桌面缩放（自定义 " + effectiveDpi + " DPI）"
                        : "外屏桌面缩放（当前 " + effectiveDpi + " DPI）");
            } else {
                title.setText(fullHd ? "外屏桌面缩放（DPI）" : "外屏桌面缩放");
            }
        }
        Context c = dialog.getContext();
        for (ExternalDisplayPolicy.DisplayScale scale : ExternalDisplayPolicy.DisplayScale.values()) {
            TextView button = dialog.findPanelViewWithTag(scale);
            if (button == null) continue;
            button.setText(scale.optionLabel(fullHd));
            if (activeScale != null) {
                applySegState(c, button, customDpi <= 0 && scale == activeScale, true);
            }
        }
        View dpiView = dialog.findPanelViewWithTag(DPI_BINDING_TAG);
        if (dpiView instanceof DpiPanelBinding binding) {
            binding.sync(width, height, effectiveDpi, customDpi);
        }
    }

    static void syncActiveAppScale(WorkbenchDialog dialog, String appName,
                                   ExternalDisplayPolicy.AppScalePreset preset, int customDpi) {
        if (dialog == null || appName == null || appName.isEmpty()) return;
        View titleView = dialog.findPanelViewWithTag(APP_SCALE_TITLE_TAG);
        if (!(titleView instanceof TextView title)) return;
        boolean hasCustomDpi = customDpi >= ExternalDisplayPolicy.APP_DPI_MIN
                && customDpi <= ExternalDisplayPolicy.APP_DPI_MAX;
        title.setText(hasCustomDpi
                ? "当前应用独立缩放 · " + appName + "（固定 " + customDpi + " DPI）"
                : "当前应用独立缩放 · " + appName);
        ExternalDisplayPolicy.AppScalePreset active = hasCustomDpi
                ? null
                : (preset == null ? ExternalDisplayPolicy.AppScalePreset.AUTO : preset);
        Context c = dialog.getContext();
        for (ExternalDisplayPolicy.AppScalePreset option : ExternalDisplayPolicy.AppScalePreset.values()) {
            View button = dialog.findPanelViewWithTag(option);
            if (button instanceof TextView tv) {
                applySegState(c, tv, option == active, true);
            }
        }
    }

    static void syncPrivacyCurtain(WorkbenchDialog dialog, boolean enabled) {
        if (dialog == null) return;
        View v = dialog.findPanelViewWithTag(PRIVACY_SWITCH_TAG);
        if (!(v instanceof android.widget.Switch)) return;
        android.widget.Switch sw = (android.widget.Switch) v;
        if (sw.isChecked() == enabled) return;
        sw.setTag(R.id.stage_direct_style, PRIVACY_SYNCING_TAG);
        try {
            sw.setChecked(enabled);
        } finally {
            sw.setTag(R.id.stage_direct_style, null);
        }
    }

    static WorkbenchDialog create(Activity activity,
            ExternalDisplayPolicy.DisplayInfo connectedDisplay,
            ExternalDisplayPolicy.Mode activeMode,
            ExternalDisplayPreferences prefs,
            String activeAppName,
            ExternalDisplayPolicy.AppScalePreset activeAppScale,
            boolean privacyCurtainActive,
            Actions actions) {
        return create(activity, null, connectedDisplay, activeMode, prefs, activeAppName, activeAppScale,
                privacyCurtainActive, actions, null);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static WorkbenchDialog create(Activity activity,
            View anchor,
            ExternalDisplayPolicy.DisplayInfo connectedDisplay,
            ExternalDisplayPolicy.Mode activeMode,
            ExternalDisplayPreferences prefs,
            String activeAppName,
            ExternalDisplayPolicy.AppScalePreset activeAppScale,
            boolean privacyCurtainActive,
            Actions actions,
            Runnable onBack) {
        return create(activity, anchor, connectedDisplay, activeMode, prefs, activeAppName, activeAppScale, 0,
                privacyCurtainActive, actions, onBack);
    }

    static WorkbenchDialog create(Activity activity,
            View anchor,
            ExternalDisplayPolicy.DisplayInfo connectedDisplay,
            ExternalDisplayPolicy.Mode activeMode,
            ExternalDisplayPreferences prefs,
            String activeAppName,
            ExternalDisplayPolicy.AppScalePreset activeAppScale,
            int activeAppCustomDpi,
            boolean privacyCurtainActive,
            Actions actions,
            Runnable onBack) {
        boolean connected = connectedDisplay != null;
        boolean extended = connected && activeMode == ExternalDisplayPolicy.Mode.EXTENDED;
        String subtitle = connected
                ? (connectedDisplay.name.isEmpty() ? "已连接外屏" : connectedDisplay.name)
                + (extended ? "" : " · " + connectedDisplay.signalLabel())
                : "通过 USB-C 视频线、HDMI 扩展坞或无线投屏接入显示器";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "外接显示器", subtitle, 460).panelSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        if (onBack != null) dialog.backAction("全部设置", onBack);
        Context c = dialog.getContext();

        // Keep the action needed with a blank monitor within the first phone viewport.
        if (!connected) {
            TextView hint = WorkbenchUi.text(c,
                    "未检测到独立外屏。请检查视频线或投屏连接，并确认系统允许扩展显示。",
                    13, WorkbenchUi.MUTED_READABLE);
            hint.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 10));
            hint.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.GROUP_CARD, WorkbenchUi.LINE, 15));
            dialog.body.addView(hint);
        }
        LinearLayout controls = dialog.settingsGroup(connected ? "显示与操控" : "伴侣触控板",
                !connected ? null : extended ? "正在扩展大屏" : "正在使用系统镜像");
        if (extended) {
            dialog.settingsRow(controls, WorkbenchIcon.Kind.SWITCH_MODE, "恢复画面",
                    "黑屏时刷新外屏画面，本次使用系统输出",
                    null, true, false, true, true, actions::onRecoverPicture);
            dialog.settingsRow(controls, WorkbenchIcon.Kind.DISPLAY, "分辨率与刷新率",
                    "当前输出  " + ExternalOutputOptions.signalLabel(connectedDisplay),
                    null, true, true, true, true, actions::onOutputMode);
        } else if (connected) {
            dialog.settingsRow(controls, WorkbenchIcon.Kind.DISPLAY, "扩展大屏",
                    "将工作台移到外屏，用手机触控和输入",
                    null, true, true, true, true, () -> actions.onSelectMode(ExternalDisplayPolicy.Mode.EXTENDED));
        }
        LinearLayout mouse = paddedColumn(c);
        if (extended && actions.nativeMouse()) {
            mouse.addView(WorkbenchUi.text(c, "鼠标由系统直接送到外屏，指针速度跟随系统设置", 13, WorkbenchUi.MUTED_READABLE));
        } else {
            WorkbenchUi.slider(c, mouse, "鼠标速度", prefs.mouseSpeed().percent(), MouseSpeed.MIN,
                    MouseSpeed.MAX, MouseSpeed.DEFAULT, "%", actions::onMouseSpeed);
            mouse.addView(WorkbenchUi.text(c, extended
                    ? "仅调节 PC 模式下由本机转发的鼠标。若系统不支持外屏独占，鼠标仍可能进入手机键盘和系统栏"
                    : "仅调节 PC 模式下由本机转发的鼠标。系统直连时跟随系统速度", 12, WorkbenchUi.MUTED));
        }
        controls.addView(mouse, new LinearLayout.LayoutParams(-1, -2));
        dialog.groupDivider(controls);
        keyboardOptions(dialog, controls, prefs.keyboard().onPhone(), extended, actions);
        dialog.settingsRow(controls, WorkbenchIcon.Kind.SHORTCUT, "触控板手势",
                "三指拖移、捏合缩放、轻扫快捷操作与纯触控板",
                prefs.trackpad().preset.label, true, true, false, true, actions::onTrackpad);

        LinearLayout modeGroup = dialog.settingsGroup(extended ? "投屏与默认模式" : "默认模式", "外接显示");
        if (extended) {
            dialog.settingsRow(modeGroup, WorkbenchIcon.Kind.PHYSICAL_SCREEN, "切回系统镜像",
                    "在手机上直接操作工作台",
                    null, false, false, true, true, () -> actions.onSelectMode(ExternalDisplayPolicy.Mode.MIRROR));
        }
        LinearLayout modePad = paddedColumn(c);
        modePad.addView(fieldTitle(c, "进入外屏默认模式（大屏内仍可随时切换）", false));
        WorkspaceMode[] defaultModeState = { prefs.externalWorkspaceMode() };
        WorkspaceMode[] modeChoices = new WorkspaceMode[] {
                WorkspaceMode.PC_DESKTOP, WorkspaceMode.SPATIAL_CANVAS, WorkspaceMode.WORKBENCH_WINDOWS,
                WorkspaceMode.OPEN_CANVAS, WorkspaceMode.STAGE, WorkspaceMode.PARALLEL,
                WorkspaceMode.ONE_STEP, null
        };
        String[] modeNames = new String[] {
                "PC 多窗口", WorkspaceModeSpec.SPATIAL_LABEL, "连排分屏", "全景屏", "台前调度", "平铺多窗", WorkspaceModeSpec.ONE_STEP_LABEL, "跟随本机"
        };
        List<TextView> modeButtons = new ArrayList<>();
        Runnable syncModeButtons = () -> {
            for (int i = 0; i < modeButtons.size(); i++) {
                applySegState(c, modeButtons.get(i), modeChoices[i] == defaultModeState[0], true);
            }
        };
        for (int start = 0; start < modeChoices.length; start += 4) {
            LinearLayout rowTrack = buildTrack(c);
            int end = Math.min(modeChoices.length, start + 4);
            for (int i = start; i < end; i++) {
                final WorkspaceMode chosen = modeChoices[i];
                TextView option = buildSegOption(c, modeNames[i], chosen == defaultModeState[0], true);
                option.setOnClickListener(v -> {
                    defaultModeState[0] = chosen;
                    syncModeButtons.run();
                    actions.onSelectDefaultWorkspaceMode(chosen);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 36), 1f);
                if (rowTrack.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
                rowTrack.addView(option, lp);
                modeButtons.add(option);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (start > 0) rowLp.topMargin = WorkbenchUi.dp(c, 6);
            modePad.addView(rowTrack, rowLp);
        }
        modeGroup.addView(modePad, new LinearLayout.LayoutParams(-1, -2));

        // Group 2: Scale, Aspect Ratio & Touchpad (all live in-place)
        LinearLayout displayGroup = dialog.settingsGroup("缩放、比例与触控板", "实时生效");
        LinearLayout dispPad = paddedColumn(c);

        TextView scaleTitle = fieldTitle(c, "外屏桌面缩放", false);
        scaleTitle.setTag(SCALE_TITLE_TAG);
        dispPad.addView(scaleTitle);
        ExternalDisplayPolicy.DisplayScale[] scaleState = { prefs.displayScale() };
        int[] customDpiState = { prefs.customDensityDpi() };
        ExternalDisplayPolicy.DisplayScale[] allScales = ExternalDisplayPolicy.DisplayScale.values();
        List<TextView> scaleButtons = new ArrayList<>();
        LinearLayout scaleTrack = buildTrack(c);
        Runnable syncScales = () -> {
            for (int i = 0; i < scaleButtons.size(); i++) {
                applySegState(c, scaleButtons.get(i), customDpiState[0] <= 0 && allScales[i] == scaleState[0], true);
            }
        };
        for (ExternalDisplayPolicy.DisplayScale scale : allScales) {
            TextView option = buildSegOption(c, scale.label, customDpiState[0] <= 0 && scale == scaleState[0], true);
            option.setTag(scale);
            option.setOnClickListener(v -> {
                scaleState[0] = scale;
                customDpiState[0] = 0;
                syncScales.run();
                actions.onSelectScale(scale);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 36), 1f);
            if (scaleTrack.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
            scaleTrack.addView(option, lp);
            scaleButtons.add(option);
        }
        dispPad.addView(scaleTrack);

        DpiPanelBinding dpiBinding = new DpiPanelBinding(c);
        int initW = connected ? connectedDisplay.width : 1920;
        int initH = connected ? connectedDisplay.height : 1080;
        int initDpi = ExternalDisplayPolicy.effectiveDensityDpi(initW, initH,
                connected ? connectedDisplay.nativeDensityDpi : 160, scaleState[0], customDpiState[0]);
        dpiBinding.sync(initW, initH, initDpi, customDpiState[0]);
        for (int i = 0; i < dpiBinding.presetButtons.size(); i++) {
            final int index = i;
            dpiBinding.presetButtons.get(i).setOnClickListener(v -> {
                int dpi = dpiBinding.presetValues[index];
                customDpiState[0] = dpi;
                syncScales.run();
                actions.onSelectCustomDpi(dpi);
            });
        }
        dpiBinding.resetView.setOnClickListener(v -> {
            scaleState[0] = ExternalDisplayPolicy.DisplayScale.STANDARD;
            customDpiState[0] = 0;
            syncScales.run();
            actions.onResetGlobalDpi();
        });
        dpiBinding.minusView.setOnClickListener(v -> {
            int next = ExternalDisplayPolicy.stepCustomDpi(dpiBinding.currentDpi, -ExternalDisplayPolicy.CUSTOM_DPI_STEP);
            if (next == dpiBinding.currentDpi && customDpiState[0] > 0) return;
            customDpiState[0] = next;
            syncScales.run();
            actions.onSelectCustomDpi(next);
        });
        dpiBinding.plusView.setOnClickListener(v -> {
            int next = ExternalDisplayPolicy.stepCustomDpi(dpiBinding.currentDpi, ExternalDisplayPolicy.CUSTOM_DPI_STEP);
            if (next == dpiBinding.currentDpi && customDpiState[0] > 0) return;
            customDpiState[0] = next;
            syncScales.run();
            actions.onSelectCustomDpi(next);
        });
        dpiBinding.slider.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) dpiBinding.drag.onTouchDown();
            else if (action == MotionEvent.ACTION_CANCEL) dpiBinding.drag.onTouchCancel();
            return false;
        });
        dpiBinding.slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                dpiBinding.drag.onStartTracking();
            }

            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                StageMenu.SliderDragController.ProgressAction effect =
                        dpiBinding.drag.onProgressChanged(dpiBinding.syncing, fromUser);
                if (effect == StageMenu.SliderDragController.ProgressAction.IGNORE) return;
                int dpi = ExternalDisplayPolicy.customDpiFromProgress(progress);
                dpiBinding.valueView.setText(dpi + " DPI");
                if (effect == StageMenu.SliderDragController.ProgressAction.COMMIT) {
                    customDpiState[0] = dpi;
                    syncScales.run();
                    actions.onSelectCustomDpi(dpi);
                }
            }

            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (!dpiBinding.drag.onStopTracking()) {
                    dpiBinding.sync(dpiBinding.lastWidth, dpiBinding.lastHeight,
                            dpiBinding.currentDpi, dpiBinding.customActive ? dpiBinding.currentDpi : 0);
                    return;
                }
                int dpi = ExternalDisplayPolicy.customDpiFromProgress(seekBar.getProgress());
                customDpiState[0] = dpi;
                syncScales.run();
                actions.onSelectCustomDpi(dpi);
            }
        });
        dispPad.addView(dpiBinding, new LinearLayout.LayoutParams(-1, -2));

        if (activeAppName != null && !activeAppName.isEmpty()) {
            boolean hasCustomDpi = activeAppCustomDpi >= ExternalDisplayPolicy.APP_DPI_MIN
                    && activeAppCustomDpi <= ExternalDisplayPolicy.APP_DPI_MAX;
            TextView appScaleTitle = fieldTitle(c, hasCustomDpi
                    ? "当前应用独立缩放 · " + activeAppName + "（固定 " + activeAppCustomDpi + " DPI）"
                    : "当前应用独立缩放 · " + activeAppName, true);
            appScaleTitle.setTag(APP_SCALE_TITLE_TAG);
            dispPad.addView(appScaleTitle);
            ExternalDisplayPolicy.AppScalePreset[] appScaleState = {
                    hasCustomDpi ? null
                            : (activeAppScale == null ? ExternalDisplayPolicy.AppScalePreset.AUTO : activeAppScale)
            };
            ExternalDisplayPolicy.AppScalePreset[] allPresets = ExternalDisplayPolicy.AppScalePreset.values();
            List<TextView> appScaleButtons = new ArrayList<>();
            LinearLayout appScaleTrack = buildTrack(c);
            Runnable syncAppScales = () -> {
                for (int i = 0; i < appScaleButtons.size(); i++) {
                    applySegState(c, appScaleButtons.get(i), allPresets[i] == appScaleState[0], true);
                }
            };
            for (ExternalDisplayPolicy.AppScalePreset preset : allPresets) {
                TextView option = buildSegOption(c, preset.label, preset == appScaleState[0], true);
                option.setTag(preset);
                option.setOnClickListener(v -> {
                    appScaleState[0] = preset;
                    appScaleTitle.setText("当前应用独立缩放 · " + activeAppName);
                    syncAppScales.run();
                    actions.onSelectActiveAppScale(preset);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 36), 1f);
                if (appScaleTrack.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
                appScaleTrack.addView(option, lp);
                appScaleButtons.add(option);
            }
            dispPad.addView(appScaleTrack);
        }

        dispPad.addView(fieldTitle(c, "画面比例校正（仅调整画面，不改变输出信号）", true));
        ExternalDisplayPolicy.AspectMode[] aspectState = { prefs.aspectMode() };
        ExternalDisplayPolicy.AspectMode[] aspectModes = ExternalDisplayPolicy.AspectMode.values();
        List<TextView> aspectButtons = new ArrayList<>();
        Runnable syncAspects = () -> {
            for (int i = 0; i < aspectButtons.size(); i++) {
                applySegState(c, aspectButtons.get(i), aspectModes[i] == aspectState[0], true);
            }
        };
        for (int rowStart = 0; rowStart < aspectModes.length; rowStart += 3) {
            LinearLayout aspectTrack = buildTrack(c);
            for (int i = rowStart; i < Math.min(rowStart + 3, aspectModes.length); i++) {
                final ExternalDisplayPolicy.AspectMode mode = aspectModes[i];
                TextView option = buildSegOption(c, mode.label, mode == aspectState[0], true);
                option.setOnClickListener(v -> {
                    aspectState[0] = mode;
                    syncAspects.run();
                    actions.onSelectAspectMode(mode);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 36), 1f);
                if (aspectTrack.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
                aspectTrack.addView(option, lp);
                aspectButtons.add(option);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (rowStart > 0) rowLp.topMargin = WorkbenchUi.dp(c, 6);
            dispPad.addView(aspectTrack, rowLp);
        }

        dispPad.addView(fieldTitle(c, "触控板灵敏度", true));
        PointerSensitivity selected = PointerSensitivity.fromTouchpad(prefs.touchpadSensitivity());
        LinearLayout sensTrack = buildTrack(c);
        List<TextView> sensButtons = new ArrayList<>();
        for (PointerSensitivity preset : PointerSensitivity.values()) {
            TextView option = buildSegOption(c, preset.label, preset == selected, true);
            option.setOnClickListener(v -> {
                for (TextView button : sensButtons) applySegState(c, button, button == v, true);
                actions.onSelectSensitivity(preset.touchpad);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 36), 1f);
            if (sensTrack.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
            sensTrack.addView(option, lp);
            sensButtons.add(option);
        }
        dispPad.addView(sensTrack);
        displayGroup.addView(dispPad, new LinearLayout.LayoutParams(-1, -2));

        // Group 3: Live toggles (stay in panel)
        LinearLayout togglesGroup = dialog.settingsGroup("保护与交互", "自动生效");
        if (extended) {
            final android.widget.Switch[] privacyRef = new android.widget.Switch[1];
            privacyRef[0] = dialog.switchRowLive(togglesGroup, WorkbenchIcon.Kind.DISPLAY, "外屏隐私遮屏",
                    "暂时隐藏外接显示器内容，工作台应用继续在后台运行",
                    privacyCurtainActive, true, true,
                    on -> on ? "已遮屏" : "未开启",
                    null,
                    checked -> {
                        if (privacyRef[0] != null && privacyRef[0].getTag(R.id.stage_direct_style) == PRIVACY_SYNCING_TAG) {
                            return;
                        }
                        actions.onSetPrivacyCurtain(checked);
                    });
            privacyRef[0].setTag(PRIVACY_SWITCH_TAG);
        }
        if (extended && activeAppName != null && !activeAppName.isEmpty()) {
            dialog.switchRowLive(togglesGroup, WorkbenchIcon.Kind.SWITCH_MODE, "双指滑动兼容",
                    activeAppName + " · 列表滑不动时开启，双指上下滑模拟手指拖动",
                    actions.activeAppTouchScroll(), true, true,
                    on -> on ? "触摸滑动" : "鼠标滚轮", null, actions::onToggleAppTouchScroll);
        }
        dialog.switchRowLive(togglesGroup, WorkbenchIcon.Kind.SWITCH_MODE, "自然双指滚动",
                "内容跟随手指方向滚动，关闭后切换为传统滚轮方向",
                prefs.naturalScroll(), true, true,
                on -> on ? "自然滚动" : "传统滚轮",
                null,
                actions::onToggleNaturalScroll);
        dialog.switchRowLive(togglesGroup, WorkbenchIcon.Kind.DISPLAY, "接入外屏自动提示",
                "检测到外接显示器接入时弹出快速切换提示",
                prefs.promptOnConnect(), true, false,
                on -> on ? "已开启" : "已关闭",
                null,
                actions::onTogglePromptOnConnect);

        if (onBack != null) {
            dialog.action("返回全部设置", false, () -> dialog.runAfterDismiss(onBack));
        }
        return dialog;
    }

    private static void keyboardOptions(WorkbenchDialog dialog, LinearLayout group, boolean onPhone,
                                        boolean extended, Actions actions) {
        Context c = dialog.getContext();
        LinearLayout box = paddedColumn(c);
        box.addView(WorkbenchUi.text(c, "点击外屏输入框时", 15, WorkbenchUi.INK));
        LinearLayout track = buildTrack(c);
        TextView phone = buildSegOption(c, "本机输入法", onPhone, true);
        TextView window = buildSegOption(c, "外屏应用内", !onPhone, true);
        track.addView(phone, new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 42), 1));
        track.addView(window, new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 42), 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = WorkbenchUi.dp(c, 8);
        box.addView(track, lp);
        TextView help = WorkbenchUi.text(c, "", 12, WorkbenchUi.MUTED_READABLE);
        help.setPadding(0, WorkbenchUi.dp(c, 7), 0, 0);
        help.setLineSpacing(0f, 1.2f);
        box.addView(help);
        java.util.function.Consumer<Boolean> bind = local -> {
            applySegState(c, phone, local, true);
            applySegState(c, window, !local, true);
            help.setText(local
                    ? "在手机或平板上弹出当前输入法，文字直接写入外屏。未弹出时可用「键盘输入」手动发送。"
                    : "在外屏应用窗口内弹出键盘。部分设备仍会在本机显示，可随时切回。");
        };
        bind.accept(onPhone);
        View.OnClickListener choose = v -> {
            boolean local = v == phone;
            // Dismiss first. A settings surface still owns focus while it is onscreen.
            if (extended) dialog.runAfterDismiss(() -> actions.onKeyboard(local));
            else {
                bind.accept(local);
                actions.onKeyboard(local);
            }
        };
        phone.setOnClickListener(choose);
        window.setOnClickListener(choose);
        group.addView(box, new LinearLayout.LayoutParams(-1, -2));
        dialog.groupDivider(group);
    }

    private static LinearLayout paddedColumn(Context c) {
        LinearLayout col = WorkbenchUi.column(c);
        col.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12));
        return col;
    }

    private static LinearLayout buildTrack(Context c) {
        LinearLayout track = new LinearLayout(c);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setPadding(WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3));
        track.setBackground(WorkbenchUi.segmentedTrack(c, 11));
        return track;
    }

    private static TextView fieldTitle(Context c, String text, boolean topSpace) {
        TextView tv = WorkbenchUi.text(c, text, 12, WorkbenchUi.MUTED_READABLE);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, topSpace ? 11 : 0), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 6));
        return tv;
    }

    private static TextView buildSegOption(Context c, String label, boolean selected, boolean enabled) {
        TextView tv = WorkbenchUi.text(c, label, 12, WorkbenchUi.INK);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        tv.setFocusable(enabled);
        applySegState(c, tv, selected, enabled);
        return tv;
    }

    private static void applySegState(Context c, TextView tv, boolean selected, boolean enabled) {
        tv.setSelected(selected);
        tv.setEnabled(enabled);
        tv.setAlpha(enabled ? 1f : 0.4f);
        tv.setTextColor(selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
        tv.setBackground(selected ? WorkbenchUi.shape(c, WorkbenchUi.ACCENT, 8.5f) : WorkbenchUi.touch(c, 0, 8.5f));
    }
}
