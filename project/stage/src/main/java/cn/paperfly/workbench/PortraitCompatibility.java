package cn.paperfly.workbench;

/** Decisions for fixed-portrait activities inside a landscape pane. */
final class PortraitCompatibility {
    private static final int NARROW_CONTENT_DP = 320;
    private static final int MIN_CANVAS_EDGE = 320;
    private static final float MIN_READING_SCALE = .65f;

    record ActivityLayout(String component, boolean fixedPortrait, boolean letterboxed,
                          int left, int top, int right, int bottom) {
        boolean hasPortraitBounds(int width, int height) {
            return fixedPortrait && hasReportedBounds(width, height)
                    && bottom - top > right - left && right - left < width;
        }

        boolean hasLandscapeBounds(int width, int height) {
            return hasReportedBounds(width, height) && right - left > bottom - top;
        }

        private boolean hasReportedBounds(int width, int height) {
            return letterboxed && left >= 0 && top >= 0
                    && right <= width && bottom <= height && right > left && bottom > top;
        }

        StageLayout.Bounds project(StageLayout.Bounds pane, int width, int height) {
            return StageLayout.mapMemberFill(pane, new StageLayout.Bounds(0, 0, width, height),
                    new StageLayout.Bounds(left, top, right, bottom));
        }
    }

    /** Remember the measured letterbox for the active component while its portrait canvas is applied. */
    static final class Window {
        private ActivityLayout layout;
        private float portraitAspect;

        boolean observe(ActivityLayout next, int width, int height) {
            float previousAspect = portraitAspect;
            boolean differentActivityOnLandscape = layout != null && width >= height
                    && !layout.component().equals(next.component());
            if (differentActivityOnLandscape || !next.fixedPortrait() || next.hasLandscapeBounds(width, height))
                portraitAspect = 0;
            if (next.hasPortraitBounds(width, height))
                portraitAspect = (next.right() - next.left()) / (float) (next.bottom() - next.top());
            layout = next;
            return previousAspect != portraitAspect;
        }

        void reset() {
            layout = null;
            portraitAspect = 0;
        }

        boolean isNarrowLetterbox(int width, int height, int density) {
            return layout != null && width > height && layout.hasPortraitBounds(width, height)
                    && (layout.right() - layout.left()) * 160 < NARROW_CONTENT_DP * density;
        }

        boolean hasLetterboxMargin(int paneWidth, int paneHeight) {
            return portraitAspect > 0f && paneWidth > paneHeight
                    && portraitAspect * paneHeight < paneWidth * 0.85f;
        }

        StageLayout.Bounds content(StageLayout.Bounds pane, int width, int height) {
            return layout.project(pane, width, height);
        }

        CanvasSize canvas(StageLayout.Bounds pane, int density, boolean nativePixels) {
            if (!canAdapt(pane.width(), pane.height(), density)) return null;
            int height = (int) pane.height();
            int width = (int) (height * portraitAspect);
            CanvasSize size = nativePixels
                    ? CanvasSize.nativePaneWithin(width, height, density, width, height)
                    : CanvasSize.paneWithin(width, height, density, width, height);
            return size.asPortraitCompatibility();
        }

        boolean canAdapt(float width, float height, int density) {
            int estimatedWidth = (int) ((int) height * portraitAspect);
            return width > height && estimatedWidth >= MIN_CANVAS_EDGE
                    && estimatedWidth * 160 < NARROW_CONTENT_DP * density;
        }
    }

    static boolean needsMoreHeight(int width, int density) {
        return width * 160f / 360 < density * MIN_READING_SCALE;
    }

    private PortraitCompatibility() {}
}
