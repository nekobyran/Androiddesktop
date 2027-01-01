package io.github.androiddesktop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** 使用同一份排版绘制字形外沿与白色正文，保留换行、双向文字和省略号。 */
internal class DesktopIconLabel(context: Context) : androidx.appcompat.widget.AppCompatTextView(context) {
    init {
        setTextColor(Color.WHITE)
        setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
    }

    override fun onDraw(canvas: Canvas) {
        val lines = layout
        if (lines != null && lines.lineCount > 0 && text.isNotEmpty()) {
            val checkpoint = canvas.save()
            canvas.translate(compoundPaddingLeft.toFloat(), (baseline - lines.getLineBaseline(0)).toFloat())
            val ink = lines.paint
            val oldWidth = ink.strokeWidth
            val oldJoin = ink.strokeJoin
            ink.style = Paint.Style.STROKE
            ink.strokeJoin = Paint.Join.ROUND
            ink.strokeWidth = (textSize * .115f).coerceAtLeast(1.5f)
            ink.color = Color.BLACK
            lines.draw(canvas)
            ink.style = Paint.Style.FILL
            ink.strokeWidth = oldWidth
            ink.strokeJoin = oldJoin
            ink.color = Color.WHITE
            canvas.restoreToCount(checkpoint)
        }
        super.onDraw(canvas)
    }
}
