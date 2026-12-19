package io.github.androiddesktop

import android.content.Context
import android.graphics.BitmapFactory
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
            val thumbnail = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                if (id == BUILT_IN_WALLPAPER_ID) {
                    observeWallpaperClock()
                    setImageDrawable(DesktopWallpaperDrawable())
                } else {
                    loadPreview(this, Uri.parse(id))
                }
            }
            addView(MaterialCardView(context).apply {
                radius = dp(16).toFloat()
                cardElevation = 0f
                isSelected = index == 0
                strokeColor = Material3Tokens.Primary
                strokeWidth = if (isSelected) dp(2) else 0
                contentDescription = if (id == BUILT_IN_WALLPAPER_ID) "默认壁纸" else "壁纸 ${index + 1}"
                addView(thumbnail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                setOnClickListener { select(id) }
            })
        }
    }

    private fun loadPreview(image: ImageView, uri: Uri) {
        val resolver = context.contentResolver
        val target = dp(216)
        CoreIoDispatcher.execute {
            val bitmap = try {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                options.inJustDecodeBounds = false
                while (minOf(options.outWidth, options.outHeight) / options.inSampleSize >= target * 2) {
                    options.inSampleSize *= 2
                }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } catch (error: java.io.IOException) {
                android.util.Log.w("AccountWallpaper", "无法读取壁纸预览", error)
                null
            } catch (error: SecurityException) {
                android.util.Log.w("AccountWallpaper", "壁纸读取授权已失效", error)
                null
            }
            image.post {
                if (bitmap == null) image.setImageResource(R.drawable.ic_wallpaper_24)
                else image.setImageBitmap(bitmap)
            }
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
