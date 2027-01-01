package io.github.androiddesktop

import android.app.Activity
import android.content.ClipData

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import rikka.shizuku.Shizuku

/**
 * Privileged-core onboarding with Shizuku/Sui as the primary transport.
 *
 * An already-running, user-authorized Shizuku/Sui service starts the core through the official
 * UserService API as shell/root. Androiddesktop's own Wireless ADB TLS pairing remains an explicit
 * fallback when Shizuku is unavailable; pairing history is never treated as current transport state.
 */
class WirelessDebugGuidePanel(
    private val host: Context,
    private val hostPackage: String,
    private val targetPackageProvider: () -> String,
        private val sessionSummaryProvider: () -> String,
    private val onClose: () -> Unit,
    private val onSetupComplete: () -> Unit,
    private val onPairingServiceDiscovered: (AndroidAdbBridge.PairingEndpoint) -> Unit,
    private val onWirelessDebugSettingsOpened: () -> Unit,
    private val onMessage: (String) -> Unit,
    private val initialPrivilegeChannel: DesktopPrivilegeChannel = DesktopPrivilegeChannel.Auto,
    private val onPrivilegeChannelChanged: (DesktopPrivilegeChannel) -> Unit = {}
) : LinearLayout(host) {


    private val bridge = AndroidAdbBridge.get(host)
    private val shizukuBridge = ShizukuCoreBridge.get(host)
    private val onboardingPrefs = host.getSharedPreferences("androiddesktop.onboarding", Context.MODE_PRIVATE)
    private val statusViews = linkedMapOf<String, TextView>()
    private val summaryView = TextView(host)
    private val introTitleView = TextView(host)
    private val introBodyView = TextView(host)
    private val modeHintView = TextView(host)
    private val modeChipGroup = LinearLayout(host).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val stepBadges = linkedMapOf<View, TextView>()
    private val pairingServiceView = TextView(host)
    private val pairingCodeInput = TextInputEditText(host)
    private val pairingCodeLayout = TextInputLayout(host)
    private val pairingPortInput = TextInputEditText(host)
    private val pairingPortLayout = TextInputLayout(host)
    private val pairButton: MaterialButton
    private val discoverButton: MaterialButton
    private val bootstrapButton: MaterialButton
    private val compactPhone = resources.configuration.screenHeightDp < 600

    private lateinit var stepsHost: LinearLayout
    private lateinit var shizukuCard: View
    private lateinit var developerCard: View
    private lateinit var wirelessCard: View
    private lateinit var pairingCard: LinearLayout
    private lateinit var coreCard: LinearLayout
    private lateinit var rootCard: View
    private lateinit var coreDescriptionView: TextView
    private lateinit var shizukuGuideButton: MaterialButton
    private lateinit var openShizukuButton: MaterialButton

    @Volatile
    private var selectedChannel: DesktopPrivilegeChannel = initialPrivilegeChannel

    @Volatile
    private var discoveredEndpoint: AndroidAdbBridge.PairingEndpoint? = null
    private var requiredSetup = false
    private var setupComplete = false
    private var statusRefreshInFlight = false
    private var statusRefreshPending = false
    private var statusRetryScheduled = false
    @Volatile private var pairingDiscoveryInFlight = false
    @Volatile private var shizukuBootstrapInFlight = false
    private var shizukuBootstrapGeneration = 0
    @Volatile private var disposed = false

    /**
     * 反馈锚点取自宿主窗口而不是面板自身：completeSetupIfNeeded 会先 onSetupComplete()，
     * 那一步可能把面板整个摘掉，锚到面板就会把反馈带进已分离的视图里。
     */
    private fun feedbackAnchor(): View = (host as Activity).window.decorView

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != ShizukuCoreBridge.REQUEST_PERMISSION_CODE) return@OnRequestPermissionResultListener
        post {
            if (disposed) return@post
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                if (selectionUsesShizuku()) {
                    onMessage("Shizuku 已授权 Androiddesktop，正在启动特权 CORE。")
                    bootstrapShizukuCore()
                } else {
                    onMessage("Shizuku 已授权，但当前模式为 ${modeTitle()}；不会自动启动 Shizuku CORE。")
                    refreshStatus()
                }
            } else {
                onMessage("Shizuku 权限未授予；可在 Shizuku 应用中重新授权 Androiddesktop。")
                refreshStatus()
            }
        }
    }

    private val shizukuCoreListener = ShizukuCoreBridge.AvailabilityListener { reason ->
        if (reason != "core-ready" && reason != "core-start-failed") return@AvailabilityListener
        post {
            if (disposed) return@post
            if (reason == "core-start-failed") {
                if (!selectionUsesShizuku()) return@post
                if (!shizukuBridge.coreStartFailed()) return@post
                setStatus("shizuku", "CORE 启动失败", false)
                setStatus("core", "CORE 启动失败", false)
                onMessage("Shizuku CORE 启动失败 · ${shizukuBridge.diagnosticSummary()}")
            } else refreshStatus()
        }
    }

    init {
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
        shizukuBridge.addAvailabilityListener(shizukuCoreListener)
        orientation = VERTICAL
        visibility = View.VISIBLE
        alpha = 1f

        background = Material3Tokens.surface(Material3Tokens.Surface, dp(18))
        setPadding(
            dp(if (compactPhone) 18 else 30),
            dp(if (compactPhone) 14 else 24),
            dp(if (compactPhone) 18 else 30),
            dp(if (compactPhone) 14 else 24)
        )



        val utilityRow = LinearLayout(host).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        shizukuGuideButton = actionButton("Shizuku 官方指南") { openOfficialShizukuGuide() }
        openShizukuButton = actionButton("打开 Shizuku") { openShizukuApp() }
        utilityRow.addView(shizukuGuideButton)
        utilityRow.addView(openShizukuButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
        utilityRow.addView(actionButton("重新检测") { refreshStatus() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
        addView(utilityRow)
        val intro = LinearLayout(host).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(22), Material3Tokens.Outline, 1)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        intro.addView(label("特权通道模式", if (compactPhone) 12f else 14f, bold = true))
        introTitleView.apply {
            textSize = if (compactPhone) 11.5f else 13f
            setTextColor(Material3Tokens.OnSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, 0)
        }
        intro.addView(introTitleView)
        introBodyView.apply {
            textSize = if (compactPhone) 9.5f else 11.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(4), 0, 0)
        }
        intro.addView(introBodyView)
        val modeScroll = HorizontalScrollView(host).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            setPadding(0, dp(8), 0, 0)
        }
        modeChipGroup.setPadding(0, dp(2), 0, dp(2))
        buildModeChips()
        modeScroll.addView(modeChipGroup, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        intro.addView(modeScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        modeHintView.apply {
            textSize = if (compactPhone) 9.5f else 10.5f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(7), 0, 0)
        }
        intro.addView(modeHintView)
        addView(intro, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        summaryView.apply {
            textSize = if (compactPhone) 10.5f else 12f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(0, dp(8), 0, dp(8))
        }
        addView(summaryView)

        val contentScroll = ScrollView(host).apply { isFillViewport = false }
        val steps = LinearLayout(host).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        stepsHost = steps
        contentScroll.addView(steps)
        addView(contentScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        shizukuCard = stepCard(
            key = "shizuku",
            number = "1",
            title = "使用 Shizuku / Sui（推荐）",
            description = "Shizuku 正在运行时，Androiddesktop 通过官方 UserService API 直接取得 shell/root UID 并启动 trusted-display CORE；关闭再开启系统无线调试不会要求 Androiddesktop 重新建立自己的 ADB transport。",
            action = "授权并启动 CORE",
        ) { requestOrBootstrapShizuku() }
        steps.addView(shizukuCard)

        developerCard = stepCard(
            key = "developer",
            number = "2",
            title = "开启开发者选项",
            description = "如果开发者选项尚未开启，先在系统“关于手机”连续点击版本号，然后进入开发者选项。",
            action = "打开开发者选项"
        ) { openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        steps.addView(developerCard)

        wirelessCard = stepCard(
            key = "wireless",
            number = "3",
            title = "开启系统无线调试",
            description = "打开系统“无线调试”；无线调试关闭再开启会重建 adbd transport/端口，因此历史配对不会被当成当前连接。Shizuku 首次启动也可能需要在这里开启无线调试。",
            action = "打开无线调试"
        ) { openSettings("android.settings.WIRELESS_DEBUGGING_SETTINGS") }
        steps.addView(wirelessCard)

        pairingCard = LinearLayout(host).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(20), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 40), 1)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        val pairingHeader = LinearLayout(host).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val pairingBadge = numberBadge("4")
        pairingHeader.addView(pairingBadge)
        pairingHeader.addView(label("备用：在 Androiddesktop 内配对", if (compactPhone) 12f else 14f, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
        val pairingStatus = statusLabel("等待配对码")
        statusViews["pair"] = pairingStatus
        pairingHeader.addView(pairingStatus)
        pairingCard.addView(pairingHeader)
        pairingCard.addView(label(
            "在无线调试页面点“使用配对码配对设备”，保持弹窗停留。Androiddesktop 会通过 mDNS 自动找到配对端口；若 ROM 屏蔽发现，也可以手动填配对端口。",
            if (compactPhone) 9.5f else 11f,
            bold = false
        ).apply { setPadding(0, dp(6), 0, dp(7)) })

        pairingServiceView.apply {
            textSize = if (compactPhone) 10f else 11.5f
            setTextColor(Material3Tokens.Primary)
            text = "配对服务：尚未搜索"
            setPadding(0, 0, 0, dp(5))
        }
        pairingCard.addView(pairingServiceView)

        val inputRow = LinearLayout(host).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pairingCodeLayout.apply {
            hint = "6 位配对码"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat())
            addView(pairingCodeInput.apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
                contentDescription = "androiddesktop-pairing-code"
            })
        }
        inputRow.addView(pairingCodeLayout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.58f))
        pairingPortLayout.apply {
            hint = "端口（可选）"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat())
            addView(pairingPortInput.apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
                contentDescription = "androiddesktop-pairing-port"
            })
        }
        inputRow.addView(pairingPortLayout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.42f).apply { leftMargin = dp(8) })
        pairingCard.addView(inputRow)

        val pairActions = LinearLayout(host).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        discoverButton = actionButton("搜索配对服务") { discoverPairingService() }
        pairButton = actionButton("开始配对") { pairAndBootstrap() }
        pairActions.addView(discoverButton)
        pairActions.addView(pairButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
        pairingCard.addView(pairActions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(7) })
        steps.addView(pairingCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        stepBadges[pairingCard] = pairingBadge

        rootCard = stepCard(
            key = "root",
            number = "R",
            title = "Root 授权",
            description = "只有点击按钮才会通过 su 请求 Root 授权，设备 Root 管理器会弹出确认；已授权后核心可自动恢复，不会在后台发起首次 su 授权。",
            action = "授权 Root 并启动 CORE",
        ) { requestRootAuthorization() }
        steps.addView(rootCard)

        coreCard = LinearLayout(host).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(20), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 40), 1)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        val coreHeader = LinearLayout(host).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val coreBadge = numberBadge("5")
        coreHeader.addView(coreBadge)
        coreHeader.addView(label("恢复特权 CORE", if (compactPhone) 12f else 14f, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
        val coreStatus = statusLabel("等待 ADB")
        statusViews["core"] = coreStatus
        coreHeader.addView(coreStatus)
        coreCard.addView(coreHeader)
        coreDescriptionView = label(
            "按当前所选模式启动 CORE；core token 仅保存在本机，不显示、不复制。",
            if (compactPhone) 9.5f else 11f,
            bold = false
        ).apply { setPadding(0, dp(6), 0, dp(7)) }
        coreCard.addView(coreDescriptionView)
        bootstrapButton = actionButton("连接并启动核心") { bootstrapCore() }
        coreCard.addView(bootstrapButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        steps.addView(coreCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        stepBadges[coreCard] = coreBadge

        steps.addView(stepCard(
            key = "session",
            number = "6",
            title = "进入桌面并打开真实应用",
            description = "核心就绪后，启动台读取系统真实可启动应用；点击应用创建 VirtualDisplay 会话，并把该应用启动到对应显示。",
            action = "复制诊断命令"
        ) { copyVerificationScript() })

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            pairingCodeInput.isEnabled = false
            pairingPortInput.isEnabled = false
            pairButton.isEnabled = false
            discoverButton.isEnabled = false
        }

        syncModeChips()
        applyModeUi()
    }


    fun setRequiredSetup(required: Boolean) {
        requiredSetup = required && !setupComplete
    }

    fun dispose() {
        disposed = true
        statusRefreshPending = false
        statusRetryScheduled = false
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        shizukuBridge.removeAvailabilityListener(shizukuCoreListener)
    }

    private fun selectionUsesShizuku(): Boolean =
        selectedChannel == DesktopPrivilegeChannel.Auto || selectedChannel == DesktopPrivilegeChannel.ShizukuSui

    private fun selectionUsesWireless(): Boolean =
        selectedChannel == DesktopPrivilegeChannel.Auto || selectedChannel == DesktopPrivilegeChannel.WirelessAdb

    private fun buildModeChips() {
        modeChipGroup.removeAllViews()
        val options = listOf(
            Triple("自动", DesktopPrivilegeChannel.Auto, true),
            Triple("Shizuku / Sui", DesktopPrivilegeChannel.ShizukuSui, true),
            Triple("无线调试", DesktopPrivilegeChannel.WirelessAdb, true),
            Triple("Root", DesktopPrivilegeChannel.Root, true),
            Triple("Stellar（未接入）", DesktopPrivilegeChannel.Stellar, false),
        )
        options.forEach { (label, channel, enabled) ->
            val chip = TextView(host).apply {
                text = label
                tag = channel
                gravity = Gravity.CENTER
                textSize = if (compactPhone) 10f else 11.5f
                setPadding(dp(16), 0, dp(16), 0)
                minimumHeight = dp(if (compactPhone) 36 else 40)
                background = ConcaveTagDrawable(
                    if (enabled) Material3Tokens.SurfaceContainerHigh else ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 150),
                    dp(DesktopShape.ATTACHED_RADIUS_DP).toFloat(),
                )
                isClickable = enabled
                isFocusable = enabled
                if (enabled) {
                    AppMotion.installPressFeedback(this)
                    setOnClickListener { selectChannel(channel) }
                }
            }
            modeChipGroup.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(if (compactPhone) 36 else 40),
            ).apply { rightMargin = dp(6) })
        }
        syncModeChips()
    }

    private fun syncModeChips() {
        for (index in 0 until modeChipGroup.childCount) {
            val chip = modeChipGroup.getChildAt(index) as? TextView ?: continue
            val checked = chip.tag == selectedChannel
            val enabled = chip.isClickable
            chip.background = ConcaveTagDrawable(
                when {
                    !enabled -> ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHigh, 150)
                    checked -> Material3Tokens.SecondaryContainer
                    else -> Material3Tokens.SurfaceContainerHigh
                },
                dp(DesktopShape.ATTACHED_RADIUS_DP).toFloat(),
            )
            chip.setTextColor(
                when {
                    !enabled -> ColorUtils.setAlphaComponent(Material3Tokens.OnSurfaceVariant, 120)
                    checked -> Material3Tokens.OnSecondaryContainer
                    else -> Material3Tokens.OnSurface
                },
            )
            chip.typeface = if (checked) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
    }

    /** 立即切换并持久化（回调由宿主写入 DesktopCustomization），随后刷新对应模式的状态与动作。 */
    private fun selectChannel(channel: DesktopPrivilegeChannel) {
        if (disposed || channel == DesktopPrivilegeChannel.Stellar) return
        val changed = channel != selectedChannel
        selectedChannel = channel
        syncModeChips()
        applyModeUi()
        if (changed) onPrivilegeChannelChanged(channel)
        refreshStatus()
    }

    private fun applyModeUi() {
        val auto = selectedChannel == DesktopPrivilegeChannel.Auto
        val shizuku = selectedChannel == DesktopPrivilegeChannel.ShizukuSui
        val wireless = selectedChannel == DesktopPrivilegeChannel.WirelessAdb
        val root = selectedChannel == DesktopPrivilegeChannel.Root
        shizukuCard.visibility = if (auto || shizuku) View.VISIBLE else View.GONE
        developerCard.visibility = if (auto || shizuku || wireless) View.VISIBLE else View.GONE
        wirelessCard.visibility = if (auto || shizuku || wireless) View.VISIBLE else View.GONE
        pairingCard.visibility = if (auto || wireless) View.VISIBLE else View.GONE
        coreCard.visibility = if (auto || shizuku || wireless) View.VISIBLE else View.GONE
        rootCard.visibility = if (root) View.VISIBLE else View.GONE
        shizukuGuideButton.visibility = if (auto || shizuku) View.VISIBLE else View.GONE
        openShizukuButton.visibility = if (auto || shizuku) View.VISIBLE else View.GONE
        coreDescriptionView.text = when (selectedChannel) {
            DesktopPrivilegeChannel.WirelessAdb ->
                "使用本机无线调试/ADB shell 直接启动 CORE，不经过 Shizuku；core token 仅保存在本机，不显示、不复制。"
            DesktopPrivilegeChannel.ShizukuSui ->
                "通过 Shizuku / Sui UserService 启动 CORE，无需连接电脑；core token 仅保存在本机，不显示、不复制。"
            DesktopPrivilegeChannel.Root ->
                "Root 模式由上方 Root 授权按钮启动 CORE；core token 仅保存在本机。"
            else ->
                "按当前所选模式启动 CORE；core token 仅保存在本机，不显示、不复制。"
        }
        bootstrapButton.text = when (selectedChannel) {
            DesktopPrivilegeChannel.WirelessAdb -> "连接并启动核心（无线 ADB）"
            DesktopPrivilegeChannel.ShizukuSui -> "授权并启动 CORE"
            else -> "连接并启动核心"
        }
        introTitleView.text = modeTitle()
        introBodyView.text = modeBody()
        modeHintView.text = modeHint()
        renumberVisibleSteps()
    }

    private fun renumberVisibleSteps() {
        if (!::stepsHost.isInitialized) return
        var next = 1
        for (index in 0 until stepsHost.childCount) {
            val child = stepsHost.getChildAt(index)
            val badge = stepBadges[child] ?: continue
            if (child.visibility == View.VISIBLE) badge.text = (next++).toString()
        }
    }

    private fun modeTitle(): String = when (selectedChannel) {
        DesktopPrivilegeChannel.Auto -> "自动模式"
        DesktopPrivilegeChannel.ShizukuSui -> "Shizuku / Sui 模式"
        DesktopPrivilegeChannel.WirelessAdb -> "无线调试模式"
        DesktopPrivilegeChannel.Root -> "Root 模式"
        DesktopPrivilegeChannel.Stellar -> "Stellar 未接入"
    }

    private fun modeBody(): String = when (selectedChannel) {
        DesktopPrivilegeChannel.Auto ->
            "优先使用已明确授权的通道，再按既有恢复顺序回退；切换后立即生效并写入设置，不会在后台发起首次 Root 授权。"
        DesktopPrivilegeChannel.ShizukuSui ->
            "启动 Shizuku（或启用 Sui 模块）并在应用内授权，即可通过官方 UserService 启动 CORE，无需连接电脑。"
        DesktopPrivilegeChannel.WirelessAdb ->
            "只使用本机无线调试与 ADB 直连：开启系统无线调试、配对一次后由 ADB shell 启动 CORE；即使 Shizuku 正在运行也不会优先走 Shizuku。"
        DesktopPrivilegeChannel.Root ->
            "点击下方“授权 Root 并启动 CORE”后才会通过 su 请求授权，由设备 Root 管理器弹出确认；后台不会自动弹出首次 su。"
        DesktopPrivilegeChannel.Stellar ->
            "设备自带的 Stellar 特权服务当前未接入，请选择其他模式。"
    }

    private fun modeHint(): String = when (selectedChannel) {
        DesktopPrivilegeChannel.Auto -> "自动：已授权 Root / Shizuku 优先，失败再回退无线调试。"
        DesktopPrivilegeChannel.ShizukuSui -> "Shizuku / Sui：授权后直接启动 CORE，不建立本应用 ADB transport。"
        DesktopPrivilegeChannel.WirelessAdb -> "无线调试：下方配对、连接与工具全部可用，核心只走 ADB 直连。"
        DesktopPrivilegeChannel.Root -> "Root：仅在点击授权按钮时请求 su，已授权后自动恢复 CORE。"
        DesktopPrivilegeChannel.Stellar -> "Stellar：尚未接入，当前不可选择。"
    }

    fun refreshStatus() {
        if (disposed) return

        val development = readGlobalInt(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) == 1
        val wireless = readGlobalInt("adb_wifi_enabled") == 1
        val pairedBefore = onboardingPrefs.getBoolean("wireless_pairing_complete_v1", false)
        val shizukuState = shizukuBridge.status()
        val rootAuthorized = RootCoreBridge.isAuthorized(host)
        setStatus("developer", if (development) "已开启" else "待开启", development)
        setStatus("wireless", if (wireless) "已开启" else "未开启", wireless)
        setStatus("session", sessionSummaryProvider(), null)
        setStatus("root", if (rootAuthorized) "已授权" else "未授权", if (rootAuthorized) true else null)
        setStatus(
            "shizuku",
            when {
                !shizukuState.binderAlive -> "未运行"
                shizukuState.permissionDeniedPermanently -> "权限已拒绝"
                !shizukuState.permissionGranted -> "等待授权"
                shizukuState.uid == 0 -> "ROOT 已授权"
                shizukuState.uid == android.os.Process.SHELL_UID -> "UID 2000 已授权"
                else -> "UID ${shizukuState.uid ?: "?"} 无效"
            },
            when {
                shizukuState.privileged -> true
                shizukuState.permissionDeniedPermanently -> false
                shizukuState.permissionGranted && !shizukuState.privileged -> false
                else -> null
            },
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            setStatus("pair", "内置配对需要 Android 11+", null)
        } else if (
            wireless && selectionUsesWireless() && !pairedBefore && discoveredEndpoint == null &&
            (selectedChannel == DesktopPrivilegeChannel.WirelessAdb || !shizukuState.binderAlive)
        ) {
            discoverPairingService()
        }

        if (statusRefreshInFlight) {
            statusRefreshPending = true
            return
        }
        statusRefreshInFlight = true
        CoreIoDispatcher.execute {
            val token = runCatching { CoreAuthTokenStore(host).ensureToken() }.getOrNull()
            val initialPing = runCatching { PrivilegedCoreClient(host).ping(500) }.getOrNull()
            val shizukuBootstrap = if (
                selectionUsesShizuku() &&
                initialPing?.success != true &&
                shizukuState.privileged &&
                token != null &&
                !shizukuBridge.coreStartPending() &&
                !shizukuBridge.coreStartFailed()
            ) {
                runCatching { shizukuBridge.bootstrapCore(token, 4_000L) }.getOrNull()
            } else {
                null
            }
            val corePing = if (initialPing?.success == true) initialPing else runCatching { PrivilegedCoreClient(host).ping(700) }.getOrNull()
            val shellProbe = if (
                corePing?.success != true &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                selectionUsesWireless() &&
                (selectedChannel == DesktopPrivilegeChannel.WirelessAdb ||
                    !(shizukuState.binderAlive && !shizukuState.permissionGranted))
            ) {
                runCatching { bridge.probeShell(1_500L) }.getOrNull()
            } else {
                null
            }
            post {
                try {
                    if (corePing?.success == true) {
                        setStatus("core", "CORE_READY · 已认证", true)
                        when {
                            selectedChannel == DesktopPrivilegeChannel.WirelessAdb ->
                                setStatus("pair", "无线 ADB · CORE 已认证", true)
                            selectedChannel == DesktopPrivilegeChannel.Root ->
                                setStatus("root", "Root · CORE 已认证", true)
                            shizukuState.privileged || shizukuBootstrap?.coreStarted == true ->
                                setStatus("pair", "Shizuku 模式 · 无需本应用 ADB", true)
                            pairedBefore -> setStatus("pair", "曾完成无线配对", null)
                        }
                        completeSetupIfNeeded()
                    } else if (shellProbe?.shellReady == true) {
                        setStatus("pair", "当前 ADB shell uid=2000", true)
                        setStatus("core", "ADB 可用 · CORE 未就绪", false)
                    } else if (shellProbe?.transportConnected == true) {
                        setStatus("pair", "当前 ADB transport 已连接", true)
                        setStatus("core", "shell 验证失败 · ${shellProbe.message.take(80)}", false)
                    } else {
                        setStatus("pair", if (pairedBefore) "曾配对 · 当前未连接" else "等待首次配对", null)
                        setStatus(
                            "core",
                            when {
                                selectedChannel == DesktopPrivilegeChannel.Root && !rootAuthorized -> "等待 Root 授权"
                                selectedChannel == DesktopPrivilegeChannel.WirelessAdb -> "等待无线 ADB"
                                selectionUsesShizuku() && shizukuBridge.coreStartPending() -> "CORE 启动仍在继续"
                                selectionUsesShizuku() && shizukuState.permissionGranted -> "等待 Shizuku CORE"
                                else -> "等待特权通道"
                            },
                            null,
                        )
                    }

                    summaryView.text = buildString {
                        when (selectedChannel) {
                            DesktopPrivilegeChannel.WirelessAdb -> append(
                                when {
                                    corePing?.success == true ->
                                        "当前模式：无线调试。CORE 已就绪；本面板只使用本机无线 ADB，不会优先尝试 Shizuku。"
                                    shellProbe?.shellReady == true ->
                                        "当前模式：无线调试。ADB shell uid=2000 可用，CORE 尚未就绪。"
                                    pairedBefore ->
                                        "当前模式：无线调试。历史上配对过，但当前 transport 未连接；请在系统无线调试里确认当前连接后重新检测/配对。"
                                    else ->
                                        "当前模式：无线调试。开启系统无线调试并完成一次配对，然后由 ADB shell 直接启动 CORE；即使 Shizuku 正在运行也不会切换过去。"
                                }
                            )

                            DesktopPrivilegeChannel.Root -> append(
                                when {
                                    corePing?.success == true -> "当前模式：Root。CORE 已就绪。"
                                    rootAuthorized ->
                                        "当前模式：Root。Root 已授权，可点击“授权 Root 并启动 CORE”重新拉起 CORE；不会在后台自动弹出 su。"
                                    else ->
                                        "当前模式：Root。需要点击下方按钮并在 Root 管理器中手动确认；首次 su 授权不会在后台自动发起。"
                                }
                            )

                            DesktopPrivilegeChannel.ShizukuSui -> append(
                                when {
                                    corePing?.success == true ->
                                        "当前模式：Shizuku / Sui。CORE 已就绪，无需 Androiddesktop 自己维持 ADB transport。"
                                    shizukuState.binderAlive && !shizukuState.permissionGranted ->
                                        "当前模式：Shizuku / Sui。服务正在运行，授权 Androiddesktop 后即可启动 CORE。"
                                    shizukuState.privileged ->
                                        "当前模式：Shizuku / Sui。已授权，CORE ${if (shizukuBridge.coreStartPending()) "正在启动" else "尚未启动"}：${shizukuState.message}"
                                    else ->
                                        "当前模式：Shizuku / Sui。请先启动 Shizuku（或启用 Sui 模块）并授权 Androiddesktop。"
                                }
                            )

                            else -> when {
                                corePing?.success == true && (shizukuState.privileged || shizukuBootstrap?.coreStarted == true) ->
                                    append("Shizuku/Sui 已作为当前特权通道。Androiddesktop 不再依赖自己的 Wireless ADB transport；只要 Shizuku 服务仍在运行即可继续恢复 CORE。")
                                corePing?.success == true ->
                                    append("特权 CORE 已运行。无线 ADB 的历史配对与当前 transport 分开显示，不再把历史状态当成当前授权。")
                                shizukuState.binderAlive && !shizukuState.permissionGranted ->
                                    append("Shizuku 正在运行。授权 Androiddesktop 后可直接使用 Shizuku UserService，不需要等待 Androiddesktop 自己扫描/连接 adbd。")
                                shizukuState.privileged && shizukuBridge.coreStartPending() ->
                                    append("Shizuku CORE 启动仍在继续。UserService 会在就绪或失败时唤醒等待，认证通过后再广播 core-ready。")
                                shizukuState.privileged ->
                                    append("Shizuku 已授权，但 CORE 尚未启动：${shizukuBootstrap?.message ?: shizukuState.message}")
                                pairedBefore ->
                                    append("此前完成过无线配对，但当前 adbd transport 未连接。无线调试关闭再开启会重建 transport/端口；请重新检测当前连接，或切换到明确模式。")
                                else ->
                                    append("自动模式：优先使用已明确授权的通道，再回退到其他可用通道；不会在后台发起首次 Root 授权。")
                            }
                        }
                        if (Build.MANUFACTURER.contains("OnePlus", ignoreCase = true) || Build.MANUFACTURER.contains("OPPO", ignoreCase = true)) {
                            append("\nOnePlus / ColorOS：Shizuku 官方 FAQ 建议在开发者选项关闭“权限监控”；Android 11+ 还建议开启“停用 adb 授权超时功能”。")
                        }
                    }
                } finally {
                    statusRefreshInFlight = false
                    if (statusRefreshPending) {
                        statusRefreshPending = false
                        post { refreshStatus() }
                    } else if (!disposed && requiredSetup && !setupComplete && corePing?.success != true && !statusRetryScheduled) {
                        statusRetryScheduled = true
                        postDelayed({
                            statusRetryScheduled = false
                            if (!disposed && requiredSetup && !setupComplete) refreshStatus()
                        }, 1_000L)
                    }
                }
            }
        }
    }
    fun discoverPairingService(timeoutMs: Long = 15_000L) {
        if (disposed || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || pairingDiscoveryInFlight) return
        pairingDiscoveryInFlight = true
        discoverButton.isEnabled = false
        pairingServiceView.text = "配对服务：正在搜索… 请保持系统配对弹窗打开"
        setStatus("pair", "搜索中", null)
        CoreIoDispatcher.execute {
            val endpoint = bridge.discoverPairingEndpoint(timeoutMs.coerceIn(2_000L, 60_000L))
            post {
                pairingDiscoveryInFlight = false
                if (disposed) return@post
                discoverButton.isEnabled = true
                discoveredEndpoint = endpoint
                if (endpoint != null) {
                    pairingServiceView.text = "配对服务：${endpoint.host}:${endpoint.port}"
                    pairingPortInput.setText(endpoint.port.toString())
                    setStatus("pair", "已发现", true)
                    onPairingServiceDiscovered(endpoint)
                } else {
                    pairingServiceView.text = "配对服务：未发现。请重新打开“使用配对码配对设备”，或手动填写配对端口。"
                    setStatus("pair", "未发现", false)
                }
            }
        }
    }


    private fun requestOrBootstrapShizuku() {
        if (!selectionUsesShizuku()) {
            onMessage("当前模式为 ${modeTitle()}，不会启动 Shizuku CORE。")
            return
        }
        val state = shizukuBridge.status()
        when {
            !state.binderAlive -> {
                onMessage("Shizuku/Sui 当前未运行。已尝试打开 Shizuku；启动后返回 Androiddesktop 再授权。")
                openShizukuApp()
            }
            state.permissionGranted -> bootstrapShizukuCore()
            state.permissionDeniedPermanently -> {
                onMessage("Shizuku 权限已拒绝。请在 Shizuku 的“已授权应用”中重新允许 Androiddesktop。")
                openShizukuApp()
            }
            shizukuBridge.requestPermission() -> {
                setStatus("shizuku", "等待授权确认", null)
                onMessage("请在 Shizuku 授权对话框中允许 Androiddesktop。")
            }
            else -> {
                setStatus("shizuku", "授权请求失败", false)
                onMessage("无法发起 Shizuku 授权请求，请确认 Shizuku 正在运行。")
            }
        }
    }

    private fun bootstrapShizukuCore() {
        if (!selectionUsesShizuku()) return
        if (shizukuBootstrapInFlight) {
            onMessage("Shizuku CORE 启动仍在进行 · ${shizukuBridge.diagnosticSummary()}")
            return
        }
        shizukuBootstrapInFlight = true
        val generation = ++shizukuBootstrapGeneration
        setStatus("shizuku", "正在启动 CORE", null)
        setStatus("core", "Shizuku 启动中", null)

        postDelayed({
            if (disposed || generation != shizukuBootstrapGeneration || !shizukuBootstrapInFlight) return@postDelayed
            if (!shizukuBridge.coreStartPending()) return@postDelayed
            setStatus("shizuku", "CORE 启动仍在继续", null)
            setStatus("core", "CORE 启动仍在继续", null)
            onMessage("Shizuku CORE 启动超过 7 秒，UserService 生命周期仍在推进；就绪后会自动认证 · ${shizukuBridge.diagnosticSummary()}")
        }, 7_000L)

        CoreIoDispatcher.execute {
            val token = runCatching { CoreAuthTokenStore(host).ensureToken() }.getOrNull()
            val result = token?.let { shizukuBridge.bootstrapCore(it, 4_000L) }
            post {
                if (disposed || generation != shizukuBootstrapGeneration) return@post
                shizukuBootstrapInFlight = false
                shizukuBootstrapGeneration++
                if (result?.coreStarted == true) {
                    setStatus("shizuku", if (result.uid == 0) "ROOT CORE_READY" else "UID 2000 CORE_READY", true)
                    setStatus("pair", "Shizuku 模式 · 无需本应用 ADB", true)
                    setStatus("core", "CORE_READY · 已认证", true)
                    onMessage(result.message)
                    completeSetupIfNeeded()
                } else if (shizukuBridge.coreStartPending()) {
                    setStatus("shizuku", "CORE 启动仍在继续", null)
                    setStatus("core", "CORE 启动仍在继续", null)
                    onMessage((result?.message ?: "无法创建本机 core token") + " · " + shizukuBridge.diagnosticSummary())
                    postDelayed({
                        if (!disposed && !setupComplete) refreshStatus()
                    }, 1_500L)
                } else {
                    setStatus("shizuku", "CORE 启动失败", false)
                    setStatus("core", "启动失败", false)
                    onMessage((result?.message ?: "无法创建本机 core token") + " · " + shizukuBridge.diagnosticSummary())
                }
            }
        }
    }


    private fun openShizukuApp() {
        val launchIntent = host.packageManager.getLaunchIntentForPackage(ShizukuCoreBridge.SHIZUKU_PACKAGE)
        if (launchIntent != null) {
            if (!startExternalActivity(launchIntent)) openWeb(ShizukuCoreBridge.OFFICIAL_DOWNLOAD_URL)
        } else {
            openWeb(ShizukuCoreBridge.OFFICIAL_DOWNLOAD_URL)
        }
    }

    private fun openOfficialShizukuGuide() {
        openWeb(ShizukuCoreBridge.OFFICIAL_SETUP_URL)
        onMessage("已打开 Shizuku 官方无线调试指南。OnePlus/ColorOS 请特别检查“权限监控”。")
    }

    private fun openWeb(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        if (!startExternalActivity(intent)) onMessage("无法打开链接：$url")
    }
    private fun verifiedAdbShellReady(
        bridge: AndroidAdbBridge,
        bootstrap: AndroidAdbBridge.BootstrapResult?,
        pairingConnected: Boolean = false,
    ): Boolean {
        if (bootstrap?.coreStarted == true) return true
        if (!pairingConnected && bootstrap?.connected != true) return false
        return runCatching { bridge.probeShell(2_500L) }.getOrNull()?.shellReady == true
    }

    private fun pairAndBootstrap() {
        val code = pairingCodeInput.text.toString().trim()
        val portText = pairingPortInput.text.toString().trim()
        val port = portText.takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (!DesktopCoreNative.adbValidPairingCode(code)) {
            pairingCodeLayout.error = "请输入 6 位配对码"
            return
        }
        if (portText.isNotEmpty() && (port == null || port !in 1..65535)) {
            pairingPortLayout.error = "端口无效"
            return
        }
        pairingCodeLayout.error = null
        pairingPortLayout.error = null
        pairButton.isEnabled = false
        discoverButton.isEnabled = false
        bootstrapButton.isEnabled = false
        setStatus("pair", "正在配对", null)
        onMessage("Androiddesktop 正在使用本机无线调试 TLS 配对服务完成配对。")
        CoreIoDispatcher.execute {
            val result = bridge.pair(code, port)
            if (!result.paired) {
                post {
                    pairButton.isEnabled = true
                    discoverButton.isEnabled = true
                    bootstrapButton.isEnabled = true
                    setStatus("pair", "配对失败", false)
                    pairingServiceView.text = "配对服务：${result.message}"
                    onMessage(result.message)
                }
                return@execute
            }
            val endpoint = result.endpoint
            discoveredEndpoint = endpoint
            val token = runCatching { CoreAuthTokenStore(host).ensureToken() }.getOrNull()
            val bootstrap = if (token != null) bridge.bootstrapCore(hostPackage, token) else null
            val shellVerified = verifiedAdbShellReady(bridge, bootstrap, result.connected)
            post {
                pairingCodeInput.text?.clear()
                pairButton.isEnabled = true
                discoverButton.isEnabled = true
                bootstrapButton.isEnabled = true
                setStatus("pair", if (shellVerified) "配对并连接成功" else "配对成功", true)
                pairingServiceView.text = buildString {
                    append("配对服务：")
                    append(endpoint?.let { "${it.host}:${it.port}" } ?: "已配对")
                    append(" · ")
                    append(result.message)
                }
                                if (bootstrap?.coreStarted == true) {
                    setStatus("core", "CORE_READY · 已认证", true)
                    onMessage(bootstrap.message)
                    completeSetupIfNeeded()
                } else if (shellVerified) {
                    setStatus("core", "CORE_FAILED · ADB shell 容灾可用", false)
                    onMessage("无线 ADB shell 已就绪，但持久 core 启动失败。${bootstrap?.message.orEmpty()}")
                } else {
                    setStatus("core", "等待连接", false)
                    onMessage(bootstrap?.message ?: result.message)
                }

            }
        }
    }

    private fun bootstrapCore() {
        when (selectedChannel) {
            DesktopPrivilegeChannel.WirelessAdb -> bootstrapWirelessCore()
            DesktopPrivilegeChannel.ShizukuSui -> {
                bootstrapButton.isEnabled = true
                requestOrBootstrapShizuku()
            }
            DesktopPrivilegeChannel.Root -> {
                bootstrapButton.isEnabled = true
                requestRootAuthorization()
            }
            DesktopPrivilegeChannel.Stellar -> onMessage("Stellar 特权服务尚未接入，请选择其他模式。")
            else -> bootstrapAutoCore()
        }
    }

    /** 自动模式：完全交给既有 PrivilegedCoreRecovery，按持久化的通道策略回退。 */
    private fun bootstrapAutoCore() {
        bootstrapButton.isEnabled = false
        setStatus("core", "恢复特权通道中", null)
        CoreIoDispatcher.execute {
            val result = PrivilegedCoreRecovery.recover(host, DesktopPrivilegeChannel.Auto, "guide-auto")
            post {
                if (disposed) return@post
                bootstrapButton.isEnabled = true
                when {
                    result.coreStarted -> {
                        setStatus("core", "CORE_READY · 已认证", true)
                        setStatus("pair", "自动 · ${result.channel}", true)
                        onMessage(result.message)
                        completeSetupIfNeeded()
                    }
                    result.directShellReady -> {
                        setStatus("pair", "当前 ADB shell uid=2000", true)
                        setStatus("core", "ADB 可用 · CORE 未就绪", false)
                        onMessage(result.message)
                    }
                    result.channel == "SHIZUKU" && shizukuBridge.coreStartPending() -> {
                        setStatus("core", "CORE 启动仍在继续", null)
                        onMessage(result.message)
                        postDelayed({
                            if (!disposed && !setupComplete) refreshStatus()
                        }, 1_500L)
                    }
                    else -> {
                        setStatus("core", "启动失败", false)
                        onMessage(result.message)
                    }
                }
            }
        }
    }

    /** 明确无线调试：只走 AndroidAdbBridge，绝不先尝试 Shizuku。 */
    private fun bootstrapWirelessCore() {
        bootstrapButton.isEnabled = false
        setStatus("pair", "连接无线 ADB 中", null)
        setStatus("core", "无线 ADB 启动中", null)
        CoreIoDispatcher.execute {
            val token = runCatching { CoreAuthTokenStore(host).ensureToken() }.getOrNull()
            val adb = token?.let { bridge.bootstrapCore(hostPackage, it) }
            val shellVerified = verifiedAdbShellReady(bridge, adb)
            post {
                if (disposed) return@post
                bootstrapButton.isEnabled = true
                when {
                    adb?.coreStarted == true -> {
                        setStatus("pair", "无线 ADB · CORE_READY", true)
                        setStatus("core", "CORE_READY · 已认证", true)
                        onMessage(adb.message)
                        completeSetupIfNeeded()
                    }
                    shellVerified -> {
                        setStatus("pair", "当前 ADB shell 已连接", true)
                        setStatus("core", "CORE_FAILED · ADB shell 可用", false)
                        onMessage("无线 ADB shell 已就绪，但 persistent CORE 启动失败：${adb?.message.orEmpty()}")
                    }
                    else -> {
                        setStatus("core", "启动失败", false)
                        onMessage(adb?.message ?: "无法创建本机 core token")
                    }
                }
            }
        }
    }

    /**
     * 只有用户点按钮才请求 Root；requestAuthorization 会走 su，由设备的 Root 管理器弹出确认。
     * 任何后台刷新都不会调用这里，也不会调用会发起首次 su 的入口。
     */
    private fun requestRootAuthorization() {
        if (selectedChannel != DesktopPrivilegeChannel.Root) return
        setStatus("root", "等待 Root 管理器确认", null)
        onMessage("正在请求 Root 授权，请在设备的 Root 管理器中手动允许 Androiddesktop。")
        RootCoreBridge.requestAuthorization(host) { result ->
            if (disposed) return@requestAuthorization
            if (result.coreStarted) {
                setStatus("root", "ROOT CORE_READY", true)
                setStatus("core", "CORE_READY · 已认证", true)
                onMessage(result.message)
                completeSetupIfNeeded()
            } else {
                setStatus(
                    "root",
                    if (result.authorized) "已授权 · CORE 未就绪" else "Root 未授权",
                    false,
                )
                onMessage(result.message)
                refreshStatus()
            }
        }
    }
    private fun completeSetupIfNeeded() {
        if (setupComplete) return
        setupComplete = true
        requiredSetup = false
        onSetupComplete()
        DesktopFeedback.show(feedbackAnchor(), "特权 CORE 已就绪，可以进入桌面")
    }


    private fun stepCard(
        key: String,
        number: String,
        title: String,
        description: String,
        action: String,
        onAction: () -> Unit
    ): View {
        val card = LinearLayout(host).apply {
            orientation = VERTICAL
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(20), ColorUtils.setAlphaComponent(Material3Tokens.Outline, 40), 1)
            setPadding(dp(14), dp(10), dp(14), dp(12))
        }
        val top = LinearLayout(host).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val badge = numberBadge(number)
        top.addView(badge)
        top.addView(label(title, if (compactPhone) 12f else 14f, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
        val status = statusLabel("检测中")
        statusViews[key] = status
        top.addView(status)
        card.addView(top)
        card.addView(label(description, if (compactPhone) 9.5f else 11f, bold = false).apply {
            setPadding(0, dp(6), 0, dp(7))
        })
        card.addView(actionButton(action, onAction), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        stepBadges[card] = badge
        return card.apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
    }

    private fun numberBadge(number: String): TextView = label(number, if (compactPhone) 11f else 13f, bold = true).apply {
        gravity = Gravity.CENTER
        background = Material3Tokens.surface(Material3Tokens.PrimaryContainer, dp(14))
        layoutParams = LayoutParams(dp(if (compactPhone) 28 else 32), dp(if (compactPhone) 28 else 32))
    }

    private fun statusLabel(value: String): TextView = label(value, if (compactPhone) 9f else 10f, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = Material3Tokens.surface(Material3Tokens.SecondaryContainer, dp(13))
    }

    private fun setStatus(key: String, value: String, success: Boolean?) {
        statusViews[key]?.apply {
            text = value
            val base = when (success) {
                true -> Material3Tokens.TertiaryContainer
                false -> Material3Tokens.Warning
                null -> Material3Tokens.SecondaryContainer
            }
            background = Material3Tokens.surface(base, dp(13))
            setTextColor(Material3Tokens.OnSurface)
        }
    }

    private fun actionButton(textValue: String, onClick: () -> Unit): MaterialButton = MaterialButton(host).apply {
        text = textValue
        textSize = if (compactPhone) 10f else 11f
        isAllCaps = false
        contentDescription = when (textValue) {
            "关闭", "完成配对后进入桌面" -> "androiddesktop-guide-close"
            "重新检测" -> "androiddesktop-guide-refresh"
            "搜索配对服务" -> "androiddesktop-guide-discover"
            "开始配对" -> "androiddesktop-guide-pair"
            "连接并启动核心" -> "androiddesktop-guide-bootstrap"
            "授权并启动 CORE" -> "androiddesktop-guide-shizuku"
            "授权 Root 并启动 CORE" -> "androiddesktop-guide-root"
            "打开 Shizuku" -> "androiddesktop-guide-open-shizuku"
            "Shizuku 官方指南" -> "androiddesktop-guide-shizuku-guide"
            else -> "androiddesktop-guide-action"
        }
        minHeight = dp(48)
        shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
        backgroundTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorPrimaryContainer, Material3Tokens.PrimaryContainer))
        setTextColor(themeColor(com.google.android.material.R.attr.colorOnPrimaryContainer, Material3Tokens.OnSurface))
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }

    private fun label(value: String, sizeSp: Float, bold: Boolean): TextView = TextView(host).apply {
        text = value
        textSize = sizeSp
        setTextColor(if (bold) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

        private fun openSettings(action: String) {
        if (action == "android.settings.WIRELESS_DEBUGGING_SETTINGS") {
            onWirelessDebugSettingsOpened()
            // 明确无线调试时立即搜索配对服务；自动/Shizuku 模式只在 Shizuku 不可用时才顺带搜索。
            if (selectedChannel == DesktopPrivilegeChannel.WirelessAdb || !shizukuBridge.status().privileged) {
                discoverPairingService(20_000L)
            }
        }
        val primary = Intent(action)

        val launched = startExternalActivity(primary)
        if (!launched) {
            startExternalActivity(Intent(Settings.ACTION_SETTINGS))
        }
        onMessage("已打开系统无线调试设置。开启后可在下方使用配对码建立 ADB 直连；配对弹窗需要保持打开。")
    }

    private fun copyVerificationScript() {
        val target = targetPackageProvider().ifBlank { "com.android.settings" }
        val text = buildString {
            appendLine("# 仅用于外部诊断，不是内置配对的必需步骤")
            appendLine("adb shell dumpsys display | grep -iE \"Androiddesktop|mDisplayId|$target\"")
            appendLine("adb shell dumpsys activity activities | grep -iE \"Display: mDisplayId|$target|$hostPackage\"")
        }
        val clipboard = host.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Androiddesktop verification", text))
        DesktopFeedback.show(feedbackAnchor(), "诊断命令已复制")
    }


    private fun startExternalActivity(intent: Intent): Boolean {
        if (host !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            host.startActivity(intent)
            true
        }.getOrDefault(false)
    }
    private fun readGlobalInt(name: String): Int? = runCatching {
        Settings.Global.getInt(host.contentResolver, name)
    }.getOrNull()

    private fun themeColor(attr: Int, fallback: Int): Int = MaterialColors.getColor(host, attr, fallback)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
