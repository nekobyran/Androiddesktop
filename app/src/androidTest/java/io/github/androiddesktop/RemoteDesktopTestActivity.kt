package io.github.androiddesktop

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Obtains the current singleTask activity without startActivitySync. */
internal class RemoteDesktopTestActivity private constructor(
    private val launchId: String,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private var lastActivity: MainActivity? = null

    fun <T> onMain(action: () -> T): T {
        val task = FutureTask(Callable { action() })
        check(main.post(task))
        try {
            return task.get(10, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } catch (error: TimeoutException) {
            task.cancel(false)
            throw AssertionError("MainActivity did not answer the instrumentation thread", error)
        }
    }

    fun onActivity(action: (MainActivity) -> Unit) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val executed = onMain {
                val activity = resumedActivity() ?: return@onMain false
                lastActivity = activity
                action(activity)
                true
            }
            if (executed) return
            SystemClock.sleep(40L)
        }
        throw AssertionError("Timed out waiting for resumed MainActivity")
    }

    override fun close() {
        val activity = onMain {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val closing = resumedActivity() ?: lastActivity?.takeUnless { it.isDestroyed }
                ?: Stage.values().asSequence().filter { it != Stage.DESTROYED }
                    .flatMap { monitor.getActivitiesInStage(it).asSequence() }
                    .filterIsInstance<MainActivity>().firstOrNull(::matchesLaunch)
            closing?.also { if (!it.isFinishing) it.finishAndRemoveTask() }
        } ?: return
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain { activity.isDestroyed }) return
            SystemClock.sleep(40L)
        }
        throw AssertionError("Timed out waiting for MainActivity to close")
    }

    private fun resumedActivity(): MainActivity? =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MainActivity>()
            .lastOrNull { matchesLaunch(it) && !it.isFinishing && !it.isDestroyed && it.window.decorView.width > 0 }

    private fun matchesLaunch(activity: MainActivity): Boolean =
        activity === lastActivity || activity.intent?.getStringExtra(LAUNCH_ID) == launchId

    companion object {
        private const val LAUNCH_ID = "io.github.androiddesktop.test.MAIN_LAUNCH_ID"
        fun awaitCore(client: PrivilegedCoreClient, timeoutMs: Long = 30_000L): PrivilegedCoreClient.Result {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            var result = client.ping(350)
            while (!result.success && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(200L)
                result = client.ping(350)
            }
            return result
        }

        fun launch(): RemoteDesktopTestActivity {
            check(Looper.myLooper() != Looper.getMainLooper()) { "Launch from the instrumentation thread" }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            val launchId = UUID.randomUUID().toString()
            // A singleTask window may resume without completing startActivitySync.
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .setClassName(context, MainActivity::class.java.name)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .putExtra(LAUNCH_ID, launchId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            val host = RemoteDesktopTestActivity(launchId)
            try {
                host.onActivity {}
                return host
            } catch (failure: Throwable) {
                runCatching { host.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
    }
}
