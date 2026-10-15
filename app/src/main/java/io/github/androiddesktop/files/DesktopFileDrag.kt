package io.github.androiddesktop.files

import android.content.ClipData
import android.content.ClipDescription
import android.view.View
import io.github.androiddesktop.BorderlessDesktopWindow

/** In-process native drag carries the persistent source, never a staged cache copy. */
data class DesktopFileDrag(val path: String, val title: String) {
    var sourceWindowId: Int? = null
        private set

    fun startFrom(view: View): Boolean {
        var ancestor: View? = view
        while (ancestor != null && ancestor !is BorderlessDesktopWindow) ancestor = ancestor.parent as? View
        sourceWindowId = (ancestor as? BorderlessDesktopWindow)?.windowId
        return view.startDragAndDrop(
            ClipData(ClipDescription(title, arrayOf(MIME_TYPE)), ClipData.Item(path)),
            View.DragShadowBuilder(view),
            this,
            0,
        )
    }

    companion object {
        const val MIME_TYPE = "application/vnd.androiddesktop.file-reference"
    }
}
