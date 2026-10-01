package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 宿主侧的最小接口：引导界面只依赖这些入口，其余桌面实现细节留在 MainActivity 内部。
 */
internal interface DesktopOnboardingHost {
    val onboardingActivity: Activity
    val onboardingRootLayer: FrameLayout
    val onboardingBlurTarget: BlurTarget?

    /** 连续性转场的起点（通常是底栏的启动台入口）；为空时退化为屏幕底部中央。 */
    val onboardingAnchor: View?

    /** 当前已持久化的默认模式。 */
    val onboardingSelectedMode: DesktopDisplayMode

    /** 只持久化选择，不立刻应用（避免引导尚未结束就弹出授权流程）。 */
    fun onboardingSelectDisplayMode(mode: DesktopDisplayMode)

    /** 引导结束：记录完成标记并一次性应用所选模式。 */
    fun onboardingMarkComplete()
}

/**
 * 首次启动的「启动引导」。
 *
 * 交互骨架：
 * 1. 选择默认模式（移动模式 / 桌面模式）；
 * 2. 介绍基本组件（顶栏 / 底栏 / 启动台 / 领航工作台 / 应用窗口）；
 * 3. 收尾并进入桌面。
 *
 * 动效骨架：面板不是凭空淡入，而是从 [DesktopOnboardingHost.onboardingAnchor]（底栏启动台入口）
 * 的矩形“生长”成整块面板 —— 位置、尺寸与圆角同时插值，形成连续的容器形变（container transform）；
 * 步骤之间面板本身不动，只有内容横向交叉淡入淡出，进度条连续填充。
 */
internal class DesktopOnboardingOverlay(private val host: DesktopOnboardingHost) {

    companion object {
        const val PREFS_NAME = "androiddesktop.onboarding"
        const val KEY_COMPLETE = "onboarding_complete_v1"
        private const val TAG = "AndroiddesktopOnboarding"

        private const val StepCount = 3
        private const val PanelRadiusDp = 30
        private const val ChipRadiusDp = 14

        /** 低频、一次性的引导入场允许更舒展（motion 规范：日常 UI 快，低频引导可表达）。 */
        private const val EnterMs = MotionTokens.DmsLongMs
        private const val ExitMs = MotionTokens.DmsMediumMs
    }

    private val context: Context get() = host.onboardingActivity

    private var container: FrameLayout? = null
    private var panel: View? = null
    private var scrimView: View? = null
    private var blurView: BlurView? = null
    private var contentRoot: View? = null
    private var contentHost: FrameLayout? = null
    private var titleView: TextView? = null
    private var stepLabel: TextView? = null
    private var backButton: MaterialButton? = null
    private var nextButton: MaterialButton? = null
    private val progressSegments = mutableListOf<View>()
    private val modeCards = LinkedHashMap<DesktopDisplayMode, MaterialCardView>()
    private val modeChecks = LinkedHashMap<DesktopDisplayMode, ImageView>()

    private val morphOutline = MorphOutlineProvider()

    private var step = 0
    private var selectedMode: DesktopDisplayMode = host.onboardingSelectedMode
    private var transition: ValueAnimator? = null
    private var dismissing = false
    private var panelRadiusPx = 0f

    fun isShowing(): Boolean = container != null

    // ---------------------------------------------------------------- lifecycle

    fun show() {
        if (isShowing() || dismissing) return
        val activity = host.onboardingActivity
        if (activity.isFinishing || activity.isDestroyed) return
        val root = host.onboardingRootLayer
        if (!root.isAttachedToWindow) {
            root.post { show() }
            return
        }
        step = 0
        selectedMode = host.onboardingSelectedMode
        panelRadiusPx = dp(PanelRadiusDp).toFloat()

        val overlay = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            // 引导期间吞掉桌面手势，避免误触到底下的图标与窗口。
            setOnTouchListener { _, _ -> true }
        }
        val backdrop = buildBackdropBlur()
        if (backdrop != null) {
            overlay.addView(
                backdrop,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        val scrim = View(context).apply {
            background = GradientDrawable().apply { setColor(ColorUtils.setAlphaComponent(Color.BLACK, 130)) }
            alpha = 0f
        }
        overlay.addView(
            scrim,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        scrimView = scrim

        val panelView = buildPanel()
        panelView.alpha = 0f
        val panelWidth = min(dp(560), (metrics().widthPixels - dp(48)).coerceAtLeast(dp(300)))
        overlay.addView(
            panelView,
            FrameLayout.LayoutParams(panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )

        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        container = overlay
        panel = panelView
        blurView = backdrop
        renderStep(direction = 1, animate = false)
        Log.i(TAG, "onboardingShow step=$step mode=$selectedMode")

        panelView.post { runEnterTransition(attempt = 0, scrim = scrim, blur = backdrop) }
    }

    /** 返回键：先回退步骤，第一步再按则直接完成引导（不把用户困住）。 */
    fun back(): Boolean {
        if (!isShowing()) return false
        if (step > 0) {
            goTo(step - 1)
            return true
        }
        dismiss(complete = true)
        return true
    }

    fun dismiss(complete: Boolean) {
        val overlay = container ?: return
        if (dismissing) return
        dismissing = true
        transition?.cancel()
        transition = null
        if (complete) host.onboardingMarkComplete()

        val panelView = panel
        val content = contentRoot
        val root = host.onboardingRootLayer
        val remove = {
            if (overlay.parent === root) root.removeView(overlay)
            container = null
            panel = null
            scrimView = null
            blurView = null
            contentRoot = null
            contentHost = null
            titleView = null
            stepLabel = null
            backButton = null
            nextButton = null
            progressSegments.clear()
            modeCards.clear()
            modeChecks.clear()
            dismissing = false
            Log.i(TAG, "onboardingDismiss complete=$complete")
        }
        if (panelView == null || content == null || AppMotion.reducedMotion(context)) {
            remove()
            return
        }
        val start = currentMorphProgress()
        val animator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = AppMotion.duration(context, ExitMs).coerceAtLeast(1L)
            interpolator = MotionTokens.DmsEmphasizedAccel
            addUpdateListener { animation -> applyMorph(animation.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    remove()
                }

                override fun onAnimationCancel(animation: Animator) {
                    remove()
                }
            })
        }
        transition = animator
        animator.start()
    }

    // ---------------------------------------------------------------- step flow

    private fun goTo(target: Int) {
        if (target !in 0 until StepCount || target == step) return
        val direction = if (target > step) 1 else -1
        step = target
        renderStep(direction, animate = true)
    }

    private fun renderStep(direction: Int, animate: Boolean) {
        titleView?.text = stepTitle(step)
        stepLabel?.text = context.getString(R.string.onboarding_step_counter, step + 1, StepCount)
        updateProgress()
        updateFooter()

        val host = contentHost ?: return
        val content = buildStepContent(step)
        if (animate) {
            AppMotion.swapContent(host, content, direction)
        } else {
            host.removeAllViews()
            content.alpha = 1f
            host.addView(
                content,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    private fun stepTitle(index: Int): String = when (index) {
        0 -> context.getString(R.string.onboarding_title_welcome)
        1 -> context.getString(R.string.onboarding_title_components)
        else -> context.getString(R.string.onboarding_title_ready)
    }

    private fun updateProgress() {
        progressSegments.forEachIndexed { index, segment ->
            val active = index <= step
            segment.background = Material3Tokens.surface(
                if (active) Material3Tokens.Primary
                else ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 70),
                dp(2),
            )
        }
    }

    private fun updateFooter() {
        backButton?.visibility = if (step == 0) View.INVISIBLE else View.VISIBLE
        nextButton?.text = if (step == StepCount - 1) {
            context.getString(R.string.onboarding_action_start)
        } else {
            context.getString(R.string.onboarding_action_next)
        }
    }

    // ---------------------------------------------------------------- panel

    private fun buildPanel(): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(22), dp(26), dp(18))
            background = GradientDrawable().apply {
                setColor(Material3Tokens.SurfaceContainerHigh)
                cornerRadius = panelRadiusPx
            }
            outlineProvider = morphOutline
            clipToOutline = true
            elevation = dp(Material3Tokens.ElevationLevel5Dp).toFloat()
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
        }
        contentRoot = content

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleView = TextView(context).apply {
            Material3Tokens.run { titleStyle(21f) }
            text = stepTitle(0)
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stepLabel = TextView(context).apply {
            Material3Tokens.run { bodyStyle(12f) }
            text = context.getString(R.string.onboarding_step_counter, 1, StepCount)
        }
        header.addView(stepLabel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(
            buildProgressRow(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(14) },
        )

        val host = FrameLayout(context)
        contentHost = host
        content.addView(
            host,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, contentHeightPx()).apply {
                topMargin = dp(18)
            },
        )

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton = MaterialButton(context).apply {
            text = context.getString(R.string.onboarding_action_back)
            isAllCaps = false
            textSize = 14f
            cornerRadius = dp(14)
            minHeight = dp(44)
            insetTop = 0
            insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setOnClickListener { if (step > 0) goTo(step - 1) }
        }
        footer.addView(backButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        footer.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        nextButton = MaterialButton(context).apply {
            text = context.getString(R.string.onboarding_action_next)
            isAllCaps = false
            textSize = 14f
            cornerRadius = dp(14)
            minHeight = dp(44)
            minWidth = dp(120)
            insetTop = 0
            insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            setTextColor(Material3Tokens.OnPrimary)
            setOnClickListener {
                if (step < StepCount - 1) goTo(step + 1) else dismiss(complete = true)
            }
        }
        footer.addView(nextButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        content.addView(
            footer,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            },
        )

        card.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildProgressRow(): View {
        progressSegments.clear()
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = StepCount.toFloat()
        }
        repeat(StepCount) { index ->
            val segment = View(context)
            row.addView(
                segment,
                LinearLayout.LayoutParams(0, dp(4), 1f).apply { if (index > 0) leftMargin = dp(6) },
            )
            progressSegments += segment
        }
        return row
    }

    private fun buildBackdropBlur(): BlurView? {
        val target = host.onboardingBlurTarget ?: return null
        return try {
            BlurView(context).apply {
                setupWith(target)
                    .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 214))
                    .setBlurEnabled(true)
                    .setBlurRadius(dp(22).toFloat())
                alpha = 0f
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "BlurView unavailable; onboarding uses scrim only", error)
            null
        }
    }

    private fun contentHeightPx(): Int {
        val screenHeight = metrics().heightPixels
        return min(dp(330), (screenHeight * 0.44f).roundToInt()).coerceAtLeast(dp(196))
    }

    // ---------------------------------------------------------------- step content

    private fun buildStepContent(index: Int): View = when (index) {
        0 -> buildModeStep()
        1 -> buildComponentStep()
        else -> buildReadyStep()
    }

    private fun buildModeStep(): View {
        modeCards.clear()
        modeChecks.clear()
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(bodyText(context.getString(R.string.onboarding_mode_intro)))

        column.addView(
            buildModeCard(
                mode = DesktopDisplayMode.Android,
                title = context.getString(R.string.onboarding_mode_mobile_title),
                detail = context.getString(R.string.onboarding_mode_mobile_detail),
                iconRes = R.drawable.ic_material_apps_24,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            },
        )
        column.addView(
            buildModeCard(
                mode = DesktopDisplayMode.Desktop,
                title = context.getString(R.string.onboarding_mode_desktop_title),
                detail = context.getString(R.string.onboarding_mode_desktop_detail),
                iconRes = R.drawable.ic_desktop_24,
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )
        column.addView(
            hintText(context.getString(R.string.onboarding_mode_hint)),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            },
        )
        updateModeCards()
        return scrollable(column)
    }

    private fun buildModeCard(
        mode: DesktopDisplayMode,
        title: String,
        detail: String,
        iconRes: Int,
    ): MaterialCardView {
        val card = MaterialCardView(context).apply {
            radius = dp(20).toFloat()
            strokeWidth = dp(1)
            cardElevation = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { selectMode(mode) }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Material3Tokens.OnSurfaceVariant)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(26), dp(26)))

        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(10), 0)
        }
        text.addView(
            TextView(context).apply {
                Material3Tokens.run { titleStyle(16f) }
                this.text = title
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        text.addView(
            TextView(context).apply {
                Material3Tokens.run { bodyStyle(12.5f) }
                this.text = detail
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            },
        )
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val check = ImageView(context).apply {
            setImageResource(R.drawable.ic_check_24)
            setColorFilter(Material3Tokens.Primary)
            alpha = 0f
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        row.addView(check, LinearLayout.LayoutParams(dp(22), dp(22)))

        card.addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        modeCards[mode] = card
        modeChecks[mode] = check
        return card
    }

    private fun selectMode(mode: DesktopDisplayMode) {
        if (selectedMode == mode) return
        selectedMode = mode
        host.onboardingSelectDisplayMode(mode)
        updateModeCards()
        Log.i(TAG, "onboardingModeSelected mode=$mode")
    }

    private fun updateModeCards() {
        modeCards.forEach { (mode, card) ->
            val active = mode == selectedMode
            card.strokeWidth = dp(if (active) 2 else 1)
            card.strokeColor = if (active) {
                Material3Tokens.Primary
            } else {
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 120)
            }
            card.setCardBackgroundColor(
                if (active) ColorUtils.setAlphaComponent(Material3Tokens.Primary, 26)
                else Material3Tokens.SurfaceContainer,
            )
            (card.getChildAt(0) as? ViewGroup)?.let { row ->
                val title = ((row.getChildAt(1) as? ViewGroup)?.getChildAt(0) as? TextView)
                title?.setTextColor(if (active) Material3Tokens.Primary else Material3Tokens.OnSurface)
            }
            modeChecks[mode]?.alpha = if (active) 1f else 0f
        }
    }

    private fun buildComponentStep(): View {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(bodyText(context.getString(R.string.onboarding_components_intro)))
        componentIntros().forEachIndexed { index, intro ->
            column.addView(
                buildComponentRow(intro),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = if (index == 0) dp(14) else dp(10)
                },
            )
        }
        column.addView(
            hintText(context.getString(R.string.onboarding_components_hint)),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            },
        )
        return scrollable(column)
    }

    private data class ComponentIntro(val mock: ComponentMock, val name: String, val detail: String)

    private fun componentIntros(): List<ComponentIntro> = listOf(
        ComponentIntro(
            ComponentMock.TopBar,
            context.getString(R.string.onboarding_component_top_bar),
            context.getString(R.string.onboarding_component_top_bar_detail),
        ),
        ComponentIntro(
            ComponentMock.BottomBar,
            context.getString(R.string.onboarding_component_bottom_bar),
            context.getString(R.string.onboarding_component_bottom_bar_detail),
        ),
        ComponentIntro(
            ComponentMock.Launchpad,
            context.getString(R.string.onboarding_component_launchpad),
            context.getString(R.string.onboarding_component_launchpad_detail),
        ),
        ComponentIntro(
            ComponentMock.Workbench,
            context.getString(R.string.onboarding_component_workbench),
            context.getString(R.string.onboarding_component_workbench_detail),
        ),
        ComponentIntro(
            ComponentMock.Window,
            context.getString(R.string.onboarding_component_window),
            context.getString(R.string.onboarding_component_window_detail),
        ),
    )

    private fun buildComponentRow(intro: ComponentIntro): View {
        val card = MaterialCardView(context).apply {
            radius = dp(18).toFloat()
            strokeWidth = dp(1)
            strokeColor = ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 110)
            setCardBackgroundColor(Material3Tokens.SurfaceContainer)
            cardElevation = 0f
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(14), dp(12))
        }
        row.addView(buildComponentMock(intro.mock), LinearLayout.LayoutParams(dp(84), dp(52)))
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        text.addView(
            TextView(context).apply {
                Material3Tokens.run { titleStyle(15f) }
                this.text = intro.name
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        text.addView(
            TextView(context).apply {
                Material3Tokens.run { bodyStyle(12.5f) }
                this.text = intro.detail
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
            },
        )
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildReadyStep(): View {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val desktopMode = selectedMode == DesktopDisplayMode.Desktop
        column.addView(
            bodyText(
                context.getString(
                    if (desktopMode) R.string.onboarding_ready_desktop else R.string.onboarding_ready_mobile,
                ),
            ),
        )
        column.addView(
            buildSummaryChip(
                context.getString(
                    if (desktopMode) R.string.onboarding_mode_desktop_title else R.string.onboarding_mode_mobile_title,
                ),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            },
        )
        column.addView(
            hintText(
                context.getString(
                    if (desktopMode) R.string.onboarding_ready_desktop_hint else R.string.onboarding_ready_mobile_hint,
                ),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            },
        )
        column.addView(
            hintText(context.getString(R.string.onboarding_ready_settings_hint)),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )
        return scrollable(column)
    }

    private fun buildSummaryChip(label: String): View {
        val chip = TextView(context).apply {
            text = label
            textSize = 14f
            setTextColor(Material3Tokens.OnPrimaryContainer)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = Material3Tokens.surface(Material3Tokens.PrimaryContainer, dp(ChipRadiusDp))
        }
        return chip
    }

    private fun bodyText(value: String): TextView = TextView(context).apply {
        Material3Tokens.run { bodyStyle(13.5f) }
        text = value
    }

    private fun hintText(value: String): TextView = TextView(context).apply {
        Material3Tokens.run { bodyStyle(12f) }
        setTextColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 220))
        text = value
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SecondaryContainer, 120),
            dp(14),
        )
    }

    private fun scrollable(content: View): View = ScrollView(context).apply {
        isFillViewport = true
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(
            content,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    // ---------------------------------------------------------------- component mocks

    private enum class ComponentMock { TopBar, BottomBar, Launchpad, Workbench, Window }

    /** 用真实组件同一套语义色与圆角画“示意图”，让介绍和桌面本身保持视觉连续。 */
    private fun buildComponentMock(kind: ComponentMock): View {
        val frame = FrameLayout(context)
        frame.background = Material3Tokens.surface(
            ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 255),
            dp(12),
            ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 90),
            1,
        )
        when (kind) {
            ComponentMock.TopBar -> {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), 0, dp(8), 0)
                }
                row.addView(block(26, 10, 5, Material3Tokens.Primary))
                row.addView(block(10, 10, 5, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150)), spacer(dp(5)))
                row.addView(block(10, 10, 5, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150)))
                frame.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(22), Gravity.CENTER))
            }

            ComponentMock.BottomBar -> {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                repeat(3) { index ->
                    row.addView(
                        block(12, 12, 4, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 160)),
                        LinearLayout.LayoutParams(dp(12), dp(12)).apply { if (index > 0) leftMargin = dp(5) },
                    )
                }
                row.addView(
                    block(16, 16, 6, Material3Tokens.Primary),
                    LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(8) },
                )
                frame.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(20), Gravity.CENTER))
            }

            ComponentMock.Launchpad -> {
                val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                repeat(2) { rowIndex ->
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    repeat(3) { columnIndex ->
                        val active = rowIndex == 0 && columnIndex == 0
                        row.addView(
                            block(
                                12,
                                12,
                                4,
                                if (active) Material3Tokens.Primary
                                else ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150),
                            ),
                            LinearLayout.LayoutParams(dp(12), dp(12)).apply { if (columnIndex > 0) leftMargin = dp(6) },
                        )
                    }
                    grid.addView(
                        row,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(12)).apply {
                            if (rowIndex > 0) topMargin = dp(6)
                        },
                    )
                }
                frame.addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }

            ComponentMock.Workbench -> {
                val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
                column.addView(block(38, 7, 3, Material3Tokens.Primary))
                column.addView(
                    block(30, 6, 3, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150)),
                    LinearLayout.LayoutParams(dp(30), dp(6)).apply { topMargin = dp(6) },
                )
                column.addView(
                    block(24, 6, 3, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 110)),
                    LinearLayout.LayoutParams(dp(24), dp(6)).apply { topMargin = dp(6) },
                )
                frame.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }

            ComponentMock.Window -> {
                val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                column.addView(
                    block(52, 7, 3, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 170)),
                    LinearLayout.LayoutParams(dp(52), dp(7)),
                )
                val panes = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                panes.addView(
                    block(25, 22, 4, ColorUtils.setAlphaComponent(Material3Tokens.Primary, 130)),
                    LinearLayout.LayoutParams(dp(25), dp(22)),
                )
                panes.addView(
                    block(25, 22, 4, ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 110)),
                    LinearLayout.LayoutParams(dp(25), dp(22)).apply { leftMargin = dp(4) },
                )
                column.addView(
                    panes,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(22)).apply { topMargin = dp(6) },
                )
                frame.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            }
        }
        return frame
    }

    private fun block(widthDp: Int, heightDp: Int, radiusDp: Int, color: Int): View = View(context).apply {
        background = Material3Tokens.surface(color, dp(radiusDp))
    }.also {
        it.layoutParams = LinearLayout.LayoutParams(dp(widthDp), dp(heightDp))
    }

    private fun spacer(widthDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(dp(widthDp), 1)

    // ---------------------------------------------------------------- container transform

    private class MorphOutlineProvider : ViewOutlineProvider() {
        var radiusPx: Float = 0f
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx.coerceAtLeast(0f))
        }
    }

    private fun runEnterTransition(attempt: Int, scrim: View, blur: BlurView?) {
        val panelView = panel ?: return
        val root = host.onboardingRootLayer
        if (panelView.width <= 0 || panelView.height <= 0 || root.width <= 0) {
            if (attempt < 4) panelView.post { runEnterTransition(attempt + 1, scrim, blur) }
            else finishEnterWithoutAnimation(scrim, blur)
            return
        }
        if (AppMotion.reducedMotion(context)) {
            finishEnterWithoutAnimation(scrim, blur)
            return
        }

        val anchor = anchorRectInRoot()
        val panelRect = viewRectInRoot(panelView, root) ?: run {
            finishEnterWithoutAnimation(scrim, blur)
            return
        }
        if (panelRect.width() <= 0f || panelRect.height() <= 0f) {
            finishEnterWithoutAnimation(scrim, blur)
            return
        }

        val startScaleX = (anchor.width() / panelRect.width()).coerceIn(0.04f, 1f)
        val startScaleY = (anchor.height() / panelRect.height()).coerceIn(0.04f, 1f)
        val startX = anchor.centerX() - panelRect.centerX()
        val startY = anchor.centerY() - panelRect.centerY()
        val startRadius = min(anchor.width(), anchor.height()) / 2f

        morphOutline.radiusPx = startRadius
        panelView.outlineProvider = morphOutline
        panelView.clipToOutline = true
        panelView.alpha = 1f
        panelView.scaleX = startScaleX
        panelView.scaleY = startScaleY
        panelView.translationX = startX
        panelView.translationY = startY
        panelView.invalidateOutline()
        contentRoot?.alpha = 0f

        val blurController = blur
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = AppMotion.duration(context, EnterMs).coerceAtLeast(1L)
            interpolator = MotionTokens.DmsEmphasizedDecel
            addUpdateListener { animation ->
                val progress = animation.animatedValue as Float
                panelView.scaleX = lerp(startScaleX, 1f, progress)
                panelView.scaleY = lerp(startScaleY, 1f, progress)
                panelView.translationX = lerp(startX, 0f, progress)
                panelView.translationY = lerp(startY, 0f, progress)
                morphOutline.radiusPx = lerp(startRadius, panelRadiusPx, progress)
                panelView.invalidateOutline()
                contentRoot?.alpha = ((progress - 0.42f) / 0.58f).coerceIn(0f, 1f)
                scrim.alpha = (progress * 1.6f).coerceIn(0f, 1f)
                blurController?.alpha = (progress * 1.4f).coerceIn(0f, 1f)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    transition = null
                    settlePanel(panelView, scrim, blurController)
                }
                override fun onAnimationCancel(animation: Animator) = Unit
            })
        }
        transition = animator
        animator.start()
        Log.i(TAG, "onboardingEnter anchor=${anchor.toShortString()} scale=($startScaleX,$startScaleY)")
    }

    private fun finishEnterWithoutAnimation(scrim: View, blur: BlurView?) {
        val panelView = panel ?: return
        morphOutline.radiusPx = panelRadiusPx
        panelView.outlineProvider = morphOutline
        panelView.clipToOutline = true
        panelView.invalidateOutline()
        settlePanel(panelView, scrim, blur)
    }

    private fun settlePanel(panelView: View, scrim: View, blur: BlurView?) {
        panelView.alpha = 1f
        panelView.scaleX = 1f
        panelView.scaleY = 1f
        panelView.translationX = 0f
        panelView.translationY = 0f
        contentRoot?.alpha = 1f
        scrim.alpha = 1f
        blur?.alpha = 1f
    }

    private fun currentMorphProgress(): Float {
        val value = transition?.animatedValue as? Float
        return value ?: 1f
    }

    private fun applyMorph(progress: Float) {
        val panelView = panel ?: return
        val root = host.onboardingRootLayer
        val panelRect = viewRectInRoot(panelView, root) ?: return
        val anchor = anchorRectInRoot()
        val startScaleX = (anchor.width() / panelRect.width()).coerceIn(0.04f, 1f)
        val startScaleY = (anchor.height() / panelRect.height()).coerceIn(0.04f, 1f)
        val startX = anchor.centerX() - panelRect.centerX()
        val startY = anchor.centerY() - panelRect.centerY()
        val startRadius = min(anchor.width(), anchor.height()) / 2f
        panelView.scaleX = lerp(startScaleX, 1f, progress)
        panelView.scaleY = lerp(startScaleY, 1f, progress)
        panelView.translationX = lerp(startX, 0f, progress)
        panelView.translationY = lerp(startY, 0f, progress)
        morphOutline.radiusPx = lerp(startRadius, panelRadiusPx, progress)
        panelView.invalidateOutline()
        contentRoot?.alpha = ((progress - 0.42f) / 0.58f).coerceIn(0f, 1f)
        scrimView?.alpha = (progress * 1.6f).coerceIn(0f, 1f)
        blurView?.alpha = (progress * 1.4f).coerceIn(0f, 1f)
    }

    private fun anchorRectInRoot(): RectF {
        val root = host.onboardingRootLayer
        host.onboardingAnchor?.let { anchor ->
            NiriWindowMotion.anchorRect(anchor, root)?.let { rect ->
                if (rect.width() > 0f && rect.height() > 0f) return rect
            }
        }
        // 退路：屏幕底部中央（底栏所在的那一带）。
        val size = dp(64).toFloat()
        val centerX = root.width / 2f
        val centerY = (root.height - dp(58)).toFloat()
        return RectF(centerX - size / 2f, centerY - size / 2f, centerX + size / 2f, centerY + size / 2f)
    }

    private fun viewRectInRoot(view: View, root: View): RectF? {
        if (view.width <= 0 || view.height <= 0 || root.width <= 0) return null
        val viewLocation = IntArray(2)
        val rootLocation = IntArray(2)
        view.getLocationInWindow(viewLocation)
        root.getLocationInWindow(rootLocation)
        val left = (viewLocation[0] - rootLocation[0]).toFloat()
        val top = (viewLocation[1] - rootLocation[1]).toFloat()
        return RectF(left, top, left + view.width, top + view.height)
    }

    private fun lerp(from: Float, to: Float, progress: Float): Float = from + (to - from) * progress

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun metrics() = context.resources.displayMetrics
}
