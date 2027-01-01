package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import java.util.List;

/**
 * Lightweight zero-allocation structural backdrop & collapsed edge-handle layer for OneStep Craft:
 * - BACKDROP mode (behind live windows): fills crisp 2dp obsidian dark seams (0dp pure square windows,
 *   no wallpaper bleed, no harsh bright-white border overlays) and renders recessed empty slots with
 *   tactile circular "+" buttons.
 * - OVERLAY mode (above live windows): stays completely clean while expanded; when collapsed to
 *   fullscreen focus mode, draws the high-contrast charcoal + vermilion side-edge grab handle
 *   (legible on both pure-white and pure-black apps).
 */
@SuppressLint("ViewConstructor")
final class OneStepEmptySlotsView extends View {
    private final boolean overlay;
    private final Paint seamBackdrop = new Paint();
    private final Paint emptyFill = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint emptyWalnutGlaze = new Paint();
    private final Paint emptyTopSheen = new Paint();
    private final Paint plusCircleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plusCircleRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plusGlyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptyLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emptyLabelShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int emptyLabelShadowBaseAlpha;

    private final Paint handleShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleRim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleCore = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tempRect = new RectF();

    private final float density;
    private final float plusRadiusPx;
    private final float plusHalfPx;
    private final float handleVisualW;
    private final float handleVisualH;
    private final float handleCoreW;
    private final float handleCoreH;
    private final float handleEdgeInset;

    private final LinearGradient[] slotShaders = new LinearGradient[OneStepLayout.MAX_SIDE_SLOTS];
    private BitmapShader walnutShader;
    private OneStepCraftUi.Theme theme = OneStepCraftUi.Theme.DEFAULT;
    private OneStepLayout layout;
    private int filledSideCount;
    private float openProgress = 1f;

    OneStepEmptySlotsView(Context context) {
        this(context, false);
    }

    OneStepEmptySlotsView(Context context, boolean overlay) {
        super(context);
        this.overlay = overlay;
        this.density = context.getResources().getDisplayMetrics().density;
        this.plusRadiusPx = 15f * density;
        this.plusHalfPx = 6.5f * density;
        this.handleVisualW = 5f * density;
        this.handleVisualH = 38f * density;
        this.handleCoreW = 2f * density;
        this.handleCoreH = 12f * density;
        this.handleEdgeInset = 3.5f * density;

        seamBackdrop.setStyle(Paint.Style.FILL);
        emptyFill.setStyle(Paint.Style.FILL);
        emptyWalnutGlaze.setStyle(Paint.Style.FILL);
        emptyTopSheen.setStyle(Paint.Style.FILL);
        plusCircleFill.setStyle(Paint.Style.FILL);

        plusCircleRim.setStyle(Paint.Style.STROKE);
        plusCircleRim.setStrokeWidth(Math.max(1f, 0.9f * density));

        plusGlyph.setStyle(Paint.Style.STROKE);
        plusGlyph.setStrokeCap(Paint.Cap.ROUND);
        plusGlyph.setStrokeWidth(Math.max(1.5f, 1.6f * density));

        emptyLabelPaint.setTextSize(10f * density);
        emptyLabelPaint.setTextAlign(Paint.Align.CENTER);
        emptyLabelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        emptyLabelShadow.setTextSize(10f * density);
        emptyLabelShadow.setTextAlign(Paint.Align.CENTER);
        emptyLabelShadow.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        handleShadow.setStyle(Paint.Style.STROKE);
        handleShadow.setStrokeWidth(Math.max(2f, 2.2f * density));
        handleShadow.setColor(0x5A000000);

        handleFill.setStyle(Paint.Style.FILL);
        handleRim.setStyle(Paint.Style.STROKE);
        handleRim.setStrokeWidth(Math.max(1f, 1f * density));
        handleCore.setStyle(Paint.Style.FILL);
        handleCore.setColor(OneStepCraftUi.VERMILION);

        applyThemePaints();
        setClickable(false);
        setFocusable(false);
    }

    void setTheme(OneStepCraftUi.Theme nextTheme) {
        OneStepCraftUi.Theme resolved = nextTheme == null ? OneStepCraftUi.Theme.DEFAULT : nextTheme;
        if (this.theme == resolved) return;
        this.theme = resolved;
        applyThemePaints();
        rebuildSlotShaders();
        invalidate();
    }

    private void applyThemePaints() {
        boolean walnut = theme == OneStepCraftUi.Theme.WALNUT;
        boolean sage = theme == OneStepCraftUi.Theme.SAGE_GREEN;
        seamBackdrop.setColor(OneStepCraftUi.seamColor(theme));
        emptyFill.setColor(OneStepCraftUi.emptyTop(theme));
        // Subtle toasted caramel glaze over vertical walnut grain so empty slots evoke real T1 wooden tiles.
        emptyWalnutGlaze.setColor(0x284A240A);
        emptyTopSheen.setColor(walnut ? 0x38FFF2DA : (sage ? 0x18FFFFFF : 0x0EFFFFFF));
        plusCircleFill.setColor(walnut ? 0x444A240B : (sage ? 0x3A6E8E66 : 0xFF2E323A));
        plusCircleRim.setColor(walnut ? 0x62FFF2DA : (sage ? 0x4CFFFFFF : 0x30FFFFFF));
        plusGlyph.setColor(0xF5FFFFFF);
        emptyLabelPaint.setColor(walnut ? 0xF0FFF8EE : (sage ? 0xB8E6F2E4 : 0x82D8DDE6));
        int shadow = OneStepCraftUi.textShadowColor(theme);
        emptyLabelShadowBaseAlpha = (shadow >>> 24) & 0xFF;
        emptyLabelShadow.setColor(shadow);
        handleFill.setColor(walnut ? 0xE8633B1D : (sage ? 0xE63D553A : 0xDE22252C));
        handleRim.setColor(walnut ? 0xCCFFF4E0 : 0x9EFFFFFF);
    }

    private void rebuildSlotShaders() {
        if (overlay) return;
        for (int i = 0; i < slotShaders.length; i++) slotShaders[i] = null;
        if (layout != null && theme != OneStepCraftUi.Theme.WALNUT) {
            List<StageLayout.Bounds> slots = layout.sideSlotBounds();
            int count = Math.min(slots.size(), slotShaders.length);
            int top = OneStepCraftUi.emptyTop(theme);
            int bot = OneStepCraftUi.emptyBot(theme);
            for (int i = 0; i < count; i++) {
                StageLayout.Bounds b = slots.get(i);
                if (b.bottom > b.top) {
                    slotShaders[i] = new LinearGradient(
                            0f, b.top, 0f, b.bottom,
                            top, bot,
                            Shader.TileMode.CLAMP);
                }
            }
        }
    }

    void update(OneStepLayout layout, int filledSideCount, float openProgress) {
        int clampedCount = Math.max(0, filledSideCount);
        float clampedProgress = Math.max(0f, Math.min(1f, openProgress));
        if (this.layout == layout && this.filledSideCount == clampedCount
                && Float.compare(this.openProgress, clampedProgress) == 0) {
            return;
        }
        boolean layoutChanged = this.layout != layout;
        this.layout = layout;
        this.filledSideCount = clampedCount;
        this.openProgress = clampedProgress;
        if (layoutChanged) rebuildSlotShaders();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (layout == null) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (!overlay) {
            if (openProgress > 0.02f) {
                seamBackdrop.setAlpha(Math.round(0xFF * openProgress));
                float contentTop = layout.headerBounds().bottom * openProgress;
                canvas.drawRect(0f, contentTop, w, h, seamBackdrop);

                boolean walnut = theme == OneStepCraftUi.Theme.WALNUT;
                boolean sage = theme == OneStepCraftUi.Theme.SAGE_GREEN;
                int slotAlpha = Math.round(0xFF * openProgress);
                emptyFill.setAlpha(slotAlpha);
                emptyWalnutGlaze.setAlpha(Math.round(0x28 * openProgress));
                emptyTopSheen.setAlpha(Math.round((walnut ? 0x38 : (sage ? 0x18 : 0x0E)) * openProgress));
                plusCircleFill.setAlpha(Math.round((walnut ? 0x44 : (sage ? 0x3A : 0xFF)) * openProgress));
                plusCircleRim.setAlpha(Math.round((walnut ? 0x62 : (sage ? 0x4C : 0x30)) * openProgress));
                plusGlyph.setAlpha(Math.round(0xF5 * openProgress));
                emptyLabelPaint.setAlpha(Math.round((walnut ? 0xF0 : (sage ? 0xB8 : 0x82)) * openProgress));
                if (emptyLabelShadowBaseAlpha > 0) {
                    emptyLabelShadow.setAlpha(Math.round(emptyLabelShadowBaseAlpha * openProgress));
                }

                List<StageLayout.Bounds> slots = layout.sideSlotBounds();
                if (filledSideCount < slots.size()) {
                    if (walnut && walnutShader == null) {
                        walnutShader = OneStepCraftUi.newWalnutShader(true);
                    }
                    float shift = openProgress >= 1f
                            ? 0f
                            : (1f - openProgress) * layout.sideColumnBounds().width() * (layout.sideLeft() ? -1f : 1f);
                    float sheenH = Math.max(1f, density);
                    float minLabelW = 84f * density;
                    float minLabelH = 88f * density;
                    float r = plusRadiusPx;
                    float half = plusHalfPx;
                    for (int i = filledSideCount; i < slots.size(); i++) {
                        StageLayout.Bounds b = slots.get(i);
                        float left = b.left + shift;
                        float right = b.right + shift;
                        float bw = right - left;
                        float bh = b.bottom - b.top;
                        if (bw <= 0f || bh <= 0f) continue;
                        if (walnut && walnutShader != null) {
                            emptyFill.setShader(walnutShader);
                            canvas.drawRect(left, b.top, right, b.bottom, emptyFill);
                            canvas.drawRect(left, b.top, right, b.bottom, emptyWalnutGlaze);
                        } else {
                            emptyFill.setShader(i < slotShaders.length ? slotShaders[i] : null);
                            canvas.drawRect(left, b.top, right, b.bottom, emptyFill);
                        }
                        canvas.drawRect(left, b.top, right, b.top + sheenH, emptyTopSheen);

                        boolean showLabel = bw >= minLabelW && bh >= minLabelH;
                        float cx = (left + right) * 0.5f;
                        float cy = (b.top + b.bottom) * 0.5f - (showLabel ? 7f * density : 0f);
                        float circleR = Math.min(r, Math.min(bw, bh) * 0.24f);
                        float cross = Math.min(half, circleR * 0.45f);
                        canvas.drawCircle(cx, cy, circleR, plusCircleFill);
                        canvas.drawCircle(cx, cy, circleR, plusCircleRim);
                        canvas.drawLine(cx - cross, cy, cx + cross, cy, plusGlyph);
                        canvas.drawLine(cx, cy - cross, cx, cy + cross, plusGlyph);
                        if (showLabel) {
                            float ty = cy + circleR + 14f * density;
                            if (emptyLabelShadowBaseAlpha > 0) {
                                canvas.drawText("空活窗位", cx, ty + 0.75f * density, emptyLabelShadow);
                            }
                            canvas.drawText("空活窗位", cx, ty, emptyLabelPaint);
                        }
                    }
                }
            }
            return;
        }

        // Overlay pass stays clean when expanded (0 ugly white borders over live windows).
        // When collapsed into focus mode, render the high-contrast charcoal + vermilion edge handle.
        if (openProgress < 0.25f) {
            float factor = 1f - (openProgress / 0.25f);
            StageLayout.Bounds hb = layout.edgeHandleBounds();
            if (hb.width() <= 0f || hb.height() <= 0f) return;

            float cy = (hb.top + hb.bottom) * 0.5f;
            float left = layout.sideLeft()
                    ? hb.left + handleEdgeInset
                    : hb.right - handleEdgeInset - handleVisualW;
            float top = cy - handleVisualH * 0.5f;
            float radius = handleVisualW * 0.5f;

            boolean walnut = theme == OneStepCraftUi.Theme.WALNUT;
            boolean sage = theme == OneStepCraftUi.Theme.SAGE_GREEN;
            handleShadow.setAlpha(Math.round(0x5A * factor));
            handleFill.setAlpha(Math.round((walnut ? 0xE8 : (sage ? 0xE6 : 0xDE)) * factor));
            handleRim.setAlpha(Math.round((walnut ? 0xCC : 0x9E) * factor));
            handleCore.setAlpha(Math.round(0xFF * factor));

            tempRect.set(left, top, left + handleVisualW, top + handleVisualH);
            canvas.drawRoundRect(tempRect, radius, radius, handleShadow);
            canvas.drawRoundRect(tempRect, radius, radius, handleFill);
            canvas.drawRoundRect(tempRect, radius, radius, handleRim);

            float coreLeft = left + (handleVisualW - handleCoreW) * 0.5f;
            float coreTop = cy - handleCoreH * 0.5f;
            tempRect.set(coreLeft, coreTop, coreLeft + handleCoreW, coreTop + handleCoreH);
            canvas.drawRoundRect(tempRect, handleCoreW * 0.5f, handleCoreW * 0.5f, handleCore);
        }
    }
}
