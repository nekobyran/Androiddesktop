package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Two natural-language Agent plugin cases against the real launcher/host:
 * 1. create a theme plugin through `agent_plugin_install`, then verify its global CSS;
 * 2. create a `webSearch: true` plugin, run its JS tool, and verify `context.searchWeb`
 *    against the real built-in browser tab.
 *
 * The Chat Completions endpoint is a loopback fixture with the fixed credential
 * `fixture-token`. Existing agent config is restored after each case. Run it only on
 * an unlocked lab emulator running the debug `.dev`/`.qa` package.
 */
@RunWith(AndroidJUnit4::class)
class HegimiAgentPluginCreationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val searchToolContent = AtomicReference("")

    @Before
    fun requireLabDebugPackage() {
        val info = context.packageManager.getApplicationInfo(context.packageName, 0)
        assertTrue(
            "Run only on an unlocked lab emulator with the debug .dev/.qa package",
            (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                Regex(""".*\.(dev|qa\d*)$""").matches(context.packageName),
        )
        assertTrue(
            "The QA device must not hold a real agent key",
            NekoAgentConfigStore(context).load().apiKey.isBlank(),
        )
    }

    @Test
    fun naturalLanguageThemePluginAppliesGlobalCss() {
        withHost { _, activity ->
            val page = openAgent(activity)
            send(page, "帮我创建一个紫色的美化主题插件，插件 id 用 $THEME_ID")
            awaitText(page, "QA_INSTALLED")
            await(10_000, "installed theme css") {
                val current = themeCss(page)
                current.getString("accent") == "#b388ff" &&
                    current.getString("composer") == "#2a1b3d" &&
                    current.getString("background") == "rgb(42, 27, 61)"
            }
            val css = themeCss(page)
            assertEquals("#b388ff", css.getString("accent"))
            assertEquals("#2a1b3d", css.getString("composer"))
            assertEquals("rgb(42, 27, 61)", css.getString("background"))
            Log.i(TAG, "HEGIMI_THEME_OK accent=${css.getString("accent")} composer=${css.getString("composer")}")
        }
    }

    @Test
    fun naturalLanguageSearchPluginUsesHostBrowser() {
        withHost { _, activity ->
            open(activity, BROWSER_PACKAGE)
            val windows = awaitBrowser(activity)
            val page = openAgent(activity)
            armPluginReady(page)
            send(page, "帮我创建一个能联网搜索的网页搜索插件，插件 id 用 $SEARCH_ID")
            awaitText(page, "QA_INSTALLED")
            await(10_000, "plugin script ready") { eval(page, "window.__qaPluginReady === true") == "true" }

            send(page, "搜索 $QUERY")
            awaitText(page, "QA_SEARCH_DONE")
            val hit = extractJson(searchToolContent.get(), "QA_SEARCH_HIT ")
            assertEquals(QUERY, hit.getString("query"))
            assertTrue("searchWeb must reuse an existing browser window", hit.getInt("windowId") in windows)
            val expected = DesktopCoreNative.browserResolveInput(
                context.getSharedPreferences("androiddesktop.browser", Context.MODE_PRIVATE)
                    .getInt("search_engine_id", 0),
                QUERY,
            )
            assertEquals(expected, hit.getString("url"))

            val bus = hostShellCommandBus(activity)
            val tabs = bus.browserAction(hit.getInt("windowId"), "tabs", "", "")
            assertTrue(tabs.output, tabs.success)
            val list = JSONArray(tabs.output)
            assertTrue(
                tabs.output,
                (0 until list.length()).any { list.getJSONObject(it).optString("url") == hit.getString("url") },
            )
            Log.i(TAG, "HEGIMI_SEARCH_OK windowId=${hit.getInt("windowId")} url=${hit.getString("url")}")
        }
    }

    // ---------------------------------------------------------------------
    // Fixture: one scripted Chat Completions endpoint
    // ---------------------------------------------------------------------

    private fun respond(body: JSONObject): JSONObject {
        val messages = body.getJSONArray("messages")
        val last = messages.getJSONObject(messages.length() - 1)
        if (last.optString("role") == "tool") {
            val toolCallId = last.optString("tool_call_id")
            if (toolCallId == "search-hegimi") searchToolContent.set(last.optString("content"))
            val content = if (toolCallId.startsWith("install")) {
                "QA_INSTALLED"
            } else {
                "QA_SEARCH_DONE"
            }
            return assistant(content)
        }
        val text = last.optString("content")
        return when {
            "主题" in text -> call("install-theme", "agent_plugin_install", JSONObject().put("package", themePackage()))
            "创建" in text -> call("install-search", "agent_plugin_install", JSONObject().put("package", searchPackage()))
            else -> call(
                "search-hegimi",
                "plugin_${SEARCH_ID.replace('-', '_')}_search",
                JSONObject().put("query", QUERY),
            )
        }
    }

    private fun assistant(text: String): JSONObject = reply(
        JSONObject().put("role", "assistant").put("content", text),
    )

    private fun call(id: String, name: String, arguments: JSONObject): JSONObject = reply(
        JSONObject().put("role", "assistant").put(
            "tool_calls",
            JSONArray().put(
                JSONObject()
                    .put("id", id)
                    .put("type", "function")
                    .put("function", JSONObject().put("name", name).put("arguments", arguments.toString())),
            ),
        ),
    )

    private fun reply(message: JSONObject): JSONObject = JSONObject().put(
        "choices",
        JSONArray().put(JSONObject().put("message", message).put("finish_reason", "stop")),
    )

    private fun themePackage(): JSONObject = JSONObject()
        .put("id", THEME_ID)
        .put("name", "QA 主题")
        .put("version", "1.0.0")
        .put("theme", JSONObject().put("accent", "#b388ff").put("composer", "#2a1b3d"))

    private fun searchPackage(): JSONObject = JSONObject()
        .put("id", SEARCH_ID)
        .put("name", "QA 搜索")
        .put("version", "1.0.0")
        .put("webSearch", true)
        .put(
            "tools",
            JSONArray().put(
                JSONObject()
                    .put("name", "search")
                    .put("description", "搜索网页")
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", JSONObject().put("query", JSONObject().put("type", "string")))
                            .put("required", JSONArray().put("query")),
                    ),
            ),
        )
        .put(
            "script",
            """
                neko.registerTool("search", async (args, context) => {
                  const hit = await context.searchWeb(String(args.query || ""));
                  return "QA_SEARCH_HIT " + JSON.stringify({
                    query: args.query, windowId: hit.windowId, url: hit.url
                  });
                });
                parent.postMessage({ type: "qa-plugin-ready" }, "*");
            """.trimIndent(),
        )

    // ---------------------------------------------------------------------
    // Host, page, and bounded observation
    // ---------------------------------------------------------------------

    private fun withHost(block: (FixtureServer, MainActivity) -> Unit) {
        val store = NekoAgentConfigStore(context)
        val original = store.load()
        removeQaPlugins()
        val fixture = FixtureServer(::respond)
        try {
            store.save(
                AgentEngine.Config(
                    endpoint = "http://127.0.0.1:${fixture.port}/v1/chat/completions",
                    model = MODEL,
                    apiKey = TOKEN,
                ),
            )
            val activity = launchHost()
            try {
                block(fixture, activity)
                assertTrue(
                    "fixture traffic must use only the local QA credential",
                    fixture.authorizations.isNotEmpty() && fixture.authorizations.all { it == "Bearer $TOKEN" },
                )
            } finally {
                closeHost(activity)
            }
        } finally {
            fixture.close()
            store.save(original)
            removeQaPlugins()
        }
    }

    /**
     * MainActivity is declared `singleTask`. ActivityScenario's startActivitySync only returns
     * once a brand-new instance goes through onCreate, so it parks forever whenever the lab
     * launcher already holds the resumed instance (the 165 s emulator stall). Launch the
     * standard MAIN intent from the target context, force a clean test task, and observe the
     * real activity through the lifecycle monitor instead.
     */
    private fun launchHost(): MainActivity {
        context.startActivity(
            Intent(Intent.ACTION_MAIN)
                .setClassName(context, MainActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        var found: MainActivity? = null
        await(15_000, "resumed MainActivity") {
            found = onMain {
                ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>()
                    .lastOrNull { !it.isFinishing && !it.isDestroyed }
            }
            found != null
        }
        val activity = requireNotNull(found)
        await(10_000, "desktop root") {
            onMain {
                val root = readField<ViewGroup?>(activity, "rootLayer")
                root != null && root.width > 0 && root.height > 0
            }
        }
        return activity
    }

    private fun closeHost(activity: MainActivity) {
        onMain { activity.finishAndRemoveTask() }
        await(10_000, "host activity destroyed") { activity.isDestroyed }
    }

    /** One launch path: the same private entry the launcher uses for hosted tools. */
    private fun open(activity: MainActivity, packageName: String) {
        onMain {
            MainActivity::class.java
                .getDeclaredMethod("openAppFromChrome", DesktopApp::class.java, View::class.java)
                .apply { isAccessible = true }
                .invoke(activity, DesktopApp(packageName, packageName, "", ""), null)
        }
    }

    private fun openAgent(activity: MainActivity): WebView {
        open(activity, AGENT_PACKAGE)
        var panel: NekoAgentPanel? = null
        await(10_000, "agent panel") {
            panel = onMain {
                readField<MutableMap<Int, NekoAgentPanel>>(activity, "agentPanels").values.lastOrNull()
            }
            panel != null
        }
        val page = onMain { readField<WebView>(requireNotNull(panel), "webView") }
        await(15_000, "agent page") {
            eval(page, "document.readyState") == "complete" &&
                eval(page, "!!document.getElementById('input')") == "true"
        }
        await(10_000, "agent config") {
            eval(page, "document.getElementById('model-label').textContent") == MODEL
        }
        return page
    }

    private fun awaitBrowser(activity: MainActivity): Set<Int> {
        var windows = emptySet<Int>()
        await(10_000, "browser window") {
            windows = onMain { readField<MutableMap<Int, Any>>(activity, "browserPanels").keys.toSet() }
            windows.isNotEmpty()
        }
        return windows
    }

    private fun send(page: WebView, text: String) {
        eval(
            page,
            """(() => {
                const input = document.getElementById('input');
                input.value = ${JSONObject.quote(text)};
                input.dispatchEvent(new Event('input', { bubbles: true }));
                document.getElementById('composer').requestSubmit();
                return true;
            })()""",
        )
    }

    private fun awaitText(page: WebView, marker: String) {
        await(45_000, "agent reply $marker") {
            eval(page, "document.getElementById('messages').textContent").contains(marker)
        }
    }

    /** The plugin script reports execution after registering its tool; no sleep needed. */
    private fun armPluginReady(page: WebView) {
        eval(
            page,
            """(() => {
                window.__qaPluginReady = false;
                window.addEventListener('message', (event) => {
                    if (event.data && event.data.type === 'qa-plugin-ready') window.__qaPluginReady = true;
                });
                return true;
            })()""",
        )
    }

    /** Read the live theme variables; the install lands asynchronously after QA_INSTALLED. */
    private fun themeCss(page: WebView): JSONObject = json(
        page,
        """(() => {
            const root = getComputedStyle(document.documentElement);
            const composer = getComputedStyle(document.querySelector('.composer'));
            return {
                accent: root.getPropertyValue('--accent').trim(),
                composer: root.getPropertyValue('--composer').trim(),
                background: composer.backgroundColor
            };
        })()""",
    )

    private fun extractJson(text: String, marker: String): JSONObject {
        val start = text.indexOf(marker).also { assertTrue("missing $marker", it >= 0) } + marker.length
        val end = text.indexOf('}', start)
        assertTrue("malformed $marker", end > start)
        return JSONObject(text.substring(start, end + 1))
    }

    private fun eval(page: WebView, expression: String): String {
        val latch = CountDownLatch(1)
        val raw = AtomicReference("null")
        instrumentation.runOnMainSync {
            page.evaluateJavascript(expression) { value ->
                raw.set(value ?: "null")
                latch.countDown()
            }
        }
        assertTrue("JavaScript timed out", latch.await(5, TimeUnit.SECONDS))
        return when (val value = JSONTokener(raw.get()).nextValue()) {
            is String -> value
            JSONObject.NULL -> ""
            else -> value.toString()
        }
    }

    private fun json(page: WebView, expression: String): JSONObject =
        JSONObject(eval(page, "JSON.stringify($expression)"))

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun <T> readField(instance: Any, name: String): T {
        var type: Class<*>? = instance.javaClass
        var field: java.lang.reflect.Field? = null
        while (type != null && field == null) {
            field = runCatching { type.getDeclaredField(name) }.getOrNull()
            type = type.superclass
        }
        return (field ?: error("Field $name not found")).apply { isAccessible = true }.get(instance) as T
    }

    /**
     * `MainActivity.shellCommandBus` is a `by lazy` property, so the class exposes only the
     * private no-arg `getShellCommandBus()` getter instead of a plain field.
     */
    private fun hostShellCommandBus(activity: MainActivity): ShellCommandBus = onMain {
        MainActivity::class.java
            .getDeclaredMethod("getShellCommandBus")
            .apply { isAccessible = true }
            .invoke(activity) as ShellCommandBus
    }

    private fun await(timeoutMs: Long, description: String, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (runCatching(check).getOrDefault(false)) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $description")
    }

    private fun removeQaPlugins() {
        val dir = File(context.filesDir, "neko_agent_plugins")
        for (name in listOf("$THEME_ID.json", "$THEME_ID.previous", "$SEARCH_ID.json", "$SEARCH_ID.previous")) {
            File(dir, name).delete()
        }
    }

    // ---------------------------------------------------------------------
    // Small loopback server
    // ---------------------------------------------------------------------

    private class FixtureServer(private val respond: (JSONObject) -> JSONObject) : Closeable {
        val authorizations = CopyOnWriteArrayList<String>()
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        init {
            Thread({
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching { socket.use(::handle) }
                }
            }, "hegimi-chat-fixture").apply { isDaemon = true }.start()
        }

        private fun handle(socket: Socket) {
            val input = socket.getInputStream()
            val head = ByteArrayOutputStream()
            while (!head.toString("ISO-8859-1").endsWith("\r\n\r\n")) {
                val byte = input.read()
                if (byte < 0) break
                head.write(byte)
            }
            val headers = head.toString("ISO-8859-1")
            val length = Regex("(?i)content-length:\\s*(\\d+)")
                .find(headers)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) {
                val count = input.read(bytes, read, length - read)
                if (count < 0) break
                read += count
            }
            authorizations += Regex("(?im)^authorization:\\s*(.+)$")
                .find(headers)?.groupValues?.get(1)?.trim().orEmpty()
            val payload = respond(JSONObject(String(bytes, 0, read, Charsets.UTF_8)))
                .toString().toByteArray(Charsets.UTF_8)
            socket.getOutputStream().apply {
                write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.ISO_8859_1),
                )
                write(payload)
                flush()
            }
        }

        override fun close() {
            runCatching { server.close() }
        }
    }

    private companion object {
        const val TAG = "HegimiPluginQA"
        const val MODEL = "hegimi-local-fixture"
        const val TOKEN = "fixture-token"
        const val THEME_ID = "qa-hegimi-theme"
        const val SEARCH_ID = "qa-hegimi-search"
        const val QUERY = "hegimi 插件测试"
        const val AGENT_PACKAGE = "io.github.androiddesktop.internal.nekoagent"
        const val BROWSER_PACKAGE = "io.github.androiddesktop.internal.browser"
    }
}
