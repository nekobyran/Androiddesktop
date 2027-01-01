package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.view.View
import android.widget.FrameLayout
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView
import eightbitlab.com.blurview.WallpaperLayerDrawable

/** The desktop target contains this window. Only the separate wallpaper target is cycle-free. */
internal class SettingsBackdrop(
    private val surface: FrameLayout,
    private val wallpaper: BlurTarget,
    private val icons: BlurTarget,
    private val workspace: FrameLayout,
    private val windowId: Int,
    private val isSettings: (Int) -> Boolean,
) {
    private val iconLayer = WallpaperLayerDrawable(icons)
    private var blur: CroppedBlurView? = null
    private var wallpaperOnly = true
    private val mapping = Matrix()
    private val bounds = RectF()
    private val below = ArrayList<BorderlessDesktopWindow>()
    private val sources = mutableSetOf<BorderlessDesktopWindow>()

    init {
        surface.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = releaseSources()
        })
    }

    private fun releaseSources() {
        sources.forEach { it.releaseBackdrop(windowId) }
        sources.clear()
    }

    fun apply(style: PanelAppearance) {
        val visible = style.backgroundOpacity < 100 && style.blurEnabled
        if (!visible || wallpaperOnly != style.wallpaperOnly) {
            releaseSources()
            blur?.let {
                it.drawBelow = null
                surface.removeView(it)
            }
            blur = null
        }
        if (!visible || blur != null) return
        wallpaperOnly = style.wallpaperOnly
        blur = CroppedBlurView(surface.context).also {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            it.drawBelow = ::drawWindows
            it.setupWith(wallpaper, 1f, false).setOverlayColor(Color.TRANSPARENT).setBlurRadius(22f)
            surface.addView(it, 0, FrameLayout.LayoutParams(-1, -1))
        }
    }

    // Always omit settings frames, even when multiple settings windows overlap.
    private fun drawWindows(canvas: Canvas) {
        val layer = blur ?: return
        if (android.os.Build.VERSION.SDK_INT < 31 || !layer.isShown) return releaseSources()
        var ancestor = surface.parent
        while (ancestor != null && ancestor !is BorderlessDesktopWindow) ancestor = ancestor.parent
        val owner = ancestor as? BorderlessDesktopWindow ?: return
        val ownerIndex = workspace.indexOfChild(owner)
        if (ownerIndex < 0 || owner.windowId != windowId) return
        // The separate icon layer excludes settings itself, so it cannot feed back into its own blur.
        if (icons.isShown) {
            mapWindow(icons, layer)
            val checkpoint = canvas.save()
            canvas.concat(mapping)
            iconLayer.setBounds(0, 0, icons.width, icons.height)
            iconLayer.draw(canvas)
            canvas.restoreToCount(checkpoint)
        }
        if (wallpaperOnly) return
        below.clear()
        for (i in 0 until workspace.childCount) {
            val frame = workspace.getChildAt(i) as? BorderlessDesktopWindow ?: continue
            if (frame.visibility != View.VISIBLE || frame.alpha <= 0f) continue
            if (frame.z > owner.z || frame.z == owner.z && i >= ownerIndex) continue
            if (isSettings(frame.windowId)) continue
            mapWindow(frame, layer)
            bounds.set(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
            mapping.mapRect(bounds)
            if (!bounds.intersects(0f, 0f, layer.width.toFloat(), layer.height.toFloat())) continue
            below.add(frame)
        }
        val iterator = sources.iterator()
        while (iterator.hasNext()) {
            val previous = iterator.next()
            if (previous !in below) {
                previous.releaseBackdrop(windowId)
                iterator.remove()
            }
        }
        below.sortBy { it.z }
        for (frame in below) {
            sources.add(frame)
            mapWindow(frame, layer)
            val save = canvas.save()
            canvas.concat(mapping)
            canvas.clipRect(0, 0, frame.width, frame.height)
            if (frame.alpha < 1f) canvas.saveLayerAlpha(null, (255 * frame.alpha).toInt())
            frame.drawBackdrop(canvas, windowId)
            canvas.restoreToCount(save)
        }
        below.clear()
    }

    private fun mapWindow(frame: View, layer: View) {
        mapping.reset()
        frame.transformMatrixToGlobal(mapping)
        layer.transformMatrixToLocal(mapping)
    }
}
