package io.github.androiddesktop

import android.content.Context
import androidx.core.graphics.ColorUtils
import androidx.core.content.ContextCompat
import android.graphics.RenderEffect
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

import kotlin.math.abs
import kotlin.math.roundToInt

/** Borderless freeform desktop window with a single translucent top-center handle. */
class BorderlessDesktopWindow(
    context: Context,
    val windowId: Int,
    private val onFocusRequested: (Int) -> Unit,
    private val onMinimizeRequested: (Int) -> Unit,
    private val onFullscreenRequested: (Int) -> Unit,
    private val onCloseRequested: (Int) -> Unit,
    private val onBoundsChanged: (Int, Rect) -> Unit,
    private val onMoveFinished: (Int, Rect) -> Unit,
    private val onResizeFinished: (Int, Rect) -> Unit,
    private val windowActionItems: (Int) -> List<KotlinDesignActionMenu.Item> = { emptyList() },
    private val dialogStyle: Boolean = false,
    private var title: String = "",
    private val icon: Drawable? = null,
    private val chromeStyle: DesktopWindowChromeStyle = DesktopWindowChromeStyle.Handle,
    private val titleBarHeightDp: Int = 44,
) : FrameLayout(context) {
    private val density get() = resources.displayMetrics.density
    private val edgeHitPx get() = dp(20)
    private val minWidthPx get() = dp(280)
    private val minHeightPx get() = dp(170)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val contentHost = FrameLayout(context)
    private val handle = FrameLayout(context)
    private var titleLabel: TextView? = null
        private var actionMenu: KotlinDesignActionMenu.Handle? = null
    private var handleDownRawX = 0f
    private var handleDownRawY = 0f
    private var handleStartLeft = 0
    private var handleStartTop = 0
    private var handleMoved = false
    private var resizeEdges = 0
    private var pendingResizeEdges = 0
    private var resizeDownRawX = 0f
    private var resizeDownRawY = 0f
    private var resizeStartBounds = Rect()
    private val resizeHud = FrameLayout(context)
    private val resizeHudIcon = ImageView(context)
    private val resizeHudSize = TextView(context)
    private var resizeHudVisible = false

        var fullscreen: Boolean = false
        private set
    private var freeformEnabled: Boolean = true


    init {
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true
                elevation = if (dialogStyle) 0f else dp(12).toFloat()
        translationZ = 0f
        if (dialogStyle) {
            stateListAnimator = null
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    view.background?.getOutline(outline)
                    outline.alpha = 0f
                }
            }
        }
        background = if (dialogStyle) {
            Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(28))
        } else {
            Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(18))
        }
        clipToOutline = true

        val chromeHeight = if (chromeStyle == DesktopWindowChromeStyle.TitleBar) dp(titleBarHeightDp.coerceIn(32, 72)) else 0
        addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { topMargin = chromeHeight })

        if (chromeStyle == DesktopWindowChromeStyle.TitleBar) {
            addView(buildTitleBar(chromeHeight), LayoutParams(LayoutParams.MATCH_PARENT, chromeHeight, Gravity.TOP))
        }

        val pill = View(context).apply {
            background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 164), dp(4))
        }
        handle.apply {
            isClickable = true
            isFocusable = true
            contentDescription = "窗口操作：拖动移动，点击打开最小化、全屏、关闭菜单"
            addView(pill, LayoutParams(dp(68), dp(5), Gravity.CENTER))
            setOnClickListener { showActionMenu() }
            setOnTouchListener { view, event -> handleTouch(view, event) }
        }
        if (chromeStyle == DesktopWindowChromeStyle.Handle) {
            addView(
                handle,
                LayoutParams(dp(96), dp(24), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = dp(4)
                }
            )
        }
        buildResizeHud()
    }

    /**
     * 拖边缘缩放时的窗口浮层：画面先盖一层毛玻璃质感，中心是应用图标，右下角是当前像素尺寸。
     *
     * 内嵌窗口的内容是 SurfaceView，SurfaceView 的画面由 SurfaceFlinger 合成在窗口下面，
     * 挂在父视图上的 RenderEffect 糊不到它，所以这里用一层近乎不透明的 scrim 盖住中间排版过程；
     * 普通 View 内容（设置、文件管理、浏览器）则同时吃到 RenderEffect 的真模糊。
     */
    private fun buildResizeHud() {
        resizeHud.apply {
            visibility = View.GONE
            alpha = 0f
            isClickable = false
            isFocusable = false
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, ResizeHudScrimAlpha),
                dp(18),
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        resizeHudIcon.apply {
            setImageDrawable(icon ?: ContextCompat.getDrawable(context, R.drawable.ic_material_apps_24))
            if (icon == null) {
                imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.Primary)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        resizeHud.addView(resizeHudIcon, LayoutParams(dp(72), dp(72), Gravity.CENTER))
        resizeHudSize.apply {
            setTextColor(Material3Tokens.OnSurface)
            textSize = 12f
            includeFontPadding = false
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLow, ResizeHudBadgeAlpha),
                dp(9),
            )
        }
        resizeHud.addView(
            resizeHudSize,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(12)
                bottomMargin = dp(12)
            },
        )
        addView(resizeHud, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun showResizeHud() {
        if (resizeHudVisible) {
            updateResizeHud()
            return
        }
        resizeHudVisible = true
        updateResizeHud()
        applyContentBlur(dp(ResizeBlurRadiusDp).toFloat())
        resizeHud.apply {
            visibility = View.VISIBLE
            animate().cancel()
            animate()
                .alpha(1f)
                .setDuration(AppMotion.duration(context, ResizeHudFadeInMs))
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
        resizeHudIcon.apply {
            animate().cancel()
            scaleX = ResizeIconStartScale
            scaleY = ResizeIconStartScale
            animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(AppMotion.duration(context, ResizeIconScaleMs))
                .setInterpolator(MotionTokens.DmsEmphasizedDecel)
                .start()
        }
    }

    private fun updateResizeHud() {
        val bounds = currentBounds()
        resizeHudSize.text = "${bounds.width()} × ${bounds.height()}"
        resizeHudSize.contentDescription = "窗口尺寸 ${bounds.width()} × ${bounds.height()} 像素"
    }

    private fun hideResizeHud() {
        if (!resizeHudVisible) return
        resizeHudVisible = false
        applyContentBlur(0f)
        resizeHud.animate().cancel()
        resizeHud.animate()
            .alpha(0f)
            .setDuration(AppMotion.duration(context, ResizeHudFadeOutMs))
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction { if (!resizeHudVisible) resizeHud.visibility = View.GONE }
            .start()
    }

    /** 真模糊只对普通 View 内容有效；SurfaceView 由上面那层 scrim 负责挡住中间排版帧。 */
    private fun applyContentBlur(radiusPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        contentHost.setRenderEffect(
            if (radiusPx <= 0f) {
                null
            } else {
                RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
            },
        )
    }

    private fun buildTitleBar(heightPx: Int): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        background = Material3Tokens.surface(
            Material3Tokens.SurfaceContainerHigh,
            dp(16),
            Material3Tokens.OutlineVariant,
            1,
        )
        contentDescription = "androiddesktop-window-titlebar"

        val titleArea = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "窗口标题与操作菜单"
            setOnClickListener { showActionMenu(this) }
            setOnTouchListener { view, event -> handleTouch(view, event) }
            if (icon != null) {
                addView(ImageView(context).apply {
                    setImageDrawable(icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "窗口应用图标"
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(9) })
            }
            addView(TextView(context).apply {
                titleLabel = this
                text = this@BorderlessDesktopWindow.title.ifBlank { "Androiddesktop" }
                textSize = 13f
                setTextColor(Material3Tokens.OnSurface)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                contentDescription = "androiddesktop-window-title"
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(titleArea, LinearLayout.LayoutParams(0, heightPx, 1f))

        fun action(iconRes: Int, description: String, destructive: Boolean = false, click: () -> Unit): ImageButton =
            ImageButton(context).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    if (destructive) Material3Tokens.Error else Material3Tokens.OnSurfaceVariant,
                )
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = description
                setOnClickListener { click() }
            }
        addView(action(R.drawable.ic_minimize_24, "最小化") { onMinimizeRequested(this@BorderlessDesktopWindow.windowId) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        if (!dialogStyle) {
            addView(action(R.drawable.ic_fullscreen_24, if (fullscreen) "退出全屏" else "全屏") { onFullscreenRequested(this@BorderlessDesktopWindow.windowId) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        addView(action(R.drawable.ic_close_24, "关闭", destructive = true) { onCloseRequested(this@BorderlessDesktopWindow.windowId) }, LinearLayout.LayoutParams(dp(36), dp(36)))
    }
    fun enforceVisualPolicy() {
        if (!dialogStyle) return
        translationZ = 0f
        stateListAnimator = null
    }
    fun setContent(content: View) {
        (content.parent as? ViewGroup)?.removeView(content)
        contentHost.removeAllViews()
        contentHost.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun updateTitle(value: String) {
        title = value
        titleLabel?.text = value.ifBlank { "Androiddesktop" }
    }

    fun applyWindowBounds(bounds: Rect, notify: Boolean = true) {
        val parentWidth = (parent as? View)?.width ?: 0
        val parentHeight = (parent as? View)?.height ?: 0
        val width = bounds.width().coerceAtLeast(minWidthPx).let {
            if (parentWidth > 0) it.coerceAtMost(parentWidth) else it
        }
        val height = bounds.height().coerceAtLeast(minHeightPx).let {
            if (parentHeight > 0) it.coerceAtMost(parentHeight) else it
        }
        val maxLeft = (parentWidth - width).coerceAtLeast(0)
        val maxTop = (parentHeight - height).coerceAtLeast(0)
        val left = if (parentWidth > 0) bounds.left.coerceIn(0, maxLeft) else bounds.left.coerceAtLeast(0)
        val top = if (parentHeight > 0) bounds.top.coerceIn(0, maxTop) else bounds.top.coerceAtLeast(0)
        val params = (layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(width, height)
        params.width = width
        params.height = height
        params.leftMargin = left
        params.topMargin = top
        layoutParams = params
        if (notify) notifyBoundsChanged()
    }

    fun currentBounds(): Rect {
        val params = layoutParams as? FrameLayout.LayoutParams
        val currentLeft = params?.leftMargin ?: left
        val currentTop = params?.topMargin ?: top
        val currentWidth = if (params != null && params.width > 0) params.width else width
        val currentHeight = if (params != null && params.height > 0) params.height else height
        return Rect(currentLeft, currentTop, currentLeft + currentWidth, currentTop + currentHeight)
    }

        fun setFullscreenState(value: Boolean) {
        if (fullscreen != value) pendingResizeEdges = 0
        fullscreen = value
        updateHandleDescription()
    }

    fun setFreeformEnabled(value: Boolean) {
        if (freeformEnabled != value) pendingResizeEdges = 0
        freeformEnabled = value
        resizeEdges = 0
        updateHandleDescription()
    }

    fun applyRuleBounds(bounds: Rect) {
        val width = bounds.width()
        val height = bounds.height()
        val params = (layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(width, height)
        params.width = width
        params.height = height
        params.leftMargin = bounds.left
        params.topMargin = bounds.top
        layoutParams = params
    }

    private fun updateHandleDescription() {
        handle.contentDescription = when {
            fullscreen -> "窗口操作：当前全屏，点击打开最小化、全屏还原、关闭菜单"
            freeformEnabled -> "窗口操作：自由模式，拖动移动，点击打开最小化、全屏、关闭菜单"
            else -> "窗口操作：规则模式由窗口管理器排列，点击打开最小化、全屏、关闭菜单"
        }
    }


    fun dismissActionMenu() {
        actionMenu?.dismiss()
        actionMenu = null
        KotlinDesignActionMenu.dismissActive()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE && pendingResizeEdges != 0 && resizeIntent(event)) {
            // A scrolling child can disallow interception; a deliberate edge drag takes priority.
            super.requestDisallowInterceptTouchEvent(false)
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pendingResizeEdges = 0
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            post { if (isAttachedToWindow) onFocusRequested(windowId) }
        }
        return handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                if (fullscreen) return super.onInterceptTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pendingResizeEdges = detectResizeEdges(event.x, event.y)
                if (pendingResizeEdges != 0) {
                    resizeDownRawX = event.rawX
                    resizeDownRawY = event.rawY
                    resizeStartBounds = currentBounds()
                }
            }
            MotionEvent.ACTION_MOVE -> if (pendingResizeEdges != 0 && resizeIntent(event)) {
                beginResize(event)
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                pendingResizeEdges = 0
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (fullscreen) return super.onTouchEvent(event)
        if (resizeEdges == 0 && pendingResizeEdges != 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (resizeIntent(event)) {
                    beginResize(event)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pendingResizeEdges = 0
            }
            if (resizeEdges == 0) return true
        }
        if (resizeEdges == 0) return super.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                resizeFromPointer(event.rawX, event.rawY)
                updateResizeHud()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resizeFromPointer(event.rawX, event.rawY)
                resizeEdges = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                notifyBoundsChanged()
                hideResizeHud()
                Log.i("AndroiddesktopWindow", "resizeFinish id=$windowId bounds=${currentBounds().flattenToString()} freeform=$freeformEnabled")
                onResizeFinished(windowId, currentBounds())
                return true
            }
        }
        return true
    }

    private fun resizeIntent(event: MotionEvent): Boolean {
        val horizontal = pendingResizeEdges and (EDGE_LEFT or EDGE_RIGHT) != 0 && abs(event.rawX - resizeDownRawX) > touchSlop
        val vertical = pendingResizeEdges and (EDGE_TOP or EDGE_BOTTOM) != 0 && abs(event.rawY - resizeDownRawY) > touchSlop
        return horizontal || vertical
    }

    private fun beginResize(event: MotionEvent) {
        NiriWindowMotion.cancelBounds(this)
        resizeEdges = pendingResizeEdges
        pendingResizeEdges = 0
        Log.i("AndroiddesktopWindow", "resizeStart id=$windowId edges=$resizeEdges bounds=${resizeStartBounds.flattenToString()} freeform=$freeformEnabled")
        showResizeHud()
        dismissActionMenu()
        parent?.requestDisallowInterceptTouchEvent(true)
        resizeFromPointer(event.rawX, event.rawY)
        updateResizeHud()
    }

    override fun onDetachedFromWindow() {
        dismissActionMenu()
        resizeHud.animate().cancel()
        resizeHudIcon.animate().cancel()
        applyContentBlur(0f)
        super.onDetachedFromWindow()
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                dismissActionMenu()
                NiriWindowMotion.cancelBounds(this)
                onFocusRequested(windowId)
                val bounds = currentBounds()
                handleDownRawX = event.rawX
                handleDownRawY = event.rawY
                handleStartLeft = bounds.left
                handleStartTop = bounds.top
                handleMoved = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                                if (fullscreen || !freeformEnabled) return true

                val dx = event.rawX - handleDownRawX
                val dy = event.rawY - handleDownRawY
                if (!handleMoved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) handleMoved = true
                if (handleMoved) {
                    val current = currentBounds()
                    val left = handleStartLeft + dx.roundToInt()
                    val top = handleStartTop + dy.roundToInt()
                    applyWindowBounds(Rect(left, top, left + current.width(), top + current.height()))
                }
                return true
            }
                        MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!handleMoved) {
                    view.performClick()
                } else {
                    notifyBoundsChanged()
                    onMoveFinished(windowId, currentBounds())
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return false
    }

    private fun showActionMenu(anchor: View = handle) {
        dismissActionMenu()
        val items = buildList {
            addAll(windowActionItems(windowId))
            add(KotlinDesignActionMenu.Item(1, "最小化", groupId = 10, iconRes = R.drawable.ic_minimize_24) {
                android.util.Log.i("AndroiddesktopMotion", "action minimize windowId=$windowId")
                onMinimizeRequested(this@BorderlessDesktopWindow.windowId)
            })

            if (!dialogStyle) {
                add(KotlinDesignActionMenu.Item(2, if (fullscreen) "退出全屏" else "全屏", groupId = 10, iconRes = R.drawable.ic_fullscreen_24) { onFullscreenRequested(this@BorderlessDesktopWindow.windowId) })
            }
            add(KotlinDesignActionMenu.Item(3, "关闭", groupId = 11, iconRes = R.drawable.ic_close_24, destructive = true) {
                android.util.Log.i("AndroiddesktopMotion", "action close windowId=$windowId")
                onCloseRequested(this@BorderlessDesktopWindow.windowId)
            })

        }
        actionMenu = KotlinDesignActionMenu.show(
            anchor = anchor,
            gravity = Gravity.CENTER_HORIZONTAL,
            items = items,
        )
    }

    private fun detectResizeEdges(localX: Float, localY: Float): Int {
        var result = 0
        val inHandleZone = localY <= dp(32) && abs(localX - width / 2f) <= dp(56)
        if (localX <= edgeHitPx) result = result or EDGE_LEFT
        if (localX >= width - edgeHitPx) result = result or EDGE_RIGHT
        if (localY <= edgeHitPx && !inHandleZone) result = result or EDGE_TOP
        if (localY >= height - edgeHitPx) result = result or EDGE_BOTTOM
        return result
    }

    private fun resizeFromPointer(rawX: Float, rawY: Float) {
        val parentView = parent as? View ?: return
        val dx = (rawX - resizeDownRawX).roundToInt()
        val dy = (rawY - resizeDownRawY).roundToInt()
        var left = resizeStartBounds.left
        var top = resizeStartBounds.top
        var right = resizeStartBounds.right
        var bottom = resizeStartBounds.bottom

        if (resizeEdges and EDGE_LEFT != 0) left += dx
        if (resizeEdges and EDGE_RIGHT != 0) right += dx
        if (resizeEdges and EDGE_TOP != 0) top += dy
        if (resizeEdges and EDGE_BOTTOM != 0) bottom += dy
        if (right - left < minWidthPx) {
            if (resizeEdges and EDGE_LEFT != 0) left = right - minWidthPx else right = left + minWidthPx
        }
        if (bottom - top < minHeightPx) {
            if (resizeEdges and EDGE_TOP != 0) top = bottom - minHeightPx else bottom = top + minHeightPx
        }

        left = left.coerceAtLeast(0)
        top = top.coerceAtLeast(0)
        right = right.coerceAtMost(parentView.width)
        bottom = bottom.coerceAtMost(parentView.height)
        if (right - left < minWidthPx) {
            if (resizeEdges and EDGE_LEFT != 0) left = (right - minWidthPx).coerceAtLeast(0)
            else right = (left + minWidthPx).coerceAtMost(parentView.width)
        }
        if (bottom - top < minHeightPx) {
            if (resizeEdges and EDGE_TOP != 0) top = (bottom - minHeightPx).coerceAtLeast(0)
            else bottom = (top + minHeightPx).coerceAtMost(parentView.height)
        }
        applyWindowBounds(Rect(left, top, right, bottom))
    }

    private fun notifyBoundsChanged() = onBoundsChanged(windowId, currentBounds())
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private companion object {
        const val EDGE_LEFT = 1
        const val EDGE_TOP = 1 shl 1
        const val EDGE_RIGHT = 1 shl 2
        const val EDGE_BOTTOM = 1 shl 3

        /** 缩放浮层的毛玻璃 scrim 与尺寸读数底色透明度（0-255）。 */
        const val ResizeHudScrimAlpha = 226
        const val ResizeHudBadgeAlpha = 236

        /** 普通 View 内容在缩放期间吃到的高斯半径（dp）。 */
        const val ResizeBlurRadiusDp = 12

        const val ResizeHudFadeInMs = 110L
        const val ResizeHudFadeOutMs = 170L
        const val ResizeIconScaleMs = 240L
        const val ResizeIconStartScale = 0.82f
    }
}
