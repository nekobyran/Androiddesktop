package io.github.androiddesktop

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.DragStartHelper
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnDetach
import androidx.core.view.doOnLayout
import io.github.androiddesktop.Material3Tokens as M3
import java.util.concurrent.ForkJoinPool
import kotlin.math.roundToInt

/**
 * 交互参考 niri-wm/niri 的 docs/wiki/Overview.md，背景分层参考
 * ech678/Nyxuri 的 shell/plugins/wallpaper/OverviewWallpaper.qml。
 * 工作区顺序和首尾空位来自 workspacePlan，序号只用于显示。
 * 概览预览复用 NiriWindowMotion 的现有预览缓存，隐藏工作区也读取缓存或即时抓帧。
 */
internal class NiriOverview(
    context: Context,
    private val catalog: DesktopSpaces,
    windows: List<NiriWindowState>,
    workspaceOf: (Int) -> Int,
    private val frameOf: (Int) -> View?,
    private val desktop: View,
    private val dragStyle: NiriDragStyle,
    private val canPlace: (Int) -> Boolean,
    private val onDropWindow: (Int, OverviewDrop) -> Unit,
    private val wallpaper: OverviewWallpaper?,
    private val onPick: (space: Int, windowId: Int?) -> Unit,
    private val moveMenu: (windowId: Int, wholeColumn: Boolean) -> KotlinDesignActionMenu.Item,
    private val onMove: (windowId: Int, space: Int, wholeColumn: Boolean) -> Unit,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {
    private var spaces = catalog.orderedIds()
    private val current get() = catalog.current
    private val focusSurface = ColorUtils.blendARGB(M3.SurfaceContainer, M3.Primary, 0.12f)
    private var grouped = windows.groupBy { workspaceOf(it.windowId) }
    private val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context)
    private val instructions = TextView(context).apply {
        with(M3) { bodyStyle(12f) }
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val help = context.desktopText(if (windows.isEmpty()) "点编号命名，长按编号调整顺序"
        else "长按窗口拖放，上下合列，左右分列。拖入工作区间隙可新建工作区。")
    private val rows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val previewHeight get() = dp(
        (resources.configuration.screenHeightDp / if (spaces.size <= 2) 3 else 5).coerceIn(88, 224)
    )
    private var transition: android.animation.ValueAnimator? = null
    var progress = 0f
        private set
    val openTarget get() = !closing
    private var closing = false
    private data class Target(val slot: Int, val tile: Int)

    private inner class WorkspaceEntry(
        val index: Int,
        val number: Int,
        val space: Int,
    ) {
        val tiles = mutableListOf<WindowTile>()
        lateinit var row: LinearLayout
        var strip: HorizontalScrollView? = null
    }

    private val workspaces = mutableListOf<WorkspaceEntry>()
    private var selected = Target(0, -1)
    private var initialFocusPending = true
    private val handledKeys = mutableSetOf<Int>()

    init {
        elevation = dp(32).toFloat()
        if (wallpaper == null) setBackgroundColor(ColorUtils.setAlphaComponent(M3.SurfaceContainerLowest, 232))
        else addView(wallpaper, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        isFocusableInTouchMode = true
        setOnClickListener { dismiss() }
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.shortcut_action_overview))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            setPadding(safe.left + dp(12), safe.top + dp(8), safe.right + dp(12), safe.bottom + dp(8))
            insets
        }
        addView(panel, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        panel.addView(header(), MATCH_PARENT, WRAP_CONTENT)
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        scroll.setOnDragListener { _, event -> handleDrag(event) }
        scroll.addView(rows, MATCH_PARENT, WRAP_CONTENT)
        rows.setOnClickListener { dismiss() }
        rows.isFocusable = false
        rows.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        populate()
    }

    private fun populate() {
        spaces.forEachIndexed { index, space ->
            val members = grouped[space].orEmpty().sortedWith(
                compareBy<NiriWindowState> { it.columnSeq }.thenBy { it.rowIndex }
            )
            val entry = WorkspaceEntry(index, index + 1, space)
            val row = workspaceRow(entry, members)
            entry.row = row
            workspaces.add(entry)
            rows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            })
        }
        selected = initialSelection()
    }

    internal fun refreshDrop(windows: List<NiriWindowState>, windowId: Int) {
        grouped = windows.groupBy { catalog.space(it.windowId) }
        val id = catalog.space(windowId)
        refreshRows(id)
        val entry = workspaces.firstOrNull { it.space == id } ?: return
        selected = Target(entry.index, entry.tiles.indexOfFirst { it.window.windowId == windowId })
    }

    internal fun refreshRows(id: Int) {
        stopScrolling()
        spaces = catalog.orderedIds()
        rows.removeAllViews()
        workspaces.clear()
        populate()
        val index = spaces.indexOf(id)
        if (index >= 0) selected = Target(index, -1)
        initialFocusPending = true
        requestLayout()
    }

    private fun rename(id: Int) {
        editWorkspaceName(context, catalog, id) { refreshRows(id) }
    }

    private fun reorder(id: Int, index: Int) {
        if (index !in spaces.indices || id == spaces[index]) return
        if (catalog.reorder(id, index)) refreshRows(id)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ViewCompat.requestApplyInsets(this)
        applyProgress(progress)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        wallpaper?.layout(0, 0, width, height)
        if (!initialFocusPending) return
        initialFocusPending = false
        if (closing) return
        if (!focusSelection(selected, reveal = true)) requestFocus()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        panel.layoutParams.width = if (available > dp(1120)) dp(1120) else MATCH_PARENT
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        wallpaper?.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
    }

    private fun header() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = M3.surface(M3.SurfaceContainer, dp(24))
        setPaddingRelative(dp(16), dp(6), dp(6), dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(R.string.shortcut_action_overview)
                with(M3) { titleStyle(20f) }
                ViewCompat.setAccessibilityHeading(this, true)
            })
            instructions.text = help
            addView(instructions)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(DesktopCapsuleControls.capsuleButton(
            context, R.drawable.ic_close_24, context.desktopText("关闭工作区概览"),
            dp(MaterialSurfaceControls.TOUCH_TARGET_DP), widthRatio = 1f,
        ) { dismiss() }, WRAP_CONTENT, WRAP_CONTENT)
    }

    private fun workspaceRow(entry: WorkspaceEntry, members: List<NiriWindowState>): LinearLayout {
        val space = entry.space
        val number = entry.number
        val name = catalog.name(space)
        val active = space == current
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), dp(12), dp(12), dp(12))
            minimumHeight = dp(96)
            contentDescription = buildString {
                append(context.desktopText("工作区 %d").format(number))
                if (name.isNotEmpty()) append("，$name")
                if (active) append(context.desktopText("，当前工作区"))
                if (members.isEmpty()) append(context.desktopText("，空工作区"))
            }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_activated),
                    M3.surface(focusSurface, dp(24), M3.Primary, dp(3)))
                addState(intArrayOf(android.R.attr.state_focused),
                    M3.surface(focusSurface, dp(24), M3.Primary, dp(3)))
                val fill = if (active) ColorUtils.blendARGB(M3.SurfaceContainer, M3.Primary, 0.08f)
                    else M3.SurfaceContainer
                addState(intArrayOf(), M3.surface(fill, dp(24), if (active) M3.Primary else null, dp(2)))
            }
            foreground = M3.ripple(ColorUtils.setAlphaComponent(M3.Primary, 0), dp(24))
            isFocusable = true
            isFocusableInTouchMode = true
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) selected = Target(entry.index, -1)
            }
            setOnClickListener { if (!closing) onPick(space, null) }
            DesktopCapsuleControls.installPressFeedback(this)
            addView(TextView(context).apply {
                text = if (name.isEmpty()) number.toString() else "$number\n$name"
                with(M3) { titleStyle(if (name.isEmpty()) 18f else 14f) }
                maxWidth = dp(108)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                minimumWidth = dp(44)
                minimumHeight = dp(44)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = M3.surface(if (active) M3.Primary else M3.SurfaceContainerHighest, dp(16))
                setTextColor(if (active) M3.OnPrimary else M3.OnSurface)
                contentDescription = if (name.isEmpty()) context.desktopText("命名工作区 %d").format(number)
                    else context.desktopText("重命名工作区 %d，%s").format(number, name)
                setOnClickListener { if (!closing) rename(space) }
                setOnLongClickListener { view ->
                    !closing && catalog.movable(space) &&
                        view.startDragAndDrop(null, View.DragShadowBuilder(view), WorkspaceDrag(space), 0)
                }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
        val content = if (members.isEmpty()) {
            TextView(context).apply {
                text = context.desktopText(catalog.emptyLabel(space, spaces))
                with(M3) { bodyStyle(14f) }
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(8)
                val add = context.getDrawable(R.drawable.ic_add_24)?.mutate()
                add?.setTint(M3.OnSurfaceVariant)
                setCompoundDrawablesRelativeWithIntrinsicBounds(add, null, null, null)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        } else {
            windowStrip(entry, members)
        }
        row.addView(FrameLayout(context).apply {
            addView(content, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        return row
    }

    private fun windowStrip(entry: WorkspaceEntry, members: List<NiriWindowState>) = HorizontalScrollView(context).apply {
        entry.strip = this
        isHorizontalScrollBarEnabled = false
        val strip = LinearLayout(context)
        addView(strip, WRAP_CONTENT, WRAP_CONTENT)
        members.forEachIndexed { index, window ->
            val frame = frameOf(window.windowId)
            val ratio = if (frame != null && frame.width > 0 && frame.height > 0) {
                frame.width.toFloat() / frame.height
            } else window.bounds.run { width().toFloat() / height().coerceAtLeast(1) }
            val width = ((previewHeight * ratio).roundToInt() + dp(8))
                .coerceIn(dp(116), (desktop.width - dp(224)).coerceAtLeast(dp(116)))
            val tile = WindowTile(entry.index, entry.space, window, index)
            entry.tiles.add(tile)
            strip.addView(tile, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply {
                if (index > 0) marginStart = dp(10)
            })
        }
    }

    private inner class WindowTile(
        val slotIndex: Int,
        val space: Int,
        val window: NiriWindowState,
        val tileIndex: Int,
    ) :
        LinearLayout(this@NiriOverview.context) {
        private val drag = DragStartHelper(this) { view, helper ->
            val hotspot = Point().also(helper::getTouchPosition)
            val shadow = object : View.DragShadowBuilder(view) {
                override fun onDrawShadow(canvas: android.graphics.Canvas) {
                    val save = canvas.saveLayerAlpha(null, 191)
                    super.onDrawShadow(canvas)
                    canvas.restoreToCount(save)
                }

                override fun onProvideShadowMetrics(size: Point, touch: Point) {
                    super.onProvideShadowMetrics(size, touch)
                    touch.set(hotspot.x.coerceIn(0, size.x), hotspot.y.coerceIn(0, size.y))
                }
            }
            !closing && view.startDragAndDrop(null, shadow, WindowDrag(window.windowId, space, view), View.DRAG_FLAG_OPAQUE)
        }

        init {
            val focused = space == current && window.focused
            orientation = VERTICAL
            contentDescription = window.app.label
            isFocusable = true
            isFocusableInTouchMode = true
            isSelected = focused
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) selected = Target(slotIndex, tileIndex)
            }
            val radius = dp(MaterialSurfaceControls.CARD_CORNER_DP)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    M3.surface(focusSurface, radius, M3.Primary, dp(2)))
                addState(intArrayOf(), M3.surface(
                    M3.SurfaceContainerHigh, radius, if (focused) M3.Primary else M3.OutlineVariant,
                    if (focused) dp(2) else dp(1),
                ))
            }
            foreground = M3.ripple(ColorUtils.setAlphaComponent(M3.Primary, 0), radius)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(FrameLayout(context).apply {
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = M3.surface(M3.SurfaceContainerLowest, dp(8))
                    clipToOutline = true
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    doOnLayout { bindPreview(this, window) }
                }, MATCH_PARENT, MATCH_PARENT)
            }, MATCH_PARENT, previewHeight)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = window.app.label
                    with(M3) { bodyStyle(13f) }
                    setTextColor(if (focused) M3.Primary else M3.OnSurface)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPaddingRelative(dp(8), 0, dp(4), 0)
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(DesktopCapsuleControls.capsuleButton(
                    context, R.drawable.ic_drive_file_move_24, context.desktopText("移动到工作区，%s").format(window.app.label),
                    dp(36), widthRatio = 1f,
                ) { anchor ->
                    if (!closing) {
                        val single = moveMenu(window.windowId, false)
                        val actions = if (window.floating) single.children else
                            listOf(single, moveMenu(window.windowId, true))
                        KotlinDesignActionMenu.show(anchor, actions, Gravity.END)
                    }
                }, dp(36), dp(36))
            }, MATCH_PARENT, WRAP_CONTENT)
            setOnClickListener { if (!closing) onPick(space, window.windowId) }
            setOnLongClickListener(drag::onLongClick)
            DesktopCapsuleControls.installPressFeedback(this)
            val position = spaces.indexOf(space)
            fun moveAction(offset: Int, label: Int) {
                val destination = spaces.getOrNull(position + offset) ?: return
                ViewCompat.addAccessibilityAction(this, context.getString(label)) { _, _ ->
                    if (!closing) onMove(window.windowId, destination, false)
                    true
                }
            }
            moveAction(-1, R.string.shortcut_action_move_workspace_up)
            moveAction(1, R.string.shortcut_action_move_workspace_down)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                parent.requestDisallowInterceptTouchEvent(true)
            }
            return drag.onTouch(this, event) || super.onTouchEvent(event)
        }
    }

    private fun bindPreview(image: ImageView, window: NiriWindowState) {
        val app = window.app
        val size = dp(48)
        val inset = (minOf(image.width, image.height) - size).coerceAtLeast(0) / 2
        val builtin = SvgAppIconRenderer.drawableFor(app.packageName)
        val icon = builtin ?: DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        val source = frameOf(window.windowId)
        if (source == null) {
            image.setPadding(inset, inset, inset, inset)
            image.setImageDrawable(icon)
            loadExternalIcon(image, app, builtin)
        } else {
            // 缓存淘汰帧时由 WindowFrameStore 自动切回图标。
            val fallback = icon.toBitmap(size, size)
            image.doOnDetach { NiriWindowMotion.unbindPreview(image) }
            if (NiriWindowMotion.bindMinimizedPreview(source, image, fallback, inset, ImageView.ScaleType.FIT_CENTER)) return
            val pendingFallback = image.drawable
            NiriWindowMotion.captureHoverPreview(source, image, fallback, inset, ImageView.ScaleType.FIT_CENTER) {
                image.isAttachedToWindow && !closing && frameOf(window.windowId) === source
            }
            loadExternalIcon(image, app, builtin, pendingFallback)
            return
        }
    }

    private fun loadExternalIcon(
        image: ImageView,
        app: DesktopApp,
        builtin: Drawable?,
        expected: Drawable? = null,
    ) {
        if (builtin != null || app.packageName.isEmpty()) return
        val pendingIcon = expected ?: image.drawable
        val packages = context.packageManager
        ForkJoinPool.commonPool().execute {
            val external = try {
                packages.getApplicationIcon(app.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                // 独立运行环境的应用没有宿主包，保留桌面为它生成的图标。
                return@execute
            }
            image.post {
                if (image.isAttachedToWindow && !closing && image.drawable === pendingIcon) {
                    image.setImageDrawable(DesktopAppearance.icon(external))
                }
            }
        }
    }

    private class WindowDrag(val windowId: Int, val from: Int, val source: View)
    private class WorkspaceDrag(val from: Int)

    private var dropRow: View? = null
    private var dragX = 0f
    private var dragY = 0f
    private var moving: WindowDrag? = null
    private var reordering: WorkspaceDrag? = null
    private var placement: OverviewDrop? = null
    private var announced: OverviewDrop? = null
    private var nextHint: Rect? = null
    private val vertical = OverviewEdgeScroll(dragStyle.workspaceDelay, false, ::updateDrop)
    private val horizontal = OverviewEdgeScroll(dragStyle.delay, true, ::updateDrop)
    private val hint = GradientDrawable().apply {
        setColor(0x807fc8ff.toInt())
        cornerRadius = dp(12).toFloat()
    }
    private var hintVisible = false

    private fun boundsOf(child: View) = Rect(0, 0, child.width, child.height).apply {
        rows.offsetDescendantRectToMyCoords(child, this)
    }

    private fun showHint(rect: Rect?) {
        if (rect == null || !dragStyle.hint) {
            if (hintVisible) rows.overlay.remove(hint)
            hintVisible = false
            return
        }
        if (hint.bounds != rect) hint.bounds = rect
        if (!hintVisible) rows.overlay.add(hint)
        hintVisible = true
    }

    private fun highlight(row: View?) {
        if (row === dropRow) return
        dropRow?.isActivated = false
        dropRow = row
        row?.isActivated = true
    }

    private fun stopScrolling() {
        vertical.stop()
        horizontal.stop()
        moving = null
        reordering = null
        placement = null
        announced = null
        instructions.text = help
        highlight(null)
        showHint(null)
    }

    private fun gapTarget(y: Int): OverviewDrop? {
        val next = workspaces.firstOrNull { it.row.top > y }
        val previous = workspaces.lastOrNull { it.row.bottom <= y }
        val lower = previous?.row?.bottom ?: 0
        val upper = next?.row?.top ?: rows.height
        if (upper <= lower || y !in lower until upper) return null
        val center = (lower + upper) / 2
        val half = minOf(dp(4), (upper - lower) / 2)
        nextHint = Rect(dp(12), center - half, rows.width - dp(12), center + half)
        return when {
            next == null -> previous?.let { OverviewDrop(NEW_SPACE_BELOW, relativeTo = it.space) }
            previous == null -> OverviewDrop(NEW_SPACE_ABOVE, relativeTo = next.space)
            else -> OverviewDrop(NEW_SPACE_BELOW, relativeTo = previous.space)
        }
    }

    private fun tileTarget(entry: WorkspaceEntry, drag: WindowDrag, x: Int, y: Int): OverviewDrop? {
        val strip = entry.strip ?: return null
        val viewport = boundsOf(strip)
        if (!viewport.contains(x, y)) return null
        val source = grouped[drag.from]?.firstOrNull { it.windowId == drag.windowId } ?: return null
        if (!dragStyle.enabled || source.floating || source.maximizedToEdges || !canPlace(drag.windowId)) return null
        for (tile in entry.tiles) {
            val window = tile.window
            val bounds = boundsOf(tile)
            if (x < bounds.left - dp(5) || x >= bounds.right + dp(5) || y !in bounds.top until bounds.bottom) continue
            if (window.windowId == drag.windowId || window.floating || window.maximizedToEdges ||
                !canPlace(window.windowId)) return null
            // Each overview card represents one row (including inactive tabs).
            // Ask the same Rust hit test as the normal desktop which edge is closest.
            val row = intArrayOf(window.windowId, window.columnId, bounds.left, bounds.top,
                bounds.right, bounds.bottom, 1)
            val side = DesktopCoreNative.niriDropTarget(row, x.toFloat(), y.toFloat(), 0,
                rows.width, rows.height, 0, resources.displayMetrics.density)[1]
            val band = Rect(bounds)
            when (side) {
                0 -> band.right = band.left + band.width() / 3
                1 -> band.left = band.right - band.width() / 3
                2 -> band.bottom = band.top + band.height() / 3
                3 -> band.top = band.bottom - band.height() / 3
            }
            if (band.intersect(viewport)) nextHint = band
            return OverviewDrop(entry.space, window.windowId, side)
        }
        return null
    }

    private fun describeDrop(target: OverviewDrop?): String {
        if (target == null) return help
        val relative = target.relativeTo
        if (relative != null) {
            val label = if (target.space == NEW_SPACE_ABOVE) "在工作区 %d 上方新建工作区" else "在工作区 %d 下方新建工作区"
            return context.desktopText(label).format(spaces.indexOf(relative) + 1)
        }
        val number = spaces.indexOf(target.space) + 1
        val anchor = target.anchor ?: return context.desktopText("移到工作区 %d").format(number)
        val name = grouped[target.space].orEmpty().first { it.windowId == anchor }.app.label
        val label = when (target.position) {
            0 -> "工作区 %d · 在 %s 左侧新建列"
            1 -> "工作区 %d · 在 %s 右侧新建列"
            2 -> "工作区 %d · 插入 %s 上方"
            else -> "工作区 %d · 插入 %s 下方"
        }
        return context.desktopText(label).format(number, name)
    }

    private fun updateDrop() {
        val x = dragX.toInt() + scroll.scrollX - rows.left
        val y = dragY.toInt() + scroll.scrollY - rows.top
        val entry = workspaces.firstOrNull { y in it.row.top until it.row.bottom }
        val reorder = reordering
        val drag = moving
        placement = null
        nextHint = null
        when {
            reorder != null -> highlight(entry?.takeIf {
                it.space != reorder.from && catalog.movable(it.space)
            }?.row)
            drag != null && entry == null -> {
                highlight(null)
                placement = gapTarget(y)
            }
            drag != null && entry != null -> {
                val target = tileTarget(entry, drag, x, y)
                placement = target ?: OverviewDrop(entry.space).takeIf { entry.space != drag.from }
                highlight(entry.row.takeIf { placement != null && dragStyle.hint })
            }
        }
        showHint(nextHint)
        if (announced != placement) {
            announced = placement
            instructions.text = describeDrop(placement)
        }
        val strip = entry?.strip
        if (drag != null && strip != null) {
            val box = boundsOf(strip)
            val velocity = if (y in box.top until box.bottom) OverviewEdgeScroll.factor(
                (x - box.left).toFloat(), box.width(), dp(dragStyle.edge)
            ) * resources.displayMetrics.density * dragStyle.speed else 0f
            horizontal.update(strip, velocity)
        } else horizontal.stop()
        val direction = if (dragX >= 0 && dragX < scroll.width)
            OverviewEdgeScroll.factor(dragY, scroll.height, dp(dragStyle.workspaceEdge)) else 0f
        // niri advances one workspace per 1500 logical units, before overview zoom.
        val stride = (entry?.row?.height ?: workspaces.first().row.height) + dp(12)
        val zoom = (1f - progress * 0.5f).coerceAtLeast(0.01f)
        vertical.update(scroll, direction * stride * dragStyle.workspaceSpeed / (1500f * zoom))
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val drag = event.localState
        if (event.action == DragEvent.ACTION_DRAG_ENDED && drag is WindowDrag) drag.source.alpha = 1f
        if (closing || drag !is WindowDrag && drag !is WorkspaceDrag) return false
        when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> if (drag is WindowDrag) drag.source.alpha = 0f
            DragEvent.ACTION_DRAG_LOCATION, DragEvent.ACTION_DROP -> {
                moving = drag as? WindowDrag
                reordering = drag as? WorkspaceDrag
                dragX = event.x
                dragY = event.y
                updateDrop()
                if (event.action == DragEvent.ACTION_DROP) {
                    val target = placement
                    val row = dropRow
                    stopScrolling()
                    if (drag is WindowDrag) {
                        if (target == null || catalog.space(drag.windowId) != drag.from) return false
                        onDropWindow(drag.windowId, target)
                    } else if (drag is WorkspaceDrag) {
                        val space = spaces.getOrNull(rows.indexOfChild(row ?: return false)) ?: return false
                        post { if (isAttachedToWindow && !closing) reorder(drag.from, spaces.indexOf(space)) }
                    }
                }
            }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> stopScrolling()
        }
        return true
    }

    private fun initialSelection(): Target {
        if (workspaces.isEmpty()) return Target(0, -1)
        val currentSlot = workspaces.indexOfFirst { it.space == current }
        if (currentSlot >= 0) {
            val entry = workspaces[currentSlot]
            val focusedTile = entry.tiles.indexOfFirst { it.window.focused }
            return when {
                focusedTile >= 0 -> Target(currentSlot, focusedTile)
                entry.tiles.isNotEmpty() -> Target(currentSlot, 0)
                else -> Target(currentSlot, -1)
            }
        }
        val focusedSlot = workspaces.indexOfFirst { entry -> entry.tiles.any { it.window.focused } }
        if (focusedSlot >= 0) {
            val entry = workspaces[focusedSlot]
            return Target(focusedSlot, entry.tiles.indexOfFirst { it.window.focused }.coerceAtLeast(0))
        }
        return Target(0, if (workspaces.first().tiles.isEmpty()) -1 else 0)
    }

    private fun focusedWorkspaceTarget(): Target? {
        val focused = findFocus() ?: return null
        if (focused is WindowTile) return Target(focused.slotIndex, focused.tileIndex)
        val entry = workspaces.firstOrNull { it.row.hasFocus() } ?: return null
        return Target(entry.index, -1)
    }

    private fun navigationTarget(): Target = focusedWorkspaceTarget() ?: selected

    private fun focusSelection(target: Target, reveal: Boolean = true): Boolean {
        if (closing) return false
        val entry = workspaces.getOrNull(target.slot) ?: return false
        val view: View
        val actual: Target
        if (target.tile in entry.tiles.indices) {
            view = entry.tiles[target.tile]
            actual = target
        } else {
            view = entry.row
            actual = Target(target.slot, -1)
        }
        selected = actual
        if (!view.requestFocus()) return false
        if (reveal) reveal(entry, view)
        return true
    }

    private fun reveal(entry: WorkspaceEntry, view: View) {
        val maxY = (rows.height - scroll.height).coerceAtLeast(0)
        val y = (entry.row.top - (scroll.height - entry.row.height) / 2).coerceIn(0, maxY)
        scroll.scrollTo(0, y)
        if (view !is WindowTile) return
        val strip = entry.strip ?: return
        val maxX = (strip.getChildAt(0)?.width?.minus(strip.width) ?: 0).coerceAtLeast(0)
        val x = (view.left - (strip.width - view.width) / 2).coerceIn(0, maxX)
        strip.scrollTo(x, 0)
    }

    private fun navigateHorizontal(offset: Int): Boolean {
        val target = navigationTarget()
        val entry = workspaces.getOrNull(target.slot) ?: return true
        if (entry.tiles.isEmpty()) return true
        val tile = if (target.tile < 0) 0
        else (target.tile + offset).coerceIn(0, entry.tiles.lastIndex)
        if (tile != target.tile) focusSelection(Target(entry.index, tile))
        return true
    }

    private fun navigateVertical(offset: Int): Boolean {
        if (workspaces.isEmpty()) return true
        val target = navigationTarget()
        val next = (target.slot + offset).coerceIn(0, workspaces.lastIndex)
        if (next == target.slot) return true
        val entry = workspaces[next]
        val tile = if (entry.tiles.isEmpty()) -1 else target.tile.coerceAtLeast(0).coerceAtMost(entry.tiles.lastIndex)
        focusSelection(Target(next, tile))
        return true
    }

    private fun moveFocusedWindow(offset: Int, event: KeyEvent, page: Boolean = false): Boolean {
        val target = focusedWorkspaceTarget() ?: return false
        val entry = workspaces.getOrNull(target.slot) ?: return false
        val tile = entry.tiles.getOrNull(target.tile) ?: return true
        if (event.repeatCount > 0) return true
        val destination = if (page && event.isCtrlPressed) {
            if (offset < 0) NEW_SPACE_ABOVE else NEW_SPACE_BELOW
        } else workspaces.getOrNull(target.slot + offset)?.space ?: return true
        if (!closing) onMove(tile.window.windowId, destination, page && event.isShiftPressed)
        return true
    }

    private fun activateFocused(): Boolean {
        val target = focusedWorkspaceTarget() ?: return false
        val entry = workspaces.getOrNull(target.slot) ?: return false
        val windowId = entry.tiles.getOrNull(target.tile)?.window?.windowId
        if (!closing) onPick(entry.space, windowId)
        return true
    }

    private fun handleKeyDown(event: KeyEvent): Boolean {
        if (event.isAltPressed || event.isMetaPressed) return false
        val target = navigationTarget().slot
        if (event.keyCode == KeyEvent.KEYCODE_F2) {
            if (event.repeatCount == 0) rename(spaces[target])
            return true
        }
        if (event.isCtrlPressed && event.isShiftPressed &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            val delta = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
            if (event.repeatCount == 0) reorder(spaces[target], target + delta)
            return true
        }
        val move = event.isCtrlPressed || event.isShiftPressed
        return when (event.keyCode) {
            KeyEvent.KEYCODE_PAGE_UP -> if (move) moveFocusedWindow(-1, event, page = true) else navigateVertical(-1)
            KeyEvent.KEYCODE_PAGE_DOWN -> if (move) moveFocusedWindow(1, event, page = true) else navigateVertical(1)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (move) true else navigateHorizontal(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (move) true else navigateHorizontal(1)
            KeyEvent.KEYCODE_DPAD_UP -> if (move) moveFocusedWindow(-1, event) else navigateVertical(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (move) moveFocusedWindow(1, event) else navigateVertical(1)
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_DPAD_CENTER,
            -> {
                if (move || focusedWorkspaceTarget() == null) return false
                if (event.repeatCount == 0) activateFocused()
                true
            }
            else -> false
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismiss()
            return true
        }
        if (event.action == KeyEvent.ACTION_UP && handledKeys.remove(event.keyCode)) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (closing) return handledKeys.contains(event.keyCode) || super.dispatchKeyEvent(event)
            if (handleKeyDown(event)) {
                handledKeys.add(event.keyCode)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!closing && event.actionMasked == MotionEvent.ACTION_SCROLL) {
            val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (vertical != 0f) {
                val target = navigationTarget()
                val destination = workspaces.getOrNull(target.slot + if (vertical > 0f) -1 else 1)
                if (destination != null) onPick(destination.space, null)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    fun dismiss() {
        if (!closing) settle(false)
    }

    private fun stopTransition() {
        val running = transition
        transition = null
        running?.cancel()
    }

    fun beginGesture(): Float {
        stopTransition()
        closing = false
        stopScrolling()
        return progress
    }

    // niri layout/mod.rs computes zoom from continuous overview progress, including overscroll.
    fun applyProgress(value: Float) {
        progress = value
        alpha = value.coerceIn(0f, 1f)
        val zoom = (1f - value * 0.5f).coerceAtLeast(0.0001f)
        desktop.scaleX = zoom
        desktop.scaleY = zoom
        scaleX = zoom / 0.5f
        scaleY = scaleX
        wallpaper?.let {
            it.scaleX = 1f / scaleX
            it.scaleY = 1f / scaleY
        }
    }

    fun settle(open: Boolean, velocity: Float = 0f) {
        stopTransition()
        closing = !open
        handledKeys.clear()
        stopScrolling()
        val target = if (open) 1f else 0f
        val delta = target - progress
        if (kotlin.math.abs(delta) < 0.0001f || AppMotion.reducedMotion(context)) {
            applyProgress(target)
            if (!open) onDismiss()
            return
        }
        val spring = NiriDesktopSpring(800.0, (velocity / delta).toDouble())
        val motion = android.animation.ValueAnimator.ofFloat(progress, target)
        transition = motion
        motion.duration = spring.durationMs
        motion.interpolator = spring
        motion.addUpdateListener { applyProgress(it.animatedValue as Float) }
        motion.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (transition !== animation) return
                transition = null
                if (!open) onDismiss()
            }
        })
        motion.start()
    }

    override fun onDetachedFromWindow() {
        stopTransition()
        desktop.scaleX = 1f
        desktop.scaleY = 1f
        handledKeys.clear()
        stopScrolling()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = MaterialSurfaceControls.dp(context, value)
}
