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
import com.google.android.material.slider.Slider
import java.io.IOException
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
        val names = setOf("settings_catalog", "settings_open", "settings_controls", "settings_apply",
            HegimiSettingOwners.READ, HegimiSettingOwners.WRITE)

        fun definitions(all: JSONArray) {
            fun tool(name: String, description: String, fields: JSONObject, vararg required: String) {
                val schema = JSONObject().put("type", "object").put("properties", fields)
                    .put("required", JSONArray(required.toList())).put("additionalProperties", false)
                val spec = JSONObject().put("name", name).put("description", description).put("parameters", schema)
                all.put(JSONObject().put("type", "function").put("function", spec))
            }
            fun text() = JSONObject().put("type", "string")
            val page = text().put("enum", JSONArray(DesktopSettingsPanel.Category.entries.map { it.name }))
            tool(HegimiSettingOwners.READ, "读取快捷键、双模式显示比例、天气单位、移动应用、通知应用、账户外观、网络壁纸配置状态、内置桌面插件或文件关联。不返回坐标和壁纸地址。file_associations 需 extension，profile 需先打开 Account。", HegimiSettingOwners.fields(),"group")
            tool(HegimiSettingOwners.WRITE, "每次修改一组。shortcuts 传 action 和按键 key、修饰键或 reset，也可单独传 niri。display 传 mode、scale、font，步长 5。weather 单独传 city_query 搜索，确认目标后单独传本轮结果 city_id 选择。多个同名结果无法区分时请用户确认。也可传 coordinates 或单位。mobile_apps 传 package 和 visible 或 add_to_desktop。file_associations 传 extension 与 handler。profile 传 name、cover 或 pick。两种应用名单传 package 和 allowed。wallpaper 传 url，desktop_plugins 传 plugin 和 enabled。", HegimiSettingOwners.fields(),"group")
            tool("settings_catalog", "列出 Androiddesktop 设置分类和设置项名称。可按 page 或 query 过滤。",
                JSONObject().put("page", page).put("query", text()))
            tool("settings_open", "打开自有设置的指定页面，可传 anchor 定位设置项。随后用 settings_controls 查看实际控件。",
                JSONObject().put("page", page).put("anchor", text()), "page")
            tool("settings_controls", "读取当前设置页可用控件、开关和滑块范围。只返回当前会话可操作的控件编号。", JSONObject())
            tool("settings_apply", "点击当前页控件，开关传 checked，滑块传 value，下拉列表传 choice 选项原文。修改后重新读取状态，系统授权由用户完成。",
                JSONObject().put("id", text()).put("checked", JSONObject().put("type", "boolean"))
                    .put("choice", text())
                    .put("text",text().put("description","编辑非保密的文本控件，应用或保存需另行点击对应按钮"))
                    .put("value", JSONObject().put("type", "integer").put("description", "在 min 到 max 范围内从 min 按 step 递增")), "id")
        }
    }

    private data class Control(val view: WeakReference<View>, val label: String, val page: String)
    private val controls = java.util.concurrent.ConcurrentHashMap<String, Control>()
    private val cities = java.util.concurrent.ConcurrentHashMap<String, WeatherCity>()
    private val sensitivePages = setOf("Account", "Remote", "Wifi", "Bluetooth", "BluetoothPairing", "Diagnostics")

    private fun SettingsSlider.step(): Int {
        val step = (getChildAt(0) as? Slider)?.stepSize?.toInt() ?: 0
        if (step > 0) return step
        // A saved value off the current grid temporarily gives the Material child a zero step.
        return when (contentDescription?.toString()) {
            context.desktopText("壁纸转场时长"), context.desktopText("边缘滚动最大速度"),
            context.desktopText("工作区滚动最大速度") -> 50
            context.desktopText("闲置后隐藏光标") -> 100
            context.desktopText("前景层对比度"), context.desktopText("边框不透明度") -> 5
            context.desktopText("圆角程度"), context.desktopText("边缘滚动延迟"),
            context.desktopText("工作区滚动延迟") -> 10
            else -> 1
        }
    }

    private fun SettingsSlider.minimum(page: String, low: Int): Int =
        if (page == "TopBar" && low == 48 && contentDescription?.toString() == context.desktopText("高度")) 56 else low

    private fun inputLabel(page: String?, view: EditText): String? {
        if (!view.isEnabled || view.keyListener == null ||
            view.transformationMethod is android.text.method.PasswordTransformationMethod) return null
        val label = when (page) {
            "Wallpaper" -> "网络壁纸 URL"
            "Appearance" -> "自定义 Material 种子色"
            "Region" -> "坐标"
            else -> return null
        }
        return context.desktopText(label).takeIf { it == view.contentDescription?.toString() }
    }

    private fun validateInput(page: String, text: String): String = when (page) {
        "Wallpaper" -> HegimiSettingOwners.wallpaperUrl(text)
        "Region" -> text.also { WeatherPreferences.parseCoordinates(it) }
        "Appearance" -> text.trim().also {
            require(it.matches(Regex("#?[0-9a-fA-F]{6}"))) { "请输入六位 RGB 颜色" }
        }
        else -> error("此项需要在设备上填写")
    }

    private fun validateWallpaperButton(view: View) {
        if (view.contentDescription?.toString() != context.desktopText("应用网络壁纸")) return
        val parent = view.parent as? ViewGroup ?: error("壁纸输入框已失效")
        fun findInput(group: ViewGroup): EditText? {
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child is EditText && inputLabel("Wallpaper", child) != null) return child
                if (child is ViewGroup) findInput(child)?.let { return it }
            }
            return null
        }
        val field = findInput(parent) ?: error("请重新读取壁纸设置")
        val value = HegimiSettingOwners.wallpaperUrl(field.text.toString())
        if (value != field.text.toString()) field.setText(value)
    }

    fun approval(args: JSONObject): JSONObject {
        val safe = JSONObject(args.toString())
        for (key in listOf("text", "url", "coordinates", "name", "city_query", "city_id")) {
            if (safe.has(key)) safe.put(key, "已隐藏输入内容")
        }
        if (args.optString("group") == "weather") {
            if (args.has("city_query")) safe.put("用途", "向 Open-Meteo 发送城市名搜索，不读取设备位置")
            if (args.has("city_id")) safe.put("用途", "保存选中的城市，并使用该城市坐标向 Open-Meteo 查询预报与空气质量")
        }
        val control = controls[args.optString("id")] ?: return safe
        return safe.put("page", control.page).put("setting", control.label)
    }

    private fun searchCities(query: String, allowed: () -> Boolean): String {
        val matches = try {
            DesktopWeatherData.search(query)
        } catch (failure: IOException) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            return "错误：天气城市搜索失败，请检查网络后重试"
        }
        if (!allowed()) return AgentEngine.DENIED
        val items = JSONArray()
        for (city in matches) {
            val id = UUID.randomUUID().toString()
            cities[id] = city
            items.put(JSONObject().put("city_id", id).put("label", city.label))
        }
        return JSONObject().put("group", "weather").put("results", items).toString()
    }

    private fun refreshWeather(city: WeatherCity, allowed: () -> Boolean, result: JSONObject): String {
        val app = context.applicationContext
        fun refresh(load: () -> Unit): String {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (!allowed() || WeatherPreferences(app).city != city) return "skipped"
            return try {
                load()
                "ready"
            } catch (_: IOException) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                "unavailable"
            } catch (_: IllegalArgumentException) {
                "invalid_response"
            } catch (_: org.json.JSONException) {
                "invalid_response"
            }
        }
        result.put("forecast", refresh { DesktopWeatherData.forecast(app, city, false) })
        result.put("air", refresh { DesktopWeatherData.air(app, city, false) })
        return result.toString()
    }

    fun invoke(name: String, args: JSONObject, allowed: () -> Boolean): String {
        val host = context as? MainActivity ?: return "错误：当前环境没有设置窗口"
        val owned = name == HegimiSettingOwners.READ || name == HegimiSettingOwners.WRITE
        val write = name == HegimiSettingOwners.WRITE
        var selection: String? = null
        if (write && args.optString("group") == "weather" && (args.has("city_query") || args.has("city_id"))) {
            if (Looper.myLooper() == Looper.getMainLooper()) return "错误：天气查询需要在工作线程执行"
            if (!allowed()) return AgentEngine.DENIED
            try {
                if (args.has("city_query")) {
                    val query = host.settingsOperations.cityArgument(args, "city_query")
                    return searchCities(query, allowed)
                }
                selection = host.settingsOperations.cityArgument(args, "city_id")
            } catch (failure: IllegalArgumentException) {
                return "错误：" + failure.message
            }
        }
        val selectedCity = selection?.let { cities[it] ?: return "错误：城市编号无效或已过期，请重新搜索" }
        if (owned && args.optString("group") == "file_associations") {
            if (!allowed()) return AgentEngine.DENIED
            return try {
                host.settingsOperations.associations(write,args).toString()
            } catch (failure: Exception) {
                if (failure is InterruptedException) throw failure
                "错误：" + (failure.message ?: "默认应用操作失败")
            }
        }
        val task = FutureTask {
            check(allowed()) { "当前会话或工具权限已改变" }
            if (selection != null && selectedCity != null) {
                check(cities.remove(selection, selectedCity)) { "该城市编号已使用，请重新搜索" }
                return@FutureTask host.settingsOperations.selectCity(selectedCity).toString()
            }
            if (owned) return@FutureTask host.settingsOperations.invoke(write,args).toString()
            val pages = DesktopSettingsPanel.Category.entries
            val page = args.optString("page")
            if (name == "settings_catalog") {
                val query = args.optString("query").trim()
                val result = JSONArray()
                for (entry in pages) {
                    if (page.isNotEmpty() && entry.name != page) continue
                    val labels = SettingsSearch.labels(context, entry)
                    val matches = entry.label.contains(query, true) || entry.name.contains(query, true)
                    val hits = if (matches) labels else labels.filter { SettingsSearch.matchesLabel(context, it, query) }
                    if (!matches && hits.isEmpty() && !entry.subtitle.contains(query, true) &&
                        !DesktopText.english(context, entry.subtitle).contains(query, true)) continue
                    result.put(JSONObject().put("page",entry.name)
                        .put("title",entry.label).put("items",JSONArray(hits.ifEmpty { labels })))
                }
                return@FutureTask result.toString()
            }
            val panel = host.settingsForAgent(name == "settings_open") ?: error("设置窗口尚未就绪")
            if (name == "settings_open") {
                val category = pages.firstOrNull { it.name == page } ?: error("请选择有效的设置分类")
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
                val sensitive = panel.visiblePage() in sensitivePages
                fun visit(view: View) {
                    if (!view.isShown) return
                    if (view is EditText) {
                        val label = inputLabel(panel.visiblePage(), view) ?: return
                        val id = UUID.randomUUID().toString()
                        controls[id] = Control(WeakReference(view),label,panel.visiblePage().orEmpty())
                        result.put(JSONObject().put("id",id).put("label",label).put("type","text"))
                        return
                    }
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
                                item.put("min",view.minimum(panel.visiblePage().orEmpty(), it.min.toInt()))
                                    .put("max",it.max.toInt()).put("step",view.step()).put("value",it.current.toInt())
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
            require(name == "settings_apply") { "未知设置工具" }
            val control = controls.remove(args.getString("id")) ?: error("请重新读取设置控件")
            val view = control.view.get() ?: error("控件已关闭")
            check(control.page == panel.visiblePage()) { "设置页已经切换" }
            check(view.isShown && view.isEnabled && generateSequence(view) { it.parent as? View }.any { it === root }) {
                "控件已经失效，请重新读取"
            }
            val argument = when (view) {
                is EditText -> "text"
                is DesktopDropdownField -> "choice"
                is SettingsSlider -> "value"
                is Checkable -> "checked"
                else -> null
            }
            require(args.keys().asSequence().all { it == "id" || it == argument } &&
                (argument == null || args.has(argument))) { "控件类型与参数不匹配" }
            val applied = when (view) {
                is EditText -> {
                    require(inputLabel(control.page, view) == control.label) { "编辑控件已改变" }
                    val value = validateInput(control.page, args.opt("text") as? String ?: error("需要字符串"))
                    view.setText(value)
                    view.text.toString() == value
                }
                is DesktopDropdownField -> {
                    val options = view.choices?.invoke() ?: error("此项需在设备上选择")
                    require(control.page !in sensitivePages) { "请在设备上选择此项" }
                    val choice = args.opt("choice") as? String ?: error("请选择列表中的选项")
                    val index = options.indexOf(choice)
                    require(index >= 0) { "请选择当前列表中的选项" }
                    if (choice != view.selectedLabel) view.onItemSelected(index)
                    true
                }
                is SettingsSlider -> {
                    val target = HegimiSettingOwners.integer(args.opt("value"), "滑块值")
                    val range = checkNotNull(view.createAccessibilityNodeInfo().rangeInfo) { "无法读取滑块范围" }
                    val low = view.minimum(control.page, range.min.toInt())
                    val high = range.max.toInt()
                    val step = view.step()
                    require(target in low..high && (target - low) % step == 0) {
                        "滑块范围为 $low 到 $high，步长为 $step"
                    }
                    val input = Bundle().apply {
                        putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,target.toFloat())
                    }
                    range.current == target.toFloat() ||
                        (view.performAccessibilityAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,input) &&
                            view.createAccessibilityNodeInfo().rangeInfo?.current == target.toFloat())
                }
                is Checkable -> {
                    val target = args.opt("checked") as? Boolean ?: error("开关需要布尔值")
                    view.isChecked == target || (view.performClick() && view.isChecked == target)
                }
                else -> {
                    if (control.page == "Wallpaper") validateWallpaperButton(view)
                    view.performClick()
                }
            }
            JSONObject().put("handled",applied).put("page",panel.visiblePage()).apply {
                if (view is Checkable) put("checked",view.isChecked)
                if (view is DesktopDropdownField && control.page !in sensitivePages) put("selected",view.selectedLabel)
                if (view is SettingsSlider) put("value",view.createAccessibilityNodeInfo().rangeInfo?.current)
            }.toString()
        }
        Handler(Looper.getMainLooper()).post(task)
        return try {
            val response = task.get(10,TimeUnit.SECONDS)
            if (selectedCity == null) response else refreshWeather(selectedCity, allowed, JSONObject(response))
        } catch (failure: java.util.concurrent.ExecutionException) {
            "错误：" + (failure.cause?.message ?: "设置操作失败")
        } catch (_: TimeoutException) {
            "错误：设置操作未返回，请先检查当前状态"
        } finally {
            task.cancel(false)
        }
    }
}
