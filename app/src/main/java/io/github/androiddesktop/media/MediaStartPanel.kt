package io.github.androiddesktop.media

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Path
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import com.google.android.material.card.MaterialCardView
import com.google.android.material.shape.MaterialShapes
import io.github.androiddesktop.AppMotion
import io.github.androiddesktop.BuiltinMaterialActions
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens as M3
import io.github.androiddesktop.R
import io.github.androiddesktop.files.FileFormatRegistry

/** Image Toolbox's SourceNotPickedWidget, sized against the managed window. */
class MediaStartPanel(
    activity: Activity,
    kind: BuiltinMediaKind,
    title: String,
    dialogs: DesktopMaterialDialogHost,
    onOpen: () -> Unit,
) : BuiltinMediaPanel(activity), BuiltinDisplayTarget {
    private var phone = GlobalUiScale.mode(activity) == DesktopDisplayMode.Android
    private var currentTitle = title
    private val mobileOpen = com.google.android.material.button.MaterialButton(activity).apply {
        setIconResource(R.drawable.ic_folder_open_24)
        setOnClickListener { onOpen() }
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        phone = mode == DesktopDisplayMode.Android
        requestLayout()
    }

    private val morph = Morph(MaterialShapes.COOKIE_4, MaterialShapes.SQUARE)
    private val path = Path()
    private val badge = ShapeDrawable(PathShape(path, 1f, 1f)).apply {
        paint.color = ColorUtils.setAlphaComponent(M3.PrimaryContainer, 204)
    }
    private val glyph = ImageView(activity).apply {
        setImageResource(when (kind) {
            BuiltinMediaKind.Audio -> R.drawable.ic_music_note_24
            BuiltinMediaKind.Video -> R.drawable.ic_desktop_file_video_24
            BuiltinMediaKind.Image -> R.drawable.ic_desktop_file_image_24
            BuiltinMediaKind.Text -> R.drawable.ic_desktop_file_description_24
        })
        imageTintList = ColorStateList.valueOf(M3.OnPrimaryContainer)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val icon = android.widget.FrameLayout(activity).apply {
        background = badge
        addView(glyph, LayoutParams(-1, -1))
    }
    private val spring = SpringAnimation(FloatValueHolder(0.2f), 0.2f).apply {
        setMinimumVisibleChange(0.001f)
        addUpdateListener { _, progress, _ -> updateShape(progress) }
    }
    private val label = TextView(activity).apply {
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
        setTextColor(M3.OnSurfaceVariant)
        maxWidth = mediaDp(240)
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
    }
    private val content = LinearLayout(activity).apply {
        gravity = Gravity.CENTER
        addView(icon, LinearLayout.LayoutParams(0, 0))
        addView(label)
    }
    private val picker = object : MaterialCardView(activity) {
        override fun dispatchSetPressed(pressed: Boolean) {
            super.dispatchSetPressed(pressed)
            val target = if (pressed) 1f else 0.2f
            if (AppMotion.reducedMotion(context)) {
                spring.cancel()
                updateShape(target)
            } else spring.animateToFinalPosition(target)
        }
    }.apply {
        strokeWidth = 0
        cardElevation = 0f
        radius = mediaDp(28).toFloat()
        setCardBackgroundColor(M3.SurfaceContainer)
        addView(content, LayoutParams(-1, -2, Gravity.CENTER))
        isFocusable = true
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onOpen()
        }
    }
    private val formats = BuiltinMaterialActions.text(activity).apply {
        setText(R.string.media_supported_formats)
        setOnClickListener {
            val extensions = if (kind == BuiltinMediaKind.Text)
                kind.extensions + FileFormatRegistry.readableDocumentExtensions else kind.extensions
            dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = activity.getString(R.string.media_supported_formats),
                message = extensions.sorted().joinToString(" · "),
                positiveAction = DesktopMaterialDialogAction("close", activity.getString(R.string.media_close)),
            ))
        }
    }

    init {
        setBackgroundColor(M3.Surface)
        addView(picker, LayoutParams(-2, -2, Gravity.CENTER))
        addView(formats, LayoutParams(-2, mediaDp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(mobileOpen, LayoutParams(-1, mediaDp(56), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = mediaDp(52)
        })
        picker.setOnLongClickListener { formats.performClick() }
        updateTitle(title)
        updateShape(0.2f)
    }

    private fun updateShape(progress: Float) {
        morph.toPath(progress.coerceIn(0f, 1f), path)
        badge.invalidateSelf()
        val scale = 1f + (1f - progress) / 8f
        icon.scaleX = scale
        icon.scaleY = scale
        glyph.scaleX = 1f / scale
        glyph.scaleY = 1f / scale
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val showOpen = phone && h >= mediaDp(320)
        mobileOpen.visibility = if (showOpen) VISIBLE else GONE
        mobileOpen.layoutParams.width = minOf(mediaDp(420), (w - mediaDp(40)).coerceAtLeast(1))
        val displayLabel = if (showOpen) currentTitle else mobileOpen.text
        if (label.text != displayLabel) label.text = displayLabel
        val large = !phone && minOf(w, h) >= mediaDp(480)
        val compact = h < mediaDp(224) || (phone && h < mediaDp(320))
        val inset = mediaDp(if (large) 24 else 4)
        val gap = mediaDp(if (large) 24 else 16)
        val cardWidth = minOf(w - mediaDp(24), mediaDp(if (large) 420 else 300)).coerceAtLeast(1)
        val room = h - mediaDp(if (compact) 8 else 104)
        val side = minOf(minOf(w, h, mediaDp(if (large) 360 else 300)) / 3,
            if (compact) cardWidth / 4 else room - 2 * inset - gap * 3 - label.lineHeight)
            .coerceAtLeast(0)
        val padding = minOf(side / 4, mediaDp(12))
        glyph.setPadding(padding, padding, padding, padding)
        icon.layoutParams.width = side
        icon.layoutParams.height = side
        content.orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        content.setPadding(inset, inset + if (compact) 0 else gap, inset, inset)
        label.setPadding(gap, gap, gap, gap)
        picker.layoutParams.width = if (phone) minOf(w - mediaDp(24), mediaDp(420)).coerceAtLeast(1) else cardWidth
        picker.setCardBackgroundColor(if (showOpen) M3.Surface else M3.SurfaceContainer)
        picker.minimumHeight = if (large) cardWidth * 250 / 420 else 0
        val showFormats = h >= mediaDp(136)
        (picker.layoutParams as LayoutParams).bottomMargin = if (showFormats) mediaDp(48) else 0
        formats.visibility = if (showFormats) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val available = when {
            mobileOpen.visibility == VISIBLE -> mobileOpen.top
            formats.visibility == VISIBLE -> formats.top
            else -> height
        }
        val centered = (height - picker.height) / 2
        val y = if (phone || height < mediaDp(224) || centered + picker.height > available)
            (available - picker.height) / 2 else centered
        picker.offsetTopAndBottom(y - picker.top)
    }

    fun updateTitle(title: String) {
        currentTitle = title
        mobileOpen.text = context.getString(R.string.media_pick_source, title)
        label.text = mobileOpen.text
        picker.contentDescription = mobileOpen.text
    }

    override fun setForeground(value: Boolean) {
        if (!value) {
            spring.cancel()
            updateShape(0.2f)
        }
    }

    override fun dispose() {
        spring.cancel()
        removeAllViews()
    }
}
