package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Floating inline notice anchored at the top-center of an app pane while the local soft keyboard
 * is visible and may clip under 1:1 rendering. Keeps clear of the bottom keyboard and never steals
 * window focus, letting the user opt into width alignment or lock 1:1 in one tap.
 */
final class ImeCompatBanner extends LinearLayout {
    private static final int MIN_WIDTH_DP = 180;
    private static final int MAX_WIDTH_DP = 340;
    private static final int EDGE_INSET_DP = 12;

    private final TextView title;
    private final TextView detail;

    private ImeCanvasCompat.PromptReason activeReason = ImeCanvasCompat.PromptReason.NONE;
    private final LinearLayout actions;
    private boolean activeClampHeight;
    private int shownTopInset = -1;
    private StageLayout.Bounds shownPane;
    private Runnable enableAction;
    private Runnable keepNativeAction;

    ImeCompatBanner(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);
        setClickable(true);
        setElevation(dp(8));
        int horizontalPadding = dp(14);
        int verticalPadding = dp(12);
        setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
        setBackground(WorkbenchUi.panel(context, 16));
        setOutlineProvider(null);

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.APPEARANCE, WorkbenchUi.ACCENT);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(18), dp(18));
        iconParams.setMarginEnd(dp(10));
        header.addView(icon, iconParams);

        LinearLayout textColumn = WorkbenchUi.column(context);
        title = WorkbenchUi.text(context, "", 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        textColumn.addView(title, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        detail = WorkbenchUi.text(context, "", 12, WorkbenchUi.MUTED);
        detail.setMaxLines(3);
        detail.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        detailParams.topMargin = dp(3);
        textColumn.addView(detail, detailParams);

        header.addView(textColumn, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(header, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        actions = new LinearLayout(context);
        actions.setOrientation(HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(10);

        Button keepButton = compactButton(context, context.getString(R.string.ime_compat_banner_keep_native), false);
        keepButton.setOnClickListener(view -> {
            if (keepNativeAction != null) keepNativeAction.run();
        });
        actions.addView(keepButton, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        Button enableButton = compactButton(context, context.getString(R.string.ime_compat_banner_enable), true);
        enableButton.setOnClickListener(view -> {
            if (enableAction != null) enableAction.run();
        });
        LinearLayout.LayoutParams enableParams = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        enableParams.setMarginStart(dp(8));
        actions.addView(enableButton, enableParams);

        addView(actions, actionsParams);
    }

    @SuppressLint("RtlHardcoded")
    void show(
            StageLayout.Bounds pane,
            int topInsetPx,
            ImeCanvasCompat.PromptReason reason,
            boolean clampHeight,
            Runnable onEnableAlign,
            Runnable onKeepNative) {
        if (reason == null || reason == ImeCanvasCompat.PromptReason.NONE
                || pane == null || pane.width() <= 0 || pane.height() <= 0) {
            hide();
            return;
        }
        int inset = dp(EDGE_INSET_DP);
        int effectiveTopInset = Math.max(inset, topInsetPx);
        if (getVisibility() == VISIBLE && activeReason == reason
                && activeClampHeight == clampHeight
                && shownTopInset == effectiveTopInset && sameBounds(shownPane, pane)) {
            enableAction = onEnableAlign;
            keepNativeAction = onKeepNative;
            return;
        }
        if (!(getLayoutParams() instanceof FrameLayout.LayoutParams position)) {
            hide();
            return;
        }
        int paneWidth = (int) Math.floor(pane.width());
        int paneHeight = (int) Math.floor(pane.height());
        int width = Math.min(dp(MAX_WIDTH_DP), paneWidth - 2 * inset);
        if (width < dp(MIN_WIDTH_DP)) {
            hide();
            return;
        }
        applyLabels(reason, clampHeight);
        // Keep both choices legible on narrow panes and with large accessibility fonts.
        actions.setOrientation(HORIZONTAL);
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        actions.measure(unspecified, unspecified);
        if (actions.getMeasuredWidth() > width - getPaddingLeft() - getPaddingRight()) {
            actions.setOrientation(VERTICAL);
        }
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = getMeasuredHeight();
        if (height <= 0 || height > paneHeight - effectiveTopInset - inset) {
            hide();
            return;
        }
        int left = (int) Math.floor(pane.left) + (paneWidth - width) / 2;
        // Leave a typical search toolbar accessible if the banner still fits in the upper half.
        int belowToolbar = Math.max(effectiveTopInset, dp(72));
        int top = (int) Math.ceil(pane.top)
                + (belowToolbar + height <= paneHeight / 2 ? belowToolbar : effectiveTopInset);
        if (position.width != width || position.height != height
                || position.leftMargin != left || position.topMargin != top
                || position.gravity != (Gravity.LEFT | Gravity.TOP)) {
            position.gravity = Gravity.LEFT | Gravity.TOP;
            position.width = width;
            position.height = height;
            position.leftMargin = left;
            position.topMargin = top;
            setLayoutParams(position);
        }
        shownPane = pane;
        shownTopInset = effectiveTopInset;
        enableAction = onEnableAlign;
        keepNativeAction = onKeepNative;
        setVisibility(VISIBLE);
    }

    void hide() {
        shownPane = null;
        shownTopInset = -1;
        if (getVisibility() != GONE) setVisibility(GONE);
        enableAction = null;
        keepNativeAction = null;
    }

    private void applyLabels(ImeCanvasCompat.PromptReason reason, boolean clampHeight) {
        if (activeReason == reason && activeClampHeight == clampHeight) return;
        activeReason = reason;
        activeClampHeight = clampHeight;
        int titleRes = reason == ImeCanvasCompat.PromptReason.RUNTIME_OVERFLOW
                ? R.string.ime_compat_banner_overflow_title
                : R.string.ime_compat_banner_known_title;
        int detailRes = clampHeight
                ? R.string.ime_compat_banner_detail_clamp_height
                : R.string.ime_compat_banner_detail;
        title.setText(titleRes);
        detail.setText(detailRes);
    }

    private static Button compactButton(Context context, String label, boolean primary) {
        Button button = WorkbenchUi.button(context, label, primary);
        button.setTextSize(13);
        int minHeight = WorkbenchUi.dp(context, 40);
        button.setMinHeight(minHeight);
        button.setMinimumHeight(minHeight);
        button.setPadding(WorkbenchUi.dp(context, 14), WorkbenchUi.dp(context, 8),
                WorkbenchUi.dp(context, 14), WorkbenchUi.dp(context, 8));
        return button;
    }

    private static boolean sameBounds(StageLayout.Bounds a, StageLayout.Bounds b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return Math.abs(a.left - b.left) < 0.5f && Math.abs(a.top - b.top) < 0.5f
                && Math.abs(a.right - b.right) < 0.5f && Math.abs(a.bottom - b.bottom) < 0.5f;
    }

    private int dp(int value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
