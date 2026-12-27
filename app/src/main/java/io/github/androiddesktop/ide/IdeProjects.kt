package io.github.androiddesktop.ide

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.transition.platform.MaterialFadeThrough
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class IdeTemplate(
    val id: String,
    val label: String,
    val meta: String,
    val detail: String,
    val iconRes: Int,
    val defaultName: String,
)

internal class IdeProjects(
    context: Context,
    private val templates: List<IdeTemplate>,
    private val kind: (File) -> String,
    private val onOpen: (File) -> Unit,
    private val onConfigure: (IdeTemplate) -> Unit,
    onRefresh: () -> Unit,
    onBrowse: () -> Unit,
    onNew: () -> Unit,
    onTerminal: () -> Unit,
    onAgent: () -> Unit,
    onSdk: () -> Unit,
) : LinearLayout(context) {
    private val rail = ScrollView(context)
    private val column = LinearLayout(context).apply { orientation = VERTICAL }
    private val quickTitle = ideLabel("快速创建", 16f, true)
    private val strip = HorizontalScrollView(context)
    private val searchBox = ideSearch("搜索项目") {
        query = it.trim()
        renderRecent()
    }
    private var mobile = false
    private val page = LinearLayout(context)
    private val heading = ideRow()
    private val tools = ideRow()
    private val actions = ideRow()
    private val shortcuts = ideRow()
    private val recentTitle = ideLabel("最近项目", 16f, true)
    private val recent = LinearLayout(context)
    private val date = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    private var projects = emptyList<File>()
    private var query = ""

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val sidebar = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(ideDp(14), ideDp(28), ideDp(14), ideDp(20))
            addView(ideLabel("Android IDE", 20f, true).apply {
                setPaddingRelative(ideDp(12), 0, 0, ideDp(24))
            })
        }
        rail.setBackgroundColor(Material3Tokens.SurfaceContainerLow)
        rail.addView(sidebar)
        addView(rail, LayoutParams(ideDp(220), -1))

        val scroll = ScrollView(context).apply { isFillViewport = true }
        page.orientation = VERTICAL
        scroll.addView(page)
        column.addView(scroll, LayoutParams(-1, 0, 1f))
        addView(column, LayoutParams(0, -1, 1f))

        fun destination(title: String, icon: Int, selected: Boolean = false, action: () -> Unit) {
            val button = if (selected) io.github.androiddesktop.BuiltinMaterialActions.tonal(context)
                else io.github.androiddesktop.BuiltinMaterialActions.text(context)
            button.apply {
                text = title
                isSelected = selected
                isAllCaps = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setIconResource(icon)
                iconPadding = ideDp(14)
                minimumHeight = ideDp(52)
                setPaddingRelative(ideDp(16), ideDp(10), ideDp(12), ideDp(10))
                setOnClickListener { action() }
                DesktopCapsuleControls.installPressFeedback(this)
            }
            sidebar.addView(button, LayoutParams(-1, -2).apply { bottomMargin = ideDp(4) })
            if (!selected) tools.addView(ideIcon(icon, title, action), LayoutParams(ideDp(48), ideDp(48)))
        }
        destination("项目", R.drawable.ic_folder_open_24, true) {
            scroll.smoothScrollTo(0, 0)
            onRefresh()
        }
        destination("终端", R.drawable.ic_terminal_24, action = onTerminal)
        destination("SDK 与构建", R.drawable.ic_build_24, action = onSdk)
        destination("hegimi", R.drawable.ic_auto_awesome_24, action = onAgent)

        val title = ideRow()
        title.addView(ideLabel("你的项目", 25f, true).apply { maxLines = 2 }, LayoutParams(0, -2, 1f))
        title.addView(tools, LayoutParams(-2, -2))
        heading.addView(title, LayoutParams(0, -2, 1f))
        actions.addView(ideAction("打开项目", R.drawable.ic_folder_open_24, click = onBrowse))
        actions.addView(ideAction("新建项目", R.drawable.ic_add_24, true, onNew))
        heading.addView(actions, LayoutParams(-2, -2))
        page.addView(heading, LayoutParams(-1, -2))

        page.addView(quickTitle, sectionParams())
        strip.apply {
            isHorizontalScrollBarEnabled = false
            addView(shortcuts)
        }
        listOf("android", "kotlin", "flutter").forEach { id ->
            val template = templates.first { it.id == id }
            shortcuts.addView(templateCard(template))
        }
        page.addView(strip, LayoutParams(-1, -2).apply { topMargin = ideDp(8) })
        page.addView(searchBox, sectionParams())
        page.addView(recentTitle, sectionParams())
        recent.orientation = VERTICAL
        recent.background = Material3Tokens.surface(Material3Tokens.SurfaceContainerLow, ideDp(20))
        page.addView(recent, LayoutParams(-1, -2).apply { topMargin = ideDp(10) })
    }

    private fun sectionParams() = LayoutParams(-1, -2).apply { topMargin = ideDp(20) }

    fun setMobile(enabled: Boolean) {
        if (mobile == enabled) return
        mobile = enabled
        (actions.parent as ViewGroup).removeView(actions)
        if (mobile) {
            page.bringChildToFront(quickTitle)
            page.bringChildToFront(strip)
            column.addView(actions, LayoutParams(-1, -2))
            actions.setBackgroundColor(Material3Tokens.SurfaceContainer)
        } else {
            page.bringChildToFront(searchBox)
            page.bringChildToFront(recentTitle)
            page.bringChildToFront(recent)
            heading.addView(actions, LayoutParams(-2, -2))
            actions.background = null
        }
        requestLayout()
    }

    fun clearSearch(): Boolean {
        val input = searchBox.editText ?: return false
        if (input.text.isEmpty()) return false
        input.text.clear()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val windowWidth = MeasureSpec.getSize(widthMeasureSpec)
        val scale = resources.configuration.fontScale.coerceAtLeast(1f)
        val showRail = !mobile && windowWidth >= ideDp(720) * scale
        rail.visibility = if (showRail) VISIBLE else GONE
        val sideWidth = if (showRail) (ideDp(220) * scale).toInt() else 0
        rail.layoutParams.width = sideWidth
        val inset = when {
            mobile -> maxOf(ideDp(16), (windowWidth - ideDp(640)) / 2)
            showRail -> maxOf(ideDp(32), (windowWidth - sideWidth - ideDp(960)) / 2)
            windowWidth >= ideDp(400) -> ideDp(24)
            else -> ideDp(14)
        }
        page.setPadding(inset, ideDp(if (showRail) 28 else 14), inset, ideDp(24))
        val usable = windowWidth - sideWidth - inset * 2
        val inline = showRail && usable >= ideDp(500) * scale
        heading.orientation = if (inline) HORIZONTAL else VERTICAL
        (heading.getChildAt(0).layoutParams as LayoutParams).apply {
            width = if (inline) 0 else LayoutParams.MATCH_PARENT
            weight = if (inline) 1f else 0f
        }
        tools.visibility = if (showRail) GONE else VISIBLE
        val wrapTools = !showRail && usable < ideDp(150) * scale + ideDp(144)
        val title = heading.getChildAt(0) as LinearLayout
        title.orientation = if (wrapTools) VERTICAL else HORIZONTAL
        (title.getChildAt(0).layoutParams as LayoutParams).apply {
            width = if (wrapTools) LayoutParams.MATCH_PARENT else 0
            weight = if (wrapTools) 0f else 1f
        }
        val stack = usable < ideDp(320) * scale
        val x = if (mobile) inset else 0
        val y = if (mobile) ideDp(8) else 0
        actions.setPadding(x, y, x, y)
        actions.orientation = if (stack) VERTICAL else HORIZONTAL
        (actions.layoutParams as LayoutParams).apply {
            width = if (inline) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT
            topMargin = if (inline || mobile) 0 else ideDp(8)
        }
        for (i in 0 until actions.childCount) {
            (actions.getChildAt(i).layoutParams as LayoutParams).apply {
                width = when {
                    inline -> LayoutParams.WRAP_CONTENT
                    stack -> LayoutParams.MATCH_PARENT
                    else -> 0
                }
                weight = if (inline || stack) 0f else 1f
                marginStart = if (i == 1 && !stack) ideDp(10) else 0
                topMargin = if (i == 1 && stack) ideDp(4) else 0
            }
        }
        val tileWidth = maxOf((ideDp(164) * scale).toInt(), (usable - ideDp(24)) / 3)
        for (i in 0 until shortcuts.childCount) {
            (shortcuts.getChildAt(i).layoutParams as LayoutParams).apply {
                width = tileWidth
                leftMargin = 0
                rightMargin = if (i == shortcuts.childCount - 1) 0 else ideDp(12)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun templateCard(template: IdeTemplate): View {
        val card = LayoutInflater.from(context)
            .inflate(R.layout.ide_ui_template, shortcuts, false) as MaterialCardView
        val (surface, foreground) = when (template.id) {
            "android" -> Material3Tokens.PrimaryContainer to Material3Tokens.OnPrimaryContainer
            "kotlin" -> Material3Tokens.SecondaryContainer to Material3Tokens.OnSecondaryContainer
            else -> Material3Tokens.TertiaryContainer to Material3Tokens.OnTertiaryContainer
        }
        card.isCheckable = false
        card.setCardBackgroundColor(surface)
        card.strokeWidth = 0
        card.cardElevation = 0f
        card.radius = ideDp(20).toFloat()
        card.findViewById<TextView>(R.id.cat_searchbar_recycler_title).apply {
            text = template.label
            setTextColor(foreground)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = 17f
        }
        card.findViewById<TextView>(R.id.cat_searchbar_recycler_subtitle).apply {
            text = template.meta
            setTextColor(foreground)
            setPaddingRelative(0, 0, ideDp(8), 0)
            textSize = 12f
        }
        card.addView(ImageView(context).apply {
            setImageResource(template.iconRes)
            imageTintList = ColorStateList.valueOf(foreground)
        }, FrameLayout.LayoutParams(ideDp(28), ideDp(28), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = ideDp(12)
            bottomMargin = ideDp(14)
        })
        card.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_add_24)
            imageTintList = ColorStateList.valueOf(foreground)
        }, FrameLayout.LayoutParams(ideDp(22), ideDp(22), Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = ideDp(14)
            bottomMargin = ideDp(16)
        })
        card.setOnClickListener { onConfigure(template) }
        DesktopCapsuleControls.installPressFeedback(card)
        return card
    }

    fun bindProjects(files: List<File>) {
        projects = files
        renderRecent()
    }

    private fun renderRecent() {
        val matches = projects.filter { it.name.contains(query, ignoreCase = true) }
        recentTitle.text = if (query.isEmpty()) "最近项目" else "搜索结果 · ${matches.size}"
        recent.removeAllViews()
        if (matches.isEmpty()) {
            val label = if (query.isEmpty()) "还没有项目，选择模板开始。" else "没有匹配的项目"
            recent.addView(ideLabel(label, 14f).apply {
                maxLines = Int.MAX_VALUE
                setPadding(ideDp(16), ideDp(20), ideDp(16), ideDp(20))
            })
        }
        val visible = if (query.isEmpty()) matches.take(6) else matches
        for (project in visible) {
            val id = kind(project)
            val template = templates.first { it.id == id }
            val type = if (template.id == "empty") "工程" else template.label
            val info = "$type  ·  ${date.format(Date(project.lastModified()))}"
            recent.addView(recent.ideProjectRow(project.name, info, template.iconRes) { onOpen(project) })
        }
    }
}

private fun ViewGroup.ideProjectRow(title: String, detail: String, iconRes: Int, click: () -> Unit): View {
    val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    labels.addView(ideLabel(title, 16f, true).apply {
        setPaddingRelative(0, ideDp(16), ideDp(16), 0)
    }, LinearLayout.LayoutParams(-1, -2))
    labels.addView(ideLabel(detail, 13f).apply {
        maxLines = Int.MAX_VALUE
        setPaddingRelative(0, 0, ideDp(16), ideDp(12))
    }, LinearLayout.LayoutParams(-1, -2))
    return ideRow().apply {
        gravity = Gravity.TOP or Gravity.START
        minimumHeight = ideDp(64)
        background = Material3Tokens.ripple(Color.TRANSPARENT, ideDp(16))
        addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            val inset = ideDp(16)
            setPadding(inset, inset, inset, inset)
        }, LinearLayout.LayoutParams(-2, -2))
        addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        isFocusable = true
        setOnClickListener { click() }
        DesktopCapsuleControls.installPressFeedback(this)
    }
}

internal class IdeTemplateChooser(
    context: Context,
    private val templates: List<IdeTemplate>,
    private val choose: (IdeTemplate) -> Unit,
    close: () -> Unit,
) : LinearLayout(context) {
    private val results = LinearLayout(context)
    private val scroller = ScrollView(context)
    private val categories = listOf("全部", "Android", "Flutter", "其他")
    private var category = 0
    private var query = ""

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.Surface)
        val title = ideRow()
        title.addView(ideIcon(R.drawable.ic_browser_back_24, "返回") { close() }, LayoutParams(ideDp(48), ideDp(48)))
        title.addView(ideLabel("选择项目模板", 20f, true), LayoutParams(0, -2, 1f))
        addView(title, LayoutParams(-1, -2))
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        content.addView(ideSearch("搜索模板") {
            query = it.trim()
            render()
        }, LayoutParams(-1, -2).apply { topMargin = ideDp(10) })
        val filters = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        categories.forEachIndexed { index, label ->
            filters.addView(filters.ideChoice(label).apply {
                isChecked = index == 0
                setOnClickListener {
                    if (index != category) {
                        category = index
                        results.ideTransition(MaterialFadeThrough())
                        render()
                    }
                }
            })
        }
        content.addView(filters, LayoutParams(-1, -2).apply { topMargin = ideDp(12) })
        results.orientation = VERTICAL
        content.addView(results, LayoutParams(-1, -2))
        scroller.addView(content)
        addView(scroller, LayoutParams(-1, 0, 1f))
        render()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inset = maxOf(ideDp(12), (MeasureSpec.getSize(widthMeasureSpec) - ideDp(640)) / 2)
        setPadding(inset, ideDp(10), inset, ideDp(12))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun render() {
        results.removeAllViews()
        templates.filter { template ->
            val group = when (template.id) {
                "android" -> 1
                "flutter" -> 2
                else -> 3
            }
            (category == 0 || category == group) &&
                listOf(template.label, template.meta, template.detail).any { it.contains(query, true) }
        }.forEach { template ->
            val detail = "${template.meta}\n${template.detail}"
            results.addView(results.ideProjectRow(template.label, detail, template.iconRes) { choose(template) })
        }
        if (results.childCount == 0) results.addView(ideLabel("没有匹配的模板", 15f))
    }
}
