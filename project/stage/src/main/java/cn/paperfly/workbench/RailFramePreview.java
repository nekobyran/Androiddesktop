package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;

import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** One in-memory frame, captured before hiding a task can clear its real display buffer. */
final class RailFramePreview extends View {
    static final int MAX_BUFFER_EDGE = 512;

    static boolean stationary(long frameNs, long nowNs) {
        return frameNs > 0 && nowNs - frameNs >= 70_000_000L;
    }

    interface PixelSampler {
        int pixelAt(int x, int y);
    }

    private final Bitmap image;
    private Drawable fallbackIcon;
    private final Rect source;
    private final int contentWidth, contentHeight;
    private final RectF destination = new RectF();
    private final Rect cropRect = new Rect();
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    static boolean hasReadablePixels(int right, int bottom, PixelSampler sampler) {
        return hasPixels(right, bottom, sampler, ~0);
    }

    // A cleared virtual display can be opaque black. Prefer the app icon to a black
    // rectangle in that case, without rejecting dark UI or zero-alpha RGBX video.
    static boolean hasRibbonContent(int right, int bottom, PixelSampler sampler) {
        return hasPixels(right, bottom, sampler, 0x00ffffff);
    }

    private static boolean hasPixels(int right, int bottom, PixelSampler sampler, int mask) {
        if (right <= 0 || bottom <= 0 || sampler == null) return false;
        int cols = Math.min(5, right);
        int rows = Math.min(5, bottom);
        for (int row = 0; row < rows; row++) {
            int y = Math.min(bottom - 1, (int) (((row + 0.5f) * bottom) / rows));
            for (int col = 0; col < cols; col++) {
                int x = Math.min(right - 1, (int) (((col + 0.5f) * right) / cols));
                if ((sampler.pixelAt(x, y) & mask) != 0) return true;
            }
        }
        return false;
    }

    private OpenCanvasResizePreview canvasPreview;
    private boolean fillPane;

    // The retained preview may predate a pin or its removal. Fill the new pane until
    // the first live frame arrives without stretching it or waking the side app.
    void fillOneStepPane(boolean value) {
        if (fillPane == value) return;
        fillPane = value;
        invalidate();
    }

    // A resumed side card can have a different aspect from its old rail frame.
    // Until the resume gate releases it, do not expose a second app behind it.
    void beginOpenCanvasResize(CanvasSize target) {
        if (image == null || source.width() != image.getWidth() || source.height() != image.getHeight()) return;
        canvasPreview = new OpenCanvasResizePreview(image, contentWidth, contentHeight, target);
        canvasPreview.setCallback(this);
        invalidate();
    }

    void beginRotation() {
        if (image == null || source.width() != image.getWidth() || source.height() != image.getHeight()) return;
        canvasPreview = OpenCanvasResizePreview.forRotation(image);
        canvasPreview.setCallback(this);
        invalidate();
    }

    void beginStageSplitResize(CanvasSize target, boolean bottomAligned) {
        if (image == null || source.width() != image.getWidth() || source.height() != image.getHeight()) return;
        canvasPreview = OpenCanvasResizePreview.forStageSplit(image, contentWidth, contentHeight, target, bottomAligned);
        canvasPreview.setCallback(this);
        invalidate();
    }

    boolean hasCanvasPreview() {
        return canvasPreview != null;
    }

    void setPaneSize(float width, float height) {
        if (canvasPreview != null) canvasPreview.setPaneSize(width, height);
    }

    void endOpenCanvasResize() {
        if (canvasPreview == null) return;
        canvasPreview.setCallback(null);
        canvasPreview = null;
        invalidate();
    }

    @Override protected boolean verifyDrawable(android.graphics.drawable.Drawable who) {
        return who == canvasPreview || super.verifyDrawable(who);
    }

    static RailFramePreview bufferFrame(TextureView texture, Bitmap image, int width, int height) {
        return new RailFramePreview(texture, image, new Rect(0, 0, image.getWidth(), image.getHeight()), width, height);
    }

    // Use the same lifetime and wake gate as a real preview. No loading status or timer.
    static RailFramePreview identity(TextureView texture, Drawable icon) {
        RailFramePreview frame = new RailFramePreview(texture, null, new Rect(), 0, 0);
        frame.updateFallbackIcon(icon);
        return frame;
    }

    // Metadata can arrive after the pause. Keep the existing preview and wake gate intact.
    void updateFallbackIcon(Drawable icon) {
        if (image != null || icon == null) return;
        Drawable.ConstantState state = icon.getConstantState();
        fallbackIcon = state == null ? icon : state.newDrawable(getResources()).mutate();
        if (isAttachedToWindow()) invalidate();
    }

    ColdCardFrames.Frame retainedFrame() {
        if (image == null || image.getWidth() > MAX_BUFFER_EDGE || image.getHeight() > MAX_BUFFER_EDGE)
            return null;
        return new ColdCardFrames.Frame(image, new Rect(source));
    }

    boolean hasImage() { return image != null; }

    boolean hasTransitionBars() {
        return image != null && hasTransitionBars(source.width(), source.height(), image::getPixel);
    }

    // Sample inside the logical image, away from the outline and system insets.
    // Only a hint to postpone a capture once. Never crop the resulting image.
    static boolean hasTransitionBars(int width, int height, PixelSampler pixels) {
        if (width < 8 || height < 8) return false;
        boolean sides = true, ends = true;
        int x = width / 8, y = height / 8;
        for (int i = 1; i <= 3 && (sides || ends); i++) {
            int column = width * i / 4, row = height * i / 4;
            sides &= ((pixels.pixelAt(x, row) | pixels.pixelAt(width - 1 - x, row)) & 0xffffff) == 0;
            ends &= ((pixels.pixelAt(column, y) | pixels.pixelAt(column, height - 1 - y)) & 0xffffff) == 0;
        }
        return sides || ends;
    }

    static RailFramePreview capture(TextureView texture, int canvasWidth, int canvasHeight) {
        int width = texture.getWidth(), height = texture.getHeight();
        if (!texture.isAvailable() || width <= 0 || height <= 0) return null;

        float scale = Math.min(1f, (float) MAX_BUFFER_EDGE / Math.max(width, height));
        Bitmap image;
        try {
            image = texture.getBitmap(Math.max(1, Math.round(width * scale)),
                    Math.max(1, Math.round(height * scale)));
        } catch (IllegalStateException | OutOfMemoryError unavailable) {
            return null;
        }
        return fromBitmap(texture, image, canvasWidth, canvasHeight);
    }

    /** Called on the UI thread while TextureView still owns the checked SurfaceTexture. */
    static PreviewCopy<Surface, Bitmap> prepare(SurfaceTexture texture, int width, int height,
            Handler main, Executor worker, Consumer<Bitmap> deliver) {
        try {
            PreviewCopy<Surface, Bitmap> copy = new PreviewCopy<>() {
                @Override Bitmap allocate() {
                    float scale = Math.min(1f, (float) MAX_BUFFER_EDGE / Math.max(width, height));
                    return Bitmap.createBitmap(Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)), Bitmap.Config.ARGB_8888);
                }
                @Override void request(Surface source, Bitmap image, Consumer<Boolean> complete) {
                    PixelCopy.request(source, image, result -> complete.accept(result == PixelCopy.SUCCESS), main);
                }
                @Override void release(Surface source) { source.release(); }
                @Override void recycle(Bitmap image) { image.recycle(); }
                @Override void deliver(Bitmap image) { deliver.accept(image); }
            };
            copy.submit(worker, new Surface(texture));
            return copy;
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    /**
     * Lightweight asynchronous 16x16 GPU readback used only when a woken window produced zero
     * post-wake frame callbacks after soft grace, distinguishing a healthy static app whose
     * texture retained its image from a cleared/blank VirtualDisplay buffer.
     */
    static PreviewCopy<Surface, Bitmap> probeReadable(SurfaceTexture texture,
            Handler main, Executor worker, Consumer<Boolean> deliver) {
        if (texture == null || main == null || worker == null || deliver == null) return null;
        try {
            PreviewCopy<Surface, Bitmap> copy = new PreviewCopy<>() {
                @Override Bitmap allocate() {
                    return Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
                }
                @Override void request(Surface source, Bitmap image, Consumer<Boolean> complete) {
                    PixelCopy.request(source, image, result -> complete.accept(result == PixelCopy.SUCCESS), main);
                }
                @Override void release(Surface source) { source.release(); }
                @Override void recycle(Bitmap image) { image.recycle(); }
                @Override void deliver(Bitmap image) {
                    boolean readable = false;
                    try {
                        readable = hasReadablePixels(image.getWidth(), image.getHeight(), image::getPixel);
                    } finally {
                        image.recycle();
                    }
                    deliver.accept(readable);
                }
            };
            copy.submit(worker, new Surface(texture));
            return copy;
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            return null;
        }
    }

    static RailFramePreview fromBitmap(TextureView texture, Bitmap image, int canvasWidth, int canvasHeight) {
        if (image == null) return null;
        int width = texture.getWidth(), height = texture.getHeight();
        if (width <= 0 || height <= 0) {
            image.recycle();
            return null;
        }

        // Stable canvases use the upper-left part of a square TextureView.
        int contentWidth = Math.min(width, canvasWidth);
        int contentHeight = Math.min(height, canvasHeight);
        int right = Math.max(1, Math.round((float) image.getWidth() * contentWidth / width));
        int bottom = Math.max(1, Math.round((float) image.getHeight() * contentHeight / height));
        if (!hasReadablePixels(right, bottom, image::getPixel)) {
            // TextureView can return the unchanged transparent bitmap on a failed readback.
            image.recycle();
            return null;
        }
        // Video SurfaceView / RGBX readbacks can leave zero alpha in the video rect while
        // TextureView itself is opaque; render the captured bitmap opaquely to match.
        image.setHasAlpha(false);
        return new RailFramePreview(texture, image, new Rect(0, 0, right, bottom),
                contentWidth, contentHeight);
    }

    private RailFramePreview(TextureView texture, Bitmap image, Rect source,
            int contentWidth, int contentHeight) {
        super(texture.getContext());
        this.image = image;
        this.source = source;
        this.contentWidth = contentWidth;
        this.contentHeight = contentHeight;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    static void ribbonCrop(Rect out, int width, int height, float ratio) {
        if (!(ratio > 0f) || width <= 0 || height <= 0) {
            out.set(0, 0, Math.max(0, width), Math.max(0, height));
            return;
        }
        if (ratio > 1f) {
            int cropH = Math.max(1, Math.min(height, Math.round(height / ratio)));
            int top = (height - cropH) / 2;
            out.set(0, top, width, top + cropH);
        } else {
            int cropW = Math.max(1, Math.min(width, Math.round(width * ratio)));
            int left = (width - cropW) / 2;
            out.set(left, 0, left + cropW, height);
        }
    }

    void drawInto(Canvas canvas, Rect crop, RectF destination) {
        if (image == null || image.isRecycled() || destination == null || destination.isEmpty()) return;
        Rect src;
        if (crop != null && !crop.isEmpty()) {
            src = crop;
        } else {
            // Preserve aspect ratio within the valid logical content sub-rect (important for square buffers).
            float targetAspect = destination.width() / Math.max(1f, destination.height());
            float sourceAspect = contentWidth > 0 && contentHeight > 0
                    ? (float) contentWidth / contentHeight
                    : (float) source.width() / Math.max(1, source.height());
            ribbonCrop(cropRect, source.width(), source.height(), targetAspect / Math.max(0.01f, sourceAspect));
            cropRect.offset(source.left, source.top);
            src = cropRect;
        }
        canvas.drawBitmap(image, src, destination, imagePaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (image == null) {
            canvas.drawColor(0xff272f3b);
            if (fallbackIcon != null) {
                int x = getWidth() / 2, y = getHeight() / 2, radius = Math.min(x, y) / 4;
                fallbackIcon.copyBounds(cropRect);
                fallbackIcon.setBounds(x - radius, y - radius, x + radius, y + radius);
                fallbackIcon.draw(canvas);
                fallbackIcon.setBounds(cropRect);
            }
            return;
        }
        if (canvasPreview != null) {
            canvasPreview.setBounds(0, 0, getWidth(), getHeight());
            canvasPreview.draw(canvas);
            return;
        }
        if (fillPane) {
            destination.set(0, 0, getWidth(), getHeight());
            drawInto(canvas, null, destination);
            return;
        }
        float scale = Math.min((float) getWidth() / contentWidth, (float) getHeight() / contentHeight);
        float left = (getWidth() - contentWidth * scale) / 2f;
        float top = (getHeight() - contentHeight * scale) / 2f;
        destination.set(left, top, getWidth() - left, getHeight() - top);
        canvas.drawBitmap(image, source, destination, imagePaint);
    }
}
