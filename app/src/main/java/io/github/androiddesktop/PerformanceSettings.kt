package io.github.androiddesktop

import android.content.Context
import android.widget.LinearLayout

internal fun DesktopSettingsPanel.buildPerformancePage(parent: LinearLayout, state: DesktopCustomization) {
    with(parent) {
        addView(sectionHeader(ui("窗口调度")))
        addView(toggleRow(ui("高帧率（90 / 120 Hz）"), ui("优先选择设备支持的最高刷新率"), state.highRefreshRate, default = DesktopCustomization.Default.highRefreshRate) { update { copy(highRefreshRate = it) } })
        addView(sliderRow(ui("托管窗口失焦帧率（5–60）"), state.unfocusedWindowFps, 5, 60, " fps", default = DesktopCustomization.Default.unfocusedWindowFps) { update { copy(unfocusedWindowFps = it) } })
        addView(sliderRow(ui("失焦多久后限帧（0–180）"), state.unfocusedWindowDelaySeconds, 0, 180, ui(" 秒"), default = DesktopCustomization.Default.unfocusedWindowDelaySeconds) { update { copy(unfocusedWindowDelaySeconds = it) } })
        addView(sliderRow(ui("最小化后释放编码器（0–60）"), state.minimizedWindowReleaseSeconds, 0, 60, ui(" 秒"), default = DesktopCustomization.Default.minimizedWindowReleaseSeconds) { update { copy(minimizedWindowReleaseSeconds = it) } })
        addView(sectionHeader(ui("壁纸")))
        addView(toggleRow(ui("视频壁纸跟随片源帧率"), ui("开启后仅网页壁纸应用下方帧率限制，关闭后视频也限帧"),
            state.wallpaperVideoNativeRate, default = true) { enabled ->
            update { copy(wallpaperVideoNativeRate = enabled) }
        })
        addView(sliderRow(ui("壁纸目标帧率"), state.wallpaperTargetFps, 1, 120, " fps", default = DesktopCustomization.Default.wallpaperTargetFps) {
            update { copy(wallpaperTargetFps = it) }
        })
        addView(toggleRow(ui("壁纸抗锯齿"), ui("关闭后位图更锐利，边缘锯齿更明显"), state.wallpaperAntiAlias, default = DesktopCustomization.Default.wallpaperAntiAlias) {
            update { copy(wallpaperAntiAlias = it) }
        })
        addView(actionRow(ui("全局背景与模糊"), ui("背景模糊、全局窗口模糊与启动动画背景")) {
            openPage(DesktopSettingsPanel.Category.Appearance.name, "全局背景与模糊")
        })
        addView(sectionHeader(ui("后台任务")))
        addView(toggleRow(ui("定时刷新后台预览"), ui("悬停后台内置窗口的 Dock 图标时，持续更新预览画面"), state.dockMinimizeLiveRefresh, default = DesktopCustomization.Default.dockMinimizeLiveRefresh) { update { copy(dockMinimizeLiveRefresh = it) } })
        addView(sliderRow(ui("等待最小化窗口动画渲染帧数"), state.dockMinimizeFrameWait, 0, 6, ui(" 帧"), default = DesktopCustomization.Default.dockMinimizeFrameWait) { update { copy(dockMinimizeFrameWait = it) } })
        val indexPrefs = context.getSharedPreferences("androiddesktop.customization.v1", Context.MODE_PRIVATE)
        addView(toggleRow(ui("后台文件索引"), ui("底栏搜索应用和文件。只索引可访问的文件名，不读取内容。关闭后清空索引，改用实时搜索。"),
            indexPrefs.getBoolean("file_index_enabled", true), default = true) { enabled ->
            indexPrefs.edit().putBoolean("file_index_enabled", enabled).apply()
        })
        addView(actionRow(ui("资源采样"), ui("系统状态与诊断")) {
            openPage(DesktopSettingsPanel.Category.Diagnostics.name, "资源采样")
        })
    }
}
