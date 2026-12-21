package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.doOnAttach
import kotlin.math.roundToInt

data class OverviewPaper(
    val enabled: Boolean = false,
    val follow: Boolean = true,
    val source: String = BUILT_IN_WALLPAPER_ID,
    val scale: WallpaperScaleMode = WallpaperScaleMode.Crop,
    val blur: Int = 0,
    val dim: Int = 0,
    val saturation: Int = 100,
    val contrast: Int = 100,
) {
    internal fun save(editor: SharedPreferences.Editor) = editor
        .putBoolean("overview_enabled", enabled)
        .putBoolean("overview_follow", follow)
        .putString("overview_source", source)
        .putString("overview_scale", scale.name)
        .putInt("overview_blur", blur)
        .putInt("overview_dim", dim)
        .putInt("overview_saturation", saturation)
        .putInt("overview_contrast", contrast)

    companion object {
        internal fun load(prefs: SharedPreferences) = OverviewPaper(
            enabled = prefs.getBoolean("overview_enabled", false),
            follow = prefs.getBoolean("overview_follow", true),
            source = prefs.getString("overview_source", null) ?: BUILT_IN_WALLPAPER_ID,
            scale = WallpaperScaleMode.entries.firstOrNull { it.name == prefs.getString("overview_scale", null) }
                ?: WallpaperScaleMode.Crop,
            blur = prefs.getInt("overview_blur", 0).coerceIn(0, 100),
            dim = prefs.getInt("overview_dim", 0).coerceIn(0, 100),
            saturation = prefs.getInt("overview_saturation", 100).coerceIn(0, 200),
            contrast = prefs.getInt("overview_contrast", 100).coerceIn(50, 200),
        )
    }
}

/** Never capture the desktop or any window when choosing the overview background. */
internal class OverviewWallpaper(
    context: Context,
    state: DesktopCustomization,
    current: Drawable?,
    private val controller: DesktopWallpaperController? = null,
) : FrameLayout(context) {
    private val style = state.overviewPaper
    val image = ImageView(context)
    private val overflow = if (style.blur > 0 && Build.VERSION.SDK_INT >= 31)
        (64 * resources.displayMetrics.density).roundToInt() else 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        image.scaleType = WallpaperRenderSettings(scaleMode = style.scale).imageScaleType()
        image.setImageDrawable(if (style.follow && current != null) current else DesktopWallpaperDrawable())
        val colors = ColorMatrix().apply { setSaturation(style.saturation / 100f) }
        val contrast = style.contrast / 100f
        val dim = 1f - style.dim / 100f
        val gain = contrast * dim
        val bias = (1f - contrast) * 127.5f * dim
        colors.postConcat(ColorMatrix(floatArrayOf(
            gain,0f,0f,0f,bias,
            0f,gain,0f,0f,bias,
            0f,0f,gain,0f,bias,
            0f,0f,0f,1f,0f,
        )))
        if (style.saturation != 100 || style.contrast != 100 || style.dim != 0) {
            image.colorFilter = ColorMatrixColorFilter(colors)
        }
        if (Build.VERSION.SDK_INT >= 31 && overflow > 0) {
            val radius = 64f * style.blur / 100f
            image.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                radius, radius, android.graphics.Shader.TileMode.CLAMP))
        }
        addView(image, LayoutParams(-1, -1).apply {
            setMargins(-overflow, -overflow, -overflow, -overflow)
        })
        if (!style.follow) {
            val source = style.source.takeIf { it in state.wallpaperUris } ?: BUILT_IN_WALLPAPER_ID
            image.doOnAttach {
                loadStillWallpaper(image, source) { bitmap -> image.setImageBitmap(bitmap) }
            }
        }
    }

    private val refresh: () -> Unit = {
        if (controller != null) image.setImageDrawable(controller.overviewImage(style.scale))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (style.follow && controller != null) {
            controller.overviewChanged = refresh
            refresh()
        }
    }

    override fun onDetachedFromWindow() {
        if (controller != null && controller.overviewChanged === refresh) controller.overviewChanged = null
        super.onDetachedFromWindow()
    }
}
