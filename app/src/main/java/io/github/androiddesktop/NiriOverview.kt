package io.github.androiddesktop

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Point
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
    private val wallpaper: OverviewWallpaper?,
    private val onPick: (space: Int, windowId: Int?) -> Unit,
    private val moveMenu: (windowId: Int, wholeColumn: Boolean) -> KotlinDesignActionMenu.Item,
    private val onMove: (windowId: Int, space: Int, wholeColumn: Boolean) -> Unit,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {
    private var spaces = catalog.orderedIds()
    private val current get() = catalog.current
    private val focusSurface = ColorUtils.blendARGB(M3.SurfaceContainer, M3.Primary, 0.12f)
    private val grouped = windows.groupBy { workspaceOf(it.windowId) }
    private val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context)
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
        panel.addView(header(windows.isNotEmpty()), MATCH_PARENT, WRAP_CONTENT)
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

    private fun header(hasWindows: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(8), 0, 0, dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(R.string.shortcut_action_overview)
                with(M3) { titleStyle(20f) }
                ViewCompat.setAccessibilityHeading(this, true)
            })
            addView(TextView(context).apply {
                text = if (hasWindows) context.desktopText("点编号命名，长按拖动。窗口右上角可移动单窗或整列。") else context.desktopText("点编号命名，长按编号调整顺序")
                with(M3) { bodyStyle(12f) }
            })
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
                override fun onProvideShadowMetrics(size: Point, touch: Point) {
                    super.onProvideShadowMetrics(size, touch)
                    touch.set(hotspot.x.coerceIn(0, size.x), hotspot.y.coerceIn(0, size.y))
                }
            }
            !closing && view.startDragAndDrop(null, shadow, WindowDrag(window.windowId, space), 0)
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
                    image.setImageDrawable(external)
                }
            }
        }
    }

    private class WindowDrag(val windowId: Int, val from: Int)
    private class WorkspaceDrag(val from: Int)

    private var dropRow: View? = null
    private var dragY = 0
    private var workspaceDrag: WorkspaceDrag? = null
    private var scrollStep = 0
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (!scroll.canScrollVertically(scrollStep)) return
            scroll.scrollBy(0, scrollStep)
            highlight(rowAt(dragY))
            scroll.postOnAnimation(this)
        }
    }

    private fun rowAt(y: Int): View? {
        val position = y + scroll.scrollY - rows.top
        for (index in spaces.indices) {
            val row = rows.getChildAt(index)
            if (position >= row.top && position < row.bottom) {
                val drag = workspaceDrag
                if (drag != null && (drag.from == spaces[index] || !catalog.movable(spaces[index]))) return null
                return row
            }
        }
        return null
    }

    private fun highlight(row: View?) {
        if (row === dropRow) return
        dropRow?.isActivated = false
        dropRow = row
        row?.isActivated = true
    }

    private fun stopScrolling() {
        workspaceDrag = null
        scroll.removeCallbacks(edgeScroll)
        scrollStep = 0
        highlight(null)
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val drag = event.localState
        if (drag !is WindowDrag && drag !is WorkspaceDrag) return false
        if (closing) return false
        when (event.action) {
            DragEvent.ACTION_DRAG_LOCATION -> {
                workspaceDrag = drag as? WorkspaceDrag
                dragY = event.y.toInt()
                highlight(rowAt(dragY))
                val edge = dp(40)
                val step = when {
                    dragY < edge -> -dp(6)
                    dragY > scroll.height - edge -> dp(6)
                    else -> 0
                }
                if (step != scrollStep) {
                    scroll.removeCallbacks(edgeScroll)
                    scrollStep = step
                    if (step != 0) scroll.postOnAnimation(edgeScroll)
                }
            }
            DragEvent.ACTION_DROP -> {
                val row = rowAt(event.y.toInt())
                stopScrolling()
                val index = rows.indexOfChild(row ?: return false)
                val space = spaces[index]
                when (drag) {
                    is WindowDrag -> {
                        if (space == drag.from) return false
                        onMove(drag.windowId, space, false)
                    }
                    is WorkspaceDrag -> {
                        if (space == drag.from || !catalog.movable(space)) return false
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
