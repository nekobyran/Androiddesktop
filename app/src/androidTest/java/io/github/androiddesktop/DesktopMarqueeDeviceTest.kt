package io.github.androiddesktop

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DesktopMarqueeDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val hostField = MainActivity::class.java.getDeclaredField("desktopHost").apply { isAccessible = true }
    private val selectionField = DesktopItemHost::class.java.getDeclaredField("selectedIds").apply { isAccessible = true }
    private val output by lazy { File(context.filesDir, "marquee/${System.currentTimeMillis()}").apply { check(mkdirs()) } }

    @Test
    fun longPressBlankDesktopAndDragAcrossTwoIcons() {
        check(context.packageName.endsWith(".fitkeys"))
        val customization = DesktopCustomizationStore(context)
        val original = customization.load()
        val onboarding = context.getSharedPreferences(DesktopOnboardingOverlay.PREFS_NAME, 0)
        val profile = DesktopItemStore.PROFILE_DESKTOP
        val items = context.getSharedPreferences("${DesktopItemStore.PREFS_NAME}.$profile", 0)
        val saved = listOf(onboarding, items).associateWith { it.all.toMap() }
        try {
            customization.save(original.copy(displayMode = DesktopDisplayMode.Desktop))
            check(onboarding.edit().putBoolean(DesktopOnboardingOverlay.KEY_COMPLETE, true).commit())
            check(items.edit().clear().putBoolean(DesktopItemStore.KEY_ADOPTED, true).commit())
            val store = DesktopItemStore(context, profile)
            val ids = setOf(store.addFolder("框选甲", 80, 100), store.addFolder("框选乙", 260, 100))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val path = awaitPath(scenario, ids)
                drag(scenario, path.first, path.second, ids)
            }
        } finally {
            saved.forEach { (prefs, values) -> restore(prefs, values) }
            customization.save(original)
        }
    }

    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        check(editor.commit())
    }

    private fun View.boundsInWindow(): Rect {
        val pos = IntArray(2)
        getLocationInWindow(pos)
        return Rect(pos[0], pos[1], pos[0] + width, pos[1] + height)
    }

    private fun awaitPath(scenario: ActivityScenario<MainActivity>, ids: Set<String>): Pair<Point, Point> {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (SystemClock.uptimeMillis() < deadline) {
            var path: Pair<Point, Point>? = null
            scenario.onActivity { activity ->
                val host = hostField.get(activity) as MainActivity.DesktopHost
                if (!activity.hasWindowFocus() || !host.isDesktopItemHostInitialized) return@onActivity
                val views = host.desktopItemHost.selectionViews().filterValues { it.isShown && it.isLaidOut }
                if (!views.keys.containsAll(ids)) return@onActivity
                val bounds = views.mapValues { it.value.boundsInWindow() }
                val targets = ids.map { bounds.getValue(it) }
                if (targets.any { it.isEmpty } || Rect.intersects(targets[0], targets[1])) return@onActivity
                val area = host.desktopLayer.boundsInWindow()
                val box = Rect(targets.first()).apply { union(targets.last()) }
                val start = listOf(70, 55, 80, 40, 25).flatMap { py ->
                    listOf(75, 60, 85, 40, 20).map { px ->
                        Point(area.left + area.width() * px / 100, area.top + area.height() * py / 100)
                    }
                }.firstOrNull { point ->
                    point.x !in box.left..box.right && point.y !in box.top..box.bottom &&
                        bounds.values.none { it.contains(point.x, point.y) }
                } ?: return@onActivity
                val end = Point(
                    if (start.x > box.right) targets.minOf { it.centerX() } else targets.maxOf { it.centerX() },
                    if (start.y > box.bottom) targets.minOf { it.centerY() } else targets.maxOf { it.centerY() },
                )
                path = start to end
                File(output, "frames.txt").writeText("图标 $bounds\n起点 $start 终点 $end\n")
            }
            path?.let { return it }
            SystemClock.sleep(80)
        }
        error("未找到两个已布局的桌面图标和可用空白起点")
    }

    private fun drag(scenario: ActivityScenario<MainActivity>, start: Point, end: Point, ids: Set<String>) {
        val downTime = SystemClock.uptimeMillis()
        var x = start.x.toFloat()
        var y = start.y.toFloat()
        fun touch(action: Int) {
            scenario.onActivity { activity ->
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    check(activity.dispatchTouchEvent(event)) { "桌面未消费触摸事件 $action" }
                } finally {
                    event.recycle()
                }
            }
        }
        fun frame(name: String): Set<String> {
            var selected = emptySet<String>()
            scenario.onActivity { activity ->
                val host = hostField.get(activity) as MainActivity.DesktopHost
                selected = (selectionField.get(host.desktopItemHost) as Set<*>).filterIsInstance<String>().toSet()
            }
            val elapsed = SystemClock.uptimeMillis() - downTime
            File(output, "frames.txt").appendText("$name ${elapsed}ms ($x, $y) 已选 $selected\n")
            val bitmap = checkNotNull(runner.uiAutomation.takeScreenshot())
            try {
                File(output, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            return selected
        }

        touch(MotionEvent.ACTION_DOWN)
        var released = false
        try {
            assertTrue(frame("01-down").isEmpty())
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 50)
            assertTrue(frame("02-hold").isEmpty())
            for (step in 1..12) {
                x = start.x + (end.x - start.x) * step / 12f
                y = start.y + (end.y - start.y) * step / 12f
                touch(MotionEvent.ACTION_MOVE)
                SystemClock.sleep(32)
                if (step == 6 || step == 10) frame("03-drag-$step")
            }
            val dragging = frame("04-cover")
            touch(MotionEvent.ACTION_UP)
            released = true
            SystemClock.sleep(50)
            val after = frame("05-up")
            assertTrue("拖动时已选 $dragging，预期 $ids", dragging == ids)
            assertTrue("抬手后已选 $after，预期 $ids", after == ids)
        } finally {
            if (!released) touch(MotionEvent.ACTION_CANCEL)
        }
    }
}
