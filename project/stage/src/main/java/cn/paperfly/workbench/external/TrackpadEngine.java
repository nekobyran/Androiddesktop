package cn.paperfly.workbench.external;

import cn.paperfly.workbench.model.MouseSpeed;
import cn.paperfly.workbench.model.TrackpadConfig;
import cn.paperfly.workbench.model.TrackpadConfig.SwipeDirection;

/** Touchpad recognizer. All times use the same monotonic clock as the input events. */
public final class TrackpadEngine {
    public interface Listener {
        void onCursorMoved(float x, float y, boolean dragging);
        void onPrimaryClick(float x, float y);
        void onPrimaryDragStart(float x, float y);
        void onPrimaryDragMove(float x, float y);
        void onPrimaryDragEnd(float x, float y, boolean cancel);
        void onSecondaryClick(float x, float y);
        void onScroll(float x, float y, float hScroll, float vScroll);
        default void onScrollEnd() {}
        /** Three fingers in Classic, four in the Mac and compatibility presets. */
        void onShortcutSwipe(SwipeDirection direction);
        /** Scale is relative to the initial span. Phases: begin, update, end, cancel. */
        default void onPinch(float x, float y, float scale, int phase) {}
        default void onSmartZoom(float x, float y) {}
        default void onRequestFrame() {}
        default void onRequestWakeup(long uptimeMs) { onRequestFrame(); }
    }

    // Allow a short joining interval for staggered fingers. Count decreases never fall back
    // to a simpler gesture (e.g. three-finger lift -> scroll -> click).
    private enum Gesture { IDLE, UNDECIDED, POINTER, SCROLL, PINCH, DRAG, CONSUMED }
    private enum Drag { NONE, LOCK, DOUBLE_TAP, THREE }

    private static final long TAP_MS = 230L;
    private static final long DOUBLE_TAP_MS = 260L;
    private static final long JOIN_MS = 180L;
    private static final long REGRIP_MS = 350L;
    // Android scales a wheel tick by the target device density. Use physical finger
    // travel in dp so a short stroke does not skip a whole page on a dense phone.
    private static final float SCROLL_UNIT_DP = 32f;
    private final float slop, swipeDistance, density, tapRadius;
    private final Listener listener;
    private TrackpadConfig config = TrackpadConfig.DEFAULT;

    private float displayWidth = 1920f, displayHeight = 1080f;
    private float cursorX = 960f, cursorY = 540f;
    private float padWidth, padHeight, reach = 1f;
    private int mouseSpeed = MouseSpeed.DEFAULT;
    private float sensitivity = ExternalDisplayPolicy.PointerSensitivity.STANDARD.touchpad;
    private boolean naturalScroll = true;

    private Gesture gesture = Gesture.IDLE;
    private Drag drag = Drag.NONE;
    private int fingers, peak;
    private long downTime, lastMoveTime;
    private float originX, originY, lastX, lastY;
    private float initialSpan, scale;
    private boolean doubleTap, releaseOnly, canJoinTap;
    private float downCursorX, downCursorY;
    private long lastTap = -1L, secondaryDue, dropDue;
    private float tapX, tapY;
    private final MousePointer mouse = new MousePointer();
    private final TrackpadPointer pointer;
    private final TrackpadScroll scroll;
    private boolean scrollOpen;
    private boolean horizontalMomentum = true;

    public TrackpadEngine(float touchSlopPx, float density, Listener listener) {
        this.density = Math.max(1f, density);
        this.slop = Math.max(6f, touchSlopPx);
        swipeDistance = 56f * this.density;
        tapRadius = Math.min(slop, 3f * this.density);
        this.listener = listener;
        pointer = new TrackpadPointer(this.density, slop);
        updateReach();
        scroll = new TrackpadScroll(this.density, this.density * SCROLL_UNIT_DP, 0.06f, (h, v) -> {
            scrollOpen = true;
            if (listener != null) listener.onScroll(cursorX, cursorY, h, v);
        });
    }

    public void setConfig(TrackpadConfig value) {
        if (value == null) value = TrackpadConfig.DEFAULT;
        if (config == value) return;
        cancelAll();
        config = value;
    }

    public void setPadSize(float width, float height) {
        if (padWidth == width && padHeight == height) return;
        cancelAll();
        padWidth = width;
        padHeight = height;
        updateReach();
    }

    public void setDisplaySize(float width, float height) {
        if (width <= 0f || height <= 0f) return;
        if (width != displayWidth || height != displayHeight) {
            cancelAll();
            cursorX = clamp(cursorX / displayWidth * width, 0f, width - 1f);
            cursorY = clamp(cursorY / displayHeight * height, 0f, height - 1f);
            mouse.reset();
            displayWidth = width;
            displayHeight = height;
            updateReach();
        }
        // A metrics refresh is not a pad gesture. Only real input may reveal
        // the companion cursor alongside an already attached system mouse.
    }

    private void updateReach() {
        mouse.configure(displayWidth, displayHeight, mouseSpeed);
        pointer.configure(displayWidth, displayHeight, padWidth, padHeight);
        // Keep the lower reach limit for dragging and the three-finger regrip.
        reach = padWidth > 0 && padHeight > 0
                ? clamp((float) Math.sqrt(Math.max(displayWidth / padWidth, displayHeight / padHeight)),
                        0.8f, 2.1f) : 1f;
    }

    public void setSensitivity(float value) {
        sensitivity = clamp(value, 0.5f, 2.2f);
    }

    public void setMouseSpeed(int percent) {
        mouseSpeed = MouseSpeed.normalize(percent);
        mouse.configure(displayWidth, displayHeight, mouseSpeed);
    }
    public float sensitivity() { return sensitivity; }
    public void setNaturalScroll(boolean natural) {
        if (natural != naturalScroll) stopScroll();
        naturalScroll = natural;
    }

    void setHorizontalMomentum(boolean enabled) {
        horizontalMomentum = enabled;
    }

    // Compatibility mode can hold a synthetic touch across the entire glide.
    // Close that stream just once, including when the last finger lifts late.
    void stopScroll() {
        scroll.reset();
        if (!scrollOpen) return;
        scrollOpen = false;
        if (listener != null) listener.onScrollEnd();
    }

    private void releaseScroll(long timeMs, boolean fingerRemains) {
        if (config.inertia && listener != null && scroll.release(timeMs, horizontalMomentum, fingerRemains)) {
            listener.onRequestFrame();
        } else if (!scroll.running()) {
            stopScroll();
        }
    }

    public boolean naturalScroll() { return naturalScroll; }
    public float cursorX() { return cursorX; }
    public float cursorY() { return cursorY; }
    // Only the part outside system bars and IME can deliver mouse events to the pad.
    // Map its two endpoints exactly, keeping the same cursor for the next finger tap.
    boolean positionMouse(float x, float y, int left, int top, int width, int height) {
        if (width < 2 || height < 2 || gesture != Gesture.IDLE || isDragging()) return false;
        cursorX = clamp((x - left) / (width - 1) * (displayWidth - 1), 0f, displayWidth - 1);
        cursorY = clamp((y - top) / (height - 1) * (displayHeight - 1), 0f, displayHeight - 1);
        lastTap = -1L;
        return true;
    }

    MousePointer beginMouse(int deviceId) {
        if (gesture != Gesture.IDLE || isDragging()) return null;
        mouse.start(deviceId, cursorX, cursorY);
        return mouse;
    }

    void finishMouse() {
        cursorX = mouse.x;
        cursorY = mouse.y;
        lastTap = -1L;
        secondaryDue = 0;
    }

    void resetMouse() { mouse.reset(); }

    public boolean isDragging() { return drag != Drag.NONE; }
    boolean interruptedThreeFingerDrag() {
        return config.preset == TrackpadConfig.Preset.MAC && peak == 3 && !isDragLocked()
                && (gesture == Gesture.UNDECIDED || gesture == Gesture.DRAG);
    }
    public boolean isDragLocked() { return drag == Drag.LOCK; }

    public void setDragLocked(boolean locked) {
        if (locked == isDragLocked()) return;
        if (!locked) {
            gesture = Gesture.IDLE;
            finishDrag(false);
        } else if (isDragging()) {
            dropDue = 0L;
            drag = Drag.LOCK;
            gesture = Gesture.IDLE;
        } else {
            cancelAll();
            beginDrag(Drag.LOCK);
        }
    }

    public void triggerPrimaryClick() {
        if (isDragging()) {
            gesture = Gesture.IDLE;
            finishDrag(false);
            return;
        }
        cancelAll();
        if (listener != null) listener.onPrimaryClick(cursorX, cursorY);
    }

    public void triggerSecondaryClick() {
        cancelAll();
        if (listener != null) listener.onSecondaryClick(cursorX, cursorY);
    }

    private void beginDrag(Drag kind) {
        drag = kind;
        if (listener != null) {
            listener.onPrimaryDragStart(cursorX, cursorY);
            listener.onCursorMoved(cursorX, cursorY, isDragging());
        }
    }

    private void finishDrag(boolean cancel) {
        if (!isDragging()) return;
        dropDue = 0L;
        drag = Drag.NONE;
        if (listener != null) {
            listener.onPrimaryDragEnd(cursorX, cursorY, cancel);
            listener.onCursorMoved(cursorX, cursorY, false);
        }
    }

    public void onDown(float x, float y, int count, long timeMs) {
        if (gesture != Gesture.IDLE) cancelAll();
        boolean braking = scroll.running();
        stopScroll();
        expirePending(timeMs);
        gesture = Gesture.UNDECIDED;
        fingers = peak = Math.max(1, count);
        downTime = timeMs;
        downCursorX = cursorX;
        downCursorY = cursorY;
        canJoinTap = fingers == 1 && !isDragging();
        resetOrigin(x, y, timeMs, 0f);
        scale = 1f;
        // A touch to stop momentum must not also activate the link under the cursor.
        releaseOnly = braking || dropDue != 0L;
        doubleTap = !isDragging() && fingers == 1 && lastTap >= 0L
                && timeMs - lastTap <= DOUBLE_TAP_MS && nearby(x, y);
        lastTap = -1L;
        if (doubleTap && listener != null) listener.onRequestWakeup(timeMs + TAP_MS);
        if (fingers >= 3) acceptChord();
    }

    private boolean nearby(float x, float y) {
        return Math.hypot(x - tapX, y - tapY) <= 48f * density;
    }

    private void resetOrigin(float x, float y, long timeMs, float span) {
        originX = lastX = x;
        originY = lastY = y;
        lastMoveTime = timeMs;
        initialSpan = span;
        pointer.reset();
    }

    public void onPointerCountChanged(float x, float y, int count, long timeMs) {
        onPointerCountChanged(x, y, count, timeMs, 0f);
    }

    public void onPointerCountChanged(float x, float y, int count, long timeMs, float span) {
        if (gesture == Gesture.IDLE) return;
        doubleTap = false;
        fingers = count;
        if (count < peak) {
            if (gesture == Gesture.SCROLL && count == 1) releaseScroll(timeMs, true);
            if (gesture == Gesture.PINCH) {
                gesture = Gesture.CONSUMED;
                if (listener != null) listener.onPinch(cursorX, cursorY, scale, 2);
            }
            return;
        }
        // A fine pointer preview must not consume a staggered two-finger tap. Keep
        // releaseOnly intact: touching down to brake a glide still suppresses clicks.
        if (canJoinTap && gesture == Gesture.POINTER && count == 2 && timeMs - downTime <= JOIN_MS) {
            gesture = Gesture.UNDECIDED;
        } else if (config.preset == TrackpadConfig.Preset.MAC && count > peak && count <= 3
                && (gesture == Gesture.POINTER || gesture == Gesture.SCROLL)
                && !isDragging() && timeMs - downTime <= JOIN_MS
                && Math.hypot(lastX - originX, lastY - originY) <= slop * 3f) {
            gesture = Gesture.UNDECIDED;
            releaseOnly = true;
        }
        canJoinTap = false;
        resetOrigin(x, y, timeMs, span);
        stopScroll();
        if (count == peak) {
            // A single finger can leave and rejoin a three-finger drag without moving the pointer.
            if (drag != Drag.THREE) consumeGesture();
            return;
        }
        peak = count;
        if (gesture != Gesture.UNDECIDED || isDragLocked()) {
            consumeGesture();
            return;
        }
        if (count >= 3) {
            if (dropDue != 0L && timeMs >= dropDue) finishDrag(false);
            acceptChord();
        }
    }

    private void acceptChord() {
        secondaryDue = 0L;
        if (isDragLocked() || peak > shortcutFingers() || (drag == Drag.THREE && peak != 3)) {
            consumeGesture();
        } else if (drag == Drag.THREE && peak == 3) {
            dropDue = 0L;
            gesture = Gesture.DRAG;
        }
    }

    private int shortcutFingers() { return config.preset == TrackpadConfig.Preset.CLASSIC ? 3 : 4; }

    private void consumeGesture() {
        boolean cancelPinch = gesture == Gesture.PINCH;
        gesture = Gesture.CONSUMED;
        if (cancelPinch && listener != null) listener.onPinch(cursorX, cursorY, scale, 3);
        if (!isDragLocked()) finishDrag(true);
    }

    public void onMove(float x, float y, int count, long timeMs) {
        onMove(x, y, count, timeMs, 0f);
    }

    public void onMove(float x, float y, int count, long timeMs, float span) {
        if (gesture == Gesture.IDLE || gesture == Gesture.CONSUMED) return;
        if (fingers != count) onPointerCountChanged(x, y, count, timeMs, span);
        if (count != peak || gesture == Gesture.CONSUMED) return;
        float dx = x - lastX, dy = y - lastY;
        long dt = timeMs - lastMoveTime;
        if (canJoinTap) {
            float fromX = x - originX, fromY = y - originY;
            if (timeMs - downTime > JOIN_MS || fromX * fromX + fromY * fromY > tapRadius * tapRadius) {
                canJoinTap = false; // Moving back into the radius cannot re-arm a tap.
                if (gesture == Gesture.POINTER && secondaryDue != 0L) emitSecondary();
            }
        }
        if (gesture == Gesture.UNDECIDED) {
            float distance = (float) Math.hypot(dx, dy);
            if (count == shortcutFingers()) {
                if (distance >= swipeDistance && !isDragLocked()) {
                    gesture = Gesture.CONSUMED;
                    SwipeDirection direction = Math.abs(dx) >= Math.abs(dy)
                            ? (dx > 0f ? SwipeDirection.RIGHT : SwipeDirection.LEFT)
                            : (dy > 0f ? SwipeDirection.DOWN : SwipeDirection.UP);
                    if (listener != null) listener.onShortcutSwipe(direction);
                }
                return;
            }
            if (count == 3 && config.preset != TrackpadConfig.Preset.MAC) return;
            if (count == 2 && initialSpan <= 0f) initialSpan = span;
            float spread = count == 2 && initialSpan > 0 && span > 0 ? Math.abs(span - initialSpan) : 0f;
            boolean pinch = spread > slop * 1.5f && spread > distance * 1.25f;
            if (count == 1 && !doubleTap && !isDragging()) {
                if (!pointer.starts(dx, dy, distance, dt)) return;
            } else if (count == 1 && !doubleTap) {
                // The explicit hold button keeps its original drag threshold.
                if (distance <= tapRadius) return;
                float fraction = (distance - tapRadius) / distance;
                dx *= fraction;
                dy *= fraction;
            } else if (!pinch && distance <= slop) {
                return;
            }
            if (pinch && !config.pinch) {
                consumeGesture();
                return;
            }
            if (dropDue != 0L) finishDrag(false);
            // Keep the first right click pending while a second two-finger tap can join.
            if (secondaryDue != 0L && !canJoinTap) emitSecondary();
            if (count == 3 || doubleTap) {
                gesture = Gesture.DRAG;
                beginDrag(count == 3 ? Drag.THREE : Drag.DOUBLE_TAP);
            } else if (count == 2 && pinch) {
                gesture = Gesture.PINCH;
                if (listener != null) listener.onPinch(cursorX, cursorY, 1f, 0);
            } else if (count == 2) {
                gesture = Gesture.SCROLL;
            } else {
                gesture = Gesture.POINTER;
            }
        }
        lastX = x;
        lastY = y;
        lastMoveTime = timeMs;
        if (gesture == Gesture.PINCH) {
            if (span > 0f && listener != null) {
                scale = clamp(span / initialSpan, 0.15f, 6f);
                listener.onPinch(cursorX, cursorY, scale, 1);
            }
        } else if (gesture == Gesture.SCROLL) {
            float sign = naturalScroll ? 1f : -1f;
            scroll.move(dx * sign, dy * sign, Math.max(4L, dt), timeMs);
        } else if (gesture == Gesture.POINTER || gesture == Gesture.DRAG) {
            moveCursor(dx, dy, dt);
        }
    }

    private void moveCursor(float dx, float dy, long dt) {
        float gain;
        if (isDragging()) {
            float speed = (float) Math.hypot(dx, dy) * 2f / (Math.max(4L, dt) * density);
            float boost = 1f + (reach - 1f) * Math.min(1f, speed / 1.6f);
            gain = sensitivity * Math.min(1.95f, dragAcceleration(speed) * 0.92f * boost);
        } else {
            gain = sensitivity * pointer.gain(dx, dy, dt);
        }
        float nextX = clamp(cursorX + dx * gain, 0f, displayWidth - 1f);
        float nextY = clamp(cursorY + dy * gain, 0f, displayHeight - 1f);
        if (nextX == cursorX && nextY == cursorY) return;
        cursorX = nextX;
        cursorY = nextY;
        if (listener != null) {
            if (isDragging()) listener.onPrimaryDragMove(cursorX, cursorY);
            listener.onCursorMoved(cursorX, cursorY, isDragging());
        }
    }

    public void onUp(long timeMs) {
        Gesture completed = gesture;
        if (completed == Gesture.IDLE) return;
        gesture = Gesture.IDLE;
        boolean tap = completed == Gesture.UNDECIDED && timeMs - downTime <= TAP_MS;
        if (!tap && secondaryDue != 0L) emitSecondary();
        if (drag == Drag.THREE) {
            if (releaseOnly && peak == 1) {
                finishDrag(false);
            } else if (dropDue == 0L) {
                dropDue = timeMs + REGRIP_MS;
                if (listener != null) listener.onRequestWakeup(dropDue);
            }
        } else if (drag == Drag.DOUBLE_TAP || (isDragLocked() && tap && peak == 1)) {
            finishDrag(false);
        } else if (completed == Gesture.PINCH && listener != null) {
            listener.onPinch(cursorX, cursorY, scale, 2);
        } else if (completed == Gesture.SCROLL) {
            releaseScroll(timeMs, false);
        } else if (tap && !releaseOnly && !isDragging()) {
            handleTap(timeMs);
        }
    }

    private void handleTap(long timeMs) {
        // Only a confirmed tap returns to the original hit target. A joined scroll,
        // pinch or drag keeps the live pointer position without a jump.
        if (peak == 2 && (cursorX != downCursorX || cursorY != downCursorY)) {
            cursorX = downCursorX;
            cursorY = downCursorY;
            if (listener != null) listener.onCursorMoved(cursorX, cursorY, false);
        }
        if (peak == 2 && secondaryDue != 0L && nearby(originX, originY)) {
            secondaryDue = 0L;
            if (listener != null) listener.onSmartZoom(cursorX, cursorY);
            return;
        }
        if (secondaryDue != 0L) emitSecondary();
        tapX = originX;
        tapY = originY;
        if (peak == 1) {
            if (!doubleTap) lastTap = timeMs;
            if (listener != null) listener.onPrimaryClick(cursorX, cursorY);
        } else if (peak == 2) {
            if (config.smartZoom) {
                secondaryDue = timeMs + DOUBLE_TAP_MS;
                if (listener != null) listener.onRequestWakeup(secondaryDue);
            } else if (listener != null) listener.onSecondaryClick(cursorX, cursorY);
        }
    }

    private void emitSecondary() {
        secondaryDue = 0L;
        if (listener == null) return;
        listener.onSecondaryClick(downCursorX, downCursorY);
        // The click pulse moves the overlay to the hit target. A separate single-finger
        // correction may already have moved on while the right click was pending.
        if (cursorX != downCursorX || cursorY != downCursorY) {
            listener.onCursorMoved(cursorX, cursorY, isDragging());
        }
    }

    /** A single wake-up for a pending click/drop or one animation frame during momentum only. */
    public void onFrame(long timeMs) {
        expirePending(timeMs);
        if (!scroll.running()) return;
        if (scroll.advance(timeMs) && listener != null) listener.onRequestFrame();
        else stopScroll();
    }

    private void expirePending(long timeMs) {
        if (dropDue != 0L) {
            if (timeMs >= dropDue) finishDrag(false);
            else if (listener != null) listener.onRequestWakeup(dropDue);
        } else if (secondaryDue != 0L) {
            if (timeMs < secondaryDue) {
                if (listener != null) listener.onRequestWakeup(secondaryDue);
            } else if (gesture == Gesture.IDLE) emitSecondary();
        } else if (gesture == Gesture.UNDECIDED && doubleTap) {
            if (timeMs - downTime >= TAP_MS) {
                gesture = Gesture.DRAG;
                beginDrag(Drag.DOUBLE_TAP);
            } else if (listener != null) listener.onRequestWakeup(downTime + TAP_MS);
        }
    }

    public void onCancel() { cancelAll(); }

    public void cancelAll() {
        boolean pinch = gesture == Gesture.PINCH;
        gesture = Gesture.IDLE;
        lastTap = -1L;
        secondaryDue = dropDue = 0L;
        stopScroll();
        if (pinch && listener != null) listener.onPinch(cursorX, cursorY, scale, 3);
        finishDrag(true);
    }

    private static float dragAcceleration(float speedPxPerMs) {
        if (speedPxPerMs <= 0.25f) return 0.72f;
        if (speedPxPerMs <= 0.9f) return 0.72f + (speedPxPerMs - 0.25f) * 0.95f;
        return Math.min(2.85f, 1.34f + (speedPxPerMs - 0.9f) * 0.85f);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
