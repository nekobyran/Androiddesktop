package io.github.androiddesktop.media

import java.util.ArrayDeque

/** Crop coordinates refer to the fully oriented image, including the user's transforms. */
data class ImageCrop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top

    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && width > 0f && height > 0f)
    }

    fun rotateClockwise() = ImageCrop(1f - bottom, left, 1f - top, right)
    fun mirrorHorizontal() = ImageCrop(1f - right, top, 1f - left, bottom)
    fun mirrorVertical() = ImageCrop(left, 1f - bottom, right, 1f - top)

    fun fitAspect(imageAspect: Float, desiredAspect: Float, minWidth: Float = 0f, minHeight: Float = 0f): ImageCrop {
        val current = width / height * imageAspect
        val ratio = desiredAspect / imageAspect
        val fittedWidth = if (current > desiredAspect) height * ratio else width
        val nextWidth = maxOf(fittedWidth, minWidth, minHeight * ratio)
        val nextHeight = nextWidth / ratio
        require(nextWidth <= 1f && nextHeight <= 1f) { "图片尺寸不足以按此比例裁剪" }
        val cx = (left + right) / 2f
        val cy = (top + bottom) / 2f
        val x = (cx - nextWidth / 2f).coerceIn(0f, 1f - nextWidth)
        val y = (cy - nextHeight / 2f).coerceIn(0f, 1f - nextHeight)
        return ImageCrop(x, y, (x + nextWidth).coerceAtMost(1f), (y + nextHeight).coerceAtMost(1f))
    }
}

data class ImageEditState(
    val quarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val crop: ImageCrop = ImageCrop(),
    val cropAspect: Float? = null,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val upscale: Int = 1,
    val cutout: ImageCutout? = null,
) {
    init {
        require(quarterTurns in 0..3 && brightness in -1f..1f && contrast in 0f..2f && saturation in 0f..2f)
        require(upscale in 1..2)
        require(cropAspect == null || (cropAspect.isFinite() && cropAspect > 0f))
    }

    fun samePixels(other: ImageEditState) = quarterTurns == other.quarterTurns && flipHorizontal == other.flipHorizontal &&
        flipVertical == other.flipVertical && crop == other.crop && brightness == other.brightness &&
        contrast == other.contrast && saturation == other.saturation && upscale == other.upscale && cutout == other.cutout

    fun rotate(turns: Int): ImageEditState {
        var next = this
        repeat((turns % 4 + 4) % 4) {
            next = next.copy(quarterTurns = (next.quarterTurns + 1) % 4,
                flipHorizontal = next.flipVertical, flipVertical = next.flipHorizontal,
                crop = next.crop.rotateClockwise(), cropAspect = null)
        }
        return next
    }

    fun mirrorHorizontal() = copy(flipHorizontal = !flipHorizontal, crop = crop.mirrorHorizontal())
    fun mirrorVertical() = copy(flipVertical = !flipVertical, crop = crop.mirrorVertical())
}

/** History contains small edit values; no decoded bitmap is retained by undo/redo. */
class ImageEditHistory {
    var state = ImageEditState()
        private set
    private val previous = ArrayDeque<ImageEditState>()
    private val next = ArrayDeque<ImageEditState>()
    val canUndo get() = previous.isNotEmpty()
    val canRedo get() = next.isNotEmpty()

    fun commit(value: ImageEditState) {
        if (value == state) return
        previous.addLast(state)
        if (previous.size > 80) previous.removeFirst()
        next.clear()
        state = value
    }

    fun undo(): ImageEditState {
        if (canUndo) { next.addLast(state); state = previous.removeLast() }
        return state
    }

    fun redo(): ImageEditState {
        if (canRedo) { previous.addLast(state); state = next.removeLast() }
        return state
    }
}
