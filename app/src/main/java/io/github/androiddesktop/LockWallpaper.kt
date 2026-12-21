package io.github.androiddesktop

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.widget.ImageView
import java.io.File
import java.io.IOException

/** Read only the selected still image or offline wallpaper cache. Never capture application windows. */
internal fun loadLockWallpaper(state: DesktopCustomization, paper: ImageView, base: ImageView) {
    val app = paper.context.applicationContext
    val selected = when (state.wallpaperMode) {
        DesktopWallpaperMode.BuiltIn -> BUILT_IN_WALLPAPER_ID
        DesktopWallpaperMode.Local -> state.wallpaperActiveUri.takeIf {
            it == BUILT_IN_WALLPAPER_ID || it in state.wallpaperUris
        } ?: state.wallpaperUris.firstOrNull() ?: BUILT_IN_WALLPAPER_ID
        DesktopWallpaperMode.Remote -> {
            val cache = File(app.filesDir, "wallpaper/remote-last.img")
            if (!cache.isFile) return
            Uri.fromFile(cache).toString()
        }
    }
    loadStillWallpaper(paper, selected) { image ->
        for (view in listOf(base, paper)) {
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            view.setImageBitmap(image)
        }
    }
}

internal fun loadStillWallpaper(paper: ImageView, selected: String, ready: (android.graphics.Bitmap) -> Unit) {
    val app = paper.context.applicationContext
    val maxEdge = app.resources.displayMetrics.run { maxOf(widthPixels, heightPixels) }
    CoreIoDispatcher.execute {
        val uri = if (selected == BUILT_IN_WALLPAPER_ID) {
            val packs = DataPackUpdater(app)
            val file = listOf("png", "jpg", "webp").firstNotNullOfOrNull {
                packs.activeOverrideFor("wallpaper/default.$it")
            } ?: return@execute
            Uri.fromFile(file)
        } else Uri.parse(selected)
        if (uri.scheme != "file" && uri.scheme != "content") return@execute
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            inJustDecodeBounds = true
        }
        fun decode() = app.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
        val image = try {
            decode()
            if (options.outWidth <= 0 || options.outHeight <= 0) return@execute
            options.inJustDecodeBounds = false
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge * 2) {
                options.inSampleSize *= 2
            }
            decode()
        } catch (e: IOException) {
            Log.w("LockWallpaper", "Selected wallpaper unavailable", e)
            null
        } catch (e: SecurityException) {
            Log.w("LockWallpaper", "No read access to wallpaper", e)
            null
        } ?: return@execute
        paper.post {
            if (!paper.isAttachedToWindow) return@post
            ready(image)
        }
    }
}
