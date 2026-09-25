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
}

enum class DesktopStartMenuStyle {
    Windows11,
    Tiles,
}

enum class DesktopDockHoverStyle {
    Macos,
    MyDockFinder,
    ScaleOnly,
    GlowScale,
    Disabled,
}

enum class DesktopDisplayMode {
    Android,
    Desktop,
}

enum class AndroidAppLaunchStyle {
    Direct,
    PseudoDirect,
}


enum class DesktopWindowMode {
    Rules,
    Freeform,
}

enum class DesktopWindowTransitionStyle {
    OvershootScale,
    CenterReveal,
    VerticalReveal,
}

enum class DesktopWindowRestoreStyle {
    Genie,
    ContinuousScaleMove,
}

enum class DesktopWindowChromeStyle {
    Handle,
    TitleBar,
}

enum class DesktopChromeLaunchStyle {
    Original,
    SeamlessScale,
}

enum class DesktopWindowRoute {
    Auto,
    ShellTaskFreeform,
    SystemServiceWindowControl,
    BinderFreeformControl,
    VirtualDisplayWorkspace,
}

enum class DesktopPrivilegeChannel {
    Auto,
    ShizukuSui,
    WirelessAdb,
    Stellar,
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

data class DesktopCustomization(
    val displayMode: DesktopDisplayMode = DesktopDisplayMode.Android,
    val androidLaunchStyle: AndroidAppLaunchStyle = AndroidAppLaunchStyle.Direct,
        val windowMode: DesktopWindowMode = DesktopWindowMode.Rules,
    val windowOpenAnimation: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.OvershootScale,
    val windowCloseAnimation: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.OvershootScale,
    val windowRestoreAnimation: DesktopWindowRestoreStyle = DesktopWindowRestoreStyle.Genie,
    val windowChromeStyle: DesktopWindowChromeStyle = DesktopWindowChromeStyle.Handle,
    val windowTitleBarHeightDp: Int = 44,
                val windowRoute: DesktopWindowRoute = DesktopWindowRoute.Auto,
    val privilegeChannel: DesktopPrivilegeChannel = DesktopPrivilegeChannel.Auto,
    val themeMode: DesktopThemeMode = DesktopThemeMode.System,

    val colorSource: DesktopColorSource = DesktopColorSource.Custom,
    val customColorSeedArgb: Int = 0xFF6750A4.toInt(),
    val wallpaperColorSeedArgb: Int = 0xFF4E6478.toInt(),
    val wallpaperMode: DesktopWallpaperMode = DesktopWallpaperMode.BuiltIn,
    val wallpaperUris: List<String> = emptyList(),
    val wallpaperUrl: String = "",

    val wallpaperRefreshMinutes: Int = 15,
    val wallpaperCrossfadeMs: Int = 420,
    val wallpaperActiveUri: String = "",
    val wallpaperRotationEnabled: Boolean = true,
    val wallpaperRotationUris: List<String> = emptyList(),
    val wallpaperDayNightEnabled: Boolean = false,
    val wallpaperDayUris: List<String> = emptyList(),
    val wallpaperNightUris: List<String> = emptyList(),
    val wallpaperDayStartHour: Int = 7,
    val wallpaperNightStartHour: Int = 19,
    val launcherPresentation: DesktopLauncherPresentation = DesktopLauncherPresentation.Fullscreen,
    val launcherLayoutMode: DesktopLauncherLayoutMode = DesktopLauncherLayoutMode.PagedGrid,
    val launcherColumns: Int = 7,
        val launcherRows: Int = 5,
    val launcherBlurRadiusDp: Int = 22,
    val launcherWindowWidthDp: Int = 980,
    val launcherWindowHeightDp: Int = 640,
    val launcherSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val dockDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val dockSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val dockSizePercent: Int = 100,
        val dockOpacityPercent: Int = 84,
        val dockBlurRadiusDp: Int = 18,
    val dockOffsetDp: Int = 10,
    val dockHoverStyle: DesktopDockHoverStyle = DesktopDockHoverStyle.Disabled,
    val dockHoverScalePercent: Int = 200,
    val dockHoverRadiusPercent: Int = 325,
    val dockHoverLiftPercent: Int = 20,
    val dockHoverGlowPercent: Int = 58,
    val dockHoverAnimationMs: Int = 85,
    val dockSeparatorThicknessDp: Int = 1,
    val dockSeparatorLengthPercent: Int = 56,
    val dockSeparatorOpacityPercent: Int = 36,
    val dockSeparatorMarginDp: Int = 5,

        val finderEnabled: Boolean = true,
                val finderHeightDp: Int = 56,
    val finderCornerRadiusDp: Int = 24,
    val finderBlurRadiusDp: Int = 18,
    val finderOpacityPercent: Int = 88,
    val finderSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val notificationIslandBlockedPackages: List<String> = emptyList(),
        val finderShowDate: Boolean = true,
    val finderShowLunar: Boolean = true,
    val finderShowSeconds: Boolean = false,
    val finderShowBattery: Boolean = true,
    val finderShowCoreStatus: Boolean = false,
    val finderIslandAllowlistEnabled: Boolean = false,
    val finderIslandAllowedPackages: Set<String> = emptySet(),
        val keepScreenOn: Boolean = false,
    val hideSystemStatusBar: Boolean = true,
    val lockLandscape: Boolean = true,
    val highRefreshRate: Boolean = false,
    val workbenchEnabled: Boolean = true,
    val autoHideDock: Boolean = false,
    val doubleClickOpen: Boolean = false,
        val windowSnappingEnabled: Boolean = true,
    val windowTransitionStyle: DesktopWindowTransitionStyle = DesktopWindowTransitionStyle.OvershootScale,
    val chromeLaunchStyle: DesktopChromeLaunchStyle = DesktopChromeLaunchStyle.Original,

    val bottomBarEnabled: Boolean = false,
    val bottomBarDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val bottomBarSizePercent: Int = 100,
    val bottomBarOpacityPercent: Int = 82,
    val bottomBarSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val startMenuStyle: DesktopStartMenuStyle = DesktopStartMenuStyle.Windows11,
) {
    companion object {
        val Default = DesktopCustomization()
    }
}

class DesktopCustomizationStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun load(): DesktopCustomization = DesktopCustomization(
        displayMode = enumValue(ENUM_DESKTOP_DISPLAY_MODE, PREF_DESKTOP_DISPLAY_MODE, DesktopCustomization.Default.displayMode),
        androidLaunchStyle = enumValue(ENUM_ANDROID_LAUNCH_STYLE, PREF_ANDROID_LAUNCH_STYLE, DesktopCustomization.Default.androidLaunchStyle),
                windowMode = enumValue(ENUM_WINDOW_MODE, PREF_WINDOW_MODE, DesktopCustomization.Default.windowMode),
        windowOpenAnimation = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_OPEN_ANIMATION, DesktopCustomization.Default.windowOpenAnimation),
        windowCloseAnimation = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_CLOSE_ANIMATION, DesktopCustomization.Default.windowCloseAnimation),
        windowRestoreAnimation = enumValue(ENUM_WINDOW_RESTORE_STYLE, PREF_WINDOW_RESTORE_ANIMATION, DesktopCustomization.Default.windowRestoreAnimation),
        windowChromeStyle = enumValue(ENUM_WINDOW_CHROME_STYLE, PREF_WINDOW_CHROME_STYLE, DesktopCustomization.Default.windowChromeStyle),
        windowTitleBarHeightDp = normalizedInt(PREF_WINDOW_TITLE_BAR_HEIGHT, DesktopCustomization.Default.windowTitleBarHeightDp, SETTING_WINDOW_TITLE_BAR_HEIGHT_DP),
                                                                                                                                                                                                                                                                windowRoute = DebugWindowRouteOverride.route ?: windowRouteValue(),
        privilegeChannel = enumValue(ENUM_PRIVILEGE_CHANNEL, PREF_PRIVILEGE_CHANNEL, DesktopCustomization.Default.privilegeChannel),
        themeMode = enumValue(ENUM_THEME_MODE, PREF_THEME_MODE, DesktopCustomization.Default.themeMode),

        colorSource = enumValue(ENUM_COLOR_SOURCE, PREF_COLOR_SOURCE, DesktopCustomization.Default.colorSource),
        customColorSeedArgb = prefs.getInt(PREF_CUSTOM_COLOR_SEED, DesktopCustomization.Default.customColorSeedArgb),
        wallpaperColorSeedArgb = prefs.getInt(PREF_WALLPAPER_COLOR_SEED, DesktopCustomization.Default.wallpaperColorSeedArgb),
        wallpaperMode = enumValue(ENUM_WALLPAPER_MODE, PREF_WALLPAPER_MODE, DesktopCustomization.Default.wallpaperMode),
        wallpaperUris = wallpaperUrisValue(),
        wallpaperUrl = prefs.getString(PREF_WALLPAPER_URL, DesktopCustomization.Default.wallpaperUrl).orEmpty(),


                wallpaperRefreshMinutes = normalizedInt(PREF_WALLPAPER_REFRESH, DesktopCustomization.Default.wallpaperRefreshMinutes, SETTING_WALLPAPER_REFRESH_MINUTES),
        wallpaperCrossfadeMs = normalizedInt(PREF_WALLPAPER_CROSSFADE, DesktopCustomization.Default.wallpaperCrossfadeMs, SETTING_WALLPAPER_CROSSFADE_MS),
        wallpaperActiveUri = prefs.getString(PREF_WALLPAPER_ACTIVE_URI, DesktopCustomization.Default.wallpaperActiveUri).orEmpty(),
        wallpaperRotationEnabled = prefs.getBoolean(PREF_WALLPAPER_ROTATION_ENABLED, DesktopCustomization.Default.wallpaperRotationEnabled),
        wallpaperRotationUris = wallpaperSubsetValue(PREF_WALLPAPER_ROTATION_URIS),
        wallpaperDayNightEnabled = prefs.getBoolean(PREF_WALLPAPER_DAY_NIGHT_ENABLED, DesktopCustomization.Default.wallpaperDayNightEnabled),
        wallpaperDayUris = wallpaperSubsetValue(PREF_WALLPAPER_DAY_URIS),
        wallpaperNightUris = wallpaperSubsetValue(PREF_WALLPAPER_NIGHT_URIS),
        wallpaperDayStartHour = normalizedInt(PREF_WALLPAPER_DAY_START_HOUR, DesktopCustomization.Default.wallpaperDayStartHour, SETTING_WALLPAPER_DAY_START_HOUR),
        wallpaperNightStartHour = normalizedInt(PREF_WALLPAPER_NIGHT_START_HOUR, DesktopCustomization.Default.wallpaperNightStartHour, SETTING_WALLPAPER_NIGHT_START_HOUR),
        launcherSurfaceStyle = surfaceStyleValue(PREF_LAUNCHER_SURFACE_STYLE, DesktopCustomization.Default.launcherSurfaceStyle),
        dockSurfaceStyle = surfaceStyleValue(PREF_DOCK_SURFACE_STYLE, DesktopCustomization.Default.dockSurfaceStyle),
        finderSurfaceStyle = surfaceStyleValue(PREF_FINDER_SURFACE_STYLE, DesktopCustomization.Default.finderSurfaceStyle),
        bottomBarSurfaceStyle = surfaceStyleValue(PREF_BOTTOM_SURFACE_STYLE, DesktopCustomization.Default.bottomBarSurfaceStyle),

        launcherPresentation = enumValue(ENUM_LAUNCHER_PRESENTATION, PREF_LAUNCHER_PRESENTATION, DesktopCustomization.Default.launcherPresentation),
        launcherLayoutMode = enumValue(ENUM_LAUNCHER_LAYOUT, PREF_LAUNCHER_LAYOUT, DesktopCustomization.Default.launcherLayoutMode),
        launcherColumns = normalizedInt(PREF_LAUNCHER_COLUMNS, DesktopCustomization.Default.launcherColumns, SETTING_LAUNCHER_COLUMNS),
                launcherRows = normalizedInt(PREF_LAUNCHER_ROWS, DesktopCustomization.Default.launcherRows, SETTING_LAUNCHER_ROWS),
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

                finderEnabled = prefs.getBoolean(PREF_FINDER_ENABLED, DesktopCustomization.Default.finderEnabled),
                        finderHeightDp = normalizedInt(PREF_FINDER_HEIGHT, DesktopCustomization.Default.finderHeightDp, SETTING_FINDER_HEIGHT_DP),
        finderCornerRadiusDp = normalizedInt(PREF_FINDER_CORNER_RADIUS, DesktopCustomization.Default.finderCornerRadiusDp, SETTING_FINDER_CORNER_RADIUS_DP),
        finderBlurRadiusDp = normalizedInt(PREF_FINDER_BLUR_RADIUS, DesktopCustomization.Default.finderBlurRadiusDp, SETTING_FINDER_BLUR_RADIUS_DP),
        finderOpacityPercent = prefs.getInt(PREF_FINDER_OPACITY, DesktopCustomization.Default.finderOpacityPercent).coerceIn(20, 100),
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
        autoHideDock = prefs.getBoolean(PREF_AUTO_HIDE_DOCK, DesktopCustomization.Default.autoHideDock),
        doubleClickOpen = prefs.getBoolean(PREF_DOUBLE_CLICK_OPEN, DesktopCustomization.Default.doubleClickOpen),
                windowSnappingEnabled = prefs.getBoolean(PREF_WINDOW_SNAPPING, DesktopCustomization.Default.windowSnappingEnabled),
        windowTransitionStyle = enumValue(ENUM_WINDOW_TRANSITION_STYLE, PREF_WINDOW_TRANSITION_STYLE, DesktopCustomization.Default.windowTransitionStyle),
        chromeLaunchStyle = enumValue(ENUM_CHROME_LAUNCH_STYLE, PREF_CHROME_LAUNCH_STYLE, DesktopCustomization.Default.chromeLaunchStyle),
        bottomBarEnabled = prefs.getBoolean(PREF_BOTTOM_ENABLED, DesktopCustomization.Default.bottomBarEnabled),
        bottomBarDirection = enumValue(ENUM_BAR_DIRECTION, PREF_BOTTOM_DIRECTION, DesktopCustomization.Default.bottomBarDirection),
        bottomBarSizePercent = normalizedInt(PREF_BOTTOM_SIZE, DesktopCustomization.Default.bottomBarSizePercent, SETTING_BOTTOM_BAR_SIZE_PERCENT),
        bottomBarOpacityPercent = normalizedInt(PREF_BOTTOM_OPACITY, DesktopCustomization.Default.bottomBarOpacityPercent, SETTING_BOTTOM_BAR_OPACITY_PERCENT),
        startMenuStyle = enumValue(ENUM_START_MENU_STYLE, PREF_START_STYLE, DesktopCustomization.Default.startMenuStyle),
    )

    fun save(value: DesktopCustomization) {
        prefs.edit()
            .putString(PREF_DESKTOP_DISPLAY_MODE, value.displayMode.name)
            .putString(PREF_ANDROID_LAUNCH_STYLE, value.androidLaunchStyle.name)
                                                .putString(PREF_WINDOW_MODE, value.windowMode.name)
            .putString(PREF_WINDOW_OPEN_ANIMATION, value.windowOpenAnimation.name)
            .putString(PREF_WINDOW_CLOSE_ANIMATION, value.windowCloseAnimation.name)
            .putString(PREF_WINDOW_RESTORE_ANIMATION, value.windowRestoreAnimation.name)
            .putString(PREF_WINDOW_CHROME_STYLE, value.windowChromeStyle.name)
            .putInt(PREF_WINDOW_TITLE_BAR_HEIGHT, value.windowTitleBarHeightDp)
                        .putString(PREF_WINDOW_ROUTE, value.windowRoute.name)
            .putString(PREF_PRIVILEGE_CHANNEL, value.privilegeChannel.name)
            .putString(PREF_THEME_MODE, value.themeMode.name)

            .putString(PREF_COLOR_SOURCE, value.colorSource.name)
            .putInt(PREF_CUSTOM_COLOR_SEED, value.customColorSeedArgb)
            .putInt(PREF_WALLPAPER_COLOR_SEED, value.wallpaperColorSeedArgb)
            .putString(PREF_WALLPAPER_MODE, value.wallpaperMode.name)
            .putString(PREF_WALLPAPER_URIS, encodeWallpaperUris(value.wallpaperUris))
            .remove(LEGACY_PREF_WALLPAPER_URI)
            .putString(PREF_WALLPAPER_URL, value.wallpaperUrl)

            .putInt(PREF_WALLPAPER_REFRESH, value.wallpaperRefreshMinutes)
            .putInt(PREF_WALLPAPER_CROSSFADE, value.wallpaperCrossfadeMs)
            .putString(PREF_WALLPAPER_ACTIVE_URI, value.wallpaperActiveUri)
            .putBoolean(PREF_WALLPAPER_ROTATION_ENABLED, value.wallpaperRotationEnabled)
            .putString(PREF_WALLPAPER_ROTATION_URIS, encodeWallpaperUris(value.wallpaperRotationUris))
            .putBoolean(PREF_WALLPAPER_DAY_NIGHT_ENABLED, value.wallpaperDayNightEnabled)
            .putString(PREF_WALLPAPER_DAY_URIS, encodeWallpaperUris(value.wallpaperDayUris))
            .putString(PREF_WALLPAPER_NIGHT_URIS, encodeWallpaperUris(value.wallpaperNightUris))
            .putInt(PREF_WALLPAPER_DAY_START_HOUR, value.wallpaperDayStartHour)
            .putInt(PREF_WALLPAPER_NIGHT_START_HOUR, value.wallpaperNightStartHour)
            .putString(PREF_LAUNCHER_SURFACE_STYLE, value.launcherSurfaceStyle.name)
            .putString(PREF_DOCK_SURFACE_STYLE, value.dockSurfaceStyle.name)
            .putString(PREF_FINDER_SURFACE_STYLE, value.finderSurfaceStyle.name)
            .putString(PREF_BOTTOM_SURFACE_STYLE, value.bottomBarSurfaceStyle.name)
            .remove(LEGACY_PREF_SURFACE_STYLE)

            .putString(PREF_LAUNCHER_PRESENTATION, value.launcherPresentation.name)
            .putString(PREF_LAUNCHER_LAYOUT, value.launcherLayoutMode.name)
            .putInt(PREF_LAUNCHER_COLUMNS, value.launcherColumns)
                        .putInt(PREF_LAUNCHER_ROWS, value.launcherRows)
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

                        .putBoolean(PREF_FINDER_ENABLED, value.finderEnabled)
            .putInt(PREF_FINDER_HEIGHT, value.finderHeightDp)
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
            .putBoolean(PREF_AUTO_HIDE_DOCK, value.autoHideDock)
            .putBoolean(PREF_DOUBLE_CLICK_OPEN, value.doubleClickOpen)
                        .putBoolean(PREF_WINDOW_SNAPPING, value.windowSnappingEnabled)
            .putString(PREF_WINDOW_TRANSITION_STYLE, value.windowTransitionStyle.name)
            .putString(PREF_CHROME_LAUNCH_STYLE, value.chromeLaunchStyle.name)
            .putBoolean(PREF_BOTTOM_ENABLED, value.bottomBarEnabled)

            .putString(PREF_BOTTOM_DIRECTION, value.bottomBarDirection.name)
            .putInt(PREF_BOTTOM_SIZE, value.bottomBarSizePercent)
            .putInt(PREF_BOTTOM_OPACITY, value.bottomBarOpacityPercent)
            .putString(PREF_START_STYLE, value.startMenuStyle.name)
            .apply()
    }

                fun reset(): DesktopCustomization = DesktopCustomization.Default.also(::save)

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
        val stored = prefs.getString(PREF_WALLPAPER_URIS, null)
        if (stored != null) return decodeWallpaperUris(stored)

        val legacy = prefs.getString(LEGACY_PREF_WALLPAPER_URI, null)?.trim().orEmpty()
        val migrated = if (legacy.isEmpty()) emptyList() else listOf(legacy)
        check(
            prefs.edit()
                .putString(PREF_WALLPAPER_URIS, encodeWallpaperUris(migrated))
                .remove(LEGACY_PREF_WALLPAPER_URI)
                .commit()
        ) { "Failed to migrate local wallpaper selection" }
        return migrated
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
        private inline fun <reified T : Enum<T>> enumValue(setting: Int, key: String, fallback: T): T {
        val stored = prefs.getString(key, fallback.name).orEmpty()
        val normalized = enumValues<T>()[DesktopCoreNative.customizationEnumCurrentId(setting, stored)]
        if (stored != normalized.name) {
            prefs.edit().putString(key, normalized.name).apply()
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


                const val PREFS_NAME = "androiddesktop.customization.v1"


        const val PREF_DESKTOP_DISPLAY_MODE = "desktop_display_mode"
        const val PREF_ANDROID_LAUNCH_STYLE = "android_launch_style"
                                const val PREF_WINDOW_MODE = "window_mode"
        const val PREF_WINDOW_OPEN_ANIMATION = "window_open_animation"
        const val PREF_WINDOW_CLOSE_ANIMATION = "window_close_animation"
        const val PREF_WINDOW_RESTORE_ANIMATION = "window_restore_animation"
        const val PREF_WINDOW_CHROME_STYLE = "window_chrome_style"
        const val PREF_WINDOW_TITLE_BAR_HEIGHT = "window_title_bar_height_dp"
                const val PREF_WINDOW_ROUTE = "window_route"
        const val PREF_PRIVILEGE_CHANNEL = "privilege_channel"
        const val PREF_THEME_MODE = "theme_mode"

        const val PREF_COLOR_SOURCE = "color_source"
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
        const val LEGACY_PREF_SURFACE_STYLE = "surface_style"
        const val PREF_LAUNCHER_SURFACE_STYLE = "launcher_surface_style"
        const val PREF_DOCK_SURFACE_STYLE = "dock_surface_style"
        const val PREF_FINDER_SURFACE_STYLE = "finder_surface_style"
        const val PREF_BOTTOM_SURFACE_STYLE = "bottom_bar_surface_style"

        const val PREF_LAUNCHER_PRESENTATION = "launcher_presentation"
        const val PREF_LAUNCHER_LAYOUT = "launcher_layout"
        const val PREF_LAUNCHER_COLUMNS = "launcher_columns"
                const val PREF_LAUNCHER_ROWS = "launcher_rows"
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

                const val PREF_FINDER_ENABLED = "finder_enabled"
        const val PREF_FINDER_HEIGHT = "finder_height_dp"
        const val PREF_FINDER_CORNER_RADIUS = "finder_corner_radius_dp"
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
        const val PREF_AUTO_HIDE_DOCK = "auto_hide_dock"
        const val PREF_DOUBLE_CLICK_OPEN = "double_click_open"
                const val PREF_WINDOW_SNAPPING = "window_snapping_enabled"
        const val PREF_WINDOW_TRANSITION_STYLE = "window_transition_style"
        const val PREF_CHROME_LAUNCH_STYLE = "chrome_launch_style"
        const val PREF_BOTTOM_ENABLED = "bottom_bar_enabled"

        const val PREF_BOTTOM_DIRECTION = "bottom_bar_direction"
        const val PREF_BOTTOM_SIZE = "bottom_bar_size_percent"
        const val PREF_BOTTOM_OPACITY = "bottom_bar_opacity_percent"
        const val PREF_START_STYLE = "start_menu_style"
    }
}
