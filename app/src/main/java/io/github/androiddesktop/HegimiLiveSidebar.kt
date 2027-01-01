package io.github.androiddesktop

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.androiddesktop.files.TabbedFileManagerPanel
import org.json.JSONObject
import java.util.concurrent.Executors

/** Only the selected, visible tab owns a native surface. No bitmap crosses the JS bridge. */
internal class HegimiLiveSidebar(
    private val host: FrameLayout,
    private val actions: HegimiActionPlugins,
    private val activeSession: () -> String,
    private val enabled: (String) -> Boolean,
    private val emit: (JSONObject) -> Unit,
    private val openSelection:(String,android.net.Uri,String)->Unit,
) {
    private val frames = Executors.newSingleThreadExecutor { Thread(it,"hegimi-display-preview").apply { isDaemon = true } }
    private var mounted: View? = null
    private var session = ""
    private var display = -1
    private var generation = 0
    private var files: TabbedFileManagerPanel? = null

    fun sync() {
        if (session != activeSession() || !enabled(HegimiSidebar.PLUGIN) ||
            display >= 0 && !enabled(HegimiActionPlugins.BACKGROUND) ||
            display == 0 && !enabled(HegimiWorkspacePlugins.BROWSER) ||
            display < 0 && !enabled(HegimiWorkspacePlugins.FILES)) {
            hide()
            files?.dispose()
            files = null
        }
    }

    fun hide() {
        generation++
        if (display == 0) {
            (mounted as? FrameLayout)?.apply {
                clearFocus()
                visibility = View.INVISIBLE
                descendantFocusability = FrameLayout.FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        } else mounted?.let { host.removeView(it) }
        mounted = null
        display = -1
    }

    fun dispose() {
        hide()
        files?.dispose()
        files = null
        frames.shutdownNow()
    }

    fun layout(message: JSONObject) {
        val id = message.optString("sessionId")
        if (id != activeSession()) return
        sync()
        val rect = message.optJSONObject("rect") ?: return hide()
        if (!enabled(HegimiSidebar.PLUGIN)) return
        val index = message.optInt("displayId",-1)
        val w = host.width
        val h = host.height - host.paddingBottom
        if (w <= 0 || h <= 0) return hide()
        val x = (rect.getDouble("x") * w).toInt().coerceIn(0,w)
        val y = (rect.getDouble("y") * h).toInt().coerceIn(0,h)
        val width = (rect.getDouble("w") * w).toInt().coerceIn(0,w-x)
        val height = (rect.getDouble("h") * h).toInt().coerceIn(0,h-y)
        if (width < 1 || height < 1) return hide()
        val params = FrameLayout.LayoutParams(width,height).apply { leftMargin=x; topMargin=y }
        if (display == index && mounted != null && mounted?.parent === host) {
            mounted?.layoutParams = params
            return
        }
        hide()
        session = id
        display = index
        val view: View = when {
            index < 0 -> {
                if (!enabled(HegimiWorkspacePlugins.FILES)) return
                val activity = host.context as? MainActivity ?: return
                files ?: activity.agentFilePanel({ file,title -> openSelection(id,android.net.Uri.fromFile(file),title) }) {
                    hide()
                    files?.dispose()
                    files = null
                    emit(JSONObject().put("event","file-panel-closed").put("sessionId",id))
                }.also { files = it }
            }
            !enabled(HegimiActionPlugins.BACKGROUND) -> return
            index == 0 -> actions.browserSurface(id) ?: return
            else -> FrameLayout(host.context)
        }
        mounted = view
        if (view.parent === host) view.layoutParams = params else host.addView(view,params)
        if (index == 0 && view is FrameLayout) {
            view.descendantFocusability = FrameLayout.FOCUS_AFTER_DESCENDANTS
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        view.visibility = View.VISIBLE
        view.bringToFront()
        if (index > 0) stream(view as FrameLayout,id,index,generation)
    }

    private fun stream(parent: FrameLayout,id: String,screen: Int,token: Int) {
        val image = ImageView(host.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val status = TextView(host.context).apply {
            text = "正在连接后台画面…"
            gravity = android.view.Gravity.CENTER
            setTextColor(Material3Tokens.OnSurface)
        }
        parent.addView(image,FrameLayout.LayoutParams(-1,-1))
        parent.addView(status,FrameLayout.LayoutParams(-1,-1))
        fun current() = token == generation && id == activeSession() && mounted === parent
        fun next() {
            if (!current()) return
            if (!parent.isShown || parent.windowVisibility != View.VISIBLE) {
                parent.postDelayed({ next() },350)
                return
            }
            frames.execute {
                val result = runCatching { actions.preview(id,screen) }
                host.post {
                    if (!current()) {
                        result.getOrNull()?.recycle()
                        return@post
                    }
                    result.fold({ frame ->
                        image.setImageBitmap(frame)
                        status.visibility = View.GONE
                    }, { error ->
                        image.setImageDrawable(null)
                        status.text = error.message ?: "无法读取后台画面"
                        status.visibility = View.VISIBLE
                    })
                    parent.postDelayed({ next() },if (result.isSuccess) 80L else 800L)
                }
            }
        }
        parent.post { next() }
    }
}
