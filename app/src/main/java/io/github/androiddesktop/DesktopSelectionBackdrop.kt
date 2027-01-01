package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView

/** One wallpaper sample clipped behind the selected icons, never over their labels. */
internal class DesktopSelectionBackdrop(
    private val host: MainActivity.DesktopHost,
    private val wallpaper: BlurTarget,
) : FrameLayout(host.hostActivity), ViewTreeObserver.OnPreDrawListener {
    private val mask = Path()
    private val tiles = mutableListOf<RectF>()
    private var ids = emptySet<String>()
    private val appearance = WindowAppearanceStore(context)
    private var sample: CroppedBlurView? = null
    private var tint = 0
    private var paper: RegionWallpaper? = null
    private var controller: eightbitlab.com.blurview.BlurViewFacade? = null

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun select(selection: Set<String>) {
        if (selection == ids) return
        ids = selection
        visibility = if (ids.isEmpty()) GONE else VISIBLE
        if (ids.isEmpty()) {
            viewTreeObserver.removeOnPreDrawListener(this)
            removeAllViews()
            sample = null
            controller = null
            tiles.clear()
            mask.reset()
        } else if (sample == null) {
            sample = CroppedBlurView(context).also {
                addView(it, LayoutParams(-1, -1))
                controller = it.setupWith(wallpaper, 1f, false)
            }
            refreshStyle()
            viewTreeObserver.addOnPreDrawListener(this)
        }
        invalidate()
    }

    fun refreshStyle() {
        val blur = sample ?: return
        val style = host.customization.surfaces
        val look = appearance.region(SurfaceArea.Selection, host.customization)
        val enabled = style.blurEnabled && style.globalBlurAll && look.blur
        val radius = look.radiusDp * resources.displayMetrics.density
        controller?.setBlurRadius(if (android.os.Build.VERSION.SDK_INT < 31) minOf(25f, radius) else radius)
        paper = look.image?.let { RegionWallpaper(this, look, enabled) }
        blur.visibility = if (enabled && paper == null) VISIBLE else GONE
        tint = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, if (enabled) 100 else 164)
        invalidate()
    }

    override fun onPreDraw(): Boolean {
        val views = host.desktopItemHost.selectionViews()
        var count = 0
        var changed = false
        if (host.desktopWindowModeActive()) for (id in ids) {
            val icon = views[id]?.takeIf { it.isShown } ?: continue
            val edge = minOf(icon.width, icon.height).toFloat()
            val x = icon.x + (icon.width - edge) / 2f
            val y = icon.y + (icon.height - edge) / 2f
            if (count == tiles.size) tiles.add(RectF())
            val tile = tiles[count++]
            if (tile.left != x || tile.top != y || tile.width() != edge) {
                tile.set(x, y, x + edge, y + edge)
                changed = true
            }
        }
        if (changed || count != tiles.size) {
            while (tiles.size > count) tiles.removeAt(tiles.lastIndex)
            mask.rewind()
            for (tile in tiles) {
                val corner = tile.width() * 0.22f
                mask.addRoundRect(tile, corner, corner, Path.Direction.CW)
            }
            invalidate()
        }
        return true
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (mask.isEmpty) return
        val save = canvas.save()
        canvas.clipPath(mask)
        paper?.let {
            it.setBounds(0, 0, width, height)
            it.draw(canvas)
        }
        super.dispatchDraw(canvas)
        canvas.drawColor(tint)
        canvas.restoreToCount(save)
    }
}
