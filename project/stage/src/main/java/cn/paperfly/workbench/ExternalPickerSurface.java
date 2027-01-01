package cn.paperfly.workbench;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Build;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/** Keeps the picker and its dropdown below the Presentation cursor and privacy curtain. */
final class ExternalPickerSurface {
    final FrameLayout stage;
    final Context context;
    private HostModalSurface modal;
    private View panel;
    private FrameLayout sort;
    private View previousFocus;
    private int previousAccessibility;
    private Runnable back;
    private OnBackInvokedDispatcher backDispatcher;
    private OnBackInvokedCallback backCallback;

    ExternalPickerSurface(FrameLayout stage, Context displayContext, int densityDpi) {
        this.stage = stage;
        Configuration config = new Configuration();
        config.densityDpi = densityDpi;
        ContextThemeWrapper themed = new ContextThemeWrapper(displayContext, R.style.StageTheme);
        themed.applyOverrideConfiguration(config);
        context = themed;
    }

    void bind(View panel, Runnable dismiss, Runnable fit) {
        this.panel = panel;
        modal = new HostModalSurface(stage, stage.findFocus(), panel, dismiss, fit);
    }

    void show(Runnable back) {
        this.back = back;
        modal.show();
        // The monitor has its own dispatcher. Its default Back cancels the Presentation.
        if (Build.VERSION.SDK_INT >= 33) {
            backDispatcher = stage.findOnBackInvokedDispatcher();
            if (backDispatcher != null) {
                backCallback = back::run;
                backDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCallback);
            }
        }
    }
    boolean isShowing() { return modal != null && modal.isShowing(); }
    void dismiss() {
        if (Build.VERSION.SDK_INT >= 33 && backDispatcher != null) {
            backDispatcher.unregisterOnBackInvokedCallback(backCallback);
            backDispatcher = null;
            backCallback = null;
        }
        modal.dismiss();
    }

    void place(int width, int height) {
        dismissSort();
        modal.placeCentered(width, height);
    }

    // A separate PopupWindow would miss synthetic trackpad events and cover the cursor.
    void showSort(View anchor, View rows, int width) {
        if (sort != null || !isShowing() || !anchor.isAttachedToWindow()) return;
        // Single-line Button text can be horizontally scrolled inside its view.
        Rect bounds = new Rect();
        anchor.getDrawingRect(bounds);
        stage.offsetDescendantRectToMyCoords(anchor, bounds);
        int gap = WorkbenchUi.dp(context, 6);
        int margin = WorkbenchUi.dp(context, 8);
        int maxHeight = Math.max(1, stage.getHeight() - 2 * margin);
        width = Math.max(1, Math.min(width, stage.getWidth() - 2 * margin));
        ScrollView menu = new ScrollView(context);
        menu.addView(rows);
        menu.setBackground(WorkbenchUi.panel(context, 16));
        menu.setElevation(WorkbenchUi.dp(context, 10));
        menu.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST));
        int height = menu.getMeasuredHeight();
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.START);
        lp.setMarginStart(AppPanelGeometry.dropdownStart(bounds.left, bounds.right, width, stage.getWidth(),
                margin, stage.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL));
        lp.topMargin = AppPanelGeometry.dropdownTop(bounds.top, bounds.bottom, height, stage.getHeight(), gap, margin);
        sort = new FrameLayout(context);
        sort.setTranslationZ(WorkbenchUi.dp(context, 110));
        sort.setOnClickListener(v -> dismissSort());
        sort.setOnGenericMotionListener((v, event) -> true);
        sort.addView(menu, lp);
        previousFocus = stage.findFocus();
        previousAccessibility = panel.getImportantForAccessibility();
        panel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        stage.addView(sort, new FrameLayout.LayoutParams(-1, -1));
        menu.setFocusableInTouchMode(true);
        menu.requestFocus();
    }

    boolean dismissSort() {
        if (sort == null) return false;
        stage.removeView(sort);
        sort = null;
        panel.setImportantForAccessibility(previousAccessibility);
        if (previousFocus != null && previousFocus.isAttachedToWindow()) previousFocus.requestFocus();
        previousFocus = null;
        return true;
    }

    void insertText(EditText search, String text) {
        if (text == null || text.isEmpty()) return;
        dismissSort();
        search.requestFocus();
        int start = Math.max(0, search.getSelectionStart());
        int end = Math.max(0, search.getSelectionEnd());
        search.getText().replace(Math.min(start, end), Math.max(start, end), text);
    }

    void dispatchKey(KeyEvent event, EditText search) {
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back.run();
            return;
        }
        if (sort != null) {
            sort.dispatchKeyEvent(event);
            return;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && search.isShown() && !search.hasFocus()
                && event.isPrintingKey() && !event.isCtrlPressed() && !event.isAltPressed()) {
            search.requestFocus();
        }
        panel.dispatchKeyEvent(event);
    }
}
