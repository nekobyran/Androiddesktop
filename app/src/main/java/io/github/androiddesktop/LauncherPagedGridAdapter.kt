package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import kotlin.math.roundToInt

internal interface LauncherCompactTile {
    fun setCompactSpacing(compact: Boolean)
}

internal class LauncherCellGridLayout(context: Context) : GridLayout(context) {
    var cellRows: Int = 1
    var cellColumns: Int = 1
    var horizontalMargin: Int = 0
    var verticalMargin: Int = 0

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthSpec)
        val heightSize = MeasureSpec.getSize(heightSpec)
        val usableWidth = widthSize - paddingLeft - paddingRight
        val usableHeight = heightSize - paddingTop - paddingBottom
        val columns = cellColumns.coerceAtLeast(1)
        val rows = cellRows.coerceAtLeast(1)
        val tileWidth = (usableWidth / columns - 2 * horizontalMargin).coerceAtLeast(0)
        val rowHeight = (usableHeight / rows).coerceAtLeast(0)
        val compact = rowHeight < (96 * resources.displayMetrics.density).roundToInt()
        val margin = if (compact) minOf(verticalMargin, (2 * resources.displayMetrics.density).roundToInt()) else verticalMargin
        val tileHeight = (rowHeight - 2 * margin).coerceAtLeast(0)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            (child as? LauncherCompactTile)?.setCompactSpacing(compact)
            val lp = child.layoutParams as? LayoutParams
            if (lp != null && (lp.width != tileWidth || lp.height != tileHeight || lp.topMargin != margin || lp.bottomMargin != margin)) {
                lp.width = tileWidth
                lp.height = tileHeight
                lp.topMargin = margin
                lp.bottomMargin = margin
            }
        }
        super.onMeasure(widthSpec, heightSpec)
    }
}

/** ViewPager2 page adapter: only the visible/adjacent launcher pages own child views. */
class LauncherPagedGridAdapter(
    private val rowsProvider: () -> Int,
    private val columnsProvider: () -> Int,
    private val surfaceStyleProvider: () -> DesktopSurfaceStyle,
    private val fullscreenProvider: () -> Boolean,
    private val tileFactory: (DesktopApp, View?) -> View,
) : RecyclerView.Adapter<LauncherPagedGridAdapter.PageHolder>() {
    private var apps: List<DesktopApp> = emptyList()
    private val dirtyIcons = mutableSetOf<String>()
    private var scrolling = false
    private var pageLayers = false

    fun cachePages(pages: RecyclerView, enabled: Boolean) {
        pageLayers = enabled
        for (i in 0 until pages.childCount) preparePage(pages.getChildAt(i))
    }

    private fun preparePage(page: View) {
        page.setLayerType(if (pageLayers) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE, null)
        if (pageLayers && !scrolling && page.isHardwareAccelerated && page.isLaidOut && page.isAttachedToWindow) {
            page.buildLayer()
        }
    }

    fun setScrolling(value: Boolean) {
        scrolling = value
        if (!value) flushIcons()
    }

    fun refreshIcons(keys: Set<String>) {
        dirtyIcons.addAll(keys)
        if (!scrolling) flushIcons()
    }

    private fun flushIcons() {
        if (dirtyIcons.isEmpty()) return
        val pageSize = pageRows() * pageColumns()
        apps.forEachIndexed { index, app ->
            if (app.instanceKey in dirtyIcons) notifyItemChanged(index / pageSize, index % pageSize)
        }
        dirtyIcons.clear()
    }

    init {
        setHasStableIds(true)
    }

    fun submit(value: List<DesktopApp>) {
        apps = value
        notifyDataSetChanged()
    }

    private fun pageRows() = rowsProvider().coerceIn(2, 8)
    private fun pageColumns() = columnsProvider().coerceIn(3, 12)

    override fun getItemCount(): Int = DesktopCoreNative.pageCount(apps.size, pageRows(), pageColumns())

    override fun onViewAttachedToWindow(holder: PageHolder) {
        preparePage(holder.itemView)
    }

    override fun onViewDetachedFromWindow(holder: PageHolder) {
        holder.itemView.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    override fun getItemId(position: Int): Long {
        return position.toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
        val density = parent.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        val grid = LauncherCellGridLayout(parent.context).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            alignmentMode = GridLayout.ALIGN_BOUNDS
            useDefaultMargins = false
            clipToPadding = false
        }
        val card = MaterialCardView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            radius = dp(24).toFloat()
            cardElevation = 0f
            maxCardElevation = 0f
            strokeWidth = dp(1)
            useCompatPadding = false
            preventCornerOverlap = false
            clipChildren = true
            clipToPadding = false
            setContentPadding(dp(8), dp(8), dp(8), dp(8))
            addView(grid)
        }
        return PageHolder(card, grid)
    }

    override fun onBindViewHolder(holder: PageHolder, position: Int) {
        val rows = pageRows()
        val columns = pageColumns()
        val range = DesktopCoreNative.pageBounds(apps.size, rows, columns, position)
        val pageApps = if (range.isEmpty()) emptyList() else range.map { apps[it] }
        holder.bind(pageApps, rows, columns, position, surfaceStyleProvider(), fullscreenProvider(), tileFactory)
    }

    override fun onBindViewHolder(holder: PageHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) return onBindViewHolder(holder, position)
        val offset = position * pageRows() * pageColumns()
        for (index in payloads.filterIsInstance<Int>().distinct()) {
            holder.updateIcon(index, apps[offset + index])
        }
    }

    class PageHolder internal constructor(
        private val card: MaterialCardView,
        private val grid: LauncherCellGridLayout,
    ) : RecyclerView.ViewHolder(card) {
        fun updateIcon(index: Int, app: DesktopApp) {
            (grid.getChildAt(index) as MainActivity.LauncherTileView).updateIcon(app)
        }

        fun bind(
            apps: List<DesktopApp>,
            rows: Int,
            columns: Int,
            pageIndex: Int,
            surfaceStyle: DesktopSurfaceStyle,
            fullscreen: Boolean,
            tileFactory: (DesktopApp, View?) -> View,
        ) {
            card.contentDescription = "启动台第 ${pageIndex + 1} 页"
            if (fullscreen) {
                card.radius = 0f
                card.strokeWidth = 0
                card.setContentPadding(0, 0, 0, 0)
                card.setCardBackgroundColor(Color.TRANSPARENT)
            } else {
                val fill = when (surfaceStyle) {
                    DesktopSurfaceStyle.Gaussian -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, 156)
                    DesktopSurfaceStyle.Acrylic -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 174)
                    DesktopSurfaceStyle.Liquid, DesktopSurfaceStyle.Transparent -> Color.TRANSPARENT
                    DesktopSurfaceStyle.Solid -> Material3Tokens.SurfaceContainerLow
                }
                val stroke = when (surfaceStyle) {
                    DesktopSurfaceStyle.Liquid, DesktopSurfaceStyle.Transparent -> ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 104)
                    else -> ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 62)
                }
                card.radius = (24 * card.resources.displayMetrics.density).roundToInt().toFloat()
                card.strokeWidth = (1 * card.resources.displayMetrics.density).roundToInt()
                val pad = (8 * card.resources.displayMetrics.density).roundToInt()
                card.setContentPadding(pad, pad, pad, pad)
                card.setCardBackgroundColor(fill)
                card.setStrokeColor(stroke)
            }

            val density = card.resources.displayMetrics.density
            val horizontalMargin = (10 * density).roundToInt()
            val verticalMargin = (8 * density).roundToInt()
            grid.cellRows = rows
            grid.cellColumns = columns
            grid.horizontalMargin = horizontalMargin
            grid.verticalMargin = verticalMargin
            while (grid.childCount > apps.size) grid.removeViewAt(grid.childCount - 1)
            grid.rowCount = rows
            grid.columnCount = columns
            apps.forEachIndexed { index, app ->
                val row = index / columns
                val column = index % columns
                val existing = if (index < grid.childCount) grid.getChildAt(index) else null
                val tile = tileFactory(app, existing)
                val params = GridLayout.LayoutParams(
                    GridLayout.spec(row, 1),
                    GridLayout.spec(column, 1),
                ).apply {
                    width = 0
                    height = 0
                    setMargins(horizontalMargin, verticalMargin, horizontalMargin, verticalMargin)
                }
                if (tile === existing) {
                    tile.layoutParams = params
                } else {
                    grid.addView(tile, params)
                }
            }
        }
    }
}
