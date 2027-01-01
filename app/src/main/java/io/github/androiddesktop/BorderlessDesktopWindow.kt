package io.github.androiddesktop

import android.content.Context
import androidx.core.graphics.ColorUtils
import android.graphics.Rect
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.graphics.Color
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
    private var chromeStyle: DesktopWindowChromeStyle = DesktopWindowChromeStyle.Handle,
    private var titleBarHeightDp: Int = 44,
    private val onUserResize: (Int, Int, Int) -> Unit = { _, _, _ -> },
    private val edgeResizeAllowed: () -> Boolean = { true },
    private val onInputAttempt: ((Int) -> Unit)? = null,
    private val onSecondaryWake: ((Int) -> Unit)? = null,
    private val onPointerHover: ((BorderlessDesktopWindow) -> Boolean)? = null,
    /** 浮动窗拖动改尺寸开始；内嵌应用窗口据此延后虚拟显示重排，只在松手后提交一次。 */
    private val onInteractiveResizeStart: (Int) -> Unit = {},
    private val onInteractiveResizeEnd: (Int) -> Unit = {},
    /** 开启后拖动只改 translation，松手才提交 LayoutParams，避免逐帧重排整窗内容。 */
    private val fastDragTranslation: () -> Boolean = { true },
) : FrameLayout(context) {
    private val density get() = resources.displayMetrics.density
    private var resizeTrigger = WindowResizeTrigger()
    private var triggerFrame: ResizeTriggerFrame? = null
    private var edgePaper: RegionWallpaper? = null
    private var titlePaper: android.graphics.drawable.Drawable? = null
    private val edgeMask = android.graphics.Path()
    private val edgeHitPx get() = minOf(dp(resizeTrigger.widthDp), width / 2, height / 2)
    private val handleHalfWidth get() = dp(56)
    private val handleHitHeight get() = dp(32)
    private val canResize get() = freeformEnabled && !fullscreen && !mobileFullscreenActive && edgeResizeAllowed()
    internal var fitMediaWindow = false
    internal var refitMedia: (() -> Unit)? = null
    internal var onFloatingChanged: ((Boolean) -> Unit)? = null
    internal val canFitMedia get() = freeformEnabled && !fullscreen && !mobileFullscreenActive
    private val minWidthPx get() = dp(if (fitMediaWindow) 48 else 280)
    private val minHeightPx get() = dp(if (fitMediaWindow) 48 else 170)
    // 比例预设可能小于常规最小尺寸（短横屏上的竖屏比例）。放宽只对当前窗口生效，手动放大后
    // 逐步恢复常规下限，与 paperfly DesktopSession.remember 的下限规则一致。
    private var relaxedMinWidthPx = 0
    private var relaxedMinHeightPx = 0
    private val effectiveMinWidthPx get() = if (relaxedMinWidthPx in 1 until minWidthPx) relaxedMinWidthPx else minWidthPx
    private val effectiveMinHeightPx get() = if (relaxedMinHeightPx in 1 until minHeightPx) relaxedMinHeightPx else minHeightPx

    /**
     * 当前浮动窗口锁定的内容区宽高比（内容宽度 / 内容高度，不含标题栏）。
     * null 表示自由缩放；由宿主在切换菜单项或窗口不再浮动时更新。
     */
    var lockedAspect: Float? = null
        private set

    fun setLockedAspect(value: Float?) {
        lockedAspect = value?.takeIf { it.isFinite() && it > 0f }
    }

    fun relaxMinimumTo(width: Int, height: Int) {
        if (dialogStyle) return
        relaxedMinWidthPx = minOf(minWidthPx, width.coerceAtLeast(1))
        relaxedMinHeightPx = minOf(minHeightPx, height.coerceAtLeast(1))
    }

    /** 当前生效的最小尺寸，供比例锁定拖拽与宿主布局共用。 */
    internal fun effectiveMinimum(): IntArray = intArrayOf(effectiveMinWidthPx, effectiveMinHeightPx)

    /** 常规最小尺寸（不含比例预设带来的临时放宽），供比例预设重新拟合时使用。 */
    internal fun defaultMinimum(): IntArray = intArrayOf(minWidthPx, minHeightPx)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var appRadiusDp = DesktopShape.RADIUS_DP
    internal var updateBackdrop: ((DesktopCustomization) -> Unit)? = null
    internal var backdropBlur: View? = null
    private var recordingForeground = false

    override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
        if (recordingForeground && child === backdropBlur) return false
        return super.drawChild(canvas, child, drawingTime)
    }
    private val contentHost = WindowEffectContent(context) { onInputAttempt?.invoke(windowId) }
    private var backdropNode: android.graphics.RenderNode? = null
    private val backdropReaders = mutableSetOf<Int>()

    @androidx.annotation.RequiresApi(31)
    internal fun drawBackdrop(canvas: android.graphics.Canvas, reader: Int) {
        backdropReaders.add(reader)
        val node = backdropNode ?: android.graphics.RenderNode("Window backdrop $windowId").also {
            backdropNode = it
            invalidate()
        }
        background?.draw(canvas)
        canvas.drawRenderNode(node)
    }

    internal fun releaseBackdrop(reader: Int) {
        if (!backdropReaders.remove(reader) || backdropReaders.isNotEmpty()) return
        if (android.os.Build.VERSION.SDK_INT >= 31) backdropNode?.discardDisplayList()
        backdropNode = null
        invalidate()
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        val node = backdropNode
        if (node == null || android.os.Build.VERSION.SDK_INT < 31 || !canvas.isHardwareAccelerated) {
            super.dispatchDraw(canvas)
            return
        }
        node.setPosition(0, 0, width, height)
        // A shared node must never include another window's backdrop, even after z-order changes.
        backdropBlur?.let { super.drawChild(canvas, it, drawingTime) }
        val recording = node.beginRecording()
        recordingForeground = true
        try {
            super.dispatchDraw(recording)
        } finally {
            recordingForeground = false
            node.endRecording()
        }
        canvas.drawRenderNode(node)
    }

    internal fun applyWindowRegions(state: DesktopCustomization) {
        val title = regionLook(SurfaceArea.Title, state)
        val edge = regionLook(SurfaceArea.Resize, state)
        val enabled = state.surfaces.blurEnabled
        titlePaper = if (title.image != null && titleEffects != null) {
            wallpaperLayer(title, Material3Tokens.SurfaceContainerHigh, enabled && title.blur)
        } else null
        setTitleBarEffects(enabled && title.blur && titlePaper == null, title.radiusDp,
            state.windowTitleBarReflectionEnabled && titlePaper == null)
        edgePaper = if (edge.image != null && state.resizeTrigger.visible) {
            RegionWallpaper(this, edge, enabled && edge.blur)
        } else null
        setResizeTrigger(state.resizeTrigger.copy(blur = enabled && edge.blur))
        triggerFrame?.radiusDp = edge.radiusDp
        invalidate()
    }

    internal fun setResizeTrigger(value: WindowResizeTrigger) {
        if (resizeTrigger == value) return
        resizeTrigger = value
        triggerFrame = if (value.visible) ResizeTriggerFrame(density) else null
        invalidate()
    }

    override fun onDrawForeground(canvas: android.graphics.Canvas) {
        super.onDrawForeground(canvas)
        val frame = triggerFrame ?: return
        if (!canResize) return
        val saved = canvas.save()
        forEachTitleControl { left, top, right, bottom ->
            frame.excludeControl(canvas, left, top, right, bottom)
        }
        edgePaper?.let { paper ->
            val band = canvas.save()
            edgeMask.rewind()
            edgeMask.addRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Path.Direction.CW)
            edgeMask.addRect(edgeHitPx.toFloat(), edgeHitPx.toFloat(), (width - edgeHitPx).toFloat(),
                (height - edgeHitPx).toFloat(), android.graphics.Path.Direction.CCW)
            canvas.clipPath(edgeMask)
            if (handle.visibility == View.VISIBLE) frame.excludeControl(canvas, width / 2 - handleHalfWidth, 0,
                width / 2 + handleHalfWidth, handleHitHeight)
            paper.setBounds(0, 0, width, height)
            paper.draw(canvas)
            canvas.restoreToCount(band)
        }
        frame.draw(canvas, width, height, edgeHitPx, resizeTrigger.blur,
            if (handle.visibility == View.VISIBLE) handleHalfWidth else 0, handleHitHeight)
        canvas.restoreToCount(saved)
    }
    private val chromeHeightPx get() = dp(titleBarHeightDp.coerceIn(32, 72))
    private var mediaToolsVisible = true
    fun contentTopInsetPx(): Int =
        if (chromeStyle == DesktopWindowChromeStyle.TitleBar && mediaToolsVisible &&
            !mobileFullscreenActive && dialogChromeVisible) chromeHeightPx else 0
    private var mobileFullscreenActive = false
    private var dialogChromeVisible = true
    private val handle = FrameLayout(context)
    private var titleBar: LinearLayout? = null
    private var titleIcon: ImageView? = null
    private var titleEffects: WindowTitleEffects? = null
    private var fullscreenButton: ImageButton? = null
    private var minimizeButton: ImageButton? = null
    private var closeButton: ImageButton? = null
    private var titleLabel: TextView? = null
        private var actionMenu: KotlinDesignActionMenu.Handle? = null
    private var handleDownRawX = 0f
    private var handleDownRawY = 0f
    private var handleStartLeft = 0
    private var handleStartTop = 0
    private var handleMoved = false
    private var dragPreviewBounds: Rect? = null
    internal var tiledMove: NiriTileDrag? = null
    private var tiledPress = false
    private var ignoreHandle = false
    private var heldAnchor: View? = null
    private val openHeldMenu = Runnable {
        val anchor = heldAnchor ?: return@Runnable
        if (!handleMoved && !ignoreHandle) {
            ignoreHandle = true
            anchor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            showActionMenu(anchor)
        }
    }
    private var resizeEdges = 0
    private var pendingResizeEdges = 0
    private var resizeDownRawX = 0f
    private var resizeDownRawY = 0f
    private var resizeStartBounds = Rect()
    private val resizeHud = FrameLayout(context)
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
                elevation = if (dialogStyle) 0f else dp(Material3Tokens.ElevationLevel4Dp).toFloat()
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
            Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(DesktopShape.RADIUS_DP))
        } else {
            android.graphics.drawable.GradientDrawable().apply {
                setColor(Material3Tokens.SurfaceContainer)
                cornerRadius = dp(appRadiusDp).toFloat()
            }
        }
        clipToOutline = true

        addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            topMargin = contentTopInsetPx()
        })
        val pill = View(context).apply {
            background = Material3Tokens.surface(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 164), dp(4))
        }
        handle.apply {
            isClickable = true
            isFocusable = true
            contentDescription = context.desktopText("窗口操作：拖动移动，点击打开最小化、全屏、关闭菜单")
            addView(pill, LayoutParams(dp(68), dp(5), Gravity.CENTER))
            setOnClickListener { showActionMenu() }
            setOnTouchListener { view, event -> handleTouch(view, event) }
        }
        addView(handle, LayoutParams(dp(96), dp(24), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(4)
        })
        if (chromeStyle == DesktopWindowChromeStyle.TitleBar) installTitleBar()
        updateImmersiveControls()
        buildResizeHud()
    }

    private fun installTitleBar() {
        val chromeHeight = chromeHeightPx
        if (!dialogStyle) {
            titleEffects = WindowTitleEffects(context, contentHost).also {
                // RenderEffect can extend beyond its view's drawing bounds. Clip the finished
                // effect at the title strip so it cannot cover the application's content.
                val clippedTitle = FrameLayout(context).apply {
                    clipChildren = true
                    clipToPadding = true
                    outlineProvider = android.view.ViewOutlineProvider.BOUNDS
                    clipToOutline = true
                    addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                }
                addView(clippedTitle, LayoutParams(LayoutParams.MATCH_PARENT, chromeHeight, Gravity.TOP))
            }
        }
        titleBar = buildTitleBar().also {
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, chromeHeight, Gravity.TOP))
        }
    }

    fun setWindowChrome(style: DesktopWindowChromeStyle, heightDp: Int) {
        if (dialogStyle || (chromeStyle == style && titleBarHeightDp == heightDp)) return
        chromeStyle = style
        titleBarHeightDp = heightDp
        if (style == DesktopWindowChromeStyle.TitleBar) {
            if (titleBar == null) {
                installTitleBar()
                titleEffects?.contentReplaced()
                refreshLanguage()
            }
            titleBar?.layoutParams?.height = chromeHeightPx
            (titleEffects?.parent as? View)?.layoutParams?.height = chromeHeightPx
        }
        fitWindowContent()
        updateImmersiveControls()
    }

    private fun buildResizeHud() {
        resizeHud.apply {
            visibility = View.GONE
            alpha = 0f
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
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
        resizeHud.apply {
            visibility = View.VISIBLE
            animate().cancel()
            animate()
                .alpha(1f)
                .setDuration(AppMotion.duration(context, ResizeHudFadeInMs))
                .setInterpolator(MotionTokens.EaseOut)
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
        resizeHud.animate().cancel()
        resizeHud.animate()
            .alpha(0f)
            .setDuration(AppMotion.duration(context, ResizeHudFadeOutMs))
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction { if (!resizeHudVisible) resizeHud.visibility = View.GONE }
            .start()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (titleBar != null && !dialogStyle) {
            val available = MeasureSpec.getSize(widthMeasureSpec)
            // Keep the title and fullscreen button reachable in narrow tiles.
            // The title menu always includes minimize, fullscreen and close.
            minimizeButton?.visibility = if (available >= dp(192)) VISIBLE else GONE
            closeButton?.visibility = if (available >= dp(156)) VISIBLE else GONE
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun buildTitleBar(): LinearLayout = LinearLayout(context).apply {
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
            contentDescription = context.desktopText("窗口标题与操作菜单")
            setOnClickListener { showActionMenu(this) }
            setOnTouchListener { view, event -> handleTouch(view, event) }
            if (icon != null) {
                addView(ImageView(context).apply {
                    setImageDrawable(icon)
                    titleIcon = this
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = context.desktopText("窗口应用图标")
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
        addView(titleArea, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addWindowButtons()
    }

    private fun LinearLayout.addWindowButtons() {
        fun action(iconRes: Int, description: String, destructive: Boolean = false, click: () -> Unit): ImageButton =
            ImageButton(context).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    if (destructive) Material3Tokens.Error else Material3Tokens.OnSurfaceVariant,
                )
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = context.desktopText(description)
                setOnClickListener { click() }
            }
        addView(action(R.drawable.ic_minimize_24, "最小化") {
            onMinimizeRequested(this@BorderlessDesktopWindow.windowId)
        }.also { minimizeButton = it }, LinearLayout.LayoutParams(dp(36), dp(36)))
        if (!dialogStyle) {
            val button = action(R.drawable.ic_fullscreen_24, "全屏") { onFullscreenRequested(this@BorderlessDesktopWindow.windowId) }
            fullscreenButton = button
            addView(button, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        addView(action(R.drawable.ic_close_24, "关闭", destructive = true) {
            onCloseRequested(this@BorderlessDesktopWindow.windowId)
        }.also { closeButton = it }, LinearLayout.LayoutParams(dp(36), dp(36)))
    }
    fun enforceVisualPolicy() {
        if (!dialogStyle) return
        translationZ = 0f
        stateListAnimator = null
    }

    fun setTitleBarEffects(blurEnabled: Boolean, blurRadiusDp: Int, reflectionEnabled: Boolean) {
        val effects = titleEffects ?: return
        effects.setEffects(blurEnabled, blurRadiusDp, reflectionEnabled)
        refreshTitleSurface()
    }

    private fun refreshTitleSurface() {
        val effects = titleEffects ?: return
        val enabled = effects.hasEffects()
        updateImmersiveControls()
        titleBar?.background = titlePaper ?: if (effects.reflectsContent()) null else Material3Tokens.surface(
            if (enabled) Color.TRANSPARENT else Material3Tokens.SurfaceContainerHigh,
            dp(DesktopShape.RADIUS_DP), Material3Tokens.OutlineVariant, 1,
        )
    }

    internal fun setWindowCorners(radiusDp: Int) {
        if (dialogStyle) return
        appRadiusDp = radiusDp
        fitWindowContent()
    }

    private fun applyCorners(edge: Boolean) {
        if (dialogStyle) return
        val radius = if (edge) 0f else dp(appRadiusDp).toFloat()
        val frame = background as? android.graphics.drawable.GradientDrawable
        frame?.cornerRadius = radius
        val content = contentHost.getChildAt(0)
        (content?.background as? android.graphics.drawable.GradientDrawable)?.cornerRadius = 0f
        content?.invalidateOutline()
        invalidateOutline()
    }

    internal fun visibleCornerRadius(): Float {
        if (fullscreen || mobileFullscreenActive) return 0f
        val outline = background as? android.graphics.drawable.GradientDrawable
        val frame = outline?.cornerRadius ?: DesktopShape.px(context).toFloat()
        if (!dialogStyle || outline?.alpha != 0) return frame
        val content = contentHost.getChildAt(0)
        val inner = content?.background as? android.graphics.drawable.GradientDrawable
        return if (content?.clipToOutline == true && inner != null) maxOf(frame, inner.cornerRadius) else frame
    }

    fun setContent(content: View) {
        (content.parent as? ViewGroup)?.removeView(content)
        contentHost.removeAllViews()
        contentHost.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        titleEffects?.contentReplaced()
        refreshTitleSurface()
    }

    /** 需求 17：在应用内容之上再叠一层（例如键位映射覆盖层），不影响 setContent 的清理。 */
    private var contentOverlay: View? = null

    fun setContentOverlay(view: View?) {
        contentOverlay?.let { contentHost.removeView(it) }
        contentOverlay = view
        if (view != null) {
            (view.parent as? ViewGroup)?.removeView(view)
            contentHost.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            view.bringToFront()
        }
    }

    fun currentContentOverlay(): View? = contentOverlay

    /**
     * 把窗口内容坐标系（应用自身内容左上角为原点）的点击换算成窗口 View 本地坐标。
     *
     * 只补偿本窗口壳层的偏移：标题栏 chromeHeight 与 contentHost 的 padding。
     * 内嵌 SurfaceView 由应用自身按缩放居中产生的 letterbox（黑边）无法跨进程感知，
     * 应用内部自有坐标体系仍由应用自身负责。
     */
    fun contentPointToLocal(x: Int, y: Int): PointF =
        PointF(x + contentHost.paddingLeft.toFloat(), contentTopInsetPx() + contentHost.paddingTop + y.toFloat())

    /** 需求 01：冻结时盖在内容层上的最后一帧静态图（仅遮住内容，不动标题栏/操作手柄）。 */
    private var freezeOverlay: ImageView? = null

    fun showFreezeOverlay(frame: android.graphics.Bitmap) {
        val overlay = freezeOverlay ?: ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            contentHost.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            freezeOverlay = this
        }
        overlay.setImageBitmap(frame)
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    fun clearFreezeOverlay() {
        val overlay = freezeOverlay ?: return
        overlay.setImageDrawable(null)
        overlay.visibility = View.GONE
    }

    internal fun refreshTitleIcon(resolve: () -> Drawable) {
        titleIcon?.setImageDrawable(resolve())
    }

    fun updateTitle(value: String) {
        title = value
        titleLabel?.text = value.ifBlank { "Androiddesktop" }
    }

    fun constrainedWindowBounds(bounds: Rect): Rect {
        val parentWidth = (parent as? View)?.width ?: 0
        val parentHeight = (parent as? View)?.height ?: 0
        val width = bounds.width().coerceAtLeast(effectiveMinWidthPx).let {
            if (parentWidth > 0) it.coerceAtMost(parentWidth) else it
        }
        val height = bounds.height().coerceAtLeast(effectiveMinHeightPx).let {
            if (parentHeight > 0) it.coerceAtMost(parentHeight) else it
        }
        val maxLeft = (parentWidth - width).coerceAtLeast(0)
        val maxTop = (parentHeight - height).coerceAtLeast(0)
        val left = if (parentWidth > 0) bounds.left.coerceIn(0, maxLeft) else bounds.left.coerceAtLeast(0)
        val top = if (parentHeight > 0) bounds.top.coerceIn(0, maxTop) else bounds.top.coerceAtLeast(0)
        return Rect(left, top, left + width, top + height)
    }

    fun applyWindowBounds(bounds: Rect, notify: Boolean = true) {
        commitDragPreview()
        val constrained = constrainedWindowBounds(bounds)
        val existing = layoutParams as? FrameLayout.LayoutParams
        if (existing != null &&
            existing.width == constrained.width() && existing.height == constrained.height() &&
            existing.leftMargin == constrained.left && existing.topMargin == constrained.top
        ) {
            if (notify) notifyBoundsChanged()
            return
        }
        val params = existing ?: FrameLayout.LayoutParams(constrained.width(), constrained.height())
        params.width = constrained.width()
        params.height = constrained.height()
        params.leftMargin = constrained.left
        params.topMargin = constrained.top
        layoutParams = params
        // 手动放大后逐步恢复常规下限；比例预设先放宽再提交，因此这里只会保留不高于默认值的结果。
        if (!dialogStyle) {
            relaxedMinWidthPx = minOf(minWidthPx, constrained.width())
            relaxedMinHeightPx = minOf(minHeightPx, constrained.height())
        }
        if (notify) notifyBoundsChanged()
    }

    fun applyWindowPosition(left: Int, top: Int, notify: Boolean = true) {
        commitDragPreview()
        val params = layoutParams as? FrameLayout.LayoutParams ?: return
        val parentView = parent as? View ?: return
        val bounds = currentBounds()
        params.leftMargin = left.coerceIn(0, (parentView.width - bounds.width()).coerceAtLeast(0))
        params.topMargin = top.coerceIn(0, (parentView.height - bounds.height()).coerceAtLeast(0))
        layoutParams = params
        if (notify) notifyBoundsChanged()
    }

    /**
     * Handle drag: reuse the already rasterized window while moving. Only a
     * single layout pass is requested on release instead of one per touch move.
     */
    private fun moveWindowFromHandle(left: Int, top: Int) {
        if (!fastDragTranslation()) {
            commitDragPreview()
            applyWindowPosition(left, top)
            return
        }
        val params = layoutParams as? FrameLayout.LayoutParams ?: return
        val parentView = parent as? View ?: return
        val bounds = currentBounds()
        val targetLeft = left.coerceIn(0, (parentView.width - bounds.width()).coerceAtLeast(0))
        val targetTop = top.coerceIn(0, (parentView.height - bounds.height()).coerceAtLeast(0))
        translationX = (targetLeft - params.leftMargin).toFloat()
        translationY = (targetTop - params.topMargin).toFloat()
        val target = dragPreviewBounds ?: Rect()
        target.set(targetLeft, targetTop, targetLeft + bounds.width(), targetTop + bounds.height())
        dragPreviewBounds = target
        onBoundsChanged(windowId, Rect(target))
    }

    private fun commitDragPreview(): Boolean {
        val target = dragPreviewBounds ?: return false
        val params = layoutParams as? FrameLayout.LayoutParams ?: return false
        dragPreviewBounds = null
        translationX = 0f
        translationY = 0f
        if (params.leftMargin != target.left || params.topMargin != target.top) {
            params.leftMargin = target.left
            params.topMargin = target.top
            layoutParams = params
        }
        return true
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
        if (fullscreen == value) return
        pendingResizeEdges = 0
        fullscreen = value
        fitWindowContent()
        invalidate()
        fullscreenButton?.contentDescription = context.desktopText(if (value) "退出全屏" else "全屏")
        updateImmersiveControls()
        updateHandleDescription()
    }

    fun setMediaToolsVisible(visible: Boolean) {
        if (mediaToolsVisible == visible) return
        mediaToolsVisible = visible
        fitWindowContent()
        updateImmersiveControls()
    }

    private fun insetTarget(): View {
        val surface = contentHost.getChildAt(0) as? HostedAppSurface
        return if (surface == null || surface.getChildAt(0) is EmbeddedAppSurfaceView) contentHost else surface
    }

    fun applyMobileInsets(safe: Rect) {
        if (!mobileFullscreenActive) return
        insetTarget().setPadding(safe.left, safe.top, safe.right, safe.bottom)
    }

    fun setMobileFullscreenMode(value: Boolean) {
        if (mobileFullscreenActive == value) return
        mobileFullscreenActive = value
        if (!value) insetTarget().setPadding(0, 0, 0, 0)
        invalidate()
        fitWindowContent()
        updateImmersiveControls()
    }

    private fun fitWindowContent() {
        val edge = mobileFullscreenActive || fullscreen
        val params = contentHost.layoutParams as LayoutParams
        val inset = contentTopInsetPx()
        if (params.topMargin != inset) {
            params.topMargin = inset
            contentHost.layoutParams = params
        }
        applyCorners(edge)
        contentHost.getChildAt(0)?.clipToOutline = !edge && dialogStyle
        clipToOutline = !edge
    }

    fun setDialogChromeVisible(visible: Boolean) {
        if (!dialogStyle || dialogChromeVisible == visible) return
        dialogChromeVisible = visible
        titleBar?.visibility = if (visible) View.VISIBLE else View.GONE
        val params = contentHost.layoutParams as LayoutParams
        params.topMargin = contentTopInsetPx()
        contentHost.layoutParams = params
        updateImmersiveControls()
    }

    private fun updateImmersiveControls() {
        val visible = !mobileFullscreenActive && dialogChromeVisible
        val showTitle = contentTopInsetPx() > 0
        titleBar?.visibility = if (showTitle) View.VISIBLE else View.GONE
        titleEffects?.let { it.visibility = if (showTitle && it.hasEffects()) View.VISIBLE else View.GONE }
        handle.visibility = if (visible && chromeStyle == DesktopWindowChromeStyle.Handle) View.VISIBLE else View.GONE
    }

    fun setFreeformEnabled(value: Boolean) {
        if (freeformEnabled == value) return
        pendingResizeEdges = 0
        freeformEnabled = value
        if (!value) setLockedAspect(null)
        onFloatingChanged?.invoke(value)
        resizeEdges = 0
        invalidate()
        updateHandleDescription()
    }

    fun applyRuleBounds(bounds: Rect) {
        val width = bounds.width()
        val height = bounds.height()
        val existing = layoutParams as? FrameLayout.LayoutParams
        if (existing != null &&
            existing.width == width && existing.height == height &&
            existing.leftMargin == bounds.left && existing.topMargin == bounds.top
        ) return
        val params = existing ?: FrameLayout.LayoutParams(width, height)
        params.width = width
        params.height = height
        params.leftMargin = bounds.left
        params.topMargin = bounds.top
        layoutParams = params
    }

    internal fun refreshLanguage() {
        updateHandleDescription()
        minimizeButton?.contentDescription = context.desktopText("最小化")
        fullscreenButton?.contentDescription = context.desktopText(if (fullscreen) "退出全屏" else "全屏")
        closeButton?.contentDescription = context.desktopText("关闭")
    }

    private fun updateHandleDescription() {
        handle.contentDescription = context.desktopText(when {
            fullscreen -> "窗口操作：当前全屏，点击打开最小化、全屏还原、关闭菜单"
            freeformEnabled -> "窗口操作：自由模式，拖动移动，点击打开最小化、全屏、关闭菜单"
            else -> "拖动手柄可插入其他列或拆成新列，点击打开窗口菜单"
        })
    }


    fun dismissActionMenu() {
        actionMenu?.dismiss()
        actionMenu = null
        KotlinDesignActionMenu.dismissActive()
    }

    private val focusAfterTouch = Runnable {
        if (isShown) onFocusRequested(windowId)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL || event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            onInputAttempt?.invoke(windowId)
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) onInputAttempt?.invoke(windowId)
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE && pendingResizeEdges != 0 && resizeIntent(event)) {
            // A scrolling child can disallow interception; a deliberate edge drag takes priority.
            super.requestDisallowInterceptTouchEvent(false)
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) NiriWindowMotion.finishRestoreOnInput(this)
        // Reattach the input target before Android hit-tests a frozen window.
        val waking = event.actionMasked == MotionEvent.ACTION_DOWN && freezeOverlay?.visibility == View.VISIBLE
        if (waking) {
            if (onSecondaryWake != null && (parent as? NiriWindowLayer)?.ownsFocusGesture(event) == false) {
                onSecondaryWake.invoke(windowId)
            } else onFocusRequested(windowId)
        }
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pendingResizeEdges = 0
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (!waking && (parent as? NiriWindowLayer)?.ownsFocusGesture(event) != false) {
                post(focusAfterTouch)
            }
            // DesktopSwipe takes over the stream. A delayed focus would reopen the old workspace.
            MotionEvent.ACTION_CANCEL -> removeCallbacks(focusAfterTouch)
        }
        return handled
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        // Android can send a final MOVE outside the old child's bounds before HOVER_EXIT.
        val target = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT &&
            event.x >= 0f && event.y >= 0f && event.x < width && event.y < height &&
            onPointerHover?.invoke(this) == true
        return super.dispatchHoverEvent(event) || target
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!canResize) {
            // 不允许改尺寸时，边缘仍交给内部 View 正常点击/滚动。
            pendingResizeEdges = 0
            return super.onInterceptTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pendingResizeEdges = detectResizeEdges(event.x, event.y)
                if (pendingResizeEdges != 0) {
                    resizeDownRawX = event.rawX
                    resizeDownRawY = event.rawY
                    resizeStartBounds = currentBounds()
                    // Claim the strip before the title schedules a long press or starts moving.
                    if (titleBar?.visibility == View.VISIBLE && event.y < topResizeStripPx) return true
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
        if (!canResize && resizeEdges == 0) {
            pendingResizeEdges = 0
            return super.onTouchEvent(event)
        }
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
                onInteractiveResizeEnd(windowId)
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
        onInteractiveResizeStart(windowId)
        showResizeHud()
        dismissActionMenu()
        parent?.requestDisallowInterceptTouchEvent(true)
        resizeFromPointer(event.rawX, event.rawY)
        updateResizeHud()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(openHeldMenu)
        heldAnchor = null
        tiledMove?.detach(this)
        commitDragPreview()
        dismissActionMenu()
        resizeHud.animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            removeCallbacks(openHeldMenu)
            heldAnchor = null
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dismissActionMenu()
                NiriWindowMotion.cancelBounds(this)
                onFocusRequested(windowId)
                view.requestFocus()
                val bounds = currentBounds()
                handleDownRawX = event.rawX
                handleDownRawY = event.rawY
                handleStartLeft = bounds.left
                handleStartTop = bounds.top
                handleMoved = false
                tiledPress = !freeformEnabled && !fullscreen
                ignoreHandle = false
                heldAnchor = view
                postDelayed(openHeldMenu, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (tiledPress) {
                ignoreHandle = true
                tiledMove?.cancel()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (ignoreHandle) return true
                val dx = event.rawX - handleDownRawX
                val dy = event.rawY - handleDownRawY
                if (!handleMoved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) handleMoved = true
                if (fullscreen) return true
                if (handleMoved && tiledPress) {
                    ignoreHandle = tiledMove?.move(this, event.rawX, event.rawY, dx, dy) != true
                } else if (handleMoved && freeformEnabled) {
                    val left = handleStartLeft + dx.roundToInt()
                    val top = handleStartTop + dy.roundToInt()
                    moveWindowFromHandle(left, top)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (ignoreHandle) return true
                if (!handleMoved) {
                    view.performClick()
                } else if (tiledPress) {
                    tiledMove?.drop(this, event.rawX, event.rawY)
                } else {
                    commitDragPreview()
                    notifyBoundsChanged()
                    onMoveFinished(windowId, currentBounds())
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (tiledPress) tiledMove?.cancel()
                if (commitDragPreview()) notifyBoundsChanged()
                return true
            }
        }
        return false
    }

    internal fun cancelTiledPress() {
        ignoreHandle = true
    }

    private fun showActionMenu(anchor: View = handle) {
        dismissActionMenu()
        androidx.core.view.ViewCompat.getWindowInsetsController(anchor)
            ?.hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        val items = buildList {
            addAll(windowActionItems(windowId))
            add(KotlinDesignActionMenu.Item(1, context.desktopText("最小化"), groupId = 10, iconRes = R.drawable.ic_minimize_24) {
                android.util.Log.i("AndroiddesktopMotion", "action minimize windowId=$windowId")
                onMinimizeRequested(this@BorderlessDesktopWindow.windowId)
            })

            if (!dialogStyle) {
                add(KotlinDesignActionMenu.Item(2, context.desktopText(if (fullscreen) "退出全屏" else "全屏"), groupId = 10, iconRes = R.drawable.ic_fullscreen_24) { onFullscreenRequested(this@BorderlessDesktopWindow.windowId) })
            }
            add(KotlinDesignActionMenu.Item(3, context.desktopText("关闭"), groupId = 11, iconRes = R.drawable.ic_close_24, destructive = true) {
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

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): android.view.PointerIcon? {
        if (canResize && event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE) {
            val edges = detectResizeEdges(event.getX(pointerIndex), event.getY(pointerIndex))
            resizePointer(context, edges and EDGE_LEFT != 0, edges and EDGE_TOP != 0,
                edges and EDGE_RIGHT != 0, edges and EDGE_BOTTOM != 0)?.let { return it }
        }
        return super.onResolvePointerIcon(event, pointerIndex)
    }

    private val topResizeStripPx get() = minOf(edgeHitPx, dp(WindowResizeTrigger.MIN_DP))

    private inline fun forEachTitleControl(exclude: (Int, Int, Int, Int) -> Unit) {
        val bar = titleBar ?: return
        if (bar.visibility != View.VISIBLE) return
        for (index in 0 until bar.childCount) {
            val child = bar.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            // Only the draggable title gives up its top strip. Buttons keep their full bounds.
            val top = if (child is ImageButton) child.top else child.top + topResizeStripPx
            exclude(bar.left + child.left, bar.top + top, bar.left + child.right, bar.top + child.bottom)
        }
    }

    private fun detectResizeEdges(localX: Float, localY: Float): Int {
        forEachTitleControl { left, top, right, bottom ->
            if (localX >= left && localX < right && localY >= top && localY < bottom) return 0
        }
        var result = 0
        val edge = edgeHitPx
        val inHandleZone = handle.visibility == View.VISIBLE && localY <= handleHitHeight && abs(localX - width / 2f) <= handleHalfWidth
        if (localX <= edge) result = result or EDGE_LEFT
        if (localX >= width - edge) result = result or EDGE_RIGHT
        if (localY <= edge && !inHandleZone) result = result or EDGE_TOP
        if (localY >= height - edge) result = result or EDGE_BOTTOM
        return result
    }

    private fun resizeFromPointer(rawX: Float, rawY: Float) {
        val parentView = parent as? View ?: return
        val aspect = lockedAspect
        if (aspect != null && aspect > 0f && parentView.width > 0 && parentView.height > 0) {
            // 比例锁定：把指针位移投影到内容区比例对角线，参考 paperfly DesktopSession.dragLocked。
            val frame = FloatingWindowGeometry.Frame(
                bounds = FloatingWindowGeometry.Bounds(
                    resizeStartBounds.left, resizeStartBounds.top,
                    resizeStartBounds.width(), resizeStartBounds.height(),
                ),
                chromePx = contentTopInsetPx(),
                parentWidth = parentView.width,
                parentHeight = parentView.height,
                minWidthPx = effectiveMinWidthPx,
                minHeightPx = effectiveMinHeightPx,
            )
            val resized = FloatingWindowGeometry.lockedResize(
                frame, resizeEdges, rawX - resizeDownRawX, rawY - resizeDownRawY, aspect,
            )
            applyWindowBounds(Rect(resized.left, resized.top, resized.right, resized.bottom))
            onUserResize(windowId, resized.width, (resized.height - contentTopInsetPx()).coerceAtLeast(1))
            return
        }
        val dx = (rawX - resizeDownRawX).roundToInt()
        val dy = (rawY - resizeDownRawY).roundToInt()
        val limitWidth = effectiveMinWidthPx
        val limitHeight = effectiveMinHeightPx
        var left = resizeStartBounds.left
        var top = resizeStartBounds.top
        var right = resizeStartBounds.right
        var bottom = resizeStartBounds.bottom

        if (resizeEdges and EDGE_LEFT != 0) left += dx
        if (resizeEdges and EDGE_RIGHT != 0) right += dx
        if (resizeEdges and EDGE_TOP != 0) top += dy
        if (resizeEdges and EDGE_BOTTOM != 0) bottom += dy
        if (right - left < limitWidth) {
            if (resizeEdges and EDGE_LEFT != 0) left = right - limitWidth else right = left + limitWidth
        }
        if (bottom - top < limitHeight) {
            if (resizeEdges and EDGE_TOP != 0) top = bottom - limitHeight else bottom = top + limitHeight
        }

        left = left.coerceAtLeast(0)
        top = top.coerceAtLeast(0)
        right = right.coerceAtMost(parentView.width)
        bottom = bottom.coerceAtMost(parentView.height)
        if (right - left < limitWidth) {
            if (resizeEdges and EDGE_LEFT != 0) left = (right - limitWidth).coerceAtLeast(0)
            else right = (left + limitWidth).coerceAtMost(parentView.width)
        }
        if (bottom - top < limitHeight) {
            if (resizeEdges and EDGE_TOP != 0) top = (bottom - limitHeight).coerceAtLeast(0)
            else bottom = (top + limitHeight).coerceAtMost(parentView.height)
        }
        applyWindowBounds(Rect(left, top, right, bottom))
        onUserResize(windowId, right - left, (bottom - top - contentTopInsetPx()).coerceAtLeast(1))
    }

    private fun notifyBoundsChanged() = onBoundsChanged(windowId, currentBounds())
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private companion object {
        const val EDGE_LEFT = 1
        const val EDGE_TOP = 1 shl 1
        const val EDGE_RIGHT = 1 shl 2
        const val EDGE_BOTTOM = 1 shl 3

        /** 尺寸读数底色透明度（0-255）。 */
        const val ResizeHudBadgeAlpha = 236

        const val ResizeHudFadeInMs = 110L
        const val ResizeHudFadeOutMs = 170L
    }
}
