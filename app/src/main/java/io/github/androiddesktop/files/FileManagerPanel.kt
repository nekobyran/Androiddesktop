package io.github.androiddesktop.files

import android.app.Activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup


import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import io.github.androiddesktop.KotlinDesignActionMenu
import io.github.androiddesktop.DesktopMovingHighlight
import io.github.androiddesktop.DesktopShape
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.DesktopMaterialDialogItem


import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.appcompat.widget.TooltipCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox


import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView

import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.R

import java.io.File
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

class FileManagerSelectionMode(
    extensions: Set<String>,
    val multiple: Boolean,
    val onSelectionChanged: (List<AndroidFileManagerController.FileEntry>) -> Unit,
) {
    val extensions = extensions.map { it.trim().trimStart('.').lowercase(Locale.ROOT) }.toSet()
    internal val selectedEntries = linkedMapOf<String, AndroidFileManagerController.FileEntry>()
}

class FileManagerPanel(
    private val activity: Activity,
    private val controller: AndroidFileManagerController,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onMessage: (String) -> Unit,
    private val onOpenFile: (File, String, Boolean) -> Unit,
    initialPath: String = controller.sharedRoot.absolutePath,
    private val selectionMode: FileManagerSelectionMode? = null,
    private val inlineExtensions: Set<String> = emptySet(),
) : LinearLayout(activity), BuiltinDisplayTarget {
    private var mobile = GlobalUiScale.mode(context) == DesktopDisplayMode.Android
    private var sidebarPinned = false
    private var collapsedLandscapeSidebar = false
    private var currentColors: FileWindowStyle? = null
    private val drawer = DrawerLayout(activity)
    private val windowContent = LinearLayout(activity).apply { orientation = VERTICAL }
    private lateinit var directoryBody: LinearLayout
    private lateinit var toolbar: View
    private lateinit var drawerButton: MaterialButton
    private lateinit var directoryTitle: TextView
    private lateinit var phoneDock: LinearLayout
    private val mainHandler = Handler(Looper.getMainLooper())
    private val history = ArrayDeque<String>()
    private val forwardHistory = ArrayDeque<String>()
    private val locationButtons = LinkedHashMap<String, LocationItem>()
    private var sidebarHighlight: DesktopMovingHighlight? = null
    private var sidebarRows: LinearLayout? = null
    private val openFolders = LinearLayout(activity).apply { orientation = VERTICAL }
    private lateinit var pathView: FilePathBar
    private lateinit var secondaryRow: LinearLayout
    private lateinit var sortButton: MaterialButton
    private var detailedList = false
    private var sidebarWidth = 0
    private var previewWidth = 0
    private var responsiveMode = -1
    private var compactPreview = false
    private lateinit var previewDetails: LinearLayout
    private lateinit var previewActions: LinearLayout
    private lateinit var previewClose: View
    private lateinit var previewDate: TextView
    private lateinit var previewPath: TextView
    private lateinit var previewScroll: ScrollView
    private lateinit var navigationRow: LinearLayout
    private lateinit var searchLayout: TextInputLayout
    private lateinit var searchButton: MaterialButton
    private lateinit var shortToolsButton: View
    private var createFolderButton: View? = null
    private var multiSelectButton: View? = null
    private lateinit var refreshButton: View
    private lateinit var sidebar: View
    private lateinit var bodyContent: LinearLayout
    private lateinit var locationLayout: TextInputLayout
    private lateinit var locationPicker: MaterialAutoCompleteTextView
    private val sortLabels = linkedMapOf(
        AndroidFileManagerController.SortField.Name to "名称",
        AndroidFileManagerController.SortField.Date to "修改日期",
        AndroidFileManagerController.SortField.Type to "类型",
        AndroidFileManagerController.SortField.Size to "大小",
    )

    private var compactLayout = false
    private var shortPickerLayout = false
    private var ultraCompactPickerLayout = false
    private var shortManagerLayout = false
    private val shortLayout get() = shortPickerLayout || shortManagerLayout
    private var shortSearchVisible = false
    private lateinit var searchInput: TextInputEditText
    private lateinit var accessBar: LinearLayout
    private lateinit var accessText: TextView
    private lateinit var accessButton: MaterialButton
    private lateinit var listHost: FrameLayout
    private lateinit var listView: RecyclerView
    private lateinit var listMessageHost: FrameLayout
    private val pageMotion by lazy { FilePageMotion(listView) }
    private val directoryAdapter = FileListAdapter()
    private val shortcutAdapter = DesktopTrashAdapter()
    private val trashList by lazy { ConcatAdapter(directoryAdapter, shortcutAdapter) }
    private fun openCompression(directory: String, selected: List<String> = emptyList()) {
        (activity as io.github.androiddesktop.MainActivity).openCompression(ArchiveLaunch(directory, selected))
    }

    private lateinit var statusView: TextView
    private lateinit var zipButton: View
    private lateinit var viewToggleButton: MaterialButton
    private var zipListingPath: String? = null
    private lateinit var upButton: View
    private lateinit var backButton: View
    private lateinit var forwardButton: View
    private lateinit var navigationButtons: LinearLayout
    private var expandedNavigation = false
    private var currentPath = initialPath
    val locationPath: String get() = currentPath
    var onLocationChanged: ((String) -> Unit)? = null
    internal var onOpenDirectoryTab: ((String) -> Unit)? = null
    private var currentParentPath: String? = null
    private var applicationDocumentsLocation = false
    private var generation = 0
    private var disposed = false
    private var searchRunnable: Runnable? = null
    private var sort = AndroidFileManagerController.SortState()
    /** 列表默认状态文案，退出多选/批量进度后据此还原。 */
    private var baseStatusText = ""
    private var multiSelectMode = false
    private val selectedPaths = linkedSetOf<String>()
    private val pickerSelection = selectionMode?.selectedEntries ?: linkedMapOf()
    /** 排序偏好存储：字段与方向各一个 key，面板重建时恢复。 */
    private val sortPrefs by lazy { activity.getSharedPreferences(SORT_PREFS, Context.MODE_PRIVATE) }
    /** 批量操作条里的全选按钮，用于切换「全选 / 取消全选」文案。 */
    private lateinit var selectAllButton: View
    /** 剪贴板：true=剪切，false=复制；路径列表。 */
    private var fileClipboard: Pair<Boolean, List<String>>? = null
    private lateinit var batchBar: HorizontalScrollView
    private lateinit var pasteButton: View
    private lateinit var sortHeaders: MutableMap<TextView, AndroidFileManagerController.SortField>
    /** 列表 / 网格视图开关：只影响呈现层（布局管理器与条目布局），不改目录读取与排序逻辑。 */
    private var gridMode = false
    private var gridSpanCount = 1
    private lateinit var columnHeader: View
    private lateinit var previewPane: LinearLayout
    private lateinit var previewContent: FrameLayout
    private lateinit var previewName: TextView
    private lateinit var previewInfo: TextView
    private var previewEntry: AndroidFileManagerController.FileEntry? = null
    private var previewVisible = false
    private var previewGeneration = 0
    private val thumbnailLoader by lazy { FileThumbnailLoader.get(activity) }

    /** 侧栏位置条目：Material 图标 + 文案 + 选中状态底衬。 */
    private class LocationItem(val row: LinearLayout, val label: TextView, val icon: ImageView)

    private val directoryListener: (String) -> Unit = { path ->
        if (!disposed && currentPath == path) refresh()
    }

    private val accessListener: (AndroidFileManagerController.AccessState) -> Unit = {
        if (!disposed) updateAccessBar()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        controller.addAccessListener(accessListener)
        controller.addDirectoryListener(directoryListener)
        sort = loadSortPreference()
        toolbar = buildToolbar()
        pathView.setMobileLayout(mobile)
        directoryBody = buildBody()
        windowContent.addView(toolbar, LayoutParams(-1, -2))
        windowContent.addView(directoryBody, LayoutParams(-1, 0, 1f))
        drawer.addView(windowContent, DrawerLayout.LayoutParams(-1, -1))
        addView(drawer, LayoutParams(-1, -1))
        if (mobile) attachMobileControls()
        updateSortHeaders()
        navigate(initialPath, addHistory = false)
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val usePhone = mode == DesktopDisplayMode.Android
        if (mobile == usePhone) return
        mobile = usePhone
        // Hidden desktop tabs may receive a shortcut before their next measurement.
        pathView.setMobileLayout(mobile)
        responsiveMode = -1
        if (mobile) {
            locationPicker.dismissDropDown()
            if (previewVisible && previewEntry != null && !multiSelectMode && selectionMode == null) {
                compactPreview = true
            }
            attachMobileControls()
        } else {
            if (sidebar.parent === drawer) drawer.closeDrawer(sidebar, false)
            openFolders.removeAllViews()
            (sidebar.parent as? ViewGroup)?.removeView(sidebar)
            sidebarPinned = false
            sidebar.background = null
            directoryBody.addView(sidebar, 0, LayoutParams(dp(176), -1))
            // Return the same controls, including enabled state and listeners, to their desktop slots.
            moveAction(createFolderButton, navigationRow, navigationRow.indexOfChild(pasteButton))
            moveAction(multiSelectButton, navigationRow, navigationRow.indexOfChild(zipButton))
            phoneDock.removeView(refreshButton)
            navigationButtons.addView(refreshButton, LayoutParams(resources.getDimensionPixelSize(R.dimen.files_nav_target), -1))
            for (button in listOf(sortButton, viewToggleButton)) {
                moveAction(button, navigationRow, navigationRow.indexOfChild(searchButton))
            }
        }
        requestLayout()
    }

    /** DocumentsUI drawer_layout_m3 uses a 256 dp start drawer in place of fixed_layout_m3's roots. */
    private fun attachMobileControls() {
        directoryBody.removeView(sidebar)
        sidebar.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        sidebar.visibility = INVISIBLE
        drawer.addView(sidebar, DrawerLayout.LayoutParams(dp(256), -1, Gravity.START))
        drawer.setDrawerTitle(Gravity.START, activity.getString(R.string.app_file_picker_locations))
        for (button in listOfNotNull(createFolderButton, multiSelectButton, sortButton, viewToggleButton, refreshButton)) {
            moveAction(button, phoneDock, phoneDock.childCount)
        }
    }

    private fun moveAction(button: View?, parent: LinearLayout, index: Int) {
        if (button == null) return
        (button.parent as ViewGroup).removeView(button)
        val params = if (parent === phoneDock) LayoutParams(dp(48), dp(48), 1f)
            else LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2) }
        parent.addView(button, index, params)
    }

    private fun pinLandscapeSidebar(pin: Boolean) {
        if (sidebarPinned == pin) return
        if (sidebar.parent === drawer) drawer.closeDrawer(sidebar, false)
        (sidebar.parent as? ViewGroup)?.removeView(sidebar)
        sidebarPinned = pin
        if (pin) {
            sidebar.visibility = if (compactPreview) GONE else VISIBLE
            sidebar.setBackgroundColor(currentColors?.sidebar ?: Color.TRANSPARENT)
            directoryBody.addView(sidebar, 0, LayoutParams(dp(176), -1))
        } else {
            sidebar.visibility = INVISIBLE
            sidebar.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
            drawer.addView(sidebar, DrawerLayout.LayoutParams(dp(256), -1, Gravity.START))
        }
        responsiveMode = -1
    }

    private fun closeLocations() {
        if (sidebarPinned) return
        drawer.closeDrawer(sidebar, isAttachedToWindow && !AppMotion.reducedMotion(activity))
    }

    override fun handleMobileBack(): Boolean {
        if (!mobile) return false
        when {
            !sidebarPinned && drawer.isDrawerVisible(sidebar) -> closeLocations()
            compactPreview -> closeCompactPreview()
            multiSelectMode -> exitMultiSelect()
            shortSearchVisible -> toggleShortSearch()
            history.isNotEmpty() -> goBack()
            else -> {
                val parent = currentParentPath ?: return false
                navigate(parent, addHistory = false)
            }
        }
        return true
    }

    fun onHostResume() {
        if (disposed) return
        updateAccessBar()
        refresh()
        controller.refreshAccessState()
    }

    fun openLocation(path: String) = navigate(path)

    fun setShortPickerLayout(short: Boolean) {
        if (shortPickerLayout == short) return
        shortPickerLayout = short
        requestLayout()
    }

    fun setUltraCompactPickerLayout(compact: Boolean) {
        if (selectionMode == null || ultraCompactPickerLayout == compact) return
        ultraCompactPickerLayout = compact
        if (gridMode) {
            listView.layoutManager = if (compact) LinearLayoutManager(activity)
                else GridLayoutManager(activity, gridSpanCount)
        }
        syncAccessBarVisibility()
        directoryAdapter.notifyDataSetChanged()
        requestLayout()
    }

    fun receiveDroppedFile(path: String) {
        controller.resolveDroppedEntry(path) { result ->
            if (!disposed) result.onSuccess { entry ->
                if (entry.isDirectory) navigate(entry.path) else openFile(entry)
            }.onFailure { showOperationError("接收文件失败", it) }
        }
    }

    /** 桌面跨窗口拖放落点：按屏幕坐标定位目标文件夹，询问后复制或移动。 */
    fun receiveDroppedFile(path: String, screenX: Float, screenY: Float, onMoved: ((String) -> Unit)? = null) {
        if (disposed) return
        val destination = dropDestinationAt(screenX, screenY)
        val source = File(path)
        val sourceParent = source.parentFile
        if (sourceParent != null && canonicalOrAbsolute(sourceParent) == canonicalOrAbsolute(File(destination))) {
            DesktopFeedback.show(this@FileManagerPanel, "文件已在该文件夹中")
            return
        }
        val name = source.name.ifEmpty { path }
        val folderLabel = File(destination).name.ifEmpty { destination }.let {
            if (it.length > 60) it.take(57) + "…" else it
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "复制或移动文件？",
                message = "文件：$name\n目标文件夹：$folderLabel",
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                neutralAction = DesktopMaterialDialogAction("move", "移动到此处") {
                    transferDroppedFile(path, destination, move = true, onMoved)
                },
                positiveAction = DesktopMaterialDialogAction("copy", "复制到此处") {
                    transferDroppedFile(path, destination, move = false)
                },
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }

    internal fun receiveBatch(paths: List<String>, x: Float, y: Float, moved: (String, String) -> Unit) {
        val destination = dropDestinationAt(x, y)
        val candidates = paths.distinct().filterNot { File(it).parent == destination }
        if (candidates.isEmpty()) return DesktopFeedback.show(this, "所选项目已在此文件夹中")
        fun transfer(move: Boolean) {
            var remaining = candidates.size
            val failed = mutableListOf<String>()
            for (path in candidates) {
                val complete: (Result<String>) -> Unit = { result ->
                    if (move) result.onSuccess { moved(path, it) }
                    result.onFailure { failed += File(path).name + " · " + it.message }
                    if (--remaining == 0 && !disposed) {
                        refresh()
                        val count = candidates.size - failed.size
                        if (failed.isEmpty()) DesktopFeedback.show(this, "完成 $count 项")
                        else showOperationError("完成 $count 项，失败 ${failed.size} 项", IllegalStateException(failed.joinToString("\n")))
                    }
                }
                if (move) controller.move(path, destination, complete) else controller.copy(path, destination, complete)
            }
        }
        dialogHost.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = "复制或移动 ${candidates.size} 个项目？",
            message = destination,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            neutralAction = DesktopMaterialDialogAction("move", "移动到此处") { transfer(true) },
            positiveAction = DesktopMaterialDialogAction("copy", "复制到此处") { transfer(false) },
        ))
    }

    /** 屏幕坐标命中的目录条目路径；未命中目录时回退当前目录。 */
    internal fun dropDestinationAt(screenX: Float, screenY: Float): String {
        if (!::listView.isInitialized) return currentPath
        val origin = IntArray(2)
        listView.getLocationOnScreen(origin)
        val localX = screenX - origin[0]
        val localY = screenY - origin[1]
        if (localX < 0f || localY < 0f || localX >= listView.width || localY >= listView.height) return currentPath
        val child = listView.findChildViewUnder(localX, localY) ?: return currentPath
        val position = listView.getChildAdapterPosition(child)
        if (position == RecyclerView.NO_POSITION) return currentPath
        val entry = directoryAdapter.currentList.getOrNull(position) ?: return currentPath
        return if (entry.isDirectory) entry.path else currentPath
    }

    private fun transferDroppedFile(path: String, destination: String, move: Boolean, onMoved: ((String) -> Unit)? = null) {
        if (disposed) return
        val action = if (move) "移动" else "复制"
        val name = File(path).name.ifEmpty { path }
        statusView.text = "正在$action $name…"
        val finish: (Result<String>) -> Unit = { result ->
            if (move && onMoved != null) result.onSuccess(onMoved)
            if (!disposed) {
                refresh()
                result.onSuccess {
                    statusView.text = "已$action $name"
                    DesktopFeedback.show(this@FileManagerPanel, "已$action $name")
                }.onFailure { showOperationError("${action}失败", it) }
            }
        }
        if (move) controller.move(path, destination, finish) else controller.copy(path, destination, finish)
    }

    /** 规范化路径用于同目录比较；软链或权限异常时退回绝对路径。 */
    private fun canonicalOrAbsolute(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    /** Keep existing folders available from the mobile drawer without reserving a desktop tab row. */
    internal fun showFolderTabs(names: List<String>, selected: Int, activate: (Int) -> Unit) {
        openFolders.removeAllViews()
        if (!mobile || names.size < 2) return
        openFolders.addView(TextView(activity).apply {
            setText(R.string.files_tab_open_folders)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelMedium)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPaddingRelative(dp(12), dp(4), dp(12), dp(6))
        })
        names.forEachIndexed { index, name ->
            val entry = TextView(activity).apply {
                text = name
                isActivated = index == selected
                isSelected = isActivated
                gravity = Gravity.CENTER_VERTICAL
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(if (isActivated) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface)
                setPaddingRelative(dp(16), 0, dp(12), 0)
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setBackgroundResource(R.drawable.files_ui_tab_border_rounded_m3)
                contentDescription = activity.getString(R.string.files_tab_title, name)
                setOnClickListener {
                    if (!sidebarPinned) drawer.closeDrawer(sidebar, false)
                    activate(index)
                }
            }
            openFolders.addView(entry, LayoutParams(-1, dp(48)).apply { bottomMargin = dp(4) })
        }
    }

    internal fun onTabHidden() {
        openFolders.removeAllViews()
        pathView.cancelEditing()
        stopPreviewVideo()
    }

    internal fun applyFileStyle(style: FileWindowStyle) {
        setBackgroundColor(Color.TRANSPARENT)
        currentColors = style
        if (!mobile || sidebarPinned) sidebar.setBackgroundColor(style.sidebar)
        pathView.background = style.panel(style.preview).apply { cornerRadius = dp(9).toFloat() }
        sidebarHighlight?.setColor(ColorUtils.blendARGB(Material3Tokens.Surface, Material3Tokens.Primary, .16f))
        bodyContent.background = style.panel(style.content)
        previewPane.background = style.panel(style.preview)
        previewContent.setBackgroundColor(Color.TRANSPARENT)
        phoneDock.setBackgroundColor(style.sidebar)
        updateSortHeaders()
        updateSelection()
    }

    internal fun onTabShown() {
        pageMotion.showTab()
        if (selectionMode == null) {
            if (previewEntry != null && (previewVisible || compactPreview)) showPreview(previewEntry)
            return
        }
        if (!selectionMode.multiple) {
            val selected = pickerSelection.keys.firstOrNull()
            previewEntry = directoryAdapter.currentList.firstOrNull { it.path == selected }
            showPreview(previewEntry)
        }
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    override fun onDetachedFromWindow() {
        stopPreviewVideo()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val height = View.MeasureSpec.getSize(heightMeasureSpec)
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        shortManagerLayout = selectionMode == null &&
            MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            height < dp((if (width < dp(720)) 296 else 252) + (48 * (scale - 1)).toInt())
        val compact = mobile || width < dp(720) || shortLayout
        val preview = !mobile && width >= dp(900) && height >= dp(304) && !shortLayout
        if (mobile) {
            pinLandscapeSidebar(width > height && width >= dp(470) && !shortLayout && !collapsedLandscapeSidebar)
            if (!sidebarPinned) sidebar.layoutParams.width = minOf(dp(256), (width - dp(76)).coerceAtLeast(1))
        }
        sidebarWidth = if (sidebarPinned) (width / 4).coerceIn(dp(128), dp(200)) else if (compact) 0 else (width / 5).coerceIn(dp(176), dp(248))
        previewWidth = if (preview) (width / 4).coerceIn(dp(228), dp(320)) else 0
        val fileWidth = width - dp(12) - sidebarWidth - previewWidth -
            (if (compact) 0 else dp(8)) - (if (preview) dp(8) else 0)
        val detailed = !mobile && fileWidth >= dp((630 * scale).toInt()) && !shortLayout
        val mode = when {
            width < dp(240) -> 0
            width < dp(296) -> 1
            width < dp(360) -> 2
            width < dp(496) -> 3
            compact -> 4
            width < dp(1040) -> 5
            else -> 6
        }
        val wide = !mobile && !ultraCompactPickerLayout &&
            width >= resources.getDimensionPixelSize(R.dimen.files_nav_wide)
        if (mode != responsiveMode || wide != expandedNavigation || compact != compactLayout || preview != previewVisible ||
            detailed != detailedList || lastShort != shortLayout || lastUltra != ultraCompactPickerLayout) {
            val hadPreview = previewPane.isVisible
            expandedNavigation = wide
            compactLayout = compact
            previewVisible = preview
            responsiveMode = mode
            detailedList = detailed
            lastShort = shortLayout
            lastUltra = ultraCompactPickerLayout
            if (preview || !mobile && shortLayout) compactPreview = false
            applyResponsiveLayout()
            if (hadPreview != previewPane.isVisible && previewEntry != null) showPreview(previewEntry)
            listView.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
        }
        if (!compact || sidebarPinned) sidebar.layoutParams.width = sidebarWidth
        if (preview) previewPane.layoutParams.width = previewWidth
        previewScroll.layoutParams.height = minOf(dp(208), height / 3)
        syncGridSpan(fileWidth, scale)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var lastShort = false
    private var lastUltra = false

    private fun applyResponsiveLayout() {
        val focused = searchInput.hasFocus()
        if (compactLayout && (focused || searchInput.text?.isNotEmpty() == true)) shortSearchVisible = true
        fun move(view: View, parent: LinearLayout, index: Int, weight: Float, width: Int) {
            (view.parent as? ViewGroup)?.removeView(view)
            parent.addView(view, index, LayoutParams(width, LayoutParams.MATCH_PARENT, weight))
        }
        if (compactLayout) {
            move(pathView, secondaryRow, 0, 1f, 0)
            if (mobile) move(searchLayout, navigationRow, navigationRow.indexOfChild(directoryTitle), 1f, 0)
            else if (shortLayout) move(searchLayout, navigationRow, 1, 1f, 0)
            else move(searchLayout, secondaryRow, 1, 1f, 0)
        } else {
            move(pathView, navigationRow, 1, 1f, 0)
            move(searchLayout, navigationRow, 2, 0f, dp(if (responsiveMode == 6) 252 else 200))
        }
        val navHeight = resources.getDimensionPixelSize(R.dimen.files_nav_height)
        val rowHeight = when {
            ultraCompactPickerLayout -> dp(48)
            compactLayout -> maxOf(dp(56), searchInput.lineHeight + dp(12))
            else -> maxOf(navHeight, searchInput.lineHeight + dp(12))
        }
        navigationRow.layoutParams.height = rowHeight
        secondaryRow.layoutParams.height = maxOf(dp(48), searchInput.lineHeight + dp(8))
        val inset = if (compactLayout) dp(2) else resources.getDimensionPixelSize(R.dimen.files_nav_padding)
        navigationRow.setPadding(inset, 0, inset, 0)
        secondaryRow.isVisible = compactLayout && !shortLayout
        navigationButtons.isVisible = !mobile
        backButton.isVisible = !mobile && responsiveMode >= 1
        forwardButton.isVisible = expandedNavigation
        upButton.isVisible = expandedNavigation
        searchButton.isVisible = compactLayout
        viewToggleButton.isVisible = !ultraCompactPickerLayout && (mobile || responsiveMode >= 3)
        refreshButton.isVisible = expandedNavigation || mobile && responsiveMode >= 2
        createFolderButton?.isVisible = mobile || responsiveMode >= 4
        multiSelectButton?.isVisible = if (mobile) responsiveMode >= 2 else responsiveMode == 6
        pasteButton.isVisible = !mobile && responsiveMode == 6
        zipButton.isVisible = !mobile && responsiveMode == 6
        sortButton.isVisible = mobile || !compactLayout || responsiveMode >= 4
        searchLayout.setStartIconVisible(!shortLayout || responsiveMode >= 3)
        if (!compactLayout) locationPicker.dismissDropDown()
        syncSearchVisibility()
        if (focused) searchInput.requestFocus()
        setPadding(dp(6), 0, dp(6), if (shortLayout) 0 else dp(6))
        (directoryBody.layoutParams as LayoutParams).topMargin = if (shortLayout) 0 else dp(4)
        (bodyContent.layoutParams as LayoutParams).marginStart = if (compactLayout) 0 else dp(8)
        syncPreviewLayout()
        columnHeader.isVisible = detailedList && !gridMode
        statusView.isVisible = !shortLayout && !mobile
        syncAccessBarVisibility()
        updateSelection()
    }

    private fun syncSearchVisibility() {
        val searching = compactLayout && shortSearchVisible
        searchLayout.isVisible = !compactLayout || searching
        locationLayout.isVisible = !mobile && compactLayout && !(shortLayout && searching)
        drawerButton.isVisible = mobile
        directoryTitle.isVisible = mobile && !searching
        phoneDock.isVisible = mobile && !multiSelectMode && !shortLayout
        syncMobileTitle()
        pathView.isVisible = !shortLayout && !searching
        searchButton.setIconResource(if (searching) R.drawable.ic_close_24 else R.drawable.ic_search_24)
        searchButton.contentDescription = if (searching) "关闭搜索" else "搜索"
        TooltipCompat.setTooltipText(searchButton, searchButton.contentDescription)
    }

    private fun syncMobileTitle() {
        if (!mobile) return
        val label = controller.locations.firstOrNull { it.path == currentPath }?.label
        directoryTitle.text = when {
            multiSelectMode -> activity.getString(R.string.files_ui_selected_items, selectedPaths.size)
            currentPath == controller.trashLocation.path -> controller.trashLocation.label
            else -> label ?: File(currentPath).name.ifBlank { currentPath }
        }
        drawerButton.setIconResource(if (multiSelectMode) R.drawable.ic_close_24 else R.drawable.ic_menu_24)
        drawerButton.contentDescription = activity.getString(
            if (multiSelectMode) R.string.files_ui_exit_selection else R.string.files_ui_open_locations
        )
        TooltipCompat.setTooltipText(drawerButton, drawerButton.contentDescription)
    }

    private fun toggleShortSearch() {
        shortSearchVisible = !shortSearchVisible
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        syncSearchVisibility()
        if (shortSearchVisible) {
            locationPicker.dismissDropDown()
            searchInput.requestFocus()
            searchInput.post { keyboard.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
        } else {
            keyboard.hideSoftInputFromWindow(searchInput.windowToken, 0)
            searchInput.clearFocus()
            searchInput.text?.clear()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when {
                !mobile && event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_L -> {
                    if (compactLayout && shortSearchVisible) toggleShortSearch()
                    return pathView.beginEditing()
                }
                event.isCtrlPressed && event.keyCode == KeyEvent.KEYCODE_F -> {
                    pathView.cancelEditing()
                    if (!searchLayout.isVisible) toggleShortSearch() else searchInput.requestFocus()
                    searchInput.selectAll()
                    return true
                }
                event.keyCode == KeyEvent.KEYCODE_ESCAPE -> {
                    if (mobile && handleMobileBack()) return true
                    if (pathView.cancelEditing()) return true
                    when {
                        compactPreview -> closeCompactPreview()
                        multiSelectMode -> exitMultiSelect()
                        compactLayout && shortSearchVisible -> toggleShortSearch()
                        else -> return super.dispatchKeyEvent(event)
                    }
                    return true
                }
                !mobile && event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    goBack()
                    return true
                }
                !mobile && event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    goForward()
                    return true
                }
                !mobile && event.keyCode == KeyEvent.KEYCODE_F5 -> {
                    refresh()
                    return true
                }
                event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> {
                    currentParentPath?.let { navigate(it) }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopPreviewVideo()
        previewGeneration++
        searchRunnable?.let(mainHandler::removeCallbacks)
        controller.removeAccessListener(accessListener)
        controller.removeDirectoryListener(directoryListener)
        onLocationChanged = null
        onOpenDirectoryTab = null
    }

    private fun buildToolbar(): View {
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        navigationRow = row
        navigationButtons = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        row.addView(navigationButtons, LayoutParams(-2, resources.getDimensionPixelSize(R.dimen.files_nav_height)))
        fun navigationButton(icon: Int, label: String, action: () -> Unit): View {
            val button = activity.layoutInflater.inflate(
                R.layout.files_navigation_button, navigationButtons, false,
            ) as MaterialButton
            button.contentDescription = label
            TooltipCompat.setTooltipText(button, label)
            button.setIconResource(icon)
            button.setOnClickListener { action() }
            return button
        }
        backButton = navigationButton(R.drawable.ic_browser_back_24, "返回") { goBack() }
        forwardButton = navigationButton(R.drawable.ic_browser_forward_24, activity.getString(R.string.files_nav_forward)) { goForward() }
        upButton = navigationButton(R.drawable.ic_arrow_up_24, "上一级") { currentParentPath?.let { navigate(it) } }
        refreshButton = navigationButton(R.drawable.ic_refresh_24, "刷新", ::refresh)
        for (name in resources.getStringArray(R.array.files_nav_order)) {
            navigationButtons.addView(when (name) {
                "Back" -> backButton
                "Forward" -> forwardButton
                "Up" -> upButton
                "Refresh" -> refreshButton
                else -> error("Unknown Files navigation command $name")
            })
        }
        drawerButton = iconAction(R.drawable.ic_menu_24, activity.getString(R.string.files_ui_open_locations)) {
            if (multiSelectMode) exitMultiSelect()
            else if (sidebarPinned || (collapsedLandscapeSidebar && width > height && width >= dp(470))) {
                collapsedLandscapeSidebar = !collapsedLandscapeSidebar
                requestLayout()
            } else drawer.openDrawer(sidebar, isAttachedToWindow && !AppMotion.reducedMotion(activity))
        }
        directoryTitle = TextView(activity).apply {
            textSize = 20f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Material3Tokens.OnSurface)
            setPaddingRelative(dp(8), 0, dp(8), 0)
        }
        row.addView(drawerButton, LayoutParams(dp(48), dp(48)))
        row.addView(directoryTitle, LayoutParams(0, -1, 1f))
        pathView = FilePathBar(activity, controller) { navigate(it) }
        locationLayout = TextInputLayout(activity, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            isHintEnabled = false
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            boxStrokeColor = Material3Tokens.Outline
            val corner = dp(12).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
        }
        locationPicker = MaterialAutoCompleteTextView(activity).apply {
            inputType = android.text.InputType.TYPE_NULL
            val places = controller.locations + controller.trashLocation
            setSimpleItems(places.map { it.label }.toTypedArray())
            contentDescription = "androiddesktop-files-location-dropdown"
            setTextColor(Material3Tokens.OnSurface)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.START
            textSize = 14f
            minHeight = 0
            minimumHeight = 0
            setPaddingRelative(dp(12), 0, dp(4), 0)
            setOnItemClickListener { _, _, position, _ -> navigate(places[position].path) }
        }
        locationLayout.addView(locationPicker, LayoutParams(-1, -1))
        row.addView(locationLayout, LayoutParams(0, -1, 1f))
        if (selectionMode == null) {
            createFolderButton = iconAction(R.drawable.ic_folder_add_24, "新建文件夹") { showCreateFolderDialog() }
                .also { row.addView(it, LayoutParams(dp(48), dp(48))) }
        }
        pasteButton = iconAction(R.drawable.ic_paste_24, "粘贴") { pasteClipboard() }.apply { isEnabled = false }
        if (selectionMode == null) {
            row.addView(pasteButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            multiSelectButton = iconAction(R.drawable.ic_select_all_24, "多选") {
                if (multiSelectMode) exitMultiSelect() else enterMultiSelect()
            }.also { row.addView(it, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) }) }
        }
        zipButton = iconAction(R.drawable.ic_archive_24, "创建压缩包") {
            zipListingPath?.let { openCompression(it) }
        }.apply {
            isEnabled = false
            contentDescription = "androiddesktop-files-创建压缩包"
        }
        if (selectionMode == null) row.addView(zipButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        sortButton = iconAction(R.drawable.ic_sort_24, "排序") {
            KotlinDesignActionMenu.show(sortButton, sortItems())
        }
        row.addView(sortButton, LayoutParams(dp(48), dp(48)))
        viewToggleButton = iconAction(R.drawable.ic_view_grid_24, "切换为网格视图") { toggleViewMode() }
        row.addView(viewToggleButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })

        searchLayout = MaterialSurfaceControls.inputField(
            context = activity,
            hint = "搜索此文件夹",
            contentDescription = "androiddesktop-files-search",
            singleLine = true,
            inset = true,
        ).apply {
            isHintEnabled = false
            setBackgroundResource(R.drawable.files_ui_docked_search_bar_background)
            setStartIconDrawable(R.drawable.ic_search_24)
            setStartIconTintList(ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant))
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        searchInput = requireNotNull(searchLayout.editText as? TextInputEditText)
        searchInput.apply {
            hint = "搜索此文件夹"
            textSize = 14f
            background = null
            minHeight = 0
            minimumHeight = 0
            setPaddingRelative(dp(12), 0, dp(8), 0)
            gravity = Gravity.CENTER_VERTICAL
            if (selectionMode != null) {
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setOnEditorActionListener { input, action, event ->
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE || event?.keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
                        (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                            .hideSoftInputFromWindow(input.windowToken, 0)
                        input.clearFocus()
                        true
                    } else false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = scheduleSearch()
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        searchButton = iconAction(R.drawable.ic_search_24, "搜索") { toggleShortSearch() }.apply { visibility = View.GONE }
        row.addView(searchButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        shortToolsButton = iconAction(R.drawable.ic_browser_more_24, "更多选项") {
            val items = mutableListOf<KotlinDesignActionMenu.Item>()
            if (!backButton.isVisible) {
                items += KotlinDesignActionMenu.Item(8, "返回", iconRes = R.drawable.ic_browser_back_24, enabled = backButton.isEnabled) { goBack() }
            }
            if (!mobile && !forwardButton.isVisible) {
                items += KotlinDesignActionMenu.Item(11, activity.getString(R.string.files_nav_forward),
                    iconRes = R.drawable.ic_browser_forward_24, enabled = forwardButton.isEnabled) { goForward() }
            }
            if (!upButton.isVisible) {
                items += KotlinDesignActionMenu.Item(9, "上一级", iconRes = R.drawable.ic_arrow_up_24, enabled = upButton.isEnabled) {
                    currentParentPath?.let { navigate(it) }
                }
            }
            if (!sortButton.isVisible || mobile && !phoneDock.isVisible) items += KotlinDesignActionMenu.Item(10, "排序", iconRes = R.drawable.ic_sort_24, children = sortItems())
            if (selectionMode == null) {
                items += directoryActions()
                items += KotlinDesignActionMenu.Item(5, if (multiSelectMode) "取消多选" else "多选", iconRes = R.drawable.ic_select_all_24) {
                    if (multiSelectMode) exitMultiSelect() else enterMultiSelect()
                }
            }
            if (!accessBar.isVisible && accessButton.isVisible) {
                items += KotlinDesignActionMenu.Item(7, accessButton.text.toString(), iconRes = R.drawable.ic_settings_24) {
                    accessButton.performClick()
                }
            }
            if (!ultraCompactPickerLayout) {
                items += KotlinDesignActionMenu.Item(1, if (gridMode) "切换为列表视图" else "切换为网格视图",
                    iconRes = if (gridMode) R.drawable.ic_view_list_24 else R.drawable.ic_view_grid_24) { toggleViewMode() }
            }
            items += KotlinDesignActionMenu.Item(2, "刷新", iconRes = R.drawable.ic_refresh_24) { refresh() }
            KotlinDesignActionMenu.show(shortToolsButton, items)
        }
        row.addView(shortToolsButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        return LinearLayout(activity).apply {
            orientation = VERTICAL
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
            secondaryRow = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(secondaryRow, LayoutParams(-1, dp(48)))
        }
    }

    private fun buildBody(): LinearLayout {
        val body = LinearLayout(activity).apply { orientation = HORIZONTAL }
        sidebar = buildSidebar()
        body.addView(sidebar, LayoutParams(dp(176), LayoutParams.MATCH_PARENT))

        val right = LinearLayout(activity).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.Surface, dp(16))
            clipToOutline = true
        }
        bodyContent = right
        accessBar = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(16))
            setPadding(dp(14), dp(4), dp(6), dp(4))
        }
        accessText = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 12f
            maxLines = 3
        }
        accessButton = io.github.androiddesktop.BuiltinMaterialActions.tonal(activity)
        accessBar.addView(accessText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        accessBar.addView(accessButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { leftMargin = dp(6) })
        right.addView(accessBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        columnHeader = buildColumnHeader()
        right.addView(columnHeader, LayoutParams(-1, resources.getDimensionPixelSize(R.dimen.files_ui_doc_header_height_m3)))

        listHost = FrameLayout(activity).apply {
            contentDescription = "androiddesktop-files-directory-list"
            clipToPadding = false
        }
        listView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = directoryAdapter
            itemAnimator = null
            isVerticalScrollBarEnabled = true
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            if (selectionMode == null) {
                setOnTouchListener { _, event ->
                    if (event.actionMasked != MotionEvent.ACTION_DOWN ||
                        !event.isButtonPressed(MotionEvent.BUTTON_SECONDARY) ||
                        findChildViewUnder(event.x, event.y) != null
                    ) return@setOnTouchListener false
                    showDirectoryMenu(android.graphics.Point(event.x.toInt(), event.y.toInt()))
                    true
                }
                setOnGenericMotionListener { _, event ->
                    if (event.actionMasked != MotionEvent.ACTION_BUTTON_PRESS ||
                        event.actionButton != MotionEvent.BUTTON_SECONDARY ||
                        findChildViewUnder(event.x, event.y) != null
                    ) return@setOnGenericMotionListener false
                    if (!KotlinDesignActionMenu.isOpen) {
                        showDirectoryMenu(android.graphics.Point(event.x.toInt(), event.y.toInt()))
                    }
                    true
                }
                setOnContextClickListener {
                    if (!KotlinDesignActionMenu.isOpen) showDirectoryMenu(android.graphics.Point(width / 2, height / 2))
                    true
                }
            }
        }
        if (selectionMode == null) FileBandSelection(listView,
            pathOf = { view ->
                val holder = listView.getChildViewHolder(view)
                if (holder.bindingAdapter === directoryAdapter)
                    directoryAdapter.currentList.getOrNull(holder.bindingAdapterPosition)?.path else null
            },
            selected = { selectedPaths },
            change = { paths ->
                if (!multiSelectMode) enterMultiSelect()
                selectedPaths.clear()
                selectedPaths.addAll(paths)
                directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
                updateBatchBarState()
            },
            drag = { view, path ->
                directoryAdapter.currentList.firstOrNull { it.path == path }?.let { startDesktopDrag(view, it) } == true
            },
        )
        listMessageHost = FrameLayout(activity)
        listHost.addView(listView, FrameLayout.LayoutParams(-1, -1))
        listHost.addView(listMessageHost, FrameLayout.LayoutParams(-1, -1))
        right.addView(listHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        statusView = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(6), dp(16), dp(8))
        }
        val batchActions = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(16))
            // 全选按钮的可用描述随选择状态切换；只统计当前列表可见条目，不含 ".." 返回项。
            selectAllButton = iconAction(R.drawable.ic_select_all_24, "全选") { toggleSelectAll() }
            addView(selectAllButton, LayoutParams(dp(48), dp(48), 1f))
            addView(iconAction(R.drawable.ic_archive_24, "压缩选中项") {
                val path = zipListingPath
                if (path == null) DesktopFeedback.show(this@FileManagerPanel, "当前目录暂不可压缩") else openCompression(path, selectedPaths.toList())
            }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_send_24, "发送选中项") {
                FileShareTargets.send(activity, selectedPaths.toList())
            }, LayoutParams(dp(48), dp(48), 1f))
            addView(iconAction(R.drawable.ic_copy_24, "复制选中项") { copySelection(cut = false) }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_content_cut_24, "剪切选中项") { copySelection(cut = true) }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_paste_24, "粘贴到当前文件夹") { pasteClipboard() }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_drive_file_move_24, "移动选中项") { moveSelectionTo() }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_delete_24, "删除选中项") { confirmDeleteSelection() }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_close_24, "取消多选") { exitMultiSelect() }, LayoutParams(dp(48), dp(48), 1f).apply { leftMargin = dp(3) })
        }
        batchBar = HorizontalScrollView(activity).apply {
            visibility = GONE
            isFillViewport = true
            batchActions.minimumWidth = dp(9 * 48 + 8 * 3 + 8)
            addView(batchActions, FrameLayout.LayoutParams(-2, -2))
        }
        right.addView(batchBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(3) })
        phoneDock = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "androiddesktop-files-mobile-actions"
            setPadding(0, dp(4), 0, dp(4))
            setBackgroundColor(Material3Tokens.SurfaceContainer)
        }
        right.addView(phoneDock, LayoutParams(-1, -2))
        right.addView(statusView, LayoutParams(-1, -2))
        body.addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        previewPane = buildPreviewPane()
        body.addView(previewPane, LayoutParams(0, LayoutParams.MATCH_PARENT))
        return body
    }

    private fun buildPreviewPane(): LinearLayout = LinearLayout(activity).apply {
        orientation = VERTICAL
        visibility = GONE
        contentDescription = "androiddesktop-files-preview"
        setBackgroundResource(R.drawable.files_ui_get_info_item_single_m3)
        clipToOutline = true
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), 0, dp(4), 0)
            minimumHeight = dp(56)
        }
        previewName = TextView(activity).apply {
            textSize = 16f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        previewClose = iconAction(R.drawable.ic_close_24, "关闭预览") { closeCompactPreview() }
        header.addView(previewName, LayoutParams(0, -2, 1f))
        header.addView(previewClose, LayoutParams(dp(48), dp(48)))
        addView(header, LayoutParams(-1, -2))
        previewContent = FrameLayout(activity).apply {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(16))
            clipToOutline = true
        }
        addView(previewContent, LayoutParams(-1, 0, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        previewDetails = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        fun field(label: String, shape: Int): TextView {
            val item = activity.layoutInflater.inflate(R.layout.files_ui_get_info_item_m3, previewDetails, false)
            item.setBackgroundResource(shape)
            item.findViewById<TextView>(R.id.item_label).text = label
            previewDetails.addView(item)
            return item.findViewById<TextView>(R.id.item_value).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        }
        previewInfo = field("文件信息", R.drawable.files_ui_get_info_item_top_m3)
        previewDate = field("修改日期", R.drawable.files_ui_get_info_item_middle_m3)
        previewPath = field("位置", R.drawable.files_ui_get_info_item_bottom_m3)
        previewScroll = ScrollView(activity).apply {
            addView(previewDetails)
            isFillViewport = false
        }
        addView(previewScroll, LayoutParams(-1, dp(180)))
        previewActions = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            addView(BuiltinMaterialActions.tonal(activity).apply {
                text = "打开"
                setIconResource(R.drawable.ic_open_24)
                setOnClickListener { previewEntry?.let { openFile(it) } }
            }, LayoutParams(0, -2, 1f))
            addView(iconAction(R.drawable.ic_browser_more_24, "预览文件操作") {
                previewEntry?.let { showEntryMenu(previewActions.getChildAt(1), it) }
            }, LayoutParams(dp(48), dp(48)))
        }
        addView(previewActions, LayoutParams(-1, -2).apply {
            marginStart = dp(12)
            marginEnd = dp(8)
            bottomMargin = dp(8)
        })
        showPreview(null)
    }

    private fun syncPreviewLayout() {
        bodyContent.isVisible = !compactPreview
        toolbar.isVisible = !mobile || !compactPreview
        if (sidebarPinned) sidebar.isVisible = !compactPreview
        else if (!mobile) sidebar.isVisible = !compactLayout && !compactPreview
        else drawer.setDrawerLockMode(if (compactPreview || multiSelectMode) DrawerLayout.LOCK_MODE_LOCKED_CLOSED
            else DrawerLayout.LOCK_MODE_UNLOCKED, Gravity.START)
        previewPane.isVisible = previewVisible || compactPreview
        previewClose.isVisible = compactPreview
        (previewPane.layoutParams as LayoutParams).apply {
            width = if (compactPreview) LayoutParams.MATCH_PARENT else previewWidth
            marginStart = if (compactPreview) 0 else dp(8)
            leftMargin = 0
        }
        if (!previewPane.isVisible) stopPreviewVideo()
    }

    private fun openCompactPreview(entry: AndroidFileManagerController.FileEntry) {
        compactPreview = true
        syncPreviewLayout()
        selectForPreview(entry)
        previewClose.requestFocus()
    }

    private fun closeCompactPreview() {
        if (!compactPreview) return
        compactPreview = false
        syncPreviewLayout()
        clearPreview()
    }

    private fun buildSidebar(): View {
        val highlight = DesktopMovingHighlight(activity).apply { setColor(Material3Tokens.PrimaryContainer) }
        sidebarHighlight = highlight
        val host = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        host.addView(TextView(activity).apply {
            text = "位置"
            textSize = 14f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(3), 0, dp(6))
        })
        val scrollContent = LinearLayout(activity).apply { orientation = VERTICAL }
        sidebarRows = scrollContent
        scrollContent.addView(openFolders, LayoutParams(-1, -2))
        controller.locations.forEachIndexed { index, location ->
            if (location.restricted && !controller.locations[index - 1].restricted) {
                scrollContent.addView(TextView(activity).apply {
                    text = "Android"
                    textSize = 12f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    setPadding(dp(12), dp(10), 0, dp(3))
                })
            }
            val item = locationRow(location.label, locationIcon(location.label), location.path)
            locationButtons[location.path] = item
            scrollContent.addView(item.row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        // 回收站单独放在侧栏底部：它是删除中转站，不作为「保存/解压目标」出现在通用位置列表里。
        val trash = controller.trashLocation
        val trashItem = locationRow(trash.label, R.drawable.ic_delete_24, trash.path)
        locationButtons[trash.path] = trashItem
        scrollContent.addView(trashItem.row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        val content = FrameLayout(activity).apply {
            addView(highlight, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(56)))
            addView(scrollContent, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        host.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        scrollContent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateSelection() }
        return host
    }

    /** 侧栏位置行：Material 图标 + 文案 + 胶囊 ripple，替代原来的 Unicode 字形。 */
    private fun locationRow(label: String, iconRes: Int, path: String): LocationItem {
        val row = activity.layoutInflater.inflate(R.layout.files_ui_item_root_m3, sidebarRows, false) as LinearLayout
        val icon = row.findViewById<ImageView>(android.R.id.icon).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val text = row.findViewById<TextView>(android.R.id.title).apply {
            text = label
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }
        row.background = Material3Tokens.ripple(Color.TRANSPARENT, dp(28))
        row.contentDescription = "androiddesktop-files-location-$label"
        TooltipCompat.setTooltipText(row, label)
        row.setOnClickListener {
            if (mobile) closeLocations()
            navigate(path)
        }
        row.setOnTouchListener { _, event ->
            val directoryTab = onOpenDirectoryTab
            if (!mobile && directoryTab != null && event.actionMasked == MotionEvent.ACTION_DOWN &&
                (event.metaState and KeyEvent.META_CTRL_ON != 0 || event.isButtonPressed(MotionEvent.BUTTON_TERTIARY))) {
                directoryTab(path)
                true
            } else false
        }
        row.setOnContextClickListener {
            val directoryTab = onOpenDirectoryTab
            if (mobile || directoryTab == null) false else {
                KotlinDesignActionMenu.show(row, listOf(
                    KotlinDesignActionMenu.Item(1, activity.getString(R.string.files_tab_open_directory),
                        iconRes = R.drawable.ic_add_24) { directoryTab(path) },
                ))
                true
            }
        }
        return LocationItem(row, text, icon)
    }

    /** 侧栏位置图标按语义映射到 Material 图标库，未知位置回退文件夹图标。 */
    private fun locationIcon(label: String): Int = when {
        label == "下载" -> R.drawable.ic_download_24
        label == "图片" -> R.drawable.ic_desktop_file_image_24
        label == "视频" -> R.drawable.ic_desktop_file_video_24
        label == "音乐" -> R.drawable.ic_music_note_24
        label == "应用文档" -> R.drawable.ic_desktop_file_description_24
        label == "文档" -> R.drawable.ic_desktop_file_description_24
        label == "此电脑" || label == "桌面文件" -> R.drawable.ic_desktop_24
        else -> R.drawable.ic_folder_24
    }

    private fun buildColumnHeader(): View = LinearLayout(activity).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(16), 0, dp(8), 0)
        sortHeaders = mutableMapOf()
        addView(View(activity), LayoutParams(dp(47), 1))
        val weights = floatArrayOf(2.5f, 1.6f, 1.1f, 0.85f)
        sortLabels.keys.forEachIndexed { index, field ->
            val cell = TextView(activity).apply {
                textSize = 13f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER_VERTICAL
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                isFocusable = true
                maxLines = 1
                setPaddingRelative(if (index == 0) 0 else dp(6), 0, 0, 0)
                setBackgroundResource(R.drawable.files_ui_header_cell_background)
                setOnClickListener { sortBy(field) }
            }
            sortHeaders[cell] = field
            addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, weights[index]))
        }
        if (selectionMode == null) addView(View(activity), LayoutParams(dp(48), 1))
    }

    private fun sortItems() = sortLabels.entries.mapIndexed { index, (field, label) ->
        val arrow = if (sort.ascending) " ↑" else " ↓"
        KotlinDesignActionMenu.Item(20 + index, if (field == sort.field) label + arrow else label,
            iconRes = if (field == sort.field) R.drawable.ic_check_24 else null) { sortBy(field) }
    }

    private fun sortBy(field: AndroidFileManagerController.SortField) {
        sort = sort.next(field)
        saveSortPreference()
        updateSortHeaders()
        loadCurrent()
    }

    /** 读取持久化的排序偏好；字段名非法时回退默认名称升序。 */
    private fun loadSortPreference(): AndroidFileManagerController.SortState {
        val field = runCatching {
            AndroidFileManagerController.SortField.valueOf(
                sortPrefs.getString(KEY_SORT_FIELD, AndroidFileManagerController.SortField.Name.name)
                    ?: AndroidFileManagerController.SortField.Name.name,
            )
        }.getOrDefault(AndroidFileManagerController.SortField.Name)
        val ascending = sortPrefs.getBoolean(KEY_SORT_ASCENDING, true)
        return AndroidFileManagerController.SortState(field, ascending)
    }

    private fun saveSortPreference() {
        sortPrefs.edit().putString(KEY_SORT_FIELD, sort.field.name).putBoolean(KEY_SORT_ASCENDING, sort.ascending).apply()
    }

    private fun updateSortHeaders() {
        val arrow = if (sort.ascending) " ↑" else " ↓"
        sortHeaders.forEach { (view, field) ->
            view.text = sortLabels.getValue(field) + if (sort.field == field) arrow else ""
            view.setTextColor(if (sort.field == field) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
        }
        TooltipCompat.setTooltipText(sortButton, "排序 · ${sortLabels[sort.field]}$arrow")
    }

    private fun navigate(path: String, addHistory: Boolean = true) {
        if (disposed) return
        if (multiSelectMode) exitMultiSelect()
        if (compactLayout && shortSearchVisible) toggleShortSearch()
        clearPreview()
        if (addHistory && path != currentPath) {
            history.addLast(currentPath)
            forwardHistory.clear()
        }
        currentPath = path
        applicationDocumentsLocation = false
        onLocationChanged?.invoke(path)
        listView.scrollToPosition(0)
        currentParentPath = null
        if (searchInputOrNull()?.text?.isNotEmpty() == true) searchInput.setText("")
        searchRunnable?.let(mainHandler::removeCallbacks)
        searchRunnable = null
        pathView.show(path)
        updateSelection()
        updateAccessBar()
        loadCurrent()
    }

    private fun goBack() {
        if (compactPreview) return closeCompactPreview()
        if (history.isEmpty()) return
        forwardHistory.addLast(currentPath)
        navigate(history.removeLast(), addHistory = false)
    }

    private fun goForward() {
        if (forwardHistory.isEmpty()) return
        if (compactPreview) closeCompactPreview()
        history.addLast(currentPath)
        navigate(forwardHistory.removeLast(), addHistory = false)
    }

    private fun refresh() {
        if (disposed) return
        loadCurrent()
    }

    private fun loadCurrent() {
        val query = searchInputOrNull()?.text?.toString().orEmpty().trim()
        val requestGeneration = ++generation
        val requestPath = currentPath
        zipListingPath = null
        setActionEnabled(zipButton, false)
        createFolderButton?.let { setActionEnabled(it, false) }
        updatePasteButton()
        showLoading(if (query.isEmpty()) "正在读取目录…" else "正在搜索…")
        val callback: (Result<AndroidFileManagerController.DirectoryListing>) -> Unit = callback@{ result ->
            if (disposed || requestGeneration != generation) return@callback
            result.onSuccess { listing ->
                currentParentPath = listing.parentPath
                applicationDocumentsLocation = listing.applicationDocuments
                updateAccessBar()
                pathView.show(currentPath)
                renderListing(listing, query) {
                    if (!disposed && generation == requestGeneration && currentPath == requestPath) {
                        val normal = !controller.isInTrash(listing.path)
                        createFolderButton?.let { setActionEnabled(it, normal) }
                        if (normal && !isRestrictedPath(listing.path)) {
                            zipListingPath = listing.path
                            setActionEnabled(zipButton, true)
                        }
                    }
                }
                updateNavigationButtons()
            }.onFailure { error ->
                renderError(error.message ?: error.javaClass.simpleName)
                updateNavigationButtons()
            }
        }
        when {
            requestPath == controller.trashRoot.path && selectionMode == null && !controller.hasBroadStorageAccess() ->
                callback(Result.success(AndroidFileManagerController.DirectoryListing(requestPath, controller.sharedRoot.path, emptyList())))
            query.isEmpty() -> controller.listDirectory(requestPath, sort, callback)
            else -> controller.search(requestPath, query, sort, callback)
        }
    }

    private fun scheduleSearch() {
        if (!::searchInput.isInitialized || disposed) return
        searchRunnable?.let(mainHandler::removeCallbacks)
        searchRunnable = Runnable { loadCurrent() }.also { mainHandler.postDelayed(it, SEARCH_DEBOUNCE_MS) }
    }

    private fun renderListing(listing: AndroidFileManagerController.DirectoryListing, query: String, onCommitted: () -> Unit) {
        val visibleEntries = selectionMode?.let { mode ->
            listing.entries.filter { it.isDirectory || mode.extensions.isEmpty() ||
                it.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in mode.extensions }
        } ?: listing.entries
        val showTrash = selectionMode == null && listing.path == controller.trashRoot.path
        if (showTrash) {
            shortcutAdapter.show(desktopTrashRows(controller.desktopTrash, query))
            if (listView.adapter !== trashList) listView.adapter = trashList
        } else if (listView.adapter !== directoryAdapter) {
            listView.adapter = directoryAdapter
            shortcutAdapter.show(emptyList())
        }
        pageMotion.prepare(listing.path)
        directoryAdapter.submitList(visibleEntries) { onCommitted() }
        previewEntry?.let { old ->
            val refreshed = visibleEntries.firstOrNull { it.path == old.path }
            if (refreshed == null) {
                clearPreview()
            } else {
                previewEntry = refreshed
                if (refreshed != old && selectionMode?.multiple == false && pickerSelection.containsKey(old.path)) {
                    pickerSelection[refreshed.path] = refreshed
                    selectionMode.onSelectionChanged(listOf(refreshed))
                }
            }
        }
        if (selectionMode?.multiple == true) {
            var changed = false
            visibleEntries.forEach { entry ->
                if (pickerSelection.containsKey(entry.path) && pickerSelection[entry.path] != entry) {
                    pickerSelection[entry.path] = entry
                    changed = true
                }
            }
            if (changed) selectionMode.onSelectionChanged(pickerSelection.values.toList())
        }
        if (multiSelectMode) {
            val existing = listing.entries.mapTo(HashSet()) { it.path }
            selectedPaths.retainAll(existing)
        }
        listMessageHost.removeAllViews()
        if (visibleEntries.isEmpty() && (!showTrash || shortcutAdapter.itemCount == 0)) {
            listMessageHost.addView(DirectoryMessage(activity, query))
        }
        val dirs = visibleEntries.count { it.isDirectory }
        val files = visibleEntries.size - dirs
        statusView.text = buildString {
            val desktopCount = if (showTrash) shortcutAdapter.shortcutCount else 0
            append("${visibleEntries.size + desktopCount} 个项目")
            if (desktopCount > 0) append(" · $desktopCount 个桌面项目")
            if (showTrash && !accessBar.isVisible && accessButton.isVisible) append(" · 可在更多选项中授权查看回收文件")
            if (!showTrash || visibleEntries.isNotEmpty()) append(" · $dirs 个文件夹 · $files 个文件")
            listing.searchedNodes?.let { append(" · 已扫描 $it 项") }
            if (isRestrictedPath(currentPath)) append(" · Android 受限目录")
        }
        baseStatusText = statusView.text.toString()
        if (multiSelectMode) updateBatchBarState()
    }

    private inner class FileListAdapter : ListAdapter<AndroidFileManagerController.FileEntry, RecyclerView.ViewHolder>(
        object : DiffUtil.ItemCallback<AndroidFileManagerController.FileEntry>() {
            override fun areItemsTheSame(old: AndroidFileManagerController.FileEntry, new: AndroidFileManagerController.FileEntry) = old.path == new.path
            override fun areContentsTheSame(old: AndroidFileManagerController.FileEntry, new: AndroidFileManagerController.FileEntry) = old == new
        },
    ) {
        override fun getItemViewType(position: Int): Int = if (gridMode && !ultraCompactPickerLayout) VIEW_TYPE_GRID else VIEW_TYPE_LIST

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val grid = type == VIEW_TYPE_GRID
            return DocumentHolder(activity.layoutInflater.documentRow(parent, grid), grid)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder as DocumentHolder).bind(getItem(position))
        }
    }

    private inner class DesktopTrashAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<DesktopTrashRow> = emptyList()
        var shortcutCount = 0
            private set

        fun show(items: List<DesktopTrashRow>) {
            rows = items
            shortcutCount = items.count { it.entry != null }
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int): Int = when {
            rows[position].entry == null -> VIEW_TYPE_ACTION
            gridMode -> VIEW_TYPE_GRID
            else -> VIEW_TYPE_LIST
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
            if (type == VIEW_TYPE_ACTION) {
                val button = BuiltinMaterialActions.text(activity).apply {
                    layoutParams = RecyclerView.LayoutParams(-1, -2)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    iconTint = ColorStateList.valueOf(Material3Tokens.Primary)
                    isAllCaps = false
                }
                return object : RecyclerView.ViewHolder(button) {}
            }
            val grid = type == VIEW_TYPE_GRID
            return DocumentHolder(activity.layoutInflater.documentRow(parent, grid), grid, shortcut = true)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (holder is DocumentHolder) {
                holder.bindShortcut(row)
            } else {
                (holder.itemView as MaterialButton).apply {
                    text = row.label
                    setIconResource(row.icon)
                    setOnClickListener { row.action() }
                }
            }
        }
    }

    /** 回收站的快捷方式也使用相同的 DocumentsUI 列表行、表格列和网格卡片。 */
    private inner class DocumentHolder(view: View, private val grid: Boolean, shortcut: Boolean = false) :
        RecyclerView.ViewHolder(view) {
        private lateinit var entry: AndroidFileManagerController.FileEntry
        private val glyph = view.findViewById<ImageView>(if (grid) R.id.icon_mime_lg else R.id.icon_mime)
        private val thumbnail = view.findViewById<ImageView>(R.id.icon_thumb)
        private val iconFrame = view.findViewById<View>(R.id.icon)
        private val title = view.findViewById<TextView>(android.R.id.title)
        private val metadata = view.findViewById<TextView>(if (grid) R.id.details else R.id.metadata)
        private val columns = view.findViewById<View>(R.id.files_ui_detail_columns)
        private val gridDate = view.findViewById<TextView>(R.id.date)
        private val bullet = view.findViewById<TextView>(R.id.bullet)
        private val gridChoice = view.findViewById<ImageView>(R.id.selection_circle)
        private val selectedIcon = view.findViewById<ImageView>(R.id.icon_check)
        private val date = view.findViewById<TextView>(R.id.files_ui_date)
        private val type = view.findViewById<TextView>(R.id.files_ui_type)
        private val size = view.findViewById<TextView>(R.id.files_ui_size)
        private val check = view.findViewById<MaterialCheckBox>(R.id.files_ui_check)
        private val more = view.findViewById<FrameLayout>(R.id.preview_icon)
        private val card = glyph.parent as com.google.android.material.card.MaterialCardView
        private var thumbGeneration = 0

        init {
            // 单行居中的网格标题按卡片可用宽度排版，窗口首次绘制前也不依赖水平滚动校正。
            if (grid) title.setHorizontallyScrolling(false)
            more.isVisible = selectionMode == null
            selectedIcon.imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            if (!shortcut) {
                more.setOnClickListener { showEntryMenu(it, entry) }
                bindInteractions(view)
            }
        }

        fun bindShortcut(row: DesktopTrashRow) {
            val shortcut = requireNotNull(row.entry)
            itemView.contentDescription = "${shortcut.title} · ${row.label}"
            title.text = shortcut.title
            title.setTextColor(Material3Tokens.OnSurface)
            metadata.setTextColor(Material3Tokens.OnSurfaceVariant)
            val label = if (grid) row.label.removePrefix("桌面") else row.label
            val deleted = if (grid) DateFormat.format("yy-MM-dd", Date(shortcut.deletedAt)).toString()
                else formatDate(shortcut.deletedAt)
            bindDetails(label, "", deleted)
            gridChoice?.isVisible = false
            selectedIcon.alpha = 0f
            card.setCardBackgroundColor(Material3Tokens.PrimaryContainer)
            glyph.setImageResource(row.icon)
            glyph.imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
            if (!grid) glyph.setPadding(dp(5), dp(5), dp(5), dp(5))
            more.contentDescription = "回收站操作 ${shortcut.title}"
            more.setOnClickListener { row.action() }
            itemView.setOnClickListener { row.action() }
            itemView.setOnLongClickListener { it.performClick() }
            itemView.setOnContextClickListener { it.performClick() }
        }

        private fun bindInteractions(view: View) = with(view) {
            setOnClickListener {
                if (multiSelectMode) { toggleSelected(entry); return@setOnClickListener }
                when {
                    entry.isDirectory -> navigate(entry.path)
                    selectionMode?.multiple == true -> togglePickerSelection(entry)
                    selectionMode != null -> selectForPreview(entry)
                    mobile && when (FileFormatRegistry.family(entry.name)) {
                        FileFamily.Image, FileFamily.Video -> true
                        else -> false
                    } -> openCompactPreview(entry)
                    previewVisible && previewEntry?.path == entry.path -> openFile(entry)
                    previewVisible -> selectForPreview(entry)
                    else -> openFile(entry)
                }
            }
            setOnLongClickListener {
                if (selectionMode != null) return@setOnLongClickListener false
                if (entry.path !in selectedPaths) return@setOnLongClickListener false
                showEntryMenu(this, entry)
                true
            }
            setOnContextClickListener {
                if (selectionMode != null) return@setOnContextClickListener false
                if (!KotlinDesignActionMenu.isOpen) showEntryMenu(this, entry)
                true
            }
            var mouseDown = false
            var startX = 0f
            var startY = 0f
            val slop = ViewConfiguration.get(activity).scaledTouchSlop
            setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (selectionMode == null && event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                            showEntryMenu(target, entry, android.graphics.Point(event.x.toInt(), event.y.toInt()))
                            return@setOnTouchListener true
                        }
                        if (!mobile && entry.isDirectory && event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                            onOpenDirectoryTab?.let { open ->
                                open(entry.path)
                                return@setOnTouchListener true
                            }
                        }
                        mouseDown = selectionMode == null && event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                            event.buttonState and MotionEvent.BUTTON_PRIMARY != 0
                        startX = event.rawX; startY = event.rawY
                        if (mouseDown) target.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (mouseDown && kotlin.math.hypot(event.rawX - startX, event.rawY - startY) > slop) {
                            mouseDown = false
                            target.parent.requestDisallowInterceptTouchEvent(false)
                            return@setOnTouchListener startDesktopDrag(target, entry)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mouseDown = false
                        target.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
        }

        fun bind(value: AndroidFileManagerController.FileEntry) {
            val newItem = !::entry.isInitialized || entry != value
            entry = value
            val pickerSelected = selectionMode?.multiple == true && pickerSelection.containsKey(value.path)
            val singleSelected = selectionMode?.multiple == false && pickerSelection.containsKey(value.path)
            val checked = value.path in selectedPaths || pickerSelected
            val selected = checked || singleSelected ||
                (!multiSelectMode && previewVisible && selectionMode == null && previewEntry?.path == value.path)
            val showCheck = multiSelectMode || (selectionMode?.multiple == true && !value.isDirectory)
            itemView.contentDescription = if (pickerSelected) activity.getString(R.string.app_file_picker_selected, value.name)
                else "${if (value.isDirectory) "文件夹" else "文件"} ${value.name}"
            itemView.isActivated = checked || singleSelected
            itemView.isSelected = selected
            more.contentDescription = "文件操作 ${value.name}"
            if (grid) {
                val target = if (mobile) dp(48) else resources.getDimensionPixelSize(R.dimen.button_container_size)
                if (more.layoutParams.width != target) {
                    more.layoutParams = more.layoutParams.apply { width = target; height = target }
                }
            }
            check.isVisible = showCheck
            check.isChecked = checked
            gridChoice?.isVisible = singleSelected
            selectedIcon.alpha = if (singleSelected) 1f else 0f
            val showSource = if (singleSelected && !grid) 0f else 1f
            glyph.alpha = showSource
            thumbnail.alpha = showSource
            iconFrame?.isVisible = !showCheck
            title.text = value.name
            title.alpha = if (value.hidden) 0.64f else 1f
            title.setTextColor(if (selected) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface)
            metadata.setTextColor(if (selected) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurfaceVariant)
            val kind = if (value.isDirectory) "文件夹" else fileType(value.name)
            val bytes = if (value.isDirectory) "" else value.size?.let(::formatBytes).orEmpty()
            bindDetails(kind, bytes, formatDate(value.modifiedAt))
            if (newItem) bindThumbnail(value)
        }

        private fun bindDetails(kind: String, bytes: String, modified: String) {
            columns?.isVisible = detailedList
            date?.text = modified
            type?.text = kind
            size?.text = bytes
            val showDate = grid && !ultraCompactPickerLayout && modified.isNotBlank()
            gridDate?.apply {
                isVisible = showDate
                text = modified.substringBefore(' ')
                setTextColor(metadata.currentTextColor)
            }
            bullet?.isVisible = showDate
            metadata.isVisible = (grid || !detailedList) && !ultraCompactPickerLayout
            metadata.text = if (grid) bytes.ifEmpty { kind } else {
                listOf(bytes.ifEmpty { kind }, modified).filter(String::isNotEmpty).joinToString("  ·  ")
            }
            if (!grid) {
                itemView.minimumHeight = when {
                    ultraCompactPickerLayout -> dp(if (mobile) 48 else 44)
                    mobile -> maxOf(dp(64), title.lineHeight + metadata.lineHeight + dp(16))
                    else -> resources.getDimensionPixelSize(R.dimen.files_ui_list_item_height_m3)
                }
            }
        }

        private fun bindThumbnail(value: AndroidFileManagerController.FileEntry) {
            val generation = ++thumbGeneration
            val (fill, tint) = when {
                value.isDirectory -> Material3Tokens.PrimaryContainer to Material3Tokens.OnPrimaryContainer
                FileFormatRegistry.family(value.name) in listOf(FileFamily.Audio, FileFamily.Video, FileFamily.Image) ->
                    Material3Tokens.TertiaryContainer to Material3Tokens.OnTertiaryContainer
                else -> Material3Tokens.SecondaryContainer to Material3Tokens.OnSecondaryContainer
            }
            card.setCardBackgroundColor(fill)
            glyph.setImageResource(if (value.isDirectory) R.drawable.ic_folder_24 else FileFormatRegistry.iconRes(value.name))
            glyph.imageTintList = ColorStateList.valueOf(tint)
            glyph.isVisible = true
            if (!grid) glyph.setPadding(dp(5), dp(5), dp(5), dp(5))
            thumbnail.setImageDrawable(null)
            if (value.isDirectory) return
            thumbnailLoader.load(value.path, value.name, value.modifiedAt, value.size, dp(if (grid) 112 else 64)) { bitmap ->
                if (generation != thumbGeneration || bitmap == null) return@load
                thumbnail.scaleType = if (thumbnailLoader.kindOf(value.name) == FileThumbnailLoader.Kind.Apk)
                    ImageView.ScaleType.CENTER_INSIDE else ImageView.ScaleType.CENTER_CROP
                thumbnail.setImageBitmap(bitmap)
                glyph.isVisible = false
            }
        }
    }

    private fun startDesktopDrag(source: View, entry: AndroidFileManagerController.FileEntry): Boolean {
        if (controller.isInTrash(entry.path)) {
            statusView.text = "回收站内的项目不能建立桌面引用，请先还原"
            DesktopFeedback.show(this@FileManagerPanel, "回收站内的项目不能建立桌面引用，请先还原")
            return false
        }
        val group = if (entry.path in selectedPaths) selectedEntries() else listOf(entry)
        if (group.isEmpty()) return false
        val started = DesktopFileDrag(group.map { DesktopFileDragItem(it.path, it.name) }).startFrom(source)
        statusView.text = if (started) "拖到桌面空白处或虚拟文件夹建立引用，原文件保留在原位置" else "无法开始拖动文件"
        return started
    }

    private fun showLoading(message: String) {
        if (directoryAdapter.itemCount == 0) {
            listMessageHost.removeAllViews()
            listMessageHost.addView(loadingLabel(message))
        }
        statusView.text = message
        baseStatusText = message
    }

    private fun renderError(message: String) {
        if (previewEntry != null) clearPreview()
        if (listView.adapter !== directoryAdapter) listView.adapter = directoryAdapter
        directoryAdapter.submitList(emptyList())
        listMessageHost.removeAllViews()
        val box = LinearLayout(activity).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(20))
        }
        box.addView(TextView(activity).apply {
            text = "无法读取此位置"
            textSize = 14f
            setTextColor(Material3Tokens.Warning)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        box.addView(TextView(activity).apply {
            text = message
            textSize = 10f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, dp(8))
        })
        val restricted = isRestrictedPath(currentPath)
        box.addView(MaterialButton(activity).apply {
            text = if (restricted) "授权 Android/data 访问" else "授予文件访问权限"
            setOnClickListener { if (restricted) requestRestrictedAccess() else controller.requestBroadStorageAccess() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        listMessageHost.addView(box, FrameLayout.LayoutParams(-1, -2))
        statusView.text = message
        baseStatusText = message
        onMessage("文件管理器：$message")
    }

    private fun loadingLabel(message: String): View = TextView(activity).apply {
        text = message
        textSize = 11f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(34), dp(10), dp(34))
    }

    private fun updateAccessBar() {
        if (!::accessBar.isInitialized) return
        val documentsPath = controller.documentsRoot.absolutePath
        if (applicationDocumentsLocation || currentPath == documentsPath || currentPath.startsWith(documentsPath + File.separator)) {
            accessText.text = "应用文档：可直接读取和保存，无需共享存储授权"
            accessButton.visibility = View.GONE
            accessBar.background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(10))
        } else if (controller.isAswDrivePath(currentPath)) {
            accessText.text = "ASW C 盘：应用可直接访问的 Windows 文件"
            accessButton.visibility = View.GONE
            accessBar.background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(10))
        } else if (isRestrictedPath(currentPath)) {
            val state = controller.restrictedAccessState()
            accessText.text = when {
                state.granted -> "Android/data：${state.message}"
                else -> state.message
            }
            accessButton.visibility = if (state.granted) View.GONE else View.VISIBLE
            accessButton.text = when (state.state) {
                "permissionRequired" -> "授权 Shizuku"
                "denied" -> "重新授权"
                else -> "查看授权"
            }
            accessButton.setOnClickListener { requestRestrictedAccess() }
            accessBar.background = Material3Tokens.surface(
                if (state.granted) Material3Tokens.SecondaryContainer else Material3Tokens.TertiaryContainer,
                dp(10),
            )
        } else {
            val granted = controller.hasBroadStorageAccess()
            accessText.text = when {
                granted -> "已获得共享存储访问权限"
                currentPath == controller.trashRoot.path -> "桌面项目可直接还原。授权后可查看共享存储中的回收文件。"
                else -> "共享存储需要“所有文件访问权限”才能像桌面文件管理器一样浏览目录"
            }
            accessButton.visibility = if (granted) View.GONE else View.VISIBLE
            accessButton.text = "授权"
            accessButton.setOnClickListener { controller.requestBroadStorageAccess() }
            accessBar.background = Material3Tokens.surface(
                if (granted) Material3Tokens.SecondaryContainer else Material3Tokens.TertiaryContainer,
                dp(10),
            )
        }
        accessText.setTextColor(
            if (accessButton.visibility == View.VISIBLE) Material3Tokens.OnTertiaryContainer
            else Material3Tokens.OnSecondaryContainer
        )
        syncAccessBarVisibility()
    }

    private fun syncAccessBarVisibility() {
        accessBar.isVisible = !ultraCompactPickerLayout && !shortLayout && accessButton.isVisible
        TooltipCompat.setTooltipText(statusView, accessText.text)
    }

    private fun requestRestrictedAccess() {
        controller.requestRestrictedAccess { state ->
            updateAccessBar()
            DesktopFeedback.show(this@FileManagerPanel, state.message)
            onMessage("文件管理器 Android/data 权限：${state.message}")
            if (state.granted) refresh()
        }
    }

    private fun materialNameInput(label: String, initialValue: String = ""): Pair<TextInputLayout, TextInputEditText> {
        // 新建文件夹 / 重命名共用的 Material 描边胶囊输入框。
        val layout = MaterialSurfaceControls.inputField(activity, hint = label, contentDescription = label)
        val input = requireNotNull(layout.editText as? TextInputEditText)
        input.apply {
            setText(initialValue)
            setSelectAllOnFocus(true)
        }
        return layout to input
    }

    private fun showCreateFolderDialog(directory: String = currentPath) {
        val (inputLayout, input) = materialNameInput("文件夹名称")
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "新建文件夹",
                content = inputLayout,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("create", "创建") {
                    controller.createFolder(directory, input.text?.toString().orEmpty()) { result ->
                        result.onSuccess {
                            DesktopFeedback.show(this@FileManagerPanel, "文件夹已创建")
                            controller.directoryChanged(directory)
                        }.onFailure { showOperationError("创建失败", it) }
                    }
                },
                preferredWidthDp = 430,
                preferredHeightDp = 260,
            ),
        )
    }

    private fun showRenameDialog(entry: AndroidFileManagerController.FileEntry) {
        val (inputLayout, input) = materialNameInput("新名称", entry.name)
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "重命名",
                content = inputLayout,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("save", "保存") {
                    controller.rename(entry, input.text?.toString().orEmpty()) { result ->
                        result.onSuccess { refresh() }.onFailure { showOperationError("重命名失败", it) }
                    }
                },
                preferredWidthDp = 430,
                preferredHeightDp = 260,
            ),
        )
    }

    private fun confirmDelete(entry: AndroidFileManagerController.FileEntry) {
        val inTrash = controller.isInTrash(entry.path)
        val permanent = inTrash || controller.deleteSkipsTrash(entry.path)
        val message = when {
            inTrash -> "该项已在回收站内，永久删除后无法恢复。"
            permanent -> "Android/data 受限目录内的项目只能直接删除，永久删除后无法恢复。"
            entry.isDirectory -> "文件夹及其中内容将移入「回收站」位置，可在其中移回原处。"
            else -> "文件将移入「回收站」位置，可在其中移回原处。"
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "删除“${entry.name}”？",
                message = message,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("delete", if (permanent) "永久删除" else "删除") {
                    controller.delete(entry) { result ->
                        result.onSuccess {
                            DesktopFeedback.show(this@FileManagerPanel, if (permanent) "已永久删除" else "已移入回收站")
                            if (!permanent) controller.directoryChanged(controller.trashRoot.path)
                            refresh()
                        }.onFailure { showOperationError("删除失败", it) }
                    }
                },
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }

    private fun enterMultiSelect() {
        multiSelectMode = true
        selectedPaths.clear()
        batchBar.visibility = View.VISIBLE
        if (mobile) {
            syncSearchVisibility()
            syncPreviewLayout()
        }
        updatePasteButton()
        updateBatchBarState()
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    private fun exitMultiSelect() {
        multiSelectMode = false
        selectedPaths.clear()
        if (::batchBar.isInitialized) batchBar.visibility = View.GONE
        if (mobile) {
            syncSearchVisibility()
            syncPreviewLayout()
        }
        if (::statusView.isInitialized && baseStatusText.isNotEmpty()) statusView.text = baseStatusText
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    private fun toggleSelected(entry: AndroidFileManagerController.FileEntry) {
        if (!multiSelectMode) enterMultiSelect()
        if (!selectedPaths.add(entry.path)) selectedPaths.remove(entry.path)
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
        updateBatchBarState()
    }

    /** 一次选中当前列表全部可见条目（返回项 ".." 不会进入列表，天然排除）。 */
    private fun toggleSelectAll() {
        if (!multiSelectMode) enterMultiSelect()
        val allPaths = directoryAdapter.currentList.map { it.path }
        val allSelected = allPaths.isNotEmpty() && selectedPaths.containsAll(allPaths)
        selectedPaths.clear()
        if (!allSelected) selectedPaths.addAll(allPaths)
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
        updateBatchBarState()
    }

    /** 刷新全选按钮文案与状态行选择计数。 */
    private fun updateBatchBarState() {
        if (!::selectAllButton.isInitialized) return
        val allPaths = directoryAdapter.currentList.map { it.path }
        val allSelected = allPaths.isNotEmpty() && selectedPaths.containsAll(allPaths)
        selectAllButton.contentDescription = if (allSelected) "取消全选" else "全选"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            selectAllButton.tooltipText = selectAllButton.contentDescription
        }
        if (multiSelectMode) {
            syncMobileTitle()
            statusView.text = when {
                selectedPaths.isNotEmpty() -> "已选择 ${selectedPaths.size} 项"
                baseStatusText.isNotEmpty() -> baseStatusText
                else -> "已选择 0 项"
            }
        }
    }

    /** 收集选中项对应的完整 FileEntry（从当前列表取，保证元数据齐全）。 */
    private fun selectedEntries(): List<AndroidFileManagerController.FileEntry> =
        directoryAdapter.currentList.filter { selectedPaths.contains(it.path) }

    private fun copySelection(cut: Boolean) {
        val entries = selectedEntries()
        if (entries.isEmpty()) { DesktopFeedback.show(this@FileManagerPanel, "请先选择项目"); return }
        fileClipboard = cut to entries.map { it.path }
        updatePasteButton()
        DesktopFeedback.show(this@FileManagerPanel, if (cut) "已剪切 ${entries.size} 项" else "已复制 ${entries.size} 项")
    }

    private fun updatePasteButton() {
        if (!::pasteButton.isInitialized) return
        setActionEnabled(pasteButton, fileClipboard != null && !controller.isInTrash(currentPath))
    }

    private fun pasteClipboard() {
        if (controller.isInTrash(currentPath)) return
        val (cut, paths) = fileClipboard ?: return
        if (paths.isEmpty()) return
        val destination = currentPath
        if (paths.any { File(it).isDirectory && destination.startsWith(File(it).absolutePath + File.separator) }) {
            DesktopFeedback.show(this@FileManagerPanel, "不能把文件夹粘贴到其自身内部"); return
        }
        val total = paths.size
        val names = paths.map { File(it).name }
        var remaining = total
        var failed = 0
        var done = 0
        val action = if (cut) "移动" else "复制"
        statusView.text = "正在处理 1/$total：${names.first()}"
        paths.forEach { path ->
            val finish: (Result<String>) -> Unit = { result ->
                result.onFailure { failed++ }
                done++
                if (--remaining == 0) {
                    if (cut && failed == 0) fileClipboard = null
                    updatePasteButton()
                    refresh()
                    DesktopFeedback.show(this@FileManagerPanel, if (failed == 0) "已$action ${paths.size} 项" else "${action}完成，$failed 项失败", longDuration = failed > 0)
                } else {
                    // 每完成一项刷新一次进度文案，指向下一项待处理文件名。
                    statusView.text = "正在处理 ${done + 1}/$total：${names.getOrElse(done) { names.last() }}"
                }
            }
            if (cut) controller.move(path, destination, finish) else controller.copy(path, destination, finish)
        }
    }

    private fun confirmDeleteSelection() {
        val entries = selectedEntries()
        if (entries.isEmpty()) { DesktopFeedback.show(this@FileManagerPanel, "请先选择项目"); return }
        val inTrash = entries.all { controller.isInTrash(it.path) }
        val anyRestricted = entries.any { controller.deleteSkipsTrash(it.path) }
        val permanent = inTrash || entries.all { controller.deleteSkipsTrash(it.path) }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "删除选中的 ${entries.size} 项？",
                message = if (inTrash) "选中项已在回收站内，永久删除后无法恢复。"
                    else if (permanent) "选中项位于 Android/data 受限目录，只能直接删除，无法恢复。"
                    else buildString {
                        append("选中项将移入「回收站」位置（含文件夹及内容），可在其中移回原处。")
                        if (anyRestricted) append("\n注意：其中 Android/data 受限目录的项目只能直接删除，无法恢复。")
                    },
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("delete", if (permanent) "永久删除" else "删除") {
                    var remaining = entries.size
                    var failed = 0
                    entries.forEach { entry ->
                        controller.delete(entry) { result ->
                            result.onFailure { failed++ }
                            if (--remaining == 0) {
                                exitMultiSelect()
                                refresh()
                                if (!permanent && failed < entries.size) controller.directoryChanged(controller.trashRoot.path)
                                val done = if (permanent) "已永久删除" else "已移入回收站"
                                DesktopFeedback.show(this@FileManagerPanel, if (failed == 0) done else "删除完成，$failed 项失败", longDuration = failed > 0)
                            }
                        }
                    }
                },
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }

    /** 选择一个已有目录作为批量移动目标（只列可直接访问的位置与子文件夹）。 */
    private fun moveSelectionTo() {
        val entries = selectedEntries()
        if (entries.isEmpty()) { DesktopFeedback.show(this@FileManagerPanel, "请先选择项目"); return }
        fun choose(path: String) {
            controller.listDirectory(path) { result ->
                result.onFailure { showOperationError("读取目标目录", it) }.onSuccess { listing ->
                    val rows = buildList {
                        listing.parentPath?.takeIf { it != path }?.let { add("上一级" to it) }
                        controller.locations.filter { it.path != path && !it.restricted }.forEach { add("位置：${it.label}" to it.path) }
                        // 排除选中项自身及其子目录，避免把文件夹移动进自己。
                        val blocked = entries.map { it.path }
                        listing.entries.filter { it.isDirectory && blocked.none { parent -> it.path == parent || it.path.startsWith(parent + File.separator) } }
                            .forEach { add("文件夹：${it.name}" to it.path) }
                    }
                    dialogHost.showDesktopMaterialDialog(
                        DesktopMaterialDialogSpec(
                            title = "移动到 · ${compactPath(path)}",
                            message = "选择目标文件夹，或直接移动到当前位置。",
                            items = rows.map { (label, target) ->
                                DesktopMaterialDialogItem(label, onClick = {
                                    choose(target)
                                })
                            },
                            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                            positiveAction = DesktopMaterialDialogAction("here", "在此移动") { moveInto(path, entries) },
                            preferredHeightDp = 480,
                        ),
                    )
                }
            }
        }
        if (isRestrictedPath(currentPath)) choose(controller.documentsRoot.absolutePath) else choose(currentPath)
    }

    private fun moveInto(destination: String, entries: List<AndroidFileManagerController.FileEntry>) {
        if (entries.any { it.isDirectory && destination.startsWith(it.path + File.separator) }) {
            DesktopFeedback.show(this@FileManagerPanel, "不能把文件夹移动到其自身内部"); return
        }
        val total = entries.size
        var remaining = total
        var failed = 0
        var done = 0
        statusView.text = "正在处理 1/$total：${entries.first().name}"
        entries.forEach { entry ->
            controller.move(entry.path, destination) { result ->
                result.onFailure { failed++ }
                done++
                if (--remaining == 0) {
                    exitMultiSelect()
                    refresh()
                    DesktopFeedback.show(this@FileManagerPanel, if (failed == 0) "已移动 ${entries.size} 项" else "移动完成，$failed 项失败", longDuration = failed > 0)
                } else {
                    statusView.text = "正在处理 ${done + 1}/$total：${entries.getOrElse(done) { entries.last() }.name}"
                }
            }
        }
    }

    private fun directoryActions(directory: String = currentPath): List<KotlinDesignActionMenu.Item> {
        if (controller.isInTrash(directory) || createFolderButton?.isEnabled != true) return emptyList()
        val direct = !isRestrictedPath(directory)
        val actions = creationItems(
            onFolder = { showCreateFolderDialog(directory) },
            onFile = if (!direct) null else { kind ->
                showNewFileDialog(activity, dialogHost, controller, directory, kind) { file ->
                    DesktopFeedback.show(this@FileManagerPanel, "已创建 ${file.name}")
                }
            },
            onArchive = if (directory == currentPath && zipListingPath == directory) {
                { openCompression(directory, selectedPaths.toList()) }
            } else null,
        )
        if (fileClipboard == null || directory != currentPath) return actions
        return actions + KotlinDesignActionMenu.Item(4, "粘贴", iconRes = R.drawable.ic_paste_24) { pasteClipboard() }
    }

    private fun showDirectoryMenu(point: android.graphics.Point) {
        val actions = directoryActions() + listOf(
            KotlinDesignActionMenu.Item(71, "排序", groupId = 1, iconRes = R.drawable.ic_sort_24, children = sortItems()),
            KotlinDesignActionMenu.Item(72, if (gridMode) "列表视图" else "网格视图", groupId = 1,
                iconRes = if (gridMode) R.drawable.ic_view_list_24 else R.drawable.ic_view_grid_24) { toggleViewMode() },
            KotlinDesignActionMenu.Item(73, "刷新", groupId = 1, iconRes = R.drawable.ic_refresh_24) { refresh() },
        )
        KotlinDesignActionMenu.show(listView, actions, Gravity.START, point)
    }

    private fun showEntryMenu(
        anchor: View,
        entry: AndroidFileManagerController.FileEntry,
        point: android.graphics.Point? = null,
    ) {
        val items = buildList {
            if (controller.isInTrash(entry.path)) {
                add(KotlinDesignActionMenu.Item(11, "还原", iconRes = R.drawable.ic_open_24) {
                    controller.restoreFromTrash(entry) { result ->
                        result.onSuccess {
                            DesktopFeedback.show(this@FileManagerPanel, "已还原")
                            controller.directoryChanged(controller.trashRoot.path)
                            if (currentPath != controller.trashRoot.path) refresh()
                        }
                            .onFailure { showOperationError("还原失败", it) }
                    }
                })
            }
            val paths = if (entry.path in selectedPaths) selectedPaths.toList() else listOf(entry.path)
            val batch = paths.size > 1
            if (!controller.isInTrash(entry.path)) {
                add(sendToMenu(activity, paths))
                if (batch) {
                    add(KotlinDesignActionMenu.Item(30, "复制选中项", iconRes = R.drawable.ic_copy_24) { copySelection(false) })
                    add(KotlinDesignActionMenu.Item(31, "剪切选中项", iconRes = R.drawable.ic_content_cut_24) { copySelection(true) })
                    add(KotlinDesignActionMenu.Item(32, "移动到…", iconRes = R.drawable.ic_drive_file_move_24) { moveSelectionTo() })
                    add(KotlinDesignActionMenu.Item(33, "复制项目路径", iconRes = R.drawable.ic_copy_24) { copyPath(paths.joinToString("\n")) })
                    add(KotlinDesignActionMenu.Item(34, "复制名称", iconRes = R.drawable.ic_copy_24) { copyPath(paths.joinToString("\n") { File(it).name }) })
                    zipListingPath?.let { destination ->
                        val main = activity as io.github.androiddesktop.MainActivity
                        addAll(archiveContextActions(main, paths) { mode ->
                            main.openCompression(ArchiveLaunch(destination, paths, mode = mode))
                        })
                    }
                    add(KotlinDesignActionMenu.Item(35, "删除选中项", iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDeleteSelection() })
                    return@buildList
                }
            }
            if (entry.isDirectory && !mobile) {
                onOpenDirectoryTab?.let { open ->
                    add(KotlinDesignActionMenu.Item(13, activity.getString(R.string.files_tab_open_directory),
                        iconRes = R.drawable.ic_add_24) { open(entry.path) })
                }
            }
            if (!entry.isDirectory) {
                if (!previewVisible && !compactPreview && (mobile || !shortLayout)) {
                    add(KotlinDesignActionMenu.Item(12, "预览", iconRes = R.drawable.ic_info_24) { openCompactPreview(entry) })
                }
                add(KotlinDesignActionMenu.Item(1, "打开", iconRes = R.drawable.ic_open_24) { openFile(entry) })
                val other = KotlinDesignActionMenu.Item(5, "系统打开方式", iconRes = R.drawable.ic_open_24) { openFile(entry, choose=true) }
                if (entry.name.substringAfterLast('.', "").lowercase() in inlineExtensions) {
                    add(KotlinDesignActionMenu.Item(16, "更多方式", iconRes = R.drawable.ic_open_24, children = listOf(
                        KotlinDesignActionMenu.Item(17, "在当前侧栏打开", iconRes = R.drawable.ic_open_24) { openFile(entry) },
                        KotlinDesignActionMenu.Item(18, "在文件列表预览", iconRes = R.drawable.ic_info_24) { openCompactPreview(entry) },
                        other
                    )))
                } else add(KotlinDesignActionMenu.Item(5, "打开方式", iconRes = R.drawable.ic_open_24) { openFile(entry, choose=true) })
            }
            if (entry.isDirectory) {
                val actions = directoryActions(entry.path)
                if (actions.isNotEmpty()) {
                    add(KotlinDesignActionMenu.Item(14, "在此文件夹中新建", iconRes = R.drawable.ic_add_24, children = actions))
                }
            }
            zipListingPath?.let { destination ->
                val main = activity as io.github.androiddesktop.MainActivity
                addAll(archiveContextActions(main, paths) { mode ->
                    main.openCompression(ArchiveLaunch(destination, paths, mode = mode))
                })
            }
            // 回收站内改名会让还原索引失效，先把项目还原再改名。
            if (!controller.isInTrash(entry.path)) {
                add(KotlinDesignActionMenu.Item(2, "重命名", iconRes = R.drawable.ic_edit_24) { showRenameDialog(entry) })
            }
            add(KotlinDesignActionMenu.Item(7, "复制", iconRes = R.drawable.ic_copy_24) {
                fileClipboard = false to listOf(entry.path); updatePasteButton(); DesktopFeedback.show(this@FileManagerPanel, "已复制")
            })
            add(KotlinDesignActionMenu.Item(8, "剪切", iconRes = R.drawable.ic_content_cut_24) {
                fileClipboard = true to listOf(entry.path); updatePasteButton(); DesktopFeedback.show(this@FileManagerPanel, "已剪切")
            })
            if (fileClipboard != null && !controller.isInTrash(currentPath)) add(KotlinDesignActionMenu.Item(9, "粘贴到此处", iconRes = R.drawable.ic_paste_24) { pasteClipboard() })
            add(KotlinDesignActionMenu.Item(3, "复制路径", iconRes = R.drawable.ic_copy_24) { copyPath(entry.path) })
            add(KotlinDesignActionMenu.Item(6, "属性", iconRes = R.drawable.ic_desktop_file_description_24) { showFileDetails(entry) })
            add(KotlinDesignActionMenu.Item(4, "删除", iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDelete(entry) })
        }
        val quick = listOf(8, 31, 7, 30, 9, 2, 4, 35).mapNotNull { id -> items.firstOrNull { it.id == id } }
        val rows = items.filterNot { it in quick }
        KotlinDesignActionMenu.showWithTools(anchor, rows, if (point == null) Gravity.END else Gravity.START, point, quick)
    }

    private fun openFile(entry: AndroidFileManagerController.FileEntry, choose: Boolean = false) {
        stopPreviewVideo()
        statusView.text = "正在准备打开 ${entry.name}…"
        controller.prepareForOpen(entry) { result ->
            result.onSuccess { file ->
                onOpenFile(file, entry.name, choose)
                statusView.text = entry.name
            }.onFailure { showOperationError("打开失败", it) }
        }
    }

    private fun selectForPreview(entry: AndroidFileManagerController.FileEntry) {
        previewEntry = entry
        if (selectionMode?.multiple == false) {
            pickerSelection.clear()
            pickerSelection[entry.path] = entry
        }
        selectionMode?.onSelectionChanged?.invoke(listOf(entry))
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
        if (previewVisible || compactPreview) MaterialSurfaceControls.crossFade(previewContent) { showPreview(entry) }
    }

    private fun togglePickerSelection(entry: AndroidFileManagerController.FileEntry) {
        if (pickerSelection.remove(entry.path) == null) pickerSelection[entry.path] = entry
        previewEntry = entry
        selectionMode?.onSelectionChanged?.invoke(pickerSelection.values.toList())
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
        if (previewVisible) MaterialSurfaceControls.crossFade(previewContent) { showPreview(entry) }
    }

    private fun clearPreview() {
        if (compactPreview) {
            compactPreview = false
            syncPreviewLayout()
        }
        val old = previewEntry
        if (old != null && selectionMode?.multiple == false && pickerSelection.remove(old.path) != null) {
            selectionMode.onSelectionChanged(emptyList())
        }
        previewEntry = null
        showPreview(null)
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    private fun showPreview(entry: AndroidFileManagerController.FileEntry?) {
        if (!::previewContent.isInitialized) return
        previewGeneration++
        stopPreviewVideo()
        previewContent.removeAllViews()
        previewScroll.isVisible = entry != null
        previewActions.isVisible = entry != null && selectionMode == null
        if (entry == null) {
            previewName.text = "预览"
            previewInfo.text = "选择文件以预览"
            previewContent.addView(ImageView(activity).apply {
                setImageResource(R.drawable.files_ui_peek_no_preview_shape)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, FrameLayout.LayoutParams(dp(164), dp(164), Gravity.CENTER))
            previewContent.addView(previewGlyph(FileFormatRegistry.iconRes(""), dp(56)))
            previewContent.addView(TextView(activity).apply {
                text = "选择文件以预览"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(0, 0, 0, dp(16))
            }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            return
        }
        if (!previewVisible && !compactPreview) return
        previewName.text = entry.name
        previewDate.text = formatDate(entry.modifiedAt).ifEmpty { "未知" }
        previewPath.text = compactPath(File(entry.path).parent ?: currentPath)
        TooltipCompat.setTooltipText(previewPath, previewPath.text)
        previewScroll.scrollTo(0, 0)
        if (entry.isDirectory) {
            previewInfo.text = "文件夹"
            previewContent.addView(previewGlyph(R.drawable.ic_folder_24, dp(56)), FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            return
        }
        val family = FileFormatRegistry.family(entry.name)
        val sizeText = formatBytes(entry.size ?: 0L)
        when (family) {
            FileFamily.Image -> {
                previewInfo.text = "图片 · $sizeText"
                renderImagePreview(entry)
            }
            FileFamily.Video -> {
                previewInfo.text = "视频 · $sizeText"
                renderVideoPreview(entry)
            }
            else -> {
                previewInfo.text = "${fileType(entry.name)} · $sizeText"
                val icon = FileFormatRegistry.iconRes(entry.name)
                previewContent.addView(previewGlyph(icon, dp(72)), FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
            }
        }
    }

    private fun renderImagePreview(entry: AndroidFileManagerController.FileEntry) {
        val generation = previewGeneration
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            contentDescription = "图片预览 ${entry.name}"
        }
        previewContent.addView(image, FrameLayout.LayoutParams(-1, -1))
        val loaded = thumbnailLoader.load(
            entry.path,
            entry.name,
            entry.modifiedAt,
            entry.size,
            (dp(300)).coerceIn(256, 768),
        ) { bitmap ->
            if (generation != previewGeneration || previewEntry?.path != entry.path) return@load
            if (bitmap == null) {
                previewContent.removeAllViews()
                previewContent.addView(previewGlyph(R.drawable.ic_desktop_file_image_24, dp(72)), FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
                previewInfo.text = "无法预览此图片 · ${formatBytes(entry.size ?: 0L)}"
            } else {
                image.setImageBitmap(bitmap)
            }
        }
        if (!loaded) {
            previewContent.removeAllViews()
            previewContent.addView(previewGlyph(R.drawable.ic_desktop_file_image_24, dp(72)), FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER))
        }
    }

    private fun renderVideoPreview(entry: AndroidFileManagerController.FileEntry) {
        val video = FileVideoPreview(activity, entry) { error -> previewInfo.text = error }
        previewContent.addView(video, FrameLayout.LayoutParams(-1, -1))
    }

    private fun previewGlyph(iconRes: Int, size: Int): ImageView = ImageView(activity).apply {
        setImageResource(iconRes)
        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = null
        layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
    }

    private fun stopPreviewVideo() {
        if (::previewContent.isInitialized) (previewContent.getChildAt(0) as? FileVideoPreview)?.stop()
    }

    private fun showFileDetails(entry: AndroidFileManagerController.FileEntry) {
        val formatNotes = if (entry.isDirectory) "" else run {
            val format = FileFormatRegistry.resolve(entry.name)
            val capability = format?.let(FileFormatRegistry::strategyLabel) ?: "系统应用"
            val note = format?.note?.let { "\n说明：$it" }.orEmpty()
            "\n打开方式：$capability$note"
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = entry.name,
                message = "路径：${entry.path}\n类型：${fileType(entry.name)}$formatNotes\n大小：${formatBytes(entry.size ?: 0L)}\n修改：${formatDate(entry.modifiedAt)}",
                negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                positiveAction = DesktopMaterialDialogAction("copy", "复制路径") { copyPath(entry.path) },
                preferredWidthDp = 500,
                preferredHeightDp = 310,
            ),
        )
    }

    private fun copyPath(path: String) {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("文件路径", path))
        DesktopFeedback.show(this@FileManagerPanel, "路径已复制")
    }

    private fun showOperationError(prefix: String, error: Throwable) {
        val message = "$prefix：${error.message ?: error.javaClass.simpleName}"
        DesktopFeedback.show(this@FileManagerPanel, message, longDuration = true)
        statusView.text = message
        onMessage("文件管理器：$message")
    }

    private fun updateSelection() {
        val normalizedCurrent = File(currentPath).absolutePath
        val placeList = controller.locations + controller.trashLocation
        val location = placeList.filter { normalizedCurrent == it.path || normalizedCurrent.startsWith(it.path + File.separator) }
            .maxByOrNull { it.path.length }
        locationPicker.setText(if (shortLayout) compactPath(currentPath) else location?.label.orEmpty(), false)
        syncMobileTitle()
        var selectedRow: View? = null
        locationButtons.forEach { (path, item) ->
            val selected = location?.path == path
            item.row.isSelected = selected
            item.label.setTextColor(if (selected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
            item.label.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            item.icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (selected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant,
            )
            if (selected) selectedRow = item.row
        }
        val row = selectedRow
        if (row != null && row.parent === sidebarRows && row.height > 0) {
            sidebarHighlight?.moveTo(row.top.toFloat(), row.height, animate = true)
        } else {
            sidebarHighlight?.visibility = INVISIBLE
        }
    }

    private fun updateNavigationButtons() {
        setActionEnabled(backButton, history.isNotEmpty())
        setActionEnabled(forwardButton, forwardHistory.isNotEmpty())
        setActionEnabled(upButton, currentParentPath != null)
    }

    private fun iconAction(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton =
        io.github.androiddesktop.BuiltinMaterialActions.icon(activity, iconRes, description).apply {
            setOnClickListener { onClick() }
        }

    private fun setActionEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
    }

    /** 列表 / 网格切换：只切布局管理器与条目类型，数据源不变，用渐隐避免硬跳。 */
    private fun toggleViewMode() {
        gridMode = !gridMode
        viewToggleButton.contentDescription = if (gridMode) "切换为列表视图" else "切换为网格视图"
        androidx.appcompat.widget.TooltipCompat.setTooltipText(viewToggleButton, viewToggleButton.contentDescription)
        viewToggleButton.setIconResource(if (gridMode) R.drawable.ic_view_list_24 else R.drawable.ic_view_grid_24)
        columnHeader.isVisible = !gridMode && detailedList
        val first = (listView.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        MaterialSurfaceControls.crossFade(listHost) {
            listView.layoutManager = if (gridMode) {
                GridLayoutManager(activity, gridSpanCount).apply {
                    spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                        override fun getSpanSize(position: Int): Int {
                            val localIndex = position - directoryAdapter.itemCount
                            if (localIndex < 0 || listView.adapter === directoryAdapter) return 1
                            return if (localIndex >= shortcutAdapter.shortcutCount) spanCount else 1
                        }
                    }
                }
            } else {
                LinearLayoutManager(activity)
            }
            listView.adapter?.notifyDataSetChanged()
            if (first >= 0) listView.scrollToPosition(first)
        }
    }

    private fun syncGridSpan(width: Int, scale: Float) {
        val target = resources.getDimensionPixelSize(R.dimen.grid_width_m3) +
            2 * resources.getDimensionPixelSize(R.dimen.grid_item_margin_m3)
        val columns = (width / (target * scale.coerceAtMost(1.5f))).toInt().coerceAtLeast(1)
        if (columns == gridSpanCount) return
        gridSpanCount = columns
        (listView.layoutManager as? GridLayoutManager)?.spanCount = columns
    }

    private fun searchInputOrNull(): TextInputEditText? = if (::searchInput.isInitialized) searchInput else null

    private fun compactPath(path: String): String {
        val root = controller.sharedRoot.absolutePath
        val trash = controller.trashRoot.absolutePath
        val documents = controller.documentsRoot.absolutePath
        if (path == documents) return "应用文档"
        if (path.startsWith(documents + File.separator)) {
            return "应用文档 › ${path.removePrefix(documents + File.separator).replace(File.separator, " › ")}"
        }
        if (path == trash) return "回收站"
        if (path.startsWith(trash + File.separator)) {
            return "回收站 › ${path.removePrefix(trash + File.separator).replace(File.separator, " › ")}"
        }
        return if (path.startsWith(root)) {
            val suffix = path.removePrefix(root).replace(File.separator, " › ").trim()
            if (suffix.isBlank()) "此电脑" else "此电脑 › ${suffix.trim('›', ' ')}"
        } else path
    }

    private fun isRestrictedPath(path: String): Boolean = controller.isRestrictedPath(path)

    private fun fileType(name: String): String {
        val format = FileFormatRegistry.resolve(name)
        if (format?.family == FileFamily.Archive && format.strategy == FileOpenStrategy.SystemView) {
            return "归档文件（需系统应用）"
        }
        return FileFormatRegistry.typeLabel(name)
    }

    private fun formatDate(value: Long?): String = value?.let {
        DateFormat.format("yyyy-MM-dd HH:mm", Date(it)).toString()
    }.orEmpty()

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val unit = (ln(bytes.toDouble()) / ln(1024.0)).toInt().coerceIn(1, 4)
        val value = bytes / 1024.0.pow(unit.toDouble())
        val suffix = listOf("B", "KB", "MB", "GB", "TB")[unit]
        return if (value >= 100) "%.0f %s".format(value, suffix) else "%.1f %s".format(value, suffix)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 220L
        const val VIEW_TYPE_LIST = 0
        const val VIEW_TYPE_GRID = 1
        const val VIEW_TYPE_ACTION = 2
        const val SORT_PREFS = "androiddesktop.file_manager"
        const val KEY_SORT_FIELD = "file_manager_sort_field"
        const val KEY_SORT_ASCENDING = "file_manager_sort_ascending"
    }
}
