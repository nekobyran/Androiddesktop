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
 * Inline notice on a protected app pane, also used for a compact recovery button
 * when a private display has no system picture-in-picture controls.
 */
final class SecureWindowBanner extends LinearLayout {
    private static final int MIN_WIDTH_DP = 180;
    private static final int MAX_WIDTH_DP = 340;
    private static final int EDGE_INSET_DP = 12;
    private static final int RESTORE_PICTURE = -1;

    private final LinearLayout header;
    private final LinearLayout actions;
    private final TextView title;
    private final TextView detail;
    private final Button openButton;
    private final Button dismissButton;

    private int activeKind = SecureWindowPolicy.KIND_NONE;
    private int shownTopInset = -1;
    private StageLayout.Bounds shownPane;
    private Runnable openAction;
    private Runnable dismissAction;

    SecureWindowBanner(Context context) {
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

        header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = WorkbenchUi.icon(context, WorkbenchIcon.Kind.SHORTCUT, WorkbenchUi.ACCENT);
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

        detail = WorkbenchUi.text(context, context.getString(R.string.secure_window_banner_detail), 12, WorkbenchUi.MUTED);
        detail.setMaxLines(2);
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

        dismissButton = compactButton(context, context.getString(R.string.secure_window_banner_dismiss), false);
        dismissButton.setOnClickListener(view -> {
            if (dismissAction != null) dismissAction.run();
        });
        actions.addView(dismissButton, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        openButton = compactButton(context, context.getString(R.string.secure_window_banner_action), true);
        openButton.setOnClickListener(view -> {
            if (openAction != null) openAction.run();
        });
        LinearLayout.LayoutParams openParams = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        openParams.setMarginStart(dp(8));
        actions.addView(openButton, openParams);

        addView(actions, actionsParams);
    }

    void show(StageLayout.Bounds pane, int topInsetPx, int kind, Runnable onOpenPhysical, Runnable onDismiss) {
        if (!SecureWindowPolicy.isProtected(kind)) { hide(); return; }
        showNotice(pane, topInsetPx, kind, onOpenPhysical, onDismiss);
    }

    void showPictureRestore(StageLayout.Bounds pane, int topInsetPx, Runnable restore) {
        showNotice(pane, topInsetPx, RESTORE_PICTURE, restore, null);
    }

    @SuppressLint("RtlHardcoded")
    private void showNotice(StageLayout.Bounds pane, int topInsetPx, int kind, Runnable onOpenPhysical, Runnable onDismiss) {
        if (pane == null
                || pane.width() <= 0 || pane.height() <= 0) {
            hide();
            return;
        }
        int inset = dp(EDGE_INSET_DP);
        int effectiveTopInset = Math.max(inset, topInsetPx);
        if (getVisibility() == VISIBLE && activeKind == kind
                && shownTopInset == effectiveTopInset && sameBounds(shownPane, pane)) {
            openAction = onOpenPhysical;
            dismissAction = onDismiss;
            return;
        }
        if (!(getLayoutParams() instanceof FrameLayout.LayoutParams position)) {
            hide();
            return;
        }
        int paneWidth = (int) Math.floor(pane.width());
        int paneHeight = (int) Math.floor(pane.height());
        boolean compact = kind == RESTORE_PICTURE;
        int width = Math.min(dp(compact ? 144 : MAX_WIDTH_DP), paneWidth - 2 * inset);
        if (width < dp(compact ? 108 : MIN_WIDTH_DP)) {
            hide();
            return;
        }
        applyLabels(kind);
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = getMeasuredHeight();
        if (height <= 0 || height > paneHeight - effectiveTopInset - inset) {
            hide();
            return;
        }
        int left = (int) Math.floor(pane.left) + (paneWidth - width) / 2;
        int top = (int) Math.ceil(pane.top) + effectiveTopInset;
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
        openAction = onOpenPhysical;
        dismissAction = onDismiss;
        setVisibility(VISIBLE);
    }

    void hide() {
        shownPane = null;
        shownTopInset = -1;
        if (getVisibility() != GONE) setVisibility(GONE);
        openAction = null;
        dismissAction = null;
    }

    private void applyLabels(int kind) {
        if (activeKind == kind) return;
        activeKind = kind;
        boolean compact = kind == RESTORE_PICTURE;
        header.setVisibility(compact ? GONE : VISIBLE);
        dismissButton.setVisibility(compact ? GONE : VISIBLE);
        actions.setGravity(compact ? Gravity.CENTER : Gravity.END | Gravity.CENTER_VERTICAL);
        ((LayoutParams) actions.getLayoutParams()).topMargin = compact ? 0 : dp(10);
        ((LayoutParams) openButton.getLayoutParams()).setMarginStart(compact ? 0 : dp(8));
        int h = dp(compact ? 5 : 14), v = dp(compact ? 5 : 12);
        setPadding(h, v, h, v);
        openButton.setText(compact ? "还原到窗口" : getContext().getString(R.string.secure_window_banner_action));
        if (compact) return;
        int titleRes = kind == SecureWindowPolicy.KIND_SECURE_IME
                ? R.string.secure_window_banner_ime_title
                : R.string.secure_window_banner_title;
        title.setText(titleRes);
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
