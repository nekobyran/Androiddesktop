package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Path
import androidx.core.graphics.ColorUtils
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.google.android.material.card.MaterialCardView
import kotlin.math.roundToInt

/** Nyxuri AccountPage.qml at 31d080c. The active wallpaper occupies the first cell. */
internal class AccountWallpaperGrid(
    context: Context,
    choices: List<String>,
    select: (String) -> Unit,
) : ViewGroup(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private val gap = dp(8)
    private var columns = 3

    init {
        choices.forEachIndexed { index, id ->
            val thumbnail = object : ImageView(context) {
                private val mask = Path()

                override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                    super.onSizeChanged(w, h, oldw, oldh)
                    val corner = dp(12).toFloat()
                    mask.rewind()
                    mask.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), corner, corner, Path.Direction.CW)
                }

                override fun onDraw(canvas: Canvas) {
                    val saved = canvas.save()
                    canvas.clipPath(mask)
                    super.onDraw(canvas)
                    canvas.restoreToCount(saved)
                }
            }.apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (id == BUILT_IN_WALLPAPER_ID) observeWallpaperClock()
                showWallpaperPreview(id, 216)
            }
            addView(MaterialCardView(context).apply {
                radius = dp(12).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(Material3Tokens.SurfaceContainer)
                rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 26))
                isFocusable = true
                isSelected = index == 0
                strokeColor = Material3Tokens.Primary
                strokeWidth = if (isSelected) dp(2) else 0
                val name = if (id == BUILT_IN_WALLPAPER_ID) context.desktopText("默认壁纸")
                    else Uri.parse(id).lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: context.desktopText("壁纸 %d").format(index + 1)
                contentDescription = context.desktopText("使用壁纸 %s").format(name)
                addView(thumbnail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                setOnClickListener { select(id) }
            })
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns = if (width >= dp(640)) 6 else 3
        val cell = (width - (columns - 1) * gap).coerceAtLeast(0) / columns.toFloat()
        val height = (cell / 1.25f).roundToInt()
        for (i in 0 until childCount) {
            val column = i % columns
            val size = ((column + 1) * cell).roundToInt() - (column * cell).roundToInt()
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
        val rows = (childCount + columns - 1) / columns
        setMeasuredDimension(width, rows * height + (rows - 1) * gap)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var x = 0
        for (i in 0 until childCount) {
            if (i % columns == 0) x = 0
            val tile = getChildAt(i)
            val y = i / columns * (tile.measuredHeight + gap)
            tile.layout(x, y, x + tile.measuredWidth, y + tile.measuredHeight)
            x += tile.measuredWidth + gap
        }
    }
}
