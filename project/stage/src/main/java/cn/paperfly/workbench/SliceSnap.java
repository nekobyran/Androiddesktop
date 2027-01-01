package cn.paperfly.workbench;

import cn.paperfly.workbench.model.CropRegion;

/** One-shot boundary detection. All pixel work runs off the main thread on a bounded sample. */
final class SliceSnap {
    private final int[] pixels;
    private final int width, height;

    SliceSnap(int[] pixels, int width, int height) {
        this.pixels = pixels;
        this.width = width;
        this.height = height;
    }

    /** Service returns packed groups of [video priority, left, top, right, bottom]. */
    static CropRegion layerAt(int[] bounds, int width, int height, float x, float y) {
        if (bounds == null || width <= 0 || height <= 0) return null;
        CropRegion best = null;
        float score = -1f;
        for (int i = 0; i + 4 < bounds.length; i += 5) {
            float l = bounds[i+1] / (float)width, t = bounds[i+2] / (float)height;
            float r = bounds[i+3] / (float)width, b = bounds[i+4] / (float)height;
            if (l < 0 || t < 0 || r > 1 || b > 1 || r - l < .08f || b - t < .04f
                    || x < l || y < t || x > r || y > b) continue;
            float area = (r - l) * (b - t);
            if (area > .98f) continue;
            float rank = (bounds[i] == 1 ? 2f : 1f) - area;
            if (rank > score) {
                best = new CropRegion(l, t, r, b);
                score = rank;
            }
        }
        return best;
    }

    CropRegion release(CropRegion box, int handle, float x, float y, boolean tap) {
        if (width < 8 || height < 8 || (long)width * height != pixels.length) return box;
        float l = box.left, r = box.right, t = box.top, b = box.bottom;
        if (tap) {
            // A player with a black bar on one side may abut the other three canvas edges.
            t = segment(false, y, -1, .07f, .93f);
            b = segment(false, y, 1, .07f, .93f);
            l = segment(true, x, -1, t, b);
            r = segment(true, x, 1, t, b);
            if ((r - l) * (b - t) > .98f || r - l < .12f || b - t < .065f) return box;
        } else {
            if (handle == SliceGeometry.DRAW) handle = 15;
            if ((handle & SliceGeometry.LEFT) != 0) l = nearby(true, l, t, b);
            if ((handle & SliceGeometry.RIGHT) != 0) r = nearby(true, r, t, b);
            if ((handle & SliceGeometry.TOP) != 0) t = nearby(false, t, l, r);
            if ((handle & SliceGeometry.BOTTOM) != 0) b = nearby(false, b, l, r);
            if (r - l < .025f || b - t < .025f) return box;
        }
        return new CropRegion(l, t, r, b);
    }

    private float segment(boolean vertical, float from, int dir, float start, float end) {
        int size = vertical ? width : height;
        for (int i = Math.round(size * from); i > 0 && i < size; i += dir) {
            if (score(vertical, i, start, end) > 18f) return (float)i / size;
        }
        return dir < 0 ? 0f : 1f;
    }

    private float nearby(boolean vertical, float from, float start, float end) {
        int size = vertical ? width : height;
        int center = Math.round(from * size);
        int radius = Math.max(2, Math.round(.02f * size));
        float closest = from, best = 12f;
        for (int i = Math.max(1, center - radius); i <= Math.min(size-1, center + radius); i++) {
            float candidate = score(vertical, i, start, end) / (1 + .28f * Math.abs(center - i));
            if (candidate > best) {
                closest = (float)i / size;
                best = candidate;
            }
        }
        return closest;
    }

    private float score(boolean vertical, int offset, float start, float end) {
        int span = vertical ? height : width;
        int first = Math.round(start * span), last = Math.round(end * span);
        int hit = 0, count = 0, strength = 0, uniformA = 0, uniformB = 0, prevA = 0, prevB = 0;
        int step = Math.max(1, (last - first) / 80);
        for (int i = first; i < last; i += step) {
            int pos = vertical ? i * width + offset : offset * width + i;
            int a = pixels[pos - (vertical ? 1 : width)], b = pixels[pos];
            int diff = distance(a, b);
            if (diff >= 14) hit++;
            strength += Math.min(96, diff);
            if (count > 0) {
                if (distance(prevA, a) < 12) uniformA++;
                if (distance(prevB, b) < 12) uniformB++;
            }
            count++;
            prevA = a;
            prevB = b;
        }
        // Colour edges and rules are coherent over most of a row/column. Ignore glyphs/noise.
        if (count < 5 || hit * 5 < count * 3 || Math.max(uniformA, uniformB) * 2 < count) return 0;
        return (float)strength / count;
    }

    private static int distance(int a, int b) {
        int dr = Math.abs((a >> 16 & 255) - (b >> 16 & 255));
        int dg = Math.abs((a >> 8 & 255) - (b >> 8 & 255));
        int db = Math.abs((a & 255) - (b & 255));
        return Math.max(dr, Math.max(dg, db));
    }
}
