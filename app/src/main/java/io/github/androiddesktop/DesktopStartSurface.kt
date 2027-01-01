package io.github.androiddesktop

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import eightbitlab.com.blurview.CroppedBlurView
import io.github.androiddesktop.files.AndroidFileManagerController.FileEntry
import io.github.androiddesktop.files.FileTabTransfer

/** Metrology's 48 dp rail, 280 dp alphabetical list and independent six-cell tile group. */
internal class DesktopStartSurface(private val host: MainActivity.DesktopHost) : FrameLayout(host.hostActivity) {
    private fun dp(n: Int) = host.dp(n)
    private val rail = LinearLayout(context)
    private val catalog = ListView(context)
    private val tiles = ScrollView(context)
    private val searchPage = LinearLayout(context)
    private val field = EditText(context)
    private val matches = ListView(context)
    private val apps = Rows()
    private val results = Rows()
    private var entries = emptyList<DesktopApp>()
    private var duplicateLabels = emptySet<String>()
    private var ticket = 0
    private var pending: Runnable? = null
    private var narrow = false
    private var showList = false
    private var searching = false
    private var keyboardInset = 0
    val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        val style = host.customization.surfaces
        val look = regionLook(SurfaceArea.Start, host.customization)
        val blur = style.blurEnabled && look.blur && look.image == null
        val surface = Material3Tokens.SurfaceContainerHigh
        val border = ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 35)
        background = if (look.image != null) wallpaperLayer(look, surface, style.blurEnabled && look.blur, dp(12))
            else Material3Tokens.surface(if (blur) Color.TRANSPARENT else surface, dp(12), border, 1)
        clipToOutline = true
        elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
        visibility = GONE
        isClickable = true
        if (blur) {
            val target = if (style.wallpaperOnly) host.shellLayoutState.wallpaperBlurTarget else host.desktopBlurTarget
            addView(CroppedBlurView(context).apply {
                val radius = dp(look.radiusDp).toFloat()
                setupWith(target, 1f, false).setOverlayColor(ColorUtils.setAlphaComponent(surface, style.alpha(66)))
                    .setBlurRadius(if (android.os.Build.VERSION.SDK_INT < 31) minOf(25f, radius) else radius)
            }, LayoutParams(-1, -1))
        }
        rail.orientation = LinearLayout.VERTICAL
        rail.gravity = Gravity.CENTER_HORIZONTAL
        rail.setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 10))
        fun button(icon: Int, label: String, click: (View) -> Unit) {
            val v = BuiltinMaterialActions.icon(context, icon, context.desktopText(label))
            v.iconSize = dp(20)
            v.setOnClickListener(click)
            rail.addView(v, LinearLayout.LayoutParams(dp(44), dp(44)))
        }
        button(R.drawable.ic_menu_24, "所有应用") {
            if (searching) reset() else {
                showList = !showList
                requestLayout()
            }
        }
        button(R.drawable.ic_search_24, "搜索") { search() }
        rail.addView(Space(context), LinearLayout.LayoutParams(1, 0, 1f))
        button(R.drawable.ic_folder_24, "文件管理") { launch(host.fileManagerApp(), it) }
        button(R.drawable.ic_settings_24, "设置") { launch(host.settingsApp(), it) }
        addView(rail)
        fun prepare(list: ListView, data: Rows) {
            list.adapter = data
            list.divider = null
            list.isVerticalScrollBarEnabled = false
            list.setOnItemClickListener { _, anchor, index, _ -> activate(data.getItem(index), anchor) }
            list.setOnItemLongClickListener { _, anchor, index, _ ->
                val app = data.getItem(index).app ?: return@setOnItemLongClickListener false
                val board = host.startMenuTiles ?: return@setOnItemLongClickListener false
                board.showAppMenu(anchor, app)
                true
            }
        }
        prepare(catalog, apps)
        addView(catalog)
        tiles.apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(body, FrameLayout.LayoutParams(-1, -2))
            setOnScrollChangeListener { _, _, _, _, _ -> host.startMenuTiles?.refreshVisibleImages() }
        }
        addView(tiles)
        searchPage.orientation = LinearLayout.VERTICAL
        searchPage.setPadding(dp(16), dp(14), dp(16), dp(8))
        field.apply {
            hint = context.desktopText("搜索应用和文件")
            setSingleLine()
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            textSize = 16f
            setPadding(dp(14), 0, dp(14), 0)
            background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 192), dp(22))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            doAfterTextChanged { query(it.toString().trim()) }
            setOnEditorActionListener { _, _, _ ->
                results.items.firstOrNull { it.app != null || it.file != null }?.let { activate(it, field) }
                true
            }
        }
        searchPage.addView(field, LinearLayout.LayoutParams(-1, dp(44)))
        prepare(matches, results)
        searchPage.addView(matches, LinearLayout.LayoutParams(-1, 0, 1f))
        searchPage.visibility = GONE
        addView(searchPage)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
            if (ime != keyboardInset) {
                keyboardInset = ime
                requestLayout()
            }
            insets
        }
    }

    fun bind(value: List<DesktopApp>) {
        duplicateLabels = value.groupingBy { it.label }.eachCount().filterValues { it > 1 }.keys
        val collator = java.text.Collator.getInstance()
        entries = value.sortedWith(compareBy<DesktopApp> { (it.label.firstOrNull()?.uppercaseChar() ?: '#') !in 'A'..'Z' }
            .thenComparator { left, right -> collator.compare(left.label, right.label) })
        val rows = mutableListOf<Row>()
        var last = ""
        for (app in entries) {
            val first = app.label.take(1).uppercase().takeIf { it.isNotEmpty() && it[0] in 'A'..'Z' } ?: "#"
            if (last != first) {
                rows.add(Row(first))
                last = first
            }
            rows.add(Row(app.label, app))
        }
        apps.replace(rows)
        if (searching) query(field.text.toString().trim())
    }

    private fun launch(app: DesktopApp, anchor: View) {
        host.toggleStartMenu(false)
        host.openAppFromChrome(app, anchor)
    }

    private fun activate(row: Row, anchor: View) {
        row.app?.let { launch(it, anchor); return }
        val file = row.file ?: return
        host.toggleStartMenu(false)
        if (file.isDirectory) {
            host.addWindow(requestedApp = host.fileManagerApp(), mode = DisplayMode.PlaceholderSurface,
                note = file.name, allowDuplicate = true, fileInitialTab = FileTabTransfer(file.path))
        } else host.fileManagerController.resolveDesktopReference(file.path) { result ->
            result.onSuccess { host.openFileDocument(it, file.name) }.onFailure(host::showDesktopFileError)
        }
    }

    fun search() {
        searching = true
        searchPage.visibility = VISIBLE
        query(field.text.toString().trim())
        requestLayout()
        field.requestFocus()
        field.post {
            if (searching && isShown) context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun reset() {
        ticket++
        pending?.let(::removeCallbacks)
        pending = null
        if (searching) {
            host.fileManagerController.searchEverywhere("") {}
            searching = false
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
            field.text.clear()
            searchPage.visibility = GONE
        }
        showList = false
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    private fun query(text: String) {
        if (!searching) return
        val id = ++ticket
        pending?.let(::removeCallbacks)
        val found = entries.filter { text.isEmpty() || it.label.contains(text, true) || it.packageName.contains(text, true) }
            .sortedByDescending { it.label.startsWith(text, true) }.take(if (text.isEmpty()) 12 else 5)
        val rows = mutableListOf<Row>()
        if (found.isNotEmpty()) {
            rows.add(Row(context.desktopText("应用")))
            found.forEach { rows.add(Row(it.label, it)) }
        }
        if (text.isEmpty()) {
            host.fileManagerController.searchEverywhere("") {}
            results.replace(rows)
            return
        }
        rows.add(Row(context.desktopText("文件")))
        results.replace(rows + Row(context.desktopText("正在搜索…")))
        pending = Runnable {
            host.fileManagerController.searchEverywhere(text) { outcome ->
                if (id != ticket || !isAttachedToWindow) return@searchEverywhere
                outcome.onSuccess { listing ->
                    listing.entries.forEach { rows.add(Row(it.name, file = it)) }
                    if (listing.entries.isEmpty()) rows.add(Row(context.desktopText("没有匹配的文件")))
                }.onFailure { rows.add(Row(it.localizedMessage ?: context.desktopText("搜索失败"))) }
                results.replace(rows)
                matches.setSelection(0)
            }
        }.also { postDelayed(it, 90L) }
    }

    private data class Row(val title: String, val app: DesktopApp? = null, val file: FileEntry? = null)

    private inner class Rows : BaseAdapter() {
        var items = emptyList<Row>()
        fun replace(rows: List<Row>) {
            items = rows
            notifyDataSetChanged()
        }
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = items[position].let { it.app != null || it.file != null }
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = items[position]
            val cell = convertView as? Cell ?: Cell()
            cell.render(row)
            return cell
        }
    }

    private inner class Cell : LinearLayout(host.hostActivity) {
        private val icon = ImageView(context)
        private val label = TextView(context)
        private val detail = TextView(context)
        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            addView(icon, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(12) })
            val stack = LinearLayout(context).apply { orientation = VERTICAL }
            listOf(label, detail).forEach {
                it.setSingleLine()
                it.ellipsize = TextUtils.TruncateAt.END
                stack.addView(it, LinearLayout.LayoutParams(-1, -2))
            }
            detail.textSize = 11f
            detail.setTextColor(Material3Tokens.OnSurfaceVariant)
            addView(stack, LinearLayout.LayoutParams(0, -2, 1f))
        }
        fun render(row: Row) {
            val section = row.app == null && row.file == null
            minimumHeight = dp(if (section) 32 else if (row.file != null) 56 else 42)
            icon.visibility = if (section) GONE else VISIBLE
            if (row.app != null) icon.setImageDrawable(host.resolveLauncherIconFast(row.app))
            else if (row.file != null) {
                icon.setImageResource(if (row.file.isDirectory) R.drawable.ic_folder_24 else R.drawable.ic_desktop_file_24)
            }
            label.text = if (row.app != null && row.title in duplicateLabels)
                row.title + " · " + row.app.packageName.substringAfterLast('.') +
                    if (row.app.userId == 0) "" else " (${row.app.userId})" else row.title
            label.textSize = 14f
            label.typeface = if (section) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            label.setTextColor(if (section) Material3Tokens.Primary else Material3Tokens.OnSurface)
            detail.visibility = if (row.file != null) VISIBLE else GONE
            detail.text = row.file?.path?.substringBeforeLast('/')
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val height = MeasureSpec.getSize(h)
        narrow = width < dp(664)
        val list = !searching && (if (narrow) showList else !showList)
        catalog.visibility = if (list) VISIBLE else GONE
        tiles.visibility = if (searching || narrow && list) GONE else VISIBLE
        val left = dp(48)
        val center = if (!list) 0 else if (narrow) width - left else dp(280)
        fun measure(v: View, x: Int, y: Int) {
            v.measure(MeasureSpec.makeMeasureSpec(x.coerceAtLeast(1), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(y.coerceAtLeast(1), MeasureSpec.EXACTLY))
        }
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val span = when (v) {
                rail -> left
                catalog -> center
                tiles -> width - left - center
                searchPage -> width - left
                else -> width
            }
            if (v === tiles) {
                val pad = minOf(dp(24), maxOf(dp(4), (span - dp(308)) / 2))
                tiles.setPadding(pad, dp(8), pad, dp(12))
            }
            measure(v, span, height)
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (index in 0 until childCount) {
            val v = getChildAt(index)
            if (v.visibility == GONE) continue
            val x = when (v) {
                catalog, searchPage -> rail.measuredWidth
                tiles -> rail.measuredWidth + if (catalog.visibility == VISIBLE) catalog.measuredWidth else 0
                else -> 0
            }
            v.layout(x, 0, x + v.measuredWidth, v.measuredHeight)
        }
        if (searching) {
            val available = rootView.height - keyboardInset
            val y = IntArray(2)
            getLocationInWindow(y)
            val overlap = (y[1] - translationY.toInt() + height - available).coerceIn(0, height - dp(60).coerceAtMost(height))
            translationY = -minOf(overlap, (y[1] - translationY.toInt()).coerceAtLeast(0)).toFloat()
            searchPage.setPadding(dp(16), dp(14), dp(16), dp(8) + overlap + translationY.toInt())
        } else translationY = 0f
    }
}
