package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.text.TextPaint
import kotlin.math.ceil
import kotlin.math.roundToInt
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged

/**
 * 设置页下拉选择字段与菜单。
 *
 * 字段保留原生 LinearLayout / TextView / ImageView / PopupWindow，
 * 对照 Nyxuri 31d080c 的 PreferenceSelect 和 SplitMenuButton。
 */
internal class DesktopDropdownField(context: Context) : LinearLayout(context) {
    private val curves = SettingsCurves.load(context)
    private val leading = Segment()
    private val trailing = Segment()
    private val hintView = TextView(context).apply {
        textSize = 14f
        includeFontPadding = false
        setTextColor(Material3Tokens.OnSurface)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    private val valueView = TextView(context).apply {
        textSize = 12f
        setTextColor(Material3Tokens.OnPrimary)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
    }
    private val chevron = ImageView(context).apply {
        setImageResource(R.drawable.ic_expand_more_24)
        imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimary)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val pillLeadingShape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.Primary)
    }
    private val pillTrailingShape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.Primary)
    }
    private val pill: LinearLayout
    private var inset = false
    private var menuVisible = false
    internal lateinit var onItemSelected: (Int) -> Unit
    internal var choices: (() -> List<String>)? = null
    internal val selectedLabel get() = valueView.text.toString()
    private var rotationMotion: ValueAnimator? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = dp(56)
        valueView.setPadding(dp(10), 0, dp(8), 0)
        valueView.background = pillLeadingShape
        val trailing = FrameLayout(context).apply {
            background = pillTrailingShape
            addView(chevron, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(valueView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
            addView(trailing, LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                leftMargin = dp(2)
            })
        }
        addView(hintView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(12)
            marginEnd = dp(8)
        })
        addView(pill, LayoutParams(dp(112), dp(36)).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginEnd = dp(8)
        })
        updatePillShapes()
        setInset(false)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!inset) return
        // The QML RowLayout and its children each center in logical pixels.
        val scale = resources.displayMetrics.density
        val rowHeight = (0 until childCount).maxOf { getChildAt(it).measuredHeight }
        fun centered(space: Int) = (space / (2f * scale)).roundToInt()
        val rowTop = centered(height - rowHeight)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val y = ((rowTop + centered(rowHeight - child.measuredHeight)) * scale).roundToInt()
            child.offsetTopAndBottom(y - child.top)
        }
    }

    fun setHint(text: CharSequence) {
        hintView.text = text
        if (valueView.text.isNotEmpty()) contentDescription = "$text，${valueView.text}"
    }

    fun addDescription(icon: Int?, description: String) {
        val position = indexOfChild(hintView)
        removeView(hintView)
        if (icon != null) addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, position, LayoutParams(dp(24), dp(24)))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(hintView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(TextView(context).apply {
                text = description
                textSize = 11f
                includeFontPadding = false
                setTextColor(Material3Tokens.Outline)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, position + (if (icon == null) 0 else 1), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = if (icon == null) 0 else dp(8)
            marginEnd = dp(8)
        })
    }

    fun setValue(text: CharSequence) {
        valueView.text = text
        contentDescription = "${hintView.text}，$text"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val textWidth = ceil(android.text.Layout.getDesiredWidth(valueView.text, valueView.paint)).toInt()
        val width = textWidth + valueView.paddingLeft + valueView.paddingRight + dp(2) + dp(34)
        pill.layoutParams.width = width.coerceIn(dp(112), dp(172))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (inset) {
            val textColumn = if (hintView.parent === this) hintView else hintView.parent as View
            val height = maxOf(pill.measuredHeight, textColumn.measuredHeight + dp(24))
            setMeasuredDimension(measuredWidth, View.resolveSize(height, heightMeasureSpec))
        }
    }

    /** 卡片内的选项与操作按钮使用同一层按键色。 */
    fun setInset(value: Boolean) {
        inset = value
        elevation = 0f
        (hintView.layoutParams as LayoutParams).marginStart = if (value) 0 else dp(12)
        (pill.layoutParams as LayoutParams).marginEnd = if (value) 0 else dp(8)
        background = if (value) {
            null
        } else {
            Material3Tokens.surface(
                Material3Tokens.SurfaceContainerLow,
                dp(DesktopShape.RADIUS_DP),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 90),
                1,
            )
        }
    }

    internal fun isInset(): Boolean = inset

    internal fun insertReset(reset: View) {
        addView(reset, indexOfChild(pill))
        (reset.layoutParams as LayoutParams).marginEnd = dp(8)
    }

    internal fun pillBounds(): Rect {
        val point = IntArray(2)
        pill.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + pill.width, point[1] + pill.height)
    }

    internal fun setMenuVisible(visible: Boolean, animate: Boolean = true) {
        if (menuVisible == visible) return
        menuVisible = visible
        updateSegments(animate)
        val targetRotation = if (visible) 180f else 0f
        rotationMotion?.cancel()
        if (!animate || AppMotion.reducedMotion(context)) {
            chevron.rotation = targetRotation
        } else {
            val start = chevron.rotation
            rotationMotion = curves.effects.animate { fraction ->
                chevron.rotation = (start + (targetRotation - start) * fraction).toFloat()
            }
        }
    }

    private inner class Segment {
        var radius = 4f
        var color = Material3Tokens.Primary
        private var targetRadius = radius
        private var targetColor = color
        private var cornerMotion: ValueAnimator? = null
        private var colorMotion: ValueAnimator? = null

        fun update(shape: GradientDrawable, radiusDp: Float, tint: Int, animate: Boolean) {
            if (radiusDp != targetRadius || !animate) {
                targetRadius = radiusDp
                cornerMotion?.cancel()
                if (animate) {
                    cornerMotion = ValueAnimator.ofFloat(radius, radiusDp).apply {
                        duration = curves.spatial.duration
                        interpolator = curves.spatial
                        addUpdateListener {
                            radius = it.animatedValue as Float
                            updatePillShapes()
                        }
                        start()
                    }
                } else {
                    radius = radiusDp
                    updatePillShapes()
                }
            }
            if (tint == targetColor && animate) return
            targetColor = tint
            colorMotion?.cancel()
            if (animate) {
                val from = color
                colorMotion = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = curves.effects.duration
                    interpolator = curves.effects
                    addUpdateListener {
                        color = ColorUtils.blendARGB(from, tint, it.animatedFraction)
                        shape.setColor(color)
                    }
                    start()
                }
            } else {
                color = tint
                shape.setColor(tint)
            }
        }
    }

    private var hot: Segment? = null
    private var pressedPart: Segment? = null

    private fun segmentAt(event: MotionEvent): Segment? {
        if (event.y < pill.top || event.y >= pill.bottom || event.x < pill.left || event.x >= pill.right) return null
        val localX = event.x - pill.left
        return if (localX >= valueView.left && localX < valueView.right) leading else trailing
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        hot = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else segmentAt(event)
        updateSegments()
        return super.onHoverEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pressedPart = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> segmentAt(event)
            else -> null
        }
        updateSegments()
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        hot = null
        pressedPart = null
        menuVisible = false
        rotationMotion?.cancel()
        chevron.rotation = 0f
        updateSegments(false)
        super.onDetachedFromWindow()
    }

    private fun updateSegments(animate: Boolean = true) {
        val motion = animate && isShown && !AppMotion.reducedMotion(context)
        fun update(segment: Segment, shape: GradientDrawable) {
            val pressed = pressedPart == segment
            val hovered = hot == segment
            val radius = when {
                menuVisible && segment == trailing -> 18f
                menuVisible || pressed || hovered -> 12f
                else -> 4f
            }
            val layer = ColorUtils.blendARGB(Material3Tokens.SurfaceContainerLow,
                Material3Tokens.OnSurfaceVariant, if (pressed) 0.15f else 0.08f)
            val tint = if (pressed || hovered) ColorUtils.blendARGB(Material3Tokens.Primary, layer,
                if (pressed) 0.30f else 0.13f) else Material3Tokens.Primary
            segment.update(shape, radius, tint, motion)
        }
        update(leading, pillLeadingShape)
        update(trailing, pillTrailingShape)
    }

    private fun updatePillShapes() {
        val outer = dp(36) / 2f
        val leadingInner = leading.radius * resources.displayMetrics.density
        val trailingInner = trailing.radius * resources.displayMetrics.density
        pillLeadingShape.setCornerRadii(
            floatArrayOf(
                outer, outer,
                leadingInner, leadingInner,
                leadingInner, leadingInner,
                outer, outer,
            ),
        )
        pillTrailingShape.setCornerRadii(
            floatArrayOf(
                trailingInner, trailingInner,
                outer, outer,
                outer, outer,
                trailingInner, trailingInner,
            ),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

internal object DesktopDropdown {
    private const val PopupMarginDp = 12
    private const val PopupPaddingDp = 8
    private const val ItemHeightDp = 48
    private const val ItemPaddingDp = 12
    private const val ItemRadiusDp = 4
    private const val PopupGapDp = 6
    private const val FadeMs = 150L

    internal class DropdownPopupWindow(
        contentView: View,
        width: Int,
        height: Int,
        focusable: Boolean,
    ) : PopupWindow(contentView, width, height, focusable) {
        private var closing = false
        var onCloseRequested: (() -> Unit)? = null

        override fun dismiss() {
            if (closing) return
            closing = true
            val callback = onCloseRequested
            if (!isShowing || callback == null) {
                super.dismiss()
                return
            }
            callback()
        }

        fun finishDismiss() {
            if (isShowing) super.dismiss()
        }
    }

    internal fun menuBounds(viewport: Rect, button: Rect, labelWidth: Float, count: Int, density: Float,
        searchable: Boolean = false): Rect {
        fun dp(value: Int) = (value * density).roundToInt()
        val margin = dp(PopupMarginDp)
        val left = viewport.left + margin
        val top = viewport.top + margin
        val right = viewport.right - margin
        val bottom = viewport.bottom - margin
        val width = (ceil(labelWidth).toInt() + dp(64))
            .coerceIn(dp(if (searchable) 260 else 190), dp(if (searchable) 300 else 260))
            .coerceAtMost((right - left).coerceAtLeast(1))
        val below = button.bottom + dp(PopupGapDp)
        val above = button.top - dp(PopupGapDp)
        val opensUp = searchable && bottom - below < dp(220) && above - top > bottom - below
        val rowCount = if (searchable) maxOf(1, count) else count
        val preferred = rowCount * dp(ItemHeightDp) + dp(PopupPaddingDp) * 2 + if (searchable) dp(46) else 0
        val cap = maxOf(dp(96), if (opensUp) above - top else bottom - below)
        val height = minOf(preferred, cap, (bottom - top).coerceAtLeast(1))
        val x = (button.right - width).coerceIn(left, maxOf(left, right - width))
        val y = (if (opensUp) above - height else below).coerceIn(top, maxOf(top, bottom - height))
        return Rect(x, y, x + width, y + height)
    }

    fun <T> show(
        field: DesktopDropdownField,
        values: List<T>,
        selected: T,
        labeler: (T) -> String,
        searchable: Boolean = false,
    ) {
        if (values.isEmpty() || !field.isAttachedToWindow) return
        val context = field.context
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val labels = values.map(labeler)
        val labelPaint = TextPaint().apply {
            textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                14f, context.resources.displayMetrics)
            typeface = DesktopTypography.uiFace(context)
        }
        val bounds = Rect()
        field.getWindowVisibleDisplayFrame(bounds)
        val button = field.pillBounds()
        // Button and safe bounds are in screen coordinates. PopupWindow expects the
        // offset from its parent window, which is nonzero in a floating dialog.
        val origin = IntArray(2)
        val local = IntArray(2)
        field.getLocationOnScreen(origin)
        field.getLocationInWindow(local)
        val windowX = origin[0] - local[0]
        val windowY = origin[1] - local[1]
        val labelWidth = labels.maxOf { labelPaint.measureText(it) }
        val menu = menuBounds(bounds, button, labelWidth, values.size, density, searchable)
        val stateLayerColor = ColorUtils.setAlphaComponent(
            Material3Tokens.OnSurface,
            (0.10f * 255f).toInt(),
        )
        val itemRadiusPx = dp(ItemRadiusDp).toFloat()

        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var popup: PopupWindow? = null
        fun option(index: Int, recycled: View? = null): LinearLayout {
            val checked = values[index] == selected
            if (recycled is LinearLayout) {
                recycled.contentDescription = if (checked) labels[index] + context.desktopText("，已选中") else labels[index]
                (recycled.getChildAt(1) as TextView).text = labels[index]
                return recycled
            }
            val shape = GradientDrawable().apply {
                setColor(if (checked) Material3Tokens.SecondaryContainer else Color.TRANSPARENT)
                cornerRadius = itemRadiusPx
            }
            val mask = GradientDrawable().apply {
                setColor(Material3Tokens.OnSurface)
                cornerRadius = itemRadiusPx
            }
            val rowBackground = RippleDrawable(
                ColorStateList.valueOf(stateLayerColor),
                shape,
                mask,
            )
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ItemPaddingDp), 0, dp(ItemPaddingDp), 0)
                background = rowBackground
                isClickable = !searchable
                isFocusable = !searchable
                isSelected = checked
                contentDescription = if (checked) labels[index] + context.desktopText("，已选中") else labels[index]
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_settings_check_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSecondaryContainer)
                    visibility = if (checked) View.VISIBLE else View.INVISIBLE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
                addView(TextView(context).apply {
                    text = labels[index]
                    textSize = 14f
                    DesktopTypography.bind(this, weight = if (checked) 500 else 400)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (checked) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurface)
                    gravity = Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (!searchable) setOnClickListener {
                    popup?.dismiss()
                    field.onItemSelected(index)
                }
            }
            return row
        }
        if (!searchable) values.indices.forEach { index ->
            rows.addView(option(index), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(ItemHeightDp),
            ))
        }

        val selectedIndex = values.indexOf(selected)
        val searchId = View.generateViewId()
        val results = if (searchable) android.widget.ListView(context) else null
        val card = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                val delta = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> 1
                    KeyEvent.KEYCODE_DPAD_UP -> -1
                    else -> 0
                }
                if (delta != 0) {
                    if (results != null) {
                        if (results.hasFocus()) {
                            if (delta > 0 || results.selectedItemPosition > 0) return super.dispatchKeyEvent(event)
                            if (event.action == KeyEvent.ACTION_DOWN) findViewById<View>(searchId)?.requestFocus()
                        } else if (event.action == KeyEvent.ACTION_DOWN && results.count > 0) {
                            results.requestFocusFromTouch()
                            results.setSelection(if (delta > 0) 0 else results.count - 1)
                        }
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val current = rows.indexOfChild(rows.focusedChild).takeIf { it >= 0 } ?: selectedIndex
                        val next = (current + delta).coerceIn(0, rows.childCount - 1)
                        rows.getChildAt(next).requestFocusFromTouch()
                    }
                    return true
                }
                if (event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
                if (event.action == KeyEvent.ACTION_UP) popup?.dismiss()
                return true
            }
        }.apply {
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerHighest,
                dp(12),
                Material3Tokens.OutlineVariant,
                1,
            )
            clipToOutline = true
            setPadding(dp(PopupPaddingDp), dp(PopupPaddingDp), dp(PopupPaddingDp), dp(PopupPaddingDp))
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (results != null) {
            var matches = labels.indices.toList()
            val adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = matches.size
                override fun getItem(position: Int) = matches[position]
                override fun getItemId(position: Int) = getItem(position).toLong()
                override fun getViewTypeCount() = 2
                override fun getItemViewType(position: Int) = if (getItem(position) == selectedIndex) 1 else 0
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = option(getItem(position), convertView)
                    if (row.layoutParams == null) {
                        row.layoutParams = android.widget.AbsListView.LayoutParams(-1, dp(ItemHeightDp))
                    }
                    return row
                }
            }
            fun select(position: Int) {
                popup?.dismiss()
                field.onItemSelected(matches[position])
            }
            results.divider = null
            results.dividerHeight = 0
            results.adapter = adapter
            results.setOnItemClickListener { _, _, position, _ -> select(position) }
            val search = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(6), 0)
            }
            val shape = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Material3Tokens.SurfaceContainerLow)
            }
            search.background = shape
            search.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_search_24)
                setColorFilter(Material3Tokens.OnSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(18)))
            val empty = TextView(context).apply {
                text = context.desktopText("未找到匹配的字体")
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER
                visibility = View.GONE
            }
            val input = android.widget.EditText(context).apply {
                id = searchId
                background = null
                setPadding(0, 0, 0, 0)
                setSingleLine()
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                hint = context.desktopText("搜索字体")
                contentDescription = hint
                setTextColor(Material3Tokens.OnSurface)
                setHintTextColor(Material3Tokens.OnSurfaceVariant)
                highlightColor = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 102)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                setOnFocusChangeListener { _, focused -> shape.setStroke(if (focused) dp(1) else 0, Material3Tokens.Primary) }
            }
            search.addView(input, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(6) })
            val clear = android.widget.ImageButton(context).apply {
                setImageResource(R.drawable.ic_close_24)
                setColorFilter(Material3Tokens.OnSurfaceVariant)
                contentDescription = context.desktopText("清除字体搜索")
                setPadding(dp(6), dp(6), dp(6), dp(6))
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
                visibility = View.GONE
                setOnClickListener {
                    input.text.clear()
                    input.requestFocusFromTouch()
                }
            }
            search.addView(clear, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(6) })
            input.doAfterTextChanged { value ->
                val query = value.toString().trim()
                clear.visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
                matches = labels.indices.filter { labels[it].contains(query, ignoreCase = true) }
                adapter.notifyDataSetChanged()
                empty.visibility = if (matches.isEmpty()) View.VISIBLE else View.GONE
                results.setSelection(0)
                val next = menuBounds(bounds, button, labelWidth, matches.size, density, true)
                popup?.update(next.left - windowX, next.top - windowY, next.width(), next.height())
            }
            input.setOnEditorActionListener { _, action, _ ->
                if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                if (matches.isNotEmpty()) select(0)
                true
            }
            val area = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(search, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(6) })
                addView(empty, LinearLayout.LayoutParams(-1, dp(48)))
                addView(results, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            DesktopTypography.bindSettings(area)
            card.addView(area, FrameLayout.LayoutParams(-1, -1))
        } else card.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val popupWindow = DropdownPopupWindow(card, menu.width(), menu.height(), true)
        popupWindow.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
            elevation = dp(10).toFloat()
            inputMethodMode = if (searchable) PopupWindow.INPUT_METHOD_NEEDED else PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        popup = popupWindow
        popupWindow.onCloseRequested = {
            if (searchable) context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(card.windowToken, 0)
            field.setMenuVisible(false, animate = true)
            card.animate().cancel()
            if (AppMotion.reducedMotion(context) || !field.isAttachedToWindow) {
                card.alpha = 0f
                popupWindow.finishDismiss()
            } else {
                card.animate()
                    .alpha(0f)
                    .setDuration(FadeMs)
                    .setInterpolator(AccelerateInterpolator(3f))
                    .withEndAction { popupWindow.finishDismiss() }
                    .start()
            }
        }
        popupWindow.setOnDismissListener {
            field.setMenuVisible(false, animate = false)
        }
        val reducedMotion = AppMotion.reducedMotion(context)
        field.setMenuVisible(true, animate = true)
        card.alpha = if (reducedMotion) 1f else 0f
        popupWindow.showAtLocation(field, Gravity.TOP or Gravity.LEFT, menu.left - windowX, menu.top - windowY)
        if (searchable) {
            card.findViewById<View>(searchId)?.requestFocusFromTouch()
        } else if (selectedIndex >= 0) scroll.doOnLayout {
            val row = rows.getChildAt(selectedIndex)
            val before = (scroll.height / row.height - 1).coerceAtLeast(0) / 2
            scroll.scrollTo(0, row.top - before * row.height)
            row.requestFocusFromTouch()
        }
        if (!reducedMotion) {
            card.animate()
                .alpha(1f)
                .setDuration(FadeMs)
                .setInterpolator(DecelerateInterpolator(3f))
                .start()
        }
    }
}
