package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;

final class ParallelSlotPicker {
    static final class Slot {
        final String cardId, title;
        final int number;
        Slot(String cardId, String title, int number) {
            this.cardId = cardId;
            this.title = title;
            this.number = number;
        }
    }

    private ParallelSlotPicker() {}

    static void show(Activity activity, List<Slot> slots, Consumer<String> select, Consumer<Dialog> show) {
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "选择替换格位", "四个格位都已占用", 440);
        TextView explanation = WorkbenchUi.text(activity, "新应用将替换所选格位，原应用仍可从 Dock 调回。", 13, WorkbenchUi.MUTED);
        explanation.setMaxLines(2);
        dialog.body.addView(explanation);
        LinearLayout rows = WorkbenchUi.column(activity);
        rows.setPadding(0, WorkbenchUi.dp(activity, 8), 0, 0);
        for (Slot slot : slots) {
            LinearLayout row = WorkbenchUi.row(activity, WorkbenchIcon.Kind.APPS,
                    "格位 " + slot.number + " · " + slot.title, "替换这个格位", true, false);
            row.setOnClickListener(v -> dialog.runAfterDismiss(() -> select.accept(slot.cardId)));
            rows.addView(row);
        }
        dialog.body.addView(rows);
        dialog.action("取消", false, dialog::dismiss);
        show.accept(dialog);
    }
}
