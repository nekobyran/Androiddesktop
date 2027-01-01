package io.github.androiddesktop.files

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import io.github.androiddesktop.Material3Tokens
import kotlin.math.hypot

/** 滑动未选项或空白建立选框。已选项保留点击、长按菜单和整组拖放。 */
internal class FileBandSelection(
    private val list: RecyclerView,
    private val pathOf: (View) -> String?,
    private val selected: () -> Set<String>,
    private val change: (Set<String>) -> Unit,
    private val drag: (View, String) -> Boolean,
) : RecyclerView.SimpleOnItemTouchListener(), View.OnAttachStateChangeListener {
    private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
    private val box = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = 28f * list.resources.displayMetrics.density
    private val decoration = object : RecyclerView.ItemDecoration() {
        override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            if (!active) return
            paint.style = Paint.Style.FILL
            paint.color = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 45)
            canvas.drawRect(box, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = list.resources.displayMetrics.density.coerceAtLeast(1f)
            paint.color = Material3Tokens.Primary
            canvas.drawRect(box, paint)
        }
    }
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var lastX = 0f
    private var row: View? = null
    private var path: String? = null
    private var active = false
    private var armed = false
    private var original = emptySet<String>()
    private val crossed = mutableSetOf<String>()
    private val scroll = object : Runnable {
        override fun run() {
            if (!active) return
            val speed = when {
                lastY < edge -> -1
                lastY > list.height - edge -> 1
                else -> return
            }
            if (!list.canScrollVertically(speed)) return
            list.scrollBy(0, (speed * edge * .35f).toInt())
            update()
            list.postOnAnimation(this)
        }
    }

    init {
        list.addItemDecoration(decoration)
        list.addOnItemTouchListener(this)
        list.addOnAttachStateChangeListener(this)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (active) startY -= dy
            }
        })
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reset(false)
                if (e.isButtonPressed(MotionEvent.BUTTON_SECONDARY) || e.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) return false
                startX = e.x
                startY = e.y
                lastX = startX
                lastY = startY
                row = list.findChildViewUnder(e.x, e.y)
                path = row?.let(pathOf)
                armed = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (active) return true
                if (!armed || hypot(e.x - startX, e.y - startY) < slop) return false
                val item = row
                val key = path
                if (item != null && key != null && key in selected()) {
                    armed = false
                    item.cancelLongPress()
                    return drag(item, key)
                }
                lastX = e.x
                lastY = e.y
                begin()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                val consumed = active
                reset(e.actionMasked != MotionEvent.ACTION_UP)
                return consumed
            }
        }
        return false
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (active) {
                lastX = e.x
                lastY = e.y
                update()
                list.removeCallbacks(scroll)
                list.postOnAnimation(scroll)
            }
            MotionEvent.ACTION_UP -> reset(false)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> reset(true)
        }
    }

    private fun begin() {
        list.stopScroll()
        row?.cancelLongPress()
        armed = false
        active = true
        original = selected().toSet()
        list.parent?.requestDisallowInterceptTouchEvent(true)
        update()
        list.postOnAnimation(scroll)
    }

    private fun update() {
        box.set(minOf(startX, lastX), minOf(startY, lastY), maxOf(startX, lastX) + 1, maxOf(startY, lastY) + 1)
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            val key = pathOf(child) ?: continue
            if (box.intersects(child.x, child.y, child.x + child.width, child.y + child.height)) crossed += key
            else crossed -= key
        }
        val next = original + crossed
        if (next != selected()) change(next)
        list.invalidate()
    }

    private fun reset(cancel: Boolean) {
        armed = false
        list.removeCallbacks(scroll)
        if (active) {
            active = false
            if (cancel) change(original)
            crossed.clear()
            list.parent?.requestDisallowInterceptTouchEvent(false)
            list.invalidate()
        }
        row = null
        path = null
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = reset(false)
}