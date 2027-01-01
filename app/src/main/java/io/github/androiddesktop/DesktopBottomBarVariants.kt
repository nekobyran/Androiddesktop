package io.github.androiddesktop

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView

/** 四种底栏布局共享滚动视口：小窗口不能让各岛互相覆盖。 */
object DesktopBottomBarVariants {
    private const val SIDE_INSET_DP = 14

    fun build(
        context: Context,
        config: DesktopCustomization,
        holder: FrameLayout,
        makeIsland: (View) -> View,
        leftContent: View,
        centerContent: View?,
        rightContent: View?,
    ): View {
        holder.clipChildren = false
        holder.clipToPadding = false
        val density = context.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val direction = config.bottomBarDirection
        val gap = dp(config.bottomBarBottomGapDp)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        if (direction.vertical) {
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            column.addView(leftContent)
            centerContent?.let(column::addView)
            rightContent?.let(column::addView)
            val viewportContent = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(makeIsland(column))
            }
            val viewport = ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(viewportContent, ViewGroup.LayoutParams(wrap, wrap))
            }
            holder.addView(viewport, FrameLayout.LayoutParams(wrap, match, gravityFor(direction)).apply {
                if (direction == DesktopBarDirection.Left) leftMargin = gap else rightMargin = gap
                topMargin = dp(SIDE_INSET_DP)
                bottomMargin = dp(SIDE_INSET_DP)
            })
            return holder
        }

        fun contentRow(): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val row = contentRow()
        val inset = if (config.bottomBarLayoutStyle == DesktopBottomBarLayoutStyle.FullWidth) 0 else dp(SIDE_INSET_DP)
        when (config.bottomBarLayoutStyle) {
            DesktopBottomBarLayoutStyle.FullWidth -> {
                val inner = contentRow()
                inner.addView(leftContent)
                centerContent?.let { inner.addView(it, LinearLayout.LayoutParams(0, match, 1f)) }
                rightContent?.let(inner::addView)
                row.addView(makeIsland(inner), LinearLayout.LayoutParams(match, wrap))
            }
            DesktopBottomBarLayoutStyle.SingleIsland -> {
                row.gravity = Gravity.CENTER
                val inner = contentRow()
                inner.addView(leftContent)
                centerContent?.let(inner::addView)
                rightContent?.let(inner::addView)
                row.addView(makeIsland(inner))
            }
            DesktopBottomBarLayoutStyle.DoubleIsland -> {
                val left = contentRow()
                left.addView(leftContent)
                centerContent?.let(left::addView)
                row.addView(makeIsland(left))
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                })
                rightContent?.let { row.addView(makeIsland(it)) }
            }
            DesktopBottomBarLayoutStyle.TripleIsland -> {
                row.addView(makeIsland(leftContent))
                val middle = centerContent?.let(makeIsland) ?: View(context)
                row.addView(middle, LinearLayout.LayoutParams(wrap, wrap, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                })
                rightContent?.let { row.addView(makeIsland(it)) }
            }
        }
        val viewport = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(row, ViewGroup.LayoutParams(wrap, wrap))
        }
        holder.addView(viewport, FrameLayout.LayoutParams(match, wrap, gravityFor(direction)).apply {
            leftMargin = inset
            rightMargin = inset
            if (direction == DesktopBarDirection.Top) topMargin = gap else bottomMargin = gap
        })
        return holder
    }

    private fun gravityFor(direction: DesktopBarDirection): Int = when (direction) {
        DesktopBarDirection.Bottom -> Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        DesktopBarDirection.Top -> Gravity.CENTER_HORIZONTAL or Gravity.TOP
        DesktopBarDirection.Left -> Gravity.START or Gravity.CENTER_VERTICAL
        DesktopBarDirection.Right -> Gravity.END or Gravity.CENTER_VERTICAL
    }
}
