package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Keeps a bounded copy of the previous app frame in proportion during a change of aspect. */
final class OpenCanvasResizePreview extends Drawable {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Bitmap image;
    private final Rect background;
    private final RectF destination = new RectF();
    private final boolean keepHeight;
    private final boolean cover;
    private final boolean bottomAligned;
    private boolean centerInside;
    private final float imageAspect;
    private float aspect;

    // Leave the ordinary 280ms gate untouched for fast commits. After a late
    // first frame allow one transition to finish, within the host's existing timeout.
    static long pairRevealTime(long scheduled, long firstFrame) {
        return Math.max(scheduled, firstFrame + 180_000_000L);
    }

    static boolean keepsHeight(int oldWidth, int oldHeight, CanvasSize target) {
        return Math.abs((float) target.width / oldWidth - 1f)
                >= Math.abs((float) target.height / oldHeight - 1f);
    }

    // Split panes on narrow displays can scale density and pixel height together to satisfy
    // the minimum-width floor. Compare aspect ratios so expanding horizontally still keeps
    // full height while expanding vertically keeps full width.
    static boolean keepsHeightForAspect(int oldWidth, int oldHeight, CanvasSize target) {
        if (oldWidth <= 0 || oldHeight <= 0 || target == null || target.width <= 0 || target.height <= 0) {
            return true;
        }
        return (long) target.width * oldHeight >= (long) oldWidth * target.height;
    }

    static float changingAxisScale(boolean keepHeight, float imageAspect, float paneAspect) {
        return keepHeight ? imageAspect / paneAspect : paneAspect / imageAspect;
    }

    static OpenCanvasResizePreview forRotation(Bitmap image) {
        OpenCanvasResizePreview preview = new OpenCanvasResizePreview(image, false, false, false);
        preview.centerInside = true;
        return preview;
    }

    static OpenCanvasResizePreview forStageSplit(
            Bitmap image, int oldWidth, int oldHeight, CanvasSize target, boolean bottomAligned) {
        // A narrowing pane must shrink the old app bar with its width. Cover-cropping
        // would show only its enlarged middle until the new layout replaces it.
        return new OpenCanvasResizePreview(image, keepsHeightForAspect(oldWidth, oldHeight, target), false, bottomAligned);
    }

    OpenCanvasResizePreview(Bitmap image, int oldWidth, int oldHeight, CanvasSize target) {
        this(image, oldWidth, oldHeight, target, false);
    }

    OpenCanvasResizePreview(Bitmap image, int oldWidth, int oldHeight, CanvasSize target, boolean cover) {
        this(image, keepsHeight(oldWidth, oldHeight, target), cover, false);
    }

    private OpenCanvasResizePreview(Bitmap image, boolean keepHeight, boolean cover, boolean bottomAligned) {
        this.bottomAligned = bottomAligned;
        this.cover = cover;
        this.image = image;
        // Keep the less changed axis stable. Use one pixel near the lower margin as a
        // backdrop without reading pixels on the UI thread or extending a cut-off glyph.
        this.keepHeight = keepHeight;
        int x = image.getWidth() / 32, y = image.getHeight() - 1;
        background = new Rect(x, y, x + 1, y + 1);
        imageAspect = (float) image.getWidth() / image.getHeight();
        aspect = imageAspect;
    }

    void setPaneSize(float width, float height) {
        if (width <= 0f || height <= 0f || aspect == width / height) return;
        aspect = width / height;
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;
        // ImageView fills the app buffer. Counteract its parent's animated X/Y scales
        // and keep the app bar pinned to the top during vertical expansion and restore.
        boolean matchHeight = centerInside ? imageAspect < aspect : cover ? imageAspect > aspect : keepHeight;
        float factor = changingAxisScale(matchHeight, imageAspect, aspect);
        float width = matchHeight ? bounds.width() * factor : bounds.width();
        float height = matchHeight ? bounds.height() : bounds.height() * factor;
        float left = bounds.exactCenterX() - width * .5f;
        float top = centerInside ? bounds.exactCenterY() - height * .5f
                : bottomAligned ? bounds.bottom - height : bounds.top;
        destination.set(left, top, left + width, top + height);
        if (centerInside) {
            canvas.drawColor(0xff27303d);
        } else if (width < bounds.width() || height < bounds.height()) {
            canvas.drawBitmap(image, background, bounds, paint);
        }
        canvas.drawBitmap(image, null, destination, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
