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
import android.widget.FrameLayout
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
    private val play: LinearLayout = control("播放曲线", R.drawable.ic_play_arrow_24) {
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
            choices = { PaperEasing.entries.map { context.desktopText(it.label) } }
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
        stop()
        lateinit var handle: DesktopMaterialDialogHandle
        lateinit var preview: WallpaperCurveCanvas
        lateinit var tools: WallpaperCurveTools
        val field = createDesktopMaterialTextField(context, "x1, y1, x2, y2")
        field.input.setTextColor(M3.OnSurface)
        field.input.typeface = android.graphics.Typeface.MONOSPACE
        field.input.textSize = 12f
        field.layout.defaultHintTextColor = ColorStateList.valueOf(M3.OnSurfaceVariant)
        field.layout.hintTextColor = ColorStateList.valueOf(M3.Primary)
        field.layout.boxStrokeColor = M3.Primary
        fun draft(next: WallpaperBezier) {
            if (preview.curve == next) return
            stop()
            preview.progress = 0f
            preview.curve = next
        }
        preview = WallpaperCurveCanvas(context, plot.curve, ::draft)
        val manual = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = M3.surface(androidx.core.graphics.ColorUtils.setAlphaComponent(M3.SurfaceContainerHigh, 235),
                dp(16), androidx.core.graphics.ColorUtils.setAlphaComponent(M3.OnSurfaceVariant, 56))
            visibility = GONE
            alpha = 0f
            scaleX = .96f
            scaleY = .96f
            isClickable = true
            addView(field.layout, LayoutParams(0, -2, 1f))
        }
        fun applyInput(): Boolean {
            val next = WallpaperBezier.parse(field.input.text.toString())
            if (next == null) {
                field.input.error = text("请检查坐标，曲线须保持在方框内且不能向左折返")
                return false
            }
            field.input.error = null
            draft(next)
            return true
        }
        var open = false
        val curves = SettingsCurves.load(context)
        var fade: ValueAnimator? = null
        var scale: ValueAnimator? = null
        fun toggleInput() {
            open = !open
            fade?.cancel()
            scale?.cancel()
            if (open) {
                if (preview.width < dp(540)) tools.toggle()
                field.input.error = null
                field.input.setText(preview.curve.encode())
                manual.visibility = VISIBLE
                field.input.requestFocus()
                field.input.selectAll()
            } else {
                field.input.clearFocus()
                context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(field.input.windowToken, 0)
            }
            val from = manual.alpha
            val size = manual.scaleX
            val target = if (open) 1f else 0f
            val end = if (open) 1f else .96f
            if (AppMotion.reducedMotion(context)) {
                manual.alpha = target
                manual.scaleX = end
                manual.scaleY = end
                if (!open) manual.visibility = GONE
                return
            }
            fade = curves.effects.animate { manual.alpha = from + (target - from) * it.toFloat() }.also {
                it.doOnEnd { if (!open) manual.visibility = GONE }
            }
            scale = curves.lock.normal.animate {
                manual.scaleX = size + (end - size) * it.toFloat()
                manual.scaleY = manual.scaleX
            }
        }
        field.input.setOnEditorActionListener { _, _, _ -> applyInput() }
        manual.addView(control("应用到草稿", R.drawable.ic_check_24) { applyInput() },
            LayoutParams(dp(36), dp(36)).apply { marginStart = dp(8) })
        fun playDraft(reverse: Boolean) {
            animateProgress(reverse, preview.progress, tools.play, 1000) { preview.progress = it }
        }
        tools = WallpaperCurveTools(context, ::control, ::toggleInput, preview::flip, { playDraft(true) }) {
            if (playback == null) playDraft(false) else stop()
        }
        val header = LinearLayout(context)
        fun action(label: String, icon: Int, click: () -> Unit) = control(label, icon, click).also {
            it.background = M3.ripple(M3.SurfaceContainerHigh, dp(18))
            (it.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(M3.OnSurface)
            header.addView(it, LayoutParams(dp(36), dp(36)).apply {
                if (header.childCount != 0) marginStart = dp(8)
            })
        }
        action("复制曲线坐标", R.drawable.ic_copy_24) {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(text("转场缓动"), preview.curve.encode()))
        }
        action("保存", R.drawable.ic_save_24) {
            commit(preview.curve)
            handle.dismiss()
        }
        action("重置视图", R.drawable.ic_center_focus_strong_24, preview::resetView).setOnLongClickListener {
            draft(WallpaperBezier.Default)
            true
        }
        action("关闭", R.drawable.ic_close_24) { handle.dismiss() }
        val body = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                val h = MeasureSpec.getSize(heightMeasureSpec)
                manual.layoutParams.width = (w - dp(116)).coerceIn(dp(148), dp(380))
                val fit = minOf(1f, (h - dp(90)).coerceAtLeast(0) / dp(270).toFloat())
                tools.pivotX = dp(204).toFloat()
                tools.pivotY = dp(270).toFloat()
                tools.scaleX = fit
                tools.scaleY = fit
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        body.addView(preview, FrameLayout.LayoutParams(-1, -1))
        body.addView(header, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            marginEnd = dp(14)
            topMargin = dp(14)
        })
        body.addView(tools, FrameLayout.LayoutParams(dp(204), dp(270), Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(18)
            bottomMargin = dp(18)
        })
        body.addView(manual, FrameLayout.LayoutParams(-2, dp(92), Gravity.START or Gravity.BOTTOM).apply {
            marginStart = dp(14)
            bottomMargin = dp(14)
        })
        handle = dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = text("编辑贝塞尔曲线"), content = body, preferredWidthDp = 980, preferredHeightDp = 720,
            contentFillsDialog = true,
            onKey = { _, code, event ->
                if (code == android.view.KeyEvent.KEYCODE_ESCAPE && open) {
                    if (event.action == android.view.KeyEvent.ACTION_UP) toggleInput()
                    true
                } else false
            },
            onDismiss = {
                fade?.cancel()
                scale?.cancel()
                if (playingButton === tools.play) stop()
            },
        ))
    }

    private var playingButton: LinearLayout? = null

    private fun start(reverse: Boolean) {
        animateProgress(reverse, plot.progress, play) { plot.progress = it }
    }

    private fun animateProgress(reverse: Boolean, current: Float, button: LinearLayout,
        totalMs: Int = maxOf(200, durationMs()), update: (Float) -> Unit) {
        stop()
        val end = if (reverse) 0f else 1f
        val from = if (current == end) 1f - end else current
        if (AppMotion.reducedMotion(context)) {
            update(end)
            return
        }
        val animator = ValueAnimator.ofFloat(from, end)
        playback = animator
        playingButton = button
        animator.duration = maxOf(160L, (totalMs * abs(end - from)).roundToLong())
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { update(it.animatedValue as Float) }
        animator.doOnEnd { if (playback === animator) stop() }
        (button.getChildAt(0) as ImageView).setImageResource(R.drawable.ic_pause_24)
        button.contentDescription = text("暂停曲线")
        (button.parent as? WallpaperCurveTools)?.updatePlayback(true)
        tooltipTextCompat(button, button.contentDescription)
        animator.start()
    }

    private fun stop() {
        val previous = playback ?: return
        playback = null
        previous.cancel()
        val button = requireNotNull(playingButton)
        playingButton = null
        (button.getChildAt(0) as ImageView).setImageResource(R.drawable.ic_play_arrow_24)
        button.contentDescription = text("播放曲线")
        (button.parent as? WallpaperCurveTools)?.updatePlayback(false)
        tooltipTextCompat(button, button.contentDescription)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
