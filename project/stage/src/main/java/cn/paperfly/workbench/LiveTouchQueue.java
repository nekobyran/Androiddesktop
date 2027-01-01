package cn.paperfly.workbench;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Pure-Java FIFO input dispatch queue that preserves strict ordering for focus, keys, and touch
 * transitions while bounding queued ACTION_MOVE backlog per display under unbuffered high-rate input.
 */
final class LiveTouchQueue {
    static final int DEFAULT_MAX_QUEUED_MOVES = 2;
    static final int STYLUS_MAX_QUEUED_MOVES = 8;
    static final int HOVER_MAX_QUEUED_MOVES = 1;
    static final int MAX_TOTAL_COALESCABLE_PER_DISPLAY = STYLUS_MAX_QUEUED_MOVES + HOVER_MAX_QUEUED_MOVES;
    static final int COALESCE_NONE = 0;
    static final int COALESCE_MOVE = 1;
    static final int COALESCE_STYLUS_MOVE = 2;
    static final int COALESCE_HOVER_MOVE = 3;
    static final int KIND_RUNNABLE = 0;
    static final int KIND_TOUCH = 1;
    static final int KIND_KEY = 2;
    static final int KIND_FOCUS = 3;
    static final int KIND_LINKED_TOUCH = 4;

    // Keep the ordinary touch item unchanged. Only linked gestures need the extra data.
    static final class LinkedTouch extends Item {
        final int peerDisplayId;
        final int touchSlop;
        final boolean scroll, tapCandidate;

        LinkedTouch(int displayId, int peerDisplayId, int touchSlop,
                boolean move, int pointerCount, Object event, Object token) {
            this(displayId, peerDisplayId, touchSlop, true, false, move, pointerCount, event, token);
        }

        LinkedTouch(int displayId, int peerDisplayId, int touchSlop, boolean scroll, boolean tapCandidate,
                boolean move, int pointerCount, Object event, Object token) {
            super(KIND_LINKED_TOUCH, displayId, move, move ? COALESCE_MOVE : COALESCE_NONE,
                    0, pointerCount, event, token);
            this.peerDisplayId = peerDisplayId;
            this.touchSlop = touchSlop;
            this.scroll = scroll;
            this.tapCandidate = tapCandidate;
        }
    }

    // Android posts a passive hover immediately after releasing a mouse. Keep it
    // ordered behind UP, without treating it as the start of another interaction.
    static final class HoverEnter extends Item {
        final int device;
        final long downTime;

        HoverEnter(int displayId, int device, long downTime, Object event, Object token) {
            super(KIND_TOUCH, displayId, false, COALESCE_NONE, 0, 1, event, token);
            this.device = device;
            this.downTime = downTime;
        }
    }

    static class Item {
        final int kind;
        final int displayId;
        final boolean coalescableMove;
        final int coalesceGroup;
        final int maxQueued;
        final int pointerCount;
        final Runnable run;
        final Runnable onDrop;
        final Object payload;
        final Object token;
        private volatile boolean superseded;

        boolean superseded() { return superseded; }

        private boolean singleMove() {
            return kind == KIND_TOUCH && coalesceGroup == COALESCE_MOVE && pointerCount == 1;
        }

        private boolean continuesMove(Item next) {
            return next.singleMove() && next.displayId == displayId && next.token == token;
        }

        Item(int displayId, boolean coalescableMove, int pointerCount, Runnable run, Runnable onDrop) {
            this.kind = KIND_RUNNABLE;
            this.displayId = displayId;
            this.coalescableMove = coalescableMove;
            this.coalesceGroup = coalescableMove ? COALESCE_MOVE : COALESCE_NONE;
            this.maxQueued = 0;
            this.pointerCount = pointerCount;
            this.run = run;
            this.onDrop = onDrop;
            this.payload = null;
            this.token = null;
        }

        private Item(int kind, int displayId, boolean coalescableMove, int coalesceGroup, int maxQueued,
                int pointerCount, Object payload, Object token) {
            this.kind = kind;
            this.displayId = displayId;
            this.coalescableMove = coalescableMove;
            this.coalesceGroup = coalesceGroup;
            this.maxQueued = maxQueued;
            this.pointerCount = pointerCount;
            this.run = null;
            this.onDrop = null;
            this.payload = payload;
            this.token = token;
        }

        static Item touch(int displayId, boolean coalescableMove, int pointerCount, Object event, Object token) {
            return touch(displayId, coalescableMove ? COALESCE_MOVE : COALESCE_NONE, 0, pointerCount, event, token);
        }

        static Item touch(int displayId, int coalesceGroup, int maxQueued, int pointerCount, Object event, Object token) {
            return new Item(KIND_TOUCH, displayId, coalesceGroup != COALESCE_NONE, coalesceGroup,
                    Math.max(0, maxQueued), pointerCount, event, token);
        }

        static Item key(int displayId, Object event, Object token) {
            return new Item(KIND_KEY, displayId, false, COALESCE_NONE, 0, 0, event, token);
        }

        static Item focus(int displayId, Object token) {
            return new Item(KIND_FOCUS, displayId, false, COALESCE_NONE, 0, 0, null, token);
        }
    }

    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private final int maxQueuedMoves;
    // The single consumer may be waiting for a window operation after take(). It owns and
    // recycles that event. Producers may only mark it stale, never touch its payload.
    private Item pendingMove;

    LiveTouchQueue() {
        this(DEFAULT_MAX_QUEUED_MOVES);
    }

    LiveTouchQueue(int maxQueuedMoves) {
        this.maxQueuedMoves = Math.max(1, maxQueuedMoves);
    }

    Item enqueue(Item item) {
        if (item == null || (item.kind == KIND_RUNNABLE && item.run == null)) return null;
        Item dropped = null;
        synchronized (this) {
            if (pendingMove != null && !pendingMove.continuesMove(item)) pendingMove = null;
            if (item.coalescableMove && !queue.isEmpty()) {
                int limit = item.maxQueued > 0 ? item.maxQueued : maxQueuedMoves;
                int totalLimit = Math.max(MAX_TOTAL_COALESCABLE_PER_DISPLAY, Math.max(limit, maxQueuedMoves));
                // Scan the contiguous coalescable tail for this display, stopping only at non-coalescable
                // barriers (DOWN/UP/POINTER_DOWN/POINTER_UP/CANCEL/KEY/FOCUS) so ordering across barriers
                // stays exact while interleaved MOVE/STYLUS_MOVE/HOVER_MOVE cannot bypass backlog caps.
                int matchingTail = 0;
                int totalTail = 0;
                Item oldestMatching = null;
                Item oldestHover = null;
                Item oldestCoalescable = null;
                Iterator<Item> reverse = queue.descendingIterator();
                while (reverse.hasNext()) {
                    Item candidate = reverse.next();
                    if (candidate.displayId != item.displayId) continue;
                    if (!candidate.coalescableMove || candidate.token != item.token) break;
                    totalTail++;
                    oldestCoalescable = candidate;
                    if (candidate.coalesceGroup == COALESCE_HOVER_MOVE) {
                        oldestHover = candidate;
                    }
                    if (candidate.coalesceGroup == item.coalesceGroup
                            && candidate.pointerCount == item.pointerCount) {
                        matchingTail++;
                        oldestMatching = candidate;
                    }
                }
                // Count a blocked single-pointer MOVE toward the limit as well. A lone newer
                // sample is insufficient: retain the last pair for velocity and direction.
                if (pendingMove != null && matchingTail + 1 >= limit) {
                    pendingMove.superseded = true;
                    pendingMove = null;
                }
                if (matchingTail >= limit && oldestMatching != null) {
                    queue.remove(oldestMatching);
                    dropped = oldestMatching;
                } else if (totalTail >= totalLimit) {
                    Item victim = oldestHover != null ? oldestHover : oldestCoalescable;
                    if (victim != null) {
                        queue.remove(victim);
                        dropped = victim;
                    }
                }
            }
            queue.addLast(item);
            notify();
        }
        if (dropped != null && dropped.onDrop != null) {
            dropped.onDrop.run();
        }
        return dropped;
    }

    // The single consumer still owns UP. Any new input wakes it via enqueue(), so
    // the grace period never holds up a queued key, focus change or another touch.
    synchronized void yieldIfIdle(long millis) {
        if (millis <= 0 || !queue.isEmpty()) return;
        try {
            wait(millis);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }

    synchronized void yieldForMouseUp(long millis, int displayId, int device, long downTime, Object token) {
        long deadline = System.nanoTime() + millis * 1_000_000L;
        while (millis > 0) {
            if (!queue.isEmpty() && (queue.size() != 1 || !(queue.peekFirst() instanceof HoverEnter hover)
                    || hover.token != token || hover.displayId != displayId || hover.device != device
                    || hover.downTime != downTime)) return;
            try {
                wait(millis);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                return;
            }
            millis = (deadline - System.nanoTime()) / 1_000_000L;
        }
    }

    synchronized Item poll() {
        return queue.pollFirst();
    }

    Item take() throws InterruptedException {
        synchronized (this) {
            pendingMove = null;
            while (queue.isEmpty()) {
                wait();
            }
            Item item = queue.removeFirst();
            if (item.singleMove()
                    && (queue.isEmpty() || (queue.size() == 1 && item.continuesMove(queue.peekFirst())))) {
                pendingMove = item;
            }
            return item;
        }
    }

    synchronized int size() {
        return queue.size();
    }
}
