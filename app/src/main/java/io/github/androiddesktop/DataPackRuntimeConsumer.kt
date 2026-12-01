package io.github.androiddesktop

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 数据包运行时消费端（需求 15）：把数据包内 config / web / scripts 三类内容
 * 真正暴露给主题、布局、内置 WebView 与终端使用。
 *
 * 全部读取都走 [DataPackUpdater] 现有的 active.json 指针机制
 * （[DataPackUpdater.activeDir] / [DataPackUpdater.resolveAsset] / activeOverrideFor），
 * 未安装或未激活数据包时一律返回 null / 空列表，不抛异常，调用方回退内置行为。
 */
class DataPackRuntimeConsumer(context: Context) {

    private val appContext = context.applicationContext
    private val updater = DataPackUpdater(appContext)

    /** 脚本执行结果：success 表示退出码为 0；output 已按 4KB 截断。 */
    data class ScriptResult(
        val success: Boolean,
        val output: String,
        val exitCode: Int,
    )

    /** 是否有生效中的数据包。 */
    fun isActive(): Boolean = updater.activeDir() != null

    /** 生效数据包的根目录；未激活时 null。 */
    fun dataPackRoot(): File? = updater.activeDir()

    // ---------------------------------------------------------------- config/

    /**
     * 读取数据包 config/ 目录下全部 json 的配置项，键使用点分路径。
     *
     * 支持三种写法（同时生效，优先级：文件名命名空间 > 裸路径）：
     *  - app.json 里 {"accentColor": "#7C5CFF"} → "accentColor"
     *  - wallpaper.json 里 {"blur": 12} → "wallpaper.blur"（也可用裸 "blur"）
     *  - 嵌套对象 {"dock": {"size": 56}} → "dock.size"
     *
     * 未激活、键不存在或值为空时返回 null。数字 / 布尔 / 对象 / 数组会被转成字符串。
     */
    fun getConfigString(key: String): String? {
        val flat = configMap() ?: return null
        val normalized = key.trim()
        if (normalized.isEmpty()) return null
        return flat[normalized]
    }

    /** 数据包 config 中可用的全部键（含命名空间键与裸键），未激活时为空列表。 */
    fun keys(): List<String> {
        val flat = configMap() ?: return emptyList()
        return flat.keys.sorted()
    }

    /** 读取并展开 config/ 下所有 json；未激活或没有配置时返回 null。 */
    fun configMap(): Map<String, String>? {
        val dir = updater.activeDir() ?: return null
        val configDir = File(dir, "config")
        if (!configDir.isDirectory) return null
        val files = configDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) return null
        val out = LinkedHashMap<String, String>()
        for (file in files) {
            val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: continue
            val namespace = file.name.substringBeforeLast('.').trim()
            flatten(json, "", out)
            // 追加带文件命名空间的别名，便于 "wallpaper.blur" / "dock.size" 这类读取。
            if (namespace.isNotEmpty() && !namespace.equals("app", ignoreCase = true)) {
                val namespaced = LinkedHashMap<String, String>()
                flatten(json, namespace, namespaced)
                for ((k, v) in namespaced) if (!out.containsKey(k)) out[k] = v
            }
        }
        return if (out.isEmpty()) null else out
    }

    private fun flatten(source: JSONObject, prefix: String, out: MutableMap<String, String>) {
        val iterator = source.keys()
        while (iterator.hasNext()) {
            val name = iterator.next()
            val path = if (prefix.isEmpty()) name else "$prefix.$name"
            when (val value = source.opt(name)) {
                is JSONObject -> flatten(value, path, out)
                is JSONArray -> out[path] = value.toString()
                null, JSONObject.NULL -> Unit
                else -> out[path] = value.toString()
            }
        }
    }

    // ---------------------------------------------------------------- web/

    /**
     * 数据包 web/ 目录，可直接作为内置 WebView 的本地静态根
     * （配合 WebAppRuntimePanel 的 loopback 服务或 file:// 加载）。
     * 未激活或目录不存在时返回 null。
     */
    fun dataPackWebRoot(): File? {
        val dir = updater.activeDir() ?: return null
        val web = File(dir, "web")
        return web.takeIf { it.isDirectory }
    }

    /** web/ 目录下的入口文件（默认 index.html），供直接加载。 */
    fun dataPackWebEntry(): File? {
        val root = dataPackWebRoot() ?: return null
        return listOf("index.html", "index.htm").firstNotNullOfOrNull { name ->
            File(root, name).takeIf { it.isFile }
        }
    }

    // ---------------------------------------------------------------- scripts/

    /** 数据包 scripts/ 目录下的全部可执行脚本文件，未激活时为空列表。 */
    fun dataPackScripts(): List<File> {
        val dir = updater.activeDir() ?: return emptyList()
        val scripts = File(dir, "scripts")
        if (!scripts.isDirectory) return emptyList()
        return scripts.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            .orEmpty()
    }

    /**
     * 用系统 sh 执行数据包内 scripts/[name]，工作目录为数据包根目录，
     * 超时 10s，捕获的合并输出最多保留 4KB。
     * 未激活、脚本不存在或名称非法时返回 null（不抛异常）。
     */
    fun runDataPackScript(context: Context, name: String): ScriptResult? {
        val safeName = name.trim().replace('\\', '/')
        if (safeName.isEmpty() || safeName.contains("..") || safeName.contains('/')) return null
        val script = updater.resolveAsset("scripts/$safeName") ?: return null
        val workDir = updater.activeDir() ?: return null
        val builder = ProcessBuilder("/system/bin/sh", script.absolutePath)
        builder.directory(workDir)
        builder.redirectErrorStream(true)
        builder.environment().apply {
            put("HOME", workDir.absolutePath)
            put("PWD", workDir.absolutePath)
            put("TMPDIR", context.applicationContext.cacheDir.absolutePath)
            put("PATH", "/sbin:/system/sbin:/system/bin:/system/xbin:/vendor/bin")
            put("DATAPACK_ROOT", workDir.absolutePath)
        }
        return runCatching {
            val process = builder.start()
            val buffer = StringBuilder()
            val reader = Thread({
                runCatching {
                    process.inputStream.bufferedReader().use { input ->
                        val chunk = CharArray(2048)
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0) break
                            // 只保留前 4KB，避免脚本狂刷输出占用内存。
                            if (buffer.length < MAX_SCRIPT_OUTPUT_CHARS) {
                                buffer.append(chunk, 0, read.coerceAtMost(MAX_SCRIPT_OUTPUT_CHARS - buffer.length))
                            }
                        }
                    }
                }
            }, "Androiddesktop-datapack-script").apply { isDaemon = true; start() }
            val finished = CoreProcessLifecycle.waitForExit(process, SCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroy() }
                reader.join(500)
                ScriptResult(false, buffer.toString() + "\n[datapack] 脚本超时（${SCRIPT_TIMEOUT_MS}ms）", 124)
            } else {
                reader.join(1_500)
                val code = runCatching { process.exitValue() }.getOrDefault(1)
                ScriptResult(code == 0, buffer.toString(), code)
            }
        }.getOrNull()
    }

    private companion object {
        private const val SCRIPT_TIMEOUT_MS = 10_000L
        /** 4KB 输出上限（按字符计，UTF-8 下大约 4KB 量级）。 */
        private const val MAX_SCRIPT_OUTPUT_CHARS = 4096
    }
}
