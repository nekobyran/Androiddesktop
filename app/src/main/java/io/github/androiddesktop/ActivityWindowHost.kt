package io.github.androiddesktop

import android.app.Activity
import android.graphics.Rect
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnLayout
import com.google.android.material.button.MaterialButton

/** A separate activity has no MainActivity workspace. Its own content hosts the same freeform frame. */
internal class ActivityWindowHost(private val activity: Activity) : DesktopMaterialDialogHost {
    override fun showDesktopMaterialDialog(spec: DesktopMaterialDialogSpec): DesktopMaterialDialogHandle {
        val layer = activity.findViewById<FrameLayout>(android.R.id.content)
        val handle = DesktopMaterialDialogHandle()
        val content = buildDesktopMaterialDialogContent(activity, spec, handle, desktop = true)
        val previous = activity.currentFocus
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        lateinit var frame: BorderlessDesktopWindow
        var restore: MaterialButton? = null
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handle.dismiss()
        }
        fun minimize() {
            if (restore != null) return
            back.isEnabled = false
            frame.visibility = View.GONE
            val button = MaterialButton(activity).apply {
                text = spec.title
                contentDescription = "恢复窗口 " + spec.title
                setOnClickListener {
                    layer.removeView(this)
                    restore = null
                    frame.visibility = View.VISIBLE
                    frame.bringToFront()
                    back.isEnabled = true
                    content.requestFocus()
                }
            }
            restore = button
            layer.addView(button, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                marginStart = dp(12)
                bottomMargin = dp(32)
            })
        }
        frame = BorderlessDesktopWindow(
            context = activity, windowId = View.generateViewId(),
            onFocusRequested = { frame.bringToFront() },
            onMinimizeRequested = { minimize() }, onFullscreenRequested = {},
            onCloseRequested = { handle.dismiss() }, onBoundsChanged = { _, _ -> },
            onMoveFinished = { _, _ -> }, onResizeFinished = { _, _ -> },
            dialogStyle = true, keepDesktopMargin = true, title = spec.title.toString(),
            chromeStyle = DesktopWindowChromeStyle.TitleBar,
        )
        val config = DesktopCustomizationStore(activity).load()
        val look = WindowAppearanceStore(activity).region(SurfaceArea.Dialog, config)
        val blur = config.surfaces.blurEnabled && look.blur
        if (look.image != null) {
            content.background = content.wallpaperLayer(look, Material3Tokens.SurfaceContainerHigh,
                blur, DesktopShape.px(activity))
            content.clipToOutline = true
        }
        frame.setContent(content)
        val resize = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) frame.applyWindowBounds(frame.currentBounds(), false)
        }
        handle.bindDismiss {
            val focused = frame.hasFocus()
            back.remove()
            layer.removeOnLayoutChangeListener(resize)
            frame.dismissActionMenu()
            restore?.let(layer::removeView)
            layer.removeView(frame)
            spec.onDismissRequested?.invoke()
            if (focused && previous?.isAttachedToWindow == true) previous.requestFocus()
            spec.onDismiss?.invoke()
        }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                handle.dismiss()
            }
        })
        frame.setOnKeyListener { _, code, event ->
            spec.onKey?.invoke(handle, code, event) == true ||
                (code == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP).also {
                    if (it) handle.dismiss()
                }
        }
        if (activity is ComponentActivity) activity.onBackPressedDispatcher.addCallback(activity, back)
        layer.addView(frame, FrameLayout.LayoutParams(1, 1))
        layer.doOnLayout {
            if (frame.parent !== layer) return@doOnLayout
            val w = minOf(dp(spec.preferredWidthDp), (layer.width - dp(24)).coerceAtLeast(1))
            val h = minOf(dp(spec.preferredHeightDp), (layer.height - dp(48)).coerceAtLeast(1))
            val x = (layer.width - w) / 2
            val y = (layer.height - h) / 2
            frame.applyWindowBounds(Rect(x, y, x + w, y + h), false)
            spec.onHostSize?.invoke(layer.width, layer.height, w, h)
            layer.addOnLayoutChangeListener(resize)
            content.requestFocus()
        }
        return handle
    }
}
