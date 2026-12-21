package io.github.androiddesktop.media

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RotateDrawable
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ProgressBar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R

/** Stays inside one managed editor window. The inline status survives dismissal and resizing. */
internal class VideoExportOverlay(context: Context, cancel: () -> Unit) : FrameLayout(context) {
    private val screen = LayoutInflater.from(context).inflate(R.layout.export_screen, this, false) as FrameLayout
    private val card = screen.getChildAt(0) as MaterialCardView
    private val ring = screen.findViewById<ProgressBar>(R.id.exportProgressBar)
    private val percent = screen.findViewById<TextView>(R.id.tvExportPercentage)
    private val message = screen.findViewById<TextView>(R.id.tvExportMessage)
    private var minimized = false

    init {
        visibility = GONE
        addView(screen)
        screen.visibility = VISIBLE
        screen.contentDescription = context.getString(R.string.video_editor_export_background)
        screen.setOnClickListener {
            minimized = true
            visibility = GONE
        }
        card.isClickable = true
        card.strokeColor = M3.OutlineVariant
        card.setCardBackgroundColor(M3.SurfaceContainerHigh)
        val body = card.getChildAt(0) as LinearLayout
        (body.getChildAt(0) as TextView).setTextColor(M3.OnSurface)
        message.setTextColor(M3.Outline)
        percent.setTextColor(M3.Primary)
        val layers = ring.progressDrawable.mutate() as LayerDrawable
        val sweep = layers.findDrawableByLayerId(android.R.id.progress) as RotateDrawable
        (sweep.drawable as GradientDrawable).colors = intArrayOf(context.getColor(R.color.colorPrimaryVariant), M3.Primary)
        screen.findViewById<MaterialButton>(R.id.btnCancelExport).apply {
            setTextColor(M3.OnSurface)
            backgroundTintList = ColorStateList.valueOf(M3.SurfaceContainerHighest)
            setOnClickListener { cancel() }
        }
    }

    fun show(w: Int, h: Int) {
        minimized = false
        fitWindow(w, h)
    }

    fun fitWindow(w: Int, h: Int) {
        card.measure(MeasureSpec.makeMeasureSpec(mediaDp(320), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        visibility = if (!minimized && w >= mediaDp(352) && h >= card.measuredHeight + mediaDp(32)) VISIBLE else GONE
    }

    fun update(value: Int) {
        val queued = value < 0
        message.setText(if (queued) R.string.video_editor_waiting else R.string.video_editor_export_background)
        ring.isIndeterminate = queued
        percent.visibility = if (queued) INVISIBLE else VISIBLE
        if (!queued) {
            percent.text = context.getString(R.string.video_editor_export_percent, value)
            ring.progress = value
        }
    }
}
