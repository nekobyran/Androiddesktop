package io.github.androiddesktop

import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.TypedValue
import android.animation.ValueAnimator
import android.graphics.Bitmap
import java.io.File
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.AndroidDesktopBrowserPanel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class DisplayProfileTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun switchingProfilesRetainsActivityWindowAndUnsavedPage() {
        val context = instrumentation.targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val originalPhone = phoneFont()
        val saved = DesktopDisplayMode.entries.associateWith { GlobalUiScale.scale(context, it) to GlobalUiScale.font(context, it) }
        try {
            setPhoneFont("1.0")
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 125)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Android, 80)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Android, 110)
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activityIdentity: MainActivity
                lateinit var page: WebView
                var windowId = 0
                var addressSp = 0f
                scenario.onActivity { activity ->
                    activityIdentity = activity
                    val app = activity.javaClass.getDeclaredMethod("browserApp").apply { isAccessible = true }.invoke(activity)
                    val add = activity.javaClass.declaredMethods.single { it.name == "addWindow" }
                    add.isAccessible = true
                    val args = arrayOfNulls<Any?>(add.parameterCount)
                    args[0] = app; args[1] = DisplayMode.PlaceholderSurface; args[2] = "Display profile test"; args[3] = true
                    add.invoke(activity, *args)
                    val panels = field<Map<Int, AndroidDesktopBrowserPanel>>(activity, "browserPanels")
                    windowId = panels.keys.last()
                    val panel = panels.getValue(windowId)
                    val address = descendants(panel).filterIsInstance<EditText>().first()
                    addressSp = TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, address.textSize, activity.resources.displayMetrics)
                    address.setText("https://profile.androiddesktop.invalid/")
                    address.onEditorAction(EditorInfo.IME_ACTION_GO)
                    page = descendants(panel).filterIsInstance<WebView>().single()
                    page.loadDataWithBaseURL("https://profile.androiddesktop.invalid/", "<html><head><title>Profile fixture</title></head><body><input id='draft' value='initial'></body></html>", "text/html", "UTF-8", null)
                }
                await("page") { js(page, "document.title") == "\"Profile fixture\"" }
                js(page, "document.querySelector('input').value='profile unsaved'; window.marker=93")
                val painted = CountDownLatch(1)
                instrumentation.runOnMainSync {
                    page.postVisualStateCallback(SystemClock.uptimeMillis(), object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) { page.postOnAnimation { page.postOnAnimation { painted.countDown() } } }
                    })
                }
                assertTrue("fixture painted before scene capture", painted.await(5, TimeUnit.SECONDS))
                scenario.onActivity {
                    assertEquals(160, it.resources.configuration.densityDpi)
                    assertEquals(1.25f, it.resources.configuration.fontScale, 0.001f)
                    apply(it, store, original.copy(displayMode = DesktopDisplayMode.Android))
                }
                captureModeTransition(scenario, "mode-mobile-mid")
                await("mobile profile") {
                    var applied = false
                    scenario.onActivity { applied = it.resources.configuration.fontScale != 1.25f }
                    applied
                }
                setPhoneFont("1.6")
                await("mobile accessibility font") {
                    var applied = false
                    scenario.onActivity { applied = kotlin.math.abs(it.resources.configuration.fontScale - 1.76f) < 0.001f }
                    applied
                }
                scenario.onActivity {
                    val address = descendants(field<Map<Int, AndroidDesktopBrowserPanel>>(it, "browserPanels").getValue(windowId)).filterIsInstance<EditText>().first()
                    val expected = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, addressSp, it.resources.displayMetrics)
                    assertEquals("address font must keep its logical size after system configuration changes", expected, address.textSize, 0.5f)
                }
                setPhoneFont("1.0")
                await("mobile font restoration") {
                    var applied = false
                    scenario.onActivity { applied = kotlin.math.abs(it.resources.configuration.fontScale - 1.1f) < 0.001f }
                    applied
                }
                scenario.onActivity {
                    assertSame(activityIdentity, it)
                    assertSame(page, descendants(field<Map<Int, AndroidDesktopBrowserPanel>>(it, "browserPanels").getValue(windowId)).filterIsInstance<WebView>().single())
                    apply(it, store, original.copy(displayMode = DesktopDisplayMode.Desktop))
                }
                await("desktop profile") {
                    var applied = false
                    scenario.onActivity { applied = it.resources.configuration.densityDpi == 160 && it.resources.configuration.fontScale == 1.25f }
                    applied
                }
                assertEquals("\"profile unsaved\"", js(page, "document.querySelector('input').value"))
                assertEquals("93", js(page, "window.marker"))
                Log.i("AndroiddesktopDisplayTest", "MODE_PROFILE_OK activitySame=true webViewSame=true unsavedForm=true desktopDensity=160 desktopFont=1.25 mobileScale=80 mobileFont=110")
            }
        } finally {
            setPhoneFont(originalPhone)
            saved.forEach { (mode, value) -> GlobalUiScale.setScale(context, mode, value.first); GlobalUiScale.setFont(context, mode, value.second) }
            store.save(original)
        }
    }

    @Test
    fun nativeTaskUsesItsOwnDensityAndFontWithoutChangingUserOrTask() {
        val client = PrivilegedCoreClient(instrumentation.targetContext)
        val user = requireNotNull(InstrumentationRegistry.getArguments().getString("profileUserA")).toInt()
        val originalPhoneFont = phoneFont()
        val display = requireNotNull(client.createTrustedDisplay(800, 600, 160, 60).info)
        try {
            val profile = client.setDisplayProfile(display.displayId, 160, 1.25f)
            assertTrue(profile.response, profile.success)
            val launched = client.launch(display.displayId, "com.android.settings", user)
            assertTrue(launched.response, launched.success)
            val initial = configuration(client, display.displayId, user, 160, 1.25f)
            val task = Regex("taskId=(\\d+)").find(initial)!!.groupValues[1]
            val changed = client.setDisplayProfile(display.displayId, 240, 1.4f)
            assertTrue(changed.response, changed.success)
            val scaled = configuration(client, display.displayId, user, 240, 1.4f)
            assertEquals(task, Regex("taskId=(\\d+)").find(scaled)!!.groupValues[1])
            assertTrue(scaled.contains("userId=$user"))
            Log.i("AndroiddesktopDisplayTest", "NATIVE_PROFILE_OK $scaled taskRetained=true")
        } finally { client.releaseTrustedDisplay(display.displayId) }
        assertEquals("phone font restored", originalPhoneFont, phoneFont())
    }

    private fun phoneFont(): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand("settings --user 0 get system font_scale")
    ).bufferedReader().use { it.readText().trim() }

    @Test
    fun mobileUsesThePhonePreferenceAndPreservesManualChangesDuringNativeSession() {
        val context = instrumentation.targetContext
        val client = PrivilegedCoreClient(context)
        val savedPhone = phoneFont()
        val savedMobile = GlobalUiScale.font(context, DesktopDisplayMode.Android)
        val savedDesktop = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        val display = requireNotNull(client.createTrustedDisplay(800, 600, 160, 60).info)
        var released = false
        try {
            GlobalUiScale.setFont(context, DesktopDisplayMode.Android, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 125)
            val first = client.setDisplayProfile(display.displayId, 160, 1.25f)
            assertTrue(first.response, first.success)
            setPhoneFont("1.6")
            assertEquals("manual phone setting committed", "1.6", phoneFont())
            val second = client.setDisplayProfile(display.displayId, 160, 1.4f)
            assertTrue(second.response, second.success)
            val lease = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "settings --user 0 get secure androiddesktop_font_lease_v1"
            )).bufferedReader().use { it.readText().trim() }
            Log.i("AndroiddesktopDisplayTest", "PHONE_FONT_DIAGNOSTIC phone=${phoneFont()} lease=$lease mobile=${GlobalUiScale.profile(context, DesktopDisplayMode.Android).fontScale}")
            assertEquals(1.6f, GlobalUiScale.profile(context, DesktopDisplayMode.Android).fontScale, 0.001f)
            assertEquals(1.25f, GlobalUiScale.profile(context, DesktopDisplayMode.Desktop).fontScale, 0.001f)
            assertTrue(client.releaseTrustedDisplay(display.displayId).success)
            released = true
            assertEquals("1.6", phoneFont())
            Log.i("AndroiddesktopDisplayTest", "PHONE_FONT_MANUAL_OK mobileBase=1.6 desktopFont=1.25 nativeFont=1.4 manualPhonePreferenceRetained=true")
        } finally {
            if (!released) client.releaseTrustedDisplay(display.displayId)
            setPhoneFont(savedPhone)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Android, savedMobile)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, savedDesktop)
        }
    }

    private fun setPhoneFont(value: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand("settings --user 0 put system font_scale $value")
    ).bufferedReader().use { it.readText() }

    private fun captureModeTransition(scenario: ActivityScenario<MainActivity>, name: String) {
        var fraction = 0f
        val deadline = SystemClock.uptimeMillis() + 3000
        while (SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { activity ->
                val transition = field<Lazy<DesktopModeTransition>>(activity, "displayModeTransition\$delegate").value
                val animation = transition.javaClass.getDeclaredField("animator").apply { isAccessible = true }.get(transition) as? ValueAnimator
                fraction = animation?.animatedFraction ?: 0f
            }
            if (fraction in 0.01f..0.9999f) break
            SystemClock.sleep(2)
        }
        assertTrue("mode animation intermediate frame fraction=$fraction", fraction in 0.01f..0.9999f)
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val folder = File(instrumentation.targetContext.filesDir, "display-profile-verification").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i("AndroiddesktopDisplayTest", "MODE_ANIMATION_MID fraction=$fraction image=$name.png width=${image.width} height=${image.height}")
        image.recycle()
    }

    private fun configuration(client: PrivilegedCoreClient, display: Int, user: Int, density: Int, font: Float): String {
        var result = ""
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) {
            result = client.taskConfiguration(display, "com.android.settings", user).response
            if (result.contains("density=$density ") && result.contains("fontScale=$font")) return result
            SystemClock.sleep(40)
        }
        fail("Native configuration density=$density fontScale=$font; last reply: $result")
        return result
    }
    private fun apply(activity: MainActivity, store: DesktopCustomizationStore, value: DesktopCustomization) {
        store.save(value)
        activity.javaClass.getDeclaredMethod("applyDesktopCustomization", DesktopCustomization::class.java).apply { isAccessible = true }.invoke(activity, value)
    }
    @Suppress("UNCHECKED_CAST") private fun <T> field(activity: MainActivity, name: String): T = activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view); if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun js(page: WebView, code: String): String {
        val latch = CountDownLatch(1); var result = ""
        instrumentation.runOnMainSync { page.evaluateJavascript(code) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return result
    }
    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < deadline) { if (condition()) return; SystemClock.sleep(40) }
        fail("Timed out: $stage")
    }
}
