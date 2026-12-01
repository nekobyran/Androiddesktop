package io.github.androiddesktop

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.os.Bundle
import kotlin.math.roundToInt

/** Android persistence boundary for independent display profiles; policy is owned by Rust. */
object GlobalUiScale {
    const val StepPercent = 5
    const val SystemPercent = 100
    const val DefaultPercent = 100
    /** Windows 桌面默认 200%；系统 100% 作为独立预设保留。 */
    const val DesktopDefaultPercent = 200
    private const val PrefsName = "androiddesktop_ui"
    private const val MobileScale = "mobile_scale_percent"
    private const val MobileScaleExplicit = "mobile_scale_explicit"
    private const val MobileScaleMigrated = "mobile_scale_default_100"
    private const val DesktopScale = "desktop_scale_percent"
    private const val MobileFont = "mobile_font_percent"
    private const val DesktopFont = "desktop_font_percent"

    data class Profile(val mode: DesktopDisplayMode, val scale: Int, val font: Int,
        val densityDpi: Int, val fontScale: Float, val widthDp: Int, val heightDp: Int)

    fun mode(context: Context): DesktopDisplayMode = DesktopCustomizationStore(context).displayMode()
    fun range(context: Context): IntRange = if (mode(context) == DesktopDisplayMode.Desktop) 75..250 else 50..125
    fun defaultPercent(context: Context): Int = defaultScale(mode(context))
    fun percent(context: Context): Int = scale(context, mode(context))
    fun scale(context: Context, mode: DesktopDisplayMode): Int {
        initializeProfiles(context)
        val key = if (mode == DesktopDisplayMode.Desktop) DesktopScale else MobileScale
        val value = context.getSharedPreferences(PrefsName, 0).getInt(key, defaultScale(mode))
        return DesktopCoreNative.normalizeDisplayScale(mode == DesktopDisplayMode.Desktop, value)
    }
    fun font(context: Context, mode: DesktopDisplayMode): Int {
        initializeProfiles(context)
        return DesktopCoreNative.normalizeDisplayFont(context.getSharedPreferences(PrefsName, 0)
            .getInt(if (mode == DesktopDisplayMode.Desktop) DesktopFont else MobileFont, 100))
    }
    fun setPercent(context: Context, value: Int): Int = setScale(context, mode(context), value)
    fun setScale(context: Context, mode: DesktopDisplayMode, value: Int): Int {
        initializeProfiles(context)
        val normalized = DesktopCoreNative.normalizeDisplayScale(mode == DesktopDisplayMode.Desktop, value)
        context.getSharedPreferences(PrefsName, 0).edit().apply {
            putInt(if (mode == DesktopDisplayMode.Desktop) DesktopScale else MobileScale, normalized)
            if (mode == DesktopDisplayMode.Android) putBoolean(MobileScaleExplicit, true)
            apply()
        }
        return normalized
    }
    fun setFont(context: Context, mode: DesktopDisplayMode, value: Int): Int {
        initializeProfiles(context)
        val normalized = DesktopCoreNative.normalizeDisplayFont(value)
        context.getSharedPreferences(PrefsName, 0).edit().putInt(if (mode == DesktopDisplayMode.Desktop) DesktopFont else MobileFont, normalized).apply()
        return normalized
    }
    fun reset(context: Context) {
        context.getSharedPreferences(PrefsName, 0).edit().putInt(DesktopScale, defaultScale(DesktopDisplayMode.Desktop))
            .putInt(DesktopFont, 100).putInt(MobileScale, defaultScale(DesktopDisplayMode.Android))
            .putInt(MobileFont, 100)
            .putBoolean(MobileScaleExplicit, false).putBoolean(MobileScaleMigrated, true)
            .remove("global_scale_percent").apply()
    }
    fun profile(platform: Context, mode: DesktopDisplayMode = mode(platform)): Profile {
        val source = platform.resources.configuration
        val preferences = platform.getSharedPreferences(PrefsName, 0)
        if (preferences.contains("device_font_permille")) preferences.edit().remove("device_font_permille").apply()
        // The core changes the lease and font together; bypass NameValueCache's delayed generations.
        val currentPhoneFont = platform.contentResolver.call(Settings.System.CONTENT_URI, "GET_system", Settings.System.FONT_SCALE, Bundle())
            ?.getString("value")?.toFloat() ?: 1f
        val lease = platform.contentResolver.call(Settings.Secure.CONTENT_URI, "GET_secure", "androiddesktop_font_lease_v1", Bundle())
            ?.getString("value")?.split('|')
        val phoneFont = if (lease != null && currentPhoneFont == lease[1].toFloat()) lease[0].toFloat() else currentPhoneFont
        val scale = scale(platform, mode)
        val font = font(platform, mode)
        val values = DesktopCoreNative.displayScaleProfile(mode == DesktopDisplayMode.Desktop,
            source.densityDpi, (phoneFont * 1000).roundToInt(), scale, font, source.screenWidthDp, source.screenHeightDp)
        return Profile(mode, scale, font, values[0], values[1] / 1000f, values[2], values[3])
    }
    fun configuration(platform: Context, profile: Profile): Configuration = Configuration(platform.resources.configuration).apply {
        densityDpi = profile.densityDpi
        fontScale = profile.fontScale
        screenWidthDp = profile.widthDp
        screenHeightDp = profile.heightDp
        smallestScreenWidthDp = minOf(profile.widthDp, profile.heightDp)
    }
    fun wrap(base: Context): Context = base.createConfigurationContext(configuration(base, profile(base)))
    fun effectiveDensityDpi(context: Context): Int = context.resources.configuration.densityDpi
    fun summary(context: Context): String {
        val config = context.resources.configuration
        val title = if (mode(context) == DesktopDisplayMode.Desktop) "Windows 桌面" else "移动"
        return "$title ${percent(context)}% · ${config.densityDpi} dpi · 文字 ${font(context, mode(context))}% · ${config.screenWidthDp}×${config.screenHeightDp} dp"
    }
    private fun defaultScale(mode: DesktopDisplayMode): Int =
        if (mode == DesktopDisplayMode.Desktop) DesktopDefaultPercent else DefaultPercent

    private fun initializeProfiles(context: Context) {
        val prefs = context.getSharedPreferences(PrefsName, 0)
        if (!prefs.contains(MobileScale)) {
            val oldMobileScale = prefs.getInt("global_scale_percent", DefaultPercent)
            prefs.edit().putInt(MobileScale, DesktopCoreNative.normalizeDisplayScale(false, oldMobileScale))
                .putInt(DesktopScale, defaultScale(DesktopDisplayMode.Desktop))
                .putInt(MobileFont, 100).putInt(DesktopFont, 100)
                .remove("global_scale_percent").apply()
        }
        if (!prefs.getBoolean(MobileScaleMigrated, false)) {
            val editor = prefs.edit().putBoolean(MobileScaleMigrated, true)
            if (prefs.getInt(MobileScale, DefaultPercent) == 80 &&
                !prefs.getBoolean(MobileScaleExplicit, false)) {
                editor.putInt(MobileScale, DefaultPercent)
            }
            editor.apply()
        }
    }
}
