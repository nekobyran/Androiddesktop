package cn.paperfly.workbench;

import cn.paperfly.workbench.model.CropRegion;

/** Selection uses the full source image. Local pixels match the existing TextureView / input matrix. */
final class SliceGeometry {
    static final int LEFT = 1, TOP = 2, RIGHT = 4, BOTTOM = 8, MOVE = 16, DRAW = 32;
    static final CropRegion DEFAULT = new CropRegion(.1f, .15f, .9f, .85f);
    private static final float MIN = .025f;

    private SliceGeometry() {}

    /** Per-cropped-window cache. Does not allocate, query window metrics, or modify the app canvas. */
    static final class Transform {
        private final CropRegion region;
        int left, top, right, bottom;
        float scaleX, scaleY, translateX, translateY;
        private float lastAspect;
        private int lastWidth, lastHeight;

        Transform(CropRegion region) {
            this.region = region;
        }

        boolean update(int width, int height, float shownWidth, float shownHeight) {
            float aspect = shownWidth > 0 && shownHeight > 0 ? shownWidth / shownHeight : (float)width / height;
            if (width == lastWidth && height == lastHeight && Math.abs(lastAspect - aspect) < .0001f)
                return false;
            lastWidth = width;
            lastHeight = height;
            lastAspect = aspect;
            float sw = Math.max(1f, (region.right - region.left) * width);
            float sh = Math.max(1f, (region.bottom - region.top) * height);
            // Trim one source pixel on the shorter axis and at most two on the longer one.
            float trim = Math.min(.05f, 1f / Math.min(sw, sh));
            sw -= 2f * Math.min(2f, trim * sw);
            sh -= 2f * Math.min(2f, trim * sh);
            float fit = Math.min(aspect / sw, 1f / sh);
            scaleX = width * fit / aspect;
            scaleY = height * fit;
            translateX = (1f - (region.left + region.right) * scaleX) * width * .5f;
            translateY = (1f - (region.top + region.bottom) * scaleY) * height * .5f;
            left = Math.max(0, Math.min((width - 1) / 2, Math.round((width - sw * scaleX) * .5f)));
            top = Math.max(0, Math.min((height - 1) / 2, Math.round((height - sh * scaleY) * .5f)));
            right = width - left;
            bottom = height - top;
            return true;
        }

        boolean contains(float x, float y) {
            return x >= left && x < right && y >= top && y < bottom;
        }
    }

    static int hit(CropRegion r, float x, float y, float toleranceX, float toleranceY) {
        if (x < r.left - toleranceX || x > r.right + toleranceX
                || y < r.top - toleranceY || y > r.bottom + toleranceY) return DRAW;
        int edges = 0;
        float l = Math.abs(x - r.left), t = Math.abs(y - r.top);
        float b = Math.abs(y - r.bottom), h = Math.abs(x - r.right);
        if (Math.min(l, h) <= toleranceX) edges |= l < h ? LEFT : RIGHT;
        if (Math.min(t, b) <= toleranceY) edges |= t < b ? TOP : BOTTOM;
        return edges == 0 ? MOVE : edges;
    }

    static CropRegion drag(CropRegion r, int handle, float fromX, float fromY, float x, float y,
                           float ratio) {
        float dx = x - fromX, dy = y - fromY;
        if (handle == MOVE) {
            return box((r.left + r.right) / 2 + dx, (r.top + r.bottom) / 2 + dy,
                    r.right - r.left, r.bottom - r.top, ratio);
        }
        float l = r.left, t = r.top, h = r.right, b = r.bottom;
        if (handle == DRAW) {
            l = Math.min(fromX, x);
            t = Math.min(fromY, y);
            h = Math.max(fromX, x);
            b = Math.max(fromY, y);
        } else {
            if ((handle & LEFT) != 0) l = clamp(l + dx, 0f, h - MIN);
            if ((handle & RIGHT) != 0) h = clamp(h + dx, l + MIN, 1f);
            if ((handle & TOP) != 0) t = clamp(t + dy, 0f, b - MIN);
            if ((handle & BOTTOM) != 0) b = clamp(b + dy, t + MIN, 1f);
        }
        if (ratio > 0) {
            if (handle == TOP || handle == BOTTOM) {
                float w = (b - t) * ratio;
                l = (r.left + r.right - w) / 2;
                h = l + w;
            } else if (handle == LEFT || handle == RIGHT) {
                float height = (h - l) / ratio;
                t = (r.top + r.bottom - height) / 2;
                b = t + height;
            }
        }
        return box((l + h) / 2, (t + b) / 2, h - l, b - t, ratio);
    }

    /** A larger spread zooms into the source. Midpoint motion shifts the image under the frame. */
    static CropRegion pinch(CropRegion r, float dx, float dy, float scale) {
        float w = r.right - r.left, h = r.bottom - r.top;
        float zoom = clamp(scale, Math.max(w, h), Math.max(1f, Math.min(w, h) / MIN));
        return box((r.left + r.right) / 2 - dx, (r.top + r.bottom) / 2 - dy, w / zoom, h / zoom, w / h);
    }

    static CropRegion fit(CropRegion r, float ratio) {
        return box((r.left + r.right) / 2f, (r.top + r.bottom) / 2f, r.right - r.left,
                r.bottom - r.top, ratio);
    }

    private static CropRegion box(float cx, float cy, float w, float h, float ratio) {
        if (ratio > 0f) {
            float maxHeight = Math.min(1f, 1f / ratio);
            float minHeight = Math.min(maxHeight, Math.max(MIN, MIN / ratio));
            h = clamp(Math.min(w / ratio, h), minHeight, maxHeight);
            w = Math.min(1f, h * ratio);
        } else {
            w = clamp(w, MIN, 1f);
            h = clamp(h, MIN, 1f);
        }
        float l = clamp(cx - w / 2f, 0f, 1f - w);
        float t = clamp(cy - h / 2f, 0f, 1f - h);
        return new CropRegion(l, t, Math.min(1f, l + w), Math.min(1f, t + h));
    }

    static float clamp(float v, float low, float high) {
        return Math.max(low, Math.min(v, high));
    }
}
