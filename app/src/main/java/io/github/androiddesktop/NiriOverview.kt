package io.github.androiddesktop

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Point
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.DragStartHelper
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnDetach
import androidx.core.view.doOnLayout
import io.github.androiddesktop.Material3Tokens as M3
import java.util.concurrent.ForkJoinPool
import kotlin.math.roundToInt

/**
 * 交互参考 niri-wm/niri 的 docs/wiki/Overview.md，背景分层参考
 * ech678/Nyxuri 的 shell/plugins/wallpaper/OverviewWallpaper.qml。
 * 空间顺序和尾部空工作区来自 workspacePlan，序号只用于显示。
 */
internal class NiriOverview(
    context: Context,
    private val spaces: List<Int>,
    private val current: Int,
    windows: List<NiriWindowState>,
    workspaceOf: (Int) -> Int,
    private val frameOf: (Int) -> View?,
    private val onPick: (space: Int, windowId: Int?) -> Unit,
    private val onMove: (windowId: Int, space: Int) -> Unit,
    private val onDismiss: () -> Unit,
) : FrameLayout(context) {
    private val panel = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context)
    private val rows = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val previewHeight = dp(
        (resources.configuration.screenHeightDp / if (spaces.size <= 2) 3 else 5).coerceIn(88, 224)
    )
    private val spring = NiriDesktopSpring(800.0)
    private var closing = false

    init {
        elevation = dp(32).toFloat()
        setBackgroundColor(ColorUtils.setAlphaComponent(M3.SurfaceContainerLowest, 232))
        isFocusableInTouchMode = true
        setOnClickListener { dismiss() }
        ViewCompat.setAccessibilityPaneTitle(this, context.getString(R.string.shortcut_action_overview))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            setPadding(safe.left + dp(12), safe.top + dp(8), safe.right + dp(12), safe.bottom + dp(8))
            insets
        }
        addView(panel, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        panel.addView(header(windows.isNotEmpty()), MATCH_PARENT, WRAP_CONTENT)
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        scroll.setOnDragListener { _, event -> handleDrag(event) }
        scroll.addView(rows, MATCH_PARENT, WRAP_CONTENT)
        rows.setOnClickListener { dismiss() }
        rows.isFocusable = false
        rows.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

        val grouped = windows.groupBy { workspaceOf(it.windowId) }
        spaces.forEachIndexed { index, space ->
            val members = grouped[space].orEmpty().sortedWith(
                compareBy<NiriWindowState> { it.columnSeq }.thenBy { it.rowIndex }
            )
            val row = workspaceRow(index + 1, space, members)
            rows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            })
            if (space == current) {
                scroll.doOnLayout {
                    if (!isInTouchMode && !row.hasFocus()) row.requestFocus()
                    scroll.scrollTo(0, row.top - (scroll.height - row.height) / 2)
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ViewCompat.requestApplyInsets(this)
        requestFocus()
        if (!closing && !AppMotion.reducedMotion(context)) {
            alpha = 0f
            scaleX = 2f
            scaleY = scaleX
            animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(spring.durationMs)
                .setInterpolator(spring)
                .start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        panel.layoutParams.width = if (available > dp(1120)) dp(1120) else MATCH_PARENT
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun header(hasWindows: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(8), 0, 0, dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                setText(R.string.shortcut_action_overview)
                with(M3) { titleStyle(20f) }
                ViewCompat.setAccessibilityHeading(this, true)
            })
            if (hasWindows && spaces.size > 1) {
                addView(TextView(context).apply {
                    text = "长按窗口可拖到其他工作区"
                    with(M3) { bodyStyle(12f) }
                })
            }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(DesktopCapsuleControls.capsuleButton(
            context, R.drawable.ic_close_24, "关闭工作区概览",
            dp(MaterialSurfaceControls.TOUCH_TARGET_DP), widthRatio = 1f,
        ) { dismiss() }, WRAP_CONTENT, WRAP_CONTENT)
    }

    private fun workspaceRow(number: Int, space: Int, members: List<NiriWindowState>): LinearLayout {
        val active = space == current
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), dp(12), dp(12), dp(12))
            minimumHeight = dp(96)
            contentDescription = buildString {
                append("工作区 $number")
                if (active) append("，当前工作区")
                if (members.isEmpty()) append("，空工作区")
            }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_activated),
                    M3.surface(M3.PrimaryContainer, dp(24), M3.Primary, dp(3)))
                val fill = if (active) ColorUtils.blendARGB(M3.SurfaceContainer, M3.Primary, 0.08f)
                    else M3.SurfaceContainer
                addState(intArrayOf(), M3.surface(fill, dp(24), if (active) M3.Primary else null, dp(2)))
            }
            foreground = M3.ripple(ColorUtils.setAlphaComponent(M3.Primary, 0), dp(24))
            isFocusable = true
            setOnClickListener { if (!closing) onPick(space, null) }
            DesktopCapsuleControls.installPressFeedback(this)
            addView(TextView(context).apply {
                text = number.toString()
                with(M3) { titleStyle(18f) }
                gravity = Gravity.CENTER
                minimumWidth = dp(44)
                minimumHeight = dp(44)
                setPadding(dp(6), 0, dp(6), 0)
                background = M3.surface(if (active) M3.Primary else M3.SurfaceContainerHighest, dp(16))
                setTextColor(if (active) M3.OnPrimary else M3.OnSurface)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
        val content = if (members.isEmpty()) {
            TextView(context).apply {
                text = "空工作区"
                with(M3) { bodyStyle(14f) }
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(8)
                val add = context.getDrawable(R.drawable.ic_add_24)?.mutate()
                add?.setTint(M3.OnSurfaceVariant)
                setCompoundDrawablesRelativeWithIntrinsicBounds(add, null, null, null)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        } else {
            windowStrip(space, members)
        }
        row.addView(FrameLayout(context).apply {
            addView(content, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        return row
    }

    private fun windowStrip(space: Int, members: List<NiriWindowState>) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        val strip = LinearLayout(context)
        addView(strip, WRAP_CONTENT, WRAP_CONTENT)
        members.forEachIndexed { index, window ->
            val ratio = window.bounds.run { width().toFloat() / height().coerceAtLeast(1) }
            val width = (previewHeight * ratio.coerceIn(0.8f, 1.85f)).roundToInt().coerceAtLeast(dp(116))
            val tile = WindowTile(space, window)
            strip.addView(tile, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply {
                if (index > 0) marginStart = dp(10)
            })
            if (window.focused && space == current) {
                doOnLayout {
                    if (!isInTouchMode) tile.requestFocus()
                    scrollTo(tile.left - (it.width - tile.width) / 2, 0)
                }
            }
        }
    }

    private inner class WindowTile(space: Int, window: NiriWindowState) :
        LinearLayout(this@NiriOverview.context) {
        private val drag = DragStartHelper(this) { view, helper ->
            val hotspot = Point().also(helper::getTouchPosition)
            val shadow = object : View.DragShadowBuilder(view) {
                override fun onProvideShadowMetrics(size: Point, touch: Point) {
                    super.onProvideShadowMetrics(size, touch)
                    touch.set(hotspot.x.coerceIn(0, size.x), hotspot.y.coerceIn(0, size.y))
                }
            }
            !closing && view.startDragAndDrop(null, shadow, WindowDrag(window.windowId, space), 0)
        }

        init {
            val focused = space == current && window.focused
            orientation = VERTICAL
            contentDescription = window.app.label
            isFocusable = true
            isSelected = focused
            val radius = dp(MaterialSurfaceControls.CARD_CORNER_DP)
            background = M3.surface(
                M3.SurfaceContainerHigh, radius, if (focused) M3.Primary else M3.OutlineVariant,
                if (focused) dp(2) else dp(1),
            )
            foreground = M3.ripple(ColorUtils.setAlphaComponent(M3.Primary, 0), radius)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = M3.surface(M3.SurfaceContainerLowest, dp(8))
                clipToOutline = true
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                doOnLayout { bindPreview(this, window) }
            }, MATCH_PARENT, previewHeight)
            addView(TextView(context).apply {
                text = window.app.label
                with(M3) { bodyStyle(13f) }
                setTextColor(if (focused) M3.Primary else M3.OnSurface)
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(2))
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, MATCH_PARENT, WRAP_CONTENT)
            setOnClickListener { if (!closing) onPick(space, window.windowId) }
            setOnLongClickListener(drag::onLongClick)
            DesktopCapsuleControls.installPressFeedback(this)
            val position = spaces.indexOf(space)
            fun moveAction(offset: Int, label: Int) {
                val destination = spaces.getOrNull(position + offset) ?: return
                ViewCompat.addAccessibilityAction(this, context.getString(label)) { _, _ ->
                    if (!closing) onMove(window.windowId, destination)
                    true
                }
            }
            moveAction(-1, R.string.shortcut_action_move_workspace_up)
            moveAction(1, R.string.shortcut_action_move_workspace_down)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                parent.requestDisallowInterceptTouchEvent(true)
            }
            return drag.onTouch(this, event) || super.onTouchEvent(event)
        }
    }

    private fun bindPreview(image: ImageView, window: NiriWindowState) {
        val app = window.app
        val size = dp(48)
        val inset = (minOf(image.width, image.height) - size).coerceAtLeast(0) / 2
        val builtin = SvgAppIconRenderer.drawableFor(app.packageName)
        val icon = builtin ?: DefaultAppIconDrawable(app.label, app.glyph, app.packageName)
        val source = frameOf(window.windowId)
        if (source == null) {
            image.setPadding(inset, inset, inset, inset)
            image.setImageDrawable(icon)
        } else {
            // 缓存淘汰帧时由 WindowFrameStore 自动切回图标。
            val fallback = icon.toBitmap(size, size)
            image.doOnDetach { NiriWindowMotion.unbindPreview(image) }
            if (source.isShown) {
                NiriWindowMotion.captureHoverPreview(source, image, fallback, inset) {
                    image.isAttachedToWindow && !closing && frameOf(window.windowId) === source
                }
                return
            }
            if (NiriWindowMotion.bindMinimizedPreview(source, image, fallback, inset)) return
        }
        if (builtin != null || app.packageName.isEmpty()) return
        val pendingIcon = image.drawable
        val packages = context.packageManager
        ForkJoinPool.commonPool().execute {
            val external = try {
                packages.getApplicationIcon(app.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                // 独立运行环境的应用没有宿主包，保留桌面为它生成的图标。
                return@execute
            }
            image.post {
                if (image.isAttachedToWindow && !closing && image.drawable === pendingIcon) {
                    image.setImageDrawable(external)
                }
            }
        }
    }

    private class WindowDrag(val windowId: Int, val from: Int)

    private var dropRow: View? = null
    private var dragY = 0
    private var scrollStep = 0
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (!scroll.canScrollVertically(scrollStep)) return
            scroll.scrollBy(0, scrollStep)
            highlight(rowAt(dragY))
            scroll.postOnAnimation(this)
        }
    }

    private fun rowAt(y: Int): View? {
        val position = y + scroll.scrollY - rows.top
        for (index in spaces.indices) {
            val row = rows.getChildAt(index)
            if (position >= row.top && position < row.bottom) return row
        }
        return null
    }

    private fun highlight(row: View?) {
        if (row === dropRow) return
        dropRow?.isActivated = false
        dropRow = row
        row?.isActivated = true
    }

    private fun stopScrolling() {
        scroll.removeCallbacks(edgeScroll)
        scrollStep = 0
        highlight(null)
    }

    private fun handleDrag(event: DragEvent): Boolean {
        val drag = event.localState as? WindowDrag ?: return false
        if (closing) return false
        when (event.action) {
            DragEvent.ACTION_DRAG_LOCATION -> {
                dragY = event.y.toInt()
                highlight(rowAt(dragY))
                val edge = dp(40)
                val step = when {
                    dragY < edge -> -dp(6)
                    dragY > scroll.height - edge -> dp(6)
                    else -> 0
                }
                if (step != scrollStep) {
                    scroll.removeCallbacks(edgeScroll)
                    scrollStep = step
                    if (step != 0) scroll.postOnAnimation(edgeScroll)
                }
            }
            DragEvent.ACTION_DROP -> {
                val row = rowAt(event.y.toInt())
                stopScrolling()
                val space = spaces[rows.indexOfChild(row ?: return false)]
                if (space == drag.from) return false
                onMove(drag.windowId, space)
            }
            DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> stopScrolling()
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun dismiss() {
        if (closing) return
        closing = true
        stopScrolling()
        animate().cancel()
        if (!isLaidOut || AppMotion.reducedMotion(context)) {
            alpha = 0f
            onDismiss()
            return
        }
        val zoom = 2f
        animate().alpha(0f).scaleX(zoom).scaleY(zoom)
            .setDuration(spring.durationMs)
            .setInterpolator(spring)
            .withEndAction(onDismiss)
            .start()
    }

    override fun onDetachedFromWindow() {
        stopScrolling()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = MaterialSurfaceControls.dp(context, value)
}
