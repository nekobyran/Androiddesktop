package io.github.androiddesktop

import android.view.View

/**
 * 全应用统一的即时提示入口。
 *
 * 提示不再是系统 Toast 或 Snackbar，而是 [DesktopNotice] 承载的 Androiddesktop 弹窗窗口：
 * 带标题栏、圆角和阴影，浮在当前窗口根层底部，自动消失、点按关闭。
 * 同一窗口连续提示复用同一块窗口，只更新文字。
 */
object DesktopFeedback {
    fun show(anchor: View, message: CharSequence, longDuration: Boolean = false) {
        if (!anchor.isAttachedToWindow) return
        DesktopNotice.show(anchor, message, longDuration)
    }

    fun show(anchor: View, messageResId: Int, longDuration: Boolean = false) {
        show(anchor, anchor.context.getText(messageResId), longDuration)
    }
}
