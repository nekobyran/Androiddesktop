package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import android.view.PixelCopy;
import android.view.Surface;
import java.util.function.Consumer;

/** Submit from a worker. A single bounded read of the logical content, including square buffers. */
final class StageFrameCopy {
    private StageFrameCopy() {}

    static void copy(SurfaceTexture source, int width, int height, int maxEdge,
                     Handler main, Consumer<Bitmap> result) {
        copyRect(source, new Rect(0, 0, width, height), maxEdge, main, result);
    }

    static void copyRect(SurfaceTexture source, Rect srcRect, int maxEdge,
                         Handler main, Consumer<Bitmap> result) {
        if (source == null || srcRect == null || srcRect.width() <= 0 || srcRect.height() <= 0) {
            main.post(() -> result.accept(null));
            return;
        }
        Surface surface = null;
        try {
            int rw = srcRect.width();
            int rh = srcRect.height();
            float scale = maxEdge > 0 ? Math.min(1f, (float) maxEdge / Math.max(rw, rh)) : 1f;
            Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(rw * scale)),
                    Math.max(1, Math.round(rh * scale)), Bitmap.Config.ARGB_8888);
            surface = new Surface(source);
            Surface owned = surface;
            PixelCopy.request(surface, new Rect(srcRect), bitmap, status -> {
                owned.release();
                if (status == PixelCopy.SUCCESS) {
                    bitmap.setHasAlpha(false);
                    result.accept(bitmap);
                } else {
                    bitmap.recycle();
                    result.accept(null);
                }
            }, main);
        } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
            if (surface != null) surface.release();
            main.post(() -> result.accept(null));
        }
    }
}
