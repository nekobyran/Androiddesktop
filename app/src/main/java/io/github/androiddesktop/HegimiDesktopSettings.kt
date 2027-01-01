package io.github.androiddesktop

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import org.json.JSONArray
import org.json.JSONObject

internal class HegimiDesktopSettings(private val context: Context) {
    companion object {
        private const val GET = "desktop_settings_get"
        private const val SET = "desktop_settings_set"
        private val hosts = WeakHashMap<Context, WeakReference<MainActivity.DesktopHost>>()

        fun attach(host: MainActivity.DesktopHost) {
            hosts[host.hostActivity] = WeakReference(host)
        }
    }

    private class Field(
        val schema: JSONObject,
        val read: (DesktopCustomization) -> Any,
        val write: (DesktopCustomization, Any) -> DesktopCustomization,
    )

    private fun flag(
        read: (DesktopCustomization) -> Boolean,
        write: DesktopCustomization.(Boolean) -> DesktopCustomization,
    ) = Field(JSONObject().put("type", "boolean"), read) { state, value ->
        require(value is Boolean) { "需要布尔值" }
        state.write(value)
    }

    private fun number(
        range: IntRange,
        read: (DesktopCustomization) -> Int,
        write: DesktopCustomization.(Int) -> DesktopCustomization,
    ) = number(range, 1, read, write)

    private fun number(
        range: IntRange,
        step: Int,
        read: (DesktopCustomization) -> Int,
        write: DesktopCustomization.(Int) -> DesktopCustomization,
    ) = Field(JSONObject().put("type", "integer").put("minimum", range.first).put("maximum", range.last).put("multipleOf", step), read) { state, value ->
        require(value is Number && value.toInt() in range && value.toDouble() == value.toInt().toDouble()) {
            "需要 ${range.first} 到 ${range.last} 之间的整数"
        }
        require((value.toInt() - range.first) % step == 0) { "步长应为 $step" }
        state.write(value.toInt())
    }

    private fun <E : Enum<E>> choice(
        options: List<E>,
        read: (DesktopCustomization) -> E,
        write: DesktopCustomization.(E) -> DesktopCustomization,
    ): Field {
        val names = options.map { it.name }
        val schema = JSONObject().put("type", "string").put("enum", JSONArray(names))
        return Field(schema, { read(it).name }) { state, value ->
            val option = options.firstOrNull { it.name == value }
                ?: throw IllegalArgumentException("允许值为 ${names.joinToString()}")
            state.write(option)
        }
    }

    private fun color(
        read: (DesktopCustomization) -> Int,
        write: DesktopCustomization.(Int) -> DesktopCustomization,
    ) = Field(JSONObject().put("type", "string").put("pattern", "^#?[0-9a-fA-F]{6}$"),
        { "#%06X".format(read(it) and 0xffffff) }) { state, value ->
        val hex = (value as? String)?.removePrefix("#")
        require(hex != null && hex.matches(Regex("[0-9a-fA-F]{6}"))) { "需要六位 RGB 颜色" }
        state.write(hex.toInt(16) or (0xff shl 24))
    }

    private fun DesktopCustomization.withRotation(enabled: Boolean): DesktopCustomization {
        val candidates = wallpaperChoices()
        val kept = wallpaperRotationUris.filter { it in candidates }
        return copy(
            wallpaperMode = if (enabled) DesktopWallpaperMode.Local else wallpaperMode,
            wallpaperRotationEnabled = enabled,
            wallpaperRotationUris = if (enabled && kept.isEmpty()) candidates else kept,
        )
    }

    private fun DesktopCustomization.withDayNight(enabled: Boolean): DesktopCustomization {
        val candidates = wallpaperChoices()
        val base = wallpaperRotationUris.filter { it in candidates }.ifEmpty { candidates }
        fun subset(ids: List<String>) = ids.filter { it in candidates }.ifEmpty { if (enabled) base else emptyList() }
        return copy(
            wallpaperMode = if (enabled) DesktopWallpaperMode.Local else wallpaperMode,
            wallpaperDayNightEnabled = enabled,
            wallpaperDayUris = subset(wallpaperDayUris),
            wallpaperNightUris = subset(wallpaperNightUris),
        )
    }

    private fun fontFields() = buildMap<String, Field> {
        fun fontOption(key: String, options: List<String>, read: (DesktopFonts) -> String, write: DesktopFonts.(String) -> DesktopFonts) {
            val schema = JSONObject().put("type", "string").put("enum", JSONArray(options))
            put("fonts.$key", Field(schema, { read(it.fonts) }) { state, value ->
                require(value is String && value in options) { "字体选项无效" }
                state.copy(fonts = state.fonts.write(value))
            })
        }
        fontOption("hinting", listOf("default", "enabled", "none"), { it.hinting }) { copy(hinting = it) }
        fontOption("weight", listOf("regular", "medium"), { it.weight }) { copy(weight = it) }
        DesktopFontRole.entries.forEach { role ->
            put("fonts.${role.key}", Field(JSONObject().put("type", "string").put("description", "内置字体或已安装的字体名称"),
                { it.fonts.family(role) }) { state, value ->
                require(value is String && DesktopTypography.available(value)) { "字体不可用" }
                state.copy(fonts = state.fonts.change(role, value))
            })
        }
    }

    private fun cornerFields() = DesktopCorner.entries.associate { corner ->
        "corners.${corner.name}" to choice(CornerAction.entries, { it.corners[corner] ?: corner.defaultAction }) {
            copy(corners = corners + (corner to it))
        }
    }

    private fun desktopFields() = linkedMapOf(
        "displayMode" to choice(DesktopDisplayMode.entries, { it.displayMode }) { copy(displayMode = it) },
        "interfaceLanguage" to choice(DesktopLanguage.entries, { it.interfaceLanguage }) { copy(interfaceLanguage = it) },
        "androidLaunchStyle" to choice(AndroidAppLaunchStyle.entries, { it.androidLaunchStyle }) { copy(androidLaunchStyle = it) },
        "superKeyStyle" to choice(SuperKeyStyle.entries, { it.superKeyStyle }) { copy(superKeyStyle = it) },
        "desktopColumns" to number(3..24, { it.desktopColumns }) { copy(desktopColumns = it) },
        "desktopRows" to number(3..24, { it.desktopRows }) { copy(desktopRows = it) },
        "keepScreenOn" to flag({ it.keepScreenOn }) { copy(keepScreenOn = it) },
        "hideSystemStatusBar" to flag({ it.hideSystemStatusBar }) { copy(hideSystemStatusBar = it) },
        "lockLandscape" to flag({ it.lockLandscape }) { copy(lockLandscape = it) },
        "highRefreshRate" to flag({ it.highRefreshRate }) { copy(highRefreshRate = it) },
        "workbenchEnabled" to flag({ it.workbenchEnabled }) { copy(workbenchEnabled = it) },
        "desktopCardsEnabled" to flag({ it.desktopCardsEnabled }) { copy(desktopCardsEnabled = it) },
        "doubleClickOpen" to flag({ it.doubleClickOpen }) { copy(doubleClickOpen = it) },
        "resourceSampling" to flag({ it.resourceSampling }) { copy(resourceSampling = it) },
    )

    private fun windowsFields() = linkedMapOf(
        "windowRoute" to choice(DesktopWindowRoute.entries, { it.windowRoute }) { copy(windowRoute = it) },
        "privilegeChannel" to choice(DesktopPrivilegeChannel.entries, { it.privilegeChannel }) { copy(privilegeChannel = it) },
        "windowMode" to choice(DesktopWindowMode.entries, { it.windowMode }) { copy(windowMode = it) },
        "windowOpenAnimation" to choice(DesktopWindowTransitionStyle.entries, { it.windowOpenAnimation }) { copy(windowOpenAnimation = it) },
        "windowCloseAnimation" to choice(DesktopWindowTransitionStyle.entries, { it.windowCloseAnimation }) { copy(windowCloseAnimation = it) },
        "windowRestoreAnimation" to choice(DesktopWindowRestoreStyle.entries, { it.windowRestoreAnimation }) { copy(windowRestoreAnimation = it) },
        "windowChromeStyle" to choice(DesktopWindowChromeStyle.entries, { it.windowChromeStyle }) { copy(windowChromeStyle = it) },
        "windowTitleBarHeightDp" to number(32..72, { it.windowTitleBarHeightDp }) { copy(windowTitleBarHeightDp = it) },
        "windowTitleBarBlurEnabled" to flag({ it.windowTitleBarBlurEnabled }) { copy(windowTitleBarBlurEnabled = it) },
        "windowTitleBarBlurRadiusDp" to number(4..32, { it.windowTitleBarBlurRadiusDp }) { copy(windowTitleBarBlurRadiusDp = it) },
        "windowTitleBarReflectionEnabled" to flag({ it.windowTitleBarReflectionEnabled }) { copy(windowTitleBarReflectionEnabled = it) },
        "unfocusedWindowFps" to number(5..60, { it.unfocusedWindowFps }) { copy(unfocusedWindowFps = it) },
        "unfocusedWindowDelaySeconds" to number(0..180, { it.unfocusedWindowDelaySeconds }) { copy(unfocusedWindowDelaySeconds = it) },
        "minimizedWindowReleaseSeconds" to number(0..60, { it.minimizedWindowReleaseSeconds }) { copy(minimizedWindowReleaseSeconds = it) },
        "windowSnappingEnabled" to flag({ it.windowSnappingEnabled }) { copy(windowSnappingEnabled = it) },
        "windowPinEnabled" to flag({ it.windowPinEnabled }) { copy(windowPinEnabled = it) },
        "windowAspectRatioEnabled" to flag({ it.windowAspectRatioEnabled }) { copy(windowAspectRatioEnabled = it) },
        "windowInteractiveResizePreview" to flag({ it.windowInteractiveResizePreview }) { copy(windowInteractiveResizePreview = it) },
        "windowDensityPreservedOnExpansion" to flag({ it.windowDensityPreservedOnExpansion }) { copy(windowDensityPreservedOnExpansion = it) },
        "windowFastDragTranslation" to flag({ it.windowFastDragTranslation }) { copy(windowFastDragTranslation = it) },
        "fastWindowRestore" to flag({ it.fastWindowRestore }) { copy(fastWindowRestore = it) },
        "windowTransitionStyle" to choice(DesktopWindowTransitionStyle.entries, { it.windowTransitionStyle }) { copy(windowTransitionStyle = it) },
        "chromeLaunchStyle" to choice(DesktopChromeLaunchStyle.entries, { it.chromeLaunchStyle }) { copy(chromeLaunchStyle = it) },
    )

    private fun appearanceFields() = linkedMapOf(
        "themeMode" to choice(DesktopThemeMode.entries, { it.themeMode }) { copy(themeMode = it) },
        "lockStyle" to choice(DesktopLockStyle.entries, { it.lockStyle }) { copy(lockStyle = it) },
        "colorSource" to choice(DesktopColorSource.entries, { it.colorSource }) { copy(colorSource = it) },
        "colorScheme" to choice(DesktopColorScheme.entries, { it.colorScheme }) { copy(colorScheme = it) },
        "customColorSeedArgb" to color({ it.customColorSeedArgb }) { copy(customColorSeedArgb = it, colorSource = DesktopColorSource.Custom) },
        "contentOnlyIcons" to flag({ it.contentOnlyIcons }) { copy(contentOnlyIcons = it) },
        "monochromeIcons" to flag({ it.monochromeIcons }) { copy(monochromeIcons = it) },
        "iconTheme" to Field(JSONObject().put("type", "string").put("description", "已安装的图标包名，空字符串恢复系统图标"), { it.iconTheme }) { state, value ->
            require(value is String && (value.isEmpty() || IconThemeCatalog.installed(context).any { it.packageName == value })) { "未找到已安装的图标包" }
            state.copy(iconTheme = value)
        },
    )

    private fun surfacesFields() = linkedMapOf(
        "surfaces.contrast" to number(5..100, 5, { it.surfaces.contrast }) { copy(surfaces = surfaces.copy(contrast = it)) },
        "surfaces.roundness" to number(0..200, 10, { it.surfaces.roundness }) { copy(surfaces = surfaces.copy(roundness = it)) },
        "surfaces.borders" to flag({ it.surfaces.borders }) { copy(surfaces = surfaces.copy(borders = it)) },
        "surfaces.borderOpacity" to number(0..100, 5, { it.surfaces.borderOpacity }) { copy(surfaces = surfaces.copy(borderOpacity = it)) },
        "surfaces.backgroundOpacity" to number(0..100, { it.surfaces.backgroundOpacity }) { copy(surfaces = surfaces.copy(backgroundOpacity = it)) },
        "surfaces.blurEnabled" to flag({ it.surfaces.blurEnabled }) { copy(surfaces = surfaces.copy(blurEnabled = it)) },
        "surfaces.wallpaperOnly" to flag({ it.surfaces.wallpaperOnly }) { copy(surfaces = surfaces.copy(wallpaperOnly = it)) },
    )

    private fun cursorFields() = linkedMapOf(
        "cursor.theme" to choice(CursorStyle.entries, { it.cursor.theme }) { copy(cursor = cursor.copy(theme = it)) },
        "cursor.size" to number(12..128, { it.cursor.size }) { copy(cursor = cursor.copy(size = it)) },
        "cursor.hideWhenTyping" to flag({ it.cursor.hideWhenTyping }) { copy(cursor = cursor.copy(hideWhenTyping = it)) },
        "cursor.hideAfterMs" to number(0..5000, 100, { it.cursor.hideAfterMs }) { copy(cursor = cursor.copy(hideAfterMs = it)) },
    )

    private fun tabStyleFields() = linkedMapOf(
        "tabStyle.enabled" to flag({ it.tabStyle.enabled }) { copy(tabStyle = tabStyle.copy(enabled = it)) },
        "tabStyle.hideSingle" to flag({ it.tabStyle.hideSingle }) { copy(tabStyle = tabStyle.copy(hideSingle = it)) },
        "tabStyle.within" to flag({ it.tabStyle.within }) { copy(tabStyle = tabStyle.copy(within = it)) },
        "tabStyle.edge" to choice(TabEdge.entries, { it.tabStyle.edge }) { copy(tabStyle = tabStyle.copy(edge = it)) },
        "tabStyle.width" to number(1..16, { it.tabStyle.width }) { copy(tabStyle = tabStyle.copy(width = it)) },
        "tabStyle.gap" to number(-16..24, { it.tabStyle.gap }) { copy(tabStyle = tabStyle.copy(gap = it)) },
        "tabStyle.length" to number(0..200, { it.tabStyle.length }) { copy(tabStyle = tabStyle.copy(length = it)) },
        "tabStyle.spacing" to number(0..24, { it.tabStyle.spacing }) { copy(tabStyle = tabStyle.copy(spacing = it)) },
        "tabStyle.radius" to number(0..16, { it.tabStyle.radius }) { copy(tabStyle = tabStyle.copy(radius = it)) },
    )

    private fun columnLayoutFields() = linkedMapOf(
        "columnLayout.gap" to number(0..NiriColumnLayout.MAX_GAP, { it.columnLayout.gap }) { copy(columnLayout = columnLayout.copy(gap = it)) },
        "columnLayout.center" to choice(ColumnCenter.entries, { it.columnLayout.center }) { copy(columnLayout = columnLayout.copy(center = it)) },
        "columnLayout.single" to flag({ it.columnLayout.single }) { copy(columnLayout = columnLayout.copy(single = it)) },
        "columnLayout.tabbed" to flag({ it.columnLayout.tabbed }) { copy(columnLayout = columnLayout.copy(tabbed = it)) },
    )

    private fun pointerFocusFields() = linkedMapOf(
        "pointerFocus.enabled" to flag({ it.pointerFocus.enabled }) { copy(pointerFocus = pointerFocus.copy(enabled = it)) },
        "pointerFocus.limited" to flag({ it.pointerFocus.limited }) { copy(pointerFocus = pointerFocus.copy(limited = it)) },
        "pointerFocus.percent" to number(0..100, { it.pointerFocus.percent }) { copy(pointerFocus = pointerFocus.copy(percent = it)) },
    )

    private fun focusRingFields() = linkedMapOf(
        "focusRing.enabled" to flag({ it.focusRing.enabled }) { copy(focusRing = focusRing.copy(enabled = it)) },
        "focusRing.width" to number(1..16, { it.focusRing.width }) { copy(focusRing = focusRing.copy(width = it)) },
        "focusRing.palette" to choice(FocusRingPalette.entries, { it.focusRing.palette }) { copy(focusRing = focusRing.copy(palette = it)) },
        "focusRing.gradient" to flag({ it.focusRing.gradient }) { copy(focusRing = focusRing.copy(gradient = it)) },
        "focusRing.angle" to number(0..360, { it.focusRing.angle }) { copy(focusRing = focusRing.copy(angle = it)) },
        "focusRing.workspace" to flag({ it.focusRing.workspace }) { copy(focusRing = focusRing.copy(workspace = it)) },
        "focusRing.active" to color({ it.focusRing.active }) { copy(focusRing = focusRing.copy(active = it, palette = FocusRingPalette.Custom)) },
        "focusRing.inactive" to color({ it.focusRing.inactive }) { copy(focusRing = focusRing.copy(inactive = it, palette = FocusRingPalette.Custom)) },
        "focusRing.end" to color({ it.focusRing.end }) { copy(focusRing = focusRing.copy(end = it, palette = FocusRingPalette.Custom)) },
    )

    private fun resizeTriggerFields() = linkedMapOf(
        "resizeTrigger.widthDp" to number(WindowResizeTrigger.MIN_DP..WindowResizeTrigger.MAX_DP, { it.resizeTrigger.widthDp }) { copy(resizeTrigger = resizeTrigger.copy(widthDp = it)) },
        "resizeTrigger.visible" to flag({ it.resizeTrigger.visible }) { copy(resizeTrigger = resizeTrigger.copy(visible = it)) },
        "resizeTrigger.blur" to flag({ it.resizeTrigger.blur }) { copy(resizeTrigger = resizeTrigger.copy(blur = it)) },
    )

    private fun tiledDragFields() = linkedMapOf(
        "tiledDrag.enabled" to flag({ it.tiledDrag.enabled }) { copy(tiledDrag = tiledDrag.copy(enabled = it)) },
        "tiledDrag.hint" to flag({ it.tiledDrag.hint }) { copy(tiledDrag = tiledDrag.copy(hint = it)) },
        "tiledDrag.edge" to number(0..120, { it.tiledDrag.edge }) { copy(tiledDrag = tiledDrag.copy(edge = it)) },
        "tiledDrag.delay" to number(0..1000, 10, { it.tiledDrag.delay }) { copy(tiledDrag = tiledDrag.copy(delay = it)) },
        "tiledDrag.speed" to number(100..4000, 50, { it.tiledDrag.speed }) { copy(tiledDrag = tiledDrag.copy(speed = it)) },
        "tiledDrag.workspaceEdge" to number(0..160, { it.tiledDrag.workspaceEdge }) { copy(tiledDrag = tiledDrag.copy(workspaceEdge = it)) },
        "tiledDrag.workspaceDelay" to number(0..1000, 10, { it.tiledDrag.workspaceDelay }) { copy(tiledDrag = tiledDrag.copy(workspaceDelay = it)) },
        "tiledDrag.workspaceSpeed" to number(100..4000, 50, { it.tiledDrag.workspaceSpeed }) { copy(tiledDrag = tiledDrag.copy(workspaceSpeed = it)) },
        "tiledDrag.keepOverview" to flag({ it.tiledDrag.keepOverview }) { copy(tiledDrag = tiledDrag.copy(keepOverview = it)) },
    )

    private fun DesktopCustomization.wallpaperChoices() = (listOf(BUILT_IN_WALLPAPER_ID) + wallpaperUris).distinct()

    private fun wallpaperSubset(
        read: (DesktopCustomization) -> List<String>,
        write: DesktopCustomization.(List<String>) -> DesktopCustomization,
    ) = Field(
        JSONObject().put("type", "array").put("items", JSONObject().put("type", "integer").put("minimum", 0))
            .put("description", "已导入壁纸的索引列表，0 为内置壁纸，更新时切换为本地来源"),
        { state ->
            val options = state.wallpaperChoices()
            JSONArray(read(state).map { options.indexOf(it) }.filter { it >= 0 })
        },
    ) { state, value ->
        require(value is JSONArray) { "需要壁纸索引数组" }
        val options = state.wallpaperChoices()
        val selected = (0 until value.length()).map { index ->
            val item = value.get(index)
            require(item is Number && item.toDouble() == item.toInt().toDouble() && item.toInt() in options.indices) {
                "壁纸索引必须在 0 到 ${options.lastIndex} 之间"
            }
            options[item.toInt()]
        }
        state.copy(wallpaperMode = DesktopWallpaperMode.Local).write(selected.distinct())
    }

    private fun wallpaperFields() = linkedMapOf(
        "wallpaperColorSeedArgb" to color({ it.wallpaperColorSeedArgb }) { copy(wallpaperColorSeedArgb = it) },
        "wallpaperIndex" to Field(
            JSONObject().put("type", "integer").put("minimum", 0)
                .put("description", "0 为内置壁纸，正数为已导入壁纸。选择后关闭轮换和昼夜切换，远程来源返回 null"),
            { state ->
                when (state.wallpaperMode) {
                    DesktopWallpaperMode.BuiltIn -> 0
                    DesktopWallpaperMode.Remote -> JSONObject.NULL
                    DesktopWallpaperMode.Local -> state.wallpaperChoices().indexOf(state.wallpaperActiveUri)
                        .takeIf { it >= 0 } ?: if (state.wallpaperUris.isEmpty()) 0 else 1
                }
            },
        ) { state, value ->
            val options = state.wallpaperChoices()
            require(value is Number && value.toDouble() == value.toInt().toDouble() && value.toInt() in options.indices) {
                "壁纸索引必须在 0 到 ${options.lastIndex} 之间"
            }
            state.copy(
                wallpaperMode = if (value.toInt() == 0) DesktopWallpaperMode.BuiltIn else DesktopWallpaperMode.Local,
                wallpaperActiveUri = options[value.toInt()],
                wallpaperRotationEnabled = false,
                wallpaperDayNightEnabled = false,
            )
        },
        "wallpaperRotationIndices" to wallpaperSubset({ it.wallpaperRotationUris }) { copy(wallpaperRotationUris = it) },
        "wallpaperDayIndices" to wallpaperSubset({ it.wallpaperDayUris }) { copy(wallpaperDayUris = it) },
        "wallpaperNightIndices" to wallpaperSubset({ it.wallpaperNightUris }) { copy(wallpaperNightUris = it) },
        "wallpaperRefreshMinutes" to number(1..1440, { it.wallpaperRefreshMinutes }) { copy(wallpaperRefreshMinutes = it) },
        "wallpaperCrossfadeMs" to number(0..5000, 50, { it.wallpaperCrossfadeMs }) { copy(wallpaperCrossfadeMs = it) },
        "wallpaperRotationEnabled" to flag({ it.wallpaperRotationEnabled }) { withRotation(it) },
        "wallpaperDayNightEnabled" to flag({ it.wallpaperDayNightEnabled }) { withDayNight(it) },
        "wallpaperDayStartHour" to number(0..23, { it.wallpaperDayStartHour }) { copy(wallpaperDayStartHour = it) },
        "wallpaperNightStartHour" to number(0..23, { it.wallpaperNightStartHour }) { copy(wallpaperNightStartHour = it) },
        "wallpaperVideoNativeRate" to flag({ it.wallpaperVideoNativeRate }) { copy(wallpaperVideoNativeRate = it) },
        "wallpaperTargetFps" to number(1..120, { it.wallpaperTargetFps }) { copy(wallpaperTargetFps = it) },
        "wallpaperAntiAlias" to flag({ it.wallpaperAntiAlias }) { copy(wallpaperAntiAlias = it) },
        "wallpaperBlurRadiusDp" to number(0..40, { it.wallpaperBlurRadiusDp }) { copy(wallpaperBlurRadiusDp = it) },
        "wallpaperScaleMode" to choice(WallpaperScaleMode.entries, { it.wallpaperScaleMode }) { copy(wallpaperScaleMode = it) },
    )

    private fun wallpaperTransitionsFields() = linkedMapOf(
        "wallpaperTransitions.effect" to choice(PaperEffect.entries, { it.wallpaperTransitions.effect }) { copy(wallpaperTransitions = wallpaperTransitions.copy(effect = it)) },
        "wallpaperTransitions.easing" to choice(PaperEasing.entries, { it.wallpaperTransitions.easing }) { copy(wallpaperTransitions = wallpaperTransitions.copy(easing = it)) },
        "wallpaperTransitions.curve" to Field(
            JSONObject().put("type", "string").put("description", "用逗号分隔贝塞尔控制点 x1,y1,x2,y2"),
            { it.wallpaperTransitions.curve.encode() },
        ) { state, value ->
            val curve = requireNotNull(WallpaperBezier.parse(value as? String)) { "曲线无效" }
            state.copy(wallpaperTransitions = state.wallpaperTransitions.copy(curve = curve))
        },
        "wallpaperTransitions.included" to Field(
            JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")
                .put("enum", JSONArray(PaperEffect.pool.map { it.name }))).put("description", "传空数组恢复全部随机效果"),
            { state -> JSONArray(state.wallpaperTransitions.included.map { it.name }) },
        ) { state, value ->
            require(value is JSONArray) { "需要效果名称数组" }
            val included = (0 until value.length()).map { index ->
                requireNotNull(PaperEffect.pool.find { it.name == value.get(index) }) { "随机转场效果无效" }
            }.toSet().ifEmpty { PaperEffect.pool.toSet() }
            state.copy(wallpaperTransitions = state.wallpaperTransitions.copy(included = included))
        },
    )

    private fun launcherFields() = linkedMapOf(
        "launcherPresentation" to choice(DesktopLauncherPresentation.entries, { it.launcherPresentation }) { copy(launcherPresentation = it) },
        "launcherLayoutMode" to choice(DesktopLauncherLayoutMode.entries, { it.launcherLayoutMode }) { copy(launcherLayoutMode = it) },
        "launcherColumns" to number(3..12, { it.launcherColumns }) { copy(launcherColumns = it) },
        "launcherRows" to number(2..8, { it.launcherRows }) { copy(launcherRows = it) },
        "launcherIconSizeDp" to number(40..124, { it.launcherIconSizeDp }) { copy(launcherIconSizeDp = it) },
        "launcherShowLabels" to flag({ it.launcherShowLabels }) { copy(launcherShowLabels = it) },
        "launcherScrollBlurSuspensionEnabled" to flag({ it.launcherScrollBlurSuspensionEnabled }) { copy(launcherScrollBlurSuspensionEnabled = it) },

        "launcherBlurRadiusDp" to number(8..40, { it.launcherBlurRadiusDp }) { copy(launcherBlurRadiusDp = it) },
        "launcherWindowWidthDp" to number(420..1600, { it.launcherWindowWidthDp }) { copy(launcherWindowWidthDp = it) },
        "launcherWindowHeightDp" to number(320..1200, { it.launcherWindowHeightDp }) { copy(launcherWindowHeightDp = it) },
        "launcherSurfaceStyle" to choice(DesktopSurfaceStyle.entries, { it.launcherSurfaceStyle }) { copy(launcherSurfaceStyle = it) },
    )

    private fun dockFields() = linkedMapOf(
        "dockDirection" to choice(DesktopBarDirection.entries, { it.dockDirection }) { copy(dockDirection = it) },
        "dockSurfaceStyle" to choice(DesktopSurfaceStyle.entries, { it.dockSurfaceStyle }) { copy(dockSurfaceStyle = it) },
        "dockSizePercent" to number(70..150, { it.dockSizePercent }) { copy(dockSizePercent = it) },
        "dockOpacityPercent" to number(12..100, { it.dockOpacityPercent }) { copy(dockOpacityPercent = it) },
        "dockBlurRadiusDp" to number(4..40, { it.dockBlurRadiusDp }) { copy(dockBlurRadiusDp = it) },
        "dockOffsetDp" to number(0..48, { it.dockOffsetDp }) { copy(dockOffsetDp = it) },
        "dockHoverStyle" to choice(DesktopDockHoverStyle.entries, { it.dockHoverStyle }) { copy(dockHoverStyle = it) },
        "dockHoverScalePercent" to number(100..240, { it.dockHoverScalePercent }) { copy(dockHoverScalePercent = it) },
        "dockHoverRadiusPercent" to number(100..500, { it.dockHoverRadiusPercent }) { copy(dockHoverRadiusPercent = it) },
        "dockHoverLiftPercent" to number(0..60, { it.dockHoverLiftPercent }) { copy(dockHoverLiftPercent = it) },
        "dockHoverGlowPercent" to number(0..100, { it.dockHoverGlowPercent }) { copy(dockHoverGlowPercent = it) },
        "dockHoverAnimationMs" to number(0..240, { it.dockHoverAnimationMs }) { copy(dockHoverAnimationMs = it) },
        "dockSeparatorThicknessDp" to number(1..4, { it.dockSeparatorThicknessDp }) { copy(dockSeparatorThicknessDp = it) },
        "dockSeparatorLengthPercent" to number(30..100, { it.dockSeparatorLengthPercent }) { copy(dockSeparatorLengthPercent = it) },
        "dockSeparatorOpacityPercent" to number(0..100, { it.dockSeparatorOpacityPercent }) { copy(dockSeparatorOpacityPercent = it) },
        "dockSeparatorMarginDp" to number(0..24, { it.dockSeparatorMarginDp }) { copy(dockSeparatorMarginDp = it) },
        "dockIconSpacingDp" to number(0..48, { it.dockIconSpacingDp }) { copy(dockIconSpacingDp = it) },
        "dockEdgeMarginDp" to number(0..120, { it.dockEdgeMarginDp }) { copy(dockEdgeMarginDp = it) },
        "dockIconSizeDp" to number(24..96, { it.dockIconSizeDp }) { copy(dockIconSizeDp = it) },
        "dockIconScaledSizeDp" to number(48..180, { it.dockIconScaledSizeDp }) { copy(dockIconScaledSizeDp = it) },
        "dockIconGlowPercent" to number(0..100, { it.dockIconGlowPercent }) { copy(dockIconGlowPercent = it) },
        "dockIconBackgroundGlowPercent" to number(0..100, { it.dockIconBackgroundGlowPercent }) { copy(dockIconBackgroundGlowPercent = it) },
        "dockIconBackgroundGlowColorRgb" to number(0..0xffffff, { it.dockIconBackgroundGlowColorRgb }) { copy(dockIconBackgroundGlowColorRgb = it) },
        "dockReflectionPercent" to number(0..90, { it.dockReflectionPercent }) { copy(dockReflectionPercent = it) },
        "dockReflectionGapDp" to number(0..12, { it.dockReflectionGapDp }) { copy(dockReflectionGapDp = it) },
        "dockIdleDelayMs" to number(0..8000, { it.dockIdleDelayMs }) { copy(dockIdleDelayMs = it) },
        "dockPreviewWidthDp" to number(96..320, { it.dockPreviewWidthDp }) { copy(dockPreviewWidthDp = it) },
        "dockPreviewHeightDp" to number(64..240, { it.dockPreviewHeightDp }) { copy(dockPreviewHeightDp = it) },
        "dockPreviewRadiusDp" to number(0..28, { it.dockPreviewRadiusDp }) { copy(dockPreviewRadiusDp = it) },
        "dockPreviewAnimationMs" to number(0..480, { it.dockPreviewAnimationMs }) { copy(dockPreviewAnimationMs = it) },
        "dockMinimizeToDock" to flag({ it.dockMinimizeToDock }) { copy(dockMinimizeToDock = it) },
        "dockMinimizeAnimationEnabled" to flag({ it.dockMinimizeAnimationEnabled }) { copy(dockMinimizeAnimationEnabled = it) },
        "dockMinimizeShiftSlow" to flag({ it.dockMinimizeShiftSlow }) { copy(dockMinimizeShiftSlow = it) },
        "dockMinimizeToAppIcon" to flag({ it.dockMinimizeToAppIcon }) { copy(dockMinimizeToAppIcon = it) },
        "dockMinimizeLiveRefresh" to flag({ it.dockMinimizeLiveRefresh }) { copy(dockMinimizeLiveRefresh = it) },
        "dockMinimizeEffect" to choice(DesktopDockMinimizeEffect.entries, { it.dockMinimizeEffect }) { copy(dockMinimizeEffect = it) },
        "dockMinimizeAnimationSpeedPercent" to number(25..300, { it.dockMinimizeAnimationSpeedPercent }) { copy(dockMinimizeAnimationSpeedPercent = it) },
        "dockMinimizeFrameWait" to number(0..6, { it.dockMinimizeFrameWait }) { copy(dockMinimizeFrameWait = it) },
        "dockMinimizeIconOffsetDp" to number(0..320, { it.dockMinimizeIconOffsetDp }) { copy(dockMinimizeIconOffsetDp = it) },
        "dockEnabled" to flag({ it.dockEnabled }) { copy(dockEnabled = it) },
        "autoHideDock" to flag({ it.autoHideDock }) { copy(autoHideDock = it) },
    )

    private fun topBarFields() = linkedMapOf(
        "finderEnabled" to flag({ it.finderEnabled }) { copy(finderEnabled = it) },
        "finderHeightDp" to number(56..72, { it.finderHeightDp }) { copy(finderHeightDp = it) },
        "finderCornerRadiusDp" to number(8..32, { it.finderCornerRadiusDp }) { copy(finderCornerRadiusDp = it) },
        "finderConnectedRadiusDp" to number(0..40, { it.finderConnectedRadiusDp }) { copy(finderConnectedRadiusDp = it) },
        "finderSectionGapDp" to number(0..32, { it.finderSectionGapDp }) { copy(finderSectionGapDp = it) },
        "finderSideInsetDp" to number(0..32, { it.finderSideInsetDp }) { copy(finderSideInsetDp = it) },
        "finderBlurRadiusDp" to number(4..40, { it.finderBlurRadiusDp }) { copy(finderBlurRadiusDp = it) },
        "finderOpacityPercent" to number(20..100, { it.finderOpacityPercent }) { copy(finderOpacityPercent = it) },
        "finderSurfaceStyle" to choice(DesktopSurfaceStyle.entries, { it.finderSurfaceStyle }) { copy(finderSurfaceStyle = it) },
        "finderLayoutStyle" to choice(DesktopTopBarLayoutStyle.entries, { it.finderLayoutStyle }) { copy(finderLayoutStyle = it) },
        "finderShowDate" to flag({ it.finderShowDate }) { copy(finderShowDate = it) },
        "finderShowLunar" to flag({ it.finderShowLunar }) { copy(finderShowLunar = it) },
        "finderShowSeconds" to flag({ it.finderShowSeconds }) { copy(finderShowSeconds = it) },
        "finderShowBattery" to flag({ it.finderShowBattery }) { copy(finderShowBattery = it) },
        "finderShowCoreStatus" to flag({ it.finderShowCoreStatus }) { copy(finderShowCoreStatus = it) },
        "finderIslandAllowlistEnabled" to flag({ it.finderIslandAllowlistEnabled }) { copy(finderIslandAllowlistEnabled = it) },
        "clockFormat" to choice(DesktopClockMode.entries, { it.clockFormat }) { copy(clockFormat = it) },
        "barWidgets.face" to choice(BarFace.entries, { it.barWidgets.face }) { copy(barWidgets = barWidgets.copy(face = it)) },
    ).apply {
        for (widget in BarWidget.entries) {
            put("barWidgets.${widget.name}", choice(BarReadout.entries, { it.barWidgets[widget] }) { mode ->
                val modes = if (mode == widget.initial) barWidgets.modes - widget else barWidgets.modes + (widget to mode)
                copy(barWidgets = barWidgets.copy(modes = modes))
            })
        }
    }

    private fun workspaceFields() = linkedMapOf(
        "workspaceGestures" to flag({ it.workspaceGestures }) { copy(workspaceGestures = it) },
        "followWorkspaceMove" to flag({ it.followWorkspaceMove }) { copy(followWorkspaceMove = it) },
        "workspaceAboveFirst" to flag({ it.workspaceAboveFirst }) { copy(workspaceAboveFirst = it) },
        "workspaceAutoReturn" to flag({ it.workspaceAutoReturn }) { copy(workspaceAutoReturn = it) },
    )

    private fun DesktopCustomization.overviewImages() = wallpaperChoices().withIndex()
        .filter { WallpaperSourceKind.of(it.value) == WallpaperSourceKind.Image }
        .associate { it.index to it.value }

    private fun Map<Int, String>.image(value: Any): String {
        require(value is Number && value.toDouble() == value.toInt().toDouble()) { "概览图片索引必须是整数" }
        return requireNotNull(get(value.toInt())) { "请选择已导入的图片索引，可用索引为 $keys" }
    }

    private fun readScreens(state: DesktopCustomization): JSONObject {
        val result = JSONObject()
        val images = state.overviewImages()
        for ((key, screen) in state.overviewPaper.screens) {
            val item = JSONObject()
            screen.source?.let { source ->
                item.put("imageIndex", images.entries.firstOrNull { it.value == source }?.key ?: JSONObject.NULL)
            }
            screen.scale?.let { item.put("scale", it.name) }
            result.put(key, item)
        }
        return result
    }

    private fun writeScreens(state: DesktopCustomization, value: Any): DesktopCustomization {
        require(value is JSONObject && value.length() > 0) { "请按显示器键提供概览设置" }
        var paper = state.overviewPaper
        val displays = OverviewDisplays(context).choices(paper)
        val images = state.overviewImages()
        for (key in value.keys()) {
            require(key.isNotEmpty() && key in displays) { "未知显示器 $key" }
            if (value.isNull(key)) {
                paper = paper.copy(screens = paper.screens - key)
                continue
            }
            val patch = requireNotNull(value.optJSONObject(key)) { "显示器设置应为对象或 null" }
            require(patch.length() > 0 && patch.keys().asSequence().all { it == "imageIndex" || it == "scale" }) {
                "显示器设置只接受 imageIndex 和 scale"
            }
            val image = if (patch.has("imageIndex")) images.image(patch.get("imageIndex")) else null
            val mode = if (patch.has("scale")) {
                requireNotNull(WallpaperScaleMode.entries.find { it.name == patch.get("scale") }) { "无效的概览缩放方式" }
            } else null
            paper = paper.choose(key, image, mode)
        }
        return state.copy(overviewPaper = paper)
    }

    private fun overviewPaperFields() = linkedMapOf(
        "overviewPaper.imageIndex" to Field(
            JSONObject().put("type", "integer").put("description", "沿用桌面壁纸索引，仅限图片。关闭 follow 后生效"),
            { state -> state.overviewImages().entries.firstOrNull { it.value == state.overviewPaper.source }?.key ?: JSONObject.NULL },
        ) { state, value ->
            state.copy(overviewPaper = state.overviewPaper.choose("", image = state.overviewImages().image(value)))
        },
        "overviewPaper.screens" to Field(
            JSONObject().put("type", "object").put("description",
                "按显示器键局部更新 imageIndex 或 scale，该键传 null 恢复全局设置。开启 perDisplay 后生效"),
            ::readScreens,
            ::writeScreens,
        ),
        "overviewPaper.enabled" to flag({ it.overviewPaper.enabled }) { copy(overviewPaper = overviewPaper.copy(enabled = it)) },
        "overviewPaper.follow" to flag({ it.overviewPaper.follow }) { copy(overviewPaper = overviewPaper.copy(follow = it)) },
        "overviewPaper.scale" to choice(WallpaperScaleMode.entries, { it.overviewPaper.scale }) { copy(overviewPaper = overviewPaper.copy(scale = it)) },
        "overviewPaper.blur" to number(0..100, { it.overviewPaper.blur }) { copy(overviewPaper = overviewPaper.copy(blur = it)) },
        "overviewPaper.dim" to number(0..100, { it.overviewPaper.dim }) { copy(overviewPaper = overviewPaper.copy(dim = it)) },
        "overviewPaper.saturation" to number(0..200, { it.overviewPaper.saturation }) { copy(overviewPaper = overviewPaper.copy(saturation = it)) },
        "overviewPaper.contrast" to number(50..200, { it.overviewPaper.contrast }) { copy(overviewPaper = overviewPaper.copy(contrast = it)) },
        "overviewPaper.perDisplay" to flag({ it.overviewPaper.perDisplay }) { copy(overviewPaper = overviewPaper.copy(perDisplay = it)) },
        "overviewPaper.effect" to choice(PaperEffect.entries, { it.overviewPaper.effect }) { copy(overviewPaper = overviewPaper.copy(effect = it)) },
    )

    private fun bottomBarFields() = linkedMapOf(
        "bottomBarEnabled" to flag({ it.bottomBarEnabled }) { copy(bottomBarEnabled = it) },
        "bottomBarDirection" to choice(DesktopBarDirection.entries, { it.bottomBarDirection }) { copy(bottomBarDirection = it) },
        "bottomBarSizePercent" to number(75..140, { it.bottomBarSizePercent }) { copy(bottomBarSizePercent = it) },
        "bottomBarOpacityPercent" to number(20..100, { it.bottomBarOpacityPercent }) { copy(bottomBarOpacityPercent = it) },
        "bottomBarSurfaceStyle" to choice(DesktopSurfaceStyle.entries, { it.bottomBarSurfaceStyle }) { copy(bottomBarSurfaceStyle = it) },
        "bottomBarLayoutStyle" to choice(DesktopBottomBarLayoutStyle.entries, { it.bottomBarLayoutStyle }) { copy(bottomBarLayoutStyle = it) },
        "bottomBarBottomGapDp" to number(0..64, { it.bottomBarBottomGapDp }) { copy(bottomBarBottomGapDp = it) },
        "bottomBarShowClock" to flag({ it.bottomBarShowClock }) { copy(bottomBarShowClock = it) },
        "bottomBarShowSystemInfo" to flag({ it.bottomBarShowSystemInfo }) { copy(bottomBarShowSystemInfo = it) },
        "bottomBarShowRunningApps" to flag({ it.bottomBarShowRunningApps }) { copy(bottomBarShowRunningApps = it) },
        "startMenuStyle" to choice(DesktopStartMenuStyle.entries, { it.startMenuStyle }) { copy(startMenuStyle = it) },
    )

    private fun terminalFields() = linkedMapOf(
        "terminalBackgroundOpacity" to number(0..100, { it.terminalBackgroundOpacity }) { copy(terminalBackgroundOpacity = it) },
        "terminalFontSizeSp" to number(8..28, { it.terminalFontSizeSp }) { copy(terminalFontSizeSp = it) },
        "terminalTransparentBackground" to flag({ it.terminalTransparentBackground }) { copy(terminalTransparentBackground = it) },
    )

    private val categories by lazy {
        linkedMapOf(
            "desktop" to desktopFields(),
            "windows" to windowsFields(),
            "appearance" to appearanceFields(),
            "surfaces" to surfacesFields(),
            "cursor" to cursorFields(),
            "tabStyle" to tabStyleFields(),
            "columnLayout" to columnLayoutFields(),
            "pointerFocus" to pointerFocusFields(),
            "focusRing" to focusRingFields(),
            "resizeTrigger" to resizeTriggerFields(),
            "tiledDrag" to tiledDragFields(),
            "wallpaper" to wallpaperFields(),
            "wallpaperTransitions" to wallpaperTransitionsFields(),
            "launcher" to launcherFields(),
            "dock" to dockFields(),
            "topBar" to topBarFields(),
            "workspace" to workspaceFields(),
            "overviewPaper" to overviewPaperFields(),
            "bottomBar" to bottomBarFields(),
            "terminal" to terminalFields(),
            "fonts" to fontFields(),
            "corners" to cornerFields(),
        )
    }
    private val fields by lazy { categories.values.flatMap { it.entries }.associate { it.toPair() } }
    private val minimumSdk = mapOf(
        "colorScheme" to Build.VERSION_CODES.R,
        "surfaces.wallpaperOnly" to Build.VERSION_CODES.S,
        "overviewPaper.blur" to Build.VERSION_CODES.S,
    )
    private val common = listOf(
        "displayMode", "androidLaunchStyle", "themeMode", "windowMode",
        "clockFormat", "dockDirection", "dockSizePercent", "dockOpacityPercent",
        "desktopColumns", "desktopRows", "launcherColumns", "launcherRows",
        "launcherShowLabels", "launcherScrollBlurSuspensionEnabled", "dockEnabled", "autoHideDock", "finderEnabled",
        "finderShowSeconds", "finderShowBattery", "keepScreenOn", "hideSystemStatusBar",
        "lockLandscape", "highRefreshRate", "monochromeIcons", "contentOnlyIcons", "doubleClickOpen",
        "workspaceGestures",
    )

    fun handles(name: String) = name == GET || name == SET

    fun definitions(all: JSONArray) {
        fun add(name: String, description: String, properties: JSONObject) {
            val parameters = JSONObject().put("type", "object").put("properties", properties)
                .put("additionalProperties", false)
            val function = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
            all.put(JSONObject().put("type", "function").put("function", function))
        }
        add(GET, "默认读取常用值及分类。传 category 只读该分类，metadata=true 同时返回类型、范围和默认值。嵌套字段使用带点的完整键名。",
            JSONObject().put("category", JSONObject().put("type", "string").put("enum", JSONArray(categories.keys)))
                .put("metadata", JSONObject().put("type", "boolean")))
        val properties = JSONObject()
        common.forEach { properties.put(it, fields.getValue(it).schema) }
        properties.put("changes", JSONObject().put("type", "object")
            .put("description", "按 desktop_settings_get 所列键名和值提交局部更新，例如 {\"cursor.size\":32}"))
        add(SET, "常用字段可直接传，其他字段放在 changes 对象内。displayMode 为 Android 时停止桌面会话，Desktop 可能触发系统授权提示。返回保存后的值。", properties)
    }

    private fun query(args: JSONObject, state: DesktopCustomization): JSONObject {
        require(args.keys().asSequence().all { it == "category" || it == "metadata" }) { "仅支持 category 和 metadata" }
        val category = if (args.has("category")) args.get("category") else null
        val metadata = if (args.has("metadata")) args.get("metadata") else false
        require(metadata is Boolean) { "metadata 需要布尔值" }
        val selected = if (category == null) common.associateWith { fields.getValue(it) }
            else requireNotNull((category as? String)?.let { categories[it] }) { "未知分类，可用分类为 ${categories.keys}" }
        val result = JSONObject()
        if (category == null) result.put("categories", JSONArray(categories.keys))
        val specs = JSONObject()
        for ((key, field) in selected) {
            result.put(key, field.read(state))
            if (metadata) {
                val spec = JSONObject(field.schema.toString()).put("default", field.read(DesktopCustomization.Default))
                minimumSdk[key]?.let { sdk ->
                    spec.put("minimumSdk", sdk).put("readOnly", Build.VERSION.SDK_INT < sdk)
                }
                if (key == "finderHeightDp") spec.put("description", "桌面核心会将低于 56 dp 的高度归一为 56 dp")
                if (key == "finderSurfaceStyle") spec.put("description", "Gaussian 与圆角 24、透明度 88 同时使用会触发旧配置迁移")
                if (key == "customColorSeedArgb") spec.put("description", "设置后颜色来源切换为 Custom")
                if (key == "focusRing.palette") spec.put("description", "修改焦点环颜色会切换为 Custom")
                if (key == "wallpaperIndex") spec.put("maximum", state.wallpaperChoices().lastIndex)
                if (key == "overviewPaper.imageIndex") spec.put("enum", JSONArray(state.overviewImages().keys))
                if (key == "overviewPaper.screens") {
                    val displays = OverviewDisplays(context).choices(state.overviewPaper).filter { it.isNotEmpty() }
                    spec.put("propertyNames", JSONObject().put("enum", JSONArray(displays)))
                    val properties = JSONObject()
                        .put("imageIndex", JSONObject().put("enum", JSONArray(state.overviewImages().keys)))
                        .put("scale", JSONObject().put("enum", JSONArray(WallpaperScaleMode.entries.map { it.name })))
                    spec.put("additionalProperties", JSONObject().put("type", JSONArray(listOf("object", "null")))
                        .put("properties", properties).put("minProperties", 1).put("additionalProperties", false))
                    spec.put("minProperties", 1)
                }
                if (key.endsWith("Indices")) spec.getJSONObject("items").put("maximum", state.wallpaperChoices().lastIndex)
                if (key.startsWith("fonts.") && !spec.has("enum")) spec.put("enum", JSONArray(DesktopTypography.options))
                if (key == "iconTheme") spec.put("enum", JSONArray(listOf("") + IconThemeCatalog.installed(context).map { it.packageName }))
                specs.put(key, spec)
            }
        }
        if (metadata) result.put("metadata", specs)
        return result
    }

    private fun changes(args: JSONObject): Map<String, Any> {
        val edits = linkedMapOf<String, Any>()
        for (key in args.keys()) {
            if (key != "changes") edits[key] = args.get(key)
        }
        if (args.has("changes")) {
            val nested = requireNotNull(args.optJSONObject("changes")) { "changes 需要对象" }
            for (key in nested.keys()) {
                require(key !in edits) { "重复设置 $key" }
                edits[key] = nested.get(key)
            }
        }
        require(edits.isNotEmpty()) { "写入至少需要一个设置项" }
        require(edits.keys.all { it in fields }) { "未知桌面设置项 ${edits.keys - fields.keys}" }
        for ((key, sdk) in minimumSdk) {
            require(key !in edits || Build.VERSION.SDK_INT >= sdk) { "$key 需要 Android API $sdk 或更高版本" }
        }
        if ("customColorSeedArgb" in edits && "colorSource" in edits) {
            require(edits["colorSource"] == DesktopColorSource.Custom.name) { "自定义种子色需要 Custom 颜色来源" }
        }
        if ("focusRing.palette" in edits && listOf("focusRing.active", "focusRing.inactive", "focusRing.end").any { it in edits }) {
            require(edits["focusRing.palette"] == FocusRingPalette.Custom.name) { "自定义焦点环颜色需要 Custom 调色板" }
        }
        return edits
    }

    fun invoke(name: String, args: JSONObject): String {
        val owner = Thread.currentThread()
        val task = FutureTask {
            HegimiWaitTools.checkActive(owner)
            require(handles(name)) { "未知桌面设置工具" }
            val host = checkNotNull(hosts[context]?.get()) { "桌面宿主已不可用" }
            check(!host.hostActivity.isFinishing && !host.hostActivity.isDestroyed) { "桌面宿主正在关闭" }
            val store = host.customizationStore
            val current = store.load()
            if (name == GET) return@FutureTask query(args, current).toString()
            val edits = changes(args)
            var next = current
            for ((key, field) in fields) {
                val value = edits[key] ?: continue
                next = try {
                    val changed = field.write(next, value)
                    if (changed.displayMode != next.displayMode) store.load(changed.displayMode) else changed
                } catch (error: IllegalArgumentException) {
                    throw IllegalArgumentException("$key ${error.message}", error)
                }
            }
            if (next != current) {
                // DesktopCustomizationStore.load migrates this exact legacy combination.
                require(next.finderCornerRadiusDp != 24 || next.finderOpacityPercent != 88 ||
                    next.finderSurfaceStyle != DesktopSurfaceStyle.Gaussian) {
                    "顶栏圆角 24、透明度 88 和 Gaussian 的组合会被迁移为默认值，请更改其中一项"
                }
                HegimiWaitTools.checkActive(owner)
                if (current.displayMode == DesktopDisplayMode.Desktop && next.displayMode != current.displayMode) {
                    DesktopSessionService.stop(context)
                }
                store.save(next)
                next = store.load()
                host.notifyHegimiSettingsChanged(next)
                if (current.resourceSampling != next.resourceSampling) {
                    ShellSession.record(if (next.resourceSampling) ShellEvent.SamplingOn else ShellEvent.SamplingOff)
                }
            }
            val result = JSONObject()
            fields.forEach { (key, field) ->
                val linked = key == "focusRing.palette" || key == "colorSource" ||
                    key == "wallpaperRotationEnabled" || key == "wallpaperDayNightEnabled" || key == "wallpaperIndex"
                if (key in common || key in edits || linked && field.read(current) != field.read(next)) {
                    result.put(key, field.read(next))
                }
            }
            result.toString()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) task.run()
        else Handler(Looper.getMainLooper()).post(task)
        return try {
            task.get()
        } catch (error: ExecutionException) {
            val cause = error.cause
            if (cause is InterruptedException) throw cause
            "错误：${cause?.message ?: error.message}"
        } finally {
            task.cancel(false)
        }
    }
}
