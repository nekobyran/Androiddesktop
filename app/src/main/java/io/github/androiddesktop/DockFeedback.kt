package io.github.androiddesktop

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import io.github.androiddesktop.MainActivity.DockMagnificationItem
import kotlin.math.roundToInt

/** 标签和应用角标使用图标的实际绘制位置，跟随放大、滚动和启动弹跳。 */
internal class DockFeedback(
    private val holder: FrameLayout,
    private val direction: DesktopBarDirection,
    private val items: List<DockMagnificationItem>,
    private val blocked: () -> List<String>,
) : View.OnAttachStateChangeListener {
    private val context = holder.context
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private var anchor: DockMagnificationItem? = null
    private val coordinates = IntArray(2)
    private val label = TextView(context).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(240)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        textSize = 13f
        setTextColor(Material3Tokens.OnSurface)
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHighest, dp(12))
        elevation = dp(12).toFloat()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = View.GONE
    }
    private val position = ViewTreeObserver.OnPreDrawListener {
        val item = anchor
        if (item != null) {
            if (!item.container.isShown) hide() else place(item.icon)
        }
        true
    }
    private val notifications: () -> Unit = { refreshBadges() }

    init {
        holder.addView(label, FrameLayout.LayoutParams(-2, -2))
        holder.addOnAttachStateChangeListener(this)
    }

    override fun onViewAttachedToWindow(view: View) {
        DesktopNotificationRepository.observe(notifications)
        refreshBadges()
    }

    override fun onViewDetachedFromWindow(view: View) {
        DesktopNotificationRepository.stopObserving(notifications)
        hide()
    }

    fun refreshBadges() {
        if (!holder.isAttachedToWindow) return
        val enabled = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        val excluded = blocked()
        val counts = if (enabled) DesktopNotificationRepository.snapshot().asSequence()
            .filterNot { it.isGroupSummary || it.packageName in excluded }
            .groupingBy { it.packageName }.eachCount() else emptyMap()
        items.forEach { item ->
            val icon = item.icon as? DockAppIcon ?: return@forEach
            icon.updateCount(counts[icon.appPackage] ?: 0, item.label)
        }
    }

    fun show(item: DockMagnificationItem) {
        if (anchor === item && label.text == item.label) return
        if (anchor == null) holder.viewTreeObserver.addOnPreDrawListener(position)
        anchor = item
        label.text = item.label
        label.animate().cancel()
        if (label.visibility != View.VISIBLE) {
            label.visibility = View.VISIBLE
            label.alpha = 0f
            label.scaleX = 0.92f
            label.scaleY = 0.92f
        }
        label.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(AppMotion.duration(context, 120L)).setInterpolator(MotionTokens.EaseOut).start()
    }

    fun hide() {
        if (anchor == null) return
        anchor = null
        if (holder.viewTreeObserver.isAlive) holder.viewTreeObserver.removeOnPreDrawListener(position)
        label.animate().cancel()
        label.visibility = View.GONE
    }

    private fun place(icon: View) {
        holder.getLocationOnScreen(coordinates)
        val originX = coordinates[0]
        val originY = coordinates[1]
        icon.getLocationOnScreen(coordinates)
        val left = (coordinates[0] - originX).toFloat()
        val top = (coordinates[1] - originY).toFloat()
        val w = icon.width * icon.scaleX
        val h = icon.height * icon.scaleY
        val gap = dp(14)
        val x = when (direction) {
            DesktopBarDirection.Left -> left + w + gap
            DesktopBarDirection.Right -> left - label.width - gap
            else -> left + (w - label.width) / 2f
        }
        val y = when (direction) {
            DesktopBarDirection.Top -> top + h + gap
            DesktopBarDirection.Bottom -> top - label.height - gap
            else -> top + (h - label.height) / 2f
        }
        label.x = x.coerceIn(0f, (holder.width - label.width).coerceAtLeast(0).toFloat())
        label.y = y.coerceIn(0f, (holder.height - label.height).coerceAtLeast(0).toFloat())
    }

    fun bounce(container: View) {
        hide()
        if (AppMotion.reducedMotion(context)) return
        val axis = if (direction.vertical) View.TRANSLATION_X else View.TRANSLATION_Y
        val sign = if (direction == DesktopBarDirection.Top || direction == DesktopBarDirection.Left) 1f else -1f
        val height = sign * minOf(container.width, container.height) * 0.32f
        ObjectAnimator.ofFloat(container, axis, axis.get(container), height, 0f, height * 0.35f, 0f).apply {
            setAutoCancel(true)
            duration = 440L
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }
}

internal class DockAppIcon(context: Context, val appPackage: String) : ImageView(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private var badge = ""

    fun updateCount(count: Int, label: String) {
        contentDescription = if (count > 0) "$label，${count} 条通知" else label
        val value = when {
            count == 0 -> ""
            count > 99 -> "99+"
            else -> count.toString()
        }
        if (badge == value) return
        badge = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (badge.isEmpty()) return
        val radius = minOf(width, height) * 0.19f
        ink.textSize = radius * 1.22f
        val span = maxOf(radius * 2, ink.measureText(badge) + radius * 0.8f)
        ink.color = Material3Tokens.Primary
        canvas.drawRoundRect(width - span, 0f, width.toFloat(), radius * 2, radius, radius, ink)
        ink.color = Material3Tokens.OnPrimary
        canvas.drawText(badge, width - span / 2, radius - (ink.ascent() + ink.descent()) / 2, ink)
    }
}
