package io.github.androiddesktop

internal const val NEW_SPACE_ABOVE = -4
internal const val NEW_SPACE_BELOW = -5

internal data class OverviewDrop(
    val space: Int,
    val anchor: Int? = null,
    val position: Int = 0,
    val relativeTo: Int? = null,
)

internal fun MainActivity.DesktopHost.workspaceMoveMenu(
    id: Int,
    wholeColumn: Boolean,
    enabled: Boolean,
    fromOverview: Boolean = false,
): KotlinDesignActionMenu.Item {
    val spaces = windowManagementState.spaces
    val source = spaces.space(id)
    val menuId = if (wholeColumn) 30_012 else 30_011
    val ids = spaces.orderedIds()
    fun destination(key: Int, title: String, new: Boolean = false): KotlinDesignActionMenu.Item {
        val current = key == source
        return KotlinDesignActionMenu.Item(
            id = menuId * 1000 + if (new) key else ids.indexOf(key),
            label = title,
            enabled = !current,
            groupId = if (new) 0 else 1,
            iconRes = when {
                new -> R.drawable.ic_add_24
                current -> R.drawable.ic_settings_check_24
                else -> R.drawable.ic_workspace_24
            },
            onInvoke = {
                if (id in columnViews && (fromOverview || id !in minimizedWindowIds) && id !in closingWindowIds &&
                    spaces.space(id) == source && (new || key in spaces.orderedIds())) {
                    if (fromOverview) spaces.overview?.dismiss()
                    switchSpace(key, moving = id, wholeColumn = wholeColumn)
                }
            },
        )
    }
    return KotlinDesignActionMenu.Item(
        id = menuId,
        label = if (wholeColumn) hostActivity.desktopText("移动整列到工作区") else hostActivity.desktopText("移动单个窗口到工作区"),
        enabled = enabled,
        iconRes = R.drawable.ic_workspace_24,
        children = buildList {
            add(destination(NEW_SPACE_ABOVE, hostActivity.desktopText("在上方新建工作区"), true))
            add(destination(NEW_SPACE_BELOW, hostActivity.desktopText("在下方新建工作区"), true))
            ids.forEachIndexed { index, key ->
                val name = spaces.name(key)
                val suffix = when {
                    name.isNotEmpty() -> " · $name"
                    key !in spaces.assigned.values -> hostActivity.desktopText(" · 空")
                    else -> ""
                }
                add(destination(key, hostActivity.desktopText("工作区") + " ${index + 1}$suffix"))
            }
        },
    )
}

/** Transfer membership and tab selection before the destination is laid out. */
internal fun MainActivity.DesktopHost.transferToSpace(
    snapshot: NiriWorkspaceState,
    moving: NiriWindowState,
    destination: Int,
    wholeColumn: Boolean,
    placement: OverviewDrop? = null,
): NiriWorkspaceState {
    val state = windowManagementState.spaces
    val id = moving.windowId
    val source = state.space(id)
    val column = moving.columnId
    val key = source to column
    val members = snapshot.windows.filter {
        !it.floating && it.columnId == column && state.space(it.windowId) == source
    }.sortedBy { it.rowIndex }
    val movingColumn = wholeColumn && !moving.floating
    val moved = if (movingColumn) members.map { it.windowId }.toSet() else setOf(id)
    val targets = snapshot.windows.filter {
        !it.floating && state.space(it.windowId) == destination &&
            it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds
    }
    val anchor = targets.firstOrNull { it.windowId == state.focus[destination] }
        ?: targets.maxByOrNull { it.columnSeq }
    val next = when {
        moving.floating -> snapshot
        placement?.anchor != null -> {
            val scope = (targets.map { it.windowId } + id).distinct().toIntArray()
            niriManager.placeWindow(id, placement.anchor, placement.position, scope)
        }
        else -> niriManager.transferWorkspace(id, anchor?.windowId, movingColumn)
    }
    moved.forEach { state.assigned[it] = destination }
    if (movingColumn) {
        state.knownColumns.remove(key)
        state.knownColumns.add(destination to column)
        state.tabs.remove(key)?.let { state.tabs[destination to column] = it }
        state.tabOrder.remove(key)?.let { state.tabOrder[destination to column] = it }
    } else if (!moving.floating && state.tabs[key] == id &&
        (source != destination || next.focusedWindow?.columnId != column)) {
        val remaining = members.filter {
            it.windowId != id && it.windowId !in minimizedWindowIds && it.windowId !in closingWindowIds
        }
        val neighbor = remaining.firstOrNull { it.rowIndex > moving.rowIndex } ?: remaining.lastOrNull()
        if (neighbor != null) state.tabs[key] = neighbor.windowId
    }
    if (state.focus[source] in moved) {
        state.focus.remove(source)
        state.tabs[key]?.takeUnless { it in moved }?.let { state.focus[source] = it }
    }
    if (placement?.anchor != null) {
        val placed = next.windows.first { it.windowId == id }
        val targetKey = destination to placed.columnId
        state.tabs.replace(targetKey, id)
        state.activeRows[targetKey] = id
        state.focus[destination] = id
    }
    return next
}
