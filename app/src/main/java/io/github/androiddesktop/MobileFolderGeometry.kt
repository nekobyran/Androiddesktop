package io.github.androiddesktop

import kotlin.math.abs

internal data class FolderSpan(val width: Int = 1, val height: Int = 1) {
    val area get() = width * height
    val large get() = area > 1
    fun fit(columns: Int, rows: Int) = FolderSpan(width.coerceIn(1, columns), height.coerceIn(1, rows))
}

internal data class MobilePlacement(val id: String, val col: Int, val row: Int, val span: FolderSpan)

internal fun MobilePlacement.cells(): Sequence<Pair<Int, Int>> = sequence {
    for (y in row until row + span.height) {
        for (x in col until col + span.width) yield(x to y)
    }
}

/** Keep input order in the result, even when a dragged item takes precedence. */
internal fun packMobileGrid(
    columns: Int,
    rows: Int,
    items: List<MobilePlacement>,
    priority: String? = null,
): List<MobilePlacement>? {
    if (items.any { it.span.width !in 1..columns || it.span.height !in 1..rows }) return null
    if (items.sumOf { it.span.area } > columns * rows) return null
    val bin = items.firstOrNull { it.id == RecycleBinStore.ICON_ID }
    val dragged = items.firstOrNull { it.id == priority && it !== bin }
    val large = items.filter { it.span.large }.sortedByDescending { it.span.area }
    val singles = items.filterNot { it.span.large }

    fun attempt(pinBin: Boolean, pinDrag: Boolean, compact: Boolean): List<MobilePlacement>? {
        val packing = FolderPacking(columns, rows)
        val placed = mutableMapOf<String, MobilePlacement>()
        fun reserve(item: MobilePlacement): Boolean {
            if (!packing.reserve(item.col, item.row, item.span)) return false
            placed[item.id] = item
            return true
        }
        fun placeBin(): Boolean {
            if (bin == null) return true
            val (x, y) = packing.place(bin.col, bin.row, bin.span) ?: return false
            placed[bin.id] = bin.copy(col = x, row = y)
            return true
        }
        // Only a manually positioned multi-cell folder can displace the bin.
        if (pinDrag && dragged != null && !dragged.span.large && bin != null && !reserve(bin)) return null
        if (pinDrag && dragged != null && !reserve(dragged)) return null
        if (pinBin && bin != null && bin.id !in placed && !placeBin()) return null
        for (item in large) {
            if (item.id in placed) continue
            val slot = if (compact) {
                packing.placeFirst(item.span)
            } else {
                packing.place(item.col, item.row, item.span)
            }
            val (x, y) = slot ?: return null
            placed[item.id] = item.copy(col = x, row = y)
        }
        if (!pinBin && !placeBin()) return null
        // A displaced icon must not take an unaffected neighbour's original cell.
        for (item in singles) {
            if (item.id !in placed) reserve(item)
        }
        for (item in singles) {
            if (item.id in placed) continue
            val (x, y) = packing.place(item.col, item.row, item.span) ?: return null
            placed[item.id] = item.copy(col = x, row = y)
        }
        return items.map { placed.getValue(it.id) }
    }

    fun arrange(pinDrag: Boolean): List<MobilePlacement>? {
        attempt(pinBin = true, pinDrag = pinDrag, compact = false)?.let { return it }
        if (large.isEmpty()) return null
        attempt(pinBin = true, pinDrag = pinDrag, compact = true)?.let { return it }
        if (bin == null || (pinDrag && dragged?.span?.large != true)) return null
        // A bin placed at the nearest cell may block the only remaining rectangle.
        return attempt(pinBin = false, pinDrag = pinDrag, compact = false)
            ?: attempt(pinBin = false, pinDrag = pinDrag, compact = true)
    }

    if (dragged != null) arrange(pinDrag = true)?.let { return it }
    return arrange(pinDrag = false)
}

/** Reserve the complete folder rectangle before assigning displaced icons to the nearest free cell. */
internal class FolderPacking(private val columns: Int, private val rows: Int) {
    private val occupied = BooleanArray(columns * rows)

    private fun available(x: Int, y: Int, span: FolderSpan): Boolean =
        (y until y + span.height).all { r ->
            (x until x + span.width).none { c -> occupied[r * columns + c] }
        }

    fun reserve(col: Int, row: Int, span: FolderSpan): Boolean {
        if (col !in 0..columns - span.width || row !in 0..rows - span.height) return false
        if (!available(col, row, span)) return false
        for (r in row until row + span.height) occupied.fill(true, r * columns + col, r * columns + col + span.width)
        return true
    }

    fun placeFirst(span: FolderSpan): Pair<Int, Int>? {
        for (y in 0..rows - span.height) {
            for (x in 0..columns - span.width) {
                if (reserve(x, y, span)) return x to y
            }
        }
        return null
    }

    fun place(col: Int, row: Int, span: FolderSpan): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var cost = Int.MAX_VALUE
        search@ for (y in 0..rows - span.height) {
            for (x in 0..columns - span.width) {
                val distance = abs(x - col) + abs(y - row)
                if (distance >= cost) continue
                if (!available(x, y, span)) continue
                best = x to y
                cost = distance
                if (cost == 0) break@search
            }
        }
        val (x, y) = best ?: return null
        reserve(x, y, span)
        return x to y
    }
}

internal class MobileBlurTransition(private val applyRadius: (Float) -> Unit) {
    private var animation: android.animation.ValueAnimator? = null
    private var radius = 0f

    fun animate(context: android.content.Context, target: Float, time: Long) {
        animation?.cancel()
        if (target == radius) return
        if (time == 0L || AppMotion.reducedMotion(context)) {
            radius = target
            applyRadius(radius)
            return
        }
        animation = android.animation.ValueAnimator.ofFloat(radius, target).apply {
            duration = time
            interpolator = MotionTokens.EaseOut
            addUpdateListener {
                radius = it.animatedValue as Float
                applyRadius(radius)
            }
            start()
        }
    }
}
