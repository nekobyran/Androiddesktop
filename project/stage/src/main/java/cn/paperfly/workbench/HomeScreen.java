package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceDefinition;
import cn.paperfly.workbench.model.WorkspaceLibrary;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Responsive home presentation for phones, foldables and tablets. Actions are delegated; no persistence or live-window operations. */
@SuppressLint("ViewConstructor")
final class HomeScreen extends ScrollView implements AutoCloseable {
    static final int PAPER = 0xfff4f5f7, INK = 0xff14171c, MUTED = 0xff5d6573, GRAPHITE = 0xff252930, SOFT = 0xfff4f6f9;
    private static final int PAPER_DARK = 0xff0e1116, INK_DARK = 0xfff3f5f8, MUTED_DARK = 0xff98a2b3;
    private static final int HERO_MINT_GLOW = 0x1e8ce2bf, HERO_MINT_TEXT = 0xffbcefd9;

    private View updateDot;
    private boolean hasUpdate;
    void updateBadge(boolean available){
        hasUpdate=available;
        if(updateDot!=null)updateDot.setVisibility(available?View.VISIBLE:View.GONE);
    }

    interface Actions {
        void resume();
        void stayHome();
        void recent();
        void open(String id);
        void create();
        void manage();
        void activate();
        void help();
        void retry();
    }

    /** Centered button container so leading/trailing glyphs stay tight next to the label and never clip under long text. */
    private static final class ActionButton extends LinearLayout {
        private final TextView label;
        private final ImageView leading;
        private final ImageView trailing;

        ActionButton(Context c, String text, float sp, int ink, WorkbenchIcon.Kind leadingKind,
                     WorkbenchIcon.Kind trailingKind, int iconDp) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER);
            setClickable(true);
            setFocusable(true);
            int iconPx = WorkbenchUi.dp(c, iconDp);
            int gapPx = WorkbenchUi.dp(c, 6);
            if (leadingKind != null) {
                leading = WorkbenchUi.icon(c, leadingKind, ink);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(iconPx, iconPx);
                lp.setMarginEnd(gapPx);
                addView(leading, lp);
            } else {
                leading = null;
            }
            label = new TextView(c);
            label.setText(text);
            label.setTextSize(sp);
            label.setTextColor(ink);
            label.setIncludeFontPadding(false);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(label, new LinearLayout.LayoutParams(-2, -2));
            if (trailingKind != null) {
                trailing = WorkbenchUi.icon(c, trailingKind, ink);
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(iconPx, iconPx);
                tp.setMarginStart(gapPx);
                addView(trailing, tp);
            } else {
                trailing = null;
            }
            setContentDescription(text);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int mode = MeasureSpec.getMode(widthMeasureSpec);
            int maxLabelWidth = Integer.MAX_VALUE;
            if (mode == MeasureSpec.EXACTLY || mode == MeasureSpec.AT_MOST) {
                int activeReserve = 0;
                if (leading != null && leading.getVisibility() == VISIBLE) {
                    activeReserve += leading.getLayoutParams().width + ((MarginLayoutParams) leading.getLayoutParams()).getMarginEnd();
                }
                if (trailing != null && trailing.getVisibility() == VISIBLE) {
                    activeReserve += trailing.getLayoutParams().width + ((MarginLayoutParams) trailing.getLayoutParams()).getMarginStart();
                }
                maxLabelWidth = Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight()
                        - Math.max(activeReserve, 0));
            }
            if (label.getMaxWidth() != maxLabelWidth) label.setMaxWidth(maxLabelWidth);
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        void setLabel(int resId) {
            label.setText(resId);
            setContentDescription(label.getText());
        }

        void setTrailingVisible(boolean visible) {
            if (trailing != null) trailing.setVisibility(visible ? VISIBLE : GONE);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }
    }

    private final Actions actions;
    private final LinearLayout center, box;
    private final HomeAppAssets assetLoader;
    private Map<String, HomeAppAssets.Entry> assets = Collections.emptyMap();
    private WorkspaceLibrary library;
    private boolean authorized, loaded, launching, recentLoading, pendingEntry, closed;
    private String error;
    private HomePresentation presentation = HomePresentation.create(false, false, false, false, false, false, null);
    private TextView status;
    private View statusHitTarget;
    private ActionButton resume, recent;
    private final List<View> configurationActions = new ArrayList<>(), openActions = new ArrayList<>();
    private final Map<String, View> focusTargets = new HashMap<>();
    private HomeLayout lastLayout;
    private int lastNightMode = -1;
    private final Runnable pendingRender = () -> {
        if (!closed) render();
    };

    HomeScreen(Context c, Actions actions) {
        super(c);
        this.actions = actions;
        assetLoader = new HomeAppAssets(c);
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        setBackgroundColor(paper());
        center = column();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        addView(center);
        box = column();
        center.addView(box, new LinearLayout.LayoutParams(-1, -2));
        render();
    }

    static boolean isDark(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static int paperColor(Context c) {
        return isDark(c) ? PAPER_DARK : PAPER;
    }

    static int inkColor(Context c) {
        return isDark(c) ? INK_DARK : INK;
    }

    static int mutedColor(Context c) {
        return isDark(c) ? MUTED_DARK : MUTED;
    }

    private boolean dark() {
        return isDark(getContext());
    }

    private int paper() {
        return paperColor(getContext());
    }

    private int ink() {
        return inkColor(getContext());
    }

    private int muted() {
        return mutedColor(getContext());
    }

    private int cardBg() {
        return dark() ? 0xff181c23 : 0xffffffff;
    }

    private int cardBorder() {
        return dark() ? 0x1effffff : 0x1214171c;
    }

    private int subtleSurface() {
        return dark() ? 0x16ffffff : 0xffe9ecf1;
    }

    private int accentInk() {
        return dark() ? 0xfff2f4f7 : 0xff1c2128;
    }

    void library(WorkspaceLibrary value) {
        library = value;
        error = null;
        render();
        assetLoader.load(value, result -> {
            assets = result;
            render();
        });
    }

    void error(String message) {
        error = message;
        render();
    }

    void state(boolean authorized, boolean loaded, boolean launching, boolean recentLoading, boolean pendingEntry) {
        boolean noticeChanged = this.pendingEntry != pendingEntry;
        this.pendingEntry = pendingEntry;
        this.authorized = authorized;
        this.loaded = loaded;
        this.launching = launching;
        this.recentLoading = recentLoading;
        HomePresentation next = currentPresentation();
        if (noticeChanged || presentation.primary != next.primary || presentation.showWorkspace != next.showWorkspace) {
            render(next);
        } else {
            presentation = next;
            bindState();
        }
    }

    void configurationChanged() {
        int nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        HomeLayout next = measureCurrentLayout(getWidth(), getHeight());
        if (nightMode != lastNightMode || !next.equals(lastLayout)) {
            scheduleRender();
        } else {
            requestLayout();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        HomeLayout next = measureCurrentLayout(w, h);
        if (!next.equals(lastLayout)) {
            scheduleRender();
        }
    }

    private void scheduleRender() {
        removeCallbacks(pendingRender);
        post(pendingRender);
    }

    private HomeLayout measureCurrentLayout(int viewWidth, int viewHeight) {
        int width = viewWidth > 0 ? viewWidth : getResources().getDisplayMetrics().widthPixels;
        int height = viewHeight > 0 ? viewHeight : getResources().getDisplayMetrics().heightPixels;
        Configuration config = getResources().getConfiguration();
        float fontScale = config.fontScale > 0f ? config.fontScale : 1f;
        return HomeLayout.measure(width, height, getResources().getDisplayMetrics().density, fontScale);
    }

    private String captureFocusedKey() {
        View focused = findFocus();
        if (focused == null) return null;
        for (Map.Entry<String, View> entry : focusTargets.entrySet()) {
            if (entry.getValue() == focused) return entry.getKey();
        }
        return null;
    }

    private void registerFocusTarget(String key, View view) {
        focusTargets.put(key, view);
    }

    private void render() {
        render(currentPresentation());
    }

    private void render(HomePresentation next) {
        presentation = next;
        removeCallbacks(pendingRender);
        int scroll = getScrollY();
        String focusedKey = captureFocusedKey();
        lastNightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        box.removeAllViews();
        configurationActions.clear();
        openActions.clear();
        focusTargets.clear();
        setBackgroundColor(paper());

        HomeLayout layout = measureCurrentLayout(getWidth(), getHeight());
        lastLayout = layout;

        box.getLayoutParams().width = layout.panelWidthPx;
        box.setPadding(
                dp(layout.horizontalPaddingDp),
                dp(layout.topPaddingDp),
                dp(layout.horizontalPaddingDp),
                dp(layout.bottomPaddingDp)
        );

        header(layout);
        View hero = hero(layout);
        LinearLayout.LayoutParams heroParams = new LinearLayout.LayoutParams(-1, -2);
        heroParams.topMargin = dp(layout.sizeClass == HomeLayout.SizeClass.COMPACT ? 14 : 20);
        box.addView(hero, heroParams);

        if (!(error != null && library == null)) {
            sectionHeading(layout);
            if (library == null) {
                add(box, text(R.string.home_loading, 14, muted(), false), 16);
            } else if (library.saved.isEmpty()) {
                add(box, emptySets(layout), 14);
            } else {
                savedSets(layout);
            }
        }

        bindState();
        box.requestLayout();
        post(() -> {
            if (closed) return;
            scrollTo(0, scroll);
            if (focusedKey != null) {
                View target = focusTargets.get(focusedKey);
                if (target != null && target.getVisibility() == VISIBLE && target.isEnabled()) {
                    target.requestFocus();
                }
            }
        });
    }

    private void header(HomeLayout layout) {
        LinearLayout header = row();
        header.setMinimumHeight(dp(48));

        if (layout.brandIconDp > 0) {
            ImageView mark = new ImageView(getContext());
            mark.setImageResource(R.drawable.ic_workbench);
            mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            header.addView(mark, new LinearLayout.LayoutParams(dp(layout.brandIconDp), dp(layout.brandIconDp)));
        }

        LinearLayout words = column();
        TextView name = text(R.string.home_name, layout.brandTitleSp, ink(), true);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        if (layout.showTagline) {
            TextView tagline = text(R.string.home_tagline, HomeLayout.TAGLINE_SP, muted(), false);
            tagline.setMaxLines(1);
            tagline.setEllipsize(TextUtils.TruncateAt.END);
            add(words, tagline, 3);
        }
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(0, -2, 1f);
        if (layout.brandIconDp > 0) wl.setMarginStart(dp(layout.sizeClass == HomeLayout.SizeClass.COMPACT ? 10 : 12));
        wl.setMarginEnd(dp(8));
        header.addView(words, wl);

        FrameLayout statusContainer = new FrameLayout(getContext());
        statusContainer.setMinimumHeight(dp(48));
        statusContainer.setFocusable(true);
        statusContainer.setOnClickListener(v -> actions.activate());
        status = text("", 12, ink(), true);
        status.setGravity(Gravity.CENTER);
        status.setSingleLine(true);
        status.setMinHeight(dp(32));
        int statusPadding = dp(layout.brandIconDp == 0 ? 6 : 11);
        status.setPadding(statusPadding, dp(6), statusPadding, dp(6));
        status.setDuplicateParentStateEnabled(true);
        statusContainer.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL));
        statusHitTarget = statusContainer;
        registerFocusTarget("status", statusContainer);
        LinearLayout statusParent = layout.stackHeaderStatus ? words : header;
        statusParent.addView(statusContainer, new LinearLayout.LayoutParams(-2, -2));

        ImageButton help = new ImageButton(getContext());
        help.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.MORE, ink()));
        help.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int helpPad = dp(14);
        help.setPadding(helpPad, helpPad, helpPad, helpPad);
        help.setBackground(insetCardTouch(cardBg(), cardBorder(), 14, 4, 4));
        help.setContentDescription(s(R.string.home_help));
        help.setTooltipText(s(R.string.home_help));
        help.setOnClickListener(v -> actions.help());
        registerFocusTarget("help", help);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(48), dp(48));
        hp.setMarginStart(dp(4));
        FrameLayout helpBox=new FrameLayout(getContext());
        helpBox.addView(help,new FrameLayout.LayoutParams(-1,-1));
        updateDot=new View(getContext());
        updateDot.setBackground(WorkbenchUi.shape(getContext(),0xffe14a47,5));
        FrameLayout.LayoutParams dot=new FrameLayout.LayoutParams(dp(9),dp(9),Gravity.END|Gravity.TOP);
        dot.setMarginEnd(dp(6));dot.topMargin=dp(6);
        helpBox.addView(updateDot,dot);
        updateBadge(hasUpdate);
        header.addView(helpBox, hp);

        box.addView(header);
    }

    private View hero(HomeLayout layout) {
        boolean compact = layout.sizeClass == HomeLayout.SizeClass.COMPACT;
        LinearLayout hero = column();
        int pad = dp(layout.heroPaddingDp);
        hero.setPadding(pad, pad, pad, pad);
        hero.setBackground(heroSurface(layout.heroCornerRadiusDp));
        hero.setElevation(dp(dark() ? 2 : 5));

        WorkspaceDefinition current = library == null ? null : library.current;
        boolean empty = current != null && current.cards.isEmpty();
        boolean connect = presentation.connecting() && error == null;
        boolean showPreview = layout.showWorkspacePreview && presentation.showWorkspace;

        LinearLayout content = showPreview ? row() : column();
        if (showPreview) content.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout words = column();

        // Top metadata row: status label on left, compact app count badge on right
        LinearLayout meta = row();
        TextView eyebrow = text(connect || empty || error != null ? R.string.home_workspace : R.string.home_last,
                12, 0xff9aa5b5, true);
        eyebrow.setMaxLines(1);
        eyebrow.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(eyebrow, new LinearLayout.LayoutParams(0, -2, 1f));
        if (presentation.showWorkspace && current != null && !empty) {
            TextView countPill = text(countLabel(current), 11, HERO_MINT_TEXT, true);
            countPill.setMaxLines(1);
            countPill.setEllipsize(TextUtils.TruncateAt.END);
            countPill.setPadding(dp(9), dp(3), dp(9), dp(3));
            GradientDrawable pillBg = shape(0x188ce2bf, 99);
            pillBg.setStroke(Math.max(1, dp(0.75f)), 0x308ce2bf);
            countPill.setBackground(pillBg);
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
            pillLp.setMarginStart(dp(8));
            meta.addView(countPill, pillLp);
        }
        words.addView(meta);

        boolean waiting = pendingEntry && error == null;
        int titleRes = waiting ? R.string.home_pending_entry
                : connect ? R.string.home_connect_title
                : error != null ? R.string.home_error_title
                : empty ? R.string.home_empty_title
                : R.string.home_continue_title;
        TextView title = text(titleRes, layout.heroTitleSp, 0xfff5f7fa, true);
        if (waiting) {
            title.setTextSize(18);
            title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        } else title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        add(words, title, compact ? 8 : 10);

        String detail = waiting ? s(R.string.home_pending_connection_help)
                : connect ? s(R.string.home_activation_detail)
                : error != null ? error
                : current == null ? s(R.string.home_loading)
                : empty ? s(R.string.home_empty_detail)
                : summary(current);
        TextView description = text(detail, 13, 0xffbac3d0, false);
        if (!connect && !waiting) description.setMaxLines(error != null ? 4 : (presentation.showWorkspace && !empty && compact ? 1 : 2));
        description.setEllipsize(TextUtils.TruncateAt.END);
        description.setLineSpacing(dp(3), 1f);
        add(words, description, compact ? 6 : 8);

        if (!showPreview && presentation.showWorkspace && current != null && !empty) {
            add(words, heroAppTray(current, layout), compact ? 14 : 16);
        }

        LinearLayout entryActions = layout.heroActionsVertical ? column() : row();
        resume = actionButton(R.string.home_continue, SOFT, 0, WorkbenchUi.ON_ACCENT, 14,
                null, WorkbenchIcon.Kind.NEXT, 15, 14);
        resume.setMinimumHeight(dp(48));
        resume.setOnClickListener(v -> primaryAction(presentation));
        registerFocusTarget("resume", resume);
        LinearLayout.LayoutParams primaryParams = new LinearLayout.LayoutParams(
                layout.heroActionsVertical ? -1 : -2, -2);
        if (!layout.heroActionsVertical) {
            resume.setMinimumWidth(dp(148));
            resume.setPadding(dp(20), dp(12), dp(18), dp(12));
        } else {
            resume.setPadding(dp(16), dp(12), dp(16), dp(12));
        }
        entryActions.addView(resume, primaryParams);

        recent = actionButton(R.string.home_recent_action, 0x16ffffff, 0x2cffffff, 0xffeef2f7, 13.5f,
                null, null, 0, 14);
        recent.setBackground(WorkbenchUi.touchBorder(getContext(), 0x16ffffff, 0x2cffffff, 14));
        recent.setMinimumHeight(dp(46));
        recent.setOnClickListener(v -> actions.recent());
        registerFocusTarget("recent", recent);
        LinearLayout.LayoutParams recentParams = new LinearLayout.LayoutParams(
                layout.heroActionsVertical ? -1 : -2, -2);
        if (layout.heroActionsVertical) {
            recent.setPadding(dp(16), dp(11), dp(16), dp(11));
            recentParams.topMargin = dp(10);
        } else {
            recent.setPadding(dp(18), dp(11), dp(18), dp(11));
            recentParams.setMarginStart(dp(10));
        }
        entryActions.addView(recent, recentParams);
        if (waiting) {
            ActionButton stay = actionButton(R.string.home_stay, 0x16ffffff, 0x2cffffff, HERO_MINT_TEXT,
                    14, null, null, 0, 14);
            stay.setMinimumHeight(dp(48));
            stay.setPadding(dp(18), dp(12), dp(18), dp(12));
            stay.setOnClickListener(v -> {
                if (v.isAttachedToWindow() && pendingEntry) actions.stayHome();
            });
            registerFocusTarget("stay", stay);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(layout.heroActionsVertical ? -1 : -2, -2);
            if (layout.heroActionsVertical) params.topMargin = dp(10);
            else params.setMarginStart(dp(10));
            entryActions.addView(stay, params);
        }
        add(words, entryActions, compact ? 16 : 20);

        if (showPreview) {
            content.addView(words, new LinearLayout.LayoutParams(0, -2, 1.08f));
            HomeWorkspacePreview preview = new HomeWorkspacePreview(getContext(), current, assets);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, dp(layout.previewHeightDp), 0.96f);
            pp.setMarginStart(dp(18));
            content.addView(preview, pp);
        } else {
            content.addView(words, new LinearLayout.LayoutParams(-1, -2));
        }

        hero.addView(content, new LinearLayout.LayoutParams(-1, -2));
        return hero;
    }

    private Drawable heroSurface(int radiusDp) {
        int[] colors = dark()
                ? new int[]{0xff262d38, 0xff1c212a, 0xff161a22}
                : new int[]{0xff232933, 0xff191e26, 0xff13171d};
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        base.setCornerRadius(dp(radiusDp > 0 ? 2 : 0));
        base.setStroke(Math.max(1, dp(0.75f)), dark() ? 0x2effffff : 0x24ffffff);

        GradientDrawable glow = new GradientDrawable();
        glow.setShape(GradientDrawable.RECTANGLE);
        glow.setCornerRadius(dp(radiusDp > 0 ? 2 : 0));
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        glow.setGradientCenter(0.92f, 0.08f);
        glow.setGradientRadius(dp(220));
        glow.setColors(new int[]{HERO_MINT_GLOW, 0x008ce2bf});

        return new LayerDrawable(new Drawable[]{base, glow});
    }

    private View heroAppTray(WorkspaceDefinition definition, HomeLayout layout) {
        LinearLayout tray = row();
        tray.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = shape(0x12ffffff, 14);
        bg.setStroke(Math.max(1, dp(0.75f)), 0x18ffffff);
        tray.setBackground(bg);

        int iconSize = layout.heroIconSizeDp;
        int total = appCount(definition);
        int maxIcons = HomeLayout.visibleIcons(total, layout.heroIconSlots);
        int shown = 0;
        for (WorkspaceCard card : definition.cards) {
            if (shown >= maxIcons) break;
            int remaining = maxIcons - shown;
            if (card.apps.size() > 1 && remaining >= 2) {
                LinearLayout group = row();
                group.setPadding(dp(4), dp(3), dp(4), dp(3));
                GradientDrawable groupBg = shape(0x18ffffff, 11);
                groupBg.setStroke(Math.max(1, dp(0.75f)), 0x24ffffff);
                group.setBackground(groupBg);
                int inGroup = Math.min(card.apps.size(), remaining);
                for (int i = 0; i < inGroup; i++) {
                    ImageView icon = appIcon(card.apps.get(i), iconSize - 2, true);
                    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(iconSize - 2), dp(iconSize - 2));
                    if (i > 0) ip.setMarginStart(dp(5));
                    group.addView(icon, ip);
                    shown++;
                }
                LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-2, -2);
                if (tray.getChildCount() > 0) gp.setMarginStart(dp(8));
                tray.addView(group, gp);
            } else {
                for (AppTarget app : card.apps) {
                    if (shown >= maxIcons) break;
                    ImageView icon = appIcon(app, iconSize, true);
                    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(iconSize), dp(iconSize));
                    if (tray.getChildCount() > 0) ip.setMarginStart(dp(8));
                    tray.addView(icon, ip);
                    shown++;
                }
            }
        }
        int overflow = HomeLayout.overflowCount(total, shown);
        if (overflow > 0) {
            View badge = overflowBadge(overflow, iconSize, true);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(iconSize), dp(iconSize));
            if (tray.getChildCount() > 0) bp.setMarginStart(dp(8));
            tray.addView(badge, bp);
        }
        return tray;
    }

    private void sectionHeading(HomeLayout layout) {
        boolean compact = layout.sizeClass == HomeLayout.SizeClass.COMPACT;
        boolean hasSaved = library != null && !library.saved.isEmpty();
        boolean stacked = layout.sectionHeadingStacked;
        LinearLayout heading = stacked ? column() : row();

        LinearLayout labels = column();
        TextView title = text(R.string.home_sets, compact ? 17 : 20, ink(), true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(title);
        if (!compact || hasSaved) {
            TextView hint = text(R.string.home_saved_hint, 12, muted(), false);
            hint.setMaxLines(stacked ? 2 : 1);
            hint.setEllipsize(TextUtils.TruncateAt.END);
            add(labels, hint, 3);
        }

        LinearLayout controls = row();
        ActionButton manage = actionButton(R.string.home_manage, 0, 0, muted(), 12.5f, null, null, 0, 18);
        manage.setBackground(insetCardTouch(0, 0, 18, 0, 6));
        manage.setMinimumHeight(dp(48));
        manage.setPadding(dp(10), dp(12), dp(hasSaved ? 8 : 2), dp(12));
        manage.setOnClickListener(v -> actions.manage());
        configurationActions.add(manage);
        registerFocusTarget("manage", manage);
        controls.addView(manage, new LinearLayout.LayoutParams(-2, -2));

        if (hasSaved) {
            ActionButton create = actionButton(R.string.home_new, subtleSurface(), cardBorder(), accentInk(), 12.5f,
                    WorkbenchIcon.Kind.PLUS, null, 14, 18);
            create.setBackground(insetCardTouch(subtleSurface(), cardBorder(), 18, 0, 6));
            create.setMinimumHeight(dp(48));
            create.setPadding(dp(12), dp(12), dp(13), dp(12));
            create.setContentDescription(s(R.string.home_new_accessibility));
            create.setOnClickListener(v -> actions.create());
            configurationActions.add(create);
            registerFocusTarget("create_header", create);
            LinearLayout.LayoutParams createLp = new LinearLayout.LayoutParams(-2, -2);
            createLp.setMarginStart(dp(6));
            controls.addView(create, createLp);
        }

        if (stacked) {
            heading.addView(labels, new LinearLayout.LayoutParams(-1, -2));
            controls.setGravity(Gravity.END);
            add(heading, controls, 4);
        } else {
            LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(0, -2, 1f);
            labelsLp.setMarginEnd(dp(8));
            heading.addView(labels, labelsLp);
            heading.addView(controls);
        }
        add(box, heading, layout.sectionGapDp - 4);
    }

    private View emptySets(HomeLayout layout) {
        boolean vertical = layout.emptyCardVertical;
        LinearLayout empty = new LinearLayout(getContext());
        empty.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) empty.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(vertical ? 18 : 22);
        empty.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = shape(cardBg(), 20);
        bg.setStroke(Math.max(1, dp(0.75f)), cardBorder());
        empty.setBackground(bg);

        FrameLayout badge = new FrameLayout(getContext());
        badge.setBackground(shape(subtleSurface(), 13));
        int badgeSize = vertical ? 42 : 46;
        badge.addView(icon(WorkbenchIcon.Kind.COLLECTION, accentInk()),
                new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));

        LinearLayout words = column();
        TextView title = text(R.string.home_sets_empty, vertical ? 15 : 17, ink(), true);
        words.addView(title);
        TextView detail = text(R.string.home_sets_detail, vertical ? 12.5f : 13, muted(), false);
        detail.setLineSpacing(dp(3), 1f);
        add(words, detail, 5);

        if (vertical) {
            LinearLayout topRow = row();
            topRow.setGravity(Gravity.TOP);
            topRow.addView(badge, new LinearLayout.LayoutParams(dp(badgeSize), dp(badgeSize)));
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1f);
            wp.setMarginStart(dp(14));
            topRow.addView(words, wp);
            empty.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        } else {
            empty.addView(badge, new LinearLayout.LayoutParams(dp(badgeSize), dp(badgeSize)));
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, -2, 1f);
            wp.setMarginStart(dp(16));
            empty.addView(words, wp);
        }

        ActionButton create = actionButton(R.string.home_new, subtleSurface(), cardBorder(), accentInk(), 13.5f,
                WorkbenchIcon.Kind.PLUS, null, 15, 13);
        create.setMinimumHeight(dp(48));
        create.setContentDescription(s(R.string.home_new_accessibility));
        create.setOnClickListener(v -> actions.create());
        configurationActions.add(create);
        registerFocusTarget("create_empty", create);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(vertical ? -1 : -2, -2);
        if (vertical) {
            create.setPadding(dp(16), dp(12), dp(16), dp(12));
            cp.topMargin = dp(16);
        } else {
            create.setPadding(dp(16), dp(12), dp(18), dp(12));
            cp.setMarginStart(dp(18));
        }
        empty.addView(create, cp);
        return empty;
    }

    private void savedSets(HomeLayout layout) {
        int columns = layout.setColumns;
        int gap = dp(layout.cardGapDp);
        if (columns == 1) {
            for (int i = 0; i < library.saved.size(); i++) {
                View tile = compactSetTile(library.saved.get(i), layout);
                add(box, tile, i == 0 ? 8 : layout.cardGapDp);
            }
            return;
        }
        for (int start = 0; start < library.saved.size(); start += columns) {
            LinearLayout row = new LinearLayout(getContext());
            row.setBaselineAligned(false);
            for (int i = 0; i < columns; i++) {
                int index = start + i;
                boolean present = index < library.saved.size();
                View tile = present
                        ? gridSetTile(library.saved.get(index), layout)
                        : new View(getContext());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, present ? -2 : 0, 1f);
                if (i > 0) lp.setMarginStart(gap);
                row.addView(tile, lp);
            }
            add(box, row, start == 0 ? 10 : layout.cardGapDp);
        }
    }

    private View compactSetTile(WorkspaceDefinition definition, HomeLayout layout) {
        LinearLayout tile = column();
        tile.setPadding(dp(16), dp(14), dp(16), dp(14));
        tile.setBackground(cardTouch(cardBg(), cardBorder(), 18));

        LinearLayout headerRow = row();
        TextView title = text(definition.name, 16, ink(), true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        headerRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView count = text(countLabel(definition), 11, muted(), true);
        count.setMaxLines(1);
        count.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(-2, -2);
        countLp.setMarginStart(dp(8));
        headerRow.addView(count, countLp);

        ImageView arrow = icon(WorkbenchIcon.Kind.NEXT, muted());
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        arrowLp.setMarginStart(dp(4));
        headerRow.addView(arrow, arrowLp);
        tile.addView(headerRow);

        TextView apps = text(summary(definition), 12, muted(), false);
        apps.setMaxLines(1);
        apps.setEllipsize(TextUtils.TruncateAt.END);
        add(tile, apps, 4);

        add(tile, setIconStrip(definition, layout.setIconSizeDp, 8, layout.setIconSlots), 12);
        bindSetTile(tile, definition);
        return tile;
    }

    private View gridSetTile(WorkspaceDefinition definition, HomeLayout layout) {
        LinearLayout tile = column();
        tile.setPadding(dp(20), dp(18), dp(20), dp(18));
        tile.setBackground(cardTouch(cardBg(), cardBorder(), 20));
        tile.setMinimumHeight(dp(148));

        LinearLayout topRow = row();
        View icons = setIconStrip(definition, layout.setIconSizeDp, 8, layout.setIconSlots);
        topRow.addView(icons, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        arrowLp.setMarginStart(dp(8));
        topRow.addView(icon(WorkbenchIcon.Kind.NEXT, muted()), arrowLp);
        tile.addView(topRow);

        TextView title = text(definition.name, 17, ink(), true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        add(tile, title, 14);

        TextView apps = text(summary(definition), 12, muted(), false);
        apps.setMinLines(2);
        apps.setMaxLines(2);
        apps.setGravity(Gravity.TOP | Gravity.START);
        apps.setEllipsize(TextUtils.TruncateAt.END);
        apps.setLineSpacing(dp(3), 1f);
        add(tile, apps, 6);

        add(tile, text(countLabel(definition), 11, accentInk(), true), 12);

        bindSetTile(tile, definition);
        return tile;
    }

    private View setIconStrip(WorkspaceDefinition definition, int iconDp, int gapDp, int totalSlots) {
        LinearLayout icons = row();
        int total = appCount(definition);
        int maxIcons = HomeLayout.visibleIcons(total, totalSlots);
        int shown = 0;
        for (WorkspaceCard card : definition.cards) {
            for (AppTarget app : card.apps) {
                if (shown >= maxIcons) break;
                ImageView icon = appIcon(app, iconDp, false);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp));
                if (shown > 0) ip.setMarginStart(dp(gapDp));
                icons.addView(icon, ip);
                shown++;
            }
            if (shown >= maxIcons) break;
        }
        int overflow = HomeLayout.overflowCount(total, shown);
        if (overflow > 0) {
            View badge = overflowBadge(overflow, iconDp, false);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp));
            if (shown > 0) bp.setMarginStart(dp(gapDp));
            icons.addView(badge, bp);
        }
        return icons;
    }

    private void bindSetTile(View tile, WorkspaceDefinition definition) {
        tile.setContentDescription(getResources().getString(R.string.home_set_open, definition.name, appCount(definition)));
        tile.setFocusable(true);
        tile.setOnClickListener(v -> {
            if (authorized) actions.open(definition.id);
            else actions.activate();
        });
        openActions.add(tile);
        registerFocusTarget("set:" + definition.id, tile);
    }

    private ImageView appIcon(AppTarget app, int sizeDp, boolean onHero) {
        ImageView view = new ImageView(getContext());
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        HomeAppAssets.Entry asset = assets.get(app.component);
        if (asset != null && asset.icon != null) {
            view.setImageBitmap(asset.icon);
        } else {
            int radius = Math.max(6, Math.round(sizeDp * AppPanelGeometry.ICON_CORNER_RATIO));
            view.setBackground(shape(onHero ? 0x1cffffff : subtleSurface(), radius));
            int pad = dp(Math.max(6, sizeDp / 4f));
            view.setPadding(pad, pad, pad, pad);
            view.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.APPS, onHero ? 0xffcfd8e3 : accentInk()));
        }
        return view;
    }

    private View overflowBadge(int extraCount, int sizeDp, boolean onHero) {
        String count = "+" + extraCount;
        TextView badge = text(count, 11.5f, onHero ? 0xffe4ebf4 : muted(), true);
        badge.setSingleLine(true);
        int available = dp(sizeDp - 4);
        float width = badge.getPaint().measureText(count);
        if (width > available) {
            badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, badge.getTextSize() * available / width);
        }
        badge.setGravity(Gravity.CENTER);
        int radius = Math.max(6, Math.round(sizeDp * AppPanelGeometry.ICON_CORNER_RATIO));
        GradientDrawable bg = shape(onHero ? 0x20ffffff : subtleSurface(), radius);
        if (onHero) bg.setStroke(Math.max(1, dp(0.75f)), 0x24ffffff);
        badge.setBackground(bg);
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return badge;
    }

    private void primaryAction(HomePresentation value) {
        switch (value.primary) {
            case RETRY:
                actions.retry();
                break;
            case ACTIVATE:
                actions.activate();
                break;
            case OPEN:
            case CONTINUE:
                actions.resume();
                break;
            case LOADING:
                break;
        }
    }

    private HomePresentation currentPresentation() {
        boolean hasCurrent = library != null && !library.current.cards.isEmpty();
        return HomePresentation.create(authorized, loaded, launching, recentLoading, hasCurrent, false, error);
    }

    private void bindState() {
        String statusLabel = s(authorized ? R.string.home_ready : R.string.home_inactive);
        status.setText(statusLabel);
        if (statusHitTarget != null) statusHitTarget.setContentDescription(statusLabel);
        int dotColor = authorized ? (dark() ? 0xff6ee3ad : 0xff168a56) : (dark() ? 0xfff2b45a : 0xffb56e18);
        int pillBg = authorized ? (dark() ? 0x206ee3ad : 0x16168a56) : (dark() ? 0x20f2b45a : 0x16b56e18);
        int pillBorder = authorized ? (dark() ? 0x446ee3ad : 0x2e168a56) : (dark() ? 0x44f2b45a : 0x2eb56e18);
        status.setTextColor(dotColor);
        GradientDrawable pill = shape(pillBg, 99);
        pill.setStroke(Math.max(1, dp(0.75f)), pillBorder);
        status.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20ffffff), pill, shape(0xffffffff, 99)));
        if (lastLayout.brandIconDp > 0) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(dotColor);
            int dotSize = dp(6);
            dot.setSize(dotSize, dotSize);
            dot.setBounds(0, 0, dotSize, dotSize);
            status.setCompoundDrawablesRelative(dot, null, null, null);
            status.setCompoundDrawablePadding(dp(6));
        }

        int primaryText = presentation.primaryOpening ? R.string.home_opening
                : presentation.primary == HomePresentation.Primary.RETRY ? R.string.home_retry
                : presentation.primary == HomePresentation.Primary.ACTIVATE ? R.string.home_activate_enter
                : presentation.primary == HomePresentation.Primary.OPEN ? R.string.home_start
                : presentation.primary == HomePresentation.Primary.LOADING ? R.string.home_loading
                : R.string.home_continue;
        resume.setLabel(primaryText);
        resume.setTrailingVisible(presentation.primary != HomePresentation.Primary.LOADING && !presentation.primaryOpening);
        recent.setLabel(presentation.recentOpening ? R.string.home_recent_loading : R.string.home_recent_action);
        recent.setVisibility(presentation.showRecent ? VISIBLE : GONE);
        enable(resume, presentation.primaryEnabled());
        enable(recent, presentation.recentEnabled());
        for (View v : openActions) enable(v, presentation.actionsEnabled);
        for (View v : configurationActions) enable(v, presentation.actionsEnabled);
    }

    private static int appCount(WorkspaceDefinition definition) {
        int count = 0;
        for (WorkspaceCard card : definition.cards) count += card.apps.size();
        return count;
    }

    private String countLabel(WorkspaceDefinition definition) {
        boolean split = definition.cards.stream().anyMatch(c -> c.apps.size() > 1);
        return getResources().getString(split ? R.string.home_split_count : R.string.home_apps_count, appCount(definition));
    }

    private String summary(WorkspaceDefinition definition) {
        if (assets.isEmpty() && appCount(definition) > 0) return s(R.string.home_loading_apps);
        List<String> labels = new ArrayList<>();
        for (WorkspaceCard card : definition.cards) {
            for (AppTarget app : card.apps) {
                HomeAppAssets.Entry entry = assets.get(app.component);
                labels.add(entry == null ? app.packageName : entry.label);
            }
        }
        return TextUtils.join(" · ", labels);
    }

    private void enable(View v, boolean enabled) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : 0.45f);
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }

    private String s(int id) {
        return getResources().getString(id);
    }

    private LinearLayout column() {
        LinearLayout v = new LinearLayout(getContext());
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    private LinearLayout row() {
        LinearLayout v = new LinearLayout(getContext());
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private TextView text(int id, float sp, int color, boolean medium) {
        return text(s(id), sp, color, medium);
    }

    private TextView text(String value, float sp, int color, boolean medium) {
        TextView t = new TextView(getContext());
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private GradientDrawable shape(int color, int radius) {
        return WorkbenchUi.shape(getContext(), color, radius);
    }

    private RippleDrawable cardTouch(int color, int strokeColor, int radius) {
        GradientDrawable fill = shape(color, radius);
        if (strokeColor != 0) fill.setStroke(Math.max(1, dp(0.75f)), strokeColor);
        return new RippleDrawable(ColorStateList.valueOf(dark() ? 0x22ffffff : 0x142864b8),
                fill, shape(0xffffffff, radius));
    }

    private Drawable insetCardTouch(int color, int strokeColor, int radius, int insetHDp, int insetVDp) {
        return new InsetDrawable(cardTouch(color, strokeColor, radius), dp(insetHDp), dp(insetVDp), dp(insetHDp), dp(insetVDp));
    }

    private ImageView icon(WorkbenchIcon.Kind kind, int color) {
        return WorkbenchUi.icon(getContext(), kind, color);
    }

    private ActionButton actionButton(int labelRes, int bgColor, int strokeColor, int ink, float sp,
                                      WorkbenchIcon.Kind leading, WorkbenchIcon.Kind trailing,
                                      int iconDp, int radiusDp) {
        ActionButton b = new ActionButton(getContext(), s(labelRes), sp, ink, leading, trailing, iconDp);
        b.setBackground(cardTouch(bgColor, strokeColor, radiusDp));
        return b;
    }

    private void add(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(top);
        parent.addView(child, lp);
    }

    @Override
    public void close() {
        closed = true;
        removeCallbacks(pendingRender);
        assetLoader.close();
    }
}
