package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Zero-allocation pooled micro identity pills for OneStep side mini-windows.
 * Displays a compact app icon, optional short title, and live/paused indicator dot (no close X).
 * Strictly touch-transparent so all taps, swipes, and long presses reach the underlying window.
 */
@SuppressLint("ViewConstructor")
final class OneStepSideBadgesView extends FrameLayout {
    private static final int POOL_SIZE = OneStepLayout.MAX_SIDE_SLOTS;

    private static final class Pill {
        final LinearLayout root;
        final ImageView icon;
        final TextView title;
        final View dot;
        Drawable lastIcon;
        String lastRawLabel = "";
        int lastMemberCount = -1;
        boolean lastShowText;
        boolean initialized;
        boolean needsMeasure = true;
        int lastDotColor;

        Pill(Context c, OneStepCraftUi.Theme theme) {
            root = new LinearLayout(c);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setBackground(OneStepCraftUi.microBadge(c, theme));
            root.setClickable(false);
            root.setFocusable(false);
            root.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);

            icon = new ImageView(c);
            OneStepCraftUi.applyIconClip(icon);
            int iconPx = WorkbenchUi.dp(c, 13);
            root.addView(icon, new LinearLayout.LayoutParams(iconPx, iconPx));

            title = WorkbenchUi.text(c, "", 10, OneStepCraftUi.ink(theme));
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setMaxWidth(WorkbenchUi.dp(c, 74));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
            tlp.setMarginStart(WorkbenchUi.dp(c, 4));
            root.addView(title, tlp);

            dot = new View(c);
            int dotPx = Math.max(3, WorkbenchUi.dp(c, 4.5f));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotPx, dotPx);
            dlp.setMarginStart(WorkbenchUi.dp(c, 4));
            root.addView(dot, dlp);

            root.setVisibility(GONE);
        }

        void applyTheme(Context c, OneStepCraftUi.Theme theme) {
            root.setBackground(OneStepCraftUi.microBadge(c, theme));
            title.setTextColor(OneStepCraftUi.ink(theme));
        }

        void bind(Drawable iconDrawable, String rawLabel, int memberCount, boolean showText,
                int dotColor, int padH, int padV) {
            if (lastIcon != iconDrawable) {
                lastIcon = iconDrawable;
                StageDock.bindIcon(icon, iconDrawable);
            }
            String safeRaw = rawLabel == null ? "" : rawLabel;
            boolean modeChanged = !initialized || lastShowText != showText;
            boolean textChanged = showText && (modeChanged || lastMemberCount != memberCount
                    || !lastRawLabel.equals(safeRaw));
            if (modeChanged || textChanged) {
                initialized = true;
                lastShowText = showText;
                if (showText) {
                    lastRawLabel = safeRaw;
                    lastMemberCount = memberCount;
                    boolean hasText = !safeRaw.isEmpty();
                    title.setVisibility(hasText ? VISIBLE : GONE);
                    if (hasText) {
                        title.setText(memberCount > 1 ? (safeRaw + " ×" + memberCount) : safeRaw);
                    }
                    root.setPadding(padH, padV, hasText ? padH + 2 : padH, padV);
                } else {
                    if (title.getVisibility() != GONE) title.setVisibility(GONE);
                    root.setPadding(padH, padV, padH, padV);
                }
                needsMeasure = true;
            }
            if (lastDotColor != dotColor) {
                lastDotColor = dotColor;
                dot.setBackground(OneStepCraftUi.circleDot(dotColor));
            }
        }
    }

    private final Pill[] pool = new Pill[POOL_SIZE];
    private final int padH;
    private final int padV;
    private final int marginEdge;
    private final int minWidthForLabel;
    private OneStepCraftUi.Theme theme = OneStepCraftUi.Theme.DEFAULT;
    private int usedMask;

    OneStepSideBadgesView(Context context) {
        super(context);
        this.padH = dp(4);
        this.padV = dp(2.5f);
        this.marginEdge = dp(5);
        this.minWidthForLabel = dp(116);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        for (int i = 0; i < POOL_SIZE; i++) {
            Pill pill = new Pill(context, theme);
            pool[i] = pill;
            addView(pill.root, new LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        }
    }

    void setTheme(OneStepCraftUi.Theme nextTheme) {
        OneStepCraftUi.Theme resolved = nextTheme == null ? OneStepCraftUi.Theme.DEFAULT : nextTheme;
        if (this.theme == resolved) return;
        this.theme = resolved;
        Context c = getContext();
        for (Pill pill : pool) {
            pill.applyTheme(c, resolved);
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return false;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return false;
    }

    void beginFrame() {
        usedMask = 0;
    }

    void place(int slotIndex, float x, float y, float width, float height, float alpha,
            Drawable icon, String label, int memberCount, boolean live, boolean deferred, boolean forceCompact) {
        if (slotIndex < 0 || slotIndex >= POOL_SIZE || alpha <= 0.04f || width <= dp(32) || height <= dp(28)) {
            return;
        }
        usedMask |= (1 << slotIndex);
        Pill pill = pool[slotIndex];
        boolean showText = !forceCompact && width >= minWidthForLabel;
        int dotColor = deferred ? 0x55E6E8EC : (live ? OneStepCraftUi.VERMILION : 0x66D0D5DF);
        pill.bind(icon, label, memberCount, showText, dotColor, padH, padV);

        if (pill.root.getVisibility() != VISIBLE) {
            pill.root.setVisibility(VISIBLE);
        }
        int pillW = pill.root.getMeasuredWidth();
        int pillH = pill.root.getMeasuredHeight();
        if (pill.needsMeasure || pillW <= 0 || pillH <= 0) {
            pill.root.measure(
                    MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(width - marginEdge * 2f)), MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(height)), MeasureSpec.AT_MOST));
            pillW = pill.root.getMeasuredWidth();
            pillH = pill.root.getMeasuredHeight();
            pill.needsMeasure = false;
        }
        float tx = showText
                ? (x + marginEdge)
                : (x + (width - pillW) * 0.5f);
        float ty = y + height - pillH - marginEdge;
        pill.root.setTranslationX(tx);
        pill.root.setTranslationY(ty);
        pill.root.setAlpha(alpha);
    }

    void endFrame() {
        for (int i = 0; i < POOL_SIZE; i++) {
            if ((usedMask & (1 << i)) == 0 && pool[i].root.getVisibility() != GONE) {
                pool[i].root.setVisibility(GONE);
            }
        }
    }

    void hideAll() {
        usedMask = 0;
        endFrame();
    }

    private int dp(float value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
