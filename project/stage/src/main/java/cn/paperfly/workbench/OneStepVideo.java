package cn.paperfly.workbench;

import cn.paperfly.workbench.model.CropRegion;

/** Session-only pin. The window stays in CardSession, but no longer occupies a side slot. */
final class OneStepVideo {
    static final int BAR_DP = 32;
    static final CropRegion FULL = new CropRegion(0, 0, 1, 1);
    private int id = -1;
    private CropRegion region;
    private float heightRatio, previewRatio;
    private boolean focused;

    boolean active() { return id >= 0; }
    boolean owns(int window) { return active() && window == id; }
    int window() { return id; }
    CropRegion region() { return region; }
    float heightRatio() { return previewRatio > 0 ? previewRatio : heightRatio; }
    float canvasRatio() { return heightRatio; }
    boolean focused() { return focused; }
    void focus(boolean value) { focused = value && active(); }

    // A selection can finish after an asynchronous wake or external activation.
    boolean focusIfPinned(int window) {
        if (!owns(window)) return false;
        focused = true;
        return true;
    }

    void pin(int window, int width, int height) {
        id = window;
        focused = false;
        // Portrait detail pages often put a widescreen player above the comments.
        float end = Math.min(1f, Math.max(1, width) * 9f / (16f * Math.max(1, height)));
        frame(new CropRegion(0, 0, 1, end), width, height);
    }

    void frame(CropRegion next, int width, int height) {
        region = next;
        previewRatio = 0;
        heightRatio = (next.bottom - next.top) * Math.max(1, height)
                / ((next.right - next.left) * Math.max(1, width));
    }

    void preview(float ratio) {
        if (active() && Float.isFinite(ratio) && ratio > 0) previewRatio = ratio;
    }

    boolean cancelPreview() {
        if (previewRatio == 0) return false;
        previewRatio = 0;
        return true;
    }

    void resize(float ratio) {
        previewRatio = 0;
        if (active() && Float.isFinite(ratio) && ratio > 0) heightRatio = ratio;
    }

    void clear() {
        id = -1;
        region = null;
        heightRatio = previewRatio = 0;
        focused = false;
    }

    static int visibleSlot(int slot, int pinnedSlot) {
        if (pinnedSlot < 0) return slot;
        if (slot == pinnedSlot) return -1;
        return pinnedSlot > 0 && slot > pinnedSlot ? slot - 1 : slot;
    }

    static int height(int width, int available, float density, float ratio) {
        if (ratio <= 0 || width <= 0 || available <= 0) return 0;
        int space = Math.max(0, available - Math.round(BAR_DP * density));
        // In a short landscape viewport even the expanded strip can be below 88dp.
        int max = Math.min(Math.round(space * .56f), Math.max(Math.round(space * .4f), space - Math.round(220 * density)));
        int min = Math.min(Math.round(88 * density), Math.round(max * .6f));
        return Math.min(max, Math.max(min, Math.round(ratio * width)));
    }
}
