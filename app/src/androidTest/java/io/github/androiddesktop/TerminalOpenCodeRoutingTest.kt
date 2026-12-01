package io.github.androiddesktop

import android.os.SystemClock
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TerminalOpenCodeRoutingTest {
    @Test
    fun bareOpenCodeReachesInteractivePtyWhileManagementCommandsStayAvailable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var panel: TerminalPanel
        lateinit var emulator: TerminalEmulatorView
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val bus = ShellCommandBus(activity, null)
                assertFalse(bus.isBuiltinCommand("opencode"))
                assertTrue(bus.isBuiltinCommand("opencode status"))
                assertTrue(bus.isBuiltinCommand("opencode install"))
                assertTrue(bus.isBuiltinCommand("neko opencode"))
                panel = TerminalPanel(activity, bus)
                val session = field<TerminalSession>(panel, "session")
                assertTrue("the routing check requires a real PTY", session.usingPty)
                emulator = field(panel, "emulator")
                activity.addContentView(panel, ViewGroup.LayoutParams(-1, -1))
                panel.runCommand("opencode() { [ -d \"\$TMPDIR\" ] && [ -w \"\$TMPDIR\" ] && printf '\\n%s%s\\n' ROUTE_ PTY_OK; }")
                panel.runCommand("opencode")
            }
            val deadline = SystemClock.uptimeMillis() + 15_000
            var observed = false
            while (!observed && SystemClock.uptimeMillis() < deadline) {
                instrumentation.runOnMainSync { observed = emulator.screenText().contains("ROUTE_PTY_OK") }
                if (!observed) SystemClock.sleep(50)
            }
            assertTrue("bare opencode did not execute in the PTY shell", observed)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(owner: Any, name: String): T =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as T
}
