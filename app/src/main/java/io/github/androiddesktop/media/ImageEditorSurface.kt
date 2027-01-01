package io.github.androiddesktop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.exifinterface.media.ExifInterface
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import io.github.androiddesktop.Material3Tokens
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Bitmap-space pan/zoom and direct crop manipulation have no equivalent standard View. */
internal class ImageEditorSurface(context: Context) : View(context) {
    var image: Bitmap? = null
        private set
    var sourceInfo: ImageSourceInfo? = null
        private set
    var zoom = 1f
        private set
    var onTransformChanged: (() -> Unit)? = null
    var onEditChanged: ((ImageEditState, Boolean) -> Unit)? = null
    private var state = ImageEditState()
    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Material3Tokens.Primary; strokeWidth = mediaDp(2).toFloat(); style = Paint.Style.STROKE
    }
    private val guidePaint = Paint(framePaint).apply {
        color = Material3Tokens.Surface
        strokeWidth = mediaDp(1).toFloat()
        alpha = 190
    }
    private val gripPaint = Paint(framePaint).apply {
        strokeWidth = mediaDp(4).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val shadePaint = Paint().apply { color = Material3Tokens.Surface; alpha = 160 }
    private val bitmapToView = Matrix()
    private val fullImageInView = RectF()
    private val cropInView = RectF()
    private val transformedBounds = RectF()
    private val displayedBounds = RectF()
    private var rotationExif = 0
    private var rotationUser = 0
    private var panX = 0f
    private var panY = 0f
    private var dragEdges = 0
    private var dragX = 0f
    private var dragY = 0f
    private var startState = state
    private var gestureBaseState = state
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    val cropAspect get() = state.cropAspect
    var cropMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value; resetView()
        }
    val imageAspect get() = requireNotNull(sourceInfo).let { it.editedWidth(state).toFloat() / it.editedHeight(state) }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAt((zoom * detector.scaleFactor).coerceIn(1f, 8f), detector.focusX, detector.focusY)
            return true
        }
    })
    var sampleBackground: ((ImageSample) -> Unit)? = null
    var onPreviewTap: (() -> Unit)? = null
    var onPreviewLongPress: (() -> Unit)? = null

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (scaleDetector.isInProgress) return false
            panX -= distanceX; panY -= distanceY; updateMatrix(); invalidate(); onTransformChanged?.invoke()
            return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val pick = sampleBackground ?: return performClick()
            val bitmap = image ?: return false
            val inverse = Matrix()
            if (!bitmapToView.invert(inverse)) return false
            val point = floatArrayOf(e.x, e.y)
            inverse.mapPoints(point)
            val x = point[0] / bitmap.width
            val y = point[1] / bitmap.height
            if (x in 0f..1f && y in 0f..1f) pick(ImageSample(x, y))
            return true
        }
        override fun onLongPress(e: MotionEvent) { onPreviewLongPress?.invoke() }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAt(if (zoom > 1.5f) 1f else 2.5f, e.x, e.y)
            return true
        }
    })

    init {
        setBackgroundColor(Material3Tokens.SurfaceContainerLowest)
        isClickable = true; isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setImage(bitmap: Bitmap, info: ImageSourceInfo) {
        image?.recycle(); image = bitmap; sourceInfo = info
        rotationExif = when (info.orientation) {
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270
            else -> 0
        }
        updateMatrix(); invalidate()
    }

    fun setEditState(value: ImageEditState) {
        val orientationChanged = state.quarterTurns != value.quarterTurns ||
            state.flipHorizontal != value.flipHorizontal || state.flipVertical != value.flipVertical
        state = value; rotationUser = value.quarterTurns
        drawPaint.colorFilter = ImageEditEngine.colorFilter(value)
        if (orientationChanged) { panX = 0f; panY = 0f }
        updateMatrix(); invalidate()
    }

    fun zoomBy(factor: Float) = zoomAt((zoom * factor).coerceIn(1f, 8f), width / 2f, height / 2f)

    private fun zoomAt(next: Float, focusX: Float, focusY: Float) {
        if (next == zoom) return
        val ratio = next / zoom
        panX = (panX + width / 2f - focusX) * ratio + focusX - width / 2f
        panY = (panY + height / 2f - focusY) * ratio + focusY - height / 2f
        zoom = next; updateMatrix(); invalidate(); onTransformChanged?.invoke()
    }

    fun resetView() {
        zoom = 1f; panX = 0f; panY = 0f; updateMatrix(); invalidate(); onTransformChanged?.invoke()
    }

    private fun updateMatrix() {
        val bitmap = image ?: return
        val info = sourceInfo ?: return
        if (width == 0 || height == 0) return
        ImageEditEngine.transform(bitmap.width, bitmap.height, info.orientation, state, bitmapToView)
        transformedBounds.set(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
        bitmapToView.mapRect(transformedBounds)
        val fullWidth = transformedBounds.width(); val fullHeight = transformedBounds.height()
        displayedBounds.set(if (cropMode) 0f else state.crop.left * fullWidth,
            if (cropMode) 0f else state.crop.top * fullHeight,
            if (cropMode) fullWidth else state.crop.right * fullWidth,
            if (cropMode) fullHeight else state.crop.bottom * fullHeight)
        val fit = min(width / displayedBounds.width(), height / displayedBounds.height())
        val scale = fit * zoom
        val limitX = max(0f, (displayedBounds.width() * scale - width) / 2f)
        val limitY = max(0f, (displayedBounds.height() * scale - height) / 2f)
        panX = panX.coerceIn(-limitX, limitX); panY = panY.coerceIn(-limitY, limitY)
        val offsetX = (width - displayedBounds.width() * scale) / 2f - displayedBounds.left * scale + panX
        val offsetY = (height - displayedBounds.height() * scale) / 2f - displayedBounds.top * scale + panY
        bitmapToView.postScale(scale, scale); bitmapToView.postTranslate(offsetX, offsetY)
        fullImageInView.set(offsetX, offsetY, offsetX + fullWidth * scale, offsetY + fullHeight * scale)
        cropInView.set(offsetX + state.crop.left * fullWidth * scale, offsetY + state.crop.top * fullHeight * scale,
            offsetX + state.crop.right * fullWidth * scale, offsetY + state.crop.bottom * fullHeight * scale)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { updateMatrix() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = image ?: return
        if (cropMode) {
            canvas.drawBitmap(bitmap, bitmapToView, drawPaint)
            canvas.drawRect(fullImageInView.left, fullImageInView.top, fullImageInView.right, cropInView.top, shadePaint)
            canvas.drawRect(fullImageInView.left, cropInView.bottom, fullImageInView.right, fullImageInView.bottom, shadePaint)
            canvas.drawRect(fullImageInView.left, cropInView.top, cropInView.left, cropInView.bottom, shadePaint)
            canvas.drawRect(cropInView.right, cropInView.top, fullImageInView.right, cropInView.bottom, shadePaint)
            canvas.drawRect(cropInView, framePaint)
            val thirdX = cropInView.width() / 3f; val thirdY = cropInView.height() / 3f
            canvas.drawLine(cropInView.left + thirdX, cropInView.top, cropInView.left + thirdX, cropInView.bottom, guidePaint)
            canvas.drawLine(cropInView.right - thirdX, cropInView.top, cropInView.right - thirdX, cropInView.bottom, guidePaint)
            canvas.drawLine(cropInView.left, cropInView.top + thirdY, cropInView.right, cropInView.top + thirdY, guidePaint)
            canvas.drawLine(cropInView.left, cropInView.bottom - thirdY, cropInView.right, cropInView.bottom - thirdY, guidePaint)
            val arm = min(mediaDp(16).toFloat(), min(thirdX, thirdY))
            fun grip(x: Float, y: Float, dx: Float, dy: Float) {
                canvas.drawLine(x, y, x + dx, y, gripPaint)
                canvas.drawLine(x, y, x, y + dy, gripPaint)
            }
            grip(cropInView.left, cropInView.top, arm, arm)
            grip(cropInView.right, cropInView.top, -arm, arm)
            grip(cropInView.left, cropInView.bottom, arm, -arm)
            grip(cropInView.right, cropInView.bottom, -arm, -arm)
        } else {
            val checkpoint = canvas.save()
            canvas.clipRect(cropInView); canvas.drawBitmap(bitmap, bitmapToView, drawPaint)
            canvas.restoreToCount(checkpoint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (image == null) return false
        if (cropMode) return handleCrop(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
        val scaled = scaleDetector.onTouchEvent(event)
        val tapped = if (!scaleDetector.isInProgress) gestures.onTouchEvent(event) else false
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return scaled || tapped || event.actionMasked == MotionEvent.ACTION_DOWN
    }

    private fun handleCrop(event: MotionEvent): Boolean {
        val tolerance = mediaDp(24).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus(); parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                dragX = event.x; dragY = event.y; startState = state; gestureBaseState = state
                dragEdges = hitCrop(event.x, event.y, tolerance)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    val next = if (event.actionIndex == 0) 1 else 0
                    activePointerId = event.getPointerId(next)
                    dragX = event.getX(next); dragY = event.getY(next); startState = state
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragEdges != 0) {
                val pointer = event.findPointerIndex(activePointerId)
                if (pointer < 0) return true
                val dx = (event.getX(pointer) - dragX) / fullImageInView.width()
                val dy = (event.getY(pointer) - dragY) / fullImageInView.height()
                val rect = dragCrop(startState.crop, dx, dy)
                setEditState(startState.copy(crop = rect)); onEditChanged?.invoke(state, false)
                return true
            }
            MotionEvent.ACTION_UP -> {
                onEditChanged?.invoke(state, true); dragEdges = 0; activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false); performClick(); return true
            }
            MotionEvent.ACTION_CANCEL -> {
                setEditState(gestureBaseState); onEditChanged?.invoke(gestureBaseState, false)
                dragEdges = 0; activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false); return true
            }
        }
        return true
    }

    private fun hitCrop(x: Float, y: Float, tolerance: Float): Int {
        val left = abs(x - cropInView.left); val right = abs(x - cropInView.right)
        val top = abs(y - cropInView.top); val bottom = abs(y - cropInView.bottom)
        val centerInset = min(mediaDp(8).toFloat(), min(cropInView.width(), cropInView.height()) * 0.2f)
        if (cropInView.contains(x, y) && min(min(left, right), min(top, bottom)) > centerInset) return 16
        val cornerX = if (left < right) left else right
        val cornerY = if (top < bottom) top else bottom
        if (cornerX * cornerX + cornerY * cornerY <= tolerance * tolerance) {
            return (if (left < right) 1 else 2) or (if (top < bottom) 4 else 8)
        }
        val onVerticalSpan = y >= cropInView.top && y <= cropInView.bottom
        val onHorizontalSpan = x >= cropInView.left && x <= cropInView.right
        val vertical = if (onVerticalSpan && min(left, right) <= tolerance) if (left < right) 1 else 2 else 0
        val horizontal = if (onHorizontalSpan && min(top, bottom) <= tolerance) if (top < bottom) 4 else 8 else 0
        return when {
            vertical != 0 && horizontal != 0 -> if (min(left, right) < min(top, bottom)) vertical else horizontal
            vertical != 0 -> vertical
            horizontal != 0 -> horizontal
            cropInView.contains(x, y) -> 16
            else -> 0
        }
    }

    private fun dragCrop(rect: ImageCrop, dx: Float, dy: Float): ImageCrop {
        if (dragEdges == 16) {
            val x = dx.coerceIn(-rect.left, 1f - rect.right); val y = dy.coerceIn(-rect.top, 1f - rect.bottom)
            return ImageCrop(rect.left + x, rect.top + y, rect.right + x, rect.bottom + y)
        }
        val ratio = cropAspect?.div(imageAspect)
        val left = dragEdges and 1 != 0; val right = dragEdges and 2 != 0
        val top = dragEdges and 4 != 0; val bottom = dragEdges and 8 != 0
        val info = requireNotNull(sourceInfo)
        val minWidth = 1f / info.editedWidth(state)
        val minHeight = 1f / info.editedHeight(state)
        if (ratio == null) return ImageCrop(
            if (left) (rect.left + dx).coerceIn(0f, rect.right - minWidth) else rect.left,
            if (top) (rect.top + dy).coerceIn(0f, rect.bottom - minHeight) else rect.top,
            if (right) (rect.right + dx).coerceIn(rect.left + minWidth, 1f) else rect.right,
            if (bottom) (rect.bottom + dy).coerceIn(rect.top + minHeight, 1f) else rect.bottom)
        val anchorX = if (left) rect.right else if (right) rect.left else (rect.left + rect.right) / 2f
        val anchorY = if (top) rect.bottom else if (bottom) rect.top else (rect.top + rect.bottom) / 2f
        val maxWidth = if (left) anchorX else if (right) 1f - anchorX else 2f * min(anchorX, 1f - anchorX)
        val maxHeight = if (top) anchorY else if (bottom) 1f - anchorY else 2f * min(anchorY, 1f - anchorY)
        val horizontalWidth = if (left) rect.width - dx else rect.width + dx
        val verticalWidth = (rect.height + if (top) -dy else dy) * ratio
        val candidateWidth = when {
            (left || right) && (top || bottom) -> if (abs(dx) >= abs(dy) * ratio) horizontalWidth else verticalWidth
            left || right -> horizontalWidth
            else -> verticalWidth
        }
        val maximum = min(maxWidth, maxHeight * ratio)
        val width = candidateWidth.coerceIn(max(minWidth, minHeight * ratio).coerceAtMost(maximum), maximum)
        val height = width / ratio
        val x = if (left) anchorX - width else if (right) anchorX else anchorX - width / 2f
        val y = if (top) anchorY - height else if (bottom) anchorY else anchorY - height / 2f
        return ImageCrop(x.coerceAtLeast(0f), y.coerceAtLeast(0f), (x + width).coerceAtMost(1f), (y + height).coerceAtMost(1f))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> zoomBy(1.2f)
            KeyEvent.KEYCODE_MINUS -> zoomBy(1f / 1.2f)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                val dx = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -0.01f else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 0.01f else 0f
                val dy = if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -0.01f else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 0.01f else 0f
                if (cropMode) { dragEdges = 16; setEditState(state.copy(crop = dragCrop(state.crop, dx, dy))); onEditChanged?.invoke(state, true) }
                else { panX -= dx * width; panY -= dy * height; updateMatrix(); invalidate() }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ImageView"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        AccessibilityNodeInfoCompat.wrap(info).stateDescription = "${(zoom * 100).toInt()}%"
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { zoomBy(1.2f); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { zoomBy(1f / 1.2f); true }
        else -> super.performAccessibilityAction(action, arguments)
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!cropMode) onPreviewTap?.invoke()
        return true
    }

    fun release() {
        image?.recycle(); image = null; sourceInfo = null
        onTransformChanged = null; onEditChanged = null
    }
}
