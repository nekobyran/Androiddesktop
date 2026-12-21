package io.github.androiddesktop.media

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.CircularProgressIndicator
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R

/** Stays inside one managed editor window. The inline status survives dismissal and resizing. */
internal class VideoExportOverlay(context: Context, cancel: () -> Unit) : FrameLayout(context) {
    private val card = MaterialCardView(context)
    private val ring = CircularProgressIndicator(context)
    private val percent = label(18, M3.Primary)
    private val message = label(14, M3.Outline)
    private var minimized = false

    init {
        visibility = GONE
        setBackgroundColor(ColorUtils.setAlphaComponent(context.getColor(android.R.color.black), 179))
        contentDescription = context.getString(R.string.video_editor_export_background)
        isFocusable = true
        setOnClickListener {
            minimized = true
            visibility = GONE
        }
        card.apply {
            radius = mediaDp(28).toFloat()
            strokeWidth = mediaDp(1)
            strokeColor = M3.OutlineVariant
            cardElevation = mediaDp(16).toFloat()
            setCardBackgroundColor(M3.SurfaceContainerHigh)
            isClickable = true
        }
        addView(card, LayoutParams(mediaDp(320), -2, Gravity.CENTER))
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = mediaDp(32)
            setPadding(pad, pad, pad, pad)
        }
        card.addView(body, LayoutParams(-1, -2))
        body.addView(label(20, M3.OnSurface).apply {
            setText(R.string.video_editor_export_title)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        body.addView(message, LinearLayout.LayoutParams(-1, -2).apply { topMargin = mediaDp(8) })
        val meter = FrameLayout(context)
        ring.apply {
            indicatorInset = 0
            trackThickness = mediaDp(8)
            indicatorSize = mediaDp(69)
            setIndicatorColor(M3.Primary)
            trackColor = ColorUtils.setAlphaComponent(M3.Primary, 51)
            max = 100
        }
        meter.addView(ring, LayoutParams(-2, -2, Gravity.CENTER))
        percent.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        meter.addView(percent, LayoutParams(-1, -1))
        body.addView(meter, LinearLayout.LayoutParams(mediaDp(80), mediaDp(80)).apply { topMargin = mediaDp(24) })
        val action = LayoutInflater.from(context).inflate(R.layout.builtin_button_tonal, body, false) as MaterialButton
        action.apply {
            setText(R.string.video_editor_cancel)
            setTextColor(M3.OnSurface)
            backgroundTintList = ColorStateList.valueOf(M3.SurfaceContainerHighest)
            cornerRadius = mediaDp(22)
            insetTop = 0
            insetBottom = 0
            strokeWidth = 0
            setOnClickListener { cancel() }
        }
        body.addView(action, LinearLayout.LayoutParams(mediaDp(160), mediaDp(44)).apply { topMargin = mediaDp(28) })
    }

    private fun label(size: Int, color: Int) = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = size.toFloat()
        setTextColor(color)
        includeFontPadding = false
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
            ring.setProgressCompat(value, false)
        }
    }
}
