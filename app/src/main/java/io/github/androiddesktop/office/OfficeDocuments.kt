package io.github.androiddesktop.office

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OfficeSource(val uri: Uri, val title: String)

enum class OfficeDocumentKind(val label: String, internal val factory: String, internal val extension: String) {
    Word("Word 文档", "swriter", "docx"),
    Spreadsheet("电子表格", "scalc", "xlsx"),
    Presentation("演示文稿", "simpress", "pptx"),
}

/** Called on the Office worker; keeps document metadata and new files outside disposable cache. */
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

    fun newFile(context: Context, kind: OfficeDocumentKind): File {
        val directory = File(context.filesDir, "documents").apply { mkdirs() }
        var number = 1
        var file = File(directory, "${kind.label}.${kind.extension}")
        while (file.exists()) {
            number++
            file = File(directory, "${kind.label} $number.${kind.extension}")
        }
        return file
    }
}
