package cn.paperfly.workbench.model;

/** Device-independent presentation preferences. Pixel positions and scroll offsets are runtime state. */
public final class WorkspaceStyle {
    public static final int CARDS_DEFAULT=0,CARDS_COMPACT=1,CARDS_ICONS=2,CARDS_CUSTOM=3;
    public static final int DEFAULT_PORTRAIT_RAIL_DP = 112;
    public static final int DEFAULT_LANDSCAPE_RAIL_DP = 190;
    public static final int DEFAULT_HORIZONTAL_RAIL_DP = 92;
    public static final int MIN_CUSTOM_SIDE_RAIL_DP = 48, MAX_CUSTOM_SIDE_RAIL_DP = 360;
    public static final int MIN_CUSTOM_HORIZONTAL_RAIL_DP = 44, MAX_CUSTOM_HORIZONTAL_RAIL_DP = 280;
    public static final float DEFAULT_MAX_RAIL_FRACTION = .19f;
    public static final float CUSTOM_MAX_RAIL_FRACTION = .45f;
    public static final float CUSTOM_MAX_HORIZONTAL_RAIL_FRACTION = .40f;
    public static final WorkspaceStyle DEFAULT = new WorkspaceStyle(
            0xff141d2b, 0xff274049, 0xff162131, DEFAULT_PORTRAIT_RAIL_DP, DEFAULT_LANDSCAPE_RAIL_DP, DEFAULT_MAX_RAIL_FRACTION,
            false, CARDS_DEFAULT, 1f, "", 0, true, true, false);
    public final int backgroundStart, backgroundMiddle, backgroundEnd;
    public final int portraitRailDp, landscapeRailDp;
    public final int customPortraitRailDp, customLandscapeRailDp;
    public final int customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp;
    public final float maxRailFraction, primaryScale, aspectRatio;
    public final int cardMode;
    public final boolean railRight, compactCards, flatRail;
    public final String backgroundUri;
    public final boolean wallpaperBackground;
    public final boolean topRailInPhonePortrait;
    public final boolean railHidden;
    public final boolean topRail;
    public enum RailEdge {
        SIDE, TOP, BOTTOM;

        public static RailEdge fromFlags(boolean top, boolean bottom) {
            if (top && bottom) throw new IllegalArgumentException("Conflicting rail positions");
            return top ? TOP : bottom ? BOTTOM : SIDE;
        }
    }
    public final RailEdge phonePortraitEdge, railEdge;

    public WorkspaceStyle(int start, int middle, int end, int portraitDp, int landscapeDp, float maxFraction) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,false,false,1f,"");
    }

    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,boolean compact,float primaryScale,String backgroundUri) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,compact,primaryScale,backgroundUri,0);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,boolean compact,float primaryScale,String backgroundUri,float aspectRatio) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,compact,primaryScale,backgroundUri,aspectRatio,false);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,boolean compact,float primaryScale,String backgroundUri,float aspectRatio,boolean wallpaperBackground) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,compact?CARDS_COMPACT:CARDS_DEFAULT,primaryScale,backgroundUri,aspectRatio,wallpaperBackground);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,boolean wallpaperBackground) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,aspectRatio,wallpaperBackground,true);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,boolean wallpaperBackground,boolean topRailInPhonePortrait) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,aspectRatio,wallpaperBackground,topRailInPhonePortrait,false);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,boolean wallpaperBackground,boolean topRailInPhonePortrait,boolean railHidden) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,aspectRatio,wallpaperBackground,topRailInPhonePortrait,railHidden,false);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,boolean wallpaperBackground,boolean topRailInPhonePortrait,boolean railHidden,boolean topRail) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,
                aspectRatio,wallpaperBackground,RailEdge.fromFlags(topRailInPhonePortrait,false),railHidden,
                RailEdge.fromFlags(topRail,false));
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,
                          boolean wallpaperBackground,RailEdge phonePortraitEdge,boolean railHidden,RailEdge railEdge) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,
                aspectRatio,wallpaperBackground,phonePortraitEdge,railHidden,railEdge,false);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,
                          boolean wallpaperBackground,RailEdge phonePortraitEdge,boolean railHidden,RailEdge railEdge,
                          boolean flatRail) {
        this(start,middle,end,portraitDp,landscapeDp,maxFraction,right,cardMode,primaryScale,backgroundUri,
                aspectRatio,wallpaperBackground,phonePortraitEdge,railHidden,railEdge,flatRail,
                portraitDp,landscapeDp,DEFAULT_HORIZONTAL_RAIL_DP,DEFAULT_HORIZONTAL_RAIL_DP);
    }
    public WorkspaceStyle(int start,int middle,int end,int portraitDp,int landscapeDp,float maxFraction,
                          boolean right,int cardMode,float primaryScale,String backgroundUri,float aspectRatio,
                          boolean wallpaperBackground,RailEdge phonePortraitEdge,boolean railHidden,RailEdge railEdge,
                          boolean flatRail,int customPortraitDp,int customLandscapeDp,
                          int customPortraitHorizontalDp,int customLandscapeHorizontalDp) {
        this.flatRail=flatRail;
        this.wallpaperBackground=wallpaperBackground;
        this.phonePortraitEdge=java.util.Objects.requireNonNull(phonePortraitEdge);
        this.railEdge=java.util.Objects.requireNonNull(railEdge);
        this.topRailInPhonePortrait=phonePortraitEdge==RailEdge.TOP;
        this.railHidden=railHidden;
        this.topRail=railEdge==RailEdge.TOP;
        if(!Float.isFinite(aspectRatio)||aspectRatio<0||aspectRatio>3)throw new IllegalArgumentException("Invalid aspect ratio");
        this.aspectRatio=aspectRatio;
        if(!Float.isFinite(primaryScale)||primaryScale<.6f||primaryScale>1f)throw new IllegalArgumentException("Invalid primary scale");
        if(cardMode<CARDS_DEFAULT||cardMode>CARDS_CUSTOM)throw new IllegalArgumentException("Invalid card mode");
        this.primaryScale=primaryScale;railRight=right;this.cardMode=cardMode;compactCards=cardMode==CARDS_COMPACT;
        this.backgroundUri=java.util.Objects.requireNonNull(backgroundUri);
        if(wallpaperBackground&&!backgroundUri.isEmpty())throw new IllegalArgumentException("Wallpaper and image are exclusive");
        if (portraitDp < 40 || portraitDp > 400 || landscapeDp < 40 || landscapeDp > 400
                || !Float.isFinite(maxFraction) || maxFraction < .1f || maxFraction > .4f)
            throw new IllegalArgumentException("Invalid rail dimensions");
        if (customPortraitDp < 40 || customPortraitDp > 400 || customLandscapeDp < 40 || customLandscapeDp > 400)
            throw new IllegalArgumentException("Invalid custom rail dimensions");
        if (customPortraitHorizontalDp < 40 || customPortraitHorizontalDp > 300
                || customLandscapeHorizontalDp < 40 || customLandscapeHorizontalDp > 300)
            throw new IllegalArgumentException("Invalid custom horizontal rail dimensions");
        backgroundStart = start; backgroundMiddle = middle; backgroundEnd = end;
        portraitRailDp = portraitDp; landscapeRailDp = landscapeDp; maxRailFraction = maxFraction;
        customPortraitRailDp = customPortraitDp; customLandscapeRailDp = customLandscapeDp;
        customPortraitHorizontalRailDp = customPortraitHorizontalDp;
        customLandscapeHorizontalRailDp = customLandscapeHorizontalDp;
    }

    public WorkspaceStyle withRailHidden(boolean value) {
        return railHidden == value ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, cardMode, primaryScale,
                backgroundUri, aspectRatio, wallpaperBackground, phonePortraitEdge, value, railEdge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withRailPosition(boolean hidden, boolean topInPhonePortrait, boolean right) {
        return withRailPosition(hidden, RailEdge.fromFlags(topInPhonePortrait, false), right, railEdge);
    }

    public WorkspaceStyle withRailPosition(boolean hidden, boolean topInPhonePortrait, boolean right, boolean top) {
        return withRailPosition(hidden, RailEdge.fromFlags(topInPhonePortrait, false), right, RailEdge.fromFlags(top, false));
    }

    public RailEdge edgeFor(boolean phonePortrait) {
        return phonePortrait ? phonePortraitEdge : railEdge;
    }

    public WorkspaceStyle withRailPosition(boolean hidden, RailEdge portraitEdge, boolean right, RailEdge edge) {
        return railHidden == hidden && phonePortraitEdge == portraitEdge && railRight == right && railEdge == edge
                ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, right, cardMode, primaryScale,
                backgroundUri, aspectRatio, wallpaperBackground, portraitEdge, hidden, edge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withCardMode(int mode) {
        return cardMode == mode ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, mode, primaryScale,
                backgroundUri, aspectRatio, wallpaperBackground, phonePortraitEdge, railHidden, railEdge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withFlatRail(boolean value) {
        return flatRail == value ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, cardMode, primaryScale,
                backgroundUri, aspectRatio, wallpaperBackground, phonePortraitEdge, railHidden, railEdge, value,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withPrimaryScale(float scale) {
        return Math.abs(primaryScale - scale) < .001f ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, cardMode, scale,
                backgroundUri, aspectRatio, wallpaperBackground, phonePortraitEdge, railHidden, railEdge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withAspectRatio(float ratio) {
        return Math.abs(aspectRatio - ratio) < .001f ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, cardMode, primaryScale,
                backgroundUri, ratio, wallpaperBackground, phonePortraitEdge, railHidden, railEdge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public WorkspaceStyle withBackground(int start, int middle, int end, String uri, boolean wallpaper) {
        String safeUri = uri == null ? "" : uri;
        return backgroundStart == start && backgroundMiddle == middle && backgroundEnd == end
                && backgroundUri.equals(safeUri) && wallpaperBackground == wallpaper
                ? this : new WorkspaceStyle(start, middle, end,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, cardMode, primaryScale,
                safeUri, aspectRatio, wallpaper, phonePortraitEdge, railHidden, railEdge, flatRail,
                customPortraitRailDp, customLandscapeRailDp, customPortraitHorizontalRailDp, customLandscapeHorizontalRailDp);
    }

    public int customRailDpFor(boolean horizontal, boolean portrait) {
        if (horizontal) return portrait ? customPortraitHorizontalRailDp : customLandscapeHorizontalRailDp;
        return portrait ? customPortraitRailDp : customLandscapeRailDp;
    }

    public static int defaultCustomRailDpFor(boolean horizontal, boolean portrait) {
        if (horizontal) return DEFAULT_HORIZONTAL_RAIL_DP;
        return portrait ? DEFAULT_PORTRAIT_RAIL_DP : DEFAULT_LANDSCAPE_RAIL_DP;
    }

    public WorkspaceStyle withCustomRailDimension(boolean horizontal, boolean portrait, int dp) {
        int nextPortrait = customPortraitRailDp;
        int nextLandscape = customLandscapeRailDp;
        int nextPortraitHorizontal = customPortraitHorizontalRailDp;
        int nextLandscapeHorizontal = customLandscapeHorizontalRailDp;
        if (horizontal) {
            int clamped = Math.max(MIN_CUSTOM_HORIZONTAL_RAIL_DP, Math.min(MAX_CUSTOM_HORIZONTAL_RAIL_DP, dp));
            if (portrait) nextPortraitHorizontal = clamped;
            else nextLandscapeHorizontal = clamped;
        } else {
            int clamped = Math.max(MIN_CUSTOM_SIDE_RAIL_DP, Math.min(MAX_CUSTOM_SIDE_RAIL_DP, dp));
            if (portrait) nextPortrait = clamped;
            else nextLandscape = clamped;
        }
        return cardMode == CARDS_CUSTOM
                && nextPortrait == customPortraitRailDp
                && nextLandscape == customLandscapeRailDp
                && nextPortraitHorizontal == customPortraitHorizontalRailDp
                && nextLandscapeHorizontal == customLandscapeHorizontalRailDp
                ? this : new WorkspaceStyle(backgroundStart, backgroundMiddle, backgroundEnd,
                portraitRailDp, landscapeRailDp, maxRailFraction, railRight, CARDS_CUSTOM, primaryScale,
                backgroundUri, aspectRatio, wallpaperBackground, phonePortraitEdge, railHidden, railEdge, flatRail,
                nextPortrait, nextLandscape, nextPortraitHorizontal, nextLandscapeHorizontal);
    }

    public int[] backgroundColors() { return new int[]{backgroundStart, backgroundMiddle, backgroundEnd}; }
}
