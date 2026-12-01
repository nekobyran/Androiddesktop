package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import com.google.android.material.slider.Slider
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.max
import kotlin.math.min

/** Per-app tile artwork and its persistent document permission. */
internal class DesktopStartTileImages(private val context: Context) {
    data class Style(val uri: String?, val originalSize: Boolean, val zoom: Float)
    data class Decoded(val bitmap: Bitmap, val sourceWidth: Int)

    private val prefs = context.getSharedPreferences("start_tile_images", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun style(key: String) = Style(
        prefs.getString("$key.uri", null),
        prefs.getBoolean("$key.original", false),
        prefs.getFloat("$key.zoom", 1f),
    )

    fun preparePick(key: String) {
        prefs.edit().putString("pending", key).apply()
    }

    fun finishPick(uri: Uri?): String? {
        val key = prefs.getString("pending", null)
        prefs.edit().remove("pending").apply()
        if (key == null || uri == null) return null
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString("$key.uri", uri.toString()).apply()
        return key
    }

    fun showMenu(anchor: View, key: String, choose: () -> Unit, beforeZoom: () -> Unit, changed: () -> Unit) {
        val current = style(key)
        val items = mutableListOf(
            KotlinDesignActionMenu.Item(1, context.getString(R.string.start_tile_choose_image), iconRes = R.drawable.ic_wallpaper_24) {
                preparePick(key)
                choose()
            },
        )
        if (current.uri != null) {
            items += KotlinDesignActionMenu.Item(2, context.getString(R.string.start_tile_adjust_zoom), iconRes = R.drawable.ic_zoom_in_24) {
                beforeZoom()
                showZoomDialog(key, changed)
            }
            items += KotlinDesignActionMenu.Item(3, context.getString(R.string.start_tile_original_size), iconRes = R.drawable.ic_crop_24) {
                prefs.edit().putBoolean("$key.original", true).apply()
                changed()
            }
            items += KotlinDesignActionMenu.Item(4, context.getString(R.string.start_tile_remove_image), iconRes = R.drawable.ic_delete_24) {
                prefs.edit().remove("$key.uri").remove("$key.original").remove("$key.zoom").apply()
                changed()
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }

    private fun showZoomDialog(key: String, changed: () -> Unit) {
        val current = style(key)
        val valueText = TextView(context).apply {
            setTextColor(Material3Tokens.OnSurface)
            text = context.getString(R.string.start_tile_zoom_value, (current.zoom * 100).toInt())
        }
        val slider = Slider(context).apply {
            valueFrom = 50f
            valueTo = 300f
            stepSize = 5f
            value = (current.zoom * 100).coerceIn(valueFrom, valueTo)
            contentDescription = context.getString(R.string.start_tile_adjust_zoom)
            addOnChangeListener { _, value, _ ->
                valueText.text = context.getString(R.string.start_tile_zoom_value, value.toInt())
            }
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(valueText)
            addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        (context as DesktopMaterialDialogHost).showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.start_tile_adjust_zoom),
                message = context.getString(R.string.start_tile_zoom_hint),
                content = body,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(R.string.start_tile_cancel)),
                positiveAction = DesktopMaterialDialogAction("save", context.getString(R.string.start_tile_save)) {
                    prefs.edit().putBoolean("$key.original", false).putFloat("$key.zoom", slider.value / 100f).apply()
                    changed()
                },
                preferredHeightDp = 300,
            ),
        )
    }

    fun load(uri: String, target: Int, width: Int, height: Int, originalSize: Boolean, callback: (Decoded?) -> Unit): Future<*> {
        val app = context.applicationContext
        return worker.submit {
            val image = runCatching {
                val parsed = Uri.parse(uri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                app.contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                require(bounds.outWidth > 0 && bounds.outHeight > 0)
                val orientation = runCatching {
                    app.contentResolver.openInputStream(parsed)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                val swapped = orientation in setOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270)
                // Original-size mode decodes the center region at one source pixel per screen pixel.
                val region = if (originalSize) runCatching {
                    app.contentResolver.openInputStream(parsed)?.use { stream ->
                        val decoder = BitmapRegionDecoder.newInstance(stream, false) ?: return@use null
                        try {
                            val cropWidth = min(bounds.outWidth, if (swapped) height else width).coerceAtLeast(1)
                            val cropHeight = min(bounds.outHeight, if (swapped) width else height).coerceAtLeast(1)
                            val left = (bounds.outWidth - cropWidth) / 2
                            val top = (bounds.outHeight - cropHeight) / 2
                            decoder.decodeRegion(Rect(left, top, left + cropWidth, top + cropHeight), BitmapFactory.Options().apply { inScaled = false })
                        } finally {
                            decoder.recycle()
                        }
                    }
                }.getOrNull() else null
                var sample = 1
                val limit = target.coerceIn(512, 1024)
                val longest = max(bounds.outWidth, bounds.outHeight)
                while (longest / sample > limit) sample *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }
                val decoded = region ?: app.contentResolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, options) }
                    ?: return@runCatching null
                val transform = Matrix()
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> transform.setValues(floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
                    ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> transform.setValues(floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f))
                    ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(270f)
                }
                val rotated = if (transform.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, transform, true)
                if (rotated !== decoded) decoded.recycle()
                rotated.density = Bitmap.DENSITY_NONE
                val sourceWidth = if (region != null) rotated.width else if (swapped) bounds.outHeight else bounds.outWidth
                Decoded(rotated, sourceWidth)
            }.getOrNull()
            anchorHandler.post { callback(image) }
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "androiddesktop-start-tile-images").apply { isDaemon = true }
        }
        private val anchorHandler = android.os.Handler(android.os.Looper.getMainLooper())
    }
}
