package io.github.androiddesktop.media

import android.app.Activity
import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.R
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlin.math.max

/** Android owns codecs and pixel transforms; this panel owns the hosted editor interaction. */
class NativeImageViewerPanel(
    private val activity: Activity,
    private val dialogs: DesktopMaterialDialogHost,
    private val source: Uri,
    private val title: String,
    private val onSaveCopy: ((NativeImageViewerPanel, String) -> Unit)? = null,
) : BuiltinMediaPanel(activity) {
    private val backgroundWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "androiddesktop-image-editor").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val history = ImageEditHistory()
    private var liveState = history.state
    private var savedState = liveState
    private val canvasView = ImageEditorSurface(activity).apply { contentDescription = title }
    private val status = statusLabel(activity)
    private val retry = materialAction(activity, activity.getString(R.string.media_retry)) { loadImage() }
    /** 需求 10：非常见编码/容器（如 RAW、PSD）解码失败时，直接交给系统已安装应用。 */
    private val systemOpen = materialAction(activity, "用系统应用打开") {
        if (!openMediaWithSystemApp(activity, source, title)) {
            status.text = "没有可用的系统应用打开此图片"
        }
    }
    private val layout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private lateinit var saveButton: MaterialButton
    private lateinit var undoButton: MaterialButton
    private lateinit var redoButton: MaterialButton
    private lateinit var cropButton: MaterialButton
    private lateinit var brightness: Slider
    private lateinit var contrast: Slider
    private lateinit var saturation: Slider
    private val previewControls = mutableListOf<View>()
    private var controlsVisible = true
    private lateinit var adjustments: LinearLayout
    private lateinit var aspectInput: MaterialAutoCompleteTextView
    private lateinit var upscaleInput: MaterialAutoCompleteTextView
    private var previewUpscale = 1
    private var syncingControls = false
    private var generation = 0
    private var disposed = false
    private var foreground = true
    private var decodedForWidth = 0
    private var decodedForHeight = 0
    private var exporting = false
    private var exportCancellation = MediaExportCancellation()
    private var pendingAfterSave: (() -> Unit)? = null
    private var exportExtension = "png"
    private val requestedReload = Runnable { if (foreground && !disposed) loadImage() }
    val editState get() = liveState
    val isExporting get() = exporting
    override val hasUnsavedChanges get() = !liveState.samePixels(savedState)

    init {
        setBackgroundColor(Material3Tokens.Surface)
        addView(layout, LayoutParams(-1, -1))
        val toolbar = toolStrip(activity)
        saveButton = materialAction(activity, activity.getString(R.string.image_editor_save_copy),
            io.github.androiddesktop.R.drawable.ic_save_24) { if (exporting) cancelExport() else requestSaveCopy() }
        toolbar.addView(saveButton)
        cropButton = icon(toolbar, R.string.image_editor_crop, R.drawable.ic_crop_24) {
            canvasView.cropMode = !canvasView.cropMode
            cropButton.isChecked = canvasView.cropMode
            cropButton.contentDescription = activity.getString(
                if (canvasView.cropMode) R.string.image_editor_crop_done else R.string.image_editor_crop)
            refreshStatus()
        }.apply { isCheckable = true }
        icon(toolbar, R.string.media_image_rotate_left, io.github.androiddesktop.R.drawable.ic_rotate_24) { rotate(-1) }
        icon(toolbar, R.string.media_image_rotate_right, io.github.androiddesktop.R.drawable.ic_rotate_24) { rotate(1) }
        icon(toolbar, R.string.image_editor_flip_horizontal, R.drawable.ic_flip_24) {
            commitEdit(liveState.mirrorHorizontal())
        }
        icon(toolbar, R.string.image_editor_flip_vertical, R.drawable.ic_flip_24) {
            commitEdit(liveState.mirrorVertical())
        }.rotation = 90f
        undoButton = icon(toolbar, R.string.image_editor_undo, R.drawable.ic_undo_24) { undo() }
        redoButton = icon(toolbar, R.string.image_editor_redo, R.drawable.ic_redo_24) { redo() }
        icon(toolbar, R.string.image_editor_reset, R.drawable.ic_refresh_24) { commitEdit(ImageEditState()) }
        icon(toolbar, R.string.media_image_zoom_in, io.github.androiddesktop.R.drawable.ic_zoom_in_24) { canvasView.zoomBy(1.35f) }
        icon(toolbar, R.string.media_image_zoom_out, io.github.androiddesktop.R.drawable.ic_zoom_out_24) { canvasView.zoomBy(1f / 1.35f) }
        icon(toolbar, R.string.image_editor_fit, R.drawable.ic_fullscreen_24) { canvasView.resetView() }

        adjustments = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        icon(toolbar, R.string.image_editor_brightness, R.drawable.ic_tune_24) {
            if (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()) {
                TransitionManager.beginDelayedTransition(layout, AutoTransition().apply { duration = 180 })
            }
            adjustments.visibility = if (adjustments.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        layout.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(toolbar)
            previewControls += this
        }, LinearLayout.LayoutParams(-1, mediaDp(56)))

        val options = toolStrip(activity)
        aspectInput = choice(options, activity.getString(R.string.image_editor_aspect),
            listOf(activity.getString(R.string.image_editor_free), "1:1", "4:3", "16:9")) { index ->
            val ratio = listOf(null, 1f, 4f / 3f, 16f / 9f)[index]
            if (ratio != null && canvasView.image != null) {
                val info = requireNotNull(canvasView.sourceInfo)
                try {
                    val crop = liveState.crop.fitAspect(canvasView.imageAspect, ratio,
                        1f / info.editedWidth(liveState), 1f / info.editedHeight(liveState))
                    commitEdit(liveState.copy(crop = crop, cropAspect = ratio)); canvasView.cropMode = true; cropButton.isChecked = true
                } catch (failure: IllegalArgumentException) {
                    aspectInput.setText(activity.getString(R.string.image_editor_free), false)
                    commitEdit(liveState.copy(cropAspect = null)); status.text = failure.localizedMessage
                }
            } else commitEdit(liveState.copy(cropAspect = ratio))
        }
        choice(options, activity.getString(R.string.image_editor_format), listOf("PNG", "JPEG")) {
            exportExtension = if (it == 0) "png" else "jpg"
        }
        layout.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false; addView(options, LayoutParams(-2, -2)); previewControls += this
        }, LinearLayout.LayoutParams(-1, -2))
        brightness = adjustment(adjustments, R.string.image_editor_brightness, -1f, 1f, 0f) {
            liveEdit(liveState.copy(brightness = it))
        }
        contrast = adjustment(adjustments, R.string.image_editor_contrast, 0f, 2f, 1f) {
            liveEdit(liveState.copy(contrast = it))
        }
        upscaleInput = choice(adjustments, "插值放大", listOf("原尺寸", "2× 插值锐化")) { index ->
            commitEdit(liveState.copy(upscale = if (index == 0) 1 else 2))
        }
        saturation = adjustment(adjustments, R.string.media_saturation, 0f, 2f, 1f) {
            liveEdit(liveState.copy(saturation = it))
        }
        layout.addView(adjustments)
        layout.addView(canvasView, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(status, LinearLayout.LayoutParams(-1, -2))
        layout.addView(retry, LinearLayout.LayoutParams(-1, mediaDp(48)))
        retry.visibility = View.GONE
        layout.addView(systemOpen, LinearLayout.LayoutParams(-1, mediaDp(48)))
        systemOpen.visibility = View.GONE
        previewControls += status
        canvasView.onPreviewTap = { setPreviewControlsVisible(!controlsVisible) }
        canvasView.onPreviewLongPress = { setPreviewControlsVisible(true); adjustments.visibility = View.VISIBLE }
        canvasView.onTransformChanged = { refreshStatus() }
        canvasView.onEditChanged = { state, finished ->
            if (finished) commitEdit(state) else liveEdit(state)
        }
        canvasView.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val width = r - l; val height = b - t
            if (width > 0 && height > 0 && foreground && !disposed &&
                (decodedForWidth == 0 || width > decodedForWidth * 1.7f || height > decodedForHeight * 1.7f)) {
                removeCallbacks(requestedReload); postDelayed(requestedReload, 300)
            }
        }
        updateControls()
        refreshStatus()
    }

    private fun icon(toolbar: LinearLayout, label: Int, drawable: Int, click: () -> Unit) =
        materialIconAction(activity, activity.getString(label), drawable, click).also { toolbar.addView(it) }

    private fun choice(parent: LinearLayout, label: String, values: List<String>, selected: (Int) -> Unit):
        MaterialAutoCompleteTextView {
        val input = MaterialAutoCompleteTextView(activity).apply {
            inputType = 0; contentDescription = label
            setAdapter(ArrayAdapter(activity, android.R.layout.simple_dropdown_item_1line, values))
            setText(values.first(), false)
            setOnItemClickListener { _, _, index, _ -> selected(index) }
        }
        parent.addView(TextInputLayout(activity).apply {
            hint = label
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            boxStrokeColor = Material3Tokens.Outline
            val corner = mediaDp(io.github.androiddesktop.MaterialSurfaceControls.CORNER_DP).toFloat()
            setBoxCornerRadii(corner, corner, corner, corner)
            addView(input)
        }, LinearLayout.LayoutParams(mediaDp(150), mediaDp(64)).apply { marginEnd = mediaDp(8) })
        return input
    }

    private fun adjustment(parent: LinearLayout, label: Int, from: Float, to: Float, initial: Float,
        changed: (Float) -> Unit): Slider {
        parent.addView(statusLabel(activity).apply { text = activity.getString(label) })
        var trackingTouch = false
        return Slider(activity).apply {
            valueFrom = from; valueTo = to; value = initial
            contentDescription = activity.getString(label)
            addOnChangeListener { _, value, user -> if (user && !syncingControls) {
                changed(value)
                if (!trackingTouch) commitEdit(liveState)
            } }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) { trackingTouch = true }
                override fun onStopTrackingTouch(slider: Slider) { trackingTouch = false; commitEdit(liveState) }
            })
            parent.addView(this, LinearLayout.LayoutParams(-1, mediaDp(40)))
        }
    }

    fun rotate(turns: Int) {
        commitEdit(liveState.rotate(turns))
    }

    fun applyCrop(crop: ImageCrop) = commitEdit(liveState.copy(crop = crop, cropAspect = null))
    fun adjustColors(brightness: Float, contrast: Float) =
        commitEdit(liveState.copy(brightness = brightness, contrast = contrast))
    fun undo() { liveState = history.undo(); showState() }
    fun redo() { liveState = history.redo(); showState() }

    private fun commitEdit(state: ImageEditState) {
        history.commit(state); liveState = history.state; showState()
    }

    private fun liveEdit(state: ImageEditState) {
        liveState = state
        canvasView.setEditState(state)
        refreshStatus()
    }

    private fun showState() {
        canvasView.setEditState(liveState)
        syncingControls = true
        brightness.value = liveState.brightness; contrast.value = liveState.contrast; saturation.value = liveState.saturation
        aspectInput.setText(when (liveState.cropAspect) {
            1f -> "1:1"
            4f / 3f -> "4:3"
            16f / 9f -> "16:9"
            else -> activity.getString(R.string.image_editor_free)
        }, false)
        upscaleInput.setText(if (liveState.upscale == 1) "原尺寸" else "2× 插值锐化", false)
        syncingControls = false
        if (previewUpscale != liveState.upscale && canvasView.image != null) loadImage()
        updateControls(); refreshStatus()
    }

    private fun updateControls() {
        undoButton.isEnabled = history.canUndo
        redoButton.isEnabled = history.canRedo
        saveButton.isEnabled = exporting || (canvasView.image != null && onSaveCopy != null)
        saveButton.text = activity.getString(if (exporting) R.string.image_editor_cancel_export else R.string.image_editor_save_copy)
    }

    private fun loadImage() {
        if (disposed) return
        val epoch = ++generation
        val previewScale = liveState.upscale
        previewUpscale = previewScale
        val targetWidth = max(canvasView.width, 512).coerceAtMost(4096)
        val targetHeight = max(canvasView.height, 512).coerceAtMost(4096)
        decodedForWidth = canvasView.width; decodedForHeight = canvasView.height
        retry.visibility = View.GONE
        status.text = activity.getString(R.string.media_image_loading)
        val context = activity.applicationContext
        backgroundWorker.execute {
            val result = runCatching {
                val info = ImageEditEngine.readInfo(context, source)
                var sample = 1
                while (info.width / sample > targetWidth * 2 || info.height / sample > targetHeight * 2 ||
                    info.width.toLong() * info.height / sample / sample > 6_000_000 / (previewScale * previewScale)) sample *= 2
                val bitmap = context.contentResolver.openInputStream(source).use { stream ->
                    BitmapFactory.decodeStream(stream ?: throw FileNotFoundException(source.toString()), null,
                        BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 })
                } ?: throw IllegalArgumentException("无法解码图片")
                val preview = if (previewScale == 2) {
                    val enlarged = android.graphics.Bitmap.createBitmap(bitmap.width * 2, bitmap.height * 2, android.graphics.Bitmap.Config.ARGB_8888)
                    android.graphics.Canvas(enlarged).drawBitmap(bitmap, null,
                        android.graphics.Rect(0, 0, enlarged.width, enlarged.height),
                        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                    bitmap.recycle()
                    ImageEditEngine.sharpenInterpolation(enlarged) { if (Thread.currentThread().isInterrupted) throw CancellationException() }
                    enlarged
                } else bitmap
                preview to info
            }
            main.post {
                if (disposed || epoch != generation) { result.getOrNull()?.first?.recycle(); return@post }
                result.onSuccess { (bitmap, info) ->
                    canvasView.setImage(bitmap, info)
                    retry.visibility = View.GONE; systemOpen.visibility = View.GONE
                    updateControls(); refreshStatus()
                }.onFailure {
                    status.text = activity.getString(R.string.media_image_error) + "：" + it.localizedMessage
                    retry.visibility = View.VISIBLE
                    systemOpen.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun refreshStatus() {
        val info = canvasView.sourceInfo
        if (exporting) { status.text = activity.getString(R.string.image_editor_exporting); return }
        status.text = if (info != null) {
            val width = (info.editedWidth(liveState) * liveState.crop.width).toInt() * liveState.upscale
            val height = (info.editedHeight(liveState) * liveState.crop.height).toInt() * liveState.upscale
            "$width × $height  ·  " + String.format(Locale.ROOT, "%.1f×", canvasView.zoom) + "  ·  " +
                activity.getString(if (canvasView.cropMode) R.string.image_editor_crop_hint
                    else if (hasUnsavedChanges) R.string.image_editor_edited else R.string.media_image_gesture)
        } else activity.getString(R.string.media_image_loading)
    }

    private fun requestSaveCopy(after: (() -> Unit)? = null) {
        if (disposed || exporting || canvasView.image == null) return
        commitEdit(liveState)
        pendingAfterSave = after
        onSaveCopy?.invoke(this, title.substringBeforeLast('.', title) + "-edited." + exportExtension)
    }

    fun cancelSaveCopySelection() { pendingAfterSave = null }

    fun completeSaveCopy(target: Uri, after: () -> Unit = {}) {
        if (disposed || exporting) return
        commitEdit(liveState)
        val snapshot = liveState
        val closeAfter = pendingAfterSave
        pendingAfterSave = null
        val cancellation = MediaExportCancellation()
        exportCancellation = cancellation; exporting = true; updateControls(); refreshStatus()
        val context = activity.applicationContext
        backgroundWorker.execute {
            val result = runCatching { ImageEditEngine.export(context, source, snapshot, target, cancellation) }
            main.post {
                if (disposed) return@post
                exporting = false; updateControls()
                result.onSuccess {
                    savedState = snapshot
                    status.text = activity.getString(R.string.image_editor_exported, it.width, it.height)
                    if (!hasUnsavedChanges) { after(); closeAfter?.invoke() }
                }.onFailure {
                    status.text = if (it is CancellationException) activity.getString(R.string.image_editor_export_cancelled)
                        else activity.getString(R.string.image_editor_export_failed, it.localizedMessage ?: it.javaClass.simpleName)
                }
            }
        }
    }

    fun cancelExport() { exportCancellation.cancel() }

    override fun confirmClose(close: () -> Unit) {
        if (exporting) {
            dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
                title = activity.getString(R.string.image_editor_export_busy),
                negativeAction = DesktopMaterialDialogAction("continue", activity.getString(R.string.image_editor_continue_export)),
                positiveAction = DesktopMaterialDialogAction("cancel-close", activity.getString(R.string.image_editor_cancel_close)) {
                    cancelExport(); close()
                }))
        } else if (!hasUnsavedChanges) close()
        else dialogs.showDesktopMaterialDialog(DesktopMaterialDialogSpec(
            title = activity.getString(R.string.image_editor_close_title),
            negativeAction = DesktopMaterialDialogAction("cancel", activity.getString(R.string.media_text_close_cancel)),
            neutralAction = DesktopMaterialDialogAction("discard", activity.getString(R.string.image_editor_discard)) { close() },
            positiveAction = DesktopMaterialDialogAction("save", activity.getString(R.string.image_editor_save_close)) {
                requestSaveCopy(close)
            }))
    }

    private fun setPreviewControlsVisible(visible: Boolean) {
        controlsVisible = visible
        if (!visible) adjustments.visibility = View.GONE
        previewControls.forEach { view ->
            view.animate().cancel()
            if (visible) view.visibility = View.VISIBLE
            if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
                view.alpha = if (visible) 1f else 0f
                if (!visible) view.visibility = View.GONE
            } else view.animate().alpha(if (visible) 1f else 0f).setDuration(180).withEndAction {
                if (!controlsVisible) view.visibility = View.GONE
            }.start()
        }
    }

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (!value) setPreviewControlsVisible(false)
        if (!value) { removeCallbacks(requestedReload); generation++ }
        else if (canvasView.image == null) { removeCallbacks(requestedReload); postDelayed(requestedReload, 100) }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true; generation++; exportCancellation.cancel()
        pendingAfterSave = null; removeCallbacks(requestedReload)
        backgroundWorker.shutdownNow(); canvasView.release(); removeAllViews()
    }
}
