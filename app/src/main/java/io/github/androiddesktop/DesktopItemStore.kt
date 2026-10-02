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

class DesktopItemStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

    private companion object {
        const val PREFS_NAME = "androiddesktop.desktop-items.v1"
        const val KEY_ITEMS = "items"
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
    private val preferredItemWidth = dp(92)
    private val preferredItemHeight = dp(96)
    private val preferredGap = dp(8)
    private val gridPadding = dp(12)

    /** 按用户配置的行列数复算格子尺寸，保证整屏放得下且图标不被裁切。 */
    private fun currentMetrics(): RootGridMetrics {
        val width = layer.width.takeIf { it > 0 } ?: dp(900)
        val height = layer.height.takeIf { it > 0 } ?: dp(600)
        val columns = gridColumns().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        val rows = gridRows().coerceIn(MIN_GRID_SIDE, MAX_GRID_SIDE)
        val usableWidth = (width - gridPadding * 2).coerceAtLeast(columns)
        val usableHeight = (height - gridPadding * 2).coerceAtLeast(rows)
        // 单元格 = 图标本体 + 间距；先按列宽算，再按行高收口，取两者较小值。
        val maxCellWidth = usableWidth / columns
        val maxCellHeight = usableHeight / rows
        val gap = min(preferredGap, min(maxCellWidth, maxCellHeight) / 4)
        val itemWidth = min(preferredItemWidth, (maxCellWidth - gap).coerceAtLeast(1))
        val itemHeight = min(preferredItemHeight, (maxCellHeight - gap).coerceAtLeast(1))
        return RootGridMetrics(columns, rows, itemWidth, itemHeight, gap, gridPadding)
    }

    /** 按配置的行列数把桌面图标重新吸附到网格。 */
    fun applyGrid() {
        val metrics = currentMetrics()
        store.arrangeRoot(metrics.columns, metrics.itemWidth + metrics.gap, metrics.itemHeight + metrics.gap, metrics.padding)
        refresh(animate = true)
    }

    /**
     * 尺寸确定后再吸附一次。层在 onSizeChanged 之前宽高为 0，
     * 那时算出的格子步长与最终布局不一致，会让图标之间留下错位的空洞；
     * 首次拿到真实宽高时重排一次即可，之后不再打扰用户的手动摆放。
     */
    private var gridAppliedAtSize = false

    internal fun onLayerSizeChanged(width: Int, height: Int) {
        if (gridAppliedAtSize || width <= 0 || height <= 0) return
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
            val app = resolveApp(record.packageName) ?: return@forEach
            val drawable = resolveIcon(app)
            if (image.drawable !== drawable) image.setImageDrawable(drawable)
        }
    }

    private val itemViews = linkedMapOf<String, View>()

    private var activeFolderOverlay: FrameLayout? = null
    private var activeFolderBlur: BlurView? = null
    private var activeFolderPanel: View? = null
    private var activeFolderId: String? = null

    fun refresh(animate: Boolean = true, popId: String? = null) {
        val records = store.load()
        val roots = records.filter { it.parentFolderId == null }
        val metrics = currentMetrics()
        val oldPositions = itemViews.mapValues { (_, view) -> view.x to view.y }
        val rootIds = roots.mapTo(linkedSetOf()) { it.id }

        itemViews.keys.toList().filterNot(rootIds::contains).forEach { id ->
            itemViews.remove(id)?.let(layer::removeView)
        }

        roots.forEach { record ->
            val prior = itemViews[record.id]
            val needsFreshFolderPreview = record.kind == DesktopItemKind.Folder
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
                view.translationX = old.first - record.x
                view.translationY = old.second - record.y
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

    private class RootGridMetrics(
        val columns: Int,
        val rows: Int,
        val itemWidth: Int,
        val itemHeight: Int,
        val gap: Int,
        val padding: Int,
    ) {
        fun x(index: Int): Int = padding + (index % columns) * (itemWidth + gap)
        fun y(index: Int): Int = padding + (index / columns) * (itemHeight + gap)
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
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
            contentDescription = record.title
            tag = record.id
        }

        val iconView = if (record.kind == DesktopItemKind.Folder) {
            buildFolderPreview(record)
        } else {
            val app = resolveApp(record.packageName)
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
                setImageDrawable(app?.let(resolveIcon) ?: DefaultAppIconDrawable(record.title, record.title.take(1), record.packageName))
            }
        }
        container.addView(iconView, iconLayoutParams())
        container.addView(TextView(context).apply {
            text = record.title
            textSize = 11f
            maxLines = 2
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
     * 预留一行标签高度，避免图标把文字挤掉。
     */
    private fun iconLayoutParams(): LinearLayout.LayoutParams {
        val metrics = currentMetrics()
        val labelBudget = dp(18)
        val side = minOf(metrics.itemWidth - dp(12), metrics.itemHeight - dp(12) - labelBudget)
            .coerceAtLeast(dp(36))
        return LinearLayout.LayoutParams(side, side)
    }

    private fun buildFolderPreview(folder: DesktopItemRecord): View {
        val preview = FrameLayout(context).apply {
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 230),
                dp(16),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
                dp(1).coerceAtLeast(1),
            )
            clipToOutline = true
        }
        val children = store.load().filter { it.parentFolderId == folder.id && it.kind == DesktopItemKind.App }.take(4)
        if (children.isEmpty()) {
            preview.addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setImageDrawable(AppCompatResources.getDrawable(context, R.drawable.ic_folder_24))
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        } else {
            val size = dp(22)
            val gap = dp(3)
            val total = size * 2 + gap
            val start = (dp(56) - total) / 2
            children.forEachIndexed { index, child ->
                val app = resolveApp(child.packageName)
                preview.addView(
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageDrawable(app?.let(resolveIcon) ?: DefaultAppIconDrawable(child.title, child.title.take(1), child.packageName))
                    },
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
        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!dragged && !longPressed) currentRecord(recordId)?.let { openRecord(it, view) }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (dragged) return
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                pulseLongPress(view, recordId)
                currentRecord(recordId)?.let { showItemMenu(it, view) }
                android.util.Log.i("AndroiddesktopDesktopItems", "longPress id=$recordId")
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (longPressed) return false
                if (!dragged) {
                    dragged = true
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    view.bringToFront()
                    view.elevation = dp(10).toFloat()
                    view.animate().scaleX(1.08f).scaleY(1.08f)
                        .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                        .setInterpolator(MotionTokens.EaseOut).start()
                    android.util.Log.i("AndroiddesktopDesktopItems", "dragStart id=$recordId")
                }
                val maxX = (layer.width - view.width).coerceAtLeast(0).toFloat()
                val maxY = (layer.height - view.height).coerceAtLeast(0).toFloat()
                view.x = (view.x - distanceX).coerceIn(0f, maxX)
                view.y = (view.y - distanceY).coerceIn(0f, maxY)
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
                return true
            }
        })

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragged = false
                    longPressed = false
                    hoverTargetId = null
                    view.animate().scaleX(MotionTokens.PressScale).scaleY(MotionTokens.PressScale)
                        .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                        .setInterpolator(MotionTokens.EaseOut).start()
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) {
                        val source = currentRecord(recordId)
                        val target = hoverTargetId?.let(::currentRecord)
                        clearHoverAndGiveWay(recordId)
                        if (source != null) finishDrag(source, view, target)
                        hoverTargetId = null
                    } else if (!longPressed) {
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(context, MotionTokens.PressMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    clearHoverAndGiveWay(recordId)
                    currentRecord(recordId)?.let { current ->
                        view.animate().x(current.x.toFloat()).y(current.y.toFloat()).scaleX(1f).scaleY(1f)
                            .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                            .setInterpolator(MotionTokens.EaseOut).start()
                    }
                    dragged = false
                    hoverTargetId = null
                }
            }
            val handled = detector.onTouchEvent(event)
            handled || dragged || longPressed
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
                val x = sourceView.x.roundToInt().coerceAtLeast(0)
                val y = sourceView.y.roundToInt().coerceAtLeast(0)
                val blocked = store.load().any { item ->
                    item.id != source.id &&
                        item.parentFolderId == null &&
                        x < item.x + metrics.itemWidth && x + metrics.itemWidth > item.x &&
                        y < item.y + metrics.itemHeight && y + metrics.itemHeight > item.y
                }
                sourceView.elevation = 0f
                if (blocked) {
                    sourceView.animate()
                        .x(source.x.toFloat())
                        .y(source.y.toFloat())
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                        .setInterpolator(MotionTokens.EaseOut)
                        .start()
                    android.util.Log.i("AndroiddesktopDesktopItems", "dragBlocked id=${source.id} x=$x y=$y")
                } else {
                    store.move(source.id, x, y)
                    sourceView.animate().scaleX(1f).scaleY(1f)
                        .setDuration(AppMotion.duration(context, MotionTokens.StateMs))
                        .setInterpolator(MotionTokens.EaseOut).start()
                    android.util.Log.i("AndroiddesktopDesktopItems", "dragMove id=${source.id} x=$x y=$y")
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
                .setBlurRadius(24f)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 92))
                .setBlurEnabled(true)
            setOnClickListener { closeFolderOverlay() }
        }
        container.addView(blur, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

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
            val grid = GridLayout(context).apply {
                columnCount = 4
                useDefaultMargins = false
                alignmentMode = GridLayout.ALIGN_BOUNDS
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            children.forEach { child ->
                val app = resolveApp(child.packageName)
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(8), dp(8), dp(6))
                    background = Material3Tokens.ripple(Color.TRANSPARENT, dp(16))
                    isClickable = app != null
                    isFocusable = app != null
                    contentDescription = child.title
                    addView(ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageDrawable(app?.let(resolveIcon) ?: DefaultAppIconDrawable(child.title, child.title.take(1), child.packageName))
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(TextView(context).apply {
                        text = child.title
                        textSize = 11f
                        maxLines = 2
                        gravity = Gravity.CENTER
                        includeFontPadding = false
                        setTextColor(Material3Tokens.OnSurface)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                    if (app != null) setOnClickListener {
                        closeFolderOverlay {
                            launchApp(app, itemViews[currentFolder.id] ?: layer)
                        }
                    }
                }
                grid.addView(tile, GridLayout.LayoutParams().apply {
                    width = dp(104)
                    height = dp(92)
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
            scroll.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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

        container.addView(panel, FrameLayout.LayoutParams(
            min(dp(520), (context.resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(320))),
            min(dp(if (children.size > 8) 390 else 330), (context.resources.displayMetrics.heightPixels - dp(72)).coerceAtLeast(dp(260))),
            Gravity.CENTER,
        ))
        overlayLayer.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activeFolderOverlay = container
        activeFolderBlur = blur
        activeFolderPanel = panel
        activeFolderId = currentFolder.id
        animateFolderOpen(panel, blur, anchor)
        android.util.Log.i("AndroiddesktopDesktopItems", "folderOpen id=${currentFolder.id} children=${children.size}")
    }

    private fun animateFolderOpen(panel: View, blur: BlurView, anchor: View?) {
        panel.post {
            if (AppMotion.reducedMotion(context)) {
                blur.alpha = 1f
                panel.alpha = 1f
                panel.scaleX = 1f
                panel.scaleY = 1f
                panel.translationX = 0f
                panel.translationY = 0f
                return@post
            }
            val delta = anchorDelta(anchor, panel)
            blur.animate().alpha(1f).setDuration(MotionTokens.ContentSwitchMs).setInterpolator(MotionTokens.EaseOut).start()
            panel.alpha = 0.35f
            panel.scaleX = 0.24f
            panel.scaleY = 0.24f
            panel.translationX = delta.first
            panel.translationY = delta.second
            panel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                .setDuration(MotionTokens.ModalMs)
                .setInterpolator(OvershootInterpolator(0.72f)).start()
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
            android.util.Log.i("AndroiddesktopDesktopItems", "folderClose id=${folderId ?: "none"}")
            after()
        }
        if (immediate || AppMotion.reducedMotion(context) || panel == null || blur == null) {
            remove()
            return
        }
        val delta = anchorDelta(anchor, panel)
        blur.animate().alpha(0f).setDuration(MotionTokens.ExitMs).setInterpolator(MotionTokens.EaseOut).start()
        panel.animate().alpha(0.25f).scaleX(0.24f).scaleY(0.24f)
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
