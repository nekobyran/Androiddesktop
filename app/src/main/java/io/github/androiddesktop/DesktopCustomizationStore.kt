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
    Blur,
    Acrylic,
    Transparent,
    Solid,
}

enum class DesktopStartMenuStyle {
    Windows11,
    Tiles,
}

enum class DesktopWindowBackend {
    Auto,
    SystemFreeform,
    ShizukuFreeform,
    WirelessAdbFreeform,
    TrustedVirtualDisplay,
    PersistentCore,
}

data class DesktopCustomization(
    val dockDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val dockSizePercent: Int = 100,
    val dockOpacityPercent: Int = 78,
    val dockSurfaceStyle: DesktopSurfaceStyle = DesktopSurfaceStyle.Blur,
    val dockOffsetDp: Int = 10,
    val finderEnabled: Boolean = true,
    val finderHeightDp: Int = 28,
    val finderOpacityPercent: Int = 72,
    val finderShowDate: Boolean = true,
    val finderShowSeconds: Boolean = false,
    val finderShowBattery: Boolean = true,
    val finderShowCoreStatus: Boolean = true,
    val bottomBarEnabled: Boolean = false,
    val bottomBarDirection: DesktopBarDirection = DesktopBarDirection.Bottom,
    val bottomBarSizePercent: Int = 100,
    val bottomBarOpacityPercent: Int = 82,
    val startMenuStyle: DesktopStartMenuStyle = DesktopStartMenuStyle.Windows11,
    val windowBackend: DesktopWindowBackend = DesktopWindowBackend.Auto,
    val multiInstanceEnabled: Boolean = true,
) {
    companion object {
        val Default = DesktopCustomization()
    }
}

class DesktopCustomizationStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): DesktopCustomization = DesktopCustomization(
        dockDirection = enumValue(PREF_DOCK_DIRECTION, DesktopCustomization.Default.dockDirection),
        dockSizePercent = prefs.getInt(PREF_DOCK_SIZE, DesktopCustomization.Default.dockSizePercent).coerceIn(70, 150),
        dockOpacityPercent = prefs.getInt(PREF_DOCK_OPACITY, DesktopCustomization.Default.dockOpacityPercent).coerceIn(12, 100),
        dockSurfaceStyle = enumValue(PREF_DOCK_SURFACE, DesktopCustomization.Default.dockSurfaceStyle),
        dockOffsetDp = prefs.getInt(PREF_DOCK_OFFSET, DesktopCustomization.Default.dockOffsetDp).coerceIn(0, 48),
        finderEnabled = prefs.getBoolean(PREF_FINDER_ENABLED, DesktopCustomization.Default.finderEnabled),
        finderHeightDp = prefs.getInt(PREF_FINDER_HEIGHT, DesktopCustomization.Default.finderHeightDp).coerceIn(22, 52),
        finderOpacityPercent = prefs.getInt(PREF_FINDER_OPACITY, DesktopCustomization.Default.finderOpacityPercent).coerceIn(20, 100),
        finderShowDate = prefs.getBoolean(PREF_FINDER_DATE, DesktopCustomization.Default.finderShowDate),
        finderShowSeconds = prefs.getBoolean(PREF_FINDER_SECONDS, DesktopCustomization.Default.finderShowSeconds),
        finderShowBattery = prefs.getBoolean(PREF_FINDER_BATTERY, DesktopCustomization.Default.finderShowBattery),
        finderShowCoreStatus = prefs.getBoolean(PREF_FINDER_CORE, DesktopCustomization.Default.finderShowCoreStatus),
        bottomBarEnabled = prefs.getBoolean(PREF_BOTTOM_ENABLED, DesktopCustomization.Default.bottomBarEnabled),
        bottomBarDirection = enumValue(PREF_BOTTOM_DIRECTION, DesktopCustomization.Default.bottomBarDirection),
        bottomBarSizePercent = prefs.getInt(PREF_BOTTOM_SIZE, DesktopCustomization.Default.bottomBarSizePercent).coerceIn(75, 140),
        bottomBarOpacityPercent = prefs.getInt(PREF_BOTTOM_OPACITY, DesktopCustomization.Default.bottomBarOpacityPercent).coerceIn(20, 100),
        startMenuStyle = enumValue(PREF_START_STYLE, DesktopCustomization.Default.startMenuStyle),
        windowBackend = enumValue(PREF_WINDOW_BACKEND, DesktopCustomization.Default.windowBackend),
        multiInstanceEnabled = prefs.getBoolean(PREF_MULTI_INSTANCE, DesktopCustomization.Default.multiInstanceEnabled),
    )

    fun save(value: DesktopCustomization) {
        prefs.edit()
            .putString(PREF_DOCK_DIRECTION, value.dockDirection.name)
            .putInt(PREF_DOCK_SIZE, value.dockSizePercent)
            .putInt(PREF_DOCK_OPACITY, value.dockOpacityPercent)
            .putString(PREF_DOCK_SURFACE, value.dockSurfaceStyle.name)
            .putInt(PREF_DOCK_OFFSET, value.dockOffsetDp)
            .putBoolean(PREF_FINDER_ENABLED, value.finderEnabled)
            .putInt(PREF_FINDER_HEIGHT, value.finderHeightDp)
            .putInt(PREF_FINDER_OPACITY, value.finderOpacityPercent)
            .putBoolean(PREF_FINDER_DATE, value.finderShowDate)
            .putBoolean(PREF_FINDER_SECONDS, value.finderShowSeconds)
            .putBoolean(PREF_FINDER_BATTERY, value.finderShowBattery)
            .putBoolean(PREF_FINDER_CORE, value.finderShowCoreStatus)
            .putBoolean(PREF_BOTTOM_ENABLED, value.bottomBarEnabled)
            .putString(PREF_BOTTOM_DIRECTION, value.bottomBarDirection.name)
            .putInt(PREF_BOTTOM_SIZE, value.bottomBarSizePercent)
            .putInt(PREF_BOTTOM_OPACITY, value.bottomBarOpacityPercent)
            .putString(PREF_START_STYLE, value.startMenuStyle.name)
            .putString(PREF_WINDOW_BACKEND, value.windowBackend.name)
            .putBoolean(PREF_MULTI_INSTANCE, value.multiInstanceEnabled)
            .apply()
    }

    fun reset(): DesktopCustomization = DesktopCustomization.Default.also(::save)

    private inline fun <reified T : Enum<T>> enumValue(key: String, fallback: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, fallback.name).orEmpty()) }.getOrDefault(fallback)

    private companion object {
        const val PREFS_NAME = "androiddesktop.customization.v1"
        const val PREF_DOCK_DIRECTION = "dock_direction"
        const val PREF_DOCK_SIZE = "dock_size_percent"
        const val PREF_DOCK_OPACITY = "dock_opacity_percent"
        const val PREF_DOCK_SURFACE = "dock_surface_style"
        const val PREF_DOCK_OFFSET = "dock_offset_dp"
        const val PREF_FINDER_ENABLED = "finder_enabled"
        const val PREF_FINDER_HEIGHT = "finder_height_dp"
        const val PREF_FINDER_OPACITY = "finder_opacity_percent"
        const val PREF_FINDER_DATE = "finder_show_date"
        const val PREF_FINDER_SECONDS = "finder_show_seconds"
        const val PREF_FINDER_BATTERY = "finder_show_battery"
        const val PREF_FINDER_CORE = "finder_show_core_status"
        const val PREF_BOTTOM_ENABLED = "bottom_bar_enabled"
        const val PREF_BOTTOM_DIRECTION = "bottom_bar_direction"
        const val PREF_BOTTOM_SIZE = "bottom_bar_size_percent"
        const val PREF_BOTTOM_OPACITY = "bottom_bar_opacity_percent"
        const val PREF_START_STYLE = "start_menu_style"
        const val PREF_WINDOW_BACKEND = "window_backend"
        const val PREF_MULTI_INSTANCE = "window_multi_instance"
    }
}
