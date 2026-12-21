package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.FrameLayout
import android.widget.ImageView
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
    val perDisplay: Boolean = false,
    val screens: Map<String, ScreenPaper> = emptyMap(),
) {
    internal fun resolve(key: String, images: List<String>): ScreenPaper {
        val override = if (perDisplay) screens[key] else null
        val sourceId = sequenceOf(override?.source, source).filterNotNull()
            .firstOrNull { it == BUILT_IN_WALLPAPER_ID || it in images }
        return ScreenPaper(if (follow) null else sourceId, override?.scale ?: scale)
    }

    internal fun choose(key: String, image: String? = null, mode: WallpaperScaleMode? = null): OverviewPaper {
        if (key.isEmpty()) return copy(source = image ?: source, scale = mode ?: scale)
        val old = screens[key] ?: ScreenPaper()
        val next = ScreenPaper(image ?: old.source, mode ?: old.scale)
        return copy(screens = screens + (key to next))
    }

    internal fun save(editor: SharedPreferences.Editor) = editor
        .putBoolean("overview_per_display", perDisplay)
        .putString("overview_screens", ScreenPaper.encode(screens))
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
            perDisplay = prefs.getBoolean("overview_per_display", false),
            screens = ScreenPaper.decode(prefs.getString("overview_screens", null) ?: "{}"),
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
    private val images = state.wallpaperUris
    private var selection = style.resolve("", images)
    private var screen: String? = null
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
    }

    private val refresh: () -> Unit = {
        if (controller != null) image.setImageDrawable(controller.overviewImage(selection.scale ?: style.scale))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindDisplay()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (isAttachedToWindow) bindDisplay()
    }

    private fun bindDisplay() {
        val key = display?.overviewKey() ?: return
        if (screen == key) return
        screen = key
        val selected = style.resolve(key, images)
        selection = selected
        image.scaleType = WallpaperRenderSettings(scaleMode = selected.scale ?: style.scale).imageScaleType()
        if (selected.source == null) {
            controller?.overviewChanged = refresh
            refresh()
        } else {
            if (controller != null && controller.overviewChanged === refresh) controller.overviewChanged = null
            image.setImageDrawable(DesktopWallpaperDrawable())
            loadStillWallpaper(image, selected.source) { bitmap ->
                if (selection === selected) image.setImageBitmap(bitmap)
            }
        }
    }

    override fun onDetachedFromWindow() {
        screen = null
        if (controller != null && controller.overviewChanged === refresh) controller.overviewChanged = null
        super.onDetachedFromWindow()
    }
}
