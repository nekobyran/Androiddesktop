package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 移动桌面的空白长按编辑层。
 *
 * 壁纸模糊和整页缩放由宿主协作完成，这里只负责选择状态、顶部浮动胶囊和勾选反馈。
 */
class MobileDesktopSelection(
    private val context: Context,
    private val layer: FrameLayout,
    private val overlayLayer: FrameLayout,
    private val store: DesktopItemStore,
    private val itemViews: () -> Map<String, View>,
    private val selectableRecords: () -> List<DesktopItemRecord>,
    private val dialogHost: DesktopMaterialDialogHost,
    private val onSelectionChanged: (Set<String>) -> Unit,
    private val onRefresh: () -> Unit,
    private val onArrange: () -> Unit,
    private val onDelete: (List<DesktopItemRecord>) -> Unit,
    private val onAddMobileWidget: () -> Unit,
    private val openHomeSettings: (String, String?) -> Unit,
    private val onBackdropBlurChanged: (Boolean) -> Unit,
) {
    var isActive: Boolean = false
        private set

    private val selected = linkedSetOf<String>()
    private val density = context.resources.displayMetrics.density
    private val capsules = mutableListOf<View>()
    private val exitingCapsules = mutableListOf<View>()
    private var doneButton: MaterialButton? = null
    private val tools = mutableListOf<View>()
    private var selectAllButton: MaterialButton? = null
    private var mergeButton: MaterialButton? = null
    private var deleteButton: MaterialButton? = null
    private val decorations = WeakHashMap<View, Drawable>()
    private val placementRunnable = Runnable { placeCapsules() }
    private val layerLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (isActive) {
            updatePagePivot()
            requestPlacement()
        }
    }

    private var pageTransformPrepared = false
    private var pageAnimator: ValueAnimator? = null
    private var savedPageBackground: Drawable? = null
    private var savedClipToOutline = false
    private var savedOutlineProvider: ViewOutlineProvider? = null
    private var pageCornerPx = 0f
    private val pageBackground = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Material3Tokens.SurfaceContainerHighest)
        alpha = 0
    }
    private val pageOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, pageCornerPx)
        }
    }

    fun begin(): Boolean {
        if (isActive) return false
        clearExitingCapsules()
        isActive = true
        selected.clear()
        onSelectionChanged(emptySet())
        preparePageTransform()
        buildCapsules()
        syncState()
        onBackdropBlurChanged(true)
        animatePageScale(PAGE_SCALE, spring = true, restoreOnEnd = false)
        layer.addOnLayoutChangeListener(layerLayoutListener)
        overlayLayer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        return true
    }

    fun finish(): Boolean {
        if (!isActive) return false
        isActive = false
        layer.removeOnLayoutChangeListener(layerLayoutListener)
        selected.clear()
        onSelectionChanged(emptySet())
        decorations.keys.toList().forEach(::clearDecoration)
        onBackdropBlurChanged(false)
        animatePageScale(1f, spring = true, restoreOnEnd = true)
        dismissCapsules()
        return true
    }

    /** 图标点击只切换选中状态，不打开应用、文件或文件夹。 */
    fun toggle(id: String) {
        if (!isActive) return
        if (selectableRecords().none { it.id == id }) return
        if (!selected.remove(id)) selected.add(id)
        onSelectionChanged(selected.toSet())
        syncState()
        itemViews()[id]?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    /** 刷新后重建的图标视图需要重新挂上勾选反馈。 */
    fun onHostLayoutChanged() {
        if (!isActive) return
        syncState()
        updatePagePivot()
    }

    private fun preparePageTransform() {
        updatePagePivot()
        if (pageTransformPrepared) return
        savedPageBackground = layer.background
        savedClipToOutline = layer.clipToOutline
        savedOutlineProvider = layer.outlineProvider
        layer.background = pageBackground
        layer.clipToOutline = true
        layer.outlineProvider = pageOutlineProvider
        pageTransformPrepared = true
    }

    private fun updatePagePivot() {
        if (!pageTransformPrepared) return
        layer.pivotX = layer.width / 2f
        // 编辑操作在上边缘，给第一行图标留出可点按的空间。
        layer.pivotY = maxOf(layer.height / 2f, dp(56) / (1f - PAGE_SCALE)).coerceAtMost(layer.height.toFloat())
    }

    private fun animatePageScale(target: Float, spring: Boolean, restoreOnEnd: Boolean) {
        pageAnimator?.cancel()
        updatePagePivot()
        val fromScale = layer.scaleX.takeIf { it > 0f } ?: 1f
        val fromCorner = pageCornerPx
        val fromAlpha = pageBackground.alpha.toFloat()
        val targetCorner = if (target < 1f) dp(PAGE_CORNER_DP).toFloat() else 0f
        val targetAlpha = if (target < 1f) PAGE_TINT_ALPHA.toFloat() else 0f
        if (AppMotion.reducedMotion(context) || layer.width <= 0) {
            applyPageFrame(target, targetCorner, targetAlpha)
            if (restoreOnEnd) restorePageNow()
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = AppMotion.duration(context, if (spring) MotionTokens.ContentSwitchMs else MotionTokens.StateMs)
            interpolator = if (spring) MotionTokens.Underdamped else MotionTokens.EaseOut
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedValue as Float
                applyPageFrame(
                    fromScale + (target - fromScale) * fraction,
                    fromCorner + (targetCorner - fromCorner) * fraction,
                    fromAlpha + (targetAlpha - fromAlpha) * fraction,
                )
            }
            var canceled = false
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled && restoreOnEnd) restorePageNow()
                }
            })
        }
        pageAnimator = animator
        animator.start()
    }

    private fun applyPageFrame(scale: Float, corner: Float, alpha: Float) {
        val nextScale = scale.coerceIn(MIN_PAGE_SCALE, 1f)
        layer.scaleX = nextScale
        layer.scaleY = nextScale
        pageCornerPx = corner.coerceAtLeast(0f)
        pageBackground.cornerRadius = pageCornerPx
        pageBackground.alpha = alpha.roundToInt().coerceIn(0, 255)
        layer.invalidateOutline()
    }

    private fun restorePageNow() {
        pageAnimator = null
        layer.scaleX = 1f
        layer.scaleY = 1f
        layer.pivotY = layer.height / 2f
        layer.background = savedPageBackground
        layer.clipToOutline = savedClipToOutline
        layer.outlineProvider = savedOutlineProvider
        layer.invalidateOutline()
        pageCornerPx = 0f
        pageBackground.alpha = 0
        pageTransformPrepared = false
    }

    private fun buildCapsules() {
        val glass = ColorUtils.setAlphaComponent(android.graphics.Color.WHITE, 60)
        val ink = android.graphics.Color.WHITE
        val done = capsule("完成", null, glass, ink, "完成桌面编辑") { finish() }
        doneButton = done
        fun tool(label: String, icon: Int, action: () -> Unit) {
            tools += LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isFocusable = true
                contentDescription = label
                addView(ImageView(context).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(ink)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(glass)
                        setStroke(dp(1), ColorUtils.setAlphaComponent(android.graphics.Color.WHITE, 48))
                    }
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }, LinearLayout.LayoutParams(dp(44), dp(44)))
                addView(DesktopIconLabel(context).apply {
                    text = label
                    textSize = 11f
                    setSingleLine()
                    setTextColor(ink)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, dp(22)))
                setOnClickListener {
                    finish()
                    action()
                }
                AppMotion.installPressFeedback(this)
            }
        }
        tool("卡片", R.drawable.ic_add_24, onAddMobileWidget)
        tool("壁纸与个性化", R.drawable.ic_wallpaper_24) { openHomeSettings("Wallpaper", null) }
        tool("布局", R.drawable.ic_view_grid_24) { openHomeSettings("Desktop", "桌面每行图标") }
        tool("桌面设置", R.drawable.ic_settings_24) { openHomeSettings("Desktop", null) }
        val selectAll = capsule("整理", null, glass, ink, "整理桌面") {
            if (selected.isEmpty()) onArrange() else toggleSelectAll()
        }
        val merge = capsule(
            label = "",
            iconRes = R.drawable.ic_folder_add_24,
            background = Material3Tokens.SecondaryContainer,
            foreground = Material3Tokens.OnSecondaryContainer,
            description = "合并为文件夹",
        ) { mergeSelected() }
        val delete = capsule(
            label = "",
            iconRes = R.drawable.ic_delete_24,
            background = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 238),
            foreground = Material3Tokens.Error,
            description = "删除所选项目",
        ) { confirmDeleteSelected() }

        selectAllButton = selectAll
        mergeButton = merge
        deleteButton = delete
        (listOf(done, selectAll, merge, delete) + tools).forEachIndexed { index, view ->
            overlayLayer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            capsules += view
            if (AppMotion.reducedMotion(context)) {
                view.alpha = 1f
            } else {
                view.alpha = 0f
                view.translationY = -dp(6).toFloat()
                view.animate().alpha(1f).translationY(0f)
                    .setStartDelay(index * 18L)
                    .setDuration(MotionTokens.StateMs)
                    .setInterpolator(MotionTokens.Underdamped)
                    .start()
            }
        }
        requestPlacement()
    }

    private fun capsule(
        label: String,
        iconRes: Int?,
        background: Int,
        foreground: Int,
        description: String,
        onClick: () -> Unit,
    ): MaterialButton = MaterialButton(context).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        minWidth = if (label.isEmpty()) dp(44) else 0
        minimumWidth = if (label.isEmpty()) dp(44) else 0
        minHeight = 0
        minimumHeight = 0
        insetTop = 0
        insetBottom = 0
        setPadding(if (label.isEmpty()) 0 else dp(14), 0, if (label.isEmpty()) 0 else dp(14), 0)
        cornerRadius = dp(22)
        setTextColor(foreground)
        backgroundTintList = ColorStateList.valueOf(background)
        icon = iconRes?.let { AppCompatResources.getDrawable(context, it) }
        iconTint = ColorStateList.valueOf(foreground)
        iconSize = dp(18)
        iconPadding = if (label.isEmpty()) 0 else dp(6)
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        gravity = Gravity.CENTER
        elevation = dp(6).toFloat()
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(foreground, 48))
        contentDescription = description
        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = description
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }

    private fun dismissCapsules() {
        val current = capsules.toList()
        capsules.clear()
        doneButton = null
        tools.clear()
        selectAllButton = null
        mergeButton = null
        deleteButton = null
        current.forEach { view ->
            view.animate().cancel()
            if (AppMotion.reducedMotion(context)) {
                (view.parent as? ViewGroup)?.removeView(view)
                return@forEach
            }
            exitingCapsules += view
            view.animate().alpha(0f).translationY(-dp(6).toFloat())
                .setDuration(MotionTokens.ExitMs)
                .setInterpolator(MotionTokens.EaseOut)
                .withEndAction { removeExitingCapsule(view) }
                .start()
        }
    }

    private fun clearExitingCapsules() {
        exitingCapsules.forEach {
            it.animate().cancel()
            (it.parent as? ViewGroup)?.removeView(it)
        }
        exitingCapsules.clear()
    }

    private fun removeExitingCapsule(view: View) {
        exitingCapsules.remove(view)
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun syncState() {
        if (!isActive) return
        val records = selectableRecords()
        val valid = records.mapTo(linkedSetOf()) { it.id }
        if (selected.retainAll(valid)) onSelectionChanged(selected.toSet())
        val views = itemViews()
        decorations.keys.toList().filterNot { it in views.values }.forEach(::clearDecoration)
        views.forEach { (id, view) ->
            if (id in selected) decorate(view, selected = true) else clearDecoration(view)
        }
        updateCapsules(records)
        requestPlacement()
    }

    private fun updateCapsules(records: List<DesktopItemRecord>) {
        val allSelected = records.isNotEmpty() && selected.size == records.size
        val choosing = selected.isNotEmpty()
        doneButton?.text = if (choosing) "完成 · ${selected.size}" else "完成"
        doneButton?.contentDescription = "完成桌面编辑，已选择 ${selected.size} 项"
        tools.forEach { it.visibility = if (choosing) View.GONE else View.VISIBLE }
        mergeButton?.visibility = if (canMerge(records)) View.VISIBLE else View.GONE
        deleteButton?.visibility = if (choosing) View.VISIBLE else View.GONE
        selectAllButton?.apply {
            text = if (!choosing) "整理" else if (allSelected) "取消" else "全选"
            contentDescription = if (!choosing) "整理桌面" else if (allSelected) "取消全选" else "全选桌面项目"
            visibility = if (records.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun canMerge(records: List<DesktopItemRecord>): Boolean {
        if (selected.size < 2) return false
        val chosen = selectedRecords(records)
        return chosen.size == selected.size &&
            chosen.all { it.kind != DesktopItemKind.Folder && it.parentFolderId == null }
    }

    private fun selectedRecords(records: List<DesktopItemRecord> = selectableRecords()): List<DesktopItemRecord> {
        val byId = records.associateBy { it.id }
        return selected.mapNotNull(byId::get)
    }

    private fun toggleSelectAll() {
        if (!isActive) return
        val ids = selectableRecords().map { it.id }
        if (ids.isNotEmpty() && selected.containsAll(ids)) {
            selected.clear()
        } else {
            selected.clear()
            selected.addAll(ids)
        }
        onSelectionChanged(selected.toSet())
        syncState()
        overlayLayer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun mergeSelected() {
        val records = selectedRecords()
        if (records.size < 2 || records.size != selected.size ||
            records.any { it.kind == DesktopItemKind.Folder }
        ) {
            return
        }
        val count = records.size
        val result = runCatching {
            val folderId = store.mergeItems(
                records[0].id,
                records[1].id,
                context.getString(R.string.desktop_folder_default_name),
            )
            records.drop(2).forEach { store.moveToFolder(it.id, folderId) }
        }
        finish()
        onRefresh()
        result.fold(
            onSuccess = { DesktopFeedback.show(overlayLayer, "已合并 $count 项到文件夹") },
            onFailure = { DesktopFeedback.show(overlayLayer, "合并失败：${it.message ?: "未知错误"}") },
        )
    }

    private fun confirmDeleteSelected() {
        val records = selectedRecords()
        if (records.isEmpty()) return
        dialogHost.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = "移入回收站？",
                message = "已选 ${records.size} 项会移入桌面回收站，可随时还原；文件夹中的项目会一起移入，源文件不受影响。",
                negativeAction = DesktopMaterialDialogAction("cancel", context.getString(android.R.string.cancel)),
                positiveAction = DesktopMaterialDialogAction("delete", "移入回收站") {
                    finish()
                    onDelete(records)
                },
                preferredHeightDp = 300,
            ),
        )
    }

    private fun decorate(view: View, selected: Boolean) {
        decorations.remove(view)?.let { view.overlay.remove(it) }
        val drawable = MobileItemSelectionDrawable(view, selected)
        val width = (view.layoutParams?.width ?: 0).takeIf { it > 0 } ?: view.width
        val height = (view.layoutParams?.height ?: 0).takeIf { it > 0 } ?: view.height
        drawable.setBounds(0, 0, width.coerceAtLeast(0), height.coerceAtLeast(0))
        view.overlay.add(drawable)
        decorations[view] = drawable
        view.isSelected = selected
        ViewCompat.setStateDescription(view, if (selected) "已选择" else "未选择")
        view.invalidate()
    }

    private fun clearDecoration(view: View) {
        decorations.remove(view)?.let { view.overlay.remove(it) }
        view.isSelected = false
        ViewCompat.setStateDescription(view, null)
        view.invalidate()
    }

    private fun requestPlacement() {
        if (!isActive || capsules.isEmpty()) return
        overlayLayer.removeCallbacks(placementRunnable)
        overlayLayer.post(placementRunnable)
    }

    private fun placeCapsules() {
        if (!isActive || capsules.isEmpty()) return
        val overlayWidth = overlayLayer.width
        val overlayHeight = overlayLayer.height
        if (overlayWidth <= 0 || overlayHeight <= 0) return
        val insets = ViewCompat.getRootWindowInsets(overlayLayer)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val safeLeft = insets?.left ?: 0
        val safeTop = insets?.top ?: 0
        val safeRight = insets?.right ?: 0
        val margin = dp(24)
        val gap = dp(8)
        val height = dp(36)
        val left = safeLeft + margin
        val right = overlayWidth - safeRight - margin
        val top = safeTop + dp(6)
        val actions = listOfNotNull(deleteButton, mergeButton)
            .filter { it.visibility == View.VISIBLE }
        var edge = right
        fun place(view: View, start: Boolean) {
            view.measure(
                View.MeasureSpec.makeMeasureSpec((edge - left).coerceAtLeast(0), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            val width = view.measuredWidth
            view.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START).apply {
                leftMargin = if (start) left else edge - width
                topMargin = top
            }
            edge -= width + gap
        }
        doneButton?.let { place(it, false) }
        selectAllButton?.let { place(it, true) }
        val bottom = (insets?.bottom ?: 0) + dp(12)
        val row = if (actions.isEmpty()) tools else actions
        val toolWidth = minOf(dp(104), (right - left) / row.size)
        row.forEachIndexed { index, action ->
            action.layoutParams = FrameLayout.LayoutParams(toolWidth, dp(72), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = bottom
            }
            action.translationX = (index - (row.size - 1) / 2f) * toolWidth
        }
        capsules.forEach(View::bringToFront)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private companion object {
        const val PAGE_SCALE = 0.90f
        const val MIN_PAGE_SCALE = 0.82f
        const val PAGE_CORNER_DP = 28
        const val PAGE_TINT_ALPHA = 12
    }

    /**
     * 勾选反馈画在图标右上角：已选是实心 Primary 圆加对勾，未选是空心圆。
     * 通过 ViewOverlay.add/remove 绘制，不改图标原有的 LinearLayout 层级，文件夹预览和刷新逻辑都不用改。
     */
    private class MobileItemSelectionDrawable(
        private val host: View,
        private val selected: Boolean,
    ) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconRect = RectF()
        private val checkPath = Path()

        override fun draw(canvas: Canvas) {
            val icon = (host as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0) ?: return
            if (icon.width <= 0 || icon.height <= 0) return
            val density = host.resources.displayMetrics.density
            fun dp(value: Float): Float = value * density
            iconRect.set(
                icon.left.toFloat(),
                icon.top.toFloat(),
                icon.right.toFloat(),
                icon.bottom.toFloat(),
            )
            val radius = dp(12f)
            if (selected) {
                fill.color = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 40)
                canvas.drawRoundRect(iconRect, radius, radius, fill)
                stroke.color = ColorUtils.setAlphaComponent(Material3Tokens.Primary, 210)
                stroke.strokeWidth = dp(1.5f)
                canvas.drawRoundRect(iconRect, radius, radius, stroke)
            }
            val checkRadius = dp(if (selected) 11f else 9f)
            val centerX = iconRect.right - checkRadius - dp(2f)
            val centerY = iconRect.top + checkRadius + dp(2f)
            fill.color = if (selected) {
                Material3Tokens.Primary
            } else {
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 216)
            }
            canvas.drawCircle(centerX, centerY, checkRadius, fill)
            if (!selected) {
                stroke.color = ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 170)
                stroke.strokeWidth = dp(1.4f)
                canvas.drawCircle(centerX, centerY, checkRadius, stroke)
                return
            }
            check.color = Material3Tokens.OnPrimary
            check.strokeWidth = dp(2f)
            checkPath.reset()
            checkPath.moveTo(centerX - dp(4.6f), centerY - dp(0.3f))
            checkPath.lineTo(centerX - dp(1.2f), centerY + dp(3.2f))
            checkPath.lineTo(centerX + dp(4.8f), centerY - dp(3.6f))
            canvas.drawPath(checkPath, check)
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
