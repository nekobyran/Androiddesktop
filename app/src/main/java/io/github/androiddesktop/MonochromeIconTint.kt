package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import kotlin.math.abs

/**
 * 「全图标纯色模式」的渲染内核：把任意应用图标压成一枚单色字形，颜色取 Material 层级角色。
 *
 * 规则（与 Material 3 的容器/内容色规则一致）：
 *  - 桌面、Dock、启动台、工作台等直接铺在壁纸上的图标 → [Material3Tokens.Primary]；
 *  - 顶栏左侧应用胶囊（PrimaryContainer）内的图标 → `OnPrimaryContainer`；
 *  - 顶栏控制胶囊（SecondaryContainer）内的图标 → `OnSecondaryContainer`；
 *  - 顶栏通知胶囊（TertiaryContainer）内的图标 → `OnTertiaryContainer`；
 *  - 设置页、面板等 Surface 面上的入口图标 → `OnSurfaceVariant`。
 *
 * 取形分三步，逐级退化，保证任何图标都能落到纯层级色上：
 *  1. **墨迹**：统计不透明像素里出现最多的颜色作为底色，与底色差异明显的像素就是字形本身
 *     （自适应图标取 `foreground` 图层，普通图标取整张位图）。这一步把"白圆底+彩色 logo"
 *     这类图标分离成可辨认的字形，避免整张图压成一坨实心色块。
 *  2. 字形叠在 22% 的淡色轮廓上（Material 单色图标的标准观感：淡色底 + 实色字形）。
 *  3. 整张图没有可利用的对比（纯色底砖）时只用轮廓；连轮廓都没有（老式方形图标）时
 *     退化成一枚同色圆角砖——仍然是纯层级色，不会露出原始彩色像素。
 *
 * 结果按 `颜色|源图标识|缓存键` 缓存。键里带源 drawable 的身份：同一个包名会先给出占位图标、
 * 异步加载完成后再换成真图标，只按包名做键会把占位图标的字形串给真图标。缓存项同时持有源引用，
 * 保证身份标识在条目存活期间不会被复用。开关关闭时零成本直通。
 */
object MonochromeIconTint {

    /** 字形位图的边长。桌面图标最大约 110px，128 足够清晰且单张只占 64KB。 */
    private const val GlyphPixels = 128

    private const val MaxCachedGlyphs = 96

    /** 与底色的最大通道差超过该值就算字形像素。 */
    private const val InkThreshold = 56

    /** 近纯色图标（例如白底细线）用这个更低的阈值再试一次，尽量抠出字形。 */
    private const val InkThresholdFaint = 24

    /** 字形覆盖率低于下限说明几乎没抠出东西，高于上限说明整张图都是"字形"，两者都退回轮廓。 */
    private const val InkCoverMin = 0.03f

    private const val InkCoverMax = 0.85f

    /** 轮廓底色的透明度（0-255），对应 Material 里"淡色容器 + 实色字形"的层级关系。 */
    private const val UnderlayAlpha = 56

    /**
     * 缓存项必须抓住源 drawable：同一个包名会先给出占位图标（[DefaultAppIconDrawable]）、
     * 异步加载完成后再换成真图标，只按包名做键会把占位图标的字形串给真图标。
     * 持有源引用同时保证 [System.identityHashCode] 不会在条目存活期间被复用。
     */
    private class Glyph(val source: Drawable, val drawable: Drawable)

    private val cache = LruCache<String, Glyph>(MaxCachedGlyphs)

    /** 全局开关：启动时随定制项同步，之后由 `MainActivity.applyDesktopCustomization` 维护。 */
    @Volatile
    private var enabled = false

    /** 开关变化时清空缓存：两种模式的字形不同，混用会串色。@return 状态是否真的发生变化。 */
    fun setEnabled(value: Boolean): Boolean {
        if (enabled == value) return false
        enabled = value
        cache.evictAll()
        return true
    }

    fun isEnabled(): Boolean = enabled

    /** 单个包名换图标时局部失效。 */
    fun invalidate(key: String) {
        if (!enabled) return
        val keys = cache.snapshot().keys.filter { it.endsWith("|$key") }
        keys.forEach { cache.remove(it) }
    }

    /**
     * [source] 为 null 时原样返回，方便直接包在 `runCatching { … }.getOrNull()` 结果外面。
     * 开关关闭时零成本直通，不影响非纯色模式的观感与开销。
     */
    fun of(key: String, source: Drawable?, color: Int = Material3Tokens.Primary): Drawable? {
        if (!enabled || source == null) return source
        val cacheKey = "${Integer.toHexString(color)}|${System.identityHashCode(source)}|$key"
        cache.get(cacheKey)?.takeIf { it.source === source }?.let { return it.drawable }
        val glyph = render(source, color) ?: return source
        cache.put(cacheKey, Glyph(source, glyph))
        return glyph
    }

    private fun render(source: Drawable, color: Int): Drawable? = runCatching {
        val layer = glyphLayer(source)
        val mask = Bitmap.createBitmap(GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        val previousBounds = Rect(layer.bounds)
        layer.setBounds(0, 0, GlyphPixels, GlyphPixels)
        layer.draw(Canvas(mask))
        layer.bounds = previousBounds

        val pixels = IntArray(GlyphPixels * GlyphPixels)
        mask.getPixels(pixels, 0, GlyphPixels, 0, 0, GlyphPixels, GlyphPixels)
        mask.recycle()

        val glyph = glyphPixels(pixels, color)
        val out = if (glyph != null) {
            Bitmap.createBitmap(glyph, GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        } else {
            tileBitmap(color)
        }
        BitmapDrawable(null, out)
    }.getOrNull()

    /** 自适应图标取 `foreground` 图层：它的 alpha 就是应用自己的字形，比整张合成图干净得多。 */
    private fun glyphLayer(source: Drawable): Drawable = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source is AdaptiveIconDrawable ->
            source.foreground ?: source
        else -> source
    }

    /**
     * 从渲染出来的遮罩里取出最终像素：淡色轮廓打底，字形覆盖在上面。
     * @return null 表示整张遮罩完全不透明（老式方形图标），没有可利用的轮廓。
     */
    private fun glyphPixels(pixels: IntArray, color: Int): IntArray? {
        val total = pixels.size
        val histogram = IntArray(1 shl 15)
        var anyTransparent = false
        for (px in pixels) {
            if (px ushr 24 < 250) anyTransparent = true
            if (px ushr 24 >= 200) histogram[baseBucket(px)]++
        }
        if (!anyTransparent) return null

        var bestBucket = 0
        var bestCount = -1
        for (bucket in histogram.indices) {
            if (histogram[bucket] > bestCount) {
                bestCount = histogram[bucket]
                bestBucket = bucket
            }
        }
        val baseR = ((bestBucket shr 10) and 0x1F) shl 3
        val baseG = ((bestBucket shr 5) and 0x1F) shl 3
        val baseB = (bestBucket and 0x1F) shl 3

        var ink = inkPixels(pixels, baseR, baseG, baseB, InkThreshold)
        var cover = ink.count { it }.toFloat() / total
        if (cover < InkCoverMin) {
            ink = inkPixels(pixels, baseR, baseG, baseB, InkThresholdFaint)
            cover = ink.count { it }.toFloat() / total
        }
        val useInk = cover in InkCoverMin..InkCoverMax

        val rgb = color and 0xFFFFFF
        val out = IntArray(total)
        for (i in pixels.indices) {
            val alpha = pixels[i] ushr 24
            if (alpha == 0) continue
            out[i] = if (!useInk || ink[i]) {
                (alpha shl 24) or rgb
            } else {
                ((alpha * UnderlayAlpha / 255) shl 24) or rgb
            }
        }
        return out
    }

    /** 5-5-5 量化后的颜色下标，用来统计底色。 */
    private fun baseBucket(px: Int): Int =
        (((px shr 19) and 0x1F) shl 10) or (((px shr 11) and 0x1F) shl 5) or ((px shr 3) and 0x1F)

    private fun inkPixels(pixels: IntArray, baseR: Int, baseG: Int, baseB: Int, threshold: Int): BooleanArray {
        val ink = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            if (px ushr 24 < 200) continue
            val diff = maxOf(
                abs(((px shr 16) and 0xFF) - baseR),
                abs(((px shr 8) and 0xFF) - baseG),
                abs((px and 0xFF) - baseB),
            )
            if (diff > threshold) ink[i] = true
        }
        return ink
    }

    /** 没有轮廓可用时的兜底：一枚同色圆角砖。 */
    private fun tileBitmap(color: Int): Bitmap {
        val out = Bitmap.createBitmap(GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        val inset = GlyphPixels * 0.02f
        val radius = GlyphPixels * 0.24f
        Canvas(out).drawRoundRect(
            RectF(inset, inset, GlyphPixels - inset, GlyphPixels - inset),
            radius,
            radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color },
        )
        return out
    }
}
