package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/**
 * 一块会随选中项移动的高亮。位置与高度由宿主给出的行坐标驱动，
 * [DesktopSpring] 同步更新位置与高度，减少动效时直接落位。
 */
internal class DesktopMovingHighlight(
    context: Context,
    private val tagShape: Boolean = false,
) : View(context) {
    private var lastTop = 0f
    private var lastHeight = 0
    private var anim: android.animation.ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    fun setColor(color: Int) {
        background = if (tagShape) {
            ConcaveTagDrawable(
                color,
                DesktopShape.px(context, DesktopShape.ATTACHED_RADIUS_DP).toFloat(),
            )
        } else {
            Material3Tokens.surface(color, DesktopShape.RADIUS_DP)
        }
    }

    fun place(top: Float, height: Int) {
        lastTop = top
        lastHeight = height
        applyPlace(top, height)
    }

    fun moveTo(top: Float, height: Int, animate: Boolean = true) {
        anim?.cancel()
        if (visibility != VISIBLE) {
            visibility = VISIBLE
            place(top, height)
            return
        }
        if (lastHeight <= 0) lastHeight = height
        anim = DesktopSpring.morph(
            host = this,
            fromTop = lastTop,
            fromHeight = lastHeight.toFloat(),
            toTop = top,
            toHeight = height.toFloat(),
            animate = animate,
        ) { nextTop, nextHeight ->
            lastTop = nextTop
            lastHeight = nextHeight.toInt()
            applyPlace(nextTop, lastHeight)
        }
    }

    private fun applyPlace(top: Float, height: Int) {
        val lp = (layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            height,
        )
        lp.height = height.coerceAtLeast(1)
        lp.topMargin = top.toInt()
        lp.gravity = Gravity.TOP
        layoutParams = lp
        requestLayout()
    }
}

/**
 * 设置页 / 文件管理侧栏共用的导航列表：透明行 + 下方移动高亮。
 *
 * 行自身不画选中底色，选中态只由 [DesktopMovingHighlight] 承担，
 * 因此上一次选中的位置会沿弹簧轨迹平滑移到新位置。
 */
internal class DesktopNavList(
    context: Context,
    private val rowHeightDp: Int = 48,
    private val iconSizeDp: Int = 22,
    private val textSizeSp: Float = 14f,
    private val onSelected: (Int) -> Unit,
) : FrameLayout(context) {
    data class Item(val id: Int, val label: String, val iconRes: Int, val description: String = "", val group: Int = 0)

    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val highlight = DesktopMovingHighlight(context).apply {
        setColor(Material3Tokens.SecondaryContainer)
    }
    private val content = FrameLayout(context).apply {
        clipChildren = true
        addView(highlight, LayoutParams(LayoutParams.MATCH_PARENT, dp(rowHeightDp)))
        addView(rows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val scroll = object : ScrollView(context) {
        override fun getTopFadingEdgeStrength() = if (canScrollVertically(-1)) 1f else 0f
        override fun getBottomFadingEdgeStrength() = if (canScrollVertically(1)) 1f else 0f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (isVerticalFadingEdgeEnabled) setFadingEdgeLength(h / 5)
        }
    }.apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private var items: List<Item> = emptyList()
    private var selectedId: Int? = null
    private var pendingAnimate = false
    private val rowStates = mutableListOf<RowState>()
    private val curves by lazy { SettingsCurves.load(context) }

    init {
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setItems(next: List<Item>, keepSelection: Boolean = true) {
        items = next
        if (!keepSelection || next.none { it.id == selectedId }) selectedId = next.firstOrNull()?.id
        rowStates.forEach { it.cancelAnimation() }
        rowStates.clear()
        rows.removeAllViews()
        val describedFlags = next.map { it.description.isNotEmpty() }
        val grouped = describedFlags.any { it }
        val inset = if (grouped) dp(16) else 0
        // The margin scrolls with the rows. Padding the viewport would leave an
        // unfaded strip of the previous row above the mask.
        rows.setPadding(0, inset, 0, inset)
        scroll.isVerticalFadingEdgeEnabled = grouped
        if (grouped && scroll.height > 0) scroll.setFadingEdgeLength(scroll.height / 5)
        fun append(index: Int) {
            val item = next[index]
            val hasDescription = describedFlags[index]
            val first = hasDescription && (index == 0 || !describedFlags[index - 1] || next[index - 1].group != item.group)
            val last = hasDescription && (index == next.lastIndex || !describedFlags[index + 1] || next[index + 1].group != item.group)
            val active = hasDescription && item.id == selectedId
            val row = buildRow(item, active, first, last)
            DesktopTypography.bindSettings(row)
            val height = if (hasDescription) LayoutParams.WRAP_CONTENT else dp(rowHeightDp)
            val bottomMargin = if (hasDescription) {
                if (index == next.lastIndex) 0 else if (last) dp(16) else dp(4)
            } else {
                dp(2)
            }
            rows.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, height).apply {
                this.bottomMargin = bottomMargin
            })
        }
        if (grouped) {
            // Build only a small batch on each frame, including after a search changes the list.
            fun fill() {
                if (items !== next) return
                val end = minOf(rows.childCount + 3, next.size)
                while (rows.childCount < end) append(rows.childCount)
                if (end < next.size) rows.postOnAnimation { fill() }
                else syncSelection(animate = false)
            }
            rows.postOnAnimation { fill() }
        } else {
            next.indices.forEach(::append)
            rows.post { syncSelection(animate = pendingAnimate) }
        }
    }

    fun check(id: Int, animate: Boolean = true) {
        if (selectedId == id && highlight.visibility == VISIBLE) {
            syncSelection(animate = false)
            return
        }
        selectedId = id
        pendingAnimate = animate
        rows.post { syncSelection(animate) }
    }

    fun currentId(): Int? = selectedId

    private inner class RowState(
        val root: View,
        val icon: ImageView,
        val title: TextView,
        val contentShape: GradientDrawable? = null,
        val badgeShape: GradientDrawable? = null,
        val first: Boolean = false,
        val last: Boolean = false,
        initialActive: Boolean = false,
    ) {
        val described: Boolean get() = contentShape != null
        private var active = initialActive
        private var pressed = false
        private var overlay = 0f
        private var overlayTarget = 0f
        private var overlayAnimator: android.animation.ValueAnimator? = null
        private var colorMotion: android.animation.ValueAnimator? = null
        private var cornerMotion: android.animation.ValueAnimator? = null
        private var color = 0
        private var badgeColor = 0
        private var iconColor = 0
        private var radii = FloatArray(4)

        init {
            if (described) snapToTarget()
        }

        fun setActive(checked: Boolean, animate: Boolean) {
            if (!described || active == checked) return
            active = checked
            animateToTarget(animate)
            if (animate && !AppMotion.reducedMotion(root.context)) animateColors()
        }

        fun updateInteraction() {
            if (pressed != root.isPressed) {
                pressed = root.isPressed
                animateToTarget(true)
            }
            val next = when {
                !root.isEnabled -> 0f
                pressed -> 0.10f
                root.isHovered -> 0.08f
                root.isFocused -> 0.10f
                else -> 0f
            }
            if (next == overlayTarget) return
            overlayTarget = next
            overlayAnimator?.cancel()
            overlayAnimator = android.animation.ValueAnimator.ofFloat(overlay, next).apply {
                duration = AppMotion.duration(root.context, 150L)
                interpolator = curves.fastEffects
                addUpdateListener {
                    overlay = it.animatedValue as Float
                    contentShape?.setColor(ColorUtils.blendARGB(color, Material3Tokens.OnSurface, overlay))
                }
                start()
            }
        }

        fun cancelAnimation() {
            overlayAnimator?.cancel()
            colorMotion?.cancel()
            cornerMotion?.cancel()
        }

        private fun targetColor(): Int =
            if (active) Material3Tokens.SecondaryContainer else Material3Tokens.SurfaceContainerHigh

        private fun targetBadgeColor(): Int =
            if (active) Material3Tokens.Primary else Material3Tokens.SecondaryContainer

        private fun targetIconColor(): Int =
            if (active) Material3Tokens.OnPrimary else Material3Tokens.OnSecondaryContainer

        private fun targetRadii(): FloatArray {
            val uniformDp = when {
                pressed -> 12f
                active -> 32f
                else -> -1f
            }
            if (uniformDp > 0f) {
                val radius = dp(uniformDp)
                return floatArrayOf(radius, radius, radius, radius)
            }
            val top = dp(if (first) 28f else 4f)
            val bottom = dp(if (last) 28f else 4f)
            return floatArrayOf(top, top, bottom, bottom)
        }

        private fun snapToTarget() {
            colorMotion?.cancel()
            cornerMotion?.cancel()
            applyColors(targetColor(), targetBadgeColor(), targetIconColor())
            applyCorners(targetRadii())
        }

        private fun animateToTarget(animate: Boolean) {
            if (!animate || AppMotion.reducedMotion(root.context)) {
                snapToTarget()
                return
            }
            val nextRadii = targetRadii()
            cornerMotion?.cancel()
            val from = radii.copyOf()
            cornerMotion = curves.defaultSpatial.animate { fraction ->
                for (i in radii.indices) radii[i] = (from[i] + (nextRadii[i] - from[i]) * fraction).toFloat()
                applyCorners(radii)
            }
        }

        private fun animateColors() {
            val fromColor = color
            val fromBadge = badgeColor
            val fromIcon = iconColor
            val nextColor = targetColor()
            val nextBadge = targetBadgeColor()
            val nextIcon = targetIconColor()
            colorMotion?.cancel()
            colorMotion = curves.effects.animate { progress ->
                fun blend(a: Int, b: Int) = ColorUtils.blendARGB(a, b, progress.toFloat())
                applyColors(blend(fromColor, nextColor), blend(fromBadge, nextBadge), blend(fromIcon, nextIcon))
            }
        }

        private fun applyColors(fill: Int, badge: Int, glyph: Int) {
            color = fill
            badgeColor = badge
            iconColor = glyph
            contentShape?.setColor(ColorUtils.blendARGB(color, Material3Tokens.OnSurface, overlay))
            badgeShape?.setColor(badgeColor)
            icon.imageTintList = ColorStateList.valueOf(iconColor)
        }

        private fun applyCorners(values: FloatArray) {
            if (values !== radii) values.copyInto(radii)
            contentShape?.cornerRadii = FloatArray(8) { radii[it / 2] }
        }
    }

    private fun buildRow(item: Item, initialActive: Boolean, first: Boolean, last: Boolean): View {
        val row = if (item.description.isNotEmpty()) {
            buildDescribedRow(item, initialActive, first, last)
        } else {
            buildLegacyRow(item)
        }
        row.setOnClickListener {
            if (selectedId != item.id) {
                selectedId = item.id
                syncSelection(animate = true)
                onSelected(item.id)
            } else {
                onSelected(item.id)
            }
        }
        return row
    }

    private fun buildLegacyRow(item: Item): View {
        val iconView = ImageView(context).apply {
            setImageResource(item.iconRes)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val titleView = TextView(context).apply {
            text = item.label
            gravity = Gravity.CENTER_VERTICAL
            textSize = textSizeSp
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(10), 0)
            background = Material3Tokens.ripple(android.graphics.Color.TRANSPARENT, DesktopShape.RADIUS_DP)
            contentDescription = item.label
            isClickable = true
            isFocusable = true
            AppMotion.installPressFeedback(this)
            addView(iconView, LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)).apply {
                rightMargin = dp(12)
            })
            addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
        }
        rowStates.add(RowState(row, iconView, titleView))
        return row
    }

    private fun buildDescribedRow(item: Item, initialActive: Boolean, first: Boolean, last: Boolean): View {
        val titleView = TextView(context).apply {
            text = item.label
            includeFontPadding = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(Material3Tokens.OnSurface)
            textSize = textSizeSp
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val descriptionView = TextView(context).apply {
            text = item.description
            includeFontPadding = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val badgeSize = titleView.lineHeight + descriptionView.lineHeight + dp(2)
        val badgeShape = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        val iconView = ImageView(context).apply {
            setImageResource(item.iconRes)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val badge = FrameLayout(context).apply {
            background = badgeShape
            iconView.translationY = dp(1f)
            addView(iconView, FrameLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp), Gravity.CENTER))
        }
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isBaselineAligned = false
            addView(titleView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(descriptionView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val contentShape = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }
        val row = object : LinearLayout(context) {
            var interaction: (() -> Unit)? = null
            override fun drawableStateChanged() {
                super.drawableStateChanged()
                interaction?.invoke()
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = contentShape
            pointerIcon = android.view.PointerIcon.getSystemIcon(context, android.view.PointerIcon.TYPE_HAND)
            contentDescription = item.label
            isClickable = true
            isFocusable = true
            addView(badge, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                rightMargin = dp(12)
            })
            addView(textColumn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
        }
        val state = RowState(
            root = row,
            icon = iconView,
            title = titleView,
            contentShape = contentShape,
            badgeShape = badgeShape,
            first = first,
            last = last,
            initialActive = initialActive,
        )
        row.interaction = state::updateInteraction
        rowStates.add(state)
        return row
    }

    private fun syncSelection(animate: Boolean) {
        val id = selectedId ?: return
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) {
            highlight.visibility = INVISIBLE
            return
        }
        val row = rows.getChildAt(index) ?: return
        if (rowStates.getOrNull(index)?.described == true) {
            scroll.post {
                if (selectedId == id && row.parent === rows && row.height > 0 && scroll.height > 0) {
                    val top = scroll.scrollY
                    val viewport = scroll.height
                    val y = when {
                        row.top < top + rows.paddingTop -> row.top - rows.paddingTop
                        row.bottom > top + viewport - rows.paddingBottom -> row.bottom + rows.paddingBottom - viewport
                        else -> top
                    }
                    // An active ScrollView scroller consumes the next DOWN even at zero distance.
                    if (y != top) scroll.scrollTo(0, y)
                }
            }
        }
        val selectedState = rowStates.getOrNull(index)
        if (selectedState?.described == true) {
            highlight.visibility = INVISIBLE
        } else {
            val top = row.top.toFloat()
            highlight.moveTo(top, row.height.coerceAtLeast(dp(rowHeightDp)), animate)
        }
        for (i in 0 until rows.childCount) {
            val state = rowStates.getOrNull(i) ?: continue
            val checked = i == index
            state.root.isSelected = checked
            if (state.described) {
                state.setActive(checked, animate)
            } else {
                state.title.setTextColor(if (checked) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant)
                state.title.typeface = if (checked) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
                state.icon.imageTintList = ColorStateList.valueOf(
                    if (checked) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant,
                )
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        rowStates.forEach { it.cancelAnimation() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
