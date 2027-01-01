package cn.paperfly.workbench.external;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import cn.paperfly.workbench.external.ExternalPointerTarget.Shape;

/** Reusable point query in stage coordinates. Highest Z wins, then last sibling at equal Z. */
final class ExternalPointerHit {
    private final Matrix inverse = new Matrix();
    private final float[] point = new float[2];
    private final Rect clip = new Rect();
    View stage;
    ExternalPointerTarget.App app;
    float localX, localY;
    private Shape shape;

    Shape at(float x, float y) {
        app = null;
        shape = Shape.ARROW;
        if (stage != null) visit(stage, x, y);
        return shape;
    }

    private boolean visit(View view, float x, float y) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0f) return false;
        x -= view.getLeft();
        y -= view.getTop();
        Matrix transform = view.getMatrix();
        if (!transform.isIdentity()) {
            if (!transform.invert(inverse)) return false;
            point[0] = x;
            point[1] = y;
            inverse.mapPoints(point);
            x = point[0];
            y = point[1];
        }
        if (x < 0 || y < 0 || x >= view.getWidth() || y >= view.getHeight()
                || (view.getClipBounds(clip) && !clip.contains((int) x, (int) y))) return false;
        if (view instanceof ExternalPointerTarget) {
            Shape hit = ((ExternalPointerTarget) view).pointerShape(x, y);
            if (hit == null) return false;
            shape = hit;
            app = view instanceof ExternalPointerTarget.App ? (ExternalPointerTarget.App) view : null;
            localX = x;
            localY = y;
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            float best = Float.NEGATIVE_INFINITY;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float z = child.getZ();
                if (z > best && visit(child, x + group.getScrollX(), y + group.getScrollY())) best = z;
            }
            if (best != Float.NEGATIVE_INFINITY) return true;
        }
        if (!view.isClickable() && !view.isLongClickable() && view.getPointerIcon() == null) return false;
        shape = view.isEnabled() ? Shape.HAND : Shape.ARROW;
        app = null;
        return true;
    }
}
