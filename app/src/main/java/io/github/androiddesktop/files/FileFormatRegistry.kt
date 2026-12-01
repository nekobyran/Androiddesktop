package io.github.androiddesktop.files

import android.webkit.MimeTypeMap
import io.github.androiddesktop.R
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.office.SelfOfficeFormats
import java.util.Locale

/** 文件家族：决定列表类型文案、图标与默认处理入口。 */
enum class FileFamily(val label: String) {
    Text("文本文档"),
    Word("Word 文档"),
    Spreadsheet("电子表格"),
    Presentation("演示文稿"),
    Pdf("PDF 文档"),
    Ebook("电子书"),
    Audio("音频"),
    Video("视频"),
    Image("图片"),
    Archive("压缩文件"),
    Apk("Android 应用包"),
    Web("网页"),
    Other("文件"),
}

/**
 * 打开策略。FileApplicationRouter 只认这几种策略，
 * 避免每个调用方各写一套后缀判断。
 */
enum class FileOpenStrategy {
    /** 自研 Office 可直接编辑：DOCX / ODT / XLSX。 */
    NativeOffice,

    /** Androiddesktop 内置文本、音乐、视频、图片编辑器。 */
    BuiltinMedia,

    /** 内置 PDF 预览（系统 PdfRenderer）；宿主未接线时回退系统应用。 */
    BuiltinPdf,

    /** 内置压缩包浏览：ZIP、TAR/GZIP/BZIP2/XZ 流、7z 和 RAR。 */
    BuiltinArchive,

    /** 内置只读演示文稿预览：PPTX（OOXML）。 */
    BuiltinPresentation,

    /** 内置只读预览：DOC / XLS / PPT 旧二进制格式（OLE2 复合文档）。 */
    BuiltinLegacyOffice,

    /** 内置只读阅读：EPUB（ZIP + XHTML）。 */
    BuiltinEbook,

    /** 交给系统或其他已安装应用（ZSTD/CAB/ISO 等内置尚未覆盖的格式）。 */
    SystemView,
}

/** 单条格式定义。mime 显式给出，因为部分后缀 MimeTypeMap 并不认识。 */
data class FileFormatSpec(
    val family: FileFamily,
    val mime: String,
    val iconRes: Int,
    val strategy: FileOpenStrategy,
    val extensions: Set<String>,
    val editable: Boolean = false,
    val note: String? = null,
)

/**
 * 单点维护「后缀 → 家族 / MIME / 图标 / 打开策略」。
 *
 * 需求 09/10 要求尽量扩大可识别、可预览、可处理的格式范围，同时不能出现
 * 同一个 docx 在文件管理器、下载面板、默认应用设置里得到三种不同结论的情况。
 * 因此文件浏览器、路由器与默认应用选择都只从这里取结论。
 */
object FileFormatRegistry {

    private val ICON_TEXT = R.drawable.ic_desktop_file_description_24
    private val ICON_IMAGE = R.drawable.ic_desktop_file_image_24
    private val ICON_VIDEO = R.drawable.ic_desktop_file_video_24
    private val ICON_AUDIO = R.drawable.ic_music_note_24
    private val ICON_GENERIC = R.drawable.ic_desktop_file_24
    private val ICON_APK = R.drawable.ic_material_apps_24
    private val ICON_WEB = R.drawable.ic_language_24

    /**
     * 需求 10：文本/音频/视频/图片四族后缀直接复用 [BuiltinMediaKind] 的定义。
     * 内置编辑器与文件管理器必须给出同一份清单，否则会出现「列表认得、编辑器筛不到」的分裂。
     */
    private val textExtensions = BuiltinMediaKind.Text.extensions
    private val audioExtensions = BuiltinMediaKind.Audio.extensions
    private val videoExtensions = BuiltinMediaKind.Video.extensions
    private val imageExtensions = BuiltinMediaKind.Image.extensions

    /** ZIP 容器、TAR、TAR.GZ/TGZ、TAR.BZ2/TBZ/TBZ2、TAR.XZ/TXZ、GZIP/BZIP2/XZ、7z 与单卷 RAR 均由内置解压器处理。 */
    val builtinArchiveExtensions =
        setOf("zip", "zipx", "jar", "war", "cbz", "tar", "tar.gz", "tgz", "tar.bz2", "tbz", "tbz2", "tar.xz", "txz", "gz", "bz2", "xz", "7z", "rar")

    private fun spec(
        family: FileFamily,
        mime: String,
        iconRes: Int,
        strategy: FileOpenStrategy,
        extensions: Set<String>,
        editable: Boolean = false,
        note: String? = null,
    ) = FileFormatSpec(family, mime, iconRes, strategy, extensions, editable, note)

    private val specs: List<FileFormatSpec> = listOf(
        // ——— Word 文档 ———
        spec(FileFamily.Word,
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            ICON_TEXT, FileOpenStrategy.NativeOffice, setOf("docx"), editable = true),
        spec(FileFamily.Word, "application/vnd.oasis.opendocument.text",
            ICON_TEXT, FileOpenStrategy.NativeOffice, setOf("odt"), editable = true),
        spec(FileFamily.Word, "application/msword",
            ICON_TEXT, FileOpenStrategy.BuiltinLegacyOffice, setOf("doc"),
            note = "旧版 DOC 二进制格式：内置只读预览，可回退系统应用。"),
        spec(FileFamily.Word, "application/rtf",
            ICON_TEXT, FileOpenStrategy.SystemView, setOf("rtf")),

        // ——— 电子表格 ———
        spec(FileFamily.Spreadsheet,
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            ICON_TEXT, FileOpenStrategy.NativeOffice, setOf("xlsx"), editable = true),
        spec(FileFamily.Spreadsheet, "application/vnd.oasis.opendocument.spreadsheet",
            ICON_TEXT, FileOpenStrategy.SystemView, setOf("ods"),
            note = "自研 Office 目前可编辑 XLSX。"),
        spec(FileFamily.Spreadsheet, "application/vnd.ms-excel",
            ICON_TEXT, FileOpenStrategy.BuiltinLegacyOffice, setOf("xls"),
            note = "旧版 XLS 二进制格式：内置只读表格预览，可回退系统应用。"),

        // ——— 演示文稿（内置只读预览 OOXML / ODP；旧版二进制 PPT 走 OLE2 预览） ———
        spec(FileFamily.Presentation,
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            ICON_TEXT, FileOpenStrategy.BuiltinPresentation, setOf("pptx", "pptm", "ppsx", "potx"),
            note = "内置只读预览：按页显示文本与首图（含宏/放映/模板版式），不支持编辑。"),
        spec(FileFamily.Presentation, "application/vnd.ms-powerpoint",
            ICON_TEXT, FileOpenStrategy.BuiltinLegacyOffice, setOf("ppt"),
            note = "旧版 PPT 二进制格式：内置只读文本预览，可回退系统应用。"),
        spec(FileFamily.Presentation, "application/vnd.oasis.opendocument.presentation",
            ICON_TEXT, FileOpenStrategy.BuiltinPresentation, setOf("odp"),
            note = "内置只读预览：按页显示 ODP 文本与首图，不支持编辑。"),

        // ——— PDF / 电子书 ———
        spec(FileFamily.Pdf, "application/pdf",
            ICON_TEXT, FileOpenStrategy.BuiltinPdf, setOf("pdf")),
        spec(FileFamily.Ebook, "application/epub+zip",
            ICON_TEXT, FileOpenStrategy.BuiltinEbook, setOf("epub"),
            note = "内置纯文本阅读模式，不还原排版与图片。"),
        spec(FileFamily.Ebook, "application/x-mobipocket-ebook",
            ICON_TEXT, FileOpenStrategy.SystemView, setOf("mobi", "azw3")),

        // ——— 纯文本 ———
        spec(FileFamily.Text, "text/plain",
            ICON_TEXT, FileOpenStrategy.BuiltinMedia, textExtensions),
        spec(FileFamily.Web, "text/html",
            ICON_WEB, FileOpenStrategy.SystemView, setOf("html", "htm", "xhtml", "mhtml", "mht")),

        // ——— 图片 ———
        spec(FileFamily.Image, "image/*", ICON_IMAGE, FileOpenStrategy.BuiltinMedia, imageExtensions),
        // SVG 是矢量文本，内置位图查看器不能直接解码，交系统/浏览器。
        spec(FileFamily.Image, "image/svg+xml", ICON_IMAGE, FileOpenStrategy.SystemView, setOf("svg")),

        // ——— 音频 ———
        spec(FileFamily.Audio, "audio/*", ICON_AUDIO, FileOpenStrategy.BuiltinMedia, audioExtensions),

        // ——— 视频 ———
        spec(FileFamily.Video, "video/*", ICON_VIDEO, FileOpenStrategy.BuiltinMedia, videoExtensions),

        // ——— 压缩包 ———
        spec(FileFamily.Archive, "application/zip",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive,
            builtinArchiveExtensions - setOf("tar", "tar.gz", "tgz", "tar.bz2", "tbz", "tbz2", "tar.xz", "txz", "gz", "bz2", "xz", "7z", "rar")),
        spec(FileFamily.Archive, "application/x-tar",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive,
            setOf("tar", "tar.gz", "tgz", "tar.bz2", "tbz", "tbz2", "tar.xz", "txz")),
        spec(FileFamily.Archive, "application/gzip",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive, setOf("gz")),
        spec(FileFamily.Archive, "application/x-bzip2",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive, setOf("bz2"),
            note = "内置浏览/解压单流 BZIP2。"),
        spec(FileFamily.Archive, "application/x-7z-compressed",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive, setOf("7z"),
            note = "内置浏览/解压：LZMA/LZMA2、PPMd、BZip2，支持加密与固实压缩；分卷暂不支持。"),
        spec(FileFamily.Archive, "application/x-tar",
            ICON_GENERIC, FileOpenStrategy.SystemView,
            setOf("tar.zst"),
            note = "需系统解压应用。"),
        spec(FileFamily.Archive, "application/x-rar-compressed",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive, setOf("rar"),
            note = "内置浏览和解压单卷 RAR；分卷暂不支持。"),
        spec(FileFamily.Archive, "application/x-xz",
            ICON_GENERIC, FileOpenStrategy.BuiltinArchive, setOf("xz"),
            note = "内置浏览/解压单流 XZ；TAR.XZ/TXZ 走内置 TAR。"),
        spec(FileFamily.Archive, "application/octet-stream",
            ICON_GENERIC, FileOpenStrategy.SystemView, setOf("zst", "cab", "iso"),
            note = "需系统解压/挂载应用：内置暂不支持 ZST/CAB/ISO。"),

        // ——— 应用包 ———
        spec(FileFamily.Apk, "application/vnd.android.package-archive",
            ICON_APK, FileOpenStrategy.SystemView, setOf("apk", "apks", "xapk")),
    )

    /** 后缀 → 规格索引。多段后缀（tar.gz）优先匹配，因此建两份索引。 */
    private val byExtension: Map<String, FileFormatSpec> = buildMap {
        specs.forEach { format ->
            format.extensions.forEach { extension ->
                if (!containsKey(extension)) put(extension, format)
            }
        }
    }

    /** 全部可识别后缀，供文件选择器、默认应用设置与测试集中使用。 */
    val allExtensions: List<String> = byExtension.keys.sorted()

    /**
     * 需求 09：文本应用除纯文本外还要直接打开 Word / 表格 / 演示 / PDF。
     * 后缀统一从注册表推导，避免调用方另列一份会漂移的清单。
     */
    val readableDocumentExtensions: Set<String> = specs
        .filter {
            it.family == FileFamily.Word || it.family == FileFamily.Spreadsheet ||
                it.family == FileFamily.Presentation || it.family == FileFamily.Pdf
        }
        .flatMap { it.extensions }
        .toSet()

    /**
     * 从文件名取后缀。`tar.gz`、`tar.bz2` 这类复合后缀按复合结果返回，
     * 因为压缩工具与用户认知都以复合后缀为准。
     */
    fun extension(title: String): String {
        val leaf = title.substringAfterLast('/').substringAfterLast('\\')
        val lower = leaf.lowercase(Locale.ROOT)
        for (compound in COMPOUND_SUFFIXES) {
            if (lower.endsWith(".$compound")) return compound
        }
        return lower.substringAfterLast('.', "")
    }

    private val COMPOUND_SUFFIXES = listOf("tar.gz", "tar.bz2", "tar.xz", "tar.zst")

    /** 兼容旧调用：无后缀时用 MIME 反查一个后缀，再解析格式。 */
    fun resolve(title: String, mimeType: String? = null): FileFormatSpec? {
        val direct = byExtension[extension(title)]
        if (direct != null) return direct
        val fromMime = mimeType?.let { extensionFromMime(it) }.orEmpty()
        return byExtension[fromMime]
    }

    fun family(title: String, mimeType: String? = null): FileFamily =
        resolve(title, mimeType)?.family ?: FileFamily.Other

    fun strategy(title: String, mimeType: String? = null): FileOpenStrategy =
        resolve(title, mimeType)?.strategy ?: FileOpenStrategy.SystemView

    fun iconRes(title: String, mimeType: String? = null): Int =
        resolve(title, mimeType)?.iconRes ?: ICON_GENERIC

    /** 是否走自研 Office 编辑。与 SelfOfficeFormats 保持单一事实来源。 */
    fun isOfficeEditable(title: String, mimeType: String? = null): Boolean {
        val resolved = resolve(title, mimeType) ?: return false
        if (resolved.strategy != FileOpenStrategy.NativeOffice) return false
        return extension(title) in SelfOfficeFormats.editableExtensions ||
            resolved.extensions.any { it in SelfOfficeFormats.editableExtensions }
    }

    fun isBuiltinArchive(title: String, mimeType: String? = null): Boolean {
        val resolved = resolve(title, mimeType) ?: return false
        return resolved.strategy == FileOpenStrategy.BuiltinArchive || extension(title) in builtinArchiveExtensions
    }

    /** 内置编辑器使用的媒体种类；非内置媒体返回 null。 */
    fun builtinMediaKind(title: String, mimeType: String? = null): BuiltinMediaKind? {
        val format = resolve(title, mimeType) ?: return BuiltinMediaKind.detect(title, mimeType)
        if (format.strategy != FileOpenStrategy.BuiltinMedia) return null
        return when (format.family) {
            FileFamily.Audio -> BuiltinMediaKind.Audio
            FileFamily.Video -> BuiltinMediaKind.Video
            FileFamily.Image -> BuiltinMediaKind.Image
            FileFamily.Text -> BuiltinMediaKind.Text
            else -> null
        }
    }

    /** 列表“类型”列的文案。 */
    fun typeLabel(title: String, mimeType: String? = null): String {
        val resolved = resolve(title, mimeType)
        val suffix = extension(title).uppercase(Locale.ROOT)
        if (resolved == null) return if (suffix.isBlank()) FileFamily.Other.label else suffix
        return resolved.family.label
    }

    /**
     * 打开用的 MIME。优先用 registry 显式值（系统 MimeTypeMap 对 docx/pptx 等经常返回 null），
     * 通配族（image 通配）再退回按后缀查询，最后才给 octet-stream。
     */
    fun mimeType(title: String, mimeType: String? = null): String {
        val resolved = resolve(title, mimeType)
        if (resolved != null && !resolved.mime.endsWith("/*")) return resolved.mime
        val fromMap = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(title))
        if (!fromMap.isNullOrBlank()) return fromMap
        return resolved?.mime ?: "application/octet-stream"
    }

    /** 供“打开方式”菜单展示：该格式的内置能力说明。 */
    fun strategyLabel(format: FileFormatSpec): String = when (format.strategy) {
        FileOpenStrategy.NativeOffice -> "自研 Office 编辑"
        FileOpenStrategy.BuiltinMedia -> "内置编辑器"
        FileOpenStrategy.BuiltinPdf -> "内置 PDF 预览"
        FileOpenStrategy.BuiltinArchive -> "内置压缩包浏览"
        FileOpenStrategy.BuiltinPresentation -> "内置演示文稿预览"
        FileOpenStrategy.BuiltinLegacyOffice -> "内置旧版 Office 预览"
        FileOpenStrategy.BuiltinEbook -> "内置电子书阅读"
        FileOpenStrategy.SystemView -> if (format.family == FileFamily.Archive) "系统解压应用" else "系统应用打开"
    }

    /** 按文件名推断 MIME；未登记时回退常见 Office 类型或 octet-stream。 */
    fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return resolve(name, null)?.mime ?: when (ext) {
            "doc" -> "application/msword"
            "xls" -> "application/vnd.ms-excel"
            "ppt" -> "application/vnd.ms-powerpoint"
            else -> "application/octet-stream"
        }
    }

    private fun extensionFromMime(mime: String): String {
        if (mime == "application/pdf") return "pdf"
        val mapped = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime).orEmpty()
        if (mapped.isNotBlank() && mapped in byExtension) return mapped
        return specs.firstOrNull { it.mime == mime }?.extensions?.firstOrNull().orEmpty()
    }

    /**
     * 后缀与实际内容不符时的纠正（常见于把 docx/xlsx 改名为 doc/xls，或下载工具丢了后缀）。
     * 只读取文件头 8 字节：
     *  - "PK\u0003\u0004" → OOXML/ODT/ZIP 容器
     *  - "%PDF-"          → PDF
     * 无法判断时原样返回。
     */
    fun sniffExtension(file: java.io.File): String? {
        if (!file.isFile || !file.canRead()) return null
        val header = ByteArray(8)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(-1)
        if (read < 4) return null
        if (header[0] == 0x25.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x44.toByte() && header[3] == 0x46.toByte()
        ) return "pdf"
        if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
            return "zip"
        }
        if (read >= 7 && header[0] == 'R'.code.toByte() && header[1] == 'a'.code.toByte() &&
            header[2] == 'r'.code.toByte() && header[3] == '!'.code.toByte() &&
            header[4] == 0x1A.toByte() && header[5] == 0x07.toByte() &&
            (header[6] == 0.toByte() || header[6] == 1.toByte())
        ) return "rar"
        if (read >= 6 && header[0] == '7'.code.toByte() && header[1] == 'z'.code.toByte() &&
            header[2] == 0xBC.toByte() && header[3] == 0xAF.toByte() &&
            header[4] == 0x27.toByte() && header[5] == 0x1C.toByte()
        ) {
            return "7z"
        }
        return null
    }

    /** 只读 ZIP 中央目录头判断 OOXML / ODF / EPUB 子类型；普通压缩包返回 null。 */
    private fun zipSubtype(file: java.io.File): String? = runCatching {
        java.util.zip.ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().take(400).map { it.name }.toList()
            when {
                names.any { it == "word/document.xml" } -> "docx"
                names.any { it == "xl/workbook.xml" } -> "xlsx"
                names.any { it == "ppt/presentation.xml" } -> "pptx"
                names.any { it == "mimetype" } -> {
                    val mimetypeEntry = zip.getEntry("mimetype")
                    val mimetype = mimetypeEntry?.let { entry ->
                        zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                    }.orEmpty().trim()
                    when (mimetype) {
                        "application/vnd.oasis.opendocument.text" -> "odt"
                        "application/vnd.oasis.opendocument.spreadsheet" -> "ods"
                        "application/vnd.oasis.opendocument.presentation" -> "odp"
                        "application/epub+zip" -> "epub"
                        else -> null
                    }
                }
                names.any { it == "META-INF/container.xml" } -> "epub"
                // 真正的 APK 必然同时有 classes.dex；只带 AndroidManifest.xml 的 ZIP 可能是工程目录打包。
                names.any { it == "AndroidManifest.xml" } && names.any { it.endsWith(".dex") } -> "apk"
                else -> null
            }
        }
    }.getOrNull()

    /**
     * 对本地文件做一次「后缀 + 文件头」复核。仅在两者冲突且容器族一致时采用文件头结论，
     * 不做重型解析，避免打开大文件时的额外 I/O。
     */
    fun resolveForFile(file: java.io.File, title: String = file.name): FileFormatSpec? {
        val byName = resolve(title)
        val sniffed = sniffExtension(file)
        // 完全没有后缀（下载丢后缀）时，文件头是唯一线索。
        if (byName == null) {
            if (sniffed == "zip") return zipSubtype(file)?.let { byExtension[it] } ?: byExtension["zip"]
            return sniffed?.let { byExtension[it] }
        }
        if (sniffed == null) return byName
        if (sniffed == extension(title)) return byName
        if (sniffed == "zip") {
            val containerNamed = byName.family in setOf(
                FileFamily.Word, FileFamily.Spreadsheet, FileFamily.Presentation, FileFamily.Archive, FileFamily.Apk,
            )
            // 需求 09：doc/xls/ppt 其实是改名的 docx/xlsx/pptx（后缀丢了 e/x 的情况很常见）。
            // 只在「旧版二进制后缀 + ZIP 容器」的组合下复核一次内部结构。
            val legacyBinary = extension(title) in setOf("doc", "xls", "ppt")
            if (containerNamed && !legacyBinary) return byName
            val subtype = zipSubtype(file)
            if (subtype != null && subtype != extension(title)) return byExtension[subtype] ?: byName
            return byName
        }
        // 命名与内容都指向 PDF 时统一到 PDF。
        return byExtension[sniffed] ?: byName
    }
}
