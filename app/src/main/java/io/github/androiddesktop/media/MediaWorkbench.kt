package io.github.androiddesktop.media

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.navigation.NavigationBarView
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.MaterialSurfaceControls

/**
 * View counterpart of ImageToolbox AdaptiveBottomScaffoldLayoutScreen.
 * The managed window can be portrait on a landscape display. Keep the same preview surface
 * attached while moving the tools between a bounded bottom sheet and the trailing pane.
 */
internal class MediaWorkbench(
    activity: Activity,
    private val preview: View,
    private val allowSidePane: Boolean = true,
    initiallyVisible: Boolean = true,
) : LinearLayout(activity) {
    val tools = mediaColumn(activity)
    private val barHost = FrameLayout(activity).apply {
        setBackgroundColor(M3.SurfaceContainer)
        visibility = GONE
    }
    var mobile = false
        private set
    private var desktopRail: View? = null
    private var placeTools: ((Boolean) -> Unit)? = null
    private val inspector = object : ScrollView(activity) {
        var heightLimit = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val boundedHeight = if (heightLimit == 0) heightMeasureSpec
                else MeasureSpec.makeMeasureSpec(heightLimit, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, boundedHeight)
        }
    }.apply {
        setBackgroundColor(M3.SurfaceContainerLow)
        addView(tools, FrameLayout.LayoutParams(-1, -2))
    }

    var onToolsVisibilityChanged: ((Boolean) -> Unit)? = null
    var onAspectChanged: ((Float) -> Unit)? = null
    var railInset = 0
    var aspect = 0f
        private set
    fun contentAspect(value: Float) {
        if (value <= 0f || !value.isFinite() || aspect == value) return
        aspect = value
        onAspectChanged?.invoke(value)
    }
    val outsideTools = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        clipToPadding = false
        setPadding(mediaDp(5), mediaDp(5), mediaDp(5), mediaDp(5))
    }
    var windowTools = false
        private set
    var onWindowToolsAttached: (() -> Unit)? = null

    fun attachWindowTools() {
        windowTools = true
        onWindowToolsAttached?.invoke()
        requestLayout()
    }
    var toolsVisible = initiallyVisible
        private set

    init {
        if (!toolsVisible) inspector.visibility = GONE
        addView(preview, LayoutParams(-1, 0, 1f))
        addView(inspector, LayoutParams(-1, -2))
        addView(barHost, LayoutParams(-1, -2))
    }

    fun installMobileBar(bar: View) {
        barHost.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    }

    fun installDesktopRail(rail: View, place: (Boolean) -> Unit) {
        desktopRail = rail
        placeTools = place
        rail.visibility = GONE
        addView(rail, 0, LayoutParams(mediaDp(56), -1))
    }

    fun applyMode(mode: DesktopDisplayMode) {
        val phone = mode == DesktopDisplayMode.Android
        if (mobile == phone) return
        mobile = phone
        barHost.animate().cancel()
        barHost.alpha = 1f
        barHost.visibility = if (mobile && toolsVisible) VISIBLE else GONE
        inspector.scrollTo(0, 0)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (windowTools && !mobile) {
            orientation = VERTICAL
            desktopRail?.let { rail ->
                if (rail.parent !== outsideTools) {
                    removeView(rail)
                    outsideTools.addView(rail, FrameLayout.LayoutParams(-1, -2))
                    rail.visibility = VISIBLE
                    placeTools?.invoke(true)
                }
            }
            val contentWidth = MeasureSpec.makeMeasureSpec((w - railInset).coerceAtLeast(1), MeasureSpec.EXACTLY)
            preview.measure(contentWidth, heightMeasureSpec)
            inspector.heightLimit = minOf(h * 2 / 3, mediaDp(248))
            if (inspector.visibility != GONE) inspector.measure(contentWidth, heightMeasureSpec)
            setMeasuredDimension(w, h)
            return
        }
        desktopRail?.let { rail ->
            if (rail.parent === outsideTools) {
                outsideTools.removeView(rail)
                rail.visibility = GONE
                placeTools?.invoke(false)
                addView(rail, 0, LayoutParams(mediaDp(56), -1))
            }
        }
        val side = !mobile && allowSidePane && w >= mediaDp(680) && w >= h
        orientation = if (side) HORIZONTAL else VERTICAL
        desktopRail?.let { rail ->
            val showRail = side && toolsVisible
            if (showRail != (rail.visibility == VISIBLE)) {
                rail.visibility = if (showRail) VISIBLE else GONE
                placeTools?.invoke(showRail)
            }
        }
        preview.layoutParams.apply {
            width = if (side) 0 else -1
            height = if (side) -1 else 0
        }
        inspector.layoutParams.apply {
            width = if (side) (w * 2 / 5).coerceIn(mediaDp(320), mediaDp(400)) else -1
            height = if (side) -1 else -2
        }
        inspector.heightLimit = when {
            side -> 0
            mobile && barHost.visibility == VISIBLE -> {
                val nav = barHost.getChildAt(0) as? BottomNavigationView
                if (nav != null) {
                    val compact = h < mediaDp(280)
                    val labels = if (compact) NavigationBarView.LABEL_VISIBILITY_UNLABELED
                        else NavigationBarView.LABEL_VISIBILITY_LABELED
                    if (nav.labelVisibilityMode != labels) nav.labelVisibilityMode = labels
                    nav.layoutParams.height = if (compact) mediaDp(56) else -2
                }
                measureChild(barHost, widthMeasureSpec, heightMeasureSpec)
                // The active tool can scroll, while its switcher stays within thumb reach.
                val available = h - barHost.measuredHeight
                val previewMin = maxOf(available / 3, minOf(h / 3, mediaDp(96)))
                (available - previewMin).coerceAtLeast(1)
            }
            else -> minOf(h * 3 / 5, maxOf(h / 2, mediaDp(156)))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!windowTools || mobile) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        preview.layout(0, 0, preview.measuredWidth, height)
        if (inspector.visibility != GONE) inspector.layout(0, height - inspector.measuredHeight, inspector.measuredWidth, height)
    }

    fun showTools(show: Boolean) {
        if (toolsVisible == show) return
        toolsVisible = show
        onToolsVisibilityChanged?.invoke(show)
        if (desktopRail != null) requestLayout()
        inspector.animate().cancel()
        if (show) MaterialSurfaceControls.fadeIn(inspector) else MaterialSurfaceControls.fadeOut(inspector)
        if (mobile) {
            barHost.animate().cancel()
            if (show) MaterialSurfaceControls.fadeIn(barHost) else MaterialSurfaceControls.fadeOut(barHost)
        }
    }

    /** Keep the first control of the active tool reachable in a short window. */
    fun reveal(section: View) {
        val phoneLayout = mobile
        inspector.doOnNextLayout {
            if (phoneLayout != mobile || section.visibility != VISIBLE) return@doOnNextLayout
            val y = if (section.bottom <= inspector.height) 0 else section.top
            if (AppMotion.reducedMotion(context)) inspector.scrollTo(0, y)
            else inspector.smoothScrollTo(0, y)
        }
        tools.requestLayout()
    }
}

internal fun mediaNavigation(activity: Activity, items: List<Pair<String, Int>>, select: (Int) -> Unit) =
    BottomNavigationView(activity).apply {
        isItemHorizontalTranslationEnabled = false
        setBackgroundColor(M3.SurfaceContainer)
        items.forEachIndexed { index, (title, icon) ->
            menu.add(0, View.generateViewId(), index, title).setIcon(icon)
        }
        setOnItemSelectedListener { item ->
            select(item.order)
            true
        }
    }

/**
 * Jetcaster PlayerButtons (android/compose-samples 924e1b5587f54f1a8b48c39aee0f30c2f503f97d)
 * uses a 186 x 136 dp audio toggle and 68 dp seek targets. Keep the same hierarchy when a
 * short phone or a video needs more room above the transport.
 */
internal class MobileTransport(activity: Activity, private val audioOnly: Boolean) : LinearLayout(activity) {
    init {
        gravity = Gravity.CENTER
        setPadding(0, mediaDp(4), 0, mediaDp(4))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val large = audioOnly && h >= mediaDp(440)
        val compact = h < mediaDp(280)
        val edge = minOf(mediaDp(56), maxOf(mediaDp(48), w / 6))
        val seek = minOf(mediaDp(if (large) 68 else 56), maxOf(mediaDp(48), w / 6))
        val playHeight = mediaDp(if (large) 136 else if (compact) 56 else 72)
        val playWidth = minOf(mediaDp(if (large) 186 else 104), w - 2 * (edge + seek))
        for (i in 0 until childCount) {
            val button = getChildAt(i) as MaterialButton
            val size = if (i == 1 || i == 3) seek else edge
            button.layoutParams.apply {
                width = if (w < mediaDp(240)) w / 5 else if (i == 2) playWidth else size
                height = if (i == 2) playHeight else size
            }
            if (i == 2) {
                val icon = minOf(button.layoutParams.width / 2, playHeight / 2)
                if (button.iconSize != icon) button.iconSize = icon
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal fun mediaColumn(activity: Activity) = LinearLayout(activity).apply {
    orientation = LinearLayout.VERTICAL
}

internal fun mediaRow(activity: Activity) = LinearLayout(activity).apply {
    gravity = Gravity.CENTER
    setPadding(mediaDp(8), 0, mediaDp(8), 0)
}

internal fun LinearLayout.scrollingRow(): HorizontalScrollView =
    HorizontalScrollView(context).also { container ->
        container.isFillViewport = true
        container.isHorizontalScrollBarEnabled = false
        container.addView(this, FrameLayout.LayoutParams(-2, -2))
    }

internal fun mediaHeading(
    activity: Activity,
    title: String,
    status: TextView,
    start: View? = null,
    end: View? = null,
): LinearLayout = mediaRow(activity).apply {
    minimumHeight = mediaDp(56)
    setPadding(mediaDp(8), mediaDp(4), mediaDp(8), mediaDp(4))
    start?.let { addView(it) }
    val metadata = mediaColumn(activity).apply {
        setPadding(mediaDp(8), 0, mediaDp(8), 0)
        addView(TextView(activity).apply {
            text = title
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setTextColor(M3.OnSurface)
            textSize = 16f
        })
        status.setPadding(0, 0, 0, 0)
        status.maxLines = 1
        status.ellipsize = TextUtils.TruncateAt.END
        addView(status)
    }
    addView(metadata, LinearLayout.LayoutParams(0, -2, 1f))
    end?.let { addView(it) }
}

internal fun mediaOption(activity: Activity, label: String, icon: Int = 0, click: () -> Unit): MaterialButton =
    BuiltinMaterialActions.text(activity).apply {
        text = label
        setSingleLine()
        isAllCaps = false
        minHeight = mediaDp(48)
        minWidth = mediaDp(48)
        setPaddingRelative(mediaDp(14), 0, mediaDp(14), 0)
        if (icon != 0) setIconResource(icon)
        val states = arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf())
        backgroundTintList = ColorStateList(states, intArrayOf(M3.PrimaryContainer, android.graphics.Color.TRANSPARENT))
        val ink = ColorStateList(states, intArrayOf(M3.OnPrimaryContainer, M3.OnSurfaceVariant))
        setTextColor(ink)
        iconTint = ink
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = mediaDp(4) }
        DesktopCapsuleControls.installPressFeedback(this)
        setOnClickListener { click() }
    }

internal fun MaterialButton.asFloatingMediaButton() = apply {
    val states = arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf())
    backgroundTintList = ColorStateList(states, intArrayOf(M3.PrimaryContainer, M3.SurfaceContainerHigh))
    iconTint = ColorStateList(states, intArrayOf(M3.OnPrimaryContainer, M3.OnSurface))
    cornerRadius = mediaDp(24)
    insetTop = 0
    insetBottom = 0
    minimumWidth = 0
    minimumHeight = 0
    elevation = mediaDp(3).toFloat()
    layoutParams = LinearLayout.LayoutParams(mediaDp(48), mediaDp(48)).apply { bottomMargin = mediaDp(6) }
}

internal fun MaterialButton.asMediaPrimary() = apply {
    if (text.isNullOrEmpty()) {
        gravity = Gravity.CENTER
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        iconPadding = 0
    }
    val states = arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf())
    backgroundTintList = ColorStateList(states, intArrayOf(M3.Primary, M3.SurfaceContainerHighest))
    val ink = ColorStateList(states, intArrayOf(M3.OnPrimary, M3.Outline))
    iconTint = ink
    setTextColor(ink)
    DesktopCapsuleControls.installPressFeedback(this)
}

/** Return the selected item to the viewport after keyboard navigation or undo. */
internal fun LinearLayout.selectMediaItem(index: Int) {
    for (position in 0 until childCount) {
        val item = getChildAt(position)
        if (item.isSelected == (position == index)) continue
        item.isSelected = position == index
        if (item.isSelected) {
            val strip = parent as? HorizontalScrollView ?: continue
            val reveal = {
                val x = (item.left + item.right - strip.width) / 2
                if (AppMotion.reducedMotion(context)) strip.scrollTo(x, 0)
                else strip.smoothScrollTo(x, 0)
            }
            if (isLaidOut && isShown) reveal() else doOnNextLayout { if (item.isSelected) reveal() }
        }
    }
}
