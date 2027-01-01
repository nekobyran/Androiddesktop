package io.github.androiddesktop

import android.view.View
import android.widget.LinearLayout
import eightbitlab.com.blurview.GlassDial
import eightbitlab.com.blurview.GlassScope
import eightbitlab.com.blurview.StudioProfile

/** Dock and Launchpad share the Dock profile. A global override never rewrites local values. */
internal fun DesktopSettingsPanel.addStudioSettings(parent: LinearLayout, component: String) {
    val scope = GlassScope.valueOf(component)
    val prefs = StudioProfile.prefs(context)
    val controls = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    fun build() {
        controls.removeAllViews()
        val global = prefs.getBoolean(StudioProfile.OVERRIDE, true)
        if (scope == GlassScope.Global || global) {
            controls.addView(toggleRow(ui("所有组件使用全局玻璃参数"), ui("关闭后恢复每个组件原来的参数"), global, true) {
                prefs.edit().putBoolean(StudioProfile.OVERRIDE, it).apply()
                build()
            })
        }
        if (global && scope != GlassScope.Global) return
        val sections = mapOf(
            GlassDial.Thickness to "折射与色散",
            GlassDial.Red to "玻璃着色",
            GlassDial.Blur to "背景取样",
            GlassDial.Angle to "镜面高光",
            GlassDial.Fresnel to "菲涅耳反射",
            GlassDial.DarkEdge to "边缘明暗",
            GlassDial.Shadow to "玻璃阴影",
        )
        val groups = sections.keys.toList()
        for (dial in GlassDial.entries) {
            sections[dial]?.let { title ->
                val end = groups.getOrNull(groups.indexOf(dial) + 1)?.ordinal ?: GlassDial.entries.size
                val heading = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                heading.addView(sectionHeader(ui(title)), LinearLayout.LayoutParams(0, -2, 1f))
                heading.addView(resetControl(ui(title), true) {
                    val editor = prefs.edit()
                    for (index in dial.ordinal until end) editor.remove(GlassDial.entries[index].key(scope))
                    editor.apply()
                    build()
                })
                controls.addView(heading)
            }
            val current = dial.read(prefs, scope)
            fun commit(value: Int) {
                if (dial.read(prefs, scope) == value) StudioProfile.preview(scope, dial, value)
                else prefs.edit().putInt(dial.key(scope), value).apply()
            }
            val row = if (dial == GlassDial.BlurEdge) {
                toggleRow(ui(dial.label), null, current == 1, true) { commit(if (it) 1 else 0) }
            } else sliderRow(ui(dial.label), current, dial.minimum, dial.maximum, dial.unit,
                default = dial.initial, preview = { StudioProfile.preview(scope, dial, it) },
                formatValue = dial::format, onValueCommitted = ::commit)
            controls.addView(row)
        }
        controls.addView(actionRow(ui("恢复玻璃默认值"), ui("仅重置这组玻璃参数")) {
            val editor = prefs.edit()
            for (dial in GlassDial.entries) editor.remove(dial.key(scope))
            editor.apply()
            build()
        })
    }
    val description = when (scope) {
        GlassScope.Global -> "可统一覆盖各组件的液态玻璃设置"
        GlassScope.Dock -> "Dock 与启动台共用此组参数"
        else -> "调整折射、模糊、高光、暗边和阴影"
    }
    parent.addView(actionRow(ui("液态玻璃参数"), ui(description)) {
        if (controls.visibility == View.VISIBLE) controls.visibility = View.GONE
        else {
            build()
            controls.visibility = View.VISIBLE
        }
    })
    parent.addView(controls)
}
