package io.github.androiddesktop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import java.text.SimpleDateFormat
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class DesktopLockScene(
    context: Context,
    config: DesktopCustomization,
    private val style: DesktopLockStyle,
    private val preview: Boolean,
    private val authenticate: () -> Unit,
    private val close: () -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Number) = (n.toFloat() * density).roundToInt()
    private val motion = SettingsCurves.load(context).lock
    private val classic = style == DesktopLockStyle.Default
    private val ink = if (classic) Color.WHITE else Material3Tokens.OnSurface
    private val scene = RevealLayer(context)
    private val paper = ImageView(context)
    private val backdrop = ImageView(context)
    private val stage = FrameLayout(context)
    private val clock = column()
    private val auth = column()
    private val time = label(36, 600, ink, DesktopFontRole.Numeric)
    private val suffix = label(20, 500, ink)
    private val date = label(17, 500, ink)
    private val status = label(14, 500, Color.WHITE)
    private val battery = label(16, 500, Color.WHITE, DesktopFontRole.Numeric)
    private val panel = FrameLayout(context)
    private val symbol = ImageView(context)
    private val content = LinearLayout(context)
    private val avatar = ImageView(context)
    private val avatarBox = FrameLayout(context)
    private val name = label(20, 600, ink)
    private val action = MaterialButton(context)
    private val left = column()
    private val right = column()
    private val charge = label(17, 600, Material3Tokens.Primary, DesktopFontRole.Numeric)
    private val temperature = label(17, 500, Material3Tokens.OnSurface, DesktopFontRole.Numeric)
    private val memory = label(17, 500, Material3Tokens.OnSurface, DesktopFontRole.Numeric)
    private val storage = label(17, 500, Material3Tokens.OnSurface, DesktopFontRole.Numeric)
    private val media = label(15, 500, Material3Tokens.OnSurface)
    private val weatherPrefs = WeatherPreferences(context)
    private val uptime = label(16, 500, Material3Tokens.OnSurface)
    private val clockFormat = DesktopClockFormat.uses24Hour(context)
    private val locale = resources.configuration.locales[0]
    private val timeFormat = SimpleDateFormat(if (clockFormat) "HH:mm" else if (classic) "h:mm" else "hh:mm", locale)
    private val dateFormat = SimpleDateFormat(if (classic) "yyyy MMMM d, EEEE" else "EEEE, d MMMM yyyy", locale)
    private var active = false
    private var entered = false
    private var showingAuth = false
    private var exiting = false
    private var sequence: ValueAnimator? = null
    private var authAnimation: ValueAnimator? = null
    private var panelProgress = 0f
    private var compact = 0f
    private var panelRadius = 0f
    private var scale = 1f
    private var lastDimensions = 0L
    private var currentPanel = motion.enter(0)

    private val clockTick = object : Runnable {
        override fun run() {
            if (!active) return
            val now = System.currentTimeMillis()
            time.text = timeFormat.format(now)
            date.text = dateFormat.format(now)
            if (!clockFormat) suffix.text = DesktopClockFormat.dayPeriod(context, now)
            val level = context.getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val text = if (level in 0..100) "$level%" else "—"
            battery.text = text
            charge.text = text
            uptime.text = DmsPanelCards.sessionUptimeText(context)
            if (!classic) refreshCards()
            postDelayed(this, 60_000L - now % 60_000L)
        }
    }

    init {
        setBackgroundColor(Material3Tokens.Surface)
        val wall = DesktopWallpaperDrawable()
        backdrop.setImageDrawable(wall)
        paper.setImageDrawable(DesktopWallpaperDrawable())
        addView(backdrop, LayoutParams(-1, -1))
        addView(scene, LayoutParams(-1, -1))
        scene.addView(paper, LayoutParams(-1, -1))
        if (Build.VERSION.SDK_INT >= 31) {
            val radius = dp(64).toFloat()
            paper.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
        scene.addView(View(context).apply { setBackgroundColor(0x66000000) }, LayoutParams(-1, -1))
        val report = weatherPrefs.city?.let { DesktopWeatherData.cached(context, it) }
        val summary = report?.let { weatherPrefs.temperature(it.celsius) + "  " + DesktopWeatherData.describe(it.code) }
        val info = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            if (summary != null && classic) addView(label(16, 500, Color.WHITE).apply {
                text = summary
                setPadding(0, 0, dp(20), 0)
            })
            battery.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_battery_24, 0, 0, 0)
            battery.compoundDrawablePadding = dp(4)
            addView(battery)
        }
        status.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        if (preview) {
            status.text = "锁屏预览  ·  点击退出"
            status.minimumHeight = dp(44)
            status.setOnClickListener { close() }
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(time)
            if (!clockFormat) addView(suffix, LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = dp(18)
                gravity = if (classic) Gravity.BOTTOM else Gravity.CENTER_VERTICAL
            })
        }
        clock.addView(row, LinearLayout.LayoutParams(-2, -2))
        clock.addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        name.text = if (preview) context.getSharedPreferences("androiddesktop.profile", Context.MODE_PRIVATE)
            .getString("name", "用户") else "Androiddesktop"
        avatar.scaleType = ImageView.ScaleType.CENTER_CROP
        avatar.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Material3Tokens.SecondaryContainer)
        }
        avatar.clipToOutline = true
        avatarBox.addView(avatar, LayoutParams(-1, -1))
        val profile = java.io.File(context.filesDir, "profile/avatar")
        if (preview && profile.isFile) {
            avatar.setImageURI(android.net.Uri.fromFile(profile))
        } else if (classic) {
            avatarBox.addView(label(44, 500, Material3Tokens.OnSecondaryContainer).apply {
                val account = name.text.toString().ifBlank { "Androiddesktop" }
                text = account.substring(0, account.offsetByCodePoints(0, 1)).uppercase()
            }, LayoutParams(-1, -1))
        } else {
            avatar.setImageResource(R.drawable.ic_person_24)
            avatar.setColorFilter(Material3Tokens.OnSecondaryContainer)
        }
        action.text = if (preview) "退出预览" else "返回桌面"
        action.isAllCaps = false
        action.setIconResource(R.drawable.ic_lock_24)
        action.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        action.setOnClickListener { authenticate() }
        DesktopTypography.bind(action, weight = 500)
        auth.addView(avatarBox)
        auth.addView(name)
        auth.addView(action)
        if (classic) {
            stage.addView(clock, LayoutParams(-2, -2, Gravity.CENTER))
            stage.addView(auth, LayoutParams(-2, -2, Gravity.CENTER))
            auth.visibility = INVISIBLE
            scene.addView(stage, LayoutParams(-1, -1))
            scene.setOnClickListener { activate() }
            scene.contentDescription = "显示解锁选项"
        } else {
            setupCards(summary)
        }
        scene.addView(info, LayoutParams(-1, -2, Gravity.TOP))
        if (!classic) scene.reveal = 1f
        loadLockWallpaper(config, paper, backdrop)
    }

    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    private fun label(size: Int, weight: Int, tint: Int, role: DesktopFontRole = DesktopFontRole.Ui) =
        TextView(context).apply {
            textSize = size.toFloat()
            setTextColor(tint)
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            DesktopTypography.bind(this, role, weight)
        }

    private fun setupCards(weather: String?) {
        panel.setBackgroundColor(Material3Tokens.SurfaceContainer)
        panel.clipToOutline = true
        panel.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                val dx = ((v.width - compact) * (1 - panelProgress) / 2).roundToInt()
                val dy = ((v.height - compact) * (1 - panelProgress) / 2).roundToInt()
                val radius = compact / 4 + (panelRadius - compact / 4) * panelProgress
                outline.setRoundRect(dx, dy, v.width - dx, v.height - dy, radius)
            }
        }
        fun card(container: LinearLayout, title: String, value: TextView, icon: Int) {
            val tile = column().apply {
                background = Material3Tokens.surface(Material3Tokens.SurfaceContainerHigh, dp(28))
                setPadding(dp(6), dp(4), dp(6), dp(4))
                addView(label(13, 500, Material3Tokens.OnSurfaceVariant).apply {
                    text = title
                    val glyph = requireNotNull(context.getDrawable(icon)).mutate()
                    glyph.setBounds(0, 0, dp(17), dp(17))
                    glyph.setTint(Material3Tokens.Primary)
                    setCompoundDrawablesRelative(glyph, null, null, null)
                    compoundDrawablePadding = dp(5)
                }, LinearLayout.LayoutParams(-2, -2))
                addView(value, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            }
            container.addView(tile, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(5), 0, dp(5)) })
        }
        card(left, "天气", label(19, 500, Material3Tokens.Primary, DesktopFontRole.Expressive).apply {
            text = weather ?: if (weatherPrefs.city == null) "未选择城市" else "暂无预报"
        }, R.drawable.ic_cloud_24)
        card(left, "Android " + Build.VERSION.RELEASE, uptime, R.drawable.ic_desktop_24)
        card(left, "媒体", media, R.drawable.ic_music_note_24)
        val grid = LinearLayout(context)
        val first = column()
        val second = column()
        card(first, "电池", charge, R.drawable.ic_battery_24)
        card(first, "内存", memory, R.drawable.ic_memory_24)
        card(second, "温度", temperature, R.drawable.ic_device_thermostat_24)
        card(second, "存储", storage, R.drawable.ic_storage_24)
        grid.addView(first, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
        grid.addView(second, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(4) })
        right.addView(grid, LinearLayout.LayoutParams(-1, 0, 2f))
        card(right, "通知", label(14, 500, Material3Tokens.OnSurface).apply { text = "解锁后查看" },
            R.drawable.ic_notifications_24)
        val center = column().apply {
            addView(clock)
            addView(auth, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        content.gravity = Gravity.CENTER
        content.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(center, LinearLayout.LayoutParams(0, -1, 1.65f).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
        })
        content.addView(right, LinearLayout.LayoutParams(0, -1, 1f))
        symbol.setImageResource(R.drawable.ic_lock_24)
        symbol.setColorFilter(Material3Tokens.OnSurface)
        panel.addView(content, LayoutParams(-1, -1))
        panel.addView(symbol, LayoutParams(-2, -2, Gravity.CENTER))
        scene.addView(panel, LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun refreshCards() {
        val info = android.app.ActivityManager.MemoryInfo()
        context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(info)
        fun used(total: Long, free: Long) = if (total > 0) "${((total-free)*100.0/total).roundToInt()}%" else "—"
        memory.text = used(info.totalMem, info.availMem)
        val disk = android.os.StatFs(context.filesDir.absolutePath)
        storage.text = used(disk.totalBytes, disk.availableBytes)
        val reading = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        temperature.text = reading?.takeUnless { it == Int.MIN_VALUE }
            ?.let { weatherPrefs.hardwareTemperature(it / 10.0) } ?: "—"
        val playing = context.getSystemService(android.media.AudioManager::class.java).isMusicActive
        media.text = if (playing) "正在播放" else "暂无播放"
    }

    private fun TextView.fontSize(px: Float) = setTextSize(TypedValue.COMPLEX_UNIT_PX, px)

    override fun onMeasure(w: Int, h: Int) {
        val widthPx = MeasureSpec.getSize(w)
        val heightPx = MeasureSpec.getSize(h)
        val geometry = (widthPx.toLong() shl 32) or heightPx.toLong()
        if (lastDimensions != geometry) {
            lastDimensions = geometry
            val width = widthPx / density
            val height = heightPx / density
            scale = LockMotion.scale(width, height)
            val centerScale = (height / 1440f).coerceAtMost(1f)
            time.fontSize(dp(if (classic) LockMotion.clockSize(width, height) else 112 * .85f * centerScale).toFloat())
            suffix.fontSize(dp(if (classic) minOf(width * .045f, 48f) else 75 * .85f * centerScale).toFloat())
            if (classic && !clockFormat) {
                (suffix.layoutParams as LinearLayout.LayoutParams).bottomMargin = (time.lineHeight * .18f).roundToInt()
            }
            date.fontSize(dp(if (classic) minOf(26f, width * .035f) else maxOf(12f, 37 * .85f * centerScale)).toFloat())
            val icon = dp(if (classic) 240 * scale else 160 * centerScale)
            avatarBox.layoutParams = LinearLayout.LayoutParams(icon, icon)
            (avatarBox.getChildAt(1) as? TextView)?.fontSize(icon * .4f)
            name.fontSize(dp(if (classic) 36 * scale else maxOf(14f, 35 * centerScale)).toFloat())
            val gap = dp(if (classic) 18 * scale else 8f)
            name.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = gap }
            action.layoutParams = LinearLayout.LayoutParams(dp(if (classic) 360 * scale else maxOf(140f, 408 * centerScale)),
                dp(if (classic) maxOf(48f, 64 * scale) else maxOf(48f, 64 * centerScale))).apply { topMargin = gap }
            if (classic) {
                authFrame(if (showingAuth) 1f else 0f, if (showingAuth) 1f else 0f,
                    if (showingAuth) 1f else 0f, if (showingAuth) 1f else 0f)
            } else {
                val tall = width < height
                val ph = LockMotion.panelHeight(width, height)
                val pw = if (tall) width - 32 else ph * 16 / 9
                val sides = pw >= 520 && ph >= 220
                left.visibility = if (sides) VISIBLE else GONE
                right.visibility = left.visibility
                compact = dp(minOf(213 * .85f, ph, pw)).toFloat()
                panelRadius = dp(33 * .85f * 1.5f).toFloat()
                panel.layoutParams = LayoutParams(dp(pw), dp(ph), Gravity.CENTER)
                content.setPadding(dp(17), dp(17), dp(17), dp(17))
                symbol.layoutParams = LayoutParams((compact * .56f).roundToInt(), (compact * .56f).roundToInt(), Gravity.CENTER)
                panel.invalidateOutline()
            }
        }
        super.onMeasure(w, h)
    }

    fun message(text: String) {
        status.text = text
        if (!preview) action.text = if (context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)
            "使用系统解锁" else "返回桌面"
    }

    fun start() {
        active = true
        removeCallbacks(clockTick)
        clockTick.run()
        if (entered) return
        entered = true
        sequence = animateTime(850, { ms ->
            with(motion) {
                if (classic) scene.reveal = reveal.at(ms).toFloat() else applyPanel(enter(ms))
            }
        })
    }

    fun pause() {
        active = false
        removeCallbacks(clockTick)
    }

    fun activate() {
        if (exiting) return
        if (classic && !showingAuth) showAuth(true) else authenticate()
    }

    fun backToClock(): Boolean {
        if (!classic || !showingAuth || exiting) return false
        showAuth(false)
        return true
    }

    private fun showAuth(show: Boolean) {
        authAnimation?.cancel()
        showingAuth = show
        val currentClock = (1 - clock.scaleX) / .28f
        val currentAuth = (auth.scaleX - .94f) / .06f
        val currentClockFade = 1 - clock.alpha
        val currentAuthFade = auth.alpha
        val target = if (show) 1f else 0f
        clock.visibility = VISIBLE
        auth.visibility = VISIBLE
        action.isEnabled = show
        authAnimation = animateTime(460, { ms ->
            with(motion) {
                fun blend(start: Float, curve: SettingsCurve) = start + (target - start) * curve.at(ms).toFloat()
                authFrame(blend(currentClock, clockTravel), blend(currentAuth, authTravel),
                    blend(currentClockFade, clockFade), blend(currentAuthFade, authFade))
            }
        }) {
            if (show) clock.visibility = INVISIBLE else auth.visibility = INVISIBLE
        }
    }

    private fun authFrame(travel: Float, authTravel: Float, fade: Float, authFade: Float) {
        clock.scaleX = 1 - .28f * travel
        clock.scaleY = clock.scaleX
        clock.translationY = (-24 - 80 * travel) * scale * density
        clock.alpha = 1 - fade
        auth.scaleX = .94f + .06f * authTravel
        auth.scaleY = auth.scaleX
        auth.translationY = (-24 + 56 * (1 - authTravel)) * scale * density
        auth.alpha = authFade
    }

    private fun applyPanel(frame: LockMotion.Frame) {
        currentPanel = frame
        paper.alpha = frame.blur.toFloat().coerceIn(0f, 1f)
        panelProgress = frame.progress.toFloat()
        panel.invalidateOutline()
        panel.scaleX = frame.scale.toFloat()
        panel.scaleY = panel.scaleX
        panel.rotation = frame.angle.toFloat()
        panel.alpha = frame.opacity.toFloat()
        symbol.rotation = frame.iconAngle.toFloat()
        symbol.alpha = frame.iconAlpha.toFloat()
        content.alpha = frame.contentAlpha.toFloat()
        content.scaleX = frame.contentScale.toFloat()
        content.scaleY = content.scaleX
    }

    fun exit(done: () -> Unit) {
        if (exiting) return
        exiting = true
        sequence?.cancel()
        authAnimation?.cancel()
        val alpha = scene.alpha
        val initial = currentPanel
        sequence = animateTime(if (classic) 300 else 1200, { ms ->
            with(motion) {
                if (classic) scene.alpha = alpha * (1 - fadeOut.at(ms).toFloat()) else applyPanel(exit(ms, initial))
            }
        }, done)
    }

    private fun animateTime(length: Long, draw: (Long) -> Unit, end: () -> Unit = {}): ValueAnimator? {
        if (AppMotion.reducedMotion(context)) {
            draw(length)
            end()
            return null
        }
        draw(0)
        return ValueAnimator.ofInt(0, length.toInt()).apply {
            duration = length
            interpolator = LinearInterpolator()
            addUpdateListener { draw(it.currentPlayTime.coerceIn(0L, length)) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        draw(length)
                        end()
                    }
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        pause()
        sequence?.cancel()
        authAnimation?.cancel()
        super.onDetachedFromWindow()
    }

    private class RevealLayer(context: Context) : FrameLayout(context) {
        private val mask = Path()
        var reveal = 0f
            set(value) {
                field = value
                invalidate()
            }

        override fun dispatchDraw(canvas: Canvas) {
            if (reveal >= 1f) return super.dispatchDraw(canvas)
            mask.rewind()
            mask.addCircle(0f, 0f, hypot(width.toFloat(), height.toFloat()) * reveal, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(mask)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }
    }
}
