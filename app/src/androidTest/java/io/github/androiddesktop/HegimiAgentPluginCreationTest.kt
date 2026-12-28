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
import org.junit.Assert.assertFalse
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
 * Agent plugin cases against the real launcher/host, including two natural-language cases.
 * 1. create a theme plugin through `agent_plugin_install`, then verify its global CSS;
 * 2. create a `webSearch: true` plugin, run its JS tool, and verify `context.searchWeb`
 *    against the real built-in browser tab.
 *
 * The Chat Completions endpoint is a loopback fixture with the fixed credential
 * `fixture-token` in the two cases above. They restore the original model selection.
 * The workbench scenario requires a fresh disposable .qa267 app on an unlocked
 * emulator. It keeps local sessions, fixture documents and lossless PNG evidence.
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

    /** Only runs with an explicitly supplied private test input on a disposable emulator. */
    @Test
    fun importOpenAiAccount() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("openaiImport") == "true")
        require(context.packageName.endsWith(".qa267"))
        require(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val input = java.io.File(context.cacheDir, "openai-import.json")
        require(input.isFile)
        val account = HegimiSiwcAccount.get(context)
        account.importAuthFile(android.net.Uri.fromFile(input))
        await(55_000, "OpenAI import") {
            val state = account.stateJson()
            if (state.optString("status") == "error") error(state.optString("errorCode"))
            state.optBoolean("connected")
        }
        assertTrue(account.isCodex())
    }

    /** Exercises the production bridge, both loopback providers and the embedded workspace. */
    @Test
    fun providerWorkbench() {
        require(context.packageName.endsWith(".qa267")) { "Only the disposable Hegimi QA app is allowed." }
        val ledger = CopyOnWriteArrayList<JSONObject>()
        val store = NekoAgentConfigStore(context)
        require(store.records().length() == 0) { "The lab app must be empty." }
        val first = FixtureServer { assistant("FIRST_ROUTE") }
        val allowFinal = CountDownLatch(1)
        val second = FixtureServer(streamGate = allowFinal) { body ->
            ledger.add(body)
            val messages = body.getJSONArray("messages")
            if (messages.getJSONObject(messages.length() - 1).optString("role") == "tool")
                assistant("WORKBENCH_DONE\n\n| 项目 | 状态 |\n|---|---|\n| 模型 | 通过 |\n\n" +
                    "1. 记录结果\n2. 提交总结\n\n```kotlin\nval ok = true\n```\n\n<img src='invalid' id='raw-test'>")
            else call("plan-1", "update_plan", JSONObject().put("revision", 1).put("steps",
                JSONArray().put(JSONObject().put("text", "核对选定模型").put("status", "completed"))))
        }
        val onboard = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        onboard.edit().putBoolean("onboarding_complete_v1", true).apply()
        try {
            val legacy = context.getSharedPreferences("neko_agent_config", Context.MODE_PRIVATE)
            legacy.edit().remove("picker").putString("endpoint", "http://127.0.0.1:${first.port}/v1")
                .putString("api_key", "local-first").putString("model", MODEL).apply()
            val activity = launchHost()
            try {
                val page = openAgent(activity)
                val panel = onMain { readField<MutableMap<Int, NekoAgentPanel>>(activity, "agentPanels").values.last() }
                fun js(expression: String) = eval(page, expression)
                fun waitFor(label: String, condition: String) = await(15_000, label) { js("!!($condition)") == "true" }
                fun click(selector: String) {
                    val query = "document.querySelector(" + JSONObject.quote(selector) + ")"
                    waitFor(selector, "$query && !$query.disabled")
                    js("$query.click()")
                }
                fun button(title: String, root: String = "body") {
                    val control = "Array.from(document.querySelectorAll(" + JSONObject.quote("$root button") +
                        ")).find(x=>x.textContent.trim()===" + JSONObject.quote(title) + " && !x.disabled && x.getClientRects().length)"
                    waitFor(title, control)
                    js("($control).click()")
                }
                fun fillField(selector: String, value: String) {
                    val query = "document.querySelector(" + JSONObject.quote(selector) + ")"
                    waitFor(selector, query)
                    js("(()=>{const x=$query; x.value=${JSONObject.quote(value)}; x.dispatchEvent(new Event('input',{bubbles:true}))})()")
                }
                fun capture(name: String) {
                    val drawn = CountDownLatch(1)
                    onMain {
                        page.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                // The visual state callback guarantees the next draw, not the current display.
                                if (android.os.Build.VERSION.SDK_INT >= 29 && page.isHardwareAccelerated) {
                                    page.viewTreeObserver.registerFrameCommitCallback {
                                        page.postOnAnimation { drawn.countDown() }
                                    }
                                } else {
                                    page.postOnAnimation { page.postOnAnimation { drawn.countDown() } }
                                }
                                page.invalidate()
                            }
                        })
                    }
                    assertTrue("No WebView frame for $name", drawn.await(15, TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        File(context.filesDir, "hegimi-$name.png").outputStream().use {
                            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { bitmap.recycle() }
                }
                fun signal(label: String) = Log.i(TAG, "WORKBENCH_OK $label")
                assertFalse("Legacy plaintext credential still stored", legacy.contains("api_key"))
                assertTrue(store.hasKey("custom"))
                send(page, "核对原有模型连接。")
                awaitText(page, "FIRST_ROUTE")
                assertEquals(listOf("Bearer local-first"), first.authorizations.toList())
                signal("legacy connection migrated and authenticated")
                click("#model-picker-trigger")
                button("连接供应商", "#model-picker")
                button("添加自定义供应商", ".settings-body")
                fillField(".provider-form input[type=text]", "本地开发")
                fillField(".provider-form input[type=url]", "http://127.0.0.1:${second.port}/v1")
                fillField(".provider-form input[type=password]", "local-second")
                button("保存并获取模型", ".provider-form")
                waitFor("catalog", "Array.from(document.querySelectorAll('.provider-connections .settings-row')).some(x=>x.textContent.includes('本地开发') && x.textContent.includes('2 个模型'))")
                button("模型管理", ".settings-nav")
                waitFor("models", "document.querySelectorAll('.model-setting').length===3")
                click("input[aria-label='本地开发 optional-model']")
                waitFor("disabled", "document.querySelector(\"input[aria-label='本地开发 optional-model']\")?.checked===false")
                capture("models")
                click("#dialog-close")
                click("#model-picker-trigger")
                waitFor("provider-scoped enabled list", "document.querySelectorAll('.picker-choice').length===2")
                assertTrue(js("document.body.innerText").let { !it.contains("local-second") && !it.contains("optional-model") })
                capture("picker")
                click("button[aria-label='本地开发 $MODEL']")
                waitFor("active model", "document.getElementById('model-picker-trigger').title.startsWith('本地开发')")
                assertEquals("本地开发", js("document.getElementById('model-source').innerText"))
                assertEquals(MODEL, store.load().model)
                assertTrue(store.load().endpoint.contains(":${second.port}/"))
                signal("routing and visibility")
                click("[data-workspace=goals]")
                fillField(".goal-text", "验证供应商隔离")
                click(".goal-add")
                fillField(".step-text", "核对选定模型")
                button("保存", ".goal-actions")
                waitFor("plan saved", "document.querySelector('.goal-actions .aw-accent')?.disabled")
                click(".aw-close")
                send(page, "完成当前计划。")
                waitFor("partial reply before completion", "document.getElementById('turn-progress').textContent==='WORKBENCH_'")
                assertFalse(js("document.getElementById('messages').textContent").contains("WORKBENCH_"))
                allowFinal.countDown()
                awaitText(page, "WORKBENCH_DONE")
                waitFor("safe Markdown", "document.querySelector('.reply-table td') && document.querySelector('.reply-snippet code') && !document.getElementById('raw-test')")
                assertTrue(js("document.querySelector('.reply-actions:last-child') !== null") == "true")
                assertEquals(2, ledger.size)
                assertTrue(ledger.all { it.getString("model") == MODEL && it.optBoolean("stream") })
                assertTrue(ledger.first().getJSONArray("messages").toString().contains("验证供应商隔离"))
                assertTrue(ledger.first().getJSONArray("tools").toString().contains("update_plan"))
                assertTrue(second.authorizations.all { it == "Bearer local-second" })
                waitFor("agent plan change", "document.querySelector('.goal-count')?.textContent==='1 / 1'")
                click(".goal-summary")
                capture("plan")
                signal("user goal and agent plan")
                click(".aw-close")
                button("转为计划", ".reply")
                waitFor("list imported as draft", "document.querySelectorAll('.goal-step').length===3")
                assertEquals(2L, HegimiGoalsPlugin(context).state(onMain { readField<String>(panel, "activeId") }).getLong("revision"))
                button("放弃更改", ".goal-actions")
                signal("Markdown and plan draft")
                val session = onMain { readField<String>(panel, "activeId") }
                val ws = onMain { readField<NekoAgentWorkspace>(panel, "workspace") }
                val file = File(context.cacheDir, "guide.md").apply { writeText("# 使用说明\n由用户选取的文件在本地预览。") }
                val pdf = File(context.cacheDir, "manual.pdf")
                val document = android.graphics.pdf.PdfDocument()
                try {
                    for (number in 1..2) {
                        val docPage = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(320, 420, number).create())
                        docPage.canvas.drawText("Hegimi page $number", 22f, 54f, android.graphics.Paint().apply { textSize = 22f })
                        document.finishPage(docPage)
                    }
                    pdf.outputStream().use { document.writeTo(it) }
                } finally {
                    document.close()
                }
                onMain {
                    ws.document(session, android.net.Uri.fromFile(file), file.name, "text", 1)
                    ws.document(session, android.net.Uri.fromFile(pdf), pdf.name, "pdf", 2)
                    NekoSharedPlugins.notifyChanged()
                }
                click("[data-workspace=files]")
                waitFor("two local files", "document.querySelectorAll('.aw-body .aw-item').length===2")
                click(".aw-body .aw-item:last-child")
                waitFor("native file preview", "document.querySelector('.aw-code')?.textContent.includes('使用说明')")
                js("(()=>{const n=document.querySelector('.aw-code').firstChild;const s=getSelection();s.removeAllRanges();const r=new Range();r.setStart(n,n.data.indexOf('由用户'));r.setEnd(n,n.length);s.addRange(r)})()")
                button("添加批注", ".aw-text-actions")
                fillField(".aw-note-editor textarea", "展开说明读取权限")
                button("保存", ".aw-note-editor")
                waitFor("line annotation", "document.querySelector('.aw-note-text')?.textContent.includes('第 2 行')")
                click("[data-workspace=notes]")
                waitFor("annotation list", "document.querySelector('.note-overview')?.textContent.includes('展开说明')")
                capture("annotation")
                button("引用", ".note-overview")
                assertTrue(js("document.getElementById('input').value").contains("展开说明"))
                click("[data-workspace=files]")
                click(".aw-body .aw-item:first-child")
                button("下一页", ".aw-page-actions")
                waitFor("second PDF page", "document.querySelector('.aw-page-actions')?.textContent.includes('2 / 2') && document.querySelector('.aw-image')?.naturalWidth>0")
                capture("pdf")
                signal("file preview, PDF paging and annotations")
                click("[data-workspace=browser]")
                val workbench = onMain { readField<HegimiWorkspacePlugins>(panel, "contributions") }
                await(12_000, "embedded content view") { onMain { workbench.browser?.isShown == true } }
                val pageUrl = "http://127.0.0.1:${second.port}/guide"
                onMain { workbench.browser!!.openUrlInNewTab(pageUrl) }
                await(20_000, "local web page") {
                    onMain { workbench.browser?.agentWorkspacePage()?.first?.contains("Hegimi guide") == true }
                }
                capture("browser")
                button("批注当前画面", ".aw-browser-actions")
                waitFor("actual page capture", "document.querySelector('.aw-preview.aw-placing img')?.naturalWidth>0")
                js("(()=>{const el=document.querySelector('.aw-preview');const r=el.getBoundingClientRect();el.dispatchEvent(new MouseEvent('click',{clientX:r.x+r.width*0.5,clientY:r.y+r.height*0.5,bubbles:true}))})()")
                fillField(".aw-note-editor textarea", "缩短页面标题")
                button("保存", ".aw-note-editor")
                waitFor("web marker", "document.querySelector('.aw-marker')")
                assertTrue(onMain { ws.state(session).getJSONArray("notes").getJSONObject(1).getString("noteUrl") == pageUrl })
                signal("browser and snapshot anchor")
                click(".aw-close")
                click("#model-picker-trigger")
                button("管理模型", "#model-picker")
                click("input[aria-label='本地开发 $MODEL']")
                waitFor("disabled current has no fallback", "document.getElementById('model-label').textContent==='选择模型'")
                button("供应商", ".settings-nav")
                button("登录 ChatGPT", ".provider-connections")
                waitFor("account plugin", "document.querySelector('#official-chatgpt-slot iframe')?.getClientRects().length")
                capture("account")
                click("#openai-account button")
                click("#dialog-close")
                assertEquals(2, ledger.size)
                signal("model disabled, account plugin mounted")
                val account = onMain { readField<HegimiChatGptPlugin>(panel, "chatgptAccount") }
                val authorizationReady = CountDownLatch(1)
                var validAuthorization = false
                val contract = HegimiSiwcAccount.get(context).config()
                val expectedHost = android.net.Uri.parse(contract.getString("authorization_endpoint")).host
                onMain {
                    // Intercept at the system-browser boundary. No credential, browser or external request is involved.
                    account.handle(JSONObject().put("operation", "chatgpt-connect"),
                        select = { error("No selection during authorization") },
                        pickAuth = { error("Unexpected file picker") },
                        open = { uri ->
                            val redirect = android.net.Uri.parse(uri.getQueryParameter("redirect_uri").orEmpty())
                            validAuthorization = uri.scheme == "https" && uri.host == expectedHost &&
                                uri.getQueryParameter("code_challenge_method") == contract.getString("pkce_method") &&
                                !uri.getQueryParameter("code_challenge").isNullOrBlank() &&
                                redirect.host == contract.getJSONObject("redirect_uri").getString("host") && redirect.port > 0
                            authorizationReady.countDown()
                        },
                        notice = { _, _ -> error("Authorization could not start") })
                }
                assertTrue("No authorization request", authorizationReady.await(10, TimeUnit.SECONDS))
                assertTrue(validAuthorization)
                click("[data-open=plugins]")
                fillField("input[aria-label='搜索插件']", "official-openai")
                val accountRow = "[data-plugin-row=official-openai]"
                button("停用", accountRow)
                waitFor("account plugin stopped", "!document.querySelector('#official-chatgpt-slot iframe')")
                await(5_000, "authorization cancelled on disable") {
                    onMain { !account.enabled && !account.state.optBoolean("busy") && !account.connected }
                }
                signal("authorization prepared locally and cancelled on disable")
                button("启用", accountRow)
                waitFor("account plugin restored", "document.querySelector('#official-chatgpt-slot iframe')")
                button("创建插件", "#dialog-content")
                val descriptor = JSONObject().put("id", "qa-workbench").put("name", "编辑部模型")
                    .put("version", "1.0").put("provider", JSONObject().put("protocol", "openai-compatible")
                        .put("endpoint", "https://qa.invalid/v1").put("models", JSONArray().put("editor")))
                fillField(".code-input", descriptor.toString())
                button("安装插件", "#dialog-content")
                val pluginRow = "[data-plugin-row=qa-workbench]"
                waitFor("declared provider ready", "document.querySelector('$pluginRow .plugin-jump')")
                fillField("input[aria-label='搜索插件']", "编辑部模型")
                button("停用", pluginRow)
                waitFor("disabled provider hidden", "!document.querySelector('$pluginRow .plugin-jump')")
                button("启用", pluginRow)
                button("连接", pluginRow)
                waitFor("manifest endpoint", "document.querySelector('.provider-form input[type=url]')?.value==='https://qa.invalid/v1'")
                assertEquals("true", js("document.querySelector('.provider-form input[type=url]').readOnly"))
                assertEquals("", js("document.querySelector('.provider-form input[type=password]').value"))
                capture("plugin")
                signal("provider manifest, toggle and account lifecycle")
            } finally {
                closeHost(activity)
            }
        } finally {
            allowFinal.countDown()
            first.close()
            second.close()
            store.records().keys().asSequence().toList().forEach { store.forget(it, JSONObject()) }
        }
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
        val fixture = FixtureServer(respond = ::respond)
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

    private class FixtureServer(
        private val streamGate: CountDownLatch? = null,
        private val respond: (JSONObject) -> JSONObject,
    ) : Closeable {
        val authorizations = CopyOnWriteArrayList<String>()
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        init {
            Thread({
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching { socket.use(::handle) }.onFailure { Log.w(TAG, "Fixture request failed", it) }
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
            val html = headers.startsWith("GET /guide ")
            val streaming = streamGate != null && headers.startsWith("POST ")
            val kind = when {
                html -> "text/html"
                streaming -> "text/event-stream"
                else -> "application/json"
            }
            val payload = when {
                html -> "<html><meta name='viewport' content='width=device-width'><title>Hegimi guide</title>" +
                    "<body><h1>Hegimi guide</h1><p>Workspace browser</p></body></html>"
                headers.startsWith("GET /favicon.ico ") -> ""
                headers.startsWith("GET /v1/models ") -> JSONObject().put("data", JSONArray()
                    .put(JSONObject().put("id", MODEL)).put(JSONObject().put("id", "optional-model"))).toString()
                streaming -> eventBody(respond(JSONObject(String(bytes, 0, read, Charsets.UTF_8))))
                else -> respond(JSONObject(String(bytes, 0, read, Charsets.UTF_8))).toString()
            }.toByteArray(Charsets.UTF_8)
            socket.getOutputStream().apply {
                write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: $kind; charset=utf-8\r\n" +
                        "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.ISO_8859_1),
                )
                if (streaming && payload.toString(Charsets.UTF_8).contains("WORKBENCH_")) {
                    val boundary = payload.toString(Charsets.UTF_8).substringBefore("\n\n").toByteArray(Charsets.UTF_8).size + 2
                    write(payload, 0, boundary)
                    flush()
                    check(requireNotNull(streamGate).await(30, TimeUnit.SECONDS))
                    write(payload, boundary, payload.size - boundary)
                } else write(payload)
                flush()
            }
        }

        private fun eventBody(response: JSONObject): String {
            val message = response.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            fun frame(delta: JSONObject, finish: String? = null): String {
                val choice = JSONObject().put("index", 0).put("delta", delta).put("finish_reason", finish ?: JSONObject.NULL)
                return "data: " + JSONObject().put("choices", JSONArray().put(choice)) + "\n\n"
            }
            val call = message.optJSONArray("tool_calls")?.getJSONObject(0)
            val frames = if (call != null) {
                val fn = call.getJSONObject("function")
                val args = fn.getString("arguments")
                val mid = args.length / 2
                fn.put("arguments", args.substring(0, mid))
                call.put("index", 0)
                val suffix = JSONObject().put("index", 0).put("function", JSONObject().put("arguments", args.substring(mid)))
                frame(message) + frame(JSONObject().put("tool_calls", JSONArray().put(suffix)), "tool_calls")
            } else {
                val body = message.getString("content")
                frame(JSONObject().put("content", "WORKBENCH_")) +
                    frame(JSONObject().put("content", body.removePrefix("WORKBENCH_")), "stop")
            }
            return frames + "data: {\"choices\":[],\"usage\":{\"total_tokens\":124}}\n\ndata: [DONE]\n\n"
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
