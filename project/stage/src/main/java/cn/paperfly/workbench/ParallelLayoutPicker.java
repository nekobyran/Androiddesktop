package cn.paperfly.workbench;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Visual thumbnail picker for Multitask mode layouts (2, 3, or 4 tiles), inspired by vivo X Fold6 Workbench. */
final class ParallelLayoutPicker {
    static final class Section {
        final String title;
        final List<ParallelLayout.Preset> presets;

        Section(String title, List<ParallelLayout.Preset> presets) {
            this.title = title;
            this.presets = Collections.unmodifiableList(presets);
        }
    }

    private ParallelLayoutPicker() {}

    static List<Section> sectionsFor(int visibleCount, int totalCount) {
        int maxCount = Math.min(ParallelSession.MAX_VISIBLE, Math.max(visibleCount, totalCount));
        if (maxCount < 2) return Collections.emptyList();
        List<Section> sections = new ArrayList<>(3);
        sections.add(new Section("两分屏", ParallelLayout.Preset.forCount(2)));
        if (maxCount >= 3) {
            sections.add(new Section("三分屏", ParallelLayout.Preset.forCount(3)));
        }
        List<ParallelLayout.Preset> fourPresets = maxCount >= 4
                ? ParallelLayout.Preset.forCount(4)
                : Collections.singletonList(ParallelLayout.Preset.FOUR_GRID);
        sections.add(new Section("四分屏", fourPresets));
        return sections;
    }

    static void show(Activity activity, View anchor, int tileCount, int totalCount, ParallelLayout.Preset current,
                     Consumer<Dialog> show, Consumer<ParallelLayout.Preset> onSelect) {
        List<Section> sections = sectionsFor(tileCount, totalCount);
        if (sections.isEmpty()) return;
        int maxCount = Math.min(ParallelSession.MAX_VISIBLE, Math.max(tileCount, totalCount));
        int columns = maxCount >= 3 ? 3 : 2;
        int dialogWidth = columns == 2 ? 320 : 420;
        String subtitle = totalCount > tileCount
                ? "当前显示 " + tileCount + " 窗（共 " + totalCount + " 个应用）· 自动记忆偏好"
                : "当前 " + tileCount + " 个窗口 · 自动记忆各窗口数偏好";
        WorkbenchDialog dialog = new WorkbenchDialog(activity, "多窗布局", subtitle, dialogWidth);
        if (anchor != null) dialog.anchoredTo(anchor);
        Context c = dialog.getContext();
        LinearLayout container = WorkbenchUi.column(c);
        for (int s = 0; s < sections.size(); s++) {
            Section section = sections.get(s);
            TextView heading = WorkbenchUi.text(c, section.title, 11.5f, WorkbenchUi.MUTED_READABLE);
            heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            heading.setAccessibilityHeading(true);
            LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(-1, -2);
            headLp.topMargin = s == 0 ? 0 : WorkbenchUi.dp(c, 12);
            headLp.bottomMargin = WorkbenchUi.dp(c, 6);
            container.addView(heading, headLp);

            List<ParallelLayout.Preset> presets = section.presets;
            for (int start = 0; start < presets.size(); start += columns) {
                LinearLayout row = new LinearLayout(c);
                row.setBaselineAligned(false);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (start > 0) rowLp.topMargin = WorkbenchUi.dp(c, 10);
                for (int col = 0; col < columns; col++) {
                    int index = start + col;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                    if (col > 0) lp.leftMargin = WorkbenchUi.dp(c, 10);
                    if (index >= presets.size()) {
                        row.addView(new View(c), lp);
                        continue;
                    }
                    ParallelLayout.Preset preset = presets.get(index);
                    boolean selected = preset == current;
                    LinearLayout card = WorkbenchUi.column(c);
                    card.setGravity(Gravity.CENTER);
                    card.setPadding(WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 12), WorkbenchUi.dp(c, 10), WorkbenchUi.dp(c, 10));
                    card.setBackground(WorkbenchUi.touchBorder(c,
                            selected ? 0x26f2f4f7 : WorkbenchUi.TILE,
                            selected ? WorkbenchUi.ACCENT : WorkbenchUi.LINE, 16));
                    card.setFocusable(true);
                    card.setContentDescription(preset.label + (selected ? "，当前布局" : ""));
                    ThumbnailView thumb = new ThumbnailView(c, preset, selected);
                    card.addView(thumb, new LinearLayout.LayoutParams(WorkbenchUi.dp(c, 74), WorkbenchUi.dp(c, 48)));
                    TextView label = WorkbenchUi.text(c, preset.label, 12, selected ? WorkbenchUi.ACCENT : WorkbenchUi.INK);
                    label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    label.setGravity(Gravity.CENTER);
                    label.setSingleLine(true);
                    LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(-1, -2);
                    labelLp.topMargin = WorkbenchUi.dp(c, 8);
                    card.addView(label, labelLp);
                    card.setOnClickListener(v -> dialog.runAfterDismiss(() -> onSelect.accept(preset)));
                    row.addView(card, lp);
                }
                container.addView(row, rowLp);
            }
        }
        dialog.body.addView(container);
        show.accept(dialog);
    }

    private static final class ThumbnailView extends View {
        private final ParallelLayout.Preset preset;
        private final boolean selected;
        private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tilePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint primaryTilePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        ThumbnailView(Context context, ParallelLayout.Preset preset, boolean selected) {
            super(context);
            this.preset = preset;
            this.selected = selected;
            framePaint.setStyle(Paint.Style.STROKE);
            framePaint.setStrokeWidth(WorkbenchUi.dp(context, 1));
            framePaint.setColor(selected ? 0x58ffffff : 0x26ffffff);
            tilePaint.setStyle(Paint.Style.FILL);
            tilePaint.setColor(selected ? 0x78f2f4f7 : 0x38e0e4ea);
            primaryTilePaint.setStyle(Paint.Style.FILL);
            primaryTilePaint.setColor(selected ? 0xdcf2f4f7 : 0x62e0e4ea);
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 4 || h <= 4) return;
            float d = getResources().getDisplayMetrics().density;
            float pad = 3f * d;
            rect.set(pad / 2f, pad / 2f, w - pad / 2f, h - pad / 2f);
            canvas.drawRoundRect(rect, 6f * d, 6f * d, framePaint);

            float[] fractions = new float[ParallelLayout.Axis.values().length];
            for (ParallelLayout.Axis axis : ParallelLayout.Axis.values()) {
                fractions[axis.ordinal()] = ParallelLayout.defaultFraction(preset, axis);
            }
            int simW = 300, simH = 200;
            ParallelLayout layout = new ParallelLayout(simW, simH, 2f, preset.tileCount, fractions, ParallelLayout.PAIR_AUTO, preset);
            float innerL = pad + 1.5f * d, innerT = pad + 1.5f * d;
            float innerW = w - innerL * 2f, innerH = h - innerT * 2f;
            float sx = innerW / (simW - 24f), sy = innerH / simH;
            float maxArea = 0f;
            for (int i = 0; i < layout.tileCount(); i++) {
                StageLayout.Bounds b = layout.tile(i);
                maxArea = Math.max(maxArea, b.width() * b.height());
            }
            float tileRadius = 3.2f * d;
            for (int i = 0; i < layout.tileCount(); i++) {
                StageLayout.Bounds b = layout.tile(i);
                float area = b.width() * b.height();
                boolean isLarge = area >= maxArea * .95f && layout.tileCount() > 2 && preset != ParallelLayout.Preset.FOUR_GRID && preset != ParallelLayout.Preset.THREE_COLUMNS;
                rect.set(
                        innerL + (b.left - 12f) * sx,
                        innerT + b.top * sy,
                        innerL + (b.right - 12f) * sx,
                        innerT + b.bottom * sy);
                canvas.drawRoundRect(rect, tileRadius, tileRadius, isLarge ? primaryTilePaint : tilePaint);
            }
        }
    }
}
