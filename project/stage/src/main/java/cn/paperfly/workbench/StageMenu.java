package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WindowPreferences.ScreenOrientation;

import cn.paperfly.workbench.model.MenuPreferences.ScreenOnMode;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import cn.paperfly.workbench.external.ExternalDisplayPolicy;
import cn.paperfly.workbench.model.MenuSlots;
import cn.paperfly.workbench.model.WorkspaceMode;
import cn.paperfly.workbench.model.WorkspaceStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Monochrome Silver frosted Control Center menu:
 * - Sticky top header (app identity + explicit Back/Close + lightweight inline telemetry)
 *   and sticky bottom footer so short screens never lose navigation or exit actions.
 * - Unified direct-controls card with integrated Rail/Primary segmented tab bar and individual
 *   frosted option pills; collapses by default in automatic 2-column short-landscape viewports.
 * - In-place toggles sync their state. A floating Dock action takes effect after the menu closes.
 */
final class StageMenu {
    interface Actions {
        ScreenOrientation screenOrientation();
        boolean isExternalStage();
        void setScreenOrientation(ScreenOrientation value);
        void switchMode();
        void scenes();
        void freeform();
        void railActivity();
        boolean parallelMenusPinned();
        void setParallelMenusPinned(boolean pinned);
        default Drawable appIcon() { return null; }
        default boolean isSliceCropped() { return false; }
        default void editSlice() {}
        default void restoreSlice() {}
        default boolean isRailActive() { return false; }
        default boolean isFullscreen() { return false; }
        default boolean isStageEnlarged() { return false; }
        default void toggleStageEnlarge() {}
        default boolean isDockVisible() { return true; }
        default boolean isPersistentDockActive() { return isDockVisible(); }
        default void toggleDockVisible() {}
        default boolean isPowerOverlay() { return false; }
        default MenuSlots menuSlots() { return MenuSlots.DEFAULT; }
        default void editHeroSlot(int slotIndex) {}
        default void customizeMenu() {}
        default void setFullscreen(boolean fullscreen) { fullscreen(); }
        default void applyRailPosition(StageMenuPresentation.RailPosition position) {}
        default void applyCardMode(int cardMode) {}
        default void applyFlatRail(boolean flatRail) {}
        default int railWindowCount() { return 0; }
        default boolean showRailAdd() { return true; }
        default boolean showRailBadges() { return true; }
        default void setRailExtras(boolean add, boolean badges) {}
        default void previewCustomRailDimension(boolean horizontal, boolean portrait, int dp) {}
        default void commitCustomRailDimension(boolean horizontal, boolean portrait, int dp) {}
        default void applyAspectRatio(float aspectRatio) {}
        default void previewPrimaryScale(float scale) {}
        default void commitPrimaryScale(float scale) {}
        default void cancelStylePreview() {}
        default WorkspaceStyle currentStyle() { return WorkspaceStyle.DEFAULT; }
        default boolean isPhonePortrait() { return false; }
        default boolean isPortraitScene() { return isPhonePortrait(); }
        default int customRailMaxDp(boolean horizontal) {
            return horizontal ? WorkspaceStyle.MAX_CUSTOM_HORIZONTAL_RAIL_DP : WorkspaceStyle.MAX_CUSTOM_SIDE_RAIL_DP;
        }
        default void openOnPhysicalDisplay() {}
        void pairAxis();
        default void hyperArrange() {}
        default void spatialSettings() {}
        void desktopSettings();
        void setFloatingDockVisible(boolean visible);
        StageMenuPresentation.LayoutInfo layoutInfo();
        default void openCanvasOverview() {}
        default void openCanvasLayout() {}
        void focusWorkbench();
        void replaceTile();
        default void moreSettings() {}
        void dock();
        int transferShelfCount();
        void transferShelf();
        void keepScreenOn();
        void powerOverlay();
        void shortcuts();
        default boolean hasExternalDisplay() { return false; }
        default void externalDisplay() {}
        default int externalDpi() { return 0; }
        default int externalDefaultDpi() { return 0; }
        default boolean externalCustomDpiActive() { return false; }
        default int[] externalDpiPresets() { return new int[0]; }
        default void setExternalDpi(int dpi) {}
        default void resetExternalDpi() {}
        void back();
        void fullscreen();
        void combinations();
        void appearance();
        void split();
        void newWindow();
        void memory();
        void remove();
        void exit();
    }

    private static final Object MEMORY_VALUE_TAG = new Object();
    private static final Object POWER_SEP_TAG = new Object();
    private static final Object POWER_VALUE_TAG = new Object();
    private static final Object TELEMETRY_BAR_TAG = new Object();
    private static final Object TWO_COLUMN_STATE_TAG = new Object();
    private static final Object SLICE_RESTORE_TAG = new Object();
    private static final Object EXTERNAL_DPI_TAG = new Object();

    static final class SliderDragController {
        enum ProgressAction { IGNORE, UPDATE_LABEL_ONLY, PREVIEW, COMMIT }

        private boolean dragging;
        private boolean cancelled;

        boolean isDragging() { return dragging; }

        void onTouchDown() { cancelled = false; }

        void onTouchCancel() { cancelled = true; }

        void onStartTracking() {
            cancelled = false;
            dragging = true;
        }

        boolean cancelActiveDrag() {
            if (!dragging) return false;
            dragging = false;
            cancelled = true;
            return true;
        }

        ProgressAction onProgressChanged(boolean syncing, boolean fromUser) {
            if (syncing) return ProgressAction.IGNORE;
            if (fromUser && cancelled) return ProgressAction.IGNORE;
            if (!fromUser) return ProgressAction.UPDATE_LABEL_ONLY;
            return dragging ? ProgressAction.PREVIEW : ProgressAction.COMMIT;
        }

        boolean onStopTracking() {
            boolean shouldCommit = dragging && !cancelled;
            dragging = false;
            cancelled = false;
            return shouldCommit;
        }
    }

    private static final class TabButton {
        final StageMenuPresentation.DirectTab tab;
        final LinearLayout container;
        final TextView title;
        final TextView pill;
        Boolean appliedSelected;

        TabButton(StageMenuPresentation.DirectTab tab, LinearLayout container, TextView title, TextView pill) {
            this.tab = tab;
            this.container = container;
            this.title = title;
            this.pill = pill;
        }

        void apply(Context c, boolean selected, boolean collapsible, String pillText) {
            String safePill = pillText == null ? "" : pillText;
            if (!safePill.contentEquals(pill.getText())) pill.setText(safePill);
            String stateHint = collapsible
                    ? (selected ? "，已展开，点按收起" : "，已收起，点按展开")
                    : (selected ? "，已选中" : "，点按切换");
            String desc = tab.label + (safePill.isEmpty() ? "" : "，当前" + safePill) + stateHint;
            if (!desc.contentEquals(container.getContentDescription())) {
                container.setContentDescription(desc);
            }
            if (appliedSelected != null && appliedSelected == selected) return;
            appliedSelected = selected;
            container.setSelected(selected);
            container.setBackground(selected ? WorkbenchUi.shape(c, WorkbenchUi.ACCENT, 9) : WorkbenchUi.touch(c, 0, 9));
            title.setTextColor(selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED_READABLE);
            pill.setTextColor(selected ? 0xb4121418 : 0x99e2e7ef);
        }
    }

    private static final class DirectStyleBinding {
        final TabButton railTab;
        final TabButton primaryTab;
        final View tabDivider;
        final boolean collapsible;
        final View railPane;
        final View primaryPane;
        final TextView posSummary;
        final List<SegmentButton<StageMenuPresentation.RailPosition>> posButtons = new ArrayList<>();
        final View railSubContainer;
        final TextView cardSummary;
        final List<SegmentButton<StageMenuPresentation.CardStyleOption>> cardButtons = new ArrayList<>();
        final LinearLayout customDrawer;
        final TextView customTitle;
        final TextView customValue;
        final TextView customReset;
        final SeekBar customSlider;
        final View tiltRow;
        final TextView tiltSummary;
        final List<SegmentButton<StageMenuPresentation.RailTiltOption>> tiltButtons = new ArrayList<>();
        final TextView aspectSummary;
        final List<SegmentButton<StageMenuPresentation.AspectOption>> aspectButtons = new ArrayList<>();
        final TextView scaleSummary;
        final LinearLayout scaleDrawer;
        final TextView scaleHint;
        final TextView scaleValue;
        final TextView scaleReset;
        final SeekBar scaleSlider;
        final WorkbenchDialog dialog;
        final Actions actions;
        final Runnable onFullscreenSync, syncExtras;

        StageMenuPresentation.DirectTab openDrawer;
        boolean horizontalRail;
        boolean portraitScene;
        int customMin = WorkspaceStyle.MIN_CUSTOM_SIDE_RAIL_DP;
        int customMax = WorkspaceStyle.MAX_CUSTOM_SIDE_RAIL_DP;
        boolean dragHorizontal;
        boolean dragPortrait;
        int dragCustomMin = WorkspaceStyle.MIN_CUSTOM_SIDE_RAIL_DP;
        int dragCustomMax = WorkspaceStyle.MAX_CUSTOM_SIDE_RAIL_DP;
        final SliderDragController customDrag = new SliderDragController();
        final SliderDragController scaleDrag = new SliderDragController();
        boolean syncingSliders;

        DirectStyleBinding(WorkbenchDialog dialog, Actions actions,
                           StageMenuPresentation.DirectTab initialDrawer, boolean collapsible,
                           TabButton railTab, TabButton primaryTab, View tabDivider,
                           View railPane, View primaryPane,
                           TextView posSummary, View railSubContainer, TextView cardSummary,
                           LinearLayout customDrawer, TextView customTitle, TextView customValue,
                           TextView customReset, SeekBar customSlider,
                           View tiltRow, TextView tiltSummary,
                           TextView aspectSummary, TextView scaleSummary,
                           LinearLayout scaleDrawer, TextView scaleHint, TextView scaleValue,
                           TextView scaleReset, SeekBar scaleSlider,
                           Runnable onFullscreenSync, Runnable syncExtras) {
            this.dialog = dialog;
            this.actions = actions;
            this.openDrawer = initialDrawer;
            this.collapsible = collapsible;
            this.railTab = railTab;
            this.primaryTab = primaryTab;
            this.tabDivider = tabDivider;
            this.railPane = railPane;
            this.primaryPane = primaryPane;
            this.posSummary = posSummary;
            this.railSubContainer = railSubContainer;
            this.cardSummary = cardSummary;
            this.customDrawer = customDrawer;
            this.customTitle = customTitle;
            this.customValue = customValue;
            this.customReset = customReset;
            this.customSlider = customSlider;
            this.tiltRow = tiltRow;
            this.tiltSummary = tiltSummary;
            this.aspectSummary = aspectSummary;
            this.scaleSummary = scaleSummary;
            this.scaleDrawer = scaleDrawer;
            this.scaleHint = scaleHint;
            this.scaleValue = scaleValue;
            this.scaleReset = scaleReset;
            this.scaleSlider = scaleSlider;
            this.onFullscreenSync = onFullscreenSync;
            this.syncExtras = syncExtras;
        }

        void cancelActiveSliderPreview(Context c) {
            boolean cancelledCustom = customDrag.cancelActiveDrag();
            boolean cancelledScale = scaleDrag.cancelActiveDrag();
            if (!cancelledCustom && !cancelledScale) return;
            if (cancelledCustom) customDrawer.setBackground(WorkbenchUi.field(c, 11));
            if (cancelledScale) scaleDrawer.setBackground(WorkbenchUi.field(c, 11));
            dialog.setPreviewPeek(false, null);
            actions.cancelStylePreview();
        }

        private static String railLabel(int dp) { return dp + " dp"; }
        private static String scaleLabel(int percent) { return percent + "%"; }

        static int effectiveDefaultCustomDp(boolean horiz, boolean portrait, int min, int max) {
            return Math.max(min, Math.min(max, WorkspaceStyle.defaultCustomRailDpFor(horiz, portrait)));
        }

        void selectTab(Context c, StageMenuPresentation.DirectTab tab, WorkspaceStyle style,
                       boolean phonePortrait, boolean portrait, boolean fullscreen) {
            if (collapsible) {
                openDrawer = (openDrawer == tab) ? null : tab;
            } else {
                openDrawer = tab == null ? StageMenuPresentation.DirectTab.RAIL : tab;
            }
            sync(c, style, phonePortrait, portrait, fullscreen);
        }

        void sync(Context c, WorkspaceStyle style, boolean phonePortrait, boolean portrait, boolean fullscreen) {
            StageMenuPresentation.RailPosition pos = StageMenuPresentation.RailPosition.resolve(style, phonePortrait);
            StageMenuPresentation.CardStyleOption card = StageMenuPresentation.CardStyleOption.resolve(style.cardMode);
            StageMenuPresentation.RailTiltOption tilt = StageMenuPresentation.RailTiltOption.resolve(style.flatRail);
            StageMenuPresentation.AspectOption aspect = StageMenuPresentation.AspectOption.resolve(style.aspectRatio);
            boolean hidden = pos == StageMenuPresentation.RailPosition.HIDDEN;
            boolean enlarged = actions.isStageEnlarged();
            boolean fillOverride = fullscreen || enlarged;
            boolean horiz = pos == StageMenuPresentation.RailPosition.TOP || pos == StageMenuPresentation.RailPosition.BOTTOM;
            boolean tiltVisible = !hidden && card != StageMenuPresentation.CardStyleOption.ICONS;
            boolean customVisible = !hidden && card == StageMenuPresentation.CardStyleOption.CUSTOM;

            if (customDrag.isDragging() && (enlarged || horiz != dragHorizontal || portrait != dragPortrait || !customVisible)) {
                cancelActiveSliderPreview(c);
                style = actions.currentStyle();
            } else if (scaleDrag.isDragging() && fillOverride) {
                cancelActiveSliderPreview(c);
                style = actions.currentStyle();
            }

            syncExtras.run();
            horizontalRail = horiz;
            portraitScene = portrait;
            customMin = StageLayout.customRailMinDp(horiz);
            customMax = Math.max(customMin, actions.customRailMaxDp(horiz));
            int customDp = Math.max(customMin, Math.min(customMax, style.customRailDpFor(horiz, portrait)));
            int scalePct = Math.max(60, Math.min(100, Math.round(style.primaryScale * 100f)));

            railTab.apply(c, openDrawer == StageMenuPresentation.DirectTab.RAIL, collapsible,
                    enlarged ? "临时隐藏" : (hidden ? "隐藏" : pos.shortLabel));
            primaryTab.apply(c, openDrawer == StageMenuPresentation.DirectTab.PRIMARY, collapsible,
                    fullscreen ? "全屏" : (enlarged ? "放大" : aspect.label));
            if (tabDivider != null) {
                tabDivider.setVisibility(openDrawer == null ? View.VISIBLE : View.INVISIBLE);
            }

            // Measure the taller pane while open so changing tabs cannot move the footer under a finger.
            int inactive = openDrawer == null ? View.GONE : View.INVISIBLE;
            int nextRailVis = openDrawer == StageMenuPresentation.DirectTab.RAIL ? View.VISIBLE : inactive;
            int nextPrimaryVis = openDrawer == StageMenuPresentation.DirectTab.PRIMARY ? View.VISIBLE : inactive;
            boolean layoutHeightChanged = (railPane.getVisibility() == View.GONE) != (nextRailVis == View.GONE);
            railPane.setVisibility(nextRailVis);
            primaryPane.setVisibility(nextPrimaryVis);

            posSummary.setText(enlarged ? pos.summaryLabel + " · 临时隐藏" : pos.summaryLabel);
            for (SegmentButton<StageMenuPresentation.RailPosition> btn : posButtons) {
                btn.apply(c, btn.value == pos, true);
            }

            // Collapse invalid rail sub-options cleanly when rail is hidden.
            int nextSubVis = hidden ? View.GONE : View.VISIBLE;
            if (railSubContainer.getVisibility() != nextSubVis) {
                railSubContainer.setVisibility(nextSubVis);
                layoutHeightChanged = true;
            }
            String railText = customVisible ? railLabel(customDp) : null;
            cardSummary.setText(customVisible
                    ? c.getString(R.string.stage_custom_rail_summary, railText) : card.label);
            for (SegmentButton<StageMenuPresentation.CardStyleOption> btn : cardButtons) {
                btn.apply(c, btn.value == card, !hidden);
            }

            int nextCustomVis = customVisible ? View.VISIBLE : View.GONE;
            if (customDrawer.getVisibility() != nextCustomVis) {
                customDrawer.setVisibility(nextCustomVis);
                layoutHeightChanged = true;
            }
            if (customVisible && !customDrag.isDragging()) {
                boolean adjustable = !enlarged && customMax > customMin;
                customTitle.setText(horiz ? "主窗 / 顶底栏分隔" : "主窗 / 应用栏分隔");
                customValue.setText(railText);
                customDrawer.setAlpha(enlarged ? .48f : 1f);
                int defaultDp = effectiveDefaultCustomDp(horiz, portrait, customMin, customMax);
                customReset.setVisibility(adjustable && customDp != defaultDp ? View.VISIBLE : View.GONE);
                customReset.setEnabled(adjustable);
                customSlider.setEnabled(adjustable);
                syncingSliders = true;
                try {
                    customSlider.setMax(Math.max(0, customMax - customMin));
                    customSlider.setProgress(Math.max(0, customDp - customMin));
                } finally {
                    syncingSliders = false;
                }
                customSlider.setContentDescription(horiz ? "主窗与顶底栏分隔高度" : "主窗与应用栏分隔宽度");
            }

            int nextTiltVis = tiltVisible ? View.VISIBLE : View.GONE;
            if (tiltRow.getVisibility() != nextTiltVis) {
                tiltRow.setVisibility(nextTiltVis);
                layoutHeightChanged = true;
            }
            if (tiltVisible) {
                tiltSummary.setText(tilt.label);
                for (SegmentButton<StageMenuPresentation.RailTiltOption> btn : tiltButtons) {
                    btn.apply(c, btn.value == tilt, true);
                }
            }

            aspectSummary.setText(fullscreen ? "全屏（点比例退出）"
                    : (enlarged ? "临时放大（点比例退出）" : aspect.summary));
            for (SegmentButton<StageMenuPresentation.AspectOption> btn : aspectButtons) {
                btn.apply(c, !fillOverride && btn.value == aspect, true);
            }

            String scaleText = scaleLabel(scalePct);
            scaleSummary.setText(fullscreen ? "全屏" : (enlarged ? "临时放大" : scaleText));
            scaleSummary.setTextColor(fillOverride ? WorkbenchUi.MUTED : WorkbenchUi.INK);
            scaleDrawer.setAlpha(fillOverride ? .48f : 1f);
            scaleHint.setText(fullscreen ? "退出工作台全屏后可调缩放"
                    : (enlarged ? "还原布局后可调缩放" : "纯画面缩放（不改应用分辨率）"));
            scaleSlider.setEnabled(!fillOverride);
            scaleReset.setEnabled(!fillOverride);
            if (!scaleDrag.isDragging()) {
                scaleValue.setText(scaleText);
                scaleReset.setVisibility(!fillOverride && scalePct != 100 ? View.VISIBLE : View.GONE);
                syncingSliders = true;
                try {
                    scaleSlider.setProgress(scalePct - 60);
                } finally {
                    syncingSliders = false;
                }
            }
            if (layoutHeightChanged && dialog.isShowing()) {
                dialog.fit();
            }
            if (onFullscreenSync != null) onFullscreenSync.run();
        }
    }

    private static final class SegmentButton<T> {
        final T value;
        final LinearLayout container;
        final ImageView icon;
        final TextView label;
        final WorkbenchIcon.Kind iconKind;
        Boolean appliedSelected;
        Boolean appliedEnabled;

        SegmentButton(T value, LinearLayout container, ImageView icon, TextView label, WorkbenchIcon.Kind iconKind) {
            this.value = value;
            this.container = container;
            this.icon = icon;
            this.label = label;
            this.iconKind = iconKind;
        }

        void apply(Context c, boolean selected, boolean enabled) {
            if (appliedSelected != null && appliedSelected == selected
                    && appliedEnabled != null && appliedEnabled == enabled) {
                return;
            }
            appliedSelected = selected;
            appliedEnabled = enabled;
            container.setEnabled(enabled);
            container.setSelected(selected);
            container.setAlpha(enabled ? 1f : .40f);
            int fill = selected ? WorkbenchUi.ACCENT : WorkbenchUi.GROUP;
            int stroke = selected ? 0x66ffffff : WorkbenchUi.LINE;
            int fg = selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK;
            int iconColor = selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.MUTED;
            container.setBackground(WorkbenchUi.touchBorder(c, fill, stroke, 11));
            label.setTextColor(fg);
            if (icon != null && iconKind != null) {
                icon.setImageDrawable(new WorkbenchIcon(iconKind, iconColor));
            }
        }
    }

    private static final class HeroCardViews {
        final LinearLayout card;
        final ImageView icon;
        final TextView title;
        final TextView badge;
        final TextView subtitle;

        HeroCardViews(LinearLayout card, ImageView icon, TextView title, TextView badge, TextView subtitle) {
            this.card = card;
            this.icon = icon;
            this.title = title;
            this.badge = badge;
            this.subtitle = subtitle;
        }

        void bind(Context c, WorkbenchIcon.Kind iconKind, StageMenuPresentation.Row row, boolean longClickable) {
            card.setBackground(WorkbenchUi.touchBorder(c, row.backgroundColor(), row.borderColor(), 14));
            card.setEnabled(row.enabled || longClickable);
            card.setClickable(row.enabled);
            card.setLongClickable(longClickable);
            card.setAlpha(row.enabled ? 1f : .40f);
            String desc = row.contentDescription(row.subtitle);
            card.setContentDescription(longClickable ? desc + "，长按可更换此快捷卡" : desc);
            card.setTooltipText(row.subtitle);
            icon.setImageDrawable(new WorkbenchIcon(iconKind, row.iconColor()));
            title.setText(row.label);
            title.setTextColor(row.labelColor());
            if (row.badge != null && !row.badge.isEmpty()) {
                badge.setVisibility(View.VISIBLE);
                badge.setText(row.badge);
                badge.setTextColor(row.badgeTextColor());
                badge.setBackground(WorkbenchUi.shape(c, row.badgeFillColor(), 99));
            } else {
                badge.setVisibility(View.GONE);
            }
            subtitle.setText(row.subtitle == null ? "" : row.subtitle);
            subtitle.setTextColor(row.subtitleColor());
        }
    }

    static WorkbenchDialog create(Activity activity, View anchor, String app, String memory,
                                  String powerSummary, int powerColor, boolean fullscreen,
                                  boolean multiMember, boolean railActive,
                                  boolean cardCommands, WorkspaceMode mode, boolean showPairAxis,
                                  ScreenOnMode screenOnMode, boolean powerOverlay, WorkspaceStyle style,
                                  boolean supportsTopRail, Actions actions) {
        Rect bounds = WindowCompat.currentWindowBounds(activity);
        WindowInsets insets = WindowCompat.currentWindowInsets(activity, activity.getWindow().getDecorView());
        Insets safe = WindowCompat.systemBarsAndCutoutInsets(insets);
        float density = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        int usableWidthDp = Math.round(Math.max(0, bounds.width() - safe.left - safe.right) / density);
        int usableHeightDp = Math.round(Math.max(0, bounds.height() - safe.top - safe.bottom) / density);
        return create(activity, anchor, app, memory, powerSummary, powerColor, fullscreen,
                multiMember, railActive, cardCommands, mode, showPairAxis, screenOnMode, powerOverlay,
                style, supportsTopRail, usableWidthDp, usableHeightDp, actions);
    }

    static WorkbenchDialog create(Activity activity, View anchor, String app, String memory,
                                  String powerSummary, int powerColor, boolean fullscreen,
                                  boolean multiMember, boolean railActive,
                                  boolean cardCommands, WorkspaceMode mode, boolean showPairAxis,
                                  ScreenOnMode screenOnMode, boolean powerOverlay, WorkspaceStyle style,
                                  boolean supportsTopRail, int usableWidthDp, int usableHeightDp, Actions actions) {
        WorkspaceMode resolved = mode == null ? WorkspaceMode.DEFAULT : mode;
        WorkspaceModeSpec modeSpec = WorkspaceModeSpec.of(resolved);
        boolean hasApp = app != null;
        boolean nonStage = resolved != WorkspaceMode.STAGE;
        StageMenuPresentation.LayoutInfo layout = actions.layoutInfo();
        StageMenuPresentation presentation = new StageMenuPresentation(
                hasApp, multiMember, fullscreen, railActive, android.os.Build.VERSION.SDK_INT, cardCommands,
                resolved, showPairAxis, screenOnMode, powerOverlay, actions.parallelMenusPinned(), style, supportsTopRail,
                actions.menuSlots(), actions.isDockVisible(), actions.isStageEnlarged(), layout,
                actions.isPersistentDockActive());

        boolean twoColumn = StageMenuPresentation.useTwoColumnLayout(usableWidthDp, usableHeightDp);
        boolean compactSpacing = StageMenuPresentation.useCompactSpacing(usableHeightDp, twoColumn,
                presentation.showsStageDirectControls());
        StageMenuPresentation.DirectTab initialDrawer = StageMenuPresentation.shouldAutoExpandDirectControls(usableHeightDp, twoColumn)
                ? StageMenuPresentation.DirectTab.RAIL : null;

        String surfaceTitle = nonStage ? modeSpec.shortLabel : "工作台";
        int preferredWidthDp = twoColumn ? 660 : 460;
        WorkbenchDialog d = new WorkbenchDialog(activity, surfaceTitle, null, preferredWidthDp).anchoredTo(anchor)
                .stageMenuSurface(compactSpacing);
        View layoutMarker = new View(d.getContext());
        layoutMarker.setTag(TWO_COLUMN_STATE_TAG);
        layoutMarker.setSelected(twoColumn);
        layoutMarker.setActivated(layout.landscape());
        layoutMarker.setVisibility(View.GONE);
        d.body.addView(layoutMarker, new LinearLayout.LayoutParams(0, 0));

        // Sticky top header stays visible regardless of body scrolling.
        d.setStickyHeader(buildStickyHeader(d, hasApp ? app : surfaceTitle, actions.appIcon(), hasApp,
                memory, powerSummary, powerColor, twoColumn, actions::back, actions::memory));

        LinearLayout primaryCol;
        LinearLayout secondaryCol;
        if (twoColumn) {
            LinearLayout columns = new LinearLayout(d.getContext());
            columns.setBaselineAligned(false);
            primaryCol = WorkbenchUi.column(d.getContext());
            secondaryCol = WorkbenchUi.column(d.getContext());
            columns.addView(primaryCol, new LinearLayout.LayoutParams(0, -2, 1.08f));
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 0.92f);
            rightLp.leftMargin = WorkbenchUi.dp(d.getContext(), 10);
            columns.addView(secondaryCol, rightLp);
            d.body.addView(columns, new LinearLayout.LayoutParams(-1, -2));
        } else {
            primaryCol = d.body;
            secondaryCol = d.body;
        }

        if (actions.hasExternalDisplay()) {
            d.settingsRow(primaryCol, WorkbenchIcon.Kind.DISPLAY, "外接显示器",
                    "扩展大屏与触控板手势", "已连接", true, true, false, true, actions::externalDisplay);
        }
        modeStrip(d, primaryCol, presentation.modeRow(), resolved, compactSpacing, actions::switchMode);

        final DirectStyleBinding[] directHolder = new DirectStyleBinding[1];
        final Runnable[] heroSyncHolder = new Runnable[1];
        final Runnable[] windowActionSyncHolder = new Runnable[1];
        Runnable onFullscreenToggled = () -> {
            if (heroSyncHolder[0] != null) heroSyncHolder[0].run();
            if (windowActionSyncHolder[0] != null) windowActionSyncHolder[0].run();
            if (directHolder[0] != null) {
                directHolder[0].sync(d.getContext(), actions.currentStyle(),
                        actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            }
        };

        heroSyncHolder[0] = heroCards(d, primaryCol, presentation.heroRows(),
                modeSpec, hasApp, compactSpacing, actions, onFullscreenToggled);

        if (presentation.showsStageDirectControls()) {
            directHolder[0] = stageDirectControls(d, primaryCol, style == null ? WorkspaceStyle.DEFAULT : style,
                    supportsTopRail, fullscreen, initialDrawer, twoColumn, actions, () -> {
                        if (heroSyncHolder[0] != null) heroSyncHolder[0].run();
                        if (windowActionSyncHolder[0] != null) windowActionSyncHolder[0].run();
                    });
        } else if (!presentation.modeActionRows().isEmpty()) {
            actionStrip(d, primaryCol, presentation.modeActionRows(), false, twoColumn, false, actions);
        }

        // Keep the mode controls together on the left in landscape, with common tools on the right.
        if (!presentation.windowActionRows().isEmpty()) {
            LinearLayout target = presentation.showsStageDirectControls() ? secondaryCol : primaryCol;
            boolean narrow = twoColumn ? presentation.showsStageDirectControls() : usableWidthDp < 360;
            windowActionSyncHolder[0] = actionStrip(d, target, presentation.windowActionRows(),
                    resolved == WorkspaceMode.SPATIAL_CANVAS && actions.isSliceCropped(), twoColumn, narrow, actions);
        }

        if (!actions.isExternalStage()) {
            orientationRow(d, secondaryCol, actions);
        } else if (actions.externalDpi() > 0) {
            externalDpiBlock(d, secondaryCol, actions);
        }

        // Stable 2x2 workspace grid + dedicated full-width All Settings bar.
        workspaceGridBlock(d, secondaryCol, presentation.quickActionRows(), presentation.moreEntryRow(),
                actions.transferShelfCount(), compactSpacing, actions);

        // Sticky footer buttons.
        if (hasApp) {
            Button close = d.action("关闭当前窗口", false, () -> d.runAfterDismiss(actions::remove));
            styleFooterButton(close, WorkbenchUi.TILE, WorkbenchUi.LINE, WorkbenchUi.INK, twoColumn);
            close.setContentDescription("关闭当前应用窗口，保留其他窗口");
        }
        Button exit = d.action("回到主页面", false, () -> d.runAfterDismiss(actions::exit));
        styleFooterButton(exit, WorkbenchUi.DANGER_SURFACE, 0x48ff8c82, WorkbenchUi.DANGER, twoColumn);
        return d;
    }

    static boolean showsSliceRestore(WorkbenchDialog dialog) {
        return dialog.findPanelViewWithTag(SLICE_RESTORE_TAG) != null;
    }

    static boolean needsLayoutRefresh(WorkbenchDialog dialog, boolean twoColumn, boolean ribbon, boolean landscape) {
        View marker = dialog.findPanelViewWithTag(TWO_COLUMN_STATE_TAG);
        return marker != null && (marker.isSelected() != twoColumn || (ribbon && marker.isActivated() != landscape));
    }

    private interface FloatingDockBinding {
        void update(boolean visible);
    }

    // A menu can survive onPause, which hides the floating Dock. Refresh its one shortcut in place.
    private static void trackFloatingDock(WorkbenchDialog dialog, View button, int slotIndex, Actions actions,
                                          Consumer<StageMenuPresentation.Row> render) {
        dialog.body.setTag(R.id.stage_floating_dock, (FloatingDockBinding) visible -> {
            StageMenuPresentation.Row latest = StageMenuPresentation.floatingDockRow(visible, slotIndex);
            render.accept(latest);
            Runnable handler = handlerFor(latest.command, actions);
            button.setOnClickListener(v -> dialog.runAfterDismiss(handler));
        });
    }

    static void updateFloatingDock(WorkbenchDialog dialog, boolean visible) {
        Object binding = dialog.body.getTag(R.id.stage_floating_dock);
        if (binding instanceof FloatingDockBinding dock) dock.update(visible);
    }

    static void updateMemorySummary(WorkbenchDialog dialog, String memory) {
        if (dialog == null) return;
        TextView value = dialog.findPanelViewWithTag(MEMORY_VALUE_TAG);
        if (value == null) return;
        value.setText(memory);
        View telemetry = dialog.findPanelViewWithTag(TELEMETRY_BAR_TAG);
        if (telemetry != null) {
            telemetry.setContentDescription("系统可用内存 " + memory + "，点击查看内存与功耗详情");
        }
    }

    static void updatePowerSummary(WorkbenchDialog dialog, String powerSummary, int powerColor) {
        if (dialog == null) return;
        View sep = dialog.findPanelViewWithTag(POWER_SEP_TAG);
        TextView value = dialog.findPanelViewWithTag(POWER_VALUE_TAG);
        if (value == null) return;
        if (powerSummary == null || powerSummary.isEmpty()) {
            value.setVisibility(View.GONE);
            if (sep != null) sep.setVisibility(View.GONE);
            return;
        }
        value.setVisibility(View.VISIBLE);
        if (sep != null) sep.setVisibility(View.VISIBLE);
        if (!powerSummary.contentEquals(value.getText())) value.setText(powerSummary);
        value.setTextColor(powerColor);
    }

    static void updateDirectStyle(WorkbenchDialog dialog, WorkspaceStyle style, boolean phonePortrait, boolean fullscreen) {
        updateDirectStyle(dialog, style, phonePortrait, phonePortrait, fullscreen);
    }

    static void updateDirectStyle(WorkbenchDialog dialog, WorkspaceStyle style, boolean phonePortrait, boolean portrait, boolean fullscreen) {
        if (dialog == null || dialog.body == null) return;
        Object binding = dialog.body.getTag(R.id.stage_direct_style);
        if (binding instanceof DirectStyleBinding) {
            ((DirectStyleBinding) binding).sync(dialog.getContext(), style == null ? WorkspaceStyle.DEFAULT : style, phonePortrait, portrait, fullscreen);
        }
    }

    static void updateExternalDpi(WorkbenchDialog dialog, int currentDpi, int defaultDpi,
                                  boolean customActive, int[] presets) {
        if (dialog == null) return;
        View view = dialog.findPanelViewWithTag(EXTERNAL_DPI_TAG);
        if (view instanceof ExternalDpiView dpiView) {
            dpiView.sync(currentDpi, defaultDpi, customActive, presets);
        }
    }

    static void cancelActiveSliderPreview(WorkbenchDialog dialog) {
        if (dialog == null || dialog.body == null) return;
        Object binding = dialog.body.getTag(R.id.stage_direct_style);
        if (binding instanceof DirectStyleBinding) {
            ((DirectStyleBinding) binding).cancelActiveSliderPreview(dialog.getContext());
        }
        View dpiView = dialog.findPanelViewWithTag(EXTERNAL_DPI_TAG);
        if (dpiView instanceof ExternalDpiView externalDpi) {
            externalDpi.cancelActiveDrag();
        }
    }

    private static View buildStickyHeader(WorkbenchDialog d, String title, Drawable appIcon, boolean hasApp,
                                          String memory, String powerSummary, int powerColor, boolean compactSingleLine,
                                          Runnable backAction, Runnable memoryAction) {
        Context c = d.getContext();
        LinearLayout container = WorkbenchUi.column(c);

        LinearLayout topRow = new LinearLayout(c);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(WorkbenchUi.dp(c, 2), 0, 0, 0);
        if (hasApp && appIcon != null) {
            ImageView icon = new ImageView(c);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            StageDock.bindIcon(icon, appIcon);
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int iconSize = WorkbenchUi.dp(c, compactSingleLine ? 22 : 24);
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
            iconLp.rightMargin = WorkbenchUi.dp(c, 8);
            topRow.addView(icon, iconLp);
        } else if (hasApp) {
            View dot = new View(c);
            dot.setBackground(WorkbenchUi.shape(c, WorkbenchUi.SUCCESS, 4));
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 8));
            dotParams.rightMargin = WorkbenchUi.dp(c, 8);
            topRow.addView(dot, dotParams);
        }

        TextView name = WorkbenchUi.text(c, title, compactSingleLine ? 14.5f : 15.5f, WorkbenchUi.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(name, compactSingleLine
                ? new LinearLayout.LayoutParams(-2, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));

        if (compactSingleLine) {
            LinearLayout inlineTele = buildTelemetryBar(d, memory, powerSummary, powerColor, true, memoryAction);
            LinearLayout.LayoutParams teleLp = new LinearLayout.LayoutParams(0, -2, 1);
            teleLp.leftMargin = WorkbenchUi.dp(c, 10);
            teleLp.rightMargin = WorkbenchUi.dp(c, 8);
            topRow.addView(inlineTele, teleLp);
        }

        if (hasApp) {
            LinearLayout backBtn = new LinearLayout(c);
            backBtn.setGravity(Gravity.CENTER);
            backBtn.setMinimumHeight(WorkbenchUi.dp(c, 30));
            backBtn.setPadding(WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 4));
            backBtn.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.GROUP, WorkbenchUi.LINE, 99));
            backBtn.setFocusable(true);
            backBtn.setContentDescription("向当前应用发送一次返回");
            backBtn.setTooltipText("向当前应用发送一次返回");
            backBtn.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.BACK, WorkbenchUi.MUTED_READABLE),
                    new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 13), WorkbenchUi.dp(c, 13)));
            TextView backLabel = WorkbenchUi.text(c, "返回", 12, WorkbenchUi.INK);
            backLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-2, -2);
            backLp.leftMargin = WorkbenchUi.dp(c, 3);
            backBtn.addView(backLabel, backLp);
            backBtn.setOnClickListener(v -> d.runAfterDismiss(backAction));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = WorkbenchUi.dp(c, 8);
            topRow.addView(backBtn, lp);
        }

        FrameLayout closeBtn = new FrameLayout(c);
        int closeSize = WorkbenchUi.dp(c, 30);
        closeBtn.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.GROUP, WorkbenchUi.LINE, 99));
        closeBtn.setFocusable(true);
        closeBtn.setContentDescription("收起主菜单");
        closeBtn.setTooltipText("收起主菜单");
        closeBtn.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.CLOSE, WorkbenchUi.MUTED_READABLE),
                new FrameLayout.LayoutParams(WorkbenchUi.dp(c, 13), WorkbenchUi.dp(c, 13), Gravity.CENTER));
        closeBtn.setOnClickListener(v -> d.dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(closeSize, closeSize);
        closeLp.leftMargin = WorkbenchUi.dp(c, 6);
        topRow.addView(closeBtn, closeLp);

        container.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

        if (!compactSingleLine) {
            LinearLayout telemetryBar = buildTelemetryBar(d, memory, powerSummary, powerColor, false, memoryAction);
            LinearLayout.LayoutParams teleLp = new LinearLayout.LayoutParams(-1, -2);
            teleLp.topMargin = WorkbenchUi.dp(c, 5);
            container.addView(telemetryBar, teleLp);
        }

        View divider = new View(c);
        divider.setBackgroundColor(0x16ffffff);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, WorkbenchUi.dp(c, 1)));
        divLp.topMargin = WorkbenchUi.dp(c, compactSingleLine ? 5 : 6);
        divLp.bottomMargin = WorkbenchUi.dp(c, compactSingleLine ? 5 : 8);
        container.addView(divider, divLp);
        return container;
    }

    private static LinearLayout buildTelemetryBar(WorkbenchDialog d, String memory, String powerSummary,
                                                  int powerColor, boolean inline, Runnable memoryAction) {
        Context c = d.getContext();
        LinearLayout bar = new LinearLayout(c);
        bar.setTag(TELEMETRY_BAR_TAG);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(WorkbenchUi.dp(c, inline ? 8 : 4), WorkbenchUi.dp(c, inline ? 4 : 3),
                WorkbenchUi.dp(c, inline ? 7 : 2), WorkbenchUi.dp(c, inline ? 4 : 3));
        bar.setBackground(inline ? WorkbenchUi.touch(c, WorkbenchUi.GROUP, 10) : WorkbenchUi.touch(c, 0, 8));
        bar.setFocusable(true);
        bar.setContentDescription("系统可用内存 " + memory + "，点击查看内存与功耗详情");
        bar.setTooltipText("查看内存与功耗详情");

        TextView memPrefix = WorkbenchUi.text(c, inline ? "内存" : "可用内存", 12, WorkbenchUi.MUTED);
        memPrefix.setMaxLines(1);
        bar.addView(memPrefix);

        TextView memValue = WorkbenchUi.text(c, memory, 12, 0xe8eef2f7);
        memValue.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        memValue.setFontFeatureSettings("tnum");
        memValue.setMaxLines(1);
        memValue.setTag(MEMORY_VALUE_TAG);
        LinearLayout.LayoutParams memLp = new LinearLayout.LayoutParams(-2, -2);
        memLp.leftMargin = WorkbenchUi.dp(c, 5);
        bar.addView(memValue, memLp);

        boolean hasPower = powerSummary != null && !powerSummary.isEmpty();
        TextView sep = WorkbenchUi.text(c, "·", 12, 0x66ffffff);
        sep.setTag(POWER_SEP_TAG);
        sep.setVisibility(hasPower ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(-2, -2);
        sepLp.leftMargin = WorkbenchUi.dp(c, 6);
        sepLp.rightMargin = WorkbenchUi.dp(c, 6);
        bar.addView(sep, sepLp);

        TextView powerVal = WorkbenchUi.text(c, hasPower ? powerSummary : "", 12, powerColor);
        powerVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        powerVal.setFontFeatureSettings("tnum");
        powerVal.setMaxLines(1);
        powerVal.setEllipsize(TextUtils.TruncateAt.END);
        powerVal.setTag(POWER_VALUE_TAG);
        powerVal.setVisibility(hasPower ? View.VISIBLE : View.GONE);
        bar.addView(powerVal, new LinearLayout.LayoutParams(-2, -2));

        bar.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));

        TextView detailText = WorkbenchUi.text(c, "详情", 12, WorkbenchUi.MUTED);
        detailText.setMaxLines(1);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-2, -2);
        detailLp.leftMargin = WorkbenchUi.dp(c, 6);
        bar.addView(detailText, detailLp);

        ImageView arrow = WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.MUTED);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12));
        arrowLp.leftMargin = WorkbenchUi.dp(c, 2);
        bar.addView(arrow, arrowLp);

        bar.setOnClickListener(v -> d.runAfterDismiss(memoryAction));
        return bar;
    }

    private static void modeStrip(WorkbenchDialog d, LinearLayout parent, StageMenuPresentation.Row row,
                                  WorkspaceMode mode, boolean compact, Runnable switchMode) {
        Context c = d.getContext();
        LinearLayout strip = new LinearLayout(c);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, compact ? 5 : 8),
                WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, compact ? 5 : 8));
        strip.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 14));
        strip.setFocusable(true);
        strip.setContentDescription("当前模式：" + row.label + "，点击切换工作台模式");

        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(WorkbenchUi.shape(c, 0x1affffff, 9));
        iconBox.addView(WorkbenchUi.icon(c, StageModePanel.iconFor(mode), WorkbenchUi.ACCENT),
                new FrameLayout.LayoutParams(WorkbenchUi.dp(c, 17), WorkbenchUi.dp(c, 17), Gravity.CENTER));
        int boxSize = WorkbenchUi.dp(c, compact ? 30 : 32);
        strip.addView(iconBox, new LinearLayout.LayoutParams(boxSize, boxSize));

        LinearLayout words = WorkbenchUi.column(c);
        TextView title = WorkbenchUi.text(c, row.label, 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        words.addView(title);
        TextView desc = WorkbenchUi.text(c, row.subtitle == null ? "" : row.subtitle, 12, WorkbenchUi.MUTED);
        desc.setMaxLines(1);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = WorkbenchUi.dp(c, 2);
        words.addView(desc, descLp);
        LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(0, -2, 1);
        wordsLp.leftMargin = WorkbenchUi.dp(c, 10);
        wordsLp.rightMargin = WorkbenchUi.dp(c, 8);
        strip.addView(words, wordsLp);

        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 4.5f), WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 4.5f));
        pill.setBackground(WorkbenchUi.shape(c, 0x1effffff, 99));
        TextView pillText = WorkbenchUi.text(c, compact ? "切换" : "切换模式", 12, WorkbenchUi.ACCENT);
        pillText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        pill.addView(pillText);
        ImageView arrow = WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.ACCENT);
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 12));
        arrowLp.leftMargin = WorkbenchUi.dp(c, 2);
        pill.addView(arrow, arrowLp);
        strip.addView(pill);

        strip.setOnClickListener(v -> d.runAfterDismiss(switchMode));
        parent.addView(strip, new LinearLayout.LayoutParams(-1, -2));
    }

    private static Runnable heroCards(WorkbenchDialog d, LinearLayout parent, List<StageMenuPresentation.Row> rows,
                                      WorkspaceModeSpec spec, boolean hasApp, boolean compact,
                                      Actions actions, Runnable onFullscreenToggled) {
        if (rows.isEmpty()) return null;
        boolean parallelMode = spec.mode == WorkspaceMode.PARALLEL;
        Context c = d.getContext();

        LinearLayout container = new LinearLayout(c);
        container.setBaselineAligned(false);
        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(-1, -2);
        containerParams.topMargin = WorkbenchUi.dp(c, compact ? 6 : 8);
        List<Runnable> fullscreenSyncs = new ArrayList<>();

        for (StageMenuPresentation.Row row : rows) {
            WorkbenchIcon.Kind iconKind = iconForCommand(row.command);
            LinearLayout card = WorkbenchUi.column(c);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int vertical = WorkbenchUi.dp(c, compact ? 6 : 9);
            card.setPadding(WorkbenchUi.dp(c, 9), vertical, WorkbenchUi.dp(c, 9), vertical);
            card.setFocusable(true);

            LinearLayout topRow = new LinearLayout(c);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            topRow.setMinimumHeight(WorkbenchUi.dp(c, 20));
            ImageView icon = WorkbenchUi.icon(c, iconKind, row.iconColor());
            topRow.addView(icon, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 15), WorkbenchUi.dp(c, 15)));
            TextView title = WorkbenchUi.text(c, row.label, 13f, row.labelColor());
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1);
            titleLp.leftMargin = WorkbenchUi.dp(c, 4.5f);
            titleLp.rightMargin = WorkbenchUi.dp(c, 3);
            topRow.addView(title, titleLp);

            TextView badge = WorkbenchUi.text(c, "", 12, row.badgeTextColor());
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setPadding(WorkbenchUi.dp(c, 4.5f), WorkbenchUi.dp(c, 1), WorkbenchUi.dp(c, 4.5f), WorkbenchUi.dp(c, 1));
            topRow.addView(badge);
            if (row.command == StageMenuPresentation.Command.HYPER_ARRANGE
                    || row.command == StageMenuPresentation.Command.OPEN_CANVAS_LAYOUT
                    || row.command == StageMenuPresentation.Command.SPATIAL_SETTINGS) {
                topRow.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.MUTED),
                        new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 13), WorkbenchUi.dp(c, 13)));
            }
            card.addView(topRow, new LinearLayout.LayoutParams(-1, -2));

            TextView subtitle = WorkbenchUi.text(c, "", 12, row.subtitleColor());
            subtitle.setMaxLines(1);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
            subLp.topMargin = WorkbenchUi.dp(c, 4);
            card.addView(subtitle, subLp);

            HeroCardViews views = new HeroCardViews(card, icon, title, badge, subtitle);
            boolean canLongPress = row.slotIndex >= 0;

            if (row.command == StageMenuPresentation.Command.DOCK_VISIBLE) {
                int slotIndex = row.slotIndex;
                Runnable syncDockHero = () -> {
                    StageMenuPresentation.Row next = actions.isPersistentDockActive()
                            ? StageMenuPresentation.persistentDockHeroRow().withSlotIndex(slotIndex)
                            : StageMenuPresentation.floatingDockRow(actions.isDockVisible(), slotIndex);
                    views.bind(c, iconKind, next, canLongPress);
                };
                card.setOnClickListener(v -> {
                    if (actions.isPersistentDockActive()) {
                        actions.toggleDockVisible();
                        syncDockHero.run();
                        if (onFullscreenToggled != null) onFullscreenToggled.run();
                    } else {
                        boolean target = !actions.isDockVisible();
                        d.runAfterDismiss(() -> actions.setFloatingDockVisible(target));
                    }
                });
                fullscreenSyncs.add(syncDockHero);
            } else if (row.command == StageMenuPresentation.Command.WORKSPACE_FULLSCREEN) {
                // In-place fullscreen toggle (no menu dismissal), syncing dependent tiles & sliders immediately.
                card.setOnClickListener(v -> {
                    if (!hasApp && !actions.isFullscreen()) return;
                    actions.setFullscreen(!actions.isFullscreen());
                    if (onFullscreenToggled != null) onFullscreenToggled.run();
                });
            } else if (row.enabled) {
                if (row.command == StageMenuPresentation.Command.RAIL_ACTIVITY) {
                    card.setOnClickListener(v -> {
                        actions.railActivity();
                        views.bind(c, iconKind,
                                StageMenuPresentation.railActivityRow(actions.isRailActive(), parallelMode, android.os.Build.VERSION.SDK_INT)
                                        .withSlotIndex(row.slotIndex), canLongPress);
                    });
                } else if (row.command == StageMenuPresentation.Command.PIN_PARALLEL_MENUS) {
                    card.setOnClickListener(v -> {
                        actions.setParallelMenusPinned(!actions.parallelMenusPinned());
                        views.bind(c, iconKind,
                                StageMenuPresentation.parallelMenusRow(actions.parallelMenusPinned())
                                        .withSlotIndex(row.slotIndex), canLongPress);
                    });
                } else if (row.command == StageMenuPresentation.Command.POWER_OVERLAY) {
                    card.setOnClickListener(v -> {
                        actions.powerOverlay();
                        views.bind(c, iconKind,
                                StageMenuPresentation.powerOverlayRow(actions.isPowerOverlay())
                                        .withSlotIndex(row.slotIndex), canLongPress);
                    });
                } else {
                    Runnable handler = handlerFor(row.command, actions);
                    card.setOnClickListener(v -> d.runAfterDismiss(handler));
                }
            }
            if (canLongPress) {
                int slotIndex = row.slotIndex;
                card.setOnLongClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    d.runAfterDismiss(() -> actions.editHeroSlot(slotIndex));
                    return true;
                });
            }
            views.bind(c, iconKind, row, canLongPress);

            if (row.isFloatingDock()) {
                trackFloatingDock(d, card, row.slotIndex, actions, latest -> views.bind(c, iconKind, latest, canLongPress));
            } else if (row.command == StageMenuPresentation.Command.WORKSPACE_FULLSCREEN) {
                int slotIndex = row.slotIndex;
                fullscreenSyncs.add(() -> views.bind(c, iconKind,
                        StageMenuPresentation.fullscreenRow(actions.isFullscreen(), hasApp, spec.mode != WorkspaceMode.STAGE, spec.fullscreenLabel)
                                .withSlotIndex(slotIndex), canLongPress));
            }

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (container.getChildCount() > 0) cardParams.leftMargin = WorkbenchUi.dp(c, 8);
            container.addView(card, cardParams);
        }
        parent.addView(container, containerParams);
        if (fullscreenSyncs.isEmpty()) return null;
        return () -> { for (Runnable sync : fullscreenSyncs) sync.run(); };
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private static DirectStyleBinding stageDirectControls(WorkbenchDialog d, LinearLayout parent,
                                                          WorkspaceStyle initialStyle,
                                                          boolean supportsTopRail, boolean fullscreen,
                                                          StageMenuPresentation.DirectTab initialDrawer,
                                                          boolean collapsible,
                                                          Actions actions, Runnable onFullscreenSync) {
        Context c = d.getContext();

        // Unified frosted direct-controls card with integrated segmented tab bar.
        LinearLayout box = WorkbenchUi.column(c);
        box.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 9));
        box.setBackground(WorkbenchUi.groupCard(c, 15));

        LinearLayout tabBar = new LinearLayout(c);
        tabBar.setBaselineAligned(false);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setPadding(WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 3));
        tabBar.setBackground(WorkbenchUi.segmentedTrack(c, 11));
        TabButton railTab = buildTabButton(c, StageMenuPresentation.DirectTab.RAIL);
        TabButton primaryTab = buildTabButton(c, StageMenuPresentation.DirectTab.PRIMARY);
        tabBar.addView(railTab.container, new LinearLayout.LayoutParams(0, -2, 1));
        View tabDivider = new View(c);
        tabDivider.setBackgroundColor(0x26ffffff);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(Math.max(1, WorkbenchUi.dp(c, 1)), WorkbenchUi.dp(c, 16));
        divLp.leftMargin = WorkbenchUi.dp(c, 2);
        divLp.rightMargin = WorkbenchUi.dp(c, 2);
        tabBar.addView(tabDivider, divLp);
        tabBar.addView(primaryTab.container, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(tabBar, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout railPane = WorkbenchUi.column(c);
        railPane.setPadding(0, WorkbenchUi.dp(c, 9), 0, 0);

        TextView posSummary = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        posSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        railPane.addView(sectionHeader(c, "方向", posSummary));

        LinearLayout posGroup = new LinearLayout(c);
        posGroup.setBaselineAligned(false);
        LinearLayout.LayoutParams posGroupLp = new LinearLayout.LayoutParams(-1, -2);
        posGroupLp.topMargin = WorkbenchUi.dp(c, 5);
        railPane.addView(posGroup, posGroupLp);

        LinearLayout railSubContainer = WorkbenchUi.column(c);
        LinearLayout.LayoutParams subContainerLp = new LinearLayout.LayoutParams(-1, -2);
        subContainerLp.topMargin = WorkbenchUi.dp(c, 8);

        TextView cardSummary = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        cardSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        railSubContainer.addView(sectionHeader(c, "尺寸", cardSummary));
        LinearLayout cardGroup = new LinearLayout(c);
        cardGroup.setBaselineAligned(false);
        LinearLayout.LayoutParams cardGroupLp = new LinearLayout.LayoutParams(-1, -2);
        cardGroupLp.topMargin = WorkbenchUi.dp(c, 5);
        railSubContainer.addView(cardGroup, cardGroupLp);

        LinearLayout customDrawer = buildSliderDrawer(c);
        LinearLayout.LayoutParams customDrawerLp = new LinearLayout.LayoutParams(-1, -2);
        customDrawerLp.topMargin = WorkbenchUi.dp(c, 7);
        TextView customTitle = WorkbenchUi.text(c, "主窗 / 应用栏分隔", 12, WorkbenchUi.MUTED_READABLE);
        customTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        TextView customValue = buildSliderValueView(c);
        TextView customReset = buildResetPill(c, "重置");
        customDrawer.addView(buildSliderHeader(c, customTitle, customValue, customReset));
        SeekBar customSlider = buildCompactSeekBar(c, "主窗与应用栏分隔");
        customDrawer.addView(customSlider, new LinearLayout.LayoutParams(-1, WorkbenchUi.dp(c, 34)));
        LinearLayout customEnds = new LinearLayout(c);
        customEnds.setPadding(WorkbenchUi.dp(c, 2), 0, WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 2));
        TextView mainMore = WorkbenchUi.text(c, "主窗更大", 12, WorkbenchUi.MUTED);
        TextView railMore = WorkbenchUi.text(c, "应用栏更大", 12, WorkbenchUi.MUTED);
        customEnds.addView(mainMore, new LinearLayout.LayoutParams(0, -2, 1));
        customEnds.addView(railMore);
        customDrawer.addView(customEnds);
        railSubContainer.addView(customDrawer, customDrawerLp);

        LinearLayout tiltRow = WorkbenchUi.column(c);
        LinearLayout.LayoutParams tiltRowLp = new LinearLayout.LayoutParams(-1, -2);
        tiltRowLp.topMargin = WorkbenchUi.dp(c, 8);
        TextView tiltSummary = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        tiltSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tiltRow.addView(sectionHeader(c, "卡片视角", tiltSummary));
        LinearLayout tiltGroup = new LinearLayout(c);
        tiltGroup.setBaselineAligned(false);
        LinearLayout.LayoutParams tiltGroupLp = new LinearLayout.LayoutParams(-1, -2);
        tiltGroupLp.topMargin = WorkbenchUi.dp(c, 5);
        tiltRow.addView(tiltGroup, tiltGroupLp);
        railSubContainer.addView(tiltRow, tiltRowLp);
        LinearLayout extras = new LinearLayout(c);
        extras.setBaselineAligned(false);
        SegmentButton<String> add = buildTextSegment(c, "add", "末尾加号");
        SegmentButton<String> badges = buildTextSegment(c, "badges", "预览角标");
        Runnable syncExtras = () -> {
            boolean full = actions.isFullscreen(), dock = actions.isDockVisible();
            boolean required = StageLayout.requiresRailAdd(actions.railWindowCount(), full, dock);
            String label = !required ? "末尾加号" : full ? "全屏保留加号"
                    : !dock ? "Dock 隐藏时保留加号" : "空栏保留加号";
            if (!label.contentEquals(add.label.getText())) add.label.setText(label);
            add.apply(c, required || actions.showRailAdd(), !required);
            badges.apply(c, actions.showRailBadges(), true);
        };
        syncExtras.run();
        add.container.setOnClickListener(v -> {
            actions.setRailExtras(!actions.showRailAdd(), actions.showRailBadges());
            syncExtras.run();
        });
        badges.container.setOnClickListener(v -> {
            actions.setRailExtras(actions.showRailAdd(), !actions.showRailBadges());
            syncExtras.run();
        });
        extras.addView(add.container, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams badgesLp = new LinearLayout.LayoutParams(0, -2, 1);
        badgesLp.leftMargin = WorkbenchUi.dp(c, 6);
        extras.addView(badges.container, badgesLp);
        LinearLayout.LayoutParams extrasLp = new LinearLayout.LayoutParams(-1, -2);
        extrasLp.topMargin = WorkbenchUi.dp(c, 8);
        railSubContainer.addView(extras, extrasLp);
        railPane.addView(railSubContainer, subContainerLp);
        FrameLayout panes = new FrameLayout(c);
        panes.addView(railPane, new FrameLayout.LayoutParams(-1, -2));
        box.addView(panes, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout primaryPane = WorkbenchUi.column(c);
        primaryPane.setPadding(0, WorkbenchUi.dp(c, 9), 0, 0);
        TextView aspectSummary = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        aspectSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        primaryPane.addView(sectionHeader(c, "画面比例（宽:高）", aspectSummary));

        LinearLayout aspectGroup = new LinearLayout(c);
        aspectGroup.setBaselineAligned(false);
        LinearLayout.LayoutParams aspectGroupLp = new LinearLayout.LayoutParams(-1, -2);
        aspectGroupLp.topMargin = WorkbenchUi.dp(c, 5);
        primaryPane.addView(aspectGroup, aspectGroupLp);

        TextView scaleSummary = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        scaleSummary.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout scaleHeader = sectionHeader(c, "显示缩放", scaleSummary);
        LinearLayout.LayoutParams scaleHeadLp = new LinearLayout.LayoutParams(-1, -2);
        scaleHeadLp.topMargin = WorkbenchUi.dp(c, 14);
        primaryPane.addView(scaleHeader, scaleHeadLp);

        LinearLayout scaleDrawer = buildSliderDrawer(c);
        LinearLayout.LayoutParams scaleDrawerLp = new LinearLayout.LayoutParams(-1, -2);
        scaleDrawerLp.topMargin = WorkbenchUi.dp(c, 5);
        TextView scaleHint = WorkbenchUi.text(c, "纯画面缩放（不改应用分辨率）", 12, WorkbenchUi.MUTED);
        TextView scaleValue = buildSliderValueView(c);
        TextView scaleReset = buildResetPill(c, "100%");
        scaleDrawer.addView(buildSliderHeader(c, scaleHint, scaleValue, scaleReset));
        SeekBar scaleSlider = buildCompactSeekBar(c, "主窗显示缩放");
        scaleSlider.setMax(40);
        scaleDrawer.addView(scaleSlider, new LinearLayout.LayoutParams(-1, WorkbenchUi.dp(c, 46)));
        primaryPane.addView(scaleDrawer, scaleDrawerLp);
        panes.addView(primaryPane, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));

        DirectStyleBinding binding = new DirectStyleBinding(
                d, actions, initialDrawer, collapsible,
                railTab, primaryTab, tabDivider, railPane, primaryPane,
                posSummary, railSubContainer, cardSummary,
                customDrawer, customTitle, customValue, customReset, customSlider,
                tiltRow, tiltSummary,
                aspectSummary, scaleSummary,
                scaleDrawer, scaleHint, scaleValue, scaleReset, scaleSlider,
                onFullscreenSync, syncExtras);
        d.body.setTag(R.id.stage_direct_style, binding);

        railTab.container.setOnClickListener(v -> binding.selectTab(c, StageMenuPresentation.DirectTab.RAIL,
                actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen()));
        primaryTab.container.setOnClickListener(v -> binding.selectTab(c, StageMenuPresentation.DirectTab.PRIMARY,
                actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen()));

        for (StageMenuPresentation.RailPosition pos : StageMenuPresentation.RailPosition.options()) {
            WorkbenchIcon.Kind iconKind = iconForRailPosition(pos);
            SegmentButton<StageMenuPresentation.RailPosition> btn = buildIconSegment(c, pos, iconKind, pos.shortLabel);
            btn.container.setContentDescription("应用栏位置：" + pos.summaryLabel);
            btn.container.setOnClickListener(v -> {
                actions.applyRailPosition(pos);
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (posGroup.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 5);
            posGroup.addView(btn.container, lp);
            binding.posButtons.add(btn);
        }

        for (StageMenuPresentation.CardStyleOption opt : StageMenuPresentation.CardStyleOption.values()) {
            SegmentButton<StageMenuPresentation.CardStyleOption> btn = buildTextSegment(c, opt, opt.label);
            btn.container.setContentDescription("应用栏样式：" + opt.label);
            btn.container.setOnClickListener(v -> {
                actions.applyCardMode(opt.mode);
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (cardGroup.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 5);
            cardGroup.addView(btn.container, lp);
            binding.cardButtons.add(btn);
        }

        customReset.setOnClickListener(v -> {
            int defaultDp = DirectStyleBinding.effectiveDefaultCustomDp(
                    binding.horizontalRail, binding.portraitScene, binding.customMin, binding.customMax);
            actions.commitCustomRailDimension(binding.horizontalRail, binding.portraitScene, defaultDp);
            binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
        });
        customSlider.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) binding.customDrag.onTouchDown();
            else if (action == MotionEvent.ACTION_CANCEL) binding.customDrag.onTouchCancel();
            return false;
        });
        customSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                binding.customDrag.onStartTracking();
                binding.dragHorizontal = binding.horizontalRail;
                binding.dragPortrait = binding.portraitScene;
                binding.dragCustomMin = binding.customMin;
                binding.dragCustomMax = binding.customMax;
                customDrawer.setBackground(WorkbenchUi.menuPanel(c, 12));
                d.setPreviewPeek(true, customDrawer);
            }

            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                SliderDragController.ProgressAction effect =
                        binding.customDrag.onProgressChanged(binding.syncingSliders, fromUser);
                if (effect == SliderDragController.ProgressAction.IGNORE) return;
                boolean horiz = binding.customDrag.isDragging() ? binding.dragHorizontal : binding.horizontalRail;
                boolean portrait = binding.customDrag.isDragging() ? binding.dragPortrait : binding.portraitScene;
                int min = binding.customDrag.isDragging() ? binding.dragCustomMin : binding.customMin;
                int max = binding.customDrag.isDragging() ? binding.dragCustomMax : binding.customMax;
                int dp = min + progress;
                customValue.setText(DirectStyleBinding.railLabel(dp));
                int defaultDp = DirectStyleBinding.effectiveDefaultCustomDp(horiz, portrait, min, max);
                customReset.setVisibility(max > min && dp != defaultDp ? View.VISIBLE : View.GONE);
                if (effect == SliderDragController.ProgressAction.PREVIEW) {
                    actions.previewCustomRailDimension(horiz, portrait, dp);
                } else if (effect == SliderDragController.ProgressAction.COMMIT) {
                    actions.commitCustomRailDimension(horiz, portrait, dp);
                    binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                boolean shouldCommit = binding.customDrag.onStopTracking();
                customDrawer.setBackground(WorkbenchUi.field(c, 11));
                d.setPreviewPeek(false, customDrawer);
                if (!shouldCommit) {
                    actions.cancelStylePreview();
                } else {
                    int dp = binding.dragCustomMin + seekBar.getProgress();
                    actions.commitCustomRailDimension(binding.dragHorizontal, binding.dragPortrait, dp);
                }
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            }
        });

        for (StageMenuPresentation.RailTiltOption opt : StageMenuPresentation.RailTiltOption.values()) {
            WorkbenchIcon.Kind iconKind = opt.flat ? WorkbenchIcon.Kind.RAIL_FLAT : WorkbenchIcon.Kind.RAIL_TILTED;
            SegmentButton<StageMenuPresentation.RailTiltOption> btn = buildInlineIconSegment(c, opt, iconKind, opt.label);
            btn.container.setContentDescription("应用栏卡片视角：" + opt.label);
            btn.container.setOnClickListener(v -> {
                actions.applyFlatRail(opt.flat);
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (tiltGroup.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 6);
            tiltGroup.addView(btn.container, lp);
            binding.tiltButtons.add(btn);
        }

        for (StageMenuPresentation.AspectOption opt : StageMenuPresentation.AspectOption.values()) {
            SegmentButton<StageMenuPresentation.AspectOption> btn = buildTextSegment(c, opt, opt.label);
            btn.container.setMinimumHeight(WorkbenchUi.dp(c, 44));
            btn.container.setPadding(0, btn.container.getPaddingTop(), 0, btn.container.getPaddingBottom());
            btn.container.setContentDescription("画面比例：" + opt.summary);
            btn.container.setOnClickListener(v -> {
                actions.applyAspectRatio(opt.ratio);
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            });
            float weight = opt == StageMenuPresentation.AspectOption.RATIO_16_10 ? 1.2f : 1f;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, weight);
            if (aspectGroup.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 3);
            aspectGroup.addView(btn.container, lp);
            binding.aspectButtons.add(btn);
        }

        scaleReset.setOnClickListener(v -> {
            actions.commitPrimaryScale(1f);
            binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
        });
        scaleSlider.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) binding.scaleDrag.onTouchDown();
            else if (action == MotionEvent.ACTION_CANCEL) binding.scaleDrag.onTouchCancel();
            return false;
        });
        scaleSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                binding.scaleDrag.onStartTracking();
                scaleDrawer.setBackground(WorkbenchUi.menuPanel(c, 12));
                d.setPreviewPeek(true, scaleDrawer);
            }

            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                SliderDragController.ProgressAction effect =
                        binding.scaleDrag.onProgressChanged(binding.syncingSliders, fromUser);
                if (effect == SliderDragController.ProgressAction.IGNORE) return;
                int pct = 60 + progress;
                scaleValue.setText(DirectStyleBinding.scaleLabel(pct));
                scaleReset.setVisibility(pct != 100 ? View.VISIBLE : View.GONE);
                if (effect == SliderDragController.ProgressAction.PREVIEW) {
                    actions.previewPrimaryScale(pct / 100f);
                } else if (effect == SliderDragController.ProgressAction.COMMIT) {
                    actions.commitPrimaryScale(pct / 100f);
                    binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
                }
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                boolean shouldCommit = binding.scaleDrag.onStopTracking();
                scaleDrawer.setBackground(WorkbenchUi.field(c, 11));
                d.setPreviewPeek(false, scaleDrawer);
                if (!shouldCommit) {
                    actions.cancelStylePreview();
                } else {
                    int pct = 60 + seekBar.getProgress();
                    actions.commitPrimaryScale(pct / 100f);
                }
                binding.sync(c, actions.currentStyle(), actions.isPhonePortrait(), actions.isPortraitScene(), actions.isFullscreen());
            }
        });

        binding.sync(c, initialStyle, supportsTopRail, actions.isPortraitScene(), fullscreen);

        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, -2);
        boxLp.topMargin = WorkbenchUi.dp(c, 8);
        parent.addView(box, boxLp);
        return binding;
    }

    private static TabButton buildTabButton(Context c, StageMenuPresentation.DirectTab tab) {
        LinearLayout container = new LinearLayout(c);
        container.setGravity(Gravity.CENTER);
        container.setMinimumHeight(WorkbenchUi.dp(c, 32));
        container.setPadding(WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 5));
        container.setFocusable(true);
        container.setContentDescription(tab.label + "调节");
        TextView title = WorkbenchUi.text(c, tab.label, 12.5f, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        container.addView(title);
        TextView pill = WorkbenchUi.text(c, "", 12, WorkbenchUi.MUTED);
        pill.setMaxLines(1);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = WorkbenchUi.dp(c, 5);
        container.addView(pill, pillLp);
        return new TabButton(tab, container, title, pill);
    }

    private static LinearLayout buildSliderDrawer(Context c) {
        LinearLayout drawer = WorkbenchUi.column(c);
        drawer.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 3));
        drawer.setBackground(WorkbenchUi.field(c, 11));
        return drawer;
    }

    private static TextView buildSliderValueView(Context c) {
        TextView value = WorkbenchUi.text(c, "", 12, WorkbenchUi.INK);
        value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        value.setFontFeatureSettings("tnum");
        value.setMaxLines(1);
        return value;
    }

    private static TextView buildResetPill(Context c, String label) {
        TextView reset = WorkbenchUi.text(c, label, 12, WorkbenchUi.INK);
        reset.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        reset.setPadding(WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 7), WorkbenchUi.dp(c, 2));
        reset.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 99));
        reset.setFocusable(true);
        reset.setContentDescription("恢复默认" + label);
        return reset;
    }

    private static LinearLayout buildSliderHeader(Context c, TextView title, TextView value, TextView reset) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-2, -2);
        valLp.leftMargin = WorkbenchUi.dp(c, 6);
        row.addView(value, valLp);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
        resetLp.leftMargin = WorkbenchUi.dp(c, 6);
        row.addView(reset, resetLp);
        return row;
    }

    private static SeekBar buildCompactSeekBar(Context c, String description) {
        SeekBar bar = new SeekBar(c);
        bar.setProgressTintList(ColorStateList.valueOf(WorkbenchUi.ACCENT));
        bar.setThumbTintList(ColorStateList.valueOf(0xffffffff));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x30ffffff));
        bar.setContentDescription(description);
        return bar;
    }

    private static <T> SegmentButton<T> buildInlineIconSegment(Context c, T value, WorkbenchIcon.Kind iconKind, String text) {
        LinearLayout box = new LinearLayout(c);
        box.setGravity(Gravity.CENTER);
        box.setMinimumHeight(WorkbenchUi.dp(c, 34));
        box.setPadding(WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 5));
        box.setFocusable(true);
        ImageView icon = WorkbenchUi.icon(c, iconKind, WorkbenchUi.MUTED);
        box.addView(icon, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 14)));
        TextView label = WorkbenchUi.text(c, text, 12f, WorkbenchUi.INK);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setMaxLines(1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = WorkbenchUi.dp(c, 5);
        box.addView(label, lp);
        return new SegmentButton<>(value, box, icon, label, iconKind);
    }

    private static Runnable actionStrip(WorkbenchDialog d, LinearLayout parent,
                                        List<StageMenuPresentation.Row> rows, boolean sliceCropped,
                                        boolean compact, boolean narrow, Actions actions) {
        Context c = d.getContext();
        LinearLayout strip = new LinearLayout(c);
        strip.setBaselineAligned(false);
        boolean stacked = rows.size() >= 4 || (narrow && rows.size() >= 3);
        List<Runnable> syncHooks = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            StageMenuPresentation.Row row = rows.get(i);
            boolean isEnlarge = row.command == StageMenuPresentation.Command.STAGE_ENLARGE;
            boolean activeSlice = row.command == StageMenuPresentation.Command.SLICE_WINDOW && sliceCropped;
            boolean active = activeSlice || (isEnlarge && row.checked);
            String label = activeSlice ? "调整裁切" : row.label;
            LinearLayout btn = stacked ? WorkbenchUi.column(c) : new LinearLayout(c);
            btn.setGravity(Gravity.CENTER);
            btn.setMinimumHeight(WorkbenchUi.dp(c, stacked ? 46 : (compact ? 38 : 40)));
            int paddingX = WorkbenchUi.dp(c, stacked || compact ? 4 : 8);
            int paddingY = WorkbenchUi.dp(c, stacked ? 6 : 7);
            btn.setPadding(paddingX, paddingY, paddingX, paddingY);
            btn.setBackground(WorkbenchUi.touchBorder(c,
                    active ? WorkbenchUi.STATUS_ON_BG : WorkbenchUi.TILE,
                    active ? 0x555ce0a0 : WorkbenchUi.LINE, 12));
            btn.setFocusable(true);
            btn.setContentDescription(label);
            int fg = active ? WorkbenchUi.SUCCESS : WorkbenchUi.INK;
            int iconDp = stacked ? 16 : 15;
            WorkbenchIcon.Kind iconKind = isEnlarge && row.checked
                    ? WorkbenchIcon.Kind.COLLAPSE : iconForCommand(row.command);
            ImageView iconView = WorkbenchUi.icon(c, iconKind, active ? WorkbenchUi.SUCCESS : WorkbenchUi.ACCENT);
            btn.addView(iconView, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, iconDp), WorkbenchUi.dp(c, iconDp)));
            TextView tv = WorkbenchUi.text(c, label, stacked ? 12f : 12.5f, fg);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            if (stacked) {
                tv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(-1, -2);
                tvLp.topMargin = WorkbenchUi.dp(c, 3);
                btn.addView(tv, tvLp);
            } else {
                LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(-2, -2);
                tvLp.leftMargin = WorkbenchUi.dp(c, 5);
                btn.addView(tv, tvLp);
            }
            Runnable handler = handlerFor(row.command, actions);
            Runnable bindEnlarge = isEnlarge ? () -> {
                StageMenuPresentation.Row latest = StageMenuPresentation.stageEnlargeRow(
                        actions.currentStyle(), actions.isFullscreen(), actions.isStageEnlarged());
                boolean latestActive = latest.checked;
                btn.setEnabled(latest.enabled);
                btn.setClickable(latest.enabled);
                btn.setAlpha(latest.enabled ? 1f : .45f);
                btn.setBackground(WorkbenchUi.touchBorder(c,
                        latestActive ? WorkbenchUi.STATUS_ON_BG : WorkbenchUi.TILE,
                        latestActive ? 0x555ce0a0 : WorkbenchUi.LINE, 12));
                iconView.setImageDrawable(new WorkbenchIcon(
                        latestActive ? WorkbenchIcon.Kind.COLLAPSE : WorkbenchIcon.Kind.ENLARGE,
                        latestActive ? WorkbenchUi.SUCCESS : WorkbenchUi.ACCENT));
                tv.setText(latest.label);
                tv.setTextColor(latestActive ? WorkbenchUi.SUCCESS : WorkbenchUi.INK);
                btn.setContentDescription(latest.contentDescription(latest.subtitle));
                btn.setOnClickListener(latest.enabled ? v -> d.runAfterDismiss(handler) : null);
            } : null;
            if (bindEnlarge != null) {
                bindEnlarge.run();
                syncHooks.add(bindEnlarge);
            } else {
                btn.setEnabled(row.enabled);
                btn.setClickable(row.enabled);
                btn.setAlpha(row.enabled ? 1f : .45f);
                btn.setOnClickListener(row.enabled ? v -> d.runAfterDismiss(handler) : null);
                if (row.isFloatingDock()) {
                    trackFloatingDock(d, btn, row.slotIndex, actions, latest -> {
                        tv.setText(latest.label);
                        btn.setContentDescription(latest.label);
                    });
                }
            }

            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            if (i > 0) cellLp.leftMargin = WorkbenchUi.dp(c, stacked ? (compact ? 5 : 6) : 7);
            strip.addView(btn, cellLp);
        }
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) stripLp.topMargin = WorkbenchUi.dp(c, compact ? 6 : 8);
        parent.addView(strip, stripLp);

        if (sliceCropped) {
            LinearLayout restoreBar = new LinearLayout(c);
            restoreBar.setTag(SLICE_RESTORE_TAG);
            restoreBar.setGravity(Gravity.CENTER);
            restoreBar.setMinimumHeight(WorkbenchUi.dp(c, 34));
            restoreBar.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 5));
            restoreBar.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.GROUP_CARD, WorkbenchUi.LINE, 11));
            restoreBar.setFocusable(true);
            restoreBar.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.COLLAPSE, WorkbenchUi.ACCENT),
                    new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 14)));
            TextView lbl = WorkbenchUi.text(c, "还原完整窗口", 12f, WorkbenchUi.INK);
            lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(-2, -2);
            lblLp.leftMargin = WorkbenchUi.dp(c, 6);
            restoreBar.addView(lbl, lblLp);
            restoreBar.setOnClickListener(v -> d.runAfterDismiss(actions::restoreSlice));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, -2);
            barLp.topMargin = WorkbenchUi.dp(c, 6);
            parent.addView(restoreBar, barLp);
        }
        return syncHooks.isEmpty() ? null : () -> {
            for (Runnable hook : syncHooks) hook.run();
        };
    }

    private static final class ExternalDpiView extends LinearLayout {
        final TextView valueView;
        final TextView resetView;
        final List<SegmentButton<Integer>> presetButtons = new ArrayList<>();
        final int[] presetValues;
        final TextView minusView;
        final TextView plusView;
        final SeekBar slider;
        final SliderDragController drag = new SliderDragController();
        boolean syncing;
        int currentDpi;
        int defaultDpi;
        boolean customActive;

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        ExternalDpiView(Context c, int initialDpi, int initialDefaultDpi, boolean initialCustom,
                        int[] initialPresets, Actions actions) {
            super(c);
            setOrientation(VERTICAL);
            setTag(EXTERNAL_DPI_TAG);
            setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 9));
            setBackground(WorkbenchUi.groupCard(c, 15));

            LinearLayout header = new LinearLayout(c);
            header.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = WorkbenchUi.text(c, "全局 DPI", 12.5f, WorkbenchUi.INK);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

            valueView = buildSliderValueView(c);
            valueView.setTextColor(WorkbenchUi.ACCENT);
            header.addView(valueView);

            resetView = buildResetPill(c, "默认");
            resetView.setContentDescription("恢复外屏默认 DPI");
            LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
            resetLp.leftMargin = WorkbenchUi.dp(c, 6);
            header.addView(resetView, resetLp);
            addView(header, new LinearLayout.LayoutParams(-1, -2));

            int count = initialPresets != null && initialPresets.length > 0 ? initialPresets.length : 5;
            presetValues = new int[count];
            LinearLayout presetRow = new LinearLayout(c);
            presetRow.setBaselineAligned(false);
            LinearLayout.LayoutParams presetRowLp = new LinearLayout.LayoutParams(-1, -2);
            presetRowLp.topMargin = WorkbenchUi.dp(c, 7);
            for (int i = 0; i < count; i++) {
                final int idx = i;
                int val = initialPresets != null && i < initialPresets.length ? initialPresets[i] : initialDpi;
                presetValues[i] = val;
                SegmentButton<Integer> btn = buildTextSegment(c, val, Integer.toString(val));
                btn.container.setMinimumHeight(WorkbenchUi.dp(c, 34));
                btn.container.setContentDescription("全局 DPI " + val);
                btn.container.setOnClickListener(v -> {
                    int target = presetValues[idx];
                    actions.setExternalDpi(target);
                    sync(target, defaultDpi, true, presetValues);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                if (i > 0) lp.leftMargin = WorkbenchUi.dp(c, 5);
                presetRow.addView(btn.container, lp);
                presetButtons.add(btn);
            }
            addView(presetRow, presetRowLp);

            LinearLayout drawer = buildSliderDrawer(c);
            LinearLayout.LayoutParams drawerLp = new LinearLayout.LayoutParams(-1, -2);
            drawerLp.topMargin = WorkbenchUi.dp(c, 7);

            LinearLayout sliderRow = new LinearLayout(c);
            sliderRow.setGravity(Gravity.CENTER_VERTICAL);
            minusView = stepButton(c, "−", "调小全局 DPI");
            plusView = stepButton(c, "+", "调大全局 DPI");
            slider = buildCompactSeekBar(c, "全局 DPI 调节");
            slider.setMax(ExternalDisplayPolicy.customDpiSliderMax());
            sliderRow.addView(minusView, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 32), WorkbenchUi.dp(c, 32)));
            LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 34), 1);
            seekLp.leftMargin = WorkbenchUi.dp(c, 6);
            seekLp.rightMargin = WorkbenchUi.dp(c, 6);
            sliderRow.addView(slider, seekLp);
            sliderRow.addView(plusView, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 32), WorkbenchUi.dp(c, 32)));
            drawer.addView(sliderRow, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout ends = new LinearLayout(c);
            ends.setPadding(WorkbenchUi.dp(c, 2), 0, WorkbenchUi.dp(c, 2), WorkbenchUi.dp(c, 2));
            ends.addView(WorkbenchUi.text(c, "字更小 · 容纳更多", 11.5f, WorkbenchUi.MUTED),
                    new LinearLayout.LayoutParams(0, -2, 1));
            ends.addView(WorkbenchUi.text(c, "字更大 · 更清晰", 11.5f, WorkbenchUi.MUTED));
            drawer.addView(ends, new LinearLayout.LayoutParams(-1, -2));
            addView(drawer, drawerLp);

            resetView.setOnClickListener(v -> {
                actions.resetExternalDpi();
                sync(defaultDpi, defaultDpi, false, presetValues);
            });
            minusView.setOnClickListener(v -> {
                int next = ExternalDisplayPolicy.stepCustomDpi(currentDpi, -ExternalDisplayPolicy.CUSTOM_DPI_STEP);
                if (next == currentDpi && customActive) return;
                actions.setExternalDpi(next);
                sync(next, defaultDpi, true, presetValues);
            });
            plusView.setOnClickListener(v -> {
                int next = ExternalDisplayPolicy.stepCustomDpi(currentDpi, ExternalDisplayPolicy.CUSTOM_DPI_STEP);
                if (next == currentDpi && customActive) return;
                actions.setExternalDpi(next);
                sync(next, defaultDpi, true, presetValues);
            });
            slider.setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) drag.onTouchDown();
                else if (action == MotionEvent.ACTION_CANCEL) drag.onTouchCancel();
                return false;
            });
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar seekBar) {
                    drag.onStartTracking();
                }

                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    SliderDragController.ProgressAction effect = drag.onProgressChanged(syncing, fromUser);
                    if (effect == SliderDragController.ProgressAction.IGNORE) return;
                    int dpi = ExternalDisplayPolicy.customDpiFromProgress(progress);
                    valueView.setText(dpi + " DPI");
                    if (effect == SliderDragController.ProgressAction.COMMIT) {
                        actions.setExternalDpi(dpi);
                        sync(dpi, defaultDpi, true, presetValues);
                    }
                }

                @Override public void onStopTrackingTouch(SeekBar seekBar) {
                    if (!drag.onStopTracking()) {
                        sync(currentDpi, defaultDpi, customActive, presetValues);
                        return;
                    }
                    int dpi = ExternalDisplayPolicy.customDpiFromProgress(seekBar.getProgress());
                    actions.setExternalDpi(dpi);
                    sync(dpi, defaultDpi, true, presetValues);
                }
            });

            sync(initialDpi, initialDefaultDpi, initialCustom, initialPresets);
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

        void cancelActiveDrag() {
            if (!drag.cancelActiveDrag()) return;
            sync(currentDpi, defaultDpi, customActive, presetValues);
        }

        void sync(int dpi, int defDpi, boolean custom, int[] presets) {
            Context c = getContext();
            currentDpi = dpi > 0 ? dpi : ExternalDisplayPolicy.MIN_CUSTOM_DPI;
            defaultDpi = defDpi > 0 ? defDpi : currentDpi;
            customActive = custom;
            if (presets != null && presets.length == presetValues.length) {
                for (int i = 0; i < presetValues.length; i++) {
                    presetValues[i] = presets[i];
                    SegmentButton<Integer> btn = presetButtons.get(i);
                    String text = Integer.toString(presets[i]);
                    if (!text.contentEquals(btn.label.getText())) btn.label.setText(text);
                    btn.container.setContentDescription("全局 DPI " + presets[i]);
                    btn.apply(c, presets[i] == currentDpi, true);
                }
            } else {
                for (int i = 0; i < presetButtons.size(); i++) {
                    presetButtons.get(i).apply(c, presetValues[i] == currentDpi, true);
                }
            }
            if (!drag.isDragging()) {
                valueView.setText(currentDpi + " DPI");
                resetView.setVisibility(customActive || currentDpi != defaultDpi ? View.VISIBLE : View.GONE);
                minusView.setEnabled(currentDpi > ExternalDisplayPolicy.MIN_CUSTOM_DPI);
                minusView.setAlpha(minusView.isEnabled() ? 1f : .40f);
                plusView.setEnabled(currentDpi < ExternalDisplayPolicy.MAX_CUSTOM_DPI);
                plusView.setAlpha(plusView.isEnabled() ? 1f : .40f);
                syncing = true;
                try {
                    slider.setProgress(ExternalDisplayPolicy.customDpiToProgress(currentDpi));
                } finally {
                    syncing = false;
                }
            }
        }
    }

    private static void externalDpiBlock(WorkbenchDialog dialog, LinearLayout parent, Actions actions) {
        Context c = dialog.getContext();
        ExternalDpiView view = new ExternalDpiView(c, actions.externalDpi(), actions.externalDefaultDpi(),
                actions.externalCustomDpiActive(), actions.externalDpiPresets(), actions);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) lp.topMargin = WorkbenchUi.dp(c, 8);
        parent.addView(view, lp);
    }

    private static void orientationRow(WorkbenchDialog dialog, LinearLayout parent, Actions actions) {
        Context c = parent.getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(WorkbenchUi.segmentedTrack(c, 13));
        int pad = WorkbenchUi.dp(c, 4);
        row.setPadding(pad, pad, pad, pad);
        TextView title = WorkbenchUi.text(c, "屏幕方向", 13, WorkbenchUi.MUTED_READABLE);
        title.setGravity(Gravity.CENTER);
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1.15f));
        for (ScreenOrientation option : ScreenOrientation.values()) {
            String label = switch (option) {
                case AUTO -> "自动";
                case LANDSCAPE -> "锁定横屏";
                case PORTRAIT -> "锁定竖屏";
            };
            boolean selected = option == actions.screenOrientation();
            Button button = WorkbenchUi.button(c, label, selected);
            button.setTextSize(13);
            button.setPadding(0, pad, 0, pad);
            button.setMinHeight(WorkbenchUi.dp(c, 40));
            button.setMinimumHeight(WorkbenchUi.dp(c, 40));
            button.setBackground(WorkbenchUi.touch(c, selected ? WorkbenchUi.ACCENT : 0, 10));
            button.setSelected(selected);
            button.setContentDescription("屏幕方向，" + label);
            button.setOnClickListener(v -> dialog.runAfterDismiss(() -> actions.setScreenOrientation(option)));
            row.addView(button, new LinearLayout.LayoutParams(0, -2, option == ScreenOrientation.AUTO ? .8f : 1.15f));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (parent.getChildCount() > 0) lp.topMargin = WorkbenchUi.dp(c, 8);
        parent.addView(row, lp);
    }

    private static void workspaceGridBlock(WorkbenchDialog d, LinearLayout parent,
                                           List<StageMenuPresentation.Row> rows,
                                           StageMenuPresentation.Row moreEntry,
                                           int shelfCount, boolean compact, Actions actions) {
        Context c = d.getContext();
        int topGap = parent.getChildCount() > 0 ? (compact ? 7 : 8) : 0;
        addTwoColumnGrid(d, parent, rows, actions, topGap, shelfCount, compact);

        // Dedicated full-width All Workspace Settings gateway (sleek single-row bar).
        LinearLayout moreBar = new LinearLayout(c);
        moreBar.setGravity(Gravity.CENTER_VERTICAL);
        moreBar.setMinimumHeight(WorkbenchUi.dp(c, compact ? 40 : 42));
        moreBar.setPadding(WorkbenchUi.dp(c, 11), WorkbenchUi.dp(c, 8), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 8));
        moreBar.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 13));
        moreBar.setFocusable(true);
        moreBar.setContentDescription(moreEntry.contentDescription(moreEntry.subtitle));

        moreBar.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.SLIDERS, WorkbenchUi.ACCENT),
                new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 17), WorkbenchUi.dp(c, 17)));

        TextView title = WorkbenchUi.text(c, moreEntry.label, 13.5f, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-2, -2);
        titleLp.leftMargin = WorkbenchUi.dp(c, 9);
        moreBar.addView(title, titleLp);

        if (moreEntry.subtitle != null && !moreEntry.subtitle.isEmpty()) {
            TextView sub = WorkbenchUi.text(c, moreEntry.subtitle, 12, WorkbenchUi.MUTED);
            sub.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            sub.setMaxLines(1);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(0, -2, 1);
            subLp.leftMargin = WorkbenchUi.dp(c, 8);
            subLp.rightMargin = WorkbenchUi.dp(c, 4);
            moreBar.addView(sub, subLp);
        } else {
            moreBar.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
        }

        moreBar.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.NEXT, WorkbenchUi.MUTED),
                new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 14), WorkbenchUi.dp(c, 14)));
        moreBar.setOnClickListener(v -> d.runAfterDismiss(actions::moreSettings));

        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(-1, -2);
        moreLp.topMargin = WorkbenchUi.dp(c, 7);
        parent.addView(moreBar, moreLp);
    }

    private static void addTwoColumnGrid(WorkbenchDialog d, LinearLayout parent, List<StageMenuPresentation.Row> rows,
                                         Actions actions, int topMarginDp, int shelfCount, boolean compact) {
        Context c = d.getContext();
        LinearLayout grid = WorkbenchUi.column(c);
        for (int i = 0; i < rows.size(); i += 2) {
            LinearLayout line = new LinearLayout(c);
            line.setBaselineAligned(false);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) lineLp.topMargin = WorkbenchUi.dp(c, 7);
            if (i + 1 == rows.size()) {
                line.addView(quickTile(d, rows.get(i), actions, shelfCount, compact), new LinearLayout.LayoutParams(-1, -2));
            } else {
                for (int col = 0; col < 2; col++) {
                    LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
                    if (col > 0) cellLp.leftMargin = WorkbenchUi.dp(c, 7);
                    line.addView(quickTile(d, rows.get(i + col), actions, shelfCount, compact), cellLp);
                }
            }
            grid.addView(line, lineLp);
        }
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(-1, -2);
        if (topMarginDp > 0) gridLp.topMargin = WorkbenchUi.dp(c, topMarginDp);
        parent.addView(grid, gridLp);
    }

    private static LinearLayout quickTile(WorkbenchDialog d, StageMenuPresentation.Row row,
                                          Actions actions, int shelfCount, boolean compact) {
        Context c = d.getContext();
        LinearLayout tile = new LinearLayout(c);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setMinimumHeight(WorkbenchUi.dp(c, 46));
        int vertical = WorkbenchUi.dp(c, compact ? 5 : 8);
        tile.setPadding(WorkbenchUi.dp(c, 11), vertical, WorkbenchUi.dp(c, 10), vertical);
        tile.setBackground(WorkbenchUi.touchBorder(c, WorkbenchUi.TILE, WorkbenchUi.LINE, 13));
        tile.setFocusable(true);
        tile.setContentDescription(row.contentDescription(row.subtitle));

        tile.addView(WorkbenchUi.icon(c, iconForCommand(row.command), WorkbenchUi.ACCENT),
                new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 17), WorkbenchUi.dp(c, 17)));

        LinearLayout words = WorkbenchUi.column(c);
        LinearLayout titleLine = new LinearLayout(c);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = WorkbenchUi.text(c, row.label, 13.5f, WorkbenchUi.INK);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        titleLine.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        if (row.command == StageMenuPresentation.Command.TRANSFER_SHELF && shelfCount > 0) {
            TextView count = WorkbenchUi.text(c, String.valueOf(shelfCount), 12, WorkbenchUi.INK);
            count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            count.setPadding(WorkbenchUi.dp(c, 5.5f), WorkbenchUi.dp(c, 1), WorkbenchUi.dp(c, 5.5f), WorkbenchUi.dp(c, 1));
            count.setBackground(WorkbenchUi.shape(c, 0x22ffffff, 99));
            LinearLayout.LayoutParams cntLp = new LinearLayout.LayoutParams(-2, -2);
            cntLp.leftMargin = WorkbenchUi.dp(c, 4);
            titleLine.addView(count, cntLp);
        }
        words.addView(titleLine, new LinearLayout.LayoutParams(-1, -2));

        if (row.subtitle != null && !row.subtitle.isEmpty()) {
            TextView sub = WorkbenchUi.text(c, row.subtitle, 12, WorkbenchUi.MUTED);
            sub.setMaxLines(1);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
            subLp.topMargin = WorkbenchUi.dp(c, 1);
            words.addView(sub, subLp);
        }
        LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(0, -2, 1);
        wordsLp.leftMargin = WorkbenchUi.dp(c, 9);
        tile.addView(words, wordsLp);

        Runnable handler = handlerFor(row.command, actions);
        tile.setOnClickListener(v -> d.runAfterDismiss(handler));
        return tile;
    }

    private static LinearLayout sectionHeader(Context c, String title, TextView trailing) {
        LinearLayout header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = WorkbenchUi.text(c, title, 12, WorkbenchUi.MUTED);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        if (trailing != null) header.addView(trailing);
        return header;
    }

    private static <T> SegmentButton<T> buildIconSegment(Context c, T value, WorkbenchIcon.Kind iconKind, String text) {
        LinearLayout box = WorkbenchUi.column(c);
        box.setGravity(Gravity.CENTER);
        box.setPadding(WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 6), WorkbenchUi.dp(c, 3), WorkbenchUi.dp(c, 6));
        box.setFocusable(true);
        ImageView icon = WorkbenchUi.icon(c, iconKind, WorkbenchUi.MUTED);
        box.addView(icon, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 16), WorkbenchUi.dp(c, 16)));
        TextView label = WorkbenchUi.text(c, text, 12, WorkbenchUi.INK);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = WorkbenchUi.dp(c, 3);
        box.addView(label, lp);
        return new SegmentButton<>(value, box, icon, label, iconKind);
    }

    private static <T> SegmentButton<T> buildTextSegment(Context c, T value, String text) {
        LinearLayout box = WorkbenchUi.column(c);
        box.setGravity(Gravity.CENTER);
        box.setMinimumHeight(WorkbenchUi.dp(c, 34));
        box.setPadding(WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 5), WorkbenchUi.dp(c, 4), WorkbenchUi.dp(c, 5));
        box.setFocusable(true);
        TextView label = WorkbenchUi.text(c, text, 12f, WorkbenchUi.INK);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        box.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return new SegmentButton<>(value, box, null, label, null);
    }

    private static WorkbenchIcon.Kind iconForRailPosition(StageMenuPresentation.RailPosition pos) {
        switch (pos) {
            case TOP: return WorkbenchIcon.Kind.RAIL_TOP;
            case BOTTOM: return WorkbenchIcon.Kind.RAIL_BOTTOM;
            case LEFT: return WorkbenchIcon.Kind.RAIL_LEFT;
            case RIGHT: return WorkbenchIcon.Kind.RAIL_RIGHT;
            case HIDDEN:
            default: return WorkbenchIcon.Kind.RAIL_HIDE;
        }
    }

    private static WorkbenchIcon.Kind iconForCommand(StageMenuPresentation.Command cmd) {
        switch (cmd) {
            case LAYOUT: return WorkbenchIcon.Kind.APPS;
            case SPLIT_CARD: return WorkbenchIcon.Kind.SPLIT;
            case SLICE_WINDOW: return WorkbenchIcon.Kind.CROP_CAPTURE;
            case STAGE_ENLARGE: return WorkbenchIcon.Kind.ENLARGE;
            case NEW_WINDOW: return WorkbenchIcon.Kind.PLUS;
            case PARALLEL_PAIR_AXIS:
            case SCENE_PRESETS: return WorkbenchIcon.Kind.LAYOUT_GRID;
            case TRANSFER_SHELF: return WorkbenchIcon.Kind.CLIPBOARD;
            case SPATIAL_SETTINGS: return WorkbenchIcon.Kind.SPATIAL_CANVAS;
            case DESKTOP_SETTINGS: return WorkbenchIcon.Kind.PC_DESKTOP;
            case HYPER_ARRANGE: return WorkbenchIcon.Kind.FREEFORM_WINDOWS;
            case OPEN_CANVAS_LAYOUT: return WorkbenchIcon.Kind.OPEN_CANVAS;
            case OPEN_CANVAS_OVERVIEW: return WorkbenchIcon.Kind.APPS;
            case FOCUS_WORKBENCH: return WorkbenchIcon.Kind.SIDEBAR;
            case REVEAL_DOCK:
            case HIDE_DOCK: return WorkbenchIcon.Kind.DOCK;
            case REPLACE_TILE: return WorkbenchIcon.Kind.SWITCH_MODE;
            case OPEN_ON_PHYSICAL: return WorkbenchIcon.Kind.PHYSICAL_SCREEN;
            case WORKSPACE_FULLSCREEN: return WorkbenchIcon.Kind.FULLSCREEN;
            case RAIL_ACTIVITY: return WorkbenchIcon.Kind.LIVE;
            case PIN_PARALLEL_MENUS: return WorkbenchIcon.Kind.MORE;
            case DOCK_VISIBLE: return WorkbenchIcon.Kind.DOCK_APPS;
            case APP_COMBINATIONS: return WorkbenchIcon.Kind.COLLECTION;
            case APPEARANCE: return WorkbenchIcon.Kind.APPEARANCE;
            case MORE_SETTINGS: return WorkbenchIcon.Kind.SLIDERS;
            case DOCK_SETTINGS: return WorkbenchIcon.Kind.DOCK;
            case KEEP_SCREEN_ON: return WorkbenchIcon.Kind.SCREEN_ON;
            case POWER_OVERLAY: return WorkbenchIcon.Kind.LIVE;
            case SHORTCUTS: return WorkbenchIcon.Kind.KEYBOARD;
            case EXTERNAL_DISPLAY: return WorkbenchIcon.Kind.DISPLAY;
            case CUSTOMIZE_MENU: return WorkbenchIcon.Kind.RENAME;
            default: return WorkbenchIcon.Kind.APPS;
        }
    }

    private static Runnable handlerFor(StageMenuPresentation.Command cmd, Actions actions) {
        switch (cmd) {
            case LAYOUT: return actions::freeform;
            case SPLIT_CARD: return actions::split;
            case SLICE_WINDOW: return actions::editSlice;
            case STAGE_ENLARGE: return actions::toggleStageEnlarge;
            case NEW_WINDOW: return actions::newWindow;
            case PARALLEL_PAIR_AXIS: return actions::pairAxis;
            case SPATIAL_SETTINGS: return actions::spatialSettings;
            case DESKTOP_SETTINGS: return actions::desktopSettings;
            case HYPER_ARRANGE: return actions::hyperArrange;
            case OPEN_CANVAS_OVERVIEW: return actions::openCanvasOverview;
            case OPEN_CANVAS_LAYOUT: return actions::openCanvasLayout;
            case FOCUS_WORKBENCH: return actions::focusWorkbench;
            // Dismissal hides floating controls, so apply the requested state instead of toggling it.
            case REVEAL_DOCK: return () -> actions.setFloatingDockVisible(true);
            case HIDE_DOCK: return () -> actions.setFloatingDockVisible(false);
            case REPLACE_TILE: return actions::replaceTile;
            case OPEN_ON_PHYSICAL: return actions::openOnPhysicalDisplay;
            case WORKSPACE_FULLSCREEN: return actions::fullscreen;
            case RAIL_ACTIVITY: return actions::railActivity;
            case PIN_PARALLEL_MENUS: return () -> actions.setParallelMenusPinned(!actions.parallelMenusPinned());
            case DOCK_VISIBLE: return actions::toggleDockVisible;
            case APP_COMBINATIONS: return actions::combinations;
            case SCENE_PRESETS: return actions::scenes;
            case TRANSFER_SHELF: return actions::transferShelf;
            case APPEARANCE: return actions::appearance;
            case MORE_SETTINGS: return actions::moreSettings;
            case DOCK_SETTINGS: return actions::dock;
            case KEEP_SCREEN_ON: return actions::keepScreenOn;
            case POWER_OVERLAY: return actions::powerOverlay;
            case SHORTCUTS: return actions::shortcuts;
            case EXTERNAL_DISPLAY: return actions::externalDisplay;
            case CUSTOMIZE_MENU: return actions::customizeMenu;
            default: return () -> {};
        }
    }

    private static void styleFooterButton(Button button, int fill, int stroke, int textColor, boolean compact) {
        Context c = button.getContext();
        int heightPx = WorkbenchUi.dp(c, compact ? 36 : 40);
        button.setTextColor(textColor);
        button.setTextSize(compact ? 13f : 13.5f);
        button.setMinHeight(heightPx);
        button.setMinimumHeight(heightPx);
        button.setBackground(WorkbenchUi.touchBorder(c, fill, stroke, heightPx / 2f));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
        // The footer is outside the scroller. Let enlarged labels grow beyond the normal minimum.
        button.setSingleLine(false);
        int vertical = WorkbenchUi.dp(c, 6);
        button.setPadding(button.getPaddingLeft(), vertical, button.getPaddingRight(), vertical);
        lp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
        button.setLayoutParams(lp);
    }
}
