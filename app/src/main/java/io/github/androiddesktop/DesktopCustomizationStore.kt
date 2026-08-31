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

enum class DesktopWindowMode {
    Rules,
    Freeform,
}

enum class DesktopWindowRoute {
    Auto,
    TrustedShizuku,
    TrustedWirelessAdb,
    NativeFreeformAdb,
    ActivityOptions,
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

data class DesktopCustomization(
    val windowMode: DesktopWindowMode = DesktopWindowMode.Rules,
    val windowRoute: DesktopWindowRoute = DesktopWindowRoute.Auto,
    val themeMode: DesktopThemeMode = DesktopThemeMode.System,
    val colorSource: DesktopColorSource = DesktopColorSource.System,
    val customColorSeedArgb: Int = 0xFF6750A4.toInt(),
    val wallpaperColorSeedArgb: Int = 0xFF4E6478.toInt(),
    val wallpaperMode: DesktopWallpaperMode = DesktopWallpaperMode.BuiltIn,
    val wallpaperUri: String = "",
    val wallpaperUrl: String = "",
    val wallpaperRefreshMinutes: Int = 15,
    val wallpaperCrossfadeMs: Int = 420,
    val launcherPresentation: DesktopLauncherPresentation = DesktopLauncherPresentation.Fullscreen,
    val launcherLayoutMode: DesktopLauncherLayoutMode = DesktopLauncherLayoutMode.PagedGrid,
    val launcherColumns: Int = 7,
    val launcherRows: Int = 5,
    val launcherBlurRadiusDp: Int = 22,
    val dockDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val dockSizePercent: Int = 100,
    val dockOpacityPercent: Int = 78,
    val dockSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Gaussian,
    val dockOffsetDp: Int = 10,
    val finderEnabled: Boolean = true,
    val finderHeightDp: Int = 28,
    val finderOpacityPercent: Int = 72,
        val finderShowDate: Boolean = true,
    val finderShowLunar: Boolean = true,
    val finderShowSeconds: Boolean = false,
    val finderShowBattery: Boolean = true,
    val finderShowCoreStatus: Boolean = true,
        val keepScreenOn: Boolean = false,
    val hideSystemStatusBar: Boolean = true,
    val lockLandscape: Boolean = true,
    val highRefreshRate: Boolean = false,
    val workbenchEnabled: Boolean = true,
    val autoHideDock: Boolean = false,
    val doubleClickOpen: Boolean = false,
    val windowSnappingEnabled: Boolean = true,
    val bottomBarEnabled: Boolean = false,
    val bottomBarDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val bottomBarSizePercent: Int = 100,
    val bottomBarOpacityPercent: Int = 82,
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
                windowMode = enumValue(PREF_WINDOW_MODE, DesktopCustomization.Default.windowMode),
                                windowRoute = DebugWindowRouteOverride.route ?: enumValue(PREF_WINDOW_ROUTE, DesktopCustomization.Default.windowRoute),
        themeMode = enumValue(PREF_THEME_MODE, DesktopCustomization.Default.themeMode),
        colorSource = enumValue(PREF_COLOR_SOURCE, DesktopCustomization.Default.colorSource),
        customColorSeedArgb = prefs.getInt(PREF_CUSTOM_COLOR_SEED, DesktopCustomization.Default.customColorSeedArgb),
        wallpaperColorSeedArgb = prefs.getInt(PREF_WALLPAPER_COLOR_SEED, DesktopCustomization.Default.wallpaperColorSeedArgb),
        wallpaperMode = enumValue(PREF_WALLPAPER_MODE, DesktopCustomization.Default.wallpaperMode),
        wallpaperUri = prefs.getString(PREF_WALLPAPER_URI, DesktopCustomization.Default.wallpaperUri).orEmpty(),
        wallpaperUrl = prefs.getString(PREF_WALLPAPER_URL, DesktopCustomization.Default.wallpaperUrl).orEmpty(),
        wallpaperRefreshMinutes = prefs.getInt(PREF_WALLPAPER_REFRESH, DesktopCustomization.Default.wallpaperRefreshMinutes).coerceIn(1, 1440),
        wallpaperCrossfadeMs = prefs.getInt(PREF_WALLPAPER_CROSSFADE, DesktopCustomization.Default.wallpaperCrossfadeMs).coerceIn(120, 1500),
        launcherPresentation = enumValue(PREF_LAUNCHER_PRESENTATION, DesktopCustomization.Default.launcherPresentation),
        launcherLayoutMode = enumValue(PREF_LAUNCHER_LAYOUT, DesktopCustomization.Default.launcherLayoutMode),
        launcherColumns = prefs.getInt(PREF_LAUNCHER_COLUMNS, DesktopCustomization.Default.launcherColumns).coerceIn(3, 12),
        launcherRows = prefs.getInt(PREF_LAUNCHER_ROWS, DesktopCustomization.Default.launcherRows).coerceIn(2, 8),
        launcherBlurRadiusDp = prefs.getInt(PREF_LAUNCHER_BLUR_RADIUS, DesktopCustomization.Default.launcherBlurRadiusDp).coerceIn(8, 40),
        dockDirection = enumValue(PREF_DOCK_DIRECTION, DesktopCustomization.Default.dockDirection),
        dockSizePercent = prefs.getInt(PREF_DOCK_SIZE, DesktopCustomization.Default.dockSizePercent).coerceIn(70, 150),
        dockOpacityPercent = prefs.getInt(PREF_DOCK_OPACITY, DesktopCustomization.Default.dockOpacityPercent).coerceIn(12, 100),
                        dockSurfaceStyle = enumValue(PREF_DOCK_SURFACE, DesktopCustomization.Default.dockSurfaceStyle),
        dockOffsetDp = prefs.getInt(PREF_DOCK_OFFSET, DesktopCustomization.Default.dockOffsetDp).coerceIn(0, 48),
        finderEnabled = prefs.getBoolean(PREF_FINDER_ENABLED, DesktopCustomization.Default.finderEnabled),
        finderHeightDp = prefs.getInt(PREF_FINDER_HEIGHT, DesktopCustomization.Default.finderHeightDp).coerceIn(22, 52),
        finderOpacityPercent = prefs.getInt(PREF_FINDER_OPACITY, DesktopCustomization.Default.finderOpacityPercent).coerceIn(20, 100),
                finderShowDate = prefs.getBoolean(PREF_FINDER_DATE, DesktopCustomization.Default.finderShowDate),
        finderShowLunar = prefs.getBoolean(PREF_FINDER_LUNAR, DesktopCustomization.Default.finderShowLunar),
        finderShowSeconds = prefs.getBoolean(PREF_FINDER_SECONDS, DesktopCustomization.Default.finderShowSeconds),
        finderShowBattery = prefs.getBoolean(PREF_FINDER_BATTERY, DesktopCustomization.Default.finderShowBattery),
        finderShowCoreStatus = prefs.getBoolean(PREF_FINDER_CORE, DesktopCustomization.Default.finderShowCoreStatus),
                keepScreenOn = prefs.getBoolean(PREF_KEEP_SCREEN_ON, DesktopCustomization.Default.keepScreenOn),
        hideSystemStatusBar = prefs.getBoolean(PREF_HIDE_SYSTEM_STATUS_BAR, DesktopCustomization.Default.hideSystemStatusBar),
        lockLandscape = prefs.getBoolean(PREF_LOCK_LANDSCAPE, DesktopCustomization.Default.lockLandscape),
        highRefreshRate = prefs.getBoolean(PREF_HIGH_REFRESH_RATE, DesktopCustomization.Default.highRefreshRate),
        workbenchEnabled = prefs.getBoolean(PREF_WORKBENCH_ENABLED, DesktopCustomization.Default.workbenchEnabled),
        autoHideDock = prefs.getBoolean(PREF_AUTO_HIDE_DOCK, DesktopCustomization.Default.autoHideDock),
        doubleClickOpen = prefs.getBoolean(PREF_DOUBLE_CLICK_OPEN, DesktopCustomization.Default.doubleClickOpen),
        windowSnappingEnabled = prefs.getBoolean(PREF_WINDOW_SNAPPING, DesktopCustomization.Default.windowSnappingEnabled),
        bottomBarEnabled = prefs.getBoolean(PREF_BOTTOM_ENABLED, DesktopCustomization.Default.bottomBarEnabled),
        bottomBarDirection = enumValue(PREF_BOTTOM_DIRECTION, DesktopCustomization.Default.bottomBarDirection),
        bottomBarSizePercent = prefs.getInt(PREF_BOTTOM_SIZE, DesktopCustomization.Default.bottomBarSizePercent).coerceIn(75, 140),
        bottomBarOpacityPercent = prefs.getInt(PREF_BOTTOM_OPACITY, DesktopCustomization.Default.bottomBarOpacityPercent).coerceIn(20, 100),
        startMenuStyle = enumValue(PREF_START_STYLE, DesktopCustomization.Default.startMenuStyle),
    )

    fun save(value: DesktopCustomization) {
        prefs.edit()
                                                .putString(PREF_WINDOW_MODE, value.windowMode.name)
            .putString(PREF_WINDOW_ROUTE, value.windowRoute.name)
            .putString(PREF_THEME_MODE, value.themeMode.name)
            .putString(PREF_COLOR_SOURCE, value.colorSource.name)
            .putInt(PREF_CUSTOM_COLOR_SEED, value.customColorSeedArgb)
            .putInt(PREF_WALLPAPER_COLOR_SEED, value.wallpaperColorSeedArgb)
            .putString(PREF_WALLPAPER_MODE, value.wallpaperMode.name)
            .putString(PREF_WALLPAPER_URI, value.wallpaperUri)
            .putString(PREF_WALLPAPER_URL, value.wallpaperUrl)
            .putInt(PREF_WALLPAPER_REFRESH, value.wallpaperRefreshMinutes)
            .putInt(PREF_WALLPAPER_CROSSFADE, value.wallpaperCrossfadeMs)
            .putString(PREF_LAUNCHER_PRESENTATION, value.launcherPresentation.name)
            .putString(PREF_LAUNCHER_LAYOUT, value.launcherLayoutMode.name)
            .putInt(PREF_LAUNCHER_COLUMNS, value.launcherColumns)
            .putInt(PREF_LAUNCHER_ROWS, value.launcherRows)
            .putInt(PREF_LAUNCHER_BLUR_RADIUS, value.launcherBlurRadiusDp)
            .putString(PREF_DOCK_DIRECTION, value.dockDirection.name)
            .putInt(PREF_DOCK_SIZE, value.dockSizePercent)
            .putInt(PREF_DOCK_OPACITY, value.dockOpacityPercent)
            .putString(PREF_DOCK_SURFACE, value.dockSurfaceStyle.name)
            .putInt(PREF_DOCK_OFFSET, value.dockOffsetDp)
            .putBoolean(PREF_FINDER_ENABLED, value.finderEnabled)
            .putInt(PREF_FINDER_HEIGHT, value.finderHeightDp)
            .putInt(PREF_FINDER_OPACITY, value.finderOpacityPercent)
                        .putBoolean(PREF_FINDER_DATE, value.finderShowDate)
            .putBoolean(PREF_FINDER_LUNAR, value.finderShowLunar)
            .putBoolean(PREF_FINDER_SECONDS, value.finderShowSeconds)
            .putBoolean(PREF_FINDER_BATTERY, value.finderShowBattery)
            .putBoolean(PREF_FINDER_CORE, value.finderShowCoreStatus)
                        .putBoolean(PREF_KEEP_SCREEN_ON, value.keepScreenOn)
            .putBoolean(PREF_HIDE_SYSTEM_STATUS_BAR, value.hideSystemStatusBar)
            .putBoolean(PREF_LOCK_LANDSCAPE, value.lockLandscape)
            .putBoolean(PREF_HIGH_REFRESH_RATE, value.highRefreshRate)
            .putBoolean(PREF_WORKBENCH_ENABLED, value.workbenchEnabled)
            .putBoolean(PREF_AUTO_HIDE_DOCK, value.autoHideDock)
            .putBoolean(PREF_DOUBLE_CLICK_OPEN, value.doubleClickOpen)
            .putBoolean(PREF_WINDOW_SNAPPING, value.windowSnappingEnabled)
            .putBoolean(PREF_BOTTOM_ENABLED, value.bottomBarEnabled)
            .putString(PREF_BOTTOM_DIRECTION, value.bottomBarDirection.name)
            .putInt(PREF_BOTTOM_SIZE, value.bottomBarSizePercent)
            .putInt(PREF_BOTTOM_OPACITY, value.bottomBarOpacityPercent)
            .putString(PREF_START_STYLE, value.startMenuStyle.name)
            .apply()
    }

        fun reset(): DesktopCustomization = DesktopCustomization.Default.also(::save)

    private inline fun <reified T : Enum<T>> enumValue(key: String, fallback: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, fallback.name).orEmpty()) }.getOrDefault(fallback)

    private companion object {
                const val PREFS_NAME = "androiddesktop.customization.v1"

                                const val PREF_WINDOW_MODE = "window_mode"
        const val PREF_WINDOW_ROUTE = "window_route"
        const val PREF_THEME_MODE = "theme_mode"
        const val PREF_COLOR_SOURCE = "color_source"
        const val PREF_CUSTOM_COLOR_SEED = "custom_color_seed_argb"
        const val PREF_WALLPAPER_COLOR_SEED = "wallpaper_color_seed_argb"
        const val PREF_WALLPAPER_MODE = "wallpaper_mode"
        const val PREF_WALLPAPER_URI = "wallpaper_uri"
        const val PREF_WALLPAPER_URL = "wallpaper_url"
        const val PREF_WALLPAPER_REFRESH = "wallpaper_refresh_minutes"
        const val PREF_WALLPAPER_CROSSFADE = "wallpaper_crossfade_ms"
        const val PREF_LAUNCHER_PRESENTATION = "launcher_presentation"
        const val PREF_LAUNCHER_LAYOUT = "launcher_layout"
        const val PREF_LAUNCHER_COLUMNS = "launcher_columns"
        const val PREF_LAUNCHER_ROWS = "launcher_rows"
        const val PREF_LAUNCHER_BLUR_RADIUS = "launcher_blur_radius_dp"
        const val PREF_DOCK_DIRECTION = "dock_direction"
        const val PREF_DOCK_SIZE = "dock_size_percent"
        const val PREF_DOCK_OPACITY = "dock_opacity_percent"
        const val PREF_DOCK_SURFACE = "dock_surface_style"
        const val PREF_DOCK_OFFSET = "dock_offset_dp"
        const val PREF_FINDER_ENABLED = "finder_enabled"
        const val PREF_FINDER_HEIGHT = "finder_height_dp"
        const val PREF_FINDER_OPACITY = "finder_opacity_percent"
                const val PREF_FINDER_DATE = "finder_show_date"
        const val PREF_FINDER_LUNAR = "finder_show_lunar"
        const val PREF_FINDER_SECONDS = "finder_show_seconds"
        const val PREF_FINDER_BATTERY = "finder_show_battery"
        const val PREF_FINDER_CORE = "finder_show_core_status"
                const val PREF_KEEP_SCREEN_ON = "keep_screen_on"
        const val PREF_HIDE_SYSTEM_STATUS_BAR = "hide_system_status_bar"
        const val PREF_LOCK_LANDSCAPE = "lock_landscape"
        const val PREF_HIGH_REFRESH_RATE = "high_refresh_rate"
        const val PREF_WORKBENCH_ENABLED = "workbench_enabled"
        const val PREF_AUTO_HIDE_DOCK = "auto_hide_dock"
        const val PREF_DOUBLE_CLICK_OPEN = "double_click_open"
        const val PREF_WINDOW_SNAPPING = "window_snapping_enabled"
        const val PREF_BOTTOM_ENABLED = "bottom_bar_enabled"
        const val PREF_BOTTOM_DIRECTION = "bottom_bar_direction"
        const val PREF_BOTTOM_SIZE = "bottom_bar_size_percent"
        const val PREF_BOTTOM_OPACITY = "bottom_bar_opacity_percent"
        const val PREF_START_STYLE = "start_menu_style"
    }
}
