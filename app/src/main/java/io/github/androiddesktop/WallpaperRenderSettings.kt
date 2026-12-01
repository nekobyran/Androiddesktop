package io.github.androiddesktop

import android.view.View
import android.graphics.drawable.BitmapDrawable
import android.widget.ImageView

/** 壁纸缩放方式：裁切铺满、完整适配、拉伸铺满。 */
enum class WallpaperScaleMode {
    Crop,
    Fit,
    Stretch,
}

/**
 * 壁纸渲染参数（图片 / 视频 / HTML 通用）。
 *
 * 由桌面定制存储（DesktopCustomization）持久化，字段建议见 D_wiring.md。
 * 该对象只负责取值归一化与视图应用，不持有任何 Android Context。
 */
data class WallpaperRenderSettings(
    /** 目标帧率上限，1..120；视频与 HTML 动画按此节流。 */
    val targetFps: Int = 30,
    /** 开启位图过滤（抗锯齿），关闭后缩略图更锐利但边缘锯齿明显。 */
    val antiAlias: Boolean = true,
    /** 高斯模糊半径，0 表示关闭；API 31+ 图片/视频/HTML 生效，低版本平台不支持。 */
    val blurRadiusDp: Int = 0,
    val scaleMode: WallpaperScaleMode = WallpaperScaleMode.Crop,
) {
    fun sanitized(): WallpaperRenderSettings = copy(
        targetFps = targetFps.coerceIn(MIN_FPS, MAX_FPS),
        blurRadiusDp = blurRadiusDp.coerceIn(0, MAX_BLUR_DP),
    )

    fun imageScaleType(): ImageView.ScaleType = when (scaleMode) {
        WallpaperScaleMode.Crop -> ImageView.ScaleType.CENTER_CROP
        WallpaperScaleMode.Fit -> ImageView.ScaleType.FIT_CENTER
        WallpaperScaleMode.Stretch -> ImageView.ScaleType.FIT_XY
    }

    /** 把缩放/抗锯齿/模糊套到展示层；模糊需要 API 31 的 RenderEffect，低版本安静忽略。 */
    fun applyToView(view: View) {
        when (view) {
            // 视频与 HTML 自带渲染参数入口，交由各自视图处理（含无法生效项的注释说明）。
            is DesktopVideoWallpaperView -> {
                view.setRenderSettings(this)
                return
            }
            is DesktopHtmlWallpaperView -> {
                view.setRenderSettings(this)
                return
            }
            is ImageView -> {
                view.scaleType = imageScaleType()
                // antiAlias 落到 BitmapDrawable 的 paint，关闭后缩放边缘更锐利。
                (view.drawable as? BitmapDrawable)?.paint?.isFilterBitmap = antiAlias
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val radiusPx = if (blurRadiusDp > 0) {
                blurRadiusDp * view.resources.displayMetrics.density
            } else {
                0f
            }
            view.setRenderEffect(
                if (radiusPx > 0f) {
                    android.graphics.RenderEffect.createBlurEffect(radiusPx, radiusPx, android.graphics.Shader.TileMode.CLAMP)
                } else {
                    null
                },
            )
        }
    }

    companion object {
        const val MIN_FPS = 1
        const val MAX_FPS = 120
        const val MAX_BLUR_DP = 40

        val Default = WallpaperRenderSettings()

        fun fromRaw(targetFps: Int, antiAlias: Boolean, blurRadiusDp: Int, scaleMode: String?): WallpaperRenderSettings =
            WallpaperRenderSettings(
                targetFps = targetFps,
                antiAlias = antiAlias,
                blurRadiusDp = blurRadiusDp,
                scaleMode = scaleMode?.let { name ->
                    WallpaperScaleMode.values().firstOrNull { it.name.equals(name, ignoreCase = true) }
                } ?: WallpaperScaleMode.Crop,
            ).sanitized()
    }
}
