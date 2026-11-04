package io.github.androiddesktop

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Measures the three pills against the same safe content rectangle. */
internal class DesktopTopBarLayout(context: Context) : FrameLayout(context) {
    data class Budget(val rowHeight: Int, val centerHeight: Int, val clockWidth: Int, val twoRows: Boolean)

    lateinit var row: LinearLayout
    lateinit var startPill: View
    lateinit var controlsPill: View
    lateinit var controlsGap: View
    lateinit var notificationsPill: View
    lateinit var notificationsGap: View
    lateinit var center: View
    var edgeForWidth: (Int) -> Int = { 0 }
    var gap = 0
    lateinit var budget: (Int) -> Budget
    var onCenterBudget: (Int, Int) -> Unit = { _, _ -> }
    var onContentHeight: (Int) -> Unit = {}
    private var awaitingHeight = false
    private var centerLeft = 0
    private var centerTop = 0
    private var rowLeft = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val edge = edgeForWidth((width - paddingLeft - paddingRight).coerceAtLeast(0))
        val contentLeft = paddingLeft + edge
        val contentWidth = (width - paddingLeft - paddingRight - edge * 2).coerceAtLeast(0)
        val current = budget(contentWidth)
        val contentHeight = current.rowHeight + if (current.twoRows) current.centerHeight + gap else 0
        if (minimumHeight != contentHeight) {
            minimumHeight = contentHeight
            onContentHeight(contentHeight)
            if (!awaitingHeight && MeasureSpec.getSize(heightMeasureSpec) < contentHeight + paddingTop + paddingBottom) {
                awaitingHeight = true
                val observer = viewTreeObserver
                observer.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        observer.removeOnPreDrawListener(this)
                        awaitingHeight = false
                        requestLayout()
                        return false
                    }
                })
            }
        }
        row.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(current.rowHeight, MeasureSpec.EXACTLY))
        fun occupied(view: View): Int = if (view.visibility == View.GONE) 0 else view.measuredWidth
        val startWidth = occupied(startPill)
        val endWidth = occupied(controlsPill) + occupied(controlsGap) + occupied(notificationsPill) + occupied(notificationsGap)
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        val leftLimit = contentLeft + (if (current.twoRows) 0 else (if (rtl) endWidth else startWidth) + gap)
        val rightLimit = contentLeft + contentWidth - (if (current.twoRows) 0 else (if (rtl) startWidth else endWidth) + gap)
        val available = (rightLimit - leftLimit).coerceAtLeast(0)
        onCenterBudget(current.clockWidth, available)
        val requested = center.layoutParams.width.takeIf { it > 0 } ?: current.clockWidth
        val centerWidth = minOf(requested, available)
        center.measure(MeasureSpec.makeMeasureSpec(centerWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(current.centerHeight, MeasureSpec.EXACTLY))
        centerLeft = (contentLeft + (contentWidth - centerWidth) / 2)
            .coerceIn(leftLimit, maxOf(leftLimit, rightLimit - centerWidth))
        centerTop = paddingTop + if (current.twoRows) current.rowHeight + gap else (current.rowHeight - current.centerHeight) / 2
        rowLeft = contentLeft
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        row.layout(rowLeft, paddingTop, rowLeft + row.measuredWidth, paddingTop + row.measuredHeight)
        center.layout(centerLeft, centerTop, centerLeft + center.measuredWidth, centerTop + center.measuredHeight)
    }
}
