package io.github.androiddesktop

import android.content.Context
import android.os.Build
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * Shared adaptive-density contract for the desktop shell.
 *
 * A landscape phone has plenty of width but very little vertical budget, so the
 * compact breakpoint is driven primarily by screen height rather than width.
 * The same view tree and callbacks are kept; only presentation density changes.
 */
data class AdaptiveDesktopMetrics(
    val compactPhone: Boolean,
    val outerHorizontalDp: Int,
    val outerVerticalDp: Int,
    val topTitleSp: Float,
    val dockButtonWidthDp: Int,
    val dockAppWidthDp: Int,
    val dockHeightDp: Int,
    val dockIconDp: Int,
    val dockLabelSp: Float,
    val launcherWidthDp: Int,
    val launcherPaddingDp: Int,
    val launcherTileWidthDp: Int,
    val launcherTileHeightDp: Int,
    val launcherIconDp: Int,
    val consoleWidthDp: Int,
    val consoleHeightDp: Int
) {
        companion object {
        fun from(context: Context): AdaptiveDesktopMetrics {
            val configuration = context.resources.configuration
            val displayMetrics = context.resources.displayMetrics
            val density = displayMetrics.density.takeIf { it > 0f } ?: 1f
            val windowBounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    context.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
                }.getOrNull()
            } else {
                null
            }
            val widthDp = windowBounds?.width()
                ?.takeIf { it > 0 }
                ?.let { (it / density).roundToInt() }
                ?: (displayMetrics.widthPixels / density).roundToInt().takeIf { it > 0 }
                ?: configuration.screenWidthDp
            val heightDp = windowBounds?.height()
                ?.takeIf { it > 0 }
                ?.let { (it / density).roundToInt() }
                ?: (displayMetrics.heightPixels / density).roundToInt().takeIf { it > 0 }
                ?: configuration.screenHeightDp
            val packed = DesktopCoreNative.adaptiveDesktopMetrics(
                widthDp,
                heightDp,
            )
            check(packed.size == 16) { "Rust adaptive desktop metrics returned ${packed.size} fields" }
            return AdaptiveDesktopMetrics(
                compactPhone = packed[0] != 0,
                outerHorizontalDp = packed[1],
                outerVerticalDp = packed[2],
                topTitleSp = packed[3].toFloat(),
                dockButtonWidthDp = packed[4],
                dockAppWidthDp = packed[5],
                dockHeightDp = packed[6],
                dockIconDp = packed[7],
                dockLabelSp = packed[8].toFloat(),
                launcherWidthDp = packed[9],
                launcherPaddingDp = packed[10],
                launcherTileWidthDp = packed[11],
                launcherTileHeightDp = packed[12],
                launcherIconDp = packed[13],
                consoleWidthDp = packed[14],
                consoleHeightDp = packed[15],
            )
        }
    }

}
