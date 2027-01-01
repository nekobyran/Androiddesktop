package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.paperfly.workbench.data.WorkspacePersistence;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DesktopShortcuts;
import cn.paperfly.workbench.model.WindowPreferences;
import cn.paperfly.workbench.model.WindowPreferences.IconSize;
import cn.paperfly.workbench.model.DesktopShortcuts.Pin;

import java.util.List;
import java.util.function.Consumer;

/** Host-only icons below PC windows. The grid never participates in a window's frame updates. */
@SuppressLint("ViewConstructor")
final class DesktopShortcutLayer extends FrameLayout implements AppCatalog.Observer {
    private final Activity activity;
    private final Consumer<AppPanel> picker;
    private final Consumer<AppTarget> launch;
    private final Consumer<WorkbenchDialog> menu;
    private final Consumer<String> notice;
    private final AppCatalog catalog;
    private final int slop;
    private DesktopShortcuts shortcuts, committed;
    private DesktopShortcuts.Grid grid;
    private boolean observing, dirty = true;
    private float density;
    private GridSize size;
    private int startX, startY, page;
    private Tile pressed;
    private float downX, downY;
    private float backgroundX, backgroundY;
    private boolean backgroundHeld;
    private boolean dragging;
    private IconSize iconSize = IconSize.STANDARD;
    private boolean showAdd = true;
    private int taskbarDp = WindowPreferences.DEFAULT.taskbarHeight.dp;
    private final java.util.function.Function<String, String> pinLabel;
    private final Consumer<String> togglePin;

    DesktopShortcutLayer(Activity activity, DesktopShortcuts initial, Consumer<AppPanel> picker,
                         Consumer<AppTarget> launch, Consumer<WorkbenchDialog> menu, Consumer<String> notice,
                         Runnable settings, java.util.function.Function<String, String> pinLabel, Consumer<String> togglePin) {
        super(activity);
        this.activity = activity;
        this.pinLabel = pinLabel;
        this.togglePin = togglePin;
        setOnLongClickListener(v -> { settings.run(); return true; });
        setOnContextClickListener(v -> { settings.run(); return true; });
        this.picker = picker;
        this.launch = launch;
        this.menu = menu;
        this.notice = notice;
        shortcuts = committed = initial;
        catalog = AppCatalog.get(activity);
        slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        // Both fingers must stay in one gesture even if they land on different tiles.
        setMotionEventSplittingEnabled(false);
        setVisibility(GONE);
        setOnApplyWindowInsetsListener((v, insets) -> {
            Insets safe = WindowCompat.displayCutoutInsetsIgnoringVisibility(insets);
            setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        // Let ViewGroup cancel the pressed child, including the add and page buttons.
        return event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN || super.onInterceptTouchEvent(event);
    }

    static boolean movedBeyondSlop(float dx, float dy, int slop) {
        return dx * dx + dy * dy > slop * slop;
    }

    @SuppressLint("ClickableViewAccessibility") // View handles the stationary long click and context click.
    @Override public boolean onTouchEvent(MotionEvent event) {
        // The background fills the desktop. View's default "outside my bounds" rule
        // cannot distinguish a drag starting just outside a window from a long press.
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            backgroundHeld = true;
            backgroundX = event.getX();
            backgroundY = event.getY();
        } else if (backgroundHeld && (action == MotionEvent.ACTION_POINTER_DOWN
                || action == MotionEvent.ACTION_MOVE && movedBeyondSlop(
                        event.getX() - backgroundX, event.getY() - backgroundY, slop))) {
            backgroundHeld = false;
            cancelLongPress();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            backgroundHeld = false;
        }
        return super.onTouchEvent(event);
    }

    void showPicker() {
        if (isShown() && !activity.isDestroyed())
            picker.accept(AppPanel.desktopShortcuts(activity, shortcuts, this::add));
    }

    void configure(WindowPreferences preferences) {
        boolean add = !preferences.enabled(WindowPreferences.Option.HIDE_DESKTOP_ADD);
        if (iconSize == preferences.iconSize && showAdd == add && taskbarDp == preferences.taskbarHeight.dp) return;
        taskbarDp = preferences.taskbarHeight.dp;
        iconSize = preferences.iconSize;
        showAdd = add;
        invalidateGrid();
    }

    private int iconDp() {
        return switch (iconSize) {
            case SMALL -> 34;
            case STANDARD -> 44;
            case LARGE -> 56;
        };
    }

    void setDensity(float value) {
        if (density == value) return;
        density = value;
        invalidateGrid();
    }

    void activate(boolean active) {
        setVisibility(active ? VISIBLE : GONE);
        if (!active) {
            cancelDrag();
            removeAllViews();
            dirty = true;
        } else requestApplyInsets();
        observeIfNeeded();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        observeIfNeeded();
    }

    @Override protected void onDetachedFromWindow() {
        cancelDrag();
        if (observing) catalog.removeObserver(this);
        observing = false;
        super.onDetachedFromWindow();
    }

    private void observeIfNeeded() {
        boolean needed = isAttachedToWindow() && getVisibility() == VISIBLE && !shortcuts.pins.isEmpty();
        if (observing == needed) return;
        observing = needed;
        if (needed) catalog.observe(this);
        else catalog.removeObserver(this);
    }

    private void invalidateGrid() {
        cancelDrag();
        dirty = true;
        requestLayout();
    }

    private void apply(DesktopShortcuts snapshot) {
        shortcuts = snapshot;
        invalidateGrid();
        observeIfNeeded();
    }

    private void save(DesktopShortcuts next) {
        if (shortcuts == next || activity.isDestroyed() || getVisibility() != VISIBLE) return;
        apply(next);
        // Storage callbacks run in submission order. Only roll back a failed edit if still current.
        WorkspacePersistence.get(activity).setDesktopShortcuts(next, library -> committed = library.desktopShortcuts,
                error -> {
                    if (next != shortcuts || activity.isDestroyed()) return;
                    apply(committed);
                    notice.accept("桌面快捷方式保存失败，请重试");
                });
    }

    private void add(List<AppTarget> apps) {
        if (grid == null || getVisibility() != VISIBLE) return;
        DesktopShortcuts next = grid.add(apps);
        if (next == shortcuts) return;
        DesktopShortcuts.Grid after = next.new Grid(grid.columns, grid.rows, showAdd);
        Pin added = next.pins.get(shortcuts.pins.size());
        for (int i = 0; i < after.pageSize * after.pageCount; i++) {
            if (after.at(i) == added) {
                page = i / after.pageSize;
                break;
            }
        }
        save(next);
    }

    private int px(float dp) { return Math.round(dp * density); }

    record GridSize(int columns, int rows, int cellWidth, int cellHeight) {
        static GridSize measure(GridSize previous, int width, int height, int maxWidth, int maxHeight) {
            if (width <= 0 || height <= 0 || maxWidth <= 0 || maxHeight <= 0) return null;
            int columns = Math.max(1, width / maxWidth);
            int rows = Math.max(1, height / maxHeight);
            if (columns * rows < 3) rows = (3 + columns - 1) / columns;
            int cellWidth = Math.min(maxWidth, width / columns);
            int cellHeight = Math.max(1, Math.min(maxHeight, height / rows));
            if (previous != null && previous.columns == columns && previous.rows == rows
                    && previous.cellWidth == cellWidth && previous.cellHeight == cellHeight) return previous;
            return new GridSize(columns, rows, cellWidth, cellHeight);
        }
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight() - px(24);
        int height = MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom()
                - px(taskbarDp) - px(20);
        GridSize next = GridSize.measure(size, width, height, px(iconDp() + 42), px(iconDp() + 40));
        if (next == null) {
            cancelDrag();
            if (getChildCount() > 0) removeAllViews();
            dirty = true;
        } else if (dirty || size != next) {
            cancelDrag();
            size = next;
            grid = shortcuts.new Grid(size.columns, size.rows, showAdd);
            page = Math.min(page, grid.pageCount - 1);
            dirty = false;
            buildPage();
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void buildPage() {
        removeAllViews();
        startX = px(12);
        startY = px(10);
        for (int i = 0; i < grid.pageSize; i++) {
            int index = page * grid.pageSize + i;
            Pin pin = grid.at(index);
            if (pin != null || (showAdd && index == grid.addCell)) addTile(new Tile(pin, index), i);
        }
        if (grid.pageCount > 1) addTile(new Tile(null, -1), grid.pageSize);
    }

    private void addTile(Tile tile, int localIndex) {
        LayoutParams lp = new LayoutParams(size.cellWidth, size.cellHeight, Gravity.START | Gravity.TOP);
        lp.setMarginStart(startX + localIndex / grid.rows * size.cellWidth);
        lp.topMargin = startY + localIndex % grid.rows * size.cellHeight;
        addView(tile, lp);
    }

    @Override public void directoryChanged(AppCatalog.Snapshot snapshot) {
        if (observing && !dirty)
            for (int i = 0; i < getChildCount(); i++) ((Tile) getChildAt(i)).bind(snapshot);
    }

    @Override public void iconChanged(String key) {
        if (!observing || dirty) return;
        for (int i = 0; i < getChildCount(); i++) {
            Tile tile = (Tile) getChildAt(i);
            if (tile.entry != null && tile.entry.key.equals(key)) tile.loadIcon();
        }
    }

    @Override public void installDatesChanged() {}

    private static AppCatalog.Entry entryFor(AppTarget app, AppCatalog.Snapshot snapshot) {
        AppCatalog.Entry fallback = null;
        for (AppCatalog.Entry candidate : snapshot.entries) {
            if (candidate.userId != app.userId || !candidate.packageName.equals(app.packageName)) continue;
            if (candidate.component.equals(app.component)) return candidate;
            if (fallback == null) fallback = candidate;
        }
        return fallback;
    }

    private void open(AppCatalog.Entry entry) {
        if (entry != null) launch.accept(new AppTarget(entry.component, entry.userId));
        else if (catalog.current().state == AppCatalog.State.LOADING) notice.accept("正在读取应用，请稍后再试");
        else {
            notice.accept("应用暂不可用，快捷方式已保留");
            catalog.retry();
        }
    }

    private void showActions(View anchor, String title, AppTarget target) {
        // The host may keep this dialog open across rotation. Its anchor can be an obsolete tile.
        WorkbenchDialog dialog = new WorkbenchDialog(activity, title, null, 290).anchoredTo(anchor);
        dialog.row(WorkbenchIcon.Kind.APPS, "打开应用", null, false, false, () -> {
            Pin pin = shortcuts.find(target);
            if (pin != null && isShown() && !activity.isDestroyed()) open(entryFor(pin.app, catalog.current()));
        });
        if (target.userId == 0) {
            dialog.row(WorkbenchIcon.Kind.PIN, pinLabel.apply(target.component), "与 Dock 固定区同步", false, false, () -> {
                if (shortcuts.find(target) != null && isShown()) togglePin.accept(target.component);
            });
        }
        dialog.row(WorkbenchIcon.Kind.REMOVE, "从桌面移除", "保留应用和已打开的窗口", false, false, () -> {
            Pin pin = shortcuts.find(target);
            if (pin != null && isShown()) save(shortcuts.remove(pin));
        });
        menu.accept(dialog);
    }

    private final class Tile extends LinearLayout {
        final Pin pin;
        final int index;
        final ImageView icon;
        final TextView label;
        AppCatalog.Entry entry;

        Tile(Pin pin, int index) {
            super(activity);
            this.pin = pin;
            this.index = index;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER);
            setFocusable(true);
            setBackground(WorkbenchUi.touch(activity, Color.TRANSPARENT, 12));
            icon = new ImageView(activity);
            AppPanel.applyIconClip(icon);
            int side = Math.max(1, Math.min(px(iconDp()), Math.min(size.cellWidth, size.cellHeight - px(26))));
            addView(icon, new LinearLayout.LayoutParams(side, side));
            label = new TextView(activity);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine();
            label.setHorizontallyScrolling(false);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setTextColor(Color.WHITE);
            label.setShadowLayer(px(3), 0, px(1), 0xff10131a);
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(12 * Math.min(1.3f, getResources().getConfiguration().fontScale)));
            label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = px(5);
            addView(label, lp);
            if (pin == null) {
                boolean next = index < 0;
                String title = next ? "下页 " + (page + 1) + "/" + grid.pageCount : "添加快捷方式";
                setLabel(title);
                icon.setImageDrawable(new WorkbenchIcon(next ? WorkbenchIcon.Kind.NEXT : WorkbenchIcon.Kind.PLUS, Color.WHITE));
                icon.setPadding(px(9), px(9), px(9), px(9));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0x54161b26);
                bg.setStroke(Math.max(1, px(1.5f)), 0xc8ffffff, px(4), px(3));
                bg.setCornerRadius(Float.MAX_VALUE);
                icon.setBackground(bg);
                setOnClickListener(v -> {
                    if (!current()) return;
                    if (next) {
                        page = (page + 1) % grid.pageCount;
                        invalidateGrid();
                    } else showPicker();
                });
            } else {
                bind(catalog.current());
                setOnClickListener(v -> { if (current()) open(entry); });
                setOnLongClickListener(v -> actions());
                setOnContextClickListener(v -> actions());
            }
        }

        private boolean current() {
            return !dirty && getParent() == DesktopShortcutLayer.this && isShown() && !activity.isDestroyed();
        }

        private void setLabel(String value) {
            label.setText(value);
            setContentDescription(value);
        }

        void bind(AppCatalog.Snapshot snapshot) {
            if (pin == null) return;
            entry = entryFor(pin.app, snapshot);
            if (entry == null) {
                setLabel(pin.app.packageName + (pin.app.userId == 0 ? "" : " · 分身"));
                setAlpha(.68f);
                icon.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.APPS, Color.WHITE));
            } else {
                setLabel(entry.name);
                setAlpha(1f);
                loadIcon();
            }
        }

        void loadIcon() {
            AppCatalog.IconLookup lookup = catalog.lookupIcon(entry.key, entry.component, getResources(), true);
            icon.setImageDrawable(lookup.drawable != null ? lookup.drawable :
                    new WorkbenchIcon(WorkbenchIcon.Kind.APPS, Color.WHITE));
        }

        private boolean actions() {
            if (!current() || dragging) return false;
            cancelDrag();
            showActions(this, label.getText().toString(), pin.app);
            return true;
        }

        @SuppressLint("ClickableViewAccessibility") // View dispatches click/hold until movement takes over.
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (pin == null) return super.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                cancelDrag();
                if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) return actions();
                pressed = this;
                downX = event.getX();
                downY = event.getY();
            } else if (action == MotionEvent.ACTION_CANCEL) {
                cancelDrag();
                return super.onTouchEvent(event);
            } else if (pressed != this) return true;

            // Transform back to the layer so dragging also works on a scaled external display.
            float dx = event.getX() + getTranslationX() - downX;
            float dy = event.getY() + getTranslationY() - downY;
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging && movedBeyondSlop(dx, dy, slop)) {
                    cancelLongPress();
                    setPressed(false);
                    dragging = true;
                    setTranslationZ(px(2));
                }
                if (dragging) {
                    setTranslationX(dx);
                    setTranslationY(dy);
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP) {
                if (dragging) {
                    int local = index % grid.pageSize;
                    int column = local / grid.rows + Math.round((getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -dx : dx) / size.cellWidth);
                    int row = local % grid.rows + Math.round(dy / size.cellHeight);
                    int dest = column * grid.rows + row;
                    cancelDrag();
                    if (column >= 0 && row >= 0 && row < grid.rows && dest < grid.pageSize)
                        save(grid.move(index, page * grid.pageSize + dest));
                    return true;
                }
                pressed = null;
            }
            return super.onTouchEvent(event);
        }
    }

    void cancelDrag() {
        if (pressed != null) {
            pressed.cancelLongPress();
            pressed.setPressed(false);
            pressed.setTranslationX(0f);
            pressed.setTranslationY(0f);
            pressed.setTranslationZ(0f);
            pressed = null;
        }
        dragging = false;
    }
}
