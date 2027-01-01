package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.widget.FrameLayout

/** The outer surface covers both system bars. Only its children obey the safe rectangle. */
internal class HostedAppSurface(context: Context) : FrameLayout(context) {
    override fun dispatchDraw(canvas: Canvas) {
        if (paddingTop != 0 || paddingBottom != 0 || paddingLeft != 0 || paddingRight != 0) {
            val panel = getChildAt(0)
            val paint = panel?.background
            if (paint != null && paint.alpha != 0 && !paint.bounds.isEmpty) {
                val save = canvas.save()
                @Suppress("DEPRECATION")
                canvas.clipRect(panel.left.toFloat(), panel.top.toFloat(), panel.right.toFloat(),
                    panel.bottom.toFloat(), android.graphics.Region.Op.DIFFERENCE)
                canvas.scale(width.toFloat() / paint.bounds.width(), height.toFloat() / paint.bounds.height())
                paint.draw(canvas)
                canvas.restoreToCount(save)
            }
        }
        super.dispatchDraw(canvas)
    }
}
