package cn.paperfly.workbench;

import java.util.Objects;

/** Pure responsive layout specification for the home screen across phone, foldable and tablet form factors. */
final class HomeLayout {
    enum SizeClass { COMPACT, MEDIUM, EXPANDED }

    static final int COMPACT_MAX_WIDTH_DP = 560;
    static final int EXPANDED_MIN_WIDTH_DP = 840;
    static final int MAX_PANEL_WIDTH_DP = 1040;
    static final int PREVIEW_MIN_WIDTH_DP = 760;
    static final int SHORT_LANDSCAPE_MAX_HEIGHT_DP = 500;
    static final int TAGLINE_SP = 12;
    static final float LARGE_FONT_SCALE = 1.25f;

    final SizeClass sizeClass;
    final int panelWidthPx;
    final int horizontalPaddingDp;
    final int topPaddingDp;
    final int bottomPaddingDp;
    final int sectionGapDp;
    final int cardGapDp;
    final boolean showTagline;
    final boolean stackHeaderStatus;
    final boolean showWorkspacePreview;
    final int previewHeightDp;
    final int brandIconDp;
    final int brandTitleSp;
    final int heroPaddingDp;
    final int heroCornerRadiusDp;
    final int heroTitleSp;
    final boolean heroActionsVertical;
    final int heroIconSizeDp;
    final int heroIconSlots;
    final boolean sectionHeadingStacked;
    final int setColumns;
    final boolean compactSetCard;
    final int setIconSizeDp;
    final int setIconSlots;
    final boolean emptyCardVertical;

    private HomeLayout(
            SizeClass sizeClass,
            int panelWidthPx,
            int horizontalPaddingDp,
            int topPaddingDp,
            int bottomPaddingDp,
            int sectionGapDp,
            int cardGapDp,
            boolean showTagline,
            boolean stackHeaderStatus,
            boolean showWorkspacePreview,
            int previewHeightDp,
            int brandIconDp,
            int brandTitleSp,
            int heroPaddingDp,
            int heroCornerRadiusDp,
            int heroTitleSp,
            boolean heroActionsVertical,
            int heroIconSizeDp,
            int heroIconSlots,
            boolean sectionHeadingStacked,
            int setColumns,
            boolean compactSetCard,
            int setIconSizeDp,
            int setIconSlots,
            boolean emptyCardVertical
    ) {
        this.sizeClass = sizeClass;
        this.panelWidthPx = panelWidthPx;
        this.horizontalPaddingDp = horizontalPaddingDp;
        this.topPaddingDp = topPaddingDp;
        this.bottomPaddingDp = bottomPaddingDp;
        this.sectionGapDp = sectionGapDp;
        this.cardGapDp = cardGapDp;
        this.showTagline = showTagline;
        this.stackHeaderStatus = stackHeaderStatus;
        this.showWorkspacePreview = showWorkspacePreview;
        this.previewHeightDp = previewHeightDp;
        this.brandIconDp = brandIconDp;
        this.brandTitleSp = brandTitleSp;
        this.heroPaddingDp = heroPaddingDp;
        this.heroCornerRadiusDp = heroCornerRadiusDp;
        this.heroTitleSp = heroTitleSp;
        this.heroActionsVertical = heroActionsVertical;
        this.heroIconSizeDp = heroIconSizeDp;
        this.heroIconSlots = heroIconSlots;
        this.sectionHeadingStacked = sectionHeadingStacked;
        this.setColumns = setColumns;
        this.compactSetCard = compactSetCard;
        this.setIconSizeDp = setIconSizeDp;
        this.setIconSlots = setIconSlots;
        this.emptyCardVertical = emptyCardVertical;
    }

    static HomeLayout measure(int widthPx, int heightPx, float density) {
        return measure(widthPx, heightPx, density, 1f);
    }

    static HomeLayout measure(int widthPx, int heightPx, float density, float fontScale) {
        float safeDensity = density > 0f ? density : 1f;
        float safeFontScale = fontScale > 0f && Float.isFinite(fontScale) ? fontScale : 1f;
        int safeWidthPx = Math.max(1, widthPx);
        int safeHeightPx = Math.max(1, heightPx);
        float widthDp = safeWidthPx / safeDensity;
        float heightDp = safeHeightPx / safeDensity;
        boolean landscape = safeWidthPx >= safeHeightPx;
        boolean shortLandscape = landscape && heightDp < SHORT_LANDSCAPE_MAX_HEIGHT_DP;
        boolean largeFont = safeFontScale > LARGE_FONT_SCALE;

        SizeClass sizeClass;
        if (widthDp < COMPACT_MAX_WIDTH_DP) {
            sizeClass = SizeClass.COMPACT;
        } else if (widthDp >= EXPANDED_MIN_WIDTH_DP) {
            sizeClass = SizeClass.EXPANDED;
        } else {
            sizeClass = SizeClass.MEDIUM;
        }

        int maxPanelPx = Math.max(1, Math.round(MAX_PANEL_WIDTH_DP * safeDensity));
        int panelWidthPx = Math.min(safeWidthPx, maxPanelPx);
        float panelWidthDp = panelWidthPx / safeDensity;

        int horizontalPaddingDp;
        if (sizeClass == SizeClass.COMPACT) {
            horizontalPaddingDp = widthDp < 340f ? 14 : 16;
        } else if (sizeClass == SizeClass.MEDIUM) {
            horizontalPaddingDp = 24;
        } else {
            horizontalPaddingDp = shortLandscape ? 28 : 36;
        }

        int topPaddingDp;
        if (sizeClass == SizeClass.COMPACT) {
            topPaddingDp = 12;
        } else if (shortLandscape) {
            topPaddingDp = 14;
        } else if (sizeClass == SizeClass.MEDIUM) {
            topPaddingDp = 18;
        } else {
            topPaddingDp = 24;
        }

        int bottomPaddingDp = sizeClass == SizeClass.COMPACT ? 28 : shortLandscape ? 24 : 34;
        int sectionGapDp = sizeClass == SizeClass.COMPACT ? 22 : shortLandscape ? 20 : 28;
        int cardGapDp = sizeClass == SizeClass.COMPACT ? 12 : sizeClass == SizeClass.MEDIUM ? 14 : 16;

        boolean showWorkspacePreview = landscape && panelWidthDp >= PREVIEW_MIN_WIDTH_DP;
        int previewHeightDp = shortLandscape ? 174 : 204;

        int brandIconDp = sizeClass == SizeClass.COMPACT ? 34 : shortLandscape ? 36 : 42;
        int brandTitleSp = sizeClass == SizeClass.COMPACT ? 18 : shortLandscape ? 19 : 22;

        // Keep the title and connection state legible before reserving space for the decorative mark.
        float contentWidthDp = Math.max(0f, panelWidthDp - 2f * horizontalPaddingDp);
        // Reserve the help button, gap and three-character status. The full pill adds a dot and padding.
        float headerSpaceDp = contentWidthDp - 52 - 8 - 3 * 12 * safeFontScale;
        int markGapDp = sizeClass == SizeClass.COMPACT ? 10 : 12;
        float wordsWidthDp = headerSpaceDp - 34 - brandIconDp - markGapDp;
        float titleEm = 6.5f; // Five Chinese characters followed by the version suffix.
        boolean stackHeaderStatus = false;
        if (sizeClass == SizeClass.COMPACT && wordsWidthDp < titleEm * brandTitleSp * safeFontScale) {
            brandIconDp = 0;
            wordsWidthDp = headerSpaceDp - 12;
            int fittingSp = (int) (wordsWidthDp / (titleEm * safeFontScale));
            stackHeaderStatus = fittingSp < 14;
            brandTitleSp = Math.max(14, Math.min(brandTitleSp, fittingSp));
        }
        // Allow ten full-width characters plus one em of slack for font and pixel rounding.
        boolean showTagline = brandIconDp > 0 && wordsWidthDp >= 11 * TAGLINE_SP * safeFontScale;

        int heroPaddingDp = sizeClass == SizeClass.COMPACT ? 18 : shortLandscape ? 20 : sizeClass == SizeClass.MEDIUM ? 22 : 26;
        int heroCornerRadiusDp = sizeClass == SizeClass.COMPACT ? 22 : 24;
        int heroTitleSp = sizeClass == SizeClass.COMPACT ? 21 : shortLandscape ? 22 : sizeClass == SizeClass.MEDIUM ? 24 : 26;

        float heroWordsWidthDp = showWorkspacePreview
                ? Math.max(0f, (contentWidthDp - 2f * heroPaddingDp - 18f) * (1.08f / 2.04f))
                : Math.max(0f, contentWidthDp - 2f * heroPaddingDp);
        boolean heroActionsVertical = sizeClass == SizeClass.COMPACT || (largeFont && heroWordsWidthDp < 360f * safeFontScale);

        int heroIconSizeDp = sizeClass == SizeClass.COMPACT ? 36 : 40;
        // Reserve tray padding (20dp) and split-group frame overhead (10dp) so overflow badge never clips.
        float heroTrayInnerDp = Math.max(0f, contentWidthDp - 2f * heroPaddingDp - 30f);
        int heroIconSlots = maxIconSlots(heroTrayInnerDp, heroIconSizeDp, 8, sizeClass == SizeClass.COMPACT ? 6 : 8);

        // Keep section heading single-row on regular mobile widths, stack only on very narrow widths or large font scale.
        boolean sectionHeadingStacked = contentWidthDp < 316f || (largeFont && contentWidthDp < 340f * safeFontScale);

        int setColumns;
        if (sizeClass == SizeClass.COMPACT) {
            setColumns = 1;
        } else if (contentWidthDp >= 840f) {
            setColumns = 3;
        } else if (contentWidthDp >= 500f) {
            setColumns = 2;
        } else {
            setColumns = 1;
        }
        boolean compactSetCard = setColumns == 1;
        int setIconSizeDp = compactSetCard ? 32 : 34;
        float tileWidthDp = setColumns == 1
                ? contentWidthDp
                : Math.max(0f, (contentWidthDp - (setColumns - 1) * cardGapDp) / setColumns);
        float setStripInnerDp = compactSetCard
                ? Math.max(0f, tileWidthDp - 32f)
                : Math.max(0f, tileWidthDp - 40f - 24f);
        int setIconSlots = maxIconSlots(setStripInnerDp, setIconSizeDp, 8, compactSetCard ? 6 : 5);
        boolean emptyCardVertical = sizeClass == SizeClass.COMPACT || (largeFont && contentWidthDp < 580f);

        return new HomeLayout(
                sizeClass,
                panelWidthPx,
                horizontalPaddingDp,
                topPaddingDp,
                bottomPaddingDp,
                sectionGapDp,
                cardGapDp,
                showTagline,
                stackHeaderStatus,
                showWorkspacePreview,
                previewHeightDp,
                brandIconDp,
                brandTitleSp,
                heroPaddingDp,
                heroCornerRadiusDp,
                heroTitleSp,
                heroActionsVertical,
                heroIconSizeDp,
                heroIconSlots,
                sectionHeadingStacked,
                setColumns,
                compactSetCard,
                setIconSizeDp,
                setIconSlots,
                emptyCardVertical
        );
    }

    static int maxIconSlots(float availableWidthDp, int iconDp, int gapDp, int maxCap) {
        if (availableWidthDp <= 0f || iconDp <= 0 || maxCap <= 0) return 1;
        int fitted = (int) Math.floor((availableWidthDp + Math.max(0, gapDp)) / (iconDp + Math.max(0, gapDp)));
        return Math.max(1, Math.min(maxCap, fitted));
    }

    /** Number of real app icons to display so an overflow "+N" badge always fits inside totalSlots when needed. */
    static int visibleIcons(int totalItems, int totalSlots) {
        if (totalItems <= 0 || totalSlots <= 0) return 0;
        if (totalItems <= totalSlots) return totalItems;
        return Math.max(1, totalSlots - 1);
    }

    static int overflowCount(int totalItems, int visibleCount) {
        if (totalItems <= 0 || visibleCount < 0 || totalItems <= visibleCount) return 0;
        return totalItems - visibleCount;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof HomeLayout)) return false;
        HomeLayout that = (HomeLayout) o;
        return panelWidthPx == that.panelWidthPx
                && horizontalPaddingDp == that.horizontalPaddingDp
                && topPaddingDp == that.topPaddingDp
                && bottomPaddingDp == that.bottomPaddingDp
                && sectionGapDp == that.sectionGapDp
                && cardGapDp == that.cardGapDp
                && showTagline == that.showTagline
                && stackHeaderStatus == that.stackHeaderStatus
                && showWorkspacePreview == that.showWorkspacePreview
                && previewHeightDp == that.previewHeightDp
                && brandIconDp == that.brandIconDp
                && brandTitleSp == that.brandTitleSp
                && heroPaddingDp == that.heroPaddingDp
                && heroCornerRadiusDp == that.heroCornerRadiusDp
                && heroTitleSp == that.heroTitleSp
                && heroActionsVertical == that.heroActionsVertical
                && heroIconSizeDp == that.heroIconSizeDp
                && heroIconSlots == that.heroIconSlots
                && sectionHeadingStacked == that.sectionHeadingStacked
                && setColumns == that.setColumns
                && compactSetCard == that.compactSetCard
                && setIconSizeDp == that.setIconSizeDp
                && setIconSlots == that.setIconSlots
                && emptyCardVertical == that.emptyCardVertical
                && sizeClass == that.sizeClass;
    }

    @Override
    public int hashCode() {
        return Objects.hash(sizeClass, panelWidthPx, horizontalPaddingDp, topPaddingDp, bottomPaddingDp,
                sectionGapDp, cardGapDp, showTagline, stackHeaderStatus, showWorkspacePreview, previewHeightDp, brandIconDp,
                brandTitleSp, heroPaddingDp, heroCornerRadiusDp, heroTitleSp, heroActionsVertical,
                heroIconSizeDp, heroIconSlots, sectionHeadingStacked, setColumns, compactSetCard,
                setIconSizeDp, setIconSlots, emptyCardVertical);
    }
}
