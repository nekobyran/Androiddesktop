package io.github.androiddesktop

import android.graphics.Rect

/** Thin Android adapter for Rust-owned privileged command planning. */
class PrivilegedCommandPlanner(private val packageName: String) {
    fun planForTarget(targetPackage: String, bounds: Rect, displayId: Int? = null): List<String> =
        DesktopCoreNative.privilegedCommandPlanNative(
            packageName,
            targetPackage,
            bounds.left,
            bounds.top,
            bounds.right,
            bounds.bottom,
            displayId ?: -1,
        ).lineSequence().toList()

    fun explain(): String = DesktopCoreNative.privilegedCommandExplainNative()
}
