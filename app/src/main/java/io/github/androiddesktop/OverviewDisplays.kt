package io.github.androiddesktop

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import org.json.JSONObject

/** Empty selection means the global editor. Screen names match Nyxuri monitor keys. */
data class ScreenPaper(val source: String? = null, val scale: WallpaperScaleMode? = null) {
    companion object {
        fun encode(items: Map<String, ScreenPaper>): String {
            val result = JSONObject()
            for ((key, item) in items) {
                result.put(key, JSONObject().put("image", item.source).put("scale", item.scale?.name))
            }
            return result.toString()
        }

        fun decode(data: String): Map<String, ScreenPaper> {
            val json = JSONObject(data)
            return json.keys().asSequence().associateWith { key ->
                val item = json.getJSONObject(key)
                ScreenPaper(item.optString("image").takeIf { it.isNotEmpty() },
                    WallpaperScaleMode.entries.firstOrNull { it.name == item.optString("scale") })
            }
        }
    }
}

internal fun Display.overviewKey() =
    if (displayId == Display.DEFAULT_DISPLAY) "primary" else "name:$name"

internal fun Display.isDesktopOutput() = displayId != Display.DEFAULT_DISPLAY &&
    name != "androiddesktop-html-wallpaper" &&
    !name.startsWith("Androiddesktop-trusted-") && !name.startsWith("Androiddesktop-shell-") &&
    !name.startsWith("Androiddesktop-mirror-")

internal class OverviewDisplays(private val context: Context) {
    private val manager = context.getSystemService(DisplayManager::class.java)
    var editing = ""

    private fun connected(): Set<String> = buildSet {
        add("primary")
        manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { it.isDesktopOutput() }.forEach { add(it.overviewKey()) }
    }

    fun choices(paper: OverviewPaper): List<String> =
        (listOf("") + connected() + paper.screens.keys + editing).distinct()

    fun label(key: String) = when (key) {
        "" -> context.desktopText("全局默认")
        "primary" -> context.desktopText("主显示器")
        else -> key.removePrefix("name:")
    }

    fun observe(row: View, refresh: () -> Unit) {
        var previous = connected()
        val listener = object : DisplayManager.DisplayListener {
            private fun update() {
                val next = connected()
                if (row.isAttachedToWindow && previous != next) {
                    previous = next
                    refresh()
                }
            }

            override fun onDisplayAdded(displayId: Int) = update()
            override fun onDisplayRemoved(displayId: Int) = update()
            override fun onDisplayChanged(displayId: Int) = update()
        }
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            }
            override fun onViewDetachedFromWindow(v: View) {
                manager.unregisterDisplayListener(listener)
            }
        })
    }
}
