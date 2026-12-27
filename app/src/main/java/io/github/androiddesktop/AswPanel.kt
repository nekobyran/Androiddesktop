package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.TouchDelegate
import android.view.View
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.HorizontalScrollView
import com.google.android.material.tabs.TabLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class AswPanel(
    context: Context,
    private val runtime: AswRuntime,
    private val onOpen: (AswSession) -> Unit,
    private val onRegister: (AswApp) -> Unit,
    private val onPickInstaller: ((Uri) -> Unit) -> Unit,
) : LinearLayout(context), BuiltinDisplayTarget {
    private val path = TextInputEditText(context)
    private val status = TextView(context)
    private val apps = LinearLayout(context)
    private var selectedInstaller: String? = null
    private lateinit var chooseInstaller: MaterialButton
    private lateinit var installButton: MaterialButton

    private val sections = TabLayout(context)
    private val runtimeBox = LinearLayout(context).apply { orientation = VERTICAL }
    private val installer = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context)
    private val pages = listOf(apps, installer, runtimeBox)

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.Surface)
        val toolbar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        toolbar.addView(TextView(context).apply {
            setText(R.string.asw_library_title)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setTextColor(Material3Tokens.OnSurface)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LayoutParams(0, -2, 1f))
        toolbar.addView(BuiltinMaterialActions.icon(context, R.drawable.ic_refresh_24,
            context.getString(R.string.asw_refresh)).apply { setOnClickListener { refresh() } }, LayoutParams(dp(48), dp(48)))
        addView(toolbar, LayoutParams(-1, dp(56)))
        listOf(R.string.asw_launchers, R.string.asw_install, R.string.asw_runtime).forEach { label ->
            sections.addTab(sections.newTab().setText(label))
        }
        sections.tabMode = TabLayout.MODE_AUTO
        addView(sections, LayoutParams(-1, dp(48)))
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        pages.forEach { page ->
            page.visibility = GONE
            body.addView(page, LayoutParams(-1, -2))
        }
        sections.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                showSection(tab.position)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) { scroll.smoothScrollTo(0, 0) }
        })
        scroll.addView(body)
        addView(scroll, LayoutParams(-1, 0, 1f))
        runtimeBox.setPadding(dp(16), dp(16), dp(16), dp(16))
        runtimeBox.addView(TextView(context).apply {
            setText(R.string.asw_shared_data)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 14f
        })
        val engines = MaterialButtonToggleGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val available = runtime.availableEngines()
        available.forEach { engine ->
            val option = BuiltinMaterialActions.outlined(context).apply {
                id = View.generateViewId()
                text = when (engine) {
                    AswEngine.WINE -> "Wine"
                    AswEngine.HANGOVER -> "Wine (Hangover)"
                    AswEngine.PROTON -> "Proton"
                }
                setOnClickListener { runtime.selectEngine(engine) }
            }
            engines.addView(option)
            if (engine == runtime.selectedEngine()) engines.check(option.id)
        }
        runtimeBox.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(engines)
        }, LayoutParams(-1, -2).apply { topMargin = dp(16) })
        runtimeBox.addView(MaterialButton(context).apply {
            setText(if (available.isEmpty()) R.string.asw_unsupported else R.string.asw_runtime_install)
            isEnabled = available.isNotEmpty()
            setIconResource(R.drawable.ic_download_24)
            setOnClickListener {
                isEnabled = false
                for (i in 0 until engines.childCount) engines.getChildAt(i).isEnabled = false
                status.text = "正在下载并安装运行环境…"
                runtime.installRuntime { result ->
                    isEnabled = true
                    for (i in 0 until engines.childCount) engines.getChildAt(i).isEnabled = true
                    status.text = if (result.success) "运行环境安装并验证完成" else result.output
                }
            }
        }, LayoutParams(-1, -2).apply { topMargin = dp(16) })
        installer.setPadding(dp(16), dp(16), dp(16), dp(16))
        path.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { selectedInstaller = null }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        installer.addView(TextInputLayout(context).apply {
            hint = "EXE / MSI 文件路径或下载地址"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            addView(path.apply { setSingleLine(true) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        chooseInstaller = BuiltinMaterialActions.outlined(context).apply {
            text = "选择安装文件"
            setIconResource(R.drawable.ic_folder_24)
            setOnClickListener { onPickInstaller { uri -> importInstaller(uri) } }
        }
        installer.addView(chooseInstaller, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        installButton = MaterialButton(context).apply {
            text = "安装应用"
            setOnClickListener { install() }
        }
        installer.addView(installButton, LayoutParams(-1, -2))
        body.addView(status.apply {
            setTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 13f
            setPadding(dp(16), dp(12), dp(16), dp(16))
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        })
        apps.orientation = VERTICAL
        showSection(0)
        refresh()
        applyBuiltinMode(GlobalUiScale.mode(context))
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val phone = mode == DesktopDisplayMode.Android
        val position = if (phone) childCount - 1 else 1
        if (indexOfChild(sections) == position) return
        val icons = intArrayOf(R.drawable.ic_apps_24, R.drawable.ic_folder_open_24, R.drawable.ic_settings_24)
        removeView(sections)
        sections.tabMode = if (phone) TabLayout.MODE_FIXED else TabLayout.MODE_AUTO
        sections.tabIconTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(Material3Tokens.Primary, Material3Tokens.OnSurfaceVariant),
        )
        icons.forEachIndexed { i, icon ->
            val tab = requireNotNull(sections.getTabAt(i))
            if (phone) tab.setIcon(icon) else tab.setIcon(null)
        }
        addView(sections, position, LayoutParams(-1, dp(if (phone) 72 else 48)))
    }

    override fun handleMobileBack(): Boolean {
        if (sections.selectedTabPosition == 0) return false
        sections.getTabAt(0)?.select()
        return true
    }

    private fun showSection(index: Int) {
        pages.forEachIndexed { i, page -> page.visibility = if (i == index) VISIBLE else GONE }
        scroll.scrollTo(0, 0)
        if (isLaidOut) MaterialSurfaceControls.fadeIn(pages[index])
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        getChildAt(0).visibility = if (MeasureSpec.getSize(heightMeasureSpec) < dp(200)) GONE else VISIBLE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun importInstaller(uri: Uri) {
        chooseInstaller.isEnabled = false
        installButton.isEnabled = false
        path.isEnabled = false
        status.text = "正在导入安装文件…"
        runtime.stageInstaller(uri) { result ->
            if (!isAttachedToWindow) return@stageInstaller
            chooseInstaller.isEnabled = true
            installButton.isEnabled = true
            path.isEnabled = true
            result.onSuccess { (name, stagedPath) ->
                path.setText(name)
                selectedInstaller = stagedPath
                status.text = "已选择 $name"
            }.onFailure { error ->
                status.text = error.message ?: "导入安装文件失败"
            }
        }
    }

    private fun install() {
        val value = selectedInstaller ?: path.text?.toString()?.trim().orEmpty()
        if (value.isEmpty()) { status.text = "请输入安装文件路径或下载地址"; return }
        if (value.startsWith("https://") || value.startsWith("http://")) {
            status.text = "正在下载安装文件…"
            runtime.download(value) { file, error -> if (file == null) status.text = error else launch(file) }
        } else launch(value)
    }

    private fun launch(file: String) {
        val known = runtime.installedApps().mapTo(HashSet()) { it.path }
        status.text = "正在启动 Windows 应用。首次运行会初始化共享环境。"
        runtime.launch(file) { session, error ->
            if (session == null) status.text = error ?: "启动失败" else {
                status.text = "应用已启动。安装完成后会自动刷新列表并添加桌面图标。"
                session.onExit { code ->
                    refresh()
                    status.text = if (code == 0) "应用已退出，列表已刷新。" else "应用已退出（代码 $code），列表已刷新。"
                    // 只有安装器成功退出才视为安装完成；异常结束不自动加图标，手动按钮仍可用。
                    if (code == 0) Thread({
                        val added = runtime.launcherForNewInstall(known)
                        if (added != null) post {
                            onRegister(added)
                            status.text = "已将 ${added.name} 添加到桌面"
                        }
                    }, "asw-detect").apply { isDaemon = true }.start()
                }
                onOpen(session)
            }
        }
    }

    fun refresh() {
        apps.removeAllViews()
        val found = runtime.installedApps()
        if (found.isEmpty()) {
            apps.addView(TextView(context).apply {
                setText(R.string.asw_empty)
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(dp(16), dp(32), dp(16), dp(16))
            })
            apps.addView(BuiltinMaterialActions.tonal(context).apply {
                setText(R.string.asw_choose)
                setIconResource(R.drawable.ic_add_24)
                setOnClickListener { sections.getTabAt(1)?.select() }
            }, LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        found.forEach { app -> apps.addView(shortcut(app)) }
    }

    private fun shortcut(app: AswApp): View {
        val row = LayoutInflater.from(context).inflate(R.layout.winlator_shortcut_list_item, apps, false)
        row.findViewById<View>(R.id.LLInnerArea).apply {
            background = Material3Tokens.ripple(android.graphics.Color.TRANSPARENT, 8)
            setOnClickListener { launch(app.path) }
        }
        row.findViewById<ImageView>(R.id.ImageView).apply {
            setImageResource(R.drawable.ic_desktop_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        }
        row.findViewById<TextView>(R.id.TVTitle).apply {
            text = app.name
            setTextColor(Material3Tokens.Primary)
        }
        row.findViewById<TextView>(R.id.TVSubtitle).apply {
            text = app.path.substringAfterLast('/').substringAfterLast('\\')
            textSize = 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }
        val menu = row.findViewById<ImageButton>(R.id.BTMenu)
        menu.contentDescription = context.getString(R.string.asw_shortcut_options, app.name)
        menu.imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        // Keep the original visual size and expand only the touch target.
        menu.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val target = Rect()
            menu.getHitRect(target)
            target.inset((menu.width - dp(48)) / 2, (menu.height - dp(48)) / 2)
            row.touchDelegate = TouchDelegate(target, menu)
        }
        menu.setOnClickListener {
            KotlinDesignActionMenu.show(menu, listOf(
                KotlinDesignActionMenu.Item(1, "打开", iconRes = R.drawable.ic_open_24) { launch(app.path) },
                KotlinDesignActionMenu.Item(2, "添加到桌面", iconRes = R.drawable.ic_desktop_24) { onRegister(app) },
            ))
        }
        return row
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
