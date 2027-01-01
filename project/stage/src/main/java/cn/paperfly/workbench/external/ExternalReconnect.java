package cn.paperfly.workbench.external;

import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;
import java.util.List;

/** Only the original, still identifiable connection may resume without a phone tap. */
public final class ExternalReconnect {
    public static final long GRACE_MS = 5_000;
    public static final long SETTLE_MS = 350;
    private final DisplayInfo original;
    private final long deadline;

    public ExternalReconnect(DisplayInfo original, long now) {
        this.original = original;
        deadline = now + GRACE_MS;
    }

    public boolean expired(long now) {
        return now >= deadline;
    }

    /** A metrics refresh is still the same connection. A removal permanently expires its taps. */
    public static final class Connection {
        private int generation;
        public int generation() { return generation; }

        public boolean replaced(DisplayInfo previous, DisplayInfo next) {
            if (previous == null || (next != null && previous.displayId == next.displayId
                    && previous.name.equals(next.name))) return false;
            generation++;
            return true;
        }

        public DisplayInfo resolve(int ticket, DisplayInfo current) {
            return ticket == generation ? current : null;
        }
    }

    public DisplayInfo target(List<DisplayInfo> available, long now, DisplayInfo confirmed) {
        // The monitor retains its immutable snapshot until the list changes. A tap is only
        // valid for the exact candidate shown, never the next panel with the same profile.
        if (confirmed != null) {
            return available.size() == 1 && available.get(0) == confirmed ? confirmed : null;
        }
        if (expired(now)) return null;
        for (DisplayInfo info : available) {
            if (info.displayId == original.displayId && original.name.equals(info.name)) return info;
        }
        return null;
    }

    /** Allow a second transient stop without spinning when the system keeps closing a window. */
    public static final class Reopens {
        private static final long COOLDOWN_MS = 1_200;
        private int attempts;
        private long lastOpen;

        public void reset() {
            attempts = 0;
        }

        /** Negative means wait for a deliberate retry instead of opening another window. */
        public long delayMillis(long now) {
            if (now - lastOpen >= GRACE_MS) reset();
            if (attempts >= 2) return -1;
            return attempts == 0 ? 0 : Math.max(0, lastOpen + COOLDOWN_MS - now);
        }

        public void record(long now) {
            lastOpen = now;
            attempts++;
        }
    }
}
