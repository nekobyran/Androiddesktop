package io.github.androiddesktop

import android.content.Context
import android.util.Base64
import java.io.File
import java.util.UUID

internal class NekoAgentImageViews(context: Context) {
    data class Attachment(val id: String, val title: String)

    private val root = File(context.applicationContext.filesDir, "neko-agent-image-views")

    fun save(sessionId: String, images: List<AgentEngine.ImageView>): List<Attachment> {
        val directory = sessionDirectory(sessionId)
        check(directory.isDirectory || directory.mkdirs()) { "无法保存图片附件" }
        val used = directory.listFiles().orEmpty().sumOf { it.length() }
        require(used + images.sumOf { it.bytes.size.toLong() } <= 20L * 1024 * 1024) { "本会话图片附件已达 20 MiB 上限" }
        val saved = ArrayList<Attachment>()
        try {
            images.forEach { image ->
                val id = UUID.randomUUID().toString()
                saved.add(Attachment(id, image.title))
                File(directory, "$id.jpg").writeBytes(image.bytes)
            }
        } catch (error: Exception) {
            saved.forEach { File(directory, "${it.id}.jpg").delete() }
            throw error
        }
        return saved
    }

    fun load(sessionId: String, attachments: List<Attachment>, allowMissing: Boolean = false): List<AgentEngine.ImageView> {
        val directory = sessionDirectory(sessionId)
        return attachments.mapNotNull { attachment ->
            require(attachment.id.matches(ID)) { "图片附件不存在" }
            val file = File(directory, "${attachment.id}.jpg")
            if (allowMissing && !file.isFile) null else AgentEngine.ImageView(attachment.title, file.readBytes())
        }
    }

    fun preview(sessionId: String, id: String): String {
        require(id.matches(ID)) { "图片附件不存在" }
        val file = File(sessionDirectory(sessionId), "$id.jpg")
        return "data:image/jpeg;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }

    fun deleteSession(sessionId: String) { sessionDirectory(sessionId).deleteRecursively() }

    fun deleteAttachments(sessionId: String, attachments: List<Attachment>) {
        val directory = sessionDirectory(sessionId)
        attachments.forEach { File(directory, "${it.id}.jpg").delete() }
    }

    private fun sessionDirectory(id: String): File {
        require(id.matches(ID)) { "无效的会话" }
        return File(root, id)
    }

    private companion object {
        val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
