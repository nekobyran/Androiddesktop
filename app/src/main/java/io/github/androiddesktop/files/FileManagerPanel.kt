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
import io.github.androiddesktop.KotlinDesignActionMenu
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec


import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

import com.google.android.material.button.MaterialButton


import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView

import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.DesktopFileIcons
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.R

import java.io.File
import java.util.ArrayDeque
import java.util.Date
import kotlin.math.ln
import kotlin.math.pow

class FileManagerPanel(
    private val activity: Activity,
    private val controller: AndroidFileManagerController,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onMessage: (String) -> Unit,
    private val onOpenFile: (File, String, Boolean) -> Unit,
    initialPath: String = controller.sharedRoot.absolutePath,
) : LinearLayout(activity) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val history = ArrayDeque<String>()
    private val locationButtons = LinkedHashMap<String, TextView>()
    private lateinit var pathView: TextView
    private lateinit var toolbarHost: LinearLayout
    private lateinit var navigationRow: LinearLayout
    private lateinit var searchLayout: TextInputLayout
    private lateinit var sidebar: View
    private lateinit var locationLayout: TextInputLayout
    private lateinit var locationPicker: MaterialAutoCompleteTextView
    private lateinit var dateHeader: TextView
    private lateinit var typeHeader: TextView
    private var compactLayout = false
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
    private lateinit var zipButton: MaterialButton
    private var zipListingPath: String? = null
        private lateinit var upButton: MaterialButton
        private lateinit var backButton: MaterialButton
    private var currentPath = initialPath
    val locationPath: String get() = currentPath
    var onLocationChanged: ((String) -> Unit)? = null
    private var currentParentPath: String? = null
    private var applicationDocumentsLocation = false
    private var generation = 0
    private var disposed = false
    private var searchRunnable: Runnable? = null

    private val accessListener: (AndroidFileManagerController.AccessState) -> Unit = {
        if (!disposed) updateAccessBar()
    }

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(16), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 42), 1)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        controller.addAccessListener(accessListener)
                addView(buildToolbar(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(buildBody(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(5) })
        navigate(initialPath, addHistory = false)
    }

    fun onHostResume() {
        if (disposed) return
        updateAccessBar()
        refresh()
        controller.refreshAccessState()
    }

    fun openLocation(path: String) = navigate(path)

    fun receiveDroppedFile(path: String) {
        controller.resolveDroppedEntry(path) { result ->
            if (!disposed) result.onSuccess { entry ->
                if (entry.isDirectory) navigate(entry.path) else openFile(entry)
            }.onFailure { showOperationError("接收文件失败", it) }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        applyResponsiveLayout(View.MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyResponsiveLayout(width: Int) {
        val compact = width < dp(720)
        if (compact == compactLayout) return
        compactLayout = compact
        val focused = searchInput.hasFocus()
        (searchLayout.parent as ViewGroup).removeView(searchLayout)
        if (compact) {
            toolbarHost.addView(searchLayout, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)).apply { topMargin = dp(4) })
        } else {
            navigationRow.addView(searchLayout, LayoutParams(dp(196), LayoutParams.MATCH_PARENT).apply { leftMargin = dp(4) })
        }
        if (focused) searchInput.requestFocus()
        sidebar.visibility = if (compact) View.GONE else View.VISIBLE
        locationLayout.visibility = if (compact) View.VISIBLE else View.GONE
        if (!compact) locationPicker.dismissDropDown()
        dateHeader.visibility = if (compact) View.GONE else View.VISIBLE
        typeHeader.visibility = if (compact) View.GONE else View.VISIBLE
        directoryAdapter.notifyItemRangeChanged(0, directoryAdapter.itemCount)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        archives.dispose()
        searchRunnable?.let(mainHandler::removeCallbacks)
        controller.removeAccessListener(accessListener)
        onLocationChanged = null
    }

    private fun buildToolbar(): View {
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(12))
            setPadding(dp(4), dp(3), dp(4), dp(3))
        }
        navigationRow = row
        backButton = actionButton("‹", "返回") { goBack() }
        upButton = actionButton("↑", "上一级") { currentParentPath?.let { navigate(it) } }
        row.addView(backButton, LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        row.addView(upButton, LayoutParams(dp(48), LayoutParams.MATCH_PARENT).apply { leftMargin = dp(2) })

        pathView = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurface)
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            setPadding(dp(10), 0, dp(8), 0)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(10), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 38), 1)
            contentDescription = "androiddesktop-files-current-path"
        }
        row.addView(pathView, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            leftMargin = dp(4)
            rightMargin = dp(4)
        })

        row.addView(actionButton("＋", "新建文件夹") { showCreateFolderDialog() }, LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        zipButton = actionButton("ZIP", "创建 ZIP") {
            zipListingPath?.let { archives.create(it, directoryAdapter.currentList) }
        }.apply { isEnabled = false }
        row.addView(zipButton, LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        row.addView(actionButton("↻", "刷新") { refresh() }, LayoutParams(dp(48), LayoutParams.MATCH_PARENT).apply { leftMargin = dp(2) })

        searchLayout = TextInputLayout(activity).apply {
            hint = "搜索此文件夹"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            val radius = dp(14).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
        }
        searchInput = TextInputEditText(activity).apply {
            setSingleLine(true)
            textSize = 11f
            contentDescription = "androiddesktop-files-search"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = scheduleSearch()
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        searchLayout.addView(searchInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                row.addView(searchLayout, LayoutParams(dp(196), LayoutParams.MATCH_PARENT).apply { leftMargin = dp(4) })
        return LinearLayout(activity).apply {
            orientation = VERTICAL
            toolbarHost = this
            addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dp(64)))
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
        locationLayout = TextInputLayout(activity, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = "位置"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            visibility = View.GONE
        }
        locationPicker = MaterialAutoCompleteTextView(activity).apply {
            inputType = android.text.InputType.TYPE_NULL
            setSimpleItems(controller.locations.map { it.label }.toTypedArray())
            contentDescription = "androiddesktop-files-location-dropdown"
            setOnItemClickListener { _, _, position, _ -> navigate(controller.locations[position].path) }
        }
        locationLayout.addView(locationPicker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        right.addView(locationLayout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
        accessBar = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(10))
            setPadding(dp(8), dp(4), dp(5), dp(4))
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
            cornerRadius = dp(10)
            minimumHeight = dp(48)
            minHeight = dp(48)
            minWidth = 0
            setPadding(dp(9), 0, dp(9), 0)
        }
        accessBar.addView(accessText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        accessBar.addView(accessButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { leftMargin = dp(6) })
        right.addView(accessBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        right.addView(buildColumnHeader(), LayoutParams(LayoutParams.MATCH_PARENT, dp(30)).apply { topMargin = dp(4) })

        listHost = FrameLayout(activity).apply {
            contentDescription = "androiddesktop-files-directory-list"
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
            setPadding(dp(8), 0, dp(8), 0)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(8))
        }
        right.addView(statusView, LayoutParams(LayoutParams.MATCH_PARENT, dp(26)).apply { topMargin = dp(3) })
        body.addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        return body
    }

    private fun buildSidebar(): View {
        val host = LinearLayout(activity).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(12))
            setPadding(dp(5), dp(7), dp(5), dp(7))
        }
        host.addView(TextView(activity).apply {
            text = "此电脑"
            textSize = 11f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), 0, dp(5))
        })
        val scrollContent = LinearLayout(activity).apply { orientation = VERTICAL }
        controller.locations.forEachIndexed { index, location ->
            if (index == 6) {
                scrollContent.addView(TextView(activity).apply {
                    text = "Android"
                    textSize = 9f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    setPadding(dp(8), dp(10), 0, dp(3))
                })
            }
            val item = TextView(activity).apply {
                text = "${location.glyph}  ${location.label}"
                textSize = 10.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(9), 0, dp(5), 0)
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(9))
                contentDescription = "androiddesktop-files-location-${location.label}"
                setOnClickListener { navigate(location.path) }
            }
            locationButtons[location.path] = item
            scrollContent.addView(item, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)).apply { bottomMargin = dp(2) })
        }
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            addView(scrollContent)
        }
        host.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        return host
    }

    private fun buildColumnHeader(): View = LinearLayout(activity).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(8))
        setPadding(dp(7), 0, dp(7), 0)
        addView(headerCell("名称"), LayoutParams(0, LayoutParams.MATCH_PARENT, 2.3f))
        dateHeader = headerCell("修改日期")
        typeHeader = headerCell("类型")
        addView(dateHeader, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.35f))
        addView(typeHeader, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f))
        addView(headerCell("大小"), LayoutParams(0, LayoutParams.MATCH_PARENT, 0.8f))
        addView(View(activity), LayoutParams(dp(48), 1))
    }

    private fun headerCell(label: String): TextView = TextView(activity).apply {
        text = label
        textSize = 9f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        gravity = Gravity.CENTER_VERTICAL
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private fun navigate(path: String, addHistory: Boolean = true) {
        if (disposed) return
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
        zipButton.isEnabled = false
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
                        zipButton.isEnabled = true
                    }
                }
                updateNavigationButtons()
            }.onFailure { error ->
                renderError(error.message ?: error.javaClass.simpleName)
                updateNavigationButtons()
            }
        }
        if (query.isEmpty()) controller.listDirectory(currentPath, callback) else controller.search(currentPath, query, callback)
    }

    private fun scheduleSearch() {
        if (!::searchInput.isInitialized || disposed) return
        searchRunnable?.let(mainHandler::removeCallbacks)
        searchRunnable = Runnable { loadCurrent() }.also { mainHandler.postDelayed(it, SEARCH_DEBOUNCE_MS) }
    }

    private fun renderListing(listing: AndroidFileManagerController.DirectoryListing, query: String, onCommitted: () -> Unit) {
        directoryAdapter.submitList(listing.entries) { onCommitted() }
        listMessageHost.removeAllViews()
        if (listing.entries.isEmpty()) {
            listMessageHost.addView(emptyState(if (query.isEmpty()) "此文件夹为空" else "没有匹配“$query”的项目"))
        }
        val dirs = listing.entries.count { it.isDirectory }
        val files = listing.entries.size - dirs
        statusView.text = buildString {
            append("${listing.entries.size} 个项目 · $dirs 个文件夹 · $files 个文件")
            listing.searchedNodes?.let { append(" · 已扫描 $it 项") }
            if (isRestrictedPath(currentPath)) append(" · Android 受限目录")
        }
    }

    private inner class FileListAdapter : ListAdapter<AndroidFileManagerController.FileEntry, FileRowHolder>(
        object : DiffUtil.ItemCallback<AndroidFileManagerController.FileEntry>() {
            override fun areItemsTheSame(old: AndroidFileManagerController.FileEntry, new: AndroidFileManagerController.FileEntry) = old.path == new.path
            override fun areContentsTheSame(old: AndroidFileManagerController.FileEntry, new: AndroidFileManagerController.FileEntry) = old == new
        },
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = FileRowHolder(LinearLayout(activity))
        override fun onBindViewHolder(holder: FileRowHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class FileRowHolder(private val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        private lateinit var entry: AndroidFileManagerController.FileEntry
        private val glyph = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(2), dp(2), dp(2), dp(2))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val name = valueCell("").apply { textSize = 10.5f; setTextColor(Material3Tokens.OnSurface) }
        private val date = valueCell("")
        private val type = valueCell("")
        private val size = valueCell("")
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
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(8))
            layoutParams = RecyclerView.LayoutParams(-1, dp(48))
            setOnClickListener {
                if (entry.isDirectory) navigate(entry.path) else openFile(entry)
            }
            setOnLongClickListener {
                if (entry.isDirectory) showEntryMenu(this, entry) else startDesktopDrag(this, entry)
                true
            }
            setOnContextClickListener { showEntryMenu(this, entry); true }
            var mouseDown = false
            var startX = 0f
            var startY = 0f
            val slop = ViewConfiguration.get(activity).scaledTouchSlop
            setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mouseDown = event.isFromSource(InputDevice.SOURCE_MOUSE) &&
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
        nameCell.addView(glyph, LayoutParams(dp(28), LayoutParams.MATCH_PARENT))
        nameCell.addView(name, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        row.addView(nameCell, LayoutParams(0, LayoutParams.MATCH_PARENT, 2.3f))
        row.addView(date, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.35f))
        row.addView(type, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f))
        row.addView(size, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.8f))
        row.addView(more, LayoutParams(dp(48), dp(48)))
        }
        fun bind(value: AndroidFileManagerController.FileEntry) {
            entry = value
            row.contentDescription = "${if (entry.isDirectory) "文件夹" else "文件"} ${entry.name}"
            more.contentDescription = "文件操作 ${entry.name}"
            glyph.setImageResource(if (entry.isDirectory) R.drawable.ic_folder_24 else DesktopFileIcons.iconRes(entry.path))
            glyph.imageTintList = android.content.res.ColorStateList.valueOf(if (entry.isDirectory) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
            name.text = entry.name
            name.alpha = if (entry.hidden) 0.64f else 1f
            date.text = formatDate(entry.modifiedAt)
            type.text = if (entry.isDirectory) "文件夹" else fileType(entry.name)
            size.text = if (entry.isDirectory) "" else formatBytes(entry.size ?: 0L)
            date.visibility = if (compactLayout) View.GONE else View.VISIBLE
            type.visibility = if (compactLayout) View.GONE else View.VISIBLE
        }
    }

    private fun startDesktopDrag(source: View, entry: AndroidFileManagerController.FileEntry): Boolean {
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
    }

    private fun renderError(message: String) {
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
            cornerRadius = dp(12)
            setTextColor(Material3Tokens.OnSurface)
            setOnClickListener { if (restricted) requestRestrictedAccess() else controller.requestBroadStorageAccess() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        listMessageHost.addView(box, FrameLayout.LayoutParams(-1, -2))
        statusView.text = message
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
    }

    private fun requestRestrictedAccess() {
        controller.requestRestrictedAccess { state ->
            updateAccessBar()
            DesktopFeedback.show(this, state.message)
            onMessage("文件管理器 Android/data 权限：${state.message}")
            if (state.granted) refresh()
        }
    }

        private fun materialNameInput(label: String, initialValue: String = ""): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(activity).apply {
            hint = label
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val input = TextInputEditText(activity).apply {
            setText(initialValue)
            setSingleLine(true)
            setSelectAllOnFocus(true)
        }
        layout.addView(input, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
                            DesktopFeedback.show(this, "文件夹已创建")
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
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "删除“${entry.name}”？",
                message = if (entry.isDirectory) "将递归删除此文件夹及其中内容，此操作无法撤销。" else "此操作无法撤销。",
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("delete", "删除") {
                    controller.delete(entry) { result ->
                        result.onSuccess {
                            DesktopFeedback.show(this, "已删除")
                            refresh()
                        }.onFailure { showOperationError("删除失败", it) }
                    }
                },
                preferredWidthDp = 440,
                preferredHeightDp = 260,
            ),
        )
    }

    private fun showEntryMenu(anchor: View, entry: AndroidFileManagerController.FileEntry) {
        val items = buildList {
            if (!entry.isDirectory) {
                add(KotlinDesignActionMenu.Item(1, "打开", iconRes = R.drawable.ic_open_24) { openFile(entry) })
                add(KotlinDesignActionMenu.Item(5, "打开方式", iconRes = R.drawable.ic_open_24) { openFile(entry, choose=true) })
            }
            add(KotlinDesignActionMenu.Item(2, "重命名", iconRes = R.drawable.ic_edit_24) { showRenameDialog(entry) })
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
                if (!choose && entry.name.endsWith(".zip", ignoreCase = true)) archives.browse(file, currentPath)
                else onOpenFile(file, entry.name, choose)
                statusView.text = entry.name
            }.onFailure { showOperationError("打开失败", it) }
        }
    }

    private fun showFileDetails(entry: AndroidFileManagerController.FileEntry) {
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = entry.name,
                message = "路径：${entry.path}\n类型：${fileType(entry.name)}\n大小：${formatBytes(entry.size ?: 0L)}\n修改：${formatDate(entry.modifiedAt)}",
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
        DesktopFeedback.show(this, "路径已复制")
    }

    private fun showOperationError(prefix: String, error: Throwable) {
        val message = "$prefix：${error.message ?: error.javaClass.simpleName}"
        DesktopFeedback.show(this, message, longDuration = true)
        statusView.text = message
        onMessage("文件管理器：$message")
    }

    private fun updateSelection() {
        val normalizedCurrent = File(currentPath).absolutePath
        val location = controller.locations.filter { normalizedCurrent == it.path || normalizedCurrent.startsWith(it.path + File.separator) }
            .maxByOrNull { it.path.length }
        locationPicker.setText(location?.label.orEmpty(), false)
        locationButtons.forEach { (path, view) ->
            val selected = File(path).absolutePath == normalizedCurrent
            view.setTextColor(if (selected) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
            view.typeface = if (selected) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            view.background = Material3Tokens.ripple(
                if (selected) Material3Tokens.PrimaryContainer else Color.TRANSPARENT,
                dp(9),
            )
        }
    }

    private fun updateNavigationButtons() {
        backButton.isEnabled = history.isNotEmpty()
        backButton.alpha = if (backButton.isEnabled) 1f else 0.42f
        upButton.isEnabled = currentParentPath != null
        upButton.alpha = if (upButton.isEnabled) 1f else 0.42f
    }

        private fun actionButton(glyph: String, description: String, onClick: () -> Unit): MaterialButton = MaterialButton(activity).apply {
        text = glyph
        textSize = 15f
        isAllCaps = false
        contentDescription = "androiddesktop-files-$description"
        backgroundTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
        cornerRadius = dp(10)
        setTextColor(Material3Tokens.OnSurface)
        minimumHeight = dp(48)
        minHeight = dp(48)
        minWidth = dp(48)
        setPadding(0, 0, 0, 0)
        setOnClickListener { onClick() }
    }

        private fun searchInputOrNull(): TextInputEditText? = if (::searchInput.isInitialized) searchInput else null

    private fun compactPath(path: String): String {
        val root = controller.sharedRoot.absolutePath
        return if (path.startsWith(root)) {
            val suffix = path.removePrefix(root).replace(File.separator, " › ").trim()
            if (suffix.isBlank()) "此电脑" else "此电脑 › ${suffix.trim('›', ' ')}"
        } else path
    }

    private fun isRestrictedPath(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        return normalized.contains("/Android/data") || normalized.contains("/Android/obb")
    }

    private fun fileType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return when (extension) {
            "jpg", "jpeg", "png", "webp", "gif", "heic", "avif" -> "图片"
            "mp4", "mkv", "webm", "avi", "mov", "flv" -> "视频"
            "mp3", "flac", "wav", "m4a", "aac", "ogg" -> "音频"
            "apk" -> "Android 应用包"
            "zip", "7z", "rar", "tar", "gz" -> "压缩文件"
            "txt", "md", "log", "json", "xml", "yaml", "yml" -> "文本"
            "pdf" -> "PDF"
            else -> if (extension.isBlank()) "文件" else extension.uppercase()
        }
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
    }
}
