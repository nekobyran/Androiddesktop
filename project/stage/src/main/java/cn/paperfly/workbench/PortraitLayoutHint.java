package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** An inline notice that fits entirely in the unused space beside an app. */
final class PortraitLayoutHint extends LinearLayout {
    enum Mode {
        SUGGEST_PORTRAIT,
        SUGGEST_FULLSCREEN,
        SUGGEST_FILL,
        WAIT_FOR_IME
    }

    private static final int MIN_WIDTH_DP = 150;
    private static final int MAX_WIDTH_DP = 196;
    private static final int EDGE_INSET_DP = 8;

    private final TextView notice;
    private final Button primary;
    private final Button secondary;
    private Mode activeMode;
    private StageLayout.Bounds shownOuter;
    private StageLayout.Bounds shownContent;
    private Runnable acceptAction;
    private Runnable followAction;

    PortraitLayoutHint(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setVisibility(GONE);
        int padding = dp(12);
        setPadding(padding, padding, padding, padding);
        setBackground(WorkbenchUi.panel(context, 14));
        setOutlineProvider(null);

        notice = WorkbenchUi.text(context, "", 13, WorkbenchUi.INK);
        notice.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(notice, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        primary = WorkbenchUi.button(context, "", true);
        primary.setOnClickListener(view -> {
            if (acceptAction != null) acceptAction.run();
        });
        addView(primary, actionParams(10));

        secondary = WorkbenchUi.button(context, "", false);
        secondary.setOnClickListener(view -> {
            if (followAction != null) followAction.run();
        });
        addView(secondary, actionParams(6));
    }

    void show(StageLayout.Bounds outer, StageLayout.Bounds content, boolean suggestFullscreen,
              Runnable accept, Runnable follow) {
        show(outer, content, suggestFullscreen ? Mode.SUGGEST_FULLSCREEN : Mode.SUGGEST_PORTRAIT, accept, follow);
    }

    // The scene bounds start at the physical left edge in both layout directions.
    @SuppressLint("RtlHardcoded")
    void show(StageLayout.Bounds outer, StageLayout.Bounds content, Mode mode,
              Runnable accept, Runnable follow) {
        if (mode == null || content == null || content.width() <= 0 || content.height() <= 0
                || content.left >= outer.right || content.right <= outer.left) {
            hide();
            return;
        }

        if (getVisibility() == VISIBLE && activeMode == mode
                && sameBounds(shownOuter, outer) && sameBounds(shownContent, content)) {
            acceptAction = accept;
            followAction = follow;
            return;
        }

        float leftSpace = content.left - outer.left;
        float rightSpace = outer.right - content.right;
        boolean placeLeft = leftSpace >= rightSpace;
        int inset = dp(EDGE_INSET_DP);
        int gapStart = (int) Math.ceil(placeLeft ? outer.left : content.right) + inset;
        int gapEnd = (int) Math.floor(placeLeft ? content.left : outer.right) - inset;
        int width = Math.min(dp(MAX_WIDTH_DP), gapEnd - gapStart);
        if (width < dp(MIN_WIDTH_DP) || !(getLayoutParams() instanceof FrameLayout.LayoutParams position)) {
            hide();
            return;
        }

        setLabels(mode);
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int height = getMeasuredHeight();
        int topEdge = (int) Math.ceil(outer.top) + inset;
        int bottomEdge = (int) Math.floor(outer.bottom) - inset;
        if (height > bottomEdge - topEdge) {
            hide();
            return;
        }

        int left = gapStart + (gapEnd - gapStart - width) / 2;
        int top = topEdge + (bottomEdge - topEdge - height) / 2;
        if (position.width != width || position.height != height || position.leftMargin != left
                || position.topMargin != top || position.gravity != (Gravity.LEFT | Gravity.TOP)) {
            position.gravity = Gravity.LEFT | Gravity.TOP;
            position.width = width;
            position.height = height;
            position.leftMargin = left;
            position.topMargin = top;
            setLayoutParams(position);
        }
        shownOuter = outer;
        shownContent = content;
        acceptAction = accept;
        followAction = follow;
        setVisibility(VISIBLE);
    }

    void hide() {
        shownOuter = null;
        shownContent = null;
        if (getVisibility() != GONE) setVisibility(GONE);
        acceptAction = null;
        followAction = null;
    }

    private static boolean sameBounds(StageLayout.Bounds a, StageLayout.Bounds b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return Math.abs(a.left - b.left) < 0.5f && Math.abs(a.top - b.top) < 0.5f
                && Math.abs(a.right - b.right) < 0.5f && Math.abs(a.bottom - b.bottom) < 0.5f;
    }

    private void setLabels(Mode mode) {
        if (activeMode == mode) return;
        activeMode = mode;
        primary.setVisibility(mode == Mode.WAIT_FOR_IME ? GONE : VISIBLE);
        secondary.setVisibility(mode == Mode.WAIT_FOR_IME ? GONE : VISIBLE);
        switch (mode) {
            case WAIT_FOR_IME:
                notice.setText(R.string.portrait_hint_wait_for_ime);
                break;
            case SUGGEST_FULLSCREEN:
                notice.setText(R.string.portrait_hint_small);
                primary.setText(R.string.portrait_hint_fullscreen);
                secondary.setText(R.string.portrait_hint_dismiss);
                break;
            case SUGGEST_FILL:
                notice.setText(R.string.portrait_hint_expandable);
                primary.setText(R.string.portrait_hint_try_fill);
                secondary.setText(R.string.portrait_hint_keep_portrait);
                break;
            case SUGGEST_PORTRAIT:
            default:
                notice.setText(R.string.portrait_hint_narrow);
                primary.setText(R.string.portrait_hint_use_portrait);
                secondary.setText(R.string.portrait_hint_keep_current);
                break;
        }
    }

    private LinearLayout.LayoutParams actionParams(int topMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(topMarginDp);
        return params;
    }

    private int dp(int value) {
        return WorkbenchUi.dp(getContext(), value);
    }
}
