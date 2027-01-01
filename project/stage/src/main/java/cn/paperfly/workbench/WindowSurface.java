package cn.paperfly.workbench;

import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/** Share the outer arc centre when a surface is inset from a rounded ancestor. */
public final class WindowSurface extends GradientDrawable {
    public static final int PANEL_DP = 24;
    private final float density;
    private final float scale;

    public WindowSurface(float density, float scale) {
        this.density = density;
        this.scale = scale;
        setCornerRadius(PANEL_DP * density * scale);
    }

    public static float insetRadius(float outer, float inset, float side, float minimum) {
        return Math.min(side / 2f, Math.max(minimum, outer - inset));
    }

    @Override protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        int side = Math.min(bounds.width(), bounds.height());
        if (side <= 0 || scale == 0) return;
        float radius = Math.min(side / 2f, PANEL_DP * density) * scale;
        Drawable.Callback callback = getCallback();
        while (callback instanceof Drawable) callback = ((Drawable) callback).getCallback();
        if (callback instanceof View) {
            View child = (View) callback;
            int left = 0, top = 0;
            while (child.getParent() instanceof View) {
                left += child.getLeft();
                top += child.getTop();
                View parent = (View) child.getParent();
                Drawable background = parent.getBackground();
                if (background instanceof WindowSurface) {
                    float outer = ((WindowSurface) background).getCornerRadius();
                    int dx = Math.min(left, parent.getWidth() - left - bounds.width());
                    int dy = Math.min(top, parent.getHeight() - top - bounds.height());
                    if (outer > 0 && dx >= 0 && dy >= 0 && Math.max(dx, dy) < outer) {
                        float minimum = 2 * density * scale;
                        radius = Math.abs(dx - dy) <= 1
                            ? insetRadius(outer, dx, side, minimum)
                            : Math.min(side / 2f, minimum);
                    }
                    break;
                }
                child = parent;
            }
        }
        setCornerRadius(radius);
    }
}
