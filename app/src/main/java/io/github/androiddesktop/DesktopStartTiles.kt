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

internal data class DesktopStartTile(
    val app: DesktopApp,
    val notificationCount: Int = 0,
    val faces: List<StartTileFace> = emptyList(),
)

internal data class StartTileFace(val title: String, val text: String)

internal class DesktopStartTileBoard(context: Context) : LinearLayout(context) {

    private class Holder(
        var tile: DesktopStartTile,
        val size: StartTileSize,
        val root: StartTileButton,
        val artwork: ImageView,
        var face: Int,
        var rotate: Runnable?,
        var turn: android.animation.ValueAnimator?,
        val icon: ImageView,
        val label: TextView,
        val brand: ImageView,
        val variant: TextView?,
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
    private val arrangement = StartTileLayout(context)
    private var groups = emptyList<String>()
    private var repeatedLabels = emptySet<String>()
    internal var hasMultipleGroups = false
        private set
    private var columns = 1
    private lateinit var images: DesktopStartTileImages
    private var chooseImage: (() -> Unit)? = null
    private var beforeZoom: (() -> Unit)? = null
    private var refreshPosted = false
    private var live = false
    private val flipOut = android.view.animation.PathInterpolator(0.32f, 0f, 0.67f, 0f)
    private val flipIn = android.view.animation.PathInterpolator(0.33f, 1f, 0.68f, 1f)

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
        val restructured = childCount == 0 || tiles.size != value.size ||
            tiles.indices.any { tiles[it].app.instanceKey != value[it].app.instanceKey }
        tiles = value
        if (restructured) rebuild()
        sync(animate)
        // Notification changes retain the existing grid and update only the live face.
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val count = if (MeasureSpec.getSize(widthMeasureSpec) + 2 >= dp(648)) 2 else 1
        if (columns != count) {
            columns = count
            rebuild()
            sync(false)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun rebuild() {
        holders.values.forEach {
            it.request?.cancel(false)
            stopTurning(it)
        }
        removeAllViews()
        holders.clear()
        arrangement.initialize(tiles)
        val byGroup = tiles.groupBy { arrangement.group(it.app.instanceKey) }.minus(arrangement.all)
        groups = (listOf(arrangement.pinned) + byGroup.keys + arrangement.all).distinct()
        val visible = groups.filter { it in byGroup }
        repeatedLabels = byGroup.values.flatten().groupingBy { it.app.label }.eachCount().filterValues { it > 1 }.keys
        if (visible.isEmpty()) {
            hasMultipleGroups = false
            addView(TextView(context).apply {
                text = context.desktopText("长按应用，选择“固定到开始菜单”")
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Material3Tokens.OnSurfaceVariant)
                setPadding(dp(16), dp(32), dp(16), dp(32))
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            return
        }
        hasMultipleGroups = visible.size > 1
        val panes = List(minOf(visible.size, columns)) { index ->
            LinearLayout(context).apply {
                orientation = VERTICAL
                this@DesktopStartTileBoard.addView(this, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(32)
                })
            }
        }
        orientation = HORIZONTAL
        visible.forEachIndexed { index, group ->
            val pane = panes[index % panes.size]
            pane.addView(TextView(context).apply {
                text = group
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(Material3Tokens.OnSurface)
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(32)))
            val grid = StartTileGrid(context)
            byGroup.getValue(group).sortedBy { arrangement.rank(it.app.instanceKey) }.forEach { tile ->
                val size = arrangement.size(tile.app.instanceKey)
                val holder = createHolder(tile, size)
                holders[tile.app.instanceKey] = holder
                grid.addTile(holder.root, size)
            }
            pane.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(24)
            })
        }
    }

    private fun refreshArrangement() {
        val wasWide = hasMultipleGroups
        rebuild()
        sync(false)
        scheduleImageRefresh()
        if (wasWide != hasMultipleGroups) onGroupsChanged?.invoke()
    }

    var onGroupsChanged: (() -> Unit)? = null

    fun showAppMenu(anchor: View, app: DesktopApp) {
        arrangement.menu(anchor, app.instanceKey, groups, changed = ::refreshArrangement) {
            images.showMenu(anchor, app.instanceKey, { chooseImage?.invoke() }, { beforeZoom?.invoke() }) {
                refreshImage(app.instanceKey)
            }
        }
    }

    private fun createHolder(tile: DesktopStartTile, size: StartTileSize): Holder {
        val content = Material3Tokens.OnSurface
        val source = iconProvider?.invoke(tile.app)
        val glyph = source?.constantState?.newDrawable(resources)?.mutate() ?: source
        val repeated = tile.app.label in repeatedLabels
        val root = StartTileButton(context, tile.app.instanceKey).apply {
            applyMaterial(glyph, repeated)
            clipToOutline = true
            isClickable = true
            isFocusable = true
            clipChildren = true
            clipToPadding = true
            AppMotion.installPressFeedback(this)
            setOnClickListener { tileClickListener?.invoke(holders[tile.app.instanceKey]?.tile ?: tile, this) }
            val edit = {
                showAppMenu(this, tile.app)
                true
            }
            bindHold(edit) { source ->
                arrangement.insertBefore(source, tile.app.instanceKey, tiles.map { it.app.instanceKey })
                refreshArrangement()
            }
            setOnContextClickListener { edit() }
        }
        val artwork = ImageView(context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(artwork, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val inner = FrameLayout(context)
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(glyph)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val subtype = repeated && size != StartTileSize.Small
        inner.addView(icon, FrameLayout.LayoutParams(dp(size.icon), dp(size.icon), Gravity.CENTER).apply {
            if (subtype) bottomMargin = dp(14)
        })
        val brand = ImageView(context).apply {
            setImageDrawable(glyph?.constantState?.newDrawable(resources)?.mutate())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        inner.addView(brand, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.START or Gravity.BOTTOM).apply {
            marginStart = dp(8)
            bottomMargin = dp(8)
        })
        val label = TextView(context).apply {
            text = tile.app.label
            textSize = 12f
            setTextColor(content)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this, 10, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
            )
            includeFontPadding = false
            visibility = if (size == StartTileSize.Small) View.GONE else View.VISIBLE
            minimumHeight = dp(24)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        inner.addView(label, FrameLayout.LayoutParams(-1, dp(24), Gravity.BOTTOM).apply {
            bottomMargin = dp(if (subtype) 16 else 4)
        })
        val variant = if (subtype) TextView(context).apply {
            text = tile.app.packageName.substringAfterLast('.')
            textSize = 10f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(8), 0, dp(8), 0)
            inner.addView(this, FrameLayout.LayoutParams(-1, dp(16), Gravity.BOTTOM).apply { bottomMargin = dp(4) })
        } else null
        val preview = TextView(context).apply {
            textSize = 12f
            setTextColor(content)
            maxLines = if (size == StartTileSize.Large) 8 else 3
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(8), dp(8), dp(8), 0)
            visibility = View.GONE
        }
        inner.addView(preview, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(30) })
        root.addView(inner, FrameLayout.LayoutParams(-1, -1))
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
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                bottomMargin = dp(7)
                marginEnd = dp(8)
            },
        )
        val holder = Holder(tile, size, root, artwork, 0, null, null, icon, label, brand, variant, preview, badge)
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
            if (visible && live) scheduleTurn(holder) else stopTurning(holder)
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
                            DesktopFeedback.show(holder.root, R.string.start_tile_image_error)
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
        holder.icon.visibility = if (image == null && holder.preview.visibility != View.VISIBLE) View.VISIBLE else View.GONE
        val shade = if (image == null) android.graphics.Color.TRANSPARENT else
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, 220)
        holder.label.setBackgroundColor(shade)
        holder.variant?.setBackgroundColor(shade)
        holder.preview.setBackgroundColor(shade)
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

    fun setLive(active: Boolean) {
        live = active
        if (active) scheduleImageRefresh() else holders.values.forEach(::stopTurning)
    }

    override fun onDetachedFromWindow() {
        setLive(false)
        super.onDetachedFromWindow()
    }

    private fun stopTurning(holder: Holder) {
        holder.rotate?.let { holder.root.removeCallbacks(it) }
        holder.rotate = null
        if (holder.turn != null) {
            holder.turn?.cancel()
            holder.root.flipAngle = 0f
            holder.turn = null
            showFace(holder, animate = false)
        }
    }

    private fun scheduleTurn(holder: Holder) {
        if (holder.rotate != null || holder.tile.faces.size < 2 || holder.size == StartTileSize.Small) return
        val turn = Runnable {
            holder.rotate = null
            if (!live || !holder.root.isShown || !holder.root.getGlobalVisibleRect(Rect())) return@Runnable
            holder.face = (holder.face + 1) % holder.tile.faces.size
            showFace(holder, animate = true)
            scheduleTurn(holder)
        }
        holder.rotate = turn
        holder.root.postDelayed(turn, 6000L + kotlin.random.Random.nextLong(4000L))
    }

    private fun sync(animate: Boolean) {
        tiles.forEach { tile ->
            val holder = holders[tile.app.instanceKey] ?: return@forEach
            if (holder.root.contentDescription != null && holder.tile == tile) return@forEach
            stopTurning(holder)
            holder.tile = tile
            holder.face = 0
            holder.label.text = tile.app.label
            val count = tile.notificationCount
            holder.badge.text = if (count > 99) "99+" else count.toString()
            holder.badge.visibility = if (count > 0) View.VISIBLE else View.GONE
            holder.variant?.setPaddingRelative(dp(8), 0, dp(if (count > 0) 36 else 8), 0)
            showFace(holder, animate && live && holder.root.getGlobalVisibleRect(Rect()))
        }
        if (live) scheduleImageRefresh()
    }

    private fun showFace(holder: Holder, animate: Boolean) {
        val tile = holder.tile
        val face = tile.faces.getOrNull(holder.face)
        val previewText = listOfNotNull(face?.title, face?.text).filter { it.isNotBlank() }.distinct().joinToString("\n")
        val preview = holder.size != StartTileSize.Small && previewText.isNotBlank()
        fun paintFace() {
            holder.preview.text = android.text.SpannableString(previewText).apply {
                if (face != null && face.title.isNotBlank()) {
                    setSpan(android.text.style.RelativeSizeSpan(15f / 12f), 0, face.title.length, 0)
                    setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, face.title.length, 0)
                }
            }
            holder.preview.visibility = if (preview) View.VISIBLE else View.GONE
            holder.brand.visibility = if (preview && holder.brand.drawable != null) View.VISIBLE else View.GONE
            holder.variant?.visibility = if (preview) View.GONE else View.VISIBLE
            holder.label.setPaddingRelative(dp(if (holder.brand.visibility == View.VISIBLE) 28 else 8), 0,
                dp(if (tile.notificationCount > 0) 36 else 8), 0)
            val params = holder.label.layoutParams as FrameLayout.LayoutParams
            val margin = dp(if (!preview && holder.variant != null) 16 else 4)
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin
                holder.label.layoutParams = params
            }
            holder.icon.visibility = if (!preview && holder.image == null) View.VISIBLE else View.GONE
            holder.root.contentDescription = buildString {
                append(tile.app.label)
                holder.variant?.let { append(" · ").append(it.text) }
                if (tile.notificationCount > 0) append("，${tile.notificationCount} 条通知")
                if (previewText.isNotBlank()) append("，$previewText")
            }
        }
        if (!animate || AppMotion.reducedMotion(context) || holder.size == StartTileSize.Small) {
            paintFace()
            return
        }
        var swapped = false
        holder.turn = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { frame ->
                val t = frame.animatedFraction
                if (!swapped && t >= 0.5f) {
                    swapped = true
                    paintFace()
                }
                holder.root.flipAngle = if (t < 0.5f) 90f * flipOut.getInterpolation(t * 2f)
                    else 90f * (flipIn.getInterpolation(t * 2f - 1f) - 1f)
                if (t == 1f) holder.turn = null
            }
            start()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
