package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Overlay hosting two fast-navigation surfaces for HyperOS multi-split mode:
 * 1) A compact scrub preview soft-box while long-pressing and dragging the floating menu.
 * 2) A spatial fold overview showing all loaded windows when double-tapping the floating menu.
 */
@SuppressLint("ViewConstructor")
final class HyperQuickNavOverlay extends View {
    private static final int MAX_COPIES = 12;
    private static final int SCRUB_MAX_EDGE = 224;
    private static final int OVERVIEW_MAX_EDGE = 256;

    enum Mode { NONE, SCRUB, OVERVIEW }

    record WindowSource(String name, Drawable icon, RailFramePreview cached, SurfaceTexture surface,
                        int width, int height, boolean protectedContent, BooleanSupplier current) {}

    private static final class Tile {
        final int index;
        final String id;
        final String number;
        final RectF bounds;
        final RectF previewBounds;
        final Path previewClip;
        final CharSequence ellipsizedLabel;
        final float labelStartX;
        final boolean focused;
        final boolean onScreen;
        final WindowSource source;
        final Rect crop = new Rect();
        Bitmap image;
        boolean protectedContent;

        Tile(int index, String id, RectF bounds, RectF previewBounds, float previewRadius,
             CharSequence ellipsizedLabel, float labelStartX,
             boolean focused, boolean onScreen, WindowSource source) {
            this.index = index;
            this.id = id;
            this.number = Integer.toString(index + 1);
            this.bounds = bounds;
            this.previewBounds = previewBounds;
            this.previewClip = new Path();
            this.previewClip.addRoundRect(previewBounds, previewRadius, previewRadius, Path.Direction.CW);
            this.ellipsizedLabel = ellipsizedLabel;
            this.labelStartX = labelStartX;
            this.focused = focused;
            this.onScreen = onScreen;
            this.source = source;
            this.protectedContent = source != null && source.protectedContent;
        }
    }

    private final Handler main;
    private final Executor worker;
    private final Function<String, WindowSource> lookup;
    private final Consumer<String> onJumpWindow;
    private final Runnable onScrubInvalidated;
    private final Runnable onVisibilityChanged;
    private final DecelerateInterpolator decel = new DecelerateInterpolator(1.6f);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect savedBounds = new Rect();

    private Mode mode = Mode.NONE;
    private HyperQuickNavMath.ScrubTrack scrubTrack;
    private float scrubScrollX;
    private HyperQuickNavMath.FoldOverview overview;
    private String overviewTitle = "";
    private String pressedCardId;
    private volatile Batch activeBatch;
    private boolean copying;

    HyperQuickNavOverlay(Context context, Handler main, Executor worker,
                         Function<String, WindowSource> lookup,
                         Consumer<String> onJumpWindow,
                         Runnable onScrubInvalidated,
                         Runnable onVisibilityChanged) {
        super(context);
        this.main = main;
        this.worker = worker;
        this.lookup = lookup;
        this.onJumpWindow = onJumpWindow;
        this.onScrubInvalidated = onScrubInvalidated;
        this.onVisibilityChanged = onVisibilityChanged;
        setVisibility(GONE);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    boolean isActive() { return mode != Mode.NONE; }
    boolean isScrubbing() { return mode == Mode.SCRUB; }
    boolean isOverviewOpen() { return mode == Mode.OVERVIEW; }

    HyperQuickNavMath.ScrubTrack scrubTrack() { return scrubTrack; }

    boolean showScrub(HyperRibbonSession.LayoutSnapshot snapshot, float anchorCenterX,
                      float anchorTopY, float anchorBottomY, float startFingerX) {
        if (!HyperQuickNavMath.canScrub(snapshot)) return false;
        float dp = getResources().getDisplayMetrics().density;
        scrubTrack = new HyperQuickNavMath.ScrubTrack(
                snapshot, anchorCenterX, anchorTopY, anchorBottomY, startFingerX, dp);
        scrubScrollX = snapshot.scrollX;
        overview = null;
        overviewTitle = "";
        pressedCardId = null;
        mode = Mode.SCRUB;

        float tileRadius = 4f * dp;
        Tile[] tiles = new Tile[snapshot.order.size()];
        for (int i = 0; i < tiles.length; i++) {
            String id = snapshot.order.get(i);
            StageLayout.Bounds b = snapshot.boundsOf(id);
            float l = scrubTrack.projectPaneX(snapshot.axisStart(b));
            float r = scrubTrack.projectPaneX(snapshot.axisEnd(b));
            float inset = Math.min(dp, (r - l) * 0.06f);
            RectF tileRect = new RectF(l + inset, scrubTrack.mapTop, r - inset, scrubTrack.mapBottom);
            tiles[i] = new Tile(i, id, tileRect, tileRect, tileRadius, "", 0f,
                    false, snapshot.isOnScreen(id), lookup.apply(id));
        }
        startBatch(tiles, SCRUB_MAX_EDGE);
        revealAnimated();
        setContentDescription("连排分屏进度预览");
        onVisibilityChanged.run();
        return true;
    }

    void updateScrubScroll(float scrollX) {
        if (mode != Mode.SCRUB || scrubTrack == null) return;
        if (Math.abs(scrollX - scrubScrollX) < 0.25f) return;
        scrubScrollX = scrollX;
        invalidate();
    }

    void syncSnapshot(HyperRibbonSession.LayoutSnapshot snapshot) {
        if (mode == Mode.SCRUB && scrubTrack != null && !scrubTrack.matches(snapshot)) {
            onScrubInvalidated.run();
        } else if (mode == Mode.OVERVIEW && overview != null && !overview.matchesOrder(snapshot)) {
            hide();
        }
    }

    boolean showOverview(HyperRibbonSession.LayoutSnapshot snapshot, String focusedWindowId) {
        if (!HyperQuickNavMath.canFoldOverview(snapshot)) return false;
        float dp = getResources().getDisplayMetrics().density;
        overview = HyperQuickNavMath.foldOverview(snapshot, focusedWindowId, dp);
        scrubTrack = null;
        pressedCardId = null;
        mode = Mode.OVERVIEW;

        List<HyperQuickNavMath.FoldCard> cards = overview.cards;
        overviewTitle = "全部应用 · " + cards.size();
        Tile[] tiles = new Tile[cards.size()];
        float footerH = Math.min(26f * dp, Math.max(16f * dp, overview.cards.get(0).height() * 0.22f));
        float pad = Math.min(4f * dp, overview.cards.get(0).width() * 0.05f);
        float iconSide = Math.min(14f * dp, footerH * 0.65f);
        float previewRadius = 7f * dp;
        for (int i = 0; i < cards.size(); i++) {
            HyperQuickNavMath.FoldCard c = cards.get(i);
            RectF cardRect = new RectF(c.left, c.top, c.right, c.bottom);
            RectF previewRect = new RectF(
                    c.left + pad,
                    c.top + pad,
                    c.right - pad,
                    Math.max(c.top + pad + 8f * dp, c.bottom - footerH));
            WindowSource src = lookup.apply(c.windowId);
            float labelStart = src != null && src.icon != null
                    ? c.left + 6f * dp + iconSide + 5f * dp
                    : c.left + 8f * dp;
            float availLabelW = Math.max(8f * dp, c.right - 6f * dp - labelStart);
            String rawLabel = src != null && src.name != null ? src.name : ("应用 " + (c.index + 1));
            textPaint.setTextSize(11f * dp);
            textPaint.setFakeBoldText(c.focused);
            CharSequence ellipsized = TextUtils.ellipsize(rawLabel, textPaint, availLabelW, TextUtils.TruncateAt.END);
            tiles[i] = new Tile(c.index, c.windowId, cardRect, previewRect, previewRadius,
                    ellipsized, labelStart, c.focused, c.onScreen, src);
        }
        startBatch(tiles, OVERVIEW_MAX_EDGE);
        revealAnimated();
        setContentDescription("连排分屏全景，共 " + cards.size() + " 个应用，轻点卡片快速跳转");
        onVisibilityChanged.run();
        return true;
    }

    boolean hide() {
        if (mode == Mode.NONE) return false;
        animate().cancel();
        mode = Mode.NONE;
        scrubTrack = null;
        overview = null;
        overviewTitle = "";
        pressedCardId = null;
        // Drawn bitmaps may still be referenced by RenderThread; drop references only.
        activeBatch = null;
        setVisibility(GONE);
        setAlpha(1f);
        setScaleX(1f);
        setScaleY(1f);
        onVisibilityChanged.run();
        return true;
    }

    void protect(String windowId) {
        Batch batch = activeBatch;
        if (batch == null || windowId == null) return;
        for (Tile tile : batch.tiles) {
            if (!windowId.equals(tile.id)) continue;
            tile.protectedContent = true;
            tile.image = null;
            invalidate();
            return;
        }
    }

    private void revealAnimated() {
        animate().cancel();
        setVisibility(VISIBLE);
        setAlpha(0f);
        setScaleX(0.96f);
        setScaleY(0.96f);
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(decel).start();
        invalidate();
    }

    private void startBatch(Tile[] tiles, int maxEdge) {
        Batch batch = new Batch(tiles, maxEdge);
        activeBatch = batch;
        batch.copyNext();
    }

    private void advanceCopy() {
        copying = false;
        Batch batch = activeBatch;
        if (batch != null) batch.copyNext();
    }

    private final class Batch {
        final Tile[] tiles;
        final int maxEdge;
        int next;
        int copies;

        Batch(Tile[] tiles, int maxEdge) {
            this.tiles = tiles;
            this.maxEdge = maxEdge;
        }

        void copyNext() {
            if (copying) return;
            while (next < tiles.length && copies < MAX_COPIES) {
                Tile tile = tiles[next++];
                WindowSource src = tile.source;
                if (src == null || tile.protectedContent || !src.current.getAsBoolean()) continue;
                if (src.cached != null) continue;
                if (src.surface == null || src.width <= 0 || src.height <= 0) continue;
                copying = true;
                copies++;
                int edge = Math.min(maxEdge, Math.max(96,
                        Math.round(Math.max(tile.previewBounds.width(), tile.previewBounds.height()))));
                worker.execute(() -> {
                    if (activeBatch != this || tile.protectedContent) {
                        main.post(HyperQuickNavOverlay.this::advanceCopy);
                        return;
                    }
                    StageFrameCopy.copy(src.surface, src.width, src.height, edge, main, image -> {
                        if (image != null) {
                            if (activeBatch == this && !tile.protectedContent && src.current.getAsBoolean()) {
                                float aspect = tile.previewBounds.width() / Math.max(1f, tile.previewBounds.height());
                                RailFramePreview.ribbonCrop(tile.crop, image.getWidth(), image.getHeight(),
                                        aspect * src.height / src.width);
                                tile.image = image;
                                invalidate();
                            } else {
                                image.recycle();
                            }
                        }
                        advanceCopy();
                    });
                });
                return;
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (mode != Mode.OVERVIEW || overview == null) return false;
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();
        if (action == MotionEvent.ACTION_DOWN) {
            HyperQuickNavMath.FoldCard hit = overview.hitCard(x, y);
            pressedCardId = hit == null ? null : hit.windowId;
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (pressedCardId != null) {
                HyperQuickNavMath.FoldCard hit = overview.hitCard(x, y);
                String now = hit == null ? null : hit.windowId;
                if (!pressedCardId.equals(now)) {
                    pressedCardId = null;
                    invalidate();
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            HyperQuickNavMath.FoldCard hit = overview.hitCard(x, y);
            String target = hit != null && hit.windowId.equals(pressedCardId) ? hit.windowId : null;
            pressedCardId = null;
            if (target != null) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                hide();
                onJumpWindow.accept(target);
            } else if (!overview.inPanel(x, y)) {
                hide();
            } else {
                invalidate();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            pressedCardId = null;
            invalidate();
            return true;
        }
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (mode == Mode.SCRUB) {
            drawScrub(canvas);
        } else if (mode == Mode.OVERVIEW) {
            drawOverview(canvas);
        }
    }

    private void drawScrub(Canvas canvas) {
        HyperQuickNavMath.ScrubTrack track = scrubTrack;
        Batch batch = activeBatch;
        if (track == null || batch == null) return;
        float dp = getResources().getDisplayMetrics().density;

        // Soft floating glass box.
        rect.set(track.boxLeft, track.boxTop, track.boxRight, track.boxBottom);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xeb17202a);
        canvas.drawRoundRect(rect, 14f * dp, 14f * dp, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f * dp);
        paint.setColor(0x38ffffff);
        canvas.drawRoundRect(rect, 14f * dp, 14f * dp, paint);

        // Window tiles along the ribbon strip.
        for (Tile tile : batch.tiles) {
            drawPreviewContent(canvas, tile, 4f * dp, dp, true);
        }

        // Dim off-screen parts and highlight the active viewport window.
        float vLeft = track.visibleLeft(scrubScrollX);
        float vRight = track.visibleRight(scrubScrollX);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x780d1520);
        if (vLeft > track.mapLeft) {
            canvas.drawRect(track.mapLeft, track.mapTop, vLeft, track.mapBottom, paint);
        }
        if (vRight < track.mapRight) {
            canvas.drawRect(vRight, track.mapTop, track.mapRight, track.mapBottom, paint);
        }

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f * dp);
        paint.setColor(0xffffffff);
        rect.set(vLeft - dp, track.mapTop - 1.5f * dp, vRight + dp, track.mapBottom + 1.5f * dp);
        canvas.drawRoundRect(rect, 5f * dp, 5f * dp, paint);

        // Progress bar track + thumb underneath the preview strip.
        float barH = 3.5f * dp;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x3dffffff);
        rect.set(track.barLeft, track.barY - barH * 0.5f, track.barRight, track.barY + barH * 0.5f);
        canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, paint);

        float progress = track.progressForScroll(scrubScrollX);
        float thumbW = Math.max(22f * dp, (vRight - vLeft) * 0.55f);
        float thumbX = track.barLeft + (track.barRight - track.barLeft - thumbW) * progress;
        float thumbH = 5f * dp;
        paint.setColor(0xf2ffffff);
        rect.set(thumbX, track.barY - thumbH * 0.5f, thumbX + thumbW, track.barY + thumbH * 0.5f);
        canvas.drawRoundRect(rect, thumbH * 0.5f, thumbH * 0.5f, paint);
    }

    private void drawOverview(Canvas canvas) {
        HyperQuickNavMath.FoldOverview layout = overview;
        Batch batch = activeBatch;
        if (layout == null || batch == null) return;
        float dp = getResources().getDisplayMetrics().density;

        // Scrim behind the spatial fold container.
        canvas.drawColor(0x880b1118);

        // Main folded container card.
        rect.set(layout.panelLeft, layout.panelTop, layout.panelRight, layout.panelBottom);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xf0161f29);
        canvas.drawRoundRect(rect, 18f * dp, 18f * dp, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f * dp);
        paint.setColor(0x33ffffff);
        canvas.drawRoundRect(rect, 18f * dp, 18f * dp, paint);

        // Header title & hint.
        float headerBaseline = layout.panelTop + layout.headerHeight * 0.62f;
        textPaint.setTextSize(14f * dp);
        textPaint.setFakeBoldText(true);
        textPaint.setColor(0xfff1f5f9);
        textPaint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(overviewTitle, layout.panelLeft + 18f * dp, headerBaseline, textPaint);

        if (layout.panelRight - layout.panelLeft >= 240f * dp) {
            textPaint.setTextSize(11.5f * dp);
            textPaint.setFakeBoldText(false);
            textPaint.setColor(0x99d2dde8);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("轻点卡片快速跳转", layout.panelRight - 18f * dp, headerBaseline, textPaint);
        }

        // Draw every folded window card.
        for (Tile tile : batch.tiles) {
            boolean pressed = tile.id.equals(pressedCardId);
            float radius = 10f * dp;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(pressed ? 0xff2c3a49 : (tile.focused ? 0xff223040 : 0xff1d2733));
            canvas.drawRoundRect(tile.bounds, radius, radius, paint);

            drawPreviewContent(canvas, tile, 7f * dp, dp, false);

            // Number pill in the top-left corner of the card.
            float pillSize = Math.min(18f * dp, Math.min(tile.previewBounds.width(), tile.previewBounds.height()) * 0.35f);
            if (pillSize >= 10f * dp) {
                float pillLeft = tile.previewBounds.left + 4f * dp;
                float pillTop = tile.previewBounds.top + 4f * dp;
                rect.set(pillLeft, pillTop, pillLeft + pillSize, pillTop + pillSize);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(tile.focused ? WorkbenchUi.ACCENT : 0xb80e1620);
                canvas.drawRoundRect(rect, pillSize * 0.5f, pillSize * 0.5f, paint);

                textPaint.setTextSize(pillSize * 0.58f);
                textPaint.setFakeBoldText(true);
                textPaint.setColor(tile.focused ? WorkbenchUi.ON_ACCENT : 0xfff1f5f9);
                textPaint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(tile.number, rect.centerX(), rect.centerY() + pillSize * 0.21f, textPaint);
            }

            // Footer: app icon + cached ellipsized app name.
            float footerH = tile.bounds.bottom - tile.previewBounds.bottom;
            float footerCenterY = (tile.previewBounds.bottom + tile.bounds.bottom) * 0.5f;
            float iconSide = Math.min(14f * dp, footerH * 0.65f);
            if (tile.source != null && tile.source.icon != null && iconSide >= 8f * dp) {
                int ix = Math.round(tile.bounds.left + 6f * dp);
                int iy = Math.round(footerCenterY - iconSide * 0.5f);
                int is = Math.round(iconSide);
                tile.source.icon.copyBounds(savedBounds);
                tile.source.icon.setBounds(ix, iy, ix + is, iy + is);
                tile.source.icon.draw(canvas);
                tile.source.icon.setBounds(savedBounds);
            }
            if (tile.ellipsizedLabel.length() > 0 && tile.labelStartX < tile.bounds.right - 4f * dp) {
                textPaint.setTextSize(11f * dp);
                textPaint.setFakeBoldText(tile.focused);
                textPaint.setColor(tile.focused ? 0xffffffff : 0xdde2eaf2);
                textPaint.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(tile.ellipsizedLabel, 0, tile.ellipsizedLabel.length(),
                        tile.labelStartX, footerCenterY + 4f * dp, textPaint);
            }

            // Card border (accent for focused, subtle light border for on-screen).
            paint.setStyle(Paint.Style.STROKE);
            if (tile.focused) {
                paint.setStrokeWidth(2f * dp);
                paint.setColor(WorkbenchUi.ACCENT);
            } else if (tile.onScreen) {
                paint.setStrokeWidth(1.2f * dp);
                paint.setColor(0x88ffffff);
            } else {
                paint.setStrokeWidth(1f * dp);
                paint.setColor(0x26ffffff);
            }
            canvas.drawRoundRect(tile.bounds, radius, radius, paint);
        }
    }

    private void drawPreviewContent(Canvas canvas, Tile tile, float radius, float dp, boolean compactNumber) {
        RectF b = tile.previewBounds;
        WindowSource src = tile.source;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff2c3844);
        canvas.drawRoundRect(b, radius, radius, paint);

        if (src != null && !tile.protectedContent
                && (src.cached != null || tile.image != null)
                && src.current.getAsBoolean()) {
            int save = canvas.save();
            canvas.clipPath(tile.previewClip);
            paint.setColor(0xffffffff);
            if (src.cached != null) {
                src.cached.drawInto(canvas, null, b);
            } else if (tile.image != null && !tile.image.isRecycled()) {
                canvas.drawBitmap(tile.image, tile.crop, b, paint);
            }
            canvas.restoreToCount(save);
            return;
        }

        float side = Math.min((compactNumber ? 22f : 34f) * dp, Math.min(b.width(), b.height()) * 0.60f);
        if (src != null && src.icon != null) {
            src.icon.copyBounds(savedBounds);
            int x = Math.round(b.centerX() - side * 0.5f);
            int y = Math.round(b.centerY() - side * 0.5f);
            int s = Math.round(side);
            src.icon.setBounds(x, y, x + s, y + s);
            src.icon.draw(canvas);
            src.icon.setBounds(savedBounds);
        } else {
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(side * 0.65f);
            textPaint.setFakeBoldText(true);
            textPaint.setColor(0xffe7eef5);
            canvas.drawText(tile.number, b.centerX(), b.centerY() + side * 0.24f, textPaint);
        }
    }
}
