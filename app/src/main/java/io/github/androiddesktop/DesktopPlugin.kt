package io.github.androiddesktop

/** Built-in modules use the same preferences as their own settings pages. */
internal enum class DesktopPlugin(val title: String) {
    TopBar("顶栏"),
    Dock("Dock"),
    BottomBar("底栏"),
    Cards("桌面卡片"),
    Workbench("领航工作台"),
    Tiling("niri 滚动平铺");

    fun enabled(value: DesktopCustomization) = when (this) {
        TopBar -> value.finderEnabled
        Dock -> value.activeDockEnabled
        BottomBar -> value.bottomBarEnabled
        Cards -> value.desktopCardsEnabled
        Workbench -> value.workbenchEnabled
        Tiling -> value.windowMode == DesktopWindowMode.Rules
    }

    fun change(value: DesktopCustomization, enabled: Boolean) = when (this) {
        TopBar -> value.copy(finderEnabled = enabled)
        Dock -> value.withActiveDock(enabled)
        BottomBar -> value.copy(bottomBarEnabled = enabled)
        Cards -> value.copy(desktopCardsEnabled = enabled)
        Workbench -> value.copy(workbenchEnabled = enabled)
        Tiling -> value.copy(windowMode = if (enabled) DesktopWindowMode.Rules else DesktopWindowMode.Freeform)
    }

    // Preserve user content, notification lists, saved workspace names and widget positions.
    fun reset(value: DesktopCustomization): DesktopCustomization {
        val defaults = DesktopCustomization.Default
        return when (this) {
            TopBar -> value.copy(
                finderEnabled = defaults.finderEnabled,
                finderHeightDp = defaults.finderHeightDp,
                finderCornerRadiusDp = defaults.finderCornerRadiusDp,
                finderConnectedRadiusDp = defaults.finderConnectedRadiusDp,
                finderSectionGapDp = defaults.finderSectionGapDp,
                finderSideInsetDp = defaults.finderSideInsetDp,
                finderBlurRadiusDp = defaults.finderBlurRadiusDp,
                finderOpacityPercent = defaults.finderOpacityPercent,
                finderSurfaceStyle = defaults.finderSurfaceStyle,
                barWidgets = defaults.barWidgets,
                finderLayoutStyle = defaults.finderLayoutStyle,
                finderShowDate = defaults.finderShowDate,
                finderShowLunar = defaults.finderShowLunar,
                finderShowSeconds = defaults.finderShowSeconds,
                finderShowBattery = defaults.finderShowBattery,
                finderShowCoreStatus = defaults.finderShowCoreStatus,
                finderIslandAllowlistEnabled = defaults.finderIslandAllowlistEnabled,
            )
            Dock -> value.copy(
                dockDirection = defaults.dockDirection,
                dockSurfaceStyle = defaults.dockSurfaceStyle,
                dockSizePercent = defaults.dockSizePercent,
                dockOpacityPercent = defaults.dockOpacityPercent,
                dockBlurRadiusDp = defaults.dockBlurRadiusDp,
                dockOffsetDp = defaults.dockOffsetDp,
                dockHoverStyle = defaults.dockHoverStyle,
                dockHoverScalePercent = defaults.dockHoverScalePercent,
                dockHoverRadiusPercent = defaults.dockHoverRadiusPercent,
                dockHoverLiftPercent = defaults.dockHoverLiftPercent,
                dockHoverGlowPercent = defaults.dockHoverGlowPercent,
                dockHoverAnimationMs = defaults.dockHoverAnimationMs,
                dockSeparatorThicknessDp = defaults.dockSeparatorThicknessDp,
                dockSeparatorLengthPercent = defaults.dockSeparatorLengthPercent,
                dockSeparatorOpacityPercent = defaults.dockSeparatorOpacityPercent,
                dockSeparatorMarginDp = defaults.dockSeparatorMarginDp,
                dockIconSpacingDp = defaults.dockIconSpacingDp,
                dockEdgeMarginDp = defaults.dockEdgeMarginDp,
                dockIconSizeDp = defaults.dockIconSizeDp,
                dockIconScaledSizeDp = defaults.dockIconScaledSizeDp,
                dockIconGlowPercent = defaults.dockIconGlowPercent,
                dockIconBackgroundGlowPercent = defaults.dockIconBackgroundGlowPercent,
                dockIconBackgroundGlowColorRgb = defaults.dockIconBackgroundGlowColorRgb,
                dockReflectionPercent = defaults.dockReflectionPercent,
                dockReflectionGapDp = defaults.dockReflectionGapDp,
                dockIdleDelayMs = defaults.dockIdleDelayMs,
                dockPreviewWidthDp = defaults.dockPreviewWidthDp,
                dockPreviewHeightDp = defaults.dockPreviewHeightDp,
                dockPreviewRadiusDp = defaults.dockPreviewRadiusDp,
                dockPreviewAnimationMs = defaults.dockPreviewAnimationMs,
                dockMinimizeToDock = defaults.dockMinimizeToDock,
                dockMinimizeAnimationEnabled = defaults.dockMinimizeAnimationEnabled,
                dockMinimizeShiftSlow = defaults.dockMinimizeShiftSlow,
                dockMinimizeToAppIcon = defaults.dockMinimizeToAppIcon,
                dockMinimizeLiveRefresh = defaults.dockMinimizeLiveRefresh,
                dockMinimizeEffect = defaults.dockMinimizeEffect,
                dockMinimizeAnimationSpeedPercent = defaults.dockMinimizeAnimationSpeedPercent,
                dockMinimizeFrameWait = defaults.dockMinimizeFrameWait,
                dockMinimizeIconOffsetDp = defaults.dockMinimizeIconOffsetDp,
                dockEnabled = defaults.dockEnabled,
                mobileDockEnabled = defaults.mobileDockEnabled,
                autoHideDock = defaults.autoHideDock,
            )
            BottomBar -> value.copy(
                bottomBarEnabled = defaults.bottomBarEnabled,
                bottomBarDirection = defaults.bottomBarDirection,
                bottomBarSizePercent = defaults.bottomBarSizePercent,
                bottomBarOpacityPercent = defaults.bottomBarOpacityPercent,
                bottomBarSurfaceStyle = defaults.bottomBarSurfaceStyle,
                bottomBarLayoutStyle = defaults.bottomBarLayoutStyle,
                bottomBarBottomGapDp = defaults.bottomBarBottomGapDp,
                bottomBarShowClock = defaults.bottomBarShowClock,
                bottomBarShowSystemInfo = defaults.bottomBarShowSystemInfo,
                bottomBarShowRunningApps = defaults.bottomBarShowRunningApps,
                startMenuStyle = defaults.startMenuStyle,
            )
            Cards, Workbench -> change(value, enabled(defaults))
            Tiling -> value.copy(
                windowMode = defaults.windowMode,
                tabStyle = defaults.tabStyle,
                columnLayout = defaults.columnLayout,
                pointerFocus = defaults.pointerFocus,
                focusRing = defaults.focusRing,
                tiledDrag = defaults.tiledDrag,
                workspaceGestures = defaults.workspaceGestures,
                followWorkspaceMove = defaults.followWorkspaceMove,
                workspaceAboveFirst = defaults.workspaceAboveFirst,
                workspaceAutoReturn = defaults.workspaceAutoReturn,
            )
        }
    }
}
