package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.PointerIcon
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** 参照 ech678/Nyxuri 31d080c 的 AccountProfileHeader、WallpaperActions 和 ButtonLabel。 */
internal class NyxuriAccountHeader(
    context: Context,
    name: String,
    networkLabel: AccountNetwork,
    actions: List<KotlinDesignActionMenu.Item>,
    onAvatar: () -> Unit,
    onName: () -> Unit,
    onBanner: () -> Unit,
    onNetwork: () -> Unit,
) : ViewGroup(context) {
    private val semiBold = if (Build.VERSION.SDK_INT >= 28) {
        Typeface.create(Typeface.DEFAULT, 600, false)
    } else {
        Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val onImage = if (ColorUtils.calculateLuminance(Material3Tokens.OnSurface) > 0.5) {
        Material3Tokens.OnSurface
    } else {
        Material3Tokens.SurfaceContainerLowest
    }
    val banner: ImageView = Photo(portrait = false).apply {
        contentDescription = context.desktopText("更换封面")
        action(onBanner)
    }
    val avatar: ImageView = Photo(portrait = true).apply {
        contentDescription = context.desktopText("更换头像")
        action(onAvatar)
    }
    val nameView: TextView = label(name, 22, Material3Tokens.OnSurface).apply {
        typeface = semiBold
        action(onName)
        DesktopCapsuleControls.installPressFeedback(this)
    }
    private val device = label(
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf(String::isNotBlank) ?: Build.MODEL,
        14, Material3Tokens.OnSurfaceVariant,
    ).apply {
        setCompoundDrawables(icon(R.drawable.ic_smartphone_24, 16, Material3Tokens.Primary), null, null, null)
    }
    private val uptime = label(DmsPanelCards.sessionUptimeText(context), 14, Material3Tokens.OnSurfaceVariant).apply {
        setCompoundDrawables(icon(R.drawable.ic_schedule_24, 18, Material3Tokens.OnSurfaceVariant), null, null, null)
    }
    private var networkState: AccountNetwork? = null
    private val networkTitle = label("", 14, Material3Tokens.OnSurface).apply { typeface = semiBold }
    private val networkDetail = label("", 11, Material3Tokens.OnSurfaceVariant)
    private val networkIcon = ImageView(context)
    private val network = NetworkButton().apply {
        gravity = Gravity.CENTER
        addView(networkIcon,
            android.widget.LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
        addView(android.widget.LinearLayout(context).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(networkTitle)
            addView(networkDetail)
        })
        action(onNetwork)
    }

    fun updateNetwork(state: AccountNetwork) {
        if (networkState == state) return
        if (networkState?.icon != state.icon) {
            networkIcon.setImageDrawable(icon(state.icon, 20, Material3Tokens.Primary))
        }
        networkTitle.text = state.title
        networkDetail.text = state.detail
        networkDetail.visibility = if (state.detail.isEmpty()) GONE else VISIBLE
        network.contentDescription = if (state.detail.isEmpty()) state.title else "${state.title}, ${state.detail}"
        networkState = state
    }
    private val shortcuts = android.widget.LinearLayout(context).apply {
        gravity = Gravity.CENTER
        visibility = INVISIBLE
        alpha = 0f
        actions.forEachIndexed { index, item ->
            addView(ImageView(context).apply {
                contentDescription = item.label
                androidx.appcompat.widget.TooltipCompat.setTooltipText(this, item.label)
                setImageDrawable(icon(requireNotNull(item.iconRes), 18, onImage))
                setPadding(dp(7), dp(7), dp(7), dp(7))
                fun layer(alpha: Int) = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(onImage, alpha))
                }
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed), layer(92))
                    addState(intArrayOf(android.R.attr.state_hovered), layer(71))
                    addState(intArrayOf(android.R.attr.state_focused), layer(71))
                    addState(intArrayOf(), layer(46))
                }
                action(item.onInvoke)
            }, android.widget.LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
    }
    private val clock = object : Runnable {
        override fun run() {
            uptime.text = DmsPanelCards.sessionUptimeText(context)
            postDelayed(this, 60_000L - SystemClock.elapsedRealtime() % 60_000L)
        }
    }

    init {
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(28))
        clipToOutline = true
        addView(banner)
        addView(shortcuts)
        addView(avatar)
        addView(nameView)
        addView(device)
        addView(uptime)
        addView(network)
        updateNetwork(networkLabel)
    }

    override fun dispatchHoverEvent(event: android.view.MotionEvent): Boolean {
        val show = event.actionMasked != android.view.MotionEvent.ACTION_HOVER_EXIT && event.y < banner.bottom
        if (banner.isActivated != show) {
            banner.isActivated = show
            shortcuts.animate().cancel()
            shortcuts.visibility = VISIBLE
            shortcuts.animate().alpha(if (show) 1f else 0f).setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                .setInterpolator { sin(it * PI / 2).toFloat() }
                .withEndAction { if (!show) shortcuts.visibility = INVISIBLE }.start()
        }
        return super.dispatchHoverEvent(event)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        removeCallbacks(clock)
        if (isVisible) clock.run()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
    private fun limit(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)

    private fun View.action(click: () -> Unit) {
        isFocusable = true
        pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HAND)
        setOnClickListener { click() }
    }

    private fun icon(id: Int, size: Int, tint: Int) = requireNotNull(context.getDrawable(id)).mutate().apply {
        setTint(tint)
        setBounds(0, 0, dp(size), dp(size))
    }

    private fun label(value: String, sp: Int, color: Int) = TextView(context).apply {
        text = value
        textSize = sp.toFloat()
        includeFontPadding = false
        setTextColor(color)
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(8)
    }

    private inner class NetworkButton : android.widget.LinearLayout(this@NyxuriAccountHeader.context) {
        private val painter = SettingsCornerPainter(context.assets)
        private val layer = object : GradientDrawable() {
            override fun draw(canvas: Canvas) {
                val value = this@NetworkButton.opacity
                if (value == 0.0) return
                val radius = bounds.height() / 2f
                if (!painter.draw(canvas, bounds, 0f, 0f, radius, Material3Tokens.SurfaceContainerHigh,
                        Material3Tokens.SecondaryContainer, (value * 256).toInt())) super.draw(canvas)
            }
        }.apply { cornerRadius = dp(24).toFloat() }
        private var target = 0.0
        private var opacity = 0.0
        private var motion: ValueAnimator? = null

        init {
            val ink = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 56)
            val mask = DesktopCapsuleControls.capsuleDrawable(Material3Tokens.Primary, dp(48))
            background = if (AppMotion.reducedMotion(context)) layer
                else RippleDrawable(ColorStateList.valueOf(ink), layer, mask)
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            val next = when {
                isPressed -> 0.7
                isHovered || isFocused -> 0.5
                else -> 0.0
            }
            if (target == next) return
            target = next
            motion?.cancel()
            val from = opacity
            if (!isLaidOut || AppMotion.reducedMotion(context)) shade(next)
            else motion = SettingsCurves.load(context).fastEffects.animate { progress ->
                shade(from + (next - from) * progress)
            }
        }

        private fun shade(value: Double) {
            opacity = value
            layer.setColor(ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, (value * 255).roundToInt()))
            layer.invalidateSelf()
        }

        override fun onDetachedFromWindow() {
            motion?.cancel()
            shade(target)
            super.onDetachedFromWindow()
        }
    }

    private var inset = 0
    private var textLeft = 0
    private var textTop = 0
    private var networkTop = 0
    private var networkRight = 0
    private var separateUptime = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) dp(800)
            else MeasureSpec.getSize(widthMeasureSpec)
        val cover = (w * 0.23f).roundToInt().coerceIn(dp(150), dp(220))
        banner.measure(exact(w), exact(cover))
        shortcuts.measure(exact(minOf(w, 3 * dp(32) + 2 * dp(4))), exact(dp(32)))
        inset = minOf(dp(20), w / 12)
        val size = minOf(dp(104), (w * 0.42f).roundToInt())
        avatar.measure(exact(size), exact(size))
        val belowCover = size - (size * 0.42f).roundToInt()
        val gap = dp(24)
        val available = w - inset - size - gap * 2
        uptime.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)

        // 宽屏右侧最多分配资料区的 40%。放不下时，把网络入口移到头像旁。
        fun TextView.textWidthPx() = kotlin.math.ceil(paint.measureText(text.toString())).toInt()
        val labelWidth = minOf(dp(180), maxOf(networkTitle.textWidthPx(), networkDetail.textWidthPx()))
        val natural = dp(76) + labelWidth
        val sideLimit = maxOf(dp(48), (available * 0.4f).roundToInt())
        val narrow = available < minOf(sideLimit, natural) + gap + dp(88) + uptime.measuredWidth
        val networkSpace = if (narrow) w - 2 * inset - size - dp(8) else sideLimit
        val networkWidth = minOf(natural, networkSpace).coerceAtLeast(0)
        val padding = ((networkWidth - dp(28) - labelWidth) / 2).coerceIn(0, gap)
        network.setPadding(padding, 0, padding, 0)
        network.measure(exact(networkWidth), exact(dp(48)))
        networkRight = w - if (narrow) inset else gap

        textLeft = if (narrow) inset else inset + size + gap
        val textWidth = if (narrow) w - 2 * inset else available - networkWidth - gap
        nameView.measure(exact(textWidth), MeasureSpec.UNSPECIFIED)
        separateUptime = textWidth < dp(88) + uptime.measuredWidth
        val deviceLimit = if (separateUptime) textWidth else minOf(
            dp(24) + ((if (narrow) textWidth else available) * 0.32f).roundToInt(),
            textWidth - dp(8) - uptime.measuredWidth,
        )
        device.measure(limit(deviceLimit), MeasureSpec.UNSPECIFIED)
        if (separateUptime) uptime.measure(limit(textWidth), MeasureSpec.UNSPECIFIED)
        val infoHeight = if (separateUptime) device.measuredHeight + dp(4) + uptime.measuredHeight
            else maxOf(device.measuredHeight, uptime.measuredHeight)
        val textHeight = nameView.measuredHeight + dp(4) + infoHeight
        val firstRow = if (narrow) maxOf(belowCover, network.measuredHeight + dp(12)) else 0
        val area = maxOf(dp(120), firstRow + textHeight + dp(32))
        networkTop = cover + ((if (narrow) firstRow else area) - network.measuredHeight) / 2
        textTop = cover + firstRow + (area - firstRow - textHeight) / 2
        setMeasuredDimension(w, resolveSize(cover + area, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun View.place(x: Int, y: Int) = layout(x, y, x + measuredWidth, y + measuredHeight)
        banner.place(0, 0)
        shortcuts.place((width - shortcuts.measuredWidth) / 2, (banner.bottom - shortcuts.measuredHeight) / 2)
        avatar.place(inset, banner.bottom - (avatar.measuredHeight * 0.42f).roundToInt())
        network.place(networkRight - network.measuredWidth, networkTop)
        nameView.place(textLeft, textTop)
        val rowTop = nameView.bottom + dp(4)
        if (separateUptime) {
            device.place(textLeft, rowTop)
            uptime.place(textLeft, device.bottom + dp(4))
        } else {
            val center = rowTop + maxOf(device.measuredHeight, uptime.measuredHeight) / 2
            device.place(textLeft, center - device.measuredHeight / 2)
            uptime.place(device.right + dp(8), center - uptime.measuredHeight / 2)
        }
    }

    private inner class Photo(private val portrait: Boolean) : AppCompatImageView(this@NyxuriAccountHeader.context) {
        private val actionIcon = if (portrait) icon(R.drawable.ic_edit_24, 28, onImage)
            else icon(R.drawable.ic_folder_open_24, 18, onImage)
        private val person = if (portrait) icon(R.drawable.ic_account_circle_24, 42, Material3Tokens.Primary) else null
        private var defaultAvatar: Drawable? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var veil = 0f
        private var hover: ValueAnimator? = null
        private var hoverTarget = 0f
        private var previous: Drawable? = null
        private val fade = ValueAnimator.ofInt(0, 255).apply {
            duration = 200L
            interpolator = PathInterpolator(0.34f, 0.8f, 0.34f, 1f)
            addUpdateListener { imageAlpha = it.animatedValue as Int }
        }

        init {
            scaleType = ScaleType.CENTER_CROP
            if (portrait) {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Material3Tokens.SurfaceContainerHigh)
                }
                clipToOutline = true
                if (!AppMotion.reducedMotion(context)) {
                    val ripple = ColorStateList.valueOf(ColorUtils.setAlphaComponent(onImage, 56))
                    foreground = RippleDrawable(ripple, null, DesktopCapsuleControls.capsuleDrawable(onImage, dp(104)))
                }
            } else {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
                    ColorUtils.setAlphaComponent(Material3Tokens.Primary, 77), Material3Tokens.SurfaceContainerLow,
                ))
            }
        }

        override fun setImageResource(resId: Int) {
            // 资料页传入默认人像时，保留 42dp 图标尺寸。照片仍然铺满圆形头像。
            super.setImageResource(resId)
            defaultAvatar = if (portrait && resId == R.drawable.ic_person_24) drawable else null
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            if (!isLaidOut) return
            val target = if (isActivated || isHovered || isFocused || isPressed) 1f else 0f
            if (target == hoverTarget) return
            hoverTarget = target
            hover?.cancel()
            if (AppMotion.reducedMotion(context)) {
                veil = target
                invalidate()
            } else if (veil != target) {
                hover = ValueAnimator.ofFloat(veil, target).apply {
                    duration = MotionTokens.StateMs
                    if (portrait) interpolator = LinearInterpolator()
                    else setInterpolator { sin(it * PI / 2).toFloat() }
                    addUpdateListener {
                        veil = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        private fun drawCentered(canvas: Canvas, icon: Drawable) {
            canvas.save()
            canvas.translate((width - icon.bounds.width()) / 2f, (height - icon.bounds.height()) / 2f)
            icon.draw(canvas)
            canvas.restore()
        }

        override fun onDraw(canvas: Canvas) {
            if (!portrait && drawable !== previous) {
                previous = drawable
                fade.cancel()
                if (drawable != null && !AppMotion.reducedMotion(context)) fade.start() else imageAlpha = 255
            }
            if (person != null && (drawable == null || drawable === defaultAvatar)) {
                drawCentered(canvas, person)
            } else {
                super.onDraw(canvas)
            }
            if (portrait) {
                paint.color = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 153)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2).toFloat()
                canvas.drawCircle(width / 2f, height / 2f, (width - paint.strokeWidth) / 2, paint)
            } else {
                canvas.drawColor(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 20))
            }
            if (veil <= 0f) return
            val opacity = if (portrait) 0.68f else 0.7f
            canvas.drawColor(Color.argb((255 * opacity * veil).roundToInt(), 0, 0, 0))
            if (!portrait && (isActivated || shortcuts.visibility == VISIBLE)) return
            actionIcon.alpha = (255 * veil).roundToInt()
            drawCentered(canvas, actionIcon)
        }
    }
}
