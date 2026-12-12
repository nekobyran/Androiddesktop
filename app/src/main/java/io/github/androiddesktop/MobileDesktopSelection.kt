package io.github.androiddesktop

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 移动桌面的长按多选层。
 *
 * 只负责选择状态、勾选反馈和批量动作；图标手势、系统栏和宿主栏位由 DesktopItemHost 接线。
 * 选中集合会同步回 DesktopItemHost.selectedIds，因此现有的组拖动可以直接复用。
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
    private val onDelete: (List<DesktopItemRecord>) -> Unit,
) {
    var isActive: Boolean = false
        private set

    private val selected = linkedSetOf<String>()
    private val density = context.resources.displayMetrics.density
    private var panel: MaterialCardView? = null
    private var exitingPanel: View? = null
    private var countText: TextView? = null
    private var hintText: TextView? = null
    private var selectAllButton: MaterialButton? = null
    private var mergeButton: MaterialButton? = null
    private var deleteButton: MaterialButton? = null
    private var lastPlacement: IntArray? = null
    private val decorations = WeakHashMap<View, Drawable>()
    private val placementRunnable = Runnable { panel?.let(::placePanel) }
    private val layerLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (isActive) requestPlacement()
    }

    fun begin(): Boolean {
        if (isActive) return false
        if (selectableRecords().isEmpty()) return false
        exitingPanel?.let {
            it.animate().cancel()
            overlayLayer.removeView(it)
            exitingPanel = null
        }
        isActive = true
        selected.clear()
        lastPlacement = null
        onSelectionChanged(emptySet())
        buildPanel()
        syncState()
        if (!isActive) return false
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
        dismissPanel()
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
    }

    private fun buildPanel() {
        val card = MaterialCardView(context).apply {
            radius = dp(24).toFloat()
            cardElevation = dp(8).toFloat()
            setCardBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 248))
            strokeColor = ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120)
            strokeWidth = dp(1).coerceAtLeast(1)
            isClickable = false
            isFocusable = false
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        row.addView(
            iconButton(R.drawable.ic_close_24, "退出多选", Material3Tokens.OnSurface) { finish() },
            LinearLayout.LayoutParams(dp(44), dp(44)),
        )

        val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val count = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val hint = TextView(context).apply {
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        labels.addView(count, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        labels.addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1)
            },
        )
        row.addView(
            labels,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(6)
            },
        )

        val selectAll = textButton("全选", Material3Tokens.Primary) { toggleSelectAll() }
        row.addView(selectAll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        val merge = iconButton(R.drawable.ic_folder_add_24, "合并为文件夹", Material3Tokens.OnSecondaryContainer) {
            mergeSelected()
        }.apply {
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.SecondaryContainer)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSecondaryContainer)
        }
        row.addView(
            merge,
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(2) },
        )
        val delete = iconButton(R.drawable.ic_delete_24, "删除所选项目（需要确认）", Material3Tokens.Error) {
            confirmDeleteSelected()
        }
        row.addView(
            delete,
            LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(2) },
        )
        val done = filledButton("完成") { finish() }
        row.addView(
            done,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(4) },
        )

        card.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        overlayLayer.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.TOP or Gravity.START },
        )
        panel = card
        countText = count
        hintText = hint
        selectAllButton = selectAll
        mergeButton = merge
        deleteButton = delete
        ViewCompat.setOnApplyWindowInsetsListener(card) { _, insets ->
            requestPlacement()
            insets
        }
        if (AppMotion.reducedMotion(context)) {
            card.alpha = 1f
        } else {
            card.alpha = 0f
            card.translationY = -dp(8).toFloat()
            card.animate().alpha(1f).translationY(0f)
                .setDuration(MotionTokens.StateMs)
                .setInterpolator(MotionTokens.Underdamped)
                .start()
        }
        requestPlacement()
    }

    private fun dismissPanel() {
        val current = panel ?: return
        panel = null
        countText = null
        hintText = null
        selectAllButton = null
        mergeButton = null
        deleteButton = null
        current.animate().cancel()
        if (AppMotion.reducedMotion(context)) {
            overlayLayer.removeView(current)
            return
        }
        exitingPanel = current
        current.animate().alpha(0f).translationY(-dp(8).toFloat())
            .setDuration(MotionTokens.ExitMs)
            .setInterpolator(MotionTokens.Underdamped)
            .withEndAction {
                overlayLayer.removeView(current)
                if (exitingPanel === current) exitingPanel = null
            }
            .start()
    }

    private fun syncState() {
        if (!isActive) return
        val records = selectableRecords()
        if (records.isEmpty()) {
            finish()
            return
        }
        val valid = records.mapTo(linkedSetOf()) { it.id }
        if (selected.retainAll(valid)) onSelectionChanged(selected.toSet())
        val views = itemViews()
        decorations.keys.toList().filterNot { it in views.values }.forEach(::clearDecoration)
        views.forEach { (id, view) ->
            if (id in selected) decorate(view, selected = true) else clearDecoration(view)
        }
        updateToolbar(records)
        requestPlacement()
    }

    private fun updateToolbar(records: List<DesktopItemRecord>) {
        val count = countText ?: return
        val chosen = selectedRecords(records)
        val allSelected = records.isNotEmpty() && selected.size == records.size
        count.text = "${selected.size} 项"
        count.contentDescription = "已选择 ${selected.size} 项"
        hintText?.apply {
            text = when {
                records.isEmpty() -> "桌面上没有可选择项目"
                selected.isEmpty() -> "点按图标选择项目"
                selected.size == 1 && chosen.singleOrNull()?.kind == DesktopItemKind.Folder ->
                    "文件夹可参与整组拖动"
                selected.size == 1 -> "再选一个项目可合并"
                chosen.any { it.kind == DesktopItemKind.Folder } -> "含文件夹时不可合并"
                else -> "长按图标可拖动整组"
            }
            visibility = if (overlayLayer.width > 0 && overlayLayer.width < dp(360)) View.GONE else View.VISIBLE
        }
        selectAllButton?.apply {
            text = if (allSelected) "取消" else "全选"
            contentDescription = if (allSelected) "取消全选" else "全选"
            isEnabled = records.isNotEmpty()
        }
        mergeButton?.isEnabled = canMerge(records)
        deleteButton?.isEnabled = selected.isNotEmpty()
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
        val card = panel ?: return
        card.removeCallbacks(placementRunnable)
        card.post(placementRunnable)
    }

    private fun placePanel(card: MaterialCardView) {
        if (!isActive || card !== panel || !card.isAttachedToWindow) return
        val overlayWidth = overlayLayer.width
        val overlayHeight = overlayLayer.height
        if (overlayWidth <= 0 || overlayHeight <= 0) return
        val insets = ViewCompat.getRootWindowInsets(overlayLayer)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val safeLeft = insets?.left ?: 0
        val safeTop = insets?.top ?: 0
        val safeRight = insets?.right ?: 0
        val safeBottom = insets?.bottom ?: 0
        val margin = dp(12)
        val availableWidth = (overlayWidth - safeLeft - safeRight - margin * 2).coerceAtLeast(dp(240))
        val width = min(availableWidth, dp(560))
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = card.measuredHeight
        val overlayLocation = IntArray(2).also(overlayLayer::getLocationOnScreen)
        val layerLocation = IntArray(2).also(layer::getLocationOnScreen)
        val layerTop = layerLocation[1] - overlayLocation[1]
        val views = itemViews()
        val items = views.values.filter {
            it.parent === layer && it.isShown && it.width > 0 && it.height > 0
        }
        if (items.size < views.size) card.postOnAnimation(placementRunnable)
        val itemTop = items.minOfOrNull { layerTop + it.y.roundToInt() } ?: Int.MAX_VALUE
        val itemBottom = items.maxOfOrNull { layerTop + it.y.roundToInt() + it.height } ?: Int.MIN_VALUE
        val topLimit = safeTop + dp(8)
        val bottomLimit = overlayHeight - safeBottom - dp(8)
        val gap = dp(8)
        val bottomTop = bottomLimit - height
        val placement = when {
            itemBottom == Int.MIN_VALUE || bottomTop >= itemBottom + gap -> bottomTop
            itemTop == Int.MAX_VALUE || topLimit + height <= itemTop - gap -> topLimit
            else -> topLimit
        }
        val y = placement.coerceIn(
            topLimit,
            (bottomLimit - height).coerceAtLeast(topLimit),
        )
        val left = safeLeft + margin + (availableWidth - width) / 2
        val current = card.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        val signature = intArrayOf(left, y, width, height)
        if (lastPlacement?.contentEquals(signature) == true &&
            current.width == width &&
            current.leftMargin == left &&
            current.topMargin == y
        ) {
            return
        }
        lastPlacement = signature
        current.width = width
        current.height = ViewGroup.LayoutParams.WRAP_CONTENT
        current.gravity = Gravity.TOP or Gravity.START
        current.leftMargin = left
        current.topMargin = y
        card.layoutParams = current
        card.bringToFront()
    }

    private fun iconButton(
        iconRes: Int,
        description: String,
        tint: Int,
        onClick: () -> Unit,
    ): MaterialButton = MaterialButton(context).apply {
        text = ""
        isAllCaps = false
        icon = AppCompatResources.getDrawable(context, iconRes)
        iconTint = ColorStateList.valueOf(tint)
        iconSize = dp(20)
        iconPadding = 0
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        gravity = Gravity.CENTER
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        insetTop = 0
        insetBottom = 0
        setPadding(0, 0, 0, 0)
        cornerRadius = dp(22)
        backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
        rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 52))
        contentDescription = description
        if (android.os.Build.VERSION.SDK_INT >= 26) tooltipText = description
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }

    private fun textButton(label: String, color: Int, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(10), 0, dp(10), 0)
            cornerRadius = dp(22)
            setTextColor(color)
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(color, 48))
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun filledButton(label: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            insetTop = 0
            insetBottom = 0
            setPadding(dp(14), 0, dp(14), 0)
            cornerRadius = dp(22)
            setTextColor(Material3Tokens.OnPrimary)
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            rippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.OnPrimary, 48))
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * density).roundToInt()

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
