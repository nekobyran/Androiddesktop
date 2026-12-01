package io.github.androiddesktop.files

import android.app.Activity
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.media.materialIconAction
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 需求 09：DOC / XLS / PPT 旧二进制格式（OLE2 复合文档）的内置只读预览。
 *
 * 纯 Kotlin 最小实现，不引入第三方依赖：
 *  - [Cfb]：解析 OLE2/CFB 容器（header、FAT/DIFAT、目录项、miniFAT 与 mini stream）；
 *  - DOC：按 Word 97+ FIB 的 CLX/PlcPcd 读取主文档正文，区分 ANSI 压缩与 UTF-16LE 片段；
 *  - XLS：读 Workbook/Book 流，按 BIFF8 记录还原 SST/LABELSST/LABEL/NUMBER/RK/MULRK/FORMULA 单元格；
 *  - PPT：读 PowerPoint Document 流，抽取 TextCharsAtom / TextBytesAtom 文本按页输出。
 *
 * 边界：只做只读预览，不还原版式、图片与图表；解析失败或格式异常时调用方可回退系统应用打开。
 */
class LegacyOfficePreviewPanel(
    context: Activity,
    fileName: String,
    private val pages: List<String>,
) : LinearLayout(context) {

    private val titleView = TextView(context)
    private val bodyScroll = ScrollView(context)
    private val bodyView: TextView
    private val pageLabel = TextView(context)
    private val prevPage = materialIconAction(
        context, "上一页", io.github.androiddesktop.R.drawable.ic_chevron_left_24,
    ) { turnPage(-1) }
    private val nextPage = materialIconAction(
        context, "下一页", io.github.androiddesktop.R.drawable.ic_chevron_right_24,
    ) { turnPage(1) }
    private val pageRow = LinearLayout(context)
    private var pageIndex = 0

    init {
        orientation = VERTICAL
        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
        setPadding(dp(14), dp(10), dp(14), dp(10))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleView.apply {
            text = fileName
            textSize = 14f
            setTextColor(Material3Tokens.OnSurface)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        header.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        pageLabel.apply {
            textSize = 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            minWidth = dp(56)
        }
        pageRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(prevPage, LayoutParams(dp(48), dp(48)))
            addView(pageLabel)
            addView(nextPage, LayoutParams(dp(48), dp(48)))
        }
        header.addView(pageRow)
        addView(header)

        bodyView = TextView(context).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12.5f
            setTextColor(Material3Tokens.OnSurface)
            setTextIsSelectable(true)
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        bodyScroll.addView(bodyView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(bodyScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        renderPage()
    }

    private fun renderPage() {
        bodyView.text = pages.getOrNull(pageIndex).orEmpty()
        updatePager()
        bodyScroll.post { bodyScroll.scrollTo(0, 0) }
    }

    private fun turnPage(delta: Int) {
        val target = pageIndex + delta
        if (target !in pages.indices) return
        pageIndex = target
        renderPage()
    }

    private fun updatePager() {
        val multiPage = pages.size > 1
        pageLabel.text = if (multiPage) "${pageIndex + 1}/${pages.size}" else ""
        pageRow.visibility = if (multiPage) View.VISIBLE else View.GONE
        prevPage.isEnabled = multiPage && pageIndex > 0
        nextPage.isEnabled = multiPage && pageIndex < pages.lastIndex
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

internal object LegacyOfficeParser {
    fun pages(file: File): List<String> {
        val bytes = runCatching { file.readBytes() }.getOrNull()
            ?: error("无法读取文件")
        val container = runCatching { Cfb.parse(bytes) }.getOrNull()
            ?: error("不是有效的 OLE2 复合文档")
        val ext = file.extension.lowercase()
        val pages = when (ext) {
            "doc" -> pagesOf(docText(container), 2000)
            "xls" -> pagesOf(xlsTable(container), 20)
            "ppt" -> pptPages(container).ifEmpty { listOf("未找到可显示的文本内容") }
            else -> error("不支持的旧格式：$ext")
        }
        if (pages.isEmpty() || pages.all { it.isBlank() }) error("未提取到可显示的内容")
        return pages
    }

    private fun pagesOf(text: String, linesPerPage: Int): List<String> {
        if (text.isBlank()) return emptyList()
        val lines = text.split('\n')
        return lines.chunked(linesPerPage).map { chunk -> chunk.joinToString("\n") }
    }

    // ------------------------------------------------------------------ DOC

    private val DOC_ANSI = java.nio.charset.Charset.forName("windows-1252")

    // Word 97+ FIB 固定 csw=14/cslw=22：ccpText 在 0x4C；FibRgFcLcb 从 0x9A 起，Clx 是第 33 对。
    private fun docText(container: Cfb): String {
        val word = container.stream("WordDocument") ?: return ""
        val buffer = ByteBuffer.wrap(word).order(ByteOrder.LITTLE_ENDIAN)
        if (word.size < 0x1AA) return ""
        val ident = buffer.getShort(0).toInt() and 0xFFFF
        val nFib = buffer.getShort(2).toInt() and 0xFFFF
        if (ident != 0xA5EC || nFib < 0xC1) return ""
        val flags = buffer.getShort(0x0A).toInt() and 0xFFFF
        if ((flags and 0x0100) != 0) return ""
        val table = container.stream(if ((flags and 0x0200) != 0) "1Table" else "0Table") ?: return ""
        val ccpText = buffer.getInt(0x4C)
        if (ccpText <= 0) return ""
        val plc = docPlcPcd(table, buffer.getInt(0x1A2), buffer.getInt(0x1A6)) ?: return ""
        val pcd = ByteBuffer.wrap(plc).order(ByteOrder.LITTLE_ENDIAN)
        val count = (plc.size - 4) / 12
        if ((plc.size - 4) % 12 != 0 || count <= 0) return ""

        val text = StringBuilder()
        for (i in 0 until count) {
            val cpStart = pcd.getInt(i * 4)
            val cpEnd = pcd.getInt((i + 1) * 4)
            if (cpStart < 0 || cpEnd <= cpStart || cpStart >= ccpText) continue
            val end = minOf(cpEnd, ccpText)
            val chars = end - cpStart
            val rawFc = pcd.getInt((count + 1) * 4 + i * 8 + 2)
            var fc = rawFc and 0x3FFFFFFF
            if ((rawFc and 0x40000000) != 0) {
                fc /= 2
                if (fc > word.size || chars > word.size - fc) return ""
                text.append(String(word, fc, chars, DOC_ANSI))
            } else {
                if (fc > word.size || chars > (word.size - fc) / 2) return ""
                text.append(String(word, fc, chars * 2, Charsets.UTF_16LE))
            }
        }
        return cleanDoc(text.toString())
    }

    /** CLX 内跳过 Prc，返回 PlcPcd（CP 数组 + PCD 数组）。 */
    private fun docPlcPcd(table: ByteArray, fcClx: Int, lcbClx: Int): ByteArray? {
        if (fcClx < 0 || fcClx > table.size || lcbClx <= 0 || lcbClx > table.size - fcClx) return null
        val clx = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val end = fcClx + lcbClx
        var pos = fcClx
        while (pos < end) {
            when (clx.get(pos).toInt() and 0xFF) {
                0x01 -> {
                    if (end - pos < 3) return null
                    val cb = clx.getShort(pos + 1).toInt() and 0xFFFF
                    val start = pos + 3
                    if (cb > end - start) return null
                    pos = start + cb
                }
                0x02 -> {
                    if (end - pos < 5) return null
                    val length = clx.getInt(pos + 1)
                    val start = pos + 5
                    if (length < 4 || length > end - start) return null
                    return table.copyOfRange(start, start + length)
                }
                else -> return null
            }
        }
        return null
    }

    private fun cleanDoc(raw: String): String = raw
        .replace('\r', '\n')
        .replace('\u0007', '\n')
        .replace('\u000B', '\n')
        .replace('\u000C', '\n')
        .filter { it == '\n' || it == '\t' || it.code >= 0x20 }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    // ------------------------------------------------------------------ XLS

    private data class Sheet(val name: String, val cells: MutableMap<Long, String> = LinkedHashMap())

    private fun xlsTable(container: Cfb): String {
        val stream = container.stream("Workbook") ?: container.stream("Book") ?: return ""
        val buffer = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        val sst = ArrayList<String>()
        val sheets = ArrayList<Sheet>()
        var current: Sheet? = null
        var pos = 0
        var pendingFormula = -1L
        while (pos + 4 <= stream.size) {
            val type = buffer.getShort(pos).toInt() and 0xFFFF
            val length = buffer.getShort(pos + 2).toInt() and 0xFFFF
            val start = pos + 4
            if (start + length > stream.size) break
            when (type) {
                0x0809 -> { // BOF：substream 类型 0x0010=工作表
                    val sub = if (length >= 4) (buffer.getShort(start + 2).toInt() and 0xFFFF) else 0
                    if (sub == 0x0010) current = Sheet("Sheet${sheets.size + 1}").also { sheets.add(it) }
                }
                0x00FC -> { // SST
                    var header = start
                    val total = buffer.getInt(header + 4)
                    var index = 0
                    var cursor = header + 8
                    while (index < total && cursor + 3 <= start + length) {
                        val cch = buffer.getShort(cursor).toInt() and 0xFFFF
                        val grbit = buffer.get(cursor + 2).toInt() and 0xFF
                        cursor += 3
                        val high = (grbit and 0x01) != 0
                        val rich = (grbit and 0x08) != 0
                        val farEast = (grbit and 0x04) != 0
                        var runCount = 0
                        var extLen = 0
                        if (rich) { runCount = buffer.getShort(cursor).toInt() and 0xFFFF; cursor += 2 }
                        if (farEast) { extLen = buffer.getInt(cursor); cursor += 4 }
                        val bytesPerChar = if (high) 2 else 1
                        val need = cch * bytesPerChar
                        if (cursor + need > stream.size) break
                        val text = if (high) String(stream, cursor, need, Charsets.UTF_16LE)
                        else String(stream, cursor, need, Charsets.ISO_8859_1)
                        sst.add(text)
                        cursor += need + runCount * 4 + extLen
                        index++
                    }
                }
                0x00FD -> { // LABELSST
                    if (length >= 10) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val col = buffer.getShort(start + 2).toInt() and 0xFFFF
                        val idx = buffer.getInt(start + 6)
                        current?.cells?.put(key(row, col), sst.getOrNull(idx) ?: "")
                    }
                }
                0x0204 -> { // LABEL
                    if (length >= 8) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val col = buffer.getShort(start + 2).toInt() and 0xFFFF
                        val cch = buffer.getShort(start + 6).toInt() and 0xFFFF
                        val text = runCatching { String(stream, start + 8, cch, Charsets.ISO_8859_1) }.getOrDefault("")
                        current?.cells?.put(key(row, col), text)
                    }
                }
                0x0203 -> { // NUMBER
                    if (length >= 14) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val col = buffer.getShort(start + 2).toInt() and 0xFFFF
                        val value = buffer.getDouble(start + 6)
                        current?.cells?.put(key(row, col), formatNumber(value))
                    }
                }
                0x027E -> { // RK
                    if (length >= 10) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val col = buffer.getShort(start + 2).toInt() and 0xFFFF
                        current?.cells?.put(key(row, col), formatNumber(rkValue(buffer.getInt(start + 6))))
                    }
                }
                0x00BD -> { // MULRK
                    if (length >= 6) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val firstCol = buffer.getShort(start + 2).toInt() and 0xFFFF
                        val count = (length - 6) / 6
                        for (i in 0 until count) {
                            val base = start + 4 + i * 6
                            val rk = buffer.getInt(base + 2)
                            current?.cells?.put(key(row, firstCol + i), formatNumber(rkValue(rk)))
                        }
                    }
                }
                0x0006 -> { // FORMULA：只取缓存结果
                    if (length >= 20) {
                        val row = buffer.getShort(start).toInt() and 0xFFFF
                        val col = buffer.getShort(start + 2).toInt() and 0xFFFF
                        val result = buffer.getDouble(start + 6)
                        if (!result.isNaN()) current?.cells?.put(key(row, col), formatNumber(result))
                        else pendingFormula = key(row, col)
                    }
                }
                0x0207 -> if (pendingFormula >= 0 && length >= 3) { // STRING（公式字符串结果）
                    val cch = buffer.getShort(start).toInt() and 0xFFFF
                    val text = runCatching { String(stream, start + 2, cch, Charsets.ISO_8859_1) }.getOrDefault("")
                    current?.cells?.put(pendingFormula, text)
                    pendingFormula = -1L
                }
                0x0085 -> { // BOUNDSHEET
                    if (length >= 8 && sheets.isNotEmpty()) {
                        val cch = stream[start + 6].toInt() and 0xFF
                        val name = runCatching { String(stream, start + 7, cch, Charsets.ISO_8859_1) }.getOrDefault("")
                        if (name.isNotBlank()) sheets.last().let { sheets[sheets.size - 1] = it.copy(name = name) }
                    }
                }
            }
            pos = start + length
        }
        if (sheets.isEmpty()) return ""
        val builder = StringBuilder()
        sheets.forEach { sheet ->
            if (sheet.cells.isEmpty()) return@forEach
            val maxRow = minOf(sheet.cells.keys.maxOf { it ushr 16 }.toInt(), 500)
            val maxCol = minOf(sheet.cells.keys.maxOf { (it and 0xFFFF).toInt() }, 50)
            builder.append("== ").append(sheet.name).append(" ==\n")
            for (r in 0..maxRow) {
                val line = StringBuilder()
                for (c in 0..maxCol) {
                    val value = sheet.cells[key(r, c)] ?: ""
                    if (value.isNotEmpty()) line.append(value)
                    if (c != maxCol) line.append('\t')
                }
                if (line.isNotBlank()) builder.append(line.toString().trimEnd()).append('\n')
            }
            val totalRows = sheet.cells.keys.maxOf { it ushr 16 } + 1
            val totalCols = sheet.cells.keys.maxOf { (it and 0xFFFF).toInt() } + 1
            if (totalRows > 500 || totalCols > 50) {
                builder.append("…已截断（原表 ${totalRows} 行 × ${totalCols} 列）\n")
            }
            builder.append('\n')
        }
        return builder.toString()
    }

    private fun key(row: Int, col: Int): Long = (row.toLong() shl 16) or (col.toLong() and 0xFFFF)

    private fun rkValue(raw: Int): Double {
        val cents = (raw and 0x01) != 0
        val isInt = (raw and 0x02) != 0
        val value = if (isInt) (raw shr 2).toDouble() else {
            val bits = (raw.toLong() and 0xFFFFFFFCL) shl 32
            java.lang.Double.longBitsToDouble(bits)
        }
        return if (cents) value / 100.0 else value
    }

    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(java.util.Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')

    // ------------------------------------------------------------------ PPT

    private data class PptRecord(
        val version: Int,
        val instance: Int,
        val type: Int,
        val body: Int,
        val end: Int,
    )

    private data class PptDocument(val offset: Int, val persist: Map<Int, Int>)

    private data class PptSlide(val persistId: Int, val listText: String)

    private fun pptPages(container: Cfb): List<String> {
        val stream = container.stream("PowerPoint Document") ?: return emptyList()
        val buffer = ByteBuffer.wrap(stream).order(ByteOrder.LITTLE_ENDIAN)
        val document = activePptDocument(container, stream, buffer) ?: return emptyList()
        val slides = pptSlideSets(stream, buffer, document.offset)
        val pages = slides.take(200).map { slide ->
            val slideText = document.persist[slide.persistId]
                ?.let { slideTextAt(stream, buffer, it) }
                .orEmpty()
            mergePptText(slide.listText, slideText)
        }
        return if (slides.size > 200) pages + "…已截断（共 ${slides.size} 页）" else pages
    }

    /**
     * Current User -> UserEditAtom -> PersistPtrHolder 选择当前活动 Document；
     * 旧编辑只用于补齐当前 persist 目录没有覆盖的 persistId。
     */
    private fun activePptDocument(container: Cfb, stream: ByteArray, buffer: ByteBuffer): PptDocument? {
        val persist = HashMap<Int, Int>()
        val currentUser = container.stream("Current User")
        var edit = if (currentUser != null && currentUser.size >= 20) {
            ByteBuffer.wrap(currentUser).order(ByteOrder.LITTLE_ENDIAN).getInt(16)
        } else {
            -1
        }
        var documentId = -1
        while (edit >= 0 && edit < stream.size) {
            val record = pptRecord(stream, buffer, edit, stream.size) ?: break
            if (record.type != 0x0FF5 || record.end - record.body < 28) break
            if (documentId < 0) documentId = buffer.getInt(record.body + 16)
            val persistRecord = pptRecord(stream, buffer, buffer.getInt(record.body + 12), stream.size)
            if (persistRecord != null) {
                mergePptPersist(buffer, persistRecord, persist, overwrite = false)
            }
            val lastEdit = buffer.getInt(record.body + 8)
            if (lastEdit <= 0 || lastEdit >= edit) break
            edit = lastEdit
        }
        val offset = persist[documentId]
        if (offset != null) return PptDocument(offset, persist)
        return fallbackPptDocument(stream, buffer)
    }

    /** Current User 缺失时的保守回退：取流内最后一个 Document，并按流顺序让较新的 persist 覆盖旧值。 */
    private fun fallbackPptDocument(stream: ByteArray, buffer: ByteBuffer): PptDocument? {
        val persist = HashMap<Int, Int>()
        var document = -1
        var pos = 0
        while (pos + 8 <= stream.size) {
            val record = pptRecord(stream, buffer, pos, stream.size) ?: break
            when (record.type) {
                0x1771, 0x1772 -> mergePptPersist(buffer, record, persist, overwrite = true)
                0x03E8 -> if (record.instance == 0) {
                    document = pos
                }
            }
            pos = record.end
        }
        return if (document >= 0) PptDocument(document, persist) else null
    }

    private fun pptRecord(
        stream: ByteArray,
        buffer: ByteBuffer,
        pos: Int,
        limit: Int,
    ): PptRecord? {
        if (pos < 0 || limit > stream.size || pos > limit - 8) return null
        val verAndInstance = buffer.getShort(pos).toInt() and 0xFFFF
        val type = buffer.getShort(pos + 2).toInt() and 0xFFFF
        val length = buffer.getInt(pos + 4)
        if (length < 0) return null
        val body = pos + 8
        val end = body + length
        if (end < body || end > limit) return null
        return PptRecord(verAndInstance and 0x000F, verAndInstance ushr 4, type, body, end)
    }

    /** PersistPtrFullBlock(0x1771)/IncrementalBlock(0x1772)：firstId + count 个递增 offset。 */
    private fun mergePptPersist(
        buffer: ByteBuffer,
        record: PptRecord,
        into: MutableMap<Int, Int>,
        overwrite: Boolean,
    ) {
        if (record.type != 0x1771 && record.type != 0x1772) return
        var cursor = record.body
        while (cursor + 4 <= record.end) {
            val header = buffer.getInt(cursor)
            cursor += 4
            val firstId = header and 0xFFFFF
            val count = (header ushr 20) and 0xFFF
            for (i in 0 until count) {
                if (cursor + 4 > record.end) break
                val offset = buffer.getInt(cursor)
                cursor += 4
                if (offset < 0) continue
                val id = firstId + i
                if (overwrite || !into.containsKey(id)) into[id] = offset
            }
        }
    }

    private fun pptSlideSets(stream: ByteArray, buffer: ByteBuffer, documentOffset: Int): List<PptSlide> {
        val document = pptRecord(stream, buffer, documentOffset, stream.size) ?: return emptyList()
        if (document.type != 0x03E8 || document.version != 0x000F) return emptyList()
        var pos = document.body
        while (pos + 8 <= document.end) {
            val record = pptRecord(stream, buffer, pos, document.end) ?: break
            if (record.type == 0x0FF0 && record.instance == 0) {
                return readPptSlideList(stream, buffer, record)
            }
            pos = record.end
        }
        return emptyList()
    }

    /** SlideListWithText 实例 0：Text* 原子按 SlidePersistAtom 边界归入前一页。 */
    private fun readPptSlideList(stream: ByteArray, buffer: ByteBuffer, list: PptRecord): List<PptSlide> {
        val slides = ArrayList<PptSlide>()
        var persistId = -1
        val text = StringBuilder()
        fun flush() {
            if (persistId >= 0) slides.add(PptSlide(persistId, normalizePptText(text.toString())))
            text.setLength(0)
        }
        var pos = list.body
        while (pos + 8 <= list.end) {
            val record = pptRecord(stream, buffer, pos, list.end) ?: break
            when (record.type) {
                0x03F3 -> if (record.end - record.body >= 4) {
                    flush()
                    persistId = buffer.getInt(record.body)
                }
                0x0FA8 -> text.append(String(stream, record.body, record.end - record.body, Charsets.ISO_8859_1)).append('\n')
                0x0FA0 -> text.append(String(stream, record.body, record.end - record.body, Charsets.UTF_16LE)).append('\n')
            }
            pos = record.end
        }
        flush()
        return slides
    }

    /** 对应 Slide 容器/记录中的 OfficeArt 文本框正文。 */
    private fun slideTextAt(stream: ByteArray, buffer: ByteBuffer, offset: Int): String {
        val slide = pptRecord(stream, buffer, offset, stream.size) ?: return ""
        if (slide.version != 0x000F || (slide.type != 0x03EE && slide.type != 0x03F0)) return ""
        val text = StringBuilder()
        collectPptText(stream, buffer, slide.body, slide.end, 0, text)
        return normalizePptText(text.toString())
    }

    private fun collectPptText(
        stream: ByteArray,
        buffer: ByteBuffer,
        start: Int,
        end: Int,
        depth: Int,
        text: StringBuilder,
    ) {
        if (depth > 32) return
        var pos = start
        while (pos + 8 <= end) {
            val record = pptRecord(stream, buffer, pos, end) ?: return
            when (record.type) {
                0x0FA8 -> text.append(String(stream, record.body, record.end - record.body, Charsets.ISO_8859_1)).append('\n')
                0x0FA0 -> text.append(String(stream, record.body, record.end - record.body, Charsets.UTF_16LE)).append('\n')
                else -> if (record.version == 0x000F || record.type == 0xF00D) {
                    collectPptText(stream, buffer, record.body, record.end, depth + 1, text)
                }
            }
            pos = record.end
        }
    }

    private fun normalizePptText(raw: String): String = raw
        .replace('\r', '\n')
        .replace('\u000B', '\n')
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    /** list 文本与 Slide 文本框可能重复；只去掉另一来源已有的行，保留各自内部顺序。 */
    private fun mergePptText(listText: String, slideText: String): String {
        val listLines = listText.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val slideLines = slideText.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val seen = HashSet<String>(listLines)
        val merged = ArrayList<String>(listLines)
        slideLines.forEach { line -> if (seen.add(line)) merged.add(line) }
        val text = merged.joinToString("\n")
        return if (text.isEmpty()) "（此页没有可提取的文本）" else text
    }

}

/**
 * 最小 OLE2 / Compound File Binary 读取器（需求 09）。
 *
 * 只实现预览需要的部分：header 解析、FAT/DIFAT 链、目录项遍历、miniFAT 与 mini stream。
 * 不做写入、不校验校验和、不处理加密文档（遇到直接返回 null 由调用方回退系统应用）。
 */
class Cfb private constructor(
    private val data: ByteArray,
    private val sectorSize: Int,
    private val miniSectorSize: Int,
    private val fat: IntArray,
    private val miniFat: IntArray,
    private val miniStream: ByteArray?,
    private val entries: List<Entry>,
) {
    data class Entry(val name: String, val type: Int, val startSector: Int, val size: Long)

    fun stream(name: String): ByteArray? {
        val entry = entries.firstOrNull { it.name.equals(name, ignoreCase = true) && it.type == 2 } ?: return null
        val size = entry.size.toInt().coerceAtLeast(0)
        return if (size < 4096) readMini(entry.startSector, size) else readChain(entry.startSector, size)
    }

    fun entryNames(): List<String> = entries.filter { it.type == 2 }.map { it.name }

    private fun readChain(start: Int, size: Int): ByteArray? {
        val out = ByteArray(size)
        var sector = start
        var written = 0
        val guard = HashSet<Int>()
        while (sector >= 0 && written < size && guard.add(sector)) {
            val offset = (sector + 1) * sectorSize
            if (offset + sectorSize > data.size) break
            val count = minOf(sectorSize, size - written)
            System.arraycopy(data, offset, out, written, count)
            written += count
            sector = if (sector < fat.size) fat[sector] else -1
        }
        return if (written == size) out else out.copyOf(written)
    }

    private fun readMini(start: Int, size: Int): ByteArray? {
        val mini = miniStream ?: return null
        val out = ByteArray(size)
        var sector = start
        var written = 0
        val guard = HashSet<Int>()
        while (sector >= 0 && written < size && guard.add(sector)) {
            val offset = sector * miniSectorSize
            if (offset + miniSectorSize > mini.size) break
            val count = minOf(miniSectorSize, size - written)
            System.arraycopy(mini, offset, out, written, count)
            written += count
            sector = if (sector < miniFat.size) miniFat[sector] else -1
        }
        return if (written == size) out else out.copyOf(written)
    }

    companion object {
        private val SIGNATURE = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        )

        fun parse(bytes: ByteArray): Cfb? {
            if (bytes.size < 512) return null
            for (i in SIGNATURE.indices) if (bytes[i] != SIGNATURE[i]) return null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val sectorShift = buffer.getShort(0x1E).toInt() and 0xFFFF
            val miniShift = buffer.getShort(0x20).toInt() and 0xFFFF
            val sectorSize = 1 shl sectorShift
            val miniSectorSize = 1 shl miniShift
            if (sectorSize !in 128..65536) return null

            val numFatSectors = buffer.getInt(0x2C)
            val firstDirSector = buffer.getInt(0x30)
            val miniCutoff = buffer.getInt(0x38)
            val firstMiniFatSector = buffer.getInt(0x3C)
            val firstDifatSector = buffer.getInt(0x44)
            val numDifatSectors = buffer.getInt(0x48)

            val fatSectorList = ArrayList<Int>()
            for (i in 0 until 109) {
                val sector = buffer.getInt(0x4C + i * 4)
                if (sector >= 0) fatSectorList.add(sector)
            }
            var difat = firstDifatSector
            var guard = 0
            while (difat >= 0 && guard++ < 1024 && difat < bytes.size / sectorSize) {
                val base = (difat + 1) * sectorSize
                val perSector = sectorSize / 4 - 1
                for (i in 0 until perSector) {
                    if (base + i * 4 + 4 > bytes.size) break
                    val sector = buffer.getInt(base + i * 4)
                    if (sector >= 0) fatSectorList.add(sector)
                }
                difat = if (base + perSector * 4 + 4 <= bytes.size) buffer.getInt(base + perSector * 4) else -1
            }
            val fatEntries = ArrayList<Int>()
            fatSectorList.take(maxOf(numFatSectors, fatSectorList.size)).forEach { sector ->
                val base = (sector + 1) * sectorSize
                var i = 0
                while (i + 4 <= sectorSize && base + i + 4 <= bytes.size) {
                    fatEntries.add(buffer.getInt(base + i))
                    i += 4
                }
            }
            val fat = fatEntries.toIntArray()

            val miniFat = ArrayList<Int>()
            var miniSector = firstMiniFatSector
            var miniGuard = 0
            while (miniSector >= 0 && miniGuard++ < 1024 && miniSector < fat.size) {
                val base = (miniSector + 1) * sectorSize
                var i = 0
                while (i + 4 <= sectorSize && base + i + 4 <= bytes.size) {
                    miniFat.add(buffer.getInt(base + i))
                    i += 4
                }
                miniSector = if (miniSector < fat.size) fat[miniSector] else -1
            }

            val dirBytes = readSectorChain(bytes, sectorSize, firstDirSector, fat) ?: return null
            val entries = ArrayList<Entry>()
            var offset = 0
            while (offset + 128 <= dirBytes.size) {
                val nameLen = (dirBytes[offset + 64].toInt() and 0xFF) or ((dirBytes[offset + 65].toInt() and 0xFF) shl 8)
                val type = dirBytes[offset + 66].toInt() and 0xFF
                val start = ByteBuffer.wrap(dirBytes, offset + 116, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val sizeLow = ByteBuffer.wrap(dirBytes, offset + 120, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val sizeHigh = ByteBuffer.wrap(dirBytes, offset + 124, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val size = (sizeHigh.toLong() shl 32) or (sizeLow.toLong() and 0xFFFFFFFFL)
                val name = if (nameLen >= 2) {
                    runCatching {
                        String(dirBytes, offset, (nameLen - 2).coerceAtMost(62), Charsets.UTF_16LE)
                    }.getOrDefault("")
                } else ""
                if (type in 1..5) entries.add(Entry(name, type, start, if (type == 2) size else 0))
                offset += 128
            }

            val rootStart = entries.firstOrNull { it.type == 5 }?.startSector ?: -1
            val rootSize = entries.firstOrNull { it.type == 5 }?.size ?: 0
            val miniStream = if (rootStart >= 0) readSectorChain(bytes, sectorSize, rootStart, fat, rootSize.toInt()) else null

            return Cfb(bytes, sectorSize, miniSectorSize, fat, miniFat.toIntArray(), miniStream, entries)
                .also { it.miniCutoff = miniCutoff }
        }

        private fun readSectorChain(
            bytes: ByteArray,
            sectorSize: Int,
            start: Int,
            fat: IntArray,
            limit: Int = Int.MAX_VALUE,
        ): ByteArray? {
            if (start < 0) return null
            val out = java.io.ByteArrayOutputStream()
            var sector = start
            val guard = HashSet<Int>()
            while (sector >= 0 && guard.add(sector)) {
                val base = (sector + 1) * sectorSize
                if (base + sectorSize > bytes.size) break
                out.write(bytes, base, minOf(sectorSize, maxOf(0, limit - out.size())))
                if (out.size() >= limit) break
                sector = if (sector < fat.size) fat[sector] else -1
            }
            return out.toByteArray()
        }
    }

    private var miniCutoff: Int = 4096
}
