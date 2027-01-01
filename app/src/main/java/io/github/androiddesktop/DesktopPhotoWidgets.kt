package io.github.androiddesktop

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import io.github.androiddesktop.media.BuiltinMediaKind
import io.github.androiddesktop.media.ImageEditEngine
import io.github.androiddesktop.media.ImageEditState
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class DesktopPhotoWidgets(private val owner: MainActivity.DesktopHost) {
    private val activity = owner.hostActivity
    private val layer get() = owner.desktopWidgetLayer
    private val preferences = activity.getSharedPreferences("desktop-photo-widgets", 0)
    private val worker = Executors.newSingleThreadExecutor()
    private val cards = linkedMapOf<String, Photo>()
    private var running = false
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()

    fun restore() {
        val data = JSONArray(preferences.getString("widgets", "[]"))
        repeat(data.length()) { attach(data.getJSONObject(it)) }
    }

    fun pick(id: String? = null) {
        owner.officeFilePicker.openMultiple("选择一张或多张图片", BuiltinMediaKind.Image.extensions) { selection ->
            val uris = selection.map { it.uri }.distinct()
            if (id == null) add(uris) else cards[id]?.replace(uris)
        }
    }

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!owner.customization.desktopCardsEnabled) {
            val updated = owner.customization.copy(desktopCardsEnabled = true)
            owner.customizationStore.save(updated)
            owner.applyDesktopCustomization(updated)
        }
        val slot = initialPosition()
        attach(JSONObject().put("id", UUID.randomUUID().toString())
            .put("images", JSONArray(uris.map(Uri::toString)))
            .put("x", slot.first).put("y", slot.second)
            .put("w", dp(200)).put("h", dp(152))
            .put("seconds", 10))
        save()
    }

    private fun initialPosition(): Pair<Int, Int> {
        val occupied = mutableListOf<android.graphics.Rect>()
        val origin = IntArray(2).also(layer::getLocationOnScreen)
        fun include(view: View) {
            val rect = android.graphics.Rect()
            if (!view.getGlobalVisibleRect(rect)) return
            rect.offset(-origin[0] - layer.paddingLeft, -origin[1] - layer.paddingTop)
            occupied.add(rect)
        }
        owner.desktopItemHost.selectionViews().values.forEach(::include)
        repeat(layer.childCount) { include(layer.getChildAt(it)) }
        val w = (layer.width - layer.paddingLeft - layer.paddingRight - dp(200)).coerceAtLeast(0)
        val h = (layer.height - layer.paddingTop - layer.paddingBottom - dp(152)).coerceAtLeast(0)
        val step = dp(20).coerceAtLeast(1)
        val candidate = android.graphics.Rect()
        for (y in 0..h step step) for (x in 0..w step step) {
            candidate.set(x, y, x + dp(200), y + dp(152))
            if (occupied.none { android.graphics.Rect.intersects(it, candidate) }) return x to y
        }
        return w / 2 to h / 2
    }

    private fun attach(data: JSONObject) {
        val card = Photo(data)
        cards[card.photoId] = card
        layer.addView(card, FrameLayout.LayoutParams(dp(200), dp(152)))
        card.post {
            card.fit()
            card.display()
        }
    }

    fun layout() = cards.values.forEach { it.fit() }
    fun start() {
        running = true
        cards.values.forEach { it.schedule() }
    }
    fun stop() {
        running = false
        cards.values.forEach { it.schedule() }
    }
    fun dispose() {
        stop()
        cards.clear()
        worker.shutdownNow()
    }

    private fun save() {
        val data = JSONArray()
        cards.values.forEach { data.put(it.data) }
        preferences.edit().putString("widgets", data.toString()).apply()
    }

    private inner class Photo(val data: JSONObject) : FrameLayout(activity) {
        val photoId = data.getString("id")
        private val image = ImageView(context)
        private val hint = TextView(context).apply {
            gravity = Gravity.CENTER
            text = "图片不可用，长按重新选择"
            setTextColor(Material3Tokens.OnSurface)
            visibility = GONE
        }
        private val next = Runnable { advance() }
        private var generation = 0
        private val images get() = data.getJSONArray("images")
        private val index get() = data.optInt("index", 0) % images.length()
        private val grip = ImageView(context).apply {
            setImageResource(R.drawable.ic_fullscreen_24)
            setPadding(dp(7), dp(7), dp(7), dp(7))
            imageTintList = android.content.res.ColorStateList.valueOf(Material3Tokens.OnSurface)
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(18))
            contentDescription = "拖动调整图片大小"
            visibility = GONE
        }

        init {
            background = Material3Tokens.surface(Material3Tokens.SurfaceContainer, dp(2))
            clipToOutline = true
            addView(image, LayoutParams(-1, -1))
            addView(hint, LayoutParams(-1, -1))
            addView(grip, LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END))
            setOnClickListener {
                if (grip.visibility == VISIBLE) grip.visibility = GONE
                else if (images.length() > 1) advance()
                else owner.openBuiltinMedia(BuiltinMediaKind.Image, Uri.parse(images.getString(index)), "图片")
            }
            setOnLongClickListener {
                menu()
                true
            }
            setOnContextClickListener {
                menu()
                true
            }
            drag(this, false)
            drag(grip, true)
        }

        fun replace(uris: List<Uri>) {
            if (uris.isEmpty()) return
            data.put("images", JSONArray(uris.map(Uri::toString))).put("index", 0)
            save()
            display()
        }

        fun fit() {
            val w = layer.width - layer.paddingLeft - layer.paddingRight
            val h = layer.height - layer.paddingTop - layer.paddingBottom
            if (w <= 0 || h <= 0) return
            val params = layoutParams as LayoutParams
            val before = listOf(params.width, params.height, params.leftMargin, params.topMargin)
            params.width = data.getInt("w").coerceIn(minOf(dp(72), w), w)
            params.height = data.getInt("h").coerceIn(minOf(dp(72), h), h)
            params.leftMargin = data.getInt("x").coerceIn(0, w - params.width)
            params.topMargin = data.getInt("y").coerceIn(0, h - params.height)
            if (before != listOf(params.width, params.height, params.leftMargin, params.topMargin)) requestLayout()
        }

        private fun drag(view: View, resizing: Boolean) {
            val slop = ViewConfiguration.get(context).scaledTouchSlop
            var startX = 0f
            var startY = 0f
            var originX = 0
            var originY = 0
            var moved = false
            view.isClickable = true
            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val params = layoutParams as LayoutParams
                        startX = event.rawX
                        startY = event.rawY
                        originX = if (resizing) width else params.leftMargin
                        originY = if (resizing) height else params.topMargin
                        moved = false
                        parent.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        if (!moved && hypot(dx, dy) <= slop) return@setOnTouchListener false
                        moved = true
                        view.cancelLongPress()
                        view.isPressed = false
                        data.put(if (resizing) "w" else "x", originX + dx.roundToInt())
                        data.put(if (resizing) "h" else "y", originY + dy.roundToInt())
                        fit()
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                        parent.requestDisallowInterceptTouchEvent(false)
                        if (moved) {
                            val params = layoutParams as LayoutParams
                            data.put("x", params.leftMargin).put("y", params.topMargin)
                                .put("w", params.width).put("h", params.height)
                            save()
                            if (resizing) display()
                        }
                    }
                }
                moved
            }
        }

        fun schedule() {
            removeCallbacks(next)
            val seconds = data.getInt("seconds")
            if (running && seconds > 0 && images.length() > 1) postDelayed(next, seconds * 1000L)
        }

        private fun advance() {
            data.put("index", (index + 1) % images.length())
            display()
        }

        fun display() {
            if (cards[photoId] !== this) return
            val uri = Uri.parse(images.getString(index))
            val epoch = ++generation
            contentDescription = "图片组件 · ${index + 1}/${images.length()}"
            image.scaleType = if (data.optBoolean("fit")) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            val target = maxOf(width, height, dp(220))
            worker.execute {
                val result = runCatching {
                    val info = ImageEditEngine.readInfo(activity, uri)
                    var sample = 1
                    while (maxOf(info.width, info.height) / sample > target * 2 ||
                        info.width.toLong() * info.height / sample / sample > 4_000_000) sample *= 2
                    val raw = activity.contentResolver.openInputStream(uri).use {
                        requireNotNull(BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }))
                    }
                    val matrix = ImageEditEngine.transform(raw.width, raw.height, info.orientation, ImageEditState())
                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                        if (it !== raw) raw.recycle()
                    }
                }
                activity.runOnUiThread {
                    if (cards[photoId] !== this || generation != epoch) {
                        result.getOrNull()?.recycle()
                        return@runOnUiThread
                    }
                    result.exceptionOrNull()?.let { error ->
                        android.util.Log.w("DesktopPhotos", "图片读取失败 · ${error.javaClass.simpleName}")
                    }
                    hint.visibility = if (result.isFailure) VISIBLE else GONE
                    image.setImageBitmap(result.getOrNull())
                    if (result.isSuccess && !AppMotion.reducedMotion(context)) {
                        image.alpha = 0f
                        image.animate().alpha(1f).setDuration(200L).start()
                    }
                    schedule()
                }
            }
        }

        private fun menu() {
            val options = buildList {
                add(KotlinDesignActionMenu.Item(1, "调整大小", iconRes = R.drawable.ic_fullscreen_24) { grip.visibility = VISIBLE })
                add(KotlinDesignActionMenu.Item(2, "更换图片或相册", iconRes = R.drawable.ic_folder_open_24) { pick(photoId) })
                add(KotlinDesignActionMenu.Item(3, if (data.optBoolean("fit")) "裁剪填充" else "显示完整图片", iconRes = R.drawable.ic_crop_24) {
                    data.put("fit", !data.optBoolean("fit"))
                    save()
                    display()
                })
                if (images.length() > 1) {
                    add(KotlinDesignActionMenu.Item(4, "轮播间隔", iconRes = R.drawable.ic_tune_24, children =
                        listOf(0, 5, 10, 30, 60, 300).map { seconds ->
                            KotlinDesignActionMenu.Item(10 + seconds, if (seconds == 0) "暂停轮播" else "$seconds 秒") {
                                data.put("seconds", seconds)
                                save()
                                schedule()
                            }
                        }))
                }
                add(KotlinDesignActionMenu.Item(5, "移除组件", iconRes = R.drawable.ic_delete_24, destructive = true) {
                    removeCallbacks(next)
                    cards.remove(photoId)
                    layer.removeView(this@Photo)
                    save()
                })
            }
            KotlinDesignActionMenu.show(this, options)
        }
    }
}
