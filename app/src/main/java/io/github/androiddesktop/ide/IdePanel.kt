package io.github.androiddesktop.ide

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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.MotionTokens
import io.github.androiddesktop.R
import io.github.androiddesktop.ShellCommandBus
import io.github.androiddesktop.ShellCommandResult
import io.github.androiddesktop.TerminalPanel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/**
 * 内置 Android IDE。视觉与交互参照 AndroidCS IDE（ACSIDE）的发布版界面：
 * 工程欢迎/最近工程、模板选择、覆盖式工程抽屉、编辑器标签与面包屑、
 * 底部构建/输出/终端面板，以及 hegimi 智能体入口。
 *
 * 编辑器、Shell、SDK 与构建后端沿用 [IdeWorkspace]；本类只负责呈现和串联现有能力。
 */
class IdePanel(
    context: Context,
    private val bus: ShellCommandBus,
    private val onOpenWebApp: (String, String) -> Unit,
    private val onOpenPermissionSettings: (String) -> Unit = {},
    private val onOpenAgent: (String, String) -> Unit = { _, _ -> },
    private val onInstallApk: ((File) -> Boolean)? = null,
) : FrameLayout(context) {
    private data class Template(
        val id: String,
        val label: String,
        val meta: String,
        val detail: String,
        val iconRes: Int,
        val defaultName: String,
    )

    private val workspace = IdeWorkspace(context, bus, onOpenWebApp)
    private val status = TextView(context)
    private val terminal = TerminalPanel(context, bus, onStatus = { message -> status.text = message })
    private val statusMeta = TextView(context)

    private val mainColumn = LinearLayout(context)
    private val topBar = LinearLayout(context)
    private val projectTitle = TextView(context)
    private val projectSubtitle = TextView(context)

    private val welcomeShell = LinearLayout(context)
    private val editorShell = LinearLayout(context)
    private val welcomeRail = LinearLayout(context)
    private var projectQuery = ""
    private val welcome = ScrollView(context)
    private val welcomeHost = LinearLayout(context)
    private val recentHost = LinearLayout(context)

    private val editorPane = LinearLayout(context)
    private val breadcrumb = TextView(context)
    private val tabStrip = LinearLayout(context)
    private val tabScroll = HorizontalScrollView(context)
    private val gutter = TextView(context)
    private val editor = EditText(context)

    private val bottomPanel = LinearLayout(context)
    private val bottomHeader = LinearLayout(context)
    private val bottomContent = FrameLayout(context)
    private val buildPane = ScrollView(context)
    private val buildHost = LinearLayout(context)
    private val outputScroll = ScrollView(context)
    private val outputText = TextView(context)
    private val terminalPane = FrameLayout(context)
    private val progress = LinearProgressIndicator(context)
    private val tabButtons = mutableListOf<MaterialButton>()
    private val expandButton = ImageButton(context)

    private val scrim = View(context)
    private val drawer = LinearLayout(context)
    private val drawerTitle = TextView(context)
    private val drawerMeta = TextView(context)
    private val drawerTree = LinearLayout(context)

    private val openFiles = LinkedHashMap<String, File>()
    private val expandedDirs = mutableSetOf<String>()

    private var projectRoot: File? = null
    private var directory: File = workspace.root
    private var current: File? = null
    private var activePath: String? = null
    private var dirty = false
    private var changing = false
    private var disposed = false
    private var drawerOpen = false
    private var bottomExpanded = true
    private var bottomTab = 0
    private var tabSignature = ""

    private val keywordPattern = Regex("\\b(class|interface|object|fun|val|var|return|if|else|for|while|import|package|public|private|static|void|new|const|let|function|async|await|def|from|in|true|false|null|final|extends|widget|build)\\b")
    private val literalPattern = Regex("(//[^\\n]*|#[^\\n]*|/\\*[\\s\\S]*?\\*/|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*')")

    private val templates = listOf(
        Template("kotlin", "Kotlin", "JVM · Main.kt", "可直接编译运行的控制台工程", R.drawable.ic_code_24, "KotlinApp"),
        Template("android", "Android", "Kotlin / Java · Gradle", "AGP 8.13 · compileSdk 36 · MainActivity", R.drawable.ic_smartphone_24, "AndroidApp"),
        Template("flutter", "Flutter", "Dart · lib/main.dart", "Flutter Web 与 Android APK 工程", R.drawable.ic_dashboard_24, "FlutterApp"),
        Template("java", "Java", "JVM · Main.java", "javac 编译并运行的控制台工程", R.drawable.ic_terminal_24, "JavaApp"),
        Template("web", "Web", "HTML · CSS · JavaScript", "index.html 可在内置浏览器运行", R.drawable.ic_language_24, "WebApp"),
        Template("empty", "空工程", "空白工作区", "自行创建目录与文件", R.drawable.ic_folder_24, "Project"),
    )

    init {
        setBackgroundColor(Material3Tokens.Surface)
        mainColumn.orientation = LinearLayout.VERTICAL
        addView(mainColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        mainColumn.addView(buildTopBar(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
        mainColumn.addView(divider(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
        buildEditorPane()
        editorShell.orientation = LinearLayout.HORIZONTAL
        editorShell.addView(editorRail(), LinearLayout.LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        editorShell.addView(editorPane, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        editorShell.addView(editorRail(right = true), LinearLayout.LayoutParams(dp(48), LayoutParams.MATCH_PARENT))
        mainColumn.addView(editorShell, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        buildWelcome()
        mainColumn.addView(welcomeShell, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        buildBottomPanel()
        mainColumn.addView(bottomPanel, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(208)))
        mainColumn.addView(buildStatusBar(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(30)))

        scrim.visibility = View.GONE
        scrim.setBackgroundColor(0x99000000.toInt())
        scrim.setOnClickListener { closeDrawer() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { topMargin = dp(53) })
        buildDrawer()
        drawer.visibility = View.GONE
        addView(drawer, LayoutParams(dp(304), LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.START
            topMargin = dp(53)
        })

        refreshRecent()
        refreshTree()
        updateHeader()
        renderBuildTargets()
        selectBottomTab(0)
        setBottomExpanded(false)
        showWelcome()
        status.text = "工作区：/asw/ide-workspace"
    }

    /** The host removes the panel from its parent, which closes TerminalPanel's PTY. */
    fun dispose() {
        if (dirty) save()
        disposed = true
        (parent as? ViewGroup)?.removeView(this)
    }

    // ---------------------------------------------------------------------
    // Top bar / shell
    // ---------------------------------------------------------------------

    private fun buildTopBar(): View {
        topBar.orientation = LinearLayout.HORIZONTAL
        topBar.gravity = Gravity.CENTER_VERTICAL
        topBar.setBackgroundColor(Material3Tokens.SurfaceContainer)
        topBar.setPaddingRelative(dp(6), 0, dp(6), 0)
        topBar.addView(iconButton(R.drawable.ic_browser_back_24, "返回项目") { returnToProjects() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        topBar.addView(iconButton(R.drawable.ic_menu_24, "工程面板") { toggleDrawer() }, LinearLayout.LayoutParams(dp(44), dp(44)))

        val titleBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        projectTitle.apply {
            text = "Android IDE"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        projectSubtitle.apply {
            text = "本机 Android 开发环境"
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        titleBox.addView(projectTitle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        titleBox.addView(projectSubtitle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        topBar.addView(
            titleBox,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            },
        )
        topBar.addView(iconButton(R.drawable.ic_play_arrow_24, "构建并运行") { smartBuild() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        val buildShortcut = iconButton(R.drawable.ic_build_24, "构建与输出") {
            selectBottomTab(0)
            setBottomExpanded(true)
        }
        topBar.addView(buildShortcut, LinearLayout.LayoutParams(dp(44), dp(44)))
        topBar.addView(iconButton(R.drawable.ic_auto_awesome_24, "在 hegimi 中打开") { openAgent() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        topBar.addView(iconButton(R.drawable.ic_browser_more_24, "更多操作") { actionMenu() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        topBar.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = right - left
            buildShortcut.visibility = if (width < dp(430)) View.GONE else View.VISIBLE
            projectSubtitle.visibility = if (width < dp(360)) View.GONE else View.VISIBLE
        }
        return topBar
    }

    private fun buildStatusBar(): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Material3Tokens.SurfaceContainerLow)
            setPadding(dp(12), 0, dp(12), 0)
        }
        status.apply {
            text = "工作区：/asw/ide-workspace"
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusMeta.apply {
            text = "IDE"
            textSize = 10.5f
            setTextColor(Material3Tokens.Primary)
            isSingleLine = true
        }
        row.addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(statusMeta, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        return row
    }

    // ---------------------------------------------------------------------
    // Welcome / projects / template chooser
    // ---------------------------------------------------------------------

    private fun buildWelcome() {
        welcomeShell.orientation = LinearLayout.HORIZONTAL
        welcomeRail.orientation = LinearLayout.VERTICAL
        welcomeRail.setPadding(dp(12), dp(20), dp(12), dp(12))
        welcomeRail.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        welcomeRail.addView(TextView(context).apply {
            text = "CodeAssist"; textSize = 18f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface); setPadding(dp(12), 0, 0, dp(20))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        welcomeRail.addView(pillButton("项目", false, R.drawable.ic_folder_24) { refreshRecent() }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        welcomeRail.addView(pillButton("hegimi", false, R.drawable.ic_auto_awesome_24) { openAgent() }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        welcomeRail.addView(pillButton("终端", false, R.drawable.ic_terminal_24) { showEditor(); selectBottomTab(2); setBottomExpanded(true) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        welcomeRail.addView(pillButton("SDK", false, R.drawable.ic_build_24) { sdkMenu() }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        welcomeShell.addView(welcomeRail, LinearLayout.LayoutParams(dp(220), LayoutParams.MATCH_PARENT))
        welcomeShell.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            welcomeRail.visibility = if (right - left < dp(720)) View.GONE else View.VISIBLE
        }
        welcome.isFillViewport = true
        welcomeHost.orientation = LinearLayout.VERTICAL
        welcomeHost.setPadding(dp(28), dp(24), dp(28), dp(24))
        welcome.addView(welcomeHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        welcomeShell.addView(welcome, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(context).apply {
            text = "你的项目"; textSize = 24f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(iconButton(R.drawable.ic_folder_24, "打开项目") { openProjectDialog() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(pillButton("新建项目", true, R.drawable.ic_add_24) { showTemplateChooser() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)))
        welcomeHost.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val kotlin = templates.first { it.id == "kotlin" }
        val flutter = templates.first { it.id == "flutter" }
        welcomeHost.addView(templateCard(kotlin) { promptProjectName(kotlin) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(72)).apply { topMargin = dp(20) })
        welcomeHost.addView(templateCard(flutter) { promptProjectName(flutter) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(72)).apply { topMargin = dp(12) })
        val search = EditText(context).apply {
            hint = "搜索项目"; setSingleLine(true); textSize = 14f
            setTextColor(Material3Tokens.OnSurface); setHintTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(16), 0, dp(16), 0)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(24))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { projectQuery = s?.toString().orEmpty(); refreshRecent() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        welcomeHost.addView(search, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(20) })
        welcomeHost.addView(sectionTitle("最近项目"), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
        recentHost.orientation = LinearLayout.VERTICAL
        welcomeHost.addView(recentHost, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    private fun editorRail(right: Boolean = false): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        if (right) {
            addView(iconButton(R.drawable.ic_auto_awesome_24, "在 hegimi 中打开工程") { openAgent() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ic_build_24, "构建") { selectBottomTab(0); setBottomExpanded(true) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        } else {
            addView(iconButton(R.drawable.ic_folder_24, "项目文件") { toggleDrawer() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ic_search_24, "查找文件") { searchFiles() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(iconButton(R.drawable.ic_terminal_24, "终端") { selectBottomTab(2); setBottomExpanded(true) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    private fun sectionTitle(label: String) = TextView(context).apply {
        text = label
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Material3Tokens.OnSurfaceVariant)
        includeFontPadding = false
    }

    private fun quickCard(template: Template, onClick: () -> Unit): View {
        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(Material3Tokens.SurfaceContainerLow)
            strokeColor = Material3Tokens.OutlineVariant
            strokeWidth = dp(1)
            radius = dp(16).toFloat()
            cardElevation = 0f
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 48))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        row.addView(iconPlate(template.iconRes, 36), LinearLayout.LayoutParams(dp(36), dp(36)))
        val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textColumn.addView(TextView(context).apply {
            text = template.label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        textColumn.addView(TextView(context).apply {
            text = template.meta
            textSize = 10f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(textColumn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        card.addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        return card
    }

    private fun refreshRecent() {
        recentHost.removeAllViews()
        val projects = workspace.root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") && it.name.contains(projectQuery, ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .take(6)
        if (projects.isEmpty()) {
            recentHost.addView(TextView(context).apply {
                text = if (projectQuery.isBlank()) "此列表暂无内容。选择“新建项目”开始。" else "没有匹配的项目。"
                textSize = 11.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(dp(12), dp(14), dp(12), dp(14))
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }
        projects.forEach { project ->
            recentHost.addView(recentCard(project), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(62)).apply { topMargin = dp(8) })
        }
    }

    private fun recentCard(project: File): View {
        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(Material3Tokens.SurfaceContainerLow)
            strokeColor = Material3Tokens.OutlineVariant
            strokeWidth = dp(1)
            radius = dp(14).toFloat()
            cardElevation = 0f
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 48))
            isClickable = true
            isFocusable = true
            setOnClickListener { openProject(project) }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
        }
        row.addView(iconPlate(R.drawable.ic_folder_24, 36), LinearLayout.LayoutParams(dp(36), dp(36)))
        val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textColumn.addView(TextView(context).apply {
            text = project.name
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        textColumn.addView(TextView(context).apply {
            text = kindLabel(projectKind(project)) + " · " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(project.lastModified()))
            textSize = 10f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(3), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(textColumn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        row.addView(smallIcon(R.drawable.ic_chevron_right_24, "打开 ${project.name}", 20), LinearLayout.LayoutParams(dp(28), dp(28)))
        card.addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        return card
    }

    private fun showTemplateChooser() {
        var dialog: AlertDialog? = null
        var category = "全部"
        var query = ""
        val wide = width >= dp(720)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(16), dp(24), dp(12))
        }
        val heading = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(context).apply {
            text = "选择项目模板"; textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Material3Tokens.OnSurface)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val results = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            results.removeAllViews()
            val filtered = templates.filter { template ->
                (category == "全部" || when (category) {
                    "Android" -> template.id == "android"
                    "Flutter" -> template.id == "flutter"
                    else -> template.id in setOf("kotlin", "java", "web", "empty")
                }) && (template.label.contains(query, true) || template.meta.contains(query, true) || template.detail.contains(query, true))
            }
            filtered.chunked(if (wide) 3 else 1).forEach { group ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                group.forEachIndexed { index, template ->
                    row.addView(templateCard(template) { dialog?.dismiss(); promptProjectName(template) },
                        LinearLayout.LayoutParams(0, dp(82), 1f).apply { if (index > 0) marginStart = dp(12) })
                }
                if (wide) repeat(3 - group.size) { row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f)) }
                results.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(82)).apply { topMargin = dp(12) })
            }
            if (filtered.isEmpty()) results.addView(TextView(context).apply {
                text = "没有匹配的模板"; setTextColor(Material3Tokens.OnSurfaceVariant); setPadding(dp(12), dp(20), dp(12), dp(20))
            })
        }
        val search = EditText(context).apply {
            hint = "搜索模板"; setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s?.toString().orEmpty(); render() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        if (wide) heading.addView(search, LinearLayout.LayoutParams(dp(260), dp(48)))
        content.addView(heading, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
        if (!wide) content.addView(search, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        val categories = LinearLayout(context).apply { orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
        listOf("全部", "Android", "Flutter", "其他").forEach { label ->
            categories.addView(pillButton(label, false) { category = label; render() },
                LinearLayout.LayoutParams(if (wide) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT, dp(44)))
        }
        val body = LinearLayout(context).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        if (wide) body.addView(categories, LinearLayout.LayoutParams(dp(200), LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(24) })
        else body.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(categories) })
        val resultScroll = ScrollView(context).apply { addView(results) }
        body.addView(resultScroll, if (wide) LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f) else LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(body, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(if (wide) 360 else 400)))
        render()
        val created = MaterialAlertDialogBuilder(context).setView(content).setNegativeButton("取消", null).create()
        dialog = created
        created.show()
        created.window?.setLayout(min(dp(1000), (width * 0.94f).toInt()).coerceAtLeast(dp(280)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun templateCard(template: Template, onClick: () -> Unit): View {
        val card = MaterialCardView(context).apply {
            setCardBackgroundColor(Material3Tokens.SurfaceContainerLow)
            strokeColor = Material3Tokens.OutlineVariant
            strokeWidth = dp(1)
            radius = dp(14).toFloat()
            cardElevation = 0f
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 48))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(10), dp(10))
        }
        row.addView(iconPlate(template.iconRes, 38), LinearLayout.LayoutParams(dp(38), dp(38)))
        val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textColumn.addView(TextView(context).apply {
            text = template.label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        textColumn.addView(TextView(context).apply {
            text = template.meta
            textSize = 10.5f
            setTextColor(Material3Tokens.Primary)
            setPadding(0, dp(2), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        textColumn.addView(TextView(context).apply {
            text = template.detail
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(2), 0, 0)
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row.addView(textColumn, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        row.addView(smallIcon(R.drawable.ic_chevron_right_24, "选择 ${template.label}", 20, onClick = onClick), LinearLayout.LayoutParams(dp(28), dp(28)))
        card.addView(row, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun promptProjectName(template: Template) {
        val input = EditText(context).apply {
            hint = "项目名称"; setText(uniqueName(template.defaultName)); setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT; setSelectAllOnFocus(true)
        }
        val packageInput = EditText(context).apply {
            hint = "包名"; setText("com.example.ideapp"); setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val host = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
            if (template.id == "android" || template.id == "kotlin") addView(packageInput, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle("配置 ${template.label} 项目").setMessage(template.detail)
            .setView(host).setPositiveButton("创建", null).setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString().trim()
                val packageName = if (template.id == "android" || template.id == "kotlin") packageInput.text.toString().trim() else "com.example.ideapp"
                try {
                    val dir = workspace.createProject(name, template.id, packageName)
                    dialog.dismiss(); openProject(dir); status.text = "已创建 ${template.label} 工程 ${dir.name}"
                } catch (e: Exception) {
                    if (e.message?.contains("包名") == true) packageInput.error = e.message else input.error = e.message ?: "创建失败"
                }
            }
        }
        dialog.show()
    }

    private fun quickStart(template: Template) {
        attempt {
            val dir = workspace.createProject(uniqueName(template.defaultName), template.id)
            openProject(dir)
            status.text = "已创建 ${template.label} 工程 ${dir.name} · 可直接构建"
        }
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
        MaterialAlertDialogBuilder(context)
            .setTitle("打开工程")
            .setItems(labels) { _, index -> openProject(projects[index]) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openProject(dir: File) {
        if (dirty && current != null) {
            MaterialAlertDialogBuilder(context).setMessage("保存当前文件的修改？")
                .setPositiveButton("保存") { _, _ -> if (save()) proceedOpenProject(dir) }
                .setNegativeButton("放弃修改") { _, _ -> proceedOpenProject(dir) }
                .setNeutralButton("取消", null).show()
            return
        }
        proceedOpenProject(dir)
    }

    private fun proceedOpenProject(dir: File) {
        attempt {
            require(dir.isDirectory) { "工程目录不存在" }
            projectRoot = dir
            directory = dir
            closeDrawer()
            current = null
            openFiles.clear()
            activePath = null
            dirty = false
            changing = true
            editor.setText("")
            changing = false
            editor.isEnabled = false
            editor.hint = "从工程面板选择文件，或新建文件"
            expandedDirs.clear()
            expandedDirs.add(dir.absolutePath)
            updateHeader()
            updateTitle()
            renderBuildTargets()
            refreshTree()
            refreshRecent()
            showEditor()
            primaryFile(dir)?.let { file -> openFile(file, announce = false) }
            status.text = "已打开工程 ${dir.name} · ${kindLabel(projectKind(dir))}"
        }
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

    // ---------------------------------------------------------------------
    // Editor
    // ---------------------------------------------------------------------

    private fun buildEditorPane() {
        editorPane.orientation = LinearLayout.VERTICAL
        editorPane.setBackgroundColor(Material3Tokens.Surface)

        val crumbRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Material3Tokens.Surface)
            setPaddingRelative(dp(8), 0, dp(4), 0)
        }
        crumbRow.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_folder_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
        breadcrumb.apply {
            text = "未打开文件"
            textSize = 11.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        crumbRow.addView(breadcrumb, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        crumbRow.addView(iconButton(R.drawable.ic_save_24, "保存") { save() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        editorPane.addView(crumbRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(34)))

        tabScroll.isHorizontalScrollBarEnabled = false
        tabStrip.orientation = LinearLayout.HORIZONTAL
        tabStrip.gravity = Gravity.CENTER_VERTICAL
        tabStrip.setPadding(dp(6), 0, dp(6), 0)
        tabScroll.addView(tabStrip, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tabScroll.visibility = View.GONE
        editorPane.addView(tabScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))

        val codeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        gutter.apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
            gravity = Gravity.TOP or Gravity.END
            includeFontPadding = false
            setLineSpacing(0f, 1f)
            setPadding(0, dp(10), dp(8), dp(10))
            isSingleLine = false
        }
        editor.apply {
            isEnabled = false
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 13.5f
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            hint = "打开工程后选择文件开始编辑"
            setBackgroundColor(Material3Tokens.Surface)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHorizontallyScrolling(true)
            setSingleLine(false)
            includeFontPadding = false
            setLineSpacing(0f, 1f)
            setPadding(dp(10), dp(10), dp(16), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (changing || s == null) return
                    dirty = true
                    updateTitle()
                    highlight(s)
                    updateGutter()
                    updateCaret()
                }
            })
            setOnScrollChangeListener { _, _, scrollY, _, _ -> gutter.scrollTo(0, scrollY) }
            setOnClickListener { updateCaret() }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) updateCaret() }
        }
        codeRow.addView(gutter, LinearLayout.LayoutParams(dp(44), LayoutParams.MATCH_PARENT))
        codeRow.addView(editor, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        editorPane.addView(codeRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun openFile(file: File, announce: Boolean = true) {
        attempt {
            val target = workspace.resolve(file.relativeTo(workspace.root).path)
            if (target == current) {
                renderTabs()
                return@attempt
            }
            if (dirty && current != null && current != target) {
                MaterialAlertDialogBuilder(context)
                    .setMessage("保存当前文件的修改？")
                    .setPositiveButton("保存") { _, _ -> if (save()) proceedOpen(target, announce) }
                    .setNegativeButton("放弃修改") { _, _ -> proceedOpen(target, announce) }
                    .setNeutralButton("取消", null)
                    .show()
                return@attempt
            }
            proceedOpen(target, announce)
        }
    }

    private fun proceedOpen(file: File, announce: Boolean) {
        openFiles[file.absolutePath] = file
        activePath = file.absolutePath
        file.parentFile?.let { directory = it }
        select(file)
        renderTabs()
        expandTo(file)
        updateHeader()
        refreshTree()
        if (announce) status.text = "已打开 ${file.name}"
    }

    private fun select(file: File) {
        if (file.extension.equals("apk", true)) {
            changing = true
            editor.setText("")
            editor.isEnabled = false
            changing = false
            current = file
            dirty = false
            updateTitle()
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
        updateTitle()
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
                val relative = runCatching { file.relativeTo(project).path.replace(File.separatorChar, '/') }.getOrDefault(file.name)
                "${project.name} / $relative"
            }
            file != null -> file.name
            else -> "未打开文件"
        }
        val signature = openFiles.keys.joinToString("|") + "#" + activePath + "#" + dirty
        if (signature != tabSignature) {
            tabSignature = signature
            renderTabs()
        }
    }

    private fun renderTabs() {
        tabStrip.removeAllViews()
        tabScroll.visibility = if (openFiles.isEmpty()) View.GONE else View.VISIBLE
        openFiles.values.forEach { file ->
            val selected = file.absolutePath == activePath
            val tab = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(2), 0)
                background = Material3Tokens.surface(
                    if (selected) Material3Tokens.SecondaryContainer else Color.TRANSPARENT,
                    dp(9),
                )
                setOnClickListener { openFile(file) }
            }
            tab.addView(TextView(context).apply {
                text = file.name + if (file == current && dirty) " •" else ""
                textSize = 11.5f
                setTextColor(if (selected) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurfaceVariant)
                maxLines = 1
                maxWidth = dp(180)
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(2), 0, dp(6), 0)
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            tab.addView(smallIcon(R.drawable.ic_close_24, "关闭 ${file.name}", 16) {
                closeFile(file)
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
            tabStrip.addView(tab, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(4) })
        }
        tabSignature = openFiles.keys.joinToString("|") + "#" + activePath + "#" + dirty
    }

    private fun closeFile(file: File) {
        if (current == file && dirty) {
            MaterialAlertDialogBuilder(context)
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
            activePath = next.absolutePath
            select(next)
        } else {
            updateTitle()
            updateGutter()
            updateCaret()
            status.text = "请选择要打开的文件"
        }
        renderTabs()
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
        val text = editor.text?.toString().orEmpty()
        val pos = editor.selectionStart.coerceIn(0, text.length)
        val line = text.take(pos).count { it == '\n' } + 1
        val lastBreak = text.lastIndexOf('\n', (pos - 1).coerceAtLeast(0))
        val column = pos - lastBreak
        val kind = projectRoot?.let { kindLabel(projectKind(it)) } ?: "IDE"
        statusMeta.text = "$kind · Ln $line, Col $column"
    }

    private fun updateGutter() {
        val lines = editor.text.count { it == '\n' } + 1
        if (lines > 4000) {
            gutter.text = "…"
            return
        }
        val builder = StringBuilder()
        for (line in 1..lines) {
            if (line > 1) builder.append('\n')
            builder.append(line)
        }
        gutter.text = builder
    }

    private fun highlight(text: Editable) {
        text.getSpans(0, text.length, ForegroundColorSpan::class.java).forEach { text.removeSpan(it) }
        val source = text.toString()
        keywordPattern.findAll(source).forEach { text.setSpan(ForegroundColorSpan(Material3Tokens.Primary), it.range.first, it.range.last + 1, 0) }
        literalPattern.findAll(source).forEach { text.setSpan(ForegroundColorSpan(Material3Tokens.OnSurfaceVariant), it.range.first, it.range.last + 1, 0) }
    }

    // ---------------------------------------------------------------------
    // Bottom build / output / terminal panel
    // ---------------------------------------------------------------------

    private fun buildBottomPanel() {
        bottomPanel.orientation = LinearLayout.VERTICAL
        bottomPanel.setBackgroundColor(Material3Tokens.SurfaceContainerLow)

        bottomHeader.orientation = LinearLayout.HORIZONTAL
        bottomHeader.gravity = Gravity.CENTER_VERTICAL
        bottomHeader.setBackgroundColor(Material3Tokens.SurfaceContainer)
        bottomHeader.setPadding(dp(6), 0, dp(4), 0)
        bottomHeader.addView(textTab("构建", R.drawable.ic_build_24, 0), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(2) })
        bottomHeader.addView(textTab("输出", R.drawable.ic_desktop_file_description_24, 1), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(2) })
        bottomHeader.addView(textTab("终端", R.drawable.ic_terminal_24, 2), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
        bottomHeader.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        expandButton.apply {
            setImageResource(R.drawable.ic_expand_more_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "展开或收起构建面板"
            setOnClickListener { setBottomExpanded(!bottomExpanded) }
        }
        bottomHeader.addView(expandButton, LinearLayout.LayoutParams(dp(38), dp(38)))
        bottomPanel.addView(bottomHeader, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(42)))

        progress.apply {
            isIndeterminate = true
            setIndicatorColor(Material3Tokens.Primary)
            trackColor = Material3Tokens.SurfaceContainerHigh
            visibility = View.GONE
        }
        bottomPanel.addView(progress, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(3)))

        bottomContent.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        buildHost.orientation = LinearLayout.VERTICAL
        buildHost.setPadding(dp(12), dp(8), dp(12), dp(10))
        buildPane.addView(buildHost, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bottomContent.addView(buildPane, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        outputText.apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Material3Tokens.OnSurface)
            setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(10))
        }
        outputScroll.addView(outputText, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        outputScroll.visibility = View.GONE
        bottomContent.addView(outputScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        terminalPane.addView(terminal, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        terminalPane.visibility = View.GONE
        bottomContent.addView(terminalPane, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bottomPanel.addView(bottomContent, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun textTab(label: String, iconRes: Int, index: Int): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 11.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(34)
            minimumHeight = dp(34)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            cornerRadius = dp(10)
            setIconResource(iconRes)
            iconSize = dp(16)
            iconPadding = dp(4)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 48))
            setOnClickListener { selectBottomTab(index) }
            tabButtons.add(this)
        }

    private fun selectBottomTab(index: Int) {
        bottomTab = index
        tabButtons.forEachIndexed { i, button ->
            val selected = i == index
            button.setTextColor(if (selected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
            button.iconTint = ColorStateList.valueOf(if (selected) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
            button.backgroundTintList = ColorStateList.valueOf(
                if (selected) ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, 120) else Color.TRANSPARENT,
            )
        }
        buildPane.visibility = if (index == 0) View.VISIBLE else View.GONE
        outputScroll.visibility = if (index == 1) View.VISIBLE else View.GONE
        terminalPane.visibility = if (index == 2) View.VISIBLE else View.GONE
    }

    private fun setBottomExpanded(expanded: Boolean) {
        bottomExpanded = expanded
        bottomContent.visibility = if (expanded) View.VISIBLE else View.GONE
        expandButton.rotation = if (expanded) 180f else 0f
        val params = bottomPanel.layoutParams as? LinearLayout.LayoutParams ?: return
        params.height = dp(if (expanded) (if (resources.configuration.screenWidthDp >= 720) 248 else 208) else 42)
        bottomPanel.layoutParams = params
    }

    private fun renderBuildTargets() {
        buildHost.removeAllViews()
        val project = projectRoot
        if (project == null) {
            buildHost.addView(TextView(context).apply {
                text = "打开工程后可在这里构建 Kotlin、Flutter、Android 与 Java 工程。"
                textSize = 11.5f
                setTextColor(Material3Tokens.OnSurfaceVariant)
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }
        val kind = projectKind(project)
        buildHost.addView(TextView(context).apply {
            text = "${project.name} · ${kindLabel(kind)}"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        buildHost.addView(TextView(context).apply {
            text = "构建输出与错误会显示在“输出”标签；命令沿用 IDE 终端与 Ubuntu 工具链。"
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(3), 0, dp(8))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val default = defaultTarget(kind)
        val targets = listOf("kotlin" to "Kotlin", "java" to "Java", "android" to "Android APK", "flutter-web" to "Flutter Web", "flutter-apk" to "Flutter APK")
        targets.forEach { (target, label) ->
            row.addView(compactButton(label, target == default) { runBuildTarget(target) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(6) })
        }
        val rowScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        buildHost.addView(rowScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))

        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        tools.addView(compactButton("SDK 与构建", false) { sdkMenu() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(6) })
        tools.addView(compactButton("运行 Web", false) { web(false) }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)).apply { marginEnd = dp(6) })
        tools.addView(compactButton("安装 APK", false) { installApk() }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
        buildHost.addView(tools, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
        selectBottomTab(1)
        setBottomExpanded(true)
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
            "flutter" -> MaterialAlertDialogBuilder(context)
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

    // ---------------------------------------------------------------------
    // Drawer
    // ---------------------------------------------------------------------

    private fun buildDrawer() {
        drawer.orientation = LinearLayout.VERTICAL
        drawer.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, dp(18), Material3Tokens.OutlineVariant, 1)
        drawer.setPadding(dp(12), dp(10), dp(12), dp(10))
        drawer.elevation = dp(16).toFloat()

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "工程"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurfaceVariant)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(iconButton(R.drawable.ic_close_24, "关闭工程面板") { closeDrawer() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        drawer.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))

        drawerTitle.apply {
            text = "工程"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        drawer.addView(drawerTitle, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        drawerMeta.apply {
            text = "选择或新建一个工程"
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(3), 0, dp(8))
        }
        drawer.addView(drawerMeta, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(iconButton(R.drawable.ic_add_24, "新建文件") { newFile() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        actions.addView(iconButton(R.drawable.ic_folder_add_24, "新建目录") { newFolder() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        actions.addView(iconButton(R.drawable.ic_refresh_24, "刷新工程") {
            refreshTree()
            refreshRecent()
            status.text = "已刷新工程"
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        drawer.addView(actions, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
        drawer.addView(divider(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))

        drawerTree.orientation = LinearLayout.VERTICAL
        drawerTree.setPadding(0, dp(4), 0, dp(4))
        val treeScroll = ScrollView(context).apply { addView(drawerTree) }
        drawer.addView(treeScroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        drawer.addView(divider(), LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))

        val agent = pillButton("在 hegimi 中打开工程", false, R.drawable.ic_auto_awesome_24) { openAgent() }
        drawer.addView(agent, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) })
        val sdk = pillButton("SDK 与构建", false, R.drawable.ic_build_24) { sdkMenu() }
        drawer.addView(sdk, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(6) })
    }

    private fun refreshTree() {
        drawerTree.removeAllViews()
        val project = projectRoot
        if (project == null) {
            drawerTitle.text = "工程"
            drawerMeta.text = "选择或新建一个工程"
            val projects = workspace.root.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase() }
            if (projects.isEmpty()) {
                drawerTree.addView(TextView(context).apply {
                    text = "还没有工程。\n使用顶部“新建工程”创建 Kotlin 或 Flutter 工程。"
                    textSize = 11.5f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    setPadding(dp(10), dp(14), dp(10), dp(14))
                }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            } else {
                projects.forEach { addProjectRow(it) }
            }
            return
        }
        drawerTitle.text = project.name
        drawerMeta.text = "${kindLabel(projectKind(project))} · ${project.relativeTo(workspace.root).path}"
        addTreeRows(project, 0)
    }

    private fun addProjectRow(project: File) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(6), 0)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(10))
            setOnClickListener { openProject(project) }
        }
        row.addView(treeIcon(R.drawable.ic_folder_24, 18), LinearLayout.LayoutParams(dp(20), dp(20)))
        row.addView(TextView(context).apply {
            text = project.name
            textSize = 12f
            setTextColor(Material3Tokens.OnSurface)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        row.addView(kindChip(projectKind(project)), LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        drawerTree.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
    }

    private fun addTreeRows(dir: File, depth: Int) {
        if (depth > 8) return
        dir.listFiles().orEmpty()
            .filter { it.name != "build" && it.name != ".gradle" && it.name != ".dart_tool" && !it.name.startsWith(".") }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .forEach { file ->
                val expanded = file.isDirectory && expandedDirs.contains(file.absolutePath)
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6) + depth * dp(12), 0, dp(6), 0)
                    background = Material3Tokens.ripple(Color.TRANSPARENT, dp(10))
                    setOnClickListener {
                        if (file.isDirectory) {
                            if (expanded) expandedDirs.remove(file.absolutePath) else expandedDirs.add(file.absolutePath)
                            refreshTree()
                        } else {
                            openFile(file)
                        }
                    }
                }
                if (file.isDirectory) {
                    row.addView(smallIcon(R.drawable.ic_chevron_right_24, if (expanded) "收起" else "展开", 14, if (expanded) 90f else 0f),
                        LinearLayout.LayoutParams(dp(16), dp(16)))
                } else {
                    row.addView(View(context), LinearLayout.LayoutParams(dp(16), dp(1)))
                }
                row.addView(treeIcon(if (file.isDirectory) R.drawable.ic_folder_24 else fileIcon(file), 18),
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(2) })
                row.addView(TextView(context).apply {
                    text = file.name
                    textSize = 11.5f
                    setTextColor(if (file == current) Material3Tokens.Primary else Material3Tokens.OnSurface)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(7) })
                drawerTree.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
                if (file.isDirectory && expanded) addTreeRows(file, depth + 1)
            }
    }

    private fun fileIcon(file: File): Int = when (file.extension.lowercase()) {
        "apk" -> R.drawable.ic_archive_24
        "png", "jpg", "jpeg", "webp" -> R.drawable.ic_desktop_file_image_24
        "mp4", "mkv", "webm" -> R.drawable.ic_desktop_file_video_24
        else -> R.drawable.ic_desktop_file_24
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        refreshTree()
        val wide = width >= dp(720)
        val drawerWidth = if (width > 0) min(dp(280), (width * 0.84f).toInt()) else dp(280)
        (drawer.layoutParams as? LayoutParams)?.let {
            it.width = drawerWidth.coerceAtLeast(dp(240))
            it.marginStart = if (wide) dp(48) else 0
            drawer.layoutParams = it
        }
        if (wide) {
            scrim.visibility = View.GONE
        } else {
            scrim.visibility = View.VISIBLE
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(210).setInterpolator(MotionTokens.EaseOut).start()
        }
        drawer.visibility = View.VISIBLE
        drawer.translationX = -drawerWidth.toFloat()
        drawer.animate().translationX(0f).setDuration(210).setInterpolator(MotionTokens.EaseOut).start()
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawer.animate().translationX(-drawer.width.toFloat()).setDuration(160).setInterpolator(MotionTokens.EaseOut)
            .withEndAction { if (!drawerOpen) drawer.visibility = View.GONE }.start()
        scrim.animate().alpha(0f).setDuration(160).setInterpolator(MotionTokens.EaseOut)
            .withEndAction { scrim.visibility = View.GONE }.start()
    }

    private fun toggleDrawer() {
        if (drawerOpen) closeDrawer() else openDrawer()
    }

    // ---------------------------------------------------------------------
    // Menus and existing IDE actions
    // ---------------------------------------------------------------------

    private fun projectMenu() {
        val actions = arrayOf("新建工程", "打开工程", "新建文件", "新建目录", "返回上级", "刷新", "工程面板", "在 hegimi 中打开")
        MaterialAlertDialogBuilder(context).setTitle("工程").setItems(actions) { _, which ->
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
        val actions = arrayOf("保存", "补全", "检查当前文件", "运行 Web", "安装 Web 应用", "安装选中的 APK", "SDK 与构建", "构建与输出", "在 hegimi 中打开", "权限与授权", "工程操作")
        MaterialAlertDialogBuilder(context).setTitle("IDE 操作").setItems(actions) { _, which ->
            when (which) {
                0 -> save()
                1 -> complete()
                2 -> diagnose()
                3 -> web(false)
                4 -> web(true)
                5 -> installApk()
                6 -> sdkMenu()
                7 -> {
                    selectBottomTab(0)
                    setBottomExpanded(true)
                }
                8 -> openAgent()
                9 -> permissionMenu()
                10 -> projectMenu()
            }
        }.show()
    }

    private fun searchFiles() {
        val project = projectRoot ?: run { status.text = "请先打开项目"; return }
        prompt("搜索文件名") { query ->
            val files = project.walkTopDown().maxDepth(12)
                .onEnter { it.name !in setOf("build", ".gradle", ".dart_tool") }
                .filter { it.isFile && it.name.contains(query, ignoreCase = true) }.take(100).toList()
            if (files.isEmpty()) { status.text = "未找到文件"; return@prompt }
            MaterialAlertDialogBuilder(context).setTitle("搜索结果")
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
                    else MaterialAlertDialogBuilder(context).setTitle("补全（工程声明与关键字）").setItems(words.toTypedArray()) { _, index ->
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
        selectBottomTab(1)
        setBottomExpanded(true)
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
        MaterialAlertDialogBuilder(context).setTitle("安装 ${info.packageName}")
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
        MaterialAlertDialogBuilder(context).setTitle("SDK 与构建").setItems(choices) { _, i ->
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
                15 -> MaterialAlertDialogBuilder(context).setTitle("Android SDK 许可")
                    .setMessage("此操作会接受 sdkmanager 展示的 Android SDK 组件许可。许可内容见 https://developer.android.com/studio/terms。确认后才继续。")
                    .setPositiveButton("同意并继续") { _, _ -> background("正在接受许可…") { workspace.execute(listOf("sdk", "accept-licenses")) } }
                    .setNegativeButton("取消", null).show()
                16 -> background("正在安装 Android 平台与构建工具…") { workspace.execute(listOf("sdk", "install", "ubuntu-platform")) }
                17 -> {
                    val project = projectRoot?.relativeTo(workspace.root)?.path ?: directory.relativeTo(workspace.root).path
                    MaterialAlertDialogBuilder(context).setTitle("构建目标").setItems(arrayOf("Java", "Kotlin", "Android APK", "Flutter Web", "Flutter Android APK")) targetListener@ { _, target ->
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
        MaterialAlertDialogBuilder(context).setTitle("应用权限与授权")
            .setMessage("安装的 APK 必须自行声明并向系统或相应服务申请权限。主应用已有授权不会自动转授；ADB、无线调试、Shizuku 和 Root 取决于设备与用户授权。Web 应用运行在主应用内，只能使用宿主明确开放的能力。选择入口查看或配置：")
            .setPositiveButton("选择授权入口") { _, _ ->
                MaterialAlertDialogBuilder(context).setTitle("授权入口").setItems(names) { _, i -> onOpenPermissionSettings(keys[i]) }.setNegativeButton("关闭", null).show()
            }.setNegativeButton("关闭", null).show()
    }

    private fun openAgent() {
        val project = projectRoot
        val path = project?.relativeTo(workspace.root)?.path?.takeIf { it != "." }.orEmpty()
        onOpenAgent(path, project?.let { kindLabel(projectKind(it)) }.orEmpty())
        status.text = if (path.isEmpty()) "已打开 hegimi" else "已在 hegimi 新建项目草稿：$path"
    }

    private fun showOutput(title: String, output: String) {
        MaterialAlertDialogBuilder(context).setTitle(title).setMessage(output).setPositiveButton("关闭", null).show()
    }

    private fun prompt(label: String, action: (String) -> Unit) {
        val input = EditText(context).apply {
            hint = label
            setSingleLine(true)
        }
        MaterialAlertDialogBuilder(context).setTitle(label).setView(input).setPositiveButton("确定") { _, _ -> action(input.text.toString()) }
            .setNegativeButton("取消", null).show()
    }

    private fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            status.text = e.message ?: "操作失败"
        }
    }

    // ---------------------------------------------------------------------
    // Small view helpers
    // ---------------------------------------------------------------------

    private fun returnToProjects() {
        fun finish() {
            closeDrawer()
            projectRoot = null; directory = workspace.root; current = null; activePath = null; dirty = false
            openFiles.clear(); changing = true; editor.setText(""); changing = false; editor.isEnabled = false
            refreshRecent(); refreshTree(); updateTitle(); showWelcome()
        }
        if (dirty && current != null) {
            MaterialAlertDialogBuilder(context).setMessage("保存当前文件的修改？")
                .setPositiveButton("保存") { _, _ -> if (save()) finish() }
                .setNegativeButton("放弃修改") { _, _ -> finish() }.setNeutralButton("取消", null).show()
        } else finish()
    }

    private fun showEditor() {
        welcomeShell.visibility = View.GONE
        topBar.visibility = View.VISIBLE
        editorShell.visibility = View.VISIBLE
        bottomPanel.visibility = View.VISIBLE
    }

    private fun showWelcome() {
        welcomeShell.visibility = View.VISIBLE
        topBar.visibility = View.GONE
        editorShell.visibility = View.GONE
        bottomPanel.visibility = View.GONE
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

    private fun kindChip(kind: String) = TextView(context).apply {
        text = kindLabel(kind)
        textSize = 9.5f
        setTextColor(Material3Tokens.OnSecondaryContainer)
        background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(7))
        setPadding(dp(6), dp(2), dp(6), dp(2))
    }

    private fun divider() = View(context).apply { setBackgroundColor(Material3Tokens.OutlineVariant) }

    private fun iconPlate(iconRes: Int, sizeDp: Int): View {
        val box = FrameLayout(context)
        box.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(10))
        box.addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        return box
    }

    private fun circleIcon(sizeDp: Int, iconRes: Int, iconDp: Int): View {
        val box = FrameLayout(context)
        box.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(sizeDp / 2))
        box.addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
        }, FrameLayout.LayoutParams(dp(iconDp), dp(iconDp), Gravity.CENTER))
        return box
    }

    private fun treeIcon(iconRes: Int, sizeDp: Int): ImageView = ImageView(context).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        val pad = dp((24 - sizeDp) / 2)
        setPadding(pad, pad, pad, pad)
    }

    private fun smallIcon(iconRes: Int, description: String, sizeDp: Int, rotation: Float = 0f, onClick: (() -> Unit)? = null): ImageButton =
        ImageButton(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            background = if (onClick != null) Material3Tokens.ripple(Color.TRANSPARENT, dp(12)) else null
            setPadding(dp(4), dp(4), dp(4), dp(4))
            contentDescription = description
            this.rotation = rotation
            if (onClick != null) setOnClickListener { onClick() }
        }

    private fun iconButton(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = ""
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(44)
            minimumHeight = dp(44)
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            cornerRadius = dp(22)
            setIconResource(iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            iconSize = dp(20)
            iconPadding = 0
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 56))
            contentDescription = description
            setOnClickListener { onClick() }
        }

    private fun pillButton(label: String, primary: Boolean, iconRes: Int = 0, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(44)
            minimumHeight = dp(44)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(16), 0, dp(16), 0)
            cornerRadius = dp(22)
            if (iconRes != 0) {
                setIconResource(iconRes)
                iconSize = dp(18)
                iconPadding = dp(8)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconTint = ColorStateList.valueOf(if (primary) Material3Tokens.OnPrimary else Material3Tokens.Primary)
            }
            backgroundTintList = ColorStateList.valueOf(if (primary) Material3Tokens.Primary else Color.TRANSPARENT)
            setTextColor(if (primary) Material3Tokens.OnPrimary else Material3Tokens.OnSurface)
            strokeWidth = if (primary) 0 else dp(1)
            strokeColor = ColorStateList.valueOf(Material3Tokens.OutlineVariant)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 56))
            setOnClickListener { onClick() }
        }

    private fun compactButton(label: String, primary: Boolean, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(34)
            minimumHeight = dp(34)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(12), 0, dp(12), 0)
            cornerRadius = dp(17)
            backgroundTintList = ColorStateList.valueOf(if (primary) Material3Tokens.Primary else Color.TRANSPARENT)
            setTextColor(if (primary) Material3Tokens.OnPrimary else Material3Tokens.OnSurface)
            strokeWidth = if (primary) 0 else dp(1)
            strokeColor = ColorStateList.valueOf(Material3Tokens.OutlineVariant)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 56))
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
