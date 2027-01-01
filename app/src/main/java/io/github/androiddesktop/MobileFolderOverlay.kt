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
    private val titleView = DesktopIconLabel(context)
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
        scrim.setBackgroundColor(ColorUtils.setAlphaComponent(Color.BLACK, 40))
        addView(scrim, LayoutParams(-1, -1))
        titleView.apply {
            text = title
            textSize = 18f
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
            doOnPreDraw { if (!closing) transition(true) }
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

    private var closing = false
    private var motion: android.animation.ValueAnimator? = null

    private data class Flight(
        val tile: View,
        val delay: Long,
        val dx: Float,
        val dy: Float,
        val scale: Float,
        val opacity: Float,
    )

    override fun onDetachedFromWindow() {
        removeCallbacks(exit)
        motion?.removeAllListeners()
        motion?.cancel()
        motion = null
        super.onDetachedFromWindow()
    }

    fun transition(open: Boolean, finished: () -> Unit = {}) {
        closing = !open
        removeCallbacks(exit)
        motion?.removeAllListeners()
        motion?.cancel()
        if (reduced) {
            finished()
            return
        }
        val durationMs = if (open) 850L else 800L
        val origin = IntArray(2).also(::getLocationOnScreen)
        val pane = preview as? ViewGroup
        val sources = icons.mapIndexed { index, icon ->
            icon.animate().cancel()
            val slot = index.coerceAtMost((pane?.childCount ?: 0) - 1)
            val target = if (slot >= 0) pane?.getChildAt(slot) else preview
            val point = previewPoints.getOrNull(slot) ?: IntArray(2).also { target?.getLocationOnScreen(it) }
            val glyph = (icon as ViewGroup).getChildAt(0)
            val cx = glyph.left + glyph.width / 2f
            val cy = glyph.top + glyph.height / 2f
            icon.pivotX = cx
            icon.pivotY = cy
            val dx = point[0] - origin[0] + (target?.width ?: 0) / 2f - scroll.left - icon.left - cx
            val dy = point[1] - origin[1] + (target?.height ?: 0) / 2f - scroll.top - icon.top + scroll.scrollY - cy
            val scale = ((target?.width ?: 0) / glyph.width.coerceAtLeast(1).toFloat()).coerceIn(.08f, 1f)
            val delay = (index % columns + index / columns).coerceAtMost(6) * 10L
            Flight(icon, delay, dx, dy, scale, 0f)
        }
        val starts = if (open) sources else sources.map { flight ->
            val item = flight.tile
            Flight(item, flight.delay, item.translationX, item.translationY, item.scaleX, item.alpha)
        }
        val fromScrim = scrim.alpha
        val fromTitle = titleView.alpha
        val endAlpha = if (open) 1f else 0f
        fun draw(time: Float) {
            val fade = (time / (if (open) 250f else 430f)).coerceIn(0f, 1f)
            val titleFade = (time / (if (open) 200f else 140f)).coerceIn(0f, 1f)
            scrim.alpha = fromScrim + (endAlpha - fromScrim) * MotionTokens.EaseOut.getInterpolation(fade)
            titleView.alpha = fromTitle + (endAlpha - fromTitle) * titleFade
            titleView.scaleX = .88f + titleView.alpha * .12f
            titleView.scaleY = titleView.scaleX
            starts.forEachIndexed { index, start ->
                val target = sources[index]
                val t = ((time - start.delay) / (durationMs - 60)).coerceIn(0f, 1f)
                val p = MotionTokens.Underdamped.getInterpolation(t)
                val tile = start.tile
                tile.translationX = start.dx + ((if (open) 0f else target.dx) - start.dx) * p
                tile.translationY = start.dy + ((if (open) 0f else target.dy) - start.dy) * p
                tile.scaleX = start.scale + ((if (open) 1f else target.scale) - start.scale) * p
                tile.scaleY = tile.scaleX
                val opacity = if (open) (t * 3f).coerceAtMost(1f) else (t * 1.75f).coerceAtMost(1f)
                tile.alpha = start.opacity + (endAlpha - start.opacity) * opacity
            }
        }
        draw(0f)
        motion = android.animation.ValueAnimator.ofFloat(0f, durationMs.toFloat()).apply {
            duration = durationMs
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { draw(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    motion = null
                    finished()
                }
            })
            start()
        }
    }
}
