package io.github.androiddesktop.media

import android.app.Activity
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R

/** Application launcher surface; its chooser and resulting window are owned by the desktop host. */
class MediaStartPanel(
    activity: Activity,
    kind: BuiltinMediaKind,
    title: String,
    onOpen: () -> Unit,
) : BuiltinMediaPanel(activity) {
    private val titleView = TextView(activity).apply {
        text = title
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall)
        setTextColor(Material3Tokens.OnSurface)
        gravity = Gravity.CENTER
    }

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(mediaDp(24), mediaDp(24), mediaDp(24), mediaDp(24))
            addView(titleView)
            addView(statusLabel(activity).apply {
                text = "打开文件后，在独立窗口中查看和处理。"; gravity = Gravity.CENTER
            })
            addView(statusLabel(activity).apply {
                // 列出当前种类支持的格式，避免用户试探性点击才知道能不能打开。
                text = "支持 " + kind.extensions.sorted().joinToString("、")
                gravity = Gravity.CENTER
            })
            addView(materialAction(
                activity,
                activity.getString(R.string.media_open_local_file),
                R.drawable.ic_add_24,
                onOpen,
            ))
        }
        addView(content, LayoutParams(-1, -1))
    }
    fun updateTitle(title: String) {
        titleView.text = title
    }

    override fun setForeground(value: Boolean) = Unit
    override fun dispose() { removeAllViews() }
}
