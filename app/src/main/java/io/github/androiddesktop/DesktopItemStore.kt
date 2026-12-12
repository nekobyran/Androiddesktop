package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import io.github.androiddesktop.files.DesktopFileDrag
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.util.AtomicFile
import android.util.LruCache
import android.os.Build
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
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnPreDraw
import com.google.android.material.button.MaterialButton
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import eightbitlab.com.blurview.BlurViewFacade


import java.util.UUID
import java.util.WeakHashMap
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class DesktopItemKind {
    App,
    Folder,
    File,
}

data class DesktopItemRecord(
    val id: String,
    val kind: DesktopItemKind,
    val title: String,
    val packageName: String = "",
    val filePath: String? = null,
    val parentFolderId: String? = null,
    val x: Int = 0,
    val y: Int = 0,
    /** 条目所属的 Android 用户；应用分身靠它与包名一起构成联合身份。 */
    val userId: Int,
)

class DesktopItemStore(context: Context, profile: String = PROFILE_MOBILE) {
    private val appContext = context.applicationContext

    /**
     * 当前生效的桌面配置档。移动模式与桌面模式的桌面内容是分开的：
     * 移动模式沿用历史存储 [PREFS_NAME]，桌面模式另存一份；
     * 桌面档默认空白，移动档保留原有首次迁移行为，之后两档各自独立。
     */
    var profile: String = profile
        private set

    private var prefs = appContext.getSharedPreferences(prefsNameFor(profile), Context.MODE_PRIVATE)
    private var cachedState: String? = null
    private var cachedRecords: List<DesktopItemRecord> = emptyList()
    private val currentUserId = android.os.Process.myUid() / 100_000

    init {
        migrateLegacyItems()
    }

    /**
     * 旧键 `items` 里没有 userId，属于当前用户这一档的历史内容。新键 `items_v2` 一旦存在
     * 就是「已迁移」的边界：此时旧键只做清理，绝不覆盖当前桌面。仅当新键缺失时才用 native
     * 迁移函数补上显式 userId，单次 commit 写成新键并删除旧键；之后只读新键，不双读、不猜包名。
     */
    private fun migrateLegacyItems() {
        val legacy = prefs.getString(KEY_LEGACY_ITEMS, null)
        if (prefs.contains(KEY_ITEMS)) {
            if (legacy != null) prefs.edit().remove(KEY_LEGACY_ITEMS).commit()
            return
        }
        if (legacy == null) return
        val migrated = DesktopCoreNative.desktopItemsMigrateV1(legacy, currentUserId)
        check(
            prefs.edit().putString(KEY_ITEMS, migrated).remove(KEY_LEGACY_ITEMS).commit()
        ) { "Failed to migrate desktop items" }
    }

    /** 切换桌面配置档；返回 true 表示确实换了档，调用方需要重新加载并刷新视图。 */
    fun useProfile(next: String): Boolean {
        if (next == profile) return false
        profile = next
        prefs = appContext.getSharedPreferences(prefsNameFor(next), Context.MODE_PRIVATE)
        cachedState = null
        migrateLegacyItems()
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
        val editor = prefs.edit().putBoolean(KEY_ADOPTED, true).putString(KEY_ITEMS, source)
        other.load().forEach { record ->
            if (other.prefs.getBoolean(customTitleKey(record.id), false)) {
                editor.putBoolean(customTitleKey(record.id), true)
            }
        }
        check(editor.commit()) { "Failed to persist desktop items" }
        return true
    }

    fun load(): List<DesktopItemRecord> {
        val state = rawState()
        if (state == cachedState) return cachedRecords
        val ids = DesktopCoreNative.desktopItemIds(state)
        val titles = DesktopCoreNative.desktopItemTitles(state)
        val packages = DesktopCoreNative.desktopItemPackages(state)
        val filePaths = DesktopCoreNative.desktopItemFilePaths(state)
        val parents = DesktopCoreNative.desktopItemParents(state)
        val data = DesktopCoreNative.desktopItemData(state)
        require(
            titles.size == ids.size &&
                packages.size == ids.size &&
                filePaths.size == ids.size &&
                parents.size == ids.size &&
                data.size == ids.size * 4
        ) { "Desktop item state shape mismatch" }
        return List(ids.size) { index ->
            val offset = index * 4
            DesktopItemRecord(
                id = ids[index],
                kind = DesktopItemKind.entries[data[offset]],
                title = titles[index],
                packageName = packages[index],
                filePath = filePaths[index].takeIf { it.isNotEmpty() },
                parentFolderId = parents[index].takeIf { it.isNotEmpty() },
                x = data[offset + 1],
                y = data[offset + 2],
                userId = data[offset + 3],
            )
        }.filterNot { RecycleBinStore.isSystemObjectId(it.id) }
            .also { records -> cachedState = state; cachedRecords = records }
    }

    fun addFolder(title: String, x: Int, y: Int): String {
        val folderId = UUID.randomUUID().toString()
        transition(
            action = ACTION_ADD_FOLDER,
            id = folderId,
            title = title,
            userId = SHARED_STORAGE_USER,
            value0 = x,
            value1 = y,
        )
        return folderId
    }

    fun addApp(app: DesktopApp, parentFolderId: String?, x: Int, y: Int): String {
        val id = UUID.randomUUID().toString()
        transition(
            action = ACTION_ADD_APP,
            id = id,
            title = app.label,
            packageName = app.packageName,
            userId = app.userId,
            parentFolderId = parentFolderId.orEmpty(),
            value0 = x,
            value1 = y,
        )
        return id
    }

    fun addFile(path: String, title: String, parentFolderId: String?, x: Int, y: Int): String {
        require(path.isNotBlank()) { "Desktop file path is required" }
        val id = UUID.randomUUID().toString()
        transition(
            action = ACTION_ADD_FILE,
            id = id,
            title = title.ifBlank { java.io.File(path).name.ifBlank { path } },
            filePath = path,
            userId = SHARED_STORAGE_USER,
            parentFolderId = parentFolderId.orEmpty(),
            value0 = x,
            value1 = y,
        )
        return id
    }

    fun rename(id: String, title: String) {
        transition(ACTION_RENAME, id = id, title = title)
        check(prefs.edit().putBoolean(customTitleKey(id), true).commit())
    }

    /** Only matching automatic app shortcuts follow a new application label. */
    fun renameFollowingApp(packageName: String, userId: Int, oldLabel: String, newLabel: String) {
        if (oldLabel == newLabel) return
        load().filter { record ->
            record.kind == DesktopItemKind.App && record.packageName == packageName &&
                record.userId == userId && record.title == oldLabel &&
                !prefs.getBoolean(customTitleKey(record.id), false)
        }.forEach { record -> transition(ACTION_RENAME, id = record.id, title = newLabel) }
    }

    private val iconCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun iconFile(id: String, targetProfile: String) =
        java.io.File(appContext.filesDir, "desktop/icons/$targetProfile/$id.png")

    private fun hasIcon(id: String, targetProfile: String): Boolean {
        val path = iconFile(id, targetProfile)
        return path.isFile || java.io.File(path.path + ".bak").isFile
    }

    fun hasIcon(id: String): Boolean = hasIcon(id, profile)

    fun iconDrawable(id: String, targetProfile: String = profile): Drawable? {
        val key = "$targetProfile/$id"
        val bitmap = iconCache.get(key) ?: (if (hasIcon(id, targetProfile)) runCatching {
            AtomicFile(iconFile(id, targetProfile)).openRead().use { BitmapFactory.decodeStream(it) }
        }.getOrNull() else null)?.also {
            iconCache.put(key, it)
        } ?: return null
        return BitmapDrawable(appContext.resources, bitmap)
    }

    fun saveIcon(id: String, uri: Uri, targetProfile: String = profile): Drawable {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法读取图片" }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
        val source = appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw java.io.IOException("无法读取图片")
        return saveIcon(id, source, targetProfile)
    }

    /** 外部来源（如从 EXE 提取的图标）直接写位图；是否覆盖已有图标由调用方决定。 */
    fun saveIcon(id: String, source: Bitmap, targetProfile: String = profile): Drawable {
        val largest = max(source.width, source.height)
        val bitmap = if (largest > 256) Bitmap.createScaledBitmap(
            source,
            (source.width * 256L / largest).toInt().coerceAtLeast(1),
            (source.height * 256L / largest).toInt().coerceAtLeast(1),
            true,
        ) else source
        if (bitmap !== source) source.recycle()
        val path = iconFile(id, targetProfile)
        check(path.parentFile?.isDirectory == true || path.parentFile?.mkdirs() == true) { "无法创建图标目录" }
        val file = AtomicFile(path)
        val output = file.startWrite()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "无法保存图标" }
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        iconCache.put("$targetProfile/$id", bitmap)
        return BitmapDrawable(appContext.resources, bitmap)
    }

    fun retargetFile(oldPath: String, newPath: String, editedId: String, newTitle: String) {
        val oldName = java.io.File(oldPath).name
        for (targetProfile in listOf(PROFILE_MOBILE, PROFILE_DESKTOP)) {
            val targetPrefs = appContext.getSharedPreferences(prefsNameFor(targetProfile), Context.MODE_PRIVATE)
            val raw = targetPrefs.getString(KEY_ITEMS, null) ?: continue
            val items = org.json.JSONArray(raw)
            var changed = false
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                if (item.optString("filePath") != oldPath) continue
                item.put("filePath", newPath)
                if (item.optString("id") == editedId || item.optString("title") == oldName) item.put("title", newTitle)
                changed = true
            }
            if (changed) check(targetPrefs.edit().putString(KEY_ITEMS, items.toString()).commit())
        }
    }

    fun move(id: String, x: Int, y: Int) = transition(ACTION_MOVE, id = id, value0 = x, value1 = y)

    fun moveToFolder(id: String, folderId: String?) =
        transition(ACTION_MOVE_TO_FOLDER, id = id, parentFolderId = folderId.orEmpty())

    fun mergeItems(sourceId: String, targetId: String, folderTitle: String): String {
        val folderId = UUID.randomUUID().toString()
        transition(
            action = ACTION_MERGE_ITEMS,
            id = sourceId,
            title = folderTitle,
            packageName = folderId,
            parentFolderId = targetId,
        )
        return folderId
    }
    fun removeItem(id: String) = transition(ACTION_REMOVE_ITEM, id = id)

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
        userId: Int = currentUserId,
        filePath: String = "",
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
            userId,
            filePath,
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
        /** 当前桌面条目键；每条记录都带显式 userId。 */
        const val KEY_ITEMS = "items_v2"

        /** 旧条目键（无 userId）；只在 Store 初始化与 useProfile 换档时迁移一次。 */
        const val KEY_LEGACY_ITEMS = "items"

        /** 文件夹与文件存在共享存储里，身份一律记在 user 0；只有应用条目跟随安装用户。 */
        const val SHARED_STORAGE_USER = 0

        /** 该档是否已经做过一次「从别的档搬过来」的初始化，避免用户清空桌面后被再次填满。 */
        const val KEY_ADOPTED = "profile_adopted"

        /** 移动模式的桌面，沿用历史存储，保证老装机器的桌面内容不丢。 */
        const val PROFILE_MOBILE = "mobile"

        /** 桌面模式的桌面；与移动模式完全分开存储。 */
        const val PROFILE_DESKTOP = "desktop"

        private fun customTitleKey(id: String) = "custom_title:$id"

        private fun prefsNameFor(profile: String): String =
            if (profile == PROFILE_MOBILE) PREFS_NAME else "$PREFS_NAME.$profile"

        const val ACTION_ADD_FOLDER = 0
        const val ACTION_ADD_APP = 1
        const val ACTION_RENAME = 2
        const val ACTION_MOVE = 3
        const val ACTION_MOVE_TO_FOLDER = 4
        const val ACTION_REMOVE_ITEM = 5
        const val ACTION_DELETE_FOLDER = 6
        const val ACTION_ARRANGE_ROOT = 7
        const val ACTION_MERGE_ITEMS = 8
        const val ACTION_ADD_FILE = 9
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
    /** 按联合身份 instanceKey（`package@userId`）解析应用。 */
    private val resolveApp: (String) -> DesktopApp?,
    private val resolveIcon: (DesktopApp) -> Drawable,
    private val launchApp: (DesktopApp, View) -> Unit,
    private val launchFile: (String, String, Boolean) -> Unit,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onProperties: (DesktopItemRecord) -> Unit = {},
    /** 需求 06：拖到桌面应用图标上时，用该应用打开被拖入的文件。 */
    private val launchFileWithApp: (path: String, title: String, packageName: String) -> Unit = { _, _, _ -> },
    /**
     * 需求 06：文件被拖到桌面「应用」磁贴上时的落点回调。
     * 宿主接线到 DesktopFileDropController.openWithPackage；为 null 时回退 [launchFileWithApp] 的既有行为。
     * 参数顺序为 (filePath, packageName, title)。
     */
    private val onFileDroppedOnApp: ((filePath: String, packageName: String, title: String) -> Unit)? = null,
    /**
     * 需求 06：「打开方式」菜单（id=5）回调，宿主接线到应用内 4 列卡片选择器。
     * 为 null 时保持原有 launchFile(path, title, choose = true) 行为。
     */
    private val onOpenWithChooser: ((filePath: String, title: String) -> Unit)? = null,
    /**
     * 移动模式桌面网格的列数与行数。默认 6 × 6，可在设置面板里改。
     * 只影响桌面图标层的排布，与启动台（Launchpad）的网格互相独立。
     */
    private val gridColumns: () -> Int = { DEFAULT_GRID_COLUMNS },
    private val gridRows: () -> Int = { DEFAULT_GRID_ROWS },
    private val visibleItem: (DesktopItemRecord) -> Boolean = { true },
    private val mobileDrag: () -> Boolean = { false },
    /** 桌面回收站（需求 05）。默认自建一个，宿主可注入共享实例。 */
    private val recycleBin: RecycleBinStore = RecycleBinStore(context),
    /** 移动桌面编辑栏的“小组件”入口由宿主接入组件选择器。 */
    private val onAddMobileWidget: () -> Unit = {},
    /** 桌面模式没有文件夹浮层，由宿主打开对应的文件管理器窗口。 */
    private val onOpenDesktopFolder: (DesktopItemRecord) -> Unit = {},
) {
    private val preferredGap = dp(8)
    private val gridPadding = dp(12)

    /** 按用户配置的行列数复算格子尺寸，保证整屏放得下且图标不被裁切。 */
    private fun currentMetrics(): RootGridMetrics {
        val width = layer.width.takeIf { it > 0 } ?: dp(900)
        val height = layer.height.takeIf { it > 0 } ?: dp(600)
        val columns = gridColumns().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        val requestedRows = gridRows().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        val rootCount = if (mobileDrag()) store.load().count { it.parentFolderId == null } else 0
        val rows = max(requestedRows, (rootCount + columns - 1) / columns)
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
     * 移动档第一次启用且为空时可从旧档复制内容（见 [DesktopItemStore.adoptItemsFrom]），
     * 桌面档默认空白，保留用户已经添加的条目。
     * 返回 true 表示确实换了档，此时已经重新刷新过视图。
     */
    fun switchProfile(profile: String): Boolean {
        val previousProfile = store.profile
        if (!store.useProfile(profile)) return false
        // 配置档切换后旧选中项已经不在当前桌面，必须同步退出批选。
        mobileSelection?.finish()
        // 桌面档保持独立并默认为空；仅移动档沿用首次迁移行为。
        selectedIds = emptySet()
        if (profile != DesktopItemStore.PROFILE_DESKTOP && store.adoptItemsFrom(DesktopItemStore(layer.context, previousProfile))) {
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
        if (recycleBinView != null) syncRecycleBinIcon()
        mobileSelection?.onHostLayoutChanged()
    }

    /**
     * 顶栏 / Dock 的让位内边距变化后重算网格。
     * padding 不改变层的宽高，onLayerSizeChanged() 收不到通知，必须单独走这一条。
     */
    internal fun onChromeInsetsChanged() {
        if (layer.width <= 0 || layer.height <= 0) return
        val signature = gridSignature(currentMetrics())
        val gridWillReflow = !gridAppliedAtSize || signature != lastGridSignature
        reflowIfMetricsChanged()
        // 网格步长没变时 applyGrid 不会跑，回收站仍要按新 padding 重新钳位。
        if (!gridWillReflow) syncRecycleBinIcon()
        mobileSelection?.onHostLayoutChanged()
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
            if (record.kind == DesktopItemKind.Folder) return@forEach
            val view = itemViews[record.id] ?: return@forEach
            val image = (view as? ViewGroup)?.getChildAt(0) as? ImageView ?: return@forEach
            val custom = customIcon(record)
            val drawable = custom ?: if (record.kind == DesktopItemKind.App) iconFor(record) else return@forEach
            if (custom != null) image.imageTintList = null
            if (image.drawable !== drawable) image.setImageDrawable(drawable)
        }
        // 打开中的文件夹面板同样要换成真实图标，否则里面会一直停在字母占位图。
        folderIconViews.entries.toList().forEach { (image, instanceKey) ->
            val drawable = iconFor(
                packageNameOf(instanceKey),
                userIdOf(instanceKey),
                image.contentDescription?.toString().orEmpty(),
            ) ?: return@forEach
            if (image.drawable !== drawable) image.setImageDrawable(drawable)
        }
    }

    /**
     * 图标解析：查得到应用就用真实图标；查不到时用包名合成一个 DesktopApp 再解析，
     * 让异步图标加载照常被触发（占位图随后会被真实图标替换），而不是永久停在字母占位图上。
     */
    private fun iconFor(record: DesktopItemRecord): Drawable? =
        customIcon(record) ?: iconFor(record.packageName, record.userId, record.title)

    private fun customIcon(record: DesktopItemRecord): Drawable? = store.iconDrawable(record.id)

    private fun iconFor(packageName: String, userId: Int, label: String): Drawable? {
        if (packageName.isBlank()) return null
        val app = resolveApp(instanceKeyFor(packageName, userId))
            ?: DesktopApp(label, packageName, label.take(1), "", userId)
        return resolveIcon(app)
    }

    /** File items use bundled Material symbols; no thumbnail bitmap is held by desktop views. */
    private fun buildLeafIcon(record: DesktopItemRecord): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = null
        val custom = customIcon(record)
        if (custom != null) {
            setImageDrawable(custom)
            return@apply
        }
        when (record.kind) {
            DesktopItemKind.App -> setImageDrawable(
                iconFor(record)
                    ?: DefaultAppIconDrawable(record.title, record.title.take(1), record.packageName),
            )
            DesktopItemKind.File -> {
                setImageResource(DesktopFileIcons.iconRes(record.filePath.orEmpty()))
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            }
            DesktopItemKind.Folder -> error("Folder uses its preview")
        }
    }

    private val itemViews = linkedMapOf<String, View>()
    private var selectedIds: Set<String> = emptySet()
    fun selectionViews(): Map<String, View> = itemViews
    private var mobileSelection: MobileDesktopSelection? = null

    fun setSelectedItems(ids: Set<String>) {
        if (mobileSelection?.isActive == true) return
        selectedIds = ids
    }

    /**
     * 移动模式长按空白处进入批选。桌面为空时也进入编辑，编辑栏仍可添加小组件。
     * 工具栏、勾选反馈和批量动作都在 [MobileDesktopSelection] 内，选中集合同步到 selectedIds，
     * 现有组拖动逻辑因此可以直接复用。
     */
    fun beginMobileSelection(): Boolean {
        if (!mobileDrag()) return false
        if (mobileSelection?.isActive == true) return true
        closeFolderOverlay(immediate = true)
        val selection = mobileSelection ?: MobileDesktopSelection(
            context = context,
            layer = layer,
            overlayLayer = overlayLayer,
            store = store,
            itemViews = { itemViews },
            selectableRecords = {
                store.load().filter(visibleItem).filter { it.parentFolderId == null }
            },
            dialogHost = dialogHost,
            onSelectionChanged = { selectedIds = it },
            onRefresh = { refresh(animate = true) },
            onDelete = { records -> moveToRecycleBin(records) },
            onAddMobileWidget = onAddMobileWidget,
            onBackdropBlurChanged = { active ->
                mobileSelectionBlur = active
                updateWallpaperBlur()
            },
        ).also { mobileSelection = it }
        val started = selection.begin()
        if (started) {
            selectedIds = emptySet()
        }
        return started
    }

    fun isMobileSelectionActive(): Boolean =
        mobileDrag() && mobileSelection?.isActive == true

    fun endMobileSelection(): Boolean {
        val ended = mobileSelection?.finish() == true
        if (ended) selectedIds = emptySet()
        return ended
    }

    /** 桌面回收站图标视图；常驻右下角，作为批量拖放落点。 */
    private var recycleBinView: View? = null

    /** 移动桌面回收站始终可见；参数只用于拖动会话中把落点提到最前。 */
    fun setMobileRecycleBinVisible(visible: Boolean) {
        if (!mobileDrag()) return
        recycleBinView?.visibility = View.VISIBLE
        if (visible) recycleBinView?.bringToFront()
    }

    /** 回收站图标是否仍常驻在桌面（供外部拖放命中判断）。 */
    fun recycleBinAnchor(): View? = recycleBinView

    /** 桌面文件长按拖到可见回收站时，仅移除原桌面引用。 */
    fun moveDesktopFileToRecycleBinIfHit(
        recordId: String,
        path: String,
        rawX: Float,
        rawY: Float,
    ): Boolean {
        if (isMobileSelectionActive()) return false
        val bin = recycleBinView ?: return false
        if (bin.alpha <= 0f || !isOverRecycleBin(bin, rawX, rawY)) return false
        val record = store.load().firstOrNull {
            it.id == recordId && it.kind == DesktopItemKind.File && it.filePath == path
        } ?: return false
        moveToRecycleBin(listOf(record))
        return true
    }

    /** 把一组桌面条目移入回收站（仅移除桌面引用，不删源文件）。文件夹会连子孙一起收走。 */
    fun moveToRecycleBin(records: List<DesktopItemRecord>) {
        if (records.isEmpty()) return
        val all = store.load()
        val byId = all.associateBy { it.id }
        val expanded = linkedMapOf<String, DesktopItemRecord>()
        records.forEach { record ->
            if (record.kind == DesktopItemKind.Folder) {
                desktopFolderSubtree(all, record.id).forEach { expanded[it.id] = it }
            } else {
                byId[record.id]?.let { expanded[it.id] = it }
            }
        }
        if (expanded.isEmpty()) return
        recycleBin.addRecords(expanded.values)
        // 先移除叶子条目，再按由深到浅删除文件夹记录；Rust 的 removeItem 不接受 Folder。
        val expandedList = expanded.values.toList()
        expandedList.filter { it.kind != DesktopItemKind.Folder }.forEach { store.removeItem(it.id) }
        expandedList
            .filter { it.kind == DesktopItemKind.Folder }
            .sortedByDescending { desktopDepth(expandedList, it) }
            .forEach { store.deleteFolder(it.id) }
        refresh(animate = true)
        DesktopFeedback.show(overlayLayer, "已移入回收站 · ${expanded.size} 项")
    }

    /** [folderId] 及其在桌面上的全部子孙条目。 */
    private fun desktopFolderSubtree(records: List<DesktopItemRecord>, folderId: String): List<DesktopItemRecord> {
        val ids = linkedSetOf(folderId)
        var frontier = listOf(folderId)
        while (frontier.isNotEmpty()) {
            val children = records.filter { record ->
                val parent = record.parentFolderId
                parent != null && parent in frontier
            }
            frontier = children.map { it.id }.filter { ids.add(it) }
        }
        return records.filter { it.id in ids }
    }

    /** 桌面记录在子树里的深度，用于按由深到浅移除文件夹。 */
    private fun desktopDepth(entries: List<DesktopItemRecord>, entry: DesktopItemRecord): Int {
        val byId = entries.associateBy { it.id }
        var depth = 0
        var current = entry.parentFolderId
        val seen = hashSetOf<String>()
        while (current != null && seen.add(current)) {
            depth++
            current = byId[current]?.parentFolderId
        }
        return depth
    }

    private var activeFolderOverlay: FrameLayout? = null
    private var activeFolderScrim: View? = null
    private var activeFolderPanel: View? = null
    private var activeFolderId: String? = null

    /** 文件夹面板打开时的背景高斯模糊半径（px）；RenderEffect 直接挂在桌面内容树上，一层 GPU 高斯。 */
    private val DesktopBlurRadius = 56f

    /** 拖动期间的背景高斯模糊层；挂在 BlurTarget 内、图标层之前，图标因此始终绘制在模糊之上。 */
    private var dragBlur = false
    private var mobileSelectionBlur = false
    private val dragBlurRadius = 16f
    private val mobileBlurRadius = 28f
    private var mobileWallpaperBlurView: BlurView? = null
    private var mobileWallpaperBlurController: BlurViewFacade? = null
    private var folderBlurView: BlurView? = null
    private var folderBlurController: BlurViewFacade? = null
    /** 被拖起的那一枚放大到的倍数；边界钳制要按放大后的可视范围算。 */
    private val dragLiftScale = 1.08f
    private val dragRecedeScale = 0.86f
    private val dragRecedeAlpha = 0.55f

    /** 文件夹面板里的图标：图标是异步解码的，面板建好后需要能按联合身份重新绑定真实图标。 */
    private val folderIconViews = linkedMapOf<ImageView, String>()
    private var lastLayoutSignature = 0
    private var refreshGeneration = 0
    private val reflowAnimations = mutableMapOf<View, Animator>()
    private val interruptedMobileReflows = WeakHashMap<View, Int>()

    fun refresh(animate: Boolean = true, popId: String? = null) {
        // 切回桌面模式后旧批选不能再接收点击或继续挂工具栏。
        if (!mobileDrag()) mobileSelection?.finish()
        val generation = ++refreshGeneration
        val records = store.load().filter(visibleItem)
        val roots = records.filter { it.parentFolderId == null }
        val metrics = currentMetrics()
        // 格子尺寸变了就必须重建图标视图：refresh() 平时只改外框 LayoutParams，
        // 里面那个 ImageView 还留着按旧格子算出的尺寸，顶栏/Dock 让位后图标会溢出格子、压掉标签。
        val layoutSignature = 31 * (metrics.itemWidth * 1000 + metrics.itemHeight +
            iconSidePx(metrics, labelLineCount(metrics)) * 1000000 + (if (mobileDrag()) 1 else 0)) +
            (if (mobileDrag()) 0 else context.resources.displayMetrics.scaledDensity.toBits())
        val rebuildAll = layoutSignature != lastLayoutSignature
        lastLayoutSignature = layoutSignature
        val oldPositions = itemViews.mapValues { (_, view) ->
            reflowAnimations.remove(view)?.cancel()
            view.x to view.y
        }
        val rootIds = roots.mapTo(linkedSetOf()) { it.id }

        itemViews.keys.toList().filterNot(rootIds::contains).forEach { id ->
            itemViews.remove(id)?.let { removed ->
                unregisterFolderIcons(removed)
                layer.removeView(removed)
            }
        }

        roots.forEach { record ->
            val prior = itemViews[record.id]
            val needsFreshFolderPreview = record.kind == DesktopItemKind.Folder || rebuildAll ||
                (!mobileDrag() && prior != null && prior.contentDescription != record.title)
            val view = if (prior == null || needsFreshFolderPreview) {
                if (prior != null) {
                    unregisterFolderIcons(prior)
                    layer.removeView(prior)
                }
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
                prior.apply {
                    contentDescription = record.title
                    ((this as ViewGroup).getChildAt(1) as TextView).text = record.title
                }
            }

            val params = view.layoutParams as FrameLayout.LayoutParams
            params.width = metrics.itemWidth
            params.height = metrics.itemHeight
            params.leftMargin = record.x
            params.topMargin = record.y
            view.layoutParams = params
            val old = oldPositions[record.id]
            if (animate && old != null && !AppMotion.reducedMotion(context)) {
                // Apply FLIP only after layout has committed the new margins. Several refreshes in
                // one frame must share the last drawn position, never accumulate unlaid-out deltas.
                view.doOnPreDraw {
                    if (generation != refreshGeneration || itemViews[record.id] !== view ||
                        interruptedMobileReflows[view] == generation) return@doOnPreDraw
                    val dx = old.first - view.left
                    val dy = old.second - view.top
                    view.translationX = dx
                    view.translationY = dy
                    if (kotlin.math.abs(dx) < 0.5f && kotlin.math.abs(dy) < 0.5f) {
                        view.translationX = 0f
                        view.translationY = 0f
                        return@doOnPreDraw
                    }
                    val animation = AnimatorSet().apply {
                        playTogether(ObjectAnimator.ofFloat(view, View.TRANSLATION_X, dx, 0f),
                            ObjectAnimator.ofFloat(view, View.TRANSLATION_Y, dy, 0f))
                        duration = MotionTokens.ContentSwitchMs
                        interpolator = MotionTokens.EaseInOut
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                if (reflowAnimations[view] === animation) reflowAnimations.remove(view)
                            }
                        })
                    }
                    reflowAnimations[view] = animation
                    animation.start()
                }
            } else {
                view.translationX = 0f
                view.translationY = 0f
            }
            if (popId == record.id) popItem(view)
        }
        syncRecycleBinIcon()
        mobileSelection?.onHostLayoutChanged()
    }

    /**
     * 桌面回收站图标常驻右下角（需求 05）。它不属于 store 记录，因此不受网格吸附；
     * 作为批量拖放的落点，配合 [moveToRecycleBin] 把框选的项目批量收入回收站。
     */
    private fun syncRecycleBinIcon() {
        val metrics = currentMetrics()
        val iconSide = iconSidePx(metrics, labelLineCount(metrics))
        val existing = recycleBinView
        val view = existing ?: buildRecycleBinIcon(iconSide).also { created ->
            // 回收站只作为桌面系统对象挂载，不写入 store，也不进入启动器/内置 App 目录。
            recycleBinView = created
            layer.addView(created, FrameLayout.LayoutParams(iconSide, iconSide))
        }
        val margin = dp(14)
        val params = view.layoutParams as FrameLayout.LayoutParams
        val oldLeft = params.leftMargin
        val oldTop = params.topMargin
        val resized = params.width != iconSide || params.height != iconSide
        params.width = iconSide
        params.height = iconSide
        val image = (view as FrameLayout).getChildAt(0) as ImageView
        if (resized) image.layoutParams = FrameLayout.LayoutParams(iconSide, iconSide, Gravity.CENTER)
        // 层还没测量出宽高时不要落位：否则会把已保存的位置误钳到左上角并覆盖掉。
        if (layer.width > 0 && layer.height > 0) {
            val minLeft = layer.paddingLeft + margin
            val minTop = layer.paddingTop + margin
            val maxLeft = (layer.width - layer.paddingRight - iconSide - margin).coerceAtLeast(minLeft)
            val maxTop = (layer.height - layer.paddingBottom - iconSide - margin).coerceAtLeast(minTop)
            val saved = recycleBin.iconPosition()
            // 没有保存过就沿用默认右下角；窗口尺寸变化后把越界位置钳回可视区，而不是丢弃。
            val targetLeft = saved?.first?.coerceIn(minLeft, maxLeft) ?: maxLeft
            val targetTop = saved?.second?.coerceIn(minTop, maxTop) ?: maxTop
            // 保存的是层内绝对坐标；FrameLayout 会在 padding 之后再加 margin，这里必须减掉 padding。
            params.leftMargin = targetLeft - layer.paddingLeft
            params.topMargin = targetTop - layer.paddingTop
            if (saved != null && (saved.first != targetLeft || saved.second != targetTop)) {
                recycleBin.saveIconPosition(targetLeft, targetTop)
            }
        } else {
            // 首次挂载、尺寸未知时先放安全边距处，等 onLayerSizeChanged 再落位。
            params.leftMargin = margin
            params.topMargin = margin
        }
        if (resized || oldLeft != params.leftMargin || oldTop != params.topMargin) {
            view.layoutParams = params
        }
        view.visibility = View.VISIBLE
        if (layer.indexOfChild(view) != layer.childCount - 1) view.bringToFront()
    }

    private fun buildRecycleBinIcon(side: Int): View = FrameLayout(context).apply {
        contentDescription = "回收站"
        tag = RecycleBinStore.ICON_ID
        elevation = dp(4).toFloat()
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(SvgAppIconRenderer.recycleBinDrawable())
            contentDescription = "回收站"
        }, FrameLayout.LayoutParams(side, side, Gravity.CENTER))

        // 手势：位移超过 touchSlop 才算拖动；单击/长按仍打开面板，拖动松手不触发点击。
        val icon = this
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val margin = dp(14)
        val baseElevation = dp(4).toFloat()
        val dragScale = 1.06f
        var dragging = false
        var dragged = false
        var longPressed = false
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        // 长按到时打开面板；拖动会取消这个待执行任务。
        val longPressRunnable = Runnable {
            if (!dragging && !dragged) {
                longPressed = true
                icon.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showRecycleBinPanel()
            }
        }
        val settle = {
            icon.animate().scaleX(1f).scaleY(1f)
                .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                .setInterpolator(MotionTokens.EaseOut).start()
            icon.elevation = baseElevation
        }
        // 保留 click 语义（无障碍/键盘可触发），触摸路径用 performClick() 走同一条入口。
        icon.setOnClickListener { showRecycleBinPanel() }
        icon.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    dragged = false
                    longPressed = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = icon.x
                    startY = icon.y
                    icon.animate().scaleX(MotionTokens.PressScale).scaleY(MotionTokens.PressScale)
                        .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                        .setInterpolator(MotionTokens.EaseOut).start()
                    icon.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val rawDx = event.rawX - downRawX
                    val rawDy = event.rawY - downRawY
                    if (!dragging && !longPressed && hypot(rawDx, rawDy) >= touchSlop) {
                        // 进入拖动前先抢占父层事件，避免桌面框选/上下文菜单抢走这串手势。
                        parent?.requestDisallowInterceptTouchEvent(true)
                        dragging = true
                        dragged = true
                        icon.removeCallbacks(longPressRunnable)
                        icon.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        icon.bringToFront()
                        icon.animate().scaleX(dragScale).scaleY(dragScale)
                            .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                        icon.elevation = baseElevation + dp(6)
                    }
                    if (dragging) {
                        val dx = rawDx / layer.scaleX.coerceAtLeast(0.01f)
                        val dy = rawDy / layer.scaleY.coerceAtLeast(0.01f)
                        // 放大以中心为基准，可视范围每边多出 width*(scale-1)/2，一并计入钳制。
                        val lift = (dragScale - 1f) / 2f
                        val bleedX = icon.width * lift
                        val bleedY = icon.height * lift
                        val minX = (layer.paddingLeft + margin + bleedX).toFloat()
                        val minY = (layer.paddingTop + margin + bleedY).toFloat()
                        val maxX = (layer.width - layer.paddingRight - icon.width - margin - bleedX)
                            .coerceAtLeast(minX)
                        val maxY = (layer.height - layer.paddingBottom - icon.height - margin - bleedY)
                            .coerceAtLeast(minY)
                        val targetX = (startX + dx).coerceIn(minX, maxX)
                        val targetY = (startY + dy).coerceIn(minY, maxY)
                        icon.translationX = targetX - icon.left
                        icon.translationY = targetY - icon.top
                    }
                }
                MotionEvent.ACTION_UP -> {
                    icon.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        val finalLeft = icon.left + icon.translationX.roundToInt()
                        val finalTop = icon.top + icon.translationY.roundToInt()
                        // 落位后下一帧绘制前清零位移，避免松手瞬间跳一下。
                        val params = icon.layoutParams as FrameLayout.LayoutParams
                        params.leftMargin = finalLeft - layer.paddingLeft
                        params.topMargin = finalTop - layer.paddingTop
                        icon.layoutParams = params
                        icon.doOnPreDraw { icon.translationX = 0f; icon.translationY = 0f }
                        recycleBin.saveIconPosition(finalLeft, finalTop)
                        settle()
                        dragging = false
                    } else {
                        settle()
                        // 没有产生拖动的抬手才算点击；长按已经打开过面板，不再重复。
                        if (!longPressed) icon.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    icon.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        icon.translationX = 0f
                        icon.translationY = 0f
                    }
                    dragging = false
                    settle()
                }
            }
            true
        }
    }

    private fun showRecycleBinPanel() {
        val entries = recycleBin.load()
        if (entries.isEmpty()) {
            DesktopFeedback.show(overlayLayer, "回收站是空的")
            return
        }
        // 只列出顶层条目：文件夹的子孙跟随文件夹整体还原/删除，不单独出现在列表里。
        val entryIds = entries.mapTo(hashSetOf<String>()) { it.id }
        val topLevel = entries.filter { entry ->
            val parent = entry.parentFolderId
            parent == null || parent !in entryIds
        }
        val items = topLevel
            .sortedByDescending { it.deletedAt }
            .map { entry ->
                val kindLabel = when (entry.kind) {
                    DesktopItemKind.File -> "文件快捷方式"
                    DesktopItemKind.Folder -> "文件夹"
                    DesktopItemKind.App -> "应用快捷方式"
                }
                DesktopMaterialDialogItem(
                    label = "${entry.title}  ·  $kindLabel",
                    onClick = { showRecycleEntryActions(entry) },
                )
            } + DesktopMaterialDialogItem(
                label = "清空回收站（${entries.size} 项）",
                onClick = { confirmEmptyRecycleBin() },
            )
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "回收站",
                message = "删除的桌面项目在这里暂存；源文件不会被删除，除非是本应用导入的受管副本。",
                items = items,
                negativeAction = DesktopMaterialDialogAction("close", "关闭"),
                preferredHeightDp = 460,
            )
        )
    }

    /** 回收站单项操作：还原回桌面，或永久删除。 */
    private fun showRecycleEntryActions(entry: RecycleBinStore.Entry) {
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = entry.title,
                message = if (entry.kind == DesktopItemKind.Folder) {
                    "还原会把文件夹及其中的全部项目完整放回桌面（源文件始终不受影响）。"
                } else {
                    "还原会把快捷方式放回桌面（源文件始终不受影响）。"
                },
                items = listOf(
                    DesktopMaterialDialogItem("还原到桌面", onClick = { restoreFromBin(entry) }),
                    DesktopMaterialDialogItem("永久删除此项", onClick = { permanentlyDeleteFromBin(entry) }),
                ),
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                preferredHeightDp = 320,
            )
        )
    }

    /** 从回收站还原一条记录到桌面（重新生成桌面快捷方式）。文件夹会连同回收站内的子孙一起还原。 */
    private fun restoreFromBin(entry: RecycleBinStore.Entry) {
        // 文件夹本身是根项，只受根网格限制；子孙在文件夹内不受网格限制。
        // 桌面已满时不还原、也不从回收站移除，避免项目凭空消失。
        val position = nextRootPosition() ?: return
        val restoredIds = mutableListOf(entry.id)
        when (entry.kind) {
            DesktopItemKind.App -> restoreBinApp(entry, null, position.first, position.second)
            DesktopItemKind.File -> {
                val path = entry.filePath ?: return DesktopFeedback.show(overlayLayer, "源文件已失效，无法还原")
                store.addFile(path, entry.title, null, position.first, position.second)
            }
            DesktopItemKind.Folder -> {
                // 先创建文件夹拿到新 id（文件夹只能位于根层），再把子孙逐层挂到新 id 下。
                val newFolderId = store.addFolder(entry.title, position.first, position.second)
                val descendants = recycleBin.subtreeEntries(entry.id).filter { it.id != entry.id }
                val idMap = mutableMapOf(entry.id to newFolderId)
                descendants.sortedBy { binDepth(descendants, it) }.forEach { child ->
                    val parentId = child.parentFolderId?.let { idMap[it] } ?: newFolderId
                    // 单个子项失败（例如桌面上已有同源条目）时保留在回收站，不阻断其余还原。
                    val newId = runCatching {
                        when (child.kind) {
                            DesktopItemKind.App -> restoreBinApp(child, parentId, 0, 0)
                            DesktopItemKind.File -> child.filePath?.let {
                                store.addFile(it, child.title, parentId, 0, 0)
                            }
                            // 数据模型不支持文件夹嵌套：子文件夹按根项还原到空格子，无空格则跳过。
                            DesktopItemKind.Folder -> nextRootPosition()?.let { spot ->
                                store.addFolder(child.title, spot.first, spot.second)
                            }
                        }
                    }.getOrNull()
                    if (newId != null) {
                        idMap[child.id] = newId
                        restoredIds += child.id
                    }
                }
            }
        }
        recycleBin.removeEntries(restoredIds)
        refresh(animate = true)
        DesktopFeedback.show(overlayLayer, "已还原到桌面")
    }

    /** 还原一个应用条目；返回新桌面条目 id。 */
    private fun restoreBinApp(entry: RecycleBinStore.Entry, parentFolderId: String?, x: Int, y: Int): String {
        val app = resolveApp(instanceKeyFor(entry.packageName, entry.userId))
            ?: DesktopApp(entry.title, entry.packageName, entry.title.take(1), "", entry.userId)
        return store.addApp(app, parentFolderId, x, y)
    }

    /** 在回收站子树里按 parentFolderId 向上计数，用于保证父级先于子级还原。 */
    private fun binDepth(entries: List<RecycleBinStore.Entry>, entry: RecycleBinStore.Entry): Int {
        val byId = entries.associateBy { it.id }
        var depth = 0
        var current = entry.parentFolderId
        val seen = hashSetOf<String>()
        while (current != null && seen.add(current)) {
            depth++
            current = byId[current]?.parentFolderId
        }
        return depth
    }

    private fun permanentlyDeleteFromBin(entry: RecycleBinStore.Entry) {
        // 文件夹要按整棵子树判断：只要其中含有受管副本，就必须二次确认后连带删除。
        val managed = recycleBin.isManagedCopy(entry.filePath) ||
            (entry.kind == DesktopItemKind.Folder &&
                recycleBin.subtreeEntries(entry.id).any { it.kind == DesktopItemKind.File && recycleBin.isManagedCopy(it.filePath) })
        if (!managed) {
            recycleBin.permanentlyDelete(entry.id, deleteSource = false)
            refresh(animate = false)
            return
        }
        // 受管副本：二次确认后才真正删除底层文件。
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "永久删除 ${entry.title}",
                message = if (entry.kind == DesktopItemKind.Folder) {
                    "文件夹内有本应用导入的受管副本，永久删除会同时删除这些底层文件，无法恢复。"
                } else {
                    "该文件是本应用导入的受管副本，永久删除会同时删除底层文件，无法恢复。"
                },
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("delete", "永久删除") {
                    recycleBin.permanentlyDelete(entry.id, deleteSource = true)
                    refresh(animate = false)
                },
                preferredHeightDp = 260,
            )
        )
    }

    private fun confirmEmptyRecycleBin() {
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "清空回收站",
                message = "将永久移除回收站内的全部项目。普通源文件不受影响；本应用导入的受管副本会被删除。",
                negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
                positiveAction = DesktopMaterialDialogAction("delete", "清空") {
                    val deleted = recycleBin.empty(deleteManagedCopies = true)
                    DesktopFeedback.show(overlayLayer, if (deleted > 0) "回收站已清空，删除受管副本 $deleted 个" else "回收站已清空")
                },
                preferredHeightDp = 260,
            )
        )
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
                    val position = nextRootPosition() ?: return@DesktopMaterialDialogAction
                    val folderId = store.addFolder(title, position.first, position.second)
                    refresh(popId = folderId)
                    handle.dismiss()
                },
                preferredHeightDp = 270,
            )
        )
    }

    fun addAppToDesktop() = showAppPicker(parentFolderId = null)

    fun acceptAppDrop(app: DesktopApp, layerX: Float, layerY: Float): Boolean {
        val metrics = currentMetrics()
        val existing = store.load().firstOrNull {
            it.parentFolderId == null && it.kind == DesktopItemKind.App &&
                it.packageName == app.packageName && it.userId == app.userId
        }
        val preferred = metrics.cellAt(
            layerX - layer.paddingLeft - metrics.itemWidth / 2f,
            layerY - layer.paddingTop - metrics.itemHeight / 2f,
        )
        val position = freeRootPosition(metrics, preferred, existing?.id)
        if (position == null) {
            DesktopFeedback.show(overlayLayer, R.string.desktop_grid_full, longDuration = true)
            return false
        }
        val id = if (existing == null) store.addApp(app, null, position.first, position.second)
            else existing.id.also { store.move(it, position.first, position.second) }
        refresh(animate = false)
        itemViews[id]?.let { view ->
            view.doOnPreDraw {
                val endX = (position.first + layer.paddingLeft).toFloat()
                val endY = (position.second + layer.paddingTop).toFloat()
                view.x = layerX - view.width / 2f
                view.y = layerY - view.height / 2f
                settleItem(view, endX, endY)
            }
        }
        return true
    }

    /** 需求 16：把一个已落盘的 Web 应用入口注册成桌面文件式快捷方式。 */
    fun addFileReference(path: String, title: String): Boolean = addFileReferenceItem(path, title, moveExisting = true) != null

    /** ASW 重复注册：同路径已有项时原格返回，不移动；满格也能拿到 id 供异步补图标。 */
    fun addAswFileReference(path: String, title: String): String? = addFileReferenceItem(path, title, moveExisting = false)

    private fun addFileReferenceItem(path: String, title: String, moveExisting: Boolean): String? {
        if (path.isBlank()) return null
        val existing = store.load().firstOrNull {
            it.kind == DesktopItemKind.File && it.filePath == path && it.parentFolderId == null
        }
        if (existing != null && !moveExisting) return existing.id
        val metrics = currentMetrics()
        val preferred = metrics.cellAt(
            layer.paddingLeft + metrics.itemWidth / 2f,
            layer.paddingTop + metrics.itemHeight / 2f,
        )
        val position = freeRootPosition(metrics, preferred) ?: return null
        val id = if (existing == null) store.addFile(path, title, null, position.first, position.second)
            else existing.id.also { store.move(it, position.first, position.second) }
        refresh(popId = id)
        return id
    }

    /** Native file drags carry layer coordinates, while persisted positions are inside its padding. */
    fun acceptFileDrop(path: String, title: String, layerX: Float, layerY: Float) {
        val records = store.load()
        val target = records.asSequence().filter { it.parentFolderId == null }
            .mapNotNull { record -> itemViews[record.id]?.takeIf { it.width > 0 && it.height > 0 }?.let { view ->
                val distance = hypot(layerX - view.x - view.width / 2f, layerY - view.y - view.height / 2f)
                val radius = max(dp(54).toFloat(), min(view.width, view.height) * 0.7f)
                if (distance <= radius) record to distance else null
            } }.minByOrNull { it.second }?.first
        // 需求 06：落点是应用图标时，交给该应用打开文件（而不是并入文件夹）。
        if (target?.kind == DesktopItemKind.App) {
            openFileWithApp(path, title, target)
            return
        }
        val parent = target?.takeIf { it.kind == DesktopItemKind.Folder }?.id
        val existing = records.firstOrNull {
            it.kind == DesktopItemKind.File && it.filePath == path && it.parentFolderId == parent
        }
        if (parent != null) {
            if (existing != null) {
                DesktopFeedback.show(overlayLayer, R.string.desktop_file_reference_duplicate)
                return
            }
            store.addFile(path, title, parent, 0, 0)
            refresh(popId = parent)
        } else if (target != null) {
            if (target.id == existing?.id) {
                DesktopFeedback.show(overlayLayer, R.string.desktop_file_reference_duplicate)
                return
            }
            val sourceId = existing?.id ?: store.addFile(path, title, null, target.x, target.y)
            val folderId = store.mergeItems(sourceId, target.id, context.getString(R.string.desktop_folder_default_name))
            refresh(popId = folderId)
        } else {
            val metrics = currentMetrics()
            val preferred = metrics.cellAt(
                layerX - layer.paddingLeft - metrics.itemWidth / 2f,
                layerY - layer.paddingTop - metrics.itemHeight / 2f,
            )
            val position = freeRootPosition(metrics, preferred, existing?.id) ?: run {
                DesktopFeedback.show(overlayLayer, R.string.desktop_grid_full, longDuration = true)
                return
            }
            val id = if (existing == null) store.addFile(path, title, null, position.first, position.second)
                else existing.id.also { store.move(it, position.first, position.second) }
            refresh(popId = id)
        }
        DesktopFeedback.show(overlayLayer, R.string.desktop_file_reference_added)
    }

    /**
     * 需求 06：把桌面文件交给目标应用图标打开。
     * 优先走宿主注入的 [onFileDroppedOnApp]（接线到 DesktopFileDropController.openWithPackage），
     * 未接线时回退既有的 [launchFileWithApp] 行为，保持兼容。
     */
    private fun openFileWithApp(path: String, title: String, target: DesktopItemRecord) {
        if (target.userId != android.os.Process.myUid() / 100_000) {
            DesktopFeedback.show(overlayLayer, "该资料夹的应用尚不能接收此文件")
            return
        }
        val packageName = target.packageName
        val dropped = onFileDroppedOnApp
        if (dropped != null) dropped(path, packageName, title) else launchFileWithApp(path, title, packageName)
    }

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
            .distinctBy { it.instanceKey }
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
        val metrics = currentMetrics()
        val mobile = mobileDrag()
        val horizontalPadding = if (mobile) dp(6) else minOf(dp(6), (metrics.itemWidth - 1).coerceAtLeast(0) / 2)
        val verticalPadding = if (mobile) dp(2) else minOf(dp(2), (metrics.itemHeight - 1).coerceAtLeast(0) / 2)
        val innerWidth = (metrics.itemWidth - horizontalPadding * 2).coerceAtLeast(1)
        val innerHeight = (metrics.itemHeight - verticalPadding * 2).coerceAtLeast(1)
        val label = TextView(context).apply {
            text = record.title
            textSize = 11f
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Material3Tokens.OnSurface)
            typeface = Typeface.DEFAULT_BOLD
            if (mobile) setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), ColorUtils.setAlphaComponent(Color.BLACK, 180))
        }
        label.maxLines = 1
        label.measure(View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val lineHeight = label.measuredHeight.coerceAtLeast(1)
        val compact = !mobile && innerHeight < lineHeight + dp(20)
        val labelLines = when {
            mobile -> labelLineCount(metrics)
            compact || innerHeight < lineHeight * 2 + dp(20) -> 1
            else -> labelLineCount(metrics)
        }
        label.maxLines = labelLines
        if (!mobile && innerHeight < lineHeight) {
            label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                (label.textSize * innerHeight / lineHeight * 0.9f).coerceAtLeast(0.1f))
        }
        val compactGap = if (compact) minOf(dp(4), (innerWidth - 1).coerceAtLeast(0)) else 0
        val iconSide = when {
            mobile -> iconSidePx(metrics, labelLines)
            compact -> {
                val labelWidth = minOf(innerWidth, maxOf(dp(24), lineHeight))
                minOf(dp(24), innerHeight, (innerWidth - labelWidth - compactGap).coerceAtLeast(0))
            }
            else -> minOf(iconSidePx(metrics, labelLines), innerWidth,
                (innerHeight - lineHeight * labelLines).coerceAtLeast(0))
        }
        val container = LinearLayout(context).apply {
            orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (mobile) (Gravity.TOP or Gravity.CENTER_HORIZONTAL) else Gravity.CENTER
            isClickable = true
            isFocusable = true
            isLongClickable = true
            setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            contentDescription = record.title
            tag = record.id
        }

        val iconView = if (record.kind == DesktopItemKind.Folder) {
            buildFolderPreview(record, iconSide)
        } else {
            buildLeafIcon(record)
        }
        container.addView(iconView, LinearLayout.LayoutParams(iconSide, iconSide).apply {
            if (compact && iconSide > 0) marginEnd = compactGap
        })
        if (compact) label.gravity = Gravity.CENTER_VERTICAL or Gravity.START
        container.addView(label, if (mobile) {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        } else if (compact) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        } else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        installGestures(container, record.id)
        container.setOnContextClickListener {
            if (isMobileSelectionActive()) {
                mobileSelection?.toggle(record.id)
            } else {
                currentRecord(record.id)?.let { current -> showItemMenu(current, container) }
            }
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
        val children = store.load().filter {
            it.parentFolderId == folder.id && it.kind != DesktopItemKind.Folder && visibleItem(it)
        }.take(4)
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
                val image = buildLeafIcon(child).apply { contentDescription = child.title }
                if (child.kind == DesktopItemKind.App && !store.hasIcon(child.id)) folderIconViews[image] = instanceKeyFor(child.packageName, child.userId)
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
        var nativeFileDrag = false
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
                if (!dragged && !longPressed) {
                    if (isMobileSelectionActive()) {
                        mobileSelection?.toggle(recordId)
                    } else {
                        currentRecord(recordId)?.let { openRecord(it, view) }
                    }
                }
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
                    reflowAnimations.remove(view)?.cancel()
                    if (mobileDrag()) {
                        // Keep the current visual position when an unfinished landing is grabbed again.
                        view.animate().cancel()
                        interruptedMobileReflows[view] = refreshGeneration
                        currentRecord(recordId)?.let { current ->
                            rebaseMobileItem(view, current.x + layer.paddingLeft, current.y + layer.paddingTop)
                        }
                        view.alpha = 1f
                    }
                    dragged = false
                    nativeFileDrag = false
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
                    val rawDx = event.rawX - downRawX
                    val rawDy = event.rawY - downRawY
                    if (!dragged && !nativeFileDrag && longPressed && hypot(rawDx, rawDy) >= touchSlop) {
                        val file = currentRecord(recordId)?.takeIf {
                            it.kind == DesktopItemKind.File && selectedIds.size <= 1 && !isMobileSelectionActive()
                        }
                        if (file != null) {
                            nativeFileDrag = DesktopFileDrag(
                                path = requireNotNull(file.filePath),
                                title = file.title,
                                desktopRecordId = file.id,
                            ).startFrom(view)
                            if (nativeFileDrag) {
                                setMobileRecycleBinVisible(true)
                                return@setOnTouchListener true
                            }
                        }
                    }
                    if (!dragged && !nativeFileDrag && (!mobileDrag() || longPressed) &&
                        hypot(rawDx, rawDy) >= touchSlop) {
                        dragged = true
                        beginDrag(view, recordId)
                    }
                    if (dragged) {
                        val dx = rawDx / layer.scaleX.coerceAtLeast(0.01f)
                        val dy = rawDy / layer.scaleY.coerceAtLeast(0.01f)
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
                        val groupDrag = isMobileSelectionActive() && recordId in selectedIds
                        val target = if (groupDrag || (recordId in selectedIds && selectedIds.size > 1)) {
                            null
                        } else {
                            findDropTarget(recordId, centerX, centerY)
                        }
                        if (target?.id != hoverTargetId) {
                            setHoverTarget(hoverTargetId, false)
                            hoverTargetId = target?.id
                            setHoverTarget(hoverTargetId, true)
                            if (hoverTargetId != null) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            android.util.Log.i("AndroiddesktopDesktopItems", "hover source=$recordId target=${hoverTargetId ?: "none"}")
                        }
                        if (!groupDrag) applyGiveWay(recordId, hoverTargetId, centerX, centerY)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        val source = currentRecord(recordId)
                        val target = hoverTargetId?.let(::currentRecord)
                        clearHoverAndGiveWay(recordId)
                        if (source != null) {
                            val bin = recycleBinView
                            val groupDrag = isMobileSelectionActive() && recordId in selectedIds
                            if (!isMobileSelectionActive() && bin != null && isOverRecycleBin(bin, event.rawX, event.rawY)) {
                                val moving = if (recordId in selectedIds && selectedIds.size > 1) {
                                    store.load().filter { it.parentFolderId == null && it.id in selectedIds }
                                } else {
                                    listOf(source)
                                }
                                clearHoverAndGiveWay(recordId)
                                hoverTargetId = null
                                moveToRecycleBin(moving)
                            } else if (groupDrag || (recordId in selectedIds && selectedIds.size > 1)) {
                                finishSelectedDrag(source, view)
                            } else {
                                finishDrag(source, view, target)
                            }
                        }
                        hoverTargetId = null
                    } else if (longPressed) {
                        // 长按期间没有产生位移，抬起时才弹菜单：拖动优先于菜单。
                        if (mobileDrag()) settleMobileItemAtSavedPosition(view, recordId)
                        // 批选模式下长按不再弹单项菜单，避免误触删除或打开。
                        if (!isMobileSelectionActive()) currentRecord(recordId)?.let { showItemMenu(it, view) }
                    } else {
                        if (mobileDrag()) {
                            settleMobileItemAtSavedPosition(view, recordId)
                        } else {
                            view.animate().scaleX(1f).scaleY(1f)
                                .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                                .setInterpolator(MotionTokens.EaseOut).start()
                        }
                    }
                    if (dragged || dragBlur) {
                        restoreItems(view)
                        detachDragBlur()
                    }
                    if (!nativeFileDrag) setMobileRecycleBinVisible(false)
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragged || !mobileDrag()) clearHoverAndGiveWay(recordId)
                    currentRecord(recordId)?.let { current ->
                        if (mobileDrag()) {
                            view.elevation = 0f
                            settleItem(view, (current.x + layer.paddingLeft).toFloat(), (current.y + layer.paddingTop).toFloat())
                        } else {
                            view.animate().x(current.x.toFloat()).y(current.y.toFloat()).scaleX(1f).scaleY(1f)
                                .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                                .setInterpolator(MotionTokens.EaseOut).start()
                        }
                    }
                    if (dragged || dragBlur) {
                        restoreItems(view)
                        detachDragBlur()
                    }
                    dragged = false
                    hoverTargetId = null
                    if (!nativeFileDrag) setMobileRecycleBinVisible(false)
                }
            }
            val handled = detector.onTouchEvent(event)
            handled || dragged || longPressed
        }
    }

    private fun beginDrag(view: View, recordId: String) {
        if (mobileDrag()) {
            // Give-way translations must be relative to each item's saved grid cell, even if a
            // previous reflow is still running when the next drag begins.
            val records = store.load().associateBy { it.id }
            itemViews.forEach { (id, item) ->
                if (item === view) return@forEach
                reflowAnimations.remove(item)?.cancel()
                item.animate().cancel()
                interruptedMobileReflows[item] = refreshGeneration
                records[id]?.let { current ->
                    rebaseMobileItem(item, current.x + layer.paddingLeft, current.y + layer.paddingTop)
                }
            }
        }
        // 批选拖动不把回收站作为批量删除落点；图标保持常显，仍可点开管理。
        setMobileRecycleBinVisible(!isMobileSelectionActive())
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        view.bringToFront()
        view.elevation = dp(10).toFloat()
        view.animate().scaleX(dragLiftScale).scaleY(dragLiftScale)
            .setDuration(AppMotion.duration(context, if (mobileDrag()) 150L else MotionTokens.StateMs))
            .setInterpolator(MotionTokens.EaseOut).start()
        attachDragBlur()
        recedeOtherItems(view)
        android.util.Log.i("AndroiddesktopDesktopItems", "dragStart id=$recordId")
    }

    /** 拖动和空白长按共用壁纸模糊，图标层始终位于模糊目标之外。 */
    private fun attachDragBlur() {
        if (dragBlur) return
        dragBlur = true
        updateWallpaperBlur()
        android.util.Log.i("AndroiddesktopDesktopItems", "dragBlur on radius=$dragBlurRadius")
    }

    private fun detachDragBlur() {
        if (!dragBlur) return
        dragBlur = false
        updateWallpaperBlur()
        android.util.Log.i("AndroiddesktopDesktopItems", "dragBlur off")
    }

    private fun updateWallpaperBlur() {
        val active = dragBlur || mobileSelectionBlur
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radius = if (dragBlur) dragBlurRadius else mobileBlurRadius
            wallpaperBlurTarget.setRenderEffect(
                if (active) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null,
            )
            mobileWallpaperBlurController?.setBlurEnabled(false)
            mobileWallpaperBlurView?.visibility = View.GONE
            return
        }
        val blur = if (active) ensureMobileWallpaperBlurView() else mobileWallpaperBlurView
        if (blur == null) return
        val radius = if (dragBlur) dragBlurRadius else mobileBlurRadius
        mobileWallpaperBlurController?.setBlurRadius(dp(radius.toInt()).toFloat())
        mobileWallpaperBlurController?.setBlurEnabled(active)
        blur.visibility = if (active) View.VISIBLE else View.GONE
    }

    /**
     * Android 12 以下没有 RenderEffect，复用 BlurView 采样壁纸目标。
     * 视图挂在 blurTarget 中、wallpaperBlurTarget 之后，两个目标不是同一个视图，避免自引用。
     */
    private fun ensureMobileWallpaperBlurView(): BlurView {
        mobileWallpaperBlurView?.takeIf { it.parent === blurTarget }?.let { return it }
        val blur = BlurView(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        mobileWallpaperBlurController = blur.setupWith(wallpaperBlurTarget)
            .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, 28))
            .setBlurEnabled(false)
            .setBlurRadius(dp(mobileBlurRadius.toInt()).toFloat())
        val wallpaperIndex = blurTarget.indexOfChild(wallpaperBlurTarget)
        val insertAt = if (wallpaperIndex >= 0) wallpaperIndex + 1 else blurTarget.childCount
        blurTarget.addView(
            blur,
            insertAt,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        mobileWallpaperBlurView = blur
        return blur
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

    private fun sameLeafIdentity(first: DesktopItemRecord, second: DesktopItemRecord): Boolean =
        when (first.kind) {
            DesktopItemKind.App ->
                second.kind == DesktopItemKind.App && first.packageName == second.packageName && first.userId == second.userId
            DesktopItemKind.File ->
                second.kind == DesktopItemKind.File && first.filePath == second.filePath
            DesktopItemKind.Folder -> false
        }

    private fun instanceKeyFor(packageName: String, userId: Int): String =
        DesktopCoreNative.desktopAppIdentity(packageName, userId)

    /** instanceKey (`package@userId`) 的包名部分。 */
    private fun packageNameOf(instanceKey: String): String = instanceKey.substringBeforeLast('@')

    /** instanceKey (`package@userId`) 的 userId 部分；键一律由 desktopAppIdentity 生成。 */
    private fun userIdOf(instanceKey: String): Int = instanceKey.substringAfterLast('@').toInt()

    /** 松手点是否落在回收站图标上（按屏幕坐标比较可视区域）。 */
    private fun isOverRecycleBin(bin: View, rawX: Float, rawY: Float): Boolean {
        if (!bin.isShown || bin.width <= 0) return false
        val location = IntArray(2).also(bin::getLocationOnScreen)
        val pad = dp(10)
        return rawX >= location[0] - pad && rawX <= location[0] + bin.width + pad &&
            rawY >= location[1] - pad && rawY <= location[1] + bin.height + pad
    }

    private fun findDropTarget(sourceId: String, centerX: Float, centerY: Float): DesktopItemRecord? {
        val source = currentRecord(sourceId) ?: return null
        if (source.kind == DesktopItemKind.Folder || source.parentFolderId != null) return null
        var best: DesktopItemRecord? = null
        var bestDistance = Float.MAX_VALUE
        val records = store.load()
        records.asSequence()
            .filter { it.id != sourceId && it.parentFolderId == null }
            .filter { candidate ->
                when (candidate.kind) {
                    DesktopItemKind.Folder -> records.none { child ->
                        child.parentFolderId == candidate.id && sameLeafIdentity(child, source)
                    }
                    DesktopItemKind.App, DesktopItemKind.File -> !sameLeafIdentity(candidate, source)
                }
            }
            .forEach { candidate ->
                val target = itemViews[candidate.id] ?: return@forEach
                val targetX = target.x + target.width / 2f
                val targetY = target.y + target.height / 2f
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

    private fun finishSelectedDrag(source: DesktopItemRecord, sourceView: View) {
        val metrics = currentMetrics()
        val destination = metrics.cellAt(sourceView.x - layer.paddingLeft, sourceView.y - layer.paddingTop)
        val dx = metrics.colX(destination.col) - source.x
        val dy = metrics.rowY(destination.row) - source.y
        val records = store.load().filter { it.parentFolderId == null }
        val moving = records.filter { it.id in selectedIds }
        val occupied = records.filterNot { it.id in selectedIds }.map { it.x to it.y }.toSet()
        val valid = moving.all { item ->
            val x = item.x + dx
            val y = item.y + dy
            x >= 0 && y >= 0 && x + metrics.itemWidth <= layer.width - layer.paddingLeft - layer.paddingRight &&
                y + metrics.itemHeight <= layer.height - layer.paddingTop - layer.paddingBottom && (x to y) !in occupied
        }
        if (valid) moving.forEach { store.move(it.id, it.x + dx, it.y + dy) }
        refresh(animate = true)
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
            // 需求 06：文件拖到应用图标上 → 用该应用打开；图标回到原位，不改变桌面布局。
            target.kind == DesktopItemKind.App && source.kind == DesktopItemKind.File -> {
                source.filePath?.let { path -> openFileWithApp(path, source.title, target) }
                sourceView.elevation = 0f
                settleItem(sourceView, (source.x + layer.paddingLeft).toFloat(), (source.y + layer.paddingTop).toFloat())
            }
            target.kind == DesktopItemKind.App || target.kind == DesktopItemKind.File -> {
                animateIntoTarget(source, sourceView, target, merge = true)
            }
        }
    }

    /** Keep the visual position while changing the layout origin to the saved mobile grid cell. */
    private fun rebaseMobileItem(view: View, left: Int, top: Int) {
        val visualX = view.x
        val visualY = view.y
        val params = view.layoutParams as FrameLayout.LayoutParams
        val leftMargin = left - layer.paddingLeft
        val topMargin = top - layer.paddingTop
        if (params.leftMargin != leftMargin || params.topMargin != topMargin) {
            params.leftMargin = leftMargin
            params.topMargin = topMargin
            view.layoutParams = params
        }
        view.offsetLeftAndRight(left - view.left)
        view.offsetTopAndBottom(top - view.top)
        view.x = visualX
        view.y = visualY
    }

    private fun settleMobileItemAtSavedPosition(view: View, recordId: String) {
        val current = currentRecord(recordId) ?: return
        settleItem(view, (current.x + layer.paddingLeft).toFloat(), (current.y + layer.paddingTop).toFloat())
    }

    /** 松手落位：图标平移到吸附格并复位缩放。 */
    private fun settleItem(view: View, x: Float, y: Float) {
        val mobile = mobileDrag()
        if (mobile) {
            reflowAnimations.remove(view)?.cancel()
            view.animate().cancel()
            interruptedMobileReflows[view] = refreshGeneration
            rebaseMobileItem(view, x.roundToInt(), y.roundToInt())
        }
        val distance = (hypot(x - view.x, y - view.y) / 800f).coerceIn(0f, 1f)
        val remaining = 1f - distance
        val duration = if (mobile) (500f * (1f - remaining * remaining * remaining)).toLong().coerceAtLeast(100L)
            else MotionTokens.StateMs
        view.animate().x(x).y(y).scaleX(1f).scaleY(1f)
            .setDuration(AppMotion.duration(context, duration))
            .setInterpolator(if (mobile) android.view.animation.DecelerateInterpolator(1.5f) else MotionTokens.EaseOut)
            .start()
    }

    private fun animateIntoTarget(source: DesktopItemRecord, sourceView: View, target: DesktopItemRecord, merge: Boolean) {
        val targetView = itemViews[target.id] ?: run {
            if (merge) {
                val folderId = store.mergeItems(source.id, target.id, context.getString(R.string.desktop_folder_default_name))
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
                val folderId = store.mergeItems(source.id, target.id, context.getString(R.string.desktop_folder_default_name))
                refresh(popId = folderId)
                android.util.Log.i("AndroiddesktopDesktopItems", "mergeItems source=${source.id} target=${target.id} folder=$folderId")
            } else {
                store.moveToFolder(source.id, target.id)
                refresh(popId = target.id)
                android.util.Log.i("AndroiddesktopDesktopItems", "moveIntoFolder source=${source.id} folder=${target.id}")
            }
        }
        // Launcher3 handles cancellation separately from an accepted drop. Once mobile UP has
        // accepted this target, commit before the next gesture can interrupt a visual animation.
        // https://github.com/LawnchairLauncher/lawnchair/blob/16-dev/src/com/android/launcher3/dragndrop/DragController.java
        if (mobileDrag()) {
            commit()
            return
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
        if (isMobileSelectionActive()) return
        when (record.kind) {
            DesktopItemKind.Folder -> showFolder(record, anchor)
            DesktopItemKind.App -> resolveApp(instanceKeyFor(record.packageName, record.userId))?.let { launchApp(it, anchor) }
            DesktopItemKind.File -> launchFile(requireNotNull(record.filePath), record.title, false)
        }
    }

    /** 文件管理器打开文件夹内的条目时复用桌面条目的打开规则。 */
    fun openFolderChild(id: String, anchor: View) {
        currentRecord(id)?.let { openRecord(it, anchor) }
    }

    /** 文件管理器内的条目菜单复用桌面长按菜单。 */
    fun showFolderChildMenu(id: String, anchor: View) {
        currentRecord(id)?.let { showItemMenu(it, anchor) }
    }

    /** 向指定桌面文件夹追加应用，选择完成后宿主现有文件管理器窗口会自行刷新。 */
    fun addFolderChild(folderId: String) {
        showAppPicker(folderId)
    }

    private fun showItemMenu(record: DesktopItemRecord, anchor: View) {
        if (isMobileSelectionActive()) return
        val items = when (record.kind) {
            DesktopItemKind.Folder -> listOf(
                KotlinDesignActionMenu.Item(1, context.getString(R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) { showFolder(record, anchor) },
                KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_folder_add_app), iconRes = R.drawable.ic_folder_add_24) { showAppPicker(record.id) },
                KotlinDesignActionMenu.Item(3, context.getString(R.string.desktop_item_rename), iconRes = R.drawable.ic_edit_24) { renameItem(record) },
                KotlinDesignActionMenu.Item(4, context.getString(R.string.desktop_item_delete_folder), iconRes = R.drawable.ic_delete_24, destructive = true) { confirmDeleteFolder(record) },
            )
            DesktopItemKind.App, DesktopItemKind.File -> buildList {
                val isFile = record.kind == DesktopItemKind.File
                add(KotlinDesignActionMenu.Item(1, context.getString(if (isFile) R.string.desktop_file_reference_open else R.string.desktop_item_open), iconRes = R.drawable.ic_open_24) {
                    closeFolderOverlay { openRecord(record, record.parentFolderId?.let(itemViews::get) ?: anchor) }
                })
                if (!isFile && record.userId == android.os.Process.myUid() / 100_000 &&
                    context.packageManager.getLaunchIntentForPackage(record.packageName) != null
                ) {
                    add(KotlinDesignActionMenu.Item(8, "应用信息", iconRes = R.drawable.ic_info_24) {
                        closeFolderOverlay { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${record.packageName}"))) }
                    })
                    add(KotlinDesignActionMenu.Item(9, "卸载", iconRes = R.drawable.ic_delete_24, destructive = true) {
                        closeFolderOverlay { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${record.packageName}"))) }
                    })
                }
                if (isFile) {
                    add(KotlinDesignActionMenu.Item(5, context.getString(R.string.desktop_file_reference_open_with), iconRes = R.drawable.ic_open_24) {
                        closeFolderOverlay {
                            // 需求 06：「打开方式」优先交给系统 chooser；未接线时回退原有 launchFile(choose = true)。
                            val path = requireNotNull(record.filePath)
                            val chooser = onOpenWithChooser
                            if (chooser != null) chooser(path, record.title)
                            else launchFile(path, record.title, true)
                        }
                    })
                    add(KotlinDesignActionMenu.Item(6, context.getString(R.string.desktop_file_reference_rename), iconRes = R.drawable.ic_edit_24) {
                        closeFolderOverlay { renameItem(record) }
                    })
                }
                add(KotlinDesignActionMenu.Item(10, context.getString(R.string.desktop_properties_title), iconRes = R.drawable.ic_info_24) {
                    closeFolderOverlay { onProperties(record) }
                })
                add(KotlinDesignActionMenu.Item(2, context.getString(R.string.desktop_item_move_to_folder), iconRes = R.drawable.ic_folder_24) {
                    closeFolderOverlay { chooseFolderFor(record) }
                })
                if (record.parentFolderId != null) {
                    add(KotlinDesignActionMenu.Item(7, context.getString(R.string.desktop_item_move_to_desktop), iconRes = R.drawable.ic_open_24) {
                        closeFolderOverlay { moveChildToDesktop(record) }
                    })
                }
                add(KotlinDesignActionMenu.Item(3, context.getString(if (isFile) R.string.desktop_file_reference_remove else R.string.desktop_item_remove), iconRes = R.drawable.ic_delete_24, destructive = true) {
                    closeFolderOverlay {
                        // 需求 05：删除快捷方式只是移入回收站，源文件继续留在文件系统里。
                        moveToRecycleBin(listOf(record))
                    }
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
        val image = buildLeafIcon(child).apply { contentDescription = child.title }
        if (child.kind == DesktopItemKind.App && !store.hasIcon(child.id)) folderIconViews[image] = instanceKeyFor(child.packageName, child.userId)
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(6))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            isClickable = true
            isFocusable = true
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
        tile.setOnClickListener {
            currentRecord(child.id)?.let { record -> closeFolderOverlay { openRecord(record, itemViews[folderId] ?: layer) } }
        }
        tile.setOnContextClickListener { showItemMenu(child, tile); true }
        tile.setOnLongClickListener { showItemMenu(child, tile); true }
        return tile
    }

    private fun showFolder(folder: DesktopItemRecord, anchor: View? = itemViews[folder.id]) {
        val currentFolder = currentRecord(folder.id)?.takeIf { it.kind == DesktopItemKind.Folder } ?: return
        if (!mobileDrag()) {
            onOpenDesktopFolder(currentFolder)
            return
        }
        if (isMobileSelectionActive()) return
        closeFolderOverlay(immediate = true)
        val children = store.load().filter { it.parentFolderId == currentFolder.id && it.kind != DesktopItemKind.Folder && visibleItem(it) }
        val container = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = currentFolder.title
        }
        // 背景真实高斯由 setDesktopBlur() 负责，这里只加轻压暗，让透明 Material 面板保持可读。
        val scrim = View(context).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 64))
            alpha = if (AppMotion.reducedMotion(context)) 1f else 0f
            isClickable = true
            setOnClickListener { closeFolderOverlay() }
        }
        container.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // 面板尺寸先算出来：文件夹网格的列数由它决定，写死列数会把最后一列挤出面板（图标显示不全）。
        val panelWidth = min(dp(520), overlayLayer.width - dp(32))
        val tileSide = dp(96)
        val tileGap = dp(6)
        // 高度按内容算：3 个图标的文件夹不该顶着一个 390dp 的空壳，中间空一大片很难看。
        val contentWidth = (panelWidth - dp(24) * 2 - dp(8) * 2).coerceAtLeast(tileSide)
        val columns = (contentWidth / (tileSide + tileGap)).coerceIn(1, 6)
        val gridRows = if (children.isEmpty()) 1 else (children.size + columns - 1) / columns
        val panelHeight = min(
            dp(162 + gridRows * 102),
            overlayLayer.height - dp(64),
        )

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(18))
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 176),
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
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(48), 0, dp(48), 0)
            textSize = 20f
            setTextColor(Material3Tokens.OnSurface)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.CENTER))
        titleRow.addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageDrawable(AppCompatResources.getDrawable(context, R.drawable.ic_close_24))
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
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener {
                closeFolderOverlay { chooseChildToMoveOut(currentFolder) }
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        actions.addView(MaterialButton(context).apply {
            text = context.getString(R.string.desktop_folder_add_app)
            isAllCaps = false
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener {
                closeFolderOverlay { showAppPicker(currentFolder.id) }
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(10) })
        panel.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        container.addView(panel, FrameLayout.LayoutParams(panelWidth, panelHeight, Gravity.CENTER))
        // 起始变换必须在首帧绘制之前设好：否则第一帧先按 1.0 画一遍再跳到起始缩放，看起来就是「卡一下」。
        // 起始缩放不再写死 0.92，而是按文件夹图标自己的尺寸算，面板正好从图标那一格「长」出来，中间没有跳变。
        val startScale = folderStartScale(anchor, panelWidth, panelHeight)
        // 面板挂上去之前先把桌面糊掉，第一帧就是「图标长出来、背景已经退后」的样子，不会有清晰帧闪一下。
        setDesktopBlur(DesktopBlurRadius)
        if (!AppMotion.reducedMotion(context)) {
            panel.alpha = 1f
            panel.scaleX = startScale
            panel.scaleY = startScale
            folderPanelContent(panel).forEach { it.alpha = 0f }
        }
        overlayLayer.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activeFolderOverlay = container
        activeFolderScrim = scrim
        activeFolderPanel = panel
        activeFolderId = currentFolder.id
        animateFolderOpen(panel, scrim, anchor, startScale)
        val anchorAt = IntArray(2).also { anchor?.getLocationOnScreen(it) }
        android.util.Log.i(
            "AndroiddesktopDesktopItems",
            "folderOpen id=${currentFolder.id} children=${children.size} startScale=$startScale panel=${panelWidth}x$panelHeight " +
                "anchor=${anchor?.let { "child#${(layer as? ViewGroup)?.indexOfChild(it)} ${it.width}x${it.height}@${anchorAt[0]},${anchorAt[1]}" } ?: "null"} " +
                "record=${currentFolder.x},${currentFolder.y}",
        )
    }

    /** 移动文件夹背景使用真实高斯；API 31 以下由 overlayLayer 中的 BlurView 采样桌面目标。 */
    private fun setDesktopBlur(radius: Float) {
        val active = radius > 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blurTarget.setRenderEffect(
                if (active) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null,
            )
            folderBlurController?.setBlurEnabled(false)
            folderBlurView?.visibility = View.GONE
            return
        }
        if (!active) {
            folderBlurController?.setBlurEnabled(false)
            folderBlurView?.visibility = View.GONE
            return
        }
        val blur = ensureFolderBlurView()
        blur.bringToFront()
        folderBlurController?.setBlurRadius(dp(DesktopBlurRadius.toInt()).toFloat())
        folderBlurController?.setBlurEnabled(true)
        blur.visibility = View.VISIBLE
    }

    /** BlurView 在 overlayLayer，采样 blurTarget，二者是兄弟关系，不会形成目标自引用。 */
    private fun ensureFolderBlurView(): BlurView {
        folderBlurView?.takeIf { it.parent === overlayLayer }?.let { return it }
        val blur = BlurView(context).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        folderBlurController = blur.setupWith(blurTarget)
            .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 36))
            .setBlurEnabled(false)
            .setBlurRadius(dp(DesktopBlurRadius.toInt()).toFloat())
        overlayLayer.addView(
            blur,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        folderBlurView = blur
        return blur
    }

    private fun animateFolderOpen(panel: View, scrim: View, anchor: View?, startScale: Float) {
        val content = folderPanelContent(panel)
        if (AppMotion.reducedMotion(context)) {
            scrim.alpha = 1f
            panel.alpha = 1f
            panel.scaleX = 1f
            panel.scaleY = 1f
            panel.translationX = 0f
            panel.translationY = 0f
            content.forEach { it.alpha = 1f }
            return
        }
        // 面板尺寸要等一次布局才有，所以锚点位移放在 post 里补；缩放/内容透明度已经在挂载前设好，
        // 这里不再重设，避免首帧跳变。位移和缩放一起走 300ms 的强调减速曲线，就是「图标长大成面板」；
        // 背景模糊 160ms 先走完，面板 300ms 落地时背景已经退到后面去了；内容晚 160ms 再淡进来，
        // 免得小尺寸那几帧里的字被压成一团。
        panel.post {
            if (panel.parent == null) {
                content.forEach { it.alpha = 1f }
                return@post
            }
            val delta = anchorDelta(anchor)
            panel.translationX = delta.first
            panel.translationY = delta.second
            scrim.animate().alpha(1f).setDuration(MotionTokens.StateMs).setInterpolator(MotionTokens.EaseOut).start()
            panel.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(MotionTokens.DmsMediumMs)
                .setInterpolator(MotionTokens.DmsEmphasizedDecel).start()
            content.forEach {
                it.animate().alpha(1f)
                    .setStartDelay(MotionTokens.StateMs)
                    .setDuration(MotionTokens.DmsMediumMs - MotionTokens.StateMs)
                    .setInterpolator(MotionTokens.EaseOut).start()
            }
        }
    }

    /** 面板要淡入淡出的内容：标题行、图标区、底部按钮。容器本身先「长大」，内容再出现。 */
    private fun folderPanelContent(panel: View): List<View> {
        val group = panel as ViewGroup
        return (0 until group.childCount).map(group::getChildAt)
    }

    /** 面板从文件夹图标长出来的起始缩放：取两个方向里较大的比例，面板起始时正好盖住图标那一格。 */
    private fun folderStartScale(anchor: View?, panelWidth: Int, panelHeight: Int): Float {
        if (anchor == null || !anchor.isAttachedToWindow || anchor.width <= 0 || anchor.height <= 0) return 0.92f
        val ratio = maxOf(anchor.width / panelWidth.toFloat(), anchor.height / panelHeight.toFloat())
        return ratio.coerceIn(0.10f, 0.50f)
    }

    private fun closeFolderOverlay(after: () -> Unit = {}) = closeFolderOverlay(immediate = false, after = after)

    private fun closeFolderOverlay(immediate: Boolean, after: () -> Unit = {}) {
        val container = activeFolderOverlay ?: run {
            after()
            return
        }
        val panel = activeFolderPanel
        val scrim = activeFolderScrim
        val folderId = activeFolderId
        val anchor = folderId?.let(itemViews::get)
        activeFolderOverlay = null
        activeFolderPanel = null
        activeFolderScrim = null
        activeFolderId = null
        val remove = {
            unregisterFolderIcons(container)
            if (container.parent === overlayLayer) overlayLayer.removeView(container)
            // 背景等到面板落回图标那一格才恢复清晰，收尾和打开时是同一条路径。
            setDesktopBlur(0f)
            android.util.Log.i("AndroiddesktopDesktopItems", "folderClose id=${folderId ?: "none"}")
            after()
        }
        if (immediate || AppMotion.reducedMotion(context) || panel == null || scrim == null) {
            remove()
            return
        }
        val delta = anchorDelta(anchor)
        // 反向走同一条路径：内容先淡掉，面板再缩回文件夹图标那一格，落点就是图标本身，收得干净。
        val endScale = folderStartScale(anchor, panel.width, panel.height)
        folderPanelContent(panel).forEach {
            it.animate().alpha(0f).setDuration(MotionTokens.DmsShorterMs).setInterpolator(MotionTokens.EaseInOut).start()
        }
        scrim.animate().alpha(0f).setDuration(MotionTokens.ExitMs).setInterpolator(MotionTokens.EaseOut).start()
        panel.animate().scaleX(endScale).scaleY(endScale)
            .translationX(delta.first).translationY(delta.second)
            .setDuration(MotionTokens.ExitMs).setInterpolator(MotionTokens.DmsEmphasizedAccel)
            .withEndAction(remove).start()
    }

    private fun anchorDelta(anchor: View?): Pair<Float, Float> {
        if (anchor == null || !anchor.isAttachedToWindow) return 0f to 0f
        val anchorLocation = IntArray(2).also(anchor::getLocationOnScreen)
        val overlayLocation = IntArray(2).also(overlayLayer::getLocationOnScreen)
        val anchorCenterX = anchorLocation[0] + anchor.width / 2f
        val anchorCenterY = anchorLocation[1] + anchor.height / 2f
        // 面板静止时按 Gravity.CENTER 正好压在 overlay 中心，所以面板中心就是 overlay 中心。
        // 不读 panel.getLocationOnScreen()：容器刚 addView，第一遍布局的中间态会报出 1144,520（真实静止是 662,275），
        // 位移算错一格子多，面板就从别的图标那儿长出来。
        val panelCenterX = overlayLocation[0] + overlayLayer.width / 2f
        val panelCenterY = overlayLocation[1] + overlayLayer.height / 2f
        android.util.Log.i(
            "AndroiddesktopDesktopItems",
            "anchorDelta anchor=${anchorLocation[0]},${anchorLocation[1]} ${anchor.width}x${anchor.height} " +
                "panelCenter=${panelCenterX},${panelCenterY} delta=${anchorCenterX - panelCenterX},${anchorCenterY - panelCenterY}",
        )
        return (anchorCenterX - panelCenterX) to (anchorCenterY - panelCenterY)
    }

    private fun showAppPicker(parentFolderId: String?) {
        val current = store.load()
        val apps = availableApps()
            .filter { app -> app.packageName.isNotBlank() }
            .filter { app -> current.none { it.kind == DesktopItemKind.App && it.packageName == app.packageName && it.userId == app.userId && it.parentFolderId == parentFolderId } }
            .sortedBy { it.label.lowercase() }
        if (apps.isEmpty()) {
            DesktopFeedback.show(overlayLayer, R.string.desktop_no_available_apps)
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_choose_app),
                items = apps.map { app ->
                    DesktopMaterialDialogItem(app.label, onClick = pick@{ _ ->
                        val position = (if (parentFolderId == null) nextRootPosition() else 0 to 0) ?: return@pick
                        store.addApp(app, parentFolderId, position.first, position.second)
                        refresh(animate = true, popId = parentFolderId)
                        if (parentFolderId != null && mobileDrag()) {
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
                    child.parentFolderId == folder.id && sameLeafIdentity(child, appItem)
                }
        }
        if (folders.isEmpty()) {
            DesktopFeedback.show(overlayLayer, R.string.desktop_no_compatible_folders)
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
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind != DesktopItemKind.Folder && visibleItem(it) }
        if (children.isEmpty()) {
            DesktopFeedback.show(overlayLayer, R.string.desktop_folder_empty)
            return
        }
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.desktop_item_move_to_desktop),
                items = children.map { child ->
                    DesktopMaterialDialogItem(child.title, onClick = { _ ->
                        moveChildToDesktop(child)
                    })
                },
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                preferredHeightDp = 400,
            )
        )
    }

    private fun renameItem(record: DesktopItemRecord) {
        val titleResource = if (record.kind == DesktopItemKind.File) R.string.desktop_file_reference_rename else R.string.desktop_item_rename
        val field = createDesktopMaterialTextField(context, context.getString(titleResource), record.title)
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(titleResource),
                message = if (record.kind == DesktopItemKind.File) context.getString(R.string.desktop_file_reference_hint) else null,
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
                message = "文件夹及其中的项目会一起移入回收站，可随时从回收站完整还原；源文件不受影响。",
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("delete", context.getString(R.string.desktop_item_delete_folder)) {
                    // 需求 05：删除文件夹走回收站，整棵子树一起收走，不永久删除。
                    moveToRecycleBin(listOf(folder))
                    arrange()
                },
                preferredHeightDp = 270,
            )
        )
    }

    private fun currentRecord(id: String): DesktopItemRecord? = store.load().firstOrNull { it.id == id }

    private fun moveChildToDesktop(child: DesktopItemRecord) {
        if (store.load().any { it.parentFolderId == null && sameLeafIdentity(it, child) }) {
            DesktopFeedback.show(overlayLayer, R.string.desktop_file_reference_duplicate)
            return
        }
        val position = nextRootPosition() ?: return
        store.moveToFolder(child.id, null)
        store.move(child.id, position.first, position.second)
        refresh(animate = true, popId = child.id)
    }

    private fun unregisterFolderIcons(view: View) {
        if (view is ImageView) folderIconViews.remove(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) unregisterFolderIcons(view.getChildAt(index))
    }

    private fun nextRootPosition(): Pair<Int, Int>? = freeRootPosition(currentMetrics(), GridCell(0, 0)).also {
        if (it == null) DesktopFeedback.show(overlayLayer, R.string.desktop_grid_full, longDuration = true)
    }

    private fun freeRootPosition(metrics: RootGridMetrics, preferred: GridCell, excludeId: String? = null): Pair<Int, Int>? {
        val occupied = store.load().filter { it.parentFolderId == null && it.id != excludeId }
            .mapTo(mutableSetOf()) { metrics.cellAt(it.x.toFloat(), it.y.toFloat()) }
        if (mobileDrag()) recycleBinView?.let { bin ->
            occupied += metrics.cellAt(
                bin.x + (bin.width - metrics.itemWidth) / 2f - layer.paddingLeft,
                bin.y + (bin.height - metrics.itemHeight) / 2f - layer.paddingTop,
            )
        }
        var closest: GridCell? = null
        var distance = Int.MAX_VALUE
        for (row in 0 until metrics.rows) for (col in 0 until metrics.columns) {
            val cell = GridCell(col, row)
            val candidateDistance = kotlin.math.abs(col - preferred.col) + kotlin.math.abs(row - preferred.row)
            if (cell !in occupied && candidateDistance < distance) { closest = cell; distance = candidateDistance }
        }
        return closest?.let { metrics.colX(it.col) to metrics.rowY(it.row) }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    companion object {
        const val DEFAULT_GRID_COLUMNS = 6
        const val DEFAULT_GRID_ROWS = 6

        /** 与设置面板滑块范围保持一致，避免用户配置越界后网格算出 0 尺寸。 */
        const val MIN_GRID_SIDE = 3
        const val MAX_GRID_SIDE = 24
    }
}
