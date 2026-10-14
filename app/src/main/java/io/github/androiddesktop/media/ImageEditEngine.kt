package io.github.androiddesktop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class ImageSourceInfo(val width: Int, val height: Int, val orientation: Int, val mimeType: String) {
    val swapsAxes get() = orientation in 5..8
    fun editedWidth(state: ImageEditState) = if (swapsAxes.xor(state.quarterTurns % 2 == 1)) height else width
    fun editedHeight(state: ImageEditState) = if (swapsAxes.xor(state.quarterTurns % 2 == 1)) width else height
}

data class ImageExportResult(val width: Int, val height: Int, val bytes: Long)

/** Native pixel/codec operations, independent of the UI and its sampled preview bitmap. */
object ImageEditEngine {
    private val exportGate = java.util.concurrent.Semaphore(1, true)
    fun readInfo(context: Context, source: Uri): ImageSourceInfo {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(source).use { input ->
            BitmapFactory.decodeStream(input ?: throw FileNotFoundException(source.toString()), null, options)
        }
        require(options.outWidth > 0 && options.outHeight > 0) { "无法解码此图片格式" }
        val mime = options.outMimeType.orEmpty()
        val orientation = if (mime in setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif")) {
            context.contentResolver.openInputStream(source).use { input ->
                ExifInterface(input ?: throw FileNotFoundException(source.toString()))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } else ExifInterface.ORIENTATION_NORMAL
        return ImageSourceInfo(options.outWidth, options.outHeight, orientation, mime)
    }

    /** Mirrors and quarter-turns use the same matrix for preview, crop hit testing, and export. */
    fun transform(width: Int, height: Int, orientation: Int, state: ImageEditState, result: Matrix = Matrix()): Matrix {
        result.reset()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> result.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> result.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> result.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> result.setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
            ExifInterface.ORIENTATION_ROTATE_90 -> result.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> result.setValues(floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f))
            ExifInterface.ORIENTATION_ROTATE_270 -> result.setRotate(270f)
        }
        result.postRotate(state.quarterTurns * 90f)
        result.postScale(if (state.flipHorizontal) -1f else 1f, if (state.flipVertical) -1f else 1f)
        val bounds = RectF(0f, 0f, width.toFloat(), height.toFloat())
        result.mapRect(bounds)
        result.postTranslate(-bounds.left, -bounds.top)
        return result
    }

    fun colorFilter(state: ImageEditState): ColorMatrixColorFilter {
        val c = state.contrast
        val offset = 128f * (1f - c) + state.brightness * 255f
        return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, offset, 0f, c, 0f, 0f, offset,
            0f, 0f, c, 0f, offset, 0f, 0f, 0f, 1f, 0f,
        )))
    }

    fun export(context: Context, source: Uri, state: ImageEditState, target: Uri,
        cancellation: MediaExportCancellation = MediaExportCancellation()): ImageExportResult {
        try { exportGate.acquire() } catch (_: InterruptedException) { throw CancellationException() }
        try { return exportSerial(context, source, state, target, cancellation) }
        finally { exportGate.release() }
    }

    @Suppress("DEPRECATION")
    private fun exportSerial(context: Context, source: Uri, state: ImageEditState, target: Uri,
        cancellation: MediaExportCancellation): ImageExportResult {
        require(target.scheme == "file") { "请选择应用内文件夹作为导出位置" }
        val destination = File(requireNotNull(target.path)).canonicalFile
        require(source != target && (source.scheme != "file" || File(requireNotNull(source.path)).canonicalFile != destination)) {
            "请保存到不同的文件，原图将保留"
        }
        MediaSourceIdentity.requireDifferent(context, listOf(source), destination)
        val format = when (destination.extension.lowercase(java.util.Locale.ROOT)) {
            "png" -> Bitmap.CompressFormat.PNG
            "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
            else -> throw IllegalArgumentException("导出文件名需要使用 .png 或 .jpg 后缀")
        }
        fun checkCancelled() { if (cancellation.isCancelled || Thread.currentThread().isInterrupted) throw CancellationException() }
        checkCancelled()
        val info = readInfo(context, source)
        val fullWidth = info.editedWidth(state)
        val fullHeight = info.editedHeight(state)
        val crop = Rect((state.crop.left * fullWidth).roundToInt(), (state.crop.top * fullHeight).roundToInt(),
            (state.crop.right * fullWidth).roundToInt(), (state.crop.bottom * fullHeight).roundToInt())
        require(crop.width() > 0 && crop.height() > 0) { "裁剪区域至少需要一个像素" }
        val matrix = transform(info.width, info.height, info.orientation, state)
        val inverse = Matrix()
        check(matrix.invert(inverse))
        val sourceRect = RectF(crop)
        inverse.mapRect(sourceRect)
        val region = Rect(floor(sourceRect.left).toInt().coerceAtLeast(0), floor(sourceRect.top).toInt().coerceAtLeast(0),
            ceil(sourceRect.right).toInt().coerceAtMost(info.width), ceil(sourceRect.bottom).toInt().coerceAtMost(info.height))
        val useRegion = info.mimeType in setOf("image/jpeg", "image/png", "image/webp")
        val decodedPixels = if (useRegion) region.width().toLong() * region.height() else info.width.toLong() * info.height
        val requiredBytes = (decodedPixels + crop.width().toLong() * crop.height()) * 4L
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
        require(requiredBytes < available * 3L / 4L) { "此原图编辑需要 ${requiredBytes / 1048576} MiB 内存；请缩小裁剪区域后导出" }
        val decodeOptions = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false }
        val decoded = context.contentResolver.openInputStream(source).use { input ->
            val stream = input ?: throw FileNotFoundException(source.toString())
            if (useRegion) {
                val decoder = BitmapRegionDecoder.newInstance(stream, false)
                    ?: throw IOException("无法读取原图区域")
                try { decoder.decodeRegion(region, decodeOptions) } finally { decoder.recycle() }
            } else BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IOException("无法解码原图像素")
        var output: Bitmap? = null
        var temporary: File? = null
        try {
            checkCancelled()
            output = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            if (format == Bitmap.CompressFormat.JPEG) canvas.drawColor(Color.WHITE)
            val localToOutput = Matrix()
            if (useRegion) localToOutput.setTranslate(region.left.toFloat(), region.top.toFloat())
            localToOutput.postConcat(matrix)
            localToOutput.postTranslate(-crop.left.toFloat(), -crop.top.toFloat())
            canvas.drawBitmap(decoded, localToOutput, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = colorFilter(state) })
            checkCancelled()
            val encodedFile = File.createTempFile(".image-edit-", ".tmp", requireNotNull(destination.parentFile))
            temporary = encodedFile
            FileOutputStream(encodedFile).use { sink ->
                check(output.compress(format, 95, sink)) { "图片编码失败" }
                sink.fd.sync()
            }
            ExifInterface(encodedFile).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                saveAttributes()
            }
            FileOutputStream(encodedFile, true).use { it.fd.sync() }
            checkCancelled()
            MediaSourceIdentity.requireDifferent(context, listOf(source), destination)
            cancellation.commit { Os.rename(encodedFile.absolutePath, destination.absolutePath) }
            temporary = null
            return ImageExportResult(crop.width(), crop.height(), destination.length())
        } finally {
            temporary?.delete()
            output?.recycle()
            decoded.recycle()
        }
    }
}
