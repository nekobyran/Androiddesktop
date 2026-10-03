package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView


import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class DesktopItemKind {
    App,
    Folder,
}

data class DesktopItemRecord(
    val id: String,
    val kind: DesktopItemKind,
    val title: String,
    val packageName: String = "",
    val parentFolderId: String? = null,
    val x: Int = 0,
    val y: Int = 0,
)

class DesktopItemStore(context: Context, profile: String = PROFILE_MOBILE) {
    private val appContext = context.applicationContext

    /**
     * 当前生效的桌面配置档。移动模式与桌面模式的桌面内容是分开的：
     * 移动模式沿用历史存储 [PREFS_NAME]，桌面模式另存一份；
     * 新档第一次启用时会从旧档复制一份内容，之后两档各自独立。
     */
    var profile: String = profile
        private set

    private var prefs = appContext.getSharedPreferences(prefsNameFor(profile), Context.MODE_PRIVATE)

    /** 切换桌面配置档；返回 true 表示确实换了档，调用方需要重新加载并刷新视图。 */
    fun useProfile(next: String): Boolean {
        if (next == profile) return false
        profile = next
        prefs = appContext.getSharedPreferences(prefsNameFor(next), Context.MODE_PRIVATE)
        return true
    }

    /**
     * 首次启用某个配置档时，把另一个档的桌面整份复制过来。
     *
     * 背景：桌面模式与移动模式各自一份桌面。桌面模式那份从没写过内容时是空的，
     * 用户切到桌面模式会看到一个空桌面，看起来就像图标全丢了。这里只在新档
     * 「从没被采用过」时复制一次，之后用户在桌面模式里增删图标都不再受影响
     * （哪怕他把桌面清空，也不会被再次填满）。
     *
     * 两个档的记录格式完全相同，直接搬 JSON 状态即可，不用逐条重放。
     * 返回 true 表示确实写入了内容。
     */
    fun adoptItemsFrom(other: DesktopItemStore): Boolean {
        if (prefs.getBoolean(KEY_ADOPTED, false)) return false
        val source = other.rawState()
        val hasSource = DesktopCoreNative.desktopItemIds(source).isNotEmpty()
        if (load().isNotEmpty() || !hasSource) {
            prefs.edit().putBoolean(KEY_ADOPTED, true).commit()
            return false
        }
        check(
            prefs.edit()
                .putBoolean(KEY_ADOPTED, true)
                .putString(KEY_ITEMS, source)
                .commit()
        ) { "Failed to persist desktop items" }
        return true
    }

    fun load(): List<DesktopItemRecord> {
        val state = rawState()
        val ids = DesktopCoreNative.desktopItemIds(state)
        val titles = DesktopCoreNative.desktopItemTitles(state)
        val packages = DesktopCoreNative.desktopItemPackages(state)
        val parents = DesktopCoreNative.desktopItemParents(state)
        val data = DesktopCoreNative.desktopItemData(state)
        require(
            titles.size == ids.size &&
                packages.size == ids.size &&
                parents.size == ids.size &&
                data.size == ids.size * 3
        ) { "Desktop item state shape mismatch" }
        return List(ids.size) { index ->
            val offset = index * 3
            DesktopItemRecord(
                id = ids[index],
                kind = DesktopItemKind.entries[data[offset]],
                title = titles[index],
                packageName = packages[index],
                parentFolderId = parents[index].takeIf { it.isNotEmpty() },
                x = data[offset + 1],
                y = data[offset + 2],
            )
        }
    }

    fun addFolder(title: String, x: Int, y: Int): String {
        val folderId = UUID.randomUUID().toString()
        transition(
            action = ACTION_ADD_FOLDER,
            id = folderId,
            title = title,
            value0 = x,
            value1 = y,
        )
        return folderId
    }

    fun addApp(app: DesktopApp, parentFolderId: String?, x: Int, y: Int) {
        transition(
            action = ACTION_ADD_APP,
            id = UUID.randomUUID().toString(),
            title = app.label,
            packageName = app.packageName,
            parentFolderId = parentFolderId.orEmpty(),
            value0 = x,
            value1 = y,
        )
    }

    fun rename(id: String, title: String) = transition(ACTION_RENAME, id = id, title = title)

    fun move(id: String, x: Int, y: Int) = transition(ACTION_MOVE, id = id, value0 = x, value1 = y)

    fun moveToFolder(id: String, folderId: String?) =
        transition(ACTION_MOVE_TO_FOLDER, id = id, parentFolderId = folderId.orEmpty())

    fun mergeApps(sourceId: String, targetId: String, folderTitle: String): String {
        val folderId = UUID.randomUUID().toString()
        transition(
            action = ACTION_MERGE_APPS,
            id = sourceId,
            title = folderTitle,
            packageName = folderId,
            parentFolderId = targetId,
        )
        return folderId
    }
    fun removeApp(id: String) = transition(ACTION_REMOVE_APP, id = id)

    fun deleteFolder(id: String) = transition(ACTION_DELETE_FOLDER, id = id)

    fun arrangeRoot(columns: Int, itemWidth: Int, itemHeight: Int, padding: Int) = transition(
        action = ACTION_ARRANGE_ROOT,
        value0 = columns,
        value1 = itemWidth,
        value2 = itemHeight,
        value3 = padding,
    )

    private fun transition(
        action: Int,
        id: String = "",
        title: String = "",
        packageName: String = "",
        parentFolderId: String = "",
        value0: Int = 0,
        value1: Int = 0,
        value2: Int = 0,
        value3: Int = 0,
    ) {
        val next = DesktopCoreNative.desktopItemsTransition(
            rawState(),
            action,
            id,
            title,
            packageName,
            parentFolderId,
            value0,
            value1,
            value2,
            value3,
        )
        check(prefs.edit().putString(KEY_ITEMS, next).commit()) { "Failed to persist desktop items" }
    }

    private fun rawState(): String = prefs.getString(KEY_ITEMS, null) ?: "[]"

    companion object {
        const val PREFS_NAME = "androiddesktop.desktop-items.v1"
        const val KEY_ITEMS = "items"

        /** 该档是否已经做过一次「从别的档搬过来」的初始化，避免用户清空桌面后被再次填满。 */
        const val KEY_ADOPTED = "profile_adopted"

        /** 移动模式的桌面，沿用历史存储，保证老装机器的桌面内容不丢。 */
        const val PROFILE_MOBILE = "mobile"

        /** 桌面模式的桌面；与移动模式完全分开存储。 */
        const val PROFILE_DESKTOP = "desktop"

        private fun prefsNameFor(profile: String): String =
            if (profile == PROFILE_MOBILE) PREFS_NAME else "$PREFS_NAME.$profile"

        const val ACTION_ADD_FOLDER = 0
        const val ACTION_ADD_APP = 1
        const val ACTION_RENAME = 2
        const val ACTION_MOVE = 3
        const val ACTION_MOVE_TO_FOLDER = 4
        const val ACTION_REMOVE_APP = 5
        const val ACTION_DELETE_FOLDER = 6
        const val ACTION_ARRANGE_ROOT = 7
        const val ACTION_MERGE_APPS = 8
    }
}
class DesktopItemHost(
    private val context: Context,
    private val layer: FrameLayout,
    private val overlayLayer: FrameLayout,
    private val blurTarget: BlurTarget,
    /**
     * 只包住壁纸的模糊目标，拖动图标时模糊它。
     * BlurView 绝不能挂在它自己模糊的 BlurTarget 内部：BlurTarget 会把整棵子树录进自己的
     * renderNode，自引用会让 HWUI 的 prepareTreeImpl 无限递归、RenderThread 栈溢出崩溃。
     */
    private val wallpaperBlurTarget: BlurTarget,
    private val store: DesktopItemStore,
    private val availableApps: () -> List<DesktopApp>,
    private val resolveApp: (String) -> DesktopApp?,
    private val resolveIcon: (DesktopApp) -> Drawable,
    private val launchApp: (DesktopApp, View) -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
    /**
     * 移动模式桌面网格的列数与行数。默认 6 × 6，可在设置面板里改。
     * 只影响桌面图标层的排布，与启动台（Launchpad）的网格互相独立。
     */
    private val gridColumns: () -> Int = { DEFAULT_GRID_COLUMNS },
    private val gridRows: () -> Int = { DEFAULT_GRID_ROWS },
) {
    private val preferredGap = dp(8)
    private val gridPadding = dp(12)

    /** 按用户配置的行列数复算格子尺寸，保证整屏放得下且图标不被裁切。 */
    private fun currentMetrics(): RootGridMetrics {
        val width = layer.width.takeIf { it > 0 } ?: dp(900)
        val height = layer.height.takeIf { it > 0 } ?: dp(600)
        val columns = gridColumns().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        val rows = gridRows().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        // 层自身的 padding 是给桌面顶栏/系统栏让位的，可用区必须扣掉，否则最后一行会被顶出去。
        val usableWidth = (width - layer.paddingLeft - layer.paddingRight - gridPadding * 2)
            .coerceAtLeast(columns)
        val usableHeight = (height - layer.paddingTop - layer.paddingBottom - gridPadding * 2)
            .coerceAtLeast(rows)
        // 单元格就是把可用宽高按行列数均分：格子铺满整层，图标才能在整行/整列上均匀摊开。
        // 之前格子被 preferredItemWidth 卡死，6 列只占掉半屏宽，右边留一大块空白。
        val cellWidth = (usableWidth / columns).coerceAtLeast(1)
        val cellHeight = (usableHeight / rows).coerceAtLeast(1)
        val gap = min(preferredGap, min(cellWidth, cellHeight) / 4)
        // 图标本体在格子里居中，尺寸由 iconLayoutParams() 再按格子收口，不会被拉大。
        val itemWidth = (cellWidth - gap).coerceAtLeast(1)
        val itemHeight = (cellHeight - gap).coerceAtLeast(1)
        return RootGridMetrics(columns, rows, itemWidth, itemHeight, gap, gridPadding)
    }

    /** 按配置的行列数把桌面图标重新吸附到网格。 */
    fun applyGrid() {
        val metrics = currentMetrics()
        lastGridSignature = gridSignature(metrics)
        android.util.Log.i(
            "AndroiddesktopDesktopItems",
            "gridDiag layer=${layer.width}x${layer.height} layerPad=${layer.paddingLeft},${layer.paddingTop},${layer.paddingRight},${layer.paddingBottom} " +
                "cols=${metrics.columns} rows=${metrics.rows} pitch=${metrics.pitchX}x${metrics.pitchY} item=${metrics.itemWidth}x${metrics.itemHeight} gap=${metrics.gap} pad=${metrics.padding}",
        )
        store.arrangeRoot(metrics.columns, metrics.itemWidth + metrics.gap, metrics.itemHeight + metrics.gap, metrics.padding)
        refresh(animate = true)
    }

    /**
     * 切换桌面配置档：移动模式与桌面模式各有一份独立的桌面内容。
     * 目标档第一次被启用且还是空的时候，会把当前档整份搬过去（见 [DesktopItemStore.adoptItemsFrom]），
     * 免得切过去看到一个空桌面。
     * 返回 true 表示确实换了档，此时已经重新刷新过视图。
     */
    fun switchProfile(profile: String): Boolean {
        val previousProfile = store.profile
        if (!store.useProfile(profile)) return false
        // 桌面模式那份桌面默认是空的，直接切过去用户会看到一个空桌面、像图标全丢了。
        // 首次启用该档时先把原来那份整份搬过去；之后各档独立，互不影响。
        if (store.adoptItemsFrom(DesktopItemStore(layer.context, previousProfile))) {
            android.util.Log.i(
                "AndroiddesktopDesktopItems",
                "profileAdopt from=$previousProfile to=$profile",
            )
        }
        refresh(animate = false)
        return true
    }

    /**
     * 尺寸确定后再吸附一次。层在 onSizeChanged 之前宽高为 0，
     * 那时算出的格子步长与最终布局不一致，会让图标之间留下错位的空洞；
     * 首次拿到真实宽高时重排一次即可，之后不再打扰用户的手动摆放。
     */
    private var gridAppliedAtSize = false

    /** 最近一次真正铺开的网格指纹：层的宽高或让位内边距一变，格子步长就变，必须重排。 */
    private var lastGridSignature = 0

    private fun gridSignature(metrics: RootGridMetrics): Int =
        metrics.columns * 1_000_000 + metrics.rows * 100_000 + metrics.pitchX * 100 + metrics.pitchY

    internal fun onLayerSizeChanged(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        reflowIfMetricsChanged()
    }

    /**
     * 顶栏 / Dock 的让位内边距变化后重算网格。
     * padding 不改变层的宽高，onLayerSizeChanged() 收不到通知，必须单独走这一条。
     */
    internal fun onChromeInsetsChanged() {
        if (layer.width <= 0 || layer.height <= 0) return
        reflowIfMetricsChanged()
    }

    /**
     * 只在格子步长真的变了才重排。
     * 旧实现用 gridAppliedAtSize 一次性上锁，层宽在首次铺开之后又变窄时（安全区/让位内边距二次应用）
     * 网格会一直留着按旧宽度算的步长，最后一列被挤出屏幕。
     */
    private fun reflowIfMetricsChanged() {
        val metrics = currentMetrics()
        val signature = gridSignature(metrics)
        if (gridAppliedAtSize && signature == lastGridSignature) return
        gridAppliedAtSize = true
        applyGrid()
    }

    /**
     * 图标是异步解码的：第一帧只能拿到字母占位图，真实图标随后才进缓存。
     * 缓存更新后只替换桌面图标的图片本身，不动位置、尺寸与文件夹预览。
     */
    fun refreshIcons() {
        store.load().forEach { record ->
            if (record.kind != DesktopItemKind.App) return@forEach
            val view = itemViews[record.id] ?: return@forEach
            val image = (view as? ViewGroup)?.getChildAt(0) as? ImageView ?: return@forEach
            val drawable = iconFor(record.packageName, record.title) ?: return@forEach
            if (image.drawable !== drawable) image.setImageDrawable(drawable)
        }
        // 打开中的文件夹面板同样要换成真实图标，否则里面会一直停在字母占位图。
        folderIconViews.entries.toList().forEach { (image, packageName) ->
            val drawable = iconFor(packageName, image.contentDescription?.toString().orEmpty()) ?: return@forEach
            if (image.drawable !== drawable) image.setImageDrawable(drawable)
        }
    }

    /**
     * 图标解析：查得到应用就用真实图标；查不到时用包名合成一个 DesktopApp 再解析，
     * 让异步图标加载照常被触发（占位图随后会被真实图标替换），而不是永久停在字母占位图上。
     */
    private fun iconFor(packageName: String, label: String): Drawable? {
        if (packageName.isBlank()) return null
        val app = resolveApp(packageName) ?: DesktopApp(label, packageName, label.take(1), "")
        return resolveIcon(app)
    }

    private val itemViews = linkedMapOf<String, View>()

    private var activeFolderOverlay: FrameLayout? = null
    private var activeFolderBlur: BlurView? = null
    private var activeFolderPanel: View? = null
    private var activeFolderId: String? = null

    /** 拖动期间的背景高斯模糊层；挂在 BlurTarget 内、图标层之前，图标因此始终绘制在模糊之上。 */
    private var dragBlur: BlurView? = null
    private val dragBlurRadius = 16f
    /** 被拖起的那一枚放大到的倍数；边界钳制要按放大后的可视范围算。 */
    private val dragLiftScale = 1.08f
    private val dragRecedeScale = 0.86f
    private val dragRecedeAlpha = 0.55f

    /** 文件夹面板里的图标：图标是异步解码的，面板建好后需要能按包名重新绑定真实图标。 */
    private val folderIconViews = linkedMapOf<ImageView, String>()
    private var lastLayoutSignature = 0

    fun refresh(animate: Boolean = true, popId: String? = null) {
        val records = store.load()
        val roots = records.filter { it.parentFolderId == null }
        val metrics = currentMetrics()
        // 格子尺寸变了就必须重建图标视图：refresh() 平时只改外框 LayoutParams，
        // 里面那个 ImageView 还留着按旧格子算出的尺寸，顶栏/Dock 让位后图标会溢出格子、压掉标签。
        val layoutSignature = metrics.itemWidth * 1000 + metrics.itemHeight + iconSidePx(metrics, labelLineCount(metrics)) * 1000000
        val rebuildAll = layoutSignature != lastLayoutSignature
        lastLayoutSignature = layoutSignature
        val oldPositions = itemViews.mapValues { (_, view) -> view.x to view.y }
        val rootIds = roots.mapTo(linkedSetOf()) { it.id }

        itemViews.keys.toList().filterNot(rootIds::contains).forEach { id ->
            itemViews.remove(id)?.let(layer::removeView)
        }

        roots.forEach { record ->
            val prior = itemViews[record.id]
            val needsFreshFolderPreview = record.kind == DesktopItemKind.Folder || rebuildAll
            val view = if (prior == null || needsFreshFolderPreview) {
                if (prior != null) layer.removeView(prior)
                buildRootItem(record).also { created ->
                    itemViews[record.id] = created
                    layer.addView(
                        created,
                        FrameLayout.LayoutParams(metrics.itemWidth, metrics.itemHeight).apply {
                            leftMargin = record.x
                            topMargin = record.y
                        },
                    )
                }
            } else {
                prior
            }

            val params = view.layoutParams as FrameLayout.LayoutParams
            params.width = metrics.itemWidth
            params.height = metrics.itemHeight
            params.leftMargin = record.x
            params.topMargin = record.y
            view.layoutParams = params
            val old = oldPositions[record.id]
            if (animate && old != null && (old.first.roundToInt() != record.x || old.second.roundToInt() != record.y)) {
                // view.x 是「父容器内绝对坐标」，而 record.x 是内容区（层 padding 之内）的边距，
                // 两者相差 layer.paddingLeft/Top，换算漏掉就会让重排动画整体偏一段。
                view.translationX = old.first - layer.paddingLeft - record.x
                view.translationY = old.second - layer.paddingTop - record.y
                view.animate()
                    .translationX(0f)
                    .translationY(0f)
                    .setDuration(AppMotion.duration(context, MotionTokens.ContentSwitchMs))
                    .setInterpolator(MotionTokens.EaseInOut)
                    .start()
                android.util.Log.i("AndroiddesktopDesktopItems", "reflow id=${record.id} from=${old.first.roundToInt()},${old.second.roundToInt()} to=${record.x},${record.y}")
            }
            if (popId == record.id) popItem(view)
        }
    }

    fun createFolder() {
        val field = createDesktopMaterialTextField(
            context,
            context.getString(R.string.desktop_folder_name_hint),
            context.getString(R.string.desktop_folder_default_name),
        )
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_new_folder),
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("create", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                    val title = field.input.text?.toString().orEmpty().trim()
                    if (title.isBlank()) {
                        field.layout.error = context.getString(R.string.desktop_folder_name_hint)
                        return@DesktopMaterialDialogAction
                    }
                    field.layout.error = null
                    val position = nextRootPosition()
                    val folderId = store.addFolder(title, position.first, position.second)
                    refresh(popId = folderId)
                    handle.dismiss()
                },
                preferredHeightDp = 270,
            )
        )
    }

    fun addAppToDesktop() = showAppPicker(parentFolderId = null)

    /**
     * 首次运行时把可用应用铺到桌面上，让移动模式一进来就是「图标摆在桌面上」的常规形态。
     * 只铺当前屏幕放得下的数量，之后由用户自行增删或整理。
     */
    fun seedIfEmpty(apps: List<DesktopApp>): Boolean {
        if (store.load().isNotEmpty()) return false
        val grid = currentMetrics()
        val capacity = (grid.columns * grid.rows).coerceAtLeast(1)
        val picks = apps
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
            .take(capacity)
        if (picks.isEmpty()) return false
        picks.forEachIndexed { index, app ->
            store.addApp(
                app = app,
                parentFolderId = null,
                x = grid.x(index),
                y = grid.y(index),
            )
        }
        refresh(animate = false)
        return true
    }

    private data class GridCell(val col: Int, val row: Int)

    private class RootGridMetrics(
        val columns: Int,
        val rows: Int,
        val itemWidth: Int,
        val itemHeight: Int,
        val gap: Int,
        val padding: Int,
    ) {
        val pitchX: Int get() = itemWidth + gap
        val pitchY: Int get() = itemHeight + gap
        fun x(index: Int): Int = padding + (index % columns) * pitchX
        fun y(index: Int): Int = padding + (index / columns) * pitchY
        /**
         * 按列号/行号取格子的左上角。
         * x()/y() 收的是「线性下标」，直接把 row 传进 y() 会被当成下标再除以 columns，
         * 结果第 0..5 行全部落回 y=padding（拖动落点错位、图标叠在一起就是这么来的）。
         */
        fun colX(col: Int): Int = padding + col * pitchX
        fun rowY(row: Int): Int = padding + row * pitchY
        /** 把任意像素坐标吸附到最近的格子，越界一律夹到首/末格。 */
        fun cellAt(px: Float, py: Float): GridCell {
            val col = ((px - padding + pitchX / 2f) / pitchX).toInt().coerceIn(0, columns - 1)
            val row = ((py - padding + pitchY / 2f) / pitchY).toInt().coerceIn(0, rows - 1)
            return GridCell(col, row)
        }
    }

    private fun rootGridMetrics(): RootGridMetrics = currentMetrics()

    fun arrange() = applyGrid()

    private fun buildRootItem(record: DesktopItemRecord): View {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            isLongClickable = true
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            contentDescription = record.title
            tag = record.id
        }

        val metrics = currentMetrics()
        val labelLines = labelLineCount(metrics)
        val iconSide = iconSidePx(metrics, labelLines)
        val iconView = if (record.kind == DesktopItemKind.Folder) {
            buildFolderPreview(record, iconSide)
        } else {
            val app = resolveApp(record.packageName)
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
                setImageDrawable(app?.let(resolveIcon) ?: DefaultAppIconDrawable(record.title, record.title.take(1), record.packageName))
            }
        }
        container.addView(iconView, LinearLayout.LayoutParams(iconSide, iconSide))
        container.addView(TextView(context).apply {
            text = record.title
            textSize = 11f
            maxLines = labelLines
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Material3Tokens.OnSurface)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        installGestures(container, record.id)
        container.setOnContextClickListener {
            currentRecord(record.id)?.let { current -> showItemMenu(current, container) }
            true
        }
        return container
    }

    /**
     * 图标框跟随格子尺寸：格子越窄，图标越小，但至少保留一个可点的触控目标。
     * 标签行数与图标框一起算，否则缩格子时第二行标签会被裁掉半个字
     * （顶部栏和 Dock 占位后，桌面格子会明显变矮）。
     */
    private fun iconLayoutParams(): LinearLayout.LayoutParams {
        val metrics = currentMetrics()
        val side = iconSidePx(metrics, labelLineCount(metrics))
        return LinearLayout.LayoutParams(side, side)
    }

    /** 11sp 文字：两行约需 dp(24)，一行约需 dp(14)。容器上下内边距各 dp(2)。 */
    private fun labelLineCount(metrics: RootGridMetrics): Int {
        val innerHeight = (metrics.itemHeight - dp(4)).coerceAtLeast(dp(20))
        return if (innerHeight - dp(24) >= dp(34)) 2 else 1
    }

    private fun iconSidePx(metrics: RootGridMetrics, labelLines: Int): Int {
        val innerHeight = (metrics.itemHeight - dp(4)).coerceAtLeast(dp(20))
        val labelBudget = if (labelLines == 2) dp(24) else dp(14)
        return minOf(metrics.itemWidth - dp(12), innerHeight - labelBudget).coerceAtLeast(dp(20))
    }

    private fun buildFolderPreview(folder: DesktopItemRecord, side: Int): View {
        val preview = FrameLayout(context).apply {
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 230),
                (side * 16 / 56).coerceAtLeast(dp(6)),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
                dp(1).coerceAtLeast(1),
            )
            clipToOutline = true
        }
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }.take(4)
        if (children.isEmpty()) {
            val glyph = (side * 34 / 56).coerceAtLeast(dp(12))
            preview.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setImageDrawable(AppCompatResources.getDrawable(context, R.drawable.ic_folder_24))
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            }, FrameLayout.LayoutParams(glyph, glyph, Gravity.CENTER))
        } else {
            // 2x2 缩略图按图标框等比缩放：图标框会随格子变窄，写死 dp 会溢出框外。
            val size = (side * 22 / 56).coerceAtLeast(dp(8))
            val gap = (side * 3 / 56).coerceAtLeast(1)
            val total = size * 2 + gap
            val start = (side - total) / 2
            children.forEachIndexed { index, child ->
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = child.title
                    setImageDrawable(
                        iconFor(child.packageName, child.title)
                            ?: DefaultAppIconDrawable(child.title, child.title.take(1), child.packageName),
                    )
                }
                folderIconViews[image] = child.packageName
                preview.addView(
                    image,
                    FrameLayout.LayoutParams(size, size).apply {
                        leftMargin = start + (index % 2) * (size + gap)
                        topMargin = start + (index / 2) * (size + gap)
                    },
                )
            }
        }
        return preview
    }

    private fun installGestures(view: View, recordId: String) {
        var dragged = false
        var longPressed = false
        var hoverTargetId: String? = null
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            // 用 onSingleTapUp 而不是 onSingleTapConfirmed：图标只有「单击打开」一个手势，
            // 没有双击动作，而 onSingleTapConfirmed 必须等完双击超时（约 300ms）才回调，
            // 表现为「点了没反应、过一会儿才弹面板」。这里在抬手当帧就打开。
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!dragged && !longPressed) currentRecord(recordId)?.let { openRecord(it, view) }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (dragged) return
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                pulseLongPress(view, recordId)
                android.util.Log.i("AndroiddesktopDesktopItems", "longPress id=$recordId")
            }

            // 拖动位移只认 rawX/rawY：GestureDetector 的 distanceX/Y 是「视图本地坐标」差值，
            // 图标被手指带动后本地坐标会同步回退，用增量累加只能走到实际位移的一半左右，
            // 表现就是图标永远追不上手指（不跟手）。
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean = false
        })

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragged = false
                    longPressed = false
                    hoverTargetId = null
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = view.x
                    startY = view.y
                    view.animate().scaleX(MotionTokens.PressScale).scaleY(MotionTokens.PressScale)
                        .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                        .setInterpolator(MotionTokens.EaseOut).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragged && hypot(dx, dy) >= touchSlop) {
                        dragged = true
                        beginDrag(view, recordId)
                    }
                    if (dragged) {
                        // 拖动中图标被放大到 dragLiftScale，scaleX/Y 是围绕中心放大的，
                        // 所以可视范围比 view.width/height 每边各多出 width*(scale-1)/2。
                        // 不把这部分算进去的话，图标贴到屏幕下边缘时会有约 9px 露到可视区外面。
                        val lift = (dragLiftScale - 1f) / 2f
                        val bleedX = view.width * lift
                        val bleedY = view.height * lift
                        val minX = layer.paddingLeft + bleedX
                        val minY = layer.paddingTop + bleedY
                        val maxX = (layer.width - layer.paddingRight - view.width - bleedX)
                            .coerceAtLeast(minX)
                        val maxY = (layer.height - layer.paddingBottom - view.height - bleedY)
                            .coerceAtLeast(minY)
                        view.x = (startX + dx).coerceIn(minX, maxX)
                        view.y = (startY + dy).coerceIn(minY, maxY)
                        val centerX = view.x + view.width / 2f
                        val centerY = view.y + view.height / 2f
                        val target = findDropTarget(recordId, centerX, centerY)
                        if (target?.id != hoverTargetId) {
                            setHoverTarget(hoverTargetId, false)
                            hoverTargetId = target?.id
                            setHoverTarget(hoverTargetId, true)
                            if (hoverTargetId != null) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            android.util.Log.i("AndroiddesktopDesktopItems", "hover source=$recordId target=${hoverTargetId ?: "none"}")
                        }
                        applyGiveWay(recordId, hoverTargetId, centerX, centerY)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        val source = currentRecord(recordId)
                        val target = hoverTargetId?.let(::currentRecord)
                        clearHoverAndGiveWay(recordId)
                        if (source != null) finishDrag(source, view, target)
                        hoverTargetId = null
                    } else if (longPressed) {
                        // 长按期间没有产生位移，抬起时才弹菜单：拖动优先于菜单。
                        currentRecord(recordId)?.let { showItemMenu(it, view) }
                    } else {
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    if (dragged || dragBlur != null) {
                        restoreItems(view)
                        detachDragBlur()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    clearHoverAndGiveWay(recordId)
                    currentRecord(recordId)?.let { current ->
                        view.animate().x(current.x.toFloat()).y(current.y.toFloat()).scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    if (dragged || dragBlur != null) {
                        restoreItems(view)
                        detachDragBlur()
                    }
                    dragged = false
                    hoverTargetId = null
                }
            }
            val handled = detector.onTouchEvent(event)
            handled || dragged || longPressed
        }
    }

    private fun beginDrag(view: View, recordId: String) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        view.bringToFront()
        view.elevation = dp(10).toFloat()
        view.animate().scaleX(dragLiftScale).scaleY(dragLiftScale)
            .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
            .setInterpolator(MotionTokens.EaseOut).start()
        attachDragBlur()
        recedeOtherItems(view)
        android.util.Log.i("AndroiddesktopDesktopItems", "dragStart id=$recordId")
    }

    /**
     * 拖动时的背景高斯模糊。模糊目标是「只包住壁纸」的 wallpaperBlurTarget，
     * BlurView 挂在它外面（desktopBlurTarget 的索引 1：壁纸之上、图标层之下），
     * 于是整屏铺满、图标保持清晰，也不会出现 BlurView 落进自己模糊目标的自引用。
     * 模糊只淡入一次、不做逐帧透明度动画，避免整屏重绘带来的掉帧。
     */
    private fun attachDragBlur() {
        if (dragBlur != null || AppMotion.reducedMotion(context)) return
        val target = blurTarget as? ViewGroup ?: return
        val blur = BlurView(context).apply {
            alpha = 0f
            setBackgroundColor(Color.TRANSPARENT)
            setupWith(wallpaperBlurTarget)
                .setBlurRadius(dragBlurRadius)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 64))
                .setBlurEnabled(true)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val index = if (target.childCount > 1) 1 else 0
        target.addView(blur, index, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        blur.animate().alpha(1f)
            .setDuration(AppMotion.duration(context, MotionTokens.ContentSwitchMs))
            .setInterpolator(MotionTokens.EaseOut).start()
        dragBlur = blur
        android.util.Log.i("AndroiddesktopDesktopItems", "dragBlur on index=$index")
    }

    private fun detachDragBlur() {
        val blur = dragBlur ?: return
        dragBlur = null
        blur.animate().alpha(0f)
            .setDuration(AppMotion.duration(context, MotionTokens.ContentSwitchMs))
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction { (blur.parent as? ViewGroup)?.removeView(blur) }
            .start()
        android.util.Log.i("AndroiddesktopDesktopItems", "dragBlur off")
    }

    /** 其余图标「缩小远离」：焦点只留在被拖动的那一枚上。 */
    private fun recedeOtherItems(except: View) {
        if (AppMotion.reducedMotion(context)) return
        val duration = AppMotion.duration(context, MotionTokens.StateMs)
        itemViews.values.forEach { other ->
            if (other === except || other.parent !== layer) return@forEach
            other.animate().scaleX(dragRecedeScale).scaleY(dragRecedeScale).alpha(dragRecedeAlpha)
                .setDuration(duration).setInterpolator(MotionTokens.EaseOut).start()
        }
    }

    /** 松手/取消后把所有图标复位，避免停留在缩小状态；被拖动的那一枚交给落位动画处理。 */
    private fun restoreItems(except: View?) {
        val duration = AppMotion.duration(context, MotionTokens.StateMs)
        itemViews.values.forEach { other ->
            if (other === except || other.parent !== layer) return@forEach
            other.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(duration).setInterpolator(MotionTokens.EaseOut).start()
        }
    }

    private fun findDropTarget(sourceId: String, centerX: Float, centerY: Float): DesktopItemRecord? {
        val source = currentRecord(sourceId) ?: return null
        if (source.kind != DesktopItemKind.App || source.parentFolderId != null) return null
        var best: DesktopItemRecord? = null
        var bestDistance = Float.MAX_VALUE
                val records = store.load()
        records.asSequence()
            .filter { it.id != sourceId && it.parentFolderId == null }
            .filter { candidate ->
                when (candidate.kind) {
                    DesktopItemKind.Folder -> records.none { child ->
                        child.parentFolderId == candidate.id &&
                            child.kind == DesktopItemKind.App &&
                            child.packageName == source.packageName
                    }
                    DesktopItemKind.App -> candidate.packageName != source.packageName
                }
            }
            .forEach { candidate ->
                val target = itemViews[candidate.id] ?: return@forEach
                val targetX = target.x + target.translationX + target.width / 2f
                val targetY = target.y + target.translationY + target.height / 2f
                val distance = hypot(centerX - targetX, centerY - targetY)
                val radius = max(dp(54).toFloat(), min(target.width, target.height) * 0.7f)
                if (distance <= radius && distance < bestDistance) {
                    best = candidate
                    bestDistance = distance
                }
            }
        return best
    }

    private fun applyGiveWay(sourceId: String, targetId: String?, centerX: Float, centerY: Float) {
        val reach = dp(170).toFloat()
        val maxShift = dp(18).toFloat()
        itemViews.forEach { (id, item) ->
            if (id == sourceId || id == targetId) return@forEach
            val dx = item.x + item.width / 2f - centerX
            val dy = item.y + item.height / 2f - centerY
            val distance = hypot(dx, dy)
            val factor = (1f - distance / reach).coerceIn(0f, 1f)
            val length = max(distance, 1f)
            val shiftX = dx / length * maxShift * factor
            val shiftY = dy / length * maxShift * factor
            item.animate().translationX(shiftX).translationY(shiftY)
                .setDuration(AppMotion.duration(context, 90L))
                .setInterpolator(MotionTokens.EaseOut).start()
        }
    }

    private fun setHoverTarget(id: String?, active: Boolean) {
        val target = id?.let(itemViews::get) ?: return
        val scale = if (active) 1.12f else 1f
        target.animate().scaleX(scale).scaleY(scale)
            .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
            .setInterpolator(MotionTokens.EaseOut).start()
    }

    private fun clearHoverAndGiveWay(sourceId: String) {
        itemViews.forEach { (id, item) ->
            if (id != sourceId) {
                item.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                    .setInterpolator(MotionTokens.EaseOut).start()
            }
        }
    }

    private fun finishDrag(source: DesktopItemRecord, sourceView: View, target: DesktopItemRecord?) {
        val metrics = currentMetrics()
        when {
                        target == null -> {
                // 松手位置吸附到最近的格子：网格铺满整屏之后「矩形互不重叠」几乎不可能成立，
                // 旧的自由落点 + 重叠判废会让每次拖动都被判 blocked 再弹回原位，看起来就是拖不动。
                val cell = metrics.cellAt(
                    sourceView.x - layer.paddingLeft,
                    sourceView.y - layer.paddingTop,
                )
                val dropX = metrics.colX(cell.col)
                val dropY = metrics.rowY(cell.row)
                val occupant = store.load().firstOrNull { item ->
                    item.id != source.id &&
                        item.parentFolderId == null &&
                        metrics.cellAt(item.x.toFloat(), item.y.toFloat()) == cell
                }
                sourceView.elevation = 0f
                if (occupant == null) {
                    store.move(source.id, dropX, dropY)
                    settleItem(sourceView, (dropX + layer.paddingLeft).toFloat(), (dropY + layer.paddingTop).toFloat())
                    android.util.Log.i("AndroiddesktopDesktopItems", "dragMove id=${source.id} x=$dropX y=$dropY")
                } else {
                    // 目标格被占用就地对调：占位者回到源图标原来的格子。
                    store.move(occupant.id, source.x, source.y)
                    store.move(source.id, dropX, dropY)
                    settleItem(sourceView, (dropX + layer.paddingLeft).toFloat(), (dropY + layer.paddingTop).toFloat())
                    itemViews[occupant.id]?.let {
                        settleItem(it, (source.x + layer.paddingLeft).toFloat(), (source.y + layer.paddingTop).toFloat())
                    }
                    android.util.Log.i(
                        "AndroiddesktopDesktopItems",
                        "dragSwap id=${source.id} -> $dropX,$dropY other=${occupant.id} -> ${source.x},${source.y}"
                    )
                }
            }
            target.kind == DesktopItemKind.Folder -> {
                animateIntoTarget(source, sourceView, target, merge = false)
            }
            target.kind == DesktopItemKind.App -> {
                animateIntoTarget(source, sourceView, target, merge = true)
            }
        }
    }

    /** 松手落位：图标平移到吸附格并复位缩放。 */
    private fun settleItem(view: View, x: Float, y: Float) {
        view.animate().x(x).y(y).scaleX(1f).scaleY(1f)
            .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
            .setInterpolator(MotionTokens.EaseOut).start()
    }

    private fun animateIntoTarget(source: DesktopItemRecord, sourceView: View, target: DesktopItemRecord, merge: Boolean) {
        val targetView = itemViews[target.id] ?: run {
            if (merge) {
                val folderId = store.mergeApps(source.id, target.id, context.getString(R.string.desktop_folder_default_name))
                refresh(popId = folderId)
            } else {
                store.moveToFolder(source.id, target.id)
                refresh(popId = target.id)
            }
            return
        }
        val endX = targetView.x + targetView.width / 2f - sourceView.width / 2f
        val endY = targetView.y + targetView.height / 2f - sourceView.height / 2f
        val commit: () -> Unit = {
            if (merge) {
                val folderId = store.mergeApps(source.id, target.id, context.getString(R.string.desktop_folder_default_name))
                refresh(popId = folderId)
                android.util.Log.i("AndroiddesktopDesktopItems", "mergeApps source=${source.id} target=${target.id} folder=$folderId")
            } else {
                store.moveToFolder(source.id, target.id)
                refresh(popId = target.id)
                android.util.Log.i("AndroiddesktopDesktopItems", "moveIntoFolder source=${source.id} folder=${target.id}")
            }
        }
        if (AppMotion.reducedMotion(context)) {
            commit()
            return
        }
        targetView.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).withEndAction {
            targetView.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(OvershootInterpolator(0.8f)).start()
        }.start()
        sourceView.animate()
            .x(endX)
            .y(endY)
            .scaleX(0.22f)
            .scaleY(0.22f)
            .alpha(0.15f)
            .setDuration(MotionTokens.ExitMs)
            .setInterpolator(MotionTokens.EaseInOut)
            .withEndAction(commit)
            .start()
    }

    private fun pulseLongPress(view: View, id: String) {
        if (AppMotion.reducedMotion(context)) return
        view.animate().cancel()
        view.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L).setInterpolator(MotionTokens.EaseOut).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(OvershootInterpolator(0.7f)).start()
        }.start()
        android.util.Log.i("AndroiddesktopDesktopItems", "longPressScale id=$id")
    }

    private fun popItem(view: View) {
        if (AppMotion.reducedMotion(context)) {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        view.alpha = 0.25f
        view.scaleX = 0.72f
        view.scaleY = 0.72f
        view.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(MotionTokens.ContentSwitchMs)
            .setInterpolator(OvershootInterpolator(0.85f)).start()
    }

    private fun openRecord(record: DesktopItemRecord, anchor: View) {
        when (record.kind) {
            DesktopItemKind.Folder -> showFolder(record, anchor)
            DesktopItemKind.App -> resolveApp(record.packageName)?.let { launchApp(it, anchor) }
        }
    }

    private fun showItemMenu(record: DesktopItemRecord, anchor: View) {
        val items = when (record.kind) {
            DesktopItemKind.Folder -> listOf(
                KotlinDesignActionMenu.Item(1, context.getString(R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) { showFolder(record, anchor) },
                KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_folder_add_app), iconRes = R.drawable.ic_folder_add_24) { showAppPicker(record.id) },
                KotlinDesignActionMenu.Item(3, context.getString(R.string.desktop_item_rename), iconRes = R.drawable.ic_edit_24) { renameItem(record) },
                KotlinDesignActionMenu.Item(4, context.getString(R.string.desktop_item_delete_folder), iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDeleteFolder(record) },
            )
            DesktopItemKind.App -> buildList {
                add(KotlinDesignActionMenu.Item(1, context.getString(R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) { openRecord(record, anchor) })
                add(KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_item_move_to_folder), iconRes = R.drawable.ic_folder_24) { chooseFolderFor(record) })
                add(KotlinDesignActionMenu.Item(3, context.getString(R.string.desktop_item_remove), iconRes = R.drawable.ic_delete_24, destructive = true) {
                    store.removeApp(record.id)
                    refresh(animate = true)
                })
            }
        }
        KotlinDesignActionMenu.show(anchor, items, Gravity.CENTER)
    }

    /**
     * 文件夹里的一个应用磁贴。图标是异步解码的：这里先绑占位图并登记到 folderIconViews，
     * 真实图标进缓存后由 refreshIcons() 按包名回填，不会像以前那样查不到应用就永远停在字母占位图。
     */
    private fun buildFolderChildTile(child: DesktopItemRecord, folderId: String): View {
        val app = resolveApp(child.packageName)
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = child.title
            setImageDrawable(
                iconFor(child.packageName, child.title)
                    ?: DefaultAppIconDrawable(child.title, child.title.take(1), child.packageName),
            )
        }
        folderIconViews[image] = child.packageName
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(6))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            isClickable = app != null
            isFocusable = app != null
            contentDescription = child.title
            addView(image, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(TextView(context).apply {
                text = child.title
                textSize = 11f
                maxLines = 2
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(Material3Tokens.OnSurface)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        if (app != null) {
            tile.setOnClickListener {
                closeFolderOverlay { launchApp(app, itemViews[folderId] ?: layer) }
            }
        }
        return tile
    }

    private fun showFolder(folder: DesktopItemRecord, anchor: View? = itemViews[folder.id]) {
        closeFolderOverlay(immediate = true)
        val currentFolder = currentRecord(folder.id)?.takeIf { it.kind == DesktopItemKind.Folder } ?: return
        val children = store.load().filter { it.parentFolderId == currentFolder.id && it.kind == DesktopItemKind.App }
        val container = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = currentFolder.title
        }
        val blur = BlurView(context).apply {
            alpha = if (AppMotion.reducedMotion(context)) 1f else 0f
            setBackgroundColor(Color.TRANSPARENT)
            setupWith(blurTarget)
                .setBlurRadius(16f)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 92))
                .setBlurEnabled(true)
            setOnClickListener { closeFolderOverlay() }
        }
        container.addView(blur, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 面板尺寸先算出来：文件夹网格的列数由它决定，写死列数会把最后一列挤出面板（图标显示不全）。
        val panelWidth = min(dp(520), (context.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(320)))
        val panelHeight = min(
            dp(if (children.size > 8) 390 else 330),
            (context.resources.displayMetrics.heightPixels - dp(72)).coerceAtLeast(dp(260)),
        )
        val tileSide = dp(96)
        val tileGap = dp(6)

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(18))
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 242),
                dp(28),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 84),
                dp(1).coerceAtLeast(1),
            )
            elevation = dp(12).toFloat()
            isClickable = true
            isFocusable = true
        }
        val titleRow = FrameLayout(context)
        titleRow.addView(TextView(context).apply {
            text = currentFolder.title
            textSize = 20f
            setTextColor(Material3Tokens.OnSurface)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.CENTER))
        titleRow.addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageDrawable(AppCompatResources.getDrawable(context, android.R.drawable.ic_menu_close_clear_cancel))
            imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(24))
            contentDescription = context.getString(android.R.string.cancel)
            setOnClickListener { closeFolderOverlay() }
        }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        panel.addView(titleRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        if (children.isEmpty()) {
            scroll.addView(TextView(context).apply {
                text = context.getString(R.string.desktop_folder_empty)
                textSize = 14f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            // 原来的 GridLayout(ALIGN_BOUNDS) 会把所有格子撑到最大子视图的尺寸，
            // 子视图自己的 104×92 被忽略、margin 变成格内偏移，于是间距忽宽忽窄、最后一列还会被裁掉
            // （表现就是「动画卡顿 + 图标显示不全」）。这里改成按面板宽度算列数的定宽行布局。
            val contentWidth = (panelWidth - dp(24) * 2 - dp(8) * 2).coerceAtLeast(tileSide)
            val columns = ((contentWidth + tileGap) / (tileSide + tileGap)).coerceIn(2, 6)
            val rows = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            children.chunked(columns).forEach { rowChildren ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                rowChildren.forEach { child ->
                    row.addView(
                        buildFolderChildTile(child, currentFolder.id),
                        LinearLayout.LayoutParams(tileSide, tileSide).apply {
                            leftMargin = tileGap / 2
                            rightMargin = tileGap / 2
                            bottomMargin = tileGap
                        },
                    )
                }
                rows.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            scroll.addView(rows, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        actions.addView(MaterialButton(context).apply {
            text = context.getString(R.string.desktop_item_move_to_desktop)
            isAllCaps = false
            setOnClickListener {
                closeFolderOverlay { chooseChildToMoveOut(currentFolder) }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        actions.addView(MaterialButton(context).apply {
            text = context.getString(R.string.desktop_folder_add_app)
            isAllCaps = false
            setOnClickListener {
                closeFolderOverlay { showAppPicker(currentFolder.id) }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { leftMargin = dp(10) })
        panel.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        container.addView(panel, FrameLayout.LayoutParams(panelWidth, panelHeight, Gravity.CENTER))
        // 起始变换必须在首帧绘制之前设好：否则第一帧先按 1.0 画一遍再跳到起始缩放，看起来就是「卡一下」。
        if (!AppMotion.reducedMotion(context)) {
            panel.alpha = 0f
            panel.scaleX = 0.92f
            panel.scaleY = 0.92f
        }
        overlayLayer.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activeFolderOverlay = container
        activeFolderBlur = blur
        activeFolderPanel = panel
        activeFolderId = currentFolder.id
        animateFolderOpen(panel, blur, anchor)
        android.util.Log.i("AndroiddesktopDesktopItems", "folderOpen id=${currentFolder.id} children=${children.size}")
    }

    private fun animateFolderOpen(panel: View, blur: BlurView, anchor: View?) {
        if (AppMotion.reducedMotion(context)) {
            blur.alpha = 1f
            panel.alpha = 1f
            panel.scaleX = 1f
            panel.scaleY = 1f
            panel.translationX = 0f
            panel.translationY = 0f
            return
        }
        // 面板尺寸要等一次布局才有，所以锚点位移放在 post 里补；缩放/透明度已经在挂载前设好，
        // 这里不再重设，避免首帧跳变。缩放只用 0.92→1 的小幅变化，不做从 0 放大的弹簧过冲。
        panel.post {
            if (panel.parent == null) return@post
            val delta = anchorDelta(anchor, panel)
            panel.translationX = delta.first
            panel.translationY = delta.second
            blur.animate().alpha(1f).setDuration(MotionTokens.ContentSwitchMs).setInterpolator(MotionTokens.EaseOut).start()
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(MotionTokens.ContentSwitchMs)
                .setInterpolator(MotionTokens.EaseOut).start()
        }
    }

    private fun closeFolderOverlay(after: () -> Unit = {}) = closeFolderOverlay(immediate = false, after = after)

    private fun closeFolderOverlay(immediate: Boolean, after: () -> Unit = {}) {
        val container = activeFolderOverlay ?: run {
            after()
            return
        }
        val panel = activeFolderPanel
        val blur = activeFolderBlur
        val folderId = activeFolderId
        val anchor = folderId?.let(itemViews::get)
        activeFolderOverlay = null
        activeFolderPanel = null
        activeFolderBlur = null
        activeFolderId = null
        val remove = {
            if (container.parent === overlayLayer) overlayLayer.removeView(container)
            folderIconViews.clear()
            android.util.Log.i("AndroiddesktopDesktopItems", "folderClose id=${folderId ?: "none"}")
            after()
        }
        if (immediate || AppMotion.reducedMotion(context) || panel == null || blur == null) {
            remove()
            return
        }
        val delta = anchorDelta(anchor, panel)
        blur.animate().alpha(0f).setDuration(MotionTokens.ExitMs).setInterpolator(MotionTokens.EaseOut).start()
        panel.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f)
            .translationX(delta.first).translationY(delta.second)
            .setDuration(MotionTokens.ExitMs).setInterpolator(MotionTokens.EaseInOut)
            .withEndAction(remove).start()
    }

    private fun anchorDelta(anchor: View?, panel: View): Pair<Float, Float> {
        if (anchor == null || !anchor.isAttachedToWindow) return 0f to 0f
        val anchorLocation = IntArray(2).also(anchor::getLocationOnScreen)
        val panelLocation = IntArray(2).also(panel::getLocationOnScreen)
        val anchorCenterX = anchorLocation[0] + anchor.width / 2f
        val anchorCenterY = anchorLocation[1] + anchor.height / 2f
        val panelCenterX = panelLocation[0] + panel.width / 2f
        val panelCenterY = panelLocation[1] + panel.height / 2f
        return (anchorCenterX - panelCenterX) to (anchorCenterY - panelCenterY)
    }

    private fun showAppPicker(parentFolderId: String?) {
        val current = store.load()
        val apps = availableApps()
            .filter { app -> app.packageName.isNotBlank() }
            .filter { app -> current.none { it.kind == DesktopItemKind.App && it.packageName == app.packageName && it.parentFolderId == parentFolderId } }
            .sortedBy { it.label.lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(context, R.string.desktop_no_available_apps, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_choose_app),
                items = apps.map { app ->
                    DesktopMaterialDialogItem(app.label, onClick = { _ ->
                        val position = if (parentFolderId == null) nextRootPosition() else 0 to 0
                        store.addApp(app, parentFolderId, position.first, position.second)
                        refresh(animate = true, popId = parentFolderId)
                        if (parentFolderId != null) {
                            store.load().firstOrNull { it.id == parentFolderId }?.let { folder ->
                                itemViews[parentFolderId]?.post { showFolder(folder, itemViews[parentFolderId]) }
                            }
                        }
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 460,
            )
        )
    }

        private fun chooseFolderFor(appItem: DesktopItemRecord) {
        val records = store.load()
        val folders = records.filter { folder ->
            folder.kind == DesktopItemKind.Folder &&
                folder.parentFolderId == null &&
                records.none { child ->
                    child.parentFolderId == folder.id &&
                        child.kind == DesktopItemKind.App &&
                        child.packageName == appItem.packageName
                }
        }
        if (folders.isEmpty()) {
            Toast.makeText(context, R.string.desktop_no_compatible_folders, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_choose_folder),
                items = folders.map { folder ->
                    DesktopMaterialDialogItem(folder.title, onClick = { _ ->
                        val sourceView = itemViews[appItem.id]
                        if (sourceView != null) animateIntoTarget(appItem, sourceView, folder, merge = false)
                        else {
                            store.moveToFolder(appItem.id, folder.id)
                            refresh(popId = folder.id)
                        }
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 400,
            )
        )
    }

    private fun chooseChildToMoveOut(folder: DesktopItemRecord) {
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }
        if (children.isEmpty()) {
            Toast.makeText(context, R.string.desktop_folder_empty, Toast.LENGTH_SHORT).show()
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_move_to_desktop),
                items = children.map { child ->
                    DesktopMaterialDialogItem(child.title, onClick = { _ ->
                        val position = nextRootPosition()
                        store.moveToFolder(child.id, null)
                        store.move(child.id, position.first, position.second)
                        refresh(animate = true, popId = child.id)
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 400,
            )
        )
    }

    private fun renameItem(record: DesktopItemRecord) {
        val field = createDesktopMaterialTextField(context, context.getString(R.string.desktop_item_rename), record.title)
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_rename),
                content = field.layout,
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("save", context.getString(android.R.string.ok), dismissAfterClick = false) { handle ->
                    val title = field.input.text?.toString().orEmpty().trim()
                    if (title.isBlank()) {
                        field.layout.error = context.getString(R.string.desktop_folder_name_hint)
                        return@DesktopMaterialDialogAction
                    }
                    field.layout.error = null
                    store.rename(record.id, title)
                    refresh(animate = true, popId = record.id)
                    handle.dismiss()
                },
                preferredHeightDp = 270,
            )
        )
    }

    private fun confirmDeleteFolder(folder: DesktopItemRecord) {
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_delete_folder),
                message = context.getString(R.string.desktop_folder_delete_confirm),
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("delete", context.getString(R.string.desktop_item_delete_folder)) {
                    store.deleteFolder(folder.id)
                    arrange()
                },
                preferredHeightDp = 270,
            )
        )
    }

    private fun currentRecord(id: String): DesktopItemRecord? = store.load().firstOrNull { it.id == id }

        private fun nextRootPosition(): Pair<Int, Int> {
        val roots = store.load().filter { it.parentFolderId == null }
        val metrics = currentMetrics()
        var index = 0
        while (true) {
            val x = metrics.x(index)
            val y = metrics.y(index)
            val overlaps = roots.any { item ->
                x < item.x + metrics.itemWidth && x + metrics.itemWidth > item.x &&
                    y < item.y + metrics.itemHeight && y + metrics.itemHeight > item.y
            }
            if (!overlaps) return x to y
            index += 1
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    companion object {
        const val DEFAULT_GRID_COLUMNS = 6
        const val DEFAULT_GRID_ROWS = 6

        /** 与设置面板滑块范围保持一致，避免用户配置越界后网格算出 0 尺寸。 */
        const val MIN_GRID_SIDE = 3
        const val MAX_GRID_SIDE = 12
    }
}
