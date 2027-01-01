package cn.paperfly.workbench.external;

/** Single-finger motion only. Coordinates are pad pixels, speeds are dp per millisecond. */
final class TrackpadPointer {
    private static final float PRECISION_SPEED = 0.08f;
    private static final float CRUISE_SPEED = 0.32f;
    private final float density;
    private final float startDistance;
    private float fineScale = 1f, travelScale = 1f;
    private float probeX, probeY, previousStepX, previousStepY, furthest;
    private float lastDx, lastDy, speed;

    TrackpadPointer(float density, float slop) {
        this.density = density;
        startDistance = Math.min(slop, 4f * density);
    }

    void configure(float width, float height, float padWidth, float padHeight) {
        // Calibrate travel to a 360 dp pad and a 1080p screen. Use one gain for both
        // axes so a diagonal stays straight across different screen aspect ratios.
        float edge = Math.max(width, height);
        float screen = edge / 1920f;
        float pad = 1f;
        if (padWidth > 0f && padHeight > 0f) {
            float ratio = Math.max(width / padWidth, height / padHeight);
            pad = clamp((float) Math.sqrt(360f * density * ratio / edge), 0.85f, 1.35f);
        }
        fineScale = 3f / density * clamp(screen, 0.8f, 1.3f);
        travelScale = 3f / density * clamp(screen, 0.5f, 4f) * pad;
    }

    void reset() {
        probeX = probeY = previousStepX = previousStepY = furthest = 0f;
        lastDx = lastDy = speed = 0f;
    }

    // While undecided, dx/dy are relative to finger-down. Ignore isolated tap jitter,
    // but let a second sample continuing in the same direction unlock fine movement.
    boolean starts(float dx, float dy, float distance, long elapsed) {
        if (distance > startDistance) return true;
        float stepX = dx - probeX, stepY = dy - probeY;
        // Compare meaningful steps. Accumulate tiny sub-pixel samples so a high
        // sampling rate does not keep a deliberate slow stroke inside the tap area.
        float minStep = 0.12f * density;
        if (stepX * stepX + stepY * stepY < minStep * minStep) return false;
        // Compare actual steps, not the vector from finger-down. Two steps returning
        // toward the origin, or a bounce inside a previous excursion, are still jitter.
        float forward = previousStepX * stepX + previousStepY * stepY;
        boolean directed = elapsed >= 12L && distance >= 0.65f * density && distance > furthest
                && forward > 0f && forward >= Math.abs(previousStepX * stepY - previousStepY * stepX);
        previousStepX = stepX;
        previousStepY = stepY;
        furthest = Math.max(furthest, distance);
        probeX = dx;
        probeY = dy;
        return directed;
    }

    float gain(float dx, float dy, long dt) {
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        // Some digitizers deliver several events within one millisecond. Never
        // invent an extra interval for each one or turn a duplicate time into a flick.
        boolean continuing = lastDx * dx + lastDy * dy > 0f;
        float sample = dt > 0L ? distance / (density * dt) : (continuing ? speed : 0f);
        if (!continuing || dt >= 40L || sample <= PRECISION_SPEED || sample < speed * 0.5f) {
            speed = sample;
        } else {
            // Smooth only the speed estimate, never the position or the direction.
            speed += (sample - speed) * dt / (dt + 10f);
        }
        lastDx = dx;
        lastDy = dy;
        if (speed <= PRECISION_SPEED) return 0.68f * fineScale;
        if (speed >= CRUISE_SPEED) {
            return Math.min(3.7f, 1.58f + (speed - CRUISE_SPEED) * 3.2f) * travelScale;
        }
        float t = (speed - PRECISION_SPEED) / (CRUISE_SPEED - PRECISION_SPEED);
        return 0.68f * fineScale + t * (1.58f * travelScale - 0.68f * fineScale);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(value, max));
    }
}
