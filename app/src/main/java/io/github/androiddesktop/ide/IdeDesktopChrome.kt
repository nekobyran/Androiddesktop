package io.github.androiddesktop.ide

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File

/**
 * Geometry references from microsoft/vscode 7d842fb85a0275a4a8e4d7e040d2625abbf7f084
 * under src/vs/workbench/browser/parts: activitybar/activitybarPart.ts,
 * editor/editorTabsControl.ts and editor/media/multieditortabscontrol.css.
 */
internal class IdeActivityBar(
    context: Context,
    explorer: () -> Unit,
    search: () -> Unit,
    panel: (Int) -> Unit,
    agent: () -> Unit,
    sdk: () -> Unit,
) : ScrollView(context) {
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val indicators = mutableListOf<View>()

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(column, LayoutParams(-1, -2))
        action(R.drawable.ic_folder_open_24, "资源管理器", explorer)
        action(R.drawable.ic_search_24, "快速打开文件", search)
        action(R.drawable.ic_build_24, "构建任务") { panel(0) }
        action(R.drawable.ic_desktop_file_description_24, "显示输出") { panel(1) }
        action(R.drawable.ic_terminal_24, "集成终端") { panel(2) }
        column.addView(View(context), LinearLayout.LayoutParams(-1, 0, 1f))
        action(R.drawable.ic_auto_awesome_24, "在 hegimi 中打开", agent)
        action(R.drawable.ic_settings_24, "SDK 与构建", sdk)
    }

    private fun action(icon: Int, label: String, click: () -> Unit) {
        val slot = FrameLayout(context)
        val button = ideIcon(icon, label, click)
        slot.addView(button, LayoutParams(-1, -1))
        val indicator = View(context)
        slot.addView(indicator, LayoutParams(ideDp(2), -1, Gravity.START))
        indicators.add(indicator)
        column.addView(slot, LinearLayout.LayoutParams(-1, ideDp(48)))
    }

    fun bind(theme: IdeDesktopTheme) {
        setBackgroundColor(theme["activityBar.background"])
        indicators.forEach { it.setBackgroundColor(theme["activityBar.activeBorder"]) }
    }

    fun select(explorer: Boolean, panel: Int?) {
        indicators.forEachIndexed { index, indicator ->
            val active = if (index == 0) explorer else panel != null && index == panel + 2
            indicator.visibility = if (active) VISIBLE else INVISIBLE
            val slot = indicator.parent as FrameLayout
            slot.getChildAt(0).isSelected = active
        }
    }
}

/** A collapsible counterpart of VS Code's OpenEditorsView, with the same 22 dp row baseline. */
internal class IdeOpenEditors(
    context: Context,
    private val openFile: (File) -> Unit,
    private val closeFile: (File) -> Unit,
) : LinearLayout(context) {
    private val title = ideLabel("", 12f, true)
    private val files = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroller = ScrollView(context)
    private val disclosure = ideIcon(R.drawable.ic_expand_more_24, "收起打开的编辑器") { toggle() }

    init {
        orientation = VERTICAL
        val heading = ideRow()
        disclosure.compactIcon(16)
        heading.addView(disclosure, LayoutParams(ideDp(28), ideDp(28)))
        heading.addView(title, LayoutParams(0, -2, 1f))
        heading.setOnClickListener { toggle() }
        heading.background = Material3Tokens.ripple(android.graphics.Color.TRANSPARENT, 0)
        addView(heading, LayoutParams(-1, -2))
        scroller.addView(files)
        addView(scroller, LayoutParams(-1, -2))
    }

    private fun MaterialButton.compactIcon(size: Int) {
        iconSize = ideDp(size)
        iconPadding = 0
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, 0)
    }

    private fun toggle() {
        val expand = scroller.visibility == GONE
        ideTransition(android.transition.TransitionSet().apply {
            addTransition(android.transition.Fade().addTarget(scroller))
            addTransition(android.transition.ChangeBounds().addTarget(this@IdeOpenEditors))
        })
        scroller.visibility = if (expand) VISIBLE else GONE
        disclosure.rotation = if (expand) 0f else -90f
        disclosure.contentDescription = if (expand) "收起打开的编辑器" else "展开打开的编辑器"
        TooltipCompat.setTooltipText(disclosure, disclosure.contentDescription)
    }

    fun bind(open: Collection<File>, current: File?, modified: Boolean, root: File) {
        title.text = "打开的编辑器 · ${open.size}"
        files.removeAllViews()
        val height = maxOf(ideDp(22), title.lineHeight + ideDp(6))
        scroller.layoutParams = LayoutParams(-1, minOf(open.size, 3) * height)
        for (file in open) {
            val selected = file == current
            val path = file.relativeTo(root).path
            val label = if (selected && modified) "•  ${file.name}" else file.name
            val row = ideRow().apply {
                isSelected = selected
                isFocusable = true
                contentDescription = "切换至 $path"
                TooltipCompat.setTooltipText(this, path)
                setOnClickListener { openFile(file) }
                DesktopCapsuleControls.installPressFeedback(this)
                setPaddingRelative(ideDp(10), 0, ideDp(4), 0)
                background = Material3Tokens.ripple(
                    if (selected) Material3Tokens.SecondaryContainer else android.graphics.Color.TRANSPARENT, 0
                )
            }
            val close = ideIcon(R.drawable.ic_close_24, "关闭 $path") { closeFile(file) }
            close.compactIcon(14)
            row.addView(close, LayoutParams(ideDp(26), -1))
            row.addView(ideLabel(label, 13f).apply {
                setTextColor(if (selected) Material3Tokens.OnSecondaryContainer else Material3Tokens.OnSurface)
            }, LayoutParams(0, -2, 1f))
            files.addView(row, LayoutParams(-1, height))
        }
    }
}

internal class IdeDesktopFileTab(
    val chip: Chip,
    theme: IdeDesktopTheme,
    path: String,
    close: () -> Unit,
) : FrameLayout(chip.context) {
    private val marker = View(context)

    init {
        val selected = chip.isChecked
        val textColor = theme[if (selected) "tab.activeForeground" else "tab.inactiveForeground"]
        val surface = theme[if (selected) "tab.activeBackground" else "tab.inactiveBackground"]
        setBackgroundColor(theme["tab.border"])
        setPaddingRelative(0, 0, ideDp(1), 0)
        chip.apply {
            setEnsureMinTouchTargetSize(false)
            chipMinHeight = ideDp(35).toFloat()
            minimumHeight = ideDp(35)
            shapeAppearanceModel = shapeAppearanceModel.withCornerSize(0f)
            chipStrokeWidth = 0f
            chipStartPadding = ideDp(10).toFloat()
            chipEndPadding = ideDp(8).toFloat()
            closeIconSize = ideDp(16).toFloat()
            closeIconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            chipIconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            chipBackgroundColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_hovered), intArrayOf()),
                intArrayOf(theme["tab.hoverBackground"], surface),
            )
            textSize = 13f
            setTextColor(textColor)
            TooltipCompat.setTooltipText(this, path)
            setOnGenericMotionListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                    event.actionButton == MotionEvent.BUTTON_TERTIARY) {
                    close()
                    true
                } else false
            }
        }
        addView(chip, LayoutParams(-2, -2))
        marker.setBackgroundColor(theme["tab.activeBorderTop"])
        marker.visibility = if (selected) VISIBLE else GONE
        addView(marker, LayoutParams(-1, ideDp(1), Gravity.TOP))
    }

    fun markModified(modified: Boolean) {
        marker.layoutParams = LayoutParams(-1, ideDp(if (modified) 2 else 1), Gravity.TOP)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // A horizontal scroll container initially measures the tab with an unbounded width.
        if (marker.visibility == VISIBLE) {
            marker.measure(
                MeasureSpec.makeMeasureSpec(chip.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(marker.layoutParams.height, MeasureSpec.EXACTLY),
            )
        }
    }
}
