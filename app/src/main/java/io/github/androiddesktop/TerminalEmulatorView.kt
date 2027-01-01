package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max

/**
 * 需求 18：真正的命令行界面（字符网格终端）。
 *
 * 与「TextView 追加文本」的区别：
 *  - 维护 rows × cols 的字符网格，按坐标绘制，光标可任意定位（TUI 程序的基础）；
 *  - 解析 ANSI/VT100 子集：CSI 光标移动、清屏/清行、SGR 前景/背景/反显/加粗/下划线、
 *    CR/LF/BS/TAB、私有模式 ?1049（备用屏，vim/top 这类全屏程序靠它切换）、?25 光标显隐；
 *  - 保留 [SCROLLBACK_MAX_LINES] 行滚动回看；
 *  - 输出按字节块喂入，UTF-8 跨块续传不会乱码。
 *
 * 输入：pty 模式下本视图取得焦点，硬件按键 / 软键盘输入被翻译成终端字节流
 * （方向键 CSI、Ctrl+A..Z、Esc、退格 0x7f、UTF-8 文本）经 [onInput] 直接写进 pty，
 * 尺寸变化经 [onResized] 同步给内核（TIOCSWINSZ），TUI 才能正确排版与重绘。
 */
class TerminalEmulatorView(context: Context) : View(context) {

    companion object {
        private const val DEFAULT_COLS = 80
        private const val DEFAULT_ROWS = 24
        private const val SCROLLBACK_MAX_LINES = 2000

        private const val FLAG_BOLD = 1
        private const val FLAG_UNDERLINE = 2
        private const val FLAG_REVERSE = 4

        private const val DEFAULT_FG = 0xFFE6F0E6.toInt()
        private const val DEFAULT_BG = 0x00000000

        /** 全角字符的续格标记：绘制时跳过，避免重复画半个字。 */
        private const val CONTINUATION = '\u0000'

        /** xterm 前 16 色，够覆盖绝大多数 CLI/TUI 配色。 */
        private val PALETTE = intArrayOf(
            0xFF1B1B1B.toInt(), 0xFFD75F5F.toInt(), 0xFF5FD75F.toInt(), 0xFFD7D75F.toInt(),
            0xFF5F87D7.toInt(), 0xFFD75FD7.toInt(), 0xFF5FD7D7.toInt(), 0xFFE4E4E4.toInt(),
            0xFF7B7B7B.toInt(), 0xFFFF8787.toInt(), 0xFF87FF87.toInt(), 0xFFFFFF87.toInt(),
            0xFF87AFFF.toInt(), 0xFFFF87FF.toInt(), 0xFF87FFFF.toInt(), 0xFFFFFFFF.toInt(),
        )
    }

    private class Cell {
        var ch: Char = ' '
        var fg: Int = DEFAULT_FG
        var bg: Int = DEFAULT_BG
        var flags: Int = 0

        fun copyFrom(other: Cell) {
            ch = other.ch
            fg = other.fg
            bg = other.bg
            flags = other.flags
        }

        fun reset() {
            ch = ' '
            fg = DEFAULT_FG
            bg = DEFAULT_BG
            flags = 0
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = sp(13f)
    }
    private val cursorPaint = Paint().apply { color = 0xCC7FE38C.toInt() }

    private var cols = DEFAULT_COLS
    private var rows = DEFAULT_ROWS
    private var grid: Array<Array<Cell>> = emptyGrid(cols, rows)
    private var savedMainGrid: Array<Array<Cell>>? = null
    private val scrollback = ArrayDeque<Array<Cell>>()

    private var cursorRow = 0
    private var cursorCol = 0
    private var mainCursorRow = 0
    private var mainCursorCol = 0
    private var cursorVisible = true
    private var useAltScreen = false

    private var curFg = DEFAULT_FG
    private var curBg = DEFAULT_BG
    private var curFlags = 0

    private var cellWidth = 0f
    private var cellHeight = 0f
    private var ascent = 0f

    private val pending = ByteArrayOutputStream()
    private var parserState = State.GROUND
    private val csiBuffer = StringBuilder()
    private var savedCursorRow = 0
    private var savedCursorCol = 0

    /** 由宿主设置的终端底色（透明模式会传入半透明色）。 */
    private val defaultBackground = 0xFF0E120E.toInt()
    private var backgroundColor = defaultBackground

    private enum class State { GROUND, ESC, CSI, OSC, STRING, STRING_ESC, CHARSET }

    /** `ESC ( 0` 选中的 DEC 线框字符集：vi / top 的边框靠它画。 */
    private var graphicsCharset = false

    private fun graphicsChar(ch: Char): Char = when (ch) {
        '`' -> '◆'
        'a' -> '▒'
        'f' -> '°'
        'g' -> '±'
        'j' -> '┘'
        'k' -> '┐'
        'l' -> '┌'
        'm' -> '└'
        'n' -> '┼'
        'q' -> '─'
        't' -> '├'
        'u' -> '┤'
        'v' -> '┴'
        'w' -> '┬'
        'x' -> '│'
        'y' -> '≤'
        'z' -> '≥'
        '{' -> 'π'
        '|' -> '≠'
        '}' -> '£'
        '~' -> '·'
        else -> ch
    }

    private fun emptyGrid(c: Int, r: Int): Array<Array<Cell>> =
        Array(r) { Array(c) { Cell() } }

    private fun resizedGrid(source: Array<Array<Cell>>, newCols: Int, newRows: Int): Array<Array<Cell>> {
        if (source.size == newRows && source[0].size == newCols) return source
        val next = emptyGrid(newCols, newRows)
        for (r in 0 until minOf(source.size, newRows)) {
            for (c in 0 until minOf(source[r].size, newCols)) {
                next[r][c].copyFrom(source[r][c])
            }
        }
        return next
    }

    private fun sp(value: Float): Float = value * resources.displayMetrics.scaledDensity

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        paint.color = DEFAULT_FG
    }

    // ------------------------------------------------------------ 宿主接口

    /** pty 输入回调：把按键字节写进终端。非 pty（管道）模式保持 null。 */
    var onInput: ((ByteArray) -> Unit)? = null

    /** 字符网格行列数变化，宿主据此同步 pty 窗口大小。 */
    var onResized: ((cols: Int, rows: Int) -> Unit)? = null

    fun setTextSize(spValue: Float) {
        paint.textSize = sp(spValue)
        recomputeMetrics()
        invalidate()
    }

    fun setTerminalBackground(color: Int) {
        backgroundColor = color
        invalidate()
    }

    /** 按视图当前尺寸计算行列数；由 onSizeChanged 与 setTextSize 调用。 */
    fun resizeToView() {
        recomputeMetrics()
        if (width <= 0 || height <= 0) return
        val newCols = max(20, (width / cellWidth).toInt())
        val newRows = max(4, (height / cellHeight).toInt())
        resize(newCols, newRows)
    }

    private fun recomputeMetrics() {
        cellWidth = paint.measureText("M").coerceAtLeast(1f)
        val fm = paint.fontMetrics
        ascent = fm.ascent
        cellHeight = (fm.descent - fm.ascent).coerceAtLeast(1f)
    }

    /** 改变行列数，尽量保留左上角的已有内容。 */
    fun resize(newCols: Int, newRows: Int) {
        synchronized(this) {
            if (newCols == cols && newRows == rows) return
            grid = resizedGrid(grid, newCols, newRows)
            cols = newCols
            rows = newRows
            cursorRow = cursorRow.coerceIn(0, rows - 1)
            cursorCol = cursorCol.coerceIn(0, cols - 1)
        }
        onResized?.invoke(newCols, newRows)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resizeToView()
    }

    // ------------------------------------------------------------ 键盘输入

    override fun onCheckIsTextEditor(): Boolean = true

    /**
     * 软键盘输入：`TYPE_NULL` 让键盘把文本交给 [commitText]、把回车 / 退格 / 方向键
     * 交给 [sendKeyEvent]，于是中文、Emoji 都能按 UTF-8 直接落进 pty。
     */
    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (text.isNullOrEmpty()) return true
                onInput?.invoke(text.toString().toByteArray(StandardCharsets.UTF_8))
                return true
            }

            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                if (event == null) return false
                if (event.action == KeyEvent.ACTION_UP) return true
                return this@TerminalEmulatorView.dispatchKeyEvent(event)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceIn(0, 64)) { onInput?.invoke(byteArrayOf(0x7F)) }
                return true
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (onInput == null) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (emitKey(event)) return true
        } else if (event.action == KeyEvent.ACTION_UP && encodeKey(event) != null) {
            // 按下时字节已发出，抬起不再重复。
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun emitKey(event: KeyEvent): Boolean {
        val sink = onInput ?: return false
        val bytes = encodeKey(event) ?: return false
        sink(bytes)
        return true
    }

    /** 按键 → 终端字节流（xterm 约定）。未知按键返回 null，交给系统处理。 */
    private fun encodeKey(event: KeyEvent): ByteArray? {
        val keyCode = event.keyCode
        if (event.isCtrlPressed) {
            when {
                keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
                    return byteArrayOf((keyCode - KeyEvent.KEYCODE_A + 1).toByte())
                keyCode == KeyEvent.KEYCODE_SPACE -> return byteArrayOf(0)
                keyCode == KeyEvent.KEYCODE_LEFT_BRACKET -> return byteArrayOf(0x1B)
                keyCode == KeyEvent.KEYCODE_BACKSLASH -> return byteArrayOf(0x1C)
            }
        }
        val special = when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007F"
            KeyEvent.KEYCODE_FORWARD_DEL -> "\u001B[3~"
            KeyEvent.KEYCODE_ESCAPE -> "\u001B"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_DPAD_UP -> "\u001B[A"
            KeyEvent.KEYCODE_DPAD_DOWN -> "\u001B[B"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001B[C"
            KeyEvent.KEYCODE_DPAD_LEFT -> "\u001B[D"
            KeyEvent.KEYCODE_MOVE_HOME -> "\u001B[H"
            KeyEvent.KEYCODE_MOVE_END -> "\u001B[F"
            KeyEvent.KEYCODE_PAGE_UP -> "\u001B[5~"
            KeyEvent.KEYCODE_PAGE_DOWN -> "\u001B[6~"
            KeyEvent.KEYCODE_INSERT -> "\u001B[2~"
            else -> null
        }
        if (special != null) return special.toByteArray(StandardCharsets.US_ASCII)
        val codePoint = event.unicodeChar
        if (codePoint < 0x20) return null
        val text = String(Character.toChars(codePoint)).toByteArray(StandardCharsets.UTF_8)
        // Alt+字符 按 xterm 约定发 ESC 前缀。
        return if (event.isAltPressed) byteArrayOf(0x1B) + text else text
    }

    // ------------------------------------------------------------ 输出入口

    /** 喂入一段字节（可跨 UTF-8 边界）。 */
    @Synchronized
    fun feed(bytes: ByteArray) {
        pending.write(bytes)
        val buffered = pending.toByteArray()
        // 找到最后一个完整的 UTF-8 序列边界，剩下的留到下一块。
        val completeUpTo = completeUtf8Prefix(buffered)
        if (completeUpTo <= 0) return
        val text = String(buffered, 0, completeUpTo, StandardCharsets.UTF_8)
        pending.reset()
        if (completeUpTo < buffered.size) pending.write(buffered, completeUpTo, buffered.size - completeUpTo)
        consume(text)
        post { invalidate() }
    }

    @Synchronized
    fun feed(text: String) {
        consume(text)
        post { invalidate() }
    }

    private fun completeUtf8Prefix(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        var i = bytes.size - 1
        var back = 0
        while (i >= 0 && back < 4) {
            val b = bytes[i].toInt() and 0xFF
            if (b and 0xC0 == 0x80) { // 续字节
                i--
                back++
                continue
            }
            val need = when {
                b and 0x80 == 0 -> 1
                b and 0xE0 == 0xC0 -> 2
                b and 0xF0 == 0xE0 -> 3
                b and 0xF8 == 0xF0 -> 4
                else -> 1
            }
            return if (back + 1 >= need) bytes.size else i
        }
        return bytes.size
    }

    private fun consume(text: String) {
        for (ch in text) {
            when (parserState) {
                State.GROUND -> handleGround(ch)
                State.ESC -> handleEsc(ch)
                State.CSI -> handleCsi(ch)
                State.OSC -> handleOsc(ch)
                State.STRING -> handleString(ch)
                State.STRING_ESC -> handleStringEsc(ch)
                State.CHARSET -> {
                    graphicsCharset = ch == '0'
                    parserState = State.GROUND
                }
            }
        }
    }

    // ------------------------------------------------------------ 解析

    private fun handleGround(ch: Char) {
        when (ch) {
            '\u001b' -> parserState = State.ESC
            '\r' -> cursorCol = 0
            // 输出端通常只发 LF（没有 ONLCR），这里按 CRLF 处理，否则下一行会从上次的列继续。
            '\n' -> {
                cursorCol = 0
                lineFeed()
            }
            '\b' -> if (cursorCol > 0) cursorCol--
            '\t' -> cursorCol = ((cursorCol / 8) + 1) * 8
            '\u0007' -> Unit // bell
            '\u000B', '\u000C' -> lineFeed()
            else -> {
                if (ch.code < 0x20) return
                putChar(ch)
            }
        }
    }

    private fun handleEsc(ch: Char) {
        when (ch) {
            '[' -> {
                csiBuffer.setLength(0)
                parserState = State.CSI
            }
            ']' -> parserState = State.OSC
            // DCS/APC（以及 SOS/PM）内容不支持，整段丢弃到 ST。
            'P', '_', 'X', '^' -> parserState = State.STRING
            '7' -> { savedCursorRow = cursorRow; savedCursorCol = cursorCol; parserState = State.GROUND }
            '8' -> {
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                parserState = State.GROUND
            }
            'D' -> lineFeed()
            'M' -> reverseLineFeed()
            'c' -> fullReset()
            '(', ')' -> parserState = State.CHARSET
            else -> parserState = State.GROUND
        }
        if (parserState == State.ESC) parserState = State.GROUND
    }

    private fun handleOsc(ch: Char) {
        // 标题/超链接等 OSC 序列直接丢弃，直到 BEL 或 ESC \
        if (ch == '\u0007' || ch == '\u0018' || ch == '\u001a') parserState = State.GROUND
        else if (ch == '\u001b') parserState = State.ESC
    }

    private fun handleString(ch: Char) {
        // DCS/APC 负载（如 Kitty 图形查询）整体丢弃，直到 ST（ESC \）。
        when (ch) {
            '\u001b' -> parserState = State.STRING_ESC
            '\u0018', '\u001a' -> parserState = State.GROUND // CAN/SUB 中断
        }
    }

    private fun handleStringEsc(ch: Char) {
        // 只有 ESC \ 是 ST；其他 ESC 后字符仍属于被丢弃的负载。
        parserState = if (ch == '\\' || ch == '\u0018' || ch == '\u001a') State.GROUND else State.STRING
    }

    private fun handleCsi(ch: Char) {
        if (ch in '0'..'9' || ch == ';' || ch == '?' || ch == '>' || ch == '<' || ch == ' ' || ch == '!' || ch == '"' || ch == '$' || ch == '\'') {
            csiBuffer.append(ch)
            return
        }
        val body = csiBuffer.toString()
        csiBuffer.setLength(0)
        parserState = State.GROUND
        // `CSI > ...` 是键盘/设备能力设置，不要当成 SGR 参数解析。
        if (body.startsWith(">")) return
        val private = body.startsWith("?")
        val paramsText = body.removePrefix("?").removePrefix(">")
        val params = if (paramsText.isEmpty()) emptyList() else paramsText.split(';')
        fun p(index: Int, fallback: Int): Int = params.getOrNull(index)?.toIntOrNull() ?: fallback
        when (ch) {
            'H', 'f' -> {
                cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
                cursorCol = (p(1, 1) - 1).coerceIn(0, cols - 1)
            }
            'A' -> cursorRow = (cursorRow - p(0, 1)).coerceIn(0, rows - 1)
            'B' -> cursorRow = (cursorRow + p(0, 1)).coerceIn(0, rows - 1)
            'C' -> cursorCol = (cursorCol + p(0, 1)).coerceIn(0, cols - 1)
            'D' -> cursorCol = (cursorCol - p(0, 1)).coerceIn(0, cols - 1)
            'G' -> cursorCol = (p(0, 1) - 1).coerceIn(0, cols - 1)
            'd' -> cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
            'J' -> eraseDisplay(p(0, 0))
            'K' -> eraseLine(p(0, 0))
            'm' -> applySgr(params)
            'h' -> if (private) setPrivateMode(params, true)
            'l' -> if (private) setPrivateMode(params, false)
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            '@' -> insertChars(p(0, 1))
            'S' -> scrollUpRegion(p(0, 1))
            'T' -> scrollDownRegion(p(0, 1))
            'X' -> eraseChars(p(0, 1))
            'r' -> Unit // 滚动区域：整屏渲染下按整屏处理
            'n', 'c', 't' -> Unit // 设备查询 / 窗口操作：忽略
            else -> Unit
        }
    }

    private fun setPrivateMode(params: List<String>, enable: Boolean) {
        for (raw in params) {
            when (raw.toIntOrNull()) {
                1049, 47, 1047 -> switchAltScreen(enable)
                25 -> cursorVisible = enable
            }
        }
    }

    private fun switchAltScreen(enable: Boolean) {
        if (enable == useAltScreen) return
        if (enable) {
            savedMainGrid = grid
            mainCursorRow = cursorRow
            mainCursorCol = cursorCol
            grid = emptyGrid(cols, rows)
            cursorRow = 0
            cursorCol = 0
            useAltScreen = true
        } else {
            savedMainGrid?.let { grid = resizedGrid(it, cols, rows) }
            savedMainGrid = null
            useAltScreen = false
            cursorRow = mainCursorRow.coerceIn(0, rows - 1)
            cursorCol = mainCursorCol.coerceIn(0, cols - 1)
        }
    }

    private fun applySgr(params: List<String>) {
        if (params.isEmpty()) {
            curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFlags = 0
            return
        }
        var i = 0
        while (i < params.size) {
            when (val code = params[i].toIntOrNull() ?: 0) {
                0 -> { curFg = DEFAULT_FG; curBg = DEFAULT_BG; curFlags = 0 }
                1 -> curFlags = curFlags or FLAG_BOLD
                4 -> curFlags = curFlags or FLAG_UNDERLINE
                7 -> curFlags = curFlags or FLAG_REVERSE
                22 -> curFlags = curFlags and FLAG_BOLD.inv()
                24 -> curFlags = curFlags and FLAG_UNDERLINE.inv()
                27 -> curFlags = curFlags and FLAG_REVERSE.inv()
                39 -> curFg = DEFAULT_FG
                49 -> curBg = DEFAULT_BG
                in 30..37 -> curFg = PALETTE[code - 30]
                in 90..97 -> curFg = PALETTE[code - 90 + 8]
                in 40..47 -> curBg = PALETTE[code - 40]
                in 100..107 -> curBg = PALETTE[code - 100 + 8]
                38, 48 -> {
                    val target = code
                    val mode = params.getOrNull(i + 1)?.toIntOrNull() ?: 5
                    if (mode == 5) {
                        val index = params.getOrNull(i + 2)?.toIntOrNull() ?: 7
                        val color = color256(index)
                        if (target == 38) curFg = color else curBg = color
                        i += 2
                    } else if (mode == 2) {
                        val r = params.getOrNull(i + 2)?.toIntOrNull() ?: 255
                        val g = params.getOrNull(i + 3)?.toIntOrNull() ?: 255
                        val b = params.getOrNull(i + 4)?.toIntOrNull() ?: 255
                        val color = Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
                        if (target == 38) curFg = color else curBg = color
                        i += 4
                    }
                }
            }
            i++
        }
    }

    // ------------------------------------------------------------ 网格操作

    /** xterm-256 调色板：0-15 基本色，16-231 6×6×6 立方，232-255 灰阶。 */
    private fun color256(index: Int): Int {
        if (index in 0..15) return PALETTE[index]
        if (index in 16..231) {
            val value = index - 16
            fun level(component: Int) = if (component == 0) 0 else 55 + component * 40
            return Color.rgb(
                level(value / 36),
                level((value % 36) / 6),
                level(value % 6),
            )
        }
        if (index in 232..255) {
            val gray = 8 + (index - 232) * 10
            return Color.rgb(gray, gray, gray)
        }
        return DEFAULT_FG
    }

    private fun putChar(ch: Char) {
        val glyph = if (graphicsCharset) graphicsChar(ch) else ch
        var col = cursorCol
        if (col >= cols) {
            cursorCol = 0
            lineFeed()
            col = 0
        }
        val cell = grid[cursorRow][col]
        cell.ch = glyph
        cell.fg = curFg
        cell.bg = curBg
        cell.flags = curFlags
        // 全角字符占两格：第二格标记为续格（\u0000），绘制时跳过，
        // 否则中文会按一个等宽半角格子排版，和后面的文本错位重叠。
        val wide = isWide(glyph)
        if (wide && col + 1 < cols) {
            val next = grid[cursorRow][col + 1]
            next.ch = CONTINUATION
            next.fg = curFg
            next.bg = curBg
            next.flags = curFlags
        }
        cursorCol += if (wide) 2 else 1
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed()
        }
    }

    /** 东亚宽字符（CJK、假名、谚文、全角符号）：终端里占两格。 */
    private fun isWide(ch: Char): Boolean {
        val code = ch.code
        return code in 0x1100..0x115F ||
            code in 0x2E80..0xA4CF ||
            code in 0xAC00..0xD7A3 ||
            code in 0xF900..0xFAFF ||
            code in 0xFE30..0xFE6F ||
            code in 0xFF00..0xFF60 ||
            code in 0xFFE0..0xFFE6
    }

    private fun lineFeed() {
        if (cursorRow == rows - 1) {
            if (!useAltScreen) pushScrollback(grid[0])
            scrollUpRegion(1)
        } else {
            cursorRow++
        }
    }

    private fun reverseLineFeed() {
        if (cursorRow == 0) scrollDownRegion(1) else cursorRow--
    }

    private fun pushScrollback(row: Array<Cell>) {
        scrollback.addLast(Array(row.size) { index -> Cell().also { it.copyFrom(row[index]) } })
        while (scrollback.size > SCROLLBACK_MAX_LINES) scrollback.removeFirst()
    }

    private fun scrollUpRegion(count: Int) {
        repeat(count.coerceIn(1, rows)) {
            val first = grid[0]
            for (r in 0 until rows - 1) grid[r] = grid[r + 1]
            for (cell in first) cell.reset()
            grid[rows - 1] = first
        }
    }

    private fun scrollDownRegion(count: Int) {
        repeat(count.coerceIn(1, rows)) {
            val last = grid[rows - 1]
            for (r in rows - 1 downTo 1) grid[r] = grid[r - 1]
            for (cell in last) cell.reset()
            grid[0] = last
        }
    }

    private fun insertLines(count: Int) {
        repeat(count.coerceIn(1, rows - cursorRow)) {
            val row = grid[rows - 1]
            for (r in rows - 1 downTo cursorRow + 1) grid[r] = grid[r - 1]
            for (cell in row) cell.reset()
            grid[cursorRow] = row
        }
    }

    private fun deleteLines(count: Int) {
        repeat(count.coerceIn(1, rows - cursorRow)) {
            val row = grid[cursorRow]
            for (r in cursorRow until rows - 1) grid[r] = grid[r + 1]
            for (cell in row) cell.reset()
            grid[rows - 1] = row
        }
    }

    private fun insertChars(count: Int) {
        val row = grid[cursorRow]
        repeat(count.coerceIn(1, cols - cursorCol)) {
            for (c in cols - 1 downTo cursorCol + 1) row[c].copyFrom(row[c - 1])
            row[cursorCol].reset()
        }
    }

    private fun deleteChars(count: Int) {
        val row = grid[cursorRow]
        repeat(count.coerceIn(1, cols - cursorCol)) {
            for (c in cursorCol until cols - 1) row[c].copyFrom(row[c + 1])
            row[cols - 1].reset()
        }
    }

    private fun eraseChars(count: Int) {
        val row = grid[cursorRow]
        for (c in cursorCol until minOf(cols, cursorCol + count)) row[c].reset()
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseLine(0)
                for (r in cursorRow + 1 until rows) for (cell in grid[r]) cell.reset()
            }
            1 -> {
                eraseLine(1)
                for (r in 0 until cursorRow) for (cell in grid[r]) cell.reset()
            }
            2, 3 -> {
                for (row in grid) for (cell in row) cell.reset()
                if (mode == 3) scrollback.clear()
            }
        }
    }

    private fun eraseLine(mode: Int) {
        val row = grid[cursorRow]
        when (mode) {
            0 -> for (c in cursorCol until cols) row[c].reset()
            1 -> for (c in 0..cursorCol.coerceAtMost(cols - 1)) row[c].reset()
            2 -> for (cell in row) cell.reset()
        }
    }

    private fun fullReset() {
        for (row in grid) for (cell in row) cell.reset()
        cursorRow = 0
        cursorCol = 0
        curFg = DEFAULT_FG
        curBg = DEFAULT_BG
        curFlags = 0
        useAltScreen = false
        savedMainGrid = null
        scrollback.clear()
    }

    /** 供宿主在不重建视图时清屏（“清屏”按钮）。 */
    @Synchronized
    fun clearScreen() {
        fullReset()
        post { invalidate() }
    }

    // ------------------------------------------------------------ 绘制

    @Synchronized
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(backgroundColor)
        if (cellWidth <= 0f || cellHeight <= 0f) recomputeMetrics()
        val visibleRows = minOf(rows, (height / cellHeight).toInt().coerceAtLeast(1))
        val visibleCols = minOf(cols, (width / cellWidth).toInt().coerceAtLeast(1))
        for (r in 0 until visibleRows) {
            val row = grid[r]
            // 行基线 = 行顶 + |ascent|，这样第 0 行不会被画布顶部裁掉。
            val baseline = r * cellHeight - ascent
            for (c in 0 until visibleCols) {
                val cell = row[c]
                var fg = cell.fg
                var bg = cell.bg
                if (cell.flags and FLAG_REVERSE != 0) {
                    val tmp = fg
                    fg = when {
                        bg != DEFAULT_BG -> bg
                        backgroundColor == Color.TRANSPARENT -> defaultBackground
                        else -> backgroundColor
                    }
                    bg = tmp
                }
                if (bg != DEFAULT_BG) {
                    paint.color = bg
                    canvas.drawRect(
                        c * cellWidth,
                        r * cellHeight,
                        (c + 1) * cellWidth,
                        (r + 1) * cellHeight,
                        paint,
                    )
                }
                if (cell.ch != ' ') {
                    if (cell.ch == CONTINUATION) continue
                    paint.color = fg
                    paint.isFakeBoldText = cell.flags and FLAG_BOLD != 0
                    paint.isUnderlineText = cell.flags and FLAG_UNDERLINE != 0
                    canvas.drawText(cell.ch.toString(), c * cellWidth, baseline, paint)
                    paint.isFakeBoldText = false
                    paint.isUnderlineText = false
                }
            }
        }
        if (cursorVisible && cursorRow < visibleRows && cursorCol < visibleCols) {
            cursorPaint.alpha = 150
            canvas.drawRect(
                cursorCol * cellWidth,
                cursorRow * cellHeight,
                (cursorCol + 1) * cellWidth,
                (cursorRow + 1) * cellHeight,
                cursorPaint,
            )
        }
    }

    /** 供无障碍/测试读取当前屏幕文本。 */
    @Synchronized
    fun screenText(): String = buildString {
        for (r in 0 until rows) {
            val line = StringBuilder()
            for (c in 0 until cols) line.append(grid[r][c].ch)
            append(line.toString().trimEnd()).append('\n')
        }
    }
}
