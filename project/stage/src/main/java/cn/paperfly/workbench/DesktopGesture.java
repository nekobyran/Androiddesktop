package cn.paperfly.workbench;

import cn.paperfly.workbench.model.DesktopGestures;

/** Linux MT protocols A and B. Coordinates live only for this foreground interval. All distances are dp. */
final class DesktopGesture {
    private static final int JOIN_MS = 170;
    private final DesktopGestures enabled;
    private final int rotation;
    private final float width, height, maxX, maxY;
    private final Finger[] fingers;
    private final boolean typeA, inApp;
    private int contactId = -1, contactX = -1, contactY = -1, seen;
    private boolean hasContactData;
    // Type B may omit the initial slot. Reject colliding contacts until lift instead
    // of guessing another slot or issuing an extra device query for each desktop visit.
    private int slot, count, active;
    private long down;
    private boolean rejected, corner, three, cornerOnly;
    private float centerX, centerY, initialSpread;

    private static final class Finger {
        boolean started;
        // Drivers may omit unchanged axis values on a subsequent contact in this slot.
        int rawX = -1, rawY = -1;
        float x, y, startX, startY;
    }

    DesktopGesture(DesktopGestures enabled, DesktopTouchPanel panel, int rotation, float width, float height) {
        this(enabled, panel, rotation, width, height, false);
    }

    DesktopGesture(DesktopGestures enabled, DesktopTouchPanel panel, int rotation,
                   float width, float height, boolean inApp) {
        this.inApp = inApp;
        this.enabled = enabled;
        this.rotation = rotation;
        this.width = width;
        this.height = height;
        typeA = panel.typeA;
        maxX = panel.maxX;
        maxY = panel.maxY;
        fingers = new Finger[panel.slots];
        for (int i = 0; i < fingers.length; i++) fingers[i] = new Finger();
    }

    private void reject() {
        rejected = true;
    }

    // Protocol A reports the whole contact set each frame, in arbitrary order.
    // SYN_MT_REPORT terminates a contact. Absence at SYN_REPORT means lift.
    boolean event(int type, int code, int value, long now) {
        if (!typeA) {
            if (type == 3) axis(code, value, now);
            return type == 0 && code == 0 && frame(now);
        }
        if (type == 3) {
            if (code == 0x39) contactId = value;
            else if (code == 0x35) contactX = value;
            else if (code == 0x36) contactY = value;
            else return false;
            hasContactData = true;
        } else if (type == 0 && (code == 2 || code == 0)) {
            if (hasContactData) {
                if (contactId < 0 || contactId >= fingers.length || contactX < 0 || contactY < 0
                        || (seen & (1 << contactId)) != 0) {
                    reject();
                } else {
                    seen |= 1 << contactId;
                    slot = contactId;
                    if ((active & (1 << slot)) == 0) axis(0x39, contactId, now);
                    fingers[slot].rawX = contactX;
                    fingers[slot].rawY = contactY;
                }
                contactId = contactX = contactY = -1;
                hasContactData = false;
            }
            if (code == 0) {
                for (int lifted = active & ~seen; lifted != 0; lifted &= lifted - 1) {
                    slot = Integer.numberOfTrailingZeros(lifted);
                    axis(0x39, -1, now);
                }
                seen = 0;
                return frame(now);
            }
        }
        return false;
    }

    void axis(int code, int value, long now) {
        if (code == 0x2f) {
            slot = value;
            if (slot < 0 || slot >= fingers.length) reject();
            return;
        }
        if (slot < 0 || slot >= fingers.length) return;
        Finger f = fingers[slot];
        if (code == 0x39) {
            int bit = 1 << slot;
            if (value < 0) {
                if ((active & bit) != 0) count--;
                active &= ~bit;
                reject();
            } else {
                if ((active & bit) != 0) { reject(); return; }
                active |= bit;
                f.started = false;
                if (++count == 1) {
                    down = now;
                    three = enabled.three;
                    corner = enabled.corner;
                    cornerOnly = false;
                    initialSpread = 0;
                } else {
                    corner = false;
                    if (cornerOnly || now - down > JOIN_MS || count > (enabled.pinch ? 4 : enabled.three ? 3 : 1)) reject();
                }
            }
        } else if (code == 0x35) f.rawX = value;
        else if (code == 0x36) f.rawY = value;
    }

    boolean frame(long now) {
        if (count == 0) { rejected = false; return false; }
        if (rejected) return false;
        long age = now - down;
        if (age > 1000 || (age > JOIN_MS && !corner && count < (three ? 3 : 4))) {
            reject();
            return false;
        }
        boolean up = count == 3 && three;
        for (int bits = active; bits != 0; bits &= bits - 1) {
            Finger f = fingers[Integer.numberOfTrailingZeros(bits)];
            if (f.rawX < 0 || f.rawY < 0) return false;
            float u = f.rawX / maxX, v = f.rawY / maxY;
            if (u > 1 || v > 1) { reject(); return false; }
            f.x = width * (rotation == 1 ? v : rotation == 2 ? 1-u : rotation == 3 ? 1-v : u);
            f.y = height * (rotation == 1 ? 1-u : rotation == 2 ? 1-v : rotation == 3 ? u : v);
            if (!f.started) {
                f.started = true;
                f.startX = f.x;
                f.startY = f.y;
                if (corner) {
                    // A start outside the corner may still be the first contact of a pinch.
                    corner = inApp
                            ? f.x >= width - 72 && f.x <= width - 12 && f.y >= height - 72 && f.y <= height - 24
                            : f.x >= width - 96 && f.y >= height - 96;
                }
                if (inApp && !corner && !enabled.pinch) { reject(); return false; }
                if (f.y < 36 || f.y > height - 40) {
                    if (!corner) { reject(); return false; }
                    // A bottom-edge start can only be a corner gesture, never a multi-finger swipe.
                    cornerOnly = true;
                }
            }
            float dx = f.x - f.startX, dy = f.y - f.startY;
            if (corner && fromCorner(f, -dx, -dy)) { reject(); return true; }
            // A fourth contact may still join a failed swipe and start a pinch.
            if (three && (dy > 16 || Math.abs(dx) > 52)) three = false;
            if (up && (dy > -72 || Math.abs(dx) > -dy * .55f)) up = false;
        }
        if ((up && three) || (count == 4 && enabled.pinch && pinched())) {
            reject();
            return true;
        }
        return false;
    }

    private boolean fromCorner(Finger f, float left, float up) {
        // Ignore horizontal page turns, straight system navigation swipes and tiny drags.
        if (left < -12 || up < -12 || (left > 52 && up < 10) || (up > 52 && left < 10)) {
            corner = false;
            return false;
        }
        if (left < 32 || up < 32 || left*left + up*up < 96*96) return false;
        float cx = f.startX - width * .5f, cy = f.startY - height * .5f;
        return Math.abs(left * cy - up * cx) <= .65f * (left * cx + up * cy);
    }

    private static float squared(float x, float y) { return x*x + y*y; }

    private boolean pinched() {
        if (initialSpread == 0) {
            centerX = centerY = 0;
            for (int bits = active; bits != 0; bits &= bits - 1) {
                Finger f = fingers[Integer.numberOfTrailingZeros(bits)];
                centerX += f.startX * .25f;
                centerY += f.startY * .25f;
            }
            for (int bits = active; bits != 0; bits &= bits - 1) {
                Finger f = fingers[Integer.numberOfTrailingZeros(bits)];
                initialSpread += squared(f.startX - centerX, f.startY - centerY);
            }
            if (initialSpread < 4 * 40 * 40) { reject(); return false; }
        }
        // Measure around the original centroid. Translation or rotation alone cannot shrink it.
        float spread = 0;
        int inward = 0;
        for (int bits = active; bits != 0; bits &= bits - 1) {
            Finger f = fingers[Integer.numberOfTrailingZeros(bits)];
            float radius2 = squared(f.x - centerX, f.y - centerY);
            spread += radius2;
            if (radius2 < .81f * squared(f.startX - centerX, f.startY - centerY)
                    && squared(f.x - f.startX, f.y - f.startY) >= 8 * 8) inward++;
        }
        return inward >= 3 && spread <= .49f * initialSpread;
    }
}
