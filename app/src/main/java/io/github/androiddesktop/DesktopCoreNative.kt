package io.github.androiddesktop

import android.graphics.Rect
import android.graphics.RectF

/** Thin JNI bridge to deterministic desktop layout/paging/motion logic owned by Rust. */
object DesktopCoreNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic
                private external fun dockGenieMeshDimensions(
        sourceLeft: Float,
        sourceTop: Float,
        sourceRight: Float,
        sourceBottom: Float,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
    ): Long

    @JvmStatic
    private external fun dockGenieMeshVertices(
        sourceLeft: Float,
        sourceTop: Float,
        sourceRight: Float,
        sourceBottom: Float,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
        progress: Float,
    ): FloatArray

    @JvmStatic
    private external fun ruleLayout(
        count: Int,
        focusIndex: Int,
        workspaceWidth: Int,
        workspaceHeight: Int,
        gap: Int,
        columnWidthPercent: Int,
    ): IntArray

    @JvmStatic
        external fun dockInteractionLayout(
        count: Int,
        pointerCell: Float,
        cellSizePx: Float,
        style: Int,
        maxScalePercent: Int,
        radiusPercent: Int,
        liftPercent: Int,
        glowPercent: Int,
    ): FloatArray

    @JvmStatic
    external fun pageCount(total: Int, rows: Int, columns: Int): Int

    @JvmStatic
    private external fun pageRange(total: Int, rows: Int, columns: Int, page: Int): Long

    @JvmStatic
    external fun desktopItemsTransition(
        stateJson: String,
        action: Int,
        id: String,
        title: String,
        packageName: String,
        parentFolderId: String,
        value0: Int,
        value1: Int,
        value2: Int,
        value3: Int,
    ): String
        @JvmStatic
        external fun desktopItemIds(stateJson: String): Array<String>

    @JvmStatic
    external fun desktopItemTitles(stateJson: String): Array<String>

    @JvmStatic
    external fun desktopItemPackages(stateJson: String): Array<String>

    @JvmStatic
    external fun desktopItemParents(stateJson: String): Array<String>

    @JvmStatic
    external fun desktopItemData(stateJson: String): IntArray

    @JvmStatic
    external fun desktopWidgetsNormalize(stateJson: String): String


        @JvmStatic
    external fun desktopWidgetIds(stateJson: String): LongArray

    @JvmStatic
    external fun desktopWidgetData(stateJson: String): IntArray

    @JvmStatic
    external fun desktopWidgetsTransition(

        stateJson: String,
        action: Int,
        id: Long,
        widgetType: Int,
        value0: Int,
        value1: Int,
        value2: Int,
    ): String

    @JvmStatic
    external fun desktopWidgetClampPosition(
        left: Int,
        top: Int,
        hostWidth: Int,
        hostHeight: Int,
        widgetWidth: Int,
        widgetHeight: Int,
    ): IntArray

    @JvmStatic
    external fun workbenchTransition(stateJson: String, action: Int, packageName: String): String


    @JvmStatic
    external fun workbenchPackagesNative(stateJson: String): String

        @JvmStatic
    external fun workbenchSelectedPackageNative(stateJson: String): String

    @JvmStatic
    external fun browserSearchEngineCount(): Int

    @JvmStatic
    external fun browserSearchEngineTitleNative(engineId: Int): String

    @JvmStatic
    external fun browserSearchEngineShortLabelNative(engineId: Int): String

    @JvmStatic
    external fun browserSearchEngineHomeHintNative(engineId: Int): String

    @JvmStatic
    external fun browserResolveInput(engineId: Int, input: String): String

    @JvmStatic
    external fun windowRouteStorageV1ToCurrentId(stored: String): Int

    @JvmStatic
    private external fun windowRoutePolicyBits(route: Int): Int

    @JvmStatic
    external fun windowRouteLaunchPlan(route: Int): IntArray

    @JvmStatic
    external fun windowRouteLabelNative(route: Int): String

    @JvmStatic
    external fun windowRouteSummaryNative(route: Int): String

    @JvmStatic
    external fun privilegeChannelPlan(channel: Int): IntArray

    @JvmStatic
    external fun privilegeChannelLabelNative(channel: Int): String

    @JvmStatic
    external fun privilegeChannelSummaryNative(channel: Int): String
    @JvmStatic
    external fun coreReadinessReadyNative(
        wirelessDebugConnected: Boolean,
        privilegedTransportReady: Boolean,
        displaySessionReady: Boolean,
        inputBridgeReady: Boolean,
        targetTaskAttached: Boolean,
    ): Boolean

    @JvmStatic
    external fun coreReadinessReportNative(
        wirelessDebugConnected: Boolean,
        privilegedTransportReady: Boolean,
        displaySessionReady: Boolean,
        inputBridgeReady: Boolean,
        targetTaskAttached: Boolean,
    ): String

    @JvmStatic
    external fun containerPrincipleNative(): String

    @JvmStatic
    external fun containerSessionBlueprintNative(
        targetPackage: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        requestedDensityDpi: Int,
    ): String

    @JvmStatic
    external fun containerCoreLaunchScriptNative(
        hostPackage: String,
        targetPackage: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): String

    @JvmStatic
    external fun containerWirelessDebugCommandsNative(
        hostPackage: String,
        targetPackage: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        displayId: Int,
    ): String

    @JvmStatic
    external fun privilegedCommandExplainNative(): String

    @JvmStatic
    external fun privilegedCommandPlanNative(
        hostPackage: String,
        targetPackage: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        displayId: Int,
    ): String
    @JvmStatic
            external fun wallpaperUrisDecode(encoded: String): Array<String>

    @JvmStatic
        external fun wallpaperUrisEncode(uris: Array<String>): String

    @JvmStatic
    external fun adaptiveDesktopMetrics(widthDp: Int, heightDp: Int): IntArray

    @JvmStatic

        external fun normalizeCustomizationInt(setting: Int, value: Int): Int

        @JvmStatic
    external fun customizationEnumCurrentId(setting: Int, stored: String): Int

    @JvmStatic
    external fun finderSurfaceStyleCurrentId(stored: String): Int


    @JvmStatic
    external fun wallpaperRotationIndex(itemCount: Int, intervalMinutes: Int, epochMinute: Long): Int

    @JvmStatic
    external fun normalizeUiScalePercent(value: Int): Int

    @JvmStatic
    external fun uiScaleTargetDensity(sourceDpi: Int, percent: Int): Int

    @JvmStatic
    external fun uiScaleLogicalDp(value: Int, percent: Int): Int


    @JvmStatic
    private external fun defaultLandscapeWindowBoundsPacked(
        parentWidth: Int,
        parentHeight: Int,
        inset: Int,
        preferredHeight: Int,
        cascadeIndex: Int,
        cascadeStep: Int,
    ): IntArray

    @JvmStatic
    private external fun defaultCenteredWindowBoundsPacked(
        parentWidth: Int,
        parentHeight: Int,
        inset: Int,
        preferredWidth: Int,
        preferredHeight: Int,
        cascadeIndex: Int,
        cascadeStep: Int,
    ): IntArray

    @JvmStatic
    private external fun snapWindowTargetPacked(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        parentWidth: Int,
        parentHeight: Int,
        threshold: Int,
    ): IntArray
    @JvmStatic
        external fun desktopSingleInstanceWindowId(targetPackage: String, openWindows: String): Int

    @JvmStatic
    external fun niriTransition(
        state: IntArray,
        action: Int,
        targetId: Int,
        arg0: Int,
        arg1: Int,
        arg2: Int,
        arg3: Int,
        gapPx: Int,
        columnWidthPx: Int,
        columnHeightPx: Int,
    ): IntArray

    @JvmStatic
    external fun shortcutPack(
        keyCode: Int,
        ctrl: Boolean,
        alt: Boolean,
        shift: Boolean,
        meta: Boolean,
    ): Long

    @JvmStatic
    external fun shortcutDefaultPacked(action: Int): Long

    @JvmStatic
    external fun shortcutIsModifierOnly(keyCode: Int): Boolean

    @JvmStatic
        external fun shortcutConflictIndex(current: LongArray, candidate: Long, exceptIndex: Int): Int

        @JvmStatic
    external fun shortcutUnpack(packed: Long): IntArray

    @JvmStatic
    external fun shortcutEncodeRecord(packed: Long): String


    @JvmStatic
    external fun shortcutDecodeRecord(raw: String): Long

    @JvmStatic
    external fun adbValidPairingCode(value: String): Boolean

    @JvmStatic
    external fun adbValidPackage(value: String): Boolean

    @JvmStatic
    external fun adbValidToken(value: String): Boolean

    @JvmStatic
    external fun adbValidComponent(value: String): Boolean

    @JvmStatic
    external fun adbShellQuote(value: String): String

    @JvmStatic
    external fun adbParseShellUid(output: String): Int

    @JvmStatic
    private external fun adbNormalizeFreeformBoundsPacked(left: Int, top: Int, right: Int, bottom: Int): IntArray

    @JvmStatic
    external fun adbParseTaskId(packageName: String, launchOutput: String, taskDump: String): Int

    @JvmStatic
    external fun adbParseLauncherComponent(output: String): String

    @JvmStatic
    external fun adbFirstPid(output: String): Int

    @JvmStatic
    external fun adbIsClassesDexEntry(name: String): Boolean

    @JvmStatic
    external fun adbFreeformPreparationCommands(): String

    @JvmStatic
    external fun adbShellUidProbeCommand(): String

    @JvmStatic
    external fun adbLaunchOnDisplayCommand(displayId: Int, component: String): String

    @JvmStatic
    external fun adbLaunchFreeformCommand(component: String): String

    @JvmStatic
    external fun adbResizeTaskCommand(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): String

    @JvmStatic
    external fun adbRemoveTaskCommand(taskId: Int): String

    @JvmStatic
    external fun adbTapCommand(displayId: Int, x: Int, y: Int): String

    @JvmStatic
    external fun adbKeyCommand(displayId: Int, keyCode: Int): String

    @JvmStatic
    external fun adbCoreGrantCommands(packageName: String): String

    @JvmStatic
    external fun adbCoreApkPathCommands(packageName: String): String

    @JvmStatic
    external fun adbCoreOrderedRuntimes(
        appProcessPaths: String,
        dalvikVmPaths: String,
        abiList: String,
        zygote: String,
    ): String

    @JvmStatic
    external fun adbCoreDetachModes(hasSetsid: Boolean, hasNohup: Boolean): String

    @JvmStatic
    external fun adbCoreStopCommand(): String

    @JvmStatic
    external fun adbCoreQueryPidsCommand(): String

    @JvmStatic
    external fun adbCoreStartCommand(
        family: String,
        runtimePath: String,
        classpath: String,
        detachMode: String,
        token: String,
    ): String

    @JvmStatic
    external fun adbTaskDumpCommand(packageName: String): String

    @JvmStatic
    external fun adbLauncherResolveCommands(packageName: String): String
    @JvmStatic
    external fun monetSeedFromPixels(pixels: IntArray): Int

    @JvmStatic
    external fun launcherSnapshotNormalize(stateJson: String): String

    @JvmStatic
    external fun launcherSnapshotAdd(stateJson: String, packageName: String, label: String, sourceModifiedMs: Long): String

    @JvmStatic
    external fun launcherSnapshotPackages(stateJson: String): Array<String>

    @JvmStatic
    external fun launcherSnapshotLabels(stateJson: String): Array<String>

    @JvmStatic
    external fun launcherSnapshotModified(stateJson: String): LongArray

    @JvmStatic
    external fun remoteProtocolSanitizeField(value: String): String

    @JvmStatic
    external fun launcherIconNeedsRefresh(
        hadPrevious: Boolean,
        previousModifiedMs: Long,
        currentModifiedMs: Long,
        cachedIconExists: Boolean,
    ): Boolean

    @JvmStatic
    external fun remotePairServerExchange(
        code: String,
        clientId: String,
        deviceId: String,
        clientMessage: String,
        certificateSha256: String,
    ): String

    data class DockGenieMesh(
        val columns: Int,
        val rows: Int,
        val vertices: FloatArray,
    )

    fun dockGenieMesh(source: RectF, target: RectF, progress: Float): DockGenieMesh {
        val packedDimensions = dockGenieMeshDimensions(
            source.left, source.top, source.right, source.bottom,
            target.left, target.top, target.right, target.bottom,
        )
        val columns = (packedDimensions ushr 32).toInt()
        val rows = packedDimensions.toInt()
        val vertices = dockGenieMeshVertices(
            source.left, source.top, source.right, source.bottom,
            target.left, target.top, target.right, target.bottom, progress,
        )
        require(columns > 0 && rows > 0) { "Rust Dock Genie returned invalid mesh dimensions" }
        require(vertices.size == (columns + 1) * (rows + 1) * 2) { "Rust Dock Genie returned an invalid mesh payload" }
        return DockGenieMesh(columns, rows, vertices)
    }

    fun ruleRects(
        count: Int,
        focusIndex: Int,
        workspaceWidth: Int,
        workspaceHeight: Int,
        gap: Int,
        columnWidthPercent: Int = 72,
    ): List<Rect> {
        val packed = ruleLayout(count, focusIndex, workspaceWidth, workspaceHeight, gap, columnWidthPercent)
        require(packed.size == count.coerceAtLeast(0) * 4) { "Rust rule layout returned an invalid rectangle payload" }
        return packed.asList().chunked(4).map { values ->
            Rect(values[0], values[1], values[2], values[3])
        }
    }

            data class WindowRoutePolicy(
        val usesSystemWindow: Boolean,
        val requiresTrustedCore: Boolean,
        val requiresPrivilege: Boolean,
    )

    fun windowRoutePolicy(route: Int): WindowRoutePolicy {
        val bits = windowRoutePolicyBits(route)
        return WindowRoutePolicy(
            usesSystemWindow = bits and ROUTE_POLICY_SYSTEM_WINDOW != 0,
            requiresTrustedCore = bits and ROUTE_POLICY_REQUIRES_CORE != 0,
            requiresPrivilege = bits and ROUTE_POLICY_REQUIRES_PRIVILEGE != 0,
        )
    }
    data class WindowSnapTarget(val kind: Int, val bounds: Rect)

    private const val ROUTE_POLICY_SYSTEM_WINDOW = 1
    private const val ROUTE_POLICY_REQUIRES_CORE = 1 shl 1
        private const val ROUTE_POLICY_REQUIRES_PRIVILEGE = 1 shl 2
    const val WINDOW_SNAP_FULLSCREEN = 1
    const val WINDOW_SNAP_LEFT = 2
    const val WINDOW_SNAP_RIGHT = 3

    fun defaultLandscapeWindowBounds(
        parentWidth: Int,
        parentHeight: Int,
        inset: Int,
        preferredHeight: Int,
        cascadeIndex: Int,
        cascadeStep: Int,
    ): Rect = rectFromPacked(
        defaultLandscapeWindowBoundsPacked(
            parentWidth,
            parentHeight,
            inset,
            preferredHeight,
            cascadeIndex,
            cascadeStep,
        ),
        "default landscape bounds",
    )

    fun defaultCenteredWindowBounds(
        parentWidth: Int,
        parentHeight: Int,
        inset: Int,
        preferredWidth: Int,
        preferredHeight: Int,
        cascadeIndex: Int,
        cascadeStep: Int,
    ): Rect = rectFromPacked(
        defaultCenteredWindowBoundsPacked(
            parentWidth,
            parentHeight,
            inset,
            preferredWidth,
            preferredHeight,
            cascadeIndex,
            cascadeStep,
        ),
        "default centered bounds",
    )

    fun snapWindowTarget(bounds: Rect, parentWidth: Int, parentHeight: Int, threshold: Int): WindowSnapTarget? {
        val packed = snapWindowTargetPacked(
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            parentWidth,
            parentHeight,
            threshold,
        )
        require(packed.isNotEmpty()) { "Rust window snap returned an empty payload" }
        if (packed[0] == 0) {
            require(packed.size == 1) { "Rust window snap returned an invalid none payload" }
            return null
        }
        require(packed.size == 5) { "Rust window snap returned an invalid target payload" }
        return WindowSnapTarget(packed[0], Rect(packed[1], packed[2], packed[3], packed[4]))
    }

    fun adbNormalizeFreeformBounds(bounds: Rect): Rect = rectFromPacked(
        adbNormalizeFreeformBoundsPacked(bounds.left, bounds.top, bounds.right, bounds.bottom),
        "ADB freeform bounds",
    )

    private fun rectFromPacked(packed: IntArray, label: String): Rect {
        require(packed.size == 4) { "Rust $label returned an invalid rectangle payload" }
        return Rect(packed[0], packed[1], packed[2], packed[3])
    }
    fun pageBounds(total: Int, rows: Int, columns: Int, page: Int): IntRange {
        val packed = pageRange(total, rows, columns, page)
        val start = (packed ushr 32).toInt()
        val endExclusive = packed.toInt()
        return if (endExclusive <= start) IntRange.EMPTY else start until endExclusive
    }
}

