package io.github.androiddesktop

import android.widget.LinearLayout
import android.widget.ScrollView

internal fun DesktopSettingsPanel.showWindowGestures() {
    val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val directions = listOf("向左滑", "向右滑", "向上滑", "向下滑")
    fun populate() {
        body.removeAllViews()
        for (count in 3..4) {
            val fingers = if (count == 3) "三指" else "四指"
            directions.forEachIndexed { direction, label ->
                body.addView(choiceRow(ui(fingers + label), WindowGestureMap.Action.entries,
                    WindowGestureMap.get(context, count, direction), { ui(it.label) }) {
                    WindowGestureMap.set(context, count, direction, it)
                })
            }
        }
        body.addView(actionRow(ui("恢复默认手势"), ui("重置全部八个方向"), R.drawable.ic_refresh_24) {
            WindowGestureMap.reset(context)
            populate()
        })
    }
    populate()
    AppWindowDialog(context).setTitle(ui("自定义窗口手势"))
        .setView(ScrollView(context).apply { addView(body) })
        .setPositiveButton(ui("完成"), null).show()
}
