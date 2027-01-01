package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import androidx.core.graphics.ColorUtils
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
 * 自有 SVG 应用图标（[SvgAppIconRenderer]）已自带 PrimaryContainer / OnPrimaryContainer 动态配色，
 * 直接返回独立实例。其他应用在 [appIcon] 中使用相同的主题底板和图标边界。
 *
 * 取形分三步，逐级退化，保证任何图标都能落到纯层级色上：
 *  1. 自适应图标的前景 alpha 本身就是字形时直接使用；透明背景的普通图标也在后续兜底中复用。
 *  2. 统计不透明像素里出现最多的颜色作为底色，与底色差异明显的像素就是字形本身。
 *     低覆盖率不再直接丢弃；若底色选反则以互补区域作为字形。小图标、细线条仍保持实色。
 *  3. 整张图没有可利用的对比时，优先生成渐变轮廓；连轮廓都没有（老式方形图标）时
 *     退化成一枚不透明圆角砖。不会再把整张图标压成低透明度浅色块。
 *
 * 上色不是「所有字形像素涂同一个色值」：命中的像素先按源图像素算出相对亮度（等价于先转成黑白），
 * 再铺一条由层级色向浅色/深色延伸的对角渐变，亮像素落向亮端、暗像素落向暗端。图标原本的明暗层次、
 * 描边粗细和抗锯齿边缘因此保留，观感是一枚有体积感的 Material 单色图标，而不是一张剪影。
 *
 * 结果按字形色、底板色、源图身份和调用键缓存。键里带源 drawable 的身份：同一个包名会先给出占位图标、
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

    /** 有效字形至少占不透明区域千分之三；低于该值通常是噪点而不是图标主体。 */
    private const val InkCoverMin = 0.003f

    /** 超过该覆盖率说明底色判断反了，优先改画互补区域。 */
    private const val InkCoverMax = 0.90f

    /** 自适应图标前景 alpha 在合理范围内时，它就是原始字形。 */
    private const val AlphaShapeMin = 0.01f
    private const val AlphaShapeMax = 0.86f

    /** alpha 低于此值的边缘像素不参与取形，但仍会在输出时保留原抗锯齿透明度。 */
    private const val AlphaPixelThreshold = 16

    /** 读取底色时使用的边框宽度比例。 */
    private const val BorderSampleRatio = 0.12f

    /** 渐变起色向白偏移、终点色向黑偏移的比例：同一条层级色延伸出的 tonal 渐变。 */
    private const val GradientLightenRatio = 0.22f
    private const val GradientDarkenRatio = 0.34f

    /** 黑白亮度映射到 tonal 渐变时的整体提亮偏置，保证暗色图标仍有可辨识度。 */
    private const val GradientLuminanceBias = 0.18f

    /** 对角线方向额外附加的渐变扰动；源亮度决定亮暗端，位置只负责保留材质感。 */
    private const val GradientSpatialAmplitude = 0.22f

    /**
     * 缓存项必须抓住源 drawable：同一个包名会先给出占位图标（[DefaultAppIconDrawable]）、
     * 异步加载完成后再换成真图标，只按包名做键会把占位图标的字形串给真图标。
     * 持有源引用同时保证 [System.identityHashCode] 不会在条目存活期间被复用。
     */
    private class Glyph(val source: Drawable, val drawable: Drawable)

    private class SourceLayer(val drawable: Drawable, val alphaIsGlyph: Boolean)

    private val cache = LruCache<String, Glyph>(MaxCachedGlyphs)

    /** 全局开关：启动时随定制项同步，之后由 `MainActivity.applyDesktopCustomization` 维护。 */
    @Volatile
    private var enabled = false

    /** 开关变化时清空缓存：两种模式的字形不同，混用会串色。@return 状态是否真的发生变化。 */
    fun setEnabled(value: Boolean, contentOnly: Boolean = false): Boolean {
        val glass = value && contentOnly
        if (enabled == value && glass == contentOnlyEnabled) return false
        enabled = value
        contentOnlyEnabled = glass
        cache.evictAll()
        return true
    }

    fun isEnabled(): Boolean = enabled

    @Volatile
    internal var contentOnlyEnabled = false
        private set

    /** 单个包名换图标时局部失效。 */
    fun invalidate(key: String) {
        if (!enabled) return
        val keys = cache.snapshot().keys.filter { it.endsWith("|$key") }
        keys.forEach { cache.remove(it) }
    }

    /**
     * [source] 为 null 时原样返回，方便直接包在 `runCatching { … }.getOrNull()` 结果外面。
     * 缓存保留 ConstantState/Bitmap，每个消费 View 使用独立的可复制图标实例。
     */
    fun appIcon(
        key: String,
        source: Drawable?,
        color: Int = Material3Tokens.OnPrimaryContainer,
        resources: android.content.res.Resources? = null,
    ): Drawable? = of(key, source, color, resources, Material3Tokens.PrimaryContainer)
        ?.let { if (enabled) it else DesktopAppearance.icon(it) }

    fun of(
        key: String,
        source: Drawable?,
        color: Int = Material3Tokens.Primary,
        resources: android.content.res.Resources? = null,
        backplateColor: Int? = null,
    ): Drawable? {
        if (source == null) return null
        // 自有 SVG 应用图标已按统一主题色绘制，跳过二次染色；仍复制独立实例供各 View 使用。
        if (!enabled || SvgAppIconRenderer.isThemedIcon(source)) return copyOf(source, resources)
        val glass = contentOnlyEnabled && backplateColor != null
        val ink = if (glass) Material3Tokens.OnSurface else color
        val cacheKey = "${DesktopAppearance.shape}|$glass|$ink|$backplateColor|${System.identityHashCode(source)}|$key"
        val hit = cache.get(cacheKey)?.takeIf { it.source === source }
        val glyph = hit?.drawable
            ?: render(source, ink, backplateColor, glass)?.also { cache.put(cacheKey, Glyph(source, it)) }
        val result = copyOf(glyph ?: source, resources)
        return if (glass) GlassAppIcon(result) else result
    }

    /** 只共享 ConstantState/Bitmap，View 的 bounds、callback 和 mutate 状态各自独立。 */
    private fun copyOf(prototype: Drawable, resources: android.content.res.Resources?): Drawable =
        prototype.constantState?.newDrawable(resources)?.mutate() ?: prototype

    private fun render(source: Drawable, color: Int, backplateColor: Int?, glass: Boolean): Drawable? = runCatching {
        val layer = glyphLayer(source)
        val mask = Bitmap.createBitmap(GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        val previousBounds = Rect(layer.drawable.bounds)
        layer.drawable.setBounds(0, 0, GlyphPixels, GlyphPixels)
        layer.drawable.draw(Canvas(mask))
        layer.drawable.bounds = previousBounds

        val pixels = IntArray(GlyphPixels * GlyphPixels)
        mask.getPixels(pixels, 0, GlyphPixels, 0, 0, GlyphPixels, GlyphPixels)
        mask.recycle()

        val glyph = glyphPixels(pixels, color, layer.alphaIsGlyph)
        val out = if (glyph != null) {
            Bitmap.createBitmap(glyph, GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        } else {
            tileBitmap(color)
        }
        if (backplateColor == null) return@runCatching BitmapDrawable(null, out)

        val bitmap = Bitmap.createBitmap(GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val tile = Rect(0, 0, GlyphPixels, GlyphPixels)
        val plate = if (glass) RectF(tile) else SvgAppIconRenderer.drawBackplate(canvas, tile, backplateColor, Paint(Paint.ANTI_ALIAS_FLAG))
        val ink = glyph?.let(::glyphBounds)?.takeUnless { it.isEmpty } ?: tile
        val glyphSide = GlyphPixels * (1f - 2f * SvgAppIconRenderer.GlyphInsetFraction)
        val scale = glyphSide / maxOf(ink.width(), ink.height())
        val halfWidth = ink.width() * scale / 2f
        val halfHeight = ink.height() * scale / 2f
        canvas.drawBitmap(out, ink, RectF(
            plate.centerX() - halfWidth, plate.centerY() - halfHeight,
            plate.centerX() + halfWidth, plate.centerY() + halfHeight,
        ), Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (glass) colorFilter = android.graphics.PorterDuffColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
        })
        out.recycle()
        BitmapDrawable(null, bitmap)
    }.getOrNull()

    private fun glyphBounds(pixels: IntArray): Rect {
        val bounds = Rect()
        for (index in pixels.indices) {
            if ((pixels[index] ushr 24) < AlphaPixelThreshold) continue
            val x = index % GlyphPixels
            val y = index / GlyphPixels
            bounds.union(x, y, x + 1, y + 1)
        }
        return bounds
    }

    /** 自适应图标取 `foreground` 图层：它的 alpha 就是应用自己的字形，比整张合成图干净得多。 */
    private fun glyphLayer(source: Drawable): SourceLayer = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source is AdaptiveIconDrawable ->
            SourceLayer(source.foreground ?: source, alphaIsGlyph = true)
        else -> SourceLayer(source, alphaIsGlyph = false)
    }

    /**
     * 从渲染出来的遮罩里取出最终像素。命中的字形像素保留源图亮度后再套 Material 渐变；
     * 没有可用字形时返回 null，交由圆角砖兜底。
     */
    private fun glyphPixels(
        pixels: IntArray,
        color: Int,
        alphaIsGlyph: Boolean,
    ): IntArray? {
        val opaque = BooleanArray(pixels.size)
        var opaqueCount = 0
        for (i in pixels.indices) {
            if ((pixels[i] ushr 24) >= AlphaPixelThreshold) {
                opaque[i] = true
                opaqueCount++
            }
        }
        if (opaqueCount == 0) return null

        val alphaCoverage = opaqueCount.toFloat() / pixels.size
        if (alphaIsGlyph && alphaCoverage in AlphaShapeMin..AlphaShapeMax) {
            return colorize(pixels, opaque, color)
        }

        val base = dominantBaseColor(pixels, opaque)
        var ink = inkPixels(pixels, opaque, base, InkThreshold)
        var selected = selectGlyphMask(ink, opaque)
        if (selected == null) {
            ink = inkPixels(pixels, opaque, base, InkThresholdFaint)
            selected = selectGlyphMask(ink, opaque)
        }
        if (selected != null) return colorize(pixels, selected, color)
        if (alphaCoverage in AlphaShapeMin..AlphaShapeMax) {
            return colorize(pixels, opaque, color)
        }
        return null
    }

    /**
     * 字形取反通常发生在底色恰好是 logo 而不是背景时；这种情况下互补区域才是可辨认形状。
     */
    private fun selectGlyphMask(mask: BooleanArray, opaque: BooleanArray): BooleanArray? {
        var maskCount = 0
        var opaqueCount = 0
        for (i in mask.indices) {
            if (!opaque[i]) continue
            opaqueCount++
            if (mask[i]) maskCount++
        }
        if (opaqueCount == 0) return null

        val coverage = maskCount.toFloat() / opaqueCount
        if (coverage in InkCoverMin..InkCoverMax) return mask
        if (coverage <= InkCoverMax) return null

        val inverse = BooleanArray(mask.size)
        var inverseCount = 0
        for (i in mask.indices) {
            if (opaque[i] && !mask[i]) {
                inverse[i] = true
                inverseCount++
            }
        }
        val inverseCoverage = inverseCount.toFloat() / opaqueCount
        return if (inverseCoverage in InkCoverMin..InkCoverMax) inverse else null
    }

    /**
     * 把命中的像素上色：先把源图亮度映射到一条由层级色延伸出的 tonal 渐变，再叠加轻微的对角线扰动。
     *
     * 源图 alpha 原样保留，所以抗锯齿边缘依旧平滑；亮度是渐变主层级，所以图标原本的明暗层次还在，
     * 对角线位置只负责给同一亮度增加一点材质感，不会抵消源图内部对比。
     */
    private fun colorize(
        pixels: IntArray,
        mask: BooleanArray,
        color: Int,
    ): IntArray {
        val gradientStart = gradientStart(color)
        val gradientEnd = gradientEnd(color)
        val span = ((GlyphPixels - 1) * 2).coerceAtLeast(1)
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            if (!mask[i]) continue
            val alpha = pixels[i] ushr 24
            if (alpha == 0) continue
            val x = i % GlyphPixels
            val y = i / GlyphPixels
            val luminance = relativeLuminance(pixels[i])
            val tonalDarkness = 1f - luminance
            val spatial = (x + y).toFloat() / span - 0.5f
            val mix = (
                GradientLuminanceBias +
                    tonalDarkness * (1f - GradientLuminanceBias) +
                    spatial * GradientSpatialAmplitude
                ).coerceIn(0f, 1f)
            val tone = ColorUtils.blendARGB(gradientStart, gradientEnd, mix)
            out[i] = (alpha shl 24) or (tone and 0xFFFFFF)
        }
        return out
    }

    /** 源像素的相对亮度 0..1，也就是「先转黑白」那一步的灰度值。 */
    private fun relativeLuminance(px: Int): Float {
        val red = (px shr 16) and 0xFF
        val green = (px shr 8) and 0xFF
        val blue = px and 0xFF
        return (0.2126f * red + 0.7152f * green + 0.0722f * blue) / 255f
    }

    /** 渐变起点：层级色向白偏移，作为图标左上侧的亮部。 */
    fun gradientStart(color: Int): Int = ColorUtils.blendARGB(color, Color.WHITE, GradientLightenRatio)

    /** 渐变终点：层级色向黑偏移，作为图标右下侧的暗部。 */
    fun gradientEnd(color: Int): Int = ColorUtils.blendARGB(color, Color.BLACK, GradientDarkenRatio)

    /** 优先从图标外圈采样底色；外圈比整图直方图更不容易被大面积 logo 带偏。 */
    private fun dominantBaseColor(pixels: IntArray, opaque: BooleanArray): Int {
        val histogram = IntArray(1 shl 15)
        val border = (GlyphPixels * BorderSampleRatio).toInt().coerceAtLeast(1)
        var borderSamples = 0
        for (y in 0 until GlyphPixels) {
            for (x in 0 until GlyphPixels) {
                if (y >= border && y < GlyphPixels - border &&
                    x >= border && x < GlyphPixels - border) {
                    continue
                }
                val index = y * GlyphPixels + x
                if (!opaque[index]) continue
                histogram[baseBucket(pixels[index])]++
                borderSamples++
            }
        }

        if (borderSamples < GlyphPixels) {
            histogram.fill(0)
            for (i in pixels.indices) {
                if (opaque[i]) histogram[baseBucket(pixels[i])]++
            }
        }
        var bestBucket = 0
        var bestCount = -1
        for (bucket in histogram.indices) {
            if (histogram[bucket] > bestCount) {
                bestCount = histogram[bucket]
                bestBucket = bucket
            }
        }
        val red = ((bestBucket shr 10) and 0x1F) shl 3
        val green = ((bestBucket shr 5) and 0x1F) shl 3
        val blue = (bestBucket and 0x1F) shl 3
        return (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    }

    /** 5-5-5 量化后的颜色下标，用来统计底色。 */
    private fun baseBucket(px: Int): Int =
        (((px shr 19) and 0x1F) shl 10) or (((px shr 11) and 0x1F) shl 5) or ((px shr 3) and 0x1F)

    private fun inkPixels(
        pixels: IntArray,
        opaque: BooleanArray,
        base: Int,
        threshold: Int,
    ): BooleanArray {
        val baseR = (base shr 16) and 0xFF
        val baseG = (base shr 8) and 0xFF
        val baseB = base and 0xFF
        val ink = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            if (!opaque[i]) continue
            val px = pixels[i]
            val diff = maxOf(
                abs(((px shr 16) and 0xFF) - baseR),
                abs(((px shr 8) and 0xFF) - baseG),
                abs((px and 0xFF) - baseB),
            )
            if (diff > threshold) ink[i] = true
        }
        return ink
    }

    /** 没有轮廓可用时的兜底：一枚同层级色渐变圆角砖。 */
    private fun tileBitmap(color: Int): Bitmap {
        val out = Bitmap.createBitmap(GlyphPixels, GlyphPixels, Bitmap.Config.ARGB_8888)
        val inset = GlyphPixels * 0.02f
        val radius = GlyphPixels * 0.5f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                inset,
                inset,
                GlyphPixels - inset,
                GlyphPixels - inset,
                gradientStart(color),
                gradientEnd(color),
                Shader.TileMode.CLAMP,
            )
        }
        Canvas(out).drawRoundRect(
            RectF(inset, inset, GlyphPixels - inset, GlyphPixels - inset),
            radius,
            radius,
            paint,
        )
        return out
    }
}
