package io.github.androiddesktop.media

import android.app.Activity
import android.graphics.drawable.LayerDrawable
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/**
 * LibreCuts a510390371fae96f0b44b833c941213bba8f3570, app/src/main/res/layout/item_frame.xml
 * (MIT, assets/licenses/librecuts). Show the first retained frame rather than the file cover,
 * so two pieces of a split can have different thumbnails.
 */
internal class VideoClipStrip(
    private val activity: Activity,
    private val worker: ExecutorService,
    private val select: (Long) -> Unit,
) : RecyclerView(activity) {
    private data class Tile(val clip: VideoClip, val number: Int, val duration: String, val selected: Boolean)
    private val tiles = Tiles()
    private val frameWidth = mediaDp(68)
    private val frameHeight = mediaDp(48)
    private var mobile = false

    init {
        contentDescription = activity.getString(R.string.video_editor_clip)
        layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        tiles.setHasStableIds(true)
        adapter = tiles
        setPadding(mediaDp(8), mediaDp(4), mediaDp(4), mediaDp(4))
        // Reserve the card before the asynchronous first frame arrives. Otherwise
        // the row grows underneath the action strip after it has scrolled into view.
        minimumHeight = paddingTop + frameHeight + 2 * mediaDp(6) + paddingBottom
        clipToPadding = false
        if (AppMotion.reducedMotion(activity)) itemAnimator = null
    }

    fun setMobile(enabled: Boolean) {
        if (mobile == enabled) return
        mobile = enabled
        // Reuse decoded frames when switching between compact and full clip labels.
        tiles.notifyItemRangeChanged(0, tiles.itemCount, enabled)
    }

    fun display(project: VideoEditorProject, format: (Long) -> String) {
        val items = project.clips.mapIndexed { index, clip ->
            Tile(clip, index + 1, format(clip.outputDurationUs), clip.id == project.selectedClipId)
        }
        tiles.submitList(items) {
            val index = items.indexOfFirst { it.selected }
            if (index >= 0) {
                if (AppMotion.reducedMotion(context)) scrollToPosition(index) else smoothScrollToPosition(index)
            }
        }
    }

    private inner class Tiles : ListAdapter<Tile, ClipHolder>(object : DiffUtil.ItemCallback<Tile>() {
        override fun areItemsTheSame(oldItem: Tile, newItem: Tile) = oldItem.clip.id == newItem.clip.id
        override fun areContentsTheSame(oldItem: Tile, newItem: Tile) = oldItem == newItem
    }) {
        override fun getItemId(position: Int) = getItem(position).clip.id
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ClipHolder(MaterialCardView(activity))
        override fun onBindViewHolder(holder: ClipHolder, position: Int) = holder.bind(getItem(position))
        override fun onViewRecycled(holder: ClipHolder) = holder.clear()
    }

    private inner class ClipHolder(private val card: MaterialCardView) : RecyclerView.ViewHolder(card) {
        private val name = TextView(activity).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.MIDDLE
            textSize = 14f
        }
        private val detail = TextView(activity).apply {
            setSingleLine()
            textSize = 12f
        }
        private val frame: ImageView
        private val fallback = LayerDrawable(arrayOf(requireNotNull(activity.getDrawable(R.drawable.ic_desktop_file_video_24)).mutate())).apply {
            setLayerGravity(0, Gravity.CENTER)
            setTint(M3.OnSurfaceVariant)
        }
        private var request: Future<*>? = null
        private var current: VideoClip? = null

        init {
            card.apply {
                layoutParams = RecyclerView.LayoutParams(-2, -2).apply { marginEnd = mediaDp(6) }
                radius = mediaDp(16).toFloat()
                cardElevation = 0f
                isFocusable = true
                isClickable = true
                DesktopCapsuleControls.installPressFeedback(this)
                setOnClickListener { current?.let { select(it.id) } }
            }
            val row = mediaRow(activity).apply {
                setPadding(mediaDp(6), mediaDp(6), mediaDp(12), mediaDp(6))
                gravity = Gravity.CENTER_VERTICAL
            }
            val imageLayout = LayoutInflater.from(activity).inflate(R.layout.media_ui_item_frame, row, false)
            frame = imageLayout.findViewById(R.id.frameImageView)
            row.addView(imageLayout, LinearLayout.LayoutParams(frameWidth, frameHeight))
            val labels = mediaColumn(activity)
            labels.addView(name)
            labels.addView(detail)
            row.addView(labels, LinearLayout.LayoutParams(-2, -2).apply { marginStart = mediaDp(10) })
            card.addView(row, FrameLayout.LayoutParams(-2, -2))
        }

        fun bind(item: Tile) {
            val clip = item.clip
            card.isSelected = item.selected
            card.strokeColor = if (item.selected) M3.Primary else M3.OutlineVariant
            card.strokeWidth = mediaDp(if (item.selected) 2 else 1)
            card.setCardBackgroundColor(if (item.selected) M3.PrimaryContainer else M3.SurfaceContainerLow)
            name.maxWidth = mediaDp(if (mobile) 88 else 124)
            name.text = "${item.number} · ${clip.displayName}"
            name.setTextColor(if (item.selected) M3.OnPrimaryContainer else M3.OnSurface)
            detail.text = "${item.duration}  ${clip.speed}×"
            detail.setTextColor(if (item.selected) M3.OnPrimaryContainer else M3.OnSurfaceVariant)
            card.contentDescription = "${name.text}，${detail.text}"
            if (current?.id == clip.id && current?.uri == clip.uri && current?.startUs == clip.startUs) return
            clear()
            current = clip
            frame.setImageDrawable(fallback)
            val edge = mediaDp(96)
            request = worker.submit {
                val bitmap = try {
                    val decoder = MediaMetadataRetriever()
                    try {
                        decoder.setDataSource(activity.applicationContext, clip.uri)
                        decoder.previewFrame(clip.startUs, edge, edge)?.let { source ->
                            // Supply the exact slot aspect so LibreCuts' fitXY never stretches a frame.
                            ThumbnailUtils.extractThumbnail(
                                source, frameWidth, frameHeight, ThumbnailUtils.OPTIONS_RECYCLE_INPUT,
                            )
                        }
                    } finally {
                        decoder.release()
                    }
                } catch (failure: Exception) {
                    android.util.Log.w("VideoClipStrip", "缩略图不可用，保留片段图标 ${failure.javaClass.simpleName}")
                    null
                }
                if (bitmap != null) card.post {
                    if (current === clip) frame.setImageBitmap(bitmap) else bitmap.recycle()
                }
            }
        }

        fun clear() {
            request?.cancel(false)
            current = null
            frame.setImageDrawable(null)
        }
    }
}
