package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Chronometer
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopCapturePanel.WindowTarget
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Encoder settings shared by the window picker, the active session and MediaFormat. */
internal object CaptureOutput {
    const val FPS = 10

    fun size(view: View): android.util.Size {
        val scale = min(1f, 1280f / max(view.width, view.height))
        fun even(px: Int) = (px * scale).toInt().coerceAtLeast(2) and -2
        return android.util.Size(even(view.width), even(view.height))
    }
}

/** FadCam's grouped quality rows, restricted to what this encoder can produce. */
internal class CaptureDashboard(
    context: Context,
    selectArea: () -> Unit,
    refresh: () -> Unit,
    toggle: () -> Unit,
) : LinearLayout(context), BuiltinDisplayTarget {
    private var phone = GlobalUiScale.mode(context) == DesktopDisplayMode.Android
    private val footer = LinearLayout(context)

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        phone = mode == DesktopDisplayMode.Android
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val stacked = phone && MeasureSpec.getSize(heightMeasureSpec) >= dp(300)
        footer.orientation = if (stacked) VERTICAL else HORIZONTAL
        (status.layoutParams as LayoutParams).apply {
            width = if (stacked) -1 else 0
            weight = if (stacked) 0f else 1f
        }
        (record.layoutParams as LayoutParams).apply {
            width = if (stacked) -1 else -2
            marginStart = if (stacked) 0 else dp(8)
            topMargin = if (stacked) dp(6) else 0
        }
        record.minimumHeight = dp(if (stacked) 56 else 48)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val picker = MaterialAutoCompleteTextView(context).apply {
        inputType = android.text.InputType.TYPE_NULL
        setSingleLine()
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(M3.OnSurface)
        textSize = 15f
    }
    private val refreshButton = BuiltinMaterialActions.icon(context, R.drawable.ic_refresh_24,
        context.getString(R.string.desktop_capture_refresh)).apply { setOnClickListener { refresh() } }
    private val resolution = TextView(context)
    private val record = MaterialButton(context).apply {
        setText(R.string.desktop_capture_start)
        setIconResource(R.drawable.ic_desktop_file_video_24)
        setOnClickListener { toggle() }
    }
    private val clock = Chronometer(context).apply {
        textSize = 20f
        setTextColor(M3.Error)
        visibility = GONE
    }
    val status = TextView(context).apply {
        setTextColor(M3.OnSurfaceVariant)
        textSize = 13f
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    var selected: WindowTarget? = null
        private set

    init {
        orientation = VERTICAL
        setBackgroundColor(M3.Surface)
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
        }
        val heading = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                setText(R.string.desktop_capture_title)
                textSize = 20f
                setTextColor(M3.OnSurface)
            }, LayoutParams(0, -2, 1f))
            addView(refreshButton, LayoutParams(dp(48), dp(48)))
        }
        body.addView(heading)
        body.addView(BuiltinMaterialActions.tonal(context).apply {
            setText(R.string.desktop_capture_area)
            setIconResource(R.drawable.ic_screenshot_24)
            setOnClickListener { selectArea() }
        }, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        body.addView(TextInputLayout(context, null,
            com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = context.getString(R.string.desktop_capture_window)
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            addView(picker, LayoutParams(-1, -2))
        }, LayoutParams(-1, -2).apply { topMargin = dp(16) })
        body.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            background = M3.surface(M3.SurfaceContainer, dp(16))
            addView(quality(R.drawable.ic_fullscreen_24, R.string.capture_resolution, resolution))
            addView(quality(R.drawable.ic_speed_24, R.string.capture_frame_rate, TextView(context).apply {
                text = context.getString(R.string.capture_fps, CaptureOutput.FPS)
            }))
            addView(quality(R.drawable.ic_desktop_file_video_24, R.string.capture_encoding, TextView(context).apply {
                text = "MP4 · H.264"
            }))
        }, LayoutParams(-1, -2).apply { topMargin = dp(16) })
        addView(ScrollView(context).apply { addView(body) }, LayoutParams(-1, 0, 1f))
        addView(footer.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
            addView(clock, LayoutParams(-2, -2).apply { marginEnd = dp(12) })
            addView(status, LayoutParams(0, -2, 1f))
            addView(record, LayoutParams(-2, -2).apply { marginStart = dp(8) })
        }, LayoutParams(-1, -2))
        status.maxLines = 2
        status.ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun quality(icon: Int, title: Int, value: TextView) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(M3.OnSurfaceVariant)
        }, LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        addView(TextView(context).apply {
            setText(title)
            textSize = 15f
            setTextColor(M3.OnSurface)
            DesktopTypography.bind(this, weight = 600)
        }, LayoutParams(0, -2, 1f))
        value.setTextColor(M3.OnSurfaceVariant)
        value.textSize = 13f
        addView(value)
    }

    fun updateTargets(targets: List<WindowTarget>) {
        val titles = targets.map { it.title }
        picker.setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, titles))
        picker.setOnItemClickListener { _, _, position, _ -> choose(targets[position]) }
        choose(targets.firstOrNull { it.id == selected?.id } ?: targets.firstOrNull())
        if (selected == null) status.setText(R.string.desktop_capture_no_window)
        else if (status.text == context.getString(R.string.desktop_capture_no_window)) status.text = ""
    }

    private fun choose(target: WindowTarget?) {
        selected = target
        picker.isEnabled = target != null
        picker.setText(target?.title.orEmpty(), false)
        record.isEnabled = target != null
        resolution.text = target?.let { CaptureOutput.size(it.view).toString() } ?: "—"
    }

    fun recording(active: Boolean) {
        picker.isEnabled = !active && selected != null
        refreshButton.isEnabled = !active
        record.setText(if (active) R.string.desktop_capture_stop else R.string.desktop_capture_start)
        record.setIconResource(if (active) R.drawable.ic_stop_24 else R.drawable.ic_desktop_file_video_24)
        clock.visibility = if (active) VISIBLE else GONE
        if (active) {
            resolution.text = CaptureOutput.size(requireNotNull(selected).view).toString()
            clock.base = SystemClock.elapsedRealtime()
            clock.start()
        } else clock.stop()
    }
}
