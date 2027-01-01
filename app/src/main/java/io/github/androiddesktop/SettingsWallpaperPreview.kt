package io.github.androiddesktop

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.widget.ImageView
import java.io.IOException
import kotlin.math.roundToInt

/** Use one frame for video. Never run an HTML wallpaper inside a settings preview. */
internal fun ImageView.showWallpaperPreview(
    id: String,
    edgeDp: Int,
    cover: Boolean = false,
    onFailure: (() -> Unit)? = null,
) {
    imageTintList = null
    scaleType = ImageView.ScaleType.CENTER_CROP
    if (id == BUILT_IN_WALLPAPER_ID) {
        setImageDrawable(DesktopWallpaperDrawable())
        return
    }
    val placeholder = ColorDrawable(Material3Tokens.SurfaceContainer)
    setImageDrawable(placeholder)
    val edge = (edgeDp * resources.displayMetrics.density).roundToInt()
    val app = context.applicationContext
    val key = id to edge
    val waiting = previews[key]
    val applyImage: (android.graphics.Bitmap?, Boolean) -> Unit = { bitmap, html ->
        if (drawable === placeholder) {
            if (bitmap != null) {
                setImageDrawable(BitmapDrawable(resources, bitmap).apply { isFilterBitmap = false })
            } else if (onFailure != null) {
                onFailure()
            } else if (cover) {
                setImageDrawable(DesktopWallpaperDrawable())
            } else {
                scaleType = ImageView.ScaleType.CENTER
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                setImageResource(if (html) R.drawable.ic_language_24 else R.drawable.ic_wallpaper_24)
                if (!html) androidx.appcompat.widget.TooltipCompat.setTooltipText(this,
                    context.desktopText("无法加载壁纸预览"))
            }
        }
    }
    if (waiting != null) {
        waiting.add(applyImage)
        return
    }
    previews[key] = mutableListOf(applyImage)
    CoreIoDispatcher.execute {
        decodeWallpaperFrame(app, id, edge) { bitmap, html ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                previews.remove(key)?.forEach { it(bitmap, html) }
            }
        }
    }
}

private val previews = mutableMapOf<Pair<String, Int>, MutableList<(android.graphics.Bitmap?, Boolean) -> Unit>>()

internal fun decodeWallpaperFrame(
    app: android.content.Context, id: String, edge: Int, ready: (android.graphics.Bitmap?, Boolean) -> Unit,
) {
    val uri = Uri.parse(id)
    val resolver = app.contentResolver
    var html = false
    val bitmap = try {
        val mime = if (uri.scheme == "content") resolver.getType(uri) else null
        when (WallpaperSourceKind.of(id, mime)) {
            WallpaperSourceKind.Video -> {
                val video = MediaMetadataRetriever()
                try {
                    video.setDataSource(app, uri)
                    if (Build.VERSION.SDK_INT >= 27) {
                        video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge)
                    } else video.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    video.release()
                }
            }
            WallpaperSourceKind.Html -> {
                html = true
                null
            }
            WallpaperSourceKind.Image -> if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > edge) decoder.setTargetSampleSize(longest / edge)
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                options.inJustDecodeBounds = false
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize >= edge * 2) {
                    options.inSampleSize *= 2
                }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            }
        }
    } catch (error: IOException) {
        android.util.Log.w("WallpaperPreview", "无法解码预览文件", error)
        null
    } catch (error: RuntimeException) {
        android.util.Log.w("WallpaperPreview", "无法读取本地壁纸预览，${error.javaClass.simpleName}")
        null
    }
    ready(bitmap, html)
}
