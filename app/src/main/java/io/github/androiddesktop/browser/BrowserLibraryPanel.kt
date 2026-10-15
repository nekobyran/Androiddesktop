package io.github.androiddesktop.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.KotlinDesignActionMenu
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import io.github.androiddesktop.createDesktopMaterialTextField
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Bookmark and history browser for the built-in browser window.
 *
 * The panel renders exactly what [BrowserLibraryStore] returns: ordering, deduplication, search
 * matching and pagination totals all come from Rust. It owns no business rules of its own.
 *
 * Every query is debounced and tagged with a generation number, so a slow earlier response can never
 * overwrite a newer one. Callbacks are dropped after [dispose]; the store's background thread is
 * process-wide and is deliberately not shut down here.
 */
class BrowserLibraryPanel(
    context: Context,
    private val dialogs: DesktopMaterialDialogHost,
    private val collection: Int,
    private val onOpen: (url: String, newTab: Boolean) -> Unit,
    private val onClose: () -> Unit,
) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var disposed = false
    private var generation = 0

    private var total = 0
    private val loaded = ArrayList<BrowserLibraryEntry>()
    private var mode = Mode.Loading
    private var compact = false

    private val header = LinearLayout(context)

    private enum class Mode { Loading, Content, Empty, NoMatch, Error }

    private val title = TextView(context)
    private val searchLayout = TextInputLayout(context)
    private val searchInput = TextInputEditText(context)
    private val list = RecyclerView(context)
    private val statusText = TextView(context)
    private val retryButton = MaterialButton(context)
    private val statusBox = LinearLayout(context)
    private val footerText = TextView(context)
    private val loadMoreButton = MaterialButton(context)
    private val footer = LinearLayout(context)
    private val adapter = EntryAdapter()

    private val bookmarks get() = collection == BrowserLibraryStore.COLLECTION_BOOKMARKS

    init {
        orientation = VERTICAL
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        isFocusableInTouchMode = true
        buildHeader()
        buildSearch()
        buildList()
        buildStatus()
        buildFooter()
        refresh()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun titleRes(): Int =
        if (bookmarks) R.string.browser_library_title_bookmarks else R.string.browser_library_title_history

    private fun buildHeader() {
        val bar = header.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        title.apply {
            text = context.getString(titleRes())
            Material3Tokens.run { titleStyle(if (resources.configuration.screenWidthDp < 420) 17f else 20f) }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = true
        }
        bar.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(
            iconButton(R.drawable.ic_delete_24, R.string.browser_library_clear) { confirmClear() },
            LayoutParams(dp(48), dp(48)),
        )
        bar.addView(
            iconButton(R.drawable.ic_close_24, R.string.browser_library_close) { close() },
            LayoutParams(dp(48), dp(48)),
        )
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildSearch() {
        searchInput.apply {
            setSingleLine(true)
            textSize = 13.5f
            setTextColor(Material3Tokens.OnSurface)
            setHintTextColor(Material3Tokens.OnSurfaceVariant)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, actionId, event ->
                val submit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (submit) {
                    handler.removeCallbacks(debounce)
                    refresh()
                }
                submit
            }
        }
        searchLayout.apply {
            hint = context.getString(R.string.browser_library_search_hint)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val radius = dp(20).toFloat()
            setBoxCornerRadii(radius, radius, radius, radius)
            setStartIconDrawable(
                androidx.appcompat.content.res.AppCompatResources.getDrawable(context, R.drawable.ic_search_24),
            )
            addView(
                searchInput,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }
        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                // A new query invalidates any in-flight response immediately, including a pending
                // load-more for the previous text. The list keeps showing the previous result until
                // the debounced query returns, and Loading keeps pagination disabled meanwhile.
                generation++
                mode = Mode.Loading
                render()
                handler.removeCallbacks(debounce)
                handler.postDelayed(debounce, SEARCH_DEBOUNCE_MS)
            }

            override fun afterTextChanged(text: android.text.Editable?) = Unit
        })
        addView(
            searchLayout,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                bottomMargin = dp(8)
            },
        )
        applyCompact(false)
    }

    /**
     * Very shallow windows cannot afford a header, a search row and a footer at once, so below
     * [COMPACT_HEIGHT_DP] the header and footer give their height back to the list. The search field
     * stays the same instance: only its icons change, so text, selection and focus survive.
     */
    private fun applyCompact(next: Boolean, duringMeasure: Boolean = false) {
        if (compact == next) return
        compact = next
        header.visibility = if (next) GONE else VISIBLE
        footer.visibility = if (next) GONE else if (total > 0) VISIBLE else GONE
        if (next) {
            searchLayout.setStartIconDrawable(R.drawable.ic_browser_more_24)
            searchLayout.setStartIconContentDescription(context.getString(R.string.browser_library_more))
            searchLayout.setStartIconOnClickListener { anchor -> showCompactMenu(anchor) }
            searchLayout.endIconMode = TextInputLayout.END_ICON_CUSTOM
            searchLayout.setEndIconDrawable(R.drawable.ic_close_24)
            searchLayout.setEndIconContentDescription(context.getString(R.string.browser_library_close))
            searchLayout.setEndIconOnClickListener { close() }
        } else {
            searchLayout.setStartIconDrawable(R.drawable.ic_search_24)
            searchLayout.setStartIconContentDescription(null)
            searchLayout.setStartIconOnClickListener(null)
            searchLayout.endIconMode = TextInputLayout.END_ICON_NONE
        }
        if (!duringMeasure) render()
    }

    private fun showCompactMenu(anchor: View) {
        val items = ArrayList<KotlinDesignActionMenu.Item>(2)
        items += KotlinDesignActionMenu.Item(
            id = 1,
            label = context.getString(
                if (bookmarks) R.string.browser_library_clear_bookmarks_title
                else R.string.browser_library_clear_history_title,
            ),
            iconRes = R.drawable.ic_delete_24,
            destructive = true,
            onInvoke = { confirmClear() },
        )
        val remaining = total - loaded.size
        items += KotlinDesignActionMenu.Item(
            id = 2,
            label = if (remaining > 0) {
                context.getString(R.string.browser_library_load_more, remaining)
            } else {
                context.getString(R.string.browser_library_total, total)
            },
            iconRes = R.drawable.ic_browser_refresh_24,
            enabled = mode == Mode.Content && remaining > 0,
            onInvoke = { loadMore() },
        )
        KotlinDesignActionMenu.show(anchor, items)
    }

    private fun buildList() {
        list.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@BrowserLibraryPanel.adapter
            (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            isFocusable = true
        }
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightDp = (View.MeasureSpec.getSize(heightMeasureSpec) / resources.displayMetrics.density).toInt()
        applyCompact(
            View.MeasureSpec.getMode(heightMeasureSpec) != View.MeasureSpec.UNSPECIFIED &&
                heightDp < COMPACT_HEIGHT_DP,
            duringMeasure = true,
        )
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun buildStatus() {
        statusText.apply {
            Material3Tokens.run { bodyStyle(13f) }
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        retryButton.apply {
            isAllCaps = false
            minHeight = dp(48)
            text = context.getString(R.string.browser_library_retry)
            setTextColor(Material3Tokens.OnPrimaryContainer)
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.PrimaryContainer)
            setOnClickListener { refresh() }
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

    private fun buildFooter() {
        footerText.apply {
            Material3Tokens.run { bodyStyle(12f) }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        loadMoreButton.apply {
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(Material3Tokens.Primary)
            backgroundTintList = ColorStateList.valueOf(Material3Tokens.SurfaceContainerHigh)
            setOnClickListener { loadMore() }
        }
        footer.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(10))
            addView(footerText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                loadMoreButton,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(8)
                },
            )
        }
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private val debounce = Runnable { refresh() }

    private fun query(): String = searchInput.text?.toString().orEmpty().trim()

    private fun refresh() {
        if (disposed) return
        val requestGeneration = ++generation
        if (loaded.isEmpty()) {
            mode = Mode.Loading
            render()
        }
        BrowserLibraryStore.search(context, collection, query(), 0, PAGE_SIZE) { result ->
            if (disposed || requestGeneration != generation) return@search
            result.fold(
                onSuccess = { page ->
                    total = page.total
                    loaded.clear()
                    loaded.addAll(page.entries)
                    mode = when {
                        page.total == 0 && query().isEmpty() -> Mode.Empty
                        page.total == 0 -> Mode.NoMatch
                        else -> Mode.Content
                    }
                    adapter.submitList(ArrayList(loaded))
                    render()
                },
                onFailure = { error -> showError(error) },
            )
        }
    }

    private fun loadMore() {
        if (disposed || mode != Mode.Content || loaded.size >= total) return
        val requestGeneration = generation
        val requestText = query()
        loadMoreButton.isEnabled = false
        BrowserLibraryStore.search(context, collection, requestText, loaded.size, PAGE_SIZE) { result ->
            if (disposed || requestGeneration != generation) return@search
            loadMoreButton.isEnabled = true
            result.fold(
                onSuccess = { page ->
                    total = page.total
                    val known = loaded.map { it.url }.toHashSet()
                    page.entries.filterNot { known.contains(it.url) }.forEach { loaded.add(it) }
                    adapter.submitList(ArrayList(loaded))
                    render()
                },
                onFailure = { error -> showError(error) },
            )
        }
    }

    private fun showError(error: Throwable) {
        mode = Mode.Error
        statusText.text = "${context.getString(R.string.browser_library_error_load)}：${error.message.orEmpty()}"
        render()
    }

    private fun render() {
        // While a new query is loading, the previous rows stay on screen and transition through
        // DiffUtil; only a first load with nothing to show uses the status placeholder.
        val showList = mode == Mode.Content || (mode == Mode.Loading && adapter.currentList.isNotEmpty())
        list.visibility = if (showList) VISIBLE else GONE
        statusBox.visibility = if (showList) GONE else VISIBLE
        retryButton.visibility = if (mode == Mode.Error) VISIBLE else GONE
        when (mode) {
            Mode.Loading -> statusText.text = context.getString(R.string.browser_library_loading)
            Mode.Empty -> statusText.text = context.getString(R.string.browser_library_empty)
            Mode.NoMatch -> statusText.text = context.getString(R.string.browser_library_no_match)
            Mode.Error -> Unit
            Mode.Content -> Unit
        }
        val canLoadMore = mode == Mode.Content && loaded.size < total
        footer.visibility = if (total > 0 && !compact) VISIBLE else GONE
        footerText.text = context.getString(R.string.browser_library_total, total)
        loadMoreButton.visibility = if (canLoadMore) VISIBLE else GONE
        loadMoreButton.isEnabled = canLoadMore
        if (canLoadMore) {
            loadMoreButton.text = context.getString(
                R.string.browser_library_load_more,
                total - loaded.size,
            )
        }
    }

    private fun close() {
        if (disposed) return
        onClose()
    }

    /** Removes pending callbacks and stops touching views; the shared store keeps running. */
    fun dispose() {
        disposed = true
        handler.removeCallbacks(debounce)
        list.adapter = null
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            close()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun confirmClear() {
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(
                    if (bookmarks) R.string.browser_library_clear_bookmarks_title
                    else R.string.browser_library_clear_history_title,
                ),
                message = context.getString(
                    if (bookmarks) R.string.browser_library_clear_bookmarks_message
                    else R.string.browser_library_clear_history_message,
                ),
                negativeAction = DesktopMaterialDialogAction(
                    key = "cancel",
                    label = context.getString(R.string.browser_library_cancel),
                ),
                positiveAction = DesktopMaterialDialogAction(
                    key = "clear",
                    label = context.getString(R.string.browser_library_clear),
                    onClick = { clearAll() },
                ),
                preferredHeightDp = 260,
            ),
        )
    }

    private fun clearAll() {
        val requestGeneration = ++generation
        val callback: (Result<Unit>) -> Unit = { result ->
            if (!disposed && requestGeneration == generation) {
                result.fold(
                    onSuccess = { refresh() },
                    onFailure = { error -> showError(error) },
                )
            }
        }
        if (bookmarks) {
            BrowserLibraryStore.clearBookmarks(context, callback)
        } else {
            BrowserLibraryStore.clearHistory(context, callback)
        }
    }

    private fun editBookmark(entry: BrowserLibraryEntry) {
        val titleField = createDesktopMaterialTextField(
            context,
            context.getString(R.string.browser_library_edit_title_label),
            entry.title,
        )
        val urlField = createDesktopMaterialTextField(
            context,
            context.getString(R.string.browser_library_edit_url_label),
            entry.url,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(titleField.layout, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(
                urlField.layout,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                },
            )
        }
        dialogs.showDesktopMaterialDialog(
            DesktopMaterialDialogSpec(
                title = context.getString(R.string.browser_library_edit_title),
                message = context.getString(R.string.browser_library_edit_url_hint),
                content = content,
                negativeAction = DesktopMaterialDialogAction(
                    key = "cancel",
                    label = context.getString(R.string.browser_library_cancel),
                ),
                positiveAction = DesktopMaterialDialogAction(
                    key = "save",
                    label = context.getString(R.string.browser_library_save),
                    dismissAfterClick = false,
                    onClick = { handle ->
                        val nextTitle = titleField.input.text?.toString().orEmpty().trim()
                        val nextUrl = urlField.input.text?.toString().orEmpty().trim()
                        BrowserLibraryStore.editBookmark(
                            context,
                            entry.url,
                            nextUrl,
                            nextTitle.ifEmpty { context.getString(R.string.browser_library_untitled) },
                            System.currentTimeMillis(),
                        ) { result ->
                            if (!disposed) {
                                result.fold(
                                    onSuccess = { handle.dismiss(); refresh() },
                                    onFailure = { error -> urlField.layout.error = error.message },
                                )
                            }
                        }
                    },
                ),
                preferredHeightDp = 360,
            ),
        )
    }

    private fun deleteEntry(entry: BrowserLibraryEntry) {
        val callback: (Result<Unit>) -> Unit = { result ->
            if (!disposed) {
                result.fold(
                    onSuccess = { refresh() },
                    onFailure = { error -> showError(error) },
                )
            }
        }
        if (bookmarks) {
            BrowserLibraryStore.removeBookmark(context, entry.url, callback)
        } else {
            BrowserLibraryStore.removeHistory(context, entry.url, callback)
        }
    }

    private fun showRowMenu(anchor: View, entry: BrowserLibraryEntry) {
        val items = ArrayList<KotlinDesignActionMenu.Item>(4)
        items += KotlinDesignActionMenu.Item(
            id = 1,
            label = context.getString(R.string.browser_library_open),
            iconRes = R.drawable.ic_open_24,
            onInvoke = { onOpen(entry.url, false) },
        )
        items += KotlinDesignActionMenu.Item(
            id = 2,
            label = context.getString(R.string.browser_library_open_new_tab),
            iconRes = R.drawable.ic_browser_add_24,
            onInvoke = { onOpen(entry.url, true) },
        )
        if (bookmarks) {
            items += KotlinDesignActionMenu.Item(
                id = 3,
                label = context.getString(R.string.browser_library_edit),
                iconRes = R.drawable.ic_edit_24,
                groupId = 1,
                onInvoke = { editBookmark(entry) },
            )
        }
        items += KotlinDesignActionMenu.Item(
            id = 4,
            label = context.getString(
                if (bookmarks) R.string.browser_library_delete else R.string.browser_library_delete_history,
            ),
            iconRes = R.drawable.ic_delete_24,
            groupId = 1,
            destructive = true,
            onInvoke = { deleteEntry(entry) },
        )
        KotlinDesignActionMenu.show(anchor, items)
    }

    private fun iconButton(iconRes: Int, descriptionRes: Int, onClick: () -> Unit): MaterialButton =
        MaterialButton(context).apply {
            icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, iconRes)
            iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
            gravity = Gravity.CENTER
            setTextColor(Material3Tokens.OnSurfaceVariant)
            text = null
            contentDescription = context.getString(descriptionRes)
            minWidth = dp(48)
            minHeight = dp(48)
            isAllCaps = false
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            setOnClickListener { onClick() }
        }

    private inner class EntryAdapter :
        ListAdapter<BrowserLibraryEntry, EntryHolder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EntryHolder {
            val row = LinearLayout(parent.context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(6), dp(8))
                background = Material3Tokens.ripple(android.graphics.Color.TRANSPARENT, dp(12))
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
                ellipsize = TextUtils.TruncateAt.END
            }
            val rowUrl = TextView(parent.context).apply {
                textSize = 12f
                setTextColor(Material3Tokens.OnSurfaceVariant)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            column.addView(rowTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            column.addView(
                rowUrl,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) },
            )
            row.addView(column, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val more = MaterialButton(parent.context).apply {
                icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                    parent.context,
                    R.drawable.ic_browser_more_24,
                )
                iconTint = ColorStateList.valueOf(Material3Tokens.OnSurfaceVariant)
                text = null
                contentDescription = parent.context.getString(R.string.browser_library_more)
                minWidth = dp(48)
                minHeight = dp(48)
                isAllCaps = false
                backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            }
            row.addView(more, LayoutParams(dp(48), dp(48)))
            return EntryHolder(row, rowTitle, rowUrl, more)
        }

        override fun onBindViewHolder(holder: EntryHolder, position: Int) {
            val entry = getItem(position)
            holder.title.text = entry.title.ifEmpty { context.getString(R.string.browser_library_untitled) }
            holder.url.text = entry.url
            holder.url.contentDescription = "${entry.url}，${formatTime(entry.timestamp)}"
            holder.itemView.setOnClickListener { onOpen(entry.url, false) }
            holder.more.setOnClickListener { showRowMenu(holder.more, entry) }
        }
    }

    private class EntryHolder(
        view: View,
        val title: TextView,
        val url: TextView,
        val more: MaterialButton,
    ) : RecyclerView.ViewHolder(view)

    private fun formatTime(timestamp: Long): String {
        val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "MM-dd HH:mm" else "MM-dd hh:mm a"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestamp))
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val SEARCH_DEBOUNCE_MS = 200L
        const val COMPACT_HEIGHT_DP = 220
        val DIFF = object : DiffUtil.ItemCallback<BrowserLibraryEntry>() {
            override fun areItemsTheSame(old: BrowserLibraryEntry, new: BrowserLibraryEntry): Boolean =
                old.url == new.url

            override fun areContentsTheSame(old: BrowserLibraryEntry, new: BrowserLibraryEntry): Boolean =
                old == new
        }
    }
}
