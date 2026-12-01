package io.github.androiddesktop.browser

import android.app.DownloadManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import io.github.androiddesktop.KotlinDesignActionMenu
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import kotlin.math.roundToInt

/**
 * Download list for the built-in browser window.
 *
 * Every row is a real Android DownloadManager record read through [BrowserDownloads]: the platform
 * owns the download, its persisted state and the finished file. This panel only displays what the
 * system reports, asks the system to open a finished record through [BrowserDownloads.openFile], and
 * asks the system to cancel an unfinished one. It never guesses a path, never shows a success state
 * the system did not report, never copies a file into a private cache and never opens an external
 * chooser.
 *
 * While this panel is attached, in the foreground, and holding at least one active record, it reads
 * progress on a fixed interval. One query runs at a time, and a tick that arrives while a query is in
 * flight re-arms instead of stacking a second request. Moving to the background or disposing stops
 * the schedule, and a late response is dropped by both the generation counter and the disposed flag.
 * The downloads themselves belong to the platform and keep running when this panel closes.
 */
class BrowserDownloadsPanel(
    context: Context,
    private val onOpen: (BrowserDownloadFile) -> Unit,
    private val onClose: () -> Unit,
    private val onStatus: (String) -> Unit,
) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var disposed = false
    private var attached = false
    private var foreground = false
    private var queryInFlight = false
    private var refreshGeneration = 0
    private var operationGeneration = 0

    private var records: List<BrowserDownloadRecord> = emptyList()
    private var mode = Mode.Loading
    private var errorText = ""
    private var compact = false

    private enum class Mode { Loading, Content, Empty, Error }

    private val title = TextView(context)
    private val countText = TextView(context)
    private val list = RecyclerView(context)
    private val errorBar = TextView(context)
    private val statusText = TextView(context)
    private val retryButton = MaterialButton(context)
    private val statusBox = LinearLayout(context)
    private val adapter = DownloadAdapter()

    /** One scheduled read of the platform records; it starts no download and stops none. */
    private val poll = Runnable { tick() }

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        isFocusableInTouchMode = true
        buildHeader()
        buildList()
        buildErrorBar()
        buildStatus()
        refresh()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    /** The count line is secondary; a cramped window drops it so the list keeps its rows. */
    private fun applyCountVisibility() {
        countText.visibility = if (records.isNotEmpty() && !compact) VISIBLE else GONE
    }

    private fun buildHeader() {
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        title.apply {
            text = context.getString(R.string.browser_downloads_title)
            Material3Tokens.run { titleStyle(if (resources.configuration.screenWidthDp < 420) 17f else 20f) }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = true
        }
        countText.apply {
            Material3Tokens.run { bodyStyle(12f) }
            setTextColor(Material3Tokens.OnSurfaceVariant)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = GONE
        }
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        column.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        column.addView(countText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bar.addView(column, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(
            iconButton(R.drawable.ic_refresh_24, R.string.browser_downloads_refresh) { manualRefresh() },
            LayoutParams(dp(48), dp(48)),
        )
        bar.addView(
            iconButton(R.drawable.ic_close_24, R.string.browser_downloads_close) { close() },
            LayoutParams(dp(48), dp(48)),
        )
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildList() {
        list.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@BrowserDownloadsPanel.adapter
            // Keep the default add/remove/move animation, but do not animate a row whose only change
            // is progress text: a 750 ms cadence would otherwise flicker on every poll.
            setItemAnimator(DefaultItemAnimator().apply { supportsChangeAnimations = false })
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            isFocusable = true
        }
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /**
     * A short inline bar above the list. It reports a failed open or cancel without hiding the rows
     * the user is looking at, and it never stands in for the list itself.
     */
    private fun buildErrorBar() {
        errorBar.apply {
            Material3Tokens.run { bodyStyle(12f) }
            setTextColor(Material3Tokens.OnTertiaryContainer)
            background = Material3Tokens.surface(
                Material3Tokens.TertiaryContainer,
                dp(10),
                ColorUtils.setAlphaComponent(Material3Tokens.OutlineVariant, 72),
                1,
            )
            setPadding(dp(12), dp(8), dp(12), dp(8))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = GONE
            isFocusable = true
        }
        addView(
            errorBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                bottomMargin = dp(4)
            },
        )
    }

    /** Replace the inline message and restart its dismissal timer; null clears it immediately. */
    private fun showInlineError(message: String?) {
        handler.removeCallbacks(clearError)
        if (message.isNullOrEmpty()) {
            errorBar.visibility = GONE
            return
        }
        errorBar.text = message
        errorBar.contentDescription = message
        errorBar.visibility = VISIBLE
        handler.postDelayed(clearError, InlineErrorMs)
    }

    private val clearError = Runnable { if (!disposed) showInlineError(null) }

    private fun buildStatus() {
        statusText.apply {
            Material3Tokens.run { bodyStyle(13f) }
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        retryButton.apply {
            isAllCaps = false
            minWidth = dp(48)
            minHeight = dp(48)
            text = context.getString(R.string.browser_downloads_retry)
            setTextColor(Material3Tokens.OnPrimaryContainer)
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
            setOnClickListener { manualRefresh() }
        }
        statusBox.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(statusText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                retryButton,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(10)
                },
            )
        }
        addView(statusBox, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        // The first read may already be in flight from construction; never stack a second one.
        if (queryInFlight) schedulePoll() else refresh()
    }

    override fun onDetachedFromWindow() {
        attached = false
        handler.removeCallbacks(poll)
        super.onDetachedFromWindow()
    }

    /**
     * A window that is narrow or short drops the secondary count line so the list keeps its rows.
     * The change is applied here, after layout, so it cannot re-enter measurement.
     */
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        val cramped = width < dp(300) || height < dp(240)
        if (cramped != compact) {
            compact = cramped
            applyCountVisibility()
        }
    }

    /**
     * Re-read the platform records now. A second request is refused while one is in flight, so rapid
     * taps and scheduling onsets cannot pile up queries against DownloadManager.
     */
    private fun refresh() {
        if (disposed || queryInFlight) return
        queryInFlight = true
        val request = ++refreshGeneration
        if (records.isEmpty() && mode != Mode.Error) {
            mode = Mode.Loading
            render()
        }
        BrowserDownloads.query(context) { result ->
            queryInFlight = false
            if (disposed || request != refreshGeneration) return@query
            result.fold(
                onSuccess = { rows ->
                    records = rows
                    mode = if (rows.isEmpty()) Mode.Empty else Mode.Content
                    showInlineError(null)
                    render()
                },
                onFailure = { error ->
                    val message = describe(R.string.browser_downloads_error_load, error)
                    if (records.isEmpty()) {
                        errorText = message
                        mode = Mode.Error
                        render()
                    } else {
                        // Keep the rows already on screen and report the failed refresh in the panel,
                        // because the host wires onStatus to a hidden console.
                        showInlineError(message)
                    }
                },
            )
            schedulePoll()
        }
    }

    private fun manualRefresh() {
        if (disposed) return
        if (queryInFlight) {
            schedulePoll()
            return
        }
        refresh()
    }

    /** Re-arms the progress read only while this panel is visible and something is still moving. */
    private fun schedulePoll() {
        handler.removeCallbacks(poll)
        if (disposed || !attached || !foreground) return
        if (records.none { it.isActive }) return
        handler.postDelayed(poll, PollIntervalMs)
    }

    private fun tick() {
        if (disposed || !attached || !foreground) return
        if (queryInFlight) {
            schedulePoll()
            return
        }
        refresh()
    }

    fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (value) refresh() else handler.removeCallbacks(poll)
    }

    private fun openRecord(record: BrowserDownloadRecord) {
        if (disposed) return
        val token = ++operationGeneration
        BrowserDownloads.openFile(context, record.id) { result ->
            if (disposed || token != operationGeneration) return@openFile
            result.fold(
                onSuccess = { file -> onOpen(file) },
                onFailure = { error -> report(describe(R.string.browser_downloads_error_open, error)) },
            )
        }
    }

    private fun cancelRecord(record: BrowserDownloadRecord) {
        if (disposed) return
        val token = ++operationGeneration
        BrowserDownloads.cancel(context, record.id) { result ->
            if (disposed || token != operationGeneration) return@cancel
            result.fold(
                onSuccess = {
                    val message = context.getString(R.string.browser_downloads_cancelled, record.fileName)
                    onStatus(message)
                    refresh()
                },
                onFailure = { error -> report(describe(R.string.browser_downloads_error_cancel, error)) },
            )
        }
    }

    private fun report(message: String) {
        onStatus(message)
        if (records.isEmpty()) {
            errorText = message
            mode = Mode.Error
            render()
        } else {
            showInlineError(message)
        }
    }

    private fun describe(labelRes: Int, error: Throwable): String {
        val detail = error.message.orEmpty()
        val label = context.getString(labelRes)
        return if (detail.isEmpty()) label else "$label：$detail"
    }

    private fun render() {
        val hasContent = records.isNotEmpty()
        list.visibility = if (hasContent) VISIBLE else GONE
        statusBox.visibility = if (hasContent) GONE else VISIBLE
        retryButton.visibility = if (mode == Mode.Error) VISIBLE else GONE
        applyCountVisibility()
        when (mode) {
            Mode.Loading -> statusText.text = context.getString(R.string.browser_downloads_loading)
            Mode.Empty -> statusText.text = context.getString(R.string.browser_downloads_empty)
            Mode.Error -> statusText.text = errorText
            Mode.Content -> Unit
        }
        if (hasContent) {
            countText.text = context.getString(
                R.string.browser_downloads_count,
                records.size,
                records.count { it.isActive },
            )
        }
        adapter.submitList(records.toList())
    }

    private fun close() {
        if (disposed) return
        onClose()
    }

    /** Stops the schedule and stops touching views; the platform download records are untouched. */
    fun dispose() {
        if (disposed) return
        disposed = true
        handler.removeCallbacks(poll)
        handler.removeCallbacks(clearError)
        list.adapter = null
    }

    private fun iconButton(iconRes: Int, descriptionRes: Int, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            icon = AppCompatResources.getDrawable(context, iconRes)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            setTextColor(Material3Tokens.OnSurfaceVariant)
            text = null
            contentDescription = context.getString(descriptionRes)
            minWidth = dp(48)
            minHeight = dp(48)
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            setOnClickListener { onClick() }
        }

    private fun statusLabel(record: BrowserDownloadRecord): String = when (record.status) {
        DownloadManager.STATUS_PENDING -> context.getString(R.string.browser_downloads_status_pending)
        DownloadManager.STATUS_RUNNING -> context.getString(R.string.browser_downloads_status_running)
        DownloadManager.STATUS_PAUSED -> context.getString(R.string.browser_downloads_status_paused)
        DownloadManager.STATUS_SUCCESSFUL -> context.getString(R.string.browser_downloads_status_successful)
        DownloadManager.STATUS_FAILED -> context.getString(R.string.browser_downloads_status_failed)
        else -> context.getString(R.string.browser_downloads_status_unknown)
    }

    /** The platform reports why it failed or paused; only documented reasons get a translated label. */
    private fun reasonLabel(reason: Int): String? = when (reason) {
        DownloadManager.ERROR_FILE_ERROR -> context.getString(R.string.browser_downloads_reason_file_error)
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> context.getString(R.string.browser_downloads_reason_unhandled_http)
        DownloadManager.ERROR_HTTP_DATA_ERROR -> context.getString(R.string.browser_downloads_reason_http_data_error)
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> context.getString(R.string.browser_downloads_reason_too_many_redirects)
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> context.getString(R.string.browser_downloads_reason_insufficient_space)
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> context.getString(R.string.browser_downloads_reason_device_not_found)
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> context.getString(R.string.browser_downloads_reason_file_already_exists)
        DownloadManager.PAUSED_WAITING_TO_RETRY -> context.getString(R.string.browser_downloads_reason_pending)
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> context.getString(R.string.browser_downloads_reason_paused)
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> context.getString(R.string.browser_downloads_reason_paused_wifi)
        else -> null
    }

    private fun progressLine(record: BrowserDownloadRecord): String {
        val downloaded = Formatter.formatFileSize(context, record.bytesDownloaded.coerceAtLeast(0L))
        return if (record.totalBytes > 0L) {
            context.getString(
                R.string.browser_downloads_bytes_known,
                downloaded,
                Formatter.formatFileSize(context, record.totalBytes),
            )
        } else {
            context.getString(R.string.browser_downloads_bytes_unknown, downloaded)
        }
    }

    private fun showRowMenu(anchor: View, record: BrowserDownloadRecord) {
        val items = ArrayList<KotlinDesignActionMenu.Item>(2)
        if (record.status == DownloadManager.STATUS_SUCCESSFUL) {
            items += KotlinDesignActionMenu.Item(
                id = 1,
                label = context.getString(R.string.browser_downloads_open),
                iconRes = R.drawable.ic_open_24,
                onInvoke = { openRecord(record) },
            )
        }
        // BrowserDownloads.cancel refuses only a finished download, because removing a finished
        // record would delete the user's file. Every other state is the platform's to drop.
        if (record.status != DownloadManager.STATUS_SUCCESSFUL) {
            items += KotlinDesignActionMenu.Item(
                id = 2,
                label = context.getString(R.string.browser_downloads_cancel),
                iconRes = R.drawable.ic_delete_24,
                destructive = true,
                onInvoke = { cancelRecord(record) },
            )
        }
        if (items.isEmpty()) return
        KotlinDesignActionMenu.show(anchor, items)
    }

    private inner class DownloadAdapter : ListAdapter<BrowserDownloadRecord, DownloadHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DownloadHolder {
            val row = LinearLayout(parent.context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(6), dp(8))
                background = Material3Tokens.ripple(Color.TRANSPARENT, dp(12))
                isClickable = true
                isFocusable = true
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            }
            val column = LinearLayout(parent.context).apply { orientation = VERTICAL }
            val rowTitle = TextView(parent.context).apply {
                textSize = 14f
                setTextColor(Material3Tokens.OnSurface)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            val rowStatus = TextView(parent.context).apply {
                textSize = 12f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val progress = LinearProgressIndicator(parent.context).apply {
                trackThickness = dp(4)
                visibility = View.GONE
            }
            column.addView(rowTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            column.addView(
                rowStatus,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) },
            )
            column.addView(
                progress,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
            )
            row.addView(column, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val openButton = iconButton(R.drawable.ic_open_24, R.string.browser_downloads_open) { }
            row.addView(openButton, LayoutParams(dp(48), dp(48)))
            val more = iconButton(R.drawable.ic_browser_more_24, R.string.browser_downloads_more) { }
            row.addView(more, LayoutParams(dp(48), dp(48)))
            return DownloadHolder(row, rowTitle, rowStatus, progress, openButton, more)
        }

        override fun onBindViewHolder(holder: DownloadHolder, position: Int) = holder.bind(getItem(position))
    }

    private inner class DownloadHolder(
        row: LinearLayout,
        private val rowTitle: TextView,
        private val rowStatus: TextView,
        private val progress: LinearProgressIndicator,
        private val openButton: MaterialButton,
        private val more: MaterialButton,
    ) : RecyclerView.ViewHolder(row) {
        private lateinit var record: BrowserDownloadRecord

        init {
            openButton.setOnClickListener { openRecord(record) }
            more.setOnClickListener { showRowMenu(more, record) }
            itemView.setOnClickListener { if (record.status == DownloadManager.STATUS_SUCCESSFUL) openRecord(record) }
            itemView.setOnLongClickListener { showRowMenu(more, record); true }
        }

        fun bind(value: BrowserDownloadRecord) {
            record = value
            rowTitle.text = value.fileName
            rowTitle.contentDescription = value.fileName
            val status = statusLabel(value)
            val reason = if (value.status == DownloadManager.STATUS_FAILED || value.status == DownloadManager.STATUS_PAUSED) {
                reasonLabel(value.reason)
            } else {
                null
            }
            rowStatus.text = if (reason == null) "$status · ${progressLine(value)}" else "$status · $reason · ${progressLine(value)}"
            val active = value.isActive
            progress.visibility = if (active) VISIBLE else GONE
            if (active) {
                if (value.totalBytes > 0L) {
                    progress.isIndeterminate = false
                    // The system reports bytes, not a percentage; a smooth step hides the 750 ms poll
                    // cadence without inventing a value the platform did not report.
                    val percent = ((value.bytesDownloaded * 100) / value.totalBytes).toInt().coerceIn(0, 100)
                    progress.setProgressCompat(percent, true)
                } else {
                    progress.isIndeterminate = true
                }
            }
            openButton.visibility = if (value.status == DownloadManager.STATUS_SUCCESSFUL) VISIBLE else GONE
            more.visibility = VISIBLE
        }
    }

    private companion object {
        const val PollIntervalMs = 750L
        const val InlineErrorMs = 6000L

        val DIFF = object : DiffUtil.ItemCallback<BrowserDownloadRecord>() {
            override fun areItemsTheSame(old: BrowserDownloadRecord, new: BrowserDownloadRecord) = old.id == new.id
            override fun areContentsTheSame(old: BrowserDownloadRecord, new: BrowserDownloadRecord) = old == new
        }
    }
}
