package io.github.androiddesktop.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * 文件管理器缩略图：图片按目标尺寸采样解码，视频取首帧，APK 取包内应用图标。
 * 所有解码都在后台线程完成，结果进入按字节数限制的 LRU，避免滚动时反复读盘或 OOM。
 */
class FileThumbnailLoader private constructor(private val context: Context) {
    enum class Kind { Image, Video, Apk, None }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "androiddesktop-file-thumb").apply { isDaemon = true }
    }
    private val cache = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    /** 同一个 key 的并发请求共用一次解码，结果统一分发给所有等待者。 */
    private val waiters = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val lock = Any()

    fun kindOf(name: String): Kind = when (FileFormatRegistry.family(name)) {
        FileFamily.Image -> Kind.Image
        FileFamily.Video -> Kind.Video
        FileFamily.Apk -> Kind.Apk
        else -> Kind.None
    }

    /** 返回 false 表示该文件没有缩略图能力，调用方应保留类型图标。 */
    fun load(path: String, name: String, modifiedAt: Long?, size: Long?, targetPx: Int, callback: (Bitmap?) -> Unit): Boolean {
        val kind = kindOf(name)
        if (kind == Kind.None) return false
        val target = bucket(targetPx)
        val key = "$kind|$path|${modifiedAt ?: 0}|${size ?: 0}|$target"
        cache.get(key)?.let { bitmap ->
            callback(bitmap)
            return true
        }
        synchronized(lock) {
            val pending = waiters[key]
            if (pending != null) {
                pending += callback
                return true
            }
            waiters[key] = mutableListOf(callback)
        }
        val file = File(path)
        executor.execute {
            val bitmap = runCatching { decode(file, kind, target) }.getOrNull()
            if (bitmap != null) cache.put(key, bitmap)
            val targets = synchronized(lock) { waiters.remove(key).orEmpty() }
            mainHandler.post { targets.forEach { it(bitmap) } }
        }
        return true
    }

    private fun decode(file: File, kind: Kind, target: Int): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null
        return when (kind) {
            Kind.Image -> decodeImage(file, target)
            Kind.Video -> decodeVideo(file, target)
            Kind.Apk -> decodeApk(file, target)
            Kind.None -> null
        }
    }

    private fun decodeImage(file: File, target: Int): Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= target) sample *= 2
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = android.graphics.BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        return applyExifOrientation(decoded, file)
    }

    private fun applyExifOrientation(source: Bitmap, file: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) return source
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> matrix.setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.setValues(floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f))
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return source
        }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (rotated !== source) source.recycle()
        return rotated
    }

    @Suppress("DEPRECATION")
    private fun decodeVideo(file: File, target: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, target, target)
                    ?: retriever.getScaledFrameAtTime(1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, target, target)
            } else {
                val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                raw?.let { scaleDown(it, target) }
            }
            frame
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeApk(file: File, target: Int): Bitmap? {
        val manager = context.packageManager
        val info = manager.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        val application = info.applicationInfo ?: return null
        // 归档包不在已安装列表里，必须把 sourceDir 指回 APK 自身才能取到图标。
        application.sourceDir = file.absolutePath
        application.publicSourceDir = file.absolutePath
        val icon = runCatching { manager.getApplicationIcon(application) }.getOrNull() ?: return null
        return drawableToBitmap(icon, target)
    }

    private fun scaleDown(source: Bitmap, target: Int): Bitmap {
        val longest = max(source.width, source.height)
        if (longest <= target) return source
        val ratio = target.toFloat() / longest
        val width = (source.width * ratio).toInt().coerceAtLeast(1)
        val height = (source.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, width, height, true)
        if (scaled !== source) source.recycle()
        return scaled
    }

    private fun drawableToBitmap(drawable: Drawable, target: Int): Bitmap {
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: target
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: target
        val bitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = min(target.toFloat() / width, target.toFloat() / height)
        val left = (target - width * scale) / 2f
        val top = (target - height * scale) / 2f
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        canvas.restore()
        return bitmap
    }

    private fun bucket(targetPx: Int): Int =
        ((targetPx.coerceIn(MIN_TARGET, MAX_TARGET) + BUCKET_STEP - 1) / BUCKET_STEP) * BUCKET_STEP

    companion object {
        private const val CACHE_BYTES = 16 * 1024 * 1024
        private const val MIN_TARGET = 48
        private const val MAX_TARGET = 1024
        private const val BUCKET_STEP = 32

        @Volatile
        private var instance: FileThumbnailLoader? = null

        fun get(context: Context): FileThumbnailLoader =
            instance ?: synchronized(this) {
                instance ?: FileThumbnailLoader(context.applicationContext).also { instance = it }
            }
    }
}
