package io.github.androiddesktop.files

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.view.View
import io.github.androiddesktop.BorderlessDesktopWindow

data class DesktopFileDragItem(
    val path: String,
    val title: String,
    /** 仅已有桌面文件引用携带此标识。 */
    val desktopRecordId: String? = null,
)

/** In-process native drag carries persistent sources, never staged cache copies. */
class DesktopFileDrag(items: List<DesktopFileDragItem>) {
    constructor(path: String, title: String, desktopRecordId: String? = null) :
        this(listOf(DesktopFileDragItem(path, title, desktopRecordId)))

    val items = items.toList().also { require(it.isNotEmpty()) { "请选择要拖动的文件" } }
    val path: String get() = items.first().path
    val title: String get() = items.first().title
    val desktopRecordId: String? get() = items.first().desktopRecordId

    var sourcePanel: FileManagerPanel? = null
        private set
    var sourceWindowId: Int? = null
        private set

    fun startFrom(view: View): Boolean {
        var ancestor: View? = view
        sourcePanel = null
        while (ancestor != null && ancestor !is BorderlessDesktopWindow) {
            if (ancestor is FileManagerPanel && sourcePanel == null) sourcePanel = ancestor
            ancestor = ancestor.parent as? View
        }
        sourceWindowId = (ancestor as? BorderlessDesktopWindow)?.windowId
        val clip = ClipData(ClipDescription(title, arrayOf(MIME_TYPE)), ClipData.Item(path))
        for (index in 1 until items.size) clip.addItem(ClipData.Item(items[index].path))
        return view.startDragAndDrop(
            clip,
            View.DragShadowBuilder(view),
            this,
            0,
        )
    }

    companion object {
        const val MIME_TYPE = "application/vnd.androiddesktop.file-reference"
    }
}

/**
 * 「文件意图」与「启动器意图」的判定分支（需求 06）。
 *
 * 旧问题：一个携带 ACTION_VIEW/data 的文件打开意图，被通用分支当成「启动某应用」处理，
 * 于是出现「打开文件却弹成启动应用」。这里把两者明确切开：
 *  - 启动器意图：ACTION_MAIN + CATEGORY_LAUNCHER，或带 component 的纯启动请求；
 *  - 文件意图：ACTION_VIEW / ACTION_SEND / ACTION_SEND_MULTIPLE，且带 data 或 EXTRA_STREAM。
 * 文件意图永远不走启动器解析，反之亦然。
 */
object DesktopFileIntent {
    /** 是否是「打开/发送文件」类意图。 */
    fun isFileIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val action = intent.action ?: return false
        val fileAction = action == Intent.ACTION_VIEW ||
            action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE
        if (!fileAction) return false
        return intent.data != null ||
            streamExtra(intent) != null ||
            !streamExtraList(intent).isNullOrEmpty() ||
            intent.clipData != null
    }

    /** 是否是「启动应用」类意图（含隐式 launch）。 */
    fun isLauncherIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        if (isFileIntent(intent)) return false
        return (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) ||
            (intent.component != null && intent.action == null)
    }

    /** 抽取文件意图里的全部 URI（单个或 SEND_MULTIPLE）。 */
    fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = linkedSetOf<Uri>()
        intent.data?.let(uris::add)
        streamExtra(intent)?.let(uris::add)
        // SEND_MULTIPLE 标准形态：EXTRA_STREAM 为 ArrayList<Uri>，单值读取会整批丢失。
        streamExtraList(intent)?.forEach(uris::add)
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index)?.uri?.let(uris::add)
            }
        }
        return uris.toList()
    }

    fun mimeType(intent: Intent?, fallbackTitle: String): String =
        intent?.type?.takeIf { it.isNotBlank() && it != "*/*" }
            ?: FileApplicationRouter.mimeType(fallbackTitle)

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

    @Suppress("DEPRECATION")
    private fun streamExtraList(intent: Intent): List<Uri>? =
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.filterIsInstance<Uri>()
}
