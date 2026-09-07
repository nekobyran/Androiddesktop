package io.github.androiddesktop

import android.graphics.Rect

/** Parses the stable text shape emitted by `am stack list` across old/new ActivityManager shells. */
object FreeformTaskParser {
    data class TaskInfo(
        val rootTaskId: Int,
        val taskId: Int,
        val packageName: String?,
        val bounds: Rect?,
        val freeform: Boolean,
        val visible: Boolean?,
        val tasksInRoot: Int,
    )

    fun parse(raw: String): List<TaskInfo> {
        data class Pending(
            val rootTaskId: Int,
            var freeform: Boolean = false,
            val tasks: MutableList<TaskInfo> = mutableListOf(),
        )

        val roots = mutableListOf<Pending>()
        var current: Pending? = null
        raw.lineSequence().forEach { line ->
            ROOT_PATTERN.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { rootId ->
                current = Pending(rootId).also(roots::add)
                return@forEach
            }
            val root = current ?: return@forEach
            if (line.contains("mWindowingMode=freeform") || line.contains("mode=freeform")) {
                root.freeform = true
            }
            val taskMatch = TASK_PATTERN.find(line) ?: return@forEach
            val taskId = taskMatch.groupValues[1].toIntOrNull() ?: return@forEach
            val component = taskMatch.groupValues[2].takeIf { it.isNotBlank() && it != "unknown" }
            val packageName = component?.substringBefore('/')?.takeIf { PACKAGE_PATTERN.matches(it) }
            val bounds = BOUNDS_PATTERN.find(line)?.let { match ->
                val left = match.groupValues[1].toIntOrNull()
                val top = match.groupValues[2].toIntOrNull()
                val right = match.groupValues[3].toIntOrNull()
                val bottom = match.groupValues[4].toIntOrNull()
                if (left != null && top != null && right != null && bottom != null && right > left && bottom > top) {
                    Rect(left, top, right, bottom)
                } else null
            }
            val visible = VISIBLE_PATTERN.find(line)?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull()
            root.tasks += TaskInfo(root.rootTaskId, taskId, packageName, bounds, root.freeform, visible, 0)
        }

        return roots.flatMap { root ->
            val count = root.tasks.size
            root.tasks.map { it.copy(freeform = root.freeform || it.freeform, tasksInRoot = count) }
        }
    }

    fun findTask(raw: String, taskId: Int): TaskInfo? = parse(raw).firstOrNull { it.taskId == taskId }

    fun findFreeformTasks(raw: String, packageName: String): List<TaskInfo> = parse(raw)
        .filter { it.freeform && it.packageName == packageName }
        .sortedByDescending { it.taskId }

    private val ROOT_PATTERN = Regex("^RootTask id=(\\d+)\\b")
    private val TASK_PATTERN = Regex("^\\s*taskId=(\\d+):\\s+([^\\s]+)")
    private val BOUNDS_PATTERN = Regex("bounds=\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")
    private val VISIBLE_PATTERN = Regex("\\bvisible=(true|false)\\b")
    private val PACKAGE_PATTERN = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
}
