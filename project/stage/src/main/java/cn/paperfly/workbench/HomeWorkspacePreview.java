package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.*;
import android.view.View;
import cn.paperfly.workbench.model.*;
import java.util.*;

/** A static, symbolic stage preview of real saved cards; never captures or starts an application. */
@SuppressLint("ViewConstructor")
final class HomeWorkspacePreview extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RadialGradient mintGlow = new RadialGradient(242f, 56f, 175f, new int[]{0x2c8ce2bf, 0x008ce2bf}, null, Shader.TileMode.CLAMP);
    private final RectF iconBounds = new RectF();
    private final Path railCard = new Path();
    private final WorkspaceDefinition definition;
    private final Map<String, HomeAppAssets.Entry> assets;

    HomeWorkspacePreview(Context c, WorkspaceDefinition definition, Map<String, HomeAppAssets.Entry> assets) {
        super(c);
        this.definition = definition;
        this.assets = assets;
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int save = canvas.save();
        float scale = Math.min(getWidth() / 320f, getHeight() / 210f);
        canvas.translate((getWidth() - 320f * scale) / 2f, (getHeight() - 210f * scale) / 2f);
        canvas.scale(scale, scale);

        // Stage viewport backdrop with subtle brand mint ambient light
        round(canvas, 6, 8, 314, 202, 18, 0x520c1016);
        paint.setShader(mintGlow);
        canvas.drawRoundRect(6, 8, 314, 202, 18, 18, paint);
        paint.setShader(null);
        strokeRound(canvas, 6, 8, 314, 202, 18, 1f, 0x26ffffff);

        boolean populated = definition != null && !definition.cards.isEmpty();
        int railCount = populated ? Math.min(3, definition.cards.size() - 1) : 2;
        for (int i = 1; i <= railCount; i++) {
            float top = 24 + (i - 1) * 48;
            drawPerspectiveRail(canvas, 18, top, 72, top + 38);
            if (populated) {
                drawCard(canvas, definition.cards.get(i), 38, top + 19, 17, false);
            } else {
                round(canvas, 28, top + 12, 46, top + 26, 4.5f, 0x55e6ecea);
            }
        }

        // Main stage window card
        round(canvas, 88, 20, 300, 162, 15, 0x3805070a);
        round(canvas, 84, 16, 296, 158, 15, 0xfff3f6f8);
        strokeRound(canvas, 84, 16, 296, 158, 15, 1f, 0x66ffffff);
        if (populated) {
            drawCard(canvas, definition.cards.get(0), 190, 80, 42, true);
        } else {
            round(canvas, 170, 60, 210, 100, 11, 0xff222832);
            paint.setColor(0xff9ce9c9);
            paint.setStrokeWidth(2.4f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(190, 71, 190, 89, paint);
            canvas.drawLine(181, 80, 199, 80, paint);
        }
        round(canvas, 138, 120, 242, 125, 2.5f, 0xffd2d8e0);
        round(canvas, 160, 131, 220, 135, 2f, 0xffe2e6ec);

        // Floating Dock bar
        round(canvas, 96, 170, 224, 192, 11f, 0xb8141820);
        strokeRound(canvas, 96, 170, 224, 192, 11f, 1f, 0x2cffffff);
        round(canvas, 104, 175.5f, 134, 186.5f, 5.5f, 0xff98e6c6);
        for (int i = 0; i < 4; i++) {
            round(canvas, 142 + i * 18, 175.5f, 153 + i * 18, 186.5f, 3.8f, 0x66e6ecf2);
        }
        canvas.restoreToCount(save);
    }

    private void drawPerspectiveRail(Canvas canvas, float l, float t, float r, float b) {
        railCard.rewind();
        railCard.moveTo(l, t);
        railCard.lineTo(r, t + 3);
        railCard.lineTo(r, b - 3);
        railCard.lineTo(l, b);
        railCard.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x36ffffff);
        canvas.drawPath(railCard, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f);
        paint.setColor(0x30ffffff);
        canvas.drawPath(railCard, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawCard(Canvas canvas, WorkspaceCard card, float x, float y, int size, boolean primary) {
        int maxIcons = primary ? 3 : 1;
        boolean hasOverflow = card.apps.size() > maxIcons;
        int count = primary && hasOverflow ? 2 : Math.min(maxIcons, card.apps.size());
        int totalSlots = count + (hasOverflow && primary ? 1 : 0);
        float gap = size + 10f;
        float top = y - size / 2f;
        for (int i = 0; i < count; i++) {
            AppTarget app = card.apps.get(i);
            if (!primary) {
                for (AppTarget member : card.apps) {
                    if (member.id.equals(card.focusedWindowId)) {
                        app = member;
                        break;
                    }
                }
            }
            float left = x - (totalSlots - 1) * gap / 2f + i * gap - size / 2f;
            HomeAppAssets.Entry entry = assets.get(app.component);
            if (entry != null && entry.icon != null) {
                paint.setAlpha(255);
                iconBounds.set(left, top, left + size, top + size);
                canvas.drawBitmap(entry.icon, null, iconBounds, paint);
            } else {
                round(canvas, left, top, left + size, top + size, size * AppPanelGeometry.ICON_CORNER_RATIO,
                        primary ? 0xff4c607a : 0x888ce2bf);
            }
        }
        if (hasOverflow) {
            int extra = card.apps.size() - count;
            if (primary) {
                float badgeLeft = x - (totalSlots - 1) * gap / 2f + count * gap - size / 2f;
                round(canvas, badgeLeft, top, badgeLeft + size, top + size,
                        size * AppPanelGeometry.ICON_CORNER_RATIO, 0xffe4e9f0);
                paint.setTextSize(12f);
                paint.setColor(0xff3b526d);
                paint.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = paint.getFontMetrics();
                float baseline = y - (fm.ascent + fm.descent) / 2f;
                canvas.drawText("+" + extra, badgeLeft + size / 2f, baseline, paint);
                paint.setTextAlign(Paint.Align.LEFT);
            } else {
                paint.setTextSize(9f);
                paint.setColor(0xfff0f5fa);
                canvas.drawText("+" + extra, x + size * 0.62f, y + size * 0.42f, paint);
            }
        }
    }

    private void round(Canvas c, float l, float t, float r, float b, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
    }

    private void strokeRound(Canvas c, float l, float t, float r, float b, float radius, float width, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(color);
        c.drawRoundRect(l, t, r, b, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }
}
