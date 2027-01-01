package io.github.androiddesktop

import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class StageCanvas(private val host: StageActivity) : FrameLayout(host) {
    val workHeight get() = maxOf(1, height - host.dp(62))
    private val handles = mutableListOf<View>()
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var touched: StagePane? = null
    private val slop = ViewConfiguration.get(host).scaledTouchSlop
    private var scrolling = false
    private var railDrag = emptyList<StagePane>()
    private val dragRect = Rect()

    init { isClickable = true }

    fun prepareCamera() {
        val first = host.panes.firstOrNull() ?: return
        host.board.startCamera(first.app.instanceKey, first.bounds, width, workHeight)
    }

    private fun begin(event: MotionEvent) {
        downX = event.x
        downY = event.y
        lastX = downX
        lastY = downY
        lastSpan = 0f
        scrolling = false
        touched = host.panes.lastOrNull { it.isShown && it.bounds.contains(downX.toInt(), downY.toInt()) }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) begin(event)
        if (host.maximized != null || host.dividerDrag) return false
        val mode = host.board.mode
        if (event.pointerCount > 1 && mode == StageMode.Infinite) {
            prepareCamera()
            lastSpan = 0f
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val dx = abs(event.x - downX)
        val dy = abs(event.y - downY)
        return when (mode) {
            StageMode.Stage -> touched?.let { !host.board.sameGroup(it.app.instanceKey,
                host.focused?.app?.instanceKey.orEmpty()) } == true && maxOf(dx, dy) > slop
            StageMode.Ribbon -> dx > slop && dx > dy * 1.4f
            StageMode.Panorama -> maxOf(dx, dy) > slop && touched != host.focused
            StageMode.Infinite -> (host.board.overview || touched == null) && maxOf(dx, dy) > slop
            else -> false
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val mode = host.board.mode
        val board = host.board
        if (host.maximized != null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_POINTER_UP -> {
                lastSpan = 0f
                val i = if (event.actionIndex == 0) 1 else 0
                lastX = event.getX(i)
                lastY = event.getY(i)
            }
            MotionEvent.ACTION_MOVE -> {
                val multi = event.pointerCount >= 2 && mode == StageMode.Infinite
                val x = if (multi) (event.x + event.getX(1)) / 2 else event.x
                val y = if (multi) (event.y + event.getY(1)) / 2 else event.y
                val dx = x - lastX
                val dy = y - lastY
                if (!scrolling && !multi && maxOf(abs(x - downX), abs(y - downY)) <= slop) return true
                if (!scrolling && mode == StageMode.Stage) {
                    val horizontal = workHeight > width && width / host.density < 600
                    val cross = if (horizontal) abs(y - downY) else abs(x - downX)
                    val along = if (horizontal) abs(x - downX) else abs(y - downY)
                    val source = touched
                    if (cross > along && source != null && !board.sameGroup(source.app.instanceKey,
                            host.focused?.app?.instanceKey.orEmpty())) {
                        railDrag = host.panes.filter { board.sameGroup(source.app.instanceKey, it.app.instanceKey) }
                        railDrag.forEach { it.translationZ = host.dp(44).toFloat() }
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                scrolling = true
                if (railDrag.isNotEmpty()) {
                    for (pane in railDrag) {
                        dragRect.set(pane.bounds)
                        dragRect.offset((x - downX).roundToInt(), (y - downY).roundToInt())
                        pane.motion.place(dragRect, 0f, 0f, animate = false, interactive = true)
                    }
                    return true
                }
                when (mode) {
                    StageMode.Infinite -> {
                        prepareCamera()
                        val span = if (multi) hypot(event.x - event.getX(1), event.y - event.getY(1)) else 0f
                        val factor = if (lastSpan > 0 && span > 0) span / lastSpan else 1f
                        if (!multi || lastSpan > 0f) board.panZoom(dx, dy, factor, x, y, width, workHeight)
                        lastSpan = span
                    }
                    StageMode.Ribbon -> {
                        if (board.scroll < 0) {
                            val start = host.panes.firstOrNull()?.bounds?.left ?: 0
                            board.scroll = maxOf(0, host.dp(16) - start)
                        }
                        val last = host.panes.lastOrNull()?.bounds?.right ?: width
                        val cap = maxOf(0, board.scroll + last - width + maxOf(host.dp(16), (width * .042f).toInt()))
                        board.scroll = (board.scroll - dx.roundToInt()).coerceIn(0, cap)
                    }
                    StageMode.Stage -> {
                        val horizontal = workHeight > width && width / host.density < 600
                        val move = if (horizontal) dx else dy
                        val last = host.panes.lastOrNull { it != host.focused }?.bounds
                        val end = if (horizontal) (last?.right ?: 0) - width else (last?.bottom ?: 0) - workHeight
                        board.scroll = (board.scroll - move.roundToInt()).coerceIn(0, maxOf(0, board.scroll + end + host.dp(96)))
                    }
                    else -> Unit
                }
                lastX = x
                lastY = y
                if (mode != StageMode.Panorama) host.arrange(false, interactive = true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val hit = touched
                val dragged = railDrag
                railDrag = emptyList()
                dragged.forEach { it.translationZ = 0f }
                if (event.actionMasked == MotionEvent.ACTION_UP && dragged.isNotEmpty() && hit != null) {
                    val target = host.panes.firstOrNull {
                        it.isShown && it !in dragged && it.bounds.contains(event.x.toInt(), event.y.toInt())
                    }
                    val main = host.focused
                    if (target != null && main != null && !board.sameGroup(target.app.instanceKey, main.app.instanceKey)) {
                        host.panes.removeAll(dragged.toSet())
                        val destination = host.panes.indexOfFirst { board.sameGroup(target.app.instanceKey, it.app.instanceKey) }
                        host.panes.addAll(destination, dragged)
                        host.choose(host.panes.indexOf(main), center = false)
                        return true
                    }
                }
                if (event.actionMasked == MotionEvent.ACTION_UP && scrolling && hit != null && hit != host.focused) {
                    if (mode == StageMode.Stage && host.panes.any {
                            host.board.sameGroup(it.app.instanceKey, host.focused?.app?.instanceKey.orEmpty()) &&
                                it.bounds.contains(event.x.toInt(), event.y.toInt())
                        }) {
                        host.attachToPrimary(hit)
                        return true
                    }
                    if (mode == StageMode.Panorama) {
                        host.choose(host.panes.indexOf(hit))
                        return true
                    }
                }
                if (scrolling) {
                    host.arrange(animate = dragged.isNotEmpty())
                    host.save()
                }
                scrolling = false
                touched = null
            }
        }
        return true
    }

    fun updateDividers(frames: List<Rect>) {
        handles.forEach(::removeView)
        handles.clear()
        if (host.maximized != null) return
        if (host.board.mode == StageMode.Stage) {
            val primary = host.focused?.app?.instanceKey ?: return
            val members = host.panes.indices.filter { host.board.sameGroup(primary, host.panes[it].app.instanceKey) }
            if (host.board.isFreeGroup(primary)) return
            for (slot in 0 until members.lastIndex) {
                val first = frames[members[slot]]
                val second = frames[members[slot + 1]]
                if (first.isEmpty || second.isEmpty) continue
                val vertical = first.left != second.left
                divider(members[slot], vertical,
                    if (vertical) (first.right + second.left) / 2 else first.centerX(),
                    if (vertical) first.centerY() else (first.bottom + second.top) / 2)
            }
            return
        }
        if (host.board.mode !in listOf(StageMode.Tiles, StageMode.Ribbon)) return
        for (i in frames.indices) for (j in i + 1 until frames.size) {
            val a = frames[i]
            val b = frames[j]
            val top = maxOf(a.top, b.top)
            val bottom = minOf(a.bottom, b.bottom)
            val left = maxOf(a.left, b.left)
            val right = minOf(a.right, b.right)
            if (abs(a.right - b.left) <= host.dp(6) && bottom - top > host.dp(22)) {
                divider(i, true, (a.right + b.left) / 2, (top + bottom) / 2)
            }
            if (abs(a.bottom - b.top) <= host.dp(6) && right - left > host.dp(22)) {
                divider(i, false, (left + right) / 2, (a.bottom + b.top) / 2)
            }
        }
    }

    private fun divider(index: Int, vertical: Boolean, x: Int, y: Int) {
        val grip = FrameLayout(context)
        grip.contentDescription = if (vertical) "调整分屏宽度" else "调整分屏高度"
        val short = host.dp(22)
        val long = host.dp(42)
        val w = if (vertical) short else long
        val h = if (vertical) long else short
        val line = View(context).apply { background = Material3Tokens.surface(Material3Tokens.Primary, host.dp(3)) }
        grip.addView(line, LayoutParams(if (vertical) host.dp(5) else host.dp(32),
            if (vertical) host.dp(32) else host.dp(5), Gravity.CENTER))
        handles.add(grip)
        addView(grip, LayoutParams(w, h).apply { leftMargin = x - w / 2; topMargin = y - h / 2 })
        var down = 0f
        val board = host.board
        val preset = board.effectiveTemplate(minOf(host.panes.size, 4), workHeight > width)
        // Identity comes from the pane preceding the divider, even after it crosses the midpoint.
        val key = if (vertical) when (preset) {
            6, 8 -> if (index == 1) 3 else 0
            9 -> if (index == 2) 3 else 0
            else -> 0
        } else when (preset) {
            10 -> if (index == 2) 4 else 2
            11 -> if (index == 1) 4 else 1
            7 -> if (index == 1) 2 else 1
            2 -> 2
            else -> 1
        }
        val start = if (vertical) x else y
        val extent = if (vertical) width else workHeight
        val first = host.panes[index]
        val original = first.bounds.width()
        val savedFraction = board.splits[key]
        val margin = if (vertical) minOf(host.dp(6).toFloat(), maxOf(0, extent - 2) / 2f) else 0f
        val gap = minOf(host.dp(4).toFloat(), maxOf(0f, extent - 2 * margin - 2))
        val thirds = if (vertical) preset == 6 || preset == 8 || preset == 9 else preset == 10 || preset == 11
        val second = key == 3 || key == 4
        val usable = maxOf(1f, extent - 2 * margin - gap * if (thirds) 2 else 1)
        val offset = margin + gap * if (second) 1.5f else .5f
        val anchor = (start - offset) / usable
        val cross = if (vertical) {
            host.panes.take(board.mode.limit).maxOfOrNull { pane ->
                if (pane.visibility != View.VISIBLE) return@maxOfOrNull 0
                val bounds = pane.bounds
                if (abs(bounds.right - x) <= gap || abs(bounds.left - x) <= gap) bounds.height() else 0
            } ?: 0
        } else if (preset in listOf(1, 4, 5, 8, 9)) width - host.dp(6) * 2 else first.bounds.width()
        val limit = (cross / usable / 3f).coerceIn(.28f, .38f)
        val lower = minOf(limit, anchor)
        val upper = maxOf(1f - limit, anchor)
        val id = first.app.instanceKey
        val oldWidth = board.ribbonWidth(id)
        val members = if (board.mode == StageMode.Stage)
            host.panes.filter { board.sameGroup(id, it.app.instanceKey) } else emptyList()
        val ids = members.map { it.app.instanceKey }
        val before = board.groupWeights(ids)
        val weights = before.copyOf()
        val slot = members.indexOf(first)
        val span = members.sumOf { if (vertical) it.bounds.width() else it.bounds.height() }.coerceAtLeast(1)
        var pending = false
        val preview = Runnable {
            pending = false
            host.arrange(false, interactive = true)
        }
        grip.setOnTouchListener { _, event ->
            val raw = if (vertical) event.rawX else event.rawY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    host.dividerDrag = true
                    down = raw
                }
                MotionEvent.ACTION_MOVE -> {
                    var delta = raw - down
                    if (board.mode == StageMode.Ribbon) {
                        board.resizeRibbon(first.app.instanceKey, (original + delta) / width)
                    } else if (board.mode == StageMode.Stage) {
                        val pair = before[slot] + before[slot + 1]
                        val minimum = pair * .2f
                        val left = (before[slot] + delta / span).coerceIn(minimum, pair - minimum)
                        weights[slot] = left
                        weights[slot + 1] = pair - left
                        board.setGroupWeights(ids, weights)
                        delta = (left - before[slot]) * span
                    } else {
                        val fraction = (start + delta - offset) / usable
                        board.splits[key] = when {
                            !thirds -> {
                                val bounded = fraction.coerceIn(.28f, .72f)
                                val edge = bounded.coerceIn(lower, upper)
                                edge + (bounded - edge) * .4f
                            }
                            second -> {
                                val firstKey = if (vertical) 0 else if (preset == 10) 2 else 1
                                val firstShare = board.splits[firstKey].takeIf { it.isFinite() } ?: (1f / 3)
                                fraction.coerceIn((firstShare + .18f).coerceIn(.36f, .82f), .82f)
                            }
                            else -> fraction.coerceIn(.18f, .56f)
                        }
                        delta = offset + usable * board.splits[key] - start
                    }
                    if (vertical) grip.translationX = delta else grip.translationY = delta
                    if (!pending) {
                        pending = true
                        postOnAnimation(preview)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(preview)
                    pending = false
                    val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                    val tiled = board.mode == StageMode.Tiles
                    if (cancelled && tiled && board.splits[key].isFinite() && !AppMotion.reducedMotion(context)) {
                        val origin = anchor
                        val destination = if (savedFraction.isFinite()) savedFraction else origin
                        grip.isEnabled = false
                        android.animation.ValueAnimator.ofFloat(board.splits[key], destination).apply {
                            duration = 160
                            interpolator = android.view.animation.DecelerateInterpolator()
                            addUpdateListener {
                                val fraction = it.animatedValue as Float
                                board.splits[key] = fraction
                                val delta = offset + fraction * usable - start
                                if (vertical) grip.translationX = delta else grip.translationY = delta
                                host.arrange(false, interactive = true)
                            }
                            addListener(object : android.animation.AnimatorListenerAdapter() {
                                override fun onAnimationEnd(animation: android.animation.Animator) {
                                    board.splits[key] = savedFraction
                                    host.dividerDrag = false
                                    host.arrange(false)
                                }
                            })
                            start()
                        }
                    } else {
                        if (cancelled) when (board.mode) {
                            StageMode.Tiles -> board.splits[key] = savedFraction
                            StageMode.Ribbon -> board.restoreRibbonWidth(id, oldWidth)
                            StageMode.Stage -> board.setGroupWeights(ids, before)
                            else -> Unit
                        }
                        host.dividerDrag = false
                        post {
                            host.arrange(false)
                            host.save()
                        }
                    }
                }
            }
            true
        }
    }
}
