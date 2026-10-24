package io.github.androiddesktop

import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.androiddesktop.browser.BrowserTabTransfer
import io.github.androiddesktop.files.FileTabTransfer
import io.github.androiddesktop.office.OfficeSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MultiWindowStressTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val hostPackage = instrumentation.targetContext.packageName

    @Test
    fun fourPrivilegedWindowsRetainIdentityAcrossIdleMinimizeAndRestore() {
        val store = DesktopCustomizationStore(instrumentation.targetContext)
        val original = store.load()
        val args = InstrumentationRegistry.getArguments(); val profileUserA = args.getString("profileUserA")?.toIntOrNull() ?: 12
        val profileUserB = args.getString("profileUserB")?.toIntOrNull() ?: 13; val onboardingPrefs = instrumentation.targetContext.getSharedPreferences("androiddesktop.onboarding", 0)
        val onboardingExisted = onboardingPrefs.contains("onboarding_complete_v1"); val onboardingOriginal = onboardingPrefs.getBoolean("onboarding_complete_v1", false)
        val specs = listOf(WindowSpec("设置-主体", "com.android.settings", 0),
            WindowSpec("设置-副本A", "com.android.settings", profileUserA),
            WindowSpec("设置-副本B", "com.android.settings", profileUserB),
            WindowSpec("图库-主体", "com.android.gallery3d", 0))
        val records = mutableListOf<WindowRecord>(); val summary = JSONObject().put("test", "fourPrivilegedWindowsRetainIdentityAcrossIdleMinimizeAndRestore")
            .put("hostPackage", hostPackage).put("frameMetrics", "external-release-script")
        var scenario: ActivityScenario<MainActivity>? = null; var failure: Throwable? = null
        var summaryError: Throwable? = null; val startedMs = SystemClock.elapsedRealtime()
        try {
            store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
                windowMode = DesktopWindowMode.Freeform, windowChromeStyle = DesktopWindowChromeStyle.TitleBar,
                privilegeChannel = DesktopPrivilegeChannel.Auto, lockLandscape = true))
            assertTrue(onboardingPrefs.edit().putBoolean("onboarding_complete_v1", true).commit())
            val active = ActivityScenario.launch(MainActivity::class.java)
            scenario = active
            for (spec in specs) {
                var windowId = -1
                active.onActivity { windowId = addStressWindow(it, spec) }
                assertTrue("windowId was not assigned for ${spec.label}", windowId > 0)
                records += awaitRealWindow(active, spec, windowId)
            }
            summary.put("windowCount", records.size)
                .put("uniqueDisplays", records.map { it.displayId }.distinct().size)
            assertEquals(4, records.map { it.displayId }.distinct().size)

            active.onActivity { activity ->
                records.forEach { invokeNoArg(activity, "minimizeWindow", it.windowId) }
            }
            val minimizeStartedMs = SystemClock.elapsedRealtime()
            SystemClock.sleep(8_500)
            summary.put("idleAfterMinimizeMs", SystemClock.elapsedRealtime() - minimizeStartedMs)
            for (record in records) {
                val stats = requestDisplayStats(record.core, record.displayId)
                record.json.put("minimizedDisplayStats", stats)
                assertTrue("visible=false missing: $stats", stats.contains("visible=false"))
                assertTrue("encoderLive=false missing: $stats", stats.contains("encoderLive=false"))
                val retained = record.core.taskStatus(record.displayId, record.spec.packageName, record.spec.userId)
                record.json.put("minimizedTaskStatus", retained.response)
                assertTrue("task lost while minimized: ${retained.response}", retained.success)
                assertEquals(record.taskId, taskId(retained.response))
            }
            summary.put("memoryAfterIdleMinimize", captureMemory())

            for (record in records) {
                val beforeResume = foregroundResumeMs(active, record.windowId)
                active.onActivity { activity ->
                    MainActivity::class.java
                        .getDeclaredMethod("focusColumn", Int::class.javaPrimitiveType, RectF::class.java)
                        .apply { isAccessible = true }
                        .invoke(activity, record.windowId, null)
                }
                var state: EmbeddedAppSurfaceView.State? = null
                var surfaceValid = false
                await("restore ${record.spec.label}", 30_000) {
                    active.onActivity { activity ->
                        val session = embeddedSession(activity, record.windowId)
                        state = session?.currentState
                        surfaceValid = session?.let(::surfaceHolderValid) == true
                    }
                    val current = state
                    current != null && current.launched && current.displayId == record.displayId &&
                        surfaceValid && current.foregroundResumeMs != null &&
                        current.foregroundResumeMs != beforeResume
                }
                val restored = requireNotNull(state)
                assertEquals(record.displayId, restored.displayId)
                assertFalse(restored.terminalFailure)
                record.json.put("restoredForegroundResumeMs", restored.foregroundResumeMs)
                val status = record.core.taskStatus(record.displayId, record.spec.packageName, record.spec.userId)
                record.json.put("restoredTaskStatus", status.response).put("identityRetained", true)
                assertTrue("task missing after restore: ${status.response}", status.success)
                assertEquals(record.taskId, taskId(status.response))
            }

            for (record in records.asReversed()) {
                active.onActivity { invokeNoArg(it, "removeColumnImmediate", record.windowId) }
            }
            for (record in records) {
                awaitReleased(record)
                record.json.put("released", true)
            }
            var remaining = -1
            active.onActivity { activity ->
                remaining = records.count { windowApps(activity).containsKey(it.windowId) }
            }
            assertEquals(0, remaining)
            summary.put("releasedWindows", records.size)
        } catch (error: Throwable) {
            failure = error
        } finally {
            runCatching {
                scenario?.onActivity { activity ->
                    records.asReversed().forEach { record ->
                        if (windowApps(activity).containsKey(record.windowId)) {
                            invokeNoArg(activity, "removeColumnImmediate", record.windowId)
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "Window cleanup failed", it) }
            runCatching { store.save(original) }
                .onFailure { Log.e(TAG, "DesktopCustomizationStore restore failed", it) }
            runCatching {
                val edit = onboardingPrefs.edit()
                if (onboardingExisted) edit.putBoolean("onboarding_complete_v1", onboardingOriginal) else edit.remove("onboarding_complete_v1")
                assertTrue(edit.commit())
            }.onFailure { Log.e(TAG, "Onboarding preference restore failed", it) }
            summary.put("status", if (failure == null) "passed" else "failed")
            failure?.let {
                summary.put("failureType", it.javaClass.name).put("failureMessage", it.message.orEmpty())
            }
            summary.put("durationMs", SystemClock.elapsedRealtime() - startedMs)
                .put("windows", JSONArray(records.map { it.json }))
            summaryError = runCatching { writeSummary(summary) }.exceptionOrNull()
            summaryError?.let { Log.e(TAG, "Summary write failed", it) }
            scenario?.close()
        }
        failure?.let { throw it }
        summaryError?.let { throw it }
    }

    private fun awaitRealWindow(scenario: ActivityScenario<MainActivity>, spec: WindowSpec,
        windowId: Int): WindowRecord {
        var session: EmbeddedAppSurfaceView? = null
        var state: EmbeddedAppSurfaceView.State? = null
        var surfaceValid = false
        await("real rendered window ${spec.label}", 45_000) {
            scenario.onActivity { activity ->
                session = embeddedSession(activity, windowId)
                state = session?.currentState
                surfaceValid = session?.let(::surfaceHolderValid) == true
            }
            val current = state
            current != null && current.launched && !current.terminalFailure &&
                current.displayId != null && surfaceValid
        }
        val ready = requireNotNull(state)
        val displayId = requireNotNull(ready.displayId)
        val core = coreClient(requireNotNull(session))
        val task = core.taskStatus(displayId, spec.packageName, spec.userId)
        assertTrue("initial task missing for ${spec.label}: ${task.response}", task.success)
        val id = requireNotNull(taskId(task.response)) { "initial taskId missing: ${task.response}" }
        val record = WindowRecord(spec, windowId, displayId, core, id)
        record.json.put("label", spec.label).put("packageName", spec.packageName)
            .put("userId", spec.userId).put("windowId", windowId).put("displayId", displayId)
            .put("initialTaskStatus", task.response)
            .put("initialForegroundResumeMs", ready.foregroundResumeMs ?: JSONObject.NULL)
            .put("initialSessionReadyMs", ready.sessionReadyMs ?: JSONObject.NULL)
        return record
    }

    private fun addStressWindow(activity: MainActivity, spec: WindowSpec): Int {
        val app = DesktopApp(spec.label, spec.packageName, "S", "stress", spec.userId)
        MainActivity::class.java.getDeclaredMethod("addWindow", DesktopApp::class.java, DisplayMode::class.java,
            String::class.java, Boolean::class.javaPrimitiveType, BrowserTabTransfer::class.java, RectF::class.java,
            FileTabTransfer::class.java, OfficeSource::class.java, Pair::class.java)
            .apply { isAccessible = true }.invoke(activity, app, DisplayMode.PrivilegedVirtualDisplay,
                "stress", true, null, null, null, null, null)
        return windowApps(activity).entries.last { it.value.instanceKey == app.instanceKey }.key
    }

    private fun awaitReleased(record: WindowRecord) {
        val displayManager = instrumentation.targetContext.getSystemService(DisplayManager::class.java)
        var taskGoneStatus = ""
        await("release ${record.spec.label}", 25_000) {
            val task = record.core.taskStatus(record.displayId, record.spec.packageName, record.spec.userId)
            val stats = requestDisplayStats(record.core, record.displayId)
            if (!task.success && task.response.contains("not present on display")) taskGoneStatus = task.response
            taskGoneStatus.contains("not present on display") &&
                stats == "ERR display session not found" &&
                displayManager.getDisplay(record.displayId) == null
        }
        val stats = requestDisplayStats(record.core, record.displayId)
        record.json.put("releasedTaskStatus", taskGoneStatus).put("releasedDisplayStats", stats)
        assertTrue("task removal was not confirmed: $taskGoneStatus", taskGoneStatus.contains("not present on display"))
        assertEquals("ERR display session not found", stats)
        assertNull(displayManager.getDisplay(record.displayId))
    }

    private fun requestDisplayStats(core: PrivilegedCoreClient, displayId: Int): String {
        val method = PrivilegedCoreClient::class.java.declaredMethods.first { it.name == "request" &&
            it.parameterTypes.size == 2 }.apply { isAccessible = true }
        return (method.invoke(core, "display-stats|$displayId", 4_000) as PrivilegedCoreClient.Result).response
    }

    private fun foregroundResumeMs(scenario: ActivityScenario<MainActivity>, windowId: Int): Double? { var value: Double? =
        null; scenario.onActivity { value = embeddedSession(it, windowId)?.currentState?.foregroundResumeMs }; return value }

    private fun captureMemory(): JSONObject {
        val hostPids = pidsOf(hostPackage)
        val corePids = (pidsOf("adesktop_core") + pidsOf("io.github.androiddesktop:desktop_core")).distinct()
        val appPids = (pidsOf("com.android.settings") + pidsOf("com.android.gallery3d")).distinct()
        assertTrue("host process not found: $hostPackage", hostPids.isNotEmpty())
        assertTrue("core process not found", corePids.isNotEmpty())
        assertTrue("guest app processes not found", appPids.isNotEmpty())
        val hostPss = hostPids.sumOf(::pssKb)
        val corePss = corePids.sumOf(::pssKb)
        val appPss = appPids.sumOf(::pssKb)
        assertTrue("host PSS unavailable", hostPss > 0); assertTrue("core PSS unavailable", corePss > 0)
        assertTrue("app PSS unavailable", appPss > 0)
        return JSONObject().put("hostPid", JSONArray(hostPids)).put("hostPssKb", hostPss)
            .put("corePid", JSONArray(corePids)).put("corePssKb", corePss)
            .put("appPids", JSONArray(appPids)).put("appPssKb", appPss)
    }

    private fun pidsOf(processName: String): List<Int> {
        val direct = shell("pidof $processName").trim().split(Regex("\\s+")).mapNotNull(String::toIntOrNull)
        if (direct.isNotEmpty()) return direct
        return shell("ps -A -o PID,NAME").lineSequence().mapNotNull { line -> val fields =
            line.trim().split(Regex("\\s+"), limit = 2); fields.firstOrNull()?.toIntOrNull()
                ?.takeIf { fields.size == 2 && fields[1] == processName } }.toList()
    }

    private fun pssKb(pid: Int): Int {
        val match = Regex("TOTAL PSS:\\s*(\\d+)").find(shell("dumpsys meminfo $pid"))
        assertNotNull("TOTAL PSS missing for pid=$pid", match)
        return match!!.groupValues[1].toInt()
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }

    private fun writeSummary(summary: JSONObject) {
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "multi-window-stress")
        assertTrue("Cannot create summary directory", directory.isDirectory || directory.mkdirs())
        val file = File(directory, "summary.json"); file.writeText(summary.toString(2), Charsets.UTF_8)
        Log.i(TAG, "SUMMARY_PATH=${file.absolutePath} status=${summary.optString("status")}")
    }

    private fun taskId(status: String): String? = Regex("taskId=(\\d+)").find(status)?.groupValues?.get(1)

    private fun surfaceHolderValid(session: EmbeddedAppSurfaceView): Boolean {
        return (EmbeddedAppSurfaceView::class.java.getDeclaredField("surfaceView").apply { isAccessible = true }
            .get(session) as SurfaceView).holder.surface.isValid
    }

    private fun coreClient(session: EmbeddedAppSurfaceView): PrivilegedCoreClient =
        EmbeddedAppSurfaceView::class.java.getDeclaredField("coreClient").apply { isAccessible = true }
            .get(session) as PrivilegedCoreClient

    private fun embeddedSession(activity: MainActivity, windowId: Int): EmbeddedAppSurfaceView? =
        embeddedSessions(activity)[windowId]

    @Suppress("UNCHECKED_CAST")
    private fun embeddedSessions(activity: MainActivity): Map<Int, EmbeddedAppSurfaceView> =
        MainActivity::class.java.getDeclaredField("embeddedSessions").apply { isAccessible = true }
            .get(activity) as Map<Int, EmbeddedAppSurfaceView>

    @Suppress("UNCHECKED_CAST")
    private fun windowApps(activity: MainActivity): Map<Int, DesktopApp> =
        MainActivity::class.java.getDeclaredField("windowApps").apply { isAccessible = true }
            .get(activity) as Map<Int, DesktopApp>

    private fun invokeNoArg(activity: MainActivity, name: String, value: Int) {
        MainActivity::class.java.getDeclaredMethod(name, Int::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(activity, value)
    }

    private fun await(stage: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) { if (condition()) return; SystemClock.sleep(100) }; fail("Timed out: $stage")
    }

    private data class WindowSpec(val label: String, val packageName: String, val userId: Int)

    private class WindowRecord(val spec: WindowSpec, val windowId: Int, val displayId: Int, val core: PrivilegedCoreClient,
        val taskId: String) { val json = JSONObject() }

    private companion object { const val TAG = "AndroiddesktopMultiWindowStress" }
}
