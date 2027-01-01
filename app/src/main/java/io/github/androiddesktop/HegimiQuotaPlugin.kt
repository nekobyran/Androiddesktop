package io.github.androiddesktop

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.math.BigDecimal
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

internal class HegimiQuotaPlugin(
    private val providers: HegimiProviderCatalog,
    private val changed: () -> Unit,
) {
    private enum class Service(val id: String, val base: String, val url: String) {
        GO("official-opencode-go", "https://opencode.ai/inference/go/openai/v1",
            "https://opencode.ai/inference/go/v1/usage"),
        DEEPSEEK("official-deepseek", "https://api.deepseek.com/v1",
            "https://api.deepseek.com/user/balance"),
        KIMI("official-moonshot", "https://api.moonshot.cn/v1",
            "https://api.moonshot.cn/v1/users/me/balance"),
        ROUTER("official-openrouter", "https://openrouter.ai/api/v1",
            "https://openrouter.ai/api/v1/credits"),
    }

    private data class Selection(val service: Service, val model: String, val identity: Any)
    private class HttpFailure(val code: Int) : Exception()
    private val main = Handler(Looper.getMainLooper())
    private var selected: Selection? = null
    private var cached: JSONObject? = null
    private var expires = 0L
    private var worker: Thread? = null
    private var disposed = false

    private fun selection(): Selection? {
        val active = providers.active
        val service = Service.entries.firstOrNull { it.id == active.providerId } ?: return null
        val identity = providers.quotaAuthorization(service.id, service.base) ?: return null
        return Selection(service, active.model, identity)
    }

    fun state(refresh: Boolean = false): JSONObject {
        if (disposed) return unknown("额度插件已停用")
        val current = selection()
        if (current != selected) {
            cancel()
            selected = current
        }
        if (current == null) return when (providers.active.pluginId) {
            "official-opencode" -> unknown("OpenCode 按量余额请在工作区账单中查看，未确认公开余额接口")
            else -> unknown("当前连接没有可用的官方额度接口")
        }
        if (worker == null && (refresh || cached == null || SystemClock.elapsedRealtime() >= expires)) {
            val service = current.service
            val read = providers.quotaKeyReader(service.id, service.base, current.identity)
                ?: return unknown("当前授权已变更")
            worker = thread(name = "hegimi-quota", isDaemon = true) {
                val job = Thread.currentThread()
                val result = try {
                    val key = read()
                    if (key == null) unknown("当前授权已变更")
                    else query(service, key)
                } catch (error: HttpFailure) {
                    when (error.code) {
                        401, 403 -> unknown("当前授权无法查询额度")
                        429 -> unknown("额度查询过于频繁，请稍后刷新")
                        else -> unknown("官方额度接口暂不可用（HTTP ${error.code}）")
                    }
                } catch (_: Exception) {
                    unknown("未能读取官方额度，请稍后刷新")
                }
                main.post {
                    if (worker !== job || disposed) return@post
                    worker = null
                    if (selection() == current) {
                        cached = result
                        expires = SystemClock.elapsedRealtime() + 60_000
                    } else cancel()
                    changed()
                }
            }
        }
        return cached ?: result("查询中", "正在查询官方额度", "loading")
    }

    private fun query(service: Service, key: String): JSONObject {
        val body by lazy(LazyThreadSafetyMode.NONE) { get(service.url, key) }
        return when (service) {
            Service.GO -> {
                val usage = body.getJSONObject("usage")
                val windows = listOf("rolling" to "5 小时", "weekly" to "本周", "monthly" to "本月")
                val remaining = windows.map { (id, _) ->
                    val used = usage.getJSONObject(id).getString("percent").toInt()
                    require(used in 0..100)
                    100 - used
                }
                val detail = windows.mapIndexed { i, (_, name) -> "$name 剩余 ${remaining[i]}%" }
                result(detail[remaining.indices.minBy { remaining[it] }], "OpenCode Go · " + detail.joinToString(" · "))
            }
            Service.DEEPSEEK -> {
                val infos = body.getJSONArray("balance_infos")
                val balances = List(infos.length()) { index ->
                    val row = infos.getJSONObject(index)
                    val currency = row.getString("currency")
                    require(currency == "CNY" || currency == "USD")
                    "${row.money("total_balance")} $currency"
                }
                require(balances.isNotEmpty())
                result(balances.joinToString(" · "), if (body.getBoolean("is_available"))
                    "DeepSeek 可用余额，含赠送余额" else "DeepSeek 余额不足，当前无法调用")
            }
            Service.KIMI -> result("${body.getJSONObject("data").money("available_balance")} CNY",
                "Kimi 可用余额，含代金券")
            Service.ROUTER -> router(key)
        }
    }

    private fun router(key: String): JSONObject {
        val account = try {
            get(Service.ROUTER.url, key).getJSONObject("data")
        } catch (error: HttpFailure) {
            if (error.code != 403) throw error
            null
        }
        if (account != null) {
            val remaining = account.money("total_credits") - account.money("total_usage")
            return result("$remaining USD", "OpenRouter 账户余额，不代表当前密钥的消费上限")
        }
        val data = get("https://openrouter.ai/api/v1/key", key).getJSONObject("data")
        if (data.isNull("limit_remaining")) return unknown("OpenRouter 未提供密钥剩余额度，账户余额不可见")
        return result("${data.money("limit_remaining")} USD", "OpenRouter 当前密钥剩余额度，账户余额不可见")
    }

    private fun JSONObject.money(field: String): BigDecimal = getString(field).toBigDecimal()

    private fun get(url: String, key: String): JSONObject {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 5000
            connection.readTimeout = 8000
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            if (code != 200) throw HttpFailure(code)
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    private fun result(label: String, detail: String, status: String = "ok") =
        JSONObject().put("label", label).put("detail", detail).put("status", status)

    private fun unknown(detail: String) = result("额度未知", detail, "unknown")

    private fun cancel() {
        worker?.interrupt()
        worker = null
        cached = null
        selected = null
    }

    fun dispose() {
        disposed = true
        cancel()
    }
}
