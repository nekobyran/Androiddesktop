package io.github.androiddesktop.files

import android.app.Activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup


import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.VideoView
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

import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.DesktopCapsuleControls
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
) : LinearLayout(activity) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val history = ArrayDeque<String>()
    private val locationButtons = LinkedHashMap<String, LocationItem>()
    private var sidebarHighlight: DesktopMovingHighlight? = null
    private var sidebarRows: LinearLayout? = null
    private lateinit var pathView: TextView
    private lateinit var toolbarHost: LinearLayout
    private lateinit var navigationRow: LinearLayout
    private lateinit var searchLayout: TextInputLayout
    private lateinit var searchButton: View
    private lateinit var shortToolsButton: View
    private var createFolderButton: View? = null
    private var multiSelectButton: View? = null
    private lateinit var refreshButton: View
    private lateinit var sidebar: View
    private lateinit var bodyContent: LinearLayout
    private lateinit var locationLayout: TextInputLayout
    private lateinit var locationPicker: MaterialAutoCompleteTextView
    private lateinit var dateHeader: TextView
    private lateinit var typeHeader: TextView
    private var compactLayout = false
    private var shortPickerLayout = false
    private var ultraCompactPickerLayout = false
    private var appliedShortPickerLayout = false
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
    private val directoryAdapter = FileListAdapter()
    private val archives by lazy {
        ArchiveDialogs(activity, controller, dialogHost, onOpenFile, ::refresh, ::showOperationError)
    }
    private lateinit var statusView: TextView
    private lateinit var zipButton: View
    private lateinit var viewToggleButton: View
    private var zipListingPath: String? = null
        private lateinit var upButton: View
        private lateinit var backButton: View
    private var currentPath = initialPath
    val locationPath: String get() = currentPath
    var onLocationChanged: ((String) -> Unit)? = null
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
    private lateinit var batchBar: LinearLayout
    private lateinit var pasteButton: View
    private lateinit var sortHeaders: MutableMap<TextView, AndroidFileManagerController.SortField>
    /** 列表 / 网格视图开关：只影响呈现层（布局管理器与条目布局），不改目录读取与排序逻辑。 */
    private var gridMode = false
    private var gridSpanCount = 4
    private lateinit var columnHeader: View
    private lateinit var previewPane: LinearLayout
    private lateinit var previewContent: FrameLayout
    private lateinit var previewName: TextView
    private lateinit var previewInfo: TextView
    private var previewEntry: AndroidFileManagerController.FileEntry? = null
    private var previewVisible = false
    private var previewGeneration = 0
    private var previewVideo: VideoView? = null
    private var previewVideoButton: MaterialButton? = null
    private val thumbnailLoader by lazy { FileThumbnailLoader.get(activity) }

    /** 侧栏位置条目：Material 图标 + 文案 + 选中状态底衬。 */
    private class LocationItem(val row: LinearLayout, val label: TextView, val icon: ImageView)

    private val accessListener: (AndroidFileManagerController.AccessState) -> Unit = {
        if (!disposed) updateAccessBar()
    }

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(DesktopShape.RADIUS_DP), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 42), 1)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        controller.addAccessListener(accessListener)
        sort = loadSortPreference()
        addView(buildToolbar(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(5) })
        updateSortHeaders()
        navigate(initialPath, addHistory = false)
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
        val toolbarParams = navigationRow.layoutParams as LayoutParams
        toolbarParams.height = dp(if (compact) 48 else 56)
        navigationRow.layoutParams = toolbarParams
        navigationRow.setPadding(dp(4), if (compact) 0 else dp(4), dp(4), if (compact) 0 else dp(4))
        if (gridMode) {
            listView.layoutManager = if (compact) LinearLayoutManager(activity)
                else GridLayoutManager(activity, gridSpanCount.coerceAtLeast(2))
        }
        syncAccessBarVisibility()
        directoryAdapter.notifyDataSetChanged()
        requestLayout()
    }

    /** 供宿主把外部分发的压缩包投到本窗口内置浏览（需求 09/10）。 */
    fun openArchive(file: File, initialDirectory: String = currentPath) {
        archives.browse(file, initialDirectory)
    }

    fun receiveDroppedFile(path: String) {
        controller.resolveDroppedEntry(path) { result ->
            if (!disposed) result.onSuccess { entry ->
                if (entry.isDirectory) navigate(entry.path) else openFile(entry)
            }.onFailure { showOperationError("接收文件失败", it) }
        }
    }

    /** 桌面跨窗口拖放落点：按屏幕坐标定位目标文件夹，询问后复制或移动。 */
    fun receiveDroppedFile(path: String, screenX: Float, screenY: Float) {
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
                    transferDroppedFile(path, destination, move = true)
                },
                positiveAction = DesktopMaterialDialogAction("copy", "复制到此处") {
                    transferDroppedFile(path, destination, move = false)
                },
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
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

    private fun transferDroppedFile(path: String, destination: String, move: Boolean) {
        if (disposed) return
        val action = if (move) "移动" else "复制"
        val name = File(path).name.ifEmpty { path }
        statusView.text = "正在$action $name…"
        val finish: (Result<String>) -> Unit = { result ->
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

    /** 标签页切走时停下内嵌播放器，避免后台继续出声。 */
    internal fun onTabHidden() {
        stopPreviewVideo()
    }

    internal fun onTabShown() {
        if (selectionMode == null) return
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
        val narrowControls = if (width < dp(720)) 60 + 56 else 0
        val regularHeight = dp(56 + 56 + narrowControls + 34 + 31 + 12 + 5 + 96)
        shortManagerLayout = selectionMode == null &&
            View.MeasureSpec.getMode(heightMeasureSpec) != View.MeasureSpec.UNSPECIFIED &&
            height < regularHeight
        applyResponsiveLayout(width)
        syncGridSpan(width)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyResponsiveLayout(width: Int) {
        val compact = width < dp(720) || shortLayout
        val widePreview = width >= dp(900) && !shortLayout
        val previewChanged = previewVisible != widePreview
        previewVisible = widePreview
        if (::previewPane.isInitialized) {
            previewPane.visibility = if (widePreview) View.VISIBLE else View.GONE
            if (!widePreview) stopPreviewVideo()
        }
        if (previewChanged && ::listView.isInitialized) {
            listView.post { directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount) }
        }
        if (compact == compactLayout && shortLayout == appliedShortPickerLayout) return
        compactLayout = compact
        appliedShortPickerLayout = shortLayout
        val focused = searchInput.hasFocus()
        if (shortLayout && focused) shortSearchVisible = true
        (searchLayout.parent as ViewGroup).removeView(searchLayout)
        (locationLayout.parent as ViewGroup).removeView(locationLayout)
        if (shortLayout) {
            navigationRow.addView(locationLayout, 2, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(4) })
            navigationRow.addView(searchLayout, 2, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(4) })
        } else if (compact) {
            bodyContent.addView(locationLayout, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
            toolbarHost.addView(searchLayout, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(4) })
        } else {
            bodyContent.addView(locationLayout, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
            navigationRow.addView(searchLayout, LayoutParams(dp(210), dp(48)).apply { leftMargin = dp(4) })
        }
        pathView.visibility = if (shortLayout) View.GONE else View.VISIBLE
        searchButton.visibility = if (shortLayout) View.VISIBLE else View.GONE
        viewToggleButton.visibility = if (shortLayout) View.GONE else View.VISIBLE
        refreshButton.visibility = if (shortLayout) View.GONE else View.VISIBLE
        shortToolsButton.visibility = if (shortLayout) View.VISIBLE else View.GONE
        createFolderButton?.visibility = if (shortLayout) View.GONE else View.VISIBLE
        multiSelectButton?.visibility = if (shortLayout) View.GONE else View.VISIBLE
        pasteButton.visibility = if (shortLayout) View.GONE else View.VISIBLE
        zipButton.visibility = if (shortLayout) View.GONE else View.VISIBLE
        searchLayout.visibility = if (!shortLayout || shortSearchVisible) View.VISIBLE else View.GONE
        if (focused) searchInput.requestFocus()
        sidebar.visibility = if (compact) View.GONE else View.VISIBLE
        locationLayout.hint = if (shortLayout) null else "位置"
        locationLayout.visibility = if (compact && (!shortLayout || !shortSearchVisible)) View.VISIBLE else View.GONE
        if (!compact) locationPicker.dismissDropDown()
        setPadding(dp(6), if (shortLayout) 0 else dp(6), dp(6), if (shortLayout) 0 else dp(6))
        (getChildAt(1).layoutParams as LayoutParams).topMargin = if (shortLayout) 0 else dp(5)
        columnHeader.visibility = if (shortLayout || gridMode) View.GONE else View.VISIBLE
        statusView.visibility = if (shortLayout && selectionMode != null) View.GONE else View.VISIBLE
        syncAccessBarVisibility()
        dateHeader.visibility = if (compact) View.GONE else View.VISIBLE
        typeHeader.visibility = if (compact) View.GONE else View.VISIBLE
        updateSelection()
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    private fun toggleShortSearch() {
        shortSearchVisible = !shortSearchVisible
        searchLayout.visibility = if (shortSearchVisible) View.VISIBLE else View.GONE
        locationLayout.visibility = if (shortSearchVisible) View.GONE else View.VISIBLE
        searchButton.contentDescription = if (shortSearchVisible) "关闭搜索" else "搜索"
        if (android.os.Build.VERSION.SDK_INT >= 26) searchButton.tooltipText = searchButton.contentDescription
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        if (shortSearchVisible) {
            locationPicker.dismissDropDown()
            searchInput.requestFocus()
            searchInput.post { keyboard.showSoftInput(searchInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
        } else {
            keyboard.hideSoftInputFromWindow(searchInput.windowToken, 0)
            searchInput.clearFocus()
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        stopPreviewVideo()
        previewGeneration++
        archives.dispose()
        searchRunnable?.let(mainHandler::removeCallbacks)
        controller.removeAccessListener(accessListener)
        onLocationChanged = null
    }

    private fun buildToolbar(): View {
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        navigationRow = row
        backButton = iconAction(R.drawable.ic_browser_back_24, "返回") { goBack() }
        upButton = iconAction(R.drawable.ic_arrow_up_24, "上一级") { currentParentPath?.let { navigate(it) } }
        row.addView(backButton, LayoutParams(dp(48), dp(48)))
        row.addView(upButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })

        pathView = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurface)
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setPadding(dp(14), 0, dp(14), 0)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(DesktopShape.RADIUS_DP), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 38), 1)
            contentDescription = "androiddesktop-files-current-path"
        }
        row.addView(pathView, LayoutParams(0, dp(44), 1f).apply {
            leftMargin = dp(4)
            rightMargin = dp(4)
        })

        if (selectionMode == null) {
            createFolderButton = iconAction(R.drawable.ic_folder_add_24, "新建文件夹") { showCreateFolderDialog() }
                .also { row.addView(it, LayoutParams(dp(48), dp(48))) }
        }
        pasteButton = iconAction(R.drawable.ic_paste_24, "粘贴") { pasteClipboard() }.apply { isEnabled = false; alpha = 0.38f }
        if (selectionMode == null) {
            row.addView(pasteButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            multiSelectButton = iconAction(R.drawable.ic_select_all_24, "多选") {
                if (multiSelectMode) exitMultiSelect() else enterMultiSelect()
            }.also { row.addView(it, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) }) }
        }
        zipButton = iconAction(R.drawable.ic_archive_24, "创建 ZIP") {
            zipListingPath?.let { archives.create(it, directoryAdapter.currentList) }
        }.apply { isEnabled = false; alpha = 0.38f }
        if (selectionMode == null) row.addView(zipButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        viewToggleButton = iconAction(R.drawable.ic_view_grid_24, "切换为网格视图") { toggleViewMode() }
        row.addView(viewToggleButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        refreshButton = iconAction(R.drawable.ic_refresh_24, "刷新") { refresh() }
        row.addView(refreshButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })

        searchLayout = MaterialSurfaceControls.inputField(
            context = activity,
            hint = "搜索此文件夹",
            contentDescription = "androiddesktop-files-search",
            singleLine = true,
        ).apply {
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        searchInput = requireNotNull(searchLayout.editText as? TextInputEditText)
        searchInput.apply {
            textSize = 11f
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
        row.addView(searchLayout, LayoutParams(dp(210), dp(48)).apply { leftMargin = dp(4) })
        searchButton = iconAction(R.drawable.ic_search_24, "搜索") { toggleShortSearch() }.apply { visibility = View.GONE }
        row.addView(searchButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        shortToolsButton = iconAction(R.drawable.ic_browser_more_24, "更多选项") {
            val items = mutableListOf<KotlinDesignActionMenu.Item>()
            if (selectionMode == null) {
                items += KotlinDesignActionMenu.Item(3, "新建文件夹", iconRes = R.drawable.ic_folder_add_24) { showCreateFolderDialog() }
                items += KotlinDesignActionMenu.Item(4, "粘贴", iconRes = R.drawable.ic_paste_24, enabled = fileClipboard != null) { pasteClipboard() }
                items += KotlinDesignActionMenu.Item(5, if (multiSelectMode) "取消多选" else "多选", iconRes = R.drawable.ic_select_all_24) {
                    if (multiSelectMode) exitMultiSelect() else enterMultiSelect()
                }
                items += KotlinDesignActionMenu.Item(6, "创建 ZIP", iconRes = R.drawable.ic_archive_24, enabled = zipListingPath != null) {
                    zipListingPath?.let { archives.create(it, directoryAdapter.currentList) }
                }
            }
            if (ultraCompactPickerLayout && accessButton.visibility == View.VISIBLE) {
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
        }.apply { visibility = View.GONE }
        row.addView(shortToolsButton, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        return LinearLayout(activity).apply {
            orientation = VERTICAL
            toolbarHost = this
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
        }
    }

    private fun buildBody(): View {
        val body = LinearLayout(activity).apply { orientation = HORIZONTAL }
        sidebar = buildSidebar()
        body.addView(sidebar, LayoutParams(dp(132), LayoutParams.MATCH_PARENT))

        val right = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(6), 0, 0, 0)
        }
        bodyContent = right
        locationLayout = TextInputLayout(activity, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = "位置"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            boxStrokeColor = Material3Tokens.Outline
            val corner = dp(MaterialSurfaceControls.CORNER_DP).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
            visibility = View.GONE
        }
        locationPicker = MaterialAutoCompleteTextView(activity).apply {
            inputType = android.text.InputType.TYPE_NULL
            val places = controller.locations + controller.trashLocation
            setSimpleItems(places.map { it.label }.toTypedArray())
            contentDescription = "androiddesktop-files-location-dropdown"
            setOnItemClickListener { _, _, position, _ -> navigate(places[position].path) }
        }
        locationLayout.addView(locationPicker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        right.addView(locationLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        accessBar = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(16))
            setPadding(dp(14), dp(4), dp(6), dp(4))
        }
        accessText = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 9.5f
            maxLines = 2
        }
                accessButton = MaterialButton(activity).apply {
            isAllCaps = false
            textSize = 9.5f
            backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
            setTextColor(Material3Tokens.OnSurface)
            cornerRadius = dp(24)
            minimumHeight = dp(48)
            minHeight = dp(48)
            minWidth = 0
            setPadding(dp(14), 0, dp(14), 0)
        }
        accessBar.addView(accessText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        accessBar.addView(accessButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { leftMargin = dp(6) })
        right.addView(accessBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        columnHeader = buildColumnHeader()
        right.addView(columnHeader, LayoutParams(LayoutParams.MATCH_PARENT, dp(30)).apply { topMargin = dp(4) })

        listHost = FrameLayout(activity).apply {
            contentDescription = "androiddesktop-files-directory-list"
            clipToPadding = false
        }
        listView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = directoryAdapter
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        listMessageHost = FrameLayout(activity)
        listHost.addView(listView, FrameLayout.LayoutParams(-1, -1))
        listHost.addView(listMessageHost, FrameLayout.LayoutParams(-1, -1))
        right.addView(listHost, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        statusView = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 9f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(13))
        }
        batchBar = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(16))
            // 全选按钮的可用描述随选择状态切换；只统计当前列表可见条目，不含 ".." 返回项。
            selectAllButton = iconAction(R.drawable.ic_select_all_24, "全选") { toggleSelectAll() }
            addView(selectAllButton, LayoutParams(0, dp(48), 1f))
            addView(iconAction(R.drawable.ic_archive_24, "压缩选中项") {
                val path = zipListingPath
                if (path == null) DesktopFeedback.show(this@FileManagerPanel, "当前目录暂不可压缩") else archives.create(
                    path,
                    directoryAdapter.currentList,
                    selectedPaths.toList(),
                )
            }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_copy_24, "复制选中项") { copySelection(cut = false) }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_content_cut_24, "剪切选中项") { copySelection(cut = true) }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_paste_24, "粘贴到当前文件夹") { pasteClipboard() }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_drive_file_move_24, "移动选中项") { moveSelectionTo() }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_delete_24, "删除选中项") { confirmDeleteSelection() }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
            addView(iconAction(R.drawable.ic_close_24, "取消多选") { exitMultiSelect() }, LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(3) })
        }
        right.addView(batchBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(3) })
        right.addView(statusView, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)).apply { topMargin = dp(3) })
        body.addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        previewPane = buildPreviewPane()
        body.addView(previewPane, LayoutParams(dp(268), LayoutParams.MATCH_PARENT).apply { leftMargin = dp(6) })
        return body
    }

    /** 宽屏右侧预览栏：图片看大图、视频内嵌播放器，其它类型显示类型与大小。 */
    private fun buildPreviewPane(): LinearLayout = LinearLayout(activity).apply {
        orientation = VERTICAL
        visibility = View.GONE
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(DesktopShape.RADIUS_DP), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 42), 1)
        setPadding(dp(10), dp(10), dp(10), dp(10))
        previewName = TextView(activity).apply {
            text = "预览"
            textSize = 11f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        addView(previewName, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        previewContent = FrameLayout(activity).apply {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(DesktopShape.RADIUS_DP))
        }
        addView(previewContent, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        previewInfo = TextView(activity).apply {
            text = "选择文件以预览"
            textSize = 9.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(8), 0, 0)
        }
        addView(previewInfo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        showPreview(null)
    }

    private fun buildSidebar(): View {
        val highlight = DesktopMovingHighlight(activity).apply { setColor(Material3Tokens.PrimaryContainer) }
        sidebarHighlight = highlight
        val host = LinearLayout(activity).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(DesktopShape.RADIUS_DP))
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        host.addView(TextView(activity).apply {
            text = "此电脑"
            textSize = 11f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(3), 0, dp(6))
        })
        val scrollContent = LinearLayout(activity).apply { orientation = VERTICAL }
        sidebarRows = scrollContent
        controller.locations.forEachIndexed { index, location ->
            if (index == 6) {
                scrollContent.addView(TextView(activity).apply {
                    text = "Android"
                    textSize = 9f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    setPadding(dp(12), dp(10), 0, dp(3))
                })
            }
            val item = locationRow(location.label, locationIcon(location.label), location.path)
            locationButtons[location.path] = item
            scrollContent.addView(item.row, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(2) })
        }
        // 回收站单独放在侧栏底部：它是删除中转站，不作为「保存/解压目标」出现在通用位置列表里。
        val trash = controller.trashLocation
        val trashItem = locationRow(trash.label, R.drawable.ic_delete_24, trash.path)
        locationButtons[trash.path] = trashItem
        scrollContent.addView(trashItem.row, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(6) })
        val content = FrameLayout(activity).apply {
            addView(highlight, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(40)))
            addView(scrollContent, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        host.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        host.post { updateSelection() }
        return host
    }

    /** 侧栏位置行：Material 图标 + 文案 + 胶囊 ripple，替代原来的 Unicode 字形。 */
    private fun locationRow(label: String, iconRes: Int, path: String): LocationItem {
        val icon = ImageView(activity).apply {
            setImageResource(iconRes)
            imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val text = TextView(activity).apply {
            text = label
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(6), 0)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(20))
            contentDescription = "androiddesktop-files-location-$label"
            isClickable = true
            isFocusable = true
            setOnClickListener { navigate(path) }
        }
        row.addView(icon, LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) })
        row.addView(text, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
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
        label == "此电脑" -> R.drawable.ic_desktop_24
        else -> R.drawable.ic_folder_24
    }

    private fun buildColumnHeader(): View = LinearLayout(activity).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
        setPadding(dp(9), 0, dp(9), 0)
        sortHeaders = mutableMapOf()
        addView(View(activity), LayoutParams(dp(36), 1))
        addView(headerCell("名称", AndroidFileManagerController.SortField.Name), LayoutParams(0, LayoutParams.MATCH_PARENT, 2.3f))
        dateHeader = headerCell("修改日期", AndroidFileManagerController.SortField.Date)
        typeHeader = headerCell("类型", AndroidFileManagerController.SortField.Type)
        addView(dateHeader, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.35f))
        addView(typeHeader, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f))
        addView(headerCell("大小", AndroidFileManagerController.SortField.Size), LayoutParams(0, LayoutParams.MATCH_PARENT, 0.8f))
        addView(View(activity), LayoutParams(dp(48), 1))
    }

    private fun headerCell(label: String, field: AndroidFileManagerController.SortField? = null): TextView = TextView(activity).apply {
        text = label
        textSize = 9f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        gravity = Gravity.CENTER_VERTICAL
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        if (field != null) {
            sortHeaders[this] = field
            isClickable = true
            isFocusable = true
            setPadding(dp(6), 0, dp(6), 0)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(10))
            setOnClickListener {
                sort = sort.next(field)
                saveSortPreference()
                updateSortHeaders()
                loadCurrent()
            }
        }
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
        val arrow = if (sort.ascending) " ▲" else " ▼"
        val labels = mapOf(
            AndroidFileManagerController.SortField.Name to "名称",
            AndroidFileManagerController.SortField.Date to "修改日期",
            AndroidFileManagerController.SortField.Size to "大小",
            AndroidFileManagerController.SortField.Type to "类型",
        )
        sortHeaders.forEach { (view, field) ->
            view.text = (labels[field] ?: "") + if (sort.field == field) arrow else ""
        }
    }

    private fun navigate(path: String, addHistory: Boolean = true) {
        if (disposed) return
        if (multiSelectMode) exitMultiSelect()
        clearPreview()
        if (addHistory && path != currentPath) history.addLast(currentPath)
        currentPath = path
        applicationDocumentsLocation = false
        onLocationChanged?.invoke(path)
        listView.scrollToPosition(0)
        currentParentPath = null
        if (searchInputOrNull()?.text?.isNotEmpty() == true) searchInput.setText("")
        searchRunnable?.let(mainHandler::removeCallbacks)
        searchRunnable = null
        pathView.text = compactPath(path)
        updateSelection()
        updateAccessBar()
        loadCurrent()
    }

    private fun goBack() {
        if (history.isEmpty()) return
        if (multiSelectMode) exitMultiSelect()
        clearPreview()
        val target = history.removeLast()
        currentPath = target
        applicationDocumentsLocation = false
        onLocationChanged?.invoke(target)
        listView.scrollToPosition(0)
        currentParentPath = null
        if (searchInput.text?.isNotEmpty() == true) searchInput.setText("")
        searchRunnable?.let(mainHandler::removeCallbacks)
        searchRunnable = null
        pathView.text = compactPath(target)
        updateSelection()
        updateAccessBar()
        loadCurrent()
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
        showLoading(if (query.isEmpty()) "正在读取目录…" else "正在搜索…")
        val callback: (Result<AndroidFileManagerController.DirectoryListing>) -> Unit = callback@{ result ->
            if (disposed || requestGeneration != generation) return@callback
            result.onSuccess { listing ->
                currentParentPath = listing.parentPath
                applicationDocumentsLocation = listing.applicationDocuments
                updateAccessBar()
                pathView.text = compactPath(currentPath)
                renderListing(listing, query) {
                    if (!disposed && generation == requestGeneration && currentPath == requestPath) {
                        zipListingPath = listing.path
                        setActionEnabled(zipButton, true)
                    }
                }
                updateNavigationButtons()
            }.onFailure { error ->
                renderError(error.message ?: error.javaClass.simpleName)
                updateNavigationButtons()
            }
        }
        if (query.isEmpty()) controller.listDirectory(currentPath, sort, callback) else controller.search(currentPath, query, sort, callback)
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
        if (visibleEntries.isEmpty()) {
            listMessageHost.addView(emptyState(if (query.isEmpty()) "此文件夹为空" else "没有匹配“$query”的项目"))
        }
        val dirs = visibleEntries.count { it.isDirectory }
        val files = visibleEntries.size - dirs
        statusView.text = buildString {
            append("${visibleEntries.size} 个项目 · $dirs 个文件夹 · $files 个文件")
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

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder =
            if (type == VIEW_TYPE_GRID) FileGridHolder(LinearLayout(activity)) else FileRowHolder(LinearLayout(activity))

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = getItem(position)
            when (holder) {
                is FileGridHolder -> holder.bind(item)
                is FileRowHolder -> holder.bind(item)
            }
        }
    }

    private inner class FileRowHolder(private val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        private lateinit var entry: AndroidFileManagerController.FileEntry
        private var thumbGeneration = 0
        private val glyph = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(2), dp(2), dp(2), dp(2))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val name = valueCell("").apply { textSize = 10.5f; setTextColor(Material3Tokens.OnSurface) }
        private val date = valueCell("")
        private val type = valueCell("")
        private val size = valueCell("")
        private val check = MaterialCheckBox(activity).apply {
            visibility = View.GONE
            minWidth = dp(34); minimumWidth = dp(34)
            setPadding(0, 0, 0, 0)
            isClickable = false
            isFocusable = false
        }
        private val more = MaterialButton(activity).apply {
            text = ""
            contentDescription = "文件操作"
            isAllCaps = false
            minWidth = 0; minimumWidth = 0
            insetTop = 0; insetBottom = 0
            setPadding(0, 0, 0, 0)
            setIconResource(R.drawable.ic_browser_more_24)
            iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 64))
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = 0
            iconSize = dp(20)
            cornerRadius = dp(24)
            setOnClickListener { showEntryMenu(this, entry) }
        }
        init {
            row.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            layoutParams = RecyclerView.LayoutParams(-1, dp(48))
            setOnClickListener {
                if (multiSelectMode) { toggleSelected(entry); return@setOnClickListener }
                when {
                    entry.isDirectory -> navigate(entry.path)
                    selectionMode?.multiple == true -> togglePickerSelection(entry)
                    selectionMode != null -> selectForPreview(entry)
                    previewVisible && previewEntry?.path == entry.path -> openFile(entry)
                    previewVisible -> selectForPreview(entry)
                    else -> openFile(entry)
                }
            }
            setOnLongClickListener {
                if (selectionMode != null) return@setOnLongClickListener false
                // 已有剪贴内容时，长按直接弹出该项操作菜单（含粘贴到此处）；否则进入多选。
                if (fileClipboard != null) showEntryMenu(this, entry) else toggleSelected(entry)
                true
            }
            setOnContextClickListener {
                if (selectionMode != null) false else { showEntryMenu(this, entry); true }
            }
            var mouseDown = false
            var startX = 0f
            var startY = 0f
            val slop = ViewConfiguration.get(activity).scaledTouchSlop
            setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mouseDown = selectionMode == null && event.isFromSource(InputDevice.SOURCE_MOUSE) &&
                            event.buttonState and MotionEvent.BUTTON_PRIMARY != 0 && !entry.isDirectory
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
        val nameCell = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameCell.addView(check, LayoutParams(dp(34), LayoutParams.MATCH_PARENT).apply { rightMargin = dp(2) })
        nameCell.addView(glyph, LayoutParams(dp(32), LayoutParams.MATCH_PARENT))
        nameCell.addView(name, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(nameCell, LayoutParams(0, LayoutParams.MATCH_PARENT, 2.3f))
        row.addView(date, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.35f))
        row.addView(type, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f))
        row.addView(size, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.8f))
        row.addView(more, LayoutParams(dp(48), dp(48)))
        }
        fun bind(value: AndroidFileManagerController.FileEntry) {
            entry = value
            if (selectionMode != null) {
                val params = row.layoutParams as RecyclerView.LayoutParams
                val rowHeight = dp(if (ultraCompactPickerLayout) 44 else 48)
                if (params.height != rowHeight) {
                    params.height = rowHeight
                    row.layoutParams = params
                }
            }
            bindThumbnail(value)
            val pickerSelected = selectionMode?.multiple == true && pickerSelection.containsKey(entry.path)
            row.contentDescription = if (pickerSelected) activity.getString(R.string.app_file_picker_selected, entry.name)
                else "${if (entry.isDirectory) "文件夹" else "文件"} ${entry.name}"
            more.contentDescription = "文件操作 ${entry.name}"
            more.visibility = if (selectionMode == null) View.VISIBLE else View.GONE
            name.text = entry.name
            name.alpha = if (entry.hidden) 0.64f else 1f
            date.text = formatDate(entry.modifiedAt)
            type.text = if (entry.isDirectory) "文件夹" else fileType(entry.name)
            size.text = if (entry.isDirectory) "" else formatBytes(entry.size ?: 0L)
            date.visibility = if (compactLayout) View.GONE else View.VISIBLE
            type.visibility = if (compactLayout) View.GONE else View.VISIBLE
            check.visibility = if (multiSelectMode || (selectionMode?.multiple == true && !entry.isDirectory)) View.VISIBLE else View.GONE
            val selected = selectedPaths.contains(entry.path) || pickerSelected
            val singleSelected = selectionMode?.multiple == false && pickerSelection.containsKey(entry.path)
            check.isChecked = selected
            row.isActivated = selected || singleSelected
            row.isSelected = pickerSelected || singleSelected
            row.background = if (selected) {
                Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(8))
            } else if (singleSelected || (previewVisible && selectionMode == null && previewEntry?.path == entry.path)) {
                Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(8))
            } else Material3Tokens.ripple(Color.TRANSPARENT, dp(8))
        }

        private fun bindThumbnail(value: AndroidFileManagerController.FileEntry) {
            val generation = ++thumbGeneration
            glyph.scaleType = ImageView.ScaleType.CENTER_INSIDE
            glyph.clearColorFilter()
            glyph.setPadding(dp(2), dp(2), dp(2), dp(2))
            glyph.background = null
            val iconRes = if (value.isDirectory) R.drawable.ic_folder_24 else FileFormatRegistry.iconRes(value.name)
            glyph.setImageResource(iconRes)
            glyph.imageTintList = android.content.res.ColorStateList.valueOf(
                if (value.isDirectory) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant,
            )
            if (value.isDirectory) return
            thumbnailLoader.load(value.path, value.name, value.modifiedAt, value.size, dp(64)) { bitmap ->
                if (generation != thumbGeneration || bitmap == null) return@load
                glyph.imageTintList = null
                glyph.setImageBitmap(bitmap)
                glyph.scaleType = if (thumbnailLoader.kindOf(value.name) == FileThumbnailLoader.Kind.Apk) {
                    ImageView.ScaleType.CENTER_INSIDE
                } else {
                    ImageView.ScaleType.CENTER_CROP
                }
                glyph.setPadding(0, 0, 0, 0)
                glyph.background = Material3Tokens.surface(Color.TRANSPARENT, dp(6))
                glyph.clipToOutline = true
            }
        }
    }

    /** 网格视图条目：居中图标 + 两行文件名；选中态与列表视图共用 selectedPaths。 */
    private inner class FileGridHolder(private val cell: LinearLayout) : RecyclerView.ViewHolder(cell) {
        private lateinit var entry: AndroidFileManagerController.FileEntry
        private var thumbGeneration = 0
        private val glyph = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val name = TextView(activity).apply {
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        private val check = MaterialCheckBox(activity).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            cell.apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = RecyclerView.LayoutParams(-1, dp(132))
                setOnClickListener {
                    if (multiSelectMode) { toggleSelected(entry); return@setOnClickListener }
                    when {
                        entry.isDirectory -> navigate(entry.path)
                        selectionMode?.multiple == true -> togglePickerSelection(entry)
                        selectionMode != null -> selectForPreview(entry)
                        previewVisible && previewEntry?.path == entry.path -> openFile(entry)
                        previewVisible -> selectForPreview(entry)
                        else -> openFile(entry)
                    }
                }
                setOnLongClickListener {
                    if (selectionMode != null) return@setOnLongClickListener false
                    if (fileClipboard != null) showEntryMenu(this, entry) else toggleSelected(entry)
                    true
                }
                setOnContextClickListener {
                    if (selectionMode != null) false else { showEntryMenu(this, entry); true }
                }
            }
            cell.addView(FrameLayout(activity).apply {
                addView(glyph, FrameLayout.LayoutParams(dp(62), dp(62)))
                addView(check, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END))
            }, LayoutParams(dp(62), dp(62)).apply { bottomMargin = dp(8) })
            cell.addView(name, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        fun bind(value: AndroidFileManagerController.FileEntry) {
            entry = value
            bindThumbnail(value)
            val pickerSelected = selectionMode?.multiple == true && pickerSelection.containsKey(entry.path)
            cell.contentDescription = if (pickerSelected) activity.getString(R.string.app_file_picker_selected, entry.name)
                else "${if (entry.isDirectory) "文件夹" else "文件"} ${entry.name}"
            name.text = entry.name
            name.alpha = if (entry.hidden) 0.64f else 1f
            val selected = selectedPaths.contains(entry.path) || pickerSelected
            val singleSelected = selectionMode?.multiple == false && pickerSelection.containsKey(entry.path)
            check.visibility = if (selectionMode?.multiple == true && !entry.isDirectory) View.VISIBLE else View.GONE
            check.isChecked = pickerSelected
            cell.isActivated = selected || singleSelected
            cell.isSelected = pickerSelected || singleSelected
            cell.background = if (selected) {
                Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(16))
            } else if (singleSelected || (previewVisible && selectionMode == null && previewEntry?.path == entry.path)) {
                Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(16))
            } else Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
        }

        private fun bindThumbnail(value: AndroidFileManagerController.FileEntry) {
            val generation = ++thumbGeneration
            glyph.scaleType = ImageView.ScaleType.CENTER_INSIDE
            glyph.setPadding(0, 0, 0, 0)
            glyph.background = null
            val iconRes = if (value.isDirectory) R.drawable.ic_folder_24 else FileFormatRegistry.iconRes(value.name)
            glyph.setImageResource(iconRes)
            glyph.imageTintList = android.content.res.ColorStateList.valueOf(
                if (value.isDirectory) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant,
            )
            if (value.isDirectory) return
            thumbnailLoader.load(value.path, value.name, value.modifiedAt, value.size, dp(112)) { bitmap ->
                if (generation != thumbGeneration || bitmap == null) return@load
                glyph.imageTintList = null
                glyph.setImageBitmap(bitmap)
                glyph.scaleType = if (thumbnailLoader.kindOf(value.name) == FileThumbnailLoader.Kind.Apk) {
                    ImageView.ScaleType.CENTER_INSIDE
                } else {
                    ImageView.ScaleType.CENTER_CROP
                }
                glyph.background = Material3Tokens.surface(Color.TRANSPARENT, dp(10))
                glyph.clipToOutline = true
            }
        }
    }

    private fun startDesktopDrag(source: View, entry: AndroidFileManagerController.FileEntry): Boolean {
        if (controller.isInTrash(entry.path)) {
            statusView.text = "回收站内的项目不能建立桌面引用，请先还原"
            DesktopFeedback.show(this@FileManagerPanel, "回收站内的项目不能建立桌面引用，请先还原")
            return false
        }
        val started = DesktopFileDrag(entry.path, entry.name).startFrom(source)
        statusView.text = if (started) "拖到桌面空白处或虚拟文件夹建立引用，原文件保留在原位置" else "无法开始拖动文件"
        return started
    }

    private fun valueCell(value: String): TextView = TextView(activity).apply {
        text = value
        textSize = 9f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun showLoading(message: String) {
        if (directoryAdapter.itemCount == 0) {
            listMessageHost.removeAllViews()
            listMessageHost.addView(emptyState(message))
        }
        statusView.text = message
        baseStatusText = message
    }

    private fun renderError(message: String) {
        if (selectionMode != null && previewEntry != null) clearPreview()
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
            isAllCaps = false
            textSize = 10f
            backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
            cornerRadius = dp(24)
            setPadding(dp(18), 0, dp(18), 0)
            setTextColor(Material3Tokens.OnSurface)
            setOnClickListener { if (restricted) requestRestrictedAccess() else controller.requestBroadStorageAccess() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        listMessageHost.addView(box, FrameLayout.LayoutParams(-1, -2))
        statusView.text = message
        baseStatusText = message
        onMessage("文件管理器：$message")
    }

    private fun emptyState(message: String): View = TextView(activity).apply {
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
            accessText.text = if (granted) "共享存储：已获得文件访问权限" else "共享存储需要“所有文件访问权限”才能像桌面文件管理器一样浏览目录"
            accessButton.visibility = if (granted) View.GONE else View.VISIBLE
            accessButton.text = "授权"
            accessButton.setOnClickListener { controller.requestBroadStorageAccess() }
            accessBar.background = Material3Tokens.surface(
                if (granted) Material3Tokens.SecondaryContainer else Material3Tokens.TertiaryContainer,
                dp(10),
            )
        }
        syncAccessBarVisibility()
    }

    private fun syncAccessBarVisibility() {
        accessBar.visibility = if (ultraCompactPickerLayout || shortLayout && accessButton.visibility != View.VISIBLE) View.GONE else View.VISIBLE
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

    private fun showCreateFolderDialog() {
        val (inputLayout, input) = materialNameInput("文件夹名称")
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "新建文件夹",
                content = inputLayout,
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("create", "创建") {
                    controller.createFolder(currentPath, input.text?.toString().orEmpty()) { result ->
                        result.onSuccess {
                            DesktopFeedback.show(this@FileManagerPanel, "文件夹已创建")
                            refresh()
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
        updatePasteButton()
        updateBatchBarState()
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    private fun exitMultiSelect() {
        multiSelectMode = false
        selectedPaths.clear()
        if (::batchBar.isInitialized) batchBar.visibility = View.GONE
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
        setActionEnabled(pasteButton, fileClipboard != null)
    }

    private fun pasteClipboard() {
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

    private fun showEntryMenu(anchor: View, entry: AndroidFileManagerController.FileEntry) {
        val items = buildList {
            if (controller.isInTrash(entry.path)) {
                add(KotlinDesignActionMenu.Item(11, "还原", iconRes = R.drawable.ic_open_24) {
                    controller.restoreFromTrash(entry) { result ->
                        result.onSuccess { DesktopFeedback.show(this@FileManagerPanel, "已还原"); refresh() }
                            .onFailure { showOperationError("还原失败", it) }
                    }
                })
            }
            if (!entry.isDirectory) {
                add(KotlinDesignActionMenu.Item(1, "打开", iconRes = R.drawable.ic_open_24) { openFile(entry) })
                add(KotlinDesignActionMenu.Item(5, "打开方式", iconRes = R.drawable.ic_open_24) { openFile(entry, choose=true) })
            }
            // 回收站内改名会让还原索引失效，先把项目还原再改名。
            if (!controller.isInTrash(entry.path)) {
                add(KotlinDesignActionMenu.Item(2, "重命名", iconRes = R.drawable.ic_edit_24) { showRenameDialog(entry) })
            }
            add(KotlinDesignActionMenu.Item(7, "复制", iconRes = R.drawable.ic_copy_24) {
                fileClipboard = false to listOf(entry.path); updatePasteButton(); DesktopFeedback.show(this@FileManagerPanel, "已复制")
            })
            add(KotlinDesignActionMenu.Item(8, "剪切", iconRes = R.drawable.ic_edit_24) {
                fileClipboard = true to listOf(entry.path); updatePasteButton(); DesktopFeedback.show(this@FileManagerPanel, "已剪切")
            })
            if (fileClipboard != null) add(KotlinDesignActionMenu.Item(9, "粘贴到此处", iconRes = R.drawable.ic_copy_24) { pasteClipboard() })
            add(KotlinDesignActionMenu.Item(3, "复制路径", iconRes = R.drawable.ic_copy_24) { copyPath(entry.path) })
            add(KotlinDesignActionMenu.Item(6, "属性", iconRes = R.drawable.ic_desktop_file_description_24) { showFileDetails(entry) })
            add(KotlinDesignActionMenu.Item(4, "删除", iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDelete(entry) })
        }
        KotlinDesignActionMenu.show(anchor, items)
    }

    private fun openFile(entry: AndroidFileManagerController.FileEntry, choose: Boolean = false) {
        statusView.text = "正在准备打开 ${entry.name}…"
        controller.prepareForOpen(entry) { result ->
            result.onSuccess { file ->
                val strategy = if (choose) null else FileFormatRegistry.resolveForFile(file, entry.name)?.strategy
                if (strategy == FileOpenStrategy.BuiltinArchive) archives.browse(file, currentPath)
                // PPTX 内置只读预览（ZipFile 解析 OOXML）；解析失败面板内可转系统应用。
                else if (strategy == FileOpenStrategy.BuiltinPresentation) PresentationPreviewPanel.show(activity, dialogHost, Uri.fromFile(file), entry.name)
                // PDF 用内置预览（PdfRenderer）；“打开方式”仍可交回系统应用。
                else if (strategy == FileOpenStrategy.BuiltinPdf) PdfPreviewPanel.show(activity, dialogHost, Uri.fromFile(file), entry.name)
                else onOpenFile(file, entry.name, choose)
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
        showPreview(entry)
    }

    private fun togglePickerSelection(entry: AndroidFileManagerController.FileEntry) {
        if (pickerSelection.remove(entry.path) == null) pickerSelection[entry.path] = entry
        previewEntry = entry
        selectionMode?.onSelectionChanged?.invoke(pickerSelection.values.toList())
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
        showPreview(entry)
    }

    private fun clearPreview() {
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
        if (entry == null) {
            previewName.text = "预览"
            previewInfo.text = "选择文件以预览"
            previewContent.addView(previewGlyph(FileFormatRegistry.iconRes(""), dp(56)), FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            return
        }
        previewName.text = entry.name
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
        val box = FrameLayout(activity)
        val video = VideoView(activity).apply {
            setVideoURI(Uri.fromFile(File(entry.path)))
            setOnPreparedListener { player ->
                player.isLooping = false
                runCatching { seekTo(1) }
            }
            setOnCompletionListener { updateVideoButton(false) }
            setOnErrorListener { _, _, _ ->
                updateVideoButton(false)
                true
            }
        }
        previewVideo = video
        box.addView(video, FrameLayout.LayoutParams(-1, -1))
        val play = MaterialButton(activity).apply {
            text = ""
            isAllCaps = false
            contentDescription = "播放视频"
            setIconResource(R.drawable.ic_play_arrow_24)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = 0
            iconSize = dp(26)
            iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurface)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
            rippleColor = android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 72))
            cornerRadius = dp(24)
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            minimumHeight = dp(48)
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                if (video.isPlaying) {
                    video.pause()
                    updateVideoButton(false)
                } else {
                    video.start()
                    updateVideoButton(true)
                }
            }
        }
        previewVideoButton = play
        box.addView(
            play,
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) },
        )
        previewContent.addView(box, FrameLayout.LayoutParams(-1, -1))
    }

    private fun previewGlyph(iconRes: Int, size: Int): ImageView = ImageView(activity).apply {
        setImageResource(iconRes)
        imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = null
        layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
    }

    private fun updateVideoButton(playing: Boolean) {
        previewVideoButton?.let { button ->
            button.setIconResource(if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24)
            button.contentDescription = if (playing) "暂停视频" else "播放视频"
        }
    }

    private fun stopPreviewVideo() {
        previewVideo?.let { video ->
            runCatching { video.stopPlayback() }
            video.setVideoURI(null)
        }
        previewVideo = null
        previewVideoButton = null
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
        var selectedRow: View? = null
        locationButtons.forEach { (path, item) ->
            val selected = File(path).absolutePath == normalizedCurrent
            item.label.setTextColor(if (selected) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
            item.label.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            item.icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (selected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant,
            )
            if (selected) selectedRow = item.row
        }
        val row = selectedRow
        if (row != null && row.parent === sidebarRows) {
            sidebarHighlight?.moveTo(row.top.toFloat(), row.height.coerceAtLeast(dp(40)), animate = true)
        }
    }

    private fun updateNavigationButtons() {
        setActionEnabled(backButton, history.isNotEmpty())
        setActionEnabled(upButton, currentParentPath != null)
    }

    /**
     * 工具条纯图标按钮：统一走 [DesktopCapsuleControls.capsuleButton] 的圆形触达区，
     * 图标取自 Material Icons，颜色走 token，hover/press 只留 ripple。
     */
    private fun iconAction(iconRes: Int, description: String, onClick: () -> Unit): View =
        DesktopCapsuleControls.capsuleButton(
            context = activity,
            iconRes = iconRes,
            description = description,
            heightPx = dp(48),
            contentColor = Material3Tokens.OnSurfaceVariant,
            widthRatio = 1f,
            filled = false,
            onClick = { onClick() },
        ).apply {
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = description
        }

    /** 图标按钮的禁用态：View 没有 MaterialButton 的禁用着色，用透明度表达。 */
    private fun setActionEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.38f
    }

    /** 列表 / 网格切换：只切布局管理器与条目类型，数据源不变，用渐隐避免硬跳。 */
    private fun toggleViewMode() {
        gridMode = !gridMode
        viewToggleButton.contentDescription = if (gridMode) "切换为列表视图" else "切换为网格视图"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            viewToggleButton.tooltipText = viewToggleButton.contentDescription
        }
        (viewToggleButton as? ViewGroup)?.let { host ->
            if (host.childCount > 0 && host.getChildAt(0) is ImageView) {
                (host.getChildAt(0) as ImageView).setImageResource(
                    if (gridMode) R.drawable.ic_view_list_24 else R.drawable.ic_view_grid_24,
                )
            }
        }
        columnHeader.visibility = if (gridMode || shortLayout) View.GONE else View.VISIBLE
        MaterialSurfaceControls.crossFade(listHost) {
            listView.layoutManager = if (gridMode) {
                GridLayoutManager(activity, gridSpanCount.coerceAtLeast(2))
            } else {
                LinearLayoutManager(activity)
            }
            directoryAdapter.notifyDataSetChanged()
        }
    }

    /** 按可用宽度换算网格列数（最小 148dp 一格），仅在变化时重建布局管理器。 */
    private fun syncGridSpan(width: Int) {
        if (width <= 0) return
        val columns = (width / dp(148)).coerceIn(2, 8)
        if (columns == gridSpanCount) return
        gridSpanCount = columns
        val manager = listView.layoutManager
        if (gridMode && manager is GridLayoutManager) manager.spanCount = columns
    }

        private fun searchInputOrNull(): TextInputEditText? = if (::searchInput.isInitialized) searchInput else null

    private fun compactPath(path: String): String {
        val root = controller.sharedRoot.absolutePath
        val trash = controller.trashRoot.absolutePath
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
        const val SORT_PREFS = "androiddesktop.file_manager"
        const val KEY_SORT_FIELD = "file_manager_sort_field"
        const val KEY_SORT_ASCENDING = "file_manager_sort_ascending"
    }
}
