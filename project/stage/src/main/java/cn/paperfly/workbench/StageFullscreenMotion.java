package cn.paperfly.workbench;

/** Keeps the scene anchors and live rail geometry continuous as fullscreen changes the insets. */
final class StageFullscreenMotion {
    // StageMotion's rest thresholds are measured in scene pixels, not normalized opacity.
    private static final double CHROME_EXTENT = 100;
    private final StageMotion progress = new StageMotion(0);
    private final StageMotion railTop = new StageMotion(0);
    private final StageMotion railBottom = new StageMotion(0);
    private int sceneLeft;
    private int sceneTop;
    private boolean waitingForLayout;
    private Runnable pendingHandoff;
    private boolean animateLayout;
    private boolean moving;

    void begin(boolean fullscreen, int left, int top, float currentRailTop, float currentRailBottom) {
        if (!waitingForLayout) {
            sceneLeft = left;
            sceneTop = top;
            if (!moving) {
                railTop.snap(currentRailTop);
                railBottom.snap(currentRailBottom);
            }
        }
        waitingForLayout = true;
        animateLayout = true;
        progress.target(fullscreen ? CHROME_EXTENT : 0);
    }

    interface Mirror {
        boolean isEngaged();
        boolean awaitingMove();
        void beforeMove(Runnable move);
    }

    boolean waitingForLayout() { return waitingForLayout; }

    // A reversal before the host commits its textures shares the same layout.
    // A rotation or session restore supersedes that callback altogether.
    boolean waitingForMirrors() { return pendingHandoff != null; }
    boolean awaitMirror(Mirror mirror, Runnable layout) {
        if (!waitingForLayout || waitingForMirrors() || mirror == null
                || !mirror.isEngaged() || mirror.awaitingMove()) return false;
        pendingHandoff = new Runnable() {
            @Override public void run() {
                if (pendingHandoff != this) return;
                pendingHandoff = null;
                layout.run();
            }
        };
        mirror.beforeMove(pendingHandoff);
        return true;
    }

    boolean active() { return waitingForLayout || moving; }
    int shiftX(int left) { return sceneLeft - left; }
    int shiftY(int top) { return sceneTop - top; }

    boolean layoutApplied(int shiftY, float targetRailTop, float targetRailBottom) {
        pendingHandoff = null;
        waitingForLayout = false;
        railTop.value += shiftY;
        railBottom.value += shiftY;
        railTop.target(targetRailTop);
        railBottom.target(targetRailBottom);
        moving = animateLayout;
        if (!moving) finish();
        return moving;
    }

    boolean step(double seconds) {
        if (waitingForLayout || !moving) return false;
        moving = progress.step(seconds) | railTop.step(seconds) | railBottom.step(seconds);
        return moving;
    }

    void finish() {
        animateLayout = false;
        moving = false;
        progress.snap(progress.target);
        railTop.snap(railTop.target);
        railBottom.snap(railBottom.target);
    }

    void cancelLayout() {
        pendingHandoff = null;
        waitingForLayout = false;
        finish();
    }

    void snap(boolean fullscreen) {
        pendingHandoff = null;
        waitingForLayout = false;
        animateLayout = false;
        moving = false;
        progress.snap(fullscreen ? CHROME_EXTENT : 0);
    }

    float progress() { return (float) Math.max(0, Math.min(1, progress.value / CHROME_EXTENT)); }
    float railTop(float target) { return active() ? (float) railTop.value : target; }
    float railBottom(float target) { return active() ? (float) railBottom.value : target; }
}
