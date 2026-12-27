package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.animation.ValueAnimator
import androidx.core.animation.doOnEnd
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
    val effect: PaperEffect = PaperEffect.Fade,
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
        .putString("overview_transition", effect.key)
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
            effect = PaperEffect.available.firstOrNull { it.key == prefs.getString("overview_transition", null) }
                ?: PaperEffect.Fade,
            follow = prefs.getBoolean("overview_follow", true),
            source = prefs.getString("overview_source", null) ?: BUILT_IN_WALLPAPER_ID,
            scale = WallpaperScaleMode.parse(prefs.getString("overview_scale", null))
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
    val image = WallpaperImageView(context)
    private val outgoing = WallpaperImageView(context).apply { visibility = INVISIBLE }
    private val composition = FrameLayout(context)
    private val transition = state.wallpaperTransitions.copy(effect = style.effect)
    private val durationMs = state.wallpaperCrossfadeMs
    private var motion: ValueAnimator? = null
    private var queued: Drawable? = null
    private var showingSource = current != null
    private val overflow = if (style.blur > 0 && Build.VERSION.SDK_INT >= 31)
        (64 * resources.displayMetrics.density).roundToInt() else 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        image.mode = style.scale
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
            outgoing.colorFilter = ColorMatrixColorFilter(colors)
        }
        if (Build.VERSION.SDK_INT >= 31 && overflow > 0) {
            val radius = 64f * style.blur / 100f
            composition.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                radius, radius, android.graphics.Shader.TileMode.CLAMP))
        }
        composition.addView(outgoing, LayoutParams(-1, -1))
        composition.addView(image, LayoutParams(-1, -1))
        addView(composition, LayoutParams(-1, -1).apply {
            setMargins(-overflow, -overflow, -overflow, -overflow)
        })
    }

    private val refresh: () -> Unit = {
        if (controller != null) show(controller.overviewImage())
    }

    private fun show(next: Drawable) {
        val previous = image.drawable
        // A live wallpaper layer points to the current video/WebView, never to a frozen outgoing frame.
        val live = next is eightbitlab.com.blurview.WallpaperLayerDrawable ||
            previous is eightbitlab.com.blurview.WallpaperLayerDrawable
        if (motion != null && !live) {
            queued = next
            return
        }
        if (showingSource && ((previous is BitmapDrawable && next is BitmapDrawable && previous.bitmap === next.bitmap) ||
            (previous is DesktopWallpaperDrawable && next is DesktopWallpaperDrawable))) return
        val effect = transition.pick()
        val animate = showingSource && previous != null && !live && durationMs > 0 &&
            effect != PaperEffect.None && !AppMotion.reducedMotion(context)
        showingSource = true
        stopBlend()
        image.setImageDrawable(next)
        if (!animate) return
        outgoing.mode = image.mode
        outgoing.setImageDrawable(previous)
        outgoing.visibility = VISIBLE
        image.alpha = 0f
        val animation = wallpaperBlend(image, outgoing, transition, effect, durationMs, WallpaperRenderSettings.Default)
        motion = animation
        animation.doOnEnd {
            val pending = queued
            stopBlend()
            if (pending != null) show(pending)
        }
        animation.start()
    }

    private fun stopBlend() {
        queued = null
        motion?.removeAllListeners()
        motion?.cancel()
        motion = null
        image.canvasMask = null
        if (Build.VERSION.SDK_INT >= 31) {
            image.setRenderEffect(null)
            outgoing.setRenderEffect(null)
        }
        image.alpha = 1f
        outgoing.visibility = INVISIBLE
        outgoing.setImageDrawable(null)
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
        image.mode = selected.scale ?: style.scale
        if (selected.source == null) {
            controller?.overviewChanged = refresh
            refresh()
        } else {
            if (controller != null && controller.overviewChanged === refresh) controller.overviewChanged = null
            if (!showingSource || selected.source == BUILT_IN_WALLPAPER_ID) show(DesktopWallpaperDrawable())
            loadStillWallpaper(image, selected.source) { bitmap ->
                if (isAttachedToWindow && selection === selected) show(BitmapDrawable(resources, bitmap))
            }
        }
    }

    override fun onDetachedFromWindow() {
        stopBlend()
        screen = null
        if (controller != null && controller.overviewChanged === refresh) controller.overviewChanged = null
        super.onDetachedFromWindow()
    }
}
