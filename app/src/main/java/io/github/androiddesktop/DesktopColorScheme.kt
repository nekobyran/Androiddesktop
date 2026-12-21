package io.github.androiddesktop

import android.app.Activity
import android.app.UiModeManager
import android.content.res.Configuration
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.google.android.material.color.ColorResourcesOverride
import com.google.android.material.color.MaterialColorUtilitiesHelper
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.SchemeTonalSpot
import com.google.android.material.color.utilities.SchemeVibrant
import com.google.android.material.color.utilities.SchemeContent
import com.google.android.material.color.utilities.SchemeExpressive
import com.google.android.material.color.utilities.SchemeFidelity
import com.google.android.material.color.utilities.SchemeFruitSalad
import com.google.android.material.color.utilities.SchemeMonochrome
import com.google.android.material.color.utilities.SchemeNeutral
import com.google.android.material.color.utilities.SchemeRainbow

enum class DesktopColorScheme(val id: String, val label: String) {
    TonalSpot("scheme-tonal-spot", "音色斑点"),
    Vibrant("scheme-vibrant", "鲜艳"),
    Content("scheme-content", "内容"),
    Expressive("scheme-expressive", "具有表现力的"),
    Fidelity("scheme-fidelity", "保真"),
    FruitSalad("scheme-fruit-salad", "水果沙拉"),
    Monochrome("scheme-monochrome", "单色"),
    Neutral("scheme-neutral", "中性"),
    Rainbow("scheme-rainbow", "彩虹");

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: Content
    }
}

// Keep the Material Components 1.13 library-group bridge in one place.
// DynamicColorsOptions only exposes the Content variant for seed colors.
@Suppress("RestrictedApi")
internal fun DesktopColorScheme.palette(seed: Int, dark: Boolean, contrast: Double): DynamicScheme {
    val hct = Hct.fromInt(seed)
    return when (this) {
        DesktopColorScheme.TonalSpot -> SchemeTonalSpot(hct, dark, contrast)
        DesktopColorScheme.Vibrant -> SchemeVibrant(hct, dark, contrast)
        DesktopColorScheme.Content -> SchemeContent(hct, dark, contrast)
        DesktopColorScheme.Expressive -> SchemeExpressive(hct, dark, contrast)
        DesktopColorScheme.Fidelity -> SchemeFidelity(hct, dark, contrast)
        DesktopColorScheme.FruitSalad -> SchemeFruitSalad(hct, dark, contrast)
        DesktopColorScheme.Monochrome -> SchemeMonochrome(hct, dark, contrast)
        DesktopColorScheme.Neutral -> SchemeNeutral(hct, dark, contrast)
        DesktopColorScheme.Rainbow -> SchemeRainbow(hct, dark, contrast)
    }
}

@RequiresApi(Build.VERSION_CODES.R)
@Suppress("RestrictedApi")
internal fun DesktopColorScheme.applyTo(activity: Activity, seed: Int) {
    val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    val contrast = if (Build.VERSION.SDK_INT >= 34) {
        activity.getSystemService(UiModeManager::class.java).contrast.toDouble()
    } else 0.0
    val scheme = palette(seed, night == Configuration.UI_MODE_NIGHT_YES, contrast)
    val colors = MaterialColorUtilitiesHelper.createColorResourcesIdsToColorValues(scheme)
    if (ColorResourcesOverride.getInstance()?.applyIfPossible(activity, colors) != true) {
        Toast.makeText(activity, activity.desktopText("无法应用配色方案"), Toast.LENGTH_SHORT).show()
    }
}
