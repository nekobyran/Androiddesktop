package io.github.androiddesktop.media

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R

/** View binding for the search and replace rows of Xed-Editor, revision 84bad424. */
internal class EditorSearchBar(
    private val activity: Activity,
    private val action: (Action) -> Unit,
) : LinearLayout(activity) {
    enum class Action { Count, Previous, Next, Replace, ReplaceAll, Close }
    enum class Mode { Literal, Word, Regex }

    val query = field(R.string.media_text_search_hint)
    val replacement = field(R.string.media_text_replace_hint)
    private val count = TextView(activity).apply {
        setTextColor(M3.OnSurfaceVariant)
        textSize = 14f
        setPadding(mediaDp(16), 0, mediaDp(16), 0)
        setSingleLine()
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val expand = materialIconAction(activity, context.getString(R.string.media_text_replace),
        R.drawable.ic_expand_more_24) { showReplace(!expanded) }
    private val actions = LinearLayout(activity)
    private val replaceOne = command(R.string.media_text_replace_one, Action.Replace)
    private val replaceAll = command(R.string.media_text_replace_all, Action.ReplaceAll)
    private val tally = Runnable { if (visibility == VISIBLE) action(Action.Count) }
    private var expanded = false
    var ignoreCase = false
        private set
    var mode = Mode.Literal
        private set

    init {
        orientation = VERTICAL
        visibility = GONE
        setPadding(0, mediaDp(8), 0, mediaDp(8))
        val first = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(mediaDp(8), 0, mediaDp(8), 0)
        }
        first.addView(expand, square())
        val input = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = M3.surface(M3.SurfaceContainerHighest, mediaDp(12))
            addView(query, LayoutParams(0, -1, 1f))
            addView(materialIconAction(activity, context.getString(R.string.text_search_options),
                R.drawable.ic_browser_more_24) { showOptions(getChildAt(1)) },
                LayoutParams(mediaDp(42), -1))
        }
        first.addView(input, LayoutParams(0, mediaDp(42), 1f).apply {
            marginStart = mediaDp(8)
            marginEnd = mediaDp(8)
        })
        first.addView(materialIconAction(activity, context.getString(R.string.media_close),
            R.drawable.ic_close_24) { action(Action.Close) }, square())
        addView(first, LayoutParams(-1, mediaDp(48)))
        replacement.background = M3.surface(M3.SurfaceContainerHighest, mediaDp(12))
        addView(replacement, LayoutParams(-1, mediaDp(42)).apply {
            marginStart = mediaDp(64)
            marginEnd = mediaDp(64)
            topMargin = mediaDp(2)
        })
        actions.setPadding(mediaDp(8), 0, mediaDp(8), 0)
        actions.addView(command(R.string.text_search_previous, Action.Previous))
        actions.addView(command(R.string.media_text_find_next, Action.Next))
        actions.addView(replaceOne)
        actions.addView(replaceAll)
        val footer = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        footer.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(actions)
        }, LayoutParams(0, -1, 1f))
        footer.addView(count)
        addView(footer, LayoutParams(-1, mediaDp(48)).apply { topMargin = mediaDp(2) })
        query.doAfterTextChanged { changed() }
        query.setOnEditorActionListener { _, id, _ ->
            when (id) {
                EditorInfo.IME_ACTION_NEXT -> replacement.requestFocus()
                EditorInfo.IME_ACTION_SEARCH -> { action(Action.Next); true }
                else -> false
            }
        }
        replacement.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_DONE) { action(Action.Replace); true } else false
        }
        showReplace(false)
        changed()
    }

    private fun square() = LayoutParams(mediaDp(48), mediaDp(48))

    private fun field(label: Int) = TextInputEditText(activity).apply {
        hint = context.getString(label)
        setSingleLine()
        textSize = 16f
        background = null
        setPadding(mediaDp(12), 0, mediaDp(8), 0)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setTextColor(M3.OnSurface)
        setHintTextColor(M3.OnSurfaceVariant)
        imeOptions = EditorInfo.IME_ACTION_DONE
    }

    private fun command(label: Int, type: Action): MaterialButton = BuiltinMaterialActions.text(activity).apply {
        setText(label)
        setOnClickListener { action(type) }
    }

    fun showReplace(show: Boolean) {
        expanded = show
        expand.rotation = if (show) 180f else 0f
        expand.contentDescription = context.getString(if (show) R.string.text_hide_replace else R.string.media_text_replace)
        val state = if (show) VISIBLE else GONE
        if (!show && replacement.hasFocus()) query.requestFocus()
        replacement.visibility = state
        replaceOne.visibility = state
        replaceAll.visibility = state
        query.imeOptions = if (show) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_SEARCH
    }

    private fun showOptions(anchor: View) {
        PopupMenu(activity, anchor).apply {
            menu.add(0, 1, 0, R.string.text_ignore_case).apply { isCheckable = true; isChecked = ignoreCase }
            menu.add(0, 2, 1, R.string.text_regex).apply { isCheckable = true; isChecked = mode == Mode.Regex }
            menu.add(0, 3, 2, R.string.text_word).apply { isCheckable = true; isChecked = mode == Mode.Word }
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> ignoreCase = !ignoreCase
                    2 -> mode = if (mode == Mode.Regex) Mode.Literal else Mode.Regex
                    3 -> mode = if (mode == Mode.Word) Mode.Literal else Mode.Word
                }
                changed()
                true
            }
            show()
        }
    }

    private fun changed() {
        val enabled = !query.text.isNullOrEmpty()
        for (i in 0 until actions.childCount) actions.getChildAt(i).isEnabled = enabled
        showCount(0, 0)
        refresh()
    }

    fun refresh() {
        removeCallbacks(tally)
        if (visibility == VISIBLE && !query.text.isNullOrEmpty()) postDelayed(tally, 120)
    }

    fun showCount(index: Int, total: Int, invalid: Boolean = false) {
        query.setTextColor(if (invalid) M3.Error else M3.OnSurface)
        count.text = if (invalid) context.getString(R.string.text_invalid_regex) else "$index/$total"
        count.setTextColor(if (invalid) M3.Error else M3.OnSurfaceVariant)
    }
}
