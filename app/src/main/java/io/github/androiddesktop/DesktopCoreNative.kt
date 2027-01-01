package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import androidx.annotation.Keep

/** Thin JNI bridge to deterministic desktop layout/paging/motion logic owned by Rust. */
object DesktopCoreNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic external fun keymapCompile(commands: String, width: Int, height: Int): IntArray
    @JvmStatic external fun archiveCommand(request: String, progress: ArchiveProgress): String
    @JvmStatic external fun shellSample(previousTicks: Long, previousMs: Long): DoubleArray

    @JvmStatic
    external fun wallpaperMask(
        target: Bitmap, kind: Int, progress: Float, x: Float, y: Float, angle: Float,
        count: Int, direction: Float,
    )

    @JvmStatic
    external fun wallpaperBlocks(
        image: Bitmap, target: Bitmap, scaleMode: Int, step: Int, progress: Float,
    )

    @JvmStatic
    external fun settingsCoverage(side: Int, top: Float, bottom: Float): IntArray

    @JvmStatic
    external fun segmentPixels(
        width: Int, height: Int, left: Float, right: Float, scale: Float, fill: Int,
    ): IntArray

    @JvmStatic
    external fun editorSearch(
        text: String,
        query: String,
        ignoreCase: Boolean,
        mode: Int,
        start: Int,
        end: Int,
        direction: Int,
    ): IntArray

    @JvmStatic
    external fun editorReplacement(
        text: String,
        query: String,
        ignoreCase: Boolean,
        mode: Int,
        start: Int,
        end: Int,
        replacement: String,
        all: Boolean,
    ): String

    @Keep
    interface ArchiveProgress {
        fun onProgress(done: Long, total: Long): Boolean
    }

    @JvmStatic external fun selfOfficeCreate(format: String): Long
    @JvmStatic external fun selfOfficeCreateWorkbook(path: String, sheet: String): Long
    @JvmStatic external fun selfOfficeOpen(path: String): Long
    @JvmStatic external fun selfOfficeQuery(handle: Long, request: String): String
    @JvmStatic external fun selfOfficeExecute(handle: Long, request: String): String
    @JvmStatic external fun selfOfficeClose(handle: Long)

    @JvmStatic external fun displayScaleProfile(desktop: Boolean, sourceDpi: Int, systemFontPermille: Int,
        scale: Int, font: Int, widthDp: Int, heightDp: Int): IntArray
    @JvmStatic external fun normalizeDisplayScale(desktop: Boolean, value: Int): Int
    @JvmStatic external fun normalizeDisplayFont(value: Int): Int

    @JvmStatic
    external fun desktopAppIdentity(packageName: String, userId: Int): String

    /** 文件头容器签名（pdf/zip/rar/7z），未知返回空串。 */
    @JvmStatic
    external fun fileSignature(path: String): String

    @JvmStatic
    external fun launcherCloneAdd(state: String, packageName: String, userId: Int, label: String): String
    @JvmStatic
    external fun launcherClonePackages(state: String): Array<String>
    @JvmStatic
    external fun launcherCloneLabels(state: String): Array<String>
    @JvmStatic
    external fun launcherCloneUserIds(state: String): IntArray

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
    private external fun dockMinimizeMeshVertices(
        sourceLeft: Float,
        sourceTop: Float,
        sourceRight: Float,
        sourceBottom: Float,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
        progress: Float,
        effect: Int,
    ): FloatArray

    @JvmStatic
    external fun dockDragLayout(
        centers: IntArray, source: Int, pinned: Int, pointer: Float, ghost: Float,
        divider: Float, pitch: Float, outside: Boolean, external: Boolean,
    ): IntArray

    @JvmStatic
        external fun dockInteractionLayout(
        count: Int,
        separatorIndex: Int,
        separatorCells: Float,
        pointerCell: Float,
        cellSizePx: Float,
        style: Int,
        maxScalePercent: Int,
        radiusPercent: Int,
        liftPercent: Int,
        glowPercent: Int,
    ): FloatArray

    @JvmStatic
    external fun dockMetricLayout(
        dockHeightDp: Int,
        iconSizeDp: Int,
        iconScaledSizeDp: Int,
        iconSpacingDp: Int,
        density: Float,
    ): FloatArray

    @JvmStatic
    external fun dockReflectionLayout(
        iconSizePx: Float,
        strengthPercent: Int,
        gapPx: Float,
    ): FloatArray

    @JvmStatic
    external fun dockPreviewSize(
        widthDp: Int,
        heightDp: Int,
        radiusDp: Int,
        density: Float,
    ): FloatArray

    @JvmStatic
    external fun dockMinimizeProfile(
        speedPercent: Int,
        frameWait: Int,
        shiftHeld: Boolean,
    ): Long

    @JvmStatic
    external fun pageCount(total: Int, rows: Int, columns: Int): Int

    @JvmStatic
    private external fun pageRange(total: Int, rows: Int, columns: Int, page: Int): Long

    @JvmStatic
    external fun desktopItemsFitGrid(
        stateJson: String,
        columns: Int,
        rows: Int,
        oldPitchX: Int,
        oldPitchY: Int,
        oldPadding: Int,
        pitchX: Int,
        pitchY: Int,
        padding: Int,
    ): String

    @JvmStatic
    external fun desktopItemsTransition(
        stateJson: String,
        action: Int,
        id: String,
        title: String,
        packageName: String,
        userId: Int,
        filePath: String,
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
    external fun desktopItemFilePaths(stateJson: String): Array<String>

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

    /** Hosted app widgets: normalized `{widgets,pending}` document and its transaction command. */
    @JvmStatic
    external fun appWidgetsNormalize(stateJson: String): String

    @JvmStatic
    external fun appWidgetsTransition(stateJson: String, commandJson: String): String

    @JvmStatic
    external fun workbenchTransition(stateJson: String, action: Int, identity: String): String


    @JvmStatic
    external fun workbenchIdentitiesNative(stateJson: String): String

        @JvmStatic
    external fun workbenchSelectedIdentityNative(stateJson: String): String

    @JvmStatic
    external fun desktopItemsMigrateV1(oldJson: String, currentUserId: Int): String

    @JvmStatic
    external fun workbenchMigrateV1(oldJson: String, currentUserId: Int): String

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
    external fun browserLibraryTransition(
        stateJson: String,
        action: Int,
        url: String,
        title: String,
        timestamp: Long,
        oldUrl: String,
    ): String

    @JvmStatic
    external fun browserLibraryEntries(stateJson: String, collection: Int): String

    @JvmStatic
    external fun browserLibraryQuery(
        stateJson: String,
        collection: Int,
        query: String,
        offset: Int,
        limit: Int,
    ): String

    @JvmStatic
    external fun browserLibraryNormalizeUrl(url: String): String

    @JvmStatic
    external fun dockWindowPlan(windowIds: IntArray, identities: Array<String>, flags: IntArray,
        focusedWindowId: Int, pinnedIdentities: Array<String>, minimizeToAppIcon: Boolean): IntArray

    @JvmStatic
    external fun windowResourcePlan(
        windowIds: IntArray,
        flags: IntArray,
        interactionId: Int,
        availableCpu: Int,
        refreshFps: Int,
    ): IntArray

    /**
     * Native `[aligned_w, aligned_h, changed, coalesced_key]` resize plan.
     * Do not call directly from UI paths: [resizePlan] adds a local fallback.
     */
    @JvmStatic
    external fun windowResizePlan(
        currentWidth: Int,
        currentHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        minEdge: Int,
        maxEdge: Int,
        evenOnly: Boolean,
    ): IntArray

    /** Native `[x_step, y_step]` frame sampling strides; prefer [frameSampleStrides]. */
    @JvmStatic
    external fun windowFrameSampleStrides(width: Int, height: Int): IntArray

    /** Resize plan that never throws into the UI; a failed native call falls back to plain Kotlin. */
    @JvmStatic
    fun resizePlan(
        currentWidth: Int,
        currentHeight: Int,
        requestedWidth: Int,
        requestedHeight: Int,
        minEdge: Int,
        maxEdge: Int,
        evenOnly: Boolean,
    ): IntArray {
        val native: IntArray? = runCatching {
            windowResizePlan(
                currentWidth,
                currentHeight,
                requestedWidth,
                requestedHeight,
                minEdge,
                maxEdge,
                evenOnly,
            )
        }.getOrNull()
        if (native != null && native.size == 4 && native[0] > 0 && native[1] > 0) return native
        val low = minEdge.coerceAtLeast(1)
        val high = maxEdge.coerceAtLeast(low)
        val alignedWidth = fallbackEdge(requestedWidth, low, high, evenOnly)
        val alignedHeight = fallbackEdge(requestedHeight, low, high, evenOnly)
        val changed = if (alignedWidth != currentWidth || alignedHeight != currentHeight) 1 else 0
        return intArrayOf(alignedWidth, alignedHeight, changed, (alignedWidth shl 16) xor alignedHeight)
    }

    /** Frame sampling strides that never throw into the UI; 4/4 keeps the check cheap and bounded. */
    @JvmStatic
    fun frameSampleStrides(width: Int, height: Int): IntArray {
        val native: IntArray? = runCatching { windowFrameSampleStrides(width, height) }.getOrNull()
        if (native != null && native.size == 2 &&
            native[0] in 1..16 && native[1] in 1..16
        ) return native
        return intArrayOf(4, 4)
    }

    private fun fallbackEdge(value: Int, low: Int, high: Int, evenOnly: Boolean): Int {
        val clamped = value.coerceIn(low, high)
        if (!evenOnly) return clamped
        val evenLow = (low + 1) and -2
        val evenHigh = high and -2
        if (evenLow > evenHigh) return clamped
        return (clamped and -2).coerceIn(evenLow, evenHigh)
    }

    @JvmStatic
    external fun browserLibraryEmptyState(): String

    @JvmStatic
    external fun windowRouteStorageV1ToCurrentId(stored: String): Int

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
    external fun desktopAppLaunchStrategy(displayMode: Int, androidLaunchStyle: Int, builtIn: Boolean): Int

    @JvmStatic
    external fun wallpaperRotationIndex(itemCount: Int, intervalMinutes: Int, epochMinute: Long): Int

    @JvmStatic
    external fun wallpaperDayPeriodId(dayStartHour: Int, nightStartHour: Int, currentHour: Int): Int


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
        visibleIds: IntArray,
        action: Int,
        targetId: Int,
        arg0: Int,
        arg1: Int,
        arg2: Int,
        arg3: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        gapPx: Int,
        centerMode: Int,
        centerSingle: Boolean,
    ): IntArray

    @JvmStatic
    external fun niriLayout(
        state: IntArray,
        visibleIds: IntArray,
        viewportWidth: Int,
        viewportHeight: Int,
        gapPx: Int,
        centerMode: Int,
        centerSingle: Boolean,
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
    external fun niriSwipe(distance: Float, velocity: Float, span: Float, low: Float, high: Float): FloatArray

    @JvmStatic
    external fun niriDropTarget(rows: IntArray, x: Float, y: Float, scroll: Int, width: Int,
                                height: Int, gap: Int, density: Float): IntArray

    @JvmStatic
    external fun workspacePlan(
        current: Int, previous: Int, occupied: IntArray, action: Int,
        order: IntArray, moving: Int, targetIndex: Int, aboveFirst: Boolean,
    ): IntArray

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
    external fun adbParseLauncherComponent(output: String): String

    @JvmStatic
    external fun adbFirstPid(output: String): Int

    @JvmStatic
    external fun adbIsClassesDexEntry(name: String): Boolean

    @JvmStatic
    external fun adbShellUidProbeCommand(): String

    @JvmStatic
    external fun adbLaunchOnDisplayCommand(displayId: Int, component: String): String



    @JvmStatic
    external fun adbCoreGrantCommands(packageName: String): String

    @JvmStatic
    external fun adbCoreApkPathCommands(packageName: String): String

    @JvmStatic
    external fun adbCoreOrderedRuntimes(
        appProcessPaths: String,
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
        runtimePath: String,
        classpath: String,
        detachMode: String,
        tokenFile: String,
    ): String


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
        external fun remoteIsPrivatePeer(address: String): Boolean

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

    /**
     * Minimize/restore mesh for the configured effect: 0 = 神奇效果, 1 = 缩放效果, 2 = 吮吸效果.
     * Rust keeps all three exact reverses at progress 0/1 and owns the per-row geometry.
     */
    fun dockMinimizeMesh(source: RectF, target: RectF, progress: Float, effect: Int): DockGenieMesh {
        val packedDimensions = dockGenieMeshDimensions(
            source.left, source.top, source.right, source.bottom,
            target.left, target.top, target.right, target.bottom,
        )
        val columns = (packedDimensions ushr 32).toInt()
        val rows = packedDimensions.toInt()
        val vertices = dockMinimizeMeshVertices(
            source.left, source.top, source.right, source.bottom,
            target.left, target.top, target.right, target.bottom, progress, effect,
        )
        require(columns > 0 && rows > 0) { "Rust Dock minimize returned invalid mesh dimensions" }
        require(vertices.size == (columns + 1) * (rows + 1) * 2) { "Rust Dock minimize returned an invalid mesh payload" }
        return DockGenieMesh(columns, rows, vertices)
    }

    data class WindowSnapTarget(val kind: Int, val bounds: Rect)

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

