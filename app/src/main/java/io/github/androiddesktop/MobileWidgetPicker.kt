package io.github.androiddesktop

internal fun MainActivity.DesktopHost.showMobileWidgetPicker() {
    val choices = DesktopWidgetType.entries.map { type ->
        DesktopMaterialDialogItem(type.mobileLabel(), onClick = { desktopWidgetHost.add(type) })
    }
    val external = DesktopMaterialDialogItem("其他应用的小组件", onClick = {
        desktopAppWidgetController?.showPicker()
    })
    showDesktopMaterialDialog(
        DesktopMaterialDialogSpec(
            title = "添加小组件",
            items = listOf(external) + choices,
            negativeAction = DesktopMaterialDialogAction("cancel", "取消"),
            preferredHeightDp = 460,
        ),
    )
}
