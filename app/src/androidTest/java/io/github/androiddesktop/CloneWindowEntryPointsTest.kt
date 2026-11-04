package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 分身窗口的真实入口：同一 package 的两个 userId 走 [MainActivity.openAppInDesktopWindow]，
 * 各自拿到互不相同的真实 displayId，顶栏各自出现运行按钮，点击后焦点落在正确的 windowId 上，
 * 再次打开同一身份只复用既有窗口。
 *
 * 两个分身分两批打开：Main 只把最新窗口排到前台，先开一个并等它真的出帧，再开第二个，
 * 这样每个身份的首帧都在它自己的前台窗口里被观测到。
 */
@RunWith(AndroidJUnit4::class)
class CloneWindowEntryPointsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun samePackageTwoUsersOpenIndependentWindowsAndRouteFocusByUser() {
        val args = InstrumentationRegistry.getArguments()
        val userA = requireNotNull(args.getString("profileUserA")).toInt()
        val userB = requireNotNull(args.getString("profileUserB")).toInt()
        assertNotEquals("clone fixture needs two distinct profiles", userA, userB)

        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val savedDesktopScale = GlobalUiScale.scale(context, DesktopDisplayMode.Desktop)
        val savedDesktopFont = GlobalUiScale.font(context, DesktopDisplayMode.Desktop)
        val packageName = "com.android.settings"
        val appA = DesktopApp("Settings A", packageName, "S", "clone entry fixture", userA)
        val appB = DesktopApp("Settings B", packageName, "S", "clone entry fixture", userB)
        assertNotEquals(appA.instanceKey, appB.instanceKey)
        assertEquals(DesktopCoreNative.desktopAppIdentity(packageName, userA), appA.instanceKey)

        val activityRef = AtomicReference<MainActivity>()
        var scenarioRef: ActivityScenario<MainActivity>? = null
        try {
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, 100)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, 100)
            store.save(
                original.copy(
                    displayMode = DesktopDisplayMode.Desktop,
                    finderEnabled = true,
                ),
            )
            val scenario = ActivityScenario.launch(MainActivity::class.java)
            scenarioRef = scenario

            var windowIdA = -1
            var windowIdB = -1
            var sessionA: EmbeddedAppSurfaceView? = null
            var sessionB: EmbeddedAppSurfaceView? = null
            var windowsAfterOpen = -1

            // ① 先只开 A，等它真的出帧并记下自己的 displayId，再开 B。
            scenario.onActivity { activity ->
                activityRef.set(activity)
                openDesktopWindow(activity, appA)
                windowIdA = windowApps(activity).entries.first { it.value.instanceKey == appA.instanceKey }.key
                sessionA = embeddedSessions(activity)[windowIdA]
            }
            val host = requireNotNull(activityRef.get())
            val cloneA = requireNotNull(sessionA) { "clone A embedded session missing" }
            await("clone A first frame") { cloneA.currentState.launched || cloneA.currentState.terminalFailure }
            val stateA = cloneA.currentState
            if (stateA.terminalFailure) fail("clone A must reach a real frame: $stateA")
            val displayA = requireNotNull(stateA.displayId) { "clone A displayId missing" }

            scenario.onActivity { activity ->
                openDesktopWindow(activity, appB)
                val windows = windowApps(activity)
                windowIdB = windows.entries.first { it.value.instanceKey == appB.instanceKey }.key
                windowsAfterOpen = windows.size
                sessionB = embeddedSessions(activity)[windowIdB]
                assertNotEquals("two clone users must not share one window id", windowIdA, windowIdB)
            }
            val cloneB = requireNotNull(sessionB) { "clone B embedded session missing" }
            assertNotEquals("clone fixture must use two embedded sessions", cloneA, cloneB)
            await("clone B first frame") { cloneB.currentState.launched || cloneB.currentState.terminalFailure }
            val stateB = cloneB.currentState
            if (stateB.terminalFailure) fail("clone B must reach a real frame: $stateB")
            val displayB = requireNotNull(stateB.displayId) { "clone B displayId missing" }
            assertNotEquals("each clone identity must own its own display", displayA, displayB)

            val client = PrivilegedCoreClient(context)
            val taskA = client.taskStatus(displayA, packageName, userA)
            val taskB = client.taskStatus(displayB, packageName, userB)
            assertTrue("clone A task must be top on its own display: ${taskA.response}", taskA.success)
            assertTrue("clone B task must be top on its own display: ${taskB.response}", taskB.success)
            assertFalse(
                "clone A display must not host the other user",
                client.taskStatus(displayA, packageName, userB).success,
            )
            assertFalse(
                "clone B display must not host the other user",
                client.taskStatus(displayB, packageName, userA).success,
            )

            val tagA = "topbar-running-${appA.instanceKey}"
            val tagB = "topbar-running-${appB.instanceKey}"
            await("both clone topbar entries") {
                onMain {
                    val root = rootLayer(host)
                    root.findViewWithTag<View>(tagA) != null && root.findViewWithTag<View>(tagB) != null
                }
            }

            // ② 焦点必须按身份切换，不能串到另一个 userId；每次切换都等前台分身重新出帧。
            val resumeA0 = cloneA.currentState.foregroundResumeMs
            scenario.onActivity { activity ->
                val root = rootLayer(activity)
                val buttonA = requireNotNull(root.findViewWithTag<View>(tagA)) { "clone A topbar button missing" }
                val buttonB = requireNotNull(root.findViewWithTag<View>(tagB)) { "clone B topbar button missing" }
                assertFalse("clone buttons must be distinct views", buttonA === buttonB)
                assertTrue("clone A topbar button must be clickable", buttonA.performClick())
                assertEquals("focus must follow clone A", appA.instanceKey, focusedIdentity(activity))
            }
            await("clone A visible frame after focusing it") {
                cloneA.currentState.launched && cloneA.currentState.foregroundResumeMs != resumeA0
            }

            val resumeB0 = cloneB.currentState.foregroundResumeMs
            scenario.onActivity { activity ->
                val buttonB = requireNotNull(rootLayer(activity).findViewWithTag<View>(tagB)) { "clone B topbar button missing" }
                assertTrue("clone B topbar button must be clickable", buttonB.performClick())
                assertEquals("focus must follow clone B", appB.instanceKey, focusedIdentity(activity))
            }
            await("clone B visible frame after focusing it") {
                cloneB.currentState.launched && cloneB.currentState.foregroundResumeMs != resumeB0
            }

            // ③ 最后一次切回 A，等它真的重新出帧后再截图；截图失败必须显式暴露。
            val resumeA2 = cloneA.currentState.foregroundResumeMs
            scenario.onActivity { activity ->
                val buttonA = requireNotNull(rootLayer(activity).findViewWithTag<View>(tagA)) { "clone A topbar button missing" }
                assertTrue("clone A topbar button must stay clickable", buttonA.performClick())
                assertEquals("focus must return to clone A", appA.instanceKey, focusedIdentity(activity))
            }
            instrumentation.waitForIdleSync()
            await("focused clone A frame after focus switch") {
                cloneA.currentState.launched &&
                    cloneA.currentState.foregroundResumeMs != resumeA2 &&
                    onMain { focusedIdentity(host) == appA.instanceKey }
            }
            val shot = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) { "clone screenshot unavailable" }
            try {
                File(requireNotNull(context.getExternalFilesDir(null)), "clone-entrypoints.png")
                    .outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                shot.recycle()
            }

            // 再次打开同一身份：单实例复用，不新增窗口、不重建会话，焦点回到该窗口。
            scenario.onActivity { activity ->
                openDesktopWindow(activity, appA)
                val windows = windowApps(activity)
                assertEquals("reopening a clone identity must not add a window", windowsAfterOpen, windows.size)
                assertEquals(
                    "clone A identity must still own exactly one window",
                    1,
                    windows.values.count { it.instanceKey == appA.instanceKey },
                )
                assertEquals(windowIdA, windows.entries.first { it.value.instanceKey == appA.instanceKey }.key)
                assertSame(
                    "reopening a clone must reuse its embedded session",
                    cloneA,
                    embeddedSessions(activity)[windowIdA],
                )
                assertEquals("reopened clone must take focus", appA.instanceKey, focusedIdentity(activity))
            }

            Log.i(
                "AndroiddesktopCloneTest",
                "CLONE_ENTRYPOINTS_OK pkg=$packageName userA=$userA userB=$userB " +
                    "displayA=$displayA displayB=$displayB windowA=$windowIdA windowB=$windowIdB " +
                    "taskA=${taskA.response} taskB=${taskB.response}",
            )
        } finally {
            val scenario = scenarioRef
            if (scenario != null) {
                try {
                    scenario.onActivity { activity ->
                        val owned = windowApps(activity).entries
                            .filter { it.value.packageName == packageName && it.value.userId in setOf(userA, userB) }
                            .map { it.key }
                        owned.forEach { id -> removeColumn(activity, id) }
                    }
                } finally {
                    scenario.close()
                }
            }
            store.save(original)
            GlobalUiScale.setScale(context, DesktopDisplayMode.Desktop, savedDesktopScale)
            GlobalUiScale.setFont(context, DesktopDisplayMode.Desktop, savedDesktopFont)
        }
    }

    private fun openDesktopWindow(activity: MainActivity, app: DesktopApp) {
        MainActivity::class.java
            .getDeclaredMethod(
                "openAppInDesktopWindow",
                DesktopApp::class.java,
                View::class.java,
                Boolean::class.javaPrimitiveType,
            )
            .apply { isAccessible = true }
            .invoke(activity, app, null, false)
    }

    private fun removeColumn(activity: MainActivity, windowId: Int) {
        MainActivity::class.java.getDeclaredMethod("removeColumn", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(activity, windowId)
    }

    private fun focusedIdentity(activity: MainActivity): String? {
        val manager = readField<NiriStyleWindowManager>(activity, "niriManager")
        val focusedId = manager.snapshot().focusedWindowId.takeIf { it >= 0 } ?: return null
        return windowApps(activity)[focusedId]?.instanceKey
    }

    private fun rootLayer(activity: MainActivity): View = readField(activity, "rootLayer")

    @Suppress("UNCHECKED_CAST")
    private fun windowApps(activity: MainActivity): Map<Int, DesktopApp> =
        readField<Map<Int, DesktopApp>>(activity, "windowApps")

    @Suppress("UNCHECKED_CAST")
    private fun embeddedSessions(activity: MainActivity): Map<Int, EmbeddedAppSurfaceView> =
        readField<Map<Int, EmbeddedAppSurfaceView>>(activity, "embeddedSessions")

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(instance: Any, name: String): T {
        val field = instance.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(instance) as T
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(45)
        }
        fail("Timed out: $stage")
    }
}
