package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.WeakHashMap

/**
 * 自有应用面板共用的 Material 3 表层控件。
 *
 * 只封装「同一套规范反复出现」的三件事：描边输入框、图标按钮行、渐隐切换；
 * 具体业务布局仍由各面板自己写。颜色一律取 [Material3Tokens]，不写死色值。
 */
object MaterialSurfaceControls {

    /** 图标按钮最小触达区：Material 3 可点击目标下限 48dp。 */
    const val TOUCH_TARGET_DP = 48
    /** 全局圆角：与控制中心选项 ActionTile 一致。 */
    const val CORNER_DP = DmsPanelCards.CornerRadiusDp
    /** 外观设置共享卡片圆角，与控制中心选项一致。 */
    const val CARD_CORNER_DP = DmsPanelCards.CornerRadiusDp
    const val FADE_MS = 200L
    private const val FADE_PHASE_MS = FADE_MS / 2

    /**
     * Material 输入框：默认描边；[inset] 时去掉盒线，供共享卡片内使用。
     *
     * 返回 [TextInputLayout]，内部 [TextInputEditText] 通过 [TextInputLayout.editText] 取用。
     */
    fun inputField(
        context: Context,
        hint: String,
        contentDescription: String = hint,
        singleLine: Boolean = true,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        inset: Boolean = false,
    ): TextInputLayout = TextInputLayout(context).apply {
        this.hint = hint
        boxBackgroundMode = if (inset) TextInputLayout.BOX_BACKGROUND_NONE else TextInputLayout.BOX_BACKGROUND_OUTLINE
        if (inset) {
            setBoxStrokeWidth(0)
            setBoxStrokeWidthFocused(0)
        } else {
            val radius = dp(context, CORNER_DP).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
            setBoxStrokeWidth(dp(context, 1))
            setBoxStrokeWidthFocused(dp(context, 2))
        }
        boxStrokeColor = Material3Tokens.Primary
        addView(TextInputEditText(context).apply {
            this.hint = null
            this.contentDescription = contentDescription
            this.inputType = inputType
            setSingleLine(singleLine)
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
        })
    }

    /** 面板标题：标题 + 可选副标题，统一字重与配色。 */
    fun sectionTitle(context: Context, text: String, subtitle: String? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                this.text = text
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Material3Tokens.OnSurface)
                includeFontPadding = false
            })
            subtitle?.let {
                addView(TextView(context).apply {
                    this.text = it
                    textSize = 11f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                })
            }
        }

    /**
     * 横向图标按钮行：右对齐、间距统一，按钮本体由调用方用
     * `DesktopCapsuleControls.capsuleButton(widthRatio = 1f, filled = false)` 生成，
     * 触达区不小于 [TOUCH_TARGET_DP]。
     */
    fun iconActionRow(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }

    private val fadeGeneration = WeakHashMap<ViewGroup, Long>()
    private val fadeAnimators = WeakHashMap<ViewGroup, Animator>()
    private val fadeListeners = WeakHashMap<ViewGroup, ViewGroup.OnHierarchyChangeListener>()
    private val fadeInteractions = WeakHashMap<ViewGroup, MutableList<InteractionState>>()

    /**
     * 稳定 shell 内的显式渐隐切换：旧内容先淡出并立即失去点击/焦点，
     * 移除后再淡入新内容，总时长 [FADE_MS]。不再整容器做 TransitionManager Fade，
     * 避免新旧内容同时可见造成重影。
     *
     * 新内容入场叠加 [MotionTokens.OverdampedSettle] 的短位移，与顶栏共享同一阻尼合同。
     */
    fun crossFadeTo(host: ViewGroup, content: () -> View) {
        val generation = (fadeGeneration[host] ?: 0L) + 1L
        fadeGeneration[host] = generation
        fadeAnimators.remove(host)?.cancel()
        fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
        fadeInteractions.remove(host)?.let { restoreInteraction(it) }
        for (index in 0 until host.childCount) {
            host.getChildAt(index).animate().cancel()
            host.getChildAt(index).alpha = 1f
            host.getChildAt(index).translationY = 0f
        }
        while (host.childCount > 1) host.removeViewAt(0)
        val outgoing = host.getChildAt(0)
        val incoming = content()
        (incoming.parent as? ViewGroup)?.removeView(incoming)
        val params = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        if (outgoing == null || incoming === outgoing || AppMotion.reducedMotion(host.context) || !host.isLaidOut) {
            host.removeAllViews()
            incoming.alpha = 1f
            incoming.translationY = 0f
            incoming.visibility = View.VISIBLE
            host.addView(incoming, params)
            return
        }
        host.clearFocus()
        val interaction = ArrayList<InteractionState>()
        disableSubtree(outgoing, interaction)
        fadeInteractions[host] = interaction
        outgoing.animate()
            .alpha(0f)
            .translationY(-dp(host.context, 4).toFloat())
            .setDuration(FADE_PHASE_MS)
            .setInterpolator(MotionTokens.EaseOut)
            .withEndAction {
                if (fadeGeneration[host] != generation) return@withEndAction
                if (outgoing.parent === host) host.removeView(outgoing)
                fadeInteractions.remove(host)
                incoming.alpha = 0f
                incoming.translationY = dp(host.context, 8).toFloat()
                incoming.visibility = View.VISIBLE
                host.addView(incoming, params)
                startFadeIn(host, generation, FADE_PHASE_MS)
            }
            .start()
    }

    /**
     * 兼容既有的块式调用：块保持同步执行，先启动现有内容淡出，块执行后再淡入当前内容。
     * 文件管理、媒体播放器等调用方可在块内替换内容或切换可见性，旧内容不会在入场后残留。
     */
    fun crossFade(host: ViewGroup, block: () -> Unit) {
        val generation = (fadeGeneration[host] ?: 0L) + 1L
        fadeGeneration[host] = generation
        fadeAnimators.remove(host)?.cancel()
        fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
        fadeInteractions.remove(host)?.let { restoreInteraction(it) }
        for (index in 0 until host.childCount) host.getChildAt(index).animate().cancel()
        if (AppMotion.reducedMotion(host.context) || !host.isLaidOut || host.childCount == 0) {
            block()
            return
        }
        val outgoing = (0 until host.childCount).map { host.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
        if (outgoing.isEmpty()) {
            block()
            return
        }
        val outgoingSet = outgoing.toHashSet()
        val listener = object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) {
                if (fadeGeneration[host] != generation) return
                child.alpha = 0f
                child.translationY = dp(host.context, 8).toFloat()
            }

            override fun onChildViewRemoved(parent: View, child: View) = Unit
        }
        host.setOnHierarchyChangeListener(listener)
        fadeListeners[host] = listener
        val fadeOutAnimators = ArrayList<Animator>()
        outgoing.forEach { view ->
            fadeOutAnimators += ObjectAnimator.ofFloat(view, View.ALPHA, view.alpha, 0f).apply {
                interpolator = MotionTokens.EaseOut
            }
            fadeOutAnimators += ObjectAnimator.ofFloat(
                view,
                View.TRANSLATION_Y,
                view.translationY,
                -dp(host.context, 4).toFloat(),
            ).apply { interpolator = MotionTokens.EaseOut }
        }
        val fadeOut = AnimatorSet().apply {
            playTogether(*fadeOutAnimators.toTypedArray())
            duration = FADE_PHASE_MS
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    if (fadeGeneration[host] == generation) {
                        fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
                        for (index in 0 until host.childCount) {
                            host.getChildAt(index).alpha = 1f
                            host.getChildAt(index).translationY = 0f
                        }
                    }
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (fadeAnimators[host] === animation) fadeAnimators.remove(host)
                    if (cancelled || fadeGeneration[host] != generation) return
                    fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
                    val incoming = (0 until host.childCount).map { host.getChildAt(it) }
                        .filter { it.visibility == View.VISIBLE }
                    if (incoming.isEmpty()) return
                    startFadeIn(host, generation, FADE_PHASE_MS)
                }
            })
        }
        fadeAnimators[host] = fadeOut
        fadeOut.start()
        try {
            // Keep the legacy block synchronous so callers can inspect the new state immediately.
            block()
            // Views that become visible only after the block must wait for the fade-in phase.
            for (index in 0 until host.childCount) {
                val child = host.getChildAt(index)
                if (child.visibility == View.VISIBLE && child !in outgoingSet) {
                    child.alpha = 0f
                    child.translationY = dp(host.context, 8).toFloat()
                }
            }
            if (outgoing.none { it.parent === host && it.visibility == View.VISIBLE }) {
                // Content was replaced/hidden synchronously; fade the new content in immediately.
                fadeAnimators.remove(host)?.cancel()
                fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
                startFadeIn(host, generation, FADE_MS)
            }
        } catch (error: Exception) {
            fadeAnimators.remove(host)?.cancel()
            fadeListeners.remove(host)?.let { host.setOnHierarchyChangeListener(null) }
            for (index in 0 until host.childCount) {
                host.getChildAt(index).alpha = 1f
                host.getChildAt(index).translationY = 0f
            }
            throw error
        }
    }

    private fun startFadeIn(host: ViewGroup, generation: Long, durationMs: Long) {
        val incoming = (0 until host.childCount).map { host.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
        if (incoming.isEmpty()) return
        val animators = ArrayList<Animator>()
        incoming.forEach { view ->
            view.alpha = 0f
            view.translationY = dp(host.context, 8).toFloat()
            animators += ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f).apply {
                interpolator = MotionTokens.EaseOut
            }
            animators += ObjectAnimator.ofFloat(
                view,
                View.TRANSLATION_Y,
                view.translationY,
                0f,
            ).apply { interpolator = MotionTokens.OverdampedSettle }
        }
        val fadeIn = AnimatorSet().apply {
            playTogether(*animators.toTypedArray())
            duration = durationMs
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (fadeAnimators[host] === animation) fadeAnimators.remove(host)
                    if (fadeGeneration[host] == generation) {
                        incoming.forEach {
                            it.alpha = 1f
                            it.translationY = 0f
                        }
                    }
                }

                override fun onAnimationCancel(animation: Animator) {
                    if (fadeAnimators[host] === animation) fadeAnimators.remove(host)
                }
            })
        }
        fadeAnimators[host] = fadeIn
        fadeIn.start()
    }

    private class InteractionState(
        val view: View,
        val enabled: Boolean,
        val clickable: Boolean,
        val focusable: Boolean,
        val important: Int,
    )

    private fun disableSubtree(view: View, states: MutableList<InteractionState>) {
        states += InteractionState(
            view = view,
            enabled = view.isEnabled,
            clickable = view.isClickable,
            focusable = view.isFocusable,
            important = view.importantForAccessibility,
        )
        view.isEnabled = false
        view.isClickable = false
        view.isFocusable = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) disableSubtree(view.getChildAt(index), states)
        }
    }

    private fun restoreInteraction(states: List<InteractionState>) {
        states.forEach { state ->
            if (state.view.parent != null) {
                state.view.isEnabled = state.enabled
                state.view.isClickable = state.clickable
                state.view.isFocusable = state.focusable
                state.view.importantForAccessibility = state.important
            }
        }
    }

    /** 只在可见性真正变化时做淡入，避免重复动画。 */
    fun fadeIn(view: View) {
        if (view.visibility == View.VISIBLE && view.alpha >= 1f) return
        if (AppMotion.reducedMotion(view.context)) {
            view.alpha = 1f
            view.visibility = View.VISIBLE
            return
        }
        view.alpha = 0f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).setDuration(FADE_MS).start()
    }

    /** 淡出后置 GONE。 */
    fun fadeOut(view: View) {
        if (view.visibility != View.VISIBLE) return
        if (AppMotion.reducedMotion(view.context)) {
            view.visibility = View.GONE
            view.alpha = 1f
            return
        }
        view.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
            view.visibility = View.GONE
            view.alpha = 1f
        }.start()
    }

    /** 段落间距辅助，避免每个面板重复算 dp。 */
    fun verticalGap(context: Context, dpValue: Int = 12): View =
        View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(context, dpValue)) }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
}
