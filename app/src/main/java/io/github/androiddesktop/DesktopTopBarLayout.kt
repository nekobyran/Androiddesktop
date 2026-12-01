package io.github.androiddesktop

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Measures the left, centered and right widgets.
 *
 * - [DesktopTopBarLayoutStyle.FullWidth]：所有 widget 共用一整条连续材质（默认，现有视觉）。
 * - [DesktopTopBarLayoutStyle.TripleSection]：左 / 中 / 右三块各自独立的材质背景，
 *   中间时钟岛始终真正居中，左右两块状态可变宽，互不覆盖。
 *
 * 测量与排布逻辑（双行预算、小屏两行回落、居中约束）在两种模式下保持一致，
 * 仅切换“画几块背景”。参考 DMS v1.5.3 的 Section 分离布局。
 */
internal class DesktopTopBarLayout(context: Context) : FrameLayout(context) {
    data class Budget(val rowHeight: Int, val centerHeight: Int, val clockWidth: Int, val twoRows: Boolean)

    lateinit var row: LinearLayout
    lateinit var surface: View
    /** 三段式下左 / 中 / 右三块独立材质背景；全宽模式下为 null。 */
    var surfaceStart: View? = null
    var surfaceCenter: View? = null
    var surfaceEnd: View? = null
    var layoutStyle: DesktopTopBarLayoutStyle = DesktopTopBarLayoutStyle.FullWidth
    lateinit var startPill: View
    lateinit var controlsPill: View
    lateinit var controlsGap: View
    lateinit var notificationsPill: View
    lateinit var notificationsGap: View
    lateinit var center: View
    var edgeForWidth: (Int) -> Int = { 0 }
    var gap = 0
    var sectionCornerRadius = 0f
    lateinit var budget: (Int) -> Budget
    var onCenterBudget: (Int, Int) -> Unit = { _, _ -> }
    var onContentHeight: (Int) -> Unit = {}
    private val outerMargin = (4 * resources.displayMetrics.density).toInt()
    private var centerLeft = 0
    private var centerTop = 0
    private var rowLeft = 0
    private var startLeft = 0
    private var startSpan = 0
    private var endLeft = 0
    private var endSpan = 0
    private var centerSpan = 0
    private var measuredRowHeight = 0
    private var measuredCenterHeight = 0
    private var connectedEdges: FloatArray? = null
    private val naturalScratch = FloatArray(6)
    private val orderScratch = IntArray(3)

    data class ConnectedSection(
        val view: View,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val availableLeft: Float,
        val availableRight: Float,
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val surfaceWidth = (width - paddingLeft - paddingRight - outerMargin * 2).coerceAtLeast(0)
        val edge = edgeForWidth(surfaceWidth)
        val contentLeft = paddingLeft + outerMargin + edge
        val contentWidth = (surfaceWidth - edge * 2).coerceAtLeast(0)
        val current = budget(contentWidth)
        val contentHeight = current.rowHeight + if (current.twoRows) current.centerHeight + gap else 0
        surface.measure(
            MeasureSpec.makeMeasureSpec(surfaceWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(contentHeight, MeasureSpec.EXACTLY),
        )
        val requiredHeight = contentHeight + outerMargin * 2
        if (minimumHeight != requiredHeight) {
            minimumHeight = requiredHeight
            post { onContentHeight(requiredHeight) }
        }
        row.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(current.rowHeight, MeasureSpec.EXACTLY))
        fun occupied(view: View): Int = if (view.visibility == View.GONE) 0 else view.measuredWidth
        val leftWidth = occupied(startPill)
        val rightWidth = occupied(controlsPill) + occupied(controlsGap) + occupied(notificationsPill) + occupied(notificationsGap)
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val leftLimit = contentLeft + (if (current.twoRows) 0 else (if (rtl) rightWidth else leftWidth) + gap)
        val rightLimit = contentLeft + contentWidth - (if (current.twoRows) 0 else (if (rtl) leftWidth else rightWidth) + gap)
        val available = (rightLimit - leftLimit).coerceAtLeast(0)
        onCenterBudget(current.clockWidth, available)
        val requested = center.layoutParams.width.takeIf { it > 0 } ?: current.clockWidth
        val centerWidth = minOf(requested, available)
        center.measure(MeasureSpec.makeMeasureSpec(centerWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(current.centerHeight, MeasureSpec.EXACTLY))
        centerLeft = (contentLeft + (contentWidth - centerWidth) / 2)
            .coerceIn(leftLimit, maxOf(leftLimit, rightLimit - centerWidth))
        centerTop = paddingTop + outerMargin + if (current.twoRows) current.rowHeight + gap else (current.rowHeight - current.centerHeight) / 2
        rowLeft = contentLeft
        // 记录三段背景所需几何（均为本 View 局部坐标）。
        startLeft = if (rtl) contentLeft + contentWidth - leftWidth else contentLeft
        startSpan = leftWidth
        endLeft = if (rtl) contentLeft else contentLeft + contentWidth - rightWidth
        endSpan = rightWidth
        centerSpan = centerWidth
        measuredRowHeight = current.rowHeight
        measuredCenterHeight = current.centerHeight
        measureSectionSurfaces()
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
            resolveSize(requiredHeight + paddingTop + paddingBottom, heightMeasureSpec))
    }

    private fun measureSectionSurfaces() {
        val rowSpec = MeasureSpec.makeMeasureSpec(measuredRowHeight, MeasureSpec.EXACTLY)
        surfaceStart?.measure(MeasureSpec.makeMeasureSpec(startSpan, MeasureSpec.EXACTLY), rowSpec)
        surfaceEnd?.measure(MeasureSpec.makeMeasureSpec(endSpan, MeasureSpec.EXACTLY), rowSpec)
        surfaceCenter?.measure(
            MeasureSpec.makeMeasureSpec(centerSpan, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(measuredCenterHeight, MeasureSpec.EXACTLY),
        )
    }

    /** Natural section bounds are independent of a temporary popout extension. */
    private fun sections(): List<ConnectedSection> {
        val top = (paddingTop + outerMargin).toFloat()
        val items = listOfNotNull(
            surfaceStart?.takeIf { startSpan > 0 }?.let {
                ConnectedSection(it, startLeft.toFloat(), top, (startLeft + startSpan).toFloat(), top + measuredRowHeight, 0f, 0f)
            },
            surfaceCenter?.takeIf { centerSpan > 0 }?.let {
                ConnectedSection(it, centerLeft.toFloat(), centerTop.toFloat(), (centerLeft + centerSpan).toFloat(), (centerTop + measuredCenterHeight).toFloat(), 0f, 0f)
            },
            surfaceEnd?.takeIf { endSpan > 0 }?.let {
                ConnectedSection(it, endLeft.toFloat(), top, (endLeft + endSpan).toFloat(), top + measuredRowHeight, 0f, 0f)
            },
        ).sortedBy { it.left }
        return items.mapIndexed { index, section ->
            val before = items.getOrNull(index - 1)
            val after = items.getOrNull(index + 1)
            val leftLimit = before?.let { it.right + gap }
                ?: (paddingLeft + outerMargin).toFloat()
            val rightLimit = after?.let { it.left - gap }
                ?: (width - paddingRight - outerMargin).toFloat()
            section.copy(
                availableLeft = minOf(section.left, leftLimit),
                availableRight = maxOf(section.right, rightLimit),
            )
        }
    }

    fun connectedSectionForAnchor(anchor: View?): ConnectedSection? {
        if (layoutStyle != DesktopTopBarLayoutStyle.TripleSection) return null
        val candidates = sections()
        if (candidates.isEmpty()) return null
        fun isInside(view: View?, ancestor: View): Boolean {
            var current = view
            while (current != null) {
                if (current === ancestor) return true
                current = current.parent as? View
            }
            return false
        }
        val owner = when {
            isInside(anchor, startPill) -> surfaceStart
            isInside(anchor, center) -> surfaceCenter
            isInside(anchor, controlsPill) || isInside(anchor, notificationsPill) -> surfaceEnd
            else -> null
        }
        candidates.firstOrNull { it.view === owner }?.let { return it }
        val location = IntArray(2)
        val self = IntArray(2).also(::getLocationOnScreen)
        anchor?.getLocationOnScreen(location)
        val x = if (anchor != null && anchor.width > 0) location[0] - self[0] + anchor.width / 2f else width / 2f
        val y = if (anchor != null && anchor.height > 0) location[1] - self[1] + anchor.height / 2f else height / 2f
        return candidates.minByOrNull {
            val dx = maxOf(it.left - x, 0f, x - it.right)
            val dy = maxOf(it.top - y, 0f, y - it.bottom)
            dx * dx + dy * dy
        }
    }

    /** Reserve the horizontal corridor around any section on a lower row. */
    fun sectionForPopup(section: ConnectedSection, anchorX: Float): ConnectedSection? {
        var left = section.availableLeft
        var right = section.availableRight
        for (other in sections()) {
            if (other.view === section.view || other.top < section.bottom || other.right <= left || other.left >= right) continue
            val leftEnd = minOf(right, other.left - gap)
            val rightStart = maxOf(left, other.right + gap)
            val leftWidth = (leftEnd - left).coerceAtLeast(0f)
            val rightWidth = (right - rightStart).coerceAtLeast(0f)
            val minimum = 40f * resources.displayMetrics.density
            if (maxOf(leftWidth, rightWidth) < minimum) return null
            val useLeft = when {
                leftWidth < minimum -> false
                rightWidth < minimum -> true
                anchorX <= other.left && leftWidth * 2f >= rightWidth -> true
                anchorX >= other.right && rightWidth * 2f >= leftWidth -> false
                else -> leftWidth >= rightWidth
            }
            if (useLeft) right = leftEnd else left = rightStart
        }
        return section.copy(availableLeft = left, availableRight = right)
    }

    fun surfaceForAnchor(anchor: View?): View = connectedSectionForAnchor(anchor)?.view ?: surface

    private fun naturalSectionEdges(): FloatArray = floatArrayOf(
        startLeft.toFloat(), (startLeft + startSpan).toFloat(),
        centerLeft.toFloat(), (centerLeft + centerSpan).toFloat(),
        endLeft.toFloat(), (endLeft + endSpan).toFloat(),
    )

    fun currentSectionEdges(): FloatArray = connectedEdges?.copyOf() ?: naturalSectionEdges()
    fun restingSectionEdges(): FloatArray = naturalSectionEdges()

    fun extendedSectionEdges(section: ConnectedSection, bodyLeft: Float, bodyRight: Float, radius: Float): FloatArray {
        val edges = naturalSectionEdges()
        val index = when (section.view) {
            surfaceStart -> 0
            surfaceCenter -> 2
            surfaceEnd -> 4
            else -> return edges
        }
        // Leave the bar's own rounded corner outside the concave connector. When there
        // is not enough room, omit that connector and join the bar's straight bottom.
        val corner = minOf(sectionCornerRadius, (section.bottom - section.top) / 2f,
            (section.availableRight - section.availableLeft - 1f).coerceAtLeast(0f) / 2f)
        val leftArc = if (bodyLeft - section.availableLeft >= corner + radius) radius else 0f
        val rightArc = if (section.availableRight - bodyRight >= corner + radius) radius else 0f
        edges[index] = minOf(section.left, (bodyLeft - corner - leftArc).coerceAtLeast(section.availableLeft))
        edges[index + 1] = maxOf(section.right, (bodyRight + corner + rightArc).coerceAtMost(section.availableRight))
        return edges
    }

    fun setConnectedSectionEdges(edges: FloatArray?) {
        if (edges == null) {
            connectedEdges = null
        } else {
            val current = connectedEdges ?: FloatArray(6).also { connectedEdges = it }
            edges.copyInto(current)
            keepSectionsSeparate(current)
        }
        if (isLaidOut) layoutSectionSurfaces()
    }

    private fun keepSectionsSeparate(edges: FloatArray) {
        val natural = naturalScratch
        natural[0] = startLeft.toFloat()
        natural[1] = (startLeft + startSpan).toFloat()
        natural[2] = centerLeft.toFloat()
        natural[3] = (centerLeft + centerSpan).toFloat()
        natural[4] = endLeft.toFloat()
        natural[5] = (endLeft + endSpan).toFloat()
        // Sort the three natural segments in physical order, independently of RTL.
        var count = 0
        for (index in 0..4 step 2) {
            if (natural[index + 1] <= natural[index]) continue
            var position = count
            while (position > 0 && natural[orderScratch[position - 1]] > natural[index]) {
                orderScratch[position] = orderScratch[position - 1]
                position--
            }
            orderScratch[position] = index
            count++
        }
        for (i in 0 until count - 1) {
            val left = orderScratch[i]
            val right = orderScratch[i + 1]
            val minimumGap = minOf(gap.toFloat(), (natural[right] - natural[left + 1]).coerceAtLeast(0f))
            val overlap = edges[left + 1] + minimumGap - edges[right]
            if (overlap <= 0f) continue
            val leftExtension = (edges[left + 1] - natural[left + 1]).coerceAtLeast(0f)
            val rightExtension = (natural[right] - edges[right]).coerceAtLeast(0f)
            val total = leftExtension + rightExtension
            if (total <= 0f) continue
            val leftCut = minOf(leftExtension, overlap * leftExtension / total)
            edges[left + 1] -= leftCut
            edges[right] += minOf(rightExtension, overlap - leftCut)
        }
    }

    private fun layoutSectionSurfaces() {
        val top = paddingTop + outerMargin
        val edges = connectedEdges
        fun place(view: View?, index: Int, naturalLeft: Int, y: Int, span: Int) {
            view ?: return
            val l = edges?.get(index)?.toInt() ?: naturalLeft
            val r = edges?.get(index + 1)?.toInt() ?: naturalLeft + span
            view.layout(l, y, maxOf(l, r), y + view.measuredHeight)
        }
        place(surfaceStart, 0, startLeft, top, startSpan)
        place(surfaceCenter, 2, centerLeft, centerTop, centerSpan)
        place(surfaceEnd, 4, endLeft, top, endSpan)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val surfaceLeft = paddingLeft + outerMargin
        val surfaceTop = paddingTop + outerMargin
        surface.layout(surfaceLeft, surfaceTop, surfaceLeft + surface.measuredWidth, surfaceTop + surface.measuredHeight)
        row.layout(rowLeft, surfaceTop, rowLeft + row.measuredWidth, surfaceTop + row.measuredHeight)
        center.layout(centerLeft, centerTop, centerLeft + center.measuredWidth, centerTop + center.measuredHeight)
        if (layoutStyle == DesktopTopBarLayoutStyle.TripleSection) {
            layoutSectionSurfaces()
        }
    }
}
