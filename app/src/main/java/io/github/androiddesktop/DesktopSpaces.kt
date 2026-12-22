package io.github.androiddesktop

import android.animation.TimeInterpolator
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.graphics.Rect
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.ln
import kotlin.math.ceil

/** Android view membership for the ordered workspace IDs returned by the Rust core. */
internal class DesktopSpaces {
    var scratchpadId: Int? = null
    val swipe = DesktopSwipe()
    val slide = WorkspaceSlide()
    val viewportOffsets = mutableMapOf<Int, Int>()
    var atCorner: DesktopCorner? = null
    var lastScroll = -150L
    var current = 0
    var previous = -1
    val assigned = mutableMapOf<Int, Int>()
    val focus = mutableMapOf<Int, Int>()
    val tabs = mutableMapOf<Pair<Int, Int>, Int>()
    val knownColumns = mutableSetOf<Pair<Int, Int>>()
    val activeRows = mutableMapOf<Pair<Int, Int>, Int>()
    val hidden = mutableSetOf<Int>()
    val indicators = mutableMapOf<Pair<Int, Int>, NiriTabIndicator>()
    val tabOrder = mutableMapOf<Pair<Int, Int>, List<Int>>()
    var overview: NiriOverview? = null

    fun space(id: Int) = assigned[id] ?: current

    private var order = intArrayOf()
    var aboveFirst = false
        private set
    private val names = linkedMapOf<Int, String>()
    private lateinit var preferences: android.content.SharedPreferences

    fun restore(context: android.content.Context, leadingEmpty: Boolean = false) {
        aboveFirst = leadingEmpty
        preferences = context.getSharedPreferences("androiddesktop.workspaces", android.content.Context.MODE_PRIVATE)
        val saved = org.json.JSONArray(preferences.getString("named", "[]"))
        order = IntArray(saved.length()) { index ->
            val entry = saved.getJSONObject(index)
            entry.getInt("id").also { names[it] = entry.getString("name") }
        }
        current = order.firstOrNull() ?: 0
    }

    fun name(id: Int) = names[id].orEmpty()

    // niri resolves workspace names with eq_ignore_ascii_case.
    fun nameTaken(id: Int, value: String): Boolean {
        val candidate = value.trim()
        return names.any { (other, name) ->
            other != id && name.length == candidate.length && name.indices.all { index ->
                val a = name[index]
                val b = candidate[index]
                a == b || (a.code < 128 && b.code < 128 && a.equals(b, ignoreCase = true))
            }
        }
    }

    fun rename(id: Int, value: String): Boolean {
        if (id !in orderedIds() || nameTaken(id, value)) return false
        val name = value.trim()
        if (name.isEmpty()) names.remove(id) else names[id] = name
        plan()
        persistNames()
        return true
    }

    fun movable(id: Int) = id == current || id in names || id in assigned.values

    fun reorder(id: Int, target: Int): Boolean {
        val ids = orderedIds()
        val neighbor = ids.getOrNull(target) ?: return false
        if (id == neighbor || id !in ids || !movable(id) || !movable(neighbor)) return false
        plan(moving = id, targetIndex = target)
        persistNames()
        return true
    }

    private fun persistNames() {
        val saved = org.json.JSONArray()
        for (id in order) {
            val name = names[id] ?: continue
            saved.put(org.json.JSONObject().put("id", id).put("name", name))
        }
        preferences.edit().putString("named", saved.toString()).apply()
    }

    fun orderedIds() = plan().drop(2)

    fun emptyLabel(id: Int, ids: List<Int>): String = when {
        name(id).isNotEmpty() -> "保留空区"
        aboveFirst && ids.size > 1 && ids.first() == id -> "顶部空工作区"
        aboveFirst && ids.size > 1 && ids.last() == id -> "底部空工作区"
        else -> "空工作区"
    }

    fun setLeadingEmpty(enabled: Boolean) {
        if (enabled == aboveFirst) return
        aboveFirst = enabled
        plan()
        overview?.refreshRows(current)
    }

    fun plan(action: Int = current, moving: Int = -1, targetIndex: Int = -1): IntArray {
        val keep = (assigned.values + names.keys).distinct().toIntArray()
        val result = DesktopCoreNative.workspacePlan(current, previous, keep, action, order, moving, targetIndex, aboveFirst)
        order = result.copyOfRange(2, result.size)
        val remaining = order.toSet()
        focus.keys.retainAll(remaining)
        viewportOffsets.keys.retainAll(remaining)
        if (previous !in remaining) previous = -1
        return result
    }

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
    spaces.knownColumns.retainAll(groups.keys)
    for ((key, members) in groups) {
        if (!spaces.knownColumns.add(key) || !customization.columnLayout.tabbed ||
            customization.displayMode != DesktopDisplayMode.Desktop) continue
        val activeRow = members.firstOrNull { it.windowId == state.focusedWindowId } ?: members.first()
        spaces.tabs.putIfAbsent(key, activeRow.windowId)
    }
    spaces.activeRows.keys.retainAll(groups.keys)
    state.focusedWindow?.takeUnless { it.floating }?.let {
        spaces.activeRows[spaces.space(it.windowId) to it.columnId] = it.windowId
    }
    spaces.tabOrder.keys.retainAll(spaces.tabs.keys)
    val collapsed = mutableListOf<Int>()
    val hide = mutableSetOf<Int>()
    if (customization.displayMode == DesktopDisplayMode.Desktop) {
        state.windows.filter { spaces.space(it.windowId) != active }.forEach { hide.add(it.windowId) }
        for ((key, selected) in spaces.tabs) {
            if (key.first != active) continue
            val ids = tabRows(state, key.second).map { it.windowId }
            if (ids.isEmpty()) continue
            val previous = spaces.tabOrder.put(key, ids).orEmpty()
            val tab = when {
                state.focusedWindowId in ids && previous.isNotEmpty() && state.focusedWindowId !in previous ->
                    state.focusedWindowId
                selected in ids -> selected
                else -> ids[previous.indexOf(selected).coerceIn(0, ids.lastIndex)]
            }
            spaces.tabs[key] = tab
            ids.filterTo(collapsed) { it != tab }
        }
    }
    niriManager.setCollapsedTabs(collapsed.toIntArray())
    hide.addAll(collapsed)
    for (id in spaces.hidden - hide) {
        if (id !in minimizedWindowIds && id !in closingWindowIds) columnViews[id]?.visibility = View.VISIBLE
    }
    for (id in hide) {
        if (id in minimizedWindowIds || id in closingWindowIds) continue
        val view = columnViews[id] ?: continue
        // Opening animations restore VISIBLE on completion. End them before hiding this workspace.
        if (id !in spaces.hidden) NiriWindowMotion.cancelWindowMotion(view)
        view.visibility = View.INVISIBLE
    }
    spaces.hidden.clear()
    spaces.hidden.addAll(hide)
}

internal fun MainActivity.DesktopHost.showTabIndicators(state: NiriWorkspaceState): Map<Int, Rect> {
    val style = customization.tabStyle
    val retain = mutableSetOf<Pair<Int, Int>>()
    val content = mutableMapOf<Int, Rect>()
    if (customization.displayMode == DesktopDisplayMode.Desktop && style.enabled) {
        for ((key, selected) in spaces.tabs) {
            if (key.first != spaces.current) continue
            val rows = tabRows(state, key.second)
            val current = rows.firstOrNull { it.windowId == selected } ?: continue
            val frame = columnViews[selected] as? BorderlessDesktopWindow ?: continue
            if (frame.fullscreen || current.maximizedToEdges || !style.visible(rows.size)) continue
            retain += key
            content[selected] = style.content(
                current.bounds, hostActivity.resources.displayMetrics.density, windowLayer.width, windowLayer.height,
            )
            val bar = spaces.indicators.getOrPut(key) {
                NiriTabIndicator(hostActivity, key, { id -> focusColumn(id) }, { id, delta -> stepTab(id, delta) }).also {
                    it.elevation = frame.elevation + 1f
                    windowLayer.addView(it, FrameLayout.LayoutParams(1, 1))
                }
            }
            bar.bind(frame, rows, style, state.focusedWindowId == selected)
        }
    }
    for (key in spaces.indicators.keys - retain) {
        spaces.indicators.remove(key)?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    }
    return content
}

private fun MainActivity.DesktopHost.tabRows(state: NiriWorkspaceState, column: Int) =
    state.windows.filter {
        !it.floating && spaces.space(it.windowId) == spaces.current && it.columnId == column &&
            it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds
    }.sortedBy { it.rowIndex }

internal fun MainActivity.DesktopHost.selectWindowSpace(id: Int) {
    if (customization.displayMode != DesktopDisplayMode.Desktop) return
    val space = spaces.space(id)
    if (space == spaces.current && spaces.tabs.isEmpty() && id !in spaces.hidden) return
    val row = niriManager.snapshot().windows.firstOrNull { it.windowId == id } ?: return
    if (!row.floating) spaces.tabs.replace(space to row.columnId, id)
    if (space != spaces.current) switchSpace(space, focusId = id)
    else if (id in spaces.hidden) applyWorkspaceState(niriManager.snapshot())
}

internal fun MainActivity.DesktopHost.stepTab(id: Int, delta: Int): Boolean {
    val state = niriManager.snapshot()
    val row = state.windows.firstOrNull { it.windowId == id } ?: return false
    if (row.floating || (spaces.current to row.columnId) !in spaces.tabs) return false
    val rows = tabRows(state, row.columnId)
    val next = rows.getOrNull(rows.indexOf(row) + delta) ?: return false
    focusColumn(next.windowId)
    return true
}

internal fun MainActivity.DesktopHost.swapNeighbor(id: Int, right: Boolean): Int? {
    val columns = niriManager.snapshot().columns.filter { column ->
        column.windows.any {
            spaces.space(it.windowId) == spaces.current && it.windowId !in minimizedWindowIds &&
                it.windowId !in closingWindowIds && it.windowId !in spaces.hidden
        }
    }
    val source = columns.indexOfFirst { col -> col.windows.any { it.windowId == id } }
    if (source < 0) return null
    val other = columns.getOrNull(source + if (right) 1 else -1) ?: return null
    val key = spaces.current to other.columnId
    val selected = spaces.tabs[key] ?: spaces.activeRows[key]
    val rows = other.windows.filter {
        spaces.space(it.windowId) == spaces.current && it.windowId !in minimizedWindowIds &&
            it.windowId !in closingWindowIds && it.windowId !in spaces.hidden
    }
    val target = rows.firstOrNull { it.windowId == selected } ?: rows.first()
    return target.windowId.takeUnless { (columnViews[it] as? BorderlessDesktopWindow)?.fullscreen == true }
}

internal fun MainActivity.DesktopHost.exchangeWindows(id: Int, right: Boolean, follow: Boolean): Boolean {
    val other = swapNeighbor(id, right) ?: return false
    val state = niriManager.swapWindow(right, follow, other)
    for (row in state.windows) {
        if (row.windowId != id && row.windowId != other) continue
        val key = spaces.current to row.columnId
        spaces.activeRows[key] = row.windowId
        spaces.tabs.replace(key, row.windowId)
    }
    applyWorkspaceState(state)
    return true
}

internal fun MainActivity.DesktopHost.focusWindowOrWorkspace(id: Int?, down: Boolean): Boolean {
    if (customization.displayMode != DesktopDisplayMode.Desktop || !isWindowLayerInitialized) return false
    if (id != null) {
        if (stepTab(id, if (down) 1 else -1)) return true
        val state = niriManager.focus(if (down) NiriDirection.Down else NiriDirection.Up)
        if (state.focusedWindowId != id) {
            applyWorkspaceState(state)
            return true
        }
    }
    switchSpace(if (down) -2 else -1)
    return true
}

internal enum class ColumnRequest(val menuId: Int, val title: String) {
    Focus(31_001, "聚焦指定列"), Row(31_002, "聚焦列内窗口"), Move(31_003, "移动到指定列"),
}

internal fun MainActivity.DesktopHost.columnMenu(id: Int, request: ColumnRequest): KotlinDesignActionMenu.Item {
    val state = niriManager.snapshot()
    val source = state.windows.firstOrNull { it.windowId == id && !it.floating }
    val columns = state.columns.mapNotNull { column ->
        column.windows.firstOrNull { it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds &&
            spaces.space(it.windowId) == spaces.current && columnViews[it.windowId]?.visibility == View.VISIBLE }
    }
    val items = if (source == null) emptyList() else if (request == ColumnRequest.Row)
        tabRows(state, source.columnId) else columns
    return KotlinDesignActionMenu.Item(
        id = request.menuId,
        label = hostActivity.desktopText(request.title),
        iconRes = R.drawable.ic_workspace_24,
        enabled = items.size > 1 && (columnViews[id] as? BorderlessDesktopWindow)?.fullscreen == false,
        children = items.mapIndexed { index, item ->
            val inColumn = request == ColumnRequest.Row
            val selected = if (inColumn) item.windowId == id else item.columnId == source?.columnId
            val prefix = if (inColumn) "${index + 1}" else hostActivity.desktopText("第 %d 列").format(index + 1)
            KotlinDesignActionMenu.Item(
                id = request.menuId * 1000 + index,
                label = "$prefix · ${item.app.label}",
                iconRes = if (selected) R.drawable.ic_settings_check_24 else R.drawable.ic_workspace_24,
                enabled = !selected || request != ColumnRequest.Move,
                onInvoke = {
                    if (id in columnViews && id !in closingWindowIds && id !in minimizedWindowIds) {
                        if (!niriManager.isFocused(id)) focusColumn(id)
                        val next = when (request) {
                            ColumnRequest.Focus -> niriManager.focusColumnIndex(index + 1)
                            ColumnRequest.Row -> niriManager.focusRowIndex(index + 1)
                            ColumnRequest.Move -> niriManager.moveColumnIndex(index + 1)
                        }
                        if (inColumn && source != null) {
                            spaces.tabs.replace(spaces.current to source.columnId, next.focusedWindowId)
                        }
                        applyWorkspaceState(next)
                    }
                },
            )
        },
    )
}

// niri 87b8944, niri-config/src/animations.rs and src/animation/spring.rs.
// Unit mass, critical damping. Time is in seconds until the Android animator boundary.
internal class NiriDesktopSpring(stiffness: Double, private val initialSpeed: Double = 0.0) : TimeInterpolator {
    private val decay = sqrt(stiffness)
    private val seconds = -ln(0.0001) / decay
    val durationMs = ceil(seconds * 1000).toLong()

    fun progressAtMillis(ms: Int): Double {
        val t = ms / 1000.0
        if (t >= seconds) return 1.0
        return 1.0 - exp(-decay * t) * (1.0 + (decay - initialSpeed) * t)
    }

    override fun getInterpolation(input: Float): Float {
        if (input >= 1f) return 1f
        val t = input * seconds * decay
        return (1.0 - (1.0 + t - initialSpeed * input * seconds) * exp(-t)).toFloat()
    }
}

internal fun MainActivity.DesktopHost.switchSpace(
    action: Int,
    moving: Int? = null,
    focusId: Int? = null,
    wholeColumn: Boolean = false,
    progress: Float = 0f,
    velocity: Float = 0f,
    follow: Boolean = customization.followWorkspaceMove,
    placement: OverviewDrop? = null,
) {
    val before = niriManager.snapshot()
    val row = moving?.let { id ->
        before.windows.firstOrNull { it.windowId == id && id !in closingWindowIds } ?: return
    }
    val inserting = action == NEW_SPACE_ABOVE || action == NEW_SPACE_BELOW
    if (inserting && row == null) return
    val reference = if (inserting) placement?.relativeTo ?: spaces.space(requireNotNull(row).windowId) else -1
    if (placement?.anchor != null) {
        val target = before.windows.firstOrNull { it.windowId == placement.anchor } ?: return
        if (target.floating || target.maximizedToEdges || target.windowId == moving ||
            target.windowId in closingWindowIds || target.windowId in minimizedWindowIds ||
            spaces.space(target.windowId) != action || row == null || row.floating ||
            row.maximizedToEdges || row.windowId in minimizedWindowIds) return
    }
    val plan = spaces.plan(action, targetIndex = reference)
    val old = spaces.current
    val destination = plan[0]
    if (row != null && (spaces.space(row.windowId) == destination && placement?.anchor == null ||
        action >= 0 && destination != action)) return
    val next = if (row != null && !follow) old else destination
    if (next == old && moving == null) {
        spaces.slide.clear()
        return
    }
    spaces.viewportOffsets[old] = before.scrollX
    if (before.focusedWindowId >= 0) spaces.focus[old] = before.focusedWindowId
    val animate = spaces.overview == null && !AppMotion.reducedMotion(hostActivity)
    val order = plan.drop(2)
    val direction = order.indexOf(destination).compareTo(order.indexOf(old))
    val frames = if (animate && row != null && spaces.space(row.windowId) == old) {
        before.windows.filter { item ->
            item.windowId == row.windowId || wholeColumn && !row.floating && !item.floating &&
                item.columnId == row.columnId && spaces.space(item.windowId) == old
        }.mapNotNull { item ->
            val frame = columnViews[item.windowId] as? BorderlessDesktopWindow
            if (frame == null || frame.fullscreen || frame.visibility != View.VISIBLE) null
            else frame to frame.currentBounds()
        }.toMap()
    } else emptyMap()
    if (next == old && destination != old && frames.isNotEmpty()) {
        spaces.slide.send(this, old, frames.keys.map { it.windowId }.toSet(), direction)
    } else spaces.slide.clear()
    val snapshot = if (row != null) transferToSpace(before, row, destination, wholeColumn, placement) else before
    if (animate && old != next) spaces.slide.outgoing(this, old)
    spaces.current = next
    if (next != old) spaces.previous = plan[1]
    val target = focusId ?: moving?.takeIf { follow } ?: spaces.focus[next]
    if (row != null && wholeColumn && follow && moving !in minimizedWindowIds) {
        spaces.tabs.replace(next to row.columnId, row.windowId)
    }
    syncSpaces(snapshot)
    val visible = snapshot.windows.map { it.windowId }.filter {
        it !in minimizedWindowIds && it !in closingWindowIds && columnViews[it]?.visibility == View.VISIBLE
    }
    val layout = niriManager.layout(
        visible.toIntArray(), windowLayer.width, windowLayer.height,
        restoreScroll = spaces.viewportOffsets[next] ?: 0, restoreFocus = target,
    )
    applyWorkspaceState(layout, animateLayout = row != null && old == next)
    if (animate && old != next) {
        spaces.slide.settle(this, direction, progress, velocity)
        // The workspace enters from one stride away. Compensate the live tile's
        // original position by the same distance, then use the same spring.
        for ((frame, from) in frames) {
            if (frame.visibility != View.VISIBLE) continue
            NiriWindowMotion.animateBounds(
                frame, from, frame.currentBounds(),
                sourceOffsetY = -windowLayer.translationY.toInt(), followWorkspace = true,
            ) { frame.applyRuleBounds(it) }
        }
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
            niriManager.keepManualColumns()
            if (spaces.tabs.remove(key) == null) spaces.tabs[key] = row.windowId
            applyWorkspaceState(state)
        }
        DesktopShortcutAction.Overview -> toggleSpaceOverview()
        else -> return false
    }
    return true
}

private fun MainActivity.DesktopHost.toggleSpaceOverview() {
    spaces.overview?.let { it.settle(!it.openTarget); return }
    createSpaceOverview().settle(true)
}

internal fun MainActivity.DesktopHost.createSpaceOverview(): NiriOverview {
    val overview = NiriOverview(
        hostActivity, spaces,
        niriManager.snapshot().windows.filterNot { it.windowId in closingWindowIds },
        spaces::space, columnViews::get,
        desktop = windowLayer,
        dragStyle = customization.tiledDrag,
        canPlace = { id -> id !in minimizedWindowIds && id !in closingWindowIds &&
            (columnViews[id] as? BorderlessDesktopWindow)?.fullscreen == false },
        onDropWindow = { id, target ->
            val overview = spaces.overview
            if (id in columnViews && overview != null) {
                val keep = customization.tiledDrag.keepOverview
                if (!keep) overview.dismiss()
                switchSpace(target.space, moving = id, placement = target,
                    follow = !keep && customization.followWorkspaceMove)
                // Do not replace the Android drag source before its end event is dispatched.
                if (keep) overview.post {
                    if (spaces.overview === overview && overview.openTarget) {
                        overview.refreshDrop(niriManager.snapshot().windows.filterNot {
                            it.windowId in closingWindowIds
                        }, id)
                    }
                }
            }
        },
        wallpaper = if (customization.overviewPaper.enabled) OverviewWallpaper(
            hostActivity, customization, current = null,
            controller = if (isWallpaperControllerInitialized)
                wallpaperController else null,
        ) else null,
        moveMenu = { id, whole -> workspaceMoveMenu(id, whole, enabled = true, fromOverview = true) },
        onPick = { space, id ->
            spaces.overview?.dismiss()
            switchSpace(space, focusId = id)
            if (id != null) focusColumn(id)
        },
        onMove = { id, space, wholeColumn ->
            spaces.overview?.dismiss()
            if (id in columnViews) switchSpace(space, moving = id, wholeColumn = wholeColumn)
        },
        onDismiss = {
            spaces.overview?.let { rootLayer.removeView(it) }
            spaces.overview = null
        },
    )
    spaces.overview = overview
    rootLayer.addView(overview, FrameLayout.LayoutParams(-1, -1))
    overview.bringToFront()
    return overview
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
    if (!isNiriManagerInitialized || !isRootLayerInitialized ||
        customization.displayMode != DesktopDisplayMode.Desktop) return
    if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
        spaces.atCorner = null
        return
    }
    if (event.actionMasked != MotionEvent.ACTION_HOVER_MOVE && event.actionMasked != MotionEvent.ACTION_HOVER_ENTER) return
    val corner = desktopCornerAt(event.x, event.y, rootLayer.width, rootLayer.height, dp(8))
    if (corner == spaces.atCorner) return
    spaces.atCorner = corner
    if (corner == null || hasDismissibleDesktopOverlay()) return
    if (hostActivity.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return
    when (val action = customization.corners.getValue(corner)) {
        CornerAction.Disabled -> return
        CornerAction.Overview -> toggleSpaceOverview()
        CornerAction.Drawer -> toggleLauncher(true)
        CornerAction.Weather -> DesktopWeatherDialog(hostActivity).show()
        else -> desktopSystemUi?.openCornerPanel(action)
    }
}

internal fun desktopCornerAt(x: Float, y: Float, width: Int, height: Int, edge: Int): DesktopCorner? {
    if (x < 0f || y < 0f || x >= width || y >= height) return null
    return when {
        x < edge && y < edge -> DesktopCorner.TopLeft
        x >= width - edge && y < edge -> DesktopCorner.TopRight
        x < edge && y >= height - edge -> DesktopCorner.BottomLeft
        x >= width - edge && y >= height - edge -> DesktopCorner.BottomRight
        else -> null
    }
}

internal fun MainActivity.DesktopHost.runNumberedWorkspace(action: DesktopShortcutAction, id: Int?): Boolean {
    if (customization.displayMode != DesktopDisplayMode.Desktop || !isWindowLayerInitialized) return false
    val moving = action in DesktopShortcutAction.SendColumn1..DesktopShortcutAction.SendColumn9
    val first = if (moving) DesktopShortcutAction.SendColumn1 else DesktopShortcutAction.FocusSpace1
    val index = action.ordinal - first.ordinal
    val ids = spaces.orderedIds()
    val space = ids.getOrNull(index) ?: return false
    if (moving) switchSpace(space, id ?: return false, wholeColumn = true)
    else if (customization.workspaceAutoReturn && space == spaces.current) switchSpace(-3)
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
