package io.github.androiddesktop

import android.content.SharedPreferences
import android.graphics.Rect
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.lang.ref.WeakReference
import java.util.WeakHashMap

data class PointerFocusOptions(
    val enabled: Boolean = false,
    val limited: Boolean = false,
    val percent: Int = 0,
) {
    fun write(editor: SharedPreferences.Editor) {
        editor.putBoolean("focus_follows_mouse", enabled)
            .putBoolean("pointer_limit_scroll", limited)
            .putInt("pointer_scroll_percent", percent)
    }

    companion object {
        fun read(prefs: SharedPreferences) = PointerFocusOptions(
            prefs.getBoolean("focus_follows_mouse", false),
            prefs.getBoolean("pointer_limit_scroll", false),
            prefs.getInt("pointer_scroll_percent", 0).coerceIn(0, 100),
        )
    }
}

internal fun DesktopSettingsPanel.addPointerFocusSettings(parent: LinearLayout, options: PointerFocusOptions) {
    parent.addView(sectionHeader(ui("指针与焦点")))
    parent.addView(toggleRow(ui("焦点跟随鼠标"), ui("指针移入窗口时切换焦点，保持浮窗叠放顺序。"),
        options.enabled, false) { enabled ->
        update { copy(pointerFocus = pointerFocus.copy(enabled = enabled)) }
    })
    parent.addView(toggleRow(ui("限制自动滚动"), ui("按工作区宽度限制切换焦点所需的滚动距离。设为 0% 时只聚焦无需滚动的窗口。"),
        options.limited, false) { limited ->
        update { copy(pointerFocus = pointerFocus.copy(limited = limited)) }
    })
    parent.addView(sliderRow(ui("最大滚动距离"), options.percent, 0, 100, "%", 0) { percent ->
        update { copy(pointerFocus = pointerFocus.copy(percent = percent)) }
    })
}

/** The actual dispatch target determines the new window. Re-hit-test the previous
 * location against today's geometry so sliding windows don't chase a stationary mouse. */
internal class NiriPointerFocus {
    private val location = IntArray(2)
    private val bounds = Rect()
    private var previousX = Float.NaN
    private var previousY = Float.NaN
    private var collecting = false
    private var candidate: BorderlessDesktopWindow? = null
    private val lastInput = WeakHashMap<View, WeakReference<View>>()
    var unraised: Int? = null

    fun offer(frame: BorderlessDesktopWindow): Boolean {
        if (!collecting) return false
        if (candidate == null) candidate = frame
        return true
    }

    fun reset() {
        previousX = Float.NaN
        previousY = Float.NaN
        collecting = false
        candidate = null
    }

    fun begin(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            reset()
            return false
        }
        if (event.actionMasked != MotionEvent.ACTION_HOVER_MOVE &&
            event.actionMasked != MotionEvent.ACTION_HOVER_ENTER) return false
        if (event.buttonState != 0 || event.pointerCount != 1) return false
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) && !event.isFromSource(InputDevice.SOURCE_TOUCHPAD) &&
            !event.isFromSource(InputDevice.SOURCE_STYLUS)) return false
        candidate = null
        collecting = true
        return true
    }

    private fun hit(layer: ViewGroup, x: Float, y: Float): View? {
        var top: View? = null
        for (i in layer.childCount - 1 downTo 0) {
            val child = layer.getChildAt(i)
            if (child !is BorderlessDesktopWindow && child !is NiriTabIndicator) continue
            if (child.visibility != View.VISIBLE || child.alpha <= 0f) continue
            if (top != null && top.z >= child.z) continue
            if (child.getGlobalVisibleRect(bounds) && x >= bounds.left && x < bounds.right &&
                y >= bounds.top && y < bounds.bottom) top = child
        }
        return top
    }

    fun finish(host: MainActivity.DesktopHost, event: MotionEvent) = with(host) {
        collecting = false
        val frame = candidate
        candidate = null
        val x = event.rawX
        val y = event.rawY
        val oldX = previousX
        val oldY = previousY
        previousX = x
        previousY = y
        if (frame == null || x == oldX && y == oldY) return@with
        val id = frame.windowId
        val spaces = windowManagementState.spaces
        if (!workspaceStarted || !isNiriManagerInitialized || !isWindowLayerInitialized ||
            !hostActivity.hasWindowFocus() || hasDismissibleDesktopOverlay() || KotlinDesignActionMenu.isOpen ||
            spaces.swipe.inProgress || tileDrag.active || spaces.space(id) != spaces.current || id in spaces.hidden ||
            id in minimizedWindowIds || id in closingWindowIds || id in windowManagementState.fullscreenTransitions ||
            columnViews[id] !== frame || niriManager.isFocused(id)) return@with
        if (windowApps.any { (key, app) ->
            app.packageName.startsWith(internalDialogPackagePrefix) && columnViews[key]?.isShown == true
        }) return@with
        windowLayer.rootView.getLocationOnScreen(location)
        if (hit(windowLayer, x - location[0], y - location[1]) !== frame) return@with
        if (oldX.isFinite() && hit(windowLayer, oldX - location[0], oldY - location[1]) === frame) return@with
        val options = customization.pointerFocus
        val previous = columnViews[niriManager.snapshot().focusedWindowId]
        val next = niriManager.focusFromPointer(id, options.percent.takeIf { options.limited }) ?: return@with
        previous?.findFocus()?.let { lastInput[previous] = WeakReference(it) }
        unraised = id
        applyWorkspaceState(next)
        if (previous?.hasFocus() == true) {
            val remembered = lastInput[frame]?.get()
            if (remembered?.isShown != true || !remembered.requestFocus()) {
                frame.isFocusableInTouchMode = true
                frame.requestFocus()
            }
        }
    }
}
