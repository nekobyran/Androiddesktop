package io.github.androiddesktop

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import eightbitlab.com.blurview.CroppedBlurView
import org.json.JSONArray
import org.json.JSONObject

internal class StageControls(private val host: StageActivity, private val area: FrameLayout) {
    private val dp = host::dp
    private val toggle = FrameLayout(host)
    private val dock = FrameLayout(host)
    private val plus = BuiltinMaterialActions.tonal(host).apply {
        text = "添加应用"
        setIconResource(R.drawable.ic_add_24)
        setOnClickListener { picker() }
    }
    private var overlay: FrameLayout? = null
    private var sheetWindow: DesktopMaterialDialogHandle? = null
    private var allApps: List<DesktopApp> = emptyList()
    private val icons = android.util.LruCache<String, android.graphics.drawable.Drawable>(96)

    init {
        area.addView(plus, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        area.addView(toggle, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            marginStart = dp(8)
            topMargin = dp(6)
        })
        area.addView(dock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(6)
        })
    }

    private fun panel(frame: FrameLayout, radius: Int, dialog: Boolean = false): LinearLayout {
        frame.removeAllViews()
        val style = host.config.surfaces
        val store = WindowAppearanceStore(host)
        val look = when {
            dialog -> store.region(SurfaceArea.Dialog, host.config)
            frame === dock && store.overrides(SurfaceArea.Dock.key) -> store.region(SurfaceArea.Dock, host.config)
            else -> store.resolve(STAGE_PACKAGE)
        }
        val blur = style.blurEnabled && (dialog || style.globalBlurAll) && look.blur
        val tint = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh,
            if (blur) minOf(204, style.alpha()) else 248)
        frame.background = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(if (blur) Color.TRANSPARENT else tint)
        }
        frame.clipToOutline = true
        if (look.image != null) {
            frame.background = frame.wallpaperLayer(look, tint, blur, dp(radius))
        } else if (blur) {
            val frost = CroppedBlurView(host)
            frost.setupWith(host.backdrop, 1f, false).setOverlayColor(tint)
                .setBlurRadius(minOf(if (android.os.Build.VERSION.SDK_INT < 31) 25f else Float.MAX_VALUE,
                    dp(look.radiusDp).toFloat()))
            frame.addView(frost, FrameLayout.LayoutParams(-1, -1))
        }
        return LinearLayout(host).apply {
            orientation = if (dialog) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            frame.addView(this, FrameLayout.LayoutParams(if (dialog) -1 else -2, if (dialog) -1 else -2))
        }
    }

    private fun action(parent: LinearLayout, icon: Int, label: String, size: Int = 40, click: () -> Unit) {
        parent.addView(BuiltinMaterialActions.icon(host, icon, label).apply {
            iconSize = dp(20)
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(dp(size), dp(size)))
    }

    private fun appIcon(app: DesktopApp, size: Int) = ImageView(host).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        bindIcon(this, app)
    }

    private fun bindIcon(icon: ImageView, app: DesktopApp) {
        val key = app.instanceKey
        if (icon.tag == key) return
        icon.tag = key
        icon.contentDescription = app.label
        val cached = icons[key]
        icon.setImageDrawable(cached?.constantState?.newDrawable() ?: cached
            ?: DefaultAppIconDrawable(app.label, app.glyph, app.packageName))
        if (cached == null) CoreIoDispatcher.execute {
            val graphic = host.repository.loadCachedIcon(app.packageName) ?: return@execute
            icons.put(key, graphic)
            host.runOnUiThread {
                if (icon.tag == key) icon.setImageDrawable(graphic.constantState?.newDrawable() ?: graphic)
            }
        }
    }

    fun refresh() {
        val full = host.maximized != null
        val mode = host.board.mode
        plus.visibility = if (host.panes.isEmpty()) View.VISIBLE else View.GONE
        val tools = panel(toggle, 24)
        action(tools, R.drawable.ic_menu_24, "工作台菜单", 36) { modes() }
        if (!full) {
            action(tools, R.drawable.ic_view_grid_24, "切换布局", 36) {
                if (mode == StageMode.Tiles) templates() else modes()
            }
            action(tools, R.drawable.ic_add_24, "添加应用", 36) { picker() }
        } else action(tools, R.drawable.ic_fullscreen_24, "退出全屏", 36) { host.maximize(null) }
        dock.visibility = if (full) View.GONE else View.VISIBLE
        if (full) return
        val classic = mode == StageMode.Classic
        (dock.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = if (classic) Gravity.TOP or Gravity.END else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            topMargin = if (classic) dp(4) else 0
            marginEnd = if (classic) dp(8) else 0
            bottomMargin = if (classic) 0 else dp(6)
            dock.layoutParams = this
        }
        val bar = panel(dock, 26)
        val row = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
        val iconSize = if (classic) 34 else 42
        host.panes.forEachIndexed { i, pane ->
            val icon = appIcon(pane.app, iconSize)
            icon.setPadding(dp(5), dp(5), dp(5), dp(5))
            if (i == host.focus) icon.background = Material3Tokens.surface(Material3Tokens.PrimaryContainer, dp(16))
            icon.setOnClickListener {
                if (host.focus == i && !host.board.overview) windowMenu(pane) else host.choose(i)
            }
            icon.setOnLongClickListener { windowMenu(pane); true }
            row.addView(icon)
        }
        val available = maxOf(dp(48), host.resources.displayMetrics.widthPixels - dp(if (classic) 211 else 136))
        if (host.panes.isNotEmpty()) {
            bar.addView(HorizontalScrollView(host).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }, LinearLayout.LayoutParams(minOf(available, dp(host.panes.size * iconSize)), -2))
        }
        if (mode == StageMode.Infinite) {
            action(bar, R.drawable.ic_dashboard_24, "画布总览") {
                host.board.overview = !host.board.overview
                host.board.camera.fill(0f)
                host.arrange()
            }
        }
        action(bar, R.drawable.ic_add_24, "选择应用", iconSize) { picker() }
    }

    fun dismiss(): Boolean {
        val view = overlay ?: return false
        sheetWindow?.let {
            it.dismiss()
            return true
        }
        overlay = null
        AppMotion.cancel(view)
        area.removeView(view)
        return true
    }

    private fun addSheetHeading(body: LinearLayout, title: String, closeButton: Boolean) {
        val heading = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        heading.addView(TextView(host).apply {
            text = title
            textSize = 18f
            setTextColor(Material3Tokens.OnSurface)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (closeButton) action(heading, R.drawable.ic_close_24, "关闭") { dismiss() }
        body.addView(heading, LinearLayout.LayoutParams(-1, dp(46)))
    }

    private fun sheet(title: String): LinearLayout {
        dismiss()
        val owner = host.desktopDialogOwner()
        if (owner != null) {
            val card = FrameLayout(host)
            val body = panel(card, DesktopShape.RADIUS_DP, true)
            addSheetHeading(body, title, closeButton = false)
            overlay = card
            sheetWindow = owner.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = title,
                content = card,
                contentFillsDialog = true,
                preferredWidthDp = 600,
                preferredHeightDp = 510,
                onDismiss = {
                    if (overlay === card) {
                        overlay = null
                        sheetWindow = null
                    }
                },
            ))
            return body
        }
        val outside = FrameLayout(host).apply {
            isClickable = true
            setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 90))
            setOnClickListener { dismiss() }
        }
        val card = FrameLayout(host).apply { isClickable = true }
        val maxWidth = maxOf(1, area.width - area.paddingLeft - area.paddingRight - dp(28))
        val maxHeight = maxOf(1, area.height - area.paddingTop - area.paddingBottom - dp(24))
        outside.addView(card, FrameLayout.LayoutParams(minOf(dp(600), maxWidth), minOf(dp(510), maxHeight), Gravity.CENTER))
        val body = panel(card, 26, true)
        addSheetHeading(body, title, closeButton = true)
        overlay = outside
        area.addView(outside, FrameLayout.LayoutParams(-1, -1))
        AppMotion.showModal(card)
        return body
    }

    private fun list(title: String): LinearLayout {
        val body = sheet(title)
        val rows = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(host).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        return rows
    }

    private fun row(parent: LinearLayout, label: String, icon: Int, selected: Boolean = false, click: () -> Unit) {
        val button = if (selected) BuiltinMaterialActions.tonal(host) else BuiltinMaterialActions.text(host)
        parent.addView(button.apply {
            text = label
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isAllCaps = false
            setIconResource(if (selected) R.drawable.ic_check_24 else icon)
            setOnClickListener { dismiss(); click() }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    fun modes() {
        val menu = list("工作台")
        StageMode.entries.forEach { mode ->
            row(menu, "${mode.title}  ·  ${mode.summary}", R.drawable.ic_dashboard_24, host.board.mode == mode) {
                host.changeMode(mode)
                if (mode == StageMode.Tiles) templates()
            }
        }
        row(menu, "应用组合", R.drawable.ic_apps_24) { groups() }
        row(menu, "重置当前布局", R.drawable.ic_refresh_24) { host.board.reset(); host.arrange(); host.save() }
        row(menu, "回到桌面", R.drawable.ic_desktop_24) { host.leave() }
    }

    private fun templates() {
        val menu = list("多任务平铺")
        if (host.panes.size < 2) row(menu, "添加应用后选择分屏布局", R.drawable.ic_add_24) { picker() }
        fun apply(index: Int) {
            host.board.template = index
            host.board.splits.fill(Float.NaN)
            host.arrange()
            host.save()
        }
        row(menu, "自动布局", R.drawable.ic_view_grid_24, host.board.template < 0) { apply(-1) }
        StageGeometry.presets.forEachIndexed { index, name ->
            if (host.board.capacity(index) == minOf(host.panes.size, 4)) {
                row(menu, name, R.drawable.ic_view_grid_24, host.board.template == index) { apply(index) }
            }
        }
    }

    fun windowMenu(pane: StagePane) {
        val menu = list(pane.app.label)
        if (host.board.mode == StageMode.Stage) {
            val id = pane.app.instanceKey
            if (host.board.grouped(id)) {
                val free = host.board.isFreeGroup(id)
                row(menu, if (free) "恢复组内分屏" else "自由组合", R.drawable.ic_dashboard_24) {
                    val members = host.panes.filter { host.board.sameGroup(id, it.app.instanceKey) }
                    host.board.toggleFreeGroup(members.map { it.app.instanceKey }, members.map { it.bounds })
                    host.arrange()
                    host.save()
                }
                if (!free) {
                    val vertical = host.board.groupVertical(id, host.scene.width, host.scene.workHeight)
                    row(menu, if (vertical) "切换为上下分屏" else "切换为左右分屏", R.drawable.ic_swap_24) {
                        host.board.flipGroupAxis(id, host.scene.width, host.scene.workHeight)
                        host.arrange()
                        host.save()
                    }
                }
                row(menu, "移出应用组", R.drawable.ic_swap_24) {
                    host.board.separate(pane.app.instanceKey)
                    host.choose(host.panes.indexOf(pane))
                }
            } else if (pane != host.focused) {
                row(menu, "与主窗口分屏", R.drawable.ic_view_grid_24) { host.attachToPrimary(pane) }
            } else if (host.panes.size > 1) {
                row(menu, "添加到当前分屏", R.drawable.ic_view_grid_24) {
                    val options = list("选择分屏应用")
                    host.panes.filter { it !== pane }.forEach { other ->
                        row(options, other.app.label, R.drawable.ic_add_24) { host.attachToPrimary(other) }
                    }
                }
            }
        }
        row(menu, if (host.maximized == pane) "退出全屏" else "全屏", R.drawable.ic_fullscreen_24) {
            host.maximize(if (host.maximized == pane) null else pane)
        }
        if (host.board.mode == StageMode.Desktop) row(menu, if (pane.pinned) "取消置顶" else "置顶显示", R.drawable.ic_pin_24) {
            pane.pinned = !pane.pinned
            host.choose(host.panes.indexOf(pane))
        }
        if (host.panes.size > 1) row(menu, "与下一窗口交换位置", R.drawable.ic_swap_24) {
            val i = host.panes.indexOf(pane)
            val next = (i + 1) % host.panes.size
            java.util.Collections.swap(host.panes, i, next)
            host.choose(next)
        }
        row(menu, "关闭窗口", R.drawable.ic_close_24) { host.close(pane) }
    }

    private data class Combination(
        val mode: StageMode,
        val keys: List<String>,
        val template: Int = -1,
        val viewport: String? = null,
        val focus: String = keys.first(),
        val pinned: Set<String> = emptySet(),
        val maximized: String = "",
    ) {
        fun encode(): String = JSONObject()
            .put("mode", mode.name)
            .put("apps", JSONArray(keys))
            .put("template", template)
            .put("viewport", viewport)
            .put("focus", focus)
            .put("pinned", JSONArray(pinned))
            .put("maximized", maximized)
            .toString()

        companion object {
            fun decode(value: String): Combination {
                if (!value.startsWith('{')) {
                    // Earlier releases stored the mode ordinal followed by pipe-separated app identities.
                    val mode = StageMode.entries[value.substringBefore(':').toInt()]
                    return Combination(mode, value.substringAfter(':').split('|'))
                }
                val json = JSONObject(value)
                fun strings(name: String): List<String> {
                    val data = json.getJSONArray(name)
                    return List(data.length()) { data.getString(it) }
                }
                return Combination(
                    StageMode.valueOf(json.getString("mode")), strings("apps"),
                    json.getInt("template"), json.getString("viewport"), json.getString("focus"),
                    strings("pinned").toSet(), json.getString("maximized"),
                )
            }
        }
    }

    private fun captureCombination(): Combination {
        val keys = host.panes.map { it.app.instanceKey }
        return Combination(
            host.board.mode, keys, host.board.template, host.board.saveState(keys),
            host.focused?.app?.instanceKey ?: keys.first(),
            host.panes.filter { it.pinned }.mapTo(linkedSetOf()) { it.app.instanceKey },
            host.maximized?.app?.instanceKey.orEmpty(),
        )
    }

    private fun restoreCombination(group: Combination) {
        loadApps { apps ->
            val current = host.panes.associateBy { it.app.instanceKey }
            val catalog = apps.associateBy { it.instanceKey }
            val targets = group.keys.mapNotNull { current[it]?.app ?: catalog[it] }
            if (targets.isEmpty()) {
                DesktopFeedback.show(area, "组合中的应用均不可用")
                return@loadApps
            }
            // Add first so closing the last old window never opens the empty-workspace picker.
            host.maximized = null
            targets.filterNot { it.instanceKey in current }.forEach { host.add(it, false) }
            current.filterKeys { it !in group.keys }.values.forEach(host::close)
            host.panes.sortBy { group.keys.indexOf(it.app.instanceKey) }
            host.board.reset()
            host.board.select(group.mode)
            host.board.template = group.template
            host.board.restoreState(host.panes.map { it.app.instanceKey }, group.viewport)
            host.panes.forEach { it.pinned = it.app.instanceKey in group.pinned }
            host.focus = host.panes.indexOfFirst { it.app.instanceKey == group.focus }.coerceAtLeast(0)
            host.maximized = host.panes.firstOrNull { it.app.instanceKey == group.maximized }
            // choose() with centering would reset the infinite camera and ribbon scroll.
            host.choose(host.focus, center = false)
            if (targets.size < group.keys.size) {
                DesktopFeedback.show(area, "已跳过 ${group.keys.size - targets.size} 个不可用应用")
            }
        }
    }

    private fun groups() {
        val menu = list("应用组合")
        val saved = host.prefs.getStringSet("groups", emptySet()).orEmpty()
        if (host.panes.isNotEmpty()) row(menu, "保存当前组合", R.drawable.ic_save_24) {
            val group = captureCombination().encode()
            host.prefs.edit().putStringSet("groups", saved + group).apply()
            groups()
        }
        if (saved.isEmpty()) {
            if (host.panes.isEmpty()) row(menu, "先添加应用", R.drawable.ic_add_24) { picker() }
            return
        }
        val parent = overlay
        loadApps { apps ->
            if (overlay !== parent) return@loadApps
            val catalog = (apps + host.panes.map { it.app }).associateBy { it.instanceKey }
            saved.sorted().forEachIndexed { index, value ->
                val group = Combination.decode(value)
                val names = group.keys.joinToString("、") { id ->
                    catalog[id]?.label ?: id.substringBefore('@').substringAfterLast('.')
                }
                val layout = if (group.mode == StageMode.Tiles)
                    StageGeometry.presets.getOrNull(group.template) ?: "自动布局" else group.mode.title
                val title = "${index + 1}. $layout · $names"
                val line = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
                val open = BuiltinMaterialActions.text(host).apply {
                    text = title
                    isAllCaps = false
                    isSingleLine = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setIconResource(R.drawable.ic_apps_24)
                    setOnClickListener {
                        dismiss()
                        restoreCombination(group)
                    }
                }
                line.addView(open, LinearLayout.LayoutParams(0, -2, 1f))
                action(line, R.drawable.ic_delete_24, "删除组合 $title", 48) {
                    host.prefs.edit().putStringSet("groups", saved - value).apply()
                    groups()
                }
                menu.addView(line, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    private fun loadApps(done: (List<DesktopApp>) -> Unit) {
        if (allApps.isNotEmpty()) return done(allApps)
        CoreIoDispatcher.execute {
            val snapshot = host.repository.loadCached()
            val apps = if (snapshot.apps.isEmpty()) host.repository.reconcileAll(snapshot.records).apps else snapshot.apps
            host.runOnUiThread {
                if (!host.isDestroyed && !host.isFinishing) {
                    allApps = apps.filterNot { it.packageName == host.packageName || it.packageName.startsWith("io.github.androiddesktop.internal.") }
                    done(allApps)
                }
            }
        }
    }

    fun picker() {
        val body = sheet("添加应用")
        val heading = body.getChildAt(0) as LinearLayout
        val selected = linkedMapOf<String, DesktopApp>()
        val running = host.panes.mapTo(mutableSetOf()) { it.app.instanceKey }
        var multi = false
        val select = BuiltinMaterialActions.text(host).apply { text = "多选" }
        heading.addView(select, 1)
        val confirm = BuiltinMaterialActions.tonal(host).apply {
            visibility = View.GONE
            setOnClickListener {
                dismiss()
                selected.values.forEach { host.add(it, false) }
                host.maximized = null
                host.choose(host.panes.lastIndex)
            }
        }
        heading.addView(confirm, 2)
        val field = MaterialSurfaceControls.inputField(host, "搜索应用")
        body.addView(field, LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(12); marginEnd = dp(12) })
        val grid = GridView(host).apply {
            columnWidth = dp(82)
            numColumns = GridView.AUTO_FIT
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            gravity = Gravity.CENTER
            verticalSpacing = dp(4)
            isVerticalScrollBarEnabled = false
        }
        body.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        var visible = emptyList<DesktopApp>()
        val adapter = object : BaseAdapter() {
            override fun getCount() = visible.size
            override fun getItem(position: Int) = visible[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val app = getItem(position)
                val cell = convertView as? LinearLayout ?: LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(8), dp(4), dp(6))
                    addView(appIcon(app, 44))
                    addView(TextView(host).apply {
                        textSize = 12f
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setTextColor(Material3Tokens.OnSurface)
                    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
                }
                val checked = app.instanceKey in selected
                val open = app.instanceKey in running
                bindIcon(cell.getChildAt(0) as ImageView, app)
                (cell.getChildAt(1) as TextView).text = (if (checked) "✓ " else if (open) "● " else "") + app.label
                cell.contentDescription = (if (checked) "已选择 " else if (open) "已打开 " else "添加 ") + app.label
                cell.background = if (checked) GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Material3Tokens.PrimaryContainer)
                } else null
                return cell
            }
        }
        grid.adapter = adapter
        fun filter() {
            val query = field.editText?.text?.toString().orEmpty().trim()
            visible = allApps.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
            adapter.notifyDataSetChanged()
        }
        field.editText?.doAfterTextChanged { filter() }
        fun updateSelection() {
            select.text = if (multi) "取消" else "多选"
            confirm.visibility = if (multi) View.VISIBLE else View.GONE
            confirm.text = "添加 (${selected.size})"
            confirm.isEnabled = selected.isNotEmpty()
            adapter.notifyDataSetChanged()
        }
        select.setOnClickListener {
            multi = !multi
            selected.clear()
            updateSelection()
        }
        grid.setOnItemClickListener { _, _, index, _ ->
            val app = visible[index]
            if (!multi) {
                dismiss()
                host.add(app)
            } else if (app.instanceKey !in running) {
                if (selected.remove(app.instanceKey) == null) {
                    if (running.size + selected.size >= host.board.mode.limit) {
                        DesktopFeedback.show(body, "当前模式最多显示 ${host.board.mode.limit} 个应用")
                        return@setOnItemClickListener
                    }
                    selected[app.instanceKey] = app
                }
                updateSelection()
            }
        }
        loadApps { filter() }
    }
}
