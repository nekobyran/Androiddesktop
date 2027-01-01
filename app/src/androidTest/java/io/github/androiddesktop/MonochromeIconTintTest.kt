package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MonochromeIconTintTest {
    private companion object {
        /** 对照图用的 Material Primary（暗色 tonal palette），只为口径稳定。 */
        val SheetColor = 0xFFD0BCFF.toInt()
    }

    private var previousEnabled = false
    private var previousContentOnly = false

    @Before
    fun enableMonochromeRendering() {
        previousEnabled = MonochromeIconTint.isEnabled()
        previousContentOnly = MonochromeIconTint.contentOnlyEnabled
        MonochromeIconTint.setEnabled(true)
    }

    @After
    fun restoreMonochromeRendering() {
        MonochromeIconTint.setEnabled(previousEnabled, previousContentOnly)
    }

    @Test
    fun roundedLegacyIconKeepsSmallLogoOpaque() {
        val source = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(245, 245, 245)
        canvas.drawRoundRect(RectF(8f, 8f, 120f, 120f), 32f, 32f, paint)
        paint.color = Color.rgb(18, 18, 24)
        canvas.drawRoundRect(RectF(56f, 56f, 72f, 72f), 5f, 5f, paint)

        val output = render("rounded-legacy-small-logo", source)

        assertEquals(255, Color.alpha(output.getPixel(64, 64)))
        assertEquals(0, Color.alpha(output.getPixel(1, 1)))
        assertTrue(alphaCoverage(output) < 0.20f)
    }

    @Test
    fun transparentGlyphRemainsFullyOpaque() {
        val source = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        Canvas(source).drawRoundRect(
            RectF(48f, 48f, 80f, 80f),
            10f,
            10f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE },
        )

        val output = render("transparent-glyph", source)

        assertEquals(255, Color.alpha(output.getPixel(64, 64)))
        assertEquals(0, Color.alpha(output.getPixel(4, 4)))
        assertTrue(alphaCoverage(output) < 0.20f)
    }

    @Test
    fun contentOnlySharesGradientAndTranslucentPlate() {
        MonochromeIconTint.setEnabled(true, true)
        val source = BitmapDrawable(null, singleColorGlyph(Color.WHITE))
        val external = requireNotNull(MonochromeIconTint.appIcon("glass", source))
        val builtin = requireNotNull(SvgAppIconRenderer.drawableFor("io.github.androiddesktop.internal.settings"))
        for (icon in listOf(external, builtin)) {
            val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, 128, 128)
            icon.draw(Canvas(bitmap))
            assertEquals(0, Color.alpha(bitmap.getPixel(2, 2)))
            assertTrue(Color.alpha(bitmap.getPixel(64, 16)) in 1..254)
            assertTrue(bitmap.getPixel(64, 8) != bitmap.getPixel(64, 119))
            if (icon === external) {
                assertEquals(Material3Tokens.OnSurface, bitmap.getPixel(64, 64))
                assertEquals(bitmap.getPixel(64, 64), bitmap.getPixel(45, 52))
            }
            bitmap.recycle()
        }
    }

    @Test
    fun themedAppIconSharesTheBuiltinBackplate() {
        val source = BitmapDrawable(null, singleColorGlyph(Color.WHITE))
        val themed = MonochromeIconTint.appIcon("test:themed-backplate", source) as BitmapDrawable
        val builtin = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        requireNotNull(SvgAppIconRenderer.drawableFor("io.github.androiddesktop.internal.settings")).apply {
            setBounds(0, 0, 128, 128)
            draw(Canvas(builtin))
        }
        assertEquals(Material3Tokens.PrimaryContainer, themed.bitmap.getPixel(64, 16))
        assertEquals(builtin.getPixel(64, 16), themed.bitmap.getPixel(64, 16))
        assertEquals(0, themed.bitmap.getPixel(1, 1))
    }

    @Test
    fun flatLegacyTileStaysOpaqueInsteadOfFadingAway() {
        val source = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        Canvas(source).drawRoundRect(
            RectF(8f, 8f, 120f, 120f),
            32f,
            32f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(238, 238, 242) },
        )

        val output = render("flat-legacy-tile", source)

        assertEquals(255, Color.alpha(output.getPixel(64, 64)))
        assertTrue(alphaCoverage(output) > 0.60f)
    }

    @Test
    fun glyphPixelsCarryAMaterialGradientInsteadOfOneFlatColor() {
        val output = render("gradient-glyph", singleColorGlyph(Color.WHITE))

        val tones = mutableSetOf<Int>()
        val pixels = IntArray(output.width * output.height)
        output.getPixels(pixels, 0, output.width, 0, 0, output.width, output.height)
        for (px in pixels) {
            if (px ushr 24 == 255) tones += px and 0xFFFFFF
        }

        assertTrue("expected a gradient, got ${tones.size} tone(s)", tones.size > 16)
        // 渐变的亮部在左上、暗部在右下。
        assertTrue(luminance(output.getPixel(32, 32)) > luminance(output.getPixel(96, 96)))
    }

    @Test
    fun glyphKeepsSourceLuminanceSoTheShapeSurvives() {
        val bright = render("luminance-bright", singleColorGlyph(Color.WHITE))
        val dark = render("luminance-dark", singleColorGlyph(Color.rgb(60, 60, 60)))

        // 同一个渐变坐标上，亮源像素必须比暗源像素亮：说明亮度参与上色，而不是所有像素同色。
        assertTrue(luminance(bright.getPixel(64, 64)) > luminance(dark.getPixel(64, 64)) + 10)
    }

    @Test
    fun oneGlyphKeepsItsInternalDarkAndMidToneLayers() {
        val source = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(245, 245, 245)
        canvas.drawRoundRect(RectF(8f, 8f, 120f, 120f), 32f, 32f, paint)
        paint.color = Color.rgb(36, 36, 42)
        canvas.drawRoundRect(RectF(34f, 48f, 60f, 80f), 6f, 6f, paint)
        paint.color = Color.rgb(132, 132, 140)
        canvas.drawRoundRect(RectF(68f, 48f, 94f, 80f), 6f, 6f, paint)

        val output = render("internal-luminance-layers", source)
        val dark = output.getPixel(47, 64)
        val mid = output.getPixel(81, 64)

        assertEquals(255, Color.alpha(dark))
        assertEquals(255, Color.alpha(mid))
        assertTrue(
            "mid-tone source layer must stay lighter than the dark layer",
            luminance(mid) > luminance(dark) + 10,
        )
    }

    /**
     * 把真机上已安装应用的图标按「原图 | 纯色渐变」两列渲染成一张对照图，写到应用外部文件目录。
     * 这是纯色模式的口径证据：同一台设备、同一批真实图标，直接看渐变是否保住了原形状。
     */
    @Test
    fun rendersInstalledIconSheet() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val packages = context.packageManager
            .queryIntentActivities(launcherIntent, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .sorted()
        assertTrue("no launchable packages found", packages.isNotEmpty())

        val columns = 4
        val cellWidth = 168
        val cellHeight = 190
        val rows = (packages.size + columns - 1) / columns
        val sheet = Bitmap.createBitmap(columns * cellWidth, rows * cellHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.rgb(18, 16, 24))
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(220, 216, 226)
            textSize = 10f
            textAlign = Paint.Align.CENTER
        }
        val divider = Paint().apply { color = Color.rgb(70, 66, 84) }

        packages.forEachIndexed { index, packageName ->
            val column = index % columns
            val row = index / columns
            val left = (column * cellWidth).toFloat()
            val top = (row * cellHeight).toFloat()
            val source = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
            if (source == null) return@forEachIndexed
            val monochrome = MonochromeIconTint.of("sheet:$packageName", source, SheetColor)

            drawIcon(canvas, source, left + 42f, top + 28f)
            drawIcon(canvas, monochrome ?: source, left + 126f, top + 28f)
            canvas.drawText(packageName, left + cellWidth / 2f, top + 148f, labelPaint)
        }
        for (column in 1 until columns) {
            val x = (column * cellWidth - 1).toFloat()
            canvas.drawLine(x, 0f, x, sheet.height.toFloat(), divider)
        }

        val target = context.getExternalFilesDir(null)?.resolve("monochrome-sheet.png")
            ?: throw AssertionError("external files dir unavailable")
        target.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        sheet.recycle()

        assertTrue("icon sheet was not written", target.length() > 0)
    }

    private fun drawIcon(canvas: Canvas, drawable: android.graphics.drawable.Drawable, centerX: Float, topY: Float) {
        val size = 84
        drawable.setBounds(
            (centerX - size / 2f).toInt(),
            topY.toInt(),
            (centerX + size / 2f).toInt(),
            topY.toInt() + size,
        )
        drawable.draw(canvas)
    }

    private fun singleColorGlyph(color: Int): Bitmap {
        val source = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        Canvas(source).drawRoundRect(
            RectF(24f, 24f, 104f, 104f),
            12f,
            12f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color },
        )
        return source
    }

    private fun luminance(px: Int): Float {
        val red = (px shr 16) and 0xFF
        val green = (px shr 8) and 0xFF
        val blue = px and 0xFF
        return 0.2126f * red + 0.7152f * green + 0.0722f * blue
    }

    private fun render(key: String, source: Bitmap): Bitmap {
        val drawable = MonochromeIconTint.of(
            key = "test:$key",
            source = BitmapDrawable(null, source),
            color = 0xFF315A9A.toInt(),
        )
        return (drawable as BitmapDrawable).bitmap
    }

    private fun alphaCoverage(bitmap: Bitmap): Float {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { it ushr 24 >= 128 }.toFloat() / pixels.size
    }
}
