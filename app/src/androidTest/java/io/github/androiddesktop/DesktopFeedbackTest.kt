package io.github.androiddesktop

import android.app.Activity
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.snackbar.Snackbar
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies desktop feedback shows a single, window-local Snackbar without queueing or focus theft. */
@RunWith(AndroidJUnit4::class)
class DesktopFeedbackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private data class SnackbarSample(
        val textCount: Int,
        val message: String,
        val layoutCount: Int,
        val layoutWidth: Int,
        val textWidth: Int,
        val layoutFocused: Boolean,
    )

    /** Reads snackbar children from the activity's current decor. Must run on the main thread. */
    private fun sample(activity: Activity): SnackbarSample {
        val texts = ArrayList<TextView>()
        val layouts = ArrayList<Snackbar.SnackbarLayout>()
        fun walk(view: View) {
            if (view is TextView && view.id == com.google.android.material.R.id.snackbar_text) texts.add(view)
            if (view is Snackbar.SnackbarLayout) layouts.add(view)
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(activity.window.decorView)
        val layout = layouts.firstOrNull()
        val text = texts.firstOrNull()
        return SnackbarSample(
            textCount = texts.size,
            message = text?.text?.toString().orEmpty(),
            layoutCount = layouts.size,
            layoutWidth = layout?.width ?: 0,
            textWidth = text?.width ?: 0,
            layoutFocused = layout?.hasFocus() ?: false,
        )
    }

    /**
     * Polls from the instrumentation thread; each probe hops to the main thread, and the wait itself
     * happens off the main thread so the async Snackbar mount is never blocked. Call only off main.
     */
    private fun awaitSnackbar(activity: Activity, expected: Int = 1): SnackbarSample {
        val latest = AtomicReference<SnackbarSample?>(null)
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { latest.set(sample(activity)) }
            val current = latest.get()
            if (current != null && current.textCount >= expected && current.layoutWidth > 0) return current
            SystemClock.sleep(25)
        }
        return latest.get() ?: SnackbarSample(0, "", 0, 0, 0, false)
    }

    @Test
    fun rapidFeedbackInOneMainTurnMountsOnlyLatestMessage() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var anchor: FrameLayout
            scenario.onActivity { host ->
                activity = host
                anchor = FrameLayout(host)
                host.setContentView(anchor)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                // Twenty feedback calls in one main turn must not queue twenty bars.
                for (index in 0 until 20) DesktopFeedback.show(anchor, "turn-message-$index")
            }
            val mounted = awaitSnackbar(activity)
            assertEquals("A single feedback bar must be mounted", 1, mounted.textCount)
            assertEquals("turn-message-19", mounted.message)
        }
    }

    @Test
    fun repeatFeedbackAcrossTurnsKeepsSingleBarWithLatestText() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var anchor: FrameLayout
            scenario.onActivity { host ->
                activity = host
                anchor = FrameLayout(host)
                host.setContentView(anchor)
                DesktopFeedback.show(anchor, "first")
            }
            val first = awaitSnackbar(activity)
            assertEquals("first", first.message)
            scenario.onActivity { DesktopFeedback.show(anchor, "second", longDuration = true) }
            val second = awaitSnackbar(activity)
            assertEquals("Repeated feedback must reuse the live bar", 1, second.textCount)
            assertEquals("second", second.message)
        }
    }

    @Test
    fun feedbackKeepsFocusAndStaysWithinTheWindow() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var input: EditText
            scenario.onActivity { host ->
                activity = host
                val anchor = FrameLayout(host)
                input = EditText(host)
                anchor.addView(input, FrameLayout.LayoutParams(320, 80))
                host.setContentView(anchor)
                input.requestFocus()
            }
            instrumentation.waitForIdleSync()
            // A long message must wrap inside the bar instead of running past the window edge.
            scenario.onActivity { DesktopFeedback.show(input, "long feedback ".repeat(60), longDuration = true) }
            val mounted = awaitSnackbar(activity)
            assertEquals(1, mounted.textCount)
            assertTrue("Feedback must not take input focus", !mounted.layoutFocused)
            scenario.onActivity {
                assertTrue("Snackbar must stay inside the window", mounted.layoutWidth <= activity.window.decorView.width)
                assertTrue("Long text must wrap, not overflow the bar", mounted.textWidth <= mounted.layoutWidth)
                assertSame("Input focus must stay on the field", input, activity.currentFocus)
            }
        }
    }

    @Test
    fun feedbackAfterHostRecreationStartsAFreshBarInTheNewWindow() {
        val firstScenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var firstActivity: MainActivity
        lateinit var firstAnchor: FrameLayout
        firstScenario.onActivity { host ->
            firstActivity = host
            firstAnchor = FrameLayout(host)
            host.setContentView(firstAnchor)
            DesktopFeedback.show(firstAnchor, "old-host")
        }
        val first = awaitSnackbar(firstActivity)
        assertEquals("old-host", first.message)
        firstScenario.close()

        ActivityScenario.launch(MainActivity::class.java).use { secondScenario ->
            lateinit var secondActivity: MainActivity
            lateinit var secondAnchor: FrameLayout
            secondScenario.onActivity { host ->
                secondActivity = host
                secondAnchor = FrameLayout(host)
                host.setContentView(secondAnchor)
            }
            instrumentation.waitForIdleSync()
            secondScenario.onActivity { DesktopFeedback.show(secondAnchor, "new-host") }
            val second = awaitSnackbar(secondActivity)
            assertEquals("A recreated host must show its own latest message", "new-host", second.message)
            assertEquals("A destroyed host must not leave a queued bar behind", 1, second.textCount)
        }
    }

    @Test
    fun feedbackForADetachedAnchorIsDroppedWithoutCrashing() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var anchor: FrameLayout
            scenario.onActivity { host ->
                activity = host
                anchor = FrameLayout(host)
                host.setContentView(anchor)
            }
            instrumentation.waitForIdleSync()
            // A window closing between an async callback and its feedback leaves a detached anchor
            // with no host window; the late completion must be dropped instead of throwing.
            scenario.onActivity { (anchor.parent as ViewGroup).removeView(anchor) }
            instrumentation.waitForIdleSync()
            scenario.onActivity { DesktopFeedback.show(anchor, "late-completion") }
            SystemClock.sleep(300)
            val sample = awaitSnackbarOrEmpty(activity)
            assertEquals("A detached anchor must not mount a feedback bar", 0, sample.layoutCount)
        }
    }

    private fun awaitSnackbarOrEmpty(activity: Activity): SnackbarSample {
        val latest = AtomicReference<SnackbarSample?>(null)
        val deadline = SystemClock.uptimeMillis() + 600
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync { latest.set(sample(activity)) }
            val current = latest.get()
            if (current != null && current.layoutWidth > 0) return current
            SystemClock.sleep(25)
        }
        return latest.get() ?: SnackbarSample(0, "", 0, 0, 0, false)
    }
}
