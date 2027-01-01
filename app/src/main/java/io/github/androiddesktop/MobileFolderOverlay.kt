package io.github.androiddesktop

import android.content.ClipData
import android.content.Context
import android.graphics.Color
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import kotlin.math.roundToInt

internal class MobileFolderOverlay(
    context: Context,
    host: FrameLayout,
    private val preview: View?,
    title: String,
    children: List<DesktopItemRecord>,
    tile: (DesktopItemRecord) -> View,
    close: () -> Unit,
    rename: () -> Unit,
    add: () -> Unit,
    private val reorder: (String, String) -> Unit,
    private val moveOut: (String, Float, Float) -> Boolean,
    private val outside: (Boolean) -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(size: Int) = (size * density).roundToInt()
    private val reduced = AppMotion.reducedMotion(context)
    private val titleView = TextView(context)
    private val grid = FrameLayout(context)
    private val scroll = ScrollView(context)
    private val scrim = View(context)
    private val icons = mutableListOf<View>()
    private val columns = minOf(4, (host.width / dp(76)).coerceAtLeast(1))
    private val cellWidth = minOf((host.width - dp(24)) / columns, (host.height * 0.20f).roundToInt().coerceAtLeast(dp(78)))
    private val cellHeight = (host.height * 0.15f).roundToInt().coerceIn(dp(63), dp(136))
    private val topInset = maxOf(host.paddingTop, host.rootWindowInsets?.systemWindowInsetTop ?: 0)
    private val bottomInset = maxOf(host.paddingBottom, host.rootWindowInsets?.systemWindowInsetBottom ?: 0)
    private val gridWidth = cellWidth * columns
    private val gridTop = maxOf(topInset + dp(52), (host.height * 0.235f).roundToInt())
    private val gridHeight = minOf(cellHeight * maxOf(1, (children.size + columns - 1) / columns),
        (host.height - gridTop - bottomInset - dp(8)).coerceAtLeast(1))
    private var lifted: View? = null
    private var exited = false
    private var accepted = false
    private var initialIndex = 0
    private val exit = Runnable {
        if (lifted != null) {
            exited = true
            scroll.visibility = INVISIBLE
            titleView.visibility = INVISIBLE
            scrim.alpha = 0f
            outside(true)
        }
    }

    init {
        contentDescription = title
        isFocusable = true
        setOnClickListener { close() }
        scrim.setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, 60))
        addView(scrim, LayoutParams(-1, -1))
        titleView.apply {
            text = title
            textSize = 18f
            setShadowLayer(dp(2).toFloat(), 0f, 1f, ColorUtils.setAlphaComponent(Color.BLACK, 180))
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { rename() }
            setOnLongClickListener {
                add()
                true
            }
        }
        addView(titleView, LayoutParams(gridWidth, dp(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = topInset + (gridTop - topInset - dp(48)) / 2
        })
        scroll.isVerticalScrollBarEnabled = false
        scroll.clipToPadding = false
        scroll.clipChildren = false
        grid.clipChildren = false
        scroll.addView(grid, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(gridWidth, gridHeight, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = gridTop
        })
        children.forEachIndexed { index, child ->
            val view = tile(child)
            view.tag = child.id
            icons.add(view)
            grid.addView(view, slot(index))
            view.setOnLongClickListener {
                view.startDragAndDrop(ClipData.newPlainText("folder", child.id),
                    View.DragShadowBuilder((view as ViewGroup).getChildAt(0)), view, 0)
            }
        }
        if (children.isEmpty()) grid.addView(TextView(context).apply {
            setText(R.string.desktop_folder_add_app)
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
            setOnClickListener { add() }
        }, LayoutParams(-1, cellHeight))
        setOnDragListener { _, event -> handleDrag(event) }
        if (!reduced) {
            scrim.alpha = 0f
            titleView.alpha = 0f
            doOnPreDraw { transition(true) }
        }
    }

    private fun slot(index: Int) = LayoutParams(cellWidth, cellHeight).apply {
        leftMargin = index % columns * cellWidth
        topMargin = index / columns * cellHeight
    }

    private fun moveTo(view: View, index: Int) {
        val from = icons.indexOf(view)
        if (index == from) return
        icons.removeAt(from)
        icons.add(index, view)
        for (i in minOf(index, from)..maxOf(index, from)) {
            val item = icons[i]
            val dest = slot(i)
            val x = item.x
            val y = item.y
            item.animate().cancel()
            item.layoutParams = dest
            item.translationX = x - dest.leftMargin
            item.translationY = y - dest.topMargin
            item.animate().translationX(0f).translationY(0f).setDuration(AppMotion.duration(context, 250L))
                .setInterpolator(MotionTokens.Underdamped).start()
        }
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val view = event.localState as? View ?: return false
        if (view !in icons) return false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                lifted = view
                initialIndex = icons.indexOf(view)
                accepted = false
                view.alpha = 0f
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                if (exited) return true
                val x = event.x - scroll.left
                val y = event.y - scroll.top
                if (x < 0 || x >= gridWidth || y < 0 || y >= gridHeight) {
                    if (!exitPending) {
                        exitPending = true
                        postDelayed(exit, 200L)
                    }
                } else {
                    removeCallbacks(exit)
                    exitPending = false
                    if (y < dp(24)) scroll.scrollBy(0, -dp(8))
                    if (y > gridHeight - dp(24)) scroll.scrollBy(0, dp(8))
                    val index = ((y.toInt() + scroll.scrollY) / cellHeight * columns + x.toInt() / cellWidth)
                    moveTo(view, index.coerceIn(0, icons.lastIndex))
                }
            }
            DragEvent.ACTION_DROP -> {
                if (exited) {
                    val location = IntArray(2).also(::getLocationOnScreen)
                    accepted = moveOut(view.tag as String, event.x + location[0], event.y + location[1])
                } else {
                    val index = icons.indexOf(view)
                    if (index != initialIndex) {
                        val target = icons[if (index > initialIndex) index - 1 else index + 1]
                        reorder(view.tag as String, target.tag as String)
                    } else view.performContextClick()
                    accepted = true
                }
                return accepted
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                removeCallbacks(exit)
                exitPending = false
                if (!accepted) {
                    moveTo(view, initialIndex)
                    if (exited) {
                        outside(false)
                        titleView.visibility = VISIBLE
                        scroll.visibility = VISIBLE
                        scrim.alpha = 1f
                    }
                }
                exited = false
                view.alpha = 1f
                lifted = null
            }
        }
        return true
    }

    private var exitPending = false

    private var previewPoints = emptyList<IntArray>()

    fun capturePreviewPositions() {
        val pane = preview as? ViewGroup ?: return
        previewPoints = List(pane.childCount) { index -> IntArray(2).also(pane.getChildAt(index)::getLocationOnScreen) }
    }

    fun transition(open: Boolean, finished: () -> Unit = {}) {
        removeCallbacks(exit)
        if (reduced) {
            finished()
            return
        }
        val duration = if (open) 850L else 800L
        val motion = android.animation.TimeInterpolator { fraction ->
            val progress = if (open) fraction else (fraction * 1.6f).coerceAtMost(1f)
            MotionTokens.Underdamped.getInterpolation(progress)
        }
        val origin = IntArray(2).also(::getLocationOnScreen)
        val pane = preview as? ViewGroup
        icons.forEachIndexed { index, icon ->
            val target = if (pane != null && pane.childCount > 0) pane.getChildAt(index % pane.childCount) else preview
            val point = if (previewPoints.isNotEmpty()) previewPoints[index % previewPoints.size]
                else IntArray(2).also { target?.getLocationOnScreen(it) }
            val dx = point[0] - origin[0] + (target?.width ?: 0) / 2f - scroll.left - icon.left - icon.width / 2f
            val dy = point[1] - origin[1] + (target?.height ?: 0) / 2f - scroll.top - icon.top + scroll.scrollY - icon.height / 2f
            val scale = ((target?.width ?: 0) / dp(52).toFloat()).coerceIn(0.10f, 1f)
            icon.animate().cancel()
            if (open) {
                icon.translationX = dx
                icon.translationY = dy
                icon.scaleX = scale
                icon.scaleY = scale
                icon.alpha = 0f
            }
            val end = if (open) 1f else scale
            icon.animate().translationX(if (open) 0f else dx).translationY(if (open) 0f else dy)
                .scaleX(end).scaleY(end).alpha(if (open) 1f else 0f)
                .setStartDelay((index % columns + index / columns).coerceAtMost(6) * 10L)
                .setDuration(duration - 60).setInterpolator(motion).start()
        }
        titleView.animate().alpha(if (open) 1f else 0f).setDuration(if (open) 200 else 100).start()
        scrim.animate().alpha(if (open) 1f else 0f).setDuration(if (open) 250L else 430L)
            .setInterpolator(MotionTokens.EaseOut).withEndAction { finished() }.start()
    }
}
