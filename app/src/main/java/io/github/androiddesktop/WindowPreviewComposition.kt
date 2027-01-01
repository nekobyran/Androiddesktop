package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Paint
import kotlin.math.roundToInt

private const val PREVIEW_MAX_EDGE_PX = 480

internal fun previewSize(width: Int, height: Int): IntArray {
    val rawWidth = width.coerceAtLeast(1).toFloat()
    val rawHeight = height.coerceAtLeast(1).toFloat()
    // Title-bar/Dock thumbnails are small; 480 px keeps captures cheap and still crisp.
    val scale = minOf(1f, PREVIEW_MAX_EDGE_PX.toFloat() / maxOf(rawWidth, rawHeight))
    return intArrayOf(
        (rawWidth * scale).roundToInt().coerceAtLeast(1),
        (rawHeight * scale).roundToInt().coerceAtLeast(1),
    )
}

internal fun previewContentSize(
    targetWidth: Int,
    targetHeight: Int,
    sourceWidth: Int,
    sourceHeight: Int,
): IntArray {
    val scale = minOf(
        targetWidth.toFloat() / sourceWidth,
        targetHeight.toFloat() / sourceHeight,
    )
    return intArrayOf(
        (sourceWidth * scale).roundToInt().coerceIn(1, targetWidth),
        (sourceHeight * scale).roundToInt().coerceIn(1, targetHeight),
    )
}

internal fun compositePreview(source: Bitmap, width: Int, height: Int, fullResolution: Boolean = false): Bitmap {
    val target = if (fullResolution) intArrayOf(width.coerceAtLeast(1), height.coerceAtLeast(1)) else previewSize(width, height)
    val content = previewContentSize(target[0], target[1], source.width, source.height)
    if (content[0] == source.width && content[1] == source.height &&
        target[0] == source.width && target[1] == source.height
    ) {
        return source
    }
    val frame = Bitmap.createBitmap(target[0], target[1], Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(frame)
    canvas.drawColor(Material3Tokens.SurfaceContainerLow)
    val left = (target[0] - content[0]) / 2f
    val top = (target[1] - content[1]) / 2f
    canvas.drawBitmap(
        source,
        null,
        android.graphics.RectF(left, top, left + content[0], top + content[1]),
        Paint(Paint.FILTER_BITMAP_FLAG),
    )
    return frame
}
