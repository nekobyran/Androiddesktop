package io.github.androiddesktop.files

import android.app.Activity
import android.content.ClipData
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import io.github.androiddesktop.DefaultAppIconDrawable
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.DesktopFileIcons
import io.github.androiddesktop.DesktopItemKind
import io.github.androiddesktop.DesktopItemRecord
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import kotlin.math.roundToInt

/**
 * 桌面虚拟文件夹的数据入口。
 *
 * 这里的 [id] 是桌面条目标识，不是文件系统路径；实现方不得把它交给
 * `java.io.File`、文件管理器控制器或任何路径解析接口。子项由 [children]
 * 每次刷新时重新读取，避免虚拟文件夹缓存过期。
 */
data class DesktopFolderSource(
    val id: String,
    val title: String,
    val children: () -> List<DesktopItemRecord>,
    val icon: (DesktopItemRecord) -> Drawable?,
    val open: (String, View) -> Unit,
    val menu: (String, View) -> Unit,
    val add: () -> Unit,
)

/** 把桌面虚拟文件夹包装成文件管理器真实标签页，供 `addWindow(fileInitialTab = ...)` 使用。 */
fun desktopFolderTab(source: DesktopFolderSource): FileTabTransfer = FileTabTransfer(DesktopFolderTab(source))

/**
 * 虚拟文件夹标签页在窗口之间移动时保留的内容。
 *
 * 首次挂载才创建面板；拖出标签时面板已存在，同一 Activity 内直接重新挂载，
 * 不复制数据，也不把虚拟标识写进文件系统。
 */
internal class DesktopFolderTab internal constructor(
    internal val source: DesktopFolderSource,
) {
    internal var panel: DesktopFolderPanel? = null
}

/**
 * 文件管理器里的桌面文件夹内容页。
 *
 * 列表只呈现应用快捷方式和文件引用：应用使用真实启动图标并叠加快捷方式角标，
 * 文件使用格式图标。点击和长按都委托给 [DesktopFolderSource]，页面本身不解析路径。
 */
internal class DesktopFolderPanel(
    private val activity: Activity,
    private val source: DesktopFolderSource,
    private val onMessage: (String) -> Unit,
    onBack: () -> Unit,
) : LinearLayout(activity) {
    var onBack: () -> Unit = onBack
    private val mainHandler = Handler(Looper.getMainLooper())
    private val adapter = FolderAdapter()
    private lateinit var listView: RecyclerView
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptyBody: TextView
    private lateinit var statusView: TextView
    private var pendingRefresh: Runnable? = null
    private var disposed = false

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(
            Material3Tokens.Surface,
            dp(24),
            ColorUtils.setAlphaComponent(Material3Tokens.Outline, 42),
            1,
        )
        setPadding(dp(6), dp(6), dp(6), dp(6))
        addView(buildToolbar(), LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
        addView(buildListHost(), LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        statusView = TextView(activity).apply {
            bodyStyle(11f)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(statusView, LayoutParams(LayoutParams.MATCH_PARENT, dp(30)))
        contentDescription = "桌面文件夹 ${source.title}"
        refresh()
    }

    private val dropBounds = android.graphics.Rect()
    fun acceptsShortcutAt(x: Int, y: Int): Boolean =
        (listView.parent as View).getGlobalVisibleRect(dropBounds) && dropBounds.contains(x, y)

    fun childAtScreen(x: Int, y: Int): DesktopItemRecord? {
        val origin = IntArray(2)
        listView.getLocationOnScreen(origin)
        val row = listView.findChildViewUnder((x - origin[0]).toFloat(), (y - origin[1]).toFloat()) ?: return null
        return adapter.currentList.getOrNull(listView.getChildAdapterPosition(row))
    }

    fun onTabShown() {
        if (!disposed) refresh()
    }

    fun onTabHidden() {
        cancelPendingRefresh()
    }

    fun onHostResume() {
        if (!disposed) refresh()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) refresh()
    }

    fun dispose() {
        disposed = true
        cancelPendingRefresh()
        adapter.submitList(emptyList())
        listView.adapter = null
    }

    fun refresh() {
        if (disposed) return
        val records = try {
            source.children()
        } catch (error: Throwable) {
            showLoadError(error)
            return
        }
        adapter.submitList(records)
        renderState(records)
    }

    private fun showLoadError(error: Throwable) {
        adapter.submitList(emptyList())
        emptyTitle.text = "无法读取此文件夹"
        emptyBody.text = error.message?.takeIf { it.isNotBlank() } ?: "请稍后重试"
        emptyState.visibility = View.VISIBLE
        listView.visibility = View.GONE
        statusView.text = "读取失败"
        onMessage("桌面文件夹读取失败：${emptyBody.text}")
    }

    private fun renderState(records: List<DesktopItemRecord>) {
        val empty = records.isEmpty()
        emptyTitle.text = activity.getString(R.string.desktop_folder_empty)
        emptyBody.text = "添加应用或文件引用后，会显示在这里"
        listView.visibility = if (empty) View.GONE else View.VISIBLE
        emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        val apps = records.count { it.kind == DesktopItemKind.App }
        val files = records.count { it.kind == DesktopItemKind.File }
        val folders = records.count { it.kind == DesktopItemKind.Folder }
        statusView.text = buildString {
            append(records.size).append(" 个项目")
            if (apps > 0) append(" · ").append(apps).append(" 个应用")
            if (files > 0) append(" · ").append(files).append(" 个文件")
            if (folders > 0) append(" · ").append(folders).append(" 个文件夹")
        }
    }

    private fun buildToolbar(): View {
        val row = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
        }
        row.addView(
            iconButton(R.drawable.ic_browser_back_24, "返回") { onBack() },
            LayoutParams(dp(48), dp(48)),
        )
        val mark = ImageView(activity).apply {
            setImageResource(R.drawable.ic_folder_open_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(mark, LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(2) })
        val labels = LinearLayout(activity).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labels.addView(TextView(activity).apply {
            text = source.title.ifBlank { "桌面文件夹" }
            setTextColor(Material3Tokens.OnSurface)
            textSize = 14.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        labels.addView(TextView(activity).apply {
            text = "桌面文件夹"
            bodyStyle(11f)
            maxLines = 1
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(8)
            rightMargin = dp(4)
        })
        row.addView(
            iconButton(R.drawable.ic_add_24, "添加项目") { performAdd() },
            LayoutParams(dp(48), dp(48)),
        )
        row.addView(
            iconButton(R.drawable.ic_refresh_24, "刷新文件夹") { refresh() },
            LayoutParams(dp(48), dp(48)),
        )
        return row
    }

    private fun buildListHost(): View {
        val host = FrameLayout(activity)
        listView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = this@DesktopFolderPanel.adapter
            itemAnimator = null
            setHasFixedSize(true)
            clipToPadding = false
            setPadding(dp(2), dp(2), dp(2), dp(2))
            contentDescription = "桌面文件夹内容"
        }
        host.addView(listView, FrameLayout.LayoutParams(-1, -1))
        emptyState = LinearLayout(activity).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_folder_open_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(56), dp(56)))
            emptyTitle = TextView(activity).apply {
                titleStyle(16f)
                gravity = Gravity.CENTER
                text = activity.getString(R.string.desktop_folder_empty)
            }
            addView(emptyTitle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
            emptyBody = TextView(activity).apply {
                bodyStyle(12f)
                gravity = Gravity.CENTER
                text = "添加应用或文件引用后，会显示在这里"
            }
            addView(emptyBody, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
            addView(MaterialButton(activity).apply {
                text = activity.getString(R.string.desktop_folder_add_app)
                isAllCaps = false
                setIconResource(R.drawable.ic_add_24)
                iconTint = ColorStateList.valueOf(Material3Tokens.OnPrimary)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconPadding = dp(6)
                iconSize = dp(18)
                setTextColor(Material3Tokens.OnPrimary)
                textSize = 13f
                backgroundTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                cornerRadius = dp(24)
                insetTop = 0
                insetBottom = 0
                setOnClickListener { performAdd() }
            }, LayoutParams(dp(150), dp(48)).apply { topMargin = dp(14) })
        }
        host.addView(emptyState, FrameLayout.LayoutParams(-1, -1))
        return host
    }

    private fun performAdd() {
        if (disposed) return
        runCatching { source.add() }
            .onFailure { onMessage("添加项目失败：${it.message.orEmpty()}") }
        scheduleRefresh()
    }

    private fun performOpen(record: DesktopItemRecord, anchor: View) {
        if (disposed) return
        runCatching { source.open(record.id, anchor) }
            .onFailure { onMessage("打开 ${record.title} 失败：${it.message.orEmpty()}") }
    }

    private fun performMenu(record: DesktopItemRecord, anchor: View, haptic: Boolean) {
        if (disposed) return
        if (haptic) anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        runCatching { source.menu(record.id, anchor) }
            .onFailure { onMessage("打开 ${record.title} 菜单失败：${it.message.orEmpty()}") }
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        cancelPendingRefresh()
        val runnable = Runnable {
            pendingRefresh = null
            if (!disposed && isAttachedToWindow) refresh()
        }
        pendingRefresh = runnable
        mainHandler.postDelayed(runnable, 500L)
    }

    private fun cancelPendingRefresh() {
        pendingRefresh?.let { mainHandler.removeCallbacks(it) }
        pendingRefresh = null
    }

    private fun iconButton(iconRes: Int, description: String, action: () -> Unit): View =
        DesktopCapsuleControls.capsuleButton(
            context = activity,
            iconRes = iconRes,
            description = description,
            heightPx = dp(48),
            contentColor = Material3Tokens.OnSurfaceVariant,
            widthRatio = 1f,
            filled = false,
            onClick = { action() },
        ).apply {
            if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = description
        }

    private fun bindIcon(holder: FolderHolder, record: DesktopItemRecord) {
        val explicit = runCatching { source.icon(record) }.getOrNull()
        val drawable: Drawable? = if (explicit != null) {
            holder.icon.imageTintList = null
            explicit
        } else when (record.kind) {
            DesktopItemKind.App -> {
                holder.icon.imageTintList = null
                DefaultAppIconDrawable(
                    record.title,
                    record.title.firstOrNull()?.toString().orEmpty(),
                    record.packageName,
                )
            }
            DesktopItemKind.Folder -> {
                holder.icon.imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                ContextCompat.getDrawable(activity, R.drawable.ic_folder_24)
            }
            DesktopItemKind.File -> {
                val path = record.filePath.orEmpty()
                holder.icon.imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                ContextCompat.getDrawable(activity, DesktopFileIcons.iconRes(path))
            }
        }
        holder.icon.scaleType = ImageView.ScaleType.FIT_CENTER
        holder.icon.setPadding(dp(2), dp(2), dp(2), dp(2))
        holder.icon.setImageDrawable(drawable)
        holder.shortcutBadge.visibility = if (record.kind == DesktopItemKind.App) View.VISIBLE else View.GONE
    }

    private fun itemLabel(record: DesktopItemRecord): String = when (record.kind) {
        DesktopItemKind.App -> "应用快捷方式"
        DesktopItemKind.Folder -> "文件夹"
        DesktopItemKind.File -> record.filePath
            ?.takeIf { it.isNotBlank() }
            ?.let { "文件 · ${FileFormatRegistry.typeLabel(it)}" }
            ?: "文件"
    }

    private inner class FolderAdapter : ListAdapter<DesktopItemRecord, FolderHolder>(
        object : DiffUtil.ItemCallback<DesktopItemRecord>() {
            override fun areItemsTheSame(oldItem: DesktopItemRecord, newItem: DesktopItemRecord) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DesktopItemRecord, newItem: DesktopItemRecord) =
                oldItem == newItem
        },
    ) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = FolderHolder()

        override fun onBindViewHolder(holder: FolderHolder, position: Int) =
            holder.bind(getItem(position))
    }

    private inner class FolderHolder : RecyclerView.ViewHolder(
        LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(3), dp(5), dp(3))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            isClickable = true
            isFocusable = true
            layoutParams = RecyclerView.LayoutParams(-1, dp(58))
        },
    ) {
        private val row = itemView as LinearLayout
        val icon = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val shortcutBadge: View = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Material3Tokens.Primary)
                setStroke(dp(1).coerceAtLeast(1), Material3Tokens.Surface)
            }
            addView(
                ImageView(activity).apply {
                    setImageResource(R.drawable.ic_open_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimary)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                FrameLayout.LayoutParams(dp(11), dp(11), Gravity.CENTER),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val title = TextView(activity).apply {
            setTextColor(Material3Tokens.OnSurface)
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        private val subtitle = TextView(activity).apply {
            bodyStyle(11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        private val more = MaterialButton(activity).apply {
            text = ""
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            setIconResource(R.drawable.ic_browser_more_24)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 64))
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconPadding = 0
            iconSize = dp(20)
            cornerRadius = dp(24)
            isFocusable = true
        }

        init {
            val iconHost = FrameLayout(activity).apply {
                clipChildren = false
                clipToPadding = false
                addView(icon, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER))
                addView(
                    shortcutBadge,
                    FrameLayout.LayoutParams(dp(16), dp(16), Gravity.BOTTOM or Gravity.START).apply {
                        leftMargin = dp(1)
                        bottomMargin = dp(2)
                    },
                )
            }
            row.addView(iconHost, LayoutParams(dp(46), dp(58)))
            val labels = LinearLayout(activity).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            row.addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(6)
                rightMargin = dp(4)
            })
            row.addView(more, LayoutParams(dp(44), dp(48)))
        }

        fun bind(record: DesktopItemRecord) {
            bindIcon(this, record)
            title.text = record.title.ifBlank { "未命名项目" }
            subtitle.text = itemLabel(record)
            row.contentDescription = when (record.kind) {
                DesktopItemKind.App -> "应用快捷方式 ${record.title}"
                DesktopItemKind.Folder -> "文件夹 ${record.title}"
                DesktopItemKind.File -> "文件 ${record.title}"
            }
            more.contentDescription = "项目操作 ${record.title}"
            row.setOnClickListener { performOpen(record, row) }
            fun startDrag(): Boolean = when (record.kind) {
                DesktopItemKind.App -> row.startDragAndDrop(
                    ClipData.newPlainText(record.title, record.packageName),
                    View.DragShadowBuilder(icon), record, 0,
                )
                DesktopItemKind.File -> DesktopFileDrag(requireNotNull(record.filePath), record.title, record.id).startFrom(icon)
                DesktopItemKind.Folder -> false
            }
            row.setOnLongClickListener { startDrag() }
            var mouseDown = false
            var x = 0f
            var y = 0f
            val slop = ViewConfiguration.get(activity).scaledTouchSlop
            row.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mouseDown = event.isFromSource(InputDevice.SOURCE_MOUSE) && event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)
                        x = event.rawX
                        y = event.rawY
                        if (mouseDown) view.parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> if (mouseDown && kotlin.math.hypot(event.rawX - x, event.rawY - y) > slop) {
                        mouseDown = false
                        view.cancelLongPress()
                        view.parent.requestDisallowInterceptTouchEvent(false)
                        return@setOnTouchListener startDrag()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mouseDown = false
                        view.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
            row.setOnContextClickListener {
                performMenu(record, row, haptic = false)
                true
            }
            more.setOnClickListener { performMenu(record, more, haptic = false) }
        }
    }

    private fun TextView.bodyStyle(sizeSp: Float) {
        setTextColor(Material3Tokens.OnSurfaceVariant)
        textSize = sizeSp
        includeFontPadding = false
    }

    private fun TextView.titleStyle(sizeSp: Float) {
        setTextColor(Material3Tokens.OnSurface)
        textSize = sizeSp
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
