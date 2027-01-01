package io.github.androiddesktop

import android.content.Context



enum class DesktopBarDirection {
    Bottom,
    Top,
    Left,
    Right;

    val vertical: Boolean get() = this == Left || this == Right
}

enum class DesktopSurfaceStyle {
    Gaussian,
    Acrylic,
    Transparent,
    Solid,
    Liquid,
}

internal val DesktopSurfaceStyle.blurred: Boolean
    get() = this == DesktopSurfaceStyle.Gaussian || this == DesktopSurfaceStyle.Acrylic || this == DesktopSurfaceStyle.Liquid


enum class DesktopStartMenuStyle {
    Windows11,
    Tiles,
}

/**
 * 底栏布局模式。
 *
 * - [FullWidth]：整条通栏底栏（Windows 风格），宽度撑满可用区域。
 * - [SingleIsland]：单一独立悬浮岛，居中悬浮、四周留白。
 * - [DoubleIsland]：左右两座小岛（左侧系统+运行应用，右侧托盘/通知）。
 * - [TripleIsland]：左小岛 + 中间大岛（开始/启动台/运行应用）+ 右小岛。
 */
enum class DesktopBottomBarLayoutStyle {
    FullWidth,
    SingleIsland,
    DoubleIsland,
    TripleIsland,
}

/**
 * 顶栏布局模式。
 *
 * - [FullWidth]：连续贯通的一整条材质（现有视觉，默认）。
 * - [TripleSection]：左 / 中 / 右三块彼此分离的材质，中间时钟岛真正居中。
 */
enum class DesktopTopBarLayoutStyle {
    FullWidth,
    TripleSection,
    Floating,
    Framed,
}

enum class DesktopDockHoverStyle {
    Macos,
    MyDockFinder,
    ScaleOnly,
    GlowScale,
    Disabled,
}

enum class DesktopDockMinimizeEffect {
    Suck,
    Genie,
    Scale,
}

enum class DesktopDisplayMode {
    Android,
    Desktop,
}

enum class AndroidAppLaunchStyle {
    Direct,
    PseudoDirect,
}


enum class DesktopClockMode { System, Twelve, TwentyFour }

enum class DesktopWindowMode {
    Rules,
    Freeform,
}

enum class DesktopWindowTransitionStyle {
    OvershootScale,
    CenterReveal,
    VerticalReveal,
    Niri,
}

enum class DesktopWindowRestoreStyle {
    Genie,
    ContinuousScaleMove,
}

enum class DesktopWindowChromeStyle {
    Handle,
    TitleBar,
}

enum class SuperKeyStyle(val key: String) {
    Text("text"),
    Command("command"),
}

enum class DesktopChromeLaunchStyle {
    Original,
    SeamlessScale,
}

/// 桌面只有一条窗口技术路线：应用自有的 trusted VirtualDisplay 工作区。
/// 历史路线名只作为「已持久化值的一次性迁移」保留在 Rust 核心里，既不显示也不可执行。
enum class DesktopWindowRoute {
    VirtualDisplayWorkspace,
}

enum class DesktopPrivilegeChannel {
    Auto,
    ShizukuSui,
    WirelessAdb,
    Stellar,
    Root,
}


object DebugWindowRouteOverride {
    @Volatile var route: DesktopWindowRoute? = null
    @Volatile var targetPackage: String? = null

    fun clear() {
        route = null
        targetPackage = null
    }
}


enum class DesktopThemeMode {
    System,
    Light,
    Dark,
}

enum class DesktopColorSource {
    System,
    Wallpaper,
    Custom,
}

enum class DesktopLauncherPresentation {
    Fullscreen,
    Window,
}

enum class DesktopLauncherLayoutMode {
    PagedGrid,
    AlphabeticalList,
}




enum class DesktopWallpaperMode {
    BuiltIn,
    Local,
    Remote,
}

const val BUILT_IN_WALLPAPER_ID = "androiddesktop://wallpaper/default"

enum class DesktopCorner(val label: String, val key: String) {
    TopLeft("左上角", "top-left"),
    TopRight("右上角", "top-right"),
    BottomLeft("左下角", "bottom-left"),
    BottomRight("右下角", "bottom-right");

    val defaultAction get() = if (this == TopLeft) CornerAction.Overview else CornerAction.Disabled
}

enum class CornerAction(val label: String, val key: String) {
    Disabled("停用", "disabled"),
    Overview("概览", "overview"),
    Info("信息面板", "dashboard:info"),
    Drawer("应用抽屉", "dashboard:drawer"),
    Weather("天气", "dashboard:weather"),
    Settings("控制中心", "quicksettings:settings"),
    Network("无线局域网", "quicksettings:network"),
    Bluetooth("蓝牙", "quicksettings:bluetooth"),
    Audio("音频输出", "quicksettings:audio"),
    Microphone("麦克风", "quicksettings:microphone"),
    Idle("休眠管理", "quicksettings:idle"),
    Night("夜间护眼", "quicksettings:night"),
}

data class PanelAppearance(
    val contrast: Int = 10,
    val roundness: Int = 100,
    val borders: Boolean = false,
    val borderOpacity: Int = 35,
    val backgroundOpacity: Int = 100,
    val blurEnabled: Boolean = true,
    val wallpaperOnly: Boolean = false,
    val globalBlurAll: Boolean = true,
) {
    fun alpha(localPercent: Int = 100): Int =
        (255 * localPercent.coerceIn(0, 100) * backgroundOpacity.coerceIn(0, 100) + 5000) / 10000
}

data class DesktopCustomization(
    val displayMode: DesktopDisplayMode = DesktopDisplayMode.Android,
    val interfaceLanguage: DesktopLanguage = DesktopLanguage.Chinese,
    val androidLaunchStyle: AndroidAppLaunchStyle = AndroidAppLaunchStyle.Direct,
        val windowMode: DesktopWindowMode = DesktopWindowMode.Rules,
    val launchMotion: LaunchMotion = LaunchMotion(),
    val windowOpenAnimation: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.Niri,
    val windowCloseAnimation: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.Niri,
    val windowRestoreAnimation: DesktopWindowRestoreStyle = DesktopWindowRestoreStyle.Genie,
    val windowChromeStyle: DesktopWindowChromeStyle = DesktopWindowChromeStyle.Handle,
    val windowTitleBarHeightDp: Int = 44,
    val windowTitleBarBlurEnabled: Boolean = true,
    val windowTitleBarBlurRadiusDp: Int = 18,
    val windowTitleBarReflectionEnabled: Boolean = false,
    val unfocusedWindowFps: Int = 15,
    val unfocusedWindowDelaySeconds: Int = 30,
    val minimizedWindowReleaseSeconds: Int = 8,
                val windowRoute: DesktopWindowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
    val privilegeChannel: DesktopPrivilegeChannel = DesktopPrivilegeChannel.Auto,
    val themeMode: DesktopThemeMode = DesktopThemeMode.System,
    val surfaces: PanelAppearance = PanelAppearance(),
    val fonts: DesktopFonts = DesktopFonts(),
    val cursor: DesktopCursor = DesktopCursor(),
    val lockStyle: DesktopLockStyle = DesktopLockStyle.Default,
    val tabStyle: NiriTabStyle = NiriTabStyle(),
    val columnLayout: NiriColumnLayout = NiriColumnLayout(),
    val pointerFocus: PointerFocusOptions = PointerFocusOptions(),
    val focusRing: FocusRingStyle = FocusRingStyle(),
    val resizeTrigger: WindowResizeTrigger = WindowResizeTrigger(),
    val tiledDrag: NiriDragStyle = NiriDragStyle(),
    val superKeyStyle: SuperKeyStyle = SuperKeyStyle.Text,

    val colorSource: DesktopColorSource = DesktopColorSource.Custom,
    val colorScheme: DesktopColorScheme = DesktopColorScheme.Content,
    val customColorSeedArgb: Int = 0xFF6750A4.toInt(),
    val wallpaperColorSeedArgb: Int = 0xFF4E6478.toInt(),
    val wallpaperMode: DesktopWallpaperMode = DesktopWallpaperMode.BuiltIn,
    val wallpaperUris: List<String> = emptyList(),
    val wallpaperUrl: String = "",

    val wallpaperRefreshMinutes: Int = 15,
    val wallpaperCrossfadeMs: Int = 1000,
    val wallpaperTransitions: WallpaperTransitions = WallpaperTransitions(),
    val wallpaperActiveUri: String = "",
    val wallpaperRotationEnabled: Boolean = true,
    val wallpaperRotationUris: List<String> = emptyList(),
    val wallpaperDayNightEnabled: Boolean = false,
    val wallpaperDayUris: List<String> = emptyList(),
    val wallpaperNightUris: List<String> = emptyList(),
    val wallpaperDayStartHour: Int = 7,
    val wallpaperNightStartHour: Int = 19,
    /** 需求 17：壁纸渲染参数（图片 / 视频 / HTML 通用）。 */
    val wallpaperTargetFps: Int = 30,
    val wallpaperVideoNativeRate: Boolean = true,
    val wallpaperAntiAlias: Boolean = true,
    val wallpaperBlurRadiusDp: Int = 0,
    val wallpaperScaleMode: WallpaperScaleMode = WallpaperScaleMode.Crop,
    val launcherPresentation: DesktopLauncherPresentation = DesktopLauncherPresentation.Fullscreen,
    val launcherLayoutMode: DesktopLauncherLayoutMode = DesktopLauncherLayoutMode.PagedGrid,
    val launcherColumns: Int = 7,
        val launcherRows: Int = 5,
    val launcherIconSizeDp: Int = 52,
    val launcherShowLabels: Boolean = true,
    val launcherScrollBlurSuspensionEnabled: Boolean = true,
    /** 移动模式桌面图标网格的列数与行数（用户可改，默认 6 × 6）。 */
    val desktopColumns: Int = 6,
    val desktopRows: Int = 6,
    val launcherBlurRadiusDp: Int = 22,
    val launcherWindowWidthDp: Int = 980,
    val launcherWindowHeightDp: Int = 640,
    val launcherSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val dockDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val dockSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Liquid,
    val dockSizePercent: Int = 100,
        val dockOpacityPercent: Int = 100,
        val dockBlurRadiusDp: Int = 18,
    val dockOffsetDp: Int = 0,
    val dockHoverStyle: DesktopDockHoverStyle = DesktopDockHoverStyle.GlowScale,
    val dockHoverScalePercent: Int = 150,
    val dockHoverRadiusPercent: Int = 280,
    val dockHoverLiftPercent: Int = 0,
    val dockHoverGlowPercent: Int = 0,
    val dockHoverAnimationMs: Int = 85,
    val dockSeparatorThicknessDp: Int = 2,
    val dockSeparatorLengthPercent: Int = 76,
    val dockSeparatorOpacityPercent: Int = 70,
    val dockSeparatorMarginDp: Int = 5,
    val dockIconSpacingDp: Int = 10,
    val dockEdgeMarginDp: Int = 10,
    val dockIconSizeDp: Int = 58,
    val dockIconScaledSizeDp: Int = 108,
    val dockIconGlowPercent: Int = 58,
    val dockIconBackgroundGlowPercent: Int = 34,
    val dockIconBackgroundGlowColorRgb: Int = 0x9FD8FF,
    val dockReflectionPercent: Int = 0,
    val dockReflectionGapDp: Int = 2,
    val dockIdleDelayMs: Int = 600,
    val dockPreviewWidthDp: Int = 200,
    val dockPreviewHeightDp: Int = 124,
    val dockPreviewRadiusDp: Int = 20,
    val dockPreviewAnimationMs: Int = 180,
    val dockMinimizeToDock: Boolean = true,
    val dockMinimizeAnimationEnabled: Boolean = true,
    val dockMinimizeShiftSlow: Boolean = true,
    val dockMinimizeToAppIcon: Boolean = false,
    val dockMinimizeLiveRefresh: Boolean = true,
    val dockMinimizeEffect: DesktopDockMinimizeEffect = DesktopDockMinimizeEffect.Genie,
    val dockMinimizeAnimationSpeedPercent: Int = 100,
    val dockMinimizeFrameWait: Int = 2,
    val dockMinimizeIconOffsetDp: Int = 12,

        val finderEnabled: Boolean = true,
                val finderHeightDp: Int = 56,
    val finderCornerRadiusDp: Int = 32,
    val finderConnectedRadiusDp: Int = 23,
    val finderSectionGapDp: Int = 4,
    val finderSideInsetDp: Int = 12,
    val finderBlurRadiusDp: Int = 18,
    val finderOpacityPercent: Int = 100,
    val finderSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Solid,
    /** 新配置使用 Nyxuri 三段悬浮栏，已保存的全宽布局照常读取。 */
    val barWidgets: TopBarWidgets = TopBarWidgets(),
    val finderLayoutStyle: DesktopTopBarLayoutStyle = DesktopTopBarLayoutStyle.TripleSection,
    val notificationIslandBlockedPackages: List<String> = emptyList(),
    val finderShowDate: Boolean = false,
    val finderShowLunar: Boolean = true,
    val finderShowSeconds: Boolean = false,
    val finderShowBattery: Boolean = false,
    val finderShowCoreStatus: Boolean = false,
    val finderIslandAllowlistEnabled: Boolean = false,
    val finderIslandAllowedPackages: Set<String> = emptySet(),
        val keepScreenOn: Boolean = false,
    val hideSystemStatusBar: Boolean = true,
    val lockLandscape: Boolean = true,
    val highRefreshRate: Boolean = false,
    val workbenchEnabled: Boolean = true,
    val dockEnabled: Boolean = false,
    val mobileDockEnabled: Boolean = true,
    val pseudoWindowEnabled: Boolean = false,
    val navigationTakeoverEnabled: Boolean = false,
    val mobileFileSplit: Boolean = false,
    val desktopCardsEnabled: Boolean = true,
    /** 全图标纯色模式：所有应用图标改画成 Material 层级色的单色字形。 */
    val appIconShape: AppIconShape = AppIconShape.Circle,
    val menuRadiusDp: Int = 8,
    val windowRadiusDp: Int = DesktopShape.RADIUS_DP,
    val launchBackgroundBlur: Boolean = true,
    val monochromeIcons: Boolean = false,
    val contentOnlyIcons: Boolean = false,
    val iconTheme: String = "",
    val autoHideDock: Boolean = false,
    val doubleClickOpen: Boolean = false,
    val clockFormat: DesktopClockMode = DesktopClockMode.System,
    val workspaceGestures: Boolean = true,
    val resourceSampling: Boolean = false,
    val followWorkspaceMove: Boolean = true,
    val workspaceAboveFirst: Boolean = false,
    val workspaceAutoReturn: Boolean = false,
    val overviewPaper: OverviewPaper = OverviewPaper(),
    val corners: Map<DesktopCorner, CornerAction> = DesktopCorner.entries.associateWith { it.defaultAction },
    val windowSnappingEnabled: Boolean = true,
    val windowPinEnabled: Boolean = true,
    val windowAspectRatioEnabled: Boolean = true,
    val windowInteractiveResizePreview: Boolean = true,
    val windowDensityPreservedOnExpansion: Boolean = true,
    val windowFastDragTranslation: Boolean = true,
    val fastWindowRestore: Boolean = true,
    val windowTransitionStyle: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.OvershootScale,
    val chromeLaunchStyle: DesktopChromeLaunchStyle = DesktopChromeLaunchStyle.Original,

    val bottomBarEnabled: Boolean = true,
    val bottomBarDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val bottomBarSizePercent: Int = 100,
    val bottomBarOpacityPercent: Int = 82,
    val bottomBarSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    /** 底栏布局模式：全宽 / 单岛 / 双岛 / 三岛。 */
    val bottomBarLayoutStyle: DesktopBottomBarLayoutStyle = DesktopBottomBarLayoutStyle.TripleIsland,
    /** 底栏与屏幕底边的默认间距（dp），比旧版更宽松。 */
    val bottomBarBottomGapDp: Int = 18,
    val bottomBarShowClock: Boolean = true,
    val bottomBarShowSystemInfo: Boolean = true,
    val bottomBarShowRunningApps: Boolean = true,
    val startMenuStyle: DesktopStartMenuStyle = DesktopStartMenuStyle.Tiles,

    /** 需求 18：终端外观（背景不透明度 0..100 / 字号 sp / 模拟透明背景）。 */
    val terminalBackgroundOpacity: Int = 85,
    val terminalFontSizeSp: Int = 13,
    val terminalTransparentBackground: Boolean = false,
) {
    companion object {
        val Default = DesktopCustomization()
    }
}

class DesktopCustomizationStore private constructor(context: Context, private val profile: DesktopDisplayMode?) {
    constructor(context: Context) : this(context, null)
    private val appContext = context.applicationContext
    private val global = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val prefs = if (profile == null) global else modePreferences(appContext, PREFS_NAME, profile)

    /** save() 写入显示模式；单纯 load() 会迁移默认项，但不会创建这个键。 */
    internal fun hasSavedCustomization(): Boolean = global.contains(PREF_DESKTOP_DISPLAY_MODE)

    fun displayMode(): DesktopDisplayMode = enumValue(ENUM_DESKTOP_DISPLAY_MODE, PREF_DESKTOP_DISPLAY_MODE, DesktopCustomization.Default.displayMode)

    internal fun privilegeChannel(): DesktopPrivilegeChannel =
        enumValue(ENUM_PRIVILEGE_CHANNEL, PREF_PRIVILEGE_CHANNEL, DesktopCustomization.Default.privilegeChannel)

    internal fun interfaceLanguage(): DesktopLanguage {
        val code = global.getString(PREF_INTERFACE_LANGUAGE, null)
        return DesktopLanguage.entries.firstOrNull { it.code == code } ?: DesktopCustomization.Default.interfaceLanguage
    }

    internal fun clockMode(): DesktopClockMode =
        (if (profile == null) modePreferences(appContext, PREFS_NAME, displayMode()) else prefs)
            .getString(PREF_CLOCK_FORMAT, null)?.let(DesktopClockMode::valueOf) ?: DesktopClockMode.System

    fun load(): DesktopCustomization = load(displayMode())

    internal fun load(mode: DesktopDisplayMode): DesktopCustomization =
        DesktopCustomizationStore(appContext, mode).readProfile(mode)

    private fun readProfile(mode: DesktopDisplayMode): DesktopCustomization {
        migrateLegacyWindowTransitions()
        migrateDockDefaults()
        val finderCornerRadius = normalizedInt(PREF_FINDER_CORNER_RADIUS, DesktopCustomization.Default.finderCornerRadiusDp, SETTING_FINDER_CORNER_RADIUS_DP)
        val finderOpacity = prefs.getInt(PREF_FINDER_OPACITY, DesktopCustomization.Default.finderOpacityPercent).coerceIn(20, 100)
        val finderSurface = surfaceStyleValue(PREF_FINDER_SURFACE_STYLE, DesktopCustomization.Default.finderSurfaceStyle)
        val oldFinderDefaults = finderCornerRadius == 24 && finderOpacity == 88 && finderSurface == DesktopSurfaceStyle.Gaussian
        return DesktopCustomization(
        displayMode = mode,
        launchMotion = LaunchMotion.load(prefs),
        interfaceLanguage = interfaceLanguage(),
        androidLaunchStyle = enumValue(ENUM_ANDROID_LAUNCH_STYLE, PREF_ANDROID_LAUNCH_STYLE, DesktopCustomization.Default.androidLaunchStyle),
                windowMode = enumValue(ENUM_WINDOW_MODE, PREF_WINDOW_MODE, DesktopCustomization.Default.windowMode),
        windowOpenAnimation = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_OPEN_ANIMATION, DesktopCustomization.Default.windowOpenAnimation),
        windowCloseAnimation = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_CLOSE_ANIMATION, DesktopCustomization.Default.windowCloseAnimation),
        windowRestoreAnimation = enumValue(ENUM_WINDOW_RESTORE_STYLE, PREF_WINDOW_RESTORE_ANIMATION, DesktopCustomization.Default.windowRestoreAnimation),
        windowChromeStyle = enumValue(ENUM_WINDOW_CHROME_STYLE, PREF_WINDOW_CHROME_STYLE, DesktopCustomization.Default.windowChromeStyle),
        windowTitleBarHeightDp = normalizedInt(PREF_WINDOW_TITLE_BAR_HEIGHT, DesktopCustomization.Default.windowTitleBarHeightDp, SETTING_WINDOW_TITLE_BAR_HEIGHT_DP),
        windowTitleBarBlurEnabled = prefs.getBoolean(PREF_WINDOW_TITLE_BAR_BLUR_ENABLED, DesktopCustomization.Default.windowTitleBarBlurEnabled),
        windowTitleBarBlurRadiusDp = prefs.getInt(PREF_WINDOW_TITLE_BAR_BLUR_RADIUS, DesktopCustomization.Default.windowTitleBarBlurRadiusDp).coerceIn(4, 32),
        windowTitleBarReflectionEnabled = prefs.getBoolean(PREF_WINDOW_TITLE_BAR_REFLECTION_ENABLED, DesktopCustomization.Default.windowTitleBarReflectionEnabled),
        unfocusedWindowFps = prefs.getInt(PREF_UNFOCUSED_WINDOW_FPS, DesktopCustomization.Default.unfocusedWindowFps).coerceIn(5, 60),
        unfocusedWindowDelaySeconds = prefs.getInt(PREF_UNFOCUSED_WINDOW_DELAY_SECONDS, DesktopCustomization.Default.unfocusedWindowDelaySeconds).coerceIn(0, 180),
        minimizedWindowReleaseSeconds = prefs.getInt(PREF_MINIMIZED_WINDOW_RELEASE_SECONDS, DesktopCustomization.Default.minimizedWindowReleaseSeconds).coerceIn(0, 60),
                                                                                                                                                                                                                                                                windowRoute = DebugWindowRouteOverride.route ?: windowRouteValue(),
        privilegeChannel = privilegeChannel(),
        themeMode = enumValue(ENUM_THEME_MODE, PREF_THEME_MODE, DesktopCustomization.Default.themeMode),
        fonts = DesktopFonts.read(prefs),
        cursor = DesktopCursor.read(prefs),
        lockStyle = DesktopLockStyle.fromKey(prefs.getString("lock_screen_style", null)),
        tabStyle = NiriTabStyle.read(prefs),
        columnLayout = NiriColumnLayout.read(prefs),
        pointerFocus = PointerFocusOptions.read(prefs),
        focusRing = FocusRingStyle.read(prefs),
        resizeTrigger = WindowResizeTrigger.read(prefs),
        tiledDrag = NiriDragStyle.read(prefs),
        superKeyStyle = superKeyStyleValue(),
        surfaces = DesktopCustomization.Default.surfaces.run {
            PanelAppearance(
                prefs.getInt("surface_contrast", contrast),
                prefs.getInt("surface_roundness", roundness).coerceIn(0, 100),
                prefs.getBoolean("surface_borders", borders),
                prefs.getInt("surface_border_opacity", borderOpacity),
                prefs.getInt("surface_background_opacity", backgroundOpacity).coerceIn(0, 100),
                global.getBoolean("surface_blur_enabled", blurEnabled),
                global.getBoolean("surface_wallpaper_only", wallpaperOnly),
                global.getBoolean("surface_global_blur_all", globalBlurAll),
            )
        },

        colorSource = enumValue(ENUM_COLOR_SOURCE, PREF_COLOR_SOURCE, DesktopCustomization.Default.colorSource),
        colorScheme = DesktopColorScheme.fromId(prefs.getString(PREF_COLOR_SCHEME, null)),
        customColorSeedArgb = prefs.getInt(PREF_CUSTOM_COLOR_SEED, DesktopCustomization.Default.customColorSeedArgb),
        wallpaperColorSeedArgb = prefs.getInt(PREF_WALLPAPER_COLOR_SEED, DesktopCustomization.Default.wallpaperColorSeedArgb),
        wallpaperMode = enumValue(ENUM_WALLPAPER_MODE, PREF_WALLPAPER_MODE, DesktopCustomization.Default.wallpaperMode),
        wallpaperUris = wallpaperUrisValue(),
        wallpaperUrl = prefs.getString(PREF_WALLPAPER_URL, DesktopCustomization.Default.wallpaperUrl).orEmpty(),


                wallpaperRefreshMinutes = normalizedInt(PREF_WALLPAPER_REFRESH, DesktopCustomization.Default.wallpaperRefreshMinutes, SETTING_WALLPAPER_REFRESH_MINUTES),
        wallpaperCrossfadeMs = normalizedInt(PREF_WALLPAPER_CROSSFADE, DesktopCustomization.Default.wallpaperCrossfadeMs, SETTING_WALLPAPER_CROSSFADE_MS),
        wallpaperTransitions = WallpaperTransitions.load(prefs),
        wallpaperActiveUri = prefs.getString(PREF_WALLPAPER_ACTIVE_URI, DesktopCustomization.Default.wallpaperActiveUri).orEmpty(),
        wallpaperRotationEnabled = prefs.getBoolean(PREF_WALLPAPER_ROTATION_ENABLED, DesktopCustomization.Default.wallpaperRotationEnabled),
        wallpaperRotationUris = wallpaperSubsetValue(PREF_WALLPAPER_ROTATION_URIS),
        wallpaperDayNightEnabled = prefs.getBoolean(PREF_WALLPAPER_DAY_NIGHT_ENABLED, DesktopCustomization.Default.wallpaperDayNightEnabled),
        wallpaperDayUris = wallpaperSubsetValue(PREF_WALLPAPER_DAY_URIS),
        wallpaperNightUris = wallpaperSubsetValue(PREF_WALLPAPER_NIGHT_URIS),
        wallpaperDayStartHour = normalizedInt(PREF_WALLPAPER_DAY_START_HOUR, DesktopCustomization.Default.wallpaperDayStartHour, SETTING_WALLPAPER_DAY_START_HOUR),
        wallpaperNightStartHour = normalizedInt(PREF_WALLPAPER_NIGHT_START_HOUR, DesktopCustomization.Default.wallpaperNightStartHour, SETTING_WALLPAPER_NIGHT_START_HOUR),
        wallpaperVideoNativeRate = prefs.getBoolean(PREF_VIDEO_NATIVE_RATE,
            prefs.getInt(PREF_WALLPAPER_TARGET_FPS, DesktopCustomization.Default.wallpaperTargetFps) == DesktopCustomization.Default.wallpaperTargetFps),
        wallpaperTargetFps = prefs.getInt(PREF_WALLPAPER_TARGET_FPS, DesktopCustomization.Default.wallpaperTargetFps).coerceIn(1, 120),
        wallpaperAntiAlias = prefs.getBoolean(PREF_WALLPAPER_ANTI_ALIAS, DesktopCustomization.Default.wallpaperAntiAlias),
        wallpaperBlurRadiusDp = prefs.getInt(PREF_WALLPAPER_BLUR_RADIUS, DesktopCustomization.Default.wallpaperBlurRadiusDp).coerceIn(0, 40),
        wallpaperScaleMode = wallpaperScaleModeValue(),
        launcherSurfaceStyle = surfaceStyleValue(PREF_LAUNCHER_SURFACE_STYLE, DesktopCustomization.Default.launcherSurfaceStyle),
        dockSurfaceStyle = surfaceStyleValue(PREF_DOCK_SURFACE_STYLE, DesktopCustomization.Default.dockSurfaceStyle),
        finderSurfaceStyle = if (oldFinderDefaults) DesktopCustomization.Default.finderSurfaceStyle else finderSurface,
        barWidgets = TopBarWidgets.load(prefs),
        finderLayoutStyle = topBarLayoutStyleValue(),
        bottomBarSurfaceStyle = surfaceStyleValue(PREF_BOTTOM_SURFACE_STYLE, DesktopCustomization.Default.bottomBarSurfaceStyle),

        launcherPresentation = enumValue(ENUM_LAUNCHER_PRESENTATION, PREF_LAUNCHER_PRESENTATION, DesktopCustomization.Default.launcherPresentation),
        launcherLayoutMode = enumValue(ENUM_LAUNCHER_LAYOUT, PREF_LAUNCHER_LAYOUT, DesktopCustomization.Default.launcherLayoutMode),
        launcherColumns = normalizedInt(PREF_LAUNCHER_COLUMNS, DesktopCustomization.Default.launcherColumns, SETTING_LAUNCHER_COLUMNS),
                launcherRows = normalizedInt(PREF_LAUNCHER_ROWS, DesktopCustomization.Default.launcherRows, SETTING_LAUNCHER_ROWS),
        launcherIconSizeDp = normalizedInt(PREF_LAUNCHER_ICON_SIZE, DesktopCustomization.Default.launcherIconSizeDp, SETTING_LAUNCHER_ICON_SIZE_DP),
        launcherShowLabels = prefs.getBoolean(PREF_LAUNCHER_SHOW_LABELS, DesktopCustomization.Default.launcherShowLabels),
        launcherScrollBlurSuspensionEnabled = prefs.getBoolean(PREF_LAUNCHER_SCROLL_BLUR_SUSPENSION, DesktopCustomization.Default.launcherScrollBlurSuspensionEnabled),
        desktopColumns = normalizedInt(PREF_DESKTOP_COLUMNS, DesktopCustomization.Default.desktopColumns, SETTING_DESKTOP_COLUMNS),
        desktopRows = normalizedInt(PREF_DESKTOP_ROWS, DesktopCustomization.Default.desktopRows, SETTING_DESKTOP_ROWS),
        launcherBlurRadiusDp = normalizedInt(PREF_LAUNCHER_BLUR_RADIUS, DesktopCustomization.Default.launcherBlurRadiusDp, SETTING_LAUNCHER_BLUR_RADIUS_DP),
        launcherWindowWidthDp = normalizedInt(PREF_LAUNCHER_WINDOW_WIDTH, DesktopCustomization.Default.launcherWindowWidthDp, SETTING_LAUNCHER_WINDOW_WIDTH_DP),
        launcherWindowHeightDp = normalizedInt(PREF_LAUNCHER_WINDOW_HEIGHT, DesktopCustomization.Default.launcherWindowHeightDp, SETTING_LAUNCHER_WINDOW_HEIGHT_DP),
        dockDirection = enumValue(ENUM_BAR_DIRECTION, PREF_DOCK_DIRECTION, DesktopCustomization.Default.dockDirection),
        dockSizePercent = normalizedInt(PREF_DOCK_SIZE, DesktopCustomization.Default.dockSizePercent, SETTING_DOCK_SIZE_PERCENT),
                dockOpacityPercent = normalizedInt(PREF_DOCK_OPACITY, DesktopCustomization.Default.dockOpacityPercent, SETTING_DOCK_OPACITY_PERCENT),
                dockBlurRadiusDp = normalizedInt(PREF_DOCK_BLUR_RADIUS, DesktopCustomization.Default.dockBlurRadiusDp, SETTING_DOCK_BLUR_RADIUS_DP),
        dockOffsetDp = normalizedInt(PREF_DOCK_OFFSET, DesktopCustomization.Default.dockOffsetDp, SETTING_DOCK_OFFSET_DP),
        dockHoverStyle = enumValue(ENUM_DOCK_HOVER_STYLE, PREF_DOCK_HOVER_STYLE, DesktopCustomization.Default.dockHoverStyle),
        dockHoverScalePercent = normalizedInt(PREF_DOCK_HOVER_SCALE, DesktopCustomization.Default.dockHoverScalePercent, SETTING_DOCK_HOVER_SCALE_PERCENT),
        dockHoverRadiusPercent = normalizedInt(PREF_DOCK_HOVER_RADIUS, DesktopCustomization.Default.dockHoverRadiusPercent, SETTING_DOCK_HOVER_RADIUS_PERCENT),
        dockHoverLiftPercent = normalizedInt(PREF_DOCK_HOVER_LIFT, DesktopCustomization.Default.dockHoverLiftPercent, SETTING_DOCK_HOVER_LIFT_PERCENT),
        dockHoverGlowPercent = normalizedInt(PREF_DOCK_HOVER_GLOW, DesktopCustomization.Default.dockHoverGlowPercent, SETTING_DOCK_HOVER_GLOW_PERCENT),
        dockHoverAnimationMs = normalizedInt(PREF_DOCK_HOVER_ANIMATION, DesktopCustomization.Default.dockHoverAnimationMs, SETTING_DOCK_HOVER_ANIMATION_MS),
        dockSeparatorThicknessDp = normalizedInt(PREF_DOCK_SEPARATOR_THICKNESS, DesktopCustomization.Default.dockSeparatorThicknessDp, SETTING_DOCK_SEPARATOR_THICKNESS_DP),
        dockSeparatorLengthPercent = normalizedInt(PREF_DOCK_SEPARATOR_LENGTH, DesktopCustomization.Default.dockSeparatorLengthPercent, SETTING_DOCK_SEPARATOR_LENGTH_PERCENT),
        dockSeparatorOpacityPercent = normalizedInt(PREF_DOCK_SEPARATOR_OPACITY, DesktopCustomization.Default.dockSeparatorOpacityPercent, SETTING_DOCK_SEPARATOR_OPACITY_PERCENT),
        dockSeparatorMarginDp = normalizedInt(PREF_DOCK_SEPARATOR_MARGIN, DesktopCustomization.Default.dockSeparatorMarginDp, SETTING_DOCK_SEPARATOR_MARGIN_DP),
        dockIconSpacingDp = normalizedInt(PREF_DOCK_ICON_SPACING, DesktopCustomization.Default.dockIconSpacingDp, SETTING_DOCK_ICON_SPACING_DP),
        dockEdgeMarginDp = normalizedInt(PREF_DOCK_EDGE_MARGIN, DesktopCustomization.Default.dockEdgeMarginDp, SETTING_DOCK_EDGE_MARGIN_DP),
        dockIconSizeDp = normalizedInt(PREF_DOCK_ICON_SIZE, DesktopCustomization.Default.dockIconSizeDp, SETTING_DOCK_ICON_SIZE_DP),
        dockIconScaledSizeDp = normalizedInt(PREF_DOCK_ICON_SCALED_SIZE, DesktopCustomization.Default.dockIconScaledSizeDp, SETTING_DOCK_ICON_SCALED_SIZE_DP),
        dockIconGlowPercent = normalizedInt(PREF_DOCK_ICON_GLOW, DesktopCustomization.Default.dockIconGlowPercent, SETTING_DOCK_ICON_GLOW_PERCENT),
        dockIconBackgroundGlowPercent = normalizedInt(PREF_DOCK_ICON_BACKGROUND_GLOW, DesktopCustomization.Default.dockIconBackgroundGlowPercent, SETTING_DOCK_ICON_BACKGROUND_GLOW_PERCENT),
        dockIconBackgroundGlowColorRgb = normalizedInt(PREF_DOCK_ICON_BACKGROUND_GLOW_COLOR, DesktopCustomization.Default.dockIconBackgroundGlowColorRgb, SETTING_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB),
        dockReflectionPercent = normalizedInt(PREF_DOCK_REFLECTION, DesktopCustomization.Default.dockReflectionPercent, SETTING_DOCK_REFLECTION_PERCENT),
        dockReflectionGapDp = normalizedInt(PREF_DOCK_REFLECTION_GAP, DesktopCustomization.Default.dockReflectionGapDp, SETTING_DOCK_REFLECTION_GAP_DP),
        dockIdleDelayMs = normalizedInt(PREF_DOCK_IDLE_DELAY, DesktopCustomization.Default.dockIdleDelayMs, SETTING_DOCK_IDLE_DELAY_MS),
        dockPreviewWidthDp = normalizedInt(PREF_DOCK_PREVIEW_WIDTH, DesktopCustomization.Default.dockPreviewWidthDp, SETTING_DOCK_PREVIEW_WIDTH_DP),
        dockPreviewHeightDp = normalizedInt(PREF_DOCK_PREVIEW_HEIGHT, DesktopCustomization.Default.dockPreviewHeightDp, SETTING_DOCK_PREVIEW_HEIGHT_DP),
        dockPreviewRadiusDp = normalizedInt(PREF_DOCK_PREVIEW_RADIUS, DesktopCustomization.Default.dockPreviewRadiusDp, SETTING_DOCK_PREVIEW_RADIUS_DP),
        dockPreviewAnimationMs = normalizedInt(PREF_DOCK_PREVIEW_ANIMATION, DesktopCustomization.Default.dockPreviewAnimationMs, SETTING_DOCK_PREVIEW_ANIMATION_MS),
        dockMinimizeToDock = prefs.getBoolean(PREF_DOCK_MINIMIZE_TO_DOCK, DesktopCustomization.Default.dockMinimizeToDock),
        dockMinimizeAnimationEnabled = prefs.getBoolean(PREF_DOCK_MINIMIZE_ANIMATION, DesktopCustomization.Default.dockMinimizeAnimationEnabled),
        dockMinimizeShiftSlow = prefs.getBoolean(PREF_DOCK_MINIMIZE_SHIFT_SLOW, DesktopCustomization.Default.dockMinimizeShiftSlow),
        dockMinimizeToAppIcon = prefs.getBoolean(PREF_DOCK_MINIMIZE_TO_APP_ICON, DesktopCustomization.Default.dockMinimizeToAppIcon),
        dockMinimizeLiveRefresh = prefs.getBoolean(PREF_DOCK_MINIMIZE_LIVE_REFRESH, DesktopCustomization.Default.dockMinimizeLiveRefresh),
        dockMinimizeEffect = enumValue(ENUM_DOCK_MINIMIZE_EFFECT, PREF_DOCK_MINIMIZE_EFFECT, DesktopCustomization.Default.dockMinimizeEffect),
        dockMinimizeAnimationSpeedPercent = normalizedInt(PREF_DOCK_MINIMIZE_SPEED, DesktopCustomization.Default.dockMinimizeAnimationSpeedPercent, SETTING_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT),
        dockMinimizeFrameWait = normalizedInt(PREF_DOCK_MINIMIZE_FRAME_WAIT, DesktopCustomization.Default.dockMinimizeFrameWait, SETTING_DOCK_MINIMIZE_FRAME_WAIT),
        dockMinimizeIconOffsetDp = normalizedInt(PREF_DOCK_MINIMIZE_ICON_OFFSET, DesktopCustomization.Default.dockMinimizeIconOffsetDp, SETTING_DOCK_MINIMIZE_ICON_OFFSET_DP),

                finderEnabled = prefs.getBoolean(PREF_FINDER_ENABLED, DesktopCustomization.Default.finderEnabled),
                        finderHeightDp = normalizedInt(PREF_FINDER_HEIGHT, DesktopCustomization.Default.finderHeightDp, SETTING_FINDER_HEIGHT_DP),
        finderCornerRadiusDp = if (oldFinderDefaults) DesktopCustomization.Default.finderCornerRadiusDp else finderCornerRadius,
        finderConnectedRadiusDp = prefs.getInt(PREF_FINDER_CONNECTED_RADIUS, DesktopCustomization.Default.finderConnectedRadiusDp).coerceIn(0, 40),
        finderSectionGapDp = prefs.getInt(PREF_FINDER_SECTION_GAP, DesktopCustomization.Default.finderSectionGapDp).coerceIn(0, 32),
        finderSideInsetDp = prefs.getInt(PREF_FINDER_SIDE_INSET, DesktopCustomization.Default.finderSideInsetDp).coerceIn(0, 32),
        finderBlurRadiusDp = normalizedInt(PREF_FINDER_BLUR_RADIUS, DesktopCustomization.Default.finderBlurRadiusDp, SETTING_FINDER_BLUR_RADIUS_DP),
        finderOpacityPercent = if (oldFinderDefaults) DesktopCustomization.Default.finderOpacityPercent else finderOpacity,
        notificationIslandBlockedPackages = decodeWallpaperUris(prefs.getString(PREF_NOTIFICATION_ISLAND_BLOCKED, "[]").orEmpty()),
                finderShowDate = prefs.getBoolean(PREF_FINDER_DATE, DesktopCustomization.Default.finderShowDate),
        finderShowLunar = prefs.getBoolean(PREF_FINDER_LUNAR, DesktopCustomization.Default.finderShowLunar),
        finderShowSeconds = prefs.getBoolean(PREF_FINDER_SECONDS, DesktopCustomization.Default.finderShowSeconds),
        finderShowBattery = prefs.getBoolean(PREF_FINDER_BATTERY, DesktopCustomization.Default.finderShowBattery),
        finderShowCoreStatus = prefs.getBoolean(PREF_FINDER_CORE, DesktopCustomization.Default.finderShowCoreStatus),
        finderIslandAllowlistEnabled = prefs.getBoolean(PREF_FINDER_ISLAND_ALLOWLIST_ENABLED, DesktopCustomization.Default.finderIslandAllowlistEnabled),
        finderIslandAllowedPackages = prefs.getStringSet(PREF_FINDER_ISLAND_ALLOWED_PACKAGES, DesktopCustomization.Default.finderIslandAllowedPackages)?.toSet() ?: emptySet(),
                keepScreenOn = prefs.getBoolean(PREF_KEEP_SCREEN_ON, DesktopCustomization.Default.keepScreenOn),
        hideSystemStatusBar = prefs.getBoolean(PREF_HIDE_SYSTEM_STATUS_BAR, DesktopCustomization.Default.hideSystemStatusBar),
        lockLandscape = prefs.getBoolean(PREF_LOCK_LANDSCAPE, DesktopCustomization.Default.lockLandscape),
        highRefreshRate = prefs.getBoolean(PREF_HIGH_REFRESH_RATE, DesktopCustomization.Default.highRefreshRate),
        workbenchEnabled = prefs.getBoolean(PREF_WORKBENCH_ENABLED, DesktopCustomization.Default.workbenchEnabled),
        dockEnabled = prefs.getBoolean(PREF_DOCK_ENABLED, DesktopCustomization.Default.dockEnabled),
        mobileDockEnabled = prefs.getBoolean(PREF_MOBILE_DOCK_ENABLED, DesktopCustomization.Default.mobileDockEnabled),
        pseudoWindowEnabled = prefs.getBoolean(PREF_PSEUDO_WINDOW, false),
        navigationTakeoverEnabled = prefs.getBoolean(PREF_PSEUDO_WINDOW, false) && prefs.getBoolean(PREF_NAVIGATION_TAKEOVER, false),
        mobileFileSplit = prefs.getBoolean(PREF_MOBILE_FILE_SPLIT, DesktopCustomization.Default.mobileFileSplit),
        desktopCardsEnabled = prefs.getBoolean(PREF_DESKTOP_CARDS_ENABLED, true),
        appIconShape = AppIconShape.entries.firstOrNull { it.name == prefs.getString("appIconShape", null) }
            ?: AppIconShape.Circle,
        windowRadiusDp = prefs.getInt("windowRadiusDp", DesktopShape.RADIUS_DP).coerceIn(0, 40),
        launchBackgroundBlur = prefs.getBoolean("launchBackgroundBlur", true),
        menuRadiusDp = prefs.getInt("menuRadiusDp", 8).coerceIn(0, 32),
        monochromeIcons = prefs.getBoolean(PREF_MONOCHROME_ICONS, DesktopCustomization.Default.monochromeIcons),
        contentOnlyIcons = prefs.getBoolean(PREF_CONTENT_ONLY_ICONS, false),
        iconTheme = prefs.getString(PREF_ICON_THEME, "").orEmpty(),
        autoHideDock = prefs.getBoolean(PREF_AUTO_HIDE_DOCK, DesktopCustomization.Default.autoHideDock),
        doubleClickOpen = prefs.getBoolean(PREF_DOUBLE_CLICK_OPEN, DesktopCustomization.Default.doubleClickOpen),
        clockFormat = clockMode(),
        workspaceGestures = prefs.getBoolean(PREF_WORKSPACE_GESTURES, DesktopCustomization.Default.workspaceGestures),
        resourceSampling = prefs.getBoolean(PREF_RESOURCE_SAMPLING, false),
        followWorkspaceMove = prefs.getBoolean(PREF_FOLLOW_WORKSPACE_MOVE, DesktopCustomization.Default.followWorkspaceMove),
        workspaceAboveFirst = prefs.getBoolean(PREF_WORKSPACE_ABOVE_FIRST, false),
        workspaceAutoReturn = prefs.getBoolean(PREF_WORKSPACE_AUTO_RETURN, false),
        overviewPaper = OverviewPaper.load(prefs),
        corners = DesktopCorner.entries.associateWith { corner ->
            val key = prefs.getString("hot_corner_${corner.key}", null)
            CornerAction.entries.find { it.key == key } ?: when {
                corner == DesktopCorner.TopLeft && !prefs.getBoolean(PREF_OVERVIEW_CORNER, true) -> CornerAction.Disabled
                else -> corner.defaultAction
            }
        },
        windowSnappingEnabled = prefs.getBoolean(PREF_WINDOW_SNAPPING, DesktopCustomization.Default.windowSnappingEnabled),
        windowPinEnabled = prefs.getBoolean(PREF_WINDOW_PIN_ENABLED, DesktopCustomization.Default.windowPinEnabled),
        windowAspectRatioEnabled = prefs.getBoolean(PREF_WINDOW_ASPECT_RATIO_ENABLED, DesktopCustomization.Default.windowAspectRatioEnabled),
        windowInteractiveResizePreview = prefs.getBoolean(PREF_WINDOW_INTERACTIVE_RESIZE_PREVIEW, DesktopCustomization.Default.windowInteractiveResizePreview),
        windowDensityPreservedOnExpansion = prefs.getBoolean(PREF_WINDOW_DENSITY_PRESERVED_ON_EXPANSION, DesktopCustomization.Default.windowDensityPreservedOnExpansion),
        windowFastDragTranslation = prefs.getBoolean(PREF_WINDOW_FAST_DRAG_TRANSLATION, DesktopCustomization.Default.windowFastDragTranslation),
        fastWindowRestore = prefs.getBoolean(PREF_FAST_WINDOW_RESTORE, DesktopCustomization.Default.fastWindowRestore),
        windowTransitionStyle = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_TRANSITION_STYLE, DesktopCustomization.Default.windowTransitionStyle),
        chromeLaunchStyle = enumValue(ENUM_CHROME_LAUNCH_STYLE, PREF_CHROME_LAUNCH_STYLE, DesktopCustomization.Default.chromeLaunchStyle),
        bottomBarEnabled = prefs.getBoolean(PREF_BOTTOM_ENABLED, DesktopCustomization.Default.bottomBarEnabled),
        bottomBarDirection = enumValue(ENUM_BAR_DIRECTION, PREF_BOTTOM_DIRECTION, DesktopCustomization.Default.bottomBarDirection),
        bottomBarSizePercent = normalizedInt(PREF_BOTTOM_SIZE, DesktopCustomization.Default.bottomBarSizePercent, SETTING_BOTTOM_BAR_SIZE_PERCENT),
        bottomBarOpacityPercent = normalizedInt(PREF_BOTTOM_OPACITY, DesktopCustomization.Default.bottomBarOpacityPercent, SETTING_BOTTOM_BAR_OPACITY_PERCENT),
        bottomBarLayoutStyle = bottomBarLayoutStyleValue(),
        bottomBarBottomGapDp = prefs.getInt(PREF_BOTTOM_GAP, DesktopCustomization.Default.bottomBarBottomGapDp).coerceIn(0, 72),
        bottomBarShowClock = prefs.getBoolean(PREF_BOTTOM_SHOW_CLOCK, DesktopCustomization.Default.bottomBarShowClock),
        bottomBarShowSystemInfo = prefs.getBoolean(PREF_BOTTOM_SHOW_SYSTEM_INFO, DesktopCustomization.Default.bottomBarShowSystemInfo),
        bottomBarShowRunningApps = prefs.getBoolean(PREF_BOTTOM_SHOW_RUNNING_APPS, DesktopCustomization.Default.bottomBarShowRunningApps),
        startMenuStyle = enumValue(ENUM_START_MENU_STYLE, PREF_START_STYLE, DesktopCustomization.Default.startMenuStyle),
        terminalBackgroundOpacity = prefs.getInt(PREF_TERMINAL_BG_OPACITY, DesktopCustomization.Default.terminalBackgroundOpacity).coerceIn(0, 100),
        terminalFontSizeSp = prefs.getInt(PREF_TERMINAL_FONT_SIZE, DesktopCustomization.Default.terminalFontSizeSp).coerceIn(8, 28),
        terminalTransparentBackground = prefs.getBoolean(PREF_TERMINAL_TRANSPARENT, DesktopCustomization.Default.terminalTransparentBackground),
        )
    }

    private fun migrateDockDefaults() {
        if (!prefs.getBoolean("lume_separator_v2", false)) {
            val migration = prefs.edit()
            val previous = prefs.getInt(PREF_DOCK_SEPARATOR_LENGTH, 76) to prefs.getInt(PREF_DOCK_SEPARATOR_OPACITY, 70)
            if (prefs.getInt(PREF_DOCK_SEPARATOR_THICKNESS, 1) == 1 &&
                prefs.getInt(PREF_DOCK_SEPARATOR_MARGIN, 5) == 5 &&
                (previous == (56 to 36) || previous == (76 to 70))) {
                migration.remove(PREF_DOCK_SEPARATOR_THICKNESS)
            }
            migration.putBoolean("lume_separator_v2", true).apply()
        }
        if (prefs.getBoolean("lume_dock_defaults_v1", false)) return
        val changes = prefs.edit()
        fun resetGroup(vararg old: Pair<String, Int>) {
            if (old.all { (key, value) -> prefs.getInt(key, value) == value }) {
                old.forEach { (key, _) -> changes.remove(key) }
            }
        }
        resetGroup(PREF_DOCK_SIZE to 112, PREF_DOCK_ICON_SIZE to 60, PREF_DOCK_ICON_SPACING to 8,
            PREF_DOCK_OFFSET to 10, PREF_DOCK_REFLECTION to 42)
        resetGroup(PREF_DOCK_SEPARATOR_LENGTH to 56, PREF_DOCK_SEPARATOR_OPACITY to 36)
        resetGroup(PREF_DOCK_HOVER_SCALE to 200, PREF_DOCK_HOVER_RADIUS to 325,
            PREF_DOCK_HOVER_LIFT to 20, PREF_DOCK_HOVER_GLOW to 58)
        resetGroup(PREF_LAUNCHER_ICON_SIZE to 124, PREF_LAUNCHER_ROWS to 4)
        changes.putBoolean("lume_dock_defaults_v1", true).apply()
    }

    private fun migrateLegacyWindowTransitions() {
        if (prefs.getBoolean(PREF_NIRI_TRANSITION_MIGRATED, false)) return
        val open = enumValue(
            ENUM_WINDOW_TRANSITION_STYLE,
            PREF_WINDOW_OPEN_ANIMATION,
            DesktopWindowTransitionStyle.Niri,
        )
        val close = enumValue(
            ENUM_WINDOW_TRANSITION_STYLE,
            PREF_WINDOW_CLOSE_ANIMATION,
            DesktopWindowTransitionStyle.Niri,
        )
        val migratedOpen =
            if (open == DesktopWindowTransitionStyle.OvershootScale) DesktopWindowTransitionStyle.Niri else open
        val migratedClose =
            if (close == DesktopWindowTransitionStyle.OvershootScale) DesktopWindowTransitionStyle.Niri else close
        prefs.edit()
            .putString(PREF_WINDOW_OPEN_ANIMATION, migratedOpen.name)
            .putString(PREF_WINDOW_CLOSE_ANIMATION, migratedClose.name)
            .putBoolean(PREF_NIRI_TRANSITION_MIGRATED, true)
            .apply()
    }

    fun save(value: DesktopCustomization) {
        DesktopCustomizationStore(appContext, value.displayMode).writeProfile(value)
        global.edit()
            .putString(PREF_WALLPAPER_URIS, encodeWallpaperUris(value.wallpaperUris))
            .remove(LEGACY_PREF_WALLPAPER_URI)
            .putBoolean("surface_blur_enabled", value.surfaces.blurEnabled)
            .putBoolean("surface_wallpaper_only", value.surfaces.wallpaperOnly)
            .putBoolean("surface_global_blur_all", value.surfaces.globalBlurAll)
            .putString(PREF_DESKTOP_DISPLAY_MODE, value.displayMode.name)
            .putString(PREF_INTERFACE_LANGUAGE, value.interfaceLanguage.code)
            .putString(PREF_PRIVILEGE_CHANNEL, value.privilegeChannel.name)
            .apply()
    }

    private fun writeProfile(value: DesktopCustomization) {
        prefs.edit()
            .also(value.launchMotion::save)
            .putString(PREF_CLOCK_FORMAT, value.clockFormat.name)

            .putString(PREF_ANDROID_LAUNCH_STYLE, value.androidLaunchStyle.name)
                                                .putString(PREF_WINDOW_MODE, value.windowMode.name)
            .putString(PREF_WINDOW_OPEN_ANIMATION, value.windowOpenAnimation.name)
            .putString(PREF_WINDOW_CLOSE_ANIMATION, value.windowCloseAnimation.name)
            .putString(PREF_WINDOW_RESTORE_ANIMATION, value.windowRestoreAnimation.name)
            .putString(PREF_WINDOW_CHROME_STYLE, value.windowChromeStyle.name)
            .putInt(PREF_WINDOW_TITLE_BAR_HEIGHT, value.windowTitleBarHeightDp)
            .putBoolean(PREF_WINDOW_TITLE_BAR_BLUR_ENABLED, value.windowTitleBarBlurEnabled)
            .putInt(PREF_WINDOW_TITLE_BAR_BLUR_RADIUS, value.windowTitleBarBlurRadiusDp.coerceIn(4, 32))
            .putBoolean(PREF_WINDOW_TITLE_BAR_REFLECTION_ENABLED, value.windowTitleBarReflectionEnabled)
            .putInt(PREF_UNFOCUSED_WINDOW_FPS, value.unfocusedWindowFps)
            .putInt(PREF_UNFOCUSED_WINDOW_DELAY_SECONDS, value.unfocusedWindowDelaySeconds)
            .putInt(PREF_MINIMIZED_WINDOW_RELEASE_SECONDS, value.minimizedWindowReleaseSeconds)
                        .putString(PREF_WINDOW_ROUTE, value.windowRoute.name)

            .putString(PREF_THEME_MODE, value.themeMode.name)
            .also { value.fonts.write(it) }
            .also { value.cursor.write(it) }
            .putString("lock_screen_style", value.lockStyle.key)
            .also { value.tabStyle.write(it) }
            .also { value.columnLayout.write(it) }
            .also { value.pointerFocus.write(it) }
            .also { value.focusRing.write(it) }
            .also { value.resizeTrigger.write(it) }
            .also { value.tiledDrag.write(it) }
            .putString(PREF_SUPER_KEY_STYLE, value.superKeyStyle.key)
            .putInt("surface_contrast", value.surfaces.contrast)
            .putInt("surface_roundness", value.surfaces.roundness)
            .putBoolean("surface_borders", value.surfaces.borders)
            .putInt("surface_border_opacity", value.surfaces.borderOpacity)
            .putInt("surface_background_opacity", value.surfaces.backgroundOpacity)

            .putString(PREF_COLOR_SOURCE, value.colorSource.name)
            .putString(PREF_COLOR_SCHEME, value.colorScheme.id)
            .putInt(PREF_CUSTOM_COLOR_SEED, value.customColorSeedArgb)
            .putInt(PREF_WALLPAPER_COLOR_SEED, value.wallpaperColorSeedArgb)
            .putString(PREF_WALLPAPER_MODE, value.wallpaperMode.name)
            .putString(PREF_WALLPAPER_URL, value.wallpaperUrl)

            .putInt(PREF_WALLPAPER_REFRESH, value.wallpaperRefreshMinutes)
            .putInt(PREF_WALLPAPER_CROSSFADE, value.wallpaperCrossfadeMs)
            .apply { value.wallpaperTransitions.save(this) }
            .putString(PREF_WALLPAPER_ACTIVE_URI, value.wallpaperActiveUri)
            .putBoolean(PREF_WALLPAPER_ROTATION_ENABLED, value.wallpaperRotationEnabled)
            .putString(PREF_WALLPAPER_ROTATION_URIS, encodeWallpaperUris(value.wallpaperRotationUris))
            .putBoolean(PREF_WALLPAPER_DAY_NIGHT_ENABLED, value.wallpaperDayNightEnabled)
            .putString(PREF_WALLPAPER_DAY_URIS, encodeWallpaperUris(value.wallpaperDayUris))
            .putString(PREF_WALLPAPER_NIGHT_URIS, encodeWallpaperUris(value.wallpaperNightUris))
            .putInt(PREF_WALLPAPER_DAY_START_HOUR, value.wallpaperDayStartHour)
            .putInt(PREF_WALLPAPER_NIGHT_START_HOUR, value.wallpaperNightStartHour)
            .putInt(PREF_WALLPAPER_TARGET_FPS, value.wallpaperTargetFps)
            .putBoolean(PREF_VIDEO_NATIVE_RATE, value.wallpaperVideoNativeRate)
            .putBoolean(PREF_WALLPAPER_ANTI_ALIAS, value.wallpaperAntiAlias)
            .putInt(PREF_WALLPAPER_BLUR_RADIUS, value.wallpaperBlurRadiusDp)
            .putString(PREF_WALLPAPER_SCALE_MODE, value.wallpaperScaleMode.name)
            .putString(PREF_LAUNCHER_SURFACE_STYLE, value.launcherSurfaceStyle.name)
            .putString(PREF_DOCK_SURFACE_STYLE, value.dockSurfaceStyle.name)
            .putString(PREF_FINDER_SURFACE_STYLE, value.finderSurfaceStyle.name)
            .also { value.barWidgets.save(it) }
            .putString(PREF_FINDER_LAYOUT_STYLE, value.finderLayoutStyle.name)
            .putString(PREF_BOTTOM_SURFACE_STYLE, value.bottomBarSurfaceStyle.name)
            .remove(LEGACY_PREF_SURFACE_STYLE)

            .putString(PREF_LAUNCHER_PRESENTATION, value.launcherPresentation.name)
            .putString(PREF_LAUNCHER_LAYOUT, value.launcherLayoutMode.name)
            .putInt(PREF_LAUNCHER_COLUMNS, value.launcherColumns)
                        .putInt(PREF_LAUNCHER_ROWS, value.launcherRows)
            .putInt(PREF_LAUNCHER_ICON_SIZE, value.launcherIconSizeDp)
            .putBoolean(PREF_LAUNCHER_SHOW_LABELS, value.launcherShowLabels)
            .putBoolean(PREF_LAUNCHER_SCROLL_BLUR_SUSPENSION, value.launcherScrollBlurSuspensionEnabled)
            .putInt(PREF_DESKTOP_COLUMNS, value.desktopColumns)
            .putInt(PREF_DESKTOP_ROWS, value.desktopRows)
            .putInt(PREF_LAUNCHER_BLUR_RADIUS, value.launcherBlurRadiusDp)
            .putInt(PREF_LAUNCHER_WINDOW_WIDTH, value.launcherWindowWidthDp)
            .putInt(PREF_LAUNCHER_WINDOW_HEIGHT, value.launcherWindowHeightDp)
            .putString(PREF_DOCK_DIRECTION, value.dockDirection.name)

            .putInt(PREF_DOCK_SIZE, value.dockSizePercent)
                        .putInt(PREF_DOCK_OPACITY, value.dockOpacityPercent)
                        .putInt(PREF_DOCK_BLUR_RADIUS, value.dockBlurRadiusDp)
            .putInt(PREF_DOCK_OFFSET, value.dockOffsetDp)
            .putString(PREF_DOCK_HOVER_STYLE, value.dockHoverStyle.name)
            .putInt(PREF_DOCK_HOVER_SCALE, value.dockHoverScalePercent)
            .putInt(PREF_DOCK_HOVER_RADIUS, value.dockHoverRadiusPercent)
            .putInt(PREF_DOCK_HOVER_LIFT, value.dockHoverLiftPercent)
            .putInt(PREF_DOCK_HOVER_GLOW, value.dockHoverGlowPercent)
            .putInt(PREF_DOCK_HOVER_ANIMATION, value.dockHoverAnimationMs)
            .putInt(PREF_DOCK_SEPARATOR_THICKNESS, value.dockSeparatorThicknessDp)
            .putInt(PREF_DOCK_SEPARATOR_LENGTH, value.dockSeparatorLengthPercent)
            .putInt(PREF_DOCK_SEPARATOR_OPACITY, value.dockSeparatorOpacityPercent)
            .putInt(PREF_DOCK_SEPARATOR_MARGIN, value.dockSeparatorMarginDp)
            .putInt(PREF_DOCK_ICON_SPACING, value.dockIconSpacingDp)
            .putInt(PREF_DOCK_EDGE_MARGIN, value.dockEdgeMarginDp)
            .putInt(PREF_DOCK_ICON_SIZE, value.dockIconSizeDp)
            .putInt(PREF_DOCK_ICON_SCALED_SIZE, value.dockIconScaledSizeDp)
            .putInt(PREF_DOCK_ICON_GLOW, value.dockIconGlowPercent)
            .putInt(PREF_DOCK_ICON_BACKGROUND_GLOW, value.dockIconBackgroundGlowPercent)
            .putInt(PREF_DOCK_ICON_BACKGROUND_GLOW_COLOR, value.dockIconBackgroundGlowColorRgb)
            .putInt(PREF_DOCK_REFLECTION, value.dockReflectionPercent)
            .putInt(PREF_DOCK_REFLECTION_GAP, value.dockReflectionGapDp)
            .putInt(PREF_DOCK_IDLE_DELAY, value.dockIdleDelayMs)
            .putInt(PREF_DOCK_PREVIEW_WIDTH, value.dockPreviewWidthDp)
            .putInt(PREF_DOCK_PREVIEW_HEIGHT, value.dockPreviewHeightDp)
            .putInt(PREF_DOCK_PREVIEW_RADIUS, value.dockPreviewRadiusDp)
            .putInt(PREF_DOCK_PREVIEW_ANIMATION, value.dockPreviewAnimationMs)
            .putBoolean(PREF_DOCK_MINIMIZE_TO_DOCK, value.dockMinimizeToDock)
            .putBoolean(PREF_DOCK_MINIMIZE_ANIMATION, value.dockMinimizeAnimationEnabled)
            .putBoolean(PREF_DOCK_MINIMIZE_SHIFT_SLOW, value.dockMinimizeShiftSlow)
            .putBoolean(PREF_DOCK_MINIMIZE_TO_APP_ICON, value.dockMinimizeToAppIcon)
            .putBoolean(PREF_DOCK_MINIMIZE_LIVE_REFRESH, value.dockMinimizeLiveRefresh)
            .putString(PREF_DOCK_MINIMIZE_EFFECT, value.dockMinimizeEffect.name)
            .putInt(PREF_DOCK_MINIMIZE_SPEED, value.dockMinimizeAnimationSpeedPercent)
            .putInt(PREF_DOCK_MINIMIZE_FRAME_WAIT, value.dockMinimizeFrameWait)
            .putInt(PREF_DOCK_MINIMIZE_ICON_OFFSET, value.dockMinimizeIconOffsetDp)

                        .putBoolean(PREF_FINDER_ENABLED, value.finderEnabled)
            .putInt(PREF_FINDER_HEIGHT, value.finderHeightDp)
            .putInt(PREF_FINDER_CORNER_RADIUS, value.finderCornerRadiusDp)
            .putInt(PREF_FINDER_CONNECTED_RADIUS, value.finderConnectedRadiusDp.coerceIn(0, 40))
            .putInt(PREF_FINDER_SECTION_GAP, value.finderSectionGapDp.coerceIn(0, 32))
            .putInt(PREF_FINDER_SIDE_INSET, value.finderSideInsetDp.coerceIn(0, 32))
            .putInt(PREF_FINDER_BLUR_RADIUS, value.finderBlurRadiusDp)
            .putInt(PREF_FINDER_OPACITY, value.finderOpacityPercent)
            .putString(PREF_NOTIFICATION_ISLAND_BLOCKED, encodeWallpaperUris(value.notificationIslandBlockedPackages))
                        .putBoolean(PREF_FINDER_DATE, value.finderShowDate)
            .putBoolean(PREF_FINDER_LUNAR, value.finderShowLunar)
            .putBoolean(PREF_FINDER_SECONDS, value.finderShowSeconds)
            .putBoolean(PREF_FINDER_BATTERY, value.finderShowBattery)
            .putBoolean(PREF_FINDER_CORE, value.finderShowCoreStatus)
            .putBoolean(PREF_FINDER_ISLAND_ALLOWLIST_ENABLED, value.finderIslandAllowlistEnabled)
            .putStringSet(PREF_FINDER_ISLAND_ALLOWED_PACKAGES, value.finderIslandAllowedPackages)
                        .putBoolean(PREF_KEEP_SCREEN_ON, value.keepScreenOn)
            .putBoolean(PREF_HIDE_SYSTEM_STATUS_BAR, value.hideSystemStatusBar)
            .putBoolean(PREF_LOCK_LANDSCAPE, value.lockLandscape)
            .putBoolean(PREF_HIGH_REFRESH_RATE, value.highRefreshRate)
            .putBoolean(PREF_WORKBENCH_ENABLED, value.workbenchEnabled)
            .putBoolean(PREF_DOCK_ENABLED, value.dockEnabled)
            .putBoolean(PREF_MOBILE_DOCK_ENABLED, value.mobileDockEnabled)
            .putBoolean(PREF_PSEUDO_WINDOW, value.pseudoWindowEnabled)
            .putBoolean(PREF_NAVIGATION_TAKEOVER, value.pseudoWindowEnabled && value.navigationTakeoverEnabled)
            .putBoolean(PREF_MOBILE_FILE_SPLIT, value.mobileFileSplit)
            .putBoolean(PREF_DESKTOP_CARDS_ENABLED, value.desktopCardsEnabled)
            .putString("appIconShape", value.appIconShape.name)
            .putInt("windowRadiusDp", value.windowRadiusDp)
            .putBoolean("launchBackgroundBlur", value.launchBackgroundBlur)
            .putInt("menuRadiusDp", value.menuRadiusDp)
            .putBoolean(PREF_MONOCHROME_ICONS, value.monochromeIcons)
            .putBoolean(PREF_CONTENT_ONLY_ICONS, value.contentOnlyIcons)
            .putString(PREF_ICON_THEME, value.iconTheme)
            .putBoolean(PREF_AUTO_HIDE_DOCK, value.autoHideDock)
            .putBoolean(PREF_DOUBLE_CLICK_OPEN, value.doubleClickOpen)

            .putBoolean(PREF_WORKSPACE_GESTURES, value.workspaceGestures)
            .putBoolean(PREF_RESOURCE_SAMPLING, value.resourceSampling)
            .putBoolean(PREF_FOLLOW_WORKSPACE_MOVE, value.followWorkspaceMove)
            .putBoolean(PREF_WORKSPACE_ABOVE_FIRST, value.workspaceAboveFirst)
            .putBoolean(PREF_WORKSPACE_AUTO_RETURN, value.workspaceAutoReturn)
            .apply { value.overviewPaper.save(this) }
            .apply {
                for ((corner, action) in value.corners) putString("hot_corner_${corner.key}", action.key)
            }
            .putBoolean(PREF_WINDOW_SNAPPING, value.windowSnappingEnabled)
            .putBoolean(PREF_WINDOW_PIN_ENABLED, value.windowPinEnabled)
            .putBoolean(PREF_WINDOW_ASPECT_RATIO_ENABLED, value.windowAspectRatioEnabled)
            .putBoolean(PREF_WINDOW_INTERACTIVE_RESIZE_PREVIEW, value.windowInteractiveResizePreview)
            .putBoolean(PREF_WINDOW_DENSITY_PRESERVED_ON_EXPANSION, value.windowDensityPreservedOnExpansion)
            .putBoolean(PREF_WINDOW_FAST_DRAG_TRANSLATION, value.windowFastDragTranslation)
            .putBoolean(PREF_FAST_WINDOW_RESTORE, value.fastWindowRestore)
            .putString(PREF_WINDOW_TRANSITION_STYLE, value.windowTransitionStyle.name)
            .putString(PREF_CHROME_LAUNCH_STYLE, value.chromeLaunchStyle.name)
            .putBoolean(PREF_BOTTOM_ENABLED, value.bottomBarEnabled)

            .putString(PREF_BOTTOM_DIRECTION, value.bottomBarDirection.name)
            .putInt(PREF_BOTTOM_SIZE, value.bottomBarSizePercent)
            .putInt(PREF_BOTTOM_OPACITY, value.bottomBarOpacityPercent)
            .putString(PREF_BOTTOM_LAYOUT_STYLE, value.bottomBarLayoutStyle.name)
            .putInt(PREF_BOTTOM_GAP, value.bottomBarBottomGapDp)
            .putBoolean(PREF_BOTTOM_SHOW_CLOCK, value.bottomBarShowClock)
            .putBoolean(PREF_BOTTOM_SHOW_SYSTEM_INFO, value.bottomBarShowSystemInfo)
            .putBoolean(PREF_BOTTOM_SHOW_RUNNING_APPS, value.bottomBarShowRunningApps)
            .putString(PREF_START_STYLE, value.startMenuStyle.name)
            .putInt(PREF_TERMINAL_BG_OPACITY, value.terminalBackgroundOpacity)
            .putInt(PREF_TERMINAL_FONT_SIZE, value.terminalFontSizeSp)
            .putBoolean(PREF_TERMINAL_TRANSPARENT, value.terminalTransparentBackground)
            .apply()
    }

    fun reset(): DesktopCustomization {
        val mode = displayMode()
        eightbitlab.com.blurview.StudioProfile.prefs(appContext).edit().clear()
            .putBoolean("mode_initialized", true).apply()
        return DesktopCustomization.Default.copy(displayMode = mode, interfaceLanguage = interfaceLanguage(),
            privilegeChannel = privilegeChannel()).also(::save)
    }

        private fun normalizedInt(key: String, fallback: Int, setting: Int): Int =
        DesktopCoreNative.normalizeCustomizationInt(setting, prefs.getInt(key, fallback))

    fun normalizedLauncherWindowSize(widthDp: Int, heightDp: Int): Pair<Int, Int> =
        DesktopCoreNative.normalizeCustomizationInt(SETTING_LAUNCHER_WINDOW_WIDTH_DP, widthDp) to
            DesktopCoreNative.normalizeCustomizationInt(SETTING_LAUNCHER_WINDOW_HEIGHT_DP, heightDp)

    private fun wallpaperSubsetValue(key: String): List<String> {
        val stored = prefs.getString(key, null) ?: return wallpaperUrisValue()
        return decodeWallpaperUris(stored)
    }

    private fun wallpaperUrisValue(): List<String> {
        val stored = global.getString(PREF_WALLPAPER_URIS, null)
        if (global.getBoolean("shared_gallery_migrated", false)) return stored?.let(::decodeWallpaperUris).orEmpty()
        val images = linkedSetOf<String>()
        for (source in listOf(global) + DesktopDisplayMode.entries.map {
            appContext.getSharedPreferences("$PREFS_NAME.${it.name}", Context.MODE_PRIVATE)
        }) {
            source.getString(PREF_WALLPAPER_URIS, null)?.let { images.addAll(decodeWallpaperUris(it)) }
            source.getString(LEGACY_PREF_WALLPAPER_URI, null)?.trim()?.takeIf(String::isNotEmpty)?.let(images::add)
        }
        global.edit().putString(PREF_WALLPAPER_URIS, encodeWallpaperUris(images.toList()))
            .putBoolean("shared_gallery_migrated", true).apply()
        return images.toList()
    }

        private fun decodeWallpaperUris(encoded: String): List<String> =
        DesktopCoreNative.wallpaperUrisDecode(encoded).toList()

    private fun encodeWallpaperUris(uris: List<String>): String =
        DesktopCoreNative.wallpaperUrisEncode(uris.toTypedArray())


            private fun windowRouteValue(): DesktopWindowRoute {
        val stored = prefs.getString(PREF_WINDOW_ROUTE, DesktopCustomization.Default.windowRoute.name).orEmpty()
        val routeId = DesktopCoreNative.windowRouteStorageV1ToCurrentId(stored)
        val route = DesktopWindowRoute.entries[routeId]
        if (stored != route.name) {
            check(prefs.edit().putString(PREF_WINDOW_ROUTE, route.name).commit()) {
                "Failed to persist migrated window route"
            }
        }
        return route
    }

    private fun surfaceStyleValue(key: String, fallback: DesktopSurfaceStyle): DesktopSurfaceStyle {
        val migratedDefault = prefs.getString(LEGACY_PREF_SURFACE_STYLE, fallback.name).orEmpty()
        val stored = prefs.getString(key, migratedDefault).orEmpty()
        val normalized = DesktopSurfaceStyle.entries[
            DesktopCoreNative.customizationEnumCurrentId(ENUM_SURFACE_STYLE, stored)
        ]
        if (!prefs.contains(key) || stored != normalized.name) {
            prefs.edit().putString(key, normalized.name).apply()
        }
        return normalized
    }

    /**
     * 底栏布局模式解析。该枚举只属于 Kotlin 侧展示层，不进 Rust 核心枚举表，
     * 因此这里直接按名字匹配并回退到默认值，避免旧版存储值导致崩溃。
     */
    private fun bottomBarLayoutStyleValue(): DesktopBottomBarLayoutStyle {
        val stored = prefs.getString(
            PREF_BOTTOM_LAYOUT_STYLE,
            DesktopCustomization.Default.bottomBarLayoutStyle.name,
        ).orEmpty()
        val normalized = DesktopBottomBarLayoutStyle.entries.firstOrNull { it.name == stored }
            ?: DesktopCustomization.Default.bottomBarLayoutStyle
        if (stored != normalized.name) {
            prefs.edit().putString(PREF_BOTTOM_LAYOUT_STYLE, normalized.name).apply()
        }
        return normalized
    }

    /** 按已保存的布局名恢复顶栏。 */
    private fun topBarLayoutStyleValue(): DesktopTopBarLayoutStyle {
        val stored = prefs.getString(
            PREF_FINDER_LAYOUT_STYLE,
            DesktopCustomization.Default.finderLayoutStyle.name,
        ).orEmpty()
        val normalized = DesktopTopBarLayoutStyle.entries.firstOrNull { it.name == stored }
            ?: DesktopCustomization.Default.finderLayoutStyle
        if (stored != normalized.name) {
            prefs.edit().putString(PREF_FINDER_LAYOUT_STYLE, normalized.name).apply()
        }
        return normalized
    }

    private fun superKeyStyleValue(): SuperKeyStyle {
        val stored = prefs.getString(PREF_SUPER_KEY_STYLE, SuperKeyStyle.Text.key).orEmpty()
        return SuperKeyStyle.entries.firstOrNull { it.key == stored } ?: SuperKeyStyle.Text
    }

    /** 壁纸缩放方式解析；同样只属 Kotlin 展示层，按名字匹配并回退默认。 */
    private fun wallpaperScaleModeValue(): WallpaperScaleMode {
        val stored = prefs.getString(
            PREF_WALLPAPER_SCALE_MODE,
            DesktopCustomization.Default.wallpaperScaleMode.name,
        ).orEmpty()
        return WallpaperScaleMode.parse(stored) ?: DesktopCustomization.Default.wallpaperScaleMode
    }
        private inline fun <reified T : Enum<T>> enumValue(setting: Int, key: String, fallback: T): T {
        val source = if (key == PREF_PRIVILEGE_CHANNEL || key == PREF_DESKTOP_DISPLAY_MODE) global else prefs
        val stored = source.getString(key, fallback.name).orEmpty()
        val normalized = enumValues<T>()[DesktopCoreNative.customizationEnumCurrentId(setting, stored)]
        if (stored != normalized.name) {
            source.edit().putString(key, normalized.name).apply()
        }
        return normalized
    }



                private companion object {
        const val ENUM_WINDOW_MODE = 0
        const val ENUM_PRIVILEGE_CHANNEL = 1
        const val ENUM_THEME_MODE = 2
        const val ENUM_COLOR_SOURCE = 3
        const val ENUM_WALLPAPER_MODE = 4
        const val ENUM_LAUNCHER_PRESENTATION = 5
        const val ENUM_LAUNCHER_LAYOUT = 6
        const val ENUM_BAR_DIRECTION = 7
        const val ENUM_SURFACE_STYLE = 8
        const val ENUM_DOCK_HOVER_STYLE = 9
        const val ENUM_START_MENU_STYLE = 10
        const val ENUM_WINDOW_TRANSITION_STYLE = 11
        const val ENUM_WINDOW_RESTORE_STYLE = 12
        const val ENUM_CHROME_LAUNCH_STYLE = 13
        const val ENUM_DESKTOP_DISPLAY_MODE = 14
        const val ENUM_ANDROID_LAUNCH_STYLE = 15
        const val ENUM_WINDOW_CHROME_STYLE = 16
        const val ENUM_DOCK_MINIMIZE_EFFECT = 17

        const val SETTING_WALLPAPER_REFRESH_MINUTES = 0

        const val SETTING_WALLPAPER_CROSSFADE_MS = 1
        const val SETTING_LAUNCHER_COLUMNS = 2
        const val SETTING_LAUNCHER_ROWS = 3
        const val SETTING_LAUNCHER_BLUR_RADIUS_DP = 4
        const val SETTING_DOCK_SIZE_PERCENT = 5
        const val SETTING_DOCK_OPACITY_PERCENT = 6
                const val SETTING_DOCK_OFFSET_DP = 7
        const val SETTING_FINDER_HEIGHT_DP = 8
                const val SETTING_BOTTOM_BAR_SIZE_PERCENT = 10
        const val SETTING_BOTTOM_BAR_OPACITY_PERCENT = 11
                const val SETTING_DOCK_BLUR_RADIUS_DP = 12
        const val SETTING_FINDER_BLUR_RADIUS_DP = 13
        const val SETTING_DOCK_HOVER_SCALE_PERCENT = 14
        const val SETTING_DOCK_HOVER_RADIUS_PERCENT = 15
        const val SETTING_DOCK_HOVER_LIFT_PERCENT = 16
        const val SETTING_DOCK_HOVER_GLOW_PERCENT = 17
        const val SETTING_DOCK_HOVER_ANIMATION_MS = 18
        const val SETTING_DOCK_SEPARATOR_THICKNESS_DP = 19
        const val SETTING_DOCK_SEPARATOR_LENGTH_PERCENT = 20
        const val SETTING_DOCK_SEPARATOR_OPACITY_PERCENT = 21
        const val SETTING_DOCK_SEPARATOR_MARGIN_DP = 22
        const val SETTING_FINDER_CORNER_RADIUS_DP = 23
        const val SETTING_LAUNCHER_WINDOW_WIDTH_DP = 24
        const val SETTING_LAUNCHER_WINDOW_HEIGHT_DP = 25
        const val SETTING_WALLPAPER_DAY_START_HOUR = 26
        const val SETTING_WALLPAPER_NIGHT_START_HOUR = 27
        const val SETTING_WINDOW_TITLE_BAR_HEIGHT_DP = 28
        const val SETTING_DOCK_ICON_SPACING_DP = 29
        const val SETTING_DOCK_EDGE_MARGIN_DP = 30
        const val SETTING_DOCK_ICON_SIZE_DP = 31
        const val SETTING_DOCK_ICON_SCALED_SIZE_DP = 32
        const val SETTING_DOCK_ICON_GLOW_PERCENT = 33
        const val SETTING_DOCK_ICON_BACKGROUND_GLOW_PERCENT = 34
        const val SETTING_DOCK_REFLECTION_PERCENT = 35
        const val SETTING_DOCK_REFLECTION_GAP_DP = 36
        const val SETTING_DOCK_ICON_BACKGROUND_GLOW_COLOR_RGB = 37
        const val SETTING_DOCK_IDLE_DELAY_MS = 38
        const val SETTING_DOCK_PREVIEW_WIDTH_DP = 39
        const val SETTING_DOCK_PREVIEW_HEIGHT_DP = 40
        const val SETTING_DOCK_PREVIEW_RADIUS_DP = 41
        const val SETTING_DOCK_PREVIEW_ANIMATION_MS = 42
        const val SETTING_DOCK_MINIMIZE_ANIMATION_SPEED_PERCENT = 43
        const val SETTING_DOCK_MINIMIZE_FRAME_WAIT = 44
        const val SETTING_DOCK_MINIMIZE_ICON_OFFSET_DP = 45
        const val SETTING_DESKTOP_COLUMNS = 46
        const val SETTING_DESKTOP_ROWS = 47
        const val SETTING_LAUNCHER_ICON_SIZE_DP = 48


                const val PREFS_NAME = "androiddesktop.customization.v1"


        const val PREF_DESKTOP_DISPLAY_MODE = "desktop_display_mode"
        const val PREF_INTERFACE_LANGUAGE = "interface_language"
        const val PREF_ANDROID_LAUNCH_STYLE = "android_launch_style"
                                const val PREF_WINDOW_MODE = "window_mode"
        const val PREF_WINDOW_OPEN_ANIMATION = "window_open_animation"
        const val PREF_WINDOW_CLOSE_ANIMATION = "window_close_animation"
        const val PREF_NIRI_TRANSITION_MIGRATED = "window_transition_niri_default_migrated"
        const val PREF_WINDOW_RESTORE_ANIMATION = "window_restore_animation"
        const val PREF_WINDOW_CHROME_STYLE = "window_chrome_style"
        const val PREF_WINDOW_TITLE_BAR_HEIGHT = "window_title_bar_height_dp"
        const val PREF_WINDOW_TITLE_BAR_BLUR_ENABLED = "window_title_bar_blur_enabled"
        const val PREF_WINDOW_TITLE_BAR_BLUR_RADIUS = "window_title_bar_blur_radius_dp"
        const val PREF_WINDOW_TITLE_BAR_REFLECTION_ENABLED = "window_title_bar_reflection_enabled"
        const val PREF_UNFOCUSED_WINDOW_FPS = "unfocused_window_fps"
        const val PREF_UNFOCUSED_WINDOW_DELAY_SECONDS = "unfocused_window_delay_seconds"
        const val PREF_MINIMIZED_WINDOW_RELEASE_SECONDS = "minimized_window_release_seconds"
                const val PREF_WINDOW_ROUTE = "window_route"
        const val PREF_PRIVILEGE_CHANNEL = "privilege_channel"
        const val PREF_THEME_MODE = "theme_mode"

        const val PREF_COLOR_SOURCE = "color_source"
        const val PREF_COLOR_SCHEME = "material_color_scheme"
        const val PREF_CUSTOM_COLOR_SEED = "custom_color_seed_argb"
        const val PREF_WALLPAPER_COLOR_SEED = "wallpaper_color_seed_argb"
        const val PREF_WALLPAPER_MODE = "wallpaper_mode"
        const val PREF_WALLPAPER_URIS = "wallpaper_uris_json"
        const val LEGACY_PREF_WALLPAPER_URI = "wallpaper_uri"
        const val PREF_WALLPAPER_URL = "wallpaper_url"
        const val PREF_WALLPAPER_REFRESH = "wallpaper_refresh_minutes"
        const val PREF_WALLPAPER_CROSSFADE = "wallpaper_crossfade_ms"
        const val PREF_WALLPAPER_ACTIVE_URI = "wallpaper_active_uri"
        const val PREF_WALLPAPER_ROTATION_ENABLED = "wallpaper_rotation_enabled"
        const val PREF_WALLPAPER_ROTATION_URIS = "wallpaper_rotation_uris_json"
        const val PREF_WALLPAPER_DAY_NIGHT_ENABLED = "wallpaper_day_night_enabled"
        const val PREF_WALLPAPER_DAY_URIS = "wallpaper_day_uris_json"
        const val PREF_WALLPAPER_NIGHT_URIS = "wallpaper_night_uris_json"
        const val PREF_WALLPAPER_DAY_START_HOUR = "wallpaper_day_start_hour"
        const val PREF_WALLPAPER_NIGHT_START_HOUR = "wallpaper_night_start_hour"
        const val PREF_VIDEO_NATIVE_RATE = "wallpaper_video_native_rate"
        const val PREF_WALLPAPER_TARGET_FPS = "wallpaper_target_fps"
        const val PREF_WALLPAPER_ANTI_ALIAS = "wallpaper_anti_alias"
        const val PREF_WALLPAPER_BLUR_RADIUS = "wallpaper_blur_radius_dp"
        const val PREF_WALLPAPER_SCALE_MODE = "wallpaper_scale_mode"
        const val LEGACY_PREF_SURFACE_STYLE = "surface_style"
        const val PREF_LAUNCHER_SURFACE_STYLE = "launcher_surface_style"
        const val PREF_DOCK_SURFACE_STYLE = "dock_surface_style"
        const val PREF_FINDER_SURFACE_STYLE = "finder_surface_style"
        const val PREF_FINDER_LAYOUT_STYLE = "finder_layout_style"
        const val PREF_BOTTOM_SURFACE_STYLE = "bottom_bar_surface_style"

        const val PREF_LAUNCHER_PRESENTATION = "launcher_presentation"
        const val PREF_LAUNCHER_LAYOUT = "launcher_layout"
        const val PREF_LAUNCHER_COLUMNS = "launcher_columns"
                const val PREF_LAUNCHER_ROWS = "launcher_rows"
        const val PREF_LAUNCHER_ICON_SIZE = "launcher_icon_size_dp"
        const val PREF_LAUNCHER_SHOW_LABELS = "launcher_show_labels"
        const val PREF_LAUNCHER_SCROLL_BLUR_SUSPENSION = "launcher_scroll_blur_suspension"
        const val PREF_DESKTOP_COLUMNS = "desktop_columns"
        const val PREF_DESKTOP_ROWS = "desktop_rows"
        const val PREF_LAUNCHER_BLUR_RADIUS = "launcher_blur_radius_dp"
        const val PREF_LAUNCHER_WINDOW_WIDTH = "launcher_window_width_dp"
        const val PREF_LAUNCHER_WINDOW_HEIGHT = "launcher_window_height_dp"
        const val PREF_DOCK_DIRECTION = "dock_direction"

        const val PREF_DOCK_SIZE = "dock_size_percent"
                const val PREF_DOCK_OPACITY = "dock_opacity_percent"
                const val PREF_DOCK_BLUR_RADIUS = "dock_blur_radius_dp"
        const val PREF_DOCK_OFFSET = "dock_offset_dp"
        const val PREF_DOCK_HOVER_STYLE = "dock_hover_style"
        const val PREF_DOCK_HOVER_SCALE = "dock_hover_scale_percent"
        const val PREF_DOCK_HOVER_RADIUS = "dock_hover_radius_percent"
        const val PREF_DOCK_HOVER_LIFT = "dock_hover_lift_percent"
        const val PREF_DOCK_HOVER_GLOW = "dock_hover_glow_percent"
        const val PREF_DOCK_HOVER_ANIMATION = "dock_hover_animation_ms"
        const val PREF_DOCK_SEPARATOR_THICKNESS = "dock_separator_thickness_dp"
        const val PREF_DOCK_SEPARATOR_LENGTH = "dock_separator_length_percent"
        const val PREF_DOCK_SEPARATOR_OPACITY = "dock_separator_opacity_percent"
        const val PREF_DOCK_SEPARATOR_MARGIN = "dock_separator_margin_dp"
        const val PREF_DOCK_ICON_SPACING = "dock_icon_spacing_dp"
        const val PREF_DOCK_EDGE_MARGIN = "dock_edge_margin_dp"
        const val PREF_DOCK_ICON_SIZE = "dock_icon_size_dp"
        const val PREF_DOCK_ICON_SCALED_SIZE = "dock_icon_scaled_size_dp"
        const val PREF_DOCK_ICON_GLOW = "dock_icon_glow_percent"
        const val PREF_DOCK_ICON_BACKGROUND_GLOW = "dock_icon_background_glow_percent"
        const val PREF_DOCK_ICON_BACKGROUND_GLOW_COLOR = "dock_icon_background_glow_color_rgb"
        const val PREF_DOCK_REFLECTION = "dock_reflection_percent"
        const val PREF_DOCK_REFLECTION_GAP = "dock_reflection_gap_dp"
        const val PREF_DOCK_IDLE_DELAY = "dock_idle_delay_ms"
        const val PREF_DOCK_PREVIEW_WIDTH = "dock_preview_width_dp"
        const val PREF_DOCK_PREVIEW_HEIGHT = "dock_preview_height_dp"
        const val PREF_DOCK_PREVIEW_RADIUS = "dock_preview_radius_dp"
        const val PREF_DOCK_PREVIEW_ANIMATION = "dock_preview_animation_ms"
        const val PREF_DOCK_MINIMIZE_TO_DOCK = "dock_minimize_to_dock"
        const val PREF_DOCK_MINIMIZE_ANIMATION = "dock_minimize_animation_enabled"
        const val PREF_DOCK_MINIMIZE_SHIFT_SLOW = "dock_minimize_shift_slow"
        const val PREF_DOCK_MINIMIZE_TO_APP_ICON = "dock_minimize_to_app_icon"
        const val PREF_DOCK_MINIMIZE_LIVE_REFRESH = "dock_minimize_live_refresh"
        const val PREF_DOCK_MINIMIZE_EFFECT = "dock_minimize_effect"
        const val PREF_DOCK_MINIMIZE_SPEED = "dock_minimize_speed_percent"
        const val PREF_DOCK_MINIMIZE_FRAME_WAIT = "dock_minimize_frame_wait"
        const val PREF_DOCK_MINIMIZE_ICON_OFFSET = "dock_minimize_icon_offset_dp"

                const val PREF_FINDER_ENABLED = "finder_enabled"
        const val PREF_FINDER_HEIGHT = "finder_height_dp"
        const val PREF_FINDER_CORNER_RADIUS = "finder_corner_radius_dp"
        const val PREF_FINDER_CONNECTED_RADIUS = "finder_connected_radius_dp"
        const val PREF_FINDER_SECTION_GAP = "finder_section_gap_dp"
        const val PREF_FINDER_SIDE_INSET = "finder_side_inset_dp"
        const val PREF_FINDER_BLUR_RADIUS = "finder_blur_radius_dp"
        const val PREF_FINDER_OPACITY = "finder_opacity_percent"
        const val PREF_NOTIFICATION_ISLAND_BLOCKED = "notification_island_blocked_json"
                const val PREF_FINDER_DATE = "finder_show_date"
        const val PREF_FINDER_LUNAR = "finder_show_lunar"
        const val PREF_FINDER_SECONDS = "finder_show_seconds"
        const val PREF_FINDER_BATTERY = "finder_show_battery"
        const val PREF_FINDER_CORE = "finder_show_core_status"
        const val PREF_FINDER_ISLAND_ALLOWLIST_ENABLED = "finder_island_allowlist_enabled"
        const val PREF_FINDER_ISLAND_ALLOWED_PACKAGES = "finder_island_allowed_packages"
                const val PREF_KEEP_SCREEN_ON = "keep_screen_on"
        const val PREF_HIDE_SYSTEM_STATUS_BAR = "hide_system_status_bar"
        const val PREF_LOCK_LANDSCAPE = "lock_landscape"
        const val PREF_HIGH_REFRESH_RATE = "high_refresh_rate"
        const val PREF_WORKBENCH_ENABLED = "workbench_enabled"
        const val PREF_DOCK_ENABLED = "dock_enabled"
        const val PREF_MOBILE_DOCK_ENABLED = "mobile_dock_enabled"
        const val PREF_PSEUDO_WINDOW = "mobile_pseudo_window"
        const val PREF_NAVIGATION_TAKEOVER = "mobile_navigation_takeover"
        const val PREF_MOBILE_FILE_SPLIT = "mobile_file_split"
        const val PREF_DESKTOP_CARDS_ENABLED = "desktop_cards_enabled"
        const val PREF_MONOCHROME_ICONS = "monochrome_icons"
        const val PREF_CONTENT_ONLY_ICONS = "content_only_icons"
        const val PREF_ICON_THEME = "icon_theme"
        const val PREF_AUTO_HIDE_DOCK = "auto_hide_dock"
        const val PREF_DOUBLE_CLICK_OPEN = "double_click_open"
        const val PREF_CLOCK_FORMAT = "desktop_clock_format"
        const val PREF_WORKSPACE_GESTURES = "workspace_gestures"
        const val PREF_RESOURCE_SAMPLING = "shell_resource_sampling"
        const val PREF_FOLLOW_WORKSPACE_MOVE = "follow_workspace_move"
        const val PREF_WORKSPACE_ABOVE_FIRST = "empty_workspace_above_first"
        const val PREF_WORKSPACE_AUTO_RETURN = "workspace_auto_back_and_forth"
        const val PREF_OVERVIEW_CORNER = "overview_hot_corner"
        const val PREF_WINDOW_SNAPPING = "window_snapping_enabled"
        const val PREF_WINDOW_PIN_ENABLED = "window_pin_enabled"
        const val PREF_WINDOW_ASPECT_RATIO_ENABLED = "window_aspect_ratio_enabled"
        const val PREF_WINDOW_INTERACTIVE_RESIZE_PREVIEW = "window_interactive_resize_preview"
        const val PREF_WINDOW_DENSITY_PRESERVED_ON_EXPANSION = "window_density_preserved_on_expansion"
        const val PREF_WINDOW_FAST_DRAG_TRANSLATION = "window_fast_drag_translation"
        const val PREF_FAST_WINDOW_RESTORE = "fast_window_restore"
        const val PREF_WINDOW_TRANSITION_STYLE = "window_transition_style"
        const val PREF_CHROME_LAUNCH_STYLE = "chrome_launch_style"
        const val PREF_BOTTOM_ENABLED = "bottom_bar_enabled"

        const val PREF_BOTTOM_DIRECTION = "bottom_bar_direction"
        const val PREF_BOTTOM_SIZE = "bottom_bar_size_percent"
        const val PREF_BOTTOM_OPACITY = "bottom_bar_opacity_percent"
        const val PREF_BOTTOM_LAYOUT_STYLE = "bottom_bar_layout_style"
        const val PREF_BOTTOM_GAP = "bottom_bar_bottom_gap_dp"
        const val PREF_BOTTOM_SHOW_CLOCK = "bottom_bar_show_clock"
        const val PREF_BOTTOM_SHOW_SYSTEM_INFO = "bottom_bar_show_system_info"
        const val PREF_BOTTOM_SHOW_RUNNING_APPS = "bottom_bar_show_running_apps"
        const val PREF_START_STYLE = "start_menu_style"
        const val PREF_TERMINAL_BG_OPACITY = "terminal_background_opacity"
        const val PREF_TERMINAL_FONT_SIZE = "terminal_font_size_sp"
        const val PREF_TERMINAL_TRANSPARENT = "terminal_transparent_background"
        const val PREF_SUPER_KEY_STYLE = "super_key_style"
    }
}

/** 需求 17：从持久化字段构造壁纸渲染参数（已归一化，供壁纸控制器直接使用）。 */
fun DesktopCustomization.wallpaperRenderSettings(): WallpaperRenderSettings =
    WallpaperRenderSettings.fromRaw(
        targetFps = wallpaperTargetFps,
        antiAlias = wallpaperAntiAlias,
        blurRadiusDp = wallpaperBlurRadiusDp,
        scaleMode = wallpaperScaleMode.name,
    ).copy(videoNativeRate = wallpaperVideoNativeRate)

/** 需求 18：从持久化字段构造终端外观（供终端 UI 与渲染层共用）。 */
fun DesktopCustomization.terminalAppearance(): TerminalAppearance =
    TerminalAppearance(
        backgroundOpacity = terminalBackgroundOpacity,
        fontSize = terminalFontSizeSp.toFloat(),
        transparentBackground = terminalTransparentBackground,
    )
