package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.google.android.material.button.MaterialButton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Clock, popup, system feedback and media share one centered, clipped shell. */
internal class DesktopLiveIsland(
    private val activity: Activity,
    private val clock: NyxuriBarClock,
    private val lanePill: Boolean,
    private val openNotificationCenter: (View) -> Unit,
) {
    private sealed interface PageRef {
        data class Notice(val key: String) : PageRef
        data object Media : PageRef
        data object Recording : PageRef
    }

    private val handler = Handler(Looper.getMainLooper())
    private val root = FrameLayout(activity)
    val view: View = root
    private val shell = FrameLayout(activity)
    private val touchHost = FrameLayout(activity)
    private val pill = LinearLayout(activity)
    private val pageHost = FrameLayout(activity)
    private val idleFace = FrameLayout(activity)
    private var leaving: View? = null
    private var leavingKey: Any? = null
    private var faceKey: Any? = null
    private val signals = NyxuriIslandSignals(activity, handler) { render() }
    private var activeWidth = 0
    private var lastWheel = -200L
    private var noticeClock: TextView? = null
    private var levelValue: TextView? = null
    private var mediaWidth = 0
    private var recording: DesktopCapturePanel.RecordingStatus? = null
    private var recordingTime: TextView? = null
    private val notificationExpired = Runnable { render() }
    private val mediaBadge = compactIconButton(
        R.drawable.ic_music_note_24, activity.desktopText("媒体"),
    ) { focusMedia() }
    private val recordingBadge = compactIconButton(
        R.drawable.ic_desktop_file_video_24, activity.desktopText("录制"),
    ) {
        forceIdle = false
        manualPage = PageRef.Recording
        render()
    }
    private val nextPageButton = compactIconButton(
        R.drawable.ic_chevron_right_24,
        activity.getString(R.string.live_island_next_item),
    ) { navigatePage(1) }
    private var inlineIcon: ImageView? = null
    private var inlinePlayButton: MaterialButton? = null
    private var inlinePreviousButton: MaterialButton? = null
    private var inlineNextButton: MaterialButton? = null

    private val appIconCache = mutableMapOf<String, Drawable>()
    private val notificationIconCache = mutableMapOf<String, Drawable.ConstantState>()
    private val appLabelCache = mutableMapOf<String, String>()
    private val listenerComponent by lazy {
        ComponentName(activity, DesktopNotificationListenerService::class.java)
    }
    private val mediaSessionManager by lazy {
        activity.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    }
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop

    private var pages: List<DesktopNotificationRepository.Entry> = emptyList()
    private var currentNotificationKey: String? = null
    private var lastSeenRevision = Long.MIN_VALUE
    private var holdUntilMs = 0L
    private var mediaController: MediaController? = null
    private var suppressedMediaToken: String? = null

    private var forceIdle = false
    private var displayedPage: PageRef? = null
    private var manualPage: PageRef? = null
    private var inlineSignature = ""

    private var disposed = false
    private var activeSessionsListenerRegistered = false

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMoved = false
    private var draggedPage: View? = null
    private var longPressFired = false

    private val longPressRunnable = Runnable {
        if (!touchMoved && !disposed) {
            longPressFired = true
            touchHost.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            openLongPressAction()
        }
    }

    private val activeSessionsListener = object : MediaSessionManager.OnActiveSessionsChangedListener {
        override fun onActiveSessionsChanged(controllers: List<MediaController>?) {
            if (disposed) return
            val current = controllers.orEmpty()
            handler.post {
                if (!disposed) applyActiveSessions(current)
            }
        }
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (!disposed) render()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (!disposed) {
                inlineSignature = ""
                render()
            }
        }

        override fun onSessionDestroyed() {
            if (!disposed) {
                unregisterMediaCallback()
                mediaController = null
                inlineSignature = ""
                render()
            }
        }
    }

    init {
        buildCollapsedView()
        signals.start()
    }

    /**
     * 更新通知快照。允许每秒调用；相同 key/revision 不会重播入场动画。
     * [allowed] 沿用桌面现有的通知 allowlist/block 策略。
     */
    fun update(
        notifications: List<DesktopNotificationRepository.Entry>,
        allowed: (DesktopNotificationRepository.Entry) -> Boolean,
    ) {
        if (disposed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { update(notifications, allowed) }
            return
        }

        pages = buildPages(notifications, allowed)

        val now = System.currentTimeMillis()
        val newest = pages.maxWithOrNull(
            compareBy<DesktopNotificationRepository.Entry> { it.updatedAtMs }.thenBy { it.revision },
        )
        if (newest != null && newest.revision > lastSeenRevision) {
            lastSeenRevision = newest.revision
            if (now - newest.updatedAtMs in 0L..NOTIFICATION_FRESH_MS) {
                currentNotificationKey = newest.key
                holdUntilMs = SystemClock.uptimeMillis() + NOTIFICATION_HOLD_MS
                handler.removeCallbacks(notificationExpired)
                handler.postDelayed(notificationExpired, NOTIFICATION_HOLD_MS)
            }
        }

        pruneNotificationIcons()
        ensureActiveSessionsListener()
        if (mediaController == null) refreshMediaController()
        render()
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        AppMotion.cancel(pageHost)
        handler.removeCallbacksAndMessages(null)
        if (activeSessionsListenerRegistered) {
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener) }
            activeSessionsListenerRegistered = false
        }
        unregisterMediaCallback()
        notificationIconCache.clear()
        appIconCache.clear()
        appLabelCache.clear()
        signals.dispose()
        root.visibility = View.GONE
    }

    fun refreshLevels() = signals.refreshVolume()

    fun showBrightness(raw: Int) = signals.brightnessChanged(raw)

    fun preferredWidth(idle: Int): Int {
        val badges = (if (mediaBadge.visibility == View.VISIBLE) 1 else 0) +
            (if (recordingBadge.visibility == View.VISIBLE) 1 else 0)
        val content = if (activeWidth > 0) activeWidth else idle + dp(24) * badges
        return content + if (lanePill) dp(8) else 0
    }

    private fun buildPages(
        values: List<DesktopNotificationRepository.Entry>,
        permitted: (DesktopNotificationRepository.Entry) -> Boolean,
    ): List<DesktopNotificationRepository.Entry> {
        val now = System.currentTimeMillis()
        val allowed = values.filter { entry ->
            !entry.isMediaNotification &&
                now - entry.updatedAtMs in 0L..NOTIFICATION_PAGE_WINDOW_MS &&
                permitted(entry)
        }.sortedByDescending { it.revision }

        val grouped = mutableListOf<DesktopNotificationRepository.Entry>()
        allowed.forEach { entry ->
            val groupKey = entry.groupKey?.takeIf(String::isNotBlank)
            if (groupKey == null) {
                grouped.add(entry)
                return@forEach
            }
            val existingIndex = grouped.indexOfFirst { it.groupKey == groupKey }
            when {
                existingIndex < 0 -> grouped.add(entry)
                grouped[existingIndex].isGroupSummary && !entry.isGroupSummary -> grouped[existingIndex] = entry
            }
        }
        return grouped.sortedByDescending { it.revision }
    }

    private fun buildCollapsedView() {
        root.tag = "topbar-center-pill"
        val height = dp(if (lanePill) 28 else 32)
        val fill = if (lanePill) Color.TRANSPARENT else Material3Tokens.SurfaceContainerHigh
        shell.background = DesktopCapsuleControls.capsuleDrawable(fill, height)
        shell.clipToOutline = true
        root.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER).apply {
            if (lanePill) setMargins(dp(4), 0, dp(4), 0)
        })
        idleFace.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER))
        val badges = LinearLayout(activity).apply {
            addView(mediaBadge)
            addView(recordingBadge)
        }
        idleFace.addView(badges, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(10)
        })
        mediaBadge.visibility = View.GONE
        recordingBadge.visibility = View.GONE
        root.setOnGenericMotionListener { _, event ->
            when {
                event.actionMasked == MotionEvent.ACTION_SCROLL -> {
                    val dy = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                    if (dy != 0f && event.eventTime - lastWheel >= 200L) {
                        lastWheel = event.eventTime
                        cycleFace(if (dy > 0f) 1 else -1)
                    }
                    dy != 0f
                }
                event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                    event.actionButton == MotionEvent.BUTTON_TERTIARY -> {
                    if (!forcedFace()) returnToClock()
                    true
                }
                else -> false
            }
        }
        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.background = DesktopCapsuleControls.capsuleRipple(activity, Color.TRANSPARENT, height)
        pill.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        pageHost.addView(idleFace)
        touchHost.setOnClickListener { root.performClick() }
        touchHost.setOnContextClickListener {
            if (displayedPage !is PageRef.Notice) false else {
                dismissCurrentActivity()
                true
            }
        }
        touchHost.setOnLongClickListener {
            openLongPressAction()
            true
        }
        touchHost.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || pageRefs().size <= 1) {
                false
            } else {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> { navigatePage(-1); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { navigatePage(1); true }
                    else -> false
                }
            }
        }
        touchHost.setOnTouchListener { target, event -> activeWidth > 0 && handlePillTouch(target, event) }
        setActivityControls(false)
        touchHost.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateInlineControls() }

        pageHost.clipChildren = true
        pageHost.clipToPadding = true
        pill.addView(pageHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        nextPageButton.visibility = View.GONE
        pill.addView(nextPageButton, LinearLayout.LayoutParams(dp(24), dp(24)))
        touchHost.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER))
        shell.addView(touchHost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.CENTER))
    }

    private fun showSignal(face: NyxuriIslandSignals.Face, battery: Boolean) {
        val key = "signal:$battery:${face.icon}:${face.label}"
        val value = "${face.percent}%"
        if (inlineSignature != key) {
            clearInlineReferences()
            val tint = if (face.warning) Material3Tokens.Error else Material3Tokens.Primary
            val row = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(10), 0)
                contentDescription = face.label
            }
            row.addView(ImageView(activity).apply {
                setImageResource(face.icon)
                imageTintList = ColorStateList.valueOf(Material3Tokens.OnPrimary)
                background = DesktopCapsuleControls.capsuleDrawable(tint, dp(28))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            row.addView(TextView(activity).apply {
                if (battery) text = face.label
                textSize = 12f
                setTextColor(tint)
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(6), 0, dp(6), 0)
            })
            levelValue = TextView(activity).apply {
                DesktopTypography.bind(this, DesktopFontRole.Numeric, 600)
                textSize = if (battery) 13f else 16f
                setTextColor(if (battery) tint else Material3Tokens.OnSurface)
                row.addView(this)
            }
            displayedPage = null
            inlineSignature = key
            nextPageButton.visibility = View.GONE
            installFace(row, dp(if (battery) 170 else 132), key, 1)
        }
        levelValue?.text = value
        touchHost.contentDescription = "${face.label} $value"
    }

    fun updateRecording(status: DesktopCapturePanel.RecordingStatus?) {
        if (recording === status) return
        recording = status
        render()
    }

    private fun updateRecordingTime() {
        val session = recording ?: return
        val elapsed = (SystemClock.elapsedRealtime() - session.startedAt) / 1000
        val time = android.text.format.DateUtils.formatElapsedTime(elapsed)
        recordingTime?.text = time
        touchHost.contentDescription = activity.desktopText("录制") + " " + time
    }

    private fun buildRecording(): View {
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(10), 0)
        }
        row.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_desktop_file_video_24)
            imageTintList = ColorStateList.valueOf(Material3Tokens.Error)
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        recordingTime = TextView(activity).apply {
            DesktopTypography.bind(this, DesktopFontRole.Numeric, 600)
            setTextColor(Material3Tokens.OnSurface)
            textSize = 14f
            setSingleLine()
            row.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            })
        }
        updateRecordingTime()
        row.addView(compactIconButton(R.drawable.ic_stop_24, activity.getString(R.string.desktop_capture_stop)) {
            recording?.stop?.invoke()
        }.apply { iconSize = dp(24) })
        return row
    }

    private fun buildInlinePage(ref: PageRef): View {
        if (ref == PageRef.Recording) return buildRecording()
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        inlineIcon = icon
        val title = TextView(activity).apply {
            textSize = 12f
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val subtitle = TextView(activity).apply {
            textSize = 11f
            setTextColor(Material3Tokens.OnSurfaceVariant)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val labels = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title)
            addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = -dp(2) })
        }
        val notice = ref is PageRef.Notice
        row.setPadding(dp(4), 0, dp(if (notice) 10 else 4), 0)
        row.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
        row.addView(
            labels,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(if (notice) 14 else 6)
                marginEnd = dp(if (notice) 8 else 3)
            },
        )
        if (ref is PageRef.Notice) {
            val entry = pages.first { it.key == ref.key }
            icon.setImageDrawable(notificationIcon(entry))
            icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            icon.contentDescription = entry.appLabel
            icon.setOnClickListener { openCurrentPage() }
            val headline = entry.title.trim().ifEmpty { entry.appLabel }.replace('\n', ' ')
            title.text = headline
            val detail = entry.bigText.ifBlank { entry.text }.trim().replace('\n', ' ')
            subtitle.text = detail
            subtitle.alpha = 0.7f
            subtitle.setTextColor(Material3Tokens.OnSurface)
            subtitle.visibility = if (detail.isBlank() || detail == headline) View.GONE else View.VISIBLE
            noticeClock = TextView(activity).apply {
                textSize = 12f
                includeFontPadding = false
                setSingleLine()
                setTextColor(Material3Tokens.OnSurface)
                alpha = 0.8f
                text = DesktopClockFormat.time(activity, System.currentTimeMillis())
                row.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.TOP
                    topMargin = dp(8)
                })
            }
            touchHost.contentDescription = activity.getString(
                R.string.live_island_a11y_notification,
                entry.appLabel,
                entry.title,
            )
        } else {
            val controller = requireNotNull(mediaController)
            val metadata = controller.metadata
            icon.setImageDrawable(mediaArtwork(controller))
            title.text = mediaTitle(controller)
            val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf(String::isNotBlank)
            val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)?.takeIf(String::isNotBlank)
            subtitle.text = buildString {
                append(artist ?: appLabel(controller.packageName))
                if (artist != null && album != null) append(" · ").append(album)
            }
            touchHost.contentDescription = activity.getString(R.string.live_island_a11y_media, title.text)
            val buttons = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val previous = compactIconButton(
                R.drawable.ic_skip_previous_24,
                activity.getString(R.string.live_island_previous),
            ) { previousDashMedia() }
            inlinePreviousButton = previous
            buttons.addView(previous)
            val play = compactIconButton(
                R.drawable.ic_play_arrow_24,
                activity.getString(R.string.live_island_play),
            ) { toggleDashMedia() }
            inlinePlayButton = play
            buttons.addView(play)
            val next = compactIconButton(
                R.drawable.ic_skip_next_24,
                activity.getString(R.string.live_island_next),
            ) { nextDashMedia() }
            inlineNextButton = next
            buttons.addView(next)
            row.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24)))
            val textSpan = max(title.paint.measureText(title.text.toString()), subtitle.paint.measureText(subtitle.text.toString()))
            mediaWidth = (textSpan.toInt() + dp(109)).coerceIn(dp(180), dp(380))
            updateInlinePlayButton()
        }
        return row
    }

    private fun updateInlineControls() {
        val width = touchHost.width
        if (width == 0 || displayedPage == null || displayedPage == PageRef.Recording) return
        nextPageButton.visibility = if (pageRefs().size > 1 && width >= dp(130)) View.VISIBLE else View.GONE
        val canShowSkip = width >= dp(196)
        inlinePreviousButton?.visibility = if (canShowSkip) View.VISIBLE else View.GONE
        inlineNextButton?.visibility = if (canShowSkip) View.VISIBLE else View.GONE
        inlinePlayButton?.visibility = if (width >= dp(64)) View.VISIBLE else View.GONE
        inlineIcon?.visibility = if (inlinePlayButton != null && width < dp(90)) View.GONE else View.VISIBLE
    }

    private fun updateInlinePlayButton() {
        val playing = isPlaying(mediaController?.playbackState)
        inlinePlayButton?.apply {
            icon = ContextCompat.getDrawable(
                activity,
                if (playing) R.drawable.ic_pause_24 else R.drawable.ic_play_arrow_24,
            )
            contentDescription = activity.getString(
                if (playing) R.string.live_island_pause else R.string.live_island_play,
            )
        }
    }

    private fun compactIconButton(iconRes: Int, description: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(activity).apply {
            text = ""
            icon = ContextCompat.getDrawable(activity, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurface)
            iconSize = dp(15)
            iconPadding = 0
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            setPadding(0, 0, 0, 0)
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            shapeAppearanceModel = shapeAppearanceModel.withCornerSize(com.google.android.material.shape.RelativeCornerSize(0.5f))
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun handlePillTouch(target: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY) ||
                    event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) return false
                touchDownX = event.x
                touchDownY = event.y
                touchMoved = false
                longPressFired = false
                target.isPressed = true
                pill.isPressed = true
                handler.removeCallbacks(longPressRunnable)
                handler.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                if (!AppMotion.reducedMotion(activity)) {
                    AppMotion.cancel(target)
                    target.animate()
                        .scaleX(MotionTokens.PressScale)
                        .scaleY(MotionTokens.PressScale)
                        .setDuration(MotionTokens.PressMs)
                        .setInterpolator(MotionTokens.EaseOut)
                        .start()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    touchMoved = true
                    handler.removeCallbacks(longPressRunnable)
                }
                if (touchMoved && abs(dx) > abs(dy) * 1.15f && displayedPage != null &&
                    leaving == null && pageRefs().size > 1 && !AppMotion.reducedMotion(activity)) {
                    val page = pageHost.getChildAt(0)
                    if (draggedPage == null) {
                        page.animate().cancel()
                        draggedPage = page
                    }
                    val limit = pageHost.width * 0.45f
                    page.translationX = dx.coerceIn(-limit, limit)
                } else if (touchMoved && abs(dy) > abs(dx)) {
                    target.translationY = if (dy >= 0f) {
                        min(dy * 0.28f, dp(14).toFloat())
                    } else {
                        max(dy * 0.16f, -dp(7).toFloat())
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                target.isPressed = false
                pill.isPressed = false
                handler.removeCallbacks(longPressRunnable)
                val dx = event.x - touchDownX
                val dy = event.y - touchDownY
                resetPillTransforms()
                if (touchMoved && abs(dx) > dp(24) && abs(dx) > abs(dy) * 1.15f) {
                    navigatePage(if (dx < 0f) 1 else -1)
                } else if (touchMoved && abs(dy) > dp(24) && abs(dy) > abs(dx) * 1.15f) {
                    if (dy > 0f) openLongPressAction() else dismissCurrentActivity()
                } else if (!touchMoved && !longPressFired) {
                    target.performClick()
                }
                restoreDraggedPage()
            }

            MotionEvent.ACTION_CANCEL -> {
                target.isPressed = false
                pill.isPressed = false
                handler.removeCallbacks(longPressRunnable)
                resetPillTransforms()
                restoreDraggedPage()
            }
        }
        return true
    }

    private fun restoreDraggedPage() {
        val page = draggedPage ?: return
        draggedPage = null
        page.animate().translationX(0f).setDuration(MotionTokens.StateMs)
            .setInterpolator(MotionTokens.Underdamped).start()
    }

    private fun resetPillTransforms() {
        if (AppMotion.reducedMotion(activity)) {
            touchHost.translationY = 0f
            touchHost.scaleX = 1f
            touchHost.scaleY = 1f
            return
        }
        touchHost.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(MotionTokens.PressMs)
            .setInterpolator(MotionTokens.EaseOut)
            .start()
    }

    private fun dismissCurrentActivity() {
        when (displayedPage) {
            is PageRef.Notice -> holdUntilMs = 0L
            PageRef.Media -> mediaController?.let { suppressedMediaToken = mediaToken(it) }
            PageRef.Recording -> forceIdle = true
            null -> return
        }
        manualPage = null
        render()
    }

    private fun forcedFace(): Boolean = isNoticeActive() || signals.battery != null || signals.level != null

    private fun isNoticeActive() = SystemClock.uptimeMillis() < holdUntilMs &&
        pages.any { it.key == currentNotificationKey }

    internal fun hasBarMedia() = pageExists(PageRef.Media)

    internal fun showBarMedia() {
        if (hasBarMedia()) focusMedia()
    }

    private fun focusMedia() {
        forceIdle = false
        manualPage = PageRef.Media
        render()
    }

    private fun returnToClock() {
        manualPage = null
        forceIdle = true
        render()
    }

    private fun cycleFace(step: Int) {
        if (forcedFace()) {
            forceIdle = !forceIdle
            return
        }
        val faces = mutableListOf<PageRef?>(null)
        if (pageExists(PageRef.Media)) faces.add(PageRef.Media)
        if (recording != null) faces.add(PageRef.Recording)
        val index = faces.indexOf(displayedPage).coerceAtLeast(0)
        manualPage = faces[(index + step + faces.size) % faces.size]
        forceIdle = manualPage == null
        render(step)
    }

    private fun render(direction: Int? = null) {
        if (disposed) return
        val pinned = manualPage?.takeIf { pageExists(it) }
        if (pinned == null) manualPage = null
        val notice = isNoticeActive()
        val signal = signals.battery ?: signals.level
        if (!notice && signal != null) {
            showSignal(signal, signals.battery != null)
            return
        }
        val ref = when {
            notice -> PageRef.Notice(requireNotNull(currentNotificationKey))
            forceIdle -> null
            else -> pinned ?: if (recording != null) PageRef.Recording else null
        }
        if (ref == null) {
            mediaBadge.visibility = if (pageExists(PageRef.Media)) View.VISIBLE else View.GONE
            recordingBadge.visibility = if (recording != null) View.VISIBLE else View.GONE
            if (activeWidth == 0) return
            displayedPage = null
            inlineSignature = ""
            clearInlineReferences()
            touchHost.contentDescription = null
            installFace(idleFace, 0, null, direction ?: -1)
            return
        }
        val signature = when (ref) {
            is PageRef.Notice -> "n:${ref.key}:${pages.first { it.key == ref.key }.revision}"
            PageRef.Media -> "m:" + mediaToken(requireNotNull(mediaController))
            PageRef.Recording -> "record:${recording?.startedAt}"
        }
        if (displayedPage == ref && inlineSignature == signature) {
            if (ref == PageRef.Recording) updateRecordingTime()
            else if (ref == PageRef.Media) updateInlinePlayButton()
            else noticeClock?.let { label ->
                val text = DesktopClockFormat.time(activity, System.currentTimeMillis())
                if (label.text != text) label.text = text
            }
            updateInlineControls()
            return
        }
        clearInlineReferences()
        val page = buildInlinePage(ref)
        displayedPage = ref
        inlineSignature = signature
        val width = when (ref) {
            is PageRef.Notice -> dp(220)
            PageRef.Media -> mediaWidth
            PageRef.Recording -> dp(176)
        }
        installFace(page, width, ref, direction ?: 1)
        updateInlineControls()
    }

    private fun setActivityControls(active: Boolean) {
        touchHost.isClickable = active
        touchHost.isLongClickable = active
        touchHost.isContextClickable = active
        touchHost.isFocusable = active
    }

    private fun installFace(page: View, width: Int, key: Any?, direction: Int) {
        setActivityControls(width > 0)
        if (pageHost.hasFocus()) (if (width > 0) touchHost else clock).requestFocus()
        nextPageButton.visibility = View.GONE
        activeWidth = width
        root.requestLayout()
        val old = pageHost.getChildAt(0)
        val previousKey = faceKey
        faceKey = key
        val returning = leaving?.takeIf { leavingKey == key }
        val incomingAlpha = returning?.alpha ?: 0f
        val travel = pageHost.width.toFloat() * direction
        val incomingX = returning?.translationX ?: (travel + if (old === draggedPage) old.translationX else 0f)
        val outgoingAlpha = old.alpha
        val outgoingX = old.translationX
        draggedPage = null
        old.animate().cancel()
        AppMotion.cancel(pageHost)
        val animate = key != previousKey && pageHost.isLaidOut && !AppMotion.reducedMotion(activity)
        // Keep the departing view drawable but remove it from hit testing and accessibility.
        if (animate) pageHost.startViewTransition(old)
        pageHost.removeView(old)
        pageHost.addView(page)
        if (!animate) {
            page.alpha = 1f
            page.translationX = 0f
            return
        }
        leaving = old
        leavingKey = previousKey
        page.alpha = incomingAlpha
        page.translationX = incomingX
        val row = if (returning == null) page as? LinearLayout else null
        val rise = dp(8).toFloat()
        fun enterComponents(t: Float) {
            if (row == null) return
            for (index in 0 until row.childCount) {
                val child = row.getChildAt(index)
                val progress = ((t - 0.12f - index * 0.09f) / 0.6f).coerceIn(0f, 1f)
                val remaining = 1f - MotionTokens.Underdamped.getInterpolation(progress)
                child.translationY = rise * remaining
                child.scaleX = 1f - 0.16f * remaining
                child.scaleY = child.scaleX
                child.alpha = MotionTokens.DmsStandard.getInterpolation(progress)
            }
        }
        enterComponents(0f)
        AppMotion.start(pageHost, ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 400L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                val slide = MotionTokens.Underdamped.getInterpolation(t * (0.65f + 0.35f * t))
                val fade = slide.coerceAtMost(1f)
                old.alpha = outgoingAlpha * (1f - fade)
                old.translationX = outgoingX + (-travel - outgoingX) * slide
                page.alpha = incomingAlpha + (1f - incomingAlpha) * fade
                page.translationX = incomingX * (1f - slide)
                enterComponents(t)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pageHost.endViewTransition(old)
                    leaving = null
                    leavingKey = null
                    page.alpha = 1f
                    page.translationX = 0f
                    enterComponents(1f)
                }
            })
        })
    }

    private fun clearInlineReferences() {
        noticeClock = null
        recordingTime = null
        levelValue = null
        inlineIcon = null
        inlinePreviousButton = null
        inlineNextButton = null
        inlinePlayButton = null
    }

    private fun pageRefs(): List<PageRef> {
        val refs = pages.mapTo(mutableListOf<PageRef>()) { PageRef.Notice(it.key) }
        if (mediaController?.let {
                isDisplayableMedia(it) && suppressedMediaToken != mediaToken(it)
            } == true
        ) refs.add(PageRef.Media)
        if (recording != null) refs.add(PageRef.Recording)
        return refs
    }

    private fun pageExists(ref: PageRef): Boolean = when (ref) {
        PageRef.Recording -> recording != null
        is PageRef.Notice -> pages.any { it.key == ref.key }
        PageRef.Media -> mediaController?.let {
            isDisplayableMedia(it) && suppressedMediaToken != mediaToken(it)
        } == true
    }

    private fun navigatePage(direction: Int) {
        val refs = pageRefs()
        if (refs.size <= 1) return
        val index = refs.indexOf(displayedPage)
        if (index < 0) return
        holdUntilMs = 0L
        forceIdle = false
        manualPage = refs[(index + direction + refs.size) % refs.size]
        render(direction)
    }

    private fun openLongPressAction() {
        if (displayedPage is PageRef.Notice) {
            openNotificationCenter(pill)
        } else {
            openCurrentPage()
        }
    }

    private fun openCurrentPage() {
        val intent = when (val ref = displayedPage) {
            is PageRef.Notice -> pages.firstOrNull { it.key == ref.key }?.contentIntent
            PageRef.Media -> mediaController?.sessionActivity
            PageRef.Recording -> {
                returnToClock()
                return
            }
            null -> null
        }
        if (intent == null) openNotificationCenter(pill) else sendOrReport(intent)
    }

    private fun refreshMediaSoon() {
        handler.postDelayed({
            if (!disposed) {
                refreshMediaController()
                render()
            }
        }, 140L)
    }

    internal fun dashMedia(): DmsDashMedia? {
        val controller = mediaController?.takeIf { isDisplayableMedia(it) } ?: return null
        val metadata = controller.metadata
        val actions = controller.playbackState?.actions ?: 0L
        val duration = max(0L, metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
        val artwork = mediaArtwork(controller).let { source ->
            source.constantState?.newDrawable(activity.resources)?.mutate() ?: source.mutate()
        }
        return DmsDashMedia(
            title = mediaTitle(controller),
            artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            isPlaying = isPlaying(controller.playbackState),
            positionMs = playbackPosition(controller, duration),
            durationMs = duration,
            canSeek = duration > 0L && (actions and PlaybackState.ACTION_SEEK_TO) != 0L,
            canSkipPrevious = (actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L,
            canSkipNext = (actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L,
            artwork = artwork,
        )
    }

    internal fun toggleDashMedia() {
        val controller = mediaController ?: return
        val actions = controller.playbackState?.actions ?: 0L
        if (isPlaying(controller.playbackState)) {
            if ((actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) {
                controller.transportControls.pause()
            }
        } else if ((actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L) {
            controller.transportControls.play()
        }
        refreshMediaSoon()
    }

    internal fun previousDashMedia() {
        val controller = mediaController ?: return
        val actions = controller.playbackState?.actions ?: 0L
        if ((actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L) {
            controller.transportControls.skipToPrevious()
        }
        refreshMediaSoon()
    }

    internal fun nextDashMedia() {
        val controller = mediaController ?: return
        val actions = controller.playbackState?.actions ?: 0L
        if ((actions and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L) {
            controller.transportControls.skipToNext()
        }
        refreshMediaSoon()
    }

    internal fun seekDashMedia(positionMs: Long) {
        val controller = mediaController ?: return
        val metadata = controller.metadata
        val actions = controller.playbackState?.actions ?: 0L
        val duration = max(0L, metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
        if (duration == 0L || (actions and PlaybackState.ACTION_SEEK_TO) == 0L) return
        controller.transportControls.seekTo(positionMs.coerceIn(0L, duration))
        refreshMediaSoon()
    }

    private fun ensureActiveSessionsListener() {
        if (activeSessionsListenerRegistered || disposed) return
        if (activity.packageName !in NotificationManagerCompat.getEnabledListenerPackages(activity)) return
        val manager = mediaSessionManager ?: return
        val added = runCatching {
            manager.addOnActiveSessionsChangedListener(activeSessionsListener, listenerComponent, handler)
        }.isSuccess
        if (!added) return
        activeSessionsListenerRegistered = true
    }

    private fun applyActiveSessions(controllers: List<MediaController>) {
        setMediaController(chooseMediaController(controllers))
        render()
    }

    private fun refreshMediaController() {
        setMediaController(activeMediaController())
    }

    private fun setMediaController(next: MediaController?) {
        val current = mediaController
        if (next != null && current != null && next.sessionToken == current.sessionToken) {
            return
        }
        if (next == null && current == null) return
        if (current != null) unregisterMediaCallback()
        mediaController = next
        next?.let { controller ->
            runCatching { controller.registerCallback(mediaCallback, handler) }
        }
        inlineSignature = ""
    }

    private fun unregisterMediaCallback() {
        mediaController?.let { controller ->
            runCatching { controller.unregisterCallback(mediaCallback) }
        }
    }

    private fun activeMediaController(): MediaController? {
        val manager = mediaSessionManager ?: return null
        if (activity.packageName !in NotificationManagerCompat.getEnabledListenerPackages(activity)) return null
        val controllers = runCatching { manager.getActiveSessions(listenerComponent) }.getOrDefault(emptyList())
        return chooseMediaController(controllers)
    }

    private fun chooseMediaController(controllers: List<MediaController>): MediaController? {
        return controllers.firstOrNull { isPlaying(it.playbackState) }
            ?: controllers.firstOrNull { isDisplayableMedia(it) }
    }

    private fun isDisplayableMedia(controller: MediaController): Boolean {
        val state = controller.playbackState?.state ?: PlaybackState.STATE_NONE
        return controller.metadata != null &&
            state != PlaybackState.STATE_NONE &&
            state != PlaybackState.STATE_STOPPED
    }

    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        -> true

        else -> false
    }

    private fun playbackPosition(controller: MediaController, duration: Long): Long {
        val state = controller.playbackState ?: return 0L
        var position = state.position
        if (isPlaying(state) && state.lastPositionUpdateTime > 0L) {
            val elapsed = (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
            position += (elapsed * state.playbackSpeed).toLong()
        }
        val maxPosition = if (duration > 0L) duration else Long.MAX_VALUE
        return position.coerceIn(0L, maxPosition)
    }

    private fun mediaToken(controller: MediaController): String {
        val metadata = controller.metadata
        return "${controller.packageName}:" +
            "${metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)}:" +
            "${metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)}:" +
            "${metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)}:" +
            "${metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)}"
    }

    private fun mediaTitle(controller: MediaController): String {
        val metadata = controller.metadata
        return metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?.takeIf(String::isNotBlank)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf(String::isNotBlank)
            ?: appLabel(controller.packageName)
    }

    private fun mediaArtwork(controller: MediaController): Drawable {
        val metadata = controller.metadata
        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bitmap != null) {
            val drawable = RoundedBitmapDrawableFactory.create(activity.resources, bitmap)
            drawable.isCircular = true
            drawable.setAntiAlias(true)
            return drawable
        }
        return applicationIcon(controller.packageName, R.drawable.ic_music_note_24)
    }

    private fun notificationIcon(entry: DesktopNotificationRepository.Entry): Drawable {
        val icon = entry.largeIcon
        if (icon != null) {
            val key = notificationIconKey(entry)
            notificationIconCache[key]?.let { state ->
                state.newDrawable(activity.resources)?.mutate()?.let { return it }
            }
            val loaded = runCatching { icon.loadDrawable(activity) }.getOrNull()
            if (loaded != null) {
                loaded.constantState?.let { notificationIconCache[key] = it }
                return loaded.mutate()
            }
        }
        return applicationIcon(entry.packageName, R.drawable.ic_notifications_24)
    }

    private fun notificationIconKey(entry: DesktopNotificationRepository.Entry): String =
        "${entry.key}:${entry.revision}"

    private fun pruneNotificationIcons() {
        val active = pages.mapTo(mutableSetOf<String>()) { notificationIconKey(it) }
        notificationIconCache.keys.retainAll(active)
    }

    private fun applicationIcon(packageName: String, fallbackRes: Int): Drawable {
        val cacheKey = "$packageName:$fallbackRes"
        val raw = appIconCache.getOrPut(cacheKey) {
            runCatching { activity.packageManager.getApplicationIcon(packageName) }.getOrNull()
                ?: ContextCompat.getDrawable(activity, fallbackRes)
                ?: ColorDrawable(Material3Tokens.OnSurface)
        }
        return MonochromeIconTint.appIcon(
            "pkg:$packageName",
            raw,
            Material3Tokens.OnSurface,
            resources = activity.resources,
        ) ?: raw
    }

    private fun appLabel(packageName: String): String = appLabelCache.getOrPut(packageName) {
        runCatching {
            val info = activity.packageManager.getApplicationInfo(packageName, 0)
            activity.packageManager.getApplicationLabel(info).toString().trim()
        }.getOrDefault(packageName).ifBlank { packageName }
    }

    private fun sendOrReport(intent: PendingIntent?): Boolean {
        if (intent == null) {
            DesktopFeedback.show(activity.window.decorView, R.string.live_island_action_unavailable)
            return false
        }
        val sent = runCatching { intent.send() }.isSuccess
        if (!sent) {
            DesktopFeedback.show(activity.window.decorView, R.string.live_island_open_failed)
        }
        return sent
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private companion object {
        const val NOTIFICATION_HOLD_MS = 5_000L
        const val NOTIFICATION_FRESH_MS = 15_000L
        const val NOTIFICATION_PAGE_WINDOW_MS = 2 * 60_000L
    }
}
