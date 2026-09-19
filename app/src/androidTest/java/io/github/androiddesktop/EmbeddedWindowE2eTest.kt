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

@RunWith(AndroidJUnit4::class)
class EmbeddedWindowE2eTest {
    private val instrumentation: Instrumentation
                get() = InstrumentationRegistry.getInstrumentation()

    private fun emitEvidence(line: String) {
        Log.i("AndroiddesktopE2E", line)
        instrumentation.sendStatus(2, Bundle().apply { putString("evidence", line) })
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
            "com.huawei.filemanager",
            "com.huawei.browser",
        ).filter { context.packageManager.getLaunchIntentForPackage(it) != null }
        assertTrue("Huawei device needs at least two launchable test apps: $launchable", launchable.size >= 2)
        assertEquals("Edge must participate in the Huawei stress chain", "com.microsoft.emmx", launchable.first())
        assertEquals("Edge launcher activity changed unexpectedly", "com.microsoft.ruby.Main", context.packageManager.getLaunchIntentForPackage("com.microsoft.emmx")?.component?.className)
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
    fun systemChromeVisualEvidence() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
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

            clickAccessibilityNodeByDescription("控制中心")
            listOf("浅色/深色", "通知", "启动台", "显示桌面", "搜索", "网络", "设置", "工具").forEach {
                awaitAccessibilityText(it)
            }
            captureUiEvidence(context, "control-center-current-final.png")
            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            Thread.sleep(500)

            clickAccessibilityNodeByDescription("应用启动器")
                                    awaitAccessibilityDescription("关闭启动台")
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

    private fun awaitAccessibilityText(text: String) {
        assertNotNull("Accessibility text not visible: $text", awaitAccessibilityNode(2_000L) { it.text?.toString() == text })
    }

    private fun awaitAccessibilityDescription(description: String) {
        assertNotNull("Accessibility description not visible: $description", awaitAccessibilityNode(2_000L) { it.contentDescription?.toString() == description })
    }

    private fun awaitAccessibilityNode(
        timeoutMs: Long,
        predicate: (android.view.accessibility.AccessibilityNodeInfo) -> Boolean,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val roots = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            instrumentation.uiAutomation.rootInActiveWindow?.let(roots::add)
            instrumentation.uiAutomation.windows.forEach { window ->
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

    private fun approveShizukuPermissionDialog() {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + SHIZUKU_PERMISSION_TIMEOUT_MS
        var observedWindowCount = 0
        while (SystemClock.uptimeMillis() < deadline) {
            val roots = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(roots::add)
            automation.windows.forEach { window ->
                window.root?.let { root ->
                    if (roots.none { it == root }) roots += root
                }
            }
            observedWindowCount = maxOf(observedWindowCount, roots.size)
            for (root in roots) {
                val allowNode = root.findAccessibilityNodeInfosByText("始终允许")
                    .firstOrNull { it.text?.toString() == "始终允许" }
                    ?: root.findAccessibilityNodeInfosByText("允许")
                        .firstOrNull { it.text?.toString() == "允许" }
                    ?: root.findAccessibilityNodeInfosByText("Allow")
                        .firstOrNull { it.text?.toString().equals("Allow", ignoreCase = true) }
                if (allowNode != null) {
                    val bounds = android.graphics.Rect().also(allowNode::getBoundsInScreen)
                    if (!bounds.isEmpty) {
                        automation.executeShellCommand("input tap ${bounds.centerX()} ${bounds.centerY()}").close()
                        emitEvidence("SHIZUKU_AUTH_ACTIVITY observed=true tapped=${allowNode.text}")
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
            if (rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return
            }
            Thread.sleep(100)
        }
        fail("Shizuku permission grant did not become visible through the Shizuku API")
    }


    private fun showWirelessGuideMethod(activity: MainActivity): Method =
        activity.javaClass.declaredMethods.first {
            it.name == "showWirelessDebugGuide" && it.parameterTypes.contentEquals(
                arrayOf(Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType),
            )
        }.apply { isAccessible = true }

    private fun addExternalWindow(activity: MainActivity, packageName: String): Int = onMain {
        val pm = activity.packageManager
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val label = appInfo.loadLabel(pm).toString().ifBlank { packageName.substringAfterLast('.') }
        val app = DesktopApp(label, packageName, label.take(1), "Huawei instrumentation E2E")
        val before = readField<Int>(activity, "windowSeq")
        addWindowMethod(activity).invoke(
            activity,
            app,
            DisplayMode.PrivilegedVirtualDisplay,
            "Huawei instrumentation E2E",
                        true,
            null,
        )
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
        activity.javaClass.declaredMethods.first { it.name == "addWindow" && it.parameterTypes.size == 5 }.apply {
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
