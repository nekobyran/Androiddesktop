package io.github.androiddesktop

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import java.text.Normalizer
import java.util.Locale

/**
 * 移动抽屉的收藏、最近使用、应用隐藏与搜索扩展。
 *
 * 宿主把 [buildControls] 放在搜索栏与内容区之间，在渲染列表时使用 [filter]，
 * 在应用长按菜单中合并 [menuItems]，并对启动器搜索框调用 [bindSearch]。
 */
internal class MobileDrawerLibrary(private val host: MainActivity.DesktopHost) {
    private val preferences = MobileDrawerPreferences(host.hostActivity)
    private val knownApps = LinkedHashMap<String, DesktopApp>()
    private var controlsRoot: LinearLayout? = null
    private var controlsSignature: String? = null
    private var lastSearchLaunchAt = 0L

    fun visibleInDock(app: DesktopApp) = host.mobileAppVisible(app) && !preferences.isHidden(app.instanceKey)

    fun recentDockApps(): List<DesktopApp> = preferences.recentKeys()
        .mapNotNull(host::resolveAppIdentity)
        .filter(::visibleInDock)

    fun buildControls(): View {
        val root = createControlsRoot()
        controlsRoot = root
        syncKnownApps(host.launchableAppsCache.orEmpty())
        rebuildControls(force = true)
        return root
    }

    fun filter(apps: List<DesktopApp>, query: String): List<DesktopApp> {
        syncKnownApps(apps)
        val hiddenKeys = preferences.hiddenKeys()
        val available = LinkedHashMap<String, DesktopApp>(apps.size)
        apps.forEach { app ->
            if (app.instanceKey !in hiddenKeys && app.instanceKey !in available) {
                available[app.instanceKey] = app
            }
        }
        rebuildControls(force = false)

        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty()) return orderedForEmptyQuery(available.values)

        val terms = normalizedQuery.split(Whitespace).filter(String::isNotEmpty)

        val favoriteOrder = preferences.favoriteKeys()
            .withIndex()
            .associate { it.value to it.index }
        val recentOrder = preferences.recentKeys()
            .withIndex()
            .associate { it.value to it.index }
        return available.values.mapNotNull { app ->
            val label = normalize(app.label)
            val packageName = normalize(app.packageName)
            val initials = MobileDrawerPinyin.initials(app.label).lowercase(Locale.ROOT)
            var score = 0
            for (term in terms) {
                score += tokenScore(term, label, initials, packageName)
                    ?: if (app.packageName == STAGE_PACKAGE && StageSearchTerms.contains(term)) 7
                    else return@mapNotNull null
            }
            SearchMatch(app, score)
        }.sortedWith(
            compareBy<SearchMatch>(
                { it.score },
                { favoriteOrder[it.app.instanceKey] ?: Int.MAX_VALUE },
                { recentOrder[it.app.instanceKey] ?: Int.MAX_VALUE },
                { normalize(it.app.label) },
            ),
        ).map(SearchMatch::app)
    }

    fun menuItems(app: DesktopApp): List<KotlinDesignActionMenu.Item> {
        val items = mutableListOf<KotlinDesignActionMenu.Item>()
        val favorite = preferences.isFavorite(app.instanceKey)
        items += KotlinDesignActionMenu.Item(
            id = FavoriteItemId,
            label = if (favorite) "取消收藏" else "添加到收藏",
            groupId = LibraryMenuGroup,
            iconRes = R.drawable.ic_pin_24,
            onInvoke = { setFavorite(app, !favorite) },
        )
        if (!host.isHostedToolApp(app)) {
            val hidden = preferences.isHidden(app.instanceKey)
            items += KotlinDesignActionMenu.Item(
                id = HiddenItemId,
                label = if (hidden) "恢复显示" else "隐藏应用",
                groupId = LibraryMenuGroup,
                iconRes = if (hidden) R.drawable.ic_restore_24 else R.drawable.ic_minimize_24,
                onInvoke = { setHidden(app, !hidden) },
            )
        }
        return items
    }

    /**
     * 启动应用时写入最近记录。这里只让下一次渲染重新读取顺序，
     * 不强制刷新正在退场的抽屉，避免和启动动画争用同一帧。
     */
    fun recordLaunch(app: DesktopApp) {
        if (!preferences.recordLaunch(app.instanceKey)) return
        host.launcherState.launcherDataGeneration++
        host.launcherRenderedGeneration = -1
    }

    fun bindSearch(input: EditText) {
        input.setSingleLine(true)
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        input.setOnEditorActionListener { _, actionId, event ->
            val imeSearch = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE
            val enterDown = event?.let {
                (it.keyCode == KeyEvent.KEYCODE_ENTER || it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                    it.action == KeyEvent.ACTION_DOWN
            } == true
            val enterUp = event?.let {
                (it.keyCode == KeyEvent.KEYCODE_ENTER || it.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                    it.action == KeyEvent.ACTION_UP
            } == true
            when {
                imeSearch || enterDown -> {
                    launchFirst(input.text?.toString().orEmpty(), input)
                    true
                }
                enterUp -> true
                else -> false
            }
        }
    }

    private fun clearRecentHistory() {
        if (!preferences.clearRecents()) return
        notifyLibraryChanged()
        feedback("已清除最近记录")
    }

    private fun createControlsRoot(): LinearLayout = with(host) {
        LinearLayout(hostActivity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (customization.displayMode == DesktopDisplayMode.Android) View.VISIBLE else View.GONE
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 196),
                dp(18),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
                1,
            )
            elevation = dp(1).toFloat()
            setPadding(dp(6), dp(2), dp(6), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
        }
    }

    private fun rebuildControls(force: Boolean) {
        val root = controlsRoot ?: return
        val mobile = host.customization.displayMode == DesktopDisplayMode.Android
        if (!mobile) {
            root.visibility = View.GONE
            if (force || root.childCount > 0) {
                root.removeAllViews()
                controlsSignature = null
            }
            return
        }

        val hiddenKeys = preferences.hiddenKeys()
        val byKey = knownApps
        val favorites = preferences.favoriteKeys()
            .mapNotNull(byKey::get)
            .filter { it.instanceKey !in hiddenKeys }
        val favoriteKeys = favorites.mapTo(mutableSetOf()) { it.instanceKey }
        val recents = preferences.recentKeys()
            .mapNotNull(byKey::get)
            .filter { it.instanceKey !in hiddenKeys && it.instanceKey !in favoriteKeys }
        val hidden = byKey.values
            .filter { it.instanceKey in hiddenKeys }
            .sortedBy { normalize(it.label) }
        val signature = buildString {
            append(mobile)
            append('|')
            favorites.forEach { append(it.instanceKey).append('=').append(it.label).append('|') }
            append('|')
            recents.forEach { append(it.instanceKey).append('=').append(it.label).append('|') }
            append('|')
            hidden.forEach { append(it.instanceKey).append('=').append(it.label).append('|') }
        }
        root.visibility = View.VISIBLE
        if (!force && signature == controlsSignature && root.childCount > 0) return
        controlsSignature = signature
        root.removeAllViews()
        root.addView(
            buildHeader(favorites.size, recents.size, hidden.size),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                host.dp(40),
            ),
        )
        if (favorites.isEmpty() && recents.isEmpty()) {
            root.addView(
                buildEmptyState(hidden.size),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        } else {
            root.addView(
                buildAppSections(favorites, recents),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun buildHeader(favoriteCount: Int, recentCount: Int, hiddenCount: Int): View = with(host) {
        val header = LinearLayout(hostActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            text("常用", 12f, bold = true, color = Material3Tokens.OnSurface),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val parts = buildList {
            if (favoriteCount > 0) add("收藏 $favoriteCount")
            if (recentCount > 0) add("最近 $recentCount")
            if (hiddenCount > 0) add("隐藏 $hiddenCount")
        }
        header.addView(
            text(parts.joinToString(" · "), 9.5f, color = Material3Tokens.OnSurfaceVariant).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(7)
                rightMargin = dp(4)
            },
        )
        header.addView(
            ImageButton(hostActivity).apply {
                setImageResource(R.drawable.ic_menu_24)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(20))
                setPadding(dp(10), dp(10), dp(10), dp(10))
                contentDescription = "常用栏选项"
                minimumWidth = 0
                minimumHeight = 0
                AppMotion.installPressFeedback(this)
                setOnClickListener { showLibraryMenu(this) }
            },
            LinearLayout.LayoutParams(dp(40), dp(40)),
        )
        return header
    }

    private fun buildEmptyState(hiddenCount: Int): View = with(host) {
        val hint = if (hiddenCount > 0) {
            "已隐藏 $hiddenCount 个应用，可从右上角恢复"
        } else {
            "长按应用可收藏，打开后会出现在最近"
        }
        LinearLayout(hostActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(38)
            setPadding(dp(5), dp(2), dp(6), dp(4))
            contentDescription = hint
            addView(
                ImageView(hostActivity).apply {
                    setImageResource(if (hiddenCount > 0) R.drawable.ic_restore_24 else R.drawable.ic_pin_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(7) },
            )
            addView(
                text(hint, 10f, color = Material3Tokens.OnSurfaceVariant).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
        }
    }

    private fun buildAppSections(favorites: List<DesktopApp>, recents: List<DesktopApp>): View = with(host) {
        val scroll = HorizontalScrollView(hostActivity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        val content = LinearLayout(hostActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, 0, dp(4), 0)
        }
        if (favorites.isNotEmpty()) content.addView(buildAppSection("收藏", favorites))
        if (recents.isNotEmpty()) {
            content.addView(buildAppSection("最近", recents).apply {
                if (favorites.isNotEmpty()) {
                    (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dp(10)
                }
            })
        }
        scroll.addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        return scroll
    }

    private fun buildAppSection(label: String, apps: List<DesktopApp>): View = with(host) {
        LinearLayout(hostActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(
                text(label, 9.5f, bold = true, color = Material3Tokens.OnSurfaceVariant).apply {
                    includeFontPadding = false
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    leftMargin = dp(3)
                    bottomMargin = dp(2)
                },
            )
            val row = LinearLayout(hostActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            apps.forEach { row.addView(buildAppTile(it)) }
            addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun buildAppTile(app: DesktopApp): View = with(host) {
        val tile = LinearLayout(hostActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
            contentDescription = "打开 ${app.label}"
            setPadding(dp(2), dp(1), dp(2), dp(2))
            AppMotion.installPressFeedback(this)
            layoutParams = LinearLayout.LayoutParams(
                dp(58),
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                rightMargin = dp(2)
            }
        }
        val icon = ImageView(hostActivity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(resolveAppIcon(app))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(31), dp(31)))
        tile.addView(
            text(app.label, 10f, color = Material3Tokens.OnSurface).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            },
        )
        bindLauncherActions(tile, app, icon)
        tile
    }

    private fun showLibraryMenu(anchor: View) {
        val recentCount = preferences.recentKeys().count { it in knownApps }
        val hiddenCount = preferences.hiddenKeys().count { it in knownApps }
        val hasRecent = recentCount > 0
        val items = listOf(
            KotlinDesignActionMenu.Item(
                id = ClearRecentItemId,
                label = "清除最近记录",
                groupId = 0,
                iconRes = R.drawable.ic_delete_24,
                enabled = hasRecent,
                destructive = hasRecent,
                onInvoke = ::clearRecentHistory,
            ),
            KotlinDesignActionMenu.Item(
                id = ManageHiddenItemId,
                label = "管理隐藏应用（$hiddenCount）",
                groupId = 1,
                iconRes = R.drawable.ic_restore_24,
                enabled = hiddenCount > 0,
                onInvoke = ::showHiddenAppsDialog,
            ),
        )
        KotlinDesignActionMenu.show(anchor, items)
    }

    private fun showHiddenAppsDialog() {
        val hiddenApps = knownApps.values
            .filter { preferences.isHidden(it.instanceKey) }
            .sortedBy { normalize(it.label) }
        val context = host.hostActivity
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(host.dp(8), host.dp(4), host.dp(8), host.dp(4))
        }
        var activeDialog: AppWindowDialog? = null
        hiddenApps.forEach { app ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = host.dp(56)
                isClickable = true
                isFocusable = true
                background = Material3Tokens.ripple(Color.TRANSPARENT, host.dp(14))
                setPadding(host.dp(10), host.dp(6), host.dp(10), host.dp(6))
                contentDescription = "恢复 ${app.label}"
                AppMotion.installPressFeedback(this)
                setOnClickListener {
                    if (preferences.restore(app.instanceKey)) {
                        notifyLibraryChanged()
                        feedback("已恢复「${app.label}」")
                    }
                    activeDialog?.dismiss()
                }
            }
            row.addView(
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(host.resolveAppIcon(app))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(host.dp(32), host.dp(32)).apply { rightMargin = host.dp(10) },
            )
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            labels.addView(host.text(app.label, 14f, color = Material3Tokens.OnSurface).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            })
            labels.addView(host.text(app.packageName, 10.5f, color = Material3Tokens.OnSurfaceVariant).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            })
            row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(
                host.text("恢复", 12f, bold = true, color = Material3Tokens.Primary).apply {
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(host.dp(52), host.dp(40)),
            )
            list.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(
                list,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        activeDialog = AppWindowDialog(context)
            .setTitle("隐藏的应用（${hiddenApps.size}）")
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun launchFirst(query: String, anchor: EditText) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSearchLaunchAt < SearchLaunchDebounceMs) return
        lastSearchLaunchAt = now
        val cached = host.launchableAppsCache
        if (cached.isNullOrEmpty()) {
            host.loadLauncherAppsAsync()
            feedback("应用列表仍在加载")
            return
        }
        val first = filter(cached.filter(host::mobileAppVisible), query).firstOrNull()
        if (first == null) {
            feedback("没有匹配的应用")
            return
        }
        anchor.context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(anchor.windowToken, 0)
        host.openAppFromChrome(first, anchor)
    }

    private fun setFavorite(app: DesktopApp, favorite: Boolean) {
        if (!preferences.setFavorite(app.instanceKey, favorite)) return
        notifyLibraryChanged()
        feedback(if (favorite) "已收藏「${app.label}」" else "已取消收藏「${app.label}」")
    }

    private fun setHidden(app: DesktopApp, hidden: Boolean) {
        val changed = if (hidden) preferences.hide(app.instanceKey) else preferences.restore(app.instanceKey)
        if (!changed) return
        host.refreshDockApps()
        notifyLibraryChanged()
        feedback(if (hidden) "已隐藏「${app.label}」，可从常用栏右上角恢复" else "已恢复「${app.label}」")
    }

    private fun notifyLibraryChanged() {
        host.launcherState.launcherDataGeneration++
        host.launcherRenderedGeneration = -1
        rebuildControls(force = true)
        host.launchableAppsCache?.let { apps ->
            host.renderLauncherApps(apps, host.launcherQuery)
        }
    }

    private fun syncKnownApps(apps: List<DesktopApp>) {
        knownApps.clear()
        apps.forEach { knownApps[it.instanceKey] = it }
    }

    private fun orderedForEmptyQuery(apps: Collection<DesktopApp>): List<DesktopApp> {
        val byKey = apps.associateBy(DesktopApp::instanceKey)
        val result = LinkedHashMap<String, DesktopApp>(apps.size)
        preferences.favoriteKeys().forEach { key ->
            byKey[key]?.let { if (it.instanceKey !in result) result[it.instanceKey] = it }
        }
        preferences.recentKeys().forEach { key ->
            byKey[key]?.let { if (it.instanceKey !in result) result[it.instanceKey] = it }
        }
        apps.forEach { if (it.instanceKey !in result) result[it.instanceKey] = it }
        return result.values.toList()
    }

    private fun tokenScore(
        term: String,
        label: String,
        initials: String,
        packageName: String,
    ): Int? {
        val packageLeaf = packageName.substringAfterLast('.')
        return when {
            label == term || initials == term || packageName == term -> 0
            label.startsWith(term) -> 1
            initials.startsWith(term) -> 2
            packageLeaf.startsWith(term) || packageName.startsWith(term) -> 3
            label.contains(term) -> 4
            initials.contains(term) -> 5
            packageName.contains(term) -> 6
            else -> null
        }
    }

    private fun feedback(message: String) {
        if (host.isRootLayerInitialized) DesktopFeedback.show(host.rootLayer, message)
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    private data class SearchMatch(
        val app: DesktopApp,
        val score: Int,
    )

    private companion object {
        const val StageSearchTerms = "台前调度 多任务平铺 连排分屏 全景屏 pc 多窗口 无限屏 怀旧服 纸飞 paperfly stage manager"
        val Whitespace = Regex("\\s+")
        const val SearchLaunchDebounceMs = 300L
        const val FavoriteItemId = 6101
        const val HiddenItemId = 6102
        const val ClearRecentItemId = 6201
        const val ManageHiddenItemId = 6202
        const val LibraryMenuGroup = 61
    }
}
