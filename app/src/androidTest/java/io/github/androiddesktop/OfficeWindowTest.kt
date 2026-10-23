package io.github.androiddesktop

import android.net.Uri
import android.os.SystemClock
import android.webkit.WebView
import android.graphics.Bitmap
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.OfficeWindowPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class OfficeWindowTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    @Test fun managedWindowRendersNativeTilesEditsAndSavesUnicode() {
        val context=instrumentation.targetContext
        val store=DesktopCustomizationStore(context)
        val original=store.load()
        val originalScale=GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val originalFont=GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        try {
        GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
        GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
        store.save(original.copy(displayMode=DesktopDisplayMode.Desktop))
        val folder=File(instrumentation.targetContext.filesDir,"office-window-verification").apply { mkdirs() }
        val input=File(folder,"窗口文档.docx")
        OfficeEngineTest().fixture(input)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var panel: OfficeWindowPanel
            scenario.onActivity { activity ->
                activity.openOfficeDocument(Uri.fromFile(input), input.name)
                panel=panels(activity).values.last()
            }
            await("native document ready") { js(panel.webView,"document.querySelector('#loading').classList.contains('hidden')") == "true" }
            Log.i("AndroiddesktopOfficeWindowTest", "OFFICE_VIEWPORT " + js(panel.webView,"JSON.stringify({width:innerWidth,dpr:devicePixelRatio,pageScale:visualViewport.scale,viewWidth:document.querySelector('#view').clientWidth,viewHeight:document.querySelector('#view').clientHeight})"))
            await("visible editor canvas") { js(panel.webView,"document.querySelector('#view').clientHeight>180") == "true" }
            await("native tiles painted") { js(panel.webView,"[...document.querySelectorAll('#tiles img')].some(i=>i.complete&&i.naturalWidth===384)") == "true" }
            send(panel,"""{"type":"command","command":".uno:GoToEndOfDoc","arguments":{}}""")
            send(panel,"""{"type":"input","text":"\n窗口真实编辑：中文 Ω 🐱"}""")
            await("dirty UI", panel) { js(panel.webView,"document.querySelector('#save-state').textContent.includes('未保存')") == "true" }
            send(panel,"""{"type":"save","format":"original"}""")
            await("file saved") {
                ZipFile(input).use { zip -> zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader(Charsets.UTF_8).use { it.readText().contains("窗口真实编辑") } }
            }
            await("saved UI") { js(panel.webView,"document.querySelector('#save-state').textContent.includes('所有更改已保存')") == "true" }
            await("latest visible native frame") { js(panel.webView,"document.querySelector('#view').getAttribute('aria-busy')==='false'")=="true" }
            val painted=CountDownLatch(1)
            instrumentation.runOnMainSync { panel.webView.postVisualStateCallback(42, object: WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) { panel.webView.postOnAnimation { painted.countDown() } }
            }) }
            assertTrue(painted.await(5,TimeUnit.SECONDS))
            val image=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            File(folder,"office-window.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }; image.recycle()
            val runId=InstrumentationRegistry.getArguments().getString("officeRunId") ?: "manual"
            Log.i("AndroiddesktopOfficeWindowTest","OFFICE_WINDOW_OK run=$runId managed=true tiles384=true unicodeSaved=true screenshot=office-window.png")
            val hold=InstrumentationRegistry.getArguments().getString("officeHoldMs")?.toLong() ?: 0L
            if(hold>0) SystemClock.sleep(hold)
        }
        } finally {
            store.save(original)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, originalScale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, originalFont)
        }
    }
    @Suppress("UNCHECKED_CAST") private fun panels(activity: MainActivity): Map<Int,OfficeWindowPanel> = activity.javaClass.getDeclaredField("officePanels").apply {isAccessible=true}.get(activity) as Map<Int,OfficeWindowPanel>
    private fun send(panel: OfficeWindowPanel, json: String) { js(panel.webView,"OfficeHost.postMessage(${org.json.JSONObject.quote(json)})") }
    private fun js(view: WebView, code: String): String {
        val latch=CountDownLatch(1); var result=""
        instrumentation.runOnMainSync { view.evaluateJavascript(code) {result=it;latch.countDown()} }
        assertTrue(latch.await(5,TimeUnit.SECONDS)); return result
    }
    private fun await(stage: String, panel: OfficeWindowPanel? = null, check: () -> Boolean) {
        val deadline=SystemClock.uptimeMillis()+30_000
        while(SystemClock.uptimeMillis()<deadline){if(check())return;SystemClock.sleep(50)}
        val detail = panel?.let {
            val state = listOf("dirty", "editVersion", "savedEditVersion", "foreground").joinToString { name ->
                "$name=" + it.javaClass.getDeclaredField(name).apply { isAccessible=true }.get(it)
            }
            "$state ui=" + js(it.webView, "JSON.stringify({saved:document.querySelector('#save-state').textContent,toast:document.querySelector('#toast').textContent,loading:document.querySelector('#loading-label').textContent})")
        }.orEmpty()
        fail("Timed out: $stage $detail")
    }
}
