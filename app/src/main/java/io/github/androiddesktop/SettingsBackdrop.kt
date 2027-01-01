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
    private var imageId: String? = null
    private var imageLayer: BlurTarget? = null
    private var radius = 0f
    private var currentBlur = false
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

    private fun attachLayer(view: View, image: Boolean) {
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // Freeze capture and automation expect the content host at index zero.
        if (surface is BorderlessDesktopWindow) {
            view.translationZ = if (image) -2f else -1f
            surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        } else {
            surface.addView(view, if (image || imageLayer == null) 0 else 1, FrameLayout.LayoutParams(-1, -1))
        }
    }

    fun apply(image: String?, blurEnabled: Boolean, radiusDp: Int, onlyWallpaper: Boolean) {
        val requested = radiusDp * surface.resources.displayMetrics.density
        // The legacy RenderScript blur accepts at most 25 px.
        val pixels = if (android.os.Build.VERSION.SDK_INT < 31) minOf(25f, requested) else requested
        val visible = blurEnabled && pixels > 0f
        currentBlur = visible
        if (!visible || wallpaperOnly != onlyWallpaper || image != imageId || radius != pixels) {
            releaseSources()
            blur?.let {
                it.drawBelow = null
                surface.removeView(it)
            }
            blur = null
        }
        wallpaperOnly = onlyWallpaper
        radius = pixels
        if (image != imageId) {
            imageLayer?.let(surface::removeView)
            imageLayer = null
            imageId = image
            if (image != null) {
                val target = BlurTarget(surface.context)
                val photo = android.widget.ImageView(surface.context)
                target.addView(photo, FrameLayout.LayoutParams(-1, -1))
                imageLayer = target
                attachLayer(target, image = true)
                val metrics = surface.resources.displayMetrics
                val edge = maxOf(metrics.widthPixels, metrics.heightPixels).coerceAtMost(2048)
                photo.showWallpaperPreview(image, (edge / metrics.density).toInt().coerceAtLeast(1)) {
                    if (imageLayer === target) {
                        DesktopFeedback.show(surface, surface.context.desktopText("无法加载窗口壁纸，已改用桌面背景"))
                        apply(null, currentBlur, (radius / metrics.density).toInt(), wallpaperOnly)
                    }
                }
            }
        }
        if (!visible || blur != null) return
        blur = CroppedBlurView(surface.context).also {
            if (imageLayer == null) it.drawBelow = ::drawWindows
            it.setupWith(imageLayer ?: wallpaper, 1f, false).setOverlayColor(Color.TRANSPARENT).setBlurRadius(pixels)
            attachLayer(it, image = false)
        }
    }

    // Exclude all blur readers so a stacking change cannot create a RenderNode cycle.
    private fun drawWindows(canvas: Canvas) {
        val layer = blur ?: return
        if (android.os.Build.VERSION.SDK_INT < 31 || !layer.isShown) return releaseSources()
        val owner = surface as? BorderlessDesktopWindow ?: (surface.parent?.parent as? BorderlessDesktopWindow) ?: return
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
            if (frame.hasWindowBlur || isSettings(frame.windowId)) continue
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
