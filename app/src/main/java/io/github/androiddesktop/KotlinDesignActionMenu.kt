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
 * Trigger-relative placement with screen-edge flipping, user-defined menu corners,
 * 36 dp rows, and a shared fade for opening and closing. Androiddesktop keeps a single action-menu primitive so
 * desktop, window, launcher, browser, file and widget actions cannot drift into platform PopupMenu
 * behavior again.
 */
object KotlinDesignActionMenu {
    private const val OpenMs = 180L
    private const val CloseMs = 150L
    private var active: Handle? = null
    internal val isOpen get() = active?.isShowing == true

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
        private val panel: View,
        private val rows: List<View>,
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
                    applyFrame(progress)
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
                applyFrame(1f)
                return
            }
            progress = 0f
            applyFrame(0f)
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = OpenMs
                interpolator = LinearInterpolator()
                addUpdateListener { value ->
                    progress = value.animatedValue as Float
                    applyFrame(progress)
                }
                start()
            }
        }

        internal fun dismissImmediately() {
            if (removed) return
            animator?.cancel()
            removeNow()
        }

        private fun applyFrame(value: Float) {
            panel.alpha = value.coerceIn(0f, 1f)
            rows.forEach { it.alpha = 1f }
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
        point: android.graphics.Point? = null,
        onShown: ((Handle) -> Unit)? = null,
    ): Handle = showWithTools(anchor, items, gravity, point, emptyList(), onShown)

    internal fun showWithTools(
        anchor: View,
        items: List<Item>,
        gravity: Int,
        point: android.graphics.Point?,
        quick: List<Item>,
        onShown: ((Handle) -> Unit)? = null,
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

        val toolsHeight = if (quick.isEmpty()) 0 else dp(46f)
        val contentHeight = toolsHeight + verticalPadding * 2 + nodes.sumOf { node ->
            if (node is Node.Divider) dividerHeight else rowHeight
        }
        val rootLocation = IntArray(2).also(root::getLocationOnScreen)
        val anchorLocation = IntArray(2).also(anchor::getLocationOnScreen)
        val anchorLeft = anchorLocation[0] - rootLocation[0] + (point?.x ?: 0)
        val anchorTop = anchorLocation[1] - rootLocation[1] + (point?.y ?: 0)
        val anchorRight = anchorLeft + if (point == null) anchor.width else 0
        val anchorBottom = anchorTop + if (point == null) anchor.height else 0
        val edgeInset = dp(8f)
        val rootGap = dp(8f)
        val fullHeight = minOf(contentHeight, (root.height - edgeInset * 2).coerceAtLeast(1))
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
            background = DesktopAppearance.menu(resources.displayMetrics.density,
                Material3Tokens.SurfaceContainerHigh, ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 56))
            elevation = dp(8f).toFloat()
            clipToOutline = true
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        val shortcuts = quick.map { action ->
            BuiltinMaterialActions.icon(activity, requireNotNull(action.iconRes), action.label).apply {
                isEnabled = action.enabled
                if (action.destructive) iconTint = ColorStateList.valueOf(Material3Tokens.Error)
                if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = action.label
            }
        }
        if (shortcuts.isNotEmpty()) {
            val bar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                this.gravity = Gravity.CENTER
                setPadding(dp(6f), 0, dp(6f), dp(4f))
                minimumWidth = dp(42f) * shortcuts.size + dp(12f)
                for (button in shortcuts) addView(button, LinearLayout.LayoutParams(0, -1, 1f))
            }
            panel.addView(bar, LinearLayout.LayoutParams(-1, toolsHeight))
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

        // Measure the real icon, label, gap, key combination and submenu chevron.
        val natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        panel.measure(natural, natural)
        val availableWidth = (root.width - edgeInset * 2).coerceAtLeast(1)
        val menuWidth = panel.measuredWidth.coerceIn(dp(176f), dp(360f)).coerceAtMost(availableWidth)
        val horizontalGravity = Gravity.getAbsoluteGravity(gravity, anchor.layoutDirection) and Gravity.HORIZONTAL_GRAVITY_MASK
        val desiredX = when (horizontalGravity) {
            Gravity.CENTER_HORIZONTAL -> anchorLeft + (anchorRight - anchorLeft - menuWidth) / 2
            Gravity.RIGHT -> anchorRight - menuWidth
            else -> anchorLeft
        }

        val x = desiredX.coerceIn(edgeInset, (root.width - edgeInset - menuWidth).coerceAtLeast(edgeInset))
        val viewport = if (contentHeight <= fullHeight) panel else android.widget.ScrollView(activity).apply {
            val shape = panel.background
            panel.background = null
            background = shape
            elevation = panel.elevation
            panel.elevation = 0f
            clipToOutline = true
            addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, contentHeight))
        }
        root.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.addView(
            viewport,
            FrameLayout.LayoutParams(menuWidth, fullHeight).apply {
                leftMargin = x
                topMargin = y
            },
        )

        val handle = Handle(root, overlay, viewport, rowViews, anchor)
        shortcuts.forEachIndexed { index, shortcut ->
            shortcut.setOnClickListener {
                handle.dismiss()
                quick[index].onInvoke()
            }
        }
        nodes.forEachIndexed { index, node ->
            val item = (node as? Node.Action)?.item ?: return@forEachIndexed
            rowViews[index].setOnClickListener {
                if (!item.enabled) return@setOnClickListener
                if (item.children.isNotEmpty()) {
                    // Read the row's screen position before show() removes the previous menu.
                    show(rowViews[index], item.children, Gravity.START, onShown = onShown)
                } else {
                    handle.dismiss()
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
        onShown?.invoke(handle)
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


    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
