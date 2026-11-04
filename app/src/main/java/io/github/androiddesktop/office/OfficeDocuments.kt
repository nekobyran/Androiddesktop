package io.github.androiddesktop.office

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OfficeSource(val uri: Uri, val title: String)

enum class OfficeFamily { Text, Spreadsheet }

object SelfOfficeFormats {
    val textExtensions = setOf("docx", "odt")
    val spreadsheetExtensions = setOf("xlsx")
    val editableExtensions = textExtensions + spreadsheetExtensions
    const val supportedLabel = "DOCX、ODT、XLSX"

    fun family(extension: String): OfficeFamily =
        if (extension in spreadsheetExtensions) OfficeFamily.Spreadsheet else OfficeFamily.Text

    fun extension(source: OfficeSource): String? =
        sourceExtensions(source).firstOrNull { it in editableExtensions }

    fun supports(source: OfficeSource): Boolean = extension(source) != null

    fun sourceKey(source: OfficeSource): String = source.uri.normalizeScheme().toString()

    fun documentFileName(title: String, extension: String): String {
        val suffix = ".${extension.lowercase()}"
        if (title.endsWith(suffix, ignoreCase = true)) return title
        val base = title.substringBeforeLast('.', title).ifBlank { "未命名文档" }
        return "$base$suffix"
    }

    private fun sourceExtensions(source: OfficeSource): List<String> = listOf(
        source.title.substringAfterLast('.', ""),
        source.uri.lastPathSegment.orEmpty().substringAfterLast('.', ""),
    ).filter { it.isNotBlank() }.map { it.lowercase() }

    private fun detectedExtension(source: OfficeSource): String? = sourceExtensions(source).firstOrNull()

    fun unsupportedMessage(source: OfficeSource): String {
        val extension = detectedExtension(source)
        val subject = extension?.let { ".${it.uppercase()} 文件" } ?: "此文件"
        return "当前自研 Office 仅支持编辑 $supportedLabel 文件，不能打开$subject。文件未被修改。"
    }
}

/** Called on the Office worker; keeps recent source metadata outside disposable cache. */
internal object OfficeDocuments {
    private fun index(context: Context) = AtomicFile(File(context.filesDir, "office-recent.json"))

    fun recent(context: Context): List<OfficeSource> {
        val file = index(context)
        if (!file.baseFile.exists()) return emptyList()
        val entries = file.openRead().bufferedReader(Charsets.UTF_8).use { JSONArray(it.readText()) }
        return List(entries.length()) { position ->
            val entry = entries.getJSONObject(position)
            OfficeSource(Uri.parse(entry.getString("uri")), entry.getString("title"))
        }
    }

    fun remember(context: Context, source: OfficeSource) {
        val entries = (listOf(source) + recent(context).filter { it.uri != source.uri }).take(24)
        val json = JSONArray().apply { entries.forEach { put(JSONObject().put("uri", it.uri.toString()).put("title", it.title)) } }
        val file = index(context)
        val output = file.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }
}
