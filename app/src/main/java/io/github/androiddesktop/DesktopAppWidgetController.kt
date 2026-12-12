package io.github.androiddesktop

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.UserHandle
import android.os.UserManager
import android.text.TextUtils
import android.util.SizeF
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnPreDraw
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Platform AppWidget host. Transactions and persistent dp geometry belong to the Rust core. */
class DesktopAppWidgetController(
    private val activity: Activity,
    private val host: FrameLayout,
    private val dialogHost: DesktopMaterialDialogHost,
) {
    private data class Record(
        val id: Int, val provider: String, val userId: Int,
        val left: Int, val top: Int, val width: Int, val height: Int,
    ) {
        fun json() = JSONObject().put("id", id).put("provider", provider).put("userId", userId)
            .put("left", left).put("top", top).put("width", width).put("height", height)
    }
    private data class Pending(val widget: Record, val stage: String, val reconfigure: Boolean)
    private data class Snapshot(val widgets: List<Record>, val pending: Pending?)
    private data class Bounds(val width: Int, val height: Int)
    private data class Limits(val minWidth: Int, val minHeight: Int, val maxWidth: Int, val maxHeight: Int, val mode: Int)
    private data class Presentation(val record: Record, val info: AppWidgetProviderInfo?, val label: String, val limits: Limits)
    private data class ResultEvent(val request: Int, val result: Int)
    private data class Card(
        val root: MaterialCardView, val title: TextView, val hosted: AppWidgetHostView?,
        var record: Record, var optionsWidth: Int = -1, var optionsHeight: Int = -1,
    )

    private val app = activity.applicationContext
    private val manager = AppWidgetManager.getInstance(activity)
    private val widgetHost = object : AppWidgetHost(platformWidgetContext(), HOST_ID) {
        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo,
        ): AppWidgetHostView = AppWidgetHostView(platformWidgetContext())
    }
    private val main = Handler(Looper.getMainLooper())
    private val cards = linkedMapOf<Int, Card>()
    private val results = ArrayDeque<ResultEvent>()
    private var snapshot: Snapshot? = null
    private var presentations = emptyList<Presentation>()
    private var started = false
    private var resumed = false
    private var listening = false
    private var disposed = false
    private var operations = 0
    private var externalActivity = false
    private var automaticBlocked = false
    private var refreshRequested = false
    private var rebuildRequested = false
    private val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) onHostBoundsChanged()
    }

    init { host.addOnLayoutChangeListener(layoutListener) }

    fun restore() {
        perform(forceRebuild = true, change = { state ->
            val saved = decode(state)
            if (Build.VERSION.SDK_INT >= 26) {
                val retained = java.util.TreeSet<Int>()
                saved.widgets.forEach { retained.add(it.id) }
                saved.pending?.let { retained.add(it.widget.id) }
                widgetHost.appWidgetIds.filterNot(retained::contains).forEach(widgetHost::deleteAppWidgetId)
            }
            state
        })
    }

    fun onStart() {
        started = true
        if (!listening) { widgetHost.startListening(); listening = true }
        if (snapshot != null) render(false)
    }

    fun onStop() {
        resumed = false
        started = false
        if (listening) { widgetHost.stopListening(); listening = false }
    }

    fun onResume() {
        resumed = true
        automaticBlocked = false
        refreshRequested = true
        drain()
    }

    /** Reflows records for a new host viewport while preserving mounted HostViews. */
    fun onHostBoundsChanged() {
        refreshRequested = true
        drain()
    }

    fun onConfigurationChanged() {
        rebuildRequested = true
        onHostBoundsChanged()
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST_BIND && requestCode != REQUEST_CONFIGURE) return false
        // The durable pending id is authoritative; some providers return no Intent on success.
        results.addLast(ResultEvent(requestCode, resultCode))
        externalActivity = false
        automaticBlocked = false
        drain()
        return true
    }

    fun dispose() {
        disposed = true
        if (listening) { widgetHost.stopListening(); listening = false }
        host.removeOnLayoutChangeListener(layoutListener)
        cards.values.forEach { it.root.animate().cancel(); host.removeView(it.root) }
        cards.clear()
        // IO is shared by successive Activities. Already queued durable writes must finish.
    }

    fun showPicker() {
        if (snapshot == null) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_loading))
            if (operations == 0) restore()
            return
        }
        val current = snapshot ?: return
        if (current.pending != null) {
            dialogHost.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = activity.getString(R.string.app_widget_pending_title),
                message = activity.getString(R.string.app_widget_pending_message),
                items = listOf(
                    DesktopMaterialDialogItem(activity.getString(R.string.app_widget_pending_continue), onClick = {
                        externalActivity = false; automaticBlocked = false; drain()
                    }),
                    DesktopMaterialDialogItem(
                        activity.getString(R.string.app_widget_pending_cancel_add),
                        onClick = { cancelPending(activity.getString(R.string.app_widget_pending_cancelled)) },
                    ),
                ), preferredHeightDp = 240,
            ))
            return
        }
        if (operations != 0) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_loading))
            return
        }
        IO.execute {
            try {
                val profiles = app.getSystemService(UserManager::class.java).userProfiles
                val entries = profiles.flatMap { profile ->
                    val userId = profileId(profile)
                    manager.getInstalledProvidersForProfile(profile).filterNot { info ->
                        Build.VERSION.SDK_INT >= 28 && info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0
                    }.map { info ->
                        val existingIds = current.widgets
                            .filter { record ->
                                record.userId == userId &&
                                    ComponentName.unflattenFromString(record.provider) == info.provider
                            }
                            .map { it.id }
                        createDesktopAppWidgetPickerEntry(activity, info, userId, existingIds)
                    }
                }
                main.post {
                    if (!disposed) {
                        DesktopAppWidgetPicker(
                            activity = activity,
                            entries = entries,
                            onSelect = ::begin,
                            onReconfigure = ::reconfigure,
                        ).show(dialogHost)
                    }
                }
            } catch (error: Exception) {
                main.post {
                    if (!disposed) DesktopFeedback.show(host,
                        activity.getString(R.string.app_widget_list_error, error.message), true)
                }
            }
        }
    }

    private fun begin(entry: DesktopAppWidgetPickerEntry) {
        if (operations != 0) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_loading))
            return
        }
        if (snapshot?.pending != null) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_pending_exists))
            return
        }
        val width = maxOf(240, entry.minWidthDp)
        val height = maxOf(120, entry.minHeightDp) + HEADER_DP
        perform(change = { state ->
            check(decode(state).pending == null) { activity.getString(R.string.app_widget_pending_exists) }
            val id = widgetHost.allocateAppWidgetId()
            try {
                val record = Record(id, entry.provider.provider.flattenToString(), entry.userId, 24, 24, width, height)
                DesktopCoreNative.appWidgetsTransition(state, command("begin").put("widget", record.json()).toString())
            } catch (error: Exception) {
                widgetHost.deleteAppWidgetId(id)
                throw error
            }
        })
    }

    private fun reconfigure(id: Int) {
        if (operations != 0) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_loading))
            return
        }
        if (snapshot?.pending != null) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_pending_exists))
            return
        }
        val info = manager.getAppWidgetInfo(id)
        if (info == null) {
            DesktopFeedback.show(host, activity.getString(R.string.app_widget_provider_unavailable), true)
            return
        }
        if (!desktopAppWidgetSupportsReconfigure(info)) return
        transition(command("reconfigure", id))
    }

    private fun render(forceRebuild: Boolean) {
        val active = presentations.map { it.record.id }
        cards.keys.toList().filterNot(active::contains).forEach { id ->
            val card = cards.remove(id)!!
            card.root.animate().cancel()
            if (AppMotion.reducedMotion(activity)) host.removeView(card.root)
            else card.root.animate().alpha(0f).setDuration(150).withEndAction { host.removeView(card.root) }.start()
        }
        presentations.forEach { frame ->
            var card = cards[frame.record.id]
            if (card != null && (forceRebuild || (card.hosted == null) != (frame.info == null))) {
                card.root.animate().cancel()
                host.removeView(card.root)
                cards.remove(frame.record.id)
                card = null
            }
            val target = card ?: createCard(frame).also {
                cards[frame.record.id] = it
                host.addView(it.root)
                if (!AppMotion.reducedMotion(activity)) {
                    it.root.alpha = 0f
                    it.root.animate().alpha(1f).setDuration(180).start()
                }
            }
            target.record = frame.record
            if (target.title.text.toString() != frame.label) target.title.text = frame.label
            target.root.layoutParams = FrameLayout.LayoutParams(dp(frame.record.width), dp(frame.record.height)).apply {
                leftMargin = dp(frame.record.left)
                topMargin = dp(frame.record.top)
            }
            target.root.doOnPreDraw { target.root.translationX = 0f; target.root.translationY = 0f }
            if (target.hosted != null && (target.optionsWidth != frame.record.width || target.optionsHeight != frame.record.height)) {
                val contentHeight = (frame.record.height - HEADER_DP).coerceAtLeast(1)
                updateWidgetSize(target.hosted, frame.record.width, contentHeight)
                target.optionsWidth = frame.record.width
                target.optionsHeight = frame.record.height
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun updateWidgetSize(view: AppWidgetHostView, width: Int, height: Int) {
        if (Build.VERSION.SDK_INT >= 31) view.updateAppWidgetSize(Bundle(), listOf(SizeF(width.toFloat(), height.toFloat())))
        else view.updateAppWidgetSize(Bundle(), width, height, width, height)
    }

    private fun createCard(frame: Presentation): Card {
        val root = MaterialCardView(activity).apply {
            radius = dp(16).toFloat()
            strokeWidth = dp(1)
            strokeColor = Material3Tokens.OutlineVariant
            setCardBackgroundColor(Material3Tokens.SurfaceContainerHigh)
            useCompatPadding = false
            preventCornerOverlap = false
            setContentPadding(0, 0, 0, 0)
            contentDescription = activity.getString(R.string.app_widget_card_description, frame.label)
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
        }
        val title = TextView(activity).apply {
            text = frame.label
            textSize = 13f
            setTextColor(Material3Tokens.OnSurface)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            contentDescription = activity.getString(R.string.app_widget_drag_description, frame.label)
            isClickable = true
            isFocusable = true
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        header.addView(MaterialButton(activity).apply {
            text = ""
            setIconResource(R.drawable.ic_browser_more_24)
            iconSize = dp(24)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            iconPadding = 0
            gravity = Gravity.CENTER
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            insetTop = 0; insetBottom = 0
            setPadding(0, 0, 0, 0)
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            contentDescription = activity.getString(R.string.app_widget_options_description, frame.label)
            setOnClickListener { showMenu(frame.record.id) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(HEADER_DP)))
        val hosted = frame.info?.let { widgetHost.createView(platformWidgetContext(), frame.record.id, it) }
        if (hosted != null) column.addView(hosted, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        else column.addView(TextView(activity).apply {
            text = activity.getString(R.string.app_widget_unavailable)
            gravity = Gravity.CENTER
            setTextColor(Material3Tokens.OnSurfaceVariant)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bindDrag(title, root, frame.record.id)
        root.setOnContextClickListener { showMenu(frame.record.id); true }
        return Card(root, title, hosted, frame.record)
    }

    private fun showMenu(id: Int) {
        if (operations != 0) return
        val frame = presentations.firstOrNull { it.record.id == id } ?: return
        val items = mutableListOf<DesktopMaterialDialogItem>()
        if (frame.limits.mode != AppWidgetProviderInfo.RESIZE_NONE) {
            items.add(DesktopMaterialDialogItem(activity.getString(R.string.app_widget_resize), onClick = { showResize(frame) }))
        }
        val info = frame.info
        if (info != null && desktopAppWidgetSupportsReconfigure(info)) {
            items.add(DesktopMaterialDialogItem(
                activity.getString(R.string.app_widget_reconfigure),
                onClick = { reconfigure(id) },
            ))
        }
        items.add(DesktopMaterialDialogItem(activity.getString(R.string.app_widget_remove), onClick = {
            perform(change = { DesktopCoreNative.appWidgetsTransition(it, command("remove", id).toString()) },
                committed = { widgetHost.deleteAppWidgetId(id) })
        }))
        dialogHost.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = frame.label, items = items,
            negativeAction = DesktopMaterialDialogAction(
                "cancel", activity.getString(R.string.app_widget_close),
            ), preferredHeightDp = 280,
        ))
    }

    private fun showResize(frame: Presentation) {
        val viewport = bounds() ?: return
        var width = frame.record.width
        var height = frame.record.height
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun axis(label: String, current: Int, minimum: Int, maximum: Int, available: Int, update: (Int) -> Unit) {
            val upper = minOf(if (maximum > 0) maximum else available, available).coerceAtLeast(1)
            val lower = minimum.coerceIn(1, upper)
            val caption = TextView(activity).apply {
                text = activity.getString(R.string.app_widget_axis_value, label, current)
                setTextColor(Material3Tokens.OnSurface)
                textSize = 14f
            }
            content.addView(caption)
            if (upper > lower) content.addView(Slider(activity).apply {
                contentDescription = activity.getString(R.string.app_widget_axis_description, label)
                valueFrom = lower.toFloat(); valueTo = upper.toFloat(); stepSize = 1f
                value = current.coerceIn(lower, upper).toFloat()
                addOnChangeListener { _, value, _ ->
                    val size = value.roundToInt()
                    caption.text = activity.getString(R.string.app_widget_axis_value, label, size)
                    update(size)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        }
        if (frame.limits.mode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0) {
            axis(activity.getString(R.string.app_widget_axis_width),
                width, frame.limits.minWidth, frame.limits.maxWidth, viewport.width) { width = it }
        }
        if (frame.limits.mode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0) {
            axis(activity.getString(R.string.app_widget_axis_height),
                height, frame.limits.minHeight, frame.limits.maxHeight, viewport.height) { height = it }
        }
        dialogHost.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = activity.getString(R.string.app_widget_resize_title), content = content,
            negativeAction = DesktopMaterialDialogAction(
                "cancel", activity.getString(R.string.app_widget_cancel),
            ),
            positiveAction = DesktopMaterialDialogAction(
                "apply", activity.getString(R.string.app_widget_apply),
            ) {
                val latest = bounds() ?: return@DesktopMaterialDialogAction
                perform(change = { state ->
                    val current = decode(state).widgets.first { it.id == frame.record.id }
                    DesktopCoreNative.appWidgetsTransition(
                        state, placement(current.copy(width = width, height = height), frame.limits, latest).toString(),
                    )
                })
            }, preferredHeightDp = 360,
        ))
    }

    private fun bindDrag(handle: View, root: View, id: Int) {
        val slop = ViewConfiguration.get(activity).scaledTouchSlop
        var rawX = 0f; var rawY = 0f
        var left = 0; var top = 0
        var dragging = false; var longPressed = false
        val longPress = Runnable {
            if (!dragging && handle.isAttachedToWindow) { longPressed = true; showMenu(id) }
        }
        handle.setOnClickListener { showMenu(id) }
        handle.setOnContextClickListener { showMenu(id); true }
        handle.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (operations != 0) return@setOnTouchListener false
                    val params = root.layoutParams as FrameLayout.LayoutParams
                    rawX = event.rawX; rawY = event.rawY
                    left = params.leftMargin; top = params.topMargin
                    dragging = false; longPressed = false
                    root.animate().cancel()
                    target.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    target.parent.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - rawX; val dy = event.rawY - rawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true; target.removeCallbacks(longPress)
                    }
                    if (dragging && !longPressed) {
                        val maxX = (host.width - host.paddingLeft - host.paddingRight - root.width).coerceAtLeast(0)
                        val maxY = (host.height - host.paddingTop - host.paddingBottom - root.height).coerceAtLeast(0)
                        root.translationX = (left + dx).coerceIn(0f, maxX.toFloat()) - left
                        root.translationY = (top + dy).coerceIn(0f, maxY.toFloat()) - top
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    target.removeCallbacks(longPress)
                    target.parent.requestDisallowInterceptTouchEvent(false)
                    if (event.actionMasked == MotionEvent.ACTION_UP && dragging && !longPressed) {
                        val frame = presentations.firstOrNull { it.record.id == id }
                        val viewport = bounds()
                        if (frame != null && viewport != null) {
                            val density = activity.resources.displayMetrics.density
                            val record = frame.record.copy(left = ((left + root.translationX) / density).roundToInt(),
                                top = ((top + root.translationY) / density).roundToInt())
                            transition(placement(record, frame.limits, viewport))
                        }
                    } else {
                        root.animate().translationX(0f).translationY(0f)
                            .setDuration(if (AppMotion.reducedMotion(activity)) 0 else 160).start()
                        if (event.actionMasked == MotionEvent.ACTION_UP && !longPressed && !dragging) target.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun command(op: String, id: Int? = null) = JSONObject().put("op", op).apply {
        if (id != null) put("id", id)
    }

    private fun bounds(): Bounds? {
        val density = activity.resources.displayMetrics.density
        val width = floor((host.width - host.paddingLeft - host.paddingRight) / density).toInt()
        val height = floor((host.height - host.paddingTop - host.paddingBottom) / density).toInt()
        return if (width > 0 && height > 0) Bounds(width, height) else null
    }

    /** Both reads and writes use the same queue, including reads after Activity recreation. */
    private fun perform(
        forceRebuild: Boolean = false,
        change: (String) -> String,
        committed: (Snapshot) -> Unit = {},
        after: (Snapshot) -> Unit = {},
    ) {
        val viewport = bounds()
        operations++
        IO.execute {
            try {
                val preferences = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                val raw = preferences.getString(KEY_STATE, EMPTY_STATE)!!
                var next = change(DesktopCoreNative.appWidgetsNormalize(raw))
                var value = decode(next)
                var frames = value.widgets.map(::presentation)
                if (viewport != null) {
                    frames.forEach { frame ->
                        next = DesktopCoreNative.appWidgetsTransition(next, placement(frame.record, frame.limits, viewport).toString())
                    }
                    value = decode(next)
                    frames = frames.mapIndexed { index, frame -> frame.copy(record = value.widgets[index]) }
                }
                if (next != raw) check(preferences.edit().putString(KEY_STATE, next).commit()) {
                    activity.getString(R.string.app_widget_save_error)
                }
                committed(value)
                val completed = value
                val rendered = frames
                main.post {
                    if (!disposed) {
                        operations--
                        snapshot = completed
                        presentations = rendered
                        if (started) render(forceRebuild)
                        after(completed)
                        drain()
                    }
                }
            } catch (error: Exception) {
                main.post {
                    if (!disposed) {
                        operations--
                        automaticBlocked = true
                        DesktopFeedback.show(host,
                            activity.getString(R.string.app_widget_error,
                                error.message ?: error.javaClass.simpleName), true)
                    }
                }
            }
        }
    }

    private fun transition(value: JSONObject, after: (Snapshot) -> Unit = {}) = perform(
        change = { DesktopCoreNative.appWidgetsTransition(it, value.toString()) }, after = after,
    )

    private fun drain() {
        if (disposed || operations != 0 || snapshot == null) return
        if (results.isNotEmpty()) {
            val event = results.removeFirst()
            val pending = snapshot!!.pending
            if (pending == null) { drain(); return }
            if (event.result != Activity.RESULT_OK) {
                cancelPending(activity.getString(R.string.app_widget_pending_cancelled)); return
            }
            if (event.request == REQUEST_BIND && pending.stage == "bind") {
                perform(change = { state ->
                    check(manager.getAppWidgetInfo(pending.widget.id) != null) {
                        activity.getString(R.string.app_widget_bind_incomplete)
                    }
                    DesktopCoreNative.appWidgetsTransition(state, command("bound", pending.widget.id).toString())
                })
            } else if (event.request == REQUEST_CONFIGURE && pending.stage == "configure") {
                transition(command("commit", pending.widget.id))
            } else drain()
            return
        }
        if (refreshRequested) {
            refreshRequested = false
            val force = rebuildRequested
            rebuildRequested = false
            perform(forceRebuild = force, change = { it })
            return
        }
        if (!resumed || externalActivity || automaticBlocked) return
        val pending = snapshot!!.pending ?: return
        if (pending.stage == "bind") bindPending(pending) else configurePending(pending)
    }

    private fun bindPending(pending: Pending) {
        var bound = false
        perform(change = { state ->
            val profile = app.getSystemService(UserManager::class.java).userProfiles
                .first { profileId(it) == pending.widget.userId }
            val component = requireNotNull(ComponentName.unflattenFromString(pending.widget.provider))
            bound = manager.getAppWidgetInfo(pending.widget.id) != null ||
                manager.bindAppWidgetIdIfAllowed(pending.widget.id, profile, component, Bundle())
            if (bound) DesktopCoreNative.appWidgetsTransition(state, command("bound", pending.widget.id).toString()) else state
        }, after = {
            if (!bound) launchExternal {
                val profile = app.getSystemService(UserManager::class.java).userProfiles
                    .first { profileId(it) == pending.widget.userId }
                activity.startActivityForResult(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pending.widget.id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, ComponentName.unflattenFromString(pending.widget.provider))
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, profile), REQUEST_BIND)
            }
        })
    }

    private fun configurePending(pending: Pending) {
        var info: AppWidgetProviderInfo? = null
        perform(change = { state ->
            info = manager.getAppWidgetInfo(pending.widget.id)
            check(info != null) { activity.getString(R.string.app_widget_provider_unavailable) }
            state
        }, after = {
            val provider = requireNotNull(info)
            val optional = Build.VERSION.SDK_INT >= 31 &&
                provider.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0 &&
                provider.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0
            if (provider.configure == null || (!pending.reconfigure && optional)) {
                transition(command("commit", pending.widget.id))
            } else launchExternal {
                widgetHost.startAppWidgetConfigureActivityForResult(activity, pending.widget.id, 0, REQUEST_CONFIGURE, Bundle())
            }
        })
    }

    private fun launchExternal(launch: () -> Unit) {
        if (disposed || !resumed) return
        externalActivity = true
        try { launch() } catch (error: RuntimeException) {
            externalActivity = false
            cancelPending(activity.getString(R.string.app_widget_config_open_error,
                error.message ?: error.javaClass.simpleName))
        }
    }

    private fun cancelPending(message: String) {
        val pending = snapshot?.pending ?: return
        perform(change = { state ->
            DesktopCoreNative.appWidgetsTransition(state, command("cancel").toString())
        }, committed = {
            if (!pending.reconfigure) widgetHost.deleteAppWidgetId(pending.widget.id)
        }, after = { DesktopFeedback.show(host, message) })
    }

    private fun presentation(record: Record): Presentation {
        val info = manager.getAppWidgetInfo(record.id)
        val density = activity.resources.displayMetrics.density
        val limits = if (info == null) Limits(1, 1, 0, 0, 0) else Limits(
            ceil(info.minResizeWidth.takeIf { it > 0 }?.div(density) ?: (info.minWidth / density)).toInt().coerceAtLeast(1),
            ceil(info.minResizeHeight.takeIf { it > 0 }?.div(density) ?: (info.minHeight / density)).toInt().coerceAtLeast(1) + HEADER_DP,
            if (Build.VERSION.SDK_INT >= 31 && info.maxResizeWidth > 0) floor(info.maxResizeWidth / density).toInt() else 0,
            if (Build.VERSION.SDK_INT >= 31 && info.maxResizeHeight > 0) floor(info.maxResizeHeight / density).toInt() + HEADER_DP else 0,
            info.resizeMode,
        )
        return Presentation(record, info, info?.loadLabel(activity.packageManager)?.toString() ?: record.provider.substringAfter('/'), limits)
    }

    private fun placement(record: Record, limits: Limits, bounds: Bounds) = command("place", record.id)
        .put("left", record.left).put("top", record.top).put("width", record.width).put("height", record.height)
        .put("hostWidth", bounds.width).put("hostHeight", bounds.height)
        .put("minWidth", limits.minWidth).put("minHeight", limits.minHeight)
        .put("maxWidth", limits.maxWidth).put("maxHeight", limits.maxHeight).put("resizeMode", limits.mode)

    private fun decode(raw: String): Snapshot {
        fun record(value: JSONObject) = Record(value.getInt("id"), value.getString("provider"), value.getInt("userId"),
            value.getInt("left"), value.getInt("top"), value.getInt("width"), value.getInt("height"))
        val value = JSONObject(raw)
        val widgets = value.getJSONArray("widgets")
        val pending = value.optJSONObject("pending")
        return Snapshot(List(widgets.length()) { record(widgets.getJSONObject(it)) }, pending?.let {
            Pending(record(it.getJSONObject("widget")), it.getString("stage"), it.getBoolean("reconfigure"))
        })
    }

    // AOSP UserHandle's public Parcelable format is the numeric user id.
    private fun profileId(profile: UserHandle): Int {
        val parcel = Parcel.obtain()
        return try {
            profile.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            parcel.readInt()
        } finally {
            parcel.recycle()
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()

    private fun platformWidgetContext(): Context = ContextThemeWrapper(
        app.createConfigurationContext(Configuration(activity.resources.configuration)),
        android.R.style.Theme_DeviceDefault,
    )

    private companion object {
        const val HOST_ID = 0xADA1
        const val REQUEST_BIND = 0xAD01
        const val REQUEST_CONFIGURE = 0xAD02
        const val HEADER_DP = 48
        const val PREFERENCES = "androiddesktop.desktop.appwidgets.v1"
        const val KEY_STATE = "state"
        const val EMPTY_STATE = "{\"widgets\":[],\"pending\":null}"
        val IO = Executors.newSingleThreadExecutor { work ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "desktop-widget-io")
                .apply { isDaemon = true }
        }
    }
}
