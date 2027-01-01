package cn.paperfly.workbench;

import cn.paperfly.workbench.model.AppPickerPreferences;

final class AppPanelGeometry {
    static final float PHONE_MAX_WIDTH_DP = 600f;
    static final float COMPACT_PANEL_WIDTH_DP = 440f;
    static final float ICON_CORNER_RATIO = 0.225f;

    private AppPanelGeometry() {}

    static float iconCornerRadiusPx(int width, int height) {
        int side = Math.min(width, height);
        return side <= 0 ? 0f : side * ICON_CORNER_RATIO;
    }

    static boolean isPhonePortrait(int safeWidth, int safeHeight, float density) {
        return density > 0f && safeHeight > safeWidth && safeWidth / density < PHONE_MAX_WIDTH_DP;
    }

    // Use the host window before system bars and IME so neither can turn a tablet into a phone.
    static boolean isPhoneLandscape(int width, int height, float density) {
        return density > 0f && height > 0 && StageLayout.isPhoneLandscape(width, height, density);
    }

    static boolean fitsInlineSearch(int panelWidth, float density, float fontScale) {
        // Keep space for the title, sort, selected count, close button and an editable field.
        return density > 0f && panelWidth >= density * (480f + 200f * Math.max(0f, fontScale - 1f));
    }

    static boolean isCompactWidth(int panelWidth, float density) {
        return density > 0f && panelWidth / density < COMPACT_PANEL_WIDTH_DP;
    }

    static int width(int safeWidth, int safeHeight, int maxWidth) {
        float fraction = safeWidth >= safeHeight ? .74f : .90f;
        return Math.max(1, Math.min(maxWidth, Math.round(safeWidth * fraction)));
    }

    static int width(int safeWidth, int safeHeight, int maxWidth, float density) {
        if (isPhonePortrait(safeWidth, safeHeight, density)) {
            return Math.max(1, Math.min(maxWidth, Math.round(safeWidth * .92f)));
        }
        return width(safeWidth, safeHeight, maxWidth);
    }

    static int height(int safeHeight, int availableHeight, int verticalMargin) {
        return height(safeHeight, availableHeight, verticalMargin, false);
    }

    static int landscapePhoneHeight(int availableHeight, int verticalMargin) {
        return Math.max(1, availableHeight - verticalMargin);
    }

    static int height(int safeHeight, int availableHeight, int verticalMargin, boolean phonePortrait) {
        float fraction = phonePortrait ? .78f : .75f;
        return Math.max(1, Math.min(Math.round(safeHeight * fraction), availableHeight - verticalMargin));
    }

    static boolean fitsHeaderEditLabel(int panelWidth, float density, float fontScale) {
        return density > 0f && panelWidth >= density * (360f + 90f * Math.max(0f, fontScale - 1f));
    }

    static int dropdownStart(int anchorLeft, int anchorRight, int width, int stageWidth, int margin, boolean rtl) {
        int end = rtl ? stageWidth - anchorLeft : anchorRight;
        return Math.max(margin, Math.min(end - width, stageWidth - width - margin));
    }

    static int dropdownTop(int anchorTop, int anchorBottom, int height, int stageHeight, int gap, int margin) {
        int below = anchorBottom + gap;
        int above = anchorTop - height - gap;
        int lastTop = stageHeight - height - margin;
        if (below > lastTop && above >= margin) return above;
        return Math.max(margin, Math.min(below, lastTop));
    }

    static int columns(int contentWidth, float density, boolean portrait) {
        return columns(contentWidth, density, portrait, AppPickerPreferences.GridDensity.STANDARD);
    }

    static int columns(int contentWidth, float density, boolean portrait, AppPickerPreferences.GridDensity gridDensity) {
        if (density <= 0f) return gridDensity == AppPickerPreferences.GridDensity.COMPACT ? 5 : 4;
        float contentDp = contentWidth / density;
        boolean compactGrid = gridDensity == AppPickerPreferences.GridDensity.COMPACT;
        if (contentDp < COMPACT_PANEL_WIDTH_DP) {
            float pitch = compactGrid ? 58f : 72f;
            int maxCols = compactGrid ? 5 : 4;
            int minCols = compactGrid ? 4 : 3;
            int cols = Math.round((float) Math.floor(contentDp / pitch));
            return Math.max(minCols, Math.min(maxCols, cols));
        }
        int pitchDp = compactGrid ? (portrait ? 72 : 76) : (portrait ? 88 : 90);
        int maxCols = compactGrid ? (portrait ? 7 : 10) : (portrait ? 6 : 8);
        return Math.max(2, Math.min(maxCols, (int) (contentDp / pitchDp)));
    }
}
