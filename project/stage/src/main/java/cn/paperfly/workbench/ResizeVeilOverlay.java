package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.Choreographer;
import android.view.View;

/**
 * Lightweight, zero-allocation overlay that covers windows whose live TextureView is temporarily
 * stretched during resize drags or awaiting a new-size canvas frame across all workspace modes.
 *
 * Draws a frosted rounded card with a crisp, unstretched centered app icon (and a side label
 * for the two-pane split). Completely GONE when idle (zero overhead).
 */
final class ResizeVeilOverlay extends View {
    private static final float FADE_IN_MS = 55f;
    private static final float FADE_OUT_MS = 130f;
    private static final float RIBBON_FADE_OUT_MS = 85f;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private static final class Entry {
        float left, top, right, bottom, cornerRadius;
        Drawable icon;
        String badge;
        float alpha;
        boolean opaque;
        boolean useGridBackground;
        boolean targetVisible;
        boolean touchedThisSync;
    }

    private final SparseArray<Entry> entries = new SparseArray<>();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float textOffset;
    private final RectF drawRect = new RectF();
    private final Rect savedBounds = new Rect();

    private boolean animScheduled;
    private long lastTickMs;
    private final Choreographer.FrameCallback animCallback = frameTimeNanos -> {
        animScheduled = false;
        stepAlpha();
    };

    ResizeVeilOverlay(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        fillPaint.setStyle(Paint.Style.FILL);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1f));
        haloPaint.setStyle(Paint.Style.FILL);
        textPaint.setTypeface(MEDIUM);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(dp(12f));
        textOffset = (textPaint.ascent() + textPaint.descent()) * 0.5f;
        setVisibility(GONE);
    }

    void beginSync() {
        for (int i = 0; i < entries.size(); i++) {
            entries.valueAt(i).touchedThisSync = false;
        }
    }

    boolean covering(int windowId) {
        Entry entry = entries.get(windowId);
        return entry != null && entry.targetVisible;
    }

    /** Show or refresh the veil for a resizing/settling window. */
    void show(int windowId, float left, float top, float right, float bottom,
              float cornerRadiusPx, Drawable icon, String badge, boolean opaque, boolean useGridBackground) {
        Entry e = entries.get(windowId);
        if (e == null) {
            e = new Entry();
            e.alpha = 0f;
            entries.put(windowId, e);
        }
        e.left = left;
        e.top = top;
        e.right = right;
        e.bottom = bottom;
        e.cornerRadius = cornerRadiusPx;
        e.icon = icon;
        // Hyper mirrors may stop composing before the next animation tick.
        // Paint the first preview synchronously, then fade back to ready content.
        if (opaque) e.alpha = 1f;
        e.opaque = opaque;
        e.useGridBackground = useGridBackground;
        e.badge = badge;
        e.targetVisible = true;
        e.touchedThisSync = true;
    }

    /** Keep bounds locked to a window that may currently be fading its veil out. */
    void trackBoundsIfActive(int windowId, float left, float top, float right, float bottom, float cornerRadiusPx) {
        Entry e = entries.get(windowId);
        if (e == null || e.touchedThisSync) return;
        e.left = left;
        e.top = top;
        e.right = right;
        e.bottom = bottom;
        e.cornerRadius = cornerRadiusPx;
    }

    void endSync() {
        boolean needsAnim = false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.valueAt(i);
            if (!e.touchedThisSync) {
                e.targetVisible = false;
            }
            if (e.targetVisible && e.alpha < 0.999f) needsAnim = true;
            else if (!e.targetVisible && e.alpha > 0.001f) needsAnim = true;
            else if (!e.targetVisible) entries.removeAt(i);
        }
        if (entries.size() == 0) {
            stopAnim();
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
        if (needsAnim) ensureAnim();
        invalidate();
    }

    void clearImmediate() {
        stopAnim();
        entries.clear();
        if (getVisibility() != GONE) setVisibility(GONE);
    }

    private void ensureAnim() {
        if (animScheduled) return;
        animScheduled = true;
        lastTickMs = SystemClock.uptimeMillis();
        Choreographer.getInstance().postFrameCallback(animCallback);
    }

    private void stopAnim() {
        if (!animScheduled) return;
        Choreographer.getInstance().removeFrameCallback(animCallback);
        animScheduled = false;
    }

    private void stepAlpha() {
        long now = SystemClock.uptimeMillis();
        float dt = Math.max(1f, Math.min(48f, now - lastTickMs));
        lastTickMs = now;
        boolean more = false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.valueAt(i);
            if (e.targetVisible) {
                e.alpha = Math.min(1f, e.alpha + dt / FADE_IN_MS);
                if (e.alpha < 0.999f) more = true;
            } else {
                e.alpha = Math.max(0f, e.alpha - dt / (e.opaque ? RIBBON_FADE_OUT_MS : FADE_OUT_MS));
                if (e.alpha > 0.001f) more = true;
                else entries.removeAt(i);
            }
        }
        if (entries.size() == 0) {
            if (getVisibility() != GONE) setVisibility(GONE);
            return;
        }
        invalidate();
        if (more) ensureAnim();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (entries.size() == 0) return;
        float maxIcon = dp(64f);
        float minIcon = dp(34f);
        float badgeGap = dp(20f);
        boolean light = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                != android.content.res.Configuration.UI_MODE_NIGHT_YES;

        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.valueAt(i);
            float w = e.right - e.left;
            float h = e.bottom - e.top;
            if (e.alpha <= 0.005f || w <= 2f || h <= 2f) continue;

            // Smooth ease-out curve for crisp frosted appearance.
            float a = e.alpha * (2f - e.alpha);
            int bgAlpha = Math.round((e.opaque ? 255 : 242) * a);
            boolean lightCard = e.opaque && light && !e.useGridBackground;
            fillPaint.setColor((bgAlpha << 24) | (lightCard ? 0xf5f6f8 : 0x1e222b));
            drawRect.set(e.left, e.top, e.right, e.bottom);
            float r = Math.min(e.cornerRadius, Math.min(w, h) * 0.5f);
            canvas.drawRoundRect(drawRect, r, r, fillPaint);

            int borderAlpha = Math.round(40 * a);
            borderPaint.setColor((borderAlpha << 24) | 0xffffff);
            canvas.drawRoundRect(drawRect, r, r, borderPaint);

            float cx = (e.left + e.right) * 0.5f;
            float cy = (e.top + e.bottom) * 0.5f;
            boolean showBadge = e.badge != null && !e.badge.isEmpty() && w >= dp(120f) && h >= dp(160f);
            float iconCy = showBadge ? cy - dp(14f) : cy;
            float iconSize = Math.max(minIcon, Math.min(e.opaque ? dp(56f) : maxIcon, Math.min(w, h) * 0.34f));

            // Soft subtle circular halo behind the icon so both dark & light icons pop cleanly.
            int haloAlpha = Math.round(18 * a);
            haloPaint.setColor((haloAlpha << 24) | 0xffffff);
            canvas.drawCircle(cx, iconCy, iconSize * 0.68f, haloPaint);

            if (e.icon != null) {
                int half = Math.round(iconSize * 0.5f);
                int l = Math.round(cx) - half;
                int t = Math.round(iconCy) - half;
                e.icon.copyBounds(savedBounds);
                int prevAlpha = e.icon.getAlpha();
                e.icon.setAlpha(Math.round(255 * a));
                e.icon.setBounds(l, t, l + half * 2, t + half * 2);
                e.icon.draw(canvas);
                e.icon.setBounds(savedBounds);
                e.icon.setAlpha(prevAlpha);
            }

            if (showBadge) {
                int textAlpha = Math.round(235 * a);
                textPaint.setColor((textAlpha << 24) | (lightCard ? 0x414651 : 0xf2f5f8));
                float baseline = iconCy + iconSize * 0.5f + badgeGap - textOffset;
                canvas.drawText(e.badge, cx, baseline, textPaint);
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
