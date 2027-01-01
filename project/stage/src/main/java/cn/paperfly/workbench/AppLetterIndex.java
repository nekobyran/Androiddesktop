package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Set;
import java.util.function.Consumer;

/** One continuous touch target, with individual buttons for keyboard and accessibility. */
@SuppressLint("ViewConstructor") // Created with a sibling preview and callback, never inflated.
final class AppLetterIndex extends LinearLayout {
    static final int WIDTH_DP = 30;
    private final Consumer<String> onFilter;
    private final TextView preview;
    private final Drawable highlight;
    private TextView selected;
    private TextView beforeDrag;
    private int pointer = MotionEvent.INVALID_POINTER_ID;

    AppLetterIndex(FrameLayout parent, Consumer<String> onFilter) {
        super(parent.getContext());
        this.onFilter = onFilter;
        Context context = getContext();
        setOrientation(VERTICAL);
        highlight = WorkbenchUi.shape(context, WorkbenchUi.ACCENT, 14);
        parent.addView(this, new FrameLayout.LayoutParams(WorkbenchUi.dp(context, WIDTH_DP), -1, Gravity.END));

        preview = WorkbenchUi.text(context, "", 20, WorkbenchUi.ON_ACCENT);
        preview.setGravity(Gravity.CENTER);
        preview.setBackground(WorkbenchUi.shape(context, WorkbenchUi.ACCENT, 24));
        preview.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        preview.setVisibility(INVISIBLE);
        int size = WorkbenchUi.dp(context, 48);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.END | Gravity.TOP);
        lp.setMarginEnd(WorkbenchUi.dp(context, WIDTH_DP + 12));
        parent.addView(preview, lp);
    }

    void bind(Set<String> letters, String active, boolean show) {
        finishDrag();
        selected = null;
        removeAllViews();
        setVisibility(show ? VISIBLE : GONE);
        if (!show) return;
        addLetter("", active);
        for (String letter : letters) addLetter(letter, active);
    }

    private void addLetter(String key, String active) {
        String label = key.isEmpty() ? "全部" : key;
        TextView button = WorkbenchUi.text(getContext(), label, 11, WorkbenchUi.MUTED);
        // Keep the two full-width characters inside the strip even at large font scales.
        if (key.isEmpty() && button.getTextSize() > WorkbenchUi.dp(getContext(), 13)) {
            button.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        }
        button.setSingleLine();
        button.setGravity(Gravity.CENTER);
        button.setTag(key);
        button.setContentDescription(key.isEmpty() ? "显示全部应用" : "筛选应用 " + key);
        button.setOnClickListener(v -> select(button));
        addView(button, new LayoutParams(-1, 0, 1));
        if (key.equals(active)) mark(button);
    }

    private void mark(TextView button) {
        if (selected != null) {
            selected.setSelected(false);
            selected.setBackground(null);
            selected.setTextColor(WorkbenchUi.MUTED);
        }
        selected = button;
        button.setSelected(true);
        button.setBackground(highlight);
        button.setTextColor(WorkbenchUi.ON_ACCENT);
    }

    private void select(TextView button) {
        if (button == selected) return;
        mark(button);
        onFilter.accept((String) button.getTag());
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return true;
    }

    // The parent handles dragging only. Each letter exposes its own performClick via OnClickListener.
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (selected == null) return false;
            pointer = event.getPointerId(0);
            beforeDrag = selected;
        }
        if (pointer == MotionEvent.INVALID_POINTER_ID) return true;
        int i = event.findPointerIndex(pointer);
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN || i < 0) {
            select(beforeDrag);
            finishDrag();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_UP) {
            float y = event.getY(i);
            int pos = 0;
            // Use actual weighted child bounds, including pixel rounding and the two end stops.
            while (pos + 1 < getChildCount() && y >= getChildAt(pos).getBottom()) pos++;
            TextView button = (TextView) getChildAt(pos);
            if (button != selected || action == MotionEvent.ACTION_DOWN) {
                select(button);
                if (pos == 0) {
                    preview.setVisibility(INVISIBLE);
                } else {
                    preview.setText(button.getText());
                    int top = (button.getTop() + button.getBottom() - preview.getHeight()) / 2;
                    preview.setTranslationY(Math.max(0, Math.min(top, getHeight() - preview.getHeight())));
                    preview.setVisibility(VISIBLE);
                }
            }
            if (action == MotionEvent.ACTION_UP) finishDrag();
        }
        return true;
    }

    private void finishDrag() {
        pointer = MotionEvent.INVALID_POINTER_ID;
        beforeDrag = null;
        preview.setVisibility(INVISIBLE);
    }
}
