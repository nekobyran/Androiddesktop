package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * 自有应用纯 SVG 图标系统（需求 07）。
 *
 * 用矢量路径（24×24 viewport 的 SVG path）绘制内置应用图标。所有自有应用共用同一个渲染出口：
 * 底板取 [Material3Tokens.PrimaryContainer]，字形取 [Material3Tokens.OnPrimaryContainer]，
 * 随系统主题/动态取色变化，保证桌面、Dock、启动台、工作台与窗口标题上同一应用颜色一致。
 *
 * 使用方式：[drawableFor] 根据内置应用包名返回对应图标；未知包名返回 null 交回占位图标。
 */
object SvgAppIconRenderer {
    /** 自有应用的内部包名统一前缀；外部 Android 应用即使后缀相似也不走 SVG 内置图标。 */
    private const val INTERNAL_PACKAGE_PREFIX = "io.github.androiddesktop.internal."

    /** 24×24 viewport 的 SVG path 数据，风格统一为一笔实心字形（仅用 M/L/C/Q/H/V/Z，无弧线）。 */
    private data class Glyph(val paths: List<String>, val rotations: Int = 1)

    /** 圆路径（四段三次贝塞尔近似圆），供 globe/note 等使用。 */
    private fun circle(cx: Float, cy: Float, r: Float): String {
        val k = r * 0.5523f
        return "M${cx - r},${cy} " +
            "C${cx - r},${cy - k} ${cx - k},${cy - r} ${cx},${cy - r} " +
            "C${cx + k},${cy - r} ${cx + r},${cy - k} ${cx + r},${cy} " +
            "C${cx + r},${cy + k} ${cx + k},${cy + r} ${cx},${cy + r} " +
            "C${cx - k},${cy + r} ${cx - r},${cy + k} ${cx - r},${cy} Z"
    }

    private val SETTINGS = Glyph(listOf(
        "M10.6,2 Q10,2 9.9,2.6 L9.5,4.55 Q8,5 6.95,6 L5,5.35 Q4.45,5.15 4.15,5.7 " +
            "L2.75,8.15 Q2.45,8.7 2.9,9.1 L4.45,10.45 Q4.15,12 4.45,13.55 L2.9,14.9 " +
            "Q2.45,15.3 2.75,15.85 L4.15,18.3 Q4.45,18.85 5,18.65 L6.95,18 Q8,19 9.5,19.45 " +
            "L9.9,21.4 Q10,22 10.6,22 H13.4 Q14,22 14.1,21.4 L14.5,19.45 Q16,19 17.05,18 " +
            "L19,18.65 Q19.55,18.85 19.85,18.3 L21.25,15.85 Q21.55,15.3 21.1,14.9 " +
            "L19.55,13.55 Q19.85,12 19.55,10.45 L21.1,9.1 Q21.55,8.7 21.25,8.15 " +
            "L19.85,5.7 Q19.55,5.15 19,5.35 L17.05,6 Q16,5 14.5,4.55 L14.1,2.6 Q14,2 13.4,2 Z " +
            circle(12f, 12f, 3.6f),
    ))
    private val ARCHIVE = Glyph(listOf(
        "M3,3 H21 Q22,3 22,4 V7 H2 V4 Q2,3 3,3 Z " +
            "M3,8 H10 V10 H12 V12 H10 V14 H12 V16 H10 V20 H14 V16 H12 V14 H14 V12 H12 V10 H14 V8 H21 V19 Q21,21 19,21 H5 Q3,21 3,19 Z",
    ))
    private val FILES = Glyph(listOf(
        "M10,4 H5 C3.9,4 3,4.9 3,6 v12 c0,1.1 0.9,2 2,2 h14 c1.1,0 2,-0.9 2,-2 V9 h-9 Z",
        "M13,12 h6 v2 h-6 Z M13,15.5 h6 v2 h-6 Z",
    ))
    private val BROWSER = Glyph(listOf(
        circle(12f, 12f, 9f),
        "M11,4 h2 v16 h-2 Z M4,11 h16 v2 h-16 Z",
    ))
    private val DOCUMENT = Glyph(listOf(
        "M14,2 H6 C4.9,2 4,2.9 4,4 v16 c0,1.1 0.9,2 2,2 h12 c1.1,0 2,-0.9 2,-2 V8 Z",
        "M8,13 h8 v1.8 h-8 Z M8,16.4 h8 v1.8 h-8 Z M14,2 v6 h6 Z",
    ))
    private val SPREADSHEET = Glyph(listOf(
        "M19,3 H5 C3.9,3 3,3.9 3,5 v14 c0,1.1 0.9,2 2,2 h14 c1.1,0 2,-0.9 2,-2 V5 c0,-1.1 -0.9,-2 -2,-2 Z M8.2,17 h-2 v-2 h2 Z M8.2,13 h-2 v-2 h2 Z M12.8,17 h-2 v-2 h2 Z M12.8,13 h-2 v-2 h2 Z M17.4,17 h-2 v-2 h2 Z M17.4,13 h-2 v-2 h2 Z",
    ))
    private val MUSIC = Glyph(listOf(
        "M12,4 h2 v9.4 H12 Z M14,4 h4 v2.4 h-4 Z " + circle(13f, 16.5f, 3.4f),
    ))
    private val VIDEO = Glyph(listOf(
        "M17,10.5 V7 c0,-0.6 -0.4,-1 -1,-1 H4 C3.4,6 3,6.4 3,7 v10 c0,0.6 0.4,1 1,1 h12 c0.6,0 1,-0.4 1,-1 v-3.5 l4,3.5 V7 Z",
    ))
    private val IMAGE = Glyph(listOf(
        "M21,19 V5 C21,3.9 20.1,3 19,3 H5 C3.9,3 3,3.9 3,5 v14 c0,1.1 0.9,2 2,2 h14 c1.1,0 2,-0.9 2,-2 Z M8.5,13.5 l2.5,3 3.5,-4.5 4.5,6 H5 Z",
    ))
    private val TEXT = Glyph(listOf(
        "M14,2 H6 C4.9,2 4,2.9 4,4 v16 c0,1.1 0.9,2 2,2 h12 c1.1,0 2,-0.9 2,-2 V8 Z",
        "M8,12 h8 v1.8 h-8 Z M8,15.4 h5 v1.8 h-5 Z",
    ))
    private val STAGE = Glyph(listOf(
        "M2,5 h5 v4 H2 Z M2,10 h5 v4 H2 Z M2,15 h5 v4 H2 Z M9,4 h13 v16 H9 Z",
        "M11,6 h9 v2 h-9 Z",
    ))
    /** 应用市场：店铺/购物袋轮廓 + 提手。 */
    private val MARKET = Glyph(listOf(
        "M5,8 h14 l-1.2,11 C17.7,20.1 16.9,21 16,21 H8 c-0.9,0 -1.7,-0.9 -1.8,-2 Z",
        "M9,8 V5.5 h2 V8 Z M13,8 V5.5 h2 V8 Z M9,5.5 h6 v2 h-6 Z",
    ))
    /** 终端：>_ 提示符。 */
    private val TERMINAL = Glyph(listOf(
        "M4,5 h16 c1.1,0 2,0.9 2,2 v10 c0,1.1 -0.9,2 -2,2 H4 c-1.1,0 -2,-0.9 -2,-2 V7 c0,-1.1 0.9,-2 2,-2 Z M5.2,9 l3,3 -3,3 1.4,1.4 4.4,-4.4 -4.4,-4.4 Z M12,15.2 h6 v2 h-6 Z",
    ))
    /** IDE：编辑器窗口与代码括号，沿用动态色容器。 */
    private val IDE = Glyph(listOf(
        "M3,4 H21 V6 H3 Z M3,7 H5 V20 H3 Z M19,7 H21 V20 H19 Z M3,20 H21 V22 H3 Z",
        "M9,9 L6,13 L9,17 L10.5,15.8 L8.4,13 L10.5,10.2 Z M15,9 L18,13 L15,17 L13.5,15.8 L15.6,13 L13.5,10.2 Z M13,8 L10.7,18 H12.5 L14.8,8 Z",
    ))
    // Hegimi 的六瓣折带共用一片轮廓，中心留出星形。
    private val AGENT = Glyph(listOf(
        "M11.5,1.2 Q12,0.85 12.55,1.25 L15.15,3.3 Q16,4 16,5.1 L15.8,7.9 " +
            "L12.15,2.2 L15.05,8 Q15.65,9.1 14.2,11.15 Q12.55,11.4 12,9.65 " +
            "C11.4,8.1 10.1,7.1 9,6.65 L9,4.85 Q9,3.6 9.85,2.85 Z",
    ), rotations = 6)
    /** 无线调试：同心弧 + 圆点。 */
    private val WIRELESS = Glyph(listOf(
        "M4,16 h3 v5 h-3 Z M9,12 h3 v9 h-3 Z M14,8 h3 v13 h-3 Z M19,4 h3 v17 h-3 Z",
    ))
    /** Capture, Windows and computer application SVG path glyphs. */
    private val CAPTURE = Glyph(listOf("M4,6 H8 L9,4 H15 L16,6 H20 C21,6 22,7 22,8 V19 C22,20 21,21 20,21 H4 C3,21 2,20 2,19 V8 C2,7 3,6 4,6 Z", circle(12f, 13f, 4f)))
    private val WINDOWS = Glyph(listOf("M3,5 L10,4 V11 H3 Z M12,3.8 L21,2.5 V11 H12 Z M3,13 H10 V20 L3,19 Z M12,13 H21 V21.5 L12,20.2 Z"))
    private val COMPUTER = Glyph(listOf("M3,4 H21 V16 H3 Z M9,18 H15 V20 H18 V22 H6 V20 H9 Z"))

    /** Web 应用：地球 + 播放三角。 */
    private val WEBAPP = Glyph(listOf(
        circle(12f, 12f, 9f),
        "M11,4 h2 v16 h-2 Z M4,11 h16 v2 h-16 Z",
        "M10.5,9 l5,3 -5,3 Z",
    ))
    /** 无主弹窗窗口：圆角框 + 标题条，保持与其它内置应用同一套容器/字形规则。 */
    private val DIALOG = Glyph(listOf(
        "M4,4 h16 c1.1,0 2,0.9 2,2 v11 c0,1.1 -0.9,2 -2,2 H4 c-1.1,0 -2,-0.9 -2,-2 V6 c0,-1.1 0.9,-2 2,-2 Z M5,7 h14 v2 h-14 Z M5,11 h9 v2 h-9 Z M5,14.5 h6 v2 h-6 Z",
    ))
    /** 桌面回收站：垃圾桶字形，与内置应用共用同一 SVG 容器与缩放规则。 */
    private val TRASH = Glyph(listOf(
        "M9.5,3 H14.5 L15.5,5 H8.5 Z",
        "M4,6 H20 V8 H4 Z",
        "M6,9 H18 L16.8,20.2 C16.74,20.7 16.32,21 15.82,21 H8.18 C7.68,21 7.26,20.7 7.2,20.2 Z",
    ))

    /** 24×24 圆角方块（仅用 M/H/V/C/Z，供 [LAUNCHPAD] 拼 3×3 网格）。 */
    private fun roundedSquare(x: Float, y: Float, size: Float, radius: Float): String {
        val right = x + size
        val bottom = y + size
        val k = radius * 0.5523f
        return "M${x + radius},${y} H${right - radius} " +
            "C${right - radius + k},${y} ${right},${y + radius - k} ${right},${y + radius} " +
            "V${bottom - radius} " +
            "C${right},${bottom - radius + k} ${right - radius + k},${bottom} ${right - radius},${bottom} " +
            "H${x + radius} " +
            "C${x + radius - k},${bottom} ${x},${bottom - radius + k} ${x},${bottom - radius} " +
            "V${y + radius} " +
            "C${x},${y + radius - k} ${x + radius - k},${y} ${x + radius},${y} Z"
    }

    /** 启动台：3×3 圆角方块网格（Material Icons `apps` 语义，重绘为 SVG 圆角网格）。 */
    private val LAUNCHPAD = Glyph(
        listOf(3.1f, 9.5f, 15.9f).flatMap { x ->
            listOf(3.1f, 9.5f, 15.9f).map { y -> roundedSquare(x, y, 5.0f, 1.4f) }
        },
    )

    /** 内置应用包名 → 字形；非内部包名返回 null，交回系统/自定义图标。 */
    private fun glyphFor(packageName: String): Glyph? = when {
        !packageName.startsWith(INTERNAL_PACKAGE_PREFIX) -> null
        packageName.endsWith(".capture") -> CAPTURE
        packageName.endsWith(".asw") || packageName.endsWith(".aswwindow") -> WINDOWS
        packageName.endsWith(".remotehost") || packageName.endsWith(".remotewindow") -> COMPUTER
        packageName == ARCHIVE_PACKAGE -> ARCHIVE
        packageName.endsWith(".settings") -> SETTINGS
        packageName.endsWith(".files") -> FILES
        packageName.endsWith(".browser") -> BROWSER
        packageName.endsWith(".office") -> DOCUMENT
        packageName.endsWith(".spreadsheet") -> SPREADSHEET
        packageName.endsWith(".media.audio") -> MUSIC
        packageName.endsWith(".media.video") -> VIDEO
        packageName.endsWith(".media.image") -> IMAGE
        packageName.endsWith(".media.text") -> TEXT
        packageName == STAGE_PACKAGE -> STAGE
        packageName.endsWith(".market") -> MARKET
        packageName.endsWith(".terminal") -> TERMINAL
        packageName == "io.github.androiddesktop.internal.ide" -> IDE
        packageName.endsWith(".nekoagent") -> AGENT
        packageName.endsWith(".wireless") -> WIRELESS
        packageName.contains(".webapp") -> WEBAPP
        packageName.startsWith("io.github.androiddesktop.internal.dialog") -> DIALOG
        else -> null
    }

    /** 启动台入口图标：与内置应用共用同一套动态底板/字形配色。 */
    fun launcherDrawable(): Drawable = SvgIconDrawable(LAUNCHPAD)

    /** 桌面回收站图标：与内置应用完全相同的 SVG 底板内缩、配色与字形缩放。 */
    fun recycleBinDrawable(): Drawable = SvgIconDrawable(TRASH)

    /** 是否为可绘制 SVG 图标的内置应用。 */
    fun supports(packageName: String): Boolean = glyphFor(packageName) != null

    /** Share the same 24-unit glyph with app-owned WebViews. The host supplies the tint. */
    internal fun maskSvg(packageName: String): String {
        val glyph = requireNotNull(glyphFor(packageName))
        val paths = glyph.paths.joinToString(" ")
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill-rule="evenodd" d="$paths"/></svg>"""
    }

    /** 返回内置应用图标；非内置应用返回 null。 */
    fun drawableFor(packageName: String): Drawable? {
        val glyph = glyphFor(packageName) ?: return null
        return SvgIconDrawable(glyph)
    }

    /** 自有 SVG 主题图标：已自带动态配色，MonochromeIconTint 不应再次压色。 */
    internal fun isThemedIcon(drawable: Drawable?): Boolean = drawable is SvgIconDrawable

    internal const val GlyphInsetFraction = 0.22f

    internal fun drawBackplate(canvas: Canvas, bounds: Rect, color: Int, paint: Paint): RectF {
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        val plate = RectF(
            bounds.left + width * 0.06f, bounds.top + height * 0.06f,
            bounds.right - width * 0.06f, bounds.bottom - height * 0.06f,
        )
        val radius = min(plate.width(), plate.height()) * DesktopAppearance.shape.radius
        paint.color = color
        canvas.drawRoundRect(plate, radius, radius, paint)
        return plate
    }

    private class SvgIconDrawable(private val glyph: Glyph) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        private val paths = glyph.paths.map { data ->
            val path = Path().apply { parseSvgPath(data) }
            if (glyph.rotations == 1) path else Path().apply {
                val rotation = android.graphics.Matrix()
                repeat(glyph.rotations) { index ->
                    rotation.setRotate(360f * index / glyph.rotations, 12f, 12f)
                    addPath(path, rotation)
                }
            }
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            val size = min(w, h).coerceAtLeast(1f)
            val rect = drawBackplate(canvas, b, Material3Tokens.PrimaryContainer, fill)

            glyphPaint.color = Material3Tokens.OnPrimaryContainer
            val inset = size * GlyphInsetFraction
            val glyphSide = size - inset * 2
            val scale = glyphSide / 24f
            val left = rect.centerX() - glyphSide / 2f
            val top = rect.centerY() - glyphSide / 2f
            canvas.save()
            canvas.translate(left, top)
            canvas.scale(scale, scale)
            paths.forEach { canvas.drawPath(it, glyphPaint) }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            fill.alpha = alpha
            glyphPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fill.colorFilter = colorFilter
            glyphPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        /**
         * 每个 View 必须拿到独立实例：Drawable 的 bounds 是实例状态，多个 ImageView 共享同一个
         * 实例会互相覆盖尺寸/回调（桌面、Dock、顶栏同时显示同一内置应用时图标会被裁切或错位）。
         */
        override fun getConstantState(): Drawable.ConstantState = State(glyph)

        private class State(private val glyph: Glyph) : Drawable.ConstantState() {
            override fun newDrawable(): Drawable = SvgIconDrawable(glyph)
            override fun getChangingConfigurations(): Int = 0
        }
    }

    /**
     * 极简 SVG path 解析器：仅支持图标数据用到的子集（M/L/H/V/C/Q/Z 及其相对形式）。
     * 若遇到未支持指令则降级为空路径，绘制时不崩溃。
     */
    private fun Path.parseSvgPath(data: String) {
        var i = 0
        val n = data.length
        var curX = 0f
        var curY = 0f
        var startX = 0f
        var startY = 0f
        var command = 'M'
        fun readNumber(): Float {
            while (i < n && (data[i] == ' ' || data[i] == ',' || data[i] == '\n' || data[i] == '\r' || data[i] == '\t')) i++
            val start = i
            if (i < n && (data[i] == '-' || data[i] == '+')) i++
            while (i < n && (data[i].isDigit() || data[i] == '.')) i++
            if (i < n && (data[i] == 'e' || data[i] == 'E')) {
                i++
                if (i < n && (data[i] == '-' || data[i] == '+')) i++
                while (i < n && data[i].isDigit()) i++
            }
            return data.substring(start, i).toFloatOrNull() ?: 0f
        }
        while (i < n) {
            val c = data[i]
            if (c.isLetter()) {
                command = c
                i++
            } else if (c == ' ' || c == ',' || c == '\n' || c == '\r' || c == '\t') {
                i++
                continue
            }
            val rel = command.isLowerCase()
            when (command.uppercaseChar()) {
                'M' -> {
                    var x = readNumber(); var y = readNumber()
                    if (rel) { x += curX; y += curY }
                    moveTo(x, y); curX = x; curY = y; startX = x; startY = y
                    command = if (rel) 'l' else 'L'
                }
                'L' -> {
                    var x = readNumber(); var y = readNumber()
                    if (rel) { x += curX; y += curY }
                    lineTo(x, y); curX = x; curY = y
                }
                'H' -> {
                    var x = readNumber(); if (rel) x += curX
                    lineTo(x, curY); curX = x
                }
                'V' -> {
                    var y = readNumber(); if (rel) y += curY
                    lineTo(curX, y); curY = y
                }
                'C' -> {
                    var x1 = readNumber(); var y1 = readNumber(); var x2 = readNumber(); var y2 = readNumber()
                    var x = readNumber(); var y = readNumber()
                    if (rel) { x1 += curX; y1 += curY; x2 += curX; y2 += curY; x += curX; y += curY }
                    cubicTo(x1, y1, x2, y2, x, y); curX = x; curY = y
                }
                'Q' -> {
                    var x1 = readNumber(); var y1 = readNumber()
                    var x = readNumber(); var y = readNumber()
                    if (rel) { x1 += curX; y1 += curY; x += curX; y += curY }
                    quadTo(x1, y1, x, y); curX = x; curY = y
                }
                'A' -> {
                    // 现有图标只用 M/L/C/Q/H/V/Z；万一遇到弧线，按直线连到终点即可（不崩溃）。
                    readNumber(); readNumber(); readNumber(); readNumber(); readNumber()
                    var x = readNumber(); var y = readNumber()
                    if (rel) { x += curX; y += curY }
                    lineTo(x, y); curX = x; curY = y
                }
                'Z' -> { close(); curX = startX; curY = startY }
                else -> { i++ }
            }
        }
    }
}
