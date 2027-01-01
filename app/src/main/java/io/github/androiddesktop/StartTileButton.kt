package io.github.androiddesktop

import android.content.ClipData
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import androidx.core.graphics.ColorUtils
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** A stationary hold opens the tile menu on release. Moving after the hold starts a local drag. */
internal class StartTileButton(context: Context, private val identity: String) : FrameLayout(context) {
    private data class Drag(val key: String)
    private var down = false
    private var held = false
    private var startX = 0f
    private var startY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private lateinit var openMenu: () -> Boolean
    private val density = resources.displayMetrics.density
    private val radius = 4f * density
    private val dark = ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5
    private val ink = Material3Tokens.OnSurface
    private val reveal = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pointer = Matrix()
    private var tilt = 0f
    var flipAngle = 0f
        set(value) {
            field = value
            rotationX = tilt + value
            elevation = density * 1.5f * (1 - kotlin.math.abs(value) / 90f)
        }

    init {
        cameraDistance = 800 * density
        elevation = density * 1.5f
        foreground = GradientDrawable().apply {
            cornerRadius = radius
            setStroke(density.roundToInt().coerceAtLeast(1),
                ColorUtils.setAlphaComponent(ink, if (dark) 0x17 else 0x12))
        }
    }

    fun applyMaterial(icon: Drawable?, repeated: Boolean) {
        val color = StartTileColors.accent(icon, identity, repeated)
        val top = ColorUtils.blendARGB(Material3Tokens.SurfaceContainerHighest, color, if (dark) 0.31f else 0.17f)
        val base = ColorUtils.blendARGB(Material3Tokens.SurfaceContainerLow, color, if (dark) 0.09f else 0.06f)
        val fill = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            ColorUtils.setAlphaComponent(top, if (dark) 168 else 179),
            ColorUtils.setAlphaComponent(base, 206),
        )).apply { cornerRadius = radius }
        background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 36)), fill, null)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_HOVER_EXIT) {
            if (reveal.shader == null) {
                reveal.shader = RadialGradient(0f, 0f, density * 92, ColorUtils.setAlphaComponent(ink, 33),
                    Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
            pointer.setTranslate(event.x, event.y)
            reveal.shader?.setLocalMatrix(pointer)
        }
        invalidate()
        return super.onHoverEvent(event)
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        if (isHovered && reveal.shader != null) {
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, reveal)
        }
    }

    private fun setTilt(x: Float, y: Float) {
        val angle = (480f * density / maxOf(width, height)).coerceIn(2f, 10f)
        rotationY = x * angle
        tilt = -y * angle
        rotationX = tilt + flipAngle
    }

    fun bindHold(menu: () -> Boolean, drop: (String) -> Unit) {
        openMenu = menu
        setOnLongClickListener {
            if (!down) return@setOnLongClickListener openMenu()
            held = true
            parent.requestDisallowInterceptTouchEvent(true)
            true
        }
        setOnDragListener { _, event ->
            val drag = event.localState as? Drag ?: return@setOnDragListener false
            if (drag.key == identity) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_ENTERED -> isPressed = true
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> isPressed = false
                DragEvent.ACTION_DROP -> {
                    isPressed = false
                    post { if (isAttachedToWindow) drop(drag.key) }
                }
            }
            true
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = true
                startX = event.x
                startY = event.y
                if (!AppMotion.reducedMotion(context)) {
                    setTilt(startX * 2 / width - 1, startY * 2 / height - 1)
                }
            }
            MotionEvent.ACTION_MOVE -> if (held) {
                val dx = event.x - startX
                val dy = event.y - startY
                if (dx * dx + dy * dy > slop * slop) {
                    held = false
                    val data = ClipData.newPlainText("Start tile", "")
                    if (!startDragAndDrop(data, View.DragShadowBuilder(this), Drag(identity), 0)) openMenu()
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                down = false
                setTilt(0f, 0f)
                val showMenu = held && event.actionMasked == MotionEvent.ACTION_UP
                held = false
                val consumed = super.onTouchEvent(event)
                if (showMenu) openMenu()
                return consumed
            }
        }
        return super.onTouchEvent(event)
    }
}

/** Sample once when a tile is bound. Never decode a package icon from the draw path. */
private object StartTileColors {
    private val sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(sample)
    private val pixels = IntArray(256)

    fun accent(icon: Drawable?, identity: String, repeated: Boolean): Int {
        if (MonochromeIconTint.isEnabled()) return Material3Tokens.OnSurfaceVariant
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(sampleColor(icon), hsl)
        // Some product variants share both the exact same launcher artwork and display name.
        // Keep the icon untouched and distinguish those installations with the secondary tint.
        val variation = Math.floorMod(identity.hashCode(), 360).toFloat()
        if (hsl[1] < 0.12f) hsl[0] = variation
        else if (repeated) hsl[0] = (hsl[0] + variation) % 360f
        hsl[1] = hsl[1].coerceIn(0.36f, 0.68f)
        hsl[2] = 0.56f
        return ColorUtils.HSLToColor(hsl)
    }

    private fun sampleColor(icon: Drawable?): Int {
        if (icon == null || (android.os.Build.VERSION.SDK_INT >= 26 &&
                (icon as? BitmapDrawable)?.bitmap?.config == Bitmap.Config.HARDWARE)) {
            return Material3Tokens.OnSurfaceVariant
        }
        val old = icon.copyBounds()
        sample.eraseColor(Color.TRANSPARENT)
        try {
            icon.setBounds(0, 0, 16, 16)
            icon.draw(canvas)
        } finally {
            icon.bounds = old
        }
        sample.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        var total = 0
        var red = 0
        var green = 0
        var blue = 0
        for (pixel in pixels) {
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            val weight = (maxOf(r, g, b) - minOf(r, g, b)) * Color.alpha(pixel) / 255
            total += weight
            red += r * weight
            green += g * weight
            blue += b * weight
        }
        return if (total == 0) Material3Tokens.OnSurfaceVariant else Color.rgb(red / total, green / total, blue / total)
    }
}
