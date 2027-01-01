package cn.paperfly.workbench;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import cn.paperfly.workbench.model.TransferPayload;

/** Main-thread handoff. A background copy belongs only to the Stage that accepted it. */
final class TransferRelayHub {
    interface Listener {
        TransferImport cache();
        void onRelayedPayload(TransferPayload payload, Bitmap preview);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Listener listener;
    private static long generation;

    private TransferRelayHub() {}

    static void attach(Listener target) {
        generation++;
        listener = target;
    }

    static void invalidate(Listener target) {
        if (listener == target) generation++;
    }

    static void detach(Listener target) {
        if (listener == target) {
            generation++;
            listener = null;
        }
    }

    static long begin() {
        return listener == null ? 0 : ++generation;
    }

    static boolean current(long ticket) {
        return ticket != 0 && ticket == generation && listener != null;
    }

    static TransferImport cache(long ticket) {
        return current(ticket) ? listener.cache() : null;
    }

    static void publish(long ticket, TransferPayload payload, Bitmap preview) {
        if (payload == null || payload.isEmpty()) return;
        TransferImport source = cache(ticket);
        if (source == null) return;
        MAIN.post(() -> {
            if (!current(ticket)) {
                source.discard(payload.uris);
                return;
            }
            generation++;
            listener.onRelayedPayload(payload, preview);
        });
    }
}
