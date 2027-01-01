package cn.paperfly.workbench;

/** Four/five-finger intent, independent of Android and window identities. */
final class MultitouchGesture {
    static final int NONE=0,NEXT=1,PREVIOUS=2,HOME=4,BACK=8;
    static final int FLAG_CANCELED = 0x20;
    static final long MAX_TAP_TOTAL_MS = 400L;
    static final long MAX_TAP_HOLD_MS = 280L;
    enum Route { PASS, CLAIM, RESTART, CONSUME, FINISH }
    private boolean owned, finished;

    private final float threshold;
    private final float tapSlopSq;
    private float x, y, radius;
    private boolean active;

    private final int[] tapIds = new int[4];
    private final float[] tapStartX = new float[4];
    private final float[] tapStartY = new float[4];
    private int tapCount;
    private long firstDownTime = Long.MIN_VALUE;
    private long claimTime = Long.MIN_VALUE;
    private boolean preClaimInvalid;
    private boolean tapEligible;

    MultitouchGesture(float threshold) {
        this(threshold, threshold * (20f / 64f));
    }

    MultitouchGesture(float threshold, float tapSlop) {
        this.threshold = threshold;
        this.tapSlopSq = tapSlop * tapSlop;
    }

    boolean needsCheck(int action) {
        return action == StylusInputPolicy.ACTION_DOWN || !finished;
    }

    boolean isOwned() {
        return owned;
    }

    boolean trackingPreClaim() {
        return !owned && !finished && !preClaimInvalid && tapCount > 0;
    }

    boolean trackingTap() {
        return owned && !finished && tapEligible;
    }

    boolean isTapEligible() {
        return tapEligible;
    }

    int tapPointerCount() {
        return tapCount;
    }

    int tapPointerId(int slot) {
        return tapIds[slot];
    }

    void onFirstDown(long eventTime, int pointerId, float px, float py) {
        firstDownTime = eventTime;
        tapIds[0] = pointerId;
        tapStartX[0] = px;
        tapStartY[0] = py;
        tapCount = 1;
        preClaimInvalid = false;
    }

    void checkTrackedPointer(int slot, boolean found, float px, float py) {
        if (slot < 0 || slot >= tapCount) return;
        if (!found) {
            if (owned) tapEligible = false;
            else preClaimInvalid = true;
            return;
        }
        float dx = px - tapStartX[slot], dy = py - tapStartY[slot];
        if (dx * dx + dy * dy > tapSlopSq) {
            if (owned) tapEligible = false;
            else preClaimInvalid = true;
        }
    }

    void recordPreClaimPointer(int pointerId, float px, float py) {
        if (!trackingPreClaim()) return;
        for (int i = 0; i < tapCount; i++) {
            if (tapIds[i] == pointerId) return;
        }
        if (tapCount >= tapIds.length) {
            preClaimInvalid = true;
            return;
        }
        tapIds[tapCount] = pointerId;
        tapStartX[tapCount] = px;
        tapStartY[tapCount] = py;
        tapCount++;
    }

    void invalidatePreClaimTap() {
        preClaimInvalid = true;
    }

    boolean canStartTap(int count, long eventTime) {
        return count == 4 && tapCount == 4 && !preClaimInvalid && firstDownTime != Long.MIN_VALUE
                && eventTime >= firstDownTime && (eventTime - firstDownTime) <= MAX_TAP_TOTAL_MS;
    }

    Route route(int action, int count, boolean blocked) {
        if (action == StylusInputPolicy.ACTION_DOWN) {
            owned = finished = false;
            tapCount = 0;
            firstDownTime = Long.MIN_VALUE;
            claimTime = Long.MIN_VALUE;
            preClaimInvalid = false;
            tapEligible = false;
            cancel();
        }
        if (blocked || count > 5) {
            finished = true;
            tapEligible = false;
            cancel();
        }
        if (action == StylusInputPolicy.ACTION_CANCEL || action == StylusInputPolicy.ACTION_UP) {
            boolean consumed = owned;
            owned = false;
            tapEligible = false;
            cancel();
            return consumed ? Route.CONSUME : Route.PASS;
        }
        if (!finished && action == StylusInputPolicy.ACTION_POINTER_DOWN && count >= 4) {
            if (owned) {
                tapEligible = false;
                return Route.RESTART;
            }
            owned = true;
            return Route.CLAIM;
        }
        if (!owned) return Route.PASS;
        if (!finished && action == StylusInputPolicy.ACTION_POINTER_UP) {
            finished = true;
            return Route.FINISH;
        }
        return Route.CONSUME;
    }

    void begin(float x, float y, float radius) {
        begin(x, y, radius, 4, Long.MIN_VALUE, false);
    }

    void begin(float x, float y, float radius, int count, long eventTime, boolean allowTap) {
        this.x = x;
        this.y = y;
        this.radius = radius;
        this.active = true;
        this.claimTime = eventTime;
        this.tapEligible = allowTap && canStartTap(count, eventTime);
    }

    int finish(float x, float y, float radius) {
        return finish(x, y, radius, 0L, true, false);
    }

    int finish(float x, float y, float radius, long eventTime, boolean allowGlobal, boolean allowTap) {
        if (!active) return NONE;
        active = false;
        boolean wasTapEligible = tapEligible;
        tapEligible = false;
        float dx = x - this.x, dy = y - this.y;
        if (allowGlobal) {
            if (this.radius >= threshold && radius < this.radius * .55f) return HOME;
            if (Math.abs(dx) >= threshold && Math.abs(dx) > Math.abs(dy) * 1.4f) return dx < 0 ? NEXT : PREVIOUS;
        }
        if (allowTap && wasTapEligible && claimTime != Long.MIN_VALUE && firstDownTime != Long.MIN_VALUE) {
            long hold = eventTime - claimTime;
            long total = eventTime - firstDownTime;
            if (hold >= 0 && hold <= MAX_TAP_HOLD_MS && total >= 0 && total <= MAX_TAP_TOTAL_MS) {
                return BACK;
            }
        }
        return NONE;
    }

    void cancel() {
        active = false;
        tapEligible = false;
    }
}
