package io.github.androiddesktop.media

import android.app.Activity
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.PointerIcon
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import io.github.androiddesktop.DesktopCapsuleControls
import io.github.androiddesktop.MaterialSurfaceControls
import io.github.androiddesktop.DesktopMaterialDialogAction
import io.github.androiddesktop.DesktopMaterialDialogHost
import io.github.androiddesktop.DesktopMaterialDialogSpec
import io.github.androiddesktop.Material3Tokens
import io.github.androiddesktop.BuiltinDisplayTarget
import io.github.androiddesktop.DesktopDisplayMode
import io.github.androiddesktop.GlobalUiScale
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
) : BuiltinMediaPanel(activity), BuiltinDisplayTarget {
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
    private enum class Tool { Viewport, Crop, Color, Cutout, Output }

    internal override val workbench = MediaWorkbench(activity, canvasView, initiallyVisible = false)
    private val toolRow = mediaRow(activity)
    private val desktopTabs = toolRow.scrollingRow()
    private val rail = ScrollView(activity).apply { setBackgroundColor(Material3Tokens.SurfaceContainerLow) }
    private val desktopStyle by lazy { PintaWorkspaceStyle(activity) }
    private val selectionCursor by lazy {
        val image = activity.assets.open("media-ui-desktop/pinta/Cursor.RectangleSelect.png").use {
            requireNotNull(BitmapFactory.decodeStream(it))
        }
        // Pinta.Tools/Tools/RectangleSelectTool.cs uses this hotspot on the original texture.
        PointerIcon.create(image, 9f, 18f)
    }
    private val toolItems = listOf(
        "查看" to R.drawable.ic_center_focus_strong_24,
        activity.getString(R.string.image_editor_crop) to R.drawable.ic_crop_24,
        "调色" to R.drawable.ic_palette_24,
        "抠图" to R.drawable.ic_content_cut_24,
        "输出" to R.drawable.ic_tune_24,
    )
    private val navigation = mediaNavigation(activity, toolItems) { selectTool(Tool.entries[it]) }
    private val historyRow = mediaRow(activity)
    private val historyStrip = historyRow.scrollingRow()
    private val toolPages = android.widget.FrameLayout(activity).apply {
        background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, 20)
    }
    private val viewport = mediaRow(activity)
    private val colorTools = mediaColumn(activity)
    private val colorNames = mediaRow(activity)
    private val colorValues = mediaRow(activity)
    private val formats = mediaRow(activity)
    private val scaling = mediaRow(activity)
    private val ratios = ImageAspectSelector(activity, dialogs, {
        canvasView.sourceInfo?.let { canvasView.imageAspect }
    }, ::selectAspect)
    private val undoButton = icon(R.string.image_editor_undo, R.drawable.ic_undo_24, ::undo)
    private val redoButton = icon(R.string.image_editor_redo, R.drawable.ic_redo_24, ::redo)
    private val saveButton = materialAction(activity, activity.getString(R.string.image_editor_save_copy),
        R.drawable.ic_save_24) {
        if (exporting) cancelExport() else requestSaveCopy()
    }.asMediaPrimary()
    private val colorSlider = Slider(activity)
    private val colorValue = statusLabel(activity).apply {
        setTextColor(Material3Tokens.Primary)
        textSize = 14f
        setSingleLine()
        gravity = android.view.Gravity.CENTER
        // Keep the thumb and percentage still as the signed value changes digit count.
        minWidth = kotlin.math.ceil(paint.measureText("+100%")).toInt() + paddingLeft + paddingRight
    }
    private val progress = com.google.android.material.progressindicator.LinearProgressIndicator(activity)
    private var activeColor = 0
    private var tool = Tool.Viewport
    private var previewUpscale = 1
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
        addView(workbench, LayoutParams(-1, -1))
        val body = workbench.tools
        body.addView(mediaHeading(activity, title, status, end = saveButton))
        body.addView(progress, LinearLayout.LayoutParams(-1, mediaDp(4)))
        body.addView(mediaRow(activity).apply {
            addView(retry)
            addView(systemOpen)
        }.scrollingRow())
        retry.visibility = View.GONE
        systemOpen.visibility = View.GONE
        toolItems.forEachIndexed { index, (label, drawable) ->
            toolRow.addView(mediaOption(activity, label, drawable) {
                val next = Tool.entries[index]
                if (workbench.windowTools && !workbench.mobile) workbench.showTools(true)
                selectTool(if (next == Tool.Crop && next == tool) Tool.Viewport else next)
            })
        }
        body.addView(desktopTabs)
        workbench.installDesktopRail(rail, ::placeDesktopTools)
        workbench.installMobileBar(navigation)
        viewport.addView(icon(R.string.media_image_zoom_out, R.drawable.ic_zoom_out_24) { canvasView.zoomBy(1f / 1.35f) })
        viewport.addView(icon(R.string.image_editor_fit, R.drawable.ic_fullscreen_24, canvasView::resetView))
        viewport.addView(icon(R.string.media_image_zoom_in, R.drawable.ic_zoom_in_24) { canvasView.zoomBy(1.35f) })
        viewport.addView(icon(R.string.media_image_rotate_left, R.drawable.ic_rotate_24) { rotate(-1) }.apply {
            icon?.isAutoMirrored = true
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        })
        viewport.addView(icon(R.string.media_image_rotate_right, R.drawable.ic_rotate_24) { rotate(1) })
        viewport.addView(icon(R.string.image_editor_flip_horizontal, R.drawable.ic_flip_24) {
            commitEdit(liveState.mirrorHorizontal())
        })
        viewport.addView(icon(R.string.image_editor_flip_vertical, R.drawable.ic_flip_24) {
            commitEdit(liveState.mirrorVertical())
        }.apply { rotation = 90f })
        toolPages.addView(viewport.scrollingRow())
        toolPages.addView(mediaColumn(activity).apply {
            addView(ratios.view)
            addView(mediaRow(activity).apply {
                addView(icon(R.string.media_image_rotate_right, R.drawable.ic_rotate_24) { rotate(1) })
                addView(mediaOption(activity, "重置选区") { applyCrop(ImageCrop()) })
                addView(materialAction(activity, activity.getString(R.string.image_editor_crop_done), R.drawable.ic_check_24) {
                    selectTool(Tool.Viewport)
                })
            }.scrollingRow())
        })
        buildColorTools()
        toolPages.addView(colorTools)
        toolPages.addView(cutoutTools())
        toolPages.addView(outputTools())
        body.addView(toolPages, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = mediaDp(8)
            marginEnd = mediaDp(8)
        })
        historyRow.addView(undoButton)
        historyRow.addView(redoButton)
        historyRow.addView(mediaOption(activity, activity.getString(R.string.image_editor_reset), R.drawable.ic_refresh_24) {
            commitEdit(ImageEditState())
        })
        body.addView(historyStrip)
        selectTool(Tool.Viewport, animate = false)
        applyBuiltinMode(GlobalUiScale.mode(context))
        canvasView.onPreviewTap = { workbench.showTools(!workbench.toolsVisible) }
        canvasView.onPreviewLongPress = {
            workbench.showTools(true)
            selectTool(Tool.Color)
        }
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

    /** Pinta MainWindow.CreateDockAndPads puts the tool box before the canvas and history on the right. */
    private fun placeDesktopTools(vertical: Boolean) {
        (toolRow.parent as android.view.ViewGroup).removeView(toolRow)
        desktopTabs.visibility = if (vertical || workbench.mobile) View.GONE else View.VISIBLE
        toolRow.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val floating = vertical && workbench.windowTools
        rail.setBackgroundColor(if (floating) android.graphics.Color.TRANSPARENT else Material3Tokens.SurfaceContainerLow)
        val inset = mediaDp(if (floating) 0 else if (vertical) 4 else 8)
        toolRow.setPadding(inset, 0, inset, 0)
        toolRow.dividerDrawable = if (vertical && !floating) desktopStyle.border() else null
        toolRow.showDividers = if (vertical) LinearLayout.SHOW_DIVIDER_BEGINNING or LinearLayout.SHOW_DIVIDER_END
            else LinearLayout.SHOW_DIVIDER_NONE
        toolItems.forEachIndexed { index, (label, _) ->
            val button = toolRow.getChildAt(index) as MaterialButton
            button.contentDescription = label
            TooltipCompat.setTooltipText(button, if (vertical) label else null)
            button.text = if (vertical) "" else label
            button.iconSize = if (vertical) desktopStyle.toolSize else 0
            button.iconPadding = if (vertical) 0 else mediaDp(8)
            button.gravity = android.view.Gravity.CENTER
            button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            val padding = if (vertical) 0 else mediaDp(14)
            button.setPaddingRelative(padding, 0, padding, 0)
            button.layoutParams = LinearLayout.LayoutParams(if (vertical) -1 else -2, mediaDp(48)).apply {
                if (!vertical) marginEnd = mediaDp(4)
            }
            if (floating) button.asFloatingMediaButton()
        }
        val container = if (vertical) rail else desktopTabs
        container.addView(toolRow, FrameLayout.LayoutParams(if (vertical) -1 else -2, -2))
    }

    private fun updatePointer() {
        canvasView.pointerIcon = if (!workbench.mobile && tool == Tool.Crop) selectionCursor else null
    }

    override fun applyBuiltinMode(mode: DesktopDisplayMode) {
        val mobile = mode == DesktopDisplayMode.Android
        if (mobile == workbench.mobile) return
        workbench.applyMode(mode)
        updatePointer()
        desktopTabs.visibility = if (mobile) View.GONE else View.VISIBLE
        ratios.setMobile(mobile)
        val body = workbench.tools
        body.removeView(historyStrip)
        body.addView(historyStrip, if (mobile) body.indexOfChild(toolPages) else body.childCount)
        if (mobile) navigation.menu.getItem(tool.ordinal).isChecked = true
        workbench.reveal(toolPages)
    }

    override fun handleMobileBack(): Boolean {
        if (!workbench.mobile) return false
        when {
            !workbench.toolsVisible -> workbench.showTools(true)
            tool != Tool.Viewport -> selectTool(Tool.Viewport)
            else -> return false
        }
        return true
    }

    private fun icon(label: Int, drawable: Int, click: () -> Unit) =
        materialIconAction(activity, activity.getString(label), drawable, click)
            .also(DesktopCapsuleControls::installPressFeedback)

    private fun selectTool(next: Tool, animate: Boolean = true) {
        tool = next
        canvasView.cropMode = next == Tool.Crop
        canvasView.sampleBackground = null
        updatePointer()
        toolRow.selectMediaItem(next.ordinal)
        if (workbench.mobile) navigation.menu.getItem(next.ordinal).isChecked = true
        fun showPage() {
            for (i in 0 until toolPages.childCount) {
                toolPages.getChildAt(i).visibility = if (i == next.ordinal) View.VISIBLE else View.GONE
            }
        }
        if (animate) {
            MaterialSurfaceControls.crossFade(toolPages, ::showPage)
            workbench.reveal(toolPages)
        } else showPage()
        refreshStatus()
    }

    private fun selectAspect(ratio: Float?) {
        val info = canvasView.sourceInfo ?: return
        try {
            val crop = if (ratio == null) liveState.crop else liveState.crop.fitAspect(
                canvasView.imageAspect, ratio, 1f / info.editedWidth(liveState), 1f / info.editedHeight(liveState),
            )
            commitEdit(liveState.copy(crop = crop, cropAspect = ratio))
        } catch (failure: IllegalArgumentException) {
            ratios.sync(liveState.cropAspect)
            status.text = failure.localizedMessage
            workbench.reveal(workbench.tools.getChildAt(0))
        }
    }

    private lateinit var toleranceSlider: Slider
    private lateinit var featherSlider: Slider
    private var decodedEdit = ImageEditState()

    private fun cutoutTools() = mediaColumn(activity).apply {
        addView(mediaRow(activity).apply {
            addView(mediaOption(activity, "自动抠图") {
                canvasView.sampleBackground = null
                commitEdit(liveState.copy(cutout = (liveState.cutout ?: ImageCutout()).copy(sample = null)))
            })
            addView(mediaOption(activity, "点选背景") {
                status.text = "轻点要去掉的背景色"
                canvasView.sampleBackground = { sample ->
                    canvasView.sampleBackground = null
                    commitEdit(liveState.copy(cutout = (liveState.cutout ?: ImageCutout()).copy(sample = sample)))
                }
            })
            addView(mediaOption(activity, "清除抠图") {
                canvasView.sampleBackground = null
                commitEdit(liveState.copy(cutout = null))
            })
        }.scrollingRow())
        fun adjustment(label: String, initial: Int, change: ImageCutout.(Int) -> ImageCutout): Slider {
            val row = mediaRow(activity)
            row.addView(statusLabel(activity).apply { text = label })
            val slider = Slider(activity).apply {
                valueTo = 100f
                stepSize = 1f
                value = initial.toFloat()
                contentDescription = label
                DesktopCapsuleControls.styleCapsuleSlider(this)
                addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) = Unit
                    override fun onStopTrackingTouch(slider: Slider) {
                        commitEdit(liveState.copy(cutout = (liveState.cutout ?: ImageCutout()).change(slider.value.toInt())))
                    }
                })
            }
            row.addView(slider, LinearLayout.LayoutParams(0, mediaDp(44), 1f))
            addView(row)
            return slider
        }
        toleranceSlider = adjustment("容差", 15) { copy(tolerance = it) }
        featherSlider = adjustment("羽化", 10) { copy(feather = it) }
    }

    private fun outputTools() = mediaColumn(activity).apply {
        formats.contentDescription = activity.getString(R.string.image_editor_format)
        listOf("PNG" to "png", "JPEG" to "jpg").forEachIndexed { index, (label, extension) ->
            formats.addView(mediaOption(activity, label) {
                exportExtension = extension
                formats.selectMediaItem(index)
            })
        }
        addView(formats.scrollingRow())
        formats.selectMediaItem(0)
        scaling.contentDescription = "插值放大"
        listOf("原尺寸", "2× 插值锐化").forEachIndexed { index, label ->
            scaling.addView(mediaOption(activity, label) {
                commitEdit(liveState.copy(upscale = index + 1))
            })
        }
        addView(scaling.scrollingRow())
        scaling.selectMediaItem(0)
    }

    private fun buildColorTools() {
        val labels = listOf(R.string.image_editor_brightness, R.string.image_editor_contrast, R.string.media_saturation)
        labels.forEachIndexed { index, label ->
            colorNames.addView(mediaOption(activity, activity.getString(label)) {
                activeColor = index
                MaterialSurfaceControls.crossFade(colorValues) { syncColor() }
            })
        }
        colorTools.addView(colorNames.scrollingRow())
        colorSlider.apply {
            valueFrom = -1f
            valueTo = 1f
            value = 0f
            DesktopCapsuleControls.styleCapsuleSlider(this)
            setLabelFormatter { colorPercent(it) }
            var dragging = false
            addOnChangeListener { _, value, user ->
                if (user) {
                    liveEdit(colorState(value))
                    colorValue.text = colorPercent(value)
                    if (!dragging) commitEdit(liveState)
                }
            }
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(slider: Slider) { dragging = true }
                override fun onStopTrackingTouch(slider: Slider) {
                    dragging = false
                    commitEdit(liveState)
                }
            })
        }
        colorValues.addView(colorSlider, LinearLayout.LayoutParams(0, mediaDp(48), 1f))
        colorValues.addView(colorValue)
        colorValues.addView(icon(R.string.media_image_reset, R.drawable.ic_refresh_24) { commitEdit(colorState(0f)) })
        colorTools.addView(colorValues)
        syncColor()
    }

    private fun colorPercent(value: Float) = String.format(Locale.ROOT, "%+.0f%%", value * 100f)

    private fun colorState(offset: Float) = when (activeColor) {
        0 -> liveState.copy(brightness = offset)
        1 -> liveState.copy(contrast = 1f + offset)
        else -> liveState.copy(saturation = 1f + offset)
    }

    private fun syncColor() {
        colorNames.selectMediaItem(activeColor)
        colorSlider.contentDescription = (colorNames.getChildAt(activeColor) as MaterialButton).text
        colorSlider.value = when (activeColor) {
            0 -> liveState.brightness
            1 -> liveState.contrast - 1f
            else -> liveState.saturation - 1f
        }
        colorValue.text = colorPercent(colorSlider.value)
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

    private fun reportAspect() {
        val info = canvasView.sourceInfo ?: return
        workbench.contentAspect(info.editedWidth(liveState) * liveState.crop.width /
            (info.editedHeight(liveState) * liveState.crop.height))
    }

    private fun showState() {
        canvasView.setEditState(liveState)
        reportAspect()
        syncColor()
        ratios.sync(liveState.cropAspect)
        scaling.selectMediaItem(liveState.upscale - 1)
        val cutout = liveState.cutout
        toleranceSlider.value = (cutout?.tolerance ?: 15).toFloat()
        featherSlider.value = (cutout?.feather ?: 10).toFloat()
        formats.getChildAt(1).isEnabled = cutout == null
        if (cutout != null) {
            exportExtension = "png"
            formats.selectMediaItem(0)
        }
        val changed = decodedEdit.cutout != cutout || cutout != null &&
            (decodedEdit.crop != liveState.crop || decodedEdit.quarterTurns != liveState.quarterTurns ||
                decodedEdit.flipHorizontal != liveState.flipHorizontal || decodedEdit.flipVertical != liveState.flipVertical)
        if ((previewUpscale != liveState.upscale || changed) && canvasView.image != null) loadImage()
        updateControls(); refreshStatus()
    }

    private fun updateControls() {
        undoButton.isEnabled = history.canUndo
        redoButton.isEnabled = history.canRedo
        saveButton.isEnabled = exporting || (canvasView.image != null && onSaveCopy != null)
        progress.visibility = if (exporting) View.VISIBLE else View.GONE
        progress.isIndeterminate = exporting
        saveButton.setIconResource(if (exporting) R.drawable.ic_close_24 else R.drawable.ic_save_24)
        saveButton.text = activity.getString(if (exporting) R.string.image_editor_cancel_export else R.string.image_editor_save_copy)
    }

    private fun loadImage() {
        if (disposed) return
        val epoch = ++generation
        val snapshot = liveState
        decodedEdit = snapshot
        val previewScale = snapshot.upscale
        previewUpscale = previewScale
        val targetWidth = max(canvasView.width, 512).coerceAtMost(4096)
        val targetHeight = max(canvasView.height, 512).coerceAtMost(4096)
        decodedForWidth = canvasView.width; decodedForHeight = canvasView.height
        retry.visibility = View.GONE
        systemOpen.visibility = View.GONE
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
                if (snapshot.cutout == null) preview to info else try {
                    ImageEditEngine.cutoutPreview(preview, info, snapshot) to info
                } finally {
                    preview.recycle()
                }
            }
            main.post {
                if (disposed || epoch != generation) { result.getOrNull()?.first?.recycle(); return@post }
                result.onSuccess { (bitmap, info) ->
                    canvasView.setImage(bitmap, info)
                    reportAspect()
                    retry.visibility = View.GONE; systemOpen.visibility = View.GONE
                    ratios.sync(liveState.cropAspect)
                    updateControls(); refreshStatus()
                }.onFailure {
                    status.text = activity.getString(R.string.media_image_error) + "：" + it.localizedMessage
                    retry.visibility = View.VISIBLE
                    systemOpen.visibility = View.VISIBLE
                    workbench.showTools(true)
                    workbench.reveal(workbench.tools.getChildAt(0))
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

    override fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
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

/** Native adaptation of Pinta.Resources/Resources/style.css at 9fedfda29ef9847fa08177ff48e3630bf37f514f. */
private class PintaWorkspaceStyle(activity: Activity) {
    private val css = activity.assets.open("media-ui-desktop/pinta/style.css").bufferedReader().use { it.readText() }
    private val density = activity.resources.displayMetrics.density
    private val iconRem = css.substringAfter("-gtk-icon-size:").substringBefore("rem").trim().toFloat()
    private val rule = css.substringAfter("#workspace_layout").substringAfter("border-top:").substringBefore(';')
    private val stroke = rule.substringBefore("px").trim().toFloat()
    private val ruleAlpha = rule.substringAfter("currentColor,").substringBefore(')').trim().toFloat()
    val toolSize = (iconRem * 16 * density + 0.5f).toInt()

    fun border() = android.graphics.drawable.GradientDrawable().apply {
        setSize(1, (stroke * density + 0.5f).toInt())
        setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(Material3Tokens.OnSurface, (ruleAlpha * 255).toInt()))
    }
}
