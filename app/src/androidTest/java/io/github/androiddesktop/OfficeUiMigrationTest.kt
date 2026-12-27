package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.office.OfficeFamily
import io.github.androiddesktop.office.SelfOfficeWindowPanel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Capture this app's renderer only. Wait for WebView to commit the last DOM change. */
internal fun recordWebApp(web: WebView, file: String) {
    val frame = CountDownLatch(1)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
        web.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { frame.countDown() }
        })
    }
    assertTrue("WebView frame $file", frame.await(10, TimeUnit.SECONDS))
    instrumentation.runOnMainSync {
        val image = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        try {
            web.draw(Canvas(image))
            File(web.context.filesDir, "$file.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class OfficeUiMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun evaluate(web: WebView, expression: String): String {
        val ready = CountDownLatch(1)
        var value = ""
        instrumentation.runOnMainSync {
            web.evaluateJavascript(expression) { result ->
                value = result
                ready.countDown()
            }
        }
        check(ready.await(5, TimeUnit.SECONDS)) { expression }
        return value
    }

    private fun await(web: WebView, expression: String) {
        val end = SystemClock.uptimeMillis() + 12_000
        do {
            if (evaluate(web, expression) == "true") return
            SystemClock.sleep(60)
        } while (SystemClock.uptimeMillis() < end)
        error("Editor did not reach: $expression")
    }

    @Test fun createDocument() = create(OfficeFamily.Text, "[data-create=docx]",
        "document.querySelector('#paper-wrap').offsetWidth > 0 && !document.querySelector('#save-as').disabled")

    @Test fun createWorkbook() = create(OfficeFamily.Spreadsheet, "#create",
        "document.querySelector('.jtabs-border')?.offsetHeight === 2 && " +
            "document.querySelector('#tabs button[aria-selected=true]')?.offsetWidth > 0")

    private fun create(family: OfficeFamily, create: String, editor: String) {
        withMigrationWindow { scenario ->
            lateinit var panel: SelfOfficeWindowPanel
            scenario.onActivity { activity ->
                panel = SelfOfficeWindowPanel(activity, activity, null, {}, { _, _, _ -> }, family = family)
                panel.applyBuiltinMode(DesktopDisplayMode.Desktop)
                activity.setContentView(panel)
            }
            val web = panel.webView
            try {
                await(web, "!!window.SelfOfficeUi && !!document.querySelector('$create:enabled') && " +
                    "getComputedStyle(document.querySelector('.office-glyph')).display === 'grid' && " +
                    "document.documentElement.style.getPropertyValue('--ui-scale') !== ''")
                evaluate(web, "document.querySelector('$create').click()")
                await(web, editor)
                await(web, "getComputedStyle(document.querySelector('.jtoolbar')).paddingLeft === '4px' && " +
                    "document.querySelector('.jtoolbar-item').offsetWidth > 0 && " +
                    "document.documentElement.scrollWidth <= window.innerWidth + 1")
                val name = "office-" + family.name.lowercase()
                await(web, "document.querySelector('.jtoolbar').getBoundingClientRect().top < " +
                    "document.querySelector('main').getBoundingClientRect().top")
                recordWebApp(web, name)
                scenario.onActivity { panel.applyBuiltinMode(DesktopDisplayMode.Android) }
                await(web, "document.body.classList.contains('touch-ui') && " +
                    "document.querySelector('.jtoolbar').getBoundingClientRect().top > " +
                    "document.querySelector('main').getBoundingClientRect().top && " +
                    "document.documentElement.scrollWidth <= window.innerWidth + 1 && ($editor)")
                recordWebApp(web, "$name-phone")
            } finally {
                scenario.onActivity { panel.dispose() }
            }
        }
    }
}
