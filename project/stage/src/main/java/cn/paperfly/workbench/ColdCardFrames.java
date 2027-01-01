package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.os.Handler;
import cn.paperfly.workbench.model.AppTarget;
import java.util.LinkedHashMap;
import java.util.concurrent.Executor;

/** Process-local only. All map access is on the main thread, including PixelCopy completion. */
final class ColdCardFrames {
    static final int LIMIT = 8;
    record Key(String workspace, String card, AppTarget member) {}
    record Frame(Bitmap bitmap, Rect source) {}

    static final class Cache {
        private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>();
        static final class Entry { Frame frame; }

        Entry reserve(Key key) {
            entries.remove(key);
            if (entries.size() >= LIMIT) entries.remove(entries.keySet().iterator().next());
            Entry entry = new Entry();
            entries.put(key, entry);
            return entry;
        }
        void forget(Key key) { entries.remove(key); }
        void forgetPackage(int userId, String packageName) {
            entries.keySet().removeIf(key -> key.member().userId == userId
                    && key.member().packageName.equals(packageName));
        }
        Frame read(Key key) {
            Entry entry = entries.get(key);
            return entry == null ? null : entry.frame;
        }
    }

    static final Cache cache = new Cache();

    static void capture(Key key, Frame retained, SurfaceTexture surface, int width, int height,
                        SecureWindowPolicy.Tracker protection, Executor worker, Handler main) {
        long ticket = protection.previewTicket();
        Cache.Entry entry = cache.reserve(key);
        if (ticket < 0) return;
        // Replacing or evicting an entry detaches any outstanding callback from the cache.
        if (retained != null) {
            entry.frame = retained;
        } else if (surface != null) {
            worker.execute(() -> {
                if (!protection.permitsPreview(ticket)) return;
                StageFrameCopy.copy(surface, width, height, RailFramePreview.MAX_BUFFER_EDGE, main, image -> {
                    if (image == null) return;
                    if (protection.permitsPreview(ticket)
                            && RailFramePreview.hasRibbonContent(image.getWidth(), image.getHeight(), image::getPixel)) {
                        entry.frame = new Frame(image, new Rect(0, 0, image.getWidth(), image.getHeight()));
                    } else image.recycle();
                });
            });
        }
    }
}
