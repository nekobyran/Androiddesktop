package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/** Uses the same accessible controls and persisted setting as a user of the signed APK. */
@RunWith(AndroidJUnit4::class)
class SettingsDropdownTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val hostPackage = instrumentation.targetContext.packageName

    @Test
    fun privilegeDropdownOpensOnTouchAndCommitsSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("androiddesktop.customization.v1", Context.MODE_PRIVATE)
        val original = preferences.getString("privilege_channel", null)
        assertTrue(preferences.edit().putString("privilege_channel", "Auto").commit())
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            click(awaitNode { it.contentDescription?.toString() == "androiddesktop-dock-launcher" })
            click(awaitNode { it.contentDescription?.toString() == "启动 设置 · androiddesktop-launch-app-io.github.androiddesktop.internal.settings" })
            saveScreenshot(context, "settings-dropdown-host-opened.png")
            click(awaitNode { it.text?.toString() == "窗口" })
            instrumentation.waitForIdleSync()
            Thread.sleep(450)
            val pendingInput = awaitNode { it.contentDescription?.toString() == "特权通道" }
            pendingInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            instrumentation.waitForIdleSync()
            Thread.sleep(220)
            val input = awaitNode {
                it.contentDescription?.toString() == "特权通道" && it.isVisibleToUser
            }
            val bounds = Rect()
            input.getBoundsInScreen(bounds)
            val down = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    bounds.right - 24f, bounds.exactCenterY(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
                event.recycle()
                if (action == MotionEvent.ACTION_DOWN) Thread.sleep(120)
            }
            val option = awaitNode { it.text?.toString() == "Shizuku / Sui" }
            saveScreenshot(context, "settings-privilege-dropdown-open.png")
            click(option)
            instrumentation.waitForIdleSync()
            assertEquals("ShizukuSui", preferences.getString("privilege_channel", null))
            saveScreenshot(context, "settings-privilege-dropdown-selected.png")
        } finally {
            scenario.close()
            assertTrue(preferences.edit().putString("privilege_channel", original).commit())
        }
    }

    private fun click(node: AccessibilityNodeInfo) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
            event.recycle()
            if (action == MotionEvent.ACTION_DOWN) Thread.sleep(120)
        }
        instrumentation.waitForIdleSync()
    }

    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (SystemClock.uptimeMillis() < deadline) {
            automation.rootInActiveWindow?.let { find(it, predicate)?.let { result -> return result } }
            for (window in automation.windows) {
                window.root?.let { find(it, predicate)?.let { result -> return result } }
            }
            Thread.sleep(80)
        }
        error("Requested settings control is not visible")
    }

    private fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node.packageName?.toString() == hostPackage && predicate(node)) return node
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { find(it, predicate)?.let { result -> return result } }
        }
        return null
    }

    private fun saveScreenshot(context: Context, name: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(context.getExternalFilesDir(null), "verification")
        directory.mkdirs()
        val output = FileOutputStream(File(directory, name))
        try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
        finally { output.close(); bitmap.recycle() }
    }
}
