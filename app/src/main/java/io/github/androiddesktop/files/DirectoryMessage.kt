package io.github.androiddesktop.files

import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.androiddesktop.R

/** DocumentsUI shares this layout between folder and search results. */
internal class DirectoryMessage(context: Context, query: String) : FrameLayout(context) {
    private val content = LayoutInflater.from(context)
        .inflate(R.layout.item_doc_inflated_message_content, this, false)
    private val art = content.findViewById<ImageView>(R.id.artwork)
    private val label = content.findViewById<TextView>(R.id.message)
    private val originalLimit = art.maxHeight
    private val labelParams = label.layoutParams as MarginLayoutParams
    private val bottom = labelParams.bottomMargin

    init {
        (content.layoutParams as LayoutParams).gravity = Gravity.CENTER
        addView(content)
        art.setImageResource(if (query.isEmpty()) R.drawable.empty_m3 else R.drawable.empty_search)
        label.text = if (query.isEmpty()) context.getString(R.string.directory_empty)
            else context.getString(R.string.directory_no_results, query)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // A floating picker can leave less height than DocumentsUI's artwork alone.
        label.measure(widthMeasureSpec, MeasureSpec.UNSPECIFIED)
        val margins = art.layoutParams as MarginLayoutParams
        val room = MeasureSpec.getSize(heightMeasureSpec) - label.measuredHeight -
            margins.topMargin - margins.bottomMargin - bottom
        val compact = room < bottom * 2
        art.visibility = if (compact) GONE else VISIBLE
        labelParams.bottomMargin = if (compact) 0 else bottom
        if (!compact) art.maxHeight = minOf(originalLimit, room)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
