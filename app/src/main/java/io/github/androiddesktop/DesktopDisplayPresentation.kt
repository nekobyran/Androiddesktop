package io.github.androiddesktop

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup

/** A Surface on the selected display; the desktop mirror decoder renders into it. */
class DesktopDisplayPresentation(
    context: Context,
    display: Display,
    private val onSurfaceReady: (SurfaceHolder, Int, Int) -> Unit,
    private val onSurfaceGone: () -> Unit,
) : Presentation(context, display) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val output = SurfaceView(this.context)
        output.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                onSurfaceReady(holder, width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) = onSurfaceGone()
        })
        setContentView(output, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
    }
}

