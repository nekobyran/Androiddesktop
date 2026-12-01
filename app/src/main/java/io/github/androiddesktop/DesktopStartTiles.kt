package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.graphics.Matrix
import android.graphics.Rect
import androidx.core.graphics.ColorUtils
import java.util.concurrent.Future
import kotlin.math.max
import kotlin.math.min
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * 开始菜单 Tiles 磁贴数据。
 *
 * [span] 是真正的网格列跨度：1 = 单列，2 = 双列。通知字段来自
 * [DesktopNotificationRepository.snapshot]，由 MainActivity 按包名匹配后下发。
 */
internal data class DesktopStartTile(
    val app: DesktopApp,
    val span: Int,
    val notificationCount: Int = 0,
    val previewTitle: String = "",
    val previewText: String = "",
)

/**
 * 自适应尺寸磁贴板：1/2 列 span 按实际宽度重新排布。
 *
 * 尺寸网格与“真实通知 Live Tile”的交互思路参考 lorddie/MetroLauncherAndroid
 * （仅参考产品行为，未复制其 GPL 代码）。连续邻近放大/Dock 指标由项目既有
 * Rust 距离计算负责，这里不重复实现。
 */
internal class DesktopStartTileBoard(context: Context) : LinearLayout(context) {

    private class Holder(
        var tile: DesktopStartTile,
        val span: Int,
        val root: FrameLayout,
        val artwork: ImageView,
        val inner: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        val preview: TextView,
        val badge: TextView,
        var requestKey: String? = null,
        var image: DesktopStartTileImages.Decoded? = null,
        var request: Future<*>? = null,
        var generation: Int = 0,
        var renderedWidth: Int = 0,
        var renderedHeight: Int = 0,
        var failedUri: String? = null,
    )

    private val holders = LinkedHashMap<String, Holder>()
    private var tiles: List<DesktopStartTile> = emptyList()
    private var iconProvider: ((DesktopApp) -> Drawable?)? = null
    private var tileClickListener: ((DesktopStartTile, View) -> Unit)? = null
    private var columnBucket = 0
    private lateinit var images: DesktopStartTileImages
    private var chooseImage: (() -> Unit)? = null
    private var beforeZoom: (() -> Unit)? = null
    private var refreshPosted = false

    init {
        orientation = VERTICAL
        clipChildren = true
        clipToPadding = true
    }

    fun configure(
        iconProvider: (DesktopApp) -> Drawable?,
        imageStore: DesktopStartTileImages,
        onChooseImage: () -> Unit,
        onBeforeZoom: () -> Unit,
        onTileClick: (DesktopStartTile, View) -> Unit,
    ) {
        this.iconProvider = iconProvider
        this.images = imageStore
        this.chooseImage = onChooseImage
        this.beforeZoom = onBeforeZoom
        this.tileClickListener = onTileClick
    }

    /**
     * 绑定磁贴。只有应用集合变化时才重建视图；通知数量/预览变化只做内容更新，
     * 并在可见且允许动效时播放一次短促的内容切换动画。
     */
    fun bind(value: List<DesktopStartTile>, animate: Boolean) {
        // span 也是布局的一部分：通知状态变化会把 1 列磁贴升级为 2 列，必须重建行结构。
        val before = tiles.joinToString("|") { "${it.app.instanceKey}:${it.span}" }
        val after = value.joinToString("|") { "${it.app.instanceKey}:${it.span}" }
        tiles = value
        val restructured = before != after || columnBucket == 0
        if (restructured) {
            columnBucket = columnsForWidth(width)
            rebuild()
        }
        sync(animate)
        // 跨列 span 变化会重建行结构，逐格瞬时更新看不到过渡，这里补一次整板短动画。
        if (restructured && animate && !AppMotion.reducedMotion(context) && isShown) {
            animate().cancel()
            alpha = 0.86f
            scaleX = 0.99f
            scaleY = 0.99f
            animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(MotionTokens.PressMs)
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val bucket = columnsForWidth(w)
        if (bucket != columnBucket && tiles.isNotEmpty()) {
            columnBucket = bucket
            rebuild()
            sync(false)
        }
    }

    private fun columnsForWidth(widthPx: Int): Int {
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val expected = (resources.displayMetrics.widthPixels / density - 48f).coerceAtMost(342f)
        val widthDp = if (widthPx > 0) widthPx / density else expected
        return when {
            widthDp >= 336f -> 4
            widthDp >= 264f -> 3
            widthDp >= 144f -> 2
            else -> 1
        }
    }

    private fun rebuild() {
        holders.values.forEach { it.request?.cancel(false) }
        removeAllViews()
        holders.clear()
        if (tiles.isEmpty()) return
        val columns = columnBucket.coerceAtLeast(1)
        val gap = dp(6)
        var row: LinearLayout? = null
        var used = 0

        fun finishRow() {
            row?.let { line ->
                val remaining = columns - used
                if (remaining > 0) {
                    line.addView(View(context), LinearLayout.LayoutParams(gap * (remaining - 1), 1, remaining.toFloat()))
                }
                addView(
                    line,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = dp(6)
                    },
                )
            }
            row = null
            used = 0
        }

        tiles.forEach { tile ->
            val span = tile.span.coerceIn(1, columns)
            if (row == null || used + span > columns) finishRow()
            val line = row ?: LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = true
                clipToPadding = true
                weightSum = columns.toFloat()
            }.also { row = it }
            val holder = createHolder(tile, span)
            line.addView(
                holder.root,
                LinearLayout.LayoutParams(gap * (span - 1), dp(if (span >= 2) 84 else 68), span.toFloat()).apply {
                    marginEnd = if (used + span < columns) gap else 0
                },
            )
            holders[tile.app.instanceKey] = holder
            used += span
            if (used >= columns) finishRow()
        }
        if (row != null) finishRow()
    }

    private fun createHolder(tile: DesktopStartTile, span: Int): Holder {
        val large = span >= 2
        val container = if (large) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHigh
        val content = if (large) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurface
        val root = FrameLayout(context).apply {
            background = Material3Tokens.ripple(container, 0)
            isClickable = true
            isFocusable = true
            clipChildren = true
            clipToPadding = true
            AppMotion.installPressFeedback(this)
            setOnClickListener { tileClickListener?.invoke(holders[tile.app.instanceKey]?.tile ?: tile, this) }
            val edit = {
                images.showMenu(this, tile.app.instanceKey, { chooseImage?.invoke() }, { beforeZoom?.invoke() }) {
                    refreshImage(tile.app.instanceKey)
                }
                true
            }
            setOnLongClickListener { edit() }
            setOnContextClickListener { edit() }
        }
        val artwork = ImageView(context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(artwork, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val inner = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(iconProvider?.invoke(tile.app))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconSize = if (large) 30 else 24
        inner.addView(
            icon,
            LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)).apply { bottomMargin = dp(4) },
        )
        val label = TextView(context).apply {
            text = tile.app.label
            textSize = if (large) 11.5f else 10.5f
            setTextColor(content)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        inner.addView(
            label,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val preview = TextView(context).apply {
            textSize = if (large) 9.5f else 9f
            setTextColor(if (large) Material3Tokens.OnPrimaryContainer else Material3Tokens.OnSurfaceVariant)
            maxLines = if (large) 2 else 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            includeFontPadding = false
            visibility = View.GONE
        }
        inner.addView(
            preview,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) },
        )
        root.addView(
            inner,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        val badge = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 9.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnPrimary)
            minWidth = dp(18)
            setPadding(dp(5), 0, dp(5), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(Material3Tokens.Primary)
            }
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(
            badge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(18),
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = dp(5)
                rightMargin = dp(5)
            },
        )
        val holder = Holder(tile, span, root, artwork, inner, icon, label, preview, badge)
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) scheduleImageRefresh()
        }
        return holder
    }

    private fun scheduleImageRefresh() {
        if (refreshPosted) return
        refreshPosted = true
        post {
            refreshPosted = false
            refreshVisibleImages()
        }
    }

    fun refreshImage(key: String) {
        holders[key]?.let { holder ->
            holder.request?.cancel(false)
            holder.generation++
            holder.request = null
            holder.requestKey = null
            holder.image = null
            holder.failedUri = null
            showImage(holder, null)
        }
        refreshVisibleImages()
    }

    fun refreshVisibleImages() {
        val visibleRect = Rect()
        holders.forEach { (key, holder) ->
            val visible = holder.root.isShown && holder.root.getGlobalVisibleRect(visibleRect)
            val style = if (visible) images.style(key) else null
            val uri = style?.uri
            if (uri == null) {
                if (holder.requestKey != null || holder.image != null) {
                    holder.request?.cancel(false)
                    holder.generation++
                    holder.request = null
                    holder.requestKey = null
                    holder.image = null
                    showImage(holder, null)
                }
                return@forEach
            }
            val target = max(holder.root.width, holder.root.height) * 3
            if (target <= 0) return@forEach
            val originalSize = style?.originalSize == true
            val requestKey = "$uri|$target|${holder.root.width}|${holder.root.height}|$originalSize"
            if (holder.requestKey != requestKey) {
                holder.request?.cancel(false)
                val generation = ++holder.generation
                holder.requestKey = requestKey
                holder.image = null
                showImage(holder, null)
                holder.request = images.load(uri, target, holder.root.width, holder.root.height, originalSize) { result ->
                    if (holders[key] === holder && holder.generation == generation && holder.requestKey == requestKey) {
                        holder.request = null
                        holder.image = result
                        if (result == null && holder.failedUri != uri) {
                            holder.failedUri = uri
                            android.widget.Toast.makeText(context, R.string.start_tile_image_error, android.widget.Toast.LENGTH_SHORT).show()
                        }
                        showImage(holder, result)
                    }
                }
            } else if (holder.image != null &&
                (holder.renderedWidth != holder.root.width || holder.renderedHeight != holder.root.height)) {
                showImage(holder, holder.image)
            }
        }
    }

    private fun showImage(holder: Holder, image: DesktopStartTileImages.Decoded?) {
        holder.renderedWidth = holder.root.width
        holder.renderedHeight = holder.root.height
        holder.artwork.setImageBitmap(image?.bitmap)
        holder.artwork.visibility = if (image == null) View.GONE else View.VISIBLE
        holder.icon.visibility = if (image == null) View.VISIBLE else View.GONE
        holder.inner.background = if (image == null) null else android.graphics.drawable.ColorDrawable(
            ColorUtils.setAlphaComponent(if (holder.span >= 2) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainerHigh, 220),
        )
        val params = holder.inner.layoutParams as FrameLayout.LayoutParams
        val desiredHeight = if (image == null) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        val desiredGravity = if (image == null) Gravity.CENTER else Gravity.BOTTOM
        if (params.height != desiredHeight || params.gravity != desiredGravity) {
            params.height = desiredHeight
            params.gravity = desiredGravity
            holder.inner.layoutParams = params
        }
        if (image != null) {
            val width = holder.root.width.toFloat()
            val height = holder.root.height.toFloat()
            val bitmap = image.bitmap
            val style = images.style(holder.tile.app.instanceKey)
            val scale = if (style.originalSize) image.sourceWidth.toFloat() / bitmap.width else
                min(width / bitmap.width, height / bitmap.height) * style.zoom
            holder.artwork.imageMatrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - bitmap.width * scale) / 2f, (height - bitmap.height * scale) / 2f)
            }
        }
    }

    private fun sync(animate: Boolean) {
        val reduced = AppMotion.reducedMotion(context)
        holders.forEach { (identity, holder) ->
            val tile = tiles.firstOrNull { it.app.instanceKey == identity } ?: return@forEach
            val changed = holder.tile.notificationCount != tile.notificationCount ||
                holder.tile.previewTitle != tile.previewTitle ||
                holder.tile.previewText != tile.previewText ||
                holder.tile.app.label != tile.app.label
            holder.tile = tile
            holder.label.text = tile.app.label
            val previewText = tile.previewText.ifBlank { tile.previewTitle }
            holder.preview.text = previewText
            holder.preview.visibility = if (tile.span >= 2 && previewText.isNotBlank()) View.VISIBLE else View.GONE
            if (tile.notificationCount > 0) {
                holder.badge.text = if (tile.notificationCount > 99) "99+" else tile.notificationCount.toString()
                holder.badge.visibility = View.VISIBLE
            } else {
                holder.badge.visibility = View.GONE
            }
            holder.root.contentDescription = buildString {
                append(tile.app.label)
                if (tile.notificationCount > 0) append("，${tile.notificationCount} 条通知")
                if (previewText.isNotBlank()) append("，$previewText")
            }
            if (animate && changed && !reduced && holder.root.isShown) {
                holder.root.animate().cancel()
                holder.root.alpha = 0.82f
                holder.root.scaleX = 0.985f
                holder.root.scaleY = 0.985f
                holder.root.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(MotionTokens.PressMs)
                    .setInterpolator(MotionTokens.EaseOut)
                    .start()
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
