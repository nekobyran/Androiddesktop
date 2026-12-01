package io.github.androiddesktop

/*
 * DMS (DankMaterialShell) v1.5.3 视觉移植：控制中心与 DankDash 时钟/日历组件。
 *
 * 参考上游 QML（排列、尺寸、配色语义均以其为准）：
 *   Modules/ControlCenter/ControlCenterPopout.qml
 *   Modules/ControlCenter/Components/HeaderPane.qml
 *   Modules/ControlCenter/Components/ActionTile.qml
 *   Modules/ControlCenter/Widgets/CompactSlider.qml
 *   Modules/ControlCenter/Widgets/CompoundPill.qml
 *   Modules/ControlCenter/Widgets/ToggleButton.qml
 *   Widgets/DankSlider.qml
 *   Modules/DankDash/Overview/ClockCard.qml
 *   Modules/DankDash/Overview/CalendarOverviewCard.qml
 *
 * Upstream: https://github.com/AvengeMedia/DankMaterialShell
 * MIT License, Copyright (c) 2025 Avenge Media LLC.
 * 该 MIT 许可与版权声明随源码保留；完整许可证见上游 LICENSE。
 */

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * DMS 控制中心 / DankDash 可复用视觉组件。
 *
 * 由主代理在 `DesktopSystemUiController.showControlCenter()` 等既有面板 body 中接线，
 * 所有点击行为通过参数传入现成动作，本文件不新增业务入口、不读取或伪造业务数据。
 *
 * 关键尺寸（对照 DMS QML）：
 * - 面板宽 550dp、padding 16dp、行距 8dp（由调用方设置；常量见 [PanelPaddingDp] / [RowGapDp]）
 * - HeaderPane 70dp；ActionTile / CompoundPill 磁贴 60dp；音量/亮度 slider-only row 36dp；
 *   日历日期圆 30dp；时钟数字 48sp/28dp 宽
 *
 * 接线示例（放进既有 showControlCenter() 的 body）：
 * ```
 * body.addView(controlCenterHeader(activity, deviceDisplayName(activity), sessionUptimeText(activity), actions))
 * body.addView(sliderPair(activity,
 *     controlCenterSlider(activity, R.drawable.ic_brightness_24, "亮度", 128f, 1f, 255f,
 *         valueFormatter = { "${(it / 255f * 100).roundToInt()}%" }) { v, fromUser -> 既有亮度回调 },
 *     controlCenterSlider(activity, R.drawable.ic_volume_up_24, "音量", 7f, 0f, 15f) { v, fromUser -> 既有音量回调 }))
 * body.addView(tileGrid(activity, listOf(TileSpec(R.drawable.ic_wifi_24, "无线局域网", "已连接", true) { showWifiPanel() })))
 * ```
 */
internal object DmsPanelCards {

    /** 控制中心内容区内边距（DMS Theme.spacingL）。 */
    const val PanelPaddingDp = 16

    /** 行/组件间距（DMS Theme.spacingS）。 */
    const val RowGapDp = 8

    /** 身份卡高度（HeaderPane implicitHeight）。 */
    const val HeaderHeightDp = 70

    /** 快捷磁贴高度（ActionTile height / CompoundPill height）。 */
    const val TileHeightDp = 60

    /** 磁贴图标色块边长（CompoundPill _tileSize）。 */
    const val TileIconBoxDp = 48

    /** 默认滑块行高度（DragDropGrid sliderOnly row 36dp）。 */
    const val SliderRowHeightDp = 36

    /** 滑块轨道高度（DankSlider sliderTrack height）。 */
    const val SliderTrackHeightDp = 12

    /** 拨柄宽度（DankSlider sliderHandle width）。 */
    const val SliderThumbWidthDp = 4

    /** 拨柄高度（DankSlider sliderHandle height）。 */
    const val SliderThumbHeightDp = 20

    /** 卡片圆角（SettingsData.cornerRadius 默认 12）。 */
    const val CornerRadiusDp = 12

    /** 未激活磁贴半径增量（ActionTile: cornerRadius + 4）。 */
    const val InactiveRadiusExtraDp = 4

    /** 日历日期圆直径。 */
    const val CalendarCellDp = 30

    /** 时钟数字字号（ClockCard font.pixelSize 48）。 */
    const val ClockDigitSp = 48f

    /** 头部右侧动作：图标 + 无障碍描述 + 现成点击行为。 */
    data class HeaderAction(
        val iconRes: Int,
        val description: String,
        val onClick: () -> Unit,
    )

    /** 快捷磁贴数据：active 决定 DMS 的图标色块/整卡激活色（含 ActionTile 圆角差异）。 */
    data class TileSpec(
        val iconRes: Int,
        val title: String,
        val secondary: String = "",
        val active: Boolean = false,
        /** true=CompoundPill（图标色块可切换）；false=ActionTile（整卡激活色）。 */
        val compound: Boolean = true,
        /** CompoundPill 左侧色块点击；为空时复用 [onClick]。 */
        val onToggle: (() -> Unit)? = null,
        val onClick: () -> Unit = {},
    )

    /** 桌面资料名；尚未设置时由调用方提供各自的默认文案。 */
    fun profileName(context: Context): String? =
        context.getSharedPreferences("androiddesktop.profile", Context.MODE_PRIVATE)
            .getString("name", null)?.trim()?.takeIf { it.isNotEmpty() }

    /** 桌面资料名，缺失时回退设备型号。 */
    fun deviceDisplayName(context: Context): String {
        return profileName(context)
            ?: Build.MODEL?.takeIf { it.isNotBlank() }
            ?: "Android"
    }

    /** 真实会话运行时长（DMS HeaderPane 的 uptime 行）。 */
    fun sessionUptimeText(context: Context): String {
        val totalMinutes = (SystemClock.elapsedRealtime() / 60_000L).toInt()
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes / 60) % 24
        val minutes = totalMinutes % 60
        val parts = ArrayList<String>(3)
        if (days > 0) parts += context.getString(R.string.dms_uptime_days, days)
        if (hours > 0 || days > 0) parts += context.getString(R.string.dms_uptime_hours, hours)
        parts += context.getString(R.string.dms_uptime_minutes, minutes)
        return context.getString(R.string.dms_uptime_prefix) + " " + parts.joinToString(" ")
    }

    /**
     * DMS 身份卡（HeaderPane）：60dp 圆形身份、两行真实文本、右侧 36dp 透明图标动作。
     * [title] 建议传 [deviceDisplayName]，[subtitle] 建议传 [sessionUptimeText]。
     */
    fun controlCenterHeader(
        context: Context,
        title: String,
        subtitle: String,
        actions: List<HeaderAction> = emptyList(),
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // HeaderPane: Row.leftMargin = spacingL(16)，actionButtonsRow.rightMargin = spacingXS(4)。
            setPadding(dmsDp(context, 16), 0, dmsDp(context, 4), 0)
            minimumHeight = dmsDp(context, HeaderHeightDp)
            background = dmsRoundedSurface(
                Material3Tokens.SurfaceContainerHigh,
                dmsDp(context, CornerRadiusDp).toFloat(),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x1F), // layerOutlineOpacity 默认 0.12
                dmsDp(context, 1),
            )
        }
        row.addView(
            dmsAvatar(context, title),
            LinearLayout.LayoutParams(dmsDp(context, 60), dmsDp(context, 60)),
        )
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(dmsText(context, title, 16f, 500, Material3Tokens.OnSurface).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (subtitle.isNotBlank()) {
                addView(dmsText(context, subtitle, 12f, 400, Material3Tokens.OnSurfaceVariant).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dmsDp(context, 2) })
            }
        }
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dmsDp(context, 12)
            marginEnd = dmsDp(context, 8)
        })
        if (actions.isNotEmpty()) {
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            actions.forEachIndexed { index, action ->
                actionRow.addView(
                    // DankActionButton：36dp、20dp 图标、透明底、圆角 12 状态层。
                    dmsIconButton(
                        context, action.iconRes, action.description, 36, 20,
                        Material3Tokens.OnSurface, rippleRadiusDp = CornerRadiusDp, onClick = action.onClick,
                    ),
                    LinearLayout.LayoutParams(dmsDp(context, 36), dmsDp(context, 36)).apply {
                        // actionButtonsRow.spacing = spacingXS(4)。
                        marginStart = if (index == 0) 0 else dmsDp(context, 4)
                    },
                )
            }
            row.addView(actionRow)
        }
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dmsDp(context, HeaderHeightDp),
        )
        return row
    }

    /**
     * DMS ActionTile：60dp，整卡激活色。active 底 Primary、文字/图标 OnPrimary、1dp ring、
     * 圆角 12；inactive 底 SurfaceContainerHigh、outlineMedium 1dp、圆角 16。
     * 左侧内容内边距 spacingL+2(18)，图标 24、标题 14sp Medium、副标题 12sp。
     */
    fun actionTile(
        context: Context,
        iconRes: Int,
        title: String,
        secondary: String = "",
        active: Boolean = false,
        onClick: () -> Unit = {},
    ): View {
        val radiusPx = dmsDp(context, CornerRadiusDp + if (active) 0 else InactiveRadiusExtraDp).toFloat()
        // controlCenterTileColorMode 默认 "primary"：active 底=primary、文字=primaryText；
        // inactive 底=ccPillInactiveBg(nestedSurface)，两者都带 outlineMedium 描边。
        val fill = if (active) Material3Tokens.Primary else Material3Tokens.SurfaceContainerHigh
        val stroke = if (active) {
            ColorUtils.setAlphaComponent(Material3Tokens.OnPrimary, 0x38) // ccTileRing: primaryText @ 22%
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x1F) // outlineMedium
        }
        val contentColor = if (active) Material3Tokens.OnPrimary else Material3Tokens.OnSurface
        val secondaryColor = if (active) Material3Tokens.OnPrimary else Material3Tokens.OnSurfaceVariant
        // ccTileInactiveIcon 在 primary 模式下返回 primary；active 用 ccTileActiveText。
        val iconColor = if (active) Material3Tokens.OnPrimary else Material3Tokens.Primary

        return FrameLayout(context).apply {
            background = dmsRoundedRipple(
                context,
                fill,
                radiusPx,
                stroke,
                if (active) Material3Tokens.OnPrimary else Material3Tokens.Primary,
            )
            isClickable = true
            isFocusable = true
            minimumHeight = dmsDp(context, TileHeightDp)
            contentDescription = if (secondary.isBlank()) title else "$title，$secondary"
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Row.leftMargin = spacingL + 2，rightMargin = spacingM，spacing = spacingM。
                setPadding(dmsDp(context, 18), 0, dmsDp(context, 12), 0)
            }
            row.addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(iconColor)
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dmsDp(context, 24), dmsDp(context, 24)))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(dmsText(context, title, 14f, 500, contentColor).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (secondary.isNotBlank()) {
                    addView(dmsText(context, secondary, 12f, 400, secondaryColor).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dmsDp(context, 2) })
                }
            }
            row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dmsDp(context, 12)
            })
            addView(row, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
    }

    /**
     * DMS CompoundPill / ToggleButton 磁贴（控制中心默认网格变体，新增 API）：
     * 60dp 中性容器（nestedSurface + 1dp outlineMedium，圆角 12），左侧 48dp 图标色块
     * （active=Primary/OnPrimary，inactive=SurfaceContainerHighest/Primary，圆角 12），
     * 标题与副标题保持中性色（OnSurface / OnSurfaceVariant），不受激活态影响。
     * 图标色块触发 [onToggle]（为空时回退 [onClick]），文字区与右侧箭头触发 [onClick]（详情）。
     */
    fun compactTile(
        context: Context,
        iconRes: Int,
        title: String,
        secondary: String = "",
        active: Boolean = false,
        onToggle: (() -> Unit)? = null,
        onClick: () -> Unit = {},
    ): View {
        val chipFill = if (active) Material3Tokens.Primary else Material3Tokens.SurfaceContainerHighest
        val chipStroke = if (active) {
            ColorUtils.setAlphaComponent(Material3Tokens.OnPrimary, 0x38) // ccTileRing
        } else {
            ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x1F) // outlineMedium
        }
        val chipIcon = if (active) Material3Tokens.OnPrimary else Material3Tokens.Primary

        return FrameLayout(context).apply {
            background = dmsRoundedSurface(
                Material3Tokens.SurfaceContainerHigh, // ccPillInactiveBg = nestedSurface
                dmsDp(context, CornerRadiusDp).toFloat(),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x1F), // outlineMedium
                dmsDp(context, 1),
            )
            minimumHeight = dmsDp(context, TileHeightDp)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Row.leftMargin = _padH(spacingS=8)，rightMargin = spacingM，spacing = spacingM。
                setPadding(dmsDp(context, 8), 0, dmsDp(context, 12), 0)
            }
            row.addView(FrameLayout(context).apply {
                background = dmsRoundedRipple(
                    context,
                    chipFill,
                    dmsDp(context, CornerRadiusDp).toFloat(),
                    chipStroke,
                    chipIcon,
                )
                isClickable = true
                isFocusable = true
                contentDescription = "切换$title"
                AppMotion.installPressFeedback(this)
                setOnClickListener { (onToggle ?: onClick)() }
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(chipIcon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(dmsDp(context, 24), dmsDp(context, 24), Gravity.CENTER))
            }, LinearLayout.LayoutParams(dmsDp(context, TileIconBoxDp), dmsDp(context, TileIconBoxDp)))

            // body 区（文字 + 详情箭头）：点击打开详情，等价上游 bodyMouse.expandClicked。
            row.addView(FrameLayout(context).apply {
                background = dmsTransparentRipple(context, CornerRadiusDp)
                isClickable = true
                isFocusable = true
                contentDescription = if (secondary.isBlank()) "$title 详情" else "$title，$secondary，详情"
                setOnClickListener { onClick() }

                val labels = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(dmsText(context, title, 14f, 500, Material3Tokens.OnSurface).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    if (secondary.isNotBlank()) {
                        addView(dmsText(context, secondary, 12f, 400, Material3Tokens.OnSurfaceVariant).apply {
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = dmsDp(context, 2) })
                    }
                }
                addView(labels, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_VERTICAL,
                ).apply { marginEnd = dmsDp(context, 24) })

                addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_chevron_right_24)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(
                    dmsDp(context, 24),
                    dmsDp(context, 24),
                    Gravity.END or Gravity.CENTER_VERTICAL,
                ))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dmsDp(context, 12)
            })
            addView(row, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
    }

    /**
     * 双列（或 N 列）磁贴网格，列等宽、行距/列距 8dp，磁贴高 60dp。
     * 每个 tile 按 [TileSpec.compound] 选择 compactTile（图标色块）或 actionTile（整卡激活色）。
     */
    fun tileGrid(
        context: Context,
        tiles: List<TileSpec>,
        columns: Int = 2,
    ): GridLayout {
        val grid = GridLayout(context).apply {
            columnCount = columns
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        tiles.forEachIndexed { index, spec ->
            val row = index / columns
            val column = index % columns
            grid.addView(
                if (spec.compound) {
                    compactTile(
                        context, spec.iconRes, spec.title, spec.secondary,
                        spec.active, spec.onToggle, spec.onClick,
                    )
                } else {
                    // ToggleButton 无详情区：整卡点击执行开关动作。
                    actionTile(
                        context, spec.iconRes, spec.title, spec.secondary,
                        spec.active, spec.onToggle ?: spec.onClick,
                    )
                },
                GridLayout.LayoutParams().apply {
                    width = 0
                    height = dmsDp(context, TileHeightDp)
                    columnSpec = GridLayout.spec(column, 1f)
                    rowSpec = GridLayout.spec(row)
                    setMargins(
                        if (column == 0) 0 else dmsDp(context, RowGapDp),
                        if (row == 0) 0 else dmsDp(context, RowGapDp),
                        0,
                        0,
                    )
                },
            )
        }
        return grid
    }

    /**
     * DMS AudioSliderRow / BrightnessSliderRow：默认 36dp slider-only row，无卡底；
     * 左侧 40dp 图标区（24dp 图标 + 16dp 内距），右侧轨道填满剩余宽度。
     * DankSlider：12dp 暗轨、Primary 粗填充、4x20dp 短竖拨柄、3dp 间隔；数值仅交互时显示。
     * [onValueChange] 直接回传 Material Slider 的真实进度（fromUser 区分拖动/程序设置）。
     */
    fun controlCenterSlider(
        context: Context,
        iconRes: Int,
        label: String,
        value: Float,
        valueFrom: Float = 0f,
        valueTo: Float = 100f,
        valueFormatter: ((Float) -> String)? = null,
        onIconClick: (() -> Unit)? = null,
        onValueChange: (value: Int, fromUser: Boolean) -> Unit = { _, _ -> },
    ): View {
        // apply {} 内的同名属性会遮蔽参数，先取局部量再写入 Slider。
        val from = valueFrom
        val to = valueTo
        val initial = value.coerceIn(from, to)
        val format = { v: Float -> valueFormatter?.invoke(v) ?: "${v.roundToInt()}%" }

        val trackInactive = ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 0xE6)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dmsDp(context, SliderRowHeightDp),
            )
        }
        // AudioSliderRow 图标区 = iconSize(24) + spacingS*2(16) = 40dp。
        val iconHolderSize = 40
        val iconHolder = if (onIconClick != null) {
            dmsIconButton(context, iconRes, label, 40, 24, Material3Tokens.OnSurface, onClick = onIconClick)
        } else {
            FrameLayout(context).apply {
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(Material3Tokens.OnSurface) // CompactSlider iconColor
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(dmsDp(context, 24), dmsDp(context, 24), Gravity.CENTER))
            }
        }
        row.addView(iconHolder, LinearLayout.LayoutParams(
            dmsDp(context, iconHolderSize),
            ViewGroup.LayoutParams.MATCH_PARENT,
        ))

        val slider = Slider(context).apply {
            this.valueFrom = from
            this.valueTo = to
            this.value = initial
            contentDescription = "$label ${format(initial)}"
            minimumHeight = 0
            minimumWidth = 0
            // 数值默认隐藏，仅拖动/按压时由 valueOverlay 显示。
            labelBehavior = LabelFormatter.LABEL_GONE
            // DankSlider: track 12dp、radius 12、fill=primary、handle 4x20、fill 与柄间距 3。
            trackHeight = dmsDp(context, SliderTrackHeightDp)
            trackCornerSize = dmsDp(context, CornerRadiusDp)
            trackInsideCornerSize = dmsDp(context, CornerRadiusDp)
            trackStopIndicatorSize = 0
            thumbRadius = dmsDp(context, 10)
            thumbWidth = dmsDp(context, SliderThumbWidthDp).coerceAtLeast(1)
            thumbHeight = dmsDp(context, SliderThumbHeightDp).coerceAtLeast(1)
            thumbTrackGapSize = dmsDp(context, 3)
            trackActiveTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            trackInactiveTintList = ColorStateList.valueOf(trackInactive)
            thumbTintList = ColorStateList.valueOf(Material3Tokens.Primary)
            haloTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 40))
            haloRadius = dmsDp(context, 10)
            addOnChangeListener { _, next, fromUser ->
                contentDescription = "$label ${format(next)}"
                onValueChange(next.roundToInt(), fromUser)
            }
        }
        val valueOverlay = dmsText(context, format(initial), 10f, 500, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            setPadding(dmsDp(context, 5), dmsDp(context, 2), dmsDp(context, 5), dmsDp(context, 2))
            background = dmsRoundedSurface(
                Material3Tokens.SurfaceContainerHighest,
                dmsDp(context, 6).toFloat(),
                ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x33),
                dmsDp(context, 1),
            )
            visibility = View.GONE
        }
        // 轨道容器：Slider 铺满剩余宽度，数值 chip 仅在触摸拖动时出现。
        val sliderHolder = FrameLayout(context).apply {
            addView(slider, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
            addView(valueOverlay, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply { topMargin = dmsDp(context, 1) })
        }
        slider.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    valueOverlay.text = format(slider.value)
                    valueOverlay.visibility = View.VISIBLE
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> valueOverlay.visibility = View.GONE
            }
            false
        }
        slider.addOnChangeListener { _, next, _ ->
            if (valueOverlay.visibility == View.VISIBLE) valueOverlay.text = format(next)
        }
        row.addView(sliderHolder, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.MATCH_PARENT,
            1f,
        ))
        return row
    }

    /** 双列滑块容器：左右各占一半（各为 36dp slider-only row），间距 8dp。 */
    fun sliderPair(context: Context, left: View, right: View): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dmsDp(context, SliderRowHeightDp),
            )
            addView(left, LinearLayout.LayoutParams(0, dmsDp(context, SliderRowHeightDp), 1f))
            addView(right, LinearLayout.LayoutParams(0, dmsDp(context, SliderRowHeightDp), 1f).apply {
                marginStart = dmsDp(context, RowGapDp)
            })
        }

    /** DMS 卡片底：12dp 圆角、表面容器高、12% 浓度描边。 */
    internal fun cardBackground(context: Context): GradientDrawable = dmsRoundedSurface(
        Material3Tokens.SurfaceContainerHigh,
        dmsDp(context, CornerRadiusDp).toFloat(),
        ColorUtils.setAlphaComponent(Material3Tokens.Outline, 0x1F),
        dmsDp(context, 1),
    )
}

/** DMS ClockCard：上下两行 HH / MM 大号数字，下方真实日期。 */
internal class DmsClockCard(context: Context) : LinearLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val hourTens: TextView
    private val hourOnes: TextView
    private val minuteTens: TextView
    private val minuteOnes: TextView
    private val dateView: TextView

    private val ticker = object : Runnable {
        override fun run() {
            bind(Calendar.getInstance())
            handler.postDelayed(this, 1_000L)
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dmsDp(context, 12), dmsDp(context, 16), dmsDp(context, 12), dmsDp(context, 16))
        background = DmsPanelCards.cardBackground(context)

        hourTens = digit(context)
        hourOnes = digit(context)
        minuteTens = digit(context)
        minuteOnes = digit(context)
        dateView = dmsText(context, "", 11f, 400, Material3Tokens.OnSurfaceVariant).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        addView(digitRow(context, hourTens, hourOnes))
        addView(digitRow(context, minuteTens, minuteOnes))
        addView(dateView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDp(context, 6) })
        bind(Calendar.getInstance())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bind(Calendar.getInstance())
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1_000L)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    private fun digit(context: Context): TextView =
        dmsText(context, "0", DmsPanelCards.ClockDigitSp, 500, Material3Tokens.Primary).apply {
            gravity = Gravity.CENTER
            width = dmsDp(context, 28)
            height = dmsDp(context, 52)
        }

    private fun digitRow(context: Context, first: TextView, second: TextView): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(first, LinearLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 52)))
            addView(second, LinearLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 52)))
        }

    private fun bind(now: Calendar) {
        val hourOfDay = now.get(Calendar.HOUR_OF_DAY)
        val hour = if (DateFormat.is24HourFormat(context)) {
            hourOfDay
        } else {
            when {
                hourOfDay == 0 -> 12
                hourOfDay > 12 -> hourOfDay - 12
                else -> hourOfDay
            }
        }
        val hh = String.format(Locale.US, "%02d", hour)
        val mm = String.format(Locale.US, "%02d", now.get(Calendar.MINUTE))
        hourTens.text = hh[0].toString()
        hourOnes.text = hh[1].toString()
        minuteTens.text = mm[0].toString()
        minuteOnes.text = mm[1].toString()
        dateView.text = SimpleDateFormat(
            context.getString(R.string.dms_clock_date_pattern),
            Locale.getDefault(),
        ).format(now.time)
    }
}

/** DMS CalendarOverviewCard：月份可切换、可选今天、周一为首列、7×6 网格。 */
internal class DmsCalendarCard(context: Context) : LinearLayout(context) {

    private val locale: Locale = Locale.getDefault()
    private val display: Calendar = Calendar.getInstance()
    private val selected: Calendar = Calendar.getInstance()
    private val monthTitle: TextView
    private val selectedLabel: TextView
    private val grid: GridLayout

    init {
        orientation = VERTICAL
        setPadding(dmsDp(context, 12), dmsDp(context, 12), dmsDp(context, 12), dmsDp(context, 12))
        background = DmsPanelCards.cardBackground(context)

        monthTitle = dmsText(context, "", 13f, 500, Material3Tokens.OnSurface).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        selectedLabel = dmsText(context, "", 12f, 400, Material3Tokens.OnSurfaceVariant).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        grid = GridLayout(context).apply {
            columnCount = 7
            useDefaultMargins = false
            alignmentMode = GridLayout.ALIGN_BOUNDS
        }

        addView(buildNavRow(context), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dmsDp(context, 32),
        ))
        addView(buildWeekdayRow(context), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dmsDp(context, 18),
        ).apply { topMargin = dmsDp(context, 8) })
        addView(grid, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDp(context, 4) })
        addView(selectedLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dmsDp(context, 8) })
        refresh()
    }

    private fun buildNavRow(context: Context): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                dmsIconButton(
                    context,
                    R.drawable.ic_chevron_left_24,
                    context.getString(R.string.dms_calendar_prev_month),
                    28,
                    16,
                    Material3Tokens.Primary,
                ) { shiftMonth(-1) },
                LinearLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 28)),
            )
            addView(monthTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(
                dmsIconButton(
                    context,
                    R.drawable.ic_calendar_today_24,
                    context.getString(R.string.dms_calendar_go_today),
                    28,
                    16,
                    Material3Tokens.Primary,
                ) { goToToday() },
                LinearLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 28)),
            )
            addView(
                dmsIconButton(
                    context,
                    R.drawable.ic_chevron_right_24,
                    context.getString(R.string.dms_calendar_next_month),
                    28,
                    16,
                    Material3Tokens.Primary,
                ) { shiftMonth(1) },
                LinearLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 28)),
            )
        }

    private fun buildWeekdayRow(context: Context): View {
        val symbols = DateFormatSymbols.getInstance(locale)
        val ordered = intArrayOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
            Calendar.SUNDAY,
        )
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            ordered.forEach { day ->
                addView(
                    dmsText(context, symbols.shortWeekdays[day], 11f, 500, Material3Tokens.OnSurfaceVariant).apply {
                        gravity = Gravity.CENTER
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f),
                )
            }
        }
    }

    private fun refresh() {
        monthTitle.text = SimpleDateFormat("MMMM yyyy", locale).format(display.time)
        grid.removeAllViews()

        val now = Calendar.getInstance()
        val firstOfMonth = (display.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        // Qt/JS 周日=0，这里换算成周一=0 的列偏移。
        val offset = (firstOfMonth.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val cursor = (firstOfMonth.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -offset) }

        repeat(42) { index ->
            val day = cursor.clone() as Calendar
            grid.addView(dayCell(day, now), GridLayout.LayoutParams().apply {
                width = 0
                height = dmsDp(context, 34)
                columnSpec = GridLayout.spec(index % 7, 1f)
                rowSpec = GridLayout.spec(index / 7)
            })
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }

        val formatted = SimpleDateFormat(
            context.getString(R.string.dms_calendar_date_pattern),
            locale,
        ).format(selected.time)
        selectedLabel.text = if (isSameDay(selected, now)) {
            context.getString(R.string.dms_calendar_selected_today, formatted)
        } else {
            formatted
        }
    }

    private fun dayCell(day: Calendar, now: Calendar): View {
        val inMonth = day.get(Calendar.MONTH) == display.get(Calendar.MONTH) &&
            day.get(Calendar.YEAR) == display.get(Calendar.YEAR)
        val isToday = isSameDay(day, now)
        val isSelected = isSameDay(day, selected)
        val circleSize = dmsDp(context, DmsPanelCards.CalendarCellDp)
        val color = when {
            isSelected -> Material3Tokens.OnPrimary
            isToday -> Material3Tokens.Primary
            inMonth -> Material3Tokens.OnSurface
            else -> ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, 0x66)
        }
        val backgroundDrawable = when {
            isSelected -> GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Material3Tokens.Primary)
            }
            isToday -> GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 0x2E))
            }
            else -> null
        }
        val label = dmsText(
            context,
            day.get(Calendar.DAY_OF_MONTH).toString(),
            if (isSelected) 12.5f else 12f,
            if (isSelected || isToday) 600 else 400,
            color,
        ).apply {
            gravity = Gravity.CENTER
            background = backgroundDrawable
        }
        return FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            contentDescription = SimpleDateFormat(
                context.getString(R.string.dms_calendar_cell_pattern),
                locale,
            ).format(day.time)
            AppMotion.installPressFeedback(this)
            setOnClickListener { select(day) }
            addView(label, FrameLayout.LayoutParams(circleSize, circleSize, Gravity.CENTER))
        }
    }

    private fun select(day: Calendar) {
        selected.timeInMillis = day.timeInMillis
        if (day.get(Calendar.YEAR) != display.get(Calendar.YEAR) ||
            day.get(Calendar.MONTH) != display.get(Calendar.MONTH)
        ) {
            display.timeInMillis = day.timeInMillis
        }
        refresh()
    }

    private fun shiftMonth(delta: Int) {
        display.set(Calendar.DAY_OF_MONTH, 1)
        display.add(Calendar.MONTH, delta)
        refresh()
    }

    private fun goToToday() {
        val now = Calendar.getInstance()
        selected.timeInMillis = now.timeInMillis
        display.timeInMillis = now.timeInMillis
        refresh()
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

private fun dmsDp(context: Context, value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()

private fun dmsText(context: Context, text: String, sizeSp: Float, weight: Int, color: Int): TextView =
    TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        includeFontPadding = false
        DmsTypography.apply(this, weight)
    }

private fun dmsRoundedSurface(fill: Int, radiusPx: Float, stroke: Int?, strokeWidthPx: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radiusPx
        if (stroke != null) setStroke(strokeWidthPx.coerceAtLeast(1), stroke)
    }

private fun dmsRoundedRipple(
    context: Context,
    fill: Int,
    radiusPx: Float,
    stroke: Int?,
    rippleColor: Int,
): RippleDrawable =
    RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(rippleColor, 40)),
        dmsRoundedSurface(fill, radiusPx, stroke, dmsDp(context, 1)),
        null,
    )

/** DankActionButton 的 StateLayer：透明底、圆角状态层、primary 涟漪。 */
private fun dmsTransparentRipple(context: Context, radiusDp: Int): RippleDrawable {
    val content = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.TRANSPARENT)
        cornerRadius = dmsDp(context, radiusDp).toFloat()
    }
    return RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 40)),
        content,
        null,
    )
}

private fun dmsCircleRipple(): RippleDrawable {
    val content = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
    }
    return RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 40)),
        content,
        null,
    )
}

private fun dmsAvatar(context: Context, name: String): View {
    val frame = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Material3Tokens.PrimaryContainer)
        }
    }
    val initial = name.trim().firstOrNull()?.toString()
    if (initial.isNullOrEmpty()) {
        frame.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_person_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimaryContainer)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, FrameLayout.LayoutParams(dmsDp(context, 28), dmsDp(context, 28), Gravity.CENTER))
    } else {
        frame.addView(
            dmsText(context, initial.uppercase(Locale.getDefault()), 24f, 600, Material3Tokens.OnPrimaryContainer).apply {
                gravity = Gravity.CENTER
            },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
    }
    return frame
}

private fun dmsIconButton(
    context: Context,
    iconRes: Int,
    description: String,
    buttonSizeDp: Int,
    iconSizeDp: Int,
    tint: Int,
    rippleRadiusDp: Int? = null,
    onClick: () -> Unit,
): View {
    val sizePx = dmsDp(context, buttonSizeDp)
    return FrameLayout(context).apply {
        contentDescription = description
        isClickable = true
        isFocusable = true
        background = if (rippleRadiusDp != null) {
            dmsTransparentRipple(context, rippleRadiusDp)
        } else {
            dmsCircleRipple()
        }
        addView(ImageView(context).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(tint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dmsDp(context, iconSizeDp), dmsDp(context, iconSizeDp), Gravity.CENTER))
        minimumWidth = sizePx
        minimumHeight = sizePx
        AppMotion.installPressFeedback(this)
        setOnClickListener { onClick() }
    }
}
