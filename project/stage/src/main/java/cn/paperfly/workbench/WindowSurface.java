package cn.paperfly.workbench;

import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;

/** Keep control fills and masks circular as their bounds change. */
public final class WindowSurface extends GradientDrawable {
    private final float density;
    private final float scale;

    public WindowSurface(float density, float scale) {
        this.density = density;
        this.scale = scale;
        setCornerRadius(2 * density * scale);
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        int side = Math.min(bounds.width(), bounds.height());
        if (side > 0) setCornerRadius((side <= 64 * density ? side / 2f : 2 * density) * scale);
    }
}
