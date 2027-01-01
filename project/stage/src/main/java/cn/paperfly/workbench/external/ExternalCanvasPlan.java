package cn.paperfly.workbench.external;

import cn.paperfly.workbench.external.ExternalDisplayPolicy.DisplayInfo;

/** A natural-orientation logical canvas. Physical timing and refresh are unchanged. */
public final class ExternalCanvasPlan {
    public final int displayId, modeId, width, height, beforeWidth, beforeHeight;
    public final boolean reset;

    private ExternalCanvasPlan(int id, int mode, int w, int h, int fitW, int fitH, boolean reset) {
        displayId = id;
        modeId = mode;
        beforeWidth = reset ? fitW : w;
        beforeHeight = reset ? fitH : h;
        width = reset ? w : fitW;
        height = reset ? h : fitH;
        this.reset = reset;
    }

    /** Prefer an explicit framework correction. Older systems can provide independent DPI/mode evidence. */
    static ExternalCanvasPlan from(DisplayInfo signal, int currentWidth, int currentHeight,
                                   int correctedWidth, int correctedHeight) {
        if (signal == null || signal.width != signal.signalWidth || signal.height != signal.signalHeight) return null;
        int w = signal.width, h = signal.height;
        if (correctedWidth == 0 && correctedHeight == 0) {
            float factor = signal.panelRatio * h / w;
            if (!Float.isFinite(factor) || Math.abs(factor - 1f) < 0.045f) return null;
            correctedWidth = factor > 1f ? Math.round(w * factor) : w;
            correctedHeight = factor < 1f ? Math.round(h / factor) : h;
        }
        boolean reset = currentWidth == correctedWidth && currentHeight == correctedHeight;
        // Never overwrite or remove an unrelated user override.
        if (!reset && (currentWidth != w || currentHeight != h)) return null;
        return checked(signal.displayId, signal.activeModeId, w, h, correctedWidth, correctedHeight, reset);
    }

    private static ExternalCanvasPlan checked(int id, int mode, int w, int h, int fitW, int fitH, boolean reset) {
        if (id <= 0 || mode <= 0 || w < ExternalDisplayPolicy.MIN_DISPLAY_WIDTH
                || h < ExternalDisplayPolicy.MIN_DISPLAY_HEIGHT
                || !((fitW > w && fitH == h) || (fitH > h && fitW == w))
                || Math.max(fitW, fitH) > 8192 || (long) fitW * fitH > 16000000L
                || fitW > 4L * w / 3 || fitH > 4L * h / 3) return null;
        return new ExternalCanvasPlan(id, mode, w, h, fitW, fitH, reset);
    }

    /** The preview travels only helper -> phone. Confirmation never accepts arbitrary sizes. */
    public int[] preview() { return new int[]{beforeWidth, beforeHeight, width, height}; }

    public static ExternalCanvasPlan read(int id, int mode, int[] values) {
        if (values == null || values.length != 4) return null;
        return values[0] > values[2] || values[1] > values[3]
                ? checked(id, mode, values[2], values[3], values[0], values[1], true)
                : checked(id, mode, values[0], values[1], values[2], values[3], false);
    }

    public boolean matches(ExternalCanvasPlan other) {
        return other != null && other.displayId == displayId && other.modeId == modeId
                && reset == other.reset && beforeWidth == other.beforeWidth && beforeHeight == other.beforeHeight
                && width == other.width && height == other.height;
    }

    public String label() { return width + "×" + height; }
}
