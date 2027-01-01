package cn.paperfly.workbench;

import cn.paperfly.workbench.model.OpenCanvasPair;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Anchored panoramic view & layout picker for Open Canvas (全景屏). */
final class OpenCanvasLayoutPicker {
    private OpenCanvasLayoutPicker() {}

    static void show(Activity activity, View anchor, int occupiedCount, boolean panoramicTrio,
                     boolean compactPhone, int expandedCount, OpenCanvasPair pair,
                     boolean stacked, boolean overviewActive,
                     Consumer<WorkbenchDialog> showDialog,
                     Runnable onToggleOverview,
                     Runnable onSelectPanoramicTrio,
                     Consumer<OpenCanvasPair.Axis> onAxis,
                     Consumer<OpenCanvasSession.SplitRatio> onSelectSplitRatio,
                     IntConsumer onSelectExpandedCount) {
        if (occupiedCount < 1) return;
        String subtitle = occupiedCount == 1
                ? "默认三格全景姿态，轻点右侧或底部空位加号即可添入应用"
                : compactPhone && occupiedCount == 3
                ? "同屏时可直接操作三个应用，点窗口顶部的三点可临时放大"
                : compactPhone
                ? "手机端默认大窗露边切换，轻点或拖拉露边即可切窗，支持四指捏合总览"
                : occupiedCount == 2
                ? "默认三格全景骨架，也可切换双窗分屏并拖动分隔条调整比例"
                : "默认三大窗全景，平板可按需切换品字、左二右一或三列并排";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "全景屏", subtitle, 390)
                .menuSurface();
        if (anchor != null) dialog.anchoredTo(anchor);
        Context c = dialog.getContext();

        dialog.row(WorkbenchIcon.Kind.OPEN_CANVAS,
                overviewActive ? "退出全景总览" : "全景总览（四指捏合）",
                overviewActive ? "返回当前聚焦窗口" : "缩放虚拟画布，一览全部格位与空槽",
                false, false, onToggleOverview);
        dialog.divider();

        if (occupiedCount == 1) {
            addOption(dialog, c, "全景三格（大窗 + 空位）",
                    "主窗保持完整视野，右侧与底部空位点 + 添加第 2、3 个应用", true,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_FULL, true), false,
                    onSelectPanoramicTrio);
        } else if (occupiedCount == 2) {
            boolean isTrio = panoramicTrio;
            boolean isFull2 = !panoramicTrio && expandedCount == 2;
            boolean is55 = !panoramicTrio && expandedCount == 0 && pair.split() == .5f;
            boolean is73 = !panoramicTrio && expandedCount == 0 && pair.split() == .7f;
            boolean is37 = !panoramicTrio && expandedCount == 0 && pair.split() == .3f;

            addOption(dialog, c, "全景三格（含第 3 格 +）",
                    "双大窗左右露边切换，底部保留第 3 格加号空位", isTrio,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_FULL, isTrio), false,
                    onSelectPanoramicTrio);
            addOption(dialog, c, "双大窗虚拟屏",
                    "仅保留两个大窗互露边，不显示底部第 3 格空位", isFull2,
                    new SchematicPreview(c, SchematicPreview.Kind.TWO_FULL, isFull2, stacked), true,
                    () -> onSelectExpandedCount.accept(2));

            if (!compactPhone) {
                LinearLayout axes = new LinearLayout(c);
                axes.setOrientation(LinearLayout.HORIZONTAL);
                OpenCanvasPair.Axis activeAxis = panoramicTrio ? null : pair.axis();
                addAxis(dialog, axes, "自动", OpenCanvasPair.Axis.AUTO, activeAxis, onAxis);
                addAxis(dialog, axes, "左右分屏", OpenCanvasPair.Axis.SIDE_BY_SIDE, activeAxis, onAxis);
                addAxis(dialog, axes, "上下分屏", OpenCanvasPair.Axis.STACKED, activeAxis, onAxis);
                LinearLayout.LayoutParams axesLp = new LinearLayout.LayoutParams(-1, -2);
                axesLp.topMargin = WorkbenchUi.dp(c, 10);
                dialog.body.addView(axes, axesLp);
            }

            addOption(dialog, c, stacked ? "5:5 上下等分" : "5:5 左右等分",
                    stacked ? "上下各占一半" : "左右各占一半", is55,
                    new SchematicPreview(c, SchematicPreview.Kind.TWO_55, is55, stacked), true,
                    () -> onSelectSplitRatio.accept(OpenCanvasSession.SplitRatio.EQUAL));
            addOption(dialog, c, stacked ? "7:3 上大下小" : "7:3 左大右小",
                    stacked ? "继续下拉可展开上窗" : "继续右拉可展开左窗", is73,
                    new SchematicPreview(c, SchematicPreview.Kind.TWO_73, is73, stacked), true,
                    () -> onSelectSplitRatio.accept(OpenCanvasSession.SplitRatio.LEFT_WIDE));
            addOption(dialog, c, stacked ? "3:7 上小下大" : "3:7 左小右大",
                    stacked ? "继续上拉可展开下窗" : "继续左拉可展开右窗", is37,
                    new SchematicPreview(c, SchematicPreview.Kind.TWO_37, is37, stacked), true,
                    () -> onSelectSplitRatio.accept(OpenCanvasSession.SplitRatio.LEFT_NARROW));
        } else {
            boolean isAll3Full = panoramicTrio || expandedCount == OpenCanvasSession.MAX_VISIBLE;
            boolean isTStack = !isAll3Full && expandedCount == 1;
            boolean isLeft2Right1 = !isAll3Full && expandedCount == 2;
            boolean isCols3 = !isAll3Full && expandedCount == 0;

            addOption(dialog, c, "三大窗全景", "默认显示一个大窗，轻点或拖动露边切换应用", isAll3Full,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_FULL, isAll3Full), false,
                    onSelectPanoramicTrio);
            addOption(dialog, c, "三窗同屏等分", compactPhone
                            ? (stacked ? "从上到下排成三行" : "从左到右排成三列") : "拖动分隔条可放大窗口", isCols3,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_COLS, isCols3, compactPhone && stacked), true,
                    () -> onSelectExpandedCount.accept(0));
            addOption(dialog, c, "品字 2+1（上二下一）", compactPhone
                            ? "上方两窗并排，下方一窗占满整行" : "上方双半屏并排，下方满宽大窗，上下露边切换", isTStack,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_TSTACK, isTStack, compactPhone), true,
                    () -> onSelectExpandedCount.accept(1));
            addOption(dialog, c, "左二右一", compactPhone
                            ? "左侧两窗上下排列，右侧一窗占满整列" : "左列双大窗上下叠放、右列半屏；聚焦右窗一览三窗", isLeft2Right1,
                    new SchematicPreview(c, SchematicPreview.Kind.THREE_L2R1, isLeft2Right1, compactPhone), true,
                    () -> onSelectExpandedCount.accept(2));
        }
        showDialog.accept(dialog);
    }

    private static void addAxis(WorkbenchDialog dialog, LinearLayout axes, String label,
                                OpenCanvasPair.Axis axis, OpenCanvasPair.Axis current,
                                Consumer<OpenCanvasPair.Axis> onAxis) {
        Context c = axes.getContext();
        boolean selected = axis == current;
        TextView option = WorkbenchUi.text(c, label, 13, selected ? WorkbenchUi.ON_ACCENT : WorkbenchUi.INK);
        option.setGravity(Gravity.CENTER);
        option.setSelected(selected);
        option.setFocusable(true);
        option.setBackground(WorkbenchUi.touch(c, selected ? WorkbenchUi.ACCENT : WorkbenchUi.TILE, 12));
        option.setOnClickListener(v -> dialog.runAfterDismiss(() -> onAxis.accept(axis)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WorkbenchUi.dp(c, 44), 1);
        if (axes.getChildCount() > 0) lp.leftMargin = WorkbenchUi.dp(c, 6);
        axes.addView(option, lp);
    }

    private static void addOption(WorkbenchDialog dialog, Context c, String titleText, String descText,
                                  boolean selected, View preview, boolean topGap, Runnable onClick) {
        LinearLayout row = buildOptionRow(c, titleText, descText, selected, preview);
        row.setOnClickListener(v -> {
            if (selected) dialog.dismiss();
            else dialog.runAfterDismiss(onClick);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (topGap) lp.topMargin = WorkbenchUi.dp(c, 8);
        dialog.body.addView(row, lp);
    }

    private static LinearLayout buildOptionRow(Context c, String titleText, String descText,
                                               boolean selected, View preview) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(WorkbenchUi.dp(c, 58));
        row.setPadding(WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 9), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 9));
        row.setBackground(WorkbenchUi.touchBorder(c,
                selected ? 0x28ffffff : WorkbenchUi.TILE,
                selected ? 0x66ffffff : WorkbenchUi.LINE, 14));
        row.setFocusable(true);
        row.setSelected(selected);
        row.setContentDescription(titleText + "，" + (selected ? "当前排布，" : "") + descText);

        row.addView(preview, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 52), WorkbenchUi.dp(c, 36)));

        LinearLayout texts = WorkbenchUi.column(c);
        TextView title = WorkbenchUi.text(c, titleText, 14, WorkbenchUi.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setMaxLines(1);
        texts.addView(title);
        TextView desc = WorkbenchUi.text(c, descText, 12, WorkbenchUi.MUTED);
        desc.setMaxLines(2);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = WorkbenchUi.dp(c, 2);
        texts.addView(desc, dlp);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        tlp.leftMargin = WorkbenchUi.dp(c, 12);
        tlp.rightMargin = WorkbenchUi.dp(c, 8);
        row.addView(texts, tlp);

        if (selected) {
            row.addView(WorkbenchUi.icon(c, WorkbenchIcon.Kind.CHECK, WorkbenchUi.ACCENT),
                    new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 18), WorkbenchUi.dp(c, 18)));
        }
        return row;
    }

    private static final class SchematicPreview extends View {
        enum Kind { TWO_55, TWO_73, TWO_37, TWO_FULL, THREE_COLS, THREE_TSTACK, THREE_L2R1, THREE_FULL }

        private final Kind kind;
        private final boolean stacked;
        private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint peekPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SchematicPreview(Context c, Kind kind, boolean selected) {
            this(c, kind, selected, false);
        }

        SchematicPreview(Context c, Kind kind, boolean selected, boolean stacked) {
            super(c);
            this.kind = kind;
            this.stacked = stacked;
            float d = c.getResources().getDisplayMetrics().density;
            framePaint.setStyle(Paint.Style.STROKE);
            framePaint.setStrokeWidth(1.2f * d);
            framePaint.setColor(selected ? 0x99f2f4f7 : 0x55d8dde5);
            activePaint.setStyle(Paint.Style.FILL);
            activePaint.setColor(selected ? WorkbenchUi.ACCENT : 0x99d8dde5);
            peekPaint.setStyle(Paint.Style.FILL);
            peekPaint.setColor(selected ? 0x66e8edf5 : 0x44d8dde5);
        }

        @Override protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight();
            float pad = 2f * d, gap = 2.5f * d, r = 3.5f * d;
            canvas.drawRoundRect(pad, pad, w - pad, h - pad, 5f * d, 5f * d, framePaint);
            float l = pad + 2.5f * d, t = pad + 2.5f * d, ri = w - pad - 2.5f * d, b = h - pad - 2.5f * d;
            float iw = ri - l, ih = b - t;
            switch (kind) {
                case TWO_55:
                case TWO_73:
                case TWO_37:
                case TWO_FULL: {
                    float part = kind == Kind.TWO_55 ? .5f : kind == Kind.TWO_73 ? .7f : kind == Kind.TWO_37 ? .3f : .84f;
                    Paint first = kind == Kind.TWO_37 ? peekPaint : activePaint;
                    Paint second = kind == Kind.TWO_37 || kind == Kind.TWO_55 ? activePaint : peekPaint;
                    if (stacked) {
                        float end = t + (ih - gap) * part;
                        canvas.drawRoundRect(l, t, ri, end, r, r, first);
                        canvas.drawRoundRect(l, end + gap, ri, b, r, r, second);
                    } else {
                        float end = l + (iw - gap) * part;
                        canvas.drawRoundRect(l, t, end, b, r, r, first);
                        canvas.drawRoundRect(end + gap, t, ri, b, r, r, second);
                    }
                    break;
                }
                case THREE_COLS: {
                    if (stacked) {
                        float row = (ih - gap * 2f) / 3f;
                        for (int i = 0; i < 3; i++) {
                            float y = t + i * (row + gap);
                            canvas.drawRoundRect(l, y, ri, y + row, r, r, activePaint);
                        }
                        break;
                    }
                    float col = (iw - gap * 2f) / 3f;
                    canvas.drawRoundRect(l, t, l + col, b, r, r, activePaint);
                    canvas.drawRoundRect(l + col + gap, t, l + col * 2f + gap, b, r, r, activePaint);
                    canvas.drawRoundRect(l + (col + gap) * 2f, t, ri, b, r, r, activePaint);
                    break;
                }
                case THREE_TSTACK: {
                    float topH = stacked ? (ih - gap) / 2f : ih * 0.72f;
                    float halfW = (iw - gap) / 2f;
                    canvas.drawRoundRect(l, t, l + halfW, t + topH, r, r, activePaint);
                    canvas.drawRoundRect(l + halfW + gap, t, ri, t + topH, r, r, activePaint);
                    canvas.drawRoundRect(l, t + topH + gap, ri, b, r, r, stacked ? activePaint : peekPaint);
                    break;
                }
                case THREE_L2R1: {
                    float halfW = (iw - gap) / 2f;
                    float halfH = (ih - gap) / 2f;
                    canvas.drawRoundRect(l, t, l + halfW, t + halfH, r, r, stacked ? activePaint : peekPaint);
                    canvas.drawRoundRect(l, t + halfH + gap, l + halfW, b, r, r, stacked ? activePaint : peekPaint);
                    canvas.drawRoundRect(l + halfW + gap, t, ri, b, r, r, activePaint);
                    break;
                }
                case THREE_FULL: {
                    float mainW = iw * 0.80f;
                    float mainH = ih * 0.72f;
                    canvas.drawRoundRect(l, t, l + mainW, t + mainH, r, r, activePaint);
                    canvas.drawRoundRect(l + mainW + gap, t, ri, t + mainH, r, r, peekPaint);
                    canvas.drawRoundRect(l, t + mainH + gap, l + mainW, b, r, r, peekPaint);
                    break;
                }
            }
        }
    }
}
