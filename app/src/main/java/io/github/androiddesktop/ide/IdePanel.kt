package io.github.androiddesktop.ide

import io.github.androiddesktop.AppWindowDialog
import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.Slide
import android.transition.TransitionSet
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import com.google.android.material.chip.Chip
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.transition.platform.MaterialFadeThrough
import com.google.android.material.transition.platform.MaterialSharedAxis
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import io.github.androiddesktop.HegimiIdeTools
import io.github.androiddesktop.ShellCommandBus
import io.github.androiddesktop.ShellCommandResult
import io.github.androiddesktop.TerminalPanel
import io.github.androiddesktop.applyBuiltinDisplayMode
import io.github.androiddesktop.consumeBuiltinBack
import java.io.File

/**
 * Androiddesktop 的受管 IDE 窗口。状态和命令沿用 [IdeWorkspace]。
 * 顶栏与标签尺寸参考 CodeAssist 的 EditorChrome.kt，界面使用 Android Views 独立实现。
 * https://github.com/tyron12233/CodeAssist/blob/dc8cb122aed92fa6d57e9f2987fe35f05d468c0b/app/ide-ui-components/src/commonMain/kotlin/dev/ide/ui/components/EditorChrome.kt
 */
class IdePanel(
    context: Context,
    private val bus: ShellCommandBus,
    private val onOpenWebApp: (String, String) -> Unit,
    private val onOpenPermissionSettings: (String) -> Unit = {},
    private val onOpenAgent: (String, String) -> Unit = { _, _ -> },
    private val onInstallApk: ((File) -> Boolean)? = null,
) : FrameLayout(context), BuiltinDisplayTarget {

    private var mobile = GlobalUiScale.mode(context) == DesktopDisplayMode.Android
    private val desktopTheme by lazy(LazyThreadSafetyMode.NONE) { IdeDesktopTheme(context) }
    private val palette: IdeDesktopTheme? get() = if (mobile) null else desktopTheme
    private var exitSheet: View? = null
    private var picker: IdeQuickOpen? = null
    private val workspace = IdeWorkspace(context, bus, onOpenWebApp)
    private val mainColumn = LinearLayout(context)
    private val topBar = ideRow()
    private val titleDivider = divider()
    private val workspaceRow = ideRow()
    private val activityBar = IdeActivityBar(
        context, ::toggleDrawer, ::searchFiles,
        panel = { index ->
            if (overlay) closeDrawer()
            if (bottomExpanded && bottomTab == index) setBottomExpanded(false) else openBottom(index)
        },
        agent = ::openAgent,
        sdk = ::sdkMenu,
    )
    private val quickOpen = ideAction("搜索文件   Ctrl+P", R.drawable.ic_search_24, click = ::searchFiles)
    private val titleSpace = View(context)
    private val projectTitle = ideLabel("Android IDE", 16f, true)
    private val projectSubtitle = ideLabel("", 12f)
    private val statusBar = ideRow()
    private val status = ideLabel("", 12f)
    private val statusMeta = ideLabel("", 12f)
    private val back = ideIcon(R.drawable.ic_browser_back_24, "返回项目") {
        if (mobile) handleMobileBack() else returnToProjects()
    }
    private val treeButton = ideIcon(R.drawable.ic_menu_24, "工程面板") { toggleDrawer() }
    private val run = ideIcon(R.drawable.ic_play_arrow_24, "构建并运行") { smartBuild() }
    private val tools = ideIcon(R.drawable.ic_build_24, "构建与输出") { openBottom(0) }
    private val agent = ideIcon(R.drawable.ic_auto_awesome_24, "在 hegimi 中打开") { openAgent() }
    private val search = ideIcon(R.drawable.ic_search_24, "查找文件") { searchFiles() }

    private val editorShell = LinearLayout(context)
    private val editorPane = LinearLayout(context)
    private val codeRow = ideRow()
    private val tabRow = ideRow()
    private val tabStrip = ideRow()
    private val tabScroll = HorizontalScrollView(context)
    private val saveButton = ideIcon(R.drawable.ic_save_24, "保存") { save() }
    private val breadcrumb = ideLabel("", 12f)
    private val gutter = TextView(context)
    private val editor = object : EditText(context) {
        override fun onSelectionChanged(selStart: Int, selEnd: Int) {
            super.onSelectionChanged(selStart, selEnd)
            if (isEnabled && !changing && layout != null) updateCaret()
        }
    }
    private var gutterLines = 0
    private val positions = mutableMapOf<File, Int>()

    private val bottomPanel = LinearLayout(context)
    private val bottomHeader = ideRow()
    private val bottomContent = FrameLayout(context)
    private val buildPane = ScrollView(context)
    private val buildHost = LinearLayout(context)
    private val outputScroll = ScrollView(context)
    private val outputColumn = LinearLayout(context)
    private val outputTools = ideRow()
    private val outputText = TextView(context)
    private val terminalPane = FrameLayout(context)
    private var terminalStyle = io.github.androiddesktop.TerminalAppearance()
    private var windowBlur = false
    private var bottomColor = Material3Tokens.SurfaceContainerLow

    internal fun setWindowBackdrop(enabled: Boolean, appearance: io.github.androiddesktop.TerminalAppearance) {
        windowBlur = enabled
        terminalStyle = appearance
        bottomPanel.setBackgroundColor(if (enabled) Color.TRANSPARENT else bottomColor)
        (terminalPane.getChildAt(0) as? TerminalPanel)?.updateAppearance(appearance)
    }
    private val progress = LinearProgressIndicator(context)
    private val bottomTabs = TabLayout(context)
    private val pages = listOf(buildPane, outputScroll, terminalPane)
    private val destinations = listOf(
        "构建" to R.drawable.ic_build_24,
        "输出" to R.drawable.ic_desktop_file_description_24,
        "终端" to R.drawable.ic_terminal_24,
    )
    private val phoneNav = idePhoneNavigation(destinations, ::selectPhonePage)
    private val expandButton = ideIcon(R.drawable.ic_expand_more_24, "展开或收起构建面板") {
        setBottomExpanded(!bottomExpanded)
    }
    private val maximize = ideIcon(R.drawable.ic_fullscreen_24, "最大化面板") {
        maximized = !maximized
        resizePanel()
    }
    private var bottomTab = 0
    private var bottomExpanded = false
    private var maximized = false
    private var tabLabels = false

    private val scrim = View(context)
    private val drawer = LinearLayout(context)
    private val drawerTitle = ideLabel("工程", 15f, true)
    private val drawerMeta = ideLabel("", 12f)
    private val openEditors = IdeOpenEditors(context, { openFile(it) }, ::closeFile)
    private val drawerActions = ideRow()
    private val drawerTools = HorizontalScrollView(context)
    private val treeEmpty = ideLabel("", 14f)
    private val drawerTree = IdeFileTree(context) { file ->
        when {
            projectRoot == null -> openProject(file)
            file.isDirectory -> {
                if (!expandedDirs.add(file.absolutePath)) expandedDirs.remove(file.absolutePath)
                refreshTree()
            }
            else -> openFile(file)
        }
    }
    private var docked = false
    private var pinned = true
    private var overlay = false
    private val body = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            fitWorkspace(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private val openFiles = LinkedHashMap<String, File>()
    private val expandedDirs = mutableSetOf<String>()

    private var projectRoot: File? = null
    private var directory: File = workspace.root
    private var current: File? = null
    private var activePath: String? = null
    private var dirty = false
    private var changing = false
    private var disposed = false
    private var agentOpen: HegimiIdeTools.OpenRequest? = null
    private var tabSignature = ""
    private val functionPattern = Regex("""\b(?:fun|function|def|void)\s+([\w$]+)""")

    private val keywordPattern = Regex("\\b(class|interface|object|fun|val|var|return|if|else|for|while|import|package|public|private|static|void|new|const|let|function|async|await|def|from|in|true|false|null|final|extends|widget|build)\\b")
    private val literalPattern = Regex("(//[^\\n]*|#[^\\n]*|/\\*[\\s\\S]*?\\*/|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')")

    private val templates = listOf(
        IdeTemplate("kotlin", "Kotlin", "JVM · Main.kt", "可直接编译运行的控制台工程", R.drawable.ic_code_24, "KotlinApp"),
        IdeTemplate("android", "Android", "Kotlin / Java · Gradle", "AGP 8.13 · compileSdk 36 · MainActivity", R.drawable.ic_smartphone_24, "AndroidApp"),
        IdeTemplate("flutter", "Flutter", "Dart · lib/main.dart", "Flutter Web 与 Android APK 工程", R.drawable.ic_dashboard_24, "FlutterApp"),
        IdeTemplate("java", "Java", "JVM · Main.java", "javac 编译并运行的控制台工程", R.drawable.ic_terminal_24, "JavaApp"),
        IdeTemplate("web", "Web", "HTML · CSS · JavaScript", "index.html 可在内置浏览器运行", R.drawable.ic_language_24, "WebApp"),
        IdeTemplate("empty", "空工程", "空白工作区", "自行创建目录与文件", R.drawable.ic_folder_24, "Project"),
    )

    private val welcomeShell = IdeProjects(
        context, templates, ::projectKind, ::openProject, ::promptProjectName, ::refreshRecent,
        ::openProjectDialog, ::showTemplateChooser,
        onTerminal = {
            showEditor()
            openBottom(2)
        },
        onAgent = ::openAgent,
        onSdk = ::sdkMenu,
    )
    private var chooser: IdeTemplateChooser? = null

    init {
        setBackgroundColor(Material3Tokens.Surface)
        mainColumn.orientation = LinearLayout.VERTICAL
        addView(mainColumn, LayoutParams(-1, -1))
        buildTopBar()
        mainColumn.addView(topBar, LinearLayout.LayoutParams(-1, -2))
        mainColumn.addView(titleDivider, LinearLayout.LayoutParams(-1, dp(1)))
        workspaceRow.addView(activityBar, LinearLayout.LayoutParams(dp(48), -1))
        workspaceRow.addView(body, LinearLayout.LayoutParams(0, -1, 1f))
        mainColumn.addView(workspaceRow, LinearLayout.LayoutParams(-1, 0, 1f))
        buildStatusBar()
        mainColumn.addView(statusBar, LinearLayout.LayoutParams(-1, -2))
        mainColumn.addView(phoneNav, LinearLayout.LayoutParams(-1, -2))

        editorShell.orientation = LinearLayout.VERTICAL
        buildEditorPane()
        editorShell.addView(editorPane, LinearLayout.LayoutParams(-1, 0, 1f))
        buildBottomPanel()
        editorShell.addView(bottomPanel, LinearLayout.LayoutParams(-1, -2))
        body.addView(editorShell, LayoutParams(-1, -1))
        scrim.setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 62))
        scrim.setOnClickListener { closeDrawer() }
        body.addView(scrim, LayoutParams(-1, -1))
        buildDrawer()
        body.addView(drawer, LayoutParams(-2, -1, Gravity.START))
        addView(welcomeShell, LayoutParams(-1, -1))
        bindPresentation()
        refreshRecent()
        refreshTree()
        renderBuildTargets()
        showWelcome()
        status.text = "工作区 /asw/ide-workspace"
    }

    /** The host removes the panel from its parent, which closes TerminalPanel's PTY. */
    fun dispose() {
        agentOpen?.finish(false, "IDE 窗口已关闭")
        agentOpen = null
        if (dirty) save()
        disposed = true
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        terminalPane.applyBuiltinDisplayMode(mode)
        val phone = mode == DesktopDisplayMode.Android
        if (mobile == phone) return
        if (phone) dismissQuickOpen()
        mobile = phone
        bindPresentation()
        renderBuildTargets()
        body.requestLayout()
        requestLayout()
    }

    private fun bindPresentation() {
        welcomeShell.setMobile(mobile)
        drawerTree.bindTheme(palette)
        phoneNav.visibility = if (mobile) VISIBLE else GONE
        treeButton.visibility = if (mobile) GONE else VISIBLE
        bottomHeader.visibility = if (mobile) GONE else VISIBLE
        topBar.minimumHeight = dp(if (mobile) 56 else 52)
        if (mobile) {
            docked = false
            editorPane.bringChildToFront(tabRow)
            drawer.bringChildToFront(drawerTools)
            outputColumn.removeView(outputTools)
            bottomPanel.addView(outputTools, LinearLayout.LayoutParams(-1, -2))
        } else if (outputTools.parent == bottomPanel) {
            editorPane.bringChildToFront(breadcrumb)
            editorPane.bringChildToFront(codeRow)
            drawer.removeView(drawerTools)
            drawer.addView(drawerTools, drawer.indexOfChild(drawerMeta) + 1)
            bottomPanel.removeView(outputTools)
            outputColumn.addView(outputTools, 0, LinearLayout.LayoutParams(-1, -2))
        }
        drawerTools.isFillViewport = mobile
        for (i in 0 until drawerActions.childCount) {
            val button = drawerActions.getChildAt(i)
            button.layoutParams = LinearLayout.LayoutParams(dp(if (mobile) 48 else 38), dp(if (mobile) 56 else 34),
                if (mobile) 1f else 0f)
        }
        drawerTitle.text = if (mobile) projectRoot?.name ?: "工程" else "资源管理器"
        drawerActions.setPaddingRelative(if (mobile) 0 else dp(10), 0, 0, 0)
        applyWorkspaceTheme()
        updatePhonePage()
    }

    private fun applyWorkspaceTheme() {
        val theme = palette
        if (theme != null) activityBar.bind(theme)
        val surface = theme?.get("editor.background") ?: Material3Tokens.SurfaceContainerLowest
        val foreground = theme?.get("editor.foreground") ?: Material3Tokens.OnSurface
        val panelColor = theme?.get("panel.background") ?: Material3Tokens.SurfaceContainerLow
        topBar.setBackgroundColor(theme?.get("titleBar.activeBackground") ?: Material3Tokens.SurfaceContainer)
        projectTitle.setTextColor(theme?.get("titleBar.activeForeground") ?: Material3Tokens.OnSurface)
        titleDivider.setBackgroundColor(theme?.get("titleBar.border") ?: Material3Tokens.OutlineVariant)
        drawer.setBackgroundColor(theme?.get("sideBar.background") ?: Material3Tokens.SurfaceContainerLow)
        drawerTitle.setTextColor(theme?.get("sideBarTitle.foreground") ?: Material3Tokens.OnSurface)
        editorPane.setBackgroundColor(surface)
        editor.setBackgroundColor(surface)
        editor.setTextColor(foreground)
        gutter.setBackgroundColor(theme?.get("editor.background") ?: Material3Tokens.SurfaceContainerLow)
        gutter.setTextColor(theme?.get("editorLineNumber.foreground") ?: Material3Tokens.OnSurfaceVariant)
        tabRow.setBackgroundColor(theme?.get("editorGroupHeader.tabsBackground") ?: Material3Tokens.SurfaceContainerLow)
        val tabInset = if (mobile) dp(8) else 0
        tabStrip.setPaddingRelative(tabInset, 0, tabInset, 0)
        val saveSize = dp(if (mobile) 48 else 35)
        saveButton.layoutParams = LinearLayout.LayoutParams(saveSize, saveSize)
        saveButton.iconSize = dp(if (mobile) 24 else 18)
        breadcrumb.setBackgroundColor(theme?.get("editor.background") ?: Material3Tokens.Surface)
        breadcrumb.minimumHeight = dp(22)
        breadcrumb.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        breadcrumb.setPaddingRelative(dp(14), 0, dp(8), 0)
        bottomColor = panelColor
        bottomPanel.setBackgroundColor(if (windowBlur) Color.TRANSPARENT else bottomColor)
        bottomHeader.setBackgroundColor(theme?.get("panel.background") ?: Material3Tokens.SurfaceContainer)
        bottomTabs.setSelectedTabIndicatorColor(theme?.get("panelTitle.activeBorder") ?: Material3Tokens.Primary)
        bottomTabs.setTabTextColors(
            theme?.get("panelTitle.inactiveForeground") ?: Material3Tokens.OnSurfaceVariant,
            theme?.get("panelTitle.activeForeground") ?: Material3Tokens.Primary,
        )
        outputText.setTextColor(foreground)
        statusBar.setBackgroundColor(theme?.get("statusBar.background") ?: Material3Tokens.SurfaceContainer)
        status.setTextColor(theme?.get("statusBar.foreground") ?: Material3Tokens.OnSurfaceVariant)
        statusMeta.setTextColor(theme?.get("statusBar.foreground") ?: Material3Tokens.Primary)
        statusBar.minimumHeight = dp(if (mobile) 30 else 22)
        val inset = if (mobile) dp(4) else 0
        statusBar.setPadding(dp(12), inset, dp(12), inset)
        if (editor.isEnabled) highlight(editor.text)
        updateTitle()
        updateCaret()
    }

    private fun selectPhonePage(page: Int) {
        if (page == 0) {
            if (!overlay) toggleDrawer()
            return
        }
        if (overlay) closeDrawer()
        if (page == 1) setBottomExpanded(false) else openBottom(page - 2)
    }

    private fun updatePhonePage() {
        outputTools.visibility = if (!mobile || bottomTab == 1) VISIBLE else GONE
        if (!mobile) return
        val page = when {
            overlay -> 0
            bottomExpanded -> bottomTab + 2
            else -> 1
        }
        val item = phoneNav.menu.getItem(page)
        if (!item.isChecked) item.isChecked = true
    }

    override fun handleMobileBack(): Boolean {
        if (!mobile) return false
        when {
            exitSheet != null -> dismissExitSheet()
            chooser != null -> closeChooser()
            welcomeShell.visibility == VISIBLE -> return welcomeShell.clearSearch()
            overlay -> closeDrawer()
            bottomExpanded && bottomTab == 2 && terminalPane.consumeBuiltinBack() -> return true
            bottomExpanded && projectRoot != null -> setBottomExpanded(false)
            else -> returnToProjects()
        }
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val rail = !mobile && w >= dp(420)
        activityBar.visibility = if (rail) VISIBLE else GONE
        treeButton.visibility = if (!mobile && !rail) VISIBLE else GONE
        quickOpen.visibility = if (rail && w >= dp(620) * scale) VISIBLE else GONE
        titleSpace.visibility = quickOpen.visibility
        quickOpen.layoutParams.width = minOf(w * 2 / 5, dp(480))
        back.visibility = if (mobile || w >= dp(272)) VISIBLE else GONE
        run.visibility = if (w >= dp(218)) VISIBLE else GONE
        tools.visibility = if (!mobile && !rail && w >= dp(360) * scale) VISIBLE else GONE
        agent.visibility = if (!mobile && !rail && w >= dp(390) * scale) VISIBLE else GONE
        search.visibility = if (!mobile && !rail && w >= dp(335) * scale) VISIBLE else GONE
        if (mobile) {
            val labels = w >= dp(280) * scale && h >= dp(360)
            phoneNav.labelVisibilityMode = if (labels) NavigationBarView.LABEL_VISIBILITY_LABELED
                else NavigationBarView.LABEL_VISIBILITY_UNLABELED
        }
        projectSubtitle.visibility = if (w >= dp(360) * scale && h >= dp(300) * scale) VISIBLE else GONE
        statusBar.visibility = if (h >= dp(if (mobile) 400 else 240) * scale && !(mobile && overlay)) VISIBLE else GONE
        statusMeta.visibility = if (w >= dp(270) * scale) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fitWorkspace(w: Int, h: Int) {
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val wide = !mobile && w >= dp(672) && w >= dp(368) + dp(240) * scale
        if (wide != docked) {
            docked = wide
            if (wide && overlay) pinned = true
            overlay = false
        }
        val treeVisible = if (docked) pinned else overlay
        if (!mobile) activityBar.select(treeVisible, if (bottomExpanded) bottomTab else null)
        val treeWidth = if (docked) {
            (w / 3).coerceIn(dp(240), (dp(296) * scale).toInt())
        } else minOf(w, (dp(320) * scale).toInt())
        drawer.visibility = if (treeVisible) VISIBLE else GONE
        drawer.layoutParams.width = if (mobile) w else treeWidth
        drawerMeta.visibility = if (h >= dp(250) * scale) VISIBLE else GONE
        openEditors.visibility = if (!mobile && openFiles.isNotEmpty() && h >= dp(320) * scale) VISIBLE else GONE
        scrim.visibility = if (!mobile && overlay) VISIBLE else GONE
        editorShell.visibility = if (mobile && overlay) GONE else VISIBLE
        editorShell.importantForAccessibility = if (overlay) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        val inset = if (docked && pinned) treeWidth else 0
        val contentWidth = w - inset
        (editorShell.layoutParams as LayoutParams).apply {
            leftMargin = if (layoutDirection == LAYOUT_DIRECTION_RTL) 0 else inset
            rightMargin = inset - leftMargin
        }
        val short = h < dp(340) * scale
        val full = bottomExpanded && (mobile || short || maximized)
        editorPane.visibility = if (full) GONE else VISIBLE
        breadcrumb.visibility = if (!mobile && h >= dp(222) * scale && current != null) VISIBLE else GONE
        tabRow.visibility = if (openFiles.isEmpty() || h < dp(128)) GONE else VISIBLE
        bottomPanel.visibility = if (!bottomExpanded && (mobile || h < dp(108))) GONE else VISIBLE
        maximize.visibility = if (bottomExpanded && !short && contentWidth >= dp(330)) VISIBLE else GONE
        maximize.rotation = if (maximized) 180f else 0f
        bottomPanel.layoutParams.height = when {
            !bottomExpanded -> LayoutParams.WRAP_CONTENT
            full -> LayoutParams.MATCH_PARENT
            bottomTab == 2 -> minOf(h - dp(140), maxOf(dp(240), h / 2))
            else -> (h * 45 / 100).coerceIn(dp(172), dp(328))
        }
        val showLabels = contentWidth >= dp(438) * scale
        if (tabLabels != showLabels) {
            tabLabels = showLabels
            destinations.forEachIndexed { index, item ->
                bottomTabs.getTabAt(index)?.text = if (tabLabels) item.first else null
            }
        }
    }

    private fun buildTopBar() {
        topBar.setBackgroundColor(Material3Tokens.SurfaceContainer)
        topBar.setPaddingRelative(dp(4), 0, dp(12), 0)
        topBar.minimumHeight = dp(52)
        fun add(button: View) = topBar.addView(button, LinearLayout.LayoutParams(dp(48), dp(48)))
        add(back)
        add(treeButton)
        val title = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(6), dp(4), dp(6), dp(4))
            addView(projectTitle)
            addView(projectSubtitle)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(12))
            isFocusable = true
            contentDescription = "工程操作"
            setOnClickListener { projectMenu() }
        }
        topBar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(quickOpen, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
        topBar.addView(titleSpace, LinearLayout.LayoutParams(0, 1, 1f))
        add(search)
        add(agent)
        add(tools)
        run.backgroundTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        run.iconTint = ColorStateList.valueOf(Material3Tokens.OnPrimary)
        run.cornerRadius = dp(24)
        add(run)
        add(ideIcon(R.drawable.ic_browser_more_24, "更多操作") { actionMenu() })
    }

    private fun buildStatusBar() {
        statusBar.setBackgroundColor(Material3Tokens.SurfaceContainer)
        statusBar.setPadding(dp(12), dp(4), dp(12), dp(4))
        statusBar.minimumHeight = dp(30)
        status.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        statusMeta.setTextColor(Material3Tokens.Primary)
        statusBar.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        statusBar.addView(statusMeta, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        statusBar.setOnClickListener { showOutput("IDE", status.text.toString()) }
    }

    private fun refreshRecent() {
        welcomeShell.bindProjects(workspace.root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedByDescending { it.lastModified() })
    }

    private fun showTemplateChooser() {
        val page = IdeTemplateChooser(context, templates, { template ->
            closeChooser()
            promptProjectName(template)
        }, ::closeChooser)
        ideTransition(MaterialSharedAxis(MaterialSharedAxis.X, true))
        chooser = page
        mainColumn.visibility = GONE
        welcomeShell.visibility = GONE
        addView(page, LayoutParams(-1, -1))
    }

    private fun closeChooser() {
        val page = chooser ?: return
        ideTransition(MaterialSharedAxis(MaterialSharedAxis.X, false))
        removeView(page)
        chooser = null
        if (projectRoot == null && !bottomExpanded) showWelcome() else showEditor()
    }

    private fun promptProjectName(template: IdeTemplate) {
        val host = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(label: String, value: String): TextInputEditText {
            val input = TextInputEditText(context).apply {
                setText(value)
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT
                setSelectAllOnFocus(true)
            }
            host.addView(TextInputLayout(context).apply {
                hint = label
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                addView(input, LinearLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            return input
        }
        val input = field("项目名称", uniqueName(template.defaultName))
        val packageInput = if (template.id == "android" || template.id == "kotlin")
            field("包名", "com.example.ideapp") else null
        val dialog = AppWindowDialog(context).setTitle("配置 ${template.label} 项目")
            .setMessage(template.detail).setView(ScrollView(context).apply { addView(host) })
            .setPositiveButton("创建", null).setNegativeButton("取消", null)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                val packageName = packageInput?.text?.toString()?.trim() ?: "com.example.ideapp"
                try {
                    val dir = workspace.createProject(name, template.id, packageName)
                    dialog.dismiss()
                    openProject(dir)
                    status.text = "已创建 ${template.label} 工程 ${dir.name}"
                } catch (e: Exception) {
                    val field = if (packageInput != null && e.message?.contains("包名") == true) packageInput else input
                    field.error = e.message ?: "创建失败"
                }
            }
        }
        dialog.show()
    }

    private fun uniqueName(base: String): String {
        if (!File(workspace.root, base).exists()) return base
        var index = 2
        while (File(workspace.root, base + index).exists()) index++
        return base + index
    }

    private fun openProjectDialog() {
        val projects = workspace.root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase() }
        if (projects.isEmpty()) {
            status.text = "还没有工程，请先新建"
            showTemplateChooser()
            return
        }
        val labels = projects.map { "${it.name} · ${kindLabel(projectKind(it))}" }.toTypedArray()
        AppWindowDialog(context)
            .setTitle("打开工程")
            .setItems(labels) { _, index -> openProject(projects[index]) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmSwitch(
        cancelled: (String) -> Unit = {},
        valid: () -> Boolean = { true },
        proceed: () -> Unit,
    ) {
        if (!dirty || current == null) {
            proceed()
            return
        }
        val edited = current
        fun choose(saveFirst: Boolean) {
            try {
                when {
                    disposed || current != edited || !valid() -> cancelled("工程或当前文件已改变")
                    saveFirst && !save() -> cancelled(status.text.toString())
                    else -> proceed()
                }
            } catch (e: Exception) {
                val reason = e.message ?: "无法切换文件"
                status.text = reason
                cancelled(reason)
            }
        }
        AppWindowDialog(context).setMessage("保存当前文件的修改？")
            .setPositiveButton("保存") { _, _ -> choose(true) }
            .setNegativeButton("放弃修改") { _, _ -> choose(false) }
            .setNeutralButton("取消") { _, _ -> cancelled("用户已取消打开") }
            .setOnCancelListener { cancelled("用户已取消打开") }
            .show()
    }

    private fun openProject(dir: File) {
        confirmSwitch { proceedOpenProject(dir) }
    }

    /** Called on the main thread after the host has brought this window to the foreground. */
    internal fun openFromAgent(request: HegimiIdeTools.OpenRequest) {
        if (disposed || agentOpen?.result?.isDone == false) {
            request.finish(false, if (disposed) "IDE 窗口已关闭" else "请先处理现有的打开请求")
            return
        }
        agentOpen = request
        val dir = request.project
        val file = request.file
        fun finish(success: Boolean, text: String) {
            if (agentOpen === request) agentOpen = null
            request.finish(success, text)
        }
        fun valid() = !disposed && agentOpen === request && request.active() && dir.parentFile == workspace.root &&
            (file == null || file.startsWith(dir) && file.isFile && file.canonicalFile == file)
        fun openTarget() {
            try {
                check(valid()) { "IDE 工程或文件授权已失效" }
                closeChooser()
                if (projectRoot != dir) {
                    check(proceedOpenProject(dir, file)) { status.text.toString() }
                } else if (file != null && file != current) proceedOpen(file, true)
                else {
                    showEditor()
                    revealEditor()
                }
                check(projectRoot == dir && (file == null || current == file)) { status.text.toString() }
                finish(true, "已打开 ${file?.name ?: dir.name}")
            } catch (e: Exception) {
                finish(false, e.message ?: "打开 IDE 工程失败")
            }
        }
        if (projectRoot == dir && (file == null || current == file)) openTarget()
        else confirmSwitch({ finish(false, it) }, ::valid, ::openTarget)
    }

    private fun proceedOpenProject(dir: File, requestedFile: File? = null): Boolean {
        var opened = false
        attempt {
            require(dir.isDirectory) { "工程目录不存在" }
            projectRoot = dir
            directory = dir
            overlay = false
            pinned = true
            positions.clear()
            setBottomExpanded(false)
            current = null
            openFiles.clear()
            activePath = null
            dirty = false
            changing = true
            editor.setText("")
            changing = false
            editor.isEnabled = false
            updateGutter()
            updateCaret()
            expandedDirs.clear()
            expandedDirs.add(dir.absolutePath)
            updateHeader()
            updateTitle()
            renderBuildTargets()
            refreshTree()
            refreshRecent()
            showEditor()
            status.text = "已打开工程 ${dir.name} · ${kindLabel(projectKind(dir))}"
            (requestedFile ?: primaryFile(dir))?.let { file ->
                if (file.canonicalFile.startsWith(dir)) openFile(file, announce = false)
            }
            opened = true
        }
        return opened
    }

    private fun primaryFile(dir: File): File? {
        val candidates = listOf(
            "Main.kt",
            "lib/main.dart",
            "Main.java",
            "index.html",
            "app/src/main/java/com/example/ideapp/MainActivity.kt",
            "app/src/main/java/com/example/ideapp/MainActivity.java",
            "build.gradle.kts",
            "pubspec.yaml",
        )
        candidates.map { File(dir, it) }.firstOrNull { it.isFile }?.let { return it }
        return File(dir, "app/src/main/java").walkTopDown().firstOrNull {
            it.isFile && (it.name == "MainActivity.kt" || it.name == "MainActivity.java")
        } ?: dir.listFiles().orEmpty().firstOrNull { it.isFile }
    }

    private fun buildEditorPane() {
        editorPane.orientation = LinearLayout.VERTICAL
        editorPane.setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        tabRow.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        tabStrip.setPaddingRelative(dp(8), 0, dp(8), 0)
        tabScroll.isHorizontalScrollBarEnabled = false
        tabScroll.addView(tabStrip, LayoutParams(-2, -2))
        tabRow.addView(tabScroll, LinearLayout.LayoutParams(0, -2, 1f))
        tabRow.addView(saveButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        editorPane.addView(tabRow, LinearLayout.LayoutParams(-1, -2))
        breadcrumb.apply {
            ellipsize = TextUtils.TruncateAt.START
            setPaddingRelative(dp(16), dp(6), dp(12), dp(6))
            setBackgroundColor(Material3Tokens.Surface)
            setOnClickListener { toggleDrawer() }
        }
        editorPane.addView(breadcrumb, LinearLayout.LayoutParams(-1, -2))
        gutter.apply {
            gravity = Gravity.TOP or Gravity.END
            typeface = Typeface.MONOSPACE
            textSize = 14f
            includeFontPadding = false
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(8), dp(12), dp(10), dp(12))
            minimumWidth = dp(42)
            layoutDirection = LAYOUT_DIRECTION_LTR
            setBackgroundColor(Material3Tokens.SurfaceContainerLow)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        editor.apply {
            isEnabled = false
            gravity = Gravity.TOP or Gravity.START
            hint = "从工程面板选择文件，或新建文件"
            contentDescription = "代码编辑器"
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setHorizontallyScrolling(true)
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = true
            includeFontPadding = false
            layoutDirection = LAYOUT_DIRECTION_LTR
            textDirection = TEXT_DIRECTION_LTR
            setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
            setPadding(dp(12), dp(12), dp(16), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (changing || s == null) return
                    if (!dirty) {
                        dirty = true
                        updateTitle()
                    }
                    highlight(s)
                    updateGutter()
                    updateCaret()
                }
            })
            setOnScrollChangeListener { _, _, scrollY, _, _ -> gutter.scrollTo(0, scrollY) }
        }
        codeRow.layoutDirection = LAYOUT_DIRECTION_LTR
        codeRow.addView(gutter, LinearLayout.LayoutParams(-2, -1))
        codeRow.addView(editor, LinearLayout.LayoutParams(0, -1, 1f))
        editorPane.addView(codeRow, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun openFile(file: File, announce: Boolean = true) {
        attempt {
            val target = workspace.resolve(file.relativeTo(workspace.root).path)
            if (target == current) {
                revealEditor()
                return@attempt
            }
            confirmSwitch { proceedOpen(target, announce) }
        }
    }

    private fun revealEditor() {
        if (overlay) closeDrawer()
        if (bottomExpanded && editorPane.visibility == GONE) setBottomExpanded(false)
    }

    private fun proceedOpen(file: File, announce: Boolean) {
        current?.let { positions[it] = editor.selectionStart.coerceAtLeast(0) }
        select(file)
        if (current != file) return
        openFiles[file.absolutePath] = file
        activePath = file.absolutePath
        file.parentFile?.let { directory = it }
        updateTitle()
        expandTo(file)
        updateHeader()
        refreshTree()
        revealEditor()
        if (announce && editor.isEnabled) status.text = "已打开 ${file.name}"
    }

    private fun select(file: File) {
        if (file.extension.equals("apk", true)) {
            changing = true
            editor.setText("")
            editor.isEnabled = false
            changing = false
            current = file
            dirty = false
            editor.hint = "已选择 APK，可在构建面板安装"
            updateGutter()
            updateCaret()
            showEditor()
            status.text = "已选择 APK，可在“构建”面板安装"
        } else {
            load(file)
        }
    }

    private fun load(file: File) = attempt {
        require(file.length() <= 2 * 1024 * 1024) { "文件超过 2 MB，请使用终端处理" }
        val text = file.readText()
        changing = true
        current = file
        editor.isEnabled = true
        editor.setText(text)
        changing = false
        dirty = false
        highlight(editor.text)
        updateGutter()
        editor.setSelection((positions[file] ?: 0).coerceAtMost(text.length))
        updateCaret()
        showEditor()
    }

    private fun save(): Boolean {
        val file = current?.takeIf { editor.isEnabled } ?: return false.also { status.text = "请先选择可编辑文件" }
        return try {
            file.writeText(editor.text.toString())
            dirty = false
            updateTitle()
            status.text = "已保存 ${file.name}"
            true
        } catch (e: Exception) {
            status.text = "保存失败：${e.message}"
            false
        }
    }

    private fun updateTitle() {
        val file = current
        val project = projectRoot
        breadcrumb.text = when {
            file != null && project != null -> {
                val relative = file.relativeTo(project).path.replace(File.separatorChar, '/')
                "${project.name}  /  ${relative.replace("/", "  /  ")}"
            }
            file != null -> file.name
            else -> "未打开文件"
        }
        saveButton.isEnabled = editor.isEnabled
        saveButton.iconTint = ColorStateList.valueOf(if (dirty) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
        val signature = currentTabSignature()
        if (signature != tabSignature) {
            renderTabs()
        } else if (file != null) {
            tabStrip.findViewWithTag<Chip>(file)?.let { labelTab(it, file) }
            if (!mobile) openEditors.bind(openFiles.values, current, dirty, workspace.root)
        }
    }

    private fun labelTab(tab: Chip, file: File) {
        val unsaved = dirty && file == current
        val duplicate = !mobile && openFiles.values.any { it != file && it.name == file.name }
        val name = if (duplicate) "${file.name}  ·  ${file.parentFile?.name}" else file.name
        tab.text = if (unsaved) "•  $name" else name
        (tab.parent as? IdeDesktopFileTab)?.markModified(unsaved)
        val path = file.relativeTo(workspace.root).path
        tab.contentDescription = if (unsaved) "$path，未保存" else path
    }

    private fun currentTabSignature() = "$mobile#$activePath#" + openFiles.keys.joinToString("|")

    private fun renderTabs() {
        tabStrip.removeAllViews()
        openFiles.values.forEach { file ->
            val selected = file.absolutePath == activePath
            val chip = tabStrip.ideChoice(file.name).apply {
                tag = file
                labelTab(this, file)
                isChecked = selected
                isCheckedIconVisible = false
                setChipIconResource(fileIcon(file))
                isChipIconVisible = true
                chipIconSize = dp(16).toFloat()
                chipIconTint = ColorStateList.valueOf(if (selected) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant)
                setCloseIconResource(R.drawable.ic_close_24)
                closeIconContentDescription = "关闭 ${file.name}"
                closeIconSize = dp(18).toFloat()
                isCloseIconVisible = true
                setOnCloseIconClickListener { closeFile(file) }
                setOnClickListener {
                    isChecked = selected
                    openFile(file)
                }
                ellipsize = TextUtils.TruncateAt.MIDDLE
                maxWidth = dp(224)
                minimumHeight = dp(40)
            }
            val tab = if (mobile) chip else {
                IdeDesktopFileTab(chip, desktopTheme, file.relativeTo(workspace.root).path) {
                    closeFile(file)
                }.apply { markModified(selected && dirty) }
            }
            tabStrip.addView(tab, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = if (mobile) dp(6) else 0 })
            if (selected) tab.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                v.requestRectangleOnScreen(android.graphics.Rect(0, 0, v.width, v.height), true)
            }
        }
        tabSignature = currentTabSignature()
        if (!mobile) openEditors.bind(openFiles.values, current, dirty, workspace.root)
        body.requestLayout()
    }

    private fun closeFile(file: File) {
        if (current == file && dirty) {
            AppWindowDialog(context)
                .setMessage("保存 ${file.name} 的修改？")
                .setPositiveButton("保存") { _, _ -> if (save()) removeFileTab(file) }
                .setNegativeButton("放弃修改") { _, _ -> removeFileTab(file) }
                .setNeutralButton("取消", null)
                .show()
        } else {
            removeFileTab(file)
        }
    }

    private fun removeFileTab(file: File) {
        openFiles.remove(file.absolutePath)
        positions.remove(file)
        if (activePath != file.absolutePath) {
            renderTabs()
            return
        }
        current = null
        activePath = null
        dirty = false
        changing = true
        editor.setText("")
        changing = false
        editor.isEnabled = false
        val next = openFiles.values.lastOrNull()
        if (next != null) {
            proceedOpen(next, announce = true)
        } else {
            editor.hint = "从工程面板选择文件，或新建文件"
            updateTitle()
            updateGutter()
            updateCaret()
            status.text = "请选择要打开的文件"
        }
        refreshTree()
    }

    private fun expandTo(file: File) {
        var parent = file.parentFile
        val root = projectRoot ?: return
        while (parent != null) {
            expandedDirs.add(parent.absolutePath)
            if (parent == root) break
            parent = parent.parentFile
        }
    }

    private fun updateCaret() {
        val text = editor.text
        val offset = editor.selectionStart.coerceIn(0, text.length)
        val layout = editor.layout
        val line = layout?.getLineForOffset(offset) ?: text.subSequence(0, offset).count { it == '\n' }
        val start = layout?.getLineStart(line) ?: (text.lastIndexOf('\n', offset - 1) + 1)
        statusMeta.text = if (editor.isEnabled) "Ln ${line + 1}, Col ${offset - start + 1}" else ""
    }

    private fun updateGutter() {
        gutter.visibility = if (editor.isEnabled) VISIBLE else GONE
        val lines = editor.text.count { it == '\n' } + 1
        if (lines == gutterLines) return
        gutterLines = lines
        gutter.text = if (lines > 4000) "…" else (1..lines).joinToString("\n")
    }

    private fun highlight(text: Editable) {
        text.getSpans(0, text.length, ForegroundColorSpan::class.java).forEach { text.removeSpan(it) }
        val source = text.toString()
        val theme = palette
        keywordPattern.findAll(source).forEach { match ->
            val scope = when (match.value) {
                "return", "if", "else", "for", "while", "await" -> "keyword.control"
                else -> "keyword"
            }
            val color = theme?.syntax(scope) ?: Material3Tokens.Primary
            text.setSpan(ForegroundColorSpan(color), match.range.first, match.range.last + 1, 0)
        }
        if (theme != null) {
            val color = theme.syntax("entity.name.function")
            functionPattern.findAll(source).forEach { match ->
                val name = requireNotNull(match.groups[1])
                text.setSpan(ForegroundColorSpan(color), name.range.first, name.range.last + 1, 0)
            }
        }
        literalPattern.findAll(source).forEach { match ->
            val scope = if (match.value[0] == '/' || match.value[0] == '#') "comment" else "string"
            val color = theme?.syntax(scope) ?: Material3Tokens.OnSurfaceVariant
            text.setSpan(ForegroundColorSpan(color), match.range.first, match.range.last + 1, 0)
        }
    }

    private fun buildBottomPanel() {
        bottomPanel.orientation = LinearLayout.VERTICAL
        bottomPanel.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        bottomHeader.setBackgroundColor(Material3Tokens.SurfaceContainer)
        bottomTabs.apply {
            tabMode = TabLayout.MODE_FIXED
            tabGravity = TabLayout.GRAVITY_FILL
            isInlineLabel = true
            setBackgroundColor(Color.TRANSPARENT)
            setSelectedTabIndicatorColor(Material3Tokens.Primary)
            setTabTextColors(Material3Tokens.OnSurfaceVariant, Material3Tokens.Primary)
            setTabIconTint(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
                intArrayOf(Material3Tokens.Primary, Material3Tokens.OnSurfaceVariant)
            ))
            destinations.forEach { (label, icon) ->
                addTab(newTab().setIcon(icon).setContentDescription(label))
            }
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) = openBottom(tab.position)
                override fun onTabReselected(tab: TabLayout.Tab) = setBottomExpanded(!bottomExpanded)
                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            })
        }
        bottomHeader.addView(bottomTabs, LinearLayout.LayoutParams(0, -2, 1f))
        bottomHeader.addView(maximize, LinearLayout.LayoutParams(dp(48), dp(48)))
        bottomHeader.addView(expandButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        bottomPanel.addView(bottomHeader, LinearLayout.LayoutParams(-1, -2))
        progress.apply {
            isIndeterminate = true
            setIndicatorColor(Material3Tokens.Primary)
            trackColor = Material3Tokens.SurfaceContainerHigh
            trackThickness = dp(3)
            visibility = GONE
        }
        bottomPanel.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        buildHost.orientation = LinearLayout.VERTICAL
        buildHost.setPadding(dp(16), dp(8), dp(16), dp(12))
        buildPane.addView(buildHost, LayoutParams(-1, -2))
        outputText.apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            hint = "构建与检查结果将显示在这里"
            contentDescription = "命令输出"
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(12), dp(16), dp(16))
            textDirection = TEXT_DIRECTION_LTR
        }
        outputColumn.orientation = LinearLayout.VERTICAL
        outputTools.apply {
            setPaddingRelative(dp(16), 0, dp(4), 0)
            addView(ideLabel("输出记录", 14f, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(ideIcon(R.drawable.ic_arrow_up_24, "跳到开头") {
                outputScroll.fullScroll(FOCUS_UP)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(ideIcon(R.drawable.ic_expand_more_24, "跳到末尾") {
                outputScroll.fullScroll(FOCUS_DOWN)
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(ideIcon(R.drawable.ic_delete_24, "清空输出") {
                outputText.text = ""
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        outputColumn.addView(outputTools)
        outputColumn.addView(outputText, LinearLayout.LayoutParams(-1, -2))
        outputScroll.addView(outputColumn, LayoutParams(-1, -2))
        pages.forEachIndexed { index, view ->
            view.visibility = if (index == bottomTab) VISIBLE else GONE
            bottomContent.addView(view, LayoutParams(-1, -1))
        }
        expandButton.rotation = 180f
        bottomContent.visibility = GONE
        bottomPanel.addView(bottomContent, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun openBottom(index: Int) {
        if (mobile && overlay) closeDrawer()
        if (bottomTabs.selectedTabPosition != index) {
            bottomTabs.getTabAt(index)?.select()
            return
        }
        if (index == 2 && terminalPane.childCount == 0) {
            terminalPane.addView(TerminalPanel(context, bus, initialAppearance = terminalStyle, onStatus = { status.text = it }), LayoutParams(-1, -1))
            terminalPane.applyBuiltinDisplayMode(if (mobile) DesktopDisplayMode.Android else DesktopDisplayMode.Desktop)
        }
        if (index != bottomTab) {
            if (bottomExpanded) bottomContent.ideTransition(MaterialFadeThrough())
            pages[bottomTab].visibility = GONE
            pages[index].visibility = VISIBLE
            bottomTab = index
        }
        setBottomExpanded(true)
    }

    private fun setBottomExpanded(expanded: Boolean) {
        if (expanded != bottomExpanded) resizePanel()
        bottomExpanded = expanded
        if (!expanded) maximized = false
        bottomContent.visibility = if (expanded) VISIBLE else GONE
        expandButton.rotation = if (expanded) 0f else 180f
        updatePhonePage()
        body.requestLayout()
    }

    private fun resizePanel() {
        if (mobile) {
            editorShell.ideTransition(MaterialFadeThrough().addTarget(editorPane).addTarget(bottomPanel))
            return
        }
        editorShell.ideTransition(TransitionSet().apply {
            addTransition(ChangeBounds().addTarget(editorPane).addTarget(bottomPanel))
            addTransition(Fade().addTarget(bottomContent))
        })
        body.requestLayout()
    }

    private fun renderBuildTargets() {
        buildHost.removeAllViews()
        val project = projectRoot
        if (project == null) {
            buildHost.addView(ideLabel("打开项目后即可选择构建目标", 14f).apply { maxLines = 2 })
            buildHost.addView(ideAction("打开项目", R.drawable.ic_folder_open_24, true, ::openProjectDialog))
            return
        }
        val kind = projectKind(project)
        val heading = ideRow()
        heading.addView(ideLabel("${project.name}  ·  ${kindLabel(kind)}", 15f, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(ideIcon(R.drawable.ic_build_24, "SDK 与构建") { sdkMenu() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        buildHost.addView(heading)
        fun toolsRow(): LinearLayout {
            val row = ideRow()
            if (mobile) {
                row.orientation = LinearLayout.VERTICAL
                buildHost.addView(row, LinearLayout.LayoutParams(-1, -2))
                return row
            }
            buildHost.addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }, LinearLayout.LayoutParams(-1, -2))
            return row
        }
        val row = toolsRow()
        fun actionParams(first: Boolean = false) = LinearLayout.LayoutParams(
            if (mobile) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
        ).apply {
            if (mobile) topMargin = dp(4) else if (!first) marginStart = dp(8)
        }
        val default = defaultTarget(kind)
        val targets = listOf(
            "kotlin" to "Kotlin", "java" to "Java", "android" to "Android APK",
            "flutter-web" to "Flutter Web", "flutter-apk" to "Flutter APK",
        )
        for ((target, label) in targets.sortedByDescending { it.first == default }) {
            val primary = target == default
            val icon = if (primary) R.drawable.ic_play_arrow_24 else 0
            row.addView(ideAction(label, icon, primary) { runBuildTarget(target) }, actionParams(row.childCount == 0))
        }
        val actions = toolsRow()
        actions.addView(ideAction("运行 Web", R.drawable.ic_language_24) { web(false) }, actionParams(true))
        actions.addView(ideAction("安装 APK", R.drawable.ic_archive_24) { installApk() }, actionParams())
        actions.addView(ideAction("检查当前文件", R.drawable.ic_check_24) { diagnose() }, actionParams())
    }

    private fun defaultTarget(kind: String): String = when (kind) {
        "flutter" -> "flutter-web"
        "android" -> "android"
        "kotlin" -> "kotlin"
        "java" -> "java"
        else -> "kotlin"
    }

    private fun runBuildTarget(target: String) {
        val project = projectRoot ?: current?.relativeTo(workspace.root)?.path?.substringBefore(File.separatorChar)?.let { workspace.resolve(it) }
        if (project == null) {
            status.text = "请先打开或新建工程"
            return
        }
        if (dirty && !save()) return
        val relative = project.relativeTo(workspace.root).path
        background("正在构建 ${project.name} · $target…") {
            workspace.execute(listOf("build", relative, target))
        }
    }

    private fun smartBuild() {
        val project = projectRoot
        if (project == null) {
            showTemplateChooser()
            return
        }
        when (projectKind(project)) {
            "flutter" -> AppWindowDialog(context)
                .setTitle("Flutter 构建目标")
                .setItems(arrayOf("Flutter Web", "Flutter Android APK")) { _, index ->
                    runBuildTarget(if (index == 0) "flutter-web" else "flutter-apk")
                }
                .setNegativeButton("取消", null)
                .show()
            "web" -> web(false)
            else -> runBuildTarget(defaultTarget(projectKind(project)))
        }
    }

    private fun setBusy(busy: Boolean) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun background(message: String, work: () -> ShellCommandResult) {
        showEditor()
        openBottom(1)
        status.text = message
        setBusy(true)
        appendOutput(message)
        Thread({
            val result = try { work() } catch (e: Exception) { ShellCommandResult(false, e.message.orEmpty()) }
            post {
                if (!disposed) {
                    setBusy(false)
                    status.text = if (result.success) "完成" else "失败 (exit ${result.exitCode})"
                    appendOutput(result.output.ifBlank { "（命令没有输出）" })
                }
            }
        }, "neko-ide-work").apply { isDaemon = true; start() }
    }

    private fun appendOutput(text: String) {
        if (outputText.text.isNotEmpty()) outputText.append("\n")
        outputText.append(text)
        outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun buildDrawer() {
        drawer.orientation = LinearLayout.VERTICAL
        drawer.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        drawer.isClickable = true
        val title = ideRow()
        title.setPaddingRelative(dp(16), 0, dp(4), 0)
        title.addView(drawerTitle, LinearLayout.LayoutParams(0, -2, 1f))
        title.addView(ideIcon(R.drawable.ic_search_24, "查找文件") { searchFiles() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        title.addView(ideIcon(R.drawable.ic_close_24, "关闭工程面板") { closeDrawer() },
            LinearLayout.LayoutParams(dp(48), dp(48)))
        drawer.addView(title, LinearLayout.LayoutParams(-1, -2))
        drawer.addView(openEditors, LinearLayout.LayoutParams(-1, -2))
        drawerMeta.setPaddingRelative(dp(16), 0, dp(8), dp(6))
        drawerMeta.ellipsize = TextUtils.TruncateAt.MIDDLE
        drawer.addView(drawerMeta, LinearLayout.LayoutParams(-1, -2))
        fun action(icon: Int, label: String, click: () -> Unit) {
            drawerActions.addView(ideIcon(icon, label, click), LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        action(R.drawable.ic_add_24, "新建文件", ::newFile)
        action(R.drawable.ic_folder_add_24, "新建目录", ::newFolder)
        action(R.drawable.ic_refresh_24, "刷新工程") {
            refreshTree()
            refreshRecent()
            status.text = "已刷新工程"
        }
        action(R.drawable.ic_auto_awesome_24, "在 hegimi 中打开工程", ::openAgent)
        action(R.drawable.ic_build_24, "SDK 与构建", ::sdkMenu)
        drawerTools.apply {
            isHorizontalScrollBarEnabled = false
            addView(drawerActions)
        }
        drawer.addView(drawerTools, LinearLayout.LayoutParams(-1, -2))
        drawer.addView(divider(), LinearLayout.LayoutParams(-1, dp(1)))
        treeEmpty.maxLines = 3
        treeEmpty.setPadding(dp(16), dp(12), dp(16), dp(12))
        drawer.addView(treeEmpty, LinearLayout.LayoutParams(-1, -2))
        drawer.addView(drawerTree, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun refreshTree() {
        val project = projectRoot
        val rows = mutableListOf<IdeFileTree.Node>()
        if (project == null) {
            drawerTitle.text = if (mobile) "工程" else "资源管理器"
            drawerMeta.text = "选择或新建一个工程"
            treeEmpty.text = "还没有工程，返回项目页新建工程。"
            workspace.root.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase() }
                .forEach { rows.add(IdeFileTree.Node(it, 0, R.drawable.ic_folder_24)) }
        } else {
            drawerTitle.text = if (mobile) project.name else "资源管理器"
            drawerMeta.text = directory.relativeTo(workspace.root).path
            treeEmpty.text = "工程为空，可在上方新建文件或目录。"
            addTreeRows(project, 0, rows)
        }
        drawerTree.bind(rows)
        treeEmpty.visibility = if (rows.isEmpty()) VISIBLE else GONE
    }

    private fun addTreeRows(dir: File, depth: Int, rows: MutableList<IdeFileTree.Node>) {
        if (depth > 8) return
        dir.listFiles().orEmpty()
            .filter { it.name != "build" && it.name != ".gradle" && it.name != ".dart_tool" && !it.name.startsWith(".") }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .forEach { file ->
                if (file.isDirectory) {
                    val expanded = file.absolutePath in expandedDirs
                    val icon = if (expanded) R.drawable.ic_folder_open_24 else R.drawable.ic_folder_24
                    rows.add(IdeFileTree.Node(file, depth, icon, expanded = expanded))
                    if (expanded) addTreeRows(file, depth + 1, rows)
                } else {
                    rows.add(IdeFileTree.Node(file, depth, fileIcon(file), selected = file == current))
                }
            }
    }

    private fun fileIcon(file: File): Int = when (file.extension.lowercase()) {
        "kt", "kts", "java", "dart", "py", "js", "ts", "xml", "html", "css", "rs" -> R.drawable.ic_code_24
        "apk" -> R.drawable.ic_archive_24
        "png", "jpg", "jpeg", "webp" -> R.drawable.ic_desktop_file_image_24
        "mp4", "mkv", "webm" -> R.drawable.ic_desktop_file_video_24
        else -> R.drawable.ic_desktop_file_24
    }

    private fun closeDrawer() {
        if (docked && pinned || overlay) toggleDrawer()
    }

    private fun toggleDrawer() {
        body.ideTransition(TransitionSet().apply {
            addTransition(Slide(Gravity.START).addTarget(drawer))
            if (docked) addTransition(ChangeBounds().addTarget(editorShell))
            else addTransition(Fade().addTarget(scrim))
        })
        if (docked) pinned = !pinned else overlay = !overlay
        if ((docked && pinned) || overlay) refreshTree()
        updatePhonePage()
        body.requestLayout()
    }

    private fun cycleDesktopTab(direction: Int) {
        val tabs = openFiles.values.toList()
        if (tabs.isEmpty()) return
        val index = tabs.indexOfFirst { it == current }
        openFile(tabs[(index + direction + tabs.size) % tabs.size])
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            when {
                picker != null -> dismissQuickOpen()
                exitSheet != null -> dismissExitSheet()
                mobile && handleMobileBack() -> return true
                chooser != null -> closeChooser()
                overlay -> closeDrawer()
                bottomExpanded -> setBottomExpanded(false)
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        if (picker != null) return super.dispatchKeyEvent(event)
        if (!mobile && mainColumn.visibility == VISIBLE && exitSheet == null && !terminalPane.hasFocus() &&
            event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed && !event.isAltPressed) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_B -> toggleDrawer()
                KeyEvent.KEYCODE_J -> setBottomExpanded(!bottomExpanded)
                KeyEvent.KEYCODE_P -> searchFiles()
                KeyEvent.KEYCODE_PAGE_UP -> cycleDesktopTab(-1)
                KeyEvent.KEYCODE_PAGE_DOWN -> cycleDesktopTab(1)
                KeyEvent.KEYCODE_TAB -> cycleDesktopTab(if (event.isShiftPressed) -1 else 1)
                KeyEvent.KEYCODE_S -> save()
                KeyEvent.KEYCODE_W -> current?.let(::closeFile)
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.isCtrlPressed &&
            editor.hasFocus() && chooser == null && !overlay && exitSheet == null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_S -> save()
                KeyEvent.KEYCODE_W -> current?.let(::closeFile)
                KeyEvent.KEYCODE_P -> searchFiles()
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun projectMenu() {
        val actions = arrayOf("新建工程", "打开工程", "新建文件", "新建目录", "返回上级", "刷新", "工程面板", "在 hegimi 中打开")
        AppWindowDialog(context).setTitle("工程").setItems(actions) { _, which ->
            when (which) {
                0 -> showTemplateChooser()
                1 -> openProjectDialog()
                2 -> newFile()
                3 -> newFolder()
                4 -> {
                    if (projectRoot != null && directory != projectRoot) directory = directory.parentFile ?: workspace.root
                    refreshTree()
                }
                5 -> {
                    refreshTree()
                    refreshRecent()
                }
                6 -> toggleDrawer()
                7 -> openAgent()
            }
        }.show()
    }

    private fun actionMenu() {
        val actions = arrayOf("保存", "补全", "检查当前文件", "运行 Web", "安装 Web 应用", "安装选中的 APK", "SDK 与构建", "构建与输出", "在 hegimi 中打开", "权限与授权", "工程操作",
            "查找文件", "返回项目", "构建并运行", "输出", "终端")
        AppWindowDialog(context).setTitle("IDE 操作").setItems(actions) { _, which ->
            when (which) {
                0 -> save()
                1 -> complete()
                2 -> diagnose()
                3 -> web(false)
                4 -> web(true)
                5 -> installApk()
                6 -> sdkMenu()
                7 -> openBottom(0)
                8 -> openAgent()
                9 -> permissionMenu()
                10 -> projectMenu()
                11 -> searchFiles()
                12 -> returnToProjects()
                13 -> smartBuild()
                14 -> openBottom(1)
                15 -> openBottom(2)
            }
        }.show()
    }

    private fun dismissQuickOpen() {
        val view = picker ?: return
        ideTransition(MaterialFadeThrough().addTarget(view))
        removeView(view)
        picker = null
        mainColumn.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (editor.isEnabled && editorPane.visibility == VISIBLE && !overlay) editor.requestFocus()
    }

    private fun searchFiles() {
        val project = projectRoot ?: run { status.text = "请先打开项目"; return }
        fun matches(query: String) = project.walkTopDown().maxDepth(12)
            .onEnter { it.name !in setOf("build", ".gradle", ".dart_tool") }
            .filter { it.isFile && it.name.contains(query, ignoreCase = true) }.take(100).toList()
        if (!mobile) {
            val view = IdeQuickOpen(
                context, project, openFiles.values.sortedByDescending { it == current }, ::matches,
                open = { file ->
                    dismissQuickOpen()
                    openFile(file)
                },
                dismiss = ::dismissQuickOpen,
            )
            picker = view
            mainColumn.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            ideTransition(MaterialFadeThrough().addTarget(view))
            addView(view, LayoutParams(-1, -1))
            view.focusInput()
            return
        }
        prompt("搜索文件名") { query ->
            val files = matches(query)
            if (files.isEmpty()) { status.text = "未找到文件"; return@prompt }
            AppWindowDialog(context).setTitle("搜索结果")
                .setItems(files.map { it.relativeTo(project).path }.toTypedArray()) { _, index -> openFile(files[index]) }
                .setNegativeButton("取消", null).show()
        }
    }

    private fun newFile() {
        prompt("文件名或相对路径") { path ->
            attempt {
                val file = checkedChild(path)
                require(!file.exists()) { "文件已存在" }
                file.parentFile?.mkdirs()
                check(file.createNewFile())
                refreshTree()
                openFile(file)
            }
        }
    }

    private fun newFolder() {
        prompt("目录名或相对路径") { path ->
            attempt {
                val file = checkedChild(path)
                check(file.isDirectory || file.mkdirs())
                refreshTree()
            }
        }
    }

    private fun checkedChild(path: String): File {
        require(path.isNotBlank()) { "路径不能为空" }
        return workspace.resolve(File(directory.relativeTo(workspace.root).path, path).path)
    }

    private fun complete() {
        val position = editor.selectionStart.coerceAtLeast(0)
        val text = editor.text.toString()
        var start = position
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
        var end = position
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_')) end++
        val prefix = text.substring(start, position)
        if (prefix.isEmpty()) {
            status.text = "输入前缀后选择补全"
            return
        }
        val sourceFile = current ?: return
        val relative = sourceFile.relativeTo(workspace.root).path
        val project = if (relative.contains(File.separatorChar)) workspace.resolve(relative.substringBefore(File.separatorChar)) else workspace.root
        val insertionStart = start
        status.text = "正在查找工程符号…"
        Thread({
            val declaration = Regex("\\b(?:class|interface|object|fun|val|var|const|let|function|def|enum|struct|type)\\s+([A-Za-z_][A-Za-z_0-9]*)|\\b[A-Za-z_][A-Za-z_0-9<>?\\[\\]]*\\s+([A-Za-z_][A-Za-z_0-9]*)\\s*\\(")
            val extensions = setOf("kt", "kts", "java", "js", "ts", "jsx", "tsx", "dart", "py", "c", "cpp", "h", "rs")
            val symbols = linkedSetOf<String>()
            fun collect(source: String) {
                declaration.findAll(source).forEach { match -> symbols.add(match.groupValues[1].ifEmpty { match.groupValues[2] }) }
            }
            collect(text)
            project.walkTopDown().onEnter { it == project || it.name !in setOf(".git", ".gradle", "build", "node_modules", ".dart_tool") }
                .filter { it.isFile && it.extension.lowercase() in extensions && it.length() <= 256 * 1024 && it != sourceFile }
                .take(500).forEach { file -> runCatching { if (file.canonicalPath.startsWith(project.canonicalPath + File.separator)) collect(file.readText()) } }
            symbols.addAll(listOf("class", "interface", "object", "fun", "val", "var", "return", "import", "public", "private", "static", "function", "const", "let", "async", "await", "def", "final", "extends"))
            val words = symbols.filter { it.startsWith(prefix) && it != prefix }.take(30)
            post {
                if (!disposed && current == sourceFile && editor.text.toString() == text) {
                    if (words.isEmpty()) status.text = "无匹配的工程符号"
                    else AppWindowDialog(context).setTitle("补全（工程声明与关键字）").setItems(words.toTypedArray()) { _, index ->
                        if (current == sourceFile && editor.text.toString() == text) editor.text.replace(insertionStart, end, words[index])
                    }.show()
                }
            }
        }, "neko-ide-symbols").apply { isDaemon = true; start() }
    }

    private fun diagnose() {
        val file = current ?: return
        if (dirty && !save()) return
        val relative = file.relativeTo(workspace.root).path
        val project = if (relative.contains(File.separatorChar)) relative.substringBefore(File.separatorChar) else "."
        val inside = file.relativeTo(workspace.resolve(project)).path.replace(File.separatorChar, '/')
        val quoted = IdeWorkspace.quote(inside)
        val command = when (file.extension.lowercase()) {
            "js", "mjs", "cjs" -> "node --check $quoted"
            "py" -> "python3 -m py_compile $quoted"
            "java" -> "mkdir -p /tmp/neko-ide-check && javac -d /tmp/neko-ide-check $quoted"
            "kt" -> "kotlinc $quoted -d /tmp/neko-ide-check.jar"
            "dart" -> "dart analyze $quoted"
            else -> {
                status.text = "此文件没有配置检查器；可通过终端运行工程构建或语言服务器"
                return
            }
        }
        background("正在运行检查器…") {
            when {
                file.extension.equals("dart", true) -> workspace.runDartAnalysis(project, command)
                file.extension.equals("kt", true) && projectKind(workspace.resolve(project)) == "kotlin" -> {
                    val sources = workspace.kotlinSourceArguments(project)
                    workspace.run(project, """
                        check_dir=${'$'}(mktemp -d /tmp/neko-ide-check.XXXXXX) || exit 1
                        kotlinc $sources -d "${'$'}check_dir/check.jar"
                        result=${'$'}?
                        rm -f "${'$'}check_dir/check.jar"
                        rmdir "${'$'}check_dir"
                        exit "${'$'}result"
                    """.trimIndent())
                }
                else -> workspace.run(project, command)
            }
        }
    }

    private fun web(install: Boolean) {
        if (dirty && !save()) return
        val project = projectRoot ?: current?.relativeTo(workspace.root)?.path?.substringBefore(File.separatorChar)?.let { workspace.resolve(it) } ?: directory
        attempt {
            status.text = workspace.openWebProject(project.relativeTo(workspace.root).path, install)
        }
    }

    private fun installApk() {
        val file = current?.takeIf { it.extension.equals("apk", true) && it.isFile }
            ?: return status.setText("请先在工程面板中选择 APK")
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or
            PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return status.setText("无法读取 APK 清单")
        val permissions = info.requestedPermissions?.joinToString("\n") ?: "未声明权限"
        val accessibilityServices = info.services.orEmpty()
            .filter {
                it.permission == Manifest.permission.BIND_ACCESSIBILITY_SERVICE &&
                    (it.metaData?.getInt(AccessibilityService.SERVICE_META_DATA, 0) ?: 0) != 0
            }
            .map { it.name }
            .distinct()
            .sorted()
        val accessibility = if (accessibilityServices.isEmpty()) "" else "\n\n" + context.getString(
            R.string.ide_apk_accessibility_services,
            accessibilityServices.joinToString("\n"),
        )
        AppWindowDialog(context).setTitle("安装 ${info.packageName}")
            .setMessage("APK 请求的权限：\n$permissions$accessibility\n\n安装由 Android 系统确认；每个应用须独立取得授权。")
            .setPositiveButton("继续安装") { _, _ ->
                attempt {
                    if (onInstallApk?.invoke(file) == true) {
                        status.text = "已打开桌面安装界面"
                    } else if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                        status.text = "授权后返回并再次选择安装"
                    } else {
                        val target = File(context.cacheDir, "file_manager_open/ide/${file.name}")
                        target.parentFile?.mkdirs()
                        file.copyTo(target, overwrite = true)
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        status.text = "已交给系统安装器，安装结果由系统确认"
                    }
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun sdkMenu() {
        val choices = arrayOf(
            "发现 Alpine 工具", "联网安装 JDK 17", "联网安装 Node.js/npm", "联网安装 Python", "联网安装构建工具",
            "联网安装 Kotlin 编译器", "联网安装 Android 命令行工具", "Alpine 安装并检查 Flutter", "Ubuntu 安装并检查 Flutter",
            "Alpine 工程构建", "Ubuntu 工程构建", "Flutter / Android SDK 说明", "发现 Ubuntu 工具", "Ubuntu 安装 Android 命令行工具",
            "检查 Ubuntu 工具链", "接受 Android SDK 许可", "安装 Android 平台与构建工具", "构建 Android / Flutter",
        )
        AppWindowDialog(context).setTitle("SDK 与构建").setItems(choices) { _, i ->
            when (i) {
                0 -> background("正在发现工具…") { workspace.execute(listOf("sdk", "list")) }
                in 1..7 -> background("正在下载并验证工具，请稍候…") { workspace.execute(listOf("sdk", "install", listOf("jdk", "node", "python", "build", "kotlin", "android", "flutter")[i - 1])) }
                8 -> background("正在 Ubuntu 下载并验证 Flutter…") { workspace.execute(listOf("sdk", "install", "ubuntu-flutter")) }
                9, 10 -> prompt("构建命令，例如 ./gradlew assembleDebug") { command ->
                    if (dirty && !save()) return@prompt
                    val project = projectRoot?.relativeTo(workspace.root)?.path ?: directory.relativeTo(workspace.root).path
                    background("构建进行中…") { if (i == 9) workspace.run(project, command) else workspace.runUbuntu(project, command) }
                }
                11 -> showOutput("Flutter / Android SDK", "Ubuntu 工具链使用 Google Android SDK、Gradle 和 Flutter 官方发布；ARM64 的 AAPT2 等原生工具来自 Commit451/android-arm-build-tools（GitHub，基于 AOSP）。先安装 Ubuntu Android 命令行工具，阅读并接受 SDK 许可，再安装平台；Flutter 另需安装。构建输出及错误以实际检查结果为准。")
                12 -> background("正在发现 Ubuntu 工具…") { workspace.execute(listOf("sdk", "ubuntu-list")) }
                13 -> background("正在 Ubuntu 下载 Android 命令行工具…") { workspace.execute(listOf("sdk", "install", "ubuntu-android")) }
                14 -> background("正在检查 Ubuntu 工具链…") { workspace.execute(listOf("sdk", "doctor")) }
                15 -> AppWindowDialog(context).setTitle("Android SDK 许可")
                    .setMessage("此操作会接受 sdkmanager 展示的 Android SDK 组件许可。许可内容见 https://developer.android.com/studio/terms。确认后才继续。")
                    .setPositiveButton("同意并继续") { _, _ -> background("正在接受许可…") { workspace.execute(listOf("sdk", "accept-licenses")) } }
                    .setNegativeButton("取消", null).show()
                16 -> background("正在安装 Android 平台与构建工具…") { workspace.execute(listOf("sdk", "install", "ubuntu-platform")) }
                17 -> {
                    val project = projectRoot?.relativeTo(workspace.root)?.path ?: directory.relativeTo(workspace.root).path
                    AppWindowDialog(context).setTitle("构建目标").setItems(arrayOf("Java", "Kotlin", "Android APK", "Flutter Web", "Flutter Android APK")) targetListener@ { _, target ->
                        if (dirty && !save()) return@targetListener
                        background("构建进行中…") { workspace.execute(listOf("build", project, listOf("java", "kotlin", "android", "flutter-web", "flutter-apk")[target])) }
                    }.show()
                }
            }
        }.show()
    }

    private fun permissionMenu() {
        val names = arrayOf("安装未知应用", "悬浮窗", "无障碍", "无线调试 / ADB", "Shizuku", "Root")
        val keys = arrayOf("install", "overlay", "accessibility", "wireless", "shizuku", "root")
        AppWindowDialog(context).setTitle("应用权限与授权")
            .setMessage("安装的 APK 必须自行声明并向系统或相应服务申请权限。主应用已有授权不会自动转授；ADB、无线调试、Shizuku 和 Root 取决于设备与用户授权。Web 应用运行在主应用内，只能使用宿主明确开放的能力。选择入口查看或配置：")
            .setPositiveButton("选择授权入口") { _, _ ->
                AppWindowDialog(context).setTitle("授权入口").setItems(names) { _, i -> onOpenPermissionSettings(keys[i]) }.setNegativeButton("关闭", null).show()
            }.setNegativeButton("关闭", null).show()
    }

    private fun openAgent() {
        val project = projectRoot
        val path = project?.relativeTo(workspace.root)?.path?.takeIf { it != "." }.orEmpty()
        onOpenAgent(path, project?.let { kindLabel(projectKind(it)) }.orEmpty())
        status.text = if (path.isEmpty()) "已打开 hegimi" else "已在 hegimi 新建项目草稿：$path"
    }

    private fun showOutput(title: String, output: String) {
        AppWindowDialog(context).setTitle(title).setMessage(output).setPositiveButton("关闭", null).show()
    }

    private fun prompt(label: String, action: (String) -> Unit) {
        val input = EditText(context).apply {
            hint = label
            setSingleLine(true)
        }
        AppWindowDialog(context).setTitle(label).setView(input).setPositiveButton("确定") { _, _ -> action(input.text.toString()) }
            .setNegativeButton("取消", null).show()
    }

    private fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            status.text = e.message ?: "操作失败"
        }
    }

    private fun dismissExitSheet() {
        val sheet = exitSheet ?: return
        ideTransition(MaterialSharedAxis(MaterialSharedAxis.Y, false).addTarget(sheet))
        removeView(sheet)
        exitSheet = null
        mainColumn.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        mainColumn.descendantFocusability = FOCUS_BEFORE_DESCENDANTS
    }

    private fun returnToProjects() {
        fun finish() {
            overlay = false
            setBottomExpanded(false)
            projectRoot = null
            directory = workspace.root
            current = null
            activePath = null
            dirty = false
            openFiles.clear()
            positions.clear()
            changing = true
            editor.setText("")
            changing = false
            editor.isEnabled = false
            refreshRecent()
            refreshTree()
            renderBuildTargets()
            updateTitle()
            updateGutter()
            updateCaret()
            showWelcome()
        }
        val edited = current
        if (mobile && dirty && edited != null) {
            val sheet = ideCloseConfirmation(
                edited.name,
                cancel = ::dismissExitSheet,
                save = {
                    dismissExitSheet()
                    if (save()) finish()
                },
                discard = {
                    dismissExitSheet()
                    finish()
                },
            )
            exitSheet = sheet
            mainColumn.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            mainColumn.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            ideTransition(MaterialSharedAxis(MaterialSharedAxis.Y, true).addTarget(sheet))
            addView(sheet, LayoutParams(-1, -1))
            sheet.requestFocus()
        } else if (dirty && edited != null) {
            AppWindowDialog(context).setMessage("保存当前文件的修改？")
                .setPositiveButton("保存") { _, _ -> if (save()) finish() }
                .setNegativeButton("放弃修改") { _, _ -> finish() }.setNeutralButton("取消", null).show()
        } else finish()
    }

    private fun showEditor() {
        if (mainColumn.visibility == VISIBLE) return
        ideTransition(MaterialSharedAxis(MaterialSharedAxis.X, true).addTarget(welcomeShell).addTarget(mainColumn))
        welcomeShell.visibility = GONE
        mainColumn.visibility = VISIBLE
    }

    private fun showWelcome() {
        ideTransition(MaterialSharedAxis(MaterialSharedAxis.X, false).addTarget(welcomeShell).addTarget(mainColumn))
        welcomeShell.visibility = VISIBLE
        mainColumn.visibility = GONE
        updateHeader()
    }

    private fun updateHeader() {
        val project = projectRoot
        projectTitle.text = project?.name ?: "Android IDE"
        projectSubtitle.text = when {
            project != null -> "${kindLabel(projectKind(project))} · ${project.relativeTo(workspace.root).path}"
            else -> "本机 Android 开发环境"
        }
    }

    private fun projectKind(dir: File): String = when {
        File(dir, "pubspec.yaml").isFile -> "flutter"
        File(dir, "settings.gradle").isFile || File(dir, "settings.gradle.kts").isFile ||
            File(dir, "app/build.gradle").isFile || File(dir, "app/build.gradle.kts").isFile -> "android"
        File(dir, "Main.kt").isFile -> "kotlin"
        File(dir, "Main.java").isFile -> "java"
        File(dir, "index.html").isFile -> "web"
        else -> "empty"
    }

    private fun kindLabel(kind: String): String = when (kind) {
        "kotlin" -> "Kotlin"
        "flutter" -> "Flutter"
        "android" -> "Android"
        "java" -> "Java"
        "web" -> "Web"
        else -> "工程"
    }

    private fun divider() = View(context).apply { setBackgroundColor(Material3Tokens.OutlineVariant) }

    private fun dp(value: Int) = ideDp(value)
}
