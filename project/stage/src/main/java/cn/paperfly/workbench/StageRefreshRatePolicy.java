package cn.paperfly.workbench;

/**
 * Host refresh preference in priority order: touch/motion or high-FPS non-video content,
 * sustained foreground video at 60 Hz, then system/LTPO automatic.
 */
final class StageRefreshRatePolicy {
    static final long TOUCH_BOOST_MS = 1800L;
    static final long CONTENT_HOLD_MS = 1200L;
    static final long FRAME_SAMPLE_WINDOW_MS = 500L;
    static final float HIGH_FPS_THRESHOLD = 66f;
    private static final float VIDEO_MIN_FPS = 20f;
    private static final float VIDEO_REFRESH_HZ = 60f;
    static final float MIN_HIGH_REFRESH_HZ = 65f;

    private static final long INPUT_SAMPLE_MS = 250L;
    private long lastInputMs = -INPUT_SAMPLE_MS;
    private float maxRefreshRate;
    private long highRefreshUntilMs;
    private long videoUntilMs;
    private int generation;

    static boolean isVideoClient(String packageName) {
        return "tv.danmaku.bili".equals(packageName) || "tv.danmaku.bilibilihd".equals(packageName)
                || "com.ss.android.ugc.aweme".equals(packageName);
    }

    static final class FrameSample {
        final boolean videoClient;
        private int generation = -1;
        private long startMs;
        private int startFrames;
        private boolean videoCadence;

        FrameSample(String packageName) {
            videoClient = isVideoClient(packageName);
        }

        // Updated with the rendered pose. Hidden surfaces may still send buffers.
        private boolean contentVisible;
        void setVisibility(boolean mainOrTile, boolean preview) {
            boolean visible = mainOrTile || (preview && !videoClient);
            if (visible != contentVisible) {
                contentVisible = visible;
                reset();
            }
        }
        boolean visible() { return contentVisible; }

        void reset() {
            generation = -1;
        }
    }

    void setMaxRefreshRate(float rateHz) {
        maxRefreshRate = rateHz >= MIN_HIGH_REFRESH_HZ ? rateHz : 0f;
    }

    float maxRefreshRate() {
        return maxRefreshRate;
    }

    void reset() {
        lastInputMs = -INPUT_SAMPLE_MS;
        highRefreshUntilMs = 0L;
        videoUntilMs = 0L;
        generation++;
    }

    /** Coalesce consecutive moves and wheel ticks. Always honor gesture boundaries. */
    boolean onInput(long nowMs, boolean continuous) {
        if (continuous && nowMs - lastInputMs < INPUT_SAMPLE_MS) return false;
        lastInputMs = nowMs;
        onInteraction(nowMs);
        return true;
    }

    void onInteraction(long nowMs) {
        highRefreshUntilMs = Math.max(highRefreshUntilMs, nowMs + TOUCH_BOOST_MS);
    }

    // Resume real TextureView samples before the interaction vote expires.
    // Allow a full sampling window plus the initial and final eight-frame strides.
    long mirrorQuietRemainingMs(long nowMs) {
        if (lastInputMs < 0 || maxRefreshRate <= 0f) return 0L;
        return Math.max(0L, lastInputMs + TOUCH_BOOST_MS - FRAME_SAMPLE_WINDOW_MS - 300L - nowMs);
    }

    /** Returns true when a new content request needs the host to re-evaluate its preference. */
    boolean observeFrames(FrameSample sample, long nowMs, int frames, boolean eligible) {
        if (!eligible) {
            sample.reset();
            return false;
        }
        if (sample.generation != generation || frames < sample.startFrames || nowMs < sample.startMs) {
            sample.startMs = nowMs;
            sample.startFrames = frames;
            sample.generation = generation;
            sample.videoCadence = false;
            return false;
        }
        long elapsedMs = nowMs - sample.startMs;
        if (elapsedMs < FRAME_SAMPLE_WINDOW_MS) return false;
        int deltaFrames = frames - sample.startFrames;
        sample.startMs = nowMs;
        sample.startFrames = frames;
        float fps = deltaFrames * 1000f / elapsedMs;
        if (sample.videoClient) {
            // Even fast overlays on video must not renew the high-refresh interaction boost.
            boolean cadence = fps >= VIDEO_MIN_FPS && elapsedMs <= CONTENT_HOLD_MS;
            boolean sustained = sample.videoCadence && cadence;
            sample.videoCadence = cadence;
            if (!sustained) return false;
            boolean newVideo = nowMs >= videoUntilMs;
            videoUntilMs = nowMs + CONTENT_HOLD_MS;
            return newVideo;
        }
        if (fps > HIGH_FPS_THRESHOLD) {
            boolean newBoost = nowMs >= highRefreshUntilMs;
            highRefreshUntilMs = Math.max(highRefreshUntilMs, nowMs + CONTENT_HOLD_MS);
            return newBoost;
        }
        return false;
    }

    float targetRefreshRate(long nowMs, boolean activeMotion) {
        if (maxRefreshRate <= 0f) return 0f;
        if (activeMotion || nowMs < highRefreshUntilMs) return maxRefreshRate;
        return nowMs < videoUntilMs ? VIDEO_REFRESH_HZ : 0f;
    }

    /** Wake at the current priority's expiry, even when a lower-priority request lasts longer. */
    long nextRelaxDelayMs(long nowMs, boolean activeMotion) {
        if (maxRefreshRate <= 0f || activeMotion) return -1L;
        if (nowMs < highRefreshUntilMs) return highRefreshUntilMs - nowMs;
        return nowMs < videoUntilMs ? videoUntilMs - nowMs : -1L;
    }
}
