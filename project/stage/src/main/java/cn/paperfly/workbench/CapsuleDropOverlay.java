package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import cn.paperfly.workbench.model.FloatingHubConfig;

/**
 * Lightweight drag-time snap guide overlay for repositioning the control capsule across
 * the four screen corners and mid-edge free-floating docks. Remains GONE outside drags and
 * allocates all Paint/RectF instances up front to avoid per-frame allocations on the touch path.
 */
final class CapsuleDropOverlay extends View {
    private final float density;
    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint idleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint idleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pillRect = new RectF();
    private final float labelBaselineOffset;
    private final float zoneBaselineOffset;
    private final float zoneLineHeight;

    private boolean hasVerticalSideRail;
    private boolean railRight;
    private float railWidthPx;
    private FloatingHubConfig.Placement activePlacement;
    private boolean activeDockedRight;
    private String bannerText = "";

    CapsuleDropOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setVisibility(GONE);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        scrimPaint.setStyle(Paint.Style.FILL);
        scrimPaint.setColor(0x34080b10);

        idleFillPaint.setStyle(Paint.Style.FILL);
        idleFillPaint.setColor(0x9814171d);

        idleStrokePaint.setStyle(Paint.Style.STROKE);
        idleStrokePaint.setStrokeWidth(1.25f * density);
        idleStrokePaint.setColor(0x78ffffff);
        idleStrokePaint.setPathEffect(new DashPathEffect(new float[]{6f * density, 5f * density}, 0f));

        activeFillPaint.setStyle(Paint.Style.FILL);
        activeFillPaint.setColor(0xc8163a2c);

        activeStrokePaint.setStyle(Paint.Style.STROKE);
        activeStrokePaint.setStrokeWidth(2f * density);
        activeStrokePaint.setColor(0xff5ce0a0);

        pillBgPaint.setStyle(Paint.Style.FILL);
        pillBgPaint.setColor(0xe614171d);

        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setStrokeWidth(1f * density);
        pillStrokePaint.setColor(0x40ffffff);

        labelPaint.setColor(WorkbenchUi.INK);
        labelPaint.setTextSize(13f * density);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        zoneTextPaint.setColor(0xddffffff);
        zoneTextPaint.setTextSize(12f * density);
        zoneTextPaint.setTextAlign(Paint.Align.CENTER);
        zoneTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));

        Paint.FontMetrics fm = new Paint.FontMetrics();
        labelPaint.getFontMetrics(fm);
        labelBaselineOffset = -(fm.ascent + fm.descent) * 0.5f;
        zoneTextPaint.getFontMetrics(fm);
        zoneBaselineOffset = -(fm.ascent + fm.descent) * 0.5f;
        zoneLineHeight = fm.descent - fm.ascent;
    }

    void begin(boolean hasVerticalSideRail, boolean railRight, float railWidthPx,
               FloatingHubConfig.Placement initialPlacement, boolean initialDockedRight) {
        this.hasVerticalSideRail = hasVerticalSideRail;
        this.railRight = railRight;
        this.railWidthPx = Math.max(0f, railWidthPx);
        activePlacement = initialPlacement;
        activeDockedRight = initialDockedRight;
        bannerText = describe(initialPlacement, initialDockedRight);
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        invalidate();
    }

    void update(FloatingHubConfig.Placement placement, boolean dockedRight) {
        if (activePlacement == placement && activeDockedRight == dockedRight) return;
        activePlacement = placement;
        activeDockedRight = dockedRight;
        bannerText = describe(placement, dockedRight);
        invalidate();
    }

    void hide() {
        activePlacement = null;
        bannerText = "";
        if (getVisibility() != GONE) setVisibility(GONE);
    }

    private String describe(FloatingHubConfig.Placement placement, boolean dockedRight) {
        if (placement == null) return "拖动到四个角或左右边缘松手";
        if (placement == FloatingHubConfig.Placement.FREE_EDGE) {
            return dockedRight ? "松手停靠 · 右侧自由贴边" : "松手停靠 · 左侧自由贴边";
        }
        boolean embedded = hasVerticalSideRail && placement.isRight() == railRight;
        if (embedded) {
            return "松手停靠 · " + placement.label + "（侧栏空档）";
        }
        return "松手停靠 · " + placement.label + "（贴边悬浮）";
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawRect(0f, 0f, w, h, scrimPaint);

        float margin = 12f * density;
        float cornerW = Math.min(w * 0.28f, Math.max(108f * density, hasVerticalSideRail ? railWidthPx : 128f * density));
        float cornerH = Math.min(h * 0.14f, 64f * density);
        float radius = 16f * density;

        drawCornerZone(canvas, FloatingHubConfig.Placement.TOP_LEFT,
                zoneWidthForSide(false, cornerW), cornerH, margin, radius, w, h);
        drawCornerZone(canvas, FloatingHubConfig.Placement.BOTTOM_LEFT,
                zoneWidthForSide(false, cornerW), cornerH, margin, radius, w, h);
        drawCornerZone(canvas, FloatingHubConfig.Placement.TOP_RIGHT,
                zoneWidthForSide(true, cornerW), cornerH, margin, radius, w, h);
        drawCornerZone(canvas, FloatingHubConfig.Placement.BOTTOM_RIGHT,
                zoneWidthForSide(true, cornerW), cornerH, margin, radius, w, h);

        float edgeW = 46f * density;
        float edgeH = Math.min(h * 0.22f, 112f * density);
        float edgeTop = (h - edgeH) * 0.5f;
        drawFreeEdgeZone(canvas, false, margin, edgeTop, edgeW, edgeH, radius);
        drawFreeEdgeZone(canvas, true, w - margin - edgeW, edgeTop, edgeW, edgeH, radius);

        if (!bannerText.isEmpty()) {
            float textW = labelPaint.measureText(bannerText);
            float pillW = Math.min(w - 32f * density, textW + 32f * density);
            float pillH = 38f * density;
            float cx = w * 0.5f;
            float cy = Math.max(margin + pillH * 0.5f + 8f * density, h * 0.14f);
            pillRect.set(cx - pillW * 0.5f, cy - pillH * 0.5f, cx + pillW * 0.5f, cy + pillH * 0.5f);
            float pillR = pillH * 0.5f;
            canvas.drawRoundRect(pillRect, pillR, pillR, pillBgPaint);
            canvas.drawRoundRect(pillRect, pillR, pillR, pillStrokePaint);
            canvas.drawText(bannerText, cx, cy + labelBaselineOffset, labelPaint);
        }
    }

    private float zoneWidthForSide(boolean right, float fallbackW) {
        if (hasVerticalSideRail && railRight == right && railWidthPx > 0f) {
            return Math.max(58f * density, railWidthPx - 8f * density);
        }
        return Math.min(fallbackW, 132f * density);
    }

    private void drawCornerZone(Canvas canvas, FloatingHubConfig.Placement corner,
                                float zoneW, float zoneH, float margin, float radius, int w, int h) {
        boolean right = corner.isRight();
        boolean bottom = corner.isBottom();
        float left = right ? (w - margin - zoneW) : margin;
        float top = bottom ? (h - margin - zoneH) : margin;
        rect.set(left, top, left + zoneW, top + zoneH);

        boolean active = activePlacement == corner;
        canvas.drawRoundRect(rect, radius, radius, active ? activeFillPaint : idleFillPaint);
        canvas.drawRoundRect(rect, radius, radius, active ? activeStrokePaint : idleStrokePaint);

        zoneTextPaint.setColor(active ? WorkbenchUi.INK : 0xccffffff);
        canvas.drawText(corner.label, rect.centerX(), rect.centerY() + zoneBaselineOffset, zoneTextPaint);
    }

    private void drawFreeEdgeZone(Canvas canvas, boolean right,
                                  float left, float top, float zoneW, float zoneH, float radius) {
        rect.set(left, top, left + zoneW, top + zoneH);
        boolean active = activePlacement == FloatingHubConfig.Placement.FREE_EDGE
                && activeDockedRight == right;
        canvas.drawRoundRect(rect, radius, radius, active ? activeFillPaint : idleFillPaint);
        canvas.drawRoundRect(rect, radius, radius, active ? activeStrokePaint : idleStrokePaint);

        zoneTextPaint.setColor(active ? WorkbenchUi.INK : 0xe0f2f4f7);
        float cy = rect.centerY() + zoneBaselineOffset;
        canvas.drawText("自由", rect.centerX(), cy - zoneLineHeight * 0.52f, zoneTextPaint);
        canvas.drawText("贴边", rect.centerX(), cy + zoneLineHeight * 0.52f, zoneTextPaint);
    }
}
