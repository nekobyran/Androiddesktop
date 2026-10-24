package io.github.androiddesktop

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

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
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
            privilegeChannel = DesktopPrivilegeChannel.ShizukuSui))
        assertTrue(onboarding.edit().putBoolean("onboarding_complete_v1", true).commit())
        val states = CopyOnWriteArrayList<EmbeddedAppSurfaceView.State>()
        val displays = context.getSystemService(DisplayManager::class.java)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var view: EmbeddedAppSurfaceView
                lateinit var parent: FrameLayout
                scenario.onActivity { activity ->
                    parent = activity.findViewById(android.R.id.content)
                    view = EmbeddedAppSurfaceView(activity, "com.android.settings",
                        privilegeChannel = DesktopPrivilegeChannel.ShizukuSui, onState = states::add)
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
                        scenario.onActivity { view.setForeground(false) }
                        Thread.sleep(90)
                        assertEquals("Brief focus handoffs must keep the display on", Display.STATE_ON,
                            displays.getDisplay(id)?.state)
                        scenario.onActivity { view.setForeground(true) }
                        Thread.sleep(90)
                    }
                    assertTrue("Quick focus changes must not reconnect the AVC decoder",
                        states.none { !it.launched })

                    states.clear()
                    scenario.onActivity { view.setForeground(false) }
                    assertTrue(core.setDisplayVisible(id, false).success)
                    await("The forced stream closure did not stop the display", 2_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                    Thread.sleep(120)
                    scenario.onActivity { view.setForeground(true) }
                    await("A stream closed during the focus grace period must reconnect", 12_000) {
                        states.any { !it.launched } && states.lastOrNull()?.launched == true &&
                            displays.getDisplay(id)?.state == Display.STATE_ON
                    }

                    scenario.onActivity { view.setForeground(false) }
                    await("A sustained background window must stop its display", 4_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                    assertTrue(displayStats(context, id).contains("encoderLive=true"))
                    Thread.sleep(8_500)
                    val reclaimed = displayStats(context, id)
                    assertTrue("An idle window must release its encoder: $reclaimed", reclaimed.contains("encoderLive=false"))
                    assertTrue(reclaimed.contains("visible=false"))
                    states.clear()
                    scenario.onActivity { view.setForeground(true) }
                    await("Suspended window did not resume its existing task", 12_000) {
                        states.lastOrNull()?.launched == true
                    }
                    assertTrue("A real suspension must reconnect the stream", states.any { !it.launched })
                    assertEquals(id, states.last().displayId)
                    val taskAfter = core.taskStatus(id, "com.android.settings")
                    assertTrue(taskAfter.response, taskAfter.success)
                    assertEquals("Idle reclamation must retain the existing Android task", taskId,
                        Regex("taskId=(\\d+)").find(taskAfter.response)?.groupValues?.get(1))

                    scenario.onActivity { view.setForeground(false, immediate = true) }
                    await("Minimizing or stopping the workspace must suspend the display", 2_000) {
                        displays.getDisplay(id)?.state == Display.STATE_OFF
                    }
                } finally {
                    scenario.onActivity { view.releaseSession(); parent.removeView(view) }
                }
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

    private fun displayStats(context: Context, displayId: Int): String =
        CoreLocalTransport.connectTrusted(CoreLocalTransport.CONTROL_SOCKET, 2_000).use { connection ->
            val writer = OutputStreamWriter(connection.outputStream, Charsets.UTF_8)
            writer.write(CoreAuthTokenStore(context).ensureToken())
            writer.write("|display-stats|$displayId\n")
            writer.flush()
            BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).readLine().orEmpty()
        }
}
