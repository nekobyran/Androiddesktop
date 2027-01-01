package io.github.androiddesktop.files

import android.app.Activity
import io.github.androiddesktop.DesktopFeedback
import io.github.androiddesktop.KotlinDesignActionMenu.Item
import io.github.androiddesktop.MainActivity
import io.github.androiddesktop.R

internal fun sendToMenu(activity: Activity, paths: List<String>) =
    Item(850, "发送到", iconRes = R.drawable.ic_send_24, children = buildList {
        if (activity is MainActivity) {
            add(Item(851, "桌面快捷方式", iconRes = R.drawable.ic_desktop_24) {
                val owner = activity.widgetOwner
                val profile = owner.desktopItemStore.profile
                for (path in paths) owner.fileManagerController.resolveDroppedEntry(path) { result ->
                    result.onSuccess { entry ->
                        if (profile == owner.desktopItemStore.profile &&
                            !owner.desktopItemHost.addFileReference(entry.path, entry.name)) {
                            DesktopFeedback.show(owner.rootLayer, "桌面已满")
                        }
                    }.onFailure { DesktopFeedback.show(owner.rootLayer, it.message ?: "无法添加到桌面") }
                }
            })
        }
        add(Item(852, "QQ", iconRes = R.drawable.ic_send_24) { FileShareTargets.send(activity, paths, "com.tencent.mobileqq") })
        add(Item(853, "微信", iconRes = R.drawable.ic_send_24) { FileShareTargets.send(activity, paths, "com.tencent.mm") })
        add(Item(854, "其他应用…", iconRes = R.drawable.ic_send_24) { FileShareTargets.send(activity, paths) })
    })
