package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Native View inspection and input for windows owned by this process. Call on the UI thread. */
object DesktopWindowAutomation {
    private const val MAX_NODES = 400
    private const val MAX_DEPTH = 18
    private const val MAX_TEXT = 500

    /**
     * Draws only a View owned by this process. This path deliberately does not use
     * WindowManager, MediaProjection or Display 0, so it remains available while the
     * host Activity is stopped and never reads pixels outside this app's window.
     */
    fun captureLocal(view: View, done: (Bitmap?) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { captureLocal(view, done) }
            return
        }
        var completed = false
        fun finish(bitmap: Bitmap?) {
            if (completed) {
                bitmap?.recycle()
                return
            }
            completed = true
            done(bitmap)
        }
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
            finish(null)
            return
        }
        val bitmap = try {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unable to allocate local capture bitmap", error)
            finish(null)
            return
        } catch (error: OutOfMemoryError) {
            Log.w(TAG, "Local capture bitmap exceeds available memory", error)
            finish(null)
            return
        }
        var drawn = false
        try {
            view.draw(Canvas(bitmap))
            drawn = true
        } catch (error: RuntimeException) {
            Log.w(TAG, "Unable to draw application-owned View", error)
        } catch (error: OutOfMemoryError) {
            Log.w(TAG, "Local capture drawing exceeded available memory", error)
        }
        if (!drawn) {
            bitmap.recycle()
            finish(null)
        } else {
            finish(bitmap)
        }
    }

    private const val TAG = "DesktopWindowAutomation"

    /** Bounds are local to [view]; supplied state describes the owner's window lifecycle. */
    fun observe(view: View, state: JSONObject): ShellCommandResult {
        val started = SystemClock.elapsedRealtimeNanos()
        val result = try {
            val nodes = JSONArray()
            var truncated = false
            fun visit(node: View, parent: Int, depth: Int, ancestorVisible: Boolean) {
                // Activity stop clears isShown for the whole window, but this app-owned
                // View tree remains valid and must stay observable while backgrounded.
                if (nodes.length() >= MAX_NODES || depth > MAX_DEPTH) {
                    truncated = true
                    return
                }
                val effectivelyVisible = ancestorVisible && node.visibility == View.VISIBLE
                val rect = Rect(0, 0, node.width, node.height)
                if (node !== view && view is ViewGroup) view.offsetDescendantRectToMyCoords(node, rect)
                val password = isPassword(node)
                val item = JSONObject()
                    .put("index", nodes.length())
                    .put("parent", parent)
                    .put("class", node.javaClass.name)
                    .put("bounds", JSONObject().put("left", rect.left).put("top", rect.top)
                        .put("right", rect.right).put("bottom", rect.bottom))
                    .put("visible", effectivelyVisible && node.width > 0 && node.height > 0)
                    .put("shown", node.isShown)
                    .put("visibility", when (node.visibility) { View.VISIBLE -> "visible"; View.INVISIBLE -> "invisible"; else -> "gone" })
                    .put("enabled", node.isEnabled)
                    .put("clickable", node.isClickable)
                    .put("focusable", node.isFocusable)
                    .put("focused", node.isFocused)
                    .put("password", password)
                if (node.id != View.NO_ID) {
                    val id = runCatching { node.resources.getResourceName(node.id) }.getOrNull()
                    if (id != null) item.put("id", id)
                }
                if (node is SurfaceView) item.put("surface", "external pixels and descendants are not available through this View tree")
                if (!password) {
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                        ?.let { item.put("description", it.take(MAX_TEXT)) }
                    if (node is TextView) {
                        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { item.put("text", it.take(MAX_TEXT)) }
                        node.hint?.toString()?.takeIf { it.isNotBlank() }?.let { item.put("hint", it.take(MAX_TEXT)) }
                    }
                }
                val index = nodes.length()
                nodes.put(item)
                if (node is ViewGroup) {
                    for (i in 0 until node.childCount) {
                        if (nodes.length() >= MAX_NODES) { truncated = true; break }
                        visit(node.getChildAt(i), index, depth + 1, effectivelyVisible)
                    }
                }
            }
            visit(view, -1, 0, true)
            ShellCommandResult(true, JSONObject().put("state", state).put("coordinate_space", "view_local")
                .put("nodes", nodes).put("truncated", truncated).toString())
        } catch (error: RuntimeException) {
            Log.w(TAG, "View observation failed", error)
            WindowAutomationMetrics.record("observe", elapsedMsSince(started))
            throw error
        }
        val elapsed = elapsedMsSince(started)
        WindowAutomationMetrics.record("observe", elapsed)
        return withElapsed(result, elapsed)
    }

    /** Coordinates are in the window content space. The owner is not focused or restored here. */
    fun interact(frame: BorderlessDesktopWindow, action: String, args: JSONObject): ShellCommandResult {
        val operation = action.lowercase()
        val started = SystemClock.elapsedRealtimeNanos()
        val result = try {
            when (operation) {
                "text" -> inputText(frame, args.optString("text"))
                "key" -> key(frame, args.optString("key"))
                "tap", "swipe" -> touch(frame, operation, args)
                else -> ShellCommandResult(false, "错误：不支持窗口操作 $action")
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "View interaction failed", error)
            WindowAutomationMetrics.record(operation, elapsedMsSince(started))
            throw error
        }
        val elapsed = elapsedMsSince(started)
        WindowAutomationMetrics.record(operation, elapsed)
        return withElapsed(result, elapsed)
    }

    private fun elapsedMsSince(startNanos: Long): Double =
        (SystemClock.elapsedRealtimeNanos() - startNanos) / 1_000_000.0

    /** 把耗时并入 JSON 结果；失败的纯文本结果保持原样，只记录样本。 */
    private fun withElapsed(result: ShellCommandResult, elapsedMs: Double): ShellCommandResult {
        val json = runCatching { JSONObject(result.output) }.getOrNull() ?: return result
        json.put("elapsed_ms", kotlin.math.round(elapsedMs * 100.0) / 100.0)
        return result.copy(output = json.toString())
    }

    private fun isPassword(view: View): Boolean = view is TextView &&
        (view.transformationMethod is PasswordTransformationMethod || isPasswordInput(view.inputType))

    private fun isPasswordInput(type: Int): Boolean {
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun inputText(frame: BorderlessDesktopWindow, text: String): ShellCommandResult {
        val target = frame.findFocus() ?: return ShellCommandResult(false, "错误：窗口内没有已聚焦的输入控件")
        if (isPassword(target)) return ShellCommandResult(false, "错误：不能向密码字段输入")
        val editor = EditorInfo()
        val connection = target.onCreateInputConnection(editor)
            ?: return ShellCommandResult(false, "错误：已聚焦控件不提供输入接口")
        if (isPasswordInput(editor.inputType)) return ShellCommandResult(false, "错误：不能向密码字段输入")
        val accepted = connection.commitText(text, 1)
        return ShellCommandResult(accepted, JSONObject().put("dispatched", true).put("accepted", accepted).toString())
    }

    private fun key(frame: BorderlessDesktopWindow, rawKey: String): ShellCommandResult {
        val target = frame.findFocus() ?: return ShellCommandResult(false, "错误：窗口内没有已聚焦控件")
        if (isPassword(target)) return ShellCommandResult(false, "错误：不能向密码字段发送按键")
        val normalized = rawKey.uppercase().let { if (it.startsWith("KEYCODE_")) it else "KEYCODE_$it" }
        val code = rawKey.toIntOrNull() ?: KeyEvent.keyCodeFromString(normalized)
        if (code == KeyEvent.KEYCODE_UNKNOWN) return ShellCommandResult(false, "错误：未知按键 $rawKey")
        val now = SystemClock.uptimeMillis()
        val down = target.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        val up = target.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        return ShellCommandResult(down || up, JSONObject().put("dispatched", true)
            .put("down_handled", down).put("up_handled", up).toString())
    }

    fun tapScreenshot(
        frame: BorderlessDesktopWindow,
        embedded: EmbeddedAppSurfaceView?,
        displayCapture: Boolean,
        args: JSONObject,
        done: (ShellCommandResult) -> Unit,
    ) {
        val display = embedded?.automationDisplaySize()
        if (embedded != null && display == null) {
            return done(ShellCommandResult(false, "窗口显示会话不可用"))
        }
        val width = if (displayCapture) display!!.width else frame.width
        val height = if (displayCapture) display!!.height else frame.height
        if (args.optInt("screenshot_width") != width || args.optInt("screenshot_height") != height) {
            return done(ShellCommandResult(false, "窗口尺寸已变化，请重新截图"))
        }
        val x = args.getInt("x")
        val y = args.getInt("y")
        if (embedded == null) {
            val origin = frame.contentPointToLocal(0, 0)
            val content = frame.getChildAt(0)
            if (x < origin.x || y < origin.y || x >= content.right - content.paddingRight ||
                y >= content.bottom - content.paddingBottom) {
                return done(ShellCommandResult(false, "点击位置不在窗口内容区"))
            }
            val point = JSONObject().put("x", x - origin.x.toInt()).put("y", y - origin.y.toInt())
            return done(interact(frame, "tap", point))
        }
        val point = JSONObject().put("coordinate_space", "display")
        if (displayCapture) {
            point.put("x", x).put("y", y)
        } else {
            // Match the destination rectangle used by NiriWindowMotion.captureLiveSnapshot.
            val window = IntArray(2).also(frame::getLocationInWindow)
            val surface = IntArray(2).also(embedded::getLocationInWindow)
            val localX = x - (surface[0] - window[0])
            val localY = y - (surface[1] - window[1])
            if (localX !in 0 until embedded.width || localY !in 0 until embedded.height) {
                return done(ShellCommandResult(false, "点击位置不在应用画面内"))
            }
            point.put("x", localX.toLong() * display!!.width / embedded.width)
                .put("y", localY.toLong() * display.height / embedded.height)
        }
        embedded.performAutomation("tap", point, done)
    }

    private fun touch(frame: BorderlessDesktopWindow, action: String, args: JSONObject): ShellCommandResult {
        if (!args.has("x") || !args.has("y")) return ShellCommandResult(false, "错误：需要内容坐标 x 和 y")
        if (action == "swipe" && (!args.has("end_x") || !args.has("end_y"))) {
            return ShellCommandResult(false, "错误：滑动需要 end_x 和 end_y")
        }
        // The first child is BorderlessDesktopWindow's contentHost. Dispatching via frame itself
        // calls its onFocusRequested callback even for background windows.
        val content = frame.getChildAt(0) as? ViewGroup ?: return ShellCommandResult(false, "错误：窗口内容不可用")
        val start = frame.contentPointToLocal(args.optInt("x"), args.optInt("y"))
        val end = if (action == "tap") start else frame.contentPointToLocal(args.optInt("end_x"), args.optInt("end_y"))
        val sx = start.x - content.left
        val sy = start.y - content.top
        val ex = end.x - content.left
        val ey = end.y - content.top
        if (sx < 0 || sy < 0 || sx >= content.width || sy >= content.height ||
            ex < 0 || ey < 0 || ex >= content.width || ey >= content.height) {
            return ShellCommandResult(false, "错误：坐标超出窗口内容")
        }
        val duration = if (action == "tap") 40L else args.optLong("duration_ms", 300L).coerceIn(1L, 2000L)
        val endTime = SystemClock.uptimeMillis()
        val downTime = (endTime - duration).coerceAtLeast(0L)
        fun dispatch(kind: Int, time: Long, x: Float, y: Float): Boolean {
            val event = MotionEvent.obtain(downTime, time, kind, x, y, 0)
            return try { content.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        val down = dispatch(MotionEvent.ACTION_DOWN, downTime, sx, sy)
        var moves = 0
        if (action == "swipe") {
            for (step in 1..8) {
                val fraction = step / 9f
                if (dispatch(MotionEvent.ACTION_MOVE, downTime + (duration * fraction).toLong(),
                        sx + (ex - sx) * fraction, sy + (ey - sy) * fraction)) moves++
            }
        }
        val up = dispatch(MotionEvent.ACTION_UP, endTime, ex, ey)
        val result = JSONObject().put("dispatched", true).put("down_handled", down).put("up_handled", up)
        if (action == "swipe") result.put("moves_handled", moves).put("timing", "simulated timestamps; dispatched immediately")
        return ShellCommandResult(down || up || moves > 0, result.toString())
    }
}
