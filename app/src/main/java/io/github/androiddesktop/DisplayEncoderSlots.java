package io.github.androiddesktop;

import java.util.Iterator;
import java.util.LinkedHashMap;

/** Each admitted display holds one slot from allocation until its encoder is released. */
final class DisplayEncoderSlots {
    private final int limit;
    private int occupied;
    private final LinkedHashMap<Lease, Runnable> idle = new LinkedHashMap<>();

    DisplayEncoderSlots(int limit) { this.limit = limit; }

    synchronized Lease tryAcquire() {
        if (occupied == limit) return null;
        occupied++;
        return new Lease();
    }

    Lease acquire() {
        while (true) {
            Runnable release;
            synchronized (this) {
                Lease available = tryAcquire();
                if (available != null) return available;
                release = takeOldestIdle();
                if (release == null) throw new IllegalStateException("live display encoder limit=" + limit);
            }
            // MediaCodec releases can block. Never take a session lock while holding the pool lock.
            release.run();
        }
    }

    boolean reclaimOneIdle() {
        Runnable release;
        synchronized (this) { release = takeOldestIdle(); }
        if (release == null) return false;
        release.run();
        return true;
    }

    private Runnable takeOldestIdle() {
        Iterator<Runnable> candidates = idle.values().iterator();
        if (!candidates.hasNext()) return null;
        Runnable release = candidates.next();
        candidates.remove();
        return release;
    }

    final class Lease implements AutoCloseable {
        private boolean closed;

        void markIdle(Runnable release) {
            synchronized (DisplayEncoderSlots.this) {
                if (!closed) idle.put(this, release);
            }
        }

        void markActive() {
            synchronized (DisplayEncoderSlots.this) { idle.remove(this); }
        }

        @Override public void close() {
            synchronized (DisplayEncoderSlots.this) {
                if (closed) return;
                closed = true;
                idle.remove(this);
                occupied--;
            }
        }
    }
}
