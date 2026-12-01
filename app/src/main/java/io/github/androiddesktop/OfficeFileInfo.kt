package io.github.androiddesktop

import io.github.androiddesktop.office.SelfOfficeDocument
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Read-only queries of a native Office document session. */
internal object OfficeFileInfo {
    fun read(file: File, requestedPath: String): JSONObject = SelfOfficeDocument.open(file).use { document ->
        val format = document.query(JSONObject().put("query", "info")).getString("format")
        val result = JSONObject().put("ok", true).put("exitCode", 0).put("path", requestedPath)
            .put("name", file.name).put("size", file.length()).put("modifiedAt", file.lastModified())
            .put("format", format)
        if (format == "xlsx") {
            val source = document.query(JSONObject().put("query", "sheets")).getJSONArray("sheets")
            val sheets = JSONArray()
            for (index in 0 until source.length()) {
                val sheet = source.getJSONObject(index)
                sheets.put(JSONObject().put("name", sheet.getString("name"))
                    .put("usedRange", sheet.get("usedRange")))
            }
            result.put("kind", "workbook").put("sheetCount", source.length()).put("sheets", sheets)
                .put("paragraphCount", JSONObject.NULL)
        } else {
            val total = document.query(JSONObject().put("query", "paragraphs").put("offset", 0).put("limit", 0))
                .getInt("total")
            result.put("kind", "text").put("paragraphCount", total)
                .put("sheetCount", JSONObject.NULL).put("sheets", JSONObject.NULL)
        }
        result
    }
}
