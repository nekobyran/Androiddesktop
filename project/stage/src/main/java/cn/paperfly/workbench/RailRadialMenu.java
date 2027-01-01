package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HyperOS-inspired radial liquid-glass action menu anchored beside a long-pressed side-rail card.
 * Elevates the focused card above a soft dim scrim, fans circular glass orbs along an arc,
 * and reuses StageScene's single-pass local RenderNode blur (API 31+) with translucent glass fallback.
 */
final class RailRadialMenu {
    static final float SCRIM_Z_DP = 90f;
    static final float FOCUSED_CARD_Z_DP = 95f;
    static final float FOCUSED_BADGE_Z_DP = 96f;
    static final float BUTTONS_Z_DP = 100f;

    private static final int ORB_SIZE_DP = 48;
    private static final int EDGE_MARGIN_DP = 12;
    private static final int CARD_GAP_DP = 14;
    private static final int STAGGER_MS = 20;
    private static final int ENTER_MS = 190;
    private static final int EXIT_MS = 110;

    static final class Action {
        final WorkbenchIcon.Kind icon;
        final String description;
        final boolean active;
        final boolean danger;
        final Runnable run;

        Action(WorkbenchIcon.Kind icon, String description,
               boolean active, boolean danger, Runnable run) {
            this.icon = icon;
            this.description = description;
            this.active = active;
            this.danger = danger;
            this.run = run;
        }
    }

    private final StageScene scene;
    private final FrameLayout dimOverlay;
    private final FrameLayout buttonsOverlay;
    private final Runnable onStateChanged;
    private final List<OrbItem> items = new ArrayList<>();
    private final Map<View, Integer> accessibility = new LinkedHashMap<>();
    private String targetCardId;
    private View previousFocus;
    private boolean showing;
    private boolean exiting;
    private float originX;
    private float originY;

    RailRadialMenu(StageScene scene, Runnable onStateChanged) {
        this.scene = scene;
        this.onStateChanged = onStateChanged;
        Context context = scene.getContext();
        dimOverlay = new FrameLayout(context);
        dimOverlay.setBackgroundColor(0x46080a0e);
        dimOverlay.setTranslationZ(dp(SCRIM_Z_DP));
        dimOverlay.setClickable(true);
        dimOverlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        dimOverlay.setOnClickListener(v -> dismiss());

        buttonsOverlay = new FrameLayout(context);
        buttonsOverlay.setClipChildren(false);
        buttonsOverlay.setClipToPadding(false);
        buttonsOverlay.setTranslationZ(dp(BUTTONS_Z_DP));
        buttonsOverlay.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    boolean isShowing() {
        return showing;
    }

    boolean isHighlighting(String cardId) {
        return (showing || exiting) && cardId != null && cardId.equals(targetCardId);
    }

    String targetCardId() {
        return showing ? targetCardId : null;
    }

    @SuppressLint("RtlHardcoded") // Coordinates come directly from physical scene bounds.
    void show(
            String cardId,
            float cardLeft,
            float cardTop,
            float cardRight,
            float cardBottom,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            RailRadialMenuLayout.Placement placement,
            List<Action> actions) {
        if (cardId == null || actions == null || actions.isEmpty()) return;
        int sceneW = scene.getWidth();
        int sceneH = scene.getHeight();
        if (sceneW <= 0 || sceneH <= 0) return;

        if (showing || exiting) {
            cleanupImmediately(false);
        }

        float orbPx = dp(ORB_SIZE_DP);
        RailRadialMenuLayout.Result layout = RailRadialMenuLayout.compute(
                sceneW, sceneH,
                safeLeft, safeTop, safeRight, safeBottom,
                cardLeft, cardTop, cardRight, cardBottom,
                placement, actions.size(),
                orbPx, 0f, dp(EDGE_MARGIN_DP), dp(CARD_GAP_DP));
        if (layout.buttons.isEmpty()) return;

        showing = true;
        exiting = false;
        targetCardId = cardId;
        originX = layout.originX;
        originY = layout.originY;

        previousFocus = scene.findFocus();
        accessibility.clear();
        for (int i = 0; i < scene.getChildCount(); i++) {
            View child = scene.getChildAt(i);
            accessibility.put(child, child.getImportantForAccessibility());
            child.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }

        if (dimOverlay.getParent() != scene) {
            scene.addView(dimOverlay, new FrameLayout.LayoutParams(-1, -1));
        }
        if (buttonsOverlay.getParent() != scene) {
            scene.addView(buttonsOverlay, new FrameLayout.LayoutParams(-1, -1));
        }
        dimOverlay.setClickable(true);
        dimOverlay.animate().cancel();
        dimOverlay.setAlpha(0f);

        buttonsOverlay.removeAllViews();
        items.clear();

        if (layout.backdropWidth() > 0 && layout.backdropHeight() > 0) {
            scene.setFolderBackdrop(
                    buttonsOverlay, dimOverlay,
                    layout.backdropLeft, layout.backdropTop,
                    layout.backdropWidth(), layout.backdropHeight());
        }

        Context context = scene.getContext();
        int itemSize = Math.round(orbPx);
        OvershootInterpolator enterCurve = new OvershootInterpolator(0.85f);

        for (int i = 0; i < actions.size(); i++) {
            Action action = actions.get(i);
            RailRadialMenuLayout.ButtonFrame frame = layout.buttons.get(i);
            OrbItem orbItem = new OrbItem(context, action, frame);
            int left = Math.round(frame.circleLeft);
            int top = Math.round(frame.circleTop);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(itemSize, itemSize, Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = left;
            lp.topMargin = top;
            buttonsOverlay.addView(orbItem, lp);
            items.add(orbItem);

            float startDx = (originX - frame.centerX) * 0.42f;
            float startDy = (originY - frame.centerY) * 0.42f;
            orbItem.setTranslationX(startDx);
            orbItem.setTranslationY(startDy);
            orbItem.setScaleX(0.72f);
            orbItem.setScaleY(0.72f);
            orbItem.setAlpha(0f);
            orbItem.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setStartDelay((long) i * STAGGER_MS)
                    .setDuration(ENTER_MS)
                    .setInterpolator(enterCurve)
                    .start();
        }

        dimOverlay.animate()
                .alpha(1f)
                .setDuration(170)
                .setInterpolator(new DecelerateInterpolator(1.4f))
                .start();

        if (!items.isEmpty()) {
            items.get(0).requestFocus();
        }
        onStateChanged.run();
    }

    boolean dismiss() {
        if (!showing) return false;
        showing = false;
        exiting = true;
        dimOverlay.setClickable(false);
        restoreAccessibilityAndFocus();
        scene.clearFolderBackdrop(buttonsOverlay);

        DecelerateInterpolator decelerate = new DecelerateInterpolator(1.3f);
        dimOverlay.animate().cancel();
        dimOverlay.animate()
                .alpha(0f)
                .setDuration(EXIT_MS)
                .setInterpolator(decelerate)
                .withEndAction(() -> {
                    if (exiting) {
                        finishExit(true);
                    }
                })
                .start();

        for (OrbItem item : items) {
            item.setClickable(false);
            item.animate().cancel();
            float endDx = (originX - item.frame.centerX) * 0.34f;
            float endDy = (originY - item.frame.centerY) * 0.34f;
            item.animate()
                    .translationX(endDx)
                    .translationY(endDy)
                    .scaleX(0.55f)
                    .scaleY(0.55f)
                    .alpha(0f)
                    .setStartDelay(0)
                    .setDuration(EXIT_MS)
                    .setInterpolator(decelerate)
                    .start();
        }
        onStateChanged.run();
        return true;
    }

    boolean dismissImmediate() {
        if (!showing && !exiting) return false;
        cleanupImmediately(true);
        return true;
    }

    private void cleanupImmediately(boolean notify) {
        showing = false;
        exiting = false;
        dimOverlay.animate().cancel();
        for (OrbItem item : items) {
            item.animate().cancel();
        }
        restoreAccessibilityAndFocus();
        scene.clearFolderBackdrop(buttonsOverlay);
        finishExit(notify);
    }

    private void finishExit(boolean notify) {
        exiting = false;
        targetCardId = null;
        items.clear();
        buttonsOverlay.removeAllViews();
        if (buttonsOverlay.getParent() == scene) scene.removeView(buttonsOverlay);
        if (dimOverlay.getParent() == scene) scene.removeView(dimOverlay);
        dimOverlay.setClickable(true);
        if (notify) onStateChanged.run();
    }

    private void restoreAccessibilityAndFocus() {
        for (Map.Entry<View, Integer> entry : accessibility.entrySet()) {
            entry.getKey().setImportantForAccessibility(entry.getValue());
        }
        accessibility.clear();
        View focus = previousFocus;
        previousFocus = null;
        if (focus != null && focus.isAttachedToWindow() && focus.isShown()) {
            focus.requestFocus();
        }
    }

    private int dp(float value) {
        return WorkbenchUi.dp(scene.getContext(), value);
    }

    private final class OrbItem extends FrameLayout {
        final RailRadialMenuLayout.ButtonFrame frame;

        @SuppressLint("ClickableViewAccessibility")
        OrbItem(Context context, Action action, RailRadialMenuLayout.ButtonFrame frame) {
            super(context);
            this.frame = frame;
            setClickable(true);
            setFocusable(true);
            setClipToOutline(true);
            setElevation(dp(8));
            setContentDescription(action.description);
            setTooltipText(action.description);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            setBackground(new LiquidGlassOrbDrawable(
                    this, frame.circleLeft, frame.circleTop, action.active));

            int iconColor = action.active
                    ? WorkbenchUi.ON_ACCENT
                    : (action.danger ? WorkbenchUi.DANGER : WorkbenchUi.INK);
            ImageView iconView = new ImageView(context);
            iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iconView.setImageDrawable(new WorkbenchIcon(action.icon, iconColor));
            iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(iconView, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));

            setOnTouchListener((v, event) -> {
                int ev = event.getActionMasked();
                if (ev == MotionEvent.ACTION_DOWN) {
                    animate().cancel();
                    animate().scaleX(0.90f).scaleY(0.90f).setDuration(70).start();
                } else if (ev == MotionEvent.ACTION_UP || ev == MotionEvent.ACTION_CANCEL) {
                    animate().cancel();
                    animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                }
                return false;
            });

            setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                dismiss();
                action.run.run();
            });
        }
    }

    /** Monochrome Silver frosted circle aligned with WorkbenchUi.glass and ACCENT active tiles. */
    private final class LiquidGlassOrbDrawable extends Drawable {
        private final View hostItem;
        private final float orbLeftInScene;
        private final float orbTopInScene;
        private final boolean active;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint frostedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int cachedWidth = -1;
        private int cachedHeight = -1;

        LiquidGlassOrbDrawable(View hostItem, float orbLeftInScene, float orbTopInScene, boolean active) {
            this.hostItem = hostItem;
            this.orbLeftInScene = orbLeftInScene;
            this.orbTopInScene = orbTopInScene;
            this.active = active;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(Math.max(1f, dp(0.75f)));
            rimPaint.setColor(active ? 0x50ffffff : WorkbenchUi.RIM);
        }

        private void ensureShaders(int width, int height) {
            if (width == cachedWidth && height == cachedHeight) return;
            cachedWidth = width;
            cachedHeight = height;
            if (active) {
                fillPaint.setShader(null);
                fillPaint.setColor(WorkbenchUi.ACCENT);
                sheenPaint.setShader(null);
                sheenPaint.setColor(0);
            } else {
                frostedPaint.setShader(new LinearGradient(
                        0f, 0f, width, height,
                        0xbe1b1e24, 0xcf13161b, Shader.TileMode.CLAMP));
                fillPaint.setShader(new LinearGradient(
                        0f, 0f, width, height,
                        0xd61a1d22, 0xe6121418, Shader.TileMode.CLAMP));
                sheenPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, height,
                        0x18ffffff, 0x00ffffff, Shader.TileMode.CLAMP));
            }
        }

        @Override public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            if (w <= 0 || h <= 0) return;
            ensureShaders(w, h);
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float radius = Math.min(w, h) * 0.5f;

            if (active) {
                canvas.drawCircle(cx, cy, radius, fillPaint);
            } else {
                boolean blurred = scene.drawBackdropAt(
                        canvas,
                        orbLeftInScene + hostItem.getTranslationX(),
                        orbTopInScene + hostItem.getTranslationY());
                canvas.drawCircle(cx, cy, radius, blurred ? frostedPaint : fillPaint);
                canvas.drawCircle(cx, cy, radius, sheenPaint);
            }
            canvas.drawCircle(cx, cy, radius - rimPaint.getStrokeWidth() * 0.5f, rimPaint);
        }

        @Override public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            frostedPaint.setAlpha(alpha);
            rimPaint.setAlpha(alpha);
            sheenPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override public void setColorFilter(ColorFilter filter) {
            fillPaint.setColorFilter(filter);
            frostedPaint.setColorFilter(filter);
            rimPaint.setColorFilter(filter);
            sheenPaint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
