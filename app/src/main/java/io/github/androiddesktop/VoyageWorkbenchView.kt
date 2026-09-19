package io.github.androiddesktop

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams

import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView
import java.util.Locale

/**
 * Full-screen VoyageOS-style workbench presentation.
 *
 * Kotlin owns Android views, app icons and the trusted-display surface. Rail state/order/selection is
 * transitioned by the Rust core through [DesktopCoreNative]. The white onboarding pages from the
 * reference video are intentionally not part of this surface.
 */
class VoyageWorkbenchView(
    context: Context,
    private val blurTarget: BlurTarget,
    private val availableApps: () -> List<DesktopApp>,
    private val resolveApp: (String) -> DesktopApp?,
    private val resolveIcon: (DesktopApp) -> Drawable,
        private val privilegeChannel: () -> DesktopPrivilegeChannel,
    private val onSessionState: (EmbeddedAppSurfaceView.State) -> Unit,
    private val onOpenStateChanged: (Boolean) -> Unit,
) : FrameLayout(context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var stateJson: String = prefs.getString(PREF_STATE, null) ?: EMPTY_STATE

    private val mainCard: BlurView
    private val contentHost: FrameLayout
    private val railApps: LinearLayout
    private val railCard: BlurView
    private var picker: View? = null
    private var activeSession: EmbeddedAppSurfaceView? = null
    private var activePackage: String = ""

    init {
        isClickable = true
        isFocusable = true
        visibility = View.GONE
        alpha = 0f
        setBackgroundColor(ColorUtils.setAlphaComponent(Material3Tokens.PrimaryContainer, 48))

        seedRailIfEmpty()

        mainCard = buildMainCard()
        addView(mainCard, mainLayoutParams())

        railCard = buildRailCard()
        addView(railCard, railLayoutParams())

        contentHost = mainCard.getChildAt(0) as FrameLayout
        railApps = ((railCard.getChildAt(0) as LinearLayout).getChildAt(1) as ScrollView).getChildAt(0) as LinearLayout
        renderRail()
        restoreSelection()
    }

    fun open() {
        if (visibility == View.VISIBLE) return
                visibility = View.VISIBLE
        onOpenStateChanged(true)
        alpha = 0f
        mainCard.translationY = dp(18).toFloat()
        mainCard.scaleX = 0.985f
        mainCard.scaleY = 0.985f
        railCard.translationX = dp(34).toFloat()
        railCard.alpha = 0f
        animate().cancel()
        animate().alpha(1f).setDuration(190L).start()
        mainCard.animate().cancel()
        mainCard.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
        railCard.animate().cancel()
        railCard.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(210L)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    fun close() {
        if (visibility != View.VISIBLE) return
        dismissPicker()
        clearSelection()
        releaseActiveSession()
        animate().cancel()
        mainCard.animate().cancel()
        railCard.animate().cancel()
        mainCard.animate()
            .translationY(dp(10).toFloat())
            .scaleX(0.992f)
            .scaleY(0.992f)
            .setDuration(145L)
            .setInterpolator(MotionTokens.EaseInOut)
            .start()
        railCard.animate()
            .translationX(dp(26).toFloat())
            .alpha(0f)
            .setDuration(135L)
            .setInterpolator(MotionTokens.EaseInOut)
            .start()
        animate()
            .alpha(0f)
            .setDuration(155L)
            .setInterpolator(MotionTokens.EaseInOut)
                        .withEndAction {
                visibility = View.GONE
                onOpenStateChanged(false)
                alpha = 1f
                mainCard.translationY = 0f
                mainCard.scaleX = 1f
                mainCard.scaleY = 1f
                railCard.translationX = 0f
                railCard.alpha = 1f
            }
            .start()
    }

    fun isOpen(): Boolean = visibility == View.VISIBLE

        fun refreshIcons() {
        if (visibility != View.VISIBLE) return
        renderRail()
    }

    fun release() {
        dismissPicker()
        releaseActiveSession()
    }

    private fun buildMainCard(): BlurView {
        val host = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
        }
        showEmptyState(host)
        return BlurView(context).apply {
            clipRounded(this, 30)
            setupWith(blurTarget)
                .setBlurRadius(28f)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerLowest, 220))
                .setBlurEnabled(true)
            addView(host, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun buildRailCard(): BlurView {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        column.addView(
            iconButton(R.drawable.ic_close_24, context.getString(R.string.workbench_close)) { close() },
            LinearLayout.LayoutParams(dp(52), dp(52)).apply { bottomMargin = dp(6) },
        )

        val scroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        scroll.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        column.addView(
            iconButton(R.drawable.ic_add_24, context.getString(R.string.workbench_add_app)) { showPicker() },
            LinearLayout.LayoutParams(dp(52), dp(52)).apply { topMargin = dp(8) },
        )

        return BlurView(context).apply {
            clipRounded(this, 28)
            setupWith(blurTarget)
                .setBlurRadius(24f)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.PrimaryContainer, 108))
                .setBlurEnabled(true)
            background = Material3Tokens.surface(
                Color.TRANSPARENT,
                dp(28),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 70),
                dp(1).coerceAtLeast(1),
            )
            addView(column, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun renderRail() {
        synchronizeMissingPackages()
        val selected = selectedPackage()
        railApps.removeAllViews()
        packages().forEach { packageName ->
            val app = resolveApp(packageName) ?: return@forEach
            val selectedNow = packageName == selected
            val slot = FrameLayout(context).apply {
                isClickable = true
                isFocusable = true
                contentDescription = app.label
                background = Material3Tokens.ripple(
                    if (selectedNow) ColorUtils.setAlphaComponent(Material3Tokens.Primary, 42) else Color.TRANSPARENT,
                    dp(18),
                )
                setOnClickListener { selectApp(app) }
                setOnLongClickListener {
                    removeApp(packageName)
                    true
                }
            }
            val icon = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(resolveIcon(app))
                isClickable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            slot.addView(icon, LayoutParams(dp(42), dp(42), Gravity.CENTER))
            if (selectedNow) {
                slot.addView(
                    View(context).apply {
                        background = Material3Tokens.surface(Material3Tokens.Primary, dp(2))
                    },
                    LayoutParams(dp(28), dp(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                        bottomMargin = dp(2)
                    },
                )
            }
            railApps.addView(
                slot,
                LinearLayout.LayoutParams(dp(58), dp(58)).apply { bottomMargin = dp(6) },
            )
        }
    }

    private fun showPicker() {
        if (picker != null) return
        val panel = BlurView(context).apply {
            alpha = 0f
            scaleX = 0.985f
            scaleY = 0.985f
            clipRounded(this, 24)
            setupWith(blurTarget)
                .setBlurRadius(30f)
                .setOverlayColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainer, 204))
                .setBlurEnabled(true)
            background = Material3Tokens.surface(
                Color.TRANSPARENT,
                dp(24),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 70),
                dp(1).coerceAtLeast(1),
            )
        }

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(18))
        }
        val titleRow = FrameLayout(context)
        titleRow.addView(
            TextView(context).apply {
                text = context.getString(R.string.workbench_add_title)
                textSize = 20f
                setTextColor(Material3Tokens.OnSurface)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL
            },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.START),
        )
        titleRow.addView(
            iconButton(R.drawable.ic_close_24, context.getString(R.string.workbench_picker_close)) { dismissPicker() },
            FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END),
        )
        column.addView(titleRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))

        val scroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val groups = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        buildPickerGroups(groups)
        scroll.addView(groups, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        panel.addView(column, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        picker = panel
        contentHost.addView(
            panel,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                leftMargin = dp(92)
                topMargin = dp(62)
                rightMargin = dp(44)
                bottomMargin = dp(58)
            },
        )
        panel.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(170L)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    private fun buildPickerGroups(host: LinearLayout) {
        val apps = availableApps()
            .asSequence()
            .filter { it.packageName.isNotBlank() && !it.packageName.startsWith(INTERNAL_PACKAGE_PREFIX) }
            .sortedWith(compareBy<DesktopApp> { it.label.lowercase(Locale.ROOT) })
            .toList()
        val grouped = apps.groupBy(::sectionFor)
            .toSortedMap(compareBy<String> { if (it == "#") "" else it })
        grouped.forEach { (section, sectionApps) ->
            host.addView(
                TextView(context).apply {
                    text = section
                    textSize = 12f
                    setTextColor(Material3Tokens.OnSurfaceVariant)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setPadding(0, dp(12), 0, dp(7))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            val grid = GridLayout(context).apply {
                columnCount = if (resources.configuration.screenWidthDp >= 900) 7 else 6
                alignmentMode = GridLayout.ALIGN_BOUNDS
                useDefaultMargins = false
            }
            sectionApps.forEach { app ->
                grid.addView(pickerAppTile(app), GridLayout.LayoutParams().apply {
                    width = dp(92)
                    height = dp(92)
                    setMargins(0, 0, dp(8), dp(8))
                })
            }
            host.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun pickerAppTile(app: DesktopApp): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.workbench_add_app_description, app.label)
        background = Material3Tokens.ripple(Color.TRANSPARENT, dp(14))
        setPadding(dp(4), dp(4), dp(4), dp(4))
        addView(
            ImageView(context).apply {
                setImageDrawable(resolveIcon(app))
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            LinearLayout.LayoutParams(dp(50), dp(50)),
        )
        addView(
            TextView(context).apply {
                text = app.label
                textSize = 10.5f
                setTextColor(Material3Tokens.OnSurface)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)).apply { topMargin = dp(4) },
        )
        setOnClickListener { addApp(app.packageName) }
    }

    private fun dismissPicker() {
        val panel = picker ?: return
        picker = null
        panel.animate().cancel()
        panel.animate()
            .alpha(0f)
            .scaleX(0.99f)
            .scaleY(0.99f)
            .setDuration(125L)
            .setInterpolator(MotionTokens.EaseInOut)
            .withEndAction { contentHost.removeView(panel) }
            .start()
    }

    private fun selectApp(app: DesktopApp) {
        stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_SELECT, app.packageName)
        persistState()
        renderRail()
        showSelectedApp(app)
    }

    private fun showSelectedApp(app: DesktopApp) {
        dismissPicker()
        releaseActiveSession()
        activePackage = app.packageName
        contentHost.removeAllViews()

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(12), 0)
            background = Material3Tokens.surface(
                ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 220),
                0,
            )
            addView(
                ImageView(context).apply {
                    setImageDrawable(resolveIcon(app))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(8) },
            )
            addView(
                TextView(context).apply {
                    text = app.label
                    textSize = 13.5f
                    setTextColor(Material3Tokens.OnSurface)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
            )
        }
        contentHost.addView(header, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP))

                val loadingPrimary = TextView(context).apply {
            text = context.getString(R.string.workbench_loading_display)
            textSize = 13f
            setTextColor(Material3Tokens.OnSurface)
            gravity = Gravity.CENTER
        }
        val loadingSecondary = TextView(context).apply {
            text = context.getString(R.string.workbench_loading_core)
            textSize = 11f
            setTextColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 190))
            gravity = Gravity.CENTER
        }
        val loadingOverlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(
                ProgressBar(context).apply {
                    isIndeterminate = true
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                },
                LinearLayout.LayoutParams(dp(34), dp(34)).apply { bottomMargin = dp(16) },
            )
            addView(loadingPrimary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(loadingSecondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        val session = EmbeddedAppSurfaceView(
            context = context,
            targetPackage = app.packageName,
            windowRoute = DesktopWindowRoute.VirtualDisplayWorkspace,
            privilegeChannel = privilegeChannel(),
            onState = { state ->
                onSessionState(state)
                when {
                    state.launched -> {
                        loadingOverlay.animate().cancel()
                        loadingOverlay.animate()
                            .alpha(0f)
                            .setDuration(120L)
                            .withEndAction { contentHost.removeView(loadingOverlay) }
                            .start()
                    }
                    state.terminalFailure -> {
                        loadingPrimary.text = context.getString(R.string.workbench_loading_failed)
                        loadingSecondary.text = state.message
                    }
                    state.displayId != null -> {
                        loadingPrimary.text = context.getString(R.string.workbench_loading_starting, app.label)
                        loadingSecondary.text = context.getString(R.string.workbench_loading_core_ready)
                    }
                    state.coreConnected -> {
                        loadingPrimary.text = context.getString(R.string.workbench_loading_display)
                        loadingSecondary.text = context.getString(R.string.workbench_loading_core_ready)
                    }
                }
            },
        ).apply {
            alpha = 0f
            setStatusBadgeVisible(false)
        }
        activeSession = session
        contentHost.addView(
            session,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(44) },
        )
        contentHost.addView(
            loadingOverlay,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(44) },
        )
        session.animate()
            .alpha(1f)
            .setDuration(165L)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    private fun restoreSelection() {
        val selected = selectedPackage()
        if (selected.isBlank()) {
            showEmptyState(contentHost)
            return
        }
        val app = resolveApp(selected)
        if (app == null) {
            clearSelection()
            showEmptyState(contentHost)
            return
        }
        showSelectedApp(app)
    }

    private fun showEmptyState(host: FrameLayout) {
        host.removeAllViews()
        val empty = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_desktop_24)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 150),
                    )
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(12) },
            )
            addView(
                TextView(context).apply {
                    text = context.getString(R.string.workbench_empty)
                    textSize = 14f
                    setTextColor(ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 210))
                    gravity = Gravity.CENTER
                },
            )
        }
        host.addView(empty, LayoutParams(LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun addApp(packageName: String) {
        stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_ADD, packageName)
        persistState()
        renderRail()
    }

    private fun removeApp(packageName: String) {
        stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_REMOVE, packageName)
        persistState()
        if (activePackage == packageName) {
            releaseActiveSession()
            showEmptyState(contentHost)
        }
        renderRail()
    }

    private fun clearSelection() {
        stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_CLEAR_SELECTION, "")
        persistState()
        activePackage = ""
        renderRail()
        showEmptyState(contentHost)
    }

    private fun releaseActiveSession() {
        activeSession?.releaseSession()
        activeSession = null
        activePackage = ""
    }

    private fun synchronizeMissingPackages() {
        val stale = packages().filter { resolveApp(it) == null }
        if (stale.isEmpty()) return
        stale.forEach { packageName ->
            stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_REMOVE, packageName)
        }
        persistState()
    }

    private fun seedRailIfEmpty() {
        if (packages().isNotEmpty()) return
        availableApps()
            .asSequence()
            .filter { it.packageName.isNotBlank() && !it.packageName.startsWith(INTERNAL_PACKAGE_PREFIX) }
            .distinctBy { it.packageName }
            .take(2)
            .forEach { app ->
                stateJson = DesktopCoreNative.workbenchTransition(stateJson, ACTION_ADD, app.packageName)
            }
        persistState()
    }

    private fun packages(): List<String> = DesktopCoreNative.workbenchPackagesNative(stateJson)
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toList()

    private fun selectedPackage(): String = DesktopCoreNative.workbenchSelectedPackageNative(stateJson).trim()

    private fun persistState() {
        prefs.edit().putString(PREF_STATE, stateJson).apply()
    }

    private fun sectionFor(app: DesktopApp): String {
        val first = app.label.trim().firstOrNull() ?: return "#"
        return if (first in 'A'..'Z' || first in 'a'..'z') {
            first.uppercaseChar().toString().uppercase(Locale.ROOT)
        } else {
            "#"
        }
    }

    private fun iconButton(iconRes: Int, description: String, action: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            text = ""
            icon = ContextCompat.getDrawable(context, iconRes)
            iconTint = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurface)
            iconPadding = 0
            
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minHeight = 0
            cornerRadius = dp(18)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = description
            setOnClickListener { action() }
        }

    private fun mainLayoutParams(): LayoutParams = LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    ).apply {
        leftMargin = dp(10)
        topMargin = dp(10)
        rightMargin = dp(RAIL_WIDTH_DP + 20)
        bottomMargin = dp(10)
    }

    private fun railLayoutParams(): LayoutParams = LayoutParams(
        dp(RAIL_WIDTH_DP),
        ViewGroup.LayoutParams.MATCH_PARENT,
        Gravity.END,
    ).apply {
        topMargin = dp(10)
        rightMargin = dp(10)
        bottomMargin = dp(10)
    }

    private fun clipRounded(view: View, radiusDp: Int) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) {
                outline.setRoundRect(0, 0, target.width, target.height, dp(radiusDp).toFloat())
            }
        }
        view.clipToOutline = true
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS_NAME = "androiddesktop.workbench.v1"
        private const val PREF_STATE = "state"
        private const val EMPTY_STATE = "{\"apps\":[],\"selected\":null}"
        private const val INTERNAL_PACKAGE_PREFIX = "io.github.androiddesktop.internal."
        private const val RAIL_WIDTH_DP = 78
        private const val ACTION_ADD = 0
        private const val ACTION_REMOVE = 1
        private const val ACTION_SELECT = 2
        private const val ACTION_CLEAR_SELECTION = 3
    }
}

