package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Nostalgic Smartisan craft top rail for OneStep mode:
 * - Landscape: sleek single machined aluminum row (mode keycap | recessed app track | shelf/swap/settings/menu | L-corner anchor).
 * - Portrait: compact two-row rail (control keycaps over full-width recessed app track).
 * - Clean 22.5%-clipped app icons (no outer gray rings), vermilion active primary bar, live/paused dots,
 *   and automatic left/right mirroring so the iconic L-corner anchor stays above the active side column.
 */
@SuppressLint("ViewConstructor")
final class OneStepHeaderView extends FrameLayout {
    enum RunState { IDLE, PRIMARY, SIDE_LIVE, SIDE_PAUSED }

    static final class LaunchApp {
        final int instance;
        final String key;
        final String component;
        final String packageName;
        final String label;
        final int userId;
        final RunState runState;
        final Drawable icon;

        LaunchApp(int instance, String key, String component, String packageName, String label, int userId,
                RunState runState, Drawable icon) {
            this.instance = instance;
            this.key = key;
            this.component = component;
            this.packageName = packageName;
            this.label = label;
            this.userId = userId;
            this.runState = runState == null ? RunState.IDLE : runState;
            this.icon = icon;
        }
    }

    interface Listener {
        void onAppClick(LaunchApp app);
        void onAddApp();
        void onSwitchMode(View anchor);
        void onToggleSide();
        void onOpenSettings(View anchor);
        void onOpenMenu(View anchor);
        void onOpenShelf(View anchor);
        void onToggleExpand();
        void onVideoPin();
    }

    private final Listener listener;
    private final LinearLayout rootColumn;
    private final LinearLayout controlRow;
    private final LinearLayout modeKey;
    private final ImageView modeIcon;
    private final TextView modeLabel;
    private final ImageView modeChevron;
    private final LinearLayout shelfKey;
    private final View shelfDot;
    private final TextView shelfText;
    private final ImageButton swapBtn;
    private final TextView videoBtn;
    private final TextView videoDrop;
    private final ImageButton settingsBtn;
    private final ImageButton menuBtn;
    private final FrameLayout cornerKey;
    private final ImageView cornerArrow;
    private final View cornerLed;
    private final FrameLayout trackShell;
    private final HorizontalScrollView appScroll;
    private final LinearLayout appStrip;
    private final Rect dropRect = new Rect();
    private final Rect viewport = new Rect();

    private final Map<String, ImageView> boundIcons = new HashMap<>();
    private final Map<String, Drawable> loadedIcons = new HashMap<>();
    private final int chromeDescendantFocusability = getDescendantFocusability();
    private OneStepCraftUi.Theme theme = OneStepCraftUi.Theme.DEFAULT;
    private boolean chromeInteractive = true;
    private boolean compactMode = true;
    private boolean sideLeft;
    private int iconSizePx;
    private int shelfCount;
    private float openProgress = 1f;
    private List<LaunchApp> apps = Collections.emptyList();

    OneStepHeaderView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        this.iconSizePx = dp(28);
        setElevation(dp(8));
        setBackground(OneStepCraftUi.chromeBar(context, theme));

        rootColumn = new LinearLayout(context);
        rootColumn.setOrientation(LinearLayout.VERTICAL);
        rootColumn.setGravity(Gravity.CENTER_VERTICAL);
        addView(rootColumn, new LayoutParams(-1, -1));

        controlRow = new LinearLayout(context);
        controlRow.setOrientation(LinearLayout.HORIZONTAL);
        controlRow.setGravity(Gravity.CENTER_VERTICAL);

        // Mode switcher keycap: [icon label ▾]
        modeKey = new LinearLayout(context);
        modeKey.setOrientation(LinearLayout.HORIZONTAL);
        modeKey.setGravity(Gravity.CENTER_VERTICAL);
        modeKey.setBackground(OneStepCraftUi.keycap(context, 7, theme));
        modeKey.setPadding(dp(8), 0, dp(7), 0);
        modeKey.setFocusable(true);
        modeKey.setContentDescription(WorkspaceModeSpec.ONE_STEP_LABEL + "，点按切换工作台模式");
        modeKey.setTooltipText("切换工作台模式");
        modeIcon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.ONE_STEP, OneStepCraftUi.ink(theme));
        modeKey.addView(modeIcon, new LinearLayout.LayoutParams(dp(14), dp(14)));
        modeLabel = WorkbenchUi.text(context, WorkspaceModeSpec.ONE_STEP_LABEL, 12, OneStepCraftUi.ink(theme));
        modeLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(-2, -2);
        mlLp.setMarginStart(dp(5));
        modeKey.addView(modeLabel, mlLp);
        modeChevron = WorkbenchUi.icon(context, WorkbenchIcon.Kind.CHEVRON_DOWN, OneStepCraftUi.muted(theme));
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(dp(11), dp(11));
        chLp.setMarginStart(dp(2));
        modeKey.addView(modeChevron, chLp);
        modeKey.setOnClickListener(v -> {
            if (listener != null) listener.onSwitchMode(v);
        });

        // Transfer shelf keycap: [• 暂存 N]
        shelfKey = new LinearLayout(context);
        shelfKey.setOrientation(LinearLayout.HORIZONTAL);
        shelfKey.setGravity(Gravity.CENTER_VERTICAL);
        shelfKey.setBackground(OneStepCraftUi.keycap(context, 7, theme));
        shelfKey.setPadding(dp(8), 0, dp(8), 0);
        shelfKey.setFocusable(true);
        shelfKey.setContentDescription("跨窗暂存架");
        shelfKey.setTooltipText("跨窗暂存架");
        shelfDot = new View(context);
        shelfDot.setBackground(OneStepCraftUi.circleDot(OneStepCraftUi.VERMILION));
        shelfDot.setVisibility(GONE);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(dp(5.5f), dp(5.5f));
        sdLp.setMarginEnd(dp(5));
        shelfKey.addView(shelfDot, sdLp);
        shelfText = WorkbenchUi.text(context, "暂存", 11, OneStepCraftUi.ink(theme));
        shelfText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        shelfKey.addView(shelfText);
        shelfKey.setOnClickListener(v -> {
            if (listener != null) listener.onOpenShelf(v);
        });

        videoBtn = WorkbenchUi.text(context, "钉视频", 11, OneStepCraftUi.ink(theme));
        videoBtn.setGravity(Gravity.CENTER);
        videoBtn.setSingleLine();
        videoBtn.setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        videoBtn.setContentDescription("将主窗视频固定到顶部");
        videoBtn.setTooltipText("将主窗视频固定到顶部，也可把侧窗拖到顶栏");
        videoBtn.setBackground(OneStepCraftUi.keycap(context, 7, theme));
        videoBtn.setOnClickListener(v -> listener.onVideoPin());
        videoDrop = WorkbenchUi.text(context, "松手将视频固定到顶部", 15, 0xffffffff);
        videoDrop.setGravity(Gravity.CENTER);
        videoDrop.setBackgroundColor(0xf0188055);
        videoDrop.setVisibility(GONE);
        addView(videoDrop, new LayoutParams(-1, -1));

        swapBtn = keycapButton(context, WorkbenchIcon.Kind.SWAP_SIDE, "左右切换侧边活窗");
        swapBtn.setOnClickListener(v -> {
            if (listener != null) listener.onToggleSide();
        });

        settingsBtn = keycapButton(context, WorkbenchIcon.Kind.SLIDERS, WorkspaceModeSpec.ONE_STEP_LABEL + "精工布局设置");
        settingsBtn.setOnClickListener(v -> {
            if (listener != null) listener.onOpenSettings(v);
        });

        menuBtn = keycapButton(context, WorkbenchIcon.Kind.MENU, "工作台主菜单");
        menuBtn.setOnClickListener(v -> {
            if (listener != null) listener.onOpenMenu(v);
        });

        // Iconic Smartisan L-corner diagonal anchor keycap with vermilion corner LED
        cornerKey = new FrameLayout(context);
        cornerKey.setBackground(OneStepCraftUi.cornerKeycap(context, 7, theme));
        cornerKey.setFocusable(true);
        cornerKey.setContentDescription("收起" + WorkspaceModeSpec.ONE_STEP_LABEL + "，展开主窗口");
        cornerKey.setTooltipText("收起" + WorkspaceModeSpec.ONE_STEP_LABEL + "（斜滑可拉回）");
        cornerArrow = WorkbenchUi.icon(context, WorkbenchIcon.Kind.CORNER_EXPAND, OneStepCraftUi.ink(theme));
        cornerKey.addView(cornerArrow, new LayoutParams(dp(15), dp(15), Gravity.CENTER));
        cornerLed = new View(context);
        cornerLed.setBackground(OneStepCraftUi.circleDot(OneStepCraftUi.VERMILION));
        cornerKey.addView(cornerLed, new LayoutParams(dp(4.5f), dp(4.5f), Gravity.TOP | Gravity.END));
        cornerKey.setOnClickListener(v -> {
            if (listener != null) listener.onToggleExpand();
        });

        // Iconic Smartisan subtle micro-shadow on white copy over warm walnut / sage surfaces
        applyLabelShadow(modeLabel, theme);
        applyLabelShadow(shelfText, theme);

        // Clean translucent inlay app track (lets walnut grain / sage matte surface breathe through)
        trackShell = new FrameLayout(context);
        trackShell.setBackground(OneStepCraftUi.appTrack(context, 8, theme));
        trackShell.setPadding(dp(4), 0, dp(4), 0);

        appScroll = new HorizontalScrollView(context);
        appScroll.setHorizontalScrollBarEnabled(false);
        appScroll.setOverScrollMode(OVER_SCROLL_NEVER);
        appScroll.setHorizontalFadingEdgeEnabled(true);
        appScroll.setFadingEdgeLength(dp(16));

        appStrip = new LinearLayout(context);
        appStrip.setOrientation(LinearLayout.HORIZONTAL);
        appStrip.setGravity(Gravity.CENTER_VERTICAL);
        appStrip.setPadding(dp(2), 0, dp(2), 0);
        appScroll.addView(appStrip, new HorizontalScrollView.LayoutParams(-2, -1));
        trackShell.addView(appScroll, new LayoutParams(-1, -1));

        rebuildHierarchy(true, false);
    }

    void setTheme(OneStepCraftUi.Theme nextTheme) {
        OneStepCraftUi.Theme resolved = nextTheme == null ? OneStepCraftUi.Theme.DEFAULT : nextTheme;
        if (this.theme == resolved) return;
        this.theme = resolved;
        Context c = getContext();
        int ink = OneStepCraftUi.ink(resolved);
        int muted = OneStepCraftUi.muted(resolved);
        setBackground(OneStepCraftUi.chromeBar(c, resolved));
        modeKey.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        modeIcon.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.ONE_STEP, ink));
        modeLabel.setTextColor(ink);
        applyLabelShadow(modeLabel, resolved);
        modeChevron.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CHEVRON_DOWN, muted));
        shelfKey.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        shelfText.setTextColor(ink);
        applyLabelShadow(shelfText, resolved);
        videoBtn.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        videoBtn.setTextColor(ink);
        applyLabelShadow(videoBtn, resolved);
        swapBtn.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        swapBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.SWAP_SIDE, ink));
        settingsBtn.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        settingsBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.SLIDERS, ink));
        menuBtn.setBackground(OneStepCraftUi.keycap(c, 7, resolved));
        menuBtn.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.MENU, ink));
        cornerKey.setBackground(OneStepCraftUi.cornerKeycap(c, 7, resolved));
        cornerArrow.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CORNER_EXPAND, ink));
        trackShell.setBackground(OneStepCraftUi.appTrack(c, 8, resolved));
        rebuildAppStrip();
    }

    private void applyLabelShadow(TextView tv, OneStepCraftUi.Theme targetTheme) {
        int shadow = OneStepCraftUi.textShadowColor(targetTheme);
        if (shadow != 0) {
            tv.setShadowLayer(dp(1.5f), 0f, dp(0.75f), shadow);
        } else {
            tv.setShadowLayer(0f, 0f, 0f, 0);
        }
    }

    private ImageButton keycapButton(Context context, WorkbenchIcon.Kind kind, String desc) {
        ImageButton b = WorkbenchUi.iconButton(context, kind, desc);
        b.setImageDrawable(new WorkbenchIcon(kind, OneStepCraftUi.ink(theme)));
        b.setBackground(OneStepCraftUi.keycap(context, 7, theme));
        b.setPadding(dp(7), dp(7), dp(7), dp(7));
        return b;
    }

    private void rebuildHierarchy(boolean compact, boolean leftSide) {
        this.compactMode = compact;
        this.sideLeft = leftSide;
        rootColumn.removeAllViews();
        controlRow.removeAllViews();

        // Mirror corner arrow and LED to match the active side column.
        cornerArrow.setScaleX(leftSide ? -1f : 1f);
        LayoutParams ledLp = (LayoutParams) cornerLed.getLayoutParams();
        ledLp.gravity = Gravity.TOP | (leftSide ? Gravity.START : Gravity.END);
        int ledMargin = dp(4);
        ledLp.setMargins(ledMargin, ledMargin, ledMargin, 0);
        cornerLed.setLayoutParams(ledLp);

        int keyH = dp(compact ? 32 : 28);
        int keyW = dp(compact ? 32 : 30);
        int gap = dp(5);

        if (compact) {
            rootColumn.setPadding(dp(6), dp(4), dp(6), dp(4));
            controlRow.setPadding(0, 0, 0, 0);
            if (leftSide) {
                addControl(cornerKey, dp(34), keyH, 0);
                addControl(menuBtn, keyW, keyH, gap);
                addControl(settingsBtn, keyW, keyH, gap);
                addControl(swapBtn, keyW, keyH, gap);
                addControl(shelfKey, -2, keyH, gap);
                addControl(videoBtn, dp(46), keyH, gap);
                LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
                trackLp.setMarginStart(gap);
                trackLp.setMarginEnd(gap);
                controlRow.addView(trackShell, trackLp);
                addControl(modeKey, -2, keyH, 0);
            } else {
                addControl(modeKey, -2, keyH, 0);
                LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
                trackLp.setMarginStart(gap);
                trackLp.setMarginEnd(gap);
                controlRow.addView(trackShell, trackLp);
                addControl(videoBtn, dp(46), keyH, 0);
                addControl(shelfKey, -2, keyH, gap);
                addControl(swapBtn, keyW, keyH, gap);
                addControl(settingsBtn, keyW, keyH, gap);
                addControl(menuBtn, keyW, keyH, gap);
                addControl(cornerKey, dp(34), keyH, gap);
            }
            rootColumn.addView(controlRow, new LinearLayout.LayoutParams(-1, -1));
        } else {
            rootColumn.setPadding(dp(6), dp(3), dp(6), dp(4));
            controlRow.setPadding(0, 0, 0, 0);
            View spacer = new View(getContext());
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
            if (leftSide) {
                addControl(cornerKey, dp(32), keyH, 0);
                addControl(menuBtn, keyW, keyH, gap);
                addControl(settingsBtn, keyW, keyH, gap);
                addControl(swapBtn, keyW, keyH, gap);
                addControl(shelfKey, -2, keyH, gap);
                addControl(videoBtn, dp(46), keyH, gap);
                controlRow.addView(spacer, spLp);
                addControl(modeKey, -2, keyH, 0);
            } else {
                addControl(modeKey, -2, keyH, 0);
                controlRow.addView(spacer, spLp);
                addControl(videoBtn, dp(46), keyH, 0);
                addControl(shelfKey, -2, keyH, gap);
                addControl(swapBtn, keyW, keyH, gap);
                addControl(settingsBtn, keyW, keyH, gap);
                addControl(menuBtn, keyW, keyH, gap);
                addControl(cornerKey, dp(32), keyH, gap);
            }
            rootColumn.addView(controlRow, new LinearLayout.LayoutParams(-1, dp(32)));
            LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(-1, 0, 1f);
            trackLp.topMargin = dp(4);
            rootColumn.addView(trackShell, trackLp);
        }
        updateShelfBadge();
    }

    private void addControl(View view, int w, int h, int marginStart) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMarginStart(marginStart);
        controlRow.addView(view, lp);
    }

    void showVideoDrop(boolean show) {
        videoDrop.setVisibility(show ? VISIBLE : GONE);
    }

    void showVideoButton(boolean show) {
        videoBtn.setVisibility(show ? VISIBLE : GONE);
    }

    View menuAnchor() {
        return menuBtn;
    }

    View settingsAnchor() {
        return settingsBtn;
    }

    void setShelfCount(int count) {
        int clamped = Math.max(0, count);
        if (this.shelfCount == clamped) return;
        this.shelfCount = clamped;
        updateShelfBadge();
    }

    private void updateShelfBadge() {
        boolean hasItems = shelfCount > 0;
        shelfDot.setVisibility(hasItems ? VISIBLE : GONE);
        shelfText.setText(hasItems ? ("暂存 " + shelfCount) : "暂存");
        shelfKey.setContentDescription(hasItems ? ("跨窗暂存架，" + shelfCount + " 项素材") : "跨窗暂存架");
    }

    void setChromeInteractive(boolean value) {
        if (chromeInteractive == value) return;
        chromeInteractive = value;
        if (!value) clearFocus();
        setDescendantFocusability(value ? chromeDescendantFocusability : FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(value ? IMPORTANT_FOR_ACCESSIBILITY_AUTO : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return chromeInteractive && openProgress > 0.2f && super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return chromeInteractive && openProgress > 0.2f && super.dispatchGenericMotionEvent(event);
    }

    boolean hitsChrome(float x, float y) {
        return getVisibility() == VISIBLE && openProgress > 0.2f
                && x >= getLeft() && x <= getRight() && y >= getTop() && y <= getBottom();
    }

    // The header is a direct scene child. Map the real, scrolled child boxes, including
    // the mirrored single-row and stacked two-row layouts, without querying screen coordinates.
    float transferHeaderBottom(RectF shelf) {
        if (!chromeInteractive || getVisibility() != VISIBLE || openProgress <= 0.25f
                || getWidth() == 0 || getHeight() == 0) return 0f;
        shelfKey.getDrawingRect(dropRect);
        offsetDescendantRectToMyCoords(shelfKey, dropRect);
        shelf.set(dropRect);
        shelf.offset(getX(), getY());
        return getY() + getHeight();
    }

    LaunchApp transferAppAt(float sceneX, float sceneY, RectF bounds) {
        float x = sceneX - getX(), y = sceneY - getY();
        appScroll.getDrawingRect(viewport);
        offsetDescendantRectToMyCoords(appScroll, viewport);
        if (x < viewport.left || x >= viewport.right || y < viewport.top || y >= viewport.bottom) return null;
        appStrip.getDrawingRect(dropRect);
        offsetDescendantRectToMyCoords(appStrip, dropRect);
        int stripLeft = dropRect.left, stripTop = dropRect.top;
        for (int i = 0; i < appStrip.getChildCount(); i++) {
            View box = appStrip.getChildAt(i);
            if (!(box.getTag() instanceof LaunchApp)) continue;
            box.getHitRect(dropRect);
            dropRect.offset(stripLeft, stripTop);
            if (!dropRect.intersect(viewport) || x < dropRect.left || x >= dropRect.right
                    || y < dropRect.top || y >= dropRect.bottom) continue;
            bounds.set(dropRect);
            bounds.offset(getX(), getY());
            return (LaunchApp) box.getTag();
        }
        return null;
    }

    void applyLayout(OneStepLayout layout) {
        if (layout == null) return;
        if (getPaddingTop() != layout.headerInset()) setPadding(getPaddingLeft(), layout.headerInset(), getPaddingRight(), 0);
        StageLayout.Bounds b = layout.headerBounds();
        LayoutParams lp = (LayoutParams) getLayoutParams();
        int left = Math.round(b.left);
        int top = Math.round(b.top);
        int width = Math.max(1, Math.round(b.width()));
        int height = Math.max(1, Math.round(b.height()));
        if (lp.leftMargin != left || lp.topMargin != top || lp.width != width || lp.height != height) {
            lp.leftMargin = left;
            lp.topMargin = top;
            lp.width = width;
            lp.height = height;
            setLayoutParams(lp);
        }

        boolean nextCompact = layout.compactHeader();
        boolean nextSideLeft = layout.sideLeft();
        int nextIcon = layout.launcherIconSizePx();
        if (compactMode != nextCompact || sideLeft != nextSideLeft) {
            rebuildHierarchy(nextCompact, nextSideLeft);
        }
        if (iconSizePx != nextIcon) {
            iconSizePx = nextIcon;
            rebuildAppStrip();
        }
        applyOpenProgress(layout, openProgress);
    }

    void applyOpenProgress(OneStepLayout layout, float progress) {
        this.openProgress = Math.max(0f, Math.min(1f, progress));
        if (layout == null) return;
        setTranslationY(-(1f - openProgress) * layout.headerBounds().height());
        setAlpha(openProgress);
    }

    void bindApps(List<LaunchApp> apps) {
        this.apps = apps == null ? Collections.emptyList() : apps;
        Map<String, Drawable> retained = new HashMap<>(this.apps.size());
        for (LaunchApp app : this.apps) {
            if (app.icon != null) {
                retained.put(app.key, app.icon);
            } else {
                Drawable cached = loadedIcons.get(app.key);
                if (cached != null) retained.put(app.key, cached);
            }
        }
        loadedIcons.clear();
        loadedIcons.putAll(retained);
        rebuildAppStrip();
    }

    void updateAppIcon(String key, Drawable icon) {
        if (key == null || icon == null) return;
        loadedIcons.put(key, icon);
        ImageView iv = boundIcons.get(key);
        if (iv != null) StageDock.bindIcon(iv, icon);
    }

    private void rebuildAppStrip() {
        appStrip.removeAllViews();
        boundIcons.clear();
        Context c = getContext();
        int slotW = iconSizePx + dp(7);
        int margin = dp(4);
        boolean hadRunning = false;
        boolean dividerAdded = false;

        for (int i = 0; i < apps.size(); i++) {
            LaunchApp app = apps.get(i);
            boolean running = app.runState != RunState.IDLE;
            boolean justAddedDivider = false;
            if (running) {
                hadRunning = true;
            } else if (hadRunning && !dividerAdded) {
                dividerAdded = true;
                justAddedDivider = true;
                View divider = new View(c);
                divider.setBackgroundColor(OneStepCraftUi.dividerColor(theme));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(16));
                dlp.setMarginStart(dp(6));
                dlp.setMarginEnd(dp(6));
                appStrip.addView(divider, dlp);
            }

            FrameLayout box = new FrameLayout(c);
            box.setTag(app);
            box.setContentDescription(describeApp(app));
            box.setTooltipText(app.label);
            if (app.runState == RunState.PRIMARY) {
                box.setBackground(OneStepCraftUi.primaryAppPad(c, 7, theme));
            } else {
                box.setBackground(WorkbenchUi.touch(c, 0, 7));
            }

            ImageView iv = new ImageView(c);
            OneStepCraftUi.applyIconClip(iv);
            Drawable iconDrawable = app.icon != null ? app.icon : loadedIcons.get(app.key);
            if (iconDrawable != null) {
                StageDock.bindIcon(iv, iconDrawable);
            } else {
                iv.setBackground(WorkbenchUi.shape(c, 0x1EFFFFFF, 6));
            }
            int iconDrawPx = iconSizePx - dp(3);
            LayoutParams ivLp = new LayoutParams(iconDrawPx, iconDrawPx,
                    Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            ivLp.topMargin = dp(3);
            box.addView(iv, ivLp);
            boundIcons.put(app.key, iv);

            if (app.runState == RunState.PRIMARY) {
                View bar = new View(c);
                bar.setBackground(OneStepCraftUi.indicatorPill(c, OneStepCraftUi.VERMILION, 2));
                LayoutParams blp = new LayoutParams(dp(12), Math.max(2, dp(2)),
                        Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
                blp.bottomMargin = dp(2.5f);
                box.addView(bar, blp);
            } else if (app.runState == RunState.SIDE_LIVE || app.runState == RunState.SIDE_PAUSED) {
                View dot = new View(c);
                int dotColor = app.runState == RunState.SIDE_LIVE ? OneStepCraftUi.LIVE_GREEN : 0x66E6E8EC;
                dot.setBackground(OneStepCraftUi.circleDot(dotColor));
                int dSize = Math.max(3, dp(3.5f));
                LayoutParams dlp = new LayoutParams(dSize, dSize, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
                dlp.bottomMargin = dp(2f);
                box.addView(dot, dlp);
            }

            box.setOnClickListener(v -> {
                if (listener != null) listener.onAppClick(app);
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(slotW, -1);
            if (i > 0 && !justAddedDivider) lp.setMarginStart(margin);
            appStrip.addView(box, lp);
        }

        // Trailing tactile "+" keycap button to open the full searchable app picker.
        FrameLayout addBtn = new FrameLayout(c);
        addBtn.setContentDescription("选择更多应用");
        addBtn.setTooltipText("选择更多应用");
        addBtn.setBackground(OneStepCraftUi.addSlotButton(c, 6.5f, theme));
        ImageView plus = WorkbenchUi.icon(c, WorkbenchIcon.Kind.PLUS, OneStepCraftUi.ink(theme));
        addBtn.addView(plus, new LayoutParams(dp(14), dp(14), Gravity.CENTER));
        addBtn.setOnClickListener(v -> {
            if (listener != null) listener.onAddApp();
        });
        int addSize = iconSizePx - dp(2);
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(addSize, addSize);
        if (!apps.isEmpty()) addLp.setMarginStart(dp(6));
        appStrip.addView(addBtn, addLp);
    }

    private static String describeApp(LaunchApp app) {
        switch (app.runState) {
            case PRIMARY: return app.label + "，当前主窗口";
            case SIDE_LIVE: return app.label + "，侧边运行中，点按切为主窗";
            case SIDE_PAUSED: return app.label + "，侧边已暂停，点按唤醒";
            case IDLE:
            default: return app.label + "，点按打开";
        }
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
