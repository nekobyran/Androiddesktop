package io.github.androiddesktop

import android.graphics.Rect

/** Thin Android adapter for Rust-owned container/core planning. */
class ContainerCorePlanner(
    private val hostPackageName: String,
    private val requestedDensityDpi: Int = 420,
) {
    fun principle(): String = DesktopCoreNative.containerPrincipleNative()

    fun sessionBlueprint(targetPackage: String, bounds: Rect): String =
        DesktopCoreNative.containerSessionBlueprintNative(
            targetPackage,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            requestedDensityDpi,
        )

    fun readinessReport(): CoreReadinessReport = CoreReadinessReport(
        wirelessDebugConnected = false,
        privilegedTransportReady = false,
        displaySessionReady = false,
        inputBridgeReady = false,
        targetTaskAttached = false,
    )

    fun coreLaunchScript(targetPackage: String, bounds: Rect): String =
        DesktopCoreNative.containerCoreLaunchScriptNative(
            hostPackageName,
            targetPackage,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
        )

    fun wirelessDebugCommands(targetPackage: String, bounds: Rect, displayId: Int? = null): List<String> =
        DesktopCoreNative.containerWirelessDebugCommandsNative(
            hostPackageName,
            targetPackage,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            displayId ?: -1,
        ).lineSequence().toList()
}
