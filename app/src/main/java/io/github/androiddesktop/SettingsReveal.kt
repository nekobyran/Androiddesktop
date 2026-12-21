package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import kotlin.math.roundToInt

internal class SettingsReveal {
    private var request = 0
    private var animation: ValueAnimator? = null

    fun cancel() {
        request++
        animation?.cancel()
        animation = null
    }

    private fun View.hasLabel(label: String): Boolean {
        if (visibility != View.VISIBLE) return false
        if (this is TextView && text.toString() == label) return true
        if (contentDescription?.toString()?.substringBefore('，') == label) return true
        return this is ViewGroup && children.any { it.hasLabel(label) }
    }

    private fun controlFor(label: String) = when (label) {
        "概览背景图片" -> "跟随桌面壁纸"
        "恢复全局壁纸和缩放" -> "配置显示器"
        "配置显示器" -> "按显示器设置概览壁纸"
        "按显示器设置概览壁纸" -> "概览壁纸"
        "跟随桌面壁纸", "概览壁纸缩放", "概览壁纸模糊", "概览壁纸调暗", "概览壁纸饱和度", "概览壁纸对比度" -> "概览壁纸"
        "安全类型", "频率", "链路速度" -> "连接信息"
        "当前网络", "附近网络" -> "Wi-Fi"
        "刷新附近网络" -> "附近网络"
        "边框不透明度" -> "表面边框"
        "白天开始", "夜间开始", "白天轮换", "夜间轮换" -> "昼夜不同轮换"
        "壁纸轮换间隔", "昼夜不同轮换", "参与轮换" -> "壁纸轮换"
        "网络图片 / 图片 API" -> "壁纸来源"
        "自定义 Material 种子色" -> "Material 莫奈取色"
        "标题栏模糊半径" -> "应用窗口标题栏高斯模糊"
        "三段最小间距", "三段左右内边距" -> "布局模式"
        "允许上岛的应用" -> "限制通知上岛"
        "沉浸模式延迟显示时间" -> "Dock 空闲时使用沉浸模式"
        else -> null
    }

    fun show(scroll: ScrollView, label: String, onLocated: () -> Unit) {
        cancel()
        val current = request
        fun locate() {
            if (current != request) return
            if (!scroll.isLaidOut || scroll.height == 0 || !scroll.isShown) {
                scroll.doOnPreDraw { locate() }
                return
            }
            val list = scroll.getChildAt(0) as ViewGroup
            fun row(name: String): View? {
                val translated = scroll.context.desktopText(name)
                return list.children.firstOrNull { it.hasLabel(translated) || translated != name && it.hasLabel(name) }
            }
            var name = label
            var target = row(name)
            while (target == null) {
                name = controlFor(name) ?: break
                target = row(name)
            }
            val density = scroll.resources.displayMetrics.density
            scroll.scrollTo(0, ((target?.top ?: 0) - 12 * density).roundToInt())
            onLocated()
            if (name != label || target == null) {
                val message = if (target == null) "当前模式下不显示“$label”" else "要查看“$label”，请先检查“$name”"
                Toast.makeText(scroll.context, message, Toast.LENGTH_SHORT).show()
            }
            if (target != null) {
                target.announceForAccessibility(scroll.context.desktopText(name))
                highlight(target, density)
            }
        }
        scroll.doOnPreDraw {
            // Focus restoration in a newly opened window can still scroll the first
            // child into view during traversal. Locate after that traversal finishes.
            scroll.post { locate() }
        }
    }

    internal fun highlight(row: View, density: Float) {
        val color = Material3Tokens.Primary
        // SettingsSearchAnchor uses Metrics.cornerM, independent of ConnectedRect.
        val radius = kotlin.math.floor(17 * 0.85f * density)
        val stroke = density.roundToInt()
        // Qt paints the border instead of the fill along the edge.
        val fill = GradientDrawable().apply {
            cornerRadius = radius - stroke
            setColor(ColorUtils.setAlphaComponent(color, 26))
        }
        val border = GradientDrawable().apply {
            // GradientDrawable strokes on the inset path. Qt measures the outside edge.
            cornerRadius = radius - stroke / 2f
            setStroke(stroke, ColorUtils.setAlphaComponent(color, 97))
        }
        val shape = LayerDrawable(arrayOf(fill, border)).apply {
            setLayerInset(0, stroke, stroke, stroke, stroke)
            setBounds(0, 0, row.width, row.height)
            alpha = 0
        }
        row.overlay.add(shape)
        animation = ValueAnimator.ofInt(0, 1300).apply {
            duration = 1300L
            interpolator = LinearInterpolator()
            addUpdateListener {
                val time = it.currentPlayTime.coerceIn(0, 1300)
                val level = (256 * minOf(time, 200L, 1300L - time) / 200).toInt()
                shape.alpha = (level * 255 + 127) / 256
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    row.overlay.remove(shape)
                    if (animation === animator) animation = null
                }
            })
        }
        animation?.start()
    }
}
