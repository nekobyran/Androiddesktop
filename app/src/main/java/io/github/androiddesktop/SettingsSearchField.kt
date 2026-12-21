package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import kotlin.math.roundToInt

/** Nyxuri NexusSearchBar. The input, padding and clear button share one focus boundary. */
internal class SettingsSearchField(
    context: Context,
    private val filter: (String) -> Unit,
    private val move: (Int) -> Boolean,
    private val submit: () -> Boolean,
) : LinearLayout(context) {
    private val curves = SettingsCurves.load(context)
    private val fill = SettingsStateSurface(context, capsule = true).apply { cornerRadius = Float.MAX_VALUE }
    private var hoveredInside = false
    private var touching = false
    private var fade: ValueAnimator? = null
    private val leading = ImageView(context).apply {
        setImageResource(R.drawable.ic_search_24)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val input = TextInputEditText(context).apply {
        setSingleLine()
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        textSize = 16f
        includeFontPadding = false
        background = null
        minimumHeight = 0
        setPadding(0, dp(16), 0, dp(16))
    }
    val clear = ImageView(context).apply {
        setImageResource(R.drawable.ic_close_24)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = Material3Tokens.ripple(Color.TRANSPARENT, dp(18))
        visibility = INVISIBLE
        isEnabled = false
        alpha = 0f
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill
        setPaddingRelative(dp(20), 0, dp(12), 0)
        val glyph = (21.6f * resources.displayMetrics.density).roundToInt()
        addView(leading, LayoutParams(glyph, glyph))
        addView(input, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        addView(clear, LayoutParams(dp(36), dp(36)))
        refresh()
        setOnClickListener { focusInput() }
        clear.setOnClickListener {
            input.text?.clear()
            focusInput()
        }
        input.setOnFocusChangeListener { _, _ -> updateInteraction() }
        input.doAfterTextChanged {
            val shown = !it.isNullOrEmpty()
            if (shown != clear.isEnabled) showClear(shown)
            filter(it?.toString().orEmpty())
        }
        input.setOnEditorActionListener { _, action, event ->
            (action == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER ||
                event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) && submit()
        }
        input.setOnKeyListener { _, code, event ->
            if (!event.hasNoModifiers() || input.text.isNullOrBlank()) return@setOnKeyListener false
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                    event.action == KeyEvent.ACTION_UP || move(if (code == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && submit()
                else -> false
            }
        }
    }

    fun refresh() {
        input.hint = context.desktopText("搜索设置")
        input.contentDescription = input.hint
        clear.contentDescription = context.desktopText("清除搜索")
        input.setTextColor(Material3Tokens.OnSurface)
        input.setHintTextColor(Material3Tokens.OnSurfaceVariant)
        input.highlightColor = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 102)
        leading.imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
        clear.imageTintList = leading.imageTintList
        fill.setColor(Material3Tokens.SurfaceContainerLowest)
    }

    private fun focusInput() {
        input.requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        hoveredInside = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        updateInteraction()
        return super.dispatchHoverEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        touching = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> true
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> false
            MotionEvent.ACTION_MOVE -> touching && event.x >= 0 && event.y >= 0 && event.x < width && event.y < height
            else -> touching
        }
        updateInteraction()
        return super.dispatchTouchEvent(event)
    }

    private fun updateInteraction() {
        val next = when {
            input.hasFocus() || !isEnabled -> 0f
            touching -> 0.10f
            hoveredInside -> 0.08f
            else -> 0f
        }
        fill.interact(next, Float.MAX_VALUE)
    }

    private fun showClear(shown: Boolean) {
        fade?.cancel()
        clear.isEnabled = shown
        clear.visibility = VISIBLE
        val from = clear.alpha
        val end = if (shown) 1f else 0f
        if (AppMotion.reducedMotion(context) || from == end) {
            clear.alpha = end
            if (!shown) clear.visibility = INVISIBLE
        } else {
            fade = curves.fastEffects.animate { progress ->
                clear.alpha = (from + (end - from) * progress).toFloat()
                if (!shown && progress == 1.0) clear.visibility = INVISIBLE
            }
        }
    }

    override fun onDetachedFromWindow() {
        fill.resetInteraction()
        fade?.end()
        hoveredInside = false
        touching = false
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
