package io.github.androiddesktop

/** Independent JNI surface for built-in widget collision avoidance, snapping, and drag preview. */
object DesktopWidgetNative {
    init {
        System.loadLibrary("androiddesktop_core")
    }

    @JvmStatic
    external fun desktopWidgetsResolveLayout(
        stateJson: String,
        widths: IntArray,
        heights: IntArray,
        hostWidth: Int,
        hostHeight: Int,
        gap: Int,
        step: Int,
        preferredId: Long,
    ): IntArray

    @JvmStatic
    external fun desktopWidgetsPlaceNew(
        stateJson: String,
        widths: IntArray,
        heights: IntArray,
        newId: Long,
        hostWidth: Int,
        hostHeight: Int,
        gap: Int,
        step: Int,
    ): IntArray

    @JvmStatic
    external fun desktopWidgetsDragPreview(
        stateJson: String,
        widths: IntArray,
        heights: IntArray,
        draggedId: Long,
        draggedLeft: Int,
        draggedTop: Int,
        hostWidth: Int,
        hostHeight: Int,
        gap: Int,
        step: Int,
    ): IntArray

    @JvmStatic
    external fun desktopWidgetsSnapPosition(
        left: Int,
        top: Int,
        widgetWidth: Int,
        widgetHeight: Int,
        hostWidth: Int,
        hostHeight: Int,
        step: Int,
    ): IntArray
}
