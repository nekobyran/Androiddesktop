package io.github.androiddesktop

import android.content.Context
import android.widget.FrameLayout

/** 只在首帧等待期间保留下层采样，图标与恢复快照始终在采样层之上。 */
internal class EmbeddedStartupLayer(context: Context) : FrameLayout(context) {
    private var backdrop: SettingsBackdrop? = null
    private var blurred = false
    private var look = WindowLook()

    fun configure(host: MainActivity.DesktopHost, windowId: Int) {
        backdrop = SettingsBackdrop(this, host.shellLayoutState.wallpaperBlurTarget,
            host.desktopItemLayer, host.windowLayer, windowId) { id ->
            host.settingsPanels.containsKey(id) || host.fileManagerPanels.containsKey(id) || host.embeddedSessions[id]?.isStarting() == true
        }
        setBlurred(host.customization.surfaces.blurEnabled)
    }

    fun setBlurred(value: Boolean) {
        look = regionLook(SurfaceArea.Startup, DesktopCustomizationStore(context).load())
        blurred = value && look.blur
        updateColor()
        updateBlur()
    }

    fun updateColor() {
        setBackgroundColor(Material3Tokens.SurfaceContainerLow)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        updateBlur(isVisible)
    }

    private fun updateBlur(visible: Boolean = isShown) {
        val active = blurred && visible
        backdrop?.apply(look.image, active, look.radiusDp, onlyWallpaper = false)
    }
}
