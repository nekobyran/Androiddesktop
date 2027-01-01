package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences

internal data class WindowLook(
    val image: String? = null,
    val blur: Boolean = true,
    val radiusDp: Int = 22,
)

internal class WindowAppearanceStore(context: Context) {
    // DesktopCustomizationStore keeps its preference keys private.
    private val prefs = context.applicationContext.getSharedPreferences(
        "androiddesktop.customization.v1", Context.MODE_PRIVATE,
    )

    fun resolve(packageName: String): WindowLook {
        val local = prefix(packageName)
        // Saving blur also marks an explicit override when the image is null.
        val key = if (prefs.contains(local + "blur")) local else prefix(GLOBAL)
        val image = prefs.getString(key + "image", null)
        return WindowLook(
            image = image?.takeIf { it == BUILT_IN_WALLPAPER_ID || inGallery(it) },
            blur = prefs.getBoolean(key + "blur", true),
            radiusDp = prefs.getInt(key + "radius", 22),
        )
    }

    fun dialogBlur(): Boolean = prefs.getBoolean(DIALOG_BLUR, true)

    fun setDialogBlur(value: Boolean) {
        prefs.edit().putBoolean(DIALOG_BLUR, value).publish()
    }

    fun save(packageName: String, look: WindowLook) {
        val key = prefix(packageName)
        prefs.edit()
            .putString(key + "image", look.image)
            .putBoolean(key + "blur", look.blur)
            .putInt(key + "radius", look.radiusDp)
            .publish()
    }

    fun reset(packageName: String) {
        val key = prefix(packageName)
        prefs.edit()
            .remove(key + "image")
            .remove(key + "blur")
            .remove(key + "radius")
            .publish()
    }

    private fun prefix(packageName: String) = "window_look.$packageName."

    private fun SharedPreferences.Editor.publish() {
        synchronized(Companion) {
            putLong(REVISION, prefs.getLong(REVISION, 0L) + 1L).apply()
        }
    }

    // A gallery edit can invalidate a selection without touching the window keys.
    fun revision(): Long = synchronized(Companion) {
        val gallery = prefs.getString(GALLERY, null) ?: prefs.getString(LEGACY, null)
        val saved = prefs.getLong(REVISION, 0L)
        if (lastGallery != gallery || lastSaved != saved) {
            lastGallery = gallery
            lastSaved = saved
            generation++
        }
        generation
    }

    private fun inGallery(image: String): Boolean {
        val encoded = prefs.getString(GALLERY, null)
            ?: return image == prefs.getString(LEGACY, null)?.trim()
        return synchronized(Companion) {
            if (cachedGallery != encoded) {
                images = DesktopCoreNative.wallpaperUrisDecode(encoded).toSet()
                cachedGallery = encoded
            }
            image in images
        }
    }

    companion object {
        const val GLOBAL = ""
        private const val DIALOG_BLUR = "window_dialog_blur"
        private const val REVISION = "window_look_revision"
        private const val GALLERY = "wallpaper_uris_json"
        private const val LEGACY = "wallpaper_uri"
        private var lastSaved = 0L
        private var lastGallery: String? = null
        private var generation = 0L
        private var cachedGallery: String? = null
        private var images = emptySet<String>()
    }
}

