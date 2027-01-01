package io.github.androiddesktop

import android.os.Build
import android.view.View
import android.widget.LinearLayout

internal const val WINDOW_DESKTOP = "desktop://backdrop"

internal fun DesktopSettingsPanel.addWindowAppearance(
    parent: LinearLayout, state: DesktopCustomization, apps: List<DesktopApp>,
    initial: String, select: (String) -> Unit, pick: () -> Unit, changed: () -> Unit,
) {
    val storage = WindowAppearanceStore(context)
    val labels = linkedMapOf(WindowAppearanceStore.GLOBAL to ui("全局（含桌面选中图标）"))
    apps.forEach { labels[it.packageName] = it.label }
    labels.putIfAbsent(STAGE_PACKAGE, ui("台前调度"))
    val group = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val gallery = (listOf(WINDOW_DESKTOP, BUILT_IN_WALLPAPER_ID) + state.wallpaperUris).distinct()
    fun render(key: String) {
        select(key)
        group.removeAllViews()
        var look = storage.resolve(key)
        fun save(next: WindowLook) {
            look = next
            storage.save(key, next)
            changed()
        }
        group.addView(choiceRow(ui("设置应用"), labels.keys.toList(), key, { labels.getValue(it) },
            description = ui("每个应用可独立设置，未单独设置的应用跟随全局。"), searchable = true,
        ) { render(it) })
        group.addView(wallpaperSelectionStrip(ui("窗口背景"), setOf(look.image ?: WINDOW_DESKTOP),
            multiSelect = false, candidates = gallery) { image ->
            save(look.copy(image = image.takeUnless { it == WINDOW_DESKTOP }))
            render(key)
        })
        group.addView(actionRow(ui("管理共用壁纸"), ui("新增的壁纸会出现在每个应用的背景栏中。"),
            R.drawable.ic_add_24, pick))
        group.addView(toggleRow(ui("模糊窗口背景"), ui("未选择壁纸时模糊下方桌面。"), look.blur, true) {
            save(look.copy(blur = it))
        })
        group.addView(sliderRow(ui(if (key.isEmpty()) "全局模糊半径" else "窗口模糊半径"), look.radiusDp, 1, 40, " dp", 22) {
            save(look.copy(radiusDp = it))
        })
        group.addView(actionRow(if (key.isEmpty()) ui("恢复默认窗口背景") else ui("跟随全局外观"),
            labels.getValue(key), R.drawable.ic_restore_24) {
            storage.reset(key)
            changed()
            render(key)
        })
    }
    parent.addView(sectionHeader(ui("自有应用背景")))
    parent.addView(group)
    render(initial.takeIf { it in labels } ?: WindowAppearanceStore.GLOBAL)
    parent.addView(toggleRow(ui("弹窗背景模糊"), ui("弹窗不使用独立壁纸。"), storage.dialogBlur(), true) {
        storage.setDialogBlur(it)
        changed()
    })
}

internal fun DesktopSettingsPanel.addBlurControls(parent: LinearLayout, state: DesktopCustomization) = with(parent) {
    val defaults = DesktopCustomization.Default
    addView(sectionHeader(ui("各区域模糊")))
    addView(sliderRow(ui("顶栏模糊半径"), state.finderBlurRadiusDp, 4, 40, " dp", defaults.finderBlurRadiusDp) {
        update { copy(finderBlurRadiusDp = it) }
    })
    addView(sliderRow(ui("Dock 模糊半径"), state.dockBlurRadiusDp, 4, 40, " dp", defaults.dockBlurRadiusDp) {
        update { copy(dockBlurRadiusDp = it) }
    })
    addView(sliderRow(ui("启动台模糊半径"), state.launcherBlurRadiusDp, 8, 40, " dp", defaults.launcherBlurRadiusDp) {
        update { copy(launcherBlurRadiusDp = it) }
    })
    addView(toggleRow(ui("应用窗口标题栏高斯模糊"), null, state.windowTitleBarBlurEnabled, defaults.windowTitleBarBlurEnabled) {
        update { copy(windowTitleBarBlurEnabled = it) }
    })
    addView(sliderRow(ui("标题栏模糊半径"), state.windowTitleBarBlurRadiusDp, 4, 32, " dp", defaults.windowTitleBarBlurRadiusDp) {
        update { copy(windowTitleBarBlurRadiusDp = it) }
    })
    addView(toggleRow(ui("模糊拉伸触发框"), null, state.resizeTrigger.blur, defaults.resizeTrigger.blur) {
        update { copy(resizeTrigger = resizeTrigger.copy(blur = it)) }
    })
    if (Build.VERSION.SDK_INT >= 31) {
        addView(sliderRow(ui("壁纸模糊半径"), state.wallpaperBlurRadiusDp, 0, 40, " dp", defaults.wallpaperBlurRadiusDp) {
            update { copy(wallpaperBlurRadiusDp = it) }
        })
        addView(sliderRow(ui("概览壁纸模糊"), state.overviewPaper.blur, 0, 100, "%", defaults.overviewPaper.blur) {
            update { copy(overviewPaper = overviewPaper.copy(blur = it)) }
        })
    }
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
