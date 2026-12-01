package io.github.androiddesktop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import kotlin.math.roundToInt

/**
 * 工作台「移动模式」：可自适应的窗口缩略图栏和主显示区。
 *
 * 真实的窗口内容由 MainActivity 的 windowLayer 合成，本视图只负责窗口缩略图、选中回调与
 * 位置互换动效。切换时用两张临时快照叠层做连续动画：
 * - 选中窗口的快照从缩略图位置放大平移进入主显示区；
 * - 原窗口的快照从主显示区缩小平移落回它自己的缩略图位置。
 * 动画中途再次点击会读取叠层当前几何并重新设定终点，因此可中断、可回退。
 */
class WorkbenchMobileModeView(context: Context) : FrameLayout(context) {

    /** 一个可切换窗口的展示数据；缩略图由外部截图能力填充，允许为空走图标兜底。 */
    data class MobileWindow(
        val windowId: Int,
        val label: String,
        val icon: Drawable? = null,
        val thumbnail: Bitmap? = null,
        val focused: Boolean = false,
        val thumbnailPending: Boolean = false,
    )

    enum class SwitchDestination { EMBEDDED, RETURN_TO_DESKTOP }

    /** 独立任务仅使用窗口身份；内嵌工作台也可使用本视图坐标系的几何。 */
    data class SwitchRequest(
        val windowId: Int,
        val previousWindowId: Int?,
        val thumbRect: RectF,
        val previousThumbRect: RectF?,
        val mainRect: RectF,
        val destination: SwitchDestination = SwitchDestination.EMBEDDED,
    )

    private val rail = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 226),
            dp(26),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
            dp(1).coerceAtLeast(1),
        )
    }
    private val railScroll = ScrollView(context).apply {
        isFillViewport = false
        overScrollMode = OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        addView(rail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val railScrollHorizontal = HorizontalScrollView(context).apply {
        isFillViewport = false
        overScrollMode = OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
    }
    private val mainArea = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
        // 主显示区是真实窗口的落位区域，只能铺一层极淡的描边卡，
        // 否则会盖住下方由 MainActivity 合成的窗口内容。
        background = Material3Tokens.surface(
            Color.TRANSPARENT,
            dp(30),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 96),
            dp(1).coerceAtLeast(1),
        )
    }
    private val mainTitle = TextView(context).apply {
        textSize = 15f
        setTextColor(Material3Tokens.OnSurface)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(dp(18), 0, dp(8), 0)
    }
    private val mainHint = TextView(context).apply {
        text = context.getString(R.string.mobile_workbench_hint)
        textSize = 12.5f
        setTextColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 210))
        gravity = Gravity.CENTER
    }

    private var listener: ((SwitchRequest) -> Unit)? = null
    private var closeListener: (() -> Unit)? = null
    /** 位置互换动效播完后的回调；宿主用它决定何时真正切换/关闭。 */
    private var swapEndListener: (() -> Unit)? = null
    private val swapEndRunnable = Runnable {
        swapPending = false
        swapEndListener?.invoke()
        clearFlying()
    }
    private val closeButton = MaterialButton(context).apply {
        text = context.getString(R.string.mobile_workbench_close)
        contentDescription = context.getString(R.string.workbench_close)
        isAllCaps = false
        minimumWidth = dp(48)
        minWidth = dp(48)
        setOnClickListener { closeListener?.invoke() }
    }
    private var windows: List<MobileWindow> = emptyList()
    private var selectedId: Int? = null
    private var restoredSelectionId: Int? = null
    private var compactRail = false
    private var swapPending = false
    private var mainAreaContent: View? = null
    private data class RailItem(
        val frame: FrameLayout,
        val image: ImageView,
        val label: TextView,
        var thumbnail: Bitmap?,
        var icon: Drawable?,
    )
    private val thumbFrames = linkedMapOf<Int, RailItem>()
    private val flying = linkedMapOf<Int, ImageView>()

    init {
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        // 整层仅做极轻的底色偏色，避免遮挡真实窗口画面。
        setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.PrimaryContainer, 18))
        addView(
            railScroll,
            LayoutParams(dp(RAIL_WIDTH_DP), LayoutParams.MATCH_PARENT, Gravity.START).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
                marginStart = dp(12)
            },
        )
        addView(
            railScrollHorizontal,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(RAIL_HEIGHT_DP), Gravity.BOTTOM).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                bottomMargin = dp(12)
            },
        )
        addView(
            mainArea,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(RAIL_WIDTH_DP + 24)
                topMargin = dp(12)
                bottomMargin = dp(12)
                marginEnd = dp(12)
            },
        )
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(mainTitle, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(closeButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        }
        mainArea.addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(56), Gravity.TOP))
        mainArea.addView(mainHint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 外层已扣除系统栏和刘海，按这次可用空间先选栏位，再测量主区和缩略图。
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val availableHeight = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        val compact = availableWidth < dp(400) || (availableWidth < dp(520) && availableHeight > availableWidth)
        if (compact != compactRail) {
            val focusedId = thumbFrames.entries.firstOrNull { it.value.frame.hasFocus() }?.key
            compactRail = compact
            (rail.parent as? ViewGroup)?.removeView(rail)
            rail.orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (compact) {
                railScrollHorizontal.addView(rail, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            } else {
                railScroll.addView(rail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            railScroll.visibility = if (compact) View.GONE else View.VISIBLE
            railScrollHorizontal.visibility = if (compact) View.VISIBLE else View.GONE
            mainArea.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                marginStart = dp(if (compact) 12 else RAIL_WIDTH_DP + 24)
                marginEnd = dp(12)
                topMargin = dp(12)
                bottomMargin = dp(if (compact) RAIL_HEIGHT_DP + 24 else 12)
            }
            updateRailItemLayout()
            focusedId?.let { thumbFrames[it]?.frame?.requestFocus() }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (swapPending && (w != oldw || h != oldh)) {
            removeCallbacks(swapEndRunnable)
            post(swapEndRunnable)
        }
    }

    fun setOnSwitchListener(callback: (SwitchRequest) -> Unit) {
        listener = callback
    }

    fun setOnCloseListener(callback: () -> Unit) {
        closeListener = callback
    }

    fun setCloseLabel(label: CharSequence) {
        closeButton.text = label
        closeButton.contentDescription = label
    }

    fun setOnSwapEndListener(callback: () -> Unit) {
        swapEndListener = callback
    }

    /** 当前选中的窗口（主区应展示它的画面）。 */
    fun selectedWindow(): MobileWindow? = windows.firstOrNull { it.windowId == selectedId }

    fun restoreSelectedWindow(windowId: Int?) {
        restoredSelectionId = windowId
    }

    /** 刷新窗口列表；保留当前选中项，初次选择桌面焦点窗口。 */
    fun setWindows(next: List<MobileWindow>) {
        windows = next
        if (windows.isNotEmpty() && windows.none { it.windowId == selectedId }) {
            selectedId = windows.firstOrNull { it.windowId == restoredSelectionId }?.windowId
                ?: windows.firstOrNull { it.focused }?.windowId
                ?: windows.first().windowId
            restoredSelectionId = null
        }
        renderRail()
        renderMainPlaceholder()
    }

    /** 主显示区相对本视图的矩形，宿主负责换算到窗口容器坐标。 */
    fun mainAreaRect(): RectF {
        val origin = IntArray(2).also(::getLocationInWindow)
        val own = IntArray(2).also(mainArea::getLocationInWindow)
        return RectF(
            (own[0] - origin[0]).toFloat(),
            (own[1] - origin[1]).toFloat(),
            (own[0] - origin[0] + mainArea.width).toFloat(),
            (own[1] - origin[1] + mainArea.height).toFloat(),
        )
    }

    /**
     * 把「主显示区内容」交给主代理注入。
     *
     * 移动模式自身只画缩略图列与主区边框；真实窗口内容由 MainActivity 决定：
     * - 若把 WorkbenchMobileModeView 放在 windowLayer 之下，主区保持透明即可露出真实窗口；
     * - 若必须叠在 windowLayer 之上，可调用本方法注入一个承载层（例如 TextureView/快照）。
     */
    fun attachMainAreaContent(content: View?) {
        mainAreaContent?.let { mainArea.removeView(it) }
        mainAreaContent = content
        // 有真实内容（或占位文案）时隐藏默认提示，避免两段文字叠在一起。
        mainHint.visibility = if (content == null) View.VISIBLE else View.GONE
        if (content != null) {
            mainArea.addView(
                content,
                0,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                    topMargin = dp(56)
                },
            )
        }
    }

    fun open() {
        animate().cancel()
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            alpha = 0f
        }
        animate().alpha(1f).setDuration(AppMotion.duration(context, 200L))
            .setInterpolator(MotionTokens.EaseOut).start()
        renderRail()
    }

    fun close() {
        if (visibility != View.VISIBLE) return
        cancelSwitch()
        animate().cancel()
        animate()
            .alpha(0f)
            .setDuration(AppMotion.duration(context, 160L))
            .withEndAction {
                visibility = View.GONE
                alpha = 1f
                clearFlying()
            }
            .start()
    }

    fun isOpen(): Boolean = visibility == View.VISIBLE

    fun release() {
        animate().cancel()
        cancelSwitch()
        thumbFrames.clear()
        listener = null
        closeListener = null
        swapEndListener = null
    }

    fun cancelSwitch() {
        removeCallbacks(swapEndRunnable)
        swapPending = false
        clearFlying()
    }

    private fun renderRail() {
        if (thumbFrames.keys.toList() != windows.map { it.windowId }) {
            val focusedId = thumbFrames.entries.firstOrNull { it.value.frame.hasFocus() }?.key
            rail.removeAllViews()
            thumbFrames.clear()
            windows.forEach { window ->
                val frame = FrameLayout(context).apply {
                    clipToOutline = true
                    outlineProvider = roundOutline(dp(14))
                    isClickable = true
                    isFocusable = true
                    accessibilityDelegate = object : View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(host, info)
                            info.className = android.widget.Button::class.java.name
                        }
                    }
                    setOnFocusChangeListener { _, _ -> updateRailAppearance(this) }
                    setOnClickListener { selectWindow(window.windowId) }
                }
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                frame.addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                val label = TextView(context).apply {
                    textSize = 9.5f
                    setTextColor(Material3Tokens.OnSurface)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                    setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainer, 235))
                    setPadding(dp(4), dp(2), dp(4), dp(2))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                frame.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                rail.addView(frame)
                thumbFrames[window.windowId] = RailItem(frame, image, label, null, null)
            }
            updateRailItemLayout()
            focusedId?.let { thumbFrames[it]?.frame?.requestFocus() }
        }
        windows.forEach { window ->
            val item = thumbFrames[window.windowId] ?: return@forEach
            val selected = window.windowId == selectedId
            val selectionChanged = item.frame.isSelected != selected
            if (selectionChanged) {
                item.frame.isSelected = selected
                ViewCompat.setStateDescription(
                    item.frame,
                    if (selected) context.getString(R.string.mobile_workbench_selected) else null,
                )
            }
            if (item.frame.background == null || selectionChanged) updateRailAppearance(item.frame)
            if (item.frame.contentDescription != window.label) item.frame.contentDescription = window.label
            if (item.label.text != window.label) item.label.text = window.label
            if (item.thumbnail !== window.thumbnail || item.icon !== window.icon) {
                item.thumbnail = window.thumbnail
                item.icon = window.icon
                item.image.scaleType = if (window.thumbnail == null) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
                if (window.thumbnail != null) item.image.setImageBitmap(window.thumbnail)
                else item.image.setImageDrawable(window.icon)
            }
        }
    }

    private fun updateRailItemLayout() {
        thumbFrames.values.forEach { item ->
            item.frame.layoutParams = LinearLayout.LayoutParams(
                dp(RAIL_THUMB_WIDTH_DP), dp(RAIL_THUMB_HEIGHT_DP),
            ).apply {
                if (compactRail) marginEnd = dp(8) else bottomMargin = dp(8)
            }
        }
    }

    private fun updateRailAppearance(frame: FrameLayout) {
        val highlighted = frame.isSelected || frame.hasFocus()
        frame.background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(
                if (frame.isSelected) Material3Tokens.PrimaryContainer else Material3Tokens.SurfaceContainer,
                235,
            ),
            dp(14),
            ColorUtils.setAlphaComponent(
                if (highlighted) Material3Tokens.Primary else Material3Tokens.OutlineVariant,
                if (highlighted) 210 else 90,
            ),
            dp(if (highlighted) 2 else 1).coerceAtLeast(1),
        )
    }

    private fun renderMainPlaceholder() {
        val current = windows.firstOrNull { it.windowId == selectedId }
        mainTitle.text = current?.label ?: context.getString(R.string.mobile_workbench_title)
        mainHint.visibility = if (current == null && mainAreaContent == null) View.VISIBLE else View.GONE
    }

    private fun selectWindow(windowId: Int) {
        val previous = selectedId
        val previousThumb = previous?.let(::thumbRect)
        val incomingThumb = thumbRect(windowId)
        val main = mainAreaRect()
        val sameWindow = windowId == selectedId
        if (!sameWindow) selectedId = windowId
        renderRail()
        renderMainPlaceholder()
        removeCallbacks(swapEndRunnable)
        swapPending = true
        if (!sameWindow && incomingThumb != null && main.width() > 1f && !AppMotion.reducedMotion(context)) {
            playSwap(windowId, previous, incomingThumb, previousThumb, main)
            postDelayed(swapEndRunnable, AppMotion.duration(context, SWAP_DURATION_MS))
        } else {
            clearFlying()
            post(swapEndRunnable)
        }
        listener?.invoke(
            SwitchRequest(
                windowId = windowId,
                previousWindowId = if (sameWindow) null else previous,
                thumbRect = incomingThumb ?: RectF(main),
                previousThumbRect = if (sameWindow) null else previousThumb,
                mainRect = main,
            ),
        )
    }

    /**
     * 位置互换动效：入方向缩略图→主区，出方向主区→缩略图。
     * 中途改选时保留当前叠层几何并重新设定终点。
     */
    private fun playSwap(
        incomingId: Int,
        outgoingId: Int?,
        incomingThumb: RectF,
        outgoingThumb: RectF?,
        main: RectF,
    ) {
        val incomingBitmap = windows.firstOrNull { it.windowId == incomingId }?.thumbnail
        val outgoingBitmap = outgoingId?.let { id -> windows.firstOrNull { it.windowId == id }?.thumbnail }
        val duration = AppMotion.duration(context, SWAP_DURATION_MS)
        val activeIds = setOfNotNull(incomingId, outgoingId)
        flying.filterKeys { it !in activeIds }.values.toList().forEach(::removeOverlay)
        if (outgoingId != null && outgoingThumb != null && outgoingBitmap != null) {
            val flyingOut = flying[outgoingId] ?: snapshotOverlay(outgoingId, outgoingBitmap, main)
            flyingOut.animate().cancel()
            val base = flyingOut.layoutParams as LayoutParams
            flyingOut.animate()
                .translationX(outgoingThumb.left - base.leftMargin)
                .translationY(outgoingThumb.top - base.topMargin)
                .scaleX(outgoingThumb.width() / flyingOut.layoutParams.width.coerceAtLeast(1))
                .scaleY(outgoingThumb.height() / flyingOut.layoutParams.height.coerceAtLeast(1))
                .setDuration(duration)
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
        if (incomingBitmap != null) {
            val flyingIn = flying[incomingId] ?: snapshotOverlay(incomingId, incomingBitmap, incomingThumb)
            flyingIn.animate().cancel()
            val base = flyingIn.layoutParams as LayoutParams
            flyingIn.animate()
                .translationX(main.left - base.leftMargin)
                .translationY(main.top - base.topMargin)
                .scaleX(main.width() / flyingIn.layoutParams.width.coerceAtLeast(1))
                .scaleY(main.height() / flyingIn.layoutParams.height.coerceAtLeast(1))
                .setDuration(duration)
                .setInterpolator(MotionTokens.EaseOut)
                .start()
        }
    }

    private fun snapshotOverlay(windowId: Int, bitmap: Bitmap, rect: RectF): ImageView {
        val overlay = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(bitmap)
            pivotX = 0f
            pivotY = 0f
            elevation = dp(18).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            overlay,
            LayoutParams(rect.width().roundToInt().coerceAtLeast(1), rect.height().roundToInt().coerceAtLeast(1)).apply {
                leftMargin = rect.left.roundToInt()
                topMargin = rect.top.roundToInt()
            },
        )
        flying[windowId] = overlay
        return overlay
    }

    private fun removeOverlay(overlay: ImageView) {
        flying.entries.removeAll { it.value === overlay }
        overlay.animate().cancel()
        removeView(overlay)
        overlay.setImageDrawable(null)
    }

    private fun clearFlying() {
        flying.values.toList().forEach(::removeOverlay)
    }

    /** 缩略图在本视图坐标系中的矩形；未布局时返回 null。 */
    private fun thumbRect(windowId: Int): RectF? {
        val frame = thumbFrames[windowId]?.frame ?: return null
        if (frame.width <= 0 || frame.height <= 0) return null
        val origin = IntArray(2).also(::getLocationInWindow)
        val at = IntArray(2).also(frame::getLocationInWindow)
        return RectF(
            (at[0] - origin[0]).toFloat(),
            (at[1] - origin[1]).toFloat(),
            (at[0] - origin[0] + frame.width).toFloat(),
            (at[1] - origin[1] + frame.height).toFloat(),
        )
    }

    private fun roundOutline(radiusPx: Int) = object : ViewOutlineProvider() {
        override fun getOutline(target: View, outline: Outline) {
            outline.setRoundRect(0, 0, target.width, target.height, radiusPx.toFloat())
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val RAIL_WIDTH_DP = 124
        const val RAIL_THUMB_WIDTH_DP = 104
        const val RAIL_THUMB_HEIGHT_DP = 58
        const val RAIL_HEIGHT_DP = 80
        const val SWAP_DURATION_MS = 250L
    }
}

/**
 * 移动模式缩略图抓取：优先走内嵌 Surface 的 PixelCopy（真实应用画面），
 * 普通 View 用软件绘制快照，都没有时回落 null 由调用方显示应用图标。
 */
internal object WorkbenchThumbnailCapture {

    /** 找到窗口树里的内嵌 Surface，沿用项目已有的预览抓帧通道。 */
    private fun findEmbedded(view: View): EmbeddedAppSurfaceView? {
        if (view is EmbeddedAppSurfaceView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findEmbedded(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    fun capture(windowView: View, targetWidth: Int, targetHeight: Int, onCaptured: (Bitmap?) -> Unit) {
        val width = targetWidth.coerceIn(1, 1280)
        val height = targetHeight.coerceIn(1, 1280)
        if (windowView.width <= 0 || windowView.height <= 0) {
            onCaptured(null)
            return
        }
        val embedded = findEmbedded(windowView)
        if (embedded != null) {
            embedded.capturePreviewPixels(width, height) { pixels ->
                if (pixels == null) {
                    onCaptured(drawWindow(windowView, width, height))
                } else if (pixels.callerOwned) {
                    // 快照列表和显示中的 ImageView 共用这张位图。
                    onCaptured(pixels.bitmap)
                } else {
                    // 复制上游缓存帧，工作台的预览可以独立于上游位图的回收时机。
                    val copy = runCatching { pixels.bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                    onCaptured(copy)
                }
            }
            return
        }
        onCaptured(drawWindow(windowView, width, height))
    }

    private fun drawWindow(view: View, width: Int, height: Int): Bitmap? = try {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.scale(width.toFloat() / view.width, height.toFloat() / view.height)
        view.draw(canvas)
        bitmap
    } catch (_: Exception) {
        null
    }
}
