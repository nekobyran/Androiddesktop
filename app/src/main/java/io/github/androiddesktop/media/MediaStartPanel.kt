package io.github.androiddesktop.media

import android.app.Activity
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import io.github.androiddesktop.Material3Tokens

/** Application launcher surface; its chooser and resulting window are owned by the desktop host. */
class MediaStartPanel(activity: Activity, kind: BuiltinMediaKind, onOpen: () -> Unit) : BuiltinMediaPanel(activity) {
    init {
        setBackgroundColor(Material3Tokens.Surface)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(mediaDp(24), mediaDp(24), mediaDp(24), mediaDp(24))
            addView(TextView(activity).apply {
                text = when(kind) { BuiltinMediaKind.Audio -> "音乐"; BuiltinMediaKind.Video -> "视频"; BuiltinMediaKind.Image -> "图片"; BuiltinMediaKind.Text -> "文本" }
                textSize = 26f; setTextColor(Material3Tokens.OnSurface); gravity = Gravity.CENTER
            })
            addView(statusLabel(activity).apply {
                text = "打开文件后，在独立窗口中查看和处理。"; gravity = Gravity.CENTER
            })
            addView(materialAction(activity, "打开文件", android.R.drawable.ic_menu_add, onOpen))
        }
        addView(content, LayoutParams(-1, -1))
    }
    override fun setForeground(value: Boolean) = Unit
    override fun dispose() { removeAllViews() }
}
