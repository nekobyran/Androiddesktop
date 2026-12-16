package io.github.androiddesktop

import android.animation.TimeInterpolator
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.ln
import kotlin.math.ceil

/** Android view membership for the ordered workspace IDs returned by the Rust core. */
internal class DesktopSpaces {
    var scratchpadId: Int? = null
    var gesture = 0
    var originX = 0f
    var originY = 0f
    var atCorner = false
    var lastScroll = -150L
    var current = 0
    var previous = -1
    val assigned = mutableMapOf<Int, Int>()
    val focus = mutableMapOf<Int, Int>()
    val tabs = mutableMapOf<Pair<Int, Int>, Int>()
    val hidden = mutableSetOf<Int>()
    val indicators = mutableListOf<View>()
    var overview: NiriOverview? = null

    fun space(id: Int) = assigned[id] ?: current

    fun plan(action: Int = current): IntArray =
        DesktopCoreNative.workspacePlan(current, previous, assigned.values.toIntArray(), action)

    fun remove(id: Int) {
        if (scratchpadId == id) scratchpadId = null
        assigned.remove(id)
        hidden.remove(id)
        focus.values.removeAll { it == id }
    }
}

private val MainActivity.DesktopHost.spaces get() = windowManagementState.spaces

internal fun MainActivity.DesktopHost.syncSpaces(state: NiriWorkspaceState) {
    val active = spaces.current
    val groups = state.windows.filterNot { it.floating || it.windowId in closingWindowIds }
        .groupBy { spaces.space(it.windowId) to it.columnId }
    spaces.tabs.keys.retainAll(groups.keys)
    val hide = mutableSetOf<Int>()
    if (customization.displayMode == DesktopDisplayMode.Desktop) {
        state.windows.filter { spaces.space(it.windowId) != active }.forEach { hide.add(it.windowId) }
        for ((key, selected) in spaces.tabs) {
            if (key.first != active) continue
            val rows = groups.getValue(key).filterNot { it.windowId in minimizedWindowIds }
            val tab = rows.firstOrNull { it.windowId == selected } ?: rows.firstOrNull() ?: continue
            spaces.tabs[key] = tab.windowId
            rows.filterNot { it == tab }.forEach { hide.add(it.windowId) }
        }
    }
    for (id in spaces.hidden - hide) {
        if (id !in minimizedWindowIds && id !in closingWindowIds) columnViews[id]?.visibility = View.VISIBLE
    }
    for (id in hide) {
        if (id !in minimizedWindowIds && id !in closingWindowIds) columnViews[id]?.visibility = View.INVISIBLE
    }
    spaces.hidden.clear()
    spaces.hidden.addAll(hide)
}

internal fun MainActivity.DesktopHost.showTabIndicators(state: NiriWorkspaceState) {
    spaces.indicators.forEach { windowLayer.removeView(it) }
    spaces.indicators.clear()
    if (customization.displayMode != DesktopDisplayMode.Desktop) return
    for ((key, selected) in spaces.tabs) {
        if (key.first != spaces.current) continue
        val rows = state.windows.filter {
            !it.floating && it.columnId == key.second && spaces.space(it.windowId) == key.first &&
                it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds
        }.sortedBy { it.rowIndex }
        val current = rows.firstOrNull { it.windowId == selected } ?: continue
        if (rows.size < 2 || (columnViews[selected] as? BorderlessDesktopWindow)?.fullscreen == true) continue
        val bar = LinearLayout(hostActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            elevation = dp(32).toFloat()
            rows.forEach { row ->
                val chosen = row == current
                addView(TextView(context).apply {
                    contentDescription = row.app.label
                    background = Material3Tokens.ripple(
                        if (chosen) Material3Tokens.Primary else Material3Tokens.OutlineVariant, dp(6)
                    )
                    isSelected = chosen
                    setOnClickListener { focusColumn(row.windowId) }
                }, LinearLayout.LayoutParams(0, dp(10), 1f).apply { marginEnd = dp(3) })
            }
        }
        spaces.indicators.add(bar)
        windowLayer.addView(bar, FrameLayout.LayoutParams(current.bounds.width(), dp(10)).apply {
            leftMargin = current.bounds.left
            topMargin = current.bounds.top - dp(14)
        })
    }
}

internal fun MainActivity.DesktopHost.selectWindowSpace(id: Int) {
    if (customization.displayMode != DesktopDisplayMode.Desktop) return
    val space = spaces.space(id)
    val row = niriManager.snapshot().windows.firstOrNull { it.windowId == id } ?: return
    if (!row.floating) spaces.tabs.replace(space to row.columnId, id)
    if (space != spaces.current) switchSpace(space, focusId = id)
    else if (id in spaces.hidden) applyWorkspaceState(niriManager.snapshot())
}

internal fun MainActivity.DesktopHost.stepTab(id: Int, delta: Int): Boolean {
    val state = niriManager.snapshot()
    val row = state.windows.firstOrNull { it.windowId == id } ?: return false
    if (row.floating || (spaces.current to row.columnId) !in spaces.tabs) return false
    val rows = state.windows.filter {
        !it.floating && spaces.space(it.windowId) == spaces.current && it.columnId == row.columnId &&
            it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds
    }.sortedBy { it.rowIndex }
    val next = rows.getOrNull(rows.indexOf(row) + delta) ?: return false
    focusColumn(next.windowId)
    return true
}

// niri 87b8944, niri-config/src/animations.rs and src/animation/spring.rs.
// Unit mass, critical damping. Time is in seconds until the Android animator boundary.
internal class NiriDesktopSpring(stiffness: Double) : TimeInterpolator {
    private val decay = sqrt(stiffness)
    private val seconds = -ln(0.0001) / decay
    val durationMs = ceil(seconds * 1000).toLong()

    override fun getInterpolation(input: Float): Float {
        if (input >= 1f) return 1f
        val t = input * seconds * decay
        return (1.0 - (1.0 + t) * exp(-t)).toFloat()
    }
}

private val workspaceSpring = NiriDesktopSpring(1000.0)

private fun MainActivity.DesktopHost.switchSpace(action: Int, moving: Int? = null, focusId: Int? = null, wholeColumn: Boolean = false) {
    val plan = spaces.plan(action)
    val old = spaces.current
    val next = plan[0]
    if (next == old && moving == null) return
    val snapshot = niriManager.snapshot()
    val focused = snapshot.focusedWindowId
    if (focused >= 0 && focused != moving) spaces.focus[old] = focused
    if (moving != null) {
        val source = spaces.space(moving)
        val column = snapshot.windows.firstOrNull { it.windowId == moving && !it.floating }?.columnId
        if (wholeColumn && column != null) {
            snapshot.windows.filter { !it.floating && it.columnId == column && spaces.space(it.windowId) == source }
                .forEach { spaces.assigned[it.windowId] = next }
            spaces.tabs.remove(source to column)?.let { spaces.tabs[next to column] = it }
        } else {
            spaces.assigned[moving] = next
        }
    }
    spaces.current = next
    spaces.previous = plan[1]
    val target = focusId ?: moving ?: spaces.focus[next]
    syncSpaces(snapshot)
    val visible = snapshot.windows.map { it.windowId }.filter {
        it !in minimizedWindowIds && it !in closingWindowIds && columnViews[it]?.visibility == View.VISIBLE
    }
    val layout = niriManager.layout(visible.toIntArray(), windowLayer.width, windowLayer.height)
    applyWorkspaceState(if (target != null && target in visible) niriManager.focusWindow(target) else layout)
    windowLayer.animate().cancel()
    windowLayer.translationY = 0f
    if (old != next && !AppMotion.reducedMotion(hostActivity)) {
        windowLayer.translationY = windowLayer.height * if (next > old) 1f else -1f
        windowLayer.animate().translationY(0f).setDuration(workspaceSpring.durationMs).setInterpolator(workspaceSpring).start()
    }
    refreshDockApps()
}

internal fun MainActivity.DesktopHost.runWorkspaceAction(action: DesktopShortcutAction, id: Int?): Boolean {
    if (customization.displayMode != DesktopDisplayMode.Desktop || !isWindowLayerInitialized) return false
    when (action) {
        DesktopShortcutAction.WorkspaceUp -> switchSpace(-1)
        DesktopShortcutAction.WorkspaceDown -> switchSpace(-2)
        DesktopShortcutAction.WorkspacePrevious -> switchSpace(-3)
        DesktopShortcutAction.MoveWorkspaceUp -> switchSpace(-1, id ?: return false, wholeColumn = true)
        DesktopShortcutAction.MoveWorkspaceDown -> switchSpace(-2, id ?: return false, wholeColumn = true)
        DesktopShortcutAction.ToggleTabs -> {
            val state = niriManager.snapshot()
            val row = state.windows.firstOrNull { it.windowId == id && !it.floating } ?: return false
            val key = spaces.current to row.columnId
            if (spaces.tabs.remove(key) == null) spaces.tabs[key] = row.windowId
            applyWorkspaceState(state)
        }
        DesktopShortcutAction.Overview -> toggleSpaceOverview()
        else -> return false
    }
    return true
}

private fun MainActivity.DesktopHost.toggleSpaceOverview() {
    spaces.overview?.let { it.dismiss(); return }
    val overview = NiriOverview(
        hostActivity, spaces.plan().drop(2), spaces.current,
        niriManager.snapshot().windows.filterNot { it.windowId in closingWindowIds },
        spaces::space, columnViews::get,
        onPick = { space, id ->
            spaces.overview?.dismiss()
            switchSpace(space, focusId = id)
            if (id != null) focusColumn(id)
        },
        onMove = { id, space ->
            spaces.overview?.dismiss()
            if (id in columnViews) switchSpace(space, moving = id)
        },
        onDismiss = {
            spaces.overview?.let { rootLayer.removeView(it) }
            spaces.overview = null
        },
    )
    spaces.overview = overview
    rootLayer.addView(overview, FrameLayout.LayoutParams(-1, -1))
    overview.bringToFront()
}

internal fun MainActivity.DesktopHost.workspaceScroll(event: MotionEvent): Boolean {
    if (event.actionMasked != MotionEvent.ACTION_SCROLL) return false
    val modifier = (event.metaState and android.view.KeyEvent.META_META_ON) != 0 ||
        ((event.metaState and android.view.KeyEvent.META_ALT_ON) != 0 && shortcutStore.niriBindings)
    if (!modifier ||
        !isNiriManagerInitialized || customization.displayMode != DesktopDisplayMode.Desktop ||
        hasDismissibleDesktopOverlay()) return false
    val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
    val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
    if (vertical == 0f && horizontal == 0f) return false
    val columns = horizontal != 0f || (event.metaState and android.view.KeyEvent.META_SHIFT_ON) != 0
    val backward = if (horizontal != 0f) horizontal < 0f else vertical > 0f
    val move = (event.metaState and android.view.KeyEvent.META_CTRL_ON) != 0
    if (!columns) {
        if (event.eventTime - spaces.lastScroll < 150L) return true
        spaces.lastScroll = event.eventTime
    }
    val action = when {
        columns && move -> if (backward) DesktopShortcutAction.MovePrevious else DesktopShortcutAction.MoveNext
        columns -> if (backward) DesktopShortcutAction.FocusPrevious else DesktopShortcutAction.FocusNext
        move -> if (backward) DesktopShortcutAction.MoveWorkspaceUp else DesktopShortcutAction.MoveWorkspaceDown
        backward -> DesktopShortcutAction.WorkspaceUp
        else -> DesktopShortcutAction.WorkspaceDown
    }
    return executeDesktopAction(action)
}

internal fun MainActivity.DesktopHost.trackOverviewCorner(event: MotionEvent) {
    if (!isNiriManagerInitialized || !customization.overviewHotCorner ||
        customization.displayMode != DesktopDisplayMode.Desktop) return
    if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
        spaces.atCorner = false
        return
    }
    if (event.actionMasked != MotionEvent.ACTION_HOVER_MOVE) return
    val inside = event.x < dp(4) && event.y < dp(4)
    if (inside && !spaces.atCorner && !hasDismissibleDesktopOverlay()) toggleSpaceOverview()
    spaces.atCorner = inside
}

internal fun MainActivity.DesktopHost.handleWorkspaceGesture(
    event: MotionEvent,
    cancelChild: (MotionEvent) -> Unit,
): Boolean {
    if (event.actionMasked == MotionEvent.ACTION_DOWN) spaces.gesture = 0
    if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount in 3..4 &&
        isNiriManagerInitialized && customization.workspaceGestures &&
        customization.displayMode == DesktopDisplayMode.Desktop &&
        (!hasDismissibleDesktopOverlay() || spaces.overview != null)
    ) {
        if (spaces.gesture == 0) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            cancelChild(cancel)
            cancel.recycle()
        }
        spaces.gesture = event.pointerCount
        spaces.originX = event.x
        spaces.originY = event.y
    }
    if (spaces.gesture == 0) return false
    when (event.actionMasked) {
        MotionEvent.ACTION_POINTER_UP -> if (spaces.gesture == event.pointerCount) {
            val x = event.x - spaces.originX
            val y = event.y - spaces.originY
            val horizontal = kotlin.math.abs(x) > kotlin.math.abs(y)
            if (maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) >= dp(48)) {
                when {
                    spaces.gesture == 4 && !horizontal && y < 0 && spaces.overview == null -> toggleSpaceOverview()
                    spaces.gesture == 4 && !horizontal && y > 0 -> spaces.overview?.dismiss()
                    spaces.overview != null || spaces.gesture != 3 -> Unit
                    horizontal -> executeDesktopAction(if (x < 0) DesktopShortcutAction.FocusNext else DesktopShortcutAction.FocusPrevious)
                    else -> switchSpace(if (y < 0) -2 else -1)
                }
            }
            spaces.gesture = -1
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> spaces.gesture = 0
    }
    return true
}

internal fun MainActivity.DesktopHost.runNumberedWorkspace(action: DesktopShortcutAction, id: Int?): Boolean {
    if (customization.displayMode != DesktopDisplayMode.Desktop || !isWindowLayerInitialized) return false
    val moving = action in DesktopShortcutAction.SendColumn1..DesktopShortcutAction.SendColumn9
    val first = if (moving) DesktopShortcutAction.SendColumn1 else DesktopShortcutAction.FocusSpace1
    val index = action.ordinal - first.ordinal
    val space = spaces.plan().drop(2).getOrNull(index) ?: return false
    if (moving) switchSpace(space, id ?: return false, wholeColumn = true)
    else switchSpace(space)
    return true
}

// Android 15 PhoneWindowManager reserves Meta combinations. Try this only after
// matching exact user bindings, so an explicit Alt shortcut always wins.
internal fun MainActivity.DesktopHost.niriAlias(event: android.view.KeyEvent): DesktopShortcutAction? {
    if (customization.displayMode != DesktopDisplayMode.Desktop ||
        (!event.isMetaPressed && !event.isAltPressed) || !shortcutStore.niriBindings) return null
    if (event.isAltPressed && !event.isMetaPressed) {
        val match = shortcuts.entries.firstOrNull { (_, binding) ->
            binding.meta && !binding.alt && binding.keyCode == event.keyCode &&
                binding.ctrl == event.isCtrlPressed && binding.shift == event.isShiftPressed
        }
        if (match != null) return match.key
        // Alt+Tab is also reserved. Alt+backslash returns to the preceding workspace.
        if (!event.isShiftPressed && !event.isCtrlPressed && event.keyCode == android.view.KeyEvent.KEYCODE_BACKSLASH) {
            return DesktopShortcutAction.WorkspacePrevious
        }
    }
    if (event.isShiftPressed || (event.isAltPressed && event.isMetaPressed)) return null
    val move = event.isCtrlPressed
    return when (event.keyCode) {
        android.view.KeyEvent.KEYCODE_H -> if (move) DesktopShortcutAction.MovePrevious else DesktopShortcutAction.FocusPrevious
        android.view.KeyEvent.KEYCODE_L -> if (move) DesktopShortcutAction.MoveNext else DesktopShortcutAction.FocusNext
        android.view.KeyEvent.KEYCODE_J -> if (move) DesktopShortcutAction.MoveDown else DesktopShortcutAction.FocusDown
        android.view.KeyEvent.KEYCODE_K -> if (move) DesktopShortcutAction.MoveUp else DesktopShortcutAction.FocusUp
        else -> null
    }
}

internal fun MainActivity.DesktopHost.toggleScratchpad(): Boolean {
    if (customization.displayMode != DesktopDisplayMode.Desktop || !isWindowLayerInitialized) return false
    val id = spaces.scratchpadId
    if (id == null) {
        addWindow(
            terminalApp(), DisplayMode.PlaceholderSurface, "浮动终端",
            allowDuplicate = true, scratchpad = true,
        )
    } else if (id !in closingWindowIds) {
        if (spaces.space(id) == spaces.current && id !in minimizedWindowIds && niriManager.isFocused(id)) {
            minimizeWindow(id)
        } else {
            spaces.assigned[id] = spaces.current
            syncSpaces(niriManager.snapshot())
            focusColumn(id)
        }
    }
    return true
}
