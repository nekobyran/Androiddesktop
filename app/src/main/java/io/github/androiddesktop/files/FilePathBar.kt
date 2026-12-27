package io.github.androiddesktop.files

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.google.android.material.textfield.TextInputEditText
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.File

/** Files-style path entry leaves the mounted DocumentsUI trail intact. */
internal class FilePathBar(
    context: Context,
    controller: AndroidFileManagerController,
    private val navigate: (String) -> Unit,
) : FrameLayout(context) {
    private var mobile = false
    private var directory = ""
    private val breadcrumbs = DirectoryTrail(context, controller, navigate) { beginEditing(touch = true) }
    private var address: TextInputEditText? = null

    init {
        addView(breadcrumbs, LayoutParams(-1, -1))
    }

    fun show(path: String) {
        if (directory != path) cancelEditing()
        directory = path
        breadcrumbs.show(path)
    }

    fun setMobileLayout(mobile: Boolean) {
        this.mobile = mobile
        if (mobile) cancelEditing()
        breadcrumbs.setMobileLayout(mobile)
    }

    fun beginEditing(touch: Boolean = false): Boolean {
        if (mobile || visibility != VISIBLE) return false
        val input = address ?: createAddress().also {
            address = it
            addView(it, LayoutParams(-1, -1))
        }
        breadcrumbs.visibility = GONE
        input.visibility = VISIBLE
        input.setText(directory)
        input.requestFocus()
        input.selectAll()
        if (touch) context.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        return true
    }

    fun cancelEditing(): Boolean {
        val input = address ?: return false
        if (input.visibility != VISIBLE) return false
        input.visibility = GONE
        input.error = null
        breadcrumbs.visibility = VISIBLE
        return true
    }

    private fun createAddress() = TextInputEditText(context).apply {
        contentDescription = context.getString(R.string.files_nav_address)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO
        setSingleLine()
        minHeight = 0
        gravity = Gravity.CENTER_VERTICAL
        textSize = 14f
        setTextColor(Material3Tokens.OnSurface)
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, 4)
        val inset = resources.getDimensionPixelSize(R.dimen.files_nav_padding) * 2
        setPaddingRelative(inset, 0, inset, 0)
        setOnFocusChangeListener { _, focused -> if (!focused) cancelEditing() }
        setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (action != EditorInfo.IME_ACTION_GO && !enter) return@setOnEditorActionListener false
            if (event?.action == KeyEvent.ACTION_UP) return@setOnEditorActionListener true
            val file = File(text.toString())
            if (!file.isAbsolute) {
                error = context.getString(R.string.files_nav_absolute_path)
                return@setOnEditorActionListener true
            }
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
            cancelEditing()
            navigate(file.normalize().path)
            true
        }
    }
}

/** DocumentsUI breadcrumbs within a single managed window. Never offer ancestors outside a root. */
private class DirectoryTrail(
    context: Context,
    private val controller: AndroidFileManagerController,
    private val navigate: (String) -> Unit,
    private val edit: () -> Unit,
) : HorizontalScrollView(context) {
    private val trail = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
    }
    private var displayedPath: String? = null
    private var segmentMinWidth = 0

    fun setMobileLayout(mobile: Boolean) {
        trail.isClickable = !mobile
        val minimum = if (mobile) resources.getDimensionPixelSize(R.dimen.files_ui_breadcrumb_height) else 0
        if (segmentMinWidth == minimum) return
        segmentMinWidth = minimum
        for (index in 0 until trail.childCount) {
            (trail.getChildAt(index) as? TextView)?.minWidth = minimum
        }
    }

    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        trail.setOnClickListener { edit() }
        addView(trail, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    fun show(path: String) {
        if (displayedPath == path) return
        displayedPath = path
        trail.removeAllViews()
        val roots = listOf(
            controller.trashRoot.path to "回收站",
            controller.documentsRoot.path to "应用文档",
            controller.sharedRoot.path to "此电脑",
            controller.aswDriveRoot.path to "ASW C 盘",
        )
        val root = roots.firstOrNull { (base, _) -> path == base || path.startsWith(base + File.separator) }
        if (root == null) {
            addSegment(File(path).name.ifBlank { path }, path, true)
        } else {
            var current = root.first
            addSegment(root.second, current, current == path)
            for (part in path.removePrefix(current).split(File.separatorChar)) {
                if (part.isEmpty()) continue
                current = File(current, part).path
                val arrow = resources.getDimensionPixelSize(R.dimen.files_ui_breadcrumb_item_arrow_size)
                trail.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_chevron_right_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(arrow, arrow))
                addSegment(part, current, current == path)
            }
        }
        requestLayout()
    }

    private fun addSegment(name: String, target: String, current: Boolean) {
        val label = LayoutInflater.from(context).inflate(R.layout.files_ui_breadcrumb_path_item, trail, false) as TextView
        if (android.os.Build.VERSION.SDK_INT < 26) {
            val x = resources.getDimensionPixelSize(R.dimen.breadcrumb_item_padding_horizontal)
            val y = resources.getDimensionPixelSize(R.dimen.breadcrumb_item_padding_vertical)
            label.setPaddingRelative(x, y, x, y)
        }
        label.text = name
        label.minWidth = segmentMinWidth
        label.setTextColor(if (current) Material3Tokens.Primary else Material3Tokens.OnSurfaceVariant)
        label.minimumHeight = resources.getDimensionPixelSize(R.dimen.files_ui_breadcrumb_height)
        TooltipCompat.setTooltipText(label, name)
        if (current) {
            label.contentDescription = "androiddesktop-files-current-path"
            label.typeface = Typeface.DEFAULT_BOLD
        } else {
            label.isFocusable = true
            label.setOnClickListener { navigate(target) }
        }
        trail.addView(label)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val newTrail = trail.isLayoutRequested
        super.onLayout(changed, left, top, right, bottom)
        if (changed || newTrail) {
            scrollTo(if (layoutDirection == View.LAYOUT_DIRECTION_RTL) 0 else (trail.width - width).coerceAtLeast(0), 0)
        }
    }
}
