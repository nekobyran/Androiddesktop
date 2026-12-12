package io.github.androiddesktop

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 一块会随选中项移动的高亮。位置与高度由宿主给出的行坐标驱动，
 * 位移走 [DesktopSpring] 的过阻尼刚度弹簧；减少动效时直接落位。
 */
internal class DesktopMovingHighlight(
    context: Context,
    private val tagShape: Boolean = false,
) : View(context) {
    private var lastTop = 0f
    private var lastHeight = 0
    private var anim: androidx.dynamicanimation.animation.SpringAnimation? = null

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
    data class Item(val id: Int, val label: String, val iconRes: Int)

    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val highlight = DesktopMovingHighlight(context).apply {
        setColor(Material3Tokens.SecondaryContainer)
    }
    private val content = FrameLayout(context).apply {
        clipChildren = true
        addView(highlight, LayoutParams(LayoutParams.MATCH_PARENT, dp(rowHeightDp)))
        addView(rows, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private var items: List<Item> = emptyList()
    private var selectedId: Int? = null
    private var pendingAnimate = false

    init {
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setItems(next: List<Item>, keepSelection: Boolean = true) {
        items = next
        rows.removeAllViews()
        next.forEach { item ->
            rows.addView(buildRow(item), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(rowHeightDp)).apply {
                bottomMargin = dp(2)
            })
        }
        if (!keepSelection || next.none { it.id == selectedId }) selectedId = next.firstOrNull()?.id
        rows.post { syncSelection(animate = pendingAnimate) }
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

    private fun buildRow(item: Item): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(10), 0)
        background = Material3Tokens.ripple(android.graphics.Color.TRANSPARENT, DesktopShape.RADIUS_DP)
        contentDescription = item.label
        isClickable = true
        isFocusable = true
        AppMotion.installPressFeedback(this)
        addView(ImageView(context).apply {
            setImageResource(item.iconRes)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)).apply { rightMargin = dp(12) })
        addView(TextView(context).apply {
            text = item.label
            gravity = Gravity.CENTER_VERTICAL
            textSize = textSizeSp
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        setOnClickListener {
            if (selectedId != item.id) {
                selectedId = item.id
                syncSelection(animate = true)
                onSelected(item.id)
            } else {
                onSelected(item.id)
            }
        }
    }

    private fun syncSelection(animate: Boolean) {
        val id = selectedId ?: return
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) {
            highlight.visibility = INVISIBLE
            return
        }
        val row = rows.getChildAt(index) ?: return
        val top = row.top.toFloat()
        highlight.moveTo(top, row.height.coerceAtLeast(dp(rowHeightDp)), animate)
        for (i in 0 until rows.childCount) {
            val child = rows.getChildAt(i) as? LinearLayout ?: continue
            val text = child.getChildAt(1) as? TextView ?: continue
            val icon = child.getChildAt(0) as? ImageView ?: continue
            val checked = i == index
            text.setTextColor(if (checked) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant)
            text.typeface = if (checked) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (checked) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant,
            )
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
