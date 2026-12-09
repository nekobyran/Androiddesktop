package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Androiddesktop 自有提示窗口。
 *
 * 不再是系统 Toast 或贴底 Snackbar：它是一块带标题栏的小桌面窗口，
 * 浮在当前窗口根层底部，圆角取全局 [DesktopShape.RADIUS_DP]，
 * 自动消失，点按可立即关闭。同一根视图复用同一块窗口，连续提示只更新文字。
 */
internal object DesktopNotice {
    private class Holder(root: ViewGroup) {
        val rootRef = WeakReference(root)
        var overlay: FrameLayout? = null
        var message: TextView? = null
        var dismissRunnable: Runnable? = null
    }

    private val holders = WeakHashMap<ViewGroup, Holder>()
    private val handler = Handler(Looper.getMainLooper())

    fun show(anchor: View, message: CharSequence, longDuration: Boolean = false) {
        if (!anchor.isAttachedToWindow || message.isBlank()) return
        val root = anchor.rootView as? ViewGroup ?: return
        if (root.width <= 0) {
            root.post { show(anchor, message, longDuration) }
            return
        }
        val holder = holders.getOrPut(root) { Holder(root) }
        val overlay = holder.overlay ?: build(root, holder).also {
            holder.overlay = it
            root.addView(it, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val text = holder.message ?: return
        text.text = message
        overlay.animate().cancel()
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate()
            .alpha(1f)
            .setDuration(AppMotion.duration(root.context, 180L))
            .setInterpolator(MotionTokens.EaseOut)
            .start()
        holder.dismissRunnable?.let(handler::removeCallbacks)
        val dismiss = Runnable { dismiss(root, holder) }
        holder.dismissRunnable = dismiss
        handler.postDelayed(dismiss, if (longDuration) 4_600L else 2_600L)
    }

    private fun build(root: ViewGroup, holder: Holder): FrameLayout {
        val context = root.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                DesktopShape.RADIUS_DP,
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 96),
                1,
            )
            elevation = dp(12).toFloat()
            setPadding(dp(16), dp(10), dp(12), dp(14))
            isClickable = true
            contentDescription = "Androiddesktop 提示窗口"
            setOnClickListener { dismiss(root, holder) }
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_info_24)
            imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
        titleRow.addView(TextView(context).apply {
            text = "Androiddesktop"
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.04f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_close_24)
            imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(12))
            contentDescription = "关闭提示"
            setOnClickListener { dismiss(root, holder) }
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        card.addView(titleRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)))
        holder.message = TextView(context).apply {
            textSize = 12.5f
            setTextColor(Material3Tokens.OnSurface)
            setPadding(dp(24), dp(2), dp(24), 0)
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
        }.also { card.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }

        val width = (root.width - dp(40)).coerceAtMost(dp(380)).coerceAtLeast(dp(220))
        val overlay = FrameLayout(context).apply {
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(card, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(72)
            })
        }
        card.translationY = dp(14).toFloat()
        card.animate().translationY(0f).setDuration(180L).setInterpolator(MotionTokens.EaseOut).start()
        return overlay
    }

    private fun dismiss(root: ViewGroup, holder: Holder) {
        holder.dismissRunnable?.let(handler::removeCallbacks)
        holder.dismissRunnable = null
        val overlay = holder.overlay ?: return
        overlay.animate()
            .alpha(0f)
            .setDuration(AppMotion.duration(root.context, 140L))
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                overlay.visibility = View.GONE
                overlay.alpha = 1f
            }
            .start()
    }

    fun dismissAll() {
        holders.keys.toList().forEach { root ->
            holders[root]?.let { dismiss(root, it) }
        }
    }
}
