package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnAttach
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自有应用市场面板。
 *
 * 列表来自仓库 index.json；点应用展开详情，显示 manifest 关键信息并给出安装按钮、
 * 下载进度与已安装状态。目录来自官方来源并缓存到本地。
 */
class AppMarketPanel(
    context: Context,
    private val repository: AppMarketRepository = AppMarketRepository(context),
    private val onStatus: (String) -> Unit = {},
    private val onOpenWebApp: ((name: String, entryPath: String) -> Unit)? = null,
    private val onRequestRegisterDesktopApp: ((name: String, entryPath: String) -> Unit)? = null,
    private val onInstallApk: ((File) -> Boolean)? = null,
    private val onOpenAndroidApp: ((String) -> Unit)? = null,
) : LinearLayout(context), BuiltinDisplayTarget {

    private val scroll = ScrollView(context)
    private val filters = LinearLayout(context).apply { orientation = VERTICAL }
    private val toolbar = LinearLayout(context)
    private val catalogTitle = TextView(context)
    private val backButton = iconAction(R.drawable.ic_browser_back_24, context.getString(R.string.market_return)) {
        handleMobileBack()
    }
    private var phone = GlobalUiScale.mode(context) == DesktopDisplayMode.Android
    private var detailId: String? = null
    private var listOffset = 0

    private val statusView = TextView(context)
    private val listHost = LinearLayout(context)
    private val searchInput = TextInputEditText(context)
    private val chipHost = LinearLayout(context)
    private val updateOnlyCheck = BuiltinMaterialActions.filterChip(chipHost)
    private val expandedIds = mutableSetOf<String>()
    private val refreshButton: MaterialButton
    private var index: AppMarketIndex? = null
    private val cardProgress = HashMap<String, LinearProgressIndicator>()
    private val cardAction = HashMap<String, MaterialButton>()
    private var installedBlock: View? = null
    private val busy = mutableMapOf<String, Int>()
    private var query: String = ""
    private var selectedCategory: String = CATEGORY_ALL
    private var updateOnly: Boolean = false
    private var fallbackNotice: String? = null

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
        refreshButton = iconAction(R.drawable.ic_refresh_24, "刷新官方目录") { loadIndex(force = true) }
        toolbar.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        backButton.isVisible = false
        toolbar.addView(backButton, LayoutParams(dp(48), dp(48)))
        toolbar.addView(catalogTitle.apply {
            setText(R.string.market_catalog)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setTextColor(Material3Tokens.OnSurface)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LayoutParams(0, -2, 1f))
        toolbar.addView(iconAction(R.drawable.ic_add_24, "新建 Web 应用") { createBlankWebApp() },
            LayoutParams(dp(48), dp(48)))
        toolbar.addView(refreshButton, LayoutParams(dp(48), dp(48)))
        toolbar.addView(iconAction(R.drawable.ic_send_24, "提交应用或插件审核") { openSubmission() },
            LayoutParams(dp(48), dp(48)))
        addView(toolbar, LayoutParams(-1, dp(56)))

        val body = LinearLayout(context).apply { orientation = VERTICAL }
        val searchLayout = TextInputLayout(context).apply {
            isHintEnabled = false
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_NONE
            setStartIconDrawable(R.drawable.ic_search_24)
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            addView(searchInput.apply {
                background = null
                hint = "搜索应用、描述或分类"
                setTextColor(Material3Tokens.OnSurface)
                setHintTextColor(Material3Tokens.OnSurfaceVariant)
                minimumHeight = dp(56)
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine(true)
                contentDescription = "androiddesktop-market-search"
                doAfterTextChanged { editable ->
                    query = editable?.toString()?.trim().orEmpty()
                    renderList()
                }
            })
        }
        filters.addView(searchLayout, LayoutParams(-1, -2).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        })
        bindSearchMotion(searchLayout)

        chipHost.gravity = Gravity.CENTER_VERTICAL
        chipHost.setPadding(dp(16), dp(8), dp(16), 0)
        updateOnlyCheck.apply {
            setText(R.string.market_available_updates)
            isCheckable = true
            setOnCheckedChangeListener { _, checked ->
                updateOnly = checked
                renderList()
            }
        }
        filters.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipHost)
        }, LayoutParams(-1, -2))

        statusView.apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        filters.addView(statusView)
        body.addView(filters, LayoutParams(-1, -2))
        listHost.orientation = VERTICAL
        listHost.setPadding(0, 0, 0, dp(16))
        body.addView(listHost, LayoutParams(-1, -2))
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, 0, 1f))

        (repository.cachedIndex() ?: repository.builtinIndex())?.let { render(it, fromCache = true) }
        doOnAttach { loadIndex(force = true) }
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val mobile = mode == DesktopDisplayMode.Android
        if (phone == mobile) return
        phone = mobile
        val current = expandedIds.lastOrNull { id -> index?.apps?.any { it.id == id && matchesFilter(it) } == true }
        showDetail(if (phone) current else null)
    }

    override fun handleMobileBack(): Boolean {
        if (!phone) return false
        val id = detailId
        if (id != null) {
            expandedIds.remove(id)
            showDetail(null)
        } else if (!searchInput.text.isNullOrEmpty()) {
            searchInput.text?.clear()
        } else return false
        return true
    }

    private fun showDetail(id: String?) {
        val wasDetail = detailId != null
        detailId = id
        if (id != null && !wasDetail) {
            listOffset = scroll.scrollY
            searchInput.clearFocus()
            scroll.scrollTo(0, 0)
        }
        backButton.isVisible = id != null
        filters.isVisible = id == null
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child !== backButton && child !== catalogTitle) child.isVisible = id == null
        }
        catalogTitle.text = index?.apps?.find { it.id == id }?.name ?: context.getString(R.string.market_catalog)
        for (i in 0 until listHost.childCount) {
            val item = listHost.getChildAt(i)
            if (item is MarketCatalogItem) {
                item.isVisible = id == null || item.manifest.id == id
                item.setExpanded(if (phone) item.manifest.id == id else item.manifest.id in expandedIds)
            } else item.isVisible = id == null
        }
        if (id == null && wasDetail) scroll.doOnNextLayout { scroll.scrollTo(0, listOffset) }
    }

    private fun openSubmission() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(repository.submissionUrl()))
        runCatching { context.startActivity(intent) }
            .onFailure { onStatus("无法打开审核提交页：${it.message}") }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) index?.let { render(it, fromCache = true) }
    }

    /**
     * 一键创建本地 Web 应用：可命名并选择后端形态（静态 / 内置 routes / Linux 脚本），
     * 生成 index.html 与对应 backend 脚手架后立即打开。
     */
    private fun createBlankWebApp() {
        val nameInput = TextInputEditText(context).apply {
            setText("我的 Web 应用")
            setSingleLine(true)
        }
        val nameLayout = TextInputLayout(context).apply {
            hint = "应用名称"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val radius = dp(14).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
            addView(nameInput)
        }
        val options = listOf(
            "静态 Web（仅本地页面）" to AppBackendSpec.none(),
            "内置路由后端（backend/routes.json）" to AppBackendSpec(
                type = AppBackendSpec.TYPE_ROUTES,
                entry = AppBackendSpec.DEFAULT_ROUTES_ENTRY,
            ),
            "Linux 脚本后端（backend/start.sh）" to AppBackendSpec(
                type = AppBackendSpec.TYPE_LINUX_SCRIPT,
                entry = AppBackendSpec.DEFAULT_LINUX_ENTRY,
                port = AppBackendSpec.DEFAULT_PORT,
            ),
        )
        val backendGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        options.forEachIndexed { position, option ->
            backendGroup.addView(RadioButton(context).apply {
                id = BACKEND_OPTION_BASE + position
                text = option.first
                isChecked = position == 0
            })
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), 0)
            addView(nameLayout)
            addView(backendGroup)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("新建 Web 应用")
            .setView(body)
            .setNegativeButton("取消", null)
            .setPositiveButton("创建") { _, _ ->
                val backend = options.getOrElse(backendGroup.checkedRadioButtonId - BACKEND_OPTION_BASE) {
                    options.first()
                }.second
                val created = runCatching {
                    repository.createUserWebApp(nameInput.text?.toString().orEmpty(), backend = backend)
                }.getOrElse { error ->
                    statusView.text = "创建失败：${error.message}"
                    null
                }
                if (created != null) {
                    onStatus("已创建 ${created.name} · ${created.entry}")
                    onOpenWebApp?.invoke(created.name, created.entry)
                    renderInstalledSection()
                }
            }
            .show()
    }

    /** 在列表顶部补一段已安装本地应用，方便快速打开自己创建/安装的 web 应用。 */
    private fun renderInstalledSection() {
        installedBlock?.let { listHost.removeView(it) }
        installedBlock = null
        val installed = repository.installedWebApps().filter { it.name.contains(query, ignoreCase = true) }
        if (installed.isEmpty() || updateOnly || selectedCategory != CATEGORY_ALL) return
        val block = LinearLayout(context).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(
                Material3Tokens.SurfaceContainerLow,
                dp(18),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 32),
                1,
            )
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        block.addView(TextView(context).apply {
            text = "已安装的本地 Web 应用"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
        })
        installed.forEach { app ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(TextView(context).apply {
                text = "${app.name} · v${app.version}"
                textSize = 11.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(iconAction(R.drawable.ic_open_24, "打开 ${app.name}") {
                onOpenWebApp?.invoke(app.name, app.entry)
            }, LayoutParams(dp(48), dp(48)))
            // 需求 16：自建 Web 应用的“编辑代码”，直接改应用包内 index.html / backend/*，保存即热重载。
            row.addView(iconAction(R.drawable.ic_edit_24, "编辑 ${app.name} 的代码") {
                openCodeEditor(app)
            }, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            row.addView(iconAction(R.drawable.ic_desktop_24, "把 ${app.name} 添加到桌面") {
                val register = onRequestRegisterDesktopApp
                if (register == null) {
                    onStatus("当前面板未接入桌面注册回调")
                } else {
                    register(app.name, app.entry)
                    onStatus("已请求添加桌面图标：${app.name}")
                }
            }, LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            block.addView(row)
        }
        listHost.addView(block, 0)
        installedBlock = block
    }

    /**
     * 需求 16：自建 Web 应用的代码编辑入口。
     *
     * 只列出应用包内 index.html 与 backend 下的文本文件（白名单见
     * [AppMarketRepository.editableFiles]），选中后用内置多行编辑器直接改写并落盘，
     * 前端始终由软件自带 WebView 承载，无需任何构建步骤；保存后重新打开应用即可看到新代码。
     * 同时提供“新建 backend 文件”，便于为已有应用临时补一个脚本或路由。
     */
    private fun openCodeEditor(app: AppMarketRepository.InstalledApp) {
        val repo = repository
        val root = File(app.entry).parentFile
        if (root == null || !root.isDirectory) {
            statusView.text = "应用目录不存在：${app.entry}"
            return
        }
        val files = repo.editableFiles(root)
        val names = files.map { it.relativeTo(root).invariantSeparatorsPath }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(context).apply {
                text = "${app.name} · ${root.absolutePath}"
                textSize = 11f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(0, 0, 0, dp(8))
            })
        }
        if (names.isEmpty()) {
            body.addView(TextView(context).apply {
                text = "应用包内还没有可编辑的文本文件。"
                textSize = 12f
                setTextColor(Material3Tokens.OnSurfaceVariant)
            })
        }
        names.forEach { name ->
            body.addView(actionButton(name, secondary = true) {
                openFileEditor(root, File(root, name))
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6)
            })
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("编辑代码（免构建）")
            .setView(ScrollView(context).apply { addView(body) })
            .setNeutralButton("新建 backend 文件") { _, _ -> promptNewBundleFile(root) }
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun promptNewBundleFile(root: File) {
        val pathInput = TextInputEditText(context).apply {
            setText("backend/start.sh")
            setSingleLine(true)
        }
        val pathLayout = TextInputLayout(context).apply {
            hint = "相对路径（如 backend/server.py）"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val radius = dp(14).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
            addView(pathInput)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle("新建应用包文件")
            .setView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(pathLayout)
            })
            .setNegativeButton("取消", null)
            .setPositiveButton("创建") { _, _ ->
                val created = runCatching {
                    repository.createBundleFile(root, pathInput.text?.toString().orEmpty())
                }.getOrNull()
                if (created == null) {
                    statusView.text = "新建失败：路径非法"
                } else {
                    if (created.extension.equals("sh", ignoreCase = true)) created.setExecutable(true)
                    onStatus("已新建 ${created.relativeTo(root).invariantSeparatorsPath}")
                    openFileEditor(root, created)
                }
            }
            .show()
    }

    private fun openFileEditor(root: File, file: File) {
        val repo = repository
        val content = runCatching { repo.readTextFile(file) }.getOrElse { error ->
            statusView.text = "读取失败：${error.message}"
            return
        }
        val editor = TextInputEditText(context).apply {
            setText(content)
            gravity = Gravity.TOP or Gravity.START
            minLines = 12
            maxLines = 24
            isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(file.relativeTo(root).invariantSeparatorsPath)
            .setView(ScrollView(context).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(editor)
            })
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val saved = runCatching { repo.saveTextFile(file, editor.text?.toString().orEmpty()) }
                saved.onSuccess { bytes ->
                    onStatus("已保存 ${file.name}（$bytes 字节），重新打开应用即可生效")
                }.onFailure { error ->
                    statusView.text = "保存失败：${error.message}"
                }
            }
            .show()
    }

    private fun loadIndex(force: Boolean = false) {
        if (!force && index != null) return
        refreshButton.isEnabled = false
        fallbackNotice = null
        if (index == null) statusView.text = "正在读取应用仓库…" else onStatus("正在刷新应用仓库…")
        repository.refreshIndex(object : AppMarketRepository.IndexListener {
            override fun onLoaded(index: AppMarketIndex) {
                refreshButton.isEnabled = true
                render(index, fromCache = false)
            }

            override fun onFallback(message: String) {
                fallbackNotice = message
                onStatus(message)
            }

            override fun onError(message: String) {
                refreshButton.isEnabled = true
                statusView.text = message
                onStatus(message)
                val cache = repository.cachedIndex()
                if (cache != null && index == null) render(cache, fromCache = true)
            }
        })
    }

    private fun render(data: AppMarketIndex, fromCache: Boolean) {
        index = data
        val time = repository.cachedUpdatedAtMs().takeIf { it > 0 }
            ?.let { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(it)) }
        statusView.text = buildString {
            append("${data.apps.size} 个应用")
            if (fromCache && time != null) append(" · 缓存于 $time")
            if (data.fromBuiltin) append(" · 内置示例仓库")
            if (data.description.isNotEmpty()) append(" · ${data.description}")
            fallbackNotice?.let { append("\n$it") }
        }
        buildCategoryChips(data)
        renderList()
    }

    private fun buildCategoryChips(data: AppMarketIndex) {
        chipHost.removeAllViews()
        val categories = data.apps.map { it.category.ifEmpty { "未分类" } }.distinct().sorted()
        val all = listOf(CATEGORY_ALL) + categories
        if (selectedCategory != CATEGORY_ALL && selectedCategory !in categories) selectedCategory = CATEGORY_ALL
        chipHost.addView(updateOnlyCheck, LayoutParams(-2, -2))
        all.forEach { category ->
            val chip = BuiltinMaterialActions.filterChip(chipHost).apply {
                text = category
                isCheckable = true
                isChecked = category == selectedCategory
                setOnClickListener {
                    selectedCategory = category
                    for (index in 1 until chipHost.childCount) {
                        val sibling = chipHost.getChildAt(index) as Chip
                        sibling.isChecked = sibling === this
                    }
                    renderList()
                }
            }
            chipHost.addView(chip, LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }
    }

    private fun renderList() {
        val data = index ?: return
        listHost.removeAllViews()
        cardAction.clear()
        cardProgress.clear()
        installedBlock = null
        val visible = data.apps.filter(::matchesFilter)
        if (detailId != null && visible.none { it.id == detailId }) showDetail(null)
        if (data.apps.isEmpty()) {
            renderInstalledSection()
            listHost.addView(hintText(context.getString(R.string.market_empty_catalog)))
            return
        }
        if (visible.isEmpty()) {
            renderInstalledSection()
            if (installedBlock == null) listHost.addView(hintText("没有符合筛选条件的应用。"))
            return
        }
        visible.forEach { listHost.addView(appCard(it)) }
        renderInstalledSection()
        showDetail(detailId)
    }

    private fun matchesFilter(manifest: AppManifest): Boolean {
        val keyword = query.lowercase()
        val category = manifest.category.ifEmpty { "未分类" }
        if (selectedCategory != CATEGORY_ALL && category != selectedCategory) return false
        if (updateOnly && !isUpdateAvailable(manifest)) return false
        if (keyword.isEmpty()) return true
        return manifest.name.lowercase().contains(keyword) ||
            manifest.description.lowercase().contains(keyword) ||
            category.lowercase().contains(keyword) ||
            manifest.tags.any { it.lowercase().contains(keyword) }
    }

    private fun isUpdateAvailable(manifest: AppManifest): Boolean {
        val installedVersion = repository.installedVersion(manifest) ?: return false
        return DataPackUpdater.compareVersion(manifest.version, installedVersion) > 0
    }

    private fun hintText(message: String): TextView = TextView(context).apply {
        text = message
        textSize = 12f
        setTextColor(Material3Tokens.OnSurfaceVariant)
        setPadding(dp(16), dp(16), dp(16), 0)
    }

    private fun appCard(manifest: AppManifest): View {
        val appIcon = requireNotNull(SvgAppIconRenderer.drawableFor(
            if (manifest.isWeb) "io.github.androiddesktop.internal.webapp" else "io.github.androiddesktop.internal.market",
        ))
        val item = MarketCatalogItem(context, manifest, appIcon, manifest.id in expandedIds) { expanded ->
            if (expanded) expandedIds.add(manifest.id) else expandedIds.remove(manifest.id)
            if (phone) showDetail(if (expanded) manifest.id else null)
        }
        val card = item.details
        card.addView(TextView(context).apply {
            text = listOf(manifest.name, manifest.version,
                if (manifest.isApk) "APK 安装包" else "Web 应用", manifest.author)
                .filter { it.isNotBlank() }.joinToString(" · ")
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(Material3Tokens.OnSurface)
        })
        if (manifest.description.isNotEmpty()) {
            card.addView(TextView(context).apply {
                text = manifest.description
                textSize = 11.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(0, dp(8), 0, 0)
            })
        }

        if (manifest.permissions.isNotEmpty()) {
            card.addView(TextView(context).apply {
                text = "权限：" + manifest.permissions.joinToString("、")
                textSize = 10.5f
                setTextColor(Material3Tokens.Primary)
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (manifest.backend.isEnabled) {
            card.addView(TextView(context).apply {
                text = "后端：" + manifest.backend.summary()
                textSize = 10.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(0, dp(2), 0, 0)
            })
        }
        if (manifest.backend.isLinuxScript) {
            // 需求 16：容器状态直接写进卡片，避免用户点了安装却不知道为什么后端没起来。
            val linux = LinuxEnvironment(context)
            val ready = linux.isInstalled() && linux.prootPath() != null
            card.addView(TextView(context).apply {
                text = if (ready) {
                    "容器：proot + Alpine 已就绪，打开应用即在容器内启动后端"
                } else {
                    "容器：未安装 · 打开应用会自动展开随包 rootfs（离线，无需联网）"
                }
                textSize = 10.5f
                setTextColor(if (ready) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
                setPadding(0, dp(2), 0, 0)
            })
        }

        val progress = LinearProgressIndicator(context).apply {
            isIndeterminate = false
            max = 100
            visibility = View.GONE
            trackThickness = dp(4)
            trackCornerRadius = dp(2)
            progressTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
        }
        card.addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        cardProgress[manifest.id] = progress
        busy[manifest.id]?.let { progress.progress = it; progress.visibility = View.VISIBLE }

        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        val installedVersion = repository.installedVersion(manifest)
        val installed = installedVersion != null
        val hasUpdate = installedVersion != null && DataPackUpdater.compareVersion(manifest.version, installedVersion) > 0
        val button = actionButton(installLabel(manifest, installed, hasUpdate)) {
            if (manifest.id in busy) return@actionButton
            val entry = if (installed && !hasUpdate && manifest.isWeb) repository.installedEntry(manifest) else null
            if (entry != null) onOpenWebApp?.invoke(manifest.name, entry) else startInstall(manifest)
        }
        button.isEnabled = manifest.id !in busy
        cardAction[manifest.id] = button
        actions.addView(button)
        if (installed) {
            val packageName = if (manifest.isApk) repository.installedPackageName(manifest) else null
            if (packageName != null && onOpenAndroidApp != null) {
                actions.addView(actionButton("打开", secondary = true) { onOpenAndroidApp.invoke(packageName) },
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
            }
            actions.addView(actionButton("卸载", secondary = true) {
                if (manifest.isApk) {
                    if (packageName == null) return@actionButton
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_DELETE,
                        android.net.Uri.fromParts("package", packageName, null),
                    )
                    runCatching { context.startActivity(intent) }
                        .onSuccess { onStatus("请在系统界面确认卸载 ${manifest.name}") }
                        .onFailure { onStatus("无法打开卸载界面：${it.message}") }
                } else {
                    repository.uninstall(manifest.id)
                    index?.let { render(it, fromCache = true) }
                    onStatus("已卸载 ${manifest.name}")
                }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        }
        card.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(actions)
        })
        return item
    }

    private fun installLabel(manifest: AppManifest, installed: Boolean, hasUpdate: Boolean): String = when {
        !installed -> "安装"
        hasUpdate -> "更新到 v${manifest.version}"
        manifest.isWeb -> "打开"
        else -> "重新安装"
    }

    private fun startInstall(manifest: AppManifest) {
        val button = cardAction[manifest.id] ?: return
        val progress = cardProgress[manifest.id] ?: return
        if (manifest.id in busy) return
        busy[manifest.id] = 0
        button.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        onStatus("开始安装 ${manifest.name}")
        repository.install(manifest, object : AppMarketRepository.InstallListener {
            override fun onProgress(fraction: Float, message: String) {
                val percent = (fraction * 100).toInt().coerceIn(0, 100)
                busy[manifest.id] = percent
                cardProgress[manifest.id]?.progress = percent
                onStatus(message)
            }

            override fun onFinished(result: AppMarketRepository.InstallResult) {
                busy.remove(manifest.id)
                cardAction[manifest.id]?.isEnabled = true
                cardProgress[manifest.id]?.visibility = View.GONE
                onStatus(result.message)
                // 安装尚未完成时在状态行显示交接结果或失败原因。
                if (!result.installed) statusView.text = result.message
                if (result.installed) {
                    index?.let { render(it, fromCache = true) }
                    if (manifest.isWeb && result.launchTarget != null) {
                        // 安装完成即可一键运行。
                        onOpenWebApp?.invoke(manifest.name, result.launchTarget)
                    }
                }
            }
        }, onInstallApk)
    }

    fun dispose() {
        cardProgress.clear()
        cardAction.clear()
    }

    /** 需要文字的动作（安装 / 更新 / 卸载）：胶囊底，圆角取高度一半。 */
    // Droid-ify AppListScreen. One spring controls both the corner radius and scale.
    private fun bindSearchMotion(field: TextInputLayout) {
        val shape = com.google.android.material.shape.MaterialShapeDrawable().apply {
            fillColor = android.content.res.ColorStateList.valueOf(Material3Tokens.SurfaceContainer)
        }
        field.background = shape
        val progress = androidx.dynamicanimation.animation.FloatValueHolder(0f)
        val spring = androidx.dynamicanimation.animation.SpringAnimation(progress, 0f)
        spring.setSpring(androidx.dynamicanimation.animation.SpringForce(0f)
            .setDampingRatio(androidx.dynamicanimation.animation.SpringForce.DAMPING_RATIO_NO_BOUNCY))
        spring.setMinimumVisibleChange(0.001f)
        fun render(value: Float) {
            val radius = (32f - 12f * value) * resources.displayMetrics.density
            shape.setCornerSize(radius)
            field.scaleX = 1f - 0.03f * value
            field.scaleY = field.scaleX
        }
        render(0f)
        spring.addUpdateListener { _, value, _ -> render(value) }
        searchInput.setOnTouchListener { _, event ->
            val target = when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> 1f
                android.view.MotionEvent.ACTION_CANCEL, android.view.MotionEvent.ACTION_UP -> 0f
                else -> return@setOnTouchListener false
            }
            if (!AppMotion.reducedMotion(context)) spring.animateToFinalPosition(target)
            false
        }
    }

    private fun actionButton(text: String, secondary: Boolean = false, onClick: () -> Unit): MaterialButton =
        (if (secondary) BuiltinMaterialActions.tonal(context) else MaterialButton(context)).apply {
            this.text = text
            setOnClickListener { onClick() }
        }

    private fun iconAction(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton =
        BuiltinMaterialActions.icon(context, iconRes, description).apply {
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val CATEGORY_ALL = "全部"
        const val BACKEND_OPTION_BASE = 4900
    }
}
