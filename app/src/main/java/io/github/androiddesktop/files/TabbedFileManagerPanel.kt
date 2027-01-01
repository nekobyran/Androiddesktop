package io.github.androiddesktop.files

import io.github.androiddesktop.focusColumn
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.RectF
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
import android.widget.ImageView
import com.google.android.material.tabs.TabLayout
import androidx.core.view.doOnPreDraw
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.KotlinDesignActionMenu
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
    private val inlineExtensions: Set<String> = emptySet(),
    private val splitHost: TabbedFileManagerPanel? = null,
) : LinearLayout(activity), BuiltinDisplayTarget {
    private var displayMode = GlobalUiScale.mode(context)
    private val mobile get() = displayMode == DesktopDisplayMode.Android

    private data class Slot(val page: TabPage, var tab: TabLayout.Tab, val label: TextView, val icon: ImageView) {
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
                controller.aswDriveRoot.absolutePath -> "ASW C 盘"
                else -> controller.locations.firstOrNull { it.path == panel.locationPath }?.label
                    ?: File(panel.locationPath).name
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
    private var backdrop: ((io.github.androiddesktop.PanelAppearance) -> FileWindowStyle)? = null
    private var windowStyle: FileWindowStyle? = null

    internal fun installBackdrop(
        style: io.github.androiddesktop.PanelAppearance,
        apply: (io.github.androiddesktop.PanelAppearance) -> FileWindowStyle,
    ) {
        backdrop = apply
        applyBackdrop(style)
    }

    internal fun applyBackdrop(style: io.github.androiddesktop.PanelAppearance) {
        backdrop?.invoke(style)?.let(::applyWindowStyle)
    }

    private fun applyWindowStyle(colors: FileWindowStyle) {
        windowStyle = colors
        second?.applyWindowStyle(colors)
        setBackgroundColor(colors.outer)
        tabRow.translucent = colors.translucent
        tabRow.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        strip.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        slots.forEach { applyStyle(it.page, colors) }
    }

    private fun applyStyle(page: TabPage, style: FileWindowStyle) {
        when (page) {
            is FilesTabPage -> page.panel.applyFileStyle(style)
            is FolderTabPage -> page.panel.background = style.panel(style.content)
        }
    }

    private val slots = mutableListOf<Slot>()
    private var pageAlpha = 255

    internal fun setPageBackgroundAlpha(alpha: Int) {
        pageAlpha = alpha
        slots.forEach { it.page.view.background?.alpha = alpha }
    }
    private val closedDirectories = ArrayDeque<String>()
    private var activePage: TabPage? = null
    private val tabRow = FileTabStrip(activity) { addTab() }
    private val strip = tabRow.tabs
    private val host = FrameLayout(activity)
    private val primary = LinearLayout(activity).apply { orientation = VERTICAL }
    private var second: TabbedFileManagerPanel? = null
    private var focusRight = false
    internal val splitVisible get() = second != null
    private val divider = View(activity).apply { setBackgroundColor(Material3Tokens.OutlineVariant) }

    internal fun paneAt(x: Int, y: Int): TabbedFileManagerPanel {
        val peer = second ?: return this
        val rect = android.graphics.Rect()
        return if (peer.getGlobalVisibleRect(rect) && rect.contains(x, y)) peer else this
    }

    internal fun fileAt(x: Int, y: Int) = paneAt(x, y).activeFilesPage?.panel

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && second != null) {
            focusRight = event.x >= requireNotNull(second).left
        }
        return super.dispatchTouchEvent(event)
    }

    internal fun applySplitPreference(enabled: Boolean) {
        if (splitHost != null || selectionMode != null || !mobile) return
        if (enabled && second == null) openSplit()
        else if (!enabled && second != null) joinSplit()
    }

    private fun openSplit(initial: FileTabTransfer? = null): TabbedFileManagerPanel {
        second?.let { return it }
        val panel = TabbedFileManagerPanel(activity, controller, dialogHost,
            initial ?: FileTabTransfer(locationPath), onDetachTab, ::closeSplit,
            onMessage, onOpenFile, inlineExtensions = inlineExtensions, splitHost = this)
        second = panel
        panel.contentDescription = "文件右栏"
        panel.applyBuiltinMode(displayMode)
        windowStyle?.let(panel::applyWindowStyle)
        addView(divider, LayoutParams(dp(1).coerceAtLeast(1), -1))
        addView(panel, LayoutParams(0, -1, 1f))
        return panel
    }

    private fun closeSplit() {
        val peer = second ?: return
        second = null
        focusRight = false
        removeView(peer)
        removeView(divider)
        peer.dispose()
    }

    private fun joinSplit() {
        val peer = second ?: return
        peer.slots.toList().forEach { peer.detach(it, null, receiver = this) }
        closeSplit()
    }

    private fun splitHere(slot: Slot) {
        val root = splitHost ?: this
        if (this !== root) {
            detach(slot, null, receiver = root)
            return
        }
        if (slots.size == 1) addTab(directory = locationPath)
        val peer = second
        if (peer != null) detach(slot, null, receiver = peer)
        else detach(slot, null, split = true)
    }

    private fun splitZone(x: Float, y: Float): Boolean {
        if (mobile || selectionMode != null) return false
        val rect = android.graphics.Rect()
        if (!primary.getGlobalVisibleRect(rect) || !rect.contains(x.toInt(), y.toInt())) return false
        return y >= rect.bottom - minOf(dp(92), rect.height() / 4)
    }

    private var shortPickerLayout = false
    private var ultraCompactPickerLayout = false
    var onLocationChanged: ((String) -> Unit)? = null
    private val activeFilesPage: FilesTabPage?
        get() = slots.getOrNull(strip.selectedTabPosition)?.page as? FilesTabPage
    val locationPath: String
        get() = activeFilesPage?.panel?.locationPath ?: controller.sharedRoot.absolutePath

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val wasMobile = mobile
        displayMode = mode
        second?.applyBuiltinMode(mode)
        if (wasMobile != mobile && splitHost == null) {
            if (mobile) applySplitPreference(io.github.androiddesktop.DesktopCustomizationStore(activity).load().mobileFileSplit)
            else if (second != null) joinSplit()
        }
        updateTabVisibility()
        slots.forEach { (it.page as? FilesTabPage)?.panel?.applyBuiltinMode(mode) }
        windowStyle?.let { style -> slots.forEach { applyStyle(it.page, style) } }
        updatePhoneFolders()
    }

    private fun updatePhoneFolders() {
        if (!mobile) return
        val current = activeFilesPage ?: return
        val folders = slots.filter { it.page is FilesTabPage }
        current.panel.showFolderTabs(folders.map { it.page.title }, folders.indexOfFirst { it.page === current }) {
            folders[it].tab.select()
        }
    }

    private fun updateTabVisibility() {
        tabRow.visibility = if (mobile || ultraCompactPickerLayout) View.GONE else View.VISIBLE
    }

    override fun handleMobileBack(): Boolean =
        mobile && (if (focusRight) second?.activeFilesPage else activeFilesPage)?.panel?.handleMobileBack() == true

    fun setShortPickerLayout(short: Boolean) {
        if (shortPickerLayout == short) return
        shortPickerLayout = short
        slots.forEach { (it.page as? FilesTabPage)?.panel?.setShortPickerLayout(short) }
    }

    fun setUltraCompactPickerLayout(compact: Boolean) {
        if (selectionMode == null || ultraCompactPickerLayout == compact) return
        ultraCompactPickerLayout = compact
        updateTabVisibility()
        slots.forEach { (it.page as? FilesTabPage)?.panel?.setUltraCompactPickerLayout(compact) }
    }

    internal fun containsDirectory(path: String) = slots.any { it.page.locationPath == path }

    internal fun openOrSelectDirectory(path: String) {
        val slot = slots.firstOrNull { it.page.locationPath == path }
        if (slot == null) {
            addTab(directory = path)
        } else {
            slot.tab.select()
            openLocation(path)
        }
    }

    fun openLocation(path: String) {
        activeFilesPage?.panel?.openLocation(path)
    }

    internal fun hitsDirectory(x: Int, y: Int): Boolean {
        val page = fileAt(x, y) ?: return false
        return page.dropDestinationAt(x.toFloat(), y.toFloat()) != page.locationPath
    }

    internal val activeDesktopFolderId get() = (activePage as? FolderTabPage)?.state?.source?.id

    internal fun desktopFolderAt(x: Int, y: Int) = (activePage as? FolderTabPage)
        ?.takeIf { it.panel.acceptsShortcutAt(x, y) }?.state?.source?.id

    internal fun folderChildAt(x: Int, y: Int) = (activePage as? FolderTabPage)?.panel?.childAtScreen(x, y)

    internal fun refreshDesktopFolder() {
        (activePage as? FolderTabPage)?.panel?.refresh()
        second?.refreshDesktopFolder()
    }

    fun receiveDroppedFile(path: String) {
        activeFilesPage?.panel?.receiveDroppedFile(path)
    }

    /** 桌面跨窗口拖放：委托当前标签页按屏幕坐标选择复制/移动目标。 */
    fun receiveDroppedFile(path: String, screenX: Float, screenY: Float, onMoved: ((String) -> Unit)? = null) {
        fileAt(screenX.toInt(), screenY.toInt())?.receiveDroppedFile(path, screenX, screenY, onMoved)
    }



    init {
        orientation = HORIZONTAL
        isBaselineAligned = false
        updateTabVisibility()
        primary.addView(tabRow, LayoutParams(-1, tabRow.rowHeight))
        primary.addView(host, LayoutParams(-1, 0, 1f))
        addView(primary, LayoutParams(0, -1, 1f))
        strip.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { show(requireNotNull(slots.find { it.tab === tab })) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        addTab(initialTab)
        if (mobile && splitHost == null && selectionMode == null) {
            applySplitPreference(io.github.androiddesktop.DesktopCustomizationStore(activity).load().mobileFileSplit)
        }
    }

    private fun addTab(transferred: FileTabTransfer? = null, directory: String? = null) {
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
                    initialPath = transfer?.directory ?: directory ?: activeFilesPage?.panel?.locationPath?.takeIf { selectionMode != null }
                        ?: controller.sharedRoot.absolutePath,
                    selectionMode = selectionMode, inlineExtensions = inlineExtensions).apply {
                    setShortPickerLayout(shortPickerLayout)
                    setUltraCompactPickerLayout(ultraCompactPickerLayout)
                },
            )
        }
        if (page is FilesTabPage) page.panel.applyBuiltinMode(displayMode)
        windowStyle?.let { applyStyle(page, it) }
        val tab = strip.newTab()
        val label = TextView(activity).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Material3Tokens.OnSurface)
        }
        val icon = ImageView(activity).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        slot = Slot(page, tab, label, icon)
        val chip = tabRow.chip(icon, label) { close(slot) }.apply {
            setOnClickListener { slot.tab.select() }
            setOnContextClickListener {
                tabMenu(slot)
                true
            }
        }
        tab.customView = chip
        page.view.background?.alpha = pageAlpha
        slots += slot
        if (page is FilesTabPage) {
            page.panel.onOpenDirectoryTab = { path -> addTab(directory = path) }
            page.panel.onLocationChanged = { path ->
                updateLabel(slot)
                updatePhoneFolders()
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
        androidx.appcompat.widget.TooltipCompat.setTooltipText(slot.chip, slot.page.locationPath ?: name)
        slot.icon.setImageResource(if (slot.page.locationPath == controller.trashRoot.absolutePath) R.drawable.ic_delete_24 else R.drawable.ic_folder_24)
        syncTabColor(slot, strip.selectedTabPosition == slots.indexOf(slot))
        slot.tab.contentDescription = activity.getString(R.string.files_tab_title, name)
        slot.tab.customView?.contentDescription = when (val page = slot.page) {
            is FilesTabPage -> "androiddesktop-files-tab-${page.panel.locationPath}"
            is FolderTabPage -> "androiddesktop-desktop-folder-tab-${page.state.source.id}"
        }
    }

    private fun syncTabColor(slot: Slot, active: Boolean) {
        val foreground = if (active) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant
        slot.tab.customView?.isActivated = active
        slot.icon.imageTintList = ColorStateList.valueOf(if (active) Material3Tokens.Primary else foreground)
        slot.label.setTextColor(foreground)
    }

    private fun show(slot: Slot) {
        slots.forEach { syncTabColor(it, it === slot) }
        val page = slot.page
        MaterialSurfaceControls.crossFade(host) {
            activePage?.onTabHidden()
            val target = page.view
            (target.parent as? ViewGroup)?.removeView(target)
            host.removeAllViews()
            host.addView(target, FrameLayout.LayoutParams(-1, -1))
            activePage = page
            page.onTabShown()
            updatePhoneFolders()
        }
        page.locationPath?.let { onLocationChanged?.invoke(it) }
    }

    private fun tabMenu(slot: Slot) {
        val index = slots.indexOf(slot)
        val path = slot.page.locationPath
        val entries = buildList {
            add(KotlinDesignActionMenu.Item(1, activity.getString(R.string.files_new_tab),
                iconRes = R.drawable.ic_add_24, shortcut = "Ctrl+T") { addTab() })
            if (path != null) add(KotlinDesignActionMenu.Item(2, activity.getString(R.string.files_tab_duplicate),
                iconRes = R.drawable.ic_copy_24, shortcut = "Ctrl+Shift+K") { addTab(directory = path) })
            add(KotlinDesignActionMenu.Item(8, activity.getString(R.string.files_tab_restore),
                iconRes = R.drawable.ic_restore_24, enabled = closedDirectories.isNotEmpty(),
                shortcut = "Ctrl+Shift+T") { restoreDirectory() })
            if (selectionMode == null) {
                val label = if (splitHost == null) "移到右栏" else "移到左栏"
                add(KotlinDesignActionMenu.Item(23, label, iconRes = R.drawable.ic_view_grid_24) { splitHere(slot) })
                if (splitHost != null || second != null) {
                    add(KotlinDesignActionMenu.Item(24, "合并双栏", iconRes = R.drawable.ic_view_list_24) {
                        (splitHost ?: this@TabbedFileManagerPanel).joinSplit()
                    })
                }
            }
            if (selectionMode == null) add(KotlinDesignActionMenu.Item(3, activity.getString(R.string.files_tab_detach),
                iconRes = R.drawable.ic_open_24) { detach(slot, chipScreenRect(slot)) })
            add(KotlinDesignActionMenu.Item(4, activity.getString(R.string.files_tab_close_left),
                groupId = 1, enabled = index > 0) { slots.takeWhile { it !== slot }.forEach(::close) })
            add(KotlinDesignActionMenu.Item(5, activity.getString(R.string.files_tab_close_right),
                groupId = 1, enabled = index < slots.lastIndex) {
                slots.asReversed().takeWhile { it !== slot }.forEach(::close)
            })
            add(KotlinDesignActionMenu.Item(6, activity.getString(R.string.files_tab_close_others),
                groupId = 1, enabled = slots.size > 1) { slots.filterNot { it === slot }.forEach(::close) })
            add(KotlinDesignActionMenu.Item(7, activity.getString(R.string.files_close_tab),
                groupId = 2, iconRes = R.drawable.ic_close_24, shortcut = "Ctrl+W") { close(slot) })
        }
        KotlinDesignActionMenu.show(slot.chip, entries, Gravity.START)
    }

    private fun restoreDirectory() {
        closedDirectories.removeLastOrNull()?.let { addTab(directory = it) }
    }

    private fun close(slot: Slot) {
        val last = slots.size == 1
        if (!last) slot.page.locationPath?.let { closedDirectories.addLast(it) }
        remove(slot, dispose = true)
        if (last) {
            if (second != null) joinSplit() else onCloseWindow()
        }
    }

    private fun detach(slot: Slot, origin: RectF?, bounds: android.graphics.Rect? = null,
        receiver: TabbedFileManagerPanel? = null, split: Boolean = false) {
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
        transfer.dragBounds = bounds
        when {
            split -> openSplit(transfer)
            receiver != null -> receiver.addTab(transfer)
            else -> onDetachTab(transfer)
        }
        if (last) {
            if (second != null && receiver === second) addTab()
            else if (second != null) joinSplit() else onCloseWindow()
        }
    }

    private fun remove(slot: Slot, dispose: Boolean) {
        // Remove the Material tab before deleting its Slot: selection callbacks still need its peer.
        strip.removeTab(slot.tab)
        slots.remove(slot)
        updatePhoneFolders()
        if (activePage === slot.page) {
            activePage = null
            host.removeAllViews()
        }
        if (dispose) slot.page.dispose()
        if (slots.isEmpty()) host.removeAllViews()
    }

    private val tabDrag = io.github.androiddesktop.TabWindowDrag(this)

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
                    if (event.pointerCount > 1 || event.isButtonPressed(MotionEvent.BUTTON_SECONDARY))
                        return@setOnTouchListener false
                    if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                        close(slot)
                        return@setOnTouchListener true
                    }
                    activeId = event.getPointerId(0)
                    target.isPressed = true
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
                    target.isPressed = false
                    if (selectionMode == null && tabDrag.move(rawX, rawY, dx, dy, slot.page.title, slot.page.view)) {
                        tabDrag.hint(if (splitZone(rawX, rawY)) "松开后移到另一栏" else slot.page.title)
                        if (target.alpha != 0f) {
                            settleNeighbors()
                            targetIndex = slots.indexOf(slot)
                        }
                        target.alpha = 0f
                        return@setOnTouchListener true
                    }
                    // World-left stays anchored: captured layout-left + raw delta minus the chip's current layout-left.
                    val horizontal = abs(dx) > slop && abs(dx) > abs(dy)
                    target.translationX = if (horizontal) originLeft + dx - target.left else 0f
                    target.translationY = 0f
                    target.alpha = 0.82f
                    val next = (slots.indexOf(slot) + (target.translationX / unit).roundToInt()).coerceIn(0, slots.lastIndex)
                    if (targetIndex != next) previewNeighbors(slot, next)
                    targetIndex = next
                    true
                }
                MotionEvent.ACTION_POINTER_DOWN -> true
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) != activeId) return@setOnTouchListener true
                    activeId = -1
                    target.isPressed = false
                    target.removeCallbacks(armDrag)
                    tabDrag.cancel()
                    clearVisuals(slot)
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    target.removeCallbacks(armDrag)
                    target.isPressed = false
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    if (activeId < 0) return@setOnTouchListener true
                    activeId = -1
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging) {
                        clearVisuals(slot)
                        target.performClick()
                        return@setOnTouchListener true
                    }
                    if (selectionMode == null) {
                        val other = splitHost ?: second
                        val across = other != null && tabDrag.overStrip(other.primary, event.rawX, event.rawY)
                        if ((tabDrag.floating || abs(dy) > dp(52)) && (splitZone(event.rawX, event.rawY) || across)) {
                            tabDrag.finish()
                            settleNeighbors()
                            splitHere(slot)
                            return@setOnTouchListener true
                        }
                        val owner = (activity as? io.github.androiddesktop.MainActivity)?.widgetOwner
                        val id = tabDrag.target(event.rawX, event.rawY)
                        val peer = id?.let { owner?.fileManagerPanels?.get(it)?.paneAt(event.rawX.toInt(), event.rawY.toInt()) }
                        if (peer != null && peer !== this@TabbedFileManagerPanel &&
                            tabDrag.overStrip(peer.strip, event.rawX, event.rawY)) {
                            tabDrag.finish()
                            settleNeighbors()
                            detach(slot, null, receiver = peer)
                            if (id != null) owner?.focusColumn(id)
                            return@setOnTouchListener true
                        }
                        tabDrag.move(event.rawX, event.rawY, dx, dy, slot.page.title, slot.page.view)
                    }
                    val bounds = tabDrag.finish()
                    if (bounds != null) {
                        settleNeighbors()
                        detach(slot, null, bounds)
                    } else if (selectionMode == null && abs(dy) > dp(52) && abs(dy) > abs(dx) * 0.65f) {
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
                    target.isPressed = false
                    target.parent?.requestDisallowInterceptTouchEvent(false)
                    activeId = -1
                    tabDrag.cancel()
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
                else chip.animate().translationX(shift).setDuration(AppMotion.duration(activity, 260))
                    .setInterpolator(MotionTokens.Underdamped).start()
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
                .setDuration(AppMotion.duration(activity, 260)).setInterpolator(MotionTokens.Underdamped).start()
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
                    .setDuration(AppMotion.duration(activity, 260)).setInterpolator(MotionTokens.Underdamped).start()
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

    fun onHostResume() {
        slots.getOrNull(strip.selectedTabPosition)?.page?.onHostResume()
        second?.onHostResume()
    }
    fun updateInactiveDisplayMetrics(previous: android.util.DisplayMetrics, current: android.util.DisplayMetrics) {
        second?.updateInactiveDisplayMetrics(previous, current)
        slots.filter { it.page.view.parent == null }.forEach { io.github.androiddesktop.UiDpiUpdater.update(it.page.view, previous, current) }
    }
    fun dispose() {
        closeSplit()
        tabDrag.cancel()
        AppMotion.cancel(host)
        slots.forEach { it.page.dispose() }
        activePage = null
        closedDirectories.clear()
        slots.clear()
        host.removeAllViews()
        strip.removeAllTabs()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (focusRight && second?.dispatchKeyEvent(event) == true) return true
        if (!mobile && event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed && !event.isAltPressed &&
            event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_T -> {
                    if (event.isShiftPressed) restoreDirectory() else addTab()
                    return true
                }
                KeyEvent.KEYCODE_W -> {
                    if (event.isShiftPressed) onCloseWindow()
                    else slots.getOrNull(strip.selectedTabPosition)?.let(::close)
                    return true
                }
                KeyEvent.KEYCODE_K -> if (event.isShiftPressed) {
                    activeFilesPage?.locationPath?.let { addTab(directory = it) }
                    return true
                }
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    val index = event.keyCode - KeyEvent.KEYCODE_1
                    slots.getOrNull(index)?.tab?.select()
                    return true
                }
                KeyEvent.KEYCODE_TAB -> {
                    strip.getTabAt(Math.floorMod(strip.selectedTabPosition + if (event.isShiftPressed) -1 else 1, slots.size))?.select()
                    return true
                }
            }
        }
        if (!mobile && event.action == KeyEvent.ACTION_DOWN &&
            (event.isAltPressed || event.keyCode == KeyEvent.KEYCODE_F5 ||
                event.isCtrlPressed && (event.keyCode == KeyEvent.KEYCODE_F || event.keyCode == KeyEvent.KEYCODE_L))) {
            if (activeFilesPage?.panel?.dispatchKeyEvent(event) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

class FileTabTransfer private constructor(
    internal val panel: FileManagerPanel?,
    internal val folder: DesktopFolderTab?,
    /** Screen rect the chip occupied when the user released it; null for keyboard/programmatic handoff. */
    val launchOriginRect: RectF?,
    internal val directory: String? = null,
) {
    internal var dragBounds: android.graphics.Rect? = null

    internal constructor(directory: String) : this(null, null, null, directory)

    internal constructor(panel: FileManagerPanel, launchOriginRect: RectF? = null) :
        this(panel, null, launchOriginRect)

    internal constructor(folder: DesktopFolderTab, launchOriginRect: RectF? = null) :
        this(null, folder, launchOriginRect)
}
