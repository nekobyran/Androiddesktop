package io.github.androiddesktop

import android.content.SharedPreferences
import android.widget.LinearLayout

enum class BarReadout(val title: String) {
    Hover("悬停展开"), Icon("仅图标"), Always("图标与文字"), Hidden("隐藏")
}

enum class BarWidget(val title: String, val initial: BarReadout = BarReadout.Hover) {
    Launcher("应用启动器", BarReadout.Hidden),
    Workspace("工作区概览", BarReadout.Icon),
    Tasks("运行中的应用", BarReadout.Icon),
    Media("媒体", BarReadout.Icon),
    Tray("应用通知托盘", BarReadout.Icon),
    Performance("系统性能", BarReadout.Hidden),
    Volume("声音"),
    Microphone("麦克风"),
    Keyboard("键盘布局", BarReadout.Always),
    Network("无线局域网"),
    Bluetooth("蓝牙"),
    Notifications("通知中心"),
    ControlCenter("控制中心", BarReadout.Icon),
    Power("电源菜单", BarReadout.Icon);

    // Old releases wrote Hidden even when the user never touched this switch.
    val preferenceKey get() = if (this == ControlCenter) "bar.controlCenter.mode" else "bar.widget.$name"
}

enum class BarFace(val title: String) {
    Fused("组合胶囊"), Capsule("独立胶囊"), Flat("无底色")
}

data class TopBarWidgets(
    val face: BarFace = BarFace.Fused,
    val modes: Map<BarWidget, BarReadout> = emptyMap(),
) {
    operator fun get(item: BarWidget) = modes[item] ?: item.initial
    fun enabled(item: BarWidget) = get(item) != BarReadout.Hidden

    fun save(editor: SharedPreferences.Editor): SharedPreferences.Editor {
        editor.putString("bar.face", face.name)
        for (item in BarWidget.entries) editor.putString(item.preferenceKey, get(item).name)
        return editor
    }

    companion object {
        fun load(prefs: SharedPreferences): TopBarWidgets {
            val style = prefs.getString("bar.face", null)
            val modes = buildMap {
                for (item in BarWidget.entries) {
                    val name = prefs.getString(item.preferenceKey, null) ?: continue
                    val mode = BarReadout.entries.find { it.name == name } ?: continue
                    if (mode != item.initial) put(item, mode)
                }
            }
            return TopBarWidgets(BarFace.entries.find { it.name == style } ?: BarFace.Fused, modes)
        }
    }
}

internal fun DesktopSettingsPanel.addBarWidgets(parent: LinearLayout, widgets: TopBarWidgets) {
    parent.addView(choiceRow(ui("组件样式"), BarFace.entries, widgets.face, { ui(it.title) }, BarFace.Fused) { face ->
        update { copy(barWidgets = barWidgets.copy(face = face)) }
    })
    for (item in BarWidget.entries) {
        if (item == BarWidget.Launcher || item == BarWidget.Tray) {
            parent.addView(sectionHeader(ui(if (item == BarWidget.Launcher) "左侧组件" else "右侧组件")))
        }
        fun applyMode(mode: BarReadout) {
            update {
                val modes = if (mode == item.initial) barWidgets.modes - item else barWidgets.modes + (item to mode)
                copy(barWidgets = barWidgets.copy(modes = modes))
            }
        }
        if (item.initial == BarReadout.Icon || item.initial == BarReadout.Hidden) {
            parent.addView(toggleRow(ui(item.title), null, widgets.enabled(item), default = item.initial != BarReadout.Hidden) {
                applyMode(if (it) BarReadout.Icon else BarReadout.Hidden)
            })
        } else {
            parent.addView(choiceRow(ui(item.title), BarReadout.entries, widgets[item], { ui(it.title) }, item.initial, onSelected = ::applyMode))
        }
    }
}
