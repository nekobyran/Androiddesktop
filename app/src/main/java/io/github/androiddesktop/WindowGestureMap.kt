package io.github.androiddesktop

import android.content.Context

internal object WindowGestureMap {
    enum class Action(val label: String) {
        FocusLeft("聚焦左侧窗口"),
        FocusRight("聚焦右侧窗口"),
        FocusUp("聚焦上方窗口"),
        FocusDown("聚焦下方窗口"),
        WorkspaceUp("上一个工作区"),
        WorkspaceDown("下一个工作区"),
        Overview("切换概览"),
        MoveLeft("向左移动窗口"),
        MoveRight("向右移动窗口"),
        MoveUp("向上移动窗口"),
        MoveDown("向下移动窗口"),
        ToggleFloating("切换浮动"),
        ToggleFullscreen("切换全屏"),
        Disabled("禁用"),
    }

    private val defaults = listOf(
        listOf(Action.FocusLeft, Action.FocusRight, Action.FocusUp, Action.FocusDown),
        listOf(Action.WorkspaceDown, Action.WorkspaceUp, Action.Overview, Action.Overview),
    )

    private fun preferences(context: Context) =
        context.getSharedPreferences("androiddesktop.windowGestures", Context.MODE_PRIVATE)

    private fun key(fingers: Int, direction: Int): String {
        require(fingers in 3..4 && direction in 0..3)
        return "$fingers.$direction"
    }

    fun get(context: Context, fingers: Int, direction: Int): Action {
        val name = preferences(context).getString(key(fingers, direction), null)
        return Action.entries.firstOrNull { it.name == name } ?: defaults[fingers - 3][direction]
    }

    fun set(context: Context, fingers: Int, direction: Int, action: Action) {
        val key = key(fingers, direction)
        val editor = preferences(context).edit()
        if (action == defaults[fingers - 3][direction]) editor.remove(key)
        else editor.putString(key, action.name)
        editor.apply()
    }

    fun reset(context: Context) {
        preferences(context).edit().clear().apply()
    }
}
