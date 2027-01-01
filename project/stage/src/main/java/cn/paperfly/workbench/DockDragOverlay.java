package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Native-style floating drag card and smoothly morphing drop-target overlay for Dock drag-to-split. */
@SuppressLint("ViewConstructor")
final class DockDragOverlay extends FrameLayout {
    private static final float CARD_SIZE_DP = 64f;
    private static final float ICON_SIZE_DP = 42f;
    private static final float LIFT_Y_DP = 32f;

    private final FrameLayout card;
    private final ImageView cardIcon;
    private final GradientDrawable cardBg;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint addFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint badgeTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF currentRect = new RectF();
    private final RectF targetRect = new RectF();
    private final RectF addRect = new RectF();
    private final DecelerateInterpolator decel = new DecelerateInterpolator(1.6f);

    private boolean active, animatingFrame, hasTarget, hasAdd;
    private float originX, originY, lastX, velocityTilt, highlightAlpha, targetAlpha, cornerRadiusDp = 12f;
    private String dropLabel;
    private SplitDrop.Slot splitTarget;

    private final Runnable frameTicker = new Runnable() {
        @Override public void run() {
            animatingFrame = false;
            boolean more = false;
            if (hasTarget) {
                if (highlightAlpha < 0.02f) {
                    float inset = dp(10);
                    currentRect.set(targetRect.left + inset, targetRect.top + inset,
                            targetRect.right - inset, targetRect.bottom - inset);
                }
                float lerp = 0.28f;
                currentRect.left += (targetRect.left - currentRect.left) * lerp;
                currentRect.top += (targetRect.top - currentRect.top) * lerp;
                currentRect.right += (targetRect.right - currentRect.right) * lerp;
                currentRect.bottom += (targetRect.bottom - currentRect.bottom) * lerp;
                if (Math.abs(targetRect.left - currentRect.left) > 0.6f
                        || Math.abs(targetRect.top - currentRect.top) > 0.6f
                        || Math.abs(targetRect.right - currentRect.right) > 0.6f
                        || Math.abs(targetRect.bottom - currentRect.bottom) > 0.6f) {
                    more = true;
                } else {
                    currentRect.set(targetRect);
                }
            }
            float alphaDiff = targetAlpha - highlightAlpha;
            if (Math.abs(alphaDiff) > 0.015f) {
                highlightAlpha += alphaDiff * 0.26f;
                more = true;
            } else {
                highlightAlpha = targetAlpha;
            }
            if (active && Math.abs(velocityTilt) > 0.15f) {
                velocityTilt *= 0.80f;
                card.setRotation(velocityTilt);
                more = true;
            } else if (active && velocityTilt != 0f) {
                velocityTilt = 0f;
                card.setRotation(0f);
            }
            invalidate();
            if (more) {
                animatingFrame = true;
                postOnAnimation(this);
            } else if (!active && highlightAlpha <= 0.01f && !hasAdd && card.getVisibility() != VISIBLE) {
                setVisibility(GONE);
            }
        }
    };

    DockDragOverlay(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setVisibility(GONE);

        float d = context.getResources().getDisplayMetrics().density;
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0x22f2f4f7);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(WorkbenchUi.ACCENT);
        strokePaint.setStrokeWidth(2.2f * d);
        addFillPaint.setStyle(Paint.Style.FILL);
        addFillPaint.setColor(0x18f2f4f7);
        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(0xe614171c);
        badgeRimPaint.setStyle(Paint.Style.STROKE);
        badgeRimPaint.setColor(0x40ffffff);
        badgeRimPaint.setStrokeWidth(1f * d);
        badgeTextPaint.setColor(WorkbenchUi.INK);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTextSize(13f * d);
        badgeTextPaint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));

        card = new FrameLayout(context);
        cardBg = new GradientDrawable();
        cardBg.setColor(0xeb1d2128);
        cardBg.setCornerRadius(dp(18));
        cardBg.setStroke(Math.max(1, (int) (1.2f * d)), 0x58ffffff);
        card.setBackground(cardBg);
        card.setElevation(dp(18));
        card.setClipToOutline(true);
        card.setVisibility(GONE);

        cardIcon = new ImageView(context);
        cardIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconPx = (int) dp(ICON_SIZE_DP);
        card.addView(cardIcon, new LayoutParams(iconPx, iconPx, Gravity.CENTER));
        int cardPx = (int) dp(CARD_SIZE_DP);
        addView(card, new LayoutParams(cardPx, cardPx));
    }

    boolean isActive() {
        return active;
    }

    /** System drags already have a drag shadow. Only draw the same insertion target. */
    void beginTargetOnly(float radiusDp) {
        clearImmediate();
        active = true;
        cornerRadiusDp = radiusDp;
        velocityTilt = 0f;
        setVisibility(VISIBLE);
    }

    void begin(Drawable icon, float anchorX, float anchorY, float sceneX, float sceneY, float radiusDp) {
        removeCallbacks(frameTicker);
        animatingFrame = false;
        card.animate().cancel();
        active = true;
        cornerRadiusDp = radiusDp;
        originX = anchorX;
        originY = anchorY;
        lastX = sceneX;
        velocityTilt = 0f;
        hasTarget = false;
        hasAdd = false;
        dropLabel = null;
        splitTarget = null;
        highlightAlpha = 0f;
        targetAlpha = 0f;

        StageDock.bindIcon(cardIcon, icon);
        float half = dp(CARD_SIZE_DP) / 2f;
        card.setTranslationX(anchorX - half);
        card.setTranslationY(anchorY - half);
        card.setScaleX(0.82f);
        card.setScaleY(0.82f);
        card.setAlpha(0.95f);
        card.setRotation(0f);
        cardBg.setStroke(Math.max(1, (int) dp(1.2f)), 0x58ffffff);
        card.setVisibility(VISIBLE);
        setVisibility(VISIBLE);

        card.animate()
                .translationX(sceneX - half)
                .translationY(sceneY - half - dp(LIFT_Y_DP))
                .scaleX(1.08f)
                .scaleY(1.08f)
                .alpha(1f)
                .setDuration(130)
                .setInterpolator(decel)
                .start();
        invalidate();
    }

    void move(float sceneX, float sceneY) {
        if (!active) return;
        float half = dp(CARD_SIZE_DP) / 2f;
        card.animate().cancel();
        card.setTranslationX(sceneX - half);
        card.setTranslationY(sceneY - half - dp(LIFT_Y_DP));
        float dx = sceneX - lastX;
        lastX = sceneX;
        velocityTilt = Math.max(-7f, Math.min(7f, velocityTilt * 0.65f + dx * 0.22f));
        card.setRotation(velocityTilt);
        scheduleFrame();
    }

    void setSplitTarget(SplitDrop.Slot slot) {
        if (!active || (slot == splitTarget && hasTarget == (slot != null))) return;
        setDropTarget(slot == null ? null : slot.bounds(), slot == null ? null : slot.label());
        splitTarget = slot;
        // Draw the exact pane on the first frame. No animated resize or fading stale label.
        highlightAlpha = targetAlpha;
        if (slot != null) currentRect.set(targetRect);
    }

    void setDropTarget(StageLayout.Bounds bounds, String label) {
        if (!active) return;
        splitTarget = null;
        boolean nextHasTarget = bounds != null;
        if (nextHasTarget) {
            targetRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom);
            dropLabel = label;
        }
        if (nextHasTarget != hasTarget) {
            hasTarget = nextHasTarget;
            targetAlpha = hasTarget ? 1f : 0f;
            float targetScale = hasTarget ? 0.96f : 1.08f;
            cardBg.setStroke(Math.max(1, (int) dp(1.4f)), hasTarget ? 0xb8ffffff : 0x58ffffff);
            if (card.getVisibility() == VISIBLE) {
                card.animate().scaleX(targetScale).scaleY(targetScale).setDuration(120).setInterpolator(decel).start();
            }
        } else if (hasTarget) {
            dropLabel = label;
        }
        scheduleFrame();
    }

    void setAddTarget(StageLayout.Bounds bounds) {
        if (!active) return;
        if (bounds == null) {
            if (hasAdd) {
                hasAdd = false;
                invalidate();
            }
            return;
        }
        hasAdd = true;
        addRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom);
        invalidate();
    }

    void commitTo(StageLayout.Bounds target) {
        if (!active) return;
        active = false;
        hasTarget = false;
        hasAdd = false;
        targetAlpha = 0f;
        scheduleFrame();

        float half = dp(CARD_SIZE_DP) / 2f;
        float endX = target != null ? (target.left + target.right) / 2f - half : card.getTranslationX();
        float endY = target != null ? (target.top + target.bottom) / 2f - half : card.getTranslationY();
        card.animate().cancel();
        card.animate()
                .translationX(endX)
                .translationY(endY)
                .scaleX(1.32f)
                .scaleY(1.32f)
                .rotation(0f)
                .alpha(0f)
                .setDuration(175)
                .setInterpolator(decel)
                .withEndAction(() -> {
                    if (!active) {
                        card.setVisibility(GONE);
                        if (highlightAlpha <= 0.01f) setVisibility(GONE);
                    }
                })
                .start();
    }

    void cancelBack() {
        if (!active) return;
        active = false;
        hasTarget = false;
        hasAdd = false;
        targetAlpha = 0f;
        scheduleFrame();

        float half = dp(CARD_SIZE_DP) / 2f;
        card.animate().cancel();
        card.animate()
                .translationX(originX - half)
                .translationY(originY - half)
                .scaleX(0.76f)
                .scaleY(0.76f)
                .rotation(0f)
                .alpha(0f)
                .setDuration(180)
                .setInterpolator(decel)
                .withEndAction(() -> {
                    if (!active) {
                        card.setVisibility(GONE);
                        if (highlightAlpha <= 0.01f) setVisibility(GONE);
                    }
                })
                .start();
    }

    void clearImmediate() {
        removeCallbacks(frameTicker);
        animatingFrame = false;
        card.animate().cancel();
        active = false;
        hasTarget = false;
        hasAdd = false;
        highlightAlpha = 0f;
        targetAlpha = 0f;
        dropLabel = null;
        splitTarget = null;
        card.setVisibility(GONE);
        setVisibility(GONE);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (hasAdd && active) {
            float r = dp(14);
            canvas.drawRoundRect(addRect, r, r, addFillPaint);
            strokePaint.setAlpha(155);
            canvas.drawRoundRect(addRect, r, r, strokePaint);
            drawPillBadge(canvas, "添加新格", addRect.centerX(), addRect.centerY(), addRect.width() - dp(12), 1f);
        }
        if (highlightAlpha > 0.01f && currentRect.width() > 2f && currentRect.height() > 2f) {
            float inset = dp(1.5f);
            float r = dp(cornerRadiusDp);
            if (splitTarget == null) {
                fillPaint.setAlpha(Math.round(0x26 * highlightAlpha));
                canvas.drawRoundRect(currentRect.left + inset, currentRect.top + inset,
                        currentRect.right - inset, currentRect.bottom - inset, r, r, fillPaint);
            }
            strokePaint.setColor(splitTarget == null ? WorkbenchUi.ACCENT : WorkbenchUi.SUCCESS);
            strokePaint.setAlpha(Math.round(0xee * highlightAlpha));
            canvas.drawRoundRect(currentRect.left + inset, currentRect.top + inset,
                    currentRect.right - inset, currentRect.bottom - inset, r, r, strokePaint);
            strokePaint.setColor(WorkbenchUi.ACCENT);
            if (dropLabel != null && !dropLabel.isEmpty()) {
                float badgeY = splitTarget == null ? currentRect.centerY()
                        : currentRect.top + Math.min(dp(38), currentRect.height() * .5f);
                drawPillBadge(canvas, dropLabel, currentRect.centerX(), badgeY,
                        Math.max(dp(80), currentRect.width() - dp(28)), highlightAlpha);
            }
        }
    }

    private String cachedPillInput;
    private float cachedPillMaxWidth = -1f;
    private String cachedPillText = "";
    private float cachedPillTextWidth;

    private void drawPillBadge(Canvas canvas, String text, float cx, float cy, float maxWidth, float alpha) {
        float h = dp(34);
        float pad = dp(16);
        float textLimit = Math.max(dp(40), maxWidth - pad * 2);
        if (!text.equals(cachedPillInput) || Math.abs(cachedPillMaxWidth - textLimit) > 0.5f) {
            cachedPillInput = text;
            cachedPillMaxWidth = textLimit;
            cachedPillText = TextUtils.ellipsize(text, badgeTextPaint, textLimit,
                    TextUtils.TruncateAt.END).toString();
            cachedPillTextWidth = badgeTextPaint.measureText(cachedPillText);
        }
        String ellipsized = cachedPillText;
        float w = Math.min(maxWidth, cachedPillTextWidth + pad * 2);
        float left = cx - w / 2f, top = cy - h / 2f;
        float r = h / 2f;
        badgeBgPaint.setAlpha(Math.round(0xe8 * alpha));
        badgeRimPaint.setAlpha(Math.round(0x4c * alpha));
        badgeTextPaint.setAlpha(Math.round(0xff * alpha));
        canvas.drawRoundRect(left, top, left + w, top + h, r, r, badgeBgPaint);
        canvas.drawRoundRect(left, top, left + w, top + h, r, r, badgeRimPaint);
        float baseline = cy - (badgeTextPaint.ascent() + badgeTextPaint.descent()) / 2f;
        canvas.drawText(ellipsized, cx, baseline, badgeTextPaint);
    }

    private void scheduleFrame() {
        if (!animatingFrame) {
            animatingFrame = true;
            postOnAnimation(frameTicker);
        }
    }

    private float dp(float n) {
        return n * getResources().getDisplayMetrics().density;
    }
}
