package cn.paperfly.workbench;

/** Geometry for temporary typing space. The IME still owns its mode, position and keys. */
final class HyperImeLayout {
    static final float MAX_INPUT_FRACTION = .68f;
    private HyperImeLayout() {}

    // An empty visible IME source is typical of floating keyboards. Never guess their bounds.
    static float insetTop(int displayTop, int displayBottom, int frameTop, int frameBottom) {
        if (displayBottom <= displayTop || frameBottom <= frameTop || frameBottom < displayBottom
                || frameTop >= displayBottom) return 1f;
        return Math.max(0f, (frameTop - displayTop) / (float) (displayBottom - displayTop));
    }

    static boolean offer(StageLayout.Bounds pane, float viewportWidth, float density, float insetTop) {
        if (pane == null || pane.left < -1 || pane.right > viewportWidth + 1 || pane.width() <= 0) return false;
        // A full-size tablet pane with a docked keyboard does not need an extra control.
        return pane.width() < viewportWidth * MAX_INPUT_FRACTION
                && (pane.width() < 300f * density || insetTop >= 1f);
    }

    enum LocalIme {
        HIDDEN, STABLE, EXPANDABLE;

        float touchTop(float reportedTop) {
            return this == HIDDEN ? 1f : reportedTop;
        }
    }

    static LocalIme localIme(int bufferEdge, boolean known, boolean visible) {
        if (!known || !visible) return LocalIme.HIDDEN;
        return bufferEdge == 0 ? LocalIme.EXPANDABLE : LocalIme.STABLE;
    }

    static float hostTop(int sceneHeight, int bottomMargin, int imeBottom) {
        return imeBottom > bottomMargin ? sceneHeight + bottomMargin - imeBottom : Float.POSITIVE_INFINITY;
    }

    enum Touch { NORMAL, KEYBOARD, GUARD }

    /** Preserve keyboard edge keys and let only the area above the keyboard reveal a neighbour. */
    static Touch touch(HyperRibbonSession.LayoutSnapshot view, String focused, float insetTop, float hostTop, float x, float y) {
        if (!view.compactPortrait || view.vertical || !((insetTop > 0f && insetTop < 1f) || y >= hostTop)) return Touch.NORMAL;
        StageLayout.Bounds pane = view.boundsOf(focused);
        if (pane == null || view.isPartiallyOffScreen(focused) || !view.isOnScreen(focused)
                || y < pane.top || y >= pane.bottom) return Touch.NORMAL;
        if (y < hostTop && y < pane.top + insetTop * pane.height()) return Touch.NORMAL;
        if (x >= pane.left && x < pane.right) return Touch.KEYBOARD;
        return view.peekAt(x, y) != null ? Touch.GUARD : Touch.NORMAL;
    }

    record Expansion(float viewportWidth, float viewportHeight, int width, int density, boolean right) {
        boolean fits(float w, float h) { return viewportWidth == w && viewportHeight == h; }
    }

    // Keep a near-square phone split in the normal layout class before the user
    // widens it. Jumping from SMALL to NORMAL at 470dp can dismiss a floating IME.
    static CanvasSize prepareLandscape(CanvasSize planned, int deviceWidth, int deviceHeight, int dpi) {
        if (deviceWidth <= deviceHeight || dpi <= 0 || deviceHeight * 160L >= 600L * dpi
                || planned.width <= planned.height || planned.portraitCompatibility
                || planned.width * 160L >= 470L * planned.density) return planned;
        int density = planned.width * 160 / 480;
        if (density < 100 || density < planned.density * .90f) return planned;
        return CanvasSize.nativeDisplay(planned.width, planned.height, density);
    }

    static Expansion expansion(HyperRibbonSession.LayoutSnapshot view, String id, int dpi) {
        StageLayout.Bounds pane = view.boundsOf(id);
        float w = view.viewportWidth, h = view.viewportHeight;
        if (pane == null || !view.isOnScreen(id) || view.isPartiallyOffScreen(id)
                || dpi < 100 || pane.width() >= w * MAX_INPUT_FRACTION) return null;
        // Retain the current Android screen layout class where possible. Crossing 480dp
        // on a tall phone, or changing a short window to "long", can restart the editor.
        float width = w * .74f;
        float limit = pane.height() > w ? 476f * dpi / 160f : 1.60f * pane.height();
        if (limit >= w * .64f && limit > pane.width() + w * .08f) width = Math.min(width, limit);
        int even = (int) width / 2 * 2;
        if (even <= pane.width()) return null;
        boolean right = pane.left + pane.right > w;
        return new Expansion(w, h, even, dpi, right);
    }

    // Preserve the focused editor's density only for the explicit expansion, on the
    // original viewport. Never override an app profile or cross the tablet breakpoint.
    static CanvasSize keepDensity(Expansion expansion, CanvasSize planned) {
        if (expansion == null || planned.width != expansion.width || planned.portraitCompatibility
                || planned.density <= expansion.density
                || (long) Math.min(planned.width, planned.height) * 160 >= 600L * expansion.density)
            return planned;
        return CanvasSize.nativeDisplay(planned.width, planned.height, expansion.density);
    }

    static float handleLeft(float preferred, float left, float right, float width,
                            float paneLeft, float paneRight) {
        if (paneRight <= paneLeft || preferred + width <= paneLeft || preferred >= paneRight) return preferred;
        if (right >= paneRight) return right;
        if (left + width <= paneLeft) return left;
        return preferred;
    }

    static float handleTop(float preferred, float min, float height, float left, float width,
                           float paneLeft, float paneRight, float keyboardTop, float clearance) {
        if (paneRight <= paneLeft || left + width <= paneLeft || left >= paneRight
                || preferred + height <= keyboardTop) return preferred;
        // Leave the composer immediately above the keyboard free, too.
        return Math.max(min, keyboardTop - height - clearance);
    }
}
