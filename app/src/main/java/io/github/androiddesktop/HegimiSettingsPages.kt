package io.github.androiddesktop

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Checkable
import android.widget.EditText
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.json.JSONArray
import org.json.JSONObject

/** Per-turn handles point only to live controls inside Androiddesktop's own settings. */
internal class HegimiSettingsPages(private val context: Context) {
    companion object {
        const val ID = "official-desktop-settings"
        val names = setOf("settings_catalog", "settings_open", "settings_controls", "settings_apply")

        fun definitions(all: JSONArray) {
            fun tool(name: String, description: String, fields: JSONObject, vararg required: String) {
                val schema = JSONObject().put("type", "object").put("properties", fields)
                    .put("required", JSONArray(required.toList())).put("additionalProperties", false)
                val spec = JSONObject().put("name", name).put("description", description).put("parameters", schema)
                all.put(JSONObject().put("type", "function").put("function", spec))
            }
            fun text() = JSONObject().put("type", "string")
            val page = text().put("enum", JSONArray(DesktopSettingsPanel.Category.entries.map { it.name }))
            tool("settings_catalog", "列出 Androiddesktop 设置分类和设置项名称。可按 page 或 query 过滤。",
                JSONObject().put("page", page).put("query", text()))
            tool("settings_open", "打开自有设置的指定页面，可传 anchor 定位设置项。随后用 settings_controls 查看实际控件。",
                JSONObject().put("page", page).put("anchor", text()), "page")
            tool("settings_controls", "读取当前设置页可用控件、开关和滑块范围。只返回当前会话可操作的控件编号。", JSONObject())
            tool("settings_apply", "点击当前页控件，开关传 checked，滑块传 value，下拉列表传 choice 选项原文。修改后重新读取状态，系统授权由用户完成。",
                JSONObject().put("id", text()).put("checked", JSONObject().put("type", "boolean"))
                    .put("choice", text())
                    .put("value", JSONObject().put("type", "number")), "id")
        }
    }

    private data class Control(val view: WeakReference<View>, val label: String, val page: String)
    private val controls = java.util.concurrent.ConcurrentHashMap<String, Control>()

    fun approval(args: JSONObject): JSONObject {
        val control = controls[args.optString("id")] ?: return args
        return JSONObject(args.toString()).put("page", control.page).put("setting", control.label)
    }

    fun invoke(name: String, args: JSONObject, allowed: () -> Boolean): String {
        val task = FutureTask {
            check(allowed()) { "当前会话或工具权限已改变" }
            val pages = DesktopSettingsPanel.Category.entries
            val page = args.optString("page")
            if (name == "settings_catalog") {
                val query = args.optString("query").trim()
                val result = JSONArray()
                for (entry in pages) {
                    if (page.isNotEmpty() && entry.name != page) continue
                    val labels = SettingsSearch.labels(context, entry)
                    val hits = labels.filter { it.contains(query, true) }
                    val matches = entry.label.contains(query,true) || entry.name.contains(query,true)
                    if (hits.isNotEmpty() || matches) result.put(JSONObject().put("page",entry.name)
                        .put("title",entry.label).put("items",JSONArray(if (matches) labels else hits)))
                }
                return@FutureTask result.toString()
            }
            val host = context as? MainActivity ?: error("当前环境没有设置窗口")
            val panel = host.settingsForAgent(name == "settings_open") ?: error("设置窗口尚未就绪")
            if (name == "settings_open") {
                val category = pages.first { it.name == page }
                require(category != DesktopSettingsPanel.Category.MobileApps ||
                    panel.mobileAppsVisible()) { "自有应用页仅在移动模式可用" }
                controls.clear()
                panel.openPage(page, args.optString("anchor").ifBlank { null })
                return@FutureTask JSONObject().put("page", panel.visiblePage()).toString()
            }
            val root = panel.currentSettingsContent() ?: error("设置页面正在切换，请稍后再读取")
            if (name == "settings_controls") {
                controls.clear()
                val result = JSONArray()
                var heading = ""
                val sensitive = panel.visiblePage() in setOf("Account","Remote","Wifi","Bluetooth","BluetoothPairing")
                fun visit(view: View) {
                    if (!view.isShown || view is EditText) return
                    val text = (view as? TextView)?.text?.toString().orEmpty()
                    if (!sensitive && text.isNotBlank()) heading = text.take(100)
                    val switchRow = view is PreferenceRow && view.hasSwitch
                    if (view.isEnabled && !switchRow && (view.isClickable || view is Checkable || view is SettingsSlider)) {
                        val id = UUID.randomUUID().toString()
                        val label = if (sensitive) "需在设备上确认" else
                            view.contentDescription?.toString()?.ifBlank { null }
                                ?: (view as? PreferenceRow)?.settingLabel ?: heading
                        controls[id] = Control(WeakReference(view),label,panel.visiblePage().orEmpty())
                        val item = JSONObject().put("id",id).put("label",label).put("type",view.javaClass.simpleName)
                        if (view is Checkable) item.put("checked",view.isChecked)
                        if (view is DesktopDropdownField && !sensitive) {
                            view.choices?.let { item.put("options",JSONArray(it())).put("selected",view.selectedLabel) }
                        }
                        if (view is SettingsSlider) {
                            view.createAccessibilityNodeInfo().rangeInfo?.let {
                                item.put("min",it.min).put("max",it.max).put("value",it.current)
                            }
                        }
                        result.put(item)
                    }
                    if (view is ViewGroup && view !is SettingsSlider) {
                        for (i in 0 until view.childCount) visit(view.getChildAt(i))
                    }
                }
                visit(root)
                return@FutureTask JSONObject().put("page",panel.visiblePage()).put("controls",result).toString()
            }
            val control = controls.remove(args.getString("id")) ?: error("请重新读取设置控件")
            val view = control.view.get() ?: error("控件已关闭")
            check(control.page == panel.visiblePage()) { "设置页已经切换" }
            check(view.isShown && view.isEnabled && generateSequence(view) { it.parent as? View }.any { it === root }) {
                "控件已经失效，请重新读取"
            }
            val applied = when (view) {
                is DesktopDropdownField -> {
                    val options = view.choices?.invoke() ?: error("此项需在设备上选择")
                    val choice = args.getString("choice")
                    val index = options.indexOf(choice)
                    require(index >= 0) { "请选择当前列表中的选项" }
                    if (choice != view.selectedLabel) view.onItemSelected(index)
                    true
                }
                is SettingsSlider -> {
                    val target = args.getDouble("value").toFloat()
                    val input = Bundle().apply {
                        putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,target)
                    }
                    view.createAccessibilityNodeInfo().rangeInfo?.current == target ||
                        view.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,input)
                }
                is Checkable -> view.isChecked == args.getBoolean("checked") || view.performClick()
                else -> {
                    require(!args.has("checked") && !args.has("choice") && !args.has("value")) { "控件类型不匹配" }
                    view.performClick()
                }
            }
            JSONObject().put("handled",applied).put("page",panel.visiblePage()).toString()
        }
        Handler(Looper.getMainLooper()).post(task)
        return try {
            task.get(10,TimeUnit.SECONDS)
        } catch (failure: java.util.concurrent.ExecutionException) {
            "错误：" + (failure.cause?.message ?: "设置操作失败")
        } catch (_: TimeoutException) {
            "错误：设置操作未返回，请先检查当前状态"
        } finally {
            task.cancel(false)
        }
    }
}
