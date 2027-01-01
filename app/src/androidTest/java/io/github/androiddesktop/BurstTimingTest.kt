package io.github.androiddesktop

import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test

class BurstTimingTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val context = ins.targetContext
    private fun host(activity: MainActivity) = MainActivity::class.java.getDeclaredField("desktopHost")
        .apply { isAccessible = true }.get(activity) as MainActivity.DesktopHost

    @Test fun measure() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(context.packageName.endsWith(".burstqa") && args.containsKey("apps"))
        val packages = args.getString("apps")!!.split(",")
        require(packages.distinct().size == packages.size && packages.size in listOf(1, 5))
        val store = DesktopCustomizationStore(context)
        val original = store.load()
        val prefs = context.getSharedPreferences("androiddesktop.onboarding", 0)
        val key = "onboarding_complete_v1"
        val completed = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        try {
            runBurst(store, original, args, packages)
        } finally {
            store.save(original)
            val edit = prefs.edit()
            if (completed == null) edit.remove(key) else edit.putBoolean(key, completed)
            check(edit.commit())
        }
    }

    private fun runBurst(store: DesktopCustomizationStore, original: DesktopCustomization,
                         args: android.os.Bundle, packages: List<String>) {
        store.save(original.copy(displayMode = DesktopDisplayMode.Desktop,
            windowMode = DesktopWindowMode.Freeform, lockLandscape = true, launcherRows = 3, launcherColumns = 5,
            windowChromeStyle = DesktopWindowChromeStyle.TitleBar,
            dockEnabled = args.getString("dock") == "yes",
            bottomBarEnabled = args.getString("dock") != "yes",
            launcherLayoutMode = DesktopLauncherLayoutMode.PagedGrid))
        context.getSharedPreferences("androiddesktop.onboarding", 0).edit()
            .putBoolean("onboarding_complete_v1", true).commit()
        CoreAuthTokenStore(context).ensureToken()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            SystemClock.sleep(3000)
            if (args.getString("pager") == "yes") {
                scenario.onActivity { host(it).toggleLauncher(true) }
                SystemClock.sleep(1500)
                val times = mutableListOf<Long>()
                val listener = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
                    times.add(frame.getMetric(FrameMetrics.TOTAL_DURATION) / 1000)
                }
                scenario.onActivity {
                    Log.i("BurstQA", "pages=" + host(it).launcherPager.adapter!!.itemCount)
                    it.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(it.mainLooper))
                }
                for (direction in listOf("1680 550 260 550", "260 550 1680 550",
                        "1680 550 260 550", "260 550 1680 550")) {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        ins.uiAutomation.executeShellCommand("input -d 0 swipe $direction 480")
                    ).use { it.readBytes() }
                    SystemClock.sleep(450)
                }
                scenario.onActivity {
                    it.window.removeOnFrameMetricsAvailableListener(listener)
                    Log.i("BurstQA", "us=" + times.joinToString(","))
                    host(it).toggleLauncher(false)
                }
                SystemClock.sleep(1000)
            }
            var start = 0L
            scenario.onActivity {
                val h = host(it)
                start = SystemClock.elapsedRealtime()
                Log.i("BurstQA", "start=$start")
                for ((index, pkg) in packages.withIndex()) {
                    h.addWindow(DesktopApp(pkg.substringAfterLast('.'), pkg, "S", "stress", 0),
                        DisplayMode.PrivilegedVirtualDisplay, "stress", true)
                    val left = index % 3 * 636 + 6
                    val top = index / 3 * 410 + 80
                    val bounds = if (packages.size == 1) android.graphics.Rect(450, 120, 1450, 850)
                        else android.graphics.Rect(left, top, left + 625, top + 402)
                    h.niriManager.updateBounds(h.windowApps.keys.last(), bounds)
                }
                h.applyWindowManagementMode()
                Log.i("BurstQA", "submitted=" + (SystemClock.elapsedRealtime() - start))
            }
            val seen = mutableSetOf<Int>()
            while (seen.size < packages.size && SystemClock.elapsedRealtime() - start < 30000) {
                scenario.onActivity {
                    val h = host(it)
                    for ((id, view) in h.embeddedSessions) {
                        if (id !in seen && view.hasConfirmedSurface()) {
                            seen.add(id)
                            val xy = IntArray(2)
                            view.getLocationOnScreen(xy)
                            Log.i("BurstQA", "ready=$id ms=" + (SystemClock.elapsedRealtime() - start) +
                                " rect=" + xy.joinToString() + " size=" + view.width + "x" + view.height)
                        }
                    }
                }
                SystemClock.sleep(16)
            }
            Log.i("BurstQA", "seen=" + seen.size)
            SystemClock.sleep(args.getString("hold")!!.toLong())
            check(seen.size == packages.size)
            if (args.getString("edges") == "yes") {
                scenario.onActivity {
                    val h = host(it)
                    val id = h.windowApps.keys.last()
                    val frame = h.columnViews.getValue(id) as BorderlessDesktopWindow
                    frame.applyWindowPosition(40, 0)
                    check(frame.currentBounds().top == 0)
                    frame.applyWindowPosition(40, h.windowLayer.height)
                    check(frame.currentBounds().bottom == h.windowLayer.height)
                    check(h.windowLayer.height == h.desktopLayer.height)
                    Log.i("BurstQA", "edge=" + frame.currentBounds() + " layer=" + h.windowLayer.height)
                    h.toggleFullscreenWindow(id)
                }
                SystemClock.sleep(1300)
                scenario.onActivity {
                    val h = host(it)
                    val id = h.windowApps.keys.last()
                    val frame = h.columnViews.getValue(id) as BorderlessDesktopWindow
                    check(frame.fullscreen && h.fullscreenFront && frame.contentTopInsetPx() == 0)
                    check(frame.width == h.rootLayer.width && frame.height == h.rootLayer.height)
                    check(h.finderBar?.isShown != true || h.finderBar?.alpha == 0f)
                    Log.i("BurstQA", "full=" + frame.width + "x" + frame.height)
                    h.toggleFullscreenWindow(id)
                }
                SystemClock.sleep(1200)
                scenario.onActivity {
                    val h = host(it)
                    val frame = h.columnViews.getValue(h.windowApps.keys.last()) as BorderlessDesktopWindow
                    check(!h.fullscreenFront && frame.contentTopInsetPx() > 0)
                    check(frame.currentBounds().bottom == h.windowLayer.height)
                    check(h.finderBar?.isShown == true)
                    Log.i("BurstQA", "restored=" + frame.currentBounds())
                }
            }
        }
    }
}
