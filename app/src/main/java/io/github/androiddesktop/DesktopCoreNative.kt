package io.github.androiddesktop

import android.graphics.Rect
import android.graphics.RectF

/** Thin JNI bridge to deterministic desktop layout/paging/motion logic owned by Rust. */
object DesktopCoreNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }

        @JvmStatic
    private external fun dockFoldMeshDimensions(): Long

    @JvmStatic
    private external fun dockFoldMeshVertices(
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
    external fun pageCount(total: Int, rows: Int, columns: Int): Int

    @JvmStatic
    private external fun pageRange(total: Int, rows: Int, columns: Int, page: Int): Long


    @JvmStatic
    external fun monetSeedFromPixels(pixels: IntArray): Int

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

        data class DockFoldMesh(
        val columns: Int,
        val rows: Int,
        val vertices: FloatArray,
    )

    private val dockFoldDimensions: Pair<Int, Int> by lazy {
        val packed = dockFoldMeshDimensions()
        val columns = (packed ushr 32).toInt()
        val rows = packed.toInt()
        require(columns > 0 && rows > 0) { "Rust Dock fold returned invalid mesh dimensions" }
        columns to rows
    }

    fun dockFoldMesh(source: RectF, target: RectF, progress: Float): DockFoldMesh {
        val (columns, rows) = dockFoldDimensions
        val vertices = dockFoldMeshVertices(
            source.left,
            source.top,
            source.right,
            source.bottom,
            target.left,
            target.top,
            target.right,
            target.bottom,
            progress,
        )
        val expected = (columns + 1) * (rows + 1) * 2
        require(vertices.size == expected) { "Rust Dock fold returned an invalid mesh payload" }
        return DockFoldMesh(columns, rows, vertices)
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

    fun pageBounds(total: Int, rows: Int, columns: Int, page: Int): IntRange {
        val packed = pageRange(total, rows, columns, page)
        val start = (packed ushr 32).toInt()
        val endExclusive = packed.toInt()
        return if (endExclusive <= start) IntRange.EMPTY else start until endExclusive
    }
}
