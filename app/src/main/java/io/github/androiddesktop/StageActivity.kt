package io.github.androiddesktop

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import com.google.android.material.color.DynamicColors
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.CroppedBlurView
import kotlin.math.roundToInt

/** Native stage host. Each card owns one of the desktop's existing display sessions. */
class StageActivity : AppCompatActivity() {
    internal val board = StageViewport()
    internal val panes = mutableListOf<StagePane>()
    internal val displayClient by lazy { PrivilegedCoreClient(applicationContext) }
    private val sessions = mutableMapOf<Int, EmbeddedAppSurfaceView>()
    internal val resourcesForWindows = DesktopWorkspaceResources(sessions, emptyMap(), emptyMap(), ::applyResources)

    private fun applyResources() {
        val windows = panes.map { pane ->
            WindowResourceCoordinator.Window(pane.resourceId, active && pane.visibility == View.VISIBLE, true)
        }
        resourcesForWindows.apply(windows, focused?.resourceId ?: -1, scene.display?.refreshRate?.roundToInt() ?: 60, config)
    }

    internal val prefs by lazy { getSharedPreferences("desktop.stage.v1", MODE_PRIVATE) }
    internal val repository by lazy { LauncherAppRepository(this) }
    internal val density get() = resources.displayMetrics.density
    internal fun dp(value: Int) = (value * density).roundToInt()
    internal lateinit var config: DesktopCustomization
    internal lateinit var root: FrameLayout
    internal lateinit var scene: StageCanvas
    internal lateinit var backdrop: BlurTarget
    internal lateinit var controls: StageControls
    internal var focus = 0
    internal var maximized: StagePane? = null
    internal var active = false
    internal var dividerDrag = false
    private lateinit var base: Context
    private lateinit var wallpaper: DesktopWallpaperController
    private lateinit var area: FrameLayout
    private lateinit var image: ImageView
    private var revision = -1L
    private var restoring = true
    private class Handoff {
        val surfaces = mutableMapOf<String, RestoredSurface>()
    }
    private var handoff = Handoff()
    private var savedDisplays = Bundle()
    private val appearance by lazy { WindowAppearanceStore(this) }
    internal val focused get() = panes.getOrNull(focus)

    override fun attachBaseContext(newBase: Context) {
        base = newBase
        super.attachBaseContext(GlobalUiScale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        config = DesktopCustomizationStore(this).load()
        if (config.colorSource == DesktopColorSource.System) DynamicColors.applyToActivityIfAvailable(this)
        else if (android.os.Build.VERSION.SDK_INT >= 30) {
            config.colorScheme.applyTo(this, if (config.colorSource == DesktopColorSource.Wallpaper)
                config.wallpaperColorSeedArgb else config.customColorSeedArgb)
        }
        Material3Tokens.bind(this)
        Material3Tokens.surfaces = config.surfaces
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this)
        backdrop = BlurTarget(this)
        root.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        val wallpaperHost = FrameLayout(this)
        backdrop.addView(wallpaperHost, FrameLayout.LayoutParams(-1, -1))
        wallpaper = DesktopWallpaperController(this, wallpaperHost) {}
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        backdrop.addView(image, FrameLayout.LayoutParams(-1, -1))
        area = FrameLayout(this)
        root.addView(area, FrameLayout.LayoutParams(-1, -1))
        scene = StageCanvas(this)
        area.addView(scene, FrameLayout.LayoutParams(-1, -1))
        controls = StageControls(this, area)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            area.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        board.select(StageMode.entries.getOrElse(prefs.getInt("mode", 0)) { StageMode.Stage })
        board.template = prefs.getInt("template", -1)
        setContentView(root)
        refreshAppearance()
        scene.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) arrange(false)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    controls.dismiss() -> Unit
                    maximized != null -> maximize(null)
                    else -> leave()
                }
            }
        })
        restore(savedInstanceState)
    }

    private fun refreshAppearance() {
        val next = DesktopCustomizationStore(this).load()
        val stamp = appearance.revision()
        if (revision == stamp && next == config) return
        revision = stamp
        config = next
        Material3Tokens.surfaces = config.surfaces
        val look = appearance.resolve(STAGE_PACKAGE)
        val photo = look.image
        wallpaper.apply(config, config.wallpaperRenderSettings())
        image.setImageDrawable(null)
        if (photo != null) image.showWallpaperPreview(photo, maxOf(resources.configuration.screenWidthDp, resources.configuration.screenHeightDp))
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val radius = look.radiusDp * density
            backdrop.setRenderEffect(if (config.surfaces.blurEnabled && config.surfaces.globalBlurAll && look.blur && radius > 0f)
                android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP) else null)
        }
        controls.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        save()
        val displays = Bundle()
        for (key in handoff.surfaces.keys) {
            displays.putBundle(key, savedDisplays.getBundle(key))
        }
        for (pane in panes) {
            val info = pane.session.retainedSurface() ?: continue
            displays.putBundle(pane.app.instanceKey, Bundle().apply {
                putInt("display", info.displayId)
                putLong("instance", info.instanceNanos)
                putBoolean("portrait", pane.session.portraitOnLaunch)
            })
        }
        outState.putInt("stage.pid", android.os.Process.myPid())
        outState.putBundle("stage.displays", displays)
        savedDisplays = displays
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any? {
        if (!isChangingConfigurations || isFinishing) return null
        for (pane in panes) {
            val key = pane.app.instanceKey
            val row = savedDisplays.getBundle(key) ?: continue
            val surface = pane.session.handOffSurface(row.getInt("display"), row.getLong("instance")) ?: continue
            handoff.surfaces[key] = surface
        }
        return handoff.also { handoff = Handoff() }
    }

    private fun releaseUnclaimed() {
        if (handoff.surfaces.isEmpty()) return
        val client = PrivilegedCoreClient(applicationContext)
        val pending = handoff.surfaces.values.toList()
        handoff.surfaces.clear()
        CoreIoDispatcher.executeDisplay {
            for (surface in pending) {
                val result = client.releaseTrustedDisplay(surface.info.displayId)
                if (!result.success) android.util.Log.w("AndroiddesktopRecovery", result.response)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun restore(state: Bundle?) {
        handoff = lastCustomNonConfigurationInstance as? Handoff ?: Handoff()
        val sameProcess = state?.getInt("stage.pid") == android.os.Process.myPid()
        val displays = state?.getBundle("stage.displays")
        savedDisplays = displays ?: Bundle()
        val handles = displays?.let { data ->
            data.keySet().associateWith { checkNotNull(data.getBundle(it)) }
        }.orEmpty()
        if (!sameProcess && handles.isNotEmpty()) PrivilegedCoreClient.reserveSurfaces(handles.values.map {
            "${it.getInt("display")}:${it.getLong("instance")}"
        })
        val saved = prefs.getString("apps", "").orEmpty().split('|').filter(String::isNotBlank)
        val selected = prefs.getInt("focus", 0)
        CoreIoDispatcher.execute {
            val snapshot = repository.loadCached()
            val catalog = (if (saved.any { key -> snapshot.apps.none { it.instanceKey == key } })
                repository.reconcileAll(snapshot.records).apps else snapshot.apps).associateBy { it.instanceKey }
            val apps = saved.mapNotNull { catalog[it] }
            val owned = if (sameProcess || handles.isEmpty()) emptyMap()
                else PrivilegedCoreClient(applicationContext).retainedSurfaces().orEmpty()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val selectedKey = focused?.app?.instanceKey ?: saved.getOrNull(selected)
                for (app in apps) {
                    if (panes.any { it.app.instanceKey == app.instanceKey }) continue
                    val restored = handles[app.instanceKey]?.let { row ->
                        owned[row.getInt("display")]?.takeIf {
                            it.info.instanceNanos == row.getLong("instance") &&
                                it.pkg == app.packageName && it.user == app.userId
                        }?.let { RestoredSurface(it.info, row.getBoolean("portrait"), null) }
                    }
                    add(app, refresh = false, restored = restored)
                }
                releaseUnclaimed()
                board.restoreState(panes.map { it.app.instanceKey }, prefs.getString("viewport", null))
                val pinned = prefs.getStringSet("pinned", emptySet()).orEmpty()
                panes.forEach { it.pinned = it.app.instanceKey in pinned }
                restoring = false
                focus = panes.indexOfFirst { it.app.instanceKey == selectedKey }.coerceAtLeast(0)
                if (focus >= board.mode.limit) {
                    java.util.Collections.swap(panes, focus, board.mode.limit - 1)
                    focus = board.mode.limit - 1
                }
                scene.doOnLayout {
                    arrange(false)
                    controls.refresh()
                    if (panes.isEmpty()) controls.picker()
                }
            }
        }
    }

    internal fun save() {
        if (restoring) return
        prefs.edit().putInt("mode", board.mode.ordinal).putInt("template", board.template)
            .putString("apps", panes.joinToString("|") { it.app.instanceKey })
            .putString("viewport", board.saveState(panes.map { it.app.instanceKey }))
            .putStringSet("pinned", panes.filter { it.pinned }.mapTo(mutableSetOf()) { it.app.instanceKey })
            .putInt("focus", focus).apply()
    }

    internal fun add(app: DesktopApp, refresh: Boolean = true, restored: RestoredSurface? = null) {
        val existing = panes.indexOfFirst { it.app.instanceKey == app.instanceKey }
        if (existing >= 0) {
            choose(existing)
            return
        }
        if (refresh && panes.size >= board.mode.limit) {
            DesktopFeedback.show(root, "当前模式最多显示 ${board.mode.limit} 个应用，请先关闭窗口或切换模式")
            return
        }
        val pane = StagePane(this, app, GlobalUiScale.profile(base, DesktopDisplayMode.Android))
        pane.visibility = View.INVISIBLE
        val transfer = handoff.surfaces[app.instanceKey]?.takeIf {
            val row = savedDisplays.getBundle(app.instanceKey)
            row != null && it.info.displayId == row.getInt("display") &&
                it.info.instanceNanos == row.getLong("instance")
        }
        (transfer ?: restored)?.let { pane.session.adoptSurface(it.info, it.portrait) }
        if (transfer != null) handoff.surfaces.remove(app.instanceKey)
        sessions[pane.resourceId] = pane.session
        panes.add(pane)
        scene.addView(pane, FrameLayout.LayoutParams(1, 1))
        if (refresh) {
            maximized = null
            choose(panes.lastIndex)
        }
    }

    internal fun close(pane: StagePane) {
        val index = panes.indexOf(pane)
        if (index < 0) return
        if (pane == maximized) maximized = null
        board.forget(pane.app.instanceKey)
        panes.removeAt(index)
        sessions.remove(pane.resourceId)
        pane.motion.stop()
        scene.removeView(pane)
        if (index < focus || focus > panes.lastIndex) focus = maxOf(0, focus - 1)
        choose(focus)
        if (panes.isEmpty()) controls.picker()
    }

    internal fun choose(index: Int, center: Boolean = true) {
        if (index !in panes.indices && panes.isNotEmpty()) return
        focus = index
        if (index >= board.mode.limit) {
            java.util.Collections.swap(panes, index, board.mode.limit - 1)
            focus = board.mode.limit - 1
        }
        if (maximized != null) maximized = focused
        if (center && board.mode == StageMode.Ribbon) board.scroll = -1
        if (center && board.mode == StageMode.Infinite) {
            board.overview = false
            board.camera.fill(0f)
        }
        arrange()
        controls.refresh()
        save()
    }

    internal fun attachToPrimary(pane: StagePane) {
        val main = focused ?: return
        if (pane == main || board.sameGroup(main.app.instanceKey, pane.app.instanceKey)) return
        val primary = panes.filter { board.sameGroup(main.app.instanceKey, it.app.instanceKey) }
        val incoming = panes.filter { board.sameGroup(pane.app.instanceKey, it.app.instanceKey) }
        if (primary.size + incoming.size > 4) {
            DesktopFeedback.show(root, "每组最多四个窗口")
            return
        }
        incoming.forEach { check(board.join(main.app.instanceKey, it.app.instanceKey)) }
        panes.removeAll(incoming)
        panes.addAll(panes.indexOf(primary.last()) + 1, incoming)
        choose(panes.indexOf(main))
    }

    internal fun changeMode(next: StageMode) {
        maximized = null
        board.select(next)
        choose(focus)
    }

    internal fun maximize(pane: StagePane?) {
        maximized = pane
        if (pane != null) focus = panes.indexOf(pane)
        arrange()
        controls.refresh()
    }

    internal fun arrange(animate: Boolean = true, interactive: Boolean = false) {
        if (scene.width == 0 || scene.height == 0) return
        val mode = board.mode
        val n = minOf(panes.size, mode.limit)
        val space = scene.height - if (maximized == null && mode != StageMode.Classic) dp(62) else 0
        val width = scene.width
        val height = maxOf(1, space)
        val frames = board.frames(panes.take(n).map { it.app.instanceKey }, focus, width, height, density)
        val play = animate && !AppMotion.reducedMotion(this)
        val horizontalRail = height > width && width / density < 600
        var visibilityChanged = false
        panes.forEachIndexed { i, pane ->
            val front = pane == maximized
            val target = if (front) Rect(0, 0, width, scene.height) else frames.getOrNull(i)
            val visible = target != null && !target.isEmpty && (maximized == null || front)
            if (visible != (pane.visibility == View.VISIBLE)) visibilityChanged = true
            if (!visible || target == null) {
                pane.visibility = View.INVISIBLE
                pane.motion.stop()
                return@forEachIndexed
            }
            val side = when (mode) {
                StageMode.Stage -> !board.sameGroup(pane.app.instanceKey, focused?.app?.instanceKey.orEmpty())
                StageMode.Classic, StageMode.Panorama -> i != focus
                else -> false
            }
            if (!interactive) pane.configure(mode, side, i == focus, front)
            pane.bounds.set(target)
            val tilted = mode == StageMode.Stage && side
            pane.motion.place(target, if (tilted && horizontalRail) 34f else 0f,
                if (tilted && !horizontalRail) 28f else 0f, play, interactive)
            pane.visibility = View.VISIBLE
        }
        if (!interactive || visibilityChanged) applyResources()
        if (!interactive) {
            if (mode == StageMode.Stage && board.isFreeGroup(focused?.app?.instanceKey.orEmpty())) {
                panes.filter { board.sameGroup(it.app.instanceKey, focused?.app?.instanceKey.orEmpty()) }
                    .sortedBy { board.freeGroupOrder(it.app.instanceKey) }.forEach { it.bringToFront() }
            }
            focused?.bringToFront()
            panes.filter { it.pinned && mode == StageMode.Desktop }.forEach { it.bringToFront() }
            scene.updateDividers(frames)
        }
    }

    internal fun leave() {
        save()
        finish()
    }

    override fun onResume() {
        super.onResume()
        active = true
        refreshAppearance()
        wallpaper.onResume()
        arrange(false)
    }

    override fun onPause() {
        active = false
        save()
        applyResources()
        wallpaper.onPause()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val profile = GlobalUiScale.profile(base, DesktopDisplayMode.Android)
        panes.forEach { it.session.updateDisplayProfile(profile.densityDpi, profile.fontScale) }
        controls.refresh()
        scene.doOnLayout { arrange(false) }
    }

    override fun onDestroy() {
        releaseUnclaimed()
        panes.forEach { it.motion.stop(); it.session.releaseSession() }
        wallpaper.dispose()
        super.onDestroy()
    }
}
