package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import cn.paperfly.workbench.model.CropRegion;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

/** Transparent editor over a temporarily fitted live window. No reparenting or display resize. */
final class SliceEditor extends Dialog {
    interface Host {
        boolean valid();
        void present(float x, float y, float width, float height);
        void finish(boolean confirmed, CropRegion selection);
    }

    private static final int BACKGROUND = 0xff111419;
    private static final int ACCENT = 0xff6fe9cd;
    private final View scene;
    private final Host host;
    private final int width, height;
    private final SurfaceTexture source;
    private final ExecutorService worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int[] sceneOrigin = new int[2], areaOrigin = new int[2];
    private final Area area;
    private final TextView[] ratios = new TextView[4];
    private final TextView magnet;
    private final TextView hint;
    private final ViewTreeObserver.OnPreDrawListener present = this::presentLiveSource;
    private boolean confirmed;
    private volatile boolean stopped;
    private boolean snap = true;
    private int[] layers;
    private float ratio;
    private CropRegion region;

    SliceEditor(Activity activity, View scene, Host host, int width, int height, CropRegion region,
                SurfaceTexture source, ExecutorService worker, boolean video) {
        super(activity, R.style.WorkbenchDialogTheme);
        this.scene = scene;
        this.host = host;
        this.width = width;
        this.height = height;
        this.region = region != null ? SliceGeometry.fit(region, 0f) : SliceGeometry.DEFAULT;
        this.source = source;
        this.worker = worker;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setWindowAnimations(0);
        LinearLayout container = WorkbenchUi.column(getContext());
        String label = video ? "框选视频画面" : "自由拼装";
        container.setAccessibilityPaneTitle(label);
        area = new Area();
        LinearLayout bar = row();
        container.addView(bar);
        button(bar, "取消", this::dismiss);
        TextView title = WorkbenchUi.text(getContext(), label, 16, WorkbenchUi.INK);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, dp(44), 2f));
        TextView done = button(bar, "完成", () -> {
            confirmed = host.valid();
            dismiss();
        });
        done.setBackground(WorkbenchUi.touch(getContext(), ACCENT, 12));
        done.setTextColor(BACKGROUND);
        hint = WorkbenchUi.text(getContext(), "轻点吸附 · 框外重画 · 双指微调", 12, WorkbenchUi.MUTED);
        hint.setBackgroundColor(BACKGROUND);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(6), 0, dp(6), dp(4));
        container.addView(hint);
        container.addView(area, new LinearLayout.LayoutParams(-1, 0, 1f));
        LinearLayout tools = row();
        container.addView(tools);
        String[] labels = {"自由", "16:9", "4:3", "1:1"};
        float[] values = {0f, 16f / 9, 4f / 3, 1f};
        for (int i = 0; i < ratios.length; i++) {
            int index = i;
            ratios[i] = button(tools, labels[i], () -> chooseRatio(index, values[index]));
        }
        if (video) button(tools, "整窗", () -> {
            this.region = OneStepVideo.FULL;
            chooseRatio(0, 0f);
        });
        magnet = button(tools, "吸附", this::toggleSnap);
        active(magnet, true);
        active(ratios[0], true);
        setContentView(container);
        window.setLayout(-1, -1);
    }

    private void toggleSnap() {
        area.revision++;
        snap = !snap;
        active(magnet, snap);
        hint.setText(snap ? "轻点吸附 · 框外重画 · 双指微调" : "已关闭吸附 · 可拖动边框或双指微调");
    }

    private int dp(float value) { return WorkbenchUi.dp(getContext(), value); }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(getContext());
        row.setBackgroundColor(BACKGROUND);
        row.setPadding(dp(6), dp(4), dp(6), dp(4));
        row.setGravity(Gravity.CENTER);
        return row;
    }

    private TextView button(LinearLayout row, String label, Runnable action) {
        TextView button = WorkbenchUi.text(getContext(), label, 14, WorkbenchUi.INK);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        active(button, false);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1f);
        p.setMargins(dp(2), 0, dp(2), 0);
        row.addView(button, p);
        return button;
    }

    private void active(TextView button, boolean selected) {
        button.setSelected(selected);
        button.setTextColor(selected ? ACCENT : WorkbenchUi.INK);
        button.setBackground(WorkbenchUi.touch(getContext(), selected ? 0x266fe9cd : WorkbenchUi.TILE, 12));
    }

    private void chooseRatio(int index, float value) {
        area.revision++;
        ratio = value * height / width;
        if (ratio > 0f) region = SliceGeometry.fit(region, ratio);
        for (int i = 0; i < ratios.length; i++) active(ratios[i], i == index);
        area.invalidate();
    }

    void setLayerBounds(int[] bounds) {
        if (!isShowing() || stopped || !host.valid()) return;
        layers = bounds;
        if (bounds == null) {
            snap = false;
            active(magnet, false);
            magnet.setEnabled(false);
            magnet.setAlpha(.45f);
            hint.setText("仅支持手动框选 · 框外重画 · 双指微调");
        }
    }

    @Override protected void onStart() {
        super.onStart();
        scene.getViewTreeObserver().addOnPreDrawListener(present);
    }

    @Override protected void onStop() {
        if (!stopped) {
            stopped = true;
            area.revision++;
            if (scene.getViewTreeObserver().isAlive())
                scene.getViewTreeObserver().removeOnPreDrawListener(present);
            area.clearSample();
            host.finish(confirmed && host.valid(), region);
        }
        super.onStop();
    }

    private boolean presentLiveSource() {
        if (!host.valid()) {
            main.post(this::dismiss);
        } else if (!area.image.isEmpty()) {
            RectF live = area.pinching ? area.pinchPreview : area.image;
            host.present(live.left + areaOrigin[0] - sceneOrigin[0],
                    live.top + areaOrigin[1] - sceneOrigin[1], live.width(), live.height());
        }
        return true;
    }

    private final class Area extends View {
        final RectF image = new RectF(), box = new RectF(), loupe = new RectF();
        final RectF pinchPreview = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        final Runnable hideSample = this::clearSample;
        CropRegion start;
        Bitmap sample;
        volatile int revision;
        int handle;
        float startX, startY, span, focusX, focusY;
        boolean moved, pinching, captured;
        volatile boolean busy;

        Area() {
            super(SliceEditor.this.getContext());
            setContentDescription("拖动四边调整区域，框内移动，框外重画，双指微调");
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            scene.getLocationOnScreen(sceneOrigin);
            getLocationOnScreen(areaOrigin);
            int x = sceneOrigin[0] - areaOrigin[0], y = sceneOrigin[1] - areaOrigin[1];
            float left = Math.max(0, x) + dp(12), top = Math.max(0, y) + dp(12);
            float right = Math.min(getWidth(), x + scene.getWidth()) - dp(12);
            float bottom = Math.min(getHeight(), y + scene.getHeight()) - dp(12);
            float scale = Math.min((right - left) / width, (bottom - top) / height);
            if (scale <= 0) return;
            image.set((left + right - width * scale) / 2, (top + bottom - height * scale) / 2,
                    (left + right + width * scale) / 2, (top + bottom + height * scale) / 2);
            scene.invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            if (image.isEmpty()) {
                c.drawColor(BACKGROUND);
                return;
            }
            float w = image.width(), h = image.height();
            CropRegion visible = pinching ? start : region;
            box.set(image.left + visible.left * w, image.top + visible.top * h,
                    image.left + visible.right * w, image.top + visible.bottom * h);
            shade(c, 0, 0, getWidth(), getHeight(), image, BACKGROUND);
            shade(c, image.left, image.top, image.right, image.bottom, box, pinching ? BACKGROUND : 0x98111419);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(ACCENT);
            c.drawRect(box, paint);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(5));
            float cx = box.centerX(), cy = box.centerY();
            float dx = Math.min(dp(11), box.width() / 4), dy = Math.min(dp(11), box.height() / 4);
            c.drawLine(cx - dx, box.top, cx + dx, box.top, paint);
            c.drawLine(cx - dx, box.bottom, cx + dx, box.bottom, paint);
            c.drawLine(box.left, cy - dy, box.left, cy + dy, paint);
            c.drawLine(box.right, cy - dy, box.right, cy + dy, paint);
            if (sample != null && !pinching) drawLoupe(c);
        }

        private void shade(Canvas c, float l, float t, float r, float b, RectF hole, int color) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            c.drawRect(l, t, r, hole.top, paint);
            c.drawRect(l, hole.bottom, r, b, paint);
            c.drawRect(l, hole.top, hole.left, hole.bottom, paint);
            c.drawRect(hole.right, hole.top, r, hole.bottom, paint);
        }

        private void drawLoupe(Canvas c) {
            float side = Math.min(dp(100), Math.min(getHeight(), getWidth()) * .45f);
            float left = focusX >= .5f ? dp(8) : getWidth() - dp(8) - side;
            loupe.set(left, dp(8), left + side, dp(8) + side);
            int save = c.save();
            c.clipRect(loupe);
            c.drawColor(BACKGROUND);
            c.translate(loupe.centerX(), loupe.centerY());
            float scale = 3f * image.width() / sample.getWidth();
            c.scale(scale, scale);
            c.drawBitmap(sample, -focusX * sample.getWidth(), -focusY * sample.getHeight(), null);
            c.restoreToCount(save);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(ACCENT);
            paint.setStrokeWidth(dp(1));
            c.drawRect(loupe, paint);
            c.drawLine(loupe.left, loupe.centerY(), loupe.right, loupe.centerY(), paint);
            c.drawLine(loupe.centerX(), loupe.top, loupe.centerX(), loupe.bottom, paint);
        }

        private float x(float px) { return SliceGeometry.clamp((px - image.left) / image.width(), 0, 1); }
        private float y(float px) { return SliceGeometry.clamp((px - image.top) / image.height(), 0, 1); }
        private float span(MotionEvent e) {
            return Math.max(1f, (float)Math.hypot(e.getX(1) - e.getX(), e.getY(1) - e.getY()));
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (image.isEmpty()) return true;
            float x = x(e.getX()), y = y(e.getY());
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    revision++;
                    captured = e.getX() >= image.left - dp(12) && e.getX() <= image.right + dp(12)
                            && e.getY() >= image.top - dp(12) && e.getY() <= image.bottom + dp(12);
                    moved = pinching = false;
                    start = region;
                    startX = x;
                    startY = y;
                    handle = SliceGeometry.hit(start, x, y, dp(16) / image.width(), dp(16) / image.height());
                    removeCallbacks(hideSample);
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    if (captured && !pinching && e.getPointerCount() == 2) {
                        start = region;
                        span = span(e);
                        pinching = true;
                        pinchPreview.set(image);
                        startX = x((e.getX() + e.getX(1)) * .5f);
                        startY = y((e.getY() + e.getY(1)) * .5f);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!captured) break;
                    if (pinching) {
                        if (e.getPointerCount() != 2) break;
                        x = x((e.getX() + e.getX(1)) * .5f);
                        y = y((e.getY() + e.getY(1)) * .5f);
                        float spread = Math.min(3f, span(e) / span);
                        float zoom = Math.max(Math.max(start.right - start.left, start.bottom - start.top), spread);
                        region = SliceGeometry.pinch(start, (x - startX) / zoom, (y - startY) / zoom, zoom);
                        // Move the same live texture beneath a stationary frame while both fingers are down.
                        float factor = (start.right - start.left) / (region.right - region.left);
                        float left = image.left + (start.left - region.left * factor) * image.width();
                        float top = image.top + (start.top - region.top * factor) * image.height();
                        pinchPreview.set(left, top, left + factor * image.width(), top + factor * image.height());
                        scene.invalidate();
                    } else {
                        if (!moved && Math.hypot((x - startX) * image.width(), (y - startY) * image.height()) < slop) break;
                        moved = true;
                        region = SliceGeometry.drag(start, handle, startX, startY, x, y, ratio);
                    }
                    target(x, y);
                    invalidate();
                    break;
                case MotionEvent.ACTION_UP:
                    if (pinching) {
                        pinching = false;
                        scene.invalidate();
                        clearSample();
                    } else if (captured && (!moved || handle != SliceGeometry.MOVE))
                        release(x, y, !moved);
                    else postDelayed(hideSample, 800);
                    break;
                case MotionEvent.ACTION_CANCEL:
                    if (captured) region = start;
                    if (pinching) {
                        pinching = false;
                        scene.invalidate();
                    }
                    clearSample();
                    break;
                default: break;
            }
            return true;
        }

        void clearSample() {
            removeCallbacks(hideSample);
            sample = null;
            invalidate();
        }

        private void target(float x, float y) {
            focusX = (handle & SliceGeometry.LEFT) != 0 ? region.left
                    : (handle & SliceGeometry.RIGHT) != 0 ? region.right : x;
            focusY = (handle & SliceGeometry.TOP) != 0 ? region.top
                    : (handle & SliceGeometry.BOTTOM) != 0 ? region.bottom : y;
        }

        private void release(float x, float y, boolean tap) {
            clearSample();
            if (!host.valid() || layers == null || busy) return;
            if (snap && tap) {
                CropRegion layer = SliceSnap.layerAt(layers, width, height, x, y);
                if (layer != null) {
                    region = SliceGeometry.fit(layer, ratio);
                    invalidate();
                    return;
                }
            }
            target(x, y);
            int request = ++revision, edges = handle;
            CropRegion original = region;
            boolean auto = snap;
            busy = true;
            execute(() -> copy(request, original, edges, x, y, tap, auto));
        }

        private void execute(Runnable task) {
            try {
                worker.execute(task);
            } catch (RejectedExecutionException ending) {
                busy = false;
            }
        }

        private void copy(int request, CropRegion original, int edges, float x, float y, boolean tap, boolean auto) {
            if (stopped || request != revision) {
                busy = false;
                return;
            }
            StageFrameCopy.copy(source, width, height, 512, main, image -> {
                if (image == null || request != revision || stopped || !host.valid()) {
                    if (image != null) image.recycle();
                    busy = false;
                    return;
                }
                execute(() -> {
                    CropRegion snapped = original;
                    if (auto) {
                        int w = image.getWidth(), h = image.getHeight();
                        try {
                            int[] pixels = new int[w * h];
                            image.getPixels(pixels, 0, w, 0, 0, w, h);
                            snapped = new SliceSnap(pixels, w, h).release(original, edges, x, y, tap);
                        } catch (OutOfMemoryError unavailable) {
                            // Keep the manual selection when the analysis buffer is unavailable.
                        }
                    }
                    CropRegion found = snapped;
                    main.post(() -> {
                        busy = false;
                        if (request != revision || stopped || !host.valid()) {
                            image.recycle();
                            return;
                        }
                        if (auto && found != original) region = SliceGeometry.fit(found, ratio);
                        target(x, y);
                        sample = image;
                        postDelayed(hideSample, 1450);
                        invalidate();
                    });
                });
            });
        }
    }
}
