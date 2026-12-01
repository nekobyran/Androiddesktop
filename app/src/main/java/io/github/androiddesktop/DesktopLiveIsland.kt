package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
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
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.google.android.material.button.MaterialButton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 顶栏中央实时活动岛。
 *
 * 交互来源参考：
 * - https://github.com/bughunter11/Islandify（通知摘要、媒体 artwork 和控制）
 * - https://github.com/EvanKoe/expressive-cutout（Material 动效与实时活动分层）
 *
 * 本实现只使用项目已有的 NotificationListenerService + MediaSessionManager、allowlist 与
 * NotificationManagerCompat 监听授权，不新增权限或独立服务。调用方每秒调用 [update] 即可；
 * 内部通过 key/revision 保持视图稳定，只有内容真正切换时才重绘。
 */
class DesktopLiveIsland(
    private val activity: Activity,
    private val requestExpandedWidth: (Boolean) -> Unit,
    private val openNotificationCenter: (View) -> Unit,
) {
    private sealed interface PageRef {
        data class Notice(val key: String) : PageRef
        data object Media : PageRef
    }

    private val handler = Handler(Looper.getMainLooper())
    private val root = FrameLayout(activity)

    val view: View = root

    private val touchHost = FrameLayout(activity)
    private val pill = LinearLayout(activity)
    private val pageHost = FrameLayout(activity)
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

    private var allowPredicate: (DesktopNotificationRepository.Entry) -> Boolean = { true }
    private var pages: List<DesktopNotificationRepository.Entry> = emptyList()
    private var currentNotificationKey: String? = null
    private var lastSeenRevision = Long.MIN_VALUE
    private var holdUntilMs = 0L
    private var mediaController: MediaController? = null
    private var suppressedMediaToken: String? = null

    private var isVisible = false
    private var displayedPage: PageRef? = null
    private var manualPage: PageRef? = null
    private var inlineSignature = ""

    private var disposed = false
    private var activeSessionsListenerRegistered = false

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMoved = false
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

        allowPredicate = allowed
        pages = buildPages(notifications)

        val now = System.currentTimeMillis()
        val newest = pages.maxWithOrNull(
            compareBy<DesktopNotificationRepository.Entry> { it.updatedAtMs }.thenBy { it.revision },
        )
        if (newest != null && newest.revision > lastSeenRevision) {
            lastSeenRevision = newest.revision
            if (now - newest.updatedAtMs in 0L..NOTIFICATION_FRESH_MS) {
                currentNotificationKey = newest.key
                manualPage = null
                holdUntilMs = now + NOTIFICATION_HOLD_MS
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
        handler.removeCallbacksAndMessages(null)
        if (activeSessionsListenerRegistered) {
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener) }
            activeSessionsListenerRegistered = false
        }
        unregisterMediaCallback()
        notificationIconCache.clear()
        appIconCache.clear()
        appLabelCache.clear()
        AppMotion.cancel(pageHost)
        AppMotion.cancel(root)
        root.visibility = View.GONE
        isVisible = false
        requestExpandedWidth(false)
    }

    private fun buildPages(values: List<DesktopNotificationRepository.Entry>): List<DesktopNotificationRepository.Entry> {
        val now = System.currentTimeMillis()
        val allowed = values.filter { entry ->
            !entry.isMediaNotification &&
                now - entry.updatedAtMs in 0L..NOTIFICATION_PAGE_WINDOW_MS &&
                runCatching { allowPredicate(entry) }.getOrDefault(false)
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
        root.visibility = View.GONE
        root.clipChildren = true
        root.clipToPadding = false
        root.isFocusable = false

        pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.minimumWidth = dp(72)
        pill.minimumHeight = dp(28)
        pill.setPadding(dp(6), dp(2), dp(3), dp(2))
        pill.background = DesktopCapsuleControls.capsuleRipple(
            activity,
            Material3Tokens.SurfaceContainerHigh,
            dp(28),
        )
        pill.elevation = dp(Material3Tokens.ElevationLevel2Dp).toFloat()
        pill.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

        touchHost.minimumWidth = dp(72)
        touchHost.minimumHeight = dp(40)
        touchHost.clipChildren = true
        touchHost.isClickable = true
        touchHost.isFocusable = true
        touchHost.isLongClickable = true
        touchHost.setOnClickListener {
            if (pageRefs().size > 1) navigatePage(1) else openCurrentPage()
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
        touchHost.setOnTouchListener { target, event -> handlePillTouch(target, event) }
        touchHost.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateInlineControls() }

        pageHost.clipChildren = true
        pageHost.clipToPadding = true
        pill.addView(pageHost, LinearLayout.LayoutParams(0, dp(24), 1f))
        nextPageButton.visibility = View.GONE
        pill.addView(nextPageButton, LinearLayout.LayoutParams(dp(24), dp(24)))
        touchHost.addView(
            pill,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28), Gravity.CENTER),
        )
        root.addView(
            touchHost,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40), Gravity.CENTER),
        )
    }

    private fun buildInlinePage(ref: PageRef): View {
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
            textSize = 10.5f
            setTextColor(Material3Tokens.OnSurface)
            includeFontPadding = false
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val subtitle = TextView(activity).apply {
            textSize = 9f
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
            addView(subtitle)
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
        row.addView(
            labels,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(3)
            },
        )
        inlinePlayButton = null
        inlinePreviousButton = null
        inlineNextButton = null
        when (ref) {
            is PageRef.Notice -> {
                val entry = pages.first { it.key == ref.key }
                icon.setImageDrawable(notificationIcon(entry))
                val headline = entry.title.trim()
                title.text = if (headline.isBlank() || headline == entry.appLabel) {
                    entry.appLabel
                } else {
                    entry.appLabel + " · " + headline
                }
                val detail = entry.bigText.ifBlank { entry.text }.trim()
                subtitle.text = detail
                subtitle.visibility = if (detail.isBlank() || detail == headline) View.GONE else View.VISIBLE
                touchHost.contentDescription = activity.getString(
                    R.string.live_island_a11y_notification,
                    entry.appLabel,
                    entry.title,
                )
            }
            PageRef.Media -> {
                val controller = requireNotNull(mediaController)
                val metadata = controller.metadata
                icon.setImageDrawable(mediaArtwork(controller, compact = true))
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
                updateInlinePlayButton()
            }
        }
        return row
    }

    private fun updateInlineControls() {
        val width = touchHost.width
        if (width == 0) return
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
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            cornerRadius = dp(12)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            AppMotion.installPressFeedback(this)
            setOnClickListener { onClick() }
        }

    private fun handlePillTouch(target: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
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
                if (touchMoved && abs(dy) > abs(dx)) {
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
            }

            MotionEvent.ACTION_CANCEL -> {
                target.isPressed = false
                pill.isPressed = false
                handler.removeCallbacks(longPressRunnable)
                resetPillTransforms()
            }
        }
        return true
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
            null -> return
        }
        manualPage = null
        render()
    }

    private fun render(direction: Int = 1) {
        if (disposed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { render(direction) }
            return
        }

        val media = mediaController?.takeIf {
            isDisplayableMedia(it) && suppressedMediaToken != mediaToken(it)
        }
        val notification = pages.firstOrNull { it.key == currentNotificationKey }
        val pinned = manualPage?.takeIf { pageExists(it) }
        if (pinned == null) manualPage = null
        val ref = pinned ?: when {
            notification != null && System.currentTimeMillis() < holdUntilMs -> PageRef.Notice(notification.key)
            media != null -> PageRef.Media
            else -> null
        }
        if (ref == null) {
            hideIsland()
            return
        }

        showIsland()
        renderInlinePage(ref, direction)
    }

    private fun renderInlinePage(ref: PageRef, direction: Int) {
        updateInlineControls()
        val signature = when (ref) {
            is PageRef.Notice -> {
                val entry = pages.first { it.key == ref.key }
                "n:" + entry.key + ":" + entry.revision
            }
            PageRef.Media -> "m:" + mediaToken(requireNotNull(mediaController))
        }
        if (displayedPage == ref && inlineSignature == signature) {
            if (ref == PageRef.Media) updateInlinePlayButton()
            return
        }

        val changedPage = displayedPage != ref
        val newPage = buildInlinePage(ref)
        updateInlineControls()
        displayedPage = ref
        inlineSignature = signature
        if (changedPage) {
            swapInlinePage(newPage, direction)
        } else {
            AppMotion.cancel(pageHost)
            pageHost.removeAllViews()
            pageHost.addView(newPage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
    }

    private fun swapInlinePage(newPage: View, direction: Int) {
        AppMotion.cancel(pageHost)
        val oldPage = pageHost.getChildAt(0)
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        )
        if (oldPage == null || AppMotion.reducedMotion(activity)) {
            pageHost.removeAllViews()
            pageHost.addView(newPage, params)
            return
        }

        if (oldPage.hasFocus()) touchHost.requestFocus()
        deactivatePage(oldPage)
        val sign = if (direction >= 0) 1 else -1
        newPage.alpha = 0f
        newPage.translationX = dp(16).toFloat() * sign
        pageHost.addView(newPage, params)
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(oldPage, View.ALPHA, oldPage.alpha, 0f),
                ObjectAnimator.ofFloat(oldPage, View.TRANSLATION_X, oldPage.translationX, -dp(10).toFloat() * sign),
                ObjectAnimator.ofFloat(newPage, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(newPage, View.TRANSLATION_X, newPage.translationX, 0f),
            )
            duration = MotionTokens.PopoverMs
            interpolator = MotionTokens.EaseOut
            addListener(object : AnimatorListenerAdapter() {
                private var finished = false
                private fun finish(cancelled: Boolean) {
                    if (finished) return
                    finished = true
                    pageHost.removeView(oldPage)
                    if (!cancelled) {
                        newPage.alpha = 1f
                        newPage.translationX = 0f
                    }
                }
                override fun onAnimationEnd(animation: Animator) = finish(cancelled = false)
                override fun onAnimationCancel(animation: Animator) = finish(cancelled = true)
            })
        }
        AppMotion.start(pageHost, set)
    }

    private fun deactivatePage(view: View) {
        view.isClickable = false
        view.isLongClickable = false
        view.isFocusable = false
        view.isEnabled = false
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (view is ViewGroup) {
            view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            for (index in 0 until view.childCount) deactivatePage(view.getChildAt(index))
        }
    }

    private fun showIsland() {
        if (isVisible || disposed) return
        isVisible = true
        requestExpandedWidth(true)
        AppMotion.showTopBarIsland(null, root)
    }

    private fun hideIsland() {
        if (!isVisible) return
        isVisible = false
        inlineSignature = ""
        AppMotion.hideTopBarIsland(null, root) {
            if (!disposed && !isVisible) requestExpandedWidth(false)
        }
    }

    private fun pageRefs(): List<PageRef> {
        val refs = pages.mapTo(mutableListOf<PageRef>()) { PageRef.Notice(it.key) }
        if (mediaController?.let {
                isDisplayableMedia(it) && suppressedMediaToken != mediaToken(it)
            } == true
        ) refs.add(PageRef.Media)
        return refs
    }

    private fun pageExists(ref: PageRef): Boolean = when (ref) {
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
        val artwork = mediaArtwork(controller, compact = false).let { source ->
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

    private fun mediaArtwork(controller: MediaController, compact: Boolean, large: Boolean = false): Drawable {
        val metadata = controller.metadata
        val bitmap = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bitmap != null) {
            val drawable = RoundedBitmapDrawableFactory.create(activity.resources, bitmap)
            drawable.isCircular = false
            drawable.cornerRadius = if (large) dp(18).toFloat() else dp(if (compact) 7 else 10).toFloat()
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
            Toast.makeText(activity, R.string.live_island_action_unavailable, Toast.LENGTH_SHORT).show()
            return false
        }
        val sent = runCatching { intent.send() }.isSuccess
        if (!sent) {
            Toast.makeText(activity, R.string.live_island_open_failed, Toast.LENGTH_SHORT).show()
        }
        return sent
    }

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private companion object {
        const val NOTIFICATION_HOLD_MS = 5_500L
        const val NOTIFICATION_FRESH_MS = 15_000L
        const val NOTIFICATION_PAGE_WINDOW_MS = 2 * 60_000L
    }
}
