package io.github.androiddesktop

import android.os.SystemClock
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class EmbeddedRenderPolicyRaceTest {
    @Test fun minimizeDuringPendingResumeKeepsDisplayHiddenAndTask() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val core = PrivilegedCoreClient(instrumentation.targetContext)
        val target = instrumentation.context.packageName
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var view: EmbeddedAppSurfaceView
            lateinit var parent: FrameLayout
            scenario.onActivity { activity ->
                parent = activity.findViewById(android.R.id.content)
                view = EmbeddedAppSurfaceView(
                    activity, target, privilegeChannel = DesktopPrivilegeChannel.ShizukuSui, onState = {},
                )
                parent.addView(view, FrameLayout.LayoutParams(640, 480))
            }
            try {
                await("fixture display") { onMain(scenario) { view.currentState.launched } }
                val displayId = onMainValue(scenario) { requireNotNull(view.currentState.displayId) }
                val before = core.taskStatus(displayId, target)
                assertTrue(before.response, before.success)
                val taskId = requireNotNull(Regex("taskId=(\\d+)").find(before.response)).groupValues[1]
                scenario.onActivity { view.setForeground(false, immediate = true) }
                await("display hidden") { core.displayStats(displayId).response.contains("visible=false") }

                val resumeStarted = CountDownLatch(1)
                val resumeObserved = CountDownLatch(1)
                val becameVisible = AtomicBoolean(false)
                Thread {
                    resumeStarted.await()
                    val deadline = SystemClock.uptimeMillis() + 4_000L
                    while (SystemClock.uptimeMillis() < deadline) {
                        if (core.displayStats(displayId).response.contains("visible=true")) {
                            becameVisible.set(true)
                            break
                        }
                        SystemClock.sleep(20L)
                    }
                    resumeObserved.countDown()
                }.apply { isDaemon = true; start() }
                scenario.onActivity {
                    view.setForeground(true)
                    resumeStarted.countDown()
                    assertTrue("CORE resume must complete before the UI callback", resumeObserved.await(5, TimeUnit.SECONDS))
                    assertTrue("CORE resume never became visible", becameVisible.get())
                    view.setForeground(false, immediate = true)
                }
                await("final minimize hides display") {
                    core.displayStats(displayId).response.contains("visible=false")
                }
                scenario.onActivity { view.setForeground(true) }
                await("same display resumed") { onMain(scenario) { view.hasConfirmedSurface() } }
                assertEquals(displayId, onMainValue(scenario) { view.currentState.displayId })
                val after = core.taskStatus(displayId, target)
                assertTrue(after.response, after.success)
                assertEquals(taskId, requireNotNull(Regex("taskId=(\\d+)").find(after.response)).groupValues[1])
            } finally {
                scenario.onActivity { view.releaseSession(); parent.removeView(view) }
            }
        }
    }

    private fun await(stage: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(30L)
        }
        fail("Timed out: $stage")
    }

    private fun onMain(scenario: ActivityScenario<MainActivity>, condition: () -> Boolean): Boolean =
        onMainValue(scenario, condition)

    private fun <T> onMainValue(scenario: ActivityScenario<MainActivity>, value: () -> T): T {
        var result: Any? = null
        scenario.onActivity { result = value() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
