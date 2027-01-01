package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassView

/** 公用外轮廓。内层按实际内缩量减小半径。 */
internal object DesktopShape {
    const val RADIUS_DP = 24
    const val ATTACHED_RADIUS_DP = 12

    fun px(context: Context, valueDp: Int = RADIUS_DP): Int =
        (valueDp * context.resources.displayMetrics.density).toInt()
}

internal class DesktopWindowSurface(
    private val unit: Float,
    private val scale: Float,
) : android.graphics.drawable.GradientDrawable() {
    init {
        cornerRadius = DesktopShape.RADIUS_DP * unit * scale
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        val half = minOf(bounds.width(), bounds.height()) / 2f
        if (half <= 0 || scale == 0f) return
        val normal = minOf(half, DesktopShape.RADIUS_DP * unit) * scale
        cornerRadius = nestedRadius(bounds, half) ?: normal
    }

    private fun nestedRadius(bounds: android.graphics.Rect, half: Float): Float? {
        var owner = callback
        while (owner is Drawable) owner = owner.callback
        var child = owner as? View ?: return null
        var left = bounds.left
        var top = bounds.top
        while (true) {
            val parent = child.parent as? View ?: return null
            left += child.left
            top += child.top
            val frame = parent.background as? android.graphics.drawable.GradientDrawable
            if (frame != null && frame.cornerRadius > 0f) {
                val dx = minOf(left, parent.width - left - bounds.width())
                val dy = minOf(top, parent.height - top - bounds.height())
                val radius = frame.cornerRadius
                if (minOf(dx, dy) < 0 || maxOf(dx, dy) >= radius) return null
                val minimum = 2f * unit * scale
                val inner = if (kotlin.math.abs(dx - dy) <= 1) radius - dx else minimum
                return minOf(half, maxOf(minimum, inner))
            }
            child = parent
        }
    }
}

/** 侧栏选中项的位置与高度共享同一回弹进度。 */
internal object DesktopSpring {
    fun morph(
        host: View,
        fromTop: Float,
        fromHeight: Float,
        toTop: Float,
        toHeight: Float,
        animate: Boolean,
        onFrame: (top: Float, height: Float) -> Unit,
    ): ValueAnimator? {
        if (!animate || AppMotion.reducedMotion(host.context) ||
            (kotlin.math.abs(fromTop - toTop) < 0.5f && kotlin.math.abs(fromHeight - toHeight) < 0.5f)
        ) {
            onFrame(toTop, toHeight)
            return null
        }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionTokens.ContentSwitchMs
            interpolator = MotionTokens.Underdamped
            addUpdateListener { frame ->
                val p = frame.animatedFraction
                onFrame(
                    fromTop + (toTop - fromTop) * p,
                    fromHeight + (toHeight - fromHeight) * p,
                )
            }
            start()
        }
    }
}

/**
 * 内凹附着标签形状：顶部圆角接入内容，底部两角以 concave 连接弧贴到下方表面。
 * 来源为项目既有 DMS Connected 连接弧（[DmsConnectedPopout] / [AttachedBarCard]）的同一套几何。
 */
internal class ConcaveTagDrawable(
    private val fillColor: Int,
    private val radiusPx: Float,
    private val strokeColor: Int? = null,
    private val strokeWidthPx: Int = 0,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = strokeColor ?: android.graphics.Color.TRANSPARENT
        strokeWidth = strokeWidthPx.toFloat()
    }
    private val path = Path()
    private val boundsF = RectF()

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        boundsF.set(bounds)
        val w = boundsF.width()
        val h = boundsF.height()
        val r = radiusPx.coerceAtMost(kotlin.math.min(w / 2f, h / 2f))
        path.reset()
        // 底部两角向上内凹，读作贴在下方表面上的标签页。
        path.moveTo(boundsF.left, boundsF.bottom)
        path.quadTo(boundsF.left + r, boundsF.bottom, boundsF.left + r, boundsF.bottom - r)
        path.lineTo(boundsF.left + r, boundsF.top + r)
        path.quadTo(boundsF.left + r, boundsF.top, boundsF.left + 2f * r, boundsF.top)
        path.lineTo(boundsF.right - 2f * r, boundsF.top)
        path.quadTo(boundsF.right - r, boundsF.top, boundsF.right - r, boundsF.top + r)
        path.lineTo(boundsF.right - r, boundsF.bottom - r)
        path.quadTo(boundsF.right - r, boundsF.bottom, boundsF.right, boundsF.bottom)
        path.close()
        canvas.drawPath(path, fill)
        if (strokeWidthPx > 0 && strokeColor != null) canvas.drawPath(path, stroke)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        stroke.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
        stroke.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 液态玻璃材质。使用 QWEA0/Liquid-Glass-Android（MIT）现成 View 实现。
 *
 * AAR 只打包 arm64-v8a / armeabi-v7a 原生模糊库；x86 / x86_64 上不实例化该 View，
 * 由调用方回退到现有 [eightbitlab.com.blurview.BlurView]，避免模拟器因缺 .so 崩溃。
 */
internal object DesktopLiquidGlass {
    val available: Boolean by lazy {
        Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "armeabi-v7a" }
    }

    fun create(context: Context, radiusDp: Int = DesktopShape.RADIUS_DP): LiquidGlassView? {
        if (!available) return null
        return runCatching {
            LiquidGlassView(context).apply {
                cornerRadius = DesktopShape.px(context, radiusDp).toFloat()
                material = GlassMaterial.CLEAR
                bevelWidth = DesktopShape.px(context, 10).toFloat()
                refractionHeight = DesktopShape.px(context, 10).toFloat()
                dispersionStrength = 0.08f
                enableSensorHighlight = true
                enableAdaptiveTint = true
                enableBackdropBlur = true
            }
        }.getOrNull()
    }
}
