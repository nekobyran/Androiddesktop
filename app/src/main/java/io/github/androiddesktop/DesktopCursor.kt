package io.github.androiddesktop

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.widget.FrameLayout

enum class CursorStyle(val key: String, val label: String) {
    System("", "跟随系统"),
    Light("light", "浅色"),
    Dark("dark", "深色"),
    Accent("accent", "主题色"),
}

data class DesktopCursor(
    val theme: CursorStyle = CursorStyle.System,
    val size: Int = 24,
    val hideWhenTyping: Boolean = false,
    val hideAfterMs: Int = 0,
) {
    internal fun write(editor: SharedPreferences.Editor) {
        editor.putString("cursor_theme", theme.key)
            .putInt("cursor_size", size.coerceIn(12, 128))
            .putBoolean("cursor_hide_typing", hideWhenTyping)
            .putInt("cursor_hide_after_ms", hideAfterMs.coerceIn(0, 5000))
    }

    companion object {
        internal fun read(prefs: SharedPreferences): DesktopCursor {
            val key = prefs.getString("cursor_theme", "")
            return DesktopCursor(
                CursorStyle.entries.firstOrNull { it.key == key } ?: CursorStyle.System,
                prefs.getInt("cursor_size", 24).coerceIn(12, 128),
                prefs.getBoolean("cursor_hide_typing", false),
                prefs.getInt("cursor_hide_after_ms", 0).coerceIn(0, 5000),
            )
        }
    }
}

internal fun resizePointer(context: Context, left: Boolean, top: Boolean, right: Boolean, bottom: Boolean): PointerIcon? {
    val shape = when {
        left && top || right && bottom -> PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW
        left && bottom || right && top -> PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW
        left || right -> PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW
        top || bottom -> PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
        else -> return null
    }
    return PointerIcon.getSystemIcon(context, shape)
}

internal object CursorArtwork {
    private val arrow = Path().apply {
        moveTo(2f, 1.5f)
        lineTo(2.75f, 19f)
        lineTo(7.2f, 14.6f)
        lineTo(11.2f, 22.5f)
        lineTo(15f, 20.6f)
        lineTo(11f, 13f)
        lineTo(17.8f, 12.9f)
        close()
    }

    fun bitmap(theme: CursorStyle, pixels: Int): Bitmap {
        val output = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val scale = pixels / 24f
        canvas.scale(scale, scale)
        val darkSurface = androidx.core.graphics.ColorUtils.calculateLuminance(Material3Tokens.Surface) < .5
        val light = if (darkSurface) Material3Tokens.OnSurface else Material3Tokens.Surface
        val dark = if (darkSurface) Material3Tokens.Surface else Material3Tokens.OnSurface
        val fill = when (theme) {
            CursorStyle.System -> Material3Tokens.OnSurface
            CursorStyle.Light -> light
            CursorStyle.Dark -> dark
            CursorStyle.Accent -> Material3Tokens.Primary
        }
        val outline = when (theme) {
            CursorStyle.System -> Material3Tokens.Surface
            CursorStyle.Light -> dark
            CursorStyle.Dark -> light
            CursorStyle.Accent -> Material3Tokens.OnPrimary
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeJoin = Paint.Join.ROUND
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = outline
        }
        canvas.drawPath(arrow, paint)
        paint.color = fill
        paint.style = Paint.Style.FILL
        canvas.drawPath(arrow, paint)
        return output
    }
}

/** The root only resolves icons. It never consumes keys, requests pointer capture, or moves the mouse. */
internal class DesktopPointerRoot(context: Context, initial: DesktopCursor) : FrameLayout(context) {
    internal var fileDrop: View.OnDragListener? = null

    override fun dispatchDragEvent(event: android.view.DragEvent): Boolean {
        val payload = event.localState
        if (payload is io.github.androiddesktop.files.DesktopFileDrag ||
            payload is DesktopItemRecord || payload is MobileDrawerDrag) {
            return fileDrop?.onDrag(this, event) == true
        }
        return super.dispatchDragEvent(event)
    }

    private enum class Hidden { Typing, Idle }
    private var reason: Hidden? = null
    private var inside = false
    private var config = initial
    private var custom: PointerIcon? = null
    private var deadline = 0L
    private val scheduler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expire = Runnable {
        if (inside && reason == null && deadline != 0L && SystemClock.uptimeMillis() >= deadline) {
            deadline = 0L
            reason = Hidden.Idle
            refreshIcon()
        }
    }

    fun configure(next: DesktopCursor) {
        val old = config
        if (old == next) return
        config = next
        if (old.theme != next.theme || old.size != next.size) custom = null
        if (reason == Hidden.Typing && !next.hideWhenTyping ||
            reason == Hidden.Idle && old.hideAfterMs != next.hideAfterMs) reason = null
        if (old.hideAfterMs != next.hideAfterMs || old.hideWhenTyping != next.hideWhenTyping) arm()
        refreshIcon()
    }

    private fun refreshIcon() {
        // View.setPointerIcon asks Android to resolve the stationary mouse again.
        pointerIcon = null
    }

    private fun arm() {
        if (deadline != 0L) scheduler.removeCallbacks(expire)
        deadline = 0L
        if (!inside || reason != null || config.hideAfterMs == 0) return
        deadline = SystemClock.uptimeMillis() + config.hideAfterMs
        scheduler.postAtTime(expire, deadline)
    }

    fun key(event: KeyEvent) {
        if (!config.hideWhenTyping || !inside || reason != null || event.action != KeyEvent.ACTION_DOWN ||
            !event.isFromSource(InputDevice.SOURCE_KEYBOARD) || event.isFromSource(InputDevice.SOURCE_GAMEPAD)) return
        reason = Hidden.Typing
        arm()
        refreshIcon()
    }

    fun motion(event: MotionEvent) {
        if (event.isFromSource(InputDevice.SOURCE_STYLUS)) {
            leave()
            return
        }
        if (!mouse(event, event.actionIndex)) return
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_CANCEL -> leave()
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_UP, MotionEvent.ACTION_SCROLL -> {
                inside = true
                if (reason != null) {
                    reason = null
                    refreshIcon()
                }
                arm()
            }
        }
    }

    private fun mouse(event: MotionEvent, index: Int): Boolean =
        event.isFromSource(InputDevice.SOURCE_MOUSE) && event.getToolType(index) == MotionEvent.TOOL_TYPE_MOUSE

    private fun leave() {
        inside = false
        arm()
        if (reason != null) {
            reason = null
            refreshIcon()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) leave()
    }

    override fun onDetachedFromWindow() {
        leave()
        super.onDetachedFromWindow()
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        if (!mouse(event, pointerIndex)) return super.onResolvePointerIcon(event, pointerIndex)
        if (reason != null) return PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        val childIcon = super.onResolvePointerIcon(event, pointerIndex)
        if (childIcon != null && childIcon != PointerIcon.getSystemIcon(context, PointerIcon.TYPE_ARROW)) return childIcon
        if (config.theme == CursorStyle.System && config.size == 24) return childIcon
        val size = config.size
        return custom ?: PointerIcon.create(CursorArtwork.bitmap(config.theme, size), size / 12f, size / 16f)
            .also { custom = it }
    }
}
