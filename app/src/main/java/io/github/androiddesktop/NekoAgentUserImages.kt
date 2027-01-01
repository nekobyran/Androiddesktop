package io.github.androiddesktop

import android.net.Uri

/** Loads the app-owned chooser result with the same limits as view_images. */
internal class NekoAgentUserImages(
    private val engine: AgentEngine,
    private val imageViews: NekoAgentImageViews,
) {
    fun sketch(sessionId: String, jpeg: String): NekoAgentImageViews.Attachment {
        val bytes = android.util.Base64.decode(jpeg, android.util.Base64.DEFAULT)
        return imageViews.save(sessionId, listOf(AgentEngine.ImageView("草图.jpg", bytes))).single()
    }

    fun add(sessionId: String, uri: Uri, title: String): NekoAgentImageViews.Attachment {
        val path = requireNotNull(uri.path) { "图片路径不可用" }
        val image = engine.readImage(path).copy(title = title)
        return imageViews.save(sessionId, listOf(image)).single()
    }
}
