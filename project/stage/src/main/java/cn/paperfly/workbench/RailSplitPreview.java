package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** A gesture-local frosted-glass overlay. Live windows stay at their current sizes until release. */
@SuppressLint("ViewConstructor")
final class RailSplitPreview extends View {
    private static final float POS_SMOOTH_SPEED = 24f;
    private static final float ENTER_SMOOTH_SPEED = 26f;
    private static final float EXIT_SMOOTH_SPEED = 30f;

    private final SplitDrop plan;
    private final View oldDivider;
    private final float[] dividers;
    private final float density;
    private final float outerRadius;
    private final boolean wasSplit;

    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inactiveDimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inactiveRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint targetFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint targetRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleGripPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconIdleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconIdleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final LinearGradient targetShader;
    private final RectF currentTarget = new RectF();
    private final RectF goalTarget = new RectF();
    private final RectF paneRect = new RectF();
    private final RectF badgeRect = new RectF();
    private final float baseline;

    private SplitDrop.Slot shown;
    private SplitDrop.Slot drawn;
    private float revealAlpha;
    private float targetAlpha;
    private boolean hasTargetRect;
    private boolean animating;
    private long lastFrameMs;

    private final Runnable frameTicker = new Runnable() {
        @Override public void run() {
            animating = false;
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.05f, Math.max(0.004f, (now - lastFrameMs) / 1000f));
            lastFrameMs = now;
            boolean more = false;

            if (hasTargetRect) {
                float posStep = 1f - (float) Math.exp(-dt * POS_SMOOTH_SPEED);
                currentTarget.left += (goalTarget.left - currentTarget.left) * posStep;
                currentTarget.top += (goalTarget.top - currentTarget.top) * posStep;
                currentTarget.right += (goalTarget.right - currentTarget.right) * posStep;
                currentTarget.bottom += (goalTarget.bottom - currentTarget.bottom) * posStep;
                if (Math.abs(goalTarget.left - currentTarget.left) > 0.5f
                        || Math.abs(goalTarget.top - currentTarget.top) > 0.5f
                        || Math.abs(goalTarget.right - currentTarget.right) > 0.5f
                        || Math.abs(goalTarget.bottom - currentTarget.bottom) > 0.5f) {
                    more = true;
                } else {
                    currentTarget.set(goalTarget);
                }
            }

            float speed = targetAlpha > revealAlpha ? ENTER_SMOOTH_SPEED : EXIT_SMOOTH_SPEED;
            float alphaStep = 1f - (float) Math.exp(-dt * speed);
            float alphaDiff = targetAlpha - revealAlpha;
            if (Math.abs(alphaDiff) > 0.01f) {
                revealAlpha += alphaDiff * alphaStep;
                more = true;
            } else {
                revealAlpha = targetAlpha;
            }

            oldDivider.setAlpha(1f - revealAlpha);
            if (targetAlpha <= 0f && revealAlpha <= 0.01f) {
                finishHidden();
                return;
            }

            invalidate();
            if (more) {
                animating = true;
                postOnAnimation(this);
            }
        }
    };

    RailSplitPreview(Context context, SplitDrop plan, View oldDivider, float density, int cardCornerRadiusDp) {
        super(context);
        this.plan = plan;
        this.oldDivider = oldDivider;
        this.density = density;
        this.outerRadius = Math.max(0f, cardCornerRadiusDp) * density;
        this.wasSplit = plan.target.apps.size() > 1;
        dividers = new float[plan.target.apps.size() + plan.incoming - 1];

        setVisibility(INVISIBLE);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        scrimPaint.setStyle(Paint.Style.FILL);
        scrimPaint.setColor(0xc40e121a);

        inactiveDimPaint.setStyle(Paint.Style.FILL);
        inactiveDimPaint.setColor(0x200c1017);

        inactiveRimPaint.setStyle(Paint.Style.STROKE);
        inactiveRimPaint.setStrokeWidth(1.1f * density);
        inactiveRimPaint.setColor(wasSplit ? 0x52ffffff : 0x587aa8e8);

        StageLayout.Bounds area = plan.split.bounds();
        targetShader = new LinearGradient(
                0f, area.top, 0f, Math.max(area.top + 1f, area.bottom),
                wasSplit
                        ? new int[]{0xf033588a, 0xe825426b, 0xe21c3354}
                        : new int[]{0x5a68aeff, 0x404c92f5, 0x303978e0},
                new float[]{0f, 0.38f, 1f},
                Shader.TileMode.CLAMP);
        targetFillPaint.setStyle(Paint.Style.FILL);
        targetFillPaint.setShader(targetShader);

        targetRimPaint.setStyle(Paint.Style.STROKE);
        targetRimPaint.setStrokeWidth(2.2f * density);
        targetRimPaint.setColor(wasSplit ? 0xf599cbff : 0xf272b2ff);

        dividerLinePaint.setStyle(Paint.Style.STROKE);
        dividerLinePaint.setStrokeCap(Paint.Cap.ROUND);
        dividerLinePaint.setStrokeWidth(1.25f * density);
        dividerLinePaint.setColor(wasSplit ? 0x48ffffff : 0x44141820);

        handleBgPaint.setStyle(Paint.Style.FILL);
        handleBgPaint.setColor(0xc414171d);

        handleRimPaint.setStyle(Paint.Style.STROKE);
        handleRimPaint.setStrokeWidth(0.9f * density);
        handleRimPaint.setColor(0x46ffffff);

        handleGripPaint.setStyle(Paint.Style.FILL);
        handleGripPaint.setColor(WorkbenchUi.INK);

        badgeShadowPaint.setStyle(Paint.Style.FILL);
        badgeShadowPaint.setColor(0x36000000);

        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(0xed14171d);

        badgeRimPaint.setStyle(Paint.Style.STROKE);
        badgeRimPaint.setStrokeWidth(1f * density);
        badgeRimPaint.setColor(0x4cffffff);

        iconActivePaint.setStyle(Paint.Style.FILL);
        iconActivePaint.setColor(0xff9ecbff);

        iconIdleFillPaint.setStyle(Paint.Style.FILL);
        iconIdleFillPaint.setColor(0x28ffffff);

        iconIdleRimPaint.setStyle(Paint.Style.STROKE);
        iconIdleRimPaint.setStrokeWidth(0.9f * density);
        iconIdleRimPaint.setColor(0x68ffffff);

        textPaint.setColor(WorkbenchUi.INK);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTextSize(13.5f * density);
        baseline = -(textPaint.ascent() + textPaint.descent()) / 2f;
    }

    void show(SplitDrop.Slot slot) {
        if (shown == slot) return;
        shown = slot;
        if (slot != null) {
            boolean wasHidden = drawn == null || revealAlpha < 0.02f;
            drawn = slot;
            plan.railDividers(slot, dividers);
            computeTargetRect(slot, goalTarget);
            if (wasHidden || !hasTargetRect) {
                float bloom = Math.min(10f * density, Math.min(goalTarget.width(), goalTarget.height()) * 0.14f);
                currentTarget.set(goalTarget.left + bloom, goalTarget.top + bloom,
                        goalTarget.right - bloom, goalTarget.bottom - bloom);
                hasTargetRect = true;
            }
            if (revealAlpha < 0.24f) revealAlpha = 0.24f;
            targetAlpha = 1f;
            oldDivider.setAlpha(1f - revealAlpha);
            if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            invalidate();
            scheduleFrame();
        } else {
            targetAlpha = 0f;
            if (revealAlpha <= 0.01f) {
                finishHidden();
            } else {
                scheduleFrame();
            }
        }
    }

    void clear() {
        removeCallbacks(frameTicker);
        animating = false;
        shown = null;
        finishHidden();
    }

    @Override protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }

    private void finishHidden() {
        drawn = null;
        hasTargetRect = false;
        revealAlpha = 0f;
        targetAlpha = 0f;
        oldDivider.setAlpha(1f);
        if (getVisibility() != INVISIBLE) setVisibility(INVISIBLE);
    }

    private void scheduleFrame() {
        if (!animating) {
            animating = true;
            lastFrameMs = SystemClock.uptimeMillis();
            postOnAnimation(frameTicker);
        }
    }

    private void computePaneRect(SplitDrop.Slot slot, int index, RectF out) {
        StageLayout.Bounds area = plan.split.bounds();
        boolean across = slot.horizontal();
        float gap = across ? plan.split.gapX() : plan.split.gapY();
        float edgeInset = 5f * density;
        float dividerHalf = gap * 0.5f + 1.5f * density;
        float start = index == 0 ? (across ? area.left : area.top) + edgeInset : dividers[index - 1] + dividerHalf;
        float stop = index == dividers.length ? (across ? area.right : area.bottom) - edgeInset : dividers[index] - dividerHalf;
        if (stop < start) {
            float mid = (start + stop) * 0.5f;
            start = mid;
            stop = mid;
        }
        if (across) out.set(start, area.top + edgeInset, stop, area.bottom - edgeInset);
        else out.set(area.left + edgeInset, start, area.right - edgeInset, stop);
    }

    private void computeTargetRect(SplitDrop.Slot slot, RectF out) {
        int first = slot.index();
        int last = Math.min(dividers.length, first + plan.incoming - 1);
        computePaneRect(slot, first, out);
        if (last > first) {
            computePaneRect(slot, last, paneRect);
            out.union(paneRect);
        }
    }

    private float paneCornerRadius(float width, float height) {
        float preferred = outerRadius > 0f ? Math.max(10f * density, outerRadius - 5f * density) : 12f * density;
        return Math.min(preferred, Math.min(width, height) * 0.25f);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (drawn == null || revealAlpha <= 0.01f) return;
        StageLayout.Bounds area = plan.split.bounds();
        boolean across = drawn.horizontal();
        float a = revealAlpha;

        // 1. Existing splits use a smoked frosted backdrop to silence obsolete divider gaps.
        if (wasSplit) {
            scrimPaint.setAlpha(Math.round(0xc4 * a));
            canvas.drawRoundRect(area.left, area.top, area.right, area.bottom, outerRadius, outerRadius, scrimPaint);
        }

        // 2. Non-target panes: subtle dim (single-window only) and crisp frosted outline.
        for (int i = 0; i <= dividers.length; i++) {
            boolean active = i >= drawn.index() && i < drawn.index() + plan.incoming;
            if (active) continue;
            computePaneRect(drawn, i, paneRect);
            if (paneRect.width() <= 2f || paneRect.height() <= 2f) continue;
            float r = paneCornerRadius(paneRect.width(), paneRect.height());
            if (!wasSplit) {
                inactiveDimPaint.setAlpha(Math.round(0x1c * a));
                canvas.drawRoundRect(paneRect, r, r, inactiveDimPaint);
            }
            inactiveRimPaint.setAlpha(Math.round((wasSplit ? 0x52 : 0x58) * a));
            canvas.drawRoundRect(paneRect, r, r, inactiveRimPaint);
        }

        // 3. Hero luminous frosted glass drop-zone card (smoothly morphed).
        boolean hasActiveTarget = hasTargetRect && currentTarget.width() > 2f && currentTarget.height() > 2f;
        if (hasActiveTarget) {
            drawActivePane(canvas, currentTarget, a);
        }

        // 4. Sleek floating divider guides + handles (above panes so multi-app incoming groups stay readable).
        for (float pos : dividers) {
            drawDivider(canvas, area, across, pos, a);
        }

        // 5. Floating frosted glass badge capsule stays topmost.
        if (hasActiveTarget) {
            drawBadge(canvas, area, currentTarget, drawn, a);
        }
    }

    private void drawActivePane(Canvas canvas, RectF rect, float a) {
        float r = paneCornerRadius(rect.width(), rect.height());

        targetFillPaint.setAlpha(Math.round(255 * a));
        canvas.drawRoundRect(rect, r, r, targetFillPaint);

        float strokeInset = 1.1f * density;
        targetRimPaint.setAlpha(Math.round((wasSplit ? 0xf5 : 0xf2) * a));
        canvas.drawRoundRect(rect.left + strokeInset, rect.top + strokeInset,
                rect.right - strokeInset, rect.bottom - strokeInset,
                Math.max(2f, r - strokeInset), Math.max(2f, r - strokeInset), targetRimPaint);
    }

    private void drawDivider(Canvas canvas, StageLayout.Bounds area, boolean across, float pos, float a) {
        float guideInset = 18f * density;
        float cx = across ? pos : (area.left + area.right) * 0.5f;
        float cy = across ? (area.top + area.bottom) * 0.5f : pos;

        dividerLinePaint.setAlpha(Math.round((wasSplit ? 0x48 : 0x3c) * a));
        if (across) {
            float y0 = area.top + guideInset, y1 = area.bottom - guideInset;
            if (y1 > y0) canvas.drawLine(cx, y0, cx, y1, dividerLinePaint);
        } else {
            float x0 = area.left + guideInset, x1 = area.right - guideInset;
            if (x1 > x0) canvas.drawLine(x0, cy, x1, cy, dividerLinePaint);
        }

        float bgHalfW = across ? 4f * density : 20f * density;
        float bgHalfH = across ? 20f * density : 4f * density;
        float bgRadius = Math.min(bgHalfW, bgHalfH);
        handleBgPaint.setAlpha(Math.round(0xc4 * a));
        handleRimPaint.setAlpha(Math.round(0x46 * a));
        canvas.drawRoundRect(cx - bgHalfW, cy - bgHalfH, cx + bgHalfW, cy + bgHalfH, bgRadius, bgRadius, handleBgPaint);
        canvas.drawRoundRect(cx - bgHalfW, cy - bgHalfH, cx + bgHalfW, cy + bgHalfH, bgRadius, bgRadius, handleRimPaint);

        float gripHalfW = across ? 1.3f * density : 12f * density;
        float gripHalfH = across ? 12f * density : 1.3f * density;
        float gripRadius = Math.min(gripHalfW, gripHalfH);
        handleGripPaint.setAlpha(Math.round(0xf5 * a));
        canvas.drawRoundRect(cx - gripHalfW, cy - gripHalfH, cx + gripHalfW, cy + gripHalfH,
                gripRadius, gripRadius, handleGripPaint);
    }

    private void drawBadge(Canvas canvas, StageLayout.Bounds area, RectF target, SplitDrop.Slot slot, float a) {
        boolean across = slot.horizontal();
        String label = slot.railLabel();
        float iconW = 20f * density;
        float iconH = 14f * density;
        float iconGap = 8f * density;
        float padStart = 12f * density;
        float padEnd = 14f * density;
        float textW = textPaint.measureText(label);
        float pillW = padStart + iconW + iconGap + textW + padEnd;
        float maxW = area.width() - 16f * density;
        boolean drawText = true;
        if (pillW > maxW) {
            label = across ? "左右分屏" : "上下分屏";
            textW = textPaint.measureText(label);
            pillW = padStart + iconW + iconGap + textW + padEnd;
        }
        if (pillW > maxW) {
            drawText = false;
            pillW = iconW + 20f * density;
        }
        float pillH = 34f * density;
        if (pillW > area.width() || pillH > area.height()) return;

        float halfW = pillW * 0.5f;
        float halfH = pillH * 0.5f;
        float margin = 10f * density;
        float cx = Math.max(area.left + margin + halfW,
                Math.min(area.right - margin - halfW, target.centerX()));
        float inset = Math.min(halfH + 16f * density, Math.max(halfH + 6f * density, target.height() * 0.26f));
        float cy = slot.side() == RailSplitDrop.TOP ? target.bottom - inset : target.top + inset;
        cy = Math.max(area.top + margin + halfH, Math.min(area.bottom - margin - halfH, cy));

        badgeRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        float pillR = halfH;

        badgeShadowPaint.setAlpha(Math.round(0x36 * a));
        canvas.drawRoundRect(badgeRect.left - density, badgeRect.top + 1.5f * density,
                badgeRect.right + density, badgeRect.bottom + 3f * density, pillR, pillR, badgeShadowPaint);

        badgeBgPaint.setAlpha(Math.round(0xed * a));
        badgeRimPaint.setAlpha(Math.round(0x4c * a));
        canvas.drawRoundRect(badgeRect, pillR, pillR, badgeBgPaint);
        canvas.drawRoundRect(badgeRect, pillR, pillR, badgeRimPaint);

        float iconLeft = drawText ? badgeRect.left + padStart : cx - iconW * 0.5f;
        float iconTop = cy - iconH * 0.5f;
        drawMiniLayoutIcon(canvas, iconLeft, iconTop, iconW, iconH, slot, a);

        if (drawText) {
            textPaint.setAlpha(Math.round(255 * a));
            canvas.drawText(label, iconLeft + iconW + iconGap, cy + baseline, textPaint);
        }
    }

    private void drawMiniLayoutIcon(Canvas canvas, float left, float top, float width, float height,
                                    SplitDrop.Slot slot, float a) {
        int total = dividers.length + 1;
        int cells = Math.min(total, 4);
        int activeStart = Math.min(cells - 1, slot.index() * cells / total);
        int activeEnd = Math.min(cells - 1, (slot.index() + plan.incoming - 1) * cells / total);
        boolean across = slot.horizontal();
        float cellGap = 2f * density;
        float cellRadius = 2.2f * density;

        iconActivePaint.setAlpha(Math.round(0xf5 * a));
        iconIdleFillPaint.setAlpha(Math.round(0x28 * a));
        iconIdleRimPaint.setAlpha(Math.round(0x68 * a));

        float cellSpan = ((across ? width : height) - cellGap * (cells - 1)) / cells;
        for (int i = 0; i < cells; i++) {
            boolean active = i >= activeStart && i <= activeEnd;
            float l = across ? left + i * (cellSpan + cellGap) : left;
            float t = across ? top : top + i * (cellSpan + cellGap);
            float r = across ? l + cellSpan : left + width;
            float b = across ? top + height : t + cellSpan;
            if (active) {
                canvas.drawRoundRect(l, t, r, b, cellRadius, cellRadius, iconActivePaint);
            } else {
                canvas.drawRoundRect(l, t, r, b, cellRadius, cellRadius, iconIdleFillPaint);
                canvas.drawRoundRect(l + 0.45f * density, t + 0.45f * density,
                        r - 0.45f * density, b - 0.45f * density, cellRadius, cellRadius, iconIdleRimPaint);
            }
        }
    }
}
