package io.github.androiddesktop

import android.net.Uri

/** Loads the app-owned chooser result with the same limits as view_images. */
internal class NekoAgentUserImages(
    private val engine: AgentEngine,
    private val imageViews: NekoAgentImageViews,
) {
    fun add(sessionId: String, uri: Uri, title: String): NekoAgentImageViews.Attachment {
        val path = requireNotNull(uri.path) { "图片路径不可用" }
        val image = engine.readImage(path).copy(title = title)
        return imageViews.save(sessionId, listOf(image)).single()
    }
}
