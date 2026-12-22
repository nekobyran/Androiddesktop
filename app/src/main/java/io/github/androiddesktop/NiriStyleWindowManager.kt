package io.github.androiddesktop

import android.graphics.Rect

enum class NiriDirection {
    Left,
    Right,
    Up,
    Down,
}

enum class NiriColumnWidth(val numerator: Int, val denominator: Int) {
    Third(1, 3),
    Half(1, 2),
    TwoThirds(2, 3),
    Full(1, 1),
}

enum class NiriWindowHeight(val weight: Int) {
    Third(1),
    Half(2),
    TwoThirds(4),
    Full(6),
}

data class NiriWindowState(
    val windowId: Int,
    val app: DesktopApp,
    val columnId: Int,
    val columnSeq: Int,
    val rowIndex: Int,
    val widthNumerator: Int,
    val widthDenominator: Int,
    val heightWeight: Int,
    val bounds: Rect,
    val floating: Boolean,
    val fullHeight: Boolean,
    val focused: Boolean,
    val maximizedToEdges: Boolean = false,
)

data class NiriColumnState(
    val columnId: Int,
    val columnSeq: Int,
    val windows: List<NiriWindowState>,
) {
    val bounds: Rect
        get() = Rect(
            windows.minOf { it.bounds.left },
            windows.minOf { it.bounds.top },
            windows.maxOf { it.bounds.right },
            windows.maxOf { it.bounds.bottom },
        )
}

data class NiriWorkspaceState(
    val windows: List<NiriWindowState>,
    val focusedWindowId: Int,
    val scrollX: Int,
    val viewportWidth: Int = 0,
    val viewportHeight: Int = 0,
    val gap: Int = 0,
    val visibleTiledCount: Int = 0,
) {
    val focusedWindow: NiriWindowState? get() = windows.firstOrNull { it.windowId == focusedWindowId }
    val tiledWindows: List<NiriWindowState> get() = windows.filterNot { it.floating }
    val floatingWindows: List<NiriWindowState> get() = windows.filter { it.floating }
    val columns: List<NiriColumnState>
        get() = tiledWindows
            .groupBy { it.columnId }
            .values
            .map { records ->
                NiriColumnState(
                    columnId = records.first().columnId,
                    columnSeq = records.first().columnSeq,
                    windows = records.sortedBy { it.rowIndex },
                )
            }
            .sortedBy { it.columnSeq }
}

/** Android DTO adapter for the Rust-owned scrolling-column and row state machine. */
class NiriStyleWindowManager(private var gapPx: Int) {
    private var centerMode = ColumnCenter.Never
    private var centerSingle = false

    internal fun configure(layout: NiriColumnLayout, gap: Int) {
        if (centerMode != layout.center || centerSingle != layout.single || gapPx != gap) {
            packedState[2] = 0
        }
        gapPx = gap
        centerMode = layout.center
        centerSingle = layout.single
    }

    private val appsByWindowId = linkedMapOf<Int, DesktopApp>()
    private var packedState = intArrayOf(1, -1, 0, 1, 1, gapPx, 0, 0)
    private var visibleWindowIds = intArrayOf()
    private var collapsedTabs = intArrayOf()

    // A tab hidden by its own column still participates in row edits. Windows on
    // other workspaces, minimized windows and closing windows must never be added.
    internal fun setCollapsedTabs(ids: IntArray) {
        collapsedTabs = ids
        if (ids.isNotEmpty()) adaptiveGrid = false
    }

    internal fun keepManualColumns() {
        adaptiveGrid = false
    }
    private var viewportWidth = 1
    private var viewportHeight = 1
    /** True until the user edits the tiled layout; automatic opening uses it to keep a grid. */
    private var adaptiveGrid = true
    private val previousFloatingBounds = mutableMapOf<Int, Rect>()

    fun setVisibleWindowIds(visibleIds: IntArray): NiriWorkspaceState =
        layout(visibleIds, viewportWidth, viewportHeight)

    fun layout(
        visibleIds: IntArray,
        viewportWidth: Int,
        viewportHeight: Int,
        restoreScroll: Int? = null,
        restoreFocus: Int? = null,
    ): NiriWorkspaceState {
        if (restoreScroll != null) packedState[2] = restoreScroll
        if (restoreFocus != null && restoreFocus in visibleIds) packedState[1] = restoreFocus
        visibleWindowIds = visibleIds
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        packedState = DesktopCoreNative.niriLayout(
            packedState,
            visibleWindowIds,
            viewportWidth,
            viewportHeight,
            gapPx,
            centerMode.code,
            centerSingle,
        )
        return snapshot()
    }

    fun addWindow(
        id: Int,
        app: DesktopApp,
        initialFloatingBounds: Rect,
        openFloating: Boolean,
        columnId: Int = -1,
        width: NiriColumnWidth? = null,
        height: NiriWindowHeight = NiriWindowHeight.Half,
        packGrid: Boolean = false,
    ): NiriWorkspaceState {
        appsByWindowId[id] = app
        visibleWindowIds = (visibleWindowIds.toSet() + id).toIntArray()
        packedState = nativeTransition(
            action = ACTION_ADD,
            targetId = id,
            arg0 = columnId,
            arg1 = width?.numerator ?: 0,
            arg2 = width?.denominator ?: 0,
            arg3 = height.weight,
        )
        if (openFloating) {
            packedState = nativeTransition(ACTION_TOGGLE_FLOATING, id)
            packedState = nativeTransition(
                ACTION_UPDATE_BOUNDS,
                id,
                initialFloatingBounds.left,
                initialFloatingBounds.top,
                initialFloatingBounds.right,
                initialFloatingBounds.bottom,
            )
        }
        if (packGrid && adaptiveGrid && !openFloating) {
            packedState = nativeTransition(ACTION_PACK_GRID)
        }
        return snapshot()
    }

    internal fun updateAppLabel(id: Int, label: String) {
        appsByWindowId[id]?.let { appsByWindowId[id] = it.copy(label = label) }
    }

    fun removeWindow(id: Int): NiriWorkspaceState {
        collapsedTabs = collapsedTabs.filterNot { it == id }.toIntArray()
        val next = nativeTransition(ACTION_REMOVE, id)
        appsByWindowId.remove(id)
        previousFloatingBounds.remove(id)
        visibleWindowIds = visibleWindowIds.filterNot { it == id }.toIntArray()
        packedState = next
        if (appsByWindowId.isEmpty()) adaptiveGrid = true
        return snapshot()
    }

    fun updateBounds(id: Int, bounds: Rect): NiriWorkspaceState {
        val target = snapshot().windows.firstOrNull { it.windowId == id } ?: return snapshot()
        if (!target.floating) adaptiveGrid = false
        return commit(nativeTransition(ACTION_UPDATE_BOUNDS, id, bounds.left, bounds.top, bounds.right, bounds.bottom))
    }

    fun focusNext(): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_NEXT))

    fun focusPrevious(): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_PREVIOUS))

    fun focusWindow(id: Int): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_WINDOW, id))

    internal fun focusFromPointer(id: Int, limitPercent: Int?): NiriWorkspaceState? {
        if (id == packedState[1] || id !in visibleWindowIds) return null
        // Preview the actual Rust layout, including column centering, before committing focus.
        val next = nativeTransition(ACTION_FOCUS_WINDOW, id)
        if (next[1] != id) return null
        val distance = kotlin.math.abs(next[2].toLong() - packedState[2])
        if (limitPercent != null && distance * 100L > viewportWidth.toLong() * limitPercent) return null
        return commit(next)
    }

    fun focusColumnIndex(index: Int) = commit(nativeTransition(ACTION_FOCUS_COLUMN_INDEX, arg0 = index))

    fun focusRowIndex(index: Int) = commit(nativeTransition(ACTION_FOCUS_ROW_INDEX, arg0 = index))

    internal fun transferWorkspace(id: Int, anchor: Int?, whole: Boolean): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_TRANSFER_WORKSPACE, id, anchor ?: -1, if (whole) 1 else 0))
    }

    fun moveColumnIndex(index: Int): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_MOVE_COLUMN_INDEX, arg0 = index))
    }

    fun focus(direction: NiriDirection): NiriWorkspaceState = commit(
        nativeTransition(
            when (direction) {
                NiriDirection.Left -> ACTION_LEFT
                NiriDirection.Right -> ACTION_RIGHT
                NiriDirection.Up -> ACTION_UP
                NiriDirection.Down -> ACTION_DOWN
            },
        ),
    )

    fun move(direction: NiriDirection, stepPx: Int = 50): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(
            nativeTransition(
                when (direction) {
                    NiriDirection.Left -> ACTION_MOVE_LEFT
                    NiriDirection.Right -> ACTION_MOVE_RIGHT
                    NiriDirection.Up -> ACTION_MOVE_UP
                    NiriDirection.Down -> ACTION_MOVE_DOWN
                },
                arg0 = stepPx,
            ),
        )
    }

    internal fun swapWindow(right: Boolean, follow: Boolean, other: Int): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(
            if (right) ACTION_SWAP_WINDOW_RIGHT else ACTION_SWAP_WINDOW_LEFT,
            arg0 = if (follow) 0 else 1,
            arg1 = other,
        ))
    }

    fun consume(direction: NiriDirection): NiriWorkspaceState {
        require(direction == NiriDirection.Left || direction == NiriDirection.Right) {
            "Niri consumes only an adjacent column"
        }
        adaptiveGrid = false
        return commit(
            nativeTransition(
                if (direction == NiriDirection.Left) ACTION_CONSUME_LEFT else ACTION_CONSUME_RIGHT,
            ),
        )
    }

    internal val focusedId: Int get() = packedState[1]
    fun isFocused(id: Int): Boolean = focusedId == id

    fun moveFocused(forward: Boolean): NiriWorkspaceState =
        move(if (forward) NiriDirection.Right else NiriDirection.Left)

    fun toggleFloating(id: Int): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_TOGGLE_FLOATING, id))
    }

    fun setFloating(id: Int, floating: Boolean): NiriWorkspaceState {
        val current = snapshot().windows.firstOrNull { it.windowId == id }
            ?: error("Unknown Niri window $id")
        return if (current.floating == floating) snapshot() else toggleFloating(id)
    }

    fun setAllFloating(floating: Boolean): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_SET_ALL_FLOATING, arg0 = if (floating) 1 else 0))
    }

    fun setColumnWidth(width: NiriColumnWidth): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_SET_COLUMN_WIDTH, 0, width.numerator, width.denominator))
    }

    fun setWindowHeight(height: NiriWindowHeight): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_SET_HEIGHT, 0, height.weight))
    }

    fun switchFocusBetweenFloatingAndTiling(): NiriWorkspaceState =
        commit(nativeTransition(ACTION_SWITCH_LAYOUT_FOCUS))

    fun centerColumn(): NiriWorkspaceState = commit(nativeTransition(ACTION_CENTER_COLUMN))

    fun centerVisibleColumns(): NiriWorkspaceState =
        commit(nativeTransition(ACTION_CENTER_VISIBLE_COLUMNS))

    fun focusEdge(last: Boolean): NiriWorkspaceState =
        commit(nativeTransition(ACTION_FOCUS_EDGE, arg0 = if (last) 1 else 0))

    fun moveToEdge(last: Boolean): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_MOVE_TO_EDGE, arg0 = if (last) 1 else 0))
    }

    fun cycleWidth(backward: Boolean): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_CYCLE_WIDTH, arg0 = if (backward) 1 else 0))
    }

    fun cycleHeight(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_CYCLE_HEIGHT))
    }

    fun toggleMaximizeColumn(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_TOGGLE_MAXIMIZE_COLUMN, arg0 = 1))
    }

    fun expandColumn(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_EXPAND_COLUMN))
    }

    fun toggleMaximizeToEdges(tabbed: Boolean = false): NiriWorkspaceState {
        val state = snapshot()
        val focused = state.windows.firstOrNull { it.focused } ?: return state
        val id = focused.windowId
        adaptiveGrid = false
        if (focused.floating) {
            toggleFloating(id)
            previousFloatingBounds[id] = Rect(focused.bounds)
        }
        val restore = if (focused.maximizedToEdges) previousFloatingBounds.remove(id) else null
        val next = commit(nativeTransition(ACTION_MAXIMIZE_EDGES, id, arg0 = if (tabbed) 1 else 0))
        if (restore == null) return next
        toggleFloating(id)
        return updateBounds(id, restore)
    }

    fun adjustWidth(percent: Int): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_ADJUST_WIDTH, arg0 = percent))
    }

    fun adjustHeight(percent: Int): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_ADJUST_HEIGHT, arg0 = percent))
    }

    fun resetHeight(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_RESET_HEIGHT))
    }

    fun expelWindow(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_EXPEL_WINDOW))
    }

    fun consumeWindow(): NiriWorkspaceState {
        adaptiveGrid = false
        return commit(nativeTransition(ACTION_CONSUME_WINDOW))
    }

    internal fun previewWithout(visible: IntArray): NiriWorkspaceState = snapshotOf(
        DesktopCoreNative.niriLayout(packedState, visible, viewportWidth, viewportHeight,
            gapPx, centerMode.code, centerSingle),
    )

    internal fun placeWindow(id: Int, anchor: Int, position: Int, placementIds: IntArray? = null): NiriWorkspaceState {
        val next = nativeTransition(ACTION_PLACE_WINDOW, id, anchor, position, scope = placementIds)
        adaptiveGrid = false
        return commit(next)
    }

    fun snapshot(): NiriWorkspaceState = snapshotOf(packedState)

    private fun snapshotOf(packedState: IntArray): NiriWorkspaceState {
        require(packedState.size >= STATE_HEADER_WIDTH) { "Rust Niri state header is missing" }
        require(packedState[0] == STATE_SCHEMA) { "Unsupported Rust Niri schema ${packedState[0]}" }
        require((packedState.size - STATE_HEADER_WIDTH) % WINDOW_RECORD_WIDTH == 0) {
            "Rust Niri state payload is malformed"
        }
        val focusedWindowId = packedState[1]
        val scrollX = packedState[2]
        val viewportWidth = packedState[3]
        val viewportHeight = packedState[4]
        val gap = packedState[5]
        val visibleTiledCount = packedState[6]
        val windows = buildList((packedState.size - STATE_HEADER_WIDTH) / WINDOW_RECORD_WIDTH) {
            var offset = STATE_HEADER_WIDTH
            while (offset < packedState.size) {
                val id = packedState[offset]
                val app = requireNotNull(appsByWindowId[id]) { "Missing Android app DTO for Rust Niri window $id" }
                val floating = (packedState[offset + 11] and FLAG_FLOATING) != 0
                val worldLeft = packedState[offset + 7]
                val worldRight = packedState[offset + 9]
                add(
                    NiriWindowState(
                        windowId = id,
                        app = app,
                        columnId = packedState[offset + 1],
                        columnSeq = packedState[offset + 2],
                        rowIndex = packedState[offset + 3],
                        widthNumerator = packedState[offset + 4],
                        widthDenominator = packedState[offset + 5],
                        heightWeight = packedState[offset + 6],
                        bounds = Rect(
                            if (floating) worldLeft else worldLeft - scrollX,
                            packedState[offset + 8],
                            if (floating) worldRight else worldRight - scrollX,
                            packedState[offset + 10],
                        ),
                        floating = floating,
                        fullHeight = (packedState[offset + 11] and FLAG_FULL_HEIGHT) != 0,
                        focused = id == focusedWindowId,
                        maximizedToEdges = (packedState[offset + 11] and FLAG_EDGES) != 0,
                    ),
                )
                offset += WINDOW_RECORD_WIDTH
            }
        }
        return NiriWorkspaceState(
            windows = windows,
            focusedWindowId = focusedWindowId,
            scrollX = scrollX,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
            gap = gap,
            visibleTiledCount = visibleTiledCount,
        )
    }

    fun describe(): String {
        val state = snapshot()
        return buildString {
            appendLine("== desktop window state ==")
            appendLine("model=Rust-owned scrolling columns + tiled rows + floating z")
            appendLine("viewport=${state.viewportWidth}x${state.viewportHeight} scrollX=${state.scrollX}")
            state.columns.forEachIndexed { index, column ->
                appendLine("column[$index] id=${column.columnId} seq=${column.columnSeq} rows=${column.windows.size}")
                column.windows.forEach { window ->
                    appendLine(
                        "  id=${window.windowId} app=${window.app.packageName.ifEmpty { window.app.label }} " +
                            "row=${window.rowIndex} weight=${window.heightWeight} " +
                            "bounds=${window.bounds.flattenToString()} focused=${window.focused}",
                    )
                }
            }
            state.floatingWindows.forEach { window ->
                appendLine(
                    "floating id=${window.windowId} bounds=${window.bounds.flattenToString()} focused=${window.focused}",
                )
            }
        }
    }

    private fun nativeTransition(
        action: Int,
        targetId: Int = 0,
        arg0: Int = 0,
        arg1: Int = 0,
        arg2: Int = 0,
        arg3: Int = 0,
        scope: IntArray? = null,
    ): IntArray = DesktopCoreNative.niriTransition(
        packedState,
        scope ?: when (action) {
            ACTION_MOVE_UP, ACTION_MOVE_DOWN, ACTION_CONSUME_LEFT, ACTION_CONSUME_RIGHT,
            ACTION_SWAP_WINDOW_LEFT, ACTION_SWAP_WINDOW_RIGHT,
            ACTION_EXPEL_WINDOW, ACTION_FOCUS_ROW_INDEX, ACTION_PLACE_WINDOW ->
                if (collapsedTabs.isEmpty()) visibleWindowIds else visibleWindowIds + collapsedTabs
            else -> visibleWindowIds
        },
        action,
        targetId,
        arg0,
        arg1,
        arg2,
        arg3,
        viewportWidth,
        viewportHeight,
        gapPx,
        centerMode.code,
        centerSingle,
    )

    private fun commit(next: IntArray): NiriWorkspaceState {
        packedState = next
        val result = snapshot()
        if (previousFloatingBounds.isNotEmpty()) {
            result.windows.filterNot { it.maximizedToEdges }.forEach { previousFloatingBounds.remove(it.windowId) }
        }
        return result
    }

    private companion object {
        const val STATE_SCHEMA = 1
        const val STATE_HEADER_WIDTH = 8
        const val WINDOW_RECORD_WIDTH = 12
        const val FLAG_FLOATING = 1
        const val FLAG_EDGES = 8
        const val FLAG_FULL_HEIGHT = 2

        const val ACTION_ADD = 0
        const val ACTION_REMOVE = 1
        const val ACTION_UPDATE_BOUNDS = 2
        const val ACTION_FOCUS_NEXT = 3
        const val ACTION_FOCUS_PREVIOUS = 4
        const val ACTION_FOCUS_WINDOW = 5
        const val ACTION_LEFT = 6
        const val ACTION_RIGHT = 7
        const val ACTION_UP = 8
        const val ACTION_DOWN = 9
        const val ACTION_MOVE_LEFT = 10
        const val ACTION_MOVE_RIGHT = 11
        const val ACTION_MOVE_UP = 12
        const val ACTION_MOVE_DOWN = 13
        const val ACTION_CONSUME_LEFT = 14
        const val ACTION_CONSUME_RIGHT = 15
        const val ACTION_SET_COLUMN_WIDTH = 16
        const val ACTION_SET_HEIGHT = 17
        const val ACTION_TOGGLE_FLOATING = 18
        const val ACTION_SWITCH_LAYOUT_FOCUS = 19
        const val ACTION_SET_ALL_FLOATING = 20
        const val ACTION_CENTER_COLUMN = 21
        const val ACTION_CENTER_VISIBLE_COLUMNS = 22
        const val ACTION_FOCUS_EDGE = 23
        const val ACTION_MOVE_TO_EDGE = 24
        const val ACTION_CYCLE_WIDTH = 25
        const val ACTION_CYCLE_HEIGHT = 26
        const val ACTION_TOGGLE_MAXIMIZE_COLUMN = 27
        const val ACTION_ADJUST_WIDTH = 28
        const val ACTION_ADJUST_HEIGHT = 29
        const val ACTION_RESET_HEIGHT = 30
        const val ACTION_EXPEL_WINDOW = 31
        const val ACTION_CONSUME_WINDOW = 32
        const val ACTION_PACK_GRID = 33
        const val ACTION_EXPAND_COLUMN = 34
        const val ACTION_MAXIMIZE_EDGES = 35
        const val ACTION_FOCUS_COLUMN_INDEX = 36
        const val ACTION_FOCUS_ROW_INDEX = 37
        const val ACTION_MOVE_COLUMN_INDEX = 38
        const val ACTION_TRANSFER_WORKSPACE = 39
        const val ACTION_SWAP_WINDOW_LEFT = 40
        const val ACTION_SWAP_WINDOW_RIGHT = 41
        const val ACTION_PLACE_WINDOW = 42
    }
}
