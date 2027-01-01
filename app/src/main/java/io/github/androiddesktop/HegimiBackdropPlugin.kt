package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import com.example.liquidglass.LiquidGlassView
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurViewFacade
import eightbitlab.com.blurview.CroppedBlurView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

internal class HegimiBackdropPlugin(
    private val host: FrameLayout,
    private val web: WebView,
    private val pick: ((Uri?, String?) -> Unit) -> Unit,
    private val pickVideo: ((Uri?, String?) -> Unit) -> Unit,
    private val changed: () -> Unit,
    private val report: (String, Boolean) -> Unit,
) {
    private companion object {
        const val BUILTIN = "neko-agent/hegimi-wallpaper.jpg"
        val main = Handler(Looper.getMainLooper())
        var selection = 0L
    }

    private val app = host.context.applicationContext
    private val prefs = app.getSharedPreferences("hegimi_backdrop", Context.MODE_PRIVATE)
    private val source get() = prefs.getString("source", "builtin") ?: "builtin"
    private val radius get() = prefs.getInt("blur", 26)
    private val effect get() = when (val value = prefs.getString("effect", "gaussian")) {
        "glass" -> if (source == "video") "gaussian" else value
        else -> value ?: "gaussian"
    }
    private val desktop get() = (host.context as? MainActivity)?.onboardingBlurTarget
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (enabled) {
            if (windowTint != null) {
                pluginOverride = true
                active = null
            }
            render()
            changed()
        }
    }
    private var enabled = false
    private var disposed = false
    private var pendingPick = -1L
    private var imageKey: String? = null
    private var loading = false
    private var imageTarget: BlurTarget? = null
    private var layer: View? = null
    private var layerTarget: BlurTarget? = null
    private var layerEffect = "off"
    private var layerRadius = 0
    private var blur: BlurViewFacade? = null
    private var active: Boolean? = null
    private var windowTint: Int? = null

    private var windowImage: String? = null
    private var pluginOverride = false
    private val useWindow get() = windowTint != null && !pluginOverride &&
        (windowImage != null || !enabled || (source != "custom" && source != "video"))

    fun setWindowBackdrop(alpha: Int?, image: String?) {
        if (windowTint == alpha && windowImage == image) return
        windowTint = alpha
        windowImage = image
        pluginOverride = false
        active = null
        render()
        changed()
    }
    @Volatile private var thumbnail: ByteArray? = null

    fun preview(): ByteArray? = thumbnail

    fun videoFile(): File? {
        if (source != "video") return null
        val name = prefs.getString("file", null) ?: return null
        return app.getFileStreamPath(name).takeIf { it.isFile }
    }

    fun openWallpaper(): java.io.InputStream? {
        if (source != "custom") return null
        val name = prefs.getString("file", null) ?: return null
        return try {
            app.openFileInput(name)
        } catch (error: java.io.FileNotFoundException) {
            Log.w("HegimiBackdrop", "无法读取自选壁纸", error)
            null
        }
    }

    fun state(): JSONObject {
        if (useWindow) {
            return JSONObject().put("source", "window").put("effect", "off").put("active", true)
                .put("available", true).put("wallpaper", true).put("blur", 0)
        }
        val available = source != "none" || desktop != null
        return JSONObject().put("loading", loading).put("effect", effect).put("source", source).put("blur", radius)
            .put("wallpaper", source != "none").put("available", available)
            .put("glassAvailable", available && source != "video" && DesktopLiquidGlass.available)
            .put("revision", prefs.getLong("revision", 0L)).put("active", active == true)
    }

    fun sync(enabled: Boolean) {
        if (disposed) return
        if (this.enabled != enabled) {
            this.enabled = enabled
            if (enabled) prefs.registerOnSharedPreferenceChangeListener(listener)
            else {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
                pendingPick = -1L
            }
        }
        render()
    }

    fun dispose() {
        sync(false)
        disposed = true
    }

    fun perform(message: JSONObject) {
        if (!enabled) return
        when (message.optString("operation")) {
            "effect" -> {
                val value = message.optString("effect")
                if (value !in setOf("off", "gaussian", "glass") ||
                    value == "glass" && (source == "video" || !DesktopLiquidGlass.available)) {
                    return report("此设备不支持所选背景效果", true)
                }
                prefs.edit().putString("effect", value).apply()
            }
            "blur" -> {
                val value = message.optInt("blur", -1)
                if (value !in 0..26) return report("模糊强度超出范围", true)
                prefs.edit().putInt("blur", value).apply()
            }
            "pick-video" -> {
                val ticket = ++selection
                pendingPick = ticket
                pickVideo { uri, _ ->
                    if (uri != null && current(ticket)) importVideo(uri, ticket)
                }
            }
            "pick" -> {
                val ticket = ++selection
                pendingPick = ticket
                pick { uri, _ ->
                    if (uri != null && current(ticket)) importImage(uri, ticket)
                }
            }
            "clear" -> select("none")
            "builtin" -> select("builtin")
            "reset" -> select("builtin", reset = true)
            else -> report("未知的背景设置", true)
        }
    }

    private fun current(ticket: Long) = enabled && pendingPick == ticket && selection == ticket

    private fun select(value: String, file: String? = null, reset: Boolean = false) {
        selection++
        val old = prefs.getString("file", null)
        val edit = prefs.edit().putString("source", value).putString("file", file)
        edit.putLong("revision", prefs.getLong("revision", 0L) + 1L)
        if (reset) edit.putString("effect", "gaussian").remove("blur")
        edit.apply()
        if (old != null && old != file) discard(old)
    }

    private fun discard(name: String) {
        CoreIoDispatcher.execute {
            val file = File(app.filesDir, name)
            if (name.startsWith("hegimi-wallpaper-") && file.canonicalFile.parentFile == app.filesDir.canonicalFile &&
                file.exists() && !app.deleteFile(name)) {
                Log.w("HegimiBackdrop", "无法清理旧壁纸")
            }
        }
    }

    private fun importVideo(uri: Uri, ticket: Long) {
        val name = "hegimi-wallpaper-${UUID.randomUUID()}.mp4"
        CoreIoDispatcher.execute {
            try {
                val input = checkNotNull(app.contentResolver.openInputStream(uri)) { "无法打开视频" }
                input.use { stream ->
                    app.openFileOutput(name, Context.MODE_PRIVATE).use { stream.copyTo(it) }
                }
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(app.getFileStreamPath(name).absolutePath)
                    check(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes" &&
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "video/mp4") {
                        "请选择 MP4 视频"
                    }
                } finally {
                    metadata.release()
                }
                main.post {
                    if (current(ticket)) select("video", name) else discard(name)
                }
            } catch (error: Exception) {
                discard(name)
                main.post { if (current(ticket)) report("视频导入失败，${error.message}", true) }
            }
        }
    }

    private fun importImage(uri: Uri, ticket: Long) {
        val name = "hegimi-wallpaper-${UUID.randomUUID()}.png"
        CoreIoDispatcher.execute {
            try {
                val bitmap = if (Build.VERSION.SDK_INT >= 28) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val edge = maxOf(info.size.width, info.size.height)
                        if (edge > 2048) decoder.setTargetSize(
                            (info.size.width * 2048L / edge).toInt().coerceAtLeast(1),
                            (info.size.height * 2048L / edge).toInt().coerceAtLeast(1),
                        )
                    }
                } else {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    fun decode() = app.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, options)
                    }
                    decode()
                    options.inJustDecodeBounds = false
                    options.inSampleSize = 1
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) {
                        options.inSampleSize *= 2
                    }
                    checkNotNull(decode()) { "无法解码图片" }
                }
                app.openFileOutput(name, Context.MODE_PRIVATE).use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "无法保存图片" }
                }
                val bytes = previewBytes(bitmap)
                main.post {
                    if (current(ticket)) {
                        applyImage(name, bitmap, bytes)
                        select("custom", name)
                    } else discard(name)
                }
            } catch (error: Exception) {
                discard(name)
                main.post { if (current(ticket)) report("壁纸导入失败，${error.message}", true) }
            }
        }
    }

    private fun previewBytes(bitmap: Bitmap): ByteArray {
        val ratio = minOf(1f, 480f / maxOf(bitmap.width, bitmap.height))
        val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
        return ByteArrayOutputStream().use {
            check(small.compress(Bitmap.CompressFormat.JPEG, 82, it))
            it.toByteArray()
        }
    }

    private fun render() {
        val tint = windowTint.takeIf { useWindow }
        if (tint != null) {
            if (imageTarget != null || layer != null || imageKey != null) clearImage()
            if (active != true) {
                active = true
                host.setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.Surface, tint))
                web.setBackgroundColor(Color.TRANSPARENT)
            }
            return
        }
        val key = if (!enabled) null else when (source) {
            "builtin" -> BUILTIN
            "custom" -> prefs.getString("file", null)
            else -> null
        }
        if (imageKey != key) {
            clearImage()
            imageKey = key
            if (key != null) load(key)
        }
        val video = enabled && source == "video"
        val target = if (!enabled || video) null else if (key == null) desktop else imageTarget
        val style = if (target == null || (effect == "gaussian" && radius == 0)) "off" else effect
        if (layerEffect != style || (style != "off" && layerTarget !== target)) {
            clearLayer()
            if (target != null && style != "off") addEffect(target, style)
        }
        if (style == "gaussian" && layerRadius != radius) {
            blur?.setBlurRadius(radius.toFloat())
            layerRadius = radius
        }
        val visible = video || layer != null || imageTarget != null
        if (visible != active) {
            active = visible
            val color = if (visible) Color.TRANSPARENT else Material3Tokens.Surface
            host.setBackgroundColor(color)
            web.setBackgroundColor(color)
        }
    }

    private fun load(key: String) {
        loading = true
        CoreIoDispatcher.execute {
            try {
                val bitmap = checkNotNull(if (key == BUILTIN) {
                    app.assets.open(BUILTIN).use { BitmapFactory.decodeStream(it) }
                } else app.openFileInput(key).use { BitmapFactory.decodeStream(it) }) { "图片无法解码" }
                val bytes = if (key == BUILTIN) null else previewBytes(bitmap)
                main.post {
                    if (enabled && imageKey == key && imageTarget == null) {
                        applyImage(key, bitmap, bytes)
                        render()
                        changed()
                    }
                }
            } catch (error: Exception) {
                main.post {
                    if (enabled && imageKey == key) {
                        loading = false
                        changed()
                        report("壁纸读取失败，${error.message}", true)
                    }
                }
            }
        }
    }

    private fun applyImage(key: String, bitmap: Bitmap, bytes: ByteArray?) {
        clearImage()
        imageKey = key
        thumbnail = bytes
        imageTarget = BlurTarget(host.context).also { target ->
            val image = ImageView(host.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(bitmap)
            }
            target.addView(image, FrameLayout.LayoutParams(-1, -1))
            host.addView(target, 0, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun addEffect(target: BlurTarget, style: String) {
        // The source and filter are siblings. Never record a filter in its own target.
        layerTarget = target
        layerEffect = style
        try {
            val view: View = if (style == "glass") {
                val glass = DesktopLiquidGlass.create(host.context, 0) as? LiquidGlassView
                    ?: error("液态玻璃不可用")
                glass.backdropSource = target
                glass
            } else CroppedBlurView(host.context).apply {
                layerRadius = radius
                blur = setupWith(target, 1f, false).setOverlayColor(Color.TRANSPARENT).setBlurRadius(layerRadius.toFloat())
            }
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            host.addView(view, if (imageTarget == null) 0 else 1, FrameLayout.LayoutParams(-1, -1))
            layer = view
        } catch (error: RuntimeException) {
            report("背景效果不可用，${error.message}", true)
        }
    }

    private fun clearLayer() {
        blur?.setBlurAutoUpdate(false)
        blur = null
        layer?.let { host.removeView(it) }
        layer = null
        layerTarget = null
        layerEffect = "off"
    }

    private fun clearImage() {
        clearLayer()
        imageTarget?.let { host.removeView(it) }
        imageTarget = null
        imageKey = null
        loading = false
        thumbnail = null
    }
}
