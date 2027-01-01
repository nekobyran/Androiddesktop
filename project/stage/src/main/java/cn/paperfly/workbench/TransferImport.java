package cn.paperfly.workbench;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import cn.paperfly.workbench.model.TransferPayload;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Serial, session-owned cache. Copies, quota checks, permission release and deletion share one queue. */
final class TransferImport {
    private static final ExecutorService IO = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "workbench-transfer-cache");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    // Only accessed on IO. A dying Stage cannot purge the next Stage's cache.
    private final List<String> files = new ArrayList<>();

    TransferImport(Context context) {
        this.context = context.getApplicationContext();
    }

    static void purgePreviousProcess(Context context) {
        IO.execute(() -> TransferFileProvider.purgeCache(context));
    }

    void discard(List<String> uris) {
        if (uris.isEmpty()) return;
        IO.execute(() -> {
            for (String uri : uris) if (files.remove(uri)) TransferFileProvider.discard(context, uri);
        });
    }

    void clear() {
        IO.execute(() -> {
            for (String uri : files) TransferFileProvider.discard(context, uri);
            files.clear();
        });
    }

    /** Only re-open our own session copy. No provider IPC or image decoding in the drag path. */
    void shelfPreview(String uri, Consumer<Bitmap> ready) {
        IO.execute(() -> {
            if (!files.contains(uri)) return;
            String name = Uri.parse(uri).getLastPathSegment();
            if (name == null || !TransferFileProvider.uriForFileName(context, name).toString().equals(uri)) return;
            Bitmap preview = ShareRelayActivity.decodeThumbnail(new File(TransferFileProvider.cacheDir(context), name));
            if (preview != null) main.post(() -> ready.accept(preview));
        });
    }

    void capture(List<Uri> sources, String rawMime, String text, String sourcePackage, String windowId,
                 Runnable release, BiConsumer<TransferPayload, Bitmap> complete, Consumer<String> failed) {
        IO.execute(() -> {
            List<String> copied = new ArrayList<>();
            try {
                if (sources.size() > TransferPayload.MAX_URIS || (text != null && text.length() > TransferPayload.MAX_TEXT_LENGTH)) {
                    throw new IllegalArgumentException("内容过多，请分批传输，每次最多 9 个文件");
                }
                File previewFile = null;
                String name = null;
                String mime = null;
                for (Uri uri : sources) {
                    TransferFileProvider.StoredFile stored = TransferFileProvider.copyFromUri(context, uri, rawMime);
                    copied.add(stored.uri.toString());
                    if (name == null) name = stored.displayName;
                    mime = TransferPolicy.commonMime(mime, stored.mimeType);
                    if (previewFile == null && stored.mimeType.startsWith("image/")) previewFile = stored.file;
                }
                if (mime == null) mime = "text/plain";
                TransferPayload.Kind kind = TransferPolicy.classifyKind(copied, mime, text);
                String summary = TransferPolicy.summarize(kind, text, copied.size(), name);
                TransferPayload payload = new TransferPayload(UUID.randomUUID().toString(),
                        kind, mime, text, copied, summary, sourcePackage, windowId);
                if (payload.isEmpty()) throw new IOException();
                Bitmap preview = ShareRelayActivity.decodeThumbnail(previewFile);
                files.addAll(copied);
                main.post(() -> complete.accept(payload, preview));
            } catch (IOException | RuntimeException error) {
                for (String uri : copied) TransferFileProvider.discard(context, uri);
                String message = sources.size() > TransferPayload.MAX_URIS
                        ? "一次最多传输 9 个文件，请分批操作"
                        : text != null && text.length() > TransferPayload.MAX_TEXT_LENGTH
                        ? "文字过长，请分批操作"
                        : "未能完整读取素材，请检查授权和大小（单文件 64 MB，缓存 128 MB）";
                main.post(() -> failed.accept(message));
            } finally {
                if (release != null) release.run();
            }
        });
    }

    // Detached from the source: the IO queue recycles the original after encoding.
    private static Bitmap previewOf(Bitmap source) {
        try {
            int w = source.getWidth(), h = source.getHeight();
            float scale = 320f / Math.max(w, h);
            if (scale >= 1) return source.copy(Bitmap.Config.ARGB_8888, false);
            return Bitmap.createScaledBitmap(source, Math.max(1, Math.round(w * scale)),
                    Math.max(1, Math.round(h * scale)), true);
        } catch (RuntimeException unavailable) {
            // A failed preview must never block storing or handing off the original.
            return null;
        }
    }

    void captureBitmap(Bitmap sourceBitmap, String displayName, String sourcePackage, String windowId,
                       Consumer<Bitmap> onPreview,
                       BiConsumer<TransferPayload, Bitmap> complete, Consumer<String> failed) {
        IO.execute(() -> {
            String storedUri = null;
            try {
                Bitmap preview = previewOf(sourceBitmap);
                if (preview != null) main.post(() -> onPreview.accept(preview));
                TransferFileProvider.StoredFile stored = TransferFileProvider.storeBitmap(context, sourceBitmap, displayName);
                storedUri = stored.uri.toString();
                List<String> uris = java.util.Collections.singletonList(storedUri);
                String summary = TransferPolicy.summarize(TransferPayload.Kind.IMAGE, null, 1, stored.displayName);
                TransferPayload payload = new TransferPayload(UUID.randomUUID().toString(),
                        TransferPayload.Kind.IMAGE, stored.mimeType, null, uris, summary, sourcePackage, windowId);
                files.add(storedUri);
                main.post(() -> complete.accept(payload, preview));
            } catch (IOException | RuntimeException error) {
                if (storedUri != null) TransferFileProvider.discard(context, storedUri);
                main.post(() -> failed.accept("未能保存抓取的图片"));
            } finally {
                if (sourceBitmap != null && !sourceBitmap.isRecycled()) {
                    sourceBitmap.recycle();
                }
            }
        });
    }
}
