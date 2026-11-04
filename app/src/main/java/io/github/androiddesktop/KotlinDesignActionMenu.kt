package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView

import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils

import androidx.core.view.ViewCompat

import com.google.android.material.divider.MaterialDivider
import kotlin.math.roundToInt

/**
 * Classic-View port of KotlinDesign's AppAdaptiveActionMenu.
 *
 * Geometry and motion intentionally follow the KotlinDesign control: 500 ms open, 150 ms close,
 * trigger-relative placement with screen-edge flipping, 14 dp menu radius, 12 dp item radius,
 * 36 dp rows, and staggered item fades. Androiddesktop keeps a single action-menu primitive so
 * desktop, window, launcher, browser, file and widget actions cannot drift into platform PopupMenu
 * behavior again.
 */
object KotlinDesignActionMenu {
    private const val OpenMs = 500L
    private const val CloseMs = 150L
    private const val OpenFadeMs = 50f
    private const val ItemFadeInFraction = 0.5f
    private const val ItemFadeOutFraction = 1f / 3f
    private const val ItemFadeOutDelayFraction = 1f / 3f

    private val panelOpenEasing = PathInterpolator(0.3f, 0f, 0f, 1f)
    private val emphasizedAccelerate = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    private var active: Handle? = null

    data class Item(
        val id: Int,
        val label: String,
        val groupId: Int = 0,
        @DrawableRes val iconRes: Int? = null,
        val enabled: Boolean = true,
        val destructive: Boolean = false,
        val shortcut: String? = null,
        val children: List<Item> = emptyList(),
        val onInvoke: () -> Unit = {},
    )

    class Handle internal constructor(
        private val root: ViewGroup,
        private val overlay: FrameLayout,
        private val panel: LinearLayout,
        private val rows: List<View>,
        private val fullHeightPx: Int,
        private val growsUpward: Boolean,
        private val anchor: View,
    ) {
        private var progress = 0f
        private var animator: ValueAnimator? = null
                private var dismissListener: (() -> Unit)? = null
        private var removed = false
        private var dismissing = false


        val isShowing: Boolean
            get() = !removed && overlay.parent === root

        fun setOnDismissListener(listener: (() -> Unit)?) {
            dismissListener = listener
        }

                fun dismiss() {
            if (removed || dismissing) return
            dismissing = true
            if (AppMotion.reducedMotion(panel.context)) {

                removeNow()
                return
            }
                        animator?.cancel()
            val start = progress.coerceIn(0f, 1f)
            android.util.Log.i(
                "AndroiddesktopActionMenu",
                "dismiss startProgress=$start durationMs=${(CloseMs * start).roundToInt().coerceAtLeast(1)}",
            )

            if (start <= 0f) {
                removeNow()
                return
            }
            animator = ValueAnimator.ofFloat(start, 0f).apply {
                duration = (CloseMs * start).roundToInt().coerceAtLeast(1).toLong()
                interpolator = LinearInterpolator()
                addUpdateListener { value ->
                    progress = value.animatedValue as Float
                    applyFrame(progress, closing = true)
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: Animator) {
                        cancelled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        if (!cancelled) removeNow()
                    }
                })
                start()
            }
        }

        internal fun show() {
            if (AppMotion.reducedMotion(panel.context)) {
                progress = 1f
                applyFrame(1f, closing = false)
                return
            }
            progress = 0f
            applyFrame(0f, closing = false)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = OpenMs
                interpolator = LinearInterpolator()
                addUpdateListener { value ->
                    progress = value.animatedValue as Float
                    applyFrame(progress, closing = false)
                }
                start()
            }
        }

        internal fun dismissImmediately() {
            if (removed) return
            animator?.cancel()
            removeNow()
        }

        private fun applyFrame(value: Float, closing: Boolean) {
            val controller = value.coerceIn(0f, 1f)
            val heightFactor = if (closing) {
                if (controller <= 0f) {
                    0f
                } else {
                    0.35f + 0.65f * reverseEmphasizedAccelerate(controller)
                }
            } else {
                panelOpenEasing.getInterpolation(controller)
            }
            val height = (fullHeightPx * heightFactor.coerceIn(0f, 1f)).roundToInt().coerceAtLeast(1)
            val params = panel.layoutParams as FrameLayout.LayoutParams
            if (params.height != height) {
                params.height = height
                panel.layoutParams = params
            }
            panel.translationY = if (growsUpward) (fullHeightPx - height).toFloat() else 0f
            panel.alpha = if (closing) {
                val fadeEnd = 1f / 3f
                if (controller >= fadeEnd) 1f else (controller / fadeEnd).coerceIn(0f, 1f)
            } else {
                val fadeEnd = OpenFadeMs / OpenMs.toFloat()
                if (controller >= fadeEnd) 1f else (controller / fadeEnd).coerceIn(0f, 1f)
            }
            rows.forEachIndexed { index, row ->
                row.alpha = itemAlpha(index, rows.size, controller, closing)
            }
        }

        private fun removeNow() {
            if (removed) return
            removed = true
            animator?.cancel()
            animator = null
            if (overlay.parent === root) root.removeView(overlay)
            android.util.Log.i("AndroiddesktopActionMenu", "dismissed")
            if (active === this) active = null

            if (anchor.isAttachedToWindow && anchor.isFocusable) anchor.requestFocus()
            dismissListener?.invoke()
        }
    }

    fun show(
        anchor: View,
        items: List<Item>,
        gravity: Int = Gravity.END,
    ): Handle {
        require(items.isNotEmpty())
        val activity = anchor.context.findActivity()
            ?: error("KotlinDesignActionMenu requires an Activity-backed anchor")
        val root = activity.findViewById<ViewGroup>(android.R.id.content)

        val density = anchor.resources.displayMetrics.density
        fun dp(value: Float): Int = (value * density).roundToInt()
        val rowHeight = dp(36f)
        val verticalPadding = dp(8f)
        val dividerHeight = verticalPadding * 2 + dp(1f)
        val nodes = ArrayList<Node>(items.size * 2)
        var previousGroup: Int? = null
        items.forEach { item ->
            if (previousGroup != null && previousGroup != item.groupId) nodes += Node.Divider
            nodes += Node.Action(item)
            previousGroup = item.groupId
        }

        val fullHeight = verticalPadding * 2 + nodes.sumOf { node ->
            if (node is Node.Divider) dividerHeight else rowHeight
        }
        val menuWidth = measureMenuWidth(anchor, items)
        val rootLocation = IntArray(2).also(root::getLocationOnScreen)
        val anchorLocation = IntArray(2).also(anchor::getLocationOnScreen)
        val anchorLeft = anchorLocation[0] - rootLocation[0]
        val anchorTop = anchorLocation[1] - rootLocation[1]
        val anchorRight = anchorLeft + anchor.width
        val anchorBottom = anchorTop + anchor.height
        val edgeInset = dp(8f)
        val rootGap = dp(8f)
                val horizontalGravity = Gravity.getAbsoluteGravity(gravity, anchor.layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
        val desiredX = when (horizontalGravity) {
            Gravity.CENTER_HORIZONTAL -> anchorLeft + (anchor.width - menuWidth) / 2
            Gravity.RIGHT -> anchorRight - menuWidth
            else -> anchorLeft
        }

        val x = desiredX.coerceIn(edgeInset, (root.width - edgeInset - menuWidth).coerceAtLeast(edgeInset))
        val belowY = anchorBottom + rootGap
        val aboveY = anchorTop - rootGap - fullHeight
        val growsUpward = belowY + fullHeight > root.height - edgeInset && aboveY >= edgeInset
        val y = if (growsUpward) aboveY else belowY.coerceAtMost((root.height - edgeInset - fullHeight).coerceAtLeast(edgeInset))
        active?.dismissImmediately()

        val overlay = FrameLayout(activity).apply {
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setBackgroundColor(Color.TRANSPARENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, verticalPadding, 0, verticalPadding)
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHigh,
                dp(14f),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 56),
                dp(1f).coerceAtLeast(1),
            )
            elevation = dp(8f).toFloat()
            clipToOutline = true
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val rowViews = ArrayList<View>(nodes.size)
        nodes.forEach { node ->
            when (node) {
                Node.Divider -> {
                    val wrapper = FrameLayout(activity)
                    wrapper.addView(
                        MaterialDivider(activity).apply {
                            dividerColor = ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 115)
                            dividerThickness = dp(1f).coerceAtLeast(1)
                        },
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1), Gravity.CENTER_VERTICAL).apply {
                            leftMargin = dp(12f)
                            rightMargin = dp(12f)
                        },
                    )
                    panel.addView(wrapper, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dividerHeight))
                    rowViews += wrapper
                }
                is Node.Action -> {
                    val item = node.item
                    val foreground = when {
                        !item.enabled -> ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 97)
                        item.destructive -> Material3Tokens.Error
                        else -> Material3Tokens.OnSurface
                    }
                    val hasChildren = item.children.isNotEmpty()
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        this.gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(28f), 0, dp(28f), 0)
                        background = Material3Tokens.ripple(Color.TRANSPARENT, dp(12f))
                        isClickable = item.enabled
                        isFocusable = item.enabled
                        isEnabled = item.enabled
                        contentDescription = if (hasChildren) "${item.label}，子菜单" else item.label
                        ViewCompat.setTooltipText(this, item.label)
                    }
                    row.addView(
                        ImageView(activity).apply {
                            scaleType = ImageView.ScaleType.CENTER_INSIDE
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            item.iconRes?.let { icon ->
                                setImageDrawable(AppCompatResources.getDrawable(activity, icon))
                                imageTintList = ColorStateList.valueOf(foreground)
                            }
                        },
                        LinearLayout.LayoutParams(dp(18f), dp(18f)),
                    )
                    row.addView(View(activity), LinearLayout.LayoutParams(dp(20f), 1))
                    row.addView(
                        TextView(activity).apply {
                            text = item.label
                            textSize = 14f
                            setTextColor(foreground)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            includeFontPadding = false
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    if (hasChildren) {
                        row.addView(View(activity), LinearLayout.LayoutParams(dp(16f), 1))
                        row.addView(
                            TextView(activity).apply {
                                text = "›"
                                textSize = 20f
                                setTextColor(Material3Tokens.OnSurfaceVariant)
                                includeFontPadding = false
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                    } else item.shortcut?.let { shortcut ->
                        row.addView(View(activity), LinearLayout.LayoutParams(dp(16f), 1))
                        row.addView(
                            TextView(activity).apply {
                                text = shortcut
                                textSize = 14f
                                setTextColor(Material3Tokens.OnSurfaceVariant)
                                maxLines = 1
                                includeFontPadding = false
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                    }
                    panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight))
                    rowViews += row
                }
            }
        }

        root.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.addView(
            panel,
            FrameLayout.LayoutParams(menuWidth, fullHeight).apply {
                leftMargin = x
                topMargin = y
            },
        )

        val handle = Handle(root, overlay, panel, rowViews, fullHeight, growsUpward, anchor)
        nodes.forEachIndexed { index, node ->
            val item = (node as? Node.Action)?.item ?: return@forEachIndexed
            rowViews[index].setOnClickListener {
                if (!item.enabled) return@setOnClickListener
                handle.dismiss()
                if (item.children.isNotEmpty()) {
                    show(rowViews[index], item.children, Gravity.END)
                } else {
                    item.onInvoke()
                }
            }
        }
        overlay.setOnClickListener { handle.dismiss() }
        overlay.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                handle.dismiss()
                true
            } else {
                false
            }
        }
        overlay.requestFocus()
        active = handle
        handle.show()
        android.util.Log.i(
            "AndroiddesktopActionMenu",
            "show items=${items.size} x=$x y=$y width=$menuWidth height=$fullHeight upward=$growsUpward",
        )
        return handle
    }

    fun dismissActive() {
        active?.dismissImmediately()
    }

    private sealed interface Node {
        data class Action(val item: Item) : Node
        data object Divider : Node
    }

    private fun measureMenuWidth(anchor: View, items: List<Item>): Int {
        val density = anchor.resources.displayMetrics.density
        fun dp(value: Float): Float = value * density
        val paint = android.text.TextPaint().apply {
            textSize = 14f * anchor.resources.displayMetrics.scaledDensity
        }
        val available = (anchor.rootView.width - dp(16f)).coerceAtLeast(dp(176f))
        val maxWidth = minOf(available, dp(360f))
        val widest = items.maxOf { item ->
            val label = item.shortcut?.let { "${item.label}    $it" } ?: item.label
            val iconSpace = if (item.iconRes != null) dp(18f + 20f) else 0f
            dp(56f) + iconSpace + paint.measureText(label)
        }
        return widest.coerceIn(minOf(dp(176f), maxWidth), maxWidth).roundToInt()
    }

    private fun reverseEmphasizedAccelerate(progress: Float): Float =
        1f - emphasizedAccelerate.getInterpolation(1f - progress.coerceIn(0f, 1f))

    private fun itemAlpha(index: Int, count: Int, progress: Float, closing: Boolean): Float {
        if (count <= 1) return progress.coerceIn(0f, 1f)
        val duration = if (closing) ItemFadeOutFraction else ItemFadeInFraction
        val finalOffset = if (closing) {
            1f - ItemFadeOutFraction - ItemFadeOutDelayFraction
        } else {
            1f - ItemFadeInFraction
        }
        val gap = finalOffset / (count - 1).toFloat()
        val start = gap * index
        val end = start + duration
        if (end <= start) return if (progress >= end) 1f else 0f
        return ((progress - start) / (end - start)).coerceIn(0f, 1f)
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
