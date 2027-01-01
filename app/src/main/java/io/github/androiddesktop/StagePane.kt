package io.github.androiddesktop

import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal class StagePane(
    private val host: StageActivity,
    val app: DesktopApp,
    profile: GlobalUiScale.Profile,
) : FrameLayout(host) {
    val resourceId = View.generateViewId()
    val bounds = Rect()
    val motion = StageMotion(this)
    var pinned = false
    private var thumbnail = false
    private val header = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
    private val title = TextView(host).apply {
        text = app.label
        textSize = 13f
        setTextColor(Material3Tokens.OnSurface)
        setSingleLine()
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(host.dp(10), 0, 0, 0)
    }
    private val retry = BuiltinMaterialActions.tonal(host).apply {
        text = "重新连接"
        visibility = GONE
    }
    val session = EmbeddedAppSurfaceView(
        host, app.packageName, DesktopWindowRoute.VirtualDisplayWorkspace, host.config.privilegeChannel,
        app.userId, profile.densityDpi, profile.fontScale, coreClient = host.displayClient,
    ) { state ->
        retry.visibility = if (state.terminalFailure) VISIBLE else GONE
        if (state.terminalFailure) retry.contentDescription = "重新连接 " + app.label + " " + state.message
    }
    private val corner = BuiltinMaterialActions.icon(host, R.drawable.ic_crop_24, "调整窗口大小")
    private val shield = View(host).apply {
        isClickable = true
        contentDescription = "切换到 " + app.label
        setOnClickListener { focus() }
        setOnLongClickListener { host.controls.windowMenu(this@StagePane); true }
    }

    init {
        contentDescription = "台前窗口 " + app.label
        clipToOutline = true
        cameraDistance = host.dp(2400).toFloat()
        addView(session, LayoutParams(-1, -1))
        addView(retry, LayoutParams(-2, -2, Gravity.CENTER))
        retry.setOnClickListener {
            if (!session.retryAfterCoreReady()) host.controls.windowMenu(this)
        }
        header.addView(title, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(BuiltinMaterialActions.icon(host, R.drawable.ic_more_horiz_24, "窗口菜单").apply {
            setOnClickListener { host.controls.windowMenu(this@StagePane) }
        }, LinearLayout.LayoutParams(host.dp(40), -1))
        header.addView(BuiltinMaterialActions.icon(host, R.drawable.ic_close_24, "关闭 " + app.label).apply {
            setOnClickListener { host.close(this@StagePane) }
        }, LinearLayout.LayoutParams(host.dp(38), -1))
        addView(header, LayoutParams(-1, host.dp(36)))
        addView(corner, LayoutParams(host.dp(32), host.dp(32), Gravity.BOTTOM or Gravity.END))
        addView(shield, LayoutParams(-1, -1))
        movable(title, false)
        movable(corner, true)
    }

    private fun focus() {
        val index = host.panes.indexOf(this)
        if (index >= 0) host.choose(index, center = host.board.mode != StageMode.Infinite || thumbnail)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!thumbnail && (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE)) {
            host.resourcesForWindows.onInputAttempt(resourceId)
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !thumbnail && host.focused !== this) {
            host.choose(host.panes.indexOf(this), center = false)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) host.resourcesForWindows.onInputAttempt(resourceId)
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL || event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            host.resourcesForWindows.onInputAttempt(resourceId)
        }
        return super.dispatchGenericMotionEvent(event)
    }

    fun configure(mode: StageMode, side: Boolean, focused: Boolean, maximized: Boolean) {
        thumbnail = side || (mode == StageMode.Infinite && host.board.overview)
        shield.visibility = if (thumbnail) VISIBLE else GONE
        val groupMember = mode == StageMode.Stage && !side && host.board.isFreeGroup(app.instanceKey)
        val movable = !maximized && (mode == StageMode.Desktop || mode == StageMode.Infinite || groupMember)
        val bar = if (movable) host.dp(if (host.resources.configuration.screenHeightDp < 500) 28 else 36) else 0
        if ((session.layoutParams as LayoutParams).topMargin != bar) {
            session.layoutParams = LayoutParams(-1, -1).apply { topMargin = bar }
            header.layoutParams = LayoutParams(-1, bar)
        }
        header.visibility = if (movable) VISIBLE else GONE
        corner.visibility = header.visibility
        val color = if (focused) Material3Tokens.Primary else Material3Tokens.OutlineVariant
        header.setBackgroundColor(if (focused) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainer)
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = host.dp(if (maximized) 0 else if (mode == StageMode.Tiles) 6 else 14).toFloat()
            setColor(Material3Tokens.SurfaceContainer)
            setStroke(host.dp(1), ColorUtils.setAlphaComponent(color, 158))
        }
        session.setOverlapSurface(movable && (pinned || focused && host.panes.none { it.pinned }))
    }

    private fun movable(handle: View, resize: Boolean) {
        var downX = 0f
        var downY = 0f
        val original = Rect()
        var groupBounds: Rect? = null
        handle.setOnTouchListener { _, event ->
            val scene = host.scene
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    original.set(bounds)
                    groupBounds = if (host.board.mode == StageMode.Stage) {
                        host.board.freeGroupBounds(app.instanceKey) ?: return@setOnTouchListener false
                    } else null
                    downX = event.rawX
                    downY = event.rawY
                    if (host.board.mode == StageMode.Infinite) scene.prepareCamera()
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    val dx = (event.rawX - downX).roundToInt()
                    val dy = (event.rawY - downY).roundToInt()
                    val next = Rect(original)
                    val height = scene.workHeight
                    val free = host.board.mode == StageMode.Infinite
                    val group = groupBounds
                    val left = group?.left ?: 0
                    val top = group?.top ?: 0
                    val right = group?.right ?: scene.width
                    val bottom = group?.bottom ?: height
                    if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
                        if (resize) {
                            val maxWidth = if (free) scene.width * 2 else right - next.left
                            val maxHeight = if (free) height * 2 else bottom - next.top
                            next.right = next.left + (next.width() + dx).coerceIn(minOf(host.dp(238), maxWidth), maxWidth)
                            next.bottom = next.top + (next.height() + dy).coerceIn(minOf(host.dp(140), maxHeight), maxHeight)
                        } else {
                            next.offset(dx, dy)
                            if (!free) next.offsetTo(next.left.coerceIn(left, maxOf(left, right - next.width())),
                                next.top.coerceIn(top, maxOf(top, bottom - next.height())))
                        }
                    }
                    if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        if (next != bounds) {
                            bounds.set(next)
                            motion.place(next, 0f, 0f, animate = false, interactive = true)
                        }
                    } else {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            if (group != null) host.board.moveFreeGroupPane(app.instanceKey, next, group)
                            else host.board.floating(app.instanceKey, next, scene.width, height)
                            host.save()
                        }
                        host.arrange(animate = false)
                    }
                }
            }
            true
        }
    }
}
