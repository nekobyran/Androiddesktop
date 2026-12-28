package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test

class AgentLayoutPluginTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private lateinit var page: WebView

    private fun js(source: String): String {
        val latch = CountDownLatch(1)
        var result = ""
        runner.runOnMainSync {
            page.evaluateJavascript(source) {
                result = it
                latch.countDown()
            }
        }
        check(latch.await(5, TimeUnit.SECONDS))
        return result
    }

    private fun await(condition: String) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (js("Boolean($condition)") == "true") return
            SystemClock.sleep(80)
        }
        error("Agent layout failed $condition " +
            js("[document.readyState, innerWidth, document.documentElement.dataset.displayMode, document.querySelector('#workbench')?.dataset.chatLayout]"))
    }

    private fun capture(name: String) {
        val rendered = CountDownLatch(1)
        runner.runOnMainSync {
            page.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) = rendered.countDown()
            })
        }
        check(rendered.await(5, TimeUnit.SECONDS))
        lateinit var frame: Bitmap
        runner.runOnMainSync {
            frame = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            page.draw(Canvas(frame))
        }
        File(runner.targetContext.filesDir, "agent-layout-$name.png").outputStream().use {
            check(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        frame.recycle()
    }

    @Test fun switchLayoutAndRestoreOriginal() {
        val context = runner.targetContext
        check(context.packageName.endsWith(".builtinui"))
        val prefs = context.getSharedPreferences("neko_agent_official_plugins", Context.MODE_PRIVATE)
        val id = "official-chat-layout"
        val saved = prefs.all[id] as Boolean?
        val sidebar = "document.querySelector('#sidebar')"
        val root = "document.querySelector('#workbench')"
        val draft = "document.querySelector('#input')"
        val toggle = "document.querySelector('[data-plugin-row=official-chat-layout] button[aria-label]')"
        lateinit var panel: NekoAgentPanel
        try {
            check(prefs.edit().putBoolean(id, true).commit())
            withMigrationWindow { scenario ->
                scenario.onActivity { activity ->
                    val host = MainActivity::class.java.getDeclaredField("desktopHost")
                        .apply { isAccessible = true }.get(activity) as MainActivity.DesktopHost
                    val workspace = NekoAgentWorkspace(activity, { emptyList() }, { _, done -> done(null) }, { false })
                    panel = NekoAgentPanel(activity, host.shellCommandBus, workspace)
                    panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                    page = panel.getChildAt(0) as WebView
                    activity.addContentView(panel, ViewGroup.LayoutParams(3000, 1610))
                }
                try {
                    await("$root?.dataset.chatLayout === 'desktop' && !$sidebar.hidden && document.querySelector('.session-row')")
                    capture("desktop")
                    js("$draft.value = '草稿保留'; document.dispatchEvent(new KeyboardEvent('keydown',{key:'b',ctrlKey:true}))")
                    await("$sidebar.hidden")
                    js("document.dispatchEvent(new KeyboardEvent('keydown',{key:'b',ctrlKey:true}))")
                    await("!$sidebar.hidden")
                    runner.runOnMainSync { panel.applyBuiltinMode(DesktopDisplayMode.Android) }
                    await("$root.dataset.chatLayout === 'phone' && $sidebar.hidden && $sidebar.querySelector('.rail')")
                    js("document.querySelector('#sidebar-toggle').click()")
                    await("!$sidebar.hidden && !document.querySelector('#sidebar-scrim').hidden")
                    js("document.querySelectorAll('.layout-filter')[1].click()")
                    await("!document.querySelector('.session-row:not([hidden])') && !document.querySelector('.layout-empty').hidden")
                    js("document.querySelector('.layout-filter').click()")
                    capture("drawer")
                    js("document.querySelector('#sidebar-scrim').click()")
                    runner.runOnMainSync { panel.layoutParams = panel.layoutParams.apply { width = 1120; height = 2020 } }
                    await("innerWidth < 480 && $sidebar.hidden && $draft.value === '草稿保留'")
                    await("$root.offsetWidth <= innerWidth + 1 && $root.offsetHeight <= innerHeight + 1")
                    capture("phone")
                    val bounds = js("[innerWidth, ...['#workbench','.workspace','.composer-area','.composer-actions','#send'].map(s => document.querySelector(s).getBoundingClientRect().right)]")
                    check(js("document.querySelector('#send').getBoundingClientRect().right <= innerWidth + 1") == "true") { bounds }
                    check(js("document.querySelector('#send').getBoundingClientRect().bottom <= innerHeight + 1") == "true")
                    js("document.querySelector('.aw-toggle').click()")
                    await("document.querySelector('.agent-workspace').clientWidth >= innerWidth - 2")
                    js("document.querySelector('.aw-toggle').click()")
                    runner.runOnMainSync { panel.showPluginManager() }
                    await("$toggle")
                    js("$toggle.click()")
                    await("!$root.dataset.chatLayout && !document.querySelector('.layout-filter') && $root.querySelector(':scope > .rail')")
                    await("$toggle.getAttribute('aria-label').startsWith('启用')")
                    js("$toggle.click()")
                    await("$root.dataset.chatLayout === 'phone' && document.querySelectorAll('.layout-filter').length === 3")
                    js("document.querySelector('#dialog').close()")
                    runner.runOnMainSync { panel.applyBuiltinMode(DesktopDisplayMode.Desktop) }
                    await("$root.dataset.chatLayout === 'desktop' && $draft.value === '草稿保留' && $sidebar.hidden")
                } finally {
                    runner.runOnMainSync {
                        (panel.parent as ViewGroup).removeView(panel)
                        panel.dispose()
                    }
                }
            }
        } finally {
            val edit = prefs.edit()
            if (saved == null) edit.remove(id) else edit.putBoolean(id, saved)
            check(edit.commit())
        }
    }
}
