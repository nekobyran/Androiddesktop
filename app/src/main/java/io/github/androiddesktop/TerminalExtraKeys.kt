package io.github.androiddesktop

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import org.json.JSONArray
import org.json.JSONObject

/** Reads the default two-row Termux layout from its MIT-licensed property value. */
internal class TerminalExtraKeys(
    context: Context,
    private val press: (String) -> Unit,
    private val modifierFocus: (Boolean) -> Unit,
) : LinearLayout(context) {
    private val modifiers = mutableMapOf<String, MaterialButton>()
    private val arrows = mapOf("LEFT" to "←", "RIGHT" to "→", "UP" to "↑", "DOWN" to "↓")
    private val captions = arrows + mapOf("TAB" to "↹", "-" to "―")
    // Keep the terminal dark, even with a light desktop palette.
    private val darkTheme = ColorUtils.calculateLuminance(Material3Tokens.Surface) < 0.5
    val surfaceColor = if (darkTheme) Material3Tokens.SurfaceContainerLowest else Material3Tokens.OnSurface
    private val labelColor = if (darkTheme) Material3Tokens.OnSurface else Material3Tokens.Surface
    private val state = arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf())
    private val colors = ColorStateList(state, intArrayOf(Material3Tokens.OnPrimary, labelColor))
    private val keyBackgroundColors = ColorStateList(state, intArrayOf(Material3Tokens.Primary, Color.TRANSPARENT))
    private val pressColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(labelColor, 48))

    init {
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        val rows = JSONArray(context.assets.open("termux-extra-keys.txt").bufferedReader().use { it.readText() })
        repeat(rows.length()) { index ->
            val keys = rows.getJSONArray(index)
            val row = LinearLayout(context)
            repeat(keys.length()) { col ->
                val item = keys.get(col)
                val button = if (item is JSONObject) {
                    key(item.getString("key"), item.getString("popup"))
                } else key(item as String)
                row.addView(button, LayoutParams(0, -1, 1f))
            }
            addView(row, LayoutParams(-1, 0, 1f))
        }
    }

    private fun key(name: String, alternate: String? = null) =
        MaterialButton(context, null, android.R.attr.buttonBarButtonStyle).apply {
            text = captions[name] ?: name
            contentDescription = name
            setAllCaps(true)
            maxLines = 1
            setTextColor(colors)
            setPadding(0, 0, 0, 0)
            minWidth = 0
            minHeight = 0
            insetTop = 0
            insetBottom = 0
            backgroundTintList = keyBackgroundColors
            rippleColor = pressColor
            if (name == "CTRL" || name == "ALT") {
                modifiers[name] = this
                setOnClickListener {
                    isSelected = !isSelected
                    modifierFocus(hasModifier)
                }
            } else {
                setOnClickListener { press(name) }
                if (alternate != null) {
                    setOnLongClickListener { press(alternate); true }
                    swipeAlternate(alternate)
                }
                if (name in arrows || name == "PGUP" || name == "PGDN") repeatKey(name)
            }
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun MaterialButton.swipeAlternate(alternate: String) {
        val normal = text
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (isPressed) {
                    text = if (event.y < 0) alternate else normal
                    if (event.y < 0) cancelLongPress()
                    return@setOnTouchListener true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val choose = text == alternate
                    text = normal
                    if (choose && event.actionMasked == MotionEvent.ACTION_UP) {
                        isPressed = false
                        performLongClick()
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun MaterialButton.repeatKey(name: String) {
        val repeat = object : Runnable {
            override fun run() {
                if (!isPressed || !isShown) return
                press(name)
                postDelayed(this, 80)
            }
        }
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(repeat)
            }
            false
        }
    }

    val hasModifier get() = modifiers.values.any { it.isSelected }

    fun modified(bytes: ByteArray): ByteArray {
        if (!hasModifier || bytes.isEmpty()) return bytes
        val ctrl = modifiers.getValue("CTRL").isSelected
        val alt = modifiers.getValue("ALT").isSelected
        clearModifiers()
        val first = bytes[0].toInt()
        val result = if (ctrl && (first in 64..95 || first in 97..122 || first == 32)) {
            bytes.copyOf().also { it[0] = (first and 31).toByte() }
        } else bytes
        return if (alt) byteArrayOf(27) + result else result
    }

    fun clearModifiers() {
        if (!hasModifier) return
        modifiers.values.forEach { it.isSelected = false }
        modifierFocus(false)
    }
}
