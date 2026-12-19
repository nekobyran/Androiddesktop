package io.github.androiddesktop.files

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.tabs.TabLayout
import androidx.core.content.ContextCompat
import androidx.core.view.doOnPreDraw
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.MotionTokens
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
    private val selectionMode: FileManagerSelectionMode? = null,
) : LinearLayout(activity) {
    private data class Slot(val page: TabPage, var tab: TabLayout.Tab, val label: TextView) {
        val chip: View get() = requireNotNull(tab.customView)
    }
    private sealed class TabPage {
        abstract val view: View
        abstract val title: String
        abstract fun onTabShown()
        abstract fun onTabHidden()
        abstract fun onHostResume()
        abstract fun dispose()
        open val locationPath: String? get() = null
    }
    private inner class FilesTabPage(val panel: FileManagerPanel) : TabPage() {
        override val view: View get() = panel
        override val title: String
            get() = when (panel.locationPath) {
                controller.sharedRoot.absolutePath -> activity.getString(R.string.files_this_device)
                controller.trashRoot.absolutePath -> "回收站"
                else -> File(panel.locationPath).name
            }
        override val locationPath: String get() = panel.locationPath
        override fun onTabShown() = panel.onTabShown()
        override fun onTabHidden() = panel.onTabHidden()
        override fun onHostResume() = panel.onHostResume()
        override fun dispose() = panel.dispose()
    }
    private inner class FolderTabPage(
        val state: DesktopFolderTab,
        val panel: DesktopFolderPanel,
    ) : TabPage() {
        override val view: View get() = panel
        override val title: String get() = state.source.title.ifBlank { "桌面文件夹" }
        override fun onTabShown() = panel.onTabShown()
        override fun onTabHidden() = panel.onTabHidden()
        override fun onHostResume() = panel.onHostResume()
        override fun dispose() {
            if (state.panel === panel) state.panel = null
            panel.dispose()
        }
    }
    private val slots = mutableListOf<Slot>()
    private var activePage: TabPage? = null
    private val strip = TabLayout(activity).apply {
        tabMode = TabLayout.MODE_SCROLLABLE
        tabGravity = TabLayout.GRAVITY_START
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        setSelectedTabIndicatorColor(Material3Tokens.Primary)
        contentDescription = "androiddesktop-files-tabs"
    }
    private val host = FrameLayout(activity)
    private lateinit var tabRow: LinearLayout
    private var shortPickerLayout = false
    private var ultraCompactPickerLayout = false
    var onLocationChanged: ((String) -> Unit)? = null
    private val activeFilesPage: FilesTabPage?
        get() = slots.getOrNull(strip.selectedTabPosition)?.page as? FilesTabPage
    val locationPath: String
        get() = activeFilesPage?.panel?.locationPath ?: controller.sharedRoot.absolutePath

    fun setShortPickerLayout(short: Boolean) {
        if (shortPickerLayout == short) return
        shortPickerLayout = short
        slots.forEach { (it.page as? FilesTabPage)?.panel?.setShortPickerLayout(short) }
    }

    fun setUltraCompactPickerLayout(compact: Boolean) {
        if (selectionMode == null || ultraCompactPickerLayout == compact) return
        ultraCompactPickerLayout = compact
        tabRow.visibility = if (compact) View.GONE else View.VISIBLE
        slots.forEach { (it.page as? FilesTabPage)?.panel?.setUltraCompactPickerLayout(compact) }
    }

    fun openLocation(path: String) {
        activeFilesPage?.panel?.openLocation(path)
    }

    fun receiveDroppedFile(path: String) {
        activeFilesPage?.panel?.receiveDroppedFile(path)
    }

    /** 桌面跨窗口拖放：委托当前标签页按屏幕坐标选择复制/移动目标。 */
    fun receiveDroppedFile(path: String, screenX: Float, screenY: Float) {
        activeFilesPage?.panel?.receiveDroppedFile(path, screenX, screenY)
    }

    /** 外部分发的压缩包在当前标签页内置浏览。 */
    fun openArchive(file: File, initialDirectory: String? = null) {
        val panel = activeFilesPage?.panel ?: return
        if (initialDirectory.isNullOrBlank()) panel.openArchive(file) else panel.openArchive(file, initialDirectory)
    }

    init {
        orientation = VERTICAL
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        tabRow = row
        row.addView(strip, LayoutParams(0, dp(52), 1f))
        row.addView(iconButton(R.drawable.ic_add_24, R.string.files_new_tab) { addTab() }, LayoutParams(dp(48), dp(48)))
        addView(row, LayoutParams(-1, dp(52)))
        addView(host, LayoutParams(-1, 0, 1f))
        strip.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { show(requireNotNull(slots.find { it.tab === tab })) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        addTab(initialTab)
    }

    private fun addTab(transferred: FileTabTransfer? = null) {
        lateinit var slot: Slot
        val transfer = transferred
        val page: TabPage = when {
            transfer?.folder != null -> {
                val state = requireNotNull(transfer.folder)
                val panel = state.panel ?: DesktopFolderPanel(activity, state.source, onMessage) { close(slot) }
                    .also { state.panel = it }
                panel.onBack = { close(slot) }
                FolderTabPage(state, panel)
            }
            transfer?.panel != null -> FilesTabPage(requireNotNull(transfer.panel))
            else -> FilesTabPage(
                FileManagerPanel(activity, controller, dialogHost, onMessage, onOpenFile,
                    initialPath = activeFilesPage?.panel?.locationPath ?: controller.sharedRoot.absolutePath,
                    selectionMode = selectionMode).apply {
                    setShortPickerLayout(shortPickerLayout)
                    setUltraCompactPickerLayout(ultraCompactPickerLayout)
                },
            )
        }
        val tab = strip.newTab()
        val label = TextView(activity).apply {
            textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Material3Tokens.OnSurface)
        }
        slot = Slot(page, tab, label)
        val chip = LinearLayout(activity).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(label, LayoutParams(dp(130), dp(48)))
            addView(iconButton(R.drawable.ic_close_24, R.string.files_close_tab) { close(slot) }, LayoutParams(dp(48), dp(48)))
            isClickable = true
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(24))
            setOnClickListener { slot.tab.select() }
        }
        tab.customView = chip
        slots += slot
        if (page is FilesTabPage) {
            page.panel.onLocationChanged = { path ->
                updateLabel(slot)
                if (slots.getOrNull(strip.selectedTabPosition) === slot) onLocationChanged?.invoke(path)
            }
        }
        updateLabel(slot)
        installDrag(chip, slot)
        strip.addTab(tab, true)
        allowTabOverflow(chip)
    }

    private fun allowTabOverflow(chip: View) {
        (chip.parent as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
        (strip.getChildAt(0) as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
    }

    private fun updateLabel(slot: Slot) {
        val name = slot.page.title
        slot.label.text = name
        slot.tab.contentDescription = activity.getString(R.string.files_tab_title, name)
        slot.tab.customView?.contentDescription = when (val page = slot.page) {
            is FilesTabPage -> "androiddesktop-files-tab-${page.panel.locationPath}"
            is FolderTabPage -> "androiddesktop-desktop-folder-tab-${page.state.source.id}"
        }
    }

    private fun show(slot: Slot) {
        // 标签页内容切换统一 180ms 渐隐，避免整块面板硬跳。
        val page = slot.page
        MaterialSurfaceControls.crossFade(host) {
            activePage?.onTabHidden()
            val target = page.view
            (target.parent as? ViewGroup)?.removeView(target)
            host.removeAllViews()
            host.addView(target, FrameLayout.LayoutParams(-1, -1))
            activePage = page
            page.onTabShown()
        }
        page.locationPath?.let { onLocationChanged?.invoke(it) }
    }

    private fun close(slot: Slot) {
        val last = slots.size == 1
        remove(slot, dispose = true)
        if (last) onCloseWindow()
    }

    private fun detach(slot: Slot, origin: RectF?) {
        val last = slots.size == 1
        val page = slot.page
        AppMotion.cancel(host)
        (page.view.parent as? ViewGroup)?.removeView(page.view)
        if (activePage === page) {
            activePage = null
            host.removeAllViews()
        }
        val transfer = when (page) {
            is FilesTabPage -> FileTabTransfer(page.panel, origin)
            is FolderTabPage -> {
                page.state.panel = page.panel
                FileTabTransfer(page.state, origin)
            }
        }
        remove(slot, dispose = false)
        onDetachTab(transfer)
        if (last) onCloseWindow()
    }

    private fun remove(slot: Slot, dispose: Boolean) {
        // Remove the Material tab before deleting its Slot: selection callbacks still need its peer.
        strip.removeTab(slot.tab)
        slots.remove(slot)
        if (activePage === slot.page) {
            activePage = null
            host.removeAllViews()
        }
        if (dispose) slot.page.dispose()
        if (slots.isEmpty()) host.removeAllViews()
    }

    private fun installDrag(view: View, slot: Slot) {
        var downRawX = 0f
        var downRawY = 0f
        var originLeft = 0
        var activeId = -1
        var unit = 0f
        var targetIndex = 0
        var dragging = false
        var dragArmed = false
        val armDrag = Runnable {
            dragArmed = true
            view.parent?.requestDisallowInterceptTouchEvent(true)
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (event.pointerCount > 1) return@setOnTouchListener false
                    activeId = event.getPointerId(0)
                    downRawX = event.rawX; downRawY = event.rawY; dragging = false
                    originLeft = target.left + target.translationX.roundToInt()
                    unit = (target.parent as View).width.toFloat()
                    targetIndex = slots.indexOf(slot)
                    target.animate().cancel()
                    dragArmed = event.isFromSource(InputDevice.SOURCE_MOUSE)
                    target.parent?.requestDisallowInterceptTouchEvent(dragArmed)
                    target.removeCallbacks(armDrag)
                    if (!dragArmed) target.postDelayed(armDrag, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val index = event.findPointerIndex(activeId)
                    if (index < 0) return@setOnTouchListener true
                    val rawX = event.getX(index) + event.rawX - event.x; val rawY = event.getY(index) + event.rawY - event.y
                    val dx = rawX - downRawX; val dy = rawY - downRawY
                    if (!dragArmed) {
                        if (abs(dy) > slop && abs(dy) > abs(dx)) {
                            dragArmed = true
                            target.removeCallbacks(armDrag)
                            target.parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            if (abs(dx) > slop) target.removeCallbacks(armDrag)
                            return@setOnTouchListener true
                        }
                    }
                    if (!dragging && abs(dx) <= slop && abs(dy) <= slop) return@setOnTouchListener true
                    dragging = true
                    // World-left stays anchored: captured layout-left + raw delta minus the chip's current layout-left.
                    target.translationX = originLeft + dx - target.left
                    target.translationY = dy
                    target.alpha = 0.82f
                    targetIndex = (slots.indexOf(slot) + (target.translationX / unit).roundToInt()).coerceIn(0, slots.lastIndex)
                    previewNeighbors(slot, targetIndex)
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> true
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) != activeId) return@setOnTouchListener true
                    activeId = -1
                    target.removeCallbacks(armDrag)
                    clearVisuals(slot)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.removeCallbacks(armDrag)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    if (activeId < 0) return@setOnTouchListener true
                    activeId = -1
                    val dx = target.translationX; val dy = target.translationY
                    if (!dragging) {
                        clearVisuals(slot)
                        target.performClick()
                        return@setOnTouchListener true
                    }
                    if (selectionMode == null && abs(dy) > dp(52) && abs(dy) > abs(dx) * 0.65f) {
                        val origin = chipScreenRect(slot)
                        settleNeighbors()
                        detach(slot, origin)
                    } else {
                        commitOrder(slot, targetIndex)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    target.removeCallbacks(armDrag)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    activeId = -1
                    // Nothing is reordered during the drag, so cancellation only restores the visuals.
                    clearVisuals(slot)
                    true
                }
                else -> false
            }
        }
    }

    /** Live pre-arrange: neighbours between the dragged chip and its slot surrender with a short slide. */
    private fun previewNeighbors(slot: Slot, targetIndex: Int) {
        val from = slots.indexOf(slot)
        val unit = (slot.chip.parent as View).width.toFloat()
        slots.forEachIndexed { index, current ->
            if (current === slot) return@forEachIndexed
            val shift = when {
                from < targetIndex && index in (from + 1)..targetIndex -> -unit
                from > targetIndex && index in targetIndex until from -> unit
                else -> 0f
            }
            val chip = current.chip
            if (chip.translationX != shift) {
                AppMotion.cancel(chip)
                if (AppMotion.reducedMotion(activity)) chip.translationX = shift
                else chip.animate().translationX(shift).setDuration(AppMotion.duration(activity, 140))
                    .setInterpolator(MotionTokens.EaseOut).start()
            }
        }
    }

    private fun settleNeighbors() { slots.forEach { AppMotion.cancel(it.chip); it.chip.translationX = 0f } }

    private fun clearVisuals(slot: Slot) {
        slots.forEach { current ->
            val chip = current.chip
            AppMotion.cancel(chip)
            if (AppMotion.reducedMotion(activity)) { chip.translationX = 0f; chip.translationY = 0f; chip.alpha = 1f }
            else chip.animate().translationX(0f).translationY(0f).alpha(1f)
                .setDuration(AppMotion.duration(activity, 140)).setInterpolator(MotionTokens.EaseOut).start()
        }
    }

    /** Single commit: rebuild Material tab metadata once, then FLIP every chip from its real screen position. */
    private fun commitOrder(slot: Slot, to: Int) {
        val from = slots.indexOf(slot)
        if (from < 0) return
        val target = to.coerceIn(0, slots.lastIndex)
        val before = LinkedHashMap<Slot, RectF>()
        slots.forEach { current -> chipScreenRect(current)?.let { before[current] = it } }
        if (from != target) {
            val reordered = slots.toMutableList().apply { removeAt(from); add(target, slot) }
            val chips = reordered.map { it.chip }
            strip.removeAllTabs()
            slots.clear()
            reordered.forEachIndexed { index, current ->
                val tab = strip.newTab()
                current.tab = tab
                tab.customView = chips[index]
                slots += current
                updateLabel(current)
                strip.addTab(tab, false)
                allowTabOverflow(chips[index])
            }
        }
        slot.tab.select()
        // Pre-draw: new layout is complete and nothing has drawn yet, so each chip can offset from its real
        // old screen rect to its new one in a single pre-draw pass before animating home.
        slots.forEach { it.chip.translationX = 0f; it.chip.translationY = 0f }
        strip.doOnPreDraw {
            val reduced = AppMotion.reducedMotion(activity)
            slots.forEach { current ->
                val chip = current.chip
                val old = before[current]
                val now = chipScreenRect(current)
                AppMotion.cancel(chip)
                chip.alpha = 1f
                if (reduced || old == null || now == null) return@forEach
                chip.translationX = old.centerX() - now.centerX()
                chip.translationY = old.centerY() - now.centerY()
                chip.animate().translationX(0f).translationY(0f)
                    .setDuration(AppMotion.duration(activity, 180)).setInterpolator(MotionTokens.EaseOut).start()
            }
        }
    }

    /** World rect of a chip, derived from the strip origin plus layout offset and live translation. */
    private fun chipScreenRect(slot: Slot): RectF? {
        val chip = slot.tab.customView ?: return null
        if (chip.width == 0 || chip.height == 0) return null
        val origin = IntArray(2).also(chip::getLocationOnScreen)
        return RectF(origin[0].toFloat(), origin[1].toFloat(),
            (origin[0] + chip.width).toFloat(), (origin[1] + chip.height).toFloat())
    }

    fun onHostResume() { slots.getOrNull(strip.selectedTabPosition)?.page?.onHostResume() }
    fun updateInactiveDisplayMetrics(previous: android.util.DisplayMetrics, current: android.util.DisplayMetrics) {
        slots.filter { it.page.view.parent == null }.forEach { io.github.androiddesktop.UiDpiUpdater.update(it.page.view, previous, current) }
    }
    fun dispose() {
        AppMotion.cancel(host)
        slots.forEach { it.page.dispose() }
        activePage = null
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

    /** 新建标签 / 关闭标签统一走 48dp 圆形纯图标按钮，与文件管理工具条同一视觉语言。 */
    private fun iconButton(iconRes: Int, description: Int, action: () -> Unit): View =
        DesktopCapsuleControls.capsuleButton(
            context = activity,
            iconRes = iconRes,
            description = activity.getString(description),
            heightPx = dp(48),
            contentColor = Material3Tokens.OnSurfaceVariant,
            widthRatio = 1f,
            filled = false,
            onClick = { action() },
        ).apply {
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = activity.getString(description)
        }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

class FileTabTransfer private constructor(
    internal val panel: FileManagerPanel?,
    internal val folder: DesktopFolderTab?,
    /** Screen rect the chip occupied when the user released it; null for keyboard/programmatic handoff. */
    val launchOriginRect: RectF?,
) {
    internal constructor(panel: FileManagerPanel, launchOriginRect: RectF? = null) :
        this(panel, null, launchOriginRect)

    internal constructor(folder: DesktopFolderTab, launchOriginRect: RectF? = null) :
        this(null, folder, launchOriginRect)
}
