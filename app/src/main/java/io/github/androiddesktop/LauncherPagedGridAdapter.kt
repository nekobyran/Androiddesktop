package io.github.androiddesktop

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import androidx.recyclerview.widget.RecyclerView

/** ViewPager2 page adapter: at most the visible/adjacent 35-item pages own child views. */
class LauncherPagedGridAdapter(
    private val rowsProvider: () -> Int,
    private val columnsProvider: () -> Int,
    private val tileFactory: (DesktopApp) -> View,
) : RecyclerView.Adapter<LauncherPagedGridAdapter.PageHolder>() {
    private var apps: List<DesktopApp> = emptyList()

    init {
        setHasStableIds(true)
    }

    fun submit(value: List<DesktopApp>) {
        apps = value
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = DesktopCoreNative.pageCount(apps.size, rowsProvider(), columnsProvider())

    override fun getItemId(position: Int): Long {
        val range = DesktopCoreNative.pageBounds(apps.size, rowsProvider(), columnsProvider(), position)
        return range.firstOrNull()?.let { apps[it].packageName.hashCode().toLong() } ?: position.toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
        val grid = GridLayout(parent.context).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            alignmentMode = GridLayout.ALIGN_BOUNDS
            useDefaultMargins = false
            clipToPadding = false
        }
        return PageHolder(grid)
    }

    override fun onBindViewHolder(holder: PageHolder, position: Int) {
        val rows = rowsProvider().coerceIn(2, 8)
        val columns = columnsProvider().coerceIn(3, 12)
        val range = DesktopCoreNative.pageBounds(apps.size, rows, columns, position)
        val pageApps = if (range.isEmpty()) emptyList() else range.map { apps[it] }
        holder.bind(pageApps, rows, columns, tileFactory)
    }

    class PageHolder(private val grid: GridLayout) : RecyclerView.ViewHolder(grid) {
        fun bind(apps: List<DesktopApp>, rows: Int, columns: Int, tileFactory: (DesktopApp) -> View) {
            grid.removeAllViews()
            grid.rowCount = rows
            grid.columnCount = columns
            apps.forEachIndexed { index, app ->
                val row = index / columns
                val column = index % columns
                val tile = tileFactory(app)
                grid.addView(tile, GridLayout.LayoutParams(
                    GridLayout.spec(row, 1, 1f),
                    GridLayout.spec(column, 1, 1f),
                ).apply {
                    width = 0
                    height = 0
                    setMargins(2, 2, 2, 2)
                })
            }
        }
    }
}
