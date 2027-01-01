package io.github.androiddesktop

import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import io.github.androiddesktop.media.MediaWorkbench
import io.github.androiddesktop.media.mediaDp
import kotlin.math.roundToInt

/** The rail is a sibling, so it neither resizes nor covers the preview. */
internal fun BorderlessDesktopWindow.bindMediaWindow(
    bench: MediaWorkbench, sizeRemembered: () -> Boolean, focused: () -> Boolean,
) {
    fitMediaWindow = true
    bench.attachWindowTools()
    val rail = bench.outsideTools
    val gap = mediaDp(6)
    val railWidth = mediaDp(58)
    val reserve = railWidth + gap * 2
    var fittedAspect = 0f
    var inset = -1
    var fittedWidth = 0
    val observer = object : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnPreDrawListener(this)
            view.post {
                val layer = parent as? FrameLayout ?: return@post
                if (rail.parent == null && view.isAttachedToWindow) {
                    rail.visibility = View.INVISIBLE
                    layer.addView(rail, FrameLayout.LayoutParams(railWidth, 1))
                }
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnPreDrawListener(this)
            val layer = rail.parent as? FrameLayout ?: return
            rail.visibility = View.INVISIBLE
            layer.post { if (!view.isAttachedToWindow) layer.removeView(rail) }
        }

        override fun onPreDraw(): Boolean {
            val layer = parent as? FrameLayout ?: return true
            val desktop = !bench.mobile && bench.isShown && isShown
            if (!desktop) {
                rail.visibility = View.INVISIBLE
                inset = -1
                return true
            }
            val bounds = currentBounds()
            val aspect = bench.aspect
            val topInset = contentTopInsetPx()
            if (canFitMedia && aspect > 0f && (aspect != fittedAspect || inset != topInset) && !sizeRemembered()) {
                val maxW = (layer.width - reserve - gap).coerceAtLeast(1)
                val maxH = (layer.height - topInset - 2 * gap).coerceAtLeast(1)
                val widthLimit = if (fittedAspect == aspect && fittedWidth != bounds.width()) {
                    bounds.width()
                } else mediaDp(960)
                val w = minOf(maxW, widthLimit, (maxH * aspect).roundToInt()).coerceAtLeast(1)
                val h = (w / aspect).roundToInt() + topInset
                val x = (bounds.centerX() - w / 2).coerceIn(0, (layer.width - reserve - w).coerceAtLeast(0))
                val y = (bounds.centerY() - h / 2).coerceAtLeast(0)
                fittedAspect = aspect
                inset = topInset
                fittedWidth = w
                applyWindowBounds(Rect(x, y, x + w, y + h))
                return false
            }
            if (rail.parent !== layer) return true
            val show = focused() && alpha > 0f
            val gutter = if (show && bounds.right + reserve > layer.width) reserve else 0
            if (bench.railInset != gutter) {
                bench.railInset = gutter
                bench.requestLayout()
                return false
            }
            rail.visibility = if (show) View.VISIBLE else View.INVISIBLE
            if (!show) return true
            val heightLimit = height.coerceAtLeast(1)
            val params = rail.layoutParams
            if (params.height != heightLimit) {
                params.height = heightLimit
                rail.layoutParams = params
            }
            val rightEdge = x + width * scaleX
            rail.x = rightEdge + gap - gutter
            rail.y = y
            rail.alpha = alpha
            rail.z = z + 1f
            return true
        }
    }
    bench.onToolsVisibilityChanged = ::setMediaToolsVisible
    refitMedia = { fittedAspect = 0f; requestLayout() }
    bench.onAspectChanged = { requestLayout() }
    addOnAttachStateChangeListener(observer)
}
