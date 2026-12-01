package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class EmbeddedFocusRenderingTest {
    @Test
    fun quickFocusHandoffsKeepTheStreamAndRealBackgroundStillSuspends() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val onboarding = context.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
        val hadOnboarding = onboarding.contains("onboarding_complete_v1")
        val oldOnboarding = onboarding.getBoolean("onboarding_complete_v1", false)
        val channel = if (original.privilegeChannel == DesktopPrivilegeChannel.WirelessAdb)
            DesktopPrivilegeChannel.WirelessAdb else DesktopPrivilegeChannel.ShizukuSui
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop, privilegeChannel = channel))
        assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
        val states = CopyOnWriteArrayList<EmbeddedAppSurfaceView.State>()
        val displays = context.getSystemService(DisplayManager::class.java)
        try {
            val activity = launchHost(context)
            try {
                lateinit var view: EmbeddedAppSurfaceView
                lateinit var parent: FrameLayout
                onMain {
                    parent = activity.findViewById(android.R.id.content)
                    view = EmbeddedAppSurfaceView(activity, "com.android.settings",
                        privilegeChannel = channel, onState = states::add)
                    parent.addView(view, FrameLayout.LayoutParams(800, 600))
                }
                try {
                    await("Settings window did not render", 25_000) { states.lastOrNull()?.launched == true }
                    val id = requireNotNull(states.last().displayId)
                    val core = PrivilegedCoreClient(context)
                    val taskBefore = core.taskStatus(id, "com.android.settings")
                    assertTrue(taskBefore.response, taskBefore.success)
                    val taskId = Regex("taskId=(\\d+)").find(taskBefore.response)?.groupValues?.get(1)
                    assertNotNull(taskId)
                    states.clear()
                    repeat(8) {
                        onMain { view.setForeground(false) }
                        Thread.sleep(90)
                        assertEquals("Brief focus handoffs must keep the display on", Display.STATE_ON,
                            displays.getDisplay(id)?.state)
                        onMain { view.setForeground(true) }
                        Thread.sleep(90)
                    }
                    assertTrue("Quick focus changes must not reconnect the AVC decoder",
                        states.none { !it.launched })

                    states.clear()
                    onMain { view.setForeground(false) }
                    assertTrue(core.setDisplayVisible(id, false).success)
                    await("The forced stream closure did not stop the display", 2_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                    Thread.sleep(120)
                    onMain { view.setForeground(true) }
                    await("A stream closed during the focus grace period must reconnect", 12_000) {
                        states.any { !it.launched } && states.lastOrNull()?.launched == true &&
                            displays.getDisplay(id)?.state == Display.STATE_ON
                    }

                    onMain { view.setForeground(false) }
                    await("A sustained background window must stop its display", 4_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                    assertTrue(displayStats(core, id).contains("encoderLive=true"))
                    Thread.sleep(8_500)
                    val reclaimed = displayStats(core, id)
                    assertTrue("An idle window must release its encoder: $reclaimed", reclaimed.contains("encoderLive=false"))
                    assertTrue(reclaimed.contains("visible=false"))
                    states.clear()
                    onMain { view.setForeground(true) }
                    await("Suspended window did not resume its existing task", 12_000) {
                        states.lastOrNull()?.launched == true
                    }
                    assertTrue("A real suspension must reconnect the stream", states.any { !it.launched })
                    assertEquals(id, states.last().displayId)
                    val taskAfter = core.taskStatus(id, "com.android.settings")
                    assertTrue(taskAfter.response, taskAfter.success)
                    assertEquals("Idle reclamation must retain the existing Android task", taskId,
                        Regex("taskId=(\\d+)").find(taskAfter.response)?.groupValues?.get(1))

                    onMain {
                        view.setWindowResourcePolicy(false, 12, 500L, 5_000L)
                        view.setForeground(false, immediate = true)
                    }
                    await("The hidden display did not receive the delayed frame limit", 3_000) {
                        displayStats(core, id).contains("frameLimitFps=12")
                    }
                    val limitedWhileHidden = displayStats(core, id)
                    assertTrue("Frame limit must not release an encoder before the configured delay: $limitedWhileHidden",
                        limitedWhileHidden.contains("encoderLive=true"))
                    assertFalse(limitedWhileHidden.contains("codedFrameLimitFps=12"))
                    states.clear()
                    onMain { view.setForeground(true) }
                    await("Restoring before the release deadline must apply the new encoder limit", 12_000) {
                        val stats = displayStats(core, id)
                        states.lastOrNull()?.launched == true && stats.contains("encoderLive=true") &&
                            stats.contains("codedFrameLimitFps=12")
                    }
                    assertEquals(id, states.last().displayId)
                    val taskAfterLimit = core.taskStatus(id, "com.android.settings")
                    assertTrue(taskAfterLimit.response, taskAfterLimit.success)
                    assertEquals(taskId, Regex("taskId=(\\d+)").find(taskAfterLimit.response)?.groupValues?.get(1))

                    onMain { view.setForeground(false, immediate = true) }
                    await("Minimizing or stopping the workspace must suspend the display", 2_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                } finally {
                    onMain { view.releaseSession(); parent.removeView(view) }
                }
            } finally {
                onMain { activity.finishAndRemoveTask() }
                await("Host activity did not finish", 10_000) { activity.isDestroyed }
            }
        } finally {
            store.save(original)
            val edit = onboarding.edit()
            if (hadOnboarding) edit.putBoolean("onboarding_complete_v1", oldOnboarding)
            else edit.remove("onboarding_complete_v1")
            assertTrue(edit.commit())
        }
    }

    private fun await(message: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!condition() && SystemClock.uptimeMillis() < deadline) Thread.sleep(30)
        assertTrue(message, condition())
    }

    private fun launchHost(context: Context): MainActivity {
        context.startActivity(
            Intent(Intent.ACTION_MAIN)
                .setClassName(context, MainActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        var activity: MainActivity? = null
        await("Resumed MainActivity", 15_000) {
            onMain {
                activity = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>()
                    .lastOrNull { !it.isFinishing && !it.isDestroyed }
            }
            activity != null
        }
        return requireNotNull(activity)
    }

    private fun onMain(block: () -> Unit) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun displayStats(core: PrivilegedCoreClient, displayId: Int): String {
        val result = core.displayStats(displayId)
        assertTrue(result.response, result.success)
        return result.response
    }
}
