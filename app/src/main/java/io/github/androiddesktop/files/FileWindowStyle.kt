package io.github.androiddesktop.files

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.AnimationSet
import android.view.animation.AlphaAnimation
import android.view.animation.TranslateAnimation
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.RecyclerView
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.PanelAppearance

/** 工具区保留壁纸色，正文提高底色覆盖率以便阅读。 */
internal class FileWindowStyle(val appearance: PanelAppearance) {
    val blurred = appearance.blurEnabled
    private val base = if (ColorUtils.calculateLuminance(Material3Tokens.Surface) < .5) Color.BLACK else Color.WHITE
    private val tint = ColorUtils.blendARGB(base, Material3Tokens.Primary, if (base == Color.BLACK) .09f else .04f)
    private val strength = appearance.backgroundOpacity.coerceIn(0, 100)
    val outer = if (blurred) ColorUtils.setAlphaComponent(tint, 80 + strength / 2) else Material3Tokens.SurfaceContainerLow
    val sidebar = if (blurred) ColorUtils.setAlphaComponent(tint, 42) else Color.TRANSPARENT
    val content = if (blurred) ColorUtils.setAlphaComponent(tint, 134 + strength / 2) else Material3Tokens.Surface
    val preview = if (blurred) ColorUtils.setAlphaComponent(tint, 110 + strength / 2) else Material3Tokens.SurfaceContainerLow

    fun panel(color: Int) = GradientDrawable().apply {
        setColor(color)
        setStroke(1, ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 95))
    }
}

internal class FilePageMotion(private val list: RecyclerView) {
    private var displayed: String? = null
    private val animator = object : DefaultItemAnimator() {
        override fun onAddStarting(item: RecyclerView.ViewHolder) {
            super.onAddStarting(item)
            enter(item.itemView, item.layoutPosition, false)
        }

        override fun onAddFinished(item: RecyclerView.ViewHolder) {
            item.itemView.clearAnimation()
            super.onAddFinished(item)
        }
    }.apply {
        addDuration = 260L
        removeDuration = 100L
        supportsChangeAnimations = false
    }

    fun prepare(path: String) {
        val entering = displayed != path && !AppMotion.reducedMotion(list.context)
        displayed = path
        list.itemAnimator = if (entering) animator else null
    }

    fun showTab() {
        if (AppMotion.reducedMotion(list.context)) return
        list.doOnPreDraw {
            if (list.isAnimating) return@doOnPreDraw
            repeat(list.childCount) { index -> enter(list.getChildAt(index), index, true) }
        }
    }

    private fun enter(row: View, index: Int, fade: Boolean) {
        row.startAnimation(AnimationSet(true).apply {
            if (fade) addAnimation(AlphaAnimation(0f, 1f))
            addAnimation(TranslateAnimation(0f, 0f, 10f * row.resources.displayMetrics.density, 0f))
            interpolator = android.view.animation.Interpolator { MotionTokens.EaseOut.getInterpolation(it) }
            duration = AppMotion.duration(row.context, 185L)
            startOffset = AppMotion.duration(row.context, index.coerceIn(0, 7) * 10L)
        })
    }
}
