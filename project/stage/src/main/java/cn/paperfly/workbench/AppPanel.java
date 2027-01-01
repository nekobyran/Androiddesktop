package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import cn.paperfly.workbench.model.AppPickerPreferences;
import cn.paperfly.workbench.model.AppTarget;
import cn.paperfly.workbench.model.DesktopShortcuts;
import cn.paperfly.workbench.model.WorkspaceCard;
import cn.paperfly.workbench.model.WorkspaceDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Searchable app library, shown in a local input dialog or inside the extended stage. */
final class AppPanel extends Dialog {
    static final int INK = WorkbenchUi.INK, MUTED = WorkbenchUi.MUTED, ACCENT = WorkbenchUi.ACCENT;
    static final int TILE = Color.rgb(52, 59, 69);
    private static final int STAR_GOLD = 0xfffbbf24;
    private static final int STAR_GOLD_INK = 0xff1a1404;

    private static final int VIEW_COMBO_CHIPS = 0;
    private static final int VIEW_COMBO_CARDS = 1;
    private static final int VIEW_RECENT_STRIP = 2;
    private static final int VIEW_DIVIDER = 3;
    private static final int VIEW_SECTION_HEADER = 4;
    private static final int VIEW_GRID_ROW = 5;
    private static final int VIEW_TYPE_COUNT = 6;

    static void applyIconClip(ImageView view) {
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View target, Outline outline) {
                int width = target.getWidth();
                int height = target.getHeight();
                if (width <= 0 || height <= 0) return;
                outline.setRoundRect(0, 0, width, height, AppPanelGeometry.iconCornerRadiusPx(width, height));
            }
        });
        view.setClipToOutline(true);
    }

    static final class Item {
        final int id, slot, cardCount, userId;
        final String component, name, key;
        final boolean primary, ready, failed;

        Item(int id, String component, String name, boolean primary, boolean ready, boolean failed,
             int slot, int cardCount) {
            this(id, component, name, primary, ready, failed, slot, cardCount, 0);
        }

        Item(int id, String component, String name, boolean primary, boolean ready, boolean failed,
             int slot, int cardCount, int userId) {
            this.id = id;
            this.slot = slot;
            this.cardCount = cardCount;
            this.component = component;
            this.name = name;
            this.userId = userId;
            key = userId + ":" + component;
            this.primary = primary;
            this.ready = ready;
            this.failed = failed;
        }
    }

    interface Host {
        List<Item> selected();
        void add(String component);
        default void add(String component, int userId) { add(component); }
        default boolean supportsClones() { return false; }
        void remove(int id);
        void move(int id, int delta);
        void select(int id);
    }

    private final Activity activity;
    private Context ui;
    private ExternalPickerSurface external;
    private Consumer<EditText> phoneSearch;
    private DialogInterface.OnDismissListener externalDismissed;
    private final Host host;
    private final Runnable confirmSelection;
    private Runnable onClose;
    private final AppCatalog catalog;
    private final LibraryRowAdapter libraryAdapter = new LibraryRowAdapter();
    private final SelectedAdapter selectedAdapter = new SelectedAdapter();
    private final WallpaperBackdrop backdrop = new WallpaperBackdrop();
    private final Drawable iconPlaceholder = new ColorDrawable(WorkbenchUi.FIELD);
    private final Map<String, Item> selectedByKey = new HashMap<>();
    private final Map<String, Item> selectedByUserPackage = new HashMap<>();
    private final List<AppCatalog.Entry> batchPicked = new ArrayList<>();
    private final Runnable applyPending = this::applyDirectoryUpdates;
    private final Runnable searchRecovery = this::runSearchRecovery;
    private final ViewTreeObserver.OnPreDrawListener timingDraw = this::reportDraw;
    private ViewTreeObserver.OnGlobalLayoutListener legacyHostLayoutListener;
    private final AppCatalog.Observer observer = new AppCatalog.Observer() {
        @Override public void directoryChanged(AppCatalog.Snapshot snapshot) {
            if (snapshot == directory && !orderDirty) return;
            pendingDirectory = snapshot;
            applyWhenIdle();
        }

        @Override public void iconChanged(String component) {
            refreshVisibleIcons(libraryList, component);
            refreshVisibleIcons(selectedList, component);
            if (batchSelecting) refreshMultiBarIcon(component);
        }

        @Override public void installDatesChanged() {
            if (activeListOrder() == AppListOrder.Mode.INSTALLED) {
                orderDirty = true;
                applyWhenIdle();
            }
        }
    };

    private PickerBackdrop hostBackdrop;
    private View boundedDim;
    private RecentEntry legacyRecents;
    private Supplier<List<String>> recentSource;
    private List<String> recent = Collections.emptyList();
    private List<WorkspaceDefinition> savedCombinations = Collections.emptyList();
    private Consumer<WorkspaceDefinition> openCombination;
    private Consumer<List<AppTarget>> batchAddCallback;
    private AppPickerPreferences pickerPrefs = AppPickerPreferences.DEFAULT;
    private Consumer<AppPickerPreferences> prefsCallback;

    private List<Item> selection = Collections.emptyList();
    private List<AppCatalog.Entry> ordered = Collections.emptyList();
    private final List<AppCatalog.Entry> filtered = new ArrayList<>();
    private AppPickerLayout.Plan<AppCatalog.Entry> plan = new AppPickerLayout.Plan<>(
            Collections.emptyList(), Collections.emptyMap(), false);
    private AppCatalog.Snapshot directory, pendingDirectory;
    private AppListOrder.Mode order = AppListOrder.Mode.NAME;

    private AppLetterIndex index;
    private String activeSection = "";
    private List<AppPickerLayout.Row<AppCatalog.Entry>> visibleRows = plan.rows;
    private LinearLayout box, heading, searchRow, multiBar, multiIconRow, editBody;
    private ScrollView editScroll;
    private View divider, doneAction;
    private EditText search;
    private ImageButton clearSearch, editIconButton;
    private ListView libraryList, selectedList;
    private TextView title, subtitle, empty, hint, status;
    private Button selectedTab, sortButton, multiButton, editTextButton, resetEditButton, doneEditButton, multiConfirmButton;
    private PopupWindow sortPopup;

    private boolean workbenchPicker, phoneLandscape, portrait, keyboardVisible;
    private boolean managing, editing, starEditing, batchSelecting;
    private boolean compact, pinning, bounded, folder, observed, desktopPins;
    private String replacement;
    private boolean replacementAny;
    private String windowToReplace;
    private Set<String> occupiedApps;
    private boolean pointerHeld, listMoving, flinging, gridUsed, orderDirty;
    private boolean lostWindowFocus, sortMenuOpen, searchRecoveryAttempted;
    private int lastWidth, lastHeight, columns = 4;
    private long shownAt;
    private boolean reportedWindow, reportedItems, reportedIcons;

    AppPanel(Activity activity, Host host) { this(activity, host, null); }

    AppPanel(Activity activity, Host host, Runnable confirmSelection) {
        super(activity, R.style.AppDrawerTheme);
        this.activity = activity;
        ui = activity;
        this.host = host;
        this.confirmSelection = confirmSelection;
        catalog = AppCatalog.get(activity);
    }

    void onExternalStage(FrameLayout stage, Context displayContext, int densityDpi, Consumer<EditText> phoneSearch) {
        external = new ExternalPickerSurface(stage, displayContext, densityDpi);
        this.phoneSearch = phoneSearch;
        ui = external.context;
    }

    boolean inHost() { return external != null; }

    static AppPanel desktopShortcuts(Activity activity, DesktopShortcuts current, Consumer<List<AppTarget>> commit) {
        List<Item> pinned = new ArrayList<>();
        for (DesktopShortcuts.Pin pin : current.pins) {
            AppTarget app = pin.app;
            int index = pinned.size();
            pinned.add(new Item(index, app.component, app.packageName, false, false, false,
                    index, current.pins.size(), app.userId));
        }
        AppPanel picker = new AppPanel(activity, new Host() {
            @Override public List<Item> selected() { return pinned; }
            @Override public boolean supportsClones() { return true; }
            @Override public void add(String component) {}
            @Override public void remove(int id) {}
            @Override public void move(int id, int delta) {}
            @Override public void select(int id) {}
        }).forPins().withBatchAdd(commit);
        picker.workbenchPicker = true;
        picker.desktopPins = true;
        picker.batchSelecting = true;
        return picker;
    }

    AppPanel forPins() {
        pinning = true;
        bounded();
        order = AppListOrder.Mode.NAME;
        return this;
    }

    AppPanel onClose(Runnable action) {
        onClose = action;
        return this;
    }

    AppPanel forWorkbench(Supplier<List<String>> recentComponents) {
        workbenchPicker = true;
        return bounded().recentApps(recentComponents);
    }

    AppPanel forFolder() {
        folder = true;
        return bounded();
    }

    AppPanel recentApps(Supplier<List<String>> recentComponents) {
        recentSource = recentComponents;
        return this;
    }

    AppPanel replacing(String card) {
        replacement = card;
        return this;
    }

    AppPanel replacingAny() {
        replacementAny = true;
        return this;
    }

    AppPanel replacingWindow(String name, AppTarget[] members) {
        windowToReplace = name;
        occupiedApps = new HashSet<>();
        for (AppTarget app : members) occupiedApps.add(app.userId + ":" + app.packageName);
        return this;
    }

    AppPanel withPreferences(AppPickerPreferences initial, Consumer<AppPickerPreferences> onChanged) {
        pickerPrefs = initial == null ? AppPickerPreferences.DEFAULT : initial;
        prefsCallback = onChanged;
        return this;
    }

    AppPanel withSavedCombinations(List<WorkspaceDefinition> initial, Consumer<WorkspaceDefinition> onOpen) {
        savedCombinations = initial == null ? Collections.emptyList() : new ArrayList<>(initial);
        openCombination = onOpen;
        return this;
    }

    AppPanel withBatchAdd(Consumer<List<AppTarget>> onAddBatch) {
        batchAddCallback = onAddBatch;
        return this;
    }

    void updateSavedCombinations(List<WorkspaceDefinition> updated) {
        List<WorkspaceDefinition> next = updated == null ? Collections.emptyList() : new ArrayList<>(updated);
        if (savedCombinations.equals(next)) return;
        savedCombinations = next;
        if (isShowing() && showCustomSections() && !managing && !editing && !starEditing) {
            rebuildPlan(true);
        }
    }
    private AppPanel bounded() {
        getContext().getTheme().applyStyle(R.style.BoundedAppPickerTheme, true);
        bounded = true;
        order = AppListOrder.Mode.RECENT;
        return this;
    }

    private boolean choosing() { return confirmSelection != null; }

    private boolean showCustomSections() {
        return workbenchPicker && bounded && replacement == null && !replacementAny && windowToReplace == null && !choosing() && prefsCallback != null;
    }

    private boolean canCustomize() { return showCustomSections(); }

    private boolean canToggleMultiSelect() {
        return !desktopPins && workbenchPicker && bounded && batchAddCallback != null && replacement == null && !replacementAny && windowToReplace == null && !choosing();
    }

    private AppListOrder.Mode activeListOrder() {
        if (starEditing) return AppListOrder.Mode.NAME;
        if (showCustomSections()) return AppPickerLayout.toListOrderMode(pickerPrefs.effectiveSortOrder());
        return order;
    }

    private AppPickerPreferences.GridDensity activeGridDensity() {
        return showCustomSections() ? pickerPrefs.gridDensity : AppPickerPreferences.GridDensity.STANDARD;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        box = new LinearLayout(ui) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) pointerHeld = true;
                boolean handled = super.dispatchTouchEvent(event);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                        || (action == MotionEvent.ACTION_DOWN && !handled)) {
                    pointerHeld = false;
                    applyWhenIdle();
                }
                return handled;
            }
        };
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(bounded ? 14 : 28), dp(14), dp(bounded ? 14 : 28), dp(12));
        box.setFocusableInTouchMode(true);

        buildHeader();
        if (windowToReplace != null && selectedTab != null) selectedTab.setVisibility(View.GONE);
        if (bounded) {
            divider = new View(ui);
            divider.setBackgroundColor(0x16ffffff);
            LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
            dividerLp.topMargin = dp(10);
            box.addView(divider, dividerLp);
        }

        addSearchControls();

        status = text("", 12, MUTED);
        status.setPadding(dp(4), dp(6), dp(4), 0);
        status.setVisibility(View.GONE);
        box.addView(status);

        FrameLayout contents = new FrameLayout(ui);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(-1, 0, 1);
        contentLp.topMargin = dp(bounded ? 8 : 16);
        box.addView(contents, contentLp);

        libraryList = new ListView(ui) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                // Local coordinates remain valid even with external aspect correction.
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) gridUsed = true;
                return super.dispatchTouchEvent(event);
            }
        };
        libraryList.setDivider(new ColorDrawable(Color.TRANSPARENT));
        libraryList.setDividerHeight(0);
        libraryList.setClipToPadding(false);
        libraryList.setVerticalScrollBarEnabled(!bounded);
        libraryList.setVerticalFadingEdgeEnabled(true);
        libraryList.setFadingEdgeLength(dp(18));
        libraryList.setSelector(new ColorDrawable(Color.TRANSPARENT));
        libraryList.setAdapter(libraryAdapter);
        libraryList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView list, int state) {
                listMoving = state != SCROLL_STATE_IDLE;
                flinging = state == SCROLL_STATE_FLING;
                if (listMoving) gridUsed = true;
                else {
                    rebindVisibleRowIcons(libraryList);
                    applyWhenIdle();
                }
            }
            @Override public void onScroll(AbsListView list, int first, int visible, int count) {}
        });
        contents.addView(libraryList, new FrameLayout.LayoutParams(-1, -1));

        contents.setMotionEventSplittingEnabled(false);
        index = new AppLetterIndex(contents, section -> {
            gridUsed = true;
            activeSection = section;
            visibleRows = plan.rowsFor(section);
            libraryAdapter.notifyDataSetChanged();
            libraryList.setSelection(0);
        });

        selectedList = new ListView(ui);
        selectedList.setVerticalScrollBarEnabled(!bounded);
        selectedList.setDivider(new ColorDrawable(Color.TRANSPARENT));
        selectedList.setDividerHeight(dp(bounded ? 6 : 8));
        selectedList.setAdapter(selectedAdapter);
        contents.addView(selectedList, new FrameLayout.LayoutParams(-1, -1));

        editScroll = new ScrollView(ui);
        editScroll.setVerticalScrollBarEnabled(false);
        editScroll.setVisibility(View.GONE);
        editBody = WorkbenchUi.column(ui);
        editBody.setPadding(0, dp(2), 0, dp(8));
        editScroll.addView(editBody, new FrameLayout.LayoutParams(-1, -2));
        contents.addView(editScroll, new FrameLayout.LayoutParams(-1, -1));

        empty = text("正在读取应用…", 14, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        contents.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        buildMultiBar();

        hint = text("", bounded ? 12 : 11, MUTED);
        hint.setPadding(dp(bounded ? 4 : 0), dp(bounded ? 8 : 5), 0, 0);
        box.addView(hint);

        if (inHost()) {
            box.setBackground(WorkbenchUi.panel(ui, 24));
            box.setClipToOutline(true);
            search.setShowSoftInputOnFocus(false);
            // EditText can consume the first tap for focus. Ignore focus restored by sorting,
            // a physical keyboard or a manual text submission from the companion.
            search.setOnFocusChangeListener((v, focused) -> {
                if (focused && pointerHeld) v.callOnClick();
            });
            external.bind(box, this::dismiss, this::fitVisibleArea);
        } else {
            configureWindow();
            box.getViewTreeObserver().addOnGlobalLayoutListener(this::fitVisibleArea);
        }
        AppCatalog.Snapshot initial = catalog.current();
        if (initial != null && !initial.entries.isEmpty()) {
            directory = initial;
            if (activeListOrder() == AppListOrder.Mode.INSTALLED) catalog.loadInstallDates();
            ordered = AppListOrder.sorted(directory.entries, activeListOrder(), recent, catalog.installDates());
        }
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (inHost()) external.dismissSort();
                if (clearSearch != null) clearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                filter(false);
            }
            public void afterTextChanged(android.text.Editable e) {}
        });
        syncModeViews();
        if (!ordered.isEmpty()) filter(false);
        box.requestFocus();
    }

    private void buildHeader() {
        heading = row();
        LinearLayout words = new LinearLayout(ui);
        words.setOrientation(LinearLayout.VERTICAL);
        title = bounded ? WorkbenchUi.text(ui, "", 17, INK) : text("", 28, INK);
        title.setTypeface(bounded ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT_BOLD);
        title.setAccessibilityHeading(true);
        if (bounded) {
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            words.setPaddingRelative(dp(2), 0, 0, 0);
        }
        words.addView(title);
        if (!bounded) {
            subtitle = text("", 12, MUTED);
            words.addView(subtitle);
        }
        heading.addView(words, new LinearLayout.LayoutParams(0, -2, 1));

        selectedTab = bounded ? compactHeaderPill("已加入", false) : action("已加入", INK);
        selectedTab.setOnClickListener(v -> enterManaging(!managing));
        LinearLayout.LayoutParams selectedSpace = bounded
                ? headerPillParams(6)
                : new LinearLayout.LayoutParams(dp(90), dp(48));
        heading.addView(selectedTab, selectedSpace);

        if (bounded) {
            multiButton = compactHeaderPill("多选", false);
            multiButton.setOnClickListener(v -> toggleBatchSelecting());
            heading.addView(multiButton, headerPillParams(6));

            editTextButton = compactHeaderPill("编辑", false);
            editTextButton.setOnClickListener(v -> enterEditing(true));
            heading.addView(editTextButton, headerPillParams(6));

            editIconButton = WorkbenchUi.iconButton(ui, WorkbenchIcon.Kind.RENAME, "自定义添加页");
            editIconButton.setPadding(dp(8), dp(8), dp(8), dp(8));
            editIconButton.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.GROUP, WorkbenchUi.LINE, 17));
            editIconButton.setOnClickListener(v -> enterEditing(true));
            LinearLayout.LayoutParams editIconLp = new LinearLayout.LayoutParams(dp(34), dp(34));
            editIconLp.setMarginStart(dp(6));
            heading.addView(editIconButton, editIconLp);

            resetEditButton = compactHeaderPill("重置", false);
            resetEditButton.setOnClickListener(v -> {
                boolean hadFavorites = !pickerPrefs.favoriteApps.isEmpty();
                updatePreferences(pickerPrefs.resetLayoutKeepingFavorites());
                rebuildEditView();
                Toast.makeText(activity, hadFavorites ? "已恢复推荐布局（已保留收藏）" : "已恢复推荐布局",
                        Toast.LENGTH_SHORT).show();
            });
            heading.addView(resetEditButton, headerPillParams(6));

            doneEditButton = compactHeaderPill("完成", true);
            doneEditButton.setOnClickListener(v -> {
                if (starEditing) exitStarEditing();
                else enterEditing(false);
            });
            heading.addView(doneEditButton, headerPillParams(6));
        }

        doneAction = headerAction();
        LinearLayout.LayoutParams doneSpace = bounded
                ? new LinearLayout.LayoutParams(choosing() ? -2 : dp(34), dp(34))
                : new LinearLayout.LayoutParams(dp(58), dp(48));
        if (bounded) doneSpace.setMarginStart(dp(6));
        heading.addView(doneAction, doneSpace);
        heading.setMinimumHeight(dp(bounded ? 38 : 72));
        box.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private Button compactHeaderPill(String label, boolean primary) {
        Button button = WorkbenchUi.button(ui, label, primary);
        button.setTextSize(12);
        button.setSingleLine(true);
        button.setMinHeight(dp(34));
        button.setMinimumHeight(dp(34));
        button.setPaddingRelative(dp(11), 0, dp(11), 0);
        button.setBackground(primary
                ? WorkbenchUi.touch(ui, ACCENT, 17)
                : WorkbenchUi.touchBorder(ui, WorkbenchUi.GROUP, WorkbenchUi.LINE, 17));
        return button;
    }

    private LinearLayout.LayoutParams headerPillParams(int startMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(34));
        lp.setMarginStart(dp(startMarginDp));
        return lp;
    }

    private void buildMultiBar() {
        multiBar = row();
        multiBar.setPadding(dp(4), dp(8), dp(2), dp(2));
        multiBar.setVisibility(View.GONE);
        HorizontalScrollView scroll = new HorizontalScrollView(ui);
        scroll.setHorizontalScrollBarEnabled(false);
        multiIconRow = row();
        scroll.addView(multiIconRow, new FrameLayout.LayoutParams(-2, -2));
        multiBar.addView(scroll, new LinearLayout.LayoutParams(0, dp(34), 1));

        multiConfirmButton = WorkbenchUi.button(ui, "加入工作台", true);
        multiConfirmButton.setTextSize(12);
        multiConfirmButton.setSingleLine(true);
        multiConfirmButton.setMinHeight(dp(36));
        multiConfirmButton.setMinimumHeight(dp(36));
        multiConfirmButton.setPaddingRelative(dp(14), 0, dp(14), 0);
        multiConfirmButton.setBackground(WorkbenchUi.touch(ui, ACCENT, 18));
        multiConfirmButton.setOnClickListener(v -> commitBatchSelection());
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(-2, dp(36));
        ctaLp.setMarginStart(dp(8));
        multiBar.addView(multiConfirmButton, ctaLp);
        box.addView(multiBar, new LinearLayout.LayoutParams(-1, -2));
    }

    private View headerAction() {
        View done;
        if (bounded && !choosing()) {
            ImageButton close = WorkbenchUi.iconButton(ui, WorkbenchIcon.Kind.CLOSE, "关闭");
            close.setPadding(dp(9), dp(9), dp(9), dp(9));
            close.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.GROUP, WorkbenchUi.LINE, 17));
            done = close;
        } else if (bounded) {
            Button confirm = WorkbenchUi.button(ui, "选好了", true);
            confirm.setTextSize(12);
            confirm.setMinHeight(dp(34));
            confirm.setMinimumHeight(dp(34));
            confirm.setPaddingRelative(dp(14), 0, dp(14), 0);
            confirm.setBackground(WorkbenchUi.touch(ui, ACCENT, 17));
            done = confirm;
        } else {
            done = action(choosing() ? "选好了" : "完成", ACCENT);
        }
        done.setOnClickListener(v -> {
            if (choosing() && host.selected().isEmpty()) {
                Toast.makeText(activity, "至少选择一个应用", Toast.LENGTH_SHORT).show();
                return;
            }
            Runnable closeAction = onClose;
            dismiss();
            if (choosing()) confirmSelection.run();
            else if (closeAction != null && activity.getWindow() != null) {
                activity.getWindow().getDecorView().post(closeAction);
            }
        });
        return done;
    }

    private void addSearchControls() {
        searchRow = row();
        search = new EditText(ui);
        search.setSingleLine();
        search.setTextSize(bounded ? 14 : 15);
        search.setTextColor(INK);
        search.setHintTextColor(MUTED);
        search.setHint(bounded ? "搜索应用、拼音" : "搜索应用 · 支持拼音");
        search.setContentDescription("搜索应用");
        if (bounded) {
            LinearLayout field = row();
            field.setPaddingRelative(dp(12), 0, dp(6), 0);
            field.setBackground(WorkbenchUi.field(ui, 20));
            field.addView(WorkbenchUi.icon(ui, WorkbenchIcon.Kind.SEARCH, MUTED),
                    new LinearLayout.LayoutParams(dp(16), dp(16)));
            search.setPaddingRelative(dp(8), 0, dp(4), 0);
            search.setBackground(null);
            field.addView(search, new LinearLayout.LayoutParams(0, -1, 1));
            clearSearch = new ImageButton(ui);
            clearSearch.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, MUTED));
            clearSearch.setScaleType(ImageView.ScaleType.FIT_CENTER);
            clearSearch.setPadding(dp(8), dp(8), dp(8), dp(8));
            clearSearch.setBackground(WorkbenchUi.touch(ui, 0, 15));
            clearSearch.setContentDescription("清除搜索");
            clearSearch.setVisibility(View.GONE);
            clearSearch.setOnClickListener(v -> search.setText(""));
            field.addView(clearSearch, new LinearLayout.LayoutParams(dp(30), dp(30)));
            searchRow.addView(field, new LinearLayout.LayoutParams(0, dp(40), 1));
            sortButton = WorkbenchUi.button(ui, "", false);
            sortButton.setTextSize(12);
            sortButton.setSingleLine(true);
            sortButton.setMinHeight(dp(40));
            sortButton.setMinimumHeight(dp(40));
            sortButton.setPaddingRelative(dp(11), 0, dp(9), 0);
            sortButton.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 20));
            Drawable chevron = new WorkbenchIcon(WorkbenchIcon.Kind.CHEVRON_DOWN, MUTED);
            chevron.setBounds(0, 0, dp(14), dp(14));
            sortButton.setCompoundDrawablesRelative(null, null, chevron, null);
            sortButton.setCompoundDrawablePadding(dp(3));
        } else {
            search.setPadding(dp(12), 0, dp(12), 0);
            search.setBackground(round(0x30ffffff, 15));
            searchRow.addView(search, new LinearLayout.LayoutParams(0, dp(44), 1));
            sortButton = action("", INK);
        }
        sortButton.setOnClickListener(this::showSortChoices);
        LinearLayout.LayoutParams sortSpace = bounded
                ? new LinearLayout.LayoutParams(-2, dp(40))
                : new LinearLayout.LayoutParams(dp(104), dp(48));
        sortSpace.setMarginStart(dp(bounded ? 8 : 6));
        searchRow.addView(sortButton, sortSpace);
        LinearLayout.LayoutParams searchRowLp = new LinearLayout.LayoutParams(-1, -2);
        if (bounded) searchRowLp.topMargin = dp(10);
        box.addView(searchRow, searchRowLp);
        updateSortButton();
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (bounded) {
            box.setBackground(WorkbenchUi.glass(ui, 24));
            box.setClipToOutline(true);
            setContentView(box);
            setCanceledOnTouchOutside(true);
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setGravity(Gravity.CENTER);
            Rect bounds = WindowCompat.currentWindowBounds(activity);
            WindowInsets hostMetricsInsets = WindowCompat.currentWindowInsets(activity, activity.getWindow().getDecorView());
            Insets safe = WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(hostMetricsInsets);
            layoutPanel(bounds.width(), bounds.height(), safe, 0, false);
            return;
        }
        InsetBackdropHost backgroundHost = new InsetBackdropHost(activity);
        backgroundHost.avoidIme();
        backgroundHost.scene.addView(box, new FrameLayout.LayoutParams(-1, -1));
        setContentView(backgroundHost);
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setNavigationBarDividerColor(Color.TRANSPARENT);
        window.setStatusBarContrastEnforced(false);
        window.setNavigationBarContrastEnforced(false);
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        WindowManager.LayoutParams attrs = window.getAttributes();
        // The full-screen picker uses white status icons. Let its existing
        // backdrop reach the cutout, while InsetBackdropHost keeps controls clear.
        attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        WindowCompat.clearFitInsetsTypes(attrs);
        window.setAttributes(attrs);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        backdrop.apply(window, activity.getWindowManager(), backgroundHost, true);
    }

    @Override public boolean isShowing() {
        return inHost() ? external.isShowing() : super.isShowing();
    }

    @Override public void setOnDismissListener(DialogInterface.OnDismissListener listener) {
        if (inHost()) externalDismissed = listener;
        else super.setOnDismissListener(listener);
    }

    @Override public void show() {
        if (isShowing()) return;
        shownAt = BuildConfig.DEBUG ? SystemClock.uptimeMillis() : 0;
        reportedWindow = false;
        reportedItems = false;
        reportedIcons = false;
        if (!bounded) hostBackdrop = new PickerBackdrop(activity);
        boolean deferFocus = false;
        boolean hostBarsHidden = false;
        int hostAppearance = 0;
        if (bounded && !inHost()) {
            Window hostWindow = activity.getWindow();
            hostBarsHidden = WindowCompat.areSystemBarsHidden(hostWindow);
            hostAppearance = WindowCompat.readSystemBarsAppearance(hostWindow);
            if (hostBarsHidden && getWindow() != null) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                deferFocus = true;
            }
        }
        try {
            if (recentSource != null) recent = new ArrayList<>(recentSource.get());
            if (inHost()) {
                create();
                external.show(this::onBackPressed);
                phoneSearch.accept(searchRow.getVisibility() == View.VISIBLE ? search : null);
            } else {
                super.show();
            }
            if (!bounded) {
                getWindow().setLayout(-1, -1);
                WindowCompat.setSystemBarsAppearance(getWindow(), false, false);
            } else if (!inHost()) {
                if (hostBarsHidden) {
                    WindowCompat.setSystemBarsVisible(getWindow(), false);
                } else {
                    WindowCompat.applySystemBarsAppearance(getWindow(), hostAppearance);
                }
                if (deferFocus) {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
                }
                attachBoundedDim();
                box.setAlpha(0f);
                box.setTranslationY(dp(5));
                box.animate().alpha(1f).translationY(0f).setDuration(165)
                        .setInterpolator(new DecelerateInterpolator()).start();
            }
            fitVisibleArea();
            if (!inHost() && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R
                    && legacyHostLayoutListener == null
                    && activity.getWindow() != null) {
                legacyHostLayoutListener = this::fitVisibleArea;
                activity.getWindow().getDecorView().getViewTreeObserver()
                        .addOnGlobalLayoutListener(legacyHostLayoutListener);
            }
            observed = true;
            catalog.observe(observer, host.supportsClones());
            if ((activeListOrder() == AppListOrder.Mode.RECENT || showCustomSections()) && recentSource == null) {
                loadLegacyRecents();
            }
            if (BuildConfig.DEBUG) box.getViewTreeObserver().addOnPreDrawListener(timingDraw);
        } catch (RuntimeException error) {
            if (deferFocus && getWindow() != null) {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            }
            dismiss();
            throw error;
        }
    }

    private void fitVisibleArea() {
        if (!isShowing() || search == null) return;
        if (inHost()) {
            int width = external.stage.getWidth(), height = external.stage.getHeight();
            if (width > 0 && height > 0) layoutPanel(width, height, Insets.NONE, 0, false);
            return;
        }
        if (getWindow() == null || activity.getWindow() == null) return;
        Rect bounds = WindowCompat.currentWindowBounds(activity);
        int width = bounds.width();
        int height = bounds.height();
        WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
        View hostDecor = activity.getWindow().getDecorView();
        WindowInsets hostMetricsInsets = WindowCompat.currentWindowInsets(activity, hostDecor);
        Insets safe = WindowCompat.systemBarsAndCutoutInsetsIgnoringVisibility(hostMetricsInsets);
        int keyboardBottom = WindowCompat.imeInsets(hostMetricsInsets, hostDecor).bottom;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            keyboardBottom = Math.max(keyboardBottom, WindowCompat.imeInsets(insets).bottom);
        }
        boolean keyboard = keyboardBottom > safe.bottom || WindowCompat.isImeVisible(insets, hostDecor);
        layoutPanel(width, height, safe, keyboardBottom, keyboard);
    }

    private void layoutPanel(int width, int height, Insets safe, int keyboardBottom, boolean keyboard) {
        int panelWidth = width;
        int panelHeight = height;
        float density = ui.getResources().getDisplayMetrics().density;
        float fontScale = ui.getResources().getConfiguration().fontScale;
        boolean landscape = workbenchPicker && AppPanelGeometry.isPhoneLandscape(width, height, density);
        if (bounded) {
            int safeWidth = width - safe.left - safe.right;
            int safeHeight = height - safe.top - safe.bottom;
            int availableHeight = height - safe.top - Math.max(safe.bottom, keyboardBottom);
            panelWidth = AppPanelGeometry.width(safeWidth, safeHeight, dp(840), density);
            panelHeight = landscape
                    ? AppPanelGeometry.landscapePhoneHeight(availableHeight, dp(16))
                    : AppPanelGeometry.height(safeHeight, availableHeight, dp(16),
                            AppPanelGeometry.isPhonePortrait(safeWidth, safeHeight, density));
            if (phoneLandscape != landscape) {
                box.setPadding(dp(14), dp(landscape ? 6 : 14), dp(14), dp(landscape ? 6 : 12));
                divider.setVisibility(landscape ? View.GONE : View.VISIBLE);
            }
            if (workbenchPicker && (panelWidth != lastWidth || landscape != phoneLandscape)) {
                setInlineSearch(landscape && AppPanelGeometry.fitsInlineSearch(panelWidth, density, fontScale));
            }
            phoneLandscape = landscape;
        }
        if (subtitle != null) subtitle.setVisibility(keyboard ? View.GONE : View.VISIBLE);
        boolean compactTiles = keyboard || landscape;
        boolean densityChanged = false;
        if (compact != compactTiles) {
            compact = compactTiles;
            densityChanged = true;
        }
        keyboardVisible = keyboard;
        updateHintVisibility();
        portrait = width < height;
        int newColumns = computeColumns(panelWidth, portrait, density);
        if (panelWidth != lastWidth || panelHeight != lastHeight || newColumns != columns) {
            lastWidth = panelWidth;
            lastHeight = panelHeight;
            boolean colsChanged = newColumns != columns;
            columns = newColumns;
            syncHeaderButtons(panelWidth, density, fontScale);
            if (colsChanged || densityChanged) rebuildPlan(true);
            if (inHost()) external.place(panelWidth, panelHeight);
            else getWindow().setLayout(bounded ? panelWidth : -1, bounded ? panelHeight : -1);
        } else if (densityChanged) {
            libraryAdapter.notifyDataSetChanged();
        }
    }

    private int computeColumns(int panelWidth, boolean portrait, float density) {
        if (!bounded) return Math.max(3, Math.min(10, (panelWidth - dp(78)) / dp(100)));
        int contentWidth = Math.max(1, panelWidth - box.getPaddingLeft() - box.getPaddingRight());
        return AppPanelGeometry.columns(contentWidth, density, portrait, activeGridDensity());
    }

    private void syncHeaderButtons(int panelWidth, float density, float fontScale) {
        if (!bounded) return;
        boolean normal = !managing && !editing && !starEditing;
        selectedTab.setVisibility((normal || managing) && !batchSelecting && windowToReplace == null ? View.VISIBLE : View.GONE);
        multiButton.setVisibility(normal && canToggleMultiSelect() ? View.VISIBLE : View.GONE);
        boolean showEdit = normal && !batchSelecting && canCustomize();
        boolean useTextEdit = showEdit && AppPanelGeometry.fitsHeaderEditLabel(panelWidth, density, fontScale);
        editTextButton.setVisibility(useTextEdit ? View.VISIBLE : View.GONE);
        editIconButton.setVisibility(showEdit && !useTextEdit ? View.VISIBLE : View.GONE);
        resetEditButton.setVisibility(editing && !starEditing ? View.VISIBLE : View.GONE);
        doneEditButton.setVisibility(editing || starEditing ? View.VISIBLE : View.GONE);
        doneEditButton.setText(starEditing ? "返回编辑" : "完成");
        doneAction.setVisibility(editing || starEditing ? View.GONE : View.VISIBLE);

        if (batchSelecting) {
            multiButton.setText("退出多选");
            multiButton.setTextColor(WorkbenchUi.ON_ACCENT);
            multiButton.setBackground(WorkbenchUi.touch(ui, ACCENT, 17));
        } else {
            multiButton.setText("多选");
            multiButton.setTextColor(INK);
            multiButton.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.GROUP, WorkbenchUi.LINE, 17));
        }
    }

    private void setInlineSearch(boolean inline) {
        if (inline == (searchRow.getParent() == heading)) return;
        boolean focused = search.hasFocus();
        ((ViewGroup) searchRow.getParent()).removeView(searchRow);
        if (inline) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 3);
            params.setMarginStart(dp(8));
            heading.addView(searchRow, 1, params);
        } else {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(10);
            box.addView(searchRow, box.indexOfChild(divider) + 1, params);
        }
        if (focused) search.requestFocus();
    }

    @Override public void dismiss() {
        dismissSortPopup();
        if (observed) {
            catalog.removeObserver(observer);
            observed = false;
        }
        if (legacyRecents != null) {
            legacyRecents.close();
            legacyRecents = null;
        }
        if (box != null) {
            box.animate().cancel();
            box.removeCallbacks(applyPending);
            box.removeCallbacks(searchRecovery);
            if (BuildConfig.DEBUG) box.getViewTreeObserver().removeOnPreDrawListener(timingDraw);
        }
        lostWindowFocus = false;
        sortMenuOpen = false;
        searchRecoveryAttempted = false;
        if (legacyHostLayoutListener != null && activity.getWindow() != null) {
            ViewTreeObserver observer = activity.getWindow().getDecorView().getViewTreeObserver();
            if (observer.isAlive()) observer.removeOnGlobalLayoutListener(legacyHostLayoutListener);
            legacyHostLayoutListener = null;
        }
        if (hostBackdrop != null) {
            hostBackdrop.close();
            hostBackdrop = null;
        }
        detachBoundedDim();
        backdrop.close();
        if (inHost()) {
            if (!isShowing()) return;
            phoneSearch.accept(null);
            external.dismiss();
            if (externalDismissed != null) externalDismissed.onDismiss(this);
        } else {
            super.dismiss();
        }
    }

    private void attachBoundedDim() {
        if (boundedDim != null) return;
        ViewGroup hostContent = activity.findViewById(android.R.id.content);
        if (hostContent == null) return;
        View scrim = new View(ui);
        scrim.setBackgroundColor(0x2e080a0e);
        scrim.setTranslationZ(dp(90));
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // A replacement comes directly from the dimmed window menu.
        if (windowToReplace == null) scrim.setAlpha(0f);
        hostContent.addView(scrim, new ViewGroup.LayoutParams(-1, -1));
        if (windowToReplace == null) {
            scrim.animate().alpha(1f).setDuration(150).setInterpolator(new DecelerateInterpolator()).start();
        }
        boundedDim = scrim;
    }

    private void detachBoundedDim() {
        View scrim = boundedDim;
        boundedDim = null;
        if (scrim == null) return;
        scrim.animate().cancel();
        if (!(scrim.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) scrim.getParent();
        if (!scrim.isAttachedToWindow() || activity.isFinishing() || activity.isDestroyed()) {
            parent.removeView(scrim);
            return;
        }
        scrim.animate().alpha(0f).setDuration(115).withEndAction(() -> parent.removeView(scrim)).start();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!isShowing() || inHost()) return;
        if (!hasFocus) {
            if (sortPopup == null && !sortMenuOpen) lostWindowFocus = true;
        } else if (lostWindowFocus) {
            lostWindowFocus = false;
            catalog.refreshIfNeeded(host.supportsClones());
        }
    }

    @Override public void onBackPressed() {
        if (dismissSortPopup()) return;
        if (!inHost() && search != null && activity.getWindow() != null
                && WindowCompat.isImeVisible(search.getRootWindowInsets(), activity.getWindow().getDecorView())) {
            hideKeyboard();
            return;
        }
        if (starEditing) { exitStarEditing(); return; }
        if (editing) { enterEditing(false); return; }
        if (managing) { enterManaging(false); return; }
        if (batchSelecting && !desktopPins) { toggleBatchSelecting(); return; }
        Runnable closeAction = onClose;
        if (inHost()) dismiss();
        else super.onBackPressed();
        if (!choosing() && closeAction != null && activity.getWindow() != null) {
            activity.getWindow().getDecorView().post(closeAction);
        }
    }

    private void hideKeyboard() {
        if (search == null) return;
        if (!inHost()) {
            InputMethodManager input = activity.getSystemService(InputMethodManager.class);
            if (input != null) input.hideSoftInputFromWindow(search.getWindowToken(), 0);
        }
        search.clearFocus();
        if (box != null) box.requestFocus();
    }

    boolean inputSearchText(String text) {
        if (!inHost() || !isShowing() || !search.isShown()) return false;
        external.insertText(search, text);
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && libraryList != null && libraryList.hasFocus()) gridUsed = true;
        if (inHost()) {
            external.dispatchKey(event, search);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    void refreshRecents() {
        if (recentSource == null || gridUsed) return;
        boolean needsRecent = activeListOrder() == AppListOrder.Mode.RECENT
                || (showCustomSections() && pickerPrefs.isSectionEnabled(AppPickerPreferences.Section.RECENT));
        if (!needsRecent) return;
        List<String> updated = recentSource.get();
        if (recent.equals(updated)) return;
        recent = new ArrayList<>(updated);
        orderDirty = true;
        applyWhenIdle();
    }

    private void loadLegacyRecents() {
        if (recentSource != null || legacyRecents != null) return;
        legacyRecents = new RecentEntry();
        legacyRecents.load(apps -> {
            if (!isShowing()) return;
            recent = apps;
            if (gridUsed) return;
            orderDirty = true;
            applyWhenIdle();
        }, error -> {});
    }

    private void showSortChoices(View anchor) {
        if (bounded) {
            showBoundedSortChoices(anchor);
            return;
        }
        PopupMenu choices = new PopupMenu(activity, anchor);
        AppListOrder.Mode[] modes = AppListOrder.Mode.values();
        AppListOrder.Mode current = activeListOrder();
        for (int i = 0; i < modes.length; i++) {
            choices.getMenu().add(0, i, i, modes[i].label).setChecked(current == modes[i]);
        }
        choices.getMenu().setGroupCheckable(0, true, true);
        choices.setOnMenuItemClickListener(item -> {
            selectOrder(modes[item.getItemId()]);
            return true;
        });
        choices.setOnDismissListener(menu -> sortMenuOpen = false);
        sortMenuOpen = true;
        choices.show();
    }

    private void showBoundedSortChoices(View anchor) {
        if (sortPopup != null) return;
        LinearLayout rows = WorkbenchUi.column(ui);
        rows.setPadding(dp(4), dp(4), dp(4), dp(4));
        rows.setAccessibilityPaneTitle("应用排序");
        AppListOrder.Mode current = activeListOrder();
        for (AppListOrder.Mode mode : AppListOrder.Mode.values()) {
            boolean selected = mode == current;
            LinearLayout row = WorkbenchUi.menuRow(ui, null, mode.label, false);
            if (selected) {
                row.setBackground(WorkbenchUi.touch(ui, WorkbenchUi.FIELD, 10));
                row.setSelected(true);
                row.addView(WorkbenchUi.icon(ui, WorkbenchIcon.Kind.CHECK, ACCENT),
                        new LinearLayout.LayoutParams(dp(18), dp(18)));
            }
            row.setOnClickListener(v -> {
                dismissSortPopup();
                selectOrder(mode);
            });
            rows.addView(row, new LinearLayout.LayoutParams(-1, dp(48)));
        }

        int width = Math.min(dp(184), box.getWidth() - box.getPaddingLeft() - box.getPaddingRight());
        if (inHost()) {
            external.showSort(anchor, rows, width);
            return;
        }
        PopupWindow popup = new PopupWindow(rows, width, -2, true);
        popup.setBackgroundDrawable(WorkbenchUi.panel(ui, 16));
        popup.setElevation(dp(10));
        popup.setOutsideTouchable(true);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        popup.setOnDismissListener(() -> sortPopup = null);
        sortPopup = popup;
        popup.showAsDropDown(anchor, 0, dp(6), Gravity.END);
    }

    private boolean dismissSortPopup() {
        if (inHost()) return external.dismissSort();
        if (sortPopup == null) return false;
        sortPopup.dismiss();
        return true;
    }

    private void selectOrder(AppListOrder.Mode mode) {
        order = mode;
        if (showCustomSections()) {
            updatePreferences(pickerPrefs.withSortOrder(AppPickerLayout.fromListOrderMode(mode)));
        }
        gridUsed = false;
        if (recentSource != null) recent = new ArrayList<>(recentSource.get());
        if (mode == AppListOrder.Mode.RECENT) loadLegacyRecents();
        orderDirty = true;
        updateSortButton();
        applyDirectoryUpdates();
    }

    private void updateSortButton() {
        if (sortButton == null) return;
        boolean hideSort = starEditing || (showCustomSections()
                && pickerPrefs.libraryLayout == AppPickerPreferences.LibraryLayout.ALPHA_SECTIONS);
        sortButton.setVisibility(hideSort ? View.GONE : View.VISIBLE);
        AppListOrder.Mode current = activeListOrder();
        String compactLabel = showCustomSections() ? AppPickerLayout.fromListOrderMode(current).label : current.label;
        sortButton.setText(bounded ? compactLabel : activity.getString(R.string.app_picker_sort_label, current.label));
        sortButton.setContentDescription("应用排序，" + current.label);
    }

    private void updatePreferences(AppPickerPreferences next) {
        if (next == null || next.equals(pickerPrefs)) return;
        boolean densityChanged = next.gridDensity != pickerPrefs.gridDensity;
        boolean sortChanged = next.effectiveSortOrder() != pickerPrefs.effectiveSortOrder();
        pickerPrefs = next;
        if (prefsCallback != null) prefsCallback.accept(next);
        if (densityChanged && lastWidth > 0) {
            columns = computeColumns(lastWidth, portrait, ui.getResources().getDisplayMetrics().density);
        }
        if (sortChanged) orderDirty = true;
        updateSortButton();
        if (directory != null) {
            if (sortChanged) {
                if (activeListOrder() == AppListOrder.Mode.INSTALLED) catalog.loadInstallDates();
                ordered = AppListOrder.sorted(directory.entries, activeListOrder(), recent, catalog.installDates());
                orderDirty = false;
                filter(false);
            } else {
                rebuildPlan(true);
            }
        }
    }

    private void applyWhenIdle() {
        if (box == null || !isShowing() || pointerHeld || listMoving
                || (pendingDirectory == null && !orderDirty)) return;
        box.removeCallbacks(applyPending);
        if (directory == null || directory.entries.isEmpty()) applyDirectoryUpdates();
        else box.postDelayed(applyPending, 140);
    }

    private void applyDirectoryUpdates() {
        if (!isShowing() || pointerHeld || listMoving) return;
        boolean changed = orderDirty || pendingDirectory != null;
        boolean indexingCompleted = !orderDirty && directory != null && directory.indexing
                && pendingDirectory != null && !pendingDirectory.indexing;
        if (pendingDirectory != null) {
            directory = pendingDirectory;
            pendingDirectory = null;
        }
        orderDirty = false;
        if (directory == null || !changed) return;
        if (batchSelecting && directory.state == AppCatalog.State.READY && !batchPicked.isEmpty()) {
            Set<String> availableKeys = new HashSet<>(directory.entries.size());
            for (AppCatalog.Entry entry : directory.entries) availableKeys.add(entry.key);
            if (batchPicked.removeIf(entry -> !availableKeys.contains(entry.key))) {
                updateMultiBarIcons();
            }
        }
        AppListOrder.Mode activeOrder = activeListOrder();
        if (activeOrder == AppListOrder.Mode.INSTALLED) catalog.loadInstallDates();
        List<AppCatalog.Entry> refreshed = indexingCompleted
                ? AppListOrder.refreshIndex(ordered, directory.entries) : null;
        ordered = refreshed != null ? refreshed
                : AppListOrder.sorted(directory.entries, activeOrder, recent, catalog.installDates());
        // A second plan can move a different app under an approaching finger, even before DOWN.
        // Keep visible letter groups until the next search/sort. The flat grid can update its
        // letter shortcuts immediately because refreshIndex preserved every cell's identity.
        boolean grouped = !activeSection.isEmpty() || (showCustomSections() && !starEditing
                && pickerPrefs.libraryLayout == AppPickerPreferences.LibraryLayout.ALPHA_SECTIONS);
        if (refreshed == null || !grouped || search.length() > 0) filter(gridUsed);
        updateStatus();
    }

    void refresh() {
        if (selectedTab == null) return;
        selection = new ArrayList<>(host.selected());
        selectedByKey.clear();
        selectedByUserPackage.clear();
        for (Item item : selection) {
            selectedByKey.putIfAbsent(item.key, item);
            String userPkg = AppPickerPreferences.userPackageOf(item.key);
            if (userPkg != null) selectedByUserPackage.putIfAbsent(userPkg, item);
        }
        boolean removedPicked = batchPicked.removeIf(entry -> selectedItemFor(entry) != null);
        int count = selection.size();
        String selected = pinning ? "已固定" : choosing() ? "已选择" : "已加入";
        String summary = selected + " " + count + " 个应用";
        if (pinning) summary += " · 点选只固定应用";
        else if (choosing() && !folder) summary += " · 保存后可一键打开";
        if (subtitle != null) {
            if (replacement != null) subtitle.setText(activity.getString(R.string.stage_parallel_picker_target, replacement));
            else if (replacementAny) subtitle.setText(R.string.stage_parallel_picker_choose_target);
            else subtitle.setText(summary);
        } else if (bounded && status != null && (replacement != null || replacementAny)) {
            status.setText(replacement != null
                    ? activity.getString(R.string.stage_parallel_picker_target, replacement)
                    : activity.getString(R.string.stage_parallel_picker_choose_target));
            status.setVisibility(View.VISIBLE);
        }
        selectedTab.setText(managing ? "‹ 全部" : selected + " " + count);
        libraryAdapter.notifyDataSetChanged();
        selectedAdapter.notifyDataSetChanged();
        if (batchSelecting && removedPicked) updateMultiBarIcons();
        updateEmpty();
    }

    private Item selectedItemFor(AppCatalog.Entry entry) {
        if (entry == null) return null;
        Item exact = selectedByKey.get(entry.key);
        if (exact != null || !workbenchPicker) return exact;
        return selectedByUserPackage.get(entry.userId + ":" + entry.packageName);
    }

    void configurationChanged() {
        dismissSortPopup();
        lastWidth = lastHeight = 0;
        fitVisibleArea();
        catalog.prewarm();
    }

    boolean hasAppDirectory() { return directory != null && directory.state == AppCatalog.State.READY; }

    int visibleAppCount() { return filtered.size(); }

    private void enterManaging(boolean value) {
        if (value && windowToReplace != null) return;
        managing = value;
        if (value) {
            editing = false;
            starEditing = false;
            batchSelecting = false;
            batchPicked.clear();
            hideKeyboard();
        }
        syncModeViews();
    }

    private void enterEditing(boolean value) {
        if (!canCustomize()) return;
        editing = value;
        starEditing = false;
        if (value) {
            managing = false;
            batchSelecting = false;
            batchPicked.clear();
            hideKeyboard();
            rebuildEditView();
        }
        syncModeViews();
        if (!value) rebuildPlan(false);
    }

    private void enterStarEditing() {
        if (!canCustomize()) return;
        starEditing = true;
        editing = false;
        search.setText("");
        if (directory != null) {
            ordered = AppListOrder.sorted(directory.entries, AppListOrder.Mode.NAME, recent, catalog.installDates());
            filter(false);
        }
        syncModeViews();
    }

    private void exitStarEditing() {
        starEditing = false;
        editing = true;
        search.setText("");
        hideKeyboard();
        if (directory != null) {
            ordered = AppListOrder.sorted(directory.entries, activeListOrder(), recent, catalog.installDates());
            filter(false);
        }
        rebuildEditView();
        syncModeViews();
    }

    private void toggleBatchSelecting() {
        if (!canToggleMultiSelect()) return;
        batchSelecting = !batchSelecting;
        batchPicked.clear();
        if (batchSelecting) {
            managing = false;
            editing = false;
            starEditing = false;
        }
        syncModeViews();
        rebuildPlan(false);
    }

    private void commitBatchSelection() {
        if (batchPicked.isEmpty() || batchAddCallback == null) return;
        List<AppTarget> targets = new ArrayList<>(batchPicked.size());
        for (AppCatalog.Entry entry : batchPicked) {
            targets.add(new AppTarget(entry.component, entry.userId));
        }
        dismiss();
        batchAddCallback.accept(targets);
    }

    private void syncModeViews() {
        if (bounded && selectedTab != null) {
            selectedTab.setBackground(WorkbenchUi.touchBorder(ui,
                    managing ? WorkbenchUi.TILE : WorkbenchUi.GROUP,
                    managing ? WorkbenchUi.RIM : WorkbenchUi.LINE, 17));
        }
        if (starEditing) title.setText("管理常用收藏");
        else if (editing) title.setText("自定义添加页");
        else if (batchSelecting) title.setText(desktopPins ? "添加快捷方式" : "批量添加应用");
        else if (folder) title.setText(managing ? "应用顺序" : "选择应用");
        else if (pinning) title.setText(managing ? "固定应用顺序" : "固定应用");
        else if (choosing()) title.setText(managing ? "组合顺序" : "选择组合应用");
        else if (windowToReplace != null) title.setText(activity.getString(R.string.stage_hyper_picker_replace, windowToReplace));
        else title.setText(managing ? "已加入应用" : "添加应用");

        if (inHost()) box.setAccessibilityPaneTitle(title.getText());
        float density = ui.getResources().getDisplayMetrics().density;
        float fontScale = ui.getResources().getConfiguration().fontScale;
        syncHeaderButtons(lastWidth > 0 ? lastWidth : dp(360), density, fontScale);

        boolean showLibrary = !managing && !editing;
        searchRow.setVisibility(showLibrary ? View.VISIBLE : View.GONE);
        if (inHost() && isShowing()) phoneSearch.accept(showLibrary ? search : null);
        libraryList.setVisibility(showLibrary ? View.VISIBLE : View.GONE);
        selectedList.setVisibility(managing ? View.VISIBLE : View.GONE);
        editScroll.setVisibility(editing ? View.VISIBLE : View.GONE);
        multiBar.setVisibility(batchSelecting ? View.VISIBLE : View.GONE);
        if (batchSelecting) updateMultiBarIcons();

        String caption;
        if (starEditing) caption = "点按应用图标切换收藏状态 · 已收藏 " + pickerPrefs.favoriteApps.size() + " 个";
        else if (editing) caption = "日常浏览时长按应用图标也可快速收藏";
        else if (batchSelecting) caption = "";
        else if (folder) caption = managing ? "↑↓ 调整文件夹应用顺序" : "已固定的应用将在保存后移入此文件夹";
        else if (pinning) caption = managing ? "↑↓ 调整固定顺序 · 移除仅取消固定" : "";
        else if (choosing()) caption = managing ? "点名称设为默认主应用 · ↑↓ 调整顺序" : "点图标选择或取消，选好后保存组合";
        else caption = managing ? "点应用切换主窗 · ↑↓ 排序 · 移除只退出工作台" : "";
        hint.setText(caption);
        updateHintVisibility();
        updateSortButton();
        updateIndex();
        updateStatus();
        refresh();
    }

    private void updateMultiBarIcons() {
        if (multiIconRow == null) return;
        multiIconRow.removeAllViews();
        if (batchPicked.isEmpty()) {
            TextView prompt = WorkbenchUi.text(ui, desktopPins ? "选择要放到桌面的应用" : "点选要批量加入的应用", 12, MUTED);
            multiIconRow.addView(prompt, new LinearLayout.LayoutParams(-2, dp(30)));
        } else {
            for (AppCatalog.Entry entry : batchPicked) {
                ImageView icon = new ImageView(ui);
                applyIconClip(icon);
                icon.setTag(entry);
                renderIcon(icon, entry.key, entry.component, true);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(28), dp(28));
                lp.setMarginEnd(dp(5));
                multiIconRow.addView(icon, lp);
            }
        }
        int count = batchPicked.size();
        multiConfirmButton.setEnabled(count > 0);
        multiConfirmButton.setAlpha(count > 0 ? 1f : 0.42f);
        String label = desktopPins ? "添加到桌面" : "加入工作台";
        multiConfirmButton.setText(count > 0 ? label + " (" + count + ")" : label);
    }

    private void refreshMultiBarIcon(String key) {
        if (multiIconRow == null || key == null) return;
        for (int i = 0; i < multiIconRow.getChildCount(); i++) {
            View child = multiIconRow.getChildAt(i);
            if (child instanceof ImageView && child.getTag() instanceof AppCatalog.Entry) {
                AppCatalog.Entry entry = (AppCatalog.Entry) child.getTag();
                if (key.equals(entry.key)) {
                    renderIcon((ImageView) child, entry.key, entry.component, false);
                }
            }
        }
    }

    private void rebuildEditView() {
        if (editBody == null) return;
        editBody.removeAllViews();

        editBody.addView(editSectionLabel("顶部快捷模块（开关与顺序）"));
        LinearLayout modCard = WorkbenchUi.column(ui);
        modCard.setBackground(WorkbenchUi.groupCard(ui, 16));
        modCard.setPadding(dp(10), dp(4), dp(10), dp(4));

        List<AppPickerPreferences.Section> orderList = pickerPrefs.sectionOrder;
        for (int i = 0; i < orderList.size(); i++) {
            AppPickerPreferences.Section section = orderList.get(i);
            boolean enabled = pickerPrefs.isSectionEnabled(section);
            LinearLayout row = row();
            row.setPadding(dp(2), dp(8), dp(2), dp(8));
            row.setMinimumHeight(dp(50));

            Switch toggle = new Switch(ui);
            toggle.setShowText(false);
            toggle.setChecked(enabled);
            toggle.setContentDescription(section.label);
            WorkbenchUi.styleSwitch(toggle);
            toggle.setOnCheckedChangeListener((buttonView, isChecked) -> {
                updatePreferences(pickerPrefs.withSectionEnabled(section, isChecked));
                rebuildEditView();
            });
            row.addView(toggle, new LinearLayout.LayoutParams(-2, -2));

            LinearLayout words = WorkbenchUi.column(ui);
            TextView name = WorkbenchUi.text(ui, section.label, 14, INK);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            words.addView(name);
            String subText = sectionSubtitle(section);
            if (!subText.isEmpty()) {
                TextView sub = WorkbenchUi.text(ui, subText, 11, MUTED);
                sub.setPadding(0, dp(2), 0, 0);
                words.addView(sub);
            }
            LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(0, -2, 1);
            wordsLp.setMarginStart(dp(10));
            wordsLp.setMarginEnd(dp(6));
            row.addView(words, wordsLp);

            if (section == AppPickerPreferences.Section.COMBOS && enabled) {
                View styleSeg = miniSegmented(
                        new String[]{AppPickerPreferences.ComboStyle.CHIP.label, AppPickerPreferences.ComboStyle.CARD.label},
                        pickerPrefs.comboStyle == AppPickerPreferences.ComboStyle.CHIP ? 0 : 1,
                        idx -> {
                            updatePreferences(pickerPrefs.withComboStyle(
                                    idx == 0 ? AppPickerPreferences.ComboStyle.CHIP : AppPickerPreferences.ComboStyle.CARD));
                            rebuildEditView();
                        });
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-2, dp(30));
                segLp.setMarginEnd(dp(6));
                row.addView(styleSeg, segLp);
            } else if (section == AppPickerPreferences.Section.FAVORITES) {
                Button manageFav = compactHeaderPill("管理 ›", false);
                manageFav.setMinHeight(dp(30));
                manageFav.setMinimumHeight(dp(30));
                manageFav.setPaddingRelative(dp(10), 0, dp(10), 0);
                manageFav.setOnClickListener(v -> enterStarEditing());
                LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(-2, dp(30));
                favLp.setMarginEnd(dp(6));
                row.addView(manageFav, favLp);
            }

            Button up = orderMoveButton("↑", i > 0, "上移" + section.label, () -> {
                updatePreferences(pickerPrefs.moveSection(section, -1));
                rebuildEditView();
            });
            LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(dp(28), dp(28));
            upLp.setMarginEnd(dp(4));
            row.addView(up, upLp);

            Button down = orderMoveButton("↓", i + 1 < orderList.size(), "下移" + section.label, () -> {
                updatePreferences(pickerPrefs.moveSection(section, 1));
                rebuildEditView();
            });
            row.addView(down, new LinearLayout.LayoutParams(dp(28), dp(28)));

            modCard.addView(row, new LinearLayout.LayoutParams(-1, -2));
            if (i + 1 < orderList.size()) addHairline(modCard);
        }
        editBody.addView(modCard, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout.LayoutParams sec2Lp = new LinearLayout.LayoutParams(-1, -2);
        sec2Lp.topMargin = dp(12);
        editBody.addView(editSectionLabel("全部应用展示（控制首屏密度）"), sec2Lp);

        LinearLayout displayCard = WorkbenchUi.column(ui);
        displayCard.setBackground(WorkbenchUi.groupCard(ui, 16));
        displayCard.setPadding(dp(12), dp(4), dp(12), dp(4));

        addSegmentedSettingRow(displayCard, "排布方式",
                new String[]{AppPickerPreferences.LibraryLayout.FLAT.label, AppPickerPreferences.LibraryLayout.ALPHA_SECTIONS.label},
                pickerPrefs.libraryLayout == AppPickerPreferences.LibraryLayout.FLAT ? 0 : 1,
                true,
                idx -> {
                    updatePreferences(pickerPrefs.withLibraryLayout(
                            idx == 0 ? AppPickerPreferences.LibraryLayout.FLAT : AppPickerPreferences.LibraryLayout.ALPHA_SECTIONS));
                    rebuildEditView();
                });
        addHairline(displayCard);

        addSegmentedSettingRow(displayCard, "网格密度",
                new String[]{AppPickerPreferences.GridDensity.STANDARD.label, AppPickerPreferences.GridDensity.COMPACT.label},
                pickerPrefs.gridDensity == AppPickerPreferences.GridDensity.STANDARD ? 0 : 1,
                true,
                idx -> {
                    updatePreferences(pickerPrefs.withGridDensity(
                            idx == 0 ? AppPickerPreferences.GridDensity.STANDARD : AppPickerPreferences.GridDensity.COMPACT));
                    rebuildEditView();
                });
        addHairline(displayCard);

        boolean sortAdjustable = pickerPrefs.libraryLayout == AppPickerPreferences.LibraryLayout.FLAT;
        int sortIdx = pickerPrefs.sortOrder == AppPickerPreferences.SortOrder.RECENT ? 0
                : pickerPrefs.sortOrder == AppPickerPreferences.SortOrder.INSTALLED ? 2 : 1;
        addSegmentedSettingRow(displayCard, sortAdjustable ? "默认排序" : "默认排序（分组固定 A–Z）",
                new String[]{"最近", "A–Z", "新装"},
                sortIdx,
                sortAdjustable,
                idx -> {
                    AppPickerPreferences.SortOrder chosen = idx == 0 ? AppPickerPreferences.SortOrder.RECENT
                            : idx == 2 ? AppPickerPreferences.SortOrder.INSTALLED : AppPickerPreferences.SortOrder.NAME;
                    updatePreferences(pickerPrefs.withSortOrder(chosen));
                    rebuildEditView();
                });

        editBody.addView(displayCard, new LinearLayout.LayoutParams(-1, -2));
    }

    private String sectionSubtitle(AppPickerPreferences.Section section) {
        if (section == AppPickerPreferences.Section.COMBOS) {
            return savedCombinations.isEmpty() ? "尚无已保存组合（有组合时显示）" : "已保存 " + savedCombinations.size() + " 个组合";
        }
        if (section == AppPickerPreferences.Section.FAVORITES) {
            return "已收藏 " + pickerPrefs.favoriteApps.size() + " 个应用";
        }
        return "横向显示最近使用的应用";
    }

    private TextView editSectionLabel(String text) {
        TextView label = WorkbenchUi.text(ui, text, 12, MUTED);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setPadding(dp(4), dp(2), dp(4), dp(6));
        return label;
    }

    private Button orderMoveButton(String glyph, boolean enabled, String contentDesc, Runnable action) {
        Button button = action(glyph, INK);
        button.setTextSize(12);
        button.setMinHeight(dp(28));
        button.setMinimumHeight(dp(28));
        button.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 14));
        button.setContentDescription(contentDesc);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.32f);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void addSegmentedSettingRow(LinearLayout parent, String label, String[] options,
                                        int selected, boolean enabled, java.util.function.IntConsumer onSelect) {
        LinearLayout row = row();
        row.setPadding(0, dp(8), 0, dp(8));
        row.setMinimumHeight(dp(48));
        row.setAlpha(enabled ? 1f : 0.45f);
        TextView titleView = WorkbenchUi.text(ui, label, 13, INK);
        row.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        View seg = miniSegmented(options, selected, enabled ? onSelect : null);
        row.addView(seg, new LinearLayout.LayoutParams(-2, dp(32)));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private View miniSegmented(String[] labels, int selected, java.util.function.IntConsumer onSelect) {
        LinearLayout box = row();
        box.setPadding(dp(2), dp(2), dp(2), dp(2));
        box.setBackground(WorkbenchUi.field(ui, 11));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            boolean active = i == selected;
            Button btn = WorkbenchUi.button(ui, labels[i], active);
            btn.setTextSize(11);
            btn.setSingleLine(true);
            btn.setMinHeight(dp(26));
            btn.setMinimumHeight(dp(26));
            btn.setPaddingRelative(dp(9), 0, dp(9), 0);
            btn.setTextColor(active ? WorkbenchUi.ON_ACCENT : MUTED);
            btn.setBackground(WorkbenchUi.touch(ui, active ? ACCENT : 0, 9));
            btn.setEnabled(onSelect != null);
            if (onSelect != null) btn.setOnClickListener(v -> onSelect.accept(index));
            box.addView(btn, new LinearLayout.LayoutParams(-2, -1));
        }
        return box;
    }

    private void addHairline(LinearLayout parent) {
        View line = new View(ui);
        line.setBackgroundColor(0x14ffffff);
        parent.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.75f))));
    }

    private void updateHintVisibility() {
        hint.setVisibility(!keyboardVisible && hint.length() != 0 ? View.VISIBLE : View.GONE);
    }

    private void filter(boolean preservePosition) {
        String query = search.getText().toString();
        filtered.clear();
        for (AppCatalog.Entry entry : ordered) {
            if (entry.userId != 0 && !host.supportsClones()) continue;
            if (occupiedApps != null && occupiedApps.contains(entry.userId + ":" + entry.packageName)) continue;
            if (AppSearchIndex.matches(entry.searchKey, query)) {
                filtered.add(entry);
            }
        }
        rebuildPlan(preservePosition);
        updateEmpty();
        maybeRecoverMissingSearch(query);
    }

    private void maybeRecoverMissingSearch(String query) {
        String trimmed = query == null ? "" : query.trim();
        if (!isShowing() || box == null || managing || editing || trimmed.isEmpty() || !filtered.isEmpty()) {
            cancelSearchRecovery();
            searchRecoveryAttempted = false;
            return;
        }
        if (directory == null || directory.state != AppCatalog.State.READY || directory.indexing) return;
        if (searchRecoveryAttempted) return;
        cancelSearchRecovery();
        searchRecoveryAttempted = true;
        long delay = catalog.refreshIfNeeded(host.supportsClones());
        if (delay > 0L) box.postDelayed(searchRecovery, delay);
    }

    private void runSearchRecovery() {
        if (!isShowing() || managing || editing || !filtered.isEmpty() || search == null) return;
        if (search.getText().toString().trim().isEmpty()) return;
        catalog.refreshIfNeeded(host.supportsClones());
    }

    private void cancelSearchRecovery() {
        if (box != null) box.removeCallbacks(searchRecovery);
    }

    private void rebuildPlan(boolean preservePosition) {
        if (libraryList == null) return;
        int prevRow = libraryList.getFirstVisiblePosition();
        int prevTop = libraryList.getChildCount() > 0
                ? libraryList.getChildAt(0).getTop() - libraryList.getPaddingTop() : 0;
        AppPickerLayout.Row<AppCatalog.Entry> anchor = preservePosition && prevRow >= 0 && prevRow < visibleRows.size()
                ? visibleRows.get(prevRow) : null;
        AppPickerPreferences effectivePrefs = showCustomSections()
                ? (starEditing ? pickerPrefs.withLibraryLayout(AppPickerPreferences.LibraryLayout.FLAT) : pickerPrefs)
                : AppPickerPreferences.DEFAULT.withSortOrder(AppPickerLayout.fromListOrderMode(order));

        plan = AppPickerLayout.build(
                filtered,
                entry -> entry.key,
                entry -> entry.packageName,
                entry -> entry.section,
                recent,
                savedCombinations,
                effectivePrefs,
                Math.max(1, columns),
                search == null ? "" : search.getText().toString(),
                batchSelecting || choosing(),
                showCustomSections() && !starEditing);

        if (!plan.showFastIndex || starEditing || !plan.sections.containsKey(activeSection)) {
            activeSection = "";
        }
        visibleRows = plan.rowsFor(activeSection);
        libraryAdapter.notifyDataSetChanged();
        int restored = plan.restoreRow(activeSection, anchor, entry -> entry.key);
        if (anchor != null && (restored > 0 || prevRow == 0)) {
            libraryList.setSelectionFromTop(restored, prevTop);
        } else {
            libraryList.setSelection(restored);
        }
        updateIndex();
    }

    private void updateIndex() {
        if (index == null) return;
        boolean show = !managing && !editing && !starEditing && plan.showFastIndex;
        index.bind(plan.sections.keySet(), activeSection, show);
        libraryList.setPaddingRelative(dp(bounded ? 2 : 4), dp(2),
                dp(show ? AppLetterIndex.WIDTH_DP + 2 : (bounded ? 2 : 4)), dp(6));
    }

    private void updateStatus() {
        String message = "";
        boolean retry = false;
        if (!managing && !editing && directory != null) {
            if (directory.state == AppCatalog.State.FAILED && !directory.entries.isEmpty()) {
                message = "应用目录更新失败 · 重试";
                retry = true;
            } else if (activeListOrder() == AppListOrder.Mode.INSTALLED && catalog.readingInstallDates()) {
                message = "正在读取安装时间…";
            }
        }
        if (message.isEmpty() && bounded && (replacement != null || replacementAny) && !managing && !editing) {
            message = replacement != null
                    ? activity.getString(R.string.stage_parallel_picker_target, replacement)
                    : activity.getString(R.string.stage_parallel_picker_choose_target);
        }
        status.setText(message);
        status.setOnClickListener(retry ? v -> catalog.retry() : null);
        status.setClickable(retry);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateEmpty() {
        boolean none = !editing && (managing ? selection.isEmpty() : visibleRows.isEmpty());
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        if (!none) return;
        String message;
        boolean retry = false;
        if (managing) message = "还没有应用，去「全部」选择";
        else if (directory == null || directory.state == AppCatalog.State.LOADING) message = "正在读取应用…";
        else if (directory.state == AppCatalog.State.FAILED) {
            message = "无法读取应用 · 点此重试";
            retry = true;
        } else if (directory.indexing && search.length() > 0) message = "正在准备拼音搜索…";
        else if (directory.entries.isEmpty()) {
            message = "未读取到应用 · 请检查「读取应用列表」权限后点此重试";
            retry = true;
        } else if (windowToReplace != null) message = "没有可替换的应用 · 已加入的应用不在列表中";
        else message = "没有找到匹配的应用";
        empty.setText(message);
        empty.setOnClickListener(retry ? v -> catalog.retry() : null);
        empty.setClickable(retry);
    }

    private void refreshVisibleIcons(AbsListView list, String key) {
        if (list == null || list.getVisibility() != View.VISIBLE) return;
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child instanceof GridRowView) ((GridRowView) child).refreshIcon(key);
            else if (child instanceof RecentStripView) ((RecentStripView) child).refreshIcon(key);
            else if (child instanceof ComboRowView) ((ComboRowView) child).refreshIcon(key);
            else if (child instanceof SelectedRow) {
                SelectedRow row = (SelectedRow) child;
                if (row.item != null && key.equals(row.item.key)) row.bindIcon(true);
            }
        }
    }

    private void rebindVisibleRowIcons(AbsListView list) {
        if (list == null || list.getVisibility() != View.VISIBLE) return;
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            if (child instanceof GridRowView) ((GridRowView) child).bindVisibleIcons();
            else if (child instanceof RecentStripView) ((RecentStripView) child).bindVisibleIcons();
            else if (child instanceof ComboRowView) ((ComboRowView) child).bindVisibleIcons();
        }
    }

    private AppCatalog.IconState renderIcon(ImageView image, String key, String component, boolean request) {
        AppCatalog.IconLookup lookup = catalog.lookupIcon(key, component, ui.getResources(), request);
        if (lookup.state == AppCatalog.IconState.READY) {
            image.setImageDrawable(lookup.drawable);
        } else if (lookup.state == AppCatalog.IconState.MISSING) {
            image.setImageResource(android.R.drawable.sym_def_app_icon);
        } else {
            image.setImageDrawable(iconPlaceholder);
        }
        return lookup.state;
    }

    private boolean reportDraw() {
        if (!reportedWindow) {
            reportedWindow = true;
            trace("window_first_frame");
        }
        if (reportedIcons || managing || editing || libraryList.getChildCount() == 0) return true;
        if (!reportedItems) {
            reportedItems = true;
            trace("first_selectable_frame");
        }
        for (int i = 0; i < libraryList.getChildCount(); i++) {
            View child = libraryList.getChildAt(i);
            if (child instanceof GridRowView && !((GridRowView) child).allIconsReady()) return true;
            if (child instanceof RecentStripView && !((RecentStripView) child).allIconsReady()) return true;
        }
        reportedIcons = true;
        trace("visible_icons_ready");
        box.getViewTreeObserver().removeOnPreDrawListener(timingDraw);
        return true;
    }

    private void trace(String phase) {
        if (BuildConfig.DEBUG && isShowing()) android.util.Log.d("AppPickerTiming",
                phase + " elapsed_ms=" + (SystemClock.uptimeMillis() - shownAt));
    }

    private int batchPickIndex(String key) {
        for (int i = 0; i < batchPicked.size(); i++) {
            if (batchPicked.get(i).key.equals(key)) return i;
        }
        return -1;
    }

    private int batchPickPackageIndex(AppCatalog.Entry entry) {
        if (entry == null) return -1;
        for (int i = 0; i < batchPicked.size(); i++) {
            AppCatalog.Entry picked = batchPicked.get(i);
            if (picked.userId == entry.userId && picked.packageName.equals(entry.packageName)) return i;
        }
        return -1;
    }

    private void toggleFavoriteFromTile(AppCatalog.Entry entry, View view) {
        if (!canCustomize()) return;
        boolean wasFav = pickerPrefs.isFavorite(entry.key);
        if (!wasFav && pickerPrefs.favoriteApps.size() >= AppPickerPreferences.MAX_FAVORITES) {
            Toast.makeText(activity, "最多收藏 " + AppPickerPreferences.MAX_FAVORITES + " 个应用", Toast.LENGTH_SHORT).show();
            return;
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        updatePreferences(pickerPrefs.toggleFavorite(entry.key));
        if (starEditing) {
            hint.setText("点按应用图标切换收藏状态 · 已收藏 " + pickerPrefs.favoriteApps.size() + " 个");
            libraryAdapter.notifyDataSetChanged();
        } else {
            Toast.makeText(activity, wasFav ? "已取消收藏「" + entry.name + "」" : "已收藏「" + entry.name + "」",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void triggerOpenCombination(WorkspaceDefinition definition) {
        if (!isShowing() || openCombination == null || definition == null) return;
        dismiss();
        openCombination.accept(definition);
    }

    private final class LibraryRowAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleRows.size(); }
        @Override public AppPickerLayout.Row<AppCatalog.Entry> getItem(int position) { return visibleRows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return VIEW_TYPE_COUNT; }

        @Override public int getItemViewType(int position) {
            switch (getItem(position).kind) {
                case COMBO_CHIPS: return VIEW_COMBO_CHIPS;
                case COMBO_CARDS: return VIEW_COMBO_CARDS;
                case RECENT_STRIP: return VIEW_RECENT_STRIP;
                case DIVIDER: return VIEW_DIVIDER;
                case SECTION_HEADER: return VIEW_SECTION_HEADER;
                case GRID_ROW:
                default: return VIEW_GRID_ROW;
            }
        }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            AppPickerLayout.Row<AppCatalog.Entry> row = getItem(position);
            switch (row.kind) {
                case COMBO_CHIPS: {
                    ComboRowView view = convert instanceof ComboRowView ? (ComboRowView) convert : new ComboRowView(false);
                    view.bind(row.combos);
                    return view;
                }
                case COMBO_CARDS: {
                    ComboRowView view = convert instanceof ComboRowView ? (ComboRowView) convert : new ComboRowView(true);
                    view.bind(row.combos);
                    return view;
                }
                case RECENT_STRIP: {
                    RecentStripView view = convert instanceof RecentStripView ? (RecentStripView) convert : new RecentStripView();
                    view.bind(row.items);
                    return view;
                }
                case DIVIDER: {
                    if (convert != null) return convert;
                    FrameLayout wrap = new FrameLayout(ui);
                    wrap.setPadding(dp(4), dp(4), dp(4), dp(6));
                    View line = new View(ui);
                    line.setBackgroundColor(0x16ffffff);
                    wrap.addView(line, new FrameLayout.LayoutParams(-1, Math.max(1, dp(1))));
                    return wrap;
                }
                case SECTION_HEADER: {
                    TextView header = convert instanceof TextView ? (TextView) convert : createSectionHeader();
                    header.setText(row.label);
                    return header;
                }
                case GRID_ROW:
                default: {
                    GridRowView view = convert instanceof GridRowView ? (GridRowView) convert : new GridRowView();
                    view.bind(row);
                    return view;
                }
            }
        }

        private TextView createSectionHeader() {
            TextView header = WorkbenchUi.text(ui, "", 11, MUTED);
            header.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            header.setPadding(dp(4), dp(4), dp(4), dp(4));
            return header;
        }
    }

    private final class ComboRowView extends LinearLayout {
        private final boolean cardMode;
        private final LinearLayout strip;
        private final List<MiniIconBinding> miniIcons = new ArrayList<>();
        private String boundSignature;

        ComboRowView(boolean cardMode) {
            super(ui);
            this.cardMode = cardMode;
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            if (cardMode) {
                setPadding(0, dp(2), 0, dp(8));
                LinearLayout container = WorkbenchUi.column(ui);
                container.setBackground(WorkbenchUi.groupCard(ui, 18));
                container.setPadding(dp(10), dp(8), dp(10), dp(10));
                TextView label = WorkbenchUi.text(ui, "应用组合", 11, MUTED);
                label.setPadding(dp(2), 0, dp(2), dp(6));
                container.addView(label);
                HorizontalScrollView scroll = new HorizontalScrollView(ui);
                scroll.setHorizontalScrollBarEnabled(false);
                strip = row();
                scroll.addView(strip, new FrameLayout.LayoutParams(-2, -2));
                container.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
                addView(container, new LinearLayout.LayoutParams(-1, -2));
            } else {
                setPadding(0, dp(2), 0, dp(8));
                HorizontalScrollView scroll = new HorizontalScrollView(ui);
                scroll.setHorizontalScrollBarEnabled(false);
                strip = row();
                scroll.addView(strip, new FrameLayout.LayoutParams(-2, -2));
                addView(scroll, new LinearLayout.LayoutParams(-1, -2));
            }
        }

        void bind(List<WorkspaceDefinition> combos) {
            String signature = buildSignature(combos);
            if (signature.equals(boundSignature)) {
                bindVisibleIcons();
                return;
            }
            boundSignature = signature;
            strip.removeAllViews();
            miniIcons.clear();
            for (int i = 0; i < combos.size(); i++) {
                WorkspaceDefinition definition = combos.get(i);
                View item = cardMode ? buildComboCard(definition) : buildComboChip(definition);
                LinearLayout.LayoutParams lp = cardMode
                        ? new LinearLayout.LayoutParams(dp(134), -2)
                        : new LinearLayout.LayoutParams(-2, dp(34));
                if (i + 1 < combos.size()) lp.setMarginEnd(dp(cardMode ? 8 : 6));
                strip.addView(item, lp);
            }
        }

        private String buildSignature(List<WorkspaceDefinition> combos) {
            StringBuilder sb = new StringBuilder();
            sb.append(cardMode ? 'C' : 'P').append(':');
            for (WorkspaceDefinition d : combos) {
                sb.append(d.id).append('|').append(d.name).append('|');
                int shown = 0;
                for (WorkspaceCard card : d.cards) {
                    for (AppTarget app : card.apps) {
                        if (shown++ < 3) sb.append(app.userId).append(':').append(app.component).append(',');
                    }
                }
                sb.append('#').append(shown).append(';');
            }
            return sb.toString();
        }

        private View buildComboChip(WorkspaceDefinition definition) {
            LinearLayout chip = row();
            chip.setPaddingRelative(dp(8), 0, dp(10), 0);
            chip.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 17));
            chip.setFocusable(true);
            List<AppTarget> targets = targetsOf(definition);
            if (!targets.isEmpty()) {
                LinearLayout cluster = buildMiniCluster(targets, 2);
                LinearLayout.LayoutParams clusterLp = new LinearLayout.LayoutParams(-2, -2);
                clusterLp.setMarginEnd(dp(6));
                chip.addView(cluster, clusterLp);
            }
            TextView name = WorkbenchUi.text(ui, definition.name, 12, INK);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setMaxWidth(dp(104));
            chip.addView(name);
            TextView count = WorkbenchUi.text(ui, String.valueOf(targets.size()), 10, MUTED);
            LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(-2, -2);
            countLp.setMarginStart(dp(5));
            chip.addView(count, countLp);
            chip.setContentDescription("打开应用组合 " + definition.name + "，共 " + targets.size() + " 个应用");
            chip.setOnClickListener(v -> triggerOpenCombination(definition));
            return chip;
        }

        private View buildComboCard(WorkspaceDefinition definition) {
            LinearLayout card = WorkbenchUi.column(ui);
            card.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 14));
            card.setPadding(dp(10), dp(8), dp(10), dp(9));
            card.setFocusable(true);

            List<AppTarget> targets = targetsOf(definition);
            LinearLayout top = row();
            if (!targets.isEmpty()) {
                top.addView(buildMiniCluster(targets, 3), new LinearLayout.LayoutParams(0, -2, 1));
            } else {
                top.addView(new View(ui), new LinearLayout.LayoutParams(0, 1, 1));
            }
            TextView count = WorkbenchUi.text(ui, targets.size() + " 应用", 10, MUTED);
            top.addView(count);
            card.addView(top, new LinearLayout.LayoutParams(-1, -2));

            TextView name = WorkbenchUi.text(ui, definition.name, 13, INK);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
            nameLp.topMargin = dp(6);
            nameLp.bottomMargin = dp(7);
            card.addView(name, nameLp);

            Button open = WorkbenchUi.button(ui, "打开", true);
            open.setTextSize(11);
            open.setMinHeight(dp(26));
            open.setMinimumHeight(dp(26));
            open.setPadding(dp(8), 0, dp(8), 0);
            open.setBackground(WorkbenchUi.touch(ui, ACCENT, 13));
            open.setOnClickListener(v -> triggerOpenCombination(definition));
            card.addView(open, new LinearLayout.LayoutParams(-1, dp(26)));
            card.setOnClickListener(v -> triggerOpenCombination(definition));
            return card;
        }

        private LinearLayout buildMiniCluster(List<AppTarget> targets, int limit) {
            LinearLayout cluster = row();
            int count = Math.min(limit, targets.size());
            for (int i = 0; i < count; i++) {
                AppTarget target = targets.get(i);
                ImageView icon = new ImageView(ui);
                applyIconClip(icon);
                String key = target.userId + ":" + target.component;
                AppCatalog.IconState state = renderIcon(icon, key, target.component, !flinging);
                MiniIconBinding binding = new MiniIconBinding(icon, key, target.component);
                binding.state = state;
                binding.version = catalog.iconVersion();
                miniIcons.add(binding);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(18), dp(18));
                if (i > 0) lp.setMarginStart(dp(-4));
                cluster.addView(icon, lp);
            }
            return cluster;
        }

        private List<AppTarget> targetsOf(WorkspaceDefinition definition) {
            List<AppTarget> list = new ArrayList<>();
            for (WorkspaceCard card : definition.cards) list.addAll(card.apps);
            return list;
        }

        void refreshIcon(String key) {
            for (MiniIconBinding binding : miniIcons) {
                if (key.equals(binding.key)) {
                    binding.state = renderIcon(binding.image, binding.key, binding.component, true);
                    binding.version = catalog.iconVersion();
                }
            }
        }

        void bindVisibleIcons() {
            int version = catalog.iconVersion();
            for (MiniIconBinding binding : miniIcons) {
                if (AppCatalog.shouldSkipIconRebind(false, true, binding.state, binding.version, version)) continue;
                binding.state = renderIcon(binding.image, binding.key, binding.component, !flinging);
                binding.version = version;
            }
        }
    }

    private static final class MiniIconBinding {
        final ImageView image;
        final String key, component;
        AppCatalog.IconState state;
        int version = -1;

        MiniIconBinding(ImageView image, String key, String component) {
            this.image = image;
            this.key = key;
            this.component = component;
        }
    }

    private final class RecentStripView extends LinearLayout {
        private final LinearLayout strip;

        RecentStripView() {
            super(ui);
            setOrientation(VERTICAL);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            setPadding(0, dp(1), 0, dp(8));

            LinearLayout container = WorkbenchUi.column(ui);
            container.setBackground(WorkbenchUi.groupCard(ui, 18));
            container.setPadding(dp(8), dp(7), dp(8), dp(6));

            TextView label = WorkbenchUi.text(ui, "最近使用", 11, MUTED);
            label.setPadding(dp(4), 0, dp(4), dp(4));
            container.addView(label);

            HorizontalScrollView scroll = new HorizontalScrollView(ui);
            scroll.setHorizontalScrollBarEnabled(false);
            strip = row();
            scroll.addView(strip, new FrameLayout.LayoutParams(-2, -2));
            container.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
            addView(container, new LinearLayout.LayoutParams(-1, -2));
        }

        void bind(List<AppCatalog.Entry> items) {
            int count = items.size();
            while (strip.getChildCount() > count) strip.removeViewAt(strip.getChildCount() - 1);
            int tileW = dp(compact ? 58 : 64);
            for (int i = 0; i < count; i++) {
                LibraryTile tile;
                if (i < strip.getChildCount()) {
                    tile = (LibraryTile) strip.getChildAt(i);
                } else {
                    tile = new LibraryTile(true);
                    strip.addView(tile, new LinearLayout.LayoutParams(tileW, -2));
                }
                tile.getLayoutParams().width = tileW;
                tile.bind(items.get(i));
            }
        }

        void refreshIcon(String key) {
            for (int i = 0; i < strip.getChildCount(); i++) {
                LibraryTile tile = (LibraryTile) strip.getChildAt(i);
                if (key.equals(tile.key)) tile.bindIcon(true);
            }
        }

        void bindVisibleIcons() {
            for (int i = 0; i < strip.getChildCount(); i++) ((LibraryTile) strip.getChildAt(i)).bindIcon();
        }

        boolean allIconsReady() {
            for (int i = 0; i < strip.getChildCount(); i++) {
                if (!((LibraryTile) strip.getChildAt(i)).hasIcon) return false;
            }
            return true;
        }
    }

    private final class GridRowView extends LinearLayout {
        private final TextView gutter;
        private final LinearLayout slots;

        GridRowView() {
            super(ui);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.TOP);
            setLayoutParams(new AbsListView.LayoutParams(-1, -2));
            setPadding(0, dp(1), 0, dp(2));

            gutter = WorkbenchUi.text(ui, "", 12, MUTED);
            gutter.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            gutter.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
            gutter.setPadding(0, dp(16), 0, 0);
            addView(gutter, new LinearLayout.LayoutParams(dp(22), -2));

            slots = new LinearLayout(ui);
            slots.setOrientation(HORIZONTAL);
            addView(slots, new LinearLayout.LayoutParams(0, -2, 1));
        }

        void bind(AppPickerLayout.Row<AppCatalog.Entry> row) {
            gutter.setVisibility(row.showGutter ? View.VISIBLE : View.GONE);
            if (row.showGutter) {
                gutter.setText(row.label);
                gutter.setTextColor("★".equals(row.label) ? STAR_GOLD : MUTED);
                gutter.setTextSize("★".equals(row.label) ? 14 : 12);
            }
            int cols = Math.max(1, columns);
            while (slots.getChildCount() > cols) slots.removeViewAt(slots.getChildCount() - 1);
            for (int i = 0; i < cols; i++) {
                LibraryTile tile;
                if (i < slots.getChildCount()) {
                    tile = (LibraryTile) slots.getChildAt(i);
                } else {
                    tile = new LibraryTile(false);
                    slots.addView(tile, new LinearLayout.LayoutParams(0, -2, 1));
                }
                if (i < row.items.size()) {
                    tile.setVisibility(View.VISIBLE);
                    tile.bind(row.items.get(i));
                } else {
                    tile.setVisibility(View.INVISIBLE);
                    tile.clearBinding();
                }
            }
        }

        void refreshIcon(String key) {
            for (int i = 0; i < slots.getChildCount(); i++) {
                LibraryTile tile = (LibraryTile) slots.getChildAt(i);
                if (tile.getVisibility() == View.VISIBLE && key.equals(tile.key)) tile.bindIcon(true);
            }
        }

        void bindVisibleIcons() {
            for (int i = 0; i < slots.getChildCount(); i++) {
                LibraryTile tile = (LibraryTile) slots.getChildAt(i);
                if (tile.getVisibility() == View.VISIBLE) tile.bindIcon();
            }
        }

        boolean allIconsReady() {
            for (int i = 0; i < slots.getChildCount(); i++) {
                LibraryTile tile = (LibraryTile) slots.getChildAt(i);
                if (tile.getVisibility() == View.VISIBLE && !tile.hasIcon) return false;
            }
            return true;
        }
    }

    private final class LibraryTile extends LinearLayout {
        private final boolean stripTile;
        private final ImageView icon;
        private final View addedBadge;
        private final TextView pickBadge;
        private final ImageView starBadge;
        private final TextView name;
        private final FrameLayout iconBox;
        private AppCatalog.Entry boundEntry;
        private String component, key, renderedKey;
        private AppCatalog.IconState renderedState;
        private int renderedVersion = -1;
        private int userId;
        private boolean hasIcon;

        LibraryTile(boolean stripTile) {
            super(ui);
            this.stripTile = stripTile;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setPadding(dp(bounded ? 2 : 4), dp(3), dp(bounded ? 2 : 4), dp(3));
            setFocusable(true);
            if (bounded) setBackground(WorkbenchUi.touch(ui, 0, 14));

            iconBox = new FrameLayout(ui);
            icon = new ImageView(ui);
            applyIconClip(icon);
            iconBox.addView(icon, new FrameLayout.LayoutParams(iconSize(), iconSize(), Gravity.CENTER));

            if (bounded) {
                ImageView check = WorkbenchUi.icon(ui, WorkbenchIcon.Kind.CHECK, WorkbenchUi.ON_ACCENT);
                check.setPadding(dp(2.5f), dp(2.5f), dp(2.5f), dp(2.5f));
                GradientDrawable ring = WorkbenchUi.shape(ui, WorkbenchUi.SUCCESS, 9);
                ring.setStroke(dp(1.5f), 0xff14171c);
                check.setBackground(ring);
                addedBadge = check;
            } else {
                TextView check = text("✓", 12, 0xff16332b);
                check.setGravity(Gravity.CENTER);
                check.setBackground(round(ACCENT, 12));
                addedBadge = check;
            }
            int badgeSize = dp(bounded ? 16 : 20);
            iconBox.addView(addedBadge, new FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.BOTTOM | Gravity.END));

            pickBadge = text("", 10, WorkbenchUi.ON_ACCENT);
            pickBadge.setTypeface(Typeface.DEFAULT_BOLD);
            pickBadge.setGravity(Gravity.CENTER);
            pickBadge.setVisibility(View.GONE);
            iconBox.addView(pickBadge, new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.TOP | Gravity.END));

            starBadge = new ImageView(ui);
            starBadge.setScaleType(ImageView.ScaleType.FIT_CENTER);
            starBadge.setPadding(dp(3), dp(3), dp(3), dp(3));
            starBadge.setVisibility(View.GONE);
            iconBox.addView(starBadge, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP | Gravity.END));

            addView(iconBox, new LinearLayout.LayoutParams(iconBoxSize(), iconBoxSize()));
            name = bounded ? WorkbenchUi.text(ui, "", 11, INK) : text("", 13, INK);
            name.setGravity(Gravity.CENTER);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            if (bounded) {
                name.setPadding(dp(2), 0, dp(2), 0);
                LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
                nameLp.topMargin = dp(3);
                addView(name, nameLp);
            } else {
                addView(name, new LinearLayout.LayoutParams(-1, dp(26)));
            }
            setOnClickListener(v -> launchOrChoose());
            setOnLongClickListener(v -> {
                if (boundEntry == null || !canCustomize() || batchSelecting || starEditing) return false;
                toggleFavoriteFromTile(boundEntry, v);
                return true;
            });
        }

        void clearBinding() {
            boundEntry = null;
            key = null;
            component = null;
            hasIcon = true;
        }

        void bind(AppCatalog.Entry entry) {
            if (!entry.key.equals(key)) {
                renderedKey = null;
                renderedState = null;
            }
            boundEntry = entry;
            component = entry.component;
            key = entry.key;
            userId = entry.userId;
            name.setText(entry.name);

            int targetIcon = iconSize();
            int targetBox = iconBoxSize();
            if (icon.getLayoutParams().width != targetIcon || iconBox.getLayoutParams().width != targetBox) {
                icon.getLayoutParams().width = icon.getLayoutParams().height = targetIcon;
                iconBox.getLayoutParams().width = iconBox.getLayoutParams().height = targetBox;
                iconBox.requestLayout();
            }
            name.setTextSize(bounded ? (isTightDensity() ? 11 : 12) : 13);

            Item selected = selectedItemFor(entry);
            if (starEditing) {
                addedBadge.setVisibility(View.GONE);
                pickBadge.setVisibility(View.GONE);
                boolean fav = pickerPrefs.isFavorite(key);
                starBadge.setVisibility(View.VISIBLE);
                starBadge.setImageDrawable(new WorkbenchIcon(
                        fav ? WorkbenchIcon.Kind.STAR_FILLED : WorkbenchIcon.Kind.STAR,
                        fav ? STAR_GOLD_INK : MUTED));
                GradientDrawable bg = WorkbenchUi.shape(ui, fav ? STAR_GOLD : 0xcc16181d, 9);
                bg.setStroke(dp(1), fav ? 0xff14171c : WorkbenchUi.RIM);
                starBadge.setBackground(bg);
                setContentDescription(entry.name + (fav ? "，已收藏" : "，未收藏"));
            } else if (batchSelecting) {
                starBadge.setVisibility(View.GONE);
                addedBadge.setVisibility(selected == null ? View.GONE : View.VISIBLE);
                int pickIdx = batchPickIndex(key);
                if (selected != null) {
                    pickBadge.setVisibility(View.GONE);
                } else {
                    pickBadge.setVisibility(View.VISIBLE);
                    if (pickIdx >= 0) {
                        pickBadge.setText(String.valueOf(pickIdx + 1));
                        GradientDrawable filled = WorkbenchUi.shape(ui, ACCENT, 9);
                        filled.setStroke(dp(1.5f), 0xff14171c);
                        pickBadge.setBackground(filled);
                    } else {
                        pickBadge.setText("");
                        GradientDrawable ring = WorkbenchUi.shape(ui, 0x9914171c, 9);
                        ring.setStroke(dp(1.2f), 0x80ffffff);
                        pickBadge.setBackground(ring);
                    }
                }
                setContentDescription(entry.name + (desktopPins && selected != null ? "，已固定到桌面" : pickIdx >= 0 ? "，已勾选第 " + (pickIdx + 1) + " 项" : "，点按勾选"));
            } else {
                starBadge.setVisibility(View.GONE);
                pickBadge.setVisibility(View.GONE);
                addedBadge.setVisibility(selected == null ? View.GONE : View.VISIBLE);
                String state = windowToReplace != null ? "替换应用"
                        : selected == null ? (pinning ? "固定应用" : choosing() ? "选择应用" : "添加应用")
                        : pinning ? "已固定" : choosing() ? "已选择" : "已加入";
                setContentDescription(entry.name + "，" + state);
            }
            bindIcon();
        }

        private boolean isTightDensity() {
            return compact || (!stripTile && activeGridDensity() == AppPickerPreferences.GridDensity.COMPACT);
        }

        private int iconSize() {
            if (!bounded) return dp(48);
            if (stripTile) return dp(compact ? 38 : 44);
            return dp(compact ? 38 : isTightDensity() ? 40 : 46);
        }

        private int iconBoxSize() {
            return iconSize() + dp(bounded ? 6 : 10);
        }

        void bindIcon() { bindIcon(false); }

        void bindIcon(boolean force) {
            if (key == null) return;
            int version = catalog.iconVersion();
            if (AppCatalog.shouldSkipIconRebind(force, key.equals(renderedKey), renderedState, renderedVersion, version)) {
                hasIcon = true;
                return;
            }
            AppCatalog.IconState state = renderIcon(icon, key, component, !flinging);
            renderedKey = key;
            renderedState = state;
            renderedVersion = version;
            hasIcon = state != AppCatalog.IconState.LOADING;
        }

        private void launchOrChoose() {
            if (!isShowing() || boundEntry == null) return;
            if (starEditing) {
                toggleFavoriteFromTile(boundEntry, this);
                return;
            }
            Item selected = selectedItemFor(boundEntry);
            if (batchSelecting) {
                if (selected != null) {
                    Toast.makeText(activity, boundEntry.name + (desktopPins ? " 已固定到桌面" : " 已在当前工作台中"), Toast.LENGTH_SHORT).show();
                    return;
                }
                int idx = batchPickIndex(key);
                if (idx >= 0) {
                    batchPicked.remove(idx);
                } else if (batchPickPackageIndex(boundEntry) >= 0) {
                    Toast.makeText(activity, "已勾选同应用的其他入口", Toast.LENGTH_SHORT).show();
                    return;
                } else {
                    batchPicked.add(boundEntry);
                }
                updateMultiBarIcons();
                libraryAdapter.notifyDataSetChanged();
                return;
            }
            if (choosing()) {
                if (selected == null) host.add(component, userId);
                else host.remove(selected.id);
                refresh();
            } else {
                dismiss();
                if (windowToReplace != null || selected == null) host.add(component, userId);
                else host.select(selected.id);
            }
        }
    }

    private final class SelectedAdapter extends BaseAdapter {
        @Override public int getCount() { return selection.size(); }
        @Override public Item getItem(int position) { return selection.get(position); }
        @Override public long getItemId(int position) { return getItem(position).id; }
        @Override public View getView(int position, View convert, ViewGroup parent) {
            SelectedRow row = convert instanceof SelectedRow ? (SelectedRow) convert : new SelectedRow();
            row.bind(getItem(position), position);
            return row;
        }
    }

    private final class SelectedRow extends LinearLayout {
        private final ImageView icon;
        private final TextView label, detail;
        private final Button up, down, remove;
        private Item item;
        private String renderedKey;
        private AppCatalog.IconState renderedState;
        private int renderedVersion = -1;

        SelectedRow() {
            super(ui);
            setGravity(Gravity.CENTER_VERTICAL);
            setPaddingRelative(dp(bounded ? 12 : 8), dp(8), dp(bounded ? 8 : 6), dp(8));
            setBackground(bounded
                    ? WorkbenchUi.touchBorder(ui, WorkbenchUi.GROUP, WorkbenchUi.LINE, 14)
                    : round(TILE, 14));
            setLayoutParams(new AbsListView.LayoutParams(-1, dp(bounded ? 60 : 66)));
            icon = new ImageView(ui);
            applyIconClip(icon);
            int iconDp = bounded ? 36 : 34;
            addView(icon, new LinearLayout.LayoutParams(dp(iconDp), dp(iconDp)));
            LinearLayout words = new LinearLayout(ui);
            words.setOrientation(VERTICAL);
            words.setPaddingRelative(dp(bounded ? 10 : 8), 0, dp(6), 0);
            label = text("", 14, INK);
            if (bounded) label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            label.setSingleLine();
            label.setEllipsize(TextUtils.TruncateAt.END);
            detail = text("", 11, MUTED);
            detail.setSingleLine();
            detail.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(label);
            LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(-1, -2);
            if (bounded) detailLp.topMargin = dp(2);
            words.addView(detail, detailLp);
            addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            if (!folder) words.setOnClickListener(v -> {
                host.select(item.id);
                if (choosing()) refresh();
                else dismiss();
            });
            up = action("↑", INK);
            down = action("↓", INK);
            remove = action("移除", bounded ? WorkbenchUi.DANGER : Color.rgb(255, 175, 161));
            if (bounded) {
                up.setMinHeight(dp(32));
                up.setMinimumHeight(dp(32));
                down.setMinHeight(dp(32));
                down.setMinimumHeight(dp(32));
                remove.setTextSize(12);
                remove.setMinHeight(dp(32));
                remove.setMinimumHeight(dp(32));
                remove.setPaddingRelative(dp(10), 0, dp(10), 0);
                up.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 16));
                down.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.FIELD, WorkbenchUi.LINE, 16));
                remove.setBackground(WorkbenchUi.touchBorder(ui, WorkbenchUi.DANGER_SURFACE, 0x44ff8c82, 16));
            }
            up.setOnClickListener(v -> { host.move(item.id, -1); refresh(); });
            down.setOnClickListener(v -> { host.move(item.id, 1); refresh(); });
            remove.setOnClickListener(v -> { host.remove(item.id); refresh(); });
            if (bounded) {
                LinearLayout.LayoutParams moveLp = new LinearLayout.LayoutParams(dp(32), dp(32));
                moveLp.setMarginEnd(dp(6));
                addView(up, moveLp);
                LinearLayout.LayoutParams downLp = new LinearLayout.LayoutParams(dp(32), dp(32));
                downLp.setMarginEnd(dp(6));
                addView(down, downLp);
                addView(remove, new LinearLayout.LayoutParams(-2, dp(32)));
            } else {
                addView(up, new LinearLayout.LayoutParams(dp(36), dp(44)));
                addView(down, new LinearLayout.LayoutParams(dp(36), dp(44)));
                addView(remove, new LinearLayout.LayoutParams(dp(48), dp(44)));
            }
        }

        void bind(Item value, int position) {
            if (item == null || !value.key.equals(item.key)) {
                renderedKey = null;
                renderedState = null;
            }
            item = value;
            label.setText(item.name);
            detail.setText(detailText());
            detail.setTextColor(item.primary && !folder ? ACCENT : MUTED);
            up.setContentDescription("上移" + item.name);
            down.setContentDescription("下移" + item.name);
            remove.setContentDescription("移除" + item.name);
            up.setEnabled(choosing() ? position > 0 : item.slot > 1);
            down.setEnabled(choosing() ? position < selection.size() - 1
                    : item.slot > 0 && item.slot < item.cardCount - 1);
            up.setAlpha(up.isEnabled() ? 1 : .35f);
            down.setAlpha(down.isEnabled() ? 1 : .35f);
            bindIcon();
        }

        private String detailText() {
            if (folder) return item.failed ? "暂不可用 · 位置 " + (item.slot + 1) : "位置 " + (item.slot + 1);
            if (pinning) return "固定应用 " + (item.slot + 1);
            if (choosing()) return item.primary ? "默认主应用" : "侧栏应用 " + item.slot;
            if (item.failed) return "无法打开 · 可移除后重试";
            if (!item.ready) return "正在打开…";
            return item.primary ? "主卡片" : "侧卡片 " + item.slot;
        }

        void bindIcon() { bindIcon(false); }

        void bindIcon(boolean force) {
            if (item == null) return;
            int version = catalog.iconVersion();
            if (AppCatalog.shouldSkipIconRebind(force, item.key.equals(renderedKey), renderedState, renderedVersion, version)) {
                return;
            }
            renderedState = renderIcon(icon, item.key, item.component, true);
            renderedKey = item.key;
            renderedVersion = version;
        }
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(ui);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private Button action(String value, int color) {
        Button button = new Button(ui);
        button.setText(value);
        button.setTextColor(color);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setBackgroundColor(Color.TRANSPARENT);
        return button;
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(ui);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        return view;
    }

    private int dp(float value) { return Math.round(value * ui.getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }
}
