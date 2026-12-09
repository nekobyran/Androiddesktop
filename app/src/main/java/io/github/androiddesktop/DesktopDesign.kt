package io.github.androiddesktop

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
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.example.liquidglass.GlassMaterial
import com.example.liquidglass.LiquidGlassView

/**
 * 全局形状与材质参数。
 *
 * 圆角唯一来源是控制中心选项（[DmsPanelCards.CornerRadiusDp]，12dp）。胶囊控件仍按高度取
 * 半径（圆角 = 高度 / 2），标签页的附着边使用同参数的 concave 连接弧。
 */
internal object DesktopShape {
    /** 控制中心 ActionTile 的圆角，也是全局卡片 / 输入框 / 弹窗 / 下拉的圆角。 */
    const val RADIUS_DP: Int = DmsPanelCards.CornerRadiusDp

    /** 标签页与承载面之间的内凹附着弧半径。 */
    const val ATTACHED_RADIUS_DP: Int = DmsPanelCards.CornerRadiusDp

    fun px(context: Context, valueDp: Int = RADIUS_DP): Int =
        (valueDp * context.resources.displayMetrics.density).toInt()
}

/**
 * 过阻尼弹簧位移动画。
 *
 * 刚度 420、阻尼比 1.08：过阻尼收敛，不回弹，也不会像普通 ValueAnimator 那样硬切。
 * 系统关闭动画时直接落到终态。
 */
internal object DesktopSpring {
    const val STIFFNESS = 420f
    const val DAMPING_RATIO = 1.08f

    fun morph(
        host: View,
        fromTop: Float,
        fromHeight: Float,
        toTop: Float,
        toHeight: Float,
        animate: Boolean,
        onFrame: (top: Float, height: Float) -> Unit,
    ): SpringAnimation? {
        if (!animate || AppMotion.reducedMotion(host.context) ||
            (kotlin.math.abs(fromTop - toTop) < 0.5f && kotlin.math.abs(fromHeight - toHeight) < 0.5f)
        ) {
            onFrame(toTop, toHeight)
            return null
        }
        val holder = FloatValueHolder(0f)
        val anim = SpringAnimation(holder).apply {
            spring = SpringForce(1f).apply {
                stiffness = STIFFNESS
                dampingRatio = DAMPING_RATIO
            }
            setMinimumVisibleChange(0.001f)
            addUpdateListener { _, value, _ ->
                val p = value
                onFrame(
                    fromTop + (toTop - fromTop) * p,
                    fromHeight + (toHeight - fromHeight) * p,
                )
            }
        }
        anim.start()
        return anim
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

    fun create(context: Context, radiusDp: Int = DesktopShape.RADIUS_DP): View? {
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
