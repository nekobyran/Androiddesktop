package io.github.androiddesktop

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Measures real visible-frame restoration, including snapshot/decoder ownership races. */
@RunWith(AndroidJUnit4::class)
class EmbeddedRenderLifecycleTest {
    @Test
    fun twoRealDisplaysSurviveBackgroundReclaimAndRapidFocusChanges() {
        val args = InstrumentationRegistry.getArguments()
        val userA = requireNotNull(args.getString("profileUserA")).toInt()
        val userB = requireNotNull(args.getString("profileUserB")).toInt()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var first: EmbeddedAppSurfaceView
            lateinit var second: EmbeddedAppSurfaceView
            scenario.onActivity { activity ->
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                first = EmbeddedAppSurfaceView(activity, "com.android.settings", targetUserId = userA, onState = {})
                second = EmbeddedAppSurfaceView(activity, "com.android.settings", targetUserId = userB, onState = {})
                row.addView(first, LinearLayout.LayoutParams(0, -1, 1f))
                row.addView(second, LinearLayout.LayoutParams(0, -1, 1f))
                activity.setContentView(row)
            }
            await("initial displays") { first.currentState.launched && second.currentState.launched }
            val firstId = requireNotNull(first.currentState.displayId)
            val secondId = requireNotNull(second.currentState.displayId)
            assertNotEquals(firstId, secondId)
            val initialFirst = first.currentState.sessionReadyMs
            val initialSecond = second.currentState.sessionReadyMs
            val activePss = Debug.getPss()
            scenario.onActivity { first.setForeground(false); second.setForeground(false) }
            SystemClock.sleep(9_200) // The core's 8-second encoder reclamation deadline is intentional.
            val backgroundPss = Debug.getPss()
            val timings = mutableListOf<Double>()
            repeat(6) { index ->
                val current = if (index % 2 == 0) first else second
                val other = if (index % 2 == 0) second else first
                val previous = current.currentState.foregroundResumeMs
                scenario.onActivity { other.setForeground(false); current.setForeground(true) }
                await("resume $index") { current.currentState.launched && current.currentState.foregroundResumeMs != previous }
                timings += requireNotNull(current.currentState.foregroundResumeMs)
                assertEquals(firstId, first.currentState.displayId)
                assertEquals(secondId, second.currentState.displayId)
                assertEquals(initialFirst, first.currentState.sessionReadyMs)
                assertEquals(initialSecond, second.currentState.sessionReadyMs)
                assertFalse(first.currentState.terminalFailure)
                assertFalse(second.currentState.terminalFailure)
                SystemClock.sleep(140)
            }
            // Interrupt in-flight capture/reconnect work without giving each edge time to settle.
            repeat(12) { index ->
                scenario.onActivity { first.setForeground(index % 2 == 0); second.setForeground(index % 2 != 0) }
                SystemClock.sleep(35)
            }
            val previous = first.currentState.foregroundResumeMs
            scenario.onActivity { second.setForeground(false); first.setForeground(true) }
            await("rapid focus final frame") { first.currentState.launched && first.currentState.foregroundResumeMs != previous }
            assertEquals(firstId, first.currentState.displayId)
            assertEquals(secondId, second.currentState.displayId)
            assertFalse(first.currentState.terminalFailure)
            assertFalse(second.currentState.terminalFailure)
            scenario.onActivity { (first.getChildAt(0) as SurfaceView).visibility = View.GONE }
            await("hidden Surface loss") { !(first.getChildAt(0) as SurfaceView).holder.surface.isValid }
            scenario.onActivity { first.setForeground(false) }
            SystemClock.sleep(120)
            val beforeSurfaceResume = first.currentState.foregroundResumeMs
            scenario.onActivity { (first.getChildAt(0) as SurfaceView).visibility = View.VISIBLE; first.setForeground(true) }
            await("Surface recreation") { first.currentState.launched && first.currentState.foregroundResumeMs != beforeSurfaceResume }
            assertEquals(firstId, first.currentState.displayId)
            Log.i("AndroiddesktopLifecycleTest", "TWO_DISPLAY_OK displayA=$firstId displayB=$secondId initialA=$initialFirst initialB=$initialSecond visibleResumeMs=${timings.joinToString(",")} pssActiveKb=$activePss pssBackgroundKb=$backgroundPss pssFinalKb=${Debug.getPss()} rapidFocusEdges=12")
            scenario.onActivity { first.releaseSession(); second.releaseSession() }
        }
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
