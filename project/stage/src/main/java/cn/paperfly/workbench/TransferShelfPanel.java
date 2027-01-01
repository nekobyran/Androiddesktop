package cn.paperfly.workbench;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.Bitmap;
import android.widget.ImageView;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Short taps select destinations, checkboxes form batches, long presses drag out into the scene. */
final class TransferShelfPanel extends LinearLayout {
    private static final ColorStateList CHECK_TINT = new ColorStateList(
            new int[][]{{android.R.attr.state_checked}, {}},
            new int[]{TransferActionMenu.MINT, TransferActionMenu.MUTED});

    interface Actions {
        boolean contentGrabEnabled();
        void setContentGrabEnabled(boolean enabled);
        Bitmap preview(String uri);
        void send(String id, View dragOrigin, boolean system);
        void remove(String id);
        void clear();
        void dismiss();
    }

    private final TransferShelf shelf;
    private final Actions actions;
    private final TransferMenuDrag handles;
    private final TextView title;
    private final TextView clear;
    private final Button choose;
    private final Button share;
    private final LinearLayout rows;

    TransferShelfPanel(Context context, TransferShelf shelf, Actions actions, TransferMenuDrag handles) {
        super(context);
        this.shelf = shelf;
        this.actions = actions;
        this.handles = handles;
        setOrientation(VERTICAL);
        setBackground(WorkbenchUi.shape(context, TransferActionMenu.PAPER, 26));
        setElevation(dp(12));
        setClickable(true);
        setPadding(dp(12), dp(4), dp(12), dp(12));
        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        title = WorkbenchUi.text(context, "", 16, TransferActionMenu.INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(6), 0, 0, 0);
        header.addView(title, new LayoutParams(0, -2, 1));
        clear = WorkbenchUi.text(context, "清空", 14, 0xffb64235);
        clear.setGravity(Gravity.CENTER);
        clear.setBackground(WorkbenchUi.touch(context, 0, 12));
        clear.setOnClickListener(v -> {
            if ("清空".contentEquals(clear.getText())) {
                clear.setText("确认清空");
            } else {
                actions.clear();
                refresh();
            }
        });
        header.addView(clear, new LayoutParams(dp(76), dp(48)));
        android.widget.ImageView close = WorkbenchUi.iconButton(context, WorkbenchIcon.Kind.CLOSE, "收起暂存架");
        close.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.CLOSE, TransferActionMenu.INK));
        close.setOnClickListener(v -> actions.dismiss());
        header.addView(close, new LayoutParams(dp(48), dp(48)));
        addView(header);
        ScrollView scroller = new ScrollView(context);
        rows = WorkbenchUi.column(context);
        scroller.addView(rows, new ScrollView.LayoutParams(-1, -2));
        addView(scroller, new LayoutParams(-1, -2, 1));
        LinearLayout footer = new LinearLayout(context);
        share = WorkbenchUi.button(context, "系统分享", false);
        share.setTextColor(TransferActionMenu.INK);
        share.setBackground(WorkbenchUi.touch(context, TransferActionMenu.TILE, 16));
        share.setOnClickListener(v -> actions.send(null, null, true));
        footer.addView(share, new LayoutParams(0, -2, 1));
        choose = WorkbenchUi.button(context, "", true);
        choose.setTextColor(TransferActionMenu.TILE);
        choose.setBackground(WorkbenchUi.touch(context, TransferActionMenu.INK, 16));
        choose.setOnClickListener(v -> actions.send(null, null, false));
        choose.setOnLongClickListener(v -> { actions.send(null, v, false); return true; });
        if (handles != null) handles.bind(choose, (x, y) -> actions.send(null, choose, false), null);
        LayoutParams lp = new LayoutParams(0, -2, 1.35f);
        lp.setMarginStart(dp(8));
        footer.addView(choose, lp);
        addView(footer);
        refresh();
    }

    private int dp(int value) { return WorkbenchUi.dp(getContext(), value); }

    private void syncSelection() {
        int count = shelf.selectedCount();
        clear.setText("清空");
        choose.setText(count == 0 ? "勾选后批量发送" : "发送 " + count + " 项");
        for (Button button : new Button[]{choose, share}) {
            button.setEnabled(count > 0);
            button.setAlpha(count > 0 ? 1f : .48f);
        }
    }

    private void refresh() {
        Context context = getContext();
        boolean empty = shelf.size() == 0;
        title.setText(empty ? "暂存架" : "暂存架 · " + shelf.size());
        clear.setVisibility(empty ? GONE : VISIBLE);
        ((View) choose.getParent()).setVisibility(empty ? GONE : VISIBLE);
        rows.removeAllViews();
        android.widget.Switch grab = new android.widget.Switch(context);
        grab.setText("长按抓取文字和图片");
        grab.setTextSize(14);
        grab.setTextColor(TransferActionMenu.INK);
        grab.setChecked(actions.contentGrabEnabled());
        grab.setMinHeight(dp(48));
        grab.setPadding(dp(6), 0, dp(6), 0);
        grab.setOnCheckedChangeListener((button, checked) -> actions.setContentGrabEnabled(checked));
        rows.addView(grab, new LayoutParams(-1, -2));
        String gesture = handles != null ? "双指" : "长按";
        TextView tip = WorkbenchUi.text(context, empty
                ? "关闭后所有应用保留原来的长按操作，原生文件拖放仍可用。\n\n" + gesture + "将内容拖到顶部中央或怀旧服顶栏的暂存键，松手暂存。也可在系统分享中选择「传到工作台窗口」，再点「暂存」。\n\n切换模式保留素材，退出工作台后清空。"
                : "轻点选窗口，" + gesture + "拖出。勾选多项后可一起发送，退出工作台后清空。", 13, TransferActionMenu.MUTED);
        tip.setPadding(dp(6), dp(4), dp(6), dp(12));
        rows.addView(tip);
        for (OneStepTrayState.TrayItem item : shelf.items()) {
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(WorkbenchUi.shape(context, TransferActionMenu.TILE, 12));
            CheckBox check = new CheckBox(context);
            check.setButtonTintList(CHECK_TINT);
            check.setContentDescription("选择 " + item.title);
            check.setChecked(shelf.selected(item.id));
            check.setGravity(Gravity.CENTER);
            check.setOnCheckedChangeListener((button, checked) -> {
                if (checked != shelf.selected(item.id)) shelf.toggle(item.id);
                syncSelection();
            });
            row.addView(check, new LayoutParams(dp(44), dp(54)));
            WorkbenchIcon.Kind kind = item.hasText() ? WorkbenchIcon.Kind.CLIPBOARD :
                    item.isVisual() ? WorkbenchIcon.Kind.IMAGE : WorkbenchIcon.Kind.FOLDER;
            ImageView type = WorkbenchUi.icon(context, kind, TransferActionMenu.MUTED);
            Bitmap thumbnail = item.isVisual() && item.hasUri() ? actions.preview(item.contentUri) : null;
            if (thumbnail != null && !thumbnail.isRecycled()) type.setImageBitmap(thumbnail);
            else type.setPadding(dp(6), dp(6), dp(6), dp(6));
            row.addView(type, new LayoutParams(dp(36), dp(36)));
            LinearLayout itemView = WorkbenchUi.column(context);
            itemView.setGravity(Gravity.CENTER_VERTICAL);
            itemView.setFocusable(true);
            itemView.setBackground(WorkbenchUi.touch(context, 0, 12));
            itemView.setMinimumHeight(dp(54));
            itemView.setPadding(dp(10), dp(6), 0, dp(6));
            TextView caption = WorkbenchUi.text(context, item.title, 14, TransferActionMenu.INK);
            caption.setSingleLine(true);
            caption.setEllipsize(TextUtils.TruncateAt.END);
            itemView.addView(caption);
            String detail = item.hasText() ? "文字" : (item.isVisual() ? "图片" : "文件") + " · " + item.mimeType;
            itemView.addView(WorkbenchUi.text(context, detail, 12, TransferActionMenu.MUTED));
            itemView.setOnClickListener(v -> actions.send(item.id, null, false));
            itemView.setOnLongClickListener(v -> { actions.send(item.id, v, false); return true; });
            if (handles != null) handles.bind(itemView, (x, y) -> actions.send(item.id, itemView, false), null);
            type.setOnClickListener(v -> itemView.performClick());
            type.setOnLongClickListener(v -> itemView.performLongClick());
            if (handles != null) handles.bind(type, (x, y) -> actions.send(item.id, type, false), null);
            row.addView(itemView, new LayoutParams(0, -2, 1));
            android.widget.ImageView remove = WorkbenchUi.iconButton(context, WorkbenchIcon.Kind.TRASH, "移除 " + item.title);
            remove.setImageDrawable(new WorkbenchIcon(WorkbenchIcon.Kind.TRASH, TransferActionMenu.MUTED));
            remove.setOnClickListener(v -> { actions.remove(item.id); refresh(); });
            row.addView(remove, new LayoutParams(dp(46), dp(46)));
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.bottomMargin = dp(6);
            rows.addView(row, lp);
        }
        syncSelection();
    }
}
