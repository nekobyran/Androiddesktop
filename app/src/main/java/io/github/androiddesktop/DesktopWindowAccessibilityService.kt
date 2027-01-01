package io.github.androiddesktop

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject

/** Standard, user-enabled service. Events are ignored; a tree is read only for an explicit request. */
class DesktopWindowAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeService === this) activeService = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun observeDisplay(displayId: Int): JSONObject =
        EmbeddedAccessibilitySnapshot.fromWindows(displayId, windowsOnAllDisplays.get(displayId).orEmpty())

    companion object {
        @Volatile private var activeService: DesktopWindowAccessibilityService? = null

        internal fun showRecentsFromDock(): Boolean =
            activeService?.performGlobalAction(GLOBAL_ACTION_RECENTS) == true

        internal fun lockAvailable() = Build.VERSION.SDK_INT >= 28 && activeService != null

        /** Only called from the foreground lock activity after the user confirms. */
        internal fun lockFromUserAction(): Boolean = Build.VERSION.SDK_INT >= 28 &&
            activeService?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true

        @RequiresApi(Build.VERSION_CODES.R)
        internal fun observe(context: Context, displayId: Int): JSONObject {
            val enabled = try {
                val manager = context.getSystemService(AccessibilityManager::class.java)
                manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    ?.any { info ->
                        info.resolveInfo?.serviceInfo?.let { service ->
                            service.packageName == context.packageName &&
                                service.name == DesktopWindowAccessibilityService::class.java.name
                        } == true
                    } == true
            } catch (error: RuntimeException) {
                return EmbeddedAccessibilitySnapshot.unavailable(
                    displayId, "无法检查无障碍服务状态：${error.message ?: error.javaClass.simpleName}",
                )
            }
            if (!enabled) return EmbeddedAccessibilitySnapshot.unavailable(
                displayId, "请在系统设置的无障碍中启用 Androiddesktop 窗口观察服务",
            )
            val service = activeService ?: return EmbeddedAccessibilitySnapshot.unavailable(
                displayId, "无障碍服务已启用，系统尚未连接",
            )
            return try {
                service.observeDisplay(displayId)
            } catch (error: RuntimeException) {
                EmbeddedAccessibilitySnapshot.unavailable(
                    displayId, "读取窗口无障碍信息失败：${error.message ?: error.javaClass.simpleName}",
                )
            }
        }
    }
}

/** JSON fields match the existing CORE observation, bounded to one requested display. */
internal object EmbeddedAccessibilitySnapshot {
    private const val MAX_NODES = 300

    fun unavailable(displayId: Int, reason: String): JSONObject = JSONObject()
        .put("display_id", displayId)
        .put("available", false)
        .put("reason", reason)
        .put("windows", JSONArray())
        .put("nodes", JSONArray())
        .put("truncated", false)

    @Suppress("DEPRECATION")
    fun fromWindows(displayId: Int, windows: List<AccessibilityWindowInfo>): JSONObject {
        val nodes = JSONArray()
        val windowInfo = JSONArray()
        windows.forEach { window ->
            val root = window.root
            windowInfo.put(JSONObject().put("id", window.id).put("type", window.type)
                .put("focused", window.isFocused).put("has_root", root != null))
            if (root != null) try {
                appendNode(root, -1, window.id, nodes)
            } finally {
                root.recycle()
            }
        }
        return JSONObject().put("display_id", displayId)
            .put("available", nodes.length() > 0)
            .put("reason", if (nodes.length() > 0) JSONObject.NULL else "no accessible interactive window on this display")
            .put("windows", windowInfo).put("nodes", nodes)
            .put("truncated", nodes.length() >= MAX_NODES)
    }

    @Suppress("DEPRECATION")
    internal fun appendNode(node: AccessibilityNodeInfo, parent: Int, windowId: Int, nodes: JSONArray) {
        if (nodes.length() >= MAX_NODES) return
        val index = nodes.length()
        val bounds = Rect().also(node::getBoundsInScreen)
        val item = JSONObject().put("index", index).put("parent", parent).put("window_id", windowId)
            .put("class", node.className.toString()).put("package", node.packageName.toString())
            .put("resource_id", node.viewIdResourceName)
            .put("bounds", JSONObject().put("left", bounds.left).put("top", bounds.top)
                .put("right", bounds.right).put("bottom", bounds.bottom))
            .put("clickable", node.isClickable).put("enabled", node.isEnabled)
            .put("focused", node.isFocused).put("scrollable", node.isScrollable)
            .put("password", node.isPassword)
        if (!node.isPassword) {
            node.text?.let { item.put("text", it.toString()) }
            node.contentDescription?.let { item.put("description", it.toString()) }
        }
        nodes.put(item)
        for (childIndex in 0 until node.childCount) {
            if (nodes.length() >= MAX_NODES) break
            val child = node.getChild(childIndex) ?: continue
            try { appendNode(child, index, windowId, nodes) } finally { child.recycle() }
        }
    }
}
