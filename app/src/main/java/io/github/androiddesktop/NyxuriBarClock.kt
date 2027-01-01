package io.github.androiddesktop

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Horizontal ClockContent. The glyph strips stay laid out while the changed digits scroll. */
internal class NyxuriBarClock(context: Context) : LinearLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private val fontPx = (dp(22) * resources.configuration.fontScale).coerceIn(dp(16).toFloat(), dp(26).toFloat())
    private val pitch = fontPx.roundToInt() + dp(2)
    private val inverse = MaterialColors.getColor(context,
        com.google.android.material.R.attr.colorPrimaryInverse, Material3Tokens.OnPrimaryContainer)
    private val face = if (Build.VERSION.SDK_INT >= 26) {
        Typeface.Builder(context.assets, "fonts/GoogleSansFlex.ttf")
            .setFontVariationSettings("'wght' 900, 'wdth' 85, 'opsz' 18, 'GRAD' 0, 'ROND' 25, 'slnt' 0")
            .setWeight(900).build()
    } else DesktopTypography.face(context, "Google Sans Flex", 900)
    private val calendar = Calendar.getInstance()
    private val date = TextView(context).apply {
        DesktopTypography.bind(this, DesktopFontRole.Ui, 700)
        textSize = 12f
        includeFontPadding = false
        setTextColor(Material3Tokens.Primary)
        setSingleLine()
    }
    private val divider = View(context).apply {
        background = DesktopCapsuleControls.capsuleDrawable(Material3Tokens.OutlineVariant, dp(14))
    }

    private fun glyph(value: String, tint: Int) = TextView(context).apply {
        typeface = face
        text = value
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx)
        setTextColor(tint)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private inner class Digit(id: String, yOffset: Int, angle: Float, tint: Int) : FrameLayout(this@NyxuriBarClock.context) {
        private val strip = glyph("0\n1\n2\n3\n4\n5\n6\n7\n8\n9", tint)
        private var current = -1
        init {
            tag = "topbar-digit-$id"
            rotation = angle
            translationY = dp(yOffset).toFloat()
            val fm = strip.paint.fontMetricsInt
            val advance = fm.descent - fm.ascent
            strip.setLineSpacing((pitch - advance).toFloat(), 1f)
            val span = ceil(('0'..'9').maxOf { strip.paint.measureText(it.toString()) }).toInt()
            addView(strip, FrameLayout.LayoutParams(span, pitch * 10, Gravity.TOP))
        }

        fun show(number: Int, moving: Boolean) {
            if (current == number) return
            val target = -number * pitch.toFloat()
            strip.animate().cancel()
            if (current < 0 || !moving) strip.translationY = target
            else strip.animate().translationY(target).setDuration(NyxuriBarMotion.FAST_MS)
                .setInterpolator(NyxuriBarMotion.fast).start()
            current = number
        }
    }

    private val digits = listOf(
        Digit("h0", -2, -3f, inverse), Digit("h1", 1, 3f, Material3Tokens.Primary),
        Digit("m0", -1, -2f, inverse), Digit("m1", 1, 2f, Material3Tokens.Primary),
        Digit("s0", -1, -2f, inverse), Digit("s1", 1, 2f, Material3Tokens.Primary),
    )
    private val secondsSeparator = glyph(":", Material3Tokens.Primary)
    private val period = glyph("A", inverse).apply {
        rotation = -2f
        translationY = -dp(2).toFloat()
    }
    private val periodM = glyph("M", Material3Tokens.Primary).apply {
        translationX = dp(1).toFloat()
        rotation = 2f
        translationY = dp(1).toFloat()
    }
    private var compact = false
    private var showDate = false
    private var showSeconds = false
    private var lastTick = Long.MIN_VALUE
    private var lastDay = -1
    private var twelveHour = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        layoutDirection = LAYOUT_DIRECTION_LTR
        // Each translated ten-line strip must stop at its own rotated one-digit viewport.
        clipChildren = true
        fun part(view: View, before: Int = 0) {
            addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, pitch).apply { leftMargin = dp(before) })
        }
        part(date)
        addView(divider, LayoutParams(dp(2), dp(14)).apply { setMargins(dp(13), 0, dp(13), 0) })
        part(digits[0])
        part(digits[1], -1)
        part(glyph(":", Material3Tokens.Primary), 5)
        part(digits[2], 5)
        part(digits[3], 1)
        part(secondsSeparator, 5)
        part(digits[4], 5)
        part(digits[5], 1)
        part(period, 6)
        part(periodM)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        AppMotion.installPressFeedback(this)
    }

    fun configure(narrow: Boolean, config: DesktopCustomization) {
        val nextDate = !narrow && config.finderShowDate
        val nextSeconds = !narrow && config.finderShowSeconds
        if (lastTick != Long.MIN_VALUE && compact == narrow && nextDate == showDate && nextSeconds == showSeconds) return
        compact = narrow
        showDate = nextDate
        showSeconds = nextSeconds
        twelveHour = !DesktopClockFormat.uses24Hour(context)
        date.visibility = if (showDate) VISIBLE else GONE
        divider.visibility = date.visibility
        secondsSeparator.visibility = if (showSeconds) VISIBLE else GONE
        digits[4].visibility = secondsSeparator.visibility
        digits[5].visibility = secondsSeparator.visibility
        period.visibility = if (twelveHour) VISIBLE else GONE
        periodM.visibility = period.visibility
        lastTick = Long.MIN_VALUE
        lastDay = -1
        tick(System.currentTimeMillis())
    }

    fun tick(now: Long) {
        val tick = now / if (showSeconds) 1000L else 60000L
        if (lastTick == tick) return
        val moving = lastTick != Long.MIN_VALUE && isShown && isLaidOut && !AppMotion.reducedMotion(context)
        lastTick = tick
        calendar.timeZone = java.util.TimeZone.getDefault()
        calendar.timeInMillis = now
        val hour = calendar[Calendar.HOUR_OF_DAY]
        val minute = calendar[Calendar.MINUTE]
        val second = calendar[Calendar.SECOND]
        val displayedHour = if (twelveHour) (hour + 11) % 12 + 1 else hour
        digits[0].show(displayedHour / 10, moving)
        digits[1].show(displayedHour % 10, moving)
        digits[2].show(minute / 10, moving)
        digits[3].show(minute % 10, moving)
        if (showSeconds) {
            digits[4].show(second / 10, moving)
            digits[5].show(second % 10, moving)
        }
        if (twelveHour) {
            val lead = if (hour < 12) "A" else "P"
            if (period.text != lead) period.text = lead
        }
        if (showDate && lastDay != calendar[Calendar.DAY_OF_YEAR]) {
            lastDay = calendar[Calendar.DAY_OF_YEAR]
            val locale = resources.configuration.locales[0]
            val pattern = if (locale.language == "zh") "MM月dd日EEE" else "EEE dd MMM"
            date.text = java.text.SimpleDateFormat(pattern, locale).format(calendar.time)
        }
        val time = if (showSeconds) DesktopClockFormat.timeWithSeconds(context, now) else DesktopClockFormat.time(context, now)
        contentDescription = if (showDate) "${date.text} $time" else time
    }

    fun preferredWidth(): Int {
        measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        return maxOf(dp(144), measuredWidth + dp(30))
    }
}
