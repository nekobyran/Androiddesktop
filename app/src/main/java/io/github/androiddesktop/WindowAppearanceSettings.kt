package io.github.androiddesktop

import android.view.View
import android.widget.LinearLayout

internal const val WINDOW_DESKTOP = "desktop://backdrop"

internal enum class SurfaceArea(val title: String) {
    Top("顶栏"), Panel("顶栏弹层"), Dock("Dock"), Bottom("底栏"),
    Launcher("启动台"), Start("开始菜单"), Dialog("弹窗"), Startup("启动动画"),
    Title("应用窗口标题栏"), Resize("拉伸触发框"), Selection("桌面选中图标");

    val key get() = "region/" + name
}

internal fun DesktopSettingsPanel.addWindowAppearance(
    parent: LinearLayout, state: DesktopCustomization, apps: List<DesktopApp>,
    pick: () -> Unit, changed: () -> Unit,
) {
    val storage = WindowAppearanceStore(context)
    val gallery = (listOf(WINDOW_DESKTOP, BUILT_IN_WALLPAPER_ID) + state.wallpaperUris)
        .distinct().filterNot { id ->
            val uri = android.net.Uri.parse(id)
            val type = if (uri.scheme == "content") context.contentResolver.getType(uri) else null
            WallpaperSourceKind.of(id, type) == WallpaperSourceKind.Html
        }
    val inherited = mutableListOf<() -> Unit>()
    fun add(key: String, title: String, area: SurfaceArea? = null) {
        val group = PreferenceList(context, nested = true).apply {
            tag = "appearance-" + key
        }
        parent.addView(group)
        val global = key.isEmpty()
        val app = !global && area == null
        fun render() {
            group.removeAllViews()
            var look = if (area == null) storage.resolve(key) else storage.region(area, state)
            val custom = storage.overrides(key)
            lateinit var toggleView: PreferenceRow
            lateinit var resetView: View
            fun refresh(rebuild: Boolean) {
                changed()
                if (rebuild) render()
                if (global) inherited.forEach { it() }
            }
            fun save(next: WindowLook) {
                val imageChanged = look.image != next.image
                look = next
                storage.save(key, next)
                if (!global && area != SurfaceArea.Startup) toggleView.showStatus(ui("独立设置"))
                resetView.visibility = View.VISIBLE
                refresh(imageChanged)
            }
            val status = when {
                global -> ui("未单独设置的应用使用此背景")
                area == SurfaceArea.Startup -> ui("模糊启动动画背景")
                custom -> ui("独立设置")
                app || area == SurfaceArea.Selection -> ui("跟随全局")
                else -> ui("使用区域默认设置")
            }
            val toggle = when (area) {
                SurfaceArea.Dialog -> ui("弹窗背景模糊")
                SurfaceArea.Resize -> ui("模糊拉伸触发框")
                SurfaceArea.Title -> ui("应用窗口标题栏高斯模糊")
                SurfaceArea.Startup -> ui("启动动画背景")
                else -> title + ui("模糊")
            }
            toggleView = toggleRow(toggle, status, look.blur) { save(look.copy(blur = it)) } as PreferenceRow
            group.addView(toggleView)
            val strip = wallpaperSelectionStrip(title + ui("壁纸"), setOf(look.image ?: WINDOW_DESKTOP),
                multiSelect = false, candidates = gallery) { image ->
                save(look.copy(image = image.takeUnless { it == WINDOW_DESKTOP }))
            }
            group.addView(preferenceRow().apply {
                setPadding(0, 0, 0, 0)
                addView(strip, LinearLayout.LayoutParams(-1, -2))
            })
            val label = when {
                global -> ui("全局模糊半径")
                app -> ui("窗口模糊半径")
                area == SurfaceArea.Dock -> ui("Dock 模糊半径")
                area == SurfaceArea.Title -> ui("标题栏模糊半径")
                else -> title + ui("模糊半径")
            }
            group.addView(sliderRow(label, look.radiusDp, 1, 40, " dp") {
                save(look.copy(radiusDp = it))
            })
            val reset = when {
                global -> ui("恢复默认窗口背景")
                app || area == SurfaceArea.Selection -> ui("跟随全局外观")
                else -> ui("恢复区域默认设置")
            }
            resetView = actionRow(reset, title, R.drawable.ic_restore_24) {
                storage.reset(key)
                refresh(true)
            }
            resetView.visibility = if (custom) View.VISIBLE else View.GONE
            group.addView(resetView)
        }
        if (app || area == SurfaceArea.Selection) inherited.add { if (!storage.overrides(key)) render() }
        render()
    }
    parent.addView(actionRow(ui("管理共用壁纸"), ui("添加图片到所有选择栏，不更换桌面壁纸。"),
        R.drawable.ic_add_24, pick))
    add(WindowAppearanceStore.GLOBAL, ui("全局窗口"))
    parent.addView(sectionHeader(ui("各区域模糊")))
    SurfaceArea.entries.forEach { add(it.key, ui(it.title), it) }
    parent.addView(sectionHeader(ui("自有应用背景")))
    val labels = apps.associateTo(linkedMapOf()) { it.packageName to it.label }
    labels.putIfAbsent(STAGE_PACKAGE, ui("台前调度"))
    labels.forEach { (key, title) -> add(key, title) }
    parent.addView(sectionHeader(ui("桌面壁纸")))
}

internal fun DesktopSettingsPanel.addSurfaceMaterials(
    parent: LinearLayout, state: DesktopCustomization, refresh: (String) -> Unit,
) = with(parent) {
    val defaults = DesktopCustomization.Default
    fun surfaceLabel(value: DesktopSurfaceStyle): String = when (value) {
        DesktopSurfaceStyle.Gaussian -> ui("高斯模糊")
        DesktopSurfaceStyle.Acrylic -> ui("亚克力")
        DesktopSurfaceStyle.Liquid -> ui("液态玻璃")
        DesktopSurfaceStyle.Transparent -> ui("透明")
        DesktopSurfaceStyle.Solid -> ui("不透明")
    }
    addView(sectionHeader(ui("区域背景")))
    addView(choiceRow(ui("启动台材质"), DesktopSurfaceStyle.entries, state.launcherSurfaceStyle, ::surfaceLabel, default = defaults.launcherSurfaceStyle) { style ->
        update { copy(launcherSurfaceStyle = style) }
        refresh("启动台材质")
    })
    addView(choiceRow(ui("Dock材质"), DesktopSurfaceStyle.entries, state.dockSurfaceStyle, ::surfaceLabel, default = defaults.dockSurfaceStyle) { style ->
        update { copy(dockSurfaceStyle = style) }
        refresh("Dock材质")
    })
    val opacityRow = sliderRow(ui("Dock透明度"), state.dockOpacityPercent, 12, 100, "%", default = defaults.dockOpacityPercent) { update { copy(dockOpacityPercent = it) } }.apply {
        visibility = if (state.dockSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
    }
    addView(opacityRow)
    if (state.dockSurfaceStyle == DesktopSurfaceStyle.Liquid || state.launcherSurfaceStyle == DesktopSurfaceStyle.Liquid) {
        addStudioSettings(parent, "Dock")
    }
    addView(choiceRow(ui("顶栏材质"), DesktopSurfaceStyle.entries, state.finderSurfaceStyle, ::surfaceLabel, default = defaults.finderSurfaceStyle) { style ->
        update { copy(finderSurfaceStyle = style) }
        refresh("顶栏材质")
    })
    if (state.finderSurfaceStyle == DesktopSurfaceStyle.Liquid) addStudioSettings(parent, "TopBar")
    addView(sliderRow(ui("顶栏透明度"), state.finderOpacityPercent, 20, 100, "%", default = defaults.finderOpacityPercent) {
        update { copy(finderOpacityPercent = it) }
    })
    addView(choiceRow(ui("底栏材质"), DesktopSurfaceStyle.entries, state.bottomBarSurfaceStyle, ::surfaceLabel, default = defaults.bottomBarSurfaceStyle) { style ->
        update { copy(bottomBarSurfaceStyle = style) }
        refresh("底栏材质")
    })
    if (state.bottomBarSurfaceStyle == DesktopSurfaceStyle.Liquid) addStudioSettings(parent, "BottomBar")
    addView(sliderRow(ui("底栏透明度"), state.bottomBarOpacityPercent, 20, 100, "%", default = defaults.bottomBarOpacityPercent) { update { copy(bottomBarOpacityPercent = it) } }.apply {
        visibility = if (state.bottomBarSurfaceStyle == DesktopSurfaceStyle.Solid) View.GONE else View.VISIBLE
    })
}

internal fun LinearLayout.previewRows(next: PanelAppearance) {
    for (i in 0 until childCount) when (val child = getChildAt(i)) {
        is PreferenceRow -> child.applyStyle(next)
        is PreferenceList -> child.previewRows(next)
    }
}

internal fun DesktopSettingsPanel.addTerminalBackground(
    parent: LinearLayout, state: DesktopCustomization,
) = with(parent) {
    addView(sectionHeader(ui("终端背景")))
    addView(sliderRow(ui("终端背景不透明度"), state.terminalBackgroundOpacity, 0, 100, "%", default = DesktopCustomization.Default.terminalBackgroundOpacity) {
        update { copy(terminalBackgroundOpacity = it) }
    })
    addView(toggleRow(ui("模拟透明背景"), ui("开启后终端背景透出桌面壁纸"), state.terminalTransparentBackground, default = DesktopCustomization.Default.terminalTransparentBackground) {
        update { copy(terminalTransparentBackground = it) }
    })
}
