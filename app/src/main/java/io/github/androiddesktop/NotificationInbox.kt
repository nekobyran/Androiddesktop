package io.github.androiddesktop

import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.shape.MaterialShapes
import io.github.androiddesktop.DesktopNotificationRepository.Entry
import kotlin.math.abs
import kotlin.math.roundToInt

/** Nyxuri Dashboard Inbox, backed only by active Android notifications. */
internal class NotificationInbox(
    context: Context,
    private val toggleSilent: () -> Unit,
    private val settings: () -> Unit,
    private val close: () -> Unit,
) : LinearLayout(context) {
    private val expanded = mutableSetOf<String>()
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply {
        tag = "topbar-panel-body"
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(list, LayoutParams(-1, -2))
    }
    private val status = text("", 12, false)
    private var muted = false
    private var access = DesktopNotificationAccess.State.Denied
    private var entries: List<Entry>? = null
    private var lastMinute = -1L
    private val mute = icon(R.drawable.ic_notifications_24, "静音桌面通知", toggleSilent)
    private val clear = chip(ui("全部清除")) { dismiss(entries.orEmpty()) }

    init {
        orientation = VERTICAL
        tag = "topbar-panel"
        contentDescription = ui("通知中心")
        setPadding(dp(12), dp(12), dp(12), dp(12))
        addView(row().apply {
            addView(status, LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            addView(mute, LayoutParams(dp(32), dp(32)))
            addView(clear, LayoutParams(-2, dp(32)))
            addView(icon(R.drawable.ic_settings_24, "通知设置", settings), LayoutParams(dp(32), dp(32)))
            addView(icon(R.drawable.ic_close_24, "关闭通知中心", close), LayoutParams(dp(32), dp(32)))
        }, LayoutParams(-1, dp(32)))
        addView(scroll, LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
    }

    fun render(items: List<Entry>, state: DesktopNotificationAccess.State, silent: Boolean) {
        val minute = System.currentTimeMillis() / DateUtils.MINUTE_IN_MILLIS
        if (access == state && muted == silent && items == entries && lastMinute == minute) return
        lastMinute = minute
        access = state
        muted = silent
        entries = items
        mute.contentDescription = ui(if (muted) "恢复桌面通知" else "静音桌面通知")
        (mute.getChildAt(0) as ImageView).setImageResource(if (muted) R.drawable.ic_notifications_paused_24 else R.drawable.ic_notifications_24)
        mute.isSelected = muted
        mute.background = DesktopCapsuleControls.capsuleRipple(context,
            if (muted) Material3Tokens.SecondaryContainer else Color.TRANSPARENT, dp(32))
        clear.isEnabled = items.any { it.clearable && !it.isOngoing }
        clear.alpha = if (clear.isEnabled) 1f else 0.38f
        rebuild()
    }

    var resize: (() -> Unit)? = null

    fun preferredHeight(width: Int): Int {
        if (entries.isNullOrEmpty()) return dp(292)
        list.measure(
            View.MeasureSpec.makeMeasureSpec((width - paddingLeft - paddingRight).coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        return paddingTop + dp(32 + 8) + list.measuredHeight + paddingBottom
    }

    private fun rebuild() {
        val items = entries.orEmpty()
        val childGroups = items.filterNot { it.isGroupSummary }.mapNotNull { it.groupKey }.toSet()
        val visible = items.filterNot { it.isGroupSummary && it.groupKey in childGroups }
        val groups = visible.groupBy { it.packageName }
        expanded.retainAll(groups.keys)
        status.text = when {
            access != DesktopNotificationAccess.State.Connected -> ui("通知中心")
            muted -> ui("桌面通知已静音")
            visible.isEmpty() -> ui("全部已读")
            else -> ui("%d 条通知").format(visible.size)
        }
        list.removeAllViews()
        if (resize != null) post { resize?.invoke() }
        if (groups.isEmpty()) {
            list.gravity = Gravity.CENTER
            list.addView(emptyState(), LayoutParams(-1, -2))
            return
        }
        list.gravity = Gravity.TOP
        groups.values.forEachIndexed { index, group ->
            val open = group.first().packageName in expanded
            val above = index > 0 && list.getChildAt(index - 1).isSelected
            list.addView(groupCard(group, open, index == 0, index == groups.size - 1),
                LayoutParams(-1, -2).apply { topMargin = dp(if (index == 0) 0 else if (open || above) 8 else 3) })
        }
    }

    private fun emptyState() = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        val symbol = if (muted) R.drawable.ic_notifications_paused_24 else R.drawable.ic_notifications_none_24
        addView(ImageView(context).apply {
            setImageResource(symbol)
            imageTintList = ColorStateList.valueOf(Material3Tokens.OnSecondaryContainer)
            background = MaterialShapes.createShapeDrawable(MaterialShapes.COOKIE_9).apply {
                setTint(Material3Tokens.SecondaryContainer)
            }
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }, LayoutParams(dp(88), dp(88)))
        val title = when {
            access == DesktopNotificationAccess.State.Denied -> "开启通知使用权"
            access == DesktopNotificationAccess.State.Connecting -> "正在连接通知服务"
            muted -> "桌面通知已静音"
            else -> "全部已读"
        }
        val hint = when {
            access == DesktopNotificationAccess.State.Denied -> "授权后即可在这里查看手机通知。"
            access == DesktopNotificationAccess.State.Connecting -> "若长时间未连接，请在系统设置中重新开启通知使用权。"
            muted -> "新通知仍会出现在这里，不再弹出灵动岛提示。"
            else -> "暂无通知"
        }
        addView(text(ui(title), 16, true), LayoutParams(-2, -2).apply { topMargin = dp(16) })
        addView(text(ui(hint), 12, false).apply { gravity = Gravity.CENTER }, LayoutParams(-2, -2).apply { topMargin = dp(6) })
        if (access != DesktopNotificationAccess.State.Connected) addView(chip(ui("前往设置"), settings), LayoutParams(-2, dp(38)).apply { topMargin = dp(12) })
    }

    private fun groupCard(group: List<Entry>, open: Boolean, first: Boolean, last: Boolean): View {
        val head = group.first()
        val multiple = group.size > 1
        val title = if (multiple) head.appLabel else head.title
        val card = SwipeRow(context) { dismiss(group) }.apply {
            tag = "inbox-group-${head.packageName}"
            transitionName = tag.toString()
            isSelected = open
            canSwipe = !open && group.all { it.clearable && !it.isOngoing }
            gravity = Gravity.TOP
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val top = dp(if (open || first) 18 else 4).toFloat()
            val bottom = dp(if (open || last) 18 else 4).toFloat()
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
                setColor(panelLayerColor())
            }
            clipToOutline = true
        }
        fun toggle() {
            if (open) expanded.remove(head.packageName) else expanded.add(head.packageName)
            if (!AppMotion.reducedMotion(context)) {
                android.transition.TransitionManager.beginDelayedTransition(list, android.transition.ChangeBounds().apply {
                    duration = MotionTokens.ContentSwitchMs
                    interpolator = MotionTokens.EaseOut
                })
            }
            rebuild()
        }
        val image = if (!multiple) head.largeIcon?.loadDrawable(context) else null
        card.addView(ImageView(context).apply {
            val appIcon = try {
                context.packageManager.getApplicationIcon(head.packageName)
            } catch (_: PackageManager.NameNotFoundException) {
                ContextCompat.getDrawable(context, R.drawable.ic_notifications_24)
            }
            setImageDrawable(image ?: appIcon)
            contentDescription = head.appLabel
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        card.addView(column, LayoutParams(0, -2, 1f))
        column.addView(row().apply {
            addView(text(title, if (multiple) 12 else 14, !multiple).apply { maxLines = 1 }, LayoutParams(0, -2, 1f))
            addView(text(time(head), 11, false), LayoutParams(-2, -2).apply { marginStart = dp(6) })
            if (multiple) addView(text(group.size.toString(), 11, true), LayoutParams(-2, -2).apply { marginStart = dp(8) })
            val expand = icon(R.drawable.ic_expand_more_24, if (open) "收起通知" else "展开通知", ::toggle)
            expand.rotation = if (open) 180f else 0f
            expand.tag = "inbox-expand"
            addView(expand, LayoutParams(dp(30), dp(30)))
        }, LayoutParams(-1, dp(28)))
        val displayed = if (open) group else group.take(2)
        displayed.forEachIndexed { i, entry ->
            column.addView(message(entry, multiple, open), LayoutParams(-1, -2).apply {
                topMargin = dp(if (i == 0) 0 else if (open) 5 else 3)
            })
        }
        card.setOnClickListener {
            if (multiple || head.contentIntent == null) toggle() else send(head.contentIntent, true)
        }
        return card
    }

    private fun message(entry: Entry, multiple: Boolean, open: Boolean): View {
        val detail = entry.bigText.ifBlank { entry.text }.ifBlank { entry.subText }
        val container = SwipeRow(context) { dismiss(listOf(entry)) }.apply {
            orientation = VERTICAL
            canSwipe = open && entry.clearable && !entry.isOngoing
            if (multiple && open) {
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(ColorUtils.setAlphaComponent(Material3Tokens.SurfaceContainerHighest, 164))
                }
            }
        }
        if (multiple && !open) {
            container.addView(row().apply {
                addView(text(entry.title, 12, true).apply {
                    maxLines = 1
                    maxWidth = dp(174)
                })
                addView(text(detail.replace('\n', ' '), 12, false).apply { maxLines = 1 },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6) })
            })
        } else {
            if (multiple) container.addView(text(entry.title, 12, true))
            if (detail.isNotBlank()) container.addView(text(detail, 12, false).apply {
                maxLines = if (open) Int.MAX_VALUE else 1
            })
            if (open && entry.subText.isNotBlank() && entry.subText != detail) {
                container.addView(text(entry.subText, 11, false))
            }
            if (entry.progressMax > 0 || entry.progressIndeterminate) {
                container.addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = entry.progressIndeterminate
                    max = entry.progressMax.coerceAtLeast(1)
                    progress = entry.progress.coerceIn(0, max)
                    progressTintList = ColorStateList.valueOf(Material3Tokens.Primary)
                }, LayoutParams(-1, dp(4)).apply { topMargin = dp(6) })
            }
            if (open) container.addView(actions(entry, detail), LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        if (multiple && entry.contentIntent != null) container.setOnClickListener { send(entry.contentIntent, true) }
        return container
    }

    private fun actions(entry: Entry, detail: String) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        val buttons = row()
        fun add(button: View) {
            buttons.addView(button, LinearLayout.LayoutParams(-2, dp(32)).apply {
                if (buttons.childCount > 0) marginStart = dp(6)
            })
        }
        if (entry.clearable && !entry.isOngoing) add(icon(R.drawable.ic_close_24, "清除此通知") { dismiss(listOf(entry)) })
        entry.actions.filter { !it.title.isNullOrBlank() && it.actionIntent != null }.forEach { action ->
            add(chip(action.title.toString()) {
                val reply = action.remoteInputs?.firstOrNull { it.allowFreeFormInput }
                if (reply != null) promptReply(entry, action, reply)
                else send(action.actionIntent, false)
            })
        }
        add(icon(R.drawable.ic_copy_24, "复制通知") {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(entry.appLabel, listOf(entry.title, detail).joinToString("\n").trim()))
        })
        addView(buttons, ViewGroup.LayoutParams(-2, -2))
    }

    private fun promptReply(entry: Entry, action: android.app.Notification.Action, input: android.app.RemoteInput) {
        val host = context as DesktopMaterialDialogHost
        val field = com.google.android.material.textfield.TextInputEditText(context).apply {
            hint = input.label ?: action.title
            maxLines = 5
        }
        val parent = com.google.android.material.textfield.TextInputLayout(context).apply { addView(field) }
        close()
        host.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = entry.title,
            message = entry.appLabel,
            content = parent,
            negativeAction = DesktopMaterialDialogAction("cancel", ui("取消")),
            positiveAction = DesktopMaterialDialogAction("reply", ui("发送"), dismissAfterClick = false) { dialog ->
                val text = field.text?.toString().orEmpty()
                if (text.isNotBlank()) {
                    val results = android.os.Bundle().apply { putCharSequence(input.resultKey, text) }
                    val intent = android.content.Intent()
                    android.app.RemoteInput.addResultsToIntent(arrayOf(input), intent, results)
                    try {
                        action.actionIntent.send(context, 0, intent)
                        dialog.dismiss()
                    } catch (_: PendingIntent.CanceledException) {
                        parent.error = ui("通知已失效")
                    }
                }
            },
        ))
    }

    private fun send(intent: PendingIntent?, leave: Boolean) {
        if (intent == null) {
            DesktopFeedback.show(this, context.getString(R.string.live_island_action_unavailable))
            return
        }
        try {
            intent.send()
            if (leave) close()
        } catch (_: PendingIntent.CanceledException) {
            DesktopFeedback.show(this, context.getString(R.string.live_island_open_failed))
        }
    }

    private fun dismiss(values: List<Entry>) {
        if (!DesktopNotificationRepository.dismissVisible(values)) DesktopFeedback.show(this, ui("通知已失效"))
    }

    private fun time(entry: Entry): String {
        val age = System.currentTimeMillis() - entry.postedAtMs
        return if (age < DateUtils.MINUTE_IN_MILLIS) ui("刚刚")
        else DateUtils.getRelativeTimeSpanString(entry.postedAtMs, System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
    }

    private fun icon(res: Int, name: String, action: () -> Unit) =
        DesktopCapsuleControls.capsuleButton(context, res, ui(name), dp(32), widthRatio = 1f, filled = false) { action() }

    private fun chip(title: String, action: () -> Unit) = MaterialButton(context).apply {
        text = title
        textSize = 12f
        isAllCaps = false
        minimumWidth = 0
        minimumHeight = 0
        minWidth = 0
        minHeight = 0
        insetTop = 0
        insetBottom = 0
        cornerRadius = dp(16)
        setPadding(dp(10), 0, dp(10), 0)
        backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(Material3Tokens.Primary, 24))
        setTextColor(Material3Tokens.Primary)
        setOnClickListener { action() }
        AppMotion.installPressFeedback(this)
    }

    private fun text(value: String, size: Int, strong: Boolean) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(if (strong) Material3Tokens.OnSurface else Material3Tokens.OnSurfaceVariant)
        DmsTypography.apply(this, if (strong) 600 else 400)
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun ui(value: String) = context.desktopText(value)

    private class SwipeRow(context: Context, private val dismiss: () -> Unit) : LinearLayout(context) {
        var canSwipe = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var dragging = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (!canSwipe) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    startX = event.rawX
                    startY = event.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(event.rawX - startX)
                    if (dx > slop && dx > abs(event.rawY - startY)) {
                        dragging = true
                        parent.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            return dragging
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!canSwipe) return super.onTouchEvent(event)
            if (!dragging && event.actionMasked == MotionEvent.ACTION_MOVE) onInterceptTouchEvent(event)
            if (!dragging) return super.onTouchEvent(event) || event.actionMasked == MotionEvent.ACTION_DOWN
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> translationX = event.rawX - startX
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    isPressed = false
                    dragging = false
                    parent.requestDisallowInterceptTouchEvent(false)
                    val remove = event.actionMasked == MotionEvent.ACTION_UP && abs(event.rawX - startX) > 70 * resources.displayMetrics.density
                    if (remove) dismiss()
                    if (AppMotion.reducedMotion(context)) translationX = 0f
                    else animate().translationX(0f).setInterpolator(MotionTokens.Underdamped).setDuration(220).start()
                }
            }
            return true
        }
    }
}
