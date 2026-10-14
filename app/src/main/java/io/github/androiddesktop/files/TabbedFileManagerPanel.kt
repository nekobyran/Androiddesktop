package io.github.androiddesktop.files

import android.app.Activity
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Local UI ownership: one mounted directory view per tab, reparented on window detachment. */
class TabbedFileManagerPanel(
    private val activity: Activity,
    private val controller: AndroidFileManagerController,
    private val dialogHost: DesktopMaterialDialogHost,
    initialTab: FileTabTransfer? = null,
    private val onDetachTab: (FileTabTransfer) -> Unit,
    private val onCloseWindow: () -> Unit,
    private val onMessage: (String) -> Unit,
    private val onOpenFile: (File, String, Boolean) -> Unit,
) : LinearLayout(activity) {
    private data class Slot(val panel: FileManagerPanel, var tab: TabLayout.Tab, val label: TextView)
    private val slots = mutableListOf<Slot>()
    private val strip = TabLayout(activity).apply {
        tabMode = TabLayout.MODE_SCROLLABLE
        tabGravity = TabLayout.GRAVITY_START
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        setSelectedTabIndicatorColor(Material3Tokens.Primary)
        contentDescription = "androiddesktop-files-tabs"
    }
    private val host = FrameLayout(activity)

    init {
        orientation = VERTICAL
        val row = LinearLayout(activity).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(strip, LayoutParams(0, dp(52), 1f))
        row.addView(button("＋", R.string.files_new_tab) { addTab() }, LayoutParams(dp(48), dp(48)))
        addView(row, LayoutParams(-1, dp(52)))
        addView(host, LayoutParams(-1, 0, 1f))
        strip.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { show(requireNotNull(slots.find { it.tab === tab })) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        addTab(initialTab?.panel)
    }

    private fun addTab(transferred: FileManagerPanel? = null) {
        val panel = transferred ?: FileManagerPanel(activity, controller, dialogHost, onMessage, onOpenFile,
            initialPath = slots.getOrNull(strip.selectedTabPosition)?.panel?.locationPath ?: controller.sharedRoot.absolutePath)
        val tab = strip.newTab()
        val label = TextView(activity).apply {
            textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Material3Tokens.OnSurface)
        }
        val slot = Slot(panel, tab, label)
        val chip = LinearLayout(activity).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(label, LayoutParams(dp(130), dp(48)))
            addView(button("×", R.string.files_close_tab) { close(slot) }, LayoutParams(dp(48), dp(48)))
            isClickable = true
        }
        tab.customView = chip
        slots += slot
        panel.onLocationChanged = { updateLabel(slot, it) }
        updateLabel(slot, panel.locationPath)
        installDrag(chip, slot)
        strip.addTab(tab, true)
    }

    private fun updateLabel(slot: Slot, path: String) {
        val name = if (path == controller.sharedRoot.absolutePath) activity.getString(R.string.files_this_device) else File(path).name
        slot.label.text = name
        slot.tab.contentDescription = activity.getString(R.string.files_tab_title, name)
        slot.tab.customView?.contentDescription = "androiddesktop-files-tab-$path"
    }

    private fun show(slot: Slot) {
        if (slot.panel.parent === host) return
        host.removeAllViews()
        (slot.panel.parent as? ViewGroup)?.removeView(slot.panel)
        host.addView(slot.panel, FrameLayout.LayoutParams(-1, -1))
    }

    private fun close(slot: Slot) {
        val last = slots.size == 1
        remove(slot, dispose = true)
        if (last) onCloseWindow()
    }

    private fun detach(slot: Slot) {
        val last = slots.size == 1
        (slot.panel.parent as? ViewGroup)?.removeView(slot.panel)
        remove(slot, dispose = false)
        onDetachTab(FileTabTransfer(slot.panel))
        if (last) onCloseWindow()
    }

    private fun remove(slot: Slot, dispose: Boolean) {
        // Remove the Material tab before deleting its Slot: selection callbacks still need its peer.
        strip.removeTab(slot.tab)
        slots.remove(slot)
        if (dispose) slot.panel.dispose()
        if (slots.isEmpty()) host.removeAllViews()
    }

    private fun installDrag(view: View, slot: Slot) {
        var startX = 0f
        var startY = 0f
        var dragging = false
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX; startY = event.rawY; dragging = false
                    target.animate().cancel()
                    target.parent.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX; val dy = event.rawY - startY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true; target.translationX = dx; target.translationY = dy
                        target.alpha = 0.78f
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.parent.requestDisallowInterceptTouchEvent(false)
                    val dx = event.rawX - startX; val dy = event.rawY - startY
                    target.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(AppMotion.duration(activity, 140)).start()
                    if (dragging && abs(dy) > dp(52) && abs(dy) > abs(dx) * 0.65f) detach(slot)
                    else if (dragging) reorder(slot, dx)
                    else { slot.tab.select(); target.performClick() }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.parent.requestDisallowInterceptTouchEvent(false)
                    target.animate().translationX(0f).translationY(0f).alpha(1f).setDuration(AppMotion.duration(activity, 140)).start()
                    true
                }
                else -> false
            }
        }
    }

    private fun reorder(slot: Slot, dx: Float) {
        val from = slots.indexOf(slot)
        val to = (from + (dx / dp(210)).roundToInt()).coerceIn(0, slots.lastIndex)
        if (from == to) return
        val reordered = slots.toMutableList().apply { removeAt(from); add(to, slot) }
        val chips = reordered.map { requireNotNull(it.tab.customView) }
        // Material tabs own their index; rebuild only tab metadata, preserving every directory view.
        strip.removeAllTabs()
        slots.clear()
        reordered.forEachIndexed { index, current ->
            val tab = strip.newTab()
            val chip = chips[index]
            current.tab = tab
            tab.customView = chip
            slots += current
            updateLabel(current, current.panel.locationPath)
            strip.addTab(tab, false)
        }
        slot.tab.select()
    }

    fun onHostResume() { slots.getOrNull(strip.selectedTabPosition)?.panel?.onHostResume() }
    fun updateInactiveDisplayMetrics(previous: android.util.DisplayMetrics, current: android.util.DisplayMetrics) {
        slots.filter { it.panel.parent == null }.forEach { io.github.androiddesktop.UiDpiUpdater.update(it.panel, previous, current) }
    }
    fun dispose() {
        slots.forEach { it.panel.dispose() }
        slots.clear(); host.removeAllViews(); strip.removeAllTabs()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_T -> { addTab(); return true }
                KeyEvent.KEYCODE_W -> { slots.getOrNull(strip.selectedTabPosition)?.let(::close); return true }
                KeyEvent.KEYCODE_TAB -> {
                    strip.getTabAt(Math.floorMod(strip.selectedTabPosition + if (event.isShiftPressed) -1 else 1, slots.size))?.select()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun button(textValue: String, description: Int, action: () -> Unit) = MaterialButton(activity).apply {
        text = textValue; contentDescription = activity.getString(description); isAllCaps = false
        minWidth = 0; minimumWidth = 0; insetTop = 0; insetBottom = 0
        setPadding(0, 0, 0, 0); cornerRadius = dp(24); setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

class FileTabTransfer internal constructor(internal val panel: FileManagerPanel)
