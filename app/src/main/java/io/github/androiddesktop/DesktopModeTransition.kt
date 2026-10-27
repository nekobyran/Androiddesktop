package io.github.androiddesktop

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.roundToInt

/** Captures the current scene before a profile change, then reveals the reflowed live scene. */
class DesktopModeTransition(private val window: Window, private val root: FrameLayout) {
    private var generation = 0L
    private var animator: ValueAnimator? = null
    private var overlay: ImageView? = null
    private var frame: Bitmap? = null

    fun change(apply: () -> Unit) {
        val epoch = ++generation
        if (AppMotion.reducedMotion(root.context) || root.width == 0 || root.height == 0) {
            clear(); apply(); return
        }
        val scale = minOf(1f, 1280f / maxOf(root.width, root.height))
        val bitmap = Bitmap.createBitmap((root.width * scale).roundToInt(), (root.height * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        fun captured(success: Boolean) {
            if (epoch != generation) { bitmap.recycle(); return }
            clear()
            if (!success) { bitmap.recycle(); apply(); return }
            frame = bitmap
            val image = ImageView(root.context).apply {
                setImageBitmap(bitmap); scaleType = ImageView.ScaleType.FIT_XY
                layout(0, 0, root.width, root.height)
                contentDescription = "androiddesktop-mode-transition"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            overlay = image
            root.overlay.add(image)
            apply()
            root.postOnAnimation {
                if (epoch != generation) return@postOnAnimation
                animator = ValueAnimator.ofFloat(1f, 0f).apply {
                    duration = 240L; interpolator = MotionTokens.EaseOut
                    addUpdateListener { image.alpha = it.animatedValue as Float }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) { if (epoch == generation) clear() }
                    })
                    start()
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                PixelCopy.request(window, bitmap, { captured(it == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
            } catch (_: IllegalArgumentException) {
                // Before the first draw there is no backing Surface to capture.
                // Apply the requested state through the existing capture-failure path.
                captured(false)
            }
        } else { val canvas = Canvas(bitmap); canvas.scale(scale, scale); root.draw(canvas); captured(true) }
    }
    fun clear() {
        animator?.removeAllListeners(); animator?.cancel(); animator = null
        overlay?.let { image -> root.overlay.remove(image); image.setImageDrawable(null) }; overlay = null
        frame?.recycle(); frame = null
    }
    fun dispose() { generation++; clear() }
}
