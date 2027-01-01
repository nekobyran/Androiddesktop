package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.Objects;

/** A non-intercepting drag surface. Only the short-lived shelf receipt accepts touches. */
@android.annotation.SuppressLint("ViewConstructor") // Scene-owned, never inflated from an XML layout.
final class TransferDragOverlay extends FrameLayout {
    enum End { CANCEL, TARGET, SHELF }

    private final float density;
    private final TransferDragPose pose = new TransferDragPose();
    private final RectF grab = new RectF(), target = new RectF(), rim = new RectF();
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final FrameLayout card;
    private final ImageView photo;
    private final TextView excerpt, badge, label, shelf;
    private final View stripe;
    private final Drawable normalShelf, readyShelf;
    private final WorkbenchIcon tray, readyTray;
    private final TransferSceneAdapter adapter;
    private final RectF headerShelf = new RectF();
    private final Runnable expire = this::hide;
    private TransferPolicy.DropTarget hovered;
    private End end;
    private float fingerX, fingerY, originX, originY, tilt;
    private float startX, startY, startScale, startAngle, finishX, finishY;
    private long liftAt, shelfAt, targetAt, endAt, lastMove, dockAt;
    private float dockFrom;
    private boolean active, canStore, docking, oneStep;
    private boolean movingCardOnly;
    private int items, stored;
    private String itemLabel = "";

    TransferDragOverlay(Context context, TransferSceneAdapter adapter,
                        Runnable openShelf) {
        super(context);
        this.adapter = adapter;
        density = getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        setClipChildren(false);
        setVisibility(GONE);
        edge.setStyle(Paint.Style.STROKE);
        glow.setShader(new RadialGradient(0, 0, dp(170), 0x4854d9b0, 0x0054d9b0, Shader.TileMode.CLAMP));

        card = new FrameLayout(context);
        card.setBackground(WorkbenchUi.shape(context, 0xfffcfefd, 17));
        card.setElevation(dp(14));
        card.setClipToOutline(true);
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        photo = new ImageView(context);
        photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        photo.setBackground(WorkbenchUi.shape(context, 0xffffffff, 14));
        photo.setClipToOutline(true);
        LayoutParams photoParams = new LayoutParams(-1, -1);
        int inset = dp(3);
        photoParams.setMargins(inset, inset, inset, inset);
        card.addView(photo, photoParams);
        excerpt = WorkbenchUi.text(context, "", 15, 0xff172522);
        excerpt.setLineSpacing(dp(2), 1.06f);
        excerpt.setEllipsize(TextUtils.TruncateAt.END);
        excerpt.setPadding(dp(22), dp(12), dp(15), dp(12));
        excerpt.setMinHeight(dp(52));
        card.addView(excerpt, new LayoutParams(-2, -2));
        stripe = new View(context);
        stripe.setBackground(WorkbenchUi.shape(context, 0xff39b496, 2));
        LayoutParams rule = new LayoutParams(dp(3), dp(27), Gravity.CENTER_VERTICAL);
        rule.setMargins(dp(10), dp(13), 0, dp(13));
        card.addView(stripe, rule);
        addView(card, new LayoutParams(-2, -2));

        badge = pill(14);
        GradientDrawable circle = WorkbenchUi.shape(context, 0xff0aae80, 20);
        circle.setStroke(dp(2), 0xffffffff);
        badge.setBackground(circle);
        badge.setElevation(dp(17));
        addView(badge, new LayoutParams(dp(31), dp(31)));

        label = pill(14);
        label.setPadding(dp(12), 0, dp(14), 0);
        label.setCompoundDrawablePadding(dp(7));
        label.setBackground(WorkbenchUi.panel(context, 22));
        addView(label, new LayoutParams(-2, dp(40)));

        shelf = pill(14);
        shelf.setCompoundDrawablePadding(dp(7));
        shelf.setOnClickListener(v -> openShelf.run());
        normalShelf = WorkbenchUi.panel(context, 22);
        readyShelf = WorkbenchUi.shape(context, 0xffacf3d8, 22);
        tray = trayIcon(0xffffffff);
        readyTray = trayIcon(0xff10362c);
        addView(shelf, new LayoutParams(dp(152), dp(40), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    }

    private TextView pill(int sp) {
        TextView view = WorkbenchUi.text(getContext(), "", sp, 0xffffffff);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.CENTER);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setElevation(dp(7));
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private WorkbenchIcon trayIcon(int color) {
        WorkbenchIcon icon = new WorkbenchIcon(WorkbenchIcon.Kind.COLLECTION, color);
        icon.setBounds(0, 0, dp(20), dp(20));
        return icon;
    }

    void setOneStepTheme(boolean enabled) { oneStep = enabled; }

    float headerBottom() {
        return oneStep ? adapter.transferHeaderBottom(headerShelf) : 0f;
    }

    boolean hitsShelf(float x, float y, int width) {
        return headerBottom() > 0 ? headerShelf.contains(x, y) : TransferShelf.atEdge(x, y, width, density);
    }

    private void configurePose(float header) {
        pose.topInset = header > 0 ? header + dp(6) : 0;
        pose.dockCenterX = header > 0 ? headerShelf.centerX() : -1;
    }

    void showShelfTarget(int count) {
        if (end != null) hide();
        movingCardOnly = false;
        stored = count;
        if (!canStore) {
            canStore = true;
            shelfAt = SystemClock.uptimeMillis();
        }
        styleShelf(false);
        setVisibility(VISIBLE);
        invalidate();
    }

    private float dockAmount(long now) {
        return mix(dockFrom, docking ? 1 : 0, ease(progress(now - dockAt, 140)));
    }

    private void styleShelf(boolean hot) {
        if (hot != docking) {
            long now = SystemClock.uptimeMillis();
            dockFrom = dockAmount(now);
            dockAt = now;
            docking = hot;
        }
        shelf.setClickable(false);
        shelf.setFocusable(false);
        shelf.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shelf.setBackground(hot ? readyShelf : normalShelf);
        shelf.setTextColor(hot ? 0xff10362c : 0xffffffff);
        shelf.setCompoundDrawables(hot ? readyTray : tray, null, null, null);
        shelf.setText(hot ? "松手暂存" : stored > 0 ? "暂存架  ·  " + stored : "暂存架");
    }

    void show(float x, float y, String summary, int count, Bitmap thumbnail) {
        if (end != null) hide();
        if (!active) {
            active = true;
            originX = x;
            originY = y;
            liftAt = SystemClock.uptimeMillis();
            lastMove = liftAt;
            tilt = -2.5f;
        }
        fingerX = x;
        fingerY = y;
        updateContent(summary, count, thumbnail);
        setVisibility(VISIBLE);
    }

    void showGrabHighlight(RectF rect, float x, float y, String summary) {
        show(x, y, summary, 0, null);
        if (rect != null && rect.width() > 4 && rect.height() > 4) {
            grab.set(rect);
            originX = grab.centerX();
            originY = grab.centerY();
        }
    }

    void clearGrabHighlight() { grab.setEmpty(); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = Math.round(2 * TransferShelf.halfWidth(MeasureSpec.getSize(widthSpec), density));
        shelf.getLayoutParams().width = width;
        super.onMeasure(widthSpec, heightSpec);
    }

    private int sceneWidth() { return ((View) getParent()).getWidth(); }
    private int sceneHeight() { return ((View) getParent()).getHeight(); }

    void updateContent(String summary, int count, Bitmap thumbnail) {
        if (!active || end != null) return;
        movingCardOnly = false;
        items = count;
        itemLabel = count > 1 ? String.valueOf(count) : "";
        syncBadge();
        int width = sceneWidth(), height = sceneHeight();
        boolean image = thumbnail != null && !thumbnail.isRecycled();
        photo.setVisibility(image ? VISIBLE : GONE);
        excerpt.setVisibility(image ? GONE : VISIBLE);
        stripe.setVisibility(image ? GONE : VISIBLE);
        photo.setImageBitmap(image ? thumbnail : null);
        LayoutParams params = (LayoutParams) card.getLayoutParams();
        if (image) {
            pose.fitImage(thumbnail.getWidth(), thumbnail.getHeight(),
                    Math.min(dp(222), Math.round(width * .52f)),
                    Math.min(dp(166), Math.round(height * .34f)));
            params.width = Math.max(dp(38), pose.imageWidth + dp(6));
            params.height = Math.max(dp(38), pose.imageHeight + dp(6));
        } else {
            params.width = params.height = LayoutParams.WRAP_CONTENT;
            excerpt.setMaxWidth(Math.min(dp(247), Math.round(width * .68f)));
            excerpt.setMaxLines(height < dp(340) ? 2 : 3);
            excerpt.setText(summary);
        }
        card.setLayoutParams(params);
        invalidate();
    }

    private void syncBadge() {
        badge.setText(hovered != null ? "＋" : itemLabel);
    }

    void update(float x, float y, TransferPolicy.DropTarget hit) {
        if (!active || end != null) return;
        long now = SystemClock.uptimeMillis();
        float speed = (x - fingerX) / (density * Math.max(8L, now - lastMove));
        tilt += .35f * (TransferDragPose.clamp(-2.5f - speed * 3f, -6f, 3f) - tilt);
        fingerX = x;
        fingerY = y;
        lastMove = now;
        float header = headerBottom();
        boolean onShelf = canStore && (header > 0 ? headerShelf.contains(x, y)
                : TransferShelf.atEdge(x, y, sceneWidth(), density));
        if (onShelf) hit = null;
        // Once the lift and shelf settle, translation and rotation can reuse the display list.
        // A new target, changed shelf state or fresh layout still needs the full pass below.
        if (movingCardOnly && hit == null && onShelf == docking && !isLayoutRequested()) {
            configurePose(header);
            pose.placeCard(getWidth(), getHeight(), density, x, y, card.getWidth(), card.getHeight(),
                    canStore, docking ? 1 : 0);
            moveCard(pose.cardX, pose.cardY, tilt, card.getScaleX());
            return;
        }
        movingCardOnly = false;
        if (onShelf != docking) styleShelf(onShelf);
        if (hit != null) {
            target.set(hit.left, hit.top, hit.right, hit.bottom);
            if (hovered == null || hit.instance != hovered.instance
                    || !Objects.equals(hit.windowId, hovered.windowId)
                    || !hit.label.equals(hovered.label) || !hit.packageName.equals(hovered.packageName)) {
                targetAt = now;
                pose.enterTarget(sceneWidth(), x);
                label.setText(getResources().getString(R.string.stage_drop_target,
                        hit.label.isEmpty() ? "此窗口" : hit.label));
                label.setMaxWidth(Math.min(dp(224), Math.max(1, sceneWidth() - dp(28))));
                Drawable icon = adapter.iconForTarget(hit);
                // Do not steal the original badge's callback or change its bounds.
                Drawable copy = icon == null || icon.getConstantState() == null ? null
                        : icon.getConstantState().newDrawable(getResources()).mutate();
                if (copy != null) copy.setBounds(0, 0, dp(23), dp(23));
                label.setCompoundDrawables(copy, null, null, null);
            }
        }
        boolean badgeChanged = (hovered == null) != (hit == null);
        hovered = hit;
        if (badgeChanged) syncBadge();
        invalidate();
    }

    /** Retire only the visual. Delivery, cancellation and ownership cleanup never wait for animation. */
    void finish(End reason, int shelfCount) {
        if (!active || end != null || card.getWidth() == 0) {
            hide();
            // Deposits from a menu have no floating card, but get the same receipt.
            if (reason != End.SHELF) return;
            showShelfTarget(shelfCount);
        }
        end = reason;
        endAt = SystemClock.uptimeMillis();
        startX = card.getTranslationX() + card.getWidth() / 2f;
        startY = card.getTranslationY() + card.getHeight() / 2f;
        startAngle = card.getRotation();
        startScale = card.getScaleX();
        boolean headerDrop = reason == End.SHELF && headerBottom() > 0;
        finishX = headerDrop ? headerShelf.centerX() : reason == End.SHELF ? getWidth() / 2f : reason == End.CANCEL ? originX : fingerX;
        finishY = headerDrop ? headerShelf.centerY() : reason == End.SHELF ? dp(24) : reason == End.CANCEL ? originY : fingerY;
        if (reason == End.SHELF) {
            if (!canStore) shelfAt = endAt;
            canStore = true;
            stored = shelfCount;
            styleShelf(false);
            shelf.setClickable(true);
            shelf.setFocusable(true);
            shelf.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            postDelayed(expire, 3500);
        }
        invalidate();
    }

    void hide() {
        if (getVisibility() == GONE) return;
        removeCallbacks(expire);
        active = canStore = docking = movingCardOnly = false;
        dockAt = 0;
        dockFrom = 0;
        end = null;
        hovered = null;
        grab.setEmpty();
        shelf.setClickable(false);
        photo.setImageDrawable(null);
        excerpt.setText("");
        label.setCompoundDrawables(null, null, null, null);
        setVisibility(GONE);
    }

    @Override protected void onDetachedFromWindow() {
        hide();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        float lift = progress(now - liftAt, 205);
        float enter = progress(now - shelfAt, 160);
        float hover = hovered == null ? 0 : progress(now - targetAt, 145);
        float release = end == null ? 0 : progress(now - endAt, end == End.CANCEL ? 285 : 205);
        float fade = 1 - release;
        if (end != null && release >= 1) {
            card.setAlpha(0);
            badge.setAlpha(0);
            label.setAlpha(0);
            if (end != End.SHELF) {
                shelf.setAlpha(0);
                hide();
                return;
            }
            if (active) {
                active = false;
                photo.setImageDrawable(null);
                excerpt.setText("");
            }
        }
        float header = headerBottom();
        if (canStore && header > 0 && end != End.SHELF) {
            shelf.setAlpha(0);
            drawEdge(canvas, headerShelf, dp(7), (docking ? 1 : .6f) * fade);
        } else if (canStore) {
            float visibility = ease(enter) * (end == End.SHELF ? 1 : fade);
            shelf.setAlpha(visibility);
            shelf.setTranslationY(header + dp(3) - dp(43) * (1 - visibility));
        } else shelf.setAlpha(0);
        if (!active) {
            card.setAlpha(0);
            badge.setAlpha(0);
            label.setAlpha(0);
            if (enter < 1) postInvalidateOnAnimation();
            return;
        }
        int cw = card.getWidth(), ch = card.getHeight();
        float dock = dockAmount(now);
        configurePose(header);
        pose.place(getWidth(), getHeight(), density, fingerX, fingerY,
                cw, ch, label.getWidth(), label.getHeight(), canStore, dock);
        float reveal = ease(lift);
        float zoom = mix(1 - ease(hover) * .03f, .62f, dock);
        float x = mix(originX, pose.cardX, reveal);
        float y = mix(originY, pose.cardY, reveal);
        float angle = tilt * reveal;
        zoom *= .88f + .12f * reveal + .065f * lift * (1 - lift) * 4;
        if (end != null) {
            float travel = ease(release);
            if (end == End.CANCEL) travel += .055f * release * (1 - release) * 4;
            x = mix(startX, finishX, travel);
            y = mix(startY, finishY, travel);
            angle = startAngle * (1 - travel);
            zoom = mix(startScale, end == End.CANCEL ? .88f : .15f, travel);
        }
        float alpha = reveal * (1 - release * release);
        moveCard(x, y, angle, zoom);
        scaleAndFade(card, zoom, alpha);
        scaleAndFade(badge, zoom, alpha * (items > 1 ? 1 : ease(hover)));
        label.setAlpha(pose.labelFits ? ease(hover) * Math.max(0, 1 - 3 * release) : 0);
        label.setTranslationX(pose.labelX - label.getWidth() / 2f);
        label.setTranslationY(pose.labelY - label.getHeight() / 2f + dp(7) * (1 - ease(hover)));

        if (!grab.isEmpty()) drawEdge(canvas, grab, dp(12), reveal * fade);
        if (hovered != null && !target.isEmpty()) {
            float strength = ease(hover) * fade;
            float radius = oneStep ? dp(4) : dp(17);
            glow.setAlpha(Math.round(255 * strength));
            float reach = dp(170);
            canvas.save();
            canvas.translate(fingerX, fingerY);
            canvas.clipRect(-reach, -reach, reach, reach);
            canvas.drawRoundRect(target.left - fingerX, target.top - fingerY,
                    target.right - fingerX, target.bottom - fingerY, radius, radius, glow);
            canvas.restore();
            drawEdge(canvas, target, radius, strength);
        }
        boolean animating = end != null ? release < 1 : lift < 1 || (canStore && (enter < 1 || now - dockAt < 140))
                || (hovered != null && hover < 1);
        movingCardOnly = !animating && end == null && grab.isEmpty() && hovered == null;
        if (animating) postInvalidateOnAnimation();
    }

    private void drawEdge(Canvas canvas, RectF rect, float radius, float strength) {
        rim.set(rect);
        rim.inset(dp(2), dp(2));
        edge.setColor(0xffffffff);
        edge.setAlpha(Math.round(232 * strength));
        edge.setStrokeWidth(dp(3));
        canvas.drawRoundRect(rim, radius, radius, edge);
        edge.setColor(oneStep ? 0xff2dbe60 : 0xff1bbb95);
        edge.setAlpha(Math.round(242 * strength));
        edge.setStrokeWidth(density * 1.7f);
        canvas.drawRoundRect(rim, radius, radius, edge);
    }

    private void moveCard(float x, float y, float angle, float zoom) {
        translate(card, x, y);
        card.setRotation(angle);
        if (items > 1 || hovered != null) {
            translate(badge, x + card.getWidth() * zoom * .46f, y - card.getHeight() * zoom * .48f);
        }
    }

    private static void translate(View view, float x, float y) {
        view.setTranslationX(x - view.getWidth() / 2f);
        view.setTranslationY(y - view.getHeight() / 2f);
    }

    private static void scaleAndFade(View view, float scale, float alpha) {
        view.setScaleX(scale);
        view.setScaleY(scale);
        view.setAlpha(alpha);
    }

    private static float progress(long age, int duration) { return Math.min(1, age / (float) duration); }
    private static float ease(float t) { return 1 - (1 - t) * (1 - t) * (1 - t); }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private int dp(float value) { return Math.round(value * density); }
}
