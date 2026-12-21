package io.github.androiddesktop

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.widget.doAfterTextChanged
import android.widget.ImageView
import io.github.androiddesktop.Material3Tokens as M3
import kotlin.math.abs
import kotlin.math.roundToLong

internal class WallpaperCurveEditor(
    context: Context,
    private val config: WallpaperTransitions,
    private val dialogs: DesktopMaterialDialogHost,
    private val durationMs: () -> Int,
    private val setMode: (PaperEasing) -> Unit,
    private val save: (WallpaperBezier) -> Unit,
) : LinearLayout(context) {
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(label: String) = context.desktopText(label)
    private val editable = config.easing == PaperEasing.Bezier
    private var playback: ValueAnimator? = null
    private val caption = TextView(context)
    private val plot = WallpaperCurvePlot(context, config, ::commit)
    private val section = LinearLayout(context)
    private val controls = LinearLayout(context)
    private val play = control("播放曲线", R.drawable.ic_play_arrow_24) {
        if (playback == null) start(false) else stop()
    }

    private fun control(label: String, icon: Int, action: () -> Unit) = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        isFocusable = true
        background = M3.ripple(M3.PrimaryContainer, dp(22))
        addView(ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(M3.OnPrimaryContainer)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(20), dp(20)))
        contentDescription = context.desktopText(label)
        tooltipTextCompat(this, contentDescription)
        setOnClickListener { action() }
    }

    private fun tooltipTextCompat(view: View, label: CharSequence) =
        androidx.appcompat.widget.TooltipCompat.setTooltipText(view, label)

    init {
        orientation = VERTICAL
        val heading = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(context).apply {
            text = context.desktopText("转场缓动")
            textSize = 14f
            setTextColor(M3.OnSurface)
        }, LayoutParams(0, -2, 1f))
        heading.addView(control("重置", R.drawable.ic_restore_24) {
            if (editable) commit(WallpaperBezier.Default)
            else setMode(PaperEasing.Sine)
        }.apply { visibility = if (config.easing == PaperEasing.Sine) GONE else VISIBLE }, LayoutParams(dp(32), dp(32)))
        addView(heading, LayoutParams(-1, -2))
        section.gravity = Gravity.CENTER_VERTICAL
        section.addView(plot, LayoutParams(0, 0))
        controls.orientation = VERTICAL
        controls.gravity = Gravity.CENTER
        val buttons = LinearLayout(context)
        buttons.addView(play, LayoutParams(0, dp(44), 1f))
        buttons.addView(control("反向播放", R.drawable.ic_skip_previous_24) { start(true) },
            LayoutParams(0, dp(44), 1f).apply { marginStart = dp(4) })
        buttons.addView(control("翻转曲线", R.drawable.ic_flip_24) { commit(plot.curve.flipped()) }.apply {
            isEnabled = editable
            alpha = if (editable) 1f else 0.38f
        }, LayoutParams(0, dp(44), 1f).apply { marginStart = dp(4) })
        controls.addView(buttons, LayoutParams(-1, -2))
        controls.addView(control("编辑贝塞尔曲线", R.drawable.ic_edit_24) { edit() }.apply {
            addView(TextView(context).apply {
                text = context.desktopText("编辑贝塞尔曲线")
                textSize = 14f
                setTextColor(M3.OnPrimaryContainer)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(-2, -2).apply { marginStart = dp(8) })
            isEnabled = editable
            alpha = if (editable) 1f else 0.38f
        }, LayoutParams(-1, dp(44)).apply { topMargin = dp(12) })
        val picker = DesktopDropdownField(context).apply {
            setHint("")
            setValue(context.desktopText(config.easing.label))
            contentDescription = context.desktopText("转场缓动") + "，" + context.desktopText(config.easing.label)
            onItemSelected = { setMode(PaperEasing.entries[it]) }
            setOnClickListener {
                DesktopDropdown.show(this, PaperEasing.entries, config.easing, { context.desktopText(it.label) })
            }
        }
        controls.addView(picker, LayoutParams(dp(172), dp(48)).apply { topMargin = dp(12) })
        section.addView(controls, LayoutParams(dp(172), -2))
        addView(section, LayoutParams(-1, -2).apply { topMargin = dp(12) })
        if (editable) {
            val coordinates = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            caption.text = plot.curve.caption()
            caption.setTextColor(M3.OnSurfaceVariant)
            caption.textSize = 14f
            caption.setOnClickListener { edit() }
            coordinates.addView(caption, LayoutParams(0, -2, 1f))
            coordinates.addView(control("复制曲线坐标", R.drawable.ic_copy_24) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(text("转场缓动"), plot.curve.caption()))
            }, LayoutParams(dp(36), dp(36)))
            addView(coordinates, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val stacked = width < dp(428)
        section.orientation = if (stacked) VERTICAL else HORIZONTAL
        val side = minOf(dp(420), if (stacked) width else width - dp(188))
        plot.layoutParams.width = side
        plot.layoutParams.height = side
        (controls.layoutParams as LayoutParams).apply {
            this.width = if (stacked) LayoutParams.MATCH_PARENT else dp(172)
            marginStart = if (stacked) 0 else dp(16)
            topMargin = if (stacked) dp(12) else 0
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun commit(next: WallpaperBezier) {
        stop()
        plot.curve = next
        plot.progress = 0f
        caption.text = next.caption()
        save(next)
    }

    private fun edit() {
        val field = createDesktopMaterialTextField(context, "x₁, y₁, x₂, y₂", plot.curve.encode())
        val preview = WallpaperCurvePlot(context, config.copy(curve = plot.curve)) { draft ->
            field.input.setText(draft.encode())
        }
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(preview, LayoutParams(dp(240), dp(240)))
            addView(field.layout, LayoutParams(-1, -2))
        }
        field.input.doAfterTextChanged { input ->
            val next = WallpaperBezier.parse(input.toString())
            field.layout.error = if (next == null) text("请检查坐标，曲线须保持在方框内且不能向左折返") else null
            if (next != null) preview.curve = next
        }
        dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = text("编辑贝塞尔曲线"), content = body, preferredWidthDp = 480, preferredHeightDp = 490,
            negativeAction = DesktopMaterialDialogAction("cancel", text("取消")),
            neutralAction = DesktopMaterialDialogAction("reset", text("重置"), dismissAfterClick = false) {
                field.input.setText(WallpaperBezier.Default.encode())
            },
            positiveAction = DesktopMaterialDialogAction("save", text("保存"), dismissAfterClick = false) { handle ->
                val next = WallpaperBezier.parse(field.input.text.toString()) ?: return@DesktopMaterialDialogAction
                commit(next)
                handle.dismiss()
            },
        ))
    }

    private fun start(reverse: Boolean) {
        stop()
        val end = if (reverse) 0f else 1f
        if (plot.progress == end) plot.progress = 1f - end
        if (AppMotion.reducedMotion(context)) {
            plot.progress = end
            return
        }
        val animator = ValueAnimator.ofFloat(plot.progress, end)
        playback = animator
        animator.duration = maxOf(160L, (maxOf(200, durationMs()) * abs(end - plot.progress)).roundToLong())
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { plot.progress = it.animatedValue as Float }
        animator.doOnEnd { if (playback === animator) stop() }
        (play.getChildAt(0) as ImageView).setImageResource(R.drawable.ic_pause_24)
        play.contentDescription = text("暂停曲线")
        tooltipTextCompat(play, play.contentDescription)
        animator.start()
    }

    private fun stop() {
        val previous = playback ?: return
        playback = null
        previous.cancel()
        (play.getChildAt(0) as ImageView).setImageResource(R.drawable.ic_play_arrow_24)
        play.contentDescription = text("播放曲线")
        tooltipTextCompat(play, play.contentDescription)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
