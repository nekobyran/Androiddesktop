package io.github.androiddesktop

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** One visible operation per turn. All View work belongs to the main looper. */
internal class HegimiOperationOverlay(private val workspace: NekoAgentWorkspace) {
    companion object {
        fun dispatch(root: FrameLayout, event: android.view.MotionEvent): Boolean {
            for (index in root.childCount - 1 downTo 0) {
                val layer = root.getChildAt(index) as? Layer ?: continue
                if (!layer.isShown) continue
                val local = android.view.MotionEvent.obtain(event)
                try {
                    val origin = IntArray(2)
                    layer.getLocationInWindow(origin)
                    local.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                    layer.dispatchTouchEvent(local)
                } finally {
                    local.recycle()
                }
                return true
            }
            return false
        }

        const val ID = "official-operation-overlay"
        val tools = setOf(HegimiBrowserTools.NAME, "window_tap", "window_focus", "window_close", "window_maximize",
            "window_minimize", "window_screenshot", "computer_action", "browser_action", "web_app_action")
    }

    private val main = Handler(Looper.getMainLooper())
    private val layers = mutableMapOf<String, Layer>()

    fun before(session: String, args: JSONObject, current: () -> Boolean, intervene: () -> Unit, cancel: () -> Unit): Boolean {
        val permitted = CompletableFuture<Boolean>()
        main.post {
            if (!current() || permitted.isDone) {
                permitted.complete(false)
                return@post
            }
            val root = workspace.operationRoot()
            if (root == null || !root.isShown || !workspace.desktopStarted()) {
                permitted.complete(true)
                return@post
            }
            val id = args.optInt("window_id", 0)
            val target = workspace.operationTarget(id)
            if (id > 0 && target?.isShown != true) {
                permitted.complete(true)
                return@post
            }
            if ((0 until root.childCount).any { root.getChildAt(it) is Layer && root.getChildAt(it) !== layers[session] }) {
                permitted.complete(false)
                return@post
            }
            val layer = layers.getOrPut(session) {
                Layer(root, intervene, cancel).also { guard ->
                    root.addView(guard, FrameLayout.LayoutParams(-1, -1))
                    guard.postDelayed({ if (layers[session] === guard) intervene() }, 30_000)
                }
            }
            layer.bind(target, id, args)
            layer.bringToFront()
            val delay = when(args.optString("action")) {
                "observe","tabs" -> 0L
                "swipe" -> 380L + args.optLong("duration_ms",300L).coerceIn(180L,2000L)
                else -> 550L
            }
            layer.postDelayed({
                permitted.complete(current() && layers[session] === layer &&
                    (target == null || target.isAttachedToWindow && workspace.operationTarget(id) === target))
            }, delay)
        }
        return try {
            permitted.get(5, TimeUnit.SECONDS)
        } finally {
            permitted.cancel(false)
        }
    }

    fun finish(session: String) {
        layers.remove(session)?.let { (it.parent as? FrameLayout)?.removeView(it) }
    }

    fun dispose() = layers.keys.toList().forEach(::finish)

    private inner class Layer(private val host: FrameLayout, intervene: () -> Unit, cancel: () -> Unit) :
        FrameLayout(host.context), ViewTreeObserver.OnPreDrawListener {
        private val density = resources.displayMetrics.density
        private fun dp(n: Int) = (density * n).roundToInt()
        private val blue = Color.rgb(42, 150, 255)
        private val glow = HegimiWindowGlow(density, blue)
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
        private val arrow = Path().apply {
            moveTo(0f, 1.5f)
            quadTo(0f, -1.2f, 2.6f, .5f)
            lineTo(17.5f, 16f)
            quadTo(18.8f, 18.25f, 16.5f, 18.25f)
            lineTo(8f, 18.25f)
            lineTo(2.5f, 24f)
            quadTo(0f, 25f, 0f, 22.8f)
            close()
        }
        private val arrowFill = Path().apply {
            moveTo(2.75f, 5.4f)
            lineTo(12.5f, 15.5f)
            lineTo(6.7f, 15.5f)
            lineTo(2.75f, 19.2f)
            close()
        }
        private val bounds = RectF()
        private val box = RectF()
        private val origin = IntArray(2)
        private val location = IntArray(2)
        private var target: BorderlessDesktopWindow? = null
        private var xPos = 0f
        private var yPos = 0f
        private var initialized = false
        private val trail = ArrayDeque<Triple<Float, Float, Long>>()
        private val reduce = AppMotion.reducedMotion(context)
        private fun axis(update: (Float) -> Unit) = SpringAnimation(FloatValueHolder()).apply {
            spring = SpringForce(0f).apply { dampingRatio = .73f; stiffness = 245f }
            setMinimumVisibleChange(.25f)
            addUpdateListener { _, value, _ -> update(value); invalidate() }
        }
        private val horizontal = axis { xPos = it }
        private val vertical = axis { yPos = it }
        private val badge = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(4), 0)
            background = DesktopCapsuleControls.capsuleDrawable(Material3Tokens.SurfaceContainerHighest,
                dp(48), blue, dp(1))
            elevation = dp(5).toFloat()
            addView(TextView(context).apply {
                text = "hegimi 操作中"
                setTextColor(Material3Tokens.OnSurface)
                textSize = 14f
                isSingleLine = true
                accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            fun action(icon: Int, label: String, run: () -> Unit) {
                addView(android.widget.ImageButton(context).apply {
                    setImageResource(icon)
                    setColorFilter(Material3Tokens.OnSurface)
                    contentDescription = label
                    tooltipText = label
                    background = DesktopCapsuleControls.capsuleRipple(context, Material3Tokens.Surface, dp(44))
                    setOnClickListener { run() }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
            }
            action(android.R.drawable.ic_media_pause, "介入并接管窗口", intervene)
            action(android.R.drawable.ic_menu_close_clear_cancel, "取消本轮操作", cancel)
        }

        init {
            isClickable = true
            elevation = dp(96).toFloat()
            setWillNotDraw(false)
            addView(badge, LayoutParams(-2, dp(48)))
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnPreDrawListener(this)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnPreDrawListener(this)
            target?.overlay?.remove(glow)
            target = null
            horizontal.cancel()
            vertical.cancel()
            super.onDetachedFromWindow()
        }

        override fun onPreDraw(): Boolean {
            for (index in 0 until host.childCount) {
                val sibling = host.getChildAt(index)
                if (sibling !== this && sibling.z >= z) z = sibling.z + density
            }
            syncBounds()
            return true
        }

        private fun syncBounds() {
            val frame = target
            frame?.let(glow::fit)
            val full = frame == null || frame.fullscreen || !frame.isShown
            badge.visibility = VISIBLE
            if (frame == null || full) {
                box.set(0f, 0f, host.width.toFloat(), host.height.toFloat())
            } else {
                host.getLocationInWindow(origin)
                frame.getLocationInWindow(location)
                val left = (location[0] - origin[0]).toFloat()
                val top = (location[1] - origin[1]).toFloat()
                box.set(left, top, left + frame.width * frame.scaleX, top + frame.height * frame.scaleY)
            }
            if (bounds != box) {
                bounds.set(box)
                invalidate()
            }
            badge.x = (bounds.centerX() - badge.width / 2f).coerceIn(0f, (host.width - badge.width).coerceAtLeast(0).toFloat())
            val inset = if (full) rootWindowInsets?.systemWindowInsetTop ?: 0 else 0
            badge.y = (bounds.top + dp(8) + inset).coerceIn(0f, (host.height - badge.height).coerceAtLeast(0).toFloat())
        }

        fun bind(frame: BorderlessDesktopWindow?, id: Int, args: JSONObject) {
            if (target !== frame) {
                target?.overlay?.remove(glow)
                target = frame
                if (frame != null) {
                    glow.fit(frame)
                    frame.overlay.add(glow)
                }
            }
            syncBounds()
            fun point(x: String, y: String): PointF {
                if (!args.has(x) || !args.has(y)) return PointF(bounds.centerX(), bounds.centerY())
                val local = workspace.operationPoint(id, args.optInt(x), args.optInt(y),
                    args.optString("coordinate_space") == "display")
                if (frame == null) return local
                host.getLocationInWindow(origin)
                frame.getLocationInWindow(location)
                return PointF(location[0] - origin[0] + local.x * frame.scaleX,
                    location[1] - origin[1] + local.y * frame.scaleY)
            }
            if (!initialized) {
                xPos = bounds.left + bounds.width() * .23f
                yPos = bounds.top + bounds.height() * .65f
                horizontal.setStartValue(xPos)
                vertical.setStartValue(yPos)
                initialized = true
            }
            move(point("x", "y"))
            if (args.optString("action") == "swipe") {
                val end = point("end_x", "end_y")
                postDelayed({ if (isAttachedToWindow) move(end) }, 380L)
            }
        }

        private fun move(p: PointF) {
            if (reduce) {
                xPos = p.x
                yPos = p.y
                invalidate()
            } else {
                horizontal.animateToFinalPosition(p.x)
                vertical.animateToFinalPosition(p.y)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (bounds.isEmpty) return
            canvas.save()
            canvas.clipRect(bounds)
            val now = SystemClock.uptimeMillis()
            while (trail.isNotEmpty() && now - trail.first().third >= 155L) trail.removeFirst()
            if (!reduce && (horizontal.isRunning || vertical.isRunning)) trail.addLast(Triple(xPos, yPos, now))
            for ((x,y,time) in trail) pointer(canvas, x, y, (85 * (1f - (now - time) / 155f)).toInt())
            if (trail.isNotEmpty()) postInvalidateOnAnimation()
            pointer(canvas, xPos, yPos, 255)
            canvas.restore()
        }

        private fun pointer(canvas: Canvas, x: Float, y: Float, opacity: Int) {
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(density, density)
            ink.style = Paint.Style.FILL
            ink.color = Color.rgb(47, 47, 47)
            ink.alpha = opacity
            canvas.drawPath(arrow, ink)
            ink.color = Color.rgb(238, 238, 238)
            ink.alpha = opacity
            canvas.drawPath(arrowFill, ink)
            canvas.restore()
        }
    }
}
