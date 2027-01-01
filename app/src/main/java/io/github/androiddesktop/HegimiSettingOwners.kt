package io.github.androiddesktop

import android.view.KeyEvent
import java.net.URI
import java.net.URISyntaxException
import org.json.JSONArray
import org.json.JSONObject

/** Settings with owners other than the desktop customization record. */
internal class HegimiSettingOwners(private val host: MainActivity.DesktopHost) {
    companion object {
        const val READ = "settings_read"
        const val WRITE = "settings_update"
        private val groups = mapOf(
            "shortcuts" to setOf("action", "key", "ctrl", "alt", "shift", "meta", "reset", "niri"),
            "display" to setOf("mode", "scale", "font"),
            "weather" to setOf("wind", "coordinates", "fahrenheit", "hardwareFahrenheit", "city_query", "city_id"),
            "mobile_apps" to setOf("package", "visible", "add_to_desktop"),
            "file_associations" to setOf("extension", "handler"),
            "profile" to setOf("name", "cover", "pick"),
            "island_apps" to setOf("package", "allowed"),
            "notification_apps" to setOf("package", "allowed"),
            "wallpaper" to setOf("url"),
            "desktop_plugins" to setOf("plugin", "enabled"),
        )
        private val flags = setOf("ctrl", "alt", "shift", "meta", "niri", "reset", "fahrenheit",
            "hardwareFahrenheit", "visible", "add_to_desktop", "allowed", "enabled")
        private val fonts = 80..200 step 5

        fun integer(value: Any?, label: String): Int {
            require(value is Number && value.toDouble() == value.toInt().toDouble()) { "$label 必须是整数" }
            return value.toInt()
        }

        fun wallpaperUrl(input: String): String {
            val text = input.trim()
            val uri = try {
                URI(text)
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("网络壁纸地址格式无效")
            }
            val scheme = uri.scheme?.lowercase()
            require((scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535) &&
                !uri.rawAuthority.endsWith(':')) { "请使用有主机名且不含账号凭据的 HTTP 或 HTTPS 地址" }
            return scheme + text.substring(text.indexOf(':'))
        }

        private fun validate(args: JSONObject): String {
            val group = args.opt("group") as? String ?: error("请指定设置组")
            val keys = groups[group] ?: error("未知设置组")
            for (key in args.keys()) {
                if (key == "group") continue
                require(key in keys) { "包含不属于该设置组的参数" }
                when (key) {
                    "scale", "font" -> integer(args.opt(key), key)
                    in flags -> require(args.opt(key) is Boolean) { "$key 必须是布尔值" }
                    else -> require(args.opt(key) is String) { "$key 必须是字符串" }
                }
            }
            return group
        }

        fun fields(): JSONObject {
            fun type(value: String) = JSONObject().put("type", value)
            val props = JSONObject().put("group", type("string").put("enum", JSONArray(groups.keys)))
            for (key in groups.values.flatten().distinct()) {
                props.put(key, type(if (key in flags) "boolean" else "string"))
            }
            props.put("scale", type("integer").put("minimum", 50).put("maximum", 250).put("multipleOf", 5)
                .put("description", "Android 50–125，Desktop 75–250"))
            props.put("font", type("integer").put("minimum", fonts.first).put("maximum", fonts.last).put("multipleOf", 5))
            props.getJSONObject("mode").put("enum", JSONArray(DesktopDisplayMode.entries.map { it.name }))
            props.getJSONObject("wind").put("enum", JSONArray(WeatherPreferences.WindUnit.entries.map { it.name }))
            props.getJSONObject("city_query").put("description", "单独传城市名，向 Open-Meteo 搜索，不修改已保存的位置")
            props.getJSONObject("city_id").put("description", "单独传本轮搜索结果的 city_id，保存该城市并按天气对话框规则更新预报和空气质量")
            props.getJSONObject("plugin").put("enum", JSONArray(DesktopPlugin.entries.map { it.name }))
            props.getJSONObject("url").put("description", "不含凭据的 HTTP(S) 网络壁纸地址，不传密钥或签名链接")
            return props
        }
    }

    private val activity get() = host.hostActivity

    fun cityArgument(args: JSONObject, field: String): String {
        require(validate(args) == "weather" && args.length() == 2 && args.has(field)) {
            "城市搜索、选择和其他天气设置须分别调用"
        }
        return args.getString(field).trim().also { require(it.isNotEmpty()) { "请提供城市名或本轮城市编号" } }
    }

    fun selectCity(city: WeatherCity): JSONObject {
        WeatherPreferences(activity).city = city
        host.settingsPanels.values.toList().forEach { it.refreshFromStore() }
        return JSONObject().put("group", "weather").put("locationSet", true)
    }

    fun associations(write: Boolean, args: JSONObject): JSONObject {
        require(validate(args) == "file_associations")
        val ext = args.getString("extension").trim().removePrefix(".").lowercase()
        val handler = if (write) args.getString("handler") else null
        val (selected, choices) = host.fileApplicationRouter.associations(ext,handler)
        val items = JSONArray()
        choices.forEach { items.put(JSONObject().put("id",it.id).put("label",it.label)) }
        return JSONObject().put("extension",ext).put("handler",selected).put("options",items)
    }

    fun invoke(write: Boolean, args: JSONObject): JSONObject {
        val group = validate(args)
        val result = when (group) {
            "shortcuts" -> shortcuts(write,args)
            "display" -> display(write,args)
            "weather" -> weather(write,args)
            "wallpaper" -> wallpaper(write, args)
            "desktop_plugins" -> plugins(write, args)
            "mobile_apps" -> apps(write,args)
            "profile" -> profile(write,args)
            "island_apps", "notification_apps" -> island(group,write,args)
            else -> error("未知设置组")
        }
        if (write) host.settingsPanels.values.toList().forEach { it.refreshFromStore() }
        return result.put("group",group)
    }

    private fun wallpaper(write: Boolean, args: JSONObject): JSONObject {
        val store = host.customizationStore
        var state = store.load()
        if (write) {
            val url = wallpaperUrl(args.getString("url"))
            store.save(state.copy(wallpaperMode = DesktopWallpaperMode.Remote, wallpaperUrl = url))
            state = store.load()
            host.notifyHegimiSettingsChanged(state)
        }
        return JSONObject().put("mode", state.wallpaperMode.name).put("urlConfigured", state.wallpaperUrl.isNotBlank())
    }

    private fun plugins(write: Boolean, args: JSONObject): JSONObject {
        val store = host.customizationStore
        var state = store.load()
        if (write) {
            val plugin = DesktopPlugin.entries.firstOrNull { it.name == args.opt("plugin") }
                ?: error("请选择内置桌面插件")
            store.save(plugin.change(state, args.getBoolean("enabled")))
            state = store.load()
            host.notifyHegimiSettingsChanged(state)
        }
        val items = JSONArray()
        for (plugin in DesktopPlugin.entries) {
            items.put(JSONObject().put("plugin", plugin.name).put("title", plugin.title).put("enabled", plugin.enabled(state)))
        }
        return JSONObject().put("plugins", items)
    }

    private fun shortcuts(write: Boolean, args: JSONObject): JSONObject {
        val store = host.shortcutStore
        val action = if (args.has("action")) DesktopShortcutAction.valueOf(args.getString("action")) else null
        if (write) {
            require(!args.has("niri") || args.length() == 2) { "niri 需单独修改" }
            require(!args.optBoolean("reset") || args.length() == 3 && action != null) { "重置仅需 action 和 reset" }
            when {
                args.has("niri") -> store.niriBindings = args.getBoolean("niri")
                args.optBoolean("reset") -> store.reset(requireNotNull(action) { "请指定要重置的快捷键" })
                else -> {
                    requireNotNull(action) { "请先查询快捷键动作" }
                    val key = args.getString("key").uppercase().removePrefix("KEYCODE_")
                    val code = KeyEvent.keyCodeFromString("KEYCODE_$key")
                    require(code != KeyEvent.KEYCODE_UNKNOWN && code != KeyEvent.KEYCODE_BACK) { "无效或保留的按键" }
                    val binding = DesktopShortcut(code,args.optBoolean("ctrl"),args.optBoolean("alt"),
                        args.optBoolean("shift"),args.optBoolean("meta"))
                    require(!binding.isModifierOnly()) { "快捷键不能只有修饰键" }
                    val conflict = store.conflictFor(binding,action)
                    require(conflict == null) { "与 ${conflict?.name} 冲突" }
                    store.save(action,binding)
                }
            }
            host.shortcuts = store.load()
            host.rebuildDesktopChrome()
        }
        val items = JSONArray()
        for ((id,key) in store.load()) {
            if (action != null && id != action) continue
            items.put(JSONObject().put("action",id.name).put("title",activity.getString(id.titleRes))
                .put("key", KeyEvent.keyCodeToString(key.keyCode)).put("ctrl",key.ctrl)
                .put("alt",key.alt).put("shift",key.shift).put("meta",key.meta))
        }
        return JSONObject().put("niri",store.niriBindings).put("bindings",items)
    }

    private fun display(write: Boolean, args: JSONObject): JSONObject {
        val mode = DesktopDisplayMode.valueOf(args.optString("mode",host.customization.displayMode.name))
        val scales = if (mode == DesktopDisplayMode.Desktop) 75..250 step 5 else 50..125 step 5
        if (write) {
            require(args.has("scale") || args.has("font")) { "请指定 scale 或 font" }
            val scale = if (args.has("scale")) args.getInt("scale") else null
            val font = if (args.has("font")) args.getInt("font") else null
            require(scale == null || scale in scales) { "缩放范围为 $scales" }
            require(font == null || font in fonts) { "文字大小应为 80 到 200 的 5 的倍数" }
            if (scale != null) GlobalUiScale.setScale(activity,mode,scale)
            if (font != null) GlobalUiScale.setFont(activity,mode,font)
            host.notifyHegimiSettingsChanged(host.customizationStore.load())
        }
        return JSONObject().put("mode",mode.name).put("scale",GlobalUiScale.scale(activity,mode))
            .put("font",GlobalUiScale.font(activity,mode)).put("scales",JSONArray(scales.toList()))
            .put("fonts", JSONArray(fonts.toList())).put("step", 5)
    }

    private fun weather(write: Boolean, args: JSONObject): JSONObject {
        require(!args.has("city_query") && !args.has("city_id")) { "请通过 settings_update 搜索或选择城市" }
        val store = WeatherPreferences(activity)
        if (write) {
            require(listOf("coordinates","fahrenheit","hardwareFahrenheit","wind").any(args::has))
            val city = args.optString("coordinates").takeIf { it.isNotBlank() }?.let(WeatherPreferences::parseCoordinates)
            val wind = if (args.has("wind")) WeatherPreferences.WindUnit.valueOf(args.getString("wind")) else store.wind
            val f = if (args.has("fahrenheit")) args.getBoolean("fahrenheit") else store.fahrenheit
            val hardware = if (args.has("hardwareFahrenheit")) args.getBoolean("hardwareFahrenheit") else store.hardwareFahrenheit
            if (args.has("coordinates")) store.city = city
            store.wind = wind
            store.fahrenheit = f
            store.hardwareFahrenheit = hardware
        }
        return JSONObject().put("locationSet",store.city != null).put("fahrenheit",store.fahrenheit)
            .put("hardwareFahrenheit",store.hardwareFahrenheit).put("wind",store.wind.name)
            .put("winds",JSONArray(WeatherPreferences.WindUnit.entries.map { it.name }))
    }

    private fun apps(write: Boolean, args: JSONObject): JSONObject {
        val apps = host.builtinDesktopApps().filterNot { it.packageName in setOf(
            "io.github.androiddesktop.internal.settings", "io.github.androiddesktop.internal.nekoagent") }
        val visibility = host.mobileBuiltinVisibility
        if (write) {
            val app = apps.firstOrNull { it.packageName == args.getString("package") } ?: error("请选择可配置的内置应用")
            if (args.optBoolean("add_to_desktop")) {
                require(!args.has("visible")) { "请分开修改可见性和添加桌面图标" }
                require(visibility.isVisible(app.packageName)) { "请先启用此应用" }
                host.addLauncherAppToDesktop(app)
            } else {
                visibility.setVisible(app.packageName,args.getBoolean("visible"))
                host.refreshMobileBuiltinVisibility()
            }
        }
        val items = JSONArray()
        apps.forEach { items.put(JSONObject().put("package",it.packageName).put("label",it.label)
            .put("visible",visibility.isVisible(it.packageName))) }
        return JSONObject().put("apps",items)
    }

    private fun profile(write: Boolean, args: JSONObject): JSONObject {
        val panel = activity.settingsForAgent(false) ?: error("请先用 settings_open 打开 Account")
        require(panel.visiblePage() == "Account") { "请先打开账户设置" }
        if (write) require(args.length() == 2) { "每次只能修改一个账户外观选项" }
        if (write) when {
            args.has("name") -> panel.setProfileName(args.getString("name"))
            args.has("cover") -> panel.setProfileCover(args.getString("cover"))
            else -> {
                val pick = args.getString("pick")
                require(pick == "avatar" || pick == "banner")
                panel.pickProfilePicture(pick == "banner")
                return JSONObject().put("status","requires_user_selection")
            }
        }
        return JSONObject().put("coverChoices",JSONArray(panel.bannerChoices() + "wallpaper"))
            .put("pick",JSONArray(listOf("avatar","banner")))
    }

    private fun island(group: String,write: Boolean,args: JSONObject): JSONObject {
        val finder = group == "island_apps"
        val current = host.customizationStore.load()
        val data = (if (finder) current.finderIslandAllowedPackages else current.notificationIslandBlockedPackages).toMutableSet()
        if (write) {
            val pkg = args.getString("package")
            require(pkg.isNotBlank() && (pkg in data || activity.packageManager.getLaunchIntentForPackage(pkg) != null ||
                DesktopNotificationRepository.snapshot().any { it.packageName == pkg })) { "未知应用" }
            if (args.getBoolean("allowed") == finder) data.add(pkg) else data.remove(pkg)
            val next = if (finder) current.copy(finderIslandAllowedPackages=data)
                else current.copy(notificationIslandBlockedPackages=data.toList())
            host.customizationStore.save(next)
            host.notifyHegimiSettingsChanged(host.customizationStore.load())
        }
        return JSONObject().put(if (finder) "allowedPackages" else "blockedPackages",JSONArray(data.toList()))
    }
}
