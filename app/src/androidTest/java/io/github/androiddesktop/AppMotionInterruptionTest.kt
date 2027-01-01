package io.github.androiddesktop

import android.view.View
import android.widget.FrameLayout
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppMotionInterruptionTest {
    @Test fun reopeningLaunchpadCancelsItsDismissAndPreservesCurrentFrame() =
        verifyReopening(
            { view, hidden -> AppMotion.hideLaunchpad(view, true, {}, hidden) },
            { view -> AppMotion.showLaunchpad(view, true) },
        )

    @Test fun reopeningModalCancelsItsDismissAndPreservesCurrentFrame() =
        verifyReopening(AppMotion::hideModal, AppMotion::showModal)

    @Test fun showingDuringDismissKeepsCurrentStateAndCancelsStaleHideCallback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var popup: View
            var hidden = 0
            scenario.onActivity { activity ->
                popup = View(activity)
                activity.setContentView(FrameLayout(activity).apply { addView(popup, FrameLayout.LayoutParams(200, 200)) })
                AppMotion.hidePopover(popup) { hidden++ }
            }
            SystemClock.sleep(30)
            scenario.onActivity {
                val current = popup.alpha
                AppMotion.showPopover(popup)
                if (!AppMotion.reducedMotion(popup.context)) {
                    assertEquals(0, hidden)
                    assertEquals(current, popup.alpha, 0.02f)
                }
            }
            val end = SystemClock.uptimeMillis() + 3000
            var finished = false
            while (!finished && SystemClock.uptimeMillis() < end) {
                scenario.onActivity { finished = popup.visibility == View.VISIBLE && popup.alpha == 1f }
                if (!finished) SystemClock.sleep(20)
            }
            assertTrue("Popover did not finish its reversed transition", finished)
            scenario.onActivity {
                assertEquals(View.VISIBLE, popup.visibility)
                assertEquals(1f, popup.alpha, 0.001f)
            }
        }
    }

    private fun verifyReopening(hide: (View, () -> Unit) -> Unit, show: (View) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var surface: View
            var hidden = 0
            var reduced = false
            scenario.onActivity { activity ->
                surface = View(activity)
                activity.setContentView(FrameLayout(activity).apply {
                    addView(surface, FrameLayout.LayoutParams(240, 180))
                })
                reduced = AppMotion.reducedMotion(activity)
                hide(surface) { hidden++ }
                if (reduced) {
                    assertEquals(1, hidden)
                    assertEquals(View.GONE, surface.visibility)
                    show(surface)
                }
            }
            if (!reduced) {
                var interrupted = false
                val deadline = SystemClock.uptimeMillis() + 3000
                while (!interrupted && SystemClock.uptimeMillis() < deadline) {
                    scenario.onActivity {
                        if (surface.alpha in 0.05f..0.95f) {
                            val alpha = surface.alpha
                            val scale = surface.scaleX
                            show(surface)
                            assertEquals("Cancelled dismiss invoked its stale callback", 0, hidden)
                            assertEquals("Reopening reset opacity", alpha, surface.alpha, 0.001f)
                            assertEquals("Reopening reset scale", scale, surface.scaleX, 0.001f)
                            interrupted = true
                        }
                    }
                    if (!interrupted) SystemClock.sleep(5)
                }
                assertTrue("No intermediate dismiss frame was observed", interrupted)
            }
            var settled = false
            val deadline = SystemClock.uptimeMillis() + 3000
            while (!settled && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity {
                    settled = surface.visibility == View.VISIBLE && surface.alpha == 1f && surface.scaleX == 1f
                }
                if (!settled) SystemClock.sleep(10)
            }
            assertTrue("Reopened surface did not settle visibly", settled)
            scenario.onActivity { assertEquals(if (reduced) 1 else 0, hidden) }
        }
    }
}
