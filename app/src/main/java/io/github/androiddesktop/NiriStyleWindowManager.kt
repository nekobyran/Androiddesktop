package io.github.androiddesktop

import android.graphics.Rect

data class NiriColumnState(
    val windowId: Int,
    val app: DesktopApp,
    val bounds: Rect,
    val focused: Boolean,
    val floating: Boolean = false,
)

data class NiriWorkspaceState(
    val columns: List<NiriColumnState>,
    val focusedIndex: Int,
    val scrollX: Int,
) {
    val focusedColumn: NiriColumnState? get() = columns.getOrNull(focusedIndex)
}

/** Android DTO adapter for the Rust-owned ordered-window state machine. */
class NiriStyleWindowManager(
    private val gapPx: Int,
    private val columnWidthPx: Int,
    private val columnHeightPx: Int,
) {
    private val appsByWindowId = linkedMapOf<Int, DesktopApp>()
    private var packedState = intArrayOf(-1, 0)

        fun addWindow(
        id: Int,
        app: DesktopApp,
        initialFloatingBounds: Rect,
        openFloating: Boolean,
        requestedWidthPx: Int = columnWidthPx,
    ): NiriWorkspaceState {
        appsByWindowId[id] = app
        packedState = nativeTransition(ACTION_ADD, id, requestedWidthPx)
        val storedBounds = if (openFloating) {
            initialFloatingBounds
        } else {
            Rect(
                initialFloatingBounds.left,
                initialFloatingBounds.top,
                initialFloatingBounds.left + requestedWidthPx.coerceAtLeast(1),
                initialFloatingBounds.bottom,
            )
        }
        packedState = nativeTransition(
            ACTION_UPDATE_BOUNDS,
            id,
            storedBounds.left,
            storedBounds.top,
            storedBounds.right,
            storedBounds.bottom,
        )
        if (openFloating) packedState = nativeTransition(ACTION_TOGGLE_FLOATING, id)
        return snapshot()
    }

    fun removeWindow(id: Int): NiriWorkspaceState {
        val next = nativeTransition(ACTION_REMOVE, id)
        appsByWindowId.remove(id)
        packedState = next
        return snapshot()
    }

    fun updateBounds(id: Int, bounds: Rect): NiriWorkspaceState =
        commit(nativeTransition(ACTION_UPDATE_BOUNDS, id, bounds.left, bounds.top, bounds.right, bounds.bottom))

    fun focusNext(): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_NEXT))

    fun focusPrevious(): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_PREVIOUS))

    fun focusWindow(id: Int): NiriWorkspaceState = commit(nativeTransition(ACTION_FOCUS_WINDOW, id))

    fun moveFocused(forward: Boolean): NiriWorkspaceState =
        commit(nativeTransition(ACTION_MOVE_FOCUSED, arg0 = if (forward) 1 else 0))

        fun toggleFloating(id: Int): NiriWorkspaceState = commit(nativeTransition(ACTION_TOGGLE_FLOATING, id))

        fun setFloating(id: Int, floating: Boolean): NiriWorkspaceState {
        val current = snapshot().columns.firstOrNull { it.windowId == id }
            ?: error("Unknown Niri window $id")
        return if (current.floating == floating) snapshot() else toggleFloating(id)
    }

                                fun setAllFloating(floating: Boolean): NiriWorkspaceState =
        commit(nativeTransition(ACTION_SET_ALL_FLOATING, arg0 = if (floating) 1 else 0))

    fun switchFocusBetweenFloatingAndTiling(): NiriWorkspaceState =
        commit(nativeTransition(ACTION_SWITCH_LAYOUT_FOCUS))

    fun snapshot(): NiriWorkspaceState {
        require(packedState.size >= STATE_HEADER_WIDTH) { "Rust Niri state header is missing" }
        require((packedState.size - STATE_HEADER_WIDTH) % WINDOW_RECORD_WIDTH == 0) {
            "Rust Niri state payload is malformed"
        }
        val focusedIndex = packedState[0]
        val scrollX = packedState[1]
        val columns = buildList((packedState.size - STATE_HEADER_WIDTH) / WINDOW_RECORD_WIDTH) {
            var offset = STATE_HEADER_WIDTH
            var index = 0
            while (offset < packedState.size) {
                val id = packedState[offset]
                val app = requireNotNull(appsByWindowId[id]) { "Missing Android app DTO for Rust Niri window $id" }
                add(
                    NiriColumnState(
                        windowId = id,
                        app = app,
                        bounds = Rect(
                            packedState[offset + 1],
                            packedState[offset + 2],
                            packedState[offset + 3],
                            packedState[offset + 4],
                        ),
                        focused = index == focusedIndex,
                        floating = packedState[offset + 5] != 0,
                    ),
                )
                offset += WINDOW_RECORD_WIDTH
                index += 1
            }
        }
        return NiriWorkspaceState(columns, focusedIndex, scrollX)
    }

    fun describe(): String {
        val state = snapshot()
        return buildString {
            appendLine("== desktop window state ==")
                        appendLine("model=Rust-owned ordered windows + focus + persisted niri floating bounds")
            appendLine("rules.default=niri scrolling-tiling; individual windows may toggle floating")
            appendLine("freeform.default=niri floating; floating layout is non-scrolling and direct-manipulation")
            appendLine("columns=${state.columns.size}")
            appendLine("focusedIndex=${state.focusedIndex}")
            state.columns.forEachIndexed { index, column ->
                appendLine(
                    "[$index] id=${column.windowId} app=${column.app.packageName.ifEmpty { column.app.label }} " +
                        "bounds=${column.bounds.flattenToString()} focused=${column.focused} floating=${column.floating}",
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
    ): IntArray = DesktopCoreNative.niriTransition(
        packedState,
        action,
        targetId,
        arg0,
        arg1,
        arg2,
        arg3,
        gapPx,
        columnWidthPx,
        columnHeightPx,
    )

    private fun commit(next: IntArray): NiriWorkspaceState {
        packedState = next
        return snapshot()
    }

    private companion object {
        const val STATE_HEADER_WIDTH = 2
        const val WINDOW_RECORD_WIDTH = 6

        const val ACTION_ADD = 0
        const val ACTION_REMOVE = 1
        const val ACTION_UPDATE_BOUNDS = 2
        const val ACTION_FOCUS_NEXT = 3
        const val ACTION_FOCUS_PREVIOUS = 4
        const val ACTION_FOCUS_WINDOW = 5
        const val ACTION_MOVE_FOCUSED = 6
                                const val ACTION_TOGGLE_FLOATING = 7
        const val ACTION_SWITCH_LAYOUT_FOCUS = 8
        const val ACTION_SET_ALL_FLOATING = 9
    }
}
