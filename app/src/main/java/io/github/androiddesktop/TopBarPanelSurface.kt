package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView
import eightbitlab.com.blurview.GlassScope
import kotlin.math.roundToInt

internal fun panelLayerColor(): Int = if (Material3Tokens.surfaces.blurEnabled) {
    ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 156)
} else Material3Tokens.SurfaceContainerHigh

/** Desktop sampling stays below the content and follows the same outline. */
internal fun topBarPanelSurface(
    context: Context,
    target: BlurTarget,
    config: DesktopCustomization,
    corner: Float,
): View {
    val style = config.finderSurfaceStyle
    val look = WindowAppearanceStore(context).region(SurfaceArea.Panel, config)
    if ((!config.surfaces.blurEnabled || !look.blur) && look.image == null) return View(context).apply {
        background = android.graphics.drawable.GradientDrawable().also { Material3Tokens.stylePanel(it) }
    }
    val opacity = when (style) {
        DesktopSurfaceStyle.Liquid -> 0.24f
        DesktopSurfaceStyle.Transparent -> 0.42f
        DesktopSurfaceStyle.Acrylic -> 0.56f
        DesktopSurfaceStyle.Gaussian -> 0.62f
        DesktopSurfaceStyle.Solid -> 0.78f
    }
    val tint = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainer,
        (config.surfaces.alpha(config.finderOpacityPercent) * opacity).roundToInt())
    if (look.image != null) return View(context).apply {
        background = wallpaperLayer(look, tint, config.surfaces.blurEnabled && look.blur)
    }
    return CroppedBlurView(context).apply {
        tag = "topbar-panel-blur"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (style == DesktopSurfaceStyle.Liquid) {
            glassScope = GlassScope.TopBar
            lensRadius = corner
            studioOpacity = config.finderOpacityPercent / 100f
        }
        val acrylic = style == DesktopSurfaceStyle.Acrylic
        val radius = look.radiusDp * resources.displayMetrics.density * if (acrylic) 1.25f else 1f
        setupWith(target, 1f, acrylic).setOverlayColor(tint).setBlurRadius(radius)
    }
}

/** The original live capsule remains the header. Only the outline and the detail layer change. */
internal class IslandContour(private val bar: DesktopTopBarLayout, private val host: FrameLayout) : ViewOutlineProvider() {
    private val capsule = bar.center
    private val material = bar.surfaceCenter
    private val position = IntArray(2)
    private val origin = IntArray(2)
    private val bounds = Rect()
    private val capsuleAlpha = capsule.alpha
    private val surfaceAlpha = material?.alpha
    private var corner = 0f

    init {
        host.outlineProvider = this
        capsule.alpha = 0f
        material?.alpha = 0f
    }

    override fun getOutline(view: View, outline: Outline) {
        outline.setRoundRect(bounds, corner)
    }

    fun frame(progress: Float, radius: Float, content: View?) {
        capsule.getLocationInWindow(position)
        (host.parent as View).getLocationInWindow(origin)
        origin[0] += host.left
        origin[1] += host.top
        val left = position[0] - origin[0]
        val top = position[1] - origin[1]
        // A clip cannot grow past its render node. Carry the spring peak on the whole surface.
        val overshoot = (progress - 1f).coerceAtLeast(0f)
        host.pivotX = left + capsule.width / 2f
        host.pivotY = 0f
        host.scaleX = 1f + overshoot * (host.width - capsule.width) / host.width.coerceAtLeast(1)
        host.scaleY = 1f + overshoot * (host.height - capsule.height) / host.height.coerceAtLeast(1)
        val remaining = (1f - progress).coerceAtLeast(0f)
        bounds.set(
            (left * remaining).roundToInt(),
            (top * remaining).roundToInt(),
            (host.width + (left + capsule.width - host.width) * remaining).roundToInt(),
            (host.height + (top + capsule.height - host.height) * remaining).roundToInt(),
        )
        corner = (radius + (capsule.height / 2f - radius) * remaining).coerceAtLeast(0f)
        content?.alpha = ((progress - 0.30f) / 0.70f).coerceIn(0f, 1f)
        content?.translationY = -capsule.height * remaining
        host.invalidateOutline()
        host.invalidate()
    }

    fun drawHeader(canvas: Canvas) {
        canvas.save()
        canvas.translate((position[0] - origin[0]).toFloat(), (position[1] - origin[1]).toFloat())
        capsule.draw(canvas)
        canvas.restore()
    }

    fun contains(x: Float, y: Float): Boolean {
        val localX = host.pivotX + (x - host.left - host.pivotX) / host.scaleX
        return bounds.contains(localX.toInt(), ((y - host.top) / host.scaleY).toInt())
    }

    fun release() {
        capsule.alpha = capsuleAlpha
        if (surfaceAlpha != null) material?.alpha = surfaceAlpha
    }
}
