package io.github.androiddesktop

import android.accessibilityservice.AccessibilityService
import android.app.Instrumentation
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock

import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class EmbeddedWindowE2eTest {
    private val instrumentation: Instrumentation
                get() = InstrumentationRegistry.getInstrumentation()

    private fun emitEvidence(line: String) {
        Log.i("AndroiddesktopE2E", line)
        instrumentation.sendStatus(2, Bundle().apply { putString("evidence", line) })
    }

    @Test
    fun settingsPanelOpensAndRefreshesWithoutCrash() {
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        try {
            scenario.onActivity { activity ->
                activityRef = activity
                val settingsApp = activity.javaClass.declaredMethods.first {
                    it.name == "settingsApp" && it.parameterTypes.isEmpty()
                }.apply { isAccessible = true }.invoke(activity) as DesktopApp
                activity.javaClass.declaredMethods.first {
                    it.name == "openAppFromChrome" &&
                        it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == DesktopApp::class.java &&
                        it.parameterTypes[1] == View::class.java
                }.apply { isAccessible = true }.invoke(activity, settingsApp, null)
            }

            val activity = requireNotNull(activityRef)
            val deadline = SystemClock.uptimeMillis() + 5_000L
            var panelCount = 0
            while (SystemClock.uptimeMillis() < deadline) {
                panelCount = onMain {
                    readField<MutableMap<Int, DesktopSettingsPanel>>(activity, "settingsPanels").size
                }
                if (panelCount > 0) break
                Thread.sleep(50)
            }
            assertTrue("Settings panel was not created", panelCount > 0)

            val windowCount = onMain {
                val panels = readField<MutableMap<Int, DesktopSettingsPanel>>(activity, "settingsPanels")
                panels.values.last().refreshFromStore()
                readField<MutableMap<Int, View>>(activity, "columnViews").size
            }
            assertFalse("Settings launch must not finish host activity", activity.isFinishing)
            assertFalse("Settings launch must not destroy host activity", activity.isDestroyed)
            assertTrue("Settings launch must keep at least one desktop window", windowCount > 0)
            emitEvidence(
                "SETTINGS_PANEL panels=$panelCount windows=$windowCount hostAlive=true refresh=OK",
            )
        } finally {
            scenario.close()
        }
    }

    @Test
    fun systemLauncherLabelSurvivesActivityRecreation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        fun resolvedLabels(): Pair<String, String> {
            val appInfo = pm.getApplicationInfo(context.packageName, 0)
            val appLabel = pm.getApplicationLabel(appInfo).toString()
            val launcherIntent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setPackage(context.packageName)
            val resolveInfo = pm.queryIntentActivities(launcherIntent, 0).firstOrNull()
                ?: error("Launcher activity for " + context.packageName + " not found")
            return appLabel to resolveInfo.loadLabel(pm).toString()
        }
        val before = resolvedLabels()
        assertEquals("Androiddesktop", before.first)
        assertEquals("Androiddesktop", before.second)
        val scenario = launchMainActivityForLockedDeviceTest()
        try {
            scenario.recreate()
            Thread.sleep(250)
            val after = resolvedLabels()
            assertEquals(before, after)
            emitEvidence("SYSTEM_LABEL app=" + after.first + " launcher=" + after.second + " recreated=true")
        } finally {
            scenario.close()
        }
    }

    @Test
    fun dockAppIconsAppearWithAnimationAndRemainVisible() {
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        var windowId = -1
        try {
            scenario.onActivity { activityRef = it }
            val activity = requireNotNull(activityRef)
            awaitHostSurfaceReady(activity)
            windowId = addExternalWindow(activity, preferredExternalFixture(activity))
            val initial = onMain {
                val row = readField<ViewGroup>(activity, "dockAppsRow")
                assertTrue("Running Dock row must contain the launched app", row.childCount > 0)
                val item = row.getChildAt(row.childCount - 1)
                var iconCount = 0
                fun collect(view: View) {
                    if (view is ImageView && view.drawable != null) iconCount++
                    if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(item)
                floatArrayOf(item.alpha, item.scaleX, item.scaleY, iconCount.toFloat())
            }
            assertTrue("Dock app item must expose a real icon drawable", initial[3] >= 1f)
            assertTrue("Dock app item must begin with an appearance transition", initial[0] < 0.999f || initial[1] < 0.999f || initial[2] < 0.999f)
            val session = awaitSession(activity, windowId)
            approveAdbDebuggingDialogIfPresent()
            awaitLaunched(session, "dock-icon-animation")
            Thread.sleep(260)
            val final = onMain {
                val row = readField<ViewGroup>(activity, "dockAppsRow")
                val item = row.getChildAt(row.childCount - 1)
                var iconCount = 0
                fun collect(view: View) {
                    if (view is ImageView && view.drawable != null) iconCount++
                    if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(item)
                floatArrayOf(item.alpha, item.scaleX, item.scaleY, iconCount.toFloat())
            }
            assertTrue("Dock app icon must remain visible after appearance animation", final[3] >= 1f)
            assertTrue("Dock app item alpha must settle to 1", final[0] >= 0.99f)
            assertTrue("Dock app item scaleX must settle to 1", kotlin.math.abs(final[1] - 1f) < 0.02f)
            assertTrue("Dock app item scaleY must settle to 1", kotlin.math.abs(final[2] - 1f) < 0.02f)
            emitEvidence("DOCK_ICON initialAlpha=" + initial[0] + " initialScale=" + initial[1] + "x" + initial[2] + " finalAlpha=" + final[0] + " finalScale=" + final[1] + "x" + final[2] + " drawableCount=" + final[3].toInt())
        } finally {
            if (activityRef != null && windowId > 0) runCatching { removeWindow(requireNotNull(activityRef), windowId) }
            scenario.close()
        }
    }

    @Test
    fun embeddedStartupPlaceholderTransitionsThroughResizeToRealFrame() {
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        var windowId = -1
        try {
            scenario.onActivity { activityRef = it }
            val activity = requireNotNull(activityRef)
            awaitHostSurfaceReady(activity)
            windowId = addExternalWindow(activity, preferredExternalFixture(activity))
            val session = awaitSession(activity, windowId)
            val initial = onMain {
                val placeholder = readField<View>(session, "launchPlaceholder")
                val icon = readField<ImageView>(session, "launchIconView")
                floatArrayOf(if (placeholder.visibility == View.VISIBLE) 1f else 0f, placeholder.alpha, if (icon.drawable != null) 1f else 0f)
            }
            assertEquals(1f, initial[0])
            assertTrue("Startup placeholder must begin fully visible", initial[1] >= 0.99f)
            assertEquals("Startup placeholder must contain the target app icon", 1f, initial[2])
            approveAdbDebuggingDialogIfPresent()
            awaitLaunched(session, "startup-placeholder-initial")
            Thread.sleep(240)
            val hiddenAfterFirstFrame = onMain { readField<View>(session, "launchPlaceholder").visibility != View.VISIBLE }
            assertTrue("Startup placeholder must hide only after a valid first frame", hiddenAfterFirstFrame)
            val oldInfo = requireNotNull(sessionInfo(session))
            val frame = windowFrame(activity, windowId)
            val targetWidth = (frame.width * 0.84f).roundToInt().coerceAtLeast(320)
            val parentHeight = (frame.parent as View).height.coerceAtLeast(frame.height)
            val targetHeight = (frame.height * 1.08f).roundToInt().coerceAtMost(parentHeight)
            applyBounds(frame, targetWidth, targetHeight)
            val transitionDeadline = SystemClock.uptimeMillis() + 6_000L
            var sawResizePlaceholder = false
            var newInfo: PrivilegedCoreClient.TrustedDisplayInfo? = null
            while (SystemClock.uptimeMillis() < transitionDeadline) {
                newInfo = sessionInfo(session)
                val placeholderVisible = onMain { readField<View>(session, "launchPlaceholder").visibility == View.VISIBLE }
                if (newInfo != null && newInfo.displayId != oldInfo.displayId && placeholderVisible && !session.currentState.launched) sawResizePlaceholder = true
                if (newInfo != null && newInfo.displayId != oldInfo.displayId && session.currentState.launched) break
                Thread.sleep(25)
            }
            assertNotNull("Resize must migrate to a new display", newInfo)
            assertNotEquals("Resize must change display id", oldInfo.displayId, requireNotNull(newInfo).displayId)
            assertTrue("Resize must reuse the startup placeholder until the new surface has a valid frame", sawResizePlaceholder)
            awaitLaunched(session, "startup-placeholder-resize")
            Thread.sleep(240)
            val hiddenAfterResize = onMain { readField<View>(session, "launchPlaceholder").visibility != View.VISIBLE }
            assertTrue("Startup placeholder must hide after the resized surface renders", hiddenAfterResize)
            emitEvidence("STARTUP_PLACEHOLDER initialVisible=true icon=true firstFrameHidden=" + hiddenAfterFirstFrame + " resizeVisible=" + sawResizePlaceholder + " resizeHidden=" + hiddenAfterResize + " oldDisplay=" + oldInfo.displayId + " newDisplay=" + requireNotNull(newInfo).displayId)
        } finally {
            if (activityRef != null && windowId > 0) runCatching { removeWindow(requireNotNull(activityRef), windowId) }
            scenario.close()
        }
    }

    @Test
    fun anchoredWindowOpenAnimationCompletesAndRestoresFrame() {
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        var anchorRef: View? = null
        var windowId = -1
        try {
            scenario.onActivity { activity ->
                activityRef = activity
                assertFalse("Device animator scale must be enabled for launch-animation regression", AppMotion.reducedMotion(activity))
                val root = readField<ViewGroup>(activity, "rootLayer")
                val size = (48f * activity.resources.displayMetrics.density).toInt()
                val anchorView = View(activity).apply { contentDescription = "e2e-launch-anchor" }
                root.addView(
                    anchorView,
                    android.widget.FrameLayout.LayoutParams(size, size, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = (24f * activity.resources.displayMetrics.density).toInt()
                    },
                )
                anchorRef = anchorView
            }

            val activity = requireNotNull(activityRef)
            awaitHostSurfaceReady(activity)
            val anchorView = requireNotNull(anchorRef)
            val layoutDeadline = SystemClock.uptimeMillis() + 2_000L
            while (SystemClock.uptimeMillis() < layoutDeadline && onMain { anchorView.width == 0 || anchorView.height == 0 }) {
                Thread.sleep(20)
            }
            assertTrue("Launch anchor must be laid out", onMain { anchorView.width > 0 && anchorView.height > 0 })

            val before = onMain { readField<Int>(activity, "windowSeq") }
            onMain {
                val settingsApp = activity.javaClass.declaredMethods.first {
                    it.name == "settingsApp" && it.parameterTypes.isEmpty()
                }.apply { isAccessible = true }.invoke(activity) as DesktopApp
                activity.javaClass.declaredMethods.first {
                    it.name == "openAppFromChrome" &&
                        it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == DesktopApp::class.java &&
                        it.parameterTypes[1] == View::class.java
                }.apply { isAccessible = true }.invoke(activity, settingsApp, anchorView)
            }
            windowId = onMain { readField<Int>(activity, "windowSeq") - 1 }
            assertTrue("Anchored launch must allocate a new window", windowId >= before)
            val frame = windowFrame(activity, windowId)
            val initialAlpha = onMain { frame.alpha }
            assertTrue("Anchored launch must hide the real frame while genie snapshot starts: alpha=$initialAlpha", initialAlpha <= 0.05f)
            Thread.sleep(120)
            val midAlpha = onMain { frame.alpha }
            assertTrue("Anchored launch animation must remain active before its 450ms completion: alpha=$midAlpha", midAlpha <= 0.05f)
            Thread.sleep(650)
            val finalState = onMain {
                floatArrayOf(frame.alpha, frame.scaleX, frame.scaleY, if (frame.visibility == View.VISIBLE) 1f else 0f)
            }
            assertTrue("Anchored launch must restore alpha after animation: ${finalState[0]}", finalState[0] >= 0.99f)
            assertTrue("Anchored launch must restore scaleX: ${finalState[1]}", kotlin.math.abs(finalState[1] - 1f) <= 0.01f)
            assertTrue("Anchored launch must restore scaleY: ${finalState[2]}", kotlin.math.abs(finalState[2] - 1f) <= 0.01f)
            assertEquals("Anchored launch must leave frame visible", 1f, finalState[3])
            assertFalse("Anchored launch must not finish host activity", activity.isFinishing)
            assertFalse("Anchored launch must not destroy host activity", activity.isDestroyed)
            emitEvidence(
                "LAUNCH_ANIMATION windowId=$windowId initialAlpha=$initialAlpha midAlpha=$midAlpha finalAlpha=${finalState[0]} scale=${finalState[1]}x${finalState[2]} hostAlive=true",
            )
        } finally {
            val activity = activityRef
            if (activity != null) {
                if (windowId >= 0) runCatching { removeWindow(activity, windowId) }
                val anchorView = anchorRef
                if (anchorView != null) onMain { (anchorView.parent as? ViewGroup)?.removeView(anchorView) }
            }
            scenario.close()
        }
    }

    @Test
    fun killedTargetDuringFirstFrameProbeRelaunchesOnce() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target = preferredExternalFixture(context)
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(
            original.copy(
                windowMode = DesktopWindowMode.Freeform,
                windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
                privilegeChannel = DesktopPrivilegeChannel.Auto,
                lockLandscape = false,
            ),
        )
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        var windowId = -1
        try {
            scenario.onActivity { activityRef = it }
            val host = requireNotNull(activityRef)
            awaitHostSurfaceReady(host)
            windowId = addExternalWindow(host, target)
            val session = awaitSession(host, windowId)
            val acceptedDeadline = SystemClock.uptimeMillis() + 5_000L
            var acceptedWithoutFrame = false
            while (SystemClock.uptimeMillis() < acceptedDeadline) {
                val state = session.currentState
                if (state.terminalFailure) fail("Injected recovery fixture failed before force-stop: ${state.message}")
                if (!state.launched && state.message.contains("等待可见首帧")) {
                    acceptedWithoutFrame = true
                    break
                }
                Thread.sleep(5)
            }
            assertTrue("Target launch must reach accepted/waiting-first-frame state before injection", acceptedWithoutFrame)
            instrumentation.uiAutomation.executeShellCommand("am force-stop $target").use { pfd ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
            }
            emitEvidence("FIRST_FRAME_RECOVERY_INJECT target=$target forceStop=true")
            val injectedInfo = requireNotNull(sessionInfo(session))
            val taskClient = PrivilegedCoreClient(context)
            val taskGoneDeadline = SystemClock.uptimeMillis() + 2_500L
            var taskGone = false
            while (SystemClock.uptimeMillis() < taskGoneDeadline) {
                val status = taskClient.taskStatus(injectedInfo.displayId, target)
                if (!status.success) {
                    taskGone = true
                    break
                }
                Thread.sleep(25)
            }
            assertTrue("Injected target task must disappear before recovery validation", taskGone)
            emitEvidence("FIRST_FRAME_RECOVERY_TASK_GONE displayId=${injectedInfo.displayId} taskGone=$taskGone")
            awaitLaunched(session, "injected-first-frame-relaunch")
            val relaunchEvents = readField<Int>(session, "firstFrameRelaunchEvents")
            assertEquals("First-frame recovery must relaunch exactly once after injected target death", 1, relaunchEvents)
            assertFalse("Host must remain alive after injected target death", host.isFinishing)
            assertCoreProtocol2(context)
            emitEvidence(
                "FIRST_FRAME_RECOVERY_DONE displayId=${session.currentState.displayId} relaunchEvents=$relaunchEvents launched=${session.currentState.launched} hostAlive=true",
            )
        } finally {
            val host = activityRef
            if (host != null && windowId >= 0) runCatching { removeWindow(host, windowId) }
            scenario.close()
            store.save(original)
        }
    }

    @Test
    fun huaweiMultiWindowResizeRotateRecycleStress() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val testConfig = original.copy(
            windowMode = DesktopWindowMode.Freeform,
            windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
            privilegeChannel = DesktopPrivilegeChannel.Auto,
            lockLandscape = false,
            autoHideDock = false,
        )
        store.save(testConfig)

        val launchable = listOf(
            "com.microsoft.emmx",
            "com.huawei.calculator",
            "com.huawei.notepad",
            "com.android.settings",
            "com.android.gallery3d",
            "com.android.documentsui",
            "com.android.chromium",
            "com.huawei.filemanager",
            "com.huawei.browser",
        ).filter { context.packageManager.getLaunchIntentForPackage(it) != null }.distinct()
        assertTrue("Stress device needs at least two launchable test apps: $launchable", launchable.size >= 2)
        if (launchable.first() == "com.microsoft.emmx") {
            assertEquals("Edge launcher activity changed unexpectedly", "com.microsoft.ruby.Main", context.packageManager.getLaunchIntentForPackage("com.microsoft.emmx")?.component?.className)
        } else {
            emitEvidence("STRESS_FIXTURE_FALLBACK edgePresent=false primary=" + launchable[0] + " secondary=" + launchable[1])
        }
        emitEvidence("STRESS_CHAIN primary=${launchable.first()} secondary=${launchable[1]}")

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var activity: MainActivity? = null
        try {
                        scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)


            val firstId = addExternalWindow(host, launchable[0])

            val secondId = addExternalWindow(host, launchable[1])
            val firstSession = awaitSession(host, firstId)
            val secondSession = awaitSession(host, secondId)
            val adbAuthHandled = approveAdbDebuggingDialogIfPresent()
            assertFalse("Host activity finished during stress ADB authorization", host.isFinishing)
            assertFalse("Host activity destroyed during stress ADB authorization", host.isDestroyed)
            emitEvidence("STRESS_AUTH handled=$adbAuthHandled")
                        awaitLaunched(firstSession, "initial-${launchable[0]}")
            awaitLaunched(secondSession, "initial-${launchable[1]}")
            assertCoreProtocol2(context)

            val firstInitial = sessionInfo(firstSession)

            val secondInitial = sessionInfo(secondSession)
            assertNotNull(firstInitial)
            assertNotNull(secondInitial)
            assertNotEquals("Concurrent windows must have distinct embedded displays", firstInitial!!.displayId, secondInitial!!.displayId)
            emitEvidence("STRESS_INITIAL edgeDisplay=${firstInitial.displayId} edgeTrusted=${firstInitial.trusted} secondDisplay=${secondInitial.displayId} secondTrusted=${secondInitial.trusted}")

            val inputDown = PrivilegedCoreClient(context).touch(
                firstInitial.displayId,
                MotionEvent.ACTION_DOWN,
                firstInitial.width / 2,
                firstInitial.height / 2,
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
            )
            assertTrue("Embedded-display touch down failed: ${inputDown.response}", inputDown.success)
            val inputUpTime = SystemClock.uptimeMillis()
            val inputUp = PrivilegedCoreClient(context).touch(
                firstInitial.displayId,
                MotionEvent.ACTION_UP,
                firstInitial.width / 2,
                firstInitial.height / 2,
                inputUpTime,
                inputUpTime,
            )
            assertTrue("Embedded-display touch up failed: ${inputUp.response}", inputUp.success)

            val frame = windowFrame(host, firstId)
            val parentHeight = onMain { (frame.parent as android.view.View).height }
            val portraitTargetWidth = onMain { (frame.width * 0.78f).toInt().coerceAtLeast((280 * frame.resources.displayMetrics.density).toInt()) }
            val portraitTargetHeight = onMain {
                val top = frame.currentBounds().top
                (portraitTargetWidth * 1.45f).toInt().coerceAtMost((parentHeight - top - 4).coerceAtLeast(frame.height))
            }
                        applyBounds(frame, portraitTargetWidth, portraitTargetHeight)
            val portraitInfo = awaitDisplayChange(firstSession, firstInitial.displayId, "portrait-resize")
            assertTrue("Drag-resized display must become portrait, got ${portraitInfo.width}x${portraitInfo.height}", portraitInfo.height > portraitInfo.width)
            awaitLaunched(firstSession, "portrait-first-frame")
            assertTrue("Second window must stay launched while first resizes", secondSession.currentState.launched)

            val landscapeTargetWidth = onMain {
                val parentWidth = (frame.parent as android.view.View).width
                (parentWidth - 8).coerceAtLeast(portraitInfo.width)
            }
            val landscapeTargetHeight = onMain {
                (landscapeTargetWidth * 0.58f).toInt().coerceAtLeast((170 * frame.resources.displayMetrics.density).toInt())
            }
                        applyBounds(frame, landscapeTargetWidth, landscapeTargetHeight)
            val landscapeInfo = awaitDisplayChange(firstSession, portraitInfo.displayId, "landscape-resize")
            assertTrue("Drag-resized display must become landscape, got ${landscapeInfo.width}x${landscapeInfo.height}", landscapeInfo.width > landscapeInfo.height)
            awaitLaunched(firstSession, "landscape-first-frame")

            removeWindow(host, firstId)
            removeWindow(host, secondId)
            awaitSessionRemoved(host, firstId)
            awaitSessionRemoved(host, secondId)

                        val stressPackages = launchable.take(2)
            repeat(STRESS_LOOPS) { index ->
                val firstStressId = addExternalWindow(host, stressPackages[0])
                val secondStressId = addExternalWindow(host, stressPackages[1])
                val firstStressSession = awaitSession(host, firstStressId)
                val secondStressSession = awaitSession(host, secondStressId)
                awaitLaunched(firstStressSession, "stress-$index-first-open")
                awaitLaunched(secondStressSession, "stress-$index-second-open")
                val firstBefore = requireNotNull(sessionInfo(firstStressSession))
                val secondBefore = requireNotNull(sessionInfo(secondStressSession))
                assertNotEquals(
                    "Stress round $index must keep two distinct embedded displays",
                    firstBefore.displayId,
                    secondBefore.displayId,
                )
                emitEvidence("STRESS_ROUND index=$index edgeDisplay=${firstBefore.displayId} edgeTrusted=${firstBefore.trusted} secondDisplay=${secondBefore.displayId} secondTrusted=${secondBefore.trusted}")
                if (index % 4 == 0) {
                    val stressFrame = windowFrame(host, firstStressId)
                    val width = onMain { (stressFrame.width * 0.86f).toInt().coerceAtLeast((280 * stressFrame.resources.displayMetrics.density).toInt()) }
                    val height = onMain { (stressFrame.height * 1.12f).toInt().coerceAtMost((stressFrame.parent as android.view.View).height - stressFrame.currentBounds().top) }
                    applyBounds(stressFrame, width, height)
                    val after = awaitDisplayChange(firstStressSession, firstBefore.displayId, "stress-$index-resize")
                    awaitLaunched(firstStressSession, "stress-$index-resize-frame")
                    assertTrue("Resized stress display must be valid", after.width >= 320 && after.height >= 320)
                    assertTrue("Second stress window must remain launched while first resizes", secondStressSession.currentState.launched)
                }
                removeWindow(host, firstStressId)
                removeWindow(host, secondStressId)
                awaitSessionRemoved(host, firstStressId)
                awaitSessionRemoved(host, secondStressId)
                assertCoreProtocol2(context)
            }


            assertEquals("All embedded sessions must be reclaimed", 0, embeddedSessionCount(host))
            assertFalse("Host activity must remain alive", host.isFinishing)
        } finally {
            scenario.close()
            store.save(original)
        }
    }

        @Test
    fun huaweiZeroAuthorizationGrantResumesPendingWindow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(
            original.copy(
                windowMode = DesktopWindowMode.Freeform,
                windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
                                privilegeChannel = DesktopPrivilegeChannel.ShizukuSui,
                lockLandscape = false,
            ),
        )
        assertEquals(
            "Test must start from zero Shizuku authorization",
            android.content.pm.PackageManager.PERMISSION_DENIED,
            rikka.shizuku.Shizuku.checkSelfPermission(),
        )

        val launchPackage = listOf(
            "com.huawei.calculator",
            "com.huawei.notepad",
            "com.android.settings",
        ).firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
            ?: fail("Huawei device needs one launchable external app").let { error("unreachable") }

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var activity: MainActivity? = null
        try {
                                    scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
                        val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)
            val id = addExternalWindow(host, launchPackage)
            val session = awaitSession(host, id)
            awaitTerminalWithoutCore(session, "zero-auth-pending")

                        onMain {
                showWirelessGuideMethod(host).invoke(host, true, true)
            }
            assertTrue(
                "Shizuku permission request must be accepted by the running Shizuku service",
                ShizukuCoreBridge.get(context).requestPermission(),
            )
            approveShizukuPermissionDialog()
            awaitShizukuPermissionGranted()
            awaitLaunchedAfterPending(session, "post-auth-resume")
            assertCoreProtocol2(context)
            assertFalse("Host activity must remain alive after authorization resume", host.isFinishing)
            removeWindow(host, id)
            awaitSessionRemoved(host, id)
            scenario.recreate()
            scenario.onActivity { recreated ->
                allowTestHostOverKeyguard(recreated)
                assertFalse("MainActivity must survive recreation after Shizuku authorization", recreated.isFinishing)
            }
            assertCoreProtocol2(context)
        } finally {
            scenario.close()
            store.save(original)
        }
        }

        @Test
    fun huaweiPendingWindowResumesAfterExternalCoreAuthorizationAndPortRecovery() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val originalConfig = store.load()
        CoreAuthTokenStore(context).ensureToken()
        val shizukuStatus = ShizukuCoreBridge.get(context).status()
        assertFalse(
            "Fixture requires Shizuku to be unavailable or unauthorized: $shizukuStatus",
            shizukuStatus.permissionGranted,
        )
        emitEvidence("PENDING_RECOVERY_FIXTURE shizukuBinderAlive=${shizukuStatus.binderAlive} permissionGranted=${shizukuStatus.permissionGranted}")

        store.save(
            originalConfig.copy(
                windowMode = DesktopWindowMode.Freeform,
                windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
                privilegeChannel = DesktopPrivilegeChannel.ShizukuSui,
                lockLandscape = false,
            ),
        )

        val launchPackage = listOf(
            "com.huawei.calculator",
            "com.huawei.notepad",
            "com.android.settings",
        ).firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
            ?: fail("Huawei device needs one launchable external app").let { error("unreachable") }

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var activity: MainActivity? = null
        try {
            scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)
            val id = addExternalWindow(host, launchPackage)
            val session = awaitSession(host, id)
            val settleDeadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
            var settledState = session.currentState
            while (!settledState.launched && !settledState.terminalFailure && SystemClock.uptimeMillis() < settleDeadline) {
                Thread.sleep(80)
                settledState = session.currentState
            }
            emitEvidence("PENDING_RECOVERY_INITIAL launched=${settledState.launched} terminalFailure=${settledState.terminalFailure} coreConnected=${settledState.coreConnected} state=${settledState.message}")
            if (settledState.launched) {
                assertTrue("Zero-Shizuku launch must use an available privileged core: ${settledState.message}", settledState.coreConnected)
                emitEvidence("PENDING_RECOVERY_DIRECT coreReady=true")
                assertCoreProtocol2(context)
            } else {
                awaitTerminalWithoutCore(session, "fixture-zero-auth-pending")
                emitEvidence("PENDING_RECOVERY_PENDING terminal=true")
                onMain { showWirelessGuideMethod(host).invoke(host, true, true) }
                awaitCorePing(context, expectedReady = true, stage = "external-core-recovery", timeoutMs = 30_000L)
                emitEvidence("PENDING_RECOVERY_CORE coreReady=true")
                awaitLaunchedAfterPending(session, "fixture-post-auth-resume")
                emitEvidence("PENDING_RECOVERY_RESUMED launched=true state=${session.currentState.message}")
                assertCoreProtocol2(context)
            }
            assertFalse("Host activity must remain alive after zero-authorization launch/recovery", host.isFinishing)
            removeWindow(host, id)
            awaitSessionRemoved(host, id)
            emitEvidence("PENDING_RECOVERY_DONE sessions=${embeddedSessionCount(host)} hostAlive=${!host.isFinishing}")
        } finally {
            scenario.close()
            store.save(originalConfig)
        }
    }

    @Test
    fun launcherPagingSettlesWithoutJank() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(launcherLayoutMode = DesktopLauncherLayoutMode.PagedGrid))
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        try {
            scenario.onActivity { activityRef = it }
            val host = requireNotNull(activityRef)
            awaitHostSurfaceReady(host)
            onMain {
                host.javaClass.declaredMethods.first { it.name == "toggleLauncher" && it.parameterTypes.size == 1 }
                    .apply { isAccessible = true }.invoke(host, true)
            }
            Thread.sleep(350)
            val pager = onMain { readField<androidx.viewpager2.widget.ViewPager2>(host, "launcherPager") }
            val pageCount = onMain { pager.adapter?.itemCount ?: 0 }
            assertTrue("Launchpad paging regression requires at least two pages: $pageCount", pageCount >= 2)
            fun settle(target: Int): Long {
                val started = SystemClock.uptimeMillis()
                onMain { pager.setCurrentItem(target, true) }
                val deadline = started + 1_500L
                while (SystemClock.uptimeMillis() < deadline) {
                    val done = onMain { pager.currentItem == target && pager.scrollState == androidx.viewpager2.widget.ViewPager2.SCROLL_STATE_IDLE }
                    if (done) return SystemClock.uptimeMillis() - started
                    Thread.sleep(10)
                }
                fail("Launchpad pager did not settle on page $target within 1500ms")
                return Long.MAX_VALUE
            }
            val forwardMs = settle(1)
            val backwardMs = settle(0)
            val indicator = onMain { readField<android.widget.TextView>(host, "launcherPageIndicator").text.toString() }
            assertTrue("Launchpad page forward transition must settle under 1500ms: $forwardMs", forwardMs < 1_500L)
            assertTrue("Launchpad page backward transition must settle under 1500ms: $backwardMs", backwardMs < 1_500L)
            assertEquals("Pager must return to page zero", 0, onMain { pager.currentItem })
            emitEvidence("LAUNCHER_PAGING pages=$pageCount forwardMs=$forwardMs backwardMs=$backwardMs indicator=$indicator")
        } finally {
            scenario.close()
            store.save(original)
        }
    }

    @Test
    fun darkMaterialTopBarUsesDarkSurfaceTokens() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(themeMode = DesktopThemeMode.Dark, finderEnabled = true, finderSurfaceStyle = DesktopSurfaceStyle.Solid))
        val scenario = launchMainActivityForLockedDeviceTest()
        var activityRef: MainActivity? = null
        try {
            scenario.onActivity { activityRef = it }
            val host = requireNotNull(activityRef)
            awaitHostSurfaceReady(host)
            Thread.sleep(250)
            val stats = onMain {
                val bar = readField<View?>(host, "finderBar") ?: error("finderBar not initialized")
                val rounded = mutableListOf<View>()
                fun collect(view: View) {
                    if (view.clipToOutline && view.width > 0 && view.height > 0) rounded += view
                    if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(bar)
                val nightMask = host.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                val lumaMilli = (androidx.core.graphics.ColorUtils.calculateLuminance(Material3Tokens.SurfaceContainerHigh) * 1000.0).toInt()
                val contrastMilli = (androidx.core.graphics.ColorUtils.calculateContrast(Material3Tokens.OnSurface, Material3Tokens.SurfaceContainerHigh) * 1000.0).toInt()
                intArrayOf(nightMask, lumaMilli, contrastMilli, rounded.size, rounded.count { it.elevation > 0f })
            }
            assertEquals("Dark theme must resolve night mode", android.content.res.Configuration.UI_MODE_NIGHT_YES, stats[0])
            assertTrue("Dark Material surface must remain dark: lumaMilli=\${stats[1]}", stats[1] < 500)
            assertTrue("Dark Material OnSurface contrast must remain readable: contrastMilli=\${stats[2]}", stats[2] >= 4500)
            assertTrue("Dark top bar must expose raised Material capsules", stats[3] >= 3 && stats[4] == stats[3])
                        emitEvidence("DARK_MATERIAL_TOPBAR night=true lumaMilli=${stats[1]} contrastMilli=${stats[2]} raised=${stats[4]}/${stats[3]}")
            captureUiEvidence(context, "dark-material-topbar-current.png")
        } finally {
            scenario.close()
            store.save(original)
        }
    }

    @Test
    fun systemChromeVisualEvidence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scenario = launchMainActivityForLockedDeviceTest()
        var activity: MainActivity? = null
        try {
            scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)
            Thread.sleep(500)
            val topbarStats = onMain {
                val bar = readField<View?>(host, "finderBar") ?: error("finderBar not initialized")
                val rounded = mutableListOf<View>()
                fun collect(view: View) {
                    if (view.clipToOutline && view.width > 0 && view.height > 0) rounded += view
                    if (view is ViewGroup) {
                        for (index in 0 until view.childCount) collect(view.getChildAt(index))
                    }
                }
                collect(bar)
                var fullBounds = 0
                var minRadiusMilli = Int.MAX_VALUE
                rounded.forEach { view ->
                    val outline = android.graphics.Outline()
                    view.outlineProvider?.getOutline(view, outline)
                    val rect = Rect()
                    if (outline.getRect(rect) && rect.left == 0 && rect.top == 0 && rect.right == view.width && rect.bottom == view.height) fullBounds++
                    minRadiusMilli = minOf(minRadiusMilli, (outline.radius * 1000f).toInt())
                }
                intArrayOf(
                    bar.height,
                    (56f * bar.resources.displayMetrics.density).toInt(),
                    rounded.size,
                    fullBounds,
                    if (minRadiusMilli == Int.MAX_VALUE) 0 else minRadiusMilli,
                )
            }
            assertTrue("Top bar must keep the 56dp minimum height: ${topbarStats[0]} < ${topbarStats[1]}", topbarStats[0] >= topbarStats[1])
            assertTrue("Top bar must expose rounded material regions", topbarStats[2] >= 3)
            assertEquals("Every clipped top-bar region must outline its full bounds", topbarStats[2], topbarStats[3])
            assertTrue("Top-bar regions must keep a positive corner radius", topbarStats[4] > 0)
            emitEvidence("TOPBAR_VISUAL heightPx=${topbarStats[0]} minHeightPx=${topbarStats[1]} roundedRegions=${topbarStats[2]} fullBounds=${topbarStats[3]} minRadiusMilli=${topbarStats[4]}")

            val controlIconIds = intArrayOf(
                R.drawable.ic_dark_mode_24,
                R.drawable.ic_notifications_24,
                R.drawable.ic_material_apps_24,
                R.drawable.ic_desktop_24,
                R.drawable.ic_search_24,
                R.drawable.ic_language_24,
                R.drawable.ic_settings_24,
                R.drawable.ic_terminal_24,
            )
            val controlIconStates = controlIconIds.map { id -> context.getDrawable(id)?.constantState }
            assertTrue("Every control-center icon resource must resolve", controlIconStates.none { it == null })
            assertEquals("Control-center secondary items must use eight distinct icon resources", controlIconIds.size, controlIconStates.distinct().size)
            emitEvidence("CONTROL_ICONS distinct=${controlIconStates.distinct().size}/${controlIconIds.size}")
            captureUiEvidence(context, "topbar-current-final.png")

            clickHostViewByDescription(host, "控制中心")
            listOf("浅色/深色", "通知", "启动台", "显示桌面", "搜索", "网络", "设置", "工具").forEach {
                assertActiveSystemPanelText(host, it)
                awaitAccessibilityText(it)
            }
            captureUiEvidence(context, "control-center-current-final.png")
            dismissActiveSystemPanel(host)

            onMain {
                host.javaClass.declaredMethods.first {
                    it.name == "toggleLauncher" && it.parameterTypes.size == 1
                }.apply { isAccessible = true }.invoke(host, true)
            }
            awaitLauncherVisible(host)
            val launcherStats = onMain {
                val panel = readField<View>(host, "launcherPanel")
                val root = readField<ViewGroup>(host, "rootLayer")
                val appIcons = mutableListOf<ImageView>()
                fun collect(view: View) {
                    if (view.javaClass == ImageView::class.java && view is ImageView && view.drawable != null) appIcons += view
                    if (view is ViewGroup) {
                        for (index in 0 until view.childCount) collect(view.getChildAt(index))
                    }
                }
                collect(panel)
                intArrayOf(
                    root.indexOfChild(panel),
                    root.childCount,
                    appIcons.size,
                    appIcons.minOfOrNull { (it.alpha * 1000f).toInt() } ?: 0,
                    appIcons.count { it.background != null },
                    appIcons.count { it.imageTintList != null },
                    appIcons.count { it.visibility != View.VISIBLE },
                )
            }
            assertTrue("Launchpad must expose real app icon views", launcherStats[2] > 0)
            assertTrue("Launchpad app icon alpha must stay fully visible: ${launcherStats[3]}", launcherStats[3] >= 990)
            assertEquals("Launchpad app icons must not carry tile backgrounds", 0, launcherStats[4])
            assertEquals("Launchpad app icons must not be globally tinted", 0, launcherStats[5])
            assertEquals("Launchpad app icons must remain visible", 0, launcherStats[6])
            assertEquals("Launchpad must stay on top of the desktop chrome", launcherStats[1] - 1, launcherStats[0])
            emitEvidence("LAUNCHER_VISUAL zIndex=${launcherStats[0]}/${launcherStats[1] - 1} iconCount=${launcherStats[2]} minAlphaMilli=${launcherStats[3]} backgroundCount=${launcherStats[4]} tintCount=${launcherStats[5]} hiddenCount=${launcherStats[6]}")
            captureUiEvidence(context, "launchpad-current-final.png")
                                    emitEvidence("VISUAL_EVIDENCE topbar/control-center/launchpad captured")
        } finally {
            scenario.close()
        }
    }
    @Test
    fun portraitSystemChromeAndLaunchpadLayout() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(lockLandscape = false))
        val scenario = launchMainActivityForLockedDeviceTest()
        var activity: MainActivity? = null
        try {
            scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)

            val portraitDeadline = SystemClock.uptimeMillis() + 6_000L
            var rootSize = intArrayOf(0, 0)
            while (SystemClock.uptimeMillis() < portraitDeadline) {
                rootSize = onMain {
                    val root = readField<ViewGroup>(host, "rootLayer")
                    intArrayOf(root.width, root.height)
                }
                if (rootSize[1] > rootSize[0] && rootSize[0] > 0) break
                Thread.sleep(50)
            }
            assertTrue("MainActivity must enter portrait when landscape lock is disabled: ${rootSize[0]}x${rootSize[1]}", rootSize[1] > rootSize[0])

            val topbarStats = onMain {
                val root = readField<ViewGroup>(host, "rootLayer")
                val bar = readField<View?>(host, "finderBar") ?: error("finderBar not initialized")
                val rounded = mutableListOf<View>()
                fun collect(view: View) {
                    if (view.clipToOutline && view.width > 0 && view.height > 0) rounded += view
                    if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(bar)
                var fullBounds = 0
                var minRadiusMilli = Int.MAX_VALUE
                rounded.forEach { view ->
                    val outline = android.graphics.Outline()
                    view.outlineProvider?.getOutline(view, outline)
                    val rect = Rect()
                    if (outline.getRect(rect) && rect.left == 0 && rect.top == 0 && rect.right == view.width && rect.bottom == view.height) fullBounds++
                    minRadiusMilli = minOf(minRadiusMilli, (outline.radius * 1000f).toInt())
                }
                intArrayOf(
                    root.width, root.height, bar.left, bar.top, bar.right, bar.bottom, bar.height,
                    (56f * bar.resources.displayMetrics.density).toInt(), rounded.size, fullBounds,
                    if (minRadiusMilli == Int.MAX_VALUE) 0 else minRadiusMilli,
                )
            }
            assertTrue("Portrait top bar must remain inside root horizontally", topbarStats[2] >= 0 && topbarStats[4] <= topbarStats[0])
            assertTrue("Portrait top bar must remain inside root vertically", topbarStats[3] >= 0 && topbarStats[5] <= topbarStats[1])
            assertTrue("Portrait top bar must keep 56dp minimum height", topbarStats[6] >= topbarStats[7])
            assertTrue("Portrait top bar must expose rounded regions", topbarStats[8] >= 3)
            assertEquals("Portrait top-bar rounded regions must outline full bounds", topbarStats[8], topbarStats[9])
            assertTrue("Portrait top-bar regions must keep positive corner radius", topbarStats[10] > 0)
            emitEvidence("PORTRAIT_TOPBAR root=${topbarStats[0]}x${topbarStats[1]} bounds=${topbarStats[2]},${topbarStats[3]},${topbarStats[4]},${topbarStats[5]} height=${topbarStats[6]} roundedRegions=${topbarStats[8]} fullBounds=${topbarStats[9]} minRadiusMilli=${topbarStats[10]}")
            captureUiEvidence(context, "portrait-topbar-current.png")

            onMain {
                host.javaClass.declaredMethods.first {
                    it.name == "toggleLauncher" && it.parameterTypes.size == 1
                }.apply { isAccessible = true }.invoke(host, true)
            }
            Thread.sleep(500)
            val launcherStats = onMain {
                val panel = readField<View>(host, "launcherPanel")
                val root = readField<ViewGroup>(host, "rootLayer")
                val appIcons = mutableListOf<ImageView>()
                fun collect(view: View) {
                    if (view.javaClass == ImageView::class.java && view is ImageView && view.drawable != null) appIcons += view
                    if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
                }
                collect(panel)
                intArrayOf(
                    root.width, root.height, panel.left, panel.top, panel.right, panel.bottom,
                    root.indexOfChild(panel), root.childCount, appIcons.size,
                    appIcons.minOfOrNull { (it.alpha * 1000f).toInt() } ?: 0,
                    appIcons.count { it.background != null },
                    appIcons.count { it.imageTintList != null },
                    appIcons.count { it.visibility != View.VISIBLE },
                )
            }
            assertTrue("Portrait launchpad must stay within root horizontally", launcherStats[2] >= 0 && launcherStats[4] <= launcherStats[0])
            assertTrue("Portrait launchpad must stay within root vertically", launcherStats[3] >= 0 && launcherStats[5] <= launcherStats[1])
            assertTrue("Portrait launchpad must expose real app icons", launcherStats[8] > 0)
            assertTrue("Portrait launchpad icon alpha must remain fully visible", launcherStats[9] >= 990)
            assertEquals("Portrait launchpad app icons must not carry gray/tile backgrounds", 0, launcherStats[10])
            assertEquals("Portrait launchpad app icons must not be globally tinted", 0, launcherStats[11])
            assertEquals("Portrait launchpad app icons must remain visible", 0, launcherStats[12])
            assertEquals("Portrait launchpad must stay on top", launcherStats[7] - 1, launcherStats[6])
            emitEvidence("PORTRAIT_LAUNCHER root=${launcherStats[0]}x${launcherStats[1]} bounds=${launcherStats[2]},${launcherStats[3]},${launcherStats[4]},${launcherStats[5]} zIndex=${launcherStats[6]}/${launcherStats[7] - 1} iconCount=${launcherStats[8]} minAlphaMilli=${launcherStats[9]} backgroundCount=${launcherStats[10]} tintCount=${launcherStats[11]} hiddenCount=${launcherStats[12]}")
            captureUiEvidence(context, "portrait-launchpad-current.png")

            onMain {
                host.javaClass.declaredMethods.first {
                    it.name == "toggleLauncher" && it.parameterTypes.size == 1
                }.apply { isAccessible = true }.invoke(host, false)
            }
            Thread.sleep(400)
            clickHostViewByDescription(host, "控制中心")
            val controlTexts = listOf("控制中心", "浅色/深色", "通知", "启动台", "显示桌面", "搜索", "网络", "设置", "工具")
            val controlBounds = Rect()
            controlTexts.forEachIndexed { index, text ->
                val accessibilityBounds = awaitAccessibilityTextBoundsInRoot(text, rootSize[0], rootSize[1])
                assertTrue("Portrait accessibility node must stay visible after scroll: $text $accessibilityBounds", !accessibilityBounds.isEmpty)
                val bounds = activeSystemPanelTextBoundsInRoot(host, text, rootSize[0], rootSize[1])
                assertTrue("Portrait control-center node must have non-empty bounds after scroll: $text", !bounds.isEmpty)
                assertTrue("Portrait control-center node must stay within root horizontally: $text $bounds vs ${rootSize[0]}x${rootSize[1]}", bounds.left >= 0 && bounds.right <= rootSize[0])
                assertTrue("Portrait control-center node must stay within root vertically: $text $bounds vs ${rootSize[0]}x${rootSize[1]}", bounds.top >= 0 && bounds.bottom <= rootSize[1])
                if (index == 0) controlBounds.set(bounds) else controlBounds.union(bounds)
            }
            emitEvidence("PORTRAIT_CONTROL_CENTER root=${rootSize[0]}x${rootSize[1]} bounds=${controlBounds.left},${controlBounds.top},${controlBounds.right},${controlBounds.bottom} tiles=8/8")
            captureUiEvidence(context, "portrait-control-center-current.png")
        } finally {
            scenario.close()
            store.save(original)
        }
    }

    @Test
    fun huaweiTrustedDisplayCapabilityIsReportedWithoutSpoofing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val packageManager = context.packageManager
        val permission = packageManager.getPermissionInfo("android.permission.ADD_TRUSTED_DISPLAY", 0)
        val baseProtection = permission.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
        val shellGrant = packageManager.checkPermission(
            "android.permission.ADD_TRUSTED_DISPLAY",
            "com.android.shell",
        )
        Log.i(
            "AndroiddesktopE2E",
            "TRUSTED_CAPABILITY permissionBase=$baseProtection signatureBase=${PermissionInfo.PROTECTION_SIGNATURE} shellGranted=${shellGrant == PackageManager.PERMISSION_GRANTED}",
        )
        assertEquals(
            "Huawei ADD_TRUSTED_DISPLAY must remain signature-protected",
            PermissionInfo.PROTECTION_SIGNATURE,
            baseProtection,
        )
        assertTrue(
            "com.android.shell must not be reported as holding ADD_TRUSTED_DISPLAY",
            shellGrant != PackageManager.PERMISSION_GRANTED,
        )

        val core = PrivilegedCoreClient(context)
        val ping = core.ping(1_500)
        assertTrue("shell core must be ready before trusted capability probe: ${ping.response}", ping.success)
        val created = core.createTrustedDisplay(width = 720, height = 480, densityDpi = 320, fps = 30)
        assertTrue("display-create must return a usable compatibility display: ${created.response}", created.success)
        val info = requireNotNull(created.info)
        try {
            Log.i(
                "AndroiddesktopE2E",
                "TRUSTED_CAPABILITY core=${ping.response} displayId=${info.displayId} trusted=${info.trusted} create=${created.response}",
            )
                                                            emitEvidence("TRUSTED_CAPABILITY core=${ping.response} displayId=${info.displayId} trusted=${info.trusted} create=${created.response}")
            assertFalse("Huawei shell display must not be spoofed as trusted", info.trusted)
            assertTrue("display response must disclose trusted=false: ${created.response}", created.response.contains("trusted=false"))
        } finally {
            val released = core.releaseTrustedDisplay(info.displayId)
                                                Log.i("AndroiddesktopE2E", "TRUSTED_CAPABILITY release=${released.response}")
                                                emitEvidence("TRUSTED_CAPABILITY release=${released.response}")
            assertTrue("capability probe display must be released: ${released.response}", released.success)
        }
    }
    @Test
    fun edgeMainRealLaunchBackAndWindowBinding() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val edgePackage = "com.microsoft.emmx"
        val launchIntent = context.packageManager.getLaunchIntentForPackage(edgePackage)
            ?: fail("Microsoft Edge is not installed or has no launcher activity").let { error("unreachable") }
        assertNotNull("Edge launcher component must resolve", launchIntent.component)
        assertEquals("Edge launcher activity changed unexpectedly", "com.microsoft.ruby.Main", launchIntent.component?.className)

        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(
            windowMode = DesktopWindowMode.Freeform,
            windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
            privilegeChannel = DesktopPrivilegeChannel.Auto,
            lockLandscape = false,
        ))
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var activity: MainActivity? = null
        try {
            scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)
            val id = addExternalWindow(host, edgePackage)
            val session = awaitSession(host, id)
            val adbAuthHandled = approveAdbDebuggingDialogIfPresent()
            assertFalse("Host activity finished after ADB authorization flow", host.isFinishing)
            assertFalse("Host activity destroyed after ADB authorization flow", host.isDestroyed)
            awaitLaunched(session, "edge-main-launch")
            val info = requireNotNull(sessionInfo(session))
            val launchedState = session.currentState
                        val edgeChainLine = "EDGE_CHAIN entry=${launchIntent.component?.flattenToShortString()} authDialogHandled=$adbAuthHandled trusted=${info.trusted} displayId=${info.displayId} state=${launchedState.message}"
                        emitEvidence(edgeChainLine)
            assertTrue("Edge launch response must bind a real task: ${launchedState.message}", launchedState.message.contains("OK taskLaunch"))
            assertTrue("Edge launch response must keep the final task inside Edge: ${launchedState.message}", launchedState.message.contains("top=com.microsoft.emmx/"))
            if (info.trusted) {
                assertTrue("Trusted Edge session must be labelled TRUSTED: ${launchedState.message}", launchedState.message.contains("TRUSTED display="))
            } else {
                assertTrue("Compatibility Edge session must be labelled non-trusted: ${launchedState.message}", launchedState.message.contains("COMPAT display=") && launchedState.message.contains("non-trusted"))
                assertFalse("Compatibility Edge session must never be reported as TRUSTED: ${launchedState.message}", launchedState.message.contains("TRUSTED display="))
            }
            assertTrue("Edge display must be valid", info.displayId > 0)
            assertTrue("Edge window must remain bound to its embedded session", onMain { embeddedSessions(host)[id] === session })
            assertCoreProtocol2(context)

            val back = PrivilegedCoreClient(context).key(info.displayId, KeyEvent.KEYCODE_BACK)
            assertTrue("Edge BACK injection failed: ${back.response}", back.success)
            Thread.sleep(800)
            assertTrue("Edge session lost after BACK", session.currentState.coreConnected)
            assertFalse("Host activity finished after Edge BACK", host.isFinishing)
            assertTrue("Edge window binding disappeared after BACK", onMain { embeddedSessions(host)[id] === session })

            removeWindow(host, id)
            awaitSessionRemoved(host, id)
        } finally {
            scenario.close()
            store.save(original)
        }
    }
    @Test
    fun edgeReadyCoreResizeRecycleRecreateContinuity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val edgePackage = "com.microsoft.emmx"
        val launchIntent = context.packageManager.getLaunchIntentForPackage(edgePackage)
            ?: fail("Microsoft Edge is not installed or has no launcher activity").let { error("unreachable") }
        assertEquals("Edge launcher activity changed unexpectedly", "com.microsoft.ruby.Main", launchIntent.component?.className)
        val readyPing = PrivilegedCoreClient(context).ping(1_500)
        assertTrue("Ready-core continuity test requires an authenticated shell core: ${readyPing.response}", readyPing.success)
        emitEvidence("READY_CONTINUITY_PRECONDITION core=${readyPing.response}")

        runEdgeResizeRecycleRecreateContinuity(
            context = context,
            edgePackage = edgePackage,
            launcherEntry = launchIntent.component?.flattenToShortString().orEmpty(),
            evidencePrefix = "READY_CONTINUITY",
            firstAuthCheck = { observed ->
                assertFalse("Ready core must not trigger an ADB authorization rebound on first Edge creation", observed)
            },
        )
    }

    @Test
    fun edgeCleanAuthorizationResizeRecycleRecreateContinuity() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val edgePackage = "com.microsoft.emmx"
        val launchIntent = context.packageManager.getLaunchIntentForPackage(edgePackage)
            ?: fail("Microsoft Edge is not installed or has no launcher activity").let { error("unreachable") }
        assertEquals("Edge launcher activity changed unexpectedly", "com.microsoft.ruby.Main", launchIntent.component?.className)
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        val keyguardLocked = keyguard.isKeyguardLocked
        val deviceSecure = keyguard.isDeviceSecure
        emitEvidence("CONTINUITY_PRECONDITION keyguardLocked=$keyguardLocked deviceSecure=$deviceSecure")
        if (keyguardLocked && deviceSecure) {
            emitEvidence("CONTINUITY_SKIP reason=secure-keyguard")
        }
        assumeFalse("Clean ADB authorization requires the physical Huawei device to be unlocked", keyguardLocked && deviceSecure)

        runEdgeResizeRecycleRecreateContinuity(
            context = context,
            edgePackage = edgePackage,
            launcherEntry = launchIntent.component?.flattenToShortString().orEmpty(),
            evidencePrefix = "CONTINUITY",
            firstAuthCheck = { observed ->
                assertTrue("Clean-auth continuity test must observe and approve the first ADB authorization dialog", observed)
            },
        )
    }

    private fun runEdgeResizeRecycleRecreateContinuity(
        context: Context,
        edgePackage: String,
        launcherEntry: String,
        evidencePrefix: String,
        firstAuthCheck: (Boolean) -> Unit,
    ) {
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        store.save(original.copy(
            windowMode = DesktopWindowMode.Freeform,
            windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
            privilegeChannel = DesktopPrivilegeChannel.Auto,
            lockLandscape = false,
        ))
        val scenario = launchMainActivityForLockedDeviceTest()
        var activity: MainActivity? = null
        try {
            scenario.onActivity {
                activity = it
                allowTestHostOverKeyguard(it)
            }
            val host = requireNotNull(activity)
            awaitHostSurfaceReady(host)

            val firstId = addExternalWindow(host, edgePackage)
            val firstSession = awaitSession(host, firstId)
            val firstAuthObserved = approveAdbDebuggingDialogIfPresent()
            firstAuthCheck(firstAuthObserved)
            assertFalse("Host finished after first Edge authorization stage", host.isFinishing)
            assertFalse("Host destroyed after first Edge authorization stage", host.isDestroyed)
            awaitLaunched(firstSession, "${evidencePrefix.lowercase()}-first-launch")
            val firstInfo = requireNotNull(sessionInfo(firstSession))
            val firstState = firstSession.currentState
            assertFalse("Huawei Edge continuity path must remain explicit non-trusted compatibility mode", firstInfo.trusted)
            assertTrue("First Edge task must bind inside Edge: ${firstState.message}", firstState.message.contains("OK taskLaunch") && firstState.message.contains("top=com.microsoft.emmx/"))
            emitEvidence("${evidencePrefix}_FIRST firstAuthObserved=$firstAuthObserved entry=$launcherEntry displayId=${firstInfo.displayId} trusted=${firstInfo.trusted} state=${firstState.message}")

            val frame = windowFrame(host, firstId)
            val resizeWidth = onMain { (frame.width * 0.82f).toInt().coerceAtLeast((320 * frame.resources.displayMetrics.density).toInt()) }
            val resizeHeight = onMain {
                val available = (frame.parent as View).height - frame.currentBounds().top - 4
                (frame.height * 1.10f).toInt().coerceAtMost(available.coerceAtLeast(frame.height))
            }
            applyBounds(frame, resizeWidth, resizeHeight)
            val resizedInfo = awaitDisplayChange(firstSession, firstInfo.displayId, "${evidencePrefix.lowercase()}-resize")
            awaitLaunched(firstSession, "${evidencePrefix.lowercase()}-resize-frame")
            assertFalse("Resized Huawei Edge display must remain non-trusted", resizedInfo.trusted)
            assertNotEquals("Resize must migrate Edge to a new display", firstInfo.displayId, resizedInfo.displayId)
            emitEvidence("${evidencePrefix}_RESIZE oldDisplay=${firstInfo.displayId} newDisplay=${resizedInfo.displayId} trusted=${resizedInfo.trusted} size=${resizedInfo.width}x${resizedInfo.height}")

            removeWindow(host, firstId)
            awaitSessionRemoved(host, firstId)
            assertEquals("First Edge session must be fully reclaimed before recreation", 0, embeddedSessionCount(host))
            assertCoreProtocol2(context)
            emitEvidence("${evidencePrefix}_RECYCLE firstWindow=$firstId reclaimed=true coreReady=true")

            val secondId = addExternalWindow(host, edgePackage)
            val secondSession = awaitSession(host, secondId)
            val reboundAuthObserved = approveAdbDebuggingDialogIfPresent()
            assertFalse("ADB authorization dialog must not rebound when Edge is recreated in the same authorized host lifecycle", reboundAuthObserved)
            awaitLaunched(secondSession, "${evidencePrefix.lowercase()}-second-launch")
            val secondInfo = requireNotNull(sessionInfo(secondSession))
            val secondState = secondSession.currentState
            assertFalse("Recreated Huawei Edge display must remain explicit non-trusted compatibility mode", secondInfo.trusted)
            assertNotEquals("Recreated Edge must not reuse the released display", resizedInfo.displayId, secondInfo.displayId)
            assertTrue("Recreated Edge task must bind inside Edge: ${secondState.message}", secondState.message.contains("OK taskLaunch") && secondState.message.contains("top=com.microsoft.emmx/"))
            assertTrue("Recreated Edge window must remain bound to its embedded session", onMain { embeddedSessions(host)[secondId] === secondSession })
            assertFalse("Host finished after Edge recreation", host.isFinishing)
            assertFalse("Host destroyed after Edge recreation", host.isDestroyed)
            assertCoreProtocol2(context)
            emitEvidence("${evidencePrefix}_SECOND authRebound=$reboundAuthObserved displayId=${secondInfo.displayId} trusted=${secondInfo.trusted} state=${secondState.message}")

            removeWindow(host, secondId)
            awaitSessionRemoved(host, secondId)
            assertEquals("All Edge continuity sessions must be reclaimed", 0, embeddedSessionCount(host))
            assertCoreProtocol2(context)
            assertFalse("Host must remain alive after Edge continuity", host.isFinishing)
            assertFalse("Host must not be destroyed after Edge continuity", host.isDestroyed)
            emitEvidence("${evidencePrefix}_DONE sessions=0 coreReady=true hostAlive=true")
        } finally {
            scenario.close()
            store.save(original)
        }
    }
    private fun awaitCorePing(context: Context, expectedReady: Boolean, stage: String, timeoutMs: Long = 4_000L) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var last = PrivilegedCoreClient(context).ping(500)
        while (SystemClock.uptimeMillis() < deadline) {
            if (last.success == expectedReady) return
            Thread.sleep(80L)
            last = PrivilegedCoreClient(context).ping(500)
        }
        fail("$stage CORE readiness expected=$expectedReady actual=${last.success}: ${last.response}")
    }


    private fun launchMainActivityForLockedDeviceTest(): ActivityScenario<MainActivity> {
        val application = ApplicationProvider.getApplicationContext<Context>() as android.app.Application
        val callback = object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: android.app.Activity, savedInstanceState: Bundle?) {
                if (activity is MainActivity) allowTestHostOverKeyguard(activity)
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        }
        application.registerActivityLifecycleCallbacks(callback)
        return try {
            ActivityScenario.launch(MainActivity::class.java)
        } finally {
            application.unregisterActivityLifecycleCallbacks(callback)
        }
    }
    private fun allowTestHostOverKeyguard(activity: MainActivity) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            activity.setShowWhenLocked(true)
            activity.setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            activity.window.addFlags(
                android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun awaitHostSurfaceReady(activity: MainActivity) {
        val deadline = SystemClock.uptimeMillis() + HOST_READY_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val ready = onMain {
                val decor = activity.window.decorView
                decor.isShown && decor.width > 0 && decor.height > 0
            }
            if (ready) return
            Thread.sleep(80)
        }
        fail("Androiddesktop host window did not become visible on the physical device")
    }



    private fun awaitTerminalWithoutCore(session: EmbeddedAppSurfaceView, stage: String) {
        val deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val state = session.currentState
            if (state.terminalFailure) {
                assertFalse("$stage unexpectedly connected CORE: ${state.message}", state.coreConnected)
                assertFalse("$stage unexpectedly launched target: ${state.message}", state.launched)
                assertTrue(
                    "$stage must identify the unavailable privileged-core reason: ${state.message}",
                    state.message.contains("授权") || state.message.contains("未运行") || state.message.contains("启动失败"),
                )
                return
            }
            Thread.sleep(80)
        }
        fail("$stage did not reach the expected pending authorization state: ${session.currentState}")
    }

    private fun findDescendant(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findDescendant(root.getChildAt(index), predicate)?.let { return it }
            }
        }
        return null
    }

    private fun clickHostViewByDescription(host: MainActivity, description: String) {
        val clicked = onMain {
            val root = readField<ViewGroup>(host, "rootLayer")
            val target = findDescendant(root) { it.visibility == View.VISIBLE && it.contentDescription?.toString() == description }
            target?.performClick() == true
        }
        assertTrue("Host view is not clickable: $description", clicked)
        val deadline = SystemClock.uptimeMillis() + 2_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val ready = onMain {
                val controller = readField<DesktopSystemUiController?>(host, "desktopSystemUi") ?: return@onMain false
                readField<ViewGroup?>(controller, "activePanelContainer")?.isShown == true
            }
            if (ready) return
            Thread.sleep(40)
        }
        fail("System panel did not become visible after clicking $description")
    }

    private fun activeSystemPanel(host: MainActivity): ViewGroup {
        val controller = requireNotNull(readField<DesktopSystemUiController?>(host, "desktopSystemUi"))
        return requireNotNull(readField<ViewGroup?>(controller, "activePanelContainer"))
    }

    private fun dismissActiveSystemPanel(host: MainActivity) {
        onMain {
            val controller = readField<DesktopSystemUiController?>(host, "desktopSystemUi") ?: return@onMain
            readField<android.widget.PopupWindow?>(controller, "activePanelPopup")?.dismiss()
        }
        Thread.sleep(180)
    }

    private fun assertActiveSystemPanelText(host: MainActivity, text: String) {
        val found = onMain {
            findDescendant(activeSystemPanel(host)) { view ->
                (view as? android.widget.TextView)?.text?.toString() == text || view.contentDescription?.toString() == text
            } != null
        }
        assertTrue("System panel text missing: $text", found)
    }

    private fun activeSystemPanelTextBoundsInRoot(host: MainActivity, text: String, rootWidth: Int, rootHeight: Int): Rect {
        val deadline = SystemClock.uptimeMillis() + 3_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val bounds = onMain {
                val root = readField<ViewGroup>(host, "rootLayer")
                val panel = activeSystemPanel(host)
                val target = findDescendant(panel) { view ->
                    (view as? android.widget.TextView)?.text?.toString() == text || view.contentDescription?.toString() == text
                } ?: return@onMain null
                target.requestRectangleOnScreen(Rect(0, 0, target.width.coerceAtLeast(1), target.height.coerceAtLeast(1)), true)
                val visible = Rect()
                if (!target.getGlobalVisibleRect(visible) || visible.isEmpty) return@onMain null
                val rootLocation = IntArray(2)
                root.getLocationOnScreen(rootLocation)
                visible.offset(-rootLocation[0], -rootLocation[1])
                visible
            }
            if (bounds != null && bounds.left >= 0 && bounds.top >= 0 && bounds.right <= rootWidth && bounds.bottom <= rootHeight) return bounds
            Thread.sleep(80)
        }
        fail("System panel text cannot be scrolled into visible bounds: $text")
        return Rect()
    }

    private fun awaitLauncherVisible(host: MainActivity) {
        val deadline = SystemClock.uptimeMillis() + 2_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val visible = onMain { readField<View>(host, "launcherPanel").visibility == View.VISIBLE }
            if (visible) return
            Thread.sleep(40)
        }
        fail("Launcher did not become visible")
    }

    private fun captureUiEvidence(context: Context, fileName: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot()) { "UiAutomation screenshot unavailable" }
        val dir = File(requireNotNull(context.getExternalFilesDir(null)), "verification").apply { mkdirs() }
        val file = File(dir, fileName)
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Failed to encode $fileName" }
        }
        bitmap.recycle()
        Log.i("AndroiddesktopE2E", "VISUAL_FILE ${file.absolutePath}")
    }

    private fun clickAccessibilityNodeByDescription(description: String) {
        val node = awaitAccessibilityNode(3_000L) { it.contentDescription?.toString() == description }
            ?: fail("Accessibility node not found for contentDescription=$description").let { error("unreachable") }
        var clickable: android.view.accessibility.AccessibilityNodeInfo? = node
        while (clickable != null && !clickable.isClickable) clickable = clickable.parent
        assertTrue("Accessibility node is not clickable: $description", clickable?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true)
        Thread.sleep(500)
    }

    private fun awaitAccessibilityTextBoundsInRoot(text: String, rootWidth: Int, rootHeight: Int): Rect {
        val deadline = SystemClock.uptimeMillis() + 4_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val node = awaitAccessibilityNode(400L) { it.text?.toString() == text || it.contentDescription?.toString() == text }
            if (node != null) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0 && bounds.right <= rootWidth && bounds.bottom <= rootHeight) return bounds
                var scrollable: android.view.accessibility.AccessibilityNodeInfo? = node.parent
                while (scrollable != null && !scrollable.isScrollable) scrollable = scrollable.parent
                if (scrollable?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true) {
                    Thread.sleep(180)
                    continue
                }
            }
            val scroller = awaitAccessibilityNode(300L) { it.isScrollable }
            if (scroller?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true) {
                Thread.sleep(180)
            } else {
                Thread.sleep(80)
            }
        }
        fail("Portrait control-center text cannot be scrolled into visible bounds: $text")
        return Rect()
    }

    private fun awaitAccessibilityText(text: String) {
        assertNotNull("Accessibility label not visible: $text", awaitAccessibilityNode(2_000L) { it.text?.toString() == text || it.contentDescription?.toString() == text })
    }

    private fun awaitAccessibilityDescription(description: String) {
        assertNotNull("Accessibility description not visible: $description", awaitAccessibilityNode(2_000L) { it.contentDescription?.toString() == description })
    }

    private fun awaitAccessibilityNode(
        timeoutMs: Long,
        predicate: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val roots = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(roots::add)
            automation.windows.forEach { window ->
                window.root?.let { root -> if (roots.none { it == root }) roots += root }
            }
            roots.forEach { root ->
                findAccessibilityNode(root, predicate)?.let { return it }
            }
            Thread.sleep(80)
        }
        return null
    }

    private fun findAccessibilityNode(
        node: android.view.accessibility.AccessibilityNodeInfo,
        predicate: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            findAccessibilityNode(child, predicate)?.let { return it }
        }
        return null
    }
    private fun approveAdbDebuggingDialogIfPresent(): Boolean {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + 8_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val roots = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(roots::add)
            automation.windows.forEach { window ->
                window.root?.let { root ->
                    if (roots.none { it == root }) roots += root
                }
            }
            for (root in roots) {
                val title = root.findAccessibilityNodeInfosByText("是否允许 USB 调试？")
                    .firstOrNull { it.text?.toString() == "是否允许 USB 调试？" }
                    ?: root.findAccessibilityNodeInfosByText("Allow USB debugging?")
                        .firstOrNull { it.text?.toString().equals("Allow USB debugging?", ignoreCase = true) }
                if (title == null) continue

                val always = root.findAccessibilityNodeInfosByText("始终允许使用这台计算机进行调试")
                    .firstOrNull { it.text?.toString() == "始终允许使用这台计算机进行调试" }
                if (always != null && !always.isChecked) {
                    var clickableAlways: android.view.accessibility.AccessibilityNodeInfo? = always
                    while (clickableAlways != null && !clickableAlways.isClickable) clickableAlways = clickableAlways.parent
                    clickableAlways?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }

                val confirm = root.findAccessibilityNodeInfosByText("确定")
                    .firstOrNull { it.text?.toString() == "确定" }
                    ?: root.findAccessibilityNodeInfosByText("OK")
                        .firstOrNull { it.text?.toString().equals("OK", ignoreCase = true) }
                    ?: root.findAccessibilityNodeInfosByText("Allow")
                        .firstOrNull { it.text?.toString().equals("Allow", ignoreCase = true) }
                if (confirm != null) {
                    var clickable: android.view.accessibility.AccessibilityNodeInfo? = confirm
                    while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                                        if (clickable?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true) {
                                                emitEvidence("ADB_AUTH_ACTIVITY observed=true confirmed=true title=${title.text}")
                        return true
                    }
                }
            }
            Thread.sleep(100)
        }
        return false
    }

    private fun shizukuPermissionGrantedForTest(): Boolean =
        rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            instrumentation.targetContext.checkSelfPermission("moe.shizuku.manager.permission.API_V23") == android.content.pm.PackageManager.PERMISSION_GRANTED
    private fun approveShizukuPermissionDialog() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val deadline = SystemClock.uptimeMillis() + SHIZUKU_PERMISSION_TIMEOUT_MS
        var observedWindowCount = 0
        while (SystemClock.uptimeMillis() < deadline) {
            if (shizukuPermissionGrantedForTest()) {
                emitEvidence("SHIZUKU_AUTH_ACTIVITY observed=external-grant permission=true")
                return
            }

            val roots = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(roots::add)
            automation.windows.forEach { window ->
                window.root?.let { root ->
                    if (roots.none { it == root }) roots += root
                }
            }
            observedWindowCount = maxOf(observedWindowCount, roots.size)
            for (root in roots) {
                val allowNode = runCatching {
                    root.findAccessibilityNodeInfosByViewId("android:id/button1")
                        .firstOrNull { it.isEnabled && it.text?.toString() in setOf("始终允许", "允许", "Allow") }
                }.getOrNull()
                    ?: root.findAccessibilityNodeInfosByText("始终允许")
                        .firstOrNull { it.text?.toString() == "始终允许" }
                    ?: root.findAccessibilityNodeInfosByText("允许")
                        .firstOrNull { it.text?.toString() == "允许" }
                    ?: root.findAccessibilityNodeInfosByText("Allow")
                        .firstOrNull { it.text?.toString().equals("Allow", ignoreCase = true) }
                if (allowNode != null && allowNode.isEnabled) {
                    var clickable: android.view.accessibility.AccessibilityNodeInfo? = allowNode
                    while (clickable != null && !clickable.isClickable) clickable = clickable.parent
                    val clicked = clickable?.performAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,
                    ) == true
                    val bounds = android.graphics.Rect().also(allowNode::getBoundsInScreen)
                    if (!clicked && !bounds.isEmpty) {
                        automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
                    }
                    if (clicked || !bounds.isEmpty) {
                        emitEvidence(
                            "SHIZUKU_AUTH_ACTIVITY observed=true clicked=$clicked tapped=${!clicked} text=${allowNode.text} viewId=${allowNode.viewIdResourceName}",
                        )
                        return
                    }
                }
            }
            Thread.sleep(100)
        }
        fail("Shizuku permission dialog did not expose a clickable Allow action across $observedWindowCount accessibility windows")
    }

    private fun awaitShizukuPermissionGranted() {
        val deadline = SystemClock.uptimeMillis() + SHIZUKU_PERMISSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (shizukuPermissionGrantedForTest()) {
                return
            }
            Thread.sleep(100)
        }
        fail("Shizuku permission grant did not become visible through Shizuku API or PackageManager")
    }


    private fun showWirelessGuideMethod(activity: MainActivity): Method =
        activity.javaClass.declaredMethods.first {
            it.name == "showWirelessDebugGuide" && it.parameterTypes.contentEquals(
                arrayOf(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            )
        }.apply { isAccessible = true }

    private fun preferredExternalFixture(context: Context): String {
        val candidates = listOf(
            "com.huawei.calculator",
            "com.microsoft.emmx",
            "com.android.settings",
            "com.android.gallery3d",
            "com.android.documentsui",
            "com.android.chromium",
        )
        return candidates.firstOrNull { context.packageManager.getLaunchIntentForPackage(it) != null }
            ?: fail("No launchable external fixture available: $candidates").let { error("unreachable") }
    }
    private fun addExternalWindow(activity: MainActivity, packageName: String): Int = onMain {
        val pm = activity.packageManager
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val label = appInfo.loadLabel(pm).toString().ifBlank { packageName.substringAfterLast('.') }
        val app = DesktopApp(label, packageName, label.take(1), "Huawei instrumentation E2E")
        val before = readField<Int>(activity, "windowSeq")
        val addWindow = addWindowMethod(activity)
        val args = arrayOfNulls<Any?>(addWindow.parameterCount)
        args[0] = app
        args[1] = DisplayMode.PrivilegedVirtualDisplay
        args[2] = "Huawei instrumentation E2E"
        args[3] = true
        args[4] = null
        addWindow.invoke(activity, *args)
        val after = readField<Int>(activity, "windowSeq")
        assertTrue("addWindow did not allocate an id for $packageName", after > before)
        after - 1
    }

    private fun removeWindow(activity: MainActivity, windowId: Int) = onMain {
        removeWindowMethod(activity).invoke(activity, windowId)
    }

    private fun awaitSession(activity: MainActivity, windowId: Int): EmbeddedAppSurfaceView {
        val deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val session = onMain { embeddedSessions(activity)[windowId] }
            if (session != null) return session
            Thread.sleep(40)
        }
        fail("Embedded session was not created for windowId=$windowId")
        error("unreachable")
    }

        private fun awaitLaunched(session: EmbeddedAppSurfaceView, stage: String) {
        val deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val state = session.currentState
            if (state.terminalFailure) fail("$stage terminal failure: ${state.message}")
            if (state.launched) return
            Thread.sleep(80)
        }
        fail("$stage did not reach visible first frame: ${session.currentState}")
    }

    private fun awaitLaunchedAfterPending(session: EmbeddedAppSurfaceView, stage: String) {
        val deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (session.currentState.launched) return
            Thread.sleep(80)
        }
        fail("$stage did not resume from pending state: ${session.currentState}")
    }


    private fun awaitDisplayChange(
        session: EmbeddedAppSurfaceView,
        previousDisplayId: Int,
        stage: String,
    ): PrivilegedCoreClient.TrustedDisplayInfo {
        val deadline = SystemClock.uptimeMillis() + SESSION_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val state = session.currentState
            if (state.terminalFailure) fail("$stage terminal failure: ${state.message}")
            val info = sessionInfo(session)
            if (info != null && info.displayId != previousDisplayId) return info
            Thread.sleep(80)
        }
        fail("$stage did not migrate trusted display: ${session.currentState}")
        error("unreachable")
    }

    private fun awaitSessionRemoved(activity: MainActivity, windowId: Int) {
        val deadline = SystemClock.uptimeMillis() + RELEASE_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain { embeddedSessions(activity)[windowId] == null }) return
            Thread.sleep(50)
        }
        fail("Embedded session windowId=$windowId was not removed")
    }

    private fun dragBottomRight(frame: BorderlessDesktopWindow, targetWidth: Int, targetHeight: Int) {
        val geometry = onMain {
            val location = IntArray(2)
            frame.getLocationOnScreen(location)
            intArrayOf(location[0], location[1], frame.width, frame.height)
        }
        val startX = geometry[0] + geometry[2] - 3f
        val startY = geometry[1] + geometry[3] - 3f
        val endX = geometry[0] + targetWidth - 3f
        val endY = geometry[1] + targetHeight - 3f
        val downTime = SystemClock.uptimeMillis()
        instrumentation.sendPointerSync(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0))
        repeat(6) { step ->
            val t = SystemClock.uptimeMillis()
            val fraction = (step + 1) / 6f
            instrumentation.sendPointerSync(
                MotionEvent.obtain(
                    downTime,
                    t,
                    MotionEvent.ACTION_MOVE,
                    startX + (endX - startX) * fraction,
                    startY + (endY - startY) * fraction,
                    0,
                ),
            )
            Thread.sleep(24)
        }
        val upTime = SystemClock.uptimeMillis()
        instrumentation.sendPointerSync(MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, endX, endY, 0))
        Thread.sleep(260)
    }

    private fun applyBounds(frame: BorderlessDesktopWindow, width: Int, height: Int) = onMain {
        val current = frame.currentBounds()
        frame.applyWindowBounds(Rect(current.left, current.top, current.left + width, current.top + height))
    }

    private fun windowFrame(activity: MainActivity, windowId: Int): BorderlessDesktopWindow = onMain {
        @Suppress("UNCHECKED_CAST")
        val map = readField<MutableMap<Int, android.view.View>>(activity, "columnViews")
        map[windowId] as? BorderlessDesktopWindow
            ?: error("Window frame missing for id=$windowId")
    }

    private fun embeddedSessionCount(activity: MainActivity): Int = onMain { embeddedSessions(activity).size }

    @Suppress("UNCHECKED_CAST")
    private fun embeddedSessions(activity: MainActivity): MutableMap<Int, EmbeddedAppSurfaceView> =
        readField(activity, "embeddedSessions")

    private fun sessionInfo(session: EmbeddedAppSurfaceView): PrivilegedCoreClient.TrustedDisplayInfo? =
        readField(session, "sessionInfo")

    private fun assertCoreProtocol2(context: Context) {
        val ping = PrivilegedCoreClient(context).ping(1_500)
        assertTrue("CORE ping failed: ${ping.response}", ping.success)
                assertTrue(
            "CORE protocol mismatch: ${ping.response}",
            ping.response.contains("protocol=${PrivilegedCoreClient.CORE_PROTOCOL_VERSION}"),
        )
    }

    private fun addWindowMethod(activity: MainActivity): Method =
        activity.javaClass.declaredMethods.first { method ->
            method.name == "addWindow" &&
                method.parameterTypes.size >= 5 &&
                method.parameterTypes[0] == DesktopApp::class.java &&
                method.parameterTypes[1] == DisplayMode::class.java &&
                method.parameterTypes[2] == String::class.java &&
                method.parameterTypes[3] == Boolean::class.javaPrimitiveType
        }.apply {
            isAccessible = true
        }

    private fun removeWindowMethod(activity: MainActivity): Method =
        activity.javaClass.declaredMethods.first { it.name == "removeColumn" && it.parameterTypes.size == 1 }.apply {
            isAccessible = true
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(instance: Any, name: String): T {
        var type: Class<*>? = instance.javaClass
        var field: Field? = null
        while (type != null && field == null) {
            field = runCatching { type.getDeclaredField(name) }.getOrNull()
            type = type.superclass
        }
        val resolved = field ?: error("Field $name not found on ${instance.javaClass.name}")
        resolved.isAccessible = true
        return resolved.get(instance) as T
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private companion object {
                        const val SESSION_TIMEOUT_MS = 20_000L
        const val RELEASE_TIMEOUT_MS = 5_000L
        const val HOST_READY_TIMEOUT_MS = 8_000L
        const val SHIZUKU_PERMISSION_TIMEOUT_MS = 10_000L
        const val STRESS_LOOPS = 20
    }
}
