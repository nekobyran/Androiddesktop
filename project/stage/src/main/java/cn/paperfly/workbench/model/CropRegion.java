package cn.paperfly.workbench.model;

import java.util.Objects;

/** Normalized edges in the application's untransformed content, independent of its display. */
public final class CropRegion {
    public final float left, top, right, bottom;

    public CropRegion(float left, float top, float right, float bottom) {
        if (!(0f <= left && left < right && right <= 1f
                && 0f <= top && top < bottom && bottom <= 1f)) {
            throw new IllegalArgumentException("Invalid crop bounds");
        }
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    @Override public boolean equals(Object other) {
        return other instanceof CropRegion r && Float.compare(r.left, left) == 0
                && Float.compare(r.top, top) == 0 && Float.compare(r.right, right) == 0
                && Float.compare(r.bottom, bottom) == 0;
    }

    @Override public int hashCode() {
        return Objects.hash(left, top, right, bottom);
    }
}
