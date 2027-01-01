package io.github.androiddesktop

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import io.github.androiddesktop.KotlinDesignActionMenu.Item
import kotlin.math.roundToInt

// Geometry and alignment follow Madelena's Metrology Start Menu (MIT).
// https://github.com/ramensoftware/windhawk-mods/blob/main/mods/metrology-start-menu.wh.cpp
internal enum class StartTileSize(val columns: Int, val rows: Int, val icon: Int, val title: String) {
    Small(1, 1, 24, "小"),
    Medium(2, 2, 40, "中"),
    Wide(4, 2, 40, "宽"),
    Large(4, 4, 72, "大"),
}

internal class StartTileLayout(private val context: Context) {
    private val prefs = context.getSharedPreferences("start_tile_layout", Context.MODE_PRIVATE)
    val pinned = context.desktopText("已固定")
    val all = context.desktopText("所有应用")

    fun initialize(tiles: List<DesktopStartTile>) {
        if (tiles.isEmpty() || prefs.getBoolean("initialized", false)) return
        val edit = prefs.edit().putBoolean("initialized", true)
        // A previous unpin still has an order entry, even after the last pin was removed.
        if (prefs.all.keys.none { it.startsWith("group.") || it.startsWith("order.") }) {
            val unique = tiles.distinctBy { it.app.packageName }
            val first = unique.distinctBy { it.app.label }
            val selected = (first + unique).distinctBy { it.app.instanceKey }.take(9)
            selected.forEachIndexed { index, tile ->
                val key = tile.app.instanceKey
                edit.putString("group.$key", "").putLong("order.$key", index.toLong())
                if ((index == 0 || index == 6) && !prefs.contains("size.$key")) {
                    edit.putInt("size.$key", StartTileSize.Wide.ordinal)
                }
            }
            edit.putLong("clock", selected.size.toLong())
        }
        edit.apply()
    }

    fun size(key: String): StartTileSize =
        StartTileSize.entries[prefs.getInt("size.$key", StartTileSize.Medium.ordinal)]

    fun group(key: String): String = when (val name = prefs.getString("group.$key", null)) {
        null -> all
        "" -> pinned
        else -> name
    }

    fun rank(key: String) = prefs.getLong("order.$key", 0L)

    fun move(key: String, group: String, first: Boolean) {
        val clock = prefs.getLong("clock", 0L) + 1L
        val edit = prefs.edit().putLong("clock", clock).putLong("order.$key", if (first) -clock else clock)
        when (group) {
            all -> edit.remove("group.$key")
            pinned -> edit.putString("group.$key", "")
            else -> edit.putString("group.$key", group)
        }
        edit.apply()
    }

    fun insertBefore(key: String, destination: String, members: List<String>) {
        val target = group(destination)
        val ordered = members.filter { it != key && group(it) == target }.sortedBy(::rank).toMutableList()
        ordered.add(ordered.indexOf(destination), key)
        val edit = prefs.edit()
        when (target) {
            all -> edit.remove("group.$key")
            pinned -> edit.putString("group.$key", "")
            else -> edit.putString("group.$key", target)
        }
        ordered.forEachIndexed { index, member -> edit.putLong("order.$member", index.toLong()) }
        edit.putLong("clock", maxOf(ordered.size.toLong(), prefs.getLong("clock", 0L))).apply()
    }

    fun menu(anchor: View, key: String, groups: List<String>, changed: () -> Unit, image: () -> Unit) {
        val group = group(key)
        val fixed = group != all
        val sizes = StartTileSize.entries.mapIndexed { index, option ->
            Item(10 + index, context.desktopText(option.title),
                iconRes = if (size(key) == option) R.drawable.ic_check_24 else R.drawable.ic_view_grid_24) {
                prefs.edit().putInt("size.$key", option.ordinal).apply()
                changed()
            }
        }
        val destinations = groups.filter { it != all && it != group }.mapIndexed { index, name ->
            Item(20 + index, name, iconRes = R.drawable.ic_folder_24) {
                move(key, name, false)
                changed()
            }
        } + Item(7, context.desktopText("新建分组"), iconRes = R.drawable.ic_folder_add_24) {
            val field = EditText(context).apply {
                hint = context.desktopText("分组名称")
                setSingleLine()
            }
            AppWindowDialog(context).setTitle(context.desktopText("新建分组")).setView(field)
                .setNegativeButton(context.desktopText("取消"), null)
                .setPositiveButton(context.desktopText("确定")) { _, _ ->
                    val name = field.text.toString().trim()
                    if (name.isNotEmpty()) {
                        move(key, name, false)
                        changed()
                    }
                }.show()
        }
        val items = mutableListOf(
            Item(1, context.desktopText(if (fixed) "取消固定" else "固定到开始菜单"), iconRes = R.drawable.ic_pin_24) {
                move(key, if (fixed) all else pinned, false)
                changed()
            },
            Item(3, context.desktopText(if (fixed) "移到分组" else "固定到分组"), iconRes = R.drawable.ic_folder_24, children = destinations),
        )
        if (fixed) {
            items += Item(2, context.desktopText("调整大小"), iconRes = R.drawable.ic_view_grid_24, children = sizes)
            items += Item(4, context.desktopText("移到组首"), iconRes = R.drawable.ic_arrow_up_24) {
                move(key, group, true)
                changed()
            }
            items += Item(5, context.desktopText("磁贴图片"), iconRes = R.drawable.ic_wallpaper_24, onInvoke = image)
        }
        KotlinDesignActionMenu.show(anchor, items, android.view.Gravity.CENTER)
    }
}

/** One group uses six cells, with non-small tiles aligned to a two-cell grid. */
internal class StartTileGrid(context: Context) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val sizes = ArrayList<StartTileSize>()
    private val positions = ArrayList<android.graphics.Point>()
    private var measuredFor = -1
    private var gridHeight = 0

    fun addTile(view: View, size: StartTileSize) {
        sizes.add(size)
        positions.add(android.graphics.Point())
        addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cells = if (width + 2 >= (308 * density).roundToInt()) 6 else 4
        val pitch = minOf(52 * density, (width + 4 * density) / cells)
        val gap = (4 * density).roundToInt()
        if (width != measuredFor) {
            measuredFor = width
            val occupied = ArrayList<Int>()
            val next = IntArray(StartTileSize.entries.size)
            val offset = ((width - cells * pitch + gap) / 2).roundToInt()
            sizes.forEachIndexed { i, size ->
                val step = if (size == StartTileSize.Small) 1 else 2
                var index = next[size.ordinal]
                var x: Int
                var y: Int
                while (true) {
                    x = index % cells
                    y = index / cells
                    if (y % step != 0) {
                        index = (y + 1) * cells
                        continue
                    }
                    val mask = ((1 shl size.columns) - 1) shl x
                    if (x + size.columns <= cells && (y until y + size.rows).none {
                            it < occupied.size && (occupied[it] and mask) != 0
                        }) {
                        while (occupied.size < y + size.rows) occupied.add(0)
                        for (row in y until y + size.rows) occupied[row] = occupied[row] or mask
                        break
                    }
                    index += step
                }
                next[size.ordinal] = index + step
                positions[i].set(offset + (x * pitch).roundToInt(), (y * pitch).roundToInt())
            }
            gridHeight = (occupied.size * pitch).roundToInt() - gap
        }
        sizes.forEachIndexed { i, size ->
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(((size.columns * pitch).roundToInt() - gap).coerceAtLeast(1), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(((size.rows * pitch).roundToInt() - gap).coerceAtLeast(1), MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, gridHeight.coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        positions.forEachIndexed { i, point ->
            val child = getChildAt(i)
            child.layout(point.x, point.y, point.x + child.measuredWidth, point.y + child.measuredHeight)
        }
    }
}
