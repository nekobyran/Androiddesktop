package cn.paperfly.workbench;

import java.io.IOException;

/** Only a verified on -> off transition belongs to us. The caller serializes all operations. */
final class ThreeFingerLease {
    static final int UNAVAILABLE = 0, ENABLED = 1, ALREADY_OFF = 2, PAUSED = 3, RESTORE_PENDING = 4;
    static final int INSPECT = -1, RELEASE = 0;
    static final String MASTER = "enable_three_gesture";
    private static final String[] BINDINGS = {"three_gesture_down", "three_gesture_long_press",
            "three_gesture_horizontal_ltr", "three_gesture_horizontal_rtl", "three_gesture_up"};

    interface Reader { String read(String key); }

    interface Switch extends Reader {
        void writeMaster(String value);
    }

    interface Journal {
        boolean pending() throws IOException;
        void mark(boolean pending) throws IOException;
    }

    private final Switch settings;
    private final Journal journal;
    private boolean owned, checkJournal, clearPending;

    ThreeFingerLease(Switch settings, Journal journal) {
        this.settings = settings;
        this.journal = journal;
    }

    static boolean hasAction(Reader settings) {
        for (String key : BINDINGS) {
            String action = settings.read(key);
            if (action != null && !action.isEmpty() && !"none".equals(action) && !"0".equals(action)) return true;
        }
        return false;
    }

    int inspect() {
        try {
            String value = settings.read(MASTER);
            if ("0".equals(value)) return owned ? PAUSED : ALREADY_OFF;
            if ("1".equals(value) && hasAction(settings)) return ENABLED;
        } catch (RuntimeException denied) {
            // Private or unknown settings are never created.
        }
        return UNAVAILABLE;
    }

    int pause() {
        if ((checkJournal || clearPending) && !restore()) return RESTORE_PENDING;
        int state = inspect();
        if (state != ENABLED) return state;
        if (owned) return UNAVAILABLE; // A user turned it back on during the lease.
        try {
            journal.mark(true);
            // Until the second check succeeds we own only the file, never the switch.
            clearPending = true;
            if ("1".equals(settings.read(MASTER))) {
                clearPending = false;
                owned = true;
                settings.writeMaster("0");
                if ("0".equals(settings.read(MASTER))) return PAUSED;
            }
        } catch (IOException | RuntimeException unavailable) {
            // A failed Binder reply does not guarantee that the write failed.
        }
        return restore() ? UNAVAILABLE : RESTORE_PENDING;
    }

    boolean recover() {
        checkJournal = !owned && !clearPending;
        return restore();
    }

    boolean restore() {
        try {
            if (checkJournal) {
                owned = journal.pending();
                checkJournal = false;
            }
            if (owned) {
                String current = settings.read(MASTER);
                if (current == null) return false;
                if ("0".equals(current)) {
                    settings.writeMaster("1");
                    if (!"1".equals(settings.read(MASTER))) return false;
                }
                // A failed file cleanup must never cause a second write to the phone.
                owned = false;
                clearPending = true;
            }
            if (clearPending) {
                journal.mark(false);
                clearPending = false;
            }
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }
}
